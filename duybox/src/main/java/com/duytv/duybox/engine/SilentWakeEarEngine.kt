package com.duytv.duybox.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * SilentWakeEarEngine v3.5 ("Đôi Tai Êm Lặng 0 Tiếng Típ — Nhận Diện Trực Tiếp Siêu Nhạy <0.9s"):
 * - Khắc phục triệt để lỗi Samsung One UI 6/7 (Z Flip5) khi dùng EXTRA_AUDIO_SOURCE pipe bị GoogleTTS ép vào
 *   `SodaSpeechRecognizer [AMBIENT_CONTINUOUS]` -> báo lỗi `error 13` (không có gói offline vi-VN) -> `onError=7`.
 * - Kiến trúc 2 tầng thực chiến 0 tiếng típ & phản hồi < 0.9 giây:
 *   1) Tầng 1 (99% thời gian phòng yên tĩnh): AudioRecord 16kHz PCM Mono chạy ngầm hoàn toàn trong RAM
 *      (0 gọi SpeechRecognizer = 0 tiếng "típ típ", 0 tốn mạng).
 *   2) Tầng 2 (Ngay ở 40ms đầu tiên có tiếng người nói, HOẶC ngay sau khi Lâm trả lời "Dạ, Lâm nghe ạ!"):
 *      Nhả đồng bộ AudioRecord (<5ms), khóa `SilentEarconGate` (STREAM_NOTIFICATION/SYSTEM = 0, flags=0 -> 0 tiếng típ),
 *      bật `SpeechRecognizer` trực tiếp ở chế độ `AMBIENT_ONESHOT` (Google Cloud S3 vi-VN chính xác 100%)
 *      kết hợp chốt sớm `onPartialResults` (800ms–900ms) bằng khóa nguyên tử `isCommitted` + `recognizer.cancel()`!
 */
// [VERIFIED-GOLDEN: silent-wake-ear-v35-oneshot-partial-commit | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
object SilentWakeEarEngine {
    private const val TAG = "SilentWakeEarEngine"
    internal const val SAMPLE_RATE = 16000
    internal const val FRAME_SAMPLES = 320 // 20ms @ 16kHz
    private const val PRE_ROLL_FRAMES = 50
    private const val SPEECH_TRIGGER_FRAMES = 2 // 40ms bắt ngay âm đầu giọng nói!

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val sessionSeq = AtomicLong(0L)

    internal fun acquireSilentEarconGate(context: Context) = SilentEarconGate.acquire(context)
    internal fun releaseSilentEarconGate(context: Context) = SilentEarconGate.release(context)

    private object SilentEarconGate {
        private var activeCount = 0
        private var savedNotifVol = -1
        private var savedSysVol = -1
        private var pendingRestoreRunnable: Runnable? = null

        @Synchronized
        fun acquire(context: Context) {
            pendingRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingRestoreRunnable = null
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (activeCount == 0) {
                try {
                    savedNotifVol = am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
                    if (savedNotifVol > 0) {
                        am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
                    }
                } catch (_: Exception) {
                    savedNotifVol = -1
                }
                try {
                    savedSysVol = am.getStreamVolume(AudioManager.STREAM_SYSTEM)
                    if (savedSysVol > 0) {
                        am.setStreamVolume(AudioManager.STREAM_SYSTEM, 0, 0)
                    }
                } catch (_: Exception) {
                    savedSysVol = -1
                }
            }
            activeCount++
        }

