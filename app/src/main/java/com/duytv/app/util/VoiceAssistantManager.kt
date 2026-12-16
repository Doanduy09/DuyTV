package com.duytv.app.util

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

sealed class VoiceState {
    object Idle : VoiceState()
    data class Listening(val rmsDb: Float = 0f) : VoiceState()
    data class Processing(val partialText: String = "") : VoiceState()
    data class Success(val message: String) : VoiceState()
    data class Error(val message: String) : VoiceState()
}

class VoiceAssistantManager(
    private val context: Context,
    private val onResult: VoiceAssistantManager.(String, List<String>) -> Unit
) {
    companion object {
        private const val TAG = "VoiceAssistantManager"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private val _state = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    @Volatile
    private var isDestroyed = false
    private var isListening = false
    private var hasDispatchedResult = false
    private var lastPartialMatches: List<String> = emptyList()
    private var resetRunnable: Runnable? = null
    private var quickTriggerConfirmRunnable: Runnable? = null
    private var stopResultWatchdog: Runnable? = null
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
    private var audioFocusRequest: android.media.AudioFocusRequest? = null

    private fun requestAudioDucking() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                if (audioFocusRequest == null) {
                    val attrs = android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                    audioFocusRequest = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .build()
                }
                audioFocusRequest?.let { audioManager?.requestAudioFocus(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager?.requestAudioFocus(null, android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            }
        } catch (_: Exception) {}
    }

    private fun abandonAudioDucking() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager?.abandonAudioFocus(null)
            }
        } catch (_: Exception) {}
    }

    private val silenceWatchdog = Runnable {
        if (isListening) {
            Log.d(TAG, "Silence watchdog triggered -> gọi stopListening()")
            stopListening()
        }
    }

    fun isAvailable(): Boolean {
        return SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun startListening() {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed) return@post
            Log.d(TAG, "startListening invoked. isListening=$isListening, available=${isAvailable()}")
            if (isListening) {
                Log.d(TAG, "startListening: already listening, skipping redundant invocation.")
                return@post
            }

            // Hủy lịch reset và silence watchdog trước đó
            resetRunnable?.let { mainHandler.removeCallbacks(it) }
            quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
            quickTriggerConfirmRunnable = null
            stopResultWatchdog?.let { mainHandler.removeCallbacks(it) }
            stopResultWatchdog = null
            mainHandler.removeCallbacks(silenceWatchdog)
            lastPartialMatches = emptyList()
            hasDispatchedResult = false

            if (!isAvailable()) {
                _state.value = VoiceState.Error("Hệ thống nhận diện giọng nói chưa sẵn sàng trên thiết bị")
                scheduleReset(2500)
                return@post
            }

            try {
                if (speechRecognizer == null) {
                    // Ưu tiên chọn RecognitionService nền khác DuyTV (Google/Katniss STT) để tránh tự đệ quy
                    // khi DuyTV đã thay thế Google Voice làm VoiceInteractionService (ROLE_ASSISTANT) mặc định!
                    val externalStt = com.duytv.app.service.AssistantRoleHelper.resolveExternalRecognitionComponent(context)
                    speechRecognizer = (if (externalStt != null) {
                        SpeechRecognizer.createSpeechRecognizer(context, externalStt)
                    } else {
                        SpeechRecognizer.createSpeechRecognizer(context)
                    }).apply {
                        setRecognitionListener(createListener())
                    }
                } else {
                    try {
                        speechRecognizer?.cancel()
                    } catch (_: Exception) {}
                }

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 8)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1100)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 1500)
                }

                requestAudioDucking()
                speechRecognizer?.startListening(intent)
                isListening = true
                _state.value = VoiceState.Listening(0f)
                Log.d(TAG, "speechRecognizer.startListening started successfully")
            } catch (e: Exception) {
                abandonAudioDucking()
                Log.e(TAG, "Lỗi khi bắt đầu nhận diện giọng nói", e)
                _state.value = VoiceState.Error("Không thể kích hoạt micro: ${e.message}")
                isListening = false
                scheduleReset(2500)
            }
        }
    }

    fun stopListening() {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed) return@post
            mainHandler.removeCallbacks(silenceWatchdog)
            quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
            quickTriggerConfirmRunnable = null
            stopResultWatchdog?.let { mainHandler.removeCallbacks(it) }
            stopResultWatchdog = null
            if (isListening) {
                try {
                    speechRecognizer?.stopListening()
                    _state.value = VoiceState.Processing("Đang phân tích...")
                    val watchdog = Runnable {
                        if (isDestroyed || hasDispatchedResult) return@Runnable
                        isListening = false
                        val fallback = lastPartialMatches
                        lastPartialMatches = emptyList()
                        if (fallback.isNotEmpty()) {
                            hasDispatchedResult = true
                            this@VoiceAssistantManager.onResult(fallback.first().trim(), fallback)
                        } else {
                            abandonAudioDucking()
                            _state.value = VoiceState.Idle
                        }
                    }
                    stopResultWatchdog = watchdog
                    mainHandler.postDelayed(watchdog, 3500L)
                } catch (e: Exception) {
                    isListening = false
                    Log.e(TAG, "Lỗi dừng nhận diện giọng nói", e)
                }
            }
        }
    }

    fun cancel() {
        mainHandler.post {
            abandonAudioDucking()
            resetRunnable?.let { mainHandler.removeCallbacks(it) }
            quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
            quickTriggerConfirmRunnable = null
            stopResultWatchdog?.let { mainHandler.removeCallbacks(it) }
            stopResultWatchdog = null
            mainHandler.removeCallbacks(silenceWatchdog)
            isListening = false
            try {
                speechRecognizer?.cancel()
            } catch (_: Exception) {}
            _state.value = VoiceState.Idle
        }
    }

    fun reportProcessing(message: String) {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed) return@post
            resetRunnable?.let { mainHandler.removeCallbacks(it) }
            isListening = false
            _state.value = VoiceState.Processing(message)
        }
    }

    fun reportSuccess(message: String) {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed) return@post
            isListening = false
            _state.value = VoiceState.Success(message)
            scheduleReset(1600)
        }
    }

    /**
     * Tiếp nhận câu lệnh từ thiết bị ngoại vi qua LAN (Voice Puck ESP32 / Samsung Remote)
     */
    fun submitExternalResult(text: String) {
        val trimmed = text.trim()
        if (trimmed.isNotBlank() && !isDestroyed) {
            mainHandler.post {
                if (isDestroyed) return@post
                isListening = false
                hasDispatchedResult = true
                _state.value = VoiceState.Processing(trimmed)
                onResult(trimmed, listOf(trimmed))
            }
        }
    }

    fun reportError(message: String) {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed) return@post
            isListening = false
            _state.value = VoiceState.Error(message)
            scheduleReset(2500)
        }
    }

    private fun scheduleReset(delayMs: Long) {
        if (isDestroyed) return
        resetRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (isDestroyed) return@Runnable
            abandonAudioDucking()
            _state.value = VoiceState.Idle
        }
        resetRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    fun destroy() {
        isDestroyed = true
        hasDispatchedResult = true
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            abandonAudioDucking()
            resetRunnable = null
            quickTriggerConfirmRunnable = null
            stopResultWatchdog = null
            isListening = false
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = null
            _state.value = VoiceState.Idle
        }
    }

    private fun createListener(): RecognitionListener {
        return object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (isDestroyed) return
                Log.d(TAG, "onReadyForSpeech")
                _state.value = VoiceState.Listening(0f)
            }

            override fun onBeginningOfSpeech() {
                if (isDestroyed) return
                Log.d(TAG, "onBeginningOfSpeech")
                mainHandler.removeCallbacks(silenceWatchdog)
                _state.value = VoiceState.Listening(5f)
            }

            override fun onRmsChanged(rmsdB: Float) {
                // Giữ trạng thái ổn định, không re-emit làm rung giật giao diện (Anti-Jitter)
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                if (isDestroyed) return
                Log.d(TAG, "onEndOfSpeech")
                mainHandler.removeCallbacks(silenceWatchdog)
                isListening = false
                _state.value = VoiceState.Processing("Đang xử lý khẩu lệnh...")
            }

            override fun onError(error: Int) {
                if (isDestroyed || hasDispatchedResult) {
                    Log.d(TAG, "Ignoring onError($error) because destroyed or result already dispatched.")
                    return
                }
                Log.w(TAG, "RecognitionListener onError: $error, lastPartial=$lastPartialMatches")
                mainHandler.removeCallbacks(silenceWatchdog)
                stopResultWatchdog?.let { mainHandler.removeCallbacks(it) }
                stopResultWatchdog = null
                isListening = false
                if ((error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) &&
                    !hasDispatchedResult && lastPartialMatches.isNotEmpty()
                ) {
                    val fallback = lastPartialMatches
                    hasDispatchedResult = true
                    lastPartialMatches = emptyList()
                    Log.d(TAG, "Fallback to lastPartialMatches onError($error): ${fallback.firstOrNull()}")
                    this@VoiceAssistantManager.onResult(fallback.first().trim(), fallback)
                    return
                }
                if (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_SERVER) {
                    try {
                        speechRecognizer?.destroy()
                    } catch (_: Exception) {}
                    speechRecognizer = null
                }
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "Chưa nghe rõ khẩu lệnh. Bấm mic và nói lại nhé!"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Hết thời gian chờ giọng nói."
                    SpeechRecognizer.ERROR_AUDIO -> "Lỗi thu âm từ micro remote."
                    SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Hệ thống đang bận. Bấm mic thử lại."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Lỗi mạng khi nhận diện giọng nói."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Chưa cấp quyền Micro cho DuyTV."
                    else -> "Chưa nhận diện được ($error)"
                }
                _state.value = VoiceState.Error(msg)
                scheduleReset(2500)
            }

            override fun onResults(results: Bundle?) {
                if (isDestroyed) return
                mainHandler.removeCallbacks(silenceWatchdog)
                quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
                quickTriggerConfirmRunnable = null
                stopResultWatchdog?.let { mainHandler.removeCallbacks(it) }
                stopResultWatchdog = null
                isListening = false
                if (hasDispatchedResult) return
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                // Kết hợp kết quả cuối + partial tốt nhất để lattice rescoring chọn chuẩn kể cả khi STT cuối rơi từ
                val mergedCandidates = buildList<String> {
                    for (m in matches) {
                        val t = m.trim()
                        if (t.isNotBlank() && none { it.equals(t, ignoreCase = true) }) add(t)
                    }
                    for (p in lastPartialMatches) {
                        val t = p.trim()
                        if (t.isNotBlank() && none { it.equals(t, ignoreCase = true) }) add(t)
                    }
                }
                val bestMatch = mergedCandidates.firstOrNull()
                Log.d(TAG, "onResults: bestMatch=$bestMatch, merged=$mergedCandidates")
                lastPartialMatches = emptyList()
                if (!bestMatch.isNullOrBlank()) {
                    hasDispatchedResult = true
                    this@VoiceAssistantManager.onResult(bestMatch, mergedCandidates)
                } else {
                    _state.value = VoiceState.Error("Chưa nghe rõ khẩu lệnh. Hãy thử lại!")
                    scheduleReset(2200)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (isDestroyed || hasDispatchedResult) return
                val partialMatches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                val partial = partialMatches.firstOrNull()?.trim()
                if (!partial.isNullOrBlank()) {
                    lastPartialMatches = partialMatches
                    _state.value = VoiceState.Processing(partial)
                    quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
                    quickTriggerConfirmRunnable = null

                    // Zero-Latency Ear-Trigger thông minh:
                    // - Lệnh dứt khoát không nối tiếp ("dừng", "vtv3", "htv7", "tắt tiếng"...) -> kích hoạt ngay 0ms.
                    // - Lệnh có thể nối tiếp (âm lượng, YouTube, kênh 1 chữ số SCTV1->SCTV14 / VTV1->VTV10 / kênh 1..9, bóng đá) -> chờ ngắn 450-850ms để không cắt giữa câu!
                    if (VoiceCommandParser.isQuickTriggerCommand(partial)) {
                        val normP = VoiceCommandParser.normalizeQuery(partial)
                        val isVolumePrefix = normP.startsWith("tăng âm") || normP.startsWith("giảm âm") ||
                            normP.startsWith("tăng loa") || normP.startsWith("giảm loa") ||
                            normP == "to hơn" || normP == "to lên" || normP == "lớn hơn" ||
                            normP == "nhỏ hơn" || normP == "nhỏ lại" || normP == "nhỏ xuống"
                        val isYoutubePrefix = normP == "youtube" || normP == "mở youtube" || normP == "bật youtube" || normP == "vào youtube"
                        val isExtendableChannelOrTopic = Regex("""(?:sctv\s*[12]|vtv\s*1|(?:kênh|đài|số)\s*[1-9])$""").containsMatchIn(normP) ||
                            normP.endsWith("bóng đá") || normP.endsWith("thời sự") || normP.endsWith("tin tức")
                        if (isVolumePrefix || isYoutubePrefix || isExtendableChannelOrTopic) {
                            val waitMs = when {
                                isVolumePrefix -> 850L
                                isExtendableChannelOrTopic -> 650L
                                else -> 450L
                            }
                            val confirm = Runnable {
                                if (!isDestroyed && !hasDispatchedResult && isListening) {
                                    mainHandler.removeCallbacks(silenceWatchdog)
                                    isListening = false
                                    hasDispatchedResult = true
                                    try { speechRecognizer?.stopListening() } catch (_: Exception) {}
                                    this@VoiceAssistantManager.onResult(partial, partialMatches)
                                }
                            }
                            quickTriggerConfirmRunnable = confirm
                            mainHandler.postDelayed(confirm, waitMs)
                            return
                        }
                        Log.d(TAG, "Quick command matched onPartialResults: $partial -> Fast execute 0ms!")
                        mainHandler.removeCallbacks(silenceWatchdog)
                        isListening = false
                        hasDispatchedResult = true
                        try {
                            speechRecognizer?.stopListening()
                        } catch (_: Exception) {}
                        this@VoiceAssistantManager.onResult(partial, partialMatches)
                        return
                    }

                    // Tự động chốt lệnh (1150ms cho lệnh ngắn, 1750ms cho câu tìm phim/nhạc dài để remote Bluetooth không cắt giữa chừng)
                    val lowPartial = partial.trim().lowercase()
                    val wordCount = lowPartial.split(Regex("\\s+")).count { it.isNotBlank() }
                    val isLongSearchPrefix = lowPartial.startsWith("mở phim") ||
                        lowPartial.startsWith("tìm phim") ||
                        lowPartial.startsWith("xem phim") ||
                        lowPartial.startsWith("bật phim") ||
                        lowPartial.startsWith("mở nhạc") ||
                        lowPartial.startsWith("tìm ") ||
                        lowPartial.contains("youtube") ||
                        lowPartial.contains("karaoke")
                    val silenceDelayMs = if (!isLongSearchPrefix && wordCount in 1..4) 1150L else 1750L
                    mainHandler.removeCallbacks(silenceWatchdog)
                    mainHandler.postDelayed(silenceWatchdog, silenceDelayMs)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        }
    }
}
