package com.duytv.duybox.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Động Cơ Chiếu Không Cần App Trên Tivi (Zero-App Universal TV Caster — v2.3.0):
 * 1. Quét thật SSDP UPnP/DLNA (UDP 239.255.255.250:1900) phát hiện mọi Smart TV Samsung Tizen,
 *    LG webOS, Sony, Hisense, Box DLNA chưa cài DuyTV và phân tích chính xác đường dẫn `AVTransport`.
 * 2. Máy chủ Local Stream Proxy & Media Relay (:8899) ngay trên điện thoại:
 *    - Tự bơm Referer / User-Agent + tự viết lại link tương đối trong playlist HLS `.m3u8`
 *      để Tivi thường (không cài DuyTV) vẫn phát mượt 100% kênh TV & phim 4K!
 *    - Phục vụ trực tiếp Ảnh & Video trong bộ nhớ điện thoại (qua Android Photo Picker, hỗ trợ HTTP Range 206).
 *    - Trang Web Receiver `/tv` cho mọi Tivi chỉ có trình duyệt Web (không cần DLNA hay app).
 * 3. Bảo vệ an ninh nghiêm ngặt (Red Team): Chỉ mở LAN nội bộ, chống SSRF chặn proxy ngược vào IP LAN.
 */
object ZeroAppTvCasterEngine {
    private const val TAG = "ZeroAppTvCasterEngine"
    const val PROXY_PORT = 8899
    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; DuyBoxUltra) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(12000, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private val noRedirectProxyClient = OkHttpClient.Builder()
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(12000, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val soapClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(4500, TimeUnit.MILLISECONDS)
        .build()

    data class DlnaRendererDevice(
        val ip: String,
        val friendlyName: String,
        val locationUrl: String,
        val avTransportControlUrl: String,
        val udn: String = "",
        val dialAppBaseUrl: String? = null
    )

    data class LocalMediaEntry(
        val token: String,
        val uri: Uri,
        val mimeType: String,
        val title: String,
        val cachedFile: java.io.File? = null
    )

    data class WebReceiverState(
        val mediaUrl: String = "",
        val mediaType: String = "video",
        val title: String = "DuyBox Ultra Zero-App Receiver",
        val updatedAt: Long = 0L
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connGate = Semaphore(24)
    private val localMediaMap = ConcurrentHashMap<String, LocalMediaEntry>()

    @Volatile private var serverJob: Job? = null
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var webState = WebReceiverState()

    fun currentZeroAppState(): WebReceiverState = webState

    // --- Pure Helpers (100% Unit Testable) ---

    fun isPrivateOrLoopbackHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return true
        val c = host.trim().lowercase(Locale.ROOT).removePrefix("[").removeSuffix("]").removePrefix("::ffff:")
        if (c == "localhost" || c == "::1" || c.startsWith("fe80:") || c.startsWith("fc") || c.startsWith("fd")) return true
        val p = c.split(".")
        if (p.size != 4) return false
        val a = p[0].toIntOrNull() ?: return false
        val b = p[1].toIntOrNull() ?: return false
        if (a !in 0..255 || b !in 0..255) return false
        return a == 127 || a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254)
    }

    /**
     * Chống SSRF: Chỉ cho phép /proxy kéo luồng công khai http/https bên ngoài internet, không cho proxy vào IP LAN.
     */
    fun isAllowedPublicUpstreamUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        return try {
            val u = URI(rawUrl.trim())
            val scheme = u.scheme?.lowercase(Locale.ROOT)
            (scheme == "http" || scheme == "https") && !u.host.isNullOrBlank() && !isPrivateOrLoopbackHost(u.host)
        } catch (_: Exception) {
            false
        }
    }

    fun parseSsdpHeader(packetText: String, headerName: String): String? {
        val prefix = "${headerName.trim()}:"
        return packetText.lineSequence()
            .firstOrNull { it.trimStart().startsWith(prefix, ignoreCase = true) }
            ?.substringAfter(":")?.trim()?.takeIf { it.isNotBlank() }
    }

    fun parseSsdpLocationHeader(packetText: String): String? {
        return parseSsdpHeader(packetText, "location")
            ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    fun parseSsdpApplicationUrlHeader(packetText: String): String? {
        return parseSsdpHeader(packetText, "application-url")
            ?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            ?.trimEnd('/')
    }

    /**
     * Trích xuất chuẩn YouTube Video ID (11 ký tự) từ mọi dạng link watch?v=, youtu.be/, shorts/, embed/.
     */
    fun extractYouTubeVideoId(rawUrl: String): String? {
        val clean = rawUrl.trim()
        if (clean.isEmpty()) return null
        val patterns = listOf(
            Regex("""[?&]v=([A-Za-z0-9_-]{11})"""),
            Regex("""youtu\.be/([A-Za-z0-9_-]{11})"""),
            Regex("""youtube\.com/(?:shorts|embed|live)/([A-Za-z0-9_-]{11})""")
        )
        for (p in patterns) {
            val id = p.find(clean)?.groupValues?.getOrNull(1)
            if (!id.isNullOrBlank()) return id
        }
        return null
    }

    // [VERIFIED-GOLDEN: zero-app-live-hls-resolver | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    data class ZeroAppResolvedStream(
        val title: String,
        val streamUrl: String
    )

    private const val GITHUB_CLEAN_M3U_URL =
        "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/tv_channels_clean.m3u"

    @Volatile private var cachedM3uEntries: List<ZeroAppResolvedStream> = emptyList()
    @Volatile private var lastM3uFetchMs: Long = 0L

    private val builtInFallbackStreams = listOf(
        ZeroAppResolvedStream("VTV1 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8"),
        ZeroAppResolvedStream("VTV1 HD (Dự Phòng)", "https://luuchieu.truyenhinhso.vn/media/live/C90B082632CD4A75F4B3EDB3/index.m3u8"),
        ZeroAppResolvedStream("VTV2 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv2/master.m3u8"),
        ZeroAppResolvedStream("VTV3 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv3/master.m3u8"),
        ZeroAppResolvedStream("VTV4 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv4/master.m3u8"),
        ZeroAppResolvedStream("VTV5 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv5/master.m3u8"),
        ZeroAppResolvedStream("VTV7 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv7/master.m3u8"),
        ZeroAppResolvedStream("VTV8 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv8/master.m3u8"),
        ZeroAppResolvedStream("VTV9 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv9/master.m3u8"),
        ZeroAppResolvedStream("HTV1 HD", "https://freem3u.xyz/api/live/play.m3u8?vid=190"),
        ZeroAppResolvedStream("HTV2 HD", "https://freem3u.xyz/api/live/play.m3u8?vid=191"),
        ZeroAppResolvedStream("HTV3 HD", "https://freem3u.xyz/api/live/play.m3u8?vid=192"),
        ZeroAppResolvedStream("HTV7 HD", "https://freem3u.xyz/api/live/play.m3u8?vid=193"),
        ZeroAppResolvedStream("HTV7 HD (Dự Phòng)", "https://tv.vietanhtv.top/vieon/vieon.php?id=htv7-hd"),
        ZeroAppResolvedStream("HTV9 HD", "https://freem3u.xyz/api/live/play.m3u8?vid=194"),
        ZeroAppResolvedStream("HTV9 HD (Dự Phòng)", "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/hcmtv/playlist.m3u8"),
        ZeroAppResolvedStream("THVL1 HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong1tv/master.m3u8"),
        ZeroAppResolvedStream("THVL1 HD (Dự Phòng)", "https://freem3u.xyz/api/live/play.m3u8?vid=25"),
        ZeroAppResolvedStream("THVL2 HD", "https://freem3u.xyz/api/live/play.m3u8?vid=26"),
        ZeroAppResolvedStream("THVL3 HD", "https://freem3u.xyz/api/live/play.m3u8?vid=219"),
        ZeroAppResolvedStream("THVL4 HD", "https://freem3u.xyz/api/live/play.m3u8?vid=220"),
        ZeroAppResolvedStream("ANTV HD", "https://liveh12.vtvprime.vn/hls/ANNINHTV/index.m3u8"),
        ZeroAppResolvedStream("SCTV Phim HD", "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctvpth/master.m3u8"),
        ZeroAppResolvedStream("QPVN HD", "https://qpvn.vn/live/qpvn/master.m3u8")
    )

    fun parseCleanM3uStreams(m3uBody: String): List<ZeroAppResolvedStream> {
        val result = mutableListOf<ZeroAppResolvedStream>()
        var pendingTitle = ""
        for (rawLine in m3uBody.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", ignoreCase = true)) {
                pendingTitle = line.substringAfterLast(",", "").trim()
            } else if (!line.startsWith("#") && (line.startsWith("http://", true) || line.startsWith("https://", true))) {
                if (pendingTitle.isNotBlank()) {
                    result.add(ZeroAppResolvedStream(pendingTitle, line))
                }
                pendingTitle = ""
            }
        }
        return result
    }

    fun matchStreamFromCatalog(commandRaw: String, catalog: List<ZeroAppResolvedStream>): ZeroAppResolvedStream? {
        val foldedCmd = DuyAiBrainEngine.foldVietnamese(DuyAiBrainEngine.normalizePoliteTvCommand(commandRaw))
        if (foldedCmd.isEmpty()) return null

        // 1. Khớp thông minh trên toàn bộ danh bạ kênh (hỗ trợ phím số 01..99 trên Remote Bluetooth + VTV1..9, HTV7/9, Vĩnh Long THVL1..4...)
        val strippedTarget = foldedCmd
            .replace(Regex("""^(?:mo|bat|chuyen(?:\s+sang|\s+qua)?|xem|coi|chieu|phat)\s+"""), "")
            .replace(Regex("""^(?:kenh|dai)\s+(?:so\s+)?"""), "")
            .replace(Regex("""^so\s+"""), "")
            .trim()

        val pureNum = strippedTarget.toIntOrNull()
        if (pureNum != null && pureNum > 0) {
            val numberedHit = YouTubeAndLiveTvCatalogEngine.findChannelByNumber(pureNum)
            if (numberedHit != null) {
                val foldedNumbered = DuyAiBrainEngine.foldVietnamese(numberedHit.title)
                return catalog.firstOrNull { entry ->
                    val t = DuyAiBrainEngine.foldVietnamese(entry.title)
                    !t.contains("du phong") && t == foldedNumbered
                } ?: ZeroAppResolvedStream(numberedHit.title, numberedHit.streamUrl)
            }
            val primaryOnly = catalog.filter { !DuyAiBrainEngine.foldVietnamese(it.title).contains("du phong") }
            if (pureNum <= primaryOnly.size) return primaryOnly[pureNum - 1]
        }

        val aliasTokens = when {
            strippedTarget.contains("vinh long 2") || strippedTarget.contains("thvl2") -> listOf("thvl2", "vinh long 2")
            strippedTarget.contains("vinh long 3") || strippedTarget.contains("thvl3") -> listOf("thvl3", "vinh long 3")
            strippedTarget.contains("vinh long 4") || strippedTarget.contains("thvl4") -> listOf("thvl4", "vinh long 4")
            strippedTarget.contains("vinh long") || strippedTarget.contains("thvl") -> listOf("thvl1", "vinh long 1", "vinh long")
            strippedTarget.contains("dong thap") || strippedTarget.contains("thdt") -> listOf("dong thap", "thdt")
            strippedTarget.contains("can tho") -> listOf("can tho", "thtpct")
            strippedTarget.contains("ha noi") || strippedTarget.contains("hanoi") -> listOf("ha noi", "hanoitv")
            strippedTarget.contains("an ninh") || strippedTarget.contains("antv") -> listOf("antv", "an ninh")
            strippedTarget.contains("quoc phong") || strippedTarget.contains("qpvn") -> listOf("qpvn", "quoc phong")
            strippedTarget.contains("bong da") || strippedTarget.contains("the thao") -> listOf("htv the thao", "vtv5", "the thao", "on football")
            strippedTarget.contains("thoi su") -> listOf("vtv1")
            else -> listOf(strippedTarget).filter { it.length >= 2 }
        }

        for (tok in aliasTokens) {
            val exactOrWord = catalog.firstOrNull { entry ->
                val t = DuyAiBrainEngine.foldVietnamese(entry.title)
                !t.contains("du phong") && (t == tok || Regex("""(?<!\p{L}|\d)${Regex.escape(tok)}(?!\p{L}|\d)""").containsMatchIn(t))
            }
            if (exactOrWord != null) return exactOrWord

            val containsHit = catalog.firstOrNull { entry ->
                val t = DuyAiBrainEngine.foldVietnamese(entry.title)
                !t.contains("du phong") && t.contains(tok)
            } ?: catalog.firstOrNull { entry ->
                DuyAiBrainEngine.foldVietnamese(entry.title).contains(tok)
            }
            if (containsHit != null) return containsHit
        }
        return null
    }

    suspend fun resolveZeroAppStreamForCommand(commandRaw: String): ZeroAppResolvedStream? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (cachedM3uEntries.isEmpty() || now - lastM3uFetchMs > 30 * 60_000L) {
            try {
                val req = Request.Builder().url(GITHUB_CLEAN_M3U_URL).get().build()
                soapClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val parsed = parseCleanM3uStreams(res.body?.string().orEmpty())
                        if (parsed.isNotEmpty()) {
                            cachedM3uEntries = parsed
                            lastM3uFetchMs = now
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        matchStreamFromCatalog(commandRaw, cachedM3uEntries)
            ?: run {
                val richCatalog = try {
                    YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
                        .map { ZeroAppResolvedStream(it.title, it.streamUrl) }
                } catch (_: Exception) { emptyList() }
                matchStreamFromCatalog(commandRaw, richCatalog)
            }
            ?: matchStreamFromCatalog(commandRaw, builtInFallbackStreams)
    }
    // [/VERIFIED-GOLDEN]

    /**
     * Thu thập danh sách tối đa 3 Link ứng viên (Link chính #1 + Link Dự phòng #2/#3) cho cùng 1 kênh truyền hình
     * để Tivi KHÔNG cài app (Zero-App Cast / DLNA) cũng tự nhảy sang Server dự phòng khi Link #1 nghẽn / lỗi 403 / 404!
     */
    fun matchAllCandidateStreamsFromCatalog(
        commandRaw: String,
        catalog: List<ZeroAppResolvedStream>
    ): List<ZeroAppResolvedStream> {
        val primary = matchStreamFromCatalog(commandRaw, catalog) ?: return emptyList()
        val baseKey = DuyAiBrainEngine.foldVietnamese(primary.title)
            .replace(Regex("""\b(?:hd|fhd|4k|sd|du phong|server\s*\d+)\b"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
        val backups = if (baseKey.length >= 3) {
            catalog.filter { item ->
                item.streamUrl != primary.streamUrl &&
                    DuyAiBrainEngine.foldVietnamese(item.title).contains(baseKey)
            }
        } else emptyList()
        return (listOf(primary) + backups).distinctBy { it.streamUrl }.take(3)
    }

    suspend fun resolveZeroAppCandidateStreamsForCommand(commandRaw: String): List<ZeroAppResolvedStream> =
        withContext(Dispatchers.IO) {
            val first = resolveZeroAppStreamForCommand(commandRaw)
            val richCatalog = try {
                YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
                    .map { ZeroAppResolvedStream(it.title, it.streamUrl) }
            } catch (_: Exception) { emptyList() }
            val combined = buildList {
                if (first != null) add(first)
                addAll(matchAllCandidateStreamsFromCatalog(commandRaw, cachedM3uEntries))
                addAll(matchAllCandidateStreamsFromCatalog(commandRaw, richCatalog))
                addAll(matchAllCandidateStreamsFromCatalog(commandRaw, builtInFallbackStreams))
            }.distinctBy { it.streamUrl }.take(3)
            combined
        }

    /**
     * Thăm dò siêu tốc (<2.0s) xem Link #1 của nhà đài có sống (HTTP 200/206) hay đã chết (403/404/5xx/timeout)
     * trước khi bắn lệnh LOAD sang Tivi Không Cài App.
     */
    suspend fun probeUpstreamStreamHealthy(
        upstreamUrl: String,
        referer: String = ""
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isAllowedPublicUpstreamUrl(upstreamUrl)) return@withContext false
        val fastClient = soapClient.newBuilder()
            .connectTimeout(1600, TimeUnit.MILLISECONDS)
            .readTimeout(2000, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .build()
        return@withContext try {
            val reqBuilder = Request.Builder()
                .url(upstreamUrl.trim())
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Range", "bytes=0-1023")
            if (referer.isNotBlank()) reqBuilder.header("Referer", referer)
            fastClient.newCall(reqBuilder.build()).execute().use { res ->
                res.code in 200..399
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Phân tích UPnP description.xml của mọi hãng TV (Samsung/LG/Sony/Android TV) để rút ra friendlyName & AVTransport controlURL.
     */
    fun parseUpnpDescriptionXml(xml: String, locationUrl: String): DlnaRendererDevice? {
        val baseUri = try { URI(locationUrl) } catch (_: Exception) { return null }
        val hostIp = baseUri.host?.takeIf { it.isNotBlank() } ?: return null
        val friendlyName = Regex("""<friendlyName>\s*([^<]+?)\s*</friendlyName>""", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty().ifBlank { "Smart TV ($hostIp)" }
        val udn = Regex("""<UDN>\s*([^<]+?)\s*</UDN>""", RegexOption.IGNORE_CASE)
            .find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()

        // Tìm đúng block <service> chứa urn:schemas-upnp-org:service:AVTransport
        val serviceRegex = Regex("""<service\b[^>]*>(.*?)</service>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        val avBlock = serviceRegex.findAll(xml).map { it.groupValues[1] }
            .firstOrNull { it.contains("AVTransport", ignoreCase = true) } ?: return null

        val rawCtrl = Regex("""<controlURL>\s*([^<]+?)\s*</controlURL>""", RegexOption.IGNORE_CASE)
            .find(avBlock)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (rawCtrl.isBlank()) return null

        val resolvedCtrl = try {
            baseUri.resolve(rawCtrl).toString()
        } catch (_: Exception) {
            val portPart = if (baseUri.port > 0) ":${baseUri.port}" else ""
            val cleanPath = if (rawCtrl.startsWith("/")) rawCtrl else "/$rawCtrl"
            "${baseUri.scheme}://$hostIp$portPart$cleanPath"
        }

        return DlnaRendererDevice(
            ip = hostIp,
            friendlyName = friendlyName,
            locationUrl = locationUrl,
            avTransportControlUrl = resolvedCtrl,
            udn = udn
        )
    }

    /**
     * Viết lại playlist HLS (.m3u8) để các phân đoạn .ts/.m3u8 con đi xuyên qua Proxy :8899 của điện thoại
     * và tự giữ nguyên Referer / User-Agent cho TV Samsung/LG/Sony.
     */
    private val REGEX_HLS_TAG_URI = Regex("""URI="([^"]+)"""")

    fun rewriteHlsPlaylistForProxy(
        playlistBody: String,
        playlistUpstreamUrl: String,
        proxyBaseUrl: String,
        referer: String = "",
        userAgent: String = ""
    ): String {
        val baseUri = try { URI(playlistUpstreamUrl) } catch (_: Exception) { return playlistBody }
        val refParam = if (referer.isNotBlank()) "&ref=${URLEncoder.encode(referer, "UTF-8")}" else ""
        val uaParam = if (userAgent.isNotBlank()) "&ua=${URLEncoder.encode(userAgent, "UTF-8")}" else ""
        return playlistBody.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> {
                    if (trimmed.contains("URI=\"")) {
                        REGEX_HLS_TAG_URI.replace(line) { m ->
                            val rawTagUri = m.groupValues[1]
                            val abs = try { baseUri.resolve(rawTagUri).toString() } catch (_: Exception) { rawTagUri }
                            "URI=\"$proxyBaseUrl/proxy?url=${URLEncoder.encode(abs, "UTF-8")}$refParam$uaParam\""
                        }
                    } else {
                        line
                    }
                }
                else -> {
                    val abs = try { baseUri.resolve(trimmed).toString() } catch (_: Exception) { trimmed }
                    "$proxyBaseUrl/proxy?url=${URLEncoder.encode(abs, "UTF-8")}$refParam$uaParam"
                }
            }
        }
    }

    fun buildDlnaPlayEnvelope(): String {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body>" +
            "<u:Play xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
            "<InstanceID>0</InstanceID><Speed>1</Speed>" +
            "</u:Play></s:Body></s:Envelope>"
    }

    fun buildDlnaSimpleActionEnvelope(actionName: String): String {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
            "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body>" +
            "<u:$actionName xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
            "<InstanceID>0</InstanceID>" +
            "</u:$actionName></s:Body></s:Envelope>"
    }

    fun buildProxyUrl(phoneIp: String, upstreamUrl: String, referer: String = "", userAgent: String = ""): String {
        val encUrl = URLEncoder.encode(upstreamUrl.trim(), "UTF-8")
        val refPart = if (referer.isNotBlank()) "&ref=${URLEncoder.encode(referer.trim(), "UTF-8")}" else ""
        val uaPart = if (userAgent.isNotBlank()) "&ua=${URLEncoder.encode(userAgent.trim(), "UTF-8")}" else ""
        return "http://$phoneIp:$PROXY_PORT/proxy?url=$encUrl$refPart$uaPart"
    }

    // --- Phone LAN IP & Local Media Registration ---

    fun getLocalPhoneIpv4(context: Context): String? {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return null
            val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
            lp.linkAddresses.map { it.address }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { !it.isLoopbackAddress }
                ?.hostAddress
        } catch (_: Exception) {
            null
        }
    }

    fun registerLocalMediaUri(
        context: Context,
        uri: Uri,
        title: String = "Media từ Điện Thoại",
        explicitMimeHint: String? = null,
        snapshotBeforeActivityFinish: Boolean = false
    ): LocalMediaEntry {
        ensureServerRunning(context)
        val rawMime = try {
            context.contentResolver.getType(uri)
        } catch (_: Exception) {
            null
        } ?: explicitMimeHint?.takeIf { !it.contains("*") }
        val mime = rawMime ?: "video/mp4"
        val token = UUID.randomUUID().toString().replace("-", "").take(12)

        var snapFile: java.io.File? = null
        if (snapshotBeforeActivityFinish) {
            try {
                try {
                    context.grantUriPermission(context.packageName, uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {}
                val afd = try { context.contentResolver.openAssetFileDescriptor(uri, "r") } catch (_: Exception) { null }
                val knownLen = afd?.length ?: -1L
                afd?.close()
                // Ảnh & video ngắn <= 32MB: snapshot nhanh vào cacheDir trước khi Activity Chia sẻ finish() thu hồi URI grant!
                if (knownLen in 1L..(32L * 1024L * 1024L) || (knownLen <= 0L && mime.startsWith("image/", true))) {
                    val dir = java.io.File(context.applicationContext.cacheDir, "zeroapp_shared").apply { mkdirs() }
                    dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(6)?.forEach { try { it.delete() } catch (_: Exception) {} }
                    val ext = when {
                        mime.contains("png", true) -> ".png"
                        mime.contains("webp", true) -> ".webp"
                        mime.startsWith("image/", true) -> ".jpg"
                        else -> ".mp4"
                    }
                    val target = java.io.File(dir, "$token$ext")
                    context.contentResolver.openInputStream(uri)?.use { inp ->
                        target.outputStream().use { out -> inp.copyTo(out, 32 * 1024) }
                    }
                    if (target.exists() && target.length() > 0L) snapFile = target
                }
            } catch (_: Exception) {}
        }

        val entry = LocalMediaEntry(token = token, uri = uri, mimeType = mime, title = title, cachedFile = snapFile)
        if (localMediaMap.size > 16) localMediaMap.clear()
        localMediaMap[token] = entry
        return entry
    }

    fun updateWebReceiverMedia(mediaUrl: String, isPhoto: Boolean, title: String) {
        webState = WebReceiverState(
            mediaUrl = mediaUrl,
            mediaType = if (isPhoto) "image" else "video",
            title = title,
            updatedAt = System.currentTimeMillis()
        )
    }

    // --- Real UDP SSDP Multicast Discovery (239.255.255.250:1900) ---

    suspend fun discoverDlnaRenderers(timeoutMs: Int = 1300): List<DlnaRendererDevice> = withContext(Dispatchers.IO) {
        val locations = linkedSetOf<String>()
        val dialBaseByLocation = ConcurrentHashMap<String, String>()
        val queries = listOf(
            "urn:schemas-upnp-org:device:MediaRenderer:1",
            "urn:schemas-upnp-org:service:AVTransport:1",
            "urn:dial-multiscreen-org:service:dial:1"
        )
        try {
            DatagramSocket().use { sock ->
                sock.soTimeout = 300
                sock.broadcast = true
                val mcast = InetAddress.getByName("239.255.255.250")
                for (st in queries) {
                    val reqStr = "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 1\r\n" +
                        "ST: $st\r\n\r\n"
                    val bytes = reqStr.toByteArray(Charsets.US_ASCII)
                    sock.send(DatagramPacket(bytes, bytes.size, mcast, 1900))
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                        val loc = parseSsdpLocationHeader(text)
                        if (loc != null) {
                            locations.add(loc)
                            parseSsdpApplicationUrlHeader(text)?.let { dialBaseByLocation[loc] = it }
                        }
                    } catch (_: Exception) {
                        // socket timeout tick
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "SSDP M-SEARCH error: ${e.message}")
        }

        val devices = mutableListOf<DlnaRendererDevice>()
        for (loc in locations) {
            try {
                val req = Request.Builder().url(loc).get().build()
                soapClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val headerAppUrl = res.header("Application-URL")?.trim()?.trimEnd('/')
                        val dialBase = dialBaseByLocation[loc] ?: headerAppUrl
                        val xml = res.body?.string().orEmpty()
                        parseUpnpDescriptionXml(xml, loc)?.let { dev ->
                            devices.add(dev.copy(dialAppBaseUrl = dialBase))
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        devices.distinctBy { it.ip }
    }

    /**
     * Gọi thẳng ứng dụng YouTube gốc có sẵn trên Smart TV chưa cài DuyTV qua chuẩn DIAL (Netflix/YouTube Multiscreen).
     */
    /**
     * Đánh thức trang chủ YouTube TV Receiver trên Smart TV / Google TV qua chuẩn DIAL (body rỗng Content-Length: 0,
     * TUYỆT ĐỐI KHÔNG chèn bất kỳ video ID cố định nào!) để Tivi sẵn sàng kết nối trực tiếp với app YouTube thật trên điện thoại.
     */
    suspend fun launchYouTubeHomeViaDial(
        ip: String,
        discoveredDialBaseUrl: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val dialClient = soapClient.newBuilder()
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(1600, TimeUnit.MILLISECONDS)
            .build()
        val endpoints = linkedSetOf<String>()
        if (!discoveredDialBaseUrl.isNullOrBlank()) {
            endpoints.add("${discoveredDialBaseUrl.trimEnd('/')}/YouTube")
        }
        endpoints.add("http://$ip:8008/apps/YouTube")
        endpoints.add("http://$ip:8080/ws/apps/YouTube")

        val emptyBody = "".toRequestBody("text/plain; charset=utf-8".toMediaType())
        for (ep in endpoints) {
            try {
                val req = Request.Builder()
                    .url(ep)
                    .header("Connection", "close")
                    .post(emptyBody)
                    .build()
                val ok = dialClient.newCall(req).execute().use { it.code == 200 || it.code == 201 }
                if (ok) return@withContext true
            } catch (_: Exception) {}
        }
        false
    }

    suspend fun launchYouTubeViaDial(
        ip: String,
        youtubeUrl: String,
        discoveredDialBaseUrl: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val videoId = extractYouTubeVideoId(youtubeUrl) ?: return@withContext false
        val dialClient = soapClient.newBuilder()
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(1600, TimeUnit.MILLISECONDS)
            .build()
        val endpoints = linkedSetOf<String>()
        if (!discoveredDialBaseUrl.isNullOrBlank()) {
            endpoints.add("${discoveredDialBaseUrl.trimEnd('/')}/YouTube")
        }
        endpoints.add("http://$ip:8008/apps/YouTube")
        endpoints.add("http://$ip:8080/ws/apps/YouTube")

        val body = "v=$videoId".toRequestBody("text/plain; charset=utf-8".toMediaType())
        for (ep in endpoints) {
            try {
                val req = Request.Builder()
                    .url(ep)
                    .header("Connection", "close")
                    .post(body)
                    .build()
                val ok = dialClient.newCall(req).execute().use { it.code == 200 || it.code == 201 }
                if (ok) return@withContext true
            } catch (_: Exception) {}
        }
        false
    }

    /**
     * Đẩy link media (hoặc link Proxy :8899 / ảnh-video cục bộ) sang bất kỳ Smart TV DLNA nào (SetAVTransportURI + Play).
     */
    suspend fun castToDlnaRenderer(
        controlUrl: String,
        mediaUrl: String,
        title: String = "DuyBox Ultra Cast",
        isPhoto: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val soapUri = WirelessTvCastEngine.buildDlnaSetAvTransportEnvelope(
            mediaUrl = mediaUrl,
            title = title,
            isPhoto = isPhoto
        ).toRequestBody("text/xml; charset=utf-8".toMediaType())

        val setOk = try {
            val req = Request.Builder()
                .url(controlUrl)
                .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"")
                .post(soapUri)
                .build()
            soapClient.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.w(TAG, "DLNA SetAVTransportURI failed ($controlUrl): ${e.message}")
            false
        }
        if (!setOk) return@withContext false

        // Chờ ngắn 200ms để bộ giải mã DLNA trên Samsung Tizen / Sony / Sharp nạp xong URI (tránh lỗi UPnP 701 Transition not available)
        kotlinx.coroutines.delay(200L)

        // Gửi tiếp lệnh Play để TV Samsung / LG / Sony tự bắt đầu phát ngay lập tức
        try {
            val playBody = buildDlnaPlayEnvelope().toRequestBody("text/xml; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url(controlUrl)
                .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#Play\"")
                .post(playBody)
                .build()
            soapClient.newCall(req).execute().use { /* ignore non-fatal Play ack on photo renderers */ }
        } catch (_: Exception) {}
        true
    }

    suspend fun sendDlnaTransportAction(controlUrl: String, action: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val body = buildDlnaSimpleActionEnvelope(action).toRequestBody("text/xml; charset=utf-8".toMediaType())
            val req = Request.Builder()
                .url(controlUrl)
                .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#$action\"")
                .post(body)
                .build()
            soapClient.newCall(req).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    // --- Local HTTP Stream Proxy & Media Server (:8899) ---

    @Synchronized
    fun ensureServerRunning(context: Context) {
        if (serverJob?.isActive == true) return
        val appCtx = context.applicationContext
        serverJob = scope.launch {
            while (isActive) {
                try {
                    val ss = ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(PROXY_PORT))
                    }
                    serverSocket = ss
                    Log.i(TAG, "ZeroApp Local Relay Proxy listening on :$PROXY_PORT")
                    while (isActive && !ss.isClosed) {
                        val client = ss.accept()
                        if (!connGate.tryAcquire()) {
                            try { client.close() } catch (_: Exception) {}
                            continue
                        }
                        launch {
                            try {
                                handleProxyClient(appCtx, client)
                            } finally {
                                try { client.close() } catch (_: Exception) {}
                                connGate.release()
                            }
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Relay server retry: ${e.message}")
                } finally {
                    try { serverSocket?.close() } catch (_: Exception) {}
                    serverSocket = null
                }
                kotlinx.coroutines.delay(2500L)
            }
        }
    }

    private fun handleProxyClient(context: Context, socket: Socket) {
        try {
            socket.soTimeout = 15000
            val out = socket.getOutputStream()
            val remoteIp = socket.inetAddress?.hostAddress
            if (!isPrivateOrLoopbackHost(remoteIp)) {
                writeSimpleHttp(out, 403, "text/plain", "LAN only".toByteArray())
                return
            }
            val bis = BufferedInputStream(socket.getInputStream(), 8192)
            val headerBlock = readHeaders(bis) ?: return
            val lines = headerBlock.split("\r\n", "\n")
            val firstParts = lines.firstOrNull()?.trim()?.split(" ") ?: return
            if (firstParts.size < 2) return
            val method = firstParts[0].uppercase(Locale.ROOT)
            val rawPath = firstParts[1]
            val reqHeaders = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) reqHeaders[lines[i].substring(0, idx).trim().lowercase(Locale.ROOT)] = lines[i].substring(idx + 1).trim()
            }

            if (method == "OPTIONS") {
                val corsPreflight = "HTTP/1.1 204 No Content\r\n" +
                    CORS_AND_PNA_HEADERS +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n"
                out.write(corsPreflight.toByteArray(Charsets.US_ASCII))
                out.flush()
                return
            }

            when {
                method == "GET" && rawPath == "/status" -> {
                    val json = JSONObject()
                        .put("status", "ok")
                        .put("service", "DuyBox-ZeroApp-Proxy")
                        .put("port", PROXY_PORT)
                        .put("local_items", localMediaMap.size)
                        .toString()
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && rawPath == "/tv/state" -> {
                    val s = webState
                    val json = JSONObject()
                        .put("media_url", s.mediaUrl)
                        .put("media_type", s.mediaType)
                        .put("title", s.title)
                        .put("updated_at", s.updatedAt)
                        .toString()
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && (rawPath == "/tv" || rawPath == "/") -> {
                    writeSimpleHttp(out, 200, "text/html; charset=utf-8", buildTvReceiverHtml().toByteArray(Charsets.UTF_8))
                }
                (method == "GET" || method == "HEAD") && rawPath.startsWith("/tvbox-screen.jpg") -> {
                    val jpegBytes = DuyBoxTvPresentationEngine.renderZeroAppDashboardJpeg()
                    val hdr = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: ${jpegBytes.size}\r\n" +
                        "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
                        CORS_AND_PNA_HEADERS +
                        "Connection: close\r\n\r\n"
                    out.write(hdr.toByteArray(Charsets.US_ASCII))
                    if (method == "GET") out.write(jpegBytes)
                    out.flush()
                }
                (method == "GET" || method == "HEAD") && rawPath.startsWith("/local/") -> {
                    val token = rawPath.removePrefix("/local/").substringBefore("?").substringBefore("/")
                    val entry = localMediaMap[token]
                    if (entry == null) {
                        writeSimpleHttp(out, 404, "text/plain", "Media not found".toByteArray())
                    } else {
                        serveLocalContentUri(context, entry, reqHeaders["range"], method == "HEAD", out)
                    }
                }
                (method == "GET" || method == "HEAD") && rawPath.startsWith("/proxy") -> {
                    serveStreamProxy(context, rawPath, reqHeaders["range"], method == "HEAD", out)
                }
                else -> writeSimpleHttp(out, 404, "text/plain", "Not Found".toByteArray())
            }
        } catch (_: Exception) {
        }
    }

    private fun parseQueryParams(rawPath: String): Map<String, String> {
        val q = rawPath.substringAfter("?", "")
        if (q.isEmpty()) return emptyMap()
        val map = mutableMapOf<String, String>()
        q.split("&").forEach { pair ->
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                map[k] = v
            }
        }
        return map
    }

    private fun serveStreamProxy(
        context: Context,
        rawPath: String,
        rangeHeader: String?,
        headOnly: Boolean,
        out: OutputStream
    ) {
        val params = parseQueryParams(rawPath)
        val upstreamUrl = params["url"].orEmpty().trim()
        if (!isAllowedPublicUpstreamUrl(upstreamUrl)) {
            writeSimpleHttp(out, 400, "text/plain", "Blocked or invalid upstream URL".toByteArray())
            return
        }
        val ref = params["ref"].orEmpty().trim()
        val ua = params["ua"].orEmpty().trim().ifBlank { DEFAULT_USER_AGENT }

        try {
            // Vòng lặp theo dõi 301/302/307/308 tối đa 5 bước có kiểm tra chống SSRF trước từng bước
            // & giữ nguyên URL CDN cuối cùng (`currentUrl`) để viết lại đúng đường dẫn tương đối cho HTV7/HTV9/THVL/Phim!
            var currentUrl = upstreamUrl
            var hop = 0
            var finalRes: okhttp3.Response? = null
            while (hop < 5) {
                if (!isAllowedPublicUpstreamUrl(currentUrl)) {
                    writeSimpleHttp(out, 400, "text/plain", "Blocked redirect upstream URL".toByteArray())
                    return
                }
                val reqBuilder = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", ua)
                if (ref.isNotBlank() && hop == 0) reqBuilder.header("Referer", ref)
                if (!rangeHeader.isNullOrBlank()) {
                    reqBuilder.header("Range", rangeHeader)
                    reqBuilder.header("Accept-Encoding", "identity")
                }
                if (headOnly) reqBuilder.head() else reqBuilder.get()

                val candidate = noRedirectProxyClient.newCall(reqBuilder.build()).execute()
                if (candidate.code in listOf(301, 302, 303, 307, 308)) {
                    val loc = candidate.header("Location")?.trim().orEmpty()
                    candidate.close()
                    if (loc.isEmpty()) break
                    currentUrl = try { URI(currentUrl).resolve(loc).toString() } catch (_: Exception) { loc }
                    hop++
                    continue
                }
                finalRes = candidate
                break
            }

            val activeRes = finalRes
            if (activeRes == null) {
                writeSimpleHttp(out, 502, "text/plain", "Too many redirects".toByteArray())
                return
            }

            activeRes.use { res ->
                val ctype = res.header("Content-Type") ?: "application/octet-stream"
                val isPlaylist = currentUrl.substringBefore("?").endsWith(".m3u8", true) ||
                    upstreamUrl.substringBefore("?").endsWith(".m3u8", true) ||
                    ctype.contains("mpegurl", ignoreCase = true)

                if (isPlaylist && !headOnly && res.isSuccessful) {
                    val rawBytes = res.body?.bytes() ?: ByteArray(0)
                    // Phòng vệ kép chống CDN VTV/SCTV ép nén Gzip ngay cả khi client không yêu cầu!
                    val isGzipMagic = rawBytes.size >= 2 &&
                        rawBytes[0] == 0x1F.toByte() && rawBytes[1] == 0x8B.toByte()
                    val bodyText = if (isGzipMagic) {
                        java.util.zip.GZIPInputStream(rawBytes.inputStream()).bufferedReader(Charsets.UTF_8).use { it.readText() }
                    } else {
                        String(rawBytes, Charsets.UTF_8)
                    }
                    val adCleaned = DuyBoxMovieCatalogEngine.stripVodHlsAdDiscontinuities(bodyText, currentUrl)
                    val phoneIp = getLocalPhoneIpv4(context) ?: "127.0.0.1"
                    val rewritten = rewriteHlsPlaylistForProxy(
                        playlistBody = adCleaned,
                        playlistUpstreamUrl = currentUrl,
                        proxyBaseUrl = "http://$phoneIp:$PROXY_PORT",
                        referer = ref,
                        userAgent = ua
                    )
                    writeSimpleHttp(out, 200, "application/vnd.apple.mpegurl; charset=utf-8", rewritten.toByteArray(Charsets.UTF_8))
                    return
                }

                val statusText = if (res.code == 206) "Partial Content" else "OK"
                val hdr = StringBuilder()
                hdr.append("HTTP/1.1 ${res.code} $statusText\r\n")
                hdr.append("Content-Type: $ctype\r\n")
                res.header("Content-Length")?.let { hdr.append("Content-Length: $it\r\n") }
                res.header("Content-Range")?.let { hdr.append("Content-Range: $it\r\n") }
                hdr.append("Accept-Ranges: bytes\r\n")
                hdr.append("transferMode.dlna.org: Streaming\r\n")
                hdr.append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n")
                hdr.append(CORS_AND_PNA_HEADERS)
                hdr.append("Connection: close\r\n\r\n")
                out.write(hdr.toString().toByteArray(Charsets.US_ASCII))
                if (!headOnly) {
                    res.body?.byteStream()?.use { inp ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                        }
                    }
                }
                out.flush()
            }
        } catch (e: Exception) {
            writeSimpleHttp(out, 502, "text/plain", "Upstream error: ${e.message}".toByteArray())
        }
    }

    private fun serveLocalContentUri(
        context: Context,
        entry: LocalMediaEntry,
        rangeHeader: String?,
        headOnly: Boolean,
        out: OutputStream
    ) {
        val resolver = context.applicationContext.contentResolver
        try {
            val snap = entry.cachedFile?.takeIf { it.exists() && it.length() > 0L }
            val totalLen = if (snap != null) {
                snap.length()
            } else {
                val afd = resolver.openAssetFileDescriptor(entry.uri, "r")
                val len = afd?.length ?: -1L
                afd?.close()
                len
            }
            val openStream: () -> java.io.InputStream? = {
                if (snap != null) snap.inputStream() else resolver.openInputStream(entry.uri)
            }

            if (totalLen > 0L && !rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
                val rangeSpec = rangeHeader.removePrefix("bytes=").substringBefore(",")
                val parts = rangeSpec.split("-")
                val start = parts.getOrNull(0)?.toLongOrNull()?.coerceIn(0L, totalLen - 1) ?: 0L
                val end = parts.getOrNull(1)?.toLongOrNull()?.coerceIn(start, totalLen - 1) ?: (totalLen - 1)
                val partLen = end - start + 1
                val hdr = "HTTP/1.1 206 Partial Content\r\n" +
                    "Content-Type: ${entry.mimeType}\r\n" +
                    "Content-Length: $partLen\r\n" +
                    "Content-Range: bytes $start-$end/$totalLen\r\n" +
                    "Accept-Ranges: bytes\r\n" +
                    "transferMode.dlna.org: Streaming\r\n" +
                    "contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n" +
                    CORS_AND_PNA_HEADERS +
                    "Connection: close\r\n\r\n"
                out.write(hdr.toByteArray(Charsets.US_ASCII))
                if (!headOnly) {
                    openStream()?.use { inp ->
                        var skipLeft = start
                        while (skipLeft > 0) {
                            val skipped = inp.skip(skipLeft)
                            if (skipped <= 0) break
                            skipLeft -= skipped
                        }
                        val buf = ByteArray(32 * 1024)
                        var remaining = partLen
                        while (remaining > 0) {
                            val r = inp.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            remaining -= r
                        }
                    }
                }
                out.flush()
                return
            }

            val hdr = StringBuilder("HTTP/1.1 200 OK\r\n")
                .append("Content-Type: ${entry.mimeType}\r\n")
                .apply { if (totalLen > 0L) append("Content-Length: $totalLen\r\n") }
                .append("Accept-Ranges: bytes\r\n")
                .append("transferMode.dlna.org: Streaming\r\n")
                .append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n")
                .append(CORS_AND_PNA_HEADERS)
                .append("Connection: close\r\n\r\n")
                .toString()
            out.write(hdr.toByteArray(Charsets.US_ASCII))
            if (!headOnly) {
                openStream()?.use { inp ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val r = inp.read(buf)
                        if (r <= 0) break
                        out.write(buf, 0, r)
                    }
                }
            }
            out.flush()
        } catch (e: Exception) {
            writeSimpleHttp(out, 500, "text/plain", "Local file read error: ${e.message}".toByteArray())
        }
    }

    private fun readHeaders(bis: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(1024)
        var p3 = 0; var p2 = 0; var p1 = 0; var n = 0
        while (n < 8192) {
            val b = bis.read()
            if (b == -1) return null
            baos.write(b); n++
            if ((p3 == 13 && p2 == 10 && p1 == 13 && b == 10) || (p1 == 10 && b == 10)) {
                return baos.toString("UTF-8")
            }
            p3 = p2; p2 = p1; p1 = b
        }
        return null
    }

    private const val CORS_AND_PNA_HEADERS =
        "Access-Control-Allow-Origin: *\r\n" +
        "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
        "Access-Control-Allow-Headers: Range, Content-Type, Origin, Accept\r\n" +
        "Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n" +
        "Access-Control-Allow-Private-Network: true\r\n"

    private fun writeSimpleHttp(out: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val dlnaHeaders = if (contentType.contains("mpegurl", ignoreCase = true)) {
            "transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n"
        } else ""
        val hdr = "HTTP/1.1 $code OK\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\n" +
            dlnaHeaders +
            CORS_AND_PNA_HEADERS +
            "Connection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun buildTvReceiverHtml(): String = """
        <!doctype html><html lang="vi"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>DuyBox Ultra Zero-App TV Receiver</title>
        <style>html,body{margin:0;background:#000;color:#fff;font-family:sans-serif;height:100%;display:flex;align-items:center;justify-content:center;overflow:hidden}
        video,img{width:100vw;height:100vh;object-fit:contain;display:none}#msg{text-align:center;color:#38bdf8;font-size:24px;font-weight:700}</style></head>
        <body><div id="msg">📡 DuyBox Ultra Zero-App TV Receiver — Sẵn sàng nhận phim/ảnh từ điện thoại...</div>
        <video id="v" controls autoplay playsinline></video><img id="img"/>
        <script>let last=0;async function poll(){try{const r=await fetch('/tv/state');const s=await r.json();
        if(s.updated_at&&s.updated_at!==last&&s.media_url){last=s.updated_at;document.getElementById('msg').style.display='none';
        const v=document.getElementById('v'),im=document.getElementById('img');
        if(s.media_type==='image'){v.pause();v.style.display='none';im.src=s.media_url;im.style.display='block';}
        else{im.style.display='none';v.src=s.media_url;v.style.display='block';v.play().catch(()=>{});}}}catch(e){}}
        setInterval(poll,1500);poll();</script></body></html>
    """.trimIndent()
}
