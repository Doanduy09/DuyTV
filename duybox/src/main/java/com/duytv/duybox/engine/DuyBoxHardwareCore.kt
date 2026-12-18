package com.duytv.duybox.engine

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.view.Display
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale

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
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            context.applicationContext.startActivity(intent, opts.toBundle())
            true
        } catch (_: Exception) {
            false
        }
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

    fun isRndisInUsbConfig(usbConfig: String?): Boolean {
        if (usbConfig.isNullOrBlank()) return false
        return usbConfig.lowercase(Locale.ROOT).split(',').any { it.trim() == "rndis" }
    }

    fun readCurrentUsbConfig(): String {
        return try {
            val proc = ProcessBuilder("getprop", "sys.usb.config").redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText().trim() }
            proc.waitFor()
            out
        } catch (_: Exception) {
            ""
        }
    }

    fun isUsbTetheringActive(): Boolean = isRndisInUsbConfig(readCurrentUsbConfig())

    fun buildUsbTetherToggleCommand(enable: Boolean, keepAutoShareOnPlug: Boolean = true): String {
        val targetFunc = if (enable) "rndis" else "mtp"
        return if (keepAutoShareOnPlug) {
            "svc usb setScreenUnlockedFunctions rndis && svc usb setFunctions $targetFunc"
        } else {
            "svc usb setFunctions $targetFunc"
        }
    }

    /**
     * Bật/Tắt nhanh chia sẻ Internet qua USB (RNDIS <-> MTP) ngay cả khi đang bật Chế độ Máy bay
     * (nút gốc trong Cài đặt One UI bị mờ không gạt được), đồng thời vẫn giữ mặc định cắm cáp = tự chia sẻ
     * và KHÔNG làm mất kết nối ADB.
     */
    suspend fun setUsbTetheringEnabled(
        enable: Boolean,
        keepAutoShareOnPlug: Boolean = true
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cmd = buildUsbTetherToggleCommand(enable, keepAutoShareOnPlug)
        try {
            val proc = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText().trim() }
            val exit = proc.waitFor()
            if (exit == 0) {
                val msg = if (enable) {
                    "🌐 Đã BẬT Chia sẻ USB Internet (RNDIS + ADB · mặc định cắm cáp tự bật)"
                } else {
                    "🔌 Đã TẮT tạm Chia sẻ USB Internet (MTP + ADB · cắm lại sẽ tự chia sẻ)"
                }
                true to msg
            } else {
                false to "⚠️ Cần cấp quyền Root (KernelSU/Magisk) cho DuyBox Ultra để bật/tắt 1 chạm ($out)"
            }
        } catch (_: Exception) {
            false to "⚠️ Thiết bị chưa cấp su — mở Cài đặt → Tắt Chế độ Máy bay để gạt nút USB Internet"
        }
    }
}
