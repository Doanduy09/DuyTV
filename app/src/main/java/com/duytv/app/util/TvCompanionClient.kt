package com.duytv.app.util

import android.content.Context
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

// [VERIFIED-GOLDEN: multi-tv-companion-client | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
data class DiscoveredTvDevice(
    val id: String,
    val name: String,
    val brand: String,
    val model: String,
    val deviceType: String,
    val soc: String,
    val ramMb: Long,
    val ip: String,
    val port: Int = LanCommandReceiver.PORT,
    val volumePercent: Int = -1,
    val version: String = "",
    val isDefaultAssistant: Boolean = false
)

data class TvPlaybackHandoff(
    val isPlaying: Boolean,
    val slug: String,
    val title: String,
    val episode: String,
    val streamUrl: String,
    val posterUrl: String,
    val isLive: Boolean,
    val positionMs: Long,
    val durationMs: Long
)

/**
 * Bộ điều khiển đa TV / TV Box nội bộ (Zero-Config Companion Mode cho Điện thoại & Máy tính bảng):
 * - Tự quét tất cả TV / TV Box đang chạy DuyTV cùng Wi-Fi/Mesh qua UDP 8991 + TCP 8990.
 * - Nhớ danh sách IP đã từng kết nối để xuyên qua các router Mesh chặn UDP broadcast.
 * - Gửi lệnh giọng nói tự nhiên, điều khiển âm lượng, chuyển kênh, đổi tên phòng không cần ADB.
 */
object TvCompanionClient {
    private const val PREFS_COMPANION = "duytv_companion_tvs"
    private const val KEY_SAVED_IPS = "saved_tv_ips"

    private fun JsonObject.str(key: String): String =
        try { get(key)?.takeIf { !it.isJsonNull }?.asString.orEmpty() } catch (_: Exception) { "" }

    private fun JsonObject.intVal(key: String, default: Int): Int =
        try { get(key)?.takeIf { !it.isJsonNull }?.asInt ?: default } catch (_: Exception) { default }

    private fun JsonObject.longVal(key: String, default: Long): Long =
        try { get(key)?.takeIf { !it.isJsonNull }?.asLong ?: default } catch (_: Exception) { default }

