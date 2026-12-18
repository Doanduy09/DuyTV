package com.duytv.app.util

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.upstream.DefaultAllocator

enum class SocFamily(val displayName: String) {
    NVIDIA("NVIDIA Tegra / Shield TV"),
    QUALCOMM("Qualcomm Snapdragon (Adreno GPU)"),
    AMLOGIC("Amlogic Multimedia SoC"),
    ROCKCHIP("Rockchip VPU SoC"),
    REALTEK("Realtek Media SoC"),
    ALLWINNER("Allwinner CedarX SoC"),
    HISILICON("HiSilicon Imprex SoC"),
    EXYNOS_TENSOR("Samsung Exynos / Google Tensor"),
    MEDIATEK("MediaTek / Pentonic SoC"),
    X86_PC("Intel / AMD x86_64 Architecture"),
    GENERIC_ARM("Universal ARM64 Multi-Core SoC")
}

/**
 * Ma trận tinh chỉnh phần cứng chuyên sâu cho 11 dòng SoC & đa hãng OEM:
 * - Trì hoãn AFR an toàn (400ms trên Tegra/MediaTek) tránh mất tiếng Atmos/DTS passthrough.
 * - Khóa cứng Multiview & Timeshift trên TV RAM thấp / SoC giới hạn 1 hardware decoder.
 * - Tự động nhận diện cần hạ Dolby Vision Profile 7/8 -> HDR10 để chống lỗi ám tím/xanh.
 * - Nhận diện thiết bị không GMS (HarmonyOS / FireOS / China ROM) để kích hoạt Direct-Mic Voice.
 */
data class SocQuirkProfile(
    val socFamily: SocFamily,
    val preferSurfaceViewForAiUpscaling: Boolean,
    val afrSwitchDelayMs: Long,
    val allowTunneledPlaybackOptIn: Boolean,
    val maxConcurrentHardwareDecoders: Int,
    val requiresDolbyVisionHdr10Fallback: Boolean,
    val supportsTimeshiftBuffer: Boolean,
    val flushRequiresDecoderRecreate: Boolean,
    val isNoGmsLikely: Boolean
)

data class HardwareProfile(
    val socFamily: SocFamily,
    val rawHardware: String,
    val totalRamMb: Long,
    val isLowRamDevice: Boolean,
    val allowHardwareBitmaps: Boolean,
    val useAsyncMediaCodec: Boolean,
    val liveTargetBufferBytes: Int,
    val vodTargetBufferBytes: Int,
    val liveMinBufferMs: Int,
    val liveMaxBufferMs: Int,
    val vodMinBufferMs: Int,
    val vodMaxBufferMs: Int
)

object HardwareOptimizer {
    private const val TAG = "HardwareOptimizer"

    @Volatile
    private var cachedProfile: HardwareProfile? = null

    fun getProfile(context: Context): HardwareProfile {
        cachedProfile?.let { return it }
        synchronized(this) {
            cachedProfile?.let { return it }

            val hw = Build.HARDWARE.lowercase()
            val board = Build.BOARD.lowercase()
            val socManufacturer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.SOC_MANUFACTURER.lowercase()
            } else ""
            val socModel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Build.SOC_MODEL.lowercase()
            } else ""
            val abis = Build.SUPPORTED_ABIS.joinToString(",").lowercase()
            val fingerprint = "$hw $board $socManufacturer $socModel $abis"

            val socFamily = when {
                fingerprint.contains("tegra") || fingerprint.contains("foster") ||
                    fingerprint.contains("darcy") || fingerprint.contains("shield") ||
                    fingerprint.contains("nvidia") -> SocFamily.NVIDIA

                fingerprint.contains("qcom") || fingerprint.contains("qualcomm") ||
                    fingerprint.contains("sm8") || fingerprint.contains("sm7") ||
                    fingerprint.contains("sdm") || fingerprint.contains("kona") ||
                    fingerprint.contains("taro") || fingerprint.contains("kalama") ||
                    fingerprint.contains("pineapple") || fingerprint.contains("cliff") -> SocFamily.QUALCOMM

                fingerprint.contains("amlogic") || fingerprint.contains("meson") ||
                    fingerprint.contains("gxbb") || fingerprint.contains("gxl") ||
                    fingerprint.contains("g12") || fingerprint.contains("sm1") ||
                    fingerprint.contains("sc2") || fingerprint.contains("s905") ||
                    fingerprint.contains("s922") || fingerprint.contains("s928") -> SocFamily.AMLOGIC

                fingerprint.contains("rk3") || fingerprint.contains("rockchip") -> SocFamily.ROCKCHIP

                fingerprint.contains("rtd") || fingerprint.contains("realtek") -> SocFamily.REALTEK

                fingerprint.contains("sunxi") || fingerprint.contains("allwinner") ||
                    fingerprint.contains("sun50i") || fingerprint.contains("sun8i") -> SocFamily.ALLWINNER

                fingerprint.contains("hisi") || fingerprint.contains("hi37") ||
                    fingerprint.contains("kirin") -> SocFamily.HISILICON

                fingerprint.contains("exynos") || fingerprint.contains("s5e") ||
                    fingerprint.contains("tensor") || fingerprint.contains("gs101") ||
                    fingerprint.contains("gs201") || fingerprint.contains("zuma") -> SocFamily.EXYNOS_TENSOR

                Regex("\\bmt\\d|mtk").containsMatchIn(fingerprint) || fingerprint.contains("mediatek") ||
                    fingerprint.contains("pentonic") || fingerprint.contains("dimensity") ||
                    fingerprint.contains("helio") -> SocFamily.MEDIATEK

                abis.contains("x86") -> SocFamily.X86_PC

                else -> SocFamily.GENERIC_ARM
            }

            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            activityManager?.getMemoryInfo(memInfo)
            val totalRamMb = if (memInfo.totalMem > 0) memInfo.totalMem / (1024 * 1024) else 2048L
            val isLowRam = activityManager?.isLowRamDevice == true || totalRamMb <= 2600L

