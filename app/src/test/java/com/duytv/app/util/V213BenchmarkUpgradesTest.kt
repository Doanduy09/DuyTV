package com.duytv.app.util

import com.duytv.app.data.EpgManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

// [VERIFIED-GOLDEN: v213-benchmark-upgrades-tests | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
class V213BenchmarkUpgradesTest {

    @Test
    fun `epg manager normalizes vietnam channel keys without digit collisions`() {
        assertEquals("vtv1", EpgManager.normalizeEpgChannelKey("VTV1 HD"))
        assertEquals("vtv10", EpgManager.normalizeEpgChannelKey("VTV10 (HD)"))
        assertEquals("thvl1", EpgManager.normalizeEpgChannelKey("Vĩnh Long 1 HD"))
        assertEquals("thvl2", EpgManager.normalizeEpgChannelKey("THVL2 HD"))
        assertEquals("sctv2", EpgManager.normalizeEpgChannelKey("SCTV2 HD - AMC Giải Trí"))
        assertEquals("sctv20", EpgManager.normalizeEpgChannelKey("SCTV20 HD - iTV Âm Nhạc"))
        assertEquals("sctvpth", EpgManager.normalizeEpgChannelKey("SCTV Phim Tổng Hợp HD"))
        assertEquals("htv7", EpgManager.normalizeEpgChannelKey("HTV7 HD - Giải Trí Đặc Sắc"))
        assertEquals("hanoi1", EpgManager.normalizeEpgChannelKey("Hà Nội 1 HD"))
        assertEquals("cantho", EpgManager.normalizeEpgChannelKey("Cần Thơ TV"))
    }

    @Test
    fun `epg manager parses compact realtime json and computes progress and next program`() {
        EpgManager.clearRealtimeCacheForTest()
        try {
            val baseSec = 1797500000L
            val json = """
                {
                  "updated_at": $baseSec,
                  "channels": {
                    "vtv1": [
                      [$baseSec, ${baseSec + 3600}, "Thời sự 19h (Trực tiếp)"],
                      [${baseSec + 3600}, ${baseSec + 7200}, "Phim truyện Giờ vàng"]
                    ],
                    "sctv9": [
                      [$baseSec, ${baseSec + 1800}, "Phim TVB Đặc Sắc"]
                    ]
                  }
                }
            """.trimIndent()
            val loaded = EpgManager.loadRealtimeEpgJson(json)
            assertEquals(2, loaded)

            // Halfway through the 1-hour VTV1 broadcast
            val midMs = (baseSec + 1800) * 1000L
            val info = EpgManager.getCurrentProgramInfo("VTV1 HD", midMs)
            assertNotNull(info)
            assertTrue(info!!.isRealtime)
            assertEquals("Thời sự 19h (Trực tiếp)", info.title)
            assertEquals(0.5f, info.progressFraction(midMs), 0.02f)
            assertEquals("Phim truyện Giờ vàng", EpgManager.getNextProgram("VTV1 HD", midMs))

            // SCTV9 realtime match
            val sctv9 = EpgManager.getCurrentProgramInfo("SCTV9 HD - Phim Châu Á TVB", (baseSec + 600) * 1000L)
            assertNotNull(sctv9)
            assertTrue(sctv9!!.isRealtime)
            assertEquals("Phim TVB Đặc Sắc", sctv9.title)
        } finally {
            EpgManager.clearRealtimeCacheForTest()
        }
    }

    @Test
    fun `epg manager falls back safely to static schedule on empty or invalid json`() {
        EpgManager.clearRealtimeCacheForTest()
        assertEquals(0, EpgManager.loadRealtimeEpgJson("{invalid json"))
        assertEquals(0, EpgManager.loadRealtimeEpgJson(""))

        val fallback = EpgManager.getCurrentProgramInfo("VTV1 HD", 1797500000_000L)
        assertNotNull(fallback)
        assertFalse("Static schedule fallback must mark isRealtime=false", fallback!!.isRealtime)
        assertTrue(fallback.title.isNotBlank())
    }
}
// [/VERIFIED-GOLDEN]