    internal fun parseDeviceInfoJson(rawJson: String, fallbackIp: String): DiscoveredTvDevice? {
        return try {
            val elem = JsonParser.parseString(rawJson.trim())
            if (!elem.isJsonObject) return null
            val obj = elem.asJsonObject
            if (obj.str("app") != "DuyTV" && obj.str("status") != "ok") return null
            val rawIp = obj.str("ip").trim()
            val ip = if (LanMediaServer.isPrivateOrLoopbackIp(rawIp)) rawIp else fallbackIp.trim()
            if (ip.isBlank()) return null
            val safePort = obj.intVal("port", LanCommandReceiver.PORT).takeIf { it in 1..65535 } ?: LanCommandReceiver.PORT
            DiscoveredTvDevice(
                id = obj.str("id").ifBlank { ip },
                name = obj.str("name").ifBlank { obj.str("model").ifBlank { "DuyTV ($ip)" } },
                brand = obj.str("brand"),
                model = obj.str("model"),
                deviceType = obj.str("device_type").ifBlank { "TV_BOX" },
                soc = obj.str("soc"),
                ramMb = obj.longVal("ram_mb", 0L),
                ip = ip,
                port = safePort,
                volumePercent = obj.intVal("volume_percent", -1),
                version = obj.str("version"),
                isDefaultAssistant = try { obj.get("default_assistant")?.takeIf { !it.isJsonNull }?.asBoolean ?: false } catch (_: Exception) { false }
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun parsePlaybackHandoffJson(rawJson: String): TvPlaybackHandoff? {
        return try {
            val elem = JsonParser.parseString(rawJson.trim())
            if (!elem.isJsonObject) return null
            val obj = elem.asJsonObject
            if (obj.str("status") != "ok") return null
            val url = obj.str("stream_url")
            if (url.isBlank()) return null
            TvPlaybackHandoff(
                isPlaying = try { obj.get("is_playing")?.takeIf { !it.isJsonNull }?.asBoolean ?: false } catch (_: Exception) { false },
                slug = obj.str("slug"),
                title = obj.str("title").ifBlank { "Đang phát trên TV" },
                episode = obj.str("episode").ifBlank { "TIẾP TỤC XEM" },
                streamUrl = url,
                posterUrl = obj.str("poster_url"),
                isLive = try { obj.get("is_live")?.takeIf { !it.isJsonNull }?.asBoolean ?: false } catch (_: Exception) { false },
                positionMs = obj.longVal("position_ms", 0L),
                durationMs = obj.longVal("duration_ms", 0L)
            )
        } catch (_: Exception) {
            null
        }
    }

    fun getRememberedIps(context: Context): List<String> {
        return try {
            val raw = context.applicationContext.getSharedPreferences(PREFS_COMPANION, Context.MODE_PRIVATE)
                .getString(KEY_SAVED_IPS, "").orEmpty()
            raw.split(",").map { it.trim() }.filter { it.isNotBlank() }.distinct()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun rememberIp(context: Context, ip: String) {
        val clean = ip.trim()
        if (clean.isBlank()) return
        try {
            val merged = (listOf(clean) + getRememberedIps(context)).distinct().take(12)
            context.applicationContext.getSharedPreferences(PREFS_COMPANION, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_SAVED_IPS, merged.joinToString(","))
                .apply()
        } catch (_: Exception) {}
    }

    suspend fun queryDeviceInfo(
        ip: String,
        port: Int = LanCommandReceiver.PORT,
        timeoutMs: Int = 650
    ): DiscoveredTvDevice? = withContext(Dispatchers.IO) {
        val req = JsonObject().apply { addProperty("action", "info") }.toString()
        val reply = sendRawJsonLine(ip, port, req, timeoutMs)
        reply?.let { parseDeviceInfoJson(it, ip) }
    }

    suspend fun discoverLanTvs(
        knownIps: List<String> = emptyList(),
        broadcastAddress: String = "255.255.255.255",
        udpPort: Int = LanCommandReceiver.DISCOVERY_UDP_PORT,
        tcpPort: Int = LanCommandReceiver.PORT,
        timeoutMs: Int = 1000
    ): List<DiscoveredTvDevice> = withContext(Dispatchers.IO) {
        val foundByIp = linkedMapOf<String, DiscoveredTvDevice>()

        // 1. Quét UDP Broadcast 8991 (cả global 255.255.255.255 lẫn directed subnet broadcast xuyên Mesh)
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = 350
                val payload = "DUYTV_DISCOVER".toByteArray(Charsets.UTF_8)
                val broadcastTargets = linkedSetOf(broadcastAddress)
                if (broadcastAddress == "255.255.255.255") {
                    try {
                        val ifaces = NetworkInterface.getNetworkInterfaces()
                        while (ifaces != null && ifaces.hasMoreElements()) {
                            val iface = ifaces.nextElement()
                            if (!iface.isUp || iface.isLoopback) continue
                            for (ia in iface.interfaceAddresses) {
                                val bcast = ia.broadcast?.hostAddress
                                if (!bcast.isNullOrBlank()) broadcastTargets.add(bcast)
                            }
                        }
                    } catch (_: Exception) {}
                }
                for (addrStr in broadcastTargets) {
                    try {
                        socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName(addrStr), udpPort))
                    } catch (_: Exception) {}
                }

                val buf = ByteArray(1024)
                val deadlineNs = System.nanoTime() + timeoutMs.coerceIn(300, 3000) * 1_000_000L
                while (kotlinx.coroutines.currentCoroutineContext().isActive && System.nanoTime() < deadlineNs) {
                    try {
                        val packet = DatagramPacket(buf, buf.size)
                        socket.receive(packet)
                        val senderIp = packet.address?.hostAddress.orEmpty()
                        val text = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val dev = parseDeviceInfoJson(text, senderIp)
                        if (dev != null) {
                            foundByIp[dev.ip] = dev
                        }
                    } catch (_: java.net.SocketTimeoutException) {
                        // Tiếp tục đến hết cửa sổ timeoutMs
                    }
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        }

        // 2. Xác minh song song các IP TV đã nhớ qua TCP 8990 (xuyên router Mesh chặn UDP broadcast)
        val missingIps = knownIps.distinct().filter { !foundByIp.containsKey(it) }
        if (missingIps.isNotEmpty()) {
            val tcpResults = coroutineScope {
                missingIps.map { ip ->
                    async(Dispatchers.IO) { queryDeviceInfo(ip, tcpPort, 500) }
                }.awaitAll()
            }
            for (info in tcpResults.filterNotNull()) {
                foundByIp[info.ip] = info
            }
        }

        foundByIp.values.sortedBy { it.name.lowercase() }
    }

    suspend fun sendVoiceCommand(
        ip: String,
        rawText: String,
        port: Int = LanCommandReceiver.PORT
    ): Boolean = withContext(Dispatchers.IO) {
        val clean = rawText.trim()
        if (clean.isBlank()) return@withContext false
        val req = JsonObject().apply { addProperty("raw_text", clean) }.toString()
        val reply = sendRawJsonLine(ip, port, req, 1200)
        reply?.contains("\"ok\"") == true
    }

    suspend fun sendAction(
        ip: String,
        action: String,
        extra: Map<String, Any> = emptyMap(),
        port: Int = LanCommandReceiver.PORT
    ): String? = withContext(Dispatchers.IO) {
        val obj = JsonObject().apply { addProperty("action", action) }
        for ((k, v) in extra) {
            when (v) {
                is Number -> obj.addProperty(k, v)
                is Boolean -> obj.addProperty(k, v)
                else -> obj.addProperty(k, v.toString())
            }
        }
        sendRawJsonLine(ip, port, obj.toString(), 1200)
    }

    suspend fun sendHandoffPlay(
        ip: String,
        slug: String,
        title: String,
        episode: String,
        streamUrl: String,
        posterUrl: String? = null,
        positionMs: Long = 0L,
        port: Int = LanCommandReceiver.PORT
    ): Boolean = withContext(Dispatchers.IO) {
        if (streamUrl.isBlank()) return@withContext false
        val reply = sendAction(
            ip = ip,
            action = "handoff_play",
            extra = mapOf(
                "slug" to slug,
                "title" to title,
                "episode" to episode,
                "stream_url" to streamUrl,
                "poster_url" to posterUrl.orEmpty(),
                "position_ms" to positionMs.coerceAtLeast(0L)
            ),
            port = port
        )
        reply?.contains("\"ok\"") == true
    }

    suspend fun fetchTvPlaybackState(
        ip: String,
        port: Int = LanCommandReceiver.PORT
    ): TvPlaybackHandoff? = withContext(Dispatchers.IO) {
        val reply = sendAction(ip = ip, action = "playback_state", port = port)
        reply?.let { parsePlaybackHandoffJson(it) }
    }

    suspend fun toggleTvPrivateListening(
        ip: String,
        enable: Boolean,
        port: Int = LanCommandReceiver.PORT
    ): TvPlaybackHandoff? = withContext(Dispatchers.IO) {
        val reply = sendAction(
            ip = ip,
            action = "private_listen_toggle",
            extra = mapOf("enable" to enable),
            port = port
        )
        reply?.let { parsePlaybackHandoffJson(it) }
    }

    /**
     * Đồng bộ 2 chiều Lịch sử xem + Phim yêu thích + Kênh yêu thích nội bộ qua LAN (không cần tài khoản Cloud):
     * 1. Kéo bản sao lưu từ TV (GET /api/backup) và hợp nhất không mất dữ liệu tại máy này.
     * 2. Đẩy bản đã hợp nhất trở lại TV (POST /api/backup) để cả 2 thiết bị khớp 100%.
     */
    suspend fun syncBackupWithTv(
        context: Context,
        tvIp: String,
        httpPort: Int = LanMediaServer.PORT
    ): Result<Int> = withContext(Dispatchers.IO) {
        val cleanIp = tvIp.trim()
        if (!LanMediaServer.isPrivateOrLoopbackIp(cleanIp)) {
            return@withContext Result.failure(IllegalArgumentException("Chỉ cho phép đồng bộ trong mạng LAN nội bộ"))
        }
        try {
            val client = SharedHttpClients.newClientBuilder()
                .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(5, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val backupUrl = "http://$cleanIp:$httpPort/api/backup"
            var pulledCount = 0

            val getReq = okhttp3.Request.Builder()
                .url(backupUrl)
                .header("User-Agent", "DuyTV-Sync/2.13.0")
                .build()
            client.newCall(getReq).execute().use { res ->
                if (!res.isSuccessful) {
                    return@withContext Result.failure(IllegalStateException("TV phản hồi HTTP ${res.code}"))
                }
                val remoteJson = res.body?.string().orEmpty()
                if (remoteJson.isNotBlank()) {
                    pulledCount = com.duytv.app.data.AppCacheManager.importSyncBackupJson(context, remoteJson)
                }
            }

            val mergedJson = com.duytv.app.data.AppCacheManager.exportSyncBackupJson(context)
            val postBody = mergedJson.toRequestBody("application/json; charset=utf-8".toMediaType())
            val postReq = okhttp3.Request.Builder()
                .url(backupUrl)
                .header("User-Agent", "DuyTV-Sync/2.13.0")
                .post(postBody)
                .build()
            var pushedCount = 0
            client.newCall(postReq).execute().use { res ->
                if (res.isSuccessful) {
                    val bodyStr = res.body?.string().orEmpty()
                    pushedCount = try {
                        JsonParser.parseString(bodyStr).asJsonObject.intVal("restored", 0)
                    } catch (_: Exception) { 0 }
                }
            }
            Result.success(maxOf(pulledCount, pushedCount))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Result.failure(e)
        }
    }

    private fun sendRawJsonLine(ip: String, port: Int, jsonLine: String, timeoutMs: Int): String? {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                socket.soTimeout = timeoutMs
                val writer = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
                writer.write(jsonLine + "\n")
                writer.flush()
                LanCommandReceiver.readBoundedLine(socket.getInputStream())
            }
        } catch (_: Exception) {
            null
        }
    }
}
// [/VERIFIED-GOLDEN]
