package com.duytv.app.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Dự phòng nhận diện giọng nói KHÔNG CẦN GMS (Zero-GMS Direct-Mic Fallback):
 * - Dành cho Huawei HarmonyOS, Amazon FireOS, Android Box nội địa & Xiaomi HyperOS China ROM (WOYCNXM).
 * - Ghi âm trực tiếp bằng AudioRecord chuẩn Android (16kHz PCM mono, tối đa 4.5s, tự ngắt khi im lặng),
 *   đóng gói WAV gọn trong RAM (~60–140KB, 0 thư viện native .so -> chuẩn 16KB page size Android 16)
 *   và giải mã lệnh tiếng Việt qua Gemini Audio API.
 */
object DirectMicVoiceFallback {
    private const val TAG = "DirectMicVoiceFallback"
    private const val SAMPLE_RATE = 16000
    private const val MAX_RECORD_MS = 4500L
    private const val SILENCE_STOP_MS = 1100L
    private const val VOICE_RMS_THRESHOLD = 420.0

    private val isRecording = AtomicBoolean(false)

    private val sttClient by lazy {
        SharedHttpClients.newClientBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(9, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    fun canUseDirectMicFallback(context: Context): Boolean {
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPerm) return false
        return GeminiVoiceClient.geminiDirectApiKey.isNotBlank() ||
            GeminiVoiceClient.hermesHostUrl.isNotBlank()
    }

    fun cancelActiveRecording() {
        isRecording.set(false)
    }

    /**
     * Ghi âm và phiên âm nền (gọi callback trên luồng gọi thông qua handler của caller).
     */
    fun recordAndTranscribeAsync(
        context: Context,
        onRmsDb: (Float) -> Unit,
        onProcessing: () -> Unit,
        onTranscript: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (!canUseDirectMicFallback(context)) {
            onError("Thiết bị không có Google Voice. Hãy cấp quyền Micro và cấu hình Gemini AI để dùng giọng nói không cần GMS.")
            return
        }
        if (!isRecording.compareAndSet(false, true)) return

        Thread({
            var recorder: AudioRecord? = null
            try {
                val minBuf = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT
                ).coerceAtLeast(SAMPLE_RATE / 4)

                @Suppress("MissingPermission")
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    onError("Không thể khởi tạo micro trực tiếp trên thiết bị này")
                    return@Thread
                }

                val pcmOut = ByteArrayOutputStream(SAMPLE_RATE * 2 * 4)
                val shortBuf = ShortArray(1024)
                val byteBuf = ByteArray(shortBuf.size * 2)
                recorder.startRecording()

                val startAt = System.currentTimeMillis()
                var speechDetected = false
                var lastSpeechAt = startAt

                while (isRecording.get() && (System.currentTimeMillis() - startAt) < MAX_RECORD_MS) {
                    val read = recorder.read(shortBuf, 0, shortBuf.size)
                    if (read <= 0) continue

                    var sumSq = 0.0
                    for (i in 0 until read) {
                        val s = shortBuf[i].toInt()
                        sumSq += s * s
                        byteBuf[i * 2] = (s and 0xFF).toByte()
                        byteBuf[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
                    }
                    pcmOut.write(byteBuf, 0, read * 2)

                    val rms = sqrt(sumSq / read.coerceAtLeast(1))
                    onRmsDb((rms / 450.0).toFloat().coerceIn(0f, 10f))
                    val now = System.currentTimeMillis()
                    if (rms >= VOICE_RMS_THRESHOLD) {
                        speechDetected = true
                        lastSpeechAt = now
                    } else if (speechDetected && (now - lastSpeechAt) >= SILENCE_STOP_MS) {
                        break
                    }
                }

                try { recorder.stop() } catch (_: Exception) {}
                val pcmBytes = pcmOut.toByteArray()
                if (!speechDetected || pcmBytes.size < SAMPLE_RATE / 2) {
                    onError("Chưa nghe rõ giọng nói, hãy nói gần micro hơn")
                    return@Thread
                }

                onProcessing()
                val wavBytes = wrapPcmAsWav(pcmBytes, SAMPLE_RATE, 1, 16)
                val transcript = transcribeWavAudio(wavBytes)
                if (!transcript.isNullOrBlank()) {
                    onTranscript(transcript)
                } else {
                    onError("Không thể dịch giọng nói trực tiếp, hãy kiểm tra mạng")
                }
            } catch (e: Exception) {
                Log.w(TAG, "DirectMic fallback failed: ${e.message}")
                onError("Lỗi micro trực tiếp: ${e.message ?: "không rõ"}")
            } finally {
                isRecording.set(false)
                try { recorder?.release() } catch (_: Exception) {}
            }
        }, "duytv-direct-mic").apply { isDaemon = true }.start()
    }

