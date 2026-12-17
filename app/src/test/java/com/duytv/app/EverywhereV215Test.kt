package com.duytv.app

import com.duytv.app.data.UniversalSourceEngine
import com.duytv.app.util.DirectMicVoiceFallback
import com.duytv.app.util.HardwareOptimizer
import com.duytv.app.util.PlaybackProEngine
import com.duytv.app.util.SocFamily
import com.google.gson.stream.JsonReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class EverywhereV215Test {

    @Test
    fun socQuirkProfile_gatesSharpAndroid8LowRamCorrectly() {
        val q = HardwareOptimizer.computeSocQuirkProfile(
            socFamily = SocFamily.MEDIATEK,
            totalRamMb = 1902L,
            sdkInt = 26,
            displaySupportsDv = false,
            isNoGms = false
        )
        assertEquals(1, q.maxConcurrentHardwareDecoders)
        assertFalse(q.allowTunneledPlaybackOptIn)
        assertFalse(q.supportsTimeshiftBuffer)
        assertTrue(q.requiresDolbyVisionHdr10Fallback)
        assertEquals(400L, q.afrSwitchDelayMs)
    }

    @Test
    fun socQuirkProfile_optimizesNvidiaShieldTegra() {
        val q = HardwareOptimizer.computeSocQuirkProfile(
            socFamily = SocFamily.NVIDIA,
            totalRamMb = 2946L,
            sdkInt = 30,
            displaySupportsDv = true,
            isNoGms = false
        )
        assertTrue(q.preferSurfaceViewForAiUpscaling)
        assertEquals(2, q.maxConcurrentHardwareDecoders)
        assertTrue(q.allowTunneledPlaybackOptIn)
        assertTrue(q.supportsTimeshiftBuffer)
        assertFalse(q.requiresDolbyVisionHdr10Fallback)
        assertEquals(400L, q.afrSwitchDelayMs)
    }

    @Test
    fun socQuirkProfile_unlocks4xMultiviewOnXiaomiPad7ProAndFlagsNoGms() {
        val q = HardwareOptimizer.computeSocQuirkProfile(
            socFamily = SocFamily.QUALCOMM,
            totalRamMb = 7533L,
            sdkInt = 36,
            displaySupportsDv = true,
            isNoGms = true
        )
        assertEquals(4, q.maxConcurrentHardwareDecoders)
        assertEquals(250L, q.afrSwitchDelayMs)
        assertTrue(q.supportsTimeshiftBuffer)
        assertTrue(q.isNoGmsLikely)
    }

    @Test
    fun socQuirkProfile_protectsRockchipAndAmlogicDecoders() {
        val rk = HardwareOptimizer.computeSocQuirkProfile(SocFamily.ROCKCHIP, 4096L, 30, false, false)
        assertEquals(1, rk.maxConcurrentHardwareDecoders)
        assertTrue(rk.flushRequiresDecoderRecreate)
        assertTrue(rk.requiresDolbyVisionHdr10Fallback)

        val aml = HardwareOptimizer.computeSocQuirkProfile(SocFamily.AMLOGIC, 4096L, 30, false, false)
        assertEquals(2, aml.maxConcurrentHardwareDecoders)
        assertTrue(aml.flushRequiresDecoderRecreate)
        assertTrue(aml.allowTunneledPlaybackOptIn)
    }

    @Test
    fun directMicWavHeader_isValidRiffWave() {
        val pcm = ByteArray(320) { (it % 127).toByte() }
        val wav = DirectMicVoiceFallback.wrapPcmAsWav(pcm, 16000, 1, 16)
        assertEquals(364, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }

    @Test
    fun subtitleShift_shiftsPositiveAndClampsNegativeAtZero() {
        val srt = "1\n00:00:01,500 --> 00:00:03,000\nXin chào DuyTV\n"
        val plus = PlaybackProEngine.shiftSubtitleTimestamps(srt, 1500L)
        assertTrue(plus.contains("00:00:03,000 --> 00:00:04,500"))

        val minus = PlaybackProEngine.shiftSubtitleTimestamps(srt, -5000L)
        assertTrue(minus.contains("00:00:00,000 --> 00:00:00,200"))
    }

    @Test
    fun catchupUrlRewriter_handlesTemplateAndQueryAppend() {
        val templ = "https://tv.example.com/vtv1/index.m3u8?utc={utc}&lutc={lutc}"
        assertEquals(
            "https://tv.example.com/vtv1/index.m3u8?utc=1700000000&lutc=1700003600",
            PlaybackProEngine.rewriteCatchupUrl(templ, 1700000000L, 3600L, 1700003600L)
        )
        val plain = "https://tv.example.com/vtv1.m3u8?token=abc"
        assertEquals(
            "https://tv.example.com/vtv1.m3u8?token=abc&utc=1700000000&lutc=1700003600",
            PlaybackProEngine.rewriteCatchupUrl(plain, 1700000000L, 3600L, 1700003600L)
        )
    }

    @Test
    fun kidsFilter_blocksAdultAndAllowsFamily() {
        assertFalse(PlaybackProEngine.isTitleSafeForKids("Phim Kinh Dị 18+", "Horror"))
        assertTrue(PlaybackProEngine.isTitleSafeForKids("VTV1 HD", "Tin Tức"))
        assertTrue(PlaybackProEngine.isTitleSafeForKids("Doraemon Tập 12", "Hoạt Hình"))
    }

    @Test
    fun universalSourceEngine_parsesXtreamStreamingAndSrtCues() {
        val json = """{"stream_id":105,"name":"VTV1 HD","stream_icon":"https://cdn.example/vtv1.png","category_id":1}"""
        val reader = JsonReader(StringReader(json))
        val ch = UniversalSourceEngine.parseSingleXtreamChannel(reader, "http://iptv.local:8080", "duy", "pass")
        assertNotNull(ch)
        assertEquals("VTV1 HD", ch!!.name)
        assertEquals("http://iptv.local:8080/live/duy/pass/105.m3u8", ch.streamUrl)
        assertEquals("http://iptv.local:8080/live/duy/pass/105.ts", ch.backupUrls.first())

        val cues = UniversalSourceEngine.parseSrtCues(
            "1\n00:00:01,000 --> 00:00:02,500\nHello world\n\n2\n00:00:03,000 --> 00:00:05,000\nLine A\nLine B\n"
        )
        assertEquals(2, cues.size)
        assertEquals("Line A Line B", cues[1].text)
    }
}
