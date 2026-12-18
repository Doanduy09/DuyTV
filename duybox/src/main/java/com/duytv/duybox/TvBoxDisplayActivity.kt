package com.duytv.duybox

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.duytv.duybox.engine.UniversalDisplayEngine
import com.duytv.duybox.engine.VoiceAntiNoiseBridge

/**
 * Activity Chuyên Biệt Cho Màn Hình TV Ngoài (16:9 Fullscreen):
 * - Tách taskAffinity độc lập (`com.duytv.duybox.tvdisplay`) để không bị lỗi khóa xoay dọc (Portrait Lock)
 *   trên Xiaomi HyperOS / Google Pixel khi điện thoại cầm dọc.
 * - Override attachBaseContext() ép DPI chuẩn TV (213 dpi cho 1080p, 320 dpi cho 4K), khắc phục triệt để
 *   tình trạng chữ/nút khổng lồ khi Android kế thừa 480–560 dpi từ màn hình điện thoại.
 * - Bắt trực tiếp phím số 0–9 (Sharp) và nút Mic Remote Bluetooth (KEYCODE_VOICE_ASSIST / KEYCODE_SEARCH).
 */
class TvBoxDisplayActivity : ComponentActivity() {

    private var onDigitKey: ((Int) -> Unit)? = null
    private var onVoiceKey: (() -> Unit)? = null
    private var onMediaActionKey: ((String) -> Unit)? = null

    override fun attachBaseContext(newBase: Context) {
        val ext = UniversalDisplayEngine.inspectExternalDisplays(newBase).firstOrNull()
        val targetDpi = ext?.recommendedDpi ?: 213
        val cfg = Configuration(newBase.resources.configuration).apply {
            densityDpi = targetDpi
        }
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VoiceAntiNoiseBridge.warmUpTts(this)
        hideSystemBars()

        setContent {
            DuyBoxUltraHome(
                isExternalTvWindow = true,
                registerDigitHandler = { handler -> onDigitKey = handler },
                registerVoiceKeyHandler = { handler -> onVoiceKey = handler },
                registerMediaActionHandler = { handler -> onMediaActionKey = handler },
                onLaunchCoverVfd = {
                    startActivity(Intent(this, CoverVfdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
            )
        }
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST || event.keyCode == KeyEvent.KEYCODE_SEARCH) {
                onVoiceKey?.invoke()
                return true
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                    onMediaActionKey?.invoke("kênh tiếp theo"); return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    onMediaActionKey?.invoke("kênh trước"); return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    onMediaActionKey?.invoke("tạm dừng"); return true
                }
            }
            val digit = mapKeyCodeToDigit(event.keyCode)
            if (digit in 0..9) {
                onDigitKey?.invoke(digit)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun hideSystemBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val ctrl = WindowCompat.getInsetsController(window, window.decorView)
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Exception) {}
    }
}
