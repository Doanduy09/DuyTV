package com.duytv.app.util

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.duytv.app.MainActivity
import com.duytv.app.service.AssistantRoleHelper
import com.duytv.app.service.DuyVoiceAccessibilityService

/**
 * VoiceTakeoverManager:
 * - Tự động thay thế nút Micro Google Voice (Katniss / Google Assistant / FPT Voice) trên bất kỳ TV / TV Box nào
 *   ngay từ khi cài đặt DuyTV mà không làm mất luồng thu âm Bluetooth Remote của KatnissRecognitionService.
 * - Tầng 1 (0-chạm): khi có WRITE_SECURE_SETTINGS, tự động bật DuyVoiceAccessibilityService một cách idempotent.
 * - Tầng 2 (1-chạm TV): lọc sạch dead stub (Stubs$SettingsStub / EmptyStubActivity) để mở đúng màn hình Cài đặt thật.
 */
object VoiceTakeoverManager {
    const val ACCESSIBILITY_SERVICE_COMPONENT = "com.duytv.app/com.duytv.app.service.DuyVoiceAccessibilityService"
    private const val PREFS_NAME = "duytv_voice_takeover_prefs"
    private const val KEY_ONBOARDING_DISMISSED_EPOCH = "onboarding_dismissed_epoch"
    private const val CURRENT_ONBOARDING_EPOCH = 2
    private const val TV_SETUP_GUIDE_TOAST =
        "👉 Chọn: Tùy chọn thiết bị ➔ Hỗ trợ tiếp cận (Accessibility) ➔ DuyTV Điều Khiển Giọng Nói ➔ BẬT"
    private const val SETUP_BOUNCE_CHECK_EARLY_MS = 300L
    private const val SETUP_BOUNCE_WATCHDOG_MS = 850L
    private const val REQUEST_CODE_ROLE_ASSISTANT = 902

