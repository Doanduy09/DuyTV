package com.duytv.app.util

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.duytv.app.MainActivity
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Cầu nối trực tiếp ESP32-C3 (Voice Puck INMP441 + Radar HLK-LD2420) <-> App DuyTV (Zero-PC).
 * - Giải mã G.711 µ-law 16kHz thuần Kotlin (0 thư viện .so ngoài, an toàn 16KB page size).
 * - Nhận diện hiện diện Radar trực tiếp qua UDP 8991: tự bật màn hình, tự Pause/Resume phim VOD,
 *   cảnh báo an ninh đêm khuya ngay cả khi tắt máy tính PC.
 */
object Esp32HardwareBridge {
    private const val TAG = "Esp32HardwareBridge"
    private const val PREFS_NAME = "duytv_esp32_prefs"
    private const val KEY_AUTO_PAUSE_VOD = "auto_pause_vod"
    private const val KEY_ABSENCE_PAUSE_SEC = "absence_pause_sec"
    const val KEY_NIGHT_QUIET_TTS = "night_quiet_tts"

    private const val WAKE_DEBOUNCE_MS = 15_000L
    private const val ALARM_COOLDOWN_MS = 60_000L
    private const val FOLLOW_UP_MS = 25_000L
    private const val CHANNEL_ZAP_MS = 90_000L
    private const val AUTO_RESUME_MAX_MS = 60 * 60 * 1000L

