package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Động Cơ Truyền & Điều Khiển TV Không Dây Qua Wi-Fi (Wireless Wi-Fi Cast & Flagship 2026 Companion):
 * - Hợp nhất 3 giao thức không dây cho mọi TV hiện đại:
 *   1) DuyTV Direct Wi-Fi Beam (:8888) — Giải mã 4K60 HDR gốc trên TV, độ trễ <20ms, hỗ trợ Remote/Voice/Keyboard/Clip/Notify.
 *   2) Google Cast Built-in (:8008 + mDNS _googlecast._tcp) — Tự tìm mọi Google TV / SHIELD / Sharp / Sony / TCL trên Wi-Fi Mesh.
 *   3) System Wireless Display (Smart View / Wireless DeX / Cast) + DLNA UPnP AVTransport (SOAP XML) cho TV Samsung/LG/Sony.
 * - Giải quyết dứt điểm bài toán nhiễu mic gần loa TV: Điện thoại nằm trên ghế sofa (cách miệng 15cm)
 *   bắn lệnh giọng nói & bàn phím qua Wi-Fi sang TV mà không cần dây HDMI!
 */
object WirelessTvCastEngine {
    private const val TAG = "WirelessTvCastEngine"
    private const val PREFS = "duybox_wireless_tv_prefs"
    private const val KEY_TARGET_IP = "active_target_tv_ip"
    private const val KEY_TARGET_NAME = "active_target_tv_name"
    private const val KEY_REMEMBERED_IPS = "remembered_tv_ips"

    const val LOCAL_HOST_IP = "127.0.0.1"

    private val fastProbeClient = OkHttpClient.Builder()
        .connectTimeout(420, TimeUnit.MILLISECONDS)
        .readTimeout(700, TimeUnit.MILLISECONDS)
        .callTimeout(950, TimeUnit.MILLISECONDS)
        .build()

    private val actionClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(4500, TimeUnit.MILLISECONDS)
        .callTimeout(6000, TimeUnit.MILLISECONDS)
        .build()

    data class WirelessTvDevice(
        val ip: String,
        val name: String,
        val duyTvOnline: Boolean,
        val googleCastReady: Boolean,
        val nowPlayingTitle: String = "",
        val isPlaying: Boolean = false,
        val availableServers: List<String> = emptyList()
    ) {
        val isLocal: Boolean get() = ip == LOCAL_HOST_IP
        fun protocolBadge(): String = when {
            isLocal -> "Cục bộ (HDMI/DeX)"
            duyTvOnline && googleCastReady -> "DuyTV Wi-Fi + Google Cast"
            duyTvOnline -> "DuyTV Wi-Fi :8888"
            googleCastReady -> "Google Cast :8008"
            else -> "Wi-Fi TV"
        }
    }

    fun getActiveTargetIp(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_IP, LOCAL_HOST_IP).orEmpty().ifBlank { LOCAL_HOST_IP }

    fun getActiveTargetName(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_NAME, "Máy Cục Bộ (HDMI)").orEmpty().ifBlank { "Máy Cục Bộ (HDMI)" }

    fun setActiveTarget(context: Context, ip: String, name: String) {
        val cleanIp = ip.trim().ifBlank { LOCAL_HOST_IP }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val remembered = getRememberedIps(context).toMutableSet()
        if (cleanIp != LOCAL_HOST_IP) remembered.add(cleanIp)
        prefs.edit()
            .putString(KEY_TARGET_IP, cleanIp)
            .putString(KEY_TARGET_NAME, name.trim().ifBlank { cleanIp })
            .putStringSet(KEY_REMEMBERED_IPS, remembered)
            .apply()
    }

