package com.duytv.app.util

import com.duytv.app.data.FootballMatchGroup
import com.duytv.app.data.MatchStreamItem
import com.duytv.app.data.MovieRepository
import com.duytv.app.data.TvChannel
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class V211ComprehensiveAuditRegressionTest {

    private val channels = MovieRepository.getVerifiedOfficialChannels()

    @Test
    fun `lan server CSRF blocks fc-evil domains and allows IPv6 mapped LAN`() {
        assertFalse(LanMediaServer.isAllowedLanOrigin("http://fc-evil.com"))
        assertFalse(LanMediaServer.isAllowedLanOrigin("https://fd-attacker.net:8888"))
        assertFalse(LanMediaServer.isAllowedLanOrigin("http://192.168.1.1.evil.com"))
        assertFalse(LanMediaServer.isAllowedLanOrigin("http://172.32.0.1:8888"))
        assertTrue(LanMediaServer.isAllowedLanOrigin("http://192.168.1.50:8888"))
        assertTrue(LanMediaServer.isAllowedLanOrigin("http://10.0.0.5:8888"))
        assertTrue(LanMediaServer.isAllowedLanOrigin("http://172.16.5.4:8888"))
        assertTrue(LanMediaServer.isAllowedLanOrigin("http://[::1]:8888"))
        assertTrue(LanMediaServer.isAllowedLanOrigin("http://[::ffff:192.168.1.12]:8888"))
        assertTrue(LanMediaServer.isAllowedLanOrigin(null))
    }

    @Test
    fun `lan cast url validator blocks dangerous schemes`() {
        assertFalse(LanMediaServer.isSafeCastMediaUrl("javascript:alert(1)"))
        assertFalse(LanMediaServer.isSafeCastMediaUrl("file:///data/local/tmp/x"))
        assertFalse(LanMediaServer.isSafeCastMediaUrl("ftp://192.168.1.2/a.mp4"))
        assertFalse(LanMediaServer.isSafeCastMediaUrl("   "))
        assertTrue(LanMediaServer.isSafeCastMediaUrl("http://192.168.1.20:8888/media/cast.mp4"))
        assertTrue(LanMediaServer.isSafeCastMediaUrl("https://cdn.example.com/live.m3u8"))
    }

    @Test
    fun `upnp xml extractor matches exact tag without matching prefix tag`() {
        val soap = """
            <s:Envelope>
              <u:SetAVTransportURI>
                <CurrentURIMetaData>&lt;DIDL-Lite/&gt;</CurrentURIMetaData>
                <CurrentURI>http://192.168.1.20:8888/video.mp4</CurrentURI>
              </u:SetAVTransportURI>
            </s:Envelope>
        """.trimIndent()
        assertEquals(
            "http://192.168.1.20:8888/video.mp4",
            LanMediaServer.extractXmlTag(soap, "CurrentURI")
        )
    }

    @Test
    fun `lunar calendar handles 2025 leap year and 2026 Tet accurately`() {
        // 2025 has a leap 6th month: Oct 6 2025 is Mid-Autumn Festival (15/8 lunar)
        val (day2025, month2025) = SeasonalThemeHelper.solarToLunar(6, 10, 2025)
        assertEquals(15, day2025)
        assertEquals(8, month2025)

        // Feb 17 2026 is Lunar New Year (1/1 lunar)
        val (day2026, month2026) = SeasonalThemeHelper.solarToLunar(17, 2, 2026)
        assertEquals(1, day2026)
        assertEquals(1, month2026)
    }

    @Test
    fun `vietnamese lunar answer uses mung for days 1 to 10 and ngay for days above 10`() {
        val vnTz = TimeZone.getTimeZone("GMT+7")
        val tet2026 = Calendar.getInstance(vnTz).apply { set(2026, Calendar.FEBRUARY, 17, 9, 0, 0) }.timeInMillis
        val early = QuickAiAnswerResolver.tryLocalAnswer("hôm nay âm lịch mùng mấy", tet2026)
        assertNotNull(early)
        assertTrue("Expected 'mùng 1' in: $early", early!!.contains("mùng 1"))

        val midAutumn2025 = Calendar.getInstance(vnTz).apply { set(2025, Calendar.OCTOBER, 6, 9, 0, 0) }.timeInMillis
        val mid = QuickAiAnswerResolver.tryLocalAnswer("hôm nay âm lịch ngày mấy", midAutumn2025)
        assertNotNull(mid)
        assertFalse("Must NOT say 'mùng 15' in: $mid", mid!!.contains("mùng 15"))
        assertTrue("Expected 'ngày 15' in: $mid", mid.contains("ngày 15"))
    }

    @Test
    fun `match alert engine detects live HHmm match and excludes finished match`() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("GMT+7")).apply {
            set(Calendar.HOUR_OF_DAY, 20)
            set(Calendar.MINUTE, 30)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = cal.timeInMillis
        val finished = FootballMatchGroup(
            id = "m_done",
            homeTeam = "Team Old A",
            awayTeam = "Team Old B",
            tournament = "Premier League",
            kickoffTime = "16:00",
            streams = listOf(MatchStreamItem("BLV 1", "https://a.example/live.m3u8"))
        )
        val live = FootballMatchGroup(
            id = "m_live",
            homeTeam = "Arsenal",
            awayTeam = "Chelsea",
            tournament = "Premier League",
            kickoffTime = "20:00",
            streams = listOf(MatchStreamItem("BLV 2", "https://b.example/live.m3u8"))
        )
        val alert = MatchAlertEngine.findHotMatchAlert(listOf(finished, live), nowMs)
        assertNotNull(alert)
        assertEquals("m_live", alert!!.match.id)
        assertTrue(alert.badgeText.contains("TRỰC TIẾP"))
    }

    @Test
    fun `voice command parser fixes all NLP collisions found in v211 audit`() {
        // Episode next must NOT be hijacked by NextChannel
        assertEquals(VoiceCommand.NextEpisode, VoiceCommandParser.parse("tập tiếp theo", channels))

        // Sleep timer with "tắt tivi" must NOT trigger immediate POWER
        val sleep1 = VoiceCommandParser.parse("hẹn giờ tắt tivi 30 phút", channels)
        assertTrue("Expected SetSleepTimer(30) but got $sleep1", sleep1 is VoiceCommand.SetSleepTimer && sleep1.minutes == 30)

        val sleep2 = VoiceCommandParser.parse("tắt tivi sau 1 tiếng", channels)
        assertTrue("Expected SetSleepTimer(60) but got $sleep2", sleep2 is VoiceCommand.SetSleepTimer && sleep2.minutes == 60)

        // Seek back & PreviousChannel must NOT be hijacked by SystemAction.BACK
        val back30 = VoiceCommandParser.parse("quay lại 30 giây", channels)
        assertTrue("Expected SeekDelta(-30) but got $back30", back30 is VoiceCommand.SeekDelta && back30.deltaSeconds == -30)
        assertEquals(VoiceCommand.PreviousChannel, VoiceCommandParser.parse("quay lại kênh cũ", channels))
        val backDefault = VoiceCommandParser.parse("lùi lại", channels)
        assertTrue("Expected SeekDelta(-15) but got $backDefault", backDefault is VoiceCommand.SeekDelta && backDefault.deltaSeconds == -15)

        // Quiet complaints "hơi nhỏ" / "hơi bé" must INCREASE volume
        val quiet1 = VoiceCommandParser.parse("âm lượng hơi nhỏ", channels)
        assertTrue("Expected AdjustVolume(isIncrease=true) but got $quiet1", quiet1 is VoiceCommand.AdjustVolume && quiet1.isIncrease)
        val quiet2 = VoiceCommandParser.parse("tiếng hơi bé", channels)
        assertTrue("Expected AdjustVolume(isIncrease=true) but got $quiet2", quiet2 is VoiceCommand.AdjustVolume && quiet2.isIncrease)

        // "tìm Mad Max" must NOT trigger SetVolumePercent(100)
        val madMax = VoiceCommandParser.parse("tìm Mad Max", channels)
        assertTrue("Expected SearchMovie for 'tìm Mad Max' but got $madMax", madMax is VoiceCommand.SearchMovie)

        // "mở phim Cửa Hàng Ánh Sáng" must NOT open Google Play Store
        val storeMovie = VoiceCommandParser.parse("mở phim Cửa Hàng Ánh Sáng", channels)
        assertTrue("Expected OpenMovie but got $storeMovie", storeMovie is VoiceCommand.OpenMovie)

        // "tư vấn bóng đá" must NOT be mangled to "4 vấn bóng đá"
        assertEquals(VoiceCommand.AskFootballAdvisor, VoiceCommandParser.parse("tư vấn bóng đá", channels))

        // Speed commands after Vietnamese number conversion & against seekForward collision
        val halfSpd = VoiceCommandParser.parse("chậm một nửa", channels)
        assertTrue("Expected SetPlaybackSpeed(0.5f) but got $halfSpd", halfSpd is VoiceCommand.SetPlaybackSpeed && halfSpd.speed == 0.5f)
        val fast2x = VoiceCommandParser.parse("phát nhanh 2x", channels)
        assertTrue("Expected SetPlaybackSpeed(2.0f) but got $fast2x", fast2x is VoiceCommand.SetPlaybackSpeed && fast2x.speed == 2.0f)

        // Bare "bài hát cover" searches YouTube instead of hijacking to HTV7, while "cover 7" still resolves HTV7
        val coverMusic = VoiceCommandParser.parse("mở bài hát cover acoustic", channels)
        assertTrue("Expected YouTubeSearch but got $coverMusic", coverMusic is VoiceCommand.YouTubeSearch)
        val htv7 = VoiceCommandParser.parse("em mở bài hát cover 7 cho anh", channels)
        assertTrue(htv7 is VoiceCommand.SwitchChannel && htv7.channel.name.contains("HTV7", ignoreCase = true))

        // THVL5 support
        val withThvl5 = channels + TvChannel(id = "thvl5", name = "THVL5 HD", streamUrl = "https://example.com/thvl5.m3u8")
        val thvl5 = VoiceCommandParser.parse("mở vĩnh long 5", withThvl5)
        assertTrue("Expected THVL5 but got $thvl5", thvl5 is VoiceCommand.SwitchChannel && thvl5.channel.name.startsWith("THVL5"))
    }

    @Test
    fun `gemini voice client tolerates null actions array without NPE`() {
        val raw = """{"action":"chat","tts_reply":"Xin chào","actions":null}"""
        val parsed = GeminiVoiceClient.parseResponseJson(raw)
        assertNotNull(parsed)
        assertEquals("chat", parsed!!.action)
        assertTrue(parsed.actions.isEmpty())
    }

    @Test
    fun `hls adblock preserves ENDLIST on unclosed CUE-OUT and strips single ad master variant`() {
        val unclosedCueOut = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:6.0,
            seg1.ts
            #EXT-X-CUE-OUT:30
            #EXTINF:6.0,
            ad1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val cleaned = HlsAdBlockEngine.sanitizeM3u8Manifest(unclosedCueOut, "https://cdn.example/vod.m3u8")
        assertTrue(cleaned.contains("#EXT-X-ENDLIST"))
        assertTrue(cleaned.contains("seg1.ts"))
        assertFalse(cleaned.contains("ad1.ts"))

        val closedCueOut = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:6.0,
            seg1.ts
            #EXT-X-CUE-OUT:10
            #EXTINF:6.0,
            ad1.ts
            #EXT-X-CUE-IN
            #EXTINF:6.0,
            seg2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val cleanedClosed = HlsAdBlockEngine.sanitizeM3u8Manifest(closedCueOut, "https://cdn.example/vod.m3u8")
        assertTrue(cleanedClosed.contains("#EXT-X-DISCONTINUITY"))
        assertTrue(cleanedClosed.contains("seg2.ts"))
        assertFalse(cleanedClosed.contains("ad1.ts"))

        val masterWithAd = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=4000000,RESOLUTION=1920x1080
            https://ads.8xbet.com/promo.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720
            https://cdn.example.com/clean_720p.m3u8
        """.trimIndent()
        val cleanedMaster = HlsAdBlockEngine.sanitizeM3u8Manifest(masterWithAd, "https://cdn.example/master.m3u8")
        assertFalse(cleanedMaster.contains("8xbet"))
        assertTrue(cleanedMaster.contains("clean_720p.m3u8"))

        // "saba" boundary must not block legitimate film slug "casablanca"
        assertFalse(HlsAdBlockEngine.isAdOrBookmakerUrl("https://cdn.example.com/movies/casablanca/seg01.ts"))
        assertTrue(HlsAdBlockEngine.isAdOrBookmakerUrl("https://cdn.example.com/saba/promo.ts"))
    }

    @Test
    fun `gson deserialized TvChannel handles null backupUrls safely and merge produces unique ids`() {
        val ch = Gson().fromJson("""{"id":"x","name":"VTV1","streamUrl":"https://a/1.m3u8","backupUrls":null}""", TvChannel::class.java)
        assertEquals(listOf("https://a/1.m3u8"), ch.allStreamUrls())

        val merged = MovieRepository.mergeAndDeduplicateChannels(
            listOf(
                TvChannel(id = "chan_0", name = "VTV1 HD", streamUrl = "https://a/vtv1.m3u8"),
                TvChannel(id = "chan_0", name = "HTV7 HD", streamUrl = "https://a/htv7.m3u8"),
                TvChannel(id = "chan_0", name = "THVL1 HD", streamUrl = "https://a/thvl1.m3u8")
            )
        )
        assertEquals(3, merged.size)
        assertEquals(3, merged.map { it.id }.toSet().size)
    }

    @Test
    fun `hardware codec 4k detection requires both width and height thresholds`() {
        val capsWideOnly = HardwareOptimizer.computeCodecCapabilities(
            listOf(HardwareOptimizer.CodecInfoSummary("c2.qti.hevc", "video/hevc", isHardware = true, maxWidth = 3840, maxHeight = 1080))
        )
        assertFalse(capsWideOnly.hasHw4k)

        val capsTrue4k = HardwareOptimizer.computeCodecCapabilities(
            listOf(HardwareOptimizer.CodecInfoSummary("c2.qti.hevc", "video/hevc", isHardware = true, maxWidth = 3840, maxHeight = 2160))
        )
        assertTrue(capsTrue4k.hasHw4k)
    }
}
