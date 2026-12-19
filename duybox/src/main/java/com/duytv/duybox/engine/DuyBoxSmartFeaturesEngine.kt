package com.duytv.duybox.engine

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Động Cơ Tiện Ích Thông Minh Thế Hệ Mới (DuyBox Ultra v4.4.0 — Karpathy Anti-Bloat):
 * 1. Đếm nhịp đánh thức Tivi (6–11s) + Chống bấm nhồi (hard timeout 12s).
 * 2. Hẹn giờ tắt Tivi thông minh (AlarmManager chống Doze + tự hủy khi tắt Tivi tay).
 * 3. Nghe Riêng Qua Tai Nghe Điện Thoại Ban Đêm (Private Listening A2DP, tự Unmute TV khi rút tai nghe, tự Duck khi gọi "Lâm ơi").
 * 4. Ghi nhớ Kênh Vừa Xem & Phím Ping-Pong "↺ Kênh trước" (chạy cả trên Tivi Không Cài App).
 * 5. Tua nhanh / Tua lùi bằng giọng nói (CASTV2 :8009 SEEK) & Khôi phục đúng phút đang xem (Continue Watching ResumeSec).
 * 6. 3 Kịch bản Cảnh Thông Minh 1 chạm & giọng nói (🌙 Đêm Khuya · ⚽ Bóng Đá · ☀️ Sáng Sớm).
 */
object DuyBoxSmartFeaturesEngine {
    private const val TAG = "DuyBoxSmartFeatures"
    private const val PREFS = "duybox_smart_features_prefs"
    private const val KEY_SLEEP_DEADLINE_MS = "sleep_timer_deadline_ms"
    private const val KEY_WAKE_DEADLINE_MS = "wake_timer_deadline_ms"
    private const val KEY_WAKE_CHANNEL_CMD = "wake_timer_channel_cmd"
    private const val KEY_WAKE_CHANNEL_LABEL = "wake_timer_channel_label"
    private const val KEY_CUR_CH_TITLE = "last_ch_cur_title"
    private const val KEY_CUR_CH_PAYLOAD = "last_ch_cur_payload"
    private const val KEY_CUR_CH_IS_URL = "last_ch_cur_is_url"
    private const val KEY_PREV_CH_TITLE = "last_ch_prev_title"
    private const val KEY_PREV_CH_PAYLOAD = "last_ch_prev_payload"
    private const val KEY_PREV_CH_IS_URL = "last_ch_prev_is_url"
    private const val KEY_PER_TV_RECALL_JSON = "per_tv_channel_recall_json"
    private const val KEY_RESUME_JSON = "resume_positions_json"
    const val ACTION_SLEEP_TIMER_FIRE = "com.duytv.duybox.ACTION_SLEEP_TIMER_FIRE"
    const val ACTION_WAKE_TIMER_FIRE = "com.duytv.duybox.ACTION_WAKE_TIMER_FIRE"
    private const val REQ_CODE_SLEEP = 4401
    private const val REQ_CODE_WAKE = 4402

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // --- 1. Wake-Up Progress & Anti-Spam Debounce ---
    private val _wakeProgressFlow = MutableStateFlow("")
    val wakeProgressFlow: StateFlow<String> = _wakeProgressFlow.asStateFlow()
    private val activeCastFingerprint = AtomicReference("")
    @Volatile private var activeCastStartedMs: Long = 0L

    fun shouldDebounceDuplicateTap(
        newFingerprint: String,
        currentFingerprint: String,
        elapsedMs: Long,
        hardTimeoutMs: Long = 12_000L
    ): Boolean {
        if (newFingerprint.isBlank() || currentFingerprint.isBlank()) return false
        if (elapsedMs !in 0L until hardTimeoutMs) return false
        return newFingerprint == currentFingerprint
    }

    suspend fun <T> runWithWakeProgress(
        tvName: String,
        actionFingerprint: String,
        likelyColdWake: Boolean,
        block: suspend () -> T
    ): T? {
        val now = System.currentTimeMillis()
        val curFp = activeCastFingerprint.get()
        if (shouldDebounceDuplicateTap(actionFingerprint, curFp, now - activeCastStartedMs)) {
            return null
        }
        activeCastFingerprint.set(actionFingerprint)
        activeCastStartedMs = now
        val tickerJob: Job? = if (likelyColdWake) {
            scope.launch {
                var sec = 1
                while (isActive && sec <= 12) {
                    _wakeProgressFlow.value = "⚡ Đang đánh thức $tvName & nạp luồng (${sec}s)..."
                    delay(1000L)
                    sec++
                }
            }
        } else null
        return try {
            withTimeoutOrNull(14_500L) { block() }
        } finally {
            tickerJob?.cancel()
            _wakeProgressFlow.value = ""
            if (activeCastFingerprint.get() == actionFingerprint) {
                activeCastFingerprint.set("")
            }
        }
    }

    // --- 2. Smart Sleep Timer & Wake Timer (Hẹn Giờ Tắt & Hẹn Giờ Bật Tivi) ---
    private val _sleepRemainingSecFlow = MutableStateFlow(0L)
    val sleepRemainingSecFlow: StateFlow<Long> = _sleepRemainingSecFlow.asStateFlow()
    private val _wakeRemainingSecFlow = MutableStateFlow(0L)
    val wakeRemainingSecFlow: StateFlow<Long> = _wakeRemainingSecFlow.asStateFlow()
    private val _wakeChannelLabelFlow = MutableStateFlow("VTV1 HD")
    val wakeChannelLabelFlow: StateFlow<String> = _wakeChannelLabelFlow.asStateFlow()

    @Volatile private var sleepTickerJob: Job? = null
    @Volatile private var wakeTickerJob: Job? = null

    data class WakeTimerVoiceSpec(
        val cancel: Boolean = false,
        val delayMinutes: Int? = null,
        val clockHour24: Int? = null,
        val clockMinute: Int = 0
    )

