package com.duytv.app.data

import com.google.gson.Gson
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class MovieRepository {
    private val client: OkHttpClient by lazy {
        com.duytv.app.util.SharedHttpClients.newClientBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private class SafeHttpBody(private val text: String) {
        fun string(): String = text
    }

    private class SafeHttpResponse(
        val isSuccessful: Boolean,
        bodyText: String?,
        val code: Int = 0,
        val errorBodyText: String? = null
    ) {
        val body: SafeHttpBody? = if (bodyText != null) SafeHttpBody(bodyText) else null
    }

    private suspend fun executeSafe(req: Request): SafeHttpResponse =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val call = client.newCall(req)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    if (cont.isActive) cont.resumeWith(Result.failure(e))
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    val result = try {
                        response.use { res ->
                            val rawBody = if (res.isSuccessful) res.body?.string() else null
                            val errSnippet = if (!res.isSuccessful && res.code == 404) {
                                try { res.peekBody(256).string() } catch (_: Exception) { null }
                            } else null
                            SafeHttpResponse(res.isSuccessful, rawBody, res.code, errSnippet)
                        }
                    } catch (e: Exception) {
                        if (cont.isActive) cont.resumeWith(Result.failure(e))
                        return
                    }
                    if (cont.isActive) cont.resumeWith(Result.success(result))
                }
            })
        }

    private val gson = Gson()
    private val fastCleanTvMutex = kotlinx.coroutines.sync.Mutex()
    private val tvPublishLock = Any()
    @Volatile
    private var lastPublishedTvGeneration: Long = -1L
    @Volatile
    private var lastPublishedTvTimestampMs: Long = 0L

    @Volatile
    private var cachedTvSports: TvSportsData? = null
    @Volatile
    private var lastTvSportsFetchTime: Long = 0L

    suspend fun getTvAndSportsData(forceRefresh: Boolean = false): TvSportsData = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val cachedSnapshot = cachedTvSports
        if (!forceRefresh && cachedSnapshot != null && (now - lastTvSportsFetchTime < 5 * 60 * 1000L)) {
            return@withContext cachedSnapshot
        }
        if (forceRefresh) {
            try { RemoteConfigManager.refreshIfStale(90_000L) } catch (_: Exception) {}
        }

        val sportsUrl = RemoteConfigManager.DEFAULT_SPORTS_M3U
        val tvUrl = RemoteConfigManager.DEFAULT_TV_M3U
        val a3IptvUrl = RemoteConfigManager.getA3IptvUrl()
        val coocaaUrl = RemoteConfigManager.COOCAA_SPORTS_M3U
        val iptvOrgVnUrl = RemoteConfigManager.IPTV_ORG_VN_M3U
        val iptvOrgSportsUrl = RemoteConfigManager.IPTV_ORG_SPORTS_M3U
        val giangnamUrl = RemoteConfigManager.GIANGNAM_IPTV_M3U
        val duytvCleanTvUrl = RemoteConfigManager.getCleanTvM3uUrl()
        val customEntries = RemoteConfigManager.getCustomSportsSources()

        val fetchLimit = Semaphore(4)
        suspend fun fetchPlaylistText(url: String, userAgent: String, noCache: Boolean = false): String? {
            if (url.isBlank()) return null
            return fetchLimit.withPermit {
                try {
                    val reqB = Request.Builder()
                        .url(url)
                        .header("User-Agent", userAgent)
                    if (noCache) reqB.header("Cache-Control", "no-cache")
                    val res = executeSafe(reqB.build())
                    val primaryText = if (!res.isSuccessful) null else {
                        res.body?.string()?.takeIf { body ->
                            !com.duytv.app.util.HlsAdBlockEngine.isIspHtmlBlockPageResponse(null, body)
                        }
                    }
                    if (primaryText != null) return@withPermit primaryText
                    val cdnMirror = com.duytv.app.util.HlsAdBlockEngine.toJsDelivrMirrorUrlOrNull(url)
                    if (cdnMirror != null) {
                        val mirrorReqB = Request.Builder().url(cdnMirror).header("User-Agent", userAgent)
                        if (noCache) mirrorReqB.header("Cache-Control", "no-cache")
                        val mRes = executeSafe(mirrorReqB.build())
                        if (!mRes.isSuccessful) null else {
                            mRes.body?.string()?.takeIf { body ->
                                !com.duytv.app.util.HlsAdBlockEngine.isIspHtmlBlockPageResponse(null, body)
                            }
                        }
                    } else null
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    null
                }
            }
        }

        val khogaApiDef = async { fetchLimit.withPermit { fetchKhoGaLiveApiMatches(now) } }
        val giangnamDef = async { fetchPlaylistText(giangnamUrl, "TiviMate/4.7.0") }
        val duytvCleanTvDef = async {
            fetchPlaylistText(duytvCleanTvUrl, "TiviMate/4.7.0", noCache = forceRefresh)
                ?: fetchPlaylistText(RemoteConfigManager.DUYTV_CLEAN_TV_M3U_CDN_FALLBACK, "TiviMate/4.7.0", noCache = forceRefresh)
        }
        val a3IptvDef = async { fetchPlaylistText(a3IptvUrl, "TiviMate/4.7.0") }
        val dynamicSportsM3uUrls = RemoteConfigManager.getSportsM3uEndpoints()
            .filterNot { it == coocaaUrl || it == giangnamUrl || it == iptvOrgSportsUrl }
        val sportsDef = async {
            val urls = buildList {
                if (sportsUrl.isNotBlank()) add(sportsUrl)
                addAll(dynamicSportsM3uUrls)
            }.distinct()
            urls.mapNotNull { u -> fetchPlaylistText(u, "Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/2.8.6", noCache = true) }
                .joinToString("\n")
                .ifBlank { null }
        }
        val tvDef = async { fetchPlaylistText(tvUrl, "TiviMate/4.7.0") }
        val coocaaDef = async { fetchPlaylistText(coocaaUrl, "TiviMate/4.7.0") }
        val iptvOrgVnDef = async { fetchPlaylistText(iptvOrgVnUrl, "TiviMate/4.7.0") }
        val iptvOrgSportsDef = async { fetchPlaylistText(iptvOrgSportsUrl, "TiviMate/4.7.0") }

        val customDefs = customEntries.mapIndexed { idx, rawEntry ->
            async {
                try {
                    if (rawEntry.contains("|")) {
                        val titlePart = rawEntry.substringBefore("|").trim()
                        val urlPart = rawEntry.substringAfter("|").trim()
                        val teams = titlePart.split(Regex("\\s+vs\\s+|\\s+-\\s+", RegexOption.IGNORE_CASE))
                        val home = teams.getOrNull(0)?.trim()?.ifBlank { titlePart } ?: titlePart
                        val away = teams.getOrNull(1)?.trim()?.ifBlank { "Trực Tiếp" } ?: "Trực Tiếp"
                        val currentClock = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(now))
                        TvSportsData(
                            matches = listOf(
                                FootballMatchGroup(
                                    id = "custom_match_${idx}_${home}_${away}",
                                    homeTeam = home,
                                    awayTeam = away,
                                    kickoffTime = currentClock,
                                    tournament = "🔥 NGUỒN BÓNG ĐÁ TỰ THÊM",
                                    logo = null,
                                    streams = listOf(MatchStreamItem(titlePart, "Nguồn Tự Thêm", urlPart))
                                )
                            )
                        )
                    } else if (rawEntry.substringBefore("?").endsWith(".m3u8", ignoreCase = true) ||
                        rawEntry.substringBefore("?").endsWith(".ts", ignoreCase = true)
                    ) {
                        val currentClock = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(now))
                        TvSportsData(
                            matches = listOf(
                                FootballMatchGroup(
                                    id = "custom_stream_$idx",
                                    homeTeam = "Trận Cầu Trực Tiếp",
                                    awayTeam = "Nguồn #${idx + 1}",
                                    kickoffTime = currentClock,
                                    tournament = "🔥 LUỒNG BÓNG ĐÁ TỰ THÊM",
                                    logo = null,
                                    streams = listOf(MatchStreamItem("Luồng Trực Tiếp #${idx + 1}", "Server VIP", rawEntry))
                                )
                            )
                        )
                    } else {
                        val body = fetchLimit.withPermit {
                            val req = Request.Builder()
                                .url(rawEntry)
                                .header("User-Agent", "TiviMate/4.7.0")
                                .build()
                            val res = executeSafe(req)
                            if (res.isSuccessful) res.body?.string() else null
                        }
                        if (!body.isNullOrBlank()) parseM3uData(body, "Bóng Đá") else TvSportsData()
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    TvSportsData()
                }
            }
        }

        val khogaApiMatches = khogaApiDef.await()
        val sportsBody = sportsDef.await()
        val tvBody = tvDef.await()
        val a3IptvBody = a3IptvDef.await()
        val coocaaBody = coocaaDef.await()
        val iptvOrgVnBody = iptvOrgVnDef.await()
        val iptvOrgSportsBody = iptvOrgSportsDef.await()
        val giangnamBody = giangnamDef.await()
        val duytvCleanTvBody = duytvCleanTvDef.await()
        val customResults = customDefs.map { it.await() }

        val parsedSports = if (!sportsBody.isNullOrBlank()) parseM3uData(sportsBody, "Bóng Đá") else TvSportsData()
        val parsedTv = if (!tvBody.isNullOrBlank()) parseM3uData(tvBody, "Truyền Hình") else TvSportsData()
        val parsedA3 = if (!a3IptvBody.isNullOrBlank()) parseM3uData(a3IptvBody, "Truyền Hình VIP") else TvSportsData()
        val parsedCoocaa = if (!coocaaBody.isNullOrBlank()) parseM3uData(coocaaBody, "Thể Thao") else TvSportsData()
        val parsedIptvOrgVn = if (!iptvOrgVnBody.isNullOrBlank()) parseM3uData(iptvOrgVnBody, "Truyền Hình") else TvSportsData()
        val parsedIptvOrgSports = if (!iptvOrgSportsBody.isNullOrBlank()) parseM3uData(iptvOrgSportsBody, "Thể Thao") else TvSportsData()
        val parsedGiangnam = if (!giangnamBody.isNullOrBlank()) parseM3uData(giangnamBody, "Bóng Đá & Truyền Hình") else TvSportsData()
        val snapshotGen = RemoteConfigManager.getCurrentGeneration()
        val expectedCleanSha = RemoteConfigManager.getExpectedPlaylistSha256()
        val verifiedCleanTvBody = if (!duytvCleanTvBody.isNullOrBlank() && duytvCleanTvBody.contains("#EXTM3U") &&
            isPlaylistHashValid(duytvCleanTvBody, expectedCleanSha)
        ) {
            duytvCleanTvBody
        } else {
            null
        }
        val parsedDuytvCleanTv = if (verifiedCleanTvBody != null) {
            parseM3uData(verifiedCleanTvBody, "Truyền Hình")
        } else {
            val fallbackM3u = AppCacheManager.loadCleanTvM3uFallback()
            if (!fallbackM3u.isNullOrBlank()) {
                parseM3uData(fallbackM3u, "Truyền Hình")
            } else {
                TvSportsData()
            }
        }

        // 1. Gộp tất cả kênh truyền hình theo đúng tầng ưu tiên (GitHub Clean M3U > Official > Community)
        val officialChannels = getVerifiedOfficialChannels()
        val customChannels = customResults.flatMap { it.channels }
        val communityChannels = parsedGiangnam.channels + parsedA3.channels + customChannels + parsedTv.channels + parsedIptvOrgVn.channels + parsedSports.channels + parsedCoocaa.channels + parsedIptvOrgSports.channels
        val mergedChannels = mergeChannelTiers(
            cleanChannels = parsedDuytvCleanTv.channels,
            officialChannels = officialChannels,
            communityChannels = communityChannels
        )

        // 2. Gộp các trận bóng từ tất cả nguồn (Nguồn tự thêm + Kho Gà Live API + GiangNam + Kho Gà M3U + CooCaa + IPTV) & lọc bỏ trận đã kết thúc (FINISHED)
        val customMatches = customResults.flatMap { it.matches }
        val rawMatches = mergeAndDeduplicateMatches(
            customMatches + khogaApiMatches + parsedGiangnam.matches + parsedSports.matches + parsedCoocaa.matches + parsedTv.matches + parsedA3.matches
        )
        val activeMatches = rawMatches.filter { m ->
            m.streams.isNotEmpty() && MatchStateHelper.calculateMatchState(m.kickoffTime, now).status != MatchStatus.FINISHED
        }.sortedWith(
            compareBy<FootballMatchGroup> { m ->
                when (MatchStateHelper.calculateMatchState(m.kickoffTime, now).status) {
                    MatchStatus.LIVE -> 0
                    MatchStatus.UPCOMING -> 1
                    MatchStatus.FINISHED -> 2
                }
            }.thenBy { m ->
                MatchStateHelper.calculateMatchState(m.kickoffTime, now).remainingMillis
            }
        )

        val result = TvSportsData(
            matches = activeMatches,
            channels = mergedChannels
        )

        synchronized(tvPublishLock) {
            if (shouldPublishTvSnapshot(lastPublishedTvGeneration, lastPublishedTvTimestampMs, snapshotGen, now)) {
                cachedTvSports = result
                lastTvSportsFetchTime = now
                lastPublishedTvGeneration = snapshotGen
                lastPublishedTvTimestampMs = now
                if (verifiedCleanTvBody != null) {
                    AppCacheManager.saveCleanTvM3u(verifiedCleanTvBody, generation = snapshotGen, timestampMs = now)
                }
                AppCacheManager.saveTvSports(result, generation = snapshotGen, timestampMs = now)
                result
            } else {
                cachedTvSports ?: result
            }
        }
    }

    /** Làm mới nhanh duy nhất config/sources.json + tv_channels_clean.m3u khi kênh đang xem lỗi hết link. */
    suspend fun refreshCleanTvChannelsFast(): TvSportsData? = withContext(Dispatchers.IO) {
        fastCleanTvMutex.withLock {
            val startTs = System.currentTimeMillis()
            val cfg = try {
                RemoteConfigManager.fetchRemoteConfig(forceCacheBust = true)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }
            val snapshotGen = cfg?.generation ?: RemoteConfigManager.getCurrentGeneration()
            val expectedSha = cfg?.playlistSha256?.trim()?.lowercase()?.takeIf { it.length == 64 }
                ?: RemoteConfigManager.getExpectedPlaylistSha256()
            val candidateUrls = listOf(
                RemoteConfigManager.appendCacheBustForOwnedRawUrl(RemoteConfigManager.getCleanTvM3uUrl()),
                RemoteConfigManager.DUYTV_CLEAN_TV_M3U_CDN_FALLBACK
            ).distinct()

            var matchedBody: String? = null

            for (url in candidateUrls) {
                try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "TiviMate/4.7.0")
                        .header("Cache-Control", "no-cache")
                        .build()
                    val res = executeSafe(req)
                    if (!res.isSuccessful) continue
                    val body = res.body?.string() ?: continue
                    if (!body.contains("#EXTM3U") || com.duytv.app.util.HlsAdBlockEngine.isIspHtmlBlockPageResponse(null, body)) continue
                    if (isPlaylistHashValid(body, expectedSha)) {
                        matchedBody = body
                        break
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }

            // Khi có expectedSha mà cả raw & CDN đều sai hash: giữ nguyên LKG, không ghi đè cache!
            val finalBody = matchedBody ?: return@withLock null
            val cleanTv = parseM3uData(finalBody, "Truyền Hình")
            if (cleanTv.channels.isEmpty()) return@withLock null
            val existingCommunity = cachedTvSports?.channels.orEmpty()
            val mergedChannels = mergeChannelTiers(
                cleanChannels = cleanTv.channels,
                officialChannels = getVerifiedOfficialChannels(),
                communityChannels = existingCommunity
            )
            if (mergedChannels.isEmpty()) return@withLock null
            val updated = TvSportsData(
                matches = cachedTvSports?.matches.orEmpty(),
                channels = mergedChannels
            )
            synchronized(tvPublishLock) {
                if (shouldPublishTvSnapshot(lastPublishedTvGeneration, lastPublishedTvTimestampMs, snapshotGen, startTs)) {
                    cachedTvSports = updated
                    lastTvSportsFetchTime = startTs
                    lastPublishedTvGeneration = snapshotGen
                    lastPublishedTvTimestampMs = startTs
                    AppCacheManager.saveCleanTvM3u(finalBody, generation = snapshotGen, timestampMs = startTs)
                    AppCacheManager.saveTvSports(updated, generation = snapshotGen, timestampMs = startTs)
                    updated
                } else {
                    cachedTvSports
                }
            }
        }
    }

    companion object {
        private val REGEX_DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
        private val REGEX_BRACKETS = Regex("\\[.*?]")
        private val REGEX_PARENS = Regex("\\(.*?\\)")
        private val REGEX_NON_ALNUM_PLUS = Regex("[^a-z0-9+]")
        private val REGEX_QUALITY_TOKENS = Regex("\\b(fhd|uhd|4k|1080p|720p|hd|sd|hevc|h265|vip|backup|du phong|tv|kenh|dai|truyen hinh)\\b")
        private val REGEX_NON_ALNUM = Regex("[^a-z0-9]")
        private val REGEX_SCTV_NUM = Regex("sctv(\\d{1,2})(?:$|[^0-9])")

        // Danh sách tĩnh các domain chết / DRM khóa cứng / độc hại / wrapper trùng đích bị loại ngay khi đọc M3U cộng đồng
        private val BLOCKED_DEAD_STREAM_PATTERNS = listOf(
            ".coin",
            "dropboxusercontent.coin",
            "vnns.net",
            "freem3u.xyz/live/",
            "dethich.pw",
            "bugsfreeweb.github.io",
            "fox-foxnewsnow-samsungus.amagi.tv",
            "carubantv.id",
            "hellasnet.tv",
            "error.mp4",
            "vmttv.dpdns.org",
            "bsod999cuteptgyoutuber",
            "sctvonline.vn",
            "/manifest/sctv15/",
            "/manifest/sctv17/",
            "/manifest/sctv22/"
        )

        internal fun resolveOriginReferer(apiUrl: String): String = try {
            val u = java.net.URI(apiUrl)
            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) "${u.scheme}://${u.host}/"
            else "https://khoga1.live/"
        } catch (_: Exception) {
            "https://khoga1.live/"
        }

        internal fun isBlockedDeadStreamUrl(url: String): Boolean {
            if (url.isBlank()) return true
            val lower = url.lowercase()
            return BLOCKED_DEAD_STREAM_PATTERNS.any { lower.contains(it) }
        }

        internal fun sha256Hex(text: String): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            return buildString(digest.size * 2) {
                for (b in digest) {
                    append("%02x".format(b))
                }
            }
        }

        internal fun isPlaylistHashValid(body: String, expectedSha256: String?): Boolean {
            val expected = expectedSha256?.trim()?.lowercase()?.takeIf { it.length == 64 } ?: return true
            return sha256Hex(body) == expected
        }

        internal fun shouldPublishTvSnapshot(
            currentGen: Long,
            currentTsMs: Long,
            incomingGen: Long,
            incomingTsMs: Long
        ): Boolean {
            if (currentGen > 0L && incomingGen < currentGen) return false
            if (incomingGen == currentGen && incomingTsMs < currentTsMs) return false
            return true
        }

        internal fun shouldFailoverOnDetailResponse(code: Int, body: String?): Boolean {
            if (code == 404 && !body.isNullOrBlank() && body.trimStart().startsWith("{")) return false
            return true
        }

        internal fun resolveRefreshedChannelIndex(
            refreshedChannels: List<TvChannel>,
            targetChannelKey: String
        ): Int = refreshedChannels.indexOfFirst { normalizeChannelKey(it.name) == targetChannelKey }

        internal fun liveCloudHealCooldownMs(healCount: Int): Long = when (healCount) {
            0 -> 0L
            1 -> 30_000L
            2 -> 60_000L
            else -> 120_000L
        }

        fun normalizeChannelKey(rawName: String): String {
            val noAccent = java.text.Normalizer.normalize(rawName, java.text.Normalizer.Form.NFD)
                .replace(REGEX_DIACRITICS, "")
                .replace('đ', 'd').replace('Đ', 'D')
                .lowercase()
            val cleaned = noAccent
                .replace(REGEX_BRACKETS, " ")
                .replace(REGEX_PARENS, " ")
                .substringBefore(" - ")
                .replace(REGEX_QUALITY_TOKENS, " ")
                .trim()
            val compact = cleaned.replace(REGEX_NON_ALNUM_PLUS, "")

            return when {
                compact.contains("thvl1") || compact.contains("vinhlong1") -> "thvl1"
                compact.contains("thvl2") || compact.contains("vinhlong2") -> "thvl2"
                compact.contains("thvl3") || compact.contains("vinhlong3") -> "thvl3"
                compact.contains("thvl4") || compact.contains("vinhlong4") -> "thvl4"
                compact.contains("thvl5") || compact.contains("vinhlong5") -> "thvl5"
                compact.startsWith("vtvcab") -> compact
                compact.contains("vtv5tnb") || compact.contains("vtv5taynambo") -> "vtv5tnb"
                compact.contains("vtv5tn") || compact.contains("vtv5taynguyen") -> "vtv5tn"
                compact.contains("vtv10") -> "vtv10"
                compact.contains("vtv1") -> "vtv1"
                compact.contains("vtv2") -> "vtv2"
                compact.contains("vtv3") -> "vtv3"
                compact.contains("vtv4") -> "vtv4"
                compact.contains("vtv5") -> "vtv5"
                compact.contains("vtv6") || compact.contains("vtvcantho") -> "vtv6"
                compact.contains("vtv7") -> "vtv7"
                compact.contains("vtv8") -> "vtv8"
                compact.contains("vtv9") -> "vtv9"
                compact.contains("htvcthethao") || compact.contains("htvthethao") -> "htvcthethao"
                compact.contains("htvcphim") -> "htvcphim"
                compact.contains("htvcdulich") -> "htvcdulich"
                compact.contains("htvcgiadinh") -> "htvcgiadinh"
                compact.contains("htvcphunu") -> "htvcphunu"
                compact.contains("htvcthuanviet") -> "htvcthuanviet"
                compact.contains("htvc+") || compact.contains("htvcplus") -> "htvcplus"
                compact == "htv1" || compact.startsWith("htv1") -> "htv1"
                compact == "htv2" || compact.startsWith("htv2") || compact.contains("viechannel") -> "htv2"
                compact == "htv3" || compact.startsWith("htv3") -> "htv3"
                compact == "htv4" || compact.startsWith("htv4") -> "htv4"
                compact == "htv5" || compact.startsWith("htv5") -> "htv5"
                compact == "htv7" || compact.startsWith("htv7") -> "htv7"
                compact == "htv9" || compact.startsWith("htv9") -> "htv9"
                compact.contains("sctvphim") || compact.contains("sctvpth") -> "sctvpth"
                REGEX_SCTV_NUM.containsMatchIn(compact) -> "sctv${REGEX_SCTV_NUM.find(compact)?.groupValues?.getOrNull(1).orEmpty()}"
                compact.contains("antv") || compact.contains("anninhtv") -> "antv"
                compact.contains("qpvn") || compact.contains("quocphong") || compact.contains("qptv") -> "qpvn"
                compact.contains("hanoi1") || compact.contains("hntv1") -> "hanoi1"
                compact.contains("hanoi2") || compact.contains("hntv2") -> "hanoi2"
                compact.contains("quangninh1") || compact == "qtv1" || compact.startsWith("qtv1") -> "quangninh1"
                compact.contains("quangninh3") || compact == "qtv3" || compact.startsWith("qtv3") -> "quangninh3"
                compact.contains("dongnai1") || compact.contains("dnrtv1") -> "dongnai1"
                compact.contains("dongnai2") || compact.contains("dnrtv2") -> "dongnai2"
                compact.contains("dongthap2") || compact.contains("thdt2") -> "dongthap2"
                compact.contains("dongthap") || compact.contains("thdt") -> "dongthap1"
                compact.contains("cantho2") -> "cantho2"
                compact.contains("cantho3") -> "cantho3"
                compact.contains("cantho") || compact.contains("thtpct") -> "cantho1"
                compact.contains("angiang2") || compact == "atv2" -> "angiang2"
                compact.contains("angiang3") || compact == "atv3" -> "angiang3"
                compact.contains("angiang") || compact == "atv" || compact == "atv1" -> "angiang1"
                compact.contains("danang2") || compact.contains("drt2") -> "danang2"
                compact.contains("danang") || compact.contains("drt1") -> "danang1"
                compact.contains("haiphong3") || compact == "thp3" -> "haiphong3"
                compact.contains("haiphong") || compact == "thp" || compact == "thp1" -> "haiphong1"
                compact.contains("khanhhoa") || compact == "ktv" || compact == "ktv1" -> "khanhhoa1"
                compact.contains("hue") || compact == "trt" || compact == "trt1" -> "hue"
                compact.contains("tayninh") || compact == "ttv11" -> "tayninh"
                compact.contains("camau") || compact == "ctvcamau" -> "camau"
                compact.contains("nghean") || compact == "ntvnghean" -> "nghean"
                compact.contains("thainguyen") || compact == "tntv" -> "thainguyen"
                compact.contains("langson") || compact == "lstv" -> "langson"
                compact.contains("bacninh") || compact == "btvbacninh" -> "bacninh"
                else -> {
                    cleaned.replace(REGEX_NON_ALNUM, "").ifBlank { compact }
                }
            }
        }

        private fun rankStreamQuality(url: String): Int {
            val u = url.lowercase()
            return when {
                // Loại bỏ hoàn toàn các domain chết hoặc đã hết hạn (HTTP 502, 404, DNS expired, 403 Forbidden, .coin TLD)
                u.contains("vnns.net") || u.contains("freem3u.xyz") || u.contains("1011154949") ||
                u.contains("fptplay53.net") || u.contains("fptplay.net") ||
                u.contains("bugsfreeweb.github.io") || u.contains("fox-foxnewsnow-samsungus.amagi.tv") ||
                u.contains("carubantv.id") || u.contains("hellasnet.tv") ||
                u.contains("vmttv.dpdns.org") || u.contains(".coin") ||
                u.contains("dropboxusercontent.coin") || u.contains("dead.link") ||
                u.contains("bsod999cuteptgyoutuber") || u.contains("sctvonline.vn") ||
                u.contains("/manifest/sctv15/") || u.contains("/manifest/sctv17/") || u.contains("/manifest/sctv22/") -> -1000
                u.contains("a3iptv.goitoi.co") -> -500

                // Ưu tiên TUYỆT ĐỐI nguồn CDN chính thống quốc gia siêu ổn định (VTV Digital, Truyền hình số, VTV Prime)
                u.contains("vtvdigital.vn") || u.contains("truyenhinhso.vn") || u.contains("vtvprime.vn") -> 1600
                u.contains("livecdn-vthcm") -> 1400
                // Hạ ưu tiên dethich.pw (hay 404/timeout 3s) xuống sau các CDN chính thống & dự phòng nhanh
                u.contains("dethich.pw") -> 350

                // Ưu tiên luồng Full HD 8.5Mbps / 9.5Mbps / 1080p tốc độ cao
                u.contains("9.5mbps") || u.contains("8.5mbps") || u.contains("8mbps") || u.contains("6mbps") -> 1000
                u.contains("1080p") || u.contains("1080") || u.contains("fhd") || u.contains("fullhd") -> 950
                u.contains("cdn-fpt") -> 850
                u.contains("720p") || u.contains("hd") -> 600
                u.contains(".m3u8") || u.contains(".ts") -> 400
                u.contains("sd") || u.contains("480p") || u.contains("360p") -> 100
                else -> 200
            }
        }

        fun mergeChannelTiers(
            cleanChannels: List<TvChannel>,
            officialChannels: List<TvChannel>,
            communityChannels: List<TvChannel> = emptyList()
        ): List<TvChannel> {
            val keyOrder = LinkedHashSet<String>()
            val cleanByKey = LinkedHashMap<String, MutableList<TvChannel>>()
            val officialByKey = LinkedHashMap<String, MutableList<TvChannel>>()
            val communityByKey = LinkedHashMap<String, MutableList<TvChannel>>()

            fun bucketize(list: List<TvChannel>, target: LinkedHashMap<String, MutableList<TvChannel>>) {
                for (ch in list) {
                    if (ch.streamUrl.isBlank()) continue
                    val key = normalizeChannelKey(ch.name)
                    if (key.isBlank()) continue
                    keyOrder.add(key)
                    target.getOrPut(key) { mutableListOf() }.add(ch)
                }
            }

            bucketize(cleanChannels, cleanByKey)
            bucketize(officialChannels, officialByKey)
            bucketize(communityChannels, communityByKey)

            val result = mutableListOf<TvChannel>()
            for (key in keyOrder) {
                val cList = cleanByKey[key].orEmpty()
                val oList = officialByKey[key].orEmpty()
                val mList = communityByKey[key].orEmpty()
                val template = cList.firstOrNull() ?: oList.firstOrNull() ?: mList.firstOrNull() ?: continue

                val seenUrlKeys = LinkedHashSet<String>()
                fun filterUnique(urls: List<String>): List<String> = buildList {
                    for (u in urls) {
                        if (u.isBlank()) continue
                        if (rankStreamQuality(u) <= 0) continue
                        if (DeadLinkManager.isRemoteDead(u)) continue
                        val uKey = StreamPolicy.key(u)
                        if (seenUrlKeys.add(uKey)) add(u)
                    }
                }

                // Giữ NGUYÊN thứ tự GitHub-verified cho clean M3U; chỉ sort static quality cho official & community
                val cleanUrls = filterUnique(cList.flatMap { it.allStreamUrls() })
                val officialUrls = filterUnique(
                    oList.flatMap { it.allStreamUrls() }.sortedByDescending { rankStreamQuality(it) }
                )
                val communityUrls = filterUnique(
                    mList.flatMap { it.allStreamUrls() }.sortedByDescending { rankStreamQuality(it) }
                )
                val orderedCandidates = cleanUrls + officialUrls + communityUrls
                val healthyRanked = DeadLinkManager.rankHealthyStreams(template.name, orderedCandidates)
                val primary = healthyRanked.firstOrNull() ?: continue

                val allMeta = cList + oList + mList
                val bestLogo = allMeta.firstNotNullOfOrNull {
                    com.duytv.app.util.ChannelLogoResolver.resolveBundledLogoUri(it.id, it.name)
                } ?: allMeta.firstNotNullOfOrNull { ch ->
                    ch.logoUrl?.takeUnless { com.duytv.app.util.ChannelLogoResolver.isBrokenPlaceholderUrl(it) }
                } ?: com.duytv.app.util.ChannelLogoResolver.resolveEffectiveLogo(
                    key, template.name, template.logoUrl
                )

                result.add(
                    template.copy(
                        id = key,
                        logoUrl = bestLogo,
                        streamUrl = primary,
                        backupUrls = healthyRanked.drop(1)
                    )
                )
            }
            return result
        }

        fun mergeAndDeduplicateChannels(allInputs: List<TvChannel>): List<TvChannel> {
            val mergedMap = LinkedHashMap<String, TvChannel>()
            for (ch in allInputs) {
                if (ch.streamUrl.isBlank()) continue
                val key = normalizeChannelKey(ch.name)
                if (key.isBlank()) continue
                val existing = mergedMap[key]
                if (existing == null) {
                    val rawUrls = ch.allStreamUrls().filter { rankStreamQuality(it) > 0 }
                    if (rawUrls.isEmpty()) continue
                    val sortedUrls = rawUrls.sortedByDescending { rankStreamQuality(it) }
                    val healthyRanked = DeadLinkManager.rankHealthyStreams(ch.name, sortedUrls)
                    val primary = healthyRanked.firstOrNull() ?: continue
                    val resolvedLogo = com.duytv.app.util.ChannelLogoResolver.resolveEffectiveLogo(
                        ch.id, ch.name, ch.logoUrl
                    )
                    mergedMap[key] = ch.copy(
                        id = key,
                        logoUrl = resolvedLogo,
                        streamUrl = primary,
                        backupUrls = healthyRanked.drop(1)
                    )
                } else {
                    val combinedUrls = (existing.allStreamUrls() + ch.allStreamUrls()).distinct()
                        .filter { rankStreamQuality(it) > 0 }
                    if (combinedUrls.isEmpty()) continue
                    val sortedUrls = combinedUrls.sortedByDescending { rankStreamQuality(it) }
                    val healthyRanked = DeadLinkManager.rankHealthyStreams(existing.name, sortedUrls)
                    val primary = healthyRanked.firstOrNull()
                    if (primary == null) {
                        mergedMap.remove(key)
                        continue
                    }
                    val bestLogo = com.duytv.app.util.ChannelLogoResolver.resolveBundledLogoUri(existing.id, existing.name)
                        ?: com.duytv.app.util.ChannelLogoResolver.resolveBundledLogoUri(ch.id, ch.name)
                        ?: existing.logoUrl?.takeUnless { com.duytv.app.util.ChannelLogoResolver.isBrokenPlaceholderUrl(it) }
                        ?: ch.logoUrl?.takeUnless { com.duytv.app.util.ChannelLogoResolver.isBrokenPlaceholderUrl(it) }
                        ?: existing.logoUrl
                    mergedMap[key] = existing.copy(
                        id = key,
                        logoUrl = bestLogo,
                        streamUrl = primary,
                        backupUrls = healthyRanked.drop(1)
                    )
                }
            }
            return mergedMap.values.toList()
        }

        private fun normalizeTeamMatchKey(team: String): String {
            val noAccent = java.text.Normalizer.normalize(team, java.text.Normalizer.Form.NFD)
                .replace(REGEX_DIACRITICS, "")
                .replace('đ', 'd').replace('Đ', 'D')
                .lowercase()
            return noAccent
                .replace(Regex("\\b(fc|cf|sc|ac|afc|utd|united|city|club|clb|u23|u22|u19)\\b"), " ")
                .replace(REGEX_NON_ALNUM, "")
                .trim()
                .ifBlank { noAccent.replace(REGEX_NON_ALNUM, "") }
        }

        fun mergeAndDeduplicateMatches(allGroups: List<FootballMatchGroup>): List<FootballMatchGroup> {
            val merged = LinkedHashMap<String, FootballMatchGroup>()
            for (g in allGroups) {
                val homeNorm = normalizeTeamMatchKey(g.homeTeam)
                val awayNorm = normalizeTeamMatchKey(g.awayTeam)
                val timeKey = g.kickoffTime.trim()
                val exactKey = "${homeNorm}_vs_${awayNorm}_$timeKey"

                // Tìm xem đã có trận cùng giờ đá và trùng ít nhất 1 đội (hoặc cả 2 đội) chưa để gộp chung các link dự phòng
                val matchedKey = merged.keys.firstOrNull { k ->
                    k == exactKey || (
                        k.endsWith("_$timeKey") && timeKey.isNotBlank() && (
                            (homeNorm.length >= 4 && k.substringBefore("_vs_").contains(homeNorm)) ||
                            (awayNorm.length >= 4 && k.substringAfter("_vs_").substringBeforeLast("_").contains(awayNorm))
                        )
                    )
                } ?: exactKey

                val existing = merged[matchedKey]
                if (existing == null) {
                    merged[matchedKey] = g.copy(streams = g.streams.distinctBy { it.streamUrl })
                } else {
                    val combinedStreams = (existing.streams + g.streams).distinctBy { it.streamUrl }
                    merged[matchedKey] = existing.copy(
                        logo = existing.logo ?: g.logo,
                        tournament = if (existing.tournament.isNotBlank()) existing.tournament else g.tournament,
                        streams = combinedStreams
                    )
                }
            }
            return merged.values.toList()
        }

        private val REGEX_EPISODE_NUM_EXACT = Regex("""^(?:tập|tap|ep|episode|#|\s)*0*(\d+)$""", RegexOption.IGNORE_CASE)
        private val REGEX_EPISODE_NUM_PREFIX = Regex("""^(?:tập|tap|ep|episode|#)\s*0*(\d+)\b""", RegexOption.IGNORE_CASE)

        fun normalizeEpisodeKey(rawName: String): String {
            val clean = rawName.trim()
            if (clean.isEmpty()) return "1"
            val match = REGEX_EPISODE_NUM_EXACT.matchEntire(clean)
                ?: REGEX_EPISODE_NUM_PREFIX.find(clean)
            if (match != null) {
                val num = match.groupValues[1].toIntOrNull()
                if (num != null) return num.toString()
            }
            return clean.lowercase()
        }

        fun formatCanonicalEpisodeName(rawName: String): String {
            val clean = rawName.trim()
            if (clean.contains("seeds", ignoreCase = true) || clean.contains("Torrent", ignoreCase = true)) {
                return clean
            }
            val key = normalizeEpisodeKey(clean)
            return if (key.isNotEmpty() && key.all { it.isDigit() }) {
                "Tập $key"
            } else {
                clean.ifBlank { "Full" }
            }
        }

        fun isPlayableVodStreamOrToken(candidate: String?): Boolean {
            if (candidate.isNullOrBlank()) return false
            val u = candidate.trim()
            if (u.startsWith("cobe_ep_") || u.startsWith("vsmov_vid_") || u.startsWith("magnet:?")) return true
            if (u.contains("embed.php", ignoreCase = true) || u.contains("/embed/", ignoreCase = true)) return false
            if (u.contains("/video/", ignoreCase = true) && u.contains("streamvsmov", ignoreCase = true)) return false
            return u.startsWith("http", ignoreCase = true)
        }

        private fun extractEpisodeCandidates(ep: EpisodeItemDto): List<String> {
            val list = mutableListOf<String>()
            ep.linkM3u8?.trim()?.takeIf { isPlayableVodStreamOrToken(it) }?.let { list.add(it) }
            if (ep.slug.startsWith("cobe_ep_") || ep.slug.startsWith("vsmov_vid_")) list.add(ep.slug.trim())
            for (b in ep.backupStreams) {
                if (isPlayableVodStreamOrToken(b)) list.add(b.trim())
            }
            if (list.isEmpty()) {
                ep.linkEmbed?.trim()?.takeIf { isPlayableVodStreamOrToken(it) }?.let { list.add(it) }
            }
            return list.distinct()
        }

        fun mergeAndGroupEpisodes(
            rawList: List<EpisodeItemDto>,
            extraServerGroups: List<ServerGroupDto> = emptyList(),
            currentServerName: String = ""
        ): List<EpisodeItemDto> {
            if (rawList.isEmpty()) return emptyList()
            val grouped = LinkedHashMap<String, MutableList<EpisodeItemDto>>()
            for (ep in rawList) {
                val key = normalizeEpisodeKey(ep.name)
                grouped.getOrPut(key) { mutableListOf() }.add(ep)
            }

            val isDubbedServer = currentServerName.contains("Thuyết Minh", ignoreCase = true) ||
                currentServerName.contains("Lồng Tiếng", ignoreCase = true)

            val extraSameAudioByKey = HashMap<String, MutableList<String>>()
            val extraOtherAudioByKey = HashMap<String, MutableList<String>>()

            for (grp in extraServerGroups) {
                val grpDubbed = grp.serverName.contains("Thuyết Minh", ignoreCase = true) ||
                    grp.serverName.contains("Lồng Tiếng", ignoreCase = true)
                val targetMap = if (grpDubbed == isDubbedServer) extraSameAudioByKey else extraOtherAudioByKey
                for (ep in grp.serverData) {
                    val k = normalizeEpisodeKey(ep.name)
                    targetMap.getOrPut(k) { mutableListOf() }.addAll(extractEpisodeCandidates(ep))
                }
            }

            return grouped.map { (key, sameKeyEps) ->
                val firstEp = sameKeyEps.first()
                val ownCandidates = sameKeyEps.flatMap { extractEpisodeCandidates(it) }.distinct()
                val sameAudioBackups = extraSameAudioByKey[key].orEmpty()
                val otherAudioBackups = extraOtherAudioByKey[key].orEmpty()
                val allCandidates = (ownCandidates + sameAudioBackups + otherAudioBackups).distinct()

                val bestDirectM3u8 = ownCandidates.firstOrNull { it.startsWith("http", ignoreCase = true) }
                    ?: firstEp.linkM3u8?.takeIf { isPlayableVodStreamOrToken(it) }
                val bestTokenSlug = ownCandidates.firstOrNull { it.startsWith("cobe_ep_") || it.startsWith("vsmov_vid_") }
                    ?: firstEp.slug

                firstEp.copy(
                    name = formatCanonicalEpisodeName(firstEp.name),
                    slug = bestTokenSlug,
                    linkM3u8 = bestDirectM3u8,
                    backupStreams = allCandidates
                )
            }
        }

        fun getVerifiedOfficialChannels(): List<TvChannel> {
        return listOf(
            // ⭐ TRUYỀN HÌNH VĨNH LONG (THVL 1 - 4) - ĐÃ GỘP LINK DỰ PHÒNG VÀO 1 KÊNH DUY NHẤT
            TvChannel(
                id = "thvl1_hd",
                name = "THVL1 HD",
                logoUrl = "file:///android_asset/logos/thvl1.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong1tv/master.m3u8",
                groupTitle = "THVL Vĩnh Long",
                backupUrls = listOf("https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong1tv/playlist_720p.m3u8")
            ),
            TvChannel(
                id = "thvl2_hd",
                name = "THVL2 HD",
                logoUrl = "file:///android_asset/logos/thvl2.png",
                streamUrl = "https://tv.vietanhtv.top/vieon/vieon.php?id=thvl2-hd",
                groupTitle = "THVL Vĩnh Long"
            ),
            TvChannel(
                id = "thvl3_hd",
                name = "THVL3 HD",
                logoUrl = "file:///android_asset/logos/thvl3.png",
                streamUrl = "https://tv.vietanhtv.top/vieon/vieon.php?id=thvl3-hd",
                groupTitle = "THVL Vĩnh Long"
            ),
            TvChannel(
                id = "thvl4_hd",
                name = "THVL4 HD",
                logoUrl = "file:///android_asset/logos/thvl4.png",
                streamUrl = "https://tv.vietanhtv.top/vieon/vieon.php?id=thvl4-hd",
                groupTitle = "THVL Vĩnh Long"
            ),

            // 🔴 TRUYỀN HÌNH QUỐC GIA VIỆT NAM (VTV 1 - 9, ANTV, QPVN) - ƯU TIÊN FULL HD CHÍNH HÃNG VTV DIGITAL
            TvChannel(
                id = "vtv1_hd",
                name = "VTV1 HD",
                logoUrl = "file:///android_asset/logos/vtv1.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8",
                groupTitle = "VTV Quốc Gia",
                backupUrls = listOf(
                    "https://luuchieu.truyenhinhso.vn/media/live/C90B082632CD4A75F4B3EDB3/index.m3u8"
                )
            ),
            TvChannel(
                id = "vtv2_hd",
                name = "VTV2 HD",
                logoUrl = "file:///android_asset/logos/vtv2.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv2/master.m3u8",
                groupTitle = "VTV Quốc Gia",
                backupUrls = listOf("http://125hvt.ddns.net:21585/vtv2/playlist.m3u8")
            ),
            TvChannel(
                id = "vtv3_hd",
                name = "VTV3 HD",
                logoUrl = "file:///android_asset/logos/vtv3.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv3/master.m3u8",
                groupTitle = "VTV Quốc Gia",
                backupUrls = listOf("http://125hvt.ddns.net:21585/vtv3/playlist.m3u8")
            ),
            TvChannel(
                id = "vtv4_hd",
                name = "VTV4 HD",
                logoUrl = "file:///android_asset/logos/vtv4.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv4/master.m3u8",
                groupTitle = "VTV Quốc Gia"
            ),
            TvChannel(
                id = "vtv5_tnb",
                name = "VTV5 Tây Nam Bộ",
                logoUrl = "file:///android_asset/logos/vtv5.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv5tnb/master.m3u8",
                groupTitle = "VTV Quốc Gia",
                backupUrls = listOf("https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv5/master.m3u8")
            ),
            TvChannel(
                id = "vtv6_hd",
                name = "VTV6 HD (VTV Cần Thơ)",
                logoUrl = "file:///android_asset/logos/vtv6.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv6/master.m3u8",
                groupTitle = "VTV Quốc Gia",
                backupUrls = listOf("https://live.canthotv.vn/live/tv/chunklist.m3u8")
            ),
            TvChannel(
                id = "vtv7_hd",
                name = "VTV7 HD",
                logoUrl = "file:///android_asset/logos/vtv7.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv7/master.m3u8",
                groupTitle = "VTV Quốc Gia"
            ),
            TvChannel(
                id = "vtv8_hd",
                name = "VTV8 HD",
                logoUrl = "file:///android_asset/logos/vtv8.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv8/master.m3u8",
                groupTitle = "VTV Quốc Gia"
            ),
            TvChannel(
                id = "vtv9_hd",
                name = "VTV9 HD",
                logoUrl = "file:///android_asset/logos/vtv9.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv9/master.m3u8",
                groupTitle = "VTV Quốc Gia"
            ),
            TvChannel(
                id = "antv_hd",
                name = "ANTV HD",
                logoUrl = "file:///android_asset/logos/antv.png",
                streamUrl = "https://liveh12.vtvprime.vn/hls/ANNINHTV/index.m3u8",
                backupUrls = listOf(
                    "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/antv/playlist.m3u8",
                    "https://luuchieu.truyenhinhso.vn/media/live/74CE8EB8C9F813053E704DE6/index.m3u8"
                ),
                groupTitle = "VTV Quốc Gia"
            ),
            TvChannel(
                id = "qpvn_hd",
                name = "QPVN HD",
                logoUrl = "file:///android_asset/logos/qpvn.png",
                streamUrl = "https://liveh12.vtvprime.vn/hls/QPTV/index.m3u8",
                groupTitle = "VTV Quốc Gia"
            ),

            // 📺 TRUYỀN HÌNH TP. HỒ CHÍ MINH (HTV & HTVC — Luồng Full HD 1080p đã kiểm chứng sống)
            TvChannel(
                id = "htv1_hd_fpt",
                name = "HTV1 HD - Thông Tin Công Cộng",
                logoUrl = "file:///android_asset/logos/htv1.png",
                streamUrl = "https://tv.vietanhtv.top/vieon/vieon.php?id=htv1",
                groupTitle = "HTV TP.HCM"
            ),
            TvChannel(
                id = "htv2_hd_fpt",
                name = "HTV2 HD - Vie Channel",
                logoUrl = "file:///android_asset/logos/htv2.png",
                streamUrl = "https://tv.vietanhtv.top/vieon/vieon.php?id=vie-channel-htv2-hd",
                groupTitle = "HTV TP.HCM"
            ),
            TvChannel(
                id = "htv3_sd_fpt",
                name = "HTV3 - Thiếu Nhi & Gia Đình",
                logoUrl = "file:///android_asset/logos/htv3.png",
                streamUrl = "https://tv.vietanhtv.top/vieon/vieon.php?id=htv3",
                groupTitle = "HTV TP.HCM"
            ),
            TvChannel(
                id = "htv7_hd_fpt",
                name = "HTV7 HD - Giải Trí Đặc Sắc",
                logoUrl = "file:///android_asset/logos/htv7.png",
                streamUrl = "https://tv.vietanhtv.top/vieon/vieon.php?id=htv7-hd",
                groupTitle = "HTV TP.HCM"
            ),
            TvChannel(
                id = "htv9_hd_fpt",
                name = "HTV9 HD - Tin Tức & Thời Sự",
                logoUrl = "file:///android_asset/logos/htv9.png",
                streamUrl = "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/hcmtv/playlist.m3u8",
                groupTitle = "HTV TP.HCM",
                backupUrls = listOf(
                    "https://tv.vietanhtv.top/vieon/vieon.php?id=htv9-hd",
                    "http://125hvt.ddns.net:21585/htv9/playlist.m3u8"
                )
            ),

            // 🎬 TRUYỀN HÌNH CÁP SCTV (15 KÊNH HD 720P KHÔNG DRM ĐÃ KIỂM CHỨNG)
            TvChannel(
                id = "sctv2_hd",
                name = "SCTV2 HD - AMC Giải Trí",
                logoUrl = "file:///android_asset/logos/sctv2.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv2/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv3_hd",
                name = "SCTV3 HD - SeeTV Thiếu Nhi",
                logoUrl = "file:///android_asset/logos/sctv3.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv3/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv4_hd",
                name = "SCTV4 HD - Giải Trí Tổng Hợp",
                logoUrl = "file:///android_asset/logos/sctv4.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv4/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv6_hd",
                name = "SCTV6 HD - FIM360 Phim Truyện",
                logoUrl = "file:///android_asset/logos/sctv6.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv6/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv7_hd",
                name = "SCTV7 HD - Sân Khấu & Văn Nghệ",
                logoUrl = "file:///android_asset/logos/sctv7.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv7/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv9_hd",
                name = "SCTV9 HD - Phim Châu Á TVB",
                logoUrl = "file:///android_asset/logos/sctv9.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv9/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv11_hd",
                name = "SCTV11 HD - TVSTAR Văn Hóa",
                logoUrl = "file:///android_asset/logos/sctv11.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv11/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv12_hd",
                name = "SCTV12 HD - Du Lịch & Khám Phá",
                logoUrl = "file:///android_asset/logos/sctv12.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv12/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv13_hd",
                name = "SCTV13 HD - LadyTV Gia Đình",
                logoUrl = "file:///android_asset/logos/sctv13.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv13/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv14_hd",
                name = "SCTV14 HD - Phim Việt",
                logoUrl = "file:///android_asset/logos/sctv14.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv14/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv16_hd",
                name = "SCTV16 HD - Phim Nước Ngoài",
                logoUrl = "file:///android_asset/logos/sctv16.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv16/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv18_hd",
                name = "SCTV18 HD - Giải Trí Tổng Hợp",
                logoUrl = "file:///android_asset/logos/sctv18.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv18/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv19_hd",
                name = "SCTV19 HD - Channel T Thời Trang",
                logoUrl = "file:///android_asset/logos/sctv19.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv19/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctv20_hd",
                name = "SCTV20 HD - iTV Âm Nhạc",
                logoUrl = "file:///android_asset/logos/sctv20.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv20/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),
            TvChannel(
                id = "sctvpth_hd",
                name = "SCTV Phim Tổng Hợp HD",
                logoUrl = "file:///android_asset/logos/sctvpth.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctvpth/master.m3u8",
                groupTitle = "Truyền Hình SCTV"
            ),

            // 🏛️ ĐÀI TRUYỀN HÌNH TỈNH THÀNH (CHÍNH THỐNG TỪ CÁC ĐÀI ĐỊA PHƯƠNG)
            TvChannel(
                id = "hanoi1_hd_prime",
                name = "Hà Nội 1 HD",
                logoUrl = "file:///android_asset/logos/hanoi1.png",
                streamUrl = "https://liveh34.vtvprime.vn/hls/HANOI1TV/index.m3u8",
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "hanoi2_hd_prime",
                name = "Hà Nội 2 HD",
                logoUrl = "file:///android_asset/logos/hanoi2.png",
                streamUrl = "https://liveh34.vtvprime.vn/hls/HANOI2/index.m3u8",
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "danang1_sd_fpt",
                name = "Đà Nẵng 1 TV",
                logoUrl = "file:///android_asset/logos/danang1.png",
                streamUrl = "https://live.mediatech.vn/live/285b59a111d76974225a8e3004bfc31a509/chunklist.m3u8",
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "cantho_tv_cdn",
                name = "Cần Thơ TV",
                logoUrl = "file:///android_asset/logos/cantho.png",
                streamUrl = "https://live.canthotv.vn/live/tv/chunklist.m3u8",
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "dongthap_hd_prime",
                name = "Đồng Tháp TV (THĐT1)",
                logoUrl = "file:///android_asset/logos/dongthap.png",
                streamUrl = "https://liveh34.vtvprime.vn/hls/DONGTHAPTV/index.m3u8",
                groupTitle = "Đài Tỉnh Thành",
                backupUrls = listOf("https://618b88f69e53b.streamlock.net/THDT2/thdttv2/chunklist.m3u8")
            ),
            TvChannel(
                id = "camau_hd_cdn",
                name = "Cà Mau TV (CTV)",
                logoUrl = "file:///android_asset/logos/camau.png",
                streamUrl = "https://tv.ctvcamau.vn/live/tv/tv.m3u8",
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "nghean_tv_cdn",
                name = "Nghệ An TV (NTV)",
                logoUrl = "file:///android_asset/logos/nghean.png",
                streamUrl = "https://67tz1gnwrvxic.cmccdn.net/hls/NGHEANTV/03.m3u8",
                backupUrls = listOf("https://liveh12.vtvprime.vn/hls/NGHEANTV/index.m3u8"),
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "thainguyen_tv_cdn",
                name = "Thái Nguyên TV (TNTV)",
                logoUrl = "file:///android_asset/logos/thainguyen.png",
                streamUrl = "https://streaming.thainguyentv.vn/hls/livestream.m3u8",
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "tayninh_tv_cdn",
                name = "Tây Ninh TV (TTV11)",
                logoUrl = "file:///android_asset/logos/tayninh.png",
                streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-tayninhtv/master.m3u8",
                backupUrls = listOf("https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-tayninhtv/playlist_720p.m3u8"),
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "langson_tv_cdn",
                name = "Lạng Sơn TV",
                logoUrl = "file:///android_asset/logos/langson.png",
                streamUrl = "https://stream.langsontv.vn/live/285c78da0c246524c90917842f8de03bd21/playlist.m3u8",
                backupUrls = listOf("https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-langsontv/master.m3u8"),
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "bacninh_tv_cdn",
                name = "Bắc Ninh TV (BTV)",
                logoUrl = "file:///android_asset/logos/bacninh.png",
                streamUrl = "https://live-hq.evgcdn.net/live/285f5f227e988ab4445a2138091d3d62e8d/chunklist.m3u8",
                groupTitle = "Đài Tỉnh Thành"
            ),
            TvChannel(
                id = "hue_tv_cdn",
                name = "Huế TRT",
                logoUrl = "file:///android_asset/logos/hue.png",
                streamUrl = "https://live.huetv.com.vn/TRT-Online/playlist.m3u8",
                backupUrls = listOf(
                    "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/huetv/playlist.m3u8",
                    "http://live.huetv.com.vn/TRT-Online/playlist.m3u8"
                ),
                groupTitle = "Đài Tỉnh Thành"
            )
        )
    }
}

    private fun parseM3uData(content: String, defaultGroup: String = "Truyền Hình"): TvSportsData {
        val lines = content.lines()
        var currentExt: String? = null
        val rawMatches = mutableListOf<FootballMatch>()
        val channels = mutableListOf<TvChannel>()

        val logoRegex = Regex("""tvg-logo="([^"]+)"""")
        val groupRegex = Regex("""group-title="([^"]+)"""")
        val timeRegex = Regex("""\[(\d{1,2}:\d{2})\]""")
        val textTimeRegex = Regex("""(?:vào|lúc)\s+(\d{1,2}:\d{2})""", RegexOption.IGNORE_CASE)
        val vsRegex = Regex("""^(.*?)\s*vs\s*(.*?)\s*\[(\d{1,2}:\d{2})\]""", RegexOption.IGNORE_CASE)
        val blvRegex = Regex("""\[(?:BLV\s+|Kho Ga\s*-\s*|Thap Cam\s*-\s*)([^\]]+)\]""", RegexOption.IGNORE_CASE)

        for (line in lines) {
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXTINF:")) {
                currentExt = trimmed
            } else if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                if (isBlockedDeadStreamUrl(trimmed)) {
                    currentExt = null
                    continue
                }
                val ext = currentExt
                if (ext != null) {
                    val logo = logoRegex.find(ext)?.groupValues?.get(1)
                    var group = groupRegex.find(ext)?.groupValues?.get(1) ?: defaultGroup
                    val commaIdx = ext.lastIndexOf(',')
                    val rawTitle = if (commaIdx >= 0) ext.substring(commaIdx + 1).trim() else ""

                    val vsMatch = vsRegex.find(rawTitle)
                    val timeMatch = timeRegex.find(rawTitle) ?: textTimeRegex.find(rawTitle)
                    val hasVsKeyword = rawTitle.contains(" vs ", ignoreCase = true)

                    if ((vsMatch != null || hasVsKeyword) && timeMatch != null) {
                        val stripped = rawTitle
                            .replace(REGEX_BRACKETS, "")
                            .replace(Regex("""^(?:Xem bóng đá|Link xem trực tiếp|Tường thuật trực tiếp|Tường thuật|Trực tiếp)\s+""", RegexOption.IGNORE_CASE), "")
                            .replace(Regex("""\s+(?:vào|lúc)\s+\d{1,2}:\d{2}.*$""", RegexOption.IGNORE_CASE), "")
                            .trim()
                        val parts = stripped.split(Regex("""\s+vs\s+""", RegexOption.IGNORE_CASE), limit = 2)
                        val home = vsMatch?.groupValues?.get(1)?.replace(REGEX_BRACKETS, "")?.trim()?.takeIf { it.isNotBlank() }
                            ?: parts.getOrNull(0)?.trim().orEmpty()
                        val away = vsMatch?.groupValues?.get(2)?.replace(REGEX_BRACKETS, "")?.trim()?.takeIf { it.isNotBlank() }
                            ?: parts.getOrNull(1)?.trim().orEmpty()
                        val time = timeMatch.groupValues[1].trim()
                        val rawBlv = blvRegex.find(rawTitle)?.groupValues?.get(1)?.trim() ?: "Bình Luận Tiếng Việt"
                        val blv = com.duytv.app.util.HlsAdBlockEngine.cleanBookmakerText(rawBlv).ifBlank { "Bình Luận Tiếng Việt" }
                        val tournament = com.duytv.app.util.HlsAdBlockEngine.cleanBookmakerText(
                            group.replace("Kho Ga TV - ", "").replace("Trực Tiếp - ", "").trim()
                        )

                        if (!com.duytv.app.util.HlsAdBlockEngine.isAdOrBookmakerUrl(trimmed)) {
                            rawMatches.add(
                                FootballMatch(
                                    id = "${home}_${away}_${time}_${rawMatches.size}",
                                    title = com.duytv.app.util.HlsAdBlockEngine.cleanBookmakerText(rawTitle),
                                    homeTeam = home,
                                    awayTeam = away,
                                    homeLogo = logo,
                                    awayLogo = logo,
                                    tournament = tournament,
                                    kickoffTime = time,
                                    commentator = blv,
                                    streamUrl = trimmed,
                                    groupTitle = group
                                )
                            )
                        }
                    } else {
                        var cleanName = rawTitle.replace(REGEX_BRACKETS, "")
                            .replace(REGEX_PARENS, "")
                            .replace("|", "-")
                            .trim()

                        when {
                            cleanName.contains("THVL", ignoreCase = true) || cleanName.contains("Vĩnh Long", ignoreCase = true) || cleanName.contains("Vinh Long", ignoreCase = true) -> {
                                group = "THVL Vĩnh Long"
                            }
                            group.equals("VTV", ignoreCase = true) || cleanName.startsWith("VTV", ignoreCase = true) || cleanName.contains("ANTV", ignoreCase = true) || cleanName.contains("QPVN", ignoreCase = true) -> {
                                group = "VTV Quốc Gia"
                            }
                            group.equals("HTV", ignoreCase = true) || group.contains("HTV/HTVC", ignoreCase = true) || cleanName.startsWith("HTV", ignoreCase = true) || cleanName.startsWith("HTVC", ignoreCase = true) -> {
                                group = "HTV TP.HCM"
                            }
                            group.contains("SCTV", ignoreCase = true) || cleanName.contains("SCTV", ignoreCase = true) -> {
                                group = "Truyền Hình SCTV"
                            }
                            group.contains("VTVcab", ignoreCase = true) || cleanName.contains("VTVcab", ignoreCase = true) -> {
                                group = "Truyền Hình VTVcab"
                            }
                            group.contains("Địa phương", ignoreCase = true) || group.contains("Dia phuong", ignoreCase = true) -> {
                                group = "Đài Tỉnh Thành"
                            }
                            group.contains("Quốc Tế", ignoreCase = true) || group.contains("Quoc Te", ignoreCase = true) -> {
                                group = "Kênh Quốc Tế VIP"
                            }
                        }

                        val resolvedName = if (cleanName.isNotBlank()) cleanName else "Kênh TV"
                        channels.add(
                            TvChannel(
                                id = "chan_${channels.size}",
                                name = resolvedName,
                                logoUrl = com.duytv.app.util.ChannelLogoResolver.resolveEffectiveLogo(null, resolvedName, logo),
                                streamUrl = trimmed,
                                groupTitle = group
                            )
                        )
                    }
                    currentExt = null
                }
            }
        }

        // Nhóm các luồng mirror của cùng 1 trận đấu lại với nhau
        val groupedMatches = rawMatches.groupBy { "${it.homeTeam.lowercase()}_vs_${it.awayTeam.lowercase()}_${it.kickoffTime}" }
            .map { (key, list) ->
                val first = list.first()
                FootballMatchGroup(
                    id = key,
                    homeTeam = first.homeTeam,
                    awayTeam = first.awayTeam,
                    kickoffTime = first.kickoffTime,
                    tournament = first.tournament,
                    logo = first.homeLogo,
                    streams = list.map { MatchStreamItem(it.title, it.commentator, it.streamUrl) }
                )
            }

        return TvSportsData(matches = groupedMatches, channels = channels)
    }

    /**
     * Lấy trực tiếp danh sách trận đấu đang LIVE & sắp đá từ Kho Gà / Xôi Chè JSON API (đa luồng HLS .m3u8 + FLV dự phòng)
     */
    private suspend fun fetchKhoGaLiveApiMatches(nowMillis: Long): List<FootballMatchGroup> = withContext(Dispatchers.IO) {
        val apiUrls = RemoteConfigManager.getSportsJsonEndpoints()
        val collected = mutableListOf<FootballMatchGroup>()
        val tzVN = java.util.TimeZone.getTimeZone("GMT+7")
        val isoFormats = listOf(
            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US),
            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", java.util.Locale.US),
            java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        )
        val hhmmFormat = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).apply { timeZone = tzVN }

        for (apiUrl in apiUrls) {
            try {
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0 Safari/537.36")
                    .header("Referer", resolveOriginReferer(apiUrl))
                    .header("Accept", "application/json")
                    .header("Cache-Control", "no-cache")
                    .build()
                val res = executeSafe(req)
                if (!res.isSuccessful) continue
                val body = res.body?.string() ?: continue
                val root = JsonParser.parseString(body).asJsonObject
                if (!root.has("results") || !root.get("results").isJsonArray) continue
                val results = root.getAsJsonArray("results")

                for (elem in results) {
                    try {
                    if (!elem.isJsonObject) continue
                    val obj = elem.asJsonObject
                    val statusStr = if (obj.has("status") && !obj.get("status").isJsonNull) obj.get("status").asString.lowercase() else ""
                    if (statusStr == "finished" || statusStr == "canceled" || statusStr == "postponed") continue

                    val homeTeam = if (obj.has("home_team_name") && !obj.get("home_team_name").isJsonNull) obj.get("home_team_name").asString.trim() else continue
                    val awayTeam = if (obj.has("away_team_name") && !obj.get("away_team_name").isJsonNull) obj.get("away_team_name").asString.trim() else continue
                    val tournament = if (obj.has("tournament_name") && !obj.get("tournament_name").isJsonNull) obj.get("tournament_name").asString.trim() else "Trực Tiếp Bóng Đá"
                    val homeLogo = if (obj.has("home_team_logo") && !obj.get("home_team_logo").isJsonNull) obj.get("home_team_logo").asString.trim() else null
                    val awayLogo = if (obj.has("away_team_logo") && !obj.get("away_team_logo").isJsonNull) obj.get("away_team_logo").asString.trim() else null
                    val startTimeRaw = if (obj.has("start_time") && !obj.get("start_time").isJsonNull) obj.get("start_time").asString.trim() else ""

                    var startEpoch = 0L
                    for (fmt in isoFormats) {
                        try {
                            val parsedDate = fmt.parse(startTimeRaw)
                            if (parsedDate != null) {
                                startEpoch = parsedDate.time
                                break
                            }
                        } catch (_: Exception) {}
                    }

                    // Chỉ lấy trận đang LIVE hoặc diễn ra trong vòng -115 phút đến +18 tiếng tới (tránh hiện trận của tuần sau hoặc ngày cũ)
                    if (startEpoch > 0L) {
                        val diffMs = startEpoch - nowMillis
                        if (statusStr != "live" && (diffMs < -115 * 60 * 1000L || diffMs > 18 * 3600 * 1000L)) {
                            continue
                        }
                        if (statusStr == "live" && diffMs < -180 * 60 * 1000L) {
                            continue
                        }
                    }

                    val kickoffHHmm = if (startEpoch > 0L) {
                        // Nếu API báo đang LIVE nhưng giờ khai cuộc > 105 phút trước (hiệp phụ/bù giờ), giữ giờ để MatchStateHelper vẫn hiển thị LIVE
                        val safeEpoch = if (statusStr == "live" && (nowMillis - startEpoch) > 100 * 60 * 1000L) {
                            nowMillis - 85 * 60 * 1000L
                        } else {
                            startEpoch
                        }
                        hhmmFormat.format(java.util.Date(safeEpoch))
                    } else {
                        Regex("T(\\d{2}:\\d{2})").find(startTimeRaw)?.groupValues?.getOrNull(1)
                            ?: hhmmFormat.format(java.util.Date(nowMillis))
                    }

                    val streams = mutableListOf<MatchStreamItem>()
                    if (obj.has("commentator_streams") && obj.get("commentator_streams").isJsonArray) {
                        val commArr = obj.getAsJsonArray("commentator_streams")
                        for (cElem in commArr) {
                            if (!cElem.isJsonObject) continue
                            val cObj = cElem.asJsonObject
                            val rawBlv = if (cObj.has("commentator_name") && !cObj.get("commentator_name").isJsonNull) {
                                cObj.get("commentator_name").asString.trim().ifBlank { "Kho Gà" }
                            } else "Kho Gà"
                            val blv = com.duytv.app.util.HlsAdBlockEngine.cleanBookmakerText(
                                rawBlv.replace(Regex("^(?:BLV\\s+)+", RegexOption.IGNORE_CASE), "").trim()
                            ).ifBlank { "Kho Gà" }
                            val rawHlsUrl = if (cObj.has("stream_url") && !cObj.get("stream_url").isJsonNull) cObj.get("stream_url").asString.trim() else ""
                            val hlsUrl = rawHlsUrl
                                .replace(Regex("""^https?://(?:livecdn\d*|luong)\.cdnfastter\.xyz(?=/|$)""", RegexOption.IGNORE_CASE), "https://rtmp.cdnfastter.xyz")
                                .let { if (it.startsWith("/live/", true)) "https://rtmp.cdnfastter.xyz$it" else it }
                            val flvUrl = if (cObj.has("flv_stream_url") && !cObj.get("flv_stream_url").isJsonNull) cObj.get("flv_stream_url").asString.trim() else ""

                            if (hlsUrl.startsWith("http") && !hlsUrl.contains("example.com") && !com.duytv.app.util.HlsAdBlockEngine.isAdOrBookmakerUrl(hlsUrl)) {
                                streams.add(
                                    MatchStreamItem(
                                        title = "$homeTeam vs $awayTeam (Server Kho Gà HLS)",
                                        commentator = "BLV $blv • HLS Mượt",
                                        streamUrl = hlsUrl
                                    )
                                )
                            }
                            if (flvUrl.startsWith("http") && !flvUrl.contains("example.com") && !com.duytv.app.util.HlsAdBlockEngine.isAdOrBookmakerUrl(flvUrl)) {
                                streams.add(
                                    MatchStreamItem(
                                        title = "$homeTeam vs $awayTeam (Server Kho Gà FLV Dự Phòng)",
                                        commentator = "⚡ BLV $blv • FLV Siêu Tốc",
                                        streamUrl = flvUrl
                                    )
                                )
                            }
                        }
                    }

                    val primaryUrl = (if (obj.has("primary_stream_url") && !obj.get("primary_stream_url").isJsonNull) obj.get("primary_stream_url").asString.trim() else "")
                        .replace(Regex("""^https?://(?:livecdn\d*|luong)\.cdnfastter\.xyz(?=/|$)""", RegexOption.IGNORE_CASE), "https://rtmp.cdnfastter.xyz")
                    val backupUrl = (if (obj.has("backup_stream_url") && !obj.get("backup_stream_url").isJsonNull) obj.get("backup_stream_url").asString.trim() else "")
                        .replace(Regex("""^https?://(?:livecdn\d*|luong)\.cdnfastter\.xyz(?=/|$)""", RegexOption.IGNORE_CASE), "https://rtmp.cdnfastter.xyz")
                    if (primaryUrl.startsWith("http") && !primaryUrl.contains("example.com") && !com.duytv.app.util.HlsAdBlockEngine.isAdOrBookmakerUrl(primaryUrl)) {
                        streams.add(MatchStreamItem("$homeTeam vs $awayTeam (Luồng Chính)", "🔥 Server VIP #1", primaryUrl))
                    }
                    if (backupUrl.startsWith("http") && !backupUrl.contains("example.com") && !com.duytv.app.util.HlsAdBlockEngine.isAdOrBookmakerUrl(backupUrl)) {
                        streams.add(MatchStreamItem("$homeTeam vs $awayTeam (Luồng Dự Phòng)", "🛡️ Server Dự Phòng #2", backupUrl))
                    }

                    val distinctStreams = streams.distinctBy { it.streamUrl }
                    if (distinctStreams.isNotEmpty()) {
                        collected.add(
                            FootballMatchGroup(
                                id = "khoga_${homeTeam}_${awayTeam}_$kickoffHHmm",
                                homeTeam = homeTeam,
                                awayTeam = awayTeam,
                                kickoffTime = kickoffHHmm,
                                tournament = tournament,
                                logo = homeLogo,
                                awayLogo = awayLogo,
                                streams = distinctStreams
                            )
                        )
                    }
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
        collected
    }

    suspend fun getNewUpdatedMovies(page: Int = 1): List<MovieItemDto> = withContext(Dispatchers.IO) {
        val base = RemoteConfigManager.getBaseUrl()
        val v3Def = if (RemoteConfigManager.isSourceEnabled("kkphim")) {
            async { executeListRequest("$base/danh-sach/phim-moi-cap-nhat-v3?page=$page", defaultBadge = "🔥 MỚI") }
        } else null
        val vsDef = if (RemoteConfigManager.isSourceEnabled("vsmov")) {
            async { getVsmovList("danh-sach/phim-moi-cap-nhat", page, "✨ VSMOV") }
        } else null
        val ncDef = if (RemoteConfigManager.isSourceEnabled("nguonc")) {
            async { fetchNguonCNewMovies(page) }
        } else null
        val v1Def = if (RemoteConfigManager.isSourceEnabled("kkphim")) {
            async { executeListRequest("$base/danh-sach/phim-moi-cap-nhat?page=$page", defaultBadge = "MỚI") }
        } else null
        val cobeDef = if (RemoteConfigManager.isSourceEnabled("cobephim")) {
            async { getCoBeCategoryMovies("co-trang", page) }
        } else null

        val v3List = try { v3Def?.await().orEmpty() } catch (_: Exception) { emptyList() }
        val vsList = try { vsDef?.await().orEmpty() } catch (_: Exception) { emptyList() }
        val ncList = try { ncDef?.await().orEmpty() } catch (_: Exception) { emptyList() }
        val v1List = try { v1Def?.await().orEmpty() } catch (_: Exception) { emptyList() }
        val cobeList = try { cobeDef?.await().orEmpty() } catch (_: Exception) { emptyList() }

        // Đan xen thông minh (Interleave) giữa KKPhim v3, VSMov và NguonC để luôn hiện phim mới nhất trong ngày
        val interleaved = mutableListOf<MovieItemDto>()
        val maxLen = maxOf(v3List.size, vsList.size, ncList.size, v1List.size)
        for (i in 0 until maxLen) {
            if (i < v3List.size) interleaved.add(v3List[i])
            if (i < vsList.size) interleaved.add(vsList[i])
            if (i < ncList.size) interleaved.add(ncList[i])
            if (i < v1List.size) interleaved.add(v1List[i])
        }
        (interleaved + cobeList).distinctBy { it.slug }
    }

    private fun getNguonCOrigin(): String =
        RemoteConfigManager.getNguonCOrigins().firstOrNull()
            ?: RemoteConfigManager.deriveNguonCOrigin(RemoteConfigManager.getNguonCBaseUrl())

    private suspend fun fetchNguonCNewMovies(page: Int = 1): List<MovieItemDto> = withContext(Dispatchers.IO) {
        val cacheBuster = System.currentTimeMillis() / 60000L
        for (origin in RemoteConfigManager.getNguonCOrigins()) {
            try {
                val url = "$origin/api/films/phim-moi-cap-nhat?page=$page&_t=$cacheBuster"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "DuyTV/1.0")
                    .header("Cache-Control", "no-cache, no-store, must-revalidate")
                    .build()
                val res = executeSafe(req)
                if (res.isSuccessful) {
                    val json = res.body?.string() ?: continue
                    val jsonTree = JsonParser.parseString(json).asJsonObject
                    if (jsonTree.has("items") && jsonTree.get("items").isJsonArray) {
                        val itemsArray = jsonTree.getAsJsonArray("items")
                        val parsed = itemsArray.mapNotNull { elem ->
                            try {
                                val obj = elem.asJsonObject
                                val name = obj.get("name").asString
                                val slug = obj.get("slug").asString
                                val originName = if (obj.has("original_name") && !obj.get("original_name").isJsonNull) obj.get("original_name").asString else ""
                                val poster = if (obj.has("poster_url") && !obj.get("poster_url").isJsonNull) obj.get("poster_url").asString else ""
                                val thumb = if (obj.has("thumb_url") && !obj.get("thumb_url").isJsonNull) obj.get("thumb_url").asString else poster
                                val currentEp = if (obj.has("current_episode") && !obj.get("current_episode").isJsonNull) obj.get("current_episode").asString else "MỚI"
                                MovieItemDto(
                                    id = slug,
                                    name = name,
                                    slug = slug,
                                    originName = originName,
                                    posterUrl = poster.ifBlank { thumb },
                                    thumbUrl = thumb.ifBlank { poster },
                                    year = 2026,
                                    source = "NguonC",
                                    qualityTag = currentEp.ifBlank { "FHD" },
                                    badge = "🔥 MỚI"
                                )
                            } catch (_: Exception) {
                                null
                            }
                        }
                        if (parsed.isNotEmpty()) return@withContext parsed
                    }
                }
            } catch (_: Exception) {}
        }
        emptyList()
    }

    suspend fun getMoviesByCategory(type: String, page: Int = 1): List<MovieItemDto> = withContext(Dispatchers.IO) {
        if (type == "torrent-4k") {
            return@withContext getTop4KTorrents(page)
        }
        if (type.contains("co-trang")) {
            val cobeDef = if (RemoteConfigManager.isSourceEnabled("cobephim")) async { getCoBeCategoryMovies("co-trang", page) } else null
            val vsDef = if (RemoteConfigManager.isSourceEnabled("vsmov")) async { getVsmovList("the-loai/co-trang", page, "🏯 CỔ TRANG") } else null
            val base = RemoteConfigManager.getBaseUrl()
            val kkDef = if (RemoteConfigManager.isSourceEnabled("kkphim")) async { executeListRequest("$base/v1/api/the-loai/co-trang?page=$page", defaultBadge = "🏯 CỔ TRANG") } else null
            return@withContext (cobeDef?.await().orEmpty() + vsDef?.await().orEmpty() + kkDef?.await().orEmpty()).distinctBy { it.slug }
        }

        val base = RemoteConfigManager.getBaseUrl()
        val url = when {
            type.startsWith("the-loai/") -> "$base/v1/api/$type?page=$page"
            type == "phim-chieu-rap" -> "$base/v1/api/danh-sach/phim-chieu-rap?page=$page"
            type == "hoat-hinh" -> "$base/v1/api/danh-sach/hoat-hinh?page=$page"
            type == "tv-shows" -> "$base/v1/api/danh-sach/tv-shows?page=$page"
            else -> "$base/v1/api/danh-sach/$type?page=$page"
        }
        val badge = when (type) {
            "phim-chieu-rap" -> "🎟️ RẠP"
            "phim-thuyet-minh" -> "🎙️ THUYẾT MINH"
            "hoat-hinh" -> "🌸 ANIME"
            "phim-bo" -> "📺 BỘ"
            "phim-le" -> "🎬 LẺ"
            else -> null
        }
        val kkDef = if (RemoteConfigManager.isSourceEnabled("kkphim")) async { executeListRequest(url, defaultBadge = badge) } else null
        val vsPath = if (type.startsWith("the-loai/")) type else when (type) {
            "phim-bo", "phim-le", "hoat-hinh", "tv-shows", "phim-thuyet-minh", "phim-chieu-rap" -> "danh-sach/$type"
            else -> "danh-sach/$type"
        }
        val vsDef = if (RemoteConfigManager.isSourceEnabled("vsmov")) async { getVsmovList(vsPath, page, badge) } else null
        (kkDef?.await().orEmpty() + vsDef?.await().orEmpty()).distinctBy { it.slug }
    }

    private fun currentYtsMirrors(): List<String> = RemoteConfigManager.getYtsMirrors()

    suspend fun getTop4KTorrents(page: Int = 1): List<MovieItemDto> = withContext(Dispatchers.IO) {
        if (!RemoteConfigManager.isSourceEnabled("torrent4k")) return@withContext emptyList()
        val mirrors = currentYtsMirrors()
        for (mirror in mirrors) {
            try {
                val url = "$mirror/api/v2/list_movies.json?quality=2160p&limit=24&page=$page&sort_by=date_added"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/1.0")
                    .header("Cache-Control", "no-cache")
                    .build()
                val res = executeSafe(req)
                if (res.isSuccessful) {
                    val body = res.body?.string() ?: continue
                    val jsonTree = JsonParser.parseString(body).asJsonObject
                    if (jsonTree.has("data") && jsonTree.get("data").isJsonObject &&
                        jsonTree.getAsJsonObject("data").has("movies") &&
                        jsonTree.getAsJsonObject("data").get("movies").isJsonArray
                    ) {
                        val moviesArray = jsonTree.getAsJsonObject("data").getAsJsonArray("movies")
                        return@withContext moviesArray.mapNotNull { elem ->
                            try {
                                if (!elem.isJsonObject) return@mapNotNull null
                                val obj = elem.asJsonObject
                                val id = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                                val title = obj.get("title")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                                val titleLong = obj.get("title_long")?.takeIf { it.isJsonPrimitive }?.asString ?: title
                                val imdbCode = obj.get("imdb_code")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                                val year = obj.get("year")?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull() ?: 2026
                                val rating = obj.get("rating")?.takeIf { it.isJsonPrimitive }?.asString?.toDoubleOrNull() ?: 0.0
                                val cover = obj.get("large_cover_image")?.takeIf { it.isJsonPrimitive }?.asString
                                    ?: obj.get("medium_cover_image")?.takeIf { it.isJsonPrimitive }?.asString
                                    ?: ""

                                MovieItemDto(
                                    id = id,
                                    name = title,
                                    slug = "torrent_${id}_$imdbCode",
                                    originName = titleLong,
                                    posterUrl = cover,
                                    thumbUrl = cover,
                                    year = year,
                                    source = "Torrent4K",
                                    imdbCode = imdbCode,
                                    rating = rating,
                                    qualityTag = "4K UHD",
                                    badge = "💎 4K"
                                )
                            } catch (_: Exception) {
                                null
                            }
                        }.distinctBy { it.slug }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
        emptyList()
    }

    private suspend fun fetchKkPhimMovieDetail(cleanSlug: String): MovieDetailResponse? = withContext(Dispatchers.IO) {
        val bases = RemoteConfigManager.getKkphimMirrors().ifEmpty { listOf("https://phimapi.com") }
        for (base in bases) {
            try {
                val req = Request.Builder()
                    .url("$base/phim/$cleanSlug")
                    .header("User-Agent", "DuyTV/1.0")
                    .build()
                val res = executeSafe(req)
                if (!res.isSuccessful) {
                    if (!shouldFailoverOnDetailResponse(res.code, res.errorBodyText)) return@withContext null
                    continue
                }
                val bodyStr = res.body?.string() ?: continue
                val rawDetail = gson.fromJson(bodyStr, MovieDetailResponse::class.java)
                if (rawDetail?.status == true && rawDetail.movie != null) {
                    val namedGroups = rawDetail.episodes.orEmpty().mapNotNull { grp ->
                        val mergedEps = mergeAndGroupEpisodes(grp.serverData, emptyList(), grp.serverName)
                        if (mergedEps.isEmpty()) null else grp.copy(
                            serverName = if (grp.serverName.contains("KKPhim", ignoreCase = true)) grp.serverName else "⚡ ${grp.serverName} (KKPhim VIP)",
                            serverData = mergedEps
                        )
                    }
                    return@withContext rawDetail.copy(episodes = namedGroups)
                }
            } catch (_: Exception) {}
        }
        null
    }

    suspend fun getMovieDetail(slug: String): MovieDetailResponse? = withContext(Dispatchers.IO) {
        if (slug.startsWith("torrent_")) {
            return@withContext getTorrentMovieDetail(slug)
        }

        val isCobePrimary = slug.startsWith("cobe_")
        val isVsmovPrimary = slug.startsWith("vsmov_")
        val cleanSlug = slug.removePrefix("cobe_").removePrefix("vsmov_")

        val kkDeferred = if (RemoteConfigManager.isSourceEnabled("kkphim")) async {
            kotlinx.coroutines.withTimeoutOrNull(4500L) { fetchKkPhimMovieDetail(cleanSlug) }
        } else null
        val vsDeferred = if (RemoteConfigManager.isSourceEnabled("vsmov")) async {
            kotlinx.coroutines.withTimeoutOrNull(4500L) { getVsmovMovieDetail(cleanSlug) }
        } else null
        val cobeDeferred = if (RemoteConfigManager.isSourceEnabled("cobephim")) async {
            kotlinx.coroutines.withTimeoutOrNull(4500L) { getCoBeMovieDetail(cleanSlug) }
        } else null
        val nguoncDeferred = if (RemoteConfigManager.isSourceEnabled("nguonc")) async {
            kotlinx.coroutines.withTimeoutOrNull(3500L) { getNguonCMovieDetail(cleanSlug) }
        } else null

        val kkDetail = try { kkDeferred?.await() } catch (_: Exception) { null }
        val vsDetail = try { vsDeferred?.await() } catch (_: Exception) { null }
        val cobeDetail = try { cobeDeferred?.await() } catch (_: Exception) { null }
        val nguoncDetail = try { nguoncDeferred?.await() } catch (_: Exception) { null }

        val primaryDetail = when {
            isCobePrimary -> cobeDetail ?: kkDetail ?: vsDetail ?: nguoncDetail
            isVsmovPrimary -> vsDetail ?: kkDetail ?: cobeDetail ?: nguoncDetail
            else -> kkDetail ?: vsDetail ?: cobeDetail ?: nguoncDetail
        } ?: return@withContext null

        val rawCombinedGroups = mutableListOf<ServerGroupDto>()
        when {
            isCobePrimary -> {
                rawCombinedGroups.addAll(cobeDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(kkDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(vsDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(nguoncDetail?.episodes.orEmpty())
            }
            isVsmovPrimary -> {
                rawCombinedGroups.addAll(vsDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(kkDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(cobeDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(nguoncDetail?.episodes.orEmpty())
            }
            else -> {
                rawCombinedGroups.addAll(kkDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(vsDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(cobeDetail?.episodes.orEmpty())
                rawCombinedGroups.addAll(nguoncDetail?.episodes.orEmpty())
            }
        }

        val crossPopulatedGroups = rawCombinedGroups.mapNotNull { grp ->
            val merged = mergeAndGroupEpisodes(grp.serverData, rawCombinedGroups, grp.serverName)
            if (merged.isEmpty()) null else grp.copy(serverData = merged)
        }.toMutableList()

        // Cross-Source Title Rescue: nếu phim từ NguonC (hoặc slug lệch) ra 0 tập .m3u8,
        // tự động đối chiếu theo tên phim sang KKPhim / VSMov để cứu trọn bộ tập phát mượt.
        val movieObj = primaryDetail.movie
        if (crossPopulatedGroups.isEmpty() && movieObj != null) {
            val rescueQueries = listOf(movieObj.name, movieObj.originName)
                .map { it.orEmpty().trim() }
                .filter { it.length >= 2 }
                .distinct()
            val targetTitleNorm = normalizeTitleForMatch(movieObj.name)
            val targetOriginNorm = normalizeTitleForMatch(movieObj.originName)
            outer@ for (q in rescueQueries) {
                val hits = try {
                    kotlinx.coroutines.withTimeoutOrNull(2500L) {
                        val enc = java.net.URLEncoder.encode(q, "UTF-8")
                        val kk = executeListRequest("${RemoteConfigManager.getBaseUrl()}/v1/api/tim-kiem?keyword=$enc")
                        val vs = if (RemoteConfigManager.isSourceEnabled("vsmov")) getVsmovList("tim-kiem?keyword=$enc&limit=8") else emptyList()
                        kk + vs
                    }.orEmpty()
                } catch (_: Exception) { emptyList() }
                val best = hits.firstOrNull { cand ->
                    val cName = normalizeTitleForMatch(cand.name)
                    val cOrig = normalizeTitleForMatch(cand.originName)
                    cName == targetTitleNorm ||
                        (targetOriginNorm.isNotBlank() && (cOrig == targetOriginNorm || cName == targetOriginNorm))
                } ?: hits.firstOrNull()
                if (best != null && !best.slug.equals(slug, ignoreCase = true)) {
                    val rescued = try {
                        val bClean = best.slug.removePrefix("vsmov_")
                        if (best.slug.startsWith("vsmov_")) getVsmovMovieDetail(bClean) else fetchKkPhimMovieDetail(bClean)
                    } catch (_: Exception) { null }
                    val rGroups = rescued?.episodes.orEmpty().filter { it.serverData.isNotEmpty() }
                    if (rGroups.isNotEmpty()) {
                        rGroups.forEach { grp ->
                            crossPopulatedGroups.add(
                                grp.copy(serverData = mergeAndGroupEpisodes(grp.serverData, rGroups, grp.serverName))
                            )
                        }
                        break@outer
                    }
                }
            }
        }

        // If movie is a single feature film, also check 4K Torrent sources
        val movieName = movieObj?.originName?.ifBlank { movieObj.name } ?: movieObj?.name
        if (!isCobePrimary && !movieName.isNullOrBlank() && movieObj?.type == "single") {
            try {
                val torrents = kotlinx.coroutines.withTimeoutOrNull(2500L) { searchYtsTorrents(movieName) }.orEmpty()
                if (torrents.isNotEmpty()) {
                    val topTorrent = torrents.first()
                    crossPopulatedGroups.add(
                        ServerGroupDto(
                            serverName = "💎 Server 4K Cinema (Torrent)",
                            serverData = listOf(
                                EpisodeItemDto(
                                    name = "4K Cinema (Torrent YTS)",
                                    slug = topTorrent.slug,
                                    linkM3u8 = null,
                                    linkEmbed = null
                                )
                            )
                        )
                    )
                }
            } catch (_: Exception) {}
        }

        val canonicalCount = crossPopulatedGroups.firstOrNull()?.serverData?.size ?: 0
        val updatedMovie = if (movieObj != null && canonicalCount > 1) {
            movieObj.copy(
                slug = slug,
                episodeCurrent = "Trọn bộ $canonicalCount tập",
                episodeTotal = "$canonicalCount tập"
            )
        } else {
            movieObj?.copy(slug = slug)
        }

        primaryDetail.copy(
            movie = updatedMovie,
            episodes = crossPopulatedGroups
        )
    }

    private suspend fun getNguonCMovieDetail(slug: String): MovieDetailResponse? = withContext(Dispatchers.IO) {
        for (origin in RemoteConfigManager.getNguonCOrigins()) {
            try {
                val req = Request.Builder()
                    .url("$origin/api/film/$slug")
                    .header("User-Agent", "DuyTV/1.0")
                    .build()
                val res = executeSafe(req)
                if (!res.isSuccessful) {
                    if (!shouldFailoverOnDetailResponse(res.code, res.errorBodyText)) return@withContext null
                    continue
                }
                val json = res.body?.string() ?: continue
                val root = JsonParser.parseString(json).asJsonObject
                if (!root.has("movie") || !root.get("movie").isJsonObject) continue
                val m = root.getAsJsonObject("movie")
                val id = if (m.has("id") && !m.get("id").isJsonNull) m.get("id").asString else slug
                val name = if (m.has("name") && !m.get("name").isJsonNull) m.get("name").asString else slug
                val originName = if (m.has("original_name") && !m.get("original_name").isJsonNull) m.get("original_name").asString else name
                val desc = if (m.has("description") && !m.get("description").isJsonNull) m.get("description").asString.replace(Regex("<[^>]*>"), "") else ""
                val poster = if (m.has("poster_url") && !m.get("poster_url").isJsonNull) m.get("poster_url").asString else ""
                val thumb = if (m.has("thumb_url") && !m.get("thumb_url").isJsonNull) m.get("thumb_url").asString else poster
                val time = if (m.has("time") && !m.get("time").isJsonNull) m.get("time").asString else ""
                val currentEp = if (m.has("current_episode") && !m.get("current_episode").isJsonNull) m.get("current_episode").asString else "Full"
                val totalEp = if (m.has("total_episodes") && !m.get("total_episodes").isJsonNull) m.get("total_episodes").asString else "1"
                val quality = if (m.has("quality") && !m.get("quality").isJsonNull) m.get("quality").asString else "FHD"
                val lang = if (m.has("language") && !m.get("language").isJsonNull) m.get("language").asString else "Vietsub"

                val serverGroups = mutableListOf<ServerGroupDto>()
                if (m.has("episodes") && m.get("episodes").isJsonArray) {
                    val epsArr = m.getAsJsonArray("episodes")
                    for (sElem in epsArr) {
                        val sObj = sElem.asJsonObject
                        val sName = if (sObj.has("server_name") && !sObj.get("server_name").isJsonNull) sObj.get("server_name").asString else "Server NguonC"
                        val epItems = mutableListOf<EpisodeItemDto>()
                        if (sObj.has("items") && sObj.get("items").isJsonArray) {
                            for (iElem in sObj.getAsJsonArray("items")) {
                                val iObj = iElem.asJsonObject
                                val epName = if (iObj.has("name") && !iObj.get("name").isJsonNull) iObj.get("name").asString else "1"
                                val epSlug = if (iObj.has("slug") && !iObj.get("slug").isJsonNull) iObj.get("slug").asString else epName
                                val m3u8 = if (iObj.has("m3u8") && !iObj.get("m3u8").isJsonNull) iObj.get("m3u8").asString else null
                                val embed = if (iObj.has("embed") && !iObj.get("embed").isJsonNull) iObj.get("embed").asString else null
                                if (isPlayableVodStreamOrToken(m3u8)) {
                                    epItems.add(EpisodeItemDto(name = epName, slug = epSlug, linkM3u8 = m3u8, linkEmbed = embed))
                                }
                            }
                        }
                        if (epItems.isNotEmpty()) {
                            serverGroups.add(
                                ServerGroupDto(
                                    serverName = "🌐 $sName (NguonC)",
                                    serverData = mergeAndGroupEpisodes(epItems, emptyList(), sName)
                                )
                            )
                        }
                    }
                }

                return@withContext MovieDetailResponse(
                    status = true,
                    msg = "OK",
                    movie = MovieDetailDto(
                        id = id,
                        name = name,
                        slug = slug,
                        originName = originName,
                        content = desc,
                        type = if (totalEp == "1") "single" else "series",
                        status = "ongoing",
                        thumbUrl = thumb,
                        posterUrl = poster,
                        time = time,
                        episodeCurrent = currentEp,
                        episodeTotal = totalEp,
                        quality = quality,
                        lang = lang,
                        year = 2026
                    ),
                    episodes = serverGroups
                )
            } catch (_: Exception) {}
        }
        null
    }

    private suspend fun getTorrentMovieDetail(slug: String): MovieDetailResponse? = withContext(Dispatchers.IO) {
        // slug format: torrent_{id}_{imdbCode}
        val parts = slug.split("_")
        val movieId = parts.getOrNull(1) ?: return@withContext null
        val imdbCode = parts.getOrNull(2) ?: ""

        var json: String? = null
        for (mirror in currentYtsMirrors()) {
            try {
                val detailUrl = "$mirror/api/v2/movie_details.json?movie_id=$movieId&with_images=true"
                val req = Request.Builder()
                    .url(detailUrl)
                    .header("User-Agent", "Mozilla/5.0 DuyTV/1.0")
                    .build()
                val res = executeSafe(req)
                if (res.isSuccessful) {
                    val body = res.body?.string()
                    if (!body.isNullOrBlank()) {
                        json = body
                        break
                    }
                }
            } catch (_: Exception) {}
        }
        if (json.isNullOrBlank()) return@withContext null

        try {
            if (true) {
                val jsonTree = JsonParser.parseString(json).asJsonObject
                val m = jsonTree.getAsJsonObject("data").getAsJsonObject("movie")

                val title = m.get("title").asString
                val titleLong = if (m.has("title_long") && !m.get("title_long").isJsonNull) m.get("title_long").asString else title
                val desc = if (m.has("description_full") && !m.get("description_full").isJsonNull) m.get("description_full").asString else ""
                val cover = if (m.has("large_cover_image") && !m.get("large_cover_image").isJsonNull) m.get("large_cover_image").asString else ""
                val bg = if (m.has("background_image_original") && !m.get("background_image_original").isJsonNull) m.get("background_image_original").asString else cover
                val year = if (m.has("year") && !m.get("year").isJsonNull) m.get("year").asInt else 2026
                val rating = if (m.has("rating") && !m.get("rating").isJsonNull) m.get("rating").asDouble else 0.0
                val runtime = if (m.has("runtime") && !m.get("runtime").isJsonNull) "${m.get("runtime").asInt} phút" else "120 phút"

                val episodeList = mutableListOf<EpisodeItemDto>()
                if (m.has("torrents") && m.get("torrents").isJsonArray) {
                    val torrentsArray = m.getAsJsonArray("torrents")
                    torrentsArray.forEach { tElem ->
                        val tObj = tElem.asJsonObject
                        val quality = tObj.get("quality").asString
                        val type = if (tObj.has("type") && !tObj.get("type").isJsonNull) tObj.get("type").asString else "Bluray"
                        val size = tObj.get("size").asString
                        val seeds = tObj.get("seeds").asInt
                        val hash = tObj.get("hash").asString
                        val magnet = "magnet:?xt=urn:btih:$hash&dn=${URLEncoder.encode(title, "UTF-8")}&tr=udp://open.demonii.com:1337/announce&tr=udp://tracker.openbittorrent.com:80"

                        episodeList.add(
                            EpisodeItemDto(
                                name = "$quality $type ($size • $seeds seeds)",
                                slug = hash,
                                linkM3u8 = magnet,
                                linkEmbed = magnet
                            )
                        )
                    }
                }

                val serverGroups = mutableListOf<ServerGroupDto>()
                serverGroups.add(
                    ServerGroupDto(
                        serverName = "💎 Server 4K UHD Torrent (YTS & Debrid)",
                        serverData = episodeList
                    )
                )

                // Bổ sung thêm nguồn Torrentio (1337x, TorrentGalaxy, EZTV, RARBG) khi có IMDb ID
                if (imdbCode.startsWith("tt")) {
                    try {
                        val tioReq = Request.Builder()
                            .url("https://torrentio.strem.fun/stream/movie/$imdbCode.json")
                            .header("User-Agent", "Mozilla/5.0 DuyTV/1.0")
                            .build()
                        val tioRes = executeSafe(tioReq)
                        if (tioRes.isSuccessful) {
                            val tioBody = tioRes.body?.string()
                            if (!tioBody.isNullOrBlank()) {
                                val tioJson = JsonParser.parseString(tioBody).asJsonObject
                                val streamsArr = if (tioJson.has("streams") && tioJson.get("streams").isJsonArray) {
                                    tioJson.getAsJsonArray("streams")
                                } else null
                                val tioEpisodes = streamsArr?.take(6)?.mapNotNull { sElem ->
                                    val sObj = sElem.asJsonObject
                                    val hash = if (sObj.has("infoHash") && !sObj.get("infoHash").isJsonNull) sObj.get("infoHash").asString else ""
                                    if (hash.isBlank()) return@mapNotNull null
                                    val rawTitle = if (sObj.has("title") && !sObj.get("title").isJsonNull) sObj.get("title").asString else "4K Remux"
                                    val shortLabel = rawTitle.replace("\n", " • ").take(72)
                                    val magnet = "magnet:?xt=urn:btih:$hash&dn=${URLEncoder.encode(title, "UTF-8")}&tr=udp://open.demonii.com:1337/announce&tr=udp://tracker.openbittorrent.com:80"
                                    EpisodeItemDto(
                                        name = shortLabel,
                                        slug = hash,
                                        linkM3u8 = magnet,
                                        linkEmbed = magnet
                                    )
                                } ?: emptyList()
                                if (tioEpisodes.isNotEmpty()) {
                                    serverGroups.add(
                                        ServerGroupDto(
                                            serverName = "🚀 Server 4K Remux (Torrentio 1337x/TGx)",
                                            serverData = tioEpisodes
                                        )
                                    )
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }

                // Check if KKPhim has this movie in Vietnamese for instant 1-click fallback
                try {
                    val kkMatches = searchMovies(title)
                    val firstMatch = kkMatches.firstOrNull { !it.slug.startsWith("torrent_") }
                    if (firstMatch != null) {
                        val cleanMatchSlug = firstMatch.slug.removePrefix("cobe_").removePrefix("vsmov_")
                        val kkDetail = fetchKkPhimMovieDetail(cleanMatchSlug)
                        if (kkDetail?.episodes != null && kkDetail.episodes.isNotEmpty()) {
                            val vipServer = kkDetail.episodes.first()
                            serverGroups.add(
                                ServerGroupDto(
                                    serverName = "⚡ Server VIP Vietsub (Phát ngay mượt mà)",
                                    serverData = vipServer.serverData
                                )
                            )
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }

                val movieDetail = MovieDetailDto(
                    id = movieId,
                    name = title,
                    slug = slug,
                    originName = titleLong,
                    content = if (desc.isNotBlank()) desc else "Phim chất lượng cao 4K Ultra HD bản quyền quốc tế có tích hợp phụ đề tiếng Việt tự động.",
                    type = "single",
                    status = "Hoàn tất",
                    thumbUrl = bg,
                    posterUrl = cover,
                    time = runtime,
                    episodeCurrent = "4K UHD Remux",
                    episodeTotal = "1 Tập",
                    quality = "4K UHD",
                    lang = "Vietsub Tự Động",
                    year = year
                )

                return@withContext MovieDetailResponse(
                    status = true,
                    msg = "OK",
                    movie = movieDetail,
                    episodes = serverGroups
                )
            }
        } catch (_: Exception) {}
        null
    }

    private fun getCoBeReferer(): String {
        val front = RemoteConfigManager.getCoBeFrontendMirrors().firstOrNull()
            ?: RemoteConfigManager.getCoBePhimBaseUrl()
        return "${front.trimEnd('/')}/"
    }

    suspend fun getCoBeCategoryMovies(catSlug: String, page: Int = 1): List<MovieItemDto> = withContext(Dispatchers.IO) {
        try {
            val url = "${RemoteConfigManager.getCoBePhimBackendUrl()}/api/v1/movies/by-category/$catSlug?page=$page&limit=24"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/1.0")
                .header("Referer", getCoBeReferer())
                .build()
            val res = executeSafe(req)
            if (res.isSuccessful) {
                val json = res.body?.string() ?: return@withContext emptyList()
                val jsonTree = JsonParser.parseString(json).asJsonObject
                if (jsonTree.has("result") && jsonTree.get("result").isJsonArray) {
                    val array = jsonTree.getAsJsonArray("result")
                    return@withContext array.mapNotNull { elem ->
                        try {
                            if (!elem.isJsonObject) return@mapNotNull null
                            val obj = elem.asJsonObject
                            val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                            val slug = obj.get("slug")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                            val originName = obj.get("origin_name")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                            val thumb = obj.get("thumbnail")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                            val poster = obj.get("poster")?.takeIf { it.isJsonPrimitive }?.asString ?: thumb
                            val year = obj.get("publish_year")?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull() ?: 2001
                            val lang = obj.get("language")?.takeIf { it.isJsonPrimitive }?.asString ?: "Lồng Tiếng"

                            MovieItemDto(
                                id = "cobe_$slug",
                                name = name,
                                slug = "cobe_$slug",
                                originName = originName,
                                posterUrl = poster,
                                thumbUrl = thumb,
                                year = year,
                                source = "CoBePhim",
                                qualityTag = lang,
                                badge = "🌸 CỔ TRANG"
                            )
                        } catch (_: Exception) {
                            null
                        }
                    }.distinctBy { it.slug }
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
        emptyList()
    }

    private suspend fun getCoBeMovieDetail(slug: String): MovieDetailResponse? = withContext(Dispatchers.IO) {
        try {
            val backend = RemoteConfigManager.getCoBePhimBackendUrl()
            val url = "$backend/api/v1/movies/get-episodes/$slug"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/1.0")
                .header("Referer", getCoBeReferer())
                .build()
            val res = executeSafe(req)
            if (res.isSuccessful) {
                val json = res.body?.string() ?: return@withContext null
                val jsonTree = JsonParser.parseString(json).asJsonObject

                val name = jsonTree.get("name").asString
                val originName = if (jsonTree.has("origin_name") && !jsonTree.get("origin_name").isJsonNull) jsonTree.get("origin_name").asString else ""
                val desc = if (jsonTree.has("description") && !jsonTree.get("description").isJsonNull) jsonTree.get("description").asString else ""
                val thumb = if (jsonTree.has("thumbnail") && !jsonTree.get("thumbnail").isJsonNull) jsonTree.get("thumbnail").asString else ""
                val poster = if (jsonTree.has("poster") && !jsonTree.get("poster").isJsonNull) jsonTree.get("poster").asString else thumb
                val year = if (jsonTree.has("publish_year") && !jsonTree.get("publish_year").isJsonNull) jsonTree.get("publish_year").asInt else 2001
                val epCurrent = if (jsonTree.has("episode_current") && !jsonTree.get("episode_current").isJsonNull) jsonTree.get("episode_current").asString else "Hoàn tất"
                val epTotal = if (jsonTree.has("episode_total") && !jsonTree.get("episode_total").isJsonNull) jsonTree.get("episode_total").asString else "Trọn bộ"
                val quality = if (jsonTree.has("quality") && !jsonTree.get("quality").isJsonNull) jsonTree.get("quality").asString else "HD"
                val lang = if (jsonTree.has("language") && !jsonTree.get("language").isJsonNull) jsonTree.get("language").asString else "Lồng Tiếng"
                val time = if (jsonTree.has("episode_time") && !jsonTree.get("episode_time").isJsonNull) jsonTree.get("episode_time").asString else "45 phút"

                val dubbedItems = mutableListOf<EpisodeItemDto>()
                val subbedItems = mutableListOf<EpisodeItemDto>()
                val fallbackItems = mutableListOf<EpisodeItemDto>()

                if (jsonTree.has("episodes") && jsonTree.get("episodes").isJsonArray) {
                    val epArray = jsonTree.getAsJsonArray("episodes")
                    epArray.forEach { epElem ->
                        val epObj = epElem.asJsonObject
                        val epId = epObj.get("id").asLong
                        val epName = epObj.get("name").asString
                        val epSlug = epObj.get("slug").asString
                        val srvRaw = if (epObj.has("server") && !epObj.get("server").isJsonNull) epObj.get("server").asString.trim() else ""
                        val srvNorm = removeVietnameseAccents(srvRaw).lowercase()
                        val embedUrl = "$backend/embed/$epId"
                        val dto = EpisodeItemDto(
                            name = epName,
                            slug = "cobe_ep_${epId}_$epSlug",
                            linkM3u8 = null,
                            linkEmbed = embedUrl
                        )
                        // "vietsub #1" and "thuyet minh #1" on CoBePhim point to streamc.xyz/embed.php (HTML iframe)
                        if (srvNorm == "vietsub #1" || srvNorm == "thuyet minh #1") {
                            fallbackItems.add(dto)
                        } else if (srvNorm.contains("thuyet minh") || srvNorm.contains("long tieng")) {
                            dubbedItems.add(dto)
                        } else {
                            subbedItems.add(dto)
                        }
                    }
                }

                val cobeServerGroups = mutableListOf<ServerGroupDto>()
                if (dubbedItems.isNotEmpty()) {
                    val mergedDub = mergeAndGroupEpisodes(dubbedItems, emptyList(), "Thuyết Minh").toMutableList()
                    val firstEp = mergedDub.first()
                    val epId = firstEp.slug.split("_").getOrNull(2)?.toLongOrNull()
                    val resolvedM3u8 = if (epId != null) resolveCoBeEpisode(epId) else null
                    if (resolvedM3u8 != null) {
                        mergedDub[0] = firstEp.copy(
                            linkM3u8 = resolvedM3u8,
                            backupStreams = (listOf(resolvedM3u8) + firstEp.backupStreams).distinct()
                        )
                    }
                    cobeServerGroups.add(
                        ServerGroupDto(
                            serverName = "🌸 Server CoBePhim (Lồng Tiếng / Thuyết Minh)",
                            serverData = mergedDub
                        )
                    )
                }
                if (subbedItems.isNotEmpty()) {
                    val mergedSub = mergeAndGroupEpisodes(subbedItems, emptyList(), "Vietsub").toMutableList()
                    val firstEp = mergedSub.first()
                    val epId = firstEp.slug.split("_").getOrNull(2)?.toLongOrNull()
                    val resolvedM3u8 = if (epId != null) resolveCoBeEpisode(epId) else null
                    if (resolvedM3u8 != null) {
                        mergedSub[0] = firstEp.copy(
                            linkM3u8 = resolvedM3u8,
                            backupStreams = (listOf(resolvedM3u8) + firstEp.backupStreams).distinct()
                        )
                    }
                    cobeServerGroups.add(
                        ServerGroupDto(
                            serverName = "🌸 Server CoBePhim (Vietsub / Song Ngữ)",
                            serverData = mergedSub
                        )
                    )
                }
                if (cobeServerGroups.isEmpty() && fallbackItems.isNotEmpty()) {
                    cobeServerGroups.add(
                        ServerGroupDto(
                            serverName = "🌸 Server CoBePhim (HD)",
                            serverData = mergeAndGroupEpisodes(fallbackItems, emptyList(), "Vietsub")
                        )
                    )
                }

                val movieDetail = MovieDetailDto(
                    id = slug,
                    name = name,
                    slug = "cobe_$slug",
                    originName = originName,
                    content = desc.replace(Regex("<[^>]*>"), ""),
                    type = "series",
                    status = "Hoàn tất",
                    thumbUrl = thumb,
                    posterUrl = poster,
                    time = time,
                    episodeCurrent = epCurrent,
                    episodeTotal = epTotal,
                    quality = quality,
                    lang = lang,
                    year = year
                )

                return@withContext MovieDetailResponse(
                    status = true,
                    msg = "OK",
                    movie = movieDetail,
                    episodes = cobeServerGroups
                )
            }
        } catch (_: Exception) {}
        null
    }

    internal fun extractBalancedJsonObject(text: String, startFromIndex: Int): String? {
        val openIdx = text.indexOf('{', startFromIndex)
        if (openIdx < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in openIdx until text.length) {
            val c = text[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (c == '\\' && inString) {
                escaped = true
                continue
            }
            if (c == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                if (c == '{') depth++
                else if (c == '}') {
                    depth--
                    if (depth == 0) return text.substring(openIdx, i + 1)
                }
            }
        }
        return null
    }

    internal fun extractCoBeCandidatesFromHtml(html: String, epId: Long? = null): List<String> {
        val out = mutableListOf<String>()
        val markerIdx = html.indexOf("window.__PLAYER_DATA__")
        if (markerIdx >= 0) {
            val jsonStr = extractBalancedJsonObject(html, markerIdx)
            if (jsonStr != null) {
                try {
                    val root = JsonParser.parseString(jsonStr).asJsonObject
                    val candidates = mutableListOf<String>()
                    fun addIfUsable(rawUrl: String?, preferFirst: Boolean = false) {
                        val u = rawUrl?.trim().orEmpty()
                        if (!u.startsWith("http", ignoreCase = true)) return
                        if (u.contains("streamc.", ignoreCase = true) || u.contains("embed.php", ignoreCase = true)) return
                        if (preferFirst) candidates.add(0, u) else candidates.add(u)
                    }
                    if (root.has("episode") && root.get("episode").isJsonObject) {
                        val epObj = root.getAsJsonObject("episode")
                        if (epObj.has("playUrl") && !epObj.get("playUrl").isJsonNull) {
                            addIfUsable(epObj.get("playUrl").asString, preferFirst = false)
                        }
                    }
                    if (root.has("episodes") && root.get("episodes").isJsonArray) {
                        val epName = if (root.has("episode") && root.get("episode").isJsonObject) {
                            root.getAsJsonObject("episode").let { if (it.has("name") && !it.get("name").isJsonNull) it.get("name").asString else null }
                        } else null
                        for (el in root.getAsJsonArray("episodes")) {
                            if (!el.isJsonObject) continue
                            val o = el.asJsonObject
                            val idMatch = epId != null && o.has("id") && !o.get("id").isJsonNull && o.get("id").asLong == epId
                            val nameMatch = epName != null && o.has("name") && !o.get("name").isJsonNull && o.get("name").asString == epName
                            if (!idMatch && !nameMatch) continue
                            val url = if (o.has("playUrl") && !o.get("playUrl").isJsonNull) o.get("playUrl").asString else continue
                            val isDirectM3u8 = url.contains(".m3u8", ignoreCase = true) && !url.contains("streamvsmov", ignoreCase = true)
                            addIfUsable(url, preferFirst = isDirectM3u8)
                        }
                    }
                    // Prioritize direct .m3u8 (non-streamc), then streamvsmov streams/videos
                    out.addAll(candidates.filter { it.contains(".m3u8", ignoreCase = true) && !it.contains("streamvsmov", ignoreCase = true) })
                    out.addAll(candidates.filter { it.contains(".m3u8", ignoreCase = true) && it.contains("streamvsmov", ignoreCase = true) })
                    out.addAll(candidates.filter { it.contains("/video/", ignoreCase = true) })
                } catch (_: Exception) {}
            }
        }
        val legacy = Regex("\"encrypted_url\"\\s*:\\s*\"([^\"]+)\"").find(html)
        if (legacy != null) {
            try {
                val decrypted = hexXorDecrypt(legacy.groupValues[1], "mySecretKey2024").trim()
                if (isPlayableVodStreamOrToken(decrypted) && decrypted.startsWith("http", ignoreCase = true)) {
                    out.add(decrypted)
                }
            } catch (_: Exception) {}
        }
        return out.distinct()
    }

    internal fun extractM3u8FromStreamVsMovHtml(html: String): String? {
        val m = Regex("""https?://[^"'\s<>\\]+/(?:master|index)\.m3u8(?:\?[^"'\s<>\\]+)?""", RegexOption.IGNORE_CASE).find(html)
        if (m != null) return m.value.replace("\\/", "/")
        val base = Regex("""(?:const|let|var)\s+baseUrl\s*=\s*["'](https?://[^"'\s]+)["']""").find(html)?.groupValues?.getOrNull(1)
        val hash = Regex("""(?:const|let|var)\s+videoHash\s*=\s*["']([a-zA-Z0-9_-]{8,})["']""").find(html)?.groupValues?.getOrNull(1)
        if (!base.isNullOrBlank() && !hash.isNullOrBlank()) {
            return "${base.replace("\\/", "/").trimEnd('/')}/stream/$hash/master.m3u8"
        }
        return null
    }

    suspend fun resolveStreamVsMovUrl(videoUrl: String): String? = withContext(Dispatchers.IO) {
        val clean = videoUrl.trim()
        if (!clean.startsWith("http", ignoreCase = true)) return@withContext null
        if (clean.contains(".m3u8", ignoreCase = true)) return@withContext clean
        try {
            val req = Request.Builder()
                .url(clean)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/2.7")
                .header("Referer", "${RemoteConfigManager.getVsmovBaseUrl().removeSuffix("/api")}/")
                .build()
            val res = executeSafe(req)
            if (res.isSuccessful) {
                val html = res.body?.string()
                if (!html.isNullOrBlank()) {
                    extractM3u8FromStreamVsMovHtml(html)?.let { return@withContext it }
                }
            }
        } catch (_: Exception) {}
        val fallback = Regex("""^(https?://[^/]*streamvsmov\.[^/]+)/video/([a-zA-Z0-9_-]{8,})""", RegexOption.IGNORE_CASE).find(clean)
        if (fallback != null) {
            return@withContext "${fallback.groupValues[1].trimEnd('/')}/stream/${fallback.groupValues[2]}/master.m3u8"
        }
        null
    }

    suspend fun getVsmovList(path: String, page: Int = 1, defaultBadge: String? = "✨ VSMOV"): List<MovieItemDto> = withContext(Dispatchers.IO) {
        val sep = if (path.contains("?")) "&" else "?"
        for (base in RemoteConfigManager.getVsmovMirrors()) {
            val rawList = tryExecuteList("$base/$path${sep}page=$page&limit=24", defaultBadge)
            if (rawList.isNotEmpty()) {
                return@withContext rawList.map {
                    val prefixedSlug = if (it.slug.startsWith("vsmov_")) it.slug else "vsmov_${it.slug}"
                    it.copy(id = prefixedSlug, slug = prefixedSlug, source = "VSMov", badge = defaultBadge ?: it.badge)
                }
            }
        }
        emptyList()
    }

    suspend fun searchVsmov(keyword: String): List<MovieItemDto> = withContext(Dispatchers.IO) {
        if (!RemoteConfigManager.isSourceEnabled("vsmov")) return@withContext emptyList()
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        getVsmovList("tim-kiem?keyword=$encoded&limit=20", 1, "✨ VSMOV")
    }

    private suspend fun getVsmovMovieDetail(cleanSlug: String): MovieDetailResponse? = withContext(Dispatchers.IO) {
        for (base in RemoteConfigManager.getVsmovMirrors()) {
            try {
                val req = Request.Builder()
                    .url("$base/phim/$cleanSlug")
                    .header("User-Agent", "Mozilla/5.0 DuyTV/2.7")
                    .build()
                val res = executeSafe(req)
                if (!res.isSuccessful) {
                    if (!shouldFailoverOnDetailResponse(res.code, res.errorBodyText)) return@withContext null
                    continue
                }
                val bodyStr = res.body?.string() ?: continue
                val rawDetail = gson.fromJson(bodyStr, MovieDetailResponse::class.java)
                if (rawDetail?.status == true && rawDetail.movie != null) {
                    val groups = rawDetail.episodes.orEmpty().mapNotNull { grp ->
                        val cleanSrv = grp.serverName.replace(Regex("\\s+"), " ").trim().ifBlank { "Server VSMov" }
                        val rawEps = grp.serverData.map { ep ->
                            val emb = ep.linkEmbed?.trim().orEmpty()
                            val tok = if (emb.startsWith("http", ignoreCase = true) && emb.contains("/video/", ignoreCase = true)) {
                                "vsmov_vid_$emb"
                            } else null
                            val backups = buildList {
                                ep.linkM3u8?.takeIf { it.startsWith("http") }?.let { add(it) }
                                if (tok != null) add(tok)
                            }
                            ep.copy(
                                slug = tok ?: ep.slug,
                                backupStreams = backups
                            )
                        }
                        val merged = mergeAndGroupEpisodes(rawEps, emptyList(), cleanSrv).toMutableList()
                        if (merged.isEmpty()) return@mapNotNull null
                        val firstEp = merged.first()
                        if (firstEp.linkM3u8.isNullOrBlank()) {
                            val firstTok = firstEp.backupStreams.firstOrNull { it.startsWith("vsmov_vid_") }
                                ?: firstEp.slug.takeIf { it.startsWith("vsmov_vid_") }
                            val resolved = firstTok?.let { resolveAnyVodCandidate(it) }
                            if (!resolved.isNullOrBlank()) {
                                merged[0] = firstEp.copy(
                                    linkM3u8 = resolved,
                                    backupStreams = (listOf(resolved) + firstEp.backupStreams).distinct()
                                )
                            }
                        }
                        grp.copy(serverName = "✨ $cleanSrv (VSMov)", serverData = merged)
                    }
                    if (groups.isNotEmpty()) {
                        return@withContext rawDetail.copy(
                            movie = rawDetail.movie.copy(slug = "vsmov_$cleanSlug"),
                            episodes = groups
                        )
                    }
                }
            } catch (_: Exception) {}
        }
        null
    }

    fun hexXorDecrypt(hex: String, key: String = "mySecretKey2024"): String {
        if (key.isEmpty() || hex.length < 2) return ""
        return try {
            val sb = StringBuilder()
            var i = 0
            while (i < hex.length - 1) {
                val b = hex.substring(i, i + 2).toInt(16)
                val k = key[(i / 2) % key.length].code
                sb.append((b xor k).toChar())
                i += 2
            }
            sb.toString()
        } catch (_: Exception) {
            ""
        }
    }

    suspend fun resolveCoBeEpisode(epId: Long): String? = withContext(Dispatchers.IO) {
        try {
            val url = "${RemoteConfigManager.getCoBePhimBackendUrl()}/embed/$epId"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/1.0")
                .header("Referer", getCoBeReferer())
                .build()
            val res = executeSafe(req)
            if (res.isSuccessful) {
                val html = res.body?.string() ?: return@withContext null
                for (cand in extractCoBeCandidatesFromHtml(html, epId)) {
                    if (cand.contains("/video/", ignoreCase = true) && cand.contains("streamvsmov", ignoreCase = true)) {
                        val resolved = resolveStreamVsMovUrl(cand)
                        if (!resolved.isNullOrBlank()) return@withContext resolved
                    } else if (isPlayableVodStreamOrToken(cand)) {
                        return@withContext cand
                    }
                }
            }
        } catch (_: Exception) {}
        null
    }

    suspend fun resolveAnyVodCandidate(candidate: String): String? = withContext(Dispatchers.IO) {
        val clean = candidate.trim()
        if (clean.isBlank()) return@withContext null
        if (clean.startsWith("cobe_ep_")) {
            val epId = clean.split("_").getOrNull(2)?.toLongOrNull() ?: return@withContext null
            return@withContext resolveCoBeEpisode(epId)
        }
        if (clean.startsWith("vsmov_vid_")) {
            return@withContext resolveStreamVsMovUrl(clean.removePrefix("vsmov_vid_"))
        }
        if (isPlayableVodStreamOrToken(clean)) return@withContext clean
        null
    }

    private fun removeVietnameseAccents(str: String): String {
        val nfd = java.text.Normalizer.normalize(str, java.text.Normalizer.Form.NFD)
        return Regex("\\p{InCombiningDiacriticalMarks}+").replace(nfd, "")
            .replace("đ", "d").replace("Đ", "D")
    }

    private fun normalizeTitleForMatch(str: String?): String {
        if (str.isNullOrBlank()) return ""
        return removeVietnameseAccents(str.trim().lowercase())
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    private fun getSmartKeywordAliases(rawKeyword: String): List<String> {
        val lower = rawKeyword.trim().lowercase()
        val aliases = mutableListOf<String>()

        if (lower.contains("đắc kỷ") || lower.contains("đắc kỉ") || lower.contains("đát kỷ") || lower.contains("dac ky") || lower.contains("trụ vương")) {
            aliases.add("dac ky")
            aliases.add("đắc kỷ")
            aliases.add("đát kỷ")
            aliases.add("phong thần")
            aliases.add("gods of honour")
        }

        if (lower.contains("tây du") || lower.contains("tay du") || lower.contains("ngộ không")) {
            aliases.add("tay du ky")
            aliases.add("tây du ký")
        }

        if (lower.contains("bao thanh") || lower.contains("triển chiêu") || lower.contains("bao công")) {
            aliases.add("bao thanh thien")
            aliases.add("bao thanh thiên")
        }

        if (lower.contains("thiên long") || lower.contains("thien long") || lower.contains("kiều phong")) {
            aliases.add("thien long bat bo")
            aliases.add("thiên long bát bộ")
        }

        if (lower.contains("thần điêu") || lower.contains("than dieu") || lower.contains("dương quá")) {
            aliases.add("than dieu dai hiep")
            aliases.add("thần điêu đại hiệp")
        }

        if (lower.contains("xạ điêu") || lower.contains("xa dieu")) {
            aliases.add("anh hung xa dieu")
            aliases.add("anh hùng xạ điêu")
        }

        if (lower.contains("tam quốc") || lower.contains("tam quoc")) {
            aliases.add("tam quoc")
            aliases.add("tam quốc")
        }

        if (lower.contains("ỷ thiên") || lower.contains("y thien")) {
            aliases.add("y thien do long ky")
            aliases.add("ỷ thiên đồ long ký")
        }

        val unaccented = removeVietnameseAccents(rawKeyword)
        if (unaccented != rawKeyword) {
            aliases.add(unaccented)
        }

        return aliases.distinct()
    }

    suspend fun searchCoBePhim(keyword: String, aliases: List<String> = emptyList()): List<MovieItemDto> = withContext(Dispatchers.IO) {
        val queries = (listOf(keyword) + aliases).distinct()
        val results = mutableListOf<MovieItemDto>()
        val seenSlugs = mutableSetOf<String>()

        for (q in queries) {
            try {
                val encoded = URLEncoder.encode(q, "UTF-8")
                val url = "${RemoteConfigManager.getCoBePhimBackendUrl()}/api/v1/movies/search?keyword=$encoded&page=1&limit=32"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) DuyTV/1.0")
                    .header("Referer", getCoBeReferer())
                    .build()
                val res = executeSafe(req)
                if (res.isSuccessful) {
                    val json = res.body?.string() ?: continue
                    val jsonTree = JsonParser.parseString(json).asJsonObject
                    if (jsonTree.has("result") && jsonTree.get("result").isJsonArray) {
                        val array = jsonTree.getAsJsonArray("result")
                        array.forEach { elem ->
                            val obj = elem.asJsonObject
                            val name = obj.get("name").asString
                            val slug = obj.get("slug").asString
                            val originName = if (obj.has("origin_name") && !obj.get("origin_name").isJsonNull) obj.get("origin_name").asString else ""
                            val thumb = if (obj.has("thumbnail") && !obj.get("thumbnail").isJsonNull) obj.get("thumbnail").asString else ""
                            val poster = if (obj.has("poster") && !obj.get("poster").isJsonNull) obj.get("poster").asString else thumb
                            val year = if (obj.has("publish_year") && !obj.get("publish_year").isJsonNull) obj.get("publish_year").asInt else 2001
                            val lang = if (obj.has("language") && !obj.get("language").isJsonNull) obj.get("language").asString else "Lồng Tiếng"

                            if (seenSlugs.add(slug)) {
                                results.add(
                                    MovieItemDto(
                                        id = "cobe_$slug",
                                        name = name,
                                        slug = "cobe_$slug",
                                        originName = originName,
                                        posterUrl = poster,
                                        thumbUrl = thumb,
                                        year = year,
                                        source = "CoBePhim",
                                        qualityTag = lang,
                                        badge = "🌸 CỔ TRANG"
                                    )
                                )
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
            if (results.size >= 25) break
        }
        results
    }

    suspend fun searchAllSources(keyword: String): List<MovieItemDto> = withContext(Dispatchers.IO) {
        val aliases = getSmartKeywordAliases(keyword)

        val cobeDeferred = if (RemoteConfigManager.isSourceEnabled("cobephim")) async { searchCoBePhim(keyword, aliases) } else null
        val vsmovDeferred = if (RemoteConfigManager.isSourceEnabled("vsmov")) async { searchVsmov(keyword) } else null
        val kkphimDeferred = if (RemoteConfigManager.isSourceEnabled("kkphim")) async { searchMoviesWithAliases(keyword, aliases) } else null
        val nguoncDeferred = if (RemoteConfigManager.isSourceEnabled("nguonc")) async { searchNguonC(keyword) } else null
        val ytsDeferred = if (RemoteConfigManager.isSourceEnabled("torrent4k")) async { searchYtsTorrents(keyword) } else null

        val cobeList = try { cobeDeferred?.await().orEmpty() } catch (_: Exception) { emptyList() }
        val vsList = try { vsmovDeferred?.await().orEmpty() } catch (_: Exception) { emptyList() }
        val kkList = try { kkphimDeferred?.await().orEmpty() } catch (_: Exception) { emptyList() }
        val ncList = try { nguoncDeferred?.await().orEmpty() } catch (_: Exception) { emptyList() }
        val ytsList = try { ytsDeferred?.await().orEmpty() } catch (_: Exception) { emptyList() }

        val combined = mutableListOf<MovieItemDto>()
        val seenSlugs = mutableSetOf<String>()

        // 1. CoBePhim (Top Ancient / TVB Drama source!)
        for (item in cobeList) {
            if (seenSlugs.add(item.slug)) combined.add(item)
        }
        // 2. KKPhim VIP
        for (item in kkList) {
            if (seenSlugs.add(item.slug)) combined.add(item)
        }
        // 3. VSMov (Thuyết Minh & Lồng Tiếng mới cập nhật)
        for (item in vsList) {
            if (seenSlugs.add(item.slug)) combined.add(item)
        }
        // 4. NguonC
        for (item in ncList) {
            if (seenSlugs.add(item.slug)) combined.add(item)
        }
        // 5. Torrent 4K
        for (item in ytsList) {
            if (seenSlugs.add(item.slug)) combined.add(item)
        }

        combined
    }

    suspend fun searchMoviesWithAliases(keyword: String, aliases: List<String>): List<MovieItemDto> = withContext(Dispatchers.IO) {
        val list = mutableListOf<MovieItemDto>()
        val seen = mutableSetOf<String>()
        val queries = (listOf(keyword) + aliases).distinct()
        for (q in queries) {
            try {
                val matches = searchMovies(q)
                for (m in matches) {
                    if (seen.add(m.slug)) list.add(m)
                }
            } catch (_: Exception) {}
            if (list.size >= 30) break
        }
        list
    }

    suspend fun searchMovies(keyword: String): List<MovieItemDto> = withContext(Dispatchers.IO) {
        val base = RemoteConfigManager.getBaseUrl()
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        val url = "$base/v1/api/tim-kiem?keyword=$encoded"
        executeListRequest(url, defaultBadge = "VIP")
    }

    suspend fun searchNguonC(keyword: String): List<MovieItemDto> = withContext(Dispatchers.IO) {
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        for (origin in RemoteConfigManager.getNguonCOrigins()) {
            try {
                val url = "$origin/api/films/search?keyword=$encoded"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "DuyTV/1.0")
                    .build()
                val res = executeSafe(req)
                if (res.isSuccessful) {
                    val json = res.body?.string() ?: continue
                    val jsonTree = JsonParser.parseString(json).asJsonObject
                    if (jsonTree.has("items") && jsonTree.get("items").isJsonArray) {
                        val itemsArray = jsonTree.getAsJsonArray("items")
                        val parsed = itemsArray.map { elem ->
                            val obj = elem.asJsonObject
                            val name = obj.get("name").asString
                            val slug = obj.get("slug").asString
                            val originName = if (obj.has("original_name") && !obj.get("original_name").isJsonNull) obj.get("original_name").asString else ""
                            val poster = if (obj.has("poster_url") && !obj.get("poster_url").isJsonNull) obj.get("poster_url").asString else ""
                            val thumb = if (obj.has("thumb_url") && !obj.get("thumb_url").isJsonNull) obj.get("thumb_url").asString else ""
                            val year = if (obj.has("year") && !obj.get("year").isJsonNull) {
                                try { obj.get("year").asString.toInt() } catch (_: Exception) { 2026 }
                            } else 2026

                            MovieItemDto(
                                id = slug,
                                name = name,
                                slug = slug,
                                originName = originName,
                                posterUrl = poster,
                                thumbUrl = thumb,
                                year = year,
                                source = "NguonC",
                                qualityTag = "FHD",
                                badge = "🌐 NGUỒN C"
                            )
                        }
                        if (parsed.isNotEmpty()) return@withContext parsed
                    }
                }
            } catch (_: Exception) {}
        }
        emptyList()
    }

    suspend fun searchYtsTorrents(keyword: String): List<MovieItemDto> = withContext(Dispatchers.IO) {
        if (!RemoteConfigManager.isSourceEnabled("torrent4k")) return@withContext emptyList()
        val mirrors = currentYtsMirrors()
        val encoded = URLEncoder.encode(keyword, "UTF-8")
        for (mirror in mirrors) {
            try {
                val url = "$mirror/api/v2/list_movies.json?query_term=$encoded&limit=15"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 DuyTV/1.0")
                    .build()
                val res = executeSafe(req)
                if (res.isSuccessful) {
                    val body = res.body?.string() ?: continue
                    val jsonTree = JsonParser.parseString(body).asJsonObject
                    if (jsonTree.has("data") && jsonTree.get("data").isJsonObject &&
                        jsonTree.getAsJsonObject("data").has("movies") &&
                        jsonTree.getAsJsonObject("data").get("movies").isJsonArray
                    ) {
                        val moviesArray = jsonTree.getAsJsonObject("data").getAsJsonArray("movies")
                        return@withContext moviesArray.mapNotNull { elem ->
                            try {
                                if (!elem.isJsonObject) return@mapNotNull null
                                val obj = elem.asJsonObject
                                val id = obj.get("id")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                                val title = obj.get("title")?.takeIf { it.isJsonPrimitive }?.asString ?: return@mapNotNull null
                                val titleLong = obj.get("title_long")?.takeIf { it.isJsonPrimitive }?.asString ?: title
                                val imdbCode = obj.get("imdb_code")?.takeIf { it.isJsonPrimitive }?.asString ?: ""
                                val year = obj.get("year")?.takeIf { it.isJsonPrimitive }?.asString?.toIntOrNull() ?: 2026
                                val rating = obj.get("rating")?.takeIf { it.isJsonPrimitive }?.asString?.toDoubleOrNull() ?: 0.0
                                val cover = obj.get("large_cover_image")?.takeIf { it.isJsonPrimitive }?.asString
                                    ?: obj.get("medium_cover_image")?.takeIf { it.isJsonPrimitive }?.asString
                                    ?: ""

                                MovieItemDto(
                                    id = id,
                                    name = title,
                                    slug = "torrent_${id}_$imdbCode",
                                    originName = titleLong,
                                    posterUrl = cover,
                                    thumbUrl = cover,
                                    year = year,
                                    source = "Torrent4K",
                                    imdbCode = imdbCode,
                                    rating = rating,
                                    qualityTag = "4K UHD",
                                    badge = "💎 4K"
                                )
                            } catch (_: Exception) {
                                null
                            }
                        }.distinctBy { it.slug }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
        emptyList()
    }

    private fun normalizeSubtitleTimestamp(rawTs: String): String {
        val cleaned = rawTs.trim().replace('.', ',')
        val parts = cleaned.split(',')
        val hms = parts[0].split(':')
        val ms = (parts.getOrNull(1) ?: "000").padEnd(3, '0').take(3)
        return when (hms.size) {
            3 -> "%02d:%02d:%02d,%s".format(
                hms[0].toIntOrNull() ?: 0,
                hms[1].toIntOrNull() ?: 0,
                hms[2].toIntOrNull() ?: 0,
                ms
            )
            2 -> "00:%02d:%02d,%s".format(
                hms[0].toIntOrNull() ?: 0,
                hms[1].toIntOrNull() ?: 0,
                ms
            )
            else -> "00:00:00,000"
        }
    }

    private fun sanitizeToCanonicalSrtDataUri(rawSub: String): String? {
        val timingRegex = Regex("""(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{1,3})\s*-->\s*(\d{1,2}:\d{2}(?::\d{2})?[.,]\d{1,3})""")
        val lines = rawSub.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = StringBuilder()
        var cueIndex = 1
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val match = timingRegex.find(line)
            if (match != null) {
                val startNorm = normalizeSubtitleTimestamp(match.groupValues[1])
                val endNorm = normalizeSubtitleTimestamp(match.groupValues[2])
                i++
                val textLines = mutableListOf<String>()
                while (i < lines.size) {
                    val tLine = lines[i].trim()
                    if (tLine.isEmpty()) break
                    if (timingRegex.containsMatchIn(tLine)) break
                    if (tLine.all { it.isDigit() } && i + 1 < lines.size && timingRegex.containsMatchIn(lines[i + 1].trim())) {
                        break
                    }
                    textLines.add(tLine)
                    i++
                }
                if (textLines.isNotEmpty()) {
                    out.append(cueIndex++).append('\n')
                    out.append(startNorm).append(" --> ").append(endNorm).append('\n')
                    textLines.forEach { out.append(it).append('\n') }
                    out.append('\n')
                }
            } else {
                i++
            }
        }
        if (cueIndex == 1) return null
        val encoded = android.util.Base64.encodeToString(
            out.toString().toByteArray(Charsets.UTF_8),
            android.util.Base64.NO_WRAP
        )
        return "data:application/x-subrip;base64,$encoded"
    }

    suspend fun resolveImdbIdByTitle(originName: String?, movieTitle: String?, year: Int?): String? = withContext(Dispatchers.IO) {
        val targetYear = year ?: 0
        val queries = listOf(originName?.trim().orEmpty(), movieTitle?.trim().orEmpty()).filter { it.length >= 2 }.distinct()
        for (q in queries) {
            try {
                val cleanQ = q.replace(Regex("\\([^)]*\\)"), "").trim()
                val encoded = URLEncoder.encode(cleanQ, "UTF-8").replace("+", "%20")
                val firstChar = cleanQ.firstOrNull { it.isLetterOrDigit() }?.lowercaseChar() ?: 'x'
                val url = "https://v3.sg.media-imdb.com/suggestion/$firstChar/$encoded.json"
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 DuyTV/1.0")
                    .build()
                val res = executeSafe(req)
                if (res.isSuccessful) {
                    val json = res.body?.string() ?: continue
                    val root = JsonParser.parseString(json).asJsonObject
                    if (root.has("d") && root.get("d").isJsonArray) {
                        val arr = root.getAsJsonArray("d")
                        var fallbackId: String? = null
                        for (elem in arr) {
                            val obj = elem.asJsonObject
                            val id = if (obj.has("id")) obj.get("id").asString else ""
                            if (!id.startsWith("tt")) continue
                            if (fallbackId == null) fallbackId = id
                            val itemYear = if (obj.has("y") && !obj.get("y").isJsonNull) {
                                try { obj.get("y").asInt } catch (_: Exception) { 0 }
                            } else 0
                            if (targetYear <= 0 || itemYear == 0 || kotlin.math.abs(itemYear - targetYear) <= 1) {
                                return@withContext id
                            }
                        }
                        if (fallbackId != null) return@withContext fallbackId
                    }
                }
            } catch (_: Exception) {}
        }
        null
    }

    suspend fun getVietnameseSubtitle(imdbId: String, episodeNumber: Int = 0): String? = withContext(Dispatchers.IO) {
        if (imdbId.isBlank()) return@withContext null
        val candidateUrls = mutableListOf<String>()
        if (episodeNumber > 0) {
            candidateUrls.add("https://opensubtitles-v3.strem.io/subtitles/series/${imdbId}:1:${episodeNumber}.json")
        }
        candidateUrls.add("https://opensubtitles-v3.strem.io/subtitles/movie/$imdbId.json")

        for (url in candidateUrls) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "Mozilla/5.0 DuyTV/1.0")
                    .build()
                val res = executeSafe(req)
                if (res.isSuccessful) {
                    val json = res.body?.string() ?: continue
                    val jsonTree = JsonParser.parseString(json).asJsonObject
                    if (jsonTree.has("subtitles") && jsonTree.get("subtitles").isJsonArray) {
                        val subs = jsonTree.getAsJsonArray("subtitles")
                        for (sub in subs) {
                            val obj = sub.asJsonObject
                            val lang = if (obj.has("lang")) obj.get("lang").asString else ""
                            if (lang.equals("vie", ignoreCase = true) || lang.equals("vi", ignoreCase = true)) {
                                if (obj.has("url")) {
                                    val subUrl = obj.get("url").asString
                                    try {
                                        val subReq = Request.Builder()
                                            .url(subUrl)
                                            .header("User-Agent", "Mozilla/5.0 DuyTV/1.0")
                                            .build()
                                        val subRes = executeSafe(subReq)
                                        if (subRes.isSuccessful) {
                                            val rawSub = subRes.body?.string()
                                            if (!rawSub.isNullOrBlank()) {
                                                sanitizeToCanonicalSrtDataUri(rawSub)?.let { return@withContext it }
                                            }
                                        }
                                    } catch (_: Exception) {}
                                    return@withContext subUrl
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        null
    }

    private suspend fun tryExecuteList(url: String, defaultBadge: String? = null): List<MovieItemDto> {
        try {
            val cacheBuster = System.currentTimeMillis() / 60000L
            val freshUrl = if (url.contains("?")) "$url&_t=$cacheBuster" else "$url?_t=$cacheBuster"
            val req = Request.Builder()
                .url(freshUrl)
                .header("User-Agent", "DuyTV/1.0")
                .header("Cache-Control", "no-cache, no-store, must-revalidate")
                .header("Pragma", "no-cache")
                .build()
            val res = executeSafe(req)
            if (res.isSuccessful) {
                val json = res.body?.string() ?: return emptyList()
                val parsed = gson.fromJson(json, MovieListResponse::class.java)
                if (parsed?.items != null && parsed.items.isNotEmpty()) {
                    return parsed.items.map {
                        if (defaultBadge != null && it.badge == null) it.copy(badge = defaultBadge) else it
                    }
                }
                val jsonTree = JsonParser.parseString(json).asJsonObject
                if (jsonTree.has("data") && jsonTree.get("data").isJsonObject) {
                    val dataObj = jsonTree.getAsJsonObject("data")
                    val itemsArray = dataObj.get("items")?.takeIf { it.isJsonArray }?.asJsonArray
                    if (itemsArray != null) {
                        return itemsArray.mapNotNull { elem ->
                            try {
                                val item = gson.fromJson(elem, MovieItemDto::class.java) ?: return@mapNotNull null
                                if (defaultBadge != null && item.badge == null) item.copy(badge = defaultBadge) else item
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
        return emptyList()
    }

    private suspend fun executeListRequest(url: String, defaultBadge: String? = null): List<MovieItemDto> {
        val directResult = tryExecuteList(url, defaultBadge)
        if (directResult.isNotEmpty()) return directResult

        // Failover: dùng mirror KKPhim đang bật (tuyệt đối không fallback sang nguồn OPhim đã tắt)
        val fallbackBases = RemoteConfigManager.getKkphimMirrors()
        for (backupBase in fallbackBases) {
            try {
                val uri = java.net.URI(url)
                val pathAndQuery = (uri.rawPath ?: "") + if (uri.rawQuery != null) "?${uri.rawQuery}" else ""
                val backupUrl = "$backupBase$pathAndQuery"
                if (backupUrl != url) {
                    val backupResult = tryExecuteList(backupUrl, defaultBadge)
                    if (backupResult.isNotEmpty()) return backupResult
                }
            } catch (_: Exception) {}
        }
        return emptyList()
    }
}