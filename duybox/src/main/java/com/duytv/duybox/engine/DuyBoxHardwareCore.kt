package com.duytv.duybox.engine

import android.app.ActivityOptions
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lõi Phần Cứng DuyBox Ultra (Samsung Z Flip5 / Galaxy Super TV Box):
 * - Kết hợp tinh hoa NVIDIA SHIELD (Overscan 4 cạnh, Thermal/Fan Curve) + SHARP AQUOS
 *   (Phím số 0-9 nhảy kênh, Last Channel, Picture/Sound Presets, Sleep Timer).
 * - Giám sát điện áp nguồn mod 4.10V & nhiệt độ Snapdragon 8 Gen 2 thời gian thực.
 */
object DuyBoxHardwareCore {
    private const val PREFS = "duybox_ultra_prefs"
    private const val KEY_OVERSCAN_TOP = "overscan_top_dp"
    private const val KEY_OVERSCAN_BOTTOM = "overscan_bottom_dp"
    private const val KEY_OVERSCAN_LEFT = "overscan_left_dp"
    private const val KEY_OVERSCAN_RIGHT = "overscan_right_dp"
    private const val KEY_PICTURE_PRESET = "sharp_picture_preset"
    private const val KEY_SOUND_PRESET = "sharp_sound_preset"
    private const val KEY_LAST_CHANNEL = "sharp_last_channel_num"
    private const val KEY_PREV_CHANNEL = "sharp_prev_channel_num"
    private const val KEY_FAN_AUTO = "fan_pwm_auto"
    private const val KEY_FAN_MANUAL_DUTY = "fan_pwm_manual_duty"
    private const val KEY_USB_AUTO_ON_PLUG = "usb_auto_share_on_plug"
    private val usbToggleBusyGuard = AtomicBoolean(false)

    sealed class UsbTetherResult {
        data class Success(val enabled: Boolean, val message: String) : UsbTetherResult()
        data class RootRequired(
            val hasKernelSu: Boolean,
            val hasMagisk: Boolean,
            val airplaneModeOn: Boolean,
            val message: String
        ) : UsbTetherResult()
    }

    data class OverscanInsets(
        val topDp: Int = 0,
        val bottomDp: Int = 0,
        val leftDp: Int = 0,
        val rightDp: Int = 0
    ) {
        fun clamped() = OverscanInsets(
            topDp.coerceIn(0, 64),
            bottomDp.coerceIn(0, 64),
            leftDp.coerceIn(0, 64),
            rightDp.coerceIn(0, 64)
        )
    }

    enum class PicturePreset(val id: String, val label: String) {
        STANDARD("standard", "Tiêu Chuẩn"),
        CINEMA("cinema", "Điện Ảnh 4K"),
        SPORTS("sports", "Thể Thao Sắc Nét"),
        NIGHT_WARM("night_warm", "Đêm Ấm Mắt")
    }

    enum class SoundPreset(val id: String, val label: String) {
        STANDARD("standard", "Tiêu Chuẩn"),
        VOICE_CLEAR("voice", "Rõ Lời Thoại"),
        CINEMA_SURROUND("cinema", "Rạp Hát Passthrough"),
        NIGHT_DRC("night_drc", "Ban Đêm (DRC)")
    }

    data class SystemTelemetry(
        val tempC: Float,
        val voltageMv: Int,
        val hasBattery: Boolean,
        val recommendedFanDutyPct: Int,
        val voltageAlert: String?,
        val externalDisplayId: Int?
    ) {
        fun summaryBadge(): String {
            val vText = if (voltageMv > 0) String.format(Locale.US, "%.2fV", voltageMv / 1000f) else "--"
            val tText = if (tempC > 0f) String.format(Locale.US, "%.1f°C", tempC) else "--"
            val pwr = if (hasBattery) "Pin" else "AC Mod"
            return "$pwr $vText · $tText · Quạt $recommendedFanDutyPct%"
        }
    }

