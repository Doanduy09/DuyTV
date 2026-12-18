package com.duytv.duybox.engine

import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.util.Locale

/**
 * Bộ Bảo Vệ Nhiệt Độ & Nguồn Điện Đa Hãng (Universal Thermal & Battery Guard):
 * - Trung thực về mặt kỹ thuật: Android non-root không có API chuẩn ghi Bypass Charging sysfs.
 * - Giám sát nhiệt độ chung cho mọi SoC (Snapdragon, Dimensity, Exynos, Tensor, Kirin) qua PowerManager + Pin.
 * - Cảnh báo quá nhiệt >= 42°C (bảo vệ tuổi thọ pin) & hướng dẫn đúng tính năng bảo vệ sạc theo từng hãng máy.
 */
object UniversalThermalPowerGuard {

    data class PowerGuardReport(
        val brandLabel: String,
        val bypassAdvice: String,
        val isThermalWarning: Boolean,
        val isThermalCritical: Boolean,
        val alertMessage: String?
    )

    fun evaluateBrandPowerAdvice(
        manufacturer: String,
        model: String,
        hasBattery: Boolean,
        tempC: Float,
        voltageMv: Int,
        thermalStatus: Int = 0
    ): PowerGuardReport {
        val m = manufacturer.trim().lowercase(Locale.ROOT)
        val brand = manufacturer.trim().ifBlank { "Android" }.replaceFirstChar { it.uppercase() }

        val advice = when {
            !hasBattery -> "⚡ Nguồn AC Mod trực tiếp (không qua pin) — giám sát ngưỡng 4.10V."
            m.contains("samsung") -> "Samsung: Bật 'Bảo vệ pin (tối đa 80%)' trong Cài đặt Pin hoặc mod nguồn 4.10V khi chạy 24/7."
            m.contains("asus") -> "ASUS ROG: Bật 'Bypass Charging' trong Armoury Crate / Game Genie."
            m.contains("nubia") || model.contains("NX", ignoreCase = true) ->
                "RedMagic: Bật 'Charge Separation' trong Game Space để chạy nguồn trực tiếp."
            m.contains("sony") -> "Sony Xperia: Bật 'H.S. Power Control' trong Game Enhancer."
            m.contains("google") -> "Google Pixel: Bật 'Giới hạn sạc 80%' (Android 15/16) & đặt quạt thổi lưng máy."
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") ->
                "Xiaomi/HyperOS: Bật 'Tối ưu hóa sạc pin (80%)' & đặt máy nơi thoáng khí."
            m.contains("motorola") -> "Motorola Ready For: Bật 'Bảo vệ quá sạc' trong Cài đặt Pin."
            m.contains("huawei") || m.contains("honor") -> "Huawei/Honor: Bật 'Smart Charge Capacity (80%)' khi cắm HDMI lâu dài."
            else -> "$brand: Đặt giới hạn sạc 80% hoặc mod nguồn 4.10V nếu cắm TV 24/7."
        }

        val voltageAlert = DuyBoxHardwareCore.evaluateVoltageAlert(voltageMv)
        val critical = thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE || tempC >= 45f
        val warning = critical || thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE || tempC >= 42f

        val alert = when {
            voltageAlert != null -> voltageAlert
            critical -> String.format(Locale.US, "🔥 QUÁ NHIỆT %.1f°C — bật quạt 100%% hoặc giảm độ sáng/bitrate ngay!", tempC)
            warning && tempC >= 42f -> String.format(Locale.US, "🌡️ Máy ấm %.1f°C (>=42°C) — khuyến nghị bật quạt tản nhiệt & nền đen OLED.", tempC)
            warning -> String.format(Locale.US, "🌡️ SoC đang ấm (Pin %.1f°C) — quạt tản nhiệt tự động đang chạy.", tempC)
            else -> null
        }

        return PowerGuardReport(
            brandLabel = "$brand ${model.trim()}".trim(),
            bypassAdvice = advice,
            isThermalWarning = warning,
            isThermalCritical = critical,
            alertMessage = alert
        )
    }

    fun readUniversalPowerGuard(context: Context): PowerGuardReport {
        val tel = DuyBoxHardwareCore.readTelemetry(context)
        var thermalStatus = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                thermalStatus = pm?.currentThermalStatus ?: 0
            } catch (_: Exception) {}
        }
        return evaluateBrandPowerAdvice(
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
            hasBattery = tel.hasBattery,
            tempC = tel.tempC,
            voltageMv = tel.voltageMv,
            thermalStatus = thermalStatus
        )
    }
}
