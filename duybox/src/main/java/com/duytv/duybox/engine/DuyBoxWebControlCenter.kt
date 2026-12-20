package com.duytv.duybox.engine

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

// [VERIFIED-GOLDEN: multi-tv-cinema-glass-web-control-center-and-lan-csrf | 2026-12-20 | DO NOT MODIFY UNLESS TARGETED]
/**
 * DuyBoxWebControlCenter (v6.5.0):
 * - Trung Tâm Điều Khiển Đa Tivi Bằng Trình Duyệt Web (`http://<IP-Điện-Thoại>:8899/web` & `/remote`)
 *   hoạt động tức thì trên mọi iPhone, iPad, Android, Laptop/PC trong cùng mạng Wi-Fi mà 0 cần cài đặt ứng dụng!
 * - Xác thực LAN nhiều lớp (Multi-Layer Authenticated LAN Security):
 *   1) Mã PIN 6 số hiển thị trực tiếp trên điện thoại DuyBox + Khóa truy cập 1-chạm 128-bit (`?k=<accessKey>` tự xóa khỏi URL bar).
 *   2) Đổi mã PIN/Key qua `POST /web/auth` (giới hạn chống dò mã: tối đa 5 lần sai/60s mỗi IP -> HTTP 429) để nhận
 *      phiên `Set-Cookie: duybox_sid=<128-bit>; HttpOnly; SameSite=Strict; Path=/` kèm token chống CSRF `X-DuyBox-Token` (so khớp hằng thời gian `MessageDigest.isEqual`).
 *   3) Khóa chặt Same-Origin (`Origin`/`Referer` host:port bắt buộc trùng khớp `Host`) và tắt hoàn toàn `Access-Control-Allow-Origin: *` trên các endpoint điều khiển.
 *   4) Đồng nhất bộ lọc `/24` cùng lớp mạng trên danh sách Tivi hiển thị lẫn lệnh tắt toàn bộ Tivi.
 */
object DuyBoxWebControlCenter {
    private const val AUTH_PREFS = "duybox_web_ctrl_auth"
    private const val KEY_ACCESS_TOKEN = "web_access_key_128"
    private const val KEY_PAIRING_PIN = "web_pairing_pin6"
    private const val KEY_SAVED_HUB_PHONES = "hub_manual_phone_ips"
    private const val SESSION_TTL_MS = 24L * 3600L * 1000L
    private const val RATE_LIMIT_WINDOW_MS = 60_000L
    private const val MAX_FAILED_AUTH_PER_WINDOW = 5
    private const val HUB_PHONES_CACHE_TTL_MS = 6_000L
    private val ALLOWED_PEER_PROXY_PATHS = setOf(
        "/peer-health",
        "/status",
        "/tv/rooms.json",
        "/tvbox-screen.jpg",
        "/tv/action"
    )
    private val hubProbeClient = okhttp3.OkHttpClient.Builder()
        .connectTimeout(300, java.util.concurrent.TimeUnit.MILLISECONDS)
        .readTimeout(550, java.util.concurrent.TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    @Volatile private var cachedHubPhonesJson: String = ""
    @Volatile private var cachedHubPhonesAtMs: Long = 0L

    data class WebAuthSession(
        val sid: String,
        val csrfToken: String,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    internal data class AuthAttemptWindow(val count: Int, val windowStartMs: Long)

    private val rng = SecureRandom()
    @Volatile var castMediaToken: String = randomHex128()
    private const val KEY_CAST_MEDIA_TOKEN = "cast_media_token_128"

    fun getOrCreateCastMediaToken(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val existing = sp.getString(KEY_CAST_MEDIA_TOKEN, "").orEmpty().trim()
        if (existing.length >= 32) {
            castMediaToken = existing
            return existing
        }
        val fresh = randomHex128()
        sp.edit().putString(KEY_CAST_MEDIA_TOKEN, fresh).apply()
        castMediaToken = fresh
        return fresh
    }
    private val sessionsLock = Any()
    private val sessionsLru = object : LinkedHashMap<String, WebAuthSession>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WebAuthSession>?): Boolean = size > 32
    }
    private val failedAttemptsByIp = ConcurrentHashMap<String, AuthAttemptWindow>()

