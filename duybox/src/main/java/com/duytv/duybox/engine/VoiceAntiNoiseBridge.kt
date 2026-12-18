package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Cầu Nối Giọng Nói Chống Nhiễu Loa TV (Voice Anti-Noise Bridge):
 * - Nhận thức rõ vật lý âm học: khi điện thoại đặt sát loa TV (~30cm), AEC nội bộ Android bị mù qua HDMI.
 * - Tự động ưu tiên định tuyến đầu vào âm thanh sạch nhất:
 *     1) Bluetooth Voice Remote (G20S Pro BT / SHIELD / Google TV Remote — mic sát miệng 15cm, sạch 100%)
 *     2) USB Audio Mic (Mic hội nghị / USB rời kéo ra bàn trà)
 *     3) Mic nội bộ điện thoại (kèm cảnh báo trung thực khi đang xuất HDMI gần loa TV)
 * - Tự động hạ tiếng / tạm dừng DuyTV tức thì (xử lý cả Passthrough Dolby/DTS vốn phớt lờ AudioFocus!),
 *   thu lệnh xong tự khôi phục âm thanh mượt mà.
 */
object VoiceAntiNoiseBridge {
    private const val PREFS = "duybox_voice_prefs"
    private const val KEY_PASSTHROUGH_MODE = "hdmi_passthrough_audio"
    private const val KEY_WIFI_SOFA_VOICE_AUTO = "wifi_sofa_voice_auto"
    private const val KEY_WIFI_CONTINUOUS_LISTEN = "wifi_continuous_listen"

    enum class MicRouteType(val badge: String) {
        BLUETOOTH_VOICE_REMOTE("🎧 Mic Remote BT"),
        USB_AUDIO_MIC("🎙️ Mic USB Ngoài"),
        PHONE_INTERNAL_MIC("📱 Mic Điện Thoại")
    }

    enum class DuckPolicy {
        MEDIA_SESSION_PAUSE_PASSTHROUGH,
        AUDIO_FOCUS_DUCK_10PCT
    }

