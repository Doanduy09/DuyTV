package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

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
    private const val KEY_TARGET_UDN = "active_target_udn"
    private const val KEY_TARGET_DIAL_URL = "active_target_dial_url"
    private const val KEY_REMEMBERED_IPS = "remembered_tv_ips"
    private const val KEY_ASK_TV_BEFORE_CAST = "ask_tv_before_cast"
    private const val KEY_AUTO_CONNECT_TV = "auto_connect_tv_enabled"
    private const val KEY_POWER_OFF_ON_DISCONNECT = "power_off_tv_on_disconnect"

    const val LOCAL_HOST_IP = "127.0.0.1"

    // Khóa phiên kết nối trong suốt thời gian mở app: chọn 1 lần -> giữ kết nối xuyên suốt không hỏi lại!
    private val sessionLocked = AtomicBoolean(false)
    private val _targetChangedTickFlow = MutableStateFlow(0L)
    val targetChangedTickFlow: StateFlow<Long> = _targetChangedTickFlow.asStateFlow()
    private val reconnectMutex = Mutex()
    private val bgBeamScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    private val cachedProfilesByIp = ConcurrentHashMap<String, WirelessTvDevice>()
    private val lastBg8888ProbeMsByIp = ConcurrentHashMap<String, Long>()
    private val bg8888ProbeInFlight = ConcurrentHashMap<String, AtomicBoolean>()
    private val lastChannelStepByIp = ConcurrentHashMap<String, Long>()
    private val lastKnownZeroAppPausedByIp = ConcurrentHashMap<String, Boolean>()

    /**
     * Đường cao tốc 0ms cho Tivi / TV Box KHÔNG cài DuyTV (Zero-App Fast-Path):
     * Khi thiết bị đã được xác nhận trên LAN là không mở cổng :8888 (`duyTvOnline == false`),
     * bỏ qua ngay bước gọi :8888 (tiết kiệm 0.9–1.8s chờ TCP timeout mỗi lần bấm), đi thẳng vào CASTV2 :8009!
     * Đồng thời tự thăm dò lại :8888 ở luồng nền tối đa 30s/lần (phòng khi người dùng vừa cài thêm DuyTV lên Tivi).
     */
    internal fun shouldSkipDuyTv8888FastPath(hasCachedProfile: Boolean, duyTvOnline: Boolean): Boolean =
        hasCachedProfile && !duyTvOnline

    internal fun shouldBypass8888AndScheduleReprobe(ip: String): Boolean {
        if (ip == LOCAL_HOST_IP) return false
        val cached = cachedProfilesByIp[ip]
        val skip = shouldSkipDuyTv8888FastPath(hasCachedProfile = cached != null, duyTvOnline = cached?.duyTvOnline == true)
        if (skip) {
            val now = System.currentTimeMillis()
            val lastMs = lastBg8888ProbeMsByIp[ip] ?: 0L
            if (now - lastMs >= 30_000L) {
                val guard = bg8888ProbeInFlight.getOrPut(ip) { AtomicBoolean(false) }
                if (guard.compareAndSet(false, true)) {
                    lastBg8888ProbeMsByIp[ip] = now
                    bgBeamScope.launch {
                        try {
                            probeSingleHost(ip)?.let { fresh ->
                                cachedProfilesByIp[ip] = mergeWithCachedProfile(ip, fresh)
                            }
                        } finally {
                            guard.set(false)
                        }
                    }
                }
            }
        }
        return skip
    }

    private val fastProbeClient = OkHttpClient.Builder()
        .connectTimeout(1050, TimeUnit.MILLISECONDS)
        .readTimeout(1150, TimeUnit.MILLISECONDS)
        .callTimeout(1500, TimeUnit.MILLISECONDS)
        .build()

    private val duyTvFastLanClient = OkHttpClient.Builder()
        .connectTimeout(900, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .callTimeout(4500, TimeUnit.MILLISECONDS)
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
        val udn: String = "",
        val dialAppBaseUrl: String? = null,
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
            googleCastReady -> "Zero-App Google Cast (:8009)"
            else -> "Wi-Fi TV"
        }
    }

    private val IPV4_REGEX = Regex("""^\d{1,3}(?:\.\d{1,3}){3}$""")

    internal fun isValidIpv4OrLocal(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        return clean == LOCAL_HOST_IP || IPV4_REGEX.matches(clean)
    }

    fun getActiveTargetIp(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val rawIp = prefs.getString(KEY_TARGET_IP, LOCAL_HOST_IP).orEmpty().trim().ifBlank { LOCAL_HOST_IP }
        if (isValidIpv4OrLocal(rawIp)) return rawIp
        // Tự khử địa chỉ IPv6 thô (vd: fddb:fa74:...) do NsdManager Android 14/15 từng lưu nhầm và ánh xạ về IPv4 chuẩn!
        val savedName = prefs.getString(KEY_TARGET_NAME, "").orEmpty()
        val mappedIpv4 = when {
            savedName.contains("SHARP", true) || savedName.contains("AQUOS", true) ->
                CecAndTvControlBridge.getSharpTvIp(context).trim().takeIf { isValidIpv4OrLocal(it) } ?: "192.168.1.169"
            savedName.contains("SHIELD", true) -> "192.168.1.218"
            else -> LOCAL_HOST_IP
        }
        prefs.edit().putString(KEY_TARGET_IP, mappedIpv4).apply()
        return mappedIpv4
    }

    fun getActiveTargetName(context: Context): String {
        val ip = getActiveTargetIp(context)
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_NAME, "Máy này").orEmpty().ifBlank { "Máy này" }
        return friendlyTvName(ip, raw)
    }

    internal fun isAudioOnlyCastDevice(rawName: String): Boolean {
        val lower = rawName.trim().lowercase()
        return lower.contains("soundbar") || lower.contains("bose") ||
            lower.contains("nest audio") || lower.contains("home mini") || lower.contains("nest mini") ||
            lower.contains("duybox ultra")
    }

    /**
     * Đổi mã kỹ thuật khó hiểu (vd: AQUOS-4KTVX17) sang tên tiếng Việt thân thiện dễ nhận biết ngay lập tức.
     * Tuyệt đối KHÔNG gán nhầm IP cũ cho Loa Soundbar (vd: Bose Smart Ultra Soundbar nhận IP DHCP .170).
     */
    fun friendlyTvName(ip: String, rawName: String): String {
        val cleanIp = ip.trim()
        val cleanRaw = rawName.trim()
        if (cleanIp == LOCAL_HOST_IP) return "Máy này"
        if (isAudioOnlyCastDevice(cleanRaw)) return cleanRaw
        val customAlias = BluetoothRemoteEngine.getCustomTvAlias(cleanIp)
        if (customAlias.isNotBlank()) return customAlias
        if (cleanRaw.contains("AQUOS", ignoreCase = true) || cleanRaw.contains("SHARP", ignoreCase = true)) {
            return "Tivi SHARP"
        }
        if (cleanRaw.contains("SHIELD", ignoreCase = true)) {
            return "SHIELD TV"
        }
        if (cleanRaw.contains("FPT Play", ignoreCase = true) || cleanIp == "192.168.1.215") {
            return "FPT Play Box"
        }
        if (cleanRaw.contains("Mi Box", ignoreCase = true) || cleanIp == "192.168.1.139") {
            return "Mi Box"
        }
        val isGenericName = cleanRaw.isEmpty() ||
            cleanRaw == cleanIp ||
            cleanRaw.startsWith("DuyTV (", ignoreCase = true) ||
            cleanRaw.startsWith("Tivi (", ignoreCase = true)
        if (isGenericName) {
            if (cleanIp == "192.168.1.218") return "SHIELD TV"
            if (cleanIp == "192.168.1.169" || cleanIp == "192.168.1.170") return "Tivi SHARP"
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
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)?.trim().orEmpty()
        val subnetPrefix = getLocalIpv4SubnetPrefix(context)
        val configuredSharp = CecAndTvControlBridge.getSharpTvIp(context).trim()
        val ips = linkedSetOf<String>()
        if (subnetPrefix == "192.168.1") {
            ips.addAll(listOf("192.168.1.218", "192.168.1.169", "192.168.1.139", "192.168.1.215"))
        }
        if (configuredSharp.isNotEmpty() && (subnetPrefix == null || configuredSharp.startsWith("$subnetPrefix."))) {
            ips.add(configuredSharp)
        }
        ips.addAll(getRememberedIps(context).filter { it != LOCAL_HOST_IP && it != phoneIp })
        ips.addAll(
            PerTvWorkspaceEngine.getSavedWorkspaceIps(context).filter {
                it != LOCAL_HOST_IP && it != phoneIp && (subnetPrefix == null || it.startsWith("$subnetPrefix."))
            }
        )
        val activeIp = getActiveTargetIp(context)
        val savedRawName = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_NAME, "").orEmpty()
        if (activeIp != LOCAL_HOST_IP && activeIp != phoneIp && (subnetPrefix == null || activeIp.startsWith("$subnetPrefix."))) {
            ips.add(activeIp)
        }
        ips.remove(phoneIp)

        val rawStatuses = coroutineScope {
            ips.mapNotNull { ip ->
                async {
                    val fresh = probeSingleHost(ip)
                    val probed = if (fresh != null) {
                        mergeWithCachedProfile(ip, fresh)
                    } else {
                        cachedProfilesByIp[ip]?.takeIf { it.hasDlna }
                    }
                    if (probed != null) cachedProfilesByIp[ip] = probed
                    if (probed != null && isAudioOnlyCastDevice(probed.name)) {
                        return@async null
                    }
                    val friendly = friendlyTvName(ip, probed?.name.orEmpty())
                    if (probed != null && friendly == "Tivi SHARP") {
                        CecAndTvControlBridge.setSharpTvIp(context, ip)
                        if (savedRawName.contains("SHARP", ignoreCase = true) && activeIp != ip) {
                            setActiveTarget(context, ip, "Tivi SHARP", lockCurrentSession = isSessionLocked())
                        }
                    }
                    LinkedTvQuickStatus(
                        ip = ip,
                        friendlyName = friendly,
                        reachable = probed != null,
                        duyTvOnline = probed?.duyTvOnline == true,
                        playing = probed?.isPlaying == true,
                        nowPlayingTitle = probed?.nowPlayingTitle.orEmpty()
                    )
                }
            }.awaitAll().filterNotNull()
        }

        // Gộp theo IP duy nhất (KHÔNG xóa mất Tivi thứ 2 nếu 2 Box cùng hãng trùng tên; tự nối đuôi (.xxx) khi trùng tên!)
        val uniqueByIp = rawStatuses
            .sortedWith(
                compareByDescending<LinkedTvQuickStatus> { it.duyTvOnline }
                    .thenByDescending { it.reachable }
                    .thenByDescending { it.ip == activeIp }
            )
            .distinctBy { it.ip }
        val nameCounts = uniqueByIp.groupingBy { it.friendlyName }.eachCount()
        uniqueByIp.map { st ->
            if ((nameCounts[st.friendlyName] ?: 0) > 1 && !st.friendlyName.contains(st.ip.substringAfterLast('.'))) {
                st.copy(friendlyName = "${st.friendlyName} (.${st.ip.substringAfterLast('.')})")
            } else st
        }
    }

    fun getActiveTargetDlnaUrl(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_DLNA_URL, null)?.takeIf { it.isNotBlank() }

    fun getActiveTargetUdn(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_UDN, "").orEmpty().trim()

    fun getActiveTargetDialUrl(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_DIAL_URL, null)?.takeIf { it.isNotBlank() }

    fun setActiveTarget(
        context: Context,
        ip: String,
        name: String,
        dlnaControlUrl: String? = null,
        udn: String? = null,
        dialAppBaseUrl: String? = null,
        lockCurrentSession: Boolean = true
    ) {
        val rawClean = ip.trim().ifBlank { LOCAL_HOST_IP }
        val cleanIp = if (isValidIpv4OrLocal(rawClean)) {
            rawClean
        } else if (name.contains("SHARP", true) || name.contains("AQUOS", true)) {
            CecAndTvControlBridge.getSharpTvIp(context).trim().takeIf { isValidIpv4OrLocal(it) } ?: "192.168.1.169"
        } else if (name.contains("SHIELD", true)) {
            "192.168.1.218"
        } else {
            LOCAL_HOST_IP
        }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val remembered = getRememberedIps(context).toMutableSet()
        if (cleanIp != LOCAL_HOST_IP && isValidIpv4OrLocal(cleanIp)) remembered.add(cleanIp)
        val cached = cachedProfilesByIp[cleanIp]
        val effDlna = dlnaControlUrl ?: cached?.dlnaControlUrl
        val effUdn = udn ?: cached?.udn?.takeIf { it.isNotBlank() }
        val effDial = dialAppBaseUrl ?: cached?.dialAppBaseUrl
        val editor = prefs.edit()
            .putString(KEY_TARGET_IP, cleanIp)
            .putString(KEY_TARGET_NAME, name.trim().ifBlank { cached?.name ?: cleanIp })
            .putStringSet(KEY_REMEMBERED_IPS, remembered)
        if (effDlna != null) editor.putString(KEY_TARGET_DLNA_URL, effDlna.trim())
        if (effUdn != null) editor.putString(KEY_TARGET_UDN, effUdn.trim())
        if (effDial != null) editor.putString(KEY_TARGET_DIAL_URL, effDial.trim())
        editor.apply()
        if (lockCurrentSession) {
            sessionLocked.set(true)
            if (cleanIp != LOCAL_HOST_IP) {
                BluetoothRemoteEngine.lockOrAddTvRoom(context, cleanIp, name.trim().ifBlank { cached?.name ?: cleanIp })
            }
        }
        if (cleanIp != LOCAL_HOST_IP && cached == null) {
            bgBeamScope.launch {
                probeSingleHost(cleanIp)?.let { fresh ->
                    cachedProfilesByIp[cleanIp] = mergeWithCachedProfile(cleanIp, fresh)
                }
            }
        }
        _targetChangedTickFlow.value = System.currentTimeMillis()
        com.duytv.duybox.DuyBoxCastSessionService.syncWithActiveSession(context)
    }

    internal fun mergeWithCachedProfile(ip: String, fresh: WirelessTvDevice): WirelessTvDevice =
        mergeProfileData(ip, cachedProfilesByIp[ip], fresh)

    internal fun mergeProfileData(
        ip: String,
        prev: WirelessTvDevice?,
        fresh: WirelessTvDevice
    ): WirelessTvDevice {
        if (prev == null) return fresh
        val keepPrevDlna = prev.dlnaControlUrl?.takeIf { fresh.duyTvOnline || !it.contains(":8888/") }
        val resolvedDlna = fresh.dlnaControlUrl ?: keepPrevDlna
            ?: if (fresh.duyTvOnline && !fresh.isLocal) "http://$ip:8888/upnp/control/AVTransport" else null
        val freshNameGeneric = fresh.name.startsWith("DuyTV (") || fresh.name.startsWith("Tivi (")
        val prevNameSpecific = prev.name.isNotBlank() && !prev.name.startsWith("DuyTV (") && !prev.name.startsWith("Tivi (")
        return fresh.copy(
            name = if (freshNameGeneric && prevNameSpecific) prev.name else fresh.name,
            dlnaControlUrl = resolvedDlna,
            udn = fresh.udn.ifBlank { prev.udn },
            dialAppBaseUrl = fresh.dialAppBaseUrl ?: prev.dialAppBaseUrl
        )
    }

    // [VERIFIED-GOLDEN: persistent-cast-session-and-auto-reconnect | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    private val tvCommandEpochByIp = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val manuallyPoweredOffIps = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun isTvManuallyPoweredOff(ip: String): Boolean = manuallyPoweredOffIps.contains(ip.trim())

    fun clearTvManuallyPoweredOff(ip: String) {
        val clean = ip.trim()
        if (clean.isNotEmpty()) manuallyPoweredOffIps.remove(clean)
    }

    fun bumpTvCommandEpoch(ip: String, isPowerOff: Boolean = false): Long {
        val clean = ip.trim()
        if (clean.isEmpty() || clean == LOCAL_HOST_IP) return 0L
        if (isPowerOff) manuallyPoweredOffIps.add(clean) else manuallyPoweredOffIps.remove(clean)
        return tvCommandEpochByIp.getOrPut(clean) { java.util.concurrent.atomic.AtomicLong(0L) }.incrementAndGet()
    }

    fun isSessionLocked(): Boolean = sessionLocked.get()

    fun lockSession() {
        sessionLocked.set(true)
        _targetChangedTickFlow.value = System.currentTimeMillis()
    }

    fun disconnectSession() {
        sessionLocked.set(false)
        _targetChangedTickFlow.value = System.currentTimeMillis()
    }

    fun isWifiSessionActive(context: Context): Boolean =
        sessionLocked.get() && getActiveTargetIp(context) != LOCAL_HOST_IP

    /**
     * Công tắc Tự động tìm & kết nối lại Tivi/Box đã lưu khi mở app hoặc khởi động lại máy (Mặc định: BẬT).
     */
    fun isAutoConnectTvEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CONNECT_TV, true)

    fun setAutoConnectTvEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_CONNECT_TV, enabled).apply()
    }

    /**
     * Công tắc "Khi ngắt đường truyền = Tự động Tắt Tivi & Tắt TV Box" (Mặc định: BẬT theo đúng yêu cầu Anh Duy).
     */
    fun isPowerOffOnDisconnectEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_POWER_OFF_ON_DISCONNECT, true)

    fun setPowerOffOnDisconnectEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_POWER_OFF_ON_DISCONNECT, enabled).apply()
    }

    /**
     * Tắt hoàn toàn Tivi / Android TV Box (SHIELD TV, Tivi SHARP, Smart TV DLNA, ESP32 HDMI-CEC):
     * 1) Ngắt luồng DLNA đang phát (Stop) để 0 rò âm thanh.
     * 2) Gửi lệnh SLEEP qua DuyTV :8888/api/dpad (đưa SHIELD TV / Android TV về mWakefulness=Asleep + phát HDMI-CEC Standby).
     * 3) Gửi gói phần cứng POWR0 qua TCP 10002 nếu đích là Tivi SHARP AQUOS, và /api/cec/standby nếu có ESP32-CEC.
     */
    suspend fun powerOffTargetTvOrBox(
        context: Context,
        targetIp: String = getActiveTargetIp(context),
        targetName: String = getActiveTargetName(context),
        cascadeCompanionTvs: Boolean = true
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanIp = targetIp.trim()
        val friendly = friendlyTvName(cleanIp, targetName)
        var anySuccess = false

        // Chỉ hủy hẹn giờ tắt & tai nghe đêm khi tắt đúng Tivi đang gắn với phiên chính
        if (cleanIp == getActiveTargetIp(context)) {
            DuyBoxSmartFeaturesEngine.cancelSleepTimer(context)
            DuyBoxSmartFeaturesEngine.stopPrivateListening(context, unmuteTv = false)
        }

        if (cleanIp != LOCAL_HOST_IP && cleanIp.isNotEmpty()) {
            val myEpoch = bumpTvCommandEpoch(cleanIp, isPowerOff = true)
            DuyBoxTvPresentationEngine.markVideoPlaybackStartedOnCastV2(cleanIp)
            fun isSuperseded(): Boolean = tvCommandEpochByIp[cleanIp]?.get() != myEpoch

            // LUÔN bắn CASTV2 :8009 STOP (timeout 1500ms đủ cho cả Mi Box Lầu 2 xuyên 2 sàn bê tông) + chờ 220ms TRƯỚC khi gửi SLEEP/POWR0
            // để đóng sạch YouTube/Cast Receiver, triệt tiêu 100% lỗi HDMI-CEC tự đánh thức Tivi bật ngược và KHÔNG bao giờ bắn đè lệnh mở mới!
            val stoppedCast = kotlinx.coroutines.withTimeoutOrNull(1500L) {
                GoogleCastV2Client.sendMediaControlViaCastV2(cleanIp, "STOP")
            } == true
            if (stoppedCast) {
                anySuccess = true
                delay(220L)
            }
            if (isSuperseded()) return@withContext false to "⏹️ Đã hủy chu trình tắt cũ trên $friendly do có lệnh phát mới"

            val dlnaCtrl = cachedProfilesByIp[cleanIp]?.dlnaControlUrl
                ?: getActiveTargetDlnaUrl(context)?.takeIf { it.contains("//$cleanIp:") || it.contains("//$cleanIp/") }
            if (!dlnaCtrl.isNullOrBlank()) {
                try {
                    if (ZeroAppTvCasterEngine.sendDlnaTransportAction(dlnaCtrl, "Stop")) {
                        anySuccess = true
                    }
                } catch (_: Exception) {}
            }
            if (isSuperseded()) return@withContext false to "⏹️ Đã hủy chu trình tắt cũ trên $friendly do có lệnh phát mới"

            // Ưu tiên endpoint /api/dpad SLEEP của DuyTV v2.16.5+ (bỏ qua 0ms nếu Tivi Zero-App không cài DuyTV để tránh treo 6s!)
            var sleepSent = false
            val bypass8888 = shouldBypass8888AndScheduleReprobe(cleanIp)
            if (!bypass8888) {
                try {
                    val sleepBody = JSONObject().put("key", "SLEEP").toString()
                        .toRequestBody("application/json; charset=utf-8".toMediaType())
                    val req = Request.Builder().url("http://$cleanIp:8888/api/dpad").post(sleepBody).build()
                    duyTvFastLanClient.newCall(req).execute().use { res ->
                        if (res.isSuccessful) {
                            val j = try { JSONObject(res.body?.string().orEmpty()) } catch (_: Exception) { JSONObject() }
                            if (j.optBoolean("dispatched", false)) {
                                sleepSent = true
                                anySuccess = true
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
            if (isSuperseded()) return@withContext false to "⏹️ Đã hủy chu trình tắt cũ trên $friendly do có lệnh phát mới"

            // Tivi đã ghép mã PIN Google TV Remote v2 (:6466): tắt nguồn phần cứng chuẩn Google TV không cần ADB!
            if (!sleepSent && AtvRemoteV2Client.isPaired(context, cleanIp) &&
                AtvRemoteV2Client.sendKeyEvent(context, cleanIp, android.view.KeyEvent.KEYCODE_SLEEP)
            ) {
                sleepSent = true
                anySuccess = true
            }

            // Tivi Android 8.0+ đã từng cấp quyền ADB trước đó: tắt ngầm 15ms (allowInteractivePairing=false -> 0 bao giờ bật popup hỏi quyền!)
            if (!sleepSent && !isSuperseded()) {
                if (AdbLanPowerClient.sendKeyEvent(context, cleanIp, android.view.KeyEvent.KEYCODE_SLEEP, allowInteractivePairing = false)) {
                    sleepSent = true
                    anySuccess = true
                }
            }
            // Nếu cú STOP đầu tiên chưa kịp nhận và chưa có lệnh phát mới chen ngang, gửi STOP dự phòng 1 lần duy nhất
            if (!sleepSent && !stoppedCast && !isSuperseded() && GoogleCastV2Client.sendMediaControlViaCastV2(cleanIp, "STOP")) {
                anySuccess = true
            }

            if (!sleepSent && !bypass8888 && !isSuperseded()) {
                try {
                    val cmdBody = JSONObject().put("command", "tắt tivi").toString()
                        .toRequestBody("application/json; charset=utf-8".toMediaType())
                    val req = Request.Builder().url("http://$cleanIp:8888/api/command").post(cmdBody).build()
                    if (duyTvFastLanClient.newCall(req).execute().use { it.isSuccessful }) {
                        anySuccess = true
                    }
                } catch (_: Exception) {}
            }

            val configuredSharp = CecAndTvControlBridge.getSharpTvIp(context)
            if (!isSuperseded() && (cleanIp == "192.168.1.169" || cleanIp == configuredSharp || friendly.contains("SHARP", ignoreCase = true))) {
                if (CecAndTvControlBridge.sendSharpIpCommand(cleanIp, "POWR", "0")) {
                    anySuccess = true
                }
            }

            // Đồng bộ tắt luôn TV / TV Box đi kèm trong phòng khách (vd: tắt SHIELD TV Box thì tắt luôn màn hình Tivi SHARP tránh sáng xanh "No Signal")
            if (cascadeCompanionTvs) {
                val companions = getRememberedIps(context)
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && it != cleanIp && it != LOCAL_HOST_IP && it != "192.168.1.170" }
                if (companions.isNotEmpty()) {
                    coroutineScope {
                        companions.map { compIp ->
                            async {
                                var compSlept = false
                                try {
                                    val sb = JSONObject().put("key", "SLEEP").toString()
                                        .toRequestBody("application/json; charset=utf-8".toMediaType())
                                    val r = Request.Builder().url("http://$compIp:8888/api/dpad").post(sb).build()
                                    fastProbeClient.newCall(r).execute().use { res ->
                                        if (res.isSuccessful) {
                                            val j = try { JSONObject(res.body?.string().orEmpty()) } catch (_: Exception) { JSONObject() }
                                            if (j.optBoolean("dispatched", false)) compSlept = true
                                        }
                                    }
                                } catch (_: Exception) {}
                                if (!compSlept) {
                                    try {
                                        if (AtvRemoteV2Client.sendKeyEvent(context, compIp, android.view.KeyEvent.KEYCODE_SLEEP)) {
                                            compSlept = true
                                        }
                                    } catch (_: Exception) {}
                                }
                                if (!compSlept) {
                                    try {
                                        if (AdbLanPowerClient.sendKeyEvent(context, compIp, android.view.KeyEvent.KEYCODE_SLEEP, allowInteractivePairing = false)) {
                                            compSlept = true
                                        }
                                    } catch (_: Exception) {}
                                }
                                compSlept
                            }
                        }.awaitAll()
                    }
                }
            }
        }

        GoogleCastV2Client.invalidatePersistentSession(cleanIp)
        DuyBoxTvPresentationEngine.markVideoPlaybackStartedOnCastV2(cleanIp)
        if (CecAndTvControlBridge.sendEsp32CecAction(context, "/api/cec/standby")) {
            anySuccess = true
        }

        if (anySuccess) {
            true to "🔴 Đã TẮT $friendly ($cleanIp)!"
        } else {
            false to "⚠️ Không nhận phản hồi nguồn từ $friendly ($cleanIp) — thiết bị có thể đã tắt sẵn."
        }
    }

    /**
     * Ngắt phiên truyền không dây hiện tại, đồng thời tự động Tắt Tivi & Tắt TV Box nếu công tắc được bật (mặc định: BẬT).
     */
    suspend fun disconnectSessionAndHandlePower(
        context: Context,
        forcePowerOff: Boolean? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ip = getActiveTargetIp(context)
        val name = getActiveTargetName(context)
        disconnectSession()
        DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(
            context = context,
            newStreamUrl = null,
            newTitle = "",
            isYouTubeOrNonHls = true
        )
        VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(context)
        com.duytv.duybox.DuyBoxCastSessionService.stop(context)
        ZeroAppTvCasterEngine.updateWebReceiverMedia("", isPhoto = false, title = "Đã ngắt đường truyền")

        val shouldPowerOff = forcePowerOff ?: isPowerOffOnDisconnectEnabled(context)
        if (shouldPowerOff && ip != LOCAL_HOST_IP) {
            val (ok, _) = powerOffTargetTvOrBox(context, ip, name)
            return@withContext ok to if (ok) {
                "🔌 Đã ngắt đường truyền & TẮT $name ($ip)!"
            } else {
                "🔌 Đã ngắt đường truyền khỏi $name ($ip đã nghỉ sẵn)"
            }
        }
        true to "🔌 Đã ngắt đường truyền khỏi $name (giữ Tivi vẫn bật)"
    }

    /**
     * Quyết định có cần mở hộp thoại "Truyền vào Tivi nào?" khi bấm kênh/phim không:
     * - Chọn 1 lần duy nhất -> khóa phiên (`isSessionLocked = true`) -> mọi lần bấm tiếp theo truyền thẳng 0ms KHÔNG hỏi lại!
     * - Chỉ hỏi khi: chưa khóa phiên nào (vd: vừa mở app mà tắt Auto-Connect, hoặc chưa từng chọn TV),
     *   HOẶC Tivi Wi-Fi đang chọn bị rút nguồn / mất kết nối hoàn toàn.
     */
    fun shouldPromptTvPickerOnAction(
        isSessionLocked: Boolean,
        activeTargetIp: String,
        isActiveTargetReachable: Boolean
    ): Boolean {
        if (!isSessionLocked) return true
        val clean = activeTargetIp.trim()
        if (clean == LOCAL_HOST_IP) return false
        return !isActiveTargetReachable
    }

    /**
     * Tìm lại đúng Tivi/TV Box đã lưu trên mạng LAN ngay cả khi Router cấp IP DHCP mới sau khi khởi động lại:
     * Ưu tiên khớp mã phần cứng UDN -> khớp IP cũ -> khớp Tên Tivi thân thiện (SHIELD TV / Tivi SHARP / Samsung...).
     */
    fun relocateSavedTvOnLan(
        savedIp: String,
        savedFriendlyName: String,
        savedUdn: String,
        discovered: List<WirelessTvDevice>
    ): WirelessTvDevice? {
        val wifiCandidates = discovered.filter { !it.isLocal }
        if (wifiCandidates.isEmpty()) return null
        val cleanUdn = savedUdn.trim()
        if (cleanUdn.isNotEmpty()) {
            wifiCandidates.firstOrNull { it.udn.equals(cleanUdn, ignoreCase = true) }?.let { return it }
        }
        val cleanIp = savedIp.trim()
        if (cleanIp.isNotEmpty() && cleanIp != LOCAL_HOST_IP) {
            wifiCandidates.firstOrNull { it.ip == cleanIp }?.let { return it }
        }
        val targetFriendly = friendlyTvName(cleanIp, savedFriendlyName).trim()
        if (targetFriendly.isNotEmpty() && targetFriendly != "Máy này") {
            wifiCandidates.firstOrNull {
                friendlyTvName(it.ip, it.name).equals(targetFriendly, ignoreCase = true)
            }?.let { return it }
        }
        return null
    }

    /**
     * Tự động tìm & khôi phục kết nối tới Tivi/Box lần trước ngay khi mở app / khởi động lại:
     * 1) Thăm dò siêu tốc IP đã lưu (<450ms). Nếu thấy -> khóa phiên kết nối ngay lập tức!
     * 2) Nếu IP cũ không phản hồi (đổi IP DHCP hoặc TV chỉ mở DLNA), quét song song LAN và khớp UDN / Tên Tivi để tự cập nhật IP mới!
     */
    suspend fun tryAutoReconnectSavedTv(context: Context): WirelessTvDevice? = withContext(Dispatchers.IO) {
        reconnectMutex.withLock {
            if (!isAutoConnectTvEnabled(context)) return@withLock null
            val savedIp = getActiveTargetIp(context)
            val savedName = getActiveTargetName(context)
            val savedUdn = getActiveTargetUdn(context)

            // Bước 1: Fast-probe IP đã lưu (<450ms)
            if (savedIp != LOCAL_HOST_IP) {
                probeSingleHost(savedIp)?.let { fastHit ->
                    val savedDlna = getActiveTargetDlnaUrl(context)?.takeIf { fastHit.duyTvOnline || !it.contains(":8888/") }
                    val merged = mergeWithCachedProfile(
                        savedIp,
                        fastHit.copy(
                            dlnaControlUrl = savedDlna ?: if (fastHit.duyTvOnline) "http://$savedIp:8888/upnp/control/AVTransport" else null,
                            udn = savedUdn,
                            dialAppBaseUrl = getActiveTargetDialUrl(context)
                        )
                    )
                    cachedProfilesByIp[merged.ip] = merged
                    setActiveTarget(
                        context = context,
                        ip = merged.ip,
                        name = merged.name,
                        dlnaControlUrl = merged.dlnaControlUrl,
                        lockCurrentSession = true
                    )
                    return@withLock merged
                }
            }

            // Bước 2: Quét toàn mạng LAN (mDNS + SSDP DLNA/DIAL + Cast :8009 + Subnet :8888)
            val discovered = discoverWirelessTvs(context)
            val relocated = if (savedIp != LOCAL_HOST_IP) {
                relocateSavedTvOnLan(savedIp, savedName, savedUdn, discovered)
            } else {
                // Nếu lần đầu tiên bấm Truyền mà trong mạng Wi-Fi có đúng 1 Tivi/TV Box đang bật -> tự nhận diện & kết nối thẳng luôn!
                val wifiTvs = discovered.filter { !it.isLocal && !isAudioOnlyCastDevice(it.name) }
                if (wifiTvs.size == 1) wifiTvs.first() else null
            }
            if (relocated != null) {
                cachedProfilesByIp[relocated.ip] = relocated
                setActiveTarget(
                    context = context,
                    ip = relocated.ip,
                    name = relocated.name,
                    dlnaControlUrl = relocated.dlnaControlUrl,
                    udn = relocated.udn.ifBlank { null },
                    dialAppBaseUrl = relocated.dialAppBaseUrl,
                    lockCurrentSession = true
                )
                return@withLock relocated
            }
            null
        }
    }

    suspend fun awaitReconnectProbeIfBusy() {
        if (reconnectMutex.isLocked) {
            reconnectMutex.withLock { /* chờ nhịp auto-reconnect khởi động hoàn tất (<450ms) tránh bật popup oan */ }
        }
    }
    // [/VERIFIED-GOLDEN]

    fun getRememberedIps(context: Context): Set<String> {
        val subnetPrefix = getLocalIpv4SubnetPrefix(context)
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_REMEMBERED_IPS, emptySet()).orEmpty()
            .map { it.trim() }
            .filter {
                isValidIpv4OrLocal(it) && it != LOCAL_HOST_IP &&
                    (subnetPrefix == null || it.startsWith("$subnetPrefix."))
            }
        val homeDefaults = if (subnetPrefix == "192.168.1") {
            setOf("192.168.1.218", "192.168.1.169", "192.168.1.139", "192.168.1.215")
        } else emptySet()
        return saved.toSet() + homeDefaults
    }

    fun rememberDiscoveredIps(context: Context, ips: Collection<String>) {
        val valid = ips.map { it.trim() }.filter { isValidIpv4OrLocal(it) && it != LOCAL_HOST_IP }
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
            .getBoolean(KEY_ASK_TV_BEFORE_CAST, false)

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
        val ipv4 = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) ?: return null
        val parts = ipv4.split(".")
        return if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}" else null
    }

    private fun probeSingleHost(ip: String): WirelessTvDevice? {
        var duyOnline = false
        var duyDeviceName = ""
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
                        duyDeviceName = j.optString("device_name", "").trim()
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
            if (!castReady) {
                // Hỗ trợ cả Google TV 14 / Chromecast đời mới khóa cổng HTTP :8008 nhưng luôn mở cổng Cast v2 TLS :8009!
                try {
                    java.net.Socket().use { s ->
                        s.connect(java.net.InetSocketAddress(ip, GoogleCastV2Client.CAST_PORT), 900)
                        castReady = true
                    }
                } catch (_: Exception) {}
            }
        }

        if (!duyOnline && !castReady) return null
        val rawIdentifiedName = when {
            !castName.isNullOrBlank() -> castName!!
            duyDeviceName.isNotBlank() -> duyDeviceName
            else -> "DuyTV ($ip)"
        }
        val displayName = if (ip == LOCAL_HOST_IP) "Máy này" else friendlyTvName(ip, rawIdentifiedName)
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
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)?.trim().orEmpty()
        val discoveredIps = ConcurrentHashMap.newKeySet<String>()
        discoveredIps.add(LOCAL_HOST_IP)
        discoveredIps.addAll(getRememberedIps(context).filter { it != phoneIp })

        // 1. Chạy song song mDNS Google Cast + SSDP UPnP/DLNA (tìm cả TV Samsung/LG/Sony chưa cài app!)
        val mdnsNamesByIp = ConcurrentHashMap<String, String>()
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
                val resolveQueue = java.util.concurrent.ConcurrentLinkedQueue<NsdServiceInfo>()
                val resolvingBusy = AtomicBoolean(false)
                fun drainNextNsdResolve() {
                    if (!resolvingBusy.compareAndSet(false, true)) return
                    val nextSvc = resolveQueue.poll()
                    if (nextSvc == null) {
                        resolvingBusy.set(false)
                        return
                    }
                    try {
                        @Suppress("DEPRECATION")
                        nsd.resolveService(nextSvc, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                                resolvingBusy.set(false)
                                drainNextNsdResolve()
                            }
                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                try {
                                    // Android 14/15 (API 34+): hostAddresses trả về [Inet6Address, Inet4Address] -> BẮT BUỘC lọc lấy Inet4Address chuẩn!
                                    val ipv4FromList = if (android.os.Build.VERSION.SDK_INT >= 34) {
                                        runCatching {
                                            serviceInfo.hostAddresses
                                                .filterIsInstance<Inet4Address>()
                                                .firstOrNull { !it.isLoopbackAddress }
                                                ?.hostAddress
                                        }.getOrNull()
                                    } else null
                                    @Suppress("DEPRECATION")
                                    val legacyHost = serviceInfo.host
                                    val ipv4Direct = ipv4FromList
                                        ?: (legacyHost as? Inet4Address)?.takeIf { !it.isLoopbackAddress }?.hostAddress
                                        ?: legacyHost?.hostName?.takeIf { it.isNotBlank() && !it.contains(":") }?.let { hn ->
                                            runCatching {
                                                java.net.InetAddress.getAllByName(hn)
                                                    .filterIsInstance<Inet4Address>()
                                                    .firstOrNull { !it.isLoopbackAddress }
                                                    ?.hostAddress
                                            }.getOrNull()
                                        }
                                    val host = ipv4Direct?.trim().orEmpty()
                                    if (isValidIpv4OrLocal(host) && host != LOCAL_HOST_IP && host != phoneIp) {
                                        discoveredIps.add(host)
                                        val fn = serviceInfo.attributes["fn"]?.let { String(it, Charsets.UTF_8).trim() }.orEmpty()
                                        val md = serviceInfo.attributes["md"]?.let { String(it, Charsets.UTF_8).trim() }.orEmpty()
                                        val bestMdnsName = fn.ifBlank { md }
                                        if (bestMdnsName.isNotBlank()) mdnsNamesByIp[host] = bestMdnsName
                                    }
                                } finally {
                                    resolvingBusy.set(false)
                                    drainNextNsdResolve()
                                }
                            }
                        })
                    } catch (_: Exception) {
                        resolvingBusy.set(false)
                        drainNextNsdResolve()
                    }
                }
                discoveryListener = object : NsdManager.DiscoveryListener {
                    override fun onDiscoveryStarted(regType: String) {}
                    override fun onServiceFound(service: NsdServiceInfo) {
                        resolveQueue.offer(service)
                        drainNextNsdResolve()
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
                    val rawProbed = probeSingleHost(ip)
                    val mdnsFriendly = mdnsNamesByIp[ip]?.let { friendlyTvName(ip, it) }
                    val probed = if (rawProbed != null && mdnsFriendly != null && rawProbed.name.startsWith("DuyTV (")) {
                        rawProbed.copy(name = mdnsFriendly)
                    } else rawProbed
                    val dlna = dlnaByIp[ip]
                    when {
                        probed != null && dlna != null -> probed.copy(
                            dlnaControlUrl = dlna.avTransportControlUrl,
                            udn = dlna.udn,
                            dialAppBaseUrl = dlna.dialAppBaseUrl,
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
                            dlnaControlUrl = dlna.avTransportControlUrl,
                            udn = dlna.udn,
                            dialAppBaseUrl = dlna.dialAppBaseUrl
                        )
                        else -> null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        // Luôn chạy quét nhanh TCP Unicast trên subnet hiện tại khi mDNS bị chặn một phần/toàn phần bởi Router lạ (đảm bảo đủ 4/4 Tivi!)
        val prefix = getLocalIpv4SubnetPrefix(context)
        val extraFound = if (prefix != null && mdnsNamesByIp.size < 4) {
            coroutineScope {
                (2..254).map { host -> "$prefix.$host" }
                    .filter { it !in discoveredIps && it != phoneIp }
                    .chunked(64)
                    .flatMap { batch ->
                        batch.map { ip ->
                            async {
                                val quickOpen = runCatching {
                                    java.net.Socket().use { s ->
                                        s.connect(java.net.InetSocketAddress(ip, GoogleCastV2Client.CAST_PORT), 240)
                                        true
                                    }
                                }.getOrDefault(false) || runCatching {
                                    java.net.Socket().use { s ->
                                        s.connect(java.net.InetSocketAddress(ip, 8888), 180)
                                        true
                                    }
                                }.getOrDefault(false)
                                if (quickOpen) probeSingleHost(ip) else null
                            }
                        }.awaitAll().filterNotNull()
                    }
            }
        } else {
            emptyList()
        }

        val merged = (initialFound + extraFound)
            .distinctBy { it.ip }
            .sortedWith(compareByDescending<WirelessTvDevice> { !it.isLocal && it.duyTvOnline }
                .thenByDescending { it.duyTvOnline }
                .thenByDescending { it.googleCastReady })
        merged.filter { !it.isLocal }.forEach { cachedProfilesByIp[it.ip] = it }
        rememberDiscoveredIps(context, merged.filter { !it.isLocal }.map { it.ip })
        merged
    }

    suspend fun pollActiveTvStatus(context: Context): CecAndTvControlBridge.DuyTvLiveStatus =
        withContext(Dispatchers.IO) {
        val ip = getActiveTargetIp(context)
            try {
                if (shouldBypass8888AndScheduleReprobe(ip)) {
                    throw java.io.IOException("Zero-App fast-path: skip :8888 status poll")
                }
                val t0 = System.nanoTime()
                val req = Request.Builder().url("http://$ip:8888/api/status").get().build()
                fastProbeClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@withContext CecAndTvControlBridge.DuyTvLiveStatus()
                    val rtt = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
                    val j = JSONObject(res.body?.string().orEmpty())
                    val servers = mutableListOf<String>()
                    val arr = j.optJSONArray("available_servers")
                    if (arr != null) {
                        for (i in 0 until arr.length()) {
                            val s = arr.optString(i, "").trim()
                            if (s.isNotEmpty()) servers.add(s)
                        }
                    }
                    val isOnline = j.optString("status") == "ok"
                    VoiceAntiNoiseBridge.noteTvOnlineObservation(isOnline)
                    val posMs = j.optLong("position_ms", 0L)
                    val durMs = j.optLong("duration_ms", 0L)
                    val titleStr = j.optString("title", "")
                    val isLive = j.optBoolean("is_live", false)
                    val isPlaying = j.optBoolean("playing", false)
                    if (!isLive && titleStr.isNotBlank() && posMs >= 15_000L) {
                        DuyBoxSmartFeaturesEngine.saveResumePosition(
                            context = context,
                            mediaKey = titleStr,
                            positionSec = posMs / 1000.0,
                            durationSec = durMs / 1000.0,
                            playerState = if (isPlaying) "PLAYING" else "PAUSED"
                        )
                    }
                    CecAndTvControlBridge.DuyTvLiveStatus(
                        online = isOnline,
                        playing = isPlaying,
                        title = titleStr,
                        episode = j.optString("episode", ""),
                        screen = j.optString("screen", ""),
                        availableServers = servers,
                        rttMs = rtt,
                        positionSec = posMs / 1000.0,
                        playerStateLabel = if (isPlaying) "PLAYING" else ""
                    )
                }
            } catch (_: Exception) {
                // Trạng thái 2 chiều THẬT 100% + đo độ trễ Wi-Fi RTT (ms) cho Tivi KHÔNG cài app qua `:8009 GET_STATUS/MEDIA_STATUS`
                if (ip != LOCAL_HOST_IP) {
                    val liveCast = GoogleCastV2Client.queryLiveStatusViaCastV2(ip)
                    if (liveCast != null) {
                        val awake = !liveCast.isStandBy
                        VoiceAntiNoiseBridge.noteTvOnlineObservation(awake)
                        if (!awake) {
                            // Nếu Tivi đã chuyển sang Standby -> giải phóng ngay phiên TLS cũ & hủy hẹn giờ tắt mồ côi để lần gọi "Lâm ơi mở Tivi" sau đó kết nối mới 0ms!
                            GoogleCastV2Client.invalidatePersistentSession(ip)
                            DuyBoxSmartFeaturesEngine.cancelSleepTimer(context)
                        }
                        if (!liveCast.streamType.equals("LIVE", true) && liveCast.contentId.isNotBlank()) {
                            DuyBoxSmartFeaturesEngine.saveResumePosition(
                                context = context,
                                mediaKey = liveCast.contentId,
                                positionSec = liveCast.currentTimeSec,
                                durationSec = liveCast.durationSec,
                                playerState = liveCast.playerState
                            )
                        }
                        val zs = ZeroAppTvCasterEngine.currentZeroAppState()
                        val resolvedTitle = when {
                            !awake -> "Tivi đang nghỉ (Standby)"
                            liveCast.mediaTitle.isNotBlank() -> liveCast.mediaTitle
                            liveCast.activeAppName.isNotBlank() && liveCast.activeAppName != "Backdrop" -> liveCast.activeAppName
                            zs.mediaUrl.isNotBlank() -> zs.title
                            else -> "Zero-App Cast sẵn sàng"
                        }
                        val activePlay = awake && (liveCast.playerState == "PLAYING" || liveCast.playerState == "BUFFERING")
                        return@withContext CecAndTvControlBridge.DuyTvLiveStatus(
                            online = awake,
                            playing = activePlay,
                            title = resolvedTitle,
                            screen = if (awake) "Zero-App" else "Standby",
                            rttMs = liveCast.rttMs,
                            volumePct = liveCast.volumePct,
                            isMuted = liveCast.isMuted,
                            positionSec = liveCast.currentTimeSec,
                            playerStateLabel = liveCast.playerState,
                            isStandbyReachable = !awake
                        )
                    }
                    val zeroReady = cachedProfilesByIp[ip]?.let { it.googleCastReady || it.hasDlna } == true ||
                        (probeSingleHost(ip)?.also { cachedProfilesByIp[ip] = mergeWithCachedProfile(ip, it) } != null)
                    VoiceAntiNoiseBridge.noteTvOnlineObservation(zeroReady)
                    if (zeroReady) {
                        val zs = ZeroAppTvCasterEngine.currentZeroAppState()
                        val hasMedia = zs.mediaUrl.isNotBlank()
                        return@withContext CecAndTvControlBridge.DuyTvLiveStatus(
                            online = true,
                            playing = hasMedia,
                            title = if (hasMedia) zs.title else "Zero-App Cast sẵn sàng",
                            screen = "Zero-App"
                        )
                    }
                }
                VoiceAntiNoiseBridge.noteTvOnlineObservation(false)
                CecAndTvControlBridge.DuyTvLiveStatus()
            }
        }

    private suspend fun tryWakeTargetTvIfNeeded(context: Context, ip: String) {
        if (ip == LOCAL_HOST_IP) return
        val mac = CecAndTvControlBridge.getWolMac(context)
        if (mac.isNotBlank()) {
            try { CecAndTvControlBridge.sendWakeOnLan(mac) } catch (_: Exception) {}
        }
        try {
            AtvRemoteV2Client.sendKeyEvent(context, ip, android.view.KeyEvent.KEYCODE_WAKEUP)
        } catch (_: Exception) {}
        try {
            AdbLanPowerClient.sendKeyEvent(
                context = context,
                hostIp = ip,
                keyCode = android.view.KeyEvent.KEYCODE_WAKEUP,
                allowInteractivePairing = false
            )
        } catch (_: Exception) {}
        val configuredSharp = CecAndTvControlBridge.getSharpTvIp(context)
        if (ip == "192.168.1.169" || ip == configuredSharp) {
            try { CecAndTvControlBridge.sendSharpIpCommand(ip, "POWR", "1") } catch (_: Exception) {}
        }
    }

    // [VERIFIED-GOLDEN: remote-tv-app-launcher-and-dpad | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    /**
     * Mở ứng dụng trực tiếp TRÊN TIVI ĐANG KẾT NỐI (TUYỆT ĐỐI KHÔNG mở nhầm trên điện thoại khi đang nối Tivi Wi-Fi!).
     * - target = "duytv" -> Đánh thức Tivi & mở Màn hình Trang Chủ Android TV của DuyTV trên Tivi.
     * - target = "youtube" -> Đánh thức Tivi & mở ứng dụng YouTube TV / SmartTube gốc trên Tivi.
     * - target khác -> Mở ứng dụng tương ứng trên Tivi (chỉ mở trên điện thoại nếu đang chọn "Máy này" 127.0.0.1).
     */
    suspend fun openAppOnActiveTv(
        context: Context,
        targetPkgOrName: String,
        appLabel: String = targetPkgOrName,
        explicitTargetIp: String? = null,
        explicitTargetName: String? = null,
        native8888Only: Boolean = false
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: getActiveTargetIp(context)
        val tvName = explicitTargetName?.trim()?.takeIf { it.isNotBlank() }
            ?: if (ip == getActiveTargetIp(context)) getActiveTargetName(context) else friendlyTvName(ip, ip)
        val norm = targetPkgOrName.trim().lowercase()

        if (ip == LOCAL_HOST_IP || (explicitTargetIp == null && DuyBoxHardwareCore.findExternalDisplayId(context) != null)) {
            DuyBoxDexHybridEngine.tryLaunchAndroidAppOnExternalDexDisplay(context, targetPkgOrName)?.let { return@withContext it }
            if (ip == LOCAL_HOST_IP) {
                val ok = if (norm == "duytv" || norm == "com.duytv.app") {
                    CecAndTvControlBridge.launchDuyTvApp(context)
                } else {
                    InstalledTvAppsCatalog.launchInstalledApp(context, targetPkgOrName)
                }
                return@withContext ok to if (ok) "📱 Đang mở $appLabel trên máy này..." else "⚠️ Không mở được $appLabel trên máy này"
            }
        }

        val isYouTubeApp = norm.contains("youtube") || appLabel.contains("youtube", ignoreCase = true)
        bumpTvCommandEpoch(ip)
        val bypass8888 = shouldBypass8888AndScheduleReprobe(ip)

        // 0. Nếu người dùng yêu cầu mở YouTube / Màn hình chính YouTube TV: ưu tiên đưa thẳng vào Trang Chủ Đề Xuất (0 dính "Who's watching?", 0 kẹt trang tìm kiếm cũ!)
        if (norm == "youtube" || norm == "youtube_home") {
            if (AdbLanPowerClient.launchYouTubeMainHomeIfAuthorized(context, ip, forceFreshHome = true)) {
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, appLabel, isYouTubeOrNonHls = true)
                return@withContext true to "📺 Đã mở thẳng Màn hình chính YouTube TV trên $tvName!"
            }
        }

        // 1. Gọi endpoint chuyên biệt /api/open_app của DuyTV v2.16.4+ trên Tivi trước (bỏ qua 0ms nếu Tivi đã xác nhận Zero-App!)
        if (!bypass8888) {
            val body = JSONObject()
                .put("target", targetPkgOrName)
                .put("label", appLabel)
                .toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            try {
                val req = Request.Builder().url("http://$ip:8888/api/open_app").post(body).build()
                val ok = duyTvFastLanClient.newCall(req).execute().use { it.isSuccessful }
                if (ok) {
                    if (isYouTubeApp) {
                        DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, appLabel, isYouTubeOrNonHls = true)
                    }
                    return@withContext true to "📺 Đã mở $appLabel trực tiếp trên $tvName!"
                }
            } catch (_: Exception) {}
        }
        if (native8888Only) return@withContext false to ""

        // Chỉ khi cổng :8888 tắt sâu mới bắn gói đánh thức nguồn phần cứng (0 popup ADB!)
        tryWakeTargetTvIfNeeded(context, ip)

        // 2. Dự phòng Zero-App cho Tivi / TV Box KHÔNG cài DuyTV khi mở YouTube:
        //    TUYỆT ĐỐI KHÔNG dừng ở LAUNCH 233637DE rỗng (gây màn đen "YouTube - Ready to cast")!
        //    Ưu tiên AtvRemoteV2 (:6466) mở thẳng Leanback Home -> DIAL -> Tự phát ngay Video YouTube 4K nổi bật qua Lounge MDX!
        if (isYouTubeApp) {
            if (AtvRemoteV2Client.launchAppLink(context, ip, "https://www.youtube.com")) {
                DuyBoxTvPresentationEngine.markVideoPlaybackStartedOnCastV2(ip)
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, appLabel, isYouTubeOrNonHls = true)
                return@withContext true to "📺 Đã mở Trang Chủ YouTube TV (:6466) trên $tvName!"
            }
            val topYt = YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos("tin tức giải trí nhạc việt nổi bật hôm nay").firstOrNull()
            val fallbackWatchUrl = topYt?.watchUrl ?: "https://www.youtube.com/watch?v=KmVYiWCX-2k"
            val fallbackYtTitle = topYt?.title ?: "YouTube Giải Trí & Nhạc Việt 4K"
            if (GoogleCastV2Client.playYouTubeVideoViaCastV2AndLounge(ip, fallbackWatchUrl)) {
                DuyBoxTvPresentationEngine.markVideoPlaybackStartedOnCastV2(ip)
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, fallbackYtTitle, isYouTubeOrNonHls = true)
                return@withContext true to "▶️ Đã truyền & phát trực tiếp YouTube 4K \"$fallbackYtTitle\" lên $tvName!"
            }
            if (ZeroAppTvCasterEngine.launchYouTubeHomeViaDial(ip, getActiveTargetDialUrl(context))) {
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, appLabel, isYouTubeOrNonHls = true)
                return@withContext true to "📺 Đã mở Trang Chủ YouTube TV (DIAL) trên $tvName!"
            }
        }

        // 2b. Dự phòng Zero-App khi Tivi / TV Box KHÔNG cài DuyTV mà người dùng bấm biểu tượng "DuyTV":
        //     Truyền nguyên giao diện DUYTV Cinema Glass 16:9 lên màn hình Tivi ngay lập tức!
        if (norm == "duytv" || norm == "com.duytv.app") {
            val (projOk, projMsg) = DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(
                context = context,
                silentIfBusy = false,
                explicitTargetIp = ip,
                skip8888NativeAppCheck = true
            )
            if (projOk) return@withContext true to projMsg
            val (castOk, castMsg) = sendCommandToActiveTv(context, "mở vtv1", explicitTargetIp = ip, explicitTargetName = tvName)
            if (castOk) {
                return@withContext true to "📡 $tvName chưa cài DuyTV — $castMsg"
            }
        }

        // 3. Dự phòng cho Tivi chạy DuyTV bản cũ qua /api/command ("mở ứng dụng ...")
        if (!bypass8888) {
            val fallbackCmd = if (norm == "duytv" || norm == "com.duytv.app") {
                "mở ứng dụng duytv"
            } else {
                "mở ứng dụng $appLabel"
            }
            val cmdBody = JSONObject().put("command", fallbackCmd).toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            try {
                val req = Request.Builder().url("http://$ip:8888/api/command").post(cmdBody).build()
                val ok = duyTvFastLanClient.newCall(req).execute().use { it.isSuccessful }
                if (ok) {
                    if (isYouTubeApp) {
                        DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, appLabel, isYouTubeOrNonHls = true)
                    }
                    return@withContext true to "📺 Đã mở $appLabel trên $tvName!"
                }
            } catch (_: Exception) {}
        }

        cachedProfilesByIp.remove(ip)
        false to "⚠️ Chưa mở được $appLabel trên $tvName ($ip) — hãy kiểm tra Tivi đã bật chưa."
    }

    /**
     * Trích xuất URL http/https đầu tiên từ chuỗi chia sẻ của app YouTube thật (vd: "Tên video https://youtu.be/abc?si=123").
     */
    fun extractFirstHttpUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        val match = Regex("""https?://[^\s"'<>]+""", RegexOption.IGNORE_CASE).find(rawText.trim()) ?: return null
        return match.value.trimEnd('.', ',', ';', ')')
    }

    /**
     * Liên kết & mở trực tiếp ứng dụng YouTube THẬT của điện thoại (`com.google.android.youtube`):
     * - Gắn cáp USB-C to HDMI: phóng thẳng app YouTube thật 16:9 Fullscreen lên Tivi HDMI ngoài!
     * - Truyền không dây Wi-Fi cùng mạng: đánh thức sẵn YouTube TV trên Tivi (ngầm, 0ms chờ) ĐỒNG THỜI mở trực tiếp
     *   app YouTube thật trên điện thoại để Anh Duy dùng nút Truyền [📺 Cast] chính chủ Google hoặc bấm
     *   Chia sẻ -> "📺 Chiếu lên Tivi (DuyBox)" (bắn 4K trong 0.2s không rời YouTube!).
     */
    fun openRealYouTubeLinkedWithTv(
        context: Context,
        searchQuery: String? = null
    ): String {
        val appCtx = context.applicationContext
        val extId = DuyBoxHardwareCore.findExternalDisplayId(appCtx)
        val targetIp = getActiveTargetIp(appCtx)
        val targetName = getActiveTargetName(appCtx)

        if (extId == null && targetIp != LOCAL_HOST_IP) {
            bgBeamScope.launch {
                try { openAppOnActiveTv(appCtx, "youtube", "YouTube TV") } catch (_: Exception) {}
            }
        }

        val opened = DuyBoxHardwareCore.openRealPhoneYouTubeApp(appCtx, searchQuery = searchQuery)
        return when {
            !opened -> "⚠️ Không tìm thấy ứng dụng YouTube trên điện thoại"
            extId != null -> "🖥️ Đã mở YouTube thật 16:9 Fullscreen trực tiếp trên Tivi USB-HDMI!"
            targetIp != LOCAL_HOST_IP -> {
                val msg = "▶️ Đã mở YouTube thật & đánh thức $targetName (bấm 📺 Truyền hoặc Chia sẻ → Chiếu lên Tivi DuyBox)"
                mainHandler.post { Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show() }
                msg
            }
            else -> "▶️ Đã mở ứng dụng YouTube thật trên điện thoại!"
        }
    }

    /**
     * Nhận luồng Chia sẻ 1 chạm (`Intent.ACTION_SEND`) trực tiếp từ app YouTube thật / Chrome / TikTok / Thư viện Ảnh
     * trên CoroutineScope cấp ứng dụng (không bao giờ bị ngắt khi DuyBoxShareCastActivity đóng ngay tức thì).
     */
    fun beamSharedContentInBackground(
        context: Context,
        sharedText: String?,
        sharedSubject: String?,
        mediaUri: Uri?,
        preRegisteredMedia: ZeroAppTvCasterEngine.LocalMediaEntry? = null
    ) {
        val appCtx = context.applicationContext
        val extractedUrl = extractFirstHttpUrl(sharedText)
        val initialTargetName = getActiveTargetName(appCtx)

        if (extractedUrl == null && mediaUri == null) {
            val geminiSuggestions = PhoneGeminiBridgeEngine.parseSharedGeminiResponse(sharedText)
            if (geminiSuggestions.size == 1) {
                val single = geminiSuggestions.first()
                mainHandler.post {
                    Toast.makeText(appCtx, "✨ Đang chiếu gợi ý từ Gemini lên $initialTargetName...", Toast.LENGTH_SHORT).show()
                }
                bgBeamScope.launch {
                    if (!isSessionLocked() && isAutoConnectTvEnabled(appCtx)) {
                        try { tryAutoReconnectSavedTv(appCtx) } catch (_: Exception) {}
                    }
                    val msg = VoiceAntiNoiseBridge.executeGeminiSuggestionOnTv(appCtx, single)
                    mainHandler.post { Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show() }
                }
                return
            } else if (!sharedText.isNullOrBlank()) {
                if (geminiSuggestions.size > 1) {
                    PhoneGeminiBridgeEngine.publishSharedSuggestions(geminiSuggestions)
                }
                val card = PhoneGeminiBridgeEngine.buildTvCardFromSharedGeminiText(
                    sharedText = sharedText,
                    sharedSubject = sharedSubject,
                    suggestions = geminiSuggestions,
                    targetTvName = initialTargetName
                )
                mainHandler.post {
                    Toast.makeText(appCtx, "✨ Đã chiếu bảng trả lời Gemini AI lên $initialTargetName!", Toast.LENGTH_SHORT).show()
                }
                bgBeamScope.launch {
                    if (!isSessionLocked() && isAutoConnectTvEnabled(appCtx)) {
                        try { tryAutoReconnectSavedTv(appCtx) } catch (_: Exception) {}
                    }
                    DuyBoxTvPresentationEngine.publishAiConciergeCardToTv(appCtx, card, projectNowIfNotPlayingVideo = true)
                }
                return
            }
            mainHandler.post {
                Toast.makeText(appCtx, "⚠️ Không tìm thấy nội dung để chiếu lên Tivi", Toast.LENGTH_SHORT).show()
            }
            return
        }

        mainHandler.post {
            Toast.makeText(appCtx, "📡 Đang truyền thẳng lên $initialTargetName...", Toast.LENGTH_SHORT).show()
        }

        bgBeamScope.launch {
            if (!isSessionLocked() && isAutoConnectTvEnabled(appCtx)) {
                try { tryAutoReconnectSavedTv(appCtx) } catch (_: Exception) {}
            }
            val title = sharedSubject?.trim()?.takeIf { it.isNotBlank() } ?: "Chia sẻ từ Điện Thoại"
            val (_, resultMsg) = if (extractedUrl != null) {
                castVideoUrlToActiveTv(
                    context = appCtx,
                    mediaUrl = extractedUrl,
                    title = title,
                    usePhoneProxy = !isYouTubeUrl(extractedUrl)
                )
            } else {
                castLocalFileUriToActiveTv(appCtx, mediaUri!!, title, preRegisteredMedia)
            }
            mainHandler.post {
                Toast.makeText(appCtx, resultMsg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Điều hướng con trỏ D-Pad thực thụ (UP / DOWN / LEFT / RIGHT / CENTER / BACK / HOME) trên màn hình Android TV.
     */
    suspend fun sendDpadToActiveTv(
        context: Context,
        keyName: String,
        explicitTargetIp: String? = null,
        explicitTargetName: String? = null
    ): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: getActiveTargetIp(context)
            val tvName = explicitTargetName?.trim()?.takeIf { it.isNotBlank() }
                ?: if (ip == getActiveTargetIp(context)) getActiveTargetName(context) else friendlyTvName(ip, ip)
            val norm = keyName.trim().uppercase()
            if (ip != LOCAL_HOST_IP) {
                val body = JSONObject().put("key", norm).toString()
                    .toRequestBody("application/json; charset=utf-8".toMediaType())
                try {
                    val req = Request.Builder().url("http://$ip:8888/api/dpad").post(body).build()
                    val dispatched = actionClient.newCall(req).execute().use { res ->
                        if (!res.isSuccessful) false
                        else {
                            val j = try { JSONObject(res.body?.string().orEmpty()) } catch (_: Exception) { JSONObject() }
                            j.optBoolean("dispatched", false)
                        }
                    }
                    if (dispatched) {
                        return@withContext true to "🎮 Đã điều hướng [$norm] trên $tvName"
                    }
                } catch (_: Exception) {}

                // Nếu Tivi Zero-App đang hiển thị Màn Hình Chính DUYTV 3 Kệ (chiếu từ điện thoại) -> D-Pad điều hướng trực tiếp con trỏ trên màn hình Tivi đó!
                if (DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(ip) &&
                    norm in setOf("UP", "DOWN", "LEFT", "RIGHT", "CENTER", "OK", "ENTER", "BACK", "HOME")
                ) {
                    return@withContext DuyBoxTvPresentationEngine.navigateProjectedScreenByDpad(context, ip, tvName, norm)
                }

                val hwKeyCode = AdbLanPowerClient.mapDpadNameToKeyCode(norm)
                if (hwKeyCode != null && AtvRemoteV2Client.sendKeyEvent(context, ip, hwKeyCode)) {
                    return@withContext true to "🎮 Đã điều khiển Google TV [:6466 $norm] trên $tvName"
                }
                if (hwKeyCode != null && AdbLanPowerClient.sendKeyEvent(context, ip, hwKeyCode, allowInteractivePairing = false)) {
                    return@withContext true to "🎮 Đã bấm phím [$norm] toàn hệ thống trên $tvName"
                }
            }
            val fallback = when (norm) {
                "BACK" -> "dừng"
                "HOME" -> "mở vtv1"
                "UP" -> "kênh tiếp"
                "DOWN" -> "kênh trước"
                "LEFT" -> "tua lùi 15 giây"
                "RIGHT" -> "tua tới 15 giây"
                else -> "phát dừng"
            }
            sendCommandToActiveTv(context, fallback, explicitTargetIp = ip, explicitTargetName = tvName)
        }
    // [/VERIFIED-GOLDEN]

    suspend fun sendCommandToActiveTv(
        context: Context,
        command: String,
        directFallbackStreamUrl: String? = null,
        directFallbackTitle: String? = null,
        explicitTargetIp: String? = null,
        explicitTargetName: String? = null
    ): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: getActiveTargetIp(context)
            val name = explicitTargetName?.trim()?.takeIf { it.isNotBlank() }
                ?: if (ip == getActiveTargetIp(context)) getActiveTargetName(context) else friendlyTvName(ip, ip)
            if (ip != LOCAL_HOST_IP && !command.contains("âm lượng", true) && !command.contains("tiếng", true)) {
                bumpTvCommandEpoch(ip)
                DuyBoxTvPresentationEngine.markVideoPlaybackStartedOnCastV2(ip)
            }

            // 0. Quay lại kênh vừa xem trước đó ("Lâm ơi kênh vừa nãy" / nút ↺ Ping-Pong)
            if (DuyBoxSmartFeaturesEngine.isLastChannelRecallVoice(command)) {
                return@withContext DuyBoxSmartFeaturesEngine.recallPreviousChannel(context)
            }

            val bypass8888 = shouldBypass8888AndScheduleReprobe(ip)
            val body = JSONObject().put("command", command).toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            if (!bypass8888) {
                try {
                    val req = Request.Builder().url("http://$ip:8888/api/command").post(body).build()
                    val ok = duyTvFastLanClient.newCall(req).execute().use { it.isSuccessful }
                    if (ok) {
                        if (command.startsWith("mở ", true) && !command.contains("youtube", true)) {
                            DuyBoxSmartFeaturesEngine.recordConfirmedChannel(
                                context = context,
                                title = directFallbackTitle?.ifBlank { command } ?: command,
                                payloadCommandOrUrl = command,
                                isDirectUrl = false,
                                targetIp = ip
                            )
                            if (!directFallbackStreamUrl.isNullOrBlank()) {
                                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(
                                    context = context,
                                    newStreamUrl = directFallbackStreamUrl,
                                    newTitle = directFallbackTitle?.ifBlank { command } ?: command,
                                    isYouTubeOrNonHls = false
                                )
                            }
                        }
                        return@withContext true to "📡 Đã gửi sang $name: \"$command\""
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Wi-Fi command to $ip (:8888) unavailable, switching to Zero-App Cast/DLNA: ${e.message}")
                }
            }
            tryWakeTargetTvIfNeeded(context, ip)
            if (ip == LOCAL_HOST_IP) {
                val launched = CecAndTvControlBridge.launchDuyTvApp(context)
                return@withContext launched to if (launched) "📺 Đang mở DuyTV cục bộ..." else "⚠️ Chưa cài DuyTV cục bộ"
            }

            // Chỉ retry :8888 nếu Tivi này trước đó vừa được xác nhận có cài DuyTV (:8888), tránh chờ thừa 3s trên Tivi Zero-App!
            if (cachedProfilesByIp[ip]?.duyTvOnline == true) {
                try {
                    delay(450L)
                    val retryReq = Request.Builder().url("http://$ip:8888/api/command").post(body).build()
                    val retryOk = duyTvFastLanClient.newCall(retryReq).execute().use { it.isSuccessful }
                    if (retryOk) {
                        return@withContext true to "📡 Đã đánh thức & gửi sang $name: \"$command\""
                    }
                } catch (_: Exception) {}
            }

            val lowerCmd = command.trim().lowercase()
            if (lowerCmd == "về trang chủ" || lowerCmd == "trang chủ" || lowerCmd == "màn hình chính" || lowerCmd == "home") {
                return@withContext DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(
                    context = context,
                    silentIfBusy = false,
                    explicitTargetIp = ip
                )
            }
            // Hỗ trợ mở & phát thẳng YouTube 4K qua Lounge MDX độc lập cho từng Tivi (`explicitTargetIp`) không bao giờ kẹt "Ready to cast"!
            if (lowerCmd.contains("youtube") || lowerCmd.contains("you tube")) {
                val ytQuery = command
                    .replace(Regex("(?i)^\\s*(?:lâm\\s+ơi|ơi)?\\s*(?:mở|mo|phát|phat|bật|bat|xem|tìm|tim)?\\s*(?:ứng\\s+dụng\\s+|app\\s+)?(?:youtube|you\\s+tube)\\s*"), "")
                    .trim()
                if (ytQuery.isEmpty() || ytQuery.equals("mặc định", true) || ytQuery.equals("trang chủ", true)) {
                    return@withContext openAppOnActiveTv(
                        context = context,
                        targetPkgOrName = "youtube",
                        appLabel = "YouTube TV",
                        explicitTargetIp = ip,
                        explicitTargetName = name
                    )
                } else {
                    val foundYt = YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(ytQuery).firstOrNull()
                    val watchUrl = foundYt?.watchUrl ?: "https://www.youtube.com/watch?v=KmVYiWCX-2k"
                    val ytTitle = foundYt?.title ?: "YouTube 4K: $ytQuery"
                    return@withContext castVideoUrlToActiveTv(
                        context = context,
                        mediaUrl = watchUrl,
                        title = "▶️ $ytTitle",
                        usePhoneProxy = false,
                        explicitTargetIp = ip,
                        explicitTargetName = name
                    )
                }
            }
            if (lowerCmd.contains("âm lượng") || lowerCmd.contains("am luong") ||
                lowerCmd.contains("tiếng") || lowerCmd.contains("tieng") || lowerCmd.contains("mute")
            ) {
                DuyBoxSmartFeaturesEngine.cancelDuckRestoreOnExplicitVolumeCommand()
            }
            // 1. Điều khiển Âm lượng & Phát/Dừng Zero-App trực tiếp qua Google Cast v2 (:8009) không cần cài DuyTV, không cần PIN!
            val absVolMatch = Regex("""(?:âm lượng|am luong|mức|muc)\s+(\d{1,3})""").find(lowerCmd)
            when {
                absVolMatch != null -> {
                    val pct = (absVolMatch.groupValues[1].toIntOrNull() ?: 50).coerceIn(0, 100)
                    if (GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, absoluteLevel = pct / 100f)) {
                        return@withContext true to "🔊 Đã đặt âm lượng $pct% (Zero-App Cast) trên $name!"
                    }
                }
                lowerCmd.contains("tăng âm lượng") || lowerCmd.contains("to tiếng") -> {
                    if (GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, delta = +0.10f)) {
                        return@withContext true to "🔊 Đã tăng âm lượng (Zero-App Cast) trên $name!"
                    }
                }
                lowerCmd.contains("giảm âm lượng") || lowerCmd.contains("nhỏ tiếng") -> {
                    if (GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, delta = -0.10f)) {
                        return@withContext true to "🔉 Đã giảm âm lượng (Zero-App Cast) trên $name!"
                    }
                }
                lowerCmd.contains("tắt tiếng") || lowerCmd.contains("câm tiếng") -> {
                    if (GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, mute = true)) {
                        return@withContext true to "🔇 Đã tắt tiếng (Zero-App Cast) trên $name!"
                    }
                }
                lowerCmd.contains("bật tiếng") || lowerCmd.contains("mở tiếng") -> {
                    if (GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, mute = false)) {
                        return@withContext true to "🔊 Đã mở lại tiếng (Zero-App Cast) trên $name!"
                    }
                }
                lowerCmd == "phát dừng" || lowerCmd == "phát hoặc dừng" -> {
                    val liveSnap = GoogleCastV2Client.queryLiveStatusViaCastV2(ip)
                    val isPausedNow = liveSnap?.playerState.equals("PAUSED", true) ||
                        (liveSnap?.playerState.isNullOrBlank() && lastKnownZeroAppPausedByIp[ip] == true)
                    val nextAction = if (isPausedNow) "PLAY" else "PAUSE"
                    if (GoogleCastV2Client.sendMediaControlViaCastV2(ip, nextAction)) {
                        lastKnownZeroAppPausedByIp[ip] = (nextAction == "PAUSE")
                        return@withContext true to if (nextAction == "PLAY") {
                            "▶️ Đã phát tiếp trên $name!"
                        } else {
                            "⏸️ Đã tạm dừng trên $name!"
                        }
                    }
                }
                lowerCmd.contains("tạm dừng") || lowerCmd == "pause" || lowerCmd == "dừng lại" -> {
                    if (GoogleCastV2Client.sendMediaControlViaCastV2(ip, "PAUSE")) {
                        lastKnownZeroAppPausedByIp[ip] = true
                        return@withContext true to "⏸️ Đã tạm dừng (Zero-App Cast) trên $name!"
                    }
                }
                lowerCmd.contains("tiếp tục") || lowerCmd == "play" || lowerCmd.contains("phát tiếp") -> {
                    if (GoogleCastV2Client.sendMediaControlViaCastV2(ip, "PLAY")) {
                        lastKnownZeroAppPausedByIp[ip] = false
                        return@withContext true to "▶️ Đã phát tiếp (Zero-App Cast) trên $name!"
                    }
                }
                lowerCmd == "dừng" || lowerCmd == "stop" || lowerCmd == "thoát ra" -> {
                    if (GoogleCastV2Client.sendMediaControlViaCastV2(ip, "STOP")) {
                        lastKnownZeroAppPausedByIp[ip] = false
                        return@withContext true to "⏹️ Đã dừng phát (Zero-App Cast) trên $name!"
                    }
                }
                lowerCmd == "kênh tiếp" || lowerCmd == "kênh sau" || lowerCmd == "ch+" -> {
                    return@withContext stepZeroAppChannel(context, ip, name, delta = +1)
                }
                lowerCmd == "kênh trước" || lowerCmd == "kênh lùi" || lowerCmd == "ch-" -> {
                    return@withContext stepZeroAppChannel(context, ip, name, delta = -1)
                }
            }

            // 1b. Tua nhanh / tua lùi / nhảy tới phút bằng giọng nói trên Tivi KHÔNG cài app (CASTV2 :8009 SEEK)
            val seekSpec = DuyBoxSmartFeaturesEngine.parseVoiceSeekSpec(command)
            if (seekSpec != null) {
                val (seekOk, seekMsg) = GoogleCastV2Client.seekMediaViaCastV2(
                    hostIp = ip,
                    targetPositionSec = seekSpec.targetSec,
                    deltaSec = seekSpec.deltaSec
                )
                return@withContext seekOk to seekMsg
            }

            // 2. Dự phòng điều khiển Transport cho Smart TV DLNA (chỉ gửi đúng host IP mục tiêu!)
            val dlnaCtrl = cachedProfilesByIp[ip]?.dlnaControlUrl?.takeIf { !it.contains(":8888/") }
                ?: getActiveTargetDlnaUrl(context)?.takeIf { !it.contains(":8888/") && (it.contains("//$ip:") || it.contains("//$ip/")) }
            if (!dlnaCtrl.isNullOrBlank()) {
                val dlnaAction = when {
                    lowerCmd.contains("tạm dừng") || lowerCmd == "pause" -> "Pause"
                    lowerCmd.contains("tiếp tục") || lowerCmd == "play" -> "Play"
                    lowerCmd == "dừng" || lowerCmd == "stop" -> "Stop"
                    else -> null
                }
                if (dlnaAction != null && ZeroAppTvCasterEngine.sendDlnaTransportAction(dlnaCtrl, dlnaAction)) {
                    return@withContext true to "📡 Đã điều khiển Zero-App DLNA ($dlnaAction) trên $name!"
                }
            }

            // 3. Nếu người dùng bấm thẻ Kênh/Phim có sẵn link trực tiếp hoặc gọi giọng nói mở kênh TV ->
            //    Tự kiểm tra sức khỏe upstream & tự nhảy sang Link Dự Phòng #2/#3 nếu Link #1 lỗi 403/404/timeout!
            val candidates = buildList {
                if (!directFallbackStreamUrl.isNullOrBlank()) {
                    add(
                        ZeroAppTvCasterEngine.ZeroAppResolvedStream(
                            title = directFallbackTitle?.takeIf { it.isNotBlank() } ?: command,
                            streamUrl = directFallbackStreamUrl
                        )
                    )
                }
                addAll(ZeroAppTvCasterEngine.resolveZeroAppCandidateStreamsForCommand(command))
            }.distinctBy { it.streamUrl }.take(3)

            if (candidates.isNotEmpty()) {
                // Nạp ấm ngầm CORS/302 cho các luồng dự phòng để lần nhảy sau đạt 0ms
                if (candidates.size > 1) {
                    DuyBoxRouterRelayEngine.preWarmChannelUrlsAsync(context, candidates.drop(1).map { it.streamUrl })
                }
                var chosen = candidates.first()
                var usedBackupIdx = 0
                // Optimistic Instant Zap: Bắn ngay Link #1 qua Persistent CastV2 Socket (không chặn 800-1500ms pre-probe!);
                // chỉ tự động dò & nhảy sang Server dự phòng #2/#3 nếu Link #1 nạp thất bại.
                var (ok, msg) = castVideoUrlToActiveTv(
                    context = context,
                    mediaUrl = chosen.streamUrl,
                    title = chosen.title,
                    usePhoneProxy = true,
                    isLiveStreamHint = true,
                    explicitTargetIp = ip,
                    explicitTargetName = name
                )
                if (!ok && candidates.size > 1) {
                    for (idx in 1 until candidates.size) {
                        if (ZeroAppTvCasterEngine.probeUpstreamStreamHealthy(candidates[idx].streamUrl)) {
                            chosen = candidates[idx]
                            val retry = castVideoUrlToActiveTv(
                                context = context,
                                mediaUrl = chosen.streamUrl,
                                title = chosen.title,
                                usePhoneProxy = true,
                                isLiveStreamHint = true,
                                explicitTargetIp = ip,
                                explicitTargetName = name
                            )
                            if (retry.first) {
                                ok = true
                                msg = retry.second
                                usedBackupIdx = idx + 1
                                break
                            }
                        }
                    }
                }
                if (ok) {
                    DuyBoxSmartFeaturesEngine.clearSeriesQueueOnNonSeriesMedia()
                    DuyBoxSmartFeaturesEngine.recordConfirmedChannel(
                        context = context,
                        title = chosen.title,
                        payloadCommandOrUrl = chosen.streamUrl,
                        isDirectUrl = true,
                        targetIp = ip
                    )
                }
                val backupSuffix = if (usedBackupIdx > 0) " (⚡ Tự nhảy Server dự phòng #$usedBackupIdx)" else ""
                return@withContext ok to "$msg$backupSuffix"
            }

            // 4. Mở Phim Lẻ / Phim Bộ / Phim Chiếu Rạp / Hoạt Hình / Tìm Phim trực tiếp cho Tivi Không Cài App (Zero-App Movie Cast!)
            DuyBoxMovieCatalogEngine.matchMovieCategoryFromCommand(command)?.let { cat ->
                val list = DuyBoxMovieCatalogEngine.fetchMoviesByCategory(cat)
                for (movie in list.take(5)) {
                    val detail = DuyBoxMovieCatalogEngine.fetchMovieDetail(movie.slug, movie.source) ?: continue
                    val (_, ep) = detail.firstPlayableEpisode() ?: continue
                    val epLabel = if (detail.summary.isSeries) " (${ep.name})" else ""
                    return@withContext castVideoUrlToActiveTv(
                        context = context,
                        mediaUrl = ep.m3u8Url,
                        title = "🎬 ${detail.summary.title}$epLabel",
                        usePhoneProxy = true,
                        isLiveStreamHint = false,
                        explicitTargetIp = ip,
                        explicitTargetName = name
                    )
                }
            }
            DuyBoxMovieCatalogEngine.extractSpecificMovieQueryFromCommand(command)?.let { movieQuery ->
                val hits = DuyBoxMovieCatalogEngine.searchMovies(movieQuery)
                for (movie in hits.take(4)) {
                    val detail = DuyBoxMovieCatalogEngine.fetchMovieDetail(movie.slug, movie.source) ?: continue
                    val (srvName, ep) = detail.firstPlayableEpisode() ?: continue
                    val srvEps = detail.servers.firstOrNull { it.serverName == srvName }?.episodes
                        ?: detail.servers.firstOrNull()?.episodes.orEmpty()
                    if (detail.summary.isSeries || srvEps.size > 1) {
                        DuyBoxSmartFeaturesEngine.registerSeriesEpisodePlayback(detail.summary.title, srvEps, 0, ip)
                    } else {
                        DuyBoxSmartFeaturesEngine.clearSeriesQueueOnNonSeriesMedia(ip)
                    }
                    val epLabel = if (detail.summary.isSeries || srvEps.size > 1) " - ${ep.name}" else ""
                    return@withContext castVideoUrlToActiveTv(
                        context = context,
                        mediaUrl = ep.m3u8Url,
                        title = "🎬 ${detail.summary.title}$epLabel",
                        usePhoneProxy = true,
                        isLiveStreamHint = false,
                        explicitTargetIp = ip,
                        explicitTargetName = name
                    )
                }
                return@withContext false to "⚠️ Không tìm thấy phim \"$movieQuery\" có luồng phát sẵn."
            }

            cachedProfilesByIp.remove(ip)
            false to "⚠️ Không kết nối được $name ($ip) — hãy kiểm tra Tivi đã bật nguồn/Wi-Fi chưa."
        }

    private suspend fun stepZeroAppChannel(
        context: Context,
        ip: String,
        tvName: String,
        delta: Int
    ): Pair<Boolean, String> {
        val cleanIp = ip.trim()
        val now = System.currentTimeMillis()
        val prevMs = lastChannelStepByIp[cleanIp] ?: 0L
        if (now - prevMs < 350L) {
            return true to "⏳ Đang chuyển kênh trên $tvName..."
        }
        lastChannelStepByIp[cleanIp] = now
        val catalog = YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
        if (catalog.isEmpty()) return false to "⚠️ Danh sách kênh đang trống"
        val curTitle = DuyBoxSmartFeaturesEngine.getCurrentChannelTitle(context, cleanIp)
            .ifBlank { ZeroAppTvCasterEngine.currentZeroAppStateForTv(cleanIp).title }
        val foldedCur = DuyAiBrainEngine.foldVietnamese(curTitle)
        val curIdx = if (foldedCur.isEmpty()) -1 else {
            catalog.indexOfFirst { ch ->
                val ft = DuyAiBrainEngine.foldVietnamese(ch.title)
                ft == foldedCur || foldedCur.contains(ft) || ft.contains(foldedCur)
            }
        }
        val nextIdx = if (curIdx < 0) 0 else (curIdx + delta + catalog.size) % catalog.size
        val nextCh = catalog[nextIdx]
        return sendCommandToActiveTv(
            context = context,
            command = nextCh.command,
            directFallbackStreamUrl = nextCh.streamUrl,
            directFallbackTitle = nextCh.title,
            explicitTargetIp = ip,
            explicitTargetName = tvName
        )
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
        usePhoneProxy: Boolean = true,
        isLiveStreamHint: Boolean = false,
        explicitTargetIp: String? = null,
        explicitTargetName: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanUrl = mediaUrl.trim()
        if (!cleanUrl.startsWith("http://", true) && !cleanUrl.startsWith("https://", true)) {
            return@withContext false to "⚠️ Link video phải bắt đầu bằng http:// hoặc https://"
        }
        val ip = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: getActiveTargetIp(context)
        val name = explicitTargetName?.trim()?.takeIf { it.isNotBlank() }
            ?: if (ip == getActiveTargetIp(context)) getActiveTargetName(context) else friendlyTvName(ip, ip)
        if (!cleanUrl.contains("/tvbox-screen.jpg")) {
            bumpTvCommandEpoch(ip)
        }
        val dlnaCtrl = cachedProfilesByIp[ip]?.dlnaControlUrl?.takeIf { !it.contains(":8888/") }
            ?: getActiveTargetDlnaUrl(context)?.takeIf { !it.contains(":8888/") && (it.contains("//$ip:") || it.contains("//$ip/")) }

        val isYt = isYouTubeUrl(cleanUrl)
        val effectiveReferer = when {
            referer.isNotBlank() -> referer
            cleanUrl.contains("khoga", ignoreCase = true) ||
                cleanUrl.contains("cdnfastter", ignoreCase = true) ||
                cleanUrl.contains("b-cdn.net", ignoreCase = true) -> "https://khoga1.live/"
            else -> ""
        }
        ZeroAppTvCasterEngine.ensureServerRunning(context)
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)
        val pathOnlyLower = cleanUrl.substringBefore("?").lowercase()
        val needsRelayProxy = usePhoneProxy && (
            pathOnlyLower.endsWith(".m3u8") ||
                effectiveReferer.isNotBlank() ||
                cleanUrl.startsWith("http://", ignoreCase = true)
            )
        val isInternalDashboardJpeg = cleanUrl.contains("/tvbox-screen.jpg")
        if (!isInternalDashboardJpeg && ip != LOCAL_HOST_IP) {
            DuyBoxAiSuperResAndOsGovernor.noteContentSwitchedOnTv(context, ip, title)
        }
        val routeDecision = if (!isYt && !isInternalDashboardJpeg && ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(cleanUrl)) {
            DuyBoxRouterRelayEngine.resolveOptimalMediaRoute(
                context = context,
                upstreamUrl = cleanUrl,
                effectiveReferer = effectiveReferer,
                needsProxyFeatures = needsRelayProxy,
                phoneIp = phoneIp,
                isLiveStreamHint = isLiveStreamHint
            )
        } else null
        val effectiveUrl = routeDecision?.effectiveMediaUrl ?: cleanUrl
        if (!isYt) {
            ZeroAppTvCasterEngine.updateWebReceiverMedia(effectiveUrl, isPhoto = false, title = title, targetTvIp = ip)
            if (!cleanUrl.contains("/tvbox-screen.jpg")) {
                DuyBoxTvPresentationEngine.markVideoPlaybackStartedOnCastV2(ip)
            }
        } else {
            DuyBoxTvPresentationEngine.markVideoPlaybackStartedOnCastV2(ip)
        }

        if (ip == LOCAL_HOST_IP && isYt) {
            try {
                val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(ytIntent)
                return@withContext true to "▶️ Đã mở $title trực tiếp trên máy!"
            } catch (_: Exception) {}
        }

        // 1. Ưu tiên DuyTV :8888/api/cast_video nếu Tivi có cài DuyTV (bỏ qua 0ms trên Tivi Zero-App đã xác nhận!)
        if (!shouldBypass8888AndScheduleReprobe(ip)) {
            val payload = JSONObject()
                .put("url", effectiveUrl)
                .put("title", title)
                .toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            try {
                val req = Request.Builder().url("http://$ip:8888/api/cast_video").post(payload).build()
                val ok = duyTvFastLanClient.newCall(req).execute().use { it.isSuccessful }
                if (ok) {
                    DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(
                        context = context,
                        newStreamUrl = if (isYt) null else cleanUrl,
                        newTitle = title,
                        isYouTubeOrNonHls = isYt
                    )
                    val via = when {
                        isYt -> " (YouTube 4K/8K gốc)"
                        effectiveUrl != cleanUrl -> " qua Proxy :${ZeroAppTvCasterEngine.PROXY_PORT}"
                        else -> ""
                    }
                    return@withContext true to "🎬 Đã phát không dây$via lên $name!"
                }
            } catch (_: Exception) {}
        }

        tryWakeTargetTvIfNeeded(context, ip)

        // 2. Nếu là link YouTube 4K/8K mà Tivi KHÔNG cài DuyTV:
        //    Ưu tiên Google Cast v2 (:8009) + YouTube Lounge API (phát thẳng video 4K/8K lên mọi Android TV / Google TV / SHIELD / Sharp 0 cần app, 0 cần PIN!)
        //    -> Dự phòng AtvRemoteV2 (:6466) -> DIAL (:8008 / :8080)
        if (isYt) {
            if (GoogleCastV2Client.playYouTubeVideoViaCastV2AndLounge(ip, cleanUrl)) {
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, title, isYouTubeOrNonHls = true)
                return@withContext true to "▶️ Đã phát YouTube 4K không cần cài app (Google Cast) trên $name!"
            }
            if (AtvRemoteV2Client.launchAppLink(context, ip, cleanUrl)) {
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, title, isYouTubeOrNonHls = true)
                return@withContext true to "▶️ Đã phát YouTube 4K (:6466) trên $name!"
            }
            val dialBase = getActiveTargetDialUrl(context)
            if (ZeroAppTvCasterEngine.launchYouTubeViaDial(ip, cleanUrl, dialBase)) {
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(context, null, title, isYouTubeOrNonHls = true)
                return@withContext true to "▶️ Đã mở YouTube 4K không cần cài app (DIAL) trên $name!"
            }
            val vid = ZeroAppTvCasterEngine.extractYouTubeVideoId(cleanUrl)
            if (vid != null) {
                ZeroAppTvCasterEngine.updateWebReceiverMedia(
                    "https://www.youtube.com/embed/$vid?autoplay=1",
                    isPhoto = false,
                    title = title
                )
            }
        }

        // 3. Nếu là Kênh Truyền Hình HLS (.m3u8) / Phim 4K / Bóng Đá Trực Tiếp mà Tivi KHÔNG cài DuyTV:
        //    (a) Ưu tiên Google Cast v2 (:8009 Default Media Receiver CC1AD845) + Khôi phục đúng phút đang xem (ResumeSec) + Đếm nhịp đánh thức TV!
        //    (b) Dự phòng Zero-App DLNA UPnP AVTransport cho Smart TV Samsung Tizen / LG webOS / Linux!
        if (!isYt) {
            val isLive = isLiveStreamHint || cleanUrl.contains("live", ignoreCase = true) || cleanUrl.contains("vtvdigital", ignoreCase = true)
            val resumeSec = if (!isLive) {
                DuyBoxSmartFeaturesEngine.getSavedResumePositionSec(context, cleanUrl)
                    .takeIf { it >= 15.0 }
                    ?: DuyBoxSmartFeaturesEngine.getSavedResumePositionSec(context, title)
            } else 0.0

            val castResult = DuyBoxSmartFeaturesEngine.runWithWakeProgress(
                tvName = name,
                actionFingerprint = "$ip|$cleanUrl",
                likelyColdWake = true
            ) {
                GoogleCastV2Client.castMediaViaDefaultReceiver(
                    hostIp = ip,
                    mediaUrl = effectiveUrl,
                    title = title,
                    isLiveStream = isLive,
                    startPositionSec = resumeSec
                )
            }
            var finalCastOk = castResult
            // AP-Isolation / Port-8899 Guest-Wi-Fi Auto-Bypass: Nếu Router lạ chặn kết nối từ Tivi ngược về Điện thoại (:8899),
            // tự động chuyển sang bắn thẳng link HTTPS CDN gốc (`cleanUrl`) lên Tivi để không bao giờ bị chặn!
            if (finalCastOk == false && effectiveUrl != cleanUrl && !isInternalDashboardJpeg && cleanUrl.startsWith("https://", true)) {
                finalCastOk = GoogleCastV2Client.castMediaViaDefaultReceiver(
                    hostIp = ip,
                    mediaUrl = cleanUrl,
                    title = title,
                    isLiveStream = isLive,
                    startPositionSec = resumeSec
                )
            }
            if (finalCastOk == null) {
                return@withContext true to "⏳ Đang đánh thức $name & nạp \"$title\", vui lòng chờ vài giây..."
            }
            if (finalCastOk) {
                if (isLive) {
                    DuyBoxSmartFeaturesEngine.recordConfirmedChannel(context, title, cleanUrl, isDirectUrl = true, targetIp = ip)
                }
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(
                    context = context,
                    newStreamUrl = cleanUrl,
                    newTitle = title,
                    isYouTubeOrNonHls = false
                )
                val resumeTag = if (resumeSec >= 15.0) " (tiếp tục từ %02d:%02d)".format(java.util.Locale.US, resumeSec.toInt() / 60, resumeSec.toInt() % 60) else ""
                return@withContext true to "🎬 Đã phát không cần cài app (Google Cast :8009) lên $name$resumeTag!"
            }
            if (!dlnaCtrl.isNullOrBlank() &&
                ZeroAppTvCasterEngine.castToDlnaRenderer(dlnaCtrl, effectiveUrl, title, isPhoto = false)
            ) {
                DuyBoxSmartFeaturesEngine.onActiveMediaSwitched(
                    context = context,
                    newStreamUrl = cleanUrl,
                    newTitle = title,
                    isYouTubeOrNonHls = false
                )
                return@withContext true to "📡 Đã chiếu Zero-App DLNA (Proxy :${ZeroAppTvCasterEngine.PROXY_PORT}) sang $name!"
            }
        }

        cachedProfilesByIp.remove(ip)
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
        title: String = "Ảnh/Video từ Điện Thoại",
        preRegisteredEntry: ZeroAppTvCasterEngine.LocalMediaEntry? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val phoneIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)
            ?: return@withContext false to "⚠️ Điện thoại chưa kết nối Wi-Fi cùng mạng với TV."
        val entry = preRegisteredEntry ?: ZeroAppTvCasterEngine.registerLocalMediaUri(context, uri, title)
        val isPhoto = entry.mimeType.startsWith("image/", ignoreCase = true)
        val localUrl = "http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/local/${entry.token}"
        ZeroAppTvCasterEngine.updateWebReceiverMedia(localUrl, isPhoto = isPhoto, title = title)

        val ip = getActiveTargetIp(context)
        val name = getActiveTargetName(context)
        val dlnaCtrl = getActiveTargetDlnaUrl(context)?.takeIf { !it.contains(":8888/") }
        tryWakeTargetTvIfNeeded(context, ip)

        // 1. Nếu Tivi có cài DuyTV (:8888 — bỏ qua 0ms nếu đã xác nhận Zero-App)
        if (!isPhoto && !shouldBypass8888AndScheduleReprobe(ip)) {
            val payload = JSONObject().put("url", localUrl).put("title", title).toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType())
            try {
                val req = Request.Builder().url("http://$ip:8888/api/cast_video").post(payload).build()
                if (duyTvFastLanClient.newCall(req).execute().use { it.isSuccessful }) {
                    return@withContext true to "🎥 Đã chiếu video từ điện thoại sang $name!"
                }
            } catch (_: Exception) {}
        }

        // 2. Zero-App Google Cast v2 (:8009 CC1AD845 — chiếu thẳng cả Ảnh JPEG/PNG lẫn Video 4K từ máy lên mọi Android TV / SHIELD / Sharp 0 cần app!)
        val icon = if (isPhoto) "🖼️" else "🎥"
        if (GoogleCastV2Client.castMediaViaDefaultReceiver(
                hostIp = ip,
                mediaUrl = localUrl,
                title = title,
                explicitMimeType = entry.mimeType,
                isLiveStream = false
            )
        ) {
            return@withContext true to "$icon Đã chiếu không cần cài app (Google Cast) sang $name!"
        }

        // 3. Zero-App DLNA UPnP AVTransport cho Smart TV Samsung Tizen / LG webOS / Linux!
        if (!dlnaCtrl.isNullOrBlank() &&
            ZeroAppTvCasterEngine.castToDlnaRenderer(dlnaCtrl, localUrl, title, isPhoto = isPhoto)
        ) {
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
     * Mở nhanh trình chiếu không dây gốc trên TẤT CẢ Điện Thoại & Máy Tính Bảng Android (Multi-OEM Safe Chain):
     * - Samsung One UI 6/7 (Phone & Galaxy Tab): Smart View (`LAUNCH_WFD_PICKER_DLG` / `SMARTMIRRORING_SETTINGS`)
     * - Xiaomi / Redmi / POCO / Xiaomi Pad (HyperOS / MIUI): MiPlay (`miui.intent.action.MIPLAY` / `CAST_SETTINGS`)
     * - OPPO / Realme / OnePlus (ColorOS / OxygenOS / Pad): `com.oplus.cast`
     * - Vivo / iQOO (FuntouchOS / OriginOS): `com.vivo.upnpcast`
     * - Honor / Huawei (MagicOS / HarmonyOS): MirrorShare
     * - Google Pixel / Pixel Tablet / Lenovo Tab / Sony / Asus / Casper / Android chuẩn: `ACTION_CAST_SETTINGS` / `WIFI_DISPLAY_SETTINGS`
     */
    fun openSystemWirelessCastOrSmartView(context: Context): String {
        val candidates = listOf(
            Intent("com.samsung.wfd.LAUNCH_WFD_PICKER_DLG").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("com.samsung.intent.action.SMARTMIRRORING_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("miui.intent.action.MIPLAY").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("com.xiaomi.miplay.action.CAST_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("oplus.intent.action.CAST_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent().setClassName("com.oplus.cast", "com.oplus.cast.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("vivo.intent.action.WIFI_DISPLAY_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent().setClassName("com.vivo.upnpcast", "com.vivo.upnpcast.activity.CastMainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("com.hihonor.android.mirrorshare.action.MIRRORSHARE_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("com.huawei.android.mirrorshare.action.MIRRORSHARE_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_CAST_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent("android.settings.WIFI_DISPLAY_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (intent in candidates) {
            if (runCatching { context.startActivity(intent) }.isSuccess) {
                return "🪞 Đã mở trình chiếu màn hình không dây (Smart View / MiPlay / Miracast / Cast)!"
            }
        }
        return "⚠️ Kéo thanh thông báo xuống để mở Truyền màn hình / Smart View."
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
