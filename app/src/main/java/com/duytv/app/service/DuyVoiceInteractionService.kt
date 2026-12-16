package com.duytv.app.service

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.util.Log
import com.duytv.app.MainActivity
import com.duytv.app.VoiceOverlayActivity
import java.util.concurrent.atomic.AtomicLong

// [VERIFIED-GOLDEN: system-default-voice-assistant | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
/**
 * Trọng tài chống kích hoạt kép (350ms atomic debounce) giữa 3 lớp bắt phím giọng nói:
 * 1) DuyVoiceInteractionSession (ROLE_ASSISTANT chính chủ - ưu tiên số 1, 0ms chớp Google)
 * 2) DuyVoiceAccessibilityService.onKeyEvent (bắt phím cứng OEM)
 * 3) DuyVoiceAccessibilityService.onAccessibilityEvent (chặn Katniss/Google fallback)
 */
object VoiceTriggerArbitrator {
    enum class Source { VOICE_INTERACTION_SESSION, ACCESSIBILITY_KEY, GOOGLE_OVERLAY_INTERCEPT }

    internal const val DEBOUNCE_WINDOW_MS = 350L
    private val lastTriggerElapsedMs = AtomicLong(0L)

    @Volatile
    var lastTriggerSource: Source? = null
        private set

    fun tryAcquire(source: Source, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        while (true) {
            val prev = lastTriggerElapsedMs.get()
            if (prev > 0L && nowMs - prev < DEBOUNCE_WINDOW_MS) {
                return false
            }
            if (lastTriggerElapsedMs.compareAndSet(prev, nowMs)) {
                lastTriggerSource = source
                return true
            }
        }
    }

    internal fun resetForTest() {
        lastTriggerElapsedMs.set(0L)
        lastTriggerSource = null
    }
}

/**
 * Kiểm tra & tạo Intent 1-chạm đặt DuyTV làm Trợ Lý Giọng Nói Mặc Định duy nhất của hệ điều hành
 * (Triệt tiêu hoàn toàn Google Voice / Katniss / Chooser popup trên TV, TV Box & Điện thoại Android).
 */
object AssistantRoleHelper {
    const val INTERACTION_SERVICE_COMPONENT = "com.duytv.app/com.duytv.app.service.DuyVoiceInteractionService"

    fun isDefaultAssistant(context: Context): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                    return true
                }
            }
            val assistant = Settings.Secure.getString(context.contentResolver, "assistant").orEmpty()
            val vis = Settings.Secure.getString(context.contentResolver, "voice_interaction_service").orEmpty()
            assistant.contains(context.packageName, ignoreCase = true) ||
                vis.contains(context.packageName, ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    fun createSetDefaultAssistantIntent(context: Context): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val rm = context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && !rm.isRoleHeld(RoleManager.ROLE_ASSISTANT)) {
                    return rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
                }
            } catch (_: Exception) {}
        }
        return Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Tìm RecognitionService của hệ thống KHÁC DuyTV (VD: Google Speech / Katniss STT nền)
     * để tránh đệ quy vòng lặp khi DuyTV đã thay thế Google làm VoiceInteractionService mặc định.
     */
    fun resolveExternalRecognitionComponent(context: Context): ComponentName? {
        return try {
            val pm = context.packageManager
            val services = pm.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            val preferred = services.firstOrNull { ri ->
                val pkg = ri.serviceInfo?.packageName.orEmpty()
                pkg.isNotBlank() && pkg != context.packageName &&
                    (pkg.contains("google", ignoreCase = true) || pkg.contains("katniss", ignoreCase = true))
            } ?: services.firstOrNull { ri ->
                val pkg = ri.serviceInfo?.packageName.orEmpty()
                pkg.isNotBlank() && pkg != context.packageName
            }
            preferred?.serviceInfo?.let { ComponentName(it.packageName, it.name) }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Dịch vụ Trợ Lý Giọng Nói cấp hệ điều hành (ROLE_ASSISTANT / BIND_VOICE_INTERACTION).
 * Khi được đặt mặc định, nút Micro trên Remote TV hoặc nút Home/Mic trên Điện thoại sẽ gọi thẳng
 * vào DuyVoiceInteractionSession thay vì Google Assistant — không chớp Google, không hiện bảng chọn.
 */
class DuyVoiceInteractionService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        Log.i("DuyVoiceAssistant", "DuyVoiceInteractionService READY — Đã nắm quyền Trợ Lý Giọng Nói Mặc Định!")
    }
}

class DuyVoiceInteractionSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession {
        return DuyVoiceInteractionSession(this)
    }
}

class DuyVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        if (!VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.VOICE_INTERACTION_SESSION)) {
            hide()
            return
        }
        try {
            if (MainActivity.isActivityInForeground) {
                MainActivity.dispatchVoiceKeyFromOverlay()
            } else {
                val intent = Intent(context, VoiceOverlayActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        startAssistantActivity(intent)
                    } else {
                        context.startActivity(intent)
                    }
                } catch (_: Exception) {
                    context.startActivity(intent)
                }
            }
        } catch (e: Exception) {
            Log.w("DuyVoiceAssistant", "onShow launch error: ${e.message}")
        } finally {
            hide()
        }
    }
}
// [/VERIFIED-GOLDEN]
