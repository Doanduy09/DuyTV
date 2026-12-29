package com.duytv.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RealtimeSourceSelfHealV21660Test {

    @Before
    fun setUp() {
        DeadLinkManager.resetForTests()
        RemoteConfigManager.resetForTests()
    }

    @Test
    fun b01_legacyV1JsonParsesWithSafeDefaults() {
        val legacyJson = """
            {
              "version": "2.7.0",
              "primary_domain": "https://phimapi.com",
              "sources": {
                "kkphim": { "name": "KKPhim", "api_base": "https://phimapi.com", "enabled": true },
                "ophim": { "name": "OPhim", "api_base": "https://ophim.cc", "enabled": false }
              }
            }
        """.trimIndent()
        val parsed = RemoteConfigManager.parseRemoteConfigJson(legacyJson)
        assertNotNull(parsed)
        assertEquals(1, parsed!!.schemaVersion)
        assertEquals(0L, parsed.generation)
        assertTrue(parsed.deadStreams.orEmpty().isEmpty())
        assertFalse(parsed.sources.ophim.enabled)
    }

    @Test
    fun b02_validJsonBeatsDotConfigOverwrite() {
        val json = """
            {
              "schema_version": 2,
              "generation": 2,
              "sources": {
                "kkphim": { "name": "KKPhim", "api_base": "https://kk-verified.example", "enabled": true },
                "vsmov": { "name": "VSMov", "api_base": "https://vsmov.com/api", "enabled": false },
                "ophim": { "name": "OPhim", "api_base": "https://ophim.cc", "enabled": false }
              }
            }
        """.trimIndent()
        val parsed = RemoteConfigManager.parseRemoteConfigJson(json)!!
        RemoteConfigManager.applyParsedConfigForTests(parsed)

        val applied = RemoteConfigManager.applyDotConfigTextIfAllowed(
            "https://vsmov.com\nhttps://phimapi-stale.example\n"
        )
        assertFalse(applied)
        assertEquals("https://kk-verified.example", RemoteConfigManager.getBaseUrl())
        assertFalse(RemoteConfigManager.isSourceEnabled("vsmov"))
    }

    @Test
    fun b03_antiDowngradeRejectsOlderGeneration() {
        assertTrue(RemoteConfigManager.shouldAcceptIncomingConfig(currentGen = 0L, incomingGen = 1L))
        assertTrue(RemoteConfigManager.shouldAcceptIncomingConfig(currentGen = 2L, incomingGen = 2L))
        assertTrue(RemoteConfigManager.shouldAcceptIncomingConfig(currentGen = 2L, incomingGen = 3L))
        assertFalse(RemoteConfigManager.shouldAcceptIncomingConfig(currentGen = 2L, incomingGen = 1L))

        val gen2 = RemoteConfig(generation = 2L, primaryDomain = "https://gen2.example", sources = SourcesContainer(
            kkphim = SourceConfig(name = "KK", apiBase = "https://gen2.example", enabled = true)
        ))
        val gen1 = RemoteConfig(generation = 1L, primaryDomain = "https://gen1.example", sources = SourcesContainer(
            kkphim = SourceConfig(name = "KK", apiBase = "https://gen1.example", enabled = true)
        ))
        RemoteConfigManager.applyParsedConfigForTests(gen2)
        RemoteConfigManager.applyParsedConfigForTests(gen1)
        assertEquals("https://gen2.example", RemoteConfigManager.getBaseUrl())
    }

    @Test
    fun b04_playlistSha256MatchesAndDetectsMismatch() {
        val m3u = "#EXTM3U\n#EXTINF:-1,VTV1 HD\nhttps://cdn.example/vtv1.m3u8\n"
        val hash = MovieRepository.sha256Hex(m3u)
        assertEquals(64, hash.length)
        assertEquals(hash, MovieRepository.sha256Hex(m3u))
        assertNotEquals(hash, MovieRepository.sha256Hex(m3u + "\n"))
    }

    @Test
    fun b05_cleanM3uOrderBeatsStaticRank1600OfficialUrlAndRespectsHealthyPreferred() {
        val cleanPrimary = "https://backup-verified.example/vtv1/index.m3u8"
        val officialHighRank = "https://vtvdigital.vn/stale-vtv1/index.m3u8"
        val cleanCh = TvChannel(id = "vtv1", name = "VTV1 HD", groupTitle = "VTV", streamUrl = cleanPrimary)
        val officialCh = TvChannel(id = "vtv1", name = "VTV1 HD", groupTitle = "VTV", streamUrl = officialHighRank)

        val merged = MovieRepository.mergeChannelTiers(
            cleanChannels = listOf(cleanCh),
            officialChannels = listOf(officialCh)
        )
        assertEquals(1, merged.size)
        assertEquals(cleanPrimary, merged[0].streamUrl)
        assertTrue(merged[0].backupUrls.contains(officialHighRank))

        // Healthy local preferred stream still wins when NOT remotely tombstoned
        DeadLinkManager.markStreamSuccess("VTV1 HD", officialHighRank)
        val mergedWithPref = MovieRepository.mergeChannelTiers(
            cleanChannels = listOf(cleanCh),
            officialChannels = listOf(officialCh)
        )
        assertEquals(officialHighRank, mergedWithPref[0].streamUrl)
    }

    @Test
    fun b06_remoteTombstoneOverridesPreferredWorkingUrl() {
        val nowMs = System.currentTimeMillis()
        val deadUrl = "https://vtvdigital.vn/dead-vtv3/index.m3u8"
        val liveBackup = "https://cdn-alive.example/vtv3/index.m3u8"
        DeadLinkManager.markStreamSuccess("VTV3 HD", deadUrl)
        DeadLinkManager.syncRemoteDeadStreams(
            generation = 5L,
            entries = listOf(
                DeadStreamEntry(
                    channelId = "vtv3_hd",
                    url = deadUrl,
                    confirmedAt = nowMs / 1000L,
                    expiresAt = (nowMs / 1000L) + 3600L,
                    reason = "HARD_DEAD"
                )
            ),
            nowMs = nowMs
        )

        val ranked = DeadLinkManager.rankHealthyStreams("VTV3 HD", listOf(deadUrl, liveBackup))
        assertEquals(listOf(liveBackup), ranked)

        val merged = MovieRepository.mergeChannelTiers(
            cleanChannels = listOf(TvChannel(id = "vtv3", name = "VTV3 HD", groupTitle = "VTV", streamUrl = liveBackup)),
            officialChannels = listOf(TvChannel(id = "vtv3", name = "VTV3 HD", groupTitle = "VTV", streamUrl = deadUrl))
        )
        assertEquals(1, merged.size)
        assertEquals(liveBackup, merged[0].streamUrl)
        assertFalse(merged[0].backupUrls.contains(deadUrl))
    }

    @Test
    fun b07_allRemoteTombstonedChannelNeverCrashesWithFirst() {
        val nowMs = System.currentTimeMillis()
        val dead1 = "https://dead1.example/ch/index.m3u8"
        val dead2 = "https://dead2.example/ch/index.m3u8"
        DeadLinkManager.syncRemoteDeadStreams(
            generation = 6L,
            entries = listOf(
                DeadStreamEntry(url = dead1, confirmedAt = nowMs / 1000L, expiresAt = (nowMs / 1000L) + 3600L),
                DeadStreamEntry(url = dead2, confirmedAt = nowMs / 1000L, expiresAt = (nowMs / 1000L) + 3600L)
            ),
            nowMs = nowMs
        )

        assertTrue(DeadLinkManager.rankHealthyStreams("TEST CH", listOf(dead1, dead2)).isEmpty())
        assertTrue(
            MovieRepository.mergeChannelTiers(
                cleanChannels = listOf(TvChannel(id = "t", name = "Test Channel", groupTitle = "G", streamUrl = dead1, backupUrls = listOf(dead2))),
                officialChannels = emptyList()
            ).isEmpty()
        )
        assertTrue(
            MovieRepository.mergeAndDeduplicateChannels(
                listOf(
                    TvChannel(id = "t", name = "Test Channel", groupTitle = "G", streamUrl = dead1),
                    TvChannel(id = "t", name = "Test Channel", groupTitle = "G", streamUrl = dead2)
                )
            ).isEmpty()
        )
    }

    @Test
    fun b08_sameGenerationDoesNotExtendTtlAndRevivalClearsTombstone() {
        val t0 = 1_800_000_000_000L
        val url = "https://flaky.example/live.m3u8"
        // Oversized 24h expiry must be clamped to <= 6h
        DeadLinkManager.syncRemoteDeadStreams(
            generation = 10L,
            entries = listOf(
                DeadStreamEntry(
                    url = url,
                    confirmedAt = t0 / 1000L,
                    expiresAt = (t0 / 1000L) + 86_400L
                )
            ),
            nowMs = t0
        )
        assertTrue(DeadLinkManager.isRemoteDead(url, t0 + 5 * 3600_000L))
        assertFalse(DeadLinkManager.isRemoteDead(url, t0 + 6 * 3600_000L + 1000L))

        // Re-syncing SAME generation 10L at t1 must NOT revive or extend TTL
        val t1 = t0 + 3600_000L
        DeadLinkManager.syncRemoteDeadStreams(
            generation = 10L,
            entries = listOf(
                DeadStreamEntry(
                    url = url,
                    confirmedAt = t1 / 1000L,
                    expiresAt = (t1 / 1000L) + 20_000L
                )
            ),
            nowMs = t1
        )
        assertFalse(DeadLinkManager.isRemoteDead(url, t0 + 6 * 3600_000L + 1000L))

        // Newer generation 11L omitting the URL immediately un-tombstones it
        DeadLinkManager.syncRemoteDeadStreams(generation = 11L, entries = emptyList(), nowMs = t0)
        assertFalse(DeadLinkManager.isRemoteDead(url, t0))
    }

    @Test
    fun b09_localUserOverrideStaysFirstPriority() {
        val cfg = RemoteConfig(
            generation = 3L,
            sources = SourcesContainer(
                kkphim = SourceConfig(
                    name = "KKPhim",
                    apiBase = "https://remote-kk.example",
                    mirrors = listOf("https://remote-kk.example", "https://remote-kk2.example"),
                    enabled = true
                )
            )
        )
        RemoteConfigManager.applyParsedConfigForTests(
            cfg = cfg,
            overrides = mapOf("kkphim_url" to "https://user-custom-kk.example/v1/api/")
        )
        val mirrors = RemoteConfigManager.getKkphimMirrors()
        assertEquals("https://user-custom-kk.example", mirrors.first())
        assertTrue(mirrors.size <= 3)
    }

    @Test
    fun b10_vsmovNormalizesToSingleApiSuffix() {
        assertEquals("https://vsmov.com/api", RemoteConfigManager.normalizeVsmovBase("https://vsmov.com"))
        assertEquals("https://vsmov.com/api", RemoteConfigManager.normalizeVsmovBase("https://vsmov.com/api/"))
        val cfg = RemoteConfig(
            generation = 4L,
            sources = SourcesContainer(
                vsmov = SourceConfig(
                    name = "VSMov",
                    apiBase = "https://vsmov.com",
                    mirrors = listOf("https://vsmov.com/api", "https://vs2.example/"),
                    enabled = true
                )
            )
        )
        RemoteConfigManager.applyParsedConfigForTests(cfg)
        val mirrors = RemoteConfigManager.getVsmovMirrors()
        assertTrue(mirrors.all { it.endsWith("/api") && !it.endsWith("/api/api") })
        assertEquals(listOf("https://vsmov.com/api", "https://vs2.example/api"), mirrors)
    }

    @Test
    fun b11_nguonCSeparatesOriginAndApiFilmBase() {
        assertEquals("https://phim.nguonc.com", RemoteConfigManager.deriveNguonCOrigin("https://phim.nguonc.com/api/film"))
        assertEquals("https://phim.nguonc.com", RemoteConfigManager.deriveNguonCOrigin("https://phim.nguonc.com/api/films/phim-moi-cap-nhat"))
        assertEquals("https://mirror.nguonc.example/api/film", RemoteConfigManager.normalizeNguonCFilmBase("https://mirror.nguonc.example/"))
    }

    @Test
    fun b12_coBePhimKeepsFrontendRefererSeparateFromBackend() {
        val cfg = RemoteConfig(
            generation = 4L,
            sources = SourcesContainer(
                cobephim = SourceConfig(
                    name = "CoBePhim",
                    apiBase = "https://cobephim.newdomain",
                    apiBackend = "https://backend.darkbytes.example",
                    mirrors = listOf("https://cobephim.newdomain", "https://cobephim.help"),
                    enabled = true
                )
            )
        )
        RemoteConfigManager.applyParsedConfigForTests(cfg)
        assertEquals(listOf("https://cobephim.newdomain", "https://cobephim.help"), RemoteConfigManager.getCoBeFrontendMirrors())
        assertEquals("https://backend.darkbytes.example", RemoteConfigManager.getCoBePhimBackendUrl())
    }

    @Test
    fun b13ToB15_channelIdentityAndProgressiveCooldown() {
        val channels = listOf(
            TvChannel(id = "vtv1", name = "VTV1 HD", groupTitle = "VTV", streamUrl = "https://a/1.m3u8"),
            TvChannel(id = "thvl1", name = "THVL1 HD", groupTitle = "Vĩnh Long", streamUrl = "https://a/2.m3u8")
        )
        assertEquals(1, MovieRepository.resolveRefreshedChannelIndex(channels, "thvl1"))
        assertEquals(-1, MovieRepository.resolveRefreshedChannelIndex(channels, "missing_ch"))
        assertEquals(0L, MovieRepository.liveCloudHealCooldownMs(0))
        assertEquals(30_000L, MovieRepository.liveCloudHealCooldownMs(1))
        assertEquals(60_000L, MovieRepository.liveCloudHealCooldownMs(2))
    }

    @Test
    fun b16_disabledOphimNeverEntersKkphimFallbacks() {
        val cfg = RemoteConfig(
            generation = 5L,
            sources = SourcesContainer(
                kkphim = SourceConfig(name = "KKPhim", apiBase = "https://phimapi.com", enabled = true),
                ophim = SourceConfig(name = "OPhim", apiBase = "https://ophim.cc", enabled = false)
            )
        )
        RemoteConfigManager.applyParsedConfigForTests(cfg)
        assertFalse(RemoteConfigManager.isSourceEnabled("ophim"))
        assertFalse(RemoteConfigManager.getKkphimMirrors().any { it.contains("ophim") })
    }

    @Test
    fun b17_cacheBustOnlyTouchesOwnedRawGithubUrls() {
        val ownedRaw = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/sources.json"
        val busted = RemoteConfigManager.appendCacheBustForOwnedRawUrl(ownedRaw, bucket = 42L)
        assertEquals("$ownedRaw?cb=42", busted)

        val signedStream = "https://cdn.example.com/live/vtv1/index.m3u8?token=abc&expires=999999"
        assertEquals(signedStream, RemoteConfigManager.appendCacheBustForOwnedRawUrl(signedStream, bucket = 42L))

        val externalCdn = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/sources.json"
        assertEquals(externalCdn, RemoteConfigManager.appendCacheBustForOwnedRawUrl(externalCdn, bucket = 42L))
    }

    @Test
    fun b18_shouldFailoverSkipsJson404ButRetries5xxAndHtmlBlock() {
        assertFalse(MovieRepository.shouldFailoverOnDetailResponse(404, "{\"status\":false,\"msg\":\"not found\"}"))
        assertTrue(MovieRepository.shouldFailoverOnDetailResponse(404, "<html>404 Not Found</html>"))
        assertTrue(MovieRepository.shouldFailoverOnDetailResponse(502, ""))
        assertTrue(MovieRepository.shouldFailoverOnDetailResponse(403, "{}"))
    }

    @Test
    fun r19_generationTwoToZeroPreservesConfigAndTombstones() {
        val nowMs = System.currentTimeMillis()
        val deadUrl = "https://dead-gen2.example/vtv1.m3u8"
        val gen2 = RemoteConfig(
            generation = 2L,
            primaryDomain = "https://gen2.example",
            deadStreams = listOf(
                DeadStreamEntry(url = deadUrl, confirmedAt = nowMs / 1000L, expiresAt = (nowMs / 1000L) + 3600L)
            ),
            sources = SourcesContainer(
                kkphim = SourceConfig(name = "KK", apiBase = "https://gen2.example", enabled = true)
            )
        )
        RemoteConfigManager.applyParsedConfigForTests(gen2)
        assertEquals("https://gen2.example", RemoteConfigManager.getBaseUrl())
        assertTrue(DeadLinkManager.isRemoteDead(deadUrl, nowMs))

        assertFalse(RemoteConfigManager.shouldAcceptIncomingConfig(currentGen = 2L, incomingGen = 0L))
        val legacyGen0 = RemoteConfig(
            generation = 0L,
            primaryDomain = "https://legacy-gen0.example",
            deadStreams = emptyList(),
            sources = SourcesContainer(
                kkphim = SourceConfig(name = "KK", apiBase = "https://legacy-gen0.example", enabled = true)
            )
        )
        RemoteConfigManager.applyParsedConfigForTests(legacyGen0)
        assertEquals("https://gen2.example", RemoteConfigManager.getBaseUrl())
        DeadLinkManager.syncRemoteDeadStreams(generation = 0L, entries = emptyList(), nowMs = nowMs)
        assertTrue(DeadLinkManager.isRemoteDead(deadUrl, nowMs))
    }

    @Test
    fun r20_hashMismatchWith97ExtinfEntriesIsRejected() {
        val body97 = buildString {
            append("#EXTM3U\n")
            for (i in 1..97) {
                append("#EXTINF:-1,Channel ").append(i).append('\n')
                append("https://cdn.example/ch").append(i).append("/index.m3u8\n")
            }
        }
        val expectedHash = "0".repeat(64)
        assertFalse(MovieRepository.isPlaylistHashValid(body97, expectedHash))
        assertTrue(MovieRepository.isPlaylistHashValid(body97, MovieRepository.sha256Hex(body97)))
        assertTrue(MovieRepository.isPlaylistHashValid(body97, null))
    }

    @Test
    fun r21_olderFullRefreshCannotOverwriteNewerFastRefresh() {
        assertFalse(MovieRepository.shouldPublishTvSnapshot(currentGen = 3L, currentTsMs = 2000L, incomingGen = 2L, incomingTsMs = 9999L))
        assertFalse(MovieRepository.shouldPublishTvSnapshot(currentGen = 3L, currentTsMs = 2000L, incomingGen = 3L, incomingTsMs = 1500L))
        assertTrue(MovieRepository.shouldPublishTvSnapshot(currentGen = 3L, currentTsMs = 2000L, incomingGen = 3L, incomingTsMs = 2500L))
        assertTrue(MovieRepository.shouldPublishTvSnapshot(currentGen = 3L, currentTsMs = 2000L, incomingGen = 4L, incomingTsMs = 1000L))

        val tmpDir = java.nio.file.Files.createTempDirectory("duytv_r21_test").toFile()
        try {
            AppCacheManager.resetCleanTvWriteStateForTests()
            val gen3Body = "#EXTM3U\n#EXTINF:-1,VTV1 HD\nhttps://gen3.example/vtv1/index.m3u8\n"
            val staleGen2Body = "#EXTM3U\n#EXTINF:-1,VTV1 HD\nhttps://gen2-stale.example/vtv1/index.m3u8\n"
            val sameGenOlderBody = "#EXTM3U\n#EXTINF:-1,VTV1 HD\nhttps://gen3-old.example/vtv1/index.m3u8\n"
            assertTrue(AppCacheManager.writeCleanTvM3uIfNewer(tmpDir, gen3Body, generation = 3L, timestampMs = 2000L, fileName = "clean.m3u"))
            assertFalse(AppCacheManager.writeCleanTvM3uIfNewer(tmpDir, staleGen2Body, generation = 2L, timestampMs = 9999L, fileName = "clean.m3u"))
            assertFalse(AppCacheManager.writeCleanTvM3uIfNewer(tmpDir, sameGenOlderBody, generation = 3L, timestampMs = 1500L, fileName = "clean.m3u"))
            assertEquals(gen3Body, java.io.File(tmpDir, "clean.m3u").readText(Charsets.UTF_8))

            val gen3Tv = TvSportsData(channels = listOf(TvChannel(id = "vtv1", name = "VTV1 HD", streamUrl = "https://gen3.example/vtv1.m3u8")))
            val staleGen2Tv = TvSportsData(channels = listOf(TvChannel(id = "vtv1", name = "VTV1 HD", streamUrl = "https://gen2-stale.example/vtv1.m3u8")))
            val sameGenOldTv = TvSportsData(channels = listOf(TvChannel(id = "vtv1", name = "VTV1 HD", streamUrl = "https://gen3-old.example/vtv1.m3u8")))
            assertTrue(AppCacheManager.writeTvSportsIfNewer(tmpDir, gen3Tv, generation = 3L, timestampMs = 2000L, fileName = "tv_sports.json"))
            assertFalse(AppCacheManager.writeTvSportsIfNewer(tmpDir, staleGen2Tv, generation = 2L, timestampMs = 9999L, fileName = "tv_sports.json"))
            assertFalse(AppCacheManager.writeTvSportsIfNewer(tmpDir, sameGenOldTv, generation = 3L, timestampMs = 1500L, fileName = "tv_sports.json"))
            val diskTvText = java.io.File(tmpDir, "tv_sports.json").readText(Charsets.UTF_8)
            assertTrue(diskTvText.contains("gen3.example"))
            assertFalse(diskTvText.contains("gen2-stale.example"))
            assertFalse(diskTvText.contains("gen3-old.example"))
        } finally {
            AppCacheManager.resetCleanTvWriteStateForTests()
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun r22_allProvidersTolerateNullAndBlankMirrorElements() {
        val json = """
            {
              "schema_version": 2,
              "generation": 7,
              "sources": {
                "kkphim": { "name": "KKPhim", "api_base": "https://phimapi.com", "mirrors": [null, "", "https://valid-kk.example"], "enabled": true },
                "vsmov": { "name": "VSMov", "api_base": "https://vsmov.com/api", "mirrors": [null, "  ", "https://valid-vs.example"], "enabled": true },
                "nguonc": { "name": "NguonC", "api_base": "https://phim.nguonc.com/api/film", "mirrors": [null, "", "https://valid-nc.example/api/film"], "enabled": true },
                "cobephim": { "name": "CoBePhim", "api_base": "https://cobephim.help", "mirrors": [null, "", "https://valid-cobe.example"], "enabled": true },
                "torrent4k": { "name": "YTS", "mirrors": [null, "", "https://valid-yts.example"], "enabled": true }
              }
            }
        """.trimIndent()
        val parsed = RemoteConfigManager.parseRemoteConfigJson(json)
        assertNotNull(parsed)
        RemoteConfigManager.applyParsedConfigForTests(parsed!!)
        assertEquals(listOf("https://phimapi.com", "https://valid-kk.example"), RemoteConfigManager.getKkphimMirrors())
        assertEquals(listOf("https://vsmov.com/api", "https://valid-vs.example/api"), RemoteConfigManager.getVsmovMirrors())
        assertEquals(listOf("https://phim.nguonc.com", "https://valid-nc.example"), RemoteConfigManager.getNguonCOrigins())
        assertEquals(listOf("https://cobephim.help", "https://valid-cobe.example"), RemoteConfigManager.getCoBeFrontendMirrors())
        assertEquals(listOf("https://valid-yts.example"), RemoteConfigManager.getYtsMirrors())
    }
}
