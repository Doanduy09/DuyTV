package com.duytv.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.duytv.app.R
import com.duytv.app.util.DlnaMediaRenderer
import com.duytv.app.util.HardwareOptimizer
import com.duytv.app.util.LanCommandReceiver
import com.duytv.app.util.LanMediaServer

/**
 * Giữ tiến trình nhận lệnh & truyền hình không dây (:8888 / DLNA) luôn sống trên Android TV / TV Box (SHIELD, Sharp, Google TV):
 * Ngăn hệ điều hành Android TV tự động kill tiến trình nền (`Killing com.duytv.app (adj 985): empty #17`)
 * sau khi người dùng thoát ra màn hình chính TV hoặc tắt màn hình chờ Standby.
 * Chỉ kích hoạt trên thiết bị TV (không chạy ngầm trên điện thoại để bảo vệ pin 100%).
 */
class LanCastKeepAliveService : Service() {

    companion object {
        private const val CHANNEL_ID = "duytv_lan_cast_receiver"
        private const val NOTIF_ID = 8888

        fun startIfTvDevice(context: Context) {
            val appCtx = context.applicationContext
            if (!HardwareOptimizer.isTvDevice(appCtx)) return
            try {
                val intent = Intent(appCtx, LanCastKeepAliveService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (_: Exception) {}
        }
    }

    override fun onCreate() {
        super.onCreate()
        promoteToSilentForeground()
        ensureServersStarted()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToSilentForeground()
        ensureServersStarted()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureServersStarted() {
        val appCtx = applicationContext
        LanCommandReceiver.start(appCtx)
        LanMediaServer.start(appCtx)
        DlnaMediaRenderer.start(appCtx)
    }

    private fun promoteToSilentForeground() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                if (nm?.getNotificationChannel(CHANNEL_ID) == null) {
                    val ch = NotificationChannel(
                        CHANNEL_ID,
                        "DuyTV Truyền Không Dây (:8888)",
                        NotificationManager.IMPORTANCE_MIN
                    ).apply {
                        setShowBadge(false)
                        enableVibration(false)
                        setSound(null, null)
                    }
                    nm?.createNotificationChannel(ch)
                }
            }
            val notif: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_logo)
                .setContentTitle("DuyTV sẵn sàng nhận truyền không dây")
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setSilent(true)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {}
    }
}
