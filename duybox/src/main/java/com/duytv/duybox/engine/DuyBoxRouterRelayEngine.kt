package com.duytv.duybox.engine

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * DuyBoxRouterRelayEngine (v5.8.0 — Karpathy Surgical & Anti-Bloat):
 * Kiến trúc truyền dẫn 3 tầng "Điện thoại -> Router -> Tivi" chống nghẽn & yếu sóng khi điện thoại ở xa:
 * 1) Tầng 1 — ROUTER_EDGE_RELAY (`http://<router_gateway>:8899/proxy`):
 *    - Tự động dò trạm `DuyBox-Router-Edge-Relay` chạy ngay trên Router trung tâm (vd: `DOANDUY-AX6600 192.168.1.1:8899`).
 *    - Điện thoại (dù cầm đi xa 3 tầng lầu, sóng yếu -82 dBm 1 vạch!) chỉ gửi gói lệnh điều khiển ~200 Bytes;
 *      Router gánh 100% tải WAN, lọc quảng cáo, bơm Referer, Cache RAM dùng chung cho 3-16 Tivi (0.00 Mbps video qua ĐT!).
 * 2) Tầng 2 — SMART_ZERO_HOP_DIRECT (Tự động trên MỌI Router phổ thông không cài đặt gì):
 *    - Liên tục đo cường độ sóng Wi-Fi của điện thoại (`rssiDbm` & `linkSpeedMbps`).
 *    - Khi điện thoại đi xa Router (`RSSI <= -68 dBm` hoặc `LinkSpeed <= 110 Mbps`), tự động ngắt vòng lặp Double-Hop
 *      qua điện thoại đối với các luồng HTTPS chuẩn để Router truyền thẳng về Tivi (`WAN -> Router -> Tivi`).
 * 3) Tầng 3 — PHONE_LOCAL_PROXY (`http://<phone_ip>:8899/proxy`):
 *    - Dự phòng khi dùng Router thường ở gần sóng khỏe hoặc với luồng bắt buộc cần bơm Referer/lọc quảng cáo cục bộ.
 */
// [VERIFIED-GOLDEN: smart-router-edge-relay-and-rssi-zerohop-engine | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
object DuyBoxRouterRelayEngine {

    const val ROUTER_RELAY_PORT = 8899
    const val ROUTER_SERVICE_ID = "DuyBox-Router-Edge-Relay"
    const val WEAK_WIFI_RSSI_THRESHOLD_DBM = -68
    const val WEAK_WIFI_LINKSPEED_THRESHOLD_MBPS = 110

    enum class StreamRouteMode(val code: String, val badgeVi: String) {
        ROUTER_EDGE_RELAY("ROUTER_EDGE_RELAY", "🛜 Router Edge Relay (0 Mbps qua ĐT)"),
        SMART_ZERO_HOP_DIRECT("ZERO_HOP_DIRECT", "📡 Zero-Hop Router ➔ Tivi"),
        PHONE_LOCAL_PROXY("PHONE_LOCAL_PROXY", "📱 Phone Proxy :8899")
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

    data class RouteDecision(
        val mode: StreamRouteMode,
        val effectiveMediaUrl: String,
        val relayHostIp: String?,
        val wifiSnapshot: WifiSignalSnapshot
    )

    private data class CachedRelayProbe(
        val gatewayIp: String,
        val online: Boolean,
        val routerLabel: String,
        val checkedAtMs: Long
    )

    private val fastRelayProbeClient = OkHttpClient.Builder()
        .connectTimeout(550, TimeUnit.MILLISECONDS)
        .readTimeout(700, TimeUnit.MILLISECONDS)
        .callTimeout(1100, TimeUnit.MILLISECONDS)
        .build()

    private val cachedProbeRef = AtomicReference<CachedRelayProbe?>(null)
    @Volatile private var lastDecisionRef: RouteDecision? = null

    fun latestRouteDecision(): RouteDecision? = lastDecisionRef