    private val voiceBusy = AtomicBoolean(false)
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            Log.w(TAG, "Esp32HardwareBridge error: ${e.message}")
        }
    )

    @Volatile private var lastRadarSnapshot: JSONObject? = null
    @Volatile private var lastWakeMs: Long = 0L
    @Volatile private var lastAlarmMs: Long = 0L
    @Volatile private var absenceStartMs: Long = 0L
    @Volatile private var autoPausedByRadar: Boolean = false
    @Volatile private var autoPausedAtMs: Long = 0L
    @Volatile private var followUpUntilMs: Long = 0L
    @Volatile private var channelZapUntilMs: Long = 0L

    private val ULAW_DECODE_TABLE = ShortArray(256) { i ->
        val u = i.inv() and 0xFF
        val sign = u and 0x80
        val exponent = (u shr 4) and 0x07
        val mantissa = u and 0x0F
        val sample = (((mantissa shl 3) + 0x84) shl exponent) - 0x84
        (if (sign != 0) -sample else sample).coerceIn(-32768, 32767).toShort()
    }

    internal fun decodeUlawToPcm16(ulaw: ByteArray): ByteArray {
        val pcm = ByteArray(ulaw.size * 2)
        for (i in ulaw.indices) {
            val s = ULAW_DECODE_TABLE[ulaw[i].toInt() and 0xFF].toInt()
            pcm[i * 2] = (s and 0xFF).toByte()
            pcm[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return pcm
    }

    internal fun resetStateForTests() {
        absenceStartMs = 0L
        autoPausedByRadar = false
        autoPausedAtMs = 0L
        followUpUntilMs = 0L
        channelZapUntilMs = 0L
        lastWakeMs = 0L
        lastAlarmMs = 0L
    }

    internal fun isChannelLikeQuery(lower: String): Boolean {
        val words = lower.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 6) return false
        return listOf("vtv", "htv", "thvl", "sctv", "antv", "qpvn", "đài", "kênh", "vĩnh long", "thời sự", "cần thơ", "đà nẵng", "hà nội")
            .any { lower.contains(it) }
    }

    internal fun extractExecutableVoiceCommand(transcript: String, nowMs: Long = System.currentTimeMillis()): String? {
        val raw = transcript.trim().trim('"', '.', ',', '!', '?')
        if (raw.length < 2) return null
        val lower = raw.lowercase()

        val hasWakeWord = lower.contains("lâm") || lower.contains("duy tivi") || lower.contains("duytv")
        val wordCount = lower.split(Regex("\\s+")).count { it.isNotBlank() }
        val inFollowUp = nowMs <= followUpUntilMs && wordCount <= 7
        val inChannelZap = nowMs <= channelZapUntilMs && isChannelLikeQuery(lower)
        if (!hasWakeWord && !inFollowUp && !inChannelZap) return null

        var clean = raw
            .replace(Regex("(?i)^(dạ|ờ|à|này|alo)?\\s*(lâm|duy\\s*tivi|duytv)\\s*(ơi|em|à|nhé|nha)?[,\\s]*"), "")
            .replace(Regex("(?i)^(em\\s*ơi|làm\\s*ơn)[,\\s]*"), "")
            .trim()
        if (clean.length < 2) return null

        val cleanLower = clean.lowercase()
        followUpUntilMs = nowMs + FOLLOW_UP_MS
        if (isChannelLikeQuery(cleanLower)) {
            channelZapUntilMs = nowMs + CHANNEL_ZAP_MS
        }
        return clean
    }

    internal enum class VodAction { NONE, PAUSE, RESUME }

    internal fun evaluateVodPresenceRule(
        autoPauseEnabled: Boolean,
        absencePauseSec: Int,
        isPlaying: Boolean,
        isLive: Boolean,
        presence: Boolean,
        distCm: Int,
        nowMs: Long
    ): VodAction {
        if (!autoPauseEnabled || isLive) {
            absenceStartMs = 0L
            return VodAction.NONE
        }
        if (autoPausedByRadar) {
            if (presence && (distCm <= 0 || distCm <= 320)) {
                val elapsed = nowMs - autoPausedAtMs
                autoPausedByRadar = false
                autoPausedAtMs = 0L
                absenceStartMs = 0L
                if (elapsed in 0..AUTO_RESUME_MAX_MS) return VodAction.RESUME
            }
            return VodAction.NONE
        }
        if (!isPlaying) {
            absenceStartMs = 0L
            return VodAction.NONE
        }
        if (presence) {
            absenceStartMs = 0L
            return VodAction.NONE
        }
        if (absenceStartMs == 0L) {
            absenceStartMs = nowMs
            return VodAction.NONE
        }
        val thresholdMs = absencePauseSec.coerceIn(60, 3600) * 1000L
        if (nowMs - absenceStartMs >= thresholdMs) {
            autoPausedByRadar = true
            autoPausedAtMs = nowMs
            absenceStartMs = 0L
            return VodAction.PAUSE
        }
        return VodAction.NONE
    }

    internal data class RadarPacket(
        val mac: String,
        val presence: Boolean,
        val distCm: Int,
        val src: String,
        val ot2: Boolean,
        val lightOn: Boolean,
        val visits: Int,
        val velCms: Int,
        val loiterS: Int,
        val walkSpanCm: Int,
        val alarmCode: Int
    )

    internal fun parseRadarPacket(raw: String): RadarPacket? {
        if (!raw.startsWith("__RADAR__:")) return null
        val p = raw.trim().split(":")
        if (p.size < 7) return null
        return RadarPacket(
            mac = p[1],
            presence = p[2] == "1",
            distCm = p[3].toIntOrNull() ?: -1,
            src = p[4],
            ot2 = p[5] == "1",
            lightOn = p[6] == "1",
            visits = p.getOrNull(7)?.toIntOrNull() ?: 0,
            velCms = p.getOrNull(8)?.toIntOrNull() ?: 0,
            loiterS = p.getOrNull(9)?.toIntOrNull() ?: 0,
            walkSpanCm = p.getOrNull(10)?.toIntOrNull() ?: 0,
            alarmCode = p.getOrNull(11)?.toIntOrNull() ?: 0
        )
    }

    fun latestRadarJson(): JSONObject? = lastRadarSnapshot

    fun saveConfig(context: Context, json: JSONObject) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val ed = prefs.edit()
        if (json.has("auto_pause_vod")) ed.putBoolean(KEY_AUTO_PAUSE_VOD, json.optBoolean("auto_pause_vod", true))
        if (json.has("absence_pause_sec")) {
            ed.putInt(KEY_ABSENCE_PAUSE_SEC, json.optInt("absence_pause_sec", 480).coerceIn(60, 3600))
        }
        if (json.has(KEY_NIGHT_QUIET_TTS)) {
            ed.putBoolean(KEY_NIGHT_QUIET_TTS, json.optBoolean(KEY_NIGHT_QUIET_TTS, true))
        }
        ed.apply()
    }

    fun handleRadarPacket(context: Context, rawPacket: String, senderIp: String): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val pkt = parseRadarPacket(rawPacket) ?: return "__RADAR_ACK__:$hour"
        val now = System.currentTimeMillis()
        lastRadarSnapshot = JSONObject()
            .put("mac", pkt.mac)
            .put("ip", senderIp)
            .put("presence", pkt.presence)
            .put("dist_cm", pkt.distCm)
            .put("vel_cms", pkt.velCms)
            .put("loiter_s", pkt.loiterS)
            .put("walk_span_cm", pkt.walkSpanCm)
            .put("alarm_code", pkt.alarmCode)
            .put("ts", now)

        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // 1. Tự đánh thức màn hình khi có người tiến gần trong vùng 35..260cm (debounce 15s)
        if (pkt.presence && pkt.distCm in 35..260 && (now - lastWakeMs >= WAKE_DEBOUNCE_MS)) {
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && !pm.isInteractive) {
                lastWakeMs = now
                MainActivity.wakeTvScreen(appCtx)
            }
        }

        // 2. Smart VOD Auto-Pause / Auto-Resume (TUYỆT ĐỐI không pause Truyền hình trực tiếp!)
        val vodAct = evaluateVodPresenceRule(
            autoPauseEnabled = prefs.getBoolean(KEY_AUTO_PAUSE_VOD, true),
            absencePauseSec = prefs.getInt(KEY_ABSENCE_PAUSE_SEC, 480),
            isPlaying = MainActivity.isVideoActivelyPlaying,
            isLive = MainActivity.activePlaybackIsLive,
            presence = pkt.presence,
            distCm = pkt.distCm,
            nowMs = now
        )
        when (vodAct) {
            VodAction.PAUSE -> {
                MainActivity.executeRemoteCommand("tạm dừng", appCtx)
                MainActivity.showFamilyNotification("⏸️ Tạm dừng phim do phòng trống — bước lại gần để phát tiếp")
            }
            VodAction.RESUME -> {
                MainActivity.executeRemoteCommand("tiếp tục", appCtx)
                MainActivity.showFamilyNotification("▶️ Chào bạn quay lại — tiếp tục phát phim")
            }
            VodAction.NONE -> {}
        }

        // 3. Cảnh báo an ninh đêm khuya trực tiếp trên Tivi (Zero-PC)
        if ((pkt.alarmCode == 1 || pkt.alarmCode == 2) && (now - lastAlarmMs >= ALARM_COOLDOWN_MS)) {
            lastAlarmMs = now
            val msg = if (pkt.alarmCode == 1) {
                "🚨 CẢNH BÁO AN NINH: Có người đứng trước cửa ${pkt.loiterS}s (${pkt.distCm}cm)"
            } else {
                "🚨 CẢNH BÁO AN NINH: Phát hiện người đi qua dưới nhà (${pkt.distCm}cm)"
            }
            MainActivity.wakeTvScreen(appCtx)
            MainActivity.showFamilyNotification(msg)
        }
        return "__RADAR_ACK__:$hour"
    }

    fun handleEsp32VoiceAsync(context: Context, fmt: String, mac: String, payload: ByteArray): Boolean {
        if (payload.isEmpty() || !voiceBusy.compareAndSet(false, true)) return false
        val appCtx = context.applicationContext
        scope.launch {
            try {
                val wavBytes = when (fmt.lowercase()) {
                    "wav" -> payload
                    "pcm16k", "pcm" -> DirectMicVoiceFallback.wrapPcmAsWav(payload, 16000, 1, 16)
                    else -> DirectMicVoiceFallback.wrapPcmAsWav(decodeUlawToPcm16(payload), 16000, 1, 16)
                }
                val transcript = DirectMicVoiceFallback.transcribeWavAudio(wavBytes) ?: return@launch
                Log.i(TAG, "ESP32 Voice [$mac]: '$transcript'")
                val cmd = extractExecutableVoiceCommand(transcript) ?: return@launch
                MainActivity.showFamilyNotification("🎙️ $cmd")
                MainActivity.executeRemoteCommand(cmd, appCtx)
            } catch (e: Exception) {
                Log.w(TAG, "handleEsp32VoiceAsync failed: ${e.message}")
            } finally {
                voiceBusy.set(false)
            }
        }
        return true
    }
}
