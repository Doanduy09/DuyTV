package com.duytv.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Esp32HardwareBridgeTest {

    @Test
    fun ulawDecodeExpandsTo16BitPcmWithExactLength() {
        // 0xFF is zero in ITU-T G.711 u-law, 0x00 is max negative magnitude
        val ulaw = byteArrayOf(0xFF.toByte(), 0x7F.toByte(), 0x80.toByte(), 0x00.toByte())
        val pcm = Esp32HardwareBridge.decodeUlawToPcm16(ulaw)
        assertEquals(8, pcm.size)
        val s0 = (pcm[0].toInt() and 0xFF) or (pcm[1].toInt() shl 8)
        assertEquals(0, s0)
        val sMax = (pcm[4].toInt() and 0xFF) or (pcm[5].toInt() shl 8)
        assertTrue(sMax > 20000)
    }

    @Test
    fun wakeWordAndFollowUpFilterWorksAndBlocksTvChatter() {
        Esp32HardwareBridge.resetStateForTests()
        val t0 = 100_000L
        assertNull(Esp32HardwareBridge.extractExecutableVoiceCommand("quý vị đang xem thời sự hôm nay", t0))
        val cmd1 = Esp32HardwareBridge.extractExecutableVoiceCommand("Lâm ơi mở đài HTV7", t0 + 1000L)
        assertEquals("mở đài HTV7", cmd1)
        // Follow-up window (within 25s)
        val cmd2 = Esp32HardwareBridge.extractExecutableVoiceCommand("tăng âm lượng", t0 + 10_000L)
        assertEquals("tăng âm lượng", cmd2)
        // Channel zap window (within 90s for short channel query)
        val cmd3 = Esp32HardwareBridge.extractExecutableVoiceCommand("VTV3", t0 + 50_000L)
        assertEquals("VTV3", cmd3)
        // Too long chatter during channel zap must be ignored
        assertNull(Esp32HardwareBridge.extractExecutableVoiceCommand("hôm nay trời rất đẹp ở trên kênh VTV3 nhé", t0 + 55_000L))
    }

    @Test
    fun radarPacketParserReads11FieldTelemetry() {
        val pkt = Esp32HardwareBridge.parseRadarPacket("__RADAR__:3c0f02bbd02c:1:185:uart:1:1:4:25:62:74:1")
        assertNotNull(pkt)
        assertEquals("3c0f02bbd02c", pkt!!.mac)
        assertTrue(pkt.presence)
        assertEquals(185, pkt.distCm)
        assertEquals(25, pkt.velCms)
        assertEquals(62, pkt.loiterS)
        assertEquals(74, pkt.walkSpanCm)
        assertEquals(1, pkt.alarmCode)
    }

    @Test
    fun vodPresenceRulePausesVodOnlyAndNeverLiveTv() {
        Esp32HardwareBridge.resetStateForTests()
        val t0 = 1_000_000L
        // Live TV must never pause
        assertEquals(
            Esp32HardwareBridge.VodAction.NONE,
            Esp32HardwareBridge.evaluateVodPresenceRule(true, 60, true, true, false, -1, t0)
        )
        assertEquals(
            Esp32HardwareBridge.VodAction.NONE,
            Esp32HardwareBridge.evaluateVodPresenceRule(true, 60, true, true, false, -1, t0 + 120_000L)
        )
        // VOD pauses after absence threshold
        assertEquals(
            Esp32HardwareBridge.VodAction.NONE,
            Esp32HardwareBridge.evaluateVodPresenceRule(true, 60, true, false, false, -1, t0 + 200_000L)
        )
        assertEquals(
            Esp32HardwareBridge.VodAction.PAUSE,
            Esp32HardwareBridge.evaluateVodPresenceRule(true, 60, true, false, false, -1, t0 + 261_000L)
        )
        // Stepping back into room resumes VOD
        assertEquals(
            Esp32HardwareBridge.VodAction.RESUME,
            Esp32HardwareBridge.evaluateVodPresenceRule(true, 60, false, false, true, 210, t0 + 300_000L)
        )
    }

    @Test
    fun hostHeaderBlocksDnsRebindingAndAllowsLanHosts() {
        assertTrue(LanMediaServer.isValidLanHostHeader(null))
        assertTrue(LanMediaServer.isValidLanHostHeader("192.168.1.218:8888"))
        assertTrue(LanMediaServer.isValidLanHostHeader("localhost:8888"))
        assertTrue(LanMediaServer.isValidLanHostHeader("10.0.0.5:8888"))
        assertFalse(LanMediaServer.isValidLanHostHeader("evil.com:8888"))
        assertFalse(LanMediaServer.isValidLanHostHeader("attacker.example"))
    }

    @Test
    fun nightQuietHoursCover22To06() {
        assertTrue(VoiceTtsFeedback.isQuietNightHour(22))
        assertTrue(VoiceTtsFeedback.isQuietNightHour(2))
        assertTrue(VoiceTtsFeedback.isQuietNightHour(5))
        assertFalse(VoiceTtsFeedback.isQuietNightHour(6))
        assertFalse(VoiceTtsFeedback.isQuietNightHour(14))
        assertFalse(VoiceTtsFeedback.isQuietNightHour(21))
    }
}
