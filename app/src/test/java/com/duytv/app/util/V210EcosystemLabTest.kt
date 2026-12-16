package com.duytv.app.util

import com.duytv.app.data.FootballMatchGroup
import com.duytv.app.data.MatchStreamItem
import com.duytv.app.data.TvChannel
import com.duytv.app.service.HybridVoiceVad
import com.duytv.app.service.VoiceTriggerArbitrator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sin

class V210EcosystemLabTest {

    @Test
    fun `lab test VoiceTriggerArbitrator prevents double-mic launch between VoiceInteractionSession and Accessibility`() {
        VoiceTriggerArbitrator.resetForTest()
        val t0 = 10_000L
        assertTrue(VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.VOICE_INTERACTION_SESSION, t0))
        assertEquals(VoiceTriggerArbitrator.Source.VOICE_INTERACTION_SESSION, VoiceTriggerArbitrator.lastTriggerSource)

        // Accessibility key or Katniss overlay arriving within 350ms MUST be blocked
        assertFalse(VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.ACCESSIBILITY_KEY, t0 + 50L))
        assertFalse(VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.GOOGLE_OVERLAY_INTERCEPT, t0 + 349L))

        // After 350ms window, next trigger is allowed
        assertTrue(VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.ACCESSIBILITY_KEY, t0 + 360L))
        assertEquals(VoiceTriggerArbitrator.Source.ACCESSIBILITY_KEY, VoiceTriggerArbitrator.lastTriggerSource)
    }

    @Test
    fun `lab test HybridVoiceVad accurately distinguishes silence vs voice and enforces silence stop`() {
        val silence = ShortArray(1600) { 0 }
        assertEquals(0.0, HybridVoiceVad.computeRmsDb(silence, silence.size), 0.01)

        val speech = ShortArray(1600) { i -> (sin(i * 0.2) * 12000.0).toInt().toShort() }
        val speechDb = HybridVoiceVad.computeRmsDb(speech, speech.size)
        assertTrue("Expected > 50dB speech energy, got $speechDb", speechDb > 50.0)

        assertFalse(HybridVoiceVad.shouldStopOnSilence(hasDetectedSpeech = false, elapsedSinceLastSpeechMs = 2000L, totalElapsedMs = 3000L))
        assertFalse(HybridVoiceVad.shouldStopOnSilence(hasDetectedSpeech = true, elapsedSinceLastSpeechMs = 800L, totalElapsedMs = 2500L))
        assertTrue(HybridVoiceVad.shouldStopOnSilence(hasDetectedSpeech = true, elapsedSinceLastSpeechMs = 1250L, totalElapsedMs = 3000L))
        assertTrue(HybridVoiceVad.shouldStopOnSilence(hasDetectedSpeech = false, elapsedSinceLastSpeechMs = 0L, totalElapsedMs = 7000L))
    }

    @Test
    fun `lab test LanCommandReceiver wake policy keeps sleeping TV dark on diag and playback queries`() {
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload("playback_state", ""))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload("system_diag", ""))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload("private_listen_toggle", ""))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload("ping", ""))
        assertTrue(LanCommandReceiver.shouldWakeScreenForPayload("handoff_play", ""))
    }

    @Test
    fun `lab test MatchAlertEngine prioritizes Vietnam and live European matches cleanly`() {
        assertNull(MatchAlertEngine.findHotMatchAlert(emptyList()))
        val noStream = FootballMatchGroup("m0", "Việt Nam", "Thái Lan", "LIVE", "AFF Cup", streams = emptyList())
        assertNull(MatchAlertEngine.findHotMatchAlert(listOf(noStream)))

        val epl = FootballMatchGroup(
            "m1", "Arsenal", "Chelsea", "LIVE", "Premier League",
            streams = listOf(MatchStreamItem("S1", "BLV 1", "https://example.com/1.m3u8"))
        )
        val vn = FootballMatchGroup(
            "m2", "Việt Nam", "Indonesia", "19:30", "AFF Cup",
            streams = listOf(MatchStreamItem("S1", "BLV 1", "https://example.com/2.m3u8"))
        )
        val alert = MatchAlertEngine.findHotMatchAlert(listOf(epl, vn))
        assertNotNull(alert)
        assertEquals("m2", alert!!.match.id)
        assertTrue(alert.headline.contains("Việt Nam"))
    }

    @Test
    fun `lab test SeniorModeManager selects 6 familiar family channels in order`() {
        val pool = listOf(
            TvChannel(id = "c1", name = "Kênh Lạ 1", streamUrl = "https://a/1.m3u8"),
            TvChannel(id = "c2", name = "HTV7 HD", streamUrl = "https://a/2.m3u8"),
            TvChannel(id = "c3", name = "SCTV9 HD", streamUrl = "https://a/3.m3u8"),
            TvChannel(id = "c4", name = "VTV1 HD", streamUrl = "https://a/4.m3u8"),
            TvChannel(id = "c5", name = "THVL1 HD", streamUrl = "https://a/5.m3u8"),
            TvChannel(id = "c6", name = "SCTV Phim Tổng Hợp HD", streamUrl = "https://a/6.m3u8"),
            TvChannel(id = "c7", name = "VTV3 HD", streamUrl = "https://a/7.m3u8"),
            TvChannel(id = "c8", name = "Kênh Lạ 2", streamUrl = "https://a/8.m3u8")
        )
        val picked = SeniorModeManager.selectSeniorChannels(pool, limit = 6)
        assertEquals(6, picked.size)
        assertEquals("VTV1 HD", picked[0].name)
        assertEquals("VTV3 HD", picked[1].name)
        assertEquals("SCTV Phim Tổng Hợp HD", picked[2].name)
        assertEquals("SCTV9 HD", picked[3].name)
        assertEquals("HTV7 HD", picked[4].name)
        assertEquals("THVL1 HD", picked[5].name)
    }

    @Test
    fun `lab test QuickAiAnswerResolver answers time and lunar date instantly without hijacking movie search`() {
        val fixedNow = 1797435000000L
        val timeAns = QuickAiAnswerResolver.tryLocalAnswer("bây giờ là mấy giờ rồi", fixedNow)
        assertNotNull(timeAns)
        assertTrue(timeAns!!.contains(":"))

        val lunarAns = QuickAiAnswerResolver.tryLocalAnswer("hôm nay mùng mấy âm lịch", fixedNow)
        assertNotNull(lunarAns)
        assertTrue(lunarAns!!.contains("Âm lịch"))

        val dateAns = QuickAiAnswerResolver.tryLocalAnswer("hôm nay ngày mấy", fixedNow)
        assertNotNull(dateAns)
        assertTrue(dateAns!!.contains("Âm lịch"))

        assertNull(QuickAiAnswerResolver.tryLocalAnswer("mở phim kiếm hiệp mới nhất", fixedNow))
        assertNull(QuickAiAnswerResolver.tryLocalAnswer("mở kênh sctv 9", fixedNow))
    }

    @Test
    fun `lab test SharedHttpClients includes TLS 1_2 and 1_3 ConnectionSpecs for Android 7_1 compatibility`() {
        val specs = SharedHttpClients.buildConnectionSpecs()
        assertEquals(3, specs.size)
        assertTrue(specs[0].isTls)
        assertTrue(specs[1].isTls)
        assertFalse(specs[2].isTls)
    }

    @Test
    fun `lab test real TCP loopback Continuity Handoff, Pull-to-Phone, Private Listening and Default Assistant info`() = runBlocking {
        val running = AtomicBoolean(true)
        val received = CopyOnWriteArrayList<String>()
        var tvMuted = false
        var activeTitle = "Tân Ỷ Thiên Đồ Long Ký"
        var activeStream = "https://cdn.example.com/movie/ep5.m3u8"
        var activePosMs = 1_542_000L

        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 200 }
        val port = server.localPort

        val worker = Thread {
            while (running.get()) {
                try {
                    server.accept().use { sock ->
                        sock.soTimeout = 800
                        val line = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).readLine().orEmpty()
                        received.add(line)
                        val out = OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8)
                        when {
                            line.contains("\"action\":\"info\"") -> {
                                out.write("""{"status":"ok","app":"DuyTV","version":"2.10.0","id":"tv_lab","name":"TV Phòng Khách","device_type":"SMART_TV","ip":"127.0.0.1","port":$port,"default_assistant":true}""" + "\n")
                            }
                            line.contains("\"action\":\"handoff_play\"") -> {
                                Regex("\"title\":\"([^\"]+)\"").find(line)?.let { activeTitle = it.groupValues[1] }
                                Regex("\"stream_url\":\"([^\"]+)\"").find(line)?.let { activeStream = it.groupValues[1] }
                                Regex("\"position_ms\":(\\d+)").find(line)?.let { activePosMs = it.groupValues[1].toLong() }
                                out.write("""{"status":"ok","action":"handoff_play","title":"$activeTitle","position_ms":$activePosMs}""" + "\n")
                            }
                            line.contains("\"action\":\"playback_state\"") -> {
                                out.write("""{"status":"ok","is_playing":true,"slug":"phim-kiem-hiep","title":"$activeTitle","episode":"Tập 5","stream_url":"$activeStream","poster_url":"","is_live":false,"position_ms":$activePosMs,"duration_ms":2700000}""" + "\n")
                            }
                            line.contains("\"action\":\"private_listen_toggle\"") -> {
                                tvMuted = line.contains("\"enable\":true")
                                out.write("""{"status":"ok","action":"private_listen_toggle","tv_muted":$tvMuted,"is_playing":true,"slug":"live_sctv9","title":"SCTV9 HD","episode":"TRỰC TIẾP","stream_url":"https://live.example.com/sctv9.m3u8","poster_url":"","is_live":true,"position_ms":0,"duration_ms":0}""" + "\n")
                            }
                            else -> out.write("""{"status":"ok"}""" + "\n")
                        }
                        out.flush()
                    }
                } catch (_: Exception) {}
            }
        }.apply { start() }

        try {
            // 1. Verify Default Assistant flag reported over TCP info
            val info = TvCompanionClient.queryDeviceInfo("127.0.0.1", port)
            assertNotNull(info)
            assertTrue(info!!.isDefaultAssistant)
            assertEquals("2.10.0", info.version)

            // 2. Phone -> TV Continuity Handoff at exact millisecond
            val pushed = TvCompanionClient.sendHandoffPlay(
                ip = "127.0.0.1",
                slug = "conan-movie-27",
                title = "Thám Tử Lừng Danh Conan",
                episode = "Tập 12",
                streamUrl = "https://cdn.example.com/conan/ep12.m3u8",
                positionMs = 987_654L,
                port = port
            )
            assertTrue(pushed)

            // 3. TV -> Phone Pull Playback State verifies exact synced position & URL
            val pulled = TvCompanionClient.fetchTvPlaybackState("127.0.0.1", port)
            assertNotNull(pulled)
            assertEquals("Thám Tử Lừng Danh Conan", pulled!!.title)
            assertEquals("https://cdn.example.com/conan/ep12.m3u8", pulled.streamUrl)
            assertEquals(987_654L, pulled.positionMs)

            // 4. Private Listening mutes TV & returns live audio stream for Phone headphones, then unmutes cleanly
            val privOn = TvCompanionClient.toggleTvPrivateListening("127.0.0.1", enable = true, port = port)
            assertNotNull(privOn)
            assertTrue(tvMuted)
            assertEquals("SCTV9 HD", privOn!!.title)

            val privOff = TvCompanionClient.toggleTvPrivateListening("127.0.0.1", enable = false, port = port)
            assertNotNull(privOff)
            assertFalse(tvMuted)
        } finally {
            running.set(false)
            try { server.close() } catch (_: Exception) {}
            worker.join(800)
        }
    }
}
