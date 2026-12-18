package com.duytv.duybox

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.duytv.duybox.engine.DuyBoxHardwareCore

/**
 * Tự động đánh thức DuyBox Google TV OS khi cấp nguồn AC ngoài (Chế độ Siêu TV Box cố định 24/7):
 * - Tương thích Direct-Boot (`LOCKED_BOOT_COMPLETED` với Device-Protected Storage, không crash trước khi mở khóa).
 * - Khi có màn hình HDMI ngoài (`extId != null`), phóng chuẩn `TvBoxDisplayActivity` (16:9 213/320 dpi)
 *   thay vì `MainActivity` (DPI điện thoại).
 * - Tuân thủ rào cản Background Activity Launch (BAL) Android 10–14 (`Settings.canDrawOverlays`).
 */
class DuyBoxBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return

        val safeCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            context.applicationContext.createDeviceProtectedStorageContext()
        } else {
            context.applicationContext
        }

        val canLaunchBg = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(safeCtx)
        val extId = DuyBoxHardwareCore.findExternalDisplayId(safeCtx)

        if (extId != null) {
            val tvIntent = Intent(safeCtx, TvBoxDisplayActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            if (canLaunchBg) {
                DuyBoxHardwareCore.launchActivityOnDisplay(safeCtx, tvIntent, extId)
            }
            return
        }

        if (action == Intent.ACTION_BOOT_COMPLETED && canLaunchBg) {
            val mainIntent = Intent(safeCtx, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            try {
                safeCtx.startActivity(mainIntent)
            } catch (_: Exception) {}
        }
    }
}
