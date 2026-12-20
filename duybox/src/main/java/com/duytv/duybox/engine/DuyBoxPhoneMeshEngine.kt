package com.duytv.duybox.engine

import android.content.Context
import android.view.KeyEvent
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * DuyBoxPhoneMeshEngine (v6.1.0 — Karpathy Surgical & Anti-Bloat):
 * Liên kết Mesh 2 (hoặc nhiều) điện thoại để mở rộng tầm phủ sóng Remote Bluetooth & Giọng nói "Lâm ơi"
 * xuyên qua nhiều tầng sàn bê tông (Tầng Trệt -> Lầu 1 -> Lầu 2 -> Lầu 3 -> Lầu 4, khoảng cách 20m – 100m+):
 * - Điện thoại #1 (vd: Z Flip5 đặt Tầng Trệt) đóng vai trò `MASTER_HUB`.
 * - Điện thoại #2 (vd: Z Flip3 đặt Lầu 2, kẹp giữa phủ Bluetooth cho cả Lầu 1, Lầu 2 & Lầu 3!) đóng vai trò `SATELLITE_NODE`
 *   (hoặc bắc cầu nhiều chặng `hopTtl = 3` từ Lầu 4 -> Lầu 2 -> Tầng Trệt).
 * - Kể cả khi CẢ 2 ĐIỆN THOẠI ĐỀU ĐANG TẮT MÀN HÌNH, bấm Remote Bluetooth ở Lầu 2 sẽ được Z Flip3 thu và bắn gói tin
 *   Wi-Fi/Mesh (<8ms) kèm `eventId` chống lặp (400ms dedup) về Z Flip5 để đánh thức & điều khiển đúng Tivi Lầu 2.
 * - Tự phục hồi (Zero Single-Point-Of-Failure): Nếu Trạm Chủ tạm mất kết nối, Trạm Vệ Tinh tự điều khiển trực tiếp Tivi tầng đó!
 */
// [VERIFIED-GOLDEN: multi-phone-bluetooth-and-voice-mesh-engine | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
object DuyBoxPhoneMeshEngine {

    private const val PREFS = "duybox_phone_mesh_v61"
    private const val KEY_ROLE = "mesh_role"
    private const val KEY_MASTER_IP = "master_hub_ip"
    private const val KEY_ASSIGNED_TV_IP = "assigned_floor_tv_ip"
    private const val KEY_FLOOR_LABEL = "floor_label"
    private const val DEDUP_WINDOW_MS = 420L
    const val MAX_MESH_HOP_TTL = 3

    enum class MeshRole(val code: String) {
        MASTER_HUB("MASTER_HUB"),
        SATELLITE_NODE("SATELLITE_NODE")
    }

    data class MeshConfig(
        val role: MeshRole = MeshRole.MASTER_HUB,
        val masterHubIp: String = "",
        val assignedFloorTvIp: String = "",
        val floorLabel: String = "Tầng Trệt"
    )

    private val meshFastClient = OkHttpClient.Builder()
        .connectTimeout(650, TimeUnit.MILLISECONDS)
        .readTimeout(1200, TimeUnit.MILLISECONDS)
        .callTimeout(1800, TimeUnit.MILLISECONDS)
        .build()

    private val seqGen = AtomicLong(1L)
    private val recentEventById = ConcurrentHashMap<String, Long>()
    private val recentKeyOriginByFp = ConcurrentHashMap<String, Pair<String, Long>>() // fp -> (originTag, tsMs)
    private val activeSatellitesMap = ConcurrentHashMap<String, String>() // ip -> floorLabel
    private val forwardedCount = AtomicLong(0L)
    private val receivedMeshCount = AtomicLong(0L)

    fun getForwardedMeshEventCount(): Long = forwardedCount.get()
    fun getReceivedMeshEventCount(): Long = receivedMeshCount.get()

