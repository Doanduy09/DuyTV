package com.duytv.app.data

import android.content.Context
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

data class HomeCacheData(
    val latestMovies: List<MovieItemDto> = emptyList(),
    val cinemaMovies: List<MovieItemDto> = emptyList(),
    val torrentMovies: List<MovieItemDto> = emptyList(),
    val seriesMovies: List<MovieItemDto> = emptyList(),
    val singleMovies: List<MovieItemDto> = emptyList(),
    val animeMovies: List<MovieItemDto> = emptyList(),
    val timestamp: Long = System.currentTimeMillis()
)

object AppCacheManager {
    private val gson = Gson()
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var isInitialized = false

    // L1 RAM Cache (Singleton in-memory)
    @Volatile
    var cachedHomeData: HomeCacheData? = null
        private set

    @Volatile
    var cachedTvSports: TvSportsData? = null
        private set

    // Danh sách kênh truyền hình trực tuyến dùng để nhảy kênh siêu tốc bằng phím lên/xuống
    @Volatile
    var activeChannels: List<TvChannel> = emptyList()

    @Volatile
    var favoriteChannelNames: Set<String> = emptySet()
        private set

    @Volatile
    var lastWatchedChannelName: String = ""
        private set

    @Volatile
    var favoriteMovies: List<MovieItemDto> = emptyList()
        private set

    private const val HOME_CACHE_FILE = "duytv_home_cache.json"
    private const val TV_SPORTS_CACHE_FILE = "duytv_tvsports_cache.json"
    private const val CLEAN_TV_M3U_CACHE_FILE = "duytv_clean_tv.m3u"
    private const val FAV_PREFS = "duytv_fav_channels"
    private const val KEY_FAV_NAMES = "fav_names"
    private const val KEY_LAST_CHANNEL = "last_watched_channel"
    private const val KEY_FAV_MOVIES = "fav_movies_json"

