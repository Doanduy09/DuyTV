package com.duytv.app.util

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.tv.TvContract
import android.media.tv.TvInputManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import com.duytv.app.AppScreen
import com.duytv.app.data.AppCacheManager
import com.duytv.app.data.MovieRepository
import com.duytv.app.data.TvChannel
import com.duytv.app.data.WatchHistoryManager
import com.duytv.app.service.DuyVoiceAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bộ định tuyến và thực thi lệnh giọng nói dùng chung cho toàn ứng dụng (Global Voice + Player).
 * Tách khỏi PlayerScreen để bấm Micro ở Home, Chi tiết phim hay Tìm kiếm đều phản hồi mượt tại chỗ.
 */
object VoiceIntentHelper {
    private const val TAG = "VoiceIntentHelper"

    fun buildChannelPlayerScreen(ch: TvChannel): AppScreen.Player {
        val allUrls = AppCacheManager.rankHealthyStreams(ch.name, ch.allStreamUrls())
        val primary = allUrls.firstOrNull() ?: ch.streamUrl
        return AppScreen.Player(
            slug = "live_${ch.id}",
            movieTitle = ch.name,
            episodeName = "TRỰC TIẾP",
            streamUrl = primary,
            posterUrl = ch.logoUrl,
            subtitleUrl = null,
            initialPositionMs = 0L,
            backupUrls = allUrls.drop(1)
        )
    }

    fun isTvIntentQuery(rawText: String): Boolean {
        val lower = rawText.lowercase().trim()
        return lower.contains("đài") || lower.contains("kênh") ||
            lower.contains("tivi") || lower.contains("truyền hình") ||
            lower.contains("vtv") || lower.contains("htv") ||
            lower.contains("vtc") || lower.contains("thvl") ||
            lower.contains("sctv") || lower.contains("k+") ||
            lower.contains("bóng đá") || lower.contains("thể thao") ||
            lower.contains("đồng tháp") || lower.contains("vĩnh long")
    }

    fun adjustSystemVolume(context: Context, isIncrease: Boolean) {
        applySystemVolumeAdjust(context, isIncrease = isIncrease, deltaPercent = 15, scaleFactor = null)
    }

    /**
     * Điều chỉnh âm lượng tương đối theo % thực tế của TV (tương thích chuẩn cả thang 0..100 trên Casper/Sony lẫn 0..15 trên Mi Box/Shield).
     * Tự động unmute khi tăng âm, có fallback HDMI-CEC khi isVolumeFixed = true, trả về mức % thực tế sau khi chỉnh.
     */
    fun applySystemVolumeAdjust(
        context: Context,
        isIncrease: Boolean,
        deltaPercent: Int = 15,
        scaleFactor: Float? = null
    ): Int {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return -1
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return -1
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)