    internal fun wrapPcmAsWav(pcmData: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = (channels * bitsPerSample / 8).toShort()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcmData.size)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign)
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmData.size)
        }.array()
        val out = ByteArray(44 + pcmData.size)
        System.arraycopy(header, 0, out, 0, 44)
        System.arraycopy(pcmData, 0, out, 44, pcmData.size)
        return out
    }

    internal fun transcribeWavAudio(wavBytes: ByteArray): String? {
        val apiKey = GeminiVoiceClient.geminiDirectApiKey.trim()
        val b64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val prompt = "Phiên âm chính xác câu lệnh điều khiển TV tiếng Việt trong đoạn âm thanh sau. " +
            "Chỉ trả về đúng câu chữ người dùng nói (ví dụ: Lâm ơi mở vtv1, tăng âm lượng, tìm phim hành động), không giải thích."

        if (apiKey.isNotBlank()) {
            val payloadStr = JsonObject().apply {
                add("contents", JsonArray().apply {
                    add(JsonObject().apply {
                        add("parts", JsonArray().apply {
                            add(JsonObject().apply { addProperty("text", prompt) })
                            add(JsonObject().apply {
                                add("inline_data", JsonObject().apply {
                                    addProperty("mime_type", "audio/wav")
                                    addProperty("data", b64)
                                })
                            })
                        })
                    })
                })
            }.toString()
            val mediaType = "application/json; charset=utf-8".toMediaType()
            for (model in listOf("gemini-3.5-flash-lite", "gemini-2.5-flash")) {
                try {
                    val req = Request.Builder()
                        .url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                        .header("x-goog-api-key", apiKey)
                        .post(payloadStr.toRequestBody(mediaType))
                        .build()
                    val retryNext = sttClient.newCall(req).execute().use { res ->
                        if (res.code == 404) {
                            Log.d(TAG, "Gemini audio STT ($model) HTTP 404, trying fallback")
                            return@use true
                        }
                        if (!res.isSuccessful) {
                            Log.d(TAG, "Gemini audio STT ($model) HTTP ${res.code}, falling through to LAN")
                            return@use false
                        }
                        val body = res.body?.string().orEmpty()
                        val root = JsonParser.parseString(body).asJsonObject
                        val txt = root.getAsJsonArray("candidates")
                            ?.firstOrNull()?.asJsonObject
                            ?.getAsJsonObject("content")
                            ?.getAsJsonArray("parts")
                            ?.firstOrNull()?.asJsonObject
                            ?.get("text")?.asString
                            ?.trim()
                            ?.trim('"')
                        if (!txt.isNullOrBlank()) return txt
                        false
                    }
                    if (!retryNext) break
                } catch (e: Exception) {
                    Log.d(TAG, "Gemini audio STT ($model) error: ${e.javaClass.simpleName}")
                    break
                }
            }
        }

        // Fallback: OpenAI-compatible LAN multimodal endpoint (hermesHostUrl)
        val lanUrl = GeminiVoiceClient.hermesHostUrl.trim()
        if (lanUrl.isNotBlank()) {
            try {
                val payload = JsonObject().apply {
                    addProperty("model", "gemini-2.5-flash")
                    add("messages", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("role", "user")
                            add("content", JsonArray().apply {
                                add(JsonObject().apply {
                                    addProperty("type", "text")
                                    addProperty("text", prompt)
                                })
                                add(JsonObject().apply {
                                    addProperty("type", "input_audio")
                                    add("input_audio", JsonObject().apply {
                                        addProperty("data", b64)
                                        addProperty("format", "wav")
                                    })
                                })
                            })
                        })
                    })
                }
                val req = Request.Builder()
                    .url(lanUrl)
                    .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                sttClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val root = JsonParser.parseString(res.body?.string().orEmpty()).asJsonObject
                        val txt = root.getAsJsonArray("choices")
                            ?.firstOrNull()?.asJsonObject
                            ?.getAsJsonObject("message")
                            ?.get("content")?.asString
                            ?.trim()
                            ?.trim('"')
                        if (!txt.isNullOrBlank()) return txt
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "LAN multimodal STT error: ${e.message}")
            }
        }
        return null
    }
}