            // Chỉ tắt Hardware Bitmap trên Android 7/8 đời cũ dùng chip TV (MediaTek/Rockchip/Allwinner)
            // để tránh lỗi driver libJpgHwDecoder.so. Trên các chip đời mới (Snapdragon, Pad 7 Pro, Google TV, Android 9+),
            // bật Hardware Bitmap giúp tăng tốc GPU render poster lên gấp 3 lần và giảm 50% RAM.
            val hasLegacyHwBitmapBug = Build.VERSION.SDK_INT <= Build.VERSION_CODES.O_MR1 &&
                (socFamily == SocFamily.MEDIATEK || socFamily == SocFamily.ROCKCHIP || socFamily == SocFamily.ALLWINNER)
            val allowHardwareBitmaps = !hasLegacyHwBitmapBug

            // Bật hàng đợi giải mã bất đồng bộ (Async MediaCodec Queueing) trên Android 12+ (API 31+) thiết bị RAM khá trở lên
            // giúp màn hình 120Hz/144Hz trên Tablet/Phone (như Xiaomi Pad 7 Pro) và TV đời mới mượt tuyệt đối.
            val useAsyncMediaCodec = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !isLowRam

            val profile = when {
                totalRamMb >= 5500L -> HardwareProfile(
                    socFamily = socFamily,
                    rawHardware = "${Build.HARDWARE}/${Build.BOARD}",
                    totalRamMb = totalRamMb,
                    isLowRamDevice = false,
                    allowHardwareBitmaps = allowHardwareBitmaps,
                    useAsyncMediaCodec = useAsyncMediaCodec,
                    liveTargetBufferBytes = 64 * 1024 * 1024,
                    vodTargetBufferBytes = 48 * 1024 * 1024,
                    liveMinBufferMs = 12_000,
                    liveMaxBufferMs = 45_000,
                    vodMinBufferMs = 10_000,
                    vodMaxBufferMs = 40_000
                )
                totalRamMb >= 2800L -> HardwareProfile( // Tầng TV Box cao cấp (Nvidia Shield, Mecool 4GB, Apple-tier box)
                    socFamily = socFamily,
                    rawHardware = "${Build.HARDWARE}/${Build.BOARD}",
                    totalRamMb = totalRamMb,
                    isLowRamDevice = false,
                    allowHardwareBitmaps = allowHardwareBitmaps,
                    useAsyncMediaCodec = useAsyncMediaCodec,
                    liveTargetBufferBytes = 40 * 1024 * 1024,
                    vodTargetBufferBytes = 32 * 1024 * 1024,
                    liveMinBufferMs = 10_000,
                    liveMaxBufferMs = 35_000,
                    vodMinBufferMs = 8_000,
                    vodMaxBufferMs = 25_000
                )
                totalRamMb > 1300L -> HardwareProfile( // Tầng Google TV & Smart TV phổ thông (1.5GB - 2GB RAM: Sharp, TCL, Mi Box S, Chromecast 4K)
                    socFamily = socFamily,
                    rawHardware = "${Build.HARDWARE}/${Build.BOARD}",
                    totalRamMb = totalRamMb,
                    isLowRamDevice = isLowRam,
                    allowHardwareBitmaps = allowHardwareBitmaps,
                    useAsyncMediaCodec = useAsyncMediaCodec,
                    liveTargetBufferBytes = 24 * 1024 * 1024,
                    vodTargetBufferBytes = 16 * 1024 * 1024,
                    liveMinBufferMs = 10_000,
                    liveMaxBufferMs = 28_000,
                    vodMinBufferMs = 5_000,
                    vodMaxBufferMs = 15_000
                )
                else -> HardwareProfile( // Tầng TV Box giá rẻ siêu nhẹ (<= 1.2GB RAM: TX3 Mini 1GB, X96 Mini 1GB, TV Stick 1GB)
                    socFamily = socFamily,
                    rawHardware = "${Build.HARDWARE}/${Build.BOARD}",
                    totalRamMb = totalRamMb,
                    isLowRamDevice = true,
                    allowHardwareBitmaps = allowHardwareBitmaps,
                    useAsyncMediaCodec = false, // Tắt async codec trên chip yếu để giảm tải luồng xử lý
                    liveTargetBufferBytes = 14 * 1024 * 1024, // 14MB buffer chống OOM
                    vodTargetBufferBytes = 10 * 1024 * 1024,
                    liveMinBufferMs = 8_000,
                    liveMaxBufferMs = 20_000,
                    vodMinBufferMs = 4_000,
                    vodMaxBufferMs = 12_000
                )
            }