    /**
     * Đường cong điều tốc quạt tản nhiệt 5V PWM theo nhiệt độ SoC Snapdragon 8 Gen 2 (giống quạt chủ động Shield TV):
     * <= 34°C -> 20% (siêu êm) | 35–39°C -> 40% | 40–43°C -> 65% | 44–46°C -> 85% | >= 47°C -> 100%
     */
    fun computeFanDutyPct(tempC: Float, thermalStatus: Int = 0): Int {
        return when {
            thermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL || tempC >= 47f -> 100
            thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE || tempC >= 44f -> 85
            thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE || tempC >= 40f -> 65
            tempC >= 35f -> 40
            else -> 20
        }
    }

    fun evaluateVoltageAlert(voltageMv: Int): String? {
        return when {
            voltageMv in 1..3699 -> "⚠️ Nguồn yếu ${voltageMv}mV (<3.7V) — kiểm tra tụ lọc & dây 18AWG!"
            voltageMv >= 4450 -> "🔥 QUÁ ÁP ${voltageMv}mV — chỉnh lại mạch Buck về 4.10V ngay!"
            else -> null
        }
    }

    fun findExternalDisplayId(context: Context): Int? {
        return try {
            val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                ?: return null
            dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                .firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.state != Display.STATE_OFF }
                ?.let { return it.displayId }
            dm.displays.firstOrNull {
                it.displayId != Display.DEFAULT_DISPLAY &&
                    it.state != Display.STATE_OFF &&
                    (it.flags and Display.FLAG_PRIVATE) == 0
            }?.displayId
        } catch (_: Exception) {
            null
        }
    }

    fun readTelemetry(context: Context): SystemTelemetry {
        var tempC = 0f
        var voltageMv = 0
        var hasBattery = true
        try {
            val bi = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (bi != null) {
                val rawT = bi.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                if (rawT > 0) tempC = rawT / 10f
                voltageMv = bi.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
                hasBattery = bi.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)
            }
        } catch (_: Exception) {}

        var status = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                status = pm?.currentThermalStatus ?: 0
            } catch (_: Exception) {}
        }
        val duty = if (isFanAuto(context)) computeFanDutyPct(tempC, status) else getManualFanDuty(context)
        return SystemTelemetry(
            tempC = tempC,
            voltageMv = voltageMv,
            hasBattery = hasBattery,
            recommendedFanDutyPct = duty,
            voltageAlert = evaluateVoltageAlert(voltageMv),
            externalDisplayId = findExternalDisplayId(context)
        )
    }

    fun launchActivityOnDisplay(context: Context, intent: Intent, displayId: Int): Boolean {
        return try {
            val opts = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                opts.setLaunchDisplayId(displayId)
            }
            try {
                val m = ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                m.invoke(opts, 1) // WINDOWING_MODE_FULLSCREEN
            } catch (_: Exception) {}
            // FLAG_ACTIVITY_MULTIPLE_TASK + CLEAR_TOP bảo đảm YouTube/Chrome phóng sang màn Tivi HDMI ngoài kể cả khi đã mở trước đó trên màn điện thoại
            intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
            context.applicationContext.startActivity(intent, opts.toBundle())
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Liên kết & mở trực tiếp ứng dụng YouTube THẬT của điện thoại (`com.google.android.youtube`):
     * - Khi cắm cáp USB-C to HDMI: phóng thẳng YouTube thật toàn màn hình 16:9 lên Tivi ngoài!
     * - Khi truyền không dây qua Wi-Fi hoặc cầm tay: mở trực tiếp YouTube thật trên điện thoại (giữ nguyên tài khoản,
     *   đề xuất cá nhân, nút Truyền [📺 Cast] chính chủ Google + menu Chia sẻ -> "📺 Chiếu lên Tivi (DuyBox)").
     */
    fun openRealPhoneYouTubeApp(
        context: Context,
        searchQuery: String? = null,
        videoUrl: String? = null
    ): Boolean {
        val appCtx = context.applicationContext
        val pm = appCtx.packageManager
        val ytPackages = listOf(
            "com.google.android.youtube",
            "com.liskovsoft.smarttubetv.beta",
            "com.liskovsoft.smarttubetv",
            "com.google.android.youtube.tv"
        )
        val installedYtPkg = ytPackages.firstOrNull { isPackagePresent(appCtx, it) }
        val extId = findExternalDisplayId(appCtx)

        val candidates = mutableListOf<Intent>()
        if (!videoUrl.isNullOrBlank()) {
            if (installedYtPkg != null) {
                candidates.add(Intent(Intent.ACTION_VIEW, Uri.parse(videoUrl.trim())).setPackage(installedYtPkg))
            }
            candidates.add(Intent(Intent.ACTION_VIEW, Uri.parse(videoUrl.trim())))
        } else if (!searchQuery.isNullOrBlank()) {
            val q = searchQuery.trim()
            if (installedYtPkg != null) {
                candidates.add(
                    Intent("android.media.action.MEDIA_PLAY_FROM_SEARCH")
                        .setPackage(installedYtPkg)
                        .putExtra(SearchManager.QUERY, q)
                )
                candidates.add(
                    Intent(Intent.ACTION_SEARCH)
                        .setPackage(installedYtPkg)
                        .putExtra("query", q)
                        .putExtra(SearchManager.QUERY, q)
                )
            }
            val encoded = try { java.net.URLEncoder.encode(q, "UTF-8") } catch (_: Exception) { q }
            candidates.add(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded")))
        } else {
            if (installedYtPkg != null) {
                pm.getLeanbackLaunchIntentForPackage(installedYtPkg)?.let { candidates.add(it) }
                pm.getLaunchIntentForPackage(installedYtPkg)?.let { candidates.add(it) }
            }
            candidates.add(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")))
        }

        for (intent in candidates) {
            if (extId != null && launchActivityOnDisplay(appCtx, intent, extId)) {
                return true
            }
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appCtx.startActivity(intent)
                return true
            } catch (_: Exception) {}
        }
        return false
    }

    // --- Overscan Calibration (SHIELD UX) ---
    fun getOverscan(context: Context): OverscanInsets {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return OverscanInsets(
            p.getInt(KEY_OVERSCAN_TOP, 0),
            p.getInt(KEY_OVERSCAN_BOTTOM, 0),
            p.getInt(KEY_OVERSCAN_LEFT, 0),
            p.getInt(KEY_OVERSCAN_RIGHT, 0)
        ).clamped()
    }

    fun saveOverscan(context: Context, insets: OverscanInsets): OverscanInsets {
        val c = insets.clamped()
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_OVERSCAN_TOP, c.topDp)
            .putInt(KEY_OVERSCAN_BOTTOM, c.bottomDp)
            .putInt(KEY_OVERSCAN_LEFT, c.leftDp)
            .putInt(KEY_OVERSCAN_RIGHT, c.rightDp)
            .apply()
        return c
    }

    // --- Sharp Presets & Last Channel Memory ---
    fun getPicturePreset(context: Context): PicturePreset {
        val id = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_PICTURE_PRESET, PicturePreset.STANDARD.id)
        return PicturePreset.entries.firstOrNull { it.id == id } ?: PicturePreset.STANDARD
    }

    fun setPicturePreset(context: Context, preset: PicturePreset) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_PICTURE_PRESET, preset.id).apply()
    }

    fun getSoundPreset(context: Context): SoundPreset {
        val id = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SOUND_PRESET, SoundPreset.STANDARD.id)
        return SoundPreset.entries.firstOrNull { it.id == id } ?: SoundPreset.STANDARD
    }

    fun setSoundPreset(context: Context, preset: SoundPreset) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SOUND_PRESET, preset.id).apply()
    }

    fun recordTunedChannel(context: Context, channelNumber: Int) {
        if (channelNumber <= 0) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cur = p.getInt(KEY_LAST_CHANNEL, 1)
        if (cur != channelNumber) {
            p.edit()
                .putInt(KEY_PREV_CHANNEL, cur)
                .putInt(KEY_LAST_CHANNEL, channelNumber)
                .apply()
        }
    }

    fun getLastChannelNumber(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_LAST_CHANNEL, 1)

    fun swapToPreviousChannel(context: Context): Int {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val cur = p.getInt(KEY_LAST_CHANNEL, 1)
        val prev = p.getInt(KEY_PREV_CHANNEL, 1)
        p.edit().putInt(KEY_LAST_CHANNEL, prev).putInt(KEY_PREV_CHANNEL, cur).apply()
        return prev
    }

    fun isFanAuto(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_FAN_AUTO, true)

    fun setFanAuto(context: Context, auto: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_FAN_AUTO, auto).apply()
    }

    fun getManualFanDuty(context: Context): Int =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_FAN_MANUAL_DUTY, 50).coerceIn(0, 100)

    fun setManualFanDuty(context: Context, dutyPct: Int) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_FAN_MANUAL_DUTY, dutyPct.coerceIn(0, 100)).apply()
    }

    // [VERIFIED-GOLDEN: usb-tether-1tap-and-kernelsu-safe-bridge | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    // --- Samsung DeX & USB Internet Tethering 1-Tap Control (Root / KernelSU Safe) ---
    fun isSamsungDexSupported(context: Context): Boolean {
        return try {
            val pm = context.applicationContext.packageManager
            pm.getPackageInfo("com.sec.android.desktopmode.uiservice", 0) != null
        } catch (_: Exception) {
            false
        }
    }

    fun isAirplaneModeOn(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.applicationContext.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
        } catch (_: Exception) {
            false
        }
    }

    fun isAutoUsbShareOnPlugEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_USB_AUTO_ON_PLUG, true)

    fun setAutoUsbShareOnPlugEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_USB_AUTO_ON_PLUG, enabled).apply()
    }

    fun isKernelSuInstalled(context: Context): Boolean = isPackagePresent(context, "me.weishu.kernelsu")

    fun isMagiskInstalled(context: Context): Boolean = isPackagePresent(context, "com.topjohnwu.magisk")

    private fun isPackagePresent(context: Context, pkg: String): Boolean {
        return try {
            context.applicationContext.packageManager.getPackageInfo(pkg, 0) != null
        } catch (_: Exception) {
            false
        }
    }

    fun openRootManagerForGrant(context: Context): Boolean {
        val pm = context.applicationContext.packageManager
        for (pkg in listOf("me.weishu.kernelsu", "com.topjohnwu.magisk")) {
            val intent = pm.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                return try {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                    true
                } catch (_: Exception) {
                    false
                }
            }
        }
        return false
    }

    fun openSystemTetherSettings(context: Context): Boolean {
        val candidates = listOf(
            Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return true
            } catch (_: Exception) {}
        }
        return false
    }

    fun openAirplaneModeSettings(context: Context): Boolean {
        return try {
            context.startActivity(Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: Exception) {
            false
        }
    }

    fun isRndisInUsbConfig(usbConfig: String?): Boolean {
        if (usbConfig.isNullOrBlank()) return false
        return usbConfig.lowercase(Locale.ROOT).split(',').any {
            val token = it.trim()
            token == "rndis" || token == "ncm"
        }
    }

    private fun waitForProcessBounded(proc: Process, timeoutMs: Long): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val done = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!done) proc.destroyForcibly()
            done
        } else {
            proc.waitFor()
            true
        }
    }

    private fun readSystemPropBounded(propName: String): String {
        return try {
            val proc = ProcessBuilder("getprop", propName).redirectErrorStream(true).start()
            if (!waitForProcessBounded(proc, 1200L)) return ""
            BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText().trim() }
        } catch (_: Exception) {
            ""
        }
    }

    fun readCurrentUsbConfig(): String {
        val state = readSystemPropBounded("sys.usb.state")
        return if (state.isNotBlank()) state else readSystemPropBounded("sys.usb.config")
    }

    private fun isUsbNetworkInterfaceUp(): Boolean {
        return try {
            listOf("rndis0", "ncm0", "usb0").any { name ->
                NetworkInterface.getByName(name)?.isUp == true
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isUsbTetheringActive(): Boolean =
        isUsbNetworkInterfaceUp() || isRndisInUsbConfig(readCurrentUsbConfig())

    fun buildUsbTetherToggleCommand(enable: Boolean, keepAutoShareOnPlug: Boolean = true): String {
        val targetFunc = if (enable) "rndis" else "mtp"
        val tetherFlag = if (enable) "1" else "0"
        val defaultOnPlug = if (keepAutoShareOnPlug) "rndis" else "mtp"
        return "settings put system usb_tethering_enabled $tetherFlag >/dev/null 2>&1; " +
            "svc usb setScreenUnlockedFunctions $defaultOnPlug && svc usb setFunctions $targetFunc"
    }

    /**
     * Bật/Tắt nhanh chia sẻ Internet qua USB (RNDIS <-> MTP) 1 chạm ngay cả khi đang bật Chế độ Máy bay:
     * - Đồng bộ Settings.System["usb_tethering_enabled"] để không bao giờ kẹt/lệch trạng thái với Cài đặt Samsung.
     * - Poll nhanh mỗi 180ms (cập nhật <0.4s ngay khi kernel chuyển xong, 0 treo giả 1.8s).
     * - Nếu KernelSU đang ẩn su (chưa bật Superuser cho DuyBox Ultra), trả về RootRequired tức thì (<30ms)
     *   để mở bảng hướng dẫn 1 chạm vào KernelSU hoặc Cài đặt Chia sẻ kết nối.
     */
    suspend fun setUsbTetheringDetailed(
        context: Context,
        enable: Boolean,
        keepAutoShareOnPlug: Boolean = isAutoUsbShareOnPlugEnabled(context)
    ): UsbTetherResult = withContext(Dispatchers.IO) {
        if (!usbToggleBusyGuard.compareAndSet(false, true)) {
            val cur = isUsbTetheringActive()
            return@withContext UsbTetherResult.Success(cur, "⏳ Đang chuyển chế độ USB...")
        }
        try {
            val cmd = buildUsbTetherToggleCommand(enable, keepAutoShareOnPlug)
            val proc = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            if (!waitForProcessBounded(proc, 2800L)) {
                return@withContext buildRootRequiredResult(context, "Quá thời gian chờ su")
            }
            val out = try {
                BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText().trim() }
            } catch (_: Exception) {
                ""
            }
            if (proc.exitValue() == 0) {
                repeat(9) {
                    if (isUsbTetheringActive() == enable) return@repeat
                    delay(180L)
                }
                val actual = isUsbTetheringActive()
                val msg = if (actual) {
                    val plugNote = if (keepAutoShareOnPlug) "mặc định cắm cáp tự bật" else "chỉ bật phiên này"
                    "🌐 Đã BẬT Chia sẻ USB Internet (RNDIS + ADB · $plugNote)"
                } else {
                    val plugNote = if (keepAutoShareOnPlug) "rút/cắm lại sẽ tự chia sẻ" else "đã tắt tự chia sẻ khi cắm cáp"
                    "🔌 Đã TẮT Chia sẻ USB Internet (MTP + ADB · $plugNote)"
                }
                UsbTetherResult.Success(actual, msg)
            } else {
                buildRootRequiredResult(context, out)
            }
        } catch (e: Exception) {
            buildRootRequiredResult(context, e.message.orEmpty())
        } finally {
            usbToggleBusyGuard.set(false)
        }
    }

    private fun buildRootRequiredResult(context: Context, rawDetail: String): UsbTetherResult.RootRequired {
        val hasKsu = isKernelSuInstalled(context)
        val hasMagisk = isMagiskInstalled(context)
        val airplane = isAirplaneModeOn(context)
        val msg = when {
            hasKsu -> "🔑 Cần bật quyền Superuser cho DuyBox Ultra trong KernelSU (chỉ 1 lần) để gạt USB 1 chạm!"
            hasMagisk -> "🔑 Cần cấp quyền Superuser trong Magisk cho DuyBox Ultra để gạt USB 1 chạm!"
            airplane -> "✈️ Đang bật Chế độ Máy bay nên Samsung khóa nút USB — hãy tắt Máy bay để gạt!"
            else -> "⚠️ Cần quyền Root hoặc mở Chia sẻ kết nối Samsung (${rawDetail.take(40)})"
        }
        return UsbTetherResult.RootRequired(
            hasKernelSu = hasKsu,
            hasMagisk = hasMagisk,
            airplaneModeOn = airplane,
            message = msg
        )
    }

    suspend fun setUsbTetheringEnabled(
        enable: Boolean,
        keepAutoShareOnPlug: Boolean = true
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cmd = buildUsbTetherToggleCommand(enable, keepAutoShareOnPlug)
        try {
            val proc = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            if (!waitForProcessBounded(proc, 2800L)) {
                return@withContext false to "⚠️ Hết thời gian chờ quyền Root (KernelSU/Magisk)"
            }
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText().trim() }
            if (proc.exitValue() == 0) {
                repeat(8) {
                    if (isUsbTetheringActive() == enable) return@repeat
                    delay(180L)
                }
                val msg = if (enable) {
                    "🌐 Đã BẬT Chia sẻ USB Internet (RNDIS + ADB)"
                } else {
                    "🔌 Đã TẮT Chia sẻ USB Internet (MTP + ADB)"
                }
                true to msg
            } else {
                false to "🔑 Hãy mở KernelSU → Superuser → bật DuyBox Ultra để gạt USB 1 chạm ($out)"
            }
        } catch (_: Exception) {
            false to "🔑 Hãy mở KernelSU → Superuser → bật DuyBox Ultra để gạt USB 1 chạm!"
        }
    }
    // [/VERIFIED-GOLDEN]

    private const val KEY_AUTO_OLED_ON_HDMI = "auto_oled_on_hdmi"
    private const val KEY_AUTO_PROTECT_BATTERY = "auto_protect_battery_80"

    /**
     * Tự động tắt đen màn hình thân máy Z Flip5 (`#000000` OLED VFD Trackpad) sau 3.5 giây khi cắm cáp USB-C to HDMI,
     * trong khi màn hình TV ngoài vẫn phát 16:9 4K/60fps độc lập (chống nóng máy & lưu ảnh burn-in tuyệt đối).
     */
    fun isAutoOledOnHdmiEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_OLED_ON_HDMI, true)

    fun setAutoOledOnHdmiEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_OLED_ON_HDMI, enabled).apply()
    }

    fun isAutoProtectBatteryEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_PROTECT_BATTERY, true)

    fun setAutoProtectBatteryEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_PROTECT_BATTERY, enabled).apply()
    }

    /**
     * Kiểm tra chế độ Bảo vệ pin Samsung One UI 6/7 (`protect_battery` = 1 hoặc 80%/85% giới hạn sạc 24/7).
     */
    fun isSamsungBatteryProtectionActive(context: Context): Boolean {
        return try {
            Settings.Global.getInt(context.contentResolver, "protect_battery", 0) > 0
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Kích hoạt Bảo vệ pin Samsung (ngắt sạc ở 80%/85% khi cắm nguồn làm TV Box 24/7 chống phồng pin):
     * 1) Thử trực tiếp qua `Settings.Global` (khi app đã được cấp `WRITE_SECURE_SETTINGS`).
     * 2) Thử qua `su -c settings put global protect_battery 1`.
     * 3) Dự phòng mở trang Bảo vệ pin chính chủ của Samsung One UI.
     */
    suspend fun setSamsungBatteryProtection80Pct(
        context: Context,
        enable: Boolean,
        openSettingsOnFallback: Boolean = false
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val targetVal = if (enable) 1 else 0
        try {
            if (Settings.Global.putInt(context.contentResolver, "protect_battery", targetVal)) {
                val label = if (enable) "🔋 Đã BẬT Bảo vệ pin 80% (chống chai phồng khi cắm nguồn 24/7)" else "🔋 Đã TẮT giới hạn sạc 80%"
                return@withContext true to label
            }
        } catch (_: Exception) {}

        try {
            val proc = ProcessBuilder("su", "-c", "settings put global protect_battery $targetVal").start()
            if (waitForProcessBounded(proc, 2000L) && proc.exitValue() == 0) {
                val label = if (enable) "🔋 Đã BẬT Bảo vệ pin 80% qua Root!" else "🔋 Đã TẮT giới hạn sạc 80%!"
                return@withContext true to label
            }
        } catch (_: Exception) {}

        if (openSettingsOnFallback) {
            val intents = listOf(
                Intent("com.samsung.android.sm.ACTION_BATTERY").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                Intent(Intent.ACTION_POWER_USAGE_SUMMARY).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            for (i in intents) {
                try {
                    context.startActivity(i)
                    return@withContext false to "⚙️ Đã mở Cài đặt Pin Samsung — hãy bật 'Bảo vệ pin' để cắm nguồn 24/7 an toàn."
                } catch (_: Exception) {}
            }
        }
        false to "⚠️ Chưa bật tự động Bảo vệ pin — có thể cấp WRITE_SECURE_SETTINGS hoặc bật trong Cài đặt Pin."
    }

    fun canDrawOverlaysForBoot(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun openOverlayPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val i = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    android.net.Uri.parse("package:${context.packageName}")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(i)
            } catch (_: Exception) {}
        }
    }

    /**
     * Phân biệt Điện thoại / Tablet lắp SIM với Máy tính bảng Android Wi-Fi Only (không có modem di động).
     */
    fun hasCellularModem(context: Context): Boolean {
        return try {
            val hasFeature = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY)
            val tm = context.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
            hasFeature && tm != null && tm.phoneType != android.telephony.TelephonyManager.PHONE_TYPE_NONE
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Kiểm tra & xin miễn tối ưu pin nền chuẩn AOSP cho Xiaomi HyperOS / OPPO ColorOS / Vivo / Samsung / Tablet
     * để chế độ trực giọng nói "Lâm ơi" 24/24 tắt màn hình không bị hệ điều hành hãng giết ngầm.
     */
    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        return try {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            pm?.isIgnoringBatteryOptimizations(context.packageName) == true
        } catch (_: Exception) {
            true
        }
    }

    @android.annotation.SuppressLint("BatteryLife")
    fun requestIgnoreBatteryOptimizations(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || isIgnoringBatteryOptimizations(context)) {
            return "🔋 Đã được miễn giới hạn pin nền — giữ mic \"Lâm ơi\" 24/24 ổn định!"
        }
        val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = android.net.Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(direct) }.isSuccess) {
            return "🔋 Hãy bấm 'Cho phép' để giữ mic \"Lâm ơi\" 24/24 không bị tắt ngầm!"
        }
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        return "⚙️ Đã mở Cài đặt Tối ưu Pin — hãy chọn Không hạn chế cho DuyBox Ultra."
    }

    private const val KEY_AUTO_OLED_SLEEP_15S = "auto_oled_sleep_15s_enabled"

    fun isAutoOledSleep15sEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_OLED_SLEEP_15S, true)

    fun setAutoOledSleep15sEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_OLED_SLEEP_15S, enabled).apply()
    }

    /**
     * Mở thẳng trang Tự khởi chạy / Cho phép chạy ngầm đa hãng (Xiaomi HyperOS, OPPO/Realme ColorOS,
     * Vivo OriginOS, Honor/Huawei, Samsung One UI) để mọi điện thoại & tablet Android đều giữ Mic "Lâm ơi" 24/24 khi tắt màn hình!
     */
    fun openOemBackgroundKeepAliveSettings(context: Context): String {
        val pkg = context.packageName
        val oemIntents = listOf(
            Intent().setClassName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            Intent().setClassName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            Intent().setClassName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            Intent().setClassName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            Intent().setClassName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            Intent().setClassName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            Intent("com.samsung.android.sm.ACTION_BATTERY"),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
        )
        if (!isIgnoringBatteryOptimizations(context)) {
            return requestIgnoreBatteryOptimizations(context)
        }
        for (i in oemIntents) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { context.startActivity(i) }.isSuccess) {
                return "🛡️ Đã mở trang Chạy ngầm / Tự khởi chạy của hãng — hãy cấp 'Không hạn chế' cho DuyBox Ultra!"
            }
        }
        return requestIgnoreBatteryOptimizations(context)
    }
}
