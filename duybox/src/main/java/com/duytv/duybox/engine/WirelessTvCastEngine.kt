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
    private val reconnectMutex = Mutex()
    private val bgBeamScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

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

    internal fun isAudioOnlyCastDevice(rawName: String): Boolean {
        val lower = rawName.trim().lowercase()
        return lower.contains("soundbar") || lower.contains("bose") ||
            lower.contains("nest audio") || lower.contains("home mini") || lower.contains("nest mini")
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
        if (cleanRaw.contains("AQUOS", ignoreCase = true) || cleanRaw.contains("SHARP", ignoreCase = true)) {
            return "Tivi SHARP"
        }
        if (cleanRaw.contains("SHIELD", ignoreCase = true)) {
            return "SHIELD TV"
        }
        val isGenericName = cleanRaw.isEmpty() ||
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
        val configuredSharp = CecAndTvControlBridge.getSharpTvIp(context).trim()
        val ips = linkedSetOf("192.168.1.218", "192.168.1.169")
        if (configuredSharp.isNotEmpty()) ips.add(configuredSharp)
        ips.addAll(getRememberedIps(context).filter { it != LOCAL_HOST_IP && it != phoneIp })
        val activeIp = getActiveTargetIp(context)
        val savedRawName = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TARGET_NAME, "").orEmpty()
        if (activeIp != LOCAL_HOST_IP && activeIp != phoneIp) ips.add(activeIp)
        ips.remove(phoneIp)

        val rawStatuses = coroutineScope {
            ips.mapNotNull { ip ->
                async {
                    val probed = probeSingleHost(ip)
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

        // Gộp trùng tên thân thiện (ưu tiên Tivi có DuyTV :8888 online -> đang thức -> đang chọn)
        rawStatuses
            .sortedWith(
                compareByDescending<LinkedTvQuickStatus> { it.duyTvOnline }
                    .thenByDescending { it.reachable }
                    .thenByDescending { it.ip == activeIp }
            )
            .distinctBy { status ->
                if (status.friendlyName.startsWith("Tivi (")) status.ip else status.friendlyName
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
        val cleanIp = ip.trim().ifBlank { LOCAL_HOST_IP }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val remembered = getRememberedIps(context).toMutableSet()
        if (cleanIp != LOCAL_HOST_IP) remembered.add(cleanIp)
        val editor = prefs.edit()
            .putString(KEY_TARGET_IP, cleanIp)
            .putString(KEY_TARGET_NAME, name.trim().ifBlank { cleanIp })
            .putStringSet(KEY_REMEMBERED_IPS, remembered)
        if (dlnaControlUrl != null) editor.putString(KEY_TARGET_DLNA_URL, dlnaControlUrl.trim())
        if (udn != null) editor.putString(KEY_TARGET_UDN, udn.trim())
        if (dialAppBaseUrl != null) editor.putString(KEY_TARGET_DIAL_URL, dialAppBaseUrl.trim())
        editor.apply()
        if (lockCurrentSession) {
            sessionLocked.set(true)
        }
        com.duytv.duybox.DuyBoxCastSessionService.syncWithActiveSession(context)
    }

    // [VERIFIED-GOLDEN: persistent-cast-session-and-auto-reconnect | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    fun isSessionLocked(): Boolean = sessionLocked.get()

    fun lockSession() {
        sessionLocked.set(true)
    }

    fun disconnectSession() {
        sessionLocked.set(false)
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

        if (cleanIp != LOCAL_HOST_IP && cleanIp.isNotEmpty()) {
            val dlnaCtrl = getActiveTargetDlnaUrl(context)
            if (!dlnaCtrl.isNullOrBlank()) {
                try {
                    if (ZeroAppTvCasterEngine.sendDlnaTransportAction(dlnaCtrl, "Stop")) {
                        anySuccess = true
                    }
                } catch (_: Exception) {}
            }

            // Ưu tiên endpoint /api/dpad SLEEP của DuyTV v2.16.5+ (trên Android 9+ SDK >= 28 sẽ gọi GLOBAL_ACTION_LOCK_SCREEN trả dispatched=true)
            var sleepSent = false
            try {
                val sleepBody = JSONObject().put("key", "SLEEP").toString()
                    .toRequestBody("application/json; charset=utf-8".toMediaType())
                val req = Request.Builder().url("http://$cleanIp:8888/api/dpad").post(sleepBody).build()
                actionClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val j = try { JSONObject(res.body?.string().orEmpty()) } catch (_: Exception) { JSONObject() }
                        if (j.optBoolean("dispatched", false)) {
                            sleepSent = true
                            anySuccess = true
                        }
                    }
                }
            } catch (_: Exception) {}

            // Tivi đã ghép mã PIN Google TV Remote v2 (:6466): tắt nguồn phần cứng chuẩn Google TV không cần ADB!
            if (!sleepSent && AtvRemoteV2Client.sendKeyEvent(context, cleanIp, android.view.KeyEvent.KEYCODE_SLEEP)) {
                sleepSent = true
                anySuccess = true
            }

            // Tivi Android 8.0 (SDK 26 như Tivi SHARP AQUOS) hoặc TV đang mở YouTube/ngoài DuyTV: bắn trực tiếp KEYCODE_SLEEP (223) qua ADB TCP :5555!
            if (!sleepSent) {
                if (AdbLanPowerClient.sendKeyEvent(context, cleanIp, android.view.KeyEvent.KEYCODE_SLEEP)) {
                    sleepSent = true
                    anySuccess = true
                }
            }

            if (!sleepSent) {
                try {
                    val cmdBody = JSONObject().put("command", "tắt tivi").toString()
                        .toRequestBody("application/json; charset=utf-8".toMediaType())
                    val req = Request.Builder().url("http://$cleanIp:8888/api/command").post(cmdBody).build()
                    if (actionClient.newCall(req).execute().use { it.isSuccessful }) {
                        anySuccess = true
                    }
                } catch (_: Exception) {}
            }

            val configuredSharp = CecAndTvControlBridge.getSharpTvIp(context)
            if (cleanIp == "192.168.1.169" || cleanIp == configuredSharp || friendly.contains("SHARP", ignoreCase = true)) {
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
                                        if (AdbLanPowerClient.sendKeyEvent(context, compIp, android.view.KeyEvent.KEYCODE_SLEEP, pairingWaitMs = 1500)) {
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
            if (savedIp == LOCAL_HOST_IP) return@withLock null
            val savedName = getActiveTargetName(context)
            val savedUdn = getActiveTargetUdn(context)

            // Bước 1: Fast-probe IP đã lưu (<450ms)
            probeSingleHost(savedIp)?.let { fastHit ->
                val dlnaUrl = getActiveTargetDlnaUrl(context)
                    ?: if (fastHit.duyTvOnline) "http://$savedIp:8888/upnp/control/AVTransport" else null
                val merged = fastHit.copy(dlnaControlUrl = dlnaUrl)
                setActiveTarget(
                    context = context,
                    ip = merged.ip,
                    name = merged.name,
                    dlnaControlUrl = merged.dlnaControlUrl,
                    lockCurrentSession = true
                )
                return@withLock merged
            }

            // Bước 2: Quét toàn mạng LAN (mDNS + SSDP DLNA/DIAL + Subnet :8888) phòng trường hợp TV đổi IP sau khi khởi động lại
            val discovered = discoverWirelessTvs(context)
            val relocated = relocateSavedTvOnLan(savedIp, savedName, savedUdn, discovered)
            if (relocated != null) {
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
        val saved = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_REMEMBERED_IPS, emptySet()).orEmpty()
        return saved + setOf("192.168.1.218", "192.168.1.169")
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
                pairingWaitMs = 2500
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
        appLabel: String = targetPkgOrName
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val ip = getActiveTargetIp(context)
        val tvName = getActiveTargetName(context)
        val norm = targetPkgOrName.trim().lowercase()

        if (ip == LOCAL_HOST_IP) {
            val ok = if (norm == "duytv" || norm == "com.duytv.app") {
                CecAndTvControlBridge.launchDuyTvApp(context)
            } else {
                InstalledTvAppsCatalog.launchInstalledApp(context, targetPkgOrName)
            }
            return@withContext ok to if (ok) "📱 Đang mở $appLabel trên máy này..." else "⚠️ Không mở được $appLabel trên máy này"
        }

        // 0. Nếu người dùng yêu cầu mở YouTube / Màn hình chính YouTube TV: ưu tiên đưa thẳng vào Trang Chủ Đề Xuất (0 dính "Who's watching?", 0 kẹt trang tìm kiếm cũ!)
        if (norm == "youtube" || norm == "youtube_home") {
            if (AdbLanPowerClient.launchYouTubeMainHomeIfAuthorized(context, ip, forceFreshHome = true)) {
                return@withContext true to "📺 Đã mở thẳng Màn hình chính YouTube TV trên $tvName!"
            }
        }

        // 1. Gọi endpoint chuyên biệt /api/open_app của DuyTV v2.16.4+ trên Tivi trước (đánh thức màn hình qua Android PowerManager, tránh lệnh POWR1 của Sharp tự nhảy sang trình TV ăng-ten!)
        val body = JSONObject()
            .put("target", targetPkgOrName)
            .put("label", appLabel)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        try {
            val req = Request.Builder().url("http://$ip:8888/api/open_app").post(body).build()
            val ok = actionClient.newCall(req).execute().use { it.isSuccessful }
            if (ok) {
                return@withContext true to "📺 Đã mở $appLabel trực tiếp trên $tvName!"
            }
        } catch (_: Exception) {}

        // Chỉ khi cổng :8888 tắt sâu mới bắn gói đánh thức nguồn phần cứng POWR1
        tryWakeTargetTvIfNeeded(context, ip)

        // 2. Dự phòng cho Tivi chạy DuyTV bản cũ qua /api/command ("mở ứng dụng ...")
        val fallbackCmd = if (norm == "duytv" || norm == "com.duytv.app") {
            "mở ứng dụng duytv"
        } else {
            "mở ứng dụng $appLabel"
        }
        val cmdBody = JSONObject().put("command", fallbackCmd).toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        try {
            val req = Request.Builder().url("http://$ip:8888/api/command").post(cmdBody).build()
            val ok = actionClient.newCall(req).execute().use { it.isSuccessful }
            if (ok) {
                return@withContext true to "📺 Đã mở $appLabel trên $tvName!"
            }
        } catch (_: Exception) {}

        // 3. Dự phòng cho Smart TV / Google TV không cài DuyTV khi mở YouTube (DIAL body rỗng mở thẳng Trang Chủ YouTube TV, KHÔNG mở video cũ cố định!)
        if (norm.contains("youtube") || appLabel.contains("youtube", ignoreCase = true)) {
            if (ZeroAppTvCasterEngine.launchYouTubeHomeViaDial(ip, getActiveTargetDialUrl(context))) {
                return@withContext true to "📺 Đã mở Trang Chủ YouTube TV (DIAL) trên $tvName!"
            }
        }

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
        mediaUri: Uri?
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
            } else if (geminiSuggestions.size > 1) {
                PhoneGeminiBridgeEngine.publishSharedSuggestions(geminiSuggestions)
                try {
                    val pickerIntent = Intent(appCtx, com.duytv.duybox.MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    appCtx.startActivity(pickerIntent)
                } catch (_: Exception) {}
                return
            }
            mainHandler.post {
                Toast.makeText(appCtx, "⚠️ Không tìm thấy link video hoặc gợi ý phim để chiếu lên Tivi", Toast.LENGTH_SHORT).show()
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
                castLocalFileUriToActiveTv(appCtx, mediaUri!!, title)
            }
            mainHandler.post {
                Toast.makeText(appCtx, resultMsg, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Điều hướng con trỏ D-Pad thực thụ (UP / DOWN / LEFT / RIGHT / CENTER / BACK / HOME) trên màn hình Android TV.
     */
    suspend fun sendDpadToActiveTv(context: Context, keyName: String): Pair<Boolean, String> =
        withContext(Dispatchers.IO) {
            val ip = getActiveTargetIp(context)
            val tvName = getActiveTargetName(context)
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

                val hwKeyCode = AdbLanPowerClient.mapDpadNameToKeyCode(norm)
                if (hwKeyCode != null && AtvRemoteV2Client.sendKeyEvent(context, ip, hwKeyCode)) {
                    return@withContext true to "🎮 Đã điều khiển Google TV [:6466 $norm] trên $tvName"
                }
                if (hwKeyCode != null && AdbLanPowerClient.sendKeyEvent(context, ip, hwKeyCode)) {
                    return@withContext true to "🎮 Đã bấm phím [$norm] toàn hệ thống trên $tvName"
                }
            }
            val fallback = when (norm) {
                "BACK" -> "quay lại"
                "HOME" -> "về trang chủ"
                "UP" -> "kênh tiếp"
                "DOWN" -> "kênh trước"
                else -> "tạm dừng"
            }
            sendCommandToActiveTv(context, fallback)
        }
    // [/VERIFIED-GOLDEN]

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
            tryWakeTargetTvIfNeeded(context, ip)
            if (ip == LOCAL_HOST_IP) {
                val launched = CecAndTvControlBridge.launchDuyTvApp(context)
                return@withContext launched to if (launched) "📺 Đang mở DuyTV cục bộ..." else "⚠️ Chưa cài DuyTV cục bộ"
            }
            // Retry :8888/api/command 1 lần sau khi đánh thức TV (tránh hụt lệnh đầu tiên lúc TV vừa thoát Standby)
            try {
                delay(650L)
                val retryReq = Request.Builder().url("http://$ip:8888/api/command").post(body).build()
                val retryOk = actionClient.newCall(retryReq).execute().use { it.isSuccessful }
                if (retryOk) {
                    return@withContext true to "📡 Đã đánh thức & gửi sang $name: \"$command\""
                }
            } catch (_: Exception) {}

            // Dự phòng Zero-App cho Tivi KHÔNG cài DuyTV: tự chuyển lệnh mở kênh sang luồng HLS DLNA Proxy :8899 + Web /tv!
            val dlnaCtrl = getActiveTargetDlnaUrl(context)
            val lowerCmd = command.trim().lowercase()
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
            val zeroAppStream = ZeroAppTvCasterEngine.resolveZeroAppStreamForCommand(command)
            if (zeroAppStream != null) {
                return@withContext castVideoUrlToActiveTv(
                    context = context,
                    mediaUrl = zeroAppStream.streamUrl,
                    title = zeroAppStream.title,
                    usePhoneProxy = true
                )
            }

            false to "⚠️ Không kết nối được $name ($ip) — hãy kiểm tra Tivi đã bật nguồn/Wi-Fi chưa."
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

        if (ip == LOCAL_HOST_IP && isYt) {
            try {
                val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(ytIntent)
                return@withContext true to "▶️ Đã mở $title trực tiếp trên máy!"
            } catch (_: Exception) {}
        }

        // 1. Ưu tiên DuyTV :8888/api/cast_video (tự đánh thức TV qua Android PowerManager + bật YouTube 4K/8K gốc hoặc Media3 4K trên TV!)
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

        tryWakeTargetTvIfNeeded(context, ip)

        // 2. Nếu là link YouTube 4K/8K mà Tivi KHÔNG cài DuyTV -> gọi thẳng app YouTube gốc trên Smart TV qua chuẩn DIAL (:8008 / :8080)!
        if (isYt) {
            val dialBase = getActiveTargetDialUrl(context)
            if (ZeroAppTvCasterEngine.launchYouTubeViaDial(ip, cleanUrl, dialBase)) {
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

        // 3. Zero-App DLNA UPnP AVTransport (SetAVTransportURI + DIDL-Lite + Play) cho mọi TV Samsung/LG/Sony chưa cài app!
        if (!isYt) {
            val targetDlnaUrl = dlnaCtrl ?: "http://$ip:8888/upnp/control/AVTransport"
            if (ZeroAppTvCasterEngine.castToDlnaRenderer(targetDlnaUrl, effectiveUrl, title, isPhoto = false)) {
                return@withContext true to "📡 Đã chiếu Zero-App DLNA (Proxy :${ZeroAppTvCasterEngine.PROXY_PORT}) sang $name!"
            }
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
