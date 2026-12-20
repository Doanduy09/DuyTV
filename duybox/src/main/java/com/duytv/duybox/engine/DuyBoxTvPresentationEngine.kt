package com.duytv.duybox.engine

import android.app.Presentation
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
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

    data class TvAiConciergeCard(
        val badge: String = "✨ DUYAI × GEMINI TV",
        val question: String,
        val answerBody: String,
        val bulletHighlights: List<String> = emptyList(),
        val actionLabel: String = "",
        val actionCommand: String = "",
        val createdAtMs: Long = System.currentTimeMillis()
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
        val statusBanner: String = "Sẵn sàng điều khiển bằng Giọng nói 'Lâm ơi' (kể cả tắt màn hình) & Remote Bluetooth",
        val homeRow: Int = 0,
        val homeCol: Int = 0,
        val aiConciergeCard: TvAiConciergeCard? = null
    )

    data class LivingRoomTvApp(
        val id: String,
        val title: String,
        val subtitle: String,
        val command: String
    )

    val LIVING_ROOM_APPS: List<LivingRoomTvApp> = listOf(
        LivingRoomTvApp("youtube", "YouTube", "YouTube TV 4K", "APP_YOUTUBE"),
        LivingRoomTvApp("duytv_cinema", "DUYTV", "4K CINEMA", "APP_MOVIES_DEFAULT"),
        LivingRoomTvApp("theater", "Phim Chiếu Rạp", "Rạp Phim 4K", "APP_MOVIES_THEATER"),
        LivingRoomTvApp("series", "Phim Bộ & Lẻ", "Kho Phim HD", "APP_MOVIES_SERIES"),
        LivingRoomTvApp("livetv_all", "Bảng 47 Kênh", "Truyền Hình HD", "APP_LIVE_TV_ALL"),
        LivingRoomTvApp("bolero", "Nhạc & Giải Trí", "Bolero 4K", "mở YouTube nhạc Bolero trữ tình 4K"),
        LivingRoomTvApp("wallpaper", "Cài Đặt & Cảnh", "Bing & 4 Mùa", "APP_ROTATE_WALLPAPER")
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
    private val roomNavGenByIp = java.util.concurrent.ConcurrentHashMap<String, AtomicLong>()
    private val projectedMenuIps = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val lastPushedStructuralHashByIp = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val lastPushedAtMsByIp = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val channelLogoCache = java.util.concurrent.ConcurrentHashMap<String, Bitmap>()
    private val renderLock = Any()
    private var reusableArgbBitmap: Bitmap? = null
    @Volatile private var appContextRef: Context? = null
    internal fun peekAppContext(): Context? = appContextRef

    private const val DEFAULT_WALLPAPER_TITLE = "Bing Hôm Nay · Rừng Thông & Núi Tuyết"
    private data class CachedRoomJpeg(val keyHash: Int, val bytes: ByteArray)
    private data class ScenicBackdropBundle(
        val title: String,
        val scenic: Bitmap,
        val blurred: Bitmap,
        val buildBlurMicros: Long
    )
    private val encodedJpegCacheByIp = java.util.concurrent.ConcurrentHashMap<String, CachedRoomJpeg>()
    private val cachedBackdropRef = java.util.concurrent.atomic.AtomicReference<ScenicBackdropBundle?>(null)
    @Volatile private var lastBackdropBlurBuildMicros: Long = 0L
    @Volatile private var lastBackdropBlurRenderMicros: Long = 0L
    fun getLastBackdropBlurMicros(): Long = lastBackdropBlurBuildMicros
    fun getLastBackdropBlurRenderMicros(): Long = lastBackdropBlurRenderMicros
    private val logoDropShadowPaint: Paint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = android.graphics.ColorMatrixColorFilter(
                floatArrayOf(
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0.58f, 0f
                )
            )
        }
    }
    @Volatile private var activeWallpaperIdx: Int = 0
    @Volatile private var bingWallpaperFetched: Boolean = false
    @Volatile private var cachedBingUrls: List<Pair<String, String>> = emptyList()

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

    private const val PREFS_HEADLESS_SCREEN = "duybox_headless_screen_prefs"
    private const val KEY_AUTO_PHONE_SCREEN_OFF = "auto_phone_screen_off_enabled"
    private const val KEY_AUTO_PHONE_SCREEN_OFF_SEC = "auto_phone_screen_off_sec"

    private val _oledBlackoutRemoteModeFlow = MutableStateFlow(false)
    val oledBlackoutRemoteModeFlow: StateFlow<Boolean> = _oledBlackoutRemoteModeFlow.asStateFlow()

    fun isAutoPhoneScreenOffEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS_HEADLESS_SCREEN, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_PHONE_SCREEN_OFF, true)

    fun setAutoPhoneScreenOffEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS_HEADLESS_SCREEN, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_PHONE_SCREEN_OFF, enabled).apply()
    }

    fun getAutoPhoneScreenOffDelaySec(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS_HEADLESS_SCREEN, Context.MODE_PRIVATE)
            .getInt(KEY_AUTO_PHONE_SCREEN_OFF_SEC, 20)
            .coerceIn(10, 180)

    fun setAutoPhoneScreenOffDelaySec(context: Context, sec: Int) {
        context.applicationContext.getSharedPreferences(PREFS_HEADLESS_SCREEN, Context.MODE_PRIVATE)
            .edit().putInt(KEY_AUTO_PHONE_SCREEN_OFF_SEC, sec.coerceIn(10, 180)).apply()
    }

    fun setOledBlackoutRemoteMode(activity: ComponentActivity, enabled: Boolean) {
        _oledBlackoutRemoteModeFlow.value = enabled
        try {
            if (enabled) {
                // Giữ kênh nhận phím Bluetooth HID Remote 0ms trong khi điểm ảnh AMOLED tắt hẳn 0.000-nit (#000000 + 0.001f)!
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            val lp = activity.window.attributes
            lp.screenBrightness = if (enabled) 0.001f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            activity.window.attributes = lp
        } catch (_: Exception) {}
    }

    fun markVideoPlaybackStartedOnCastV2(targetIp: String? = null) {
        lastMediaCastMs.set(System.currentTimeMillis())
        if (targetIp.isNullOrBlank()) {
            debounceCastJob?.cancel()
            projectedMenuIps.clear()
            lastPushedStructuralHashByIp.clear()
            _isZeroAppMenuProjectedFlow.value = false
        } else {
            val clean = targetIp.trim()
            roomDebounceJobsByIp[clean]?.cancel()
            projectedMenuIps.remove(clean)
            lastPushedStructuralHashByIp.remove(clean)
            if (projectedMenuIps.isEmpty()) {
                _isZeroAppMenuProjectedFlow.value = false
            }
        }
    }

    fun isTvShowingProjectedDashboard(targetIp: String): Boolean =
        projectedMenuIps.contains(targetIp.trim())

    fun noteTvFetchedProjectedDashboard(targetIp: String) {
        val clean = targetIp.trim()
        if (clean.isEmpty() || clean == WirelessTvCastEngine.LOCAL_HOST_IP) return
        if (!WirelessTvCastEngine.isValidIpv4OrLocal(clean)) return
        projectedMenuIps.add(clean)
        _isZeroAppMenuProjectedFlow.value = true
    }

    /**
     * Khóa an toàn chống bắn đè & chống chớp màn hình Home 16:9:
     * - KHÔNG bắn lại nếu Tivi đã đang hiển thị `/tvbox-screen.jpg` (triệt tiêu 100% lỗi chớp màn hình định kỳ!).
     * - KHÔNG bắn đè khi Tivi đang phát hoặc đang nạp (PLAYING / BUFFERING / LOADING / YouTube).
     */
    internal fun shouldAutoProjectBootHomeToTv(
        playerState: String,
        activeAppId: String,
        activeContentId: String,
        elapsedSinceLastMediaCastMs: Long,
        activeMediaTitle: String = "",
        activeAppName: String = ""
    ): Boolean {
        if (elapsedSinceLastMediaCastMs in 0L..12_000L) return false
        if (activeContentId.contains("/tvbox-screen.jpg", ignoreCase = true)) return false
        val st = playerState.trim().uppercase(Locale.ROOT)
        if (st in setOf("PLAYING", "BUFFERING", "LOADING", "PAUSED")) return false
        // Chặn tuyệt đối việc bắn đè lên YouTube Android TV (2C6A6E3D / 233637DE) hoặc bất kỳ ứng dụng thứ 3 nào đang mở trên Tivi!
        if (activeAppId.equals(GoogleCastV2Client.APP_YOUTUBE, ignoreCase = true) ||
            activeAppId.equals("2C6A6E3D", ignoreCase = true) ||
            activeAppName.contains("YouTube", ignoreCase = true)
        ) return false
        if (activeAppName.isNotBlank() &&
            !activeAppName.equals("Backdrop", ignoreCase = true) &&
            !activeAppName.equals("Idle", ignoreCase = true) &&
            !activeAppName.equals("Default Media Receiver", ignoreCase = true)
        ) return false
        if (activeMediaTitle.isNotBlank() && !activeMediaTitle.contains("DUYTV Cinema Glass", ignoreCase = true)) return false
        if (activeAppId.equals(GoogleCastV2Client.APP_DEFAULT_MEDIA_RECEIVER, ignoreCase = true) && st.isEmpty()) return false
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
            voiceHudClearJob = scope.launch {
                delay(autoClearMs)
                _voiceHudFlow.value = ""
                _snapshotFlow.value = _snapshotFlow.value.copy(voiceHudBanner = "")
                stateVersion.incrementAndGet()
                // TUYỆT ĐỐI KHÔNG gọi scheduleDebouncedZeroAppRefresh trên CastV2 JPEG để Tivi 0 bao giờ bị chớp đen sau 4.5s!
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
        if (WirelessTvCastEngine.isTvManuallyPoweredOff(ip)) return@withContext
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        if (pm?.isInteractive == false) return@withContext
        val now = System.currentTimeMillis()
        val lastAuto = lastAutoBootIpMap[ip] ?: 0L
        if (now - lastAuto < 180_000L) return@withContext

        val live = GoogleCastV2Client.queryLiveStatusViaCastV2(ip) ?: return@withContext
        if (live.isStandBy) return@withContext
        val canAutoShow = shouldAutoProjectBootHomeToTv(
            playerState = live.playerState,
            activeAppId = live.activeAppId,
            activeContentId = live.contentId,
            elapsedSinceLastMediaCastMs = (now - lastMediaCastMs.get()).coerceAtLeast(0L),
            activeMediaTitle = live.mediaTitle,
            activeAppName = live.activeAppName
        )
        if (!canAutoShow) return@withContext

        // Nếu Tivi rảnh và CÓ cài DuyTV (:8888): tự đánh thức thẳng giao diện DuyTV 4K gốc 60fps trên Tivi!
        if (!WirelessTvCastEngine.shouldBypass8888AndScheduleReprobe(ip)) {
            val (ok8888, _) = WirelessTvCastEngine.openAppOnActiveTv(appCtx, "duytv", "DuyTV 4K", native8888Only = true)
            if (ok8888) {
                lastAutoBootIpMap[ip] = now
                return@withContext
            }
        }
        lastAutoBootIpMap[ip] = now
        navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = true)
    }

    suspend fun navigateHeadlessToHomeAndProject(
        context: Context,
        silentIfBusy: Boolean = false,
        explicitTargetIp: String? = null,
        skip8888NativeAppCheck: Boolean = false
    ): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            val targetIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
            if (!silentIfBusy) WirelessTvCastEngine.clearTvManuallyPoweredOff(targetIp)
            val myNavGen = roomNavGenByIp.getOrPut(targetIp) { AtomicLong(0L) }.incrementAndGet()
            val tvName = if (targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) {
                WirelessTvCastEngine.getActiveTargetName(appCtx)
            } else {
                BluetoothRemoteEngine.lockedRoomsFlow.value.firstOrNull { it.tvIp == targetIp }?.tvName
                    ?: WirelessTvCastEngine.friendlyTvName(targetIp, targetIp)
            }
            val lockedRemoteLabel = BluetoothRemoteEngine.lockedRoomsFlow.value
                .firstOrNull { it.tvIp == targetIp }?.lockedRemoteName?.takeIf { it.isNotBlank() }
                ?.let { "🔒 $it" } ?: "Remote BT · Giọng nói 'Lâm ơi'"
            appContextRef = appCtx
            ensureScenicDataWarmedAsync(appCtx)
            // Đợi tối đa 2.6s ở lần kết nối đầu tiên để nạp sẵn Lịch Bóng Đá Trực Tiếp (44 trận KhoGà) ngay từ Frame #1 (0 cần reload chớp lần 2!)
            if (DuyTvLiveSyncEngine.peekCachedHub().liveMatches.isEmpty()) {
                kotlinx.coroutines.withTimeoutOrNull(2600L) {
                    runCatching { DuyTvLiveSyncEngine.fetchLiveHub(appCtx, forceRefresh = true) }
                }
            }
            val channels = YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
            if (channels.isNotEmpty()) cachedTvChannels = channels
            if ((roomNavGenByIp[targetIp]?.get() ?: myNavGen) != myNavGen) {
                return@withContext false to ""
            }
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
                voiceHudBanner = _voiceHudFlow.value,
                homeRow = 0,
                homeCol = 0
            )
            updateDashboardSnapshot(appCtx, newSnap, triggerZeroAppRefresh = false, explicitTargetIp = targetIp)
            if (_isPresentationMountedFlow.value && targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) {
                true to "📺 Đã mở màn hình DUYTV Cinema Glass 120fps trên $tvName!"
            } else {
                if (silentIfBusy) {
                    val nowCheck = System.currentTimeMillis()
                    if ((nowCheck - lastMediaCastMs.get()) in 0L..12_000L) {
                        return@withContext false to ""
                    }
                    val liveNow = GoogleCastV2Client.queryLiveStatusViaCastV2(targetIp)
                    if (liveNow == null || liveNow.isStandBy || !shouldAutoProjectBootHomeToTv(
                            playerState = liveNow.playerState,
                            activeAppId = liveNow.activeAppId,
                            activeContentId = liveNow.contentId,
                            elapsedSinceLastMediaCastMs = (nowCheck - lastMediaCastMs.get()).coerceAtLeast(0L),
                            activeMediaTitle = liveNow.mediaTitle,
                            activeAppName = liveNow.activeAppName
                        )
                    ) {
                        return@withContext false to ""
                    }
                }
                if (!skip8888NativeAppCheck && !WirelessTvCastEngine.shouldBypass8888AndScheduleReprobe(targetIp)) {
                    val (ok8888, msg8888) = WirelessTvCastEngine.openAppOnActiveTv(
                        appCtx,
                        "duytv",
                        "DuyTV 4K",
                        explicitTargetIp = targetIp,
                        explicitTargetName = tvName,
                        native8888Only = silentIfBusy
                    )
                    if (ok8888) return@withContext true to msg8888
                }
                projectDashboardToWifiTvNow(appCtx, explicitTargetIp = targetIp, explicitTargetName = tvName, abortIfReceiverBusy = silentIfBusy)
            }
        }

    suspend fun navigateHeadlessToLiveTvAndProject(
        context: Context,
        explicitTargetIp: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val targetIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val myNavGen = roomNavGenByIp.getOrPut(targetIp) { AtomicLong(0L) }.incrementAndGet()
        val tvName = BluetoothRemoteEngine.lockedRoomsFlow.value.firstOrNull { it.tvIp == targetIp }?.tvName
            ?: if (targetIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)) WirelessTvCastEngine.getActiveTargetName(appCtx)
            else WirelessTvCastEngine.friendlyTvName(targetIp, targetIp)
        val lockedRemoteLabel = BluetoothRemoteEngine.lockedRoomsFlow.value
            .firstOrNull { it.tvIp == targetIp }?.lockedRemoteName?.takeIf { it.isNotBlank() }
            ?.let { "🔒 $it" } ?: "Remote BT · Phím 0-9"
        val channels = YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
        if ((roomNavGenByIp[targetIp]?.get() ?: myNavGen) != myNavGen) {
            return@withContext false to ""
        }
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
        val myNavGen = roomNavGenByIp.getOrPut(targetIp) { AtomicLong(0L) }.incrementAndGet()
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
        if ((roomNavGenByIp[targetIp]?.get() ?: myNavGen) != myNavGen) {
            return@withContext false to ""
        }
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

    const val TAB_YOUTUBE_TV = 3

    suspend fun navigateHeadlessToYouTubeTvAndProject(
        context: Context,
        topicIdx: Int = 0,
        searchQuery: String = "",
        explicitTargetIp: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val targetIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val tvName = WirelessTvCastEngine.friendlyTvName(targetIp, targetIp)
        val myNavGen = roomNavGenByIp.getOrPut(targetIp) { AtomicLong(0L) }.incrementAndGet()
        val lockedRemoteLabel = BluetoothRemoteEngine.lockedRoomsFlow.value
            .firstOrNull { it.tvIp == targetIp }?.lockedRemoteName?.takeIf { it.isNotBlank() }
            ?.let { "🔒 $it" } ?: "Remote BT · Giọng nói"
        val topics = YouTubeAndLiveTvCatalogEngine.youtubeTopics
        val safeIdx = topicIdx.coerceIn(0, (topics.size - 1).coerceAtLeast(0))
        val effectiveQuery = searchQuery.trim().ifBlank { topics[safeIdx].query }
        val videos = YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(effectiveQuery)
        YouTubeAndLiveTvCatalogEngine.preloadYouTubeThumbnailsForTv(videos, limit = 8)
        if ((roomNavGenByIp[targetIp]?.get() ?: myNavGen) != myNavGen) {
            return@withContext false to ""
        }
        val cards = videos.map { v ->
            DashboardCardItem(
                badge = "▶ ${v.durationBadge}",
                title = v.title,
                subtitle = listOf(v.channelTitle, v.viewCountBadge).filter { it.isNotBlank() }.joinToString(" · "),
                posterUrl = v.thumbnailUrl,
                accentArgb = 0xFFB91C1C.toInt(),
                actionCommand = "mở youtube ${v.title}",
                streamUrl = v.watchUrl
            )
        }
        val hud = if (searchQuery.isNotBlank()) {
            "▶️ YouTube TV: ${videos.size} video cho \"$searchQuery\" trên $tvName"
        } else {
            "▶️ YouTube TV: ${topics[safeIdx].label} (${videos.size} video) trên $tvName"
        }
        _voiceHudFlow.value = hud
        val newSnap = _snapshotFlow.value.copy(
            tvName = tvName,
            remoteLabel = lockedRemoteLabel,
            clockStr = nowClockStr(),
            activeTabIdx = TAB_YOUTUBE_TV,
            filterLabels = topics.map { it.label },
            selectedFilterIdx = safeIdx,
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
     * Điều hướng D-Pad 2 chiều (UP / DOWN / LEFT / RIGHT / OK / BACK / HOME) trực tiếp trên màn hình DUYTV 3 Kệ (chuẩn Tivi & SHIELD gốc)
     * được chiếu sang từng Tivi độc lập (`targetIp`) — hoạt động mượt cả bằng D-Pad trên điện thoại lẫn Remote Bluetooth khóa riêng!
     */
    suspend fun navigateProjectedScreenByDpad(
        context: Context,
        targetIp: String,
        targetName: String,
        dpadKey: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val cleanIp = targetIp.trim()
        val snap = roomSnapshotsByIp[cleanIp] ?: run {
            navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = cleanIp)
            roomSnapshotsByIp[cleanIp] ?: _snapshotFlow.value.copy(tvName = targetName)
        }
        val norm = dpadKey.trim().uppercase(Locale.ROOT)
        val channels = cachedTvChannels.ifEmpty { YouTubeAndLiveTvCatalogEngine.builtInChannels }
        val matches = DuyTvLiveSyncEngine.peekCachedHub().liveMatches
        val movies = cachedFeaturedMovies
        val row1Count = if (matches.isNotEmpty()) matches.size else movies.size.coerceAtLeast(4)

        if (norm == "HOME") {
            return@withContext navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = cleanIp)
        }
        if (norm == "BACK") {
            if (snap.aiConciergeCard != null) {
                val cleared = snap.copy(aiConciergeCard = null, clockStr = nowClockStr())
                updateDashboardSnapshot(appCtx, cleared, triggerZeroAppRefresh = true, explicitTargetIp = cleanIp)
                return@withContext true to "✨ [$targetName] Đã đóng bảng Trợ lý AI Gemini"
            }
            return@withContext if (snap.activeTabIdx != 0) {
                navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = cleanIp)
            } else {
                val reset = snap.copy(homeRow = 0, homeCol = 0, clockStr = nowClockStr())
                updateDashboardSnapshot(appCtx, reset, triggerZeroAppRefresh = true, explicitTargetIp = cleanIp)
                true to "🏠 [$targetName] Đã về đầu trang chủ DUYTV"
            }
        }

        // Chế độ Màn Hình Chính 3 Kệ Chuẩn Tivi & SHIELD Gốc (activeTabIdx == 0)
        if (snap.activeTabIdx == 0) {
            when (norm) {
                "UP", "DOWN", "LEFT", "RIGHT" -> {
                    var r = snap.homeRow.coerceIn(0, 2)
                    var c = snap.homeCol.coerceAtLeast(0)
                    when (norm) {
                        "UP" -> r = (r - 1).coerceAtLeast(0)
                        "DOWN" -> r = (r + 1).coerceAtMost(2)
                        "LEFT" -> c = (c - 1).coerceAtLeast(0)
                        "RIGHT" -> c += 1
                    }
                    val maxCol = when (r) {
                        0 -> (channels.size - 1).coerceAtLeast(0)
                        1 -> (row1Count - 1).coerceAtLeast(0)
                        else -> (LIVING_ROOM_APPS.size - 1).coerceAtLeast(0)
                    }
                    c = c.coerceIn(0, maxCol)
                    val updated = snap.copy(homeRow = r, homeCol = c, clockStr = nowClockStr())
                    updateDashboardSnapshot(appCtx, updated, triggerZeroAppRefresh = true, explicitTargetIp = cleanIp)
                    val focusName = when (r) {
                        0 -> channels.getOrNull(c)?.title ?: "Kênh #${c + 1}"
                        1 -> if (matches.isNotEmpty()) {
                            matches.getOrNull(c)?.let { "${it.homeTeam} vs ${it.awayTeam}" } ?: "Bóng đá"
                        } else {
                            movies.getOrNull(c)?.title ?: "Kho Phim 4K"
                        }
                        else -> LIVING_ROOM_APPS.getOrNull(c)?.title ?: "Ứng dụng"
                    }
                    return@withContext true to "🎮 [$targetName] Đang chọn: $focusName"
                }
                "CENTER", "OK", "ENTER" -> {
                    when (snap.homeRow.coerceIn(0, 2)) {
                        0 -> {
                            val ch = channels.getOrNull(snap.homeCol.coerceIn(0, (channels.size - 1).coerceAtLeast(0)))
                                ?: channels.firstOrNull()
                                ?: return@withContext false to "⚠️ Chưa có danh sách kênh"
                            return@withContext WirelessTvCastEngine.sendCommandToActiveTv(
                                context = appCtx,
                                command = ch.command,
                                directFallbackStreamUrl = ch.streamUrl,
                                directFallbackTitle = ch.title,
                                explicitTargetIp = cleanIp,
                                explicitTargetName = targetName
                            )
                        }
                        1 -> {
                            if (matches.isNotEmpty()) {
                                val m = matches.getOrNull(snap.homeCol.coerceIn(0, matches.size - 1)) ?: matches.first()
                                return@withContext DuyTvLiveSyncEngine.castFootballMatchWithFailover(
                                    context = appCtx,
                                    match = m,
                                    explicitTargetIp = cleanIp,
                                    explicitTargetName = targetName
                                )
                            } else {
                                val mv = movies.getOrNull(snap.homeCol)
                                if (mv != null) {
                                    return@withContext WirelessTvCastEngine.sendCommandToActiveTv(
                                        context = appCtx,
                                        command = "mở phim ${mv.title}",
                                        explicitTargetIp = cleanIp,
                                        explicitTargetName = targetName
                                    )
                                }
                                return@withContext navigateHeadlessToMoviesAndProject(
                                    appCtx,
                                    DuyBoxMovieCatalogEngine.MovieCategory.THEATER,
                                    explicitTargetIp = cleanIp
                                )
                            }
                        }
                        else -> {
                            val app = LIVING_ROOM_APPS.getOrNull(snap.homeCol.coerceIn(0, LIVING_ROOM_APPS.size - 1))
                                ?: LIVING_ROOM_APPS.first()
                            return@withContext when (app.command) {
                                "APP_YOUTUBE" -> navigateHeadlessToYouTubeTvAndProject(
                                    appCtx, topicIdx = 0, explicitTargetIp = cleanIp
                                )
                                "APP_MOVIES_DEFAULT" -> navigateHeadlessToMoviesAndProject(
                                    appCtx, DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW, explicitTargetIp = cleanIp
                                )
                                "APP_MOVIES_THEATER" -> navigateHeadlessToMoviesAndProject(
                                    appCtx, DuyBoxMovieCatalogEngine.MovieCategory.THEATER, explicitTargetIp = cleanIp
                                )
                                "APP_MOVIES_SERIES" -> navigateHeadlessToMoviesAndProject(
                                    appCtx, DuyBoxMovieCatalogEngine.MovieCategory.SERIES, explicitTargetIp = cleanIp
                                )
                                "APP_LIVE_TV_ALL" -> navigateHeadlessToLiveTvAndProject(
                                    appCtx, explicitTargetIp = cleanIp
                                )
                                "APP_ROTATE_WALLPAPER" -> {
                                    val wpMsg = rotateScenicWallpaper(appCtx, cleanIp)
                                    true to wpMsg
                                }
                                else -> WirelessTvCastEngine.sendCommandToActiveTv(
                                    appCtx, app.command, explicitTargetIp = cleanIp, explicitTargetName = targetName
                                )
                            }
                        }
                    }
                }
            }
        }

        // Chế độ Lưới Kênh / Kho Phim 4x2 (activeTabIdx == 1 hoặc 2)
        val dir = when (norm) {
            "UP" -> BluetoothRemoteEngine.DpadDir.UP
            "DOWN" -> BluetoothRemoteEngine.DpadDir.DOWN
            "LEFT" -> BluetoothRemoteEngine.DpadDir.LEFT
            "RIGHT" -> BluetoothRemoteEngine.DpadDir.RIGHT
            else -> null
        }
        if (dir != null) {
            val nextCur = BluetoothRemoteEngine.stepCursorForTv(
                tvIp = cleanIp,
                isPrimaryTv = (cleanIp == WirelessTvCastEngine.getActiveTargetIp(appCtx)),
                dir = dir,
                topNavCount = 3,
                filterCount = snap.filterLabels.size,
                contentCount = snap.cards.size.coerceAtLeast(1),
                gridColumns = 4
            )
            val updated = snap.copy(cursor = nextCur, clockStr = nowClockStr())
            updateDashboardSnapshot(appCtx, updated, triggerZeroAppRefresh = true, explicitTargetIp = cleanIp)
            return@withContext true to "🎮 [$targetName] Di chuyển tới mục #${nextCur.contentIndex + 1}"
        }
        if (norm in setOf("CENTER", "OK", "ENTER")) {
            val cur = snap.cursor
            if (cur.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW && snap.activeTabIdx == 2) {
                val cat = DuyBoxMovieCatalogEngine.MovieCategory.entries.getOrNull(cur.filterIndex)
                    ?: DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW
                return@withContext navigateHeadlessToMoviesAndProject(appCtx, cat, explicitTargetIp = cleanIp)
            }
            if (cur.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW && snap.activeTabIdx == TAB_YOUTUBE_TV) {
                return@withContext navigateHeadlessToYouTubeTvAndProject(appCtx, topicIdx = cur.filterIndex, explicitTargetIp = cleanIp)
            }
            val card = snap.cards.getOrNull(cur.contentIndex) ?: return@withContext false to "⚠️ [$targetName] Chưa có mục chọn"
            return@withContext if (card.streamUrl.isNotBlank()) {
                val isYtCard = (snap.activeTabIdx == TAB_YOUTUBE_TV)
                WirelessTvCastEngine.castVideoUrlToActiveTv(
                    context = appCtx,
                    mediaUrl = card.streamUrl,
                    title = card.title,
                    usePhoneProxy = !isYtCard,
                    isLiveStreamHint = (snap.activeTabIdx != 2 && !isYtCard),
                    explicitTargetIp = cleanIp,
                    explicitTargetName = targetName
                )
            } else if (card.movieSlug.isNotBlank()) {
                val detail = DuyBoxMovieCatalogEngine.fetchMovieDetail(
                    card.movieSlug,
                    card.movieSource.ifBlank { "KKPhim" }
                )
                val first = detail?.firstPlayableEpisode()
                if (detail != null && first != null) {
                    val (srvName, ep) = first
                    val srvEps = detail.servers.firstOrNull { it.serverName == srvName }?.episodes
                        ?: detail.servers.firstOrNull()?.episodes.orEmpty()
                    if (detail.summary.isSeries || srvEps.size > 1) {
                        DuyBoxSmartFeaturesEngine.registerSeriesEpisodePlayback(detail.summary.title, srvEps, 0, cleanIp)
                    } else {
                        DuyBoxSmartFeaturesEngine.clearSeriesQueueOnNonSeriesMedia(cleanIp)
                    }
                    val epLabel = if (detail.summary.isSeries || srvEps.size > 1) " - ${ep.name}" else ""
                    WirelessTvCastEngine.castVideoUrlToActiveTv(
                        context = appCtx,
                        mediaUrl = ep.m3u8Url,
                        title = "🎬 ${detail.summary.title}$epLabel",
                        usePhoneProxy = true,
                        isLiveStreamHint = false,
                        explicitTargetIp = cleanIp,
                        explicitTargetName = targetName
                    )
                } else {
                    WirelessTvCastEngine.sendCommandToActiveTv(
                        context = appCtx,
                        command = card.actionCommand.ifBlank { "mở phim ${card.title}" },
                        explicitTargetIp = cleanIp,
                        explicitTargetName = targetName
                    )
                }
            } else {
                WirelessTvCastEngine.sendCommandToActiveTv(
                    context = appCtx,
                    command = card.actionCommand.ifBlank { "mở phim ${card.title}" },
                    explicitTargetIp = cleanIp,
                    explicitTargetName = targetName
                )
            }
        }
        false to ""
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
                val key = when (intent.dir) {
                    BluetoothRemoteEngine.DpadDir.UP -> "UP"
                    BluetoothRemoteEngine.DpadDir.DOWN -> "DOWN"
                    BluetoothRemoteEngine.DpadDir.LEFT -> "LEFT"
                    BluetoothRemoteEngine.DpadDir.RIGHT -> "RIGHT"
                }
                navigateProjectedScreenByDpad(appCtx, roomTvIp, roomTvName, key).second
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
                navigateProjectedScreenByDpad(appCtx, roomTvIp, roomTvName, "OK").second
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
                val curMuted = kotlinx.coroutines.withTimeoutOrNull(1200L) {
                    GoogleCastV2Client.queryLiveStatusViaCastV2(roomTvIp)?.isMuted
                } ?: false
                GoogleCastV2Client.adjustOrSetVolumeViaCastV2(roomTvIp, mute = !curMuted)
                if (!curMuted) "🔇 Đã tắt tiếng $roomTvName" else "🔊 Đã bật lại tiếng $roomTvName"
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.QuickJumpTab -> {
                when (intent.tabIndex) {
                    1 -> navigateHeadlessToLiveTvAndProject(appCtx, explicitTargetIp = roomTvIp).second
                    2 -> navigateHeadlessToMoviesAndProject(
                        appCtx, DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW, explicitTargetIp = roomTvIp
                    ).second
                    else -> navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = roomTvIp).second
                }
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.OpenDefaultYouTube -> {
                navigateHeadlessToYouTubeTvAndProject(appCtx, topicIdx = 0, explicitTargetIp = roomTvIp).second
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction -> {
                val shouldTurnOn = intent.forceTurnOn ?: run {
                    val st = kotlinx.coroutines.withTimeoutOrNull(1400L) {
                        GoogleCastV2Client.queryLiveStatusViaCastV2(roomTvIp)
                    }
                    st?.isStandBy != false
                }
                CecAndTvControlBridge.powerTv(
                    context = appCtx,
                    turnOn = shouldTurnOn,
                    explicitTargetIp = roomTvIp,
                    explicitTargetName = roomTvName
                )
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.VoiceTrigger -> {
                VoiceAntiNoiseBridge.triggerRemoteVoiceButton(appCtx)
                "🎙️ [$roomTvName] Đang lắng nghe lệnh giọng nói..."
            }
            is BluetoothRemoteEngine.RemoteKeyIntent.Back,
            is BluetoothRemoteEngine.RemoteKeyIntent.ToggleTvProjectionMenu -> {
                navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = roomTvIp).second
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

    fun publishAiConciergeCardToTv(
        context: Context,
        card: TvAiConciergeCard,
        explicitTargetIp: String? = null,
        projectNowIfNotPlayingVideo: Boolean = true
    ) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val cleanIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val base = if (cleanIp.isNotEmpty() && cleanIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
            roomSnapshotsByIp[cleanIp] ?: _snapshotFlow.value.copy(
                tvName = WirelessTvCastEngine.friendlyTvName(cleanIp, cleanIp)
            )
        } else {
            _snapshotFlow.value
        }
        val next = base.copy(aiConciergeCard = card, clockStr = nowClockStr())
        mouseCursorByIp[cleanIp]?.takeIf { it.visible }?.let { mc ->
            val channels = cachedTvChannels.ifEmpty { YouTubeAndLiveTvCatalogEngine.builtInChannels }
            val matches = DuyTvLiveSyncEngine.peekCachedHub().liveMatches
            val hit = hitTestProjectedTvMouseDetailed(next, mc.x, mc.y, channels, matches)
            mouseCursorByIp[cleanIp] = mc.copy(hoverLabel = hit.hoverLabel, specialZone = hit.specialZone, updatedAtMs = System.currentTimeMillis())
        }
        updateDashboardSnapshot(appCtx, next, triggerZeroAppRefresh = false, explicitTargetIp = cleanIp)
        if (projectNowIfNotPlayingVideo && cleanIp.isNotEmpty() && cleanIp != WirelessTvCastEngine.LOCAL_HOST_IP && !_isPresentationMountedFlow.value) {
            scope.launch {
                val tvName = WirelessTvCastEngine.friendlyTvName(cleanIp, cleanIp)
                pushDashboardFrameToWifiTv(appCtx, cleanIp, tvName, forceReload = true)
            }
        }
    }

    internal fun computeStructuralFrameHash(
        snap: TvDashboardSnapshot,
        wpIdx: Int,
        matchCount: Int,
        mc: TvMouseCursor? = null
    ): Int {
        var h = 17
        h = 31 * h + snap.activeTabIdx
        h = 31 * h + snap.selectedFilterIdx
        h = 31 * h + snap.homeRow
        h = 31 * h + snap.homeCol
        h = 31 * h + snap.cursor.zone.hashCode()
        h = 31 * h + snap.cursor.contentIndex
        h = 31 * h + snap.cursor.filterIndex
        h = 31 * h + snap.digitBuffer.hashCode()
        h = 31 * h + wpIdx
        h = 31 * h + (if (matchCount > 0) 1 else 0)
        h = 31 * h + snap.cards.size
        h = 31 * h + (snap.aiConciergeCard?.hashCode() ?: 0)
        val mcVis = mc != null && mc.visible && (System.currentTimeMillis() - mc.updatedAtMs < 45_000L)
        // Never hash mouse cursor position/hover — CastV2 Default Media Receiver clears screen to BLACK while decoding each LOAD JPEG!
        h = 31 * h + if (mcVis) 1 else 0
        return h
    }

    private fun scheduleDebouncedZeroAppRefresh(context: Context, targetTvIp: String = "") {
        val appCtx = context.applicationContext
        val ip = targetTvIp.trim().ifEmpty { WirelessTvCastEngine.getActiveTargetIp(appCtx) }
        if (ip.isEmpty() || ip == WirelessTvCastEngine.LOCAL_HOST_IP) return
        roomDebounceJobsByIp[ip]?.cancel()
        val job = scope.launch {
            delay(280L)
            if (!_isPresentationMountedFlow.value) {
                pushDashboardFrameToWifiTv(appCtx, ip, forceReload = false)
            }
        }
        roomDebounceJobsByIp[ip] = job
        debounceCastJob = job
    }

    suspend fun projectDashboardToWifiTvNow(
        context: Context,
        explicitTargetIp: String? = null,
        explicitTargetName: String? = null,
        abortIfReceiverBusy: Boolean = false
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(context)
        val tvName = explicitTargetName?.trim()?.takeIf { it.isNotBlank() }
            ?: if (ip == WirelessTvCastEngine.getActiveTargetIp(context)) WirelessTvCastEngine.getActiveTargetName(context)
            else WirelessTvCastEngine.friendlyTvName(ip, ip)
        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP || ip.isBlank()) {
            return@withContext false to "⚠️ Hãy chọn Tivi Wi-Fi (SHIELD TV / Tivi SHARP) trước khi chiếu giao diện lên Tivi!"
        }
        ZeroAppTvCasterEngine.ensureServerRunning(context)
        appContextRef = context.applicationContext
        ensureScenicDataWarmedAsync(context.applicationContext)
        if (DuyTvLiveSyncEngine.peekCachedHub().liveMatches.isEmpty()) {
            kotlinx.coroutines.withTimeoutOrNull(2600L) {
                runCatching { DuyTvLiveSyncEngine.fetchLiveHub(context.applicationContext, forceRefresh = true) }
            }
        }
        if (!roomSnapshotsByIp.containsKey(ip)) {
            roomSnapshotsByIp[ip] = _snapshotFlow.value.copy(tvName = tvName, activeTabIdx = 0, homeRow = 0, homeCol = 0)
        }
        val ok = pushDashboardFrameToWifiTv(context, ip, tvName, forceReload = true, abortIfReceiverBusy = abortIfReceiverBusy)
        if (ok) {
            projectedMenuIps.add(ip)
            if (ip == WirelessTvCastEngine.getActiveTargetIp(context)) {
                _isZeroAppMenuProjectedFlow.value = true
            }
            true to "📺 Đã truyền màn hình DUYTV 1080p gốc (Truyền hình · Lịch bóng đá · Ứng dụng) lên $tvName!"
        } else {
            false to "⚠️ Chưa chiếu được lên $tvName — kiểm tra Tivi đã bật cùng mạng Wi-Fi chưa"
        }
    }

    private suspend fun pushDashboardFrameToWifiTv(
        context: Context,
        targetIp: String,
        targetTvName: String = "DuyTV Cinema Glass",
        forceReload: Boolean = false,
        abortIfReceiverBusy: Boolean = false
    ): Boolean {
        if (targetIp == WirelessTvCastEngine.LOCAL_HOST_IP || targetIp.isBlank()) return false
        val snap = roomSnapshotsByIp[targetIp] ?: _snapshotFlow.value
        val mc = mouseCursorByIp[targetIp]
        val structHash = computeStructuralFrameHash(snap, activeWallpaperIdx, DuyTvLiveSyncEngine.peekCachedHub().liveMatches.size, mc)
        val now = System.currentTimeMillis()
        val prevHash = lastPushedStructuralHashByIp[targetIp]
        val prevAt = lastPushedAtMsByIp[targetIp] ?: 0L
        // Chống chớp tuyệt đối: nếu cấu trúc màn hình Tivi chưa đổi (chỉ nhảy đồng hồ/bộ đếm nền), KHÔNG bắn lại CastV2 LOAD!
        if (!forceReload && projectedMenuIps.contains(targetIp) && prevHash != null && prevHash == structHash && (now - prevAt) < 260_000L) {
            return true
        }
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) ?: return false
        val seq = seqCounter.incrementAndGet()
        val imgUrl = "http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/tvbox-screen.jpg?tv=$targetIp&v=$seq&sig=${DuyBoxWebControlCenter.getOrCreateCastMediaToken(context)}"
        ZeroAppTvCasterEngine.updateWebReceiverMedia(imgUrl, isPhoto = true, title = "DUYTV Cinema Glass ($targetTvName)", targetTvIp = targetIp)
        val ok = GoogleCastV2Client.castMediaViaDefaultReceiver(
            hostIp = targetIp,
            mediaUrl = imgUrl,
            title = "DUYTV Cinema Glass · $targetTvName",
            explicitMimeType = "image/jpeg",
            isLiveStream = false,
            abortIfReceiverBusy = abortIfReceiverBusy
        )
        if (ok) {
            projectedMenuIps.add(targetIp)
            lastPushedStructuralHashByIp[targetIp] = structHash
            lastPushedAtMsByIp[targetIp] = now
        }
        return ok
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
            .firstOrNull { it.displayId != myDisplayId && DuyBoxDexHybridEngine.isTrueExternalTvOrDexDisplay(it) }
            ?: dm.displays.firstOrNull { d ->
                d.displayId != myDisplayId && DuyBoxDexHybridEngine.isTrueExternalTvOrDexDisplay(d)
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
            DuyBoxDexHybridEngine.applyOptimalDexTvWindowMode(window, display)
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

    // ==================== BỘ VẼ MÀN HÌNH TIVI & SHIELD GỐC 16:9 HD (1280x720 ARGB_8888) — 3 KỆ KÍNH NỔI + ẢNH NỀN PHONG CẢNH MÙA/BING + LOGO ĐÀI THẬT ====================

    @Volatile private var cachedTvChannels: List<YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem> =
        YouTubeAndLiveTvCatalogEngine.builtInChannels
    @Volatile private var cachedFeaturedMovies: List<DuyBoxMovieCatalogEngine.MovieSummary> = emptyList()
    @Volatile private var scenicWarmStarted: Boolean = false

    private val SCENIC_FALLBACK_WALLPAPERS: List<Pair<String, String>> = listOf(
        "Rừng Thông & Núi Tuyết Mùa Đông" to "",
        "Cực Quang Đêm Đông 4K" to "https://images.unsplash.com/photo-1531366936337-7c912a4589a7?auto=format&fit=crop&w=1280&q=82",
        "Rừng Tuyết Trắng Bình Minh" to "https://images.unsplash.com/photo-1482517967863-00e15c9b44be?auto=format&fit=crop&w=1280&q=82",
        "Vịnh Hạ Long Sớm Mai" to "https://images.unsplash.com/photo-1528127269322-539801943592?auto=format&fit=crop&w=1280&q=82",
        "Hoa Anh Đào Xuân Nở Rộ" to "https://images.unsplash.com/photo-1522383225653-ed111181a951?auto=format&fit=crop&w=1280&q=82"
    )

    private fun ensureScenicDataWarmedAsync(context: Context) {
        appContextRef = context.applicationContext
        if (scenicWarmStarted) return
        scenicWarmStarted = true
        scope.launch {
            runCatching {
                val fullCh = YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
                if (fullCh.isNotEmpty()) cachedTvChannels = fullCh
            }
            runCatching { DuyTvLiveSyncEngine.fetchLiveHub(context.applicationContext, forceRefresh = false) }
            runCatching {
                val movies = DuyBoxMovieCatalogEngine.fetchMoviesByCategory(DuyBoxMovieCatalogEngine.MovieCategory.THEATER)
                if (movies.isNotEmpty()) {
                    cachedFeaturedMovies = movies.take(8)
                    DuyBoxMovieCatalogEngine.preloadTopPostersForTv(cachedFeaturedMovies, limit = 4)
                }
            }
            if (!bingWallpaperFetched) {
                bingWallpaperFetched = true
                runCatching {
                    val req = okhttp3.Request.Builder()
                        .url("https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=5&mkt=en-US")
                        .header("User-Agent", "Mozilla/5.0")
                        .get()
                        .build()
                    ZeroAppTvCasterEngine.publicHttpClient.newCall(req).execute().use { res ->
                        if (res.isSuccessful) {
                            val raw = res.body?.string().orEmpty()
                            if (!ZeroAppTvCasterEngine.isIspHtmlBlockPageResponse(res.header("Content-Type"), raw)) {
                                val arr = JSONObject(raw).optJSONArray("images")
                                val list = mutableListOf<Pair<String, String>>()
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val o = arr.optJSONObject(i) ?: continue
                                        val ub = o.optString("urlbase", "").trim()
                                        val full = if (ub.startsWith("/")) "https://www.bing.com${ub}_1920x1080.jpg" else ""
                                        val title = o.optString("title", "").trim().ifBlank { "Ảnh Đẹp Hôm Nay" }
                                        if (full.isNotEmpty()) list.add("Bing Hôm Nay · $title" to full)
                                    }
                                }
                                if (list.isNotEmpty()) {
                                    cachedBingUrls = list
                                    downloadAndApplyScenicWallpaper(context.applicationContext, list[0].first, list[0].second)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun decodeSampledWallpaper(bytes: ByteArray, reqW: Int = 1920, reqH: Int = 1080): Bitmap? {
        if (bytes.isEmpty() || bytes.size > 12 * 1024 * 1024) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while ((bounds.outWidth / (sample * 2)) >= reqW && (bounds.outHeight / (sample * 2)) >= reqH) {
            sample *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
    }

    private fun createScenicBackdropBundle(title: String, scenic: Bitmap): ScenicBackdropBundle {
        val (blurred, blurUs) = buildBlurredBackdrop(scenic)
        lastBackdropBlurBuildMicros = blurUs
        return ScenicBackdropBundle(title = title, scenic = scenic, blurred = blurred, buildBlurMicros = blurUs)
    }

    private fun downloadAndApplyScenicWallpaper(context: Context, title: String, url: String): Boolean {
        if (url.isBlank()) {
            val defBundle = decodeDefaultScenicBackdrop(context, title)
            if (defBundle != null) {
                cachedBackdropRef.set(defBundle)
                encodedJpegCacheByIp.clear()
                return true
            }
            return false
        }
        return try {
            val req = okhttp3.Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0")
                .get()
                .build()
            val bytes = ZeroAppTvCasterEngine.publicHttpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) null
                else {
                    val ct = res.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                    if (ct.contains("text/html")) null else res.body?.bytes()
                }
            } ?: return false
            val raw = decodeSampledWallpaper(bytes) ?: return false
            val composited = buildCompositedScenicBackdrop(raw)
            if (raw != composited) raw.recycle()
            cachedBackdropRef.set(createScenicBackdropBundle(title, composited))
            encodedJpegCacheByIp.clear()
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun rotateScenicWallpaper(context: Context, targetTvIp: String = ""): String = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val pool = cachedBingUrls + SCENIC_FALLBACK_WALLPAPERS
        activeWallpaperIdx = (activeWallpaperIdx + 1) % pool.size
        val (title, url) = pool[activeWallpaperIdx]
        downloadAndApplyScenicWallpaper(appCtx, title, url)
        val ip = targetTvIp.trim().ifEmpty { WirelessTvCastEngine.getActiveTargetIp(appCtx) }
        if (ip.isNotEmpty() && ip != WirelessTvCastEngine.LOCAL_HOST_IP) {
            scheduleDebouncedZeroAppRefresh(appCtx, ip)
        }
        "🖼️ Đã đổi cảnh nền Tivi: $title"
    }

    private fun buildCompositedScenicBackdrop(src: Bitmap): Bitmap {
        val w = 1920
        val h = 1080
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        // Center-crop 16:9 Full HD 1920x1080 chuẩn điện ảnh
        val scale = kotlin.math.max(w.toFloat() / src.width.toFloat(), h.toFloat() / src.height.toFloat())
        val dw = src.width * scale
        val dh = src.height * scale
        val dx = (w - dw) / 2f
        val dy = (h - dh) / 2f
        c.drawBitmap(src, null, RectF(dx, dy, dx + dw, dy + dh), p)

        // Lớp phủ kính trong suốt Cinema Crystal Glass: giữ sáng rõ phong cảnh từ đỉnh xuống tận đáy màn hình để 3 kệ icon kính mờ xuyên thấu đẹp tự nhiên!
        p.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                0x80050914.toInt(),
                0x14050914,
                0x1E050914,
                0x36040812,
                0x5C03060E
            ),
            floatArrayOf(0f, 0.20f, 0.50f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = LinearGradient(
            0f, 0f, w * 0.52f, 0f,
            0x5A050914,
            0x00000000,
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null

        // Hạt tuyết/bokeh mùa lễ hội tinh tế cố định theo seed (y hệt SeasonalParticleOverlay của HomeScreen.kt, 0 đổi hash gây chớp!)
        val rng = java.util.Random(20261219L)
        p.style = Paint.Style.FILL
        for (i in 0 until 42) {
            val sx = rng.nextFloat() * w
            val sy = rng.nextFloat() * (h * 0.68f)
            val sr = 1.6f + rng.nextFloat() * 3.0f
            val alpha = 28 + rng.nextInt(52)
            p.color = (alpha shl 24) or 0x00FFFFFF
            c.drawCircle(sx, sy, sr, p)
        }
        return out
    }

    private fun buildBlurredBackdrop(src: Bitmap): Pair<Bitmap, Long> {
        val t0 = System.nanoTime()
        val bw = 240
        val bh = 135
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val mid = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        Canvas(mid).drawBitmap(src, null, RectF(0f, 0f, 480f, 270f), p)
        val small = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        Canvas(small).drawBitmap(mid, null, RectF(0f, 0f, bw.toFloat(), bh.toFloat()), p)
        mid.recycle()

        val pix = IntArray(bw * bh)
        val tmp = IntArray(bw * bh)
        small.getPixels(pix, 0, bw, 0, 0, bw, bh)
        // 3-pass separable radius-2 box blur at 1/8 scale (~20px effective blur radius at 1920x1080; computed once per wallpaper load, 0 us on cached frames)
        repeat(3) {
            for (y in 0 until bh) {
                val row = y * bw
                for (x in 0 until bw) {
                    var sr = 0
                    var sg = 0
                    var sb = 0
                    for (k in -2..2) {
                        val c = pix[row + (x + k).coerceIn(0, bw - 1)]
                        sr += (c ushr 16) and 0xFF
                        sg += (c ushr 8) and 0xFF
                        sb += c and 0xFF
                    }
                    tmp[row + x] = (0xFF shl 24) or ((sr / 5) shl 16) or ((sg / 5) shl 8) or (sb / 5)
                }
            }
            for (x in 0 until bw) {
                for (y in 0 until bh) {
                    var sr = 0
                    var sg = 0
                    var sb = 0
                    for (k in -2..2) {
                        val c = tmp[(y + k).coerceIn(0, bh - 1) * bw + x]
                        sr += (c ushr 16) and 0xFF
                        sg += (c ushr 8) and 0xFF
                        sb += c and 0xFF
                    }
                    pix[y * bw + x] = (0xFF shl 24) or ((sr / 5) shl 16) or ((sg / 5) shl 8) or (sb / 5)
                }
            }
        }
        small.setPixels(pix, 0, bw, 0, 0, bw, bh)
        val elapsedUs = ((System.nanoTime() - t0) / 1_000L).coerceAtLeast(1L)
        return small to elapsedUs
    }

    private fun drawFrostedCrystalCard(
        canvas: Canvas,
        paint: Paint,
        blurredBackdrop: Bitmap?,
        rect: RectF,
        cornerRadius: Float,
        topTintArgb: Int,
        botTintArgb: Int,
        borderTopArgb: Int,
        borderBotArgb: Int,
        borderWidth: Float
    ) {
        val save = canvas.save()
        val clipPath = Path().apply { addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW) }
        canvas.clipPath(clipPath)
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFFFFF.toInt()
        paint.shader = null
        if (blurredBackdrop != null && !blurredBackdrop.isRecycled) {
            val sx = blurredBackdrop.width / 1920f
            val sy = blurredBackdrop.height / 1080f
            val srcRect = Rect(
                (rect.left * sx).toInt().coerceIn(0, blurredBackdrop.width - 1),
                (rect.top * sy).toInt().coerceIn(0, blurredBackdrop.height - 1),
                kotlin.math.ceil((rect.right * sx).toDouble()).toInt().coerceIn(1, blurredBackdrop.width),
                kotlin.math.ceil((rect.bottom * sy).toDouble()).toInt().coerceIn(1, blurredBackdrop.height)
            )
            canvas.drawBitmap(blurredBackdrop, srcRect, rect, paint)
        }
        paint.shader = LinearGradient(rect.left, rect.top, rect.left, rect.bottom, topTintArgb, botTintArgb, Shader.TileMode.CLAMP)
        canvas.drawRect(rect, paint)
        // Top liquid-glass specular reflection
        paint.shader = LinearGradient(
            rect.left,
            rect.top,
            rect.left,
            rect.top + rect.height() * 0.42f,
            0x28FFFFFF,
            0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(rect.left, rect.top, rect.right, rect.top + rect.height() * 0.42f, paint)
        paint.shader = null
        canvas.restoreToCount(save)

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = borderWidth
        paint.shader = LinearGradient(rect.left, rect.top, rect.left, rect.bottom, borderTopArgb, borderBotArgb, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
        paint.shader = null
        paint.style = Paint.Style.FILL
    }

    private fun decodeDefaultScenicBackdrop(context: Context?, title: String = DEFAULT_WALLPAPER_TITLE): ScenicBackdropBundle? {
        val ctx = context ?: appContextRef ?: return null
        return try {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val raw = BitmapFactory.decodeResource(ctx.resources, com.duytv.duybox.R.drawable.wallpaper_default, opts)
                ?: return null
            val out = buildCompositedScenicBackdrop(raw)
            if (raw != out) raw.recycle()
            createScenicBackdropBundle(title, out)
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveChannelLogoSlug(idOrTitle: String): String {
        val s = DuyAiBrainEngine.foldVietnamese(idOrTitle).replace(" ", "")
        return when {
            s.contains("sctvphim") || s.contains("sctvpth") -> "sctvpth"
            s.contains("sctv16") -> "sctv16"
            s.contains("sctv14") -> "sctv14"
            s.contains("sctv9") -> "sctv9"
            s.contains("sctv6") -> "sctv6"
            s.contains("sctv4") -> "sctv4"
            s.contains("sctv2") -> "sctv2"
            s.contains("vtv1") -> "vtv1"
            s.contains("vtv2") -> "vtv2"
            s.contains("vtv3") -> "vtv3"
            s.contains("vtv4") -> "vtv4"
            s.contains("vtv5") -> "vtv5"
            s.contains("vtv7") -> "vtv7"
            s.contains("vtv8") -> "vtv8"
            s.contains("vtv9") -> "vtv9"
            s.contains("htv1") -> "htv1"
            s.contains("htv2") -> "htv2"
            s.contains("htv3") -> "htv3"
            s.contains("htv7") -> "htv7"
            s.contains("htv9") -> "htv9"
            s.contains("thvl1") || s.contains("vinhlong1") -> "thvl1"
            s.contains("thvl2") || s.contains("vinhlong2") -> "thvl2"
            s.contains("thvl3") || s.contains("vinhlong3") -> "thvl3"
            s.contains("thvl4") || s.contains("vinhlong4") -> "thvl4"
            s.contains("antv") -> "antv"
            s.contains("qpvn") -> "qpvn"
            s.contains("hanoi1") -> "hanoi1"
            s.contains("danang") -> "danang1"
            s.contains("cantho") -> "cantho"
            s.contains("dongthap") -> "dongthap"
            s.contains("nghean") -> "nghean"
            else -> ""
        }
    }

    internal fun loadChannelLogoForCompose(context: Context?, idOrTitle: String): Pair<Bitmap?, Boolean> {
        val slug = resolveChannelLogoSlug(idOrTitle)
        val bmp = loadChannelLogoBitmap(context, idOrTitle)
        return bmp to slug.startsWith("sctv", ignoreCase = true)
    }

    private fun loadChannelLogoBitmap(context: Context?, idOrTitle: String): Bitmap? {
        val slug = resolveChannelLogoSlug(idOrTitle)
        if (slug.isEmpty()) return null
        channelLogoCache[slug]?.takeIf { !it.isRecycled }?.let { return it }
        val ctx = context ?: appContextRef ?: return null
        return try {
            ctx.assets.open("logos/$slug.png").use { inp ->
                BitmapFactory.decodeStream(inp)?.also { bmp ->
                    channelLogoCache[slug] = bmp
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    // --- Lịch Âm Dương & Mùa Việt Nam Chuẩn DuyLauncher (Tivi & SHIELD Gốc) ---
    private fun jdFromDate(d: Int, m: Int, y: Int): Int {
        val a = (14 - m) / 12
        val y2 = y + 4800 - a
        val m2 = m + 12 * a - 3
        return d + (153 * m2 + 2) / 5 + 365 * y2 + y2 / 4 - y2 / 100 + y2 / 400 - 32045
    }

    private fun getNewMoonDay(k: Int, tz: Double = 7.0): Int {
        val pi = 3.141592653589793
        val dr = pi / 180.0
        val t = k / 1236.85
        val t2 = t * t
        val t3 = t2 * t
        var jd1 = 2415020.75933 + 29.53058868 * k + 0.0001178 * t2 - 0.000000155 * t3
        jd1 += 0.00033 * kotlin.math.sin((166.56 + 132.87 * t - 0.009173 * t2) * dr)
        val m = 359.2242 + 29.10535608 * k - 0.0000333 * t2 - 0.00000347 * t3
        val mpr = 306.0253 + 385.81691806 * k + 0.0107306 * t2 + 0.00001236 * t3
        val f = 21.2964 + 390.67050646 * k - 0.0016528 * t2 - 0.00000239 * t3
        var c1 = (0.1734 - 0.000393 * t) * kotlin.math.sin(m * dr) + 0.0021 * kotlin.math.sin(2.0 * dr * m)
        c1 -= 0.4068 * kotlin.math.sin(mpr * dr) - 0.0161 * kotlin.math.sin(2.0 * dr * mpr)
        c1 -= 0.0004 * kotlin.math.sin(3.0 * dr * mpr)
        c1 += 0.0104 * kotlin.math.sin(2.0 * dr * f) - 0.0051 * kotlin.math.sin((m + mpr) * dr)
        c1 -= 0.0074 * kotlin.math.sin((m - mpr) * dr) + 0.0004 * kotlin.math.sin((2.0 * f + m) * dr)
        c1 -= 0.0004 * kotlin.math.sin((2.0 * f - m) * dr) - 0.0006 * kotlin.math.sin((2.0 * f + mpr) * dr)
        c1 += 0.0010 * kotlin.math.sin((2.0 * f - mpr) * dr) + 0.0005 * kotlin.math.sin((2.0 * mpr + m) * dr)
        val deltat = if (t < -11) 0.001 + 0.000839 * t + 0.0002261 * t2 else -0.000078 + 0.000014 * t
        return kotlin.math.floor(jd1 + c1 - deltat + 0.5 + tz / 24.0).toInt()
    }

    private fun getSunLongitude(jdn: Int, tz: Double = 7.0): Int {
        val pi = 3.141592653589793
        val dr = pi / 180.0
        val t = (jdn - 2451545.0 + 0.5 - tz / 24.0) / 36525.0
        val l0 = 280.46645 + 36000.76983 * t + 0.0003032 * t * t
        val m = 357.52910 + 35999.05030 * t - 0.0001559 * t * t
        val c = (1.914600 - 0.004817 * t) * kotlin.math.sin(m * dr) +
            0.019993 * kotlin.math.sin(2.0 * m * dr) + 0.000290 * kotlin.math.sin(3.0 * m * dr)
        var theta = l0 + c
        theta -= 360.0 * kotlin.math.floor(theta / 360.0)
        return kotlin.math.floor(theta / 30.0).toInt()
    }

    private fun getLunarMonth11(yy: Int, tz: Double = 7.0): Int {
        val off = jdFromDate(31, 12, yy) - 2415021
        val k = kotlin.math.floor(off / 29.530588853).toInt()
        var nm = getNewMoonDay(k, tz)
        if (getSunLongitude(nm, tz) >= 9) nm = getNewMoonDay(k - 1, tz)
        return nm
    }

    private fun getLeapMonthOffset(a11: Int, tz: Double = 7.0): Int {
        val k = kotlin.math.floor((a11 - 2415021.076998695) / 29.530588853 + 0.5).toInt()
        var last: Int
        var i = 1
        var arc = getSunLongitude(getNewMoonDay(k + i, tz), tz)
        do {
            last = arc
            i++
            arc = getSunLongitude(getNewMoonDay(k + i, tz), tz)
        } while (arc != last && i < 14)
        return i - 1
    }

    internal fun convertSolarToLunarExact(dd: Int, mm: Int, yy: Int, tz: Double = 7.0): Pair<Int, Int> {
        val dayNumber = jdFromDate(dd, mm, yy)
        val k = kotlin.math.floor((dayNumber - 2415021.076998695) / 29.530588853).toInt()
        var monthStart = getNewMoonDay(k + 1, tz)
        if (monthStart > dayNumber) monthStart = getNewMoonDay(k, tz)
        var a11 = getLunarMonth11(yy, tz)
        var b11 = a11
        if (a11 >= monthStart) {
            a11 = getLunarMonth11(yy - 1, tz)
        } else {
            b11 = getLunarMonth11(yy + 1, tz)
        }
        val lDay = dayNumber - monthStart + 1
        val diff = kotlin.math.floor((monthStart - a11) / 29.0).toInt()
        var lMonth = diff + 11
        if (b11 - a11 > 365) {
            val leapOffset = getLeapMonthOffset(a11, tz)
            if (diff >= leapOffset) lMonth = diff + 10
        }
        if (lMonth > 12) lMonth -= 12
        return lDay to lMonth
    }

    private val CAN_VI = arrayOf("Giáp", "Ất", "Bính", "Đinh", "Mậu", "Kỷ", "Canh", "Tân", "Nhâm", "Quý")
    private val CHI_VI = arrayOf("Tý", "Sửu", "Dần", "Mão", "Thìn", "Tỵ", "Ngọ", "Mùi", "Thân", "Dậu", "Tuất", "Hợi")
    private val ZODIAC_VI = arrayOf(
        "Năm Chuột", "Năm Trâu", "Năm Hổ", "Năm Mèo", "Năm Rồng", "Năm Rắn",
        "Năm Ngựa", "Năm Dê", "Năm Khỉ", "Năm Gà", "Năm Chó", "Năm Heo"
    )
    private val LUNAR_MONTH_VI = arrayOf(
        "", "Giêng", "Hai", "Ba", "Tư", "Năm", "Sáu", "Bảy", "Tám", "Chín", "Mười", "Mười Một", "Chạp"
    )
    private val DAILY_QUOTES_VI = listOf(
        "Yêu thương cho đi là yêu thương còn mãi.",
        "Gia đình là nơi cuộc sống bắt đầu và yêu thương không bao giờ kết thúc.",
        "Bình yên không ở đâu xa, bình yên ở ngay mái nhà thân thương.",
        "Mỗi ngày mới là một món quà quý giá để trân trọng và sẻ chia.",
        "Hạnh phúc giản dị nhất là bữa cơm ấm áp bên những người thương yêu.",
        "Nhà là bến đỗ bình yên nhất sau mọi hành trình dài rộng.",
        "Nụ cười của người thân là ánh nắng đẹp nhất trong ngôi nhà.",
        "Sống chậm lại một nhịp để cảm nhận trọn vẹn hương vị của bốn mùa.",
        "Mùa nào cũng đẹp khi lòng người ngập tràn hy vọng và bình an."
    )

    data class ProjectedLuxuryAtmosphere(
        val seasonBadgeShort: String,
        val kickerUpper: String,
        val solarFormatted: String,
        val lunarCanChiFormatted: String,
        val lunarShortBadge: String,
        val solarDayNum: String,
        val dowFormatted: String,
        val solarMonthNum: Int,
        val greetingFormatted: String,
        val quoteFormatted: String,
        val countdownTitle: String,
        val countdownDays: String,
        val countdownHours: String,
        val countdownMinutes: String,
        val countdownProgress: Float,
        val countdownLeftSub: String,
        val countdownRightSub: String,
        val phaseAccentArgb: Int,
        val phaseTintArgb: Int
    )

    private fun canChiYearVi(lunarYear: Int): String {
        val can = CAN_VI[((lunarYear + 6) % 10 + 10) % 10]
        val chi = CHI_VI[((lunarYear + 8) % 12 + 12) % 12]
        return "$can $chi"
    }

    private fun zodiacYearVi(lunarYear: Int): String =
        ZODIAC_VI[((lunarYear + 8) % 12 + 12) % 12]

    private fun findSolarOfLunarDate(targetDay: Int, targetMonth: Int, approxSolarYear: Int): java.util.Calendar? {
        val tz = TimeZone.getTimeZone("GMT+7")
        val c = java.util.Calendar.getInstance(tz).apply {
            set(approxSolarYear, java.util.Calendar.JANUARY, 1, 0, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        for (step in 0 until 430) {
            val d = c.get(java.util.Calendar.DAY_OF_MONTH)
            val m = c.get(java.util.Calendar.MONTH) + 1
            val y = c.get(java.util.Calendar.YEAR)
            val (ld, lm) = convertSolarToLunarExact(d, m, y)
            if (ld == targetDay && lm == targetMonth) return c.clone() as java.util.Calendar
            c.add(java.util.Calendar.DAY_OF_MONTH, 1)
        }
        return null
    }

    fun buildProjectedLuxuryAtmosphere(nowMs: Long = System.currentTimeMillis()): ProjectedLuxuryAtmosphere {
        val tz = TimeZone.getTimeZone("GMT+7")
        val cal = java.util.Calendar.getInstance(tz).apply { timeInMillis = nowMs }
        val dd = cal.get(java.util.Calendar.DAY_OF_MONTH)
        val mm = cal.get(java.util.Calendar.MONTH) + 1
        val yy = cal.get(java.util.Calendar.YEAR)
        val hr = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val min = cal.get(java.util.Calendar.MINUTE)
        val totalMin = hr * 60 + min

        val dow = when (cal.get(java.util.Calendar.DAY_OF_WEEK)) {
            java.util.Calendar.MONDAY -> "Thứ Hai"
            java.util.Calendar.TUESDAY -> "Thứ Ba"
            java.util.Calendar.WEDNESDAY -> "Thứ Tư"
            java.util.Calendar.THURSDAY -> "Thứ Năm"
            java.util.Calendar.FRIDAY -> "Thứ Sáu"
            java.util.Calendar.SATURDAY -> "Thứ Bảy"
            else -> "Chủ Nhật"
        }
        val solarFormatted = "$dow, $dd tháng $mm, $yy"
        val (lDay, lMonth) = convertSolarToLunarExact(dd, mm, yy)
        val lunarYear = if (lMonth >= 11 && mm <= 3) yy - 1 else yy
        val curCanChi = canChiYearVi(lunarYear)
        val lMonthName = LUNAR_MONTH_VI.getOrElse(lMonth.coerceIn(1, 12)) { lMonth.toString() }
        val lunarCanChiFormatted = "Âm lịch: ngày $lDay tháng $lMonthName năm $curCanChi"
        val lunarShortBadge = "Âm lịch %02d/%02d · %s".format(Locale.US, lDay, lMonth, curCanChi)

        val (phaseLabel, greeting, phaseTint) = when {
            totalMin in 300 until 420 -> Triple("BÌNH MINH", "Chào bình minh mới tốt lành.", 0x26FB7185)
            totalMin in 420 until 690 -> Triple("BUỔI SÁNG", "Chào buổi sáng tràn đầy năng lượng.", 0x2238BDF8)
            totalMin in 690 until 1020 -> Triple("BUỔI CHIỀU", "Chào buổi chiều thư thái.", 0x22F59E0B)
            totalMin in 1020 until 1125 -> Triple("HOÀNG HÔN", "Chào hoàng hôn ấm áp bên gia đình.", 0x28F97316)
            else -> Triple("ĐÊM BÌNH YÊN", "Chúc buổi tối bình yên & thư giãn.", 0x2638BDF8)
        }

        val isTet = (lMonth == 12 && lDay >= 23) || (lMonth == 1 && lDay <= 10)
        val isNoel = (mm == 12 && dd in 15..26)
        val isMidAutumn = (lMonth == 8 && lDay in 12..16)

        val (seasonShort, accentArgb) = when {
            isTet -> "TẾT $curCanChi · $phaseLabel" to 0xFFFACC15.toInt()
            isNoel -> "GIÁNG SINH · $phaseLabel" to 0xFFFB7185.toInt()
            isMidAutumn -> "TRUNG THU · $phaseLabel" to 0xFFFBBF24.toInt()
            mm in 2..4 -> "MÙA XUÂN · $phaseLabel" to 0xFFFACC15.toInt()
            mm in 5..7 -> "MÙA HẠ · $phaseLabel" to 0xFF38BDF8.toInt()
            mm in 8..10 -> "MÙA THU · $phaseLabel" to 0xFFF59E0B.toInt()
            else -> "MÙA ĐÔNG · $phaseLabel" to 0xFF7DD3FC.toInt()
        }

        val upcomingTetLunarYear = if (lMonth >= 10 || mm >= 11 || (mm <= 2 && lMonth >= 11)) lunarYear + 1 else yy + 1
        val tetSearchYear = if (mm >= 11) yy + 1 else if (mm <= 2 && lMonth >= 11) yy else yy + 1
        val tetCal = findSolarOfLunarDate(1, 1, tetSearchYear) ?: findSolarOfLunarDate(1, 1, yy + 1)

        data class FestMilestone(val title: String, val targetMs: Long, val spanDays: Int, val leftSub: String, val rightSub: String, val kicker: String)
        val fests = mutableListOf<FestMilestone>()
        if (tetCal != null && tetCal.timeInMillis > nowMs - 2 * 86_400_000L) {
            val tetCc = canChiYearVi(upcomingTetLunarYear)
            val tetZod = zodiacYearVi(upcomingTetLunarYear)
            val eve = (tetCal.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_MONTH, -1) }
            val eveStr = "%02d/%02d".format(Locale.US, eve.get(java.util.Calendar.DAY_OF_MONTH), eve.get(java.util.Calendar.MONTH) + 1)
            val m1Dow = when (tetCal.get(java.util.Calendar.DAY_OF_WEEK)) {
                java.util.Calendar.MONDAY -> "Thứ Hai"
                java.util.Calendar.TUESDAY -> "Thứ Ba"
                java.util.Calendar.WEDNESDAY -> "Thứ Tư"
                java.util.Calendar.THURSDAY -> "Thứ Năm"
                java.util.Calendar.FRIDAY -> "Thứ Sáu"
                java.util.Calendar.SATURDAY -> "Thứ Bảy"
                else -> "Chủ Nhật"
            }
            val m1Str = "%s, %02d/%02d/%d".format(Locale.US, m1Dow, tetCal.get(java.util.Calendar.DAY_OF_MONTH), tetCal.get(java.util.Calendar.MONTH) + 1, tetCal.get(java.util.Calendar.YEAR))
            val leftLabel = if (mm == 12 && dd <= 25) {
                val noelLeft = (25 - dd).coerceAtLeast(0)
                if (noelLeft == 0) "🎄 Giáng Sinh Hôm Nay" else "🎄 Noel 25/12 (${noelLeft}N) · Giao thừa: $eveStr"
            } else "Giao thừa: $eveStr"
            fests.add(
                FestMilestone(
                    title = "Đếm ngược đến Tết $tetCc",
                    targetMs = tetCal.timeInMillis,
                    spanDays = 75,
                    leftSub = leftLabel,
                    rightSub = "Mùng 1: $m1Str",
                    kicker = "XUÂN ${tetCc.uppercase(Locale.ROOT)} ${tetCal.get(java.util.Calendar.YEAR)} · ${tetZod.uppercase(Locale.ROOT)}"
                )
            )
        }
        findSolarOfLunarDate(10, 3, yy)?.takeIf { it.timeInMillis > nowMs }?.let { gt ->
            val dStr = "%02d/%02d/%d".format(Locale.US, gt.get(java.util.Calendar.DAY_OF_MONTH), gt.get(java.util.Calendar.MONTH) + 1, yy)
            fests.add(FestMilestone("Đếm ngược Giỗ Tổ Hùng Vương", gt.timeInMillis, 45, "Mùng 10/3 Âm lịch", "Dương lịch: $dStr", "MÙA XUÂN $yy · HƯỚNG VỀ ĐẤT TỔ"))
        }
        java.util.Calendar.getInstance(tz).apply { set(yy, java.util.Calendar.APRIL, 30, 0, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }
            .takeIf { it.timeInMillis > nowMs }?.let { d304 ->
                fests.add(FestMilestone("Đếm ngược Đại Lễ 30/04", d304.timeInMillis, 40, "30/04 Thống Nhất", "01/05 Quốc Tế Lao Động", "MÙA HẠ $yy · NGÀY HỘI NON SÔNG"))
            }
        findSolarOfLunarDate(15, 8, yy)?.takeIf { it.timeInMillis > nowMs }?.let { tt ->
            val dStr = "%02d/%02d/%d".format(Locale.US, tt.get(java.util.Calendar.DAY_OF_MONTH), tt.get(java.util.Calendar.MONTH) + 1, yy)
            fests.add(FestMilestone("Đếm ngược Tết Trung Thu", tt.timeInMillis, 45, "Rằm tháng Tám (15/8 ÂL)", "Đêm hội: $dStr", "THU ĐOÀN VIÊN $yy · ĐÊM TRĂNG RẰM"))
        }
        java.util.Calendar.getInstance(tz).apply { set(yy, java.util.Calendar.SEPTEMBER, 2, 0, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }
            .takeIf { it.timeInMillis > nowMs }?.let { qk ->
                fests.add(FestMilestone("Đếm ngược Quốc Khánh 02/09", qk.timeInMillis, 35, "Tết Độc Lập", "02/09/$yy", "MÙA THU $yy · TẾT ĐỘC LẬP"))
            }

        val activeFest = if ((mm >= 11 || mm <= 2) && fests.isNotEmpty() && fests.first().title.contains("Tết ")) {
            fests.first()
        } else {
            fests.minByOrNull { (it.targetMs - nowMs).coerceAtLeast(0L) }
                ?: FestMilestone("Đếm ngược Năm Mới ${yy + 1}", nowMs + 15 * 86_400_000L, 30, "Chào Năm Mới", "01/01/${yy + 1}", seasonShort)
        }

        val remainMs = (activeFest.targetMs - nowMs).coerceAtLeast(0L)
        val remMin = remainMs / 60_000L
        val dLeft = remMin / (24L * 60L)
        val hLeft = (remMin % (24L * 60L)) / 60L
        val mLeft = remMin % 60L
        val prog = (1.0 - (remainMs.toDouble() / (activeFest.spanDays.coerceAtLeast(7) * 86_400_000.0))).toFloat().coerceIn(0.08f, 1.0f)
        val quote = DAILY_QUOTES_VI[cal.get(java.util.Calendar.DAY_OF_YEAR) % DAILY_QUOTES_VI.size]

        return ProjectedLuxuryAtmosphere(
            seasonBadgeShort = seasonShort,
            kickerUpper = activeFest.kicker,
            solarFormatted = solarFormatted,
            lunarCanChiFormatted = lunarCanChiFormatted,
            lunarShortBadge = lunarShortBadge,
            solarDayNum = dd.toString(),
            dowFormatted = dow,
            solarMonthNum = mm,
            greetingFormatted = greeting,
            quoteFormatted = "“$quote”",
            countdownTitle = activeFest.title,
            countdownDays = String.format(Locale.US, "%02d", dLeft),
            countdownHours = String.format(Locale.US, "%02d", hLeft),
            countdownMinutes = String.format(Locale.US, "%02d", mLeft),
            countdownProgress = prog,
            countdownLeftSub = activeFest.leftSub,
            countdownRightSub = activeFest.rightSub,
            phaseAccentArgb = accentArgb,
            phaseTintArgb = phaseTint
        )
    }

    private fun todaySolarAndLunarVi(): Triple<String, String, Pair<String, String>> {
        val atm = buildProjectedLuxuryAtmosphere()
        return Triple(
            atm.solarFormatted.uppercase(Locale.ROOT),
            atm.lunarCanChiFormatted,
            atm.seasonBadgeShort to "${atm.greetingFormatted} · ${atm.quoteFormatted}"
        )
    }

    data class TvMouseCursor(
        val x: Float = 960f,
        val y: Float = 640f,
        val visible: Boolean = false,
        val updatedAtMs: Long = 0L,
        val hoverLabel: String = "",
        val specialZone: String = ""
    )

    data class MouseHitOutcome(
        val snapshot: TvDashboardSnapshot,
        val hoverLabel: String = "",
        val specialZone: String = ""
    )

    private val mouseCursorByIp = java.util.concurrent.ConcurrentHashMap<String, TvMouseCursor>()
    private val mouseHoverPushJobByIp = java.util.concurrent.ConcurrentHashMap<String, Job>()

    fun getTvMouseCursor(targetTvIp: String): TvMouseCursor? = mouseCursorByIp[targetTvIp.trim()]

    /**
     * Hit-test tọa độ Chuột Máy Tính (1920x1080) toàn màn hình lên Màn Hình Phản Chiếu DUYTV Cinema Glass của Tivi:
     * - Thanh 7 nút Kính góc phải trên (Y = 20..86, X = 1428..1852)
     * - Bảng Trợ Lý AI Gemini nổi (X = 564..1212, Y = 132..438 khi đang bật)
     * - Khối Thời Tiết & Đếm Ngược Lễ Tết (X = 1236..1852, Y = 132..438)
     * - Nút Hero '▶ XEM TRỰC TIẾP' (X = 68..620, Y = 486..542)
     * - Kệ 1 (Y = 558..712): 7 ô Kênh Truyền Hình Trực Tiếp
     * - Kệ 2 (Y = 726..882): 5 ô Lịch Đá Banh Trực Tiếp
     * - Kệ 3 (Y = 894..1058): 7 ô Ứng Dụng Phòng Khách (YouTube, DUYTV, Phim Chiếu Rạp, Phim Bộ & Lẻ, Bảng 47 Kênh...)
     * - Sub-Grid (activeTabIdx != 0): Hàng lọc thể loại (Y = 220..292) & Lưới 4x2 Phim/Kênh (Y >= 298)
     */
    // Hằng số hình học dùng chung 100% giữa bộ vẽ Canvas 1920x1080 và Hit-Test Chuột Máy Tính (0.0px lệch tọa độ!)
    private const val LAYOUT_MARGIN_X = 68f
    private const val LAYOUT_CONTENT_W = 1920f - LAYOUT_MARGIN_X * 2f // 1784f
    private const val ROW1_TOP = 580f
    private const val ROW1_BOTTOM = 698f
    private const val ROW2_TOP = 742f
    private const val ROW2_BOTTOM = 864f
    private const val ROW3_TOP = 910f
    private const val ROW3_BOTTOM = 1032f

    internal fun hitTestProjectedTvMouseDetailed(
        snap: TvDashboardSnapshot,
        tvX: Float,
        tvY: Float,
        channels: List<YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem>,
        matches: List<DuyTvLiveSyncEngine.LiveFootballEntry>
    ): MouseHitOutcome {
        val cx = tvX.coerceIn(0f, 1920f)
        val cy = tvY.coerceIn(0f, 1080f)
        val channelCount = channels.size

        // 0. Thanh 7 Nút Kính Góc Phải Trên (X = 1428..1852, Y = 18..88)
        if (cy in 18f..88f && cx in 1428f..1852f) {
            val idx = (((cx - 1428f) / (424f / 7f)).toInt()).coerceIn(0, 6)
            val lbl = when (idx) {
                0 -> "Bảng 48 Kênh HD"
                1 -> "Rõ Lời Thoại AI"
                2 -> "Làm Mới Lịch Live"
                3 -> "✨ Trợ Lý AI Gemini"
                4 -> "Đổi Cảnh Nền 4K"
                5 -> "Chế Độ Tắt Màn ĐT"
                else -> "Kho Phim 4K · 8K"
            }
            return MouseHitOutcome(snap, lbl, "TOP_ICON_$idx")
        }

        if (snap.activeTabIdx == 0) {
            // 0b. Bảng Trợ Lý AI Gemini Nổi (X = 564..1212, Y = 132..438)
            val aiCard = snap.aiConciergeCard
            if (aiCard != null && cx in 564f..1212f && cy in 132f..438f) {
                return if (cy <= 184f && cx >= 1136f) {
                    MouseHitOutcome(snap, "Đóng Bảng AI", "AI_CARD_CLOSE")
                } else if (aiCard.actionCommand.isNotBlank() && cy >= 372f) {
                    MouseHitOutcome(snap, aiCard.actionLabel.ifBlank { "Mở gợi ý AI ngay" }, "AI_CARD_PLAY")
                } else {
                    MouseHitOutcome(snap, "✨ Trợ Lý AI Gemini", "AI_CARD_PLAY")
                }
            }

            // 0c. Khối Thời Tiết & Đếm Ngược Lễ Tết (X = 1236..1852, Y = 130..442)
            if (cx in 1236f..1852f && cy in 130f..442f) {
                return MouseHitOutcome(snap, "✨ Xem Báo Cáo AI Thời Tiết & Lịch Âm", "WEATHER_HOLIDAY")
            }

            // 0d. Nút Hero '▶ XEM TRỰC TIẾP' (X = 68..620, Y = 486..542)
            if (cx in 68f..620f && cy in 486f..542f) {
                return MouseHitOutcome(snap, "▶ Phát Ngay Mục Đang Chọn", "HERO_CTA")
            }

            if (cx !in LAYOUT_MARGIN_X..(LAYOUT_MARGIN_X + LAYOUT_CONTENT_W)) {
                return MouseHitOutcome(snap, "", "")
            }
            return when {
                cy in (ROW1_TOP - 10f)..(ROW1_BOTTOM + 8f) -> {
                    val effCh = channelCount.coerceAtLeast(1)
                    val curCh = if (snap.homeRow == 0) snap.homeCol.coerceIn(0, effCh - 1) else 0
                    val pageStart = (curCh / 7) * 7
                    val pitch = (LAYOUT_CONTENT_W - 16f * 6f) / 7f + 16f
                    val rel = cx - LAYOUT_MARGIN_X
                    val col = (rel / pitch).toInt().coerceIn(0, 6)
                    if (rel - col * pitch > pitch - 10f) MouseHitOutcome(snap)
                    else {
                        val nextCol = (pageStart + col).coerceIn(0, effCh - 1)
                        val title = channels.getOrNull(nextCol)?.title ?: "Kênh #${nextCol + 1}"
                        MouseHitOutcome(snap.copy(homeRow = 0, homeCol = nextCol), "📺 $title", "SHELF_ROW_0")
                    }
                }
                cy in (ROW2_TOP - 10f)..(ROW2_BOTTOM + 8f) -> {
                    val effM = matches.size.coerceAtLeast(1)
                    val curM = if (snap.homeRow == 1) snap.homeCol.coerceIn(0, effM - 1) else 0
                    val pageStart = (curM / 5) * 5
                    val pitch = (LAYOUT_CONTENT_W - 16f * 4f) / 5f + 16f
                    val rel = cx - LAYOUT_MARGIN_X
                    val col = (rel / pitch).toInt().coerceIn(0, 4)
                    if (rel - col * pitch > pitch - 10f) MouseHitOutcome(snap)
                    else {
                        val nextCol = (pageStart + col).coerceIn(0, effM - 1)
                        val mTitle = matches.getOrNull(nextCol)?.let { "${it.homeTeam} vs ${it.awayTeam}" } ?: "Bóng Đá Live"
                        MouseHitOutcome(snap.copy(homeRow = 1, homeCol = nextCol), "⚽ $mTitle", "SHELF_ROW_1")
                    }
                }
                cy in (ROW3_TOP - 10f)..(ROW3_BOTTOM + 12f) -> {
                    val pitch = (LAYOUT_CONTENT_W - 16f * 6f) / 7f + 16f
                    val rel = cx - LAYOUT_MARGIN_X
                    val col = (rel / pitch).toInt().coerceIn(0, (LIVING_ROOM_APPS.size - 1).coerceAtLeast(0))
                    if (rel - col * pitch > pitch - 10f) MouseHitOutcome(snap)
                    else {
                        val aTitle = LIVING_ROOM_APPS.getOrNull(col)?.title ?: "Ứng dụng"
                        MouseHitOutcome(snap.copy(homeRow = 2, homeCol = col), "⊞ $aTitle", "SHELF_ROW_2")
                    }
                }
                else -> MouseHitOutcome(snap, "", "")
            }
        }
        if (cy in 220f..292f && cx >= 68f) {
            if (cx <= 310f) {
                val curIdx = snap.cursor.contentIndex.coerceIn(0, (snap.cards.size - 1).coerceAtLeast(0))
                val cTitle = snap.cards.getOrNull(curIdx)?.title ?: "Phát ngay"
                return MouseHitOutcome(
                    snap.copy(
                        cursor = snap.cursor.copy(
                            zone = BluetoothRemoteEngine.ZONE_CONTENT,
                            contentIndex = curIdx,
                            cursorVisible = true
                        )
                    ),
                    "▶ $cTitle",
                    "SUB_CTA_PLAY"
                )
            }
            if (snap.filterLabels.isNotEmpty()) {
                val pills = snap.filterLabels.take(5)
                var px = 324f
                for (fIdx in pills.indices) {
                    val estW = (pills[fIdx].length * 10.2f + 34f).coerceAtLeast(110f)
                    if (cx <= px + estW + 10f || fIdx == pills.lastIndex) {
                        val lbl = pills[fIdx]
                        return MouseHitOutcome(
                            snap.copy(
                                cursor = snap.cursor.copy(
                                    zone = BluetoothRemoteEngine.ZONE_FILTER_ROW,
                                    filterIndex = fIdx,
                                    cursorVisible = true
                                )
                            ),
                            "Lọc: $lbl",
                            "SUB_FILTER"
                        )
                    }
                    px += estW + 12f
                }
            }
        }
        if (cy >= 298f && snap.cards.isNotEmpty()) {
            val curIdx = snap.cursor.contentIndex.coerceIn(0, snap.cards.size - 1)
            val pageStart = (curIdx / 8) * 8
            val col = ((cx - 68f) / 451.5f).toInt().coerceIn(0, 3)
            val row = if (cy < 668f) 0 else 1
            val nextIdx = (pageStart + row * 4 + col).coerceIn(0, snap.cards.size - 1)
            val cTitle = snap.cards.getOrNull(nextIdx)?.title.orEmpty()
            return MouseHitOutcome(
                snap.copy(
                    cursor = snap.cursor.copy(
                        zone = BluetoothRemoteEngine.ZONE_CONTENT,
                        contentIndex = nextIdx,
                        cursorVisible = true
                    )
                ),
                cTitle,
                "SUB_CARD"
            )
        }
        return MouseHitOutcome(snap, "", "")
    }

    internal fun hitTestProjectedTvMousePure(
        snap: TvDashboardSnapshot,
        tvX: Float,
        tvY: Float,
        channelCount: Int,
        matchCount: Int
    ): TvDashboardSnapshot {
        val fakeCh = if (cachedTvChannels.size == channelCount && channelCount > 0) cachedTvChannels
        else List(channelCount.coerceAtLeast(1)) { YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem("ch$it", "Kênh #${it + 1}", "", "", "") }
        val realMatches = DuyTvLiveSyncEngine.peekCachedHub().liveMatches
        val fakeM = if (realMatches.size == matchCount) realMatches
        else List(matchCount.coerceAtLeast(0)) {
            DuyTvLiveSyncEngine.LiveFootballEntry("m$it", "Đội A", "Đội B", "20:00", "", "", false, "", "", 1)
        }
        return hitTestProjectedTvMouseDetailed(snap, tvX, tvY, fakeCh, fakeM).snapshot
    }

    private fun applyProjectedMousePosition(
        context: Context,
        targetIp: String,
        newX: Float,
        newY: Float,
        pushToCastV2OnSettle: Boolean = false
    ) {
        val cleanIp = targetIp.trim()
        if (cleanIp.isEmpty() || cleanIp == WirelessTvCastEngine.LOCAL_HOST_IP) return
        val clampedX = newX.coerceIn(24f, 1896f)
        val clampedY = newY.coerceIn(24f, 1056f)
        val prevCursor = mouseCursorByIp[cleanIp]
        val prevSnap = roomSnapshotsByIp[cleanIp] ?: _snapshotFlow.value
        val channels = cachedTvChannels.ifEmpty { YouTubeAndLiveTvCatalogEngine.builtInChannels }
        val matches = DuyTvLiveSyncEngine.peekCachedHub().liveMatches
        val hit = hitTestProjectedTvMouseDetailed(prevSnap, clampedX, clampedY, channels, matches)
        val nextSnap = hit.snapshot

        val movedDist = if (prevCursor == null || !prevCursor.visible) 999f
        else kotlin.math.hypot((clampedX - prevCursor.x).toDouble(), (clampedY - prevCursor.y).toDouble()).toFloat()
        val hoverChanged = (prevCursor?.hoverLabel != hit.hoverLabel) || (prevCursor.specialZone != hit.specialZone)
        val tileChanged = nextSnap.homeRow != prevSnap.homeRow ||
            nextSnap.homeCol != prevSnap.homeCol ||
            nextSnap.cursor != prevSnap.cursor

        mouseCursorByIp[cleanIp] = TvMouseCursor(
            x = clampedX,
            y = clampedY,
            visible = true,
            updatedAtMs = System.currentTimeMillis(),
            hoverLabel = hit.hoverLabel,
            specialZone = hit.specialZone
        )

        if (tileChanged && isTvShowingProjectedDashboard(cleanIp)) {
            roomSnapshotsByIp[cleanIp] = nextSnap.copy(clockStr = nowClockStr())
            if (cleanIp == WirelessTvCastEngine.getActiveTargetIp(context)) {
                _snapshotFlow.value = roomSnapshotsByIp[cleanIp]!!
            }
        }

        // Physical Bluetooth/USB mouse gets a single settled 420ms TV frame push so cursor stays visible without black flashing.
        // Web :8899 hover keeps pushToCastV2OnSettle = false (0 CastV2 reloads; web reticle renders at 60fps locally).
        if (pushToCastV2OnSettle && isTvShowingProjectedDashboard(cleanIp) && (tileChanged || hoverChanged || movedDist >= 24f)) {
            mouseHoverPushJobByIp[cleanIp]?.cancel()
            mouseHoverPushJobByIp[cleanIp] = scope.launch {
                kotlinx.coroutines.delay(240L)
                val tvName = WirelessTvCastEngine.friendlyTvName(cleanIp, cleanIp)
                pushDashboardFrameToWifiTv(context.applicationContext, cleanIp, tvName, forceReload = true)
            }
        }
    }

    fun peekProjectedMouseCursor(targetTvIp: String): TvMouseCursor? = mouseCursorByIp[targetTvIp.trim()]

    fun onExternalMouseHoverNormalized(
        context: Context,
        normX: Float,
        normY: Float,
        explicitTargetIp: String? = null,
        pushToCastV2OnSettle: Boolean = false
    ) {
        val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(context)
        if (!isTvShowingProjectedDashboard(ip) && !_isPresentationMountedFlow.value) return
        applyProjectedMousePosition(context, ip, normX.coerceIn(0f, 1f) * 1920f, normY.coerceIn(0f, 1f) * 1080f, pushToCastV2OnSettle = pushToCastV2OnSettle)
    }

    fun onExternalMouseRelativeDelta(context: Context, dx: Float, dy: Float, explicitTargetIp: String? = null) {
        val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(context)
        val cur = mouseCursorByIp[ip] ?: TvMouseCursor()
        applyProjectedMousePosition(context, ip, cur.x + dx * 1.45f, cur.y + dy * 1.45f, pushToCastV2OnSettle = true)
    }

    fun onExternalMouseClickAsync(
        context: Context,
        button: String, // "LEFT", "RIGHT", "MIDDLE"
        normX: Float? = null,
        normY: Float? = null,
        explicitTargetIp: String? = null
    ) {
        val appCtx = context.applicationContext
        val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        if (ip.isBlank() || ip == WirelessTvCastEngine.LOCAL_HOST_IP) return
        val tvName = WirelessTvCastEngine.friendlyTvName(ip, ip)
        val normBtn = button.trim().uppercase(Locale.ROOT)

        var clickedZone = mouseCursorByIp[ip]?.specialZone.orEmpty()
        if (normX != null && normY != null && (isTvShowingProjectedDashboard(ip) || _isPresentationMountedFlow.value)) {
            val tvX = normX.coerceIn(0f, 1f) * 1920f
            val tvY = normY.coerceIn(0f, 1f) * 1080f
            val prevSnap = roomSnapshotsByIp[ip] ?: _snapshotFlow.value
            val channels = cachedTvChannels.ifEmpty { YouTubeAndLiveTvCatalogEngine.builtInChannels }
            val matches = DuyTvLiveSyncEngine.peekCachedHub().liveMatches
            val hit = hitTestProjectedTvMouseDetailed(prevSnap, tvX, tvY, channels, matches)
            clickedZone = hit.specialZone
            mouseCursorByIp[ip] = TvMouseCursor(
                x = tvX,
                y = tvY,
                visible = true,
                updatedAtMs = System.currentTimeMillis(),
                hoverLabel = hit.hoverLabel,
                specialZone = hit.specialZone
            )
            roomSnapshotsByIp[ip] = hit.snapshot.copy(clockStr = nowClockStr())
        }

        scope.launch {
            mouseHoverPushJobByIp[ip]?.cancel()
            BluetoothRemoteEngine.ensureTargetTvAwakeOnRemotePress(appCtx, ip, tvName, isExplicitWakeKey = (normBtn == "MIDDLE"))
            when (normBtn) {
                "RIGHT" -> {
                    // Chuột Phải = Phím BACK thông minh trên Tivi: nếu đang phát Kênh/Phim/Đá Banh thì mở lại Màn Hình Chính DUYTV 1080p lên Tivi!
                    if (!isTvShowingProjectedDashboard(ip)) {
                        navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = ip)
                    } else {
                        navigateProjectedScreenByDpad(appCtx, ip, tvName, "BACK")
                    }
                }
                "MIDDLE" -> {
                    navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = ip)
                }
                else -> {
                    if (!isTvShowingProjectedDashboard(ip)) {
                        navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = false, explicitTargetIp = ip)
                    } else {
                        when {
                            clickedZone == "AI_CARD_CLOSE" -> {
                                val cur = roomSnapshotsByIp[ip] ?: _snapshotFlow.value
                                updateDashboardSnapshot(appCtx, cur.copy(aiConciergeCard = null, clockStr = nowClockStr()), triggerZeroAppRefresh = true, explicitTargetIp = ip)
                            }
                            clickedZone == "AI_CARD_PLAY" -> {
                                val cur = roomSnapshotsByIp[ip] ?: _snapshotFlow.value
                                val cmd = cur.aiConciergeCard?.actionCommand.orEmpty()
                                if (cmd.isNotBlank()) {
                                    updateDashboardSnapshot(appCtx, cur.copy(aiConciergeCard = null), triggerZeroAppRefresh = false, explicitTargetIp = ip)
                                    WirelessTvCastEngine.sendCommandToActiveTv(appCtx, cmd, explicitTargetIp = ip, explicitTargetName = tvName)
                                }
                            }
                            clickedZone == "WEATHER_HOLIDAY" || clickedZone == "TOP_ICON_3" -> {
                                VoiceAntiNoiseBridge.executeNaturalCommandDetailed(
                                    appCtx,
                                    if (clickedZone == "WEATHER_HOLIDAY") "hỏi gemini thời tiết hôm nay và lịch âm dương" else "hỏi gemini gợi ý phim hành động hay và lịch bóng đá hôm nay",
                                    requireWakeWord = false
                                )
                            }
                            clickedZone == "TOP_ICON_0" -> navigateHeadlessToLiveTvAndProject(appCtx, explicitTargetIp = ip)
                            clickedZone == "TOP_ICON_2" -> {
                                runCatching { DuyTvLiveSyncEngine.fetchLiveHub(appCtx, forceRefresh = true) }
                                pushDashboardFrameToWifiTv(appCtx, ip, tvName, forceReload = true)
                            }
                            clickedZone == "TOP_ICON_4" -> rotateScenicWallpaper(appCtx, ip)
                            clickedZone == "TOP_ICON_6" -> navigateHeadlessToMoviesAndProject(appCtx, DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW, explicitTargetIp = ip)
                            else -> navigateProjectedScreenByDpad(appCtx, ip, tvName, "OK")
                        }
                    }
                }
            }
        }
    }

    fun onExternalMouseScrollAsync(context: Context, verticalScroll: Float, explicitTargetIp: String? = null) {
        if (kotlin.math.abs(verticalScroll) < 0.05f) return
        val appCtx = context.applicationContext
        val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        if (ip.isBlank() || ip == WirelessTvCastEngine.LOCAL_HOST_IP) return
        val tvName = WirelessTvCastEngine.friendlyTvName(ip, ip)
        scope.launch {
            if (isTvShowingProjectedDashboard(ip)) {
                val dirKey = if (verticalScroll > 0f) "UP" else "DOWN"
                navigateProjectedScreenByDpad(appCtx, ip, tvName, dirKey)
            } else {
                val cmd = if (verticalScroll > 0f) "kênh tiếp" else "kênh trước"
                WirelessTvCastEngine.sendCommandToActiveTv(appCtx, cmd, explicitTargetIp = ip, explicitTargetName = tvName)
            }
        }
    }

    private fun resolveActiveBackdropBundle(context: Context?): ScenicBackdropBundle? {
        val existingBundle = cachedBackdropRef.get()?.takeIf { !it.scenic.isRecycled && !it.blurred.isRecycled }
        if (existingBundle != null) {
            lastBackdropBlurRenderMicros = 0L
            return existingBundle
        }
        val defBundle = decodeDefaultScenicBackdrop(context, DEFAULT_WALLPAPER_TITLE) ?: return null
        if (!cachedBackdropRef.compareAndSet(null, defBundle)) {
            val winner = cachedBackdropRef.get()?.takeIf { !it.scenic.isRecycled && !it.blurred.isRecycled }
            if (winner != null) {
                lastBackdropBlurRenderMicros = 0L
                return winner
            }
            cachedBackdropRef.set(defBundle)
        }
        lastBackdropBlurRenderMicros = defBundle.buildBlurMicros
        return defBundle
    }

    fun renderZeroAppDashboardJpegForTv(targetTvIp: String, context: Context? = null): ByteArray {
        if (context != null) {
            appContextRef = context.applicationContext
            ensureScenicDataWarmedAsync(context.applicationContext)
        }
        val resolvedCtx = context ?: appContextRef
        val cleanIp = targetTvIp.trim()
        if (cleanIp.isNotEmpty()) {
            noteTvFetchedProjectedDashboard(cleanIp)
        }
        val snap = if (cleanIp.isNotEmpty()) (roomSnapshotsByIp[cleanIp] ?: _snapshotFlow.value) else _snapshotFlow.value
        val mc = if (cleanIp.isNotEmpty()) mouseCursorByIp[cleanIp] else null
        val mcVisible = mc != null && mc.visible && (System.currentTimeMillis() - mc.updatedAtMs < 45_000L)
        val minuteBucket = System.currentTimeMillis() / 60_000L
        val matchCount = DuyTvLiveSyncEngine.peekCachedHub().liveMatches.size
        val chCount = cachedTvChannels.size
        val activeBundle = resolveActiveBackdropBundle(resolvedCtx)
        val curTitle = activeBundle?.title ?: DEFAULT_WALLPAPER_TITLE
        val bundleIdentity = if (activeBundle != null) System.identityHashCode(activeBundle) else 0
        val keyHash = listOf(
            snap,
            minuteBucket,
            curTitle,
            bundleIdentity,
            chCount,
            matchCount,
            if (mcVisible) (mc!!.x.toInt() shl 16) xor mc.y.toInt() else -1
        ).hashCode()
        val cacheKey = cleanIp.ifEmpty { "primary" }
        encodedJpegCacheByIp[cacheKey]?.takeIf { it.keyHash == keyHash }?.let { return it.bytes }
        val freshBytes = renderZeroAppDashboardJpegInternal(snap, resolvedCtx, mc, activeBundle, usePreResolvedBundle = true)
        encodedJpegCacheByIp[cacheKey] = CachedRoomJpeg(keyHash, freshBytes)
        return freshBytes
    }

    /**
     * Tính toán độ phân giải Vector Super-Sampling tối ưu cho mọi màn hình từ 32" -> 200"+ (Full HD -> 2K -> 4K -> 8K -> 18K, LCD/QLED/OLED/MicroLED):
     * - Điện thoại >= 4.5GB RAM (Z Flip5, Z Flip3, S-series, Tablet...): Render Vector 2.5K QHD (2560x1440) sắc nét gấp 1.78 lần Full HD,
     *   mọi đường vector icon, chữ subpixel và viền kính Obsidian mịn tuyệt đối khi upscale lên Tivi 65"–200" 4K/8K/18K!
     * - Máy RAM thấp: Giữ 1920x1080 an toàn tuyệt đối 0 OOM.
     */
    private fun resolveOptimalRenderDimensions(context: Context?): Pair<Int, Int> {
        val ctx = context ?: appContextRef ?: return 1920 to 1080
        return DuyBoxAiSuperResAndOsGovernor.resolveLiveCanvasDimensions(ctx)
    }

    fun renderZeroAppDashboardJpeg(
        snapshot: TvDashboardSnapshot = _snapshotFlow.value,
        context: Context? = appContextRef,
        mouseCursor: TvMouseCursor? = null
    ): ByteArray = renderZeroAppDashboardJpegInternal(snapshot, context, mouseCursor, null, usePreResolvedBundle = false)

    private fun renderZeroAppDashboardJpegInternal(
        snapshot: TvDashboardSnapshot,
        context: Context?,
        mouseCursor: TvMouseCursor?,
        preResolvedBundle: ScenicBackdropBundle?,
        usePreResolvedBundle: Boolean
    ): ByteArray = synchronized(renderLock) {
        val (outW, outH) = resolveOptimalRenderDimensions(context)
        val width = 1920
        val height = 1080
        val bmp = reusableArgbBitmap?.takeIf { !it.isRecycled && it.width == outW && it.height == outH }
            ?: Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also {
                reusableArgbBitmap?.takeIf { old -> !old.isRecycled }?.recycle()
                reusableArgbBitmap = it
            }
        val canvas = Canvas(bmp)
        val saveScale = canvas.save()
        if (outW != width || outH != height) {
            canvas.scale(outW.toFloat() / width.toFloat(), outH.toFloat() / height.toFloat())
        }
        val textFlags = Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val boldPaint = Paint(textFlags).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
        val regPaint = Paint(textFlags).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        val lightPaint = Paint(textFlags).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
        val italicPaint = Paint(textFlags).apply { typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }
        val strokePaint = Paint(textFlags).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
        }

        val atm = buildProjectedLuxuryAtmosphere()
        val weather = DuyBoxSuperIntelligenceEngine.peekOrRefreshAmbientWeather()

        val isSubApp = snapshot.activeTabIdx != 0
        // 1. Home giữ nguyên nền phong cảnh Cinema Crystal Glass; khi mở App con (YouTube TV / Kho Phim / Bảng Kênh) dùng nền Obsidian đặc 100% chuẩn Google TV (0 mờ, 0 xuyên thấu nền núi!).
        val backdropBundle = if (isSubApp) {
            null
        } else if (usePreResolvedBundle) {
            preResolvedBundle?.takeIf { !it.scenic.isRecycled && !it.blurred.isRecycled }
        } else {
            resolveActiveBackdropBundle(context)
        }
        val scenic = backdropBundle?.scenic
        val blurred = backdropBundle?.blurred
        val wallpaperTitle = backdropBundle?.title ?: DEFAULT_WALLPAPER_TITLE
        if (isSubApp) {
            paint.style = Paint.Style.FILL
            paint.alpha = 255
            paint.colorFilter = null
            paint.xfermode = null
            val topCol = if (snapshot.activeTabIdx == TAB_YOUTUBE_TV) 0xFF0F1117.toInt() else 0xFF0D121D.toInt()
            paint.shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(topCol, 0xFF090C12.toInt(), 0xFF05070B.toInt()),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            val glowColor = if (snapshot.activeTabIdx == TAB_YOUTUBE_TV) 0x1F991B1B else 0x1A0284C7
            paint.shader = android.graphics.RadialGradient(
                360f, 120f, 760f, glowColor, 0x00000000, Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
        } else {
            if (scenic != null) {
                canvas.drawBitmap(scenic, null, RectF(0f, 0f, width.toFloat(), height.toFloat()), paint)
            } else {
                val (_, seasonColors) = resolveSeasonalHeaderBadge()
                paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(), seasonColors, null, Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
                paint.shader = null
            }

            // Hào quang thời gian trong ngày + lớp lọc quang học mềm góc trái trên giúp đồng hồ & lịch âm nổi khối 3D trên nền tuyết sáng
            paint.shader = LinearGradient(0f, 0f, width * 0.62f, height * 0.56f, atm.phaseTintArgb, 0x00000000, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = LinearGradient(0f, 0f, 940f, 410f, 0x78030712, 0x00030712, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, 980f, 430f, paint)
            paint.shader = null
        }

        // 2. Header: Trang chủ giữ nguyên DUYTV + mùa; App con hiện logo app chuẩn Google TV / YouTube TV sắc nét
        if (snapshot.activeTabIdx == TAB_YOUTUBE_TV) {
            val ytRect = RectF(68f, 30f, 126f, 68f)
            paint.style = Paint.Style.FILL
            paint.color = 0xFFFF0033.toInt()
            canvas.drawRoundRect(ytRect, 11f, 11f, paint)
            val tri = Path().apply {
                moveTo(91f, 40f)
                lineTo(91f, 58f)
                lineTo(108f, 49f)
                close()
            }
            paint.color = 0xFFFFFFFF.toInt()
            canvas.drawPath(tri, paint)
            boldPaint.textSize = 37f
            drawCrispTvText(canvas, boldPaint, strokePaint, "YouTube", 138f, 62f, 0xFFFFFFFF.toInt(), 3.2f)
            val ytW = boldPaint.measureText("YouTube")
            drawPill(canvas, paint, boldPaint, 138f + ytW + 14f, 31f, "TV 4K", 0xFF1F2937.toInt(), 0xFFEF4444.toInt(), 15.5f, 0xFFFCA5A5.toInt(), 1.5f)
        } else if (isSubApp) {
            boldPaint.textSize = 37f
            drawCrispTvText(canvas, boldPaint, strokePaint, "DUY", 68f, 62f, 0xFFFF1E27.toInt(), 4.2f)
            val duyW = boldPaint.measureText("DUY")
            drawCrispTvText(canvas, boldPaint, strokePaint, "TV", 68f + duyW, 62f, 0xFFFFFFFF.toInt(), 4.2f)
            val tvW = boldPaint.measureText("TV")
            val subBadge = if (snapshot.activeTabIdx == 2) "KHO PHIM 4K · 8K" else "TRUYỀN HÌNH TRỰC TIẾP HD"
            drawPill(canvas, paint, boldPaint, 68f + duyW + tvW + 16f, 29f, subBadge, 0xFF161E2E.toInt(), 0xFF38BDF8.toInt(), 15.5f, 0xFFE0F2FE.toInt(), 1.5f)
        } else {
            boldPaint.textSize = 37f
            drawCrispTvText(canvas, boldPaint, strokePaint, "DUY", 68f, 62f, 0xFFFF1E27.toInt(), 5.2f)
            val duyW = boldPaint.measureText("DUY")
            drawCrispTvText(canvas, boldPaint, strokePaint, "TV", 68f + duyW, 62f, 0xFFFFFFFF.toInt(), 5.2f)
            val tvW = boldPaint.measureText("TV")

            val sbX = 68f + duyW + tvW + 16f
            drawPill(
                canvas = canvas,
                paint = paint,
                textPaint = boldPaint,
                x = sbX,
                y = 26f,
                label = "✦ ${atm.seasonBadgeShort}",
                bgColor = 0xCC0B111E.toInt(),
                borderColor = atm.phaseAccentArgb,
                fontPx = 15.5f,
                textColor = 0xFFFFE066.toInt(),
                borderWidth = 1.6f
            )
        }

        drawOriginalTopRightGlassBar(canvas, paint, boldPaint, width, snapshot, wallpaperTitle)

        if (snapshot.activeTabIdx == 0) {
            // --- KHỐI TRÁI (X = 68..830, Y = 104..448): DUAL-PASS OPTICAL STROKE SẮC NÉT 100% TRÊN MỌI NỀN TUYẾT TRẮNG & GẤU TRÚC ---
            val hasAiOverlay = snapshot.aiConciergeCard != null
            boldPaint.textSize = 17f
            boldPaint.letterSpacing = 0.06f
            drawCrispTvText(canvas, boldPaint, strokePaint, ellipsizeText(atm.kickerUpper, boldPaint, if (hasAiOverlay) 476f else 760f), 68f, 120f, 0xFFFFE066.toInt(), 4.4f)
            boldPaint.letterSpacing = 0f

            val clk = snapshot.clockStr.ifBlank { nowClockStr() }
            lightPaint.textSize = 108f
            drawCrispTvText(canvas, lightPaint, strokePaint, clk, 64f, 224f, 0xFFFFFFFF.toInt(), 6.5f)

            boldPaint.textSize = 28f
            drawCrispTvText(canvas, boldPaint, strokePaint, ellipsizeText(atm.solarFormatted, boldPaint, if (hasAiOverlay) 476f else 760f), 68f, 269f, 0xFFFFFFFF.toInt(), 4.8f)

            boldPaint.textSize = 23.5f
            drawCrispTvText(canvas, boldPaint, strokePaint, ellipsizeText(atm.lunarCanChiFormatted, boldPaint, if (hasAiOverlay) 476f else 760f), 68f, 305f, 0xFFFFE066.toInt(), 4.6f)

            regPaint.textSize = 19.5f
            drawCrispTvText(
                canvas,
                regPaint,
                strokePaint,
                ellipsizeText("${atm.greetingFormatted}  ${atm.quoteFormatted}", regPaint, if (hasAiOverlay) 476f else 1135f),
                68f,
                341f,
                0xFFF8FAFC.toInt(),
                4.2f
            )

            // --- KHỐI PHẢI (X = 1236..1852, Y = 126..442): THẺ KÍNH KHÓI ĐẾM NGƯỢC TẾT/LỄ + THỜI TIẾT °C RÕ NÉT TRÊN MỌI NỀN SÁNG ---
            drawLuxuryHolidayCountdownAndWeatherSuite(
                canvas = canvas,
                paint = paint,
                boldPaint = boldPaint,
                regPaint = regPaint,
                lightPaint = lightPaint,
                italicPaint = italicPaint,
                strokePaint = strokePaint,
                atm = atm,
                weather = weather,
                blurredBackdrop = blurred
            )

            // --- BẢNG TRỢ LÝ AI GEMINI × DUYAI VISUAL CONCIERGE CARD (NẾU ĐANG HIỂN THỊ CÂU TRẢ LỜI AI TRÊN TIVI) ---
            snapshot.aiConciergeCard?.let { aiCard ->
                drawAiConciergeVisualOverlayCard(canvas, paint, boldPaint, regPaint, strokePaint, aiCard, blurred)
            }

            drawOriginalThreeRowTvHome(canvas, paint, boldPaint, regPaint, strokePaint, width, height, snapshot, context, blurred)
        } else {
            drawSubGridScreen(canvas, paint, boldPaint, strokePaint, width, height, snapshot)
        }

        if (snapshot.digitBuffer.isNotEmpty()) {
            val osdText = if (snapshot.digitPreviewTitle.isNotBlank()) {
                "KÊNH SỐ ${snapshot.digitBuffer} · ${snapshot.digitPreviewTitle}"
            } else {
                "KÊNH SỐ ${snapshot.digitBuffer}"
            }
            drawPill(
                canvas = canvas,
                paint = paint,
                textPaint = boldPaint,
                x = width / 2f - 260f,
                y = 28f,
                label = osdText,
                bgColor = 0xF00F172A.toInt(),
                borderColor = 0xFF38BDF8.toInt(),
                fontPx = 28f,
                textColor = 0xFFFDE047.toInt(),
                borderWidth = 3f
            )
        }

        if (mouseCursor != null && mouseCursor.visible && System.currentTimeMillis() - mouseCursor.updatedAtMs < 45_000L) {
            drawSpatialNeonObsidianMouseCursor(canvas, paint, boldPaint, width, height, mouseCursor)
        }

        canvas.restoreToCount(saveScale)
        val baos = ByteArrayOutputStream(300 * 1024)
        bmp.compress(Bitmap.CompressFormat.JPEG, 95, baos)
        return baos.toByteArray()
    }

    private fun drawLuxuryHolidayCountdownAndWeatherSuite(
        canvas: Canvas,
        paint: Paint,
        boldPaint: Paint,
        regPaint: Paint,
        lightPaint: Paint,
        italicPaint: Paint,
        strokePaint: Paint,
        atm: ProjectedLuxuryAtmosphere,
        weather: DuyBoxSuperIntelligenceEngine.AmbientWeatherBadge,
        blurredBackdrop: Bitmap? = null
    ) {
        val cardLeft = 1236f
        val cardRight = 1852f
        val cardTop = 132f
        val cardBot = 338f
        val cardW = cardRight - cardLeft // 616f
        val cardRect = RectF(cardLeft, cardTop, cardRight, cardBot)

        // Thẻ Kính Khói Pha Lê Đếm Ngược Lễ / Tết (xuyên thấu 20px blur + nền kính đậm vừa đủ đạt chuẩn tương phản >11:1 trên nền tuyết!)
        drawFrostedCrystalCard(
            canvas = canvas,
            paint = paint,
            blurredBackdrop = blurredBackdrop,
            rect = cardRect,
            cornerRadius = 24f,
            topTintArgb = 0xCC1E0B15.toInt(),
            botTintArgb = 0xDE0B0916.toInt(),
            borderTopArgb = 0xCCFBBF24.toInt(),
            borderBotArgb = 0x55F59E0B,
            borderWidth = 1.6f
        )

        italicPaint.textSize = 21.5f
        drawCrispTvText(
            canvas,
            italicPaint,
            strokePaint,
            ellipsizeText(atm.countdownTitle, italicPaint, cardW - 44f),
            cardLeft + 22f,
            cardTop + 34f,
            0xFFFFE066.toInt(),
            3.8f
        )

        val tileGap = 14f
        val tileW = (cardW - 44f - tileGap * 2f) / 3f
        val tileTop = cardTop + 48f
        val tileH = 92f
        val units = arrayOf(
            Triple(atm.countdownDays, "NGÀY", true),
            Triple(atm.countdownHours, "GIỜ", false),
            Triple(atm.countdownMinutes, "PHÚT", false)
        )
        for (i in units.indices) {
            val (valStr, unitStr, isGold) = units[i]
            val tx = cardLeft + 22f + i * (tileW + tileGap)
            val tRect = RectF(tx, tileTop, tx + tileW, tileTop + tileH)
            paint.style = Paint.Style.FILL
            paint.color = 0x7A070C17
            canvas.drawRoundRect(tRect, 16f, 16f, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.3f
            paint.color = 0x5EFFFFFF
            canvas.drawRoundRect(tRect, 16f, 16f, paint)
            paint.style = Paint.Style.FILL

            lightPaint.textSize = 48f
            val nw = lightPaint.measureText(valStr)
            drawCrispTvText(
                canvas,
                lightPaint,
                strokePaint,
                valStr,
                tx + (tileW - nw) / 2f,
                tileTop + 54f,
                if (isGold) 0xFFFFD54F.toInt() else 0xFFFFFFFF.toInt(),
                4.2f
            )

            boldPaint.textSize = 13.5f
            val uw = boldPaint.measureText(unitStr)
            drawCrispTvText(
                canvas,
                boldPaint,
                strokePaint,
                unitStr,
                tx + (tileW - uw) / 2f,
                tileTop + 81f,
                0xFFE2E8F0.toInt(),
                3.0f
            )
        }

        // Thanh tiến trình ánh vàng cam
        val barLeft = cardLeft + 22f
        val barRight = cardRight - 22f
        val barTop = cardTop + 153f
        val barRect = RectF(barLeft, barTop, barRight, barTop + 7.5f)
        paint.color = 0x48FFFFFF
        canvas.drawRoundRect(barRect, 99f, 99f, paint)
        val fillW = ((barRight - barLeft) * atm.countdownProgress).coerceAtLeast(18f)
        paint.shader = LinearGradient(barLeft, barTop, barLeft + fillW, barTop, 0xFFF97316.toInt(), 0xFFFACC15.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(RectF(barLeft, barTop, barLeft + fillW, barTop + 7.5f), 99f, 99f, paint)
        paint.shader = null

        boldPaint.textSize = 15.5f
        drawCrispTvText(
            canvas,
            boldPaint,
            strokePaint,
            ellipsizeText(atm.countdownLeftSub, boldPaint, 292f),
            barLeft,
            cardTop + 189f,
            0xFFF8FAFC.toInt(),
            3.4f
        )
        boldPaint.textSize = 15.5f
        val rSubW = boldPaint.measureText(atm.countdownRightSub)
        drawCrispTvText(
            canvas,
            boldPaint,
            strokePaint,
            atm.countdownRightSub,
            barRight - rSubW,
            cardTop + 189f,
            0xFFFFE066.toInt(),
            3.4f
        )

        // 2 Thẻ Kính Khói Frosted Phía Dưới: [Thời Tiết Thực Tế °C] & [Lịch Âm Dương + Cảnh Mùa] — rõ nét 100% kể cả đè lên lông gấu trắng!
        val wTop = 352f
        val wH = 86f
        val halfGap = 12f
        val weatherW = 326f
        val calW = cardW - halfGap - weatherW // 278f

        val wRect = RectF(cardLeft, wTop, cardLeft + weatherW, wTop + wH)
        drawFrostedCrystalCard(
            canvas = canvas,
            paint = paint,
            blurredBackdrop = blurredBackdrop,
            rect = wRect,
            cornerRadius = 18f,
            topTintArgb = 0xE0060D1A.toInt(),
            botTintArgb = 0xEB040812.toInt(),
            borderTopArgb = 0x997DD3FC.toInt(),
            borderBotArgb = 0x44FFFFFF,
            borderWidth = 1.5f
        )

        // Icon mặt trời & mây vector tinh tế
        paint.color = 0xFFFBBF24.toInt()
        canvas.drawCircle(cardLeft + 34f, wTop + 36f, 10.5f, paint)
        paint.color = 0xFFF1F5F9.toInt()
        canvas.drawRoundRect(RectF(cardLeft + 23f, wTop + 36f, cardLeft + 55f, wTop + 53f), 8.5f, 8.5f, paint)

        boldPaint.textSize = 26f
        drawCrispTvText(canvas, boldPaint, strokePaint, weather.tempC, cardLeft + 68f, wTop + 40f, 0xFFFFFFFF.toInt(), 4.2f)
        boldPaint.textSize = 15.5f
        val cityW = boldPaint.measureText(weather.cityVi)
        drawCrispTvText(canvas, boldPaint, strokePaint, weather.cityVi, cardLeft + weatherW - 16f - cityW, wTop + 36f, 0xFF7DD3FC.toInt(), 3.8f)
        boldPaint.textSize = 15f
        drawCrispTvText(
            canvas,
            boldPaint,
            strokePaint,
            ellipsizeText("${weather.conditionVi} · Cảm giác ${weather.feelsC}", boldPaint, weatherW - 80f),
            cardLeft + 68f,
            wTop + 66f,
            0xFFF1F5F9.toInt(),
            3.8f
        )

        // Thẻ Lịch Âm Dương & Cảnh Mùa
        val cLeft = cardLeft + weatherW + halfGap
        val cRect = RectF(cLeft, wTop, cLeft + calW, wTop + wH)
        drawFrostedCrystalCard(
            canvas = canvas,
            paint = paint,
            blurredBackdrop = blurredBackdrop,
            rect = cRect,
            cornerRadius = 18f,
            topTintArgb = 0xE0060D1A.toInt(),
            botTintArgb = 0xEB040812.toInt(),
            borderTopArgb = 0x99FBBF24.toInt(),
            borderBotArgb = 0x44FFFFFF,
            borderWidth = 1.5f
        )

        val badgeRect = RectF(cLeft + 14f, wTop + 17f, cLeft + 64f, wTop + 69f)
        paint.shader = LinearGradient(badgeRect.left, badgeRect.top, badgeRect.left, badgeRect.bottom, 0xFFFBBF24.toInt(), 0xFFD97706.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(badgeRect, 13f, 13f, paint)
        paint.shader = null
        boldPaint.textSize = 23f
        boldPaint.color = 0xFF090D16.toInt()
        val dw = boldPaint.measureText(atm.solarDayNum)
        canvas.drawText(atm.solarDayNum, badgeRect.centerX() - dw / 2f, badgeRect.centerY() + 8.5f, boldPaint)

        boldPaint.textSize = 19f
        drawCrispTvText(
            canvas,
            boldPaint,
            strokePaint,
            ellipsizeText("${atm.dowFormatted} · T${atm.solarMonthNum}", boldPaint, calW - 86f),
            cLeft + 76f,
            wTop + 40f,
            0xFFFFFFFF.toInt(),
            3.6f
        )
        boldPaint.textSize = 15f
        drawCrispTvText(
            canvas,
            boldPaint,
            strokePaint,
            ellipsizeText(atm.lunarShortBadge, boldPaint, calW - 86f),
            cLeft + 76f,
            wTop + 66f,
            0xFFFFE066.toInt(),
            3.2f
        )
    }

    private fun drawOriginalTopRightGlassBar(
        canvas: Canvas,
        paint: Paint,
        boldPaint: Paint,
        width: Int,
        snapshot: TvDashboardSnapshot,
        wallpaperTitle: String = DEFAULT_WALLPAPER_TITLE
    ) {
        val marginX = 68f
        val capW = 424f
        val capH = 54f
        val capLeft = width - marginX - capW
        val capTop = 26f
        val capRect = RectF(capLeft, capTop, capLeft + capW, capTop + capH)
        val isSubApp = snapshot.activeTabIdx != 0
        paint.style = Paint.Style.FILL
        paint.color = if (isSubApp) 0xF2111827.toInt() else 0x68090F1E
        canvas.drawRoundRect(capRect, 27f, 27f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f
        paint.shader = LinearGradient(capLeft, capTop, capLeft, capTop + capH, 0x99FFFFFF.toInt(), 0x22FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(capRect, 27f, 27f, paint)
        paint.shader = null

        val iconColors = intArrayOf(
            0xFF38BDF8.toInt(), 0xFF34D399.toInt(), 0xFFFFFFFF.toInt(),
            0xFFF87171.toInt(), 0xFFFFFFFF.toInt(), 0xFF4ADE80.toInt(), 0xFFE2E8F0.toInt()
        )
        val step = capW / 7f
        for (i in 0 until 7) {
            val cx = capLeft + step * (i + 0.5f)
            val cy = capTop + capH / 2f
            paint.color = iconColors[i]
            paint.strokeWidth = 2.3f
            when (i) {
                0 -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawRoundRect(RectF(cx - 9f, cy - 8.5f, cx - 1.5f, cy - 1.5f), 2f, 2f, paint)
                    canvas.drawRoundRect(RectF(cx + 1.5f, cy - 8.5f, cx + 9f, cy - 1.5f), 2f, 2f, paint)
                    canvas.drawRoundRect(RectF(cx - 9f, cy + 1.5f, cx + 9f, cy + 8.5f), 2f, 2f, paint)
                }
                1 -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawOval(RectF(cx - 10.5f, cy - 6.5f, cx + 10.5f, cy + 6.5f), paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(cx, cy, 3.2f, paint)
                }
                2 -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawArc(RectF(cx - 8.5f, cy - 8.5f, cx + 8.5f, cy + 8.5f), 35f, 285f, false, paint)
                }
                3 -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawLine(cx - 9f, cy, cx + 9f, cy, paint)
                    canvas.drawLine(cx, cy - 9f, cx, cy + 9f, paint)
                    canvas.drawLine(cx - 5f, cy - 5f, cx + 5f, cy + 5f, paint)
                    canvas.drawLine(cx - 5f, cy + 5f, cx + 5f, cy - 5f, paint)
                }
                4 -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawRoundRect(RectF(cx - 9.5f, cy - 8f, cx + 9.5f, cy + 8f), 3f, 3f, paint)
                    canvas.drawLine(cx - 7f, cy + 5.5f, cx - 1.5f, cy - 1.5f, paint)
                    canvas.drawLine(cx - 1.5f, cy - 1.5f, cx + 6.5f, cy + 5.5f, paint)
                }
                5 -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawRoundRect(RectF(cx - 6.5f, cy - 9.5f, cx + 6.5f, cy + 9.5f), 2.5f, 2.5f, paint)
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(cx, cy + 5.8f, 1.6f, paint)
                }
                else -> {
                    paint.style = Paint.Style.STROKE
                    canvas.drawCircle(cx, cy, 6.8f, paint)
                    for (deg in 0 until 360 step 45) {
                        val rad = Math.toRadians(deg.toDouble())
                        val x1 = cx + kotlin.math.cos(rad).toFloat() * 6.8f
                        val y1 = cy + kotlin.math.sin(rad).toFloat() * 6.8f
                        val x2 = cx + kotlin.math.cos(rad).toFloat() * 9.5f
                        val y2 = cy + kotlin.math.sin(rad).toFloat() * 9.5f
                        canvas.drawLine(x1, y1, x2, y2, paint)
                    }
                    paint.style = Paint.Style.FILL
                    canvas.drawCircle(cx, cy, 2.4f, paint)
                }
            }
        }
        paint.style = Paint.Style.FILL

        val tvClean = WirelessTvCastEngine.friendlyTvName(snapshot.tvName, snapshot.tvName).take(16)
        val remoteShort = snapshot.remoteLabel.replace("Giọng nói 'Lâm ơi'", "'Lâm ơi'").take(24)
        boldPaint.textSize = 15f
        val pill2Text = "● $tvClean · $remoteShort"
        val p2W = boldPaint.measureText(pill2Text) + 28f
        val p2X = width - marginX - p2W
        if (!isSubApp) {
            val wpShort = ellipsizeText(wallpaperTitle, boldPaint, 290f)
            val pill1Text = "$wpShort · 3 phút"
            val p1W = boldPaint.measureText(pill1Text) + 28f
            val p1X = p2X - 10f - p1W
            drawPill(canvas, paint, boldPaint, p1X, 92f, pill1Text, 0xC408101E.toInt(), 0x777DD3FC, 15.5f, 0xFFE0F2FE.toInt(), 1.4f)
        }
        drawPill(canvas, paint, boldPaint, p2X, 92f, pill2Text, if (isSubApp) 0xFF0A241D.toInt() else 0xCC06221A.toInt(), 0xAA34D399.toInt(), 15.5f, 0xFFD1FAE5.toInt(), 1.5f)
    }

    private fun drawOriginalThreeRowTvHome(
        canvas: Canvas,
        paint: Paint,
        boldPaint: Paint,
        regPaint: Paint,
        strokePaint: Paint,
        width: Int,
        height: Int,
        snapshot: TvDashboardSnapshot,
        context: Context?,
        blurredBackdrop: Bitmap? = null
    ) {
        val channels = cachedTvChannels.ifEmpty { YouTubeAndLiveTvCatalogEngine.builtInChannels }
        val matches = DuyTvLiveSyncEngine.peekCachedHub().liveMatches
        val focRow = snapshot.homeRow.coerceIn(0, 2)
        val focCol = snapshot.homeCol.coerceAtLeast(0)

        val (eyebrow, accentArgb, headline, ctaText, subInfo) = when (focRow) {
            0 -> {
                val idx = focCol.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
                val ch = channels.getOrNull(idx)
                Quintuple(
                    "TRUYỀN HÌNH TRỰC TIẾP · KÊNH #${idx + 1} · ${(ch?.group ?: "VTV QUỐC GIA").uppercase(Locale.ROOT)}",
                    0xFFF87171.toInt(),
                    ch?.title ?: "VTV1 HD",
                    "▶ XEM TRỰC TIẾP",
                    "2 luồng HD dự phòng tự đổi · Bấm phím số ${idx + 1} mở tức thì · Full HD → 8K Ultra"
                )
            }
            1 -> {
                if (matches.isNotEmpty()) {
                    val m = matches.getOrNull(focCol.coerceIn(0, matches.size - 1)) ?: matches.first()
                    val srvTag = if (m.serverCount > 1) " · ${m.serverCount} luồng dự phòng" else ""
                    Quintuple(
                        "LỊCH BÓNG ĐÁ TRỰC TIẾP · ${m.tournament.ifBlank { "TRẬN CẦU ĐỈNH CAO" }.uppercase(Locale.ROOT)}",
                        0xFFFBBF24.toInt(),
                        "${m.homeTeam} vs ${m.awayTeam}",
                        "▶ XEM TRỰC TIẾP",
                        "${if (m.isLive) "ĐANG ĐÁ TRỰC TIẾP" else "Khởi tranh ${m.kickoffTime}"} · ${m.commentator.ifBlank { "Kho Gà TV" }}$srvTag"
                    )
                } else {
                    Quintuple(
                        "LỊCH BÓNG ĐÁ TRỰC TIẾP · 6 NGUỒN THỂ THAO HD",
                        0xFFFBBF24.toInt(),
                        "Trực Tiếp Bóng Đá Ngoại Hạng & Cúp C1",
                        "▶ TẢI LỊCH MỚI NHẤT",
                        "Tự động đồng bộ Kho Gà TV · Xôi Chè · CooCaa Sports HD"
                    )
                }
            }
            else -> {
                val app = LIVING_ROOM_APPS.getOrNull(focCol.coerceIn(0, LIVING_ROOM_APPS.size - 1)) ?: LIVING_ROOM_APPS.first()
                val cleanTv = WirelessTvCastEngine.friendlyTvName(snapshot.tvName, snapshot.tvName)
                Quintuple(
                    "ỨNG DỤNG PHÒNG KHÁCH · ${cleanTv.uppercase(Locale.ROOT)}",
                    0xFF34D399.toInt(),
                    if (app.id == "youtube") "YouTube TV 4K · 8K HDR" else "${app.title} · ${app.subtitle}",
                    "▶ BẤM OK MỞ NGAY",
                    "Phát độc lập toàn màn hình trên $cleanTv · Điều khiển giọng nói 'Lâm ơi' 24/7"
                )
            }
        }

        // Tóm tắt gọn tinh tế mục đang chọn ngay phía trên Dock (Y = 486 .. 534) — giữ thoáng 100% cửa sổ phong cảnh trung tâm!
        val marginX = LAYOUT_MARGIN_X
        val contentW = LAYOUT_CONTENT_W // 1784.0f đối xứng tuyệt đối trái/phải!

        val focusPillW = drawPill(
            canvas, paint, boldPaint,
            x = marginX, y = 491f,
            label = "$ctaText · $headline",
            bgColor = 0xE608101F.toInt(),
            borderColor = accentArgb,
            fontPx = 18.5f,
            textColor = 0xFFFFFFFF.toInt(),
            borderWidth = 1.8f
        )
        boldPaint.textSize = 16.5f
        val subTextFit = ellipsizeText(subInfo, boldPaint, (contentW - focusPillW - 44f).coerceAtLeast(320f))
        drawPill(
            canvas, paint, boldPaint,
            x = marginX + focusPillW + 12f, y = 493f,
            label = subTextFit,
            bgColor = 0xC8070E1B.toInt(),
            borderColor = 0x4D7DD3FC,
            fontPx = 16.5f,
            textColor = 0xFFF1F5F9.toInt(),
            borderWidth = 1.2f
        )

        // =========================================================================================
        // DOCK 3 KỆ NEO SÁT ĐÁY MÀN HÌNH (Y = 568 .. 1032, LỀ ĐÁY 48px = 4.44% AN TOÀN TV 32"–200"+)
        // ĐỐI XỨNG TUYỆT ĐỐI X = 68.0 .. 1852.0 CHO CẢ 3 KỆ (0.0px LỆCH PHẢI!)
        // =========================================================================================

        // --- KỆ 1: TRUYỀN HÌNH TRỰC TIẾP (7 CỘT, Y = 582 .. 698) ---
        val chCols = 7
        val chGap = 16f
        val chW = (contentW - chGap * (chCols - 1)) / chCols // 241.14285f
        val chH = 116f
        val chTop = 582f
        val row1TitleY = 568f
        val activeChCol = if (focRow == 0) focCol.coerceIn(0, (channels.size - 1).coerceAtLeast(0)) else 0
        val chPageStart = (activeChCol / chCols) * chCols
        val totalChPages = ((channels.size + chCols - 1) / chCols).coerceAtLeast(1)
        val curChPage = (chPageStart / chCols) + 1

        drawShelfHeaderBar(
            canvas = canvas,
            paint = paint,
            boldPaint = boldPaint,
            strokePaint = strokePaint,
            marginX = marginX,
            contentW = contentW,
            baselineY = row1TitleY,
            dotColor = 0xFF38BDF8.toInt(),
            leftLabel = "TRUYỀN HÌNH TRỰC TIẾP · ${channels.size} KÊNH HD",
            leftColor = 0xFFFFFFFF.toInt(),
            rightLabel = "Trang $curChPage/$totalChPages · Phím số 1–9 chuyển tức thì",
            rightColor = 0xFFE0F2FE.toInt()
        )

        val visibleChannels = channels.drop(chPageStart).take(chCols)
        visibleChannels.forEachIndexed { idx, ch ->
            val globalIdx = chPageStart + idx
            val isFocused = (focRow == 0 && globalIdx == activeChCol)
            val left = marginX + idx * (chW + chGap)
            val rect = RectF(left, chTop, left + chW, chTop + chH)

            val logoBmp = loadChannelLogoBitmap(context, ch.id.ifBlank { ch.title })
                ?: loadChannelLogoBitmap(context, ch.title)

            // Thẻ Kính Pha Lê Trong Suốt ~24% Alpha + 20px Backdrop Blur: xuyên thấu cảnh nền thiên nhiên/mùa lễ hội!
            drawFrostedCrystalCard(
                canvas = canvas,
                paint = paint,
                blurredBackdrop = blurredBackdrop,
                rect = rect,
                cornerRadius = 22f,
                topTintArgb = if (isFocused) 0x4F1A345C else 0x3D121A2B,
                botTintArgb = if (isFocused) 0x5910223E else 0x470B1120,
                borderTopArgb = when {
                    isFocused -> 0xFF00E5FF.toInt()
                    globalIdx == 0 -> 0xCCFDE047.toInt()
                    else -> 0x6EFFFFFF
                },
                borderBotArgb = when {
                    isFocused -> 0xFFFFFFFF.toInt()
                    globalIdx == 0 -> 0x55FDE047
                    else -> 0x24FFFFFF
                },
                borderWidth = if (isFocused) 3.6f else if (globalIdx == 0) 1.8f else 1.35f
            )

            if (logoBmp != null && !logoBmp.isRecycled) {
                val maxLW = chW * 0.62f
                val maxLH = 54f
                val sc = kotlin.math.min(maxLW / logoBmp.width.toFloat(), maxLH / logoBmp.height.toFloat())
                val lw = logoBmp.width * sc
                val lh = logoBmp.height * sc
                val lx = left + (chW - lw) / 2f
                val ly = chTop + 13f + (maxLH - lh) / 2f
                canvas.drawBitmap(logoBmp, null, RectF(lx, ly + 2.4f, lx + lw, ly + lh + 2.4f), logoDropShadowPaint)
                canvas.drawBitmap(logoBmp, null, RectF(lx, ly, lx + lw, ly + lh), paint)
            } else {
                val callSign = ch.title.replace(" HD", "", true).take(8)
                val badgeRect = RectF(left + 32f, chTop + 17f, left + chW - 32f, chTop + 65f)
                paint.shader = LinearGradient(
                    badgeRect.left, badgeRect.top, badgeRect.right, badgeRect.bottom,
                    if (callSign.startsWith("VTV", true)) 0x7AB91C1C else 0x7A0F766E,
                    0x660F172A,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRoundRect(badgeRect, 12f, 12f, paint)
                paint.shader = null
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.3f
                paint.color = 0x77FFFFFF
                canvas.drawRoundRect(badgeRect, 12f, 12f, paint)
                paint.style = Paint.Style.FILL
                boldPaint.textSize = 20.5f
                boldPaint.color = 0xFFFFFFFF.toInt()
                val tw = boldPaint.measureText(callSign)
                canvas.drawText(callSign, left + (chW - tw) / 2f, chTop + 48f, boldPaint)
            }

            // Viên nang kính khói siêu nét ôm sát nhãn kênh (>12:1 WCAG AAA contrast ngay cả trên nền tuyết trắng & 4:2:0 HDMI!)
            val labelText = ellipsizeText(if (globalIdx == 0) "★ ${ch.title}" else "${globalIdx + 1}. ${ch.title}", boldPaint.apply { textSize = 16f }, chW - 48f)
            val pillRight = (left + 10f + boldPaint.measureText(labelText) + 36f).coerceAtMost(left + chW - 10f)
            val lblPill = RectF(left + 10f, chTop + chH - 34f, pillRight, chTop + chH - 7f)
            paint.style = Paint.Style.FILL
            paint.color = 0xDF070D1A.toInt()
            canvas.drawRoundRect(lblPill, 9.5f, 9.5f, paint)
            boldPaint.color = if (globalIdx == 0) 0xFFFFE066.toInt() else 0xFFFFFFFF.toInt()
            canvas.drawText(labelText, left + 17f, chTop + chH - 14.5f, boldPaint)

            paint.color = if (isFocused) 0xFF10B981.toInt() else 0xFFEF4444.toInt()
            canvas.drawCircle(pillRight - 11.5f, chTop + chH - 20.5f, 4.6f, paint)
        }

        // --- KỆ 2: LỊCH BÓNG ĐÁ TRỰC TIẾP (5 CỘT ĐỐI XỨNG TUYỆT ĐỐI X = 68 .. 1852, Y = 744 .. 864) ---
        val row2TitleY = 730f
        val row2Header = if (matches.isNotEmpty()) {
            "LỊCH BÓNG ĐÁ TRỰC TIẾP · ${matches.size} TRẬN"
        } else {
            "LỊCH BÓNG ĐÁ TRỰC TIẾP"
        }
        drawShelfHeaderBar(
            canvas = canvas,
            paint = paint,
            boldPaint = boldPaint,
            strokePaint = strokePaint,
            marginX = marginX,
            contentW = contentW,
            baselineY = row2TitleY,
            dotColor = 0xFFFBBF24.toInt(),
            leftLabel = row2Header,
            leftColor = 0xFFFFE066.toInt(),
            rightLabel = "Kho Gà TV · Xôi Chè · CooCaa Sports FHD 60fps",
            rightColor = 0xFFFEF08A.toInt()
        )

        val mCols = 5
        val mGap = 16f
        val mW = (contentW - mGap * (mCols - 1)) / mCols // 344.0f chính xác 100%!
        val mH = 120f
        val mTop = 744f

        if (matches.isNotEmpty()) {
            val activeMCol = if (focRow == 1) focCol.coerceIn(0, matches.size - 1) else 0
            val mPageStart = (activeMCol / mCols) * mCols
            matches.drop(mPageStart).take(mCols).forEachIndexed { idx, match ->
                val globalIdx = mPageStart + idx
                val isFocused = (focRow == 1 && globalIdx == activeMCol)
                val left = marginX + idx * (mW + mGap)
                val rect = RectF(left, mTop, left + mW, mTop + mH)

                drawFrostedCrystalCard(
                    canvas = canvas,
                    paint = paint,
                    blurredBackdrop = blurredBackdrop,
                    rect = rect,
                    cornerRadius = 22f,
                    topTintArgb = when {
                        isFocused -> 0x521B336B
                        match.isLive -> 0x452A101A
                        else -> 0x40121A2B
                    },
                    botTintArgb = when {
                        isFocused -> 0x5C0F1F44
                        match.isLive -> 0x52140B14
                        else -> 0x4D0A101E
                    },
                    borderTopArgb = when {
                        isFocused -> 0xFFFFFFFF.toInt()
                        match.isLive -> 0xCCEF4444.toInt()
                        else -> 0x68FFFFFF
                    },
                    borderBotArgb = when {
                        isFocused -> 0xFFFBBF24.toInt()
                        match.isLive -> 0x38EF4444
                        else -> 0x22FFFFFF
                    },
                    borderWidth = if (isFocused) 3.4f else 1.35f
                )

                val badgeBg = if (match.isLive) 0xEBDC2626.toInt() else 0xE00284C7.toInt()
                val badgeLbl = if (match.isLive) "● LIVE ${match.kickoffTime}" else match.kickoffTime.ifBlank { "HÔM NAY" }
                boldPaint.textSize = 14f
                val bRect = RectF(left + 15f, mTop + 12f, left + 15f + boldPaint.measureText(badgeLbl) + 18f, mTop + 36f)
                paint.color = badgeBg
                canvas.drawRoundRect(bRect, 8f, 8f, paint)
                boldPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawText(badgeLbl, left + 24f, mTop + 29.5f, boldPaint)

                val blvBase = match.commentator.ifBlank { "Kho Gà TV" }.take(14)
                val blv = if (match.serverCount > 1) "$blvBase · ${match.serverCount} link" else blvBase
                boldPaint.textSize = 13.5f
                val blvW = boldPaint.measureText(blv)
                val blvPill = RectF(left + mW - 14f - blvW - 16f, mTop + 12f, left + mW - 14f, mTop + 36f)
                paint.color = 0xE0070D19.toInt()
                canvas.drawRoundRect(blvPill, 8f, 8f, paint)
                boldPaint.color = 0xFFFFE066.toInt()
                canvas.drawText(blv, left + mW - 22f - blvW, mTop + 29f, boldPaint)

                boldPaint.textSize = 18.5f
                val homeStr = ellipsizeText(match.homeTeam, boldPaint, mW - 44f)
                val homeW = boldPaint.measureText(homeStr)
                val homePill = RectF(left + 14f, mTop + 46f, (left + 14f + homeW + 20f).coerceAtMost(left + mW - 14f), mTop + 76f)
                paint.color = 0xE0070D19.toInt()
                canvas.drawRoundRect(homePill, 8.5f, 8.5f, paint)
                boldPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawText(homeStr, left + 24f, mTop + 67.5f, boldPaint)

                boldPaint.textSize = 17f
                val awayStr = ellipsizeText("vs ${match.awayTeam}", boldPaint, mW - 114f)
                val awayW = boldPaint.measureText(awayStr)
                val awayPill = RectF(left + 14f, mTop + 80f, (left + 14f + awayW + 20f).coerceAtMost(left + mW - 86f), mTop + 109f)
                paint.color = 0xE0070D19.toInt()
                canvas.drawRoundRect(awayPill, 8.5f, 8.5f, paint)
                boldPaint.color = 0xFFE0F2FE.toInt()
                canvas.drawText(awayStr, left + 24f, mTop + 100.5f, boldPaint)

                val xemPill = RectF(left + mW - 80f, mTop + 80f, left + mW - 14f, mTop + 109f)
                paint.color = 0xE6070D19.toInt()
                canvas.drawRoundRect(xemPill, 8.5f, 8.5f, paint)
                boldPaint.textSize = 14f
                boldPaint.color = if (isFocused) 0xFF86EFAC.toInt() else 0xFFFFE066.toInt()
                canvas.drawText("XEM ▸", left + mW - 70f, mTop + 100f, boldPaint)
            }
        } else {
            val barRect = RectF(marginX, mTop, marginX + contentW, mTop + mH)
            drawFrostedCrystalCard(
                canvas = canvas,
                paint = paint,
                blurredBackdrop = blurredBackdrop,
                rect = barRect,
                cornerRadius = 22f,
                topTintArgb = 0x3D121A2B,
                botTintArgb = 0x4A0A101E,
                borderTopArgb = 0x62FFFFFF,
                borderBotArgb = 0x22FFFFFF,
                borderWidth = 1.4f
            )
            paint.color = 0xCC0B111E.toInt()
            canvas.drawRoundRect(RectF(marginX + 16f, mTop + 40f, marginX + contentW - 16f, mTop + 80f), 10f, 10f, paint)
            boldPaint.textSize = 18.5f
            boldPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawText("Đang đồng bộ lịch thi đấu trực tiếp từ 6 nguồn thể thao HD (Kho Gà · Xôi Chè · CooCaa)...", marginX + 28f, mTop + 67f, boldPaint)
            boldPaint.color = 0xFFFDE047.toInt()
            canvas.drawText("TẢI LẠI ▸", marginX + contentW - 132f, mTop + 67f, boldPaint)
        }

        // --- KỆ 3: DOCK ỨNG DỤNG & KHO PHIM NEO SÁT ĐÁY (7 CỘT, Y = 912 .. 1032, LỀ ĐÁY 48px) ---
        val row3TitleY = 898f
        drawShelfHeaderBar(
            canvas = canvas,
            paint = paint,
            boldPaint = boldPaint,
            strokePaint = strokePaint,
            marginX = marginX,
            contentW = contentW,
            baselineY = row3TitleY,
            dotColor = 0xFF34D399.toInt(),
            leftLabel = "ỨNG DỤNG PHÒNG KHÁCH · KHO PHIM FHD · 2K · 4K · 8K ULTRA",
            leftColor = 0xFFA7F3D0.toInt(),
            rightLabel = "✨ Hỏi Gemini & gọi \"Lâm ơi\" ngay cả khi tắt màn hình ĐT",
            rightColor = 0xFFD1FAE5.toInt()
        )

        val aCols = 7
        val aGap = 16f
        val aW = (contentW - aGap * (aCols - 1)) / aCols // 241.14285f
        val aH = 120f
        val aTop = 912f

        LIVING_ROOM_APPS.take(aCols).forEachIndexed { idx, app ->
            val isFocused = (focRow == 2 && focCol == idx)
            val left = marginX + idx * (aW + aGap)
            val rect = RectF(left, aTop, left + aW, aTop + aH)

            // Nền kính pha lê trong suốt đồng nhất cho CẢ 7 Ô (kể cả YouTube — xóa bỏ ô trắng đục che cảnh nền!)
            drawFrostedCrystalCard(
                canvas = canvas,
                paint = paint,
                blurredBackdrop = blurredBackdrop,
                rect = rect,
                cornerRadius = 22f,
                topTintArgb = if (isFocused) 0x4F1A345C else 0x3D121A2B,
                botTintArgb = if (isFocused) 0x5910223E else 0x470B1120,
                borderTopArgb = if (isFocused) 0xFFFFFFFF.toInt() else 0x6EFFFFFF,
                borderBotArgb = if (isFocused) 0xFF38BDF8.toInt() else 0x24FFFFFF,
                borderWidth = if (isFocused) 3.4f else 1.35f
            )

            if (app.id == "youtube") {
                val icX = left + aW / 2f
                val icY = aTop + 42f
                val ytBox = RectF(icX - 27f, icY - 19f, icX + 27f, icY + 19f)
                paint.style = Paint.Style.FILL
                paint.shader = LinearGradient(ytBox.left, ytBox.top, ytBox.right, ytBox.bottom, 0xA8FF1E1E.toInt(), 0xBDCC0000.toInt(), Shader.TileMode.CLAMP)
                canvas.drawRoundRect(ytBox, 11f, 11f, paint)
                paint.shader = null
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.5f
                paint.color = 0xAAFF9E9E.toInt()
                canvas.drawRoundRect(ytBox, 11f, 11f, paint)
                paint.style = Paint.Style.FILL
                val tri = Path().apply {
                    moveTo(icX - 6f, icY - 8.5f)
                    lineTo(icX - 6f, icY + 8.5f)
                    lineTo(icX + 9.5f, icY)
                    close()
                }
                paint.color = 0xFFFFFFFF.toInt()
                canvas.drawPath(tri, paint)

                boldPaint.textSize = 18f
                val tw = boldPaint.measureText("YouTube")
                val lblPill = RectF(icX - tw / 2f - 14f, aTop + 78f, icX + tw / 2f + 14f, aTop + 106f)
                paint.color = 0xE0070D19.toInt()
                canvas.drawRoundRect(lblPill, 8.5f, 8.5f, paint)
                boldPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawText("YouTube", icX - tw / 2f, aTop + 98f, boldPaint)
            } else if (app.id == "duytv_cinema") {
                boldPaint.textSize = 27.5f
                val dW = boldPaint.measureText("DUY")
                val tW = boldPaint.measureText("TV")
                val startX = left + (aW - (dW + tW)) / 2f
                val wmPill = RectF(startX - 13f, aTop + 20f, startX + dW + tW + 13f, aTop + 59f)
                paint.style = Paint.Style.FILL
                paint.color = 0xE0070D19.toInt()
                canvas.drawRoundRect(wmPill, 10f, 10f, paint)
                boldPaint.color = 0xFFFF8A8A.toInt()
                canvas.drawText("DUY", startX, aTop + 49.5f, boldPaint)
                boldPaint.color = 0xFF7DD3FC.toInt()
                canvas.drawText("TV", startX + dW, aTop + 49.5f, boldPaint)
                val tagLbl = "4K · 8K ULTRA"
                boldPaint.textSize = 13f
                val pillW = boldPaint.measureText(tagLbl) + 28f
                drawPill(
                    canvas, paint, boldPaint,
                    x = left + (aW - pillW) / 2f, y = aTop + 70f,
                    label = tagLbl,
                    bgColor = 0xE0070D19.toInt(),
                    borderColor = 0xCC38BDF8.toInt(),
                    fontPx = 13f,
                    textColor = 0xFFE0F2FE.toInt(),
                    borderWidth = 1.3f
                )
            } else {
                // Huy hiệu Icon Pha Lê Ngọc Trong Suốt (~36% tint + viền sáng neon-pastel) thay cho khối hộp đục!
                val (jewelFill, jewelBorder) = when (app.id) {
                    "theater" -> 0x5CFA3E68 to 0xCCFDA4AF.toInt()
                    "series" -> 0x5C0EA5E9 to 0xCC7DD3FC.toInt()
                    "livetv_all" -> 0x5C10B981 to 0xCC6EE7B7.toInt()
                    "bolero" -> 0x5CF59E0B to 0xCCFDE047.toInt()
                    else -> 0x5C64748B to 0xCCBAE6FD.toInt()
                }
                val icX = left + aW / 2f
                val icY = aTop + 42f
                val badgeBox = RectF(icX - 24f, icY - 20f, icX + 24f, icY + 20f)
                paint.style = Paint.Style.FILL
                paint.color = jewelFill
                canvas.drawRoundRect(badgeBox, 13f, 13f, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1.7f
                paint.color = jewelBorder
                canvas.drawRoundRect(badgeBox, 13f, 13f, paint)

                paint.strokeWidth = 2.2f
                paint.color = 0xFFFFFFFF.toInt()
                when (app.id) {
                    "theater" -> {
                        canvas.drawLine(icX - 15f, icY - 8f, icX + 15f, icY - 8f, paint)
                        paint.style = Paint.Style.FILL
                        val pTri = Path().apply {
                            moveTo(icX - 5f, icY - 1f)
                            lineTo(icX - 5f, icY + 12f)
                            lineTo(icX + 8.5f, icY + 5.5f)
                            close()
                        }
                        canvas.drawPath(pTri, paint)
                    }
                    "series" -> {
                        canvas.drawRoundRect(RectF(icX - 13f, icY - 8f, icX + 13f, icY + 10f), 3.5f, 3.5f, paint)
                        canvas.drawLine(icX - 8f, icY - 13f, icX + 8f, icY - 13f, paint)
                    }
                    "livetv_all" -> {
                        canvas.drawRoundRect(RectF(icX - 13f, icY - 6.5f, icX + 13f, icY + 10.5f), 3.5f, 3.5f, paint)
                        canvas.drawLine(icX - 6.5f, icY - 14f, icX, icY - 6.5f, paint)
                        canvas.drawLine(icX + 6.5f, icY - 14f, icX, icY - 6.5f, paint)
                    }
                    "bolero" -> {
                        canvas.drawCircle(icX, icY, 11.5f, paint)
                        paint.style = Paint.Style.FILL
                        canvas.drawCircle(icX, icY, 3.8f, paint)
                    }
                    else -> {
                        canvas.drawCircle(icX, icY, 8f, paint)
                        for (deg in 0 until 360 step 45) {
                            val rad = Math.toRadians(deg.toDouble())
                            canvas.drawLine(
                                icX + kotlin.math.cos(rad).toFloat() * 8f,
                                icY + kotlin.math.sin(rad).toFloat() * 8f,
                                icX + kotlin.math.cos(rad).toFloat() * 12.5f,
                                icY + kotlin.math.sin(rad).toFloat() * 12.5f,
                                paint
                            )
                        }
                    }
                }
                paint.style = Paint.Style.FILL

                boldPaint.textSize = 17.5f
                val fitTitle = ellipsizeText(app.title, boldPaint, aW - 28f)
                val tw = boldPaint.measureText(fitTitle)
                val pillHalf = (tw / 2f + 13f).coerceAtMost(aW / 2f - 7f)
                val lblPill = RectF(icX - pillHalf, aTop + 78f, icX + pillHalf, aTop + 106f)
                paint.color = 0xE0070D19.toInt()
                canvas.drawRoundRect(lblPill, 8.5f, 8.5f, paint)
                boldPaint.color = 0xFFFFFFFF.toInt()
                canvas.drawText(fitTitle, icX - tw / 2f, aTop + 98f, boldPaint)
            }
        }

        // Thanh hướng dẫn phím tắt, chuột máy tính & AI Gemini sắc nét ở góc phải đáy (capsule kính khói chống chói nền tuyết)
        val hintLegend = "🖱️ Chuột / Remote: Di chuyển   ·   [OK / Chuột Trái] Mở   ·   [BACK / Chuột Phải] Quay lại   ·   ✨ \"Lâm ơi\" AI 24/7"
        boldPaint.textSize = 14.5f
        val hw = boldPaint.measureText(hintLegend)
        val hintLeft = (marginX + contentW - hw - 28f).coerceAtLeast(marginX)
        val hintRect = RectF(hintLeft, 1041f, marginX + contentW, 1069f)
        paint.style = Paint.Style.FILL
        paint.color = 0xCC060C18.toInt()
        canvas.drawRoundRect(hintRect, 14f, 14f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f
        paint.color = 0x44FFFFFF
        canvas.drawRoundRect(hintRect, 14f, 14f, paint)
        paint.style = Paint.Style.FILL
        drawCrispTvText(canvas, boldPaint, strokePaint, hintLegend, hintLeft + 14f, 1060f, 0xFFF1F5F9.toInt(), 2.8f)
    }

    private fun drawShelfHeaderBar(
        canvas: Canvas,
        paint: Paint,
        boldPaint: Paint,
        strokePaint: Paint,
        marginX: Float,
        contentW: Float,
        baselineY: Float,
        dotColor: Int,
        leftLabel: String,
        leftColor: Int,
        rightLabel: String,
        rightColor: Int
    ) {
        boldPaint.textSize = 16.5f
        val lw = boldPaint.measureText(leftLabel)
        val leftPill = RectF(marginX, baselineY - 21f, marginX + 34f + lw, baselineY + 7f)
        paint.style = Paint.Style.FILL
        paint.color = 0xCC060C18.toInt()
        canvas.drawRoundRect(leftPill, 14f, 14f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.15f
        paint.color = (dotColor and 0x00FFFFFF) or 0x66000000
        canvas.drawRoundRect(leftPill, 14f, 14f, paint)
        paint.style = Paint.Style.FILL
        paint.color = dotColor
        canvas.drawCircle(marginX + 14f, baselineY - 6.5f, 4.8f, paint)
        drawCrispTvText(canvas, boldPaint, strokePaint, leftLabel, marginX + 25f, baselineY - 1f, leftColor, 3.2f)

        boldPaint.textSize = 15f
        val rw = boldPaint.measureText(rightLabel)
        val rightLeft = marginX + contentW - rw - 24f
        val rightPill = RectF(rightLeft, baselineY - 20f, marginX + contentW, baselineY + 7f)
        paint.style = Paint.Style.FILL
        paint.color = 0xC4060C18.toInt()
        canvas.drawRoundRect(rightPill, 13.5f, 13.5f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.05f
        paint.color = 0x42FFFFFF
        canvas.drawRoundRect(rightPill, 13.5f, 13.5f, paint)
        paint.style = Paint.Style.FILL
        drawCrispTvText(canvas, boldPaint, strokePaint, rightLabel, rightLeft + 12f, baselineY - 1f, rightColor, 3.0f)
    }

    private fun drawCrispTvText(
        canvas: Canvas,
        fillPaint: Paint,
        strokePaint: Paint,
        text: String,
        x: Float,
        y: Float,
        fillColor: Int,
        strokeWidth: Float = 3.8f,
        strokeColor: Int = 0xF0030712.toInt()
    ) {
        if (text.isEmpty()) return
        strokePaint.typeface = fillPaint.typeface
        strokePaint.textSize = fillPaint.textSize
        strokePaint.letterSpacing = fillPaint.letterSpacing
        strokePaint.strokeWidth = strokeWidth
        strokePaint.color = strokeColor
        canvas.drawText(text, x, y, strokePaint)
        fillPaint.color = fillColor
        canvas.drawText(text, x, y, fillPaint)
    }

    private fun drawAiConciergeVisualOverlayCard(
        canvas: Canvas,
        paint: Paint,
        boldPaint: Paint,
        regPaint: Paint,
        strokePaint: Paint,
        card: TvAiConciergeCard,
        blurredBackdrop: Bitmap?
    ) {
        val left = 564f
        val right = 1212f
        val top = 132f
        val bot = 436f
        val w = right - left
        val rect = RectF(left, top, right, bot)

        drawFrostedCrystalCard(
            canvas = canvas,
            paint = paint,
            blurredBackdrop = blurredBackdrop,
            rect = rect,
            cornerRadius = 24f,
            topTintArgb = 0xD6081226.toInt(),
            botTintArgb = 0xE8050A16.toInt(),
            borderTopArgb = 0xFF38BDF8.toInt(),
            borderBotArgb = 0xBBA855F7.toInt(),
            borderWidth = 2.2f
        )

        // Header badge + nút Đóng
        drawPill(
            canvas = canvas,
            paint = paint,
            textPaint = boldPaint,
            x = left + 18f,
            y = top + 16f,
            label = card.badge,
            bgColor = 0xCC1E1B4B.toInt(),
            borderColor = 0xFF38BDF8.toInt(),
            fontPx = 14.5f,
            textColor = 0xFF7DD3FC.toInt(),
            borderWidth = 1.4f
        )
        drawPill(
            canvas = canvas,
            paint = paint,
            textPaint = boldPaint,
            x = right - 102f,
            y = top + 16f,
            label = "✕ ĐÓNG",
            bgColor = 0xCC1E293B.toInt(),
            borderColor = 0x66FFFFFF,
            fontPx = 13.5f,
            textColor = 0xFFE2E8F0.toInt(),
            borderWidth = 1.2f
        )

        boldPaint.textSize = 18.5f
        val qStr = ellipsizeText("🎙️ \"${card.question}\"", boldPaint, w - 36f)
        drawCrispTvText(canvas, boldPaint, strokePaint, qStr, left + 20f, top + 80f, 0xFFFFE066.toInt(), 3.4f)

        // Ngắt dòng thông minh câu trả lời AI (tối đa 4 dòng cực rõ từ khoảng cách 4m)
        regPaint.textSize = 18f
        val wrapped = wrapTvTextLines(card.answerBody, regPaint, w - 40f, maxLines = 4)
        var lineY = top + 114f
        for (ln in wrapped) {
            drawCrispTvText(canvas, regPaint, strokePaint, ln, left + 20f, lineY, 0xFFF8FAFC.toInt(), 3.2f)
            lineY += 26f
        }

        if (card.bulletHighlights.isNotEmpty()) {
            boldPaint.textSize = 15.5f
            var chipY = lineY + 4f
            for (hl in card.bulletHighlights.take(2)) {
                val fitHl = ellipsizeText("✦ $hl", boldPaint, w - 44f)
                drawCrispTvText(canvas, boldPaint, strokePaint, fitHl, left + 22f, chipY, 0xFFA7F3D0.toInt(), 3.0f)
                chipY += 23f
            }
        }

        if (card.actionLabel.isNotBlank()) {
            drawPill(
                canvas = canvas,
                paint = paint,
                textPaint = boldPaint,
                x = left + 18f,
                y = bot - 50f,
                label = "▶ ${card.actionLabel}",
                bgColor = 0xE60284C7.toInt(),
                borderColor = 0xFF7DD3FC.toInt(),
                fontPx = 16f,
                textColor = 0xFFFFFFFF.toInt(),
                borderWidth = 1.6f
            )
        }
        boldPaint.textSize = 13.5f
        val hintStr = "Chuột Trái / OK để mở · BACK để đóng"
        val hw = boldPaint.measureText(hintStr)
        drawCrispTvText(canvas, boldPaint, strokePaint, hintStr, right - 18f - hw, bot - 23f, 0xFFCBD5E1.toInt(), 2.8f)
    }

    private fun wrapTvTextLines(text: String, textPaint: Paint, maxWidth: Float, maxLines: Int): List<String> {
        val clean = text.replace('\n', ' ').replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return emptyList()
        val words = clean.split(' ')
        val lines = ArrayList<String>(maxLines)
        var current = StringBuilder()
        var idx = 0
        while (idx < words.size) {
            val w = words[idx]
            val candidate = if (current.isEmpty()) w else "$current $w"
            if (textPaint.measureText(candidate) <= maxWidth || current.isEmpty()) {
                current.clear()
                current.append(candidate)
                idx++
            } else {
                if (lines.size == maxLines - 1) {
                    val rest = (listOf(current.toString()) + words.subList(idx, words.size)).joinToString(" ")
                    lines.add(ellipsizeText(rest, textPaint, maxWidth))
                    return lines
                }
                lines.add(current.toString())
                current = StringBuilder()
            }
        }
        if (current.isNotEmpty() && lines.size < maxLines) {
            lines.add(ellipsizeText(current.toString(), textPaint, maxWidth))
        }
        return lines
    }

    /**
     * Con trỏ chuột Spatial Neon-Obsidian 46×64px chuẩn 10-foot Living-Room TV:
     * - Vòng tâm ngắm phát sáng tại đúng mũi nhọn (mx, my) + thân mũi tên Obsidian đen viền đôi Neon Cyan/Gold
     *   -> Nổi bật 100% dù đặt trên nền tuyết trắng #FFFFFF hay nền phim đen OLED #000000!
     * - Nhãn mục tiêu thông minh "🖱️ <Mục đang trỏ>" tự động lật trái/phải không bao giờ tràn mép màn hình!
     */
    private fun drawSpatialNeonObsidianMouseCursor(
        canvas: Canvas,
        paint: Paint,
        boldPaint: Paint,
        width: Int,
        height: Int,
        mc: TvMouseCursor
    ) {
        val mx = mc.x.coerceIn(18f, width - 18f)
        val my = mc.y.coerceIn(18f, height - 18f)
        val hasTarget = mc.hoverLabel.isNotBlank()
        val rimColor = if (hasTarget) 0xFF00F0FF.toInt() else 0xFFFFE066.toInt()

        // 1. Vòng tâm ngắm quang học (Spatial Target Reticle) tại mũi trỏ
        paint.style = Paint.Style.FILL
        paint.color = 0x3800F0FF
        canvas.drawCircle(mx, my, if (hasTarget) 18f else 13f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.4f
        paint.color = rimColor
        canvas.drawCircle(mx, my, if (hasTarget) 14f else 10f, paint)

        // 2. Mũi tên Spatial 46×64px (Bóng đổ sâu + Viền ngoài Neon + Viền trắng + Lõi Obsidian Đậm)
        val arrow = Path().apply {
            moveTo(mx, my)
            lineTo(mx, my + 52f)
            lineTo(mx + 14.5f, my + 39.5f)
            lineTo(mx + 24.5f, my + 61f)
            lineTo(mx + 33f, my + 56.5f)
            lineTo(mx + 23f, my + 35.5f)
            lineTo(mx + 41f, my + 35.5f)
            close()
        }
        val shadowArrow = Path().apply {
            addPath(arrow, 3.5f, 4.5f)
        }
        paint.style = Paint.Style.FILL
        paint.color = 0xB8000000.toInt()
        canvas.drawPath(shadowArrow, paint)

        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeWidth = 7.2f
        paint.color = rimColor
        canvas.drawPath(arrow, paint)

        paint.strokeWidth = 3.8f
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawPath(arrow, paint)

        paint.style = Paint.Style.FILL
        paint.color = 0xF2060B16.toInt()
        canvas.drawPath(arrow, paint)

        // Điểm nhân phát sáng ở mũi chuột
        paint.color = rimColor
        canvas.drawCircle(mx + 4.5f, my + 8.5f, 2.6f, paint)

        // 3. Viên nang hiển thị tên mục chuột đang trỏ tới (tự động đảo sang trái khi gần mép phải màn hình)
        val badgeLabel = if (hasTarget) "🖱️ ${mc.hoverLabel}" else "🖱️ Chuột DuyBox"
        boldPaint.textSize = 15.5f
        val pillW = boldPaint.measureText(badgeLabel) + 28f
        val placeLeft = (mx + 48f + pillW > width - 24f)
        val badgeX = if (placeLeft) (mx - 14f - pillW).coerceAtLeast(18f) else mx + 46f
        val badgeY = (my + 20f).coerceIn(18f, height - 54f)
        drawPill(
            canvas = canvas,
            paint = paint,
            textPaint = boldPaint,
            x = badgeX,
            y = badgeY,
            label = badgeLabel,
            bgColor = 0xEB050B16.toInt(),
            borderColor = rimColor,
            fontPx = 15.5f,
            textColor = 0xFFFFFFFF.toInt(),
            borderWidth = 1.9f
        )
    }

    internal fun computeCenterCropSrcRectPure(
        srcW: Int,
        srcH: Int,
        dstW: Float,
        dstH: Float
    ): IntArray {
        if (srcW <= 0 || srcH <= 0 || dstW <= 0f || dstH <= 0f) return intArrayOf(0, 0, srcW.coerceAtLeast(1), srcH.coerceAtLeast(1))
        // YouTube hqdefault.jpg (480x360) embeds a 480x270 16:9 image with 45px black letterbox bars top & bottom.
        val baseTop = if (srcW == 480 && srcH == 360) 45 else 0
        val baseH = if (srcW == 480 && srcH == 360) 270 else srcH
        val targetRatio = dstW / dstH
        val srcRatio = srcW.toFloat() / baseH.toFloat()
        return if (srcRatio > targetRatio) {
            val cropW = (baseH * targetRatio).toInt().coerceIn(1, srcW)
            val left = (srcW - cropW) / 2
            intArrayOf(left, baseTop, left + cropW, baseTop + baseH)
        } else {
            val cropH = (srcW / targetRatio).toInt().coerceIn(1, baseH)
            val top = baseTop + (baseH - cropH) / 2
            intArrayOf(0, top, srcW, top + cropH)
        }
    }

    private fun drawSubGridScreen(
        canvas: Canvas,
        paint: Paint,
        boldPaint: Paint,
        strokePaint: Paint,
        width: Int,
        height: Int,
        snapshot: TvDashboardSnapshot
    ) {
        val cards = snapshot.cards
        val focusedIdx = snapshot.cursor.contentIndex.coerceIn(0, (cards.size - 1).coerceAtLeast(0))
        val heroCard = cards.getOrNull(focusedIdx) ?: cards.firstOrNull()

        val eyebrow = when (snapshot.activeTabIdx) {
            TAB_YOUTUBE_TV -> "▶ YOUTUBE TV 4K · GOOGLE TV LEANBACK ĐỘC LẬP · BẤM OK PHÁT 4K · BACK VỀ MÀN HÌNH CHÍNH"
            2 -> "KHO PHIM FHD · 2K · 4K · 8K · BẤM BACK / CHUỘT PHẢI VỀ MÀN HÌNH CHÍNH 3 KỆ"
            else -> "BẢNG KÊNH TRUYỀN HÌNH HD"
        }
        drawPill(canvas, paint, boldPaint, 68f, 136f, eyebrow, 0xFFE50914.toInt(), 0xFFFCA5A5.toInt(), 16f, 0xFFFFFFFF.toInt())

        boldPaint.textSize = 46f
        drawCrispTvText(canvas, boldPaint, strokePaint, ellipsizeText(heroCard?.title ?: "DUYTV 4K · 8K", boldPaint, 1280f), 68f, 214f, 0xFFFFFFFF.toInt(), 4.2f)

        var ctaX = 68f
        ctaX += drawPill(canvas, paint, boldPaint, ctaX, 234f, "▶ BẤM OK PHÁT NGAY", 0xFFE50914.toInt(), 0xFFFFFFFF.toInt(), 17.5f) + 14f
        snapshot.filterLabels.take(5).forEachIndexed { idx, lbl ->
            val sel = idx == snapshot.selectedFilterIdx
            val foc = snapshot.cursor.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW && snapshot.cursor.filterIndex == idx
            ctaX += drawPill(
                canvas, paint, boldPaint, ctaX, 234f, lbl,
                if (sel) 0xFF0284C7.toInt() else 0xFF161E2E.toInt(),
                if (foc) 0xFF00E5FF.toInt() else if (sel) 0xFF7DD3FC.toInt() else 0xFF334155.toInt(),
                17f, borderWidth = if (foc) 3.4f else 1.4f
            ) + 12f
        }

        val gridTopY = 304f
        val cols = 4
        val pageSize = 8
        val pageStart = (focusedIdx / pageSize) * pageSize
        val pageItems = cards.drop(pageStart).take(pageSize)
        val gapX = 22f
        val gapY = 22f
        val cardW = (width - 136f - gapX * (cols - 1)) / cols
        val cardH = ((height - 48f - gridTopY) - gapY) / 2f

        pageItems.forEachIndexed { localIdx, item ->
            val globalIdx = pageStart + localIdx
            val col = localIdx % cols
            val row = localIdx / cols
            val left = 68f + col * (cardW + gapX)
            val top = gridTopY + row * (cardH + gapY)
            val rect = RectF(left, top, left + cardW, top + cardH)
            val isCardFocused = snapshot.cursor.zone == BluetoothRemoteEngine.ZONE_CONTENT && globalIdx == focusedIdx

            val save = canvas.save()
            val cardPath = Path().apply { addRoundRect(rect, 22f, 22f, Path.Direction.CW) }
            canvas.clipPath(cardPath)

            // Nền card đặc 100% (#121824) chặn hoàn toàn mọi hiện tượng xuyên thấu / mờ nền
            paint.style = Paint.Style.FILL
            paint.shader = null
            paint.colorFilter = null
            paint.xfermode = null
            paint.color = 0xFF121824.toInt()
            paint.alpha = 255
            canvas.drawRect(rect, paint)

            val cachedPoster = DuyBoxMovieCatalogEngine.peekCachedPosterAndroidBitmap(item.posterUrl)
            if (cachedPoster != null && !cachedPoster.isRecycled) {
                val crop = computeCenterCropSrcRectPure(cachedPoster.width, cachedPoster.height, cardW, cardH)
                val srcRect = Rect(crop[0], crop[1], crop[2], crop[3])
                paint.color = 0xFFFFFFFF.toInt()
                paint.alpha = 255
                canvas.drawBitmap(cachedPoster, srcRect, rect, paint)
                // Chỉ phủ gradient tối ở 38% đáy để giữ phần ảnh phía trên trong trẻo & sắc nét 100%
                paint.shader = LinearGradient(
                    left, top + cardH * 0.62f, left, top + cardH,
                    0x00000000, 0xEB05080F.toInt(), Shader.TileMode.CLAMP
                )
                canvas.drawRect(left, top + cardH * 0.62f, left + cardW, top + cardH, paint)
                paint.shader = null
            } else {
                paint.shader = LinearGradient(
                    left, top, left + cardW, top + cardH,
                    0xFF1E293B.toInt(), 0xFF0F172A.toInt(), Shader.TileMode.CLAMP
                )
                canvas.drawRect(rect, paint)
                paint.shader = null
            }
            canvas.restoreToCount(save)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = if (isCardFocused) 4.8f else 1.5f
            paint.color = if (isCardFocused) 0xFF00E5FF.toInt() else 0xFF283244.toInt()
            canvas.drawRoundRect(rect, 22f, 22f, paint)
            paint.style = Paint.Style.FILL

            if (item.badge.isNotBlank()) {
                drawPill(canvas, paint, boldPaint, left + 14f, top + 14f, item.badge.take(18), 0xE6080C14.toInt(), 0xFF475569.toInt(), 16.5f)
            }
            boldPaint.textSize = 24f
            drawCrispTvText(canvas, boldPaint, strokePaint, ellipsizeText(item.title, boldPaint, cardW - 30f), left + 15f, top + cardH - 42f, 0xFFFFFFFF.toInt(), 3.6f)
            boldPaint.textSize = 18f
            drawCrispTvText(canvas, boldPaint, strokePaint, ellipsizeText(item.subtitle, boldPaint, cardW - 30f), left + 15f, top + cardH - 15f, 0xFFE2E8F0.toInt(), 2.6f)
        }
    }

    private data class Quintuple<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)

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
                val ctxHere = androidx.compose.ui.platform.LocalContext.current
                val dexCapableHere = remember {
                    DuyBoxDexHybridEngine.hasSamsungKnoxDesktopFeature() || DuyBoxHardwareCore.isSamsungDexSupported(ctxHere)
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = when {
                            isPresentation60fpsActive && dexCapableHere ->
                                "🚀 ĐANG XUẤT SAMSUNG DEX / HDMI GPU GỐC 60-120HZ (FULL APP & DRM L1!)"
                            isPresentation60fpsActive ->
                                "⚡ ĐANG XUẤT FULL 16:9 1080P 60FPS CHUẨN SHIELD/SHARP (0 VIỀN ĐEN!)"
                            dexCapableHere ->
                                "🚀 2. SAMSUNG DEX / USB-HDMI 4K 60-120HZ GPU (MỞ FULL APP & DRM L1)"
                            else ->
                                "⚡ 2. CHIẾU FULL LIVE 60FPS 16:9 (SMART VIEW / CAST SCREEN)"
                        },
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Black
                    )
                    Text(
                        text = if (dexCapableHere) {
                            "Máy hỗ trợ Samsung DeX phần cứng: xuất thẳng GPU ~1ms ra cáp USB-C HDMI (mở Netflix 4K, K+, YouTube, tắt độc lập màn OLED ĐT) & chạy song song Đa Tivi qua Router!"
                        } else {
                            "Máy không có DeX phần cứng: tự động truyền thông minh qua Router (Zero-Hop / Router Relay) hoặc chiếu màn hình 16:9 không dây!"
                        },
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
