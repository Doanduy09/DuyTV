package com.duytv.duybox.engine

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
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
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

/**
 * Cầu Nối Giọng Nói Chống Nhiễu Loa TV & Trả Lời Bằng Giọng Nói Tiếng Việt (v2.4.1):
 * - Mặc định BẬT Tự Nghe "Lâm ơi" (hoặc tên tùy chỉnh bất kỳ) ngay khi điều khiển TV qua Wi-Fi!
 * - Có bộ phát giọng nói tiếng Việt (TextToSpeech vi-VN) trả lời thật ra loa điện thoại:
 *   + Gọi "Lâm ơi" -> trả lời "Dạ, Lâm nghe ạ! Anh cần mở gì ạ?" và mở ngay cửa sổ 8.5 giây nhận lệnh trực tiếp.
 *   + Gọi "Lâm ơi mở VTV3" -> bắn lệnh sang TV & trả lời "Dạ, đã gửi mở VTV3 sang SHIELD ạ!".
 *   + Tự tạm ngưng micro trong lúc TTS đang nói để KHÔNG bao giờ tự nghe tiếng của chính mình!
 * - Nhận thức rõ vật lý âm học: khi điện thoại đặt sát loa TV (cắm HDMI), tự ưu tiên Mic Remote BT / USB Mic
 *   + Auto-Duck / Auto-Pause Passthrough Dolby/DTS.
 */
object VoiceAntiNoiseBridge {
    private const val TAG = "VoiceAntiNoiseBridge"
    private const val PREFS = "duybox_voice_prefs"
    private const val KEY_PASSTHROUGH_MODE = "hdmi_passthrough_audio"
    private const val KEY_WIFI_SOFA_VOICE_AUTO = "wifi_sofa_voice_auto"
    private const val KEY_WIFI_CONTINUOUS_LISTEN = "wifi_continuous_listen"
    private const val KEY_STANDBY_24X7_ARMED = "voice_standby_24x7_armed"

    enum class MicRouteType(val badge: String) {
        BLUETOOTH_VOICE_REMOTE("🎧 Mic Remote BT"),
        USB_AUDIO_MIC("🎙️ Mic USB Ngoài"),
        PHONE_INTERNAL_MIC("📱 Mic Điện Thoại")
    }

    enum class DuckPolicy {
        MEDIA_SESSION_PAUSE_PASSTHROUGH,
        AUDIO_FOCUS_DUCK_10PCT
    }

    data class CommandExecutionOutcome(
        val uiBanner: String,
        val spokenReply: String,
        val openFollowUpWindow: Boolean = false,
        val requestExitApp: Boolean = false
    )

