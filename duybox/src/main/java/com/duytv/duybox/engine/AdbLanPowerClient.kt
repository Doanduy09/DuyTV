package com.duytv.duybox.engine

import android.content.Context
import android.view.KeyEvent
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAKeyGenParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * Cầu nối điều khiển nguồn & phím cứng chuẩn Android TV qua giao thức ADB TCP (:5555):
 * - Đưa mọi Android TV / TV Box (kể cả Android 8.0 SDK 26 như Tivi SHARP AQUOS nơi Accessibility
 *   chưa có GLOBAL_ACTION_LOCK_SCREEN) về trạng thái Standby thật (`KEYCODE_SLEEP = 223`) hoặc
 *   đánh thức màn hình (`KEYCODE_WAKEUP = 224`), cũng như điều hướng D-Pad toàn hệ thống.
 * - Tự sinh cặp khóa RSA-2048 riêng trong sandbox của DuyBox (`filesDir`); lần đầu kết nối sẽ hiển thị
 *   hộp thoại xác thực chính chủ Android TV 1 lần duy nhất và ghi nhớ vĩnh viễn.
 */
object AdbLanPowerClient {
    internal const val A_CNXN = 0x4e584e43
    internal const val A_AUTH = 0x48545541
    internal const val A_OPEN = 0x4e45504f
    internal const val A_OKAY = 0x59414b4f
    internal const val A_WRTE = 0x45545257
    internal const val A_CLSE = 0x45534c43

    private const val A_VERSION = 0x01000000
    private const val MAX_DATA = 4096
    private const val AUTH_TOKEN = 1
    private const val AUTH_SIGNATURE = 2
    private const val AUTH_RSAPUBLICKEY = 3

    private const val PRIV_KEY_FILE = "duybox_adb_priv.pk8"
    private const val PUB_KEY_FILE = "duybox_adb_pub.x509"
    private const val BASE64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    private val SHA1_DIGEST_INFO_PREFIX = byteArrayOf(
        0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e,
        0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
    )

    private val keyLock = Any()
    @Volatile
    private var cachedKeyPair: KeyPair? = null

