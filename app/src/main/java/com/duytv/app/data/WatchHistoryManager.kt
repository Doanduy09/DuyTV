package com.duytv.app.data

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class WatchHistoryItem(
    val slug: String,
    val movieTitle: String,
    val episodeName: String,
    val streamUrl: String,
    val posterUrl: String?,
    val positionMs: Long,
    val durationMs: Long,
    val timestamp: Long = System.currentTimeMillis()
)

object WatchHistoryManager {
    private const val PREFS_NAME = "duytv_watch_history"
    private const val KEY_HISTORY = "history_items"
    private val gson = Gson()
    @Volatile
    private var memoryCache: List<WatchHistoryItem>? = null

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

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
                durationMs = maxOf(safePos, durationMs)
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

    fun removeHistoryItem(context: Context, slug: String) {
        val list = getHistory(context).filterNot { it.slug == slug }
        memoryCache = list
        val json = gson.toJson(list)
        getPrefs(context).edit().putString(KEY_HISTORY, json).apply()
    }

    fun clearAllHistory(context: Context) {
        memoryCache = emptyList()
        getPrefs(context).edit().remove(KEY_HISTORY).apply()
    }

    fun mergeImportedHistory(context: Context, imported: List<WatchHistoryItem>) {
        if (imported.isEmpty()) return
        val merged = (getHistory(context) + imported)
            .sortedByDescending { it.timestamp }
            .distinctBy { it.slug }
            .take(20)
        memoryCache = merged
        getPrefs(context).edit().putString(KEY_HISTORY, gson.toJson(merged)).apply()
    }

    fun extractEpisodeOrdinal(raw: String?): Int = EpisodeLabel.parse(raw)?.number ?: 0

    fun hasNewerEpisode(watchedEp: String?, latestBadgeOrTag: String?): Boolean =
        EpisodeLabel.hasNewer(watchedEp, latestBadgeOrTag)

    fun getHistory(context: Context): List<WatchHistoryItem> {
        memoryCache?.let { return it }
        val json = getPrefs(context).getString(KEY_HISTORY, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<WatchHistoryItem>>() {}.type
            val parsed: List<WatchHistoryItem> = gson.fromJson(json, type) ?: emptyList()
            memoryCache = parsed
            parsed
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun syncWithLanHub(context: Context, gatewayIp: String = "192.168.1.1") {
        try {
            val url = java.net.URL("http://$gatewayIp:8996/sync_history")
            val getConn = url.openConnection() as java.net.HttpURLConnection
            getConn.connectTimeout = 1500
            getConn.readTimeout = 1500
            if (getConn.responseCode in 200..299) {
                val remoteRaw = getConn.inputStream.bufferedReader().use { it.readText() }
                if (remoteRaw.isNotBlank() && remoteRaw.startsWith("[")) {
                    val listType = object : TypeToken<List<WatchHistoryItem>>() {}.type
                    val remoteItems: List<WatchHistoryItem> = gson.fromJson(remoteRaw, listType) ?: emptyList()
                    if (remoteItems.isNotEmpty()) {
                        mergeImportedHistory(context, remoteItems)
                    }
                }
            }
            getConn.disconnect()

            val localJson = gson.toJson(getHistory(context))
            val postConn = url.openConnection() as java.net.HttpURLConnection
            postConn.connectTimeout = 1500
            postConn.readTimeout = 1500
            postConn.requestMethod = "POST"
            postConn.doOutput = true
            postConn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            postConn.outputStream.use { it.write(localJson.toByteArray(Charsets.UTF_8)) }
            postConn.responseCode
            postConn.disconnect()
        } catch (_: Exception) {}
    }
}
