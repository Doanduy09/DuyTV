package com.duytv.duybox.engine

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Kho Phim Điện Ảnh Trực Tiếp Cho Mọi Điện Thoại & Máy Tính Bảng Android (DuyBox Ultra v4.6.0):
 * - Tích hợp trực tiếp Trang Phim Mặc Định (🔥 Mới cập nhật), 🎬 Phim Chiếu Rạp, 🎞️ Phim Lẻ, 📺 Phim Bộ, 🧒 Hoạt Hình + Tìm kiếm.
 * - Kết nối đa nguồn KKPhim (`phimapi.com`) + dự phòng NguonC (`phim.nguonc.com`), tự bóc luồng HLS `.m3u8` 1080p
 *   và chiếu thẳng không dây lên mọi Tivi / TV Box (kể cả Tivi Không Cài App qua Google Cast :8009 + Proxy :8899).
 * - Tải ảnh Poster `.webp/.jpg` gọn nhẹ bằng `OkHttp` + `BitmapFactory` (`inSampleSize = 2`) + `LruCache` (0 thư viện thừa!).
 */
object DuyBoxMovieCatalogEngine {
    private const val KKPHIM_BASE = "https://phimapi.com"
    private const val KKPHIM_IMG_CDN = "https://phimimg.com"
    private const val NGUONC_BASE = "https://phim.nguonc.com"
    private const val OPHIM_BASE = "https://ophim1.com"
    private const val UA = "Mozilla/5.0 (Linux; Android 14; DuyBoxUltra/4.6) AppleWebKit/537.36 Chrome/126.0.0.0 Safari/537.36"

    enum class MovieCategory(
        val label: String,
        val kkPath: String,
        val nguonCPath: String
    ) {
        DEFAULT_NEW("🔥 Mới cập nhật", "/danh-sach/phim-moi-cap-nhat-v3?page=1", "/api/films/phim-moi-cap-nhat?page=1"),
        THEATER("🎬 Phim Chiếu Rạp", "/v1/api/danh-sach/phim-chieu-rap?page=1&limit=24", "/api/films/danh-sach/phim-le?page=1"),
        SINGLE("🎞️ Phim Lẻ", "/v1/api/danh-sach/phim-le?page=1&limit=24", "/api/films/danh-sach/phim-le?page=1"),
        SERIES("📺 Phim Bộ", "/v1/api/danh-sach/phim-bo?page=1&limit=24", "/api/films/danh-sach/phim-bo?page=1"),
        ANIME("🧒 Hoạt Hình", "/v1/api/danh-sach/hoat-hinh?page=1&limit=24", "/api/films/the-loai/hoat-hinh?page=1")
    }

    data class MovieSummary(
        val slug: String,
        val title: String,
        val originTitle: String,
        val posterUrl: String,
        val thumbUrl: String,
        val year: Int,
        val quality: String,
        val lang: String,
        val episodeBadge: String,
        val isSeries: Boolean,
        val source: String = "KKPhim"
    ) {
        fun metaBadge(): String = buildList {
            if (quality.isNotBlank()) add(quality)
            if (lang.isNotBlank()) add(lang)
            if (year > 1900) add(year.toString())
        }.joinToString(" · ")
    }

    data class MovieEpisode(
        val name: String,
        val m3u8Url: String
    )

    data class MovieServer(
        val serverName: String,
        val episodes: List<MovieEpisode>
    )

    data class MovieDetail(
        val summary: MovieSummary,
        val description: String,
        val servers: List<MovieServer>,
        val actors: List<String> = emptyList(),
        val directors: List<String> = emptyList(),
        val country: String = ""
    ) {
        fun totalEpisodeCount(): Int = servers.maxOfOrNull { it.episodes.size } ?: 0
        fun firstPlayableEpisode(): Pair<String, MovieEpisode>? {
            val preferred = servers.sortedByDescending { s ->
                val lower = s.serverName.lowercase(Locale.ROOT)
                lower.contains("thuyết minh") || lower.contains("lồng tiếng") || lower.contains("vietsub")
            }
            for (srv in preferred) {
                val ep = srv.episodes.firstOrNull { it.m3u8Url.isNotBlank() }
                if (ep != null) return srv.serverName to ep
            }
            return null
        }
    }

