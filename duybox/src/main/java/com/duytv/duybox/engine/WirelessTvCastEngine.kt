package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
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
    private const val KEY_TARGET_DLNA_URL = "active_target_dlna_url"
    private const val KEY_REMEMBERED_IPS = "remembered_tv_ips"
    private const val KEY_ASK_TV_BEFORE_CAST = "ask_tv_before_cast"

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
        val dlnaControlUrl: String? = null,
        val nowPlayingTitle: String = "",
        val isPlaying: Boolean = false,
        val availableServers: List<String> = emptyList()
    ) {
        val isLocal: Boolean get() = ip == LOCAL_HOST_IP
        val hasDlna: Boolean get() = !dlnaControlUrl.isNullOrBlank()
        fun protocolBadge(): String = when {
            isLocal -> "Cục bộ (HDMI/DeX)"
            duyTvOnline && googleCastReady && hasDlna -> "DuyTV + Cast + DLNA"
            duyTvOnline && googleCastReady -> "DuyTV Wi-Fi + Google Cast"
            duyTvOnline -> "DuyTV Wi-Fi :8888"
            hasDlna && googleCastReady -> "Zero-App DLNA + Cast"
            hasDlna -> "Zero-App Smart TV (DLNA)"
            googleCastReady -> "Google Cast :8008"
            else -> "Wi-Fi TV"
        }
    }

    fun getActiveTargetIp(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_IP, LOCAL_HOST_IP).orEmpty().ifBlank { LOCAL_HOST_IP }

    fun getActiveTargetName(context: Context): String {
        val ip = getActiveTargetIp(context)
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_NAME, "Máy này").orEmpty().ifBlank { "Máy này" }
        return friendlyTvName(ip, raw)
    }

    /**
     * Đổi mã kỹ thuật khó hiểu (vd: AQUOS-4KTVX17) sang tên tiếng Việt thân thiện dễ nhận biết ngay lập tức.
     */
    fun friendlyTvName(ip: String, rawName: String): String {
        val cleanIp = ip.trim()
        val cleanRaw = rawName.trim()
        if (cleanIp == LOCAL_HOST_IP) return "Máy này"
        if (cleanRaw.contains("AQUOS", ignoreCase = true) ||
            cleanRaw.contains("SHARP", ignoreCase = true) ||
            cleanIp == "192.168.1.170"
        ) {
            return "Tivi SHARP"
        }
        if (cleanRaw.contains("SHIELD", ignoreCase = true) || cleanIp == "192.168.1.218") {
            return "SHIELD TV"
        }
        return cleanRaw.ifBlank { "Tivi ($cleanIp)" }
    }

    data class LinkedTvQuickStatus(
        val ip: String,
        val friendlyName: String,
        val reachable: Boolean,
        val duyTvOnline: Boolean,
        val playing: Boolean = false,
        val nowPlayingTitle: String = ""
    )

    /**
     * Thăm dò nhanh (<450ms song song) trạng thái kết nối thực tế của các Tivi trong nhà để hiển thị đèn 🟢/⚪ trực tiếp trên thanh chọn TV.
     */
    suspend fun pollKnownTvsQuickStatus(context: Context): List<LinkedTvQuickStatus> = withContext(Dispatchers.IO) {
        val ips = linkedSetOf("192.168.1.218", "192.168.1.170")
        ips.addAll(getRememberedIps(context).filter { it != LOCAL_HOST_IP })
        val activeIp = getActiveTargetIp(context)
        if (activeIp != LOCAL_HOST_IP) ips.add(activeIp)

        coroutineScope {
            ips.map { ip ->
                async {
                    val probed = probeSingleHost(ip)
                    LinkedTvQuickStatus(
                        ip = ip,
                        friendlyName = friendlyTvName(ip, probed?.name.orEmpty()),
                        reachable = probed != null,
                        duyTvOnline = probed?.duyTvOnline == true,
                        playing = probed?.isPlaying == true,
                        nowPlayingTitle = probed?.nowPlayingTitle.orEmpty()
                    )
                }
            }.awaitAll()
        }
    }

    fun getActiveTargetDlnaUrl(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_DLNA_URL, null)?.takeIf { it.isNotBlank() }

    fun setActiveTarget(context: Context, ip: String, name: String, dlnaControlUrl: String? = null) {
        val cleanIp = ip.trim().ifBlank { LOCAL_HOST_IP }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val remembered = getRememberedIps(context).toMutableSet()
        if (cleanIp != LOCAL_HOST_IP) remembered.add(cleanIp)
        prefs.edit()
            .putString(KEY_TARGET_IP, cleanIp)
            .putString(KEY_TARGET_NAME, name.trim().ifBlank { cleanIp })
            .putString(KEY_TARGET_DLNA_URL, dlnaControlUrl.orEmpty().trim())
            .putStringSet(KEY_REMEMBERED_IPS, remembered)
            .apply()
    }

    fun getRememberedIps(context: Context): Set<String> {
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_REMEMBERED_IPS, emptySet()).orEmpty()
        return saved + setOf("192.168.1.218", "192.168.1.170")
    }

    fun rememberDiscoveredIps(context: Context, ips: Collection<String>) {
        val valid = ips.map { it.trim() }.filter { it.isNotEmpty() && it != LOCAL_HOST_IP }
        if (valid.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val merged = getRememberedIps(context).toMutableSet().apply { addAll(valid) }
        prefs.edit().putStringSet(KEY_REMEMBERED_IPS, merged).apply()
    }

    /**
     * Mặc định BẬT "Hỏi truyền vào Tivi nào khi bấm nội dung" (chuẩn YouTube / Smart View).
     * Nếu người dùng chọn "Ghi nhớ Tivi này", lần sau sẽ truyền thẳng — TRỪ KHI Tivi đó đang tắt/mất kết nối
     * thì hệ thống tự động bật lại bảng chọn Tivi để không bị treo!
     */
    fun isAskTvBeforeCastEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_ASK_TV_BEFORE_CAST, true)

    fun setAskTvBeforeCastEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ASK_TV_BEFORE_CAST, enabled).apply()
    }

    fun shouldShowTvPickerBeforeCast(
        askEveryTime: Boolean,
        activeTargetIp: String,
        isActiveTargetReachable: Boolean
    ): Boolean {
        if (askEveryTime) return true
        val clean = activeTargetIp.trim()
        return clean != LOCAL_HOST_IP && !isActiveTargetReachable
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
    fun buildDlnaSetAvTransportEnvelope(
        mediaUrl: String,
        title: String = "DuyBox Ultra Cast",
        isPhoto: Boolean = false
    ): String {
        val safeUrl = escapeXml(mediaUrl.trim())
        val safeTitle = escapeXml(title.trim().ifBlank { "DuyBox Ultra Cast" })
        val upnpClass = if (isPhoto) "object.item.imageItem.photo" else "object.item.videoItem"
        val protoInfo = when {
            isPhoto -> "http-get:*:image/jpeg:*"
            mediaUrl.contains(".m3u8", ignoreCase = true) -> "http-get:*:application/vnd.apple.mpegurl:*"
            else -> "http-get:*:video/mp4:*"
        }
        val didl = escapeXml(
            "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
                "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
                "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
                "<item id=\"0\" parentID=\"-1\" restricted=\"1\">" +
                "<dc:title>$safeTitle</dc:title>" +
                "<upnp:class>$upnpClass</upnp:class>" +
                "<res protocolInfo=\"$protoInfo\">$safeUrl</res>" +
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
            ip == LOCAL_HOST_IP -> "Máy này"
            !castName.isNullOrBlank() -> friendlyTvName(ip, castName!!)
            else -> friendlyTvName(ip, "DuyTV ($ip)")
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

        // 1. Chạy song song mDNS Google Cast + SSDP UPnP/DLNA (tìm cả TV Samsung/LG/Sony chưa cài app!)
        val dlnaByIp = ConcurrentHashMap<String, ZeroAppTvCasterEngine.DlnaRendererDevice>()
        coroutineScope {
            val ssdpJob = async {
                ZeroAppTvCasterEngine.discoverDlnaRenderers(1200).forEach { renderer ->
                    dlnaByIp[renderer.ip] = renderer
                    discoveredIps.add(renderer.ip)
                }
            }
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
            ssdpJob.await()
        }

        // 2. Thăm dò song song danh sách IP đã biết + ghép thông tin DLNA không cần app
        val initialFound = coroutineScope {
            discoveredIps.map { ip ->
                async {
                    val probed = probeSingleHost(ip)
                    val dlna = dlnaByIp[ip]
                    when {
                        probed != null && dlna != null -> probed.copy(
                            dlnaControlUrl = dlna.avTransportControlUrl,
                            name = if (probed.name.startsWith("DuyTV (")) dlna.friendlyName else probed.name
                        )
                        probed != null -> probed.copy(
                            dlnaControlUrl = if (probed.duyTvOnline && !probed.isLocal) "http://$ip:8888/upnp/control/AVTransport" else null
                        )
                        dlna != null -> WirelessTvDevice(
                            ip = ip,
                            name = dlna.friendlyName,
                            duyTvOnline = false,
                            googleCastReady = false,
                            dlnaControlUrl = dlna.avTransportControlUrl
                        )
                        else -> null
                    }
                }
            }.awaitAll().filterNotNull()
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

        val merged = (initialFound + extraFound)
            .distinctBy { it.ip }
            .sortedWith(compareByDescending<WirelessTvDevice> { !it.isLocal && it.duyTvOnline }
                .thenByDescending { it.duyTvOnline }
                .thenByDescending { it.googleCastReady })
        rememberDiscoveredIps(context, merged.filter { !it.isLocal }.map { it.ip })
        merged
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

    private suspend fun tryWakeTargetTvIfNeeded(context: Context, ip: String) {
        if (ip == LOCAL_HOST_IP) return
        val configuredSharp = CecAndTvControlBridge.getSharpTvIp(context)
        if (ip == "192.168.1.170" || ip == configuredSharp) {
            try { CecAndTvControlBridge.sendSharpIpCommand(ip, "POWR", "1") } catch (_: Exception) {}
        }
    }

    suspend fun sendCommandToActiveTv(context: Context, command: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val ip = getActiveTargetIp(context)
            val name = getActiveTargetName(context)
            tryWakeTargetTvIfNeeded(context, ip)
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
    fun isYouTubeUrl(rawUrl: String): Boolean {
        val host = try { java.net.URI(rawUrl.trim()).host?.lowercase() } catch (_: Exception) { null } ?: return false
        return host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
    }

    suspend fun castVideoUrlToActiveTv(
        context: Context,
        mediaUrl: String,
        title: String = "Video từ Điện Thoại",
        referer: String = "",
        usePhoneProxy: Boolean = true
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanUrl = mediaUrl.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext false to "⚠️ Link video phải bắt đầu bằng http:// hoặc https://"
        }
        val isYt = isYouTubeUrl(cleanUrl)
        ZeroAppTvCasterEngine.ensureServerRunning(context)
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)
        val effectiveUrl = if (!isYt && usePhoneProxy && phoneIp != null && ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(cleanUrl)) {
            ZeroAppTvCasterEngine.buildProxyUrl(phoneIp, cleanUrl, referer = referer)
        } else {
            cleanUrl
        }
        if (!isYt) ZeroAppTvCasterEngine.updateWebReceiverMedia(effectiveUrl, isPhoto = false, title = title)

        val ip = getActiveTargetIp(context)
        val name = getActiveTargetName(context)
        val dlnaCtrl = getActiveTargetDlnaUrl(context)
        tryWakeTargetTvIfNeeded(context, ip)

        if (ip == LOCAL_HOST_IP && isYt) {
            try {
                val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(ytIntent)
                return@withContext true to "▶️ Đã mở $title trực tiếp trên máy!"
            } catch (_: Exception) {}
        }

        // 1. Ưu tiên DuyTV :8888/api/cast_video (tự bật YouTube 4K/8K gốc hoặc Media3 4K trên TV!)
        val payload = JSONObject()
            .put("url", effectiveUrl)
            .put("title", title)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        try {
            val req = Request.Builder().url("http://$ip:8888/api/cast_video").post(payload).build()
            val ok = actionClient.newCall(req).execute().use { it.isSuccessful }
            if (ok) {
                val via = when {
                    isYt -> " (YouTube 4K/8K gốc)"
                    effectiveUrl != cleanUrl -> " qua Proxy :${ZeroAppTvCasterEngine.PROXY_PORT}"
                    else -> ""
                }
                return@withContext true to "🎬 Đã phát không dây$via lên $name!"
            }
        } catch (_: Exception) {}

        // 2. Zero-App DLNA UPnP AVTransport (SetAVTransportURI + Play) cho mọi TV Samsung/LG/Sony chưa cài app!
        val targetDlnaUrl = dlnaCtrl ?: "http://$ip:8888/upnp/control/AVTransport"
        if (ZeroAppTvCasterEngine.castToDlnaRenderer(targetDlnaUrl, effectiveUrl, title, isPhoto = false)) {
            return@withContext true to "📡 Đã chiếu Zero-App DLNA (Proxy :${ZeroAppTvCasterEngine.PROXY_PORT}) sang $name!"
        }

        val webHint = phoneIp?.let { " Hoặc mở trình duyệt TV vào http://$it:${ZeroAppTvCasterEngine.PROXY_PORT}/tv" }.orEmpty()
        false to "⚠️ Chưa gửi được tới $name.$webHint"
    }

    /**
     * Chiếu trực tiếp Ảnh hoặc Video lưu trong bộ nhớ điện thoại sang TV (kể cả TV chưa cài DuyTV!)
     * qua máy chủ HTTP Range :8899 + DLNA / DuyTV / Web Receiver `/tv`.
     */
    suspend fun castLocalFileUriToActiveTv(
        context: Context,
        uri: Uri,
        title: String = "Ảnh/Video từ Điện Thoại"
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)
            ?: return@withContext false to "⚠️ Điện thoại chưa kết nối Wi-Fi cùng mạng với TV."
        val entry = ZeroAppTvCasterEngine.registerLocalMediaUri(context, uri, title)
        val isPhoto = entry.mimeType.startsWith("image/", ignoreCase = true)
        val localUrl = "http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/local/${entry.token}"
        ZeroAppTvCasterEngine.updateWebReceiverMedia(localUrl, isPhoto = isPhoto, title = title)

        val ip = getActiveTargetIp(context)
        val name = getActiveTargetName(context)
        val dlnaCtrl = getActiveTargetDlnaUrl(context)
        tryWakeTargetTvIfNeeded(context, ip)

        // 1. Nếu chiếu lên DuyTV (:8888)
        if (!isPhoto) {
            val payload = JSONObject().put("url", localUrl).put("title", title).toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            try {
                val req = Request.Builder().url("http://$ip:8888/api/cast_video").post(payload).build()
                if (actionClient.newCall(req).execute().use { it.isSuccessful }) {
                    return@withContext true to "🎥 Đã chiếu video từ điện thoại sang $name!"
                }
            } catch (_: Exception) {}
        }

        // 2. Zero-App DLNA UPnP AVTransport (hỗ trợ cả Ảnh JPEG/PNG & Video MP4 trên TV Samsung/LG/Sony/SHIELD/Sharp!)
        val targetDlnaUrl = dlnaCtrl ?: "http://$ip:8888/upnp/control/AVTransport"
        if (ZeroAppTvCasterEngine.castToDlnaRenderer(targetDlnaUrl, localUrl, title, isPhoto = isPhoto)) {
            val icon = if (isPhoto) "🖼️" else "🎥"
            return@withContext true to "$icon Đã chiếu Zero-App DLNA từ máy sang $name!"
        }

        true to "🌐 Đã sẵn sàng trên trình duyệt TV: http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/tv"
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
     * Mở nhanh trình chiếu không dây gốc theo từng hãng điện thoại:
     * - Samsung One UI 6/7: Smart View (`SMARTMIRRORING_SETTINGS` / `LAUNCH_WFD_PICKER_DLG`)
     * - Xiaomi HyperOS: MiPlay / Wireless Display (`miui.intent.action.MIPLAY`)
     * - OPPO / Vivo / Motorola / Pixel / Android chuẩn: `ACTION_CAST_SETTINGS` / `WIFI_DISPLAY_SETTINGS`
     */
    fun openSystemWirelessCastOrSmartView(context: Context): String {
        val candidates = listOf(
            Intent("com.samsung.wfd.LAUNCH_WFD_PICKER_DLG").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("com.samsung.intent.action.SMARTMIRRORING_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("miui.intent.action.MIPLAY").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("android.settings.WIFI_DISPLAY_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return "🪞 Đã mở trình chiếu màn hình (Smart View / Miracast / Wireless Cast)!"
            } catch (_: Exception) {}
        }
        return "⚠️ Kéo thanh thông báo xuống để mở Smart View / Truyền màn hình."
    }

    /**
     * Mở menu ẩn Smart View Labs trên Samsung One UI 6/7 (`SEC_LABS_SETTINGS`) để bật hỗ trợ Chromecast cho SHIELD/Google TV.
     */
    fun openSamsungSmartViewLabs(context: Context): String {
        val intents = listOf(
            Intent("com.sec.android.intent.action.SEC_LABS_SETTINGS")
                .setPackage("com.samsung.android.smartmirroring")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent().setClassName(
                "com.samsung.android.smartmirroring",
                "com.samsung.android.smartmirroring.settings.LabsActivity"
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (i in intents) {
            try {
                context.startActivity(i)
                return "🧪 Đã mở Smart View Labs — hãy bật 'Chromecast support' để Smart View thấy mọi Android TV!"
            } catch (_: Exception) {}
        }
        return openSystemWirelessCastOrSmartView(context)
    }
}
