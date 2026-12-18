package com.duytv.duybox

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.duytv.duybox.engine.DuyBoxHardwareCore

/**
 * Tự động đánh thức DuyBox Ultra OS lên màn hình HDMI 16:9 khi cấp nguồn AC trở lại.
 */
class DuyBoxBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return

        val mainIntent = Intent(context.applicationContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val extId = DuyBoxHardwareCore.findExternalDisplayId(context)
        if (extId != null) {
            DuyBoxHardwareCore.launchActivityOnDisplay(context, mainIntent, extId)
        } else {
            try { context.applicationContext.startActivity(mainIntent) } catch (_: Exception) {}
        }
    }
}
