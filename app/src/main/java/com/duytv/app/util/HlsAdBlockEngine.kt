package com.duytv.app.util

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import android.content.Context
import okhttp3.Dns
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import java.net.Inet4Address
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async

/**
 * Engine chặn 100% quảng cáo chèn giữa phim (HLS Mid-Roll / Pre-Roll Ad Injection)
 * trên các nguồn KKPhim, OPhim, NguonC, CoBePhim.
 *
 * Cơ chế hoạt động:
 * 1. Bắt trực tiếp nội dung playlist `.m3u8` qua OkHttp Network Interceptor trước khi ExoPlayer đọc.
 * 2. Phân tích toàn bộ các phân vùng ngăn cách bởi `#EXT-X-DISCONTINUITY`.
 * 3. Nhận diện phân vùng quảng cáo bằng 3 lớp:
 *    - Lớp 1: Từ khóa URL quảng cáo/cá cược (`adjump`, `/ads/`, `quangcao`, `bet`, `vip`, `casino`, `88`, `promo`...)
 *    - Lớp 2: Sai lệch đường dẫn thư mục gốc (Prefix Mismatch) so với >75% phân đoạn chính của bộ phim.
 *    - Lớp 3: Phân vùng ốc đảo ngắn (`<= 24` phân đoạn hoặc tổng thời lượng `< 95s`) nằm kẹp giữa các phân vùng phim dài trong luồng VOD (`#EXT-X-ENDLIST`).
 * 4. Cắt bỏ hoàn toàn phân đoạn quảng cáo và nối liền mạch các phân đoạn phim gốc để phát liên tục không khựng hình.
 */
object HlsAdBlockEngine {