    fun getConfiguredMeshSecret(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("mesh_shared_secret", "").orEmpty().trim()

    fun readConfig(context: Context): MeshConfig {
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val roleStr = sp.getString(KEY_ROLE, MeshRole.MASTER_HUB.code).orEmpty()
        val role = if (roleStr == MeshRole.SATELLITE_NODE.code) MeshRole.SATELLITE_NODE else MeshRole.MASTER_HUB
        return MeshConfig(
            role = role,
            masterHubIp = sp.getString(KEY_MASTER_IP, "").orEmpty().trim(),
            assignedFloorTvIp = sp.getString(KEY_ASSIGNED_TV_IP, "").orEmpty().trim(),
            floorLabel = sp.getString(KEY_FLOOR_LABEL, if (role == MeshRole.MASTER_HUB) "Tầng Trệt" else "Lầu 2").orEmpty()
        )
    }

    fun configureMeshNode(
        context: Context,
        role: MeshRole,
        masterHubIp: String = "",
        assignedFloorTvIp: String = "",
        floorLabel: String = "",
        meshSharedSecret: String = ""
    ): MeshConfig {
        val cleanMaster = masterHubIp.trim()
        val cleanTv = assignedFloorTvIp.trim()
        val cleanLabel = floorLabel.trim().ifEmpty {
            if (role == MeshRole.MASTER_HUB) "Tầng Trệt (Master)" else "Lầu 2 (Vệ Tinh)"
        }
        val ed = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ROLE, role.code)
            .putString(KEY_MASTER_IP, cleanMaster)
            .putString(KEY_ASSIGNED_TV_IP, cleanTv)
            .putString(KEY_FLOOR_LABEL, cleanLabel)
        if (meshSharedSecret.isNotBlank()) {
            ed.putString("mesh_shared_secret", meshSharedSecret.trim())
        }
        ed.apply()
        if (role == MeshRole.MASTER_HUB && DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(cleanMaster)) {
            DuyBoxRouterRelayEngine.registerPeerLanNode(cleanMaster, makePreferred = false)
        }
        return readConfig(context)
    }

    fun noteSatelliteHeartbeat(satelliteIp: String, floorLabel: String) {
        val clean = satelliteIp.trim()
        if (DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(clean)) {
            activeSatellitesMap[clean] = floorLabel.ifBlank { "Trạm Vệ Tinh ($clean)" }
            DuyBoxRouterRelayEngine.registerPeerLanNode(clean, makePreferred = false)
        }
    }

    fun getKnownSatellites(): Map<String, String> = activeSatellitesMap.toMap()

    /**
     * Chống lặp phím kép (Echo Loop / Staircase Dual-Reception Guard):
     * - Nếu cùng `eventId` đi vòng qua nhiều chặng Mesh -> chặn 100% (cửa sổ 5s).
     * - Nếu 1 chiếc Remote Bluetooth đứng ở cầu thang giữa Tầng Trệt & Lầu 1/2 khiến 2 điện thoại khác nhau (`originA != originB`)
     *   cùng thu được 1 cú bấm trong 420ms -> chỉ thực thi cú đầu tiên, chặn bản sao từ máy thứ 2!
     * - Nếu người dùng bấm nhanh liên tiếp `DOWN, DOWN, DOWN` hoặc `VOL_UP` (150ms/lần) trên CÙNG 1 máy (`originA == originB`, khác `eventId`)
     *   -> cho qua 100% mượt mà không nuốt phím!
     */
    internal fun shouldAcceptMeshKeyEventPure(
        eventId: String,
        originTag: String,
        descriptorOrFloor: String,
        keyToken: String,
        hopTtl: Int,
        nowMs: Long,
        seenEvents: MutableMap<String, Long>,
        seenKeyOrigins: MutableMap<String, Pair<String, Long>>
    ): Boolean {
        if (hopTtl <= 0) return false
        val cleanId = eventId.trim()
        if (cleanId.isNotEmpty()) {
            val prev = seenEvents[cleanId]
            if (prev != null && nowMs - prev < 5_000L) return false
            seenEvents[cleanId] = nowMs
        }
        val cleanOrigin = originTag.trim().ifEmpty { "UNKNOWN" }
        val fp = "${descriptorOrFloor.trim()}|${keyToken.trim().uppercase()}"
        val prevOriginTs = seenKeyOrigins[fp]
        if (prevOriginTs != null &&
            prevOriginTs.first != cleanOrigin &&
            nowMs - prevOriginTs.second in 0 until DEDUP_WINDOW_MS
        ) {
            return false
        }
        seenKeyOrigins[fp] = cleanOrigin to nowMs
        if (seenEvents.size > 256) {
            val cutoff = nowMs - 10_000L
            seenEvents.entries.removeIf { it.value < cutoff }
            seenKeyOrigins.entries.removeIf { it.value.second < cutoff }
        }
        return true
    }

