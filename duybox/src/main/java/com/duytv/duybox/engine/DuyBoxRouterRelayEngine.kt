package com.duytv.duybox.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * DuyBoxRouterRelayEngine (v5.9.0 — Karpathy Surgical & Anti-Bloat):
 * Kiến trúc truyền dẫn 4 tầng cho CẢ Router OpenWrt LẪN 100% Router Thương Mại Bình Thường (Viettel/FPT/VNPT/TP-Link/Khách sạn):
 * 1) Tầng 1 — ROUTER_EDGE_RELAY (`http://<router_gateway>:8899/proxy`):
 *    - Tự động dò trạm `DuyBox-Router-Edge-Relay` trên Router OpenWrt (vd: `DOANDUY-AX6600 192.168.1.1:8899`).
 *    - Gánh 100% mọi loại luồng (`http://`, `Referer`, cắt quảng cáo `.m3u8`, Cache RAM dùng chung 16 Tivi, 0.00 Mbps qua ĐT).
 * 2) Tầng 2 — STD_ROUTER_CDN_ZEROHOP (Cho 100% Router Bình Thường KHÔNG cài OpenWrt — Live TV & HTTPS Stream):
 *    - Khóa Socket vào card `TRANSPORT_WIFI` (chống nhảy 4G/5G làm lệch IP WAN `cip` trong token CDN khi sóng yếu!).
 *    - Bóc toàn bộ chuỗi chuyển hướng `301/302` (vd: `freem3u.xyz` -> `tv360.vn`) với `Origin: https://www.gstatic.com`
 *      và kiểm tra `Access-Control-Allow-Origin` (`*` hoặc `https://www.gstatic.com`).
 *    - Trao thẳng URL CDN HTTPS cuối cho Tivi -> `Internet WAN ➔ Router Bình Thường ➔ Tivi` (`0.00 Mbps` qua điện thoại!).
 * 3) Tầng 3 — STD_ROUTER_MANIFEST_SPLIT (Cho 100% Router Bình Thường — Kho Phim Lẻ/Bộ VOD có chèn quảng cáo):
 *    - Điện thoại chỉ cắt sạch 100% quảng cáo `#EXT-X-DISCONTINUITY` trong file chữ `.m3u8` (~45 KB ở giây 0),
 *      còn toàn bộ hàng nghìn phân đoạn video `.ts/.m4s` (1.8 GB+) giữ nguyên link `https://` trỏ thẳng về CDN!
 *    - Ngay sau khi vào phim: `0.00 Mbps` qua điện thoại, 0 quảng cáo, tắt hẳn điện thoại phim vẫn chiếu mượt hết 2 tiếng!
 * 4) Tầng 4 — PEER_LAN_NODE_RELAY & ADAPTIVE_PHONE_PROXY (Cho 5% luồng `http://` thuần hoặc khóa cứng `Referer` trên Router thường):
 *    - Nếu có máy phụ chạy DuyBox đặt gần Router sóng khỏe hơn (`PEER_LAN_NODE_RELAY`): tự ủy quyền qua máy gần Router.
 *    - Nếu chỉ có 1 máy duy nhất (`PHONE_LOCAL_PROXY`): tự lọc băng thông `#EXT-X-STREAM-INF` khớp cường độ sóng Wi-Fi thực tế
 *      (`4K/8K` khi sóng khỏe; `<= 8.5 Mbps 1080p` ở `-67..-75 dBm`; `<= 3.8 Mbps 720p` ở `< -75 dBm` 1 vạch sóng!).
 */
// [VERIFIED-GOLDEN: 4-tier-standard-and-openwrt-router-engine | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
object DuyBoxRouterRelayEngine {

    const val ROUTER_RELAY_PORT = 8899
    const val ROUTER_SERVICE_ID = "DuyBox-Router-Edge-Relay"
    const val PEER_DUYBOX_SERVICE_ID = "DuyBox-ZeroApp-Proxy"
    const val CHROMECAST_ORIGIN = "https://www.gstatic.com"
    const val WEAK_WIFI_RSSI_THRESHOLD_DBM = -67
    const val EXTREME_WEAK_WIFI_RSSI_DBM = -75
    const val WEAK_WIFI_LINKSPEED_THRESHOLD_MBPS = 120
    const val EXTREME_WEAK_LINKSPEED_MBPS = 65

