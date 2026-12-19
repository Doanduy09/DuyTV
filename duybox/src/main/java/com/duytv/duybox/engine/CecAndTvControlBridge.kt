package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Cầu Nối Điều Khiển Toàn Hệ Sinh Thái (DuyBox Ultra):
 * 1. Giao tiếp 2 chiều với mạch ESP32-C3/S3 HDMI-CEC (Pin 13: Bật/Tắt TV, Chuyển HDMI, Âm lượng, Quạt PWM).
 * 2. Giao tiếp trực tiếp Tivi SHARP AQUOS IP Control (TCP port 10002 — không cần mạch ngoài!).
 * 3. Wake-on-LAN Magic Packet (UDP port 9) đánh thức Smart TV LG/Samsung/Sony.
 * 4. Gọi thẳng DuyTV (:app) qua localhost LAN API (:8888) hoặc Intent để chuyển kênh 0ms.
 * 5. Tìm Remote thất lạc (Remote Locator chime).
 */
object CecAndTvControlBridge {
    private const val TAG = "CecAndTvControlBridge"
    private const val PREFS = "duybox_cec_prefs"
    private const val KEY_ESP32_IP = "esp32_cec_ip"
    private const val KEY_SHARP_TV_IP = "sharp_tv_ip"
    private const val KEY_WOL_MAC = "tv_wol_mac"

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(4000, TimeUnit.MILLISECONDS)
        .callTimeout(5000, TimeUnit.MILLISECONDS)
        .build()

    fun getEsp32Ip(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ESP32_IP, "").orEmpty()

