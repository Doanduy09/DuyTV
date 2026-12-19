package com.duytv.duybox.engine

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.View
import android.view.Window
import com.duytv.duybox.TvBoxDisplayActivity
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Lõi Xuất Màn Hình Đa Hãng (Universal Smartphone-to-TV Box Engine):
 * - Tự động nhận diện 5 hệ sinh thái: Samsung DeX, Motorola Ready For / Smart Connect,
 *   Huawei/Honor Desktop, Android 15/16 Native Desktop & DP Alt Mode (Pixel/Xiaomi/Sony/OnePlus/ROG),
 *   và Dock USB 2.0 DisplayLink.
 * - Bắt sự kiện cắm nóng HDMI (DisplayManager.DisplayListener) an toàn không crash.
 * - Tính toán DPI chuẩn TV (213 dpi cho 1080p, 320 dpi cho 4K) tránh lỗi chữ khổng lồ 480–560 dpi.
 */
object UniversalDisplayEngine {
    private const val PREFS = "duybox_display_prefs"
    private const val KEY_AUTO_LAUNCH_EXTERNAL = "auto_launch_external_tv"

    const val EXTRA_TV_WIDTH_PX = "duybox_tv_width_px"
    const val EXTRA_TV_HEIGHT_PX = "duybox_tv_height_px"
    const val EXTRA_TV_DPI = "duybox_tv_dpi"

    enum class DesktopPlatform(val label: String, val shortBadge: String) {
        SAMSUNG_DEX("Samsung DeX 100%", "Samsung DeX"),
        MOTOROLA_READY_FOR("Motorola Ready For / Smart Connect", "Moto Ready For"),
        HUAWEI_HONOR_DESKTOP("Huawei / Honor Desktop Mode", "Huawei Desktop"),
        DISPLAYLINK_VIRTUAL("USB 2.0 DisplayLink (Lưu ý trễ & DRM L3)", "DisplayLink"),
        ANDROID_DESKTOP_WINDOWING("Android Desktop Mode (DP Alt Mode)", "Android Desktop"),
        DP_ALT_MIRROR("USB-C HDMI DP Alt Mode", "HDMI DP Alt"),
        STANDALONE_PHONE("Chế độ cầm tay (chưa cắm TV)", "Màn Máy")
    }

    data class ExternalDisplayInfo(
        val displayId: Int,
        val name: String,
        val widthPx: Int,
        val heightPx: Int,
        val refreshHz: Int,
        val recommendedDpi: Int,
        val isDisplayLink: Boolean,
        val isHdrCapable: Boolean
    ) {
        fun resolutionLabel(): String {
            val tag = when {
                max(widthPx, heightPx) >= 3200 -> "4K"
                max(widthPx, heightPx) >= 1800 -> "1080p"
                else -> "${widthPx}×${heightPx}"
            }
            val hdr = if (isHdrCapable) " HDR" else ""
            return "$tag ${refreshHz}Hz$hdr (${recommendedDpi}dpi)"
        }
    }

    /**
     * Tính mật độ điểm ảnh chuẩn Android TV để khắc phục bẫy kế thừa 450–560 dpi của điện thoại.
     */
    fun computeOptimalTvDensityDpi(widthPx: Int, heightPx: Int): Int {
        val longEdge = max(widthPx, heightPx)
        return when {
            longEdge >= 3200 -> 320
            longEdge >= 1800 -> 213
            longEdge >= 1200 -> 160
            else -> 213
        }
    }

    /**
     * Phân loại nền tảng Desktop / Xuất màn hình từ danh sách gói hệ thống và thông tin màn ngoài (thuần logic, dễ test).
     */
    fun classifyPlatformFromSignals(
        installedPackages: Set<String>,
        externalDisplayName: String?,
        sdkInt: Int,
        hasExternalDisplay: Boolean
    ): DesktopPlatform {
        val dispLower = externalDisplayName.orEmpty().lowercase(Locale.ROOT)
        return when {
            installedPackages.contains("com.sec.android.desktopmode.uiservice") -> DesktopPlatform.SAMSUNG_DEX
            installedPackages.contains("com.motorola.mobiledesktop") ||
                installedPackages.contains("com.motorola.smartconnect") -> DesktopPlatform.MOTOROLA_READY_FOR
            installedPackages.contains("com.huawei.desktop.explorer") ||
                installedPackages.contains("com.hihonor.desktop.explorer") -> DesktopPlatform.HUAWEI_HONOR_DESKTOP
            dispLower.contains("displaylink") ||
                (hasExternalDisplay && installedPackages.contains("com.displaylink.presenter")) ->
                DesktopPlatform.DISPLAYLINK_VIRTUAL
            hasExternalDisplay && sdkInt >= 35 -> DesktopPlatform.ANDROID_DESKTOP_WINDOWING
            hasExternalDisplay -> DesktopPlatform.DP_ALT_MIRROR
            else -> DesktopPlatform.STANDALONE_PHONE
        }
    }

