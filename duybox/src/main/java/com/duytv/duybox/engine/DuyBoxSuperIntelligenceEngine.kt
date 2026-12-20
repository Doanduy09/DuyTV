package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.icu.util.ChineseCalendar
import android.media.audiofx.DynamicsProcessing
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.textclassifier.TextClassificationManager
import android.view.textclassifier.TextClassifier
import android.view.textclassifier.TextLinks
import com.duytv.duybox.DuyBoxNativeAiVoiceDispatchActivity
import com.duytv.duybox.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * DuyBoxSuperIntelligenceEngine (v5.7.0 — Karpathy Anti-Bloat):
 * Hợp nhất toàn bộ hệ sinh thái AI có sẵn trên điện thoại (Google Gemini, Assistant Media Actions,
 * Android System Intelligence Neural NLU `com.google.android.as`, Samsung Galaxy AI `com.samsung.android.scs`,
 * Bixby & Modes/Routines Dynamic Shortcuts) với 4 siêu năng lực vượt chuẩn Apple TV 4K & Google TV Streamer:
 * 1) InSight Live Metadata & Movie Deep Dive ("phim này nói về gì", "diễn viên phim đang xem là ai") + WebVTT cue.
 * 2) AI Enhance Dialogue ("bật rõ lời thoại" / "tiếng diễn viên nhỏ quá") qua DSP phần cứng `DynamicsProcessing` 5 băng tần.
 * 3) Temporal Habit Learning AI: tự học kênh/nội dung quen xem theo từng Phòng Tivi & 4 khung giờ trong ngày.
 * 4) Tri thức phòng khách 0-Key chiếu thẳng lên màn hình Tivi 2560x1440 (Thời tiết thực tế Open-Meteo & Âm lịch Việt Nam)
 *    ngay cả khi màn hình điện thoại đang TẮT ĐEN 0-nit!
 */
object DuyBoxSuperIntelligenceEngine {
    private const val TAG = "DuyBoxSuperAI"
    private const val PREFS = "duybox_super_ai_v570_prefs"
    private const val KEY_HABITS_JSON = "temporal_watch_habits_json"
    private const val KEY_DIALOGUE_BOOST = "ai_dialogue_boost_enabled"
    private const val KEY_NIGHT_DRC = "ai_night_drc_enabled"
    private const val MAX_HABIT_ENTRIES = 48

    private val aiBgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val fastWeatherClient = OkHttpClient.Builder()
        .dns(ZeroAppTvCasterEngine.smartPublicDns)
        .connectTimeout(1400, TimeUnit.MILLISECONDS)
        .readTimeout(1800, TimeUnit.MILLISECONDS)
        .callTimeout(2400, TimeUnit.MILLISECONDS)
        .build()

    data class AmbientWeatherBadge(
        val tempC: String,
        val feelsC: String,
        val conditionVi: String,
        val cityVi: String,
        val weatherCode: Int,
        val fetchedAtMs: Long,
        val isLive: Boolean
    )

