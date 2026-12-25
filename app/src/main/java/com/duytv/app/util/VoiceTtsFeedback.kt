package com.duytv.app.util

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Trợ lý phản hồi giọng nói tiếng Việt tự nhiên (Voice TTS Feedback) cho TV.
 * Tích hợp tự động Audio Ducking, không chặn luồng giao diện, giải phóng bộ nhớ sạch sẽ.
 */
class VoiceTtsFeedback(private val context: Context) {
    companion object {
        private const val TAG = "VoiceTtsFeedback"

        internal fun isQuietNightHour(hour: Int): Boolean = hour >= 22 || hour < 6

        fun shouldSuppressLoudTts(
            context: Context,
            text: String,
            hour: Int = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        ): Boolean {
            if (text.contains("🚨") || text.contains("cảnh báo", ignoreCase = true)) return false
            if (!isQuietNightHour(hour)) return false
            val quiet = context.applicationContext
                .getSharedPreferences("duytv_esp32_prefs", Context.MODE_PRIVATE)
                .getBoolean(Esp32HardwareBridge.KEY_NIGHT_QUIET_TTS, true)
            return quiet
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var tts: TextToSpeech? = null
    @Volatile
    private var isReady = false
    @Volatile
    private var isDestroyed = false
    private val utteranceCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val activeCallbacks = java.util.concurrent.ConcurrentHashMap<String, Pair<(() -> Unit)?, (() -> Unit)?>>()
    @Volatile
    private var pendingSpeech: Triple<String, (() -> Unit)?, (() -> Unit)?>? = null

    init {
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (isDestroyed) {
                    try { tts?.shutdown() } catch (_: Exception) {}
                    tts = null
                    return@TextToSpeech
                }
                if (status == TextToSpeech.SUCCESS) {
                    val localeVi = Locale.forLanguageTag("vi-VN")
                    val result = tts?.setLanguage(localeVi)
                    if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                        Log.w(TAG, "Ngôn ngữ vi-VN chưa cài đặt hoàn thiện, dùng default Locale")
                        tts?.setLanguage(Locale.getDefault())
                    }
                    tts?.setPitch(1.02f)
                    tts?.setSpeechRate(1.08f)
                    tts?.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {
                            val cb = id?.let { activeCallbacks[it] } ?: return
                            mainHandler.post { cb.first?.invoke() }
                        }

                        override fun onDone(id: String?) {
                            val cb = id?.let { activeCallbacks.remove(it) } ?: return
                            mainHandler.post { cb.second?.invoke() }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) {
                            val cb = id?.let { activeCallbacks.remove(it) } ?: return
                            mainHandler.post { cb.second?.invoke() }
                        }

                        override fun onStop(id: String?, interrupted: Boolean) {
                            val cb = id?.let { activeCallbacks.remove(it) } ?: return
                            mainHandler.post { cb.second?.invoke() }
                        }
                    })
                    isReady = true
                    Log.d(TAG, "TextToSpeech initialized successfully")
                    val queued = pendingSpeech
                    pendingSpeech = null
                    if (queued != null) {
                        speak(queued.first, queued.second, queued.third)
                    }
                } else {
                    Log.w(TAG, "TextToSpeech init status: $status")
                    val queued = pendingSpeech
                    pendingSpeech = null
                    queued?.third?.let { done -> mainHandler.post { done() } }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lỗi khởi tạo TextToSpeech", e)
        }
    }

    fun speak(
        text: String,
        onStart: (() -> Unit)? = null,
        onDone: (() -> Unit)? = null
    ) {
        if (isDestroyed || text.isBlank()) {
            onDone?.invoke()
            return
        }
        if (shouldSuppressLoudTts(context, text)) {
            mainHandler.post {
                onStart?.invoke()
                onDone?.invoke()
            }
            return
        }
        if (!isReady || tts == null) {
            // Chờ engine TextToSpeech khởi tạo xong (tránh rớt câu phản hồi đầu tiên khi cold start)
            pendingSpeech?.third?.let { prevDone -> mainHandler.post { prevDone() } }
            pendingSpeech = Triple(text, onStart, onDone)
            return
        }

        mainHandler.post {
            if (isDestroyed) {
                onDone?.invoke()
                return@post
            }
            try {
                val utteranceId = "duytv_tts_${utteranceCounter.incrementAndGet()}"
                activeCallbacks[utteranceId] = onStart to onDone
                val speakResult = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
                if (speakResult != TextToSpeech.SUCCESS) {
                    activeCallbacks.remove(utteranceId)
                    onDone?.invoke()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Lỗi khi phát giọng nói TTS", e)
                onDone?.invoke()
            }
        }
    }

    fun stop() {
        pendingSpeech = null
        mainHandler.post {
            try {
                tts?.stop()
            } catch (_: Exception) {}
        }
    }

    fun destroy() {
        isDestroyed = true
        isReady = false
        pendingSpeech = null
        activeCallbacks.clear()
        mainHandler.removeCallbacksAndMessages(null)
        mainHandler.post {
            try {
                tts?.stop()
                tts?.shutdown()
                tts = null
            } catch (_: Exception) {}
        }
    }
}
