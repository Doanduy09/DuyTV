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

    private var isListening = false
    private var hasDispatchedResult = false
    private var lastPartialMatches: List<String> = emptyList()
    private var resetRunnable: Runnable? = null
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
            Log.d(TAG, "Silence watchdog triggered (1300ms sau khi nói) -> gọi stopListening()")
            stopListening()
        }
    }

    fun isAvailable(): Boolean {
        return SpeechRecognizer.isRecognitionAvailable(context)
    }

    fun startListening() {
        mainHandler.post {
            Log.d(TAG, "startListening invoked. isListening=$isListening, available=${isAvailable()}")
            if (isListening) {
                Log.d(TAG, "startListening: already listening, skipping redundant invocation.")
                return@post
            }

            // Hủy lịch reset và silence watchdog trước đó
            resetRunnable?.let { mainHandler.removeCallbacks(it) }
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
                    speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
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
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 800)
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
        mainHandler.post {
            mainHandler.removeCallbacks(silenceWatchdog)
            if (isListening) {
                try {
                    speechRecognizer?.stopListening()
                    _state.value = VoiceState.Processing("Đang phân tích...")
                } catch (e: Exception) {
                    Log.e(TAG, "Lỗi dừng nhận diện giọng nói", e)
                }
            }
        }
    }

    fun cancel() {
        mainHandler.post {
            abandonAudioDucking()
            resetRunnable?.let { mainHandler.removeCallbacks(it) }
            mainHandler.removeCallbacks(silenceWatchdog)
            isListening = false
            try {
                speechRecognizer?.cancel()
            } catch (_: Exception) {}
            _state.value = VoiceState.Idle
        }
    }

    fun reportProcessing(message: String) {
        mainHandler.post {
            resetRunnable?.let { mainHandler.removeCallbacks(it) }
            isListening = false
            _state.value = VoiceState.Processing(message)
        }
    }

    fun reportSuccess(message: String) {
        mainHandler.post {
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
        if (trimmed.isNotBlank()) {
            mainHandler.post {
                isListening = false
                _state.value = VoiceState.Success(trimmed)
                onResult(trimmed, listOf(trimmed))
                scheduleReset(1600)
            }
        }
    }

    fun reportError(message: String) {
        mainHandler.post {
            isListening = false
            _state.value = VoiceState.Error(message)
            scheduleReset(2500)
        }
    }

    private fun scheduleReset(delayMs: Long) {
        resetRunnable?.let { mainHandler.removeCallbacks(it) }
        resetRunnable = Runnable {
            abandonAudioDucking()
            _state.value = VoiceState.Idle
        }
        mainHandler.postDelayed(resetRunnable!!, delayMs)
    }

    fun destroy() {
        mainHandler.post {
            abandonAudioDucking()
            resetRunnable?.let { mainHandler.removeCallbacks(it) }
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
                Log.d(TAG, "onReadyForSpeech")
                _state.value = VoiceState.Listening(0f)
            }

            override fun onBeginningOfSpeech() {
                Log.d(TAG, "onBeginningOfSpeech")
                mainHandler.removeCallbacks(silenceWatchdog)
                _state.value = VoiceState.Listening(5f)
            }

            override fun onRmsChanged(rmsdB: Float) {
                // Giữ trạng thái ổn định, không re-emit làm rung giật giao diện (Anti-Jitter)
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                Log.d(TAG, "onEndOfSpeech")
                mainHandler.removeCallbacks(silenceWatchdog)
                isListening = false
                _state.value = VoiceState.Processing("Đang xử lý khẩu lệnh...")
            }

            override fun onError(error: Int) {
                if (hasDispatchedResult) {
                    Log.d(TAG, "Ignoring onError($error) because result was already dispatched.")
                    return
                }
                Log.w(TAG, "RecognitionListener onError: $error, lastPartial=$lastPartialMatches")
                mainHandler.removeCallbacks(silenceWatchdog)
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
                    SpeechRecognizer.ERROR_CLIENT -> "Hệ thống bận. Bấm mic thử lại."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Lỗi mạng khi nhận diện giọng nói."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Chưa cấp quyền Micro cho DuyTV."
                    else -> "Chưa nhận diện được ($error)"
                }
                _state.value = VoiceState.Error(msg)
                scheduleReset(2500)
            }

            override fun onResults(results: Bundle?) {
                mainHandler.removeCallbacks(silenceWatchdog)
                isListening = false
                if (hasDispatchedResult) return
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                val effectiveMatches = if (matches.firstOrNull()?.isNotBlank() == true) matches else lastPartialMatches
                val bestMatch = effectiveMatches.firstOrNull()?.trim()
                Log.d(TAG, "onResults: bestMatch=$bestMatch, matches=$matches, partialFallback=$lastPartialMatches")
                lastPartialMatches = emptyList()
                if (!bestMatch.isNullOrBlank()) {
                    hasDispatchedResult = true
                    this@VoiceAssistantManager.onResult(bestMatch, effectiveMatches)
                } else {
                    _state.value = VoiceState.Error("Chưa nghe rõ khẩu lệnh. Hãy thử lại!")
                    scheduleReset(2200)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (hasDispatchedResult) return
                val partialMatches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: arrayListOf()
                val partial = partialMatches.firstOrNull()?.trim()
                if (!partial.isNullOrBlank()) {
                    lastPartialMatches = partialMatches
                    _state.value = VoiceState.Processing(partial)

                    // Zero-Latency Ear-Trigger: Khớp khẩu lệnh nhanh dứt khoát -> Kích hoạt ngay 0ms!
                    if (VoiceCommandParser.isQuickTriggerCommand(partial)) {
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

                    // Tự động chốt lệnh nhanh (900ms cho lệnh ngắn rõ nghĩa, 1300ms cho câu tìm phim dài)
                    val lowPartial = partial.trim().lowercase()
                    val wordCount = lowPartial.split(Regex("\\s+")).count { it.isNotBlank() }
                    val isMovieSearchPrefix = lowPartial.startsWith("mở phim") ||
                        lowPartial.startsWith("tìm phim") ||
                        lowPartial.startsWith("xem phim") ||
                        lowPartial.startsWith("bật phim")
                    val silenceDelayMs = if (!isMovieSearchPrefix && wordCount in 1..4) 900L else 1300L
                    mainHandler.removeCallbacks(silenceWatchdog)
                    mainHandler.postDelayed(silenceWatchdog, silenceDelayMs)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        }
    }
}
