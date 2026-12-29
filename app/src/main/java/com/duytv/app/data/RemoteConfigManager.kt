package com.duytv.app.data

import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object RemoteConfigManager {
    private const val REMOTE_CONFIG_URL = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/sources.json"
    private const val REMOTE_CONFIG_CDN_FALLBACK = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/sources.json"
    private const val RAW_DOT_CONFIG_URL = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/.config"
    private const val RAW_DOT_CONFIG_CDN_FALLBACK = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/.config"
    const val DUYTV_CLEAN_TV_M3U_CDN_FALLBACK = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/tv_channels_clean.m3u"
    private const val KEY_LAST_VALID_REMOTE_CONFIG_JSON = "last_valid_remote_config_json_v2"
    private const val OWNED_RAW_PREFIX = "https://raw.githubusercontent.com/Doanduy09/DuyTV/"

    private val httpClient: OkHttpClient by lazy {
        com.duytv.app.util.SharedHttpClients.newClientBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val gson = Gson()
    private val fetchMutex = Mutex()

    @Volatile
    private var currentConfig = RemoteConfig()

    @Volatile
    private var lastRemoteFetchMs: Long = 0L

    @Volatile
    private var hasValidJsonSnapshot: Boolean = false

    @Volatile
    private var appPrefs: android.content.SharedPreferences? = null

    internal fun appendCacheBustForOwnedRawUrl(url: String, bucket: Long = System.currentTimeMillis() / 60_000L): String {
        if (!url.startsWith(OWNED_RAW_PREFIX, ignoreCase = true)) return url
        val sep = if (url.contains('?')) '&' else '?'
        return "${url}${sep}cb=$bucket"
    }

    internal fun shouldAcceptIncomingConfig(currentGen: Long, incomingGen: Long): Boolean =
        !(currentGen > 0L && incomingGen < currentGen)

    internal fun normalizeKkphimBase(raw: String): String =
        raw.trim().trimEnd('/').removeSuffix("/v1/api").trimEnd('/')

    internal fun normalizeVsmovBase(raw: String): String {
        val clean = raw.trim().trimEnd('/')
        if (clean.isBlank()) return "https://vsmov.com/api"
        return if (clean.lowercase().endsWith("/api")) clean else "$clean/api"
    }

    internal fun deriveNguonCOrigin(raw: String): String {
        val clean = raw.trim().trimEnd('/')
        if (clean.isBlank()) return "https://phim.nguonc.com"
        return try {
            val u = java.net.URI(clean)
            if (!u.scheme.isNullOrBlank() && !u.host.isNullOrBlank()) {
                val portPart = if (u.port > 0) ":${u.port}" else ""
                "${u.scheme}://${u.host}$portPart"
            } else {
                clean.removeSuffix("/api/films").removeSuffix("/api/film").removeSuffix("/api").trimEnd('/')
            }
        } catch (_: Exception) {
            clean.removeSuffix("/api/films").removeSuffix("/api/film").removeSuffix("/api").trimEnd('/')
        }.ifBlank { "https://phim.nguonc.com" }
    }

    internal fun normalizeNguonCFilmBase(raw: String): String =
        "${deriveNguonCOrigin(raw)}/api/film"

    suspend fun refreshIfStale(maxAgeMs: Long = 5 * 60_000L): RemoteConfig {
        val now = System.currentTimeMillis()
        if (lastRemoteFetchMs > 0L && (now - lastRemoteFetchMs) < maxAgeMs) {
            return currentConfig
        }
        return fetchRemoteConfig()
    }

    const val DEFAULT_SPORTS_M3U = ""
    const val KHOGA_LIVE_API_PRIMARY = "https://khoga1.live/api/matches/?has_commentator=true&page_size=50&ordering=smart"
    const val KHOGA_LIVE_API_MIRROR = "https://khoga.live/api/matches/?has_commentator=true&page_size=50&ordering=smart"
    const val KHOGA_ALL_LIVE_API = "https://khoga1.live/api/matches/?status=live&page_size=40"
    const val DUYTV_CLEAN_TV_M3U = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/tv_channels_clean.m3u"
    const val COOCAA_SPORTS_M3U = "https://raw.githubusercontent.com/KevinNitroG/Entertainment/m3u/playlists/coocaa.m3u"
    const val DEFAULT_TV_M3U = "https://raw.githubusercontent.com/khanh71/All-In-One-IPTV/main/http-iptv.m3u"
    const val GIANGNAM_IPTV_M3U = "https://raw.githubusercontent.com/giangnam0201/All-In-One-IPTV/main/channels.m3u"
    const val IPTV_ORG_VN_M3U = "https://iptv-org.github.io/iptv/countries/vn.m3u"
    const val IPTV_ORG_SPORTS_M3U = "https://iptv-org.github.io/iptv/categories/sports.m3u"
    private const val KEY_CUSTOM_SPORTS_LIST = "custom_sports_sources_v1"

    @Volatile
    private var customSportsSources: List<String> = emptyList()

    @Volatile
    private var remoteIptvUrl: String? = null

    fun getA3IptvUrl(): String {
        val fromDotConfig = remoteIptvUrl?.trim().orEmpty()
        if (fromDotConfig.isNotBlank()) return fromDotConfig
        val iptvCfg = currentConfig.sources.iptv
        return if (iptvCfg != null && iptvCfg.enabled) iptvCfg.url?.trim().orEmpty() else ""
    }

    @Volatile
    private var localOverrides: Map<String, String> = emptyMap()

    @Suppress("USELESS_ELVIS")
    private fun normalizeRemoteConfig(raw: RemoteConfig?): RemoteConfig? {
        if (raw == null) return null
        val def = RemoteConfig()
        val defSrc = def.sources
        val src = raw.sources ?: defSrc
        fun safeProvider(p: SourceConfig?, d: SourceConfig): SourceConfig {
            if (p == null) return d
            @Suppress("UNCHECKED_CAST")
            val cleanMirrors = (p.mirrors as List<String?>?)
                ?.filterNotNull()
                ?.map { it.trim() }
                ?.filter { it.isNotBlank() }
            return p.copy(
                apiBase = (p.apiBase as String?)?.trim().orEmpty().ifBlank { d.apiBase },
                imageCdn = p.imageCdn?.trim()?.takeIf { it.isNotBlank() } ?: d.imageCdn,
                mirrors = cleanMirrors
            )
        }
        val safeSports = raw.sportsSources.orEmpty().filterNotNull().filter {
            !(it.url as String?).isNullOrBlank() && !(it.type as String?).isNullOrBlank()
        }
        val safeDeadStreams = raw.deadStreams.orEmpty().filterNotNull().filter {
            !(it.url as String?).isNullOrBlank()
        }
        return raw.copy(
            deadStreams = safeDeadStreams,
            primaryDomain = (raw.primaryDomain as String?)?.trim().orEmpty().ifBlank { def.primaryDomain },
            imageCdn = (raw.imageCdn as String?)?.trim().orEmpty().ifBlank { def.imageCdn },
            sources = SourcesContainer(
                kkphim = safeProvider(src.kkphim, defSrc.kkphim),
                vsmov = safeProvider(src.vsmov, defSrc.vsmov),
                ophim = safeProvider(src.ophim, defSrc.ophim),
                nguonc = safeProvider(src.nguonc, defSrc.nguonc),
                cobephim = safeProvider(src.cobephim, defSrc.cobephim),
                torrent4k = safeProvider(src.torrent4k, defSrc.torrent4k),
                iptv = src.iptv ?: defSrc.iptv
            ),
            sportsSources = safeSports
        )
    }

    private fun applyLocalOverrides(cfg: RemoteConfig): RemoteConfig {
        val ov = localOverrides
        if (ov.isEmpty()) return cfg
        var s = cfg.sources
        ov["ophim_url"]?.let { s = s.copy(ophim = s.ophim.copy(apiBase = it)) }
        ov["kkphim_url"]?.let { s = s.copy(kkphim = s.kkphim.copy(apiBase = it)) }
        ov["nguonc_url"]?.let { s = s.copy(nguonc = s.nguonc.copy(apiBase = it)) }
        ov["cobe_url"]?.let { s = s.copy(cobephim = s.cobephim.copy(apiBase = it)) }
        return cfg.copy(sources = s)
    }

    internal fun parseRemoteConfigJson(json: String): RemoteConfig? {
        return try {
            normalizeRemoteConfig(gson.fromJson(json, RemoteConfig::class.java))
        } catch (_: Exception) {
            null
        }
    }

    internal fun applyParsedConfigForTests(cfg: RemoteConfig, overrides: Map<String, String> = emptyMap()) {
        val normalized = normalizeRemoteConfig(cfg) ?: RemoteConfig()
        synchronized(this) {
            localOverrides = overrides
            if (shouldAcceptIncomingConfig(currentConfig.generation, normalized.generation)) {
                currentConfig = applyLocalOverrides(normalized)
                hasValidJsonSnapshot = true
                DeadLinkManager.syncRemoteDeadStreams(normalized.generation, normalized.deadStreams.orEmpty())
            }
        }
    }

    internal fun resetForTests() {
        synchronized(this) {
            currentConfig = RemoteConfig()
            localOverrides = emptyMap()
            hasValidJsonSnapshot = false
            lastRemoteFetchMs = 0L
            remoteIptvUrl = null
        }
    }

    internal fun applyDotConfigTextIfAllowed(text: String): Boolean {
        if (hasValidJsonSnapshot) return false
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() && !it.startsWith("#") }
        synchronized(this@RemoteConfigManager) {
            if (hasValidJsonSnapshot) return false
            for (line in lines) {
                var clean = line
                if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
                    clean = "https://$clean"
                }
                if (clean.endsWith("/")) clean = clean.dropLast(1)
                val lower = clean.lowercase()

                when {
                    lower.contains("vsmov") -> {
                        val vsmovApi = normalizeVsmovBase(clean)
                        currentConfig = currentConfig.copy(
                            sources = currentConfig.sources.copy(
                                vsmov = currentConfig.sources.vsmov.copy(apiBase = vsmovApi, enabled = true)
                            )
                        )
                    }
                    lower.contains("ophim") -> {
                        currentConfig = currentConfig.copy(
                            sources = currentConfig.sources.copy(
                                ophim = currentConfig.sources.ophim.copy(apiBase = clean)
                            )
                        )
                    }
                    lower.contains("phimapi") -> {
                        val kkBase = normalizeKkphimBase(clean)
                        currentConfig = currentConfig.copy(
                            primaryDomain = kkBase,
                            sources = currentConfig.sources.copy(
                                kkphim = currentConfig.sources.kkphim.copy(apiBase = kkBase)
                            )
                        )
                    }
                    lower.contains("nguonc") || lower.contains("phim.nguon") -> {
                        currentConfig = currentConfig.copy(
                            sources = currentConfig.sources.copy(
                                nguonc = currentConfig.sources.nguonc.copy(apiBase = normalizeNguonCFilmBase(clean))
                            )
                        )
                    }
                    lower.contains("cobe") -> {
                        currentConfig = currentConfig.copy(
                            sources = currentConfig.sources.copy(
                                cobephim = currentConfig.sources.cobephim.copy(apiBase = clean)
                            )
                        )
                    }
                    lower.contains("a3iptv") || (lower.contains(".m3u") && !lower.contains("coban") && !lower.contains("coocaa")) -> {
                        remoteIptvUrl = clean
                    }
                }
            }
            currentConfig = applyLocalOverrides(currentConfig)
        }
        return true
    }

    suspend fun fetchRemoteConfig(forceCacheBust: Boolean = false): RemoteConfig = withContext(Dispatchers.IO) {
        fetchMutex.withLock {
            // 1. Nạp cấu hình JSON đầy đủ từ GitHub (có fallback sang jsDelivr CDN khi ISP VN bóp raw.githubusercontent.com)
            var jsonLoadedThisCall = false
            for (cfgUrl in listOf(REMOTE_CONFIG_URL, REMOTE_CONFIG_CDN_FALLBACK)) {
                val targetUrl = if (forceCacheBust) appendCacheBustForOwnedRawUrl(cfgUrl) else cfgUrl
                try {
                    val request = Request.Builder()
                        .url(targetUrl)
                        .header("User-Agent", "DuyTV-AndroidTV/2.16.60")
                        .header("Cache-Control", "no-cache")
                        .build()

                    val loaded = httpClient.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            val json = response.body?.string()
                            val parsed = json?.let { parseRemoteConfigJson(it) }
                            if (parsed != null) {
                                val accepted = synchronized(this@RemoteConfigManager) {
                                    if (!shouldAcceptIncomingConfig(currentConfig.generation, parsed.generation)) {
                                        false
                                    } else {
                                        currentConfig = applyLocalOverrides(parsed)
                                        hasValidJsonSnapshot = true
                                        lastRemoteFetchMs = System.currentTimeMillis()
                                        true
                                    }
                                }
                                if (accepted) {
                                    DeadLinkManager.syncRemoteDeadStreams(parsed.generation, parsed.deadStreams.orEmpty())
                                    try {
                                        appPrefs?.edit()?.putString(KEY_LAST_VALID_REMOTE_CONFIG_JSON, json)?.apply()
                                    } catch (_: Exception) {}
                                }
                                accepted
                            } else false
                        } else false
                    }
                    if (loaded) {
                        jsonLoadedThisCall = true
                        break
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }

            // 2. Chỉ dùng .config làm fallback khi chưa có JSON hợp lệ nào (tránh .config ghi đè sources.json)
            if (!jsonLoadedThisCall && !hasValidJsonSnapshot) {
                for (dotUrl in listOf(RAW_DOT_CONFIG_URL, RAW_DOT_CONFIG_CDN_FALLBACK)) {
                    val targetDotUrl = if (forceCacheBust) appendCacheBustForOwnedRawUrl(dotUrl) else dotUrl
                    try {
                        val req = Request.Builder()
                            .url(targetDotUrl)
                            .header("User-Agent", "DuyTV-AndroidTV/2.16.60")
                            .header("Cache-Control", "no-cache")
                            .build()
                        val ok = httpClient.newCall(req).execute().use { res ->
                            if (res.isSuccessful) {
                                applyDotConfigTextIfAllowed(res.body?.string() ?: "")
                            } else false
                        }
                        if (ok) break
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                    }
                }
            }

            currentConfig
        }
    }

    fun getBaseUrl(): String {
        val kk = currentConfig.sources.kkphim.apiBase
        if (kk.isNotBlank() && !kk.contains("mephim") && !kk.contains("rapphim")) {
            return kk
        }
        val pri = currentConfig.primaryDomain
        if (pri.isNotBlank() && !pri.contains("mephim") && !pri.contains("rapphim")) {
            return pri
        }
        return "https://phimapi.com"
    }

    fun getOphimBaseUrl(): String {
        val op = currentConfig.sources.ophim.apiBase
        if (op.isNotBlank() && !op.contains("mephim") && !op.contains("rapphim")) {
            return op
        }
        return "https://ophim.cc"
    }

    fun getNguonCBaseUrl(): String = currentConfig.sources.nguonc.apiBase.ifBlank { "https://phim.nguonc.com/api/film" }
    fun getCoBePhimBaseUrl(): String = currentConfig.sources.cobephim.apiBase.ifBlank { "https://cobephim.help" }
    fun getCoBePhimBackendUrl(): String =
        currentConfig.sources.cobephim.apiBackend?.takeIf { it.isNotBlank() }?.trimEnd('/')
            ?: "https://egluy2hhb21vaw5ndw9pbmhl.darkbytes.xyz"
    fun getVsmovBaseUrl(): String =
        currentConfig.sources.vsmov.apiBase.ifBlank { "https://vsmov.com/api" }.trimEnd('/')
    fun getCleanTvM3uUrl(): String =
        currentConfig.tvChannelsCleanUrl?.trim()
            ?.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
            ?: DUYTV_CLEAN_TV_M3U

    /**
     * Lấy danh sách API Bóng đá JSON sống động do GitHub Auto-Pilot cập nhật hàng ngày trong config/sources.json.
     * Tự động loại bỏ link chết và ưu tiên link mới sống, fallback mặc định nếu offline.
     */
    fun getSportsJsonEndpoints(): List<String> {
        val remote = currentConfig.sportsSources.orEmpty()
            .filter { it.type.equals("json", ignoreCase = true) && it.url.startsWith("http", ignoreCase = true) }
            .map { it.url.trim() }
            .distinct()
        return remote.ifEmpty {
            listOf(KHOGA_LIVE_API_PRIMARY, KHOGA_ALL_LIVE_API, KHOGA_LIVE_API_MIRROR)
        }
    }

    /**
     * Lấy danh sách nguồn M3U Bóng đá & Thể thao động do GitHub Auto-Pilot cập nhật hàng ngày.
     */
    fun getSportsM3uEndpoints(): List<String> {
        val remote = currentConfig.sportsSources.orEmpty()
            .filter { it.type.equals("m3u", ignoreCase = true) && it.url.startsWith("http", ignoreCase = true) }
            .map { it.url.trim() }
            .distinct()
        return remote.ifEmpty {
            listOf(COOCAA_SPORTS_M3U, GIANGNAM_IPTV_M3U, IPTV_ORG_SPORTS_M3U)
        }
    }
    fun getExpectedPlaylistSha256(): String? =
        currentConfig.playlistSha256?.trim()?.lowercase()?.takeIf { it.length == 64 }

    fun getCurrentGeneration(): Long = currentConfig.generation

    @Suppress("UNCHECKED_CAST")
    private fun safeMirrors(list: List<String>?): List<String> =
        (list as List<String?>?)?.filterNotNull()?.map { it.trim() }?.filter { it.isNotBlank() }.orEmpty()

    fun getYtsMirrors(): List<String> =
        safeMirrors(currentConfig.sources.torrent4k.mirrors).filter { it.startsWith("http") }.takeIf { it.isNotEmpty() }
            ?: listOf("https://movies-api.accel.li", "https://yts.lt", "https://yts.bz", "https://yts.gg")

    fun getKkphimMirrors(): List<String> {
        if (!isSourceEnabled("kkphim")) return emptyList()
        return buildList {
            localOverrides["kkphim_url"]?.let { add(it) }
            add(currentConfig.sources.kkphim.apiBase)
            addAll(safeMirrors(currentConfig.sources.kkphim.mirrors))
            add("https://phimapi.com")
        }.filter { it.startsWith("http", ignoreCase = true) && !it.contains("mephim", true) && !it.contains("rapphim", true) }
            .map { normalizeKkphimBase(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(3)
    }

    fun getVsmovMirrors(): List<String> {
        if (!isSourceEnabled("vsmov")) return emptyList()
        return buildList {
            add(currentConfig.sources.vsmov.apiBase)
            addAll(safeMirrors(currentConfig.sources.vsmov.mirrors))
            add("https://vsmov.com/api")
        }.filter { it.startsWith("http", ignoreCase = true) }
            .map { normalizeVsmovBase(it) }
            .distinct()
            .take(3)
    }

    fun getNguonCOrigins(): List<String> {
        if (!isSourceEnabled("nguonc")) return emptyList()
        return buildList {
            localOverrides["nguonc_url"]?.let { add(it) }
            add(currentConfig.sources.nguonc.apiBase)
            addAll(safeMirrors(currentConfig.sources.nguonc.mirrors))
            add("https://phim.nguonc.com/api/film")
        }.filter { it.startsWith("http", ignoreCase = true) }
            .map { deriveNguonCOrigin(it) }
            .distinct()
            .take(3)
    }

    fun getCoBeFrontendMirrors(): List<String> {
        if (!isSourceEnabled("cobephim")) return emptyList()
        return buildList {
            localOverrides["cobe_url"]?.let { add(it) }
            add(currentConfig.sources.cobephim.apiBase)
            addAll(safeMirrors(currentConfig.sources.cobephim.mirrors))
            add("https://cobephim.help")
        }.filter { it.startsWith("http", ignoreCase = true) }
            .map { it.trim().trimEnd('/') }
            .distinct()
            .take(3)
    }
    fun isSourceEnabled(key: String): Boolean = when (key) {
        "kkphim" -> currentConfig.sources.kkphim.enabled
        "vsmov" -> currentConfig.sources.vsmov.enabled
        "ophim" -> currentConfig.sources.ophim.enabled
        "nguonc" -> currentConfig.sources.nguonc.enabled
        "cobephim" -> currentConfig.sources.cobephim.enabled
        "torrent4k" -> currentConfig.sources.torrent4k.enabled
        "iptv" -> currentConfig.sources.iptv?.enabled ?: true
        else -> true
    }

    fun getSavedCustomSources(context: android.content.Context): Map<String, String> {
        val prefs = context.getSharedPreferences("duytv_sources", android.content.Context.MODE_PRIVATE)
        return mapOf(
            "Nguồn Chính (KKPhim)" to (prefs.getString("kkphim_url", null) ?: currentConfig.sources.kkphim.apiBase.ifBlank { currentConfig.primaryDomain }),
            "Nguồn OPhim" to (prefs.getString("ophim_url", null) ?: currentConfig.sources.ophim.apiBase.ifBlank { "https://ophim.cc" }),
            "Nguồn NguonC" to (prefs.getString("nguonc_url", null) ?: currentConfig.sources.nguonc.apiBase.ifBlank { "https://phim.nguonc.com/api/film" }),
            "Nguồn CoBePhim" to (prefs.getString("cobe_url", null) ?: currentConfig.sources.cobephim.apiBase.ifBlank { "https://cobephim.help" })
        )
    }

    @Synchronized
    fun loadLocalCustomSources(context: android.content.Context) {
        val prefs = context.applicationContext.getSharedPreferences("duytv_sources", android.content.Context.MODE_PRIVATE)
        appPrefs = prefs
        if (!hasValidJsonSnapshot) {
            val savedConfigJson = prefs.getString(KEY_LAST_VALID_REMOTE_CONFIG_JSON, null)
            val parsed = savedConfigJson?.let { parseRemoteConfigJson(it) }
            if (parsed != null && shouldAcceptIncomingConfig(currentConfig.generation, parsed.generation)) {
                currentConfig = parsed
                hasValidJsonSnapshot = true
                DeadLinkManager.syncRemoteDeadStreams(parsed.generation, parsed.deadStreams.orEmpty())
            }
        }
        val customOphim = prefs.getString("ophim_url", null)
        val customKkphim = prefs.getString("kkphim_url", null)
        val customNguonC = prefs.getString("nguonc_url", null)
        val customCoBe = prefs.getString("cobe_url", null)
        val savedSportsJson = prefs.getString(KEY_CUSTOM_SPORTS_LIST, null)
        if (!savedSportsJson.isNullOrBlank()) {
            try {
                val arr = gson.fromJson(savedSportsJson, Array<String>::class.java)
                if (arr != null) {
                    customSportsSources = arr.filter { it.isNotBlank() }.distinct()
                }
            } catch (_: Exception) {}
        }

        val overrides = linkedMapOf<String, String>()
        if (!customOphim.isNullOrBlank() && !customOphim.contains("rapphim") && !customOphim.contains("mephim")) {
            overrides["ophim_url"] = customOphim
        }
        if (!customKkphim.isNullOrBlank() && !customKkphim.contains("rapphim") && !customKkphim.contains("mephim")) {
            overrides["kkphim_url"] = customKkphim
        }
        if (!customNguonC.isNullOrBlank()) overrides["nguonc_url"] = customNguonC
        if (!customCoBe.isNullOrBlank()) overrides["cobe_url"] = customCoBe
        localOverrides = overrides
        currentConfig = applyLocalOverrides(currentConfig)
    }

    @Synchronized
    fun saveCustomSource(context: android.content.Context, inputUrl: String): String {
        var clean = inputUrl.trim()
        if (clean.isBlank()) return "Vui lòng nhập đường dẫn hợp lệ"
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            clean = "https://$clean"
        }
        if (clean.endsWith("/")) clean = clean.dropLast(1)
        val lower = clean.lowercase()

        val prefs = context.applicationContext.getSharedPreferences("duytv_sources", android.content.Context.MODE_PRIVATE).edit()
        val detectedName: String
        val nextOverrides = localOverrides.toMutableMap()

        when {
            lower.contains("ophim") -> {
                prefs.putString("ophim_url", clean).apply()
                nextOverrides["ophim_url"] = clean
                currentConfig = currentConfig.copy(sources = currentConfig.sources.copy(ophim = currentConfig.sources.ophim.copy(apiBase = clean)))
                detectedName = "OPhim ($clean)"
            }
            lower.contains("phimapi") -> {
                prefs.putString("kkphim_url", clean).apply()
                nextOverrides["kkphim_url"] = clean
                currentConfig = currentConfig.copy(primaryDomain = clean, sources = currentConfig.sources.copy(kkphim = currentConfig.sources.kkphim.copy(apiBase = clean)))
                detectedName = "KKPhim ($clean)"
            }
            lower.contains("nguon") -> {
                prefs.putString("nguonc_url", clean).apply()
                nextOverrides["nguonc_url"] = clean
                currentConfig = currentConfig.copy(sources = currentConfig.sources.copy(nguonc = currentConfig.sources.nguonc.copy(apiBase = clean)))
                detectedName = "NguonC ($clean)"
            }
            lower.contains("cobe") -> {
                prefs.putString("cobe_url", clean).apply()
                nextOverrides["cobe_url"] = clean
                currentConfig = currentConfig.copy(sources = currentConfig.sources.copy(cobephim = currentConfig.sources.cobephim.copy(apiBase = clean)))
                detectedName = "CoBePhim ($clean)"
            }
            else -> {
                if (!lower.contains("mephim") && !lower.contains("rapphim")) {
                    prefs.putString("kkphim_url", clean).apply()
                    nextOverrides["kkphim_url"] = clean
                    currentConfig = currentConfig.copy(primaryDomain = clean, sources = currentConfig.sources.copy(kkphim = currentConfig.sources.kkphim.copy(apiBase = clean)))
                    detectedName = "Nguồn tùy chỉnh ($clean)"
                } else {
                    detectedName = "Link web xem phim (App giữ API chuẩn để không lỗi tải phim)"
                }
            }
        }
        localOverrides = nextOverrides
        return detectedName
    }

    @Synchronized
    fun resetToDefaults(context: android.content.Context) {
        val prefs = context.applicationContext.getSharedPreferences("duytv_sources", android.content.Context.MODE_PRIVATE)
        prefs.edit()
            .remove("ophim_url")
            .remove("kkphim_url")
            .remove("nguonc_url")
            .remove("cobe_url")
            .apply()
        localOverrides = emptyMap()
        currentConfig = RemoteConfig()
    }

    fun getCustomSportsSources(context: android.content.Context? = null): List<String> {
        if (customSportsSources.isEmpty() && context != null) {
            val prefs = context.getSharedPreferences("duytv_sources", android.content.Context.MODE_PRIVATE)
            val savedJson = prefs.getString(KEY_CUSTOM_SPORTS_LIST, null)
            if (!savedJson.isNullOrBlank()) {
                try {
                    val arr = gson.fromJson(savedJson, Array<String>::class.java)
                    if (arr != null) {
                        customSportsSources = arr.filter { it.isNotBlank() }.distinct()
                    }
                } catch (_: Exception) {}
            }
        }
        return customSportsSources
    }

    fun getSavedSportsSourcesDisplay(context: android.content.Context): List<Pair<String, String>> {
        val baseList = listOf(
            "⚽ Kho Gà & Xôi Chè Live API (Chính - Đa Luồng)" to KHOGA_LIVE_API_PRIMARY,
            "⚽ Kho Gà Mirror API (Dự Phòng #1)" to KHOGA_LIVE_API_MIRROR,
            "⚡ CooCaa Bóng Đá Việt & ON Sports (Dự Phòng #2)" to COOCAA_SPORTS_M3U,
            "📺 GiangNam All-In-One IPTV (Kênh & Thể Thao)" to GIANGNAM_IPTV_M3U,
            "📺 All-In-One IPTV (Truyền Hình & Thể Thao)" to DEFAULT_TV_M3U,
            "📋 Kho Gà M3U Paste (Dự Phòng #3)" to DEFAULT_SPORTS_M3U
        ).filter { it.second.isNotBlank() }.toMutableList()
        val customs = getCustomSportsSources(context)
        customs.forEachIndexed { idx, raw ->
            val label = if (raw.contains("|")) {
                "🔥 Trận Tự Thêm #${idx + 1} (${raw.substringBefore("|").trim()})"
            } else if (raw.endsWith(".m3u8", ignoreCase = true) || raw.endsWith(".ts", ignoreCase = true)) {
                "🔥 Luồng Trực Tiếp #${idx + 1}"
            } else {
                "⚽ Nguồn Bóng Đá Tự Thêm #${idx + 1}"
            }
            baseList.add(label to raw)
        }
        return baseList
    }

    fun saveCustomSportsSource(context: android.content.Context, rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return ""

        val normalized = if (trimmed.contains("|")) {
            val titlePart = trimmed.substringBefore("|").trim()
            var urlPart = trimmed.substringAfter("|").trim()
            if (!urlPart.startsWith("http://") && !urlPart.startsWith("https://")) {
                urlPart = "https://$urlPart"
            }
            "$titlePart | $urlPart"
        } else {
            var cleanUrl = trimmed
            if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
                cleanUrl = "https://$cleanUrl"
            }
            cleanUrl
        }

        val updated = (getCustomSportsSources(context) + normalized).distinct()
        customSportsSources = updated
        val prefs = context.getSharedPreferences("duytv_sources", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CUSTOM_SPORTS_LIST, gson.toJson(updated)).apply()
        return normalized
    }

    fun removeCustomSportsSource(context: android.content.Context, targetSource: String) {
        val updated = getCustomSportsSources(context).filterNot { it == targetSource }
        customSportsSources = updated
        val prefs = context.getSharedPreferences("duytv_sources", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_CUSTOM_SPORTS_LIST, gson.toJson(updated)).apply()
    }

    fun resetSportsSourcesToDefaults(context: android.content.Context) {
        customSportsSources = emptyList()
        val prefs = context.getSharedPreferences("duytv_sources", android.content.Context.MODE_PRIVATE)
        prefs.edit().remove(KEY_CUSTOM_SPORTS_LIST).apply()
    }

    fun resolveImageUrl(path: String?): String {
        if (path.isNullOrBlank()) return ""
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        val cdn = currentConfig.sources.kkphim.imageCdn ?: currentConfig.imageCdn
        return "$cdn$cleanPath"
    }
}
