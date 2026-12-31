package com.duytv.app.ui.screens

import android.app.Activity
import kotlinx.coroutines.isActive
import android.net.Uri
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.annotation.OptIn
import com.duytv.app.util.VoiceAssistantManager
import com.duytv.app.util.VoiceTtsFeedback
import com.duytv.app.util.VoiceState
import com.duytv.app.util.VoiceCommandParser
import com.duytv.app.util.VoiceCommand
import com.duytv.app.util.GeminiVoiceClient
import com.duytv.app.util.GeminiVoiceAction
import com.duytv.app.util.VoiceIntentHelper
import com.duytv.app.ui.components.VoiceOverlay
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import android.content.Context
import android.content.Intent
import android.content.ComponentName
import android.media.AudioManager
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.PlaybackParameters
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import com.duytv.app.data.EpgManager
import com.duytv.app.data.StreamAttempts
import com.duytv.app.data.StreamPolicy
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.duytv.app.MainActivity
import com.duytv.app.data.AppCacheManager
import com.duytv.app.data.EpisodeItemDto
import com.duytv.app.data.MovieRepository
import com.duytv.app.data.TvChannel
import com.duytv.app.data.WatchHistoryManager
import com.duytv.app.ui.theme.AccentRed
import com.duytv.app.ui.theme.CardBg
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import java.util.Locale


enum class CinematicFilter(val title: String, val desc: String) {
    OFF("TẮT", "Màu sắc nguyên bản của luồng phát"),
    VINTAGE_MARTIAL_ARTS("🎬 CỔ TRANG KIẾM HIỆP", "Tăng tương phản & màu ấm điện ảnh cho phim TVB và kiếm hiệp"),
    VIBRANT_CINEMA("💎 ĐIỆN ẢNH SỐNG ĐỘNG", "Tăng độ bão hòa và độ trong trẻo cho phim chiếu rạp")
}

@OptIn(UnstableApi::class)
enum class VideoAspectMode(val mode: Int, val label: String, val desc: String) {
    FILL(AspectRatioFrameLayout.RESIZE_MODE_FILL, "↔️ TỰ CO GIÃN TRÀN MÀN HÌNH (100%)", "Tự co giãn theo tỷ lệ mọi màn hình, xóa sạch 100% khúc đen và giữ trọn phụ đề/tỷ số"),
    ZOOM(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, "🌟 PHÓNG TRÀN VIỀN (CẮT VIỀN)", "Xóa sạch 100% viền đen, lấp kín toàn màn hình"),
    FIT(AspectRatioFrameLayout.RESIZE_MODE_FIT, "📺 VỪA VẶN CHUẨN GỐC", "Giữ nguyên tỷ lệ chuẩn điện ảnh gốc")
}

