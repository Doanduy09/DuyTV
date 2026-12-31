package com.duytv.app.service

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Bộ phân tích năng lượng giọng nói (VAD) thuần toán học — nhẹ, không phụ thuộc Google.
 * Hỗ trợ mở luồng AudioRecord (VOICE_RECOGNITION 16kHz PCM) ngay trong <100ms cho remote Bluetooth TV
 * và tự động ngắt khi im lặng >= 1200ms.
 */
object HybridVoiceVad {
    const val SAMPLE_RATE_HZ = 16000
    const val SPEECH_RMS_THRESHOLD_DB = 18.0
    const val SILENCE_STOP_MS = 1200L

    fun computeRmsDb(pcm: ShortArray, count: Int): Double {
        if (count <= 0) return 0.0
        var sumSq = 0.0
        val n = count.coerceAtMost(pcm.size)
        for (i in 0 until n) {
            val s = pcm[i].toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / n)
        return if (rms < 1.0) 0.0 else 20.0 * log10(rms)
    }

    fun shouldStopOnSilence(
        hasDetectedSpeech: Boolean,
        elapsedSinceLastSpeechMs: Long,
        totalElapsedMs: Long,
        maxCaptureMs: Long = 7000L
    ): Boolean {
        if (totalElapsedMs >= maxCaptureMs) return true
        return hasDetectedSpeech && elapsedSinceLastSpeechMs >= SILENCE_STOP_MS
    }
}

/**
 * RecognitionService chính chủ giúp DuyTV vượt qua kiểm duyệt hệ điều hành Android
 * khi đăng ký làm VoiceInteractionService (ROLE_ASSISTANT) trên mọi TV / Box / Phone,
 * kể cả các Android TV Box không cài Google Play Services / đã tắt Katniss.
 */
class DuyVoiceRecognitionService : RecognitionService() {
    @Volatile
    private var activeSessionFlag: AtomicBoolean? = null
    @Volatile
    private var activeCancelFlag: AtomicBoolean? = null
    @Volatile
    private var captureThread: Thread? = null

    private fun stopActiveCapture(cancel: Boolean) {
        if (cancel) {
            activeCancelFlag?.set(true)
        }
        activeSessionFlag?.set(false)
        val prevThread = captureThread
        if (cancel) {
            prevThread?.interrupt()
        }
        if (prevThread != null && prevThread !== Thread.currentThread()) {
            try { prevThread.join(180L) } catch (_: InterruptedException) {}
        }
    }

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        if (listener == null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            try { listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) } catch (_: Exception) {}
            return
        }
        stopActiveCapture(cancel = true)
        val sessionActive = AtomicBoolean(true)
        val sessionCancelled = AtomicBoolean(false)
        activeSessionFlag = sessionActive
        activeCancelFlag = sessionCancelled

        captureThread = Thread {
            var recorder: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    HybridVoiceVad.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(3200)
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    HybridVoiceVad.SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    if (!sessionCancelled.get()) {
                        try { listener.error(SpeechRecognizer.ERROR_AUDIO) } catch (_: Exception) {}
                    }
                    return@Thread
                }
                recorder.startRecording()
                if (!sessionCancelled.get()) {
                    try { listener.readyForSpeech(Bundle()) } catch (_: Exception) {}
                }

                val buf = ShortArray(1600) // 100ms @ 16kHz
                val byteBuf = ByteArray(buf.size * 2)
                val pcmOut = java.io.ByteArrayOutputStream(HybridVoiceVad.SAMPLE_RATE_HZ * 2 * 5)
                val startedAt = System.currentTimeMillis()
                var lastSpeechAt = startedAt
                var firstZeroReadAt = 0L
                var spoke = false

                while (sessionActive.get() && !Thread.currentThread().isInterrupted) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read < 0) {
                        Log.w("DuyVoiceRec", "AudioRecord.read error code: $read")
                        break
                    }
                    val now = System.currentTimeMillis()
                    if (read > 0) {
                        firstZeroReadAt = 0L
                        val db = HybridVoiceVad.computeRmsDb(buf, read)
                        try { listener.rmsChanged(db.toFloat()) } catch (_: Exception) {}
                        if (pcmOut.size() < HybridVoiceVad.SAMPLE_RATE_HZ * 2 * 7) {
                            for (i in 0 until read) {
                                val s = buf[i].toInt()
                                byteBuf[i * 2] = (s and 0xFF).toByte()
                                byteBuf[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                            }
                            pcmOut.write(byteBuf, 0, read * 2)
                        }
                        if (db >= HybridVoiceVad.SPEECH_RMS_THRESHOLD_DB) {
                            if (!spoke) {
                                spoke = true
                                try { listener.beginningOfSpeech() } catch (_: Exception) {}
                            }
                            lastSpeechAt = now
                        }
                    } else {
                        // Mic Bluetooth TV có thể trả 0 trong 100-300ms warm-up; chỉ ngắt nếu kẹt 0 liên tiếp > 1.5s
                        if (firstZeroReadAt == 0L) {
                            firstZeroReadAt = now
                        } else if (now - firstZeroReadAt >= 1500L) {
                            Log.w("DuyVoiceRec", "AudioRecord stalled at 0 samples for >1.5s, aborting capture")
                            break
                        }
                        try { Thread.sleep(20L) } catch (_: InterruptedException) { break }
                    }
                    if (HybridVoiceVad.shouldStopOnSilence(spoke, now - lastSpeechAt, now - startedAt)) {
                        break
                    }
                }
                if (!sessionCancelled.get()) {
                    try { listener.endOfSpeech() } catch (_: Exception) {}
                    val pcmBytes = pcmOut.toByteArray()
                    if (spoke && pcmBytes.size >= HybridVoiceVad.SAMPLE_RATE_HZ / 2 &&
                        com.duytv.app.util.DirectMicVoiceFallback.canUseDirectMicFallback(this@DuyVoiceRecognitionService)
                    ) {
                        val wavBytes = com.duytv.app.util.DirectMicVoiceFallback.wrapPcmAsWav(
                            pcmBytes,
                            HybridVoiceVad.SAMPLE_RATE_HZ,
                            1,
                            16
                        )
                        val transcript = com.duytv.app.util.DirectMicVoiceFallback.transcribeWavAudio(wavBytes)
                        if (!transcript.isNullOrBlank()) {
                            val resultBundle = Bundle().apply {
                                putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(transcript))
                            }
                            try { listener.results(resultBundle) } catch (_: Exception) {}
                            return@Thread
                        }
                    }
                    // Nếu hệ thống thiếu hoàn toàn bộ STT bên ngoài và không có DirectMic AI, báo lỗi sạch để UI nhắc dùng Phone-as-TV-Mic
                    try {
                        listener.error(if (spoke) SpeechRecognizer.ERROR_NO_MATCH else SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                    } catch (_: Exception) {}
                }
            } catch (e: Exception) {
                Log.w("DuyVoiceRec", "AudioRecord fallback error: ${e.message}")
                if (!sessionCancelled.get()) {
                    try { listener.error(SpeechRecognizer.ERROR_AUDIO) } catch (_: Exception) {}
                }
            } finally {
                sessionActive.set(false)
                try { recorder?.stop() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
            }
        }.apply {
            name = "DuyVoiceRecCapture"
            isDaemon = true
            start()
        }
    }

    override fun onStopListening(listener: Callback?) {
        activeSessionFlag?.set(false)
    }

    override fun onCancel(listener: Callback?) {
        stopActiveCapture(cancel = true)
    }

    override fun onDestroy() {
        stopActiveCapture(cancel = true)
        super.onDestroy()
    }
}
