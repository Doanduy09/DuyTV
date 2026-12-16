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
    private var captureActive = false
    private var captureThread: Thread? = null

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        if (listener == null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            try { listener.error(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) } catch (_: Exception) {}
            return
        }
        captureActive = true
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
                    listener.error(SpeechRecognizer.ERROR_AUDIO)
                    return@Thread
                }
                recorder.startRecording()
                listener.readyForSpeech(Bundle())

                val buf = ShortArray(1600) // 100ms @ 16kHz
                val startedAt = System.currentTimeMillis()
                var lastSpeechAt = startedAt
                var spoke = false

                while (captureActive) {
                    val read = recorder.read(buf, 0, buf.size)
                    if (read > 0) {
                        val db = HybridVoiceVad.computeRmsDb(buf, read)
                        try { listener.rmsChanged(db.toFloat()) } catch (_: Exception) {}
                        val now = System.currentTimeMillis()
                        if (db >= HybridVoiceVad.SPEECH_RMS_THRESHOLD_DB) {
                            if (!spoke) {
                                spoke = true
                                try { listener.beginningOfSpeech() } catch (_: Exception) {}
                            }
                            lastSpeechAt = now
                        }
                        if (HybridVoiceVad.shouldStopOnSilence(spoke, now - lastSpeechAt, now - startedAt)) {
                            break
                        }
                    }
                }
                try { listener.endOfSpeech() } catch (_: Exception) {}
                // Nếu hệ thống thiếu hoàn toàn bộ STT bên ngoài, báo lỗi không khớp sạch để UI nhắc người dùng dùng Phone-as-TV-Mic
                listener.error(if (spoke) SpeechRecognizer.ERROR_NO_MATCH else SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
            } catch (e: Exception) {
                Log.w("DuyVoiceRec", "AudioRecord fallback error: ${e.message}")
                try { listener.error(SpeechRecognizer.ERROR_AUDIO) } catch (_: Exception) {}
            } finally {
                captureActive = false
                try { recorder?.stop() } catch (_: Exception) {}
                try { recorder?.release() } catch (_: Exception) {}
            }
        }.apply { start() }
    }

    override fun onStopListening(listener: Callback?) {
        captureActive = false
    }

    override fun onCancel(listener: Callback?) {
        captureActive = false
        captureThread?.interrupt()
    }
}
