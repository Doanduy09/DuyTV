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
}
