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
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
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
        val accentArgb: Int = 0xFF1D4ED8.toInt()
    )

    data class TvDashboardSnapshot(
        val tvName: String = "Tivi Phòng Khách",
        val remoteLabel: String = "Remote Bluetooth Sẵn Sàng",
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
        val statusBanner: String = "Sẵn sàng điều khiển trực tiếp bằng Remote Bluetooth & Giọng nói 'Lâm ơi'"
    )

    data class EmbeddedTvStream(
        val title: String,
        val subtitle: String,
        val playUrl: String
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val seqCounter = AtomicLong(1L)

    @Volatile private var latestSnapshot = TvDashboardSnapshot()
    @Volatile private var activePresentationRef: WeakReference<Presentation>? = null
    @Volatile private var activePresentationDisplayId: Int = -1
    @Volatile private var debounceCastJob: Job? = null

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
        debounceCastJob?.cancel()
        _isZeroAppMenuProjectedFlow.value = false
    }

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

    fun updateDashboardSnapshot(context: Context, snapshot: TvDashboardSnapshot, triggerZeroAppRefresh: Boolean = false) {
        latestSnapshot = snapshot
        if (triggerZeroAppRefresh && _isZeroAppMenuProjectedFlow.value && !_isPresentationMountedFlow.value) {
            scheduleDebouncedZeroAppRefresh(context)
        }
    }

    private fun scheduleDebouncedZeroAppRefresh(context: Context) {
        val appCtx = context.applicationContext
        debounceCastJob?.cancel()
        debounceCastJob = scope.launch {
            delay(320L)
            if (_isZeroAppMenuProjectedFlow.value && !_isPresentationMountedFlow.value) {
                pushDashboardFrameToActiveWifiTv(appCtx)
            }
        }
    }

    suspend fun projectDashboardToWifiTvNow(context: Context): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ip = WirelessTvCastEngine.getActiveTargetIp(context)
        val tvName = WirelessTvCastEngine.getActiveTargetName(context)
        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP || ip.isBlank()) {
            return@withContext false to "⚠️ Hãy chọn Tivi Wi-Fi (SHIELD TV / Tivi SHARP) trước khi chiếu giao diện lên Tivi!"
        }
        ZeroAppTvCasterEngine.ensureServerRunning(context)
        val ok = pushDashboardFrameToActiveWifiTv(context)
        if (ok) {
            _isZeroAppMenuProjectedFlow.value = true
            true to "📺 Đã chiếu toàn bộ giao diện TV Box 16:9 lên $tvName — bấm Remote Bluetooth để chọn & mở ngay!"
        } else {
            false to "⚠️ Chưa chiếu được lên $tvName — kiểm tra Tivi đã bật cùng mạng Wi-Fi chưa"
        }
    }

    private suspend fun pushDashboardFrameToActiveWifiTv(context: Context): Boolean {
        val ip = WirelessTvCastEngine.getActiveTargetIp(context)
        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP || ip.isBlank()) return false
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) ?: return false
        val seq = seqCounter.incrementAndGet()
        val imgUrl = "http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/tvbox-screen.jpg?v=$seq"
        ZeroAppTvCasterEngine.updateWebReceiverMedia(imgUrl, isPhoto = true, title = "DuyBox Ultra TV Box OS")
        return GoogleCastV2Client.castMediaViaDefaultReceiver(
            hostIp = ip,
            mediaUrl = imgUrl,
            title = "DuyBox Ultra 16:9 TV Box",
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
                            val stream = playing
                            if (stream != null) {
                                Embedded16x9TvVideoOverlay(
                                    stream = stream,
                                    onClosePlayer = { closeEmbeddedPresentationPlayer() }
                                )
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

    fun renderZeroAppDashboardJpeg(snapshot: TvDashboardSnapshot = latestSnapshot): ByteArray {
        val width = 1280
        val height = 720
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }

        // 1. Nền Dark-Glass Obsidian 16:9 chuẩn SHIELD TV / Google TV
        paint.shader = LinearGradient(
            0f, 0f, width.toFloat(), height.toFloat(),
            intArrayOf(0xFF060B16.toInt(), 0xFF0F172A.toInt(), 0xFF070C18.toInt()),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null

        // 2. Thanh Đỉnh (Logo · Tivi đang nối · Remote Bluetooth · Hẹn giờ · Đồng hồ)
        textPaint.textSize = 30f
        textPaint.color = 0xFFE50914.toInt()
        canvas.drawText("DUY", 44f, 56f, textPaint)
        val duyW = textPaint.measureText("DUY")
        textPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawText("TV BOX 16:9", 44f + duyW, 56f, textPaint)

        // Pill Tivi & Remote BT
        drawPill(canvas, paint, textPaint, 290f, 24f, "🟢 ${snapshot.tvName}", 0xFF14532D.toInt(), 0xFF4ADE80.toInt(), 18f)
        drawPill(canvas, paint, textPaint, 575f, 24f, "🎮 ${snapshot.remoteLabel.take(26)}", 0xFF0F2942.toInt(), 0xFF38BDF8.toInt(), 17f)
        if (snapshot.timerBadge.isNotBlank()) {
            drawPill(canvas, paint, textPaint, 920f, 24f, "⏰ ${snapshot.timerBadge}", 0xFF78350F.toInt(), 0xFFFBBF24.toInt(), 17f)
        }
        textPaint.textSize = 28f
        textPaint.color = 0xFFF8FAFC.toInt()
        val clkW = textPaint.measureText(snapshot.clockStr)
        canvas.drawText(snapshot.clockStr, width - 44f - clkW, 55f, textPaint)

        // 3. Thanh 5 Tab Google TV
        var tabX = 44f
        val tabY = 82f
        snapshot.tabLabels.forEachIndexed { idx, lbl ->
            val isActive = idx == snapshot.activeTabIdx
            val isFocused = snapshot.cursor.zone == BluetoothRemoteEngine.ZONE_TOP_NAV && snapshot.cursor.topNavIndex == idx
            val bg = if (isActive) 0xFFE2E8F0.toInt() else 0xFF1E293B.toInt()
            val fg = if (isActive) 0xFF0F172A.toInt() else 0xFFE2E8F0.toInt()
            val stroke = if (isFocused) 0xFF00E5FF.toInt() else if (isActive) 0xFFFFFFFF.toInt() else 0xFF334155.toInt()
            tabX += drawPill(
                canvas = canvas,
                paint = paint,
                textPaint = textPaint,
                x = tabX,
                y = tabY,
                label = lbl,
                bgColor = bg,
                borderColor = stroke,
                fontPx = 19f,
                textColor = fg,
                borderWidth = if (isFocused) 4f else 1.5f
            ) + 12f
        }

        // 4. Hàng Bộ lọc / Danh mục phim (nếu có)
        var gridTopY = 148f
        if (snapshot.filterLabels.isNotEmpty()) {
            var fx = 44f
            val fy = 138f
            snapshot.filterLabels.take(6).forEachIndexed { idx, flbl ->
                val sel = idx == snapshot.selectedFilterIdx
                val foc = snapshot.cursor.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW && snapshot.cursor.filterIndex == idx
                fx += drawPill(
                    canvas = canvas,
                    paint = paint,
                    textPaint = textPaint,
                    x = fx,
                    y = fy,
                    label = flbl,
                    bgColor = if (sel) 0xFF0284C7.toInt() else 0xFF162033.toInt(),
                    borderColor = if (foc) 0xFF00E5FF.toInt() else if (sel) 0xFF7DD3FC.toInt() else 0xFF334155.toInt(),
                    fontPx = 16.5f,
                    borderWidth = if (foc) 3.5f else 1.2f
                ) + 10f
            }
            gridTopY = 192f
        }

        // 5. Lưới 8 Thẻ (4 cột x 2 hàng) tự động trượt theo vị trí con trỏ Remote Bluetooth
        val cols = 4
        val pageSize = 8
        val cards = snapshot.cards
        val focusedIdx = snapshot.cursor.contentIndex.coerceIn(0, (cards.size - 1).coerceAtLeast(0))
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

        // 7. Thanh Hướng Dẫn Đáy Màn Hình Tivi
        paint.color = 0xCC050811.toInt()
        canvas.drawRect(0f, height - 48f, width.toFloat(), height.toFloat(), paint)
        textPaint.color = 0xFF93C5FD.toInt()
        textPaint.textSize = 16f
        val pageInfo = if (cards.size > pageSize) " [Trang ${(focusedIdx / pageSize) + 1}/${((cards.size - 1) / pageSize) + 1}]" else ""
        val footer = "🎮 Remote BT: D-Pad Di chuyển · OK Phát ngay · Phím 0-9 Mở đài · CH± Đổi kênh · Giữ OK gọi 'Lâm ơi'$pageInfo"
        canvas.drawText(ellipsizeText(footer, textPaint, width - 88f), 44f, height - 18f, textPaint)

        val baos = ByteArrayOutputStream(96 * 1024)
        bmp.compress(Bitmap.CompressFormat.JPEG, 86, baos)
        bmp.recycle()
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
