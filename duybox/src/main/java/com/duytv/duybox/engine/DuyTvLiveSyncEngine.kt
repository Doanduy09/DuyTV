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

    private const val KHOGA_PRIMARY = "https://khoga1.live/api/matches/?has_commentator=true&page_size=24&ordering=smart"
    private const val KHOGA_MIRROR = "https://khoga.live/api/matches/?has_commentator=true&page_size=24&ordering=smart"

    private val client = OkHttpClient.Builder()
        .connectTimeout(2800, TimeUnit.MILLISECONDS)
        .readTimeout(3800, TimeUnit.MILLISECONDS)
        .callTimeout(5000, TimeUnit.MILLISECONDS)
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
        val streamUrl: String
    )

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
        for (apiUrl in listOf(KHOGA_PRIMARY, KHOGA_MIRROR)) {
            try {
                val req = Request.Builder()
                    .url(apiUrl)
                    .header("User-Agent", "Mozilla/5.0 (Linux; Android 14)")
                    .build()
                val list = client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) emptyList()
                    else parseKhoGaApiJson(res.body?.string().orEmpty())
                }
                if (list.isNotEmpty()) return list
            } catch (_: Exception) {}
        }
        return emptyList()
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
                val home = m.optJSONObject("home_team")?.optString("name")
                    ?.takeIf { it.isNotBlank() }
                    ?: m.optString("home_name", m.optString("home")).trim()
                val away = m.optJSONObject("away_team")?.optString("name")
                    ?.takeIf { it.isNotBlank() }
                    ?: m.optString("away_name", m.optString("away")).trim()
                if (home.isBlank() || away.isBlank()) continue

                val statusStr = m.optString("status").lowercase()
                if (statusStr == "finished" || statusStr == "ended") continue
                val isLive = statusStr == "live" || statusStr == "inplay" || m.optBoolean("is_live", false)

                var streamUrl = m.optString("stream_url").ifBlank { m.optString("m3u8_url") }.trim()
                var commentator = m.optString("commentator_name").trim()
                if (streamUrl.isEmpty()) {
                    val links = m.optJSONArray("streams") ?: m.optJSONArray("play_urls") ?: m.optJSONArray("links")
                    if (links != null) {
                        for (k in 0 until links.length()) {
                            val lk = links.optJSONObject(k)
                            val candidate = lk?.optString("url")?.ifBlank { lk.optString("m3u8") }?.trim()
                                ?: links.optString(k).trim()
                            if (candidate.startsWith("http", ignoreCase = true)) {
                                streamUrl = candidate
                                if (commentator.isBlank()) commentator = lk?.optString("commentator").orEmpty().trim()
                                break
                            }
                        }
                    }
                }
                if (!streamUrl.startsWith("http", ignoreCase = true)) continue

                val tournament = m.optJSONObject("league")?.optString("name")
                    ?.takeIf { it.isNotBlank() }
                    ?: m.optString("league_name", "Trực Tiếp Bóng Đá")
                val rawTime = m.optString("kickoff_time").ifBlank { m.optString("start_time") }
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
                        commentator = commentator,
                        streamUrl = streamUrl
                    )
                )
                if (out.size >= 14) break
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
}
