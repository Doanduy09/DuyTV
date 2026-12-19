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
import com.duytv.duybox.engine.BluetoothRemoteEngine
import com.duytv.duybox.engine.DuyBoxTvPresentationEngine
import com.duytv.duybox.engine.UniversalDisplayEngine
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import com.duytv.duybox.engine.WirelessTvCastEngine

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
    private var onRemoteIntentKey: ((BluetoothRemoteEngine.RemoteKeyIntent) -> Unit)? = null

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
        val disp = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        UniversalDisplayEngine.enableMax120HzRefreshRate(window, disp)
        VoiceAntiNoiseBridge.warmUpTts(this)
        hideSystemBars()

        setContent {
            DuyBoxUltraHome(
                isExternalTvWindow = true,
                registerDigitHandler = { handler -> onDigitKey = handler },
                registerVoiceKeyHandler = { handler -> onVoiceKey = handler },
                registerMediaActionHandler = { handler -> onMediaActionKey = handler },
                registerRemoteIntentHandler = { handler -> onRemoteIntentKey = handler },
                onLaunchCoverVfd = {
                    startActivity(Intent(this, CoverVfdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
            )
        }
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isEditingText = currentFocus is android.widget.EditText
        if (isEditingText &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.keyCode != KeyEvent.KEYCODE_CHANNEL_UP &&
            event.keyCode != KeyEvent.KEYCODE_CHANNEL_DOWN
        ) {
            return super.dispatchKeyEvent(event)
        }
        val interceptVol = (WirelessTvCastEngine.isWifiSessionActive(this) ||
            DuyBoxTvPresentationEngine.isPresentationMountedFlow.value) &&
            !VoiceAntiNoiseBridge.isTtsCurrentlyActive()
        val translated = BluetoothRemoteEngine.translateKeyEvent(
            event = event,
            interceptVolumeKeys = interceptVol
        )
        if (translated != null) {
            onRemoteIntentKey?.invoke(translated)
            return true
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