    private val client = OkHttpClient.Builder()
        .dns(ZeroAppTvCasterEngine.smartPublicDns)
        .connectTimeout(4500, TimeUnit.MILLISECONDS)
        .readTimeout(6500, TimeUnit.MILLISECONDS)
        .callTimeout(8500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private data class CachedMovies(val tsMs: Long, val items: List<MovieSummary>)
    private val categoryCache = ConcurrentHashMap<String, CachedMovies>()
    private val activeMovieDetailByTvIp = ConcurrentHashMap<String, MovieDetail>()
    @Volatile private var latestGlobalMovieDetail: MovieDetail? = null

    fun rememberActiveMovieDetail(tvIp: String, detail: MovieDetail) {
        latestGlobalMovieDetail = detail
        val cleanIp = tvIp.trim()
        if (cleanIp.isNotEmpty()) activeMovieDetailByTvIp[cleanIp] = detail
    }

    fun getActiveMovieDetail(tvIp: String): MovieDetail? =
        activeMovieDetailByTvIp[tvIp.trim()] ?: latestGlobalMovieDetail
    // Giới hạn cứng 5MB RAM chuẩn RGB_565 (~140KB/poster) chống OOM trên máy Android RAM 3GB
    private val posterCache = object : LruCache<String, ImageBitmap>(5 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            val bytes = value.width * value.height * 2
            return (bytes / 1024).coerceAtLeast(1)
        }
    }

