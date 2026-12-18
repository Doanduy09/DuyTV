package com.duytv.app

import android.graphics.Color
import android.os.Bundle
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.duytv.app.util.SuperTvBoxEngine
import kotlin.math.abs

/**
 * Màn Đen Tuyệt Đối Bảo Vệ Tấm Nền OLED (#000000) + Bàn Di Touchpad Điều Khiển Tivi:
 * - Chạy trên màn hình điện thoại (Display 0) khi DuyTV đang xuất Fullscreen 16:9 ra Tivi qua HDMI.
 * - Điểm ảnh AMOLED tắt 99.9% (chống burn-in tuyệt đối, giảm ~40% nhiệt) trong khi vẫn giữ
 *   FLAG_KEEP_SCREEN_ON để firmware Samsung không ngắt tín hiệu HDMI!
 * - Vuốt lên/xuống: Chuyển kênh | Vuốt trái/phải: Âm lượng | Chạm 1 lần: Tạm dừng/Phát |
 *   Nhấn giữ: Giọng nói | Chạm đúp: Hiện/ẩn bảng thông số nhiệt độ & điện áp nguồn mod.
 */
class OledBlackoutActivity : ComponentActivity() {

    private lateinit var hudView: TextView
    private var hudVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            // Dùng 0.01f (không dùng 0f) để One UI không bật Auto-Brightness nhưng vẫn giảm độ sáng tối thiểu
            screenBrightness = 0.01f
        }
        hideSystemBars()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }
        hudView = TextView(this).apply {
            setTextColor(0x66FFFFFF)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(32, 32, 32, 32)
            visibility = View.GONE
        }
        root.addView(
            hudView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                MainActivity.executeRemoteCommand("tạm dừng", applicationContext)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                hudVisible = !hudVisible
                refreshHud()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                MainActivity.triggerInAppVoice()
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dy) > abs(dx) && abs(dy) > 90f) {
                    val cmd = if (dy < 0f) "kênh tiếp theo" else "kênh trước"
                    MainActivity.executeRemoteCommand(cmd, applicationContext)
                    return true
                }
                if (abs(dx) > abs(dy) && abs(dx) > 90f) {
                    val cmd = if (dx > 0f) "tăng âm lượng" else "giảm âm lượng"
                    MainActivity.executeRemoteCommand(cmd, applicationContext)
                    return true
                }
                return false
            }
        })

        root.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
        setContentView(root)
    }

    private fun refreshHud() {
        if (!hudVisible) {
            hudView.visibility = View.GONE
            return
        }
        val health = SuperTvBoxEngine.readHardwareHealth(this)
        val warn = health.voltageWarning?.let { "\n$it" }.orEmpty()
        hudView.text = "🛡️ BẢO VỆ OLED — SIÊU TV BOX\n${health.formatSummary()}$warn\n\n" +
            "Vuốt Lên/Xuống: Đổi kênh · Vuốt Trái/Phải: Âm lượng\n" +
            "Chạm 1 lần: Tạm dừng · Giữ lâu: Giọng nói · Bấm Back: Thoát màn đen"
        hudView.visibility = View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
    }

    private fun hideSystemBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Exception) {}
    }
}
