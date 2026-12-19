package com.duytv.duybox.engine

import android.app.Presentation
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong

/**
 * Động Cơ Chiếu Toàn Bộ Giao Diện TV Box 16:9 Lên Tivi (Chuẩn NVIDIA SHIELD & Tivi SHARP AQUOS):
 * 1) Chế độ Live 60fps 1920x1080 (`DuyBoxTvPresentation` qua Smart View / Google Cast Screen / Miracast / USB-C HDMI):
 *    - Tự động bung toàn màn hình Tivi 16:9 (213/320 dpi chuẩn Android TV), triệt tiêu 100% viền đen 2 bên trên Z Flip5 / điện thoại dọc.
 *    - Tích hợp sẵn đầu phát Video HLS/MP4 16:9 ngay trong Presentation + thanh OSD Kênh/Phim kiểu SHIELD/SHARP để không bao giờ
 *      làm văng kết nối Cast Screen / Smart View.
 * 2) Chế độ Zero-App Wi-Fi (`GET :8899/tvbox-screen.jpg` -> CastV2 :8009 `CC1AD845`):
 *    - Chiếu ngay giao diện TV Box 16:9 (5 Tab, Số kênh 01..31, Kho Phim kèm Poster thật, Con trỏ Neon của Remote Bluetooth)
 *      lên bất kỳ Tivi SHARP / SHIELD TV nào cùng Wi-Fi mà KHÔNG cần cài app trên TV và KHÔNG cần mở Smart View!
 */
// [VERIFIED-GOLDEN: full-16x9-tvbox-screen-projection-engine | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
object DuyBoxTvPresentationEngine {

    data class DashboardCardItem(
        val badge: String,
        val title: String,
        val subtitle: String,
        val posterUrl: String = "",
        val accentArgb: Int = 0xFF1D4ED8.toInt(),
        val streamUrl: String = "",
        val actionCommand: String = "",
        val movieSlug: String = "",
        val movieSource: String = "KKPhim",
        val isSeries: Boolean = false
    )

    data class TvDashboardSnapshot(
        val tvName: String = "Tivi Phòng Khách",
        val remoteLabel: String = "Remote Bluetooth · Giọng nói 'Lâm ơi'",
        val clockStr: String = "12:00",
        val timerBadge: String = "",
        val activeTabIdx: Int = 0,
        val tabLabels: List<String> = listOf("🏠 Trang chủ", "📡 Truyền hình", "🎬 Kho Phim", "⊞ Ứng dụng", "🎮 Điều khiển"),
        val filterLabels: List<String> = emptyList(),
        val selectedFilterIdx: Int = 0,
        val cards: List<DashboardCardItem> = emptyList(),
        val cursor: BluetoothRemoteEngine.TvCursorState = BluetoothRemoteEngine.TvCursorState(cursorVisible = true),
        val digitBuffer: String = "",
        val digitPreviewTitle: String = "",
        val voiceHudBanner: String = "",
        val statusBanner: String = "Sẵn sàng điều khiển bằng Giọng nói 'Lâm ơi' (kể cả tắt màn hình) & Remote Bluetooth"
    )

    data class EmbeddedTvStream(
        val title: String,
        val subtitle: String,
        val playUrl: String
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seqCounter = AtomicLong(1L)
    private val stateVersion = AtomicLong(1L)
    private val lastMediaCastMs = AtomicLong(0L)
    private val lastAutoBootIpMap = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val roomSnapshotsByIp = java.util.concurrent.ConcurrentHashMap<String, TvDashboardSnapshot>()
    private val roomVersionsByIp = java.util.concurrent.ConcurrentHashMap<String, AtomicLong>()
    private val roomDebounceJobsByIp = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val renderLock = Any()
    private var reusableRgb565Bitmap: Bitmap? = null

    private val _snapshotFlow = MutableStateFlow(TvDashboardSnapshot())
    val snapshotFlow: StateFlow<TvDashboardSnapshot> = _snapshotFlow.asStateFlow()

    private val _voiceHudFlow = MutableStateFlow("")
    val voiceHudFlow: StateFlow<String> = _voiceHudFlow.asStateFlow()

    @Volatile private var activePresentationRef: WeakReference<Presentation>? = null
    @Volatile private var activePresentationDisplayId: Int = -1
    @Volatile private var debounceCastJob: Job? = null
    @Volatile private var voiceHudClearJob: Job? = null

    private val _isPresentationMountedFlow = MutableStateFlow(false)
    val isPresentationMountedFlow: StateFlow<Boolean> = _isPresentationMountedFlow.asStateFlow()

    private val _isZeroAppMenuProjectedFlow = MutableStateFlow(false)
    val isZeroAppMenuProjectedFlow: StateFlow<Boolean> = _isZeroAppMenuProjectedFlow.asStateFlow()

    private val _embeddedTvStreamFlow = MutableStateFlow<EmbeddedTvStream?>(null)
    val embeddedTvStreamFlow: StateFlow<EmbeddedTvStream?> = _embeddedTvStreamFlow.asStateFlow()

    private val _oledBlackoutRemoteModeFlow = MutableStateFlow(false)
    val oledBlackoutRemoteModeFlow: StateFlow<Boolean> = _oledBlackoutRemoteModeFlow.asStateFlow()

    fun setOledBlackoutRemoteMode(activity: ComponentActivity, enabled: Boolean) {
        _oledBlackoutRemoteModeFlow.value = enabled
        try {
            val lp = activity.window.attributes
            lp.screenBrightness = if (enabled) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            activity.window.attributes = lp
        } catch (_: Exception) {}
    }

    fun markVideoPlaybackStartedOnCastV2() {
        lastMediaCastMs.set(System.currentTimeMillis())
        debounceCastJob?.cancel()
        _isZeroAppMenuProjectedFlow.value = false
    }

    /**
     * Khóa an toàn chống bắn đè màn hình Home 16:9 khi Tivi đang phát hoặc đang nạp (BUFFERING) Kênh/Phim/YouTube.
     */
    internal fun shouldAutoProjectBootHomeToTv(
        playerState: String,
        activeAppId: String,
        activeContentId: String,
        elapsedSinceLastMediaCastMs: Long
    ): Boolean {
        if (elapsedSinceLastMediaCastMs in 0L..12_000L) return false
        val st = playerState.trim().uppercase(Locale.ROOT)
        if (st in setOf("PLAYING", "BUFFERING", "LOADING")) return false
        if (st == "PAUSED" && !activeContentId.contains("/tvbox-screen.jpg")) return false
        if (activeAppId.equals(GoogleCastV2Client.APP_YOUTUBE, ignoreCase = true)) return false
        return true
    }

    fun publishVoiceHudToTv(context: Context, hudText: String, autoClearMs: Long = 0L) {
        val clean = hudText.trim()
        _voiceHudFlow.value = clean
        _snapshotFlow.value = _snapshotFlow.value.copy(
            voiceHudBanner = clean,
            clockStr = nowClockStr()
        )
        stateVersion.incrementAndGet()
        voiceHudClearJob?.cancel()
        if (autoClearMs > 0L && clean.isNotEmpty()) {
            val appCtx = context.applicationContext
            voiceHudClearJob = scope.launch {
                delay(autoClearMs)
                _voiceHudFlow.value = ""
                _snapshotFlow.value = _snapshotFlow.value.copy(voiceHudBanner = "")
                stateVersion.incrementAndGet()
                if (_isZeroAppMenuProjectedFlow.value && !_isPresentationMountedFlow.value) {
                    scheduleDebouncedZeroAppRefresh(appCtx)
                }
            }
        }
    }

    private fun resolveSeasonalHeaderBadge(): Pair<String, IntArray> {
        val cal = java.util.Calendar.getInstance()
        val month = cal.get(java.util.Calendar.MONTH) + 1 // 1..12
        return when (month) {
            1, 2 -> "🌸 MÙA XUÂN · CINEMA GLASS" to intArrayOf(0xFF1E1028.toInt(), 0xFF172554.toInt(), 0xFF060B16.toInt())
            3, 4, 5 -> "🌿 XUÂN HÈ · CINEMA GLASS" to intArrayOf(0xFF072227.toInt(), 0xFF0F172A.toInt(), 0xFF060B16.toInt())
            6, 7, 8 -> "☀️ MÙA HẠ · CINEMA GLASS" to intArrayOf(0xFF082F49.toInt(), 0xFF0F172A.toInt(), 0xFF060B16.toInt())
            9, 10 -> "🍂 MÙA THU · CINEMA GLASS" to intArrayOf(0xFF271709.toInt(), 0xFF0F172A.toInt(), 0xFF060B16.toInt())
            else -> "❄️ MÙA ĐÔNG · CINEMA GLASS" to intArrayOf(0xFF0B1D3A.toInt(), 0xFF111827.toInt(), 0xFF050811.toInt())
        }
    }

    private fun nowClockStr(): String =
        SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") }.format(Date())

    private fun nowDateStr(): String =
        SimpleDateFormat("dd/MM/yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") }.format(Date())

