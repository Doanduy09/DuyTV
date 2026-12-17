package com.duytv.app.util

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.view.Surface
import java.security.MessageDigest
import java.util.Locale

/**
 * Bộ máy tinh chỉnh phát hình & âm thanh chuyên nghiệp (Zero-Bloat):
 * - Lip-Sync Audio Delay (-500ms..+500ms) lưu riêng theo từng ngõ âm thanh (Loa máy / Bluetooth / HDMI).
 * - Subtitle Sync Offset (-10s..+10s) dịch trực tiếp mốc thời gian SRT/VTT trong RAM.
 * - Audio Passthrough (AC3/E-AC3/DTS/Atmos) & Tunneled Playback Opt-in (có khóa an toàn theo SoC).
 * - Catch-up Archive URL Rewriter (chuẩn Flussonic / Xtream).
 * - Safe Auto Frame Rate (Surface.setFrameRate API 30+ có chống chớp HDMI).
 * - Hồ sơ Trẻ Em (Kids Profile) khóa bằng mã PIN 4 số.
 */
object PlaybackProEngine {
    private const val PREFS = "duytv_pro_playback_prefs"
    private const val KEY_AUDIO_DELAY_PREFIX = "audio_delay_ms_"
    private const val KEY_SUB_OFFSET_MS = "subtitle_offset_ms"
    private const val KEY_PASSTHROUGH = "audio_passthrough_optin"
    private const val KEY_TUNNELED = "tunneled_playback_optin"
    private const val KEY_TIMESHIFT = "live_timeshift_enabled"
    private const val KEY_KIDS_MODE = "kids_profile_enabled"
    private const val KEY_KIDS_PIN_HASH = "kids_profile_pin_sha256"

    enum class AudioOutputRoute(val key: String, val label: String) {
        BLUETOOTH("bt", "Bluetooth"),
        HDMI("hdmi", "HDMI / Soundbar"),
        SPEAKER("spk", "Loa tích hợp")
    }