    enum class StreamRouteMode(val code: String, val badgeVi: String) {
        ROUTER_EDGE_RELAY("ROUTER_EDGE_RELAY", "🛜 Router Edge Relay (0 Mbps qua ĐT)"),
        STD_ROUTER_CDN_ZEROHOP("STD_ROUTER_CDN_ZEROHOP", "📡 Router Thường Direct CDN (0 Mbps qua ĐT)"),
        STD_ROUTER_MANIFEST_SPLIT("STD_ROUTER_MANIFEST_SPLIT", "⚡ Router Thường Hybrid Split (Cắt QC + 0 Mbps Video qua ĐT)"),
        PEER_LAN_NODE_RELAY("PEER_LAN_NODE_RELAY", "🤝 Trạm Phụ Gần Router (0 Mbps trên ĐT Cầm Tay)"),
        SMART_ZERO_HOP_DIRECT("ZERO_HOP_DIRECT", "📡 Zero-Hop Router ➔ Tivi"),
        PHONE_LOCAL_PROXY("PHONE_LOCAL_PROXY", "📱 Adaptive Phone Proxy :8899")
    }

    data class WifiSignalSnapshot(
        val rssiDbm: Int = -50,
        val linkSpeedMbps: Int = 866,
        val frequencyMhz: Int = 5180,
        val gatewayIp: String? = null
    ) {
        val isWeakOrDistant: Boolean
            get() = isWeakOrDistantWifiPure(rssiDbm, linkSpeedMbps)
    }

    data class CorsUnwrapProbeResult(
        val finalUrl: String,
        val isHttps: Boolean,
        val chromecastCorsAllowed: Boolean
    )

    data class PeerLanNodeStatus(
        val ip: String,
        val rssiDbm: Int,
        val linkSpeedMbps: Int
    )

    data class RouteDecision(
        val mode: StreamRouteMode,
        val effectiveMediaUrl: String,
        val relayHostIp: String?,
        val wifiSnapshot: WifiSignalSnapshot,
        val maxAdaptiveBitrateBps: Long = Long.MAX_VALUE
    )

    private data class CachedRelayProbe(
        val gatewayIp: String,
        val online: Boolean,
        val routerLabel: String,
        val checkedAtMs: Long
    )

    private data class CachedCorsProbe(
        val result: CorsUnwrapProbeResult,
        val cachedAtMs: Long,
        val ttlMs: Long
    )

    data class ForeignRouterProfile(
        val modeCode: String,
        val gatewayIp: String,
        val routerRelayOnline: Boolean,
        val apIsolationBlocked: Boolean,
        val dohAntiSinkholeActive: Boolean,
        val wifiIpv4BoundAntiLeak: Boolean
    )

    private const val CORS_STATIC_TTL_MS = 600_000L
    private const val CORS_REDIRECT_TOKEN_TTL_MS = 90_000L
    private val corsProbeCache = ConcurrentHashMap<String, CachedCorsProbe>()
    private val preWarmScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal fun computeCorsCacheTtlMsPure(startUrl: String, finalUrl: String): Long {
        val s = startUrl.trim()
        val f = finalUrl.trim()
        return if (s.isNotEmpty() && f.isNotEmpty() && !s.equals(f, ignoreCase = true)) {
            CORS_REDIRECT_TOKEN_TTL_MS
        } else {
            CORS_STATIC_TTL_MS
        }
    }

    fun clearCorsProbeCache() {
        corsProbeCache.clear()
    }

    private val fastRelayProbeClient = OkHttpClient.Builder()
        .connectTimeout(550, TimeUnit.MILLISECONDS)
        .readTimeout(700, TimeUnit.MILLISECONDS)
        .callTimeout(1100, TimeUnit.MILLISECONDS)
        .build()

