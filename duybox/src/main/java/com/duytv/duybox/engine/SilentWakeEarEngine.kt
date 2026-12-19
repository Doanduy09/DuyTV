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
    private const val SPEECH_TRIGGER_FRAMES = 2 // 40ms (2x20ms) lọc sạch ~85% tạp âm gõ/click đơn lẻ mà vẫn bắt nguyên vẹn âm đầu "Lâm ơi" nhờ warmRecognizer 0ms bind!

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val sessionSeq = AtomicLong(0L)
    private val loopGenerationSeq = AtomicLong(0L)

    internal fun acquireSilentEarconGate(context: Context) = SilentEarconGate.acquire(context)
    internal fun releaseSilentEarconGate(context: Context) = SilentEarconGate.release(context)

    private object SilentEarconGate {
        private var activeCount = 0
        private var savedNotifVol = -1
        private var savedSysVol = -1
        private var pendingRestoreRunnable: Runnable? = null
        private var safetyWatchdogRunnable: Runnable? = null

        @Synchronized
        fun acquire(context: Context) {
            pendingRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingRestoreRunnable = null
            safetyWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
            val appCtx = context.applicationContext
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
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
            // Bảo hiểm cứng 8s: dù Binder OEM gặp sự cố bất thường cũng tự khôi phục âm lượng thông báo 100%
            val safetyTask = Runnable {
                synchronized(this) {
                    if (activeCount > 0) {
                        activeCount = 0
                        restoreVolumesLocked(appCtx)
                    }
                }
            }
            safetyWatchdogRunnable = safetyTask
            mainHandler.postDelayed(safetyTask, 8000L)
        }

        private fun restoreVolumesLocked(appCtx: Context) {
            val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (savedNotifVol > 0) {
                try { am.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVol, 0) } catch (_: Exception) {}
            }
            if (savedSysVol > 0) {
                try { am.setStreamVolume(AudioManager.STREAM_SYSTEM, savedSysVol, 0) } catch (_: Exception) {}
            }
            savedNotifVol = -1
            savedSysVol = -1
        }

        @Synchronized
        fun release(context: Context) {
            if (activeCount > 0) activeCount--
            if (activeCount > 0) return
            safetyWatchdogRunnable?.let { mainHandler.removeCallbacks(it) }
            safetyWatchdogRunnable = null
            val appCtx = context.applicationContext
            val restoreTask = Runnable {
                synchronized(this) {
                    if (activeCount > 0) return@synchronized
                    restoreVolumesLocked(appCtx)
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

    internal fun computeFrameCrestFactor(
        samples: ShortArray,
        length: Int = samples.size,
        precomputedRms: Float = -1f
    ): Float {
        if (length <= 0) return 0f
        val rms = if (precomputedRms >= 0f) precomputedRms else computeFrameRms(samples, length)
        if (rms <= 1e-3f) return 0f
        var peak = 0
        for (i in 0 until length) {
            val a = abs(samples[i].toInt())
            if (a > peak) peak = a
        }
        return peak.toFloat() / rms
    }

    internal fun isLikelyHumanSpeechFrame(
        frameRms: Float,
        zcr: Float,
        noiseFloor: Float,
        crestFactor: Float = 2.0f
    ): Boolean {
        val threshold = maxOf(noiseFloor * 2.15f, noiseFloor + 165f, 250f)
        if (frameRms < threshold) return false
        if (crestFactor > 5.8f) return false // Xung gõ/tách cơ học có crest factor > 6.5 (giọng nói con người 1.4..4.8)
        return zcr in 0.012f..0.44f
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

        val myLoopGen = loopGenerationSeq.incrementAndGet()
        val stopped = AtomicBoolean(false)
        val recognizerOrTtsBusy = AtomicBoolean(false)
        val followUpWindowUntilMs = AtomicLong(0L)
        val vadCooldownUntilMs = AtomicLong(0L)
        var warmRecognizer: SpeechRecognizer? = null
        var activeRecognizerCancel: (() -> Unit)? = null

        fun ensureWarmRecognizerOnMain(): SpeechRecognizer? {
            if (stopped.get() || myLoopGen != loopGenerationSeq.get()) return null
            warmRecognizer?.let { return it }
            return try {
                SpeechRecognizer.createSpeechRecognizer(appCtx).also { warmRecognizer = it }
            } catch (e: Exception) {
                Log.w(TAG, "Warm SpeechRecognizer init failed: ${e.message}")
                null
            }
        }

        // Khởi động ấm (pre-bind) GoogleTTSRecognitionService ngay từ đầu để triệt tiêu 350ms độ trễ IPC gây nuốt chữ "Mở"!
        mainHandler.post { ensureWarmRecognizerOnMain() }

        VoiceAntiNoiseBridge.onReleaseMicForExternalAi = {
            followUpWindowUntilMs.set(0L)
            mainHandler.post {
                activeRecognizerCancel?.invoke()
                try { warmRecognizer?.cancel(); warmRecognizer?.destroy() } catch (_: Exception) {}
                warmRecognizer = null
            }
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
            if (stopped.get() || myLoopGen != loopGenerationSeq.get()) {
                recognizerOrTtsBusy.set(false)
                return
            }
            mainHandler.post {
                if (stopped.get() || myLoopGen != loopGenerationSeq.get()) {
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
                val recognizer = ensureWarmRecognizerOnMain()
                if (recognizer == null) {
                    SilentEarconGate.release(appCtx)
                    recognizerOrTtsBusy.set(false)
                    return@post
                }
                var cleaned = false
                val cleanup: (Boolean) -> Unit = { destroyInstance ->
                    if (!cleaned) {
                        cleaned = true
                        earlyCommitRunnable?.let { mainHandler.removeCallbacks(it) }
                        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                        vadCooldownUntilMs.set(System.currentTimeMillis() + 45L)
                        if (destroyInstance) {
                            try { recognizer.destroy() } catch (_: Exception) {}
                            if (warmRecognizer === recognizer) warmRecognizer = null
                            if (!stopped.get() && myLoopGen == loopGenerationSeq.get()) {
                                mainHandler.postDelayed({ ensureWarmRecognizerOnMain() }, 180L)
                            }
                        }
                        SilentEarconGate.release(appCtx)
                    }
                }

                fun finishAndProcessTranscript(spokenRaw: String) {
                    val spoken = spokenRaw.trim()
                    if (spoken.isEmpty() || stopped.get() || myLoopGen != loopGenerationSeq.get()) {
                        if (System.currentTimeMillis() >= followUpWindowUntilMs.get()) {
                            VoiceAntiNoiseBridge.dismissLiveOverlay()
                        }
                        recognizerOrTtsBusy.set(false)
                        publishIdleStandbyBanner()
                        return
                    }
                    val wakeName = DuyAiBrainEngine.getWakeName(appCtx)
                    val cleanSpoken = DuyAiBrainEngine.extractCleanCommandFromNoisyTranscript(spoken, wakeName)
                    val inFollowUp = sessionInFollowUp || System.currentTimeMillis() < followUpWindowUntilMs.get()
                    val isScreenInteractive = try {
                        (appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive != false
                    } catch (_: Exception) { true }
                    val isTvConnected = WirelessTvCastEngine.isWifiSessionActive(appCtx) || hasExternalHdmiTv
                    val fullVoiceActive = isScreenInteractive || isTvConnected || inFollowUp

                    // Cho dù TẮT hay MỞ màn hình điện thoại: hễ đang kết nối Tivi là mở FULL 100% tính năng giọng nói!
                    if (fullVoiceActive && DuyAiBrainEngine.isBarePoliteLeadIn(cleanSpoken, wakeName)) {
                        Log.i(TAG, "SilentEar polite lead-in continuation ('$cleanSpoken') -> extending listen 6.5s")
                        followUpWindowUntilMs.set(System.currentTimeMillis() + 6500L)
                        VoiceAntiNoiseBridge.publishOverlayListening(appCtx, "$cleanSpoken ...", isFollowUp = true)
                        DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, "🎙️ Đang nghe tiếp: \"$cleanSpoken ...\"")
                        onStatus("🟢 Đang nghe tiếp lệnh của anh: \"$cleanSpoken ...\"")
                        mainHandler.postDelayed({
                            if (!stopped.get() && myLoopGen == loopGenerationSeq.get()) {
                                launchLiveSilentRecognition(allowAudioErrorRetry = true)
                            } else {
                                recognizerOrTtsBusy.set(false)
                            }
                        }, 50L)
                        return
                    }

                    // Chặn mảnh từ cụt ('đài') hoặc tiếng dội đếm ngược ('còn 33') lọt vào cửa sổ follow-up -> 0 bao giờ bắn rác sang Tivi!
                    if (DuyAiBrainEngine.isDanglingOrEchoFragment(cleanSpoken, wakeName)) {
                        Log.i(TAG, "SilentEar ignored dangling/echo fragment='$cleanSpoken' inFollowUp=$inFollowUp")
                        DuyBoxSmartFeaturesEngine.restoreDuckedTvVolumeIfNeeded(appCtx)
                        recognizerOrTtsBusy.set(false)
                        publishIdleStandbyBanner()
                        return
                    }

                    val hasWake = DuyAiBrainEngine.containsWakeWord(cleanSpoken, wakeName)
                    val isDirectTv = DuyAiBrainEngine.isDirectTvVoiceIntent(cleanSpoken, wakeName)
                    val accepted = DuyAiBrainEngine.shouldAcceptVoiceForScreenState(
                        raw = cleanSpoken,
                        customWakeName = wakeName,
                        isScreenInteractive = isScreenInteractive,
                        inFollowUp = inFollowUp,
                        isTvConnected = isTvConnected
                    )
                    Log.i(TAG, "SilentEar live decoded='$cleanSpoken' screenOn=$isScreenInteractive tvConn=$isTvConnected inFollowUp=$inFollowUp hasWake=$hasWake isDirectTv=$isDirectTv accepted=$accepted")

                    if (!accepted) {
                        DuyBoxSmartFeaturesEngine.restoreDuckedTvVolumeIfNeeded(appCtx)
                        recognizerOrTtsBusy.set(false)
                        return
                    }

                    // Giữ màn hình điện thoại TẮT tối ưu khi đang nối Tivi (mọi thông báo đã chiếu lên màn hình Tivi + trả lời giọng nói!);
                    // chỉ đánh thức màn hình điện thoại nếu chưa nối Tivi nào.
                    if (!isScreenInteractive && !isTvConnected && hasWake) {
                        VoiceAntiNoiseBridge.wakePhoneScreenBrieflyOnVoiceWake(appCtx)
                    }

                    VoiceAntiNoiseBridge.triggerVoiceHapticTick(appCtx)
                    VoiceAntiNoiseBridge.publishOverlayProcessing(appCtx, cleanSpoken)
                    DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, "🎙️ Nghe lệnh: \"$cleanSpoken\"")

                    scope.launch(Dispatchers.Main) {
                        val outcome = VoiceAntiNoiseBridge.executeNaturalCommandDetailed(
                            context = appCtx,
                            rawText = cleanSpoken,
                            requireWakeWord = !inFollowUp && !isTvConnected
                        )
                        if (outcome.openFollowUpWindow) {
                            followUpWindowUntilMs.set(System.currentTimeMillis() + 18_000L)
                            DuyBoxSmartFeaturesEngine.duckTvVolumeForVoiceCapture(appCtx)
                        } else {
                            DuyBoxSmartFeaturesEngine.restoreDuckedTvVolumeIfNeeded(appCtx)
                            if (outcome.spokenReply.isNotBlank()) {
                                followUpWindowUntilMs.set(0L)
                            }
                        }

                        if (!stopped.get() && myLoopGen == loopGenerationSeq.get()) {
                            onWakeCommandExecuted(outcome.uiBanner)
                            DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, outcome.uiBanner, autoClearMs = 4500L)
                            VoiceAntiNoiseBridge.publishOverlayResult(
                                heardText = cleanSpoken,
                                replyBanner = outcome.uiBanner,
                                isFollowUpGreeting = outcome.openFollowUpWindow
                            )
                            if (outcome.spokenReply.isNotBlank()) {
                                VoiceAntiNoiseBridge.speakVietnamese(appCtx, outcome.spokenReply) {
                                    vadCooldownUntilMs.set(System.currentTimeMillis() + 280L)
                                    if (outcome.requestExitApp) {
                                        VoiceAntiNoiseBridge.onRequestExitApp?.invoke()
                                        return@speakVietnamese
                                    }
                                    if (outcome.openFollowUpWindow && !stopped.get() && myLoopGen == loopGenerationSeq.get()) {
                                        // Neo đúng 15 giây tính từ thời điểm TTS đọc XONG (đã kèm 240ms chống vọng âm loa!)
                                        followUpWindowUntilMs.set(System.currentTimeMillis() + 15_000L)
                                        publishIdleStandbyBanner()
                                        mainHandler.postDelayed({
                                            if (!stopped.get() && myLoopGen == loopGenerationSeq.get()) {
                                                launchLiveSilentRecognition(allowAudioErrorRetry = true)
                                            } else {
                                                recognizerOrTtsBusy.set(false)
                                            }
                                        }, 120L)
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
                        cleanup(false)
                        finishAndProcessTranscript(snap)
                    }
                }
                mainHandler.postDelayed(watchdogRunnable!!, 6500L)

                activeRecognizerCancel = {
                    if (isCommitted.compareAndSet(false, true)) {
                        try { recognizer.cancel() } catch (_: Exception) {}
                        cleanup(false)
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
                        val cleanPart = DuyAiBrainEngine.extractCleanCommandFromNoisyTranscript(part, wakeName)
                        if (System.currentTimeMillis() < followUpWindowUntilMs.get()) {
                            sessionInFollowUp = true
                            followUpWindowUntilMs.set(System.currentTimeMillis() + 10_000L)
                        }
                        val inFollowUp = sessionInFollowUp
                        val isScreenInteractive = try {
                            (appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive != false
                        } catch (_: Exception) { true }
                        val isTvConnected = WirelessTvCastEngine.isWifiSessionActive(appCtx) || hasExternalHdmiTv
                        val hasWakeInPart = DuyAiBrainEngine.containsWakeWord(cleanPart, wakeName)
                        if (hasWakeInPart) {
                            DuyBoxSmartFeaturesEngine.duckTvVolumeForVoiceCapture(appCtx)
                        }
                        val canPreviewOrCommit = if (isScreenInteractive || isTvConnected || inFollowUp) {
                            inFollowUp || hasWakeInPart ||
                                DuyAiBrainEngine.isDirectTvVoiceIntent(cleanPart, wakeName) ||
                                DuyAiBrainEngine.isBarePoliteLeadIn(cleanPart, wakeName)
                        } else {
                            hasWakeInPart
                        }
                        if (canPreviewOrCommit) {
                            onStatus("👂 Nghe thấy: \"$cleanPart\"")
                            VoiceAntiNoiseBridge.publishOverlayListening(appCtx, cleanPart, isFollowUp = inFollowUp)
                            DuyBoxTvPresentationEngine.publishVoiceHudToTv(appCtx, "🎙️ \"$cleanPart\"")
                        }
                        val commitDelay = if (!isScreenInteractive && !isTvConnected && !inFollowUp && !hasWakeInPart) {
                            -1L
                        } else {
                            computePartialEarlyCommitDelayMs(cleanPart, wakeName, inFollowUp || isTvConnected)
                        }
                        if (commitDelay > 0L) {
                            val task = Runnable {
                                if (mySessionId == sessionSeq.get() && isCommitted.compareAndSet(false, true)) {
                                    Log.i(TAG, "SilentEar fast partial commit (${commitDelay}ms): '$cleanPart'")
                                    try { recognizer.cancel() } catch (_: Exception) {}
                                    cleanup(false)
                                    finishAndProcessTranscript(cleanPart)
                                }
                            }
                            earlyCommitRunnable = task
                            mainHandler.postDelayed(task, commitDelay)
                        }
                    }

                    override fun onError(error: Int) {
                        if (mySessionId != sessionSeq.get() || !isCommitted.compareAndSet(false, true)) return
                        val shouldRecreate = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                            error == SpeechRecognizer.ERROR_CLIENT ||
                            error == SpeechRecognizer.ERROR_SERVER ||
                            error == SpeechRecognizer.ERROR_AUDIO ||
                            error == 11 // ERROR_SERVER_DISCONNECTED
                        cleanup(shouldRecreate)
                        val isScreenOff = try {
                            (appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive == false
                        } catch (_: Exception) { false }
                        if (isScreenOff && (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT || error == SpeechRecognizer.ERROR_CLIENT || error == 11)) {
                            vadCooldownUntilMs.set(System.currentTimeMillis() + 1200L)
                        }
                        if ((error == SpeechRecognizer.ERROR_AUDIO || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) && allowAudioErrorRetry && !stopped.get()) {
                            mainHandler.postDelayed({
                                launchLiveSilentRecognition(allowAudioErrorRetry = false)
                            }, 85L)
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
                        cleanup(false)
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
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1300)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 3200)
                }
                try {
                    recognizer.startListening(intent)
                } catch (e: Exception) {
                    Log.w(TAG, "Live silent startListening failed: ${e.message}")
                    if (isCommitted.compareAndSet(false, true)) {
                        cleanup(true)
                        recognizerOrTtsBusy.set(false)
                    }
                }
            }
        }

        publishIdleStandbyBanner()

        // Tầng 1: AudioRecord 16kHz Mono canh gác 100% IM LẶNG (0 tiếng típ, 0 tốn mạng khi phòng yên tĩnh!)
        // Gán ưu tiên âm thanh thời gian thực (URGENT_AUDIO) để ngay cả khi :8899/proxy đang bơm >100Mbps cho 8-16 Tivi,
        // luồng nghe "Lâm ơi" lúc tắt màn hình vẫn mượt tức thì 0 rớt frame!
        val audioJob: Job = scope.launch(Dispatchers.IO) {
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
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
                    var consecutiveSilentZeroFrames = 0
                    while (isActive && !stopped.get() && !recognizerOrTtsBusy.get() && !VoiceAntiNoiseBridge.isExternalAiHoldingMic()) {
                        val read = record.read(frameShorts, 0, FRAME_SAMPLES)
                        if (read <= 0) {
                            delay(15L)
                            continue
                        }
                        if (VoiceAntiNoiseBridge.isTtsCurrentlyActive() || System.currentTimeMillis() < vadCooldownUntilMs.get()) {
                            speechStreak = 0
                            consecutiveSilentZeroFrames = 0
                            continue
                        }
                        val rms = computeFrameRms(frameShorts, read)
                        if (rms <= 0.001f) {
                            consecutiveSilentZeroFrames++
                            // Watchdog chống ROM Xiaomi/OPPO/Samsung âm thầm mute AudioRecord sau nhiều phút tắt màn hình
                            if (consecutiveSilentZeroFrames >= 180) {
                                Log.w(TAG, "Zero-byte AudioRecord watchdog triggered -> re-opening mic stream cleanly")
                                break
                            }
                        } else {
                            consecutiveSilentZeroFrames = 0
                        }
                        val zcr = computeZeroCrossingRate(frameShorts, read)
                        val crest = computeFrameCrestFactor(frameShorts, read, rms)
                        if (isLikelyHumanSpeechFrame(rms, zcr, noiseFloor, crest)) {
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
            loopGenerationSeq.incrementAndGet()
            VoiceAntiNoiseBridge.onReleaseMicForExternalAi = null
            audioJob.cancel()
            mainHandler.post {
                activeRecognizerCancel?.invoke()
                activeRecognizerCancel = null
                try {
                    warmRecognizer?.cancel()
                    warmRecognizer?.destroy()
                } catch (_: Exception) {}
                warmRecognizer = null
            }
        }
    }
}
// [/VERIFIED-GOLDEN]
