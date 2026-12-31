package com.duytv.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.material3.Text
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.duytv.app.data.AppCacheManager
import com.duytv.app.data.EpisodeItemDto
import com.duytv.app.data.MovieRepository
import com.duytv.app.ui.components.VoiceOverlay
import com.duytv.app.ui.screens.EpgGridScreen
import com.duytv.app.ui.screens.HomeScreen
import com.duytv.app.ui.screens.MovieDetailScreen
import com.duytv.app.ui.screens.MultiviewScreen
import com.duytv.app.ui.screens.PhotoViewerScreen
import com.duytv.app.ui.screens.PlayerScreen
import com.duytv.app.ui.screens.SearchScreen
import com.duytv.app.ui.theme.DuyTvTheme
import com.duytv.app.util.VoiceAssistantManager
import com.duytv.app.util.VoiceIntentHelper
import com.duytv.app.util.VoiceState
import com.duytv.app.util.VoiceTtsFeedback

sealed class AppScreen {
    object Home : AppScreen()
    data class CategoryHome(val categoryId: String) : AppScreen()
    object Search : AppScreen()
    data class SearchQuery(val query: String) : AppScreen()
    object EpgGrid : AppScreen()
    object Multiview : AppScreen()
    data class Detail(val slug: String) : AppScreen()
    data class PhotoViewer(
        val imagePathOrUrl: String,
        val title: String = "Ảnh từ điện thoại"
    ) : AppScreen()
    data class Player(
        val slug: String,
        val movieTitle: String,
        val episodeName: String,
        val streamUrl: String,
        val posterUrl: String? = null,
        val subtitleUrl: String? = null,
        val initialPositionMs: Long = 0L,
        val backupUrls: List<String> = emptyList(),
        val episodes: List<EpisodeItemDto> = emptyList()
    ) : AppScreen()
}

internal data class TvHomeIntentSpec(
    val action: String,
    val category: String,
    val flags: Int
)

internal object TvHomeExitPolicy {
    fun buildIntentSpec(): TvHomeIntentSpec = TvHomeIntentSpec(
        action = android.content.Intent.ACTION_MAIN,
        category = android.content.Intent.CATEGORY_HOME,
        flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
            android.content.Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
    )

    fun shouldLaunchExplicitHomeOnExit(isTvDevice: Boolean): Boolean = isTvDevice
}

class MainActivity : ComponentActivity() {
    companion object {
        internal fun buildTvHomeLauncherIntent(): android.content.Intent {
            val spec = TvHomeExitPolicy.buildIntentSpec()
            return android.content.Intent(spec.action).apply {
                addCategory(spec.category)
                addFlags(spec.flags)
            }
        }

        var onKeyEventListener: ((android.view.KeyEvent) -> Boolean)? = null
        private const val IDLE_AUTO_KILL_MS = 10 * 60 * 1000L // 10 phút không hoạt động trên Điện thoại / Máy tính bảng

        @Volatile
        var isVideoActivelyPlaying: Boolean = false
            private set

        @Volatile
        var activePlaybackTitle: String = ""
        @Volatile
        var activePlaybackEpisode: String = ""
        @Volatile
        var activePlaybackIsLive: Boolean = false
        @Volatile
        var activePlaybackServer: String = ""
        @Volatile
        var activePlaybackServers: List<String> = emptyList()
        @Volatile
        var activePlaybackPositionMs: Long = 0L
        @Volatile
        var activePlaybackDurationMs: Long = 0L
        @Volatile
        var activePlaybackSlug: String = ""
        @Volatile
        var activePlaybackStreamUrl: String = ""
        @Volatile
        var activePlaybackPosterUrl: String? = null
        @Volatile
        var activeScreenName: String = "home"

        private val _incomingVoicePreDuckUntilMs = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val incomingVoicePreDuckUntilMs: kotlinx.coroutines.flow.StateFlow<Long> = _incomingVoicePreDuckUntilMs

        fun notifyIncomingVoicePreDuck(durationMs: Long = 1800L) {
            _incomingVoicePreDuckUntilMs.value = android.os.SystemClock.elapsedRealtime() + durationMs
        }

        fun updatePlaybackSnapshot(
            playing: Boolean,
            title: String = "",
            episode: String = "",
            isLive: Boolean = false,
            server: String = "",
            servers: List<String> = emptyList(),
            positionMs: Long = 0L,
            durationMs: Long = 0L,
            slug: String = activePlaybackSlug,
            streamUrl: String = activePlaybackStreamUrl,
            posterUrl: String? = activePlaybackPosterUrl
        ) {
            isVideoActivelyPlaying = playing
            activePlaybackTitle = title
            activePlaybackEpisode = episode
            activePlaybackIsLive = isLive
            activePlaybackServer = server
            activePlaybackServers = servers
            activePlaybackPositionMs = positionMs
            activePlaybackDurationMs = durationMs
            if (slug.isNotBlank()) activePlaybackSlug = slug
            if (streamUrl.isNotBlank()) activePlaybackStreamUrl = streamUrl
            if (posterUrl != null) activePlaybackPosterUrl = posterUrl
        }

        @Volatile
        var isActivityInForeground: Boolean = false
            private set

        @Volatile
        var pendingVoiceTrigger: Boolean = false

        @Volatile
        private var globalVoiceManagerRef: java.lang.ref.WeakReference<com.duytv.app.util.VoiceAssistantManager>? = null

        @Volatile
        var playerVoiceManagerRef: java.lang.ref.WeakReference<com.duytv.app.util.VoiceAssistantManager>? = null

        @Volatile
        var inPlaceLiveSwitchHandler: ((AppScreen.Player) -> Boolean)? = null

        @Volatile
        var familyNotificationMessage: String? = null
        var familyNotificationTick by mutableIntStateOf(0)

        fun showFamilyNotification(message: String) {
            val act = activeInstance?.get()
            if (act != null) {
                act.runOnUiThread {
                    familyNotificationMessage = message
                    familyNotificationTick++
                }
            }
        }

        fun returnToHomeFromCast() {
            val act = activeInstance?.get()
            if (act != null) {
                act.runOnUiThread {
                    act.navigateToScreen(AppScreen.Home)
                }
            }
        }

        /**
         * Đánh thức màn hình TV đang ngủ (mWakefulness=Asleep -> Awake, kích hoạt HDMI-CEC One-Touch Play trên SHIELD/TV)
         * và mở Activity vượt qua hoàn toàn rào cản Android 11+ Background Activity Launch (BAL).
         */
        internal fun wakeTvScreen(context: android.content.Context?) {
            val appCtx = context?.applicationContext ?: activeInstance?.get()?.applicationContext ?: return
            try {
                // Báo trước cho DuyLauncher trên Tivi Sharp biết đây là đánh thức từ truyền điện thoại (không tự giật về Home!)
                appCtx.sendBroadcast(android.content.Intent("com.duytv.ACTION_REMOTE_CAST_WAKE"))
            } catch (_: Exception) {}
            try {
                val pm = appCtx.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager ?: return
                @Suppress("DEPRECATION")
                val wl = pm.newWakeLock(
                    android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                        android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or
                        android.os.PowerManager.ON_AFTER_RELEASE,
                    "duytv:lan_cast_wakeup"
                )
                wl.setReferenceCounted(false)
                wl.acquire(5000L)
            } catch (_: Exception) {}
        }

        internal fun launchActivityBypassingBal(context: android.content.Context?, intent: android.content.Intent) {
            val appCtx = context?.applicationContext ?: activeInstance?.get()?.applicationContext
            val wasSleeping = try {
                val pm = appCtx?.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager
                pm != null && !pm.isInteractive
            } catch (_: Exception) {
                false
            }
            wakeTvScreen(context)
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)

            fun fireLaunchOnce() {
                val fgAct = activeInstance?.get()?.takeIf { isActivityInForeground && !it.isFinishing && !it.isDestroyed }
                if (fgAct != null) {
                    fgAct.runOnUiThread {
                        try { fgAct.startActivity(intent) } catch (_: Exception) {}
                    }
                    return
                }
                if (com.duytv.app.service.DuyVoiceAccessibilityService.startActivityFromAccessibility(intent)) {
                    return
                }
                if (appCtx != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        try { appCtx.startActivity(intent) } catch (_: Exception) {}
                    }
                }
            }