            if (am.isVolumeFixed) {
                val direction = if (isIncrease) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                val taps = ((deltaPercent / 100f) * 10f).toInt().coerceIn(1, 6)
                repeat(taps) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
                }
                return getSystemVolumePercent(context)
            }

            val targetIdx = if (scaleFactor != null && scaleFactor > 0f) {
                val scaled = Math.round(cur * scaleFactor)
                when {
                    scaleFactor < 1f && cur > 0 && scaled >= cur -> (cur - 1).coerceAtLeast(0)
                    scaleFactor > 1f && cur < max && scaled <= cur -> (cur + 1).coerceAtMost(max)
                    else -> scaled.coerceIn(0, max)
                }
            } else {
                val steps = Math.round((deltaPercent.coerceIn(1, 100) / 100f) * max).coerceAtLeast(1)
                (cur + if (isIncrease) steps else -steps).coerceIn(0, max)
            }

            if (isIncrease && targetIdx > 0 && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIdx, AudioManager.FLAG_SHOW_UI)
            getSystemVolumePercent(context)
        } catch (e: Exception) {
            Log.w(TAG, "applySystemVolumeAdjust error: ${e.message}")
            -1
        }
    }

    fun toggleSystemMute(context: Context) {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        audioManager?.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
    }

    fun getSystemVolumePercent(context: Context): Int {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return -1
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return -1
            Math.round((am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f) / max).coerceIn(0, 100)
        } catch (_: Exception) {
            -1
        }
    }

    fun setSystemVolumePercent(context: Context, percent: Int) {
        applySystemVolumeTarget(context, percent = percent, directionHint = 0)
    }

    /**
     * Đặt mức âm lượng thông minh theo ngữ cảnh hiện tại:
     * - Nếu người dùng nói tăng ("tăng lên 15") nhưng TV đang ở 40% -> tự hiểu là +15% (-> 55%) thay vì giảm tụt xuống 15%!
     * - Nếu người dùng nói giảm ("giảm xuống 20") nhưng TV đang ở 15% -> tự hiểu là -20% (-> 0%) thay vì tăng lên 20%!
     * - Tự động bỏ Mute khi đặt mức > 0. Trả về mức % thực tế sau khi đặt.
     */
    fun applySystemVolumeTarget(context: Context, percent: Int, directionHint: Int = 0): Int {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return -1
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            if (max <= 0) return -1
            val curPct = getSystemVolumePercent(context)
            val clamped = percent.coerceIn(0, 100)
            val effectivePct = resolveEffectiveVolumeTarget(curPct, clamped, directionHint)

            if (am.isVolumeFixed) {
                val diff = effectivePct - curPct.coerceAtLeast(0)
                if (diff != 0) {
                    val dir = if (diff > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
                    val taps = (kotlin.math.abs(diff) / 10).coerceIn(1, 6)
                    repeat(taps) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, AudioManager.FLAG_SHOW_UI) }
                }
                return getSystemVolumePercent(context)
            }

            if (effectivePct > 0 && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
            val targetIdx = Math.round((effectivePct / 100f) * max).coerceIn(0, max)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, targetIdx, AudioManager.FLAG_SHOW_UI)
            getSystemVolumePercent(context)
        } catch (e: Exception) {
            Log.w(TAG, "applySystemVolumeTarget error: ${e.message}")
            -1
        }
    }

    internal fun resolveEffectiveVolumeTarget(currentPercent: Int, requestedPercent: Int, directionHint: Int): Int {
        val clamped = requestedPercent.coerceIn(0, 100)
        return when {
            directionHint > 0 && currentPercent in 1..99 && clamped in 1..50 && clamped < currentPercent ->
                (currentPercent + clamped).coerceAtMost(100)
            directionHint < 0 && currentPercent in 1..99 && clamped in 1..50 && clamped > currentPercent ->
                (currentPercent - clamped).coerceAtLeast(0)
            else -> clamped
        }
    }

    fun dispatchGlobalMediaKey(context: Context, keyCode: Int) {
        try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        } catch (e: Exception) {
            Log.w(TAG, "dispatchGlobalMediaKey error: ${e.message}")
        }
    }

    fun switchTvInput(context: Context, inputQuery: String): String? {
        return try {
            val tim = context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager ?: return null
            val q = inputQuery.lowercase().replace(" ", "").trim()
            val inputs = tim.tvInputList
            val matched = inputs.firstOrNull { info ->
                val label = info.loadLabel(context)?.toString()?.lowercase()?.replace(" ", "").orEmpty()
                val id = info.id.lowercase()
                label.contains(q) || id.contains(q)
            } ?: return null
            val uri = TvContract.buildChannelUriForPassthroughInput(matched.id)
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            matched.loadLabel(context)?.toString() ?: inputQuery.uppercase()
        } catch (e: Exception) {
            Log.w(TAG, "switchTvInput error: ${e.message}")
            null
        }
    }

    suspend fun resolveOpenMovieScreen(
        repository: MovieRepository,
        query: String
    ): Pair<String, AppScreen>? {
        val results = repository.searchAllSources(query).ifEmpty { repository.searchMovies(query) }
        val first = results.firstOrNull() ?: return null
        val detail = repository.getMovieDetail(first.slug)
        val serverGroups = detail?.episodes.orEmpty()
        var winningEpList: List<com.duytv.app.data.EpisodeItemDto> = emptyList()
        var winningEp: com.duytv.app.data.EpisodeItemDto? = null
        var resolvedStreamUrl: String? = null
        val targetNormName = serverGroups.firstOrNull()?.serverData?.firstOrNull()?.name?.trim()?.lowercase()
        // Vòng 1: ưu tiên tìm đúng tập đầu tiên (targetNormName) trên mọi server; Vòng 2: fallback tập đầu có thể phát
        for (exactOnly in listOf(true, false)) {
            if (!resolvedStreamUrl.isNullOrBlank()) break
            for (group in serverGroups) {
                val groupEps = group.serverData.orEmpty()
                if (groupEps.isEmpty()) continue
                val candidateEp = if (exactOnly && !targetNormName.isNullOrEmpty()) {
                    groupEps.firstOrNull { it.name.trim().lowercase() == targetNormName } ?: continue
                } else {
                    groupEps.first()
                }
                val rawCandidates = buildList {
                    candidateEp.linkM3u8?.let { add(it) }
                    if (candidateEp.slug.startsWith("cobe_ep_") || candidateEp.slug.startsWith("vsmov_vid_")) add(candidateEp.slug)
                    addAll(candidateEp.backupStreams)
                }.filter { it.isNotBlank() }.distinct()
                for (cand in rawCandidates) {
                    val res = repository.resolveAnyVodCandidate(cand)
                    if (!res.isNullOrBlank() && !res.startsWith("cobe_ep_") && !res.startsWith("vsmov_vid_")) {
                        resolvedStreamUrl = res
                        winningEp = candidateEp
                        winningEpList = groupEps
                        break
                    }
                }
                if (!resolvedStreamUrl.isNullOrBlank()) break
            }
        }
        return if (winningEp != null && !resolvedStreamUrl.isNullOrBlank()) {
            first.name to AppScreen.Player(
                slug = first.slug,
                movieTitle = first.name,
                episodeName = winningEp.name,
                streamUrl = resolvedStreamUrl,
                posterUrl = first.posterUrl ?: first.thumbUrl,
                subtitleUrl = null,
                initialPositionMs = 0L,
                backupUrls = winningEp.backupStreams,
                episodes = winningEpList
            )
        } else {
            first.name to AppScreen.Detail(first.slug)
        }
    }

    fun speakAndReport(
        voiceManager: VoiceAssistantManager,
        ttsAssistant: VoiceTtsFeedback,
        scope: CoroutineScope,
        message: String,
        ttsPhrase: String = message,
        onAudioDuck: (Boolean) -> Unit = {},
        onDone: (() -> Unit)? = null
    ) {
        voiceManager.reportSuccess(message)
        onAudioDuck(true)
        val executed = AtomicBoolean(false)
        val ttsStarted = AtomicBoolean(false)
        val safeDone = {
            if (executed.compareAndSet(false, true)) {
                onAudioDuck(false)
                onDone?.invoke()
            }
        }
        ttsAssistant.speak(
            text = ttsPhrase,
            onStart = {
                ttsStarted.set(true)
                onAudioDuck(true)
            },
            onDone = { safeDone() }
        )
        if (onDone != null) {
            scope.launch {
                delay(1500)
                if (!ttsStarted.get()) {
                    safeDone()
                } else {
                    delay(4500)
                    safeDone()
                }
            }
        }
    }

    fun launchAppByQuery(context: Context, query: String) {
        try {
            val pm = context.packageManager
            val q = query.lowercase().trim()
            val directPkg = when {
                q.contains("youtube music") || q.contains("yt music") -> "com.google.android.youtube.tvmusic"
                q.contains("youtube") || q.contains("you tube") -> "com.google.android.youtube.tv"
                q.contains("smarttube") || q.contains("smart tube") -> "com.liskovsoft.smarttubetv.beta"
                q.contains("netflix") -> "com.netflix.ninja"
                q.contains("ott navigator") || q.contains("ott") -> "studio.scillarium.ottnavigator"
                q.contains("xplore") || q.contains("x-plore") -> "com.lonelycatgames.Xplore"
                q.contains("kodi") -> "org.xbmc.kodi"
                q.contains("vlc") -> "org.videolan.vlc"
                q.contains("spotify") -> "com.spotify.tv.android"
                q.contains("ch play") || q.contains("google play") || q.contains("cửa hàng") -> "com.android.vending"
                q.contains("vieon") || q.contains("vie on") -> "com.vieon"
                q.contains("fpt play") || q.contains("fpt") -> "com.fptplay.activity"
                q.contains("tv360") -> "com.viettel.tv360"
                q.contains("vtvgo") || q.contains("vtv go") -> "vn.vtv.vtvgo"
                q.contains("monster tv") -> "com.monstertv.app"
                q.contains("facebook") || q.contains("fb") -> "com.facebook.katana"
                q.contains("chrome") || q.contains("trình duyệt") -> "com.android.chrome"
                q.contains("cài đặt") || q.contains("settings") -> "com.android.tv.settings"
                else -> null
            }

            var intent: Intent? = null
            if (directPkg != null) {
                if (directPkg == "com.google.android.youtube.tv" || directPkg == "com.google.android.youtube") {
                    if (com.duytv.app.MainActivity.openTvHomeOrTargetApp("youtube", context)) return
                }
                intent = pm.getLeanbackLaunchIntentForPackage(directPkg) ?: pm.getLaunchIntentForPackage(directPkg)
                if (intent == null && directPkg == "com.viettel.tv360") {
                    intent = pm.getLeanbackLaunchIntentForPackage("com.viettel.tv360.tv")
                        ?: pm.getLaunchIntentForPackage("com.viettel.tv360.tv")
                }
                if (intent == null && (directPkg == "com.google.android.youtube.tv" || directPkg == "com.google.android.youtube")) {
                    val shellIntent = Intent(Intent.ACTION_MAIN).apply {
                        component = ComponentName("com.google.android.youtube.tv", "com.google.android.apps.youtube.tv.activity.ShellActivity")
                        addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                    }
                    intent = if (shellIntent.resolveActivity(pm) != null) {
                        shellIntent
                    } else {
                        pm.getLeanbackLaunchIntentForPackage("com.liskovsoft.smarttubetv.beta")
                            ?: pm.getLaunchIntentForPackage("com.liskovsoft.smarttubetv.beta")
                            ?: pm.getLeanbackLaunchIntentForPackage("com.liskovsoft.videomanager")
                            ?: pm.getLaunchIntentForPackage("com.google.android.youtube")
                    }
                }
            }
            if (intent == null) {
                val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
                }
                val matched = pm.queryIntentActivities(mainIntent, 0).find {
                    val label = it.loadLabel(pm).toString().lowercase()
                    label.contains(q) || q.contains(label)
                }
                if (matched != null) {
                    val pkg = matched.activityInfo.packageName
                    intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
                }
            }
            if (intent == null) {
                val stdIntent = Intent(Intent.ACTION_MAIN, null).apply {
                    addCategory(Intent.CATEGORY_LAUNCHER)
                }
                val matched = pm.queryIntentActivities(stdIntent, 0).find {
                    val label = it.loadLabel(pm).toString().lowercase()
                    label.contains(q) || q.contains(label)
                }
                if (matched != null) {
                    val pkg = matched.activityInfo.packageName
                    intent = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
                }
            }
            if (intent == null && (q.contains("youtube") || q.contains("you tube"))) {
                intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))
            }

            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } else {
                Log.w(TAG, "Không tìm thấy ứng dụng phù hợp cho: $query")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi launchAppByQuery: ${e.message}", e)
        }
    }

    fun launchSettingIntent(context: Context, type: VoiceCommand.SettingType) {
        try {
            val action = when (type) {
                VoiceCommand.SettingType.WIFI -> Settings.ACTION_WIFI_SETTINGS
                VoiceCommand.SettingType.BLUETOOTH -> Settings.ACTION_BLUETOOTH_SETTINGS
                VoiceCommand.SettingType.SOUND -> Settings.ACTION_SOUND_SETTINGS
                VoiceCommand.SettingType.DISPLAY -> Settings.ACTION_DISPLAY_SETTINGS
                VoiceCommand.SettingType.APPS -> Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS
                VoiceCommand.SettingType.DATE -> Settings.ACTION_DATE_SETTINGS
                VoiceCommand.SettingType.ACCESSIBILITY -> Settings.ACTION_ACCESSIBILITY_SETTINGS
                VoiceCommand.SettingType.SYSTEM -> Settings.ACTION_SETTINGS
            }
            context.startActivity(Intent(action).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        } catch (_: Exception) {
            try {
                context.startActivity(Intent(Settings.ACTION_SETTINGS).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            } catch (_: Exception) {}
        }
    }

    fun launchYouTubeSearch(context: Context, query: String) {
        try {
            val uri = Uri.parse("https://www.youtube.com/results?search_query=" + Uri.encode(query))
            val pm = context.packageManager
            val candidatePkgs = listOf(
                "com.google.android.youtube.tv",
                "com.liskovsoft.smarttubetv.beta",
                "com.teamsmart.videomanager.tv",
                "com.google.android.youtube"
            )
            val installedPkg = candidatePkgs.find { pkg ->
                try {
                    pm.getPackageInfo(pkg, 0)
                    true
                } catch (_: Exception) {
                    false
                }
            }
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                if (installedPkg != null) setPackage(installedPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi mở YouTube Search: ${e.message}")
        }
    }

    /**
     * Bộ xử lý hợp nhất cho Global Voice (dùng chung cho MainActivity và VoiceOverlayActivity).
     * Tách biệt rõ: lệnh mở nội dung DuyTV mới gọi [onNavigateScreen]; mọi lệnh ngoài/âm lượng/hủy
     * giữ nguyên ứng dụng hiện tại đang xem (YouTube, Launcher...) rồi báo qua [onExternalActionDone].
     */
    fun handleRecognizedVoiceCommand(
        appContext: Context,
        repository: MovieRepository,
        voiceManager: VoiceAssistantManager,
        ttsAssistant: VoiceTtsFeedback,
        scope: CoroutineScope,
        recognizedText: String,
        candidates: List<String>,
        onNavigateScreen: (target: AppScreen, ttsPhrase: String?) -> Unit,
        onSystemHome: () -> Unit,
        onSystemBack: () -> Unit,
        onExternalActionDone: () -> Unit = {}
    ) {
        fun speak(message: String, ttsPhrase: String = message, onDone: (() -> Unit)? = null) {
            speakAndReport(
                voiceManager = voiceManager,
                ttsAssistant = ttsAssistant,
                scope = scope,
                message = message,
                ttsPhrase = ttsPhrase,
                onDone = onDone
            )
        }

        val channels = AppCacheManager.activeChannels.ifEmpty {
            MovieRepository.getVerifiedOfficialChannels()
        }
        val (bestCandidate, parsedBest) = VoiceCommandParser.resolveBestCommand(candidates, channels)
        val rawQuery = (if (bestCandidate.isNotBlank()) bestCandidate else recognizedText).trim()
        val localCmd = if (bestCandidate.isNotBlank()) parsedBest else VoiceCommandParser.parse(rawQuery, channels)

        fun runAppCommand(cmd: VoiceCommand) {
            when (cmd) {
                is VoiceCommand.SwitchChannel -> {
                    onNavigateScreen(
                        buildChannelPlayerScreen(cmd.channel),
                        "Dạ, đang mở kênh ${cmd.channel.name}"
                    )
                }
                is VoiceCommand.OpenMovie -> {
                    voiceManager.reportProcessing("Đang tìm: ${cmd.query}...")
                    ttsAssistant.speak("Dạ, em đang tìm ${cmd.query}")
                    scope.launch {
                        try {
                            val resolved = resolveOpenMovieScreen(repository, cmd.query)
                            if (resolved != null) {
                                onNavigateScreen(resolved.second, "Dạ, đang mở phim ${resolved.first}")
                            } else {
                                val matchedCh = VoiceCommandParser.matchTvChannel(cmd.query, channels)
                                if (matchedCh != null) {
                                    onNavigateScreen(
                                        buildChannelPlayerScreen(matchedCh.channel),
                                        "Dạ, đang mở kênh ${matchedCh.channel.name}"
                                    )
                                } else {
                                    launchYouTubeSearch(appContext, cmd.query)
                                    speak("YouTube: ${cmd.query.uppercase()}", "Dạ, em mở ${cmd.query} trên YouTube cho anh") {
                                        onExternalActionDone()
                                    }
                                }
                            }
                        } catch (_: Exception) {
                            launchYouTubeSearch(appContext, cmd.query)
                            speak("YouTube: ${cmd.query.uppercase()}", "Dạ, em mở ${cmd.query} trên YouTube cho anh") {
                                onExternalActionDone()
                            }
                        }
                    }
                }
                is VoiceCommand.SearchMovie -> {
                    onNavigateScreen(AppScreen.SearchQuery(cmd.query), "Dạ, đang tìm kiếm ${cmd.query}")
                }
                is VoiceCommand.BrowseCategory -> {
                    onNavigateScreen(AppScreen.CategoryHome(cmd.categoryId), "Dạ, đang mở danh mục ${cmd.categoryName}")
                }
                VoiceCommand.ContinueWatching -> {
                    val lastItem = WatchHistoryManager.getHistory(appContext).firstOrNull()
                    if (lastItem == null) {
                        speak("Chưa có lịch sử xem", "Dạ anh chưa có bộ phim nào đang xem dở ạ") {
                            onExternalActionDone()
                        }
                    } else {
                        val target = AppScreen.Player(
                            slug = lastItem.slug,
                            movieTitle = lastItem.movieTitle,
                            episodeName = lastItem.episodeName,
                            streamUrl = lastItem.streamUrl,
                            posterUrl = lastItem.posterUrl,
                            subtitleUrl = null,
                            initialPositionMs = lastItem.positionMs
                        )
                        onNavigateScreen(target, "Dạ, mở tiếp ${lastItem.movieTitle}, ${lastItem.episodeName}")
                    }
                }
                is VoiceCommand.SwitchDubbingMode -> {
                    val msg = when (cmd.preferDub) {
                        true -> "Chuyển bản Thuyết Minh"
                        false -> "Chuyển bản Vietsub"
                        null -> "Đổi nguồn ngôn ngữ"
                    }
                    speak(msg, "Dạ, lệnh chuyển bản phát dùng khi đang xem phim anh nhé") {
                        onExternalActionDone()
                    }
                }
                VoiceCommand.AskFootballAdvisor -> {
                    voiceManager.reportProcessing("Đang kiểm tra lịch bóng đá hôm nay...")
                    ttsAssistant.speak("Dạ, để em kiểm tra lịch bóng đá hôm nay cho anh")
                    scope.launch {
                        val sports = AppCacheManager.cachedTvSports?.takeIf { it.matches.isNotEmpty() || it.channels.isNotEmpty() }
                            ?: kotlinx.coroutines.withTimeoutOrNull(3500L) {
                                try { repository.getTvAndSportsData() } catch (_: Exception) { null }
                            } ?: com.duytv.app.data.TvSportsData()
                        val activeMatches = sports.matches.mapNotNull { m ->
                            val st = com.duytv.app.data.MatchStateHelper.calculateMatchState(m.kickoffTime)
                            if (st.status == com.duytv.app.data.MatchStatus.FINISHED) null else m to st
                        }
                        val liveMatches = activeMatches.filter { it.second.status == com.duytv.app.data.MatchStatus.LIVE }
                        val liveCount = liveMatches.size
                        val lowerRaw = rawQuery.lowercase()
                        val isDirectWatchIntent = lowerRaw.contains("bật") || lowerRaw.contains("mở") ||
                            lowerRaw.contains("xem") || lowerRaw.contains("chiếu") || lowerRaw.contains("phát")

                        if (isDirectWatchIntent && liveMatches.isNotEmpty()) {
                            val playableMatch = liveMatches.firstOrNull { (m, _) ->
                                m.streams.any { it.streamUrl.isNotBlank() }
                            }?.first
                            if (playableMatch != null) {
                                val allUrls = playableMatch.streams.map { it.streamUrl }.filter { it.isNotBlank() }.distinct()
                                val primaryStream = allUrls.first()
                                val backups = allUrls.drop(1)
                                val ttsMsg = "Dạ anh Duy, đang trực tiếp trận ${playableMatch.homeTeam} gặp ${playableMatch.awayTeam}. Em mở cho anh xem ngay nhé!"
                                GeminiVoiceClient.recordTurn(rawQuery, ttsMsg)
                                val playerScreen = AppScreen.Player(
                                    slug = "match-${playableMatch.id}",
                                    movieTitle = "${playableMatch.homeTeam} vs ${playableMatch.awayTeam}",
                                    episodeName = playableMatch.tournament.ifBlank { "Trực Tiếp" },
                                    streamUrl = primaryStream,
                                    posterUrl = playableMatch.logo ?: playableMatch.awayLogo,
                                    subtitleUrl = null,
                                    initialPositionMs = 0L,
                                    backupUrls = backups,
                                    episodes = emptyList()
                                )
                                onNavigateScreen(playerScreen, ttsMsg)
                                return@launch
                            }
                        }
                        val sportsChannels = (sports.channels + channels).filter { ch ->
                            val g = ch.groupTitle.uppercase()
                            val n = ch.name.uppercase()
                            g.contains("THỂ THAO") || g.contains("SPORTS") || n.contains("ON SPORTS") || n.contains("ON FOOTBALL") || n.contains("K+")
                        }.distinctBy { it.name }.take(5).joinToString(", ") { it.name }

                        val summaryForAi = if (activeMatches.isEmpty()) {
                            "Hiện chưa có trận bóng đá nào trong lịch phát sóng hôm nay. Các kênh thể thao đang có: ${sportsChannels.ifBlank { "ON Sports, ON Football, K+" }}."
                        } else {
                            val topList = activeMatches.take(6).joinToString("\n") { (m, st) ->
                                val tag = if (st.status == com.duytv.app.data.MatchStatus.LIVE) "ĐANG TRỰC TIẾP" else "Lúc ${m.kickoffTime}"
                                "- ${m.homeTeam} vs ${m.awayTeam} (${m.tournament}, $tag)"
                            }
                            "Có ${activeMatches.size} trận ($liveCount trận đang trực tiếp):\n$topList\nKênh thể thao: ${sportsChannels.ifBlank { "ON Sports, ON Football" }}"
                        }

                        val aiReply = GeminiVoiceClient.query(
                            userInput = "$rawQuery. Hãy trả lời anh Duy ngắn gọn 2 câu: hôm nay có bóng đá không, trận nào hấp dẫn nhất và mời anh xem ngay trên mục Bóng đá & TV.",
                            voiceContext = VoiceContext(liveSportsSummary = summaryForAi)
                        )?.ttsReply

                        val finalTts = if (!aiReply.isNullOrBlank()) {
                            aiReply
                        } else if (activeMatches.isEmpty()) {
                            "Dạ anh Duy, hôm nay chưa có trận bóng đá trực tiếp nào, nhưng có các kênh thể thao như ${sportsChannels.ifBlank { "ON Sports, ON Football" }}. Em mở mục Bóng đá và TV cho anh xem nhé!"
                        } else {
                            val top = activeMatches.first().first
                            "Dạ anh Duy, hôm nay có ${activeMatches.size} trận bóng đá, có $liveCount trận đang trực tiếp. Nổi bật là ${top.homeTeam} gặp ${top.awayTeam} giải ${top.tournament} lúc ${top.kickoffTime}. Em mở ngay mục Bóng đá cho anh chọn nhé!"
                        }
                        GeminiVoiceClient.recordTurn(rawQuery, finalTts)
                        onNavigateScreen(AppScreen.CategoryHome("tv-live"), finalTts)
                    }
                }
                is VoiceCommand.OpenApp -> {
                    if (cmd.target.contains("duytv", ignoreCase = true) || cmd.target.contains("duy tv", ignoreCase = true)) {
                        onNavigateScreen(AppScreen.Home, "Dạ, DuyTV sẵn sàng phục vụ anh Duy")
                    } else {
                        launchAppByQuery(appContext, cmd.target)
                        speak("Đang mở: ${cmd.target.uppercase()}", "Dạ, đang mở ứng dụng ${cmd.target}") {
                            onExternalActionDone()
                        }
                    }
                }
                is VoiceCommand.YouTubeSearch -> {
                    launchYouTubeSearch(appContext, cmd.query)
                    speak("YouTube: ${cmd.query.uppercase()}", "Dạ, đang tìm trên YouTube: ${cmd.query}") {
                        onExternalActionDone()
                    }
                }
                is VoiceCommand.OpenSetting -> {
                    launchSettingIntent(appContext, cmd.settingType)
                    speak("Đang mở cài đặt...", "Dạ, đang mở cài đặt") {
                        onExternalActionDone()
                    }
                }
                is VoiceCommand.AdjustVolume -> {
                    val newPct = applySystemVolumeAdjust(appContext, cmd.isIncrease, cmd.deltaPercent, cmd.scaleFactor)
                    val uiMsg = if (newPct >= 0) "Âm lượng: $newPct%" else if (cmd.isIncrease) "Đã tăng âm lượng" else "Đã giảm âm lượng"
                    val phrase = when {
                        newPct >= 0 && cmd.isIncrease -> "Dạ, em đã tăng âm lượng lên $newPct phần trăm cho anh rồi ạ"
                        newPct >= 0 -> "Dạ, em đã giảm âm lượng xuống $newPct phần trăm cho anh ạ"
                        cmd.isIncrease -> "Dạ, đã tăng âm lượng rồi anh nhé"
                        else -> "Dạ, đã giảm âm lượng cho anh ạ"
                    }
                    speak(uiMsg, phrase) {
                        onExternalActionDone()
                    }
                }
                is VoiceCommand.SetVolumePercent -> {
                    val newPct = applySystemVolumeTarget(appContext, cmd.percent, cmd.directionHint)
                    val shown = if (newPct >= 0) newPct else cmd.percent
                    speak("Âm lượng $shown%", "Dạ, em đã chỉnh âm lượng về $shown phần trăm cho anh ạ") {
                        onExternalActionDone()
                    }
                }
                VoiceCommand.ToggleMute -> {
                    toggleSystemMute(appContext)
                    speak("Đã bật/tắt tiếng", "Dạ, đã bật tắt tiếng") {
                        onExternalActionDone()
                    }
                }
                is VoiceCommand.SwitchHdmiInput -> {
                    val switched = switchTvInput(appContext, cmd.inputQuery)
                    if (switched != null) {
                        speak("Chuyển cổng: $switched", "Dạ, đang chuyển sang $switched") {
                            onExternalActionDone()
                        }
                    } else {
                        speak("Chưa tìm thấy cổng ${cmd.inputQuery}", "Dạ, TV chưa nhận hoặc không tìm thấy cổng ${cmd.inputQuery}") {
                            onExternalActionDone()
                        }
                    }
                }
                is VoiceCommand.GlobalMediaControl -> {
                    val keyCode = when (cmd.action) {
                        VoiceCommand.MediaKeyAction.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        VoiceCommand.MediaKeyAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
                        VoiceCommand.MediaKeyAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
                        VoiceCommand.MediaKeyAction.FAST_FORWARD -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                        VoiceCommand.MediaKeyAction.REWIND -> KeyEvent.KEYCODE_MEDIA_REWIND
                    }
                    dispatchGlobalMediaKey(appContext, keyCode)
                    speak("Đã điều khiển phát", "Dạ, xong rồi ạ") {
                        onExternalActionDone()
                    }
                }
                VoiceCommand.Pause, VoiceCommand.Resume -> {
                    dispatchGlobalMediaKey(appContext, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    val label = if (cmd is VoiceCommand.Pause) "Đã tạm dừng" else "Đang phát tiếp"
                    speak(label, "Dạ, $label") {
                        onExternalActionDone()
                    }
                }
                is VoiceCommand.UiClickText -> {
                    val clicked = DuyVoiceAccessibilityService.clickNodeByText(cmd.targetText)
                    if (clicked) {
                        speak("Đã bấm: ${cmd.targetText}", "Dạ, đã bấm ${cmd.targetText}") {
                            onExternalActionDone()
                        }
                    } else {
                        speak("Không thấy nút ${cmd.targetText}", "Dạ, trên màn hình không có mục ${cmd.targetText}") {
                            onExternalActionDone()
                        }
                    }
                }
                is VoiceCommand.UiScroll -> {
                    DuyVoiceAccessibilityService.scrollWindow(cmd.forward)
                    val msg = if (cmd.forward) "Đã cuộn xuống" else "Đã cuộn lên"
                    speak(msg, "Dạ, $msg") {
                        onExternalActionDone()
                    }
                }
                is VoiceCommand.RenameDevice -> {
                    val saved = HardwareOptimizer.saveCustomDeviceName(appContext, cmd.newName)
                    LanCommandReceiver.announceDevicePresence(appContext)
                    speak("Tên thiết bị: $saved", "Dạ, em đã đổi tên thiết bị này thành $saved rồi ạ") {
                        onExternalActionDone()
                    }
                }
                is VoiceCommand.SystemAction -> {
                    when (cmd.type) {
                        VoiceCommand.SystemActionType.HOME -> {
                            val wentHome = DuyVoiceAccessibilityService.performTvGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                            if (!wentHome) {
                                onSystemHome()
                            }
                            speak("Về trang chủ", "Dạ, về trang chủ") {
                                if (wentHome) onExternalActionDone()
                            }
                        }
                        VoiceCommand.SystemActionType.POWER -> {
                            speak("Tắt màn hình", "Dạ, tạm nghỉ màn hình") {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                                    DuyVoiceAccessibilityService.performTvGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                                ) {
                                    onExternalActionDone()
                                } else {
                                    onSystemHome()
                                }
                            }
                        }
                        VoiceCommand.SystemActionType.WAKEUP -> {
                            try {
                                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                                @Suppress("DEPRECATION")
                                val wl = pm?.newWakeLock(
                                    android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                                    android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or
                                    android.os.PowerManager.ON_AFTER_RELEASE,
                                    "DuyTV:ScreenWakeUpAction"
                                )
                                wl?.acquire(3000L)
                            } catch (_: Exception) {}
                            speak("Bật màn hình", "Dạ, đã bật màn hình cho anh") {
                                onExternalActionDone()
                            }
                        }
                        VoiceCommand.SystemActionType.BACK -> {
                            val wentBack = DuyVoiceAccessibilityService.performTvGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
                            if (!wentBack) {
                                onSystemBack()
                            }
                            speak("Quay lại", "Dạ, quay lại") {
                                if (wentBack) onExternalActionDone()
                            }
                        }
                        VoiceCommand.SystemActionType.RECENTS -> {
                            DuyVoiceAccessibilityService.performTvGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS)
                            speak("Ứng dụng gần đây", "Dạ, mở đa nhiệm") {
                                onExternalActionDone()
                            }
                        }
                        VoiceCommand.SystemActionType.QUICK_SETTINGS -> {
                            DuyVoiceAccessibilityService.performTvGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                            speak("Cài đặt nhanh", "Dạ, mở bảng điều khiển nhanh") {
                                onExternalActionDone()
                            }
                        }
                        VoiceCommand.SystemActionType.SCREENSHOT -> {
                            // Ẩn VoiceOverlay trước khi chụp 180ms để ảnh chụp màn hình sạch 100%, không bị dính thanh mic!
                            voiceManager.cancel()
                            onExternalActionDone()
                            scope.launch {
                                delay(180L)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                    DuyVoiceAccessibilityService.performTvGlobalAction(AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                                }
                                ttsAssistant.speak("Dạ, đã chụp màn hình")
                            }
                        }
                    }
                }
                is VoiceCommand.Unknown -> {
                    val rawLower = cmd.rawText.lowercase().trim()
                    val isExplicitYt = rawLower.contains("youtube") || rawLower.contains("karaoke") ||
                        rawLower.contains("nhạc") || rawLower.contains("ca sĩ") || rawLower.contains("bài hát") ||
                        rawLower.contains("remix") || rawLower.contains("cover") || rawLower.contains("mv ")

                    if (isTvIntentQuery(rawLower)) {
                        val matched = VoiceCommandParser.matchTvChannel(rawLower, channels)
                        if (matched != null) {
                            onNavigateScreen(
                                buildChannelPlayerScreen(matched.channel),
                                "Dạ, đang mở kênh ${matched.channel.name}"
                            )
                        } else if (channels.isNotEmpty()) {
                            onNavigateScreen(
                                buildChannelPlayerScreen(channels[0]),
                                "Dạ, đang mở truyền hình cho anh"
                            )
                        } else {
                            onExternalActionDone()
                        }
                    } else if (isExplicitYt) {
                        launchYouTubeSearch(appContext, cmd.rawText)
                        speak("YouTube: ${cmd.rawText.uppercase()}", "Dạ, em mở nội dung này trên YouTube cho anh") {
                            onExternalActionDone()
                        }
                    } else if (rawLower.contains("phim") || rawLower.length >= 3) {
                        val movieQuery = cmd.rawText.replace(
                            Regex("^(?:tìm phim|xem phim|mở phim|bật phim|coi phim)\\s+", RegexOption.IGNORE_CASE),
                            ""
                        ).trim()
                        runAppCommand(VoiceCommand.OpenMovie(movieQuery.ifBlank { cmd.rawText }))
                    } else {
                        speak("Chưa rõ lệnh", "Dạ, em chưa hiểu câu lệnh này, anh Duy nói lại giúp em nhé") {
                            onExternalActionDone()
                        }
                    }
                }
                VoiceCommand.ToggleNightMode -> {
                    val nextMode = !AppCacheManager.getPreferredNightMode(appContext)
                    AppCacheManager.savePreferredNightMode(appContext, nextMode)
                    val msg = if (nextMode) "Chế độ dịu mắt: BẬT" else "Chế độ dịu mắt: TẮT"
                    speak(msg, "Dạ, đã ${if (nextMode) "bật chế độ dịu mắt ban đêm" else "tắt chế độ dịu mắt"}") {
                        onExternalActionDone()
                    }
                }
                else -> {
                    speak("Dùng khi đang phát video", "Dạ, lệnh này dùng khi đang phát phim hoặc tivi ạ") {
                        onExternalActionDone()
                    }
                }
            }
        }

        fun mapAiStepToCommand(step: GeminiVoiceAction): VoiceCommand? {
            val target = step.target?.lowercase()?.trim().orEmpty()
            val q = step.query?.trim().orEmpty()
            return when (step.action) {
                "open_app" -> if (target.isNotBlank() || q.isNotBlank()) VoiceCommand.OpenApp(target.ifBlank { q }) else null
                "open_setting" -> {
                    val st = when {
                        target.contains("wifi") -> VoiceCommand.SettingType.WIFI
                        target.contains("bluetooth") -> VoiceCommand.SettingType.BLUETOOTH
                        target.contains("sound") || target.contains("âm") -> VoiceCommand.SettingType.SOUND
                        target.contains("display") || target.contains("màn") -> VoiceCommand.SettingType.DISPLAY
                        target.contains("app") || target.contains("ứng dụng") -> VoiceCommand.SettingType.APPS
                        target.contains("date") || target.contains("giờ") -> VoiceCommand.SettingType.DATE
                        target.contains("access") || target.contains("trợ năng") -> VoiceCommand.SettingType.ACCESSIBILITY
                        else -> VoiceCommand.SettingType.SYSTEM
                    }
                    VoiceCommand.OpenSetting(st)
                }
                "set_volume_percent" -> target.filter { it.isDigit() }.toIntOrNull()?.let { VoiceCommand.SetVolumePercent(it.coerceIn(0, 100)) }
                "adjust_volume" -> {
                    val signedDelta = Regex("^([+-])(\\d{1,3})$").find(target)
                    when {
                        target.contains("mute") -> VoiceCommand.ToggleMute
                        target.contains("half") -> VoiceCommand.AdjustVolume(isIncrease = false, deltaPercent = 50, scaleFactor = 0.5f)
                        target.contains("double") -> VoiceCommand.AdjustVolume(isIncrease = true, deltaPercent = 100, scaleFactor = 2.0f)
                        signedDelta != null -> {
                            val inc = signedDelta.groupValues[1] == "+"
                            val pct = signedDelta.groupValues[2].toInt().coerceIn(1, 100)
                            VoiceCommand.AdjustVolume(isIncrease = inc, deltaPercent = pct)
                        }
                        target.contains("down") -> VoiceCommand.AdjustVolume(false)
                        else -> VoiceCommand.AdjustVolume(true)
                    }
                }
                "switch_hdmi" -> VoiceCommand.SwitchHdmiInput(target.ifBlank { q }.ifBlank { "hdmi" })
                "media_control" -> {
                    val act = when {
                        target.contains("next") -> VoiceCommand.MediaKeyAction.NEXT
                        target.contains("prev") -> VoiceCommand.MediaKeyAction.PREVIOUS
                        target.contains("fast") || target.contains("forward") -> VoiceCommand.MediaKeyAction.FAST_FORWARD
                        target.contains("rewind") -> VoiceCommand.MediaKeyAction.REWIND
                        else -> VoiceCommand.MediaKeyAction.PLAY_PAUSE
                    }
                    VoiceCommand.GlobalMediaControl(act)
                }
                "system_action" -> {
                    val sysType = when {
                        target.contains("wake") || target.contains("open") || target.contains("on") -> VoiceCommand.SystemActionType.WAKEUP
                        target.contains("back") -> VoiceCommand.SystemActionType.BACK
                        target.contains("power") || target.contains("lock") -> VoiceCommand.SystemActionType.POWER
                        target.contains("recent") -> VoiceCommand.SystemActionType.RECENTS
                        target.contains("quick") -> VoiceCommand.SystemActionType.QUICK_SETTINGS
                        target.contains("screen") -> VoiceCommand.SystemActionType.SCREENSHOT
                        else -> VoiceCommand.SystemActionType.HOME
                    }
                    VoiceCommand.SystemAction(sysType)
                }
                "ui_click" -> if (target.isNotBlank() || q.isNotBlank()) VoiceCommand.UiClickText(target.ifBlank { q }) else null
                "ui_scroll" -> VoiceCommand.UiScroll(forward = !target.contains("up"))
                "night_mode" -> VoiceCommand.ToggleNightMode
                "playback_control" -> {
                    val subQ = q.ifBlank { target }
                    val parsed = VoiceCommandParser.parse(subQ, channels)
                    if (parsed !is VoiceCommand.Unknown) parsed else null
                }
                "sleep_timer" -> {
                    val mins = target.filter { it.isDigit() }.toIntOrNull() ?: 30
                    VoiceCommand.SetSleepTimer(mins, "Hẹn giờ tắt sau $mins phút")
                }
                else -> null
            }
        }

        suspend fun executeAiAction(aiAction: GeminiVoiceAction) {
            val steps = aiAction.actions.ifEmpty { listOf(aiAction) }
            val tts = aiAction.ttsReply
            if (steps.size > 1) {
                if (!tts.isNullOrBlank()) {
                    speak(tts, tts)
                }
                var hasAsyncNavigation = false
                for (step in steps) {
                    val mapped = mapAiStepToCommand(step)
                    if (mapped != null) {
                        when (mapped) {
                            is VoiceCommand.SetVolumePercent -> applySystemVolumeTarget(appContext, mapped.percent, mapped.directionHint)
                            is VoiceCommand.AdjustVolume -> applySystemVolumeAdjust(appContext, mapped.isIncrease, mapped.deltaPercent, mapped.scaleFactor)
                            VoiceCommand.ToggleMute -> toggleSystemMute(appContext)
                            is VoiceCommand.OpenApp -> launchAppByQuery(appContext, mapped.target)
                            is VoiceCommand.OpenSetting -> launchSettingIntent(appContext, mapped.settingType)
                            is VoiceCommand.SwitchHdmiInput -> switchTvInput(appContext, mapped.inputQuery)
                            is VoiceCommand.UiClickText -> DuyVoiceAccessibilityService.clickNodeByText(mapped.targetText)
                            is VoiceCommand.UiScroll -> DuyVoiceAccessibilityService.scrollWindow(mapped.forward)
                            VoiceCommand.ToggleNightMode -> {
                                val nextMode = !AppCacheManager.getPreferredNightMode(appContext)
                                AppCacheManager.savePreferredNightMode(appContext, nextMode)
                            }
                            else -> runAppCommand(mapped)
                        }
                    } else if (step.action == "playback_control") {
                        val subQ = step.query ?: step.target ?: rawQuery
                        val reParsed = VoiceCommandParser.parse(subQ, channels)
                        if (reParsed !is VoiceCommand.Unknown) {
                            runAppCommand(reParsed)
                        }
                    } else if (step.action == "sleep_timer") {
                        val mins = step.target?.filter { it.isDigit() }?.toIntOrNull() ?: 30
                        runAppCommand(VoiceCommand.SetSleepTimer(mins, "Hẹn giờ tắt sau $mins phút"))
                    } else if (step.action == "play_tv") {
                        val q = step.query ?: rawQuery
                        VoiceCommandParser.matchTvChannel(q, channels)?.let {
                            hasAsyncNavigation = true
                            onNavigateScreen(buildChannelPlayerScreen(it.channel), null)
                        }
                    } else if (step.action == "play_movie") {
                        val q = step.query ?: rawQuery
                        hasAsyncNavigation = true
                        runAppCommand(VoiceCommand.OpenMovie(q))
                    } else if (step.action == "search_youtube") {
                        launchYouTubeSearch(appContext, step.query ?: rawQuery)
                    }
                    delay(250)
                }
                if (!hasAsyncNavigation) {
                    onExternalActionDone()
                }
                return
            }

            val primaryStep = steps.first()
            val mapped = mapAiStepToCommand(primaryStep)
            if (mapped != null) {
                if (!tts.isNullOrBlank()) {
                    when (mapped) {
                        is VoiceCommand.SetVolumePercent -> {
                            applySystemVolumeTarget(appContext, mapped.percent, mapped.directionHint)
                            speak(tts, tts) { onExternalActionDone() }
                        }
                        is VoiceCommand.AdjustVolume -> {
                            applySystemVolumeAdjust(appContext, mapped.isIncrease, mapped.deltaPercent, mapped.scaleFactor)
                            speak(tts, tts) { onExternalActionDone() }
                        }
                        VoiceCommand.ToggleMute -> {
                            toggleSystemMute(appContext)
                            speak(tts, tts) { onExternalActionDone() }
                        }
                        is VoiceCommand.OpenApp -> {
                            if (mapped.target.contains("duytv", ignoreCase = true) || mapped.target.contains("duy tv", ignoreCase = true)) {
                                onNavigateScreen(AppScreen.Home, tts)
                            } else {
                                launchAppByQuery(appContext, mapped.target)
                                speak(tts, tts) { onExternalActionDone() }
                            }
                        }
                        is VoiceCommand.OpenSetting -> {
                            launchSettingIntent(appContext, mapped.settingType)
                            speak(tts, tts) {
                                onExternalActionDone()
                            }
                        }
                        is VoiceCommand.SwitchHdmiInput -> {
                            switchTvInput(appContext, mapped.inputQuery)
                            speak(tts, tts) { onExternalActionDone() }
                        }
                        is VoiceCommand.UiClickText -> {
                            DuyVoiceAccessibilityService.clickNodeByText(mapped.targetText)
                            speak(tts, tts) { onExternalActionDone() }
                        }
                        is VoiceCommand.UiScroll -> {
                            DuyVoiceAccessibilityService.scrollWindow(mapped.forward)
                            speak(tts, tts) { onExternalActionDone() }
                        }
                        VoiceCommand.ToggleNightMode -> {
                            val nextMode = !AppCacheManager.getPreferredNightMode(appContext)
                            AppCacheManager.savePreferredNightMode(appContext, nextMode)
                            speak(tts, tts) { onExternalActionDone() }
                        }
                        else -> runAppCommand(mapped)
                    }
                } else {
                    runAppCommand(mapped)
                }
                return
            }

            when (primaryStep.action) {
                "search_youtube" -> {
                    val q = primaryStep.query ?: rawQuery
                    launchYouTubeSearch(appContext, q)
                    speak("YouTube: ${q.uppercase()}", tts ?: "Dạ, em mở trên YouTube cho anh") {
                        onExternalActionDone()
                    }
                }
                "play_tv" -> {
                    val q = primaryStep.query ?: rawQuery
                    val matched = VoiceCommandParser.matchTvChannel(q, channels)
                    if (matched != null) {
                        onNavigateScreen(
                            buildChannelPlayerScreen(matched.channel),
                            tts ?: "Dạ, đang mở kênh ${matched.channel.name}"
                        )
                    } else {
                        runAppCommand(localCmd)
                    }
                }
                "play_movie" -> {
                    val q = primaryStep.query ?: rawQuery
                    runAppCommand(VoiceCommand.OpenMovie(q))
                }
                "chat" -> {
                    val reply = tts ?: "Dạ, em nghe đây anh Duy"
                    com.duytv.app.MainActivity.showFamilyNotification("🤖 $reply")
                    speak(reply, reply) {
                        onExternalActionDone()
                    }
                }
                "playback_control" -> {
                    val fallbackText = primaryStep.query ?: rawQuery
                    val reParsedCmd = VoiceCommandParser.parse(fallbackText, channels)
                    if (reParsedCmd !is VoiceCommand.Unknown) {
                        runAppCommand(reParsedCmd)
                    } else {
                        runAppCommand(localCmd)
                    }
                }
                else -> runAppCommand(localCmd)
            }
        }

        if (localCmd !is VoiceCommand.Unknown) {
            GeminiVoiceClient.recordTurn(rawQuery, localCmd::class.simpleName ?: "Executed")
            runAppCommand(localCmd)
        } else {
            val instantAnswer = QuickAiAnswerResolver.tryLocalAnswer(rawQuery)
            if (instantAnswer != null) {
                com.duytv.app.MainActivity.showFamilyNotification(instantAnswer)
                speak(instantAnswer, instantAnswer) {
                    onExternalActionDone()
                }
                return
            }
            voiceManager.reportProcessing("🤖 Đang hỏi Trợ lý AI DuyTV...")
            scope.launch {
                val screenSnap = DuyVoiceAccessibilityService.captureScreenContext()
                val liveContext = VoiceContext(
                    activePackage = screenSnap.activePackage,
                    screenLabels = screenSnap.visibleLabels,
                    volumePercent = getSystemVolumePercent(appContext)
                )
                val aiAction = GeminiVoiceClient.query(rawQuery, liveContext)
                if (aiAction != null) {
                    executeAiAction(aiAction)
                } else {
                    runAppCommand(localCmd)
                }
            }
        }
    }
}
