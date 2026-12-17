package com.duytv.app.util

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.duytv.app.data.FootballMatchGroup
import com.duytv.app.data.MatchStreamItem
import com.duytv.app.data.MovieRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

// [VERIFIED-GOLDEN: v212-stability-tests | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
class V212StabilityAndPerformanceTest {

    @OptIn(UnstableApi::class)
    @Test
    fun `fast fail policy aborts dead manifest HTTP 403 404 410 immediately but retries media segments`() {
        val policy = HlsAdBlockEngine.FastFailLiveLoadErrorPolicy()
        assertEquals(2, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MANIFEST))
        assertEquals(3, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))

        for (code in listOf(403, 404, 410)) {
            assertEquals(
                "Manifest HTTP $code must fast-fail immediately for rapid backup switch",
                C.TIME_UNSET,
                policy.fastFailDelayOverride(C.DATA_TYPE_MANIFEST, code)
            )
        }

        // Transient 500/503 manifest errors still allow default backoff retries
        assertNull(policy.fastFailDelayOverride(C.DATA_TYPE_MANIFEST, 503))
        assertNull(policy.fastFailDelayOverride(C.DATA_TYPE_MANIFEST, null))

        // Single .ts media segment 404/403 must NOT immediately kill live stream
        assertNull(
            "Transient single media segment 404 should retry instead of instant kill",
            policy.fastFailDelayOverride(C.DATA_TYPE_MEDIA, 404)
        )
        assertNull(policy.fastFailDelayOverride(C.DATA_TYPE_MEDIA, 403))
    }

    @Test
    fun `movie repository blocks dead and locked-drm community domains`() {
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("https://vnns.net/vtv1.m3u8"))
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("https://freem3u.xyz/live/test.m3u8"))
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("https://sctvonline.vn/hls/sctv4.m3u8"))
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv15/master.m3u8"))
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("https://cdn.example/error.mp4"))
        assertTrue(MovieRepository.isBlockedDeadStreamUrl("   "))

        assertFalse(MovieRepository.isBlockedDeadStreamUrl("https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8"))
        assertFalse(MovieRepository.isBlockedDeadStreamUrl("https://live.canthotv.vn/live/tv/chunklist.m3u8"))
    }

    @Test
    fun `dns cache purge executes lock-free without throwing`() {
        val removed = HlsAdBlockEngine.purgeExpiredDnsCache(Long.MAX_VALUE)
        assertTrue(removed >= 0)
    }

    @Test
    fun `match alert and vietnamese lunar resolver remain 100 percent deterministic under UTC timezone`() {
        val originalTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val vnTz = TimeZone.getTimeZone("GMT+7")

            // 1. MatchAlertEngine at 20:30 GMT+7 (13:30 UTC)
            val nowMs = Calendar.getInstance(vnTz).apply {
                set(2026, Calendar.DECEMBER, 17, 20, 30, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val finished = FootballMatchGroup(
                id = "m_done_utc",
                homeTeam = "Old A",
                awayTeam = "Old B",
                tournament = "Premier League",
                kickoffTime = "16:00",
                streams = listOf(MatchStreamItem("BLV 1", "https://a.example/live.m3u8"))
            )
            val live = FootballMatchGroup(
                id = "m_live_utc",
                homeTeam = "Arsenal",
                awayTeam = "Chelsea",
                tournament = "Premier League",
                kickoffTime = "20:00",
                streams = listOf(MatchStreamItem("BLV 2", "https://b.example/live.m3u8"))
            )
            val alert = MatchAlertEngine.findHotMatchAlert(listOf(finished, live), nowMs)
            assertNotNull(alert)
            assertEquals("m_live_utc", alert!!.match.id)
            assertTrue(alert.badgeText.contains("TRỰC TIẾP"))

            // 2. QuickAiAnswerResolver at 01:00 GMT+7 on Feb 17, 2026 (= 18:00 UTC Feb 16!)
            val earlyTetMs = Calendar.getInstance(vnTz).apply {
                set(2026, Calendar.FEBRUARY, 17, 1, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val ans = QuickAiAnswerResolver.tryLocalAnswer("hôm nay âm lịch mùng mấy", earlyTetMs)
            assertNotNull(ans)
            assertTrue("Must report Tet (mùng 1) in GMT+7 even when JVM is UTC: $ans", ans!!.contains("mùng 1"))
        } finally {
            TimeZone.setDefault(originalTz)
        }
    }
}
// [/VERIFIED-GOLDEN]
