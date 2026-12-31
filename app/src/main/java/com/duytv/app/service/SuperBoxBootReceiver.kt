package com.duytv.app.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.duytv.app.MainActivity
import com.duytv.app.util.SuperTvBoxEngine

/**
 * Tự động khởi động thẳng vào DuyTV Siêu TV Box khi cắm nguồn điện AC trở lại (BOOT_COMPLETED).
 * Lưu ý: trên Android 10+, cần cấp quyền SYSTEM_ALERT_WINDOW (tự động cấp qua script setup_samsung_super_tvbox.ps1).
 */
class SuperBoxBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return

        // Trên Android TV / SHIELD / Sharp: Tự động bật dịch vụ nhận truyền không dây :8888 và tự kích hoạt thay nút Micro Google nếu có quyền
        LanCastKeepAliveService.startIfTvDevice(context)
        val appCtx = context.applicationContext
        com.duytv.app.util.VoiceTakeoverManager.trySilentAutoTakeover(appCtx)
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            com.duytv.app.util.VoiceTakeoverManager.trySilentAutoTakeover(appCtx)
        }, 6_000L)

        if (!SuperTvBoxEngine.isSuperTvBoxActive(context)) return

        Log.i("SuperBoxBootReceiver", "BOOT_COMPLETED detected in Super TV Box mode -> launching DuyTV")
        SuperTvBoxEngine.ensureTvBoxServersRunning(context)

        val launchedExt = SuperTvBoxEngine.launchFullscreenOnExternalDisplay(context)
        if (!launchedExt) {
            try {
                val launch = Intent(context.applicationContext, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                context.applicationContext.startActivity(launch)
            } catch (e: Exception) {
                Log.w("SuperBoxBootReceiver", "Auto-launch skipped (grant SYSTEM_ALERT_WINDOW): ${e.message}")
            }
        }
    }
}