    fun isPassthroughAudioEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_PASSTHROUGH_MODE, false)

    fun setPassthroughAudioEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_PASSTHROUGH_MODE, enabled).apply()
    }

    fun isWifiSofaVoiceAutoEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIFI_SOFA_VOICE_AUTO, true)

    fun setWifiSofaVoiceAutoEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_WIFI_SOFA_VOICE_AUTO, enabled).apply()
    }

    fun isContinuousWifiVoiceEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_WIFI_CONTINUOUS_LISTEN, false)

    fun setContinuousWifiVoiceEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_WIFI_CONTINUOUS_LISTEN, enabled).apply()
    }

    /**
     * Khi điều khiển TV không dây qua Wi-Fi (điện thoại cầm trên ghế sofa, cách xa loa TV -> rất ít nhiễu),
     * tự động kích hoạt chế độ Giọng Nói Sofa. Ngược lại nếu cắm dây cục bộ sát loa TV thì KHÔNG tự bật nghe liên tục.
     */
    fun shouldAutoActivateSofaVoice(targetTvIp: String, autoEnabled: Boolean): Boolean {
        val clean = targetTvIp.trim()
        return autoEnabled && clean.isNotEmpty() && clean != WirelessTvCastEngine.LOCAL_HOST_IP
    }

    fun selectBestMicRoute(availableInputDeviceTypes: List<Int>): MicRouteType {
        val hasBt = availableInputDeviceTypes.any { type ->
            type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        if (hasBt) return MicRouteType.BLUETOOTH_VOICE_REMOTE

        val hasUsb = availableInputDeviceTypes.any { type ->
            type == AudioDeviceInfo.TYPE_USB_DEVICE || type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        if (hasUsb) return MicRouteType.USB_AUDIO_MIC

        return MicRouteType.PHONE_INTERNAL_MIC
    }

    fun resolveDuckPolicy(isPassthroughMode: Boolean): DuckPolicy {
        return if (isPassthroughMode) {
            DuckPolicy.MEDIA_SESSION_PAUSE_PASSTHROUGH
        } else {
            DuckPolicy.AUDIO_FOCUS_DUCK_10PCT
        }
    }

    fun evaluateAcousticRiskHint(route: MicRouteType, hasExternalTv: Boolean): String {
        return when (route) {
            MicRouteType.BLUETOOTH_VOICE_REMOTE ->
                "🎧 Đang dùng Mic Remote Bluetooth (sát miệng) — chống nhiễu loa TV 100%!"
            MicRouteType.USB_AUDIO_MIC ->
                "🎙️ Đang dùng Mic USB ngoài — đặt gần sofa để bắt giọng chuẩn nhất."
            MicRouteType.PHONE_INTERNAL_MIC ->
                if (hasExternalTv) {
                    "⚠️ Mic máy gần loa TV dễ nhiễu — ưu tiên Remote Bluetooth hoặc Loa AI bàn trà (:8888)."
                } else {
                    "📱 Mic điện thoại sẵn sàng (tự hạ tiếng DuyTV khi thu lệnh)."
                }
        }
    }

    fun detectActiveMicRoute(context: Context): MicRouteType {
        return try {
            val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return MicRouteType.PHONE_INTERNAL_MIC
            val inputs = am.getDevices(AudioManager.GET_DEVICES_INPUTS).map { it.type }
            selectBestMicRoute(inputs)
        } catch (_: Exception) {
            MicRouteType.PHONE_INTERNAL_MIC
        }
    }

    /**
     * Bảo vệ phiên thu âm: Xin AudioFocus + kích hoạt Bluetooth SCO (nếu có) + tạm dừng DuyTV nếu Passthrough.
     */
    class VoiceSessionGuard(private val context: Context) {
        private val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        private var focusRequest: AudioFocusRequest? = null
        private var pausedDuyTv = false
        private var btScoStarted = false

        fun acquire(scope: CoroutineScope) {
            val passthrough = isPassthroughAudioEnabled(context)
            val policy = resolveDuckPolicy(passthrough)

            // 1. Xin AudioFocus chuẩn Android (hạ nền hoặc tạm dừng)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && am != null) {
                    val gain = if (policy == DuckPolicy.MEDIA_SESSION_PAUSE_PASSTHROUGH) {
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
                    } else {
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
                    }
                    val req = AudioFocusRequest.Builder(gain)
                        .setAudioAttributes(
                            AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build()
                        )
                        .build()
                    focusRequest = req
                    am.requestAudioFocus(req)
                }
            } catch (_: Exception) {}

            // 2. Nếu bật HDMI Passthrough (Dolby/DTS), AudioFocus bị TV phớt lờ -> ép DuyTV tạm dừng phát
            if (policy == DuckPolicy.MEDIA_SESSION_PAUSE_PASSTHROUGH) {
                pausedDuyTv = true
                scope.launch(Dispatchers.IO) {
                    CecAndTvControlBridge.sendCommandToLocalDuyTv(context, "tạm dừng")
                }
            }

            // 3. Tự động chuyển đường thu sang Bluetooth Voice Remote (API 31+ setCommunicationDevice)
            try {
                if (am != null && detectActiveMicRoute(context) == MicRouteType.BLUETOOTH_VOICE_REMOTE) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val btDev = am.availableCommunicationDevices.firstOrNull {
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
                        }
                        if (btDev != null) {
                            btScoStarted = am.setCommunicationDevice(btDev)
                        }
                    } else {
                        @Suppress("DEPRECATION")
                        am.startBluetoothSco()
                        btScoStarted = true
                    }
                }
            } catch (_: Exception) {}
        }

        fun release(scope: CoroutineScope) {
            try {
                if (btScoStarted && am != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        am.clearCommunicationDevice()
                    } else {
                        @Suppress("DEPRECATION")
                        am.stopBluetoothSco()
                    }
                }
            } catch (_: Exception) {}
            btScoStarted = false

            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && am != null) {
                    focusRequest?.let { am.abandonAudioFocusRequest(it) }
                }
            } catch (_: Exception) {}
            focusRequest = null

            if (pausedDuyTv) {
                pausedDuyTv = false
                scope.launch(Dispatchers.IO) {
                    CecAndTvControlBridge.sendCommandToLocalDuyTv(context, "tiếp tục")
                }
            }
        }
    }

    /**
     * Phiên nghe lệnh giọng nói tiếng Việt 1 chạm có bảo vệ chống nhiễu loa TV.
     * Trả về hàm hủy (cancel) để dọn tài nguyên khi đóng màn hình.
     */
    fun startVietnameseVoiceCapture(
        context: Context,
        scope: CoroutineScope,
        onStatus: (String) -> Unit,
        onTranscript: (String) -> Unit
    ): () -> Unit {
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStatus("⚠️ Thiết bị chưa cài dịch vụ nhận diện giọng nói — dùng ô nhập DuyAI hoặc Loa AI :8888.")
            return {}
        }

        val route = detectActiveMicRoute(context)
        val guard = VoiceSessionGuard(context)
        guard.acquire(scope)
        onStatus("🎙️ Đang nghe (${route.badge}) — hãy nói lệnh...")

        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        var finished = false
        val cleanup = {
            if (!finished) {
                finished = true
                guard.release(scope)
                try { recognizer.destroy() } catch (_: Exception) {}
            }
        }

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                onStatus("🧠 Đang phân tích lệnh...")
            }
            override fun onError(error: Int) {
                cleanup()
                onStatus("⚠️ Không nghe rõ lệnh (mã $error) — thử đưa Mic Bluetooth gần miệng hoặc giảm loa TV.")
            }
            override fun onResults(results: Bundle?) {
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull().orEmpty().trim()
                cleanup()
                if (spoken.isNotEmpty()) {
                    onTranscript(spoken)
                } else {
                    onStatus("⚠️ Không nhận được giọng nói.")
                }
            }
            override fun onPartialResults(partialResults: Bundle?) {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            recognizer.startListening(intent)
        } catch (_: Exception) {
            cleanup()
            onStatus("⚠️ Không khởi chạy được bộ thu âm — kiểm tra quyền Micro.")
        }

        return {
            try { recognizer.cancel() } catch (_: Exception) {}
            cleanup()
        }
    }

    /**
     * Thực thi câu lệnh tiếng Việt qua DuyAiBrainEngine (hỗ trợ tên đánh thức tùy chỉnh "Lâm ơi" / đổi tên bất kỳ).
     * Khi requireWakeWord = true (nghe liên tục rảnh tay), bỏ qua câu nói thường không gọi đúng tên trợ lý.
     */
    suspend fun executeNaturalCommand(
        context: Context,
        rawText: String,
        requireWakeWord: Boolean = false
    ): String {
        val wakeName = DuyAiBrainEngine.getWakeName(context)
        if (requireWakeWord && !DuyAiBrainEngine.containsWakeWord(rawText, wakeName)) {
            return "🤫 Bỏ qua tiếng nền (chưa gọi \"$wakeName ơi\")"
        }
        val memories = DuyAiBrainEngine.loadMemories(context)
        return when (val res = DuyAiBrainEngine.classifyIntent(rawText, memories, wakeName)) {
            is DuyAiBrainEngine.AiDispatchResult.RenameAssistant -> {
                val saved = DuyAiBrainEngine.setWakeName(context, res.newName)
                "✅ Đã đổi tên trợ lý thành \"$saved ơi\"! Từ giờ gọi \"$saved ơi + câu lệnh\"."
            }
            is DuyAiBrainEngine.AiDispatchResult.CastYouTube -> {
                val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                    context = context,
                    mediaUrl = res.url,
                    title = res.label,
                    usePhoneProxy = false
                )
                "📺 ${res.label} → $msg"
            }
            is DuyAiBrainEngine.AiDispatchResult.MemorySaved -> {
                DuyAiBrainEngine.addMemory(context, res.reply)
                "🧠 Đã ghi nhớ: ${res.reply}"
            }
            is DuyAiBrainEngine.AiDispatchResult.MemoryRecall -> "📋 ${res.reply}"
            is DuyAiBrainEngine.AiDispatchResult.TvPower -> CecAndTvControlBridge.powerTv(context, res.turnOn)
            is DuyAiBrainEngine.AiDispatchResult.FanSpeed -> {
                DuyBoxHardwareCore.setFanAuto(context, false)
                DuyBoxHardwareCore.setManualFanDuty(context, res.dutyPct)
                CecAndTvControlBridge.syncFanPwmToEsp32(context, res.dutyPct)
                "🌀 Đã đặt quạt tản nhiệt ${res.dutyPct}%"
            }
            is DuyAiBrainEngine.AiDispatchResult.TvVolume -> {
                val ep = if (res.delta > 0) "/api/cec/vol_up" else "/api/cec/vol_down"
                CecAndTvControlBridge.sendEsp32CecAction(context, ep)
                if (res.delta > 0) "🔊 Đã tăng âm lượng Tivi (CEC)" else "🔉 Đã giảm âm lượng Tivi (CEC)"
            }
            is DuyAiBrainEngine.AiDispatchResult.ForwardToDuyTv -> {
                val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, res.command)
                msg
            }
        }
    }

    /**
     * Vòng nghe giọng nói rảnh tay liên tục dành riêng cho chế độ điều khiển TV qua Wi-Fi (điện thoại đặt gần người dùng):
     * Tự động lặp nghe mượt mà và lập tức dừng nếu chuyển về chế độ cắm dây sát TV.
     */
    fun startWifiSofaContinuousLoop(
        context: Context,
        scope: CoroutineScope,
        onStatus: (String) -> Unit,
        onCommandExecuted: (String) -> Unit
    ): () -> Unit {
        var stopped = false
        var activeCancel: (() -> Unit)? = null

        fun scheduleNext(delayMs: Long) {
            if (stopped) return
            if (!shouldAutoActivateSofaVoice(WirelessTvCastEngine.getActiveTargetIp(context), true)) {
                onStatus("🔌 Đã tạm dừng tự nghe vì chuyển sang chế độ cục bộ gần TV.")
                return
            }
            scope.launch(Dispatchers.Main) {
                kotlinx.coroutines.delay(delayMs)
                if (stopped) return@launch
                activeCancel = startVietnameseVoiceCapture(
                    context = context,
                    scope = scope,
                    onStatus = { status ->
                        if (!stopped) {
                            onStatus(status)
                            if (status.startsWith("⚠️ Không nghe rõ") || status.startsWith("⚠️ Không nhận được")) {
                                scheduleNext(1600L)
                            }
                        }
                    },
                    onTranscript = { spoken ->
                        scope.launch {
                            val reply = executeNaturalCommand(context, spoken, requireWakeWord = true)
                            if (!stopped) {
                                onCommandExecuted("🎙️ \"$spoken\" → $reply")
                                scheduleNext(900L)
                            }
                        }
                    }
                )
            }
        }

        val targetName = WirelessTvCastEngine.getActiveTargetName(context)
        val wakeName = DuyAiBrainEngine.getWakeName(context)
        onStatus("🟢 Tự nghe \"$wakeName ơi + lệnh\" đang BẬT → $targetName")
        scheduleNext(300L)

        return {
            stopped = true
            activeCancel?.invoke()
        }
    }
}
