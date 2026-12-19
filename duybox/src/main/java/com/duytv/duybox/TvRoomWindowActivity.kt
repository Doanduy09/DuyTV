package com.duytv.duybox

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.duytv.duybox.engine.BluetoothRemoteEngine
import com.duytv.duybox.engine.PerTvWorkspaceEngine
import com.duytv.duybox.engine.UniversalDisplayEngine
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import com.duytv.duybox.engine.WirelessTvCastEngine
import com.duytv.duybox.engine.ZeroAppTvCasterEngine

/**
 * Cửa sổ Đa Nhiệm Độc Lập Theo Từng Tivi (`duybox://tv/<ip>` — Thin Compose UI ~15MB RAM, 0 WebView, 0 ExoPlayer):
 * Cho phép mở song song N cửa sổ App trong Android Recents / Split-Screen / Samsung DeX,
 * mỗi cửa sổ khóa cứng vào 1 Tivi/TV Box cụ thể và ghi rõ tên Tivi trên thanh tiêu đề Đa nhiệm.
 */
// [VERIFIED-GOLDEN: dedicated-per-tv-document-window-activity | 2026-12-19 | DO NOT MODIFY UNLESS TARGETED]
class TvRoomWindowActivity : ComponentActivity() {

    private var pinnedIp: String = ""
    private var pinnedName: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val curDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        UniversalDisplayEngine.enableMax120HzRefreshRate(window, curDisplay)
        ZeroAppTvCasterEngine.ensureServerRunning(this)
        BluetoothRemoteEngine.ensureInputMonitor(this)
        BluetoothRemoteEngine.ensureMatrixLoaded(this)

        resolvePinnedTvFromIntent(intent)
        hideBars()

        setContent {
            val savedTab = PerTvWorkspaceEngine.getSavedTabForTv(this, pinnedIp)
            DuyBoxUltraHome(
                isExternalTvWindow = false,
                pinnedWindowTvIp = pinnedIp.takeIf { it.isNotBlank() },
                pinnedWindowTvName = pinnedName.takeIf { it.isNotBlank() },
                requestedTabIndex = savedTab,
                requestedTabTick = 1,
                registerDigitHandler = {},
                registerVoiceKeyHandler = {},
                onLaunchCoverVfd = {
                    startActivity(Intent(this, CoverVfdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                },
                onExitApp = { finishAndRemoveTask() }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (pinnedIp.isNotBlank()) {
            WirelessTvCastEngine.setActiveTarget(this, pinnedIp, pinnedName, lockCurrentSession = true)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        resolvePinnedTvFromIntent(intent)
    }

    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean {
        if (BluetoothRemoteEngine.interceptExternalMouseForProjectedTv(this, ev, pinnedIp)) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (BluetoothRemoteEngine.interceptExternalMouseForProjectedTv(this, ev, pinnedIp)) return true
        return super.dispatchTouchEvent(ev)
    }

    private fun resolvePinnedTvFromIntent(incoming: Intent?) {
        val fromUri = PerTvWorkspaceEngine.parseTvIpFromWindowUriPure(incoming?.dataString)
        val ip = fromUri ?: incoming?.getStringExtra(PerTvWorkspaceEngine.EXTRA_PINNED_TV_IP)?.trim().orEmpty()
        val rawName = incoming?.getStringExtra(PerTvWorkspaceEngine.EXTRA_PINNED_TV_NAME)?.trim().orEmpty()
        val savedWs = PerTvWorkspaceEngine.ensureLoaded(this).firstOrNull { it.tvIp == ip }
        pinnedIp = ip
        pinnedName = savedWs?.displayName ?: WirelessTvCastEngine.friendlyTvName(ip, rawName.ifBlank { ip })
        if (pinnedIp.isNotBlank()) {
            WirelessTvCastEngine.setActiveTarget(this, pinnedIp, pinnedName, lockCurrentSession = true)
            val accent = savedWs?.accentArgb ?: 0xFF10B981L
            PerTvWorkspaceEngine.applyWindowTaskLabel(this, pinnedName, pinnedIp, accent)
            VoiceAntiNoiseBridge.warmUpTts(this)
        }
    }

    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                )
        }
    }
}
// [/VERIFIED-GOLDEN]
