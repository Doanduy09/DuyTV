package com.duytv.app.data

import org.junit.Assert.*
import org.junit.Test

class PlaybackRegressionTest {
    private fun vietnam(hour: Int, minute: Int) = ((hour - 7) * 60 + minute) * 60_000L

    @Test fun shortSlot() {
        assertEquals("Thể Thao 24/7 & Dự Báo Thời Tiết", EpgManager.getNextProgram("VTV1 HD", vietnam(18, 10)))
    }

    @Test fun longSlot() {
        assertEquals("Thời Sự 12h & Tiêu Điểm", EpgManager.getNextProgram("VTV 1", vietnam(8, 30)))
    }

    @Test fun boundary() {
        assertEquals("Thời Sự 19h (Trực Tiếp)", EpgManager.getCurrentProgram("VTV1", vietnam(19, 0)))
    }

    @Test fun overnight() {
        for (hour in listOf(23, 0, 4)) {
            assertEquals("Chào Buổi Sáng", EpgManager.getNextProgram("VTV1", vietnam(hour, 59)))
        }
    }

    @Test fun unknownChannel() {
        for (name in listOf("VTV10", "VTV9", "HTV2", "THVL2", "ABC")) {
            assertEquals(EpgManager.UNKNOWN, EpgManager.getCurrentProgram(name))
        }
    }

    @Test fun dynamicTitleHasNoEndTime() {
        EpgManager.updateDynamicEpg("Test TV", "Tin mới")
        assertEquals("Tin mới", EpgManager.getCurrentProgram("test tv"))
        assertEquals(EpgManager.UNKNOWN, EpgManager.getNextProgram("test tv"))
    }

    @Test fun episodeNumbers() {
        assertEquals(5, EpisodeLabel.parse("Tap 05 - Vietsub")?.number)
        assertEquals(3, EpisodeLabel.parse("S02E03")?.number)
        assertEquals(12, EpisodeLabel.parse("12/24")?.number)
        assertTrue(EpisodeLabel.hasNewer("Phần 2 - Tập 14", "Phần 2 - Tập 15"))
    }

    @Test fun seasonChange() {
        assertTrue(EpisodeLabel.hasNewer("S01E20", "S02E01"))
        assertFalse(EpisodeLabel.hasNewer("S02E01", "S01E20"))
        assertFalse(EpisodeLabel.hasNewer("Tập 12", "Tập 12"))
    }

    @Test fun ignoreQuality() {
        for (label in listOf("1080p", "Full HD", "Phần 2", "4K", null)) assertNull(EpisodeLabel.parse(label))
    }

    @Test fun urlCase() {
        assertEquals("https://tv.test/Ab?x=Y", StreamPolicy.key(" HTTPS://TV.TEST/Ab?x=Y "))
        assertNotEquals(StreamPolicy.key("https://tv.test/A"), StreamPolicy.key("https://tv.test/a"))
    }

    @Test fun transientResponses() {
        for (code in listOf(null, 403, 408, 429, 500, 503)) assertFalse(StreamPolicy.isMissing(code))
        for (code in listOf(404, 410)) assertTrue(StreamPolicy.isMissing(code))
    }

    @Test fun boundedCooldown() {
        assertEquals(60_000L, StreamPolicy.cooldownMs(1, false))
        assertEquals(300_000L, StreamPolicy.cooldownMs(10, false))
        assertEquals(900_000L, StreamPolicy.cooldownMs(10, true))
    }

    @Test fun avoidBounceBetweenServers() {
        val attempts = StreamAttempts()
        attempts.failed(0, "1", "A")
        assertTrue(attempts.canTry("B"))
        attempts.failed(0, "1", "B")
        assertFalse(attempts.canTry("A"))
        attempts.failed(0, "2", "B")
        assertTrue(attempts.canTry("A"))
    }

    @Test fun retriesStopAndReset() {
        val attempts = StreamAttempts()
        for (wait in listOf(2500L, 4000L, 6000L, 8000L, 10000L)) {
            attempts.failed(1, "", "A")
            assertEquals(wait, attempts.nextDelay())
            attempts.beginRound()
            assertTrue(attempts.canTry("A"))
        }
        attempts.failed(1, "", "A")
        assertNull(attempts.nextDelay())
        attempts.failed(2, "", "A")
        assertEquals(2500L, attempts.nextDelay())
        attempts.reset()
        assertTrue(attempts.canTry("A"))
        assertEquals(2500L, attempts.nextDelay())
    }

    @Test fun dynamicOriginRefererAndCleanOfficialChannels() {
        assertEquals(
            "https://xoiche3.live/",
            MovieRepository.resolveOriginReferer("https://xoiche3.live/api/matches/?status=live")
        )
        assertEquals(
            "https://khoga1.live/",
            MovieRepository.resolveOriginReferer("https://khoga1.live/api/matches/?has_commentator=true")
        )
        val channels = MovieRepository.getVerifiedOfficialChannels()
        assertTrue(channels.isNotEmpty())
        assertTrue(channels.none { it.allStreamUrls().any { u -> u.contains("freem3u.xyz", ignoreCase = true) } })
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("https://bugsfreeweb.github.io/LiveTVCollector/test.m3u8"))
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("https://fox-foxnewsnow-samsungus.amagi.tv/playlist.m3u8"))
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("https://av.hellasnet.tv/rst/trt/index.m3u8"))
    }
}