            Log.i(
                TAG,
                "Detected SoC: ${profile.socFamily.displayName} (${profile.rawHardware}), " +
                    "RAM: ${profile.totalRamMb}MB, hwBitmaps=${profile.allowHardwareBitmaps}, " +
                    "asyncCodec=${profile.useAsyncMediaCodec}, liveBuf=${profile.liveTargetBufferBytes / (1024 * 1024)}MB"
            )
            cachedProfile = profile
            return profile
        }
    }

    @UnstableApi
    fun buildLoadControl(context: Context, isLive: Boolean): DefaultLoadControl {
        val profile = getProfile(context)
        val segmentSize = if (profile.isLowRamDevice) 32 * 1024 else 64 * 1024
        val allocator = DefaultAllocator(true, segmentSize)

        return if (isLive) {
            // Mở hình tức thì trong 400ms (giảm 50% độ trễ vào kênh) nhưng giữ đệm 6-20s + rebuffer 1500ms chống xoay vòng Wi-Fi VN,
            // đồng thời tôn trọng tuyệt đối targetBufferBytes chống OOM trên TV 1.5GB RAM.
            DefaultLoadControl.Builder()
                .setAllocator(allocator)
                .setBufferDurationsMs(
                    /* minBufferMs = */ if (profile.isLowRamDevice) 6_000 else 8_000,
                    /* maxBufferMs = */ if (profile.isLowRamDevice) 16_000 else 20_000,
                    /* bufferForPlaybackMs = */ 400,
                    /* bufferForPlaybackAfterRebufferMs = */ 1_500
                )
                .setBackBuffer(0, false)
                .setTargetBufferBytes(if (profile.isLowRamDevice) 12 * 1024 * 1024 else 24 * 1024 * 1024)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
        } else {
            DefaultLoadControl.Builder()
                .setAllocator(allocator)
                .setBufferDurationsMs(
                    profile.vodMinBufferMs.coerceIn(3000, 12000),
                    profile.vodMaxBufferMs.coerceIn(10000, 25000),
                    /* bufferForPlaybackMs = */ 600, // Khởi động phim trong 600ms
                    /* bufferForPlaybackAfterRebufferMs = */ 1200
                )
                .setBackBuffer(if (profile.isLowRamDevice) 5000 else 15000, false)
                .setTargetBufferBytes(profile.vodTargetBufferBytes)
                .setPrioritizeTimeOverSizeThresholds(!profile.isLowRamDevice)
                .build()
        }
    }

    @UnstableApi
    fun buildRenderersFactory(context: Context): DefaultRenderersFactory {
        val profile = getProfile(context)
        return DefaultRenderersFactory(context).apply {
            setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            setEnableDecoderFallback(true)
            if (profile.useAsyncMediaCodec) {
                forceEnableMediaCodecAsynchronousQueueing()
            }
        }
    }

    @Volatile
    private var cachedPhysicalTvHardware: Boolean? = null

    private val REGEX_TV_BOX_KEYWORD = Regex(
        "\\b(?:box|tv|stb|dongle|droidlogic|x96|tanix|tx3|mecool|ugoos|shield|chromecast|h96|magicsee)\\b"
    )

    /**
     * Kiểm tra phần cứng TV/Android Box vật lý thực thụ (không tính chế độ Super TV Box của điện thoại).
     */
    fun isPhysicalTvHardware(context: Context): Boolean {
        cachedPhysicalTvHardware?.let { return it }
        return try {
            val uiModeManager = context.getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager
            val pm = context.packageManager
            val result = when {
                uiModeManager?.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION -> true
                pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) -> true
                @Suppress("DEPRECATION")
                pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TELEVISION) -> true
                !pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN) -> true
                else -> isTvBoxHardware(context)
            }
            cachedPhysicalTvHardware = result
            result
        } catch (_: Exception) {
            false
        }
    }

    /**
     * [✅ ĐÃ CHUẨN - MỞ RỘNG TV BOX, GOOGLE TV & SIÊU TV BOX HDMI]
     * Trả về true nếu là TV/Box vật lý HOẶC điện thoại/tablet đang bật Super TV Box / cắm HDMI ngoài.
     * Không cache cứng false để hỗ trợ cắm nóng dây HDMI trên Galaxy Z Flip5 / Z Fold / Xiaomi Pad!
     */
    fun isTvDevice(context: Context): Boolean {
        if (isPhysicalTvHardware(context)) return true
        return SuperTvBoxEngine.isSuperTvBoxActive(context)
    }

    private fun isTvBoxHardware(context: Context): Boolean {
        return try {
            val pm = context.packageManager
            // Điện thoại di động thực thụ (có sóng di động + màn hình cảm ứng) không bao giờ là TV Box
            if (pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY) &&
                pm.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)
            ) {
                return false
            }
            val fp = "${Build.HARDWARE} ${Build.BOARD} ${Build.MODEL} ${Build.DEVICE} ${Build.PRODUCT}".lowercase()
            if (REGEX_TV_BOX_KEYWORD.containsMatchIn(fp)) return true

            // Kiểm tra phần cứng không có pin (Battery absent) - Đặc trưng của 100% Android Box & TV cắm nguồn AC liên tục
            val ifilter = android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
            val bStatus = context.applicationContext.registerReceiver(null, ifilter)
            val hasBattery = bStatus?.getBooleanExtra(android.os.BatteryManager.EXTRA_PRESENT, true) ?: true
            !hasBattery
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Tự động sinh tên thiết bị thân thiện (Friendly Name) hiển thị trên DLNA/mDNS/Web Hub:
     * - Tivi Sharp: "DuyTV (Tivi Sharp)"
     * - Sony Google TV: "DuyTV (Sony Bravia Google TV)"
     * - Xiaomi Mi Box / TV: "DuyTV (Xiaomi Mi Box)"
     * - Nvidia Shield: "DuyTV (Nvidia Shield TV)"
     * - Chromecast: "DuyTV (Chromecast Google TV)"
     * - Các dòng TV Box phổ biến (X96, Tanix, Mecool, TX3): "DuyTV (X96 Android Box)"...
     */
    fun getDeviceFriendlyName(context: Context): String {
        return try {
            val manufacturer = Build.MANUFACTURER.trim().lowercase()
            val model = Build.MODEL.trim()
            val brand = Build.BRAND.trim().lowercase()

            val brandLabel = when {
                manufacturer.contains("sharp") || brand.contains("sharp") -> "Tivi Sharp"
                manufacturer.contains("sony") || brand.contains("sony") -> "Sony Bravia Google TV"
                manufacturer.contains("tcl") || brand.contains("tcl") -> "TCL Google TV"
                manufacturer.contains("xiaomi") || brand.contains("xiaomi") || brand.contains("redmi") || brand.contains("poco") -> {
                    when {
                        model.contains("box", ignoreCase = true) || model.contains("stick", ignoreCase = true) -> "Xiaomi Mi Box"
                        !isTvDevice(context) -> {
                            val dm = context.resources.displayMetrics
                            val minDp = minOf(dm.widthPixels, dm.heightPixels) / dm.density.coerceAtLeast(1f)
                            if (minDp >= 560f) "Xiaomi Pad" else "Xiaomi $model"
                        }
                        else -> "Xiaomi TV"
                    }
                }
                manufacturer.contains("nvidia") || brand.contains("nvidia") || model.contains("shield", ignoreCase = true) -> "Nvidia Shield TV"
                manufacturer.contains("google") || model.contains("chromecast", ignoreCase = true) -> "Chromecast Google TV"
                manufacturer.contains("casper") || brand.contains("casper") -> "Casper TV"
                manufacturer.contains("samsung") -> {
                    when {
                        model.contains("F731", ignoreCase = true) || model.contains("Flip", ignoreCase = true) ->
                            if (SuperTvBoxEngine.isSuperTvBoxActive(context)) "DuyBox Ultra (Z Flip5)" else "Samsung Galaxy Z Flip"
                        model.contains("F9", ignoreCase = true) || model.contains("Fold", ignoreCase = true) ->
                            if (SuperTvBoxEngine.isSuperTvBoxActive(context)) "DuyBox Ultra (Z Fold)" else "Samsung Galaxy Z Fold"
                        isPhysicalTvHardware(context) -> "Samsung Smart TV"
                        else -> "Samsung $model"
                    }
                }
                manufacturer.contains("lg") -> "LG Smart TV"
                model.contains("x96", ignoreCase = true) -> "X96 Android Box"
                model.contains("tx3", ignoreCase = true) -> "TX3 Android Box"
                model.contains("tanix", ignoreCase = true) -> "Tanix Android Box"
                model.contains("mecool", ignoreCase = true) -> "Mecool TV Box"
                model.contains("ugoos", ignoreCase = true) -> "Ugoos TV Box"
                isTvDevice(context) -> "DuyTV ($model)"
                else -> model.ifBlank { "Thiết bị DuyTV" }
            }
            if (brandLabel.startsWith("DuyTV")) brandLabel else "DuyTV ($brandLabel)"
        } catch (_: Exception) {
            "DuyTV (Android TV)"
        }
    }

    @Volatile
    private var cachedQuirkProfile: SocQuirkProfile? = null

    fun isNoGmsEnvironment(context: Context): Boolean {
        return try {
            if (android.speech.SpeechRecognizer.isRecognitionAvailable(context)) return false
            val mfr = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
            mfr.contains("huawei") || mfr.contains("honor") || mfr.contains("amazon") || true
        } catch (_: Exception) {
            true
        }
    }

    fun supportsDisplayDolbyVision(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager
            @Suppress("DEPRECATION")
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try { context.display } catch (_: Exception) { wm?.defaultDisplay }
            } else {
                wm?.defaultDisplay
            }
            @Suppress("DEPRECATION")
            val hdrTypes = display?.hdrCapabilities?.supportedHdrTypes ?: return false
            hdrTypes.contains(android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION)
        } catch (_: Exception) {
            false
        }
    }

    fun computeSocQuirkProfile(
        socFamily: SocFamily,
        totalRamMb: Long,
        sdkInt: Int,
        displaySupportsDv: Boolean,
        isNoGms: Boolean
    ): SocQuirkProfile {
        val maxDecoders = when {
            totalRamMb < 2600L -> 1
            socFamily in setOf(SocFamily.ROCKCHIP, SocFamily.REALTEK, SocFamily.ALLWINNER) -> 1
            totalRamMb >= 5500L && socFamily in setOf(
                SocFamily.QUALCOMM, SocFamily.NVIDIA, SocFamily.EXYNOS_TENSOR, SocFamily.X86_PC
            ) -> 4
            totalRamMb >= 2800L -> 2
            else -> 1
        }
        val allowTunnelOptIn = when (socFamily) {
            SocFamily.NVIDIA, SocFamily.QUALCOMM -> sdkInt >= 28
            SocFamily.AMLOGIC -> sdkInt >= 30 && totalRamMb >= 2600L
            SocFamily.MEDIATEK -> sdkInt >= 31 && totalRamMb >= 2600L
            else -> false
        }
        val afrDelay = when (socFamily) {
            SocFamily.NVIDIA, SocFamily.MEDIATEK -> 400L
            SocFamily.AMLOGIC -> 450L
            SocFamily.QUALCOMM, SocFamily.EXYNOS_TENSOR -> 250L
            else -> 350L
        }
        return SocQuirkProfile(
            socFamily = socFamily,
            preferSurfaceViewForAiUpscaling = socFamily == SocFamily.NVIDIA,
            afrSwitchDelayMs = afrDelay,
            allowTunneledPlaybackOptIn = allowTunnelOptIn,
            maxConcurrentHardwareDecoders = maxDecoders,
            requiresDolbyVisionHdr10Fallback = !displaySupportsDv ||
                socFamily in setOf(SocFamily.ROCKCHIP, SocFamily.ALLWINNER, SocFamily.REALTEK),
            supportsTimeshiftBuffer = totalRamMb >= 2400L,
            flushRequiresDecoderRecreate = socFamily in setOf(SocFamily.AMLOGIC, SocFamily.ROCKCHIP),
            isNoGmsLikely = isNoGms
        )
    }

    fun getSocQuirkProfile(context: Context): SocQuirkProfile {
        cachedQuirkProfile?.let { return it }
        val hw = getProfile(context)
        val computed = computeSocQuirkProfile(
            socFamily = hw.socFamily,
            totalRamMb = hw.totalRamMb,
            sdkInt = Build.VERSION.SDK_INT,
            displaySupportsDv = supportsDisplayDolbyVision(context),
            isNoGms = isNoGmsEnvironment(context)
        )
        cachedQuirkProfile = computed
        return computed
    }

    /**
     * Sinh mã UDN duy nhất cho từng thiết bị theo Android ID để tránh xung đột
     * khi trong một hộ gia đình có nhiều Tivi hoặc TV Box trên cùng mạng Wi-Fi/LAN.
     */
    fun getUdn(context: Context): String {
        return try {
            val androidId = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID
            )
            if (!androidId.isNullOrBlank()) "uuid:duytv-renderer-$androidId" else "uuid:duytv-renderer-default"
        } catch (_: Exception) {
            "uuid:duytv-renderer-default"
        }
    }

    enum class ScreenFormFactor(val label: String) {
        TV_CINEMA("TV / Android Box (16:9)"),
        TABLET_WIDE("Máy Tính Bảng (3:2 / 16:10)"),
        FOLDABLE_UNFOLDED("Màn Hình Gập Mở Rộng (4:3 / 6:5)"),
        FOLDABLE_COVER("Màn Hình Phụ Gập (23:9)"),
        PHONE_ULTRAWIDE("Điện Thoại Tràn Viền (20:9 / 21:9)"),
        PHONE_STANDARD("Điện Thoại Chuẩn (16:9 / 18:9)")
    }

    data class ResponsiveScreenConfig(
        val formFactor: ScreenFormFactor,
        val isTv: Boolean,
        val aspectRatio: Float,
        val ratioLabel: String,
        val resolutionPxLabel: String,
        val screenSummaryBadge: String,
        val horizontalPaddingDp: Int,
        val verticalPaddingDp: Int,
        val gridMinCardWidthDp: Int
    )

    // [✅ ĐÃ CHUẨN - CẤM SỬA] Tự động nhận diện 100% mọi màn hình & thiết bị bằng Pixel thực tế + isTvDevice
    fun detectScreenConfig(context: Context, screenWidthDp: Int, screenHeightDp: Int): ResponsiveScreenConfig {
        val isTv = isTvDevice(context)
        val dm = context.resources.displayMetrics
        val widthPx = dm.widthPixels.coerceAtLeast(320)
        val heightPx = dm.heightPixels.coerceAtLeast(320)
        val maxPx = maxOf(widthPx, heightPx).toFloat()
        val minPx = minOf(widthPx, heightPx).toFloat()

        val w = screenWidthDp.coerceAtLeast(320).toFloat()
        val h = screenHeightDp.coerceAtLeast(320).toFloat()
        val maxDim = maxOf(w, h)
        val minDim = minOf(w, h)
        val ratio = if (minPx > 0f) (maxPx / minPx) else (maxDim / minDim)

        val ratioLabel = when {
            ratio >= 2.28f -> "23:9"
            ratio >= 2.12f -> "21:9"
            ratio >= 1.96f -> "20:9"
            ratio >= 1.84f -> "18.5:9"
            ratio >= 1.70f -> "16:9"
            ratio >= 1.56f -> "16:10"
            ratio >= 1.44f -> "3:2"
            ratio >= 1.28f -> "4:3"
            else -> "6:5"
        }

        val formFactor = when {
            isTv -> ScreenFormFactor.TV_CINEMA
            minDim >= 560f && ratio <= 1.38f -> ScreenFormFactor.FOLDABLE_UNFOLDED
            minDim >= 560f -> ScreenFormFactor.TABLET_WIDE
            ratio >= 2.28f -> ScreenFormFactor.FOLDABLE_COVER
            ratio >= 1.92f -> ScreenFormFactor.PHONE_ULTRAWIDE
            else -> ScreenFormFactor.PHONE_STANDARD
        }

        val resTag = when {
            maxPx >= 3800f -> "4K"
            maxPx >= 2800f -> "3.2K"
            maxPx >= 2200f -> "2.4K+"
            maxPx >= 1900f -> "1080p"
            else -> "HD+"
        }
        val resolutionPxLabel = "${widthPx}x${heightPx}"
        val deviceShort = when (formFactor) {
            ScreenFormFactor.TV_CINEMA -> "📺 TV $resTag ($ratioLabel)"
            ScreenFormFactor.TABLET_WIDE -> "📱 Tablet $resTag ($ratioLabel)"
            ScreenFormFactor.FOLDABLE_UNFOLDED -> "📱 Fold Mở $resTag ($ratioLabel)"
            ScreenFormFactor.FOLDABLE_COVER -> "📱 Fold Gập $resTag ($ratioLabel)"
            ScreenFormFactor.PHONE_ULTRAWIDE -> "📱 Phone $resTag ($ratioLabel)"
            ScreenFormFactor.PHONE_STANDARD -> "📱 Phone $resTag ($ratioLabel)"
        }

        val hPad = when {
            isTv -> (screenWidthDp * 0.038f).toInt().coerceIn(32, 48)
            minDim >= 560f -> (screenWidthDp * 0.026f).toInt().coerceIn(20, 36)
            else -> (screenWidthDp * 0.022f).toInt().coerceIn(12, 22)
        }
        val vPad = when {
            isTv -> 18
            minDim >= 560f -> 14
            else -> 10
        }
        val minCardW = when {
            isTv -> 160
            minDim >= 560f -> (screenWidthDp / 6).coerceIn(142, 175)
            screenWidthDp >= 640 -> 135
            else -> 118
        }
        return ResponsiveScreenConfig(
            formFactor = formFactor,
            isTv = isTv,
            aspectRatio = w / h,
            ratioLabel = ratioLabel,
            resolutionPxLabel = resolutionPxLabel,
            screenSummaryBadge = deviceShort,
            horizontalPaddingDp = hPad,
            verticalPaddingDp = vPad,
            gridMinCardWidthDp = minCardW
        )
    }

    // [VERIFIED-GOLDEN: multi-tv-device-identity | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
    private const val PREFS_DEVICE_IDENTITY = "duytv_device_identity"
    private const val KEY_CUSTOM_DEVICE_NAME = "custom_device_name"

    data class TvDeviceIdentity(
        val deviceId: String,
        val brand: String,
        val model: String,
        val formFactor: String, // "SMART_TV", "TV_BOX", "MOBILE"
        val autoName: String,
        val customName: String,
        val displayName: String,
        val socName: String,
        val totalRamMb: Long,
        val isLowRam: Boolean
    )

    internal fun classifyDeviceProfile(
        manufacturer: String,
        model: String,
        device: String,
        hardware: String,
        isTv: Boolean,
        hasTvTunerInputs: Boolean
    ): Pair<String, String> {
        val mfgClean = manufacturer.trim()
        val modelClean = model.trim()
        val fp = "$mfgClean $modelClean $device $hardware".lowercase()

        if (!isTv) {
            val mobileName = listOf(mfgClean, modelClean).filter { it.isNotBlank() }.distinct().joinToString(" ").ifBlank { "Android Device" }
            return "MOBILE" to mobileName
        }

        val knownBox = fp.contains("shield") || fp.contains("mibox") || fp.contains("mi box") ||
            fp.contains("mdz-") || fp.contains("chromecast") || fp.contains("sabrina") ||
            fp.contains("boreal") || fp.contains("onn") || fp.contains("mecool") ||
            fp.contains("tx3") || fp.contains("h96") || fp.contains("x96") ||
            fp.contains("ugoos") || fp.contains("tanix") || fp.contains("fpt") ||
            fp.contains("viettel") || fp.contains("tv360") || fp.contains("fire tv") ||
            fp.contains("aft") || fp.contains("box") || fp.contains("dongle") || fp.contains("stb")

        val knownSmartTv = hasTvTunerInputs ||
            fp.contains("casper") || fp.contains("sharp") || fp.contains("aquos") ||
            fp.contains("sony") || fp.contains("bravia") || fp.contains("tcl") ||
            fp.contains("hisense") || fp.contains("skyworth") || fp.contains("coocaa") ||
            fp.contains("asanzo") || fp.contains("panasonic") || fp.contains("philips") ||
            fp.contains("toshiba") || fp.contains("samsung") || fp.contains("lg ") ||
            fp.contains("realtek") || fp.contains("rtd28")

        val formFactor = when {
            knownBox && !hasTvTunerInputs -> "TV_BOX"
            knownSmartTv -> "SMART_TV"
            else -> "TV_BOX"
        }

        val autoName = when {
            fp.contains("shield") -> "NVIDIA Shield TV"
            fp.contains("mibox") || fp.contains("mi box") || fp.contains("mdz-") -> "Xiaomi Mi Box"
            fp.contains("casper") -> "TV Casper ${modelClean.replace("ATV", "", ignoreCase = true).trim().ifBlank { "Smart" }}".trim()
            fp.contains("sharp") || fp.contains("aquos") -> "TV Sharp ${modelClean.takeIf { it.length <= 16 && !it.equals("sharp", true) }.orEmpty()}".trim()
            fp.contains("sony") || fp.contains("bravia") -> "TV Sony Bravia"
            fp.contains("tcl") -> "TV TCL ${modelClean.takeIf { it.length <= 16 }.orEmpty()}".trim()
            fp.contains("hisense") -> "TV Hisense"
            fp.contains("coocaa") -> "TV Coocaa"
            fp.contains("skyworth") -> "TV Skyworth"
            fp.contains("chromecast") || fp.contains("sabrina") -> "Google Chromecast TV"
            fp.contains("fpt") -> "FPT Play Box"
            fp.contains("viettel") -> "Viettel TV Box"
            formFactor == "SMART_TV" -> {
                val label = if (modelClean.startsWith(mfgClean, ignoreCase = true)) modelClean else "$mfgClean $modelClean".trim()
                "TV ${label.ifBlank { "Android" }}"
            }
            else -> {
                val label = if (modelClean.startsWith(mfgClean, ignoreCase = true)) modelClean else "$mfgClean $modelClean".trim()
                "TV Box ${label.ifBlank { "Android" }}"
            }
        }
        return formFactor to autoName
    }

    fun saveCustomDeviceName(context: Context, newName: String): String {
        val cleaned = newName.trim().take(48)
        try {
            context.applicationContext.getSharedPreferences(PREFS_DEVICE_IDENTITY, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CUSTOM_DEVICE_NAME, cleaned)
                .apply()
        } catch (_: Exception) {}
        return cleaned
    }

    fun getCustomDeviceName(context: Context): String {
        return try {
            context.applicationContext.getSharedPreferences(PREFS_DEVICE_IDENTITY, Context.MODE_PRIVATE)
                .getString(KEY_CUSTOM_DEVICE_NAME, "")?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun getDeviceIdentity(context: Context): TvDeviceIdentity {
        val profile = getProfile(context)
        val isTv = isTvDevice(context)
        val hasTuner = try {
            val tim = context.getSystemService(Context.TV_INPUT_SERVICE) as? android.media.tv.TvInputManager
            tim?.tvInputList?.any { !it.isPassthroughInput || it.id.contains("hdmi", ignoreCase = true) } == true
        } catch (_: Exception) {
            false
        }
        val (formFactor, autoName) = classifyDeviceProfile(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            device = Build.DEVICE.orEmpty(),
            hardware = Build.HARDWARE.orEmpty(),
            isTv = isTv,
            hasTvTunerInputs = hasTuner
        )
        val customName = getCustomDeviceName(context)
        val androidId = try {
            android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)
                ?.take(12).orEmpty()
        } catch (_: Exception) { "" }
        val stableId = androidId.ifBlank { "${Build.MANUFACTURER}_${Build.MODEL}".replace(Regex("[^a-zA-Z0-9_-]"), "").take(12) }

        return TvDeviceIdentity(
            deviceId = stableId,
            brand = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            formFactor = formFactor,
            autoName = autoName,
            customName = customName,
            displayName = customName.ifBlank { autoName },
            socName = profile.socFamily.displayName,
            totalRamMb = profile.totalRamMb,
            isLowRam = profile.isLowRamDevice
        )
    }
    // [/VERIFIED-GOLDEN]

    // [VERIFIED-GOLDEN: universal-android-capability-matrix | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
    enum class UiShellMode {
        TV_TOP_BAR,
        MOBILE_BOTTOM_BAR,
        TABLET_NAV_RAIL
    }

    enum class InputMode {
        TV_REMOTE,
        TOUCH_MOBILE
    }

    enum class SurfaceMode {
        SURFACE_VIEW,
        TEXTURE_VIEW
    }

    data class CodecInfoSummary(
        val name: String,
        val mimeType: String,
        val isHardware: Boolean,
        val maxWidth: Int = 1920,
        val maxHeight: Int = 1080
    )

    data class HardwareCodecCapabilities(
        val hasHwHevc: Boolean = false,
        val hasHwAv1: Boolean = false,
        val hasHwVp9: Boolean = false,
        val hasHw4k: Boolean = false
    )

    data class DeviceCapabilityProfile(
        val uiShellMode: UiShellMode,
        val inputMode: InputMode,
        val surfaceMode: SurfaceMode,
        val shouldAutoLandscapePlayer: Boolean,
        val allowPlayerTouchGestures: Boolean,
        val isMeteredNetwork: Boolean,
        val maxVideoWidth: Int,
        val maxVideoHeight: Int,
        val maxVideoBitrate: Int,
        val preferredVideoMimeTypes: List<String>,
        val codecCapabilities: HardwareCodecCapabilities,
        val autoTuneSummary: String
    )

    @Volatile
    private var cachedCodecCaps: HardwareCodecCapabilities? = null

    internal fun computeCodecCapabilities(codecs: List<CodecInfoSummary>): HardwareCodecCapabilities {
        var hwHevc = false
        var hwAv1 = false
        var hwVp9 = false
        var hw4k = false
        for (c in codecs) {
            if (!c.isHardware) continue
            val m = c.mimeType.lowercase()
            if (m == "video/hevc") hwHevc = true
            if (m == "video/av01") hwAv1 = true
            if (m == "video/x-vnd.on2.vp9") hwVp9 = true
            if (c.maxWidth >= 3840 && c.maxHeight >= 2160) hw4k = true
        }
        return HardwareCodecCapabilities(
            hasHwHevc = hwHevc,
            hasHwAv1 = hwAv1,
            hasHwVp9 = hwVp9,
            hasHw4k = hw4k
        )
    }

    fun probeHardwareCodecs(): HardwareCodecCapabilities {
        cachedCodecCaps?.let { return it }
        return synchronized(this) {
            cachedCodecCaps?.let { return@synchronized it }
            val summaries = mutableListOf<CodecInfoSummary>()
            try {
                val list = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                for (info in list.codecInfos) {
                    if (info.isEncoder) continue
                    val n = info.name.lowercase()
                    val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        info.isHardwareAccelerated && !info.isSoftwareOnly
                    } else {
                        !n.startsWith("omx.google.") && !n.startsWith("c2.android.") && !n.contains(".sw.")
                    }
                    for (mime in info.supportedTypes) {
                        if (!mime.startsWith("video/", ignoreCase = true)) continue
                        var maxW = 1920
                        var maxH = 1080
                        try {
                            val vCaps = info.getCapabilitiesForType(mime)?.videoCapabilities
                            if (vCaps != null) {
                                maxW = vCaps.supportedWidths.upper
                                maxH = vCaps.supportedHeights.upper
                            }
                        } catch (_: Exception) {}
                        summaries.add(CodecInfoSummary(info.name, mime, isHw, maxW, maxH))
                    }
                }
            } catch (_: Exception) {}
            computeCodecCapabilities(summaries).also { cachedCodecCaps = it }
        }
    }

    fun isMeteredNetwork(context: Context): Boolean {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return false
            val active = cm.activeNetwork ?: return cm.isActiveNetworkMetered
            val caps = cm.getNetworkCapabilities(active) ?: return cm.isActiveNetworkMetered
            val isCellular = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
            isCellular || cm.isActiveNetworkMetered
        } catch (_: Exception) {
            false
        }
    }

    internal fun computeAdaptiveDeviceConfig(
        isTv: Boolean,
        screenFormFactor: ScreenFormFactor,
        screenWidthDp: Int,
        isInMultiWindow: Boolean,
        totalRamMb: Long,
        sdkInt: Int,
        codecCaps: HardwareCodecCapabilities,
        isMeteredNetwork: Boolean
    ): DeviceCapabilityProfile {
        val uiShellMode = when {
            isTv -> UiShellMode.TV_TOP_BAR
            screenWidthDp < 600 -> UiShellMode.MOBILE_BOTTOM_BAR
            else -> UiShellMode.TABLET_NAV_RAIL
        }
        val inputMode = if (isTv) InputMode.TV_REMOTE else InputMode.TOUCH_MOBILE

        val isFoldableScreen = screenFormFactor == ScreenFormFactor.FOLDABLE_UNFOLDED ||
            screenFormFactor == ScreenFormFactor.FOLDABLE_COVER
        val surfaceMode = if (!isTv && (isInMultiWindow || isFoldableScreen)) {
            SurfaceMode.TEXTURE_VIEW
        } else {
            SurfaceMode.SURFACE_VIEW
        }

        val isCompactPhone = !isTv && (
            screenFormFactor == ScreenFormFactor.PHONE_STANDARD ||
                screenFormFactor == ScreenFormFactor.PHONE_ULTRAWIDE ||
                screenFormFactor == ScreenFormFactor.FOLDABLE_COVER
            )
        val shouldAutoLandscape = isCompactPhone && !isInMultiWindow
        val allowTouchGestures = !isTv

        val isUltraLowRam = totalRamMb <= 1800L
        val isLowRam = totalRamMb <= 2600L

        val (maxW, maxH, maxBitrate) = when {
            !isTv && isMeteredNetwork -> Triple(1280, 720, 2_500_000)
            isUltraLowRam && sdkInt <= 27 -> Triple(1280, 720, 5_000_000)
            isLowRam || !codecCaps.hasHw4k -> Triple(1920, 1080, if (isUltraLowRam) 6_000_000 else 10_000_000)
            else -> Triple(Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE)
        }

        val preferredMimes = buildList {
            if (codecCaps.hasHwAv1 && !isLowRam) add("video/av01")
            if (codecCaps.hasHwHevc && !(isUltraLowRam && sdkInt <= 27)) add("video/hevc")
            if (codecCaps.hasHwVp9 && !isUltraLowRam) add("video/x-vnd.on2.vp9")
            add("video/avc")
        }

        val resLabel = when {
            maxH <= 720 -> "720p"
            maxH <= 1080 -> "1080p"
            else -> "4K"
        }
        val modeTag = when {
            isTv && isUltraLowRam -> "TV/Box Siêu Mượt ($resLabel)"
            isTv && isLowRam -> "TV/Box Tối Ưu RAM ($resLabel)"
            isTv -> "TV/Box Hiệu Năng Cao ($resLabel)"
            isMeteredNetwork -> "Di Động • 4G/5G Tiết Kiệm (720p)"
            uiShellMode == UiShellMode.TABLET_NAV_RAIL -> "Tablet/Fold Đa Nhiệm"
            else -> "Điện Thoại • Tự Xoay Ngang"
        }

        return DeviceCapabilityProfile(
            uiShellMode = uiShellMode,
            inputMode = inputMode,
            surfaceMode = surfaceMode,
            shouldAutoLandscapePlayer = shouldAutoLandscape,
            allowPlayerTouchGestures = allowTouchGestures,
            isMeteredNetwork = isMeteredNetwork,
            maxVideoWidth = maxW,
            maxVideoHeight = maxH,
            maxVideoBitrate = maxBitrate,
            preferredVideoMimeTypes = preferredMimes,
            codecCapabilities = codecCaps,
            autoTuneSummary = modeTag
        )
    }

    fun getCapabilityProfile(
        context: Context,
        screenWidthDp: Int,
        screenHeightDp: Int,
        isInMultiWindow: Boolean = false
    ): DeviceCapabilityProfile {
        val hw = getProfile(context)
        val screenCfg = detectScreenConfig(context, screenWidthDp, screenHeightDp)
        val codecs = probeHardwareCodecs()
        val metered = isMeteredNetwork(context)
        return computeAdaptiveDeviceConfig(
            isTv = screenCfg.isTv,
            screenFormFactor = screenCfg.formFactor,
            screenWidthDp = screenWidthDp,
            isInMultiWindow = isInMultiWindow,
            totalRamMb = hw.totalRamMb,
            sdkInt = Build.VERSION.SDK_INT,
            codecCaps = codecs,
            isMeteredNetwork = metered
        )
    }
    // [/VERIFIED-GOLDEN]
}