private class PlayerLaunchParams(
    val slug: String,
    val movieTitle: String,
    val episodeName: String,
    val streamUrl: String,
    val posterUrl: String?,
    val subtitleUrl: String?,
    val initialPositionMs: Long,
    val backupUrls: List<String>,
    val episodes: List<EpisodeItemDto>,
    val repository: MovieRepository?,
    val onClose: () -> Unit,
    val onNavigate: ((com.duytv.app.AppScreen) -> Unit)? = null
)

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    slug: String,
    movieTitle: String,
    episodeName: String,
    streamUrl: String,
    posterUrl: String? = null,
    subtitleUrl: String? = null,
    initialPositionMs: Long = 0L,
    backupUrls: List<String> = emptyList(),
    episodes: List<EpisodeItemDto> = emptyList(),
    repository: MovieRepository? = null,
    onClose: () -> Unit,
    onNavigate: ((com.duytv.app.AppScreen) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val params = remember(slug, movieTitle, episodeName, streamUrl, posterUrl, subtitleUrl, initialPositionMs, backupUrls, episodes, repository, onClose, onNavigate) {
        PlayerLaunchParams(
            slug = slug,
            movieTitle = movieTitle,
            episodeName = episodeName,
            streamUrl = streamUrl,
            posterUrl = posterUrl,
            subtitleUrl = subtitleUrl,
            initialPositionMs = initialPositionMs,
            backupUrls = backupUrls,
            episodes = episodes,
            repository = repository,
            onClose = onClose,
            onNavigate = onNavigate
        )
    }
    PlayerScreenContent(params = params, modifier = modifier)
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerScreenContent(
    params: PlayerLaunchParams,
    modifier: Modifier
) {
    val slug = params.slug
    val movieTitle = params.movieTitle
    val episodeName = params.episodeName
    val streamUrl = params.streamUrl
    val posterUrl = params.posterUrl
    val subtitleUrl = params.subtitleUrl
    val initialPositionMs = params.initialPositionMs
    val backupUrls = params.backupUrls
    val episodes = params.episodes
    val repository = params.repository
    val onClose = params.onClose
    val onNavigate = params.onNavigate

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isLive = remember(streamUrl, slug) {
        slug.startsWith("live_") || slug.startsWith("match-") ||
            streamUrl.contains("/live/") || streamUrl.contains("akamaized.net") || streamUrl.contains("fptplay")
    }
    var isPlaying by remember { mutableStateOf(true) }
    var isBuffering by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showControls by remember { mutableStateOf(!isLive) }
    var showQualityMenu by remember { mutableStateOf(false) }
    var selectedQualityMode by remember { mutableStateOf("AUTO") }
    var videoResolution by remember { mutableStateOf("1080p FHD") }
    var aspectBadgeText by remember { mutableStateOf<String?>(null) }
    var aspectBadgeJob by remember { mutableStateOf<Job?>(null) }
    fun showTransientBadge(text: String, durationMs: Long = 2200L) {
        aspectBadgeJob?.cancel()
        aspectBadgeText = text
        aspectBadgeJob = scope.launch {
            delay(durationMs)
            if (aspectBadgeText == text) aspectBadgeText = null
        }
    }
    val resolvedInitialPositionMs = remember(slug, episodeName, initialPositionMs, isLive) {
        if (initialPositionMs > 0L) {
            initialPositionMs
        } else if (!isLive) {
            val saved = WatchHistoryManager.getHistoryForMovie(context, slug)
            val normSavedEp = saved?.episodeName?.trim()?.lowercase().orEmpty()
            val normReqEp = episodeName.trim().lowercase()
            val sameEpisode = normSavedEp.isEmpty() || normReqEp.isEmpty() || normSavedEp == normReqEp
            if (saved != null && sameEpisode && saved.positionMs > 5000L && (saved.durationMs <= 0L || saved.positionMs < saved.durationMs - 30000L)) {
                saved.positionMs
            } else 0L
        } else 0L
    }
    var currentPosMs by remember { mutableLongStateOf(resolvedInitialPositionMs) }
    var voiceKeyDownTimeMs by remember { mutableLongStateOf(0L) }
    var lastVoiceTriggerTimestampMs by remember { mutableLongStateOf(0L) }
    var totalDurationMs by remember { mutableLongStateOf(1L) }
    var pendingSeekPosMs by remember { mutableStateOf<Long?>(null) }
    var seekDeltaText by remember { mutableStateOf("") }
    var seekJob by remember { mutableStateOf<Job?>(null) }
    var lastSeekTimestamp by remember { mutableLongStateOf(0L) }
    var activeSubtitleData by remember(subtitleUrl) { mutableStateOf(subtitleUrl) }
    var seekConsecutiveCount by remember { mutableIntStateOf(0) }
    var playbackSpeed by remember {
        mutableFloatStateOf(if (isLive) 1.0f else AppCacheManager.getPreferredPlaybackSpeed(context))
    }

    var currentTitle by remember(movieTitle) { mutableStateOf(movieTitle) }
    var currentEpisodeName by remember(episodeName) { mutableStateOf(episodeName) }
    var currentStreamUrl by remember(streamUrl) { mutableStateOf(streamUrl) }
    var currentPosterUrl by remember(posterUrl) { mutableStateOf(posterUrl) }
    var currentGroupName by remember { mutableStateOf("") }

    // Danh sách tập phim để tự động nhảy tập tiếp theo khi hết tập (Auto-Next Episode)
    var availableEpisodes by remember(episodes) {
        mutableStateOf(MovieRepository.mergeAndGroupEpisodes(episodes))
    }
    var availableServerGroups by remember(slug) {
        mutableStateOf<List<com.duytv.app.data.ServerGroupDto>>(emptyList())
    }
    var selectedServerIndex by remember(slug) { mutableIntStateOf(0) }
    val currentEpisodeIndex by remember {
        derivedStateOf {
            val normCurrent = MovieRepository.normalizeEpisodeKey(currentEpisodeName)
            availableEpisodes.indexOfFirst {
                MovieRepository.normalizeEpisodeKey(it.name) == normCurrent ||
                    (!it.linkM3u8.isNullOrBlank() && it.linkM3u8 == currentStreamUrl) ||
                    it.backupStreams.contains(currentStreamUrl)
            }
        }
    }

    // Nếu người dùng bấm "Tiếp tục xem" từ màn hình chính (chưa truyền sẵn danh sách tập/server hoặc URL đã hết hạn ?expires=),
    // tự động tải ngầm danh sách tập + server (Vietsub/Thuyết Minh) + phụ đề và làm mới token nếu sắp/đã hết hạn!
    LaunchedEffect(slug, isLive) {
        if (!isLive && repository != null) {
            try {
                val detail = AppCacheManager.getCachedMovieDetail(slug)?.takeIf { it.episodes.orEmpty().isNotEmpty() }
                    ?: repository.getMovieDetail(slug)
                val groups = detail?.episodes.orEmpty().filter { it.serverData.isNotEmpty() }
                if (groups.isNotEmpty()) {
                    availableServerGroups = groups
                    val matchedServerIdx = groups.indexOfFirst { grp ->
                        grp.serverData.any { ep ->
                            ep.linkM3u8 == currentStreamUrl || ep.backupStreams.contains(currentStreamUrl)
                        }
                    }.takeIf { it >= 0 } ?: 0
                    selectedServerIndex = matchedServerIdx
                    if (availableEpisodes.isEmpty()) {
                        availableEpisodes = MovieRepository.mergeAndGroupEpisodes(groups[matchedServerIdx].serverData, groups)
                    }
                }
                if (activeSubtitleData.isNullOrBlank() && detail?.movie != null) {
                    val imdb = repository.resolveImdbIdByTitle(detail.movie.originName, detail.movie.name, detail.movie.year)
                    if (!imdb.isNullOrBlank()) {
                        val sub = repository.getVietnameseSubtitle(imdb)
                        if (!sub.isNullOrBlank()) {
                            activeSubtitleData = sub
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        if (!isLive) {
            if (resolvedInitialPositionMs > 5000L) {
                val mins = (resolvedInitialPositionMs / 60000L)
                val secs = (resolvedInitialPositionMs % 60000L) / 1000L
                showTransientBadge(
                    String.format(java.util.Locale.US, "📌 TIẾP TỤC XEM TỪ %02d:%02d", mins, secs),
                    3500L
                )
            }
            WatchHistoryManager.saveProgress(
                context = context,
                slug = slug,
                movieTitle = currentTitle,
                episodeName = currentEpisodeName,
                streamUrl = currentStreamUrl,
                posterUrl = currentPosterUrl,
                positionMs = maxOf(1000L, resolvedInitialPositionMs),
                durationMs = if (totalDurationMs > 1000L) totalDurationMs else 0L,
                forceSave = true
            )
        }
    }

    // Danh sách kênh & index hiện tại khi xem truyền hình (-1 nếu là luồng trận bóng đá trực tiếp)
    var availableChannels by remember {
        val cached = AppCacheManager.activeChannels
        mutableStateOf(if (cached.isNotEmpty()) cached else MovieRepository.getVerifiedOfficialChannels())
    }
    val initialChIndex = remember(availableChannels, streamUrl, movieTitle) {
        availableChannels.indexOfFirst {
            it.streamUrl == streamUrl ||
            it.backupUrls.contains(streamUrl) ||
            it.name.equals(movieTitle, ignoreCase = true)
        }
    }
    var currentChannelIndex by remember { mutableIntStateOf(initialChIndex) }
    var lastLiveCloudHealMs by remember(currentChannelIndex) { mutableLongStateOf(0L) }
    var liveCloudHealCount by remember(currentChannelIndex) { mutableIntStateOf(0) }
    var isLiveCloudHealing by remember(currentChannelIndex) { mutableStateOf(false) }
    var currentBackupIndex by remember { mutableIntStateOf(0) }
    var activeVodBackupUrls by remember(backupUrls) { mutableStateOf(backupUrls) }
    var errorRetryJob by remember { mutableStateOf<Job?>(null) }
    var failoverSwitchJob by remember { mutableStateOf<Job?>(null) }
    var episodeSwitchJob by remember { mutableStateOf<Job?>(null) }
    var serverSwitchJob by remember { mutableStateOf<Job?>(null) }
    var decoderRetryJob by remember { mutableStateOf<Job?>(null) }

    fun getActiveLiveUrls(): List<String> {
        if (!isLive) {
            val ep = availableEpisodes.getOrNull(currentEpisodeIndex)
            val rawVod = buildList {
                ep?.linkM3u8?.let { add(it) }
                if (ep != null && (ep.slug.startsWith("cobe_ep_") || ep.slug.startsWith("vsmov_vid_"))) add(ep.slug)
                ep?.backupStreams?.let { addAll(it) }
                add(currentStreamUrl)
                addAll(activeVodBackupUrls)
            }.filter { MovieRepository.isPlayableVodStreamOrToken(it) }.distinct()
            return com.duytv.app.data.DeadLinkManager.rankHealthyStreams(currentTitle, rawVod).ifEmpty { listOf(currentStreamUrl) }
        }
        val ch = availableChannels.getOrNull(currentChannelIndex)
        val rawUrls = if (ch != null) {
            // Chỉ trộn backupUrls khởi tạo nếu đang ở đúng kênh ban đầu (tránh rò rỉ URL kênh cũ sang kênh mới)
            val initialBackups = if (currentChannelIndex == initialChIndex) backupUrls else emptyList()
            (ch.allStreamUrls() + initialBackups).filter { it.isNotBlank() }.distinct()
        } else {
            (listOf(streamUrl) + backupUrls).filter { it.isNotBlank() }.distinct()
        }
        return AppCacheManager.rankHealthyStreams(ch?.name ?: currentTitle, rawUrls)
    }

    LaunchedEffect(currentChannelIndex, availableChannels) {
        if (isLive && availableChannels.isNotEmpty() && currentChannelIndex in availableChannels.indices) {
            currentGroupName = availableChannels[currentChannelIndex].groupTitle
        }
    }

    // Trạng thái HUD OSD chuyển kênh truyền hình
    var channelOsdVisible by remember { mutableStateOf(false) }
    var channelOsdName by remember { mutableStateOf("") }
    var channelOsdSub by remember { mutableStateOf("") }
    var channelOsdLogo by remember { mutableStateOf<String?>(null) }
    var channelOsdJob by remember { mutableStateOf<Job?>(null) }

    // 7 Tiện Ích Thông Minh v1.5.0:
    // 1. Thanh chọn kênh ngang nhanh (showChannelRibbon)
    // 2. Khóa cảm ứng trẻ em cho máy tính bảng bé An (isTouchLocked)
    // 3. Hẹn giờ tự động tắt (sleepTimerMinutes: 0, 15, 30, 60, 90)
    // 4. Khuếch đại âm lượng phần cứng LoudnessEnhancer (audioBoostPercent: 100, 150, 200)
    // 5. Nhập phím số 0-9 nhảy kênh trên Remote TV (numberInputBuffer)
    // 6. Ghim kênh yêu thích (isCurrentChannelFav)
    var showChannelRibbon by remember { mutableStateOf(false) }
    var showEpisodeRibbon by remember { mutableStateOf(false) }
    var isTouchLocked by remember { mutableStateOf(false) }
    var showUnlockPill by remember { mutableStateOf(false) }
    var sleepTimerMinutes by remember { mutableIntStateOf(0) }
    var audioBoostPercent by remember { mutableIntStateOf(AppCacheManager.getPreferredAudioBoost(context)) }
    var loudnessEnhancer by remember { mutableStateOf<LoudnessEnhancer?>(null) }
    var dynamicsProcessing by remember { mutableStateOf<DynamicsProcessing?>(null) }
    var isVoiceAudioDucking by remember { mutableStateOf(false) }
    var liveOffsetMs by remember { mutableLongStateOf(0L) }
    var numberInputBuffer by remember { mutableStateOf("") }
    var numberInputJob by remember { mutableStateOf<Job?>(null) }
    var previousVisitedChannelIndex by remember { mutableIntStateOf(-1) }
    var isScreenOffAudioMode by remember { mutableStateOf(false) }
    var isNightWarmMode by remember { mutableStateOf(AppCacheManager.getPreferredNightMode(context)) }
    var cinematicFilter by remember {
        val saved = AppCacheManager.getPreferredCinematicFilter(context)
        mutableStateOf(CinematicFilter.values().firstOrNull { it.name == saved } ?: CinematicFilter.OFF)
    }
    var isAmbilightEnabled by remember { mutableStateOf(AppCacheManager.getPreferredAmbilight(context)) }
    var isDrcVoiceEnabled by remember { mutableStateOf(AppCacheManager.getPreferredDrcVoice(context)) }
    var isAfrSeamlessEnabled by remember { mutableStateOf(AppCacheManager.getPreferredAfrSeamless(context)) }
    var zeroStallFailoverEnabled by remember { mutableStateOf(true) }
    var autoSkipIntroEnabled by remember { mutableStateOf(AppCacheManager.getPreferredAutoSkipIntro(context)) }
    var isHlsAdBlockEnabled by remember { mutableStateOf(com.duytv.app.util.HlsAdBlockEngine.isEnabled) }
    var adsBlockedSessionCount by remember { mutableIntStateOf(com.duytv.app.util.HlsAdBlockEngine.totalAdsBlocked.get()) }
    var subtitleSizeSp by remember { mutableFloatStateOf(AppCacheManager.getPreferredSubtitleSizeSp(context)) }
    var showQuickActionSheet by remember { mutableStateOf(false) }
    var quickActionTab by remember { mutableIntStateOf(0) }
    var stallTimerJob by remember { mutableStateOf<Job?>(null) }
    var isCurrentChannelFav by remember(currentTitle) {
        mutableStateOf(AppCacheManager.isFavoriteChannel(currentTitle))
    }

    DisposableEffect(Unit) {
        com.duytv.app.util.HlsAdBlockEngine.onAdBlockedCallback = { total ->
            adsBlockedSessionCount = total
        }
        onDispose {
            com.duytv.app.util.HlsAdBlockEngine.onAdBlockedCallback = null
        }
    }

    LaunchedEffect(currentTitle, currentEpisodeName, isLive, selectedServerIndex, availableServerGroups) {
        isCurrentChannelFav = AppCacheManager.isFavoriteChannel(currentTitle)
        if (isLive) {
            AppCacheManager.saveLastWatchedChannel(context, currentTitle)
        }
        val activeSrv = availableServerGroups.getOrNull(selectedServerIndex)?.serverName ?: ""
        val srvNames = availableServerGroups.map { it.serverName }
        MainActivity.updatePlaybackSnapshot(
            playing = isPlaying,
            title = currentTitle,
            episode = currentEpisodeName,
            isLive = isLive,
            server = activeSrv,
            servers = srvNames,
            positionMs = currentPosMs,
            durationMs = totalDurationMs,
            slug = slug,
            streamUrl = currentStreamUrl,
            posterUrl = currentPosterUrl
        )
    }

    // Bộ đếm ngược Hẹn Giờ Tự Động Tắt (Sleep Timer)
    LaunchedEffect(sleepTimerMinutes) {
        if (sleepTimerMinutes > 0) {
            delay(60_000L)
            val nextMin = sleepTimerMinutes - 1
            sleepTimerMinutes = nextMin
            if (nextMin == 0) {
                onClose()
            }
        }
    }

    

    // Mặc định tự động CO GIÃN TRÀN MÀN HÌNH 100% KHÔNG KHÚC ĐEN (FILL) theo tỷ lệ mọi màn hình (#5)
    var currentAspectMode by remember {
        val savedName = AppCacheManager.getPreferredAspectModeName(context)
        val mode = VideoAspectMode.values().firstOrNull { it.name == savedName } ?: VideoAspectMode.FILL
        mutableStateOf(mode)
    }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    val currentConfig = LocalConfiguration.current
    val activityRef = context as? Activity
    val isInPipMode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
        activityRef?.isInPictureInPictureMode == true
    } else false
    val isInMultiWindow = (activityRef?.isInMultiWindowMode == true) && !isInPipMode
    val screenConfig = remember(context, currentConfig.screenWidthDp, currentConfig.screenHeightDp, currentConfig.orientation) {
        com.duytv.app.util.HardwareOptimizer.detectScreenConfig(context, currentConfig.screenWidthDp, currentConfig.screenHeightDp)
    }
    val capabilityProfile = remember(context, currentConfig.screenWidthDp, currentConfig.screenHeightDp, isInMultiWindow) {
        com.duytv.app.util.HardwareOptimizer.getCapabilityProfile(
            context = context,
            screenWidthDp = currentConfig.screenWidthDp,
            screenHeightDp = currentConfig.screenHeightDp,
            isInMultiWindow = isInMultiWindow
        )
    }

    // Tự động xoay ngang (SENSOR_LANDSCAPE) khi xem phim/TV trên Điện thoại cầm dọc và trả lại tự do khi thoát
    DisposableEffect(capabilityProfile.shouldAutoLandscapePlayer) {
        val act = context as? Activity
        if (act != null && capabilityProfile.shouldAutoLandscapePlayer) {
            try {
                act.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } catch (_: Exception) {}
        }
        onDispose {
            if (act != null && capabilityProfile.shouldAutoLandscapePlayer) {
                try {
                    act.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                } catch (_: Exception) {}
            }
        }
    }

    // Tự động nhận diện mọi thay đổi kích thước/tỷ lệ màn hình (xoay ngang/dọc, gập/mở Z Fold, Tablet, TV)
    // để co giãn tràn 100% diện tích màn hình không bị khúc đen
    LaunchedEffect(currentConfig.screenWidthDp, currentConfig.screenHeightDp, currentConfig.orientation, currentAspectMode) {
        playerViewRef?.let { pv ->
            pv.resizeMode = currentAspectMode.mode
            pv.requestLayout()
        }
    }

    LaunchedEffect(isNightWarmMode) {
        AppCacheManager.savePreferredNightMode(context, isNightWarmMode)
    }

    fun cycleSleepTimer() {
        sleepTimerMinutes = when (sleepTimerMinutes) {
            0 -> 15
            15 -> 30
            30 -> 60
            60 -> 90
            else -> 0
        }
        showTransientBadge(
            if (sleepTimerMinutes > 0) "⏲️ HẸN GIỜ TẮT: $sleepTimerMinutes PHÚT" else "⏲️ HẸN GIỜ TẮT: ĐÃ TẮT"
        )
    }

    fun cycleAspectMode() {
        val modes = VideoAspectMode.values()
        val nextIdx = (currentAspectMode.ordinal + 1) % modes.size
        currentAspectMode = modes[nextIdx]
        AppCacheManager.savePreferredAspectModeName(context, currentAspectMode.name)
        showTransientBadge(currentAspectMode.label)
    }

    // Keep screen awake, Low-Latency Wi-Fi Lock (#14) & Immersive Sticky Fullscreen
    DisposableEffect(Unit) {
        val window = (context as? Activity)?.window
        val rehideRunnable = Runnable {
            if (window != null) {
                try {
                    val insets = WindowCompat.getInsetsController(window, window.decorView)
                    insets.hide(WindowInsetsCompat.Type.systemBars())
                    insets.hide(WindowInsetsCompat.Type.navigationBars())
                    insets.hide(WindowInsetsCompat.Type.statusBars())
                } catch (_: Exception) {}
            }
        }
        val wifiLock = try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            val mode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wm?.createWifiLock(mode, "DuyTV:LiveStreamLock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) { null }
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

            // Cho phép vẽ tràn qua Notch / Camera nốt ruồi / Tai thỏ trên Tablet & Phone
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                window.attributes.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }

            // Tắt DecorFitsSystemWindows để chiếm trọn 100% diện tích màn hình
            WindowCompat.setDecorFitsSystemWindows(window, false)

            val insetsController = WindowCompat.getInsetsController(window, window.decorView)
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
            insetsController.hide(WindowInsetsCompat.Type.navigationBars())
            insetsController.hide(WindowInsetsCompat.Type.statusBars())

            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
            )

            @Suppress("DEPRECATION")
            window.decorView.setOnSystemUiVisibilityChangeListener { visibility ->
                if ((visibility and android.view.View.SYSTEM_UI_FLAG_FULLSCREEN) == 0) {
                    window.decorView.removeCallbacks(rehideRunnable)
                    window.decorView.postDelayed(rehideRunnable, 2000)
                }
            }
        }
        onDispose {
            try {
                if (wifiLock?.isHeld == true) wifiLock.release()
            } catch (_: Exception) {}
            if (window != null) {
                window.decorView.removeCallbacks(rehideRunnable)
                @Suppress("DEPRECATION")
                window.decorView.setOnSystemUiVisibilityChangeListener(null)
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                try {
                    val lp = window.attributes
                    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = lp
                } catch (_: Exception) {}
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Tự động tái khóa Immersive Fullscreen mỗi khi thanh điều khiển ẩn đi
    LaunchedEffect(showControls) {
        if (!showControls) {
            val window = (context as? Activity)?.window
            if (window != null) {
                val insetsController = WindowCompat.getInsetsController(window, window.decorView)
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
                insetsController.hide(WindowInsetsCompat.Type.navigationBars())
                insetsController.hide(WindowInsetsCompat.Type.statusBars())
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    or android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                )
            }
        }
    }

    // Auto-hide controls timer (6 seconds)
    LaunchedEffect(showControls, isPlaying, showQuickActionSheet, showChannelRibbon, showEpisodeRibbon) {
        if (showControls && isPlaying && !showQuickActionSheet && !showChannelRibbon && !showEpisodeRibbon) {
            delay(6000)
            showControls = false
        }
    }

    val isMagnet = streamUrl.startsWith("magnet:?")

    val exoPlayer = remember(streamUrl) {
        if (isMagnet) null else createConfiguredExoPlayer(context, streamUrl, isLive, subtitleUrl, resolvedInitialPositionMs).also { p ->
            com.duytv.app.util.AiSuperResolutionEngine.attachAdaptiveRcasIfEligible(context, p, currentTitle)
        }
    }

    // Tự động bật phụ đề thông minh khi xem phim khuya hoặc khi giảm âm lượng nhỏ (< 15%)
    LaunchedEffect(isNightWarmMode, exoPlayer) {
        if (!isLive && subtitleUrl != null && activeSubtitleData == null) {
            val currentHour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
            val isLateNight = currentHour >= 22 || currentHour < 6
            val volPct = VoiceIntentHelper.getSystemVolumePercent(context)
            if (isNightWarmMode || isLateNight || (volPct in 1..15)) {
                activeSubtitleData = subtitleUrl
                showTransientBadge("🌙 ĐÊM MUỘN: TỰ ĐỘNG BẬT PHỤ ĐỀ RÕ NÉT", 3000L)
            }
        }
    }

    if (isMagnet) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color.Black)
                .padding(48.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = "💎 NGUỒN PHIM 4K CINEMA TORRENT REMUX",
                    color = AccentRed,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Luồng torrent này yêu cầu Debrid API (Real-Debrid / TorBox) để chuyển thành link direct siêu tốc hoặc bạn có thể chọn phát ngay qua 'Server VIP Vietsub' ở màn hình trước.",
                    color = Color.White,
                    fontSize = 15.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    modifier = Modifier.width(600.dp)
                )
                Spacer(modifier = Modifier.height(24.dp))
                val backInter = remember { MutableInteractionSource() }
                val isBackFoc by backInter.collectIsFocusedAsState()

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isBackFoc) AccentRed else Color(0xFF222938))
                        .clickable(interactionSource = backInter, indication = null, onClick = onClose)
                        .padding(horizontal = 24.dp, vertical = 12.dp)
                ) {
                    Text("QUAY LẠI CHỌN SERVER VIP", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        return
    }

    if (exoPlayer == null) return

    var preWarmedEpisodeUrl by remember(currentEpisodeName) { mutableStateOf<String?>(null) }
    var hasSkippedIntroForEpisode by remember(currentStreamUrl) { mutableStateOf(false) }
    var decoderRetryCount by remember(exoPlayer) { mutableIntStateOf(0) }
    var wasPlayingBeforeStop by remember(exoPlayer) { mutableStateOf(true) }
    var currentTracks by remember(exoPlayer) { mutableStateOf(exoPlayer.currentTracks) }
    val streamAttempts = remember(exoPlayer) { StreamAttempts() }
    var appliedSubUrl by remember(exoPlayer) { mutableStateOf(subtitleUrl) }

    fun safeDurationMs(player: ExoPlayer): Long =
        player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L

    // Tự động gắn phụ đề Việt Nam tải về bất đồng bộ (IMDB/OpenSubtitles) vào luồng đang phát mà không mất vị trí
    LaunchedEffect(activeSubtitleData, exoPlayer) {
        val nextSub = activeSubtitleData
        if (!isLive && !nextSub.isNullOrBlank() && nextSub != appliedSubUrl) {
            appliedSubUrl = nextSub
            try {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val wasPlay = exoPlayer.isPlaying || exoPlayer.playWhenReady
                val newMedia = buildStreamMediaSource(context, currentStreamUrl, isLive = false, subtitleUrl = nextSub)
                exoPlayer.setMediaSource(newMedia)
                exoPlayer.prepare()
                if (pos > 1000L) exoPlayer.seekTo(pos)
                exoPlayer.playWhenReady = wasPlay
            } catch (_: Exception) {}
        }
    }

    fun togglePlayPause() {
        if (exoPlayer.isPlaying) {
            exoPlayer.pause()
        } else {
            if (exoPlayer.playbackState == Player.STATE_IDLE) {
                exoPlayer.prepare()
            }
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        }
        showControls = true
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> {
                    if (wasPlayingBeforeStop) {
                        if (exoPlayer.playbackState == Player.STATE_IDLE) {
                            exoPlayer.prepare()
                            if (isLive) exoPlayer.seekToDefaultPosition()
                        }
                        exoPlayer.playWhenReady = true
                        exoPlayer.play()
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    val isInPip = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                        (context as? Activity)?.isInPictureInPictureMode == true
                    if (isInPip || isScreenOffAudioMode) {
                        showControls = false
                    } else {
                        wasPlayingBeforeStop = exoPlayer.isPlaying || exoPlayer.playWhenReady
                        exoPlayer.pause()
                        exoPlayer.playWhenReady = false
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    val isInPip = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                        (context as? Activity)?.isInPictureInPictureMode == true
                    val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    val dur = safeDurationMs(exoPlayer)
                    if (!isLive) {
                        WatchHistoryManager.saveProgress(
                            context, slug, currentTitle, currentEpisodeName, currentStreamUrl, currentPosterUrl, pos, dur, forceSave = true
                        )
                    }
                    com.duytv.app.util.WatchNextManager.publishContinueWatching(
                        context = context,
                        slug = slug,
                        title = currentTitle,
                        episodeName = currentEpisodeName,
                        posterUrl = currentPosterUrl,
                        positionMs = pos,
                        durationMs = dur,
                        isLive = isLive
                    )
                    if (!isInPip && !isScreenOffAudioMode) {
                        exoPlayer.stop()
                        exoPlayer.playWhenReady = false
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Kết nối duy nhất 1 ExoPlayer vào Media3 MediaSessionService (Bluetooth, Lockscreen, DeX, PiP, Android Auto)
    DisposableEffect(exoPlayer) {
        com.duytv.app.service.DuyMediaSessionBridge.attachPlayer(context, exoPlayer)
        onDispose {
            com.duytv.app.service.DuyMediaSessionBridge.setAudioOnlyBackground(context, false)
            com.duytv.app.service.DuyMediaSessionBridge.detachPlayer(exoPlayer)
        }
    }

    LaunchedEffect(isScreenOffAudioMode, exoPlayer) {
        com.duytv.app.service.DuyMediaSessionBridge.setAudioOnlyBackground(context, isScreenOffAudioMode)
    }

    // Nhận diện chế độ Gập nửa bản lề (Foldable Tabletop / Flex Mode) qua Jetpack WindowManager
    LaunchedEffect(activityRef) {
        val act = activityRef ?: return@LaunchedEffect
        try {
            androidx.window.layout.WindowInfoTracker.getOrCreate(act)
                .windowLayoutInfo(act)
                .collect { layoutInfo ->
                    val fold = layoutInfo.displayFeatures
                        .filterIsInstance<androidx.window.layout.FoldingFeature>()
                        .firstOrNull()
                    if (fold != null &&
                        fold.state == androidx.window.layout.FoldingFeature.State.HALF_OPENED &&
                        fold.orientation == androidx.window.layout.FoldingFeature.Orientation.HORIZONTAL
                    ) {
                        showControls = true
                        showTransientBadge("📱 FLEX MODE: ĐÃ TỐI ƯU BỐ CỤC MÀN HÌNH GẬP", 2400L)
                    }
                }
        } catch (_: Exception) {}
    }

    // Tự động khôi phục phát lại khi Wi-Fi / Mesh chuyển vùng hoặc có mạng trở lại sau khi mất kết nối
    DisposableEffect(context, exoPlayer) {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
        val sawNetworkLoss = java.util.concurrent.atomic.AtomicBoolean(false)
        var registeredCallback: android.net.ConnectivityManager.NetworkCallback? = null

        if (cm != null && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            val cb = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onLost(network: android.net.Network) {
                    sawNetworkLoss.set(true)
                }

                override fun onCapabilitiesChanged(
                    network: android.net.Network,
                    caps: android.net.NetworkCapabilities
                ) {
                    if (!sawNetworkLoss.get()) return
                    val hasInternet = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (hasInternet && sawNetworkLoss.compareAndSet(true, false)) {
                        mainHandler.post {
                            val isSwitching = failoverSwitchJob?.isActive == true ||
                                episodeSwitchJob?.isActive == true ||
                                serverSwitchJob?.isActive == true
                            if (!isSwitching && (errorMessage != null || exoPlayer.playbackState == Player.STATE_IDLE)) {
                                streamAttempts.reset()
                                errorMessage = null
                                showTransientBadge("🌐 Mạng đã khôi phục — đang kết nối lại...", 2500L)
                                try {
                                    exoPlayer.prepare()
                                    if (isLive) exoPlayer.seekToDefaultPosition()
                                    exoPlayer.playWhenReady = true
                                    exoPlayer.play()
                                } catch (_: Exception) {}
                            }
                        }
                    }
                }
            }
            try {
                cm.registerDefaultNetworkCallback(cb)
                registeredCallback = cb
            } catch (_: Exception) {}
        }

        onDispose {
            mainHandler.removeCallbacksAndMessages(null)
            registeredCallback?.let { cb ->
                try { cm?.unregisterNetworkCallback(cb) } catch (_: Exception) {}
            }
        }
    }

    fun showChannelOsd(channel: TvChannel, index: Int, total: Int, sourceIdx: Int = 0) {
        showControls = false
        val now = System.currentTimeMillis()
        val liveInfo = EpgManager.getCurrentProgramInfo(channel.name, now)
        val nextShow = EpgManager.getNextProgram(channel.name, now)
        channelOsdName = "${index + 1}. ${channel.name}"
        channelOsdSub = buildString {
            when {
                liveInfo == null -> append(EpgManager.UNKNOWN)
                liveInfo.isRealtime -> {
                    val range = liveInfo.formatTimeRange()
                    if (range.isNotBlank()) append("📺 $range ") else append("📺 ")
                    append(liveInfo.title)
                }
                else -> append("🕒 Dự kiến: ${liveInfo.title}")
            }
            if (nextShow != EpgManager.UNKNOWN) append("  •  Tiếp: $nextShow")
            append(" (${index + 1}/$total)")
        }
        channelOsdLogo = channel.logoUrl
        channelOsdVisible = true
        channelOsdJob?.cancel()
        channelOsdJob = scope.launch {
            delay(3500)
            channelOsdVisible = false
        }
    }

    fun switchVodServer(targetServerIdx: Int) {
        if (isLive || availableServerGroups.isEmpty()) return
        val safeIdx = targetServerIdx.coerceIn(availableServerGroups.indices)
        val grp = availableServerGroups[safeIdx]
        val normCurrent = MovieRepository.normalizeEpisodeKey(currentEpisodeName)
        val targetEp = grp.serverData.firstOrNull {
            MovieRepository.normalizeEpisodeKey(it.name) == normCurrent
        } ?: grp.serverData.firstOrNull() ?: return
        val savedPos = maxOf(0L, currentPosMs)
        serverSwitchJob?.cancel()
        serverSwitchJob = scope.launch {
            val cands = buildList {
                targetEp.linkM3u8?.let { add(it) }
                if (targetEp.slug.startsWith("cobe_ep_") || targetEp.slug.startsWith("vsmov_vid_")) add(targetEp.slug)
                addAll(targetEp.backupStreams)
            }.filter { it.isNotBlank() }.distinct()
            var resolvedUrl = ""
            for (c in cands) {
                if (!isActive) return@launch
                val r = repository?.resolveAnyVodCandidate(c)
                if (!isActive) return@launch
                if (!r.isNullOrBlank()) {
                    resolvedUrl = r
                    break
                }
            }
            if (isActive && resolvedUrl.isNotBlank()) {
                streamAttempts.reset()
                selectedServerIndex = safeIdx
                availableEpisodes = MovieRepository.mergeAndGroupEpisodes(grp.serverData, availableServerGroups)
                currentEpisodeName = targetEp.name
                currentStreamUrl = resolvedUrl
                activeVodBackupUrls = targetEp.backupStreams
                val subToUse = activeSubtitleData ?: subtitleUrl
                appliedSubUrl = subToUse
                val newMedia = buildStreamMediaSource(
                    context = context,
                    url = resolvedUrl,
                    isLive = false,
                    subtitleUrl = subToUse
                )
                exoPlayer.stop()
                exoPlayer.setMediaSource(newMedia)
                exoPlayer.prepare()
                if (savedPos > 1000L) exoPlayer.seekTo(savedPos)
                exoPlayer.play()
                showTransientBadge("🔄 ${grp.serverName}", 2500L)
            }
        }
    }

    fun loadLiveStreamUrl(url: String) {
        val player = exoPlayer ?: return
        decoderRetryCount = 0
        if (isLive) {
            failoverSwitchJob?.cancel()
            currentStreamUrl = url
            try {
                if (!player.applicationLooper.thread.isAlive) {
                    android.util.Log.w("PlayerScreen", "ExoPlayer thread đã giải phóng, bỏ qua loadLiveStreamUrl")
                    return
                }
                val newMediaSource = buildStreamMediaSource(context, url, isLive = true, subtitleUrl = null)
                errorRetryJob?.cancel()
                player.stop()
                player.clearMediaItems()
                player.setMediaSource(newMediaSource)
                player.prepare()
                player.play()
            } catch (e: Exception) {
                android.util.Log.e("PlayerScreen", "Lỗi loadLiveStreamUrl: ${e.message}", e)
            }
        } else {
            if (episodeSwitchJob?.isActive == true) return
            val savedPos = maxOf(0L, player.currentPosition, currentPosMs)
            failoverSwitchJob?.cancel()
            failoverSwitchJob = scope.launch {
                val allVodCands = getActiveLiveUrls()
                var resolvedUrl: String? = null
                val startIdx = allVodCands.indexOf(url).takeIf { it >= 0 } ?: currentBackupIndex
                for (offset in allVodCands.indices) {
                    if (!isActive) return@launch
                    val idx = (startIdx + offset) % allVodCands.size
                    val cand = allVodCands[idx]
                    val isDeferredToken = cand.startsWith("cobe_ep_") || cand.startsWith("vsmov_vid_")
                    val res = if (isDeferredToken && repository != null) {
                        repository.resolveAnyVodCandidate(cand)
                    } else if (!isDeferredToken && MovieRepository.isPlayableVodStreamOrToken(cand)) {
                        cand
                    } else null
                    if (!isActive) return@launch
                    if (!res.isNullOrBlank() && res != currentStreamUrl) {
                        resolvedUrl = res
                        currentBackupIndex = idx
                        break
                    } else if (!res.isNullOrBlank() && resolvedUrl == null) {
                        resolvedUrl = res
                    }
                }
                if (!isActive) return@launch
                val targetUrl = resolvedUrl ?: return@launch
                currentStreamUrl = targetUrl
                try {
                    val currentSub = activeSubtitleData ?: subtitleUrl
                    val newMediaSource = buildStreamMediaSource(context, targetUrl, isLive = false, subtitleUrl = currentSub)
                    errorRetryJob?.cancel()
                    player.stop()
                    player.clearMediaItems()
                    player.setMediaSource(newMediaSource)
                    player.prepare()
                    if (savedPos > 1000L) {
                        player.seekTo(savedPos)
                    }
                    player.play()
                } catch (_: Exception) {}
            }
        }
    }

    // Track playback position, Save history mỗi 10s, Frozen Frame Watchdog (#7) & Pre-warm Next Episode (#11)
    LaunchedEffect(exoPlayer) {
        var tickCount = 0
        var lastRenderedFrames = -1
        var frozenTicks = 0
        while (true) {
            delay(1000)
            if (exoPlayer.isPlaying && pendingSeekPosMs == null) {
                val livePos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val liveDur = safeDurationMs(exoPlayer)
                tickCount++
                if (isLive) {
                    val offset = exoPlayer.currentLiveOffset
                    liveOffsetMs = if (offset != C.TIME_UNSET && offset > 0L) offset else 0L
                }
                // Chỉ cập nhật biến State UI khi mở HUD hoặc ở 50s cuối tập phim (giảm 98% Recomposition nền khi xem TV/Phim)
                if (!isLive && (showControls || (liveDur > 0L && (liveDur - livePos) <= 50_000L) || tickCount % 10 == 0)) {
                    currentPosMs = livePos
                    if (liveDur > 0L) totalDurationMs = liveDur
                }

                // #7 Cảm biến phát hiện "Đứng hình ngầm" 6s khi xem IPTV / Bóng đá / Phim VOD
                if (zeroStallFailoverEnabled && exoPlayer.playbackState == Player.STATE_READY) {
                    val rendered = exoPlayer.videoDecoderCounters?.renderedOutputBufferCount ?: -1
                    if (rendered > 0 && rendered == lastRenderedFrames) {
                        frozenTicks++
                        if (frozenTicks >= 6) {
                            frozenTicks = 0
                            val reqChannelIdx = currentChannelIndex
                            val reqUrl = currentStreamUrl
                            val allUrls = getActiveLiveUrls()
                            if (allUrls.size > 1) {
                                val backupCandidates = allUrls.filterNot { it == reqUrl || com.duytv.app.data.DeadLinkManager.isDead(it) }
                                val fastestUrl = if (isLive && backupCandidates.isNotEmpty()) {
                                    com.duytv.app.util.HlsAdBlockEngine.raceFastestHealthyStream(backupCandidates, 1100L)
                                } else backupCandidates.firstOrNull()
                                if (currentChannelIndex == reqChannelIdx && currentStreamUrl == reqUrl) {
                                    val nextUrl = fastestUrl ?: allUrls.firstOrNull { it != reqUrl }
                                    val nextIdx = if (nextUrl != null) allUrls.indexOf(nextUrl).coerceAtLeast(0) else (currentBackupIndex + 1) % allUrls.size
                                    currentBackupIndex = nextIdx
                                    loadLiveStreamUrl(allUrls[nextIdx])
                                }
                            }
                        }
                    } else {
                        frozenTicks = 0
                        if (isLive && rendered > 0 && tickCount % 8 == 0) {
                            AppCacheManager.markStreamSuccess(currentTitle, currentStreamUrl)
                        }
                    }
                    lastRenderedFrames = rendered
                }

                // #11 Tự nạp trước tập tiếp theo khi còn 45 giây cuối (Pre-warm HLS Manifest & khử tập trùng)
                if (!isLive && preWarmedEpisodeUrl == null && liveDur > 120_000L &&
                    (liveDur - livePos) in 10_000L..45_000L
                ) {
                    val nextEp = availableEpisodes.getOrNull(currentEpisodeIndex + 1)
                    if (nextEp != null) {
                        preWarmedEpisodeUrl = nextEp.linkM3u8 ?: nextEp.linkEmbed ?: "ready"
                        showTransientBadge("⏭️ Sắp chuyển sang: ${nextEp.name}", 2500L)
                        scope.launch {
                            var warmUrl = nextEp.linkM3u8?.trim() ?: ""
                            val warmNeedsResolve = warmUrl.isBlank() || warmUrl.startsWith("cobe_ep_") || warmUrl.startsWith("vsmov_vid_")
                            if (warmNeedsResolve && repository != null) {
                                val warmCands = buildList {
                                    if (warmUrl.isNotBlank()) add(warmUrl)
                                    if (nextEp.slug.startsWith("cobe_ep_") || nextEp.slug.startsWith("vsmov_vid_")) add(nextEp.slug)
                                    addAll(nextEp.backupStreams)
                                }.filter { it.isNotBlank() }.distinct()
                                warmUrl = ""
                                for (cand in warmCands) {
                                    val resolved = try { repository.resolveAnyVodCandidate(cand) } catch (_: Exception) { null }
                                    if (!resolved.isNullOrBlank() && resolved.startsWith("http")) {
                                        warmUrl = resolved
                                        break
                                    }
                                }
                            }
                            if (warmUrl.startsWith("http")) {
                                preWarmedEpisodeUrl = warmUrl
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    com.duytv.app.util.HlsAdBlockEngine.preWarmStreamManifest(warmUrl)
                                }
                            }
                        }
                    }
                }

                if (!isLive && tickCount % 10 == 0) {
                    WatchHistoryManager.saveProgress(
                        context = context,
                        slug = slug,
                        movieTitle = currentTitle,
                        episodeName = currentEpisodeName,
                        streamUrl = currentStreamUrl,
                        posterUrl = currentPosterUrl,
                        positionMs = livePos,
                        durationMs = liveDur
                    )
                }
            }
        }
    }

    fun playVodEpisodeAt(targetIndex: Int, isAutoAdvance: Boolean = false) {
        if (isLive || targetIndex !in availableEpisodes.indices) return
        val ep = availableEpisodes[targetIndex]
        val player = exoPlayer ?: return

        val preWarmedForNext = if (targetIndex == currentEpisodeIndex + 1) {
            preWarmedEpisodeUrl?.takeIf { it.startsWith("http") }
        } else null

        errorRetryJob?.cancel()
        failoverSwitchJob?.cancel()
        serverSwitchJob?.cancel()
        episodeSwitchJob?.cancel()
        episodeSwitchJob = scope.launch {
            var nextUrl = preWarmedForNext.orEmpty()
            if (nextUrl.isBlank()) {
                val rawCandidates = buildList {
                    ep.linkM3u8?.let { add(it) }
                    if (ep.slug.startsWith("cobe_ep_") || ep.slug.startsWith("vsmov_vid_")) add(ep.slug)
                    addAll(ep.backupStreams)
                }.filter { it.isNotBlank() }.distinct()
                for (cand in rawCandidates) {
                    if (!isActive) return@launch
                    val resolved = if (repository != null) repository.resolveAnyVodCandidate(cand) else cand
                    if (!isActive) return@launch
                    if (!resolved.isNullOrBlank()) {
                        nextUrl = resolved
                        break
                    }
                }
            }
            if (!isActive || nextUrl.isBlank()) return@launch

            streamAttempts.reset()
            activeVodBackupUrls = ep.backupStreams
            preWarmedEpisodeUrl = null
            activeSubtitleData = null
            appliedSubUrl = null
            currentEpisodeName = ep.name
            currentStreamUrl = nextUrl
            currentBackupIndex = 0
            currentPosMs = 0L
            pendingSeekPosMs = null
            seekDeltaText = ""
            errorMessage = null

            // Lưu nhớ ngay lập tức tập mới đang coi vào WatchHistoryManager
            WatchHistoryManager.saveProgress(
                context = context,
                slug = slug,
                movieTitle = currentTitle,
                episodeName = ep.name,
                streamUrl = nextUrl,
                posterUrl = currentPosterUrl,
                positionMs = 1000L,
                durationMs = 0L,
                forceSave = true
            )

            try {
                val newMediaSource = buildStreamMediaSource(context, nextUrl, isLive = false, subtitleUrl = null)
                errorRetryJob?.cancel()
                player.stop()
                player.clearMediaItems()
                player.setMediaSource(newMediaSource)
                player.prepare()
                player.seekTo(0L)
                player.play()
            } catch (_: Exception) {}

            showControls = false
            showEpisodeRibbon = false
            channelOsdVisible = false
        }
    }

    DisposableEffect(exoPlayer) {
        val attempts = streamAttempts
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                currentTracks = tracks
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                try { loudnessEnhancer?.release() } catch (_: Throwable) {}
                loudnessEnhancer = null
                try { dynamicsProcessing?.release() } catch (_: Throwable) {}
                dynamicsProcessing = null
                if (audioSessionId != C.AUDIO_SESSION_ID_UNSET && audioSessionId > 0) {
                    try {
                        loudnessEnhancer = LoudnessEnhancer(audioSessionId)
                    } catch (_: Throwable) {}
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = (playbackState == Player.STATE_BUFFERING)
                if (playbackState == Player.STATE_BUFFERING) {
                    if (zeroStallFailoverEnabled && getActiveLiveUrls().size > 1) {
                        val reqChannelIdx = currentChannelIndex
                        val reqUrl = currentStreamUrl
                        stallTimerJob?.cancel()
                        stallTimerJob = scope.launch {
                            delay(if (isLive) 1800L else 4500L) // Chờ 1.8s (Live siêu nhanh) / 4.5s (Phim) rồi tự động đổi sang Server dự phòng
                            if (currentChannelIndex != reqChannelIdx || currentStreamUrl != reqUrl) return@launch
                            val allUrls = getActiveLiveUrls()
                            if (allUrls.size > 1) {
                                val backupCandidates = allUrls.filterNot { it == reqUrl }
                                val fastestUrl = if (isLive) {
                                    com.duytv.app.util.HlsAdBlockEngine.raceFastestHealthyStream(backupCandidates, 750L)
                                } else null
                                if (currentChannelIndex != reqChannelIdx || currentStreamUrl != reqUrl) return@launch
                                val nextBackupIdx = if (fastestUrl != null) {
                                    allUrls.indexOf(fastestUrl).takeIf { it >= 0 } ?: ((currentBackupIndex + 1) % allUrls.size)
                                } else {
                                    (currentBackupIndex + 1) % allUrls.size
                                }
                                currentBackupIndex = nextBackupIdx
                                errorMessage = null
                                channelOsdVisible = false
                                // Đánh dấu làm mát tạm thời luồng vừa treo để tránh tự nhảy ngược lại nguồn lag
                                AppCacheManager.markStreamFailed(reqUrl, isFatal = false)
                                loadLiveStreamUrl(allUrls[nextBackupIdx])
                            }
                        }
                    }
                } else if (playbackState == Player.STATE_READY) {
                    attempts.reset()
                    decoderRetryCount = 0
                    stallTimerJob?.cancel()
                    errorRetryJob?.cancel()
                    errorMessage = null
                    val dur = safeDurationMs(exoPlayer)
                    if (dur > 0L) totalDurationMs = dur
                    if (isLive) {
                        AppCacheManager.markStreamSuccess(currentTitle, currentStreamUrl)
                    } else if (autoSkipIntroEnabled && !hasSkippedIntroForEpisode && availableEpisodes.size > 1) {
                        // #12 Smart Auto-Skip Intro Guard ngay khi tập phim vừa STATE_READY lần đầu
                        hasSkippedIntroForEpisode = true
                        if (exoPlayer.currentPosition < 10_000L && totalDurationMs > 600_000L) {
                            exoPlayer.seekTo(85_000L)
                            channelOsdName = currentTitle
                            channelOsdSub = "⏭️ Đã tự động bỏ qua mở đầu 85s"
                            channelOsdLogo = currentPosterUrl
                            channelOsdVisible = true
                            channelOsdJob?.cancel()
                            channelOsdJob = scope.launch {
                                delay(2500L)
                                channelOsdVisible = false
                            }
                        }
                    }
                } else if (playbackState == Player.STATE_ENDED && isLive) {
                    // Luồng Live HLS hết chunk/ngắt đột ngột -> tự tái kết nối có kiểm soát backoff (chống vòng lặp vô hạn)
                    attempts.failed(currentChannelIndex, currentEpisodeName, currentStreamUrl)
                    errorRetryJob?.cancel()
                    errorRetryJob = scope.launch {
                        val waitMs = attempts.nextDelay() ?: run {
                            errorMessage = "Luồng trực tiếp tạm gián đoạn. Bấm ĐỔI NGUỒN để thử lại."
                            return@launch
                        }
                        delay(waitMs)
                        if (exoPlayer.playbackState == Player.STATE_READY) return@launch
                        attempts.beginRound()
                        val urls = getActiveLiveUrls()
                        val nextIdx = if (urls.size > 1) (currentBackupIndex + 1) % urls.size else 0
                        currentBackupIndex = nextIdx
                        val nextUrl = urls.getOrNull(nextIdx) ?: currentStreamUrl
                        loadLiveStreamUrl(nextUrl)
                    }
                } else if (playbackState == Player.STATE_ENDED && !isLive) {
                    val normEp = MovieRepository.normalizeEpisodeKey(currentEpisodeName)
                    val activeIdx = availableEpisodes.indexOfFirst {
                        MovieRepository.normalizeEpisodeKey(it.name) == normEp ||
                            (!it.linkM3u8.isNullOrBlank() && it.linkM3u8 == currentStreamUrl) ||
                            it.backupStreams.contains(currentStreamUrl)
                    }
                    if (activeIdx >= 0 && activeIdx + 1 < availableEpisodes.size) {
                        playVodEpisodeAt(activeIdx + 1, isAutoAdvance = true)
                    } else {
                        WatchHistoryManager.saveProgress(
                            context, slug, currentTitle, currentEpisodeName, currentStreamUrl, currentPosterUrl, 1000L, totalDurationMs, forceSave = true
                        )
                    }
                }
            }

            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                MainActivity.notifyPlaybackState(playing)
            }

            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                val width = videoSize.width
                val height = videoSize.height
                val baseRes = when {
                    width >= 11520 || height >= 6480 -> "12K Ultra HD"
                    width >= 7680 || height >= 4320 -> "8K Ultra HD"
                    width >= 5120 || height >= 2880 -> "5K / 6K Ultra HD"
                    width >= 3840 || height >= 2160 -> "4K Ultra HD"
                    width >= 2560 || height >= 1440 -> "2K QHD"
                    width >= 1920 || height >= 1080 -> "1080p FHD"
                    width >= 1280 || height >= 720 -> "720p HD"
                    else -> if (width > 0) "${width}x${height}" else "Auto HD"
                }
                videoResolution = com.duytv.app.util.AiSuperResolutionEngine.formatUpscaledResolutionBadge(
                    context = context,
                    sourceWidth = width,
                    sourceHeight = height,
                    baseLabel = baseRes
                )
            }

            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    errorMessage = null
                    exoPlayer.seekToDefaultPosition()
                    exoPlayer.prepare()
                    exoPlayer.play()
                    return
                }
                if (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                ) {
                    decoderRetryCount++
                    if (decoderRetryCount <= 2) {
                        errorMessage = null
                        val savedPos = maxOf(0L, exoPlayer.currentPosition)
                        val shouldStepDownQuality = decoderRetryCount == 2
                        decoderRetryJob?.cancel()
                        decoderRetryJob = scope.launch {
                            try {
                                if (shouldStepDownQuality) {
                                    val isLowRam = com.duytv.app.util.HardwareOptimizer.getProfile(context).isLowRamDevice
                                    val maxW = if (isLowRam) 1280 else 1920
                                    val maxH = if (isLowRam) 720 else 1080
                                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                        .buildUpon()
                                        .clearVideoSizeConstraints()
                                        .setForceHighestSupportedBitrate(false)
                                        .setMaxVideoSize(maxW, maxH)
                                        .build()
                                }
                                exoPlayer.stop()
                                delay(250L)
                                exoPlayer.prepare()
                                if (!isLive && savedPos > 0L) {
                                    exoPlayer.seekTo(savedPos)
                                }
                                exoPlayer.play()
                            } catch (_: Exception) {}
                        }
                        return
                    }
                }
                if (isLive &&
                    (currentStreamUrl.contains(".m3u8", ignoreCase = true) || currentStreamUrl.contains("/hls/", ignoreCase = true)) &&
                    com.duytv.app.util.HlsAdBlockEngine.isChunklessAllowedForUrl(currentStreamUrl) &&
                    (error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED)
                ) {
                    // Fallback an toàn: tắt chunkless preparation cho host này nếu luồng TS IPTV thiếu/lệch CODECS
                    com.duytv.app.util.HlsAdBlockEngine.disableChunklessForUrl(currentStreamUrl)
                    errorMessage = null
                    loadLiveStreamUrl(currentStreamUrl)
                    return
                }
                stallTimerJob?.cancel()
                attempts.failed(currentChannelIndex, currentEpisodeName, currentStreamUrl)
                val status = generateSequence<Throwable>(error) { it.cause }
                    .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                    .firstOrNull()?.responseCode
                val isUnreachableHost = generateSequence<Throwable>(error) { it.cause }.any {
                    it is java.net.UnknownHostException || it is java.net.ConnectException
                }
                if (StreamPolicy.isMissing(status) || error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND) {
                    AppCacheManager.markStreamFailed(currentStreamUrl, isFatal = true)
                } else if (isUnreachableHost ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                    error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
                ) {
                    AppCacheManager.markStreamFailed(currentStreamUrl)
                }

                val allUrls = getActiveLiveUrls()
                fun canTry(url: String) = attempts.canTry(url) &&
                    !com.duytv.app.data.DeadLinkManager.isDead(url)
                val targetNextUrl = allUrls.firstOrNull { canTry(it) }

                if (targetNextUrl != null && targetNextUrl != currentStreamUrl) {
                    currentBackupIndex = allUrls.indexOf(targetNextUrl).coerceAtLeast(0)
                    errorMessage = null
                    channelOsdVisible = false
                    loadLiveStreamUrl(targetNextUrl)
                } else {
                    if (!isLive) {
                        errorMessage = "Đang làm mới luồng phát dự phòng..."
                    }
                    errorRetryJob?.cancel()
                    errorRetryJob = scope.launch {
                        // Tự đồng bộ nhanh nguồn TV từ GitHub khi tất cả link trong RAM đều chết (single-flight, progressive 0s/30s/60s, tối đa 3 lần/kênh)
                        val healCooldown = MovieRepository.liveCloudHealCooldownMs(liveCloudHealCount)
                        if (isLive && repository != null && !isLiveCloudHealing && liveCloudHealCount < 3 &&
                            (liveCloudHealCount == 0 || (System.currentTimeMillis() - lastLiveCloudHealMs >= healCooldown))
                        ) {
                            val targetChannelIdx = currentChannelIndex
                            val targetChannelKey = MovieRepository.normalizeChannelKey(
                                availableChannels.getOrNull(targetChannelIdx)?.name ?: currentTitle
                            )
                            isLiveCloudHealing = true
                            lastLiveCloudHealMs = System.currentTimeMillis()
                            liveCloudHealCount++
                            errorMessage = "Đang tự đồng bộ luồng phát mới từ đám mây..."
                            val freshTvData = try {
                                repository.refreshCleanTvChannelsFast()
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                null
                            } finally {
                                isLiveCloudHealing = false
                            }
                            if (freshTvData != null && freshTvData.channels.isNotEmpty()) {
                                val currentKeyNow = MovieRepository.normalizeChannelKey(
                                    availableChannels.getOrNull(currentChannelIndex)?.name ?: currentTitle
                                )
                                if (currentChannelIndex != targetChannelIdx || currentKeyNow != targetChannelKey) {
                                    return@launch
                                }
                                val matchedIdx = MovieRepository.resolveRefreshedChannelIndex(
                                    freshTvData.channels, targetChannelKey
                                )
                                if (matchedIdx < 0) {
                                    errorMessage = "Kênh này tạm gián đoạn từ nhà đài. Vui lòng thử lại sau."
                                    return@launch
                                }
                                availableChannels = freshTvData.channels
                                currentChannelIndex = matchedIdx
                                val refreshedUrls = getActiveLiveUrls()
                                val brandNewUrl = refreshedUrls.firstOrNull { it != currentStreamUrl && canTry(it) }
                                if (brandNewUrl != null) {
                                    currentBackupIndex = refreshedUrls.indexOf(brandNewUrl).coerceAtLeast(0)
                                    errorMessage = null
                                    channelOsdVisible = false
                                    loadLiveStreamUrl(brandNewUrl)
                                    return@launch
                                }
                                errorMessage = "Kênh này tạm gián đoạn từ nhà đài. Đang chờ nguồn dự phòng mới..."
                                return@launch
                            }
                        }

                        // #3 Smart VOD Server Failover: Tìm link tập hiện tại từ Server dự phòng nếu có
                        if (!isLive && repository != null) {
                            val normTargetEp = MovieRepository.normalizeEpisodeKey(currentEpisodeName)
                            val altEpUrl = try {
                                val detail = AppCacheManager.getCachedMovieDetail(slug) ?: repository.getMovieDetail(slug)
                                detail?.episodes?.asSequence()
                                    ?.flatMap { it.serverData.asSequence() }
                                    ?.firstOrNull {
                                        MovieRepository.normalizeEpisodeKey(it.name) == normTargetEp &&
                                            !it.linkM3u8.isNullOrBlank() &&
                                            canTry(it.linkM3u8.orEmpty())
                                    }?.linkM3u8
                            } catch (_: Exception) { null }
                            if (!altEpUrl.isNullOrBlank()) {
                                val savedPos = maxOf(0L, currentPosMs)
                                errorMessage = null
                                currentStreamUrl = altEpUrl
                                val newMedia = buildStreamMediaSource(
                                    context = context,
                                    url = altEpUrl,
                                    isLive = false,
                                    subtitleUrl = activeSubtitleData ?: subtitleUrl
                                )
                                exoPlayer.stop()
                                exoPlayer.setMediaSource(newMedia)
                                exoPlayer.prepare()
                                if (savedPos > 1000L) exoPlayer.seekTo(savedPos)
                                exoPlayer.play()
                                return@launch
                            }
                        }

                        val waitMs = attempts.nextDelay()
                        if (waitMs == null) {
                            errorMessage = "Không thể phát. Hãy kiểm tra mạng hoặc đổi nguồn."
                            return@launch
                        }
                        delay(waitMs)
                        if (exoPlayer.playbackState == Player.STATE_READY) return@launch
                        attempts.beginRound()
                        if (isLive && allUrls.isNotEmpty()) {
                            currentBackupIndex = 0
                            loadLiveStreamUrl(getActiveLiveUrls().firstOrNull() ?: allUrls.first())
                        } else {
                            exoPlayer.prepare()
                            if (currentPosMs > 1000L) exoPlayer.seekTo(currentPosMs)
                            exoPlayer.play()
                        }
                    }
                }
            }
        }
        exoPlayer.addListener(listener)

        onDispose {
            episodeSwitchJob?.cancel()
            failoverSwitchJob?.cancel()
            serverSwitchJob?.cancel()
            decoderRetryJob?.cancel()
            stallTimerJob?.cancel()
            errorRetryJob?.cancel()
            aspectBadgeJob?.cancel()
            numberInputJob?.cancel()
            channelOsdJob?.cancel()
            seekJob?.cancel()
            MainActivity.notifyPlaybackState(false)
            if (!isLive) {
                val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                val dur = safeDurationMs(exoPlayer)
                WatchHistoryManager.saveProgress(
                    context, slug, currentTitle, currentEpisodeName, currentStreamUrl, currentPosterUrl, pos, dur, forceSave = true
                )
                val appCtx = context.applicationContext
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    WatchHistoryManager.syncWithLanHub(appCtx)
                }
            }
            try { loudnessEnhancer?.release() } catch (_: Throwable) {}
            loudnessEnhancer = null
            try { dynamicsProcessing?.release() } catch (_: Throwable) {}
            dynamicsProcessing = null
            try { playerViewRef?.player = null } catch (_: Exception) {}
            exoPlayer.removeListener(listener)
            exoPlayer.stop()
            exoPlayer.release()
        }
    }

    fun cycleAudioBoost() {
        val nextBoost = when (audioBoostPercent) {
            100 -> 150
            150 -> 200
            else -> 100
        }
        isDrcVoiceEnabled = false
        AppCacheManager.savePreferredDrcVoice(context, false)
        audioBoostPercent = nextBoost
        AppCacheManager.savePreferredAudioBoost(context, nextBoost)
        showTransientBadge("🔊 KHUẾCH ĐẠI ÂM LƯỢNG: $nextBoost%", 2000L)
    }

    // Áp dụng tốc độ phát đã nhớ cho VOD và khóa cứng 1.0x cho Live TV tránh cạn buffer
    LaunchedEffect(exoPlayer, isLive) {
        try {
            val targetSpeed = if (isLive) 1.0f else playbackSpeed
            exoPlayer.setPlaybackSpeed(targetSpeed)
        } catch (_: Exception) {}
    }

    // True Hardware Night Mode DRC (DynamicsProcessing API 28+ nén tiếng nổ + nâng lời thoại, fallback +4dB êm tai)
    LaunchedEffect(isDrcVoiceEnabled, audioBoostPercent, loudnessEnhancer, exoPlayer) {
        delay(250L)
        val sessionId = exoPlayer.audioSessionId
        val audioMime = exoPlayer.audioFormat?.sampleMimeType?.lowercase().orEmpty()
        val isCompressedPassthrough = audioMime.contains("ac3") || audioMime.contains("eac3") ||
            audioMime.contains("dts") || audioMime.contains("truehd") || audioMime.contains("mlp") || audioMime.contains("mat")

        if (isDrcVoiceEnabled) {
            var appliedRealDrc = false
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                sessionId != C.AUDIO_SESSION_ID_UNSET && sessionId > 0 && !isCompressedPassthrough
            ) {
                try {
                    dynamicsProcessing?.release()
                    dynamicsProcessing = null
                    val cfg = DynamicsProcessing.Config.Builder(
                        DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                        1,
                        true, 3,   // 3-band pre-EQ nâng dải giọng nói 1kHz-3.2kHz
                        true, 1,   // 1-band MBC nén tiếng nổ lớn (threshold -22dB, ratio 4.5:1)
                        false, 0,
                        true       // Limiter trần -1.5dB chống giật mình ban đêm
                    ).build()
                    val dp = DynamicsProcessing(0, sessionId, cfg).apply {
                        val preEq = getPreEqByChannelIndex(0)
                        preEq.isEnabled = true
                        preEq.getBand(0).apply { isEnabled = true; cutoffFrequency = 300f; gain = -2.0f }
                        preEq.getBand(1).apply { isEnabled = true; cutoffFrequency = 3200f; gain = 4.0f }
                        preEq.getBand(2).apply { isEnabled = true; cutoffFrequency = 16000f; gain = -1.5f }
                        setPreEqAllChannelsTo(preEq)

                        val mbc = getMbcByChannelIndex(0)
                        mbc.isEnabled = true
                        mbc.getBand(0).apply {
                            isEnabled = true
                            cutoffFrequency = 20000f
                            attackTime = 8f
                            releaseTime = 160f
                            ratio = 4.5f
                            threshold = -22f
                            kneeWidth = 6f
                            noiseGateThreshold = -70f
                            expanderRatio = 1.0f
                            preGain = 4.0f
                            postGain = 2.0f
                        }
                        setMbcAllChannelsTo(mbc)

                        val limiter = getLimiterByChannelIndex(0).apply {
                            isEnabled = true
                            attackTime = 2f
                            releaseTime = 80f
                            ratio = 10f
                            threshold = -1.5f
                            postGain = 0f
                        }
                        setLimiterAllChannelsTo(limiter)
                        enabled = true
                    }
                    dynamicsProcessing = dp
                    try { loudnessEnhancer?.enabled = false } catch (_: Throwable) {}
                    appliedRealDrc = true
                } catch (_: Throwable) {
                    try { dynamicsProcessing?.release() } catch (_: Throwable) {}
                    dynamicsProcessing = null
                }
            }
            if (!appliedRealDrc) {
                try {
                    loudnessEnhancer?.setTargetGain(400) // Fallback êm dịu +4dB thay vì +12dB gây chói
                    loudnessEnhancer?.enabled = true
                } catch (_: Throwable) {}
            }
        } else {
            try { dynamicsProcessing?.enabled = false } catch (_: Throwable) {}
            try { dynamicsProcessing?.release() } catch (_: Throwable) {}
            dynamicsProcessing = null
            try {
                val le = loudnessEnhancer
                if (le != null) {
                    val gainMilliBels = when (audioBoostPercent) {
                        150 -> 800
                        200 -> 1500
                        else -> 0
                    }
                    le.setTargetGain(gainMilliBels)
                    le.enabled = (gainMilliBels > 0)
                }
            } catch (_: Throwable) {}
        }
    }

    // Hạ độ sáng tấm nền phần cứng (Hardware Backlight Dimming) khi bật chế độ Tắt màn hình chỉ nghe tiếng
    DisposableEffect(isScreenOffAudioMode) {
        val window = (context as? Activity)?.window
        if (isScreenOffAudioMode && window != null) {
            try {
                val lp = window.attributes
                lp.screenBrightness = 0.01f
                window.attributes = lp
            } catch (_: Exception) {}
        }
        onDispose {
            if (window != null) {
                try {
                    val lp = window.attributes
                    lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    window.attributes = lp
                } catch (_: Exception) {}
            }
        }
    }

    fun enterPictureInPictureSafe(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return false
        val act = context as? Activity ?: return false
        showControls = false
        showQuickActionSheet = false
        showChannelRibbon = false
        showQualityMenu = false
        return try {
            val pipParams = android.app.PictureInPictureParams.Builder()
                .setAspectRatio(android.util.Rational(16, 9))
                .build()
            act.enterPictureInPictureMode(pipParams)
            true
        } catch (_: Exception) {
            false
        }
    }

    // Khôi phục độ sáng về mặc định hệ thống khi tắt hẹn giờ ngủ
    LaunchedEffect(sleepTimerMinutes) {
        if (sleepTimerMinutes == 0 && !isScreenOffAudioMode) {
            try {
                val window = (context as? Activity)?.window
                if (window != null) {
                    val lp = window.attributes
                    if (lp.screenBrightness in 0f..0.4f) {
                        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                        window.attributes = lp
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun toggleCurrentChannelFavorite() {
        if (!isLive) return
        val nowFav = AppCacheManager.toggleFavoriteChannel(context, currentTitle)
        isCurrentChannelFav = nowFav
        showTransientBadge(if (nowFav) "⭐ ĐÃ GHIM '$currentTitle' VÀO YÊU THÍCH" else "Đã bỏ ghim '$currentTitle'")
    }

    fun applyQualitySetting(mode: String) {
        selectedQualityMode = mode
        val base = exoPlayer.trackSelectionParameters.buildUpon()
            .clearVideoSizeConstraints()
            .setMaxVideoBitrate(Int.MAX_VALUE)
        exoPlayer.trackSelectionParameters = when (mode) {
            "12K" -> base
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .setMinVideoSize(7680, 4320)
                .setForceHighestSupportedBitrate(true)
                .build()
            "8K" -> base
                .setMaxVideoSize(7680, 4320)
                .setMinVideoSize(3840, 2160)
                .setForceHighestSupportedBitrate(true)
                .build()
            "4K" -> base
                .setMaxVideoSize(3840, 2160)
                .setMinVideoSize(2560, 1440)
                .setForceHighestSupportedBitrate(true)
                .build()
            "2K" -> base
                .setMaxVideoSize(2560, 1440)
                .setMinVideoSize(1920, 1080)
                .setForceHighestSupportedBitrate(true)
                .build()
            "1080P" -> base
                .setMaxVideoSize(1920, 1080)
                .setMinVideoSize(1280, 720)
                .setForceHighestSupportedBitrate(true)
                .build()
            "720P" -> base
                .setMaxVideoSize(1280, 720)
                .setForceHighestSupportedBitrate(false)
                .build()
            else -> base
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .setMaxAudioBitrate(Int.MAX_VALUE)
                .setForceHighestSupportedBitrate(true)
                .build()
        }
        showQualityMenu = false
    }

    fun cyclePlaybackSpeed() {
        val nextSpeed = when (playbackSpeed) {
            1.0f -> 1.25f
            1.25f -> 1.5f
            1.5f -> 2.0f
            else -> 1.0f
        }
        playbackSpeed = nextSpeed
        AppCacheManager.savePreferredPlaybackSpeed(context, nextSpeed)
        exoPlayer.setPlaybackSpeed(nextSpeed)
        showControls = true
    }

    fun triggerSeek(deltaSeconds: Int) {
        if (isLive || totalDurationMs <= 1000L) return
        val deltaMs = deltaSeconds * 1000L
        val basePos = pendingSeekPosMs ?: exoPlayer.currentPosition
        val newTarget = (basePos + deltaMs).coerceIn(0L, maxOf(0L, totalDurationMs - 1000L))
        pendingSeekPosMs = newTarget
        currentPosMs = newTarget
        showControls = true

        val diffSec = (newTarget - exoPlayer.currentPosition) / 1000
        val sign = if (diffSec >= 0) "+" else "-"
        val absSec = abs(diffSec)
        val m = absSec / 60
        val s = absSec % 60
        seekDeltaText = if (m > 0) {
            String.format(Locale.getDefault(), "%s%d:%02d", sign, m, s)
        } else {
            String.format(Locale.getDefault(), "%s%ds", sign, s)
        }

        seekJob?.cancel()
        seekJob = scope.launch {
            delay(500)
            pendingSeekPosMs?.let { finalPos ->
                exoPlayer.seekTo(finalPos)
            }
            delay(400)
            pendingSeekPosMs = null
            seekDeltaText = ""
        }
    }

    fun handleSeek(forward: Boolean, isDedicatedMediaKey: Boolean, repeatCount: Int = 0) {
        val now = System.currentTimeMillis()
        if (now - lastSeekTimestamp < 800) {
            seekConsecutiveCount++
        } else {
            seekConsecutiveCount = 0
        }
        lastSeekTimestamp = now

        val stepSeconds = if (isDedicatedMediaKey) {
            // Nút >> hoặc << chuyên dụng trên Remote TV Sharp / Android TV:
            // Nhảy siêu tốc, dứt khoát!
            when {
                repeatCount >= 10 -> 300 // Giữ chặt: 5 phút / nhịp!
                repeatCount >= 4  -> 120 // Giữ phím: 2 phút / nhịp!
                repeatCount >= 1  -> 60  // Giữ phím: 1 phút / nhịp!
                seekConsecutiveCount >= 6 -> 300 // Bấm dồn dập: 5 phút / lần!
                seekConsecutiveCount >= 4 -> 120 // Bấm dồn dập: 2 phút / lần!
                seekConsecutiveCount >= 2 -> 60  // Bấm dồn dập: 1 phút / lần!
                seekConsecutiveCount >= 1 -> 45  // Bấm phát 2: 45s
                else                      -> 30  // Bấm phát 1: 30s
            }
        } else {
            // Phím mũi tên D-Pad Trái / Phải: Tinh chỉnh
            when {
                repeatCount >= 15 -> 180 // 3 phút
                repeatCount >= 8  -> 60  // 1 phút
                repeatCount >= 3  -> 30  // 30s
                seekConsecutiveCount >= 10 -> 120 // 2 phút
                seekConsecutiveCount >= 6  -> 60  // 1 phút
                seekConsecutiveCount >= 3  -> 30  // 30s
                else                       -> 10  // 10s
            }
        }
        triggerSeek(if (forward) stepSeconds else -stepSeconds)
    }

    fun switchToChannel(targetIndex: Int) {
        val channels = availableChannels
        if (channels.isEmpty()) return
        numberInputJob?.cancel()
        numberInputBuffer = ""
        streamAttempts.reset()
        val safeIndex = (targetIndex % channels.size + channels.size) % channels.size
        if (currentChannelIndex >= 0 && currentChannelIndex != safeIndex) {
            previousVisitedChannelIndex = currentChannelIndex
        }
        currentChannelIndex = safeIndex
        currentBackupIndex = 0
        errorMessage = null
        liveOffsetMs = 0L
        val ch = channels[safeIndex]
        val bestUrl = AppCacheManager.rankHealthyStreams(ch.name, ch.allStreamUrls()).firstOrNull() ?: ch.streamUrl
        // Nếu đang ở chế độ chiếu video từ điện thoại hoặc xem phim VOD (!isLive), phải chuyển sang Player Live thực thụ
        if (!isLive) {
            onNavigate?.invoke(
                com.duytv.app.AppScreen.Player(
                    slug = "live_${ch.name.hashCode()}",
                    movieTitle = ch.name,
                    episodeName = "TRỰC TIẾP",
                    streamUrl = bestUrl,
                    posterUrl = ch.logoUrl,
                    backupUrls = ch.allStreamUrls()
                )
            )
            return
        }
        currentTitle = ch.name
        currentPosterUrl = ch.logoUrl
        currentGroupName = ch.groupTitle

        loadLiveStreamUrl(bestUrl)
        showChannelOsd(ch, safeIndex, channels.size, sourceIdx = 0)
    }

    fun nextChannel() {
        val nextIdx = if (currentChannelIndex < 0) 0 else currentChannelIndex + 1
        switchToChannel(nextIdx)
    }

    fun previousChannel() {
        val prevIdx = if (currentChannelIndex < 0) availableChannels.size - 1 else currentChannelIndex - 1
        switchToChannel(prevIdx)
    }

    fun handleNumberKeyInput(digit: Int) {
        if (!isLive || availableChannels.isEmpty()) return
        // #10 Phím số 0 trên Remote TV: Đảo nhanh về kênh vừa xem trước đó (Last Channel Quick Recall)
        if (digit == 0 && numberInputBuffer.isEmpty() && previousVisitedChannelIndex in availableChannels.indices) {
            switchToChannel(previousVisitedChannelIndex)
            return
        }
        val nextBuf = if (numberInputBuffer.length >= 3) "$digit" else "$numberInputBuffer$digit"
        numberInputBuffer = nextBuf
        val chNum = nextBuf.toIntOrNull() ?: return
        val previewCh = availableChannels.getOrNull(chNum - 1)
        channelOsdName = "🔢 KÊNH SỐ: $nextBuf"
        channelOsdSub = if (previewCh != null) "Sắp chuyển tới: ${previewCh.name}" else "Tối đa ${availableChannels.size} kênh"
        channelOsdLogo = previewCh?.logoUrl
        channelOsdVisible = true
        numberInputJob?.cancel()
        numberInputJob = scope.launch {
            delay(1300)
            val targetNum = numberInputBuffer.toIntOrNull()
            numberInputBuffer = ""
            if (targetNum != null && targetNum in 1..availableChannels.size) {
                switchToChannel(targetNum - 1)
            } else {
                channelOsdVisible = false
            }
        }
    }

    fun switchBackupSource() {
        val allUrls = getActiveLiveUrls()
        if (allUrls.size <= 1) return
        streamAttempts.reset()
        val nextIdx = (currentBackupIndex + 1) % allUrls.size
        currentBackupIndex = nextIdx
        errorMessage = null
        loadLiveStreamUrl(allUrls[nextIdx])
        val ch = if (isLive) availableChannels.getOrNull(currentChannelIndex) else null
        if (ch != null) {
            showChannelOsd(ch, currentChannelIndex, availableChannels.size, sourceIdx = nextIdx)
        } else {
            showControls = false
            channelOsdName = if (isLive) currentTitle else "$currentTitle • $currentEpisodeName"
            channelOsdSub = "⚡ Đã chuyển sang Đường truyền dự phòng ${nextIdx + 1}/${allUrls.size}"
            channelOsdLogo = currentPosterUrl
            channelOsdVisible = true
            channelOsdJob?.cancel()
            channelOsdJob = scope.launch {
                delay(3500)
                channelOsdVisible = false
            }
        }
    }

    val currentShowQualityMenu by rememberUpdatedState(showQualityMenu)
    val currentShowQuickActionSheet by rememberUpdatedState(showQuickActionSheet)
    val currentShowChannelRibbon by rememberUpdatedState(showChannelRibbon)
    val currentShowEpisodeRibbon by rememberUpdatedState(showEpisodeRibbon)
    val currentShowControls by rememberUpdatedState(showControls)
    val currentIsTouchLocked by rememberUpdatedState(isTouchLocked)
    val currentIsScreenOffAudioMode by rememberUpdatedState(isScreenOffAudioMode)
    val currentPendingSeekPosMs by rememberUpdatedState(pendingSeekPosMs)
    val currentIsPlaying by rememberUpdatedState(isPlaying)
    val currentExoPlayer by rememberUpdatedState(exoPlayer)
    val currentAvailableChannels by rememberUpdatedState(availableChannels)
    val currentAvailableEpisodes by rememberUpdatedState(availableEpisodes)
    val currentEpisodeIdxState by rememberUpdatedState(currentEpisodeIndex)
    val currentTotalDurationState by rememberUpdatedState(totalDurationMs)
    val currentPosState by rememberUpdatedState(currentPosMs)
    val currentOnNavigate by rememberUpdatedState(onNavigate)
    val currentOnClose by rememberUpdatedState(onClose)
    val osdPlayPauseFocusRequester = remember { FocusRequester() }
    val sheetCloseFocusRequester = remember { FocusRequester() }

    val ttsAssistant = remember { VoiceTtsFeedback(context) }

    val voiceManager = remember {
        VoiceAssistantManager(
            context = context,
            onBeforeStartListening = { ttsAssistant.stop() }
        ) { recognizedText, candidates ->
            val player = currentExoPlayer
            fun speakAndReport(message: String, ttsPhrase: String = message, onDone: (() -> Unit)? = null) {
                com.duytv.app.util.VoiceIntentHelper.speakAndReport(
                    voiceManager = this,
                    ttsAssistant = ttsAssistant,
                    scope = scope,
                    message = message,
                    ttsPhrase = ttsPhrase,
                    onAudioDuck = { duck -> isVoiceAudioDucking = duck },
                    onDone = onDone
                )
            }

            fun executeVoiceCommand(cmd: VoiceCommand) {
                when (cmd) {
                    is VoiceCommand.SwitchChannel -> {
                        speakAndReport("Đang mở: ${cmd.channel.name}", "Dạ, đang mở kênh ${cmd.channel.name}")
                        switchToChannel(cmd.index)
                    }
                    is VoiceCommand.OpenApp -> {
                        com.duytv.app.util.VoiceIntentHelper.launchAppByQuery(context, cmd.target)
                        speakAndReport("Đang mở: ${cmd.target.uppercase()}", "Dạ, đang mở ứng dụng ${cmd.target}")
                    }
                    is VoiceCommand.YouTubeSearch -> {
                        com.duytv.app.util.VoiceIntentHelper.launchYouTubeSearch(context, cmd.query)
                        speakAndReport("YouTube: ${cmd.query.uppercase()}", "Dạ, đang tìm trên YouTube: ${cmd.query}")
                    }
                    is VoiceCommand.AdjustVolume -> {
                        val newPct = com.duytv.app.util.VoiceIntentHelper.applySystemVolumeAdjust(
                            context, cmd.isIncrease, cmd.deltaPercent, cmd.scaleFactor
                        )
                        if (cmd.isIncrease && newPct >= 90 && audioBoostPercent < 150) {
                            audioBoostPercent = 150
                            AppCacheManager.savePreferredAudioBoost(context, 150)
                        } else if (!cmd.isIncrease && newPct in 0..20 && audioBoostPercent > 100) {
                            audioBoostPercent = 100
                            AppCacheManager.savePreferredAudioBoost(context, 100)
                        }
                        val uiMsg = if (newPct >= 0) "Âm lượng: $newPct%" else if (cmd.isIncrease) "Đã tăng âm lượng" else "Đã giảm âm lượng"
                        val phrase = when {
                            newPct >= 0 && cmd.isIncrease -> "Dạ, em đã tăng âm lượng lên $newPct phần trăm cho anh rồi ạ"
                            newPct >= 0 -> "Dạ, em đã giảm âm lượng xuống $newPct phần trăm cho anh ạ"
                            cmd.isIncrease -> "Dạ, đã tăng âm lượng to rõ rồi anh nhé"
                            else -> "Dạ, đã giảm âm lượng cho anh ạ"
                        }
                        speakAndReport(uiMsg, phrase)
                    }
                    is VoiceCommand.SetVolumePercent -> {
                        val newPct = com.duytv.app.util.VoiceIntentHelper.applySystemVolumeTarget(
                            context, cmd.percent, cmd.directionHint
                        )
                        val shown = if (newPct >= 0) newPct else cmd.percent
                        if (shown <= 40 && audioBoostPercent > 100) {
                            audioBoostPercent = 100
                            AppCacheManager.savePreferredAudioBoost(context, 100)
                        }
                        speakAndReport("Âm lượng $shown%", "Dạ, em đã chỉnh âm lượng về $shown phần trăm cho anh ạ")
                    }
                    VoiceCommand.ToggleMute -> {
                        com.duytv.app.util.VoiceIntentHelper.toggleSystemMute(context)
                        speakAndReport("Đã bật/tắt tiếng", "Dạ, đã bật tắt tiếng")
                    }
                    is VoiceCommand.SwitchHdmiInput -> {
                        val switched = com.duytv.app.util.VoiceIntentHelper.switchTvInput(context, cmd.inputQuery)
                        if (switched != null) {
                            speakAndReport("Chuyển cổng: $switched", "Dạ, đang chuyển sang $switched")
                        } else {
                            speakAndReport("Chưa tìm thấy cổng ${cmd.inputQuery}", "Dạ, TV không tìm thấy cổng ${cmd.inputQuery}")
                        }
                    }
                    is VoiceCommand.GlobalMediaControl -> {
                        when (cmd.action) {
                            VoiceCommand.MediaKeyAction.PLAY_PAUSE -> {
                                if (player.isPlaying) {
                                    player.pause()
                                    isPlaying = false
                                    speakAndReport("Tạm dừng phát", "Dạ, đã tạm dừng")
                                } else {
                                    player.play()
                                    isPlaying = true
                                    speakAndReport("Tiếp tục phát", "Dạ, đang phát tiếp")
                                }
                            }
                            VoiceCommand.MediaKeyAction.NEXT -> {
                                speakAndReport("Chuyển tiếp", "Dạ, chuyển tiếp")
                                nextChannel()
                            }
                            VoiceCommand.MediaKeyAction.PREVIOUS -> {
                                speakAndReport("Lùi lại", "Dạ, lùi lại")
                                previousChannel()
                            }
                            VoiceCommand.MediaKeyAction.FAST_FORWARD -> {
                                if (!isLive) {
                                    player.seekTo((player.currentPosition + 30_000L).coerceAtLeast(0L))
                                    speakAndReport("Tua nhanh 30 giây", "Dạ, tua nhanh 30 giây")
                                }
                            }
                            VoiceCommand.MediaKeyAction.REWIND -> {
                                if (!isLive) {
                                    player.seekTo((player.currentPosition - 30_000L).coerceAtLeast(0L))
                                    speakAndReport("Tua lùi 30 giây", "Dạ, tua lùi 30 giây")
                                }
                            }
                        }
                    }
                    is VoiceCommand.UiClickText -> {
                        val clicked = com.duytv.app.service.DuyVoiceAccessibilityService.clickNodeByText(cmd.targetText)
                        speakAndReport(
                            if (clicked) "Đã bấm: ${cmd.targetText}" else "Không thấy nút ${cmd.targetText}",
                            if (clicked) "Dạ, đã bấm ${cmd.targetText}" else "Dạ, không thấy mục ${cmd.targetText}"
                        )
                    }
                    is VoiceCommand.UiScroll -> {
                        com.duytv.app.service.DuyVoiceAccessibilityService.scrollWindow(cmd.forward)
                        val msg = if (cmd.forward) "Đã cuộn xuống" else "Đã cuộn lên"
                        speakAndReport(msg, "Dạ, $msg")
                    }
                    is VoiceCommand.RenameDevice -> {
                        val saved = com.duytv.app.util.HardwareOptimizer.saveCustomDeviceName(context, cmd.newName)
                        com.duytv.app.util.LanCommandReceiver.announceDevicePresence(context)
                        speakAndReport("Tên thiết bị: $saved", "Dạ, em đã đổi tên thiết bị này thành $saved rồi ạ")
                    }
                    is VoiceCommand.SystemAction -> {
                        when (cmd.type) {
                            VoiceCommand.SystemActionType.HOME -> {
                                speakAndReport("Về trang chủ", "Dạ, về trang chủ")
                                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                                    addCategory(Intent.CATEGORY_HOME)
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                context.startActivity(homeIntent)
                            }
                            VoiceCommand.SystemActionType.BACK -> {
                                speakAndReport("Quay lại", "Dạ, quay lại")
                                onClose()
                            }
                            VoiceCommand.SystemActionType.WAKEUP -> {
                                speakAndReport("Bật màn hình", "Dạ, đã bật màn hình cho anh")
                                try {
                                    val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                                    @Suppress("DEPRECATION")
                                    val wl = pm?.newWakeLock(
                                        android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                                        android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or
                                        android.os.PowerManager.ON_AFTER_RELEASE,
                                        "DuyTV:ScreenWakeUpAction"
                                    )
                                    wl?.acquire(3000L)
                                } catch (_: Exception) {}
                            }
                            VoiceCommand.SystemActionType.POWER -> {
                                speakAndReport("Đang tắt...", "Dạ, tạm nghỉ màn hình")
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
                                    com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                                ) {
                                    // locked screen
                                } else {
                                    val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                                        addCategory(Intent.CATEGORY_HOME)
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                    }
                                    context.startActivity(homeIntent)
                                }
                            }
                            VoiceCommand.SystemActionType.RECENTS -> {
                                speakAndReport("Đa nhiệm", "Dạ, mở đa nhiệm")
                                com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)
                            }
                            VoiceCommand.SystemActionType.QUICK_SETTINGS -> {
                                speakAndReport("Cài đặt nhanh", "Dạ, mở cài đặt nhanh")
                                com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                            }
                            VoiceCommand.SystemActionType.SCREENSHOT -> {
                                // Ẩn VoiceOverlay 180ms trước khi chụp để ảnh sạch, không bị dính khung mic
                                cancel()
                                scope.launch {
                                    kotlinx.coroutines.delay(180L)
                                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                                        com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT)
                                    }
                                    ttsAssistant.speak("Dạ, đã chụp màn hình")
                                }
                            }
                        }
                    }
                    VoiceCommand.NextChannel -> {
                        speakAndReport("Chuyển kênh tiếp theo", "Dạ, kênh tiếp theo")
                        nextChannel()
                    }
                    VoiceCommand.PreviousChannel -> {
                        speakAndReport("Quay lại kênh trước", "Dạ, quay lại kênh trước")
                        previousChannel()
                    }
                    VoiceCommand.Pause -> {
                        speakAndReport("Tạm dừng phát", "Dạ, đã tạm dừng")
                        player.pause()
                        isPlaying = false
                        com.duytv.app.MainActivity.notifyPlaybackState(false)
                    }
                    VoiceCommand.Resume -> {
                        speakAndReport("Tiếp tục phát", "Dạ, tiếp tục phát")
                        player.play()
                        isPlaying = true
                        com.duytv.app.MainActivity.notifyPlaybackState(true)
                    }
                    VoiceCommand.SwitchBackupSource -> {
                        speakAndReport("Đổi server dự phòng", "Dạ, đã đổi server")
                        switchBackupSource()
                    }
                    VoiceCommand.ToggleStretch -> {
                        val modes = VideoAspectMode.values()
                        val nextIdx = (currentAspectMode.ordinal + 1) % modes.size
                        currentAspectMode = modes[nextIdx]
                        AppCacheManager.savePreferredAspectModeName(context, currentAspectMode.name)
                        speakAndReport(currentAspectMode.label, "Dạ, đã đổi tỷ lệ màn hình")
                    }
                    is VoiceCommand.SeekTo -> {
                        if (!isLive) {
                            val dur = safeDurationMs(player)
                            val safePos = if (dur > 0L) cmd.positionMs.coerceIn(0L, dur) else cmd.positionMs.coerceAtLeast(0L)
                            player.seekTo(safePos)
                            currentPosMs = safePos
                            speakAndReport("Tua đến: ${cmd.label}", "Dạ, đang tua đến ${cmd.label}")
                        } else {
                            speakAndReport("Truyền hình không hỗ trợ tua", "Dạ, truyền hình trực tiếp không hỗ trợ tua")
                        }
                    }
                    is VoiceCommand.SeekDelta -> {
                        if (!isLive) {
                            triggerSeek(cmd.deltaSeconds)
                            speakAndReport("Tua: ${cmd.label}", "Dạ, đã tua ${cmd.label}")
                        } else {
                            speakAndReport("Truyền hình không hỗ trợ tua", "Dạ, truyền hình trực tiếp không hỗ trợ tua")
                        }
                    }
                    is VoiceCommand.SetPlaybackSpeed -> {
                        if (!isLive) {
                            playbackSpeed = cmd.speed
                            AppCacheManager.savePreferredPlaybackSpeed(context, cmd.speed)
                            player.setPlaybackSpeed(cmd.speed)
                            speakAndReport("Tốc độ: ${cmd.label}", "Dạ, đã chuyển tốc độ phát ${cmd.label}")
                        } else {
                            speakAndReport("TV trực tiếp giữ tốc độ 1.0x", "Dạ, truyền hình trực tiếp giữ tốc độ chuẩn ạ")
                        }
                    }
                    VoiceCommand.ToggleClearDialog -> {
                        isDrcVoiceEnabled = !isDrcVoiceEnabled
                        AppCacheManager.savePreferredDrcVoice(context, isDrcVoiceEnabled)
                        val msg = if (isDrcVoiceEnabled) "Chế độ ban đêm DRC: BẬT" else "Chế độ ban đêm DRC: TẮT"
                        speakAndReport(msg, "Dạ, đã ${if (isDrcVoiceEnabled) "bật chế độ lọc thoại ban đêm" else "tắt lọc lời thoại"}")
                    }
                    VoiceCommand.ToggleSubtitle -> {
                        val currentDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !currentDisabled)
                            .build()
                        val msg = if (currentDisabled) "Bật phụ đề" else "Tắt phụ đề"
                        speakAndReport(msg, "Dạ, đã $msg")
                    }
                    VoiceCommand.SkipIntro -> {
                        if (!isLive) {
                            triggerSeek(85)
                            speakAndReport("Bỏ qua mở đầu (+85s)", "Dạ, đã bỏ qua phần mở đầu")
                        } else {
                            speakAndReport("Truyền hình không hỗ trợ tua", "Dạ, truyền hình trực tiếp không hỗ trợ tua")
                        }
                    }
                    VoiceCommand.SwitchAudioTrack -> {
                        if (!isLive && availableServerGroups.size > 1) {
                            val nextIdx = (selectedServerIndex + 1) % availableServerGroups.size
                            val srvName = availableServerGroups[nextIdx].serverName
                            speakAndReport("Đổi server: $srvName", "Dạ, đang chuyển sang $srvName")
                            switchVodServer(nextIdx)
                        } else {
                            cycleAudioBoost()
                            speakAndReport("Khuếch đại âm lượng: $audioBoostPercent%", "Dạ, đã đổi mức khuếch đại âm lượng $audioBoostPercent phần trăm")
                        }
                    }
                    is VoiceCommand.SwitchDubbingMode -> {
                        if (!isLive && availableServerGroups.isNotEmpty()) {
                            val wantDub = cmd.preferDub == true
                            val targetIdx = availableServerGroups.indexOfFirst { grp ->
                                val low = grp.serverName.lowercase()
                                if (wantDub) low.contains("thuyết minh") || low.contains("lồng tiếng")
                                else low.contains("vietsub") || low.contains("phụ đề")
                            }
                            if (targetIdx >= 0) {
                                val srvName = availableServerGroups[targetIdx].serverName
                                speakAndReport("Chuyển $srvName", "Dạ, đang chuyển sang $srvName")
                                switchVodServer(targetIdx)
                            } else {
                                speakAndReport("Phim chỉ có 1 bản", "Dạ, phim này hiện chưa có bản ${if (wantDub) "thuyết minh" else "vietsub"} riêng ạ")
                            }
                        } else {
                            speakAndReport("Chỉ dùng khi xem phim", "Dạ, lệnh này chỉ dùng khi xem phim ạ")
                        }
                    }
                    VoiceCommand.ContinueWatching -> {
                        speakAndReport("Đang phát phim", "Dạ, anh đang xem phim rồi ạ")
                    }
                    is VoiceCommand.SetSleepTimer -> {
                        sleepTimerMinutes = cmd.minutes
                        if (cmd.minutes > 0) {
                            isDrcVoiceEnabled = true
                            AppCacheManager.savePreferredDrcVoice(context, true)
                            isNightWarmMode = true
                            AppCacheManager.savePreferredNightMode(context, true)
                            try {
                                val window = (context as? Activity)?.window
                                if (window != null) {
                                    val lp = window.attributes
                                    lp.screenBrightness = 0.35f
                                    window.attributes = lp
                                }
                            } catch (_: Exception) {}
                        }
                        val sleepBadge = if (cmd.minutes > 0) "🌙 CHẾ ĐỘ ĐI NGỦ: ${cmd.label} (DRC BẬT)" else "⏲️ HẸN GIỜ TẮT: ĐÃ TẮT"
                        showTransientBadge(sleepBadge, 2500L)
                        speakAndReport(sleepBadge, if (cmd.minutes > 0) "Dạ, đã bật chế độ ngủ và hẹn giờ tắt sau ${cmd.label}" else "Dạ, đã tắt hẹn giờ")
                    }
                    VoiceCommand.ToggleNightMode -> {
                        val nextMode = !isNightWarmMode
                        isNightWarmMode = nextMode
                        AppCacheManager.savePreferredNightMode(context, nextMode)
                        val msg = if (nextMode) "Chế độ dịu mắt: BẬT" else "Chế độ dịu mắt: TẮT"
                        speakAndReport(msg, "Dạ, đã ${if (nextMode) "bật chế độ dịu mắt ban đêm" else "tắt chế độ dịu mắt"}")
                    }
                    VoiceCommand.ActivateScreenOffAudio -> {
                        isScreenOffAudioMode = true
                        showQuickActionSheet = false
                        showControls = false
                        speakAndReport("Tắt màn hình chỉ nghe tiếng", "Dạ, em tắt màn hình để anh nghe âm thanh")
                    }
                    VoiceCommand.ToggleTouchLock -> {
                        isTouchLocked = true
                        showQuickActionSheet = false
                        showControls = false
                        showUnlockPill = true
                        speakAndReport("Đã khóa cảm ứng", "Dạ, đã khóa cảm ứng màn hình")
                    }
                    VoiceCommand.EnterPip -> {
                        if (enterPictureInPictureSafe()) {
                            speakAndReport("Thu nhỏ PiP", "Dạ, đã thu nhỏ màn hình")
                        } else {
                            speakAndReport("Thiết bị không hỗ trợ PiP", "Dạ, thiết bị này không hỗ trợ thu nhỏ màn hình")
                        }
                    }
                    VoiceCommand.CycleCinematicFilter -> {
                        val filters = CinematicFilter.values()
                        val nextFilter = filters[(cinematicFilter.ordinal + 1) % filters.size]
                        cinematicFilter = nextFilter
                        AppCacheManager.savePreferredCinematicFilter(context, nextFilter.name)
                        speakAndReport("Bộ lọc: ${nextFilter.title}", "Dạ, đã chuyển bộ lọc ${nextFilter.title}")
                    }
                    VoiceCommand.ShowDiagnostics -> {
                        quickActionTab = 3
                        showQuickActionSheet = true
                        speakAndReport("Thông số luồng phát", "Dạ, đây là bảng thông số luồng phát")
                    }
                    is VoiceCommand.SwitchEpisode -> {
                        val eps = currentAvailableEpisodes
                        if (!isLive && eps.isNotEmpty()) {
                            val targetIdx = eps.indexOfFirst {
                                WatchHistoryManager.extractEpisodeOrdinal(it.name) == cmd.episodeNumber
                            }.takeIf { it >= 0 } ?: (cmd.episodeNumber - 1).takeIf { it in eps.indices } ?: -1

                            if (targetIdx in eps.indices) {
                                val ep = eps[targetIdx]
                                speakAndReport("Đang mở: ${ep.name}", "Dạ, đang mở ${ep.name}")
                                playVodEpisodeAt(targetIdx)
                            } else {
                                speakAndReport("Không có tập ${cmd.episodeNumber}", "Dạ, phim không có tập ${cmd.episodeNumber}")
                            }
                        } else {
                            speakAndReport("Chỉ dùng khi xem phim bộ", "Dạ, lệnh này chỉ dùng khi xem phim bộ")
                        }
                    }
                    VoiceCommand.NextEpisode -> {
                        if (!isLive && availableEpisodes.isNotEmpty() && currentEpisodeIndex + 1 < availableEpisodes.size) {
                            val nextIdx = currentEpisodeIndex + 1
                            val ep = availableEpisodes[nextIdx]
                            speakAndReport("Tập tiếp: ${ep.name}", "Dạ, đang mở tập tiếp theo")
                            playVodEpisodeAt(nextIdx)
                        } else {
                            speakAndReport("Đã ở tập cuối", "Dạ, đây là tập cuối cùng rồi ạ")
                        }
                    }
                    VoiceCommand.PreviousEpisode -> {
                        if (!isLive && availableEpisodes.isNotEmpty() && currentEpisodeIndex > 0) {
                            val prevIdx = currentEpisodeIndex - 1
                            val ep = availableEpisodes[prevIdx]
                            speakAndReport("Tập trước: ${ep.name}", "Dạ, đang mở tập trước")
                            playVodEpisodeAt(prevIdx)
                        } else {
                            speakAndReport("Đã ở tập đầu tiên", "Dạ, đây là tập đầu tiên rồi ạ")
                        }
                    }
                    is VoiceCommand.BrowseCategory -> {
                        speakAndReport("Đang mở: ${cmd.categoryName}", "Dạ, đang mở danh mục ${cmd.categoryName}")
                        onNavigate?.invoke(com.duytv.app.AppScreen.CategoryHome(cmd.categoryId))
                    }
                    VoiceCommand.AskFootballAdvisor -> {
                        speakAndReport("Đang kiểm tra lịch bóng đá...", "Dạ, để em kiểm tra lịch bóng đá hôm nay cho anh Duy")
                        scope.launch {
                            val sports = AppCacheManager.cachedTvSports?.takeIf { it.matches.isNotEmpty() || it.channels.isNotEmpty() }
                                ?: kotlinx.coroutines.withTimeoutOrNull(3500L) {
                                    try { repository?.getTvAndSportsData() } catch (_: Exception) { null }
                                } ?: com.duytv.app.data.TvSportsData()
                            val activeMatches = sports.matches.mapNotNull { m ->
                                val st = com.duytv.app.data.MatchStateHelper.calculateMatchState(m.kickoffTime)
                                if (st.status == com.duytv.app.data.MatchStatus.FINISHED) null else m to st
                            }
                            val liveCount = activeMatches.count { it.second.status == com.duytv.app.data.MatchStatus.LIVE }
                            val sportsChannels = (sports.channels + currentAvailableChannels).filter { ch ->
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

                            val aiReply = com.duytv.app.util.GeminiVoiceClient.query(
                                userInput = "$recognizedText. Hãy trả lời anh Duy ngắn gọn 2 câu: hôm nay có bóng đá không, trận nào hấp dẫn nhất và mời anh xem ngay trên mục Bóng đá & TV.",
                                voiceContext = com.duytv.app.util.VoiceContext(liveSportsSummary = summaryForAi)
                            )?.ttsReply

                            val finalTts = if (!aiReply.isNullOrBlank()) {
                                aiReply
                            } else if (activeMatches.isEmpty()) {
                                "Dạ anh Duy, hôm nay chưa có trận bóng đá trực tiếp nào, nhưng có các kênh thể thao như ${sportsChannels.ifBlank { "ON Sports, ON Football" }}. Em mở mục Bóng đá và TV cho anh xem nhé!"
                            } else {
                                val top = activeMatches.first().first
                                "Dạ anh Duy, hôm nay có ${activeMatches.size} trận bóng đá, có $liveCount trận đang trực tiếp. Nổi bật là ${top.homeTeam} gặp ${top.awayTeam} giải ${top.tournament} lúc ${top.kickoffTime}. Em mở ngay mục Bóng đá cho anh chọn nhé!"
                            }
                            com.duytv.app.util.GeminiVoiceClient.recordTurn(recognizedText, finalTts)
                            speakAndReport("Bóng đá hôm nay", finalTts) {
                                onNavigate?.invoke(com.duytv.app.AppScreen.CategoryHome("tv-live"))
                            }
                        }
                    }
                    is VoiceCommand.OpenMovie -> {
                        speakAndReport("Đang tìm: ${cmd.query}", "Dạ, em đang tìm ${cmd.query}")
                        scope.launch {
                            try {
                                val repo = repository ?: MovieRepository()
                                val resolved = com.duytv.app.util.VoiceIntentHelper.resolveOpenMovieScreen(repo, cmd.query)
                                if (resolved != null) {
                                    val (movieName, targetScreen) = resolved
                                    speakAndReport("Đang mở: $movieName", "Dạ, đang mở phim $movieName")
                                    onNavigate?.invoke(targetScreen)
                                } else {
                                    val safeChannels = if (currentAvailableChannels.isNotEmpty()) currentAvailableChannels else MovieRepository.getVerifiedOfficialChannels()
                                    val matchedCh = VoiceCommandParser.matchTvChannel(cmd.query, safeChannels)
                                    if (matchedCh != null) {
                                        speakAndReport("Đang mở: ${matchedCh.channel.name}", "Dạ, đang mở kênh ${matchedCh.channel.name}")
                                        switchToChannel(matchedCh.index)
                                    } else {
                                        com.duytv.app.util.VoiceIntentHelper.launchYouTubeSearch(context, cmd.query)
                                        speakAndReport("YouTube: ${cmd.query.uppercase()}", "Dạ, em mở ${cmd.query} trên YouTube cho anh")
                                    }
                                }
                            } catch (e: Exception) {
                                com.duytv.app.util.VoiceIntentHelper.launchYouTubeSearch(context, cmd.query)
                                speakAndReport("YouTube: ${cmd.query.uppercase()}", "Dạ, em mở ${cmd.query} trên YouTube cho anh")
                            }
                        }
                    }
                    is VoiceCommand.SearchMovie -> {
                        speakAndReport("Tìm kiếm: ${cmd.query}", "Dạ, đang tìm kiếm ${cmd.query}")
                        currentOnNavigate?.invoke(com.duytv.app.AppScreen.SearchQuery(cmd.query))
                    }
                    is VoiceCommand.OpenSetting -> {
                        speakAndReport("Đang mở cài đặt...", "Dạ, đang mở cài đặt")
                        com.duytv.app.util.VoiceIntentHelper.launchSettingIntent(context, cmd.settingType)
                    }
                    is VoiceCommand.Unknown -> {
                        val rawLower = cmd.rawText.lowercase().trim()
                        val isExplicitYt = rawLower.contains("youtube") || rawLower.contains("karaoke") ||
                            rawLower.contains("nhạc") || rawLower.contains("ca sĩ") || rawLower.contains("bài hát") ||
                            rawLower.contains("bolero") || rawLower.contains("remix") || rawLower.contains("cover") ||
                            rawLower.contains("mv ")
                        if (com.duytv.app.util.VoiceIntentHelper.isTvIntentQuery(rawLower)) {
                            val channels = if (currentAvailableChannels.isNotEmpty()) currentAvailableChannels else MovieRepository.getVerifiedOfficialChannels()
                            val matched = VoiceCommandParser.matchTvChannel(rawLower, channels)
                            if (matched != null) {
                                speakAndReport("Đang mở: ${matched.channel.name}", "Dạ, đang mở kênh ${matched.channel.name}")
                                switchToChannel(matched.index)
                            } else if (channels.isNotEmpty()) {
                                speakAndReport("Đang mở: ${channels[0].name}", "Dạ, đang mở truyền hình cho anh")
                                switchToChannel(0)
                            }
                        } else if (isExplicitYt) {
                            com.duytv.app.util.VoiceIntentHelper.launchYouTubeSearch(context, cmd.rawText)
                            speakAndReport("YouTube: ${cmd.rawText.uppercase()}", "Dạ, em mở nội dung này trên YouTube cho anh")
                        } else if (rawLower.length >= 2) {
                            val movieQuery = cmd.rawText.replace(
                                Regex("^(?:tìm phim|xem phim|mở phim|bật phim|coi phim|mở|xem|bật)\\s+", RegexOption.IGNORE_CASE),
                                ""
                            ).trim()
                            executeVoiceCommand(VoiceCommand.OpenMovie(movieQuery.ifBlank { cmd.rawText }))
                        } else {
                            speakAndReport("Chưa rõ lệnh", "Dạ, em chưa hiểu câu lệnh này")
                        }
                    }
                }
            }

            val channels = if (currentAvailableChannels.isNotEmpty()) currentAvailableChannels else MovieRepository.getVerifiedOfficialChannels()
            val (bestCandidate, parsedBest) = VoiceCommandParser.resolveBestCommand(candidates, channels)
            val rawQuery = (if (bestCandidate.isNotBlank()) bestCandidate else recognizedText).trim()
            android.util.Log.i("VoiceCommandParser", "🎤 [VOICE INPUT BEST]: '$rawQuery' (từ danh sách: $candidates)")

            // 1. Phân tích khẩu lệnh cục bộ tức thì 0ms (Zero-Latency Local Reflex — 1 lượt duy nhất!)
            val localCmd = if (bestCandidate.isNotBlank()) parsedBest else VoiceCommandParser.parse(rawQuery, channels)

            // 2. NẾU LÀ LỆNH ĐIỀU KHIỂN RÕ RÀNG (Kênh truyền hình, Nhà đài, Âm lượng, Playback, Cài đặt, YouTube, App, Phim rõ ràng):
            // THỰC THI NGAY LẬP TỨC 0ms - TUYỆT ĐỐI KHÔNG CHỜ MẠNG, KHÔNG QUA AI!
            if (localCmd !is VoiceCommand.Unknown) {
                executeVoiceCommand(localCmd)
            } else {
                // 2.5 Trả lời tức thì các câu hỏi nhanh offline (giờ, ngày...) thay vì đá sang YouTube
                val instantAnswer = com.duytv.app.util.QuickAiAnswerResolver.tryLocalAnswer(rawQuery)
                if (instantAnswer != null) {
                    speakAndReport(instantAnswer, instantAnswer)
                    return@VoiceAssistantManager
                }
                // 3. CHỈ KHI hoàn toàn không khớp bất kỳ lệnh nào (câu hỏi tự do, trò chuyện, tìm kiếm nâng cao...)
                // MỚI GỬI LÊN TRỢ LÝ GEMINI BRAIN (qua LAN hoặc Direct Gemini Cloud)
                reportProcessing("🤖 Đang hỏi Trợ lý AI DuyTV...")
                val currentMovie = movieTitle
                val currentEp = episodeName
                val currentSec = (currentExoPlayer?.currentPosition ?: 0L) / 1000L
                val currentCh = currentAvailableChannels.getOrNull(currentChannelIndex)?.name
                val voiceCtx = com.duytv.app.util.VoiceContext(currentMovie, currentEp, currentSec, currentCh)

                scope.launch {
                    val aiAction = GeminiVoiceClient.query(rawQuery, voiceCtx)
                    if (aiAction != null) {
                        when (aiAction.action) {
                            "search_youtube" -> {
                                val q = aiAction.query ?: rawQuery
                                val tts = aiAction.ttsReply ?: "Dạ, em mở ngay trên YouTube cho anh"
                                com.duytv.app.util.VoiceIntentHelper.launchYouTubeSearch(context, q)
                                speakAndReport("YouTube: ${q.uppercase()}", tts)
                            }
                            "play_tv" -> {
                                val q = aiAction.query ?: rawQuery
                                val safeChannels = if (currentAvailableChannels.isNotEmpty()) currentAvailableChannels else MovieRepository.getVerifiedOfficialChannels()
                                val matched = VoiceCommandParser.matchTvChannel(q, safeChannels)
                                if (matched != null) {
                                    val tts = aiAction.ttsReply ?: "Dạ, đang mở kênh ${matched.channel.name}"
                                    speakAndReport("Đang mở: ${matched.channel.name}", tts)
                                    switchToChannel(matched.index)
                                } else {
                                    executeVoiceCommand(localCmd)
                                }
                            }
                            "play_movie" -> {
                                val q = aiAction.query ?: rawQuery
                                val tts = aiAction.ttsReply ?: "Dạ, đang mở phim $q cho anh"
                                speakAndReport("Đang tìm: $q", tts)
                                executeVoiceCommand(VoiceCommand.OpenMovie(q))
                            }
                            "set_volume_percent" -> {
                                val pct = aiAction.target?.filter { it.isDigit() }?.toIntOrNull()?.coerceIn(0, 100)
                                if (pct != null) {
                                    executeVoiceCommand(VoiceCommand.SetVolumePercent(pct))
                                } else {
                                    executeVoiceCommand(localCmd)
                                }
                            }
                            "adjust_volume" -> {
                                val tgt = aiAction.target?.lowercase()?.trim().orEmpty()
                                val signedDelta = Regex("^([+-])(\\d{1,3})$").find(tgt)
                                val volCmd = when {
                                    tgt.contains("mute") -> VoiceCommand.ToggleMute
                                    tgt.contains("half") -> VoiceCommand.AdjustVolume(isIncrease = false, deltaPercent = 50, scaleFactor = 0.5f)
                                    tgt.contains("double") -> VoiceCommand.AdjustVolume(isIncrease = true, deltaPercent = 100, scaleFactor = 2.0f)
                                    signedDelta != null -> VoiceCommand.AdjustVolume(
                                        isIncrease = signedDelta.groupValues[1] == "+",
                                        deltaPercent = signedDelta.groupValues[2].toInt().coerceIn(1, 100)
                                    )
                                    tgt.contains("down") -> VoiceCommand.AdjustVolume(false)
                                    else -> VoiceCommand.AdjustVolume(true)
                                }
                                executeVoiceCommand(volCmd)
                            }
                            "open_app" -> {
                                val tgt = aiAction.target?.trim().orEmpty().ifBlank { aiAction.query?.trim().orEmpty() }
                                if (tgt.isNotBlank()) executeVoiceCommand(VoiceCommand.OpenApp(tgt)) else executeVoiceCommand(localCmd)
                            }
                            "open_setting" -> {
                                val tgt = aiAction.target?.lowercase()?.trim().orEmpty()
                                val st = when {
                                    tgt.contains("wifi") -> VoiceCommand.SettingType.WIFI
                                    tgt.contains("bluetooth") -> VoiceCommand.SettingType.BLUETOOTH
                                    tgt.contains("sound") || tgt.contains("âm") -> VoiceCommand.SettingType.SOUND
                                    tgt.contains("display") || tgt.contains("màn") -> VoiceCommand.SettingType.DISPLAY
                                    tgt.contains("app") || tgt.contains("ứng dụng") -> VoiceCommand.SettingType.APPS
                                    tgt.contains("date") || tgt.contains("giờ") -> VoiceCommand.SettingType.DATE
                                    tgt.contains("access") || tgt.contains("trợ năng") -> VoiceCommand.SettingType.ACCESSIBILITY
                                    else -> VoiceCommand.SettingType.SYSTEM
                                }
                                executeVoiceCommand(VoiceCommand.OpenSetting(st))
                            }
                            "switch_hdmi" -> {
                                val tgt = aiAction.target?.trim().orEmpty().ifBlank { aiAction.query?.trim().orEmpty() }.ifBlank { "hdmi" }
                                executeVoiceCommand(VoiceCommand.SwitchHdmiInput(tgt))
                            }
                            "sleep_timer" -> {
                                val mins = aiAction.target?.filter { it.isDigit() }?.toIntOrNull() ?: 30
                                executeVoiceCommand(VoiceCommand.SetSleepTimer(mins, "$mins phút"))
                            }
                            "night_mode" -> executeVoiceCommand(VoiceCommand.ToggleNightMode)
                            "chat" -> {
                                val reply = aiAction.ttsReply ?: "Dạ, em nghe đây anh Duy"
                                speakAndReport(reply, reply)
                            }
                            "playback_control", "system_action" -> {
                                val fallbackText = aiAction.query ?: rawQuery
                                val reParsedCmd = VoiceCommandParser.parse(fallbackText, currentAvailableChannels)
                                val tts = aiAction.ttsReply
                                if (!tts.isNullOrBlank()) {
                                    speakAndReport(tts, tts)
                                }
                                if (reParsedCmd !is VoiceCommand.Unknown) {
                                    executeVoiceCommand(reParsedCmd)
                                } else {
                                    executeVoiceCommand(localCmd)
                                }
                            }
                            else -> {
                                executeVoiceCommand(localCmd)
                            }
                        }
                    } else {
                        // Không kết nối được AI -> Thực thi lệnh mặc định
                        executeVoiceCommand(localCmd)
                    }
                }
            }
        }
    }
    DisposableEffect(Unit) {
        com.duytv.app.MainActivity.playerVoiceManagerRef = java.lang.ref.WeakReference(voiceManager)
        voiceManager.warmUp()
        val liveSwitchHandler: (com.duytv.app.AppScreen.Player) -> Boolean = handler@{ target ->
            if (!isLive) return@handler false
            val targetName = target.movieTitle.trim()
            val matchedIdx = availableChannels.indexOfFirst { ch ->
                ch.name.equals(targetName, ignoreCase = true) ||
                    ch.allStreamUrls().any { it.equals(target.streamUrl, ignoreCase = true) }
            }
            if (matchedIdx >= 0) {
                switchToChannel(matchedIdx)
                return@handler true
            }
            streamAttempts.reset()
            currentChannelIndex = -1
            currentBackupIndex = 0
            errorMessage = null
            liveOffsetMs = 0L
            currentTitle = targetName
            currentPosterUrl = target.posterUrl
            loadLiveStreamUrl(target.streamUrl)
            channelOsdName = targetName
            channelOsdSub = "TRỰC TIẾP HD"
            channelOsdLogo = target.posterUrl
            channelOsdVisible = true
            channelOsdJob?.cancel()
            channelOsdJob = scope.launch {
                delay(3000)
                channelOsdVisible = false
            }
            true
        }
        if (isLive) {
            com.duytv.app.MainActivity.inPlaceLiveSwitchHandler = liveSwitchHandler
        }
        onDispose {
            if (com.duytv.app.MainActivity.playerVoiceManagerRef?.get() === voiceManager) {
                com.duytv.app.MainActivity.playerVoiceManagerRef = null
            }
            if (com.duytv.app.MainActivity.inPlaceLiveSwitchHandler === liveSwitchHandler) {
                com.duytv.app.MainActivity.inPlaceLiveSwitchHandler = null
            }
            voiceManager.destroy()
            ttsAssistant.destroy()
        }
    }

    BackHandler {
        when {
            voiceManager.state.value !is VoiceState.Idle -> voiceManager.cancel()
            isScreenOffAudioMode -> {
                isScreenOffAudioMode = false
                showControls = true
            }
            showQuickActionSheet -> showQuickActionSheet = false
            showQualityMenu -> showQualityMenu = false
            showChannelRibbon -> showChannelRibbon = false
            showEpisodeRibbon -> showEpisodeRibbon = false
            pendingSeekPosMs != null -> {
                seekJob?.cancel()
                pendingSeekPosMs = null
                seekDeltaText = ""
            }
            isTouchLocked -> {
                isTouchLocked = false
                showUnlockPill = false
                showControls = true
            }
            showControls -> showControls = false
            else -> onClose()
        }
    }

    // Bắt toàn diện 100% phím bấm phần cứng từ Remote Sharp TV ở cấp độ Activity
    DisposableEffect(exoPlayer) {
        MainActivity.onKeyEventListener = listener@{ event ->
            val keyCode = event.keyCode
            val action = event.action

            // Đánh thức khỏi chế độ Tắt màn hình chỉ nghe tiếng bằng phím bất kỳ trên Remote TV (trừ phím âm lượng)
            if (currentIsScreenOffAudioMode) {
                if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                    keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                    keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
                ) {
                    return@listener false
                }
                if (action == KeyEvent.ACTION_DOWN) {
                    isScreenOffAudioMode = false
                    showControls = true
                }
                return@listener true
            }

            // Phím tắt Desktop / Samsung DeX / Chromebook (Space = Play/Pause, M = Mute, PageUp/PageDown = Đổi kênh)
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (keyCode) {
                    KeyEvent.KEYCODE_SPACE -> {
                        togglePlayPause()
                        return@listener true
                    }
                    KeyEvent.KEYCODE_M -> {
                        val nextVol = if (exoPlayer.volume > 0f) 0f else 1f
                        exoPlayer.volume = nextVol
                        showTransientBadge(if (nextVol == 0f) "🔇 ĐÃ TẮT TIẾNG" else "🔊 ĐÃ BẬT TIẾNG", 1800L)
                        return@listener true
                    }
                }
            }

            // 🎙️ Phím Micro trên Remote TV (KEYWORDS_VOICE_ASSIST, KEYCODE_ASSIST hoặc KEYCODE_SEARCH):
            val isVoiceKey = keyCode == KeyEvent.KEYCODE_VOICE_ASSIST ||
                             keyCode == KeyEvent.KEYCODE_ASSIST ||
                             keyCode == KeyEvent.KEYCODE_SEARCH

            if (isVoiceKey) {
                val now = System.currentTimeMillis()
                if (action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0) {
                        // Khử rung / chống dội phím (Debounce 450ms) giúp ra 2 lệnh liên tiếp cực mượt không bị khóa
                        if (now - lastVoiceTriggerTimestampMs < 450L) {
                            return@listener true
                        }
                        lastVoiceTriggerTimestampMs = now
                        voiceKeyDownTimeMs = now

                        // Ẩn tất cả nội dung / OSD để giao diện chuyên nghiệp, sạch sẽ
                        showControls = false
                        showChannelRibbon = false
                        showEpisodeRibbon = false
                        showQuickActionSheet = false
                        showQualityMenu = false

                        // Bắt đầu lắng nghe tức thì (cho phép kích hoạt lại ngay cả khi đang hiện toast Success/Error)
                        if (voiceManager.canAcceptNewTrigger()) {
                            voiceManager.startListening()
                        }
                    }
                } else if (action == KeyEvent.ACTION_UP) {
                    val downTs = voiceKeyDownTimeMs
                    voiceKeyDownTimeMs = 0L
                    // Chỉ chốt lệnh khi thực sự giữ nói Push-To-Talk (>= 1.6s và đã thu được tiếng nói)
                    if (voiceManager.shouldStopOnPushToTalkRelease(downTs, now)) {
                        voiceManager.stopListening()
                    }
                }
                return@listener true
            }

            // 🎙️ Nếu Voice Overlay đang hiển thị mà bấm BACK / ESCAPE: Hủy lắng nghe
            if (voiceManager.state.value !is VoiceState.Idle) {
                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    if (action == KeyEvent.ACTION_DOWN) {
                        voiceManager.cancel()
                    }
                    return@listener true
                }
            }

            if (currentIsTouchLocked) {
                // Giữ cho phím tăng/giảm âm lượng phần cứng hoạt động bình thường khi đang Khóa Trẻ Em
                if (keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                    keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
                    keyCode == KeyEvent.KEYCODE_VOLUME_MUTE
                ) {
                    return@listener false
                }
                if (action == KeyEvent.ACTION_DOWN && (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_BACK)) {
                    isTouchLocked = false
                    showUnlockPill = false
                    showControls = true
                }
                return@listener true
            }

            // Khi Bảng Tiện Ích, Menu Chất Lượng, Thanh Chọn Kênh hoặc Thanh Chọn Tập đang mở:
            // Nhường toàn quyền D-Pad (Lên/Xuống/Trái/Phải/OK) cho Compose Focus để điều khiển TV chọn nút mượt mà!
            val isModalOrRibbonOpen = currentShowQuickActionSheet || currentShowQualityMenu || currentShowChannelRibbon || currentShowEpisodeRibbon
            if (isModalOrRibbonOpen) {
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    if (action == KeyEvent.ACTION_DOWN) {
                        showQuickActionSheet = !showQuickActionSheet
                    }
                    return@listener true
                }
                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    if (action == KeyEvent.ACTION_DOWN) {
                        when {
                            currentShowQuickActionSheet -> showQuickActionSheet = false
                            currentShowQualityMenu -> showQualityMenu = false
                            currentShowChannelRibbon -> showChannelRibbon = false
                            currentShowEpisodeRibbon -> showEpisodeRibbon = false
                        }
                    }
                    return@listener true
                }
                return@listener false
            }

            // Khi thanh điều khiển OSD đang hiển thị (và người dùng không đang giữ tua nhanh):
            // Nhường D-Pad cho các nút bấm trên OSD (Tập tiếp, Tạm dừng, Tiện ích, Tràn màn hình, Đổi nguồn...)
            if (currentShowControls && currentPendingSeekPosMs == null) {
                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                    if (action == KeyEvent.ACTION_DOWN) {
                        showControls = false
                    }
                    return@listener true
                }
                if (keyCode == KeyEvent.KEYCODE_MENU) {
                    if (action == KeyEvent.ACTION_DOWN) {
                        showQuickActionSheet = true
                    }
                    return@listener true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                    keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                    keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                    keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                    keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    keyCode == KeyEvent.KEYCODE_ENTER ||
                    keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                ) {
                    return@listener false
                }
            }

            val digitPressed = when (keyCode) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
                else -> -1
            }

            if (isLive && digitPressed in 0..9) {
                if (action == KeyEvent.ACTION_DOWN) {
                    handleNumberKeyInput(digitPressed)
                }
                return@listener true
            }

            // Chuẩn Remote TV quốc tế: CH+ -> kênh tiếp (nextChannel), CH- -> kênh trước (previousChannel)
            val isChannelNextKey = when (keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP -> true
                KeyEvent.KEYCODE_PAGE_DOWN -> isLive
                KeyEvent.KEYCODE_DPAD_DOWN -> isLive && !currentShowQualityMenu && !currentShowChannelRibbon
                else -> false
            }

            val isChannelPrevKey = when (keyCode) {
                KeyEvent.KEYCODE_CHANNEL_DOWN -> true
                KeyEvent.KEYCODE_PAGE_UP -> isLive
                KeyEvent.KEYCODE_DPAD_UP -> isLive && !currentShowQualityMenu && !currentShowChannelRibbon
                else -> false
            }

            val isDedicatedFastForward = when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD,
                KeyEvent.KEYCODE_MEDIA_STEP_FORWARD,
                KeyEvent.KEYCODE_FORWARD,
                KeyEvent.KEYCODE_MEDIA_NEXT,
                KeyEvent.KEYCODE_BUTTON_R1 -> true
                KeyEvent.KEYCODE_PAGE_DOWN -> !isLive
                KeyEvent.KEYCODE_CHANNEL_UP -> !isLive
                else -> false
            }

            val isDedicatedRewind = when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD,
                KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD,
                KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                KeyEvent.KEYCODE_BUTTON_L1 -> true
                KeyEvent.KEYCODE_PAGE_UP -> !isLive
                KeyEvent.KEYCODE_CHANNEL_DOWN -> !isLive
                else -> false
            }

            val isPlayPause = when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY,
                KeyEvent.KEYCODE_MEDIA_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK,
                KeyEvent.KEYCODE_MEDIA_STOP -> true
                else -> false
            }

            when {
                isLive && isChannelNextKey -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        nextChannel()
                    }
                    true
                }
                isLive && isChannelPrevKey -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        previousChannel()
                    }
                    true
                }
                isDedicatedFastForward -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        handleSeek(forward = true, isDedicatedMediaKey = true, repeatCount = event.repeatCount)
                    }
                    true
                }
                isDedicatedRewind -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        handleSeek(forward = false, isDedicatedMediaKey = true, repeatCount = event.repeatCount)
                    }
                    true
                }
                isPlayPause -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        when (keyCode) {
                            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                                if (exoPlayer.playbackState == Player.STATE_IDLE) exoPlayer.prepare()
                                exoPlayer.playWhenReady = true
                                exoPlayer.play()
                                showControls = true
                            }
                            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> {
                                exoPlayer.pause()
                                showControls = true
                            }
                            else -> togglePlayPause()
                        }
                    }
                    true
                }
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && !currentShowQualityMenu -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        handleSeek(forward = true, isDedicatedMediaKey = false, repeatCount = event.repeatCount)
                    }
                    true
                }
                keyCode == KeyEvent.KEYCODE_DPAD_LEFT && !currentShowQualityMenu -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        handleSeek(forward = false, isDedicatedMediaKey = false, repeatCount = event.repeatCount)
                    }
                    true
                }
                (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) && !currentShowQualityMenu -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        val pendingPos = currentPendingSeekPosMs
                        val canSkipToNextEp = !isLive &&
                            !currentShowControls &&
                            currentAvailableEpisodes.size > 1 &&
                            currentEpisodeIdxState >= 0 &&
                            currentEpisodeIdxState + 1 < currentAvailableEpisodes.size &&
                            currentTotalDurationState > 120_000L &&
                            (currentTotalDurationState - currentPosState) in 1000L..20_000L
                        when {
                            pendingPos != null -> {
                                seekJob?.cancel()
                                exoPlayer.seekTo(pendingPos)
                                pendingSeekPosMs = null
                                seekDeltaText = ""
                                showControls = true
                            }
                            canSkipToNextEp -> {
                                playVodEpisodeAt(currentEpisodeIdxState + 1, isAutoAdvance = false)
                            }
                            else -> togglePlayPause()
                        }
                    }
                    true
                }
                (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN) && !currentShowQualityMenu -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        if (isLive) {
                            if (keyCode == KeyEvent.KEYCODE_DPAD_UP) previousChannel() else nextChannel()
                        } else {
                            showControls = !showControls
                        }
                    }
                    true
                }
                keyCode == KeyEvent.KEYCODE_MENU -> {
                    if (action == KeyEvent.ACTION_DOWN) {
                        showQuickActionSheet = !showQuickActionSheet
                        showControls = true
                    }
                    true
                }
                keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE -> {
                    if (currentShowQuickActionSheet) {
                        if (action == KeyEvent.ACTION_DOWN) {
                            showQuickActionSheet = false
                        }
                        true
                    } else if (currentShowQualityMenu) {
                        if (action == KeyEvent.ACTION_DOWN) {
                            showQualityMenu = false
                        }
                        true
                    } else if (currentPendingSeekPosMs != null) {
                        if (action == KeyEvent.ACTION_DOWN) {
                            seekJob?.cancel()
                            pendingSeekPosMs = null
                            seekDeltaText = ""
                        }
                        true
                    } else {
                        false
                    }
                }
                else -> false
            }
        }
        onDispose {
            MainActivity.onKeyEventListener = null
        }
    }

    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        delay(200)
        focusRequester.requestFocus()
        if (com.duytv.app.MainActivity.pendingVoiceTrigger) {
            com.duytv.app.MainActivity.pendingVoiceTrigger = false
            delay(150)
            showControls = false
            showChannelRibbon = false
            showQuickActionSheet = false
            showQualityMenu = false
            voiceManager.startListening()
        }
    }

    LaunchedEffect(showControls, showQuickActionSheet, showQualityMenu) {
        if (showQuickActionSheet) {
            delay(80)
            try { sheetCloseFocusRequester.requestFocus() } catch (_: Exception) {}
        } else if (showControls && !showQualityMenu && pendingSeekPosMs == null) {
            delay(80)
            try { osdPlayPauseFocusRequester.requestFocus() } catch (_: Exception) {}
        } else if (!showControls && !showQualityMenu) {
            delay(50)
            try { focusRequester.requestFocus() } catch (_: Exception) {}
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(focusRequester)
            .focusable()
            .pointerInput(isTouchLocked, isLive, capabilityProfile.allowPlayerTouchGestures) {
                detectTapGestures(
                    onDoubleTap = if (capabilityProfile.allowPlayerTouchGestures) { offset ->
                        if (isTouchLocked) {
                            showUnlockPill = true
                            return@detectTapGestures
                        }
                        val widthPx = size.width.toFloat().coerceAtLeast(1f)
                        val ratioX = offset.x / widthPx
                        if (isLive) {
                            if (ratioX < 0.32f) previousChannel()
                            else if (ratioX > 0.68f) nextChannel()
                            else cycleAspectMode()
                        } else {
                            if (ratioX < 0.32f) triggerSeek(-10)
                            else if (ratioX > 0.68f) triggerSeek(10)
                            else cycleAspectMode()
                        }
                    } else null,
                    onTap = {
                        if (isTouchLocked) {
                            showUnlockPill = !showUnlockPill
                        } else {
                            showControls = !showControls
                        }
                    }
                )
            }
            .pointerInput(isTouchLocked, capabilityProfile.allowPlayerTouchGestures) {
                // Chỉ bật cử chỉ vuốt sáng/âm lượng trên Điện thoại & Tablet; tắt trên TV/Box để chuột bay Air Mouse không vuốt nhầm!
                if (capabilityProfile.allowPlayerTouchGestures && !isTouchLocked) {
                    var dragStartX = 0f
                    detectVerticalDragGestures(
                        onDragStart = { startOffset -> dragStartX = startOffset.x },
                        onVerticalDrag = { change, dragAmount ->
                            if (kotlin.math.abs(dragAmount) > 4f) {
                                change.consume()
                                val isLeft = dragStartX < (size.width * 0.5f)
                                aspectBadgeText = adjustPlayerTouchBrightnessOrVolume(
                                    context = context,
                                    isLeftHalf = isLeft,
                                    dragDeltaY = dragAmount,
                                    screenHeightPx = size.height.toFloat().coerceAtLeast(400f)
                                )
                            }
                        },
                        onDragEnd = {
                            scope.launch {
                                delay(1200)
                                aspectBadgeText = null
                            }
                        }
                    )
                }
            }
            .pointerInput(isTouchLocked, isLive, capabilityProfile.allowPlayerTouchGestures) {
                // Vuốt ngang tua phim chính xác trên Điện thoại / Máy tính bảng / Fold
                if (capabilityProfile.allowPlayerTouchGestures && !isTouchLocked && !isLive) {
                    var scrubBaseMs = 0L
                    var accumulatedDx = 0f
                    detectHorizontalDragGestures(
                        onDragStart = {
                            scrubBaseMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                            accumulatedDx = 0f
                        },
                        onHorizontalDrag = { change, dragAmount ->
                            if (kotlin.math.abs(dragAmount) > 2f) {
                                change.consume()
                                accumulatedDx += dragAmount
                                val widthPx = size.width.toFloat().coerceAtLeast(360f)
                                val deltaMs = ((accumulatedDx / widthPx) * 90_000L).toLong()
                                val dur = exoPlayer.duration.coerceAtLeast(0L)
                                val target = (scrubBaseMs + deltaMs).coerceIn(0L, if (dur > 0L) dur else Long.MAX_VALUE)
                                pendingSeekPosMs = target
                                val deltaSec = (deltaMs / 1000L).toInt()
                                seekDeltaText = if (deltaSec >= 0) "+${deltaSec}s (${formatTime(target)})" else "${deltaSec}s (${formatTime(target)})"
                            }
                        },
                        onDragEnd = {
                            pendingSeekPosMs?.let { exoPlayer.seekTo(it) }
                            pendingSeekPosMs = null
                            scope.launch {
                                delay(800)
                                seekDeltaText = ""
                            }
                        },
                        onDragCancel = {
                            pendingSeekPosMs = null
                            seekDeltaText = ""
                        }
                    )
                }
            }
            .onKeyEvent { event ->
                if (showQuickActionSheet || showQualityMenu || showChannelRibbon || showEpisodeRibbon) {
                    return@onKeyEvent false
                }
                if (showControls && pendingSeekPosMs == null) {
                    val kc = event.nativeKeyEvent.keyCode
                    if (kc == KeyEvent.KEYCODE_DPAD_LEFT ||
                        kc == KeyEvent.KEYCODE_DPAD_RIGHT ||
                        kc == KeyEvent.KEYCODE_DPAD_UP ||
                        kc == KeyEvent.KEYCODE_DPAD_DOWN ||
                        kc == KeyEvent.KEYCODE_DPAD_CENTER ||
                        kc == KeyEvent.KEYCODE_ENTER ||
                        kc == KeyEvent.KEYCODE_NUMPAD_ENTER
                    ) {
                        return@onKeyEvent false
                    }
                }
                if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) {
                    when (event.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_DPAD_CENTER,
                        KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER,
                        KeyEvent.KEYCODE_MEDIA_PLAY,
                        KeyEvent.KEYCODE_MEDIA_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                            if (showQualityMenu) {
                                return@onKeyEvent false
                            }
                            if (pendingSeekPosMs != null) {
                                seekJob?.cancel()
                                pendingSeekPosMs?.let { exoPlayer.seekTo(it) }
                                pendingSeekPosMs = null
                                seekDeltaText = ""
                                showControls = true
                                return@onKeyEvent true
                            }
                            togglePlayPause()
                            return@onKeyEvent true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                            if (!showQualityMenu) {
                                val isDedicated = event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND
                                handleSeek(forward = false, isDedicatedMediaKey = isDedicated, repeatCount = event.nativeKeyEvent.repeatCount)
                                return@onKeyEvent true
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                            if (!showQualityMenu) {
                                val isDedicated = event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                                handleSeek(forward = true, isDedicatedMediaKey = isDedicated, repeatCount = event.nativeKeyEvent.repeatCount)
                                return@onKeyEvent true
                            }
                        }
                        KeyEvent.KEYCODE_DPAD_UP -> {
                            if (isLive && !showQualityMenu) {
                                previousChannel()
                                return@onKeyEvent true
                            }
                            showControls = !showControls
                            return@onKeyEvent true
                        }
                        KeyEvent.KEYCODE_DPAD_DOWN -> {
                            if (isLive && !showQualityMenu) {
                                nextChannel()
                                return@onKeyEvent true
                            }
                            showControls = !showControls
                            return@onKeyEvent true
                        }
                        KeyEvent.KEYCODE_CHANNEL_UP -> {
                            if (isLive) {
                                nextChannel()
                                return@onKeyEvent true
                            }
                        }
                        KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                            if (isLive) {
                                previousChannel()
                                return@onKeyEvent true
                            }
                        }
                        KeyEvent.KEYCODE_VOICE_ASSIST, KeyEvent.KEYCODE_ASSIST, KeyEvent.KEYCODE_SEARCH -> {
                            if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN && event.nativeKeyEvent.repeatCount == 0) {
                                showControls = false
                                showChannelRibbon = false
                                showEpisodeRibbon = false
                                showQuickActionSheet = false
                                showQualityMenu = false
                                val vs = voiceManager.state.value
                                if (voiceManager.canAcceptNewTrigger()) {
                                    voiceManager.startListening()
                                } else if (vs is VoiceState.Listening) {
                                    voiceManager.stopListening()
                                }
                            }
                            return@onKeyEvent true
                        }
                        KeyEvent.KEYCODE_WINDOW,
                        KeyEvent.KEYCODE_PROG_GREEN,
                        KeyEvent.KEYCODE_CAPTIONS,
                        KeyEvent.KEYCODE_INFO -> {
                            cycleAspectMode()
                            showControls = true
                            return@onKeyEvent true
                        }
                        KeyEvent.KEYCODE_MENU -> {
                            showQuickActionSheet = !showQuickActionSheet
                            showControls = true
                            return@onKeyEvent true
                        }
                        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                            // Nhường BackHandler xử lý thoát sạch ở ACTION_UP tránh gửi trùng phím về HomeScreen
                            return@onKeyEvent false
                        }
                    }
                }
                false
            }
    ) {
        key(capabilityProfile.surfaceMode) {
            AndroidView(
                factory = { ctx ->
                    val pv = if (capabilityProfile.surfaceMode == com.duytv.app.util.HardwareOptimizer.SurfaceMode.TEXTURE_VIEW) {
                        android.view.LayoutInflater.from(ctx)
                            .inflate(com.duytv.app.R.layout.player_view_texture, FrameLayout(ctx), false) as PlayerView
                    } else {
                        PlayerView(ctx)
                    }
                    pv.apply {
                        player = exoPlayer
                        useController = false
                        resizeMode = currentAspectMode.mode
                        isFocusable = false
                        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        playerViewRef = this
                    }
                },
                update = { pv ->
                    pv.player = exoPlayer
                    pv.resizeMode = currentAspectMode.mode
                    pv.subtitleView?.let { subView ->
                        subView.setFixedTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, subtitleSizeSp)
                        if (currentAspectMode == VideoAspectMode.ZOOM) {
                            subView.setBottomPaddingFraction(0.12f)
                        } else {
                            subView.setBottomPaddingFraction(0.04f)
                        }
                    }
                },
                onRelease = { pv ->
                    pv.player = null
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // 🌌 Ánh Sáng Viền Vô Cực (Virtual Ambilight Glow)
        if (isAmbilightEnabled && !isScreenOffAudioMode) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                colors = listOf(Color(0x44FFD54F), Color.Transparent)
                            )
                        )
                )
                Spacer(modifier = Modifier.weight(1f))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .background(
                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color(0x44FFD54F))
                            )
                        )
                )
            }
        }

        // 🎬 Bộ Lọc Màu & Độ Nét Điện Ảnh (Cinematic Filter)
        if (cinematicFilter == CinematicFilter.VINTAGE_MARTIAL_ARTS && !isScreenOffAudioMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x15FFA000))
            )
        } else if (cinematicFilter == CinematicFilter.VIBRANT_CINEMA && !isScreenOffAudioMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x1000E5FF))
            )
        }

        // 📺 OSD BANNER KHI BẤM PHÍM LÊN / XUỐNG ĐỂ CHUYỂN KÊNH TRUYỀN HÌNH
        AnimatedVisibility(
            visible = channelOsdVisible && !showControls,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 40.dp, start = 48.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xF00A0E17))
                    .border(2.dp, AccentRed, RoundedCornerShape(16.dp))
                    .padding(horizontal = 24.dp, vertical = 14.dp)
            ) {
                if (!channelOsdLogo.isNullOrBlank()) {
                    AsyncImage(
                        model = channelOsdLogo,
                        contentDescription = null,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        contentScale = ContentScale.Fit
                    )
                    Spacer(modifier = Modifier.width(16.dp))
                } else {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .background(CardBg, RoundedCornerShape(8.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("📺", fontSize = 24.sp)
                    }
                    Spacer(modifier = Modifier.width(16.dp))
                }

                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = channelOsdName,
                            color = Color.White,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Black
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .background(AccentRed, RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(if (isLive) "LIVE" else "TẬP MỚI", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = channelOsdSub,
                        color = Color(0xFF00E676),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // HUD Pill Badge hiển thị khi đổi tỷ lệ màn hình (Double-Tap hoặc bấm nút)
        AnimatedVisibility(
            visible = aspectBadgeText != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 80.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xEE111827))
                    .border(1.5.dp, Color(0xFF00E676), RoundedCornerShape(24.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = aspectBadgeText ?: "",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (aspectBadgeText == currentAspectMode.label) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = currentAspectMode.desc,
                            color = Color(0xFFA0AAB8),
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        if (isBuffering && errorMessage == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AccentRed, modifier = Modifier.size(54.dp))
            }
        }

        if (errorMessage != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .background(Color(0xE60A0E17), RoundedCornerShape(8.dp))
                    .padding(20.dp)
            ) {
                Text(
                    text = errorMessage ?: "",
                    color = AccentRed,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        val activeChannelTotalSources = remember(currentChannelIndex, currentStreamUrl, activeVodBackupUrls, availableEpisodes, isLive) {
            getActiveLiveUrls().size.coerceAtLeast(1)
        }
        val audioTrackOptions = remember(currentTracks) {
            buildList {
                currentTracks.groups.forEach { grp ->
                    if (grp.type == C.TRACK_TYPE_AUDIO) {
                        for (i in 0 until grp.length) {
                            if (grp.isTrackSupported(i)) {
                                val fmt = grp.getTrackFormat(i)
                                val lang = fmt.language?.takeIf { it.isNotBlank() && it != "und" }?.uppercase()
                                val chStr = if (fmt.channelCount >= 6) "5.1" else if (fmt.channelCount == 2) "2.0" else ""
                                val lbl = fmt.label?.takeIf { it.isNotBlank() }
                                    ?: listOfNotNull(lang ?: "Âm thanh ${size + 1}", chStr.takeIf { it.isNotBlank() }).joinToString(" • ")
                                add(Triple(lbl, grp.isTrackSelected(i), TrackSelectionOverride(grp.mediaTrackGroup, i)))
                            }
                        }
                    }
                }
            }
        }
        val subtitleTrackOptions = remember(currentTracks) {
            buildList {
                currentTracks.groups.forEach { grp ->
                    if (grp.type == C.TRACK_TYPE_TEXT) {
                        for (i in 0 until grp.length) {
                            if (grp.isTrackSupported(i)) {
                                val fmt = grp.getTrackFormat(i)
                                val lang = fmt.language?.takeIf { it.isNotBlank() && it != "und" }?.uppercase()
                                val lbl = fmt.label?.takeIf { it.isNotBlank() }
                                    ?: when (lang) {
                                        "VI", "VIE" -> "Tiếng Việt"
                                        "EN", "ENG" -> "English"
                                        else -> lang ?: "Phụ đề ${size + 1}"
                                    }
                                add(Triple(lbl, grp.isTrackSelected(i), TrackSelectionOverride(grp.mediaTrackGroup, i)))
                            }
                        }
                    }
                }
            }
        }
        val isSubtitleDisabled = exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        val diagVideoCodec = remember(videoResolution, currentTracks) {
            val vFmt = exoPlayer.videoFormat
            val vCodec = vFmt?.sampleMimeType?.substringAfter("/")?.uppercase() ?: "AUTO"
            val fpsVal = vFmt?.frameRate?.takeIf { it > 1f }?.let { String.format(Locale.US, "%.0ffps", it) } ?: ""
            val vBitrate = vFmt?.bitrate?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.1f Mbps", it / 1_000_000f) } ?: ""
            val aFmt = exoPlayer.audioFormat
            val aCodec = aFmt?.sampleMimeType?.substringAfter("/")?.uppercase() ?: "AAC"
            val aCh = aFmt?.channelCount?.takeIf { it > 0 }?.let { if (it >= 6) "5.1" else "${it}ch" } ?: ""
            listOfNotNull(
                listOf(vCodec, fpsVal, vBitrate).filter { it.isNotBlank() }.joinToString(" "),
                "Audio: " + listOf(aCodec, aCh).filter { it.isNotBlank() }.joinToString(" ")
            ).joinToString(" • ")
        }

        // ⚙️ BẢNG ĐIỀU KHIỂN TIỆN ÍCH HỢP NHẤT (UNIFIED QUICK-ACTION SHEET)
        if (showQuickActionSheet) {
            PlayerQuickActionSheet(
                quickActionTab = quickActionTab,
                onSelectTab = { quickActionTab = it },
                cinematicFilter = cinematicFilter,
                onSelectCinematicFilter = { filter ->
                    cinematicFilter = filter
                    AppCacheManager.savePreferredCinematicFilter(context, filter.name)
                },
                isAmbilightEnabled = isAmbilightEnabled,
                onSetAmbilight = { enabled ->
                    isAmbilightEnabled = enabled
                    AppCacheManager.savePreferredAmbilight(context, enabled)
                },
                currentAspectMode = currentAspectMode,
                onSelectAspectMode = { mode ->
                    currentAspectMode = mode
                    AppCacheManager.savePreferredAspectModeName(context, mode.name)
                },
                isNightWarmMode = isNightWarmMode,
                onSetNightWarmMode = { enabled ->
                    isNightWarmMode = enabled
                    AppCacheManager.savePreferredNightMode(context, enabled)
                },
                isAfrSeamlessEnabled = isAfrSeamlessEnabled,
                onSetAfrSeamless = { enabled ->
                    isAfrSeamlessEnabled = enabled
                    AppCacheManager.savePreferredAfrSeamless(context, enabled)
                    try {
                        exoPlayer.setVideoChangeFrameRateStrategy(
                            if (enabled) C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
                            else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
                        )
                    } catch (_: Exception) {}
                },
                selectedQualityMode = selectedQualityMode,
                onSelectQuality = { applyQualitySetting(it) },
                audioBoostPercent = audioBoostPercent,
                isDrcVoiceEnabled = isDrcVoiceEnabled,
                onSelectAudioBoost = { boost ->
                    isDrcVoiceEnabled = false
                    audioBoostPercent = boost
                    AppCacheManager.savePreferredAudioBoost(context, boost)
                    AppCacheManager.savePreferredDrcVoice(context, false)
                },
                onSetDrcVoice = { enabled ->
                    isDrcVoiceEnabled = enabled
                    AppCacheManager.savePreferredDrcVoice(context, enabled)
                },
                sleepTimerMinutes = sleepTimerMinutes,
                onSelectSleepTimer = { sleepTimerMinutes = it },
                onActivateScreenOffAudio = {
                    isScreenOffAudioMode = true
                    showQuickActionSheet = false
                    showControls = false
                },
                isHlsAdBlockEnabled = isHlsAdBlockEnabled,
                adsBlockedSessionCount = adsBlockedSessionCount,
                onSetHlsAdBlock = { enabled ->
                    isHlsAdBlockEnabled = enabled
                    com.duytv.app.util.HlsAdBlockEngine.isEnabled = enabled
                },
                playbackSpeed = playbackSpeed,
                onSelectPlaybackSpeed = { spd ->
                    playbackSpeed = spd
                    AppCacheManager.savePreferredPlaybackSpeed(context, spd)
                    exoPlayer.playbackParameters = PlaybackParameters(spd)
                },
                zeroStallFailoverEnabled = zeroStallFailoverEnabled,
                onSetZeroStallFailover = { zeroStallFailoverEnabled = it },
                autoSkipIntroEnabled = autoSkipIntroEnabled,
                onSetAutoSkipIntro = { enabled ->
                    autoSkipIntroEnabled = enabled
                    AppCacheManager.savePreferredAutoSkipIntro(context, enabled)
                },
                isLive = isLive,
                activeChannelTotalSources = activeChannelTotalSources,
                currentBackupIndex = currentBackupIndex,
                onSwitchBackupSource = { switchBackupSource() },
                videoResolution = videoResolution,
                streamCodecTelemetry = diagVideoCodec,
                liveOffsetSec = (liveOffsetMs / 1000L).toInt(),
                audioTrackLabels = audioTrackOptions.map { it.first to it.second },
                onSelectAudioTrack = { idx ->
                    audioTrackOptions.getOrNull(idx)?.third?.let { ov ->
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                            .setOverrideForType(ov)
                            .build()
                        showTransientBadge("🎧 Đã chọn âm thanh: ${audioTrackOptions[idx].first}")
                    }
                },
                subtitleTrackLabels = subtitleTrackOptions.map { it.first to it.second },
                isSubtitleDisabled = isSubtitleDisabled,
                onSelectSubtitleTrack = { idx ->
                    if (idx < 0) {
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                            .build()
                        showTransientBadge("💬 Đã tắt phụ đề")
                    } else {
                        subtitleTrackOptions.getOrNull(idx)?.third?.let { ov ->
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(ov)
                                .build()
                            showTransientBadge("💬 Phụ đề: ${subtitleTrackOptions[idx].first}")
                        }
                    }
                },
                bufferAheadSec = ((exoPlayer.bufferedPosition - exoPlayer.currentPosition).coerceAtLeast(0L) / 1000L).toInt(),
                droppedFrames = exoPlayer.videoDecoderCounters?.droppedBufferCount ?: 0,
                canEnterPip = !com.duytv.app.util.HardwareOptimizer.isTvDevice(context) && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O,
                subtitleSizeSp = subtitleSizeSp,
                onSelectSubtitleSize = { sz ->
                    subtitleSizeSp = sz
                    AppCacheManager.savePreferredSubtitleSizeSp(context, sz)
                },
                availableServerGroups = availableServerGroups,
                selectedServerIndex = selectedServerIndex,
                onSelectServerGroup = { idx -> switchVodServer(idx) },
                onEnterPip = { enterPictureInPictureSafe() },
                onActivateTouchLock = {
                    isTouchLocked = true
                    showQuickActionSheet = false
                    showControls = false
                    showUnlockPill = true
                },
                closeFocusRequester = sheetCloseFocusRequester,
                onCloseSheet = { showQuickActionSheet = false }
            )
        }

        // HUD Overlay Controls
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val hudHorizontalPad = if (screenWidthDp < 600) 16.dp else if (screenWidthDp < 900) 24.dp else 48.dp
        val hudVerticalPad = if (screenWidthDp < 600) 14.dp else 28.dp

        // ⏲️ Nhãn đếm ngược Hẹn giờ tắt gọn nhẹ ở góc trên phải khi đang kích hoạt
        if (sleepTimerMinutes > 0 && !isScreenOffAudioMode && !showControls && !showQuickActionSheet) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 18.dp, end = 22.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0x99101622))
                    .border(1.dp, Color(0x55FFD600), RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "⏲️ ${sleepTimerMinutes}p",
                    color = Color(0xFFFFD600),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // 🌆 Lớp Lọc Ánh Sáng Xanh Ban Đêm (Night Warm Eye-Care Filter)
        if (isNightWarmMode && !isScreenOffAudioMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x28FF8F00))
            )
        }

        // ⏭️ Thẻ nổi "Sắp Qua Tập Tiếp Theo" ở 20 giây cuối của tập phim
        val hasNextEpisode = !isLive && availableEpisodes.size > 1 && currentEpisodeIndex >= 0 && currentEpisodeIndex + 1 < availableEpisodes.size
        val isFinal20Seconds = hasNextEpisode && totalDurationMs > 120_000L && (totalDurationMs - currentPosMs) in 1000L..20_000L
        AnimatedVisibility(
            visible = isFinal20Seconds && !showControls && !isScreenOffAudioMode,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(bottom = 44.dp, end = 48.dp)
        ) {
            val nextEpTitle = availableEpisodes.getOrNull(currentEpisodeIndex + 1)?.name ?: ""
            val remainSec = ((totalDurationMs - currentPosMs) / 1000L).coerceAtLeast(1L)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xF00A0E17))
                    .border(2.dp, Color(0xFF00E676), RoundedCornerShape(12.dp))
                    .clickable {
                        playVodEpisodeAt(currentEpisodeIndex + 1, isAutoAdvance = false)
                    }
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                Text(
                    text = "⏭ QUA TẬP TIẾP ($nextEpTitle) SAU ${remainSec}S — BẤM ĐỂ PHÁT NGAY",
                    color = Color(0xFF00E676),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }

        // 🌙 Chế độ Tắt Màn Hình Chỉ Nghe Tiếng (Tiết kiệm điện TV & chống chói mắt cho bé An)
        if (isScreenOffAudioMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable {
                        isScreenOffAudioMode = false
                        showControls = true
                    },
                contentAlignment = Alignment.BottomCenter
            ) {
                Text(
                    text = "🌙 ĐANG TẮT MÀN HÌNH (CHỈ NGHE ÂM THANH) • Chạm hoặc bấm phím bất kỳ để bật lại",
                    color = Color(0x55FFFFFF),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(bottom = 24.dp)
                )
            }
        }

        // 🔓 Nút Mở Khóa Màn Hình Cảm Ứng (Chế độ Khóa Trẻ Em trên Tablet / Điện thoại)
        AnimatedVisibility(
            visible = isTouchLocked && showUnlockPill,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = 36.dp, start = 36.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xE6101622))
                    .border(2.dp, Color(0xFFFFD600), RoundedCornerShape(24.dp))
                    .clickable {
                        isTouchLocked = false
                        showUnlockPill = false
                        showControls = true
                    }
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "🔓 BẤM VÀO ĐÂY ĐỂ MỞ KHÓA MÀN HÌNH",
                    color = Color(0xFFFFD600),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }

        AnimatedVisibility(
            visible = showControls && !showQualityMenu && !showQuickActionSheet && !isTouchLocked,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xCC000000), Color.Transparent, Color(0xCC000000))
                        )
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        showControls = false
                    }
            ) {
                // Top Header info
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = hudHorizontalPad, vertical = hudVerticalPad),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f, fill = false)
                    ) {
                        val exitInter = remember { MutableInteractionSource() }
                        val isExitFoc by exitInter.collectIsFocusedAsState()
                        val isExitPress by exitInter.collectIsPressedAsState()
                        val isExitActive = isExitFoc || isExitPress
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (isExitActive) AccentRed else Color(0xFF222938))
                                .border(
                                    width = if (isExitActive) 1.5.dp else 1.dp,
                                    color = if (isExitActive) Color.White else Color(0x44FFFFFF),
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable(interactionSource = exitInter, indication = null, onClick = onClose)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Thoát",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = "THOÁT",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        Spacer(modifier = Modifier.width(12.dp))

                        Column {
                            Text(
                                text = currentTitle,
                                color = Color.White,
                                fontSize = if (screenWidthDp < 600) 16.sp else 22.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = if (isLive) "🔴 TRUYỀN HÌNH TRỰC TIẾP ${if (currentGroupName.isNotBlank()) "• $currentGroupName" else ""} • $videoResolution • ${screenConfig.screenSummaryBadge}" else "Đang phát: $currentEpisodeName ${if (availableEpisodes.size > 1 && currentEpisodeIndex >= 0) "(${currentEpisodeIndex + 1}/${availableEpisodes.size})" else ""} • $videoResolution • ${screenConfig.screenSummaryBadge}",
                                color = Color(0xFFA0AAB8),
                                fontSize = if (screenWidthDp < 600) 11.sp else 14.sp,
                                maxLines = 1
                            )
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        if (!isLive) {
                            val adInter = remember { MutableInteractionSource() }
                            val isAdFoc by adInter.collectIsFocusedAsState()
                            val isAdPress by adInter.collectIsPressedAsState()
                            val isAdActive = isAdFoc || isAdPress
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isAdActive) AccentRed else if (isHlsAdBlockEnabled) Color(0xFF0D3B2E) else Color(0xFF222938))
                                    .border(1.5.dp, if (isAdActive) Color.White else if (isHlsAdBlockEnabled) Color(0xFF00E676) else Color(0x44FFFFFF), RoundedCornerShape(6.dp))
                                    .clickable(interactionSource = adInter, indication = null) {
                                        val nextAdState = !isHlsAdBlockEnabled
                                        isHlsAdBlockEnabled = nextAdState
                                        com.duytv.app.util.HlsAdBlockEngine.isEnabled = nextAdState
                                        aspectBadgeText = if (nextAdState) "🛡️ ĐÃ BẬT LÁ CHẮN CHẶN 100% QUẢNG CÁO GIỮA PHIM" else "Đã tắt chặn quảng cáo"
                                        scope.launch {
                                            delay(2200)
                                            aspectBadgeText = null
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (isHlsAdBlockEnabled) "🛡️ DIỆT QC${if (adsBlockedSessionCount > 0) " ($adsBlockedSessionCount)" else ": BẬT"}" else "🛡️ DIỆT QC: TẮT",
                                    color = if (isHlsAdBlockEnabled) Color(0xFF00E676) else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Black
                                )
                            }
                        }

                        if (!activeSubtitleData.isNullOrBlank() || subtitleTrackOptions.isNotEmpty()) {
                            val subInter = remember { MutableInteractionSource() }
                            val isSubFoc by subInter.collectIsFocusedAsState()
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (isSubFoc) AccentRed else if (!isSubtitleDisabled) Color(0xFF00E676) else Color(0xFF222938))
                                    .border(1.5.dp, if (isSubFoc) Color.White else if (!isSubtitleDisabled) Color(0xFF00E676) else Color(0x44FFFFFF), RoundedCornerShape(6.dp))
                                    .clickable(interactionSource = subInter, indication = null) {
                                        val nextDisabled = !isSubtitleDisabled
                                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                                            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, nextDisabled)
                                            .build()
                                        showTransientBadge(if (nextDisabled) "💬 Đã tắt phụ đề" else "💬 Đã bật phụ đề")
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (!isSubtitleDisabled) "💬 PHỤ ĐỀ: BẬT" else "💬 PHỤ ĐỀ: TẮT",
                                    color = if (!isSubtitleDisabled && !isSubFoc) Color.Black else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Black
                                )
                            }
                        }

                        if (isLive) {
                            val favInter = remember { MutableInteractionSource() }
                            val isFavFoc by favInter.collectIsFocusedAsState()
                            val isFavPress by favInter.collectIsPressedAsState()
                            val isFavActive = isFavFoc || isFavPress
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(if (isFavActive) AccentRed else if (isCurrentChannelFav) Color(0xFF3E2723) else Color(0xFF222938))
                                    .border(
                                        width = if (isFavActive || isCurrentChannelFav) 1.5.dp else 0.dp,
                                        color = if (isFavActive) Color.White else if (isCurrentChannelFav) Color(0xFFFFD600) else Color.Transparent,
                                        shape = RoundedCornerShape(4.dp)
                                    )
                                    .clickable(interactionSource = favInter, indication = null) {
                                        toggleCurrentChannelFavorite()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = if (isCurrentChannelFav) "★ ĐÃ GHIM YÊU THÍCH" else "☆ GHIM KÊNH",
                                    color = if (isCurrentChannelFav) Color(0xFFFFD600) else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }

                        val utilInter = remember { MutableInteractionSource() }
                        val isUtilFoc by utilInter.collectIsFocusedAsState()
                        val isUtilPress by utilInter.collectIsPressedAsState()
                        val isUtilActive = isUtilFoc || isUtilPress
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (isUtilActive) AccentRed else Color(0xFF6200EA))
                                .border(1.5.dp, if (isUtilActive) Color.White else Color(0xFFBB86FC), RoundedCornerShape(6.dp))
                                .clickable(interactionSource = utilInter, indication = null) {
                                    showQuickActionSheet = true
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "⚙️ TIỆN ÍCH",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Black
                            )
                        }
                    }
                }

                // Center Play/Pause indicator (Seek preview bubble được hiển thị độc lập ngoài showControls để vuốt ngang luôn thấy)
                if (pendingSeekPosMs == null || seekDeltaText.isEmpty()) {
                    Box(
                        modifier = Modifier.align(Alignment.Center),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier
                                .size(72.dp)
                                .background(Color(0x66000000), RoundedCornerShape(36.dp))
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) {
                                    togglePlayPause()
                                }
                                .padding(16.dp)
                        )
                    }
                }

                // Bottom Timeline and D-pad remote guide
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = hudHorizontalPad, vertical = hudVerticalPad)
                ) {
                    if (isLive && showChannelRibbon && availableChannels.isNotEmpty()) {
                        val ribbonState = rememberLazyListState(
                            initialFirstVisibleItemIndex = currentChannelIndex.coerceAtLeast(0)
                        )
                        LazyRow(
                            state = ribbonState,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            itemsIndexed(availableChannels) { idx, ch ->
                                val isCurrentCh = idx == currentChannelIndex
                                val chInter = remember { MutableInteractionSource() }
                                val isChFoc by chInter.collectIsFocusedAsState()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            when {
                                                isChFoc -> AccentRed
                                                isCurrentCh -> Color(0xFF00C853)
                                                else -> Color(0xE6161C28)
                                            }
                                        )
                                        .border(
                                            width = if (isChFoc || isCurrentCh) 2.dp else 1.dp,
                                            color = if (isChFoc || isCurrentCh) Color.White else Color(0x33FFFFFF),
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .clickable(interactionSource = chInter, indication = null) {
                                            switchToChannel(idx)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = "${idx + 1}. ${ch.name}",
                                        color = if (isCurrentCh && !isChFoc) Color.Black else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    if (!isLive && showEpisodeRibbon && availableEpisodes.size > 1) {
                        val epRibbonState = rememberLazyListState(
                            initialFirstVisibleItemIndex = currentEpisodeIndex.coerceAtLeast(0)
                        )
                        LazyRow(
                            state = epRibbonState,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp)
                        ) {
                            itemsIndexed(availableEpisodes) { idx, ep ->
                                val isCurrentEp = idx == currentEpisodeIndex
                                val epInter = remember { MutableInteractionSource() }
                                val isEpFoc by epInter.collectIsFocusedAsState()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            when {
                                                isEpFoc -> AccentRed
                                                isCurrentEp -> Color(0xFF00C853)
                                                else -> Color(0xE6161C28)
                                            }
                                        )
                                        .border(
                                            width = if (isEpFoc || isCurrentEp) 2.dp else 1.dp,
                                            color = if (isEpFoc || isCurrentEp) Color.White else Color(0x33FFFFFF),
                                            shape = RoundedCornerShape(10.dp)
                                        )
                                        .clickable(interactionSource = epInter, indication = null) {
                                            playVodEpisodeAt(idx, isAutoAdvance = false)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Text(
                                        text = if (isCurrentEp) "▶ ${ep.name}" else ep.name,
                                        color = if (isCurrentEp && !isEpFoc) Color.Black else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    val isVoiceActive = voiceManager.state.collectAsState().value !is VoiceState.Idle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isLive) {
                            if (availableChannels.isNotEmpty()) {
                                QuickSeekPill(
                                    text = if (showChannelRibbon) "🔽 ẨN DANH SÁCH KÊNH" else "📋 DANH SÁCH KÊNH (${availableChannels.size})",
                                    highlight = showChannelRibbon,
                                    onClick = { showChannelRibbon = !showChannelRibbon }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                if (previousVisitedChannelIndex in availableChannels.indices && previousVisitedChannelIndex != currentChannelIndex) {
                                    QuickSeekPill(
                                        text = "🔁 KÊNH VỪA NÃY (${availableChannels[previousVisitedChannelIndex].name})",
                                        highlight = true,
                                        onClick = { switchToChannel(previousVisitedChannelIndex) }
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                QuickSeekPill(text = "⏮ KÊNH TRƯỚC", onClick = { previousChannel() })
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            QuickSeekPill(
                                text = if (isPlaying) "⏸️ TẠM DỪNG" else "▶️ PHÁT",
                                highlight = true,
                                modifier = Modifier.focusRequester(osdPlayPauseFocusRequester),
                                onClick = { togglePlayPause() }
                            )
                            if (availableChannels.isNotEmpty()) {
                                Spacer(modifier = Modifier.width(8.dp))
                                QuickSeekPill(text = "⏭ KÊNH TIẾP", onClick = { nextChannel() })
                            }

                        if (activeChannelTotalSources > 1) {
                                Spacer(modifier = Modifier.width(12.dp))
                                QuickSeekPill(
                                    text = "🔄 ĐỔI NGUỒN (${currentBackupIndex + 1}/$activeChannelTotalSources)",
                                    highlight = true,
                                    onClick = { switchBackupSource() }
                                )
                            }
                            if (capabilityProfile.inputMode == com.duytv.app.util.HardwareOptimizer.InputMode.TOUCH_MOBILE) {
                                Spacer(modifier = Modifier.width(10.dp))
                                QuickSeekPill(
                                    text = "📺 ĐẨY LÊN TV",
                                    highlight = true,
                                    onClick = {
                                        val handoffPos = if (isLive) 0L else exoPlayer.currentPosition.coerceAtLeast(0L)
                                        scope.launch {
                                            val savedIps = com.duytv.app.util.TvCompanionClient.getRememberedIps(context)
                                            val tvs = com.duytv.app.util.TvCompanionClient.discoverLanTvs(knownIps = savedIps, timeoutMs = 700)
                                            val targetTv = tvs.firstOrNull()
                                            if (targetTv == null) {
                                                android.widget.Toast.makeText(context, "Chưa thấy TV đang mở DuyTV cùng Wi-Fi", android.widget.Toast.LENGTH_SHORT).show()
                                            } else {
                                                com.duytv.app.util.TvCompanionClient.rememberIp(context, targetTv.ip)
                                                val ok = com.duytv.app.util.TvCompanionClient.sendHandoffPlay(
                                                    ip = targetTv.ip,
                                                    slug = slug,
                                                    title = currentTitle,
                                                    episode = currentEpisodeName,
                                                    streamUrl = currentStreamUrl,
                                                    posterUrl = currentPosterUrl,
                                                    positionMs = handoffPos,
                                                    port = targetTv.port
                                                )
                                                if (ok) {
                                                    exoPlayer.pause()
                                                    android.widget.Toast.makeText(context, "✅ Đã đẩy sang ${targetTv.name}!", android.widget.Toast.LENGTH_SHORT).show()
                                                } else {
                                                    android.widget.Toast.makeText(context, "❌ Không đẩy được sang ${targetTv.ip}", android.widget.Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            QuickSeekPill(
                                text = when (currentAspectMode) {
                                    VideoAspectMode.ZOOM -> "🌟 TRÀN MÀN HÌNH (100%)"
                                    VideoAspectMode.FILL -> "↔️ CO GIÃN (FILL)"
                                    VideoAspectMode.FIT -> "📺 CHUẨN GỐC (FIT)"
                                },
                                highlight = (currentAspectMode == VideoAspectMode.ZOOM),
                                onClick = { cycleAspectMode() }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            QuickSeekPill(
                                text = "🎙️ GIỌNG NÓI",
                                highlight = isVoiceActive,
                                onClick = { voiceManager.startListening() }
                            )
                        } else {
                            if (availableEpisodes.size > 1) {
                                QuickSeekPill(
                                    text = if (showEpisodeRibbon) "🔽 ẨN TẬP" else "📋 CHỌN TẬP (${if (currentEpisodeIndex >= 0) currentEpisodeIndex + 1 else 1}/${availableEpisodes.size})",
                                    highlight = showEpisodeRibbon,
                                    onClick = { showEpisodeRibbon = !showEpisodeRibbon }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            if (availableEpisodes.size > 1 && currentEpisodeIndex > 0) {
                                QuickSeekPill(
                                    text = "⏮ TẬP TRƯỚC",
                                    highlight = true,
                                    onClick = { playVodEpisodeAt(currentEpisodeIndex - 1, isAutoAdvance = false) }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            if (currentPosMs < 180_000L && totalDurationMs > 600_000L) {
                                QuickSeekPill(
                                    text = "⏩ BỎ QUA MỞ ĐẦU (+90s)",
                                    highlight = true,
                                    onClick = { triggerSeek(90) }
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            QuickSeekPill(text = "⏪ -5p", onClick = { triggerSeek(-300) })
                            Spacer(modifier = Modifier.width(8.dp))
                            QuickSeekPill(text = "⏪ -1p", onClick = { triggerSeek(-60) })
                            Spacer(modifier = Modifier.width(8.dp))
                            QuickSeekPill(text = "⏪ -10s", onClick = { triggerSeek(-10) })
                            Spacer(modifier = Modifier.width(12.dp))
                            QuickSeekPill(
                                text = if (isPlaying) "⏸️ TẠM DỪNG" else "▶️ PHÁT",
                                highlight = true,
                                modifier = Modifier.focusRequester(osdPlayPauseFocusRequester),
                                onClick = { togglePlayPause() }
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            QuickSeekPill(text = "⏩ +10s", onClick = { triggerSeek(10) })
                            Spacer(modifier = Modifier.width(8.dp))
                            QuickSeekPill(text = "⏩ +1p", onClick = { triggerSeek(60) })
                            Spacer(modifier = Modifier.width(8.dp))
                            QuickSeekPill(text = "⏩ +5p", onClick = { triggerSeek(300) })
                            if (availableEpisodes.size > 1 && currentEpisodeIndex >= 0 && currentEpisodeIndex + 1 < availableEpisodes.size) {
                                Spacer(modifier = Modifier.width(8.dp))
                                QuickSeekPill(
                                    text = "⏭ TẬP TIẾP (${availableEpisodes[currentEpisodeIndex + 1].name})",
                                    highlight = true,
                                    onClick = { playVodEpisodeAt(currentEpisodeIndex + 1, isAutoAdvance = false) }
                                )
                            }
                            if (availableServerGroups.size > 1) {
                                Spacer(modifier = Modifier.width(8.dp))
                                val nextSrvIdx = (selectedServerIndex + 1) % availableServerGroups.size
                                val curSrvName = availableServerGroups.getOrNull(selectedServerIndex)?.serverName.orEmpty()
                                val shortLabel = when {
                                    curSrvName.contains("Thuyết Minh", ignoreCase = true) || curSrvName.contains("Lồng Tiếng", ignoreCase = true) -> "🎙️ ĐỔI SERVER (${selectedServerIndex + 1}/${availableServerGroups.size})"
                                    else -> "💬 ĐỔI SERVER (${selectedServerIndex + 1}/${availableServerGroups.size})"
                                }
                                QuickSeekPill(
                                    text = shortLabel,
                                    highlight = true,
                                    onClick = { switchVodServer(nextSrvIdx) }
                                )
                            }

                        if (activeChannelTotalSources > 1) {
                                Spacer(modifier = Modifier.width(12.dp))
                                QuickSeekPill(
                                    text = "🔄 ĐỔI NGUỒN (${currentBackupIndex + 1}/$activeChannelTotalSources)",
                                    highlight = true,
                                    onClick = { switchBackupSource() }
                                )
                            }
                            if (capabilityProfile.inputMode == com.duytv.app.util.HardwareOptimizer.InputMode.TOUCH_MOBILE) {
                                Spacer(modifier = Modifier.width(10.dp))
                                QuickSeekPill(
                                    text = "📺 ĐẨY LÊN TV",
                                    highlight = true,
                                    onClick = {
                                        val handoffPos = if (isLive) 0L else exoPlayer.currentPosition.coerceAtLeast(0L)
                                        scope.launch {
                                            val savedIps = com.duytv.app.util.TvCompanionClient.getRememberedIps(context)
                                            val tvs = com.duytv.app.util.TvCompanionClient.discoverLanTvs(knownIps = savedIps, timeoutMs = 700)
                                            val targetTv = tvs.firstOrNull()
                                            if (targetTv == null) {
                                                android.widget.Toast.makeText(context, "Chưa thấy TV đang mở DuyTV cùng Wi-Fi", android.widget.Toast.LENGTH_SHORT).show()
                                            } else {
                                                com.duytv.app.util.TvCompanionClient.rememberIp(context, targetTv.ip)
                                                val ok = com.duytv.app.util.TvCompanionClient.sendHandoffPlay(
                                                    ip = targetTv.ip,
                                                    slug = slug,
                                                    title = currentTitle,
                                                    episode = currentEpisodeName,
                                                    streamUrl = currentStreamUrl,
                                                    posterUrl = currentPosterUrl,
                                                    positionMs = handoffPos,
                                                    port = targetTv.port
                                                )
                                                if (ok) {
                                                    exoPlayer.pause()
                                                    android.widget.Toast.makeText(context, "✅ Đã đẩy sang ${targetTv.name}!", android.widget.Toast.LENGTH_SHORT).show()
                                                } else {
                                                    android.widget.Toast.makeText(context, "❌ Không đẩy được sang ${targetTv.ip}", android.widget.Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.width(16.dp))
                            QuickSeekPill(
                                text = "⚡ ${if (playbackSpeed == 1.0f) "1.0x" else "${playbackSpeed}x"}",
                                onClick = { cyclePlaybackSpeed() }
                            )
                            Spacer(modifier = Modifier.width(16.dp))
                            QuickSeekPill(
                                text = when (currentAspectMode) {
                                    VideoAspectMode.ZOOM -> "🌟 TRÀN MÀN HÌNH (100%)"
                                    VideoAspectMode.FILL -> "↔️ CO GIÃN (FILL)"
                                    VideoAspectMode.FIT -> "📺 CHUẨN GỐC (FIT)"
                                },
                                highlight = (currentAspectMode == VideoAspectMode.ZOOM),
                                onClick = { cycleAspectMode() }
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            QuickSeekPill(
                                text = "🎙️ GIỌNG NÓI",
                                highlight = isVoiceActive,
                                onClick = { voiceManager.startListening() }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    if (isLive) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .background(Color(0xFFFF1744), CircleShape)
                            )
                            Text(
                                text = "🔴 ĐANG PHÁT TRỰC TIẾP (LIVE STREAM)",
                                color = Color(0xFFFF5252),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            if (liveOffsetMs > 12_000L) {
                                Spacer(modifier = Modifier.width(6.dp))
                                QuickSeekPill(
                                    text = "⚡ VỀ TRỰC TIẾP (-${liveOffsetMs / 1000L}s)",
                                    highlight = true,
                                    onClick = {
                                        exoPlayer.seekToDefaultPosition()
                                        liveOffsetMs = 0L
                                        showTransientBadge("⚡ ĐÃ NHẢY VỀ MỐC TRỰC TIẾP (LIVE EDGE)")
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            Text(
                                text = "TRỰC TIẾP TỰ ĐỘNG CHUẨN FHD",
                                color = Color(0xFFA0AAB8),
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = formatTime(currentPosMs),
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = formatTime(totalDurationMs),
                                color = Color(0xFFA0AAB8),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        val progress = if (totalDurationMs > 0) {
                            (currentPosMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
                        } else 0f

                        Slider(
                            value = progress,
                            onValueChange = { newProg ->
                                val newPos = (newProg * totalDurationMs).toLong().coerceIn(0L, totalDurationMs)
                                pendingSeekPosMs = newPos
                                currentPosMs = newPos
                                showControls = true
                            },
                            onValueChangeFinished = {
                                pendingSeekPosMs?.let { target ->
                                    exoPlayer.seekTo(target)
                                }
                                pendingSeekPosMs = null
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = AccentRed,
                                activeTrackColor = AccentRed,
                                inactiveTrackColor = Color(0x66FFFFFF)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(20.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        GuideItem(key = "OK / PLAY", desc = "Tạm dừng / Phát")
                        Spacer(modifier = Modifier.width(12.dp))
                        if (isLive) {
                            GuideItem(key = "▲ / ▼", desc = "Chuyển kênh siêu tốc")
                        } else {
                            GuideItem(key = "◄ / ►", desc = "Tua tăng tốc (10s - 1p - 5p)")
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        GuideItem(key = "🌟 TỶ LỆ", desc = "Tràn viền (100%)")
                        Spacer(modifier = Modifier.width(12.dp))
                        GuideItem(key = "MENU", desc = "Băng thông (4K/12K)")
                        Spacer(modifier = Modifier.width(12.dp))
                        GuideItem(key = "🎙️ MIC", desc = "Nói tên đài")
                        Spacer(modifier = Modifier.width(12.dp))
                        GuideItem(key = "BACK", desc = "Thoát")
                    }
                }
            }
        }

        // ⏩ Bong bóng xem trước khi tua (hiển thị cả khi ẩn HUD để vuốt ngang trên Phone/Tablet thấy ngay mốc thời gian)
        if (pendingSeekPosMs != null && seekDeltaText.isNotEmpty() && !isScreenOffAudioMode) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xE6101622))
                    .border(1.5.dp, AccentRed, RoundedCornerShape(16.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        seekJob?.cancel()
                        pendingSeekPosMs?.let { exoPlayer.seekTo(it) }
                        pendingSeekPosMs = null
                        seekDeltaText = ""
                    }
                    .padding(horizontal = 32.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (seekDeltaText.startsWith("+")) "⏩ $seekDeltaText" else "⏪ $seekDeltaText",
                        color = Color.White,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Black
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Tới: ${formatTime(pendingSeekPosMs ?: currentPosMs)} / ${formatTime(totalDurationMs)}",
                        color = Color(0xFF00E676),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "(Bấm OK để xem ngay)",
                        color = Color(0xFFA0AAB8),
                        fontSize = 11.sp
                    )
                }
            }
        }

        val voiceState by voiceManager.state.collectAsState()
        val preDuckUntilMs by com.duytv.app.MainActivity.incomingVoicePreDuckUntilMs.collectAsState()
        var isPreDuckActive by remember { mutableStateOf(false) }
        LaunchedEffect(preDuckUntilMs) {
            val remaining = preDuckUntilMs - android.os.SystemClock.elapsedRealtime()
            if (remaining > 0L) {
                isPreDuckActive = true
                kotlinx.coroutines.delay(remaining)
                isPreDuckActive = false
            } else {
                isPreDuckActive = false
            }
        }
        LaunchedEffect(voiceState) {
            if (voiceState !is VoiceState.Idle) {
                showControls = false
                showChannelRibbon = false
                showEpisodeRibbon = false
                showQuickActionSheet = false
                showQualityMenu = false
            } else if (isPreDuckActive) {
                isPreDuckActive = false
            }
        }
        // Hợp nhất điều khiển âm lượng (T+0ms Pre-Ducking + Voice Ducking + Hẹn giờ ngủ Fade-out) tránh ghi đè lẫn nhau
        LaunchedEffect(voiceState, isVoiceAudioDucking, isPreDuckActive, sleepTimerMinutes, exoPlayer) {
            val targetVol = when {
                isPreDuckActive || isVoiceAudioDucking || voiceState !is VoiceState.Idle -> 0.03f
                sleepTimerMinutes == 1 -> 0.3f
                sleepTimerMinutes == 2 -> 0.6f
                else -> 1.0f
            }
            try { exoPlayer.volume = targetVol } catch (_: Exception) {}
        }
        VoiceOverlay(
            state = voiceState,
            onDismiss = { voiceManager.cancel() }
        )
    }
}

@Composable
private fun PlayerQuickActionSheet(
    quickActionTab: Int,
    onSelectTab: (Int) -> Unit,
    cinematicFilter: CinematicFilter,
    onSelectCinematicFilter: (CinematicFilter) -> Unit,
    isAmbilightEnabled: Boolean,
    onSetAmbilight: (Boolean) -> Unit,
    currentAspectMode: VideoAspectMode,
    onSelectAspectMode: (VideoAspectMode) -> Unit,
    isNightWarmMode: Boolean,
    onSetNightWarmMode: (Boolean) -> Unit,
    isAfrSeamlessEnabled: Boolean,
    onSetAfrSeamless: (Boolean) -> Unit,
    selectedQualityMode: String,
    onSelectQuality: (String) -> Unit,
    audioBoostPercent: Int,
    isDrcVoiceEnabled: Boolean,
    onSelectAudioBoost: (Int) -> Unit,
    onSetDrcVoice: (Boolean) -> Unit,
    sleepTimerMinutes: Int,
    onSelectSleepTimer: (Int) -> Unit,
    onActivateScreenOffAudio: () -> Unit,
    isHlsAdBlockEnabled: Boolean,
    adsBlockedSessionCount: Int,
    onSetHlsAdBlock: (Boolean) -> Unit,
    playbackSpeed: Float,
    onSelectPlaybackSpeed: (Float) -> Unit,
    zeroStallFailoverEnabled: Boolean,
    onSetZeroStallFailover: (Boolean) -> Unit,
    autoSkipIntroEnabled: Boolean,
    onSetAutoSkipIntro: (Boolean) -> Unit,
    isLive: Boolean,
    activeChannelTotalSources: Int,
    currentBackupIndex: Int,
    onSwitchBackupSource: () -> Unit,
    videoResolution: String,
    streamCodecTelemetry: String,
    liveOffsetSec: Int,
    audioTrackLabels: List<Pair<String, Boolean>>,
    onSelectAudioTrack: (Int) -> Unit,
    subtitleTrackLabels: List<Pair<String, Boolean>>,
    isSubtitleDisabled: Boolean,
    onSelectSubtitleTrack: (Int) -> Unit,
    bufferAheadSec: Int,
    droppedFrames: Int,
    canEnterPip: Boolean,
    subtitleSizeSp: Float,
    onSelectSubtitleSize: (Float) -> Unit,
    availableServerGroups: List<com.duytv.app.data.ServerGroupDto>,
    selectedServerIndex: Int,
    onSelectServerGroup: (Int) -> Unit,
    onEnterPip: () -> Unit,
    onActivateTouchLock: () -> Unit,
    closeFocusRequester: FocusRequester,
    onCloseSheet: () -> Unit
) {
    LaunchedEffect(Unit) {
        delay(80)
        try { closeFocusRequester.requestFocus() } catch (_: Exception) {}
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC0A0E17))
            .pointerInput(Unit) {
                detectTapGestures(onTap = { onCloseSheet() })
            }
            .padding(horizontal = 20.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF141923))
                .border(1.5.dp, Color(0xFF2E384D), RoundedCornerShape(16.dp))
                .pointerInput(Unit) {
                    detectTapGestures(onTap = {})
                }
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("⚙️", fontSize = 18.sp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "BẢNG TIỆN ÍCH & TÙY CHỈNH THÔNG MINH",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Black
                    )
                }
                val closeInter = remember { MutableInteractionSource() }
                val isCloseFoc by closeInter.collectIsFocusedAsState()
                val isClosePress by closeInter.collectIsPressedAsState()
                Box(
                    modifier = Modifier
                        .focusRequester(closeFocusRequester)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isCloseFoc || isClosePress) AccentRed else Color(0xFF252E40))
                        .border(1.dp, if (isCloseFoc || isClosePress) Color.White else Color(0x44FFFFFF), RoundedCornerShape(6.dp))
                        .clickable(interactionSource = closeInter, indication = null, onClick = onCloseSheet)
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = "✕ ĐÓNG",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val tabs = listOf(
                    "🎬 HÌNH ẢNH",
                    "🎧 ÂM THANH",
                    "⚡ TỐC ĐỘ & LUỒNG",
                    "📱 ĐIỀU KHIỂN"
                )
                tabs.forEachIndexed { idx, title ->
                    val isSelected = (quickActionTab == idx)
                    val tInter = remember { MutableInteractionSource() }
                    val isTFoc by tInter.collectIsFocusedAsState()
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isTFoc) AccentRed else if (isSelected) Color(0xFF252E40) else Color(0xFF1B202D))
                            .border(
                                width = if (isTFoc) 2.dp else if (isSelected) 1.dp else 0.dp,
                                color = if (isTFoc) Color.White else if (isSelected) Color(0xFF00E676) else Color.Transparent,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable(interactionSource = tInter, indication = null) {
                                onSelectTab(idx)
                            }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = title,
                            color = if (isSelected) Color(0xFF00E676) else Color.White,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (quickActionTab) {
                    0 -> {
                        SettingSectionHeader("🎬 BỘ LỌC ĐIỆN ẢNH CỔ TRANG / PHIM CŨ")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            CinematicFilter.values().forEach { filter ->
                                SettingChoicePill(
                                    title = filter.title,
                                    isSelected = (cinematicFilter == filter),
                                    modifier = Modifier.weight(1f),
                                    onClick = { onSelectCinematicFilter(filter) }
                                )
                            }
                        }

                        SettingSectionHeader("🌌 ÁNH SÁNG VIỀN VÔ CỰC (VIRTUAL AMBILIGHT)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "TẮT",
                                isSelected = !isAmbilightEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetAmbilight(false) }
                            )
                            SettingChoicePill(
                                title = "🌌 BẬT HÀO QUANG",
                                isSelected = isAmbilightEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetAmbilight(true) }
                            )
                        }

                        SettingSectionHeader("📺 TỶ LỆ KHUNG HÌNH (ASPECT RATIO)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "📺 CHUẨN GỐC",
                                isSelected = (currentAspectMode == VideoAspectMode.FIT),
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectAspectMode(VideoAspectMode.FIT) }
                            )
                            SettingChoicePill(
                                title = "🌟 TRÀN VIỀN 100%",
                                isSelected = (currentAspectMode == VideoAspectMode.ZOOM),
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectAspectMode(VideoAspectMode.ZOOM) }
                            )
                            SettingChoicePill(
                                title = "↔️ CO GIÃN",
                                isSelected = (currentAspectMode == VideoAspectMode.FILL),
                                modifier = Modifier.weight(1f),
                                onClick = { onSelectAspectMode(VideoAspectMode.FILL) }
                            )
                        }

                        SettingSectionHeader("🌆 CHẾ ĐỘ DỊU MẮT BAN ĐÊM")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "TẮT",
                                isSelected = !isNightWarmMode,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetNightWarmMode(false) }
                            )
                            SettingChoicePill(
                                title = "🌆 BẬT DỊU MẮT",
                                isSelected = isNightWarmMode,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetNightWarmMode(true) }
                            )
                        }

                        SettingSectionHeader("🎞️ KHỚP TẦN SỐ QUÉT (AFR — MƯỢT 24P / CHỐNG CHỚP HDMI)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "🎞️ TỰ ĐỘNG MƯỢT",
                                isSelected = isAfrSeamlessEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetAfrSeamless(true) }
                            )
                            SettingChoicePill(
                                title = "TẮT (CHỐNG CHỚP)",
                                isSelected = !isAfrSeamlessEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetAfrSeamless(false) }
                            )
                        }

                        SettingSectionHeader("💎 ĐỘ PHÂN GIẢI & BĂNG THÔNG")
                        val qualityOptions = listOf("AUTO", "4K", "2K", "1080P", "720P")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            qualityOptions.forEach { q ->
                                SettingChoicePill(
                                    title = q,
                                    isSelected = (selectedQualityMode == q),
                                    modifier = Modifier.weight(1f),
                                    onClick = { onSelectQuality(q) }
                                )
                            }
                        }

                        if (!isLive) {
                            if (subtitleTrackLabels.isNotEmpty()) {
                                SettingSectionHeader("💬 CHỌN RÃNH PHỤ ĐỀ (SUBTITLE TRACKS)")
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                ) {
                                    SettingChoicePill(
                                        title = "🚫 TẮT PHỤ ĐỀ",
                                        isSelected = isSubtitleDisabled,
                                        onClick = { onSelectSubtitleTrack(-1) }
                                    )
                                    subtitleTrackLabels.forEachIndexed { idx, (lbl, isSel) ->
                                        SettingChoicePill(
                                            title = lbl,
                                            isSelected = (!isSubtitleDisabled && isSel),
                                            onClick = { onSelectSubtitleTrack(idx) }
                                        )
                                    }
                                }
                            }

                            SettingSectionHeader("💬 CỠ CHỮ PHỤ ĐỀ (CHO TV LỚN / 4K)")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                                listOf(18f to "VỪA (18)", 24f to "LỚN (24)", 30f to "RẤT LỚN (30)").forEach { (sz, lbl) ->
                                    SettingChoicePill(
                                        title = lbl,
                                        isSelected = (kotlin.math.abs(subtitleSizeSp - sz) < 1f),
                                        modifier = Modifier.weight(1f),
                                        onClick = { onSelectSubtitleSize(sz) }
                                    )
                                }
                            }
                        }
                    }
                    1 -> {
                        if (audioTrackLabels.size > 1) {
                            SettingSectionHeader("🎙️ CHỌN RÃNH ÂM THANH TRONG LUỒNG (AUDIO TRACKS)")
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                            ) {
                                audioTrackLabels.forEachIndexed { idx, (lbl, isSel) ->
                                    SettingChoicePill(
                                        title = lbl,
                                        isSelected = isSel,
                                        onClick = { onSelectAudioTrack(idx) }
                                    )
                                }
                            }
                        }

                        SettingSectionHeader("🔊 KHUẾCH ĐẠI ÂM LƯỢNG DSP (PHẦN CỨNG)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(100 to "100% GỐC", 150 to "150% TO RÕ", 200 to "200% CỰC ĐẠI").forEach { (boost, label) ->
                                SettingChoicePill(
                                    title = label,
                                    isSelected = (audioBoostPercent == boost && !isDrcVoiceEnabled),
                                    modifier = Modifier.weight(1f),
                                    onClick = { onSelectAudioBoost(boost) }
                                )
                            }
                        }

                        SettingSectionHeader("🌙 CHẾ ĐỘ BAN ĐÊM DRC (NÉN TIẾNG NỔ · RÕ LỜI THOẠI)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "TẮT",
                                isSelected = !isDrcVoiceEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetDrcVoice(false) }
                            )
                            SettingChoicePill(
                                title = "🌙 BẬT DRC BAN ĐÊM",
                                isSelected = isDrcVoiceEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetDrcVoice(true) }
                            )
                        }

                        val sheetCtx = LocalContext.current
                        val audioRoute = remember(sheetCtx) { com.duytv.app.util.PlaybackProEngine.detectAudioOutputRoute(sheetCtx) }
                        var audioDelayMs by remember(sheetCtx, audioRoute) {
                            mutableIntStateOf(com.duytv.app.util.PlaybackProEngine.getAudioDelayMs(sheetCtx, audioRoute))
                        }
                        var passthroughOn by remember(sheetCtx) {
                            mutableStateOf(com.duytv.app.util.PlaybackProEngine.isAudioPassthroughEnabled(sheetCtx))
                        }
                        SettingSectionHeader("🎛️ ĐỒNG BỘ TIẾNG LIP-SYNC (${audioRoute.label}: ${if (audioDelayMs >= 0) "+$audioDelayMs" else "$audioDelayMs"}ms)")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(-150 to "-150ms", -50 to "-50ms", 0 to "0ms", 50 to "+50ms", 150 to "+150ms").forEach { (ms, lbl) ->
                                SettingChoicePill(
                                    title = lbl,
                                    isSelected = (audioDelayMs == ms),
                                    modifier = Modifier.weight(1f),
                                    onClick = {
                                        audioDelayMs = com.duytv.app.util.PlaybackProEngine.setAudioDelayMs(sheetCtx, ms, audioRoute)
                                    }
                                )
                            }
                        }

                        SettingSectionHeader("🔊 AUDIO PASSTHROUGH (AC3 / DTS / ATMOS SOUNDBAR)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "PCM CHUẨN",
                                isSelected = !passthroughOn,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    passthroughOn = false
                                    com.duytv.app.util.PlaybackProEngine.setAudioPassthroughEnabled(sheetCtx, false)
                                }
                            )
                            SettingChoicePill(
                                title = "🔊 PASSTHROUGH (SOUNDBAR)",
                                isSelected = passthroughOn,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    passthroughOn = true
                                    com.duytv.app.util.PlaybackProEngine.setAudioPassthroughEnabled(sheetCtx, true)
                                }
                            )
                        }

                        SettingSectionHeader("⏲️ HẸN GIỜ TỰ TẮT GIẢM DẦN ÂM LƯỢNG (FADE-OUT)")
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                            listOf(0 to "TẮT", 15 to "15P", 30 to "30P", 60 to "60P", 90 to "90P").forEach { (min, label) ->
                                SettingChoicePill(
                                    title = label,
                                    isSelected = (sleepTimerMinutes == min),
                                    modifier = Modifier.weight(1f),
                                    onClick = { onSelectSleepTimer(min) }
                                )
                            }
                        }

                        SettingSectionHeader("🌙 TIẾT KIỆM ĐIỆN")
                        Row(modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "🌙 TẮT MÀN HÌNH CHỈ NGHE TIẾNG",
                                isSelected = false,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = onActivateScreenOffAudio
                            )
                        }
                    }
                    2 -> {
                        SettingSectionHeader("🛡️ LÁ CHẮN DIỆT 100% QUẢNG CÁO CHÈN GIỮA PHIM (HLS AD-BLOCK)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "🛡️ BẬT CHẶN 100% QUẢNG CÁO (ĐÃ DIỆT $adsBlockedSessionCount QC)",
                                isSelected = isHlsAdBlockEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetHlsAdBlock(true) }
                            )
                            SettingChoicePill(
                                title = "TẮT",
                                isSelected = !isHlsAdBlockEnabled,
                                modifier = Modifier.weight(0.4f),
                                onClick = { onSetHlsAdBlock(false) }
                            )
                        }

                        if (!isLive) {
                            SettingSectionHeader("⚡ TỐC ĐỘ PHÁT (NHỚ RIÊNG CHO PHIM BỘ)")
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                                    SettingChoicePill(
                                        title = "${spd}x",
                                        isSelected = (playbackSpeed == spd),
                                        modifier = Modifier.weight(1f),
                                        onClick = { onSelectPlaybackSpeed(spd) }
                                    )
                                }
                            }
                        }

                        SettingSectionHeader("🛡️ TỰ ĐỘNG TRÁO SERVER CHỐNG LAG (> 3S)")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "🛡️ BẬT (KHUYÊN DÙNG)",
                                isSelected = zeroStallFailoverEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetZeroStallFailover(true) }
                            )
                            SettingChoicePill(
                                title = "TẮT",
                                isSelected = !zeroStallFailoverEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetZeroStallFailover(false) }
                            )
                        }

                        SettingSectionHeader("⏭️ TỰ ĐỘNG BỎ QUA MỞ ĐẦU 85S")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "⏭️ BẬT",
                                isSelected = autoSkipIntroEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetAutoSkipIntro(true) }
                            )
                            SettingChoicePill(
                                title = "TẮT",
                                isSelected = !autoSkipIntroEnabled,
                                modifier = Modifier.weight(1f),
                                onClick = { onSetAutoSkipIntro(false) }
                            )
                        }

                        if (!isLive && availableServerGroups.size > 1) {
                            SettingSectionHeader("🎙️ CHỌN SERVER / VIETSUB / THUYẾT MINH")
                            availableServerGroups.forEachIndexed { idx, grp ->
                                SettingChoicePill(
                                    title = if (idx == selectedServerIndex) "✅ ${grp.serverName}" else grp.serverName,
                                    isSelected = (idx == selectedServerIndex),
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { onSelectServerGroup(idx) }
                                )
                            }
                        }

                        if (activeChannelTotalSources > 1) {
                            SettingSectionHeader("🔄 ĐỔI SERVER PHÁT DỰ PHÒNG THỦ CÔNG")
                            Row(modifier = Modifier.fillMaxWidth()) {
                                SettingChoicePill(
                                    title = "🔄 TRÁO SANG SERVER DỰ PHÒNG (${currentBackupIndex + 1}/$activeChannelTotalSources)",
                                    isSelected = true,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = onSwitchBackupSource
                                )
                            }
                        }
                    }
                    3 -> {
                        SettingSectionHeader("📊 CHẨN ĐOÁN LUỒNG PHÁT & PHẦN CỨNG THỰC TẾ")
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFF1B202D))
                                .padding(14.dp)
                        ) {
                            Text(
                                text = "⚡ Luồng: ${if (isLive) "Trực Tiếp (HLS Low-Latency)" else "VOD Chuẩn Điện Ảnh"} • $videoResolution",
                                color = Color(0xFF00E676),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "• Codec & FPS: $streamCodecTelemetry\n" +
                                        "• Bộ đệm (Buffer): ${bufferAheadSec}s${if (isLive && liveOffsetSec > 0) " • Độ trễ Live: ${liveOffsetSec}s" else ""} • Khung hình rớt: $droppedFrames frames\n" +
                                        "• Chất lượng khóa: $selectedQualityMode • Tốc độ: ${playbackSpeed}x\n" +
                                        "• Quảng cáo HLS đã chặn: $adsBlockedSessionCount • Server khả dụng: $activeChannelTotalSources\n" +
                                        "• Khuếch đại âm lượng: $audioBoostPercent% • DRC Ban Đêm: ${if (isDrcVoiceEnabled) "BẬT" else "TẮT"}",
                                color = Color(0xFFA0AAB8),
                                fontSize = 11.sp,
                                lineHeight = 16.sp
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        SettingSectionHeader("🎛️ TIỆN ÍCH NHANH & BẢO VỆ MÀN HÌNH")
                        if (canEnterPip) {
                            Row(modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                                SettingChoicePill(
                                    title = "🖼️ THU NHỎ MÀN HÌNH (HÌNH TRONG HÌNH - PiP)",
                                    isSelected = false,
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = onEnterPip
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            SettingChoicePill(
                                title = "🌙 TẮT MÀN HÌNH (NGHE TIẾNG)",
                                isSelected = false,
                                modifier = Modifier.weight(1f),
                                onClick = onActivateScreenOffAudio
                            )
                            SettingChoicePill(
                                title = "🔒 KHÓA CẢM ỨNG (TRẺ EM)",
                                isSelected = false,
                                modifier = Modifier.weight(1f),
                                onClick = onActivateTouchLock
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSeekPill(
    text: String,
    highlight: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val inter = remember { MutableInteractionSource() }
    val isFoc by inter.collectIsFocusedAsState()
    val isPress by inter.collectIsPressedAsState()
    val isHighlighted = isFoc || isPress

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (isHighlighted) AccentRed else if (highlight) Color(0xFF222938) else Color(0x33FFFFFF))
            .border(
                width = if (isHighlighted) 1.5.dp else 1.dp,
                color = if (isHighlighted) Color.White else Color(0x44FFFFFF),
                shape = RoundedCornerShape(6.dp)
            )
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun GuideItem(key: String, desc: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .background(Color(0x44FFFFFF), RoundedCornerShape(3.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp)
        ) {
            Text(text = key, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = desc, color = Color(0xFFC0CAD6), fontSize = 11.sp)
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val totalSeconds = ms / 1000
    val seconds = totalSeconds % 60
    val minutes = (totalSeconds / 60) % 60
    val hours = totalSeconds / 3600

    return if (hours > 0) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%02d:%02d", minutes, seconds)
    }
}
@Composable
fun SettingSectionHeader(title: String) {
    Text(
        text = title,
        color = Color(0xFF64B5F6),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
    )
}

@Composable
fun SettingChoicePill(
    title: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val inter = remember { MutableInteractionSource() }
    val isFoc by inter.collectIsFocusedAsState()
    val isPress by inter.collectIsPressedAsState()
    val isHighlighted = isFoc || isPress
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (isHighlighted) AccentRed else if (isSelected) Color(0xFF263238) else Color(0xFF181D28))
            .border(
                width = if (isHighlighted) 1.5.dp else if (isSelected) 1.dp else 0.dp,
                color = if (isHighlighted) Color.White else if (isSelected) Color(0xFF00E676) else Color.Transparent,
                shape = RoundedCornerShape(6.dp)
            )
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            color = if (isSelected) Color(0xFF00E676) else Color.White,
            fontSize = 11.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
            maxLines = 1
        )
    }
}

private fun adjustPlayerTouchBrightnessOrVolume(
    context: Context,
    isLeftHalf: Boolean,
    dragDeltaY: Float,
    screenHeightPx: Float
): String {
    val stepRatio = (-dragDeltaY / screenHeightPx) * 1.35f
    if (isLeftHalf) {
        val window = (context as? Activity)?.window ?: return "☀️ ĐỘ SÁNG"
        val lp = window.attributes
        val currentB = if (lp.screenBrightness < 0f) 0.65f else lp.screenBrightness
        val nextB = (currentB + stepRatio).coerceIn(0.05f, 1.0f)
        lp.screenBrightness = nextB
        window.attributes = lp
        val pct = (nextB * 100).toInt()
        return "☀️ ĐỘ SÁNG MÀN HÌNH: $pct%"
    } else {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return "🔊 ÂM LƯỢNG"
        val maxVol = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
        val deltaVol = if (dragDeltaY < -10f) 1 else if (dragDeltaY > 10f) -1 else 0
        val nextVol = (curVol + deltaVol).coerceIn(0, maxVol)
        if (nextVol != curVol) {
            am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, nextVol, 0)
        }
        val pct = ((nextVol.toFloat() / maxVol.toFloat()) * 100).toInt()
        return "🔊 ÂM LƯỢNG HỆ THỐNG: $pct%"
    }
}

@OptIn(UnstableApi::class)
private fun buildStreamMediaSource(
    context: Context,
    url: String,
    isLive: Boolean,
    subtitleUrl: String?
): androidx.media3.exoplayer.source.MediaSource {
    val userAgent = if (url.contains("hainghia.net")) {
        "TiviMate/4.7.0"
    } else {
        "Mozilla/5.0 (Linux; Android 14; Google TV) AppleWebKit/537.36 DuyTV/1.0"
    }
    val headers = mutableMapOf<String, String>()
    when {
        url.contains("cdnfastter") || url.contains("khoga") -> {
            headers["Referer"] = "https://khoga1.live/"
            headers["Origin"] = "https://khoga1.live"
        }
        url.contains("livetl") || url.contains("thapcam") -> {
            headers["Referer"] = "https://thapcamtvt1.com/"
            headers["Origin"] = "https://thapcamtvt1.com"
        }
    }
    val dsFactory = com.duytv.app.util.HlsAdBlockEngine.buildAdBlockingDataSourceFactory(
        context = context,
        userAgent = userAgent,
        headers = headers
    )
    val loadErrorPolicy = com.duytv.app.util.HlsAdBlockEngine.FastFailLiveLoadErrorPolicy(isLive = isLive)
    val mediaItemB = MediaItem.Builder().setUri(url)
    val isRawTs = url.contains("/rtp/") || url.contains("video/mp2t") || url.contains("a3iptv.goitoi.co") || url.contains("r2h-token=") || url.substringBefore("?").endsWith(".ts")
    val isDashUrl = !isRawTs && (url.substringBefore("?").endsWith(".mpd", ignoreCase = true) || url.contains("/dash/", ignoreCase = true))
    val isHlsUrl = !isRawTs && !isDashUrl && (
        url.contains(".m3u8", ignoreCase = true) ||
            url.contains("/hls/", ignoreCase = true) ||
            url.contains(".php?", ignoreCase = true) ||
            url.contains("vieon.php", ignoreCase = true) ||
            url.contains("vietanhtv.top", ignoreCase = true)
    )
    if (isRawTs) {
        mediaItemB.setMimeType(MimeTypes.VIDEO_MP2T)
    } else if (url.substringBefore("?").endsWith(".flv")) {
        mediaItemB.setMimeType(MimeTypes.VIDEO_FLV)
    } else if (isDashUrl) {
        mediaItemB.setMimeType(MimeTypes.APPLICATION_MPD)
    } else if (isHlsUrl) {
        mediaItemB.setMimeType(MimeTypes.APPLICATION_M3U8)
    }
    if (isLive) {
        mediaItemB.setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(2500L)
                .setMinOffsetMs(1200L)
                .setMaxOffsetMs(8000L)
                .setMinPlaybackSpeed(0.97f)
                .setMaxPlaybackSpeed(1.04f)
                .build()
        )
    }
    if (!subtitleUrl.isNullOrBlank()) {
        val subPath = subtitleUrl.substringBefore("?").lowercase()
        val subMime = when {
            subtitleUrl.startsWith("data:application/x-subrip", ignoreCase = true) -> MimeTypes.APPLICATION_SUBRIP
            subPath.endsWith(".vtt") -> MimeTypes.TEXT_VTT
            else -> MimeTypes.APPLICATION_SUBRIP
        }
        val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitleUrl))
            .setMimeType(subMime)
            .setLanguage("vi")
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        mediaItemB.setSubtitleConfigurations(listOf(subConfig))
    }
    val builtItem = mediaItemB.build()
    if (isDashUrl && subtitleUrl.isNullOrBlank()) {
        return androidx.media3.exoplayer.dash.DashMediaSource.Factory(dsFactory)
            .setLoadErrorHandlingPolicy(loadErrorPolicy)
            .createMediaSource(builtItem)
    }
    if (isLive && isHlsUrl && subtitleUrl.isNullOrBlank()) {
        val allowChunkless = com.duytv.app.util.HlsAdBlockEngine.isChunklessAllowedForUrl(url)
        return HlsMediaSource.Factory(dsFactory)
            .setAllowChunklessPreparation(allowChunkless)
            .setLoadErrorHandlingPolicy(loadErrorPolicy)
            .createMediaSource(builtItem)
    }
    val extractorsFactory = DefaultExtractorsFactory()
        .setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
            DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
        )
    val msFactory = DefaultMediaSourceFactory(dsFactory, extractorsFactory)
        .setLoadErrorHandlingPolicy(loadErrorPolicy)
    return msFactory.createMediaSource(builtItem)
}

