package com.duytv.duybox

import com.duytv.duybox.engine.CecAndTvControlBridge
import com.duytv.duybox.engine.DuyAiBrainEngine
import com.duytv.duybox.engine.DuyBoxHardwareCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DuyBoxUltraTest {

    @Test
    fun fanPwmCurve_scalesSafelyWithSnapdragonTemp() {
        assertEquals(20, DuyBoxHardwareCore.computeFanDutyPct(32.0f))
        assertEquals(40, DuyBoxHardwareCore.computeFanDutyPct(37.5f))
        assertEquals(65, DuyBoxHardwareCore.computeFanDutyPct(41.0f))
        assertEquals(85, DuyBoxHardwareCore.computeFanDutyPct(45.0f))
        assertEquals(100, DuyBoxHardwareCore.computeFanDutyPct(48.5f))
    }

    @Test
    fun voltageGuard_protectsModded410VSupply() {
        assertNull(DuyBoxHardwareCore.evaluateVoltageAlert(4100))
        assertNotNull(DuyBoxHardwareCore.evaluateVoltageAlert(3500))
        assertNotNull(DuyBoxHardwareCore.evaluateVoltageAlert(4550))
    }

    @Test
    fun sharpIpControlAndWolPacket_areSpecCompliant() {
        assertEquals("POWR1   \r", CecAndTvControlBridge.buildSharpIpCommand("POWR", "1"))
        assertEquals("VOLM25  \r", CecAndTvControlBridge.buildSharpIpCommand("VOLM", "25"))

        val wol = CecAndTvControlBridge.buildWolMagicPacket("AA:BB:CC:DD:EE:FF")
        assertNotNull(wol)
        assertEquals(102, wol!!.size)
        assertEquals(0xFF.toByte(), wol[0])
        assertEquals(0xAA.toByte(), wol[6])
        assertEquals(0xFF.toByte(), wol[101])
    }

    @Test
    fun duyAiBrain_routesWakeWordMemoryCecAndDuyTv() {
        assertTrue(DuyAiBrainEngine.containsWakeWord("Lâm ơi mở VTV3"))
        assertEquals("mở VTV3", DuyAiBrainEngine.stripWakeWord("Lâm ơi, mở VTV3"))

        val powerOff = DuyAiBrainEngine.classifyIntent("Lâm ơi tắt tivi")
        assertTrue(powerOff is DuyAiBrainEngine.AiDispatchResult.TvPower && !powerOff.turnOn)

        val saved = DuyAiBrainEngine.classifyIntent("Lâm ơi nhắc anh 8 giờ xem đá banh")
        assertTrue(saved is DuyAiBrainEngine.AiDispatchResult.MemorySaved && saved.reply.contains("8 giờ"))

        val memJson = DuyAiBrainEngine.serializeMemoriesJson(
            listOf(DuyAiBrainEngine.FamilyMemoryItem(1L, "Xem C1 2h sáng", "07:30 18/12"))
        )
        val parsed = DuyAiBrainEngine.parseMemoriesJson(memJson)
        assertEquals(1, parsed.size)
        assertEquals("Xem C1 2h sáng", parsed[0].text)
    }

    @Test
    fun usbTetheringParserAndToggleCommand_preservePlugInDefault() {
        assertTrue(DuyBoxHardwareCore.isRndisInUsbConfig("rndis,adb"))
        assertTrue(!DuyBoxHardwareCore.isRndisInUsbConfig("mtp,conn_gadget,adb"))
        assertTrue(!DuyBoxHardwareCore.isRndisInUsbConfig(""))

        val offCmd = DuyBoxHardwareCore.buildUsbTetherToggleCommand(enable = false, keepAutoShareOnPlug = true)
        assertTrue(offCmd.contains("setScreenUnlockedFunctions rndis"))
        assertTrue(offCmd.contains("setFunctions mtp"))

        val onCmd = DuyBoxHardwareCore.buildUsbTetherToggleCommand(enable = true, keepAutoShareOnPlug = true)
        assertTrue(onCmd.contains("setFunctions rndis"))
    }
}
