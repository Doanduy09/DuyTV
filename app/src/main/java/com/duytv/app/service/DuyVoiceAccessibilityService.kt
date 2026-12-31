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

    private fun hasActiveOrFocusedExternalVoiceWindow(): Boolean {
        val activeRoot = try { rootInActiveWindow } catch (_: Exception) { null }
        if (activeRoot != null) {
            try {
                val activePkg = activeRoot.packageName?.toString()
                if (com.duytv.app.util.VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay(activePkg, "")) {
                    return true
                }
            } catch (_: Exception) {
            } finally {
                @Suppress("DEPRECATION")
                try { activeRoot.recycle() } catch (_: Exception) {}
            }
        }
        val winList = try { windows } catch (_: Exception) { emptyList() }
        var matched = false
        for (w in winList) {
            try {
                if (!matched && (w.isFocused || w.isActive)) {
                    val r = try { w.root } catch (_: Exception) { null }
                    if (r != null) {
                        try {
                            val pkg = r.packageName?.toString()
                            if (com.duytv.app.util.VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay(pkg, "")) {
                                matched = true
                            }
                        } finally {
                            @Suppress("DEPRECATION")
                            try { r.recycle() } catch (_: Exception) {}
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                @Suppress("DEPRECATION")
                try { w.recycle() } catch (_: Exception) {}
            }
        }
        return matched
    }

    private fun launchDuyVoiceAfterIntercept() {
        isDismissingExternalOverlay = false
        if (VoiceOverlayActivity.isOverlayActive) return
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
        // Lớp dự phòng bắt Google Assistant trên TV (katniss, cả VoiceInteractionSession qua BLE IPC),
        // Phone (googlequicksearchbox) & FPT Voice ngay cả khi firmware OEM bỏ qua KeyEvent.
        if (event == null || VoiceOverlayActivity.isOverlayActive || isDismissingExternalOverlay) return
        val matched = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ->
                com.duytv.app.util.VoiceTakeoverManager.shouldInterceptExternalVoiceOverlay(
                    event.packageName?.toString(),
                    event.className?.toString().orEmpty()
                )
            AccessibilityEvent.TYPE_WINDOWS_CHANGED ->
                hasActiveOrFocusedExternalVoiceWindow()
            else -> false
        }
        if (!matched) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastKatnissInterceptAt < 900L) return
        if (!VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.GOOGLE_OVERLAY_INTERCEPT, now)) return
        lastKatnissInterceptAt = now
        isDismissingExternalOverlay = true

        // Đóng bước 1: ngắt micro / đóng cửa sổ Google Assistant ngay lập tức
        try {
            performGlobalAction(GLOBAL_ACTION_BACK)
        } catch (_: Exception) {}

        // Đóng bước 2 & 3 có điều kiện: chỉ gửi BACK thêm khi thanh gợi ý Katniss vẫn còn đang focus
        // (tránh lọt phím BACK vào ứng dụng YouTube / DuyTV bên dưới).
        mainHandler.postDelayed({
            if (!hasActiveOrFocusedExternalVoiceWindow()) {
                launchDuyVoiceAfterIntercept()
                return@postDelayed
            }
            try {
                performGlobalAction(GLOBAL_ACTION_BACK)
            } catch (_: Exception) {}
            mainHandler.postDelayed({
                if (hasActiveOrFocusedExternalVoiceWindow()) {
                    try {
                        performGlobalAction(GLOBAL_ACTION_BACK)
                    } catch (_: Exception) {}
                    mainHandler.postDelayed({ launchDuyVoiceAfterIntercept() }, 120L)
                } else {
                    launchDuyVoiceAfterIntercept()
                }
            }, 180L)
        }, 180L)
    }

    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val isVoiceKey = keyCode == KeyEvent.KEYCODE_VOICE_ASSIST ||
                         keyCode == KeyEvent.KEYCODE_ASSIST ||
                         keyCode == KeyEvent.KEYCODE_SEARCH

        if (isVoiceKey) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0 &&
                    VoiceTriggerArbitrator.tryAcquire(VoiceTriggerArbitrator.Source.ACCESSIBILITY_KEY)
                ) {
                    MainActivity.triggerVoiceFromService(applicationContext, event)
                }
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (VoiceOverlayActivity.isOverlayActive) {
                    return false
                }
                MainActivity.triggerVoiceFromService(applicationContext, event)
            }
            return true
        }

        return super.onKeyEvent(event)
    }
}
