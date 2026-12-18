package com.duytv.app.util

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.Display
import com.duytv.app.MainActivity
import com.duytv.app.OledBlackoutActivity
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bộ Máy "Siêu TV Box" (DuyBox Ultra) dành cho điện thoại Samsung (Galaxy Z Flip5, Z Fold, S-Series)
 * đã mod nguồn ngoài không pin hoặc cắm dây USB-C sang HDMI 16:9 4K@60Hz:
 * 1. Tự phát hiện màn hình HDMI ngoài qua DisplayManager (không cache cứng false như TV thuần).
 * 2. Ép mở DuyTV toàn màn hình 16:9 (WINDOWING_MODE_FULLSCREEN) trên màn hình ngoài (extDisplayId)
 *    để triệt tiêu hoàn toàn viền đen 22:9 ngay cả trên Z Flip5 bị cắt Samsung DeX.
 * 3. Tự kích hoạt LAN Server (:8888) + DLNA Renderer để Loa R1 / OpenWrt / Web Remote điều khiển y hệt Shield TV.
 * 4. Giám sát nhiệt độ SoC & điện áp nguồn mod (4.0V–4.2V) theo thời gian thực chống quá nhiệt / sụt áp.
 */
object SuperTvBoxEngine {
    private const val TAG = "SuperTvBoxEngine"
    private const val PREFS = "duytv_super_tvbox_prefs"
    private const val KEY_MANUAL_TVBOX = "manual_super_tvbox_enabled"
    private const val KEY_AUTO_OLED_SHIELD = "auto_oled_blackout_enabled"

    private val hotPlugRegistered = AtomicBoolean(false)

    enum class ThermalLevel(val label: String) {
        NORMAL("Mát mẻ"),
        WARM("Ấm"),
        HOT("Nóng — Cần quạt tản nhiệt"),
        CRITICAL("QUÁ NHIỆT — Tự hạ tải")
    }

    data class BoxHardwareHealth(
        val temperatureC: Float,
        val voltageMv: Int,
        val hasBattery: Boolean,
        val thermalLevel: ThermalLevel,
        val externalDisplayId: Int?
    ) {
        val voltageWarning: String?
            get() = when {
                voltageMv in 1..3699 -> "⚠️ Điện áp nguồn thấp (${voltageMv}mV < 3.7V) — dễ sập nguồn!"
                voltageMv >= 4450 -> "🔥 CẢNH BÁO QUÁ ÁP (${voltageMv}mV) — chỉnh mạch Buck về 4.10V!"
                else -> null
            }

        fun formatSummary(): String {
            val vStr = if (voltageMv > 0) String.format(java.util.Locale.US, "%.2fV", voltageMv / 1000f) else "--"
            val tStr = if (temperatureC > 0f) String.format(java.util.Locale.US, "%.1f°C", temperatureC) else "--"
            val pwrTag = if (hasBattery) "Pin" else "Nguồn Mod AC"
            return "$pwrTag $vStr · $tStr (${thermalLevel.label})"
        }
    }