    private fun randomHex128(): String {
        val bytes = ByteArray(16)
        rng.nextBytes(bytes)
        val sb = StringBuilder(32)
        for (b in bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    internal fun constantTimeEqualsPure(a: String?, b: String?): Boolean {
        if (a.isNullOrEmpty() || b.isNullOrEmpty()) return false
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    fun getOrCreateWebAccessKey(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val existing = sp.getString(KEY_ACCESS_TOKEN, "").orEmpty().trim()
        if (existing.length >= 32) return existing
        val fresh = randomHex128()
        sp.edit().putString(KEY_ACCESS_TOKEN, fresh).apply()
        return fresh
    }

    const val DEFAULT_WEB_PIN = "090386"

    fun getOrCreateWebPairingPin(context: Context): String {
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val existing = sp.getString(KEY_PAIRING_PIN, "").orEmpty().trim()
        if (existing.length == 6 && existing.all { it.isDigit() }) return existing
        sp.edit().putString(KEY_PAIRING_PIN, DEFAULT_WEB_PIN).apply()
        return DEFAULT_WEB_PIN
    }

    fun setWebPairingPin(context: Context, newPin: String): Boolean {
        val clean = newPin.trim()
        if (clean.length != 6 || !clean.all { it.isDigit() }) return false
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        sp.edit().putString(KEY_PAIRING_PIN, clean).apply()
        return true
    }

    internal fun extractCookieValuePure(cookieHeader: String?, cookieName: String): String? {
        if (cookieHeader.isNullOrBlank() || cookieName.isBlank()) return null
        for (part in cookieHeader.split(";")) {
            val idx = part.indexOf('=')
            if (idx <= 0) continue
            val k = part.substring(0, idx).trim()
            if (k == cookieName) {
                return part.substring(idx + 1).trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    fun createAuthenticatedSession(): WebAuthSession {
        val s = WebAuthSession(sid = randomHex128(), csrfToken = randomHex128())
        synchronized(sessionsLock) {
            sessionsLru[s.sid] = s
        }
        return s
    }

    fun resolveValidSessionFromCookie(cookieHeader: String?): WebAuthSession? {
        val sid = extractCookieValuePure(cookieHeader, "duybox_sid") ?: return null
        val now = System.currentTimeMillis()
        return synchronized(sessionsLock) {
            val s = sessionsLru[sid] ?: return@synchronized null
            if (now - s.createdAtMs > SESSION_TTL_MS) {
                sessionsLru.remove(sid)
                null
            } else {
                s
            }
        }
    }

    internal fun verifySecretWithAtomicRateLimitPure(
        attemptsMap: ConcurrentHashMap<String, AuthAttemptWindow>,
        remoteIp: String,
        submittedSecret: String,
        validPin: String,
        validKey: String,
        nowMs: Long = System.currentTimeMillis(),
        comparisonCounter: java.util.concurrent.atomic.AtomicInteger? = null
    ): Int {
        val cleanIp = remoteIp.trim().ifEmpty { "unknown" }
        val slot = attemptsMap.compute(cleanIp) { _, old ->
            if (old == null || nowMs - old.windowStartMs >= RATE_LIMIT_WINDOW_MS) {
                AuthAttemptWindow(count = 1, windowStartMs = nowMs)
            } else {
                AuthAttemptWindow(count = old.count + 1, windowStartMs = old.windowStartMs)
            }
        }!!
        if (slot.count > MAX_FAILED_AUTH_PER_WINDOW) {
            return 429
        }
        comparisonCounter?.incrementAndGet()
        val cand = submittedSecret.trim()
        val matched = constantTimeEqualsPure(cand, validKey) || constantTimeEqualsPure(cand, validPin)
        if (matched) {
            attemptsMap.computeIfPresent(cleanIp) { _, cur ->
                if (cur.windowStartMs == slot.windowStartMs && cur.count <= MAX_FAILED_AUTH_PER_WINDOW) null else cur
            }
            return 200
        }
        return 401
    }

    fun verifyPinOrKeyAndIssueSession(
        context: Context,
        remoteIp: String,
        submittedPinOrKey: String
    ): Pair<Int, WebAuthSession?> {
        val validKey = getOrCreateWebAccessKey(context)
        val validPin = getOrCreateWebPairingPin(context)
        val code = verifySecretWithAtomicRateLimitPure(
            attemptsMap = failedAttemptsByIp,
            remoteIp = remoteIp,
            submittedSecret = submittedPinOrKey,
            validPin = validPin,
            validKey = validKey
        )
        return if (code == 200) (200 to createAuthenticatedSession()) else (code to null)
    }

    /**
     * Kiểm tra Same-Origin nghiêm ngặt theo đầy đủ 3 thành phần `(scheme == "http", host, port)`:
     * - Bắt buộc có `Host` thuộc dải LAN/loopback hợp lệ (fail-closed khi thiếu `Host`).
     * - Mọi `Origin`/`Referer` xuất hiện đều phải có `scheme == "http"`, `host == expectedHost` VÀ `port == expectedPort`
     *   (chặn tuyệt đối cả trang web khác IP lẫn tiến trình chạy khác cổng trên cùng IP điện thoại!).
     */
    internal fun isSameHostLanOriginOrRefererPure(
        originHeader: String?,
        refererHeader: String?,
        hostHeader: String?
    ): Boolean {
        val expectedRaw = hostHeader?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (expectedRaw.isEmpty()) return false
        val colonIdx = expectedRaw.indexOf(':')
        val expectedHost = if (colonIdx >= 0) expectedRaw.substring(0, colonIdx).trim() else expectedRaw
        val expectedPort = if (colonIdx >= 0) {
            expectedRaw.substring(colonIdx + 1).trim().toIntOrNull() ?: return false
        } else {
            80
        }
        if (expectedHost.isEmpty() || expectedPort !in 1..65535 || !ZeroAppTvCasterEngine.isPrivateOrLoopbackHost(expectedHost)) {
            return false
        }
        val candidates = buildList {
            originHeader?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
            refererHeader?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
        }
        if (candidates.isEmpty()) return true
        for (candidate in candidates) {
            if (candidate.equals("null", ignoreCase = true)) return false
            val ok = try {
                val u = URI(candidate)
                val schemeOk = u.scheme?.equals("http", ignoreCase = true) == true
                val candHost = u.host?.trim()?.lowercase(Locale.ROOT).orEmpty()
                val candPort = if (u.port > 0) u.port else 80
                schemeOk &&
                    candHost.isNotEmpty() &&
                    ZeroAppTvCasterEngine.isPrivateOrLoopbackHost(candHost) &&
                    candHost == expectedHost &&
                    candPort == expectedPort
            } catch (_: Exception) {
                false
            }
            if (!ok) return false
        }
        return true
    }

    internal fun isAllowedLanOriginOrRefererPure(originHeader: String?, refererHeader: String?): Boolean {
        val candidate = originHeader?.trim()?.takeIf { it.isNotEmpty() }
            ?: refererHeader?.trim()?.takeIf { it.isNotEmpty() }
            ?: return true
        if (candidate.equals("null", ignoreCase = true)) return false
        return try {
            val u = URI(candidate)
            val schemeOk = u.scheme?.equals("http", ignoreCase = true) == true
            val candHost = u.host?.trim()?.lowercase(Locale.ROOT).orEmpty()
            schemeOk && candHost.isNotEmpty() && ZeroAppTvCasterEngine.isPrivateOrLoopbackHost(candHost)
        } catch (_: Exception) {
            false
        }
    }

    internal fun isAuthorizedActionRequestPure(
        xDuyBoxClient: String?,
        originHeader: String?,
        refererHeader: String?,
        hostHeader: String?,
        submittedCsrfToken: String?,
        sessionCsrfToken: String?,
        payloadType: String,
        submittedMeshToken: String?,
        configuredMeshSecret: String?
    ): Boolean {
        if (xDuyBoxClient != "tv-os") return false
        if (!isSameHostLanOriginOrRefererPure(originHeader, refererHeader, hostHeader)) return false
        if (!sessionCsrfToken.isNullOrEmpty() && constantTimeEqualsPure(submittedCsrfToken, sessionCsrfToken)) {
            return true
        }
        // Nhánh duy nhất không dùng cookie trình duyệt: gói tin Mesh phần cứng giữa 2 điện thoại đã ghép khóa bí mật chung
        val noBrowserHeaders = originHeader.isNullOrBlank() && refererHeader.isNullOrBlank()
        if (noBrowserHeaders &&
            payloadType == "mesh_bt_event" &&
            !configuredMeshSecret.isNullOrBlank() &&
            constantTimeEqualsPure(submittedMeshToken, configuredMeshSecret)
        ) {
            return true
        }
        return false
    }

    internal fun escapeHtmlAttrPure(raw: String): String = buildString(raw.length + 8) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    internal fun isSameIpv4Subnet24Pure(phoneIp: String?, candidateIp: String): Boolean {
        val p = phoneIp?.trim().orEmpty().split(".")
        val c = candidateIp.trim().split(".")
        if (p.size != 4 || c.size != 4) return false
        return p[0] == c[0] && p[1] == c[1] && p[2] == c[2]
    }

    internal fun isAllowedPeerHubTargetPure(localPhoneIp: String?, candidateIp: String?): Boolean {
        val local = localPhoneIp?.trim().orEmpty()
        val cand = candidateIp?.trim().orEmpty()
        if (local.isEmpty() || cand.isEmpty()) return false
        if (cand == local || cand.startsWith("127.") || cand.startsWith("169.254.") || cand.startsWith("0.")) return false
        if (!DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(cand)) return false
        return isSameIpv4Subnet24Pure(local, cand)
    }

    internal fun isAllowedPeerProxyPathPure(subPathWithQuery: String?): Boolean {
        val pathOnly = subPathWithQuery?.trim().orEmpty().substringBefore("?").substringBefore("#")
        return pathOnly in ALLOWED_PEER_PROXY_PATHS
    }

    fun getSavedHubPhoneIps(context: Context): List<String> {
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_SAVED_HUB_PHONES, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return raw.split(",").map { it.trim() }.filter { DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(it) }.distinct()
    }

    fun addSavedHubPhoneIp(context: Context, candidateIp: String): Boolean {
        val localIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)
        val clean = candidateIp.trim()
        if (!isAllowedPeerHubTargetPure(localIp, clean)) return false
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val next = (getSavedHubPhoneIps(context) + clean).distinct().take(16)
        sp.edit().putString(KEY_SAVED_HUB_PHONES, next.joinToString(",")).apply()
        cachedHubPhonesAtMs = 0L
        return true
    }

    fun removeSavedHubPhoneIp(context: Context, candidateIp: String): Boolean {
        val clean = candidateIp.trim()
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val next = getSavedHubPhoneIps(context).filterNot { it == clean }
        sp.edit().putString(KEY_SAVED_HUB_PHONES, next.joinToString(",")).apply()
        cachedHubPhonesAtMs = 0L
        return true
    }

    private fun readActiveArpLanIps(localPhoneIp: String): List<String> {
        return runCatching {
            val f = java.io.File("/proc/net/arp")
            if (!f.exists() || !f.canRead()) return@runCatching emptyList()
            val out = ArrayList<String>(16)
            f.forEachLine { line ->
                val parts = line.trim().split(Regex("\\s+"))
                if (parts.size >= 4 && parts[2] == "0x2") {
                    val ip = parts[0]
                    if (isAllowedPeerHubTargetPure(localPhoneIp, ip)) out.add(ip)
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    suspend fun buildHubPhonesDiscoveryJson(context: Context, forceRefresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedHubPhonesJson.isNotEmpty() && now - cachedHubPhonesAtMs < HUB_PHONES_CACHE_TTL_MS) {
            return cachedHubPhonesJson
        }
        val localIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context).orEmpty()
        val phySelf = DuyBoxWifiTurboEngine.readLivePhySnapshot(context)
        val arr = JSONArray()
        arr.put(
            JSONObject()
                .put("ip", localIp.ifEmpty { "127.0.0.1" })
                .put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                .put("online", true)
                .put("is_self", true)
                .put("wifi_link_mbps", phySelf.linkSpeedMbps)
                .put("wifi_rssi_dbm", phySelf.rssiDbm)
        )
        if (localIp.isNotEmpty()) {
            val candidates = linkedSetOf<String>()
            getSavedHubPhoneIps(context).forEach { if (isAllowedPeerHubTargetPure(localIp, it)) candidates.add(it) }
            DuyBoxRouterRelayEngine.getRegisteredPeerLanIps().forEach { if (isAllowedPeerHubTargetPure(localIp, it)) candidates.add(it) }
            DuyBoxPhoneMeshEngine.getKnownSatellites().keys.forEach { if (isAllowedPeerHubTargetPure(localIp, it)) candidates.add(it) }
            readActiveArpLanIps(localIp).take(24).forEach { candidates.add(it) }

            // Android 10+ SELinux blocks untrusted_app from reading /proc/net/arp; fall back to fast non-root TCP :8899 sweep on /24
            if (candidates.isEmpty() || forceRefresh) {
                val prefix = localIp.substringBeforeLast(".")
                val sweepPool = java.util.concurrent.Executors.newFixedThreadPool(24)
                val openIps = java.util.Collections.synchronizedList(ArrayList<String>(8))
                try {
                    val sweepTasks = (1..254).mapNotNull { host ->
                        val ip = "$prefix.$host"
                        if (!isAllowedPeerHubTargetPure(localIp, ip) || ip in candidates) return@mapNotNull null
                        sweepPool.submit {
                            runCatching {
                                java.net.Socket().use { sock ->
                                    sock.connect(java.net.InetSocketAddress(ip, ZeroAppTvCasterEngine.PROXY_PORT), 140)
                                    openIps.add(ip)
                                }
                            }
                        }
                    }
                    for (t in sweepTasks) {
                        runCatching { t.get(2200, java.util.concurrent.TimeUnit.MILLISECONDS) }
                    }
                } finally {
                    sweepPool.shutdownNow()
                }
                openIps.take(16).forEach { candidates.add(it) }
            }

            if (candidates.isNotEmpty()) {
                val pool = java.util.concurrent.Executors.newFixedThreadPool(minOf(8, maxOf(1, candidates.size)))
                try {
                    val futures = candidates.map { ip ->
                        pool.submit<JSONObject?> {
                            runCatching {
                                val req = okhttp3.Request.Builder()
                                    .url("http://$ip:${ZeroAppTvCasterEngine.PROXY_PORT}/peer-health")
                                    .header("Connection", "close")
                                    .get()
                                    .build()
                                hubProbeClient.newCall(req).execute().use { res ->
                                    if (!res.isSuccessful) return@use null
                                    val j = JSONObject(res.body?.string().orEmpty())
                                    if (j.optString("status") != "ok" || j.optString("service") != "DuyBox-ZeroApp-Proxy") {
                                        return@use null
                                    }
                                    JSONObject()
                                        .put("ip", ip)
                                        .put("model", j.optString("model", "DuyBox Phone").ifBlank { "DuyBox Phone" })
                                        .put("online", true)
                                        .put("is_self", false)
                                        .put("wifi_link_mbps", j.optInt("wifi_link_mbps", 0))
                                        .put("wifi_rssi_dbm", j.optInt("wifi_rssi_dbm", -127))
                                }
                            }.getOrNull()
                        }
                    }
                    for (f in futures) {
                        runCatching { f.get(900, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrNull()?.let { arr.put(it) }
                    }
                } finally {
                    pool.shutdownNow()
                }
            }
        }
        val payload = JSONObject()
            .put("ok", true)
            .put("hub_ip", localIp.ifEmpty { "127.0.0.1" })
            .put("phones", arr)
            .toString()
        cachedHubPhonesJson = payload
        cachedHubPhonesAtMs = now
        return payload
    }

    suspend fun buildRoomsDiscoveryJson(context: Context): String {
        val activeIp = WirelessTvCastEngine.getActiveTargetIp(context)
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)
        if (phoneIp.isNullOrBlank()) {
            return JSONObject()
                .put("ok", true)
                .put("active_target_ip", activeIp)
                .put("rooms", JSONArray())
                .toString()
        }
        val peerPhones = DuyBoxRouterRelayEngine.getRegisteredPeerLanIps().toSet()
        val quickList = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
        val lockedByIp = BluetoothRemoteEngine.lockedRoomsFlow.value.associateBy { it.tvIp }
        val arr = JSONArray()
        val seen = HashSet<String>()

        for (q in quickList) {
            if (q.ip == WirelessTvCastEngine.LOCAL_HOST_IP || q.ip == phoneIp) continue
            if (!isSameIpv4Subnet24Pure(phoneIp, q.ip)) continue
            if (q.ip in peerPhones && !q.reachable) continue
            if (!seen.add(q.ip)) continue
            val alias = BluetoothRemoteEngine.getCustomTvAlias(q.ip).trim()
            val base = WirelessTvCastEngine.friendlyTvName(q.ip, q.friendlyName)
            val label = if (alias.isNotEmpty() && !alias.equals(base, ignoreCase = true)) "$alias · $base" else base
            val ws = ZeroAppTvCasterEngine.currentZeroAppStateForTv(q.ip)
            val nowMedia = q.nowPlayingTitle.ifBlank { ws.title.takeIf { !it.contains("Zero-App Receiver") }.orEmpty() }
            arr.put(
                JSONObject()
                    .put("ip", q.ip)
                    .put("name", base)
                    .put("alias", alias)
                    .put("label", label)
                    .put("reachable", q.reachable)
                    .put("duytv_online", q.duyTvOnline)
                    .put("is_active", q.ip == activeIp)
                    .put("dashboard_projected", DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(q.ip))
                    .put("remote_name", lockedByIp[q.ip]?.lockedRemoteName.orEmpty())
                    .put("now_playing", nowMedia)
            )
        }
        for ((ip, room) in lockedByIp) {
            if (ip == WirelessTvCastEngine.LOCAL_HOST_IP || ip == phoneIp) continue
            if (!isSameIpv4Subnet24Pure(phoneIp, ip)) continue
            if (!seen.add(ip)) continue
            val alias = BluetoothRemoteEngine.getCustomTvAlias(ip).trim()
            val base = WirelessTvCastEngine.friendlyTvName(ip, room.tvName)
            val label = if (alias.isNotEmpty() && !alias.equals(base, ignoreCase = true)) "$alias · $base" else base
            val ws = ZeroAppTvCasterEngine.currentZeroAppStateForTv(ip)
            arr.put(
                JSONObject()
                    .put("ip", ip)
                    .put("name", base)
                    .put("alias", alias)
                    .put("label", label)
                    .put("reachable", false)
                    .put("duytv_online", false)
                    .put("is_active", ip == activeIp)
                    .put("dashboard_projected", DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(ip))
                    .put("remote_name", room.lockedRemoteName)
                    .put("now_playing", ws.title)
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("active_target_ip", activeIp)
            .put("rooms", arr)
            .toString()
    }

    fun buildPinAuthGateHtml(context: Context, redirectPath: String = "/web"): String {
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) ?: "127.0.0.1"
        val safeModel = escapeHtmlAttrPure("${Build.MANUFACTURER} ${Build.MODEL}".trim())
        val safeHost = escapeHtmlAttrPure("$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}")
        val safeNext = escapeHtmlAttrPure(redirectPath.takeIf { it.startsWith("/") && !it.startsWith("//") } ?: "/web")
        return """
<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>Xác Thực LAN · DuyBox Ultra Web TV</title>
<style>
*{box-sizing:border-box;margin:0;padding:0;font-family:system-ui,-apple-system,sans-serif}
body{min-height:100vh;background:radial-gradient(circle at 20% 0%,#0f2342 0%,#050913 65%);color:#f8fafc;display:flex;align-items:center;justify-content:center;padding:18px}
.box{width:100%;max-width:410px;background:rgba(13,20,36,.92);border:1.5px solid rgba(0,240,255,.35);border-radius:18px;padding:22px;box-shadow:0 16px 40px rgba(0,0,0,.5)}
h1{font-size:18px;font-weight:900;margin-bottom:6px}h1 b{color:#ff2a36}
p{font-size:13px;color:#94a3b8;line-height:1.45;margin-bottom:16px}
input{width:100%;background:#070d1a;color:#fff;border:1.5px solid #38bdf8;border-radius:12px;padding:13px;font-size:18px;font-weight:800;letter-spacing:.18em;text-align:center;margin-bottom:12px;outline:none}
button{width:100%;background:linear-gradient(135deg,#0284c7,#0ea5e9);color:#fff;border:1px solid #7dd3fc;border-radius:12px;padding:13px;font-size:15px;font-weight:900;cursor:pointer}
#msg{margin-top:11px;font-size:12.5px;color:#fca5a5;font-weight:700;min-height:18px;text-align:center}
.hero{display:flex;flex-wrap:wrap;justify-content:space-between;align-items:center;gap:12px;padding:14px 16px;background:linear-gradient(135deg,rgba(15,35,66,.92),rgba(8,14,28,.92));border:1.5px solid rgba(125,211,252,.28);border-radius:18px;box-shadow:0 12px 32px rgba(0,0,0,.42)}
.hero-clock{font-size:38px;font-weight:900;line-height:1;letter-spacing:.02em;color:#fff;text-shadow:0 2px 16px rgba(0,240,255,.35)}
.hero-meta{font-size:12.5px;color:#cbd5e1;margin-top:4px;font-weight:600}
.hero-badge{display:inline-block;background:linear-gradient(135deg,#059669,#10b981);color:#fff;font-size:11px;font-weight:900;padding:3px 9px;border-radius:999px;margin-left:8px;vertical-align:middle}
.tet-box{background:rgba(120,53,15,.36);border:1px solid rgba(251,191,36,.45);border-radius:14px;padding:9px 13px;text-align:center;min-width:170px}
.tet-lbl{font-size:10.5px;color:#fde68a;font-weight:800;letter-spacing:.04em;text-transform:uppercase}
.tet-val{font-size:16px;font-weight:900;color:#fff;margin-top:3px}
.tv-grid{display:grid;grid-template-columns:repeat(4,1fr);gap:8px}
@media(min-width:760px){.tv-grid{grid-template-columns:repeat(8,1fr)}}
.tile-ch{background:rgba(255,255,255,.07);border:1.5px solid rgba(255,255,255,.16);border-radius:13px;padding:10px 6px;font-size:12.5px;font-weight:900;color:#fff;text-align:center;cursor:pointer;transition:transform .08s,border-color .12s,background .12s}
.tile-ch:hover,.tile-ch:active{background:rgba(2,132,199,.38);border-color:var(--cyan);transform:translateY(-1px)}
.tile-ch small{display:block;font-size:10px;color:#94a3b8;font-weight:700;margin-top:3px}
.app-grid{display:grid;grid-template-columns:repeat(4,1fr);gap:8px}
@media(min-width:760px){.app-grid{grid-template-columns:repeat(8,1fr)}}
.tile-app{background:linear-gradient(160deg,rgba(255,255,255,.1),rgba(15,23,42,.82));border:1.5px solid rgba(125,211,252,.22);border-radius:14px;padding:11px 6px;text-align:center;font-size:11.5px;font-weight:900;color:#f8fafc;cursor:pointer;transition:transform .08s,border-color .12s,background .12s}
.tile-app:hover,.tile-app:active{border-color:var(--cyan);background:rgba(2,132,199,.35);transform:translateY(-1px)}
.tile-app .ico{font-size:19px;display:block;margin-bottom:4px}
.tile-yt{background:linear-gradient(135deg,rgba(255,255,255,.92),rgba(241,245,249,.9));color:#0f172a;border-color:#fff}
.tile-duytv{background:linear-gradient(135deg,#0284c7,#1d4ed8);border-color:#7dd3fc}
.drawer{display:none;margin-top:10px;padding:11px;background:rgba(6,13,26,.94);border:1.5px solid rgba(0,240,255,.32);border-radius:14px}
.drawer.open{display:block}
.drawer-hdr{display:flex;justify-content:space-between;align-items:center;margin-bottom:8px;font-size:12.5px;font-weight:900;color:var(--cyan)}
.drawer-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(130px,1fr));gap:7px}
details.adv{background:var(--card);border:1px solid var(--line);border-radius:14px;overflow:hidden}
details.adv>summary{list-style:none;cursor:pointer;padding:11px 14px;font-size:12.5px;font-weight:800;color:#cbd5e1;display:flex;justify-content:space-between;align-items:center;background:rgba(15,23,42,.6)}
details.adv>summary::-webkit-details-marker{display:none}
details.adv[open]>summary{color:var(--cyan);border-bottom:1px solid var(--line)}
details.adv .adv-body{padding:12px}
.pill-bar{display:flex;gap:8px;flex-wrap:wrap;align-items:center;justify-content:space-between}
</style>
</head>
<body>
<div class="box">
  <h1>🔐 <b>DUY</b>BOX ULTRA · XÁC THỰC WEB TV</h1>
  <p>Thiết bị: $safeModel ($safeHost). Nhập <b>Mã PIN 6 số</b> hiển thị tại mục <b>Điều Khiển → 🌐 Web TV</b> trên điện thoại (hoặc mở trực tiếp từ nút trên điện thoại để đăng nhập 1 chạm).</p>
  <input id="pin" type="password" inputmode="numeric" maxlength="64" placeholder="Mã PIN 6 số" autofocus onkeydown="if(event.key==='Enter')login()">
  <button onclick="login()">🔓 Mở Trung Tâm Điều Khiển Đa Tivi</button>
  <div id="msg"></div>
</div>
<script>
async function login(){
  const pin=document.getElementById('pin').value.trim();
  if(!pin)return;
  const m=document.getElementById('msg');
  m.textContent='Đang xác thực...';
  try{
    const r=await fetch('/web/auth',{method:'POST',headers:{'Content-Type':'application/json','X-DuyBox-Client':'tv-os'},body:JSON.stringify({pin})});
    if(r.ok){location.replace("$safeNext");}
    else if(r.status===429){m.textContent='⚠️ Nhập sai quá 5 lần, vui lòng thử lại sau 60 giây.';}
    else{m.textContent='⚠️ Mã PIN chưa đúng, vui lòng kiểm tra trên điện thoại DuyBox.';}
  }catch(e){m.textContent='⚠️ Lỗi kết nối mạng LAN.';}
}
</script>
</body>
</html>
        """.trimIndent()
    }

    fun buildMultiTvControlCenterHtml(context: Context, requestedTvIp: String, csrfToken: String): String {
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) ?: "127.0.0.1"
        val defaultTv = requestedTvIp.trim()
            .takeIf { it.isNotEmpty() && it != WirelessTvCastEngine.LOCAL_HOST_IP }
            ?: WirelessTvCastEngine.getActiveTargetIp(context).takeIf { it != WirelessTvCastEngine.LOCAL_HOST_IP }
            ?: "192.168.1.218"
        val safeTv = escapeHtmlAttrPure(defaultTv)
        val safeCsrf = escapeHtmlAttrPure(csrfToken)
        val safeModel = escapeHtmlAttrPure("${Build.MANUFACTURER} ${Build.MODEL}".trim())
        val safeHost = escapeHtmlAttrPure("$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}")

        return """
<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>DuyBox Ultra · Trung Tâm Web Điều Khiển Đa Tivi</title>
<style>
:root{--bg:#050913;--card:rgba(13,20,36,.88);--line:rgba(125,211,252,.22);--cyan:#00f0ff;--blue:#0284c7;--gold:#ffe066;--ok:#10b981;--red:#dc2626;--txt:#f8fafc;--sub:#94a3b8}
*{box-sizing:border-box;margin:0;padding:0;font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;-webkit-tap-highlight-color:transparent}
body{background:radial-gradient(circle at 15% 0%,#0f2342 0%,var(--bg) 60%);color:var(--txt);min-height:100vh;padding-bottom:32px;user-select:none;overflow-x:hidden}
header{position:sticky;top:0;z-index:90;background:rgba(5,9,19,.86);backdrop-filter:blur(14px);-webkit-backdrop-filter:blur(14px);border-bottom:1px solid var(--line);padding:11px 14px;display:flex;justify-content:space-between;align-items:center;gap:8px}
.brand{font-size:15.5px;font-weight:900;letter-spacing:.02em}.brand b{color:#ff2a36}
.host-pill{font-size:11px;color:#a7f3d0;background:rgba(6,78,59,.55);border:1px solid rgba(16,185,129,.45);padding:4px 9px;border-radius:999px;font-weight:700;max-width:52vw;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.wrap{max-width:880px;width:100%;margin:0 auto;padding:10px;display:grid;grid-template-columns:minmax(0,1fr);gap:11px}
.card{min-width:0;max-width:100%;background:var(--card);border:1px solid var(--line);border-radius:16px;padding:12px;box-shadow:0 10px 28px rgba(0,0,0,.38)}
.stitle{font-size:12px;font-weight:800;color:var(--sub);text-transform:uppercase;letter-spacing:.06em;margin-bottom:9px;display:flex;justify-content:space-between;align-items:center;gap:8px}
.stitle span.hi{color:var(--cyan);text-transform:none;font-size:12.5px}
#toast{font-size:12.5px;font-weight:700;color:#bae6fd;background:rgba(2,132,199,.22);border:1px solid rgba(56,189,248,.38);padding:8px 12px;border-radius:11px}
.chips{display:flex;gap:8px;overflow-x:auto;padding-bottom:4px}
.chip{background:#0f172a;color:#cbd5e1;border:1.5px solid #334155;border-radius:999px;padding:8px 14px;font-size:13px;font-weight:800;white-space:nowrap;cursor:pointer}
.chip.act{background:linear-gradient(135deg,#0284c7,#0ea5e9);color:#fff;border-color:var(--cyan);box-shadow:0 0 14px rgba(0,240,255,.32)}
.row{display:grid;gap:8px}.c2{grid-template-columns:repeat(2,1fr)}.c3{grid-template-columns:repeat(3,1fr)}.c4{grid-template-columns:repeat(4,1fr)}
.main-split{display:grid;grid-template-columns:minmax(0,1fr);gap:11px}
@media(min-width:720px){.main-split{grid-template-columns:minmax(0,1.25fr) minmax(0,1fr);gap:12px}}
button{background:#162033;color:#fff;border:1px solid rgba(148,163,184,.28);border-radius:12px;padding:11px 8px;font-size:13.5px;font-weight:800;cursor:pointer;touch-action:manipulation;transition:transform .08s,background .12s}
button:active{transform:scale(.97);background:var(--blue)}
.btn-cyan{background:linear-gradient(135deg,#0369a1,#0284c7);border-color:#7dd3fc}
.btn-ok{background:linear-gradient(135deg,#059669,#10b981);border-color:#6ee7b7}
.btn-red{background:rgba(185,28,28,.35);color:#fecaca;border-color:#f87171}
.btn-red-solid{background:linear-gradient(135deg,#991b1b,#dc2626);border-color:#fca5a5}
.btn-gold{background:linear-gradient(135deg,#92400e,#d97706);border-color:var(--gold)}
.screen-box{position:relative;width:100%;aspect-ratio:16/9;background:#020617;border-radius:12px;overflow:hidden;border:1.5px solid rgba(0,240,255,.35);cursor:crosshair;touch-action:none}
.screen-box img{width:100%;height:100%;object-fit:contain;display:block;pointer-events:none}
.reticle{position:absolute;width:20px;height:20px;border:2.5px solid var(--cyan);border-radius:50%;transform:translate(-50%,-50%);pointer-events:none;box-shadow:0 0 10px var(--cyan),inset 0 0 4px #fff;display:none}
.dpad{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;max-width:270px;margin:0 auto 10px}
.dpad .ok{background:linear-gradient(135deg,#0284c7,#00c6ff);color:#020617;font-size:16px;font-weight:900;border-color:#fff}
.ai-bar{display:flex;gap:8px;flex-wrap:wrap}
.ai-bar input{flex:1;min-width:190px;background:#070d1a;color:#fff;border:1.5px solid #38bdf8;border-radius:11px;padding:11px 12px;font-size:14px;outline:none}
.tele{display:grid;grid-template-columns:repeat(2,1fr);gap:8px;margin-bottom:10px}
@media(min-width:640px){.tele{grid-template-columns:repeat(4,1fr)}}
.tbox{background:#070d19;border:1px solid rgba(255,255,255,.09);border-radius:11px;padding:9px 10px}
.tlbl{font-size:11px;color:var(--sub);font-weight:700}
.tval{font-size:14.5px;font-weight:900;color:var(--cyan);margin-top:3px}
.tsub{font-size:11px;color:#cbd5e1;margin-top:2px}
.hero{display:flex;flex-wrap:wrap;justify-content:space-between;align-items:center;gap:12px;padding:14px 16px;background:linear-gradient(135deg,rgba(15,35,66,.92),rgba(8,14,28,.92));border:1.5px solid rgba(125,211,252,.28);border-radius:18px;box-shadow:0 12px 32px rgba(0,0,0,.42)}
.hero-clock{font-size:38px;font-weight:900;line-height:1;letter-spacing:.02em;color:#fff;text-shadow:0 2px 16px rgba(0,240,255,.35)}
.hero-meta{font-size:12.5px;color:#cbd5e1;margin-top:4px;font-weight:600}
.hero-badge{display:inline-block;background:linear-gradient(135deg,#059669,#10b981);color:#fff;font-size:11px;font-weight:900;padding:3px 9px;border-radius:999px;margin-left:8px;vertical-align:middle}
.tet-box{background:rgba(120,53,15,.36);border:1px solid rgba(251,191,36,.45);border-radius:14px;padding:9px 13px;text-align:center;min-width:170px}
.tet-lbl{font-size:10.5px;color:#fde68a;font-weight:800;letter-spacing:.04em;text-transform:uppercase}
.tet-val{font-size:16px;font-weight:900;color:#fff;margin-top:3px}
.tv-grid{display:grid;grid-template-columns:repeat(4,1fr);gap:8px}
@media(min-width:760px){.tv-grid{grid-template-columns:repeat(8,1fr)}}
.tile-ch{background:rgba(255,255,255,.07);border:1.5px solid rgba(255,255,255,.16);border-radius:13px;padding:10px 6px;font-size:12.5px;font-weight:900;color:#fff;text-align:center;cursor:pointer;transition:transform .08s,border-color .12s,background .12s}
.tile-ch:hover,.tile-ch:active{background:rgba(2,132,199,.38);border-color:var(--cyan);transform:translateY(-1px)}
.tile-ch small{display:block;font-size:10px;color:#94a3b8;font-weight:700;margin-top:3px}
.app-grid{display:grid;grid-template-columns:repeat(4,1fr);gap:8px}
@media(min-width:760px){.app-grid{grid-template-columns:repeat(8,1fr)}}
.tile-app{background:linear-gradient(160deg,rgba(255,255,255,.1),rgba(15,23,42,.82));border:1.5px solid rgba(125,211,252,.22);border-radius:14px;padding:11px 6px;text-align:center;font-size:11.5px;font-weight:900;color:#f8fafc;cursor:pointer;transition:transform .08s,border-color .12s,background .12s}
.tile-app:hover,.tile-app:active{border-color:var(--cyan);background:rgba(2,132,199,.35);transform:translateY(-1px)}
.tile-app .ico{font-size:19px;display:block;margin-bottom:4px}
.tile-yt{background:linear-gradient(135deg,rgba(255,255,255,.92),rgba(241,245,249,.9));color:#0f172a;border-color:#fff}
.tile-duytv{background:linear-gradient(135deg,#0284c7,#1d4ed8);border-color:#7dd3fc}
.drawer{display:none;margin-top:10px;padding:11px;background:rgba(6,13,26,.94);border:1.5px solid rgba(0,240,255,.32);border-radius:14px}
.drawer.open{display:block}
.drawer-hdr{display:flex;justify-content:space-between;align-items:center;margin-bottom:8px;font-size:12.5px;font-weight:900;color:var(--cyan)}
.drawer-grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(130px,1fr));gap:7px}
details.adv{background:var(--card);border:1px solid var(--line);border-radius:14px;overflow:hidden}
details.adv>summary{list-style:none;cursor:pointer;padding:11px 14px;font-size:12.5px;font-weight:800;color:#cbd5e1;display:flex;justify-content:space-between;align-items:center;background:rgba(15,23,42,.6)}
details.adv>summary::-webkit-details-marker{display:none}
details.adv[open]>summary{color:var(--cyan);border-bottom:1px solid var(--line)}
details.adv .adv-body{padding:12px}
.pill-bar{display:flex;gap:8px;flex-wrap:wrap;align-items:center;justify-content:space-between}
</style>
</head>
<body>
<header>
  <div class="brand"><b>DUY</b>BOX ULTRA · WEB TV CENTER</div>
  <div class="host-pill" id="hostBadge">$safeModel · $safeHost</div>
</header>

<div class="wrap">
  <div id="toast">⚡ Đã xác thực phiên LAN an toàn · Đang đồng bộ danh sách Máy Phát DuyBox &amp; Tivi...</div>

  <div class="hero">
    <div>
      <div>
        <span class="brand" style="font-size:18px"><b>DUY</b>TV</span>
        <span class="hero-badge" id="seasonBadge">🎄 GIÁNG SINH</span>
      </div>
      <div class="hero-clock" id="heroClock">--:--</div>
      <div class="hero-meta" id="heroDate">Đang cập nhật lịch ngày...</div>
    </div>
    <div class="tet-box">
      <div class="tet-lbl">Đếm ngược Tết Đinh Mùi</div>
      <div class="tet-val" id="tetCountdown">-- ngày -- giờ</div>
      <div class="hero-meta" style="margin-top:2px;font-size:10.5px;color:#fcd34d">Mùng 1: 06/02/2027</div>
    </div>
  </div>

  <div class="card">
    <div class="stitle"><span>📺 Tab Tivi &amp; Tivi Box</span><span class="hi" id="activeTvBadge">$safeTv</span></div>
    <div class="chips" id="tvChips"></div>
    <div class="row c3" style="margin-top:9px">
      <button class="btn-cyan" onclick="projectHome()">📺 Chiếu Màn Hình 16:9</button>
      <button class="btn-red" onclick="powerOffSelected()">🔴 Tắt Tivi Này</button>
      <button class="btn-red-solid" onclick="powerOffAll()">🌙 Tắt Tất Cả Tivi</button>
    </div>
  </div>

  <div class="card">
    <div class="stitle"><span>📺 Truyền Hình Trực Tiếp</span><span class="hi">Chạm mở tức thì</span></div>
    <div class="tv-grid">
      <div class="tile-ch" onclick="sendCmd('mở vtv1')">VTV1 HD<small>Kênh #1</small></div>
      <div class="tile-ch" onclick="sendCmd('mở vtv2')">VTV2 HD<small>Kênh #2</small></div>
      <div class="tile-ch" onclick="sendCmd('mở vtv3')">VTV3 HD<small>Kênh #3</small></div>
      <div class="tile-ch" onclick="sendCmd('mở vtv4')">VTV4 HD<small>Kênh #4</small></div>
      <div class="tile-ch" onclick="sendCmd('mở vtv5')">VTV5 HD<small>Kênh #5</small></div>
      <div class="tile-ch" onclick="sendCmd('mở vtv7')">VTV7 HD<small>Kênh #6</small></div>
      <div class="tile-ch" onclick="sendCmd('mở htv7')">HTV7 HD<small>Kênh #7</small></div>
      <div class="tile-ch" onclick="sendCmd('mở thvl1')">THVL1 HD<small>Kênh #8</small></div>
    </div>
  </div>

  <div class="card">
    <div class="stitle"><span>🎬 Ứng Dụng · Kho Phim · Bóng Đá</span><span class="hi">Bấm mở danh sách ngay tại đây</span></div>
    <div class="app-grid">
      <div class="tile-app tile-yt" onclick="sendCmd('mở youtube')"><span class="ico">▶️</span>YouTube</div>
      <div class="tile-app tile-duytv" onclick="projectHome()"><span class="ico">📺</span>DUYTV 4K</div>
      <div class="tile-app" onclick="openSubDrawer('movies_theater')"><span class="ico">🎬</span>Phim Rạp</div>
      <div class="tile-app" onclick="openSubDrawer('movies_single')"><span class="ico">🎞</span>Phim Lẻ</div>
      <div class="tile-app" onclick="openSubDrawer('movies_series')"><span class="ico">📺</span>Phim Bộ</div>
      <div class="tile-app" onclick="openSubDrawer('channels_all')"><span class="ico">📡</span>47 Kênh</div>
      <div class="tile-app" onclick="openSubDrawer('football')"><span class="ico">⚽</span>Đá Banh</div>
      <div class="tile-app" onclick="openAdvSection('advMgmt')"><span class="ico">⚙️</span>Cài Đặt</div>
    </div>
    <div class="drawer" id="subDrawer">
      <div class="drawer-hdr"><span id="drawerTitle">Danh mục</span><button style="padding:4px 10px;font-size:11.5px" onclick="closeSubDrawer()">✕ Đóng</button></div>
      <div class="drawer-grid" id="drawerGrid"></div>
    </div>
  </div>

  <div class="card">
    <div class="stitle"><span>🖥️ Màn Hình Tivi 16:9 Trực Tiếp (Chạm / Click Mở Trực Tiếp)</span><span class="hi" id="hoverBadge">Chạm/Click để mở</span></div>
    <div class="screen-box" id="padBox">
      <img id="tvPreview" alt="Màn hình Tivi 16:9">
      <div class="reticle" id="reticle"></div>
    </div>
    <div class="row c3" style="margin-top:9px">
      <button onclick="mouseRightBack()">↩ Chuột Phải (Back)</button>
      <button onclick="refreshPreview(true)">🔄 Làm Mới Hình</button>
      <button class="btn-gold" onclick="askGeminiQuick()">✨ AI Gợi Ý Lên TV</button>
    </div>
  </div>

  <details class="adv" id="advDpad">
    <summary><span>🎮 Remote D-Pad · Âm Lượng · Kênh Số (Ẩn/Hiện)</span><span style="font-size:11.5px;color:#94a3b8">LAN &lt;8ms ▾</span></summary>
    <div class="adv-body">
      <div class="dpad">
        <button onclick="rk('VOL_DOWN')">🔉 Vol-</button>
        <button onclick="rk('UP')">▲</button>
        <button onclick="rk('VOL_UP')">🔊 Vol+</button>
        <button onclick="rk('LEFT')">◄</button>
        <button class="ok" onclick="rk('OK')">OK</button>
        <button onclick="rk('RIGHT')">►</button>
        <button onclick="rk('BACK')">↩ Back</button>
        <button onclick="rk('DOWN')">▼</button>
        <button onclick="rk('HOME')">🏠 Home</button>
      </div>
      <div class="row c4" style="margin-bottom:8px">
        <button onclick="rk('CH_DOWN')">⏮ CH-</button>
        <button onclick="rk('PLAY_PAUSE')">⏯ Phát</button>
        <button onclick="rk('MUTE')">🔇 Mute</button>
        <button onclick="rk('CH_UP')">⏭ CH+</button>
      </div>
      <div class="row c3">
        <button onclick="rk('1')">1</button><button onclick="rk('2')">2</button><button onclick="rk('3')">3</button>
        <button onclick="rk('4')">4</button><button onclick="rk('5')">5</button><button onclick="rk('6')">6</button>
        <button onclick="rk('7')">7</button><button onclick="rk('8')">8</button><button onclick="rk('9')">9</button>
      </div>
    </div>
  </details>

  <div class="card">
    <div class="stitle"><span>4. Mở Nhanh Truyền Hình · Đá Banh · Phim 4K · YouTube 12K</span><span class="hi">Chạy độc lập từng Tivi</span></div>
    <div class="row c4" style="margin-bottom:8px">
      <button onclick="sendCmd('mở vtv1')">📺 VTV1 HD</button>
      <button onclick="sendCmd('mở vtv3')">📺 VTV3 HD</button>
      <button onclick="sendCmd('mở htv7')">📺 HTV7 HD</button>
      <button onclick="sendCmd('mở thvl1')">📺 THVL1 HD</button>
    </div>
    <div class="row c4">
      <button class="btn-gold" onclick="act({type:'play_football'})">⚽ Đá Banh Live</button>
      <button class="btn-cyan" onclick="act({type:'tab',idx:2})">🎬 Kho Phim 4K</button>
      <button onclick="sendCmd('mở youtube 4k')">▶️ YouTube 4K</button>
      <button onclick="sendCmd('mở youtube 8k')">▶️ YouTube 8K</button>
    </div>
  </div>

  <div class="card">
    <div class="stitle"><span>5. Trợ Lý Giọng Nói "Lâm ơi" &amp; AI Gemini Co-Pilot</span><span class="hi" id="aiBadge">Zero-Key + Gemini Trên Máy</span></div>
    <div class="ai-bar">
      <input id="cmdInput" type="text" placeholder="Gõ hoặc bấm Mic bàn phím: vd 'mở phim hành động', 'thời tiết hôm nay'..." onkeydown="if(event.key==='Enter')submitInput(false)">
      <button class="btn-cyan" style="padding:11px 15px" onclick="submitInput(false)">🚀 Thực Thi</button>
      <button class="btn-gold" style="padding:11px 15px" onclick="submitInput(true)">✨ Hỏi Gemini</button>
    </div>
  </div>

  <details class="adv" id="advPhones">
    <summary><span>📱 Máy Phát DuyBox &amp; Thêm Tivi/Box Mới</span><span style="font-size:11.5px;color:#94a3b8" id="activePhoneBadge">$safeHost ▾</span></summary>
    <div class="adv-body">
      <div class="chips" id="phoneChips"></div>
      <div class="ai-bar" style="margin-top:8px">
        <input id="addPhoneIp" type="text" inputmode="decimal" placeholder="Thêm Phone IP thủ công (vd: 192.168.1.240)..." onkeydown="if(event.key==='Enter')addManualPhone()">
        <button class="btn-cyan" style="padding:10px 14px" onclick="addManualPhone()">➕ Thêm IP</button>
        <button style="padding:10px 12px" onclick="pollPhones(true)">🔄 Quét Máy</button>
      </div>
      <div class="ai-bar" style="margin-top:8px">
        <input id="addTvIp" type="text" inputmode="decimal" placeholder="Thêm IP Tivi / Box mới (vd: 192.168.1.169)..." onkeydown="if(event.key==='Enter')addCustomTvTab()">
        <button class="btn-cyan" style="padding:10px 13px" onclick="addCustomTvTab()">➕ Thêm Tab Tivi</button>
        <button style="padding:10px 12px" onclick="pollRooms()">🔄 Quét Tivi</button>
      </div>
    </div>
  </details>

  <details class="adv" id="advTele">
    <summary><span>📡 Thông Số Kỹ Thuật: Wi-Fi PHY · RAM Hyper-Cache · Nhiệt Độ</span><span style="font-size:11.5px;color:#94a3b8" id="steerNote">Đang đo... ▾</span></summary>
    <div class="adv-body">
      <div class="tele">
        <div class="tbox">
          <div class="tlbl">Tốc Độ Wi-Fi PHY</div>
          <div class="tval" id="tWifiMbps">-- Mbps</div>
          <div class="tsub" id="tWifiSub">Tx -- / Rx -- Mbps</div>
        </div>
        <div class="tbox">
          <div class="tlbl">Kênh 5GHz &amp; BSSID</div>
          <div class="tval" id="tWifiBand">CH --</div>
          <div class="tsub" id="tWifiBssid">--</div>
        </div>
        <div class="tbox">
          <div class="tlbl">RAM Hyper-Cache</div>
          <div class="tval" id="tRamCache">-- / -- MB</div>
          <div class="tsub" id="tRamSub">Trúng --% · Trống -- MB</div>
        </div>
        <div class="tbox">
          <div class="tlbl">Nhiệt Độ &amp; Vision AI</div>
          <div class="tval" id="tTempAi">--°C</div>
          <div class="tsub" id="tAiTier">--</div>
        </div>
      </div>
      <button class="btn-ok" style="width:100%;padding:12px;font-size:14px" onclick="runWifiRamTurbo()">🚀 Tối Ưu Wi-Fi Kịch Trần (802.11ax 2x2) &amp; Nạp Ấm RAM Hyper-Cache</button>
    </div>
  </details>

  <details class="adv" id="advMgmt">
    <summary><span>⚙️ Quản Lý Riêng Tivi Đang Chọn · Remote BT · Loa Bose · Mesh · Mã PIN</span><span style="font-size:11.5px;color:#94a3b8" id="mgmtTvLabel">$safeTv ▾</span></summary>
    <div class="adv-body">
    <div class="ai-bar" style="margin-bottom:8px">
      <input id="tvAliasInput" type="text" placeholder="Đổi tên Tivi đang chọn (vd: Phòng Ngủ Tầng 2)...">
      <button class="btn-cyan" style="padding:10px 14px" onclick="renameSelectedTv()">✏️ Lưu Tên</button>
    </div>
    <div class="row c2" style="margin-bottom:8px">
      <input id="btRemoteName" type="text" style="background:#070d1a;color:#fff;border:1.5px solid #334155;border-radius:11px;padding:10px 12px;font-size:13px" placeholder="Tên Remote BT (vd: Remote Phòng Khách)">
      <input id="btRemoteDesc" type="text" style="background:#070d1a;color:#fff;border:1.5px solid #334155;border-radius:11px;padding:10px 12px;font-size:13px" placeholder="Descriptor/MAC Remote BT">
    </div>
    <div class="row c3" style="margin-bottom:8px">
      <button class="btn-cyan" onclick="bindBtRemote()">🎮 Khóa Remote BT</button>
      <button class="btn-gold" onclick="toggleBoseAudio(true)">🔊 Loa Bose Full</button>
      <button onclick="act({type:'refresh_router_probe'},'Làm mới dò Router')">🌐 Dò Router</button>
    </div>
    <div class="row c3">
      <select id="meshRoleSel" style="background:#070d1a;color:#fff;border:1.5px solid #334155;border-radius:11px;padding:10px 8px;font-size:13px">
        <option value="MASTER_HUB">Hub Chính</option>
        <option value="SATELLITE_NODE">Trạm Vệ Tinh</option>
      </select>
      <input id="meshMasterIp" type="text" style="background:#070d1a;color:#fff;border:1.5px solid #334155;border-radius:11px;padding:10px 10px;font-size:13px" placeholder="Master IP (vd: 192.168.1.114)">
      <button class="btn-ok" onclick="saveMeshCfg()">🛜 Lưu Mesh</button>
    </div>
    <div class="ai-bar" style="margin-top:8px">
      <input id="newWebPin" type="text" inputmode="numeric" maxlength="6" placeholder="Đổi mã PIN Web 6 số (mặc định: 090386)...">
      <button class="btn-gold" style="padding:10px 14px" onclick="changeWebPin()">🔐 Lưu Mã PIN</button>
    </div>
    </div>
  </details>
</div>

<script>
const DUYBOX_CSRF = "$safeCsrf";
const HUB_SELF_IP = "$phoneIp";
let activePhoneIp = HUB_SELF_IP;
let phones = [];
let activeTv = "$safeTv";
let rooms = [];
let prevBlobUrl = null;
let previewBusy = false;
let lastMoveSentAt = 0;

function apiUrl(path) {
  if (activePhoneIp && activePhoneIp !== HUB_SELF_IP) {
    return '/peer/' + encodeURIComponent(activePhoneIp) + path;
  }
  return path;
}

if (location.search.indexOf('k=') >= 0) {
  try { history.replaceState(null, '', location.pathname + (activeTv ? ('?tv=' + encodeURIComponent(activeTv)) : '')); } catch (e) {}
}

function setToast(msg) {
  document.getElementById('toast').textContent = msg;
}

async function act(payload, label) {
  payload.tvIp = payload.tvIp || activeTv;
  if (label) setToast('⚡ ' + label + ' → ' + payload.tvIp);
  try {
    const r = await fetch(apiUrl('/tv/action?tv=' + encodeURIComponent(payload.tvIp)), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-DuyBox-Client': 'tv-os', 'X-DuyBox-Token': DUYBOX_CSRF },
      body: JSON.stringify(payload)
    });
    if (r.ok) {
      if (label) setToast('✅ Đã gửi: ' + label + ' (' + payload.tvIp + ')');
      setTimeout(() => { refreshPreview(false); pollStatus(); }, 320);
    } else if (r.status === 401 || r.status === 403) {
      location.reload();
    } else {
      setToast('⚠️ Máy chủ từ chối lệnh (HTTP ' + r.status + ')');
    }
  } catch (e) {
    setToast('⚠️ Kiểm tra kết nối Wi-Fi nội bộ tới DuyBox');
  }
}

function rk(k) { act({ type: 'remote_key', key: k }, 'Phím ' + k); }
function sendCmd(c) { act({ type: 'cmd', cmd: c }, c); }
function projectHome() { act({ type: 'select_tv', tvIp: activeTv, projectHome: true }, 'Chiếu Màn Hình 16:9'); }
function powerOffSelected() { act({ type: 'power_off_tv_only', tvIp: activeTv }, 'Tắt Tivi ' + activeTv); }
function powerOffAll() { act({ type: 'power_off_all_tvs' }, 'Tắt toàn bộ Tivi'); }
function mouseRightBack() { act({ type: 'mouse_event', action: 'click', button: 'RIGHT' }, 'Chuột Phải (Quay lại)'); }
function askGeminiQuick() { act({ type: 'ask_ai_concierge', question: 'Gợi ý phim 4K hay và lịch bóng đá hôm nay', projectNow: true }, 'Hỏi AI Gemini'); }

function submitInput(asGemini) {
  const el = document.getElementById('cmdInput');
  const v = el.value.trim();
  if (!v) return;
  el.value = '';
  if (asGemini) {
    act({ type: 'ask_ai_concierge', question: v, projectNow: true }, 'AI Gemini: ' + v);
  } else {
    sendCmd(v);
  }
}

async function runWifiRamTurbo() {
  setToast('🚀 Đang chuyển vùng BSSID 5GHz mạnh nhất, khóa 2x2 Hi-Perf & nạp ấm RAM Hyper-Cache...');
  await act({ type: 'wifi_ram_turbo' }, 'Tối ưu Wi-Fi & Nạp ấm RAM');
  setTimeout(pollStatus, 1600);
}

function openAdvSection(id) {
  const d = document.getElementById(id);
  if (d) { d.open = true; d.scrollIntoView({ behavior: 'smooth', block: 'nearest' }); }
}

const DRAWER_DATA = {
  movies_theater: {
    title: '🎬 Phim Chiếu Rạp · Bấm mở ngay lên Tivi',
    tab: 2,
    items: [
      ['🔥 Phim Hành Động 4K', 'mở phim hành động'],
      ['😂 Phim Hài Chiếu Rạp', 'mở phim hài'],
      ['❤️ Phim Tình Cảm', 'mở phim tình cảm'],
      ['👻 Phim Kinh Dị', 'mở phim kinh dị'],
      ['🚀 Khoa Học Viễn Tưởng', 'mở phim viễn tưởng'],
      ['🥋 Phim Võ Thuật', 'mở phim võ thuật'],
      ['🎬 Mở Kho Phim Chiếu Rạp', '__TAB2__']
    ]
  },
  movies_single: {
    title: '🎞 Phim Lẻ · Bấm mở ngay lên Tivi',
    tab: 2,
    items: [
      ['🔥 Phim Lẻ Hành Động', 'mở phim lẻ hành động'],
      ['😂 Phim Lẻ Hài', 'mở phim lẻ hài'],
      ['❤️ Phim Lẻ Tình Cảm', 'mở phim lẻ tình cảm'],
      ['👻 Phim Lẻ Kinh Dị', 'mở phim lẻ kinh dị'],
      ['🚀 Viễn Tưởng 4K', 'mở phim viễn tưởng'],
      ['🎞 Mở Toàn Bộ Phim Lẻ', '__TAB2__']
    ]
  },
  movies_series: {
    title: '📺 Phim Bộ · Bấm mở ngay lên Tivi',
    tab: 3,
    items: [
      ['🇰🇷 Phim Bộ Hàn Quốc', 'mở phim bộ hàn quốc'],
      ['🇨🇳 Phim Bộ Cổ Trang', 'mở phim bộ cổ trang'],
      ['🇺🇸 Phim Bộ Mỹ', 'mở phim bộ mỹ'],
      ['🇻🇳 Phim Bộ Việt Nam', 'mở phim bộ việt nam'],
      ['🧒 Hoạt Hình Bộ', 'mở phim hoạt hình'],
      ['📺 Mở Toàn Bộ Phim Bộ', '__TAB3__']
    ]
  },
  channels_all: {
    title: '📡 Bảng Kênh Truyền Hình Đầy Đủ',
    tab: 1,
    items: [
      ['VTV1 HD', 'mở vtv1'], ['VTV2 HD', 'mở vtv2'], ['VTV3 HD', 'mở vtv3'],
      ['VTV4 HD', 'mở vtv4'], ['VTV5 HD', 'mở vtv5'], ['VTV7 HD', 'mở vtv7'],
      ['VTV8 HD', 'mở vtv8'], ['VTV9 HD', 'mở vtv9'], ['HTV7 HD', 'mở htv7'],
      ['HTV9 HD', 'mở htv9'], ['THVL1 HD', 'mở thvl1'], ['THVL2 HD', 'mở thvl2']
    ]
  },
  music_4k: {
    title: '🎵 YouTube Nhạc & Demo 4K / 8K HDR',
    tab: null,
    items: [
      ['▶️ YouTube 4K HDR', 'mở youtube 4k'],
      ['▶️ YouTube 8K Ultra', 'mở youtube 8k'],
      ['🎵 Nhạc Bolero Trữ Tình', 'mở nhạc bolero'],
      ['🎧 Nhạc Không Lời Thư Giãn', 'mở nhạc thư giãn'],
      ['🎤 Karaoke Gia Đình', 'mở karaoke']
    ]
  },
  football: {
    title: '⚽ Lịch Bóng Đá Trực Tiếp',
    tab: null,
    items: [
      ['⚽ Phát Trận Đang Đá Live', '__FB__'],
      ['📋 Mở Bảng Lịch Trên Tivi', 'mở bóng đá']
    ]
  }
};

function openSubDrawer(key) {
  const cfg = DRAWER_DATA[key];
  if (!cfg) return;
  document.getElementById('drawerTitle').textContent = cfg.title;
  const grid = document.getElementById('drawerGrid');
  grid.textContent = '';
  cfg.items.forEach(([label, cmd]) => {
    const b = document.createElement('button');
    b.className = 'btn-cyan';
    b.style.padding = '10px 8px';
    b.style.fontSize = '12.5px';
    b.textContent = label;
    b.onclick = () => {
      if (cmd === '__TAB2__') act({ type: 'tab', idx: 2 }, label);
      else if (cmd === '__TAB3__') act({ type: 'tab', idx: 3 }, label);
      else if (cmd === '__FB__') act({ type: 'play_football' }, label);
      else sendCmd(cmd);
    };
    grid.appendChild(b);
  });
  document.getElementById('subDrawer').classList.add('open');
  if (cfg.tab !== null) act({ type: 'tab', idx: cfg.tab }, cfg.title);
}

function closeSubDrawer() {
  document.getElementById('subDrawer').classList.remove('open');
}

function updateCinemaClock() {
  const now = new Date();
  const hh = String(now.getHours()).padStart(2, '0');
  const mm = String(now.getMinutes()).padStart(2, '0');
  const elC = document.getElementById('heroClock');
  if (elC) elC.textContent = hh + ':' + mm;
  const days = ['Chủ Nhật', 'Thứ Hai', 'Thứ Ba', 'Thứ Tư', 'Thứ Năm', 'Thứ Sáu', 'Thứ Bảy'];
  const elD = document.getElementById('heroDate');
  if (elD) elD.textContent = days[now.getDay()] + ', ' + now.getDate() + '/' + (now.getMonth() + 1) + '/' + now.getFullYear() + ' · DuyTV Cinema Glass';
  const tet = new Date('2027-02-06T00:00:00+07:00').getTime() - now.getTime();
  const elT = document.getElementById('tetCountdown');
  if (elT) {
    if (tet > 0) {
      const dd = Math.floor(tet / 86400000);
      const hr = Math.floor((tet % 86400000) / 3600000);
      const mn = Math.floor((tet % 3600000) / 60000);
      elT.textContent = dd + ' ngày ' + hr + ' giờ ' + mn + ' phút';
    } else {
      elT.textContent = 'Chúc Mừng Năm Mới!';
    }
  }
}
setInterval(updateCinemaClock, 10000);
updateCinemaClock();

function addCustomTvTab() {
  const el = document.getElementById('addTvIp');
  const ip = (el && el.value || '').trim();
  if (!/^(\d{1,3}\.){3}\d{1,3}$/.test(ip)) { setToast('⚠️ Nhập đúng địa chỉ IPv4 LAN của Tivi / Box'); return; }
  el.value = '';
  activeTv = ip;
  if (!rooms.some(r => r.ip === ip)) {
    rooms.push({ ip, name: 'TV ' + ip, alias: '', label: 'TV ' + ip, reachable: false, duytv_online: false, is_active: true, remote_name: '' });
  }
  const b = document.getElementById('activeTvBadge'); if (b) b.textContent = ip;
  const m = document.getElementById('mgmtTvLabel'); if (m) m.textContent = ip;
  renderRooms();
  act({ type: 'select_tv', tvIp: ip, projectHome: true }, 'Mở Tab Tivi ' + ip);
}

function renameSelectedTv() {
  const el = document.getElementById('tvAliasInput');
  const alias = el.value.trim();
  if (!alias) return;
  el.value = '';
  act({ type: 'rename_tv', tvIp: activeTv, alias }, 'Đổi tên Tivi: ' + alias);
}

function bindBtRemote() {
  const rName = document.getElementById('btRemoteName').value.trim() || 'Remote BT';
  const desc = document.getElementById('btRemoteDesc').value.trim();
  if (!desc) { setToast('⚠️ Nhập Descriptor/MAC của Remote Bluetooth trước khi khóa'); return; }
  act({ type: 'bind_remote', tvIp: activeTv, remoteName: rName, descriptor: desc }, 'Khóa Remote BT: ' + rName);
}

function toggleBoseAudio(en) {
  act({ type: 'set_bose_full_audio', tvIp: activeTv, enabled: !!en, level: 1.0 }, 'Âm thanh Bose Full');
}

function saveMeshCfg() {
  const role = document.getElementById('meshRoleSel').value;
  const masterIp = document.getElementById('meshMasterIp').value.trim();
  act({ type: 'mesh_configure', role, masterIp, assignedTvIp: activeTv, floorLabel: 'Phòng ' + activeTv.split('.').pop() }, 'Lưu cấu hình Phone Mesh');
}

function changeWebPin() {
  const el = document.getElementById('newWebPin');
  const pin = (el && el.value || '').trim();
  if (!/^\d{6}$/.test(pin)) { setToast('⚠️ Mã PIN phải gồm đúng 6 chữ số (vd: 090386)'); return; }
  el.value = '';
  act({ type: 'set_web_pin', pin }, 'Đổi mã PIN Web thành ' + pin);
}

function renderPhones() {
  const box = document.getElementById('phoneChips');
  box.textContent = '';
  if (!phones.length) phones = [{ ip: HUB_SELF_IP, model: 'Máy Hub này', online: true, is_self: true, wifi_link_mbps: 0 }];
  phones.forEach(p => {
    const btn = document.createElement('button');
    btn.className = 'chip' + (p.ip === activePhoneIp ? ' act' : '');
    const spd = p.wifi_link_mbps ? (' · ' + p.wifi_link_mbps + 'M') : '';
    btn.textContent = (p.online ? '🟢 ' : '⚪ ') + (p.model || p.ip) + ' (' + p.ip + ')' + spd;
    btn.onclick = () => {
      activePhoneIp = p.ip;
      document.getElementById('activePhoneBadge').textContent = (p.model || p.ip) + ' · ' + p.ip;
      renderPhones();
      pollRooms();
      pollStatus();
      refreshPreview(true);
    };
    box.appendChild(btn);
  });
}

async function pollPhones(force) {
  try {
    const r = await fetch('/hub/phones.json' + (force ? '?refresh=1' : ''), { cache: 'no-store' });
    if (!r.ok) return;
    const j = await r.json();
    phones = Array.isArray(j.phones) ? j.phones : [];
    renderPhones();
    if (force) setToast('📡 Đã quét xong ' + phones.length + ' điện thoại DuyBox trong LAN');
  } catch (e) {}
}

async function addManualPhone() {
  const el = document.getElementById('addPhoneIp');
  const ip = el.value.trim();
  if (!ip) return;
  try {
    const r = await fetch('/hub/phones', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-DuyBox-Client': 'tv-os', 'X-DuyBox-Token': DUYBOX_CSRF },
      body: JSON.stringify({ op: 'add', ip })
    });
    if (r.ok) { el.value = ''; setToast('✅ Đã lưu Phone IP ' + ip); pollPhones(true); }
    else { setToast('⚠️ IP không hợp lệ (cùng dải /24, không loopback)'); }
  } catch (e) {}
}

function renderRooms() {
  const box = document.getElementById('tvChips');
  box.textContent = '';
  if (!rooms.length) {
    rooms = [{ ip: activeTv, label: activeTv, reachable: true }];
  }
  rooms.forEach(rm => {
    const btn = document.createElement('button');
    btn.className = 'chip' + (rm.ip === activeTv ? ' act' : '');
    const dot = rm.reachable ? '🟢 ' : '⚪ ';
    const sub = rm.now_playing ? (' · ' + rm.now_playing.slice(0, 18)) : '';
    btn.textContent = dot + (rm.label || rm.ip) + sub;
    btn.onclick = () => {
      activeTv = rm.ip;
      document.getElementById('activeTvBadge').textContent = (rm.label || rm.ip) + ' (' + rm.ip + ')';
      renderRooms();
      act({ type: 'select_tv', tvIp: rm.ip, projectHome: false }, 'Chọn ' + (rm.label || rm.ip));
      refreshPreview(true);
    };
    box.appendChild(btn);
  });
  const cur = rooms.find(x => x.ip === activeTv);
  document.getElementById('activeTvBadge').textContent = cur ? ((cur.label || cur.ip) + ' (' + cur.ip + ')') : activeTv;
}

async function pollRooms() {
  try {
    const r = await fetch(apiUrl('/tv/rooms.json'));
    if (!r.ok) return;
    const j = await r.json();
    rooms = Array.isArray(j.rooms) ? j.rooms : [];
    if (!rooms.some(x => x.ip === activeTv) && j.active_target_ip && j.active_target_ip !== '127.0.0.1') {
      activeTv = j.active_target_ip;
    }
    renderRooms();
  } catch (e) {}
}

async function refreshPreview(forceToast) {
  if (previewBusy) return;
  previewBusy = true;
  try {
    const r = await fetch(apiUrl('/tvbox-screen.jpg?tv=' + encodeURIComponent(activeTv) + '&v=' + Date.now()), { cache: 'no-store' });
    if (r.ok) {
      const blob = await r.blob();
      const url = URL.createObjectURL(blob);
      const img = document.getElementById('tvPreview');
      img.src = url;
      if (prevBlobUrl) URL.revokeObjectURL(prevBlobUrl);
      prevBlobUrl = url;
      if (forceToast) setToast('🖼️ Đã cập nhật khung hình 16:9 của ' + activeTv);
    }
  } catch (e) {
  } finally {
    previewBusy = false;
  }
}

async function pollStatus() {
  try {
    const r = await fetch(apiUrl('/status'), { cache: 'no-store' });
    if (!r.ok) return;
    const s = await r.json();
    const phy = s.wifi_phy || {};
    const ram = s.ram_hypercache || {};
    const spd = phy.link_mbps || s.wifi_link_mbps || 0;
    document.getElementById('tWifiMbps').textContent = spd + ' Mbps' + (phy.hi_perf_locked ? ' · 2x2' : '');
    document.getElementById('tWifiSub').textContent = 'Tx ' + (phy.tx_mbps || spd) + ' / Rx ' + (phy.rx_mbps || spd) + ' (Max ' + (phy.max_mbps || spd) + ')';
    document.getElementById('tWifiBand').textContent = 'CH ' + (phy.channel || '--') + ' · ' + (phy.freq_mhz || '--') + 'MHz';
    const bssidLabel = (phy.bssid && phy.bssid !== '02:00:00:00:00:00') ? phy.bssid : (phy.band || 'Wi-Fi 6');
    document.getElementById('tWifiBssid').textContent = bssidLabel + ' (' + (phy.rssi_dbm || s.wifi_rssi_dbm || '--') + ' dBm)';
    const usedMb = ((ram.used_bytes || 0) / 1048576).toFixed(1);
    const budMb = Math.round((ram.budget_bytes || 0) / 1048576);
    document.getElementById('tRamCache').textContent = usedMb + ' / ' + budMb + ' MB';
    document.getElementById('tRamSub').textContent = 'Trúng ' + (ram.hit_rate_pct || 0) + '% (HIT ' + (ram.hits || 0) + ') · Trống ' + (ram.phone_avail_ram_mb || '--') + ' MB';
    document.getElementById('tTempAi').textContent = (s.battery_temp_c ? Number(s.battery_temp_c).toFixed(1) : '--') + '°C';
    document.getElementById('tAiTier').textContent = (s.ai_target_output_tier || '4K') + ' · ' + (s.ai_scene_genre || 'AI Auto');
    document.getElementById('steerNote').textContent = phy.last_steer_note || (s.router_relay_online ? 'Router Relay :8899 ON' : 'Direct LAN Turbo');
    if (s.phone_ai_summary) document.getElementById('aiBadge').textContent = s.phone_ai_summary;
    const rm = (s.rooms || {})[activeTv];
    if (rm && rm.mouse_hover) {
      document.getElementById('hoverBadge').textContent = '🖱️ ' + rm.mouse_hover;
    }
  } catch (e) {}
}

(function bindSpatialTrackpad() {
  const pad = document.getElementById('padBox');
  const ret = document.getElementById('reticle');
  let downAt = 0, startX = 0, startY = 0, moved = false;

  function normCoords(clientX, clientY) {
    const r = pad.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return null;
    const nx = Math.min(1, Math.max(0, (clientX - r.left) / r.width));
    const ny = Math.min(1, Math.max(0, (clientY - r.top) / r.height));
    ret.style.display = 'block';
    ret.style.left = (nx * 100) + '%';
    ret.style.top = (ny * 100) + '%';
    return { nx, ny };
  }

  function sendMoveThrottled(nx, ny) {
    const now = Date.now();
    if (now - lastMoveSentAt < 145) return;
    lastMoveSentAt = now;
    fetch(apiUrl('/tv/action?tv=' + encodeURIComponent(activeTv)), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-DuyBox-Client': 'tv-os', 'X-DuyBox-Token': DUYBOX_CSRF },
      body: JSON.stringify({ type: 'mouse_event', tvIp: activeTv, action: 'move', ensureProjected: true, normX: nx, normY: ny })
    }).then(() => setTimeout(() => refreshPreview(false), 180)).catch(() => {});
  }

  pad.addEventListener('pointerdown', e => {
    if (e.button === 2) { e.preventDefault(); mouseRightBack(); return; }
    downAt = Date.now(); startX = e.clientX; startY = e.clientY; moved = false;
    pad.setPointerCapture(e.pointerId);
    normCoords(e.clientX, e.clientY);
  });
  pad.addEventListener('pointermove', e => {
    const c = normCoords(e.clientX, e.clientY);
    if (!c) return;
    if (Math.hypot(e.clientX - startX, e.clientY - startY) > 8) moved = true;
    if (e.buttons === 1 || e.pointerType === 'mouse') sendMoveThrottled(c.nx, c.ny);
  });
  pad.addEventListener('pointerup', e => {
    if (e.button === 2) return;
    const c = normCoords(e.clientX, e.clientY);
    if (!c) return;
    if (!moved || Date.now() - downAt < 260) {
      act({ type: 'mouse_event', action: 'click', button: 'LEFT', normX: c.nx, normY: c.ny }, 'Click chuột (' + Math.round(c.nx * 1920) + ',' + Math.round(c.ny * 1080) + ')');
    } else {
      sendMoveThrottled(c.nx, c.ny);
    }
  });
  pad.addEventListener('contextmenu', e => { e.preventDefault(); mouseRightBack(); });
})();

pollPhones(false);
pollRooms();
pollStatus();
refreshPreview(false);
setInterval(pollStatus, 2500);
setInterval(() => refreshPreview(false), 2600);
setInterval(pollRooms, 9000);
setInterval(() => pollPhones(false), 15000);
</script>
</body>
</html>
        """.trimIndent()
    }
}
// [/VERIFIED-GOLDEN]
