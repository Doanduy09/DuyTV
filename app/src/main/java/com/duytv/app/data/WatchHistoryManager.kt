package com.duytv.app.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class WatchHistoryItem(
    val slug: String = "",
    val movieTitle: String = "",
    val episodeName: String = "",
    val streamUrl: String = "",
    val posterUrl: String? = null,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val timestamp: Long = System.currentTimeMillis()
)

object WatchHistoryManager {
    private const val PREFS_NAME = "duytv_watch_history"
    private const val KEY_HISTORY = "history_items"
    private val gson = Gson()
    @Volatile
    private var memoryCache: List<WatchHistoryItem>? = null

    private fun getPrefs(context: Context): SharedPreferences {
        return context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    @Suppress("USELESS_ELVIS")
    private fun sanitizeItems(raw: List<WatchHistoryItem?>?): List<WatchHistoryItem> {
        return raw.orEmpty().filterNotNull().filter { item ->
            !(item.slug as String?).isNullOrBlank() &&
                !(item.movieTitle as String?).isNullOrBlank() &&
                !(item.streamUrl as String?).isNullOrBlank()
        }
    }

    @Synchronized
    fun saveProgress(
        context: Context,
        slug: String,
        movieTitle: String,
        episodeName: String,
        streamUrl: String,
        posterUrl: String?,
        positionMs: Long,
        durationMs: Long,
        forceSave: Boolean = false
    ) {
        if (!forceSave && positionMs < 3000) return // Don't save if watched less than 3s unless forced

        val safePos = maxOf(1000L, positionMs)
        val list = getHistory(context).toMutableList()
        val existing = list.firstOrNull { it.slug == slug && it.episodeName.equals(episodeName, ignoreCase = true) }
        val resolvedDur = when {
            durationMs > 1000L -> maxOf(safePos, durationMs)
            existing != null && existing.durationMs > 1000L -> maxOf(safePos, existing.durationMs)
            else -> 0L
        }
        list.removeAll { it.slug == slug }
        list.add(
            0,
            WatchHistoryItem(
                slug = slug,
                movieTitle = movieTitle,
                episodeName = episodeName,
                streamUrl = streamUrl,
                posterUrl = posterUrl,
                positionMs = safePos,
                durationMs = resolvedDur
            )
        )
        // Keep max 20 recent items
        val trimmed = if (list.size > 20) list.subList(0, 20).toList() else list.toList()
        memoryCache = trimmed
        val json = gson.toJson(trimmed)
        getPrefs(context).edit().putString(KEY_HISTORY, json).apply()
    }

    fun getHistoryForMovie(context: Context, slug: String): WatchHistoryItem? {
        return getHistory(context).firstOrNull { it.slug == slug }
    }

    @Synchronized
    fun removeHistoryItem(context: Context, slug: String) {
        val list = getHistory(context).filterNot { it.slug == slug }
        memoryCache = list
        val json = gson.toJson(list)
        getPrefs(context).edit().putString(KEY_HISTORY, json).apply()
    }

    @Synchronized
    fun clearAllHistory(context: Context) {
        memoryCache = emptyList()
        getPrefs(context).edit().remove(KEY_HISTORY).apply()
    }

    @Synchronized
    fun mergeImportedHistory(context: Context, imported: List<WatchHistoryItem>) {
        val validImported = sanitizeItems(imported)
        if (validImported.isEmpty()) return
        val merged = (getHistory(context) + validImported)
            .sortedByDescending { it.timestamp }
            .distinctBy { it.slug }
            .take(20)
        memoryCache = merged
        getPrefs(context).edit().putString(KEY_HISTORY, gson.toJson(merged)).apply()
    }

    fun extractEpisodeOrdinal(raw: String?): Int = EpisodeLabel.parse(raw)?.number ?: 0

    fun hasNewerEpisode(watchedEp: String?, latestBadgeOrTag: String?): Boolean =
        EpisodeLabel.hasNewer(watchedEp, latestBadgeOrTag)

    @Synchronized
    fun getHistory(context: Context): List<WatchHistoryItem> {
        memoryCache?.let { return it }
        val json = getPrefs(context).getString(KEY_HISTORY, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<WatchHistoryItem>>() {}.type
            val parsed = sanitizeItems(gson.fromJson(json, type))
            memoryCache = parsed
            parsed
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun isLocalLanAvailable(context: Context): Boolean {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
        } catch (_: Exception) {
            true
        }
    }

    fun syncWithLanHub(context: Context, gatewayIp: String = "") {
        val appCtx = context.applicationContext
        if (!isLocalLanAvailable(appCtx)) return
        val effectiveGw = gatewayIp.trim().ifBlank { com.duytv.app.util.LanCommandReceiver.resolveGatewayIp(appCtx) }
        if (effectiveGw.isBlank()) return
        var getConn: java.net.HttpURLConnection? = null
        var postConn: java.net.HttpURLConnection? = null
        try {
            val url = java.net.URL("http://$effectiveGw:8996/sync_history")
            getConn = (url.openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 1500
            }
            if (getConn.responseCode in 200..299) {
                val remoteRaw = getConn.inputStream.bufferedReader().use { it.readText() }
                if (remoteRaw.isNotBlank() && remoteRaw.startsWith("[")) {
                    val listType = object : TypeToken<List<WatchHistoryItem>>() {}.type
                    val remoteItems = sanitizeItems(gson.fromJson(remoteRaw, listType))
                    if (remoteItems.isNotEmpty()) {
                        mergeImportedHistory(appCtx, remoteItems)
                    }
                }
            }
            getConn.disconnect()
            getConn = null

            val localJson = gson.toJson(getHistory(appCtx))
            postConn = (url.openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 1500
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }
            postConn.outputStream.use { it.write(localJson.toByteArray(Charsets.UTF_8)) }
            val code = postConn.responseCode
            try {
                (if (code in 200..299) postConn.inputStream else postConn.errorStream)?.close()
            } catch (_: Exception) {}
        } catch (_: Exception) {
        } finally {
            try { getConn?.disconnect() } catch (_: Exception) {}
            try { postConn?.disconnect() } catch (_: Exception) {}
        }
    }
}
