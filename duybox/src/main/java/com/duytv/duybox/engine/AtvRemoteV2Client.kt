package com.duytv.duybox.engine

import android.annotation.SuppressLint
import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Giao thức chính chủ Google Android TV Remote Protocol v2 (mTLS cổng :6467 ghép đôi PIN 6 ký tự & cổng :6466 điều khiển):
 * - Hoạt động mặc định trên MỌI Android TV / Google TV xuất xưởng (Tivi SHARP, NVIDIA SHIELD, Sony, TCL, Xiaomi, Casper...)
 *   qua dịch vụ hệ thống `com.google.android.tv.remote.service` mà KHÔNG cần bật Chế độ Nhà phát triển hay ADB :5555!
 * - Không kéo thư viện ngoài (0 MB BouncyCastle / Protobuf bloat): tự sinh chứng chỉ X.509 v3 RSA-2048 DER chuẩn RFC 5280
 *   và mã hóa khung Protobuf Varint chính xác theo chuẩn `polo.proto` / `remotemessage.proto`.
 */
object AtvRemoteV2Client {

    private const val PREFS = "duybox_atv_remote_v2"
    private const val KEY_PAIRED_IPS = "paired_ips"
    private const val PRIV_FILE = "duybox_atv_v2_priv.pk8"
    private const val CERT_FILE = "duybox_atv_v2_cert.der"

    // Feature bitmask: PING(1) | KEY(2) | IME(4) | POWER(32) | VOLUME(64) | APP_LINK(512) = 615
    private const val REQUESTED_FEATURES = 1 or 2 or 4 or 32 or 64 or 512

    private val certLock = Any()
    @Volatile
    private var cachedIdentity: Pair<KeyPair, X509Certificate>? = null

    private data class PendingPairingSession(
        val hostIp: String,
        val socket: SSLSocket,
        val clientCert: X509Certificate,
        val serverCert: X509Certificate
    )

    private class ActiveRemoteSession(
        val hostIp: String,
        val socket: SSLSocket
    ) {
        val readyLatch = CountDownLatch(1)
        private val writeLock = Any()
        @Volatile
        var closed = false
        @Volatile
        var negotiatedFeatures: Int = REQUESTED_FEATURES

        fun sendFrame(payload: ByteArray): Boolean {
            if (closed) return false
            return try {
                synchronized(writeLock) {
                    val out = socket.outputStream
                    writeVarint(out, payload.size)
                    out.write(payload)
                    out.flush()
                }
                true
            } catch (_: Exception) {
                close()
                false
            }
        }

        fun close() {
            if (closed) return
            closed = true
            readyLatch.countDown()
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private val pendingPairings = ConcurrentHashMap<String, PendingPairingSession>()
    private val activeRemotes = ConcurrentHashMap<String, ActiveRemoteSession>()

    internal data class ProtoField(
        val number: Int,
        val wireType: Int,
        val varintValue: Long = 0L,
        val bytesValue: ByteArray = ByteArray(0)
    )

    fun isPaired(context: Context, hostIp: String): Boolean {
        val clean = hostIp.trim()
        if (clean.isEmpty() || clean == "127.0.0.1") return false
        val set = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_PAIRED_IPS, emptySet()).orEmpty()
        return clean in set
    }

    private fun markPaired(context: Context, hostIp: String) {
        val clean = hostIp.trim()
        if (clean.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val merged = prefs.getStringSet(KEY_PAIRED_IPS, emptySet()).orEmpty().toMutableSet()
        merged.add(clean)
        prefs.edit().putStringSet(KEY_PAIRED_IPS, merged).apply()
    }

    fun getOrCreateClientIdentity(context: Context): Pair<KeyPair, X509Certificate> {
        cachedIdentity?.let { return it }
        synchronized(certLock) {
            cachedIdentity?.let { return it }
            val dir = context.applicationContext.filesDir
            val privF = File(dir, PRIV_FILE)
            val certF = File(dir, CERT_FILE)
            val cf = CertificateFactory.getInstance("X.509")
            if (privF.exists() && certF.exists()) {
                try {
                    val kf = KeyFactory.getInstance("RSA")
                    val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privF.readBytes()))
                    val cert = cf.generateCertificate(ByteArrayInputStream(certF.readBytes())) as X509Certificate
                    val kp = KeyPair(cert.publicKey, priv)
                    return (kp to cert).also { cachedIdentity = it }
                } catch (_: Exception) {}
            }
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
            val kp = kpg.generateKeyPair()
            val certDer = generateSelfSignedCertDer(kp, "atvremote")
            val cert = cf.generateCertificate(ByteArrayInputStream(certDer)) as X509Certificate
            try {
                privF.writeBytes(kp.private.encoded)
                certF.writeBytes(certDer)
            } catch (_: Exception) {}
            return (kp to cert).also { cachedIdentity = it }
        }
    }

