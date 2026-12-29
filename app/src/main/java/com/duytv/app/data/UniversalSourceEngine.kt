package com.duytv.app.data

import android.content.Context
import android.util.Base64
import android.util.Log
import com.duytv.app.util.GeminiVoiceClient
import com.duytv.app.util.PlaybackProEngine
import com.duytv.app.util.SharedHttpClients
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.InputStreamReader
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Bộ Máy Nguồn Đa Năng Toàn Cầu (Universal Source Engine — Zero-Bloat, Streaming OOM-Safe):
 * 1. Xtream Codes API (đọc JSON dạng Streaming JsonReader -> không tràn RAM trên TV 2GB).
 * 2. WebDAV NAS (OpenWrt USB / Synology / QNAP / Alist) qua HTTP PROPFIND chuẩn RFC 4918.
 * 3. Jellyfin / Emby Direct-Play REST Client (phát trực tiếp không cần transcode).
 * 4. Đồng bộ Zero-Server qua WebDAV (PUT/GET chung định dạng JSON với AppCacheManager).
 * 5. Dịch phụ đề SRT/VTT bằng AI theo lô 20 câu (giữ nguyên mốc thời gian, lưu cache).
 */
object UniversalSourceEngine {
    private const val TAG = "UniversalSourceEngine"
    private const val PREFS = "duytv_universal_sources"
    private const val KEY_XTREAM_HOST = "xtream_host"
    private const val KEY_XTREAM_USER = "xtream_user"
    private const val KEY_XTREAM_PASS = "xtream_pass"
    private const val KEY_WEBDAV_URL = "webdav_url"
    private const val KEY_WEBDAV_USER = "webdav_user"
    private const val KEY_WEBDAV_PASS = "webdav_pass"
    private const val KEY_JELLYFIN_URL = "jellyfin_url"
    private const val KEY_JELLYFIN_KEY = "jellyfin_api_key"
    private const val KEY_JELLYFIN_UID = "jellyfin_user_id"

    data class XtreamConfig(val host: String, val username: String, val password: String) {
        val isConfigured: Boolean get() = host.isNotBlank() && username.isNotBlank() && password.isNotBlank()
    }

    data class WebDavConfig(val url: String, val username: String = "", val password: String = "") {
        val isConfigured: Boolean get() = url.startsWith("http://", true) || url.startsWith("https://", true)
    }

    data class JellyfinConfig(val serverUrl: String, val apiKey: String, val userId: String = "") {
        val isConfigured: Boolean get() = serverUrl.startsWith("http", true) && apiKey.isNotBlank()
    }

    private val client by lazy {
        SharedHttpClients.newClientBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    fun saveXtreamConfig(context: Context, host: String, user: String, pass: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_XTREAM_HOST, host.trim().trimEnd('/'))
            .putString(KEY_XTREAM_USER, user.trim())
            .putString(KEY_XTREAM_PASS, pass.trim())
            .apply()
    }

    fun getXtreamConfig(context: Context): XtreamConfig {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return XtreamConfig(
            p.getString(KEY_XTREAM_HOST, "").orEmpty(),
            p.getString(KEY_XTREAM_USER, "").orEmpty(),
            p.getString(KEY_XTREAM_PASS, "").orEmpty()
        )
    }

