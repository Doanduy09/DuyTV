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
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
import java.util.concurrent.Executors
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

    private val highConcurrencyDispatcher = okhttp3.Dispatcher().apply {
        maxRequests = 128
        maxRequestsPerHost = 48
    }

    private val RAW_GITHUB_TO_JSDELIVR_RX =
        Regex("""^https?://raw\.githubusercontent\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$""", RegexOption.IGNORE_CASE)

    fun toJsDelivrMirrorUrlOrNull(url: String): String? {
        val m = RAW_GITHUB_TO_JSDELIVR_RX.matchEntire(url.trim()) ?: return null
        val (owner, repo, branch, path) = m.destructured
        return "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path"
    }

    fun isIspHtmlBlockPageResponse(contentType: String?, body: String?): Boolean {
        val ct = contentType?.lowercase().orEmpty()
        if (ct.contains("text/html") || ct.contains("application/xhtml")) return true
        val head = body?.trimStart()?.take(64)?.lowercase().orEmpty()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head") || head.startsWith("<meta")
    }

    // [VERIFIED-GOLDEN: anti-sinkhole-doh-public-dns | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
    private data class CachedDohRecord(val addresses: List<InetAddress>, val expiresAtMs: Long)
    private const val MAX_DOH_CACHE_ENTRIES = 512
    private val dohCache = ConcurrentHashMap<String, CachedDohRecord>()

    private val dohBootstrapClient = OkHttpClient.Builder()
        .connectTimeout(1200, TimeUnit.MILLISECONDS)
        .readTimeout(1400, TimeUnit.MILLISECONDS)
        .callTimeout(1500, TimeUnit.MILLISECONDS)
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname: String): List<InetAddress> = when (hostname) {
                "1.1.1.1" -> listOf(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)))
                "8.8.8.8" -> listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)))
                "9.9.9.9" -> listOf(InetAddress.getByAddress(byteArrayOf(9, 9, 9, 9)))
                else -> okhttp3.Dns.SYSTEM.lookup(hostname)
            }
        })
        .build()

    internal fun parseDohJsonPublicIpv4s(hostname: String, rawJson: String): List<InetAddress> {
        if (rawJson.isBlank()) return emptyList()
        return try {
            val ans = JSONObject(rawJson).optJSONArray("Answer") ?: return emptyList()
            val out = mutableListOf<InetAddress>()
            for (i in 0 until ans.length()) {
                val rec = ans.optJSONObject(i) ?: continue
                if (rec.optInt("type") != 1) continue
                val ipStr = rec.optString("data").trim()
                if (ipStr.isEmpty() || isPrivateOrLoopbackHost(ipStr)) continue
                val parts = ipStr.split(".")
                if (parts.size != 4) continue
                val raw4 = ByteArray(4)
                var valid = true
                for (k in 0..3) {
                    val v = parts[k].toIntOrNull()
                    if (v == null || v !in 0..255) { valid = false; break }
                    raw4[k] = v.toByte()
                }
                if (valid) out.add(InetAddress.getByAddress(hostname, raw4))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun raceMultiProviderDoh(cleanHost: String): List<InetAddress> {
        val enc = URLEncoder.encode(cleanHost, "UTF-8")
        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$enc&type=A" to "application/dns-json",
            "https://8.8.8.8/resolve?name=$enc&type=A" to "application/json",
            "https://9.9.9.9:5053/dns-query?name=$enc&type=A" to "application/dns-json"
        )
        val calls = endpoints.map { (ep, acceptHdr) ->
            dohBootstrapClient.newCall(Request.Builder().url(ep).header("Accept", acceptHdr).get().build())
        }
        val latch = java.util.concurrent.CountDownLatch(calls.size)
        val winner = java.util.concurrent.atomic.AtomicReference<List<InetAddress>?>(null)
        for (call in calls) {
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    latch.countDown()
                }
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                    try {
                        response.use { res ->
                            if (res.isSuccessful) {
                                val resolved = parseDohJsonPublicIpv4s(cleanHost, res.body?.string().orEmpty())
                                if (resolved.isNotEmpty() && winner.compareAndSet(null, resolved)) {
                                    calls.forEach { if (it !== call && !it.isCanceled()) it.cancel() }
                                    repeat(calls.size) { latch.countDown() }
                                    return
                                }
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        latch.countDown()
                    }
                }
            })
        }
        try {
            latch.await(1500, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {}
        calls.forEach { if (!it.isCanceled()) it.cancel() }
        return winner.get().orEmpty()
    }

    /**
     * DNS thông minh chống DNS-Sinkhole (127.0.0.1 / ::1 / RFC1918 / CGNAT 100.64/10 / Fake-IP 198.18/15) & chống DNS-Rebinding SSRF:
     * 1) Ưu tiên Dns.SYSTEM (0ms) nếu trả về IP public hợp lệ.
     * 2) Nếu router/nhà mạng bẻ hướng về Sinkhole hoặc chặn NXDOMAIN, tự đua song song 3 DoH IP trực tiếp (Cloudflare 1.1.1.1 + Google 8.8.8.8 + Quad9 9.9.9.9).
     */
    val smartPublicDns: okhttp3.Dns = object : okhttp3.Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val cleanHost = hostname.trim()
            if (isPrivateOrLoopbackHost(cleanHost)) {
                throw java.net.UnknownHostException("Blocked private/loopback upstream host: $cleanHost")
            }
            val sysPublic = try {
                okhttp3.Dns.SYSTEM.lookup(cleanHost).filter { addr ->
                    !addr.isLoopbackAddress && !addr.isAnyLocalAddress &&
                        !addr.isSiteLocalAddress && !addr.isLinkLocalAddress &&
                        !addr.isMulticastAddress &&
                        !isPrivateOrLoopbackHost(addr.hostAddress)
                }
            } catch (_: Exception) {
                emptyList()
            }
            if (sysPublic.isNotEmpty()) {
                return sysPublic.sortedBy { if (it is Inet4Address) 0 else 1 }
            }

            val cacheKey = cleanHost.lowercase(Locale.ROOT)
            val now = System.currentTimeMillis()
            val cached = dohCache[cacheKey]
            if (cached != null && now < cached.expiresAtMs && cached.addresses.isNotEmpty()) {
                return cached.addresses
            }
            val resolved = raceMultiProviderDoh(cleanHost)
            if (resolved.isNotEmpty()) {
                if (dohCache.size >= MAX_DOH_CACHE_ENTRIES) {
                    dohCache.entries.removeIf { it.value.expiresAtMs <= now }
                    if (dohCache.size >= MAX_DOH_CACHE_ENTRIES) {
                        dohCache.keys.firstOrNull()?.let { dohCache.remove(it) }
                    }
                }
                dohCache[cacheKey] = CachedDohRecord(resolved, now + 300_000L)
                return resolved
            }
            throw java.net.UnknownHostException("Unable to resolve public IP for $cleanHost")
        }
    }
    // [/VERIFIED-GOLDEN]

    internal val publicHttpClient: OkHttpClient get() = httpClient

    private val httpClient = OkHttpClient.Builder()
        .dispatcher(highConcurrencyDispatcher)
        .dns(smartPublicDns)
        .connectTimeout(3500, TimeUnit.MILLISECONDS)
        .readTimeout(12000, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    private val noRedirectProxyClient = OkHttpClient.Builder()
        .dispatcher(highConcurrencyDispatcher)
        .dns(smartPublicDns)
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
        val updatedAt: Long = 0L,
        val multiviewSecondaryUrl: String = "",
        val multiviewSecondaryTitle: String = ""
    )

    private data class PrefetchedHlsSegment(
        val bytes: ByteArray,
        val contentType: String,
        val fetchedAtMs: Long
    )

    private const val MAX_PREFETCH_ENTRIES = 4
    private const val MAX_PREFETCH_SEGMENT_BYTES = 1_800_000 // Cận cứng 1.8MB/segment (<7.2MB tổng RAM, 0% nguy cơ OOM 24/7!)
    private const val PREFETCH_TTL_MS = 25_000L
    private val prefetchedSegmentsLock = Any()
    private val prefetchedSegmentsLru = object : LinkedHashMap<String, PrefetchedHlsSegment>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PrefetchedHlsSegment>?): Boolean =
            size > MAX_PREFETCH_ENTRIES
    }
    private val prefetchInFlight = ConcurrentHashMap.newKeySet<String>()

    /**
     * Trích xuất URL phân đoạn media đầu tiên (`.ts` / `.m4s` ngay sau `#EXTINF`) để nạp ấm RAM (First-Segment Prefetch)
     * trong lúc Tivi đang bắt tay CastV2/DLNA, giúp giảm ~0.6s-1.1s độ trễ mở kênh/phim. Bỏ qua Master Variant Playlist.
     */
    internal fun extractFirstHlsMediaSegmentUrl(playlistBody: String, playlistUpstreamUrl: String): String? {
        if (!playlistBody.contains("#EXTINF", ignoreCase = true)) return null
        val baseUri = try { URI(playlistUpstreamUrl) } catch (_: Exception) { return null }
        var sawExtInf = false
        for (raw in playlistBody.lineSequence()) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            if (t.startsWith("#EXTINF", ignoreCase = true)) {
                sawExtInf = true
                continue
            }
            if (t.startsWith("#")) continue
            if (sawExtInf) {
                val resolved = try { baseUri.resolve(t).toString() } catch (_: Exception) { t }
                if (!resolved.substringBefore("?").endsWith(".m3u8", ignoreCase = true) &&
                    isAllowedPublicUpstreamUrl(resolved)
                ) {
                    return resolved
                }
                return null
            }
        }
        return null
    }

    private fun scheduleFirstSegmentPrefetchAsync(segUrl: String, referer: String, userAgent: String) {
        val now = System.currentTimeMillis()
        synchronized(prefetchedSegmentsLock) {
            val hit = prefetchedSegmentsLru[segUrl]
            if (hit != null && now - hit.fetchedAtMs < PREFETCH_TTL_MS) return
        }
        if (!prefetchInFlight.add(segUrl)) return
        scope.launch {
            try {
                val reqBuilder = Request.Builder().url(segUrl).header("User-Agent", userAgent)
                if (referer.isNotBlank()) reqBuilder.header("Referer", referer)
                httpClient.newCall(reqBuilder.build()).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val cl = res.header("Content-Length")?.toLongOrNull() ?: -1L
                    if (cl > MAX_PREFETCH_SEGMENT_BYTES) return@use
                    val stream = res.body?.byteStream() ?: return@use
                    val baos = ByteArrayOutputStream(256 * 1024)
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val r = stream.read(buf)
                        if (r <= 0) break
                        total += r
                        if (total > MAX_PREFETCH_SEGMENT_BYTES) return@use
                        baos.write(buf, 0, r)
                    }
                    if (total > 0) {
                        val ctype = res.header("Content-Type") ?: "video/mp2t"
                        synchronized(prefetchedSegmentsLock) {
                            prefetchedSegmentsLru[segUrl] = PrefetchedHlsSegment(baos.toByteArray(), ctype, System.currentTimeMillis())
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                prefetchInFlight.remove(segUrl)
            }
        }
    }

    // [VERIFIED-GOLDEN: priority-control-fastlane-and-isolated-media-pool | 2026-12-20 | DO NOT MODIFY UNLESS TARGETED]
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val acceptDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DuyBox-Accept8899").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }
    }.asCoroutineDispatcher()
    private val controlFastLaneDispatcher = java.util.concurrent.ThreadPoolExecutor(
        8,
        16,
        30L,
        TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(64),
        java.util.concurrent.ThreadFactory { r ->
            Thread(r, "DuyBox-CtrlFastLane").apply { isDaemon = true; priority = Thread.MAX_PRIORITY }
        },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    ).asCoroutineDispatcher()
    private val acceptBackpressureGate = java.util.concurrent.Semaphore(64)
    private val mediaStreamDispatcher = Executors.newFixedThreadPool(48) { r ->
        Thread(r, "DuyBox-MediaRelay").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val controlScope = CoroutineScope(SupervisorJob() + controlFastLaneDispatcher)
    private val streamGate = Semaphore(48)
    // [/VERIFIED-GOLDEN]
    private val activeProxyStreams = java.util.concurrent.atomic.AtomicInteger(0)
    private val totalProxiedBytes = java.util.concurrent.atomic.AtomicLong(0L)
    private val prefetchHitCount = java.util.concurrent.atomic.AtomicLong(0L)
    private val localMediaMap = ConcurrentHashMap<String, LocalMediaEntry>()
    private val webStateByTvIp = ConcurrentHashMap<String, WebReceiverState>()

    @Volatile private var serverJob: Job? = null
    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var webState = WebReceiverState()

    fun currentZeroAppState(): WebReceiverState = webState

    fun currentZeroAppStateForTv(tvIp: String): WebReceiverState {
        val clean = tvIp.trim()
        return if (clean.isNotEmpty()) (webStateByTvIp[clean] ?: webState) else webState
    }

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
        return a == 0 || a == 127 || a == 10 || a >= 224 ||
            (a == 192 && b == 168) || (a == 172 && b in 16..31) ||
            (a == 169 && b == 254) || (a == 100 && b in 64..127) ||
            (a == 198 && (b == 18 || b == 19))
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
            val candidates = listOfNotNull(GITHUB_CLEAN_M3U_URL, toJsDelivrMirrorUrlOrNull(GITHUB_CLEAN_M3U_URL))
            for (m3uUrl in candidates) {
                try {
                    val req = Request.Builder().url(m3uUrl).get().build()
                    val loaded = httpClient.newCall(req).execute().use { res ->
                        if (!res.isSuccessful) false
                        else {
                            val body = res.body?.string().orEmpty()
                            if (isIspHtmlBlockPageResponse(res.header("Content-Type"), body)) false
                            else {
                                val parsed = parseCleanM3uStreams(body)
                                if (parsed.isNotEmpty()) {
                                    cachedM3uEntries = parsed
                                    lastM3uFetchMs = now
                                    true
                                } else false
                            }
                        }
                    }
                    if (loaded) break
                } catch (_: Exception) {}
            }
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
            .dns(smartPublicDns)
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
        userAgent: String = "",
        manifestSplitDirectHttpsSegments: Boolean = false
    ): String {
        val baseUri = try { URI(playlistUpstreamUrl) } catch (_: Exception) { return playlistBody }
        val refParam = if (referer.isNotBlank()) "&ref=${URLEncoder.encode(referer, "UTF-8")}" else ""
        val uaParam = if (userAgent.isNotBlank()) "&ua=${URLEncoder.encode(userAgent, "UTF-8")}" else ""
        val isMasterPlaylist = playlistBody.contains("#EXT-X-STREAM-INF", ignoreCase = true)
        val allowDirectSegments = manifestSplitDirectHttpsSegments && referer.isBlank() && !isMasterPlaylist
        val splitParam = if (manifestSplitDirectHttpsSegments) "&split=1" else ""
        return playlistBody.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> {
                    if (trimmed.contains("URI=\"")) {
                        REGEX_HLS_TAG_URI.replace(line) { m ->
                            val rawTagUri = m.groupValues[1]
                            val abs = try { baseUri.resolve(rawTagUri).toString() } catch (_: Exception) { rawTagUri }
                            val isSubM3u8 = abs.substringBefore("?").endsWith(".m3u8", ignoreCase = true)
                            if (allowDirectSegments && !isSubM3u8 && abs.startsWith("https://", ignoreCase = true)) {
                                "URI=\"$abs\""
                            } else {
                                "URI=\"$proxyBaseUrl/proxy?url=${URLEncoder.encode(abs, "UTF-8")}$refParam$uaParam$splitParam\""
                            }
                        }
                    } else {
                        line
                    }
                }
                else -> {
                    val abs = try { baseUri.resolve(trimmed).toString() } catch (_: Exception) { trimmed }
                    if (allowDirectSegments && abs.startsWith("https://", ignoreCase = true)) {
                        abs
                    } else {
                        "$proxyBaseUrl/proxy?url=${URLEncoder.encode(abs, "UTF-8")}$refParam$uaParam$splitParam"
                    }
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
            if (cm != null) {
                // Ưu tiên tuyệt đối card Wi-Fi / Ethernet nội bộ (chống lấy nhầm IP 4G/5G CGNAT 10.x.x.x khi Router lạ chưa có WAN hoặc mở Captive Portal!)
                val allNets = cm.allNetworks.toList()
                for (transport in intArrayOf(
                    android.net.NetworkCapabilities.TRANSPORT_WIFI,
                    android.net.NetworkCapabilities.TRANSPORT_ETHERNET
                )) {
                    for (net in allNets) {
                        val caps = cm.getNetworkCapabilities(net) ?: continue
                        if (!caps.hasTransport(transport)) continue
                        val ipv4 = cm.getLinkProperties(net)?.linkAddresses
                            ?.map { it.address }
                            ?.filterIsInstance<Inet4Address>()
                            ?.firstOrNull { !it.isLoopbackAddress && !it.isAnyLocalAddress }
                            ?.hostAddress
                        if (!ipv4.isNullOrBlank()) return ipv4
                    }
                }
            }
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                val n = nif.name.lowercase(Locale.ROOT)
                if (!nif.isUp || nif.isLoopback) continue
                if (!n.startsWith("wlan") && !n.startsWith("eth") && !n.startsWith("ap") && !n.startsWith("rndis")) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val a = addrs.nextElement()
                    if (a is Inet4Address && !a.isLoopbackAddress) return a.hostAddress
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Tự phục hồi trên các máy Android đã root (như Z Flip3 chạy script lab/Magisk): nếu interface `lo` bị gắn nhầm
     * một dải `/8..30` trùng với lớp mạng Wi-Fi thật (vd: `192.168.1.1/24 dev lo` làm bảng định tuyến `local` nuốt sạch gói tin tới Tivi `.218` / `.169`),
     * hệ thống tự gỡ prefix `/24` thừa trên `lo` để khôi phục 100% đường truyền LAN ra `wlan0`.
     */
    fun healCollidingLoopbackSubnetIfNeeded(context: Context) {
        try {
            val wlanIp = getLocalPhoneIpv4(context) ?: return
            val parts = wlanIp.split(".")
            if (parts.size != 4) return
            val prefix24 = "${parts[0]}.${parts[1]}.${parts[2]}."
            val loIf = java.net.NetworkInterface.getByName("lo") ?: return
            for (ia in loIf.interfaceAddresses) {
                val addr = ia.address as? Inet4Address ?: continue
                val host = addr.hostAddress ?: continue
                val maskLen = ia.networkPrefixLength.toInt()
                if (!host.startsWith("127.") && host.startsWith(prefix24) && maskLen in 8..31) {
                    val safeCidr = "$host/$maskLen"
                    if (Regex("""^\d{1,3}(?:\.\d{1,3}){3}/\d{1,2}$""").matches(safeCidr)) {
                        val p = Runtime.getRuntime().exec(arrayOf("su", "-c", "ip addr del $safeCidr dev lo"))
                        p.waitFor()
                        Log.i(TAG, "Self-healed colliding loopback subnet on lo: $safeCidr (wlan0=$wlanIp)")
                    }
                }
            }
        } catch (_: Exception) {}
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

    fun updateWebReceiverMedia(mediaUrl: String, isPhoto: Boolean, title: String, targetTvIp: String? = null) {
        val next = WebReceiverState(
            mediaUrl = mediaUrl,
            mediaType = if (isPhoto) "image" else "video",
            title = title,
            updatedAt = System.currentTimeMillis()
        )
        val cleanTv = targetTvIp?.trim().orEmpty()
        if (cleanTv.isNotEmpty() && cleanTv != WirelessTvCastEngine.LOCAL_HOST_IP) {
            webStateByTvIp[cleanTv] = next
        }
        webState = next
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
        var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null
        try {
            val appCtx = DuyBoxTvPresentationEngine.peekAppContext()
            if (appCtx != null) {
                val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
                multicastLock = wm?.createMulticastLock("duybox_ssdp_mcast")?.apply {
                    setReferenceCounted(false)
                    runCatching { acquire() }
                }
            }
            val bindSock = runCatching {
                val wifiIp = appCtx?.let { getLocalPhoneIpv4(it) }
                if (!wifiIp.isNullOrBlank()) DatagramSocket(InetSocketAddress(wifiIp, 0)) else DatagramSocket()
            }.getOrElse { DatagramSocket() }
            bindSock.use { sock ->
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
        } finally {
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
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
        DuyBoxWifiTurboEngine.reconcileOrphanBackupIfIdleAsync(appCtx)
        serverJob = CoroutineScope(SupervisorJob() + acceptDispatcher).launch {
            healCollidingLoopbackSubnetIfNeeded(appCtx)
            while (isActive) {
                try {
                    val ss = ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(PROXY_PORT), 256)
                    }
                    serverSocket = ss
                    Log.i(TAG, "ZeroApp Local Relay Proxy listening on :$PROXY_PORT (Priority Control Fast-Lane enabled)")
                    while (isActive && !ss.isClosed) {
                        val client = ss.accept()
                        if (!acceptBackpressureGate.tryAcquire(1200, TimeUnit.MILLISECONDS)) {
                            runCatching { client.close() }
                            continue
                        }
                        try {
                            controlScope.launch {
                                try {
                                    handleProxyClient(appCtx, client)
                                } finally {
                                    acceptBackpressureGate.release()
                                    try { client.close() } catch (_: Exception) {}
                                }
                            }
                        } catch (_: Exception) {
                            acceptBackpressureGate.release()
                            runCatching { client.close() }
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

    private suspend fun handleProxyClient(context: Context, socket: Socket) {
        try {
            socket.soTimeout = 15000
            runCatching {
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.sendBufferSize = 256 * 1024
            }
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
                val signedCastScreen = rawPath.startsWith("/tvbox-screen.jpg") &&
                    DuyBoxWebControlCenter.constantTimeEqualsPure(parseQueryParams(rawPath)["sig"], DuyBoxWebControlCenter.castMediaToken)
                val isMediaPath = rawPath.startsWith("/proxy") ||
                    rawPath.startsWith("/local/") ||
                    signedCastScreen ||
                    rawPath.startsWith("/tv/insight.vtt")
                if (!isMediaPath) {
                    writeSimpleHttp(out, 403, "text/plain", "Cross-origin preflight denied".toByteArray())
                    return
                }
                val corsPreflight = "HTTP/1.1 204 No Content\r\n" +
                    CORS_AND_PNA_HEADERS +
                    "Content-Length: 0\r\nConnection: close\r\n\r\n"
                out.write(corsPreflight.toByteArray(Charsets.US_ASCII))
                out.flush()
                return
            }

            when {
                method == "GET" && rawPath == "/peer-health" -> {
                    val wifiSnap = DuyBoxRouterRelayEngine.readLiveWifiSignalAndGateway(context)
                    val phySnap = DuyBoxWifiTurboEngine.readLivePhySnapshot(context)
                    val effectiveLinkMbps = if (phySnap.linkSpeedMbps > 0) phySnap.linkSpeedMbps else wifiSnap.linkSpeedMbps
                    val effectiveRssiDbm = if (phySnap.rssiDbm > -120) phySnap.rssiDbm else wifiSnap.rssiDbm
                    val json = JSONObject()
                        .put("status", "ok")
                        .put("service", "DuyBox-ZeroApp-Proxy")
                        .put("port", PROXY_PORT)
                        .put("model", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim())
                        .put("wifi_rssi_dbm", effectiveRssiDbm)
                        .put("wifi_link_mbps", effectiveLinkMbps)
                        .toString()
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && (rawPath == "/hub/phones.json" || rawPath.startsWith("/hub/phones.json?")) -> {
                    if (DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"]) == null) {
                        writeSimpleHttp(out, 401, "application/json", """{"ok":false,"err":"auth_required"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val force = parseQueryParams(rawPath)["refresh"] == "1"
                    val json = DuyBoxWebControlCenter.buildHubPhonesDiscoveryJson(context, forceRefresh = force)
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                }
                method == "POST" && rawPath == "/hub/phones" -> {
                    val sess = DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"])
                    val okAuth = DuyBoxWebControlCenter.isAuthorizedActionRequestPure(
                        xDuyBoxClient = reqHeaders["x-duybox-client"],
                        originHeader = reqHeaders["origin"],
                        refererHeader = reqHeaders["referer"],
                        hostHeader = reqHeaders["host"],
                        submittedCsrfToken = reqHeaders["x-duybox-token"],
                        sessionCsrfToken = sess?.csrfToken,
                        payloadType = "hub_phones",
                        submittedMeshToken = null,
                        configuredMeshSecret = ""
                    )
                    if (!okAuth) {
                        writeSimpleHttp(out, 403, "application/json", """{"ok":false,"err":"auth_or_csrf_blocked"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val cLen = (reqHeaders["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 1024)
                    val bodyBytes = ByteArray(cLen)
                    var readTotal = 0
                    while (readTotal < cLen) {
                        val r = bis.read(bodyBytes, readTotal, cLen - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                    val payload = runCatching { JSONObject(String(bodyBytes, 0, readTotal, Charsets.UTF_8)) }.getOrNull() ?: JSONObject()
                    val op = payload.optString("op", "add").trim().lowercase(Locale.ROOT)
                    val ip = payload.optString("ip", "").trim()
                    val done = if (op == "remove") DuyBoxWebControlCenter.removeSavedHubPhoneIp(context, ip)
                    else DuyBoxWebControlCenter.addSavedHubPhoneIp(context, ip)
                    if (done) {
                        writeSimpleHttp(out, 200, "application/json; charset=utf-8", """{"ok":true}""".toByteArray(Charsets.UTF_8))
                    } else {
                        writeSimpleHttp(out, 400, "application/json; charset=utf-8", """{"ok":false,"err":"invalid_peer_ip"}""".toByteArray(Charsets.UTF_8))
                    }
                }
                (method == "GET" || method == "POST") && rawPath.startsWith("/peer/") -> {
                    val sess = DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"])
                    if (sess == null || !DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(reqHeaders["origin"], reqHeaders["referer"], reqHeaders["host"])) {
                        writeSimpleHttp(out, 403, "application/json", """{"ok":false,"err":"auth_or_csrf_blocked"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    if (method == "POST" && !DuyBoxWebControlCenter.isAuthorizedActionRequestPure(
                            xDuyBoxClient = reqHeaders["x-duybox-client"],
                            originHeader = reqHeaders["origin"],
                            refererHeader = reqHeaders["referer"],
                            hostHeader = reqHeaders["host"],
                            submittedCsrfToken = reqHeaders["x-duybox-token"],
                            sessionCsrfToken = sess.csrfToken,
                            payloadType = "peer_proxy",
                            submittedMeshToken = null,
                            configuredMeshSecret = ""
                        )
                    ) {
                        writeSimpleHttp(out, 403, "application/json", """{"ok":false,"err":"auth_or_csrf_blocked"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val rest = rawPath.removePrefix("/peer/")
                    val targetIp = rest.substringBefore("/").trim()
                    val subPath = "/" + rest.substringAfter("/", "")
                    val localIp = getLocalPhoneIpv4(context)
                    if (!DuyBoxWebControlCenter.isAllowedPeerHubTargetPure(localIp, targetIp) ||
                        !DuyBoxWebControlCenter.isAllowedPeerProxyPathPure(subPath)
                    ) {
                        writeSimpleHttp(out, 400, "application/json", """{"ok":false,"err":"peer_target_or_path_blocked"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val postBody: ByteArray? = if (method == "POST") {
                        val cLen = (reqHeaders["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 4096)
                        val buf = ByteArray(cLen)
                        var readTotal = 0
                        while (readTotal < cLen) {
                            val r = bis.read(buf, readTotal, cLen - readTotal)
                            if (r <= 0) break
                            readTotal += r
                        }
                        buf.copyOf(readTotal)
                    } else null
                    val meshSec = DuyBoxPhoneMeshEngine.getConfiguredMeshSecret(context)
                    val peerReqBuilder = Request.Builder()
                        .url("http://$targetIp:$PROXY_PORT$subPath")
                        .header("Connection", "close")
                        .header("X-DuyBox-Client", "tv-os")
                    if (meshSec.isNotBlank()) peerReqBuilder.header("X-DuyBox-Mesh-Token", meshSec)
                    if (method == "POST") {
                        val bodyObj = okhttp3.RequestBody.create(
                            "application/json; charset=utf-8".toMediaType(),
                            postBody ?: ByteArray(0)
                        )
                        peerReqBuilder.post(bodyObj)
                    } else {
                        peerReqBuilder.get()
                    }
                    val peerClient = httpClient.newBuilder()
                        .connectTimeout(600, TimeUnit.MILLISECONDS)
                        .readTimeout(2500, TimeUnit.MILLISECONDS)
                        .followRedirects(false)
                        .build()
                    runCatching {
                        peerClient.newCall(peerReqBuilder.build()).execute().use { pr ->
                            val ctype = DuyBoxRamHyperCacheEngine.sanitizeContentTypePure(pr.header("Content-Type"), "application/octet-stream")
                            val rawBytes = pr.body?.bytes() ?: ByteArray(0)
                            writeSimpleHttp(out, pr.code, ctype, rawBytes)
                        }
                    }.onFailure {
                        writeSimpleHttp(out, 502, "application/json", """{"ok":false,"err":"peer_unreachable"}""".toByteArray(Charsets.UTF_8))
                    }
                }
                method == "GET" && (rawPath == "/status" || rawPath.startsWith("/status?")) -> {
                    if (DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"]) == null) {
                        writeSimpleHttp(out, 401, "application/json", """{"ok":false,"err":"auth_required"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val roomsJson = JSONObject()
                    for (r in BluetoothRemoteEngine.lockedRoomsFlow.value) {
                        val ws = webStateByTvIp[r.tvIp]
                        val mc = DuyBoxTvPresentationEngine.peekProjectedMouseCursor(r.tvIp)
                        roomsJson.put(
                            r.tvIp,
                            JSONObject()
                                .put("name", r.tvName)
                                .put("alias", BluetoothRemoteEngine.getCustomTvAlias(r.tvIp))
                                .put("remote", r.lockedRemoteName)
                                .put("descriptors", org.json.JSONArray(r.lockedRemoteDescriptors.toList()))
                                .put("media_title", ws?.title.orEmpty())
                                .put("media_url", ws?.mediaUrl.orEmpty())
                                .put("dashboard_projected", DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(r.tvIp))
                                .put("mouse_x", mc?.x?.toInt() ?: -1)
                                .put("mouse_y", mc?.y?.toInt() ?: -1)
                                .put("mouse_hover", mc?.hoverLabel.orEmpty())
                                .put("mouse_zone", mc?.specialZone.orEmpty())
                        )
                    }
                    val dexProf = DuyBoxDexHybridEngine.detectProfile(context, WirelessTvCastEngine.getActiveTargetIp(context))
                    val wifiSnap = DuyBoxRouterRelayEngine.readLiveWifiSignalAndGateway(context)
                    val (routerRelayUp, routerName) = DuyBoxRouterRelayEngine.isRouterEdgeRelayOnline(wifiSnap.gatewayIp)
                    val meshCfg = DuyBoxPhoneMeshEngine.readConfig(context)
                    val meshSatJson = JSONObject()
                    DuyBoxPhoneMeshEngine.getKnownSatellites().forEach { (k, v) -> meshSatJson.put(k, v) }
                    val boseJson = JSONObject()
                    GoogleCastV2Client.getExternalSpeakerFullAudioIps().forEach { (k, v) -> boseJson.put(k, v) }
                    val routerEnvMode = if (routerRelayUp) "HOME_OPENWRT_EDGE_RELAY" else "FOREIGN_STANDARD_ROUTER_NAT_OFFLOAD"
                    val aiSt = DuyBoxAiSuperResAndOsGovernor.snapshotState(context)
                    val phySnap = DuyBoxWifiTurboEngine.readLivePhySnapshot(context)
                    val ramSnap = DuyBoxRamHyperCacheEngine.snapshotTelemetry(context)
                    val effectiveLinkMbps = if (phySnap.linkSpeedMbps > 0) phySnap.linkSpeedMbps else wifiSnap.linkSpeedMbps
                    val effectiveRssiDbm = if (phySnap.rssiDbm > -120) phySnap.rssiDbm else wifiSnap.rssiDbm
                    val wifiPhyJson = JSONObject()
                        .put("ssid", phySnap.ssid)
                        .put("bssid", phySnap.bssid)
                        .put("freq_mhz", phySnap.freqMhz)
                        .put("channel", phySnap.channelNum)
                        .put("band", phySnap.bandLabel)
                        .put("rssi_dbm", effectiveRssiDbm)
                        .put("link_mbps", effectiveLinkMbps)
                        .put("tx_mbps", phySnap.txLinkMbps)
                        .put("rx_mbps", phySnap.rxLinkMbps)
                        .put("max_mbps", phySnap.maxSupportedMbps)
                        .put("standard", phySnap.wifiStandard)
                        .put("hi_perf_locked", phySnap.hiPerfLocked)
                        .put("steer_count", phySnap.steerCount)
                        .put("last_steer_note", phySnap.lastSteerNote)
                    val ramCacheJson = JSONObject()
                        .put("used_bytes", ramSnap.usedBytes)
                        .put("reserved_bytes", ramSnap.reservedBytes)
                        .put("peak_live_bytes", ramSnap.peakLiveBytes)
                        .put("budget_bytes", ramSnap.budgetBytes)
                        .put("target_budget_bytes", ramSnap.targetBudgetBytes)
                        .put("entries", ramSnap.cachedEntries)
                        .put("pinned_entries", ramSnap.pinnedEntries)
                        .put("in_flight", ramSnap.inFlightCount)
                        .put("hits", ramSnap.hitCount)
                        .put("coalesced", ramSnap.coalescedCount)
                        .put("misses", ramSnap.missCount)
                        .put("prefetched", ramSnap.prefetchedCount)
                        .put("hit_rate_pct", ramSnap.hitRatePct)
                        .put("phone_total_ram_mb", ramSnap.phoneTotalRamMb)
                        .put("phone_avail_ram_mb", ramSnap.phoneAvailRamMb)
                        .put("jvm_used_mb", ramSnap.jvmHeapUsedMb)
                        .put("jvm_max_mb", ramSnap.jvmHeapMaxMb)
                    val json = JSONObject()
                        .put("status", "ok")
                        .put("service", "DuyBox-ZeroApp-Proxy")
                        .put("port", PROXY_PORT)
                        .put("ai_superres_mode", aiSt.mode.code)
                        .put("ai_detected_tv_tier", aiSt.detectedTvTier.shortBadge)
                        .put("ai_target_output_tier", aiSt.targetOutputTier.shortBadge)
                        .put("ai_scene_genre", aiSt.activeGenre.badgeVi)
                        .put("ai_hls_upgrades", aiSt.hlsManifestUpgradedCount)
                        .put("battery_temp_c", aiSt.batteryTempC.toDouble())
                        .put("thermal_healthy", aiSt.thermalHealthy)
                        .put("local_items", localMediaMap.size)
                        .put("active_proxy_streams", activeProxyStreams.get())
                        .put("total_proxied_bytes", totalProxiedBytes.get())
                        .put("prefetch_hits", maxOf(prefetchHitCount.get(), ramSnap.hitCount))
                        .put("dex_supported", dexProf.samsungKnoxDesktopSupported)
                        .put("dex_active_display_id", dexProf.externalTvDisplayId ?: -1)
                        .put("display_engine_tier", dexProf.activeTier.code)
                        .put("router_gateway_ip", wifiSnap.gatewayIp.orEmpty())
                        .put("router_relay_online", routerRelayUp)
                        .put("router_relay_name", routerName)
                        .put("router_env_mode", routerEnvMode)
                        .put("wifi_rssi_dbm", effectiveRssiDbm)
                        .put("wifi_link_mbps", effectiveLinkMbps)
                        .put("wifi_weak_zerohop", wifiSnap.isWeakOrDistant)
                        .put("adaptive_bitrate_cap_bps", DuyBoxRouterRelayEngine.computeMaxSafeProxyBitrateBpsPure(effectiveRssiDbm, effectiveLinkMbps))
                        .put("wifi_phy", wifiPhyJson)
                        .put("ram_hypercache", ramCacheJson)
                        .put("peer_lan_nodes", org.json.JSONArray(DuyBoxRouterRelayEngine.getRegisteredPeerLanIps()))
                        .put("saved_tv_workspaces", PerTvWorkspaceEngine.ensureLoaded(context).size)
                        .put("last_route_mode", DuyBoxRouterRelayEngine.latestRouteDecision()?.mode?.code.orEmpty())
                        .put("last_zap_ms", GoogleCastV2Client.getLastZapLatencyMs())
                        .put("last_zap_fast_hit", GoogleCastV2Client.wasLastZapFastPathHit())
                        .put("bose_full_audio_ips", boseJson)
                        .put("mesh_role", meshCfg.role.code)
                        .put("mesh_master_ip", meshCfg.masterHubIp)
                        .put("mesh_assigned_tv_ip", meshCfg.assignedFloorTvIp)
                        .put("mesh_floor_label", meshCfg.floorLabel)
                        .put("mesh_forwarded_count", DuyBoxPhoneMeshEngine.getForwardedMeshEventCount())
                        .put("mesh_received_count", DuyBoxPhoneMeshEngine.getReceivedMeshEventCount())
                        .put("mesh_satellites", meshSatJson)
                        .put("oled_blackout", DuyBoxTvPresentationEngine.oledBlackoutRemoteModeFlow.value)
                        .put("phone_ai_summary", PhoneGeminiBridgeEngine.detectInstalledPhoneAi(context).summaryBadge())
                        .put("backdrop_blur_us", DuyBoxTvPresentationEngine.getLastBackdropBlurMicros())
                        .put("backdrop_blur_render_us", DuyBoxTvPresentationEngine.getLastBackdropBlurRenderMicros())
                        .put("auto_screen_off_sec", DuyBoxTvPresentationEngine.getAutoPhoneScreenOffDelaySec(context))
                        .put("rooms", roomsJson)
                        .toString()
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && rawPath.startsWith("/tv/state") -> {
                    if (DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"]) == null) {
                        writeSimpleHttp(out, 401, "application/json", """{"ok":false,"err":"auth_required"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val tvIp = parseQueryParams(rawPath)["tv"].orEmpty().trim()
                    val s = if (tvIp.isNotEmpty()) (webStateByTvIp[tvIp] ?: WebReceiverState()) else webState
                    val json = JSONObject()
                        .put("media_url", s.mediaUrl)
                        .put("media_type", s.mediaType)
                        .put("title", s.title)
                        .put("updated_at", s.updatedAt)
                        .put("multiview_url", s.multiviewSecondaryUrl)
                        .put("multiview_title", s.multiviewSecondaryTitle)
                        .toString()
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && rawPath.startsWith("/tv/insight.vtt") -> {
                    val vtt = DuyBoxSuperIntelligenceEngine.buildWebVttSidecarPayload()
                    writeSimpleHttp(out, 200, "text/vtt; charset=utf-8", vtt.toByteArray(Charsets.UTF_8), allowCrossOriginMedia = true)
                }
                method == "GET" && rawPath.startsWith("/tv/dashboard.json") -> {
                    if (DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"]) == null) {
                        writeSimpleHttp(out, 401, "application/json", """{"ok":false,"err":"auth_required"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val params = parseQueryParams(rawPath)
                    val clientVer = params["v"]?.toLongOrNull() ?: -1L
                    val roomTvIp = params["tv"].orEmpty().trim()
                    val phoneIp = getLocalPhoneIpv4(context) ?: "127.0.0.1"
                    val json = DuyBoxTvPresentationEngine.exportDashboardJson(
                        clientKnownVersion = clientVer,
                        phoneBaseUrl = "http://$phoneIp:$PROXY_PORT",
                        targetTvIp = roomTvIp
                    )
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", json.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && rawPath.startsWith("/bt/devices.json") -> {
                    if (DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"]) == null) {
                        writeSimpleHttp(out, 401, "application/json", """{"ok":false,"err":"auth_required"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val payload = DuyBoxWebControlCenter.buildBtDevicesJson(context)
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", payload.toByteArray(Charsets.UTF_8))
                }
                method == "GET" && rawPath.startsWith("/tv/rooms.json") -> {
                    if (DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"]) == null) {
                        writeSimpleHttp(out, 401, "application/json", """{"ok":false,"err":"auth_required"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val roomsPayload = DuyBoxWebControlCenter.buildRoomsDiscoveryJson(context)
                    writeSimpleHttp(out, 200, "application/json; charset=utf-8", roomsPayload.toByteArray(Charsets.UTF_8))
                }
                method == "POST" && rawPath.startsWith("/web/auth") -> {
                    if (reqHeaders["x-duybox-client"] != "tv-os" ||
                        !DuyBoxWebControlCenter.isSameHostLanOriginOrRefererPure(reqHeaders["origin"], reqHeaders["referer"], reqHeaders["host"])
                    ) {
                        writeSimpleHttp(out, 403, "application/json", """{"ok":false,"err":"csrf_blocked"}""".toByteArray(Charsets.UTF_8))
                    } else {
                        val cLen = (reqHeaders["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 1024)
                        val bodyBytes = ByteArray(cLen)
                        var readTotal = 0
                        while (readTotal < cLen) {
                            val r = bis.read(bodyBytes, readTotal, cLen - readTotal)
                            if (r <= 0) break
                            readTotal += r
                        }
                        val payload = runCatching { JSONObject(String(bodyBytes, 0, readTotal, Charsets.UTF_8)) }.getOrNull() ?: JSONObject()
                        val pinOrKey = payload.optString("pin", payload.optString("key", "")).trim()
                        val (code, sess) = DuyBoxWebControlCenter.verifyPinOrKeyAndIssueSession(context, remoteIp.orEmpty(), pinOrKey)
                        if (code == 200 && sess != null) {
                            val cookieHdr = "Set-Cookie: duybox_sid=${sess.sid}; HttpOnly; SameSite=Strict; Path=/\r\n"
                            writeSimpleHttp(out, 200, "application/json; charset=utf-8", """{"ok":true}""".toByteArray(Charsets.UTF_8), extraHeaders = cookieHdr)
                        } else {
                            val errCode = if (code == 429) "rate_limited" else "invalid_pin"
                            writeSimpleHttp(out, code, "application/json; charset=utf-8", """{"ok":false,"err":"$errCode"}""".toByteArray(Charsets.UTF_8))
                        }
                    }
                }
                method == "POST" && rawPath.startsWith("/tv/action") -> {
                    val cLen = (reqHeaders["content-length"]?.toIntOrNull() ?: 0).coerceIn(0, 4096)
                    val bodyBytes = ByteArray(cLen)
                    var readTotal = 0
                    while (readTotal < cLen) {
                        val r = bis.read(bodyBytes, readTotal, cLen - readTotal)
                        if (r <= 0) break
                        readTotal += r
                    }
                    val payload = runCatching { JSONObject(String(bodyBytes, 0, readTotal, Charsets.UTF_8)) }.getOrNull() ?: JSONObject()
                    val sess = DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"])
                    val authorized = DuyBoxWebControlCenter.isAuthorizedActionRequestPure(
                        xDuyBoxClient = reqHeaders["x-duybox-client"],
                        originHeader = reqHeaders["origin"],
                        refererHeader = reqHeaders["referer"],
                        hostHeader = reqHeaders["host"],
                        submittedCsrfToken = reqHeaders["x-duybox-token"],
                        sessionCsrfToken = sess?.csrfToken,
                        payloadType = payload.optString("type", ""),
                        submittedMeshToken = reqHeaders["x-duybox-mesh-token"],
                        configuredMeshSecret = DuyBoxPhoneMeshEngine.getConfiguredMeshSecret(context)
                    )
                    if (!authorized) {
                        writeSimpleHttp(out, 403, "application/json", """{"ok":false,"err":"auth_or_csrf_blocked"}""".toByteArray(Charsets.UTF_8))
                    } else {
                        val queryTv = parseQueryParams(rawPath)["tv"].orEmpty().trim()
                        if (queryTv.isNotEmpty() && !payload.has("tvIp")) payload.put("tvIp", queryTv)
                        handleTvWebOsAction(context, payload)
                        writeSimpleHttp(out, 200, "application/json; charset=utf-8", """{"ok":true}""".toByteArray(Charsets.UTF_8))
                    }
                }
                method == "GET" && (rawPath == "/web" || rawPath.startsWith("/web?") || rawPath == "/remote" || rawPath.startsWith("/remote?")) -> {
                    val params = parseQueryParams(rawPath)
                    val tvParam = params["tv"].orEmpty().trim().ifEmpty { WirelessTvCastEngine.getActiveTargetIp(context) }
                    val keyParam = params["k"].orEmpty().trim()
                    var cookieHdr = ""
                    var sess = DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"])
                    if (sess == null && keyParam.isNotEmpty()) {
                        val (code, issued) = DuyBoxWebControlCenter.verifyPinOrKeyAndIssueSession(context, remoteIp.orEmpty(), keyParam)
                        if (code == 200 && issued != null) {
                            sess = issued
                            cookieHdr = "Set-Cookie: duybox_sid=${issued.sid}; HttpOnly; SameSite=Strict; Path=/\r\n"
                        }
                    }
                    if (sess == null) {
                        val gateHtml = DuyBoxWebControlCenter.buildPinAuthGateHtml(context, rawPath)
                        writeSimpleHttp(out, 200, "text/html; charset=utf-8", gateHtml.toByteArray(Charsets.UTF_8))
                    } else {
                        val html = DuyBoxWebControlCenter.buildMultiTvControlCenterHtml(context, tvParam, sess.csrfToken)
                        writeSimpleHttp(out, 200, "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8), extraHeaders = cookieHdr)
                    }
                }
                method == "GET" && (rawPath == "/tv" || rawPath == "/" || rawPath.startsWith("/tv?")) -> {
                    val params = parseQueryParams(rawPath)
                    val keyParam = params["k"].orEmpty().trim()
                    var cookieHdr = ""
                    var sess = DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"])
                    if (sess == null && keyParam.isNotEmpty()) {
                        val (code, issued) = DuyBoxWebControlCenter.verifyPinOrKeyAndIssueSession(context, remoteIp.orEmpty(), keyParam)
                        if (code == 200 && issued != null) {
                            sess = issued
                            cookieHdr = "Set-Cookie: duybox_sid=${issued.sid}; HttpOnly; SameSite=Strict; Path=/\r\n"
                        }
                    }
                    if (sess == null) {
                        val gateHtml = DuyBoxWebControlCenter.buildPinAuthGateHtml(context, rawPath)
                        writeSimpleHttp(out, 200, "text/html; charset=utf-8", gateHtml.toByteArray(Charsets.UTF_8))
                    } else {
                        writeSimpleHttp(out, 200, "text/html; charset=utf-8", buildTvReceiverHtml(sess.csrfToken).toByteArray(Charsets.UTF_8), extraHeaders = cookieHdr)
                    }
                }
                (method == "GET" || method == "HEAD") && rawPath.startsWith("/tvbox-screen.jpg") -> {
                    val params = parseQueryParams(rawPath)
                    val hasSession = DuyBoxWebControlCenter.resolveValidSessionFromCookie(reqHeaders["cookie"]) != null
                    val hasCastSig = DuyBoxWebControlCenter.constantTimeEqualsPure(params["sig"], DuyBoxWebControlCenter.getOrCreateCastMediaToken(context))
                    if (!hasSession && !hasCastSig) {
                        writeSimpleHttp(out, 401, "application/json", """{"ok":false,"err":"auth_required"}""".toByteArray(Charsets.UTF_8))
                        return
                    }
                    val roomTvIp = params["tv"].orEmpty().trim()
                    val jpegBytes = DuyBoxTvPresentationEngine.renderZeroAppDashboardJpegForTv(roomTvIp, context)
                    val secHdrs = if (hasCastSig) CORS_AND_PNA_HEADERS else "X-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\n"
                    val hdr = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: ${jpegBytes.size}\r\n" +
                        "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
                        secHdrs +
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
                        val acquired = withTimeoutOrNull(6000L) { streamGate.acquire(); true } == true
                        if (!acquired) {
                            writeSimpleHttp(out, 503, "text/plain", "Relay stream pool busy".toByteArray())
                        } else {
                            try {
                                withContext(mediaStreamDispatcher) {
                                    serveLocalContentUri(context, entry, reqHeaders["range"], method == "HEAD", out)
                                }
                            } finally {
                                streamGate.release()
                            }
                        }
                    }
                }
                (method == "GET" || method == "HEAD") && rawPath.startsWith("/proxy") -> {
                    val acquired = withTimeoutOrNull(6000L) { streamGate.acquire(); true } == true
                    if (!acquired) {
                        writeSimpleHttp(out, 503, "text/plain", "Relay stream pool busy".toByteArray())
                    } else {
                        try {
                            withContext(mediaStreamDispatcher) {
                                serveStreamProxy(context, rawPath, reqHeaders["range"], method == "HEAD", out)
                            }
                        } finally {
                            streamGate.release()
                        }
                    }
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

        // 1. Trả tức thì (<1ms từ L1 RAM Hyper-Cache 144MB, ghim activePins giữ mảng trong currentBytes suốt thời gian ghi socket!)
        DuyBoxRamHyperCacheEngine.acquirePinnedSegmentCountingHit(upstreamUrl, ref, ua)?.let { ramHit ->
            try {
                prefetchHitCount.incrementAndGet()
                val sent = DuyBoxRamHyperCacheEngine.writeEntryToHttpStream(
                    entry = ramHit,
                    rangeHeader = rangeHeader,
                    headOnly = headOnly,
                    cacheBadge = "HIT",
                    corsAndPnaHeaders = CORS_AND_PNA_HEADERS,
                    out = out
                )
                totalProxiedBytes.addAndGet(sent)
            } finally {
                DuyBoxRamHyperCacheEngine.releasePinnedEntry(ramHit)
            }
            DuyBoxRamHyperCacheEngine.onSegmentServedTriggerLookaheadAsync(
                context = context,
                httpClient = noRedirectProxyClient,
                servedSegmentUrl = upstreamUrl,
                referer = ref,
                userAgent = ua
            )
            return
        }

        // 2. Gộp luồng đang tải nền (In-Flight Coalescing cho 2-4 Tivi) hoặc nạp vào RAM Hyper-Cache có ghim activePins
        if (!headOnly && DuyBoxRamHyperCacheEngine.isLikelyCacheableHlsSegmentUrlPure(upstreamUrl)) {
            val (cachedOrFetched, badge) = DuyBoxRamHyperCacheEngine.getOrFetchBlocking(
                context = context,
                httpClient = noRedirectProxyClient,
                url = upstreamUrl,
                referer = ref,
                userAgent = ua,
                pinForCaller = true
            )
            if (cachedOrFetched != null) {
                try {
                    if (badge == "HIT" || badge == "COALESCED") {
                        prefetchHitCount.incrementAndGet()
                    }
                    val sent = DuyBoxRamHyperCacheEngine.writeEntryToHttpStream(
                        entry = cachedOrFetched,
                        rangeHeader = rangeHeader,
                        headOnly = false,
                        cacheBadge = badge,
                        corsAndPnaHeaders = CORS_AND_PNA_HEADERS,
                        out = out
                    )
                    totalProxiedBytes.addAndGet(sent)
                } finally {
                    DuyBoxRamHyperCacheEngine.releasePinnedEntry(cachedOrFetched)
                }
                DuyBoxRamHyperCacheEngine.onSegmentServedTriggerLookaheadAsync(
                    context = context,
                    httpClient = noRedirectProxyClient,
                    servedSegmentUrl = upstreamUrl,
                    referer = ref,
                    userAgent = ua
                )
                return
            }
        }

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
                if (ref.isNotBlank()) reqBuilder.header("Referer", ref)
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
                    val declaredPlLen = res.header("Content-Length")?.toLongOrNull() ?: -1L
                    if (declaredPlLen > MAX_PLAYLIST_RAW_BYTES) {
                        writeSimpleHttp(out, 502, "text/plain", "Playlist exceeds safe memory limit".toByteArray(), allowCrossOriginMedia = true)
                        return
                    }
                    val bodyText = res.body?.byteStream()?.use { readBoundedPlaylistTextPure(it) }
                    if (bodyText == null) {
                        writeSimpleHttp(out, 502, "text/plain", "Playlist exceeds safe decompression limit".toByteArray(), allowCrossOriginMedia = true)
                        return
                    }
                    val splitMode = params["split"] == "1"
                    val adCleaned = DuyBoxMovieCatalogEngine.stripVodHlsAdDiscontinuities(bodyText, currentUrl)
                    val snap = DuyBoxRouterRelayEngine.readLiveWifiSignalAndGateway(context)
                    val capBps = DuyBoxRouterRelayEngine.computeMaxSafeProxyBitrateBpsPure(snap.rssiDbm, snap.linkSpeedMbps)
                    val tvIpHint = params["tv"].orEmpty().trim().ifEmpty { WirelessTvCastEngine.getActiveTargetIp(context) }
                    val tvTier = DuyBoxAiSuperResAndOsGovernor.detectTvResolutionTierPure(
                        WirelessTvCastEngine.friendlyTvName(tvIpHint, tvIpHint),
                        tvIpHint
                    )
                    val superResSorted = DuyBoxAiSuperResAndOsGovernor.optimizeMasterHlsForTvSuperResPure(
                        playlistBody = adCleaned,
                        maxSafeBitrateBps = if (splitMode) Long.MAX_VALUE / 4 else capBps,
                        tvTier = tvTier,
                        mode = DuyBoxAiSuperResAndOsGovernor.getMode(context)
                    )
                    val adaptiveReady = if (!splitMode) {
                        DuyBoxRouterRelayEngine.capMasterHlsVariantsByWifiPure(superResSorted, capBps)
                    } else {
                        superResSorted
                    }
                    if (!splitMode || ref.isNotBlank()) {
                        DuyBoxRamHyperCacheEngine.scheduleSlidingLookaheadAsync(
                            context = context,
                            httpClient = noRedirectProxyClient,
                            playlistUpstreamUrl = currentUrl,
                            playlistBody = adaptiveReady,
                            referer = ref,
                            userAgent = ua,
                            lookaheadCount = 4
                        )
                    }
                    val phoneIp = getLocalPhoneIpv4(context) ?: "127.0.0.1"
                    val rewritten = rewriteHlsPlaylistForProxy(
                        playlistBody = adaptiveReady,
                        playlistUpstreamUrl = currentUrl,
                        proxyBaseUrl = "http://$phoneIp:$PROXY_PORT",
                        referer = ref,
                        userAgent = ua,
                        manifestSplitDirectHttpsSegments = splitMode
                    )
                    writeSimpleHttp(
                        out,
                        200,
                        "application/vnd.apple.mpegurl; charset=utf-8",
                        rewritten.toByteArray(Charsets.UTF_8),
                        allowCrossOriginMedia = true
                    )
                    return
                }

                val statusText = if (res.code == 206) "Partial Content" else "OK"
                val safeCtype = DuyBoxRamHyperCacheEngine.sanitizeContentTypePure(ctype, "application/octet-stream")
                val safeCLen = res.header("Content-Length")?.trim()?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                val safeCRange = res.header("Content-Range")?.trim()?.takeIf { SAFE_CONTENT_RANGE_RX.matches(it) }
                val hdr = StringBuilder()
                hdr.append("HTTP/1.1 ${res.code} $statusText\r\n")
                hdr.append("Content-Type: $safeCtype\r\n")
                safeCLen?.let { hdr.append("Content-Length: $it\r\n") }
                safeCRange?.let { hdr.append("Content-Range: $it\r\n") }
                hdr.append("Accept-Ranges: bytes\r\n")
                hdr.append("transferMode.dlna.org: Streaming\r\n")
                hdr.append("contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n")
                hdr.append(CORS_AND_PNA_HEADERS)
                hdr.append("Connection: close\r\n\r\n")
                out.write(hdr.toString().toByteArray(Charsets.US_ASCII))
                if (!headOnly) {
                    activeProxyStreams.incrementAndGet()
                    try {
                        res.body?.byteStream()?.use { inp ->
                            val buf = ByteArray(32 * 1024)
                            while (true) {
                                val r = inp.read(buf)
                                if (r <= 0) break
                                out.write(buf, 0, r)
                                totalProxiedBytes.addAndGet(r.toLong())
                            }
                        }
                    } finally {
                        activeProxyStreams.decrementAndGet()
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

            val safeMime = DuyBoxRamHyperCacheEngine.sanitizeContentTypePure(entry.mimeType, "application/octet-stream")
            if (totalLen > 0L && !rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
                val rangeSpec = rangeHeader.removePrefix("bytes=").substringBefore(",")
                val parts = rangeSpec.split("-")
                val start = parts.getOrNull(0)?.toLongOrNull()?.coerceIn(0L, totalLen - 1) ?: 0L
                val end = parts.getOrNull(1)?.toLongOrNull()?.coerceIn(start, totalLen - 1) ?: (totalLen - 1)
                val partLen = end - start + 1
                val hdr = "HTTP/1.1 206 Partial Content\r\n" +
                    "Content-Type: $safeMime\r\n" +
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
                .append("Content-Type: $safeMime\r\n")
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

    private const val MAX_PLAYLIST_RAW_BYTES = 2 * 1024 * 1024
    private const val MAX_PLAYLIST_DECOMPRESSED_BYTES = 4 * 1024 * 1024
    private val SAFE_CONTENT_RANGE_RX = Regex("^bytes (?:\\d+-\\d+|\\*)/(?:\\d+|\\*)$")

    internal fun readBoundedPlaylistTextPure(
        inp: java.io.InputStream,
        maxRawBytes: Int = MAX_PLAYLIST_RAW_BYTES,
        maxDecompressedBytes: Int = MAX_PLAYLIST_DECOMPRESSED_BYTES
    ): String? {
        val rawOut = ByteArrayOutputStream(16 * 1024)
        val buf = ByteArray(16 * 1024)
        var rawTotal = 0
        while (true) {
            val r = inp.read(buf)
            if (r <= 0) break
            rawTotal += r
            if (rawTotal > maxRawBytes) return null
            rawOut.write(buf, 0, r)
        }
        val rawBytes = rawOut.toByteArray()
        val isGzipMagic = rawBytes.size >= 2 &&
            rawBytes[0] == 0x1F.toByte() && rawBytes[1] == 0x8B.toByte()
        if (!isGzipMagic) {
            return if (rawBytes.size <= maxDecompressedBytes) String(rawBytes, Charsets.UTF_8) else null
        }
        return try {
            val decOut = ByteArrayOutputStream(32 * 1024)
            var decTotal = 0
            java.util.zip.GZIPInputStream(rawBytes.inputStream()).use { gz ->
                while (true) {
                    val r = gz.read(buf)
                    if (r <= 0) break
                    decTotal += r
                    if (decTotal > maxDecompressedBytes) return null
                    decOut.write(buf, 0, r)
                }
            }
            String(decOut.toByteArray(), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private const val CORS_AND_PNA_HEADERS =
        "Access-Control-Allow-Origin: *\r\n" +
        "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
        "Access-Control-Allow-Headers: Range, Content-Type, Origin, Accept\r\n" +
        "Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, X-DuyBox-RamCache, X-DuyBox-Prefetch\r\n" +
        "Access-Control-Allow-Private-Network: true\r\n"

    private fun writeSimpleHttp(
        out: OutputStream,
        code: Int,
        contentType: String,
        body: ByteArray,
        allowCrossOriginMedia: Boolean = false,
        extraHeaders: String = ""
    ) {
        val statusText = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            429 -> "Too Many Requests"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            else -> "OK"
        }
        val dlnaHeaders = if (contentType.contains("mpegurl", ignoreCase = true)) {
            "transferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n"
        } else ""
        val secHeaders = if (allowCrossOriginMedia) {
            CORS_AND_PNA_HEADERS
        } else {
            "Cache-Control: no-store\r\nX-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\n"
        }
        val hdr = "HTTP/1.1 $code $statusText\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\n" +
            dlnaHeaders +
            secHeaders +
            extraHeaders +
            "Connection: close\r\n\r\n"
        out.write(hdr.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    private fun handleTvWebOsAction(context: Context, payload: JSONObject) {
        val appCtx = context.applicationContext
        val type = payload.optString("type", "")
        val explicitTvIp = payload.optString("tvIp", "").trim().takeIf { it.isNotEmpty() }
        scope.launch {
            when (type) {
                "tab" -> {
                    when (payload.optInt("idx", 0)) {
                        0 -> DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = true, explicitTargetIp = explicitTvIp)
                        1 -> DuyBoxTvPresentationEngine.navigateHeadlessToLiveTvAndProject(appCtx, explicitTargetIp = explicitTvIp)
                        2 -> DuyBoxTvPresentationEngine.navigateHeadlessToMoviesAndProject(
                            appCtx,
                            DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW,
                            explicitTargetIp = explicitTvIp
                        )
                        3 -> DuyBoxTvPresentationEngine.navigateHeadlessToYouTubeTvAndProject(
                            appCtx,
                            topicIdx = 0,
                            explicitTargetIp = explicitTvIp
                        )
                    }
                }
                "filter" -> {
                    val idx = payload.optInt("idx", 0)
                    DuyBoxMovieCatalogEngine.MovieCategory.entries.getOrNull(idx)?.let { cat ->
                        DuyBoxTvPresentationEngine.navigateHeadlessToMoviesAndProject(appCtx, cat, explicitTargetIp = explicitTvIp)
                    }
                }
                "voice" -> {
                    val utterance = payload.optString("cmd", "").trim()
                    if (utterance.isNotEmpty()) {
                        val out = VoiceAntiNoiseBridge.executeNaturalCommandDetailed(
                            appCtx,
                            utterance,
                            requireWakeWord = payload.optBoolean("requireWake", true)
                        )
                        Log.i(TAG, "VoiceAction('$utterance') -> ${out.uiBanner}")
                    }
                }
                "set_web_pin" -> {
                    val newPin = payload.optString("pin", "").trim()
                    val ok = DuyBoxWebControlCenter.setWebPairingPin(appCtx, newPin)
                    Log.i(TAG, "set_web_pin -> ok=$ok")
                }
                "wake_tv" -> {
                    val ip = explicitTvIp ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    if (ip.isNotBlank() && ip != WirelessTvCastEngine.LOCAL_HOST_IP) {
                        val tvName = WirelessTvCastEngine.friendlyTvName(ip, ip)
                        WirelessTvCastEngine.setActiveTarget(appCtx, ip, tvName, lockCurrentSession = true)
                        BluetoothRemoteEngine.ensureTargetTvAwakeOnRemotePress(appCtx, ip, tvName, isExplicitWakeKey = true)
                    }
                }
                "add_tv_room" -> {
                    val ip = explicitTvIp ?: payload.optString("tvIp", "").trim()
                    val alias = payload.optString("alias", "").trim()
                    if (DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(ip)) {
                        DuyBoxWebControlCenter.saveCustomTvIp(appCtx, ip)
                        if (alias.isNotEmpty()) BluetoothRemoteEngine.setCustomTvAlias(appCtx, ip, alias)
                        WirelessTvCastEngine.setActiveTarget(appCtx, ip, alias.ifEmpty { ip }, lockCurrentSession = false)
                    }
                }
                "lock_bt_device" -> {
                    val ip = explicitTvIp ?: payload.optString("tvIp", "").trim()
                    val mac = payload.optString("mac", "").trim()
                    val name = payload.optString("name", "").trim()
                    val kind = payload.optString("kind", "OTHER").trim()
                    if (ip.isNotBlank() && mac.isNotBlank()) {
                        DuyBoxWebControlCenter.lockBtDeviceToTv(appCtx, ip, mac, name, kind)
                        if (kind.equals("REMOTE", ignoreCase = true)) {
                            val tvName = BluetoothRemoteEngine.getCustomTvAlias(ip).ifBlank { WirelessTvCastEngine.friendlyTvName(ip, ip) }
                            BluetoothRemoteEngine.bindRemoteDescriptorDirect(appCtx, ip, tvName, name.ifEmpty { mac }, mac)
                        }
                    }
                }
                "unlock_bt_device" -> {
                    val mac = payload.optString("mac", "").trim()
                    if (mac.isNotBlank()) {
                        DuyBoxWebControlCenter.unlockBtDevice(appCtx, mac)
                    }
                }
                "atv_pair_start" -> {
                    val ip = explicitTvIp ?: payload.optString("tvIp", "").trim()
                    if (ip.isNotBlank()) {
                        val (ok, msg) = AtvRemoteV2Client.startPairing(appCtx, ip, 6467)
                        Log.i(TAG, "atv_pair_start($ip) -> ok=$ok $msg")
                    }
                }
                "atv_pair_finish" -> {
                    val ip = explicitTvIp ?: payload.optString("tvIp", "").trim()
                    val code = payload.optString("code", "").trim()
                    if (ip.isNotBlank() && code.isNotBlank()) {
                        val (ok, msg) = AtvRemoteV2Client.finishPairing(appCtx, ip, code)
                        Log.i(TAG, "atv_pair_finish($ip) -> ok=$ok $msg")
                    }
                }
                "rename_tv" -> {
                    val ip = explicitTvIp ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    val alias = payload.optString("alias", "").trim()
                    if (ip.isNotBlank() && alias.isNotBlank()) {
                        val saved = BluetoothRemoteEngine.setCustomTvAlias(appCtx, ip, alias)
                        if (DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(ip)) {
                            DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(appCtx, silentIfBusy = true, explicitTargetIp = ip)
                        }
                        Log.i(TAG, "Renamed TV $ip -> $saved")
                    }
                }
                "bind_remote" -> {
                    val ip = explicitTvIp ?: return@launch
                    val rName = payload.optString("remoteName", "Remote BT").trim()
                    val desc = payload.optString("descriptor", "").trim()
                    val tvName = payload.optString("tvName", "").trim()
                    if (desc.isNotBlank()) {
                        BluetoothRemoteEngine.bindRemoteDescriptorDirect(appCtx, ip, tvName, rName, desc)
                    }
                }
                "mesh_configure" -> {
                    val roleStr = payload.optString("role", "MASTER_HUB").trim().uppercase(Locale.ROOT)
                    val role = if (roleStr == "SATELLITE_NODE") {
                        DuyBoxPhoneMeshEngine.MeshRole.SATELLITE_NODE
                    } else {
                        DuyBoxPhoneMeshEngine.MeshRole.MASTER_HUB
                    }
                    val masterIp = payload.optString("masterIp", "").trim()
                    val assignedTv = explicitTvIp ?: payload.optString("assignedTvIp", "").trim()
                    val floor = payload.optString("floorLabel", "").trim()
                    val meshSec = payload.optString("meshSecret", "").trim()
                    val saved = DuyBoxPhoneMeshEngine.configureMeshNode(appCtx, role, masterIp, assignedTv, floor, meshSec)
                    val peerIp = payload.optString("peerIp", "").trim()
                    if (DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(peerIp)) {
                        DuyBoxPhoneMeshEngine.noteSatelliteHeartbeat(peerIp, payload.optString("peerFloor", "Trạm Vệ Tinh"))
                    }
                    com.duytv.duybox.DuyBoxCastSessionService.syncWithActiveSession(appCtx, "🛜 Mesh ${saved.floorLabel}")
                    Log.i(TAG, "Configured Phone Mesh: role=${saved.role} master=${saved.masterHubIp} tv=${saved.assignedFloorTvIp} floor=${saved.floorLabel}")
                }
                "set_bose_full_audio" -> {
                    val ip = explicitTvIp ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    val enabled = payload.optBoolean("enabled", true)
                    val level = payload.optDouble("level", 1.0)
                    if (ip.isNotBlank() && ip != WirelessTvCastEngine.LOCAL_HOST_IP) {
                        GoogleCastV2Client.setExternalSpeakerFullAudio(ip, enabled, level)
                        if (enabled) {
                            GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, absoluteLevel = level.toFloat(), mute = false)
                        }
                        Log.i(TAG, "Bose/External Speaker Full Audio on $ip -> enabled=$enabled level=$level")
                    }
                }
                "mouse_event" -> {
                    val ip = explicitTvIp ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    val evKind = payload.optString("action", "hover").trim().lowercase(Locale.ROOT)
                    val normX = payload.optDouble("normX", -1.0).takeIf { it in 0.0..1.0 }?.toFloat()
                    val normY = payload.optDouble("normY", -1.0).takeIf { it in 0.0..1.0 }?.toFloat()
                    when (evKind) {
                        "hover", "move" -> if (normX != null && normY != null) {
                            if (!DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(ip) && payload.optBoolean("ensureProjected", false)) {
                                DuyBoxTvPresentationEngine.projectDashboardToWifiTvNow(appCtx, explicitTargetIp = ip)
                            }
                            DuyBoxTvPresentationEngine.onExternalMouseHoverNormalized(appCtx, normX, normY, ip)
                        }
                        "delta" -> {
                            val dx = payload.optDouble("dx", 0.0).toFloat()
                            val dy = payload.optDouble("dy", 0.0).toFloat()
                            DuyBoxTvPresentationEngine.onExternalMouseRelativeDelta(appCtx, dx, dy, ip)
                        }
                        "click" -> {
                            val btn = payload.optString("button", "LEFT")
                            DuyBoxTvPresentationEngine.onExternalMouseClickAsync(appCtx, btn, normX, normY, ip)
                        }
                        "scroll" -> {
                            val v = payload.optDouble("vScroll", 0.0).toFloat()
                            DuyBoxTvPresentationEngine.onExternalMouseScrollAsync(appCtx, v, ip)
                        }
                    }
                }
                "ask_ai_concierge" -> {
                    val ip = explicitTvIp ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    val tvName = WirelessTvCastEngine.friendlyTvName(ip, ip)
                    val q = payload.optString("question", "").trim().ifBlank { "Gợi ý phim 4K và lịch bóng đá hôm nay" }
                    val res = PhoneGeminiBridgeEngine.synthesizeCognitiveTvConcierge(
                        context = appCtx,
                        userQuestion = q,
                        targetTvIp = ip,
                        targetTvName = tvName,
                        nowPlayingTitle = webStateByTvIp[ip]?.title.orEmpty()
                    )
                    DuyBoxTvPresentationEngine.publishAiConciergeCardToTv(
                        context = appCtx,
                        card = res.card,
                        explicitTargetIp = ip,
                        projectNowIfNotPlayingVideo = payload.optBoolean("projectNow", true)
                    )
                    if (payload.optBoolean("speakTts", false) && res.spokenReply.isNotBlank()) {
                        VoiceAntiNoiseBridge.speakVietnamese(appCtx, res.spokenReply)
                    }
                    Log.i(TAG, "AI Concierge on $ip ('$q') -> ${res.uiBanner}")
                }
                "play_football" -> {
                    val ip = explicitTvIp ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    val tvName = WirelessTvCastEngine.friendlyTvName(ip, ip)
                    val hub = DuyTvLiveSyncEngine.fetchLiveHub(appCtx, forceRefresh = payload.optBoolean("forceRefresh", false))
                    val pickIdx = payload.optInt("idx", -1)
                    val match = if (pickIdx in hub.liveMatches.indices) {
                        hub.liveMatches[pickIdx]
                    } else {
                        hub.liveMatches.firstOrNull { it.isLive } ?: hub.liveMatches.firstOrNull()
                    }
                    if (match != null) {
                        DuyTvLiveSyncEngine.castFootballMatchWithFailover(appCtx, match, ip, tvName)
                    }
                }
                "power_off_tv_only" -> {
                    val ip = explicitTvIp ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    if (ip.isNotBlank() && ip != WirelessTvCastEngine.LOCAL_HOST_IP) {
                        val tvName = WirelessTvCastEngine.friendlyTvName(ip, ip)
                        WirelessTvCastEngine.powerOffTargetTvOrBox(appCtx, ip, tvName, cascadeCompanionTvs = false)
                    }
                }
                "power_off_all_tvs" -> {
                    val phoneIp = getLocalPhoneIpv4(appCtx)
                    if (phoneIp.isNullOrBlank()) return@launch
                    val allIps = linkedSetOf<String>()
                    WirelessTvCastEngine.pollKnownTvsQuickStatus(appCtx).forEach {
                        if (it.reachable && DuyBoxWebControlCenter.isSameIpv4Subnet24Pure(phoneIp, it.ip)) {
                            allIps.add(it.ip)
                        }
                    }
                    BluetoothRemoteEngine.lockedRoomsFlow.value.forEach {
                        if (DuyBoxWebControlCenter.isSameIpv4Subnet24Pure(phoneIp, it.tvIp)) {
                            allIps.add(it.tvIp)
                        }
                    }
                    allIps.remove(WirelessTvCastEngine.LOCAL_HOST_IP)
                    allIps.remove(phoneIp)
                    for (ip in allIps) {
                        val tvName = WirelessTvCastEngine.friendlyTvName(ip, ip)
                        runCatching { WirelessTvCastEngine.powerOffTargetTvOrBox(appCtx, ip, tvName, cascadeCompanionTvs = false) }
                    }
                }
                "select_tv" -> {
                    val ip = explicitTvIp ?: return@launch
                    if (ip != WirelessTvCastEngine.LOCAL_HOST_IP && DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(ip)) {
                        val tvName = WirelessTvCastEngine.friendlyTvName(ip, ip)
                        WirelessTvCastEngine.setActiveTarget(appCtx, ip, tvName, lockCurrentSession = true)
                        if (payload.optBoolean("projectHome", false)) {
                            DuyBoxTvPresentationEngine.projectDashboardToWifiTvNow(appCtx, explicitTargetIp = ip)
                        }
                    }
                }
                "wifi_ram_turbo" -> {
                    val phy = DuyBoxWifiTurboEngine.engageHighThroughputCastingMode(appCtx, forceInteractiveOptimize = true)
                    DuyBoxRamHyperCacheEngine.warmTopLiveChannelsAsync(appCtx, noRedirectProxyClient, DEFAULT_USER_AGENT)
                    Log.i(TAG, "Wi-Fi & RAM Hyper-Cache Turbo engaged: ${phy.linkSpeedMbps}Mbps ch=${phy.channelNum} bssid=${phy.bssid}")
                }
                "wifi_turbo_release" -> {
                    DuyBoxWifiTurboEngine.releaseHighThroughputCastingMode()
                }
                "refresh_router_probe" -> {
                    DuyBoxRouterRelayEngine.invalidateRouterProbeCache()
                    DuyBoxRouterRelayEngine.clearCorsProbeCache()
                    val wifiSnap = DuyBoxRouterRelayEngine.readLiveWifiSignalAndGateway(appCtx)
                    DuyBoxRouterRelayEngine.isRouterEdgeRelayOnline(wifiSnap.gatewayIp, forceRefresh = true)
                }
                "remote_key", "mesh_bt_event" -> {
                    val desc = payload.optString("descriptor", "").trim()
                    val vpKey = payload.optString("vpKey", "").trim()
                    val key = payload.optString("key", "OK").trim().uppercase(Locale.ROOT)
                    if (type == "remote_key" &&
                        DuyBoxPhoneMeshEngine.readConfig(appCtx).role == DuyBoxPhoneMeshEngine.MeshRole.SATELLITE_NODE
                    ) {
                        val kc = DuyBoxPhoneMeshEngine.mapMeshKeyTokenToAndroidKeyCodePure(key)
                        if (kc != null && DuyBoxPhoneMeshEngine.tryForwardBtKeyViaMesh(
                                context = appCtx,
                                keyCode = kc,
                                descriptor = desc,
                                vpKey = vpKey,
                                remoteName = payload.optString("remoteName", "BT Remote")
                            )
                        ) {
                            return@launch
                        }
                    }
                    if (type == "mesh_bt_event") {
                        val evId = payload.optString("eventId", "").trim()
                        val originIp = payload.optString("originIp", "").trim()
                        val floorLabel = payload.optString("floorLabel", "Lầu Trên").trim()
                        val hopTtl = payload.optInt("hopTtl", 1)
                        DuyBoxPhoneMeshEngine.noteSatelliteHeartbeat(originIp, floorLabel)
                        val fpOwner = desc.ifEmpty { vpKey.ifEmpty { floorLabel } }
                        if (!DuyBoxPhoneMeshEngine.shouldAcceptIncomingMeshEvent(evId, originIp, fpOwner, key, hopTtl)) {
                            Log.i(TAG, "Mesh dedup suppressed echo eventId=$evId key=$key from $originIp")
                            return@launch
                        }
                        if (DuyBoxPhoneMeshEngine.tryRelayMultiHopPayload(appCtx, payload, hopTtl - 1)) {
                            Log.i(TAG, "Mesh multi-hop relayed eventId=$evId key=$key hopTtl=${hopTtl - 1}")
                            return@launch
                        }
                        Log.i(TAG, "Mesh Hub accepted BT key=$key from $floorLabel ($originIp) -> tv=${explicitTvIp.orEmpty()}")
                    }
                    val primaryIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    val resolvedIp = BluetoothRemoteEngine.resolveLockedTvIpPure(
                        rooms = BluetoothRemoteEngine.lockedRoomsFlow.value,
                        descriptor = desc,
                        vpKey = vpKey,
                        fallbackPrimaryTvIp = explicitTvIp ?: primaryIp
                    )
                    if (resolvedIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                        val roomName = BluetoothRemoteEngine.lockedRoomsFlow.value
                            .firstOrNull { it.tvIp == resolvedIp }?.tvName
                            ?: WirelessTvCastEngine.friendlyTvName(resolvedIp, resolvedIp)
                        val intent = when {
                            key == "UP" -> BluetoothRemoteEngine.RemoteKeyIntent.Navigate(BluetoothRemoteEngine.DpadDir.UP)
                            key == "DOWN" -> BluetoothRemoteEngine.RemoteKeyIntent.Navigate(BluetoothRemoteEngine.DpadDir.DOWN)
                            key == "LEFT" -> BluetoothRemoteEngine.RemoteKeyIntent.Navigate(BluetoothRemoteEngine.DpadDir.LEFT)
                            key == "RIGHT" -> BluetoothRemoteEngine.RemoteKeyIntent.Navigate(BluetoothRemoteEngine.DpadDir.RIGHT)
                            key == "OK" || key == "ENTER" -> BluetoothRemoteEngine.RemoteKeyIntent.ConfirmShort
                            key == "BACK" -> BluetoothRemoteEngine.RemoteKeyIntent.Back
                            key == "HOME" -> BluetoothRemoteEngine.RemoteKeyIntent.QuickJumpTab(0)
                            key == "LIVE_TV" || key == "RED" -> BluetoothRemoteEngine.RemoteKeyIntent.QuickJumpTab(1)
                            key == "MOVIES" || key == "GREEN" -> BluetoothRemoteEngine.RemoteKeyIntent.QuickJumpTab(2)
                            key == "YOUTUBE" || key == "YELLOW" -> BluetoothRemoteEngine.RemoteKeyIntent.OpenDefaultYouTube
                            key == "CH_UP" -> BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand("kênh tiếp")
                            key == "CH_DOWN" -> BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand("kênh trước")
                            key == "VOL_UP" -> BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand("tăng âm lượng")
                            key == "VOL_DOWN" -> BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand("giảm âm lượng")
                            key == "MUTE" -> BluetoothRemoteEngine.RemoteKeyIntent.ToggleMute
                            key == "PLAY_PAUSE" -> BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand("phát dừng")
                            key == "WAKEUP" -> BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction(forceTurnOn = true)
                            key == "SLEEP" -> BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction(forceTurnOn = false)
                            key == "POWER" || key == "TV_POWER" -> BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction(forceTurnOn = null)
                            key.length == 1 && key[0].isDigit() -> BluetoothRemoteEngine.RemoteKeyIntent.ChannelDigit(key[0].digitToInt())
                            else -> BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand(key)
                        }
                        if (intent !is BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction) {
                            BluetoothRemoteEngine.ensureTargetTvAwakeOnRemotePress(
                                appCtx, resolvedIp, roomName, isExplicitWakeKey = (key == "HOME")
                            )
                        }
                        DuyBoxTvPresentationEngine.handleSecondaryRoomRemoteIntent(appCtx, resolvedIp, roomName, intent)
                    }
                }
                "cmd" -> {
                    val cmd = payload.optString("cmd", "").trim()
                    if (cmd.isNotEmpty()) {
                        if (explicitTvIp != null) {
                            WirelessTvCastEngine.sendCommandToActiveTv(appCtx, cmd, explicitTargetIp = explicitTvIp)
                        } else {
                            VoiceAntiNoiseBridge.executeNaturalCommandDetailed(appCtx, cmd, requireWakeWord = false)
                        }
                    }
                }
                "multiview" -> {
                    val tvIp = explicitTvIp ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
                    val secUrl = payload.optString("secondaryUrl", "").trim()
                    val secTitle = payload.optString("secondaryTitle", "Kênh phụ Multiview").trim()
                    val cur = webStateByTvIp[tvIp] ?: webState
                    val next = cur.copy(
                        multiviewSecondaryUrl = secUrl,
                        multiviewSecondaryTitle = if (secUrl.isEmpty()) "" else secTitle,
                        updatedAt = System.currentTimeMillis()
                    )
                    if (tvIp.isNotEmpty()) webStateByTvIp[tvIp] = next
                    webState = next
                }
                "cast_url" -> {
                    val url = payload.optString("url", "").trim()
                    val title = payload.optString("title", "Luồng Trực Tiếp").trim()
                    val ref = payload.optString("referer", "").trim()
                    val isLive = payload.optBoolean("isLive", true)
                    if (isAllowedPublicUpstreamUrl(url)) {
                        WirelessTvCastEngine.castVideoUrlToActiveTv(
                            context = appCtx,
                            mediaUrl = url,
                            title = title,
                            referer = ref,
                            usePhoneProxy = true,
                            isLiveStreamHint = isLive,
                            explicitTargetIp = explicitTvIp
                        )
                    }
                }
                "set_peer_relay" -> {
                    val peerIp = payload.optString("peerIp", "").trim()
                    val preferred = payload.optBoolean("preferred", true)
                    if (peerIp.isEmpty()) {
                        DuyBoxRouterRelayEngine.clearPreferredPeerLanNode()
                    } else {
                        DuyBoxRouterRelayEngine.registerPeerLanNode(peerIp, makePreferred = preferred)
                    }
                }
                "dpad", "nav" -> {
                    val key = payload.optString("key", payload.optString("dir", "")).trim()
                    if (key.isNotEmpty()) {
                        if (type == "nav" && explicitTvIp != null) {
                            DuyBoxTvPresentationEngine.navigateProjectedScreenByDpad(
                                context = appCtx,
                                targetIp = explicitTvIp,
                                targetName = WirelessTvCastEngine.friendlyTvName(explicitTvIp, explicitTvIp),
                                dpadKey = key
                            )
                        } else {
                            WirelessTvCastEngine.sendDpadToActiveTv(appCtx, key, explicitTargetIp = explicitTvIp)
                        }
                    }
                }
            }
        }
    }

    private fun buildCrossFloorWifiRemoteHtml(tvIp: String, tvName: String): String {
        val safeIp = tvIp.replace("\"", "").replace("<", "")
        val safeName = tvName.replace("<", "&lt;").replace(">", "&gt;")
        return """
        <!doctype html><html lang="vi"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
        <title>Remote Wi-Fi · $safeName</title>
        <style>
        *{box-sizing:border-box}body{margin:0;background:#060b16;color:#f8fafc;font-family:system-ui,sans-serif;padding:14px;max-width:460px;margin-inline:auto;user-select:none}
        .hdr{background:linear-gradient(135deg,#064e3b,#0f172a);border:1.5px solid #10b981;border-radius:14px;padding:12px;margin-bottom:12px}
        .hdr h1{margin:0;font-size:17px;font-weight:900}.hdr p{margin:4px 0 0;font-size:12px;color:#a7f3d0}
        .row{display:grid;gap:8px;margin-bottom:10px}.c3{grid-template-columns:repeat(3,1fr)}.c4{grid-template-columns:repeat(4,1fr)}
        button{background:#1e293b;color:#fff;border:1px solid #334155;border-radius:12px;padding:13px 6px;font-size:14px;font-weight:800;cursor:pointer;touch-action:manipulation}
        button:active{background:#0284c7;transform:scale(.97)}
        .ok{background:#0284c7;border-color:#7dd3fc;font-size:16px}.pwr{background:#991b1b;border-color:#f87171}
        .box{display:flex;gap:8px;margin-bottom:10px}
        input{flex:1;background:#0f172a;color:#fff;border:1px solid #38bdf8;border-radius:10px;padding:11px;font-size:14px}
        #msg{font-size:12px;color:#7dd3fc;min-height:18px;margin-bottom:8px;font-weight:700}
        </style></head><body>
        <div class="hdr"><h1>🎮 $safeName</h1><p>IP: $safeIp · Remote Wi-Fi Xuyên Tầng Lầu (&lt;8ms)</p></div>
        <div id="msg">Sẵn sàng điều khiển $safeName</div>
        <div class="box">
          <input id="q" placeholder="Bấm Mic bàn phím nói hoặc gõ lệnh (vd: mở VTV1)..." onkeydown="if(event.key==='Enter')sendCmd()">
          <button class="ok" style="padding:11px 14px" onclick="sendCmd()">Gửi</button>
        </div>
        <div class="row c4">
          <button onclick="act({type:'cmd',cmd:'mở vtv1'})">📺 VTV1</button>
          <button onclick="act({type:'cmd',cmd:'mở htv7'})">📺 HTV7</button>
          <button onclick="act({type:'cmd',cmd:'mở phim hành động'})">🎬 Phim</button>
          <button class="pwr" onclick="rk('POWER')">🔴 Nguồn</button>
        </div>
        <div class="row c3">
          <button onclick="rk('VOL_DOWN')">🔉 Vol-</button>
          <button onclick="rk('UP')">▲</button>
          <button onclick="rk('VOL_UP')">🔊 Vol+</button>
          <button onclick="rk('LEFT')">◄</button>
          <button class="ok" onclick="rk('OK')">OK</button>
          <button onclick="rk('RIGHT')">►</button>
          <button onclick="rk('BACK')">↩ Quay lại</button>
          <button onclick="rk('DOWN')">▼</button>
          <button onclick="rk('HOME')">🏠 Home</button>
        </div>
        <div class="row c3">
          <button onclick="rk('CH_DOWN')">⏮ CH-</button>
          <button onclick="rk('PLAY_PAUSE')">⏯ Phát/Dừng</button>
          <button onclick="rk('CH_UP')">⏭ CH+</button>
        </div>
        <div class="row c3">
          <button onclick="rk('1')">1</button><button onclick="rk('2')">2</button><button onclick="rk('3')">3</button>
          <button onclick="rk('4')">4</button><button onclick="rk('5')">5</button><button onclick="rk('6')">6</button>
          <button onclick="rk('7')">7</button><button onclick="rk('8')">8</button><button onclick="rk('9')">9</button>
        </div>
        <script>
        const TV="$safeIp";
        async function act(p){
          p.tvIp=TV;
          document.getElementById('msg').textContent='⚡ Đang gửi tới '+TV+'...';
          try{
            await fetch('/tv/action?tv='+encodeURIComponent(TV),{method:'POST',headers:{'Content-Type':'application/json','X-DuyBox-Client':'tv-os'},body:JSON.stringify(p)});
            document.getElementById('msg').textContent='✅ Đã thực thi trên $safeName';
          }catch(e){document.getElementById('msg').textContent='⚠️ Lỗi kết nối Wi-Fi';}
        }
        function rk(k){act({type:'remote_key',key:k});}
        function sendCmd(){const el=document.getElementById('q');const v=el.value.trim();if(!v)return;el.value='';act({type:'cmd',cmd:v});}
        </script></body></html>
        """.trimIndent()
    }

    private fun buildTvReceiverHtml(csrfToken: String): String {
        val safeCsrf = DuyBoxWebControlCenter.escapeHtmlAttrPure(csrfToken)
        return """
        <!doctype html><html lang="vi"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
        <title>DuyTV Box 16:9 Smart TV OS (32" – 200"+ · FHD – 18K · OLED)</title>
        <style>
        *{box-sizing:border-box}html,body{margin:0;background:#000000;color:#f8fafc;font-family:system-ui,-apple-system,sans-serif;height:100vh;width:100vw;overflow:hidden;user-select:none;color-scheme:dark}
        #os{display:flex;flex-direction:column;justify-content:space-between;height:100vh;padding:4.4vh 3.54vw;background:radial-gradient(circle at 18% 12%,#111e38 0%,#03060e 72%)}
        .top{display:flex;justify-content:space-between;align-items:center;margin-bottom:1.2vh}
        .brand{font-size:clamp(22px,2.2vw,160px);font-weight:900;letter-spacing:.03em}.brand span{color:#e50914}
        .meta{display:flex;gap:1vw;align-items:center;font-size:clamp(13px,1.1vw,84px);color:#93c5fd;font-weight:700}
        .pill{padding:.65vh 1.2vw;border-radius:999px;background:rgba(11,17,30,.88);border:1px solid rgba(255,255,255,.22);color:#cbd5e1;font-weight:700;font-size:clamp(12px,1vw,76px);cursor:pointer}
        .pill.act{background:#0284c7;border-color:#7dd3fc;color:#fff}
        .pill.foc{outline:.22vw solid #00e5ff;transform:scale(1.03)}
        .row{display:flex;gap:.8vw;margin-bottom:1vh;flex-wrap:nowrap;overflow:hidden}
        #hud{display:none;margin-bottom:1vh;padding:.9vh 1.4vw;border-radius:1.1vw;background:#052e2b;border:.15vw solid #00e5ff;color:#ecfeff;font-size:clamp(15px,1.25vw,92px);font-weight:800}
        #grid{display:grid;grid-template-columns:repeat(4,1fr);gap:1.1vw;margin-top:auto;overflow:hidden;align-content:end}
        .card{position:relative;height:21vh;border-radius:1.15vw;background:linear-gradient(180deg,rgba(11,17,30,.92),rgba(5,8,16,.96));border:1.5px solid rgba(255,255,255,.24);overflow:hidden;padding:1.2vh 1.1vw;display:flex;flex-direction:column;justify-content:space-between;cursor:pointer}
        .card.foc{border:.2vw solid #38bdf8;box-shadow:0 0 2vw rgba(56,189,248,.32)}
        .card img.bg{position:absolute;inset:0;width:100%;height:100%;object-fit:cover;opacity:.55;z-index:0}
        .card .ov{position:relative;z-index:1;display:flex;flex-direction:column;justify-content:space-between;height:100%}
        .badge{align-self:flex-start;padding:.3vh .65vw;border-radius:.5vw;background:rgba(2,132,199,.9);font-size:clamp(10px,.85vw,64px);font-weight:800}
        .ctitle{font-size:clamp(15px,1.25vw,96px);font-weight:900;text-shadow:0 2px 8px #000;line-height:1.2}
        .csub{font-size:clamp(11px,.95vw,70px);color:#fde68a;font-weight:600}
        #player{position:fixed;inset:0;background:#000;display:none;z-index:50;transform:translateZ(0)}
        #player.mv{display:grid!important;grid-template-columns:1fr 1fr;gap:.4vw;align-items:center}
        #player video,#player img{width:100%;height:100vh;object-fit:contain;transform:translateZ(0)}
        #v2{display:none;border-left:2px solid #00e5ff}
        #pbar{position:fixed;left:3.54vw;bottom:4.4vh;z-index:60;background:rgba(3,6,14,.92);border:1px solid #38bdf8;padding:.9vh 1.4vw;border-radius:.9vw;font-size:clamp(14px,1.15vw,86px);font-weight:800;display:none}
        </style></head>
        <body>
        <div id="os">
          <div class="top">
            <div class="brand"><span>DUY</span>TV BOX 16:9</div>
            <div class="meta"><span id="tvName">Smart TV OS</span> · <span id="clock">--:--</span></div>
          </div>
          <div class="row" id="tabs"></div>
          <div class="row" id="filters"></div>
          <div id="hud"></div>
          <div id="grid"></div>
        </div>
        <div id="player"><video id="v" controls autoplay playsinline><track kind="metadata" src="/tv/insight.vtt" default></video><video id="v2" autoplay muted playsinline></video><img id="im"/></div>
        <div id="pbar"></div>
        <script>
        const DUYBOX_CSRF="$safeCsrf";
        const roomTv=new URLSearchParams(location.search).get('tv')||'';
        const roomQ=roomTv?('&tv='+encodeURIComponent(roomTv)):'';
        if(location.search.indexOf('k=')>=0){try{history.replaceState(null,'',location.pathname+(roomTv?('?tv='+encodeURIComponent(roomTv)):''));}catch(e){}}
        let ver=-1,lastMediaTs=0,snap={cards:[],tabLabels:[],filterLabels:[],activeTabIdx:0,selectedFilterIdx:0},focIdx=0,playing=false;
        async function act(body){if(roomTv)body.tvIp=roomTv;try{await fetch('/tv/action',{method:'POST',headers:{'Content-Type':'application/json','X-DuyBox-Client':'tv-os','X-DuyBox-Token':DUYBOX_CSRF},body:JSON.stringify(body)});}catch(e){}}
        function playUrl(url,title,type,mvUrl,mvTitle){
          if(!url||url.indexOf('/tvbox-screen.jpg')>=0)return;
          playing=true;const p=document.getElementById('player'),v=document.getElementById('v'),v2=document.getElementById('v2'),im=document.getElementById('im'),pb=document.getElementById('pbar');
          p.style.display='block';
          if(mvUrl&&type!=='image'){p.classList.add('mv');v2.style.display='block';v2.src=mvUrl;v2.play().catch(()=>{});pb.textContent='▶ Multiview 2 Kênh: '+title+'  ||  🔇 '+(mvTitle||'Kênh 2');}
          else{p.classList.remove('mv');v2.pause();v2.removeAttribute('src');v2.style.display='none';pb.textContent='▶ '+title+' (Bấm BACK để về Trang chủ TV Box)';}
          pb.style.display='block';
          setTimeout(()=>{pb.style.display='none';},4500);
          if(type==='image'){v.pause();v.style.display='none';im.src=url;im.style.display='block';}
          else{im.style.display='none';v.style.display='block';v.src=url;v.play().catch(()=>{});}
        }
        function stopPlayer(){playing=false;const p=document.getElementById('player'),v=document.getElementById('v'),v2=document.getElementById('v2');p.classList.remove('mv');v.pause();v.removeAttribute('src');v2.pause();v2.removeAttribute('src');v2.style.display='none';p.style.display='none';document.getElementById('pbar').style.display='none';}
        function render(){
          document.getElementById('tvName').textContent='📺 '+(snap.tvName||'Smart TV');
          document.getElementById('clock').textContent=snap.clockStr||'';
          const hud=document.getElementById('hud');
          if(snap.voiceHud){hud.textContent=snap.voiceHud;hud.style.display='block';}else{hud.style.display='none';}
          const tEl=document.getElementById('tabs');tEl.innerHTML='';
          (snap.tabLabels||[]).slice(0,3).forEach((t,i)=>{
            const d=document.createElement('div');d.className='pill'+(snap.activeTabIdx===i?' act':'');d.textContent=t;
            d.onclick=()=>{focIdx=0;act({type:'tab',idx:i});};tEl.appendChild(d);
          });
          const fEl=document.getElementById('filters');fEl.innerHTML='';
          (snap.filterLabels||[]).forEach((f,i)=>{
            const d=document.createElement('div');d.className='pill'+(snap.selectedFilterIdx===i?' act':'');d.textContent=f;
            d.onclick=()=>{focIdx=0;if(snap.activeTabIdx===2)act({type:'filter',idx:i});};fEl.appendChild(d);
          });
          const g=document.getElementById('grid');g.innerHTML='';
          const cards=(snap.cards||[]).slice(0,12);
          if(focIdx>=cards.length)focIdx=Math.max(0,cards.length-1);
          cards.forEach((c,i)=>{
            const d=document.createElement('div');d.className='card'+(i===focIdx?' foc':'');
            if(c.posterUrl){const im=document.createElement('img');im.className='bg';im.src=c.posterUrl;d.appendChild(im);}
            const ov=document.createElement('div');ov.className='ov';
            const b=document.createElement('div');b.className='badge';b.textContent=c.badge||'HD';
            const bw=document.createElement('div');
            const ct=document.createElement('div');ct.className='ctitle';ct.textContent=c.title||'';
            const cs=document.createElement('div');cs.className='csub';cs.textContent=c.subtitle||'';
            bw.appendChild(ct);bw.appendChild(cs);ov.appendChild(b);ov.appendChild(bw);d.appendChild(ov);
            d.onclick=()=>{focIdx=i;render();if(c.streamUrl)playUrl(c.streamUrl,c.title,'video');else if(c.actionCommand)act({type:'cmd',cmd:c.actionCommand});};
            g.appendChild(d);
          });
        }
        async function poll(){
          try{
            const r=await fetch('/tv/dashboard.json?v='+ver+roomQ);const j=await r.json();
            if(!j.unchanged){ver=j.v;snap=j;if(typeof j.focusedCardIdx==='number'&&j.focusedCardIdx>=0)focIdx=Math.min(11,j.focusedCardIdx);render();}
            const sr=await fetch('/tv/state'+(roomTv?('?tv='+encodeURIComponent(roomTv)):''));const s=await sr.json();
            if(s.updated_at&&s.updated_at!==lastMediaTs&&s.media_url&&s.media_url.indexOf('/tvbox-screen.jpg')<0){lastMediaTs=s.updated_at;playUrl(s.media_url,s.title||'Đang phát',s.media_type,s.multiview_url||'',s.multiview_title||'');}
          }catch(e){}
        }
        window.addEventListener('keydown',e=>{
          const k=e.keyCode||e.which;
          if(k===27||k===8||k===461||k===10009){if(playing){e.preventDefault();stopPlayer();return;}}
          if(playing)return;
          const n=Math.min(12,(snap.cards||[]).length);
          if(k===37){focIdx=Math.max(0,focIdx-1);render();}
          else if(k===39){focIdx=Math.min(n-1,focIdx+1);render();}
          else if(k===38){focIdx=Math.max(0,focIdx-4);render();}
          else if(k===40){focIdx=Math.min(n-1,focIdx+4);render();}
          else if(k===13){const c=(snap.cards||[])[focIdx];if(c){if(c.streamUrl)playUrl(c.streamUrl,c.title,'video');else if(c.actionCommand)act({type:'cmd',cmd:c.actionCommand});}}
          else if(k>=49&&k<=57){act({type:'cmd',cmd:'mở kênh '+(k-48)});}
        });
        setInterval(poll,850);poll();
        </script></body></html>
        """.trimIndent()
    }
}
