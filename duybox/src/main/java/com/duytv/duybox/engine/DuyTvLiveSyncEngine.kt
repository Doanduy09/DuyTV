package com.duytv.duybox.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Động Cơ Đồng Bộ Trực Tiếp "Xem Tiếp (Continue Watching)" & "Lịch Bóng Đá Trực Tiếp" (v4.1.0):
 * 1) Khi Tivi đang chạy DuyTV (:8888): kéo tức thì `/api/live_hub` để hiển thị danh sách phim đang xem dở
 *    (bấm 1 chạm tiếp tục phát đúng giây đang xem qua `/api/handoff_resume`) và các trận bóng đá Live.
 * 2) Ngay cả khi Tivi đang tắt hoặc chưa cài DuyTV: tự động lấy lịch bóng đá trực tiếp từ KhoGa Live API
 *    để Anh Duy bấm 1 chạm là đánh thức Tivi và chiếu thẳng trận cầu lên màn hình lớn!
 */
object DuyTvLiveSyncEngine {

    private const val KHOGA_PRIMARY = "https://khoga1.live/api/matches/?has_commentator=true&page_size=50&ordering=smart"
    private const val KHOGA_LIVE_ALL = "https://khoga1.live/api/matches/?status=live&page_size=40"
    private const val KHOGA_MIRROR = "https://khoga.live/api/matches/?has_commentator=true&page_size=50&ordering=smart"
    private const val REMOTE_SOURCES_URL = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/sources.json"
    private const val REMOTE_SOURCES_CDN_MIRROR = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/sources.json"
    private const val FALLBACK_SPORTS_M3U = "https://raw.githubusercontent.com/KevinNitroG/Entertainment/m3u/playlists/coocaa.m3u"
    private const val FALLBACK_SPORTS_CDN_MIRROR = "https://cdn.jsdelivr.net/gh/KevinNitroG/Entertainment@m3u/playlists/coocaa.m3u"