    fun saveLastWatchedChannel(context: Context, channelName: String) {
        val clean = channelName.trim()
        if (clean.isBlank()) return
        lastWatchedChannelName = clean
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_CHANNEL, clean)
            .apply()
    }

    fun isFavoriteMovie(slug: String): Boolean {
        return favoriteMovies.any { it.slug == slug }
    }

    @Synchronized
    fun toggleFavoriteMovie(context: Context, movie: MovieItemDto): Boolean {
        val current = favoriteMovies.toMutableList()
        val exists = current.any { it.slug == movie.slug }
        val isNowFav = if (exists) {
            current.removeAll { it.slug == movie.slug }
            false
        } else {
            current.add(0, movie)
            true
        }
        favoriteMovies = current.take(40)
        try {
            val json = gson.toJson(favoriteMovies)
            context.applicationContext.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_FAV_MOVIES, json)
                .apply()
        } catch (_: Exception) {}
        return isNowFav
    }

    fun isFavoriteChannel(channelName: String): Boolean {
        return favoriteChannelNames.contains(channelName.trim().uppercase())
    }

    @Synchronized
    fun toggleFavoriteChannel(context: Context, channelName: String): Boolean {
        val key = channelName.trim().uppercase()
        val updated = favoriteChannelNames.toMutableSet()
        val isNowFav = if (updated.contains(key)) {
            updated.remove(key)
            false
        } else {
            updated.add(key)
            true
        }
        favoriteChannelNames = updated.toSet()
        context.applicationContext.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_FAV_NAMES, HashSet(updated))
            .apply()
        if (activeChannels.isNotEmpty()) {
            activeChannels = sortChannelsWithFavoritesFirst(activeChannels)
        }
        return isNowFav
    }

    fun sortChannelsWithFavoritesFirst(channels: List<TvChannel>): List<TvChannel> {
        if (favoriteChannelNames.isEmpty()) return channels
        val (favs, others) = channels.partition { isFavoriteChannel(it.name) }
        return favs + others
    }

    @Suppress("USELESS_ELVIS")
    private fun sanitizeMovies(raw: List<MovieItemDto?>?): List<MovieItemDto> {
        return raw.orEmpty().filterNotNull().filter { m ->
            !(m.slug as String?).isNullOrBlank() && !(m.name as String?).isNullOrBlank()
        }
    }

    @Synchronized
    fun init(context: Context, defaultOfficialChannels: List<TvChannel> = emptyList()) {
        if (isInitialized && activeChannels.isNotEmpty()) return
        val appCtx = context.applicationContext
        appContext = appCtx
        DeadLinkManager.init(appCtx)
        val prefs = appCtx.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
        val savedFavs = prefs.getStringSet(KEY_FAV_NAMES, emptySet())?.toSet().orEmpty()
        favoriteChannelNames = savedFavs
        lastWatchedChannelName = prefs.getString(KEY_LAST_CHANNEL, "") ?: ""
        try {
            val favMoviesJson = prefs.getString(KEY_FAV_MOVIES, null)
            if (!favMoviesJson.isNullOrBlank()) {
                val type = object : com.google.gson.reflect.TypeToken<List<MovieItemDto>>() {}.type
                favoriteMovies = sanitizeMovies(gson.fromJson(favMoviesJson, type))
            }
        } catch (_: Exception) {}
        isInitialized = true
        if (activeChannels.isEmpty() && defaultOfficialChannels.isNotEmpty()) {
            activeChannels = sortChannelsWithFavoritesFirst(defaultOfficialChannels)
        }

        // 1. Nạp L2 Disk Cache vào L1 RAM nếu RAM chưa có (tốn < 15ms, bọc try/catch chống crash cache cũ/hỏng)
        if (cachedHomeData == null) {
            cachedHomeData = readDiskCache(appCtx, HOME_CACHE_FILE, HomeCacheData::class.java)
        }
        if (cachedTvSports == null) {
            try {
                val diskTv = readDiskCache(appCtx, TV_SPORTS_CACHE_FILE, TvSportsData::class.java)
                if (diskTv != null) {
                    @Suppress("USELESS_ELVIS")
                    val safeDiskChannels = (diskTv.channels as List<TvChannel?>?).orEmpty().filterNotNull()
                        .filter { !(it.name as String?).isNullOrBlank() && it.allStreamUrls().isNotEmpty() }
                    @Suppress("USELESS_ELVIS")
                    val safeDiskMatches = (diskTv.matches as List<FootballMatchGroup?>?).orEmpty().filterNotNull()
                        .filter { !(it.homeTeam as String?).isNullOrBlank() && !(it.kickoffTime as String?).isNullOrBlank() }
                    val mergedCh = MovieRepository.mergeChannelTiers(
                        cleanChannels = safeDiskChannels,
                        officialChannels = defaultOfficialChannels
                    )
                    val activeMatches = safeDiskMatches.filter {
                        MatchStateHelper.calculateMatchState(it.kickoffTime).status != MatchStatus.FINISHED
                    }
                    val cleaned = TvSportsData(matches = activeMatches, channels = mergedCh)
                    cachedTvSports = cleaned
                    if (mergedCh.isNotEmpty()) {
                        activeChannels = mergedCh
                    }
                } else if (defaultOfficialChannels.isNotEmpty()) {
                    val dedupOfficial = MovieRepository.mergeAndDeduplicateChannels(defaultOfficialChannels)
                    activeChannels = dedupOfficial
                    cachedTvSports = TvSportsData(channels = dedupOfficial)
                }
            } catch (_: Exception) {
                try { File(appCtx.cacheDir, TV_SPORTS_CACHE_FILE).delete() } catch (_: Exception) {}
                if (defaultOfficialChannels.isNotEmpty()) {
                    val dedupOfficial = MovieRepository.mergeAndDeduplicateChannels(defaultOfficialChannels)
                    activeChannels = dedupOfficial
                    cachedTvSports = TvSportsData(channels = dedupOfficial)
                }
            }
        }
    }

    fun saveHomeData(data: HomeCacheData, ctx: Context? = null) {
        cachedHomeData = data
        val targetContext = ctx?.applicationContext ?: appContext ?: return
        ioScope.launch {
            writeDiskCache(targetContext, HOME_CACHE_FILE, data)
        }
    }

    private val tvSportsWriteLock = Any()
    @Volatile private var lastSavedTvSportsGen: Long = -1L
    @Volatile private var lastSavedTvSportsTs: Long = 0L

    internal fun writeTvSportsIfNewer(
        targetDir: File,
        data: TvSportsData,
        generation: Long,
        timestampMs: Long,
        fileName: String = TV_SPORTS_CACHE_FILE
    ): Boolean {
        synchronized(tvSportsWriteLock) {
            if (lastSavedTvSportsGen > 0L && generation < lastSavedTvSportsGen) return false
            if (generation == lastSavedTvSportsGen && timestampMs < lastSavedTvSportsTs) return false
            val tmpFile = File(targetDir, "$fileName.${generation}.${timestampMs}.tmp")
            val targetFile = File(targetDir, fileName)
            return try {
                java.io.FileOutputStream(tmpFile).use { fos ->
                    val writer = fos.writer(Charsets.UTF_8)
                    gson.toJson(data, writer)
                    writer.flush()
                    try { fos.fd.sync() } catch (_: Exception) {}
                }
                if (tmpFile.exists() && tmpFile.length() > 0) {
                    if (targetFile.exists()) targetFile.delete()
                    val renamed = tmpFile.renameTo(targetFile)
                    if (renamed) {
                        lastSavedTvSportsGen = generation
                        lastSavedTvSportsTs = timestampMs
                    }
                    renamed
                } else {
                    if (tmpFile.exists()) tmpFile.delete()
                    false
                }
            } catch (_: Exception) {
                try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}
                false
            }
        }
    }

    fun saveTvSports(
        data: TvSportsData,
        ctx: Context? = null,
        generation: Long = 0L,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val sortedChannels = sortChannelsWithFavoritesFirst(data.channels)
        val sortedData = data.copy(channels = sortedChannels)
        synchronized(tvSportsWriteLock) {
            if (lastSavedTvSportsGen > 0L && generation < lastSavedTvSportsGen) return
            if (generation == lastSavedTvSportsGen && timestampMs < lastSavedTvSportsTs) return
            cachedTvSports = sortedData
            if (sortedChannels.isNotEmpty()) {
                activeChannels = sortedChannels
            }
        }
        val targetContext = ctx?.applicationContext ?: appContext ?: return
        ioScope.launch {
            writeTvSportsIfNewer(targetContext.cacheDir, sortedData, generation, timestampMs)
        }
    }

    private val cleanTvDiskWriteLock = Any()
    @Volatile private var lastSavedCleanTvGen: Long = -1L
    @Volatile private var lastSavedCleanTvTs: Long = 0L

    internal fun writeCleanTvM3uIfNewer(
        targetDir: File,
        content: String,
        generation: Long,
        timestampMs: Long,
        fileName: String = CLEAN_TV_M3U_CACHE_FILE
    ): Boolean {
        if (content.isBlank() || !content.contains("#EXTM3U")) return false
        synchronized(cleanTvDiskWriteLock) {
            if (lastSavedCleanTvGen > 0L && generation < lastSavedCleanTvGen) return false
            if (generation == lastSavedCleanTvGen && timestampMs < lastSavedCleanTvTs) return false
            val tmpFile = File(targetDir, "$fileName.${generation}.${timestampMs}.tmp")
            val targetFile = File(targetDir, fileName)
            return try {
                java.io.FileOutputStream(tmpFile).use { fos ->
                    fos.write(content.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    try { fos.fd.sync() } catch (_: Exception) {}
                }
                if (tmpFile.exists() && tmpFile.length() > 50) {
                    if (targetFile.exists()) targetFile.delete()
                    val renamed = tmpFile.renameTo(targetFile)
                    if (renamed) {
                        lastSavedCleanTvGen = generation
                        lastSavedCleanTvTs = timestampMs
                    }
                    renamed
                } else {
                    if (tmpFile.exists()) tmpFile.delete()
                    false
                }
            } catch (_: Exception) {
                try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}
                false
            }
        }
    }

    internal fun resetCleanTvWriteStateForTests() {
        synchronized(cleanTvDiskWriteLock) {
            lastSavedCleanTvGen = -1L
            lastSavedCleanTvTs = 0L
        }
        synchronized(tvSportsWriteLock) {
            lastSavedTvSportsGen = -1L
            lastSavedTvSportsTs = 0L
        }
    }

    fun saveCleanTvM3u(
        content: String,
        ctx: Context? = null,
        generation: Long = 0L,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        if (content.isBlank() || !content.contains("#EXTM3U")) return
        val targetContext = ctx?.applicationContext ?: appContext ?: return
        ioScope.launch {
            writeCleanTvM3uIfNewer(targetContext.filesDir, content, generation, timestampMs)
        }
    }

    fun loadCleanTvM3uFallback(ctx: Context? = null): String? {
        val targetContext = ctx?.applicationContext ?: appContext ?: return null
        return try {
            val file = File(targetContext.filesDir, CLEAN_TV_M3U_CACHE_FILE)
            if (file.exists() && file.length() > 50) {
                file.readText(Charsets.UTF_8)
            } else {
                targetContext.assets.open("tv_channels_clean.m3u").bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun <T> readDiskCache(context: Context, fileName: String, clazz: Class<T>): T? {
        return try {
            val file = File(context.cacheDir, fileName)
            if (file.exists() && file.length() > 0) {
                file.reader().use { gson.fromJson(it, clazz) }
            } else null
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun writeDiskCache(context: Context, fileName: String, obj: Any) {
        val tmpFile = File(context.cacheDir, "$fileName.tmp")
        val targetFile = File(context.cacheDir, fileName)
        try {
            java.io.FileOutputStream(tmpFile).use { fos ->
                val writer = fos.writer(Charsets.UTF_8)
                gson.toJson(obj, writer)
                writer.flush()
                try { fos.fd.sync() } catch (_: Exception) {}
            }
            if (tmpFile.exists() && tmpFile.length() > 0) {
                if (targetFile.exists()) targetFile.delete()
                tmpFile.renameTo(targetFile)
            }
        } catch (_: Exception) {
            try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}
        }
    }

    // =========================================================================
    // SMART DEAD LINK & STREAM HEALTH (Persistent via DeadLinkManager)
    // =========================================================================
    private val movieDetailL1Cache = java.util.concurrent.ConcurrentHashMap<String, MovieDetailResponse>()

    fun markStreamSuccess(channelName: String, url: String) {
        DeadLinkManager.markStreamSuccess(channelName, url)
    }

    fun markStreamFailed(url: String, isFatal: Boolean = false) {
        DeadLinkManager.markStreamFailed(url, isFatal)
    }

    fun rankHealthyStreams(channelName: String, urls: List<String>): List<String> {
        return DeadLinkManager.rankHealthyStreams(channelName, urls)
    }

    fun getCachedMovieDetail(slug: String): MovieDetailResponse? = movieDetailL1Cache[slug]

    fun putCachedMovieDetail(slug: String, detail: MovieDetailResponse) {
        if (movieDetailL1Cache.size > 40) movieDetailL1Cache.clear()
        movieDetailL1Cache[slug] = detail
    }

    fun getPreferredAspectModeName(context: Context): String {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getString("pref_aspect_mode_v2", "FILL") ?: "FILL"
    }

    fun savePreferredAspectModeName(context: Context, modeName: String) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putString("pref_aspect_mode_v2", modeName).apply()
    }

    fun getPreferredAudioBoost(context: Context): Int {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getInt("pref_audio_boost", 100)
    }

    fun savePreferredAudioBoost(context: Context, boost: Int) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putInt("pref_audio_boost", boost).apply()
    }

    fun getPreferredNightMode(context: Context): Boolean {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getBoolean("pref_night_warm", false)
    }

    fun savePreferredNightMode(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("pref_night_warm", enabled).apply()
    }

    fun getRecentSearches(context: Context): List<String> {
        val raw = context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getString("recent_search_keywords", "") ?: ""
        return raw.split("|||").map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun saveRecentSearch(context: Context, keyword: String) {
        val clean = keyword.trim()
        if (clean.length < 2) return
        val updated = (listOf(clean) + getRecentSearches(context).filterNot { it.equals(clean, ignoreCase = true) }).take(8)
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putString("recent_search_keywords", updated.joinToString("|||")).apply()
    }

    fun clearRecentSearches(context: Context) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().remove("recent_search_keywords").apply()
    }

    fun getPreferredPlaybackSpeed(context: Context): Float {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getFloat("pref_playback_speed", 1.0f).coerceIn(0.5f, 2.0f)
    }

    fun savePreferredPlaybackSpeed(context: Context, speed: Float) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putFloat("pref_playback_speed", speed.coerceIn(0.5f, 2.0f)).apply()
    }

    fun getPreferredAutoSkipIntro(context: Context): Boolean {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getBoolean("pref_auto_skip_intro", false)
    }

    fun savePreferredAutoSkipIntro(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("pref_auto_skip_intro", enabled).apply()
    }

    fun getPreferredDrcVoice(context: Context): Boolean {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getBoolean("pref_drc_voice", false)
    }

    fun savePreferredDrcVoice(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("pref_drc_voice", enabled).apply()
    }

    fun getPreferredCinematicFilter(context: Context): String {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getString("pref_cinematic_filter", "NONE") ?: "NONE"
    }

    fun savePreferredCinematicFilter(context: Context, filterName: String) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putString("pref_cinematic_filter", filterName).apply()
    }

    fun getPreferredAmbilight(context: Context): Boolean {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getBoolean("pref_ambilight", false)
    }

    fun savePreferredAmbilight(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("pref_ambilight", enabled).apply()
    }

    fun getPreferredSubtitleSizeSp(context: Context): Float {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getFloat("pref_subtitle_size_sp", 22f).coerceIn(18f, 34f)
    }

    fun savePreferredSubtitleSizeSp(context: Context, sizeSp: Float) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putFloat("pref_subtitle_size_sp", sizeSp.coerceIn(18f, 34f)).apply()
    }

    fun getPreferredAutoPlayLastChannel(context: Context): Boolean {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getBoolean("pref_auto_play_last_tv", false)
    }

    fun savePreferredAutoPlayLastChannel(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("pref_auto_play_last_tv", enabled).apply()
    }

    fun getPreferredAfrSeamless(context: Context): Boolean {
        return context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .getBoolean("pref_afr_seamless", true)
    }

    fun savePreferredAfrSeamless(context: Context, enabled: Boolean) {
        context.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("pref_afr_seamless", enabled).apply()
    }

    fun exportSyncBackupJson(context: Context): String {
        val root = org.json.JSONObject()
        val favArr = org.json.JSONArray()
        favoriteChannelNames.forEach { favArr.put(it) }
        root.put("favorite_channels", favArr)
        root.put("last_channel", lastWatchedChannelName)
        root.put("favorite_movies", org.json.JSONArray(gson.toJson(favoriteMovies)))
        root.put("watch_history", org.json.JSONArray(gson.toJson(WatchHistoryManager.getHistory(context))))
        root.put("exported_at", System.currentTimeMillis())
        return root.toString()
    }

    @Synchronized
    fun importSyncBackupJson(context: Context, rawJson: String): Int {
        val root = org.json.JSONObject(rawJson)
        var restored = 0
        val prefs = context.applicationContext.getSharedPreferences(FAV_PREFS, Context.MODE_PRIVATE)
        val ed = prefs.edit()
        root.optJSONArray("favorite_channels")?.let { arr ->
            val set = mutableSetOf<String>()
            for (i in 0 until arr.length()) {
                val n = arr.optString(i).trim().uppercase()
                if (n.isNotBlank()) set.add(n)
            }
            if (set.isNotEmpty()) {
                val mergedFavs = (favoriteChannelNames + set).toSet()
                favoriteChannelNames = mergedFavs
                ed.putStringSet(KEY_FAV_NAMES, HashSet(mergedFavs))
                if (activeChannels.isNotEmpty()) activeChannels = sortChannelsWithFavoritesFirst(activeChannels)
                restored += set.size
            }
        }
        val lastCh = root.optString("last_channel").trim()
        if (lastCh.isNotBlank()) {
            lastWatchedChannelName = lastCh
            ed.putString(KEY_LAST_CHANNEL, lastCh)
        }
        root.optJSONArray("favorite_movies")?.let { arr ->
            val type = object : com.google.gson.reflect.TypeToken<List<MovieItemDto>>() {}.type
            val list = sanitizeMovies(gson.fromJson(arr.toString(), type))
            if (list.isNotEmpty()) {
                favoriteMovies = (list + favoriteMovies).distinctBy { it.slug }.take(40)
                ed.putString(KEY_FAV_MOVIES, gson.toJson(favoriteMovies))
                restored += list.size
            }
        }
        ed.apply()
        root.optJSONArray("watch_history")?.let { arr ->
            val type = object : com.google.gson.reflect.TypeToken<List<WatchHistoryItem>>() {}.type
            val list: List<WatchHistoryItem> = try {
                gson.fromJson<List<WatchHistoryItem?>>(arr.toString(), type).orEmpty().filterNotNull()
            } catch (_: Exception) { emptyList() }
            if (list.isNotEmpty()) {
                WatchHistoryManager.mergeImportedHistory(context, list)
                restored += list.size
            }
        }
        return restored
    }
}
