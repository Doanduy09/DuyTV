package com.duytv.app.util

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class VoiceDiagSnapshot(
    val lastEvent: String = "idle",
    val lastError: Int = 0,
    val lastMaxRmsDb: Float = 0f,
    val externalStt: String = "",
    val sessionCount: Long = 0L,
    val lastTranscript: String = "",
    val lastKeyCode: Int = 0,
    val lastScanCode: Int = 0
)

sealed class VoiceState {
    object Idle : VoiceState()
    data class Listening(val rmsDb: Float = 0f, val partialText: String = "") : VoiceState()
    data class Processing(val partialText: String = "") : VoiceState()
    data class Success(val message: String) : VoiceState()
    data class Error(val message: String) : VoiceState()
}

class VoiceAssistantManager(
    private val context: Context,
    private val onBeforeStartListening: (() -> Unit)? = null,
    private val onResult: VoiceAssistantManager.(String, List<String>) -> Unit
) {
    companion object {
        private const val TAG = "VoiceAssistantManager"
        // [VERIFIED-GOLDEN: VoiceRecognizerExtras | 2026-12-17 | DO NOT LOWER BELOW 3000L ON TV]
        // Google TV Katniss dùng EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS làm ngưỡng đóng micro;
        // giá trị quá nhỏ (600ms) cắt micro trước khi người dùng kịp nói sau tiếng beep 300ms.
        // Phản hồi 0ms đã được đảm bảo bởi VoiceCommandParser.evaluatePartialDispatch() ngay khi nói.
        internal const val COMPLETE_SILENCE_MS = 2000L
        internal const val POSSIBLY_COMPLETE_SILENCE_MS = 1500L
        internal const val MINIMUM_SPEECH_MS = 3500L
        internal const val NO_SPEECH_WATCHDOG_MS = 6000L
        internal const val HARD_SESSION_CAP_MS = 12000L
        internal const val TRIGGER_DEBOUNCE_MS = 400L
        private const val SHORT_SILENCE_WATCHDOG_MS = 1150L
        private const val LONG_SEARCH_SILENCE_WATCHDOG_MS = 1550L
        private const val STOP_RESULT_WATCHDOG_MS = 750L
        private const val SUCCESS_RESET_MS = 1100L
        private const val UNSTABLE_TEXT_EXTRA = "android.speech.extra.UNSTABLE_TEXT"
        private const val SPEECH_ACTIVE_RMS_THRESHOLD_DB = 5.5f
        private const val MAX_RMS_DEFERRALS = 2
        private const val RMS_ACTIVE_WINDOW_MS = 220L
        private const val RMS_DEFER_STEP_MS = 200L

        internal fun buildRecognitionIntent(callingPackage: String): Intent {
            return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, callingPackage)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 8)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, COMPLETE_SILENCE_MS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, POSSIBLY_COMPLETE_SILENCE_MS)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, MINIMUM_SPEECH_MS)
            }
        }
        // [/VERIFIED-GOLDEN]
        private val latestDiagRef = AtomicReference(VoiceDiagSnapshot())

        fun getLatestDiagSnapshot(): VoiceDiagSnapshot = latestDiagRef.get()

        fun updateDiag(
            lastEvent: String? = null,
            lastError: Int? = null,
            lastMaxRmsDb: Float? = null,
            externalStt: String? = null,
            incrementSession: Boolean = false,
            lastTranscript: String? = null,
            lastKeyCode: Int? = null,
            lastScanCode: Int? = null
        ) {
            while (true) {
                val cur = latestDiagRef.get()
                val next = cur.copy(
                    lastEvent = lastEvent ?: cur.lastEvent,
                    lastError = lastError ?: cur.lastError,
                    lastMaxRmsDb = lastMaxRmsDb ?: cur.lastMaxRmsDb,
                    externalStt = externalStt ?: cur.externalStt,
                    sessionCount = if (incrementSession) cur.sessionCount + 1L else cur.sessionCount,
                    lastTranscript = lastTranscript ?: cur.lastTranscript,
                    lastKeyCode = lastKeyCode ?: cur.lastKeyCode,
                    lastScanCode = lastScanCode ?: cur.lastScanCode
                )
                if (latestDiagRef.compareAndSet(cur, next)) return
            }
        }

        internal fun mergePartialTranscript(
            stableList: List<String>,
            unstableRaw: String?
        ): Pair<String, List<String>> {
            val cleanedStable = stableList.map { it.trim() }.filter { it.isNotBlank() }
            val stable = cleanedStable.firstOrNull().orEmpty()
            val unstable = unstableRaw?.trim().orEmpty()
            val combined = when {
                unstable.isEmpty() -> stable
                stable.isEmpty() -> unstable
                stable.endsWith(unstable, ignoreCase = true) -> stable
                unstable.startsWith(stable, ignoreCase = true) -> unstable
                else -> "$stable $unstable".trim()
            }
            val merged = buildList {
                if (combined.isNotBlank()) add(combined)
                for (item in cleanedStable) {
                    if (none { it.equals(item, ignoreCase = true) }) add(item)
                }
            }
            return combined to merged
        }

        private fun extractPartialFromBundle(bundle: Bundle?): Triple<String, String, List<String>> {
            if (bundle == null) return Triple("", "", emptyList())
            val stableList = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: emptyList()
            val unstableRaw = try {
                @Suppress("DEPRECATION")
                when (val raw = bundle.get(UNSTABLE_TEXT_EXTRA)) {
                    is List<*> -> raw.firstOrNull { it is CharSequence && it.toString().isNotBlank() }?.toString().orEmpty()
                    is CharSequence -> raw.toString()
                    else -> ""
                }
            } catch (_: Exception) {
                ""
            }.trim()
            val (combined, merged) = mergePartialTranscript(stableList, unstableRaw)
            return Triple(combined, unstableRaw, merged)
        }

        internal fun shouldStopOnKeyUp(
            downAtMs: Long,
            upAtMs: Long,
            isCurrentlyListening: Boolean,
            hasCapturedSpeech: Boolean
        ): Boolean {
            if (!isCurrentlyListening || downAtMs <= 0L || upAtMs < downAtMs) return false
            val heldMs = upAtMs - downAtMs
            return heldMs >= 1600L && hasCapturedSpeech
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private val _state = MutableStateFlow<VoiceState>(VoiceState.Idle)
    val state: StateFlow<VoiceState> = _state.asStateFlow()

    @Volatile
    private var isDestroyed = false
    @Volatile
    private var isListening = false
    private var activeSessionId = 0L
    private var hasDispatchedResult = false
    private var isRecognizerDirty = false
    private var hasBegunSpeechInSession = false
    private var sessionMaxRmsDb = 0f
    private var sessionRetryCount = 0
    private var sessionTriggerElapsedMs = 0L
    private var lastPartialMatches: List<String> = emptyList()
    private var lastPartialText: String = ""
    private var lastUnstableText: String = ""
    private var lastSpeechRmsAtMs: Long = 0L
    private var rmsDeferCount: Int = 0
    private var resetRunnable: Runnable? = null
    private var quickTriggerConfirmRunnable: Runnable? = null
    private var stopResultWatchdog: Runnable? = null
    private var silenceWatchdogRunnable: Runnable? = null
    private var noSpeechWatchdogRunnable: Runnable? = null
    private var errorRetryRunnable: Runnable? = null
    private var hardSessionCapRunnable: Runnable? = null
    private var lastStartTriggerAtMs: Long = 0L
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

    private fun clearPendingTimers() {
        resetRunnable?.let { mainHandler.removeCallbacks(it) }
        resetRunnable = null
        quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
        quickTriggerConfirmRunnable = null
        stopResultWatchdog?.let { mainHandler.removeCallbacks(it) }
        stopResultWatchdog = null
        silenceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        silenceWatchdogRunnable = null
        noSpeechWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        noSpeechWatchdogRunnable = null
        errorRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        errorRetryRunnable = null
        hardSessionCapRunnable?.let { mainHandler.removeCallbacks(it) }
        hardSessionCapRunnable = null
    }

    private fun isPrivateDnsActiveOnDefaultNetwork(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val network = cm?.activeNetwork ?: return false
            val lp = cm.getLinkProperties(network) ?: return false
            lp.isPrivateDnsActive
        } catch (_: Exception) {
            false
        }
    }

    private fun createFreshSpeechRecognizer(sessionId: Long): SpeechRecognizer {
        // Ưu tiên chọn RecognitionService nền khác DuyTV (Google/Katniss STT) để tránh tự đệ quy
        // khi DuyTV đã thay thế Google Voice làm VoiceInteractionService (ROLE_ASSISTANT) mặc định!
        val externalStt = com.duytv.app.service.AssistantRoleHelper.resolveExternalRecognitionComponent(context)
        updateDiag(externalStt = externalStt?.flattenToShortString() ?: "none")
        isRecognizerDirty = false
        return (if (externalStt != null) {
            SpeechRecognizer.createSpeechRecognizer(context, externalStt)
        } else {
            SpeechRecognizer.createSpeechRecognizer(context)
        }).apply {
            setRecognitionListener(createListener(sessionId))
        }
    }

    private fun hasRecordAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    fun shouldStopOnPushToTalkRelease(downAtMs: Long, upAtMs: Long): Boolean {
        return shouldStopOnKeyUp(
            downAtMs = downAtMs,
            upAtMs = upAtMs,
            isCurrentlyListening = isListening && _state.value is VoiceState.Listening,
            hasCapturedSpeech = hasBegunSpeechInSession || lastPartialText.isNotBlank()
        )
    }

    /**
     * Khởi tạo ấm SpeechRecognizer ở nền (Main Thread) khi đã có quyền RECORD_AUDIO giúp bấm nút Micro lần đầu phản hồi tức thì.
     */
    fun warmUp() {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed || speechRecognizer != null || !hasRecordAudioPermission() || !isAvailable()) return@post
            try {
                speechRecognizer = createFreshSpeechRecognizer(activeSessionId)
                Log.d(TAG, "SpeechRecognizer pre-warmed successfully")
            } catch (e: Exception) {
                Log.w(TAG, "SpeechRecognizer warmUp skipped: ${e.message}")
            }
        }
    }

    fun isAvailable(): Boolean {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) return false
        return com.duytv.app.service.AssistantRoleHelper.resolveExternalRecognitionComponent(context) != null
    }

    /**
     * Cho phép kích hoạt phiên lắng nghe mới ngay cả khi đang hiển thị toast Success/Error (không khóa 1.6s giữa 2 lệnh liên tiếp).
     */
    fun canAcceptNewTrigger(): Boolean {
        return !isDestroyed && !isListening
    }

    fun startListening() {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed) return@post
            if (isListening) {
                Log.d(TAG, "startListening: already listening, skipping redundant invocation.")
                return@post
            }
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastStartTriggerAtMs < TRIGGER_DEBOUNCE_MS) {
                Log.d(TAG, "startListening: debounced rapid trigger (${nowMs - lastStartTriggerAtMs}ms)")
                return@post
            }
            lastStartTriggerAtMs = nowMs
            sessionRetryCount = 0
            sessionTriggerElapsedMs = nowMs
            startListeningInternal(isAutoRetry = false)
        }
    }

    private fun startListeningInternal(isAutoRetry: Boolean) {
        if (isDestroyed) return
        Log.d(TAG, "startListeningInternal invoked. isAutoRetry=$isAutoRetry, available=${isAvailable()}")
        if (!hasRecordAudioPermission()) {
            updateDiag(lastEvent = "missing_record_audio_perm", lastError = SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, incrementSession = !isAutoRetry)
            com.duytv.app.MainActivity.requestRecordAudioPermissionFromForeground()
            _state.value = VoiceState.Error("Chưa cấp quyền Micro cho DuyTV — Hãy bấm Cho phép (Allow) trên màn hình!")
            scheduleReset(3200)
            return
        }

        // Ngắt TTS đang đọc (nếu có) trước khi mở micro để tránh âm TV lọt ngược vào micro
        try {
            onBeforeStartListening?.invoke()
        } catch (_: Exception) {}

        // Tăng sessionId đơn điệu để vô hiệu hóa mọi callback/onError trễ của phiên trước (Red-Team Race Guard)
        activeSessionId++
        val sessionId = activeSessionId
        clearPendingTimers()
        lastPartialMatches = emptyList()
        lastPartialText = ""
        lastUnstableText = ""
        lastSpeechRmsAtMs = 0L
        rmsDeferCount = 0
        hasDispatchedResult = false
        hasBegunSpeechInSession = false
        sessionMaxRmsDb = 0f
        updateDiag(
            lastEvent = if (isAutoRetry) "retry_start" else "starting",
            lastError = 0,
            lastMaxRmsDb = 0f,
            incrementSession = !isAutoRetry,
            lastTranscript = if (isAutoRetry) null else ""
        )

        if (!isAvailable()) {
            if (DirectMicVoiceFallback.canUseDirectMicFallback(context)) {
                isListening = true
                _state.value = VoiceState.Listening(0f)
                requestAudioDucking()
                updateDiag(lastEvent = "direct_mic_fallback", externalStt = "direct_mic")
                DirectMicVoiceFallback.recordAndTranscribeAsync(
                    context = context,
                    onRmsDb = { db ->
                        if (db > sessionMaxRmsDb) {
                            sessionMaxRmsDb = db
                            updateDiag(lastMaxRmsDb = db)
                        }
                        mainHandler.post {
                            if (!isDestroyed && sessionId == activeSessionId && isListening) {
                                _state.value = VoiceState.Listening(db)
                            }
                        }
                    },
                    onProcessing = {
                        mainHandler.post {
                            if (!isDestroyed && sessionId == activeSessionId) {
                                isListening = false
                                updateDiag(lastEvent = "direct_mic_processing")
                                _state.value = VoiceState.Processing("Đang dịch giọng nói không GMS...")
                            }
                        }
                    },
                    onTranscript = { text ->
                        mainHandler.post {
                            if (!isDestroyed && sessionId == activeSessionId && !hasDispatchedResult) {
                                hasDispatchedResult = true
                                isListening = false
                                abandonAudioDucking()
                                updateDiag(lastEvent = "direct_mic_result")
                                this@VoiceAssistantManager.onResult(text, listOf(text))
                            }
                        }
                    },
                    onError = { msg ->
                        mainHandler.post {
                            if (!isDestroyed && sessionId == activeSessionId) {
                                isListening = false
                                abandonAudioDucking()
                                updateDiag(lastEvent = "direct_mic_error")
                                _state.value = VoiceState.Error(msg)
                                scheduleReset(2800)
                            }
                        }
                    }
                )
                return
            }
            updateDiag(lastEvent = "no_stt_available")
            _state.value = VoiceState.Error("Hệ thống nhận diện giọng nói chưa sẵn sàng trên thiết bị")
            scheduleReset(2500)
            return
        }

        try {
            // Khôi phục tái sử dụng ấm SpeechRecognizer như v2.16.60 (0ms bind, không mất âm tiết đầu!)
            // Chỉ gọi cancel() khi phiên trước còn dơ (chưa kết thúc sạch qua onResults).
            if (speechRecognizer == null) {
                speechRecognizer = createFreshSpeechRecognizer(sessionId)
            } else {
                try {
                    if (isRecognizerDirty) {
                        speechRecognizer?.cancel()
                    }
                    speechRecognizer?.setRecognitionListener(createListener(sessionId))
                } catch (_: Exception) {
                    try { speechRecognizer?.destroy() } catch (_: Exception) {}
                    speechRecognizer = createFreshSpeechRecognizer(sessionId)
                }
            }

            val intent = buildRecognitionIntent(context.packageName)

            // Duck âm thanh TV ngay 0ms TRƯỚC startListening để tiếng HTV7/phim không lọt vào micro remote!
            requestAudioDucking()
            isRecognizerDirty = true
            try {
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                try { speechRecognizer?.destroy() } catch (_: Exception) {}
                speechRecognizer = createFreshSpeechRecognizer(sessionId)
                isRecognizerDirty = true
                speechRecognizer?.startListening(intent)
            }
            isListening = true
            _state.value = VoiceState.Listening(0f)

            val cap = Runnable {
                if (!isDestroyed && sessionId == activeSessionId && isListening && !hasDispatchedResult) {
                    Log.w(TAG, "Hard session cap (${HARD_SESSION_CAP_MS}ms, session=$sessionId) -> stopListening()")
                    stopListening()
                }
            }
            hardSessionCapRunnable = cap
            mainHandler.postDelayed(cap, HARD_SESSION_CAP_MS)
            Log.d(TAG, "speechRecognizer.startListening started successfully (session=$sessionId)")
        } catch (e: Exception) {
            abandonAudioDucking()
            updateDiag(lastEvent = "start_exception")
            Log.e(TAG, "Lỗi khi bắt đầu nhận diện giọng nói", e)
            _state.value = VoiceState.Error("Không thể kích hoạt micro: ${e.message}")
            isListening = false
            scheduleReset(2500)
        }
    }

    fun stopListening() {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed) return@post
            val sessionId = activeSessionId
            silenceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
            silenceWatchdogRunnable = null
            quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
            quickTriggerConfirmRunnable = null
            stopResultWatchdog?.let { mainHandler.removeCallbacks(it) }
            stopResultWatchdog = null
            if (isListening) {
                try {
                    speechRecognizer?.stopListening()
                    _state.value = VoiceState.Processing(lastPartialText.ifBlank { "Đang phân tích..." })
                    val watchdog = Runnable {
                        if (isDestroyed || sessionId != activeSessionId || hasDispatchedResult) return@Runnable
                        isListening = false
                        val fallback = lastPartialMatches
                        lastPartialMatches = emptyList()
                        lastPartialText = ""
                        lastUnstableText = ""
                        if (fallback.isNotEmpty()) {
                            hasDispatchedResult = true
                            val best = fallback.first().trim()
                            updateDiag(lastEvent = "stop_fallback", lastTranscript = best)
                            try { speechRecognizer?.cancel() } catch (_: Exception) {}
                            this@VoiceAssistantManager.onResult(best, fallback)
                        } else {
                            abandonAudioDucking()
                            _state.value = VoiceState.Idle
                        }
                    }
                    stopResultWatchdog = watchdog
                    mainHandler.postDelayed(watchdog, STOP_RESULT_WATCHDOG_MS)
                } catch (e: Exception) {
                    isListening = false
                    Log.e(TAG, "Lỗi dừng nhận diện giọng nói", e)
                }
            }
        }
    }

    fun cancel() {
        mainHandler.post {
            activeSessionId++
            abandonAudioDucking()
            clearPendingTimers()
            isListening = false
            lastPartialMatches = emptyList()
            lastPartialText = ""
            lastUnstableText = ""
            rmsDeferCount = 0
            try {
                DirectMicVoiceFallback.cancelActiveRecording()
                speechRecognizer?.cancel()
            } catch (_: Exception) {}
            _state.value = VoiceState.Idle
        }
    }

    /**
     * Làm mới phiên lắng nghe ngay lập tức mà không phát VoiceState.Idle (tránh đóng VoiceOverlayActivity).
     */
    fun restartListening() {
        if (isDestroyed) return
        mainHandler.post {
            if (isDestroyed) return@post
            activeSessionId++
            clearPendingTimers()
            isListening = false
            lastStartTriggerAtMs = 0L
            try {
                DirectMicVoiceFallback.cancelActiveRecording()
                speechRecognizer?.cancel()
            } catch (_: Exception) {}
            startListening()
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
            scheduleReset(SUCCESS_RESET_MS)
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
            activeSessionId++
            abandonAudioDucking()
            clearPendingTimers()
            isListening = false
            try {
                speechRecognizer?.destroy()
            } catch (_: Exception) {}
            speechRecognizer = null
            _state.value = VoiceState.Idle
        }
    }

    private fun finalizeRecognitionWithStop(sessionId: Long) {
        if (isDestroyed || sessionId != activeSessionId || hasDispatchedResult || !isListening) return
        stopListening()
    }

    private fun scheduleStabilizedStop(sessionId: Long, delayMs: Long, isQuickConfirm: Boolean) {
        val targetRunnable = object : Runnable {
            override fun run() {
                if (isDestroyed || sessionId != activeSessionId || hasDispatchedResult || !isListening) return
                val sinceSpeechMs = SystemClock.elapsedRealtime() - lastSpeechRmsAtMs
                if (lastSpeechRmsAtMs > 0L && rmsDeferCount < MAX_RMS_DEFERRALS && sinceSpeechMs < RMS_ACTIVE_WINDOW_MS) {
                    rmsDeferCount++
                    mainHandler.postDelayed(this, RMS_DEFER_STEP_MS)
                    return
                }
                Log.d(TAG, "Stabilized stopListening() (quick=$isQuickConfirm, session=$sessionId): '$lastPartialText'")
                finalizeRecognitionWithStop(sessionId)
            }
        }
        if (isQuickConfirm) {
            quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
            silenceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
            silenceWatchdogRunnable = null
            quickTriggerConfirmRunnable = targetRunnable
        } else {
            silenceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
            silenceWatchdogRunnable = targetRunnable
        }
        mainHandler.postDelayed(targetRunnable, delayMs)
    }

    private fun createListener(sessionId: Long): RecognitionListener {
        return object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (isDestroyed || sessionId != activeSessionId) return
                updateDiag(lastEvent = "ready")
                Log.d(TAG, "onReadyForSpeech (session=$sessionId)")
                _state.value = VoiceState.Listening(0f, lastPartialText)
                noSpeechWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                val noSpeech = Runnable {
                    if (!isDestroyed && sessionId == activeSessionId && isListening && !hasDispatchedResult && lastPartialText.isBlank()) {
                        Log.w(TAG, "No-speech watchdog (${NO_SPEECH_WATCHDOG_MS}ms after ready, session=$sessionId) -> stopListening()")
                        stopListening()
                    }
                }
                noSpeechWatchdogRunnable = noSpeech
                mainHandler.postDelayed(noSpeech, NO_SPEECH_WATCHDOG_MS)
            }

            override fun onBeginningOfSpeech() {
                if (isDestroyed || sessionId != activeSessionId) return
                hasBegunSpeechInSession = true
                lastSpeechRmsAtMs = SystemClock.elapsedRealtime()
                updateDiag(lastEvent = "speech_begin")
                Log.d(TAG, "onBeginningOfSpeech (session=$sessionId)")
                noSpeechWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                noSpeechWatchdogRunnable = null
                silenceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                silenceWatchdogRunnable = null
                _state.value = VoiceState.Listening(5f, lastPartialText)
            }

            override fun onRmsChanged(rmsdB: Float) {
                if (isDestroyed || sessionId != activeSessionId) return
                if (rmsdB >= SPEECH_ACTIVE_RMS_THRESHOLD_DB) {
                    lastSpeechRmsAtMs = SystemClock.elapsedRealtime()
                }
                if (rmsdB > sessionMaxRmsDb) {
                    sessionMaxRmsDb = rmsdB
                    updateDiag(lastMaxRmsDb = rmsdB)
                }
            }

            override fun onBufferReceived(buffer: ByteArray?) {}

            override fun onEndOfSpeech() {
                if (isDestroyed || sessionId != activeSessionId || hasDispatchedResult) return
                Log.d(TAG, "onEndOfSpeech (session=$sessionId)")
                silenceWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                silenceWatchdogRunnable = null
                isListening = false
                _state.value = VoiceState.Processing(lastPartialText.ifBlank { "Đang xử lý khẩu lệnh..." })
            }

            override fun onError(error: Int) {
                if (isDestroyed || sessionId != activeSessionId || hasDispatchedResult) {
                    Log.d(TAG, "Ignoring stale/post-dispatch onError($error) for session=$sessionId (active=$activeSessionId)")
                    return
                }
                Log.w(TAG, "RecognitionListener onError: $error (session=$sessionId), lastPartial=$lastPartialMatches")
                clearPendingTimers()
                isListening = false
                updateDiag(lastEvent = "error_$error", lastError = error)
                if ((error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_AUDIO) &&
                    sessionRetryCount < 1 &&
                    lastPartialMatches.isEmpty() &&
                    (SystemClock.elapsedRealtime() - sessionTriggerElapsedMs) < 1600L
                ) {
                    sessionRetryCount++
                    try { speechRecognizer?.destroy() } catch (_: Exception) {}
                    speechRecognizer = null
                    val retry = Runnable {
                        if (!isDestroyed && sessionId == activeSessionId && !hasDispatchedResult) {
                            startListeningInternal(isAutoRetry = true)
                        }
                    }
                    errorRetryRunnable = retry
                    mainHandler.postDelayed(retry, 220L)
                    return
                }
                if (!hasDispatchedResult && lastPartialMatches.isNotEmpty()) {
                    val fallback = lastPartialMatches
                    hasDispatchedResult = true
                    val best = fallback.first().trim()
                    lastPartialMatches = emptyList()
                    lastPartialText = ""
                    lastUnstableText = ""
                    updateDiag(lastEvent = "error_fallback_$error", lastTranscript = best)
                    Log.d(TAG, "Fallback to lastPartialMatches onError($error): $best")
                    this@VoiceAssistantManager.onResult(best, fallback)
                    return
                }
                if (error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_SERVER) {
                    try {
                        speechRecognizer?.destroy()
                    } catch (_: Exception) {}
                    speechRecognizer = null
                }
                abandonAudioDucking()
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH -> "Chưa nghe rõ khẩu lệnh. Bấm mic và nói lại nhé!"
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Hết thời gian chờ giọng nói."
                    SpeechRecognizer.ERROR_AUDIO -> "Lỗi thu âm từ micro remote."
                    SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Hệ thống đang bận. Bấm mic thử lại."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        if (isPrivateDnsActiveOnDefaultNetwork()) {
                            "Lỗi mạng/DNS riêng tư (Private DNS) chặn nhận diện giọng nói. Hãy tắt Private DNS trong Cài đặt mạng TV!"
                        } else {
                            "Lỗi mạng khi nhận diện giọng nói. Hãy kiểm tra kết nối Wi-Fi/LAN."
                        }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Chưa cấp quyền Micro cho DuyTV."
                    else -> "Chưa nhận diện được ($error)"
                }
                _state.value = VoiceState.Error(msg)
                scheduleReset(2500)
            }

            override fun onResults(results: Bundle?) {
                if (isDestroyed || sessionId != activeSessionId) return
                clearPendingTimers()
                isListening = false
                isRecognizerDirty = false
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
                Log.d(TAG, "onResults (session=$sessionId): bestMatch=$bestMatch, merged=$mergedCandidates")
                lastPartialMatches = emptyList()
                lastPartialText = ""
                lastUnstableText = ""
                if (!bestMatch.isNullOrBlank()) {
                    hasDispatchedResult = true
                    updateDiag(lastEvent = "results", lastTranscript = bestMatch)
                    this@VoiceAssistantManager.onResult(bestMatch, mergedCandidates)
                } else {
                    _state.value = VoiceState.Error("Chưa nghe rõ khẩu lệnh. Hãy thử lại!")
                    scheduleReset(2200)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (isDestroyed || sessionId != activeSessionId || hasDispatchedResult) return
                val (partial, unstable, partialMatches) = extractPartialFromBundle(partialResults)
                if (partial.isNotBlank()) {
                    hasBegunSpeechInSession = true
                    noSpeechWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                    noSpeechWatchdogRunnable = null
                    val isSameCombined = partial.equals(lastPartialText, ignoreCase = true) &&
                        unstable.equals(lastUnstableText, ignoreCase = true)
                    lastPartialMatches = partialMatches
                    lastPartialText = partial
                    lastUnstableText = unstable
                    // Giữ VoiceState.Listening để micro xanh tiếp tục nhấp nháy & PTT key-up hoạt động đúng khi người dùng đang nói
                    _state.value = VoiceState.Listening(sessionMaxRmsDb, partial)
                    updateDiag(lastEvent = "partial", lastTranscript = partial)

                    // Chỉ bỏ qua reset watchdog khi CẢ phần stable VÀ UNSTABLE_TEXT hoàn toàn không đổi
                    if (isSameCombined && (quickTriggerConfirmRunnable != null || silenceWatchdogRunnable != null)) {
                        return
                    }
                    rmsDeferCount = 0

                    quickTriggerConfirmRunnable?.let { mainHandler.removeCallbacks(it) }
                    quickTriggerConfirmRunnable = null

                    // Ổn định câu rồi gọi stopListening() (KHÔNG cancel() 0ms) để Katniss chốt LM rescoring trả đủ 8 N-best candidates qua onResults!
                    val plan = VoiceCommandParser.evaluatePartialDispatch(partial)
                    when (plan.mode) {
                        PartialDispatchMode.INSTANT -> {
                            val settleMs = if (unstable.isBlank()) 300L else 450L
                            scheduleStabilizedStop(sessionId, settleMs, isQuickConfirm = true)
                            return
                        }
                        PartialDispatchMode.SHORT_CONFIRM -> {
                            val settleMs = maxOf(plan.delayMs, if (unstable.isBlank()) 480L else 600L)
                            scheduleStabilizedStop(sessionId, settleMs, isQuickConfirm = true)
                            return
                        }
                        PartialDispatchMode.WAIT_MORE -> {
                            val lowPartial = partial.lowercase()
                            val wordCount = lowPartial.split(' ').count { it.isNotBlank() }
                            val isLongSearchPrefix = lowPartial.startsWith("mở ") ||
                                lowPartial.startsWith("bật ") ||
                                lowPartial.startsWith("xem ") ||
                                lowPartial.startsWith("coi ") ||
                                lowPartial.startsWith("chuyển ") ||
                                lowPartial.startsWith("chiếu ") ||
                                lowPartial.startsWith("tìm ") ||
                                lowPartial.contains("phim") ||
                                lowPartial.contains("youtube") ||
                                lowPartial.contains("karaoke") ||
                                lowPartial.contains("nhạc")
                            val silenceDelayMs = if (!isLongSearchPrefix && wordCount in 1..4) {
                                SHORT_SILENCE_WATCHDOG_MS
                            } else {
                                LONG_SEARCH_SILENCE_WATCHDOG_MS
                            }
                            scheduleStabilizedStop(sessionId, silenceDelayMs, isQuickConfirm = false)
                        }
                    }
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) {}
        }
    }
}