@OptIn(UnstableApi::class)
// [✅ ĐÃ CHUẨN - CẤM SỬA] Bắt buộc giữ nguyên:
// 1. TrackSelector ưu tiên chất lượng cao nhất (Int.MAX_VALUE + setForceHighestSupportedBitrate(true))
// 2. setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT) kết hợp với PlayerView RESIZE_MODE_FILL
//    để co giãn tràn 100% mọi màn hình (16:9, 3:2, 4:3, 20:9, 23:9) không viền đen VÀ không bị cắt mất logo/phụ đề/tỷ số.
private fun createConfiguredExoPlayer(
    context: Context,
    streamUrl: String,
    isLive: Boolean,
    subtitleUrl: String?,
    initialPositionMs: Long
): ExoPlayer {
    val hwProfile = com.duytv.app.util.HardwareOptimizer.getProfile(context)
    val cfg = context.resources.configuration
    val capProfile = com.duytv.app.util.HardwareOptimizer.getCapabilityProfile(
        context = context,
        screenWidthDp = cfg.screenWidthDp.coerceAtLeast(320),
        screenHeightDp = cfg.screenHeightDp.coerceAtLeast(320)
    )
    val loadControl = com.duytv.app.util.HardwareOptimizer.buildLoadControl(context, isLive)
    val renderersFactory = com.duytv.app.util.HardwareOptimizer.buildRenderersFactory(context)
    val trackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(context).apply {
        val paramsBuilder = buildUponParameters()
            .clearVideoSizeConstraints()
            .setAllowVideoMixedMimeTypeAdaptiveness(true)
            .setAllowVideoNonSeamlessAdaptiveness(true)
            .setPreferredVideoMimeTypes(*capProfile.preferredVideoMimeTypes.toTypedArray())
            .setMaxVideoSize(capProfile.maxVideoWidth, capProfile.maxVideoHeight)
            .setMaxVideoBitrate(capProfile.maxVideoBitrate)
            .setForceHighestSupportedBitrate(!hwProfile.isLowRamDevice && !capProfile.isMeteredNetwork)
        if (!hwProfile.isLowRamDevice && !capProfile.isMeteredNetwork) {
            paramsBuilder.setMaxAudioBitrate(Int.MAX_VALUE)
        }
        setParameters(paramsBuilder)
    }
    val audioAttributes = AudioAttributes.Builder()
        .setUsage(C.USAGE_MEDIA)
        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
        .build()
    val mediaSource = buildStreamMediaSource(context, streamUrl, isLive, subtitleUrl)
    return ExoPlayer.Builder(context, renderersFactory)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .setAudioAttributes(audioAttributes, true)
        .setHandleAudioBecomingNoisy(true)
        .setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
        .build()
        .apply {
            setSeekParameters(androidx.media3.exoplayer.SeekParameters.CLOSEST_SYNC)
            setVideoScalingMode(C.VIDEO_SCALING_MODE_SCALE_TO_FIT)
            val afrStrategy = if (AppCacheManager.getPreferredAfrSeamless(context)) {
                C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
            } else {
                C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
            }
            setVideoChangeFrameRateStrategy(afrStrategy)
            setMediaSource(mediaSource)
            prepare()
            if (initialPositionMs > 0) {
                seekTo(initialPositionMs)
            }
            playWhenReady = true
        }
}
