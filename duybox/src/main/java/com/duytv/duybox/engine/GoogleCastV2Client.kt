package com.duytv.duybox.engine

import android.annotation.SuppressLint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Giao thức gốc Google Cast v2 (`CASTV2` TLS cổng :8009) + YouTube Lounge API (Zero-App / 0 Cần Cài DuyTV / 0 Cần Mã PIN):
 * - Hoạt động xuất xưởng trên 100% Android TV, Google TV, NVIDIA SHIELD TV, Tivi SHARP AQUOS, Sony, TCL, Xiaomi, Casper, Chromecast
 *   ngay cả khi Tivi CHƯA CÀI bất kỳ ứng dụng DuyTV nào và KHÔNG cần bật ADB hay ghép mã PIN!
 * - `Default Media Receiver` (`CC1AD845`): phát trực tiếp Kênh Truyền Hình HLS (.m3u8), Phim 4K (HLS/MP4), Bóng Đá Trực Tiếp,
 *   cùng Hình Ảnh (JPEG/PNG) & Video 4K từ bộ nhớ điện thoại qua Proxy CORS `:8899`.
 * - `YouTube Receiver` (`233637DE` / `2C6A6E3D`) + `YouTube Lounge API`: đánh thức Tivi mở thẳng Trang Chủ YouTube TV
 *   hoặc phát tức thì bất kỳ video YouTube 4K/8K nào qua `getMdxSessionStatus` -> `screenId` -> `setPlaylist`.
 * - Điều khiển trực tiếp Âm lượng Tivi (`SET_VOLUME`) và Tạm dừng / Tiếp tục / Dừng (`PAUSE` / `PLAY` / `STOP`) qua `:8009`.
 */
object GoogleCastV2Client {

    const val CAST_PORT = 8009
    const val APP_DEFAULT_MEDIA_RECEIVER = "CC1AD845"
    const val APP_YOUTUBE = "233637DE"

    private const val NS_CONNECTION = "urn:x-cast:com.google.cast.tp.connection"
    private const val NS_HEARTBEAT = "urn:x-cast:com.google.cast.tp.heartbeat"
    private const val NS_RECEIVER = "urn:x-cast:com.google.cast.receiver"
    private const val NS_MEDIA = "urn:x-cast:com.google.cast.media"
    private const val NS_YOUTUBE_MDX = "urn:x-cast:com.google.youtube.mdx"

    private const val SENDER_ID = "sender-0"
    private const val ZAP_SENDER_ID = "sender-zap"
    private const val RECEIVER_ID = "receiver-0"
    private const val PERSISTENT_MAX_IDLE_MS = 85_000L

    private data class PersistentCastConnection(
        val socket: SSLSocket,
        val out: OutputStream,
        val dis: DataInputStream,
        var transportId: String,
        var lastUsedMs: Long
    )

    private val persistentPoolByIp = ConcurrentHashMap<String, PersistentCastConnection>()
    private val zapReqCounter = java.util.concurrent.atomic.AtomicInteger(1000)

    // Cấu hình Loa Ngoài / Soundbar / Loa Bose Full 100% Âm Lượng Gốc (Unity-Gain 0 dBFS + Master 100%):
    // Mặc định kích hoạt sẵn cho Tivi SHARP Phòng Ngủ của Anh Duy (`192.168.1.169`) đang gắn Loa Bose,
    // và cho phép bật/tắt linh hoạt cho bất kỳ IP Tivi nào khác.
    private val externalSpeakerFullAudioMap = ConcurrentHashMap<String, Double>().apply {
        put("192.168.1.169", 1.0)
    }

    @Volatile private var lastZapLatencyMs: Long = -1L
    @Volatile private var lastZapFastPathHit: Boolean = false

    fun getLastZapLatencyMs(): Long = lastZapLatencyMs
    fun wasLastZapFastPathHit(): Boolean = lastZapFastPathHit

    fun setExternalSpeakerFullAudio(hostIp: String, enabled: Boolean, level: Double = 1.0) {
        val clean = hostIp.trim()
        if (clean.isEmpty()) return
        if (enabled) {
            externalSpeakerFullAudioMap[clean] = level.coerceIn(0.05, 1.0)
        } else {
            externalSpeakerFullAudioMap.remove(clean)
        }
    }

    fun isExternalSpeakerFullAudioEnabled(hostIp: String): Boolean =
        externalSpeakerFullAudioMap.containsKey(hostIp.trim())

    fun getExternalSpeakerFullAudioIps(): Map<String, Double> = externalSpeakerFullAudioMap.toMap()

    fun invalidatePersistentSession(hostIp: String) {
        val clean = hostIp.trim()
        persistentPoolByIp.remove(clean)?.let { conn ->
            runCatching { conn.socket.close() }
        }
    }

