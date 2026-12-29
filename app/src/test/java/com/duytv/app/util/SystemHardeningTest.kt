package com.duytv.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress

class SystemHardeningTest {

    @Test
    fun `QrCodeGenerator creates valid 25x25 Version 2 matrix with intact finder patterns for LAN URL`() {
        val qr = QrCodeGenerator.encode("http://192.168.1.172:8888")
        assertEquals(25, qr.size)
        // Top-left 7x7 finder outer border corners & center must be dark
        assertTrue(qr[0, 0])
        assertTrue(qr[6, 0])
        assertTrue(qr[0, 6])
        assertTrue(qr[6, 6])
        assertTrue(qr[3, 3])
        // Inner ring of finder (1,1) must be light
        assertFalse(qr[1, 1])
        // Top-right finder center (size - 4, 3) and bottom-left finder center (3, size - 4)
        assertTrue(qr[qr.size - 4, 3])
        assertTrue(qr[3, qr.size - 4])
    }

    @Test
    fun `LanMediaServer extractXmlTag unescapes XML entities in DLNA URLs`() {
        val soap = """
            <s:Envelope>
              <s:Body>
                <u:SetAVTransportURI>
                  <CurrentURI>http://192.168.1.169:50001/media?id=99&amp;type=photo&amp;name=&quot;family&quot;</CurrentURI>
                  <CurrentURIMetaData>&lt;upnp:class&gt;object.item.imageItem.photo&lt;/upnp:class&gt;</CurrentURIMetaData>
                </u:SetAVTransportURI>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        val uri = LanMediaServer.extractXmlTag(soap, "CurrentURI")
        val meta = LanMediaServer.extractXmlTag(soap, "CurrentURIMetaData")

        assertEquals("http://192.168.1.169:50001/media?id=99&type=photo&name=\"family\"", uri)
        assertTrue(meta.contains("<upnp:class>object.item.imageItem.photo</upnp:class>"))
    }

    @Test
    fun `HlsAdBlockEngine rejects ISP DNS sinkhole loopback IPs for external domains`() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val realExternal = InetAddress.getByName("104.21.48.84")

        assertTrue(HlsAdBlockEngine.isSinkholeOrInvalidExternalIp("cobephim.tv", loopback))
        assertFalse(HlsAdBlockEngine.isSinkholeOrInvalidExternalIp("cobephim.tv", realExternal))
        // Localhost and LAN IPs are allowed to resolve to local addresses
        assertFalse(HlsAdBlockEngine.isSinkholeOrInvalidExternalIp("localhost", loopback))
    }

    @Test
    fun `AppUpdateManager strictly requires valid 64-hex SHA-256 checksum`() {
        val tempFile = File.createTempFile("duytv_sha_test", ".bin")
        try {
            tempFile.writeText("DuyTV-v2.6.5-Verification", Charsets.UTF_8)
            val actualHash = AppUpdateManager.computeFileSha256(tempFile)
            assertEquals(64, actualHash.length)
            assertTrue(AppUpdateManager.verifyRequiredSha256(tempFile, actualHash))
            assertTrue(AppUpdateManager.verifyOptionalSha256(tempFile, actualHash.uppercase()))
            assertFalse(AppUpdateManager.verifyRequiredSha256(tempFile, null))
            assertFalse(AppUpdateManager.verifyOptionalSha256(tempFile, null))
            assertFalse(AppUpdateManager.verifyRequiredSha256(tempFile, "   "))
            assertFalse(AppUpdateManager.verifyRequiredSha256(tempFile, "invalid_short_hash"))
            assertFalse(AppUpdateManager.verifyRequiredSha256(tempFile, "0000000000000000000000000000000000000000000000000000000000000000"))
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun `LanMediaServer validates private LAN origins, IPs, and bounded JSON lengths`() {
        assertTrue(LanMediaServer.isPrivateOrLoopbackIp("192.168.1.1"))
        assertTrue(LanMediaServer.isPrivateOrLoopbackIp("127.0.0.1"))
        assertTrue(LanMediaServer.isPrivateOrLoopbackIp("10.0.0.5"))
        assertTrue(LanMediaServer.isPrivateOrLoopbackIp("172.16.4.2"))
        assertFalse(LanMediaServer.isPrivateOrLoopbackIp("8.8.8.8"))
        assertFalse(LanMediaServer.isPrivateOrLoopbackIp("172.32.0.1"))

        assertTrue(LanMediaServer.isAllowedLanOrigin(null))
        assertTrue(LanMediaServer.isAllowedLanOrigin("http://192.168.1.218:8888"))
        assertFalse(LanMediaServer.isAllowedLanOrigin("https://evil.example.com"))
        assertFalse(LanMediaServer.isAllowedLanOrigin("http://8.8.8.8:8888"))

        assertEquals(256, LanMediaServer.parseBoundedJsonBodyLength(256L))
        assertEquals(null, LanMediaServer.parseBoundedJsonBodyLength(-1L))
        assertEquals(null, LanMediaServer.parseBoundedJsonBodyLength(Integer.MAX_VALUE.toLong() + 100L))
    }

    @Test
    fun `LanCommandReceiver guards screen wakeup and exposes default blank LAN AI host`() {
        assertTrue(LanCommandReceiver.shouldWakeScreenForPayload(null, "mở vtv1"))
        assertTrue(LanCommandReceiver.shouldWakeScreenForPayload("notify", ""))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload(null, ""))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload(null, "tắt tivi phòng ngủ đi ngủ"))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload("ping", ""))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload("info", ""))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload("discover", ""))
        assertFalse(LanCommandReceiver.shouldWakeScreenForPayload("rename", ""))
        assertEquals("", GeminiVoiceClient.DEFAULT_LAN_HOST_URL)
    }

    @Test
    fun `HardwareOptimizer auto-identifies multi-brand Smart TVs and TV Boxes accurately`() {
        val casper = HardwareOptimizer.classifyDeviceProfile("CASPER", "ATV R1", "R1", "rtd284o", isTv = true, hasTvTunerInputs = true)
        assertEquals("SMART_TV", casper.first)
        assertTrue(casper.second.contains("Casper", ignoreCase = true))

        val shield = HardwareOptimizer.classifyDeviceProfile("NVIDIA", "SHIELD Android TV", "darcy", "tegra", isTv = true, hasTvTunerInputs = false)
        assertEquals("TV_BOX", shield.first)
        assertEquals("NVIDIA Shield TV", shield.second)

        val mibox = HardwareOptimizer.classifyDeviceProfile("Xiaomi", "MIBOX3", "once", "amlogic", isTv = true, hasTvTunerInputs = false)
        assertEquals("TV_BOX", mibox.first)
        assertEquals("Xiaomi Mi Box", mibox.second)

        val sharp = HardwareOptimizer.classifyDeviceProfile("SHARP", "AQUOS-4KTV", "sharp", "mt5891", isTv = true, hasTvTunerInputs = true)
        assertEquals("SMART_TV", sharp.first)
        assertTrue(sharp.second.contains("Sharp", ignoreCase = true))

        val genericBox = HardwareOptimizer.classifyDeviceProfile("Amlogic", "TX3 Mini", "tx3", "meson", isTv = true, hasTvTunerInputs = false)
        assertEquals("TV_BOX", genericBox.first)
    }

    @Test
    fun `RemoteConfigManager parses dynamic sports_sources from GitHub sources json`() {
        val json = """
            {
              "version": "2.8.6",
              "tv_channels_clean_url": "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/tv_channels_clean.m3u",
              "sports_sources": [
                { "name": "Kho Ga API", "type": "json", "url": "https://khoga1.live/api/matches/" },
                { "name": "CooCaa M3U", "type": "m3u", "url": "https://raw.githubusercontent.com/KevinNitroG/Entertainment/m3u/playlists/coocaa.m3u" }
              ]
            }
        """.trimIndent()
        val parsed = com.duytv.app.data.RemoteConfigManager.parseRemoteConfigJson(json)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.sportsSources?.size)
        assertEquals("json", parsed.sportsSources?.get(0)?.type)
        assertEquals("m3u", parsed.sportsSources?.get(1)?.type)
    }

    @Test
    fun `MovieRepository mergeAndDeduplicateChannels purges dead domains and prioritizes official CDNs`() {
        val inputs = listOf(
            com.duytv.app.data.TvChannel(
                id = "c1",
                name = "VTV1 HD",
                streamUrl = "https://1011154949.vnns.net/CDN-FPT02/VTV1-1080p/playlist.m3u8",
                backupUrls = listOf(
                    "https://coca.dl.dropboxusercontent.coin/s/abc/vtv1.m3u8",
                    "https://freem3u.xyz/api/live/play.m3u8?vid=1"
                )
            ),
            com.duytv.app.data.TvChannel(
                id = "c2",
                name = "VTV1",
                streamUrl = "https://dethich.pw/vtv1/index.m3u8",
                backupUrls = listOf("https://live.vtvdigital.vn/vtv1/index.m3u8")
            )
        )
        val merged = com.duytv.app.data.MovieRepository.mergeAndDeduplicateChannels(inputs)
        assertEquals(1, merged.size)
        val vtv1 = merged.first()
        assertEquals("https://live.vtvdigital.vn/vtv1/index.m3u8", vtv1.streamUrl)
        assertTrue(vtv1.backupUrls.contains("https://dethich.pw/vtv1/index.m3u8"))
        assertFalse(vtv1.allStreamUrls().any { it.contains("vnns.net") || it.contains(".coin") || it.contains("freem3u.xyz") })
    }

    @Test
    fun `AppCacheManager offline fallback handles empty or invalid state safely`() {
        val fallback = com.duytv.app.data.AppCacheManager.loadCleanTvM3uFallback()
        if (fallback != null) {
            assertTrue(fallback.contains("#EXTM3U"))
        }
    }

    @Test
    fun `RemoteConfigManager parses v2_7_1 sources json with string or numeric version`() {
        val json = """
            {
              "version": "2.7.1",
              "sources": {
                "kkphim": { "name": "KKPhim", "api_base": "https://phimapi.com", "enabled": true },
                "vsmov": { "name": "VSMov", "api_base": "https://vsmov.com/api", "enabled": true },
                "cobephim": { "name": "CoBePhim", "api_base": "https://cobephim.art", "api_backend": "https://api.cobephim.art", "enabled": true },
                "torrent4k": { "mirrors": ["https://yts.lt", "https://yts.gg", "https://yts.bz"], "enabled": true },
                "iptv": { "url": "https://a3iptv.goitoi.co/?type=m3u", "enabled": false }
              }
            }
        """.trimIndent()
        val parsed = com.duytv.app.data.RemoteConfigManager.parseRemoteConfigJson(json)
        assertNotNull(parsed)
        assertEquals("2.7.1", parsed!!.version)
        assertEquals("https://vsmov.com/api", parsed.sources?.vsmov?.apiBase)
        assertEquals("https://api.cobephim.art", parsed.sources?.cobephim?.apiBackend)
        assertEquals(3, parsed.sources?.torrent4k?.mirrors?.size)
        assertEquals(false, parsed.sources?.iptv?.enabled)
    }

    @Test
    fun `MovieRepository extracts window __PLAYER_DATA__ candidates filtering streamc and prioritizing direct m3u8`() {
        val repo = com.duytv.app.data.MovieRepository()
        val html = """
            <html><script>
            window.__PLAYER_DATA__ = {
              "episode": { "name": "Tap 1", "playUrl": "https://vip.streamc.xyz/v/abc/master.m3u8" },
              "episodes": [
                { "id": 100, "name": "Tap 1", "playUrl": "https://streamvsmov.com/video/uuid-alt" },
                { "id": 101, "name": "Tap 1", "playUrl": "https://v8.streamvsmov.com/stream/uuid123/master.m3u8?expires=999&signature=sig" },
                { "id": 102, "name": "Tap 1", "playUrl": "https://cdn.example.com/vod/ep1/master.m3u8" }
              ]
            };
            </script></html>
        """.trimIndent()
        val candidates = repo.extractCoBeCandidatesFromHtml(html, 101L)
        assertTrue(candidates.size >= 3)
        assertEquals("https://cdn.example.com/vod/ep1/master.m3u8", candidates[0])
        assertTrue(candidates[1].contains("v8.streamvsmov.com"))
        assertFalse(candidates.any { it.contains("streamc.") })
    }

    @Test
    fun `MovieRepository extracts signed master m3u8 from streamvsmov embed HTML and validates vsmov token`() {
        val repo = com.duytv.app.data.MovieRepository()
        val embedHtml = """
            <script>
            const config = { file: "https://v2.streamvsmov.com/stream/8065352b-d200-4a8e/master.m3u8?expires=1796280000&signature=abcdef123456" };
            </script>
        """.trimIndent()
        val m3u8 = repo.extractM3u8FromStreamVsMovHtml(embedHtml)
        assertNotNull(m3u8)
        assertTrue(m3u8!!.contains("signature=abcdef123456"))
        assertTrue(com.duytv.app.data.MovieRepository.isPlayableVodStreamOrToken("vsmov_vid_https://streamvsmov.com/video/8065352b"))
    }

    @Test
    fun `MovieRepository extracts m3u8 from VSMov dynamic JS baseUrl and videoHash HTML`() {
        val repo = com.duytv.app.data.MovieRepository()
        val dynamicHtml = """
            <script>
            const baseUrl = "https://v8.streamvsmov.com/";
            const videoHash = "22fcdc0f-6566-4374-9157-e07e99d10d6a";
            playerSource = baseUrl + '/stream/' + videoHash + '/master.m3u8';
            </script>
        """.trimIndent()
        val m3u8 = repo.extractM3u8FromStreamVsMovHtml(dynamicHtml)
        assertEquals("https://v8.streamvsmov.com/stream/22fcdc0f-6566-4374-9157-e07e99d10d6a/master.m3u8", m3u8)
    }

    @Test
    fun `WatchHistoryManager detects newer episodes accurately`() {
        assertEquals(12, com.duytv.app.data.WatchHistoryManager.extractEpisodeOrdinal("Tập 12"))
        assertEquals(5, com.duytv.app.data.WatchHistoryManager.extractEpisodeOrdinal("Tap 05 - Vietsub"))
        assertTrue(com.duytv.app.data.WatchHistoryManager.hasNewerEpisode("Tập 10", "Tập 12"))
        assertFalse(com.duytv.app.data.WatchHistoryManager.hasNewerEpisode("Tập 12", "Tập 12"))
        assertFalse(com.duytv.app.data.WatchHistoryManager.hasNewerEpisode("Full", "Full"))
    }

    @Test
    fun `SeasonalThemeHelper resolves winter christmas and off modes accurately`() {
        val xmas = java.util.Calendar.getInstance().apply { set(2026, java.util.Calendar.DECEMBER, 24) }
        val winter = com.duytv.app.util.SeasonalThemeHelper.getTheme(com.duytv.app.util.SeasonalThemeHelper.SeasonMode.AUTO, xmas)
        assertEquals(com.duytv.app.util.SeasonalThemeHelper.SeasonMode.WINTER, winter.effectiveSeason)
        assertEquals("🎄 GIÁNG SINH", winter.badgeText)
        assertEquals(com.duytv.app.util.SeasonalThemeHelper.ParticleKind.SNOW, winter.particleKind)

        val off = com.duytv.app.util.SeasonalThemeHelper.getTheme(com.duytv.app.util.SeasonalThemeHelper.SeasonMode.OFF, xmas)
        assertEquals(com.duytv.app.util.SeasonalThemeHelper.ParticleKind.NONE, off.particleKind)
    }

    @Test
    fun `AppUpdateManager reuses only sha256-verified cached apk`() {
        val tmp = java.io.File.createTempFile("duytv_ota_test", ".apk")
        try {
            tmp.writeBytes(ByteArray(128) { 0x5A })
            val sha = AppUpdateManager.computeFileSha256(tmp)
            assertTrue(AppUpdateManager.hasVerifiedCachedApk(tmp, sha, minBytes = 64L))
            assertFalse(AppUpdateManager.hasVerifiedCachedApk(tmp, sha, minBytes = 1024L))
            assertFalse(AppUpdateManager.hasVerifiedCachedApk(tmp, "0".repeat(64), minBytes = 64L))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun `FastFailLiveLoadErrorPolicy fast-fails live dead hosts and preserves VOD retries`() {
        val livePolicy = HlsAdBlockEngine.FastFailLiveLoadErrorPolicy(isLive = true)
        val vodPolicy = HlsAdBlockEngine.FastFailLiveLoadErrorPolicy(isLive = false)

        assertEquals(
            androidx.media3.common.C.TIME_UNSET,
            livePolicy.fastFailDelayOverride(
                androidx.media3.common.C.DATA_TYPE_MANIFEST,
                null,
                java.net.UnknownHostException("dead.example.invalid")
            )
        )
        assertEquals(
            androidx.media3.common.C.TIME_UNSET,
            livePolicy.fastFailDelayOverride(
                androidx.media3.common.C.DATA_TYPE_MANIFEST,
                null,
                java.net.ConnectException("Connection refused")
            )
        )
        org.junit.Assert.assertNull(
            livePolicy.fastFailDelayOverride(
                androidx.media3.common.C.DATA_TYPE_MEDIA,
                503,
                null
            )
        )
        org.junit.Assert.assertNull(
            vodPolicy.fastFailDelayOverride(
                androidx.media3.common.C.DATA_TYPE_MANIFEST,
                null,
                java.net.SocketTimeoutException("transient vod timeout")
            )
        )
    }

    @Test
    fun `MovieRepository verified channels purge dead dethich VTV and dead Hue TRT URLs`() {
        val channels = com.duytv.app.data.MovieRepository.getVerifiedOfficialChannels()
        val allUrls = channels.flatMap { it.allStreamUrls() }
        assertFalse(allUrls.any { it.contains("hellasnet.tv", ignoreCase = true) })
        assertFalse(allUrls.any { it.contains("dethich.pw/vtv", ignoreCase = true) })
        assertFalse(allUrls.any { it.contains("freem3u.xyz", ignoreCase = true) })
        val thvl1 = channels.firstOrNull { it.id == "thvl1_hd" }
        assertNotNull(thvl1)
        assertTrue(
            "THVL1 primary stream should use fast vtvdigital.vn CDN",
            thvl1!!.streamUrl.contains("vtvdigital.vn")
        )
    }

    @Test
    fun `MainActivity TV root exit intent spec launches CATEGORY_HOME and preserves mobile background exit`() {
        val spec = com.duytv.app.TvHomeExitPolicy.buildIntentSpec()
        assertEquals(android.content.Intent.ACTION_MAIN, spec.action)
        assertEquals(android.content.Intent.CATEGORY_HOME, spec.category)
        val expectedFlags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
            android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        assertEquals(expectedFlags, spec.flags)
        assertTrue(com.duytv.app.TvHomeExitPolicy.shouldLaunchExplicitHomeOnExit(isTvDevice = true))
        assertFalse(com.duytv.app.TvHomeExitPolicy.shouldLaunchExplicitHomeOnExit(isTvDevice = false))
    }
}