    fun noteLocalMasterKeyDispatched(descriptor: String, keyCode: Int) {
        val tok = mapAndroidKeyCodeToMeshKeyTokenPure(keyCode) ?: return
        val fp = "${descriptor.trim()}|$tok"
        recentKeyOriginByFp[fp] = "LOCAL_MASTER" to System.currentTimeMillis()
    }

    fun shouldAcceptIncomingMeshEvent(
        eventId: String,
        originIp: String,
        descriptorOrFloor: String,
        keyToken: String,
        hopTtl: Int
    ): Boolean {
        val accepted = shouldAcceptMeshKeyEventPure(
            eventId = eventId,
            originTag = originIp,
            descriptorOrFloor = descriptorOrFloor,
            keyToken = keyToken,
            hopTtl = hopTtl,
            nowMs = System.currentTimeMillis(),
            seenEvents = recentEventById,
            seenKeyOrigins = recentKeyOriginByFp
        )
        if (accepted) receivedMeshCount.incrementAndGet()
        return accepted
    }

    internal fun mapAndroidKeyCodeToMeshKeyTokenPure(keyCode: Int): String? = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_UP -> "UP"
        KeyEvent.KEYCODE_DPAD_DOWN -> "DOWN"
        KeyEvent.KEYCODE_DPAD_LEFT -> "LEFT"
        KeyEvent.KEYCODE_DPAD_RIGHT -> "RIGHT"
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BUTTON_A -> "OK"
        KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BUTTON_B -> "BACK"
        KeyEvent.KEYCODE_HOME -> "HOME"
        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> "CH_UP"
        KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "CH_DOWN"
        KeyEvent.KEYCODE_VOLUME_UP -> "VOL_UP"
        KeyEvent.KEYCODE_VOLUME_DOWN -> "VOL_DOWN"
        KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_MUTE -> "MUTE"
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> "PLAY_PAUSE"
        KeyEvent.KEYCODE_WAKEUP -> "WAKEUP"
        KeyEvent.KEYCODE_SLEEP -> "SLEEP"
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_TV_POWER, KeyEvent.KEYCODE_AVR_POWER, KeyEvent.KEYCODE_STB_POWER -> "POWER"
        KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_F1 -> "LIVE_TV"
        KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_F2 -> "MOVIES"
        KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_F3 -> "YOUTUBE"
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> (keyCode - KeyEvent.KEYCODE_0).toString()
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> (keyCode - KeyEvent.KEYCODE_NUMPAD_0).toString()
        else -> null
    }

    internal fun mapMeshKeyTokenToAndroidKeyCodePure(token: String): Int? = when (token.trim().uppercase()) {
        "UP" -> KeyEvent.KEYCODE_DPAD_UP
        "DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
        "LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
        "RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "OK", "ENTER" -> KeyEvent.KEYCODE_DPAD_CENTER
        "BACK" -> KeyEvent.KEYCODE_BACK
        "HOME" -> KeyEvent.KEYCODE_HOME
        "CH_UP" -> KeyEvent.KEYCODE_CHANNEL_UP
        "CH_DOWN" -> KeyEvent.KEYCODE_CHANNEL_DOWN
        "VOL_UP" -> KeyEvent.KEYCODE_VOLUME_UP
        "VOL_DOWN" -> KeyEvent.KEYCODE_VOLUME_DOWN
        "MUTE" -> KeyEvent.KEYCODE_VOLUME_MUTE
        "PLAY_PAUSE" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        "WAKEUP" -> KeyEvent.KEYCODE_WAKEUP
        "SLEEP" -> KeyEvent.KEYCODE_SLEEP
        "POWER", "TV_POWER" -> KeyEvent.KEYCODE_POWER
        "LIVE_TV", "RED" -> KeyEvent.KEYCODE_PROG_RED
        "MOVIES", "GREEN" -> KeyEvent.KEYCODE_PROG_GREEN
        "YOUTUBE", "YELLOW" -> KeyEvent.KEYCODE_PROG_YELLOW
        "0", "1", "2", "3", "4", "5", "6", "7", "8", "9" -> KeyEvent.KEYCODE_0 + (token.trim()[0] - '0')
        else -> null
    }

    private val meshIoScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    /**
     * Gửi bất đồng bộ 0ms trên luồng nền (an toàn gọi trực tiếp từ `onKeyEvent` / `dispatchKeyEvent` Main Thread mà 0 bao giờ dính `NetworkOnMainThreadException`!).
     */
    fun dispatchBtKeyViaMeshAsync(
        context: Context,
        keyCode: Int,
        descriptor: String,
        vpKey: String,
        remoteName: String
    ) {
        val appCtx = context.applicationContext
        meshIoScope.launch {
            tryForwardBtKeyViaMesh(appCtx, keyCode, descriptor, vpKey, remoteName)
        }
    }

    /**
     * Khi máy hiện tại là `SATELLITE_NODE` (vd: Z Flip3 đặt ở Lầu 2, màn hình đang TẮT hoặc BẬT):
     * Thu sóng Remote Bluetooth của Lầu 1/2/3 rồi chuyển tiếp tức thì (<8ms) về `MASTER_HUB` (Z Flip5 ở Tầng Trệt).
     * Nếu `MASTER_HUB` không phản hồi, trả về `false` để máy Vệ Tinh tự điều khiển trực tiếp Tivi Lầu 2 (0 bao giờ đứt lệnh!).
     */
    fun tryForwardBtKeyViaMesh(
        context: Context,
        keyCode: Int,
        descriptor: String,
        vpKey: String,
        remoteName: String
    ): Boolean {
        val cfg = readConfig(context)
        if (cfg.role != MeshRole.SATELLITE_NODE) return false
        val localIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context).orEmpty()
        val masterIp = cfg.masterHubIp
        if (!DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(masterIp) || masterIp == localIp) return false
        val token = mapAndroidKeyCodeToMeshKeyTokenPure(keyCode) ?: return false
        val evId = "${localIp}_${System.currentTimeMillis()}_${seqGen.incrementAndGet()}"

        val payload = JSONObject()
            .put("type", "mesh_bt_event")
            .put("eventId", evId)
            .put("originIp", localIp)
            .put("floorLabel", cfg.floorLabel)
            .put("tvIp", cfg.assignedFloorTvIp)
            .put("key", token)
            .put("descriptor", descriptor)
            .put("vpKey", vpKey)
            .put("remoteName", remoteName)
            .put("hopTtl", MAX_MESH_HOP_TTL)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())

        return try {
            val secret = getConfiguredMeshSecret(context)
            val req = Request.Builder()
                .url("http://$masterIp:${ZeroAppTvCasterEngine.PROXY_PORT}/tv/action")
                .header("X-DuyBox-Client", "tv-os")
                .apply { if (secret.isNotEmpty()) header("X-DuyBox-Mesh-Token", secret) }
                .post(payload)
                .build()
            val ok = meshFastClient.newCall(req).execute().use { it.isSuccessful }
            if (ok) forwardedCount.incrementAndGet()
            ok
        } catch (_: Exception) {
            false
        }
    }

    fun tryRelayMultiHopPayload(context: Context, incoming: JSONObject, nextHopTtl: Int): Boolean {
        if (nextHopTtl <= 0) return false
        val cfg = readConfig(context)
        if (cfg.role != MeshRole.SATELLITE_NODE) return false
        val localIp = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context).orEmpty()
        val masterIp = cfg.masterHubIp
        if (!DuyBoxRouterRelayEngine.isPrivateLanIpv4Pure(masterIp) || masterIp == localIp) return false
        val relayed = JSONObject(incoming.toString()).put("hopTtl", nextHopTtl)
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        return try {
            val secret = getConfiguredMeshSecret(context)
            val req = Request.Builder()
                .url("http://$masterIp:${ZeroAppTvCasterEngine.PROXY_PORT}/tv/action")
                .header("X-DuyBox-Client", "tv-os")
                .apply { if (secret.isNotEmpty()) header("X-DuyBox-Mesh-Token", secret) }
                .post(relayed)
                .build()
            val ok = meshFastClient.newCall(req).execute().use { it.isSuccessful }
            if (ok) forwardedCount.incrementAndGet()
            ok
        } catch (_: Exception) {
            false
        }
    }
}
// [/VERIFIED-GOLDEN]