    fun saveWebDavConfig(context: Context, url: String, user: String, pass: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_WEBDAV_URL, url.trim())
            .putString(KEY_WEBDAV_USER, user.trim())
            .putString(KEY_WEBDAV_PASS, pass.trim())
            .apply()
    }

    fun getWebDavConfig(context: Context): WebDavConfig {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return WebDavConfig(
            p.getString(KEY_WEBDAV_URL, "").orEmpty(),
            p.getString(KEY_WEBDAV_USER, "").orEmpty(),
            p.getString(KEY_WEBDAV_PASS, "").orEmpty()
        )
    }

    fun saveJellyfinConfig(context: Context, url: String, apiKey: String, userId: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_JELLYFIN_URL, url.trim().trimEnd('/'))
            .putString(KEY_JELLYFIN_KEY, apiKey.trim())
            .putString(KEY_JELLYFIN_UID, userId.trim())
            .apply()
    }

    fun getJellyfinConfig(context: Context): JellyfinConfig {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return JellyfinConfig(
            p.getString(KEY_JELLYFIN_URL, "").orEmpty(),
            p.getString(KEY_JELLYFIN_KEY, "").orEmpty(),
            p.getString(KEY_JELLYFIN_UID, "").orEmpty()
        )
    }

    /**
     * Đọc danh sách kênh Xtream Codes API bằng JsonReader Streaming (giới hạn maxItems chống OOM trên TV 2GB).
     */
    suspend fun fetchXtreamLiveChannels(config: XtreamConfig, maxItems: Int = 500): List<TvChannel> =
        withContext(Dispatchers.IO) {
            if (!config.isConfigured) return@withContext emptyList()
            val base = config.host.trimEnd('/')
            val u = URLEncoder.encode(config.username, "UTF-8")
            val p = URLEncoder.encode(config.password, "UTF-8")
            val apiUrl = "$base/player_api.php?username=$u&password=$p&action=get_live_streams"
            val result = ArrayList<TvChannel>()
            try {
                val req = Request.Builder().url(apiUrl).header("User-Agent", "DuyTV/2.15").build()
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@withContext emptyList()
                    val bodyStream = res.body?.byteStream() ?: return@withContext emptyList()
                    JsonReader(InputStreamReader(bodyStream, Charsets.UTF_8)).use { reader ->
                        reader.setStrictness(com.google.gson.Strictness.LENIENT)
                        if (reader.peek() != JsonToken.BEGIN_ARRAY) return@withContext emptyList()
                        reader.beginArray()
                        while (reader.hasNext() && result.size < maxItems) {
                            parseSingleXtreamChannel(reader, base, config.username, config.password)?.let {
                                result.add(it)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchXtreamLiveChannels error: ${e.message}")
            }
            result
        }

    internal fun parseSingleXtreamChannel(
        reader: JsonReader,
        baseHost: String,
        username: String,
        password: String
    ): TvChannel? {
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue()
            return null
        }
        var streamId = ""
        var name = ""
        var logo = ""
        var catId = ""
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "stream_id" -> streamId = readLenientString(reader)
                "name" -> name = readLenientString(reader)
                "stream_icon" -> logo = readLenientString(reader)
                "category_id" -> catId = readLenientString(reader)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        if (streamId.isBlank() || name.isBlank()) return null
        val hlsUrl = "${baseHost.trimEnd('/')}/live/$username/$password/$streamId.m3u8"
        val tsBackup = "${baseHost.trimEnd('/')}/live/$username/$password/$streamId.ts"
        return TvChannel(
            id = "xtream_$streamId",
            name = name.trim(),
            logoUrl = logo.takeIf { it.startsWith("http", true) },
            streamUrl = hlsUrl,
            groupTitle = if (catId.isNotBlank()) "Xtream #$catId" else "Xtream Live",
            backupUrls = listOf(tsBackup)
        )
    }

    private fun readLenientString(reader: JsonReader): String {
        return when (reader.peek()) {
            JsonToken.NULL -> { reader.nextNull(); "" }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString()
            JsonToken.BOOLEAN -> reader.nextBoolean().toString()
            else -> { reader.skipValue(); "" }
        }
    }

    /**
     * Quét thư mục video trên NAS / Router OpenWrt qua WebDAV PROPFIND (không cần thư viện SMB C++ nặng).
     */
    private val HREF_REGEX = Regex("""<[^:>]*:?href[^>]*>([^<]+)</[^:>]*:?href>""", RegexOption.IGNORE_CASE)
    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "m3u8", "ts", "webm", "mov", "avi")

    suspend fun fetchWebDavVideos(config: WebDavConfig, maxItems: Int = 120): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            if (!config.isConfigured) return@withContext emptyList()
            val out = mutableListOf<Pair<String, String>>()
            try {
                val propBody = """<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:displayname/></D:prop></D:propfind>"""
                    .toRequestBody("application/xml; charset=utf-8".toMediaType())
                val reqB = Request.Builder()
                    .url(config.url)
                    .method("PROPFIND", propBody)
                    .header("Depth", "1")
                applyBasicAuth(reqB, config.username, config.password)
                client.newCall(reqB.build()).execute().use { res ->
                    if (!res.isSuccessful && res.code != 207) return@withContext emptyList()
                    val xml = res.body?.string().orEmpty()
                    val baseUri = URI(config.url)
                    for (m in HREF_REGEX.findAll(xml)) {
                        if (out.size >= maxItems) break
                        val rawHref = m.groupValues[1].trim()
                        if (rawHref.endsWith("/")) continue
                        val ext = rawHref.substringAfterLast('.', "").lowercase()
                        if (ext !in VIDEO_EXTENSIONS) continue
                        val resolved = try { baseUri.resolve(rawHref).toString() } catch (_: Exception) { continue }
                        val decodedName = try {
                            URLDecoder.decode(rawHref.substringAfterLast('/'), "UTF-8")
                        } catch (_: Exception) {
                            rawHref.substringAfterLast('/')
                        }
                        out.add(decodedName to resolved)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchWebDavVideos error: ${e.message}")
            }
            out
        }

    /**
     * Đồng bộ Zero-Server qua WebDAV (đẩy/kéo chính chuỗi JSON backup của AppCacheManager giữa các thiết bị).
     */
    suspend fun pushBackupToWebDav(context: Context, config: WebDavConfig): Boolean = withContext(Dispatchers.IO) {
        if (!config.isConfigured) return@withContext false
        try {
            val targetUrl = config.url.trimEnd('/') + "/duytv_sync_backup.json"
            val json = AppCacheManager.exportSyncBackupJson(context)
            val reqB = Request.Builder()
                .url(targetUrl)
                .put(json.toRequestBody("application/json; charset=utf-8".toMediaType()))
            applyBasicAuth(reqB, config.username, config.password)
            client.newCall(reqB.build()).execute().use { it.isSuccessful || it.code in 200..204 }
        } catch (e: Exception) {
            Log.w(TAG, "pushBackupToWebDav failed: ${e.message}")
            false
        }
    }

    suspend fun pullBackupFromWebDav(context: Context, config: WebDavConfig): Int = withContext(Dispatchers.IO) {
        if (!config.isConfigured) return@withContext -1
        try {
            val targetUrl = config.url.trimEnd('/') + "/duytv_sync_backup.json"
            val reqB = Request.Builder().url(targetUrl).get()
            applyBasicAuth(reqB, config.username, config.password)
            client.newCall(reqB.build()).execute().use { res ->
                if (!res.isSuccessful) return@withContext -1
                val body = res.body?.string().orEmpty()
                if (body.isBlank()) return@withContext 0
                AppCacheManager.importSyncBackupJson(context, body)
            }
        } catch (e: Exception) {
            Log.w(TAG, "pullBackupFromWebDav failed: ${e.message}")
            -1
        }
    }

    /**
     * Kết nối Jellyfin / Emby REST Direct-Play (không transcode, phát trực tiếp 4K HDR nguyên gốc).
     */
    suspend fun fetchJellyfinDirectItems(config: JellyfinConfig, limit: Int = 60): List<Pair<String, String>> =
        withContext(Dispatchers.IO) {
            if (!config.isConfigured) return@withContext emptyList()
            val out = mutableListOf<Pair<String, String>>()
            try {
                val base = config.serverUrl.trimEnd('/')
                val endpoint = if (config.userId.isNotBlank()) {
                    "$base/Users/${config.userId}/Items?IncludeItemTypes=Movie,Episode&Recursive=true&Limit=$limit"
                } else {
                    "$base/Items?IncludeItemTypes=Movie,Episode&Recursive=true&Limit=$limit"
                }
                val req = Request.Builder()
                    .url(endpoint)
                    .header("X-Emby-Token", config.apiKey)
                    .build()
                client.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@withContext emptyList()
                    val root = JsonParser.parseString(res.body?.string().orEmpty()).asJsonObject
                    val items = root.getAsJsonArray("Items") ?: return@withContext emptyList()
                    for (el in items) {
                        val obj = el.asJsonObject
                        val id = obj.get("Id")?.asString.orEmpty()
                        val name = obj.get("Name")?.asString.orEmpty()
                        if (id.isNotBlank() && name.isNotBlank()) {
                            val directUrl = "$base/Videos/$id/stream?static=true&api_key=${config.apiKey}"
                            out.add(name to directUrl)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "fetchJellyfinDirectItems failed: ${e.message}")
            }
            out
        }

    /**
     * Dịch phụ đề SRT/VTT sang tiếng Việt tự nhiên theo lô 20 câu qua Gemini AI, giữ nguyên mốc thời gian 100%.
     */
    internal data class SubtitleCue(val index: String, val timing: String, val text: String)

    suspend fun translateSubtitleUrlToVietnameseFile(
        context: Context,
        sourceSubtitleUrl: String,
        offsetMs: Long = 0L
    ): String? = withContext(Dispatchers.IO) {
        val apiKey = GeminiVoiceClient.geminiDirectApiKey.trim()
        if (apiKey.isBlank() || sourceSubtitleUrl.isBlank()) return@withContext null
        try {
            val rawText = if (sourceSubtitleUrl.startsWith("http", true)) {
                client.newCall(Request.Builder().url(sourceSubtitleUrl).build()).execute().use {
                    if (it.isSuccessful) it.body?.string().orEmpty() else ""
                }
            } else {
                File(sourceSubtitleUrl).takeIf { it.exists() }?.readText(Charsets.UTF_8).orEmpty()
            }
            if (rawText.isBlank()) return@withContext null
            val shifted = PlaybackProEngine.shiftSubtitleTimestamps(rawText, offsetMs)
            val cues = parseSrtCues(shifted)
            if (cues.isEmpty()) return@withContext null

            val translated = StringBuilder()
            val batchSize = 20
            var idx = 0
            while (idx < cues.size && idx < 400) {
                val batch = cues.subList(idx, minOf(idx + batchSize, cues.size))
                val translatedLines = translateCueBatch(apiKey, batch.map { it.text })
                batch.forEachIndexed { bIdx, cue ->
                    val viText = translatedLines.getOrNull(bIdx)?.takeIf { it.isNotBlank() } ?: cue.text
                    translated.append(cue.index).append('\n')
                        .append(cue.timing).append('\n')
                        .append(viText).append("\n\n")
                }
                idx += batchSize
            }
            val outFile = File(context.cacheDir, "duytv_ai_vi_${sourceSubtitleUrl.hashCode()}.srt")
            outFile.writeText(translated.toString(), Charsets.UTF_8)
            outFile.toURI().toString()
        } catch (e: Exception) {
            Log.w(TAG, "AI subtitle translate failed: ${e.message}")
            null
        }
    }

    internal fun parseSrtCues(raw: String): List<SubtitleCue> {
        val blocks = raw.replace("\r\n", "\n").trim().split(Regex("\n{2,}"))
        val list = ArrayList<SubtitleCue>()
        var seq = 1
        for (block in blocks) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size < 2) continue
            val timingIdx = lines.indexOfFirst { it.contains("-->") }
            if (timingIdx < 0 || timingIdx + 1 >= lines.size) continue
            val indexLabel = if (timingIdx > 0 && lines[0].all { it.isDigit() }) lines[0] else (seq++).toString()
            val text = lines.drop(timingIdx + 1).joinToString(" ")
            list.add(SubtitleCue(indexLabel, lines[timingIdx], text))
        }
        return list
    }

    private fun translateCueBatch(apiKey: String, lines: List<String>): List<String> {
        val numbered = lines.mapIndexed { i, t -> "${i + 1}|$t" }.joinToString("\n")
        val payload = JsonObject().apply {
            add("contents", JsonArray().apply {
                add(JsonObject().apply {
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty(
                                "text",
                                "Dịch các dòng phụ đề phim sau sang tiếng Việt tự nhiên, ngắn gọn. " +
                                    "Giữ nguyên đúng định dạng 'số|bản dịch' trên từng dòng, không thêm lời bình:\n$numbered"
                            )
                        })
                    })
                })
            })
        }
        for (model in listOf("gemini-3.5-flash-lite", "gemini-2.5-flash")) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
            val req = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val mapped = client.newCall(req).execute().use { res ->
                if (res.code == 404) return@use null
                if (!res.isSuccessful) return@use lines
                val root = JsonParser.parseString(res.body?.string().orEmpty()).asJsonObject
                val outText = root.getAsJsonArray("candidates")
                    ?.firstOrNull()?.asJsonObject
                    ?.getAsJsonObject("content")
                    ?.getAsJsonArray("parts")
                    ?.firstOrNull()?.asJsonObject
                    ?.get("text")?.asString.orEmpty()
                val map = mutableMapOf<Int, String>()
                outText.lines().forEach { l ->
                    val sep = l.indexOf('|')
                    if (sep > 0) {
                        val num = l.substring(0, sep).trim().toIntOrNull()
                        if (num != null) map[num - 1] = l.substring(sep + 1).trim()
                    }
                }
                lines.indices.map { i -> map[i] ?: lines[i] }
            }
            if (mapped != null) return mapped
        }
        return lines
    }

    private fun applyBasicAuth(builder: Request.Builder, user: String, pass: String) {
        if (user.isNotBlank()) {
            val token = Base64.encodeToString("$user:$pass".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            builder.header("Authorization", "Basic $token")
        }
    }
}