    private val loungeHttp = OkHttpClient.Builder()
        .dispatcher(okhttp3.Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        })
        .dns(ZeroAppTvCasterEngine.smartPublicDns)
        .connectTimeout(3000, TimeUnit.MILLISECONDS)
        .readTimeout(4500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .build()

    // Single-Writer Lock per TV IP để chống 2 luồng ghi chồng socket TLS :8009 làm vỡ frame Protobuf
    private val hostMutexMap = ConcurrentHashMap<String, Mutex>()
    private fun lockForHost(ip: String): Mutex = hostMutexMap.getOrPut(ip.trim()) { Mutex() }

    data class CastV2LiveSnapshot(
        val reachable: Boolean,
        val rttMs: Int = -1,
        val isStandBy: Boolean = false,
        val volumePct: Int = -1,
        val isMuted: Boolean = false,
        val activeAppId: String = "",
        val activeAppName: String = "",
        val playerState: String = "",
        val mediaTitle: String = "",
        val contentId: String = "",
        val currentTimeSec: Double = 0.0,
        val durationSec: Double = 0.0,
        val streamType: String = "",
        val idleReason: String = ""
    )

    internal data class CastEnvelope(
        val sourceId: String,
        val destinationId: String,
        val namespace: String,
        val payloadUtf8: String
    )

    // ==================== PURE PROTOBUF CASTV2 FRAMING (UNIT-TESTED, 0 BLOAT) ====================

    internal fun buildCastMessageFrame(
        sourceId: String,
        destinationId: String,
        namespace: String,
        payloadJson: String
    ): ByteArray {
        val msg = ByteArrayOutputStream(payloadJson.length + 96)
        // field 1: protocol_version = 0 (CASTV2_1_0)
        msg.write(AtvRemoteV2Client.encodeFieldVarint(1, 0L))
        // field 2: source_id
        msg.write(AtvRemoteV2Client.encodeFieldString(2, sourceId))
        // field 3: destination_id
        msg.write(AtvRemoteV2Client.encodeFieldString(3, destinationId))
        // field 4: namespace
        msg.write(AtvRemoteV2Client.encodeFieldString(4, namespace))
        // field 5: payload_type = 0 (STRING)
        msg.write(AtvRemoteV2Client.encodeFieldVarint(5, 0L))
        // field 6: payload_utf8
        msg.write(AtvRemoteV2Client.encodeFieldString(6, payloadJson))

        val body = msg.toByteArray()
        val framed = ByteBuffer.allocate(4 + body.size).order(ByteOrder.BIG_ENDIAN)
        framed.putInt(body.size)
        framed.put(body)
        return framed.array()
    }

    internal fun parseCastMessageBody(protoBytes: ByteArray): CastEnvelope? {
        val fields = AtvRemoteV2Client.parseProtoFields(protoBytes)
        if (fields.isEmpty()) return null
        val src = fields.firstOrNull { it.number == 2 }?.let { String(it.bytesValue, Charsets.UTF_8) }.orEmpty()
        val dst = fields.firstOrNull { it.number == 3 }?.let { String(it.bytesValue, Charsets.UTF_8) }.orEmpty()
        val ns = fields.firstOrNull { it.number == 4 }?.let { String(it.bytesValue, Charsets.UTF_8) }.orEmpty()
        val payload = fields.firstOrNull { it.number == 6 }?.let { String(it.bytesValue, Charsets.UTF_8) }.orEmpty()
        if (ns.isEmpty()) return null
        return CastEnvelope(src, dst, ns, payload)
    }

    internal fun extractTransportIdForApp(receiverStatusJson: String, targetAppId: String): String? {
        if (receiverStatusJson.isBlank()) return null
        return try {
            val root = JSONObject(receiverStatusJson)
            val status = root.optJSONObject("status") ?: return null
            val apps = status.optJSONArray("applications") ?: return null
            for (i in 0 until apps.length()) {
                val app = apps.optJSONObject(i) ?: continue
                val appId = app.optString("appId")
                val universalId = app.optString("universalAppId")
                val disp = app.optString("displayName")
                val matched = appId.equals(targetAppId, ignoreCase = true) ||
                    universalId.equals(targetAppId, ignoreCase = true) ||
                    (targetAppId.equals(APP_YOUTUBE, ignoreCase = true) && disp.equals("YouTube", ignoreCase = true))
                if (matched) {
                    val tid = app.optString("transportId").trim()
                    if (tid.isNotEmpty()) return tid
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    internal fun inferCastContentType(mediaUrl: String, explicitMimeType: String? = null): String {
        if (!explicitMimeType.isNullOrBlank()) return explicitMimeType.trim()
        val inspected = if (mediaUrl.contains("url=", ignoreCase = true)) {
            try {
                URLDecoder.decode(mediaUrl.substringAfter("url=").substringBefore("&"), "UTF-8")
            } catch (_: Exception) {
                mediaUrl
            }
        } else {
            mediaUrl
        }
        val pathLower = inspected.substringBefore("?").lowercase(Locale.ROOT)
        return when {
            pathLower.endsWith(".m3u8") -> "application/x-mpegURL"
            pathLower.endsWith(".mpd") -> "application/dash+xml"
            pathLower.endsWith(".png") -> "image/png"
            pathLower.endsWith(".webp") -> "image/webp"
            pathLower.endsWith(".jpg") || pathLower.endsWith(".jpeg") -> "image/jpeg"
            pathLower.endsWith(".mp3") -> "audio/mpeg"
            else -> "video/mp4"
        }
    }

    internal fun parseLoungeBindSessionIds(rawBody: String): Pair<String, String>? {
        val sid = Regex(""""c"\s*,\s*"([^"]+)"""").find(rawBody)?.groupValues?.getOrNull(1).orEmpty()
        val gsession = Regex(""""S"\s*,\s*"([^"]+)"""").find(rawBody)?.groupValues?.getOrNull(1).orEmpty()
        return if (sid.isNotEmpty() && gsession.isNotEmpty()) sid to gsession else null
    }

    internal fun parseLiveSnapshotFromJson(
        receiverStatusJson: String,
        mediaStatusJson: String?,
        rttMs: Int
    ): CastV2LiveSnapshot? {
        if (receiverStatusJson.isBlank()) return null
        return try {
            val st = JSONObject(receiverStatusJson).optJSONObject("status") ?: return null
            val standBy = st.optBoolean("isStandBy", false)
            val vol = st.optJSONObject("volume")
            val volPct = vol?.let { (it.optDouble("level", -0.01) * 100.0).toInt().takeIf { p -> p in 0..100 } } ?: -1
            val muted = vol?.optBoolean("muted", false) ?: false
            val app = st.optJSONArray("applications")?.optJSONObject(0)
            val appId = app?.optString("universalAppId")?.takeIf { it.isNotBlank() }
                ?: app?.optString("appId").orEmpty()
            val appName = app?.optString("displayName").orEmpty()
            val statusText = app?.optString("statusText").orEmpty()

            var pState = ""
            var mTitle = ""
            var cId = ""
            var curSec = 0.0
            var durSec = 0.0
            var sType = ""
            var iReason = ""
            if (!mediaStatusJson.isNullOrBlank()) {
                val ms = JSONObject(mediaStatusJson).optJSONArray("status")?.optJSONObject(0)
                if (ms != null) {
                    pState = ms.optString("playerState", "")
                    iReason = ms.optString("idleReason", "")
                    curSec = ms.optDouble("currentTime", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0
                    val media = ms.optJSONObject("media")
                    if (media != null) {
                        cId = media.optString("contentId", "")
                        sType = media.optString("streamType", "")
                        durSec = media.optDouble("duration", 0.0).takeIf { !it.isNaN() && it >= 0.0 } ?: 0.0
                        mTitle = media.optJSONObject("metadata")?.optString("title", "").orEmpty()
                    }
                }
            }
            if (mTitle.isBlank() && statusText.contains("Casting:", ignoreCase = true)) {
                mTitle = statusText.substringAfter(":").trim()
            }
            CastV2LiveSnapshot(
                reachable = true,
                rttMs = rttMs.coerceAtLeast(1),
                isStandBy = standBy,
                volumePct = volPct,
                isMuted = muted,
                activeAppId = appId,
                activeAppName = appName,
                playerState = pState,
                mediaTitle = mTitle,
                contentId = cId,
                currentTimeSec = curSec,
                durationSec = durSec,
                streamType = sType,
                idleReason = iReason
            )
        } catch (_: Exception) {
            null
        }
    }

    // ==================== TLS :8009 TRANSPORT ====================

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun openCastSocket(hostIp: String, port: Int = CAST_PORT, connectTimeoutMs: Int = 2400): SSLSocket =
        openCastSocketMeasuringTcpRtt(hostIp, port, connectTimeoutMs).first

    /**
     * Bấm giờ chính xác TCP Connect RTT thuần (4–20ms) trên `Socket()` thô TRƯỚC KHI bọc `SSLSocket` TLS handshake:
     * - Tránh cộng nhầm 150–260ms giải mã chứng chỉ RSA TLS vào chỉ số sóng Wi-Fi!
     * - Tiết kiệm 1 vòng kết nối TCP và đóng sạch `rawSocket` trong `catch` (0 rò rỉ File Descriptor).
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun openCastSocketMeasuringTcpRtt(
        hostIp: String,
        port: Int = CAST_PORT,
        connectTimeoutMs: Int = 2400
    ): Pair<SSLSocket, Int> {
        val cleanHost = hostIp.trim()
        val trustAll = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val ctx = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAll), SecureRandom())
        }
        val rawSocket = java.net.Socket()
        return try {
            val t0 = System.nanoTime()
            rawSocket.connect(InetSocketAddress(cleanHost, port), connectTimeoutMs)
            val pureTcpRttMs = ((System.nanoTime() - t0) / 1_000_000L).toInt().coerceAtLeast(1)
            rawSocket.soTimeout = 7000
            rawSocket.tcpNoDelay = true
            val sslSock = ctx.socketFactory.createSocket(rawSocket, cleanHost, port, true) as SSLSocket
            sslSock.soTimeout = 7000
            sslSock.tcpNoDelay = true
            sslSock.startHandshake()
            sslSock to pureTcpRttMs
        } catch (e: Exception) {
            runCatching { rawSocket.close() }
            throw e
        }
    }

    private fun writeCast(out: OutputStream, dst: String, ns: String, json: String, senderId: String = SENDER_ID) {
        out.write(buildCastMessageFrame(senderId, dst, ns, json))
        out.flush()
    }

    private fun readNextEnvelope(
        dis: DataInputStream,
        outForPong: OutputStream,
        senderId: String = SENDER_ID,
        onCorruptOrPartialFrame: (() -> Unit)? = null
    ): CastEnvelope? {
        val len = try {
            dis.readInt()
        } catch (_: java.net.SocketTimeoutException) {
            return null
        } catch (_: Exception) {
            onCorruptOrPartialFrame?.invoke()
            return null
        }
        if (len <= 0 || len > 262_144) {
            onCorruptOrPartialFrame?.invoke()
            return null
        }
        val buf = ByteArray(len)
        try {
            dis.readFully(buf)
        } catch (_: Exception) {
            // Timeout hoặc EOF sau khi đã tiêu thụ 4 byte độ dài làm lệch framing vĩnh viễn -> bắt buộc hủy socket warm!
            onCorruptOrPartialFrame?.invoke()
            return null
        }
        val env = parseCastMessageBody(buf) ?: return null
        if (env.namespace == NS_HEARTBEAT && env.payloadUtf8.contains("\"PING\"")) {
            try { writeCast(outForPong, RECEIVER_ID, NS_HEARTBEAT, """{"type":"PONG"}""", senderId) } catch (_: Exception) {}
        }
        return env
    }

    private fun enforceUnityStreamAndBoseFullAudio(
        cleanIp: String,
        out: OutputStream,
        tid: String?,
        mediaSessionId: Long,
        senderId: String
    ) {
        // Bảo toàn 100% âm lượng luồng số nguyên bản (Stream Unity Gain = 1.0, muted = false) xuất ra cổng HDMI-ARC / eARC -> Loa Bose,
        // KHÔNG tự ý ép tăng mức khuếch đại vật lý (NS_RECEIVER master volume) của Loa Bose mỗi lần chuyển kênh để tôn trọng mức âm lượng phòng của người dùng!
        if (tid != null && mediaSessionId >= 0L) {
            val streamUnityReq = JSONObject()
                .put("type", "SET_VOLUME")
                .put("mediaSessionId", mediaSessionId)
                .put("volume", JSONObject().put("level", 1.0).put("muted", false))
                .put("requestId", zapReqCounter.incrementAndGet())
                .toString()
            runCatching { writeCast(out, tid, NS_MEDIA, streamUnityReq, senderId) }
        }
    }

    // ==================== 1. PHÁT KÊNH TV HLS / PHIM 4K / BÓNG ĐÁ / ẢNH & VIDEO ĐIỆN THOẠI (`CC1AD845`) ====================

    /**
     * Đánh thức phần cứng màn hình LCD/OLED cho mọi Android TV / Google TV / Tivi SHARP AQUOS KHÔNG cài app qua CastV2 (:8009):
     * - Thực nghiệm phần cứng trên Tivi SHARP 4K (`192.168.1.169`): khi `isStandBy == true`, gọi `LAUNCH CC1AD845` (Web Receiver)
     *   chỉ chạy nền mà KHÔNG bật đèn nền màn hình (`isStandBy` giữ `true`), trong khi `LAUNCH 233637DE` (Native Leanback Activity
     *   có `FLAG_TURN_SCREEN_ON`) kích hoạt `PowerManager.wakeUp()` bật sáng màn hình Tivi ngay trong < 1.0s (0 cần ADB, 0 cần PIN)!
     */
    // [VERIFIED-GOLDEN: castv2-leanback-standby-backlight-wake | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
    suspend fun wakeTvDisplayViaCastV2(
        hostIp: String,
        port: Int = CAST_PORT
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanIp = hostIp.trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1") return@withContext false
        return@withContext lockForHost(cleanIp).withLock {
            try {
                openCastSocket(cleanIp, port).use { sock ->
                    sock.soTimeout = 3500
                    val out = sock.outputStream
                    val dis = DataInputStream(sock.inputStream)
                    writeCast(out, RECEIVER_ID, NS_CONNECTION, """{"type":"CONNECT"}""")
                    writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"GET_STATUS","requestId":900}""")
                    var standBy = true
                    for (i in 0 until 4) {
                        val env = readNextEnvelope(dis, out) ?: break
                        if (env.namespace == NS_RECEIVER && env.payloadUtf8.contains("RECEIVER_STATUS")) {
                            standBy = env.payloadUtf8.contains("\"isStandBy\":true")
                            break
                        }
                    }
                    if (!standBy) return@use true
                    invalidatePersistentSession(cleanIp)
                    writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"LAUNCH","appId":"$APP_YOUTUBE","requestId":901}""")
                    val deadline = System.currentTimeMillis() + 3200L
                    while (System.currentTimeMillis() < deadline) {
                        val env = readNextEnvelope(dis, out) ?: break
                        if (env.namespace == NS_RECEIVER &&
                            env.payloadUtf8.contains("RECEIVER_STATUS") &&
                            env.payloadUtf8.contains("\"isStandBy\":false")
                        ) {
                            return@use true
                        }
                    }
                    false
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    internal fun matchesReceiverStatusRequestIdPure(payloadUtf8: String, expectedRequestId: Int): Boolean {
        if (payloadUtf8.isBlank() || expectedRequestId <= 0) return false
        return try {
            val j = JSONObject(payloadUtf8)
            j.optString("type", "") == "RECEIVER_STATUS" && j.optInt("requestId", -1) == expectedRequestId
        } catch (_: Exception) {
            false
        }
    }

    internal fun isReceiverStatusBusyForAutoBootPure(receiverStatusPayloadUtf8: String): Boolean {
        if (receiverStatusPayloadUtf8.isBlank()) return true
        return try {
            val st = JSONObject(receiverStatusPayloadUtf8).optJSONObject("status") ?: return true
            if (st.optBoolean("isStandBy", false)) return true
            val apps = st.optJSONArray("applications") ?: return false
            for (i in 0 until apps.length()) {
                val app = apps.optJSONObject(i) ?: continue
                val appId = app.optString("appId", "").trim()
                val disp = app.optString("displayName", "").trim()
                val isBackdrop = appId.equals("E8C28D3C", ignoreCase = true) ||
                    appId == "00000000-0000-0000-0000-000000000000" ||
                    disp.equals("Backdrop", ignoreCase = true)
                if (!isBackdrop) return true
            }
            false
        } catch (_: Exception) {
            true
        }
    }

    // [VERIFIED-GOLDEN: instant-zap-persistent-castv2-and-bose-unity-audio | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
    suspend fun castMediaViaDefaultReceiver(
        hostIp: String,
        mediaUrl: String,
        title: String,
        explicitMimeType: String? = null,
        isLiveStream: Boolean = false,
        startPositionSec: Double = 0.0,
        port: Int = CAST_PORT,
        abortIfReceiverBusy: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanIp = hostIp.trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1" || mediaUrl.isBlank()) return@withContext false
        return@withContext lockForHost(cleanIp).withLock {
            val zapStartNs = System.nanoTime()
            val ctype = inferCastContentType(mediaUrl, explicitMimeType)
            val isImageMedia = ctype.startsWith("image/", ignoreCase = true)
            val streamType = when {
                isImageMedia -> "NONE"
                isLiveStream -> "LIVE"
                else -> "BUFFERED"
            }
            val metaObj = JSONObject()
                .put("metadataType", if (isImageMedia) 4 else 0)
                .put("title", title)
            val mediaObj = JSONObject()
                .put("contentId", mediaUrl.trim())
                .put("streamType", streamType)
                .put("contentType", ctype)
                .put("metadata", metaObj)

            // 1. FAST-PATH INSTANT ZAP (< 0.1s–0.4s): Tái sử dụng socket TLS :8009 ấm + transportId `CC1AD845` đang mở sẵn!
            val warm = persistentPoolByIp[cleanIp]
            if (warm != null && !abortIfReceiverBusy) {
                val ageMs = System.currentTimeMillis() - warm.lastUsedMs
                if (!warm.socket.isClosed && warm.socket.isConnected && ageMs < PERSISTENT_MAX_IDLE_MS) {
                    var warmCorrupted = false
                    val markCorrupt: () -> Unit = { warmCorrupted = true }
                    val fastOk = try {
                        // Xả nhanh các gói PING / MEDIA_STATUS cũ nằm chờ trong buffer trước khi bắn lệnh LOAD mới
                        warm.socket.soTimeout = 35
                        for (drain in 0 until 8) {
                            if (readNextEnvelope(warm.dis, warm.out, ZAP_SENDER_ID, markCorrupt) == null) break
                        }
                        if (warmCorrupted) throw java.io.IOException("Evicting partial-frame warm CastV2 socket")
                        val reqId = zapReqCounter.incrementAndGet()
                        val loadReq = JSONObject()
                            .put("type", "LOAD")
                            .put("requestId", reqId)
                            .put("autoplay", true)
                            .put("currentTime", startPositionSec)
                            .put("media", mediaObj)
                            .toString()
                        warm.socket.soTimeout = 2000
                        writeCast(warm.out, warm.transportId, NS_MEDIA, loadReq, ZAP_SENDER_ID)

                        var acceptedSessionId = -1L
                        var fastAccepted = false
                        val deadline = System.currentTimeMillis() + 2000L
                        while (System.currentTimeMillis() < deadline) {
                            val env = readNextEnvelope(warm.dis, warm.out, ZAP_SENDER_ID, markCorrupt) ?: break
                            if (env.namespace == NS_RECEIVER && env.payloadUtf8.contains("\"isStandBy\":true")) {
                                break // Tivi vừa bị tắt Standby -> thoát sang nhánh Cold-Start Wake!
                            }
                            if (env.namespace == NS_MEDIA) {
                                val j = runCatching { JSONObject(env.payloadUtf8) }.getOrNull()
                                val envReqId = j?.optInt("requestId", -1) ?: -1
                                if (env.payloadUtf8.contains("LOAD_FAILED") || env.payloadUtf8.contains("INVALID_REQUEST")) {
                                    if (envReqId == reqId || envReqId <= 0) break
                                }
                                if (env.payloadUtf8.contains("MEDIA_STATUS") && env.payloadUtf8.contains("mediaSessionId")) {
                                    val st0 = j?.optJSONArray("status")?.optJSONObject(0)
                                    val contentNow = st0?.optJSONObject("media")?.optString("contentId", "").orEmpty()
                                    if (envReqId == reqId || contentNow == mediaUrl.trim()) {
                                        acceptedSessionId = st0?.optLong("mediaSessionId", -1L) ?: -1L
                                        fastAccepted = true
                                        break
                                    }
                                }
                            }
                        }
                        if (fastAccepted) {
                            warm.lastUsedMs = System.currentTimeMillis()
                            if (!isImageMedia) {
                                enforceUnityStreamAndBoseFullAudio(cleanIp, warm.out, warm.transportId, acceptedSessionId, ZAP_SENDER_ID)
                            }
                            lastZapLatencyMs = ((System.nanoTime() - zapStartNs) / 1_000_000L).coerceAtLeast(1L)
                            lastZapFastPathHit = true
                            true
                        } else {
                            false
                        }
                    } catch (_: Exception) {
                        false
                    }
                    if (fastOk) return@withLock true
                }
                invalidatePersistentSession(cleanIp)
            }

            // 2. COLD-START / AUTO-HEAL PATH: Mở kết nối TLS mới, đánh thức Tivi nếu đang Standby, rồi lưu vào Pool ấm!
            var sock: SSLSocket? = null
            var keepInPool = false
            try {
                val opened = openCastSocket(cleanIp, port)
                sock = opened
                opened.soTimeout = 12_000
                val out = opened.outputStream
                val dis = DataInputStream(opened.inputStream)

                val statusReqId = zapReqCounter.incrementAndGet()
                writeCast(out, RECEIVER_ID, NS_CONNECTION, """{"type":"CONNECT"}""", ZAP_SENDER_ID)
                writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"GET_STATUS","requestId":$statusReqId}""", ZAP_SENDER_ID)
                var preExistingTid: String? = null
                var tvInStandby = false
                var rawReceiverStatusPayload: String? = null
                opened.soTimeout = 1800
                for (i in 0 until 8) {
                    val env = readNextEnvelope(dis, out, ZAP_SENDER_ID) ?: break
                    if (env.namespace == NS_RECEIVER && env.payloadUtf8.contains("RECEIVER_STATUS")) {
                        val exactMatch = matchesReceiverStatusRequestIdPure(env.payloadUtf8, statusReqId)
                        if (abortIfReceiverBusy && !exactMatch) {
                            // Bỏ qua gói broadcast RECEIVER_STATUS cũ (requestId=0 từ CONNECT) cho tới khi nhận đúng phản hồi của GET_STATUS!
                            continue
                        }
                        rawReceiverStatusPayload = env.payloadUtf8
                        tvInStandby = env.payloadUtf8.contains("\"isStandBy\":true")
                        if (!tvInStandby) {
                            preExistingTid = extractTransportIdForApp(env.payloadUtf8, APP_DEFAULT_MEDIA_RECEIVER)
                        }
                        break
                    }
                }
                if (abortIfReceiverBusy) {
                    val rawSt = rawReceiverStatusPayload
                    if (rawSt == null || isReceiverStatusBusyForAutoBootPure(rawSt)) {
                        android.util.Log.i(
                            "CastV2Guard",
                            "Aborted auto-boot cast to $cleanIp: receiver busy or unread (reqId=$statusReqId, matched=${rawSt != null})"
                        )
                        return@withLock false
                    }
                }
                if (tvInStandby) {
                    // Đánh thức phần cứng màn hình Tivi SHARP / Android TV khỏi Standby bằng Native Leanback Activity (`233637DE`)
                    writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"LAUNCH","appId":"$APP_YOUTUBE","requestId":901}""", ZAP_SENDER_ID)
                    val wakeDeadline = System.currentTimeMillis() + 3200L
                    while (System.currentTimeMillis() < wakeDeadline) {
                        val env = readNextEnvelope(dis, out, ZAP_SENDER_ID) ?: break
                        if (env.namespace == NS_RECEIVER &&
                            env.payloadUtf8.contains("RECEIVER_STATUS") &&
                            env.payloadUtf8.contains("\"isStandBy\":false")
                        ) {
                            break
                        }
                    }
                    kotlinx.coroutines.delay(350L)
                    preExistingTid = null
                }

                opened.soTimeout = 12_000
                var transportId: String? = preExistingTid
                if (transportId == null) {
                    val launchReq = JSONObject()
                        .put("type", "LAUNCH")
                        .put("appId", APP_DEFAULT_MEDIA_RECEIVER)
                        .put("requestId", 1)
                        .toString()
                    writeCast(out, RECEIVER_ID, NS_RECEIVER, launchReq, ZAP_SENDER_ID)

                    for (step in 0 until 20) {
                        val env = readNextEnvelope(dis, out, ZAP_SENDER_ID) ?: break
                        if (env.namespace == NS_RECEIVER && env.payloadUtf8.contains("RECEIVER_STATUS")) {
                            transportId = extractTransportIdForApp(env.payloadUtf8, APP_DEFAULT_MEDIA_RECEIVER)
                            if (transportId != null) break
                        }
                    }
                }
                val tid = transportId ?: return@withLock false

                writeCast(out, tid, NS_CONNECTION, """{"type":"CONNECT"}""", ZAP_SENDER_ID)

                // Cold-start CC1AD845 (player.html) mất ~1.5–4s sau khi có transportId mới đăng ký listener NS_MEDIA:
                // Poll/retry LOAD mỗi 1.5s (tối đa 6 lần ~9s) đến khi nhận được MEDIA_STATUS xác nhận nạp luồng!
                opened.soTimeout = 1500
                for (attempt in 0 until 6) {
                    val reqId = zapReqCounter.incrementAndGet()
                    val loadReq = JSONObject()
                        .put("type", "LOAD")
                        .put("requestId", reqId)
                        .put("autoplay", true)
                        .put("currentTime", startPositionSec)
                        .put("media", mediaObj)
                        .toString()
                    writeCast(out, tid, NS_MEDIA, loadReq, ZAP_SENDER_ID)

                    val deadline = System.currentTimeMillis() + 1500L
                    while (System.currentTimeMillis() < deadline) {
                        val env = readNextEnvelope(dis, out, ZAP_SENDER_ID) ?: break
                        if (env.namespace == NS_MEDIA) {
                            if (env.payloadUtf8.contains("LOAD_FAILED") || env.payloadUtf8.contains("INVALID_REQUEST")) {
                                return@withLock false
                            }
                            if (env.payloadUtf8.contains("MEDIA_STATUS") && env.payloadUtf8.contains("mediaSessionId")) {
                                val st0 = runCatching {
                                    JSONObject(env.payloadUtf8).optJSONArray("status")?.optJSONObject(0)
                                }.getOrNull()
                                val sessionId = st0?.optLong("mediaSessionId", -1L) ?: -1L
                                if (!isImageMedia) {
                                    enforceUnityStreamAndBoseFullAudio(cleanIp, out, tid, sessionId, ZAP_SENDER_ID)
                                }
                                persistentPoolByIp[cleanIp] = PersistentCastConnection(
                                    socket = opened,
                                    out = out,
                                    dis = dis,
                                    transportId = tid,
                                    lastUsedMs = System.currentTimeMillis()
                                )
                                keepInPool = true
                                lastZapLatencyMs = ((System.nanoTime() - zapStartNs) / 1_000_000L).coerceAtLeast(1L)
                                lastZapFastPathHit = false
                                return@withLock true
                            }
                        }
                    }
                }
                false
            } catch (_: Exception) {
                false
            } finally {
                if (!keepInPool) {
                    runCatching { sock?.close() }
                }
            }
        }
    }
    // [/VERIFIED-GOLDEN]

    // ==================== 2. MỞ TRANG CHỦ YOUTUBE TV & PHÁT VIDEO YOUTUBE 4K/8K (`233637DE` + LOUNGE) ====================

    suspend fun launchYouTubeHomeViaCastV2(
        hostIp: String,
        port: Int = CAST_PORT
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanIp = hostIp.trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1") return@withContext false
        return@withContext lockForHost(cleanIp).withLock {
            invalidatePersistentSession(cleanIp)
            try {
                openCastSocket(cleanIp, port).use { sock ->
                val out = sock.outputStream
                val dis = DataInputStream(sock.inputStream)
                writeCast(out, RECEIVER_ID, NS_CONNECTION, """{"type":"CONNECT"}""")
                enforceUnityStreamAndBoseFullAudio(cleanIp, out, null, -1L, SENDER_ID)
                writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"LAUNCH","appId":"$APP_YOUTUBE","requestId":10}""")
                for (step in 0 until 20) {
                    val env = readNextEnvelope(dis, out) ?: break
                    if (env.namespace == NS_RECEIVER && extractTransportIdForApp(env.payloadUtf8, APP_YOUTUBE) != null) {
                        return@use true
                    }
                }
                false
            }
        } catch (_: Exception) {
            false
        }
        }
    }

    suspend fun playYouTubeVideoViaCastV2AndLounge(
        hostIp: String,
        youtubeUrlOrVideoId: String,
        port: Int = CAST_PORT
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanIp = hostIp.trim()
        val videoId = ZeroAppTvCasterEngine.extractYouTubeVideoId(youtubeUrlOrVideoId)
            ?: youtubeUrlOrVideoId.trim().takeIf { Regex("^[A-Za-z0-9_-]{11}$").matches(it) }
            ?: return@withContext false
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1") return@withContext false

        val screenId = lockForHost(cleanIp).withLock {
            invalidatePersistentSession(cleanIp)
            try {
                openCastSocket(cleanIp, port).use { sock ->
                val out = sock.outputStream
                val dis = DataInputStream(sock.inputStream)
                writeCast(out, RECEIVER_ID, NS_CONNECTION, """{"type":"CONNECT"}""")
                enforceUnityStreamAndBoseFullAudio(cleanIp, out, null, -1L, SENDER_ID)
                writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"LAUNCH","appId":"$APP_YOUTUBE","requestId":11}""")

                var ytTid: String? = null
                for (step in 0 until 20) {
                    val env = readNextEnvelope(dis, out) ?: break
                    if (env.namespace == NS_RECEIVER) {
                        ytTid = extractTransportIdForApp(env.payloadUtf8, APP_YOUTUBE)
                        if (ytTid != null) break
                    }
                }
                val tid = ytTid ?: return@use null
                writeCast(out, tid, NS_CONNECTION, """{"type":"CONNECT"}""")

                // Cobalt YouTube TV khi cold-start từ Standby cần 2–8s để đăng ký namespace urn:x-cast:com.google.youtube.mdx:
                // Xả sạch các gói RECEIVER_STATUS / MEDIA_STATUS đầu phiên và poll getMdxSessionStatus đến khi lấy được screenId!
                sock.soTimeout = 1300
                var resolvedScreen: String? = null
                for (attempt in 0 until 10) {
                    writeCast(out, tid, NS_YOUTUBE_MDX, """{"type":"getMdxSessionStatus"}""")
                    val deadline = System.currentTimeMillis() + 1300L
                    while (System.currentTimeMillis() < deadline) {
                        val env = readNextEnvelope(dis, out) ?: break
                        if (env.namespace == NS_YOUTUBE_MDX && env.payloadUtf8.contains("screenId")) {
                            val j = JSONObject(env.payloadUtf8)
                            resolvedScreen = j.optJSONObject("data")?.optString("screenId")?.takeIf { it.isNotBlank() }
                                ?: Regex(""""screenId"\s*:\s*"([^"]+)"""").find(env.payloadUtf8)?.groupValues?.getOrNull(1)
                            if (resolvedScreen != null) break
                        }
                    }
                    if (resolvedScreen != null) break
                }
                resolvedScreen
            }
        } catch (_: Exception) {
            null
        }
        } ?: return@withContext false

        return@withContext try {
            val loungeUa = "Mozilla/5.0 (Linux; Android 14; SM-F731B) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
            val formType = "application/x-www-form-urlencoded".toMediaType()
            val tokReq = Request.Builder()
                .url("https://www.youtube.com/api/lounge/pairing/get_lounge_token_batch")
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .header("User-Agent", loungeUa)
                .post("screen_ids=${URLEncoder.encode(screenId, "UTF-8")}".toRequestBody(formType))
                .build()
            val loungeToken = loungeHttp.newCall(tokReq).execute().use { res ->
                if (!res.isSuccessful) return@use null
                val j = JSONObject(res.body?.string().orEmpty())
                j.optJSONArray("screens")?.optJSONObject(0)?.optString("loungeToken")?.takeIf { it.isNotBlank() }
            } ?: return@withContext false

            val zx1 = UUID.randomUUID().toString().replace("-", "").take(12)
            val initUrl = "https://www.youtube.com/api/lounge/bc/bind?device=REMOTE_CONTROL&id=duybox-cast&name=DuyBox%20Ultra&app=youtube-desktop&mdx-version=3&VER=8&v=2&RID=10001&CVER=1&t=1&zx=$zx1"
            val initReq = Request.Builder()
                .url(initUrl)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .header("User-Agent", loungeUa)
                .header("X-YouTube-LoungeId-Token", loungeToken)
                .post("count=0".toRequestBody(formType))
                .build()
            val (sid, gsession) = loungeHttp.newCall(initReq).execute().use { res ->
                if (!res.isSuccessful) return@use null
                parseLoungeBindSessionIds(res.body?.string().orEmpty())
            } ?: return@withContext false

            val zx2 = UUID.randomUUID().toString().replace("-", "").take(12)
            val playUrl = "https://www.youtube.com/api/lounge/bc/bind?device=REMOTE_CONTROL&id=duybox-cast&name=DuyBox%20Ultra&app=youtube-desktop&mdx-version=3&VER=8&v=2" +
                "&SID=${URLEncoder.encode(sid, "UTF-8")}&gsessionid=${URLEncoder.encode(gsession, "UTF-8")}&RID=10002&AID=0&CVER=1&t=1&zx=$zx2"
            val playBody = "count=1&ofs=0&req0__sc=setPlaylist&req0_videoId=${URLEncoder.encode(videoId, "UTF-8")}&req0_currentTime=0&req0_currentIndex=0"
            val playReq = Request.Builder()
                .url(playUrl)
                .header("Origin", "https://www.youtube.com")
                .header("Referer", "https://www.youtube.com/")
                .header("User-Agent", loungeUa)
                .header("X-YouTube-LoungeId-Token", loungeToken)
                .post(playBody.toRequestBody(formType))
                .build()
            loungeHttp.newCall(playReq).execute().use { it.isSuccessful }
        } catch (_: Exception) {
            false
        }
    }

    // ==================== 3. ĐIỀU KHIỂN ÂM LƯỢNG & PLAY/PAUSE/STOP KHÔNG CẦN APP (`:8009`) ====================

    suspend fun adjustOrSetVolumeViaCastV2(
        hostIp: String,
        delta: Float? = null,
        absoluteLevel: Float? = null,
        mute: Boolean? = null,
        port: Int = CAST_PORT
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanIp = hostIp.trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1") return@withContext false
        return@withContext lockForHost(cleanIp).withLock {
            try {
                openCastSocket(cleanIp, port, connectTimeoutMs = 1600).use { sock ->
                sock.soTimeout = 2000
                val out = sock.outputStream
                val dis = DataInputStream(sock.inputStream)
                writeCast(out, RECEIVER_ID, NS_CONNECTION, """{"type":"CONNECT"}""")
                writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"GET_STATUS","requestId":1}""")

                var curLevel = 0.35f
                var curMuted = false
                for (step in 0 until 5) {
                    val env = readNextEnvelope(dis, out) ?: break
                    if (env.namespace == NS_RECEIVER && env.payloadUtf8.contains("RECEIVER_STATUS")) {
                        val vol = JSONObject(env.payloadUtf8).optJSONObject("status")?.optJSONObject("volume")
                        if (vol != null) {
                            curLevel = vol.optDouble("level", 0.35).toFloat()
                            curMuted = vol.optBoolean("muted", false)
                            break
                        }
                    }
                }
                val targetLevel: Float? = when {
                    mute != null && absoluteLevel == null && delta == null -> null
                    absoluteLevel != null -> absoluteLevel.coerceIn(0f, 1f)
                    delta != null -> (curLevel + delta).coerceIn(0f, 1f)
                    else -> null
                }
                val volJson = JSONObject()
                if (mute != null) {
                    volJson.put("muted", mute)
                }
                if (targetLevel != null) {
                    volJson.put("level", targetLevel.toDouble())
                    if ((curMuted || mute == false) && targetLevel > 0f) volJson.put("muted", false)
                }
                var reqSeq = 2
                val setReq = JSONObject()
                    .put("type", "SET_VOLUME")
                    .put("volume", volJson)
                    .put("requestId", reqSeq++)
                    .toString()
                writeCast(out, RECEIVER_ID, NS_RECEIVER, setReq)
                var ackEnv = readNextEnvelope(dis, out)
                // Hỗ trợ Tivi SHARP + Loa Bose HDMI-CEC / eARC (HdmiControlService giới hạn mỗi gói SET_VOLUME chỉ bước ±1%..±4%):
                // Tự động nhịp các bước CEC còn lại trên cùng TLS socket (95ms/bước, tối đa 12 bước/lần) để Vol+/Vol-/Âm lượng X% chuẩn xác 100%!
                if (targetLevel != null && ackEnv != null && ackEnv.namespace == NS_RECEIVER && ackEnv.payloadUtf8.contains("RECEIVER_STATUS")) {
                    var afterLevel = JSONObject(ackEnv.payloadUtf8).optJSONObject("status")
                        ?.optJSONObject("volume")?.optDouble("level", targetLevel.toDouble())?.toFloat() ?: targetLevel
                    val moved = kotlin.math.abs(afterLevel - curLevel)
                    var remain = kotlin.math.abs(targetLevel - afterLevel)
                    if (moved in 0.004f..0.055f && remain >= 0.015f) {
                        for (cecStep in 0 until 12) {
                            if (remain < 0.015f) break
                            kotlinx.coroutines.delay(95L)
                            val stepReq = JSONObject()
                                .put("type", "SET_VOLUME")
                                .put("volume", JSONObject().put("level", targetLevel.toDouble()).put("muted", false))
                                .put("requestId", reqSeq++)
                                .toString()
                            writeCast(out, RECEIVER_ID, NS_RECEIVER, stepReq)
                            val nextAck = readNextEnvelope(dis, out) ?: break
                            if (nextAck.namespace == NS_RECEIVER && nextAck.payloadUtf8.contains("RECEIVER_STATUS")) {
                                val nxt = JSONObject(nextAck.payloadUtf8).optJSONObject("status")
                                    ?.optJSONObject("volume")?.optDouble("level", afterLevel.toDouble())?.toFloat() ?: break
                                if (kotlin.math.abs(nxt - afterLevel) < 0.003f) break
                                afterLevel = nxt
                                remain = kotlin.math.abs(targetLevel - afterLevel)
                            }
                        }
                    }
                }
                true
            }
        } catch (_: Exception) {
            false
        }
        }
    }

    suspend fun sendMediaControlViaCastV2(
        hostIp: String,
        action: String,
        port: Int = CAST_PORT
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanIp = hostIp.trim()
        val normAction = action.trim().uppercase(Locale.ROOT)
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1") return@withContext false
        return@withContext lockForHost(cleanIp).withLock {
            try {
                openCastSocket(cleanIp, port, connectTimeoutMs = 1600).use { sock ->
                sock.soTimeout = 2200
                val out = sock.outputStream
                val dis = DataInputStream(sock.inputStream)
                writeCast(out, RECEIVER_ID, NS_CONNECTION, """{"type":"CONNECT"}""")
                writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"GET_STATUS","requestId":1}""")

                var activeTid: String? = null
                var activeSid: String? = null
                for (step in 0 until 5) {
                    val env = readNextEnvelope(dis, out) ?: break
                    if (env.namespace == NS_RECEIVER && env.payloadUtf8.contains("RECEIVER_STATUS")) {
                        val app = JSONObject(env.payloadUtf8).optJSONObject("status")
                            ?.optJSONArray("applications")?.optJSONObject(0)
                        activeTid = app?.optString("transportId")?.takeIf { it.isNotBlank() }
                        activeSid = app?.optString("sessionId")?.takeIf { it.isNotBlank() }
                        break
                    }
                }
                if (normAction == "STOP" && activeSid != null) {
                    invalidatePersistentSession(cleanIp)
                    val stopReq = JSONObject().put("type", "STOP").put("sessionId", activeSid).put("requestId", 2).toString()
                    writeCast(out, RECEIVER_ID, NS_RECEIVER, stopReq)
                    return@use true
                }
                val tid = activeTid ?: return@use false
                writeCast(out, tid, NS_CONNECTION, """{"type":"CONNECT"}""")
                writeCast(out, tid, NS_MEDIA, """{"type":"GET_STATUS","requestId":2}""")

                var mediaSessionId = -1L
                for (step in 0 until 5) {
                    val env = readNextEnvelope(dis, out) ?: break
                    if (env.namespace == NS_MEDIA && env.payloadUtf8.contains("MEDIA_STATUS")) {
                        val st = JSONObject(env.payloadUtf8).optJSONArray("status")?.optJSONObject(0)
                        mediaSessionId = st?.optLong("mediaSessionId", -1L) ?: -1L
                        if (mediaSessionId >= 0L) break
                    }
                }
                if (mediaSessionId < 0L) return@use false
                val ctrlReq = JSONObject()
                    .put("type", normAction)
                    .put("mediaSessionId", mediaSessionId)
                    .put("requestId", 3)
                    .toString()
                writeCast(out, tid, NS_MEDIA, ctrlReq)
                readNextEnvelope(dis, out)
                true
            }
        } catch (_: Exception) {
            false
        }
        }
    }

    /**
     * Đọc trạng thái sống 2 chiều + đo độ trễ Wi-Fi RTT (ms) trực tiếp từ Tivi KHÔNG cài app qua `:8009`:
     * Chỉ gọi khi màn hình DuyBox đang mở (Foreground) để 0% tốn pin ngầm!
     */
    suspend fun queryLiveStatusViaCastV2(
        hostIp: String,
        port: Int = CAST_PORT
    ): CastV2LiveSnapshot? = withContext(Dispatchers.IO) {
        val cleanIp = hostIp.trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1") return@withContext null
        val mutex = lockForHost(cleanIp)
        if (mutex.isLocked) return@withContext null // nhường luồng điều khiển chính nếu đang bận LOAD/VOLUME
        return@withContext mutex.withLock {
            try {
                val (sock, pureTcpRttMs) = openCastSocketMeasuringTcpRtt(cleanIp, port, connectTimeoutMs = 1100)
                sock.use {
                    sock.soTimeout = 1300
                    val out = sock.outputStream
                    val dis = DataInputStream(sock.inputStream)
                    writeCast(out, RECEIVER_ID, NS_CONNECTION, """{"type":"CONNECT"}""")
                    writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"GET_STATUS","requestId":501}""")

                    var receiverJson: String? = null
                    var activeTid: String? = null
                    for (step in 0 until 4) {
                        val env = readNextEnvelope(dis, out) ?: break
                        if (env.namespace == NS_RECEIVER && env.payloadUtf8.contains("RECEIVER_STATUS")) {
                            receiverJson = env.payloadUtf8
                            val app = JSONObject(env.payloadUtf8).optJSONObject("status")
                                ?.optJSONArray("applications")?.optJSONObject(0)
                            activeTid = app?.optString("transportId")?.takeIf { it.isNotBlank() }
                            break
                        }
                    }
                    val rec = receiverJson ?: return@use null
                    var mediaJson: String? = null
                    if (activeTid != null) {
                        writeCast(out, activeTid, NS_CONNECTION, """{"type":"CONNECT"}""")
                        writeCast(out, activeTid, NS_MEDIA, """{"type":"GET_STATUS","requestId":502}""")
                        sock.soTimeout = 1600
                        for (step in 0 until 5) {
                            val env = readNextEnvelope(dis, out) ?: break
                            if (env.namespace == NS_MEDIA && env.payloadUtf8.contains("MEDIA_STATUS")) {
                                mediaJson = env.payloadUtf8
                                break
                            }
                        }
                    }
                    parseLiveSnapshotFromJson(rec, mediaJson, pureTcpRttMs)
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * Tua nhanh / tua lùi / nhảy tới đúng phút trên Tivi KHÔNG cài app qua `CASTV2 :8009 SEEK`:
     * Tự kiểm tra `streamType == "LIVE"` để chặn tua nhầm trên kênh truyền hình trực tiếp!
     */
    suspend fun seekMediaViaCastV2(
        hostIp: String,
        targetPositionSec: Double? = null,
        deltaSec: Double? = null,
        port: Int = CAST_PORT
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val cleanIp = hostIp.trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1") return@withContext false to "⚠️ Chưa chọn Tivi Wi-Fi"
        return@withContext lockForHost(cleanIp).withLock {
            try {
                openCastSocket(cleanIp, port, connectTimeoutMs = 1500).use { sock ->
                    sock.soTimeout = 2000
                    val out = sock.outputStream
                    val dis = DataInputStream(sock.inputStream)
                    writeCast(out, RECEIVER_ID, NS_CONNECTION, """{"type":"CONNECT"}""")
                    writeCast(out, RECEIVER_ID, NS_RECEIVER, """{"type":"GET_STATUS","requestId":601}""")

                    var activeTid: String? = null
                    for (step in 0 until 5) {
                        val env = readNextEnvelope(dis, out) ?: break
                        if (env.namespace == NS_RECEIVER && env.payloadUtf8.contains("RECEIVER_STATUS")) {
                            activeTid = JSONObject(env.payloadUtf8).optJSONObject("status")
                                ?.optJSONArray("applications")?.optJSONObject(0)
                                ?.optString("transportId")?.takeIf { it.isNotBlank() }
                            break
                        }
                    }
                    val tid = activeTid ?: return@use false to "⚠️ Tivi hiện chưa mở nội dung nào để tua"
                    writeCast(out, tid, NS_CONNECTION, """{"type":"CONNECT"}""")
                    writeCast(out, tid, NS_MEDIA, """{"type":"GET_STATUS","requestId":602}""")

                    var mediaSessionId = -1L
                    var curTime = 0.0
                    var durTime = 0.0
                    var sType = ""
                    for (step in 0 until 5) {
                        val env = readNextEnvelope(dis, out) ?: break
                        if (env.namespace == NS_MEDIA && env.payloadUtf8.contains("MEDIA_STATUS")) {
                            val st = JSONObject(env.payloadUtf8).optJSONArray("status")?.optJSONObject(0)
                            if (st != null) {
                                mediaSessionId = st.optLong("mediaSessionId", -1L)
                                curTime = st.optDouble("currentTime", 0.0).coerceAtLeast(0.0)
                                val m = st.optJSONObject("media")
                                sType = m?.optString("streamType", "").orEmpty()
                                durTime = m?.optDouble("duration", 0.0)?.takeIf { !it.isNaN() } ?: 0.0
                                break
                            }
                        }
                    }
                    if (mediaSessionId < 0L) return@use false to "⚠️ Không tìm thấy phiên video đang phát để tua"
                    if (sType.equals("LIVE", ignoreCase = true) && durTime <= 0.0) {
                        return@use false to "⚠️ Kênh truyền hình trực tiếp không hỗ trợ tua"
                    }
                    var newSec = targetPositionSec ?: (curTime + (deltaSec ?: 0.0))
                    if (durTime > 1.0) newSec = newSec.coerceIn(0.0, (durTime - 2.0).coerceAtLeast(0.0))
                    else newSec = newSec.coerceAtLeast(0.0)

                    val seekReq = JSONObject()
                        .put("type", "SEEK")
                        .put("mediaSessionId", mediaSessionId)
                        .put("currentTime", newSec)
                        .put("requestId", 603)
                        .toString()
                    writeCast(out, tid, NS_MEDIA, seekReq)
                    readNextEnvelope(dis, out)
                    val mm = (newSec.toInt() / 60)
                    val ss = (newSec.toInt() % 60)
                    true to "⏩ Đã tua tới %02d:%02d (Zero-App Cast)".format(Locale.US, mm, ss)
                }
            } catch (_: Exception) {
                false to "⚠️ Không gửi được lệnh tua tới Tivi"
            }
        }
    }
}