    fun setEsp32Ip(context: Context, ip: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ESP32_IP, ip.trim()).apply()
    }

    fun getSharpTvIp(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_SHARP_TV_IP, "192.168.1.169").orEmpty()

    fun setSharpTvIp(context: Context, ip: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_SHARP_TV_IP, ip.trim()).apply()
    }

    fun getWolMac(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_WOL_MAC, "28:c1:3c:3a:70:ae").orEmpty()

    fun setWolMac(context: Context, mac: String) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_WOL_MAC, mac.trim()).apply()
    }

    // --- 1. ESP32-C3 / ESP32-S3 HDMI-CEC + Fan PWM ---
    suspend fun sendEsp32CecAction(context: Context, endpoint: String): Boolean = withContext(Dispatchers.IO) {
        val ip = getEsp32Ip(context).trim()
        if (ip.isBlank()) return@withContext false
        val base = if (ip.startsWith("http", true)) ip.trimEnd('/') else "http://$ip:8080"
        val cleanEp = if (endpoint.startsWith("/")) endpoint else "/$endpoint"
        try {
            val req = Request.Builder().url("$base$cleanEp").get().build()
            httpClient.newCall(req).execute().use { it.isSuccessful }
        } catch (e: Exception) {
            Log.w(TAG, "ESP32-CEC call failed ($cleanEp): ${e.message}")
            false
        }
    }

    suspend fun syncFanPwmToEsp32(context: Context, dutyPct: Int): Boolean {
        val safe = dutyPct.coerceIn(0, 100)
        return sendEsp32CecAction(context, "/api/fan?duty=$safe")
    }

    // --- 2. SHARP AQUOS IP Control (TCP port 10002, chuẩn 8-byte ASCII + CR) ---
    private val sharpPortUnavailableUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun buildSharpIpCommand(code4: String, param: String): String {
        val c = code4.take(4).padEnd(4, ' ')
        val p = param.take(4).padEnd(4, ' ')
        return "$c$p\r"
    }

    suspend fun sendSharpIpCommand(tvIp: String, code4: String, param: String, port: Int = 10002): Boolean =
        withContext(Dispatchers.IO) {
            val cleanIp = tvIp.trim()
            if (cleanIp.isEmpty()) return@withContext false
            val key = "$cleanIp:$port"
            val now = System.currentTimeMillis()
            val blockedUntil = sharpPortUnavailableUntilMs[key] ?: 0L
            if (now < blockedUntil) return@withContext false
            try {
                Socket().use { sock ->
                    sock.connect(InetSocketAddress(cleanIp, port), 450)
                    sock.soTimeout = 1000
                    val writer = OutputStreamWriter(sock.getOutputStream(), Charsets.US_ASCII)
                    writer.write(buildSharpIpCommand(code4, param))
                    writer.flush()
                    sharpPortUnavailableUntilMs.remove(key)
                    true
                }
            } catch (e: Exception) {
                sharpPortUnavailableUntilMs[key] = now + 10 * 60_000L
                Log.w(TAG, "Sharp IP control ($key) unavailable, backing off 10m: ${e.message}")
                false
            }
        }

    // --- 3. Wake-on-LAN 102-Byte Magic Packet ---
    fun buildWolMagicPacket(macAddress: String): ByteArray? {
        val clean = macAddress.trim().replace("-", ":").split(":")
        if (clean.size != 6) return null
        val macBytes = ByteArray(6)
        for (i in 0 until 6) {
            macBytes[i] = clean[i].toIntOrNull(16)?.toByte() ?: return null
        }
        val packet = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) packet[i] = 0xFF.toByte()
        for (i in 1..16) {
            System.arraycopy(macBytes, 0, packet, i * 6, 6)
        }
        return packet
    }

    suspend fun sendWakeOnLan(macAddress: String): Boolean = withContext(Dispatchers.IO) {
        val payload = buildWolMagicPacket(macAddress) ?: return@withContext false
        try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                val pkt = DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), 9)
                sock.send(pkt)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Lệnh thông minh 1 chạm:
     * - Khi TẮT (turnOn = false): Ưu tiên tắt đúng Tivi / SHIELD TV Box đang kết nối Wi-Fi (qua :8888 SLEEP + DLNA Stop + Sharp POWR0 + ESP32-CEC Standby).
     * - Khi BẬT (turnOn = true): Đánh thức đúng Tivi / SHIELD TV Box đang chọn (qua :8888 open_app + Sharp POWR1 + ESP32-CEC + Wake-on-LAN).
     */
    suspend fun powerTv(
        context: Context,
        turnOn: Boolean,
        explicitTargetIp: String? = null,
        explicitTargetName: String? = null
    ): String {
        val activeIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(context)
        val activeName = explicitTargetName?.trim()?.takeIf { it.isNotBlank() }
            ?: if (activeIp == WirelessTvCastEngine.getActiveTargetIp(context)) WirelessTvCastEngine.getActiveTargetName(context)
            else WirelessTvCastEngine.friendlyTvName(activeIp, activeIp)

        if (!turnOn) {
            if (activeIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                val multiTvIsolated = !explicitTargetIp.isNullOrBlank() ||
                    PerTvWorkspaceEngine.ensureLoaded(context).size >= 2
                val (ok, msg) = WirelessTvCastEngine.powerOffTargetTvOrBox(
                    context = context,
                    targetIp = activeIp,
                    targetName = activeName,
                    cascadeCompanionTvs = !multiTvIsolated
                )
                if (ok) return msg
            }
            if (explicitTargetIp.isNullOrBlank()) {
                val cecOk = sendEsp32CecAction(context, "/api/cec/standby")
                if (cecOk) return "✅ Đã gửi lệnh HDMI-CEC TẮT Tivi!"
                val sharpIp = getSharpTvIp(context)
                if (sharpIp.isNotBlank() && sendSharpIpCommand(sharpIp, "POWR", "0")) {
                    return "✅ Đã TẮT Tivi Sharp qua IP Control!"
                }
            }
            return "⚠️ Không phản hồi nguồn từ $activeName — Tivi/Box có thể đã tắt sẵn."
        }

        // turnOn == true: Đánh thức đúng Tivi đích & truyền ngay Hệ Điều Hành Google TV 1080p độc lập lên Tivi đó!
        var wokeAny = false
        val mac = getWolMac(context)
        if (mac.isNotBlank() && sendWakeOnLan(mac)) {
            wokeAny = true
        }
        if (explicitTargetIp.isNullOrBlank() && sendEsp32CecAction(context, "/api/cec/power_on")) {
            wokeAny = true
        }
        if (activeIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
            BluetoothRemoteEngine.lockOrAddTvRoom(context, activeIp, activeName)
            val sharpIp = getSharpTvIp(context)
            if ((activeIp == "192.168.1.169" || activeIp == sharpIp) && sendSharpIpCommand(activeIp, "POWR", "1")) {
                wokeAny = true
            }
            if (AtvRemoteV2Client.sendKeyEvent(context, activeIp, android.view.KeyEvent.KEYCODE_WAKEUP)) {
                wokeAny = true
            }
            if (AdbLanPowerClient.sendKeyEvent(context, activeIp, android.view.KeyEvent.KEYCODE_WAKEUP)) {
                wokeAny = true
            }
            if (GoogleCastV2Client.wakeTvDisplayViaCastV2(activeIp)) {
                wokeAny = true
            }
            val (projOk, projMsg) = DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(
                context = context.applicationContext,
                silentIfBusy = false,
                explicitTargetIp = activeIp
            )
            BluetoothRemoteEngine.noteTvConfirmedAwake(activeIp)
            if (projOk) return "⚡ Đã đánh thức & truyền Hệ Điều Hành TV Box lên $activeName ($activeIp)! $projMsg"
            val (opened, openMsg) = WirelessTvCastEngine.openAppOnActiveTv(
                context, "duytv", "DuyTV 4K", explicitTargetIp = activeIp, explicitTargetName = activeName
            )
            if (opened) return openMsg
            if (wokeAny) return "✅ Đã đánh thức màn hình $activeName ($activeIp)!"
        } else {
            val sharpIp = getSharpTvIp(context)
            if (sharpIp.isNotBlank() && sendSharpIpCommand(sharpIp, "POWR", "1")) {
                return "✅ Đã BẬT Tivi Sharp qua IP Control!"
            }
        }
        if (wokeAny) return "✅ Đã gửi lệnh đánh thức Tivi (WoL / HDMI-CEC)!"
        return "⚠️ Chưa đánh thức được $activeName — hãy kiểm tra nguồn điện Tivi/Box."
    }

    // --- 4. Cầu nối 0ms tới DuyTV (:app) đang chạy trên cùng máy Z Flip5 ---
    data class DuyTvLiveStatus(
        val online: Boolean = false,
        val playing: Boolean = false,
        val title: String = "",
        val episode: String = "",
        val screen: String = "",
        val availableServers: List<String> = emptyList(),
        val rttMs: Int = -1,
        val volumePct: Int = -1,
        val isMuted: Boolean = false,
        val positionSec: Double = 0.0,
        val playerStateLabel: String = "",
        val isStandbyReachable: Boolean = false
    ) {
        fun wifiHealthBadge(): String = when {
            isStandbyReachable && rttMs >= 0 -> "💤 Chờ bật · ${rttMs}ms"
            isStandbyReachable -> "💤 Chờ bật"
            !online || rttMs < 0 -> ""
            rttMs <= 45 -> "📶 ${rttMs}ms"
            rttMs <= 120 -> "🟡 ${rttMs}ms"
            else -> "🔴 ${rttMs}ms"
        }
    }

    suspend fun pollLocalDuyTvStatus(): DuyTvLiveStatus = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("http://127.0.0.1:8888/api/status").get().build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@withContext DuyTvLiveStatus()
                val j = JSONObject(res.body?.string().orEmpty())
                DuyTvLiveStatus(
                    online = j.optString("status") == "ok",
                    playing = j.optBoolean("playing", false),
                    title = j.optString("title", ""),
                    episode = j.optString("episode", ""),
                    screen = j.optString("screen", "")
                )
            }
        } catch (_: Exception) {
            DuyTvLiveStatus()
        }
    }

    suspend fun sendCommandToLocalDuyTv(context: Context, command: String): Boolean {
        val (ok, _) = WirelessTvCastEngine.sendCommandToActiveTv(context, command)
        return ok
    }

    fun launchDuyTvApp(
        context: Context,
        streamUrl: String? = null,
        channelName: String? = null
    ): Boolean {
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage("com.duytv.app")
            ?: pm.getLaunchIntentForPackage("com.duytv.app")
            ?: return false
        intent.putExtra("enable_super_tvbox", true)
        if (!streamUrl.isNullOrBlank() && !channelName.isNullOrBlank()) {
            intent.putExtra("stream_url", streamUrl.trim())
            intent.putExtra("channel_name", channelName.trim())
        } else {
            intent.putExtra("open_home", true)
        }
        val extId = DuyBoxHardwareCore.findExternalDisplayId(context)
        return if (extId != null) {
            DuyBoxHardwareCore.launchActivityOnDisplay(context, intent, extId)
        } else {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    // --- 5. Tìm Remote thất lạc (NVIDIA SHIELD Remote Locator) ---
    fun playRemoteLocatorChime() {
        Thread({
            var tg: ToneGenerator? = null
            try {
                tg = ToneGenerator(AudioManager.STREAM_MUSIC, 90)
                repeat(4) {
                    tg.startTone(ToneGenerator.TONE_PROP_BEEP2, 220)
                    Thread.sleep(360)
                }
            } catch (_: Exception) {
            } finally {
                try { tg?.release() } catch (_: Exception) {}
            }
        }, "duybox-remote-locator").start()
    }
}