    // --- Pure DER ASN.1 Self-Signed X.509 v3 Certificate Generator (0 BouncyCastle Bloat) ---
    internal fun generateSelfSignedCertDer(keyPair: KeyPair, commonName: String = "atvremote"): ByteArray {
        val oidSha256WithRsa = byteArrayOf(
            0x06, 0x09, 0x2A, 0x86.toByte(), 0x48, 0x86.toByte(), 0xF7.toByte(), 0x0D, 0x01, 0x01, 0x0B
        )
        val algId = derSequence(oidSha256WithRsa, byteArrayOf(0x05, 0x00))
        val oidCn = byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03)
        val nameDn = derSequence(derSet(derSequence(oidCn, derTag(0x0C, commonName.toByteArray(Charsets.UTF_8)))))
        val validity = derSequence(
            derTag(0x17, "250101000000Z".toByteArray(Charsets.US_ASCII)),
            derTag(0x17, "491231235959Z".toByteArray(Charsets.US_ASCII))
        )
        val versionV3 = derTag(0xA0, derInteger(BigInteger.valueOf(2L)))
        val serial = derInteger(BigInteger.valueOf((System.currentTimeMillis() and 0x7FFFFFFFFFFFFFFFL).coerceAtLeast(1L)))
        val spki = keyPair.public.encoded

        val tbs = derSequence(versionV3, serial, algId, nameDn, validity, nameDn, spki)
        val signature = Signature.getInstance("SHA256withRSA").apply {
            initSign(keyPair.private)
            update(tbs)
        }.sign()