    fun isManualSuperTvBoxEnabled(context: Context): Boolean {
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_MANUAL_TVBOX, false)
        } catch (_: Exception) {
            false
        }
    }

    fun setManualSuperTvBoxEnabled(context: Context, enabled: Boolean) {
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_MANUAL_TVBOX, enabled).apply()
            if (enabled) {
                ensureTvBoxServersRunning(context)
            }
        } catch (_: Exception) {}
    }

    fun isAutoOledShieldEnabled(context: Context): Boolean {
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_OLED_SHIELD, true)
        } catch (_: Exception) {
            true
        }
    }

    fun setAutoOledShieldEnabled(context: Context, enabled: Boolean) {
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_AUTO_OLED_SHIELD, enabled).apply()
        } catch (_: Exception) {}
    }

    /**
     * Tìm ID màn hình ngoài (USB-C DisplayPort / HDMI) nếu đang kết nối.
     * Trả về null nếu chỉ có màn hình nội bộ (Display.DEFAULT_DISPLAY).
     */
    fun findExternalHdmiDisplayId(context: Context): Int? {
        return try {
            val dm = context.applicationContext.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                ?: return null
            val pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            pres.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY && it.state != Display.STATE_OFF }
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

    /**
     * Trả về true nếu người dùng đã bật chế độ Siêu TV Box HOẶC đang cắm dây xuất màn hình HDMI ngoài.
     */
    fun isSuperTvBoxActive(context: Context): Boolean {
        return isManualSuperTvBoxEnabled(context) || findExternalHdmiDisplayId(context) != null
    }

    fun ensureTvBoxServersRunning(context: Context) {
        val appCtx = context.applicationContext
        try {
            LanCommandReceiver.start(appCtx)
            LanMediaServer.start(appCtx)
            DlnaMediaRenderer.start(appCtx)
            Log.i(TAG, "Super TV Box LAN/DLNA servers started (port 8888 active)")
        } catch (e: Exception) {
            Log.w(TAG, "ensureTvBoxServersRunning failed: ${e.message}")
        }
    }

    /**
     * Đẩy MainActivity thẳng lên màn hình TV HDMI ngoài ở chế độ Fullscreen 16:9 (WINDOWING_MODE_FULLSCREEN = 1)
     * và tùy chọn mở màn đen bảo vệ OLED (#000000) trên màn hình điện thoại (Display 0).
     */
    fun launchFullscreenOnExternalDisplay(
        context: Context,
        openOledBlackoutOnPhone: Boolean = isAutoOledShieldEnabled(context)
    ): Boolean {
        val extId = findExternalHdmiDisplayId(context) ?: return false
        return try {
            ensureTvBoxServersRunning(context)
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                options.setLaunchDisplayId(extId)
            }
            // Ép WINDOWING_MODE_FULLSCREEN (1) để Samsung One UI Desktop Mode không mở cửa sổ freeform nhỏ
            try {
                val m = ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                m.invoke(options, 1)
            } catch (_: Exception) {}

            val tvIntent = Intent(context.applicationContext, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra("launched_on_external_hdmi", true)
            }
            context.applicationContext.startActivity(tvIntent, options.toBundle())

            if (openOledBlackoutOnPhone) {
                Handler(Looper.getMainLooper()).postDelayed({
                    openOledBlackoutShield(context)
                }, 450L)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "launchFullscreenOnExternalDisplay failed: ${e.message}")
            false
        }
    }

    fun openOledBlackoutShield(context: Context) {
        try {
            val options = ActivityOptions.makeBasic()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                options.setLaunchDisplayId(Display.DEFAULT_DISPLAY)
            }
            val blackoutIntent = Intent(context.applicationContext, OledBlackoutActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            context.applicationContext.startActivity(blackoutIntent, options.toBundle())
        } catch (e: Exception) {
            Log.w(TAG, "openOledBlackoutShield skipped: ${e.message}")
        }
    }

    fun registerHotPlugListener(context: Context) {
        if (!hotPlugRegistered.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        try {
            val dm = appCtx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return
            dm.registerDisplayListener(object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) {
                    if (displayId != Display.DEFAULT_DISPLAY) {
                        Log.i(TAG, "External HDMI display detected (id=$displayId) -> activating Super TV Box")
                        ensureTvBoxServersRunning(appCtx)
                        if (isManualSuperTvBoxEnabled(appCtx)) {
                            launchFullscreenOnExternalDisplay(appCtx)
                        }
                    }
                }
                override fun onDisplayRemoved(displayId: Int) {
                    Log.i(TAG, "External HDMI display removed (id=$displayId)")
                }
                override fun onDisplayChanged(displayId: Int) {}
            }, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            Log.w(TAG, "registerHotPlugListener skipped: ${e.message}")
        }
    }

    fun classifyThermalLevel(tempC: Float, androidThermalStatus: Int): ThermalLevel {
        return when {
            androidThermalStatus >= PowerManager.THERMAL_STATUS_CRITICAL || tempC >= 48f -> ThermalLevel.CRITICAL
            androidThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE || tempC >= 43f -> ThermalLevel.HOT
            androidThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE || tempC >= 38f -> ThermalLevel.WARM
            else -> ThermalLevel.NORMAL
        }
    }

    fun readHardwareHealth(context: Context): BoxHardwareHealth {
        var tempC = 0f
        var voltageMv = 0
        var hasBattery = true
        try {
            val bIntent = context.applicationContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (bIntent != null) {
                val rawT = bIntent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
                if (rawT > 0) tempC = rawT / 10f
                voltageMv = bIntent.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
                hasBattery = bIntent.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)
            }
        } catch (_: Exception) {}

        var status = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                status = pm?.currentThermalStatus ?: 0
            } catch (_: Exception) {}
        }
        return BoxHardwareHealth(
            temperatureC = tempC,
            voltageMv = voltageMv,
            hasBattery = hasBattery,
            thermalLevel = classifyThermalLevel(tempC, status),
            externalDisplayId = findExternalHdmiDisplayId(context)
        )
    }
}