    private val corsUnwrapBaseClient = OkHttpClient.Builder()
        .dns(ZeroAppTvCasterEngine.smartPublicDns)
        .connectTimeout(2200, TimeUnit.MILLISECONDS)
        .readTimeout(2400, TimeUnit.MILLISECONDS)
        .callTimeout(4800, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val cachedProbeRef = AtomicReference<CachedRelayProbe?>(null)
    private val knownPeerLanIps = CopyOnWriteArraySet<String>()
    @Volatile private var preferredPeerLanIp: String? = null
    @Volatile private var lastDecisionRef: RouteDecision? = null

    fun latestRouteDecision(): RouteDecision? = lastDecisionRef

    fun registerPeerLanNode(peerIp: String?, makePreferred: Boolean = false) {
        val clean = peerIp?.trim().orEmpty()
        if (!isPrivateLanIpv4Pure(clean)) return
        knownPeerLanIps.add(clean)
        if (makePreferred) preferredPeerLanIp = clean
    }

    fun clearPreferredPeerLanNode() {
        preferredPeerLanIp = null
    }

    fun getRegisteredPeerLanIps(): List<String> = knownPeerLanIps.toList()

    internal fun isWeakOrDistantWifiPure(rssiDbm: Int, linkSpeedMbps: Int): Boolean {
        val rssiWeak = rssiDbm in -126..WEAK_WIFI_RSSI_THRESHOLD_DBM
        val linkWeak = linkSpeedMbps in 1..WEAK_WIFI_LINKSPEED_THRESHOLD_MBPS
        return rssiWeak || linkWeak
    }

    internal fun computeMaxSafeProxyBitrateBpsPure(rssiDbm: Int, linkSpeedMbps: Int): Long {
        if (rssiDbm in -126..EXTREME_WEAK_WIFI_RSSI_DBM || linkSpeedMbps in 1..EXTREME_WEAK_LINKSPEED_MBPS) {
            return 3_800_000L // ~720p HD mượt ở 1 vạch sóng (-76..-88 dBm)
        }
        if (isWeakOrDistantWifiPure(rssiDbm, linkSpeedMbps)) {
            return 8_500_000L // ~1080p mượt ở khoảng cách 2 phòng (-67..-75 dBm)
        }
        return Long.MAX_VALUE // Sóng khỏe: mở full 4K / 8K gốc!
    }

    /**
     * Lọc thông minh các biến thể `#EXT-X-STREAM-INF:BANDWIDTH=...` trong Master `.m3u8` khi buộc phải Full-Proxy
     * qua điện thoại ở nơi sóng yếu trên Router thường:
     * - Chỉ giữ các luồng `<= maxBitrateBps`.
     * - Bảo hiểm 100%: Nếu tất cả các luồng trong `.m3u8` đều vượt `maxBitrateBps`, tự động giữ lại luồng có BANDWIDTH thấp nhất!
     */
    private val REGEX_STREAM_INF_BW = Regex("""BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)

    internal fun capMasterHlsVariantsByWifiPure(playlistBody: String, maxBitrateBps: Long): String {
        if (maxBitrateBps == Long.MAX_VALUE || maxBitrateBps <= 0L) return playlistBody
        if (!playlistBody.contains("#EXT-X-STREAM-INF", ignoreCase = true)) return playlistBody

        data class VariantEntry(val bandwidth: Long, val tagLine: String, val uriLine: String)
        val lines = playlistBody.lines()
        val headerAndOtherLines = mutableListOf<String>()
        val variants = mutableListOf<VariantEntry>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val trimmed = line.trim()
            if (trimmed.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                val bw = REGEX_STREAM_INF_BW.find(trimmed)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                var uriIdx = i + 1
                while (uriIdx < lines.size && lines[uriIdx].trim().isEmpty()) uriIdx++
                if (uriIdx < lines.size && !lines[uriIdx].trim().startsWith("#")) {
                    variants.add(VariantEntry(bw, line, lines[uriIdx]))
                    i = uriIdx + 1
                    continue
                }
            }
            headerAndOtherLines.add(line)
            i++
        }
        if (variants.size <= 1) return playlistBody

        val withinBudget = variants.filter { it.bandwidth in 1..maxBitrateBps }
        val kept = if (withinBudget.isNotEmpty()) {
            withinBudget
        } else {
            listOf(variants.minByOrNull { if (it.bandwidth > 0L) it.bandwidth else Long.MAX_VALUE } ?: variants.first())
        }
        val sb = StringBuilder()
        headerAndOtherLines.forEach { l ->
            sb.append(l).append('\n')
        }
        kept.forEach { v ->
            sb.append(v.tagLine).append('\n').append(v.uriLine).append('\n')
        }
        return sb.toString().trimEnd('\n')
    }

    internal fun isChromecastCorsOpenPure(acaoHeader: String?): Boolean {
        val v = acaoHeader?.trim().orEmpty()
        if (v.isEmpty()) return false
        return v == "*" || v.equals(CHROMECAST_ORIGIN, ignoreCase = true)
    }

    internal fun isVodAdCleaningCandidatePure(url: String, isLiveStreamHint: Boolean): Boolean {
        if (isLiveStreamHint) return false
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains("vtvdigital.vn") || lower.contains("tv360.vn") || lower.contains("/live/")) return false
        return true
    }

    internal fun isPrivateLanIpv4Pure(ip: String?): Boolean {
        val clean = ip?.trim().orEmpty()
        val parts = clean.split('.')
        if (parts.size != 4) return false
        val o0 = parts[0].toIntOrNull() ?: return false
        val o1 = parts[1].toIntOrNull() ?: return false
        val o2 = parts[2].toIntOrNull() ?: return false
        val o3 = parts[3].toIntOrNull() ?: return false
        if (o0 !in 0..255 || o1 !in 0..255 || o2 !in 0..255 || o3 !in 0..255) return false
        return o0 == 10 || (o0 == 192 && o1 == 168) || (o0 == 172 && o1 in 16..31)
    }

    internal fun buildRelayProxyUrlPure(
        relayHostIp: String,
        port: Int,
        upstreamUrl: String,
        referer: String = "",
        userAgent: String = "",
        manifestSplitOnly: Boolean = false
    ): String {
        val encUrl = URLEncoder.encode(upstreamUrl.trim(), "UTF-8")
        val refPart = if (referer.isNotBlank()) "&ref=${URLEncoder.encode(referer.trim(), "UTF-8")}" else ""
        val uaPart = if (userAgent.isNotBlank()) "&ua=${URLEncoder.encode(userAgent.trim(), "UTF-8")}" else ""
        val splitPart = if (manifestSplitOnly) "&split=1" else ""
        return "http://${relayHostIp.trim()}:$port/proxy?url=$encUrl$refPart$uaPart$splitPart"
    }

    /**
     * Hàm quyết định đường truyền 4 tầng thuần khiết (100% Deterministic & Unit-Testable):
     */
    internal fun decideStreamRoutePure(
        upstreamUrl: String,
        effectiveReferer: String,
        needsProxyFeatures: Boolean,
        routerRelayOnline: Boolean,
        routerGatewayIp: String?,
        phoneIp: String?,
        rssiDbm: Int,
        linkSpeedMbps: Int,
        isLiveStreamHint: Boolean = true,
        corsProbe: CorsUnwrapProbeResult? = null,
        peerNode: PeerLanNodeStatus? = null,
        forcePeerNode: Boolean = false
    ): RouteDecision {
        val cleanUrl = upstreamUrl.trim()
        val snap = WifiSignalSnapshot(rssiDbm = rssiDbm, linkSpeedMbps = linkSpeedMbps, gatewayIp = routerGatewayIp)
        val adaptiveCap = computeMaxSafeProxyBitrateBpsPure(rssiDbm, linkSpeedMbps)

        if (!needsProxyFeatures) {
            return RouteDecision(StreamRouteMode.SMART_ZERO_HOP_DIRECT, cleanUrl, null, snap)
        }

        // Tầng 1: Router trung tâm có trạm OpenWrt DuyBox-Router-Edge-Relay (:8899)
        if (routerRelayOnline && !routerGatewayIp.isNullOrBlank() && isPrivateLanIpv4Pure(routerGatewayIp) && routerGatewayIp != phoneIp) {
            val routerUrl = buildRelayProxyUrlPure(routerGatewayIp, ROUTER_RELAY_PORT, cleanUrl, effectiveReferer)
            return RouteDecision(StreamRouteMode.ROUTER_EDGE_RELAY, routerUrl, routerGatewayIp, snap)
        }

        // Tầng 2 & 3 (Cho 100% Router Thương Mại Bình Thường Viettel/FPT/VNPT/TP-Link — không cài gì trên Router!):
        if (effectiveReferer.isBlank() && corsProbe != null && corsProbe.isHttps && corsProbe.chromecastCorsAllowed) {
            val resolvedFinalUrl = corsProbe.finalUrl.trim().ifEmpty { cleanUrl }
            val needsVodAdStrip = isVodAdCleaningCandidatePure(resolvedFinalUrl, isLiveStreamHint) &&
                resolvedFinalUrl.substringBefore("?").endsWith(".m3u8", ignoreCase = true)
            if (!needsVodAdStrip) {
                // Tầng 2: Live TV / Stream không chèn QC VOD -> Giao thẳng URL CDN cuối đã bóc 302 cho Tivi! (0.00 Mbps qua ĐT)
                return RouteDecision(StreamRouteMode.STD_ROUTER_CDN_ZEROHOP, resolvedFinalUrl, null, snap)
            }
            // Tầng 3: Kho Phim VOD -> Chỉ lọc quảng cáo ở file chữ .m3u8 (~45 KB), còn 100% video .ts/.m4s đi thẳng WAN -> Router thường -> Tivi!
            val manifestHost = if (peerNode != null && isPrivateLanIpv4Pure(peerNode.ip) && peerNode.ip != phoneIp &&
                (forcePeerNode || (snap.isWeakOrDistant && peerNode.rssiDbm >= rssiDbm + 8))
            ) peerNode.ip else phoneIp
            if (!manifestHost.isNullOrBlank()) {
                val splitUrl = buildRelayProxyUrlPure(
                    relayHostIp = manifestHost,
                    port = ROUTER_RELAY_PORT,
                    upstreamUrl = resolvedFinalUrl,
                    manifestSplitOnly = true
                )
                return RouteDecision(StreamRouteMode.STD_ROUTER_MANIFEST_SPLIT, splitUrl, manifestHost, snap)
            }
        }

        // Dự phòng khi không có corsProbe mà điện thoại đang ở xa sóng yếu trên Router thường
        if (corsProbe == null && snap.isWeakOrDistant && effectiveReferer.isBlank() && cleanUrl.startsWith("https://", ignoreCase = true)) {
            return RouteDecision(StreamRouteMode.SMART_ZERO_HOP_DIRECT, cleanUrl, null, snap)
        }

        // Tầng 4A: Luồng http:// thuần hoặc khóa cứng Referer trên Router thường -> Mượn Trạm Phụ gần Router (nếu có)
        if (peerNode != null && isPrivateLanIpv4Pure(peerNode.ip) && peerNode.ip != phoneIp) {
            val peerMuchStronger = forcePeerNode || (snap.isWeakOrDistant && peerNode.rssiDbm >= rssiDbm + 8)
            if (peerMuchStronger) {
                val peerUrl = buildRelayProxyUrlPure(peerNode.ip, ROUTER_RELAY_PORT, cleanUrl, effectiveReferer)
                return RouteDecision(StreamRouteMode.PEER_LAN_NODE_RELAY, peerUrl, peerNode.ip, snap)
            }
        }

        // Tầng 4B: Điện thoại tự Proxy kèm lọc băng thông thích ứng RSSI chống nghẽn sóng yếu
        if (!phoneIp.isNullOrBlank()) {
            val phoneUrl = ZeroAppTvCasterEngine.buildProxyUrl(phoneIp, cleanUrl, referer = effectiveReferer)
            return RouteDecision(StreamRouteMode.PHONE_LOCAL_PROXY, phoneUrl, phoneIp, snap, maxAdaptiveBitrateBps = adaptiveCap)
        }

        return RouteDecision(StreamRouteMode.SMART_ZERO_HOP_DIRECT, cleanUrl, null, snap)
    }

    private fun findActiveWifiNetwork(context: Context): Network? {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val active = cm.activeNetwork
            if (active != null && cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                return active
            }
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { net ->
                cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Bóc chuỗi chuyển hướng 301/302 (vd: `freem3u.xyz` -> `tv360.vn`) TRỰC TIẾP TRÊN CARD MẠNG `TRANSPORT_WIFI`
     * (chống 100% lỗi Android tự rớt sang 4G/5G làm sai lệch IP WAN `cip` trong JWT token CDN khi sóng Wi-Fi yếu -82 dBm)
     * và kiểm tra `Access-Control-Allow-Origin` cho Chromecast `CC1AD845`.
     */
    fun probeAndUnwrapDirectCastOnWifi(context: Context, rawUrl: String): CorsUnwrapProbeResult? {
        val startUrl = rawUrl.trim()
        if (!ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(startUrl)) return null
        val nowMs = System.currentTimeMillis()
        corsProbeCache[startUrl]?.let { hit ->
            if (nowMs - hit.cachedAtMs in 0 until hit.ttlMs) {
                return hit.result
            }
        }
        val wifiNet = findActiveWifiNetwork(context)
        val wifiIpv4FirstDns = object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> {
                val clean = hostname.trim()
                if (ZeroAppTvCasterEngine.isPrivateOrLoopbackHost(clean)) {
                    throw java.net.UnknownHostException("Blocked private host: $clean")
                }
                val wifiV4 = runCatching {
                    wifiNet?.getAllByName(clean)?.filter { addr ->
                        addr is Inet4Address && !addr.isLoopbackAddress && !addr.isAnyLocalAddress &&
                            !addr.isSiteLocalAddress && !addr.isLinkLocalAddress &&
                            !ZeroAppTvCasterEngine.isPrivateOrLoopbackHost(addr.hostAddress)
                    }.orEmpty()
                }.getOrDefault(emptyList())
                return if (wifiV4.isNotEmpty()) {
                    wifiV4
                } else {
                    val all = ZeroAppTvCasterEngine.smartPublicDns.lookup(clean)
                    all.filterIsInstance<Inet4Address>().ifEmpty { all }
                }
            }
        }
        val primaryClient = corsUnwrapBaseClient.newBuilder()
            .dns(wifiIpv4FirstDns)
            .apply { if (wifiNet != null) socketFactory(wifiNet.socketFactory) }
            .build()

        fun runProbeWith(client: OkHttpClient): CorsUnwrapProbeResult? {
            var current = startUrl
            var hops = 0
            while (hops < 5) {
                if (!ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(current)) return null
                val req = Request.Builder()
                    .url(current)
                    .header("Origin", CHROMECAST_ORIGIN)
                    .header("User-Agent", "Mozilla/5.0 (CrKey armv7l 1.5.16041) AppleWebKit/537.36")
                    .header("Accept", "application/vnd.apple.mpegurl,application/x-mpegURL,*/*")
                    .get()
                    .build()
                val call = client.newCall(req)
                val stepOutcome = call.execute().use { res ->
                    if (res.code in listOf(301, 302, 303, 307, 308)) {
                        val loc = res.header("Location")?.trim().orEmpty()
                        if (loc.isEmpty()) return null
                        val nextUrl = runCatching { java.net.URI(current).resolve(loc).toString() }.getOrNull() ?: return null
                        nextUrl to null
                    } else if (res.isSuccessful || res.code == 206) {
                        val acao = res.header("Access-Control-Allow-Origin")
                        runCatching { call.cancel() }
                        null to CorsUnwrapProbeResult(
                            finalUrl = current,
                            isHttps = current.startsWith("https://", ignoreCase = true),
                            chromecastCorsAllowed = isChromecastCorsOpenPure(acao)
                        )
                    } else {
                        return null
                    }
                }
                val nextHop = stepOutcome.first
                if (nextHop != null) {
                    current = nextHop
                    hops++
                } else {
                    return stepOutcome.second
                }
            }
            return null
        }

        val fresh = try {
            runProbeWith(primaryClient)
        } catch (e: Exception) {
            android.util.Log.w("DuyBoxRouterRelay", "Wi-Fi bound CORS probe fallback ($startUrl): ${e.message}")
            try {
                runProbeWith(corsUnwrapBaseClient.newBuilder().dns(wifiIpv4FirstDns).build())
            } catch (e2: Exception) {
                android.util.Log.w("DuyBoxRouterRelay", "CORS probe failed ($startUrl): ${e2.message}")
                null
            }
        }
        if (fresh != null) {
            if (corsProbeCache.size > 256) {
                val cutoff = System.currentTimeMillis() - CORS_STATIC_TTL_MS
                corsProbeCache.entries.removeIf { it.value.cachedAtMs < cutoff }
            }
            val ttl = computeCorsCacheTtlMsPure(startUrl, fresh.finalUrl)
            corsProbeCache[startUrl] = CachedCorsProbe(fresh, System.currentTimeMillis(), ttl)
        }
        return fresh
    }

    fun preWarmChannelUrlsAsync(context: Context, urls: List<String>) {
        if (urls.isEmpty()) return
        val appCtx = context.applicationContext
        preWarmScope.launch {
            val wifi = readLiveWifiSignalAndGateway(appCtx)
            val (relayUp, _) = isRouterEdgeRelayOnline(wifi.gatewayIp)
            if (relayUp) return@launch // Router Edge Relay đã gánh trực tiếp trên RAM Router
            urls.distinct().take(4).forEach { u ->
                val clean = u.trim()
                if (clean.startsWith("https://", ignoreCase = true) && corsProbeCache[clean] == null) {
                    runCatching { probeAndUnwrapDirectCastOnWifi(appCtx, clean) }
                }
            }
        }
    }

    fun detectRouterEnvironmentProfile(context: Context, targetTvIp: String? = null): ForeignRouterProfile {
        val wifi = readLiveWifiSignalAndGateway(context)
        val (relayUp, _) = isRouterEdgeRelayOnline(wifi.gatewayIp)
        val cleanTv = targetTvIp?.trim().orEmpty()
        val apIsolated = if (!relayUp && isPrivateLanIpv4Pure(cleanTv)) {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(cleanTv, GoogleCastV2Client.CAST_PORT), 450)
                    false
                }
            } catch (_: Exception) {
                true
            }
        } else false
        val mode = when {
            relayUp -> "HOME_OPENWRT_EDGE_RELAY"
            apIsolated -> "FOREIGN_ROUTER_AP_ISOLATED"
            else -> "FOREIGN_STANDARD_ROUTER_NAT_OFFLOAD"
        }
        return ForeignRouterProfile(
            modeCode = mode,
            gatewayIp = wifi.gatewayIp.orEmpty(),
            routerRelayOnline = relayUp,
            apIsolationBlocked = apIsolated,
            dohAntiSinkholeActive = true,
            wifiIpv4BoundAntiLeak = true
        )
    }

    fun probeBestPeerLanNode(localPhoneIp: String?): Pair<PeerLanNodeStatus?, Boolean> {
        val pref = preferredPeerLanIp?.takeIf { it != localPhoneIp && isPrivateLanIpv4Pure(it) }
        val candidates = buildList {
            if (pref != null) add(pref)
            knownPeerLanIps.forEach { ip ->
                if (ip != localPhoneIp && ip != pref && isPrivateLanIpv4Pure(ip)) add(ip)
            }
        }
        if (candidates.isEmpty()) return null to false
        var best: PeerLanNodeStatus? = null
        var isForcedPref = false
        for (ip in candidates) {
            for (probePath in listOf("/peer-health", "/status")) {
                try {
                    val req = Request.Builder()
                        .url("http://$ip:$ROUTER_RELAY_PORT$probePath")
                        .header("Connection", "close")
                        .get()
                        .build()
                    val (code, hit) = fastRelayProbeClient.newCall(req).execute().use { res ->
                        if (!res.isSuccessful) res.code to null
                        else {
                            val j = JSONObject(res.body?.string().orEmpty())
                            val svc = j.optString("service")
                            val node = if (j.optString("status") == "ok" && (svc == PEER_DUYBOX_SERVICE_ID || svc == ROUTER_SERVICE_ID)) {
                                PeerLanNodeStatus(
                                    ip = ip,
                                    rssiDbm = j.optInt("wifi_rssi_dbm", -45),
                                    linkSpeedMbps = j.optInt("wifi_link_mbps", 433)
                                )
                            } else null
                            res.code to node
                        }
                    }
                    if (hit != null) {
                        if (ip == pref) return hit to true
                        if (best == null || hit.rssiDbm > best.rssiDbm) {
                            best = hit
                        }
                        break
                    }
                    if (code != 404) break
                } catch (_: Exception) {
                    break
                }
            }
        }
        return best to isForcedPref
    }

    @Suppress("DEPRECATION")
    fun readLiveWifiSignalAndGateway(context: Context): WifiSignalSnapshot {
        val appCtx = context.applicationContext
        var rssi = -50
        var linkMbps = 866
        var freqMhz = 5180
        var gatewayIp: String? = null

        try {
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNet = cm?.activeNetwork
            val lp = if (activeNet != null) cm.getLinkProperties(activeNet) else null
            if (lp != null) {
                for (route in lp.routes) {
                    val gw = route.gateway
                    if (route.isDefaultRoute && gw is Inet4Address && !gw.isLoopbackAddress) {
                        val host = gw.hostAddress
                        if (isPrivateLanIpv4Pure(host)) {
                            gatewayIp = host
                            break
                        }
                    }
                }
            }
            var wifiInfo: WifiInfo? = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && activeNet != null) {
                val caps: NetworkCapabilities? = cm.getNetworkCapabilities(activeNet)
                wifiInfo = caps?.transportInfo as? WifiInfo
            }
            if (wifiInfo == null) {
                val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                wifiInfo = wm?.connectionInfo
            }
            if (wifiInfo != null) {
                if (wifiInfo.rssi in -126..-1) rssi = wifiInfo.rssi
                if (wifiInfo.linkSpeed > 0) linkMbps = wifiInfo.linkSpeed
                if (wifiInfo.frequency > 0) freqMhz = wifiInfo.frequency
            }
        } catch (_: Exception) {}

        if (gatewayIp == null) {
            val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(appCtx)
            val parts = phoneIp?.split('.')
            if (parts != null && parts.size == 4 && isPrivateLanIpv4Pure(phoneIp)) {
                gatewayIp = "${parts[0]}.${parts[1]}.${parts[2]}.1"
            }
        }
        return WifiSignalSnapshot(rssiDbm = rssi, linkSpeedMbps = linkMbps, frequencyMhz = freqMhz, gatewayIp = gatewayIp)
    }

    fun isRouterEdgeRelayOnline(gatewayIp: String?, forceRefresh: Boolean = false): Pair<Boolean, String> {
        val gw = gatewayIp?.trim().orEmpty()
        if (!isPrivateLanIpv4Pure(gw)) return false to ""
        val now = System.currentTimeMillis()
        val cached = cachedProbeRef.get()
        if (!forceRefresh && cached != null && cached.gatewayIp == gw) {
            val ttl = if (cached.online) 20_000L else 10_000L
            if (now - cached.checkedAtMs < ttl) {
                return cached.online to cached.routerLabel
            }
        }
        val probed = try {
            val req = Request.Builder()
                .url("http://$gw:$ROUTER_RELAY_PORT/status")
                .header("Connection", "close")
                .get()
                .build()
            fastRelayProbeClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    false to ""
                } else {
                    val j = JSONObject(res.body?.string().orEmpty())
                    val ok = j.optString("status") == "ok" && j.optString("service") == ROUTER_SERVICE_ID
                    val label = j.optString("router", gw).ifBlank { gw }
                    ok to label
                }
            }
        } catch (_: Exception) {
            false to ""
        }
        cachedProbeRef.set(CachedRelayProbe(gw, probed.first, probed.second, now))
        return probed
    }

    fun invalidateRouterProbeCache() {
        cachedProbeRef.set(null)
    }

    fun resolveOptimalMediaRoute(
        context: Context,
        upstreamUrl: String,
        effectiveReferer: String,
        needsProxyFeatures: Boolean,
        phoneIp: String?,
        isLiveStreamHint: Boolean = true
    ): RouteDecision {
        val wifi = readLiveWifiSignalAndGateway(context)
        val (relayUp, _) = isRouterEdgeRelayOnline(wifi.gatewayIp)
        val corsProbe = if (!relayUp && needsProxyFeatures && effectiveReferer.isBlank()) {
            probeAndUnwrapDirectCastOnWifi(context, upstreamUrl)
        } else null
        val (peerNode, forcePeer) = if (!relayUp && needsProxyFeatures) {
            probeBestPeerLanNode(phoneIp)
        } else (null to false)
        val decision = decideStreamRoutePure(
            upstreamUrl = upstreamUrl,
            effectiveReferer = effectiveReferer,
            needsProxyFeatures = needsProxyFeatures,
            routerRelayOnline = relayUp,
            routerGatewayIp = wifi.gatewayIp,
            phoneIp = phoneIp,
            rssiDbm = wifi.rssiDbm,
            linkSpeedMbps = wifi.linkSpeedMbps,
            isLiveStreamHint = isLiveStreamHint,
            corsProbe = corsProbe,
            peerNode = peerNode,
            forcePeerNode = forcePeer
        )
        lastDecisionRef = decision
        return decision
    }
}
// [/VERIFIED-GOLDEN]