    fun parseWakeTimerFromVoice(raw: String): WakeTimerVoiceSpec? {
        val f = DuyAiBrainEngine.foldVietnamese(raw)
        if (f.isEmpty()) return null
        val isWakeWord = f.contains("bat tivi") || f.contains("bat tv") || f.contains("mo tivi") || f.contains("mo tv") ||
            f.contains("hen gio bat") || f.contains("hen bat") || f.contains("hen gio mo")
        if (!isWakeWord) return null
        if (f.contains("huy") || f.contains("bo hen")) {
            return WakeTimerVoiceSpec(cancel = true)
        }
        // Dạng 1: Hẹn sau X phút / X tiếng nữa bật Tivi
        if (f.contains("nua") || f.contains("sau ")) {
            var totalMin = 0
            Regex("""(\d{1,2})\s*(?:tieng|gio)""").find(f)?.let { m ->
                totalMin += (m.groupValues[1].toIntOrNull() ?: 0) * 60
                if (f.contains("ruoi")) totalMin += 30
            }
            Regex("""(\d{1,3})\s*(?:phut|p\b)""").find(f)?.let { m ->
                totalMin += (m.groupValues[1].toIntOrNull() ?: 0)
            }
            if (totalMin > 0) return WakeTimerVoiceSpec(delayMinutes = totalMin.coerceIn(1, 1440))
        }
        // Dạng 2: Hẹn đúng giờ đồng hồ ("hẹn 6 giờ sáng bật tivi", "hẹn 18 giờ 30 bật tivi")
        val clockMatch = Regex("""(\d{1,2})\s*(?:gio|h)(?:\s*(\d{1,2}))?""").find(f)
        if (clockMatch != null && !f.contains("tieng")) {
            var hr = clockMatch.groupValues[1].toIntOrNull() ?: return null
            var mn = clockMatch.groupValues.getOrNull(2)?.toIntOrNull() ?: 0
            if (f.contains("ruoi") && mn == 0) mn = 30
            if ((f.contains("chieu") || f.contains("toi")) && hr in 1..11) hr += 12
            if (f.contains("sang") && hr == 12) hr = 0
            if (hr in 0..23 && mn in 0..59) {
                return WakeTimerVoiceSpec(clockHour24 = hr, clockMinute = mn)
            }
        }
        val minOnly = Regex("""(\d{1,3})\s*(?:phut|p\b)""").find(f)?.groupValues?.getOrNull(1)?.toIntOrNull()
        if (minOnly != null && minOnly > 0) {
            return WakeTimerVoiceSpec(delayMinutes = minOnly.coerceIn(1, 1440))
        }
        return null
    }

    fun parseSleepTimerMinutesFromVoice(raw: String): Int? {
        val f = DuyAiBrainEngine.foldVietnamese(raw)
        if (f.isEmpty()) return null
        if (f.contains("bat tivi") || f.contains("bat tv") || f.contains("mo tivi") || f.contains("hen gio bat") || f.contains("hen bat")) {
            return null
        }
        if ((f.contains("huy") || f.contains("tat") || f.contains("bo")) && f.contains("hen gio")) {
            return 0
        }
        val hasSleepIntent = f.contains("hen gio") ||
            ((f.contains("hen ") || f.contains("sau ") || f.contains("nua ")) && (f.contains("tat tivi") || f.contains("tat tv") || f.contains("di ngu")))
        if (!hasSleepIntent) return null

        var totalMin = 0
        Regex("""(\d{1,2})\s*(?:tieng|gio)""").find(f)?.let { m ->
            totalMin += (m.groupValues[1].toIntOrNull() ?: 0) * 60
            if (f.contains("ruoi")) totalMin += 30
        }
        Regex("""(\d{1,3})\s*(?:phut|p\b)""").find(f)?.let { m ->
            totalMin += (m.groupValues[1].toIntOrNull() ?: 0)
        }
        return if (totalMin > 0) totalMin.coerceIn(1, 720) else null
    }

    fun armSleepTimer(context: Context, minutes: Int): String {
        val appCtx = context.applicationContext
        if (minutes <= 0) {
            cancelSleepTimer(appCtx)
            return "⏹️ Đã hủy hẹn giờ tắt Tivi"
        }
        val safeMin = minutes.coerceIn(1, 720)
        val deadline = System.currentTimeMillis() + safeMin * 60_000L
        appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_SLEEP_DEADLINE_MS, deadline)
            .apply()

