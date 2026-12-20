package com.duytv.app

import com.duytv.app.util.SuperTvBoxEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SuperTvBoxV216Test {

    @Test
    fun thermalClassification_detectsAllSafetyBands() {
        assertEquals(SuperTvBoxEngine.ThermalLevel.NORMAL, SuperTvBoxEngine.classifyThermalLevel(33.5f, 0))
        assertEquals(SuperTvBoxEngine.ThermalLevel.WARM, SuperTvBoxEngine.classifyThermalLevel(39.0f, 0))
        assertEquals(SuperTvBoxEngine.ThermalLevel.HOT, SuperTvBoxEngine.classifyThermalLevel(44.2f, 0))
        assertEquals(SuperTvBoxEngine.ThermalLevel.CRITICAL, SuperTvBoxEngine.classifyThermalLevel(49.0f, 0))
    }

    @Test
    fun batteryLessPowerMod_voltageSafetyGuard() {
        val nominal = SuperTvBoxEngine.BoxHardwareHealth(
            temperatureC = 36.0f,
            voltageMv = 4100,
            hasBattery = false,
            thermalLevel = SuperTvBoxEngine.ThermalLevel.NORMAL,
            externalDisplayId = 2
        )
        assertNull(nominal.voltageWarning)
        assertTrue(nominal.formatSummary().contains("Nguồn Mod AC"))
        assertTrue(nominal.formatSummary().contains("4.10V"))

        val brownout = nominal.copy(voltageMv = 3550)
        assertNotNull(brownout.voltageWarning)
        assertTrue(brownout.voltageWarning!!.contains("thấp"))

        val overVolt = nominal.copy(voltageMv = 4600)
        assertNotNull(overVolt.voltageWarning)
        assertTrue(overVolt.voltageWarning!!.contains("QUÁ ÁP"))
    }

    @Test
    fun aiSuperResolution_computesRealUpscaledFboDimensionsAndNoOpAtNativeRes() {
        // 1080p -> 4K UHD (3840x2160) trên Tivi 4K thực tế (SHIELD TV / SHARP 4K)
        assertEquals(
            3840 to 2160,
            com.duytv.app.util.AiSuperResolutionEngine.computeUpscaledOutputSizePure(1920, 1080, 3840, 2160)
        )
        // 1080p -> 2K QHD (2560x1440) trên màn hình 2K
        assertEquals(
            2560 to 1440,
            com.duytv.app.util.AiSuperResolutionEngine.computeUpscaledOutputSizePure(1920, 1080, 2560, 1440)
        )
        // 720p -> 1080p (1920x1080) giữ đúng tỷ lệ 16:9 trên màn hình 2640x1080 (Z Flip5 / Z Flip3)
        assertEquals(
            1920 to 1080,
            com.duytv.app.util.AiSuperResolutionEngine.computeUpscaledOutputSizePure(1280, 720, 2640, 1080)
        )
        // Trần an toàn VRAM 4K (3840x2160) khi gắn Tivi 8K (7680x4320)
        assertEquals(
            3840 to 2160,
            com.duytv.app.util.AiSuperResolutionEngine.computeUpscaledOutputSizePure(1920, 1080, 7680, 4320)
        )
        // Đã đạt 4K gốc trên màn 4K -> passthrough nguyên kích thước 3840x2160 (isNoOp = true)
        assertEquals(
            3840 to 2160,
            com.duytv.app.util.AiSuperResolutionEngine.computeUpscaledOutputSizePure(3840, 2160, 3840, 2160)
        )
    }
}
