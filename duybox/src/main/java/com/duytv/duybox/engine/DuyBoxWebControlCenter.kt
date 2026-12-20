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
    private const val KEY_BT_DEVICE_LOCKS = "bt_device_locks_json"
    private const val KEY_CUSTOM_TV_IPS = "custom_tv_room_ips"
    private const val SESSION_TTL_MS = 24L * 3600L * 1000L
    private const val RATE_LIMIT_WINDOW_MS = 60_000L
    private const val MAX_FAILED_AUTH_PER_WINDOW = 5
    private const val HUB_PHONES_CACHE_TTL_MS = 6_000L
    private val ALLOWED_PEER_PROXY_PATHS = setOf(
        "/peer-health",
        "/status",
        "/tv/rooms.json",
        "/bt/devices.json",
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

    data class LockedBtDevice(val mac: String, val name: String, val kind: String)

    internal fun assignExclusiveBtDevicePure(
        locksByTv: Map<String, List<LockedBtDevice>>,
        targetTvIp: String,
        device: LockedBtDevice
    ): Map<String, List<LockedBtDevice>> {
        val normMac = device.mac.trim().uppercase(Locale.ROOT)
        val normTv = targetTvIp.trim()
        if (normMac.isEmpty() || normTv.isEmpty()) return locksByTv
        val next = LinkedHashMap<String, List<LockedBtDevice>>()
        for ((ip, list) in locksByTv) {
            val filtered = list.filterNot { it.mac.trim().uppercase(Locale.ROOT) == normMac }
            if (filtered.isNotEmpty()) next[ip] = filtered
        }
        val cleanDev = LockedBtDevice(
            mac = normMac,
            name = device.name.trim().ifEmpty { normMac },
            kind = device.kind.trim().uppercase(Locale.ROOT).takeIf { it in setOf("SPEAKER", "REMOTE", "OTHER") } ?: "OTHER"
        )
        next[normTv] = (next[normTv].orEmpty() + cleanDev)
        return next
    }

    internal fun removeBtDeviceLockPure(
        locksByTv: Map<String, List<LockedBtDevice>>,
        mac: String
    ): Map<String, List<LockedBtDevice>> {
        val normMac = mac.trim().uppercase(Locale.ROOT)
        if (normMac.isEmpty()) return locksByTv
        val next = LinkedHashMap<String, List<LockedBtDevice>>()
        for ((ip, list) in locksByTv) {
            val filtered = list.filterNot { it.mac.trim().uppercase(Locale.ROOT) == normMac }
            if (filtered.isNotEmpty()) next[ip] = filtered
        }
        return next
    }

    internal fun isBtDeviceAllowedForTvPure(
        locksByTv: Map<String, List<LockedBtDevice>>,
        mac: String,
        tvIp: String
    ): Boolean {
        val normMac = mac.trim().uppercase(Locale.ROOT)
        val normTv = tvIp.trim()
        for ((ownerIp, list) in locksByTv) {
            if (list.any { it.mac.trim().uppercase(Locale.ROOT) == normMac }) {
                return ownerIp == normTv
            }
        }
        return true
    }

    fun loadAllBtDeviceLocks(context: Context): Map<String, List<LockedBtDevice>> {
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_BT_DEVICE_LOCKS, "").orEmpty()
        if (raw.isBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val out = LinkedHashMap<String, List<LockedBtDevice>>()
            val keys = root.keys()
            while (keys.hasNext()) {
                val ip = keys.next()
                val arr = root.optJSONArray(ip) ?: continue
                val items = ArrayList<LockedBtDevice>(arr.length())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val mac = o.optString("mac").trim().uppercase(Locale.ROOT)
                    if (mac.isEmpty()) continue
                    items.add(LockedBtDevice(mac, o.optString("name", mac), o.optString("kind", "OTHER")))
                }
                if (items.isNotEmpty()) out[ip] = items
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun saveAllBtDeviceLocks(context: Context, locksByTv: Map<String, List<LockedBtDevice>>) {
        val root = JSONObject()
        for ((ip, list) in locksByTv) {
            val arr = JSONArray()
            for (d in list) {
                arr.put(JSONObject().put("mac", d.mac).put("name", d.name).put("kind", d.kind))
            }
            root.put(ip, arr)
        }
        context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_BT_DEVICE_LOCKS, root.toString()).apply()
    }

    fun lockBtDeviceToTv(context: Context, tvIp: String, mac: String, name: String, kind: String): Boolean {
        if (tvIp.isBlank() || mac.isBlank()) return false
        val updated = assignExclusiveBtDevicePure(loadAllBtDeviceLocks(context), tvIp, LockedBtDevice(mac, name, kind))
        saveAllBtDeviceLocks(context, updated)
        return true
    }

    fun unlockBtDevice(context: Context, mac: String): Boolean {
        if (mac.isBlank()) return false
        val updated = removeBtDeviceLockPure(loadAllBtDeviceLocks(context), mac)
        saveAllBtDeviceLocks(context, updated)
        return true
    }

    fun isBtDeviceAllowedForTv(context: Context, mac: String, tvIp: String): Boolean =
        isBtDeviceAllowedForTvPure(loadAllBtDeviceLocks(context), mac, tvIp)

    fun saveCustomTvIp(context: Context, tvIp: String) {
        val clean = tvIp.trim()
        if (!DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(clean)) return
        val sp = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
        val cur = sp.getString(KEY_CUSTOM_TV_IPS, "").orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val next = (cur + clean).distinct().take(24)
        sp.edit().putString(KEY_CUSTOM_TV_IPS, next.joinToString(",")).apply()
    }

    @Suppress("MissingPermission")
    fun readBondedPhoneBluetoothDevices(context: Context): List<LockedBtDevice> {
        return runCatching {
            val adapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter() ?: return@runCatching emptyList()
            val bonded = adapter.bondedDevices ?: return@runCatching emptyList()
            bonded.mapNotNull { dev ->
                val mac = dev.address?.trim()?.uppercase(Locale.ROOT).orEmpty()
                if (mac.isEmpty()) return@mapNotNull null
                val name = runCatching { dev.name }.getOrNull()?.trim().orEmpty().ifEmpty { mac }
                val major = runCatching { dev.bluetoothClass?.majorDeviceClass }.getOrNull() ?: 0
                val kind = when (major) {
                    android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO -> "SPEAKER"
                    android.bluetooth.BluetoothClass.Device.Major.PERIPHERAL -> "REMOTE"
                    else -> if (name.contains("remote", true) || name.contains("g10", true) || name.contains("mouse", true)) "REMOTE"
                    else if (name.contains("bose", true) || name.contains("jbl", true) || name.contains("speaker", true) || name.contains("sound", true) || name.contains("buds", true) || name.contains("airpod", true)) "SPEAKER"
                    else "OTHER"
                }
                LockedBtDevice(mac, name, kind)
            }.sortedBy { it.name.lowercase(Locale.ROOT) }
        }.getOrDefault(emptyList())
    }

    fun buildBtDevicesJson(context: Context): String {
        val locks = loadAllBtDeviceLocks(context)
        val ownerByMac = HashMap<String, String>()
        val locksJson = JSONObject()
        for ((ip, list) in locks) {
            val arr = JSONArray()
            for (d in list) {
                ownerByMac[d.mac] = ip
                arr.put(JSONObject().put("mac", d.mac).put("name", d.name).put("kind", d.kind))
            }
            locksJson.put(ip, arr)
        }
        val bondedArr = JSONArray()
        for (d in readBondedPhoneBluetoothDevices(context)) {
            val ownerIp = ownerByMac[d.mac].orEmpty()
            val ownerName = if (ownerIp.isNotEmpty()) {
                BluetoothRemoteEngine.getCustomTvAlias(ownerIp).ifBlank { WirelessTvCastEngine.friendlyTvName(ownerIp, ownerIp) }
            } else ""
            bondedArr.put(
                JSONObject()
                    .put("mac", d.mac)
                    .put("name", d.name)
                    .put("kind", d.kind)
                    .put("locked_to_ip", ownerIp)
                    .put("locked_to_name", ownerName)
            )
        }
        return JSONObject()
            .put("ok", true)
            .put("bonded", bondedArr)
            .put("locks_by_tv", locksJson)
            .toString()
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
                    .put("atv_paired", AtvRemoteV2Client.isPaired(context, q.ip))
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
                    .put("atv_paired", AtvRemoteV2Client.isPaired(context, ip))
                    .put("now_playing", ws.title)
            )
        }
        val customIps = context.applicationContext.getSharedPreferences(AUTH_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CUSTOM_TV_IPS, "").orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        for (ip in customIps) {
            if (!isSameIpv4Subnet24Pure(phoneIp, ip) || !seen.add(ip)) continue
            val alias = BluetoothRemoteEngine.getCustomTvAlias(ip).trim()
            val base = WirelessTvCastEngine.friendlyTvName(ip, ip)
            arr.put(
                JSONObject()
                    .put("ip", ip)
                    .put("name", base)
                    .put("alias", alias)
                    .put("label", alias.ifEmpty { base })
                    .put("reachable", false)
                    .put("duytv_online", false)
                    .put("is_active", ip == activeIp)
                    .put("dashboard_projected", false)
                    .put("remote_name", "")
                    .put("now_playing", "")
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
        val safeCsrf = escapeHtmlAttrPure(csrfToken)
        val safeHost = escapeHtmlAttrPure("$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}")
        return """
<!DOCTYPE html>
<html lang="vi">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>DuyBox · Quản Lý Tivi &amp; Khóa Thiết Bị Bluetooth</title>
<style>
:root{--bg:#060a14;--glass:rgba(255,255,255,.05);--line:rgba(255,255,255,.12);--cyan:#38bdf8;--ok:#10b981;--red:#ef4444;--amber:#f59e0b;--txt:#f8fafc;--sub:#94a3b8}
*{box-sizing:border-box;margin:0;padding:0;font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;-webkit-tap-highlight-color:transparent}
body{min-height:100vh;background:radial-gradient(ellipse at 20% 0%,#0f294a 0%,var(--bg) 55%);color:var(--txt);padding:0 0 36px}
header{position:sticky;top:0;z-index:20;display:flex;justify-content:space-between;align-items:center;gap:10px;padding:12px 16px;background:rgba(6,10,20,.82);backdrop-filter:blur(22px) saturate(160%);-webkit-backdrop-filter:blur(22px) saturate(160%);border-bottom:1px solid var(--line)}
.brand{font-size:16px;font-weight:900;letter-spacing:.02em}.brand b{color:#ff3b47}
.wrap{max-width:960px;margin:0 auto;padding:14px;display:grid;gap:12px}
.toast{font-size:12.5px;font-weight:700;color:#bae6fd;background:rgba(14,165,233,.14);border:1px solid rgba(56,189,248,.32);padding:9px 13px;border-radius:12px}
.card{background:var(--glass);backdrop-filter:blur(20px);-webkit-backdrop-filter:blur(20px);border:1px solid var(--line);border-radius:16px;padding:14px}
.bar{display:flex;gap:8px;flex-wrap:wrap;align-items:center}
input,select{flex:1;min-width:140px;background:rgba(4,8,18,.85);color:#fff;border:1px solid rgba(255,255,255,.18);border-radius:11px;padding:10px 12px;font-size:13.5px;outline:none}
input:focus,select:focus{border-color:var(--cyan)}
button{background:rgba(255,255,255,.08);color:#fff;border:1px solid rgba(255,255,255,.16);border-radius:11px;padding:9px 13px;font-size:13px;font-weight:800;cursor:pointer;white-space:nowrap;transition:transform .08s,background .12s}
button:active{transform:scale(.97)}
.b-ok{background:linear-gradient(135deg,#059669,#10b981);border-color:#6ee7b7}
.b-cyan{background:linear-gradient(135deg,#0284c7,#0ea5e9);border-color:#7dd3fc}
.b-red{background:rgba(239,68,68,.2);color:#fecaca;border-color:rgba(248,113,113,.6)}
.b-red-s{background:linear-gradient(135deg,#b91c1c,#ef4444);border-color:#fca5a5}
.b-sm{padding:6px 10px;font-size:12px}
.grid{display:grid;grid-template-columns:1fr;gap:12px}
@media(min-width:680px){.grid{grid-template-columns:repeat(2,1fr)}}
.tv-hdr{display:flex;justify-content:space-between;align-items:flex-start;gap:8px;margin-bottom:10px}
.tv-name{font-size:16px;font-weight:900;color:#fff}
.tv-ip{font-size:12px;color:var(--sub);margin-top:2px;font-weight:600}
.dot{display:inline-block;width:9px;height:9px;border-radius:50%;margin-right:6px;background:#475569;vertical-align:middle}
.dot.on{background:var(--ok);box-shadow:0 0 8px var(--ok)}
.pwr-row{display:grid;grid-template-columns:1fr 1fr;gap:8px;margin-bottom:12px}
.sec-lbl{font-size:11px;font-weight:800;color:var(--sub);text-transform:uppercase;letter-spacing:.06em;margin-bottom:7px;display:flex;justify-content:space-between;align-items:center}
.dev-list{display:flex;flex-wrap:wrap;gap:6px;margin-bottom:10px;min-height:28px}
.dev-chip{display:inline-flex;align-items:center;gap:6px;background:rgba(56,189,248,.14);border:1px solid rgba(56,189,248,.4);border-radius:999px;padding:5px 10px;font-size:12px;font-weight:800;color:#e0f2fe}
.dev-chip button{background:none;border:none;color:#fda4af;padding:0 2px;font-size:14px;line-height:1}
.empty{font-size:12px;color:#64748b;font-style:italic}
.picker{margin-top:8px;padding:10px;background:rgba(4,8,18,.9);border:1px solid rgba(56,189,248,.3);border-radius:12px;display:grid;gap:7px}
.bt-opt{display:flex;justify-content:space-between;align-items:center;gap:8px;padding:8px 10px;background:rgba(255,255,255,.04);border:1px solid rgba(255,255,255,.1);border-radius:10px;font-size:12.5px}
.bt-warn{font-size:11px;color:#fcd34d;display:block;margin-top:2px}
details>summary{list-style:none;cursor:pointer;font-size:12.5px;font-weight:800;color:var(--sub);display:flex;justify-content:space-between;align-items:center}
details>summary::-webkit-details-marker{display:none}
details[open]>summary{color:var(--cyan);margin-bottom:10px}
</style>
</head>
<body>
<header>
  <div class="brand"><b>DUY</b>BOX · QUẢN LÝ TIVI &amp; BLUETOOTH</div>
  <div class="bar" style="gap:6px">
    <button class="b-sm" onclick="refreshAll()">🔄</button>
    <button class="b-red-s b-sm" onclick="powerOffAll()">🌙 Tắt Hết</button>
  </div>
</header>
<div class="wrap">
  <div class="toast" id="toast">⚡ Mỗi thiết bị Bluetooth (Loa / Remote) chỉ khóa độc quyền cho 1 Tivi — tránh phát nhầm phòng.</div>

  <div class="card">
    <div class="sec-lbl"><span>➕ Thêm Tivi / Box Mới</span><span id="tvCount">0 Tivi</span></div>
    <div class="bar">
      <input id="newTvName" type="text" placeholder="Tên phòng (vd: Phòng Ngủ)">
      <input id="newTvIp" type="text" inputmode="decimal" placeholder="IP LAN (vd: 192.168.1.169)">
      <button class="b-cyan" onclick="addTv()">➕ Thêm Tivi</button>
    </div>
  </div>

  <div class="grid" id="tvGrid"></div>

  <details class="card">
    <summary><span>⚙️ Máy Phát &amp; Đổi Mã PIN (mặc định 090386)</span><span id="phoneBadge">$safeHost ▾</span></summary>
    <div class="bar" id="phoneChips" style="margin-bottom:10px"></div>
    <div class="bar">
      <input id="newPin" type="text" inputmode="numeric" maxlength="6" placeholder="Mã PIN mới (6 chữ số)...">
      <button class="b-cyan" onclick="savePin()">🔐 Lưu Mã PIN</button>
    </div>
  </details>
</div>
<script>
const DUYBOX_CSRF = "$safeCsrf";
const HUB_SELF_IP = "$phoneIp";
let activePhoneIp = HUB_SELF_IP;
let phones = [];
let rooms = [];
let btData = { bonded: [], locks_by_tv: {} };
let openPickerIp = "";
let openPairIp = "";

function apiUrl(p){ return (activePhoneIp && activePhoneIp !== HUB_SELF_IP) ? '/peer/' + encodeURIComponent(activePhoneIp) + p : p; }
function setToast(m){ document.getElementById('toast').textContent = m; }
function iconKind(k){ return k === 'SPEAKER' ? '🔊' : k === 'REMOTE' ? '🎮' : '📎'; }

async function act(payload, label){
  if (label) setToast('⚡ ' + label + '...');
  try {
    const r = await fetch(apiUrl('/tv/action?tv=' + encodeURIComponent(payload.tvIp || '')), {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-DuyBox-Client': 'tv-os', 'X-DuyBox-Token': DUYBOX_CSRF },
      body: JSON.stringify(payload)
    });
    if (r.ok) {
      if (label) setToast('✅ ' + label);
      setTimeout(refreshAll, 250);
    } else if (r.status === 401 || r.status === 403) {
      location.reload();
    } else {
      setToast('⚠️ Lỗi HTTP ' + r.status);
    }
  } catch (e) {
    setToast('⚠️ Mất kết nối tới điện thoại DuyBox');
  }
}

function addTv(){
  const alias = document.getElementById('newTvName').value.trim();
  const ip = document.getElementById('newTvIp').value.trim();
  if (!/^(\d{1,3}\.){3}\d{1,3}$/.test(ip)) { setToast('⚠️ Nhập đúng IP LAN của Tivi / Box'); return; }
  document.getElementById('newTvName').value = '';
  document.getElementById('newTvIp').value = '';
  act({ type: 'add_tv_room', tvIp: ip, alias: alias || ('Tivi ' + ip) }, 'Đã thêm Tivi ' + (alias || ip));
}

function wakeTv(ip, name){ act({ type: 'wake_tv', tvIp: ip }, 'Đang bật ' + name); }
function offTv(ip, name){ act({ type: 'power_off_tv_only', tvIp: ip }, 'Đã tắt ' + name); }
function powerOffAll(){ act({ type: 'power_off_all_tvs' }, 'Đã gửi lệnh tắt tất cả Tivi'); }

function lockBt(tvIp, mac, name, kind){
  openPickerIp = '';
  act({ type: 'lock_bt_device', tvIp, mac, name, kind }, 'Đã khóa ' + name + ' → ' + tvIp);
}
function unlockBt(mac, name){
  act({ type: 'unlock_bt_device', mac }, 'Đã gỡ khóa ' + name);
}
function addManualBt(tvIp){
  const n = document.getElementById('mName_' + tvIp.replace(/\./g,'_')).value.trim();
  const m = document.getElementById('mMac_' + tvIp.replace(/\./g,'_')).value.trim().toUpperCase();
  const k = document.getElementById('mKind_' + tvIp.replace(/\./g,'_')).value;
  if (!n || !m) { setToast('⚠️ Nhập tên và mã/MAC thiết bị'); return; }
  lockBt(tvIp, m, n, k);
}

function startPair6466(tvIp, name){
  openPairIp = tvIp;
  act({ type: 'atv_pair_start', tvIp }, 'Đang hiện mã PIN 6 số trên ' + name);
  renderTvGrid();
}
function finishPair6466(tvIp, name){
  const el = document.getElementById('pairPin_' + tvIp.replace(/\./g,'_'));
  const pin = (el && el.value || '').trim();
  if (!pin) { setToast('⚠️ Nhập mã 6 ký tự hiện trên màn hình Tivi'); return; }
  openPairIp = '';
  act({ type: 'atv_pair_finish', tvIp, code: pin }, 'Đang xác nhận ghép Remote :6466 → ' + name);
}

function savePin(){
  const p = document.getElementById('newPin').value.trim();
  if (!/^\d{6}$/.test(p)) { setToast('⚠️ Mã PIN phải đúng 6 chữ số'); return; }
  document.getElementById('newPin').value = '';
  act({ type: 'set_web_pin', pin: p }, 'Đã đổi mã PIN thành ' + p);
}

function renderPhones(){
  const box = document.getElementById('phoneChips');
  box.textContent = '';
  phones.forEach(p => {
    const b = document.createElement('button');
    b.className = 'b-sm' + (p.ip === activePhoneIp ? ' b-cyan' : '');
    b.textContent = (p.online ? '🟢 ' : '⚪ ') + (p.model || p.ip) + ' (' + p.ip + ')';
    b.onclick = () => {
      activePhoneIp = p.ip;
      document.getElementById('phoneBadge').textContent = (p.model || p.ip) + ' ▾';
      renderPhones();
      refreshAll();
    };
    box.appendChild(b);
  });
}

function renderTvGrid(){
  const grid = document.getElementById('tvGrid');
  grid.textContent = '';
  document.getElementById('tvCount').textContent = rooms.length + ' Tivi';
  const locks = btData.locks_by_tv || {};
  const bonded = btData.bonded || [];

  rooms.forEach(r => {
    const ip = r.ip;
    const name = r.alias || r.label || r.name || ip;
    const myDevs = locks[ip] || [];
    const card = document.createElement('div');
    card.className = 'card';

    const hdr = document.createElement('div');
    hdr.className = 'tv-hdr';
    const left = document.createElement('div');
    const nm = document.createElement('div');
    nm.className = 'tv-name';
    const dot = document.createElement('span');
    dot.className = 'dot' + (r.reachable ? ' on' : '');
    nm.appendChild(dot);
    nm.appendChild(document.createTextNode(name));
    const sub = document.createElement('div');
    sub.className = 'tv-ip';
    sub.textContent = ip + (r.reachable ? ' · Online' : ' · Đang chờ') + (r.atv_paired ? ' · 🔗 :6466 Đã ghép' : ' · ⚠️ Chưa ghép :6466');
    left.appendChild(nm); left.appendChild(sub);
    hdr.appendChild(left);
    if (!r.atv_paired) {
      const pBtn = document.createElement('button');
      pBtn.className = 'b-sm b-cyan';
      pBtn.textContent = '🔗 Ghép PIN :6466';
      pBtn.onclick = () => startPair6466(ip, name);
      hdr.appendChild(pBtn);
    }
    card.appendChild(hdr);

    if (openPairIp === ip && !r.atv_paired) {
      const pBox = document.createElement('div');
      pBox.className = 'bar';
      pBox.style.marginBottom = '10px';
      const pIn = document.createElement('input');
      pIn.id = 'pairPin_' + ip.replace(/\./g, '_');
      pIn.placeholder = 'Nhập mã 6 ký tự trên màn hình Tivi...';
      const pGo = document.createElement('button');
      pGo.className = 'b-ok b-sm';
      pGo.textContent = '✓ Xác nhận';
      pGo.onclick = () => finishPair6466(ip, name);
      pBox.appendChild(pIn); pBox.appendChild(pGo);
      card.appendChild(pBox);
    }

    const pwr = document.createElement('div');
    pwr.className = 'pwr-row';
    const bOn = document.createElement('button');
    bOn.className = 'b-ok'; bOn.textContent = '☀️ Bật Tivi';
    bOn.onclick = () => wakeTv(ip, name);
    const bOff = document.createElement('button');
    bOff.className = 'b-red'; bOff.textContent = '🔴 Tắt Tivi';
    bOff.onclick = () => offTv(ip, name);
    pwr.appendChild(bOn); pwr.appendChild(bOff);
    card.appendChild(pwr);

    const lbl = document.createElement('div');
    lbl.className = 'sec-lbl';
    lbl.textContent = '🔒 Thiết bị đã khóa riêng (' + myDevs.length + ')';
    card.appendChild(lbl);

    const list = document.createElement('div');
    list.className = 'dev-list';
    if (!myDevs.length) {
      const em = document.createElement('span');
      em.className = 'empty';
      em.textContent = 'Chưa khóa Loa / Remote Bluetooth nào';
      list.appendChild(em);
    } else {
      myDevs.forEach(d => {
        const chip = document.createElement('span');
        chip.className = 'dev-chip';
        chip.appendChild(document.createTextNode(iconKind(d.kind) + ' ' + d.name));
        const x = document.createElement('button');
        x.textContent = '×';
        x.title = 'Gỡ khóa thiết bị';
        x.onclick = () => unlockBt(d.mac, d.name);
        chip.appendChild(x);
        list.appendChild(chip);
      });
    }
    card.appendChild(list);

    const addBtn = document.createElement('button');
    addBtn.style.width = '100%';
    addBtn.className = openPickerIp === ip ? 'b-cyan' : '';
    addBtn.textContent = openPickerIp === ip ? '▲ Đóng danh sách thiết bị Bluetooth' : '➕ Thêm Loa / Remote Bluetooth';
    addBtn.onclick = () => { openPickerIp = (openPickerIp === ip ? '' : ip); renderTvGrid(); };
    card.appendChild(addBtn);

    if (openPickerIp === ip) {
      const pk = document.createElement('div');
      pk.className = 'picker';
      if (!bonded.length) {
        const em = document.createElement('div');
        em.className = 'empty';
        em.textContent = 'Chưa đọc được thiết bị Bluetooth ghép sẵn trên điện thoại (có thể thêm thủ công bên dưới).';
        pk.appendChild(em);
      } else {
        bonded.forEach(d => {
          const row = document.createElement('div');
          row.className = 'bt-opt';
          const info = document.createElement('div');
          info.appendChild(document.createTextNode(iconKind(d.kind) + ' ' + d.name + ' (' + d.mac.slice(-5) + ')'));
          if (d.locked_to_ip && d.locked_to_ip !== ip) {
            const w = document.createElement('span');
            w.className = 'bt-warn';
            w.textContent = '🔒 Đang khóa ở: ' + (d.locked_to_name || d.locked_to_ip);
            info.appendChild(w);
          }
          const btn = document.createElement('button');
          btn.className = d.locked_to_ip === ip ? 'b-sm' : 'b-sm b-cyan';
          btn.textContent = d.locked_to_ip === ip ? '✓ Đang gắn' : (d.locked_to_ip ? 'Chuyển sang đây' : 'Khóa vào Tivi');
          btn.disabled = d.locked_to_ip === ip;
          btn.onclick = () => lockBt(ip, d.mac, d.name, d.kind);
          row.appendChild(info); row.appendChild(btn);
          pk.appendChild(row);
        });
      }
      const idSuf = ip.replace(/\./g, '_');
      const mRow = document.createElement('div');
      mRow.className = 'bar';
      const inN = document.createElement('input'); inN.id = 'mName_' + idSuf; inN.placeholder = 'Tên (vd: Loa Bose)';
      const inM = document.createElement('input'); inM.id = 'mMac_' + idSuf; inM.placeholder = 'MAC/ID (vd: AA:BB:CC:11:22:33)';
      const sel = document.createElement('select'); sel.id = 'mKind_' + idSuf; sel.style.maxWidth = '130px';
      [['SPEAKER','🔊 Loa/Tai nghe'],['REMOTE','🎮 Remote'],['OTHER','📎 Khác']].forEach(([v,t]) => {
        const o = document.createElement('option'); o.value = v; o.textContent = t; sel.appendChild(o);
      });
      const go = document.createElement('button'); go.className = 'b-ok b-sm'; go.textContent = '🔒 Khóa';
      go.onclick = () => addManualBt(ip);
      mRow.appendChild(inN); mRow.appendChild(inM); mRow.appendChild(sel); mRow.appendChild(go);
      pk.appendChild(mRow);
      card.appendChild(pk);
    }

    grid.appendChild(card);
  });
}

async function pollPhones(){
  try {
    const r = await fetch('/hub/phones.json', { cache: 'no-store' });
    if (r.ok) { const j = await r.json(); phones = j.phones || []; renderPhones(); }
  } catch (e) {}
}

async function refreshAll(){
  try {
    const [rr, br] = await Promise.all([
      fetch(apiUrl('/tv/rooms.json'), { cache: 'no-store' }),
      fetch(apiUrl('/bt/devices.json'), { cache: 'no-store' })
    ]);
    if (rr.status === 401 || br.status === 401) { location.reload(); return; }
    if (rr.ok) { const rj = await rr.json(); rooms = rj.rooms || []; }
    if (br.ok) { btData = await br.json(); }
    renderTvGrid();
  } catch (e) {}
}

pollPhones();
refreshAll();
setInterval(refreshAll, 6000);
</script>
</body>
</html>

        """.trimIndent()
    }
}
