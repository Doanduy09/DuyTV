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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * SilentWakeEarEngine v3.1 ("Đôi Tai Êm Lặng 0 Tiếng Típ"):
 * - Giải quyết triệt để lỗi Google SpeechRecognizer phát âm báo earcon "típ típ" (USAGE_NOTIFICATION_EVENT)
 *   mỗi 15–20 giây khi chạy vòng lặp chờ đánh thức.
 * - Kiến trúc 2 tầng chuẩn Loa Thông Minh:
 *   1) Tầng 1 (99% thời gian chờ): AudioRecord PCM 16kHz Mono + Hardware DSP (VOICE_RECOGNITION) chạy hoàn toàn
 *      ÊM LẶNG TUYỆT ĐỐI trong RAM (0 tiếng típ, 0 tốn mạng, <0.5% CPU) kèm Ring Buffer Pre-Roll 1.0 giây
 *      và bộ lọc giọng nói con người (Adaptive Noise-Floor RMS + Zero-Crossing Rate).
 *   2) Tầng 2 (Chỉ khi phát hiện tiếng người nói): Bơm thẳng 1.0s Pre-Roll + luồng PCM qua ống dẫn
 *      ParcelFileDescriptor (RecognizerIntent.EXTRA_AUDIO_SOURCE trên Android 13+) kết hợp khóa âm earcon
 *      STREAM_NOTIFICATION/STREAM_SYSTEM (flags=0, không hiện thanh âm lượng) -> KHÔNG mất chữ "Lâm ơi" đầu câu
 *      và KHÔNG phát bất kỳ tiếng típ nào!
 *   3) Nếu câu nói KHÔNG có "Lâm ơi": Bỏ qua hoàn toàn trong im lặng (không kêu, không nháy màn hình).
 *      Chỉ khi ĐÚNG "Lâm ơi" (hoặc trong 8.5s sau khi Lâm vừa trả lời "Dạ, Lâm nghe ạ!") mới thực thi & đáp lời!
 */
object SilentWakeEarEngine {
    private const val TAG = "SilentWakeEarEngine"
    internal const val SAMPLE_RATE = 16000
    internal const val FRAME_SAMPLES = 320 // 20ms @ 16kHz
    private const val PRE_ROLL_FRAMES = 50 // 1.0 giây pre-roll giữ trọn chữ "Lâm ơi" đầu câu
    private const val SPEECH_TRIGGER_FRAMES = 4 // ~80ms giọng người liên tục để mở luồng STT
    private const val END_SILENCE_FRAMES = 38 // ~760ms ngắt hơi sau khi nói xong -> đóng EOF ngay
    private const val MIN_UTTERANCE_FRAMES = 18 // tối thiểu 360ms
    private const val MAX_UTTERANCE_FRAMES = 280 // tối đa 5.6 giây mỗi câu lệnh

    private val mainHandler: Handler by lazy { Handler(Looper.getMainLooper()) }