    private fun getPrefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    internal fun isVoiceRemoteKey(keyCode: Int, scanCode: Int): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOICE_ASSIST ||
            keyCode == KeyEvent.KEYCODE_ASSIST ||
            keyCode == KeyEvent.KEYCODE_SEARCH
        ) {
            return true
        }
        // Linux evdev voice scancodes (KEY_VOICECOMMAND=582, KEY_ASSISTANT=583, KEY_SEARCH=217)
        // when vendor .kl leaves them unmapped as KEYCODE_UNKNOWN
        return keyCode == KeyEvent.KEYCODE_UNKNOWN && (scanCode == 582 || scanCode == 583 || scanCode == 217)
    }

    internal fun isStubSettingsComponent(pkg: String?, cls: String?): Boolean {
        if (pkg.isNullOrBlank() || cls.isNullOrBlank()) return true
        return pkg.contains("frameworkpackagestubs", ignoreCase = true) ||
            pkg.contains(".stub", ignoreCase = true) ||
            cls.contains("Stub", ignoreCase = true) ||
            cls.contains("Empty", ignoreCase = true) ||
            cls.contains("Dummy", ignoreCase = true) ||
            cls.contains("NoOp", ignoreCase = true) ||
            cls.endsWith("FallbackHome", ignoreCase = true)
    }

    internal fun normalizeFlatComponent(raw: String): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val slashIdx = clean.indexOf('/')
        if (slashIdx <= 0 || slashIdx >= clean.length - 1) return null
        val pkg = clean.substring(0, slashIdx).trim()
        val rawCls = clean.substring(slashIdx + 1).trim()
        if (pkg.isEmpty() || rawCls.isEmpty()) return null
        val fullCls = if (rawCls.startsWith(".")) "$pkg$rawCls" else rawCls
        return "$pkg/$fullCls"
    }

    internal fun mergeEnabledAccessibilityServices(
        currentRaw: String?,
        targetFlatComponent: String = ACCESSIBILITY_SERVICE_COMPONENT
    ): String {
        val normalizedTarget = normalizeFlatComponent(targetFlatComponent) ?: targetFlatComponent.trim()
        val entries = LinkedHashMap<String, String>()
        currentRaw.orEmpty().split(':').forEach { token ->
            val trimmed = token.trim()
            if (trimmed.isNotEmpty()) {
                val key = normalizeFlatComponent(trimmed) ?: trimmed
                entries.putIfAbsent(key, trimmed)
            }
        }
        if (!entries.containsKey(normalizedTarget)) {
            entries[normalizedTarget] = normalizedTarget
        }
        return entries.values.joinToString(":")
    }

    internal fun shouldInterceptExternalVoiceOverlay(pkg: String?, className: String?): Boolean {
        val p = pkg?.trim().orEmpty()
        if (p.isEmpty()) return false
        val cls = className?.trim().orEmpty()
        if (cls.contains("Settings", ignoreCase = true) ||
            cls.contains("Setup", ignoreCase = true) ||
            cls.contains("Onboarding", ignoreCase = true) ||
            cls.contains("Permission", ignoreCase = true) ||
            cls.contains("GrantPermissions", ignoreCase = true)
        ) {
            return false
        }
        if (p == "com.google.android.katniss") return true
        if (p == "com.google.android.googlequicksearchbox") {
            return cls.contains("Assist", ignoreCase = true) ||
                cls.contains("Voice", ignoreCase = true) ||
                cls.contains("Nga", ignoreCase = true) ||
                cls.contains("VoiceSearch", ignoreCase = true)
        }
        if (p == "com.fpt.voice") return true
        if (p.startsWith("com.fpt", ignoreCase = true)) {
            val isVoiceOverlay = cls.contains("Voice", ignoreCase = true) ||
                cls.contains("Assist", ignoreCase = true) ||
                cls.contains("Speech", ignoreCase = true)
            val isNormalAppUi = cls.contains("Player", ignoreCase = true) ||
                cls.contains("Video", ignoreCase = true) ||
                cls.contains("Main", ignoreCase = true) ||
                cls.contains("Home", ignoreCase = true) ||
                cls.contains("Login", ignoreCase = true)
            return isVoiceOverlay && !isNormalAppUi
        }
        return false
    }

    fun isVoiceTakeoverActive(context: Context): Boolean {
        return DuyVoiceAccessibilityService.isServiceConnected() ||
            AssistantRoleHelper.isDefaultAssistant(context)
    }

    fun hasGoogleOrVoiceRemoteCapability(context: Context): Boolean {
        if (HardwareOptimizer.isTvDevice(context)) return true
        val hasKatniss = try {
            context.packageManager.getPackageInfo("com.google.android.katniss", 0) != null
        } catch (_: Exception) {
            false
        }
        if (hasKatniss) return true
        return AssistantRoleHelper.resolveExternalRecognitionComponent(context) != null
    }

    fun trySilentAutoTakeover(context: Context): Boolean {
        val appCtx = context.applicationContext
        val hasWriteSecure = ContextCompat.checkSelfPermission(
            appCtx,
            "android.permission.WRITE_SECURE_SETTINGS"
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasWriteSecure) {
            return isVoiceTakeoverActive(appCtx)
        }
        return try {
            val cr = appCtx.contentResolver
            val curServices = Settings.Secure.getString(
                cr,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            )
            val merged = mergeEnabledAccessibilityServices(curServices, ACCESSIBILITY_SERVICE_COMPONENT)
            if (merged != curServices.orEmpty()) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, merged)
            }
            val curEnabled = try {
                Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0)
            } catch (_: Exception) {
                0
            }
            if (curEnabled != 1) {
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            }

            // Trên Điện thoại / Tablet (không phải TV), đặt luôn ROLE_ASSISTANT / VoiceInteractionService.
            // Trên Android TV (FEATURE_LEANBACK), giữ nguyên KatnissVoiceInteractionService nền để không ngắt ống âm thanh micro BLE trên remote!
            if (!HardwareOptimizer.isTvDevice(appCtx)) {
                val externalRec = AssistantRoleHelper.resolveExternalRecognitionComponent(appCtx)?.flattenToString()
                val curRec = Settings.Secure.getString(cr, "voice_recognition_service").orEmpty()
                if (!externalRec.isNullOrBlank() &&
                    (curRec.isBlank() || curRec.contains(appCtx.packageName, ignoreCase = true))
                ) {
                    Settings.Secure.putString(cr, "voice_recognition_service", externalRec)
                }
                val curVis = Settings.Secure.getString(cr, "voice_interaction_service").orEmpty()
                if (curVis != AssistantRoleHelper.INTERACTION_SERVICE_COMPONENT) {
                    Settings.Secure.putString(cr, "voice_interaction_service", AssistantRoleHelper.INTERACTION_SERVICE_COMPONENT)
                }
                val curAssist = Settings.Secure.getString(cr, "assistant").orEmpty()
                if (curAssist != AssistantRoleHelper.INTERACTION_SERVICE_COMPONENT) {
                    Settings.Secure.putString(cr, "assistant", AssistantRoleHelper.INTERACTION_SERVICE_COMPONENT)
                }
            }
            true
        } catch (_: Exception) {
            isVoiceTakeoverActive(appCtx)
        }
    }

    fun shouldShowFirstInstallTakeoverPrompt(context: Context): Boolean {
        val appCtx = context.applicationContext
        trySilentAutoTakeover(appCtx)
        if (isVoiceTakeoverActive(appCtx)) return false
        if (!HardwareOptimizer.isTvDevice(appCtx)) return false
        return getPrefs(appCtx).getInt(KEY_ONBOARDING_DISMISSED_EPOCH, 0) < CURRENT_ONBOARDING_EPOCH
    }

    fun markOnboardingDismissed(context: Context) {
        getPrefs(context.applicationContext).edit()
            .putInt(KEY_ONBOARDING_DISMISSED_EPOCH, CURRENT_ONBOARDING_EPOCH)
            .apply()
    }

    private fun canLaunchRealActivity(pm: PackageManager, intent: Intent): Boolean {
        val resolved = try { pm.resolveActivity(intent, 0) } catch (_: Exception) { null } ?: return false
        return !isStubSettingsComponent(resolved.activityInfo?.packageName, resolved.activityInfo?.name)
    }

    private fun unwrapActivity(ctx: Context): Activity? {
        var current: Context? = ctx
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    private fun launchTvRootSettingsFallback(context: Context): Boolean {
        val pm = context.packageManager
        val rootCandidates = listOf(
            Intent().setComponent(
                ComponentName("com.android.tv.settings", "com.android.tv.settings.MainSettings")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        for (intent in rootCandidates) {
            if (!canLaunchRealActivity(pm, intent)) continue
            try {
                context.startActivity(intent)
                Toast.makeText(context, TV_SETUP_GUIDE_TOAST, Toast.LENGTH_LONG).show()
                return true
            } catch (_: Throwable) {}
        }
        Toast.makeText(context, TV_SETUP_GUIDE_TOAST, Toast.LENGTH_LONG).show()
        return false
    }

    fun launchVoiceTakeoverSetup(context: Context): Boolean {
        val pm = context.packageManager
        val isTv = HardwareOptimizer.isTvDevice(context)
        if (isTv) {
            // TUYỆT ĐỐI KHÔNG gọi RoleManager.createRequestRoleIntent(ROLE_ASSISTANT) trên Android TV:
            // Trên Android 10 (FPT Play 650), nó trỏ tới RequestRoleActivity và tự finish() trong 15ms khi có FLAG_ACTIVITY_NEW_TASK!
            val directAccessibilityCandidates = listOf(
                Intent().setComponent(
                    ComponentName("com.android.tv.settings", "com.android.tv.settings.accessibility.AccessibilityActivity")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                Intent().setComponent(
                    ComponentName("com.android.tv.settings", "com.android.tv.settings.system.AccessibilityActivity")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            for (intent in directAccessibilityCandidates) {
                if (!canLaunchRealActivity(pm, intent)) continue
                try {
                    val appCtx = context.applicationContext
                    context.startActivity(intent)
                    Toast.makeText(context, TV_SETUP_GUIDE_TOAST, Toast.LENGTH_LONG).show()
                    val handler = Handler(Looper.getMainLooper())
                    var pausedAway = !MainActivity.isActivityInForeground
                    handler.postDelayed({
                        if (!MainActivity.isActivityInForeground) pausedAway = true
                    }, SETUP_BOUNCE_CHECK_EARLY_MS)
                    handler.postDelayed({
                        // Nếu sau 850ms MainActivity vẫn đang foreground (OEM stub không mở hoặc bật rồi đóng ngay trả về DuyTV),
                        // tự động đẩy thẳng vào Cài đặt gốc com.android.tv.settings/.MainSettings!
                        if (MainActivity.isActivityInForeground) {
                            launchTvRootSettingsFallback(if (pausedAway) appCtx else context)
                        }
                    }, SETUP_BOUNCE_WATCHDOG_MS)
                    return true
                } catch (_: Throwable) {}
            }
            return launchTvRootSettingsFallback(context)
        }

        // Điện thoại / Tablet: giữ luồng ROLE_ASSISTANT không kèm FLAG_ACTIVITY_NEW_TASK khi có Activity để giữ callingPackage
        val activity = unwrapActivity(context)
        if (activity != null) {
            val roleIntent = AssistantRoleHelper.createSetDefaultAssistantIntent(activity)
            if (canLaunchRealActivity(pm, roleIntent)) {
                try {
                    @Suppress("DEPRECATION")
                    activity.startActivityForResult(roleIntent, REQUEST_CODE_ROLE_ASSISTANT)
                    Toast.makeText(context, "👉 Chọn DuyTV làm Trợ lý giọng nói mặc định", Toast.LENGTH_LONG).show()
                    return true
                } catch (_: Throwable) {}
            }
        }
        val mobileCandidates = listOf(
            Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to "👉 Chọn DuyTV làm Trợ lý mặc định",
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to "👉 Bật DuyTV Điều Khiển Giọng Nói",
            Intent(Settings.ACTION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) to "👉 Vào Hỗ trợ tiếp cận ➔ Bật DuyTV Điều Khiển Giọng Nói"
        )
        for ((intent, toastMsg) in mobileCandidates) {
            if (!canLaunchRealActivity(pm, intent)) continue
            try {
                context.startActivity(intent)
                Toast.makeText(context, toastMsg, Toast.LENGTH_LONG).show()
                return true
            } catch (_: Throwable) {}
        }
        Toast.makeText(context, TV_SETUP_GUIDE_TOAST, Toast.LENGTH_LONG).show()
        return false
    }
}