    fun detectAudioOutputRoute(context: Context): AudioOutputRoute {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return AudioOutputRoute.SPEAKER
            val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            when {
                devices.any {
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
                } -> AudioOutputRoute.BLUETOOTH
                devices.any {
                    it.type == AudioDeviceInfo.TYPE_HDMI ||
                        it.type == AudioDeviceInfo.TYPE_HDMI_ARC ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_HDMI_EARC)
                } -> AudioOutputRoute.HDMI
                else -> AudioOutputRoute.SPEAKER
            }
        } catch (_: Exception) {
            AudioOutputRoute.SPEAKER
        }
    }

    fun getAudioDelayMs(context: Context, route: AudioOutputRoute = detectAudioOutputRoute(context)): Int {
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_AUDIO_DELAY_PREFIX + route.key, 0)
                .coerceIn(-500, 500)
        } catch (_: Exception) {
            0
        }
    }

    fun setAudioDelayMs(context: Context, delayMs: Int, route: AudioOutputRoute = detectAudioOutputRoute(context)): Int {
        val clamped = delayMs.coerceIn(-500, 500)
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_AUDIO_DELAY_PREFIX + route.key, clamped).apply()
        } catch (_: Exception) {}
        return clamped
    }

    fun getSubtitleOffsetMs(context: Context): Long {
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_SUB_OFFSET_MS, 0L)
                .coerceIn(-10_000L, 10_000L)
        } catch (_: Exception) {
            0L
        }
    }

    fun setSubtitleOffsetMs(context: Context, offsetMs: Long): Long {
        val clamped = offsetMs.coerceIn(-10_000L, 10_000L)
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_SUB_OFFSET_MS, clamped).apply()
        } catch (_: Exception) {}
        return clamped
    }

    fun isAudioPassthroughEnabled(context: Context): Boolean {
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_PASSTHROUGH, false)
        } catch (_: Exception) {
            false
        }
    }

    fun setAudioPassthroughEnabled(context: Context, enabled: Boolean) {
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_PASSTHROUGH, enabled).apply()
        } catch (_: Exception) {}
    }

    fun isTunneledPlaybackOptIn(context: Context): Boolean {
        val quirk = HardwareOptimizer.getSocQuirkProfile(context)
        if (!quirk.allowTunneledPlaybackOptIn) return false
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_TUNNELED, false)
        } catch (_: Exception) {
            false
        }
    }

    fun setTunneledPlaybackOptIn(context: Context, enabled: Boolean) {
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_TUNNELED, enabled).apply()
        } catch (_: Exception) {}
    }

    fun isTimeshiftEnabled(context: Context): Boolean {
        val quirk = HardwareOptimizer.getSocQuirkProfile(context)
        if (!quirk.supportsTimeshiftBuffer) return false
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_TIMESHIFT, false)
        } catch (_: Exception) {
            false
        }
    }

    fun setTimeshiftEnabled(context: Context, enabled: Boolean) {
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_TIMESHIFT, enabled).apply()
        } catch (_: Exception) {}
    }

    /**
     * Dịch mốc thời gian toàn bộ tệp phụ đề SRT hoặc WebVTT theo offsetMs (chính xác tới mili-giây).
     */
    private val TIME_LINE_REGEX = Regex(
        """(\d{2}):(\d{2}):(\d{2})([,.])(\d{3})\s*-->\s*(\d{2}):(\d{2}):(\d{2})([,.])(\d{3})"""
    )

    fun shiftSubtitleTimestamps(subtitleText: String, offsetMs: Long): String {
        if (offsetMs == 0L || subtitleText.isBlank()) return subtitleText
        return TIME_LINE_REGEX.replace(subtitleText) { m ->
            val sep1 = m.groupValues[4]
            val sep2 = m.groupValues[9]
            val startMs = parseTsMs(m.groupValues[1], m.groupValues[2], m.groupValues[3], m.groupValues[5])
            val endMs = parseTsMs(m.groupValues[6], m.groupValues[7], m.groupValues[8], m.groupValues[10])
            val newStart = (startMs + offsetMs).coerceAtLeast(0L)
            val newEnd = (endMs + offsetMs).coerceAtLeast(newStart + 200L)
            "${formatTsMs(newStart, sep1)} --> ${formatTsMs(newEnd, sep2)}"
        }
    }

    private fun parseTsMs(h: String, m: String, s: String, ms: String): Long {
        return (h.toLongOrNull() ?: 0L) * 3_600_000L +
            (m.toLongOrNull() ?: 0L) * 60_000L +
            (s.toLongOrNull() ?: 0L) * 1000L +
            (ms.toLongOrNull() ?: 0L)
    }

    private fun formatTsMs(totalMs: Long, sep: String): String {
        val h = totalMs / 3_600_000L
        val m = (totalMs % 3_600_000L) / 60_000L
        val s = (totalMs % 60_000L) / 1000L
        val ms = totalMs % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d%s%03d", h, m, s, sep, ms)
    }

    /**
     * Tạo URL xem lại (Catch-up TV) tương thích chuẩn Flussonic (?utc=&lutc=) hoặc Xtream (/timeshift/).
     */
    fun rewriteCatchupUrl(
        baseStreamUrl: String,
        startEpochSec: Long,
        durationSec: Long = 3600L,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): String {
        val clean = baseStreamUrl.trim()
        if (clean.isBlank() || startEpochSec <= 0L) return clean
        val safeDur = durationSec.coerceIn(300L, 14_400L)
        if (clean.contains("{utc}", ignoreCase = true) || clean.contains("{start}", ignoreCase = true)) {
            return clean
                .replace("{utc}", startEpochSec.toString(), ignoreCase = true)
                .replace("{start}", startEpochSec.toString(), ignoreCase = true)
                .replace("{lutc}", nowEpochSec.toString(), ignoreCase = true)
                .replace("{duration}", safeDur.toString(), ignoreCase = true)
        }
        val sep = if (clean.contains("?")) "&" else "?"
        return "${clean}${sep}utc=${startEpochSec}&lutc=${nowEpochSec}"
    }

    /**
     * Gọi Surface.setFrameRate an toàn trên API 30+ (Android 11–16) — tránh chớp HDMI.
     */
    fun applySafeSurfaceFrameRate(surface: Surface?, videoFps: Float) {
        if (surface == null || !surface.isValid || videoFps < 15f || videoFps > 144f) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    surface.setFrameRate(
                        videoFps,
                        Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS
                    )
                } else {
                    surface.setFrameRate(videoFps, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
                }
            } catch (_: Exception) {}
        }
    }

    // --- Hồ sơ Trẻ Em (Kids Profile + PIN 4 số) ---
    private val RESTRICTED_FOR_KIDS_KEYWORDS = listOf(
        "18+", "kinh dị", "kinh di", "horror", "ma quỷ", "tội phạm", "bạo lực", "adult", "xxx"
    )

    fun isKidsModeEnabled(context: Context): Boolean {
        return try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_KIDS_MODE, false)
        } catch (_: Exception) {
            false
        }
    }

    fun hasKidsPin(context: Context): Boolean {
        return try {
            !context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_KIDS_PIN_HASH, null).isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun setKidsPin(context: Context, pin4: String): Boolean {
        val clean = pin4.trim()
        if (clean.length != 4 || !clean.all { it.isDigit() }) return false
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_KIDS_PIN_HASH, sha256(clean)).apply()
            return true
        } catch (_: Exception) {
            return false
        }
    }

    fun verifyKidsPin(context: Context, pin4: String): Boolean {
        val stored = try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_KIDS_PIN_HASH, null)
        } catch (_: Exception) {
            null
        } ?: return true
        return stored == sha256(pin4.trim())
    }

    fun setKidsModeEnabled(context: Context, enabled: Boolean, pin4: String? = null): Boolean {
        if (!enabled && hasKidsPin(context)) {
            if (pin4 == null || !verifyKidsPin(context, pin4)) return false
        }
        try {
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_KIDS_MODE, enabled).apply()
            return true
        } catch (_: Exception) {
            return false
        }
    }

    fun isTitleSafeForKids(title: String, categoryOrGroup: String = ""): Boolean {
        val combined = "$title $categoryOrGroup".lowercase(Locale.ROOT)
        return RESTRICTED_FOR_KIDS_KEYWORDS.none { combined.contains(it) }
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("duytv_kids:$input".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