    fun getRememberedIps(context: Context): Set<String> {
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_REMEMBERED_IPS, emptySet()).orEmpty()
        return saved + setOf("192.168.1.218", "192.168.1.170")
    }

    fun parseEurekaDeviceName(jsonRaw: String): String? {
        return try {
            JSONObject(jsonRaw).optString("name", "").trim().takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    fun escapeXml(raw: String): String {
        return raw
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    /**
     * Tạo gói SOAP XML chuẩn DLNA UPnP AVTransport SetAVTransportURI để đẩy link video 4K
     * sang bất kỳ Smart TV nào (Samsung Tizen, LG webOS, Sony, Android TV) không cần cài app.
     */
    fun buildDlnaSetAvTransportEnvelope(mediaUrl: String, title: String = "DuyBox Ultra Cast"): String {
        val safeUrl = escapeXml(mediaUrl.trim())
        val safeTitle = escapeXml(title.trim().ifBlank { "DuyBox Ultra Cast" })
        val didl = escapeXml(
            "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
                "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
                "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
                "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
                "<dc:title>$safeTitle</dc:title>" +
                "<upnp:class>object.item.videoItem</upnp:class>" +
                "<res protocolInfo=\"http-get:*:video/mp4:*\">$safeUrl</res>" +
                "</item></DIDL-Lite>"
        )
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body>" +
            "<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
            "<InstanceID>0</InstanceID>" +
            "<CurrentURI>$safeUrl</CurrentURI>" +
            "<CurrentURIMetaData>$didl</CurrentURIMetaData>" +
            "</u:SetAVTransportURI>" +
            "</s:Body></s:Envelope>"
    }

    fun getLocalIpv4SubnetPrefix(context: Context): String? {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
            val ipv4 = lp.linkAddresses.map { it.address }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress }
                ?.hostAddress ?: return null
            val parts = ipv4.split(".")
            if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}" else null
        } catch (_: Exception) {
            null
        }
    }

    private fun probeSingleHost(ip: String): WirelessTvDevice? {
        var duyOnline = false
        var title = ""
        var playing = false
        val servers = mutableListOf<String>()
        var castReady = false
        var castName: String? = null

        try {
            val req = Request.Builder().url("http://$ip:8888/api/status").get().build()
            fastProbeClient.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    val j = JSONObject(res.body?.string().orEmpty())
                    if (j.optString("status") == "ok") {
                        duyOnline = true
                        title = j.optString("title", "")
                        playing = j.optBoolean("playing", false)
                        val arr = j.optJSONArray("available_servers")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val s = arr.optString(i, "").trim()
                                if (s.isNotEmpty()) servers.add(s)
                            }
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        if (ip != LOCAL_HOST_IP) {
            try {
                val req = Request.Builder().url("http://$ip:8008/setup/eureka_info").get().build()
                fastProbeClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        castReady = true
                        castName = parseEurekaDeviceName(res.body?.string().orEmpty())
                    }
                }
            } catch (_: Exception) {}
        }

        if (!duyOnline && !castReady) return null
        val displayName = when {
            ip == LOCAL_HOST_IP -> "Máy Cục Bộ (DuyTV)"
            !castName.isNullOrBlank() -> castName!!
            else -> "DuyTV ($ip)"
        }
        return WirelessTvDevice(
            ip = ip,
            name = displayName,
            duyTvOnline = duyOnline,
            googleCastReady = castReady,
            nowPlayingTitle = title,
            isPlaying = playing,
            availableServers = servers
        )
    }

    /**
     * Quét tự động mọi Tivi / TV Box trên cùng mạng Wi-Fi (kể cả Router Mesh phụ):
     * Kết hợp mDNS `_googlecast._tcp.` + kiểm tra song song các IP đã lưu & dải LAN hiện tại.
     */
    suspend fun discoverWirelessTvs(context: Context): List<WirelessTvDevice> = withContext(Dispatchers.IO) {
        val discoveredIps = ConcurrentHashMap.newKeySet<String>()
        discoveredIps.add(LOCAL_HOST_IP)
        discoveredIps.addAll(getRememberedIps(context))

        // 1. Khám phá mDNS Google Cast trong 1.2 giây
        val nsd = try {
            context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        } catch (_: Exception) {
            null
        }
        var discoveryListener: NsdManager.DiscoveryListener? = null
        if (nsd != null) {
            discoveryListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    try {
                        @Suppress("DEPRECATION")
                        nsd.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val host = serviceInfo.host?.hostAddress
                                if (!host.isNullOrBlank()) discoveredIps.add(host)
                            }
                        })
                    } catch (_: Exception) {}
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            try {
                nsd.discoverServices("_googlecast._tcp.", NsdManager.PROTOCOL_DNS_SD, discoveryListener)
                delay(1200L)
            } catch (e: Exception) {
                Log.w(TAG, "mDNS scan skipped: ${e.message}")
            } finally {
                try {
                    nsd.stopServiceDiscovery(discoveryListener)
                } catch (_: Exception) {}
            }
        }

        // 2. Thăm dò song song danh sách IP đã biết + quét nhanh dải LAN (nếu chưa tìm thấy TV Wi-Fi nào)
        val initialFound = coroutineScope {
            discoveredIps.map { ip -> async { probeSingleHost(ip) } }.awaitAll().filterNotNull()
        }
        val hasWifiTv = initialFound.any { !it.isLocal }
        val extraFound = if (!hasWifiTv) {
            val prefix = getLocalIpv4SubnetPrefix(context)
            if (prefix != null) {
                coroutineScope {
                    (2..254).map { host -> "$prefix.$host" }
                        .filter { it !in discoveredIps }
                        .chunked(48)
                        .flatMap { batch ->
                            batch.map { ip -> async { probeSingleHost(ip) } }.awaitAll().filterNotNull()
                        }
                }
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        (initialFound + extraFound)
            .distinctBy { it.ip }
            .sortedWith(compareByDescending<WirelessTvDevice> { !it.isLocal && it.duyTvOnline }
                .thenByDescending { it.duyTvOnline }
                .thenByDescending { it.googleCastReady })
    }

    suspend fun pollActiveTvStatus(context: Context): CecAndTvControlBridge.DuyTvLiveStatus =
        withContext(Dispatchers.IO) {
            val ip = getActiveTargetIp(context)
            try {
                val req = Request.Builder().url("http://$ip:8888/api/status").get().build()
                fastProbeClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@withContext CecAndTvControlBridge.DuyTvLiveStatus()
                    val j = JSONObject(res.body?.string().orEmpty())
                    val servers = mutableListOf<String>()
                    val arr = j.optJSONArray("available_servers")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val s = arr.optString(i, "").trim()
                            if (s.isNotEmpty()) servers.add(s)
                        }
                    }
                    CecAndTvControlBridge.DuyTvLiveStatus(
                        online = j.optString("status") == "ok",
                        playing = j.optBoolean("playing", false),
                        title = j.optString("title", ""),
                        episode = j.optString("episode", ""),
                        screen = j.optString("screen", ""),
                        availableServers = servers
                    )
                }
            } catch (_: Exception) {
                CecAndTvControlBridge.DuyTvLiveStatus()
            }
        }

    suspend fun sendCommandToActiveTv(context: Context, command: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val ip = getActiveTargetIp(context)
            val name = getActiveTargetName(context)
            val body = JSONObject().put("command", command).toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            try {
                val req = Request.Builder().url("http://$ip:8888/api/command").post(body).build()
                val ok = actionClient.newCall(req).execute().use { it.isSuccessful }
                if (ok) {
                    return@withContext true to "📡 Đã gửi sang $name: \"$command\""
                }
            } catch (e: Exception) {
                Log.w(TAG, "Wi-Fi command to $ip failed: ${e.message}")
            }
            if (ip == LOCAL_HOST_IP) {
                val launched = CecAndTvControlBridge.launchDuyTvApp(context)
                return@withContext launched to if (launched) "📺 Đang mở DuyTV cục bộ..." else "⚠️ Chưa cài DuyTV cục bộ"
            }
            false to "⚠️ Không kết nối được $name ($ip:8888) — hãy mở DuyTV trên Tivi trước."
        }

    /**
     * Phóng trực tiếp link phim/stream 4K (HLS .m3u8 / MP4) từ điện thoại sang TV qua Wi-Fi
     * (Ưu tiên DuyTV :8888/api/cast_video -> Dự phòng DLNA UPnP AVTransport).
     */
    suspend fun castVideoUrlToActiveTv(
        context: Context,
        mediaUrl: String,
        title: String = "Video từ Điện Thoại"
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanUrl = mediaUrl.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext false to "⚠️ Link video phải bắt đầu bằng http:// hoặc https://"
        }
        val ip = getActiveTargetIp(context)
        val name = getActiveTargetName(context)
        val payload = JSONObject()
            .put("url", cleanUrl)
            .put("title", title)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        try {
            val req = Request.Builder().url("http://$ip:8888/api/cast_video").post(payload).build()
            val ok = actionClient.newCall(req).execute().use { it.isSuccessful }
            if (ok) return@withContext true to "🎬 Đã phát 4K không dây lên $name!"
        } catch (_: Exception) {}

        // Fallback DLNA UPnP AVTransport
        try {
            val soap = buildDlnaSetAvTransportEnvelope(cleanUrl, title)
                .toRequestBody("text/xml; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url("http://$ip:8888/upnp/control/AVTransport")
                .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"")
                .post(soap)
                .build()
            val ok = actionClient.newCall(req).execute().use { it.isSuccessful }
            if (ok) return@withContext true to "📡 Đã chiếu DLNA sang $name!"
        } catch (_: Exception) {}

        false to "⚠️ Không phóng được link sang $name ($ip:8888)."
    }

    /**
     * Gửi thông báo gia đình chạy ngang màn hình Tivi (học Apple TV / Google Home Broadcast).
     */
    suspend fun sendFamilyBroadcastToActiveTv(context: Context, message: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val clean = message.trim()
            if (clean.isEmpty()) return@withContext false to "⚠️ Chưa nhập nội dung thông báo."
            val ip = getActiveTargetIp(context)
            val name = getActiveTargetName(context)
            val payload = JSONObject().put("message", clean).toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            try {
                val req = Request.Builder().url("http://$ip:8888/api/notify").post(payload).build()
                val ok = actionClient.newCall(req).execute().use { it.isSuccessful }
                if (ok) return@withContext true to "📢 Đã phát thông báo lên $name!"
            } catch (_: Exception) {}
            false to "⚠️ Không gửi được thông báo tới $name ($ip:8888)."
        }

    /**
     * Mở nhanh trình chiếu không dây gốc của máy (Samsung Smart View / Wireless DeX / Android Cast).
     */
    fun openSystemWirelessCastOrSmartView(context: Context): String {
        val candidates = listOf(
            Intent("com.samsung.wfd.LAUNCH_WFD_PICKER_DLG").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("android.settings.WIFI_DISPLAY_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return "📡 Đã mở trình chiếu không dây (Smart View / Wireless Cast)!"
            } catch (_: Exception) {}
        }
        return "⚠️ Kéo thanh thông báo xuống để mở Smart View / Truyền màn hình."
    }
}