        val sigBitString = derTag(0x03, byteArrayOf(0x00) + signature)
        return derSequence(tbs, algId, sigBitString)
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len < 256 -> {
                out.write(0x81)
                out.write(len)
            }
            else -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }

    private fun derSequence(vararg parts: ByteArray): ByteArray {
        val buf = ByteArrayOutputStream()
        for (p in parts) buf.write(p)
        return derTag(0x30, buf.toByteArray())
    }

    private fun derSet(vararg parts: ByteArray): ByteArray {
        val buf = ByteArrayOutputStream()
        for (p in parts) buf.write(p)
        return derTag(0x31, buf.toByteArray())
    }

    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    // --- Cryptographic Pairing Secret (SHA-256 over unsigned big-endian moduli/exponents + PIN[2..5]) ---
    internal fun positiveBigIntToUnsignedBytes(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        var idx = 0
        while (idx < raw.size - 1 && raw[idx] == 0.toByte()) {
            idx++
        }
        return if (idx == 0) raw else raw.copyOfRange(idx, raw.size)
    }

    internal fun computePairingSecretHash(
        clientModulus: BigInteger,
        clientExponent: BigInteger,
        serverModulus: BigInteger,
        serverExponent: BigInteger,
        pinHex6: String
    ): ByteArray? {
        val clean = pinHex6.trim().uppercase()
        if (!Regex("^[0-9A-F]{6}$").matches(clean)) return null
        val checkByte = clean.substring(0, 2).toInt(16)
        val nonceBytes = byteArrayOf(
            clean.substring(2, 4).toInt(16).toByte(),
            clean.substring(4, 6).toInt(16).toByte()
        )
        val md = MessageDigest.getInstance("SHA-256")
        md.update(positiveBigIntToUnsignedBytes(clientModulus))
        md.update(positiveBigIntToUnsignedBytes(clientExponent))
        md.update(positiveBigIntToUnsignedBytes(serverModulus))
        md.update(positiveBigIntToUnsignedBytes(serverExponent))
        md.update(nonceBytes)
        val digest = md.digest()
        if ((digest[0].toInt() and 0xFF) != checkByte) return null
        return digest
    }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private class CapturingTrustManager : X509TrustManager {
        @Volatile
        var peerCert: X509Certificate? = null
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (!chain.isNullOrEmpty()) peerCert = chain[0]
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private fun openMutualTlsSocket(context: Context, hostIp: String, port: Int, timeoutMs: Int = 3500): Triple<SSLSocket, X509Certificate, X509Certificate> {
        val (kp, clientCert) = getOrCreateClientIdentity(context)
        val ks = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("client", kp.private, CharArray(0), arrayOf(clientCert))
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(ks, CharArray(0))
        }
        val tm = CapturingTrustManager()
        val sslCtx = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, arrayOf<TrustManager>(tm), SecureRandom())
        }
        val sock = (sslCtx.socketFactory.createSocket() as SSLSocket)
        sock.connect(InetSocketAddress(hostIp.trim(), port), timeoutMs)
        sock.soTimeout = 6000
        sock.tcpNoDelay = true
        sock.startHandshake()
        val serverCert = tm.peerCert
            ?: (sock.session.peerCertificates.firstOrNull() as? X509Certificate)
            ?: throw IllegalStateException("Missing Android TV server X509 certificate")
        return Triple(sock, clientCert, serverCert)
    }

    /**
     * Bước 1 Ghép đôi (:6467): Gửi yêu cầu để Tivi hiển thị bảng Mã PIN 6 ký tự trên màn hình lớn.
     */
    fun startPairing(context: Context, hostIp: String, port: Int = 6467): Pair<Boolean, String> {
        val cleanIp = hostIp.trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1") {
            return false to "⚠️ Hãy chọn Tivi Wi-Fi trước khi ghép mã PIN."
        }
        pendingPairings.remove(cleanIp)?.let { try { it.socket.close() } catch (_: Exception) {} }

        return try {
            val (sock, clientCert, serverCert) = openMutualTlsSocket(context, cleanIp, port, timeoutMs = 4000)
            val out = sock.outputStream
            val ins = sock.inputStream

            // 1. Gửi PairingRequest (field 10)
            val pairReq = concatBytes(
                encodeFieldString(1, "atvremote"),
                encodeFieldString(2, "DuyBox Google TV")
            )
            sendOuterMessage(out, encodeFieldBytes(10, pairReq))

            var readyForPin = false
            for (step in 0 until 6) {
                val frame = readFramedMessage(ins) ?: break
                val fields = parseProtoFields(frame)
                val status = fields.firstOrNull { it.number == 2 }?.varintValue ?: 200L
                if (status != 200L) {
                    try { sock.close() } catch (_: Exception) {}
                    return false to "⚠️ Tivi từ chối phiên ghép đôi (mã $status)."
                }
                when {
                    fields.any { it.number == 11 } -> {
                        // Nhận pairing_request_ack -> gửi Options (field 20: HEXADECIMAL=3, len=6, ROLE_INPUT=1)
                        val enc = concatBytes(encodeFieldVarint(1, 3), encodeFieldVarint(2, 6))
                        val opts = concatBytes(encodeFieldBytes(1, enc), encodeFieldVarint(3, 1))
                        sendOuterMessage(out, encodeFieldBytes(20, opts))
                    }
                    fields.any { it.number == 20 } -> {
                        // Nhận Options -> gửi Configuration (field 30)
                        val enc = concatBytes(encodeFieldVarint(1, 3), encodeFieldVarint(2, 6))
                        val cfg = concatBytes(encodeFieldBytes(1, enc), encodeFieldVarint(2, 1))
                        sendOuterMessage(out, encodeFieldBytes(30, cfg))
                    }
                    fields.any { it.number == 31 } -> {
                        readyForPin = true
                        break
                    }
                }
            }

            if (!readyForPin) {
                try { sock.close() } catch (_: Exception) {}
                return false to "⚠️ Chưa bật được bảng mã PIN trên Tivi ($cleanIp:6467)."
            }
            pendingPairings[cleanIp] = PendingPairingSession(cleanIp, sock, clientCert, serverCert)
            true to "🔐 Tivi đã hiện mã PIN 6 ký tự — hãy nhập mã PIN để hoàn tất!"
        } catch (e: Exception) {
            false to "⚠️ Không kết nối được dịch vụ Google TV Remote $cleanIp:6467 (${e.message ?: "timeout"})."
        }
    }

    /**
     * Bước 2 Ghép đôi (:6467): Xác thực mã PIN 6 ký tự Hex (SHA-256 mTLS) & lưu kết nối vĩnh viễn.
     */
    fun finishPairing(context: Context, hostIp: String, rawPin: String): Pair<Boolean, String> {
        val cleanIp = hostIp.trim()
        val session = pendingPairings[cleanIp]
            ?: return false to "⚠️ Phiên ghép đôi đã hết hạn — hãy bấm 'Lấy mã PIN mới'."
        val clientPub = session.clientCert.publicKey as? RSAPublicKey
            ?: return false to "⚠️ Lỗi khóa công khai client."
        val serverPub = session.serverCert.publicKey as? RSAPublicKey
            ?: return false to "⚠️ Lỗi khóa công khai Tivi."

        val secretHash = computePairingSecretHash(
            clientModulus = clientPub.modulus,
            clientExponent = clientPub.publicExponent,
            serverModulus = serverPub.modulus,
            serverExponent = serverPub.publicExponent,
            pinHex6 = rawPin
        ) ?: return false to "⚠️ Mã PIN 6 ký tự chưa đúng (gồm 0–9, A–F trên màn hình Tivi) — hãy kiểm tra lại!"

        return try {
            val secretMsg = encodeFieldBytes(1, secretHash)
            sendOuterMessage(session.socket.outputStream, encodeFieldBytes(40, secretMsg))
            val reply = readFramedMessage(session.socket.inputStream)
            pendingPairings.remove(cleanIp)
            try { session.socket.close() } catch (_: Exception) {}

            val fields = if (reply != null) parseProtoFields(reply) else emptyList()
            val status = fields.firstOrNull { it.number == 2 }?.varintValue ?: 402L
            if (status == 200L && fields.any { it.number == 41 }) {
                markPaired(context, cleanIp)
                activeRemotes.remove(cleanIp)?.close()
                true to "✅ Ghép đôi Google TV Remote (:6466) thành công! Đã điều khiển full Nguồn/D-Pad/Âm lượng không cần ADB."
            } else {
                false to "⚠️ Tivi từ chối mã PIN (status=$status). Hãy bấm lấy mã PIN mới."
            }
        } catch (e: Exception) {
            pendingPairings.remove(cleanIp)
            try { session.socket.close() } catch (_: Exception) {}
            false to "⚠️ Kết nối ghép đôi bị ngắt (${e.message}). Hãy thử lại."
        }
    }

    /**
     * Bắn phím cứng toàn hệ thống (SLEEP 223, WAKEUP 224, POWER 26, DPAD, VOLUME, HOME, BACK)
     * qua kênh mTLS :6466 chính chủ Google TV (<10ms khi kênh đang ấm).
     */
    fun sendKeyEvent(context: Context, hostIp: String, keyCode: Int, port: Int = 6466): Boolean {
        val cleanIp = hostIp.trim()
        if (!isPaired(context, cleanIp)) return false
        val session = getOrConnectRemoteSession(context, cleanIp, port) ?: return false
        val keyInject = concatBytes(
            encodeFieldVarint(1, keyCode.toLong()),
            encodeFieldVarint(2, 3L) // RemoteDirection.SHORT = 3
        )
        val remoteMsg = encodeFieldBytes(10, keyInject)
        if (session.sendFrame(remoteMsg)) return true

        activeRemotes.remove(cleanIp, session)
        session.close()
        val retry = getOrConnectRemoteSession(context, cleanIp, port) ?: return false
        return retry.sendFrame(remoteMsg)
    }

    fun launchAppLink(context: Context, hostIp: String, appLinkUrl: String, port: Int = 6466): Boolean {
        val cleanIp = hostIp.trim()
        if (!isPaired(context, cleanIp) || appLinkUrl.isBlank()) return false
        val session = getOrConnectRemoteSession(context, cleanIp, port) ?: return false
        val req = encodeFieldString(1, appLinkUrl.trim())
        return session.sendFrame(encodeFieldBytes(90, req))
    }

    private val connectLocks = ConcurrentHashMap<String, Any>()

    private fun getOrConnectRemoteSession(context: Context, hostIp: String, port: Int): ActiveRemoteSession? {
        activeRemotes[hostIp]?.takeIf { !it.closed && it.socket.isConnected && !it.socket.isClosed }?.let {
            return it
        }
        val hostLock = connectLocks.getOrPut(hostIp) { Any() }
        return synchronized(hostLock) {
            activeRemotes[hostIp]?.takeIf { !it.closed && it.socket.isConnected && !it.socket.isClosed }?.let {
                return@synchronized it
            }
            try {
                val (sock, _, _) = openMutualTlsSocket(context, hostIp, port, timeoutMs = 2200)
                sock.soTimeout = 0
                runCatching { sock.keepAlive = true }
                val active = ActiveRemoteSession(hostIp, sock)
                activeRemotes[hostIp] = active

                Thread({
                    try {
                        val ins = sock.inputStream
                        while (!active.closed) {
                            val frame = readFramedMessage(ins) ?: break
                            val fields = parseProtoFields(frame)
                            for (f in fields) {
                                when (f.number) {
                                    1 -> { // remote_configure
                                        val inner = parseProtoFields(f.bytesValue)
                                        val serverBits = inner.firstOrNull { it.number == 1 }?.varintValue?.toInt() ?: REQUESTED_FEATURES
                                        active.negotiatedFeatures = REQUESTED_FEATURES and serverBits
                                        val devInfo = concatBytes(
                                            encodeFieldString(1, "DuyBox Ultra"),
                                            encodeFieldString(2, "DuyTV"),
                                            encodeFieldVarint(3, 1L),
                                            encodeFieldString(4, "1"),
                                            encodeFieldString(5, "atvremote"),
                                            encodeFieldString(6, "1.0.0")
                                        )
                                        val cfgReply = concatBytes(
                                            encodeFieldVarint(1, active.negotiatedFeatures.toLong()),
                                            encodeFieldBytes(2, devInfo)
                                        )
                                        active.sendFrame(encodeFieldBytes(1, cfgReply))
                                    }
                                    2 -> { // remote_set_active
                                        val setAct = encodeFieldVarint(1, active.negotiatedFeatures.toLong())
                                        active.sendFrame(encodeFieldBytes(2, setAct))
                                        active.readyLatch.countDown()
                                    }
                                    8 -> { // remote_ping_request -> reply field 9 remote_ping_response
                                        val inner = parseProtoFields(f.bytesValue)
                                        val val1 = inner.firstOrNull { it.number == 1 }?.varintValue ?: 0L
                                        active.sendFrame(encodeFieldBytes(9, encodeFieldVarint(1, val1)))
                                    }
                                    40 -> { // remote_start
                                        active.readyLatch.countDown()
                                    }
                                }
                            }
                        }
                    } catch (_: Exception) {
                    } finally {
                        active.close()
                        activeRemotes.remove(hostIp, active)
                    }
                }, "AtvRemoteV2-$hostIp").apply { isDaemon = true }.start()

                active.readyLatch.await(1800, TimeUnit.MILLISECONDS)
                if (active.closed) null else active
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun sendOuterMessage(out: OutputStream, bodyField: ByteArray) {
        val msg = concatBytes(
            encodeFieldVarint(1, 2L),   // protocol_version = 2
            encodeFieldVarint(2, 200L), // STATUS_OK = 200
            bodyField
        )
        writeVarint(out, msg.size)
        out.write(msg)
        out.flush()
    }

    // --- Minimal Zero-Dependency Protobuf Wire Helpers ---
    internal fun encodeFieldVarint(fieldNumber: Int, value: Long): ByteArray {
        val out = ByteArrayOutputStream(12)
        writeVarintLong(out, ((fieldNumber.toLong() shl 3) or 0L))
        writeVarintLong(out, value)
        return out.toByteArray()
    }

    internal fun encodeFieldBytes(fieldNumber: Int, bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size + 12)
        writeVarintLong(out, ((fieldNumber.toLong() shl 3) or 2L))
        writeVarint(out, bytes.size)
        out.write(bytes)
        return out.toByteArray()
    }

    internal fun encodeFieldString(fieldNumber: Int, text: String): ByteArray =
        encodeFieldBytes(fieldNumber, text.toByteArray(Charsets.UTF_8))

    internal fun parseProtoFields(data: ByteArray): List<ProtoField> {
        val res = mutableListOf<ProtoField>()
        var pos = 0
        while (pos < data.size) {
            val (tag, next1) = readVarintFromArray(data, pos) ?: break
            pos = next1
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x07L).toInt()
            when (wireType) {
                0 -> {
                    val (v, next2) = readVarintFromArray(data, pos) ?: break
                    pos = next2
                    res.add(ProtoField(fieldNum, 0, varintValue = v))
                }
                2 -> {
                    val (lenLong, next2) = readVarintFromArray(data, pos) ?: break
                    val len = lenLong.toInt()
                    if (len < 0 || next2 + len > data.size) break
                    val slice = data.copyOfRange(next2, next2 + len)
                    pos = next2 + len
                    res.add(ProtoField(fieldNum, 2, bytesValue = slice))
                }
                1 -> pos += 8
                5 -> pos += 4
                else -> break
            }
        }
        return res
    }

    private fun readVarintFromArray(data: ByteArray, startPos: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var pos = startPos
        while (pos < data.size && shift < 64) {
            val b = data[pos].toInt() and 0xFF
            pos++
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to pos
            shift += 7
        }
        return null
    }

    private fun writeVarint(out: OutputStream, value: Int) = writeVarintLong(out, value.toLong() and 0xFFFFFFFFL)

    private fun writeVarintLong(out: OutputStream, value: Long) {
        var v = value
        while ((v and -128L) != 0L) {
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
        out.write(v.toInt() and 0x7F)
    }

    private fun readFramedMessage(ins: InputStream): ByteArray? {
        var len = 0
        var shift = 0
        while (shift < 32) {
            val b = try { ins.read() } catch (_: Exception) { -1 }
            if (b < 0) return null
            len = len or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
        }
        if (len <= 0 || len > 131_072) return if (len == 0) ByteArray(0) else null
        val buf = ByteArray(len)
        var readTotal = 0
        return try {
            while (readTotal < len) {
                val n = ins.read(buf, readTotal, len - readTotal)
                if (n < 0) return null
                readTotal += n
            }
            buf
        } catch (_: Exception) {
            null
        }
    }

    private fun concatBytes(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (c in chunks) out.write(c)
        return out.toByteArray()
    }
}
