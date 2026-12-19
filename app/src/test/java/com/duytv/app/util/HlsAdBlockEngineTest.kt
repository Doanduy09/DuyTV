package com.duytv.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsAdBlockEngineTest {

    @Test
    fun `test strips inline cue-out and ad keyword segments`() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:4.0,
            https://cdn.example.com/movie/seg_001.ts
            #EXT-X-CUE-OUT:15
            #EXTINF:15.0,
            https://cdn.example.com/ads/preroll_1.ts
            #EXT-X-CUE-IN
            #EXTINF:4.0,
            https://cdn.example.com/movie/seg_002.ts
            #EXTINF:5.0,
            https://casino.8xbet.promo/ads/mid.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val cleaned = HlsAdBlockEngine.sanitizeM3u8Manifest(m3u8, "https://cdn.example.com/movie/index.m3u8")
        assertTrue(cleaned.contains("seg_001.ts"))
        assertTrue(cleaned.contains("seg_002.ts"))
        assertFalse(cleaned.contains("preroll_1.ts"))
        assertFalse(cleaned.contains("8xbet"))
        assertFalse(cleaned.contains("EXT-X-CUE-OUT"))
    }

    @Test
    fun `test strips discontinuity ad island while preserving main VOD`() {
        val mainSegments = (1..20).joinToString("\n") { i ->
            "#EXTINF:5.0,\nhttps://cdn.phim.com/v1/stream/seg_$i.ts"
        }
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            $mainSegments
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://ads.promo-cdn.net/spot/ad_1.ts
            #EXTINF:6.0,
            https://ads.promo-cdn.net/spot/ad_2.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:5.0,
            https://cdn.phim.com/v1/stream/seg_21.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val cleaned = HlsAdBlockEngine.sanitizeM3u8Manifest(m3u8, "https://cdn.phim.com/v1/stream/index.m3u8")
        assertTrue(cleaned.contains("seg_1.ts"))
        assertTrue(cleaned.contains("seg_21.ts"))
        assertFalse(cleaned.contains("ad_1.ts"))
        assertFalse(cleaned.contains("ad_2.ts"))
    }

    @Test
    fun `test master playlist prioritizes highest resolution first`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4500000,RESOLUTION=1920x1080
            1080p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1500000,RESOLUTION=1280x720
            720p/index.m3u8
        """.trimIndent()

        val prioritized = HlsAdBlockEngine.sanitizeM3u8Manifest(master, "https://cdn.phim.com/master.m3u8")
        val idx1080 = prioritized.indexOf("1080p/index.m3u8")
        val idx720 = prioritized.indexOf("720p/index.m3u8")
        val idx360 = prioritized.indexOf("360p/index.m3u8")
        assertTrue(idx1080 in 0 until idx720)
        assertTrue(idx720 < idx360)
    }

    @Test
    fun `test hex hash segment names with b52 m88 w88 bk8 ok9 are not false positives`() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:4.0,
            https://cdn.example.com/hls/seg_a1b52c9.ts
            #EXTINF:4.0,
            https://cdn.example.com/hls/chunk_f9m88e1.ts
            #EXTINF:4.0,
            https://cdn.example.com/hls/part_0w88bk8ok9.ts
            #EXTINF:6.0,
            https://m88.bet/spot/ad_segment.ts
            #EXTINF:6.0,
            https://cdn.ok9.vip/qc_01.ts
            #EXT-X-ENDLIST
        """.trimIndent()

        val cleaned = HlsAdBlockEngine.sanitizeM3u8Manifest(m3u8, "https://cdn.example.com/hls/index.m3u8")
        assertTrue(cleaned.contains("seg_a1b52c9.ts"))
        assertTrue(cleaned.contains("chunk_f9m88e1.ts"))
        assertTrue(cleaned.contains("part_0w88bk8ok9.ts"))
        assertFalse(cleaned.contains("m88.bet"))
        assertFalse(cleaned.contains("ok9.vip"))
    }

    @Test
    fun `findPngEmbeddedTsOffset detects MPEG-TS payload appended after PNG header`() {
        val tsStartOffset = 495
        val payload = ByteArray(tsStartOffset + 188 * 3 + 16)
        // PNG magic signature
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        System.arraycopy(pngMagic, 0, payload, 0, pngMagic.size)
        // Simulate IEND marker inside PNG header region
        payload[tsStartOffset - 12] = 'I'.code.toByte()
        payload[tsStartOffset - 11] = 'E'.code.toByte()
        payload[tsStartOffset - 10] = 'N'.code.toByte()
        payload[tsStartOffset - 9] = 'D'.code.toByte()
        // 3 consecutive MPEG-TS sync bytes (0x47) separated by 188 bytes
        payload[tsStartOffset] = 0x47
        payload[tsStartOffset + 188] = 0x47
        payload[tsStartOffset + 376] = 0x47

        assertEquals(tsStartOffset, HlsAdBlockEngine.findPngEmbeddedTsOffset(payload))
    }

    @Test
    fun `findPngEmbeddedTsOffset returns -1 for standard non-TS PNG image`() {
        val normalPng = ByteArray(1024)
        val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        System.arraycopy(pngMagic, 0, normalPng, 0, pngMagic.size)
        assertEquals(-1, HlsAdBlockEngine.findPngEmbeddedTsOffset(normalPng))
    }

    @Test
    fun `test preserves encrypted AES-128 and live playlists untouched`() {
        val encrypted = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-KEY:METHOD=AES-128,URI="https://cdn.example.com/key.bin"
            #EXTINF:4.0,
            https://cdn.example.com/ads/seg_1.ts
            #EXTINF:4.0,
            https://cdn.example.com/movie/seg_2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertEquals(encrypted, HlsAdBlockEngine.sanitizeM3u8Manifest(encrypted, "https://cdn.example.com/index.m3u8"))

        val live = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA-SEQUENCE:100
            #EXTINF:4.0,
            https://cdn.example.com/ads/live_1.ts
            #EXTINF:4.0,
            https://cdn.example.com/live/seg_101.ts
        """.trimIndent()
        assertEquals(live, HlsAdBlockEngine.sanitizeM3u8Manifest(live, "https://cdn.example.com/live.m3u8"))
    }

    @Test
    fun `test preserves legitimate VOD chapters credits and leading discontinuity`() {
        val mainSegments = (1..70).joinToString("\n") { i ->
            "#EXTINF:5.0,\nhttps://cdn.phim.com/v1/stream/seg_$i.ts"
        }
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:3
            $mainSegments
            #EXT-X-DISCONTINUITY
            #EXTINF:6.0,
            https://ads.promo-cdn.net/spot/ad_1.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:10.0,
            https://cdn.phim.com/v1/stream/credits_1.ts
            #EXTINF:10.0,
            https://cdn.phim.com/v1/stream/credits_2.ts
            #EXTINF:10.0,
            https://cdn.phim.com/v1/stream/credits_3.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val cleaned = HlsAdBlockEngine.sanitizeM3u8Manifest(m3u8, "https://cdn.phim.com/v1/stream/index.m3u8")
        assertFalse(cleaned.contains("ad_1.ts"))
        assertTrue(cleaned.contains("credits_1.ts"))
        assertTrue(cleaned.contains("credits_3.ts"))
        assertTrue(cleaned.contains("#EXT-X-DISCONTINUITY"))
    }

    @Test
    fun `test isValidStreamSample rejects empty HTML and JSON error pages`() {
        assertFalse(HlsAdBlockEngine.isValidStreamSample("https://cdn.test/live.m3u8", ByteArray(0)))
        assertFalse(HlsAdBlockEngine.isValidStreamSample("https://cdn.test/live.m3u8", "<html><body>Error 200</body></html>".toByteArray()))
        assertTrue(HlsAdBlockEngine.isValidStreamSample("https://cdn.test/live.m3u8", "#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray()))
        assertFalse(HlsAdBlockEngine.isValidStreamSample("https://cdn.test/stream.flv", "<!DOCTYPE html><html>blocked</html>".toByteArray()))
        assertFalse(HlsAdBlockEngine.isValidStreamSample("https://cdn.test/stream.flv", "{\"error\":\"forbidden\"}".toByteArray()))
        assertTrue(HlsAdBlockEngine.isValidStreamSample("https://cdn.test/stream.flv", byteArrayOf(0x46, 0x4C, 0x56, 0x01, 0x05)))
    }

    @Test
    fun `test strips EXT-X-BYTERANGE attached to removed ad segment`() {
        val m3u8 = """
            #EXTM3U
            #EXT-X-VERSION:4
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:1000@0
            https://cdn.example.com/movie/seg_1.ts
            #EXTINF:6.0,
            #EXT-X-BYTERANGE:500@1000
            https://ads.8xbet.promo/spot/ad.ts
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:1000@1500
            https://cdn.example.com/movie/seg_2.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val cleaned = HlsAdBlockEngine.sanitizeM3u8Manifest(m3u8, "https://cdn.example.com/movie/index.m3u8")
        assertTrue(cleaned.contains("seg_1.ts"))
        assertTrue(cleaned.contains("seg_2.ts"))
        assertFalse(cleaned.contains("ad.ts"))
        assertFalse(cleaned.contains("500@1000"))
        assertTrue(cleaned.contains("1000@1500"))
    }

    @Test
    fun `test zero-block router DNS sinkhole jsDelivr mirror HTML block-page and seasonal lunar Can-Chi`() {
        // 1. Chuyển tự động mọi GitHub Raw URL sang mirror cdn.jsdelivr.net
        assertEquals(
            "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/version.json",
            HlsAdBlockEngine.toJsDelivrMirrorUrlOrNull("https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/version.json")
        )
        assertEquals(null, HlsAdBlockEngine.toJsDelivrMirrorUrlOrNull("https://phimapi.com/phim/abc"))

        // 2. Phát hiện DNS Sinkhole đầy đủ (RFC1918 LAN hijack, Link-Local, CGNAT 100.64/10, Fake-IP 198.18/15) mà KHÔNG chặn nhầm IP Cloudflare 172.67.x.x!
        assertTrue(HlsAdBlockEngine.isSinkholeOrInvalidExternalIp("raw.githubusercontent.com", java.net.InetAddress.getByName("192.168.1.1")))
        assertTrue(HlsAdBlockEngine.isSinkholeOrInvalidExternalIp("phimapi.com", java.net.InetAddress.getByName("100.64.0.1")))
        assertTrue(HlsAdBlockEngine.isSinkholeOrInvalidExternalIp("khoga1.live", java.net.InetAddress.getByName("198.18.0.15")))
        assertFalse(HlsAdBlockEngine.isSinkholeOrInvalidExternalIp("cdn.jsdelivr.net", java.net.InetAddress.getByName("172.67.74.152")))
        assertFalse(HlsAdBlockEngine.isSinkholeOrInvalidExternalIp("192.168.1.218", java.net.InetAddress.getByName("192.168.1.218")))

        // 3. Nhận diện trang chặn HTML HTTP 200 của ISP / Captive Portal
        assertTrue(HlsAdBlockEngine.isIspHtmlBlockPageResponse("text/html; charset=UTF-8", "<html>Blocked</html>"))
        assertTrue(HlsAdBlockEngine.isIspHtmlBlockPageResponse("application/octet-stream", "  <!DOCTYPE html><html>Captive</html>"))
        assertFalse(HlsAdBlockEngine.isIspHtmlBlockPageResponse("application/vnd.apple.mpegurl", "#EXTM3U\n#EXTINF:4,\nseg1.ts"))

        // 4. Lịch Âm Dương Can Chi & Khung Giờ Ngày/Đêm + Đếm Ngược Tết Nguyên Đán Đinh Mùi (19/12/2026 -> 11/11 năm Bính Ngọ -> Tết Đinh Mùi 2027)
        val cal = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("GMT+7")).apply {
            set(2026, java.util.Calendar.DECEMBER, 19, 17, 51, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        assertEquals("Bính Ngọ", SeasonalThemeHelper.canChiOfLunarYear(2026))
        assertEquals("Đinh Mùi", SeasonalThemeHelper.canChiOfLunarYear(2027))
        assertEquals(SeasonalThemeHelper.DayPhase.SUNSET, SeasonalThemeHelper.DayPhase.fromHourMinute(17, 51))
        val snap = SeasonalThemeHelper.buildAtmosphereSnapshot(SeasonalThemeHelper.SeasonMode.AUTO, cal.timeInMillis)
        assertTrue(snap.lunarCanChiVi.contains("11") && snap.lunarCanChiVi.contains("Mười Một") && snap.lunarCanChiVi.contains("Bính Ngọ"))
        assertTrue(snap.countdownTitle.contains("Đinh Mùi"))
    }
}