    internal fun normalizePosterUrl(raw: String, imageCdn: String = KKPHIM_IMG_CDN): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return ""
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        return "${imageCdn.trimEnd('/')}/${clean.trimStart('/')}"
    }

    fun matchMovieCategoryFromCommand(raw: String): MovieCategory? {
        val f = DuyAiBrainEngine.foldVietnamese(DuyAiBrainEngine.normalizePoliteTvCommand(raw))
        if (f.isEmpty()) return null
        return when {
            f.contains("chieu rap") || f.contains("phim rap") -> MovieCategory.THEATER
            f == "phim le" || f.endsWith(" phim le") -> MovieCategory.SINGLE
            f == "phim bo" || f.endsWith(" phim bo") || f.contains("phim bo moi") -> MovieCategory.SERIES
            f.contains("hoat hinh") || f.contains("anime") || f.contains("thieu nhi") -> MovieCategory.ANIME
            f in setOf("phim", "mo phim", "xem phim", "vao phim", "kho phim", "trang phim", "mo trang phim", "vao trang phim", "rap phim", "mo rap phim") ->
                MovieCategory.DEFAULT_NEW
            else -> null
        }
    }

    fun extractSpecificMovieQueryFromCommand(raw: String): String? {
        if (matchMovieCategoryFromCommand(raw) != null) return null
        val norm = DuyAiBrainEngine.normalizePoliteTvCommand(raw).trim()
        val f = DuyAiBrainEngine.foldVietnamese(norm)
        val prefixes = listOf("mo phim ", "xem phim ", "tim phim ", "phat phim ", "chieu phim ", "coi phim ")
        val hit = prefixes.firstOrNull { f.startsWith(it) } ?: return null
        val query = norm.drop(hit.length).trim()
        return query.takeIf { it.length >= 2 }
    }

    fun parseKkPhimListJson(jsonStr: String): List<MovieSummary> {
        if (jsonStr.isBlank()) return emptyList()
        return try {
            val root = JSONObject(jsonStr)
            val dataObj = root.optJSONObject("data")
            val imgCdn = dataObj?.optString("APP_DOMAIN_CDN_IMAGE")?.takeIf { it.isNotBlank() } ?: KKPHIM_IMG_CDN
            val items: JSONArray = dataObj?.optJSONArray("items")
                ?: root.optJSONArray("items")
                ?: return emptyList()
            val out = ArrayList<MovieSummary>(items.length())
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                val slug = obj.optString("slug", "").trim()
                val name = obj.optString("name", "").trim()
                if (slug.isEmpty() || name.isEmpty()) continue
                val epCur = obj.optString("episode_current", "").trim()
                if (epCur.equals("Trailer", ignoreCase = true)) continue
                val typeStr = obj.optString("type", "").lowercase(Locale.ROOT)
                val isSeries = typeStr == "series" || typeStr == "tvshows" ||
                    (epCur.contains("Tập", true) && !epCur.equals("Full", true))
                val poster = normalizePosterUrl(obj.optString("poster_url", ""), imgCdn)
                val thumb = normalizePosterUrl(obj.optString("thumb_url", ""), imgCdn)
                out.add(
                    MovieSummary(
                        slug = slug,
                        title = name,
                        originTitle = obj.optString("origin_name", "").trim(),
                        posterUrl = poster.ifBlank { thumb },
                        thumbUrl = thumb.ifBlank { poster },
                        year = obj.optInt("year", 0),
                        quality = obj.optString("quality", "FHD").trim(),
                        lang = obj.optString("lang", "Vietsub").trim(),
                        episodeBadge = epCur.ifBlank { if (isSeries) "Phim bộ" else "Full" },
                        isSeries = isSeries,
                        source = "KKPhim"
                    )
                )
            }
            out.distinctBy { it.slug }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseNguonCListJson(jsonStr: String): List<MovieSummary> {
        if (jsonStr.isBlank()) return emptyList()
        return try {
            val root = JSONObject(jsonStr)
            val items = root.optJSONArray("items") ?: return emptyList()
            val out = ArrayList<MovieSummary>(items.length())
            for (i in 0 until items.length()) {
                val obj = items.optJSONObject(i) ?: continue
                val slug = obj.optString("slug", "").trim()
                val name = obj.optString("name", "").trim()
                if (slug.isEmpty() || name.isEmpty()) continue
                val epCur = obj.optString("current_episode", "").trim()
                if (epCur.equals("Trailer", ignoreCase = true)) continue
                val totalEp = obj.optInt("total_episodes", 1)
                val isSeries = totalEp > 1 || epCur.contains("Tập", true)
                val thumb = obj.optString("thumb_url", "").trim()
                val poster = obj.optString("poster_url", "").trim()
                out.add(
                    MovieSummary(
                        slug = slug,
                        title = name,
                        originTitle = obj.optString("original_name", "").trim(),
                        posterUrl = thumb.ifBlank { poster },
                        thumbUrl = poster.ifBlank { thumb },
                        year = 2026,
                        quality = obj.optString("quality", "FHD").trim(),
                        lang = obj.optString("language", "Vietsub").trim(),
                        episodeBadge = epCur.ifBlank { "Full" },
                        isSeries = isSeries,
                        source = "NguonC"
                    )
                )
            }
            out.distinctBy { it.slug }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun parseKkPhimDetailJson(jsonStr: String): MovieDetail? {
        if (jsonStr.isBlank()) return null
        return try {
            val root = JSONObject(jsonStr)
            val m = root.optJSONObject("movie") ?: return null
            val slug = m.optString("slug", "").trim()
            val name = m.optString("name", "").trim()
            if (slug.isEmpty() || name.isEmpty()) return null
            val epsArr = root.optJSONArray("episodes") ?: JSONArray()
            val servers = mutableListOf<MovieServer>()
            for (s in 0 until epsArr.length()) {
                val sObj = epsArr.optJSONObject(s) ?: continue
                val sName = sObj.optString("server_name", "Server #${s + 1}").trim()
                val dataArr = sObj.optJSONArray("server_data") ?: continue
                val eps = mutableListOf<MovieEpisode>()
                for (e in 0 until dataArr.length()) {
                    val eObj = dataArr.optJSONObject(e) ?: continue
                    val link = eObj.optString("link_m3u8", "").trim()
                    if (link.startsWith("http", true) && link.contains(".m3u8", true)) {
                        val epName = eObj.optString("name", "Tập ${e + 1}").trim().ifBlank { "Tập ${e + 1}" }
                        eps.add(MovieEpisode(name = epName, m3u8Url = link))
                    }
                }
                if (eps.isNotEmpty()) {
                    servers.add(MovieServer(serverName = sName, episodes = eps))
                }
            }
            if (servers.isEmpty()) return null
            val typeStr = m.optString("type", "").lowercase(Locale.ROOT)
            val maxEps = servers.maxOf { it.episodes.size }
            val summary = MovieSummary(
                slug = slug,
                title = name,
                originTitle = m.optString("origin_name", "").trim(),
                posterUrl = normalizePosterUrl(m.optString("poster_url", "")),
                thumbUrl = normalizePosterUrl(m.optString("thumb_url", "")),
                year = m.optInt("year", 0),
                quality = m.optString("quality", "FHD"),
                lang = m.optString("lang", "Vietsub"),
                episodeBadge = m.optString("episode_current", if (maxEps > 1) "$maxEps tập" else "Full"),
                isSeries = typeStr == "series" || maxEps > 1,
                source = "KKPhim"
            )
            val cleanDesc = m.optString("content", "").replace(Regex("<[^>]*>"), "").trim()
            val actors = mutableListOf<String>()
            m.optJSONArray("actor")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i)?.trim()?.takeIf { it.isNotEmpty() && !it.equals("Đang cập nhật", true) }?.let { actors.add(it) }
                }
            }
            val directors = mutableListOf<String>()
            m.optJSONArray("director")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i)?.trim()?.takeIf { it.isNotEmpty() && !it.equals("Đang cập nhật", true) }?.let { directors.add(it) }
                }
            }
            val countryName = m.optJSONArray("country")?.optJSONObject(0)?.optString("name", "").orEmpty().trim()
            MovieDetail(
                summary = summary,
                description = cleanDesc,
                servers = servers,
                actors = actors,
                directors = directors,
                country = countryName
            )
        } catch (_: Exception) {
            null
        }
    }

    fun parseNguonCDetailJson(jsonStr: String): MovieDetail? {
        if (jsonStr.isBlank()) return null
        return try {
            val root = JSONObject(jsonStr)
            val m = root.optJSONObject("movie") ?: return null
            val slug = m.optString("slug", "").trim()
            val name = m.optString("name", "").trim()
            if (slug.isEmpty() || name.isEmpty()) return null
            val epsArr = m.optJSONArray("episodes") ?: JSONArray()
            val servers = mutableListOf<MovieServer>()
            for (s in 0 until epsArr.length()) {
                val sObj = epsArr.optJSONObject(s) ?: continue
                val sName = sObj.optString("server_name", "NguonC #${s + 1}").trim()
                val items = sObj.optJSONArray("items") ?: continue
                val eps = mutableListOf<MovieEpisode>()
                for (e in 0 until items.length()) {
                    val eObj = items.optJSONObject(e) ?: continue
                    val link = eObj.optString("m3u8", "").trim()
                    if (link.startsWith("http", true) && link.contains(".m3u8", true)) {
                        val epName = eObj.optString("name", "Tập ${e + 1}").trim().ifBlank { "Tập ${e + 1}" }
                        eps.add(MovieEpisode(name = epName, m3u8Url = link))
                    }
                }
                if (eps.isNotEmpty()) servers.add(MovieServer(sName, eps))
            }
            if (servers.isEmpty()) return null
            val maxEps = servers.maxOf { it.episodes.size }
            val summary = MovieSummary(
                slug = slug,
                title = name,
                originTitle = m.optString("original_name", "").trim(),
                posterUrl = m.optString("thumb_url", "").trim(),
                thumbUrl = m.optString("poster_url", "").trim(),
                year = 2026,
                quality = m.optString("quality", "FHD"),
                lang = m.optString("language", "Vietsub"),
                episodeBadge = m.optString("current_episode", "Full"),
                isSeries = maxEps > 1,
                source = "NguonC"
            )
            val cleanDesc = m.optString("description", "").replace(Regex("<[^>]*>"), "").trim()
            val casts = m.optString("casts", "").split(",").map { it.trim() }.filter { it.isNotEmpty() && !it.equals("Đang cập nhật", true) }
            val dirs = m.optString("director", "").split(",").map { it.trim() }.filter { it.isNotEmpty() && !it.equals("Đang cập nhật", true) }
            MovieDetail(
                summary = summary,
                description = cleanDesc,
                servers = servers,
                actors = casts,
                directors = dirs
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Lọc bỏ phân đoạn quảng cáo `#EXT-X-DISCONTINUITY` CHỈ TRÊN LUỒNG PHIM VOD (`#EXT-X-ENDLIST`):
     * Tuyệt đối KHÔNG chạm vào luồng Truyền hình trực tiếp (Live TV không có `#EXT-X-ENDLIST`).
     */
    internal fun stripVodHlsAdDiscontinuities(playlistBody: String, basePlaylistUrl: String = ""): String {
        if (!playlistBody.contains("#EXT-X-ENDLIST") || !playlistBody.contains("#EXT-X-DISCONTINUITY")) {
            return playlistBody
        }
        val baseUri = try { if (basePlaylistUrl.isNotBlank()) URI(basePlaylistUrl) else null } catch (_: Exception) { null }
        fun segmentDirKey(rawSeg: String): String {
            val resolved = try { baseUri?.resolve(rawSeg)?.toString() ?: rawSeg } catch (_: Exception) { rawSeg }
            return resolved.substringBefore("?").substringBeforeLast("/", "")
        }
        val adRegex = Regex("""(?:adjump|/ads/|quangcao|promo|bet88|casino|1xbet)""", RegexOption.IGNORE_CASE)

        val headerLines = mutableListOf<String>()
        val blocks = mutableListOf<MutableList<String>>()
        var currentBlock: MutableList<String>? = null
        var sawFirstSegmentOrDisc = false

        for (rawLine in playlistBody.lineSequence()) {
            val t = rawLine.trim()
            if (t == "#EXT-X-ENDLIST") continue
            if (t.startsWith("#EXT-X-DISCONTINUITY")) {
                sawFirstSegmentOrDisc = true
                currentBlock = mutableListOf<String>().also { blocks.add(it) }
                continue
            }
            if (!sawFirstSegmentOrDisc && t.startsWith("#") && !t.startsWith("#EXTINF")) {
                headerLines.add(rawLine)
            } else {
                sawFirstSegmentOrDisc = true
                if (currentBlock == null) {
                    currentBlock = mutableListOf<String>().also { blocks.add(it) }
                }
                currentBlock!!.add(rawLine)
            }
        }
        if (blocks.size <= 1) return playlistBody

        val dirCounts = HashMap<String, Int>()
        for (b in blocks) {
            for (l in b) {
                val t = l.trim()
                if (t.isNotEmpty() && !t.startsWith("#")) {
                    val dk = segmentDirKey(t)
                    dirCounts[dk] = (dirCounts[dk] ?: 0) + 1
                }
            }
        }
        val dominantDir = dirCounts.maxByOrNull { it.value }?.key.orEmpty()
        val totalSegs = dirCounts.values.sum().coerceAtLeast(1)
        val dominantShare = (dirCounts[dominantDir] ?: 0).toDouble() / totalSegs.toDouble()

        val keptBlocks = blocks.filter { b ->
            val segs = b.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            if (segs.isEmpty()) return@filter false
            val hasAdKeyword = segs.any { adRegex.containsMatchIn(it) }
            val isForeignShortIsland = dominantShare >= 0.65 && segs.size <= 20 &&
                segs.all { segmentDirKey(it) != dominantDir }
            !(hasAdKeyword || isForeignShortIsland)
        }
        if (keptBlocks.isEmpty()) return playlistBody

        val out = StringBuilder()
        headerLines.forEach { out.append(it).append('\n') }
        keptBlocks.forEachIndexed { idx, b ->
            if (idx > 0) out.append("#EXT-X-DISCONTINUITY\n")
            b.forEach { out.append(it).append('\n') }
        }
        out.append("#EXT-X-ENDLIST\n")
        return out.toString()
    }

    suspend fun fetchMoviesByCategory(category: MovieCategory, forceRefresh: Boolean = false): List<MovieSummary> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val cached = categoryCache[category.name]
            if (!forceRefresh && cached != null && now - cached.tsMs < 10 * 60_000L && cached.items.isNotEmpty()) {
                return@withContext cached.items
            }
            val kk = fetchRaw("$KKPHIM_BASE${category.kkPath}")?.let { parseKkPhimListJson(it) }.orEmpty()
            val list = when {
                kk.isNotEmpty() -> kk
                else -> {
                    val ng = fetchRaw("$NGUONC_BASE${category.nguonCPath}")?.let { parseNguonCListJson(it) }.orEmpty()
                    if (ng.isNotEmpty()) ng
                    else fetchRaw("$OPHIM_BASE/danh-sach/phim-moi-cap-nhat?page=1")?.let { parseKkPhimListJson(it) }.orEmpty()
                }
            }
            if (list.isNotEmpty()) {
                categoryCache[category.name] = CachedMovies(now, list)
            }
            list
        }

    suspend fun searchMovies(keyword: String): List<MovieSummary> = withContext(Dispatchers.IO) {
        val q = keyword.trim()
        if (q.isEmpty()) return@withContext fetchMoviesByCategory(MovieCategory.DEFAULT_NEW)
        val enc = URLEncoder.encode(q, "UTF-8")
        val kk = fetchRaw("$KKPHIM_BASE/v1/api/tim-kiem?keyword=$enc&limit=24")
            ?.let { parseKkPhimListJson(it) }.orEmpty()
        if (kk.isNotEmpty()) return@withContext kk
        fetchRaw("$NGUONC_BASE/api/films/search?keyword=$enc")
            ?.let { parseNguonCListJson(it) }.orEmpty()
    }

    suspend fun fetchMovieDetail(slug: String, preferredSource: String = "KKPhim", targetTvIp: String = ""): MovieDetail? =
        withContext(Dispatchers.IO) {
            val clean = slug.trim()
            if (clean.isEmpty()) return@withContext null
            val resolved = if (preferredSource == "NguonC") {
                fetchRaw("$NGUONC_BASE/api/film/$clean")?.let { parseNguonCDetailJson(it) }
                    ?: fetchRaw("$KKPHIM_BASE/phim/$clean")?.let { parseKkPhimDetailJson(it) }
            } else {
                fetchRaw("$KKPHIM_BASE/phim/$clean")?.let { parseKkPhimDetailJson(it) }
                    ?: fetchRaw("$NGUONC_BASE/api/film/$clean")?.let { parseNguonCDetailJson(it) }
            }
            if (resolved != null) rememberActiveMovieDetail(targetTvIp, resolved)
            resolved
        }

    fun peekCachedPosterAndroidBitmap(url: String): android.graphics.Bitmap? {
        val clean = url.trim()
        if (clean.isEmpty()) return null
        val img = synchronized(posterCache) { posterCache.get(clean) } ?: return null
        return try { img.asAndroidBitmap() } catch (_: Exception) { null }
    }

    suspend fun loadPosterBitmap(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        val clean = url.trim()
        if (!clean.startsWith("http", true)) return@withContext null
        synchronized(posterCache) { posterCache.get(clean) }?.let { return@withContext it }
        try {
            val req = Request.Builder().url(clean).header("User-Agent", UA).get().build()
            val bytes = client.newCall(req).execute().use { res ->
                if (res.isSuccessful) res.body?.bytes() else null
            } ?: return@withContext null
            if (bytes.isEmpty() || bytes.size > 4 * 1024 * 1024) return@withContext null
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            var sample = 1
            while (boundsOpts.outWidth / sample > 340 || boundsOpts.outHeight / sample > 480) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample.coerceAtLeast(1)
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
                ?: BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            if (bmp != null) {
                synchronized(posterCache) { posterCache.put(clean, bmp) }
            }
            bmp
        } catch (_: Exception) {
            null
        }
    }

    suspend fun preloadTopPostersForTv(movies: List<MovieSummary>, limit: Int = 8) = withContext(Dispatchers.IO) {
        coroutineScope {
            movies.take(limit)
                .filter { it.posterUrl.startsWith("http", true) }
                .map { m -> async { loadPosterBitmap(m.posterUrl) } }
                .awaitAll()
        }
    }

    private fun fetchRaw(url: String): String? {
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) null
                else res.body?.string()?.takeIf { body ->
                    !ZeroAppTvCasterEngine.isIspHtmlBlockPageResponse(res.header("Content-Type"), body)
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
