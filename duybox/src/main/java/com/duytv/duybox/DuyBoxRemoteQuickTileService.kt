package com.duytv.duybox

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.duytv.duybox.engine.WirelessTvCastEngine

/**
 * Ô Cài Đặt Nhanh (Quick Settings Tile) "📺 Remote DuyTV":
 * Vuốt thanh trạng thái xuống ở bất kỳ đâu (đang xem YouTube, Zalo, màn hình ngoài...)
 * để bật thẳng bàn điều khiển D-Pad Google TV trong 1 chạm.
 */
class DuyBoxRemoteQuickTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("open_tab", 4)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pi = PendingIntent.getActivity(
                    this,
                    4110,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pi)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (_: Exception) {
            try { startActivity(intent) } catch (_: Exception) {}
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val active = WirelessTvCastEngine.isWifiSessionActive(applicationContext)
        val tvName = WirelessTvCastEngine.getActiveTargetName(applicationContext)
        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Remote DuyTV"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = if (active) tvName else "Mở D-Pad TV"
        }
        tile.updateTile()
    }
}