    // [VERIFIED-GOLDEN: live-voice-overlay-state-and-remote-submix-speaker-bypass | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    sealed class VoiceLiveUiState {
        object Idle : VoiceLiveUiState()
        data class Listening(
            val wakeName: String,
            val targetTvName: String,
            val partialText: String = "",
            val isFollowUp: Boolean = false
        ) : VoiceLiveUiState()
        data class Processing(
            val heardText: String,
            val targetTvName: String
        ) : VoiceLiveUiState()
        data class Result(
            val heardText: String,
            val replyBanner: String,
            val isFollowUpGreeting: Boolean = false
        ) : VoiceLiveUiState()
    }

    private val _liveOverlayState = MutableStateFlow<VoiceLiveUiState>(VoiceLiveUiState.Idle)
    val liveOverlayState: StateFlow<VoiceLiveUiState> = _liveOverlayState.asStateFlow()
    private var overlayDismissRunnable: Runnable? = null

    fun publishOverlayListening(context: Context, partialText: String, isFollowUp: Boolean = false) {
        val appCtx = context.applicationContext
        mainHandler.post {
            overlayDismissRunnable?.let { mainHandler.removeCallbacks(it) }
            overlayDismissRunnable = null
            _liveOverlayState.value = VoiceLiveUiState.Listening(
                wakeName = DuyAiBrainEngine.getWakeName(appCtx),
                targetTvName = WirelessTvCastEngine.getActiveTargetName(appCtx),
                partialText = partialText.trim(),
                isFollowUp = isFollowUp
            )
        }
    }

    fun publishOverlayProcessing(context: Context, heardText: String) {
        val appCtx = context.applicationContext
        mainHandler.post {
            overlayDismissRunnable?.let { mainHandler.removeCallbacks(it) }
            overlayDismissRunnable = null
            _liveOverlayState.value = VoiceLiveUiState.Processing(
                heardText = heardText.trim(),
                targetTvName = WirelessTvCastEngine.getActiveTargetName(appCtx)
            )
        }
    }

    fun publishOverlayResult(
        heardText: String,
        replyBanner: String,
        isFollowUpGreeting: Boolean = false,
        autoDismissMs: Long = 2600L
    ) {
        mainHandler.post {
            overlayDismissRunnable?.let { mainHandler.removeCallbacks(it) }
            overlayDismissRunnable = null
            _liveOverlayState.value = VoiceLiveUiState.Result(
                heardText = heardText.trim(),
                replyBanner = replyBanner.trim(),
                isFollowUpGreeting = isFollowUpGreeting
            )
            if (!isFollowUpGreeting && autoDismissMs > 0L) {
                val dismissTask = Runnable { _liveOverlayState.value = VoiceLiveUiState.Idle }
                overlayDismissRunnable = dismissTask
                mainHandler.postDelayed(dismissTask, autoDismissMs)
            }
        }
    }

    fun dismissLiveOverlay() {
        mainHandler.post {
            overlayDismissRunnable?.let { mainHandler.removeCallbacks(it) }
            overlayDismissRunnable = null
            _liveOverlayState.value = VoiceLiveUiState.Idle
        }
    }

    internal fun shouldBypassRemoteSubmixForTts(
        outputDeviceTypes: List<Int>,
        ringerMode: Int,
        musicVolume: Int,
        alarmVolume: Int
    ): Boolean {
        if (ringerMode != AudioManager.RINGER_MODE_NORMAL || alarmVolume <= 0) return false
        return outputDeviceTypes.contains(AudioDeviceInfo.TYPE_REMOTE_SUBMIX) || musicVolume <= 0
    }

    fun triggerVoiceHapticTick(context: Context) {
        try {
            val appCtx = context.applicationContext
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (appCtx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appCtx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vib.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(32L, 85))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(30L)
            }
        } catch (_: Exception) {}
    }

    internal fun buildNaturalSpokenConfirmation(cleanCommand: String, targetName: String, ok: Boolean): String {
        if (!ok) return "Em chưa kết nối được $targetName, anh kiểm tra Tivi đã bật nguồn chưa nhé."
        val c = cleanCommand.trim()
        return "Dạ, đang $c trên $targetName ạ."
    }
    // [/VERIFIED-GOLDEN]

    @Volatile
    var onRequestExitApp: (() -> Unit)? = null

    @Volatile
    var onRequestOpenYouTubeTvHub: (() -> Unit)? = null

    @Volatile
    var onRequestOpenMovieCategory: ((DuyBoxMovieCatalogEngine.MovieCategory) -> Unit)? = null

    @Volatile
    var onRequestSwitchTabIndex: ((Int) -> Unit)? = null

    @Volatile
    var onReleaseMicForExternalAi: (() -> Unit)? = null

    @Volatile
    private var externalAiHoldUntilMs: Long = 0L

    fun isExternalAiHoldingMic(): Boolean = System.currentTimeMillis() < externalAiHoldUntilMs

    /**
     * Giải phóng tức thì Micro (`AudioRecord` / `SpeechRecognizer`) & dừng TTS của DuyBox
     * trước khi gọi Google Gemini Live nổi trên điện thoại để 0 bao giờ tranh chấp phần cứng âm thanh!
     */
    fun prepareForExternalPhoneAiHandoff() {
        externalAiHoldUntilMs = System.currentTimeMillis() + 3500L
        ttsSpeakingUntilMs = 0L
        try { ttsInstance?.stop() } catch (_: Exception) {}
        try { onReleaseMicForExternalAi?.invoke() } catch (_: Exception) {}
        dismissLiveOverlay()
    }

    fun clearExternalAiMicHold() {
        externalAiHoldUntilMs = 0L
    }

    // --- Vietnamese Text-To-Speech Speaker (trả lời bằng giọng nói thật ra loa điện thoại) ---
    @Volatile private var ttsInstance: TextToSpeech? = null
    @Volatile private var ttsReady: Boolean = false
    @Volatile private var ttsInitInProgress: Boolean = false
    @Volatile private var ttsSpeakingUntilMs: Long = 0L
    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    fun isTtsCurrentlyActive(): Boolean = System.currentTimeMillis() < ttsSpeakingUntilMs

    private fun configureTts(tts: TextToSpeech, engineLabel: String) {
        val vi = Locale.forLanguageTag("vi-VN")
        val res = tts.setLanguage(vi)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.language = Locale.getDefault()
        }
        try {
            val attrsBuilder = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                attrsBuilder.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            }
            tts.setAudioAttributes(attrsBuilder.build())
        } catch (_: Exception) {}
        tts.setSpeechRate(1.06f)
        ttsReady = true
        ttsInitInProgress = false
        Log.i(TAG, "TTS ready engine=$engineLabel viRes=$res")
    }

    private fun initFallbackTts(appCtx: Context) {
        try {
            var created: TextToSpeech? = null
            created = TextToSpeech(appCtx) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    created?.let { configureTts(it, "system-default") }
                } else {
                    ttsInitInProgress = false
                    Log.w(TAG, "Fallback TTS failed status=$status")
                }
            }
            ttsInstance = created
        } catch (e: Exception) {
            ttsInitInProgress = false
            Log.w(TAG, "Fallback TTS exception: ${e.message}")
        }
    }

    fun warmUpTts(context: Context) {
        if (ttsReady || ttsInitInProgress) return
        ttsInitInProgress = true
        val appCtx = context.applicationContext
        try {
            var created: TextToSpeech? = null
            created = TextToSpeech(appCtx, { status ->
                if (status == TextToSpeech.SUCCESS) {
                    created?.let { configureTts(it, "com.google.android.tts") }
                } else {
                    Log.w(TAG, "Google TTS init failed status=$status, falling back to default")
                    try { created?.shutdown() } catch (_: Exception) {}
                    initFallbackTts(appCtx)
                }
            }, "com.google.android.tts")
            ttsInstance = created
        } catch (_: Exception) {
            initFallbackTts(appCtx)
        }
    }

    fun speakVietnamese(context: Context, text: String, onComplete: () -> Unit = {}) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            onComplete()
            return
        }
        warmUpTts(context)
        val tts = ttsInstance
        val appCtx = context.applicationContext
        if (tts == null || !ttsReady) {
            // Nếu TTS vừa khởi tạo, chờ ngắn 400ms rồi thử phát 1 lần, không treo callback
            mainHandler.postDelayed({
                val readyTts = ttsInstance
                if (readyTts != null && ttsReady) {
                    speakNow(appCtx, readyTts, clean, onComplete)
                } else {
                    onComplete()
                }
            }, 450L)
            return
        }
        speakNow(appCtx, tts, clean, onComplete)
    }

    private fun resolveTtsStreamType(appCtx: Context, tts: TextToSpeech): Int {
        return try {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return AudioManager.STREAM_MUSIC
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type }
            val musicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val alarmVol = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val bypassSubmix = shouldBypassRemoteSubmixForTts(outputs, am.ringerMode, musicVol, alarmVol)
            val usage = if (bypassSubmix) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_ASSISTANT
            val attrsBuilder = AudioAttributes.Builder()
                .setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                attrsBuilder.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            }
            tts.setAudioAttributes(attrsBuilder.build())
            if (bypassSubmix) AudioManager.STREAM_ALARM else AudioManager.STREAM_MUSIC
        } catch (_: Exception) {
            AudioManager.STREAM_MUSIC
        }
    }

    internal fun sanitizeTextForTts(raw: String): String {
        return raw
            .replace(Regex("""[\uD83C-\uDBFF\uDC00-\uDFFF]+"""), " ")
            .replace(Regex("""[\u2600-\u27BF\u2300-\u23FF]+"""), " ")
            .replace(Regex("""[•|—]+"""), ", ")
            .replace(Regex("""\(\s*"""), "(")
            .replace(Regex("""\s*\)"""), ")")
            .replace(Regex("""\(\s*\)"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    internal fun computeTtsSafetyTimeoutMs(spokenText: String): Long =
        (spokenText.length * 95L + 3500L).coerceIn(6500L, 35_000L)

    private fun speakNow(appCtx: Context, tts: TextToSpeech, text: String, onComplete: () -> Unit) {
        val cleanSpoken = sanitizeTextForTts(text)
        if (cleanSpoken.isEmpty()) {
            onComplete()
            return
        }
        val uttId = "duybox_${UUID.randomUUID().toString().take(8)}"
        val completed = java.util.concurrent.atomic.AtomicBoolean(false)
        var safetyRunnable: Runnable? = null
        val finishOnce = {
            if (completed.compareAndSet(false, true)) {
                safetyRunnable?.let { mainHandler.removeCallbacks(it) }
                ttsSpeakingUntilMs = System.currentTimeMillis() + 360L
                // Nghỉ 240ms sau khi loa điện thoại dứt tiếng để triệt tiêu hoàn toàn âm vang phòng (0 bao giờ tự thu lại chữ cuối như 'còn 33'!)
                mainHandler.postDelayed(onComplete, 240L)
            }
        }
        try {
            val maxWaitMs = computeTtsSafetyTimeoutMs(cleanSpoken)
            ttsSpeakingUntilMs = System.currentTimeMillis() + maxWaitMs + 360L
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {}
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == uttId) finishOnce()
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == uttId) finishOnce()
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == uttId) finishOnce()
                }
            })
            val streamType = resolveTtsStreamType(appCtx, tts)
            val params = Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, streamType)
            }
            Log.i(TAG, "TTS speak (stream=$streamType, timeout=${maxWaitMs}ms): $cleanSpoken")
            tts.speak(cleanSpoken, TextToSpeech.QUEUE_FLUSH, params, uttId)
            val watchdog = Runnable { finishOnce() }
            safetyRunnable = watchdog
            mainHandler.postDelayed(watchdog, maxWaitMs)
        } catch (_: Exception) {
            finishOnce()
        }
    }

    fun isPassthroughAudioEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PASSTHROUGH_MODE, false)

    fun setPassthroughAudioEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PASSTHROUGH_MODE, enabled).apply()
    }

    fun isWifiSofaVoiceAutoEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIFI_SOFA_VOICE_AUTO, true)

    fun setWifiSofaVoiceAutoEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_WIFI_SOFA_VOICE_AUTO, enabled).apply()
    }

    // Mặc định BẬT tự nghe "Lâm ơi" khi điều khiển qua Wi-Fi để anh gọi tên là máy trả lời ngay!
    fun isContinuousWifiVoiceEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIFI_CONTINUOUS_LISTEN, true)

    fun setContinuousWifiVoiceEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_WIFI_CONTINUOUS_LISTEN, enabled).apply()
    }

    fun shouldAutoActivateSofaVoice(targetTvIp: String, autoEnabled: Boolean): Boolean {
        val clean = targetTvIp.trim()
        return autoEnabled && clean.isNotEmpty() && clean != WirelessTvCastEngine.LOCAL_HOST_IP
    }

    /**
     * Quyết định có chạy vòng tự nghe rảnh tay "<Tên> ơi" không:
     * - Khi máy cầm tay/đặt trên bàn (không cắm cáp HDMI sát loa TV): LUÔN nghe (dù đang chọn TV Wi-Fi hay chạy cục bộ).
     * - Khi máy đang cắm cáp HDMI sát loa TV: chỉ tự nghe nếu đang điều khiển TV Wi-Fi khác (tránh nhiễu loa TV sát cạnh).
     */
    fun shouldRunContinuousWakeLoop(
        targetTvIp: String,
        hasExternalHdmiTv: Boolean,
        continuousEnabled: Boolean
    ): Boolean {
        if (!continuousEnabled) return false
        if (!hasExternalHdmiTv) return true
        val clean = targetTvIp.trim()
        return clean.isNotEmpty() && clean != WirelessTvCastEngine.LOCAL_HOST_IP
    }

    fun selectBestMicRoute(availableInputDeviceTypes: List<Int>): MicRouteType {
        val hasBt = availableInputDeviceTypes.any { type ->
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        if (hasBt) return MicRouteType.BLUETOOTH_VOICE_REMOTE

        val hasUsb = availableInputDeviceTypes.any { type ->
            type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (hasUsb) return MicRouteType.USB_AUDIO_MIC

        return MicRouteType.PHONE_INTERNAL_MIC
    }

    fun resolveDuckPolicy(isPassthroughMode: Boolean): DuckPolicy {
        return if (isPassthroughMode) {
            DuckPolicy.MEDIA_SESSION_PAUSE_PASSTHROUGH
        } else {
            DuckPolicy.AUDIO_FOCUS_DUCK_10PCT
        }
    }

    fun evaluateAcousticRiskHint(route: MicRouteType, hasExternalTv: Boolean): String {
        return when (route) {
            MicRouteType.BLUETOOTH_VOICE_REMOTE ->
                "🎧 Đang dùng Mic Remote Bluetooth (sát miệng) — chống nhiễu loa TV 100%!"
            MicRouteType.USB_AUDIO_MIC ->
                "🎙️ Đang dùng Mic USB ngoài — đặt gần sofa để bắt giọng chuẩn nhất."
            MicRouteType.PHONE_INTERNAL_MIC ->
                if (hasExternalTv) {
                    "⚠️ Mic máy gần loa TV dễ nhiễu — ưu tiên Remote Bluetooth hoặc Loa AI bàn trà (:8888)."
                } else {
                    "📱 Mic điện thoại sẵn sàng (gọi \"Lâm ơi\" để nói lệnh)."
                }
        }
    }

    fun detectActiveMicRoute(context: Context): MicRouteType {
        return try {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return MicRouteType.PHONE_INTERNAL_MIC
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS).map { it.type }
            selectBestMicRoute(inputs)
        } catch (_: Exception) {
            MicRouteType.PHONE_INTERNAL_MIC
        }
    }

    class VoiceSessionGuard(private val context: Context) {
        private val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        private var focusRequest: AudioFocusRequest? = null
        private var pausedDuyTv = false
        private var btScoStarted = false

        fun acquire(scope: CoroutineScope) {
            val passthrough = isPassthroughAudioEnabled(context)
            val policy = resolveDuckPolicy(passthrough)

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && am != null) {
                    val gain = if (policy == DuckPolicy.MEDIA_SESSION_PAUSE_PASSTHROUGH) {
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                    } else {
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    }
                    val req = AudioFocusRequest.Builder(gain)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .build()
                    focusRequest = req
                    am.requestAudioFocus(req)
                }
            } catch (_: Exception) {}

            if (policy == DuckPolicy.MEDIA_SESSION_PAUSE_PASSTHROUGH) {
                pausedDuyTv = true
                scope.launch(Dispatchers.IO) {
                    CecAndTvControlBridge.sendCommandToLocalDuyTv(context, "tạm dừng")
                }
            }

            try {
                if (am != null && detectActiveMicRoute(context) == MicRouteType.BLUETOOTH_VOICE_REMOTE) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val btDev = am.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                        }
                        if (btDev != null) {
                            btScoStarted = am.setCommunicationDevice(btDev)
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        am.startBluetoothSco()
                        btScoStarted = true
                    }
                }
            } catch (_: Exception) {}
        }

        fun release(scope: CoroutineScope) {
            try {
                if (btScoStarted && am != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        am.clearCommunicationDevice()
                    } else {
                        @Suppress("DEPRECATION")
                        am.stopBluetoothSco()
                    }
                }
            } catch (_: Exception) {}
            btScoStarted = false

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && am != null) {
                    focusRequest?.let { am.abandonAudioFocusRequest(it) }
                }
            } catch (_: Exception) {}
            focusRequest = null

            if (pausedDuyTv) {
                pausedDuyTv = false
                scope.launch(Dispatchers.IO) {
                    CecAndTvControlBridge.sendCommandToLocalDuyTv(context, "tiếp tục")
                }
            }
        }
    }

    fun isSpeechRecognitionSupported(context: Context): Boolean =
        runCatching { SpeechRecognizer.isRecognitionAvailable(context.applicationContext) }.getOrDefault(false)

    /**
     * Phiên nghe lệnh giọng nói tiếng Việt 1 chạm (có trả lời TTS & chống nhiễu).
     */
    fun startVietnameseVoiceCapture(
        context: Context,
        scope: CoroutineScope,
        acquireAudioGuard: Boolean = true,
        onStatus: (String) -> Unit,
        onPartial: (String) -> Unit = {},
        onTranscript: (String) -> Unit,
        onErrorCode: (Int) -> Unit = {}
    ): () -> Unit {
        warmUpTts(context)
        if (!isSpeechRecognitionSupported(context)) {
            onStatus("ℹ️ Thiết bị chưa cài Dịch vụ Giọng nói Google — hãy dùng điều khiển chạm hoặc bàn phím.")
            onErrorCode(-1)
            return {}
        }

        val route = detectActiveMicRoute(context)
        SilentWakeEarEngine.acquireSilentEarconGate(context)
        val guard = if (acquireAudioGuard) VoiceSessionGuard(context) else null
        guard?.acquire(scope)
        if (acquireAudioGuard) {
            triggerVoiceHapticTick(context)
            publishOverlayListening(context, "", isFollowUp = true)
            onStatus("🎙️ Đang nghe (${route.badge}) — hãy nói lệnh...")
        }

        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        val isCommitted = java.util.concurrent.atomic.AtomicBoolean(false)
        var latestPartial = ""
        var earlyCommitRunnable: Runnable? = null
        var finished = false
        val cleanup = {
            if (!finished) {
                finished = true
                earlyCommitRunnable?.let { mainHandler.removeCallbacks(it) }
                guard?.release(scope)
                try { recognizer.destroy() } catch (_: Exception) {}
                SilentWakeEarEngine.releaseSilentEarconGate(context)
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                if (acquireAudioGuard && !isCommitted.get()) onStatus("🧠 Đang phân tích lệnh...")
            }
            override fun onError(error: Int) {
                if (!isCommitted.compareAndSet(false, true)) return
                Log.d(TAG, "SpeechRecognizer onError=$error")
                cleanup()
                if (latestPartial.isNotBlank()) {
                    onTranscript(latestPartial)
                    return
                }
                if (acquireAudioGuard) {
                    publishOverlayResult("", "⚠️ Không nghe rõ lệnh — thử nói lại gần mic hơn.", autoDismissMs = 2000L)
                    onStatus("⚠️ Không nghe rõ lệnh (mã $error) — thử nói lại gần mic hơn.")
                }
                onErrorCode(error)
            }
            override fun onResults(results: Bundle?) {
                if (!isCommitted.compareAndSet(false, true)) return
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim().ifBlank { latestPartial }
                cleanup()
                if (spoken.isNotEmpty()) {
                    publishOverlayProcessing(context, spoken)
                    onTranscript(spoken)
                } else {
                    dismissLiveOverlay()
                    onErrorCode(SpeechRecognizer.ERROR_NO_MATCH)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (isCommitted.get()) return
                val part = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                if (part.isNotEmpty() && part != latestPartial) {
                    latestPartial = part
                    publishOverlayListening(context, part, isFollowUp = true)
                    onPartial(part)
                    earlyCommitRunnable?.let { mainHandler.removeCallbacks(it) }
                    val wakeName = DuyAiBrainEngine.getWakeName(context)
                    val commitMs = DuyAiBrainEngine.evaluateVoicePartialCommitMs(
                        partialText = part,
                        customWakeName = wakeName,
                        inFollowUpWindow = true
                    ).takeIf { it > 0L } ?: 750L
                    val task = Runnable {
                        if (isCommitted.compareAndSet(false, true)) {
                            try { recognizer.cancel() } catch (_: Exception) {}
                            cleanup()
                            publishOverlayProcessing(context, part)
                            onTranscript(part)
                        }
                    }
                    earlyCommitRunnable = task
                    mainHandler.postDelayed(task, commitMs)
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1300)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3200)
        }
        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            Log.w(TAG, "startListening failed: ${e.message}")
            cleanup()
            onErrorCode(SpeechRecognizer.ERROR_CLIENT)
        }

        return {
            try { recognizer.cancel() } catch (_: Exception) {}
            cleanup()
        }
    }

    internal data class VoiceConnectAndWakeTvSpec(
        val targetRoomToken: String,
        val followUpCommand: String = "",
        val requireExactRoomName: Boolean = false
    )

    /**
     * Phân tích khẩu lệnh "Lâm ơi mở tivi + <Tên Tivi>" / "bật tivi <Tên>" / "kết nối (với) tivi <Tên>" / "chuyển sang tivi <Tên>"
     * (hỗ trợ kèm luôn câu lệnh nối tiếp như "Lâm ơi mở tivi Phòng Khách xem VTV1" hoặc "mở tivi Phòng Ngủ rồi phát phim chiếu rạp"):
     * Tự động ĐÁNH THỨC + KẾT NỐI & KHÓA PHIÊN (`setActiveTarget`) sang đúng Tivi anh ra lệnh!
     */
    internal fun parseVoiceConnectOrWakeTvSpec(rawCommandNoWake: String): VoiceConnectAndWakeTvSpec? {
        val clean = rawCommandNoWake.trim()
            .replace(Regex("""^(?:em\s+hãy\s+|hãy\s+|giúp\s+anh\s+|làm\s+ơn\s+)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:cho\s+anh|giúp\s+anh|nhé|nha|ạ)$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (clean.isEmpty()) return null

        val chainSplitRx = Regex(
            """^(.+?)(?:\s+(?:rồi|và|để)\s+|\s+)(?=(?:xem|mở|bật|phát|chiếu|vào|nghe|chuyển\s+kênh|tìm)\b)(.+)$""",
            RegexOption.IGNORE_CASE
        )

        fun splitRoomAndFollowUp(tailRaw: String, requireExact: Boolean): VoiceConnectAndWakeTvSpec? {
            val t = tailRaw.trim().trim('"', '\'')
            if (t.isEmpty()) return null
            val cm = chainSplitRx.find(t)
            val roomTok = (cm?.groupValues?.getOrNull(1) ?: t).trim()
            val follow = cm?.groupValues?.getOrNull(2)?.trim().orEmpty()
                .replace(Regex("""\s+(?:cho\s+anh|giúp\s+anh|nhé|nha|ạ)$""", RegexOption.IGNORE_CASE), "")
                .trim()
            val foldedRoom = DuyAiBrainEngine.foldVietnamese(roomTok)
            if (foldedRoom.isEmpty() || foldedRoom in setOf("nay", "dang chon", "youtube", "duytv", "kho phim")) return null
            return VoiceConnectAndWakeTvSpec(
                targetRoomToken = roomTok,
                followUpCommand = follow,
                requireExactRoomName = requireExact
            )
        }

        // 1. "kết nối (với/tới/vào) (tivi) <Tên Tivi>" / "chuyển (kết nối) sang/qua (tivi) <Tên Tivi>"
        val explicitConnectRx = Regex(
            """^(?:kết\s+nối(?:\s+với|\s+tới|\s+vào)?|(?:chuyển|đổi)\s+(?:kết\s+nối\s+)?(?:sang|qua|tới|vào))\s+(?:tivi\s+|tv\s+|box\s+|màn\s+hình\s+)?(.+)$""",
            RegexOption.IGNORE_CASE
        )
        explicitConnectRx.find(clean)?.let { m ->
            return splitRoomAndFollowUp(m.groupValues[1], requireExact = false)
        }

        // 2. "mở tivi <Tên Tivi>" / "bật tivi <Tên Tivi>" / "đánh thức (tivi) <Tên Tivi>"
        val wakeTvWithKeywordRx = Regex(
            """^(?:mở|bật|đánh\s+thức)\s+(?:tivi|tv|box)\s+(.+)$""",
            RegexOption.IGNORE_CASE
        )
        wakeTvWithKeywordRx.find(clean)?.let { m ->
            val tail = m.groupValues[1].trim()
            // Tránh nuốt nhầm "bật tivi đi ngủ" (cảnh thông minh hẹn giờ) hoặc "mở tivi lên" (không chỉ định tên Tivi)
            val foldedTail = DuyAiBrainEngine.foldVietnamese(tail)
            if (foldedTail in setOf("len", "ngay", "di ngu", "4k")) return null
            return splitRoomAndFollowUp(tail, requireExact = false)
        }

        // 3. "bật <Tên Phòng Đã Đặt>" (vd: "bật Phòng Khách", "mở Phòng Ngủ")
        val wakeNamedRoomRx = Regex("""^(?:mở|bật|đánh\s+thức)\s+(phòng\s+.+)$""", RegexOption.IGNORE_CASE)
        wakeNamedRoomRx.find(clean)?.let { m ->
            return splitRoomAndFollowUp(m.groupValues[1], requireExact = true)
        }

        return null
    }

    /**
     * Phân tích câu lệnh đặt/đổi tên Tivi bằng giọng nói và lưu vĩnh viễn:
     * Ví dụ: "đặt tên Tivi Sharp là Phòng Khách", "đổi tên Shield thành Phòng Ngủ", "lưu tivi 3 tên là Phòng Ăn".
     */
    internal fun parseVoiceRenameTvRoomSpec(rawCommandNoWake: String): Pair<String, String>? {
        val clean = rawCommandNoWake.trim()
            .replace(Regex("""^(?:em\s+hãy\s+|hãy\s+|giúp\s+anh\s+)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:cho\s+anh|giúp\s+anh|nhé|ạ)$""", RegexOption.IGNORE_CASE), "")
            .trim()
        val rx = Regex(
            """^(?:đặt\s+tên|đổi\s+tên|lưu\s+tên|gọi\s+tên|lưu)\s+(?:cho\s+)?(.+?)\s+(?:là|thành|tên\s+là)\s+(.+)$""",
            RegexOption.IGNORE_CASE
        )
        val m = rx.find(clean) ?: return null
        val oldTargetToken = m.groupValues[1].trim().trim('"', '\'')
        val newAlias = m.groupValues[2].trim().trim('"', '\'')
        if (oldTargetToken.isEmpty() || newAlias.length < 2) return null
        // Không nuốt nhầm lệnh "đổi tên trợ lý thành ..." của DuyAiBrainEngine
        val foldedOld = DuyAiBrainEngine.foldVietnamese(oldTargetToken)
        if (foldedOld in setOf("em", "tro ly", "ai", "ban")) return null
        return oldTargetToken to newAlias
    }

    private val MULTI_ROOM_VERB_LOOKAHEAD =
        """(?:mở|bật|tắt|chuyển|xem|chiếu|phát|tăng|giảm|dừng|tạm\s+dừng|tua|về|vào|cho\s+(?:tivi|tv|phòng))"""

    /**
     * Tách an toàn câu lệnh giọng nói KÉP điều khiển nhiều Tivi cùng lúc (ví dụ:
     * "Lâm ơi mở VTV1 trên Phòng Khách và mở phim hành động trên Phòng Ngủ"),
     * bảo toàn 100% tên phim có chữ "và" (như "Đất Và Người", "Tom Và Jerry")!
     */
    internal fun splitCompoundMultiRoomVoiceCommands(context: Context, rawText: String): List<String> {
        val wakeName = DuyAiBrainEngine.getWakeName(context)
        val body = DuyAiBrainEngine.stripWakeWord(rawText.trim(), wakeName).trim()
        if (body.length < 14) return listOf(rawText)
        val splitRx = Regex(
            """(?iu)\s+(?:và|rồi|còn|đồng\s+thời|,)\s+(?=$MULTI_ROOM_VERB_LOOKAHEAD\b)"""
        )
        val parts = splitRx.split(body).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return listOf(rawText)
        // Chỉ tách đa phòng khi có ít nhất 2 vế chỉ định rõ Tivi/Phòng (chống tách nhầm tên phim!)
        val explicitRoomHits = parts.count { clause ->
            val (stripped, ip, _) = resolveMultiRoomVoiceTarget(context, clause)
            stripped != clause || BluetoothRemoteEngine.findTvRoomBySpokenName(context, clause) != null && ip.isNotEmpty()
        }
        return if (explicitRoomHits >= 2) parts else listOf(rawText)
    }

    /**
     * Tách tên Tivi/Phòng đích (hỗ trợ cả tên tùy chỉnh người dùng đặt như "Phòng Khách", "Phòng Ngủ", "Phòng Ăn",
     * lẫn tên phần cứng "Tivi Sharp", "Shield", "Tivi 1..6") ở cuối câu, đầu câu hoặc trong lệnh "bật/tắt tivi <Phòng>".
     */
    internal fun resolveMultiRoomVoiceTarget(context: Context, rawText: String): Triple<String, String, String> {
        val defaultIp = WirelessTvCastEngine.getActiveTargetIp(context)
        val defaultName = WirelessTvCastEngine.getActiveTargetName(context)
        val wakeName = DuyAiBrainEngine.getWakeName(context)
        val trimmed = rawText.trim()

        // 1. Hậu tố "... trên / ở / lên / cho / sang / vào / tại <Tên Phòng hoặc Tivi>"
        val tailRegex = Regex(
            """\s+(?:trên|ở|lên|cho|sang|vào|tại)\s+([^,.!?]{2,32}?)(?:\s+(?:cho\s+anh|nhé|ạ))?$""",
            RegexOption.IGNORE_CASE
        )
        tailRegex.find(trimmed)?.let { m ->
            val candidate = m.groupValues[1].trim()
            val room = BluetoothRemoteEngine.findTvRoomBySpokenName(context, candidate)
            if (room != null) {
                val stripped = trimmed.removeRange(m.range).trim()
                return Triple(stripped.ifBlank { trimmed }, room.tvIp, room.tvName)
            }
        }

        // 2. Mẫu "bật / mở / đánh thức / tắt (tivi / màn hình) <Tên Phòng>" (vd: "Lâm ơi bật tivi Phòng Khách", "tắt Phòng Ngủ")
        val noWake = DuyAiBrainEngine.stripWakeWord(trimmed, wakeName).trim()
            .replace(Regex("""^(?:em\s+hãy\s+|hãy\s+)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+(?:cho\s+anh|nhé|ạ)$""", RegexOption.IGNORE_CASE), "")
            .trim()
        val powerRoomRx = Regex("""^(bật|mở|đánh\s+thức|tắt)\s+(?:tivi\s+|tv\s+|màn\s+hình\s+)?(.+)$""", RegexOption.IGNORE_CASE)
        powerRoomRx.find(noWake)?.let { pm ->
            val verbFold = DuyAiBrainEngine.foldVietnamese(pm.groupValues[1])
            val roomCandidate = pm.groupValues[2].trim()
            // Chỉ coi là lệnh bật/tắt nguồn Tivi nếu phần sau khớp ĐÚNG tên Phòng/Tivi (không phải "mở VTV1" hay "mở YouTube")
            val foldedCand = DuyAiBrainEngine.foldVietnamese(roomCandidate).replace(Regex("""^(?:tivi|tv)\s+"""), "").trim()
            val exactRoom = BluetoothRemoteEngine.findTvRoomBySpokenName(context, roomCandidate)?.takeIf { r ->
                val fr = DuyAiBrainEngine.foldVietnamese(r.tvName).replace(Regex("""^(?:tivi|tv)\s+"""), "").trim()
                foldedCand == fr || foldedCand in setOf("sharp", "aquos", "shield", "shield tv", "1", "2", "3", "4", "so 1", "so 2", "so 3", "so 4")
            }
            if (exactRoom != null) {
                val normalizedCmd = if (verbFold == "tat") "$wakeName ơi tắt tivi" else "$wakeName ơi bật tivi"
                return Triple(normalizedCmd, exactRoom.tvIp, exactRoom.tvName)
            }
        }

        // 3. Tiền tố "cho <Tên Phòng> mở..." (vd: "cho Phòng Ngủ mở phim chiếu rạp")
        val prefixRx = Regex("""^(?:cho\s+)?([^,.!?]{2,28}?)\s+((?:mở|bật|tắt|chuyển|xem|chiếu|phát)\s+.+)$""", RegexOption.IGNORE_CASE)
        prefixRx.find(noWake)?.let { pr ->
            val room = BluetoothRemoteEngine.findTvRoomBySpokenName(context, pr.groupValues[1].trim())
            if (room != null) {
                return Triple("$wakeName ơi ${pr.groupValues[2].trim()}", room.tvIp, room.tvName)
            }
        }

        return Triple(rawText, defaultIp, defaultName)
    }

    /**
     * Trợ lý AI Ngữ cảnh nội bộ cho gợi ý thể loại/tâm trạng bằng giọng nói tự nhiên mà không cần API key
     * (vd: "mở gì vui cho thiếu nhi", "mở phim hành động gay cấn", "mở phim tình cảm Hàn Quốc").
     */
    private suspend fun tryExecuteSemanticAiContentAdvisor(
        context: Context,
        strippedText: String,
        targetIp: String,
        targetName: String
    ): CommandExecutionOutcome? {
        val f = DuyAiBrainEngine.foldVietnamese(strippedText)
        if ((f.contains("bong da") || f.contains("da banh") || f.contains("tran dau")) &&
            (f.contains("truc tiep") || f.contains("dang da") || f.contains("mo ") || f.contains("chieu ") || f.contains("xem "))
        ) {
            val hub = DuyTvLiveSyncEngine.fetchLiveHub(context)
            val best = hub.liveMatches.firstOrNull { it.isLive } ?: hub.liveMatches.firstOrNull()
            if (best != null) {
                val (_, castMsg) = DuyTvLiveSyncEngine.castFootballMatchWithFailover(
                    context = context,
                    match = best,
                    explicitTargetIp = targetIp,
                    explicitTargetName = targetName
                )
                return CommandExecutionOutcome(
                    uiBanner = "⚽ ${best.homeTeam} vs ${best.awayTeam} → $castMsg",
                    spokenReply = "Dạ, đang chiếu trực tiếp trận ${best.homeTeam} gặp ${best.awayTeam} lên $targetName cho anh ạ."
                )
            }
        }
        val kidHit = f.contains("thieu nhi") || f.contains("cho be") || f.contains("tre em")
        if (kidHit && (f.contains("mo ") || f.contains("chieu ") || f.contains("co gi") || f.contains("xem"))) {
            val (_, msg) = DuyBoxTvPresentationEngine.navigateHeadlessToMoviesAndProject(
                context, DuyBoxMovieCatalogEngine.MovieCategory.ANIME, explicitTargetIp = targetIp
            )
            return CommandExecutionOutcome(
                uiBanner = msg,
                spokenReply = "Dạ, em đã chọn Kho Hoạt Hình Thiếu Nhi và chiếu lên $targetName cho bé xem ạ."
            )
        }
        val genreKeyword = when {
            f.contains("phim hanh dong") -> "hành động"
            f.contains("phim kinh di") || f.contains("phim ma") -> "kinh dị"
            f.contains("phim tinh cam") || f.contains("phim ngon tinh") -> "tình cảm"
            f.contains("phim han quoc") -> "Hàn Quốc"
            f.contains("phim co trang") || f.contains("phim kiem hiep") -> "cổ trang"
            f.contains("phim hai") -> "hài"
            else -> null
        }
        if (genreKeyword != null && (f.contains("mo ") || f.contains("chieu ") || f.contains("xem ") || f.contains("phat "))) {
            val hits = DuyBoxMovieCatalogEngine.searchMovies(genreKeyword)
            for (mv in hits.take(3)) {
                val detail = DuyBoxMovieCatalogEngine.fetchMovieDetail(mv.slug, mv.source) ?: continue
                val (srvName, ep) = detail.firstPlayableEpisode() ?: continue
                val srvEps = detail.servers.firstOrNull { it.serverName == srvName }?.episodes.orEmpty()
                if (detail.summary.isSeries || srvEps.size > 1) {
                    DuyBoxSmartFeaturesEngine.registerSeriesEpisodePlayback(detail.summary.title, srvEps, 0, targetIp)
                }
                val (_, castMsg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                    context = context,
                    mediaUrl = ep.m3u8Url,
                    title = "🎬 ${detail.summary.title}",
                    usePhoneProxy = true,
                    isLiveStreamHint = false,
                    explicitTargetIp = targetIp,
                    explicitTargetName = targetName
                )
                return CommandExecutionOutcome(
                    uiBanner = "🧠 AI chọn phim $genreKeyword: ${detail.summary.title} → $castMsg",
                    spokenReply = "Dạ, AI đã chọn bộ phim $genreKeyword ${detail.summary.title} và phát ngay lên $targetName cho anh ạ."
                )
            }
        }
        // Tư vấn gợi ý phim thông minh 0ms không cần API Key ("tối nay có phim gì hay", "gợi ý phim hay", "cuối tuần xem phim gì")
        if ((f.contains("phim gi hay") || f.contains("co phim gi") || f.contains("goi y phim") || f.contains("nen xem phim gi")) &&
            !f.contains("gemini")
        ) {
            val movies = DuyBoxMovieCatalogEngine.fetchMoviesByCategory(DuyBoxMovieCatalogEngine.MovieCategory.THEATER)
                .ifEmpty { DuyBoxMovieCatalogEngine.fetchMoviesByCategory(DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW) }
            if (movies.isNotEmpty()) {
                if (targetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                    DuyBoxTvPresentationEngine.navigateHeadlessToMoviesAndProject(
                        context, DuyBoxMovieCatalogEngine.MovieCategory.THEATER, explicitTargetIp = targetIp
                    )
                }
                val top3 = movies.take(3).joinToString(", ") { it.title }
                val firstTitle = movies.first().title
                return CommandExecutionOutcome(
                    uiBanner = "🎬 AI gợi ý phim hot tối nay trên $targetName: $top3",
                    spokenReply = "Dạ, tối nay có các phim rất hay là: $top3. Em đã chiếu poster lên $targetName, anh thích xem $firstTitle hay phim nào cứ đọc tên nhé.",
                    openFollowUpWindow = true
                )
            }
        }
        // Mở nhạc thư giãn / Bolero / Trữ tình / Karaoke tức thì
        val musicTopic = when {
            f.contains("nhac thu gian") || f.contains("nhac khong loi") || f.contains("nhac ngu ngon") -> "nhạc không lời thư giãn nhẹ nhàng"
            f.contains("nhac bolero") || f.contains("nhac tru tinh") || f.contains("nhac vang") -> "liên khúc nhạc vàng bolero trữ tình hay nhất"
            f.contains("hat karaoke") || f.contains("mo karaoke") -> "karaoke nhạc trữ tình tông nam dễ hát"
            else -> null
        }
        if (musicTopic != null && targetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
            val topVid = YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(musicTopic).firstOrNull()
            if (topVid != null) {
                val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                    context = context,
                    mediaUrl = topVid.watchUrl,
                    title = topVid.title,
                    usePhoneProxy = false,
                    explicitTargetIp = targetIp,
                    explicitTargetName = targetName
                )
                return CommandExecutionOutcome(
                    uiBanner = "🎵 AI Âm nhạc: ${topVid.title} → $msg",
                    spokenReply = "Dạ, em đang phát ${topVid.title} lên $targetName cho anh thưởng thức ạ."
                )
            }
        }
        // Chẩn đoán Pin / Nhiệt độ / Trạng thái TV Box bằng giọng nói 0ms
        if (f.contains("kiem tra pin") || f.contains("luong pin") || f.contains("bao nhieu phan tram pin") ||
            f.contains("tinh trang tivi box") || f.contains("nhiet do may")
        ) {
            val tel = DuyBoxHardwareCore.readTelemetry(context)
            val bm = context.applicationContext.getSystemService(Context.BATTERY_SERVICE) as? android.os.BatteryManager
            val batteryPct = (bm?.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 80).coerceIn(0, 100)
            val plugged = isDeviceChargingOrPlugged(context) || !tel.hasBattery
            val rooms = BluetoothRemoteEngine.lockedRoomsFlow.value
            val roomText = if (rooms.isEmpty()) targetName else rooms.joinToString(" và ") { it.tvName }
            val powerMode = if (plugged) "đang cấp nguồn ngoài bảo vệ pin" else "đang chạy pin"
            val spoken = "Dạ, Tivi Box điện thoại đang có $batteryPct phần trăm pin, $powerMode, nhiệt độ mát %.1f độ C, đang liên kết $roomText ạ."
                .format(Locale.US, tel.tempC)
            return CommandExecutionOutcome(
                uiBanner = "🔋 Pin $batteryPct% (${tel.voltageMv}mV · ${"%.1f".format(Locale.US, tel.tempC)}°C) · $roomText",
                spokenReply = spoken
            )
        }
        return null
    }

    /**
     * Thực thi câu lệnh tiếng Việt & trả về cả text hiển thị lẫn câu trả lời TTS ra loa.
     */
    suspend fun executeNaturalCommandDetailed(
        context: Context,
        rawText: String,
        requireWakeWord: Boolean = false
    ): CommandExecutionOutcome {
        val wakeName = DuyAiBrainEngine.getWakeName(context)
        if (requireWakeWord && !DuyAiBrainEngine.isDirectTvVoiceIntent(rawText, wakeName)) {
            val checkStripped = DuyAiBrainEngine.stripWakeWord(rawText, wakeName).trim()
            if (checkStripped == rawText.trim()) {
                return CommandExecutionOutcome(
                    uiBanner = "🟢 Đang tự nghe \"$wakeName ơi\" (vừa nghe nền: \"$rawText\")",
                    spokenReply = ""
                )
            }
        }

        // 0. Kiểm tra câu lệnh Đặt Tên / Lưu Tên Tivi bằng giọng nói ("Lâm ơi đặt tên Tivi Sharp là Phòng Khách")
        val rawNoWakeForRename = DuyAiBrainEngine.stripWakeWord(rawText, wakeName).trim()
        parseVoiceRenameTvRoomSpec(rawNoWakeForRename)?.let { (oldToken, newAlias) ->
            val foldedOld = DuyAiBrainEngine.foldVietnamese(oldToken)
            val resolvedIp = when {
                foldedOld in setOf("tivi nay", "tv nay", "man hinh nay", "tivi dang chon") ->
                    WirelessTvCastEngine.getActiveTargetIp(context)
                else -> BluetoothRemoteEngine.findTvRoomBySpokenName(context, oldToken)?.tvIp
            }
            if (!resolvedIp.isNullOrBlank() && resolvedIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                val savedAlias = BluetoothRemoteEngine.setCustomTvAlias(context, resolvedIp, newAlias)
                if (DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(resolvedIp)) {
                    DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(
                        context, silentIfBusy = true, explicitTargetIp = resolvedIp
                    )
                }
                val reply = "Dạ, em đã lưu tên Tivi $resolvedIp thành $savedAlias rồi ạ! Từ giờ anh cứ gọi bật $savedAlias hoặc mở phim trên $savedAlias nhé."
                return CommandExecutionOutcome(
                    uiBanner = "🏷️ Đã lưu tên Tivi ($resolvedIp) ➔ \"$savedAlias\"!",
                    spokenReply = reply
                )
            }
        }

        // 0.25. Khẩu lệnh "Lâm ơi mở tivi + <Tên Tivi>" / "kết nối tivi <Tên>" (kể cả khi đang ngắt kết nối & tắt màn hình!):
        // Tự động KẾT NỐI + KHÓA PHIÊN (`setActiveTarget`) sang Tivi đó, ĐÁNH THỨC Tivi và chạy luôn lệnh nối tiếp nếu có!
        parseVoiceConnectOrWakeTvSpec(rawNoWakeForRename)?.let { spec ->
            val matchedRoom = BluetoothRemoteEngine.findTvRoomBySpokenName(context, spec.targetRoomToken)
            if (matchedRoom != null && matchedRoom.tvIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                val roomFold = DuyAiBrainEngine.foldVietnamese(matchedRoom.tvName).replace(Regex("""^(?:tivi|tv)\s+"""), "").trim()
                val candFold = DuyAiBrainEngine.foldVietnamese(spec.targetRoomToken).replace(Regex("""^(?:tivi|tv)\s+"""), "").trim()
                val validMatch = !spec.requireExactRoomName || roomFold == candFold || roomFold.contains(candFold)
                if (validMatch) {
                    WirelessTvCastEngine.setActiveTarget(
                        context = context,
                        ip = matchedRoom.tvIp,
                        name = matchedRoom.tvName,
                        lockCurrentSession = true
                    )
                    val wakeMsg = CecAndTvControlBridge.powerTv(
                        context = context,
                        turnOn = true,
                        explicitTargetIp = matchedRoom.tvIp,
                        explicitTargetName = matchedRoom.tvName
                    )
                    noteTvOnlineObservation(true)
                    if (spec.followUpCommand.isNotBlank()) {
                        delay(900L)
                        val subOut = executeNaturalCommandDetailed(
                            context = context,
                            rawText = "$wakeName ơi ${spec.followUpCommand}",
                            requireWakeWord = false
                        )
                        val cleanSubReply = subOut.spokenReply
                            .replaceFirst(Regex("""^(?:Dạ,\s*)?(?:em\s+)?""", RegexOption.IGNORE_CASE), "")
                            .trim()
                        return CommandExecutionOutcome(
                            uiBanner = "🟢 Đã kết nối ${matchedRoom.tvName} (${matchedRoom.tvIp}) → ${subOut.uiBanner}",
                            spokenReply = if (cleanSubReply.isNotEmpty()) {
                                "Dạ, em đã kết nối ${matchedRoom.tvName} và $cleanSubReply"
                            } else {
                                "Dạ, em đã mở và kết nối ${matchedRoom.tvName} cho anh rồi ạ."
                            }
                        )
                    }
                    return CommandExecutionOutcome(
                        uiBanner = "🟢 Đã kết nối & mở ${matchedRoom.tvName} (${matchedRoom.tvIp})! $wakeMsg",
                        spokenReply = "Dạ, em đã mở và kết nối ${matchedRoom.tvName} cho anh rồi ạ."
                    )
                }
            }
        }

        // 0.5. Câu lệnh KÉP Đa Phòng ("Lâm ơi mở VTV1 trên Phòng Khách và mở phim hành động trên Phòng Ngủ")
        val multiRoomClauses = splitCompoundMultiRoomVoiceCommands(context, rawText)
        if (multiRoomClauses.size >= 2) {
            val outcomes: List<CommandExecutionOutcome> = coroutineScope {
                multiRoomClauses.map { clause ->
                    async {
                        executeNaturalCommandDetailed(context, "$wakeName ơi $clause", requireWakeWord = false)
                    }
                }.awaitAll()
            }
            return CommandExecutionOutcome(
                uiBanner = "⚡ Đa Tivi Song Song: " + outcomes.joinToString(" || ") { o -> o.uiBanner },
                spokenReply = outcomes.mapNotNull { o -> o.spokenReply.takeIf { s -> s.isNotBlank() } }.joinToString(" ")
            )
        }

        val (effectiveRawText, targetIp, targetName) = resolveMultiRoomVoiceTarget(context, rawText)
        if (requireWakeWord && !DuyAiBrainEngine.isDirectTvVoiceIntent(effectiveRawText, wakeName) &&
            DuyAiBrainEngine.stripWakeWord(rawText, wakeName).trim() == rawText.trim()
        ) {
            return CommandExecutionOutcome(
                uiBanner = "🟢 Đang tự nghe \"$wakeName ơi\" (vừa nghe nền: \"$rawText\")",
                spokenReply = ""
            )
        }
        // Nếu đang trực 24/24 khi tắt máy mà Anh Duy gọi "Lâm ơi mở VTV3" / "Lâm ơi bật tivi", tự khóa lại phiên kết nối Tivi đã lưu!
        if (targetIp != WirelessTvCastEngine.LOCAL_HOST_IP &&
            !WirelessTvCastEngine.isSessionLocked() &&
            !isAssistantGreetingOnlySafe(effectiveRawText, wakeName)
        ) {
            WirelessTvCastEngine.lockSession()
        }

        // Nhánh thực thi siêu tốc các tính năng thông minh thế hệ mới (Hẹn giờ bật/tắt · Kho phim · Nghe tai nghe đêm · Cảnh 1 chạm · Kênh trước · Tua)
        val strippedForSmart = DuyAiBrainEngine.stripWakeWord(effectiveRawText, wakeName).trim()
        if (strippedForSmart.isNotEmpty() && !isAssistantGreetingOnlySafe(rawText, wakeName)) {
            DuyBoxSmartFeaturesEngine.parseWakeTimerFromVoice(strippedForSmart)?.let { spec ->
                return when {
                    spec.cancel -> {
                        DuyBoxSmartFeaturesEngine.cancelWakeTimer(context)
                        CommandExecutionOutcome(
                            uiBanner = "⏹️ Đã hủy hẹn giờ bật Tivi",
                            spokenReply = "Dạ, em đã hủy hẹn giờ bật Tivi cho anh ạ."
                        )
                    }
                    spec.clockHour24 != null -> {
                        val banner = DuyBoxSmartFeaturesEngine.armWakeTimerAtClock(context, spec.clockHour24, spec.clockMinute)
                        CommandExecutionOutcome(
                            uiBanner = banner,
                            spokenReply = "Dạ, em đã hẹn %02d giờ %02d phút tự động bật $targetName cho anh ạ.".format(Locale.US, spec.clockHour24, spec.clockMinute)
                        )
                    }
                    spec.delayMinutes != null -> {
                        val banner = DuyBoxSmartFeaturesEngine.armWakeTimerMinutes(context, spec.delayMinutes)
                        CommandExecutionOutcome(
                            uiBanner = banner,
                            spokenReply = "Dạ, em đã hẹn ${spec.delayMinutes} phút nữa tự động bật $targetName cho anh ạ."
                        )
                    }
                    else -> CommandExecutionOutcome("⏰ Hãy chọn giờ bật Tivi", "")
                }
            }
            DuyBoxSmartFeaturesEngine.parseSleepTimerMinutesFromVoice(strippedForSmart)?.let { mins ->
                val banner = DuyBoxSmartFeaturesEngine.armSleepTimer(context, mins)
                val spoken = if (mins <= 0) "Dạ, em đã hủy hẹn giờ tắt Tivi cho anh ạ."
                else "Dạ, em đã hẹn $mins phút nữa tự động tắt $targetName cho anh ạ."
                return CommandExecutionOutcome(uiBanner = banner, spokenReply = spoken)
            }
            val foldedNorm = DuyAiBrainEngine.foldVietnamese(
                DuyAiBrainEngine.normalizePoliteTvCommand(strippedForSmart, wakeName)
            )
            if (foldedNorm in setOf("ve trang chu", "trang chu", "mo trang chu", "vao trang chu", "ve man hinh chinh", "mo man hinh chinh")) {
                mainHandler.post { onRequestSwitchTabIndex?.invoke(0) }
                val (_, tvMsg) = DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(context, explicitTargetIp = targetIp)
                return CommandExecutionOutcome(
                    uiBanner = tvMsg.ifBlank { "🏠 Đã mở Trang chủ TV Box 16:9 trên $targetName!" },
                    spokenReply = "Dạ, em đã mở trang chủ trên màn hình $targetName cho anh ạ."
                )
            }
            if (foldedNorm in setOf("mo danh sach kenh", "danh sach kenh", "vao truyen hinh", "mo truyen hinh", "xem danh sach kenh")) {
                mainHandler.post { onRequestSwitchTabIndex?.invoke(1) }
                val (_, tvMsg) = DuyBoxTvPresentationEngine.navigateHeadlessToLiveTvAndProject(context, explicitTargetIp = targetIp)
                return CommandExecutionOutcome(
                    uiBanner = tvMsg.ifBlank { "📡 Đã hiện Danh sách kênh 16:9 lên $targetName!" },
                    spokenReply = "Dạ, em đã hiện bảng kênh truyền hình lên màn hình $targetName cho anh ạ."
                )
            }
            if (foldedNorm in setOf("tap tiep", "tap tiep theo", "tap sau", "chuyen tap tiep", "qua tap tiep") &&
                DuyBoxSmartFeaturesEngine.getActiveSeriesQueue(targetIp) != null
            ) {
                val (ok, msg) = DuyBoxSmartFeaturesEngine.stepSeriesEpisode(context, delta = +1, explicitTargetIp = targetIp)
                val q = DuyBoxSmartFeaturesEngine.getActiveSeriesQueue(targetIp)
                val epName = q?.episodes?.getOrNull(q.currentIndex)?.name ?: "tập tiếp theo"
                val spoken = if (ok) "Dạ, em chuyển sang $epName của phim ${q?.movieTitle.orEmpty()} trên $targetName ạ."
                else "Dạ, anh đang xem tập cuối cùng của bộ phim rồi ạ."
                return CommandExecutionOutcome(uiBanner = msg, spokenReply = spoken)
            }
            if (foldedNorm in setOf("tap truoc", "lui tap", "quay lai tap truoc") &&
                DuyBoxSmartFeaturesEngine.getActiveSeriesQueue(targetIp) != null
            ) {
                val (ok, msg) = DuyBoxSmartFeaturesEngine.stepSeriesEpisode(context, delta = -1, explicitTargetIp = targetIp)
                val q = DuyBoxSmartFeaturesEngine.getActiveSeriesQueue(targetIp)
                val epName = q?.episodes?.getOrNull(q.currentIndex)?.name ?: "tập trước"
                val spoken = if (ok) "Dạ, em quay lại $epName trên $targetName cho anh ạ."
                else "Dạ, anh đang ở tập đầu tiên của bộ phim rồi ạ."
                return CommandExecutionOutcome(uiBanner = msg, spokenReply = spoken)
            }
            if (foldedNorm.startsWith("tim phim ") || foldedNorm.startsWith("tim kiem phim ")) {
                val q = strippedForSmart.replace(Regex("""^(?:em\s+hãy\s+|hãy\s+)?tìm(?:\s+kiếm)?\s+phim\s+""", RegexOption.IGNORE_CASE), "").trim()
                if (q.isNotBlank()) {
                    mainHandler.post { onRequestSwitchTabIndex?.invoke(2) }
                    val (_, tvMsg) = DuyBoxTvPresentationEngine.navigateHeadlessToMoviesAndProject(
                        context = context,
                        category = DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW,
                        searchQuery = q,
                        explicitTargetIp = targetIp
                    )
                    return CommandExecutionOutcome(
                        uiBanner = tvMsg,
                        spokenReply = "Dạ, em đã tìm phim $q và chiếu danh sách poster lên $targetName cho anh chọn ạ."
                    )
                }
            }
            if (foldedNorm.startsWith("tim youtube ") || foldedNorm.startsWith("tim tren youtube ")) {
                val q = strippedForSmart.replace(Regex("""^(?:em\s+hãy\s+|hãy\s+)?tìm(?:\s+trên)?\s+youtube\s+""", RegexOption.IGNORE_CASE), "").trim()
                if (q.isNotBlank()) {
                    val (_, tvMsg) = DuyBoxTvPresentationEngine.navigateHeadlessToYouTubeTvAndProject(
                        context = context,
                        searchQuery = q,
                        explicitTargetIp = targetIp
                    )
                    return CommandExecutionOutcome(
                        uiBanner = tvMsg,
                        spokenReply = "Dạ, em đã mở YouTube TV tìm $q trên $targetName cho anh chọn ạ."
                    )
                }
            }
            DuyBoxMovieCatalogEngine.matchMovieCategoryFromCommand(strippedForSmart)?.let { cat ->
                mainHandler.post { onRequestOpenMovieCategory?.invoke(cat) }
                val (_, tvMsg) = DuyBoxTvPresentationEngine.navigateHeadlessToMoviesAndProject(context, cat, explicitTargetIp = targetIp)
                return CommandExecutionOutcome(
                    uiBanner = tvMsg.ifBlank { "🎬 Đã mở Kho Phim: ${cat.label} lên màn hình $targetName!" },
                    spokenReply = "Dạ, em đã mở ${VoiceAntiNoiseBridge.sanitizeTextForTts(cat.label)} lên màn hình $targetName cho anh ạ."
                )
            }
            tryExecuteSemanticAiContentAdvisor(context, strippedForSmart, targetIp, targetName)?.let { return it }
            DuyBoxSuperIntelligenceEngine.tryHandleSuperIntelligenceVoice(context, strippedForSmart, targetIp, targetName)?.let { return it }
            val foldedSmart = DuyAiBrainEngine.foldVietnamese(strippedForSmart)
            if (foldedSmart.contains("nghe rieng") || foldedSmart.contains("tai nghe dem") || foldedSmart.contains("che do nghe dem")) {
                return if (foldedSmart.startsWith("tat ") || foldedSmart.contains("tat nghe")) {
                    DuyBoxSmartFeaturesEngine.stopPrivateListening(context, unmuteTv = true)
                    CommandExecutionOutcome(
                        uiBanner = "🔊 Đã tắt Nghe riêng tai nghe & mở lại tiếng $targetName!",
                        spokenReply = "Dạ, em đã tắt nghe riêng và mở lại tiếng $targetName ạ."
                    )
                } else {
                    val (ok, msg) = DuyBoxSmartFeaturesEngine.startPrivateListening(context)
                    val spoken = if (ok) "Dạ, em đã tắt tiếng $targetName và chuyển âm thanh sang điện thoại cho anh ạ."
                    else "Dạ, anh hãy mở một kênh truyền hình hoặc phim trước khi bật nghe riêng nhé."
                    CommandExecutionOutcome(uiBanner = msg, spokenReply = spoken)
                }
            }
            DuyBoxSmartFeaturesEngine.parseSmartSceneFromVoice(strippedForSmart)?.let { scene ->
                val msg = DuyBoxSmartFeaturesEngine.executeSmartScene(context, scene)
                return CommandExecutionOutcome(
                    uiBanner = msg,
                    spokenReply = "Dạ, em đã kích hoạt ${scene.title} trên $targetName cho anh ạ."
                )
            }
            if (DuyBoxSmartFeaturesEngine.isLastChannelRecallVoice(strippedForSmart)) {
                val (ok, msg) = DuyBoxSmartFeaturesEngine.recallPreviousChannel(context)
                val spoken = if (ok) "Dạ, em đã quay lại kênh vừa xem trên $targetName cho anh ạ."
                else "Dạ, hiện chưa có kênh vừa xem trước đó để quay lại ạ."
                return CommandExecutionOutcome(uiBanner = msg, spokenReply = spoken)
            }
            if (DuyBoxSmartFeaturesEngine.parseVoiceSeekSpec(strippedForSmart) != null) {
                val (ok, msg) = WirelessTvCastEngine.sendCommandToActiveTv(
                    context, strippedForSmart, explicitTargetIp = targetIp, explicitTargetName = targetName
                )
                val spoken = if (ok) "Dạ, em đã tua theo yêu cầu của anh trên $targetName ạ."
                else "Dạ, nội dung đang phát hiện không hỗ trợ tua ạ."
                return CommandExecutionOutcome(uiBanner = msg, spokenReply = spoken)
            }
        }
        val memories = DuyAiBrainEngine.loadMemories(context)
        return when (val res = DuyAiBrainEngine.classifyIntent(effectiveRawText, memories, wakeName)) {
            is DuyAiBrainEngine.AiDispatchResult.WakeGreeting -> {
                val reply = "Dạ, ${res.wakeName} nghe ạ! Anh cần mở gì ạ?"
                CommandExecutionOutcome(
                    uiBanner = "🗣️ ${res.wakeName}: \"$reply\"",
                    spokenReply = reply,
                    openFollowUpWindow = true
                )
            }
            is DuyAiBrainEngine.AiDispatchResult.RenameAssistant -> {
                val saved = DuyAiBrainEngine.setWakeName(context, res.newName)
                val reply = "Dạ, em đã đổi tên thành $saved ạ! Từ giờ anh cứ gọi $saved ơi nhé."
                CommandExecutionOutcome(
                    uiBanner = "✅ Đã đổi tên trợ lý thành \"$saved ơi\"!",
                    spokenReply = reply
                )
            }
            is DuyAiBrainEngine.AiDispatchResult.OpenTvApp -> {
                if (res.target.equals("youtube", ignoreCase = true) || res.target.equals("youtube_home", ignoreCase = true)) {
                    if (targetIp != WirelessTvCastEngine.LOCAL_HOST_IP && DuyBoxHardwareCore.findExternalDisplayId(context) == null) {
                        val (_, msg) = DuyBoxTvPresentationEngine.navigateHeadlessToYouTubeTvAndProject(
                            context = context,
                            topicIdx = 0,
                            explicitTargetIp = targetIp
                        )
                        CommandExecutionOutcome(
                            uiBanner = msg,
                            spokenReply = "Dạ, em đã mở giao diện YouTube TV 4K độc lập trên màn hình $targetName cho anh ạ."
                        )
                    } else {
                        val msg = WirelessTvCastEngine.openRealYouTubeLinkedWithTv(context)
                        CommandExecutionOutcome(
                            uiBanner = msg,
                            spokenReply = "Dạ, em đã mở ứng dụng YouTube cho anh ạ."
                        )
                    }
                } else {
                    val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(
                        context, res.target, res.label,
                        explicitTargetIp = targetIp, explicitTargetName = targetName
                    )
                    CommandExecutionOutcome(
                        uiBanner = msg,
                        spokenReply = "Dạ, đang mở ${res.label} trên $targetName ạ."
                    )
                }
            }
            is DuyAiBrainEngine.AiDispatchResult.SearchAndPlayYouTube -> {
                val hasExtHdmi = DuyBoxHardwareCore.findExternalDisplayId(context) != null
                if (hasExtHdmi || targetIp == WirelessTvCastEngine.LOCAL_HOST_IP) {
                    val msg = WirelessTvCastEngine.openRealYouTubeLinkedWithTv(context, searchQuery = res.query)
                    CommandExecutionOutcome(
                        uiBanner = msg,
                        spokenReply = "Dạ, đang mở ${res.query} trên YouTube thật ạ."
                    )
                } else {
                    val topVideo = YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(res.query).firstOrNull()
                    if (topVideo != null) {
                        val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                            context = context,
                            mediaUrl = topVideo.watchUrl,
                            title = topVideo.title,
                            usePhoneProxy = false,
                            explicitTargetIp = targetIp,
                            explicitTargetName = targetName
                        )
                        CommandExecutionOutcome(
                            uiBanner = "▶️ YouTube: ${topVideo.title} → $msg",
                            spokenReply = "Dạ, đang phát ${topVideo.title} trên $targetName ạ."
                        )
                    } else {
                        val msg = WirelessTvCastEngine.openRealYouTubeLinkedWithTv(context, searchQuery = res.query)
                        CommandExecutionOutcome(
                            uiBanner = msg,
                            spokenReply = "Dạ, em đã mở tìm ${res.query} trên YouTube cho anh ạ."
                        )
                    }
                }
            }
            is DuyAiBrainEngine.AiDispatchResult.CastYouTube -> {
                val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                    context = context,
                    mediaUrl = res.url,
                    title = res.label,
                    usePhoneProxy = false,
                    explicitTargetIp = targetIp,
                    explicitTargetName = targetName
                )
                CommandExecutionOutcome(
                    uiBanner = "📺 ${res.label} → $msg",
                    spokenReply = "Dạ, đang mở ${res.label} trên $targetName ạ."
                )
            }
            is DuyAiBrainEngine.AiDispatchResult.MemorySaved -> {
                DuyAiBrainEngine.addMemory(context, res.reply)
                CommandExecutionOutcome(
                    uiBanner = "🧠 Đã ghi nhớ: ${res.reply}",
                    spokenReply = "Dạ, em đã ghi nhớ ${res.reply} ạ."
                )
            }
            is DuyAiBrainEngine.AiDispatchResult.MemoryRecall -> CommandExecutionOutcome(
                uiBanner = "📋 ${res.reply}",
                spokenReply = res.reply
            )
            is DuyAiBrainEngine.AiDispatchResult.TvPower -> {
                val msg = CecAndTvControlBridge.powerTv(
                    context = context,
                    turnOn = res.turnOn,
                    explicitTargetIp = targetIp,
                    explicitTargetName = targetName
                )
                CommandExecutionOutcome(
                    uiBanner = msg,
                    spokenReply = if (res.turnOn) "Dạ, em đang bật $targetName và truyền Hệ điều hành TV Box lên màn hình ạ."
                    else "Dạ, em đã tắt $targetName ạ."
                )
            }
            is DuyAiBrainEngine.AiDispatchResult.DisconnectOrExit -> {
                val msg = if (res.powerOffTv) {
                    val (_, offMsg) = WirelessTvCastEngine.disconnectSessionAndHandlePower(context, forcePowerOff = true)
                    offMsg
                } else {
                    "✕ Đang đóng ứng dụng DuyBox Ultra..."
                }
                val spoken = when {
                    res.powerOffTv && res.exitApp -> "Dạ, em đã tắt $targetName và đóng ứng dụng ạ."
                    res.exitApp -> "Dạ, em đóng ứng dụng DuyBox ngay ạ."
                    else -> "Dạ, em đã ngắt đường truyền và tắt $targetName ạ."
                }
                CommandExecutionOutcome(
                    uiBanner = msg,
                    spokenReply = spoken,
                    requestExitApp = res.exitApp
                )
            }
            is DuyAiBrainEngine.AiDispatchResult.FanSpeed -> {
                DuyBoxHardwareCore.setFanAuto(context, false)
                DuyBoxHardwareCore.setManualFanDuty(context, res.dutyPct)
                CecAndTvControlBridge.syncFanPwmToEsp32(context, res.dutyPct)
                CommandExecutionOutcome(
                    uiBanner = "🌀 Đã đặt quạt tản nhiệt ${res.dutyPct}%",
                    spokenReply = "Dạ, đã chỉnh quạt tản nhiệt ${res.dutyPct} phần trăm ạ."
                )
            }
            is DuyAiBrainEngine.AiDispatchResult.TvVolume -> {
                DuyBoxSmartFeaturesEngine.cancelDuckRestoreOnExplicitVolumeCommand()
                val ep = if (res.delta > 0) "/api/cec/vol_up" else "/api/cec/vol_down"
                CecAndTvControlBridge.sendEsp32CecAction(context, ep)
                if (targetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                    WirelessTvCastEngine.sendCommandToActiveTv(
                        context,
                        if (res.delta > 0) "tăng âm lượng" else "giảm âm lượng",
                        explicitTargetIp = targetIp,
                        explicitTargetName = targetName
                    )
                }
                val reply = if (res.delta > 0) "Dạ, đã tăng âm lượng $targetName ạ." else "Dạ, đã giảm âm lượng $targetName ạ."
                CommandExecutionOutcome(uiBanner = "🔊 $reply", spokenReply = reply)
            }
            is DuyAiBrainEngine.AiDispatchResult.LaunchPhoneGeminiLive -> {
                val (_, msg) = PhoneGeminiBridgeEngine.launchFloatingPhoneGeminiLive(context)
                CommandExecutionOutcome(uiBanner = msg, spokenReply = "")
            }
            is DuyAiBrainEngine.AiDispatchResult.AskPhoneGemini -> {
                executeOrHandoffGeminiQuery(context, res.question, targetName)
            }
            is DuyAiBrainEngine.AiDispatchResult.ContextualSmartQuery -> {
                executeOrHandoffGeminiQuery(context, res.question, targetName)
            }
            is DuyAiBrainEngine.AiDispatchResult.LiveFootballAdvisor -> {
                val snap = DuyTvLiveSyncEngine.fetchLiveHub(context)
                val liveNow = snap.liveMatches.filter { it.isLive }
                val best = liveNow.firstOrNull() ?: snap.liveMatches.firstOrNull()
                if (best == null) {
                    val reply = "Dạ, hiện chưa có lịch trận bóng đá trực tiếp nào trong danh sách ạ."
                    CommandExecutionOutcome(uiBanner = "⚽ $reply", spokenReply = reply)
                } else if (res.autoPlayLive) {
                    val (_, castMsg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                        context = context,
                        mediaUrl = best.streamUrl,
                        title = "⚽ ${best.homeTeam} vs ${best.awayTeam}",
                        referer = "https://khoga1.live/",
                        usePhoneProxy = true,
                        isLiveStreamHint = true,
                        explicitTargetIp = targetIp,
                        explicitTargetName = targetName
                    )
                    val blv = best.commentator.takeIf { it.isNotBlank() }?.let { " bình luận viên $it" }.orEmpty()
                    val spoken = "Dạ, đang chiếu trận ${best.homeTeam} gặp ${best.awayTeam}$blv lên $targetName cho anh ạ."
                    CommandExecutionOutcome(
                        uiBanner = "⚽ ${best.homeTeam} vs ${best.awayTeam} → $castMsg",
                        spokenReply = spoken
                    )
                } else {
                    val uiTopText = snap.liveMatches.take(3).joinToString("; ") {
                        "${it.homeTeam} gặp ${it.awayTeam} (${it.statusLabel})"
                    }
                    val spokenTopText = snap.liveMatches.take(3).joinToString("; ") { m ->
                        val cleanBadge = sanitizeTextForTts(m.statusLabel)
                            .replace("LIVE H1", "đang đá hiệp 1")
                            .replace("LIVE H2", "đang đá hiệp 2")
                            .replace("LIVE", "đang đá trực tiếp")
                            .replace("CÒN", "còn")
                        "${m.homeTeam} gặp ${m.awayTeam} ($cleanBadge)"
                    }
                    val spoken = "Dạ, hôm nay có ${snap.liveMatches.size} trận: $spokenTopText. Anh nói mở trận đang đá để em chiếu lên $targetName nhé."
                    CommandExecutionOutcome(
                        uiBanner = "⚽ ${snap.liveMatches.size} trận: $uiTopText",
                        spokenReply = spoken,
                        openFollowUpWindow = true
                    )
                }
            }
            is DuyAiBrainEngine.AiDispatchResult.ResumeContinueWatching -> {
                val snap = DuyTvLiveSyncEngine.fetchLiveHub(context)
                val latest = snap.continueWatching.firstOrNull()
                if (latest != null) {
                    val (_, msg) = DuyTvLiveSyncEngine.resumeContinueWatchingOnTv(context, latest)
                    val spoken = "Dạ, em mở tiếp ${latest.title} tại mốc ${latest.resumeTimeBadge} trên $targetName cho anh ạ."
                    CommandExecutionOutcome(uiBanner = msg, spokenReply = spoken)
                } else {
                    val (ok, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, "mở tiếp phim đang xem")
                    CommandExecutionOutcome(
                        uiBanner = msg,
                        spokenReply = buildNaturalSpokenConfirmation("mở tiếp phim đang xem", targetName, ok)
                    )
                }
            }
            is DuyAiBrainEngine.AiDispatchResult.MultiStepCommands -> {
                val banners = mutableListOf<String>()
                for (step in res.steps) {
                    val subOut = executeNaturalCommandDetailed(context, step, requireWakeWord = false)
                    banners.add(subOut.uiBanner)
                    delay(260L)
                }
                val joinedSteps = res.steps.joinToString(" rồi ")
                CommandExecutionOutcome(
                    uiBanner = "⚡ Đa tác vụ: ${banners.joinToString(" · ")}",
                    spokenReply = "Dạ, em đã $joinedSteps trên $targetName cho anh ạ."
                )
            }
            is DuyAiBrainEngine.AiDispatchResult.ForwardToDuyTv -> {
                val (ok, msg) = WirelessTvCastEngine.sendCommandToActiveTv(
                    context, res.command,
                    explicitTargetIp = targetIp, explicitTargetName = targetName
                )
                if (ok && (res.command.startsWith("mở ", true) || res.command.startsWith("xem ", true))) {
                    DuyBoxSuperIntelligenceEngine.recordWatchHabit(
                        context = context,
                        tvIp = targetIp,
                        command = res.command,
                        title = res.command.replaceFirst(Regex("""(?i)^(?:mở|xem)\s+(?:kênh\s+|đài\s+)?"""), "").uppercase(Locale.ROOT)
                    )
                }
                val spoken = buildNaturalSpokenConfirmation(res.command, targetName, ok)
                CommandExecutionOutcome(uiBanner = msg, spokenReply = spoken)
            }
        }
    }

    private suspend fun executeSingleGeminiAction(
        context: Context,
        action: String,
        query: String,
        target: String
    ): String {
        return when (action.lowercase(Locale.ROOT)) {
            "play_tv" -> WirelessTvCastEngine.sendCommandToActiveTv(context, "mở kênh $query").second
            "play_movie" -> WirelessTvCastEngine.sendCommandToActiveTv(context, "mở phim $query").second
            "search_youtube" -> {
                val top = YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(query).firstOrNull()
                if (top != null && WirelessTvCastEngine.getActiveTargetIp(context) != WirelessTvCastEngine.LOCAL_HOST_IP) {
                    WirelessTvCastEngine.castVideoUrlToActiveTv(context, top.watchUrl, top.title, usePhoneProxy = false).second
                } else {
                    WirelessTvCastEngine.openRealYouTubeLinkedWithTv(context, searchQuery = query)
                }
            }
            "set_volume_percent" -> WirelessTvCastEngine.sendCommandToActiveTv(context, "âm lượng $target").second
            "adjust_volume" -> {
                val cmd = if (target.contains("down", true) || target.startsWith("-")) "giảm âm lượng" else "tăng âm lượng"
                WirelessTvCastEngine.sendCommandToActiveTv(context, cmd).second
            }
            "playback_control" -> WirelessTvCastEngine.sendCommandToActiveTv(context, query.ifBlank { "tạm dừng" }).second
            "play_football" -> executeNaturalCommandDetailed(context, "mở trận bóng đá đang đá", requireWakeWord = false).uiBanner
            "connect_tv" -> {
                val roomToken = target.ifBlank { query }
                val room = BluetoothRemoteEngine.findTvRoomBySpokenName(context, roomToken)
                if (room != null && room.tvIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                    WirelessTvCastEngine.setActiveTarget(context, room.tvIp, room.tvName, lockCurrentSession = true)
                    CecAndTvControlBridge.powerTv(context, turnOn = true, explicitTargetIp = room.tvIp, explicitTargetName = room.tvName)
                } else ""
            }
            "power_tv" -> {
                val turnOn = !target.equals("off", ignoreCase = true) && !target.contains("tắt", ignoreCase = true)
                val room = query.takeIf { it.isNotBlank() }?.let { BluetoothRemoteEngine.findTvRoomBySpokenName(context, it) }
                if (room != null) {
                    if (turnOn) WirelessTvCastEngine.setActiveTarget(context, room.tvIp, room.tvName, lockCurrentSession = true)
                    CecAndTvControlBridge.powerTv(context, turnOn = turnOn, explicitTargetIp = room.tvIp, explicitTargetName = room.tvName)
                } else {
                    CecAndTvControlBridge.powerTv(context, turnOn = turnOn)
                }
            }
            "system_action" -> when (target.lowercase(Locale.ROOT)) {
                "power" -> CecAndTvControlBridge.powerTv(context, false)
                "home" -> WirelessTvCastEngine.sendDpadToActiveTv(context, "HOME").second
                "back" -> WirelessTvCastEngine.sendDpadToActiveTv(context, "BACK").second
                else -> WirelessTvCastEngine.sendCommandToActiveTv(context, target).second
            }
            else -> ""
        }
    }

    private suspend fun executeOrHandoffGeminiQuery(
        context: Context,
        question: String,
        targetName: String
    ): CommandExecutionOutcome {
        val appCtx = context.applicationContext
        val targetIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val liveStatus = WirelessTvCastEngine.pollActiveTvStatus(appCtx)
        val brain = PhoneGeminiBridgeEngine.queryGeminiBrain(
            context = appCtx,
            userQuestion = question,
            targetTvName = targetName,
            nowPlayingTitle = liveStatus.title
        )
        if (brain != null) {
            val logs = mutableListOf<String>()
            if (brain.subActions.isNotEmpty()) {
                for (sub in brain.subActions) {
                    val m = executeSingleGeminiAction(appCtx, sub.action, sub.query, sub.target)
                    if (m.isNotBlank()) logs.add(m)
                    delay(220L)
                }
            } else if (brain.action != "chat") {
                val m = executeSingleGeminiAction(appCtx, brain.action, brain.query, brain.target)
                if (m.isNotBlank()) logs.add(m)
            }
            val spoken = brain.ttsReply.ifBlank {
                if (logs.isNotEmpty()) "Dạ, Gemini đã thực hiện yêu cầu trên $targetName cho anh ạ."
                else "Dạ, em đã xử lý yêu cầu của anh ạ."
            }
            if (brain.action == "chat") {
                DuyBoxTvPresentationEngine.publishAiConciergeCardToTv(
                    context = appCtx,
                    card = DuyBoxTvPresentationEngine.TvAiConciergeCard(
                        badge = "✨ GEMINI 2.5 BRAIN · ${targetName.uppercase(Locale.ROOT)}",
                        question = question,
                        answerBody = spoken,
                        bulletHighlights = listOf("📺 Phòng đang điều khiển: $targetName")
                    ),
                    explicitTargetIp = targetIp,
                    projectNowIfNotPlayingVideo = DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(targetIp)
                )
            }
            val banner = if (logs.isNotEmpty()) "✨ Gemini: $spoken (${logs.joinToString(" · ")})" else "✨ Gemini: $spoken"
            return CommandExecutionOutcome(uiBanner = banner, spokenReply = spoken)
        }

        val isScreenOn = try {
            (appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive != false
        } catch (_: Exception) { true }
        val foldedQ = DuyAiBrainEngine.foldVietnamese(question)
        val explicitlyWantsPhoneGeminiUi = isScreenOn && (
            foldedQ.contains("tren may") || foldedQ.contains("mo app gemini") || foldedQ.contains("bang app gemini")
            )
        if (explicitlyWantsPhoneGeminiUi) {
            val (_, msg) = PhoneGeminiBridgeEngine.handoffQuestionToPhoneGemini(
                context = appCtx,
                userQuestion = question,
                targetTvName = targetName,
                nowPlayingTitle = liveStatus.title
            )
            return CommandExecutionOutcome(uiBanner = msg, spokenReply = "")
        }

        // Trợ lý Cognitive TV AI Concierge 0-Key: hoạt động mượt 100% cả khi TẮT lẫn MỞ màn hình điện thoại,
        // chiếu thẳng Bảng Visual AI Card 2.5K lên màn hình Tivi + đọc giọng nói tiếng Việt!
        val concierge = PhoneGeminiBridgeEngine.synthesizeCognitiveTvConcierge(
            context = appCtx,
            userQuestion = question,
            targetTvIp = targetIp,
            targetTvName = targetName,
            nowPlayingTitle = liveStatus.title
        )
        DuyBoxTvPresentationEngine.publishAiConciergeCardToTv(
            context = appCtx,
            card = concierge.card,
            explicitTargetIp = targetIp,
            projectNowIfNotPlayingVideo = (targetIp != WirelessTvCastEngine.LOCAL_HOST_IP && (!liveStatus.playing || DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(targetIp)))
        )
        DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, concierge.uiBanner, autoClearMs = 8000L)
        return CommandExecutionOutcome(uiBanner = concierge.uiBanner, spokenReply = concierge.spokenReply)
    }

    suspend fun executeGeminiSuggestionOnTv(
        context: Context,
        suggestion: PhoneGeminiBridgeEngine.GeminiCastSuggestion
    ): String {
        return when (suggestion.kind) {
            PhoneGeminiBridgeEngine.SuggestionKind.TV_CHANNEL,
            PhoneGeminiBridgeEngine.SuggestionKind.MOVIE ->
                WirelessTvCastEngine.sendCommandToActiveTv(context, suggestion.commandOrQuery).second
            PhoneGeminiBridgeEngine.SuggestionKind.YOUTUBE_SEARCH -> {
                val top = withContext(Dispatchers.IO) {
                    YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(suggestion.commandOrQuery).firstOrNull()
                }
                if (top != null && WirelessTvCastEngine.getActiveTargetIp(context) != WirelessTvCastEngine.LOCAL_HOST_IP) {
                    WirelessTvCastEngine.castVideoUrlToActiveTv(context, top.watchUrl, top.title, usePhoneProxy = false).second
                } else {
                    WirelessTvCastEngine.openRealYouTubeLinkedWithTv(context, searchQuery = suggestion.commandOrQuery)
                }
            }
        }
    }

    suspend fun executeNaturalCommand(
        context: Context,
        rawText: String,
        requireWakeWord: Boolean = false
    ): String {
        val outcome = executeNaturalCommandDetailed(context, rawText, requireWakeWord)
        if (outcome.spokenReply.isNotBlank()) {
            speakVietnamese(context, outcome.spokenReply) {
                if (outcome.requestExitApp) onRequestExitApp?.invoke()
            }
        } else if (outcome.requestExitApp) {
            onRequestExitApp?.invoke()
        }
        return outcome.uiBanner
    }

    // [VERIFIED-GOLDEN: screen-off-24x7-global-voice-coordinator | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    /**
     * Điều kiện duy trì giọng nói rảnh tay "Lâm ơi" 24/7 ngay cả khi TẮT MÀN HÌNH điện thoại:
     * - Khi đang giữ phiên điều khiển/truyền Tivi qua Wi-Fi (`isWifiSessionActive = true`): LUÔN sống ngầm trong
     *   `DuyBoxCastSessionService` (`mediaPlayback|microphone` + `PARTIAL_WAKE_LOCK` + `WifiLock`) để Anh Duy tắt màn hình
     *   điện thoại tiết kiệm pin/OLED mà vẫn gọi "Lâm ơi" / "Em hãy mở..." bất cứ lúc nào!
     * - Khi chưa nối Tivi Wi-Fi nào (`isWifiSessionActive = false`): chỉ nghe lúc màn hình app đang mở (`isUiForeground = true`),
     *   tự nhả sạch 100% Micro ngay khi rời app để 0 tốn pin ngầm.
     */
    private fun isAssistantGreetingOnlySafe(raw: String, wakeName: String): Boolean =
        DuyAiBrainEngine.isAssistantGreetingOnly(raw, wakeName)

    fun isStandby24x7Armed(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_STANDBY_24X7_ARMED, true)

    fun setStandby24x7Armed(context: Context, armed: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_STANDBY_24X7_ARMED, armed)
            .apply()
    }

    fun shouldRun24x7StandbyService(context: Context): Boolean {
        val appCtx = context.applicationContext
        if (!isSpeechRecognitionSupported(appCtx)) return false
        val hasPerm = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasPerm || !isContinuousWifiVoiceEnabled(appCtx) || !isStandby24x7Armed(appCtx)) return false
        val targetIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val hasExtHdmi = DuyBoxHardwareCore.findExternalDisplayId(appCtx) != null
        return shouldRunContinuousWakeLoop(targetIp, hasExtHdmi, true)
    }

    /**
     * Khi máy đang tắt màn hình hoặc ở chế độ Headless 0-nit mà Anh Duy gọi "Lâm ơi" / bấm Mic trên Remote:
     * CHỈ giữ thức CPU + Wi-Fi (`PARTIAL_WAKE_LOCK`) trong 12 giây để xử lý siêu tốc, TUYỆT ĐỐI KHÔNG BẬT SÁNG MÀN HÌNH ĐIỆN THOẠI!
     */
    fun wakePhoneScreenBrieflyOnVoiceWake(context: Context) {
        try {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager ?: return
            val wl = pm.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK,
                "DuyBox:HeadlessVoiceCpuPulse"
            ).apply { setReferenceCounted(false) }
            wl.acquire(12_000L)
        } catch (_: Exception) {}
    }

    fun triggerRemoteVoiceButton(context: Context) {
        val appCtx = context.applicationContext
        wakePhoneScreenBrieflyOnVoiceWake(appCtx)
        setStandby24x7Armed(appCtx, true)
        syncGlobalContinuousVoiceLoop(appCtx)
    }

    internal fun shouldKeepGlobalVoiceLoopRunning(
        hasRecordPermission: Boolean,
        isManualCaptureActive: Boolean,
        canRunContinuousWake: Boolean,
        isUiForeground: Boolean,
        isWifiSessionActive: Boolean,
        is24x7StandbyArmed: Boolean = false
    ): Boolean {
        if (!hasRecordPermission || isManualCaptureActive || !canRunContinuousWake) return false
        return isUiForeground || isWifiSessionActive || is24x7StandbyArmed
    }

    private val globalVoiceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val globalLoopLock = Any()
    @Volatile private var globalLoopStop: (() -> Unit)? = null
    @Volatile private var uiForegroundActive: Boolean = false
    @Volatile private var manualCapturePausedGlobal: Boolean = false

    private val _globalVoiceStatusFlow = MutableStateFlow("")
    val globalVoiceStatusFlow: StateFlow<String> = _globalVoiceStatusFlow.asStateFlow()

    private val _globalVoiceExecutedTick = MutableStateFlow(0L)
    val globalVoiceExecutedTick: StateFlow<Long> = _globalVoiceExecutedTick.asStateFlow()

    fun isGlobalContinuousVoiceRunning(): Boolean = globalLoopStop != null

    @Volatile private var lastTvConfirmedOnlineMs: Long = System.currentTimeMillis()

    fun noteTvOnlineObservation(isOnline: Boolean) {
        if (isOnline) {
            lastTvConfirmedOnlineMs = System.currentTimeMillis()
        }
    }

    internal fun shouldHibernateEcoVoiceOnBattery(
        isChargingOrUsb: Boolean,
        isUiForeground: Boolean,
        tvOfflineDurationMs: Long,
        hibernateThresholdMs: Long = 15 * 60_000L
    ): Boolean {
        if (isChargingOrUsb || isUiForeground) return false
        return tvOfflineDurationMs >= hibernateThresholdMs
    }

    private fun isDeviceChargingOrPlugged(context: Context): Boolean {
        return try {
            val batt = context.applicationContext.registerReceiver(
                null,
                android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
            (batt?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        } catch (_: Exception) {
            false
        }
    }

    fun setUiForegroundState(context: Context, inForeground: Boolean) {
        uiForegroundActive = inForeground
        if (inForeground) {
            // Đánh thức lại ngay lập tức tai nghe "Lâm ơi" khi người dùng mở màn hình / mở nắp Z Flip5
            lastTvConfirmedOnlineMs = System.currentTimeMillis()
        }
        syncGlobalContinuousVoiceLoop(context)
    }

    fun setManualVoiceCaptureActive(context: Context, active: Boolean) {
        DuyBoxSmartFeaturesEngine.duckPrivateListeningForVoice(active)
        if (manualCapturePausedGlobal == active) return
        manualCapturePausedGlobal = active
        syncGlobalContinuousVoiceLoop(context)
    }

    fun syncGlobalContinuousVoiceLoop(context: Context) {
        val appCtx = context.applicationContext
        val speechSupported = isSpeechRecognitionSupported(appCtx)
        if (!speechSupported) {
            synchronized(globalLoopLock) {
                globalLoopStop?.let { stopFn ->
                    globalLoopStop = null
                    try { stopFn.invoke() } catch (_: Exception) {}
                }
            }
            if (uiForegroundActive) {
                _globalVoiceStatusFlow.value = "ℹ️ Thiết bị chưa cài Dịch vụ Giọng nói Google — dùng điều khiển chạm/bàn phím"
            }
            return
        }
        val hasPerm = ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val targetIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val hasExtHdmi = DuyBoxHardwareCore.findExternalDisplayId(appCtx) != null
        val contEnabled = isContinuousWifiVoiceEnabled(appCtx)
        val canRunWake = shouldRunContinuousWakeLoop(targetIp, hasExtHdmi, contEnabled)
        val wifiActive = WirelessTvCastEngine.isWifiSessionActive(appCtx)
        val armed24x7 = isStandby24x7Armed(appCtx)
        val ecoHibernated = shouldHibernateEcoVoiceOnBattery(
            isChargingOrUsb = isDeviceChargingOrPlugged(appCtx) || hasExtHdmi,
            isUiForeground = uiForegroundActive,
            tvOfflineDurationMs = (System.currentTimeMillis() - lastTvConfirmedOnlineMs).coerceAtLeast(0L)
        )
        val blockedByLoudspeakerEcho = DuyBoxSmartFeaturesEngine.isPrivateListeningLoudspeakerActive()
        val shouldRun = !ecoHibernated && !blockedByLoudspeakerEcho && shouldKeepGlobalVoiceLoopRunning(
            hasRecordPermission = hasPerm,
            isManualCaptureActive = manualCapturePausedGlobal,
            canRunContinuousWake = canRunWake,
            isUiForeground = uiForegroundActive,
            isWifiSessionActive = wifiActive,
            is24x7StandbyArmed = armed24x7
        )

        synchronized(globalLoopLock) {
            if (shouldRun) {
                if (globalLoopStop == null) {
                    Log.i(TAG, "Starting 24/7 Screen-Off Global Voice Loop (wifiActive=$wifiActive, uiFg=$uiForegroundActive)")
                    globalLoopStop = SilentWakeEarEngine.startSilentStandbyLoop(
                        context = appCtx,
                        scope = globalVoiceScope,
                        hasExternalHdmiTv = hasExtHdmi,
                        onStatus = { s -> _globalVoiceStatusFlow.value = s },
                        onWakeCommandExecuted = { msg ->
                            _globalVoiceStatusFlow.value = msg
                            _globalVoiceExecutedTick.value = System.currentTimeMillis()
                        }
                    )
                }
            } else {
                globalLoopStop?.let { stopFn ->
                    Log.i(TAG, "Stopping Global Voice Loop cleanly (wifiActive=$wifiActive, uiFg=$uiForegroundActive, manual=$manualCapturePausedGlobal)")
                    globalLoopStop = null
                    try { stopFn.invoke() } catch (_: Exception) {}
                }
            }
        }
    }

    fun stopGlobalContinuousVoiceLoop() {
        synchronized(globalLoopLock) {
            manualCapturePausedGlobal = false
            uiForegroundActive = false
            globalLoopStop?.let { stopFn ->
                globalLoopStop = null
                try { stopFn.invoke() } catch (_: Exception) {}
            }
        }
    }
    // [/VERIFIED-GOLDEN]

    /**
     * Vòng lắng nghe ÊM LẶNG TUYỆT ĐỐI (0 tiếng "típ típ") chờ đánh thức "Lâm ơi + câu lệnh":
     * Dùng AudioRecord PCM 16kHz + Pre-Roll 1.0s + VAD giọng người + EXTRA_AUDIO_SOURCE & SilentEarconGate.
     * Chỉ phát âm thanh trả lời TTS khi người dùng thực sự gọi đúng tên đánh thức ("Lâm ơi").
     */
    fun startWifiSofaContinuousLoop(
        context: Context,
        scope: CoroutineScope,
        hasExternalHdmiTv: Boolean = false,
        onStatus: (String) -> Unit,
        onCommandExecuted: (String) -> Unit
    ): () -> Unit {
        return SilentWakeEarEngine.startSilentStandbyLoop(
            context = context,
            scope = scope,
            hasExternalHdmiTv = hasExternalHdmiTv,
            onStatus = onStatus,
            onWakeCommandExecuted = onCommandExecuted
        )
    }
}
