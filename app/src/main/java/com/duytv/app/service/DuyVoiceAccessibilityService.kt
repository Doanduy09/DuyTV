package com.duytv.app.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.duytv.app.MainActivity
import com.duytv.app.VoiceOverlayActivity
import com.duytv.app.util.HardwareOptimizer
import com.duytv.app.util.LanCommandReceiver
import com.duytv.app.util.LanMediaServer
import com.duytv.app.util.VoiceAssistantManager
import com.duytv.app.util.VoiceTakeoverManager
import java.lang.ref.WeakReference
import java.util.LinkedList

data class ScreenUiSnapshot(
    val activePackage: String? = null,
    val visibleLabels: List<String> = emptyList()
)

/**
 * DuyVoiceAccessibilityService:
 * - Lắng nghe và đánh chặn triệt để phím Micro Remote TV (KEYCODE_VOICE_ASSIST, KEYCODE_ASSIST, KEYCODE_SEARCH).
 * - Cung cấp năng lực điều khiển toàn hệ thống TV (Global Actions, đọc màn hình, bấm nút & cuộn UI ở mọi app).
 */
class DuyVoiceAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        private var instanceRef: WeakReference<DuyVoiceAccessibilityService>? = null

        fun isServiceConnected(): Boolean = instanceRef?.get() != null

        fun performTvGlobalAction(action: Int): Boolean {
            return try {
                instanceRef?.get()?.performGlobalAction(action) ?: false
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Mở Activity (DuyTV hoặc YouTube TV 4K/8K) trực tiếp từ ngữ cảnh AccessibilityService:
         * Vượt qua hoàn toàn rào cản Background Activity Launch (BAL) trên Android 10–15 (SHIELD TV / Google TV)
         * ngay cả khi DuyTV đang nằm nền ở màn hình Home Android TV hoặc TV vừa thức dậy từ Standby!
         */
        fun startActivityFromAccessibility(intent: android.content.Intent): Boolean {
            val svc = instanceRef?.get() ?: return false
            return try {
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                svc.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }

        private const val MAX_BFS_NODES = 300

        fun captureScreenContext(maxLabels: Int = 15): ScreenUiSnapshot {
            val svc = instanceRef?.get() ?: return ScreenUiSnapshot()
            val root = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return ScreenUiSnapshot()
            val pkg = root.packageName?.toString()
            val labels = LinkedHashSet<String>()
            val queue = LinkedList<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            try {
                while (queue.isNotEmpty() && labels.size < maxLabels && visited < MAX_BFS_NODES) {
                    val node = queue.poll() ?: continue
                    visited++
                    val rawText = node.text?.toString()?.trim()?.takeIf { it.isNotBlank() }
                        ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotBlank() }
                    if (rawText != null && rawText.length in 2..60 && (node.isClickable || node.isFocusable)) {
                        labels.add(rawText)
                    }
                    for (i in 0 until node.childCount) {
                        node.getChild(i)?.let { queue.add(it) }
                    }
                    if (node !== root) {
                        @Suppress("DEPRECATION")
                        node.recycle()
                    }
                }
            } catch (_: Exception) {
            } finally {
                @Suppress("DEPRECATION")
                while (queue.isNotEmpty()) {
                    val rem = queue.poll()
                    if (rem != null && rem !== root) {
                        try { rem.recycle() } catch (_: Exception) {}
                    }
                }
                @Suppress("DEPRECATION")
                try { root.recycle() } catch (_: Exception) {}
            }
            return ScreenUiSnapshot(activePackage = pkg, visibleLabels = labels.toList())
        }

        fun clickNodeByText(query: String): Boolean {
            val q = query.trim()
            if (q.isBlank()) return false
            val svc = instanceRef?.get() ?: return false
            val root = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return false
            val queue = LinkedList<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            try {
                while (queue.isNotEmpty() && visited < MAX_BFS_NODES) {
                    val node = queue.poll() ?: continue
                    visited++
                    val text = node.text?.toString()?.trim().orEmpty()
                    val desc = node.contentDescription?.toString()?.trim().orEmpty()
                    if (text.contains(q, ignoreCase = true) || desc.contains(q, ignoreCase = true)) {
                        var clickableTarget: AccessibilityNodeInfo? = node
                        while (clickableTarget != null) {
                            if (clickableTarget.isClickable) {
                                val clicked = clickableTarget.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                                if (clickableTarget !== node && clickableTarget !== root) {
                                    @Suppress("DEPRECATION")
                                    try { clickableTarget.recycle() } catch (_: Exception) {}
                                }
                                if (clicked) {
                                    if (node !== root) {
                                        @Suppress("DEPRECATION")
                                        try { node.recycle() } catch (_: Exception) {}
                                    }
                                    return true
                                }
                                break
                            }
                            val nextParent = clickableTarget.parent
                            if (clickableTarget !== node && clickableTarget !== root) {
                                @Suppress("DEPRECATION")
                                try { clickableTarget.recycle() } catch (_: Exception) {}
                            }
                            clickableTarget = nextParent
                        }
                        if (node.isFocusable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                            if (node !== root) {
                                @Suppress("DEPRECATION")
                                try { node.recycle() } catch (_: Exception) {}
                            }
                            return true
                        }
                    }
                    for (i in 0 until node.childCount) {
                        node.getChild(i)?.let { queue.add(it) }
                    }
                    if (node !== root) {
                        @Suppress("DEPRECATION")
                        node.recycle()
                    }
                }
            } catch (_: Exception) {
            } finally {
                @Suppress("DEPRECATION")
                while (queue.isNotEmpty()) {
                    val rem = queue.poll()
                    if (rem != null && rem !== root) {
                        try { rem.recycle() } catch (_: Exception) {}
                    }
                }
                @Suppress("DEPRECATION")
                try { root.recycle() } catch (_: Exception) {}
            }
            return false
        }

        fun scrollWindow(forward: Boolean): Boolean {
            val svc = instanceRef?.get() ?: return false
            val root = try { svc.rootInActiveWindow } catch (_: Exception) { null } ?: return false
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            val queue = LinkedList<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            try {
                while (queue.isNotEmpty() && visited < MAX_BFS_NODES) {
                    val node = queue.poll() ?: continue
                    visited++
                    if (node.isScrollable) {
                        val ok = node.performAction(action)
                        if (node !== root) {
                            @Suppress("DEPRECATION")
                            try { node.recycle() } catch (_: Exception) {}
                        }
                        return ok
                    }
                    for (i in 0 until node.childCount) {
                        node.getChild(i)?.let { queue.add(it) }
                    }
                    if (node !== root) {
                        @Suppress("DEPRECATION")
                        node.recycle()
                    }
                }
            } catch (_: Exception) {
            } finally {
                @Suppress("DEPRECATION")
                while (queue.isNotEmpty()) {
                    val rem = queue.poll()
                    if (rem != null && rem !== root) {
                        try { rem.recycle() } catch (_: Exception) {}
                    }
                }
                @Suppress("DEPRECATION")
                try { root.recycle() } catch (_: Exception) {}
            }
            return false
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instanceRef = WeakReference(this)
        if (HardwareOptimizer.isTvDevice(applicationContext)) {
            try {
                LanCommandReceiver.start(applicationContext)
                LanMediaServer.start(applicationContext)
            } catch (_: Exception) {}
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var lastKatnissInterceptAt: Long = 0L
    @Volatile
    private var isDismissingExternalOverlay: Boolean = false

    override fun onUnbind(intent: Intent?): Boolean {
        mainHandler.removeCallbacksAndMessages(null)
        isDismissingExternalOverlay = false
        instanceRef = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        isDismissingExternalOverlay = false
        instanceRef = null
        super.onDestroy()
    }

    private fun isExternalVoiceStillActiveWindow(): Boolean {
        val activeRoot = try { rootInActiveWindow } catch (_: Exception) { null } ?: return false
        return try {
            val activePkg = activeRoot.packageName?.toString()
            !activePkg.isNullOrBlank() &&
                activePkg != applicationContext.packageName &&
                com.duytv.app.util.VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay(activePkg, "")
        } catch (_: Exception) {
            false
        } finally {
            @Suppress("DEPRECATION")
            try { activeRoot.recycle() } catch (_: Exception) {}
        }
    }

    private fun launchDuyVoiceAfterIntercept() {
        isDismissingExternalOverlay = false
        if (VoiceOverlayActivity.isOverlayActive || MainActivity.isAnyInAppVoiceActive()) return
        try {
            if (MainActivity.isActivityInForeground) {
                MainActivity.dispatchVoiceKeyFromOverlay()
            } else {
                val intent = Intent(applicationContext, VoiceOverlayActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                }
                if (!startActivityFromAccessibility(intent)) {
                    applicationContext.startActivity(intent)
                }
            }
        } catch (_: Exception) {}
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Chỉ bắt TYPE_WINDOW_STATE_CHANGED (tránh vòng lặp storm của TYPE_WINDOWS_CHANGED)
        // và tuyệt đối bỏ qua nếu DuyTV đang mở lớp giọng nói nội bộ.
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (VoiceOverlayActivity.isOverlayActive || MainActivity.isAnyInAppVoiceActive() || isDismissingExternalOverlay) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg == applicationContext.packageName) return
        val cls = event.className?.toString().orEmpty()
        if (!com.duytv.app.util.VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay(pkg, cls)) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastKatnissInterceptAt < 750L) return
        if (!VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.GOOGLE_OVERLAY_INTERCEPT, now)) return
        lastKatnissInterceptAt = now
        isDismissingExternalOverlay = true

        // T+0ms: hạ âm lượng TV tức thì trước khi gửi BACK để tiếng TV không dội vào micro remote đầu câu
        MainActivity.notifyIncomingVoicePreDuck(1800L)

        // Đóng bước 1: ngắt micro / đóng cửa sổ Google Assistant ngay lập tức (1 lần BACK duy nhất trước)
        try {
            performGlobalAction(GLOBAL_ACTION_BACK)
        } catch (_: Exception) {}

        // Kiểm tra nhanh ở 105ms: đã tắt xong Katniss thì mở DuyTV Voice ngay (giảm ~200ms trễ so với trước)
        mainHandler.postDelayed({
            if (!isExternalVoiceStillActiveWindow()) {
                launchDuyVoiceAfterIntercept()
                return@postDelayed
            }
            // Animation đóng Katniss còn chạy: kiểm tra lại ở +115ms (220ms tổng); chỉ BACK lần 2 khi Katniss vẫn active thật sự
            mainHandler.postDelayed({
                if (isExternalVoiceStillActiveWindow()) {
                    try {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    } catch (_: Exception) {}
                    mainHandler.postDelayed({ launchDuyVoiceAfterIntercept() }, 80L)
                } else {
                    launchDuyVoiceAfterIntercept()
                }
            }, 115L)
        }, 105L)
    }

    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val scanCode = event.scanCode
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            keyCode != KeyEvent.KEYCODE_DPAD_UP &&
            keyCode != KeyEvent.KEYCODE_DPAD_DOWN &&
            keyCode != KeyEvent.KEYCODE_DPAD_LEFT &&
            keyCode != KeyEvent.KEYCODE_DPAD_RIGHT &&
            keyCode != KeyEvent.KEYCODE_DPAD_CENTER &&
            keyCode != KeyEvent.KEYCODE_ENTER &&
            keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
            keyCode != KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            VoiceAssistantManager.updateDiag(lastKeyCode = keyCode, lastScanCode = scanCode)
        }
        val isVoiceKey = VoiceTakeoverManager.isVoiceRemoteKey(keyCode, scanCode)

        if (isVoiceKey) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0 &&
                    VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.ACCESSIBILITY_KEY)
                ) {
                    MainActivity.notifyIncomingVoicePreDuck(1800L)
                    MainActivity.triggerVoiceFromService(applicationContext, event)
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (VoiceOverlayActivity.isOverlayActive) {
                    return true
                }
                MainActivity.triggerVoiceFromService(applicationContext, event)
            }
            return true
        }

        return super.onKeyEvent(event)
    }
}
