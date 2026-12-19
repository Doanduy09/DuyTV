package com.duytv.duybox

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.duytv.duybox.engine.BluetoothRemoteEngine
import com.duytv.duybox.engine.DuyBoxTvPresentationEngine
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import com.duytv.duybox.engine.WirelessTvCastEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * DuyBoxBtRemoteAccessibilityService (v5.4.0):
 * - Bắt trực tiếp sự kiện phím cứng từ các Remote Bluetooth / 2.4GHz HID ghép đôi (Remote #1..#4)
 *   ngay cả khi MainActivity ở dưới nền, khóa màn hình hoặc màn hình điện thoại đã tắt đen 0-nit!
 * - Tự động tra cứu Tivi đã khóa theo Descriptor của chiếc Remote vừa bấm, tự đánh thức Tivi đó nếu đang Standby,
 *   và điều hướng Hệ Điều Hành Google TV 1920x1080 độc lập của riêng Tivi đó mà KHÔNG làm sáng màn hình điện thoại!
 */
class DuyBoxBtRemoteAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Không đọc nội dung màn hình (canRetrieveWindowContent=false) — chỉ lọc phím Remote Bluetooth.
    }

    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val dev = event.device ?: return false
        if (!BluetoothRemoteEngine.isExternalRemoteOrController(dev)) return false

        val appCtx = applicationContext
        val primaryIp = WirelessTvCastEngine.getActiveTargetIp(appCtx)
        val (learnedBanner, resolvedTvIp) = BluetoothRemoteEngine.interceptLearnOrResolveTargetTv(
            context = appCtx,
            event = event,
            fallbackPrimaryTvIp = primaryIp
        )
        if (learnedBanner != null) return true
        if (resolvedTvIp.isBlank() || resolvedTvIp == WirelessTvCastEngine.LOCAL_HOST_IP) return false

        val interceptVol = !VoiceAntiNoiseBridge.isTtsCurrentlyActive()
        val translated = BluetoothRemoteEngine.translateKeyEvent(event, interceptVolumeKeys = interceptVol) ?: return false

        val roomName = BluetoothRemoteEngine.lockedRoomsFlow.value
            .firstOrNull { it.tvIp == resolvedTvIp }?.tvName
            ?: WirelessTvCastEngine.friendlyTvName(resolvedTvIp, resolvedTvIp)
        val isWakeKey = translated is BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction ||
            event.keyCode == KeyEvent.KEYCODE_HOME ||
            event.keyCode == KeyEvent.KEYCODE_WAKEUP

        VoiceAntiNoiseBridge.wakePhoneScreenBrieflyOnVoiceWake(appCtx)
        scope.launch {
            if (translated !is BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction) {
                BluetoothRemoteEngine.ensureTargetTvAwakeOnRemotePress(
                    context = appCtx,
                    targetTvIp = resolvedTvIp,
                    targetTvName = roomName,
                    isExplicitWakeKey = isWakeKey
                )
            }
            DuyBoxTvPresentationEngine.handleSecondaryRoomRemoteIntent(
                context = appCtx,
                roomTvIp = resolvedTvIp,
                roomTvName = roomName,
                intent = translated
            )
        }
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