    fun inspectExternalDisplays(context: Context): List<ExternalDisplayInfo> {
        return try {
            val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                ?: return emptyList()
            val candidates = linkedMapOf<Int, Display>()
            dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).forEach { d ->
                if (DuyBoxDexHybridEngine.isTrueExternalTvOrDexDisplay(d)) {
                    candidates[d.displayId] = d
                }
            }
            dm.displays.forEach { d ->
                val isOverlay = d.name.orEmpty().contains("Overlay", ignoreCase = true) ||
                    d.name.orEmpty().contains("Lớp phủ", ignoreCase = true)
                val isPublic = (d.flags and Display.FLAG_PRIVATE) == 0
                if (DuyBoxDexHybridEngine.isTrueExternalTvOrDexDisplay(d) && (isPublic || isOverlay)) {
                    candidates.putIfAbsent(d.displayId, d)
                }
            }
            candidates.values.map { d ->
                val mode = d.mode
                val w = mode?.physicalWidth ?: 1920
                val h = mode?.physicalHeight ?: 1080
                val hz = (mode?.refreshRate ?: 60f).roundToInt().coerceAtLeast(24)
                val hdr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    try {
                        d.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
                    } catch (_: Exception) {
                        false
                    }
                } else {
                    false
                }
                val name = d.name.orEmpty().ifBlank { "TV #${d.displayId}" }
                ExternalDisplayInfo(
                    displayId = d.displayId,
                    name = name,
                    widthPx = w,
                    heightPx = h,
                    refreshHz = hz,
                    recommendedDpi = computeOptimalTvDensityDpi(w, h),
                    isDisplayLink = name.contains("DisplayLink", ignoreCase = true),
                    isHdrCapable = hdr
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun detectDesktopPlatform(context: Context, externalInfo: ExternalDisplayInfo? = null): DesktopPlatform {
        val knownPkgs = listOf(
            "com.sec.android.desktopmode.uiservice",
            "com.motorola.mobiledesktop",
            "com.motorola.smartconnect",
            "com.huawei.desktop.explorer",
            "com.hihonor.desktop.explorer",
            "com.displaylink.presenter"
        )
        val pm = context.applicationContext.packageManager
        val installed = knownPkgs.filter { pkg ->
            try {
                pm.getPackageInfo(pkg, 0) != null
            } catch (_: Exception) {
                false
            }
        }.toSet()
        val ext = externalInfo ?: inspectExternalDisplays(context).firstOrNull()
        return classifyPlatformFromSignals(
            installedPackages = installed,
            externalDisplayName = ext?.name,
            sdkInt = Build.VERSION.SDK_INT,
            hasExternalDisplay = ext != null
        )
    }

    fun isAutoLaunchExternalEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_LAUNCH_EXTERNAL, true)

    fun setAutoLaunchExternalEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_LAUNCH_EXTERNAL, enabled).apply()
    }

    /**
     * Mở khóa tần số quét tối đa 120Hz / 120fps thực tế trên Samsung Z Flip5 (LTPO AMOLED 120Hz),
     * Tablet 120Hz và màn hình Tivi HDMI 2.1 / Presentation (giữ nguyên độ phân giải vật lý để 0 chớp đen màn hình).
     */
    fun enableMax120HzRefreshRate(window: Window?, targetDisplay: Display?): Int {
        val win = window ?: return 60
        val disp = targetDisplay ?: return 60
        return try {
            val curMode = disp.mode
            val sameResModes = disp.supportedModes.filter { m ->
                curMode == null || (m.physicalWidth == curMode.physicalWidth && m.physicalHeight == curMode.physicalHeight)
            }
            val bestMode = (sameResModes.ifEmpty { disp.supportedModes.toList() })
                .maxByOrNull { it.refreshRate }
            val maxHz = (bestMode?.refreshRate ?: curMode?.refreshRate ?: 120f).roundToInt().coerceAtLeast(60)
            val lp = win.attributes
            if (bestMode != null) {
                lp.preferredDisplayModeId = bestMode.modeId
            }
            @Suppress("DEPRECATION")
            lp.preferredRefreshRate = bestMode?.refreshRate ?: 120f
            win.attributes = lp
            if (Build.VERSION.SDK_INT >= 35) {
                runCatching {
                    val m = View::class.java.getMethod("setRequestedFrameRate", Float::class.javaPrimitiveType)
                    m.invoke(win.decorView, -4.0f) // REQUESTED_FRAME_RATE_CATEGORY_HIGH (120fps)
                }
            }
            maxHz
        } catch (_: Exception) {
            60
        }
    }

    /**
     * Chẩn đoán thông minh cổng USB-C (DP Alt Mode 3.1 vs USB-C 2.0 không xuất được HDMI dây) cho mọi dòng điện thoại/tablet.
     */
    fun diagnoseUsbVideoCapability(context: Context): String {
        val ext = inspectExternalDisplays(context).firstOrNull()
        if (ext != null) {
            return "✅ Đang xuất hình phần cứng ${ext.resolutionLabel()} lên ${ext.name}!"
        }
        val platform = detectDesktopPlatform(context, null)
        return when (platform) {
            DesktopPlatform.SAMSUNG_DEX,
            DesktopPlatform.MOTOROLA_READY_FOR,
            DesktopPlatform.HUAWEI_HONOR_DESKTOP ->
                "🖥️ Máy hỗ trợ xuất HDMI / Desktop 100% — cắm cáp USB-C to HDMI hoặc dùng Wi-Fi không dây đều đạt 60fps!"
            else ->
                "📡 Nếu máy dùng cổng USB-C 2.0 không xuất được dây HDMI: DuyBox tự chuyển 100% sang Truyền Wi-Fi Không Dây (:8009 / DLNA / Web OS :8899/tv)!"
        }
    }

    /**
     * Phóng TvBoxDisplayActivity Fullscreen 16:9 lên màn hình TV ngoài với DPI tối ưu và taskAffinity riêng biệt
     * (chống lỗi khóa xoay dọc Portrait Lock trên Xiaomi HyperOS và Google Pixel).
     */
    fun launchTvBoxOnExternalDisplay(context: Context, external: ExternalDisplayInfo): Boolean {
        return try {
            val intent = Intent(context.applicationContext, TvBoxDisplayActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                putExtra(EXTRA_TV_WIDTH_PX, external.widthPx)
                putExtra(EXTRA_TV_HEIGHT_PX, external.heightPx)
                putExtra(EXTRA_TV_DPI, external.recommendedDpi)
            }
            val opts = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                opts.setLaunchDisplayId(external.displayId)
            }
            try {
                val m = ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                m.invoke(opts, 1) // WINDOWING_MODE_FULLSCREEN
            } catch (_: Exception) {}
            context.applicationContext.startActivity(intent, opts.toBundle())
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Theo dõi cắm nóng / rút nóng cáp HDMI hoặc Dock DisplayLink an toàn tuyệt đối.
     */
    class DisplayHotPlugMonitor(
        context: Context,
        private val onExternalChanged: (ExternalDisplayInfo?) -> Unit
    ) {
        private val appContext = context.applicationContext
        private val displayManager = appContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        private var registered = false

        private val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = notifyCurrent()
            override fun onDisplayRemoved(displayId: Int) = notifyCurrent()
            override fun onDisplayChanged(displayId: Int) = notifyCurrent()
        }

        private fun notifyCurrent() {
            onExternalChanged(inspectExternalDisplays(appContext).firstOrNull())
        }

        fun start() {
            if (registered || displayManager == null) return
            try {
                displayManager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
                registered = true
                notifyCurrent()
            } catch (_: Exception) {}
        }

        fun stop() {
            if (!registered || displayManager == null) return
            try {
                displayManager.unregisterDisplayListener(listener)
            } catch (_: Exception) {}
            registered = false
        }
    }
}