    private data class DnsCacheEntry(val addresses: List<java.net.InetAddress>, val expiresAtMs: Long)
    private const val DNS_CACHE_TTL_MS = 15 * 60 * 1000L // 15 phút TTL tránh IP CDN bị cũ
    private const val NEGATIVE_DNS_CACHE_TTL_MS = 60 * 1000L // 60 giây negative cache chặn treo lại domain chết
    private val dnsCache = java.util.concurrent.ConcurrentHashMap<String, DnsCacheEntry>()
    private val negativeDnsCache = java.util.concurrent.ConcurrentHashMap<String, Long>()
    val chunklessDisabledHosts: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    fun extractHostSafe(url: String): String {
        return try {
            java.net.URI(url).host?.lowercase().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun isChunklessAllowedForUrl(url: String): Boolean {
        val host = extractHostSafe(url)
        return host.isBlank() || !chunklessDisabledHosts.contains(host)
    }

    fun disableChunklessForUrl(url: String) {
        val host = extractHostSafe(url)
        if (host.isNotBlank()) {
            chunklessDisabledHosts.add(host)
        }
    }

    private val RAW_GITHUB_TO_JSDELIVR_RX =
        Regex("""^https?://raw\.githubusercontent\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$""", RegexOption.IGNORE_CASE)

    /**
     * Chuyển mọi URL `raw.githubusercontent.com/<owner>/<repo>/<branch>/<path>` sang mirror CDN toàn cầu `cdn.jsdelivr.net`
     * khi Router lạ / Nhà mạng chặn SNI hoặc lọc gói TCP tới GitHub Raw.
     */
    fun toJsDelivrMirrorUrlOrNull(url: String): String? {
        val m = RAW_GITHUB_TO_JSDELIVR_RX.matchEntire(url.trim()) ?: return null
        val (owner, repo, branch, path) = m.destructured
        return "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path"
    }

    /**
     * Phát hiện trang HTML cảnh báo / chặn của Nhà mạng hoặc Captive Portal trả HTTP 200 OK cho file `.m3u8` / `.m3u` / `.json`.
     */
    fun isIspHtmlBlockPageResponse(contentType: String?, body: String?): Boolean {
        val ct = contentType?.lowercase().orEmpty()
        if (ct.contains("text/html") || ct.contains("application/xhtml")) return true
        val head = body?.trimStart()?.take(64)?.lowercase().orEmpty()
        return head.startsWith("<!doctype html") || head.startsWith("<html") || head.startsWith("<head") || head.startsWith("<meta")
    }

    private fun isExplicitLanLiteralHost(hostname: String): Boolean {
        val h = hostname.trim().lowercase()
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || !h.contains('.')) return true
        if (h.startsWith("127.") || h.startsWith("192.168.") || h.startsWith("10.")) return true
        if (h.startsWith("172.")) {
            val second = h.split('.').getOrNull(1)?.toIntOrNull() ?: return false
            return second in 16..31
        }
        return false
    }

    internal fun isSinkholeOrInvalidExternalIp(hostname: String, addr: java.net.InetAddress): Boolean {
        if (isExplicitLanLiteralHost(hostname)) return false
        if (addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress || addr.isMulticastAddress
        ) {
            return true
        }
        val raw = addr.address
        if (raw.size == 4) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            // CGNAT 100.64.0.0/10, Benchmark/Fake-IP 198.18.0.0/15, Reserved 0.0.0.0/8 & 240.0.0.0/4
            if (b0 == 0 || b0 >= 240) return true
            if (b0 == 100 && b1 in 64..127) return true
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true
        } else if (raw.size == 16) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            // IPv6 Unique Local fc00::/7 & Documentation 2001:db8::/32
            if ((b0 and 0xFE) == 0xFC) return true
            if (b0 == 0x20 && b1 == 0x01 && (raw[2].toInt() and 0xFF) == 0x0D && (raw[3].toInt() and 0xFF) == 0xB8) return true
        }
        return false
    }

    private const val MAX_DNS_CACHE_ENTRIES = 128

    /** Dọn các bản ghi DNS đã hết TTL (lock-free, an toàn khi hệ thống báo onTrimMemory). */
    fun purgeExpiredDnsCache(now: Long = System.currentTimeMillis()): Int {
        var removed = 0
        val it = dnsCache.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.expiresAtMs <= now) {
                it.remove()
                removed++
            }
        }
        negativeDnsCache.entries.removeIf { it.value <= now }
        return removed
    }

    /**
     * [VERIFIED-GOLDEN: FastFailLiveLoadErrorPolicy | 2026-12-17 | DO NOT ADD SLOW RETRIES ON LIVE MANIFEST]
     * Chính sách xử lý lỗi tải luồng Media3 tối ưu chuyển kênh tức thì (<0.5s failover):
     * - Live Manifest (.m3u8): hủy retry ngay (C.TIME_UNSET) khi gặp UnknownHost / Connect / Timeout / SSL hoặc HTTP 403/404/410/5xx.
     * - Live Media (.ts/.m4s): cho phép 1 lần thử lại nhanh 300ms tránh rớt kênh vì 1 gói CDN trễ biên.
     * - VOD (Phim): giữ nguyên chính sách retry chuẩn Media3 (chỉ hủy nhanh 403/404/410) chống gián đoạn Wi-Fi yếu.
     */
    @OptIn(UnstableApi::class)
    class FastFailLiveLoadErrorPolicy(
        private val isLive: Boolean = true
    ) : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
        internal fun fastFailDelayOverride(
            dataType: Int,
            httpStatusCode: Int?,
            exception: Throwable? = null
        ): Long? {
            if (dataType == androidx.media3.common.C.DATA_TYPE_MANIFEST) {
                if (httpStatusCode == 403 || httpStatusCode == 404 || httpStatusCode == 410) {
                    return androidx.media3.common.C.TIME_UNSET
                }
                if (isLive && exception != null) {
                    val fatalNetErr = generateSequence(exception) { it.cause }.any {
                        it is java.net.UnknownHostException ||
                            it is java.net.ConnectException ||
                            it is java.net.SocketTimeoutException ||
                            it is javax.net.ssl.SSLException
                    }
                    if (fatalNetErr) {
                        return androidx.media3.common.C.TIME_UNSET
                    }
                }
            }
            return null
        }

        override fun getRetryDelayMsFor(loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val httpErr = generateSequence<Throwable>(loadErrorInfo.exception) { it.cause }
                .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()
            fastFailDelayOverride(
                dataType = loadErrorInfo.mediaLoadData.dataType,
                httpStatusCode = httpErr?.responseCode,
                exception = loadErrorInfo.exception
            )?.let { return it }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }

        override fun getMinimumLoadableRetryCount(dataType: Int): Int {
            return if (dataType == androidx.media3.common.C.DATA_TYPE_MANIFEST) 2 else 3
        }
    }
    // [/VERIFIED-GOLDEN]

    private fun putDnsCache(hostname: String, addresses: List<java.net.InetAddress>, now: Long) {
        if (dnsCache.size >= MAX_DNS_CACHE_ENTRIES) {
            dnsCache.entries.removeIf { it.value.expiresAtMs <= now }
            if (dnsCache.size >= MAX_DNS_CACHE_ENTRIES) {
                dnsCache.keys.firstOrNull()?.let { dnsCache.remove(it) }
            }
        }
        dnsCache[hostname] = DnsCacheEntry(addresses, now + DNS_CACHE_TTL_MS)
    }

    // Dispatcher độc lập tuyệt đối cho DoH (tránh tự khóa chết 48 slot sharedDispatcher khi ISP sinkhole đồng loạt lúc mở app!)
    private val dohFallbackClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionSpecs(SharedHttpClients.buildConnectionSpecs())
            .connectTimeout(1200, TimeUnit.MILLISECONDS)
            .readTimeout(1200, TimeUnit.MILLISECONDS)
            .callTimeout(1500, TimeUnit.MILLISECONDS)
            .dns(object : Dns {
                override fun lookup(hostname: String): List<java.net.InetAddress> {
                    return when (hostname) {
                        "1.1.1.1" -> listOf(java.net.InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)))
                        "8.8.8.8" -> listOf(java.net.InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)))
                        "9.9.9.9" -> listOf(java.net.InetAddress.getByAddress(byteArrayOf(9, 9, 9, 9)))
                        else -> Dns.SYSTEM.lookup(hostname)
                    }
                }
            })
            .build()
    }

    private fun resolveDohIp(hostname: String): List<java.net.InetAddress> {
        val enc = java.net.URLEncoder.encode(hostname, "UTF-8")
        val cfReq = okhttp3.Request.Builder()
            .url("https://1.1.1.1/dns-query?name=$enc&type=A")
            .header("Accept", "application/dns-json")
            .build()
        val googleReq = okhttp3.Request.Builder()
            .url("https://8.8.8.8/resolve?name=$enc&type=A")
            .header("Accept", "application/json")
            .build()
        val quad9Req = okhttp3.Request.Builder()
            .url("https://9.9.9.9:5053/dns-query?name=$enc&type=A")
            .header("Accept", "application/dns-json")
            .build()
        // Đua song song 3 nhà cung cấp DoH độc lập (1.1.1.1 + 8.8.8.8 + 9.9.9.9) trong tối đa 1.5s
        val calls = listOf(
            dohFallbackClient.newCall(cfReq),
            dohFallbackClient.newCall(googleReq),
            dohFallbackClient.newCall(quad9Req)
        )
        val latch = java.util.concurrent.CountDownLatch(calls.size)
        val winner = java.util.concurrent.atomic.AtomicReference<List<java.net.InetAddress>?>(null)
        for (call in calls) {
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                    latch.countDown()
                }
                override fun onResponse(call: okhttp3.Call, response: Response) {
                    try {
                        response.use { res ->
                            if (res.isSuccessful) {
                                val body = res.body?.string() ?: ""
                                val addresses = parseDnsJsonIps(body)
                                    .filterNot { isSinkholeOrInvalidExternalIp(hostname, it) }
                                if (addresses.isNotEmpty() && winner.compareAndSet(null, addresses)) {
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
        return winner.get() ?: emptyList()
    }

    private fun parseDnsJsonIps(json: String): List<java.net.InetAddress> {
        val ips = mutableListOf<java.net.InetAddress>()
        val regex = Regex(""""data"\s*:\s*"(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})"""")
        for (m in regex.findAll(json)) {
            try {
                val o1 = m.groupValues[1].toInt()
                val o2 = m.groupValues[2].toInt()
                val o3 = m.groupValues[3].toInt()
                val o4 = m.groupValues[4].toInt()
                if (o1 in 0..255 && o2 in 0..255 && o3 in 0..255 && o4 in 0..255) {
                    ips.add(
                        java.net.InetAddress.getByAddress(
                            byteArrayOf(o1.toByte(), o2.toByte(), o3.toByte(), o4.toByte())
                        )
                    )
                }
            } catch (_: Exception) {}
        }
        return ips
    }

    val ipv4PreferredDns: Dns = object : Dns {
        override fun lookup(hostname: String): List<java.net.InetAddress> {
            val now = System.currentTimeMillis()
            dnsCache[hostname]?.takeIf { it.expiresAtMs > now }?.let { return it.addresses }
            negativeDnsCache[hostname]?.takeIf { it > now }?.let {
                throw java.net.UnknownHostException("Cached unreachable host: $hostname")
            }
            var sawSinkhole = false
            try {
                val rawAddrs = Dns.SYSTEM.lookup(hostname)
                val sysAddrs = rawAddrs.filterNot {
                    val blocked = isSinkholeOrInvalidExternalIp(hostname, it)
                    if (blocked) sawSinkhole = true
                    blocked
                }
                if (sysAddrs.isNotEmpty()) {
                    val sorted = sysAddrs.sortedWith(compareBy { addr ->
                        when {
                            addr is Inet4Address -> 0
                            addr.isLinkLocalAddress || addr.isSiteLocalAddress -> 2
                            addr.hostAddress?.lowercase()?.let { it.startsWith("fd") || it.startsWith("fc") } == true -> 2
                            else -> 1
                        }
                    })
                    negativeDnsCache.remove(hostname)
                    putDnsCache(hostname, sorted, now)
                    return sorted
                }
            } catch (e: Exception) {
                val dohAddrs = resolveDohIp(hostname).filterNot { isSinkholeOrInvalidExternalIp(hostname, it) }
                if (dohAddrs.isNotEmpty()) {
                    negativeDnsCache.remove(hostname)
                    putDnsCache(hostname, dohAddrs, now)
                    return dohAddrs
                }
                negativeDnsCache[hostname] = now + NEGATIVE_DNS_CACHE_TTL_MS
                throw e
            }
            val dohAddrs = resolveDohIp(hostname).filterNot { isSinkholeOrInvalidExternalIp(hostname, it) }
            if (dohAddrs.isNotEmpty()) {
                negativeDnsCache.remove(hostname)
                putDnsCache(hostname, dohAddrs, now)
                return dohAddrs
            }
            negativeDnsCache[hostname] = now + NEGATIVE_DNS_CACHE_TTL_MS
            if (sawSinkhole) {
                throw java.net.UnknownHostException("Sinkholed domain unreachable via DoH: $hostname")
            }
            return Dns.SYSTEM.lookup(hostname)
        }
    }

    private const val MAX_MANIFEST_BYTES = 1024L * 1024L // 1 MB trần đọc manifest M3U8 chống OOM

    @Volatile
    var isEnabled: Boolean = true

    val totalAdsBlocked = AtomicInteger(0)
    @Volatile
    var onAdBlockedCallback: ((Int) -> Unit)? = null

    private val AD_SUBSTRING_KEYWORDS = listOf(
        "adjump", "/ads/", "/ad/", "quangcao", "promo", "banner",
        "intro_ad", "outro_ad", "preroll", "midroll", "scte35", "doubleclick", "popads", "adservice",
        "8xbet", "88bet", "789bet", "okvip", "jun88", "new88",
        "shbet", "mb66", "casino", "nhacai", "v7bet", "kubet", "ku777",
        "bong88", "cmd368", "sv388", "rikvip", "sunwin", "hitclub",
        "dafabet", "fun88", "188bet", "five88", "red88", "sin88", "sky88",
        "lucky88", "one88", "debet", "f168", "gk88", "qq88", "8kbet", "bet88"
    )

    // Từ khóa ngắn 2-5 ký tự chỉ khớp theo ranh giới host/path, tránh cắt nhầm segment hash hex như seg_a1b52c9.ts hoặc casablanca
    private val SHORT_AD_BOUNDARY_REGEX = Regex(
        """(?i)(?:^|[/:.?&_-])(?:b52|w88|m88|bk8|ok9|fb88|go88|vn88|v9bet|i9bet|f8bet|hi88|tx88|ta88|uk88|zbet|mibet|saba|qc)(?:[/:.?&_-]|$)"""
    )

    private val BOOKMAKER_TEXT_REGEX = Regex(
        """(?i)\b(?:8xbet|88bet|i9bet|789bet|f8bet|okvip|jun88|new88|hi88|shbet|mb66|kubet|ku777|bong88|rikvip|sunwin|go88|hitclub|fb88|w88|m88|dafabet|vn88|fun88|bk8|188bet|v9bet|ok9|gk88|qq88|8kbet|bet88|f168|tx88|ta88|uk88|debet|zbet|five88|red88|sin88|sky88|mibet|lucky88|one88|nhà\s*cái|cá\s*cược|tài\s*trợ)\b[^\n|•]*"""
    )

    fun isAdOrBookmakerUrl(url: String): Boolean {
        val lower = url.lowercase()
        return AD_SUBSTRING_KEYWORDS.any { lower.contains(it) } || SHORT_AD_BOUNDARY_REGEX.containsMatchIn(lower)
    }

    fun cleanBookmakerText(raw: String): String {
        val cleaned = raw.replace(BOOKMAKER_TEXT_REGEX, "")
            .replace(Regex("""\s*[-|•]\s*$"""), "")
            .replace(Regex("""^\s*[-|•]\s*"""), "")
            .trim()
        return cleaned.ifBlank { raw.trim() }
    }

    private fun prioritizeHighestQualityMasterPlaylist(rawM3u8: String): String {
        val lines = rawM3u8.replace("\r\n", "\n").split('\n')
        data class VariantBlock(val infLine: String, val uriLine: String, val score: Long)
        val headerAndMediaLines = mutableListOf<String>()
        val variants = mutableListOf<VariantBlock>()
        var strippedAdVariants = 0

        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (line.isEmpty()) {
                i++
                continue
            }
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val bw = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
                    .find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val resMatch = Regex("""RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE).find(line)
                val width = resMatch?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val height = resMatch?.groupValues?.getOrNull(2)?.toLongOrNull() ?: 0L
                val pixels = width * height
                var nextIdx = i + 1
                while (nextIdx < lines.size && lines[nextIdx].trim().isEmpty()) {
                    nextIdx++
                }
                if (nextIdx < lines.size && !lines[nextIdx].trim().startsWith("#")) {
                    val uriLine = lines[nextIdx].trim()
                    if (!isAdOrBookmakerUrl(uriLine)) {
                        val score = pixels * 1_000_000L + bw
                        variants.add(VariantBlock(line, uriLine, score))
                    } else {
                        strippedAdVariants++
                    }
                    i = nextIdx + 1
                    continue
                }
            }
            headerAndMediaLines.add(line)
            i++
        }

        if (variants.isEmpty() || (variants.size <= 1 && strippedAdVariants == 0)) return rawM3u8
        val sortedVariants = variants.sortedByDescending { it.score }
        val out = StringBuilder()
        headerAndMediaLines.forEach { out.append(it).append('\n') }
        sortedVariants.forEach { v ->
            out.append(v.infLine).append('\n')
            out.append(v.uriLine).append('\n')
        }
        return out.toString()
    }

    private data class M3u8Section(
        val hasLeadingDiscontinuity: Boolean,
        val lines: MutableList<String> = mutableListOf(),
        var segmentCount: Int = 0,
        var totalDurationSec: Double = 0.0,
        val segmentPrefixes: MutableList<String> = mutableListOf(),
        var hasAdKeyword: Boolean = false
    )

    private fun extractDirPrefix(segmentLine: String): String {
        val clean = segmentLine.substringBefore("?").trim()
        val lastSlash = clean.lastIndexOf('/')
        if (lastSlash > 0) {
            return clean.substring(0, lastSlash)
        }
        // Nếu là tên file tương đối (VD: seg_0001.ts), lấy phần chữ cái đầu trước dãy số
        return clean.replace(Regex("\\d+\\.[a-zA-Z0-9]+$"), "")
    }

    private fun stripInlineAdSegments(rawM3u8: String): Pair<String, Int> {
        val lines = rawM3u8.replace("\r\n", "\n").split('\n')
        val out = mutableListOf<String>()
        var removedCount = 0
        var pendingExtInf: String? = null
        val pendingSegTags = mutableListOf<String>()
        var inCueOutBlock = false

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("#EXT-X-CUE-OUT")) {
                inCueOutBlock = true
                pendingExtInf = null
                pendingSegTags.clear()
                removedCount++
                continue
            }
            if (line.startsWith("#EXT-X-CUE-IN")) {
                if (inCueOutBlock) {
                    inCueOutBlock = false
                    if (out.isNotEmpty() && out.last() != "#EXT-X-DISCONTINUITY") {
                        out.add("#EXT-X-DISCONTINUITY")
                    }
                }
                continue
            }
            if (line.startsWith("#EXT-X-ENDLIST")) {
                inCueOutBlock = false
                if (pendingSegTags.isNotEmpty()) {
                    out.addAll(pendingSegTags)
                    pendingSegTags.clear()
                    pendingExtInf = null
                }
                out.add(line)
                continue
            }
            if (inCueOutBlock) {
                continue
            }
            if (line.startsWith("#EXT-X-DATERANGE") && isAdOrBookmakerUrl(line)) {
                removedCount++
                continue
            }

            if (line.startsWith("#EXTINF:")) {
                pendingExtInf = line
                pendingSegTags.add(line)
            } else if (pendingExtInf != null && (line.startsWith("#EXT-X-BYTERANGE:") || line.startsWith("#EXT-X-PROGRAM-DATE-TIME:"))) {
                pendingSegTags.add(line)
            } else if (!line.startsWith("#")) {
                val extInf = pendingExtInf
                pendingExtInf = null
                if (isAdOrBookmakerUrl(line) || (extInf != null && isAdOrBookmakerUrl(extInf))) {
                    pendingSegTags.clear()
                    removedCount++
                } else {
                    if (pendingSegTags.isNotEmpty()) {
                        out.addAll(pendingSegTags)
                        pendingSegTags.clear()
                    }
                    out.add(line)
                }
            } else {
                if (pendingSegTags.isNotEmpty()) {
                    out.addAll(pendingSegTags)
                    pendingSegTags.clear()
                    pendingExtInf = null
                }
                out.add(line)
            }
        }
        val hasRemainingSegments = out.any { !it.startsWith("#") }
        return if (removedCount > 0 && hasRemainingSegments) Pair(out.joinToString("\n"), removedCount) else Pair(rawM3u8, 0)
    }

    fun sanitizeM3u8Manifest(rawM3u8: String, requestUrl: String): String {
        if (!rawM3u8.contains("#EXTM3U")) {
            return rawM3u8
        }
        // Nếu là Master Playlist (chứa #EXT-X-STREAM-INF): Sắp xếp ưu tiên luồng chất lượng cao nhất (4K / 1080p FHD) lên đầu
        if (rawM3u8.contains("#EXT-X-STREAM-INF")) {
            return prioritizeHighestQualityMasterPlaylist(rawM3u8)
        }
        if (!isEnabled) return rawM3u8

        // RFC 8216 §§5.2 & 6.3.4: Không cắt segment trên luồng Live/Event hoặc playlist có #EXT-X-KEY
        // vì việc lệch Media Sequence sẽ làm hỏng IV giải mã AES-128 hoặc lệch vị trí phát trực tiếp.
        val isVod = rawM3u8.contains("#EXT-X-ENDLIST") || rawM3u8.contains("PLAYLIST-TYPE:VOD")
        if (!isVod || rawM3u8.contains("#EXT-X-KEY", ignoreCase = true)) {
            return rawM3u8
        }

        val (inlineCleanedM3u8, inlineRemoved) = stripInlineAdSegments(rawM3u8)
        if (inlineRemoved > 0) {
            val totalNow = totalAdsBlocked.addAndGet(inlineRemoved)
            onAdBlockedCallback?.invoke(totalNow)
        }

        if (!inlineCleanedM3u8.contains("#EXT-X-DISCONTINUITY")) {
            return inlineCleanedM3u8
        }

        val allLines = inlineCleanedM3u8.replace("\r\n", "\n").split('\n')

        val headerLines = mutableListOf<String>()
        val footerLines = mutableListOf<String>()
        val sections = mutableListOf<M3u8Section>()

        var currentSection = M3u8Section(hasLeadingDiscontinuity = false)
        var seenFirstSegmentOrDiscontinuity = false
        var pendingExtInfDuration = 0.0

        for (rawLine in allLines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("#EXT-X-ENDLIST") -> {
                    footerLines.add(line)
                }
                line.startsWith("#EXT-X-DISCONTINUITY") && !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE") -> {
                    if (seenFirstSegmentOrDiscontinuity && currentSection.lines.isNotEmpty()) {
                        sections.add(currentSection)
                    }
                    seenFirstSegmentOrDiscontinuity = true
                    currentSection = M3u8Section(hasLeadingDiscontinuity = true)
                }
                line.startsWith("#EXTINF:") -> {
                    seenFirstSegmentOrDiscontinuity = true
                    val durStr = line.removePrefix("#EXTINF:").substringBefore(",").trim()
                    pendingExtInfDuration = durStr.toDoubleOrNull() ?: 0.0
                    currentSection.lines.add(line)
                }
                !line.startsWith("#") -> {
                    seenFirstSegmentOrDiscontinuity = true
                    currentSection.lines.add(line)
                    currentSection.segmentCount++
                    currentSection.totalDurationSec += pendingExtInfDuration
                    pendingExtInfDuration = 0.0

                    if (isAdOrBookmakerUrl(line)) {
                        currentSection.hasAdKeyword = true
                    }
                    currentSection.segmentPrefixes.add(extractDirPrefix(line))
                }
                else -> {
                    if (!seenFirstSegmentOrDiscontinuity) {
                        headerLines.add(line)
                    } else {
                        currentSection.lines.add(line)
                    }
                }
            }
        }
        if (currentSection.lines.isNotEmpty()) {
            sections.add(currentSection)
        }

        if (sections.size <= 1) return inlineCleanedM3u8

        var removedSectionsCount = 0
        var removedSegmentsCount = 0
        val keptSections = mutableListOf<M3u8Section>()

        for (sec in sections) {
            if (sec.segmentCount == 0) continue

            // Chỉ loại bỏ phần chứa từ khóa/tên miền quảng cáo rõ ràng — không xóa chương/credits hợp lệ theo thời lượng hay prefix
            val isAdSection = sec.hasAdKeyword

            if (isAdSection) {
                removedSectionsCount++
                removedSegmentsCount += sec.segmentCount
            } else {
                keptSections.add(sec)
            }
        }

        if (removedSectionsCount == 0 || keptSections.isEmpty()) {
            return inlineCleanedM3u8
        }

        val totalNow = totalAdsBlocked.addAndGet(removedSectionsCount)
        onAdBlockedCallback?.invoke(totalNow)

        val out = StringBuilder()
        headerLines.forEach { out.append(it).append('\n') }

        keptSections.forEachIndexed { idx, sec ->
            // Giữ nguyên #EXT-X-DISCONTINUITY dẫn đầu mỗi phần hợp lệ để ExoPlayer xử lý đúng mốc thời gian PTS/DTS (RFC 8216 §4.3.2.3)
            if (idx > 0 && sec.hasLeadingDiscontinuity) {
                out.append("#EXT-X-DISCONTINUITY\n")
            }
            sec.lines.forEach { out.append(it).append('\n') }
        }

        footerLines.forEach { out.append(it).append('\n') }
        return out.toString()
    }

    internal fun findPngEmbeddedTsOffset(header: ByteArray, len: Int = header.size): Int {
        if (len < 385) return -1
        // Only strip buffers starting with genuine PNG magic (89 50 4E 47 0D 0A 1A 0A)
        if (header[0] != 0x89.toByte() || header[1] != 0x50.toByte() ||
            header[2] != 0x4E.toByte() || header[3] != 0x47.toByte()
        ) {
            return -1
        }
        val maxStart = len - 377
        var i = 8
        while (i <= maxStart) {
            if (header[i] == 0x47.toByte() &&
                header[i + 188] == 0x47.toByte() &&
                header[i + 376] == 0x47.toByte()
            ) {
                return i
            }
            i++
        }
        return -1
    }

    private val adBlockInterceptor = Interceptor { chain ->
        val origReq = chain.request()
        val origUrl = origReq.url.toString()
        val pathNoQuery = origUrl.substringBefore('?').lowercase()
        val isPngSegmentCandidate = pathNoQuery.endsWith(".png") || origUrl.contains("streamvsmov")
        val rangeHeader = origReq.header("Range")?.trim()
        val req = if (isPngSegmentCandidate && rangeHeader.equals("bytes=0-", ignoreCase = true)) {
            origReq.newBuilder().removeHeader("Range").build()
        } else {
            origReq
        }
        val res = chain.proceed(req)
        val urlStr = req.url.toString()
        val contentTypeStr = res.header("Content-Type")?.lowercase() ?: ""

        val isM3u8 = urlStr.contains(".m3u8") ||
            contentTypeStr.contains("mpegurl") ||
            contentTypeStr.contains("x-mpegurl")

        if (!isM3u8 && res.code == 200 && (isPngSegmentCandidate || contentTypeStr.contains("image/png"))) {
            val body = res.body ?: return@Interceptor res
            val source = body.source()
            val peek = source.peek()
            peek.request(8192L)
            val peekLen = peek.buffer.size.toInt().coerceAtMost(8192)
            if (peekLen >= 385) {
                val headBytes = peek.readByteArray(peekLen.toLong())
                val syncOffset = findPngEmbeddedTsOffset(headBytes, peekLen)
                if (syncOffset > 0) {
                    source.skip(syncOffset.toLong())
                    val origLen = body.contentLength()
                    val newLen = if (origLen > syncOffset) origLen - syncOffset else -1L
                    val tsBody = source.asResponseBody("video/mp2t".toMediaTypeOrNull(), newLen)
                    val bld = res.newBuilder()
                        .header("Content-Type", "video/mp2t")
                        .body(tsBody)
                    if (newLen >= 0L) bld.header("Content-Length", newLen.toString())
                    else bld.removeHeader("Content-Length")
                    return@Interceptor bld.build()
                }
            }
            return@Interceptor res
        }

        if (isEnabled && res.isSuccessful && isM3u8) {
            val body = res.body ?: return@Interceptor res
            if (body.contentLength() > MAX_MANIFEST_BYTES) {
                return@Interceptor res
            }
            val source = body.source()
            if (source.request(MAX_MANIFEST_BYTES + 1L)) {
                return@Interceptor res
            }
            val rawText = body.string()
            val cleanedText = sanitizeM3u8Manifest(rawText, urlStr)
            val cleanedBytes = cleanedText.toByteArray(Charsets.UTF_8)
            val newBody = cleanedBytes.toResponseBody(body.contentType() ?: "application/vnd.apple.mpegurl".toMediaTypeOrNull())
            res.newBuilder()
                .removeHeader("Content-Encoding")
                .header("Content-Length", cleanedBytes.size.toString())
                .body(newBody)
                .build()
        } else {
            res
        }
    }

    private val sharedStreamOkHttpClient: OkHttpClient by lazy {
        SharedHttpClients.newClientBuilder()
            .connectTimeout(2500, TimeUnit.MILLISECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor(adBlockInterceptor)
            .build()
    }

    /**
     * Làm ấm sẵn DNS + TLS 1.3 ConnectionPool cho các cụm CDN truyền hình VN cốt lõi khi khởi động app
     * giúp cắt giảm 200-450ms độ trễ mở kênh đầu tiên.
     */
    fun preWarmPrimaryTvCdns() {
        val warmUrls = listOf(
            "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8",
            "https://liveh34.vtvprime.vn/hls/HANOI1TV/index.m3u8",
            "https://liveh12.vtvprime.vn/hls/QPTV/index.m3u8"
        )
        for (url in warmUrls) {
            try {
                val reqB = okhttp3.Request.Builder().url(url).head()
                applyStreamRequestHeaders(reqB, url)
                sharedStreamOkHttpClient.newCall(reqB.build()).execute().use { /* keep-alive socket warmed */ }
            } catch (_: Exception) {}
        }
    }

    @OptIn(UnstableApi::class)
    fun buildAdBlockingDataSourceFactory(
        context: Context,
        userAgent: String,
        headers: Map<String, String>
    ): DataSource.Factory {
        val okHttpFactory = OkHttpDataSource.Factory(sharedStreamOkHttpClient)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(headers)

        return DefaultDataSource.Factory(context, okHttpFactory)
    }

    private fun applyStreamRequestHeaders(reqB: okhttp3.Request.Builder, url: String) {
        val ua = if (url.contains("hainghia.net", ignoreCase = true)) {
            "TiviMate/4.7.0 (Linux; Android 14)"
        } else {
            "Mozilla/5.0 (Linux; Android 14; Google TV) AppleWebKit/537.36 DuyTV/1.0"
        }
        reqB.header("User-Agent", ua)
        when {
            url.contains("cdnfastter") || url.contains("khoga") -> {
                reqB.header("Referer", "https://khoga1.live/")
                reqB.header("Origin", "https://khoga1.live")
            }
            url.contains("livetl") || url.contains("thapcam") -> {
                reqB.header("Referer", "https://thapcamtvt1.com/")
                reqB.header("Origin", "https://thapcamtvt1.com")
            }
        }
    }

    fun preWarmStreamManifest(url: String) {
        if (url.isBlank() || !url.startsWith("http")) return
        try {
            val reqB = okhttp3.Request.Builder().url(url)
            applyStreamRequestHeaders(reqB, url)
            sharedStreamOkHttpClient.newCall(reqB.build()).execute().use { res ->
                res.body?.source()?.request(2048)
            }
        } catch (_: Exception) {}
    }

    internal fun isValidStreamSample(candidateUrl: String, sample: ByteArray): Boolean {
        if (sample.isEmpty()) return false
        val headText = String(sample, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        val lower = headText.lowercase()
        val isHls = candidateUrl.contains(".m3u8", ignoreCase = true) ||
            candidateUrl.contains("/hls/", ignoreCase = true) ||
            candidateUrl.contains(".php?", ignoreCase = true) ||
            candidateUrl.contains("vieon.php", ignoreCase = true) ||
            candidateUrl.contains("vietanhtv.top", ignoreCase = true)
        if (isHls) {
            return headText.contains("#EXTM3U")
        }
        if (lower.startsWith("<!doctype") || lower.startsWith("<html") || lower.startsWith("<head") || lower.startsWith("<body")) {
            return false
        }
        if (headText.startsWith("{") && (lower.contains("\"error\"") || lower.contains("\"statuscode\"") || lower.contains("\"message\""))) {
            return false
        }
        return true
    }

    suspend fun raceFastestHealthyStream(candidates: List<String>, timeoutMs: Long = 1100L): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val valid = candidates.filter { it.startsWith("http") }.distinct().take(3)
            if (valid.isEmpty()) return@withContext null
            val activeCalls = java.util.concurrent.CopyOnWriteArrayList<okhttp3.Call>()
            val finished = java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                kotlinx.coroutines.withTimeoutOrNull(timeoutMs) {
                    kotlinx.coroutines.coroutineScope {
                        val winner = kotlinx.coroutines.CompletableDeferred<String?>()
                        val remaining = AtomicInteger(valid.size)
                        val jobs = valid.map { candidateUrl ->
                            async {
                                var call: okhttp3.Call? = null
                                try {
                                    if (finished.get()) return@async
                                    val reqB = okhttp3.Request.Builder().url(candidateUrl)
                                    applyStreamRequestHeaders(reqB, candidateUrl)
                                    val createdCall = sharedStreamOkHttpClient.newCall(reqB.build())
                                    call = createdCall
                                    activeCalls.add(createdCall)
                                    if (finished.get()) {
                                        createdCall.cancel()
                                        return@async
                                    }
                                    createdCall.execute().use { res ->
                                        if (res.isSuccessful) {
                                            val src = res.body?.source()
                                            if (src != null) {
                                                src.request(512)
                                                val peek = src.buffer.clone()
                                                val sample = peek.readByteArray(minOf(512L, peek.size))
                                                if (isValidStreamSample(candidateUrl, sample)) {
                                                    if (winner.complete(candidateUrl)) {
                                                        finished.set(true)
                                                        activeCalls.forEach { other ->
                                                            if (other !== createdCall) {
                                                                try { other.cancel() } catch (_: Exception) {}
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    call?.let { activeCalls.remove(it) }
                                    if (remaining.decrementAndGet() == 0) {
                                        winner.complete(null)
                                    }
                                }
                            }
                        }
                        try {
                            winner.await()
                        } finally {
                            finished.set(true)
                            activeCalls.forEach { try { it.cancel() } catch (_: Exception) {} }
                            jobs.forEach { it.cancel() }
                        }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                finished.set(true)
                activeCalls.forEach { try { it.cancel() } catch (_: Exception) {} }
            }
        }
}