        try {
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val pi = buildSleepPendingIntent(appCtx)
            if (am != null) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadline, pi)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "AlarmManager fallback to coroutine timer: ${e.message}")
        }

        startSleepTicker(appCtx)
        val tvName = WirelessTvCastEngine.getActiveTargetName(appCtx)
        return "⏲️ Đã hẹn $safeMin phút nữa tự động tắt $tvName!"
    }

    fun cancelSleepTimer(context: Context) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_SLEEP_DEADLINE_MS)
            .apply()
        try {
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.cancel(buildSleepPendingIntent(appCtx))
        } catch (_: Exception) {}
        sleepTickerJob?.cancel()
        sleepTickerJob = null
        _sleepRemainingSecFlow.value = 0L
    }

    fun syncSleepTimerOnResume(context: Context) {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val deadline = prefs.getLong(KEY_SLEEP_DEADLINE_MS, 0L)
        if (deadline > System.currentTimeMillis()) {
            startSleepTicker(appCtx)
        } else {
            _sleepRemainingSecFlow.value = 0L
        }
        val wakeDeadline = prefs.getLong(KEY_WAKE_DEADLINE_MS, 0L)
        _wakeChannelLabelFlow.value = prefs.getString(KEY_WAKE_CHANNEL_LABEL, "VTV1 HD").orEmpty().ifBlank { "VTV1 HD" }
        if (wakeDeadline > System.currentTimeMillis()) {
            startWakeTicker(appCtx)
        } else {
            _wakeRemainingSecFlow.value = 0L
        }
    }

    fun armWakeTimerMinutes(
        context: Context,
        minutes: Int,
        channelCommand: String = "mở kênh vtv1",
        channelLabel: String = "VTV1 HD"
    ): String {
        val appCtx = context.applicationContext
        if (minutes <= 0) {
            cancelWakeTimer(appCtx)
            return "⏹️ Đã hủy hẹn giờ bật Tivi"
        }
        val safeMin = minutes.coerceIn(1, 1440)
        val deadline = System.currentTimeMillis() + safeMin * 60_000L
        scheduleWakeDeadline(appCtx, deadline, channelCommand, channelLabel)
        val tvName = WirelessTvCastEngine.getActiveTargetName(appCtx)
        return "🌅 Đã hẹn $safeMin phút nữa tự BẬT $tvName & mở $channelLabel!"
    }

    fun armWakeTimerAtClock(
        context: Context,
        hour24: Int,
        minute: Int,
        channelCommand: String = "mở kênh vtv1",
        channelLabel: String = "VTV1 HD"
    ): String {
        val appCtx = context.applicationContext
        val cal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, hour24.coerceIn(0, 23))
            set(java.util.Calendar.MINUTE, minute.coerceIn(0, 59))
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis() + 5_000L) {
                add(java.util.Calendar.DAY_OF_YEAR, 1)
            }
        }
        scheduleWakeDeadline(appCtx, cal.timeInMillis, channelCommand, channelLabel)
        val tvName = WirelessTvCastEngine.getActiveTargetName(appCtx)
        val clockStr = "%02d:%02d".format(Locale.US, hour24.coerceIn(0, 23), minute.coerceIn(0, 59))
        return "🌅 Đã hẹn $clockStr tự động BẬT $tvName & mở $channelLabel!"
    }

    private fun scheduleWakeDeadline(
        appCtx: Context,
        deadlineMs: Long,
        channelCommand: String,
        channelLabel: String
    ) {
        appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_WAKE_DEADLINE_MS, deadlineMs)
            .putString(KEY_WAKE_CHANNEL_CMD, channelCommand)
            .putString(KEY_WAKE_CHANNEL_LABEL, channelLabel)
            .apply()
        _wakeChannelLabelFlow.value = channelLabel
        try {
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            val pi = buildWakePendingIntent(appCtx)
            if (am != null) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadlineMs, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, deadlineMs, pi)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Wake AlarmManager fallback: ${e.message}")
        }
        startWakeTicker(appCtx)
    }

    fun cancelWakeTimer(context: Context) {
        val appCtx = context.applicationContext
        appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(KEY_WAKE_DEADLINE_MS)
            .apply()
        try {
            val am = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            am?.cancel(buildWakePendingIntent(appCtx))
        } catch (_: Exception) {}
        wakeTickerJob?.cancel()
        wakeTickerJob = null
        _wakeRemainingSecFlow.value = 0L
    }

    private fun startWakeTicker(appCtx: Context) {
        wakeTickerJob?.cancel()
        wakeTickerJob = scope.launch {
            while (isActive) {
                val deadline = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getLong(KEY_WAKE_DEADLINE_MS, 0L)
                if (deadline <= 0L) {
                    _wakeRemainingSecFlow.value = 0L
                    break
                }
                val remMs = deadline - System.currentTimeMillis()
                if (remMs <= 0L) {
                    _wakeRemainingSecFlow.value = 0L
                    executeScheduledWakeUp(appCtx)
                    break
                }
                _wakeRemainingSecFlow.value = (remMs + 999L) / 1000L
                delay(1000L)
            }
        }
    }

    private val timerFireLock = Any()

    internal suspend fun executeScheduledWakeUp(context: Context) = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        val appCtx = context.applicationContext
        val cmd: String
        synchronized(timerFireLock) {
            val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getLong(KEY_WAKE_DEADLINE_MS, 0L) <= 0L) return@withContext
            cmd = prefs.getString(KEY_WAKE_CHANNEL_CMD, "mở kênh vtv1").orEmpty().ifBlank { "mở kênh vtv1" }
            prefs.edit().remove(KEY_WAKE_DEADLINE_MS).apply()
        }
        cancelWakeTimer(appCtx)
        CecAndTvControlBridge.powerTv(appCtx, turnOn = true)
        WirelessTvCastEngine.lockSession()
        delay(1200L)
        WirelessTvCastEngine.sendCommandToActiveTv(appCtx, cmd)
    }

    private fun startSleepTicker(appCtx: Context) {
        sleepTickerJob?.cancel()
        sleepTickerJob = scope.launch {
            while (isActive) {
                val deadline = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getLong(KEY_SLEEP_DEADLINE_MS, 0L)
                if (deadline <= 0L) {
                    _sleepRemainingSecFlow.value = 0L
                    break
                }
                val remMs = deadline - System.currentTimeMillis()
                if (remMs <= 0L) {
                    _sleepRemainingSecFlow.value = 0L
                    executeScheduledSleepShutdown(appCtx)
                    break
                }
                _sleepRemainingSecFlow.value = (remMs + 999L) / 1000L
                delay(1000L)
            }
        }
    }

    internal suspend fun executeScheduledSleepShutdown(context: Context) = kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
        val appCtx = context.applicationContext
        synchronized(timerFireLock) {
            val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getLong(KEY_SLEEP_DEADLINE_MS, 0L) <= 0L) return@withContext
            prefs.edit().remove(KEY_SLEEP_DEADLINE_MS).apply()
        }
        cancelSleepTimer(appCtx)
        stopPrivateListening(appCtx, unmuteTv = false)
        WirelessTvCastEngine.disconnectSessionAndHandlePower(appCtx, forcePowerOff = true)
    }

    private fun buildSleepPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, DuyBoxSleepTimerReceiver::class.java).apply {
            action = ACTION_SLEEP_TIMER_FIRE
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(context, REQ_CODE_SLEEP, intent, flags)
    }

    private fun buildWakePendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, DuyBoxSleepTimerReceiver::class.java).apply {
            action = ACTION_WAKE_TIMER_FIRE
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(context, REQ_CODE_WAKE, intent, flags)
    }

    fun formatSleepCountdown(remSec: Long): String {
        if (remSec <= 0L) return ""
        val m = remSec / 60L
        val s = remSec % 60L
        return "⏲️ Tắt %02d:%02d".format(Locale.US, m, s)
    }

    fun formatWakeCountdown(remSec: Long): String {
        if (remSec <= 0L) return ""
        val h = remSec / 3600L
        val m = (remSec % 3600L) / 60L
        val s = remSec % 60L
        return if (h > 0L) "🌅 Bật %02dh%02dp".format(Locale.US, h, m)
        else "🌅 Bật %02d:%02d".format(Locale.US, m, s)
    }

    // --- 3. Night Private Listening (Nghe Riêng Qua Tai Nghe Điện Thoại Ban Đêm) ---
    private val _privateListeningActiveFlow = MutableStateFlow(false)
    val privateListeningActiveFlow: StateFlow<Boolean> = _privateListeningActiveFlow.asStateFlow()
    private val _privateListeningTitleFlow = MutableStateFlow("")
    val privateListeningTitleFlow: StateFlow<String> = _privateListeningTitleFlow.asStateFlow()

    @Volatile private var privatePlayer: MediaPlayer? = null
    @Volatile private var noisyReceiverRegistered = false
    @Volatile private var usingLoudspeakerWithoutHeadset = false
    @Volatile private var nightSyncJob: Job? = null

    private val noisyAudioReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && context != null) {
                scope.launch { stopPrivateListening(context.applicationContext, unmuteTv = true) }
            }
        }
    }

    fun isHeadsetConnected(context: Context): Boolean {
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return try {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { dev ->
                when (dev.type) {
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_USB_HEADSET -> true
                    else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                }
            }
        } catch (_: Exception) {
            false
        }
    }

    fun isPrivateListeningLoudspeakerActive(): Boolean =
        _privateListeningActiveFlow.value && usingLoudspeakerWithoutHeadset

    fun duckPrivateListeningForVoice(duck: Boolean) {
        val mp = privatePlayer ?: return
        try {
            val v = if (duck) 0.10f else 1.0f
            mp.setVolume(v, v)
        } catch (_: Exception) {}
    }

    fun refreshPrivatePlayerAudioDsp(context: Context) {
        val mp = privatePlayer ?: return
        runCatching {
            DuyBoxSuperIntelligenceEngine.applyHardwareDialogueEnhancerToSession(context.applicationContext, mp.audioSessionId)
        }
    }

    suspend fun togglePrivateListening(context: Context): Pair<Boolean, String> {
        return if (_privateListeningActiveFlow.value) {
            stopPrivateListening(context, unmuteTv = true)
            true to "🔊 Đã tắt Nghe riêng tai nghe & mở lại tiếng Tivi!"
        } else {
            startPrivateListening(context)
        }
    }

    suspend fun startPrivateListening(
        context: Context,
        explicitStreamUrl: String? = null,
        explicitTitle: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val rawState = ZeroAppTvCasterEngine.currentZeroAppState()
        val candidateUrl = explicitStreamUrl?.takeIf { it.isNotBlank() }
            ?: extractOriginalStreamFromProxyUrl(rawState.mediaUrl)
            ?: getCurrentRecalledStreamUrl(appCtx)
        if (candidateUrl.isNullOrBlank() || WirelessTvCastEngine.isYouTubeUrl(candidateUrl)) {
            return@withContext false to "⚠️ Hãy mở một kênh Truyền hình hoặc Phim HLS trước khi bật Nghe riêng tai nghe đêm!"
        }

        val hasHeadset = isHeadsetConnected(appCtx)
        usingLoudspeakerWithoutHeadset = !hasHeadset
        val title = explicitTitle?.takeIf { it.isNotBlank() } ?: rawState.title.ifBlank { "Kênh TV Đang Phát" }
        val ip = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val tvName = WirelessTvCastEngine.getActiveTargetName(appCtx)

        // 1. Tắt tiếng Tivi để không ồn phòng ngủ
        if (ip != WirelessTvCastEngine.LOCAL_HOST_IP) {
            GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, mute = true)
        }

        // 2. Mở MediaPlayer ở chế độ USAGE_MEDIA (giữ Bluetooth A2DP stereo chất lượng cao, 0 tụt xuống SCO 8kHz)
        stopPrivatePlayerOnly(appCtx)
        val started = try {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            mp.setDataSource(candidateUrl)
            mp.setOnPreparedListener { player ->
                try {
                    DuyBoxSuperIntelligenceEngine.applyHardwareDialogueEnhancerToSession(appCtx, player.audioSessionId)
                    player.start()
                } catch (_: Exception) {}
            }
            mp.prepareAsync()
            privatePlayer = mp
            registerNoisyReceiverIfNeeded(appCtx)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Private listening MediaPlayer error: ${e.message}")
            false
        }

        if (!started) {
            if (ip != WirelessTvCastEngine.LOCAL_HOST_IP) {
                GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, mute = false)
            }
            return@withContext false to "⚠️ Không nạp được luồng âm thanh kênh này trên điện thoại"
        }

        _privateListeningTitleFlow.value = title
        _privateListeningActiveFlow.value = true
        if (usingLoudspeakerWithoutHeadset) {
            VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(appCtx)
        }
        val routeLabel = if (hasHeadset) "tai nghe của anh" else "loa điện thoại (cắm tai nghe để chống nhiễu mic)"
        true to "🎧 Đã tắt tiếng $tvName & chuyển âm thanh \"$title\" sang $routeLabel!"
    }

    suspend fun stopPrivateListening(context: Context, unmuteTv: Boolean = true) = withContext(Dispatchers.IO) {
        nightSyncJob?.cancel()
        nightSyncJob = null
        val appCtx = context.applicationContext
        val wasActive = _privateListeningActiveFlow.value
        stopPrivatePlayerOnly(appCtx)
        _privateListeningActiveFlow.value = false
        _privateListeningTitleFlow.value = ""
        usingLoudspeakerWithoutHeadset = false
        if (wasActive && unmuteTv) {
            val ip = WirelessTvCastEngine.getActiveTargetIp(appCtx)
            if (ip != WirelessTvCastEngine.LOCAL_HOST_IP) {
                GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, mute = false)
            }
        }
        VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(appCtx)
    }

    /**
     * Tự động đồng bộ Tai nghe đêm khi người dùng đổi sang kênh HLS mới (khớp môi sau 850ms),
     * hoặc tự động tắt Nghe riêng + mở lại tiếng Tivi (unmute) khi chuyển sang YouTube / thoát phiên!
     */
    fun onActiveMediaSwitched(
        context: Context,
        newStreamUrl: String?,
        newTitle: String,
        isYouTubeOrNonHls: Boolean
    ) {
        if (!_privateListeningActiveFlow.value) return
        nightSyncJob?.cancel()
        val appCtx = context.applicationContext
        val unwrapped = newStreamUrl?.let { extractOriginalStreamFromProxyUrl(it) ?: it }?.trim().orEmpty()
        if (isYouTubeOrNonHls || unwrapped.isBlank() || WirelessTvCastEngine.isYouTubeUrl(unwrapped)) {
            nightSyncJob = scope.launch {
                stopPrivateListening(appCtx, unmuteTv = true)
            }
        } else {
            nightSyncJob = scope.launch {
                delay(850L)
                if (_privateListeningActiveFlow.value) {
                    startPrivateListening(
                        context = appCtx,
                        explicitStreamUrl = unwrapped,
                        explicitTitle = newTitle
                    )
                }
            }
        }
    }

    fun nudgePrivateListeningSyncMs(deltaMs: Int): String {
        val mp = privatePlayer ?: return "⚠️ Chưa bật Nghe riêng tai nghe"
        return try {
            val cur = mp.currentPosition
            val dur = mp.duration
            if (dur > 1000) {
                val target = (cur + deltaMs).coerceIn(0, dur - 200)
                mp.seekTo(target)
                val sign = if (deltaMs >= 0) "+" else ""
                "🎧 Đã dịch đồng bộ tiếng ${sign}${deltaMs}ms"
            } else {
                "🎧 Luồng trực tiếp đang tự đồng bộ bộ đệm A2DP"
            }
        } catch (_: Exception) {
            "⚠️ Không chỉnh được mốc đồng bộ"
        }
    }

    private fun stopPrivatePlayerOnly(appCtx: Context) {
        try {
            if (noisyReceiverRegistered) {
                appCtx.unregisterReceiver(noisyAudioReceiver)
                noisyReceiverRegistered = false
            }
        } catch (_: Exception) {}
        try {
            privatePlayer?.stop()
        } catch (_: Exception) {}
        try {
            privatePlayer?.release()
        } catch (_: Exception) {}
        privatePlayer = null
    }

    private fun registerNoisyReceiverIfNeeded(appCtx: Context) {
        if (noisyReceiverRegistered) return
        try {
            appCtx.registerReceiver(noisyAudioReceiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            noisyReceiverRegistered = true
        } catch (_: Exception) {}
    }

    internal fun extractOriginalStreamFromProxyUrl(rawUrl: String): String? {
        if (rawUrl.isBlank()) return null
        if (!rawUrl.contains("/proxy?url=", ignoreCase = true)) return rawUrl
        return try {
            java.net.URLDecoder.decode(rawUrl.substringAfter("url=").substringBefore("&"), "UTF-8")
        } catch (_: Exception) {
            null
        }
    }

    // --- 4. Last-Channel Recall / Ping-Pong ("↺ Kênh Vừa Nãy" — Tách riêng theo từng IP Tivi & Reactive 0ms) ---
    private val _previousChannelByIpFlow = MutableStateFlow<Map<String, String>>(emptyMap())
    val previousChannelByIpFlow: StateFlow<Map<String, String>> = _previousChannelByIpFlow.asStateFlow()

    fun syncPreviousChannelsOnResume(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = try { JSONObject(prefs.getString(KEY_PER_TV_RECALL_JSON, "{}").orEmpty()) } catch (_: Exception) { JSONObject() }
        val map = LinkedHashMap<String, String>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val ip = keys.next()
            val prevTitle = root.optJSONObject(ip)?.optString("prevTitle", "").orEmpty()
            if (prevTitle.isNotBlank()) {
                map[ip] = prevTitle
            }
        }
        if (map.isEmpty()) {
            val legacyPrev = prefs.getString(KEY_PREV_CH_TITLE, "").orEmpty()
            if (legacyPrev.isNotBlank()) {
                map[WirelessTvCastEngine.getActiveTargetIp(context)] = legacyPrev
            }
        }
        _previousChannelByIpFlow.value = map
    }

    fun recordConfirmedChannel(
        context: Context,
        title: String,
        payloadCommandOrUrl: String,
        isDirectUrl: Boolean,
        targetIp: String = WirelessTvCastEngine.getActiveTargetIp(context)
    ) {
        val cleanPayload = payloadCommandOrUrl.trim()
        val cleanTitle = title.trim().ifBlank { cleanPayload }
        val cleanIp = targetIp.trim().ifBlank { WirelessTvCastEngine.LOCAL_HOST_IP }
        if (cleanPayload.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = try { JSONObject(prefs.getString(KEY_PER_TV_RECALL_JSON, "{}").orEmpty()) } catch (_: Exception) { JSONObject() }
        val entry = root.optJSONObject(cleanIp) ?: JSONObject()

        val curPayload = entry.optString("curPayload", "").ifBlank {
            prefs.getString(KEY_CUR_CH_PAYLOAD, "").orEmpty().takeIf { root.length() == 0 }.orEmpty()
        }
        val curTitle = entry.optString("curTitle", "").ifBlank {
            prefs.getString(KEY_CUR_CH_TITLE, "").orEmpty().takeIf { root.length() == 0 }.orEmpty()
        }
        val curIsUrl = if (entry.has("curIsUrl")) entry.optBoolean("curIsUrl", false) else prefs.getBoolean(KEY_CUR_CH_IS_URL, false)

        // Chỉ đôn kênh hiện tại xuống "Kênh trước" khi thực sự đổi sang kênh khác (chống Auto-Failover ghi đè!)
        val editor = prefs.edit()
        if (curPayload.isNotEmpty() && !curTitle.equals(cleanTitle, ignoreCase = true) && curPayload != cleanPayload) {
            entry.put("prevTitle", curTitle)
            entry.put("prevPayload", curPayload)
            entry.put("prevIsUrl", curIsUrl)
            editor.putString(KEY_PREV_CH_TITLE, curTitle)
                .putString(KEY_PREV_CH_PAYLOAD, curPayload)
                .putBoolean(KEY_PREV_CH_IS_URL, curIsUrl)
        }
        entry.put("curTitle", cleanTitle)
        entry.put("curPayload", cleanPayload)
        entry.put("curIsUrl", isDirectUrl)
        root.put(cleanIp, entry)

        editor.putString(KEY_CUR_CH_TITLE, cleanTitle)
            .putString(KEY_CUR_CH_PAYLOAD, cleanPayload)
            .putBoolean(KEY_CUR_CH_IS_URL, isDirectUrl)
            .putString(KEY_PER_TV_RECALL_JSON, root.toString())
            .apply()

        val prevNow = entry.optString("prevTitle", "")
        if (prevNow.isNotBlank()) {
            _previousChannelByIpFlow.value = _previousChannelByIpFlow.value.toMutableMap().apply {
                put(cleanIp, prevNow)
            }
        }
    }

    fun getPreviousChannelTitle(
        context: Context,
        targetIp: String = WirelessTvCastEngine.getActiveTargetIp(context)
    ): String {
        val cleanIp = targetIp.trim().ifBlank { WirelessTvCastEngine.LOCAL_HOST_IP }
        _previousChannelByIpFlow.value[cleanIp]?.takeIf { it.isNotBlank() }?.let { return it }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = try { JSONObject(prefs.getString(KEY_PER_TV_RECALL_JSON, "{}").orEmpty()) } catch (_: Exception) { JSONObject() }
        return root.optJSONObject(cleanIp)?.optString("prevTitle", "")
            ?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_PREV_CH_TITLE, "").orEmpty()
    }

    fun getCurrentChannelTitle(
        context: Context,
        targetIp: String = WirelessTvCastEngine.getActiveTargetIp(context)
    ): String {
        val cleanIp = targetIp.trim().ifBlank { WirelessTvCastEngine.LOCAL_HOST_IP }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = try { JSONObject(prefs.getString(KEY_PER_TV_RECALL_JSON, "{}").orEmpty()) } catch (_: Exception) { JSONObject() }
        return root.optJSONObject(cleanIp)?.optString("curTitle", "")
            ?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_CUR_CH_TITLE, "").orEmpty()
    }

    private fun getCurrentRecalledStreamUrl(
        context: Context,
        targetIp: String = WirelessTvCastEngine.getActiveTargetIp(context)
    ): String? {
        val cleanIp = targetIp.trim().ifBlank { WirelessTvCastEngine.LOCAL_HOST_IP }
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = try { JSONObject(prefs.getString(KEY_PER_TV_RECALL_JSON, "{}").orEmpty()) } catch (_: Exception) { JSONObject() }
        val entry = root.optJSONObject(cleanIp)
        if (entry != null) {
            val payload = entry.optString("curPayload", "")
            val isUrl = entry.optBoolean("curIsUrl", false)
            if (isUrl && payload.startsWith("http", true)) return payload
        }
        val payload = prefs.getString(KEY_CUR_CH_PAYLOAD, "").orEmpty()
        val isUrl = prefs.getBoolean(KEY_CUR_CH_IS_URL, false)
        return if (isUrl && payload.startsWith("http", true)) payload else null
    }

    suspend fun recallPreviousChannel(context: Context): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        val targetIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val prefs = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = try { JSONObject(prefs.getString(KEY_PER_TV_RECALL_JSON, "{}").orEmpty()) } catch (_: Exception) { JSONObject() }
        val entry = root.optJSONObject(targetIp)
        val prevTitle = entry?.optString("prevTitle", "")?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_PREV_CH_TITLE, "").orEmpty()
        val prevPayload = entry?.optString("prevPayload", "")?.takeIf { it.isNotBlank() }
            ?: prefs.getString(KEY_PREV_CH_PAYLOAD, "").orEmpty()
        val prevIsUrl = entry?.optBoolean("prevIsUrl", false)
            ?: prefs.getBoolean(KEY_PREV_CH_IS_URL, false)
        if (prevPayload.isBlank()) {
            return false to "⚠️ Chưa có kênh vừa xem trước đó trên ${WirelessTvCastEngine.getActiveTargetName(appCtx)} để quay lại"
        }
        return if (prevIsUrl) {
            val (ok, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                context = appCtx,
                mediaUrl = prevPayload,
                title = prevTitle.ifBlank { "Kênh trước" },
                usePhoneProxy = !WirelessTvCastEngine.isYouTubeUrl(prevPayload),
                isLiveStreamHint = true
            )
            ok to if (ok) "↺ Đã quay lại kênh trước: $prevTitle" else msg
        } else {
            val (ok, msg) = WirelessTvCastEngine.sendCommandToActiveTv(appCtx, prevPayload)
            ok to if (ok) "↺ Đã quay lại kênh trước: $prevTitle" else msg
        }
    }

    fun isLastChannelRecallVoice(raw: String): Boolean {
        val f = DuyAiBrainEngine.foldVietnamese(raw)
        return f.contains("kenh vua nay") || f.contains("kenh vua xem") ||
            f.contains("quay lai kenh truoc") || f.contains("ve kenh cu") || f == "kenh cu"
    }

    // --- 5. Voice Seek & Continue Watching ResumeSec ---
    data class SeekVoiceSpec(val targetSec: Double? = null, val deltaSec: Double? = null)

    fun parseVoiceSeekSpec(raw: String): SeekVoiceSpec? {
        val f = DuyAiBrainEngine.foldVietnamese(raw)
        if (!f.contains("tua ")) return null
        if (f.contains("tua ve dau") || f.contains("phat lai tu dau")) {
            return SeekVoiceSpec(targetSec = 0.0)
        }
        val isBackward = f.contains("tua lui") || f.contains("tua lai") || f.contains("lui lai")
        val isAbsolute = !isBackward && (f.contains("tua den phut") || f.contains("tua toi phut") || f.contains("tua den moc"))

        var sec = 0.0
        Regex("""(\d{1,2})\s*(?:tieng|gio)""").find(f)?.let { sec += (it.groupValues[1].toIntOrNull() ?: 0) * 3600.0 }
        Regex("""(?:phut(?:\s+thu)?\s*(\d{1,3})|(\d{1,3})\s*phut)""").find(f)?.let { m ->
            val v = m.groupValues[1].ifBlank { m.groupValues[2] }.toIntOrNull() ?: 0
            sec += v * 60.0
        }
        Regex("""(\d{1,4})\s*giay""").find(f)?.let { sec += (it.groupValues[1].toIntOrNull() ?: 0).toDouble() }
        if (sec <= 0.0) return null

        return when {
            isAbsolute -> SeekVoiceSpec(targetSec = sec)
            isBackward -> SeekVoiceSpec(deltaSec = -sec)
            else -> SeekVoiceSpec(deltaSec = +sec)
        }
    }

    fun shouldSaveResumePosition(positionSec: Double, durationSec: Double, playerState: String): Boolean {
        if (positionSec.isNaN() || positionSec < 15.0) return false
        val st = playerState.uppercase(Locale.ROOT)
        if (st != "PLAYING" && st != "PAUSED") return false
        if (durationSec > 30.0 && (positionSec / durationSec) >= 0.95) return false
        return true
    }

    fun saveResumePosition(
        context: Context,
        mediaKey: String,
        positionSec: Double,
        durationSec: Double,
        playerState: String
    ) {
        val key = normalizeMediaResumeKey(mediaKey)
        if (key.isEmpty()) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val root = try { JSONObject(prefs.getString(KEY_RESUME_JSON, "{}").orEmpty()) } catch (_: Exception) { JSONObject() }

        // Nếu xem quá 95% thời lượng -> xóa mốc dở dang để lần sau xem lại từ đầu
        if (durationSec > 30.0 && (positionSec / durationSec) >= 0.95) {
            if (root.has(key)) {
                root.remove(key)
                prefs.edit().putString(KEY_RESUME_JSON, root.toString()).apply()
            }
            return
        }
        if (!shouldSaveResumePosition(positionSec, durationSec, playerState)) return

        val now = System.currentTimeMillis()
        root.put(key, JSONObject().put("pos", positionSec).put("ts", now))

        // Giữ tối đa 30 phim gần nhất trong 7 ngày (0 phình bộ nhớ)
        val cutoff = now - 7L * 24L * 3600_000L
        val entries = mutableListOf<Pair<String, Long>>()
        val keysIter = root.keys()
        val staleKeys = mutableListOf<String>()
        while (keysIter.hasNext()) {
            val k = keysIter.next()
            val ts = root.optJSONObject(k)?.optLong("ts", 0L) ?: 0L
            if (ts < cutoff) staleKeys.add(k) else entries.add(k to ts)
        }
        staleKeys.forEach { root.remove(it) }
        if (entries.size > 30) {
            entries.sortedByDescending { it.second }.drop(30).forEach { root.remove(it.first) }
        }
        prefs.edit().putString(KEY_RESUME_JSON, root.toString()).apply()
    }

    fun getSavedResumePositionSec(context: Context, mediaKey: String): Double {
        val key = normalizeMediaResumeKey(mediaKey)
        if (key.isEmpty()) return 0.0
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_RESUME_JSON, "{}").orEmpty()
        return try {
            val j = JSONObject(raw).optJSONObject(key) ?: return 0.0
            j.optDouble("pos", 0.0).takeIf { !it.isNaN() && it >= 15.0 } ?: 0.0
        } catch (_: Exception) {
            0.0
        }
    }

    private fun normalizeMediaResumeKey(rawKey: String): String {
        val unwrapped = extractOriginalStreamFromProxyUrl(rawKey) ?: rawKey
        return unwrapped.trim().substringBefore("#").take(180)
    }

    // --- 6. Smart Living-Room Scenes (3 Kịch Bản Cảnh Thông Minh 1 Chạm & Giọng Nói) ---
    enum class SmartScene(val title: String, val chipLabel: String) {
        LATE_NIGHT("Chế độ Đêm Khuya", "🌙 Đêm khuya"),
        LIVE_FOOTBALL("Chế độ Bóng Đá", "⚽ Bóng đá"),
        MORNING_NEWS("Chào Buổi Sáng", "☀️ Sáng sớm")
    }

    fun parseSmartSceneFromVoice(raw: String): SmartScene? {
        val f = DuyAiBrainEngine.foldVietnamese(raw)
        return when {
            f.contains("che do dem khuya") || f.contains("xem dem khuya") || f.contains("che do ban dem") -> SmartScene.LATE_NIGHT
            f.contains("che do bong da") || f.contains("kich ban bong da") -> SmartScene.LIVE_FOOTBALL
            f.contains("chao buoi sang") || f.contains("che do buoi sang") || f.contains("che do sang som") -> SmartScene.MORNING_NEWS
            else -> null
        }
    }

    suspend fun executeSmartScene(context: Context, scene: SmartScene): String = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val tvName = WirelessTvCastEngine.getActiveTargetName(appCtx)
        when (scene) {
            SmartScene.LATE_NIGHT -> {
                val (_, castMsg) = WirelessTvCastEngine.sendCommandToActiveTv(appCtx, "mở vtv3")
                delay(850L) // chờ Receiver ACK tránh mất lệnh SET_VOLUME
                WirelessTvCastEngine.sendCommandToActiveTv(appCtx, "âm lượng 10")
                armSleepTimer(appCtx, 60)
                if (isHeadsetConnected(appCtx)) {
                    startPrivateListening(appCtx)
                    "🌙 Đêm Khuya: Đã mở kênh êm trên $tvName · Tai nghe đêm BẬT · Hẹn tắt 60p!"
                } else {
                    "🌙 Đêm Khuya: $castMsg · Âm lượng êm 10% · Đã hẹn tắt sau 60p!"
                }
            }
            SmartScene.LIVE_FOOTBALL -> {
                val snap = DuyTvLiveSyncEngine.fetchLiveHub(appCtx)
                val match = snap.liveMatches.firstOrNull { it.isLive } ?: snap.liveMatches.firstOrNull()
                val castMsg = if (match != null) {
                    WirelessTvCastEngine.castVideoUrlToActiveTv(
                        context = appCtx,
                        mediaUrl = match.streamUrl,
                        title = "⚽ ${match.homeTeam} vs ${match.awayTeam}",
                        usePhoneProxy = true,
                        isLiveStreamHint = true
                    ).second
                } else {
                    WirelessTvCastEngine.sendCommandToActiveTv(appCtx, "mở vtv3").second
                }
                delay(850L)
                WirelessTvCastEngine.sendCommandToActiveTv(appCtx, "âm lượng 35")
                "⚽ Bóng Đá: $castMsg · Âm lượng sân cỏ 35%!"
            }
            SmartScene.MORNING_NEWS -> {
                val (_, castMsg) = WirelessTvCastEngine.sendCommandToActiveTv(appCtx, "mở vtv1")
                delay(850L)
                WirelessTvCastEngine.sendCommandToActiveTv(appCtx, "âm lượng 20")
                "☀️ Chào Buổi Sáng: $castMsg · Thời sự VTV1 · Âm lượng 20%!"
            }
        }
    }

    // --- 7. Smart TV Volume Auto-Ducking When Listening to Voice (Tự Hạ Nhỏ Tiếng TV 14% Khi Nghe "Lâm Ơi") ---
    private val duckLock = Any()
    @Volatile private var preDuckVolumePct: Int? = null
    @Volatile private var duckSafetyWatchdogJob: Job? = null

    fun cancelDuckRestoreOnExplicitVolumeCommand() {
        synchronized(duckLock) {
            preDuckVolumePct = null
            duckSafetyWatchdogJob?.cancel()
            duckSafetyWatchdogJob = null
        }
    }

    fun duckTvVolumeForVoiceCapture(context: Context) {
        val appCtx = context.applicationContext
        if (_privateListeningActiveFlow.value) return
        val ip = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP || ip.isBlank()) return

        synchronized(duckLock) {
            if (preDuckVolumePct != null) {
                armDuckSafetyWatchdogLocked(appCtx)
                return
            }
        }
        scope.launch {
            val snap = GoogleCastV2Client.queryLiveStatusViaCastV2(ip) ?: return@launch
            if (snap.isMuted || snap.volumePct <= 22) return@launch
            val shouldLower = synchronized(duckLock) {
                if (preDuckVolumePct == null) {
                    preDuckVolumePct = snap.volumePct
                    armDuckSafetyWatchdogLocked(appCtx)
                    true
                } else {
                    false
                }
            }
            if (shouldLower) {
                GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, absoluteLevel = 0.14f)
            }
        }
    }

    private fun armDuckSafetyWatchdogLocked(appCtx: Context) {
        duckSafetyWatchdogJob?.cancel()
        duckSafetyWatchdogJob = scope.launch {
            delay(9_000L)
            restoreDuckedTvVolumeIfNeeded(appCtx)
        }
    }

    fun restoreDuckedTvVolumeIfNeeded(context: Context) {
        val toRestore = synchronized(duckLock) {
            val v = preDuckVolumePct
            preDuckVolumePct = null
            duckSafetyWatchdogJob?.cancel()
            duckSafetyWatchdogJob = null
            v
        } ?: return
        val appCtx = context.applicationContext
        scope.launch {
            val ip = WirelessTvCastEngine.getActiveTargetIp(appCtx)
            if (ip != WirelessTvCastEngine.LOCAL_HOST_IP && ip.isNotBlank()) {
                GoogleCastV2Client.adjustOrSetVolumeViaCastV2(ip, absoluteLevel = (toRestore.coerceIn(0, 100)) / 100f)
            }
        }
    }

    // --- 8. Active Series Episode Queue & Headless Auto-Next / Resume Patrol (Tự Chuyển Tập Tiếp Theo Kể Cả Khi Tắt Màn Hình) ---
    data class ActiveSeriesQueue(
        val movieTitle: String,
        val episodes: List<DuyBoxMovieCatalogEngine.MovieEpisode>,
        val currentIndex: Int
    )

    private data class RoomSeriesRuntime(
        var queue: ActiveSeriesQueue? = null,
        var confirmedPlayback: Boolean = false,
        var lastAutoNextMs: Long = 0L
    )

    private val seriesLock = Any()
    private val seriesByTvIp = java.util.concurrent.ConcurrentHashMap<String, RoomSeriesRuntime>()
    private const val DEFAULT_SERIES_ROOM = "_primary_"

    private fun seriesRoomKey(targetTvIp: String?): String =
        targetTvIp?.trim()?.takeIf { it.isNotEmpty() && it != WirelessTvCastEngine.LOCAL_HOST_IP } ?: DEFAULT_SERIES_ROOM

    fun getActiveSeriesQueue(targetTvIp: String? = null): ActiveSeriesQueue? = synchronized(seriesLock) {
        seriesByTvIp[seriesRoomKey(targetTvIp)]?.queue ?: seriesByTvIp[DEFAULT_SERIES_ROOM]?.queue
    }

    fun registerSeriesEpisodePlayback(
        movieTitle: String,
        episodes: List<DuyBoxMovieCatalogEngine.MovieEpisode>,
        currentIndex: Int,
        targetTvIp: String? = null
    ) {
        val key = seriesRoomKey(targetTvIp)
        if (episodes.size <= 1) {
            clearSeriesQueueOnNonSeriesMedia(targetTvIp)
            return
        }
        synchronized(seriesLock) {
            val q = ActiveSeriesQueue(
                movieTitle = movieTitle.trim(),
                episodes = episodes,
                currentIndex = currentIndex.coerceIn(0, episodes.lastIndex)
            )
            seriesByTvIp[key] = RoomSeriesRuntime(queue = q, confirmedPlayback = false, lastAutoNextMs = 0L)
            if (key != DEFAULT_SERIES_ROOM) {
                seriesByTvIp.putIfAbsent(DEFAULT_SERIES_ROOM, RoomSeriesRuntime(queue = q))
            }
        }
    }

    fun clearSeriesQueueOnNonSeriesMedia(targetTvIp: String? = null) {
        synchronized(seriesLock) {
            seriesByTvIp.remove(seriesRoomKey(targetTvIp))
            if (targetTvIp == null) seriesByTvIp.remove(DEFAULT_SERIES_ROOM)
        }
    }

    internal fun shouldAutoAdvanceNextEpisode(
        hasNextEpisode: Boolean,
        confirmedPlayback: Boolean,
        playerState: String,
        idleReason: String,
        elapsedSinceLastTransitionMs: Long
    ): Boolean {
        if (!hasNextEpisode || !confirmedPlayback) return false
        if (elapsedSinceLastTransitionMs in 0L until 15_000L) return false
        return playerState.equals("IDLE", ignoreCase = true) &&
            idleReason.equals("FINISHED", ignoreCase = true)
    }

    suspend fun stepSeriesEpisode(
        context: Context,
        delta: Int,
        explicitTargetIp: String? = null
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val effectiveIp = explicitTargetIp?.trim()?.takeIf { it.isNotEmpty() } ?: WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val key = seriesRoomKey(effectiveIp)
        val nextPair = synchronized(seriesLock) {
            val rt = seriesByTvIp[key] ?: seriesByTvIp[DEFAULT_SERIES_ROOM] ?: return@synchronized null
            val q = rt.queue ?: return@synchronized null
            val targetIdx = q.currentIndex + delta
            if (targetIdx !in q.episodes.indices) return@synchronized q to null
            val updated = q.copy(currentIndex = targetIdx)
            rt.queue = updated
            rt.confirmedPlayback = false
            rt.lastAutoNextMs = System.currentTimeMillis()
            updated to q.episodes[targetIdx]
        } ?: return@withContext false to "⚠️ Hiện chưa có bộ phim nhiều tập nào đang phát để chuyển tập."

        val (queue, nextEp) = nextPair
        if (nextEp == null) {
            val edgeLabel = if (delta > 0) "tập cuối cùng" else "tập đầu tiên"
            return@withContext false to "ℹ️ Anh đang ở $edgeLabel của bộ phim \"${queue.movieTitle}\" rồi ạ."
        }
        val fullTitle = "🎬 ${queue.movieTitle} - ${nextEp.name}"
        val (ok, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
            context = appCtx,
            mediaUrl = nextEp.m3u8Url,
            title = fullTitle,
            usePhoneProxy = true,
            isLiveStreamHint = false,
            explicitTargetIp = effectiveIp
        )
        if (ok) {
            DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, "⏭️ Đang phát: $fullTitle", autoClearMs = 4500L)
        }
        ok to if (ok) "⏭️ Đang phát tiếp $fullTitle → $msg" else msg
    }

    suspend fun patrolPlaybackForResumeAndAutoNext(context: Context): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val primaryIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val roomIps = (listOf(primaryIp) + BluetoothRemoteEngine.lockedRoomsFlow.value.map { it.tvIp })
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != WirelessTvCastEngine.LOCAL_HOST_IP && WirelessTvCastEngine.isValidIpv4OrLocal(it) }
            .distinct()
        if (roomIps.isEmpty()) return@withContext false

        var anyOnline = false
        for (ip in roomIps) {
            val snap = GoogleCastV2Client.queryLiveStatusViaCastV2(ip) ?: continue
            anyOnline = true
            if (ip == primaryIp) {
                VoiceAntiNoiseBridge.noteTvOnlineObservation(true)
            }
            if (snap.durationSec >= 90.0 && snap.contentId.isNotBlank() && !snap.contentId.contains("/tvbox-screen.jpg")) {
                saveResumePosition(
                    context = appCtx,
                    mediaKey = snap.contentId,
                    positionSec = snap.currentTimeSec,
                    durationSec = snap.durationSec,
                    playerState = snap.playerState
                )
            }
            val shouldStep = synchronized(seriesLock) {
                val rt = seriesByTvIp[seriesRoomKey(ip)]
                    ?: (if (ip == primaryIp) seriesByTvIp[DEFAULT_SERIES_ROOM] else null)
                val queue = rt?.queue
                if (rt != null && queue != null) {
                    if (snap.playerState.equals("PLAYING", ignoreCase = true) && snap.currentTimeSec >= 6.0) {
                        rt.confirmedPlayback = true
                    }
                    shouldAutoAdvanceNextEpisode(
                        hasNextEpisode = queue.currentIndex + 1 < queue.episodes.size,
                        confirmedPlayback = rt.confirmedPlayback,
                        playerState = snap.playerState,
                        idleReason = snap.idleReason,
                        elapsedSinceLastTransitionMs = (System.currentTimeMillis() - rt.lastAutoNextMs).coerceAtLeast(0L)
                    )
                } else false
            }
            if (shouldStep) {
                stepSeriesEpisode(appCtx, delta = +1, explicitTargetIp = ip)
            }
        }
        if (!anyOnline) {
            VoiceAntiNoiseBridge.noteTvOnlineObservation(false)
        }
        anyOnline
    }
}

class DuyBoxSleepTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val act = intent?.action ?: return
        if (context == null || (act != DuyBoxSmartFeaturesEngine.ACTION_SLEEP_TIMER_FIRE && act != DuyBoxSmartFeaturesEngine.ACTION_WAKE_TIMER_FIRE)) return
        val appCtx = context.applicationContext
        val pending = goAsync()
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val wl = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "DuyBox:TimerFireWakeLock")?.apply {
            setReferenceCounted(false)
            try { acquire(20_000L) } catch (_: Exception) {}
        }
        CoroutineScope(Dispatchers.IO).launch {
            try {
                if (act == DuyBoxSmartFeaturesEngine.ACTION_WAKE_TIMER_FIRE) {
                    DuyBoxSmartFeaturesEngine.executeScheduledWakeUp(appCtx)
                } else {
                    DuyBoxSmartFeaturesEngine.executeScheduledSleepShutdown(appCtx)
                }
            } finally {
                try { if (wl?.isHeld == true) wl.release() } catch (_: Exception) {}
                try { pending.finish() } catch (_: Exception) {}
            }
        }
    }
}