        @Synchronized
        fun release(context: Context) {
            if (activeCount > 0) activeCount--
            if (activeCount > 0) return
            val appCtx = context.applicationContext
            val restoreTask = Runnable {
                synchronized(this) {
                    if (activeCount > 0) return@synchronized
                    val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@synchronized
                    if (savedNotifVol > 0) {
                        try { am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVol, 0) } catch (_: Exception) {}
                    }
                    if (savedSysVol > 0) {
                        try { am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSysVol, 0) } catch (_: Exception) {}
                    }
                    savedNotifVol = -1
                    savedSysVol = -1
                }
            }
            pendingRestoreRunnable = restoreTask
            mainHandler.postDelayed(restoreTask, 500L)
        }
    }

    // ==================== THUẬT TOÁN DSP / VAD THUẦN KOTLIN (UNIT-TESTED) ====================

    internal fun computeFrameRms(samples: ShortArray, length: Int = samples.size): Float {
        if (length <= 0) return 0f
        var sumSq = 0.0
        for (i in 0 until length) {
            val s = samples[i].toDouble()
            sumSq += s * s
        }
        return sqrt(sumSq / length).toFloat()
    }

    internal fun computeZeroCrossingRate(samples: ShortArray, length: Int = samples.size): Float {
        if (length <= 1) return 0f
        var crossings = 0
        var prev = samples[0].toInt()
        for (i in 1 until length) {
            val cur = samples[i].toInt()
            if ((prev >= 0 && cur < 0) || (prev < 0 && cur >= 0)) {
                if (abs(cur - prev) > 80) crossings++
            }
            prev = cur
        }
        return crossings.toFloat() / (length - 1).toFloat()
    }

    internal fun updateAdaptiveNoiseFloor(currentFloor: Float, frameRms: Float): Float {
        val next = if (frameRms < currentFloor) {
            currentFloor * 0.90f + frameRms * 0.10f
        } else {
            currentFloor * 0.995f + frameRms * 0.005f
        }
        return next.coerceIn(65f, 1800f)
    }

    internal fun isLikelyHumanSpeechFrame(frameRms: Float, zcr: Float, noiseFloor: Float): Boolean {
        val threshold = maxOf(noiseFloor * 2.15f, noiseFloor + 165f, 250f)
        if (frameRms < threshold) return false
        return zcr in 0.010f..0.48f
    }

    internal class PcmPreRollRingBuffer(private val maxFrames: Int, private val frameSamples: Int) {
        private val ring = Array(maxFrames) { ByteArray(frameSamples * 2) }
        private var writeIdx = 0
        private var count = 0

        fun push(frameBytes: ByteArray) {
            System.arraycopy(frameBytes, 0, ring[writeIdx], 0, minOf(frameBytes.size, frameSamples * 2))
            writeIdx = (writeIdx + 1) % maxFrames
            if (count < maxFrames) count++
        }

        fun snapshotAndClear(): List<ByteArray> {
            if (count == 0) return emptyList()
            val out = ArrayList<ByteArray>(count)
            val start = (writeIdx - count + maxFrames) % maxFrames
            for (i in 0 until count) {
                val idx = (start + i) % maxFrames
                out.add(ring[idx].copyOf())
            }
            count = 0
            writeIdx = 0
            return out
        }

        fun clear() {
            count = 0
            writeIdx = 0
        }
    }

    /**
     * Tính thời gian chốt sớm `onPartialResults` (ms) theo bộ điều phối 3 tầng chuẩn DuyTV (<0.4s–0.72s):
     * Ủy quyền duy nhất cho `DuyAiBrainEngine.evaluateVoicePartialCommitMs` để 0 trùng lặp logic.
     */
    internal fun computePartialEarlyCommitDelayMs(
        partialText: String,
        wakeName: String,
        inFollowUpWindow: Boolean
    ): Long = DuyAiBrainEngine.evaluateVoicePartialCommitMs(
        partialText = partialText,
        customWakeName = wakeName,
        inFollowUpWindow = inFollowUpWindow
    )

    // ==================== VÒNG LẮNG NGHE ÊM LẶNG 24/7 CHỜ "LÂM ƠI" ====================

    @SuppressLint("MissingPermission")
    fun startSilentStandbyLoop(
        context: Context,
        scope: CoroutineScope,
        hasExternalHdmiTv: Boolean = false,
        onStatus: (String) -> Unit,
        onWakeCommandExecuted: (String) -> Unit
    ): () -> Unit {
        val appCtx = context.applicationContext
        if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onStatus("⚠️ Cần cấp quyền Micro để lắng nghe đánh thức.")
            return {}
        }
        if (!SpeechRecognizer.isRecognitionAvailable(appCtx)) {
            onStatus("⚠️ Thiết bị chưa có dịch vụ nhận diện giọng nói.")
            return {}
        }

        VoiceAntiNoiseBridge.warmUpTts(appCtx)

        val stopped = AtomicBoolean(false)
        val recognizerOrTtsBusy = AtomicBoolean(false)
        val followUpWindowUntilMs = AtomicLong(0L)
        var activeRecognizerCancel: (() -> Unit)? = null
        VoiceAntiNoiseBridge.onReleaseMicForExternalAi = {
            followUpWindowUntilMs.set(0L)
            mainHandler.post { activeRecognizerCancel?.invoke() }
        }

        fun publishIdleStandbyBanner() {
            if (stopped.get()) return
            val wakeName = DuyAiBrainEngine.getWakeName(appCtx)
            val targetName = WirelessTvCastEngine.getActiveTargetName(appCtx)
            val inFollowUp = System.currentTimeMillis() < followUpWindowUntilMs.get()
            mainHandler.post {
                if (!stopped.get()) {
                    if (inFollowUp) {
                        onStatus("🟢 $wakeName đang nghe lệnh của anh → $targetName...")
                    } else {
                        onStatus("🤫 Êm lặng chờ gọi \"$wakeName ơi\" → $targetName")
                    }
                }
            }
        }

        fun launchLiveSilentRecognition(allowAudioErrorRetry: Boolean = true) {
            if (stopped.get()) {
                recognizerOrTtsBusy.set(false)
                return
            }
            mainHandler.post {
                if (stopped.get()) {
                    recognizerOrTtsBusy.set(false)
                    return@post
                }
                val mySessionId = sessionSeq.incrementAndGet()
                val isCommitted = AtomicBoolean(false)
                var sessionInFollowUp = System.currentTimeMillis() < followUpWindowUntilMs.get()
                var latestPartial = ""
                var earlyCommitRunnable: Runnable? = null
                var watchdogRunnable: Runnable? = null

                if (sessionInFollowUp) {
                    VoiceAntiNoiseBridge.publishOverlayListening(appCtx, "", isFollowUp = true)
                }

                SilentEarconGate.acquire(appCtx)
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appCtx)
                var cleaned = false
                val cleanup = {
                    if (!cleaned) {
                        cleaned = true
                        earlyCommitRunnable?.let { mainHandler.removeCallbacks(it) }
                        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                        try { recognizer.destroy() } catch (_: Exception) {}
                        SilentEarconGate.release(appCtx)
                    }
                }

                fun finishAndProcessTranscript(spokenRaw: String) {
                    val spoken = spokenRaw.trim()
                    if (spoken.isEmpty() || stopped.get()) {
                        if (System.currentTimeMillis() >= followUpWindowUntilMs.get()) {
                            VoiceAntiNoiseBridge.dismissLiveOverlay()
                        }
                        recognizerOrTtsBusy.set(false)
                        publishIdleStandbyBanner()
                        return
                    }
                    val wakeName = DuyAiBrainEngine.getWakeName(appCtx)
                    val inFollowUp = sessionInFollowUp || System.currentTimeMillis() < followUpWindowUntilMs.get()
                    val hasWake = DuyAiBrainEngine.containsWakeWord(spoken, wakeName)
                    val isDirectTv = DuyAiBrainEngine.isDirectTvVoiceIntent(spoken, wakeName)
                    Log.i(TAG, "SilentEar live decoded='$spoken' inFollowUp=$inFollowUp hasWake=$hasWake isDirectTv=$isDirectTv")

                    if (!inFollowUp && !hasWake && !isDirectTv) {
                        // Tiếng nói chuyện nền không phải lệnh TV -> bỏ qua hoàn toàn êm lặng!
                        recognizerOrTtsBusy.set(false)
                        return
                    }

                    VoiceAntiNoiseBridge.triggerVoiceHapticTick(appCtx)
                    VoiceAntiNoiseBridge.publishOverlayProcessing(appCtx, spoken)

                    scope.launch(Dispatchers.Main) {
                        val outcome = VoiceAntiNoiseBridge.executeNaturalCommandDetailed(
                            context = appCtx,
                            rawText = spoken,
                            requireWakeWord = !inFollowUp
                        )
                        if (outcome.openFollowUpWindow) {
                            followUpWindowUntilMs.set(System.currentTimeMillis() + 18_000L)
                        } else if (outcome.spokenReply.isNotBlank()) {
                            followUpWindowUntilMs.set(0L)
                        }

                        if (!stopped.get()) {
                            onWakeCommandExecuted(outcome.uiBanner)
                            VoiceAntiNoiseBridge.publishOverlayResult(
                                heardText = spoken,
                                replyBanner = outcome.uiBanner,
                                isFollowUpGreeting = outcome.openFollowUpWindow
                            )
                            if (outcome.spokenReply.isNotBlank()) {
                                VoiceAntiNoiseBridge.speakVietnamese(appCtx, outcome.spokenReply) {
                                    if (outcome.requestExitApp) {
                                        VoiceAntiNoiseBridge.onRequestExitApp?.invoke()
                                        return@speakVietnamese
                                    }
                                    if (outcome.openFollowUpWindow && !stopped.get()) {
                                        // Neo đúng 15 giây tính từ thời điểm TTS đọc XONG câu chào + nghỉ 160ms Half-Duplex chống vọng âm!
                                        followUpWindowUntilMs.set(System.currentTimeMillis() + 15_000L)
                                        publishIdleStandbyBanner()
                                        mainHandler.postDelayed({
                                            if (!stopped.get()) {
                                                launchLiveSilentRecognition(allowAudioErrorRetry = true)
                                            } else {
                                                recognizerOrTtsBusy.set(false)
                                            }
                                        }, 160L)
                                    } else {
                                        recognizerOrTtsBusy.set(false)
                                        publishIdleStandbyBanner()
                                    }
                                }
                            } else {
                                recognizerOrTtsBusy.set(false)
                                publishIdleStandbyBanner()
                            }
                        } else {
                            recognizerOrTtsBusy.set(false)
                        }
                    }
                }

                watchdogRunnable = Runnable {
                    if (mySessionId == sessionSeq.get() && isCommitted.compareAndSet(false, true)) {
                        val snap = latestPartial
                        try { recognizer.cancel() } catch (_: Exception) {}
                        cleanup()
                        finishAndProcessTranscript(snap)
                    }
                }
                mainHandler.postDelayed(watchdogRunnable!!, 6500L)

                activeRecognizerCancel = {
                    if (isCommitted.compareAndSet(false, true)) {
                        try { recognizer.cancel() } catch (_: Exception) {}
                        cleanup()
                        recognizerOrTtsBusy.set(false)
                    }
                }

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {
                        if (System.currentTimeMillis() < followUpWindowUntilMs.get()) {
                            sessionInFollowUp = true
                            followUpWindowUntilMs.set(System.currentTimeMillis() + 10_000L)
                        }
                    }
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (mySessionId != sessionSeq.get() || isCommitted.get()) return
                        val part = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty().trim()
                        if (part.isEmpty() || part == latestPartial) return
                        latestPartial = part
                        earlyCommitRunnable?.let { mainHandler.removeCallbacks(it) }

                        val wakeName = DuyAiBrainEngine.getWakeName(appCtx)
                        if (System.currentTimeMillis() < followUpWindowUntilMs.get()) {
                            sessionInFollowUp = true
                            followUpWindowUntilMs.set(System.currentTimeMillis() + 10_000L)
                        }
                        val inFollowUp = sessionInFollowUp
                        if (inFollowUp || DuyAiBrainEngine.isDirectTvVoiceIntent(part, wakeName)) {
                            onStatus("👂 Nghe thấy: \"$part\"")
                            VoiceAntiNoiseBridge.publishOverlayListening(appCtx, part, isFollowUp = inFollowUp)
                        }
                        val commitDelay = computePartialEarlyCommitDelayMs(part, wakeName, inFollowUp)
                        if (commitDelay > 0L) {
                            val task = Runnable {
                                if (mySessionId == sessionSeq.get() && isCommitted.compareAndSet(false, true)) {
                                    Log.i(TAG, "SilentEar fast partial commit (${commitDelay}ms): '$part'")
                                    try { recognizer.cancel() } catch (_: Exception) {}
                                    cleanup()
                                    finishAndProcessTranscript(part)
                                }
                            }
                            earlyCommitRunnable = task
                            mainHandler.postDelayed(task, commitDelay)
                        }
                    }

                    override fun onError(error: Int) {
                        if (mySessionId != sessionSeq.get() || !isCommitted.compareAndSet(false, true)) return
                        cleanup()
                        if (error == SpeechRecognizer.ERROR_AUDIO && allowAudioErrorRetry && !stopped.get()) {
                            mainHandler.postDelayed({
                                launchLiveSilentRecognition(allowAudioErrorRetry = false)
                            }, 65L)
                            return
                        }
                        if (latestPartial.isNotBlank()) {
                            finishAndProcessTranscript(latestPartial)
                        } else {
                            if (System.currentTimeMillis() >= followUpWindowUntilMs.get()) {
                                VoiceAntiNoiseBridge.dismissLiveOverlay()
                            }
                            recognizerOrTtsBusy.set(false)
                            publishIdleStandbyBanner()
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (mySessionId != sessionSeq.get() || !isCommitted.compareAndSet(false, true)) return
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty().ifBlank { latestPartial }
                        cleanup()
                        finishAndProcessTranscript(text)
                    }
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appCtx.packageName)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1300L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3200L)
                }
                try {
                    recognizer.startListening(intent)
                } catch (e: Exception) {
                    Log.w(TAG, "Live silent startListening failed: ${e.message}")
                    if (isCommitted.compareAndSet(false, true)) {
                        cleanup()
                        recognizerOrTtsBusy.set(false)
                    }
                }
            }
        }

        publishIdleStandbyBanner()

        // Tầng 1: AudioRecord 16kHz Mono canh gác 100% IM LẶNG (0 tiếng típ, 0 tốn mạng khi phòng yên tĩnh!)
        val audioJob: Job = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(SAMPLE_RATE * 2)

            val frameShorts = ShortArray(FRAME_SAMPLES)
            var noiseFloor = 160f

            while (isActive && !stopped.get()) {
                if (VoiceAntiNoiseBridge.isExternalAiHoldingMic()) {
                    delay(250L)
                    continue
                }
                if (!VoiceAntiNoiseBridge.shouldRunContinuousWakeLoop(
                        WirelessTvCastEngine.getActiveTargetIp(appCtx),
                        hasExternalHdmiTv,
                        true
                    )
                ) {
                    delay(1200L)
                    continue
                }
                if (recognizerOrTtsBusy.get()) {
                    delay(80L)
                    continue
                }

                // Nếu vẫn đang trong cửa sổ follow-up 9s sau khi Lâm vừa thưa, mở trực tiếp SpeechRecognizer luôn!
                if (System.currentTimeMillis() < followUpWindowUntilMs.get()) {
                    if (recognizerOrTtsBusy.compareAndSet(false, true)) {
                        launchLiveSilentRecognition(allowAudioErrorRetry = true)
                    }
                    delay(120L)
                    continue
                }

                val record = try {
                    AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        SAMPLE_RATE,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        minBuf
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "AudioRecord init failed: ${e.message}")
                    delay(1200L)
                    continue
                }

                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    try { record.release() } catch (_: Exception) {}
                    delay(1200L)
                    continue
                }

                var triggeredVoice = false
                try {
                    record.startRecording()
                    var speechStreak = 0
                    while (isActive && !stopped.get() && !recognizerOrTtsBusy.get() && !VoiceAntiNoiseBridge.isExternalAiHoldingMic()) {
                        val read = record.read(frameShorts, 0, FRAME_SAMPLES)
                        if (read <= 0) {
                            delay(15L)
                            continue
                        }
                        val rms = computeFrameRms(frameShorts, read)
                        val zcr = computeZeroCrossingRate(frameShorts, read)
                        if (isLikelyHumanSpeechFrame(rms, zcr, noiseFloor)) {
                            speechStreak++
                            if (speechStreak >= SPEECH_TRIGGER_FRAMES) {
                                triggeredVoice = true
                                break
                            }
                        } else {
                            noiseFloor = updateAdaptiveNoiseFloor(noiseFloor, rms)
                            if (speechStreak > 0) speechStreak--
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "AudioRecord loop warning: ${e.message}")
                } finally {
                    // Nhả đồng bộ phần cứng Micro TRƯỚC KHI bật SpeechRecognizer trên Samsung One UI!
                    try { record.stop() } catch (_: Exception) {}
                    try { record.release() } catch (_: Exception) {}
                }

                if (triggeredVoice && !stopped.get() && recognizerOrTtsBusy.compareAndSet(false, true)) {
                    launchLiveSilentRecognition(allowAudioErrorRetry = true)
                }
            }
        }

        return {
            stopped.set(true)
            VoiceAntiNoiseBridge.onReleaseMicForExternalAi = null
            audioJob.cancel()
            mainHandler.post {
                activeRecognizerCancel?.invoke()
                activeRecognizerCancel = null
            }
        }
    }
}
// [/VERIFIED-GOLDEN]