    @Volatile private var cachedAmbientWeather: AmbientWeatherBadge? = null
    private val ambientWeatherInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    fun peekOrRefreshAmbientWeather(): AmbientWeatherBadge {
        val now = System.currentTimeMillis()
        val cur = cachedAmbientWeather
        if (cur == null || now - cur.fetchedAtMs >= 30 * 60_000L) {
            if (ambientWeatherInFlight.compareAndSet(false, true)) {
                aiBgScope.launch {
                    try {
                        val city = VnCityCoord("TP. Hồ Chí Minh", 10.8231, 106.6297)
                        val url = "https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}" +
                            "&current=temperature_2m,apparent_temperature,weather_code&timezone=Asia%2FHo_Chi_Minh&forecast_days=1"
                        val req = Request.Builder().url(url).get().build()
                        fastWeatherClient.newCall(req).execute().use { res ->
                            if (res.isSuccessful) {
                                val raw = res.body?.string().orEmpty()
                                if (!ZeroAppTvCasterEngine.isIspHtmlBlockPageResponse(res.header("Content-Type"), raw)) {
                                    val cObj = JSONObject(raw).optJSONObject("current")
                                    if (cObj != null) {
                                        val t = String.format(Locale.US, "%.0f", cObj.optDouble("temperature_2m", 27.0))
                                        val f = String.format(Locale.US, "%.0f", cObj.optDouble("apparent_temperature", 29.0))
                                        val wCode = cObj.optInt("weather_code", 1)
                                        val compactCond = when (wCode) {
                                            0 -> "Quang đãng"
                                            1, 2 -> "Ít mây"
                                            3 -> "Nhiều mây"
                                            45, 48 -> "Sương nhẹ"
                                            51, 53, 55 -> "Mưa phùn"
                                            61, 63, 65, 80, 81, 82 -> "Mưa rào"
                                            95, 96, 99 -> "Mưa dông"
                                            else -> "Dịu mát"
                                        }
                                        cachedAmbientWeather = AmbientWeatherBadge(
                                            tempC = "${t}°C",
                                            feelsC = "${f}°C",
                                            conditionVi = compactCond,
                                            cityVi = "TP.HCM",
                                            weatherCode = wCode,
                                            fetchedAtMs = System.currentTimeMillis(),
                                            isLive = true
                                        )
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        ambientWeatherInFlight.set(false)
                    }
                }
            }
        }
        return cur ?: run {
            val month = Calendar.getInstance(TimeZone.getTimeZone("GMT+7")).get(Calendar.MONTH) + 1
            val (tDef, cDef) = when (month) {
                12, 1, 2 -> "24°C" to "Trời se mát dễ chịu"
                3, 4, 5 -> "29°C" to "Nắng nhẹ quang đãng"
                6, 7, 8 -> "28°C" to "Mây nhẹ mát mẻ"
                else -> "26°C" to "Tiết thu dịu mát"
            }
            AmbientWeatherBadge(tDef, tDef, cDef, "Việt Nam", 1, 0L, isLive = false)
        }
    }

    @Volatile private var lastExternalAiCmd: String = ""
    @Volatile private var lastExternalAiMs: Long = 0L
    @Volatile private var activeDynamicsProcessing: DynamicsProcessing? = null
    @Volatile private var latestInSightOverlayText: String = "DuyBox Ultra Super-AI Sẵn Sàng"

    enum class TimeOfDaySlot(val id: String, val labelVi: String) {
        MORNING("morning", "buổi sáng"),
        AFTERNOON("afternoon", "buổi chiều"),
        EVENING("evening", "buổi tối"),
        LATE_NIGHT("night", "đêm khuya")
    }

    data class WatchHabitEntry(
        val tvIp: String,
        val slotId: String,
        val command: String,
        val title: String,
        val count: Int,
        val lastWatchedMs: Long
    )

    fun currentInSightVttText(): String = latestInSightOverlayText

    fun buildWebVttSidecarPayload(cueText: String = latestInSightOverlayText): String {
        val clean = cueText.replace("\r", " ").replace("\n", " ").trim().ifBlank { "DuyBox Ultra AI" }
        return "WEBVTT\n\n00:00:00.000 --> 00:59:59.000 align:start position:5% line:88%\n$clean\n"
    }

    // ==================== 1. RED-TEAM EXTERNAL PHONE AI BRIDGE (GEMINI / ASSISTANT / BIXBY / ROUTINES) ====================

    /**
     * Làm sạch & chuẩn hóa câu lệnh từ Google Gemini / Google Assistant (`MEDIA_PLAY_FROM_SEARCH`) hoặc Bixby Routines:
     * - Chặn 100% URL lạ (`http://`, `https://`, `file://`, `javascript:`, `content://`) chống Intent Hijacking ép chiếu link độc hại!
     * - Tự động bồi động từ `"mở "` khi Gemini chỉ truyền danh từ thực thể (`media.name = "VTV3"` -> `"mở VTV3"`).
     */
    internal fun sanitizeAndNormalizeExternalAiQuery(rawQuery: String, explicitRoomToken: String = ""): String? {
        val strippedCtrl = rawQuery
            .replace(Regex("""[\u0000-\u001F\u007F]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .take(160)
        val cleanRoom = explicitRoomToken
            .replace(Regex("""[\u0000-\u001F\u007F]+"""), " ")
            .trim()
            .take(40)

        val lower = strippedCtrl.lowercase(Locale.ROOT)
        val blockedSchemes = listOf("http://", "https://", "file://", "javascript:", "content://", "intent://", "data:")
        if (blockedSchemes.any { lower.contains(it) }) return null

        if (strippedCtrl.isEmpty() && cleanRoom.isEmpty()) return ""

        val folded = DuyAiBrainEngine.foldVietnamese(strippedCtrl)
        val startsWithActionVerb = Regex(
            """^(?:mo|bat|tat|xem|chieu|phat|chuyen|tang|giam|dung|tam\s+dung|tua|lui|tim|ket\s+noi|doi|hen|kiem\s+tra|thoi\s+tiet|goi\s+y|hoi)\b"""
        ).containsMatchIn(folded)

        val baseCmd = when {
            strippedCtrl.isEmpty() -> "mở tivi $cleanRoom"
            startsWithActionVerb -> strippedCtrl
            else -> "mở $strippedCtrl"
        }
        return if (cleanRoom.isNotEmpty() && !DuyAiBrainEngine.foldVietnamese(baseCmd).contains(DuyAiBrainEngine.foldVietnamese(cleanRoom))) {
            "$baseCmd trên $cleanRoom"
        } else {
            baseCmd
        }
    }

    fun dispatchExternalPhoneAiCommandAsync(
        context: Context,
        rawQuery: String,
        explicitRoomToken: String = ""
    ) {
        val appCtx = context.applicationContext
        val sanitized = sanitizeAndNormalizeExternalAiQuery(rawQuery, explicitRoomToken)
        if (sanitized == null) {
            Log.w(TAG, "Blocked unsafe external AI query: '$rawQuery'")
            return
        }
        val effectiveCmd = sanitized.ifBlank {
            val ip = WirelessTvCastEngine.getActiveTargetIp(appCtx)
            recommendTopHabitForRoomAndHour(appCtx, ip)?.command ?: "mở kênh vtv1"
        }
        val now = System.currentTimeMillis()
        if (effectiveCmd.equals(lastExternalAiCmd, ignoreCase = true) && now - lastExternalAiMs < 2500L) {
            Log.i(TAG, "Skipped duplicate external AI loop command within 2.5s: '$effectiveCmd'")
            return
        }
        lastExternalAiCmd = effectiveCmd
        lastExternalAiMs = now

        VoiceAntiNoiseBridge.wakePhoneScreenBrieflyOnVoiceWake(appCtx)
        aiBgScope.launch {
            val out = VoiceAntiNoiseBridge.executeNaturalCommandDetailed(
                context = appCtx,
                rawText = effectiveCmd,
                requireWakeWord = false
            )
            Log.i(TAG, "External Phone AI executed '$effectiveCmd' -> ${out.uiBanner}")
            DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, "✨ AI Điện thoại: ${out.uiBanner}", autoClearMs = 5500L)
            if (out.spokenReply.isNotBlank()) {
                withContext(Dispatchers.Main) {
                    VoiceAntiNoiseBridge.speakVietnamese(appCtx, out.spokenReply)
                }
            }
        }
    }

    /**
     * Đồng bộ Dynamic Shortcuts cho Samsung Modes & Routines, Bixby và Google Gemini App Actions:
     * Mỗi Tivi trong nhà (Phòng Khách, Phòng Ngủ...) và kênh quen xem nhất của người dùng đều xuất hiện thành Action 1 chạm!
     */
    fun syncDynamicShortcutsForPhoneAi(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return
        val appCtx = context.applicationContext
        runCatching {
            val sm = appCtx.getSystemService(ShortcutManager::class.java) ?: return
            val rooms = BluetoothRemoteEngine.lockedRoomsFlow.value.take(3)
            val dynamicList = mutableListOf<ShortcutInfo>()
            for ((idx, room) in rooms.withIndex()) {
                val q = URLEncoder.encode("mở tivi ${room.tvName}", "UTF-8")
                val uri = Uri.parse("duybox://ai/command?q=$q")
                val intent = Intent(Intent.ACTION_VIEW, uri, appCtx, DuyBoxNativeAiVoiceDispatchActivity::class.java)
                dynamicList.add(
                    ShortcutInfo.Builder(appCtx, "duybox_dyn_room_$idx")
                        .setShortLabel("📺 ${room.tvName}".take(24))
                        .setLongLabel("Mở & kết nối Tivi ${room.tvName}")
                        .setIcon(Icon.createWithResource(appCtx, R.drawable.ic_duybox_banner))
                        .setIntent(intent)
                        .build()
                )
            }
            val topHabit = recommendTopHabitForRoomAndHour(appCtx, WirelessTvCastEngine.getActiveTargetIp(appCtx))
            if (topHabit != null && dynamicList.size < 4) {
                val q = URLEncoder.encode(topHabit.command, "UTF-8")
                val uri = Uri.parse("duybox://ai/command?q=$q")
                val intent = Intent(Intent.ACTION_VIEW, uri, appCtx, DuyBoxNativeAiVoiceDispatchActivity::class.java)
                dynamicList.add(
                    ShortcutInfo.Builder(appCtx, "duybox_dyn_habit_top")
                        .setShortLabel("⭐ ${topHabit.title}".take(24))
                        .setLongLabel("Mở nhanh theo thói quen: ${topHabit.title}")
                        .setIcon(Icon.createWithResource(appCtx, R.drawable.ic_duybox_banner))
                        .setIntent(intent)
                        .build()
                )
            }
            sm.dynamicShortcuts = dynamicList
        }
    }

    /**
     * Khai thác trực tiếp mạng Nơ-ron cục bộ `Android System Intelligence` (`com.google.android.as`) cài sẵn trong ROM
     * qua `TextClassificationManager` (0 tốn mạng, 0 cần API key) để trích xuất thực thể Thời gian / Địa điểm / Link.
     */
    fun extractNeuralEntitiesViaSystemIntelligence(context: Context, text: String): Map<String, List<String>> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || text.isBlank()) return emptyMap()
        return try {
            val tcm = context.applicationContext.getSystemService(TextClassificationManager::class.java) ?: return emptyMap()
            val classifier = tcm.textClassifier
            if (classifier == TextClassifier.NO_OP) return emptyMap()
            val req = TextLinks.Request.Builder(text.take(400)).build()
            val links = classifier.generateLinks(req)
            val result = LinkedHashMap<String, MutableList<String>>()
            for (link in links.links) {
                if (link.entityCount <= 0) continue
                val entityType = link.getEntity(0)
                val spanText = text.substring(link.start, link.end).trim()
                if (spanText.isNotEmpty()) {
                    result.getOrPut(entityType) { mutableListOf() }.add(spanText)
                }
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }

    // ==================== 2. TEMPORAL HABIT LEARNING AI (HỌC THÓI QUEN THEO KHUNG GIỜ & PHÒNG) ====================

    internal fun classifyTimeSlot(hour24: Int): TimeOfDaySlot = when (hour24.coerceIn(0, 23)) {
        in 5..10 -> TimeOfDaySlot.MORNING
        in 11..16 -> TimeOfDaySlot.AFTERNOON
        in 17..21 -> TimeOfDaySlot.EVENING
        else -> TimeOfDaySlot.LATE_NIGHT
    }

    internal fun updateHabitEntriesPure(
        existing: List<WatchHabitEntry>,
        tvIp: String,
        slotId: String,
        command: String,
        title: String,
        nowMs: Long
    ): List<WatchHabitEntry> {
        val cleanCmd = command.trim().lowercase(Locale.ROOT)
        val cleanTitle = title.trim().ifBlank { command.trim() }
        if (cleanCmd.isEmpty()) return existing
        val list = existing.toMutableList()
        val idx = list.indexOfFirst { it.tvIp == tvIp && it.slotId == slotId && it.command == cleanCmd }
        if (idx >= 0) {
            val prev = list[idx]
            list[idx] = prev.copy(title = cleanTitle, count = prev.count + 1, lastWatchedMs = nowMs)
        } else {
            list.add(WatchHabitEntry(tvIp, slotId, cleanCmd, cleanTitle, 1, nowMs))
        }
        return list
            .sortedWith(compareByDescending<WatchHabitEntry> { it.count }.thenByDescending { it.lastWatchedMs })
            .take(MAX_HABIT_ENTRIES)
    }

    internal fun pickBestHabitForSlotPure(
        entries: List<WatchHabitEntry>,
        tvIp: String,
        slotId: String
    ): WatchHabitEntry? {
        entries.filter { it.tvIp == tvIp && it.slotId == slotId }
            .maxWithOrNull(compareBy<WatchHabitEntry> { it.count }.thenBy { it.lastWatchedMs })
            ?.let { return it }
        entries.filter { it.slotId == slotId }
            .maxWithOrNull(compareBy<WatchHabitEntry> { it.count }.thenBy { it.lastWatchedMs })
            ?.let { return it }
        return entries.filter { it.tvIp == tvIp }
            .maxWithOrNull(compareBy<WatchHabitEntry> { it.count }.thenBy { it.lastWatchedMs })
    }

    private fun currentVietnamHour24(): Int {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+7"))
        return cal.get(Calendar.HOUR_OF_DAY)
    }

    fun recordWatchHabit(context: Context, tvIp: String, command: String, title: String) {
        val cleanIp = tvIp.trim().ifBlank { WirelessTvCastEngine.LOCAL_HOST_IP }
        val slot = classifyTimeSlot(currentVietnamHour24())
        val appCtx = context.applicationContext
        val updated = updateHabitEntriesPure(
            existing = loadHabitEntries(appCtx),
            tvIp = cleanIp,
            slotId = slot.id,
            command = command,
            title = title,
            nowMs = System.currentTimeMillis()
        )
        saveHabitEntries(appCtx, updated)
    }

    fun recommendTopHabitForRoomAndHour(
        context: Context,
        tvIp: String,
        hour24: Int = currentVietnamHour24()
    ): WatchHabitEntry? {
        val slot = classifyTimeSlot(hour24)
        return pickBestHabitForSlotPure(loadHabitEntries(context.applicationContext), tvIp.trim(), slot.id)
    }

    private fun loadHabitEntries(appCtx: Context): List<WatchHabitEntry> {
        return try {
            val raw = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_HABITS_JSON, "[]").orEmpty()
            val arr = JSONArray(raw)
            val out = ArrayList<WatchHabitEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    WatchHabitEntry(
                        tvIp = o.optString("ip"),
                        slotId = o.optString("slot"),
                        command = o.optString("cmd"),
                        title = o.optString("title"),
                        count = o.optInt("cnt", 1),
                        lastWatchedMs = o.optLong("ts", 0L)
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveHabitEntries(appCtx: Context, list: List<WatchHabitEntry>) {
        runCatching {
            val arr = JSONArray()
            for (e in list) {
                arr.put(
                    JSONObject()
                        .put("ip", e.tvIp)
                        .put("slot", e.slotId)
                        .put("cmd", e.command)
                        .put("title", e.title)
                        .put("cnt", e.count)
                        .put("ts", e.lastWatchedMs)
                )
            }
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_HABITS_JSON, arr.toString())
                .apply()
        }
    }

    // ==================== 3. APPLE TV 4K-GRADE INSIGHT & GOOGLE TV STREAMER ENHANCE DIALOGUE ====================

    fun isDialogueBoostEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_DIALOGUE_BOOST, false)

    fun isNightDrcEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_NIGHT_DRC, false)

    fun applyHardwareDialogueEnhancerToSession(
        context: Context,
        audioSessionId: Int,
        dialogueBoost: Boolean = isDialogueBoostEnabled(context),
        nightDrc: Boolean = isNightDrcEnabled(context)
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || audioSessionId <= 0) return false
        return try {
            runCatching { activeDynamicsProcessing?.release() }
            activeDynamicsProcessing = null
            if (!dialogueBoost && !nightDrc) return true

            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                1,
                false, 0,
                false, 0,
                true, 5,
                nightDrc
            ).build()
            val dp = DynamicsProcessing(0, audioSessionId, cfg)
            val eq = DynamicsProcessing.Eq(true, true, 5).apply {
                // 5 băng tần AI Vocal Clarity: cắt ù trầm <110Hz, nâng dải giọng nói con người 1.4kHz - 3.4kHz thêm +5.5dB!
                getBand(0).apply { isEnabled = true; cutoffFrequency = 110f; gain = if (dialogueBoost) -3.5f else -1.5f }
                getBand(1).apply { isEnabled = true; cutoffFrequency = 380f; gain = if (dialogueBoost) -1.0f else 0f }
                getBand(2).apply { isEnabled = true; cutoffFrequency = 1500f; gain = if (dialogueBoost) 4.8f else 1.5f }
                getBand(3).apply { isEnabled = true; cutoffFrequency = 3600f; gain = if (dialogueBoost) 5.5f else 2.0f }
                getBand(4).apply { isEnabled = true; cutoffFrequency = 12000f; gain = 1.2f }
            }
            dp.setPostEqAllChannelsTo(eq)
            if (nightDrc) {
                val lim = DynamicsProcessing.Limiter(true, true, 0, 2f, 45f, 4.0f, -4.5f, 0f)
                dp.setLimiterAllChannelsTo(lim)
            }
            dp.enabled = true
            activeDynamicsProcessing = dp
            true
        } catch (e: Exception) {
            Log.w(TAG, "DynamicsProcessing DSP attach skipped: ${e.message}")
            false
        }
    }

    internal fun buildMovieInSightSummary(
        detail: DuyBoxMovieCatalogEngine.MovieDetail,
        tvName: String,
        focusOnCast: Boolean = false
    ): Pair<String, String> {
        val s = detail.summary
        val castStr = detail.actors.filter { it.isNotBlank() }.take(4).joinToString(", ")
        val dirStr = detail.directors.filter { it.isNotBlank() }.take(2).joinToString(", ")
        val countryYear = listOfNotNull(
            detail.country.takeIf { it.isNotBlank() },
            s.year.takeIf { it > 1900 }?.toString(),
            s.episodeBadge.takeIf { it.isNotBlank() }
        ).joinToString(" · ")

        val shortPlot = detail.description
            .replace(Regex("""\s+"""), " ")
            .trim()
            .let { desc ->
                if (desc.length <= 210) desc
                else desc.take(210).substringBeforeLast(" ", desc.take(210)) + "..."
            }

        val hud = buildString {
            append("🎬 InSight [${s.title}]")
            if (countryYear.isNotBlank()) append(" ($countryYear)")
            if (castStr.isNotBlank()) append(" · Diễn viên: $castStr")
            else if (shortPlot.isNotBlank()) append(" · $shortPlot")
        }
        latestInSightOverlayText = hud

        val spoken = if (focusOnCast) {
            if (castStr.isNotBlank()) {
                val dirPart = if (dirStr.isNotBlank()) ", đạo diễn $dirStr" else ""
                "Dạ, phim ${s.title} trên $tvName có sự tham gia của các diễn viên: $castStr$dirPart ạ."
            } else {
                "Dạ, đang chiếu phim ${s.title} (${countryYear.ifBlank { "HD" }}) trên $tvName. ${shortPlot.take(150)}"
            }
        } else {
            val castPart = if (castStr.isNotBlank()) " Diễn viên chính gồm $castStr." else ""
            val plotPart = if (shortPlot.isNotBlank()) " Nội dung: $shortPlot" else ""
            "Dạ, phim ${s.title} (${countryYear.ifBlank { "FHD" }}) đang mở trên $tvName.$castPart$plotPart"
        }
        return hud to spoken
    }

    // ==================== 4. TRI THỨC PHÒNG KHÁCH 0-KEY (THỜI TIẾT THỰC TẾ & ÂM LỊCH VIỆT NAM) ====================

    private data class VnCityCoord(val displayName: String, val lat: Double, val lon: Double)

    private val VN_CITIES = listOf(
        "ha noi" to VnCityCoord("Hà Nội", 21.0285, 105.8542),
        "da nang" to VnCityCoord("Đà Nẵng", 16.0544, 108.2022),
        "can tho" to VnCityCoord("Cần Thơ", 10.0452, 105.7469),
        "hai phong" to VnCityCoord("Hải Phòng", 20.8449, 106.6881),
        "nha trang" to VnCityCoord("Nha Trang", 12.2388, 109.1967),
        "da lat" to VnCityCoord("Đà Lạt", 11.9404, 108.4583),
        "hue" to VnCityCoord("Huế", 16.4637, 107.5909),
        "vung tau" to VnCityCoord("Vũng Tàu", 10.3460, 107.0843),
        "bien hoa" to VnCityCoord("Biên Hòa", 10.9574, 106.8426),
        "phu quoc" to VnCityCoord("Phú Quốc", 10.2270, 103.9632)
    )

    internal fun describeWmoWeatherVi(code: Int): String = when (code) {
        0 -> "trời quang đãng, nắng đẹp"
        1, 2 -> "trời dịu mát, ít mây"
        3 -> "trời nhiều mây"
        45, 48 -> "có sương mù nhẹ"
        51, 53, 55 -> "có mưa phùn nhẹ"
        61, 63, 80, 81 -> "có mưa rào rải rác"
        65, 82 -> "mưa to"
        95, 96, 99 -> "có mưa dông"
        else -> "thời tiết ôn hòa"
    }

    internal fun parseOpenMeteoWeatherVi(cityName: String, rawJson: String): Pair<String, String>? {
        if (rawJson.isBlank()) return null
        return try {
            val root = JSONObject(rawJson)
            val cur = root.optJSONObject("current") ?: return null
            val temp = cur.optDouble("temperature_2m", Double.NaN)
            if (temp.isNaN()) return null
            val feels = cur.optDouble("apparent_temperature", temp)
            val hum = cur.optInt("relative_humidity_2m", 0)
            val code = cur.optInt("weather_code", 1)
            val rainProb = root.optJSONObject("daily")
                ?.optJSONArray("precipitation_probability_max")
                ?.optInt(0, -1) ?: -1
            val desc = describeWmoWeatherVi(code)
            val tempRound = String.format(Locale.US, "%.0f", temp)
            val feelsRound = String.format(Locale.US, "%.0f", feels)
            val rainBadge = if (rainProb >= 0) " · Khả năng mưa $rainProb%" else ""
            val hud = "🌤️ Thời tiết $cityName: ${tempRound}°C (cảm giác ${feelsRound}°C) · ${desc.replaceFirstChar { it.uppercase() }} · Độ ẩm $hum%$rainBadge"
            val rainSpoken = if (rainProb >= 35) ", khả năng có mưa khoảng $rainProb phần trăm" else ""
            val spoken = "Dạ, thời tiết $cityName hiện tại $desc, nhiệt độ $tempRound độ C, cảm giác thực tế $feelsRound độ, độ ẩm $hum phần trăm$rainSpoken ạ."
            hud to spoken
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun queryRealtimeVietnamWeather(foldedQuery: String): Pair<String, String>? = withContext(Dispatchers.IO) {
        val city = VN_CITIES.firstOrNull { (k, _) -> foldedQuery.contains(k) }?.second
            ?: VnCityCoord("TP. Hồ Chí Minh", 10.8231, 106.6297)
        val url = "https://api.open-meteo.com/v1/forecast?latitude=${city.lat}&longitude=${city.lon}" +
            "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code" +
            "&daily=precipitation_probability_max&timezone=Asia%2FHo_Chi_Minh&forecast_days=1"
        try {
            val req = Request.Builder().url(url).get().build()
            fastWeatherClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) null
                else parseOpenMeteoWeatherVi(city.displayName, res.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
    }

    internal fun buildVietnameseClockAndLunarSummary(now: Date = Date()): Pair<String, String> {
        val tz = TimeZone.getTimeZone("GMT+7")
        val timeStr = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = tz }.format(now)
        val solarCal = Calendar.getInstance(tz).apply { time = now }
        val dowVi = when (solarCal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> "Thứ Hai"
            Calendar.TUESDAY -> "Thứ Ba"
            Calendar.WEDNESDAY -> "Thứ Tư"
            Calendar.THURSDAY -> "Thứ Năm"
            Calendar.FRIDAY -> "Thứ Sáu"
            Calendar.SATURDAY -> "Thứ Bảy"
            else -> "Chủ Nhật"
        }
        val sDay = solarCal.get(Calendar.DAY_OF_MONTH)
        val sMonth = solarCal.get(Calendar.MONTH) + 1
        val sYear = solarCal.get(Calendar.YEAR)

        val (lDay, lMonth) = try {
            val cc = ChineseCalendar(android.icu.util.TimeZone.getTimeZone("GMT+7"), Locale("vi", "VN")).apply { time = now }
            cc.get(ChineseCalendar.DAY_OF_MONTH) to (cc.get(ChineseCalendar.MONTH) + 1)
        } catch (_: Exception) {
            11 to 11
        }
        val hud = "🗓️ $timeStr · $dowVi, $sDay/$sMonth/$sYear (Âm lịch: Mùng/Ngày $lDay tháng $lMonth)"
            .replace("Mùng/Ngày ", if (lDay <= 10) "Mùng " else "Ngày ")
        val lunarSpoken = if (lDay <= 10) "mùng $lDay tháng $lMonth âm lịch" else "ngày $lDay tháng $lMonth âm lịch"
        val spoken = "Dạ, bây giờ là ${timeStr.replace(":", " giờ ")} phút, $dowVi ngày $sDay tháng $sMonth dương lịch, tức $lunarSpoken ạ."
        return hud to spoken
    }

    // ==================== 5. BỘ ĐIỀU PHỐI GIỌNG NÓI SIÊU TRÍ TUỆ TỔNG HỢP ====================

    suspend fun tryHandleSuperIntelligenceVoice(
        context: Context,
        strippedText: String,
        targetIp: String,
        targetName: String
    ): VoiceAntiNoiseBridge.CommandExecutionOutcome? {
        val appCtx = context.applicationContext
        val f = DuyAiBrainEngine.foldVietnamese(strippedText)
        if (f.isEmpty()) return null

        // 0. Gemini Vision AI Siêu Phân Giải (1080p -> 2K / 4K / 8K / 12K theo Tivi) & AI Quản Trị Hệ Điều Hành Tivi
        DuyBoxAiSuperResAndOsGovernor.tryHandleVisionAiVoiceCommand(appCtx, strippedText, targetIp, targetName)?.let {
            return it
        }

        // A. Google TV Streamer "AI Enhance Dialogue" ("bật rõ lời thoại", "tiếng diễn viên nhỏ quá", "lời thoại khó nghe")
        val asksDialogueClear = f.contains("ro loi thoai") ||
            ((f.contains("loi thoai") || f.contains("tieng noi") || f.contains("tieng nhan vat") || f.contains("tieng dien vien")) &&
                (f.contains("nho") || f.contains("kho nghe") || f.contains("mat") || f.contains("bat") || f.contains("tang")))
        val asksTurnOffDialogue = f.contains("tat ro loi thoai") || f.contains("binh thuong am thanh")
        if (asksTurnOffDialogue || asksDialogueClear) {
            val enable = !asksTurnOffDialogue
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_DIALOGUE_BOOST, enable)
                .apply()
            DuyBoxHardwareCore.setSoundPreset(
                appCtx,
                if (enable) DuyBoxHardwareCore.SoundPreset.VOICE_CLEAR else DuyBoxHardwareCore.SoundPreset.STANDARD
            )
            DuyBoxSmartFeaturesEngine.refreshPrivatePlayerAudioDsp(appCtx)
            val hud = if (enable) {
                "🗣️ AI Rõ Lời Thoại: ĐÃ BẬT (+5.5dB dải giọng nói 1.4–3.6kHz · lọc ù nền <110Hz) trên $targetName"
            } else {
                "🔊 Đã đưa âm thanh về chế độ Tiêu Chuẩn trên $targetName"
            }
            DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, hud, autoClearMs = 5500L)
            val spoken = if (enable) {
                "Dạ, em đã bật chế độ AI làm rõ lời thoại nhân vật và giảm tiếng ù nền trên $targetName cho anh dễ nghe ạ."
            } else {
                "Dạ, em đã tắt chế độ nhấn lời thoại và trả về âm thanh chuẩn ạ."
            }
            return VoiceAntiNoiseBridge.CommandExecutionOutcome(uiBanner = hud, spokenReply = spoken)
        }

        // B. Apple TV 4K "InSight" ("phim này nói về gì", "tóm tắt phim đang xem", "diễn viên phim này là ai", "đang chiếu gì")
        val asksCast = (f.contains("dien vien") || f.contains("dao dien")) &&
            (f.contains("phim nay") || f.contains("dang xem") || f.contains("dang chieu") || f.contains("la ai"))
        val asksPlotOrNowPlaying = f.contains("phim nay noi ve gi") || f.contains("noi dung phim nay") ||
            f.contains("tom tat phim") || f.contains("phim dang xem la gi") || f.contains("tivi dang chieu gi") ||
            f.contains("dang phat gi")
        if (asksCast || asksPlotOrNowPlaying) {
            val activeDetail = DuyBoxMovieCatalogEngine.getActiveMovieDetail(targetIp)
            if (activeDetail != null) {
                val (hud, spoken) = buildMovieInSightSummary(activeDetail, targetName, focusOnCast = asksCast)
                DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, hud, autoClearMs = 8000L)
                return VoiceAntiNoiseBridge.CommandExecutionOutcome(uiBanner = hud, spokenReply = spoken)
            }
            val live = WirelessTvCastEngine.pollActiveTvStatus(appCtx)
            val zeroTitle = ZeroAppTvCasterEngine.currentZeroAppStateForTv(targetIp).title
            val titleNow = live.title.ifBlank { zeroTitle }.takeIf {
                it.isNotBlank() && !it.contains("Zero-App Receiver", true) && !it.contains("DuyTV Cinema Glass", true)
            }
            if (titleNow != null) {
                val cleanMovieGuess = titleNow.removePrefix("🎬").trim().substringBefore(" - Tập").trim()
                val fetched = withContext(Dispatchers.IO) {
                    val hit = DuyBoxMovieCatalogEngine.searchMovies(cleanMovieGuess).firstOrNull()
                    if (hit != null) DuyBoxMovieCatalogEngine.fetchMovieDetail(hit.slug, hit.source, targetIp) else null
                }
                if (fetched != null) {
                    val (hud, spoken) = buildMovieInSightSummary(fetched, targetName, focusOnCast = asksCast)
                    DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, hud, autoClearMs = 8000L)
                    return VoiceAntiNoiseBridge.CommandExecutionOutcome(uiBanner = hud, spokenReply = spoken)
                }
                val hud = "📺 Đang phát trên $targetName: $titleNow"
                latestInSightOverlayText = hud
                DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, hud, autoClearMs = 6000L)
                return VoiceAntiNoiseBridge.CommandExecutionOutcome(
                    uiBanner = hud,
                    spokenReply = "Dạ, màn hình $targetName hiện đang phát $titleNow ạ."
                )
            }
        }

        // C. Temporal Habit Learning AI ("mở kênh quen thuộc", "mở chương trình hay xem giờ này", "gợi ý theo thói quen")
        if (f.contains("kenh quen thuoc") || f.contains("dai quen thuoc") || f.contains("hay xem gio nay") ||
            f.contains("theo thoi quen") || f.contains("chuong trinh quen thuoc")
        ) {
            val slot = classifyTimeSlot(currentVietnamHour24())
            val habit = recommendTopHabitForRoomAndHour(appCtx, targetIp)
            if (habit != null) {
                val sub = VoiceAntiNoiseBridge.executeNaturalCommandDetailed(appCtx, habit.command, requireWakeWord = false)
                return VoiceAntiNoiseBridge.CommandExecutionOutcome(
                    uiBanner = "⭐ Thói quen ${slot.labelVi} (${habit.title} · đã xem ${habit.count} lần) → ${sub.uiBanner}",
                    spokenReply = "Dạ, theo thói quen ${slot.labelVi} của anh trên $targetName, em mở ngay ${habit.title} ạ."
                )
            } else {
                val defaultCmd = when (slot) {
                    TimeOfDaySlot.MORNING, TimeOfDaySlot.EVENING -> "mở kênh vtv1"
                    TimeOfDaySlot.AFTERNOON -> "mở kênh thvl1"
                    TimeOfDaySlot.LATE_NIGHT -> "mở phim chiếu rạp"
                }
                val sub = VoiceAntiNoiseBridge.executeNaturalCommandDetailed(appCtx, defaultCmd, requireWakeWord = false)
                return VoiceAntiNoiseBridge.CommandExecutionOutcome(
                    uiBanner = "⭐ Gợi ý ${slot.labelVi} → ${sub.uiBanner}",
                    spokenReply = "Dạ, khung giờ ${slot.labelVi} em mở ${defaultCmd.removePrefix("mở ")} trên $targetName cho anh nhé."
                )
            }
        }

        // D. Thời tiết trực tiếp 0-Key chiếu thẳng HUD + Visual AI Card 2560x1440 lên Tivi ("thời tiết hôm nay thế nào", "ngoài trời có mưa không")
        if (f.contains("thoi tiet") || f.contains("nhiet do ngoai troi") || f.contains("troi co mua khong")) {
            val weather = queryRealtimeVietnamWeather(f)
            if (weather != null) {
                val (hud, spoken) = weather
                latestInSightOverlayText = hud
                DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, hud, autoClearMs = 7500L)
                if (DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(targetIp)) {
                    val (_, lunarSpoken) = buildVietnameseClockAndLunarSummary()
                    DuyBoxTvPresentationEngine.publishAiConciergeCardToTv(
                        context = appCtx,
                        card = DuyBoxTvPresentationEngine.TvAiConciergeCard(
                            badge = "✨ DUYAI × GEMINI THỜI TIẾT · ${targetName.uppercase(Locale.ROOT)}",
                            question = strippedText,
                            answerBody = "${hud.removePrefix("🌤️ ")}. ${lunarSpoken.removePrefix("Dạ, ")}",
                            bulletHighlights = listOf("🌤️ Nguồn thực tế Open-Meteo · Cập nhật trực tiếp cho $targetName"),
                            actionLabel = "Xem Thời Sự VTV1 HD",
                            actionCommand = "mở kênh vtv1"
                        ),
                        explicitTargetIp = targetIp,
                        projectNowIfNotPlayingVideo = true
                    )
                }
                return VoiceAntiNoiseBridge.CommandExecutionOutcome(uiBanner = hud, spokenReply = spoken)
            }
        }

        // E. Âm lịch & Giờ Việt Nam chiếu thẳng HUD + Visual AI Card Tivi ("hôm nay âm lịch ngày mấy", "hôm nay ngày mấy", "mấy giờ rồi")
        if (f.contains("am lich") || f.contains("hom nay ngay may") || f.contains("hom nay thu may") || f.contains("may gio roi")) {
            val (hud, spoken) = buildVietnameseClockAndLunarSummary()
            latestInSightOverlayText = hud
            DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, hud, autoClearMs = 7000L)
            if (DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(targetIp)) {
                DuyBoxTvPresentationEngine.publishAiConciergeCardToTv(
                    context = appCtx,
                    card = DuyBoxTvPresentationEngine.TvAiConciergeCard(
                        badge = "✨ DUYAI × GEMINI LỊCH ÂM · ${targetName.uppercase(Locale.ROOT)}",
                        question = strippedText,
                        answerBody = spoken.removePrefix("Dạ, "),
                        bulletHighlights = listOf(hud),
                        actionLabel = "Mở Kho Phim 4K Mới Nhất",
                        actionCommand = "vào kho phim"
                    ),
                    explicitTargetIp = targetIp,
                    projectNowIfNotPlayingVideo = true
                )
            }
            return VoiceAntiNoiseBridge.CommandExecutionOutcome(uiBanner = hud, spokenReply = spoken)
        }

        return null
    }
}