    fun playStreamInsidePresentation(context: Context, title: String, subtitle: String, rawStreamUrl: String): Boolean {
        if (!_isPresentationMountedFlow.value) return false
        ZeroAppTvCasterEngine.ensureServerRunning(context)
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)
        val finalUrl = if (phoneIp != null &&
            (rawStreamUrl.contains(".m3u8", true) || rawStreamUrl.startsWith("http://", true)) &&
            ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(rawStreamUrl)
        ) {
            ZeroAppTvCasterEngine.buildProxyUrl(phoneIp, rawStreamUrl)
        } else {
            rawStreamUrl
        }
        _embeddedTvStreamFlow.value = EmbeddedTvStream(title = title, subtitle = subtitle, playUrl = finalUrl)
        return true
    }

    fun closeEmbeddedPresentationPlayer(): Boolean {
        val had = _embeddedTvStreamFlow.value != null
        _embeddedTvStreamFlow.value = null
        return had
    }

    fun updateDashboardSnapshot(
        context: Context,
        snapshot: TvDashboardSnapshot,
        triggerZeroAppRefresh: Boolean = false,
        explicitTargetIp: String? = null
    ) {
        val withHud = if (snapshot.voiceHudBanner.isNotBlank()) snapshot else snapshot.copy(voiceHudBanner = _voiceHudFlow.value)
        val cleanIp = explicitTargetIp?.trim().orEmpty().ifEmpty { WirelessTvCastEngine.getActiveTargetIp(context) }
        val primaryIp = WirelessTvCastEngine.getActiveTargetIp(context)
        if (cleanIp != WirelessTvCastEngine.LOCAL_HOST_IP && cleanIp.isNotBlank()) {
            roomSnapshotsByIp[cleanIp] = withHud
            roomVersionsByIp.getOrPut(cleanIp) { AtomicLong(1L) }.incrementAndGet()
        }
        if (cleanIp == primaryIp || explicitTargetIp == null) {
            _snapshotFlow.value = withHud
            stateVersion.incrementAndGet()
        }
        if (triggerZeroAppRefresh && !_isPresentationMountedFlow.value) {
            scheduleDebouncedZeroAppRefresh(context, cleanIp)
        }
    }

    /**
     * Bộ điều hướng & dựng giao diện TV Box 16:9 Headless 100% chạy ngay trong Service (kể cả khi TẮT MÀN HÌNH điện thoại!):
     * - Tự động hiện giao diện Home 16:9 lên Tivi ngay khi mới kết nối (nếu Tivi đang rảnh/chờ).
     * - Khi gọi "Lâm ơi về trang chủ", "Lâm ơi mở kho phim", "Lâm ơi mở phim chiếu rạp", "Lâm ơi tìm phim ...":
     *   tự tải danh sách phim + nạp 8 poster RGB_565 rồi chiếu thẳng trang 16:9 lên màn hình Tivi!
     */
    suspend fun autoProjectBootHomeIfTvIdle(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val ip = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP || ip.isBlank() || _isPresentationMountedFlow.value) return@withContext
        val now = System.currentTimeMillis()
        val lastAuto = lastAutoBootIpMap[ip] ?: 0L
        if (now - lastAuto < 45_000L) return@withContext

        // Nếu Tivi CÓ cài DuyTV (:8888): tự đánh thức thẳng giao diện DuyTV 4K gốc 60fps trên Tivi!
        if (!WirelessTvCastEngine.shouldBypass8888AndScheduleReprobe(ip)) {
            val (ok8888, _) = WirelessTvCastEngine.openAppOnActiveTv(appCtx, "duytv", "DuyTV 4K")
            if (ok8888) {
                lastAutoBootIpMap[ip] = now
                return@withContext
            }
        }

        val live = GoogleCastV2Client.queryLiveStatusViaCastV2(ip) ?: return@withContext
        val canAutoShow = shouldAutoProjectBootHomeToTv(
            playerState = live.playerState,
            activeAppId = live.activeAppId,
            activeContentId = live.contentId,
            elapsedSinceLastMediaCastMs = (now - lastMediaCastMs.get()).coerceAtLeast(0L)
        )
        if (!canAutoShow) return@withContext
        lastAutoBootIpMap[ip] = now
        navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = true)
    }

    suspend fun navigateHeadlessToHomeAndProject(
        context: Context,
        silentIfBusy: Boolean = false,
        explicitTargetIp: String? = null
    ): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val targetIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
            val tvName = if (targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) {
                WirelessTvCastEngine.getActiveTargetName(appCtx)
            } else {
                BluetoothRemoteEngine.lockedRoomsFlow.value.firstOrNull { it.tvIp == targetIp }?.tvName
                    ?: WirelessTvCastEngine.friendlyTvName(targetIp, targetIp)
            }
            val lockedRemoteLabel = BluetoothRemoteEngine.lockedRoomsFlow.value
                .firstOrNull { it.tvIp == targetIp }?.lockedRemoteName?.takeIf { it.isNotBlank() }
                ?.let { "🔒 $it" } ?: "Remote BT · Giọng nói 'Lâm ơi'"
            val channels = YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
            val cards = channels.take(18).mapIndexed { idx, ch ->
                val isHtv = ch.title.contains("HTV", true) || ch.title.contains("THVL", true)
                DashboardCardItem(
                    badge = "%s KÊNH #%02d".format(if (isHtv) "🟢" else "🔴", idx + 1),
                    title = ch.title,
                    subtitle = ch.group,
                    accentArgb = if (ch.title.contains("VTV3", true)) 0xFF1D4ED8.toInt() else if (isHtv) 0xFF047857.toInt() else 0xFFB91C1C.toInt(),
                    streamUrl = ch.streamUrl,
                    actionCommand = ch.command
                )
            }
            val newSnap = _snapshotFlow.value.copy(
                tvName = tvName,
                remoteLabel = lockedRemoteLabel,
                clockStr = nowClockStr(),
                activeTabIdx = 0,
                filterLabels = listOf("🔴 Truyền Hình HD", "🎬 Kho Phim 4K", "▶️ YouTube TV", "⚽ Bóng Đá"),
                selectedFilterIdx = 0,
                cards = cards,
                cursor = BluetoothRemoteEngine.TvCursorState(zone = BluetoothRemoteEngine.ZONE_CONTENT, contentIndex = 0, cursorVisible = true),
                voiceHudBanner = _voiceHudFlow.value
            )
            updateDashboardSnapshot(appCtx, newSnap, triggerZeroAppRefresh = false, explicitTargetIp = targetIp)
            if (_isPresentationMountedFlow.value && targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) {
                true to "📺 Đã mở màn hình DUYTV Cinema Glass 120fps trên $tvName!"
            } else {
                if (!WirelessTvCastEngine.shouldBypass8888AndScheduleReprobe(targetIp)) {
                    val (ok8888, msg8888) = WirelessTvCastEngine.openAppOnActiveTv(appCtx, "duytv", "DuyTV 4K", explicitTargetIp = targetIp, explicitTargetName = tvName)
                    if (ok8888) return@withContext true to msg8888
                }
                if (silentIfBusy && (System.currentTimeMillis() - lastMediaCastMs.get()) in 0L..12_000L) {
                    false to ""
                } else {
                    projectDashboardToWifiTvNow(appCtx, explicitTargetIp = targetIp, explicitTargetName = tvName)
                }
            }
        }

    suspend fun navigateHeadlessToLiveTvAndProject(
        context: Context,
        explicitTargetIp: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val targetIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val tvName = BluetoothRemoteEngine.lockedRoomsFlow.value.firstOrNull { it.tvIp == targetIp }?.tvName
            ?: if (targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) WirelessTvCastEngine.getActiveTargetName(appCtx)
            else WirelessTvCastEngine.friendlyTvName(targetIp, targetIp)
        val lockedRemoteLabel = BluetoothRemoteEngine.lockedRoomsFlow.value
            .firstOrNull { it.tvIp == targetIp }?.lockedRemoteName?.takeIf { it.isNotBlank() }
            ?.let { "🔒 $it" } ?: "Remote BT · Phím 0-9"
        val channels = YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
        val cards = channels.mapIndexed { idx, ch ->
            val accent = when {
                ch.group.contains("SCTV", true) -> 0xFF6B21A8.toInt()
                ch.group.contains("HTV", true) || ch.group.contains("THVL", true) -> 0xFF047857.toInt()
                else -> 0xFFB91C1C.toInt()
            }
            DashboardCardItem(
                badge = "#%02d · %s".format(idx + 1, ch.group.take(10)),
                title = ch.title,
                subtitle = "Truyền hình trực tiếp HD",
                accentArgb = accent,
                streamUrl = ch.streamUrl,
                actionCommand = ch.command
            )
        }
        val newSnap = _snapshotFlow.value.copy(
            tvName = tvName,
            remoteLabel = lockedRemoteLabel,
            clockStr = nowClockStr(),
            activeTabIdx = 1,
            filterLabels = listOf("Tất cả", "VTV", "SCTV", "HTV & THVL", "Đài Tỉnh"),
            selectedFilterIdx = 0,
            cards = cards,
            cursor = BluetoothRemoteEngine.TvCursorState(zone = BluetoothRemoteEngine.ZONE_CONTENT, contentIndex = 0, cursorVisible = true),
            voiceHudBanner = _voiceHudFlow.value
        )
        updateDashboardSnapshot(appCtx, newSnap, triggerZeroAppRefresh = false, explicitTargetIp = targetIp)
        if (_isPresentationMountedFlow.value && targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) {
            true to "📡 Đã hiện Danh sách ${channels.size} kênh truyền hình lên $tvName!"
        } else {
            projectDashboardToWifiTvNow(appCtx, explicitTargetIp = targetIp, explicitTargetName = tvName)
        }
    }

    suspend fun navigateHeadlessToMoviesAndProject(
        context: Context,
        category: DuyBoxMovieCatalogEngine.MovieCategory,
        searchQuery: String = "",
        explicitTargetIp: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val targetIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val tvName = BluetoothRemoteEngine.lockedRoomsFlow.value.firstOrNull { it.tvIp == targetIp }?.tvName
            ?: if (targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) WirelessTvCastEngine.getActiveTargetName(appCtx)
            else WirelessTvCastEngine.friendlyTvName(targetIp, targetIp)
        val lockedRemoteLabel = BluetoothRemoteEngine.lockedRoomsFlow.value
            .firstOrNull { it.tvIp == targetIp }?.lockedRemoteName?.takeIf { it.isNotBlank() }
            ?.let { "🔒 $it" } ?: "Remote BT · Giọng nói"
        val movies = if (searchQuery.isNotBlank()) {
            DuyBoxMovieCatalogEngine.searchMovies(searchQuery)
        } else {
            DuyBoxMovieCatalogEngine.fetchMoviesByCategory(category)
        }
        DuyBoxMovieCatalogEngine.preloadTopPostersForTv(movies, limit = 8)
        val cats = DuyBoxMovieCatalogEngine.MovieCategory.entries
        val cards = movies.map { m ->
            DashboardCardItem(
                badge = m.episodeBadge.ifBlank { m.quality.ifBlank { "FHD" } },
                title = m.title,
                subtitle = m.metaBadge().ifBlank { if (m.isSeries) "Phim bộ" else "Phim lẻ" },
                posterUrl = m.posterUrl,
                accentArgb = 0xFFB45309.toInt(),
                actionCommand = "mở phim ${m.title}",
                movieSlug = m.slug,
                movieSource = m.source,
                isSeries = m.isSeries
            )
        }
        val hud = if (searchQuery.isNotBlank()) {
            "🎬 Tìm thấy ${movies.size} phim cho \"$searchQuery\" trên $tvName"
        } else {
            "🎬 Đang mở ${category.label} (${movies.size} phim) trên $tvName"
        }
        _voiceHudFlow.value = hud
        val newSnap = _snapshotFlow.value.copy(
            tvName = tvName,
            remoteLabel = lockedRemoteLabel,
            clockStr = nowClockStr(),
            activeTabIdx = 2,
            filterLabels = cats.map { it.label },
            selectedFilterIdx = cats.indexOf(category).coerceAtLeast(0),
            cards = cards,
            cursor = BluetoothRemoteEngine.TvCursorState(zone = BluetoothRemoteEngine.ZONE_CONTENT, contentIndex = 0, cursorVisible = true),
            voiceHudBanner = hud
        )
        updateDashboardSnapshot(appCtx, newSnap, triggerZeroAppRefresh = false, explicitTargetIp = targetIp)
        if (_isPresentationMountedFlow.value && targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) {
            true to hud
        } else {
            projectDashboardToWifiTvNow(appCtx, explicitTargetIp = targetIp, explicitTargetName = tvName)
        }
    }

    /**
     * Điều hướng D-Pad / OK / Số kênh 0-9 độc lập cho Tivi Phụ (TV #2, #3, #4) khi Remote Bluetooth khóa riêng bấm phím!
     */
    suspend fun handleSecondaryRoomRemoteIntent(
        context: Context,
        roomTvIp: String,
        roomTvName: String,
        intent: BluetoothRemoteEngine.RemoteKeyIntent
    ): String = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val snap = roomSnapshotsByIp[roomTvIp] ?: run {
            navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = roomTvIp)
            roomSnapshotsByIp[roomTvIp] ?: _snapshotFlow.value
        }
        when (intent) {
            is BluetoothRemoteEngine.RemoteKeyIntent.Navigate -> {
                val nextCur = BluetoothRemoteEngine.stepCursorForTv(
                    tvIp = roomTvIp,
                    isPrimaryTv = false,
                    dir = intent.dir,
                    topNavCount = 3,
                    filterCount = snap.filterLabels.size,
                    contentCount = snap.cards.size.coerceAtLeast(1),
                    gridColumns = 4
                )
                val updated = snap.copy(cursor = nextCur, clockStr = nowClockStr())
                updateDashboardSnapshot(appCtx, updated, triggerZeroAppRefresh = true, explicitTargetIp = roomTvIp)
                if (nextCur.zone == BluetoothRemoteEngine.ZONE_TOP_NAV) {
                    when (nextCur.topNavIndex) {
                        0 -> navigateHeadlessToHomeAndProject(appCtx, explicitTargetIp = roomTvIp)
                        1 -> navigateHeadlessToLiveTvAndProject(appCtx, explicitTargetIp = roomTvIp)
                        2 -> navigateHeadlessToMoviesAndProject(appCtx, DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW, explicitTargetIp = roomTvIp)
                    }
                }
                "🎮 [$roomTvName] Di chuyển con trỏ #${nextCur.contentIndex + 1}"
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.ConfirmShort -> {
                val pendingCh = BluetoothRemoteEngine.consumeDigitBufferForTv(roomTvIp)
                if (pendingCh > 0) {
                    val ch = YouTubeAndLiveTvCatalogEngine.findChannelByNumber(pendingCh)
                    val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(
                        context = appCtx,
                        command = ch?.command ?: "mở kênh $pendingCh",
                        directFallbackStreamUrl = ch?.streamUrl,
                        directFallbackTitle = ch?.title,
                        explicitTargetIp = roomTvIp,
                        explicitTargetName = roomTvName
                    )
                    return@withContext msg
                }
                val cur = snap.cursor
                if (cur.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW && snap.activeTabIdx == 2) {
                    val cat = DuyBoxMovieCatalogEngine.MovieCategory.entries.getOrNull(cur.filterIndex)
                        ?: DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW
                    return@withContext navigateHeadlessToMoviesAndProject(appCtx, cat, explicitTargetIp = roomTvIp).second
                }
                val card = snap.cards.getOrNull(cur.contentIndex) ?: return@withContext "⚠️ [$roomTvName] Chưa có mục chọn"
                if (card.streamUrl.isNotBlank()) {
                    WirelessTvCastEngine.castVideoUrlToActiveTv(
                        context = appCtx,
                        mediaUrl = card.streamUrl,
                        title = card.title,
                        usePhoneProxy = true,
                        isLiveStreamHint = true,
                        explicitTargetIp = roomTvIp,
                        explicitTargetName = roomTvName
                    ).second
                } else if (card.actionCommand.isNotBlank()) {
                    WirelessTvCastEngine.sendCommandToActiveTv(
                        context = appCtx,
                        command = card.actionCommand,
                        explicitTargetIp = roomTvIp,
                        explicitTargetName = roomTvName
                    ).second
                } else "📺 [$roomTvName] ${card.title}"
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.ChannelDigit -> {
                val buf = BluetoothRemoteEngine.appendDigitForTv(roomTvIp, intent.digit)
                val preview = buf.toIntOrNull()?.let { YouTubeAndLiveTvCatalogEngine.findChannelByNumber(it)?.title }.orEmpty()
                val updated = snap.copy(digitBuffer = buf, digitPreviewTitle = preview)
                updateDashboardSnapshot(appCtx, updated, triggerZeroAppRefresh = true, explicitTargetIp = roomTvIp)
                scope.launch {
                    delay(1250L)
                    val num = BluetoothRemoteEngine.consumeDigitBufferForTv(roomTvIp)
                    if (num > 0) {
                        val ch = YouTubeAndLiveTvCatalogEngine.findChannelByNumber(num)
                        WirelessTvCastEngine.sendCommandToActiveTv(
                            context = appCtx,
                            command = ch?.command ?: "mở kênh $num",
                            directFallbackStreamUrl = ch?.streamUrl,
                            directFallbackTitle = ch?.title,
                            explicitTargetIp = roomTvIp,
                            explicitTargetName = roomTvName
                        )
                    }
                }
                "🔢 [$roomTvName] Bấm kênh #$buf ${preview.takeIf { it.isNotBlank() }?.let { "($it)" }.orEmpty()}"
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand -> {
                if (intent.command.isBlank()) ""
                else WirelessTvCastEngine.sendCommandToActiveTv(
                    context = appCtx,
                    command = intent.command,
                    explicitTargetIp = roomTvIp,
                    explicitTargetName = roomTvName
                ).second
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.ToggleMute -> {
                GoogleCastV2Client.adjustOrSetVolumeViaCastV2(roomTvIp, mute = true)
                "🔇 Đã bật/tắt tiếng $roomTvName"
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.Back,
            is BluetoothRemoteEngine.RemoteKeyIntent.ToggleTvProjectionMenu -> {
                navigateHeadlessToHomeAndProject(appCtx, explicitTargetIp = roomTvIp).second
            }
            else -> ""
        }
    }

    fun currentStateVersion(): Long = stateVersion.get()

    fun exportDashboardJson(
        clientKnownVersion: Long = -1L,
        phoneBaseUrl: String = "",
        targetTvIp: String = ""
    ): String {
        val cleanIp = targetTvIp.trim()
        val ver = if (cleanIp.isNotEmpty() && roomVersionsByIp.containsKey(cleanIp)) {
            roomVersionsByIp[cleanIp]!!.get()
        } else {
            stateVersion.get()
        }
        if (clientKnownVersion == ver) {
            return """{"v":$ver,"unchanged":true}"""
        }
        val s = if (cleanIp.isNotEmpty()) (roomSnapshotsByIp[cleanIp] ?: _snapshotFlow.value) else _snapshotFlow.value
        val cardsArr = JSONArray()
        for (c in s.cards.take(36)) {
            val proxiedStream = if (c.streamUrl.isNotBlank() && phoneBaseUrl.isNotBlank() &&
                ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(c.streamUrl)
            ) {
                ZeroAppTvCasterEngine.buildProxyUrl(
                    phoneIp = phoneBaseUrl.removePrefix("http://").substringBefore(":"),
                    upstreamUrl = c.streamUrl
                )
            } else c.streamUrl
            cardsArr.put(
                JSONObject()
                    .put("badge", c.badge)
                    .put("title", c.title)
                    .put("subtitle", c.subtitle)
                    .put("posterUrl", c.posterUrl)
                    .put("streamUrl", proxiedStream)
                    .put("actionCommand", c.actionCommand)
                    .put("movieSlug", c.movieSlug)
                    .put("movieSource", c.movieSource)
                    .put("isSeries", c.isSeries)
            )
        }
        return JSONObject()
            .put("v", ver)
            .put("unchanged", false)
            .put("tvName", s.tvName)
            .put("remoteLabel", s.remoteLabel)
            .put("clockStr", s.clockStr)
            .put("timerBadge", s.timerBadge)
            .put("activeTabIdx", s.activeTabIdx)
            .put("tabLabels", JSONArray(s.tabLabels))
            .put("filterLabels", JSONArray(s.filterLabels))
            .put("selectedFilterIdx", s.selectedFilterIdx)
            .put("focusedCardIdx", s.cursor.contentIndex)
            .put("digitBuffer", s.digitBuffer)
            .put("digitPreviewTitle", s.digitPreviewTitle)
            .put("voiceHud", s.voiceHudBanner)
            .put("statusBanner", s.statusBanner)
            .put("cards", cardsArr)
            .toString()
    }

    private fun scheduleDebouncedZeroAppRefresh(context: Context, targetTvIp: String = "") {
        val appCtx = context.applicationContext
        val ip = targetTvIp.trim().ifEmpty { WirelessTvCastEngine.getActiveTargetIp(appCtx) }
        if (ip.isEmpty() || ip == WirelessTvCastEngine.LOCAL_HOST_IP) return
        roomDebounceJobsByIp[ip]?.cancel()
        val job = scope.launch {
            delay(320L)
            if (!_isPresentationMountedFlow.value) {
                pushDashboardFrameToWifiTv(appCtx, ip)
            }
        }
        roomDebounceJobsByIp[ip] = job
        debounceCastJob = job
    }

    suspend fun projectDashboardToWifiTvNow(
        context: Context,
        explicitTargetIp: String? = null,
        explicitTargetName: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(context)
        val tvName = explicitTargetName?.trim()?.takeIf { it.isNotBlank() }
            ?: if (ip == WirelessTvCastEngine.getActiveTargetIp(context)) WirelessTvCastEngine.getActiveTargetName(context)
            else WirelessTvCastEngine.friendlyTvName(ip, ip)
        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP || ip.isBlank()) {
            return@withContext false to "⚠️ Hãy chọn Tivi Wi-Fi (SHIELD TV / Tivi SHARP) trước khi chiếu giao diện lên Tivi!"
        }
        ZeroAppTvCasterEngine.ensureServerRunning(context)
        if (!roomSnapshotsByIp.containsKey(ip)) {
            roomSnapshotsByIp[ip] = _snapshotFlow.value.copy(tvName = tvName)
        }
        val ok = pushDashboardFrameToWifiTv(context, ip, tvName)
        if (ok) {
            if (ip == WirelessTvCastEngine.getActiveTargetIp(context)) {
                _isZeroAppMenuProjectedFlow.value = true
            }
            true to "📺 Đã truyền nguyên màn hình DUYTV Cinema Glass 16:9 lên $tvName!"
        } else {
            false to "⚠️ Chưa chiếu được lên $tvName — kiểm tra Tivi đã bật cùng mạng Wi-Fi chưa"
        }
    }

    private suspend fun pushDashboardFrameToWifiTv(
        context: Context,
        targetIp: String,
        targetTvName: String = "DuyTV Cinema Glass"
    ): Boolean {
        if (targetIp == WirelessTvCastEngine.LOCAL_HOST_IP || targetIp.isBlank()) return false
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) ?: return false
        val seq = seqCounter.incrementAndGet()
        val imgUrl = "http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/tvbox-screen.jpg?tv=$targetIp&v=$seq"
        ZeroAppTvCasterEngine.updateWebReceiverMedia(imgUrl, isPhoto = true, title = "DUYTV Cinema Glass ($targetTvName)", targetTvIp = targetIp)
        return GoogleCastV2Client.castMediaViaDefaultReceiver(
            hostIp = targetIp,
            mediaUrl = imgUrl,
            title = "DUYTV Cinema Glass · $targetTvName",
            explicitMimeType = "image/jpeg",
            isLiveStream = false
        )
    }

    /**
     * Tự động gắn `DuyBoxNative16x9Presentation` 1920x1080 60fps ngay khi phát hiện màn hình phụ
     * (Smart View, Google Cast Screen, Miracast, hoặc cáp USB-C HDMI), loại trừ display hiện tại của Activity (an toàn Samsung DeX).
     */
    fun syncExternalPresentation(
        activity: ComponentActivity,
        content: @Composable () -> Unit
    ): Boolean {
        val dm = activity.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
        val myDisplayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try { activity.display?.displayId ?: Display.DEFAULT_DISPLAY } catch (_: Exception) { Display.DEFAULT_DISPLAY }
        } else {
            @Suppress("DEPRECATION")
            activity.windowManager.defaultDisplay?.displayId ?: Display.DEFAULT_DISPLAY
        }

        val targetDisplay = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.displayId != myDisplayId && it.state != Display.STATE_OFF }
            ?: dm.displays.firstOrNull { d ->
                val isPublic = (d.flags and Display.FLAG_PRIVATE) == 0
                d.displayId != Display.DEFAULT_DISPLAY && d.displayId != myDisplayId && d.state != Display.STATE_OFF && isPublic
            }

        if (targetDisplay == null) {
            dismissPresentation()
            return false
        }

        if (activePresentationRef?.get()?.isShowing == true && activePresentationDisplayId == targetDisplay.displayId) {
            _isPresentationMountedFlow.value = true
            return true
        }

        dismissPresentation()
        return try {
            val mode = targetDisplay.mode
            val w = mode?.physicalWidth ?: 1920
            val h = mode?.physicalHeight ?: 1080
            val tvDpi = UniversalDisplayEngine.computeOptimalTvDensityDpi(w, h)
            val dispCtx = activity.createDisplayContext(targetDisplay)
            val tvCfg = Configuration(dispCtx.resources.configuration).apply {
                densityDpi = tvDpi
                orientation = Configuration.ORIENTATION_LANDSCAPE
            }
            val configuredTvCtx = dispCtx.createConfigurationContext(tvCfg)
            val pres = DuyBoxNative16x9Presentation(activity, configuredTvCtx, targetDisplay, content)
            pres.show()
            activePresentationRef = WeakReference(pres)
            activePresentationDisplayId = targetDisplay.displayId
            _isPresentationMountedFlow.value = true
            _isZeroAppMenuProjectedFlow.value = false
            true
        } catch (_: Exception) {
            _isPresentationMountedFlow.value = false
            false
        }
    }

    fun dismissPresentation() {
        try { activePresentationRef?.get()?.dismiss() } catch (_: Exception) {}
        activePresentationRef = null
        activePresentationDisplayId = -1
        _isPresentationMountedFlow.value = false
        _embeddedTvStreamFlow.value = null
    }

    private class DuyBoxNative16x9Presentation(
        private val hostActivity: ComponentActivity,
        private val tvConfiguredContext: Context,
        outerDisplay: Display,
        private val composableContent: @Composable () -> Unit
    ) : Presentation(tvConfiguredContext, outerDisplay) {

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            UniversalDisplayEngine.enableMax120HzRefreshRate(window, display)
            window?.addFlags(
                WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
            )
            val decor = window?.decorView
            if (decor != null) {
                decor.setViewTreeLifecycleOwner(hostActivity)
                decor.setViewTreeViewModelStoreOwner(hostActivity)
                decor.setViewTreeSavedStateRegistryOwner(hostActivity)
                decor.setViewTreeOnBackPressedDispatcherOwner(hostActivity)
            }
            val composeView = ComposeView(tvConfiguredContext).apply {
                setContent {
                    CompositionLocalProvider(
                        LocalActivityResultRegistryOwner provides hostActivity,
                        LocalOnBackPressedDispatcherOwner provides hostActivity
                    ) {
                        Box(modifier = Modifier.fillMaxSize().background(Color(0xFF060A12))) {
                            composableContent()
                            val playing by embeddedTvStreamFlow.collectAsState()
                            val liveHud by voiceHudFlow.collectAsState()
                            val stream = playing
                            if (stream != null) {
                                Embedded16x9TvVideoOverlay(
                                    stream = stream,
                                    onClosePlayer = { closeEmbeddedPresentationPlayer() }
                                )
                            }
                            if (liveHud.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .padding(top = 18.dp)
                                        .clip(RoundedCornerShape(999.dp))
                                        .background(Color(0xEE042F2E))
                                        .border(2.dp, Color(0xFF2DD4BF), RoundedCornerShape(999.dp))
                                        .padding(horizontal = 22.dp, vertical = 10.dp)
                                ) {
                                    Text(
                                        text = liveHud,
                                        color = Color.White,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Black,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
            setContentView(composeView)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            return (hostActivity as android.app.Activity).dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
        }
    }

    // ==================== BỘ VẼ CANVAS 16:9 HD (1280x720) SIÊU TỐC (<15ms) CHO TIVI ZERO-APP :8009 ====================

    fun renderZeroAppDashboardJpegForTv(targetTvIp: String): ByteArray {
        val cleanIp = targetTvIp.trim()
        val snap = if (cleanIp.isNotEmpty()) (roomSnapshotsByIp[cleanIp] ?: _snapshotFlow.value) else _snapshotFlow.value
        return renderZeroAppDashboardJpeg(snap)
    }

    fun renderZeroAppDashboardJpeg(snapshot: TvDashboardSnapshot = _snapshotFlow.value): ByteArray = synchronized(renderLock) {
        val width = 1280
        val height = 720
        val bmp = reusableRgb565Bitmap?.takeIf { !it.isRecycled && it.width == width && it.height == height }
            ?: Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565).also { reusableRgb565Bitmap = it }
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }

        val (seasonBadge, seasonColors) = resolveSeasonalHeaderBadge()
        val cards = snapshot.cards
        val focusedIdx = snapshot.cursor.contentIndex.coerceIn(0, (cards.size - 1).coerceAtLeast(0))
        val heroCard = cards.getOrNull(focusedIdx) ?: cards.firstOrNull()

        // 1. Nền DUYTV Cinema-Glass Theo Mùa (y hệt DuyLauncher trên Tivi & SHIELD TV!)
        paint.shader = LinearGradient(
            0f, 0f, width.toFloat(), height.toFloat(),
            seasonColors,
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        // Hào quang Ambient Spotlight bên trái giống hệt DuyLauncher Cinema Glass
        paint.shader = LinearGradient(
            0f, 0f, width * 0.65f, height * 0.55f,
            (heroCard?.accentArgb ?: 0xFF1D4ED8.toInt()) and 0x55FFFFFF,
            0x00000000,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        // 2. Thanh Đỉnh Chuẩn DUYTV / SHIELD: DUYTV + Mùa + Đồng hồ lớn + Tivi & Remote Đang Khóa
        textPaint.textSize = 32f
        textPaint.color = 0xFFE50914.toInt()
        canvas.drawText("DUY", 44f, 54f, textPaint)
        val duyW = textPaint.measureText("DUY")
        textPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawText("TV", 44f + duyW, 54f, textPaint)

        drawPill(canvas, paint, textPaint, 168f, 23f, seasonBadge, 0x660F172A, 0x8838BDF8.toInt(), 15f, 0xFF7DD3FC.toInt())

        textPaint.textSize = 34f
        textPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawText(snapshot.clockStr, 468f, 55f, textPaint)
        textPaint.textSize = 14.5f
        textPaint.color = 0xFFCBD5E1.toInt()
        canvas.drawText(nowDateStr(), 570f, 50f, textPaint)

        // Góc phải: Viên thuốc Kính Lỏng (Tivi đang khóa + Remote đang khóa + Hẹn giờ)
        var rightX = 710f
        rightX += drawPill(canvas, paint, textPaint, rightX, 23f, "🟢 ${snapshot.tvName.take(16)}", 0xCC14532D.toInt(), 0xFF4ADE80.toInt(), 15.5f) + 10f
        drawPill(canvas, paint, textPaint, rightX, 23f, "🎮 ${snapshot.remoteLabel.take(22)}", 0xCC0F2942.toInt(), 0xFF38BDF8.toInt(), 15f)

        // 3. Cinema Spotlight Hero (y hệt màn hình Tivi & SHIELD đã làm: Tên kênh/phim nổi bật + [▶ XEM TRỰC TIẾP] + Danh mục)
        val eyebrow = when (snapshot.activeTabIdx) {
            2 -> "🎬 RẠP PHIM 4K · CINEMA GLASS"
            1 -> "📡 BẢNG KÊNH TRUYỀN HÌNH HD"
            else -> "🔴 TRUYỀN HÌNH TRỰC TIẾP · CINEMA GLASS"
        }
        drawPill(canvas, paint, textPaint, 44f, 76f, eyebrow, 0x44E50914, 0xFFE50914.toInt(), 13.5f, 0xFFFECACA.toInt())

        textPaint.textSize = 34f
        textPaint.color = 0xFFFFFFFF.toInt()
        val heroTitle = heroCard?.title ?: "VTV1 HD"
        canvas.drawText(ellipsizeText(heroTitle, textPaint, 780f), 44f, 144f, textPaint)

        var ctaX = 44f
        ctaX += drawPill(canvas, paint, textPaint, ctaX, 158f, "▶ BẤM OK XEM NGAY", 0xFFE50914.toInt(), 0xFFFFFFFF.toInt(), 15f) + 12f
        val navPills = if (snapshot.filterLabels.isNotEmpty()) snapshot.filterLabels.take(4)
        else listOf("🏠 Trang chủ", "📡 Truyền hình", "🎬 Kho Phim", "▶️ YouTube TV")
        navPills.forEachIndexed { idx, lbl ->
            val sel = (snapshot.filterLabels.isNotEmpty() && idx == snapshot.selectedFilterIdx) ||
                (snapshot.filterLabels.isEmpty() && idx == snapshot.activeTabIdx)
            val foc = (snapshot.cursor.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW && snapshot.cursor.filterIndex == idx) ||
                (snapshot.cursor.zone == BluetoothRemoteEngine.ZONE_TOP_NAV && snapshot.cursor.topNavIndex == idx)
            ctaX += drawPill(
                canvas = canvas,
                paint = paint,
                textPaint = textPaint,
                x = ctaX,
                y = 158f,
                label = lbl,
                bgColor = if (sel) 0xCC0284C7.toInt() else 0x88162033.toInt(),
                borderColor = if (foc) 0xFF00E5FF.toInt() else if (sel) 0xFF7DD3FC.toInt() else 0x55FFFFFF,
                fontPx = 14.5f,
                borderWidth = if (foc) 3.5f else 1.2f
            ) + 10f
        }

        // 4. Kệ Thẻ Kính Nổi Không Khung Hộp (4 cột x 2 hàng) chuẩn DuyLauncher SHIELD / Tivi Sharp
        val gridTopY = 212f
        val cols = 4
        val pageSize = 8
        val pageStart = (focusedIdx / pageSize) * pageSize
        val pageItems = cards.drop(pageStart).take(pageSize)

        val gapX = 18f
        val gapY = 18f
        val cardW = (width - 88f - gapX * (cols - 1)) / cols
        val gridAvailH = (height - 68f) - gridTopY
        val cardH = (gridAvailH - gapY) / 2f

        if (pageItems.isEmpty()) {
            textPaint.color = 0xFF94A3B8.toInt()
            textPaint.textSize = 22f
            canvas.drawText("Đang tải dữ liệu danh mục...", 48f, gridTopY + 60f, textPaint)
        } else {
            pageItems.forEachIndexed { localIdx, item ->
                val globalIdx = pageStart + localIdx
                val col = localIdx % cols
                val row = localIdx / cols
                val left = 44f + col * (cardW + gapX)
                val top = gridTopY + row * (cardH + gapY)
                val rect = RectF(left, top, left + cardW, top + cardH)
                val isCardFocused = snapshot.cursor.zone == BluetoothRemoteEngine.ZONE_CONTENT && globalIdx == focusedIdx

                // Nền thẻ hoặc Poster phim đã cache
                paint.style = Paint.Style.FILL
                val cachedPoster = DuyBoxMovieCatalogEngine.peekCachedPosterAndroidBitmap(item.posterUrl)
                if (cachedPoster != null && !cachedPoster.isRecycled) {
                    paint.color = 0xFF111827.toInt()
                    canvas.drawRoundRect(rect, 18f, 18f, paint)
                    val save = canvas.save()
                    val clipRect = Rect(left.toInt(), top.toInt(), (left + cardW).toInt(), (top + cardH).toInt())
                    canvas.clipRect(clipRect)
                    val srcRect = Rect(0, 0, cachedPoster.width, cachedPoster.height)
                    canvas.drawBitmap(cachedPoster, srcRect, clipRect, null)
                    // Lớp phủ tối phần đáy để chữ nổi sắc nét trên TV 55-65 inch
                    paint.shader = LinearGradient(
                        left, top + cardH * 0.35f, left, top + cardH,
                        0x10000000, 0xEE040812.toInt(), Shader.TileMode.CLAMP
                    )
                    canvas.drawRect(rect, paint)
                    paint.shader = null
                    canvas.restoreToCount(save)
                } else {
                    paint.shader = LinearGradient(
                        left, top, left + cardW, top + cardH,
                        item.accentArgb, 0xFF0F172A.toInt(), Shader.TileMode.CLAMP
                    )
                    canvas.drawRoundRect(rect, 18f, 18f, paint)
                    paint.shader = null
                }

                // Viền thẻ (Sáng rực Neon Cyan 4.5px khi Remote Bluetooth trỏ tới)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = if (isCardFocused) 4.8f else 1.5f
                paint.color = if (isCardFocused) 0xFF00E5FF.toInt() else 0x5594A3B8
                canvas.drawRoundRect(rect, 18f, 18f, paint)
                paint.style = Paint.Style.FILL

                // Badge góc trái (Số kênh 01..31 / FHD Vietsub)
                if (item.badge.isNotBlank()) {
                    drawPill(
                        canvas = canvas,
                        paint = paint,
                        textPaint = textPaint,
                        x = left + 12f,
                        y = top + 12f,
                        label = item.badge.take(18),
                        bgColor = 0xCC090D16.toInt(),
                        borderColor = if (isCardFocused) 0xFF00E5FF.toInt() else 0x6638BDF8,
                        fontPx = 14.5f
                    )
                }

                if (isCardFocused) {
                    drawPill(
                        canvas = canvas,
                        paint = paint,
                        textPaint = textPaint,
                        x = left + cardW - 108f,
                        y = top + 12f,
                        label = "▶ OK MỞ",
                        bgColor = 0xFF00E5FF.toInt(),
                        borderColor = 0xFFFFFFFF.toInt(),
                        fontPx = 13.5f,
                        textColor = 0xFF020617.toInt()
                    )
                }

                // Tên kênh / tên phim & phụ đề
                textPaint.color = 0xFFFFFFFF.toInt()
                textPaint.textSize = 20f
                val cleanTitle = ellipsizeText(item.title, textPaint, cardW - 24f)
                canvas.drawText(cleanTitle, left + 12f, top + cardH - 34f, textPaint)

                textPaint.color = if (isCardFocused) 0xFF67E8F9.toInt() else 0xFFCBD5E1.toInt()
                textPaint.textSize = 14.5f
                val cleanSub = ellipsizeText(item.subtitle, textPaint, cardW - 24f)
                canvas.drawText(cleanSub, left + 12f, top + cardH - 13f, textPaint)
            }
        }

        // 6. OSD Phím Số 0-9 Chuẩn Tivi SHARP / SHIELD (góc phải trên)
        if (snapshot.digitBuffer.isNotEmpty()) {
            val osdText = if (snapshot.digitPreviewTitle.isNotBlank()) {
                "📺 KÊNH #${snapshot.digitBuffer} · ${snapshot.digitPreviewTitle}"
            } else {
                "📺 KÊNH #${snapshot.digitBuffer}"
            }
            drawPill(
                canvas = canvas,
                paint = paint,
                textPaint = textPaint,
                x = width - 440f,
                y = 84f,
                label = osdText,
                bgColor = 0xF0020617.toInt(),
                borderColor = 0xFF00E676.toInt(),
                fontPx = 22f,
                textColor = 0xFF00E676.toInt(),
                borderWidth = 3f
            )
        }

        // 6B. Thanh OSD Trợ Lý Giọng Nói "Lâm ơi" Hiện Trực Tiếp Trên Màn Hình Tivi (kể cả khi tắt màn hình điện thoại!)
        if (snapshot.voiceHudBanner.isNotBlank()) {
            drawPill(
                canvas = canvas,
                paint = paint,
                textPaint = textPaint,
                x = 44f,
                y = height - 104f,
                label = ellipsizeText(snapshot.voiceHudBanner, textPaint, width - 130f),
                bgColor = 0xF2042F2E.toInt(),
                borderColor = 0xFF2DD4BF.toInt(),
                fontPx = 20f,
                textColor = 0xFFCCFBF1.toInt(),
                borderWidth = 3f
            )
        }

        // 7. Thanh Hướng Dẫn Đáy Màn Hình Tivi
        paint.color = 0xCC050811.toInt()
        canvas.drawRect(0f, height - 48f, width.toFloat(), height.toFloat(), paint)
        textPaint.color = 0xFF93C5FD.toInt()
        textPaint.textSize = 16f
        val pageInfo = if (cards.size > pageSize) " [Trang ${(focusedIdx / pageSize) + 1}/${((cards.size - 1) / pageSize) + 1}]" else ""
        val footer = "🎙️ Tắt màn hình ĐT vẫn gọi 'Lâm ơi' · 🎮 Remote BT: D-Pad / OK / Phím 0-9 / CH±$pageInfo"
        canvas.drawText(ellipsizeText(footer, textPaint, width - 88f), 44f, height - 18f, textPaint)

        val baos = ByteArrayOutputStream(88 * 1024)
        bmp.compress(Bitmap.CompressFormat.JPEG, 82, baos)
        return baos.toByteArray()
    }

    private fun drawPill(
        canvas: Canvas,
        paint: Paint,
        textPaint: Paint,
        x: Float,
        y: Float,
        label: String,
        bgColor: Int,
        borderColor: Int,
        fontPx: Float,
        textColor: Int = 0xFFFFFFFF.toInt(),
        borderWidth: Float = 1.5f
    ): Float {
        textPaint.textSize = fontPx
        val padX = 14f
        val h = fontPx + 18f
        val w = textPaint.measureText(label) + padX * 2
        val rect = RectF(x, y, x + w, y + h)
        paint.style = Paint.Style.FILL
        paint.color = bgColor
        canvas.drawRoundRect(rect, 999f, 999f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = borderWidth
        paint.color = borderColor
        canvas.drawRoundRect(rect, 999f, 999f, paint)
        paint.style = Paint.Style.FILL
        textPaint.color = textColor
        val fm = textPaint.fontMetrics
        val baseline = y + (h - (fm.bottom - fm.top)) / 2f - fm.top
        canvas.drawText(label, x + padX, baseline, textPaint)
        return w
    }

    private fun ellipsizeText(text: String, textPaint: Paint, maxWidth: Float): String {
        if (textPaint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 3 && textPaint.measureText(text.substring(0, end) + "…") > maxWidth) {
            end--
        }
        return text.substring(0, end) + "…"
    }
}

@Composable
private fun Embedded16x9TvVideoOverlay(
    stream: DuyBoxTvPresentationEngine.EmbeddedTvStream,
    onClosePlayer: () -> Unit
) {
    var showOsd by remember(stream.playUrl) { mutableStateOf(true) }
    LaunchedEffect(stream.playUrl) {
        showOsd = true
        delay(5500L)
        showOsd = false
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable { showOsd = !showOsd }
    ) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    setOnPreparedListener { mp ->
                        mp.isLooping = false
                        start()
                    }
                }
            },
            update = { vv ->
                val tagUrl = vv.tag as? String
                if (tagUrl != stream.playUrl) {
                    vv.tag = stream.playUrl
                    vv.setVideoURI(Uri.parse(stream.playUrl))
                    vv.start()
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        if (showOsd) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(24.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xDD080F1E))
                    .border(1.5.dp, Color(0xFF00E5FF), RoundedCornerShape(16.dp))
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "📺 ${stream.title}",
                        color = Color.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${stream.subtitle} · Bấm BACK để quay lại Giao diện TV Box · CH± / Phím 0-9 đổi kênh tức thì",
                        color = Color(0xFF67E8F9),
                        fontSize = 13.sp,
                        maxLines = 1
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFDC2626))
                        .clickable(onClick = onClosePlayer)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text("✕ VỀ MENU TV BOX", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
internal fun TvBoxProjectionAndRemoteOverlay(
    targetTvName: String,
    isWifiTvSelected: Boolean,
    isPresentation60fpsActive: Boolean,
    isZeroAppMenuOnTv: Boolean,
    connectedRemotes: List<String>,
    onProjectZeroAppDashboardNow: () -> Unit,
    onOpenWirelessDisplay60fps: () -> Unit,
    onEnableOledBlackoutTrackpad: () -> Unit,
    onOpenBluetoothRemotePairing: () -> Unit,
    onClose: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE6030712))
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 620.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFF00E5FF), RoundedCornerShape(18.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "📺 CHIẾU TOÀN BỘ APP TV BOX LÊN TIVI & REMOTE BLUETOOTH",
                    color = Color.White,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1E293B))
                        .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(10.dp))
                        .clickable(onClick = onClose)
                        .padding(horizontal = 11.dp, vertical = 6.dp)
                ) {
                    Text("✕ ĐÓNG", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Chế độ 1: Chiếu Giao Diện TV Box 16:9 Qua Wi-Fi Zero-App (:8009)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isZeroAppMenuOnTv) Color(0xFF064E3B) else Color(0xFF162033))
                    .border(1.5.dp, if (isZeroAppMenuOnTv) Color(0xFF34D399) else Color(0xFF38BDF8), RoundedCornerShape(14.dp))
                    .clickable(onClick = onProjectZeroAppDashboardNow)
                    .padding(13.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isZeroAppMenuOnTv) {
                            "🟢 ĐANG HIỆN GIAO DIỆN TV BOX 16:9 TRÊN ${targetTvName.uppercase()} (Bấm để làm mới)"
                        } else {
                            "📡 1. CHIẾU GIAO DIỆN TV BOX LÊN ${targetTvName.uppercase()} QUA WI-FI (TỨC THÌ - 0 CÀI APP)"
                        },
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        text = if (isWifiTvSelected) {
                            "Hiển thị thẳng 5 Tab, Kênh 01..31, Kho Phim Poster & Con trỏ Remote Bluetooth lên màn hình lớn của $targetTvName qua CastV2 :8009!"
                        } else {
                            "Chọn Tivi Wi-Fi (SHIELD TV / Tivi SHARP) ở góc trái trên để bắn thẳng giao diện TV Box lên Tivi!"
                        },
                        color = Color(0xFFCBD5E1),
                        fontSize = 11.sp
                    )
                }
            }

            // Chế độ 2: Chiếu Live 60fps 1920x1080 Full 16:9 Chuẩn SHIELD/SHARP (Presentation API)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (isPresentation60fpsActive) Color(0xFF1E3A8A) else Color(0xFF162033))
                    .border(1.5.dp, Color(0xFF60A5FA), RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenWirelessDisplay60fps)
                    .padding(13.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = if (isPresentation60fpsActive) {
                            "⚡ ĐANG XUẤT FULL 16:9 1080P 60FPS CHUẨN SHIELD/SHARP (0 VIỀN ĐEN!)"
                        } else {
                            "⚡ 2. CHIẾU FULL LIVE 60FPS 16:9 (SMART VIEW / GOOGLE CAST SCREEN / USB-HDMI)"
                        },
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        text = "Tự động bung giao diện TV Box 1920×1080 16:9 tràn viền lên Tivi (không bị viền đen dọc của điện thoại), độ trễ Remote Bluetooth <16ms!",
                        color = Color(0xFFCBD5E1),
                        fontSize = 11.sp
                    )
                }
            }

            // Chế độ 3: Ghép nối & Trạng thái Remote Bluetooth trực tiếp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(13.dp))
                        .background(Color(0xFF1E293B))
                        .border(1.dp, if (connectedRemotes.isNotEmpty()) Color(0xFF4ADE80) else Color(0x5594A3B8), RoundedCornerShape(13.dp))
                        .clickable(onClick = onOpenBluetoothRemotePairing)
                        .padding(11.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = if (connectedRemotes.isNotEmpty()) {
                                "🎮 Remote BT: ${connectedRemotes.first()}"
                            } else {
                                "🎮 Ghép Đôi Remote Bluetooth"
                            },
                            color = if (connectedRemotes.isNotEmpty()) Color(0xFF4ADE80) else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "D-Pad, OK, 0-9, CH±, Vol±, Giữ OK='Lâm ơi'",
                            color = Color(0xFF94A3B8),
                            fontSize = 10.5.sp,
                            maxLines = 1
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(13.dp))
                        .background(Color(0xFF1E293B))
                        .border(1.dp, Color(0x55FBBF24), RoundedCornerShape(13.dp))
                        .clickable(onClick = onEnableOledBlackoutTrackpad)
                        .padding(11.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "🌑 Tắt Đèn OLED Máy",
                            color = Color(0xFFFDE68A),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1
                        )
                        Text(
                            text = "Giữ Tivi sáng & mát máy 24/7",
                            color = Color(0xFF94A3B8),
                            fontSize = 10.5.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}
// [/VERIFIED-GOLDEN]