    private val client = OkHttpClient.Builder()
        .connectTimeout(2800, TimeUnit.MILLISECONDS)
        .readTimeout(3800, TimeUnit.MILLISECONDS)
        .callTimeout(5000, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private val publicApiClient = OkHttpClient.Builder()
        .dns(ZeroAppTvCasterEngine.smartPublicDns)
        .connectTimeout(2800, TimeUnit.MILLISECONDS)
        .readTimeout(3800, TimeUnit.MILLISECONDS)
        .callTimeout(5500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    data class ContinueWatchingEntry(
        val slug: String,
        val title: String,
        val episode: String,
        val streamUrl: String,
        val posterUrl: String,
        val positionMs: Long,
        val durationMs: Long
    ) {
        val progressFraction: Float
            get() = if (durationMs > 1000L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0.03f, 0.98f) else 0.35f

        val resumeTimeBadge: String
            get() {
                val totalSec = (positionMs / 1000L).coerceAtLeast(0L)
                val h = totalSec / 3600
                val m = (totalSec % 3600) / 60
                val s = totalSec % 60
                return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
                else String.format(Locale.US, "%02d:%02d", m, s)
            }
    }

    data class LiveFootballEntry(
        val id: String,
        val homeTeam: String,
        val awayTeam: String,
        val kickoffTime: String,
        val tournament: String,
        val statusLabel: String,
        val isLive: Boolean,
        val commentator: String,
        val streamUrl: String,
        val serverCount: Int = 1,
        val backupUrls: List<String> = emptyList()
    )

    private const val LIVE_SPORTS_TV_FALLBACK_HLS =
        "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv5/master.m3u8"
    private val DEAD_BUNNY_FOOTBALL_HOST_RX =
        Regex("""^https?://(?:livecdn\d*|luong)\.cdnfastter\.xyz(?=/|$)""", RegexOption.IGNORE_CASE)
    private val RTMP_ORIGIN_HOST_RX =
        Regex("""^rtmps?://([A-Za-z0-9.-]+)(?::\d+)?/""", RegexOption.IGNORE_CASE)

    /**
     * Tự chữa lành tức thì link bóng đá trực tiếp KhoGà khi BunnyCDN khóa pull-zone (`livecdn321.cdnfastter.xyz` -> `127.0.0.1`):
     * Rút trực tiếp hostname Origin thật từ `backup_stream_url` (`rtmp://rtmp.cdnfastter.xyz/...`) và chuyển sang HTTPS HLS
     * (`https://rtmp.cdnfastter.xyz/live/.../index.m3u8?token=...`) phát mượt 1080p 60fps có sẵn `Access-Control-Allow-Origin: *`!
     */
    internal fun healKhoGaFootballStreamUrlPure(rawUrl: String, rtmpBackupHint: String = ""): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.contains("example.com", ignoreCase = true)) return ""
        val originHost = RTMP_ORIGIN_HOST_RX.find(rtmpBackupHint.trim())
            ?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() && !it.endsWith(".b-cdn.net", true) }
            ?: "rtmp.cdnfastter.xyz"
        val normalized = when {
            trimmed.startsWith("/live/", ignoreCase = true) -> "https://$originHost$trimmed"
            DEAD_BUNNY_FOOTBALL_HOST_RX.containsMatchIn(trimmed) ->
                DEAD_BUNNY_FOOTBALL_HOST_RX.replace(trimmed, "https://$originHost")
            else -> trimmed
        }
        if (!normalized.startsWith("http://", true) && !normalized.startsWith("https://", true)) return ""
        // Chromecast Default Media Receiver (CC1AD845) giải mã HLS (.m3u8) / MP4 / DASH, không giải mã raw HTTP-FLV (.flv)
        val pathOnly = normalized.substringBefore("?").lowercase(Locale.ROOT)
        if (pathOnly.endsWith(".flv")) return ""
        if (normalized.contains("khogalive.b-cdn.net", true) || normalized.contains("live.khoga.space", true)) return ""
        return normalized
    }

    data class LiveHubSnapshot(
        val continueWatching: List<ContinueWatchingEntry> = emptyList(),
        val liveMatches: List<LiveFootballEntry> = emptyList(),
        val syncedFromTv: Boolean = false
    )

    @Volatile
    private var cachedSnapshot: LiveHubSnapshot = LiveHubSnapshot()
    @Volatile
    private var lastFetchMs: Long = 0L

    fun peekCachedHub(): LiveHubSnapshot = cachedSnapshot

    suspend fun fetchLiveHub(context: Context, forceRefresh: Boolean = false): LiveHubSnapshot =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            if (!forceRefresh && now - lastFetchMs < 25_000L &&
                (cachedSnapshot.continueWatching.isNotEmpty() || cachedSnapshot.liveMatches.isNotEmpty())
            ) {
                return@withContext cachedSnapshot
            }

            val tvIp = WirelessTvCastEngine.getActiveTargetIp(context)
            var history = emptyList<ContinueWatchingEntry>()
            var matches = emptyList<LiveFootballEntry>()
            var fromTv = false

            if (tvIp != WirelessTvCastEngine.LOCAL_HOST_IP && tvIp.isNotBlank()) {
                try {
                    val req = Request.Builder().url("http://$tvIp:8888/api/live_hub").get().build()
                    client.newCall(req).execute().use { res ->
                        if (res.isSuccessful) {
                            val parsed = parseDuyTvLiveHubJson(res.body?.string().orEmpty())
                            history = parsed.continueWatching
                            matches = parsed.liveMatches
                            fromTv = true
                        }
                    }
                } catch (_: Exception) {}
            }

            if (matches.isEmpty()) {
                matches = fetchDirectKhoGaMatches()
            }

            val snap = LiveHubSnapshot(
                continueWatching = history,
                liveMatches = matches,
                syncedFromTv = fromTv
            )
            cachedSnapshot = snap
            lastFetchMs = now
            snap
        }

    internal fun parseDuyTvLiveHubJson(rawJson: String): LiveHubSnapshot {
        if (rawJson.isBlank()) return LiveHubSnapshot()
        return try {
            val root = JSONObject(rawJson)
            val cwList = mutableListOf<ContinueWatchingEntry>()
            val cwArr = root.optJSONArray("continue_watching") ?: JSONArray()
            for (i in 0 until cwArr.length()) {
                val o = cwArr.optJSONObject(i) ?: continue
                val title = o.optString("title").trim()
                val url = o.optString("stream_url").trim()
                if (title.isEmpty() || url.isEmpty()) continue
                cwList.add(
                    ContinueWatchingEntry(
                        slug = o.optString("slug"),
                        title = title,
                        episode = o.optString("episode", "Đang xem"),
                        streamUrl = url,
                        posterUrl = o.optString("poster_url"),
                        positionMs = o.optLong("position_ms", 0L),
                        durationMs = o.optLong("duration_ms", 0L)
                    )
                )
            }

            val matchList = mutableListOf<LiveFootballEntry>()
            val mArr = root.optJSONArray("live_matches") ?: JSONArray()
            for (i in 0 until mArr.length()) {
                val o = mArr.optJSONObject(i) ?: continue
                val home = o.optString("home").trim()
                val away = o.optString("away").trim()
                val url = o.optString("stream_url").trim()
                if (home.isEmpty() || url.isEmpty()) continue
                matchList.add(
                    LiveFootballEntry(
                        id = o.optString("id", "m_$i"),
                        homeTeam = home,
                        awayTeam = away,
                        kickoffTime = o.optString("kickoff"),
                        tournament = o.optString("tournament", "Bóng đá Trực tiếp"),
                        statusLabel = o.optString("status_label", "🔴 LIVE"),
                        isLive = o.optBoolean("is_live", true),
                        commentator = o.optString("commentator"),
                        streamUrl = url
                    )
                )
            }
            LiveHubSnapshot(cwList, matchList, syncedFromTv = true)
        } catch (_: Exception) {
            LiveHubSnapshot()
        }
    }

    private fun fetchDirectKhoGaMatches(): List<LiveFootballEntry> {
        val dynamicJsonUrls = mutableListOf<String>()
        val dynamicM3uUrls = mutableListOf<String>()
        for (cfgUrl in listOf(REMOTE_SOURCES_URL, REMOTE_SOURCES_CDN_MIRROR)) {
            try {
                val cfgReq = Request.Builder().url(cfgUrl).header("User-Agent", "DuyBoxUltra/6.2").build()
                val ok = publicApiClient.newCall(cfgReq).execute().use { res ->
                    if (!res.isSuccessful) false
                    else {
                        val body = res.body?.string().orEmpty()
                        if (ZeroAppTvCasterEngine.isIspHtmlBlockPageResponse(res.header("Content-Type"), body)) false
                        else {
                            val arr = JSONObject(body).optJSONArray("sports_sources")
                            if (arr != null) {
                                for (i in 0 until arr.length()) {
                                    val o = arr.optJSONObject(i) ?: continue
                                    val u = o.optString("url", "").trim()
                                    if (!u.startsWith("http", true)) continue
                                    if (o.optString("type", "").equals("json", true)) dynamicJsonUrls.add(u) else dynamicM3uUrls.add(u)
                                }
                                true
                            } else false
                        }
                    }
                }
                if (ok) break
            } catch (_: Exception) {}
        }

        val jsonApis = (listOf(KHOGA_PRIMARY, KHOGA_LIVE_ALL) + dynamicJsonUrls + listOf(KHOGA_MIRROR)).distinct()
        val combined = mutableListOf<LiveFootballEntry>()
        for (apiUrl in jsonApis) {
            try {
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                    .header("Referer", "https://khoga1.live/")
                    .header("Accept", "application/json")
                    .build()
                val list = publicApiClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) emptyList()
                    else parseKhoGaApiJson(res.body?.string().orEmpty())
                }
                combined.addAll(list)
                if (combined.size >= 18) break
            } catch (_: Exception) {}
        }

        if (combined.isEmpty()) {
            val m3uCandidates = buildList {
                for (u in dynamicM3uUrls) {
                    add(u)
                    ZeroAppTvCasterEngine.toJsDelivrMirrorUrlOrNull(u)?.let { add(it) }
                }
                add(FALLBACK_SPORTS_M3U)
                add(FALLBACK_SPORTS_CDN_MIRROR)
            }.distinct()
            for (m3uUrl in m3uCandidates) {
                try {
                    val req = Request.Builder().url(m3uUrl).header("User-Agent", "Mozilla/5.0").build()
                    val parsed = publicApiClient.newCall(req).execute().use { res ->
                        if (!res.isSuccessful) emptyList()
                        else {
                            val body = res.body?.string().orEmpty()
                            if (ZeroAppTvCasterEngine.isIspHtmlBlockPageResponse(res.header("Content-Type"), body)) emptyList()
                            else parseSportsMatchesFromM3u(body)
                        }
                    }
                    combined.addAll(parsed)
                    if (combined.isNotEmpty()) break
                } catch (_: Exception) {}
            }
        }

        return combined
            .distinctBy { "${it.homeTeam.lowercase(Locale.ROOT)}_${it.awayTeam.lowercase(Locale.ROOT)}_${it.kickoffTime}" }
            .sortedByDescending { it.isLive }
            .take(24)
    }

    internal fun parseSportsMatchesFromM3u(m3uContent: String): List<LiveFootballEntry> {
        val out = mutableListOf<LiveFootballEntry>()
        var curTitle = ""
        var curGroup = ""
        val groupRx = Regex("""group-title="([^"]*)"""")
        val timeRx = Regex("""\[(\d{1,2}:\d{2})\]|(?:vào|lúc)\s+(\d{1,2}:\d{2})""", RegexOption.IGNORE_CASE)
        for (rawLine in m3uContent.lines()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF:")) {
                curGroup = groupRx.find(line)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                val cIdx = line.lastIndexOf(',')
                curTitle = if (cIdx in 0 until line.length - 1) line.substring(cIdx + 1).trim() else ""
            } else if (!line.startsWith("#") && (line.startsWith("http://", true) || line.startsWith("https://", true))) {
                val url = line.substringBefore("|").trim()
                val tm = timeRx.find(curTitle)?.let { it.groupValues[1].ifBlank { it.groupValues[2] } }
                val isVs = curTitle.contains(" vs ", true) ||
                    (curTitle.contains(" - ") && curGroup.contains("Trực Tiếp", true))
                if (isVs && !tm.isNullOrBlank()) {
                    val clean = curTitle.replace(Regex("""\[.*?\]"""), "").trim()
                    val parts = clean.split(Regex("""\s+vs\s+""", RegexOption.IGNORE_CASE), limit = 2)
                    val home = parts.getOrNull(0)?.trim().orEmpty().ifBlank { clean }
                    val away = parts.getOrNull(1)?.trim().orEmpty().ifBlank { "Trực Tiếp" }
                    out.add(
                        LiveFootballEntry(
                            id = "m3u_${out.size}",
                            homeTeam = home,
                            awayTeam = away,
                            kickoffTime = tm,
                            tournament = curGroup.ifBlank { "Trực Tiếp Bóng Đá" },
                            statusLabel = "🕒 $tm",
                            isLive = false,
                            commentator = "BLV Tiếng Việt",
                            streamUrl = url,
                            serverCount = 1
                        )
                    )
                    if (out.size >= 16) break
                }
                curTitle = ""
                curGroup = ""
            }
        }
        return out
    }

    internal fun parseKhoGaApiJson(rawJson: String): List<LiveFootballEntry> {
        if (rawJson.isBlank()) return emptyList()
        return try {
            val root = if (rawJson.trimStart().startsWith("[")) {
                JSONObject().put("results", JSONArray(rawJson))
            } else {
                JSONObject(rawJson)
            }
            val arr = root.optJSONArray("results") ?: root.optJSONArray("data") ?: return emptyList()
            val out = mutableListOf<LiveFootballEntry>()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val home = m.optString("home_team_name").trim()
                    .ifBlank { m.optJSONObject("home_team")?.optString("name")?.trim().orEmpty() }
                    .ifBlank { m.optString("home_name", m.optString("home")).trim() }
                val away = m.optString("away_team_name").trim()
                    .ifBlank { m.optJSONObject("away_team")?.optString("name")?.trim().orEmpty() }
                    .ifBlank { m.optString("away_name", m.optString("away")).trim() }
                if (home.isBlank() || away.isBlank()) continue

                val statusStr = m.optString("status").lowercase(Locale.ROOT)
                if (statusStr == "finished" || statusStr == "ended" || statusStr == "canceled" || statusStr == "postponed") continue
                var isLive = statusStr in setOf("live", "inplay", "half_time", "ht", "1h", "2h", "extra_time", "penalties") ||
                    m.optBoolean("is_live", false)

                val allUrls = mutableListOf<String>()
                var commentator = m.optString("commentator_name").trim()
                val matchRtmpHint = m.optString("backup_stream_url").trim()

                // Cấu trúc chuẩn thực tế của KhoGà API (commentator_streams + nested commentator.name + primary_stream_url + backup_stream_url)
                val commStreams = m.optJSONArray("commentator_streams")
                if (commStreams != null) {
                    for (j in 0 until commStreams.length()) {
                        val cObj = commStreams.optJSONObject(j) ?: continue
                        if (cObj.optBoolean("is_live", false)) isLive = true
                        val nestedComm = cObj.optJSONObject("commentator")
                        val cName = cObj.optString("commentator_name").trim()
                            .ifBlank { nestedComm?.optString("name")?.trim().orEmpty() }
                        if (cName.isNotEmpty() && commentator.isEmpty()) {
                            commentator = if (cName.startsWith("BLV", ignoreCase = true)) cName else "BLV $cName"
                        }
                        val rtmpHint = cObj.optString("backup_stream_url").trim()
                            .ifBlank { nestedComm?.optString("backup_stream_url")?.trim().orEmpty() }
                            .ifBlank { matchRtmpHint }
                        val hls = healKhoGaFootballStreamUrlPure(
                            cObj.optString("stream_url").ifBlank { nestedComm?.optString("stream_url").orEmpty() },
                            rtmpHint
                        )
                        if (hls.isNotEmpty()) allUrls.add(hls)
                    }
                }
                val pri = healKhoGaFootballStreamUrlPure(m.optString("primary_stream_url"), matchRtmpHint)
                val bak = healKhoGaFootballStreamUrlPure(m.optString("backup_stream_url"), matchRtmpHint)
                if (pri.isNotEmpty()) allUrls.add(pri)
                if (bak.isNotEmpty()) allUrls.add(bak)

                val directSingle = healKhoGaFootballStreamUrlPure(
                    m.optString("stream_url").ifBlank { m.optString("m3u8_url") },
                    matchRtmpHint
                )
                if (directSingle.isNotEmpty()) allUrls.add(directSingle)

                if (allUrls.isEmpty()) {
                    val links = m.optJSONArray("streams") ?: m.optJSONArray("play_urls") ?: m.optJSONArray("links")
                    if (links != null) {
                        for (k in 0 until links.length()) {
                            val lk = links.optJSONObject(k)
                            val rawCand = lk?.optString("url")?.ifBlank { lk.optString("m3u8") }?.trim()
                                ?: links.optString(k).trim()
                            val candidate = healKhoGaFootballStreamUrlPure(rawCand, matchRtmpHint)
                            if (candidate.isNotEmpty()) {
                                allUrls.add(candidate)
                                if (commentator.isBlank()) commentator = lk?.optString("commentator").orEmpty().trim()
                            }
                        }
                    }
                }
                val distinctUrls = allUrls.distinct()
                if (distinctUrls.isEmpty()) continue

                val tournament = m.optString("tournament_name").trim()
                    .ifBlank { m.optJSONObject("league")?.optString("name")?.trim().orEmpty() }
                    .ifBlank { m.optString("league_name", "Trực Tiếp Bóng Đá") }
                val rawTime = m.optString("start_time").ifBlank { m.optString("kickoff_time") }
                val hhmm = Regex("""(\d{2}:\d{2})""").find(rawTime)?.groupValues?.getOrNull(1).orEmpty()
                val badge = if (isLive) "🔴 ĐANG ĐÁ" else if (hhmm.isNotEmpty()) "⏰ $hhmm" else "⚽ TRỰC TIẾP"

                out.add(
                    LiveFootballEntry(
                        id = m.optString("id", "kg_$i"),
                        homeTeam = home,
                        awayTeam = away,
                        kickoffTime = hhmm,
                        tournament = tournament,
                        statusLabel = badge,
                        isLive = isLive,
                        commentator = commentator.ifBlank { "Kho Gà TV" },
                        streamUrl = distinctUrls.first(),
                        serverCount = distinctUrls.size,
                        backupUrls = distinctUrls.drop(1)
                    )
                )
                if (out.size >= 24) break
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * Phóng tiếp phim đang xem dở tại đúng giây (`positionMs`) trên Tivi DuyTV (hoặc fallback chiếu DLNA/Proxy :8899).
     */
    suspend fun resumeContinueWatchingOnTv(
        context: Context,
        entry: ContinueWatchingEntry
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ip = WirelessTvCastEngine.getActiveTargetIp(context)
        val tvName = WirelessTvCastEngine.getActiveTargetName(context)
        if (ip != WirelessTvCastEngine.LOCAL_HOST_IP) {
            val payload = JSONObject()
                .put("slug", entry.slug)
                .put("title", entry.title)
                .put("episode", entry.episode)
                .put("stream_url", entry.streamUrl)
                .put("poster_url", entry.posterUrl)
                .put("position_ms", entry.positionMs)
                .toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            try {
                val req = Request.Builder().url("http://$ip:8888/api/handoff_resume").post(payload).build()
                val ok = client.newCall(req).execute().use { it.isSuccessful }
                if (ok) {
                    return@withContext true to "▶️ Đang phát tiếp \"${entry.title}\" (${entry.resumeTimeBadge}) trên $tvName!"
                }
            } catch (_: Exception) {}
        }
        WirelessTvCastEngine.castVideoUrlToActiveTv(
            context = context,
            mediaUrl = entry.streamUrl,
            title = "${entry.title} (${entry.episode})",
            usePhoneProxy = true
        )
    }

    /**
     * Phát Trực Tiếp Đá Banh lên Tivi đích với cơ chế Tự Chữa Lành Origin + Tự Đổi Server Dự Phòng (#1 -> #2 -> VTV5 Thể Thao):
     * Đảm bảo bấm vào bất kỳ trận cầu nào trên Điện thoại hoặc trên Màn hình Tivi Phản Chiếu đều lên hình 100%!
     */
    suspend fun castFootballMatchWithFailover(
        context: Context,
        match: LiveFootballEntry,
        explicitTargetIp: String? = null,
        explicitTargetName: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val candidates = buildList {
            val primary = healKhoGaFootballStreamUrlPure(match.streamUrl)
            if (primary.isNotEmpty()) add(primary)
            match.backupUrls.forEach { b ->
                val healed = healKhoGaFootballStreamUrlPure(b)
                if (healed.isNotEmpty()) add(healed)
            }
            add(LIVE_SPORTS_TV_FALLBACK_HLS)
        }.distinct()

        val matchTitle = "⚽ ${match.homeTeam} vs ${match.awayTeam}"
        var lastMsg = "⚠️ Tạm chưa nối được luồng bóng đá"
        for ((idx, url) in candidates.withIndex()) {
            val isFallbackVtv5 = (url == LIVE_SPORTS_TV_FALLBACK_HLS && idx > 0)
            val ref = if (isFallbackVtv5) "" else "https://khoga1.live/"
            if (idx > 0 && !isFallbackVtv5 && !ZeroAppTvCasterEngine.probeUpstreamStreamHealthy(url, ref)) {
                continue
            }
            val title = if (isFallbackVtv5) "$matchTitle (Kênh Thể Thao VTV5 HD)" else matchTitle
            val (ok, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                context = context,
                mediaUrl = url,
                title = title,
                referer = ref,
                usePhoneProxy = true,
                isLiveStreamHint = true,
                explicitTargetIp = explicitTargetIp,
                explicitTargetName = explicitTargetName
            )
            lastMsg = msg
            if (ok) {
                val suffix = if (idx > 0 && !isFallbackVtv5) " (⚡ Server bóng đá #${idx + 1})" else ""
                return@withContext true to "$msg$suffix"
            }
        }
        false to lastMsg
    }
}