    /**
     * Khóa triệt để âm báo earcon "típ típ" (USAGE_NOTIFICATION_EVENT -> STREAM_NOTIFICATION / STREAM_SYSTEM)
     * trong đúng vài giây giải mã ngầm, dùng flags=0 để KHÔNG hiện thanh âm lượng trên màn hình.
     * STREAM_MUSIC (giọng nói trả lời TTS "Dạ, Lâm nghe ạ!" và tiếng phim/nhạc) giữ nguyên 100%!
     */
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
            // Chờ 450ms sau khi recognizer đóng để nuốt trọn cả tiếng "típ" kết thúc của GoogleTTS
            mainHandler.postDelayed(restoreTask, 450L)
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
                if (abs(cur - prev) > 90) crossings++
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
        return next.coerceIn(70f, 1800f)
    }

    internal fun isLikelyHumanSpeechFrame(frameRms: Float, zcr: Float, noiseFloor: Float): Boolean {
        val threshold = maxOf(noiseFloor * 2.5f, noiseFloor + 210f, 300f)
        if (frameRms < threshold) return false
        // Giọng nói tiếng Việt ở 16kHz có ZCR điển hình 0.012..0.45 (loại tiếng ù quạt trầm & nhiễu rít cao tần)
        return zcr in 0.010f..0.48f
    }

    internal fun shortsToLittleEndianBytes(samples: ShortArray, length: Int = samples.size): ByteArray {
        val out = ByteArray(length * 2)
        var j = 0
        for (i in 0 until length) {
            val v = samples[i].toInt()
            out[j++] = (v and 0xFF).toByte()
            out[j++] = ((v shr 8) and 0xFF).toByte()
        }
        return out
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
        val pausedForTtsOrFallback = AtomicBoolean(false)
        val decodingInFlight = AtomicBoolean(false)
        val followUpWindowUntilMs = AtomicLong(0L)
        val pipeSupported = AtomicBoolean(Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        var pipeFailStreak = 0
        var activeRecognizerCancel: (() -> Unit)? = null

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

        fun handleDecodedTranscript(spokenRaw: String) {
            val spoken = spokenRaw.trim()
            if (spoken.isEmpty() || stopped.get()) {
                decodingInFlight.set(false)
                publishIdleStandbyBanner()
                return
            }
            val wakeName = DuyAiBrainEngine.getWakeName(appCtx)
            val inFollowUp = System.currentTimeMillis() < followUpWindowUntilMs.get()
            val hasWake = DuyAiBrainEngine.containsWakeWord(spoken, wakeName)
            Log.i(TAG, "SilentEar decoded='$spoken' inFollowUp=$inFollowUp hasWake=$hasWake")

            if (!inFollowUp && !hasWake) {
                // KHÔNG phải gọi "Lâm ơi" -> Bỏ qua hoàn toàn trong IM LẶNG TUYỆT ĐỐI (0 kêu, 0 nháy màn hình)!
                decodingInFlight.set(false)
                return
            }

            scope.launch(Dispatchers.Main) {
                val outcome = VoiceAntiNoiseBridge.executeNaturalCommandDetailed(
                    context = appCtx,
                    rawText = spoken,
                    requireWakeWord = !inFollowUp
                )
                if (outcome.openFollowUpWindow) {
                    followUpWindowUntilMs.set(System.currentTimeMillis() + 8500L)
                } else if (outcome.spokenReply.isNotBlank()) {
                    followUpWindowUntilMs.set(0L)
                }

                if (!stopped.get()) {
                    onWakeCommandExecuted(outcome.uiBanner)
                    if (outcome.spokenReply.isNotBlank()) {
                        pausedForTtsOrFallback.set(true)
                        VoiceAntiNoiseBridge.speakVietnamese(appCtx, outcome.spokenReply) {
                            pausedForTtsOrFallback.set(false)
                            decodingInFlight.set(false)
                            publishIdleStandbyBanner()
                        }
                    } else {
                        decodingInFlight.set(false)
                        publishIdleStandbyBanner()
                    }
                }
            }
        }

        /**
         * Giải mã 1 đoạn giọng nói vừa được VAD bắt qua ống dẫn EXTRA_AUDIO_SOURCE (Android 13+)
         * hoàn toàn KHÔNG phát tiếng típ típ!
         */
        fun startPipedSilentRecognition(preRollChunks: List<ByteArray>): Channel<ByteArray>? {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
            val pipe = try {
                ParcelFileDescriptor.createPipe()
            } catch (e: Exception) {
                Log.w(TAG, "createPipe failed: ${e.message}")
                return null
            }
            val readPfd = pipe[0]
            val writePfd = pipe[1]
            val pcmChannel = Channel<ByteArray>(capacity = 140)
            preRollChunks.forEach { pcmChannel.trySend(it) }

            decodingInFlight.set(true)

            // Writer coroutine bơm PCM vào writePfd mà không bao giờ làm nghẽn luồng AudioRecord
            scope.launch(Dispatchers.IO) {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(writePfd).use { os ->
                        for (chunk in pcmChannel) {
                            if (stopped.get()) break
                            os.write(chunk)
                        }
                        os.flush()
                    }
                } catch (_: Exception) {
                    try { writePfd.close() } catch (_: Exception) {}
                }
            }

            mainHandler.post {
                if (stopped.get()) {
                    try { readPfd.close() } catch (_: Exception) {}
                    pcmChannel.close()
                    decodingInFlight.set(false)
                    return@post
                }
                SilentEarconGate.acquire(appCtx)
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appCtx)
                var cleaned = false
                var watchdogRunnable: Runnable? = null
                val cleanup = {
                    if (!cleaned) {
                        cleaned = true
                        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
                        pcmChannel.close()
                        try { readPfd.close() } catch (_: Exception) {}
                        try { recognizer.destroy() } catch (_: Exception) {}
                        SilentEarconGate.release(appCtx)
                    }
                }
                watchdogRunnable = Runnable {
                    if (!cleaned) {
                        Log.w(TAG, "Piped SpeechRecognizer watchdog timeout -> force cleanup")
                        try { recognizer.cancel() } catch (_: Exception) {}
                        cleanup()
                        decodingInFlight.set(false)
                    }
                }
                mainHandler.postDelayed(watchdogRunnable, 8500L)
                activeRecognizerCancel = {
                    try { recognizer.cancel() } catch (_: Exception) {}
                    cleanup()
                    decodingInFlight.set(false)
                }

                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                    override fun onError(error: Int) {
                        Log.d(TAG, "Piped SpeechRecognizer onError=$error")
                        cleanup()
                        if (error == SpeechRecognizer.ERROR_AUDIO || error == SpeechRecognizer.ERROR_CLIENT) {
                            pipeFailStreak++
                            if (pipeFailStreak >= 2) {
                                Log.w(TAG, "EXTRA_AUDIO_SOURCE unsupported on this ROM, switching to VAD-gated silent fallback")
                                pipeSupported.set(false)
                            }
                        } else {
                            pipeFailStreak = 0
                        }
                        decodingInFlight.set(false)
                    }
                    override fun onResults(results: Bundle?) {
                        pipeFailStreak = 0
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        cleanup()
                        handleDecodedTranscript(text)
                    }
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readPfd)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                }

                try {
                    recognizer.startListening(intent)
                    // Đóng bản sao readPfd cục bộ sau khi Binder đã nhân bản sang GoogleTTSRecognitionService
                    mainHandler.postDelayed({
                        try { readPfd.close() } catch (_: Exception) {}
                    }, 450L)
                } catch (e: Exception) {
                    Log.w(TAG, "Piped startListening exception: ${e.message}")
                    cleanup()
                    decodingInFlight.set(false)
                }
            }
            return pcmChannel
        }

        /**
         * Dự phòng cho Android < 13: Chỉ mở SpeechRecognizer khi VAD phát hiện tiếng người (không chạy khi phòng im)
         * và khóa cứng SilentEarconGate (0 tiếng típ).
         */
        fun runLegacyVadTriggeredRecognition() {
            decodingInFlight.set(true)
            pausedForTtsOrFallback.set(true)
            mainHandler.post {
                if (stopped.get()) return@post
                SilentEarconGate.acquire(appCtx)
                val recognizer = SpeechRecognizer.createSpeechRecognizer(appCtx)
                var cleaned = false
                val cleanup = {
                    if (!cleaned) {
                        cleaned = true
                        try { recognizer.destroy() } catch (_: Exception) {}
                        SilentEarconGate.release(appCtx)
                        pausedForTtsOrFallback.set(false)
                    }
                }
                activeRecognizerCancel = {
                    try { recognizer.cancel() } catch (_: Exception) {}
                    cleanup()
                }
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                    override fun onError(error: Int) {
                        cleanup()
                        decodingInFlight.set(false)
                    }
                    override fun onResults(results: Bundle?) {
                        val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        cleanup()
                        handleDecodedTranscript(text)
                    }
                })
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                }
                try {
                    recognizer.startListening(intent)
                } catch (_: Exception) {
                    cleanup()
                    decodingInFlight.set(false)
                }
            }
        }

        publishIdleStandbyBanner()

        // Luồng AudioRecord 16kHz Mono đọc ngầm 100% IM LẶNG (0 earcon, 0 network khi chờ!)
        val audioJob: Job = scope.launch(Dispatchers.IO) {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(SAMPLE_RATE * 2)

            val preRoll = PcmPreRollRingBuffer(PRE_ROLL_FRAMES, FRAME_SAMPLES)
            val frameShorts = ShortArray(FRAME_SAMPLES)
            var noiseFloor = 180f
            var speechStreak = 0
            var activeStreamChannel: Channel<ByteArray>? = null
            var utteranceFrames = 0
            var trailingSilenceFrames = 0

            while (isActive && !stopped.get()) {
                if (!VoiceAntiNoiseBridge.shouldRunContinuousWakeLoop(
                        WirelessTvCastEngine.getActiveTargetIp(appCtx),
                        hasExternalHdmiTv,
                        true
                    )
                ) {
                    delay(1500L)
                    continue
                }
                if (pausedForTtsOrFallback.get()) {
                    preRoll.clear()
                    speechStreak = 0
                    delay(150L)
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
                    delay(1500L)
                    continue
                }

                if (record.state != AudioRecord.STATE_INITIALIZED) {
                    try { record.release() } catch (_: Exception) {}
                    delay(1500L)
                    continue
                }

                try {
                    record.startRecording()
                    Log.i(TAG, "SilentWakeEar AudioRecord started (16kHz PCM, 0-beep standby)")
                    while (isActive && !stopped.get() && !pausedForTtsOrFallback.get()) {
                        val read = record.read(frameShorts, 0, FRAME_SAMPLES)
                        if (read <= 0) {
                            delay(20L)
                            continue
                        }
                        val rms = computeFrameRms(frameShorts, read)
                        val zcr = computeZeroCrossingRate(frameShorts, read)
                        val pcmBytes = shortsToLittleEndianBytes(frameShorts, read)

                        val streaming = activeStreamChannel
                        if (streaming != null) {
                            streaming.trySend(pcmBytes)
                            utteranceFrames++
                            val stillSpeaking = rms > maxOf(noiseFloor * 1.65f, noiseFloor + 130f, 220f)
                            if (stillSpeaking) {
                                trailingSilenceFrames = 0
                            } else {
                                trailingSilenceFrames++
                            }
                            if ((utteranceFrames >= MIN_UTTERANCE_FRAMES && trailingSilenceFrames >= END_SILENCE_FRAMES) ||
                                utteranceFrames >= MAX_UTTERANCE_FRAMES
                            ) {
                                // Đóng ống dẫn -> gửi EOF tức thì cho GoogleTTSRecognitionService giải mã!
                                streaming.close()
                                activeStreamChannel = null
                                utteranceFrames = 0
                                trailingSilenceFrames = 0
                                speechStreak = 0
                                preRoll.clear()
                            }
                        } else {
                            preRoll.push(pcmBytes)
                            val isSpeech = isLikelyHumanSpeechFrame(rms, zcr, noiseFloor)
                            if (!isSpeech) {
                                noiseFloor = updateAdaptiveNoiseFloor(noiseFloor, rms)
                                if (speechStreak > 0) speechStreak--
                            } else if (!decodingInFlight.get()) {
                                speechStreak++
                                if (speechStreak >= SPEECH_TRIGGER_FRAMES) {
                                    speechStreak = 0
                                    if (pipeSupported.get() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        val preChunks = preRoll.snapshotAndClear()
                                        activeStreamChannel = startPipedSilentRecognition(preChunks)
                                        utteranceFrames = preChunks.size
                                        trailingSilenceFrames = 0
                                    } else {
                                        // Giải phóng AudioRecord trước khi mở SpeechRecognizer dự phòng trên Android <13
                                        preRoll.clear()
                                        break
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "AudioRecord loop warning: ${e.message}")
                } finally {
                    activeStreamChannel?.close()
                    activeStreamChannel = null
                    try { record.stop() } catch (_: Exception) {}
                    try { record.release() } catch (_: Exception) {}
                }

                if (!stopped.get() && !pipeSupported.get() && !decodingInFlight.get()) {
                    runLegacyVadTriggeredRecognition()
                }
            }
        }

        return {
            stopped.set(true)
            audioJob.cancel()
            mainHandler.post {
                activeRecognizerCancel?.invoke()
                activeRecognizerCancel = null
            }
        }
    }
}
