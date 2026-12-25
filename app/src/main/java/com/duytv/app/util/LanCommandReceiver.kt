package com.duytv.app.util

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import com.duytv.app.MainActivity
import com.duytv.app.service.DuyVoiceAccessibilityService
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * Máy chủ LAN siêu nhẹ (Zero-Allocation / Anti-Bloat) lắng nghe cổng TCP 8990.
 * Tiếp nhận các câu lệnh giọng nói từ Cục Voice Puck ESP32 hoặc Điện Thoại Samsung gửi qua Wi-Fi.
 * Tích hợp Partial WakeLock + WifiLock + Watchdog tự phục hồi 24/7 + Đánh thức màn hình khi nhận lệnh.
 */
object LanCommandReceiver {
    private const val TAG = "LanCommandReceiver"
    const val PORT = 8990
    const val DISCOVERY_UDP_PORT = 8991
    internal const val MAX_COMMAND_BYTES = 8192

    @Volatile
    private var serverJob: Job? = null
    @Volatile
    private var udpJob: Job? = null
    @Volatile
    private var beaconJob: Job? = null
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var udpSocket: DatagramSocket? = null
    private val connectionSemaphore = Semaphore(6)
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            Log.w(TAG, "LanCommandReceiver coroutine error (recovered): ${e.message}")
        }
    )
    @Volatile
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var wifiLock: WifiManager.WifiLock? = null
    @Volatile
    private var screenOnReceiver: BroadcastReceiver? = null
    @Volatile
    private var registeredAppContext: Context? = null

    @Synchronized
    fun start(context: Context) {
        if (serverJob != null && serverJob?.isActive == true) return
        val appCtx = context.applicationContext

        // 1. Chỉ giữ CPU & Wi-Fi thức 24/7 trên Android TV (tránh hao pin trên Điện thoại / Tablet)
        if (HardwareOptimizer.isTvDevice(appCtx)) {
            try {
                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
                if (wakeLock == null && pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DuyTV:LanCommandWakeLock").apply {
                        setReferenceCounted(false)
                        acquire(24 * 60 * 60 * 1000L) // 24h
                    }
                }
                val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                if (wifiLock == null && wm != null) {
                    val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    wifiLock = wm.createWifiLock(lockMode, "DuyTV:LanCommandWifiLock").apply {
                        setReferenceCounted(false)
                        acquire()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Không thể kích hoạt WakeLock/WifiLock: ${e.message}")
            }
        }

        serverJob = scope.launch {
            while (isActive) {
                try {
                    serverSocket = ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(PORT))
                    }
                    Log.i(TAG, "DuyTV LAN Command Receiver đang lắng nghe tại cổng TCP $PORT (24/7 Watchdog Active)")
                    while (isActive && serverSocket?.isClosed == false) {
                        val clientSocket = serverSocket?.accept() ?: break
                        if (!connectionSemaphore.tryAcquire()) {
                            try { clientSocket.close() } catch (_: Exception) {}
                            continue
                        }
                        var childJob: Job? = null
                        try {
                            childJob = launch {
                                try {
                                    handleClient(appCtx, clientSocket)
                                } finally {
                                    try { clientSocket.close() } catch (_: Exception) {}
                                }
                            }
                            childJob.invokeOnCompletion {
                                try { clientSocket.close() } catch (_: Exception) {}
                                connectionSemaphore.release()
                            }
                        } catch (t: Throwable) {
                            try { clientSocket.close() } catch (_: Exception) {}
                            if (childJob == null) connectionSemaphore.release()
                            if (t is kotlinx.coroutines.CancellationException) throw t
                        }
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.d(TAG, "ServerSocket exception: ${e.message}. Khởi động lại sau 2.5s...")
                } finally {
                    try { serverSocket?.close() } catch (_: Exception) {}
                    serverSocket = null
                }
                delay(2500)
            }
        }

        if (HardwareOptimizer.isTvDevice(appCtx) && (udpJob == null || udpJob?.isActive != true)) {
            udpJob = scope.launch {
                val buf = ByteArray(1024) // Buffer cố định 1KB — không cấp phát lặp gây GC trên TV 1.5GB RAM
                while (isActive) {
                    try {
                        val ds = DatagramSocket(null).apply {
                            reuseAddress = true
                            broadcast = true
                            soTimeout = 3000
                            bind(InetSocketAddress(DISCOVERY_UDP_PORT))
                        }
                        udpSocket = ds
                        Log.i(TAG, "DuyTV UDP Auto-Discovery đang lắng nghe tại cổng $DISCOVERY_UDP_PORT")
                        sendUdpAnnouncePacket(appCtx, ds)
                        while (isActive && !ds.isClosed) {
                            try {
                                val packet = DatagramPacket(buf, buf.size)
                                ds.receive(packet)
                                val senderIp = packet.address?.hostAddress
                                if (!LanMediaServer.isPrivateOrLoopbackIp(senderIp)) continue
                                val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                                if (msg.contains("DUYTV_DISCOVER", ignoreCase = true) ||
                                    msg.contains("\"discover\"", ignoreCase = true) ||
                                    msg.equals("PING", ignoreCase = true)
                                ) {
                                    val replyBytes = buildDeviceInfoJson(appCtx).toString().toByteArray(Charsets.UTF_8)
                                    ds.send(DatagramPacket(replyBytes, replyBytes.size, packet.address, packet.port))
                                } else if (msg.startsWith("__RADAR__:")) {
                                    val ack = Esp32HardwareBridge.handleRadarPacket(appCtx, msg, senderIp.orEmpty())
                                    val ackBytes = ack.toByteArray(Charsets.UTF_8)
                                    ds.send(DatagramPacket(ackBytes, ackBytes.size, packet.address, packet.port))
                                }
                            } catch (_: java.net.SocketTimeoutException) {
                                // Tiếp tục vòng lặp kiểm tra isActive
                            }
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.d(TAG, "UDP discovery exception: ${e.message}. Thử lại sau 4s...")
                    } finally {
                        try { udpSocket?.close() } catch (_: Exception) {}
                        udpSocket = null
                    }
                    delay(4000)
                }
            }
        }

        if (HardwareOptimizer.isTvDevice(appCtx) && (beaconJob == null || beaconJob?.isActive != true)) {
            beaconJob = scope.launch {
                while (isActive) {
                    sendHubRegistrationBeacon(appCtx)
                    delay(25_000L)
                }
            }
            if (screenOnReceiver == null) {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(ctx: Context?, intent: Intent?) {
                        if (intent?.action == Intent.ACTION_SCREEN_ON) {
                            scope.launch {
                                sendHubRegistrationBeacon(appCtx)
                                sendUdpAnnouncePacket(appCtx, udpSocket)
                            }
                        }
                    }
                }
                try {
                    ContextCompat.registerReceiver(
                        appCtx,
                        receiver,
                        IntentFilter(Intent.ACTION_SCREEN_ON),
                        ContextCompat.RECEIVER_NOT_EXPORTED
                    )
                    screenOnReceiver = receiver
                    registeredAppContext = appCtx
                } catch (_: Exception) {}
            }
        }
    }

    internal fun resolveGatewayIp(context: Context): String {
        try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
            if (cm != null) {
                val nets = listOfNotNull(cm.activeNetwork) + cm.allNetworks.toList()
                for (net in nets.distinct()) {
                    val caps = cm.getNetworkCapabilities(net) ?: continue
                    if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) &&
                        !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                    ) continue
                    val lp = cm.getLinkProperties(net) ?: continue
                    val gw = lp.routes
                        .mapNotNull { it.gateway }
                        .filterIsInstance<java.net.Inet4Address>()
                        .firstOrNull { !it.isLoopbackAddress && !it.isAnyLocalAddress }
                        ?.hostAddress
                    if (!gw.isNullOrBlank()) return gw
                }
            }
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val gw = wm?.dhcpInfo?.gateway ?: 0
            if (gw != 0) {
                return "${gw and 0xFF}.${(gw shr 8) and 0xFF}.${(gw shr 16) and 0xFF}.${(gw shr 24) and 0xFF}"
            }
        } catch (_: Exception) {}
        return ""
    }

    private fun resolveLocalLanIp(): String {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    val ip = addr.hostAddress.orEmpty()
                    if (!addr.isLoopbackAddress && !ip.contains(':') && LanMediaServer.isPrivateOrLoopbackIp(ip)) {
                        return ip
                    }
                }
            }
            ""
        } catch (_: Exception) {
            ""
        }
    }

    internal fun buildDeviceInfoJson(context: Context): JSONObject {
        val identity = HardwareOptimizer.getDeviceIdentity(context)
        val versionName = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "2.8.6"
        } catch (_: Exception) { "2.8.6" }
        return JSONObject().apply {
            put("status", "ok")
            put("app", "DuyTV")
            put("version", versionName)
            put("id", identity.deviceId)
            put("name", identity.displayName)
            put("auto_name", identity.autoName)
            put("custom_name", identity.customName)
            put("brand", identity.brand)
            put("model", identity.model)
            put("device_type", identity.formFactor)
            put("soc", identity.socName)
            put("ram_mb", identity.totalRamMb)
            put("low_ram", identity.isLowRam)
            put("ip", resolveLocalLanIp())
            put("port", PORT)
            put("udp_discovery_port", DISCOVERY_UDP_PORT)
            put("http_port", 8888)
            put("volume_percent", VoiceIntentHelper.getSystemVolumePercent(context))
            put("default_assistant", com.duytv.app.service.AssistantRoleHelper.isDefaultAssistant(context))
            put("accessibility_connected", DuyVoiceAccessibilityService.isServiceConnected())
        }
    }

    internal fun buildPlaybackStateJson(): JSONObject {
        return JSONObject().apply {
            put("status", "ok")
            put("is_playing", MainActivity.isVideoActivelyPlaying)
            put("slug", MainActivity.activePlaybackSlug)
            put("title", MainActivity.activePlaybackTitle)
            put("episode", MainActivity.activePlaybackEpisode)
            put("stream_url", MainActivity.activePlaybackStreamUrl)
            put("poster_url", MainActivity.activePlaybackPosterUrl.orEmpty())
            put("is_live", MainActivity.activePlaybackIsLive)
            put("position_ms", MainActivity.activePlaybackPositionMs)
            put("duration_ms", MainActivity.activePlaybackDurationMs)
        }
    }

    private fun sendUdpAnnouncePacket(context: Context, existingSocket: DatagramSocket?) {
        try {
            val payload = buildDeviceInfoJson(context).put("event", "duytv_announce").toString().toByteArray(Charsets.UTF_8)
            val bcastAddr = InetAddress.getByName("255.255.255.255")
            val packet = DatagramPacket(payload, payload.size, bcastAddr, DISCOVERY_UDP_PORT)
            if (existingSocket != null && !existingSocket.isClosed) {
                existingSocket.send(packet)
            } else {
                DatagramSocket().use { s ->
                    s.broadcast = true
                    s.send(packet)
                }
            }
        } catch (_: Exception) {}
    }

    fun announceDevicePresence(context: Context) {
        val appCtx = context.applicationContext
        scope.launch {
            sendHubRegistrationBeacon(appCtx)
            sendUdpAnnouncePacket(appCtx, udpSocket)
        }
    }

    private fun sendHubRegistrationBeacon(context: Context) {
        var conn: java.net.HttpURLConnection? = null
        try {
            val gw = resolveGatewayIp(context)
            if (gw.isBlank()) return
            val identity = HardwareOptimizer.getDeviceIdentity(context)
            val encName = java.net.URLEncoder.encode(identity.displayName, "UTF-8")
            val encModel = java.net.URLEncoder.encode(identity.model, "UTF-8")
            val encBrand = java.net.URLEncoder.encode(identity.brand, "UTF-8")
            val encType = java.net.URLEncoder.encode(identity.formFactor, "UTF-8")
            val url = "http://$gw:8996/register?id=${identity.deviceId}&name=$encName&model=$encModel&brand=$encBrand&type=$encType&ram=${identity.totalRamMb}&port=$PORT&http_port=8888"
            conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 1500
                readTimeout = 1500
                requestMethod = "GET"
            }
            val code = conn.responseCode
            try { (if (code in 200..299) conn.inputStream else conn.errorStream)?.close() } catch (_: Exception) {}
        } catch (_: Exception) {
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    internal fun readBoundedLine(input: InputStream, maxBytes: Int = MAX_COMMAND_BYTES): String? {
        val bis = if (input is java.io.BufferedInputStream) input else java.io.BufferedInputStream(input, 1024)
        val baos = ByteArrayOutputStream(256)
        var overflow = false
        while (true) {
            val b = bis.read()
            if (b == -1) break
            if (b == '\n'.code) break
            if (b != '\r'.code) {
                if (baos.size() >= maxBytes) {
                    overflow = true
                    break
                }
                baos.write(b)
            }
        }
        if (overflow || baos.size() == 0) return null
        return baos.toString("UTF-8")
    }

    internal fun shouldWakeScreenForPayload(action: String?, rawText: String): Boolean {
        val act = action?.lowercase().orEmpty()
        if (act == "ping" || act == "info" || act == "discover" || act == "rename" ||
            act == "playback_state" || act == "system_diag" || act == "private_listen_toggle"
        ) {
            return false
        }
        if (act == "cast_image" || act == "cast_photo" || act == "cast_video" ||
            act == "handoff_play" || act == "notify" || act == "family_hud"
        ) {
            return true
        }
        val clean = rawText.trim().lowercase()
        if (clean.isBlank()) return false
        val isSleepCommand = clean.contains("tắt tivi") ||
            clean.contains("tắt tv") ||
            clean.contains("tắt màn hình") ||
            clean.contains("đi ngủ") ||
            clean.contains("power off") ||
            clean == "sleep"
        return !isSleepCommand
    }

    private fun handleClient(context: Context, socket: Socket) {
        try {
            socket.soTimeout = 3000
            if (!LanMediaServer.isPrivateOrLoopbackIp(socket.inetAddress?.hostAddress)) {
                return
            }
            val writer = OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8)
            val line = readBoundedLine(socket.getInputStream())
            if (!line.isNullOrBlank()) {
                val trimmedLine = line.trim()
                val looksLikeHttp = trimmedLine.startsWith("GET ") || trimmedLine.startsWith("POST ") ||
                    trimmedLine.startsWith("HEAD ") || trimmedLine.startsWith("PUT ") || trimmedLine.startsWith("OPTIONS ")
                if (looksLikeHttp) return
                val json = try { JSONObject(trimmedLine) } catch (_: Exception) { null }
                if (json == null && trimmedLine.startsWith("{")) {
                    writer.write(JSONObject().put("status", "error").put("message", "Malformed JSON").toString() + "\n")
                    writer.flush()
                    return
                }
                val action = json?.optString("action")?.lowercase()
                val rawText = if (action in listOf(
                        "ping", "info", "discover", "rename", "cast_image", "cast_photo", "cast_video",
                        "handoff_play", "playback_state", "private_listen_toggle", "system_diag", "notify", "family_hud"
                    )) {
                    ""
                } else {
                    json?.optString("raw_text")?.takeIf { it.isNotBlank() }
                        ?: json?.optString("command")?.takeIf { it.isNotBlank() }
                        ?: trimmedLine
                }

                // Chỉ đánh thức màn hình sau khi xác nhận nguồn LAN và lệnh hợp lệ (không tự bật màn hình khi quét ping/info hoặc lệnh tắt TV)
                if (shouldWakeScreenForPayload(action, rawText)) {
                    wakeUpScreenIfAsleep(context)
                }

                when (action) {
                    "ping", "info", "discover", "system_diag" -> {
                        writer.write(buildDeviceInfoJson(context).toString() + "\n")
                    }
                    "playback_state" -> {
                        writer.write(buildPlaybackStateJson().toString() + "\n")
                    }
                    "handoff_play" -> {
                        val url = json?.optString("stream_url").orEmpty().ifBlank { json?.optString("url").orEmpty() }
                        val title = json?.optString("title").orEmpty().ifBlank { "Tiếp tục xem từ Điện thoại" }
                        val episode = json?.optString("episode").orEmpty().ifBlank { "TIẾP TỤC XEM" }
                        val slug = json?.optString("slug").orEmpty()
                        val poster = json?.optString("poster_url").orEmpty().ifBlank { null }
                        val posMs = json?.optLong("position_ms", 0L) ?: 0L
                        if (LanMediaServer.isSafeCastMediaUrl(url)) {
                            MainActivity.openHandoffPlayer(context, slug, title, episode, url, poster, posMs)
                            MainActivity.showFamilyNotification("📲 Đang chiếu tiếp: $title")
                            writer.write(JSONObject().put("status", "ok").put("action", "handoff_play").put("title", title).put("position_ms", posMs).toString() + "\n")
                        } else {
                            writer.write(JSONObject().put("status", "error").put("message", "Invalid or unsupported stream_url").toString() + "\n")
                        }
                    }
                    "private_listen_toggle" -> {
                        val enable = json?.optBoolean("enable", true) ?: true
                        try {
                            val am = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                            if (am != null) {
                                val adj = if (enable) android.media.AudioManager.ADJUST_MUTE else android.media.AudioManager.ADJUST_UNMUTE
                                am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, adj, android.media.AudioManager.FLAG_SHOW_UI)
                            } else {
                                VoiceIntentHelper.toggleSystemMute(context)
                            }
                        } catch (_: Exception) {}
                        MainActivity.showFamilyNotification(
                            if (enable) "🎧 Đã tắt loa TV — đang phát sang tai nghe Điện thoại"
                            else "🔊 Đã bật lại âm thanh loa TV"
                        )
                        writer.write(buildPlaybackStateJson().put("action", "private_listen_toggle").put("tv_muted", enable).toString() + "\n")
                    }
                    "rename" -> {
                        val newName = json?.optString("name")?.trim().orEmpty()
                        if (newName.isNotBlank()) {
                            val saved = HardwareOptimizer.saveCustomDeviceName(context, newName)
                            announceDevicePresence(context)
                            writer.write(buildDeviceInfoJson(context).put("action", "rename").put("name", saved).toString() + "\n")
                        } else {
                            writer.write(JSONObject().put("status", "error").put("message", "Missing name").toString() + "\n")
                        }
                    }
                    "cast_image", "cast_photo" -> {
                        val url = json?.optString("url").orEmpty()
                        val title = json?.optString("title", "Ảnh từ điện thoại").orEmpty().ifBlank { "Ảnh từ điện thoại" }
                        if (LanMediaServer.isSafeCastMediaUrl(url)) {
                            MainActivity.openCastPhoto(url, title, context)
                            writer.write(JSONObject().put("status", "ok").put("action", "cast_image").put("url", url).toString() + "\n")
                        } else {
                            writer.write(JSONObject().put("status", "error").put("message", "Invalid or unsupported url").toString() + "\n")
                        }
                    }
                    "cast_video" -> {
                        val url = json?.optString("url").orEmpty()
                        val title = json?.optString("title", "Video từ điện thoại").orEmpty().ifBlank { "Video từ điện thoại" }
                        if (LanMediaServer.isSafeCastMediaUrl(url)) {
                            MainActivity.openCastVideo(url, title, context)
                            writer.write(JSONObject().put("status", "ok").put("action", "cast_video").put("url", url).toString() + "\n")
                        } else {
                            writer.write(JSONObject().put("status", "error").put("message", "Invalid or unsupported url").toString() + "\n")
                        }
                    }
                    "notify", "family_hud" -> {
                        val msg = json.optString("message").ifBlank { json.optString("msg") }
                        if (msg.isNotBlank()) {
                            MainActivity.showFamilyNotification(msg)
                            writer.write(JSONObject().put("status", "ok").put("action", "notify").put("message", msg).toString() + "\n")
                        } else {
                            writer.write(JSONObject().put("status", "error").put("message", "Missing message").toString() + "\n")
                        }
                    }
                    "tv_home" -> {
                        val wentHome = DuyVoiceAccessibilityService.performTvGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)
                        if (!wentHome) {
                            try {
                                val home = Intent(Intent.ACTION_MAIN).apply {
                                    addCategory(Intent.CATEGORY_HOME)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                                }
                                context.startActivity(home)
                            } catch (_: Exception) {}
                        }
                        writer.write(JSONObject().put("status", "ok").put("action", "tv_home").toString() + "\n")
                    }
                    "volume_key" -> {
                        val keycode = json?.optInt("keycode", 0) ?: 0
                        val isUp = keycode == 24 || rawText.contains("tăng", ignoreCase = true) || rawText.contains("to", ignoreCase = true)
                        VoiceIntentHelper.adjustSystemVolume(context, isUp)
                        writer.write(JSONObject().put("status", "ok").put("action", "volume_key").toString() + "\n")
                    }
                    "open_youtube", "play_youtube" -> {
                        val q = json?.optString("query").orEmpty().ifBlank { rawText }
                        if (q.isBlank() || action == "open_youtube") {
                            VoiceIntentHelper.launchAppByQuery(context, "youtube")
                        } else {
                            VoiceIntentHelper.launchYouTubeSearch(context, q)
                        }
                        writer.write(JSONObject().put("status", "ok").put("action", action).toString() + "\n")
                    }
                    "open_youtube_music" -> {
                        VoiceIntentHelper.launchAppByQuery(context, "youtube music")
                        writer.write(JSONObject().put("status", "ok").put("action", "open_youtube_music").toString() + "\n")
                    }
                    "open_app" -> {
                        val target = json?.optString("target").orEmpty().ifBlank { rawText }
                        if (target.isNotBlank()) VoiceIntentHelper.launchAppByQuery(context, target)
                        writer.write(JSONObject().put("status", "ok").put("action", "open_app").toString() + "\n")
                    }
                    else -> {
                        if (rawText.isNotBlank()) {
                            Log.i(TAG, "Nhận lệnh Wi-Fi nội bộ: '$rawText'")
                            MainActivity.executeRemoteCommand(rawText, context)
                        }
                        writer.write(JSONObject().put("status", "ok").put("command", rawText).toString() + "\n")
                    }
                }
                writer.flush()
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun wakeUpScreenIfAsleep(context: Context) {
        try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            if (!pm.isInteractive) {
                @Suppress("DEPRECATION")
                val screenLock = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                    "DuyTV:ScreenInstantWakeUp"
                )
                screenLock.acquire(3000)
                screenLock.release()
                Log.i(TAG, "Đã đánh thức màn hình TV từ chế độ Standby!")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Không thể đánh thức màn hình: ${e.message}")
        }
    }

    @Synchronized
    fun stop() {
        beaconJob?.cancel()
        beaconJob = null
        udpJob?.cancel()
        udpJob = null
        try {
            udpSocket?.close()
        } catch (_: Exception) {}
        udpSocket = null
        try {
            screenOnReceiver?.let { registeredAppContext?.unregisterReceiver(it) }
        } catch (_: Exception) {}
        screenOnReceiver = null
        registeredAppContext = null
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null
        serverJob?.cancel()
        serverJob = null
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {}
        wakeLock = null
        wifiLock = null
    }
}
