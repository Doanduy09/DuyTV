package com.duytv.duybox

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.duytv.duybox.engine.DuyBoxHardwareCore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ô Cài Đặt Nhanh (Quick Settings Tile) cho thanh trạng thái Samsung One UI 7:
 * Cho phép Anh Duy vuốt xuống bấm 1 chạm TẮT/BẬT Chia sẻ USB Internet ngay cả khi
 * đang bật Chế độ Máy bay (khiến nút gốc One UI bị xám mờ), mà vẫn giữ mặc định cắm cáp tự bật.
 */
class UsbTetherQuickTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        val currentlyOn = DuyBoxHardwareCore.isUsbTetheringActive()
        val targetEnable = !currentlyOn
        updateTileUi(active = targetEnable, busy = true)

        scope.launch {
            val res = DuyBoxHardwareCore.setUsbTetheringDetailed(
                context = applicationContext,
                enable = targetEnable,
                keepAutoShareOnPlug = DuyBoxHardwareCore.isAutoUsbShareOnPlugEnabled(applicationContext)
            )
            refreshTileState()
            withContext(Dispatchers.Main) {
                when (res) {
                    is DuyBoxHardwareCore.UsbTetherResult.Success -> {
                        Toast.makeText(applicationContext, res.message, Toast.LENGTH_SHORT).show()
                    }
                    is DuyBoxHardwareCore.UsbTetherResult.RootRequired -> {
                        Toast.makeText(applicationContext, res.message, Toast.LENGTH_LONG).show()
                        if (!DuyBoxHardwareCore.openRootManagerForGrant(applicationContext)) {
                            DuyBoxHardwareCore.openSystemTetherSettings(applicationContext)
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun refreshTileState() {
        updateTileUi(active = DuyBoxHardwareCore.isUsbTetheringActive(), busy = false)
    }

    private fun updateTileUi(active: Boolean, busy: Boolean) {
        val tile = qsTile ?: return
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "USB Internet"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                busy -> "Đang chuyển..."
                active -> "Đang chia sẻ"
                else -> "Đã tắt tạm"
            }
        }
        tile.updateTile()
    }
}