            val activeTopPkg = try {
                com.duytv.app.service.DuyVoiceAccessibilityService.captureScreenContext(maxLabels = 1).activePackage.orEmpty()
            } catch (_: Exception) {
                ""
            }
            val stuckInTvInputOverlay = activeTopPkg.contains("aquostvappasia", ignoreCase = true) ||
                activeTopPkg.contains("tvinput", ignoreCase = true)
            if (stuckInTvInputOverlay) {
                com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
                )
            }

            fireLaunchOnce()
            if (stuckInTvInputOverlay && appCtx != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ fireLaunchOnce() }, 320L)
            }
            // Trên Tivi Sharp AQUOS khi thức dậy từ ngủ sâu, firmware hãng tự bật aquostvappasia ở giây ~2.5 -> kéo DuyTV/YouTube lên lại ở giây 2.9!
            if (wasSleeping && appCtx != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ fireLaunchOnce() }, 2900L)
            }
        }

        // [VERIFIED-GOLDEN: remote-tv-open-app-and-dpad | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
        fun openTvHomeOrTargetApp(targetRaw: String, context: android.content.Context): Boolean {
            val appCtx = context.applicationContext
            wakeTvScreen(appCtx)
            val norm = targetRaw.trim().lowercase()
            if (norm.isEmpty() || norm == "duytv" || norm == "duy tv" || norm == "com.duytv.app" || norm == "home") {
                val act = activeInstance?.get()
                if (act != null && isActivityInForeground && !act.isFinishing && !act.isDestroyed) {
                    act.runOnUiThread { act.navigateToScreen(AppScreen.Home) }
                } else {
                    openScreenFromVoiceOverlay(appCtx, AppScreen.Home, null)
                }
                return true
            }

            val pm = appCtx.packageManager
            if (norm == "youtube" || norm == "youtube_home" || norm.contains("youtube") || norm.contains("smarttube")) {
                val ytCandidates = listOf(
                    "com.liskovsoft.smarttubetv.beta",
                    "com.liskovsoft.smarttubetv",
                    "com.google.android.youtube.tv",
                    "com.google.android.youtube.tvkids",
                    "com.google.android.youtube"
                )
                for (pkg in ytCandidates) {
                    if (pkg.startsWith("com.google.android.youtube")) {
                        // Deep-link ACTION_VIEW https://www.youtube.com bỏ qua 100% màn hình chọn tài khoản "Who's watching?" của Cobalt, vào thẳng Trang chủ Đề xuất!
                        val viewHome = android.content.Intent(
                            android.content.Intent.ACTION_VIEW,
                            android.net.Uri.parse("https://www.youtube.com")
                        ).apply {
                            setPackage(pkg)
                            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        }
                        if (pm.resolveActivity(viewHome, 0) != null) {
                            launchActivityBypassingBal(appCtx, viewHome)
                            return true
                        }
                    }
                    val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
                    if (launch != null) {
                        launch.addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        launchActivityBypassingBal(appCtx, launch)
                        return true
                    }
                }
            }

            // Tìm theo package name trực tiếp hoặc theo nhãn tên ứng dụng trên TV
            val direct = pm.getLeanbackLaunchIntentForPackage(targetRaw.trim())
                ?: pm.getLaunchIntentForPackage(targetRaw.trim())
            if (direct != null) {
                launchActivityBypassingBal(appCtx, direct)
                return true
            }

            val installed = try { pm.getInstalledApplications(0) } catch (_: Exception) { emptyList() }
            val matchedPkg = installed.firstOrNull { info ->
                val label = try { pm.getApplicationLabel(info).toString().lowercase() } catch (_: Exception) { "" }
                info.packageName.lowercase().contains(norm) || (label.isNotBlank() && (label.contains(norm) || norm.contains(label)))
            }?.packageName
            if (matchedPkg != null) {
                val launch = pm.getLeanbackLaunchIntentForPackage(matchedPkg) ?: pm.getLaunchIntentForPackage(matchedPkg)
                if (launch != null) {
                    launchActivityBypassingBal(appCtx, launch)
                    return true
                }
            }
            return false
        }

        internal fun isImmediateSleepCommand(rawText: String): Boolean {
            val lower = rawText.trim().lowercase()
            if (lower.isEmpty()) return false
            val isTimer = lower.contains("hẹn giờ") || lower.contains("hen gio") ||
                lower.contains("tắt sau") || lower.contains("tat sau") ||
                lower.contains("tự tắt") || lower.contains("tu tat") ||
                lower.contains("phút") || lower.contains("phut") ||
                lower.contains("tiếng") || lower.contains("tieng")
            if (isTimer) return false
            return lower.contains("tắt tivi") || lower.contains("tat tivi") ||
                lower.contains("tắt tv") || lower.contains("tat tv") ||
                lower.contains("tắt box") || lower.contains("tat box") ||
                lower.contains("tắt màn hình") || lower.contains("tat man hinh") ||
                lower == "đi ngủ" || lower == "di ngu" || lower == "sleep"
        }

        /**
         * Đưa Tivi / Android TV Box (NVIDIA SHIELD TV, Sharp AQUOS...) vào chế độ nghỉ Standby ngay lập tức:
         * - TUYỆT ĐỐI KHÔNG gọi wakeTvScreen (tránh giữ WakeLock sáng màn hình 5 giây).
         * - Giải phóng ngay trình phát video/âm thanh đang chạy (cả DuyTV và YouTube TV ngoài) để 0 rò tiếng.
         * - Gọi GLOBAL_ACTION_LOCK_SCREEN (Android 9+) đưa TV/Box về mWakefulness=Asleep & kích hoạt HDMI-CEC Standby.
         */
        internal fun ensureAccessibilitySelfHealed(context: android.content.Context?) {
            val appCtx = context?.applicationContext ?: activeInstance?.get()?.applicationContext ?: return
            if (com.duytv.app.service.DuyVoiceAccessibilityService.isServiceConnected()) return
            try {
                val cr = appCtx.contentResolver
                val svcName = "${appCtx.packageName}/com.duytv.app.service.DuyVoiceAccessibilityService"
                val cur = android.provider.Settings.Secure.getString(
                    cr,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                val merged = if (cur.isBlank()) {
                    svcName
                } else if (!cur.contains(svcName)) {
                    "$cur:$svcName"
                } else {
                    cur
                }
                android.provider.Settings.Secure.putString(
                    cr,
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    merged
                )
                android.provider.Settings.Secure.putInt(
                    cr,
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED,
                    1
                )
            } catch (_: Exception) {}
        }

        fun putTvOrBoxToSleepNow(context: android.content.Context?): Boolean {
            ensureAccessibilitySelfHealed(context)
            isVideoActivelyPlaying = false
            val act = activeInstance?.get()
            if (act != null && !act.isFinishing && !act.isDestroyed) {
                act.runOnUiThread {
                    try { act.navigateToScreen(AppScreen.Home) } catch (_: Exception) {}
                }
            }
            if (!isActivityInForeground) {
                com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
                )
            }
            return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
                )
            } else {
                false
            }
        }

        fun dispatchRemoteDpadKey(keyName: String, context: android.content.Context): Boolean {
            val norm = keyName.trim().uppercase()
            if (norm == "SLEEP" || norm == "POWER_OFF" || norm == "STANDBY") {
                return putTvOrBoxToSleepNow(context)
            }
            wakeTvScreen(context)
            if (norm == "HOME") {
                if (com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
                    )
                ) return true
            }
            if (norm == "BACK" && !isActivityInForeground) {
                if (com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
                    )
                ) return true
            }

            val keyCode = when (norm) {
                "UP" -> android.view.KeyEvent.KEYCODE_DPAD_UP
                "DOWN" -> android.view.KeyEvent.KEYCODE_DPAD_DOWN
                "LEFT" -> android.view.KeyEvent.KEYCODE_DPAD_LEFT
                "RIGHT" -> android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                "CENTER", "OK", "ENTER" -> android.view.KeyEvent.KEYCODE_DPAD_CENTER
                "BACK" -> android.view.KeyEvent.KEYCODE_BACK
                "HOME" -> android.view.KeyEvent.KEYCODE_HOME
                "MENU" -> android.view.KeyEvent.KEYCODE_MENU
                "PLAY_PAUSE" -> android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                else -> return false
            }

            if (isActivityInForeground) {
                Thread {
                    try {
                        android.app.Instrumentation().sendKeyDownUpSync(keyCode)
                    } catch (_: Throwable) {
                        val act = activeInstance?.get()
                        act?.runOnUiThread {
                            try {
                                act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, keyCode))
                                act.dispatchKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, keyCode))
                            } catch (_: Exception) {}
                        }
                    }
                }.start()
                return true
            }

            // Khi đang ở ứng dụng ngoài (vd: YouTube TV / Launcher), hỗ trợ cuộn / Back / Home qua Accessibility
            return when (norm) {
                "BACK" -> com.duytv.app.service.DuyVoiceAccessibilityService.performTvGlobalAction(
                    android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
                )
                "DOWN", "RIGHT" -> com.duytv.app.service.DuyVoiceAccessibilityService.scrollWindow(true)
                "UP", "LEFT" -> com.duytv.app.service.DuyVoiceAccessibilityService.scrollWindow(false)
                else -> false
            }
        }
        // [/VERIFIED-GOLDEN]

        fun openCastPhoto(
            pathOrUrl: String,
            title: String = "Ảnh từ điện thoại",
            context: android.content.Context? = null
        ) {
            wakeTvScreen(context)
            val act = activeInstance?.get()
            val target = AppScreen.PhotoViewer(pathOrUrl, title)
            if (act != null && isActivityInForeground && !act.isFinishing && !act.isDestroyed) {
                act.runOnUiThread {
                    act.navigateToScreen(target)
                }
            } else if (context != null) {
                openScreenFromVoiceOverlay(context, target, null)
            } else {
                pendingExternalScreen = target
            }
        }

        fun openHandoffPlayer(
            context: android.content.Context,
            slug: String,
            title: String,
            episodeName: String,
            streamUrl: String,
            posterUrl: String? = null,
            positionMs: Long = 0L
        ) {
            wakeTvScreen(context)
            val target = AppScreen.Player(
                slug = slug.ifBlank { "handoff_${System.currentTimeMillis()}" },
                movieTitle = title.ifBlank { "Đang tiếp tục từ Điện thoại" },
                episodeName = episodeName.ifBlank { "TIẾP TỤC XEM" },
                streamUrl = streamUrl,
                posterUrl = posterUrl,
                subtitleUrl = null,
                initialPositionMs = positionMs.coerceAtLeast(0L)
            )
            val act = activeInstance?.get()
            if (act != null && isActivityInForeground && !act.isFinishing && !act.isDestroyed) {
                act.runOnUiThread {
                    act.navigateToScreen(target)
                }
            } else {
                openScreenFromVoiceOverlay(context, target, null)
            }
        }

        internal fun isYouTubeUrl(url: String): Boolean {
            val host = try { java.net.URI(url.trim()).host?.lowercase() } catch (_: Exception) { null } ?: return false
            return host == "youtu.be" || host == "youtube.com" || host.endsWith(".youtube.com")
        }

        fun openCastVideo(
            url: String,
            title: String = "Video từ điện thoại",
            context: android.content.Context? = null
        ) {
            wakeTvScreen(context)
            val act = activeInstance?.get()
            val appCtx = act ?: context?.applicationContext
            // Chiếu thẳng link YouTube 4K/8K sang ứng dụng YouTube / SmartTube gốc trên Tivi để giải mã phần cứng 4K60/8K HDR!
            if (isYouTubeUrl(url) && appCtx != null) {
                try {
                    val uri = android.net.Uri.parse(url.trim())
                    val ytIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri).apply {
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val preferredPkg = listOf("com.liskovsoft.smarttubetv.beta", "com.google.android.youtube.tv", "com.google.android.youtube")
                        .firstOrNull { pkg ->
                            try { appCtx.packageManager.getPackageInfo(pkg, 0) != null } catch (_: Exception) { false }
                        }
                    if (preferredPkg != null) ytIntent.setPackage(preferredPkg)
                    launchActivityBypassingBal(appCtx, ytIntent)
                    return
                } catch (_: Exception) {}
            }
            val target = AppScreen.Player(
                slug = "cast_video_${System.currentTimeMillis()}",
                movieTitle = title,
                episodeName = "ĐANG PHÁT TỪ ĐIỆN THOẠI",
                streamUrl = url,
                posterUrl = null,
                subtitleUrl = null,
                initialPositionMs = 0L
            )
            if (act != null && isActivityInForeground && !act.isFinishing && !act.isDestroyed) {
                act.runOnUiThread {
                    act.navigateToScreen(target)
                }
            } else if (context != null) {
                openScreenFromVoiceOverlay(context, target, null)
            } else {
                pendingExternalScreen = target
            }
        }

        @Volatile
        private var pendingRemoteCommand: String? = null

        fun executeRemoteCommand(text: String, context: android.content.Context) {
            val clean = text.trim()
            if (clean.isBlank()) return
            if (isImmediateSleepCommand(clean)) {
                if (putTvOrBoxToSleepNow(context)) return
            }
            if (com.duytv.app.util.LanCommandReceiver.shouldWakeScreenForPayload(null, clean)) {
                wakeTvScreen(context)
            }
            // Ưu tiên định tuyến trực tiếp vào PlayerScreen voiceManager khi đang phát ở Foreground (0ms in-place!)
            val mgr = playerVoiceManagerRef?.get() ?: globalVoiceManagerRef?.get()
            val act = activeInstance?.get()
            if (mgr != null && isActivityInForeground && act != null && !act.isFinishing && !act.isDestroyed) {
                act.runOnUiThread {
                    mgr.submitExternalResult(clean)
                }
            } else {
                pendingRemoteCommand = clean
                val intent = android.content.Intent(context, MainActivity::class.java).apply {
                    addFlags(
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
                    putExtra("use_pending_command", true)
                }
                launchActivityBypassingBal(context, intent)
            }
        }

        fun triggerInAppVoice() {
            val activity = activeInstance?.get() ?: return
            if (activity.isFinishing || activity.isDestroyed) return
            activity.runOnUiThread {
                val fakeDown = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOICE_ASSIST)
                if (onKeyEventListener?.invoke(fakeDown) == true) return@runOnUiThread
                if (activity.onGlobalVoiceKeyEvent?.invoke(fakeDown) == true) return@runOnUiThread
                pendingVoiceTrigger = true
                activity.globalVoiceTriggerTick++
            }
        }

        @Volatile
        var pendingExternalScreen: AppScreen? = null

        @Volatile
        private var activeInstance: java.lang.ref.WeakReference<MainActivity>? = null

        @Volatile
        var lastVoiceTriggerMs: Long = 0L

        @Volatile
        var lastUserInteractionMs: Long = android.os.SystemClock.elapsedRealtime()
            private set

        fun notifyPlaybackState(isPlaying: Boolean) {
            isVideoActivelyPlaying = isPlaying
            lastUserInteractionMs = android.os.SystemClock.elapsedRealtime()
            val act = activeInstance?.get()
            if (act != null && !act.isFinishing && !act.isDestroyed &&
                android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S &&
                !com.duytv.app.util.HardwareOptimizer.isTvDevice(act)
            ) {
                act.runOnUiThread {
                    try {
                        val params = android.app.PictureInPictureParams.Builder()
                            .setAspectRatio(android.util.Rational(16, 9))
                            .setAutoEnterEnabled(isPlaying)
                            .build()
                        act.setPictureInPictureParams(params)
                    } catch (_: Exception) {}
                }
            }
        }

        fun openScreenFromVoiceOverlay(
            context: android.content.Context,
            target: AppScreen,
            ttsPhrase: String? = null
        ) {
            pendingExternalScreen = target
            val intent = android.content.Intent(context, MainActivity::class.java).apply {
                addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
                putExtra("use_pending_screen", true)
                if (!ttsPhrase.isNullOrBlank()) {
                    putExtra("voice_tts_reply", ttsPhrase)
                }
            }
            launchActivityBypassingBal(context, intent)
        }

        fun isAnyInAppVoiceActive(): Boolean {
            if (!isActivityInForeground) return false
            val pState = playerVoiceManagerRef?.get()?.state?.value
            if (pState != null && pState !is VoiceState.Idle) return true
            val gState = globalVoiceManagerRef?.get()?.state?.value
            return gState != null && gState !is VoiceState.Idle
        }

        fun requestRecordAudioPermissionFromForeground() {
            val act = activeInstance?.get() ?: return
            if (!isActivityInForeground || act.isFinishing || act.isDestroyed) return
            act.runOnUiThread {
                try {
                    if (act.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    ) {
                        act.requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 101)
                    }
                } catch (_: Exception) {}
            }
        }

        fun dispatchVoiceKeyFromOverlay() {
            val activity = activeInstance?.get() ?: return
            activity.runOnUiThread {
                val fakeDown = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOICE_ASSIST)
                if (onKeyEventListener?.invoke(fakeDown) == true) return@runOnUiThread
                if (activity.onGlobalVoiceKeyEvent?.invoke(fakeDown) == true) return@runOnUiThread
                pendingVoiceTrigger = true
                activity.globalVoiceTriggerTick++
            }
        }

        fun triggerVoiceFromService(context: android.content.Context, event: android.view.KeyEvent) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (event.action == android.view.KeyEvent.ACTION_DOWN) {
                if (now - lastVoiceTriggerMs < 450L) {
                    return
                }
                lastVoiceTriggerMs = now
            }
            val activity = activeInstance?.get()
            if (isActivityInForeground && activity != null && !activity.isFinishing && !activity.isDestroyed) {
                activity.runOnUiThread {
                    if (onKeyEventListener?.invoke(event) == true) return@runOnUiThread
                    if (activity.onGlobalVoiceKeyEvent?.invoke(event) == true) return@runOnUiThread
                    if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        pendingVoiceTrigger = true
                        activity.globalVoiceTriggerTick++
                    }
                }
                return
            }
            if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val intent = android.content.Intent(context, VoiceOverlayActivity::class.java).apply {
                    addFlags(
                        android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                        android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                try { context.startActivity(intent) } catch (_: Exception) {}
            }
        }
    }

    private val repository: MovieRepository by lazy { MovieRepository() }
    private var pendingScreenFromIntent by mutableStateOf<AppScreen?>(null)

    fun navigateToScreen(target: AppScreen) {
        pendingScreenFromIntent = target
    }
    private var pendingVoiceTtsReply by mutableStateOf<String?>(null)
    private var onGlobalVoiceKeyEvent: ((android.view.KeyEvent) -> Boolean)? = null
    private var globalVoiceTriggerTick by mutableIntStateOf(0)
    private var audioPermResolvedTick by mutableIntStateOf(0)
    private val idleHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var backgroundedAtMs: Long = 0L

    private val idleWatchdogRunnable = object : Runnable {
        override fun run() {
            if (com.duytv.app.util.HardwareOptimizer.isTvDevice(this@MainActivity)) return
            val now = android.os.SystemClock.elapsedRealtime()
            val isBackgroundIdleExpired = backgroundedAtMs > 0L && (now - backgroundedAtMs >= IDLE_AUTO_KILL_MS)
            val isForegroundIdleExpired = backgroundedAtMs == 0L && !isVideoActivelyPlaying && (now - lastUserInteractionMs >= IDLE_AUTO_KILL_MS)
            if (isBackgroundIdleExpired || isForegroundIdleExpired) {
                terminateForBatterySaving()
                return
            }
            idleHandler.postDelayed(this, 20_000L)
        }
    }

    private fun terminateForBatterySaving() {
        try {
            idleHandler.removeCallbacksAndMessages(null)
            coil.Coil.imageLoader(this).memoryCache?.clear()
            finishAndRemoveTask()
        } catch (_: Exception) {}
    }

    private fun handleLauncherIntent(intent: android.content.Intent?) {
        if (intent == null) return
        com.duytv.app.data.AppCacheManager.init(applicationContext, MovieRepository.getVerifiedOfficialChannels())
        val streamUrl = intent.getStringExtra("stream_url")
        val channelName = intent.getStringExtra("channel_name")
        if (!streamUrl.isNullOrBlank() && !channelName.isNullOrBlank() &&
            com.duytv.app.util.LanMediaServer.isSafeCastMediaUrl(streamUrl)
        ) {
            val channelId = intent.getStringExtra("channel_id") ?: System.currentTimeMillis().toString()
            val logoUrl = intent.getStringExtra("logo_url")
            val backups = (intent.getStringArrayListExtra("backup_urls") ?: arrayListOf())
                .filter { com.duytv.app.util.LanMediaServer.isSafeCastMediaUrl(it) }
            pendingScreenFromIntent = AppScreen.Player(
                slug = "live_launcher_$channelId",
                movieTitle = channelName,
                episodeName = "TRỰC TIẾP",
                streamUrl = streamUrl,
                posterUrl = logoUrl,
                subtitleUrl = null,
                initialPositionMs = 0L,
                backupUrls = backups
            )
            intent.removeExtra("stream_url")
            intent.removeExtra("channel_name")
        } else if (intent.getBooleanExtra("use_pending_screen", false)) {
            pendingExternalScreen?.let { target ->
                pendingScreenFromIntent = target
                pendingExternalScreen = null
            }
            intent.getStringExtra("voice_tts_reply")?.takeIf { it.isNotBlank() }?.let { reply ->
                pendingVoiceTtsReply = reply
            }
            intent.removeExtra("use_pending_screen")
            intent.removeExtra("voice_tts_reply")
        } else if (intent.getBooleanExtra("open_home", false)) {
            pendingScreenFromIntent = AppScreen.Home
            intent.removeExtra("open_home")
        } else if (intent.action == android.content.Intent.ACTION_SEARCH ||
                   intent.action == android.content.Intent.ACTION_ASSIST ||
                   intent.action == "android.speech.action.WEB_SEARCH" ||
                   intent.action == "android.speech.action.VOICE_SEARCH_HANDS_FREE" ||
                   intent.action == "android.intent.action.VOICE_COMMAND" ||
                   intent.getBooleanExtra("trigger_voice", false)) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - lastVoiceTriggerMs < 450L) {
                return
            }
            lastVoiceTriggerMs = now
            val fakeEvent = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOICE_ASSIST)
            if (onKeyEventListener?.invoke(fakeEvent) != true) {
                if (onGlobalVoiceKeyEvent?.invoke(fakeEvent) != true) {
                    pendingVoiceTrigger = true
                    globalVoiceTriggerTick++
                }
            }
            intent.removeExtra("trigger_voice")
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra("enable_super_tvbox", false)) {
            intent.removeExtra("enable_super_tvbox")
            com.duytv.app.util.SuperTvBoxEngine.setManualSuperTvBoxEnabled(applicationContext, true)
            applyTvBoxLandscapeIfAppropriate()
        }
        ensureAccessibilitySelfHealed(applicationContext)
        com.duytv.app.util.VoiceTakeoverManager.trySilentAutoTakeover(applicationContext)
        handleLauncherIntent(intent)
        if (intent.getBooleanExtra("use_pending_command", false)) {
            intent.removeExtra("use_pending_command")
            // Đợi 140ms để chu kỳ onStart/onResume hoàn tất sau khi thức dậy từ Home/Sleep rồi thực thi ngay lệnh!
            idleHandler.postDelayed({
                val mgr = playerVoiceManagerRef?.get() ?: globalVoiceManagerRef?.get()
                val cmd = pendingRemoteCommand
                if (mgr != null && !cmd.isNullOrBlank()) {
                    pendingRemoteCommand = null
                    mgr.submitExternalResult(cmd)
                }
            }, 140L)
        }
    }

    private fun applyTvBoxLandscapeIfAppropriate() {
        // Chỉ khóa ngang 16:9 chuẩn Android TV khi xuất HDMI ngoài hoặc trên màn hình >= 400dp (không ép méo màn phụ vuông 748x720 khi gập Z Flip5)
        val swDp = resources.configuration.smallestScreenWidthDp
        val hasExt = com.duytv.app.util.SuperTvBoxEngine.findExternalHdmiDisplayId(this) != null
        if (hasExt || swDp >= 400) {
            try {
                requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } catch (_: Exception) {}
        }
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        lastUserInteractionMs = android.os.SystemClock.elapsedRealtime()
        return super.dispatchTouchEvent(ev)
    }

    private fun isVoiceOrAssistKey(keyCode: Int): Boolean {
        return keyCode == android.view.KeyEvent.KEYCODE_VOICE_ASSIST ||
               keyCode == android.view.KeyEvent.KEYCODE_ASSIST ||
               keyCode == android.view.KeyEvent.KEYCODE_SEARCH
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        lastUserInteractionMs = android.os.SystemClock.elapsedRealtime()
        val keyCode = event.keyCode
        val action = event.action

        // 🎙️ Đánh chặn triệt để phím Micro Remote TV (KEYCODE_VOICE_ASSIST, KEYCODE_ASSIST & KEYCODE_SEARCH):
        // Luôn tiêu thụ sự kiện để ngăn Google Assistant hệ thống nhảy đè lên màn hình DuyTV!
        if (isVoiceOrAssistKey(keyCode)) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (action == android.view.KeyEvent.ACTION_DOWN) {
                if (event.repeatCount > 0) return true
                if (now - lastVoiceTriggerMs < 450L) {
                    return true
                }
                lastVoiceTriggerMs = now
            }
            if (onKeyEventListener?.invoke(event) == true) {
                return true
            }
            if (onGlobalVoiceKeyEvent?.invoke(event) == true) {
                return true
            }
            if (action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                pendingVoiceTrigger = true
                globalVoiceTriggerTick++
            }
            return true
        }

        if (onKeyEventListener?.invoke(event) == true) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (isVoiceOrAssistKey(keyCode)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (isVoiceOrAssistKey(keyCode)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onSearchRequested(): Boolean {
        val fakeEvent = android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_VOICE_ASSIST)
        if (onKeyEventListener?.invoke(fakeEvent) == true) {
            return true
        }
        if (onGlobalVoiceKeyEvent?.invoke(fakeEvent) == true) {
            return true
        }
        pendingScreenFromIntent = AppScreen.Search
        return true
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!com.duytv.app.util.HardwareOptimizer.isTvDevice(this) &&
            isVideoActivelyPlaying &&
            android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
        ) {
            try {
                val pipParams = android.app.PictureInPictureParams.Builder()
                    .setAspectRatio(android.util.Rational(16, 9))
                    .build()
                enterPictureInPictureMode(pipParams)
            } catch (_: Exception) {}
        }
    }

    override fun onResume() {
        super.onResume()
        isActivityInForeground = true
        activeInstance = java.lang.ref.WeakReference(this)
        com.duytv.app.util.VoiceTakeoverManager.trySilentAutoTakeover(applicationContext)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        @Suppress("DEPRECATION")
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101) {
            audioPermResolvedTick++
        }
    }

    override fun onPause() {
        isActivityInForeground = false
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        backgroundedAtMs = 0L
        lastUserInteractionMs = android.os.SystemClock.elapsedRealtime()
        if (!com.duytv.app.util.HardwareOptimizer.isTvDevice(this)) {
            idleHandler.removeCallbacks(idleWatchdogRunnable)
            idleHandler.postDelayed(idleWatchdogRunnable, 20_000L)
        }
    }

    override fun onStop() {
        super.onStop()
        backgroundedAtMs = android.os.SystemClock.elapsedRealtime()
        if (!com.duytv.app.util.HardwareOptimizer.isTvDevice(this)) {
            idleHandler.removeCallbacks(idleWatchdogRunnable)
            idleHandler.postDelayed(idleWatchdogRunnable, IDLE_AUTO_KILL_MS)
        }
        // Giữ Activity ấm trong RAM (Hot Process) để khi người dùng bấm mở DuyTV sẽ bật lên tức thì (0ms).
        // Âm thanh và MediaCodec của ExoPlayer đã được LifecycleEventObserver trong PlayerScreen
        // tự động pause/stop an toàn khi nhận sự kiện ON_STOP, bảo đảm 100% không rò rỉ âm thanh nền.
    }

    override fun onDestroy() {
        idleHandler.removeCallbacksAndMessages(null)
        if (activeInstance?.get() === this) activeInstance = null
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Khi người dùng chuyển sang app khác (YouTube, Netflix...) hoặc về Home:
        // Lập tức thu hẹp bộ nhớ ảnh đệm để tránh bị hệ điều hành Android TV (LMK) kill (không gọi System.gc trên Main Thread).
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            try {
                coil.Coil.imageLoader(this).memoryCache?.clear()
            } catch (_: Exception) {}
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            try {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            } catch (_: Exception) {}
        }
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            @Suppress("DEPRECATION")
            window.navigationBarColor = android.graphics.Color.BLACK
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.BLACK
        }
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)

        // [✅ ĐÃ CHUẨN - CẤM SỬA]: Coil Singleton chuẩn đã được khởi tạo tối ưu tại DuyTvApplication.newImageLoader()
        // với RGB_565, tắt Hardware Bitmaps trên TV RAM yếu để ngăn tràn bộ nhớ đồ họa EGL_BAD_ALLOC 12291.

        // Cấp quyền thu âm micro cho Remote TV điều khiển giọng nói
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 101)
        } else {
            audioPermResolvedTick++
        }

        if (intent.getBooleanExtra("enable_super_tvbox", false)) {
            intent.removeExtra("enable_super_tvbox")
            com.duytv.app.util.SuperTvBoxEngine.setManualSuperTvBoxEnabled(applicationContext, true)
            applyTvBoxLandscapeIfAppropriate()
        }
        ensureAccessibilitySelfHealed(applicationContext)
        com.duytv.app.util.VoiceTakeoverManager.trySilentAutoTakeover(applicationContext)
        handleLauncherIntent(intent)
        if (!com.duytv.app.util.HardwareOptimizer.isPhysicalTvHardware(applicationContext)) {
            com.duytv.app.util.SuperTvBoxEngine.registerHotPlugListener(applicationContext)
            if (com.duytv.app.util.SuperTvBoxEngine.isSuperTvBoxActive(applicationContext)) {
                com.duytv.app.util.SuperTvBoxEngine.ensureTvBoxServersRunning(applicationContext)
            }
        }

        setContent {
            val appContext = applicationContext
            DuyTvTheme {
                var currentScreen by remember { mutableStateOf<AppScreen>(pendingScreenFromIntent ?: AppScreen.Home) }
                LaunchedEffect(currentScreen) {
                    activeScreenName = when (currentScreen) {
                        is AppScreen.Home -> "home"
                        is AppScreen.CategoryHome -> "category"
                        is AppScreen.Search, is AppScreen.SearchQuery -> "search"
                        is AppScreen.Detail -> "detail"
                        is AppScreen.Player -> "player"
                        is AppScreen.PhotoViewer -> "photo"
                        is AppScreen.EpgGrid -> "epg_grid"
                        is AppScreen.Multiview -> "multiview"
                    }
                }
                val homeListState = androidx.compose.foundation.lazy.rememberLazyListState()
                var homeSelectedCategoryId by remember { mutableStateOf("all") }
                val rootScope = rememberCoroutineScope()
                val globalTts = remember { VoiceTtsFeedback(appContext) }
                val currentScreenState by rememberUpdatedState(currentScreen)

                val globalVoiceManager = remember {
                    VoiceAssistantManager(
                        context = appContext,
                        onBeforeStartListening = { globalTts.stop() }
                    ) { recognizedText, candidates ->
                        VoiceIntentHelper.handleRecognizedVoiceCommand(
                            appContext = appContext,
                            repository = repository,
                            voiceManager = this,
                            ttsAssistant = globalTts,
                            scope = rootScope,
                            recognizedText = recognizedText,
                            candidates = candidates,
                            onNavigateScreen = { target, ttsPhrase ->
                                if (!ttsPhrase.isNullOrBlank()) {
                                    VoiceIntentHelper.speakAndReport(
                                        voiceManager = this,
                                        ttsAssistant = globalTts,
                                        scope = rootScope,
                                        message = ttsPhrase,
                                        ttsPhrase = ttsPhrase
                                    )
                                }
                                val switchedInPlace = currentScreenState is AppScreen.Player &&
                                    target is AppScreen.Player &&
                                    target.episodeName == "TRỰC TIẾP" &&
                                    inPlaceLiveSwitchHandler?.invoke(target) == true
                                if (!switchedInPlace) {
                                    currentScreen = target
                                }
                            },
                            onSystemHome = {
                                currentScreen = AppScreen.Home
                                exitToTvHomeLauncher()
                            },
                            onSystemBack = {
                                if (currentScreenState !is AppScreen.Home) currentScreen = AppScreen.Home else exitToTvHomeLauncher()
                            }
                        )
                    }
                }

                DisposableEffect(Unit) {
                    globalVoiceManagerRef = java.lang.ref.WeakReference(globalVoiceManager)
                    globalVoiceManager.warmUp()
                    pendingRemoteCommand?.takeIf { it.isNotBlank() }?.let { cmd ->
                        pendingRemoteCommand = null
                        globalVoiceManager.submitExternalResult(cmd)
                    }
                    var globalDownAtMs = 0L
                    onGlobalVoiceKeyEvent = listener@{ event ->
                        if (currentScreenState is AppScreen.Player) return@listener false
                        val now = System.currentTimeMillis()
                        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            globalDownAtMs = now
                            if (globalVoiceManager.canAcceptNewTrigger()) {
                                globalVoiceManager.startListening()
                            }
                            return@listener true
                        } else if (event.action == android.view.KeyEvent.ACTION_UP) {
                            val downTs = globalDownAtMs
                            globalDownAtMs = 0L
                            if (globalVoiceManager.shouldStopOnPushToTalkRelease(downTs, now)) {
                                globalVoiceManager.stopListening()
                            }
                            return@listener true
                        }
                        true
                    }
                    onDispose {
                        globalVoiceManagerRef = null
                        onGlobalVoiceKeyEvent = null
                        globalVoiceManager.destroy()
                        globalTts.destroy()
                    }
                }

                LaunchedEffect(globalVoiceTriggerTick, currentScreen is AppScreen.Player) {
                    if (currentScreen !is AppScreen.Player && pendingVoiceTrigger) {
                        pendingVoiceTrigger = false
                        if (globalVoiceManager.canAcceptNewTrigger()) {
                            globalVoiceManager.startListening()
                        }
                    }
                }

                val globalVoiceState by globalVoiceManager.state.collectAsState()

                // Giải phóng tức thì bộ nhớ đệm ảnh poster khi bước vào trình phát PlayerScreen
                // để nhường 100% tài nguyên VRAM / GraphicBuffer cho bộ giải mã phần cứng MediaCodec
                LaunchedEffect(currentScreen is AppScreen.Player) {
                    if (currentScreen is AppScreen.Player) {
                        try {
                            coil.Coil.imageLoader(appContext).memoryCache?.clear()
                        } catch (_: Exception) {}
                    }
                }

                LaunchedEffect(Unit) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.duytv.app.util.HlsAdBlockEngine.preWarmPrimaryTvCdns()
                    }
                }

                LaunchedEffect(pendingScreenFromIntent) {
                    pendingScreenFromIntent?.let { target ->
                        val switchedInPlace = currentScreen is AppScreen.Player &&
                            target is AppScreen.Player &&
                            target.episodeName == "TRỰC TIẾP" &&
                            inPlaceLiveSwitchHandler?.invoke(target) == true
                        if (!switchedInPlace) {
                            currentScreen = target
                        }
                        pendingScreenFromIntent = null
                    }
                }

                LaunchedEffect(pendingVoiceTtsReply) {
                    pendingVoiceTtsReply?.let { reply ->
                        globalTts.speak(reply)
                        pendingVoiceTtsReply = null
                    }
                }

                BackHandler(enabled = currentScreen !is AppScreen.Home) {
                    when (val screen = currentScreen) {
                        is AppScreen.Player -> {
                            if (screen.slug.startsWith("live_launcher_")) {
                                currentScreen = AppScreen.Home
                                exitToTvHomeLauncher()
                            } else {
                                val returnHome = screen.slug.startsWith("live_") ||
                                    screen.slug.startsWith("cast_video_") ||
                                    screen.slug.startsWith("handoff_")
                                currentScreen = if (returnHome) AppScreen.Home else AppScreen.Detail(screen.slug)
                            }
                        }
                        is AppScreen.PhotoViewer -> {
                            currentScreen = AppScreen.Home
                        }
                        is AppScreen.Detail -> {
                            currentScreen = AppScreen.Home
                        }
                        is AppScreen.Search, is AppScreen.SearchQuery -> {
                            currentScreen = AppScreen.Home
                        }
                        is AppScreen.CategoryHome -> {
                            currentScreen = AppScreen.Home
                        }
                        is AppScreen.EpgGrid, is AppScreen.Multiview -> {
                            currentScreen = AppScreen.Home
                        }
                        else -> {}
                    }
                }

                // Khi ở màn hình Home, nhấn Back sẽ đưa DuyTV xuống nền (moveTaskToBack) thay vì hủy Activity.
                // Nhờ đó app luôn được giữ ấm trong RAM, khi người dùng bấm lại icon DuyTV trên Launcher
                // thì ứng dụng sẽ mở lên ngay tức thì (< 30ms) mà không phải khởi động lại.
                BackHandler(enabled = currentScreen is AppScreen.Home) {
                    exitToTvHomeLauncher()
                }

                BackHandler(enabled = currentScreen !is AppScreen.Player && globalVoiceState !is VoiceState.Idle) {
                    globalVoiceManager.cancel()
                }

                var activeFamilyNotification by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(familyNotificationTick) {
                    if (familyNotificationTick > 0 && !familyNotificationMessage.isNullOrBlank()) {
                        activeFamilyNotification = familyNotificationMessage
                        kotlinx.coroutines.delay(4000L)
                        activeFamilyNotification = null
                        familyNotificationMessage = null
                    }
                }

                Box(modifier = Modifier.fillMaxSize()) {
                    when (val screen = currentScreen) {
                    is AppScreen.Home -> {
                        HomeScreen(
                            repository = repository,
                            listState = homeListState,
                            persistedCategoryId = homeSelectedCategoryId,
                            onCategoryChanged = { homeSelectedCategoryId = it },
                            onMovieSelected = { slug ->
                                currentScreen = AppScreen.Detail(slug)
                            },
                            onOpenSearch = {
                                currentScreen = AppScreen.Search
                            },
                            onResumePlayback = { historyItem ->
                                currentScreen = AppScreen.Player(
                                    slug = historyItem.slug,
                                    movieTitle = historyItem.movieTitle,
                                    episodeName = historyItem.episodeName,
                                    streamUrl = historyItem.streamUrl,
                                    posterUrl = historyItem.posterUrl,
                                    subtitleUrl = null,
                                    initialPositionMs = historyItem.positionMs
                                )
                            },
                            onPlayLiveStream = { title, streamUrl, posterUrl, backups ->
                                currentScreen = AppScreen.Player(
                                    slug = "live_${System.currentTimeMillis()}",
                                    movieTitle = title,
                                    episodeName = "TRỰC TIẾP",
                                    streamUrl = streamUrl,
                                    posterUrl = posterUrl,
                                    subtitleUrl = null,
                                    initialPositionMs = 0L,
                                    backupUrls = backups
                                )
                            },
                            onOpenEpgGrid = { currentScreen = AppScreen.EpgGrid },
                            onOpenMultiview = { currentScreen = AppScreen.Multiview },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    is AppScreen.EpgGrid -> {
                        EpgGridScreen(
                            channels = AppCacheManager.activeChannels,
                            onPlayChannel = { ch, overrideUrl ->
                                val ranked = AppCacheManager.rankHealthyStreams(ch.name, ch.allStreamUrls())
                                val targetUrl = overrideUrl?.takeIf { it.isNotBlank() } ?: ranked.firstOrNull() ?: ch.streamUrl
                                currentScreen = AppScreen.Player(
                                    slug = "live_${ch.id}",
                                    movieTitle = ch.name,
                                    episodeName = if (overrideUrl != null) "XEM LẠI (CATCH-UP)" else "TRỰC TIẾP",
                                    streamUrl = targetUrl,
                                    posterUrl = ch.logoUrl,
                                    subtitleUrl = null,
                                    initialPositionMs = 0L,
                                    backupUrls = ranked.drop(1)
                                )
                            },
                            onBack = { currentScreen = AppScreen.Home },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    is AppScreen.Multiview -> {
                        MultiviewScreen(
                            channels = AppCacheManager.activeChannels,
                            onExpandChannel = { ch ->
                                val ranked = AppCacheManager.rankHealthyStreams(ch.name, ch.allStreamUrls())
                                currentScreen = AppScreen.Player(
                                    slug = "live_${ch.id}",
                                    movieTitle = ch.name,
                                    episodeName = "TRỰC TIẾP",
                                    streamUrl = ranked.firstOrNull() ?: ch.streamUrl,
                                    posterUrl = ch.logoUrl,
                                    subtitleUrl = null,
                                    initialPositionMs = 0L,
                                    backupUrls = ranked.drop(1)
                                )
                            },
                            onBack = { currentScreen = AppScreen.Home },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    is AppScreen.CategoryHome -> {
                        HomeScreen(
                            repository = repository,
                            onMovieSelected = { slug ->
                                currentScreen = AppScreen.Detail(slug)
                            },
                            onOpenSearch = {
                                currentScreen = AppScreen.Search
                            },
                            onResumePlayback = { historyItem ->
                                currentScreen = AppScreen.Player(
                                    slug = historyItem.slug,
                                    movieTitle = historyItem.movieTitle,
                                    episodeName = historyItem.episodeName,
                                    streamUrl = historyItem.streamUrl,
                                    posterUrl = historyItem.posterUrl,
                                    subtitleUrl = null,
                                    initialPositionMs = historyItem.positionMs
                                )
                            },
                            onPlayLiveStream = { title, streamUrl, posterUrl, backups ->
                                currentScreen = AppScreen.Player(
                                    slug = "live_${System.currentTimeMillis()}",
                                    movieTitle = title,
                                    episodeName = "TRỰC TIẾP",
                                    streamUrl = streamUrl,
                                    posterUrl = posterUrl,
                                    subtitleUrl = null,
                                    initialPositionMs = 0L,
                                    backupUrls = backups
                                )
                            },
                            initialCategoryId = screen.categoryId,
                            onOpenEpgGrid = { currentScreen = AppScreen.EpgGrid },
                            onOpenMultiview = { currentScreen = AppScreen.Multiview },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    is AppScreen.Search -> {
                        SearchScreen(
                            repository = repository,
                            onMovieSelected = { slug ->
                                currentScreen = AppScreen.Detail(slug)
                            },
                            onBack = { currentScreen = AppScreen.Home },
                            onPlayLiveChannel = { ch ->
                                val allUrls = com.duytv.app.data.AppCacheManager.rankHealthyStreams(ch.name, ch.allStreamUrls())
                                val primary = allUrls.firstOrNull() ?: ch.streamUrl
                                currentScreen = AppScreen.Player(
                                    slug = "live_${ch.id}",
                                    movieTitle = ch.name,
                                    episodeName = "TRỰC TIẾP",
                                    streamUrl = primary,
                                    posterUrl = ch.logoUrl,
                                    subtitleUrl = null,
                                    initialPositionMs = 0L,
                                    backupUrls = allUrls.drop(1)
                                )
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    is AppScreen.SearchQuery -> {
                        SearchScreen(
                            repository = repository,
                            onMovieSelected = { slug ->
                                currentScreen = AppScreen.Detail(slug)
                            },
                            onBack = { currentScreen = AppScreen.Home },
                            onPlayLiveChannel = { ch ->
                                val allUrls = com.duytv.app.data.AppCacheManager.rankHealthyStreams(ch.name, ch.allStreamUrls())
                                val primary = allUrls.firstOrNull() ?: ch.streamUrl
                                currentScreen = AppScreen.Player(
                                    slug = "live_${ch.id}",
                                    movieTitle = ch.name,
                                    episodeName = "TRỰC TIẾP",
                                    streamUrl = primary,
                                    posterUrl = ch.logoUrl,
                                    subtitleUrl = null,
                                    initialPositionMs = 0L,
                                    backupUrls = allUrls.drop(1)
                                )
                            },
                            initialQuery = screen.query,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    is AppScreen.Detail -> {
                        androidx.compose.runtime.key(screen.slug) {
                            MovieDetailScreen(
                                slug = screen.slug,
                                repository = repository,
                                onBack = { currentScreen = AppScreen.Home },
                                onPlayEpisode = { slug, movieTitle, episodeName, streamUrl, posterUrl, subtitleUrl, initialPosMs, episodes ->
                                    currentScreen = AppScreen.Player(
                                        slug = slug,
                                        movieTitle = movieTitle,
                                        episodeName = episodeName,
                                        streamUrl = streamUrl,
                                        posterUrl = posterUrl,
                                        subtitleUrl = subtitleUrl,
                                        initialPositionMs = initialPosMs,
                                        episodes = episodes
                                    )
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    is AppScreen.Player -> {
                        androidx.compose.runtime.key(screen.slug, screen.streamUrl) {
                            PlayerScreen(
                                slug = screen.slug,
                                movieTitle = screen.movieTitle,
                                episodeName = screen.episodeName,
                                streamUrl = screen.streamUrl,
                                posterUrl = screen.posterUrl,
                                subtitleUrl = screen.subtitleUrl,
                                initialPositionMs = screen.initialPositionMs,
                                backupUrls = screen.backupUrls,
                                episodes = screen.episodes,
                                repository = repository,
                                onClose = {
                                    if (screen.slug.startsWith("live_launcher_")) {
                                        currentScreen = AppScreen.Home
                                        exitToTvHomeLauncher()
                                    } else {
                                        val returnHome = screen.slug.startsWith("live_") ||
                                            screen.slug.startsWith("cast_video_") ||
                                            screen.slug.startsWith("handoff_")
                                        currentScreen = if (returnHome) AppScreen.Home else AppScreen.Detail(screen.slug)
                                    }
                                },
                                onNavigate = { targetScreen ->
                                    val switchedInPlace = currentScreen is AppScreen.Player &&
                                        targetScreen is AppScreen.Player &&
                                        targetScreen.episodeName == "TRỰC TIẾP" &&
                                        inPlaceLiveSwitchHandler?.invoke(targetScreen) == true
                                    if (!switchedInPlace) {
                                        currentScreen = targetScreen
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    is AppScreen.PhotoViewer -> {
                        PhotoViewerScreen(
                            imagePathOrUrl = screen.imagePathOrUrl,
                            title = screen.title,
                            onBack = { currentScreen = AppScreen.Home },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }
                    if (currentScreen !is AppScreen.Player) {
                        VoiceOverlay(
                            state = globalVoiceState,
                            onDismiss = { globalVoiceManager.cancel() }
                        )
                    }

                    AnimatedVisibility(
                        visible = activeFamilyNotification != null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 40.dp)
                            .zIndex(99f)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(24.dp))
                                .background(Color(0xEE0F172A))
                                .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(24.dp))
                                .padding(horizontal = 24.dp, vertical = 12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "🔔 LỜI NHẮC GIA ĐÌNH: ",
                                    color = Color(0xFF38BDF8),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp
                                )
                                Text(
                                    text = activeFamilyNotification ?: "",
                                    color = Color.White,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 15.sp
                                )
                            }
                        }
                    }

                    // 🎙️ Tự động bật hướng dẫn 1 chạm thay nút Micro Google bằng Giọng Nói DuyTV ngay lần cài đầu trên TV
                    val lifecycleOwner = LocalLifecycleOwner.current
                    var showVoiceTakeoverPrompt by remember { mutableStateOf(false) }
                    var hadPendingTakeoverSetup by remember { mutableStateOf(false) }
                    LaunchedEffect(audioPermResolvedTick) {
                        if (audioPermResolvedTick > 0) {
                            kotlinx.coroutines.delay(250L)
                            if (com.duytv.app.util.VoiceTakeoverManager.shouldShowFirstInstallTakeoverPrompt(appContext)) {
                                showVoiceTakeoverPrompt = true
                            }
                        }
                    }
                    DisposableEffect(lifecycleOwner) {
                        val observer = LifecycleEventObserver { _, event ->
                            if (event == Lifecycle.Event.ON_RESUME) {
                                val checkActive = {
                                    if (com.duytv.app.util.VoiceTakeoverManager.isVoiceTakeoverActive(appContext)) {
                                        showVoiceTakeoverPrompt = false
                                        if (hadPendingTakeoverSetup) {
                                            hadPendingTakeoverSetup = false
                                            android.widget.Toast.makeText(
                                                appContext,
                                                "✅ Đã xóa bỏ Google Voice trên nút Micro — Đang chạy Giọng Nói DuyTV!",
                                                android.widget.Toast.LENGTH_LONG
                                            ).show()
                                        }
                                    }
                                }
                                checkActive()
                                idleHandler.postDelayed({ checkActive() }, 450L)
                            }
                        }
                        lifecycleOwner.lifecycle.addObserver(observer)
                        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                    }

                    if (showVoiceTakeoverPrompt && currentScreen !is AppScreen.Player && globalVoiceState is VoiceState.Idle) {
                        FirstInstallVoiceTakeoverDialog(
                            onEnableNow = {
                                hadPendingTakeoverSetup = true
                                com.duytv.app.util.VoiceTakeoverManager.launchVoiceTakeoverSetup(this@MainActivity)
                            },
                            onDismiss = {
                                com.duytv.app.util.VoiceTakeoverManager.markOnboardingDismissed(appContext)
                                showVoiceTakeoverPrompt = false
                            }
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun FirstInstallVoiceTakeoverDialog(
        onEnableNow: () -> Unit,
        onDismiss: () -> Unit
    ) {
        val enableFocusRequester = remember { FocusRequester() }
        val laterFocusRequester = remember { FocusRequester() }
        val enableInteraction = remember { MutableInteractionSource() }
        val enableFocused by enableInteraction.collectIsFocusedAsState()
        val laterInteraction = remember { MutableInteractionSource() }
        val laterFocused by laterInteraction.collectIsFocusedAsState()

        BackHandler(enabled = true) { onDismiss() }

        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(120L)
            try { enableFocusRequester.requestFocus() } catch (_: Exception) {}
        }

        // Dùng overlay trong cùng Window của MainActivity thay vì Dialog() riêng biệt:
        // Nhờ đó MainActivity.dispatchKeyEvent() LUÔN chặn trọn KEYCODE_VOICE_ASSIST / ASSIST / SEARCH khi ở trong DuyTV!
        Box(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(120f)
                .background(Color(0xCC020617))
                .pointerInput(Unit) { detectTapGestures {} },
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth(0.88f)
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color(0xFF0F172A))
                    .border(2.dp, Color(0xFF10B981), RoundedCornerShape(18.dp))
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "🎙️ THAY NÚT MICRO GOOGLE BẰNG DUYTV",
                    color = Color(0xFF34D399),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "Bấm OK để mở Cài đặt Tivi ➔ Chọn Tùy chọn thiết bị ➔ Hỗ trợ tiếp cận (Accessibility) ➔ DuyTV Điều Khiển Giọng Nói ➔ BẬT (xóa hoàn toàn thanh Google Voice trên nút Micro).",
                    color = Color(0xFFE2E8F0),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1.4f)
                            .focusRequester(enableFocusRequester)
                            .focusProperties {
                                right = laterFocusRequester
                                left = enableFocusRequester
                                up = enableFocusRequester
                                down = enableFocusRequester
                            }
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (enableFocused) Color(0xFF059669) else Color(0xFF047857))
                            .border(
                                width = if (enableFocused) 2.5.dp else 1.dp,
                                color = if (enableFocused) Color.White else Color(0xFF34D399),
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable(interactionSource = enableInteraction, indication = null) { onEnableNow() }
                            .padding(vertical = 12.dp, horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "🎙️ BẬT NGAY (THAY MICRO GOOGLE)",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Black,
                            textAlign = TextAlign.Center
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(0.7f)
                            .focusRequester(laterFocusRequester)
                            .focusProperties {
                                left = enableFocusRequester
                                right = laterFocusRequester
                                up = laterFocusRequester
                                down = laterFocusRequester
                            }
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (laterFocused) Color(0xFF475569) else Color(0xFF1E293B))
                            .border(
                                width = if (laterFocused) 2.dp else 1.dp,
                                color = if (laterFocused) Color.White else Color(0xFF475569),
                                shape = RoundedCornerShape(10.dp)
                            )
                            .clickable(interactionSource = laterInteraction, indication = null) { onDismiss() }
                            .padding(vertical = 12.dp, horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Để sau",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }

    private fun exitToTvHomeLauncher() {
        val launchedHome = if (TvHomeExitPolicy.shouldLaunchExplicitHomeOnExit(com.duytv.app.util.HardwareOptimizer.isTvDevice(this))) {
            try {
                startActivity(buildTvHomeLauncherIntent())
                true
            } catch (_: android.content.ActivityNotFoundException) {
                false
            } catch (_: SecurityException) {
                false
            }
        } else {
            false
        }
        if (!launchedHome && !moveTaskToBack(true)) {
            finish()
        }
    }
}