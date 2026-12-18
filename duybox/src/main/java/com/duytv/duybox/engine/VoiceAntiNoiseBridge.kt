package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

    @Volatile
    var onRequestExitApp: (() -> Unit)? = null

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
            tts.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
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
        if (tts == null || !ttsReady) {
            // Nếu TTS vừa khởi tạo, chờ ngắn 400ms rồi thử phát 1 lần, không treo callback
            mainHandler.postDelayed({
                val readyTts = ttsInstance
                if (readyTts != null && ttsReady) {
                    speakNow(readyTts, clean, onComplete)
                } else {
                    onComplete()
                }
            }, 450L)
            return
        }
        speakNow(tts, clean, onComplete)
    }

    private fun speakNow(tts: TextToSpeech, text: String, onComplete: () -> Unit) {
        val uttId = "duybox_${UUID.randomUUID().toString().take(8)}"
        var completed = false
        val finishOnce = {
            if (!completed) {
                completed = true
                ttsSpeakingUntilMs = System.currentTimeMillis() + 320L
                mainHandler.post(onComplete)
            }
        }
        try {
            ttsSpeakingUntilMs = System.currentTimeMillis() + 6200L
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
            val params = Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            }
            Log.i(TAG, "TTS speak: $text")
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, uttId)
            // Bảo hiểm tối đa 6 giây tránh treo micro nếu OEM không gọi onDone
            mainHandler.postDelayed({ finishOnce() }, 6000L)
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
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStatus("⚠️ Thiết bị chưa có dịch vụ nhận diện giọng nói.")
            onErrorCode(-1)
            return {}
        }

        val route = detectActiveMicRoute(context)
        SilentWakeEarEngine.acquireSilentEarconGate(context)
        val guard = if (acquireAudioGuard) VoiceSessionGuard(context) else null
        guard?.acquire(scope)
        if (acquireAudioGuard) {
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
                    onTranscript(spoken)
                } else {
                    onErrorCode(SpeechRecognizer.ERROR_NO_MATCH)
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (isCommitted.get()) return
                val part = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                if (part.isNotEmpty() && part != latestPartial) {
                    latestPartial = part
                    onPartial(part)
                    earlyCommitRunnable?.let { mainHandler.removeCallbacks(it) }
                    val task = Runnable {
                        if (isCommitted.compareAndSet(false, true)) {
                            try { recognizer.cancel() } catch (_: Exception) {}
                            cleanup()
                            onTranscript(part)
                        }
                    }
                    earlyCommitRunnable = task
                    mainHandler.postDelayed(task, 850L)
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1000L)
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

    /**
     * Thực thi câu lệnh tiếng Việt & trả về cả text hiển thị lẫn câu trả lời TTS ra loa.
     */
    suspend fun executeNaturalCommandDetailed(
        context: Context,
        rawText: String,
        requireWakeWord: Boolean = false
    ): CommandExecutionOutcome {
        val wakeName = DuyAiBrainEngine.getWakeName(context)
        if (requireWakeWord && !DuyAiBrainEngine.containsWakeWord(rawText, wakeName)) {
            return CommandExecutionOutcome(
                uiBanner = "🟢 Đang tự nghe \"$wakeName ơi\" (vừa nghe nền: \"$rawText\")",
                spokenReply = ""
            )
        }
        val targetIp = WirelessTvCastEngine.getActiveTargetIp(context)
        val targetName = WirelessTvCastEngine.getActiveTargetName(context)
        val memories = DuyAiBrainEngine.loadMemories(context)
        return when (val res = DuyAiBrainEngine.classifyIntent(rawText, memories, wakeName)) {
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
                if (res.target.equals("youtube", ignoreCase = true)) {
                    val msg = WirelessTvCastEngine.openRealYouTubeLinkedWithTv(context)
                    CommandExecutionOutcome(
                        uiBanner = msg,
                        spokenReply = "Dạ, em đã mở YouTube thật cho anh ạ."
                    )
                } else {
                    val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, res.target, res.label)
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
                            usePhoneProxy = false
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
                    usePhoneProxy = false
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
                val msg = CecAndTvControlBridge.powerTv(context, res.turnOn)
                CommandExecutionOutcome(
                    uiBanner = msg,
                    spokenReply = if (res.turnOn) "Dạ, em đang bật $targetName ạ." else "Dạ, em đã tắt $targetName ạ."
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
                val ep = if (res.delta > 0) "/api/cec/vol_up" else "/api/cec/vol_down"
                CecAndTvControlBridge.sendEsp32CecAction(context, ep)
                if (targetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                    WirelessTvCastEngine.sendCommandToActiveTv(
                        context,
                        if (res.delta > 0) "tăng âm lượng" else "giảm âm lượng"
                    )
                }
                val reply = if (res.delta > 0) "Dạ, đã tăng âm lượng $targetName ạ." else "Dạ, đã giảm âm lượng $targetName ạ."
                CommandExecutionOutcome(uiBanner = "🔊 $reply", spokenReply = reply)
            }
            is DuyAiBrainEngine.AiDispatchResult.ForwardToDuyTv -> {
                val (ok, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, res.command)
                val spoken = if (ok) "Dạ, em đã ${res.command} trên $targetName ạ." else "Em chưa kết nối được $targetName ạ."
                CommandExecutionOutcome(uiBanner = msg, spokenReply = spoken)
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