    internal fun isWeakOrDistantWifiPure(rssiDbm: Int, linkSpeedMbps: Int): Boolean {
        val rssiWeak = rssiDbm in -126..WEAK_WIFI_RSSI_THRESHOLD_DBM
        val linkWeak = linkSpeedMbps in 1..WEAK_WIFI_LINKSPEED_THRESHOLD_MBPS
        return rssiWeak || linkWeak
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
        userAgent: String = ""
    ): String {
        val encUrl = URLEncoder.encode(upstreamUrl.trim(), "UTF-8")
        val refPart = if (referer.isNotBlank()) "&ref=${URLEncoder.encode(referer.trim(), "UTF-8")}" else ""
        val uaPart = if (userAgent.isNotBlank()) "&ua=${URLEncoder.encode(userAgent.trim(), "UTF-8")}" else ""
        return "http://${relayHostIp.trim()}:$port/proxy?url=$encUrl$refPart$uaPart"
    }

    /**
     * Hàm quyết định đường truyền thuần khiết (Deterministic & Unit-Testable):
     * 1. Nếu Router trung tâm có trạm `DuyBox-Router-Edge-Relay` (:8899) -> giao 100% việc tải & phát luồng cho Router!
     * 2. Nếu Router thường (không có Relay) VÀ điện thoại ở xa sóng yếu (`RSSI <= -68 dBm` hoặc `Link <= 110 Mbps`):
     *    tự chuyển các luồng HTTPS không khóa Referer sang `SMART_ZERO_HOP_DIRECT` (`WAN -> Router -> Tivi`).
     * 3. Ngược lại -> dùng `PHONE_LOCAL_PROXY` (`http://<phoneIp>:8899/proxy`).
     */
    internal fun decideStreamRoutePure(
        upstreamUrl: String,
        effectiveReferer: String,
        needsProxyFeatures: Boolean,
        routerRelayOnline: Boolean,
        routerGatewayIp: String?,
        phoneIp: String?,
        rssiDbm: Int,
        linkSpeedMbps: Int
    ): RouteDecision {
        val cleanUrl = upstreamUrl.trim()
        val snap = WifiSignalSnapshot(rssiDbm = rssiDbm, linkSpeedMbps = linkSpeedMbps, gatewayIp = routerGatewayIp)

        if (!needsProxyFeatures) {
            return RouteDecision(StreamRouteMode.SMART_ZERO_HOP_DIRECT, cleanUrl, null, snap)
        }

        if (routerRelayOnline && !routerGatewayIp.isNullOrBlank() && isPrivateLanIpv4Pure(routerGatewayIp) && routerGatewayIp != phoneIp) {
            val routerUrl = buildRelayProxyUrlPure(routerGatewayIp, ROUTER_RELAY_PORT, cleanUrl, effectiveReferer)
            return RouteDecision(StreamRouteMode.ROUTER_EDGE_RELAY, routerUrl, routerGatewayIp, snap)
        }

        val canDirectBypassOnWeakWifi = snap.isWeakOrDistant &&
            effectiveReferer.isBlank() &&
            cleanUrl.startsWith("https://", ignoreCase = true)

        if (canDirectBypassOnWeakWifi) {
            return RouteDecision(StreamRouteMode.SMART_ZERO_HOP_DIRECT, cleanUrl, null, snap)
        }

        if (!phoneIp.isNullOrBlank()) {
            val phoneUrl = ZeroAppTvCasterEngine.buildProxyUrl(phoneIp, cleanUrl, referer = effectiveReferer)
            return RouteDecision(StreamRouteMode.PHONE_LOCAL_PROXY, phoneUrl, phoneIp, snap)
        }

        return RouteDecision(StreamRouteMode.SMART_ZERO_HOP_DIRECT, cleanUrl, null, snap)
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
            val ttl = if (cached.online) 20_000L else 12_000L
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
        phoneIp: String?
    ): RouteDecision {
        val snap = readLiveWifiSignalAndGateway(context)
        val (relayOnline, _) = if (needsProxyFeatures && snap.gatewayIp != phoneIp) {
            isRouterEdgeRelayOnline(snap.gatewayIp)
        } else {
            false to ""
        }
        val decision = decideStreamRoutePure(
            upstreamUrl = upstreamUrl,
            effectiveReferer = effectiveReferer,
            needsProxyFeatures = needsProxyFeatures,
            routerRelayOnline = relayOnline,
            routerGatewayIp = snap.gatewayIp,
            phoneIp = phoneIp,
            rssiDbm = snap.rssiDbm,
            linkSpeedMbps = snap.linkSpeedMbps
        )
        lastDecisionRef = decision
        return decision
    }
}
// [/VERIFIED-GOLDEN]