    internal data class AdbPacket(val cmd: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    fun getOrCreateKeyPair(context: Context): KeyPair {
        cachedKeyPair?.let { return it }
        synchronized(keyLock) {
            cachedKeyPair?.let { return it }
            val dir = context.applicationContext.filesDir
            val privFile = File(dir, PRIV_KEY_FILE)
            val pubFile = File(dir, PUB_KEY_FILE)
            if (privFile.exists() && pubFile.exists()) {
                try {
                    val kf = KeyFactory.getInstance("RSA")
                    val priv = kf.generatePrivate(PKCS8EncodedKeySpec(privFile.readBytes()))
                    val pub = kf.generatePublic(X509EncodedKeySpec(pubFile.readBytes()))
                    return KeyPair(pub, priv).also { cachedKeyPair = it }
                } catch (_: Exception) {}
            }
            val kpg = KeyPairGenerator.getInstance("RSA")
            kpg.initialize(RSAKeyGenParameterSpec(2048, RSAKeyGenParameterSpec.F4))
            val generated = kpg.generateKeyPair()
            try {
                privFile.writeBytes(generated.private.encoded)
                pubFile.writeBytes(generated.public.encoded)
            } catch (_: Exception) {}
            cachedKeyPair = generated
            return generated
        }
    }

    internal fun payloadChecksum(data: ByteArray): Int {
        var sum = 0
        for (b in data) {
            sum += (b.toInt() and 0xFF)
        }
        return sum
    }

    internal fun buildAdbPacketBytes(cmd: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)): ByteArray {
        val buf = ByteBuffer.allocate(24 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(cmd)
        buf.putInt(arg0)
        buf.putInt(arg1)
        buf.putInt(payload.size)
        buf.putInt(payloadChecksum(payload))
        buf.putInt(cmd.inv())
        if (payload.isNotEmpty()) buf.put(payload)
        return buf.array()
    }

    internal fun signAdbAuthToken(privateKey: RSAPrivateKey, token20: ByteArray): ByteArray {
        require(token20.size == 20) { "ADB AUTH token must be 20 bytes" }
        val eb = ByteArray(256)
        eb[0] = 0x00
        eb[1] = 0x01
        val sepIdx = 256 - SHA1_DIGEST_INFO_PREFIX.size - token20.size - 1
        for (i in 2 until sepIdx) {
            eb[i] = 0xFF.toByte()
        }
        eb[sepIdx] = 0x00
        System.arraycopy(SHA1_DIGEST_INFO_PREFIX, 0, eb, sepIdx + 1, SHA1_DIGEST_INFO_PREFIX.size)
        System.arraycopy(token20, 0, eb, sepIdx + 1 + SHA1_DIGEST_INFO_PREFIX.size, token20.size)

        val s = BigInteger(1, eb).modPow(privateKey.privateExponent, privateKey.modulus)
        return toBigEndianFixed(s, 256)
    }

    internal fun encodeAndroidRsaPublicKeyBytes(publicKey: RSAPublicKey): ByteArray {
        val n = publicKey.modulus
        val two32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = two32.subtract(n.mod(two32).modInverse(two32)).mod(two32).toLong().toInt()
        val rr = BigInteger.ONE.shiftLeft(4096).mod(n)

        val modLe = toBigEndianFixed(n, 256).reversedArray()
        val rrLe = toBigEndianFixed(rr, 256).reversedArray()

        val buf = ByteBuffer.allocate(524).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(64)
        buf.putInt(n0inv)
        buf.put(modLe)
        buf.put(rrLe)
        buf.putInt(publicKey.publicExponent.toInt())
        return buf.array()
    }

    internal fun encodeBase64NoWrap(input: ByteArray): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(((input.size + 2) / 3) * 4)
        var i = 0
        while (i < input.size) {
            val b0 = input[i].toInt() and 0xFF
            val b1 = if (i + 1 < input.size) input[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < input.size) input[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(BASE64_ALPHABET[(triple ushr 18) and 0x3F])
            sb.append(BASE64_ALPHABET[(triple ushr 12) and 0x3F])
            sb.append(if (i + 1 < input.size) BASE64_ALPHABET[(triple ushr 6) and 0x3F] else '=')
            sb.append(if (i + 2 < input.size) BASE64_ALPHABET[triple and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }

    private fun toBigEndianFixed(value: BigInteger, size: Int): ByteArray {
        val raw = value.toByteArray()
        return when {
            raw.size == size -> raw
            raw.size > size -> raw.copyOfRange(raw.size - size, raw.size)
            else -> ByteArray(size - raw.size) + raw
        }
    }

    private fun writePacket(out: OutputStream, cmd: Int, arg0: Int, arg1: Int, payload: ByteArray = ByteArray(0)) {
        out.write(buildAdbPacketBytes(cmd, arg0, arg1, payload))
        out.flush()
    }

    private fun readPacket(dis: DataInputStream): AdbPacket {
        val headerBytes = ByteArray(24)
        dis.readFully(headerBytes)
        val hdr = ByteBuffer.wrap(headerBytes).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = hdr.int
        val arg0 = hdr.int
        val arg1 = hdr.int
        val dataLen = hdr.int
        hdr.int // checksum
        hdr.int // magic
        val safeLen = dataLen.coerceIn(0, 65536)
        val payload = ByteArray(safeLen)
        if (safeLen > 0) {
            dis.readFully(payload)
        }
        return AdbPacket(cmd, arg0, arg1, payload)
    }

    fun mapDpadNameToKeyCode(normKeyName: String): Int? = when (normKeyName.trim().uppercase()) {
        "UP" -> KeyEvent.KEYCODE_DPAD_UP
        "DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
        "LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
        "RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "CENTER", "OK", "ENTER" -> KeyEvent.KEYCODE_DPAD_CENTER
        "BACK" -> KeyEvent.KEYCODE_BACK
        "HOME" -> KeyEvent.KEYCODE_HOME
        "SLEEP", "STANDBY", "POWER_OFF" -> KeyEvent.KEYCODE_SLEEP
        "WAKEUP", "POWER_ON" -> KeyEvent.KEYCODE_WAKEUP
        "VOLUME_UP", "VOL_UP" -> KeyEvent.KEYCODE_VOLUME_UP
        "VOLUME_DOWN", "VOL_DOWN" -> KeyEvent.KEYCODE_VOLUME_DOWN
        "MUTE" -> KeyEvent.KEYCODE_VOLUME_MUTE
        "PLAY_PAUSE" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        else -> null
    }

    /**
     * Tuyệt đối mặc định `allowInteractivePairing = false` để KHÔNG BAO GIỜ tự bật bảng "Allow Network debugging?"
     * chắn ngang màn hình Tivi khi người dùng bấm Truyền/Điều khiển từ DuyBox!
     * - Nếu Tivi đã từng cấp quyền ADB trước đó -> ký xác thực ngầm 15ms không hiện bất kỳ bảng hỏi nào.
     * - Nếu Tivi chưa cấp quyền ADB -> trả `false` ngay trong 15ms để chuyển mượt sang giao thức chuẩn Google Cast v2 (:8009) / DLNA / DIAL!
     */
    fun sendKeyEvent(
        context: Context,
        hostIp: String,
        keyCode: Int,
        port: Int = 5555,
        pairingWaitMs: Int = 0,
        allowInteractivePairing: Boolean = false
    ): Boolean = executeShellCommand(
        context = context,
        hostIp = hostIp,
        shellCommand = "input keyevent $keyCode",
        port = port,
        pairingWaitMs = pairingWaitMs,
        allowInteractivePairing = allowInteractivePairing
    )

    /**
     * Mở thẳng Màn hình chính YouTube TV (`🏠 Đề xuất`) trên Android TV đã ghép ADB LAN:
     * - Bỏ qua 100% màn hình chọn tài khoản "Who's watching?" của Cobalt bằng `ACTION_VIEW https://www.youtube.com`.
     * - Nếu `forceFreshHome = true`, reset luôn trạng thái kẹt ở trang tìm kiếm/video cũ của YouTube TV (chờ 0.4s sau force-stop để ActivityManager dọn sạch).
     * - `allowInteractivePairing = false` để tuyệt đối KHÔNG bao giờ bật hộp thoại hỏi quyền ADB đè lên màn hình Tivi chưa ghép.
     */
    fun launchYouTubeMainHomeIfAuthorized(
        context: Context,
        hostIp: String,
        forceFreshHome: Boolean = true
    ): Boolean {
        val cmd = if (forceFreshHome) {
            "pm path com.google.android.youtube.tv >/dev/null 2>&1 && (input keyevent 224; am force-stop com.google.android.youtube.tv; sleep 0.4; am start -a android.intent.action.VIEW -d https://www.youtube.com com.google.android.youtube.tv)"
        } else {
            "pm path com.google.android.youtube.tv >/dev/null 2>&1 && (input keyevent 224; am start -a android.intent.action.VIEW -d https://www.youtube.com com.google.android.youtube.tv)"
        }
        return executeShellCommand(
            context = context,
            hostIp = hostIp,
            shellCommand = cmd,
            allowInteractivePairing = false
        )
    }

    internal fun executeShellCommand(
        context: Context,
        hostIp: String,
        shellCommand: String,
        port: Int = 5555,
        pairingWaitMs: Int = 12_000,
        allowInteractivePairing: Boolean = true
    ): Boolean {
        val cleanIp = hostIp.trim()
        if (cleanIp.isEmpty() || cleanIp == "127.0.0.1" || shellCommand.isBlank()) return false
        val kp = try { getOrCreateKeyPair(context) } catch (_: Exception) { return false }
        val priv = kp.private as? RSAPrivateKey ?: return false
        val pub = kp.public as? RSAPublicKey ?: return false

        return try {
            Socket().use { sock ->
                sock.connect(InetSocketAddress(cleanIp, port), 1400)
                sock.tcpNoDelay = true
                sock.soTimeout = 2800
                val out = sock.getOutputStream()
                val dis = DataInputStream(sock.getInputStream())

                writePacket(out, A_CNXN, A_VERSION, MAX_DATA, "host::\u0000".toByteArray(Charsets.US_ASCII))
                var pkt = readPacket(dis)

                if (pkt.cmd == A_AUTH && pkt.arg0 == AUTH_TOKEN && pkt.payload.size == 20) {
                    val sig = signAdbAuthToken(priv, pkt.payload)
                    writePacket(out, A_AUTH, AUTH_SIGNATURE, 0, sig)
                    pkt = readPacket(dis)
                    if (pkt.cmd == A_AUTH && pkt.arg0 == AUTH_TOKEN) {
                        if (!allowInteractivePairing) return false
                        val pubB64 = encodeBase64NoWrap(encodeAndroidRsaPublicKeyBytes(pub))
                        val pubPayload = "$pubB64 duybox@tv\u0000".toByteArray(Charsets.US_ASCII)
                        sock.soTimeout = pairingWaitMs
                        writePacket(out, A_AUTH, AUTH_RSAPUBLICKEY, 0, pubPayload)
                        pkt = readPacket(dis)
                        sock.soTimeout = 2800
                    }
                }

                if (pkt.cmd != A_CNXN) return false

                val localId = 1
                val openCmd = "shell:$shellCommand\u0000".toByteArray(Charsets.US_ASCII)
                writePacket(out, A_OPEN, localId, 0, openCmd)

                var remoteId = 0
                for (step in 0 until 12) {
                    val reply = try { readPacket(dis) } catch (_: Exception) { break }
                    when (reply.cmd) {
                        A_OKAY -> if (reply.arg0 != 0) remoteId = reply.arg0
                        A_WRTE -> {
                            if (reply.arg0 != 0) remoteId = reply.arg0
                            writePacket(out, A_OKAY, localId, remoteId)
                        }
                        A_CLSE -> {
                            val rId = if (reply.arg0 != 0) reply.arg0 else remoteId
                            writePacket(out, A_CLSE, localId, rId)
                            break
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
