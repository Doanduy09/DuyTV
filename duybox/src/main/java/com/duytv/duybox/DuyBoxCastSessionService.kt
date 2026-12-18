package com.duytv.duybox

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.view.KeyEvent
import android.widget.Toast
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import com.duytv.duybox.engine.WirelessTvCastEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * DuyBoxCastSessionService (v4.1.0):
 * - Duy trì phiên điều khiển Tivi Wi-Fi không bị Samsung FreecessController đóng băng khi gập máy Z Flip5,
 *   khóa màn hình hoặc khi Anh Duy đang mở app YouTube thật / Zalo.
 * - Hiển thị Mini-Remote chuẩn MediaStyle ngay trên Màn hình khóa & Màn hình phụ Cover Screen 3.4" của Z Flip5
 *   ([⏯️ Dừng/Phát] [🔉 Tiếng-] [🔊 Tiếng+] [🔴 Tắt TV]).
 * - Gắn VolumeProvider(VOLUME_CONTROL_RELATIVE) lên MediaSession đang ACTIVE để phím cứng Tăng/Giảm Âm Lượng
 *   bên hông điện thoại điều chỉnh thẳng âm lượng Tivi ngay cả khi khóa máy hoặc đang ở ngoài DuyBox.
 * - Tự động hủy sạch 100% ngay khi bấm "🔌 Ngắt & Tắt TV" hoặc ngắt phiên truyền.
 */
class DuyBoxCastSessionService : Service() {

    companion object {
        private const val NOTIF_ID = 4101
        private const val CHANNEL_ID = "duybox_tv_cast_remote"

        const val ACTION_SYNC = "com.duytv.duybox.cast.SYNC"
        const val ACTION_PLAY_PAUSE = "com.duytv.duybox.cast.PLAY_PAUSE"
        const val ACTION_VOL_DOWN = "com.duytv.duybox.cast.VOL_DOWN"
        const val ACTION_VOL_UP = "com.duytv.duybox.cast.VOL_UP"
        const val ACTION_NEXT_CH = "com.duytv.duybox.cast.NEXT_CH"
        const val ACTION_PREV_CH = "com.duytv.duybox.cast.PREV_CH"
        const val ACTION_POWER_OFF = "com.duytv.duybox.cast.POWER_OFF"
        const val EXTRA_SUBTITLE = "extra_subtitle"

        fun syncWithActiveSession(context: Context, subtitle: String? = null) {
            val appCtx = context.applicationContext
            if (WirelessTvCastEngine.isWifiSessionActive(appCtx)) {
                val intent = Intent(appCtx, DuyBoxCastSessionService::class.java).apply {
                    action = ACTION_SYNC
                    if (!subtitle.isNullOrBlank()) putExtra(EXTRA_SUBTITLE, subtitle)
                }
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        appCtx.startForegroundService(intent)
                    } else {
                        appCtx.startService(intent)
                    }
                } catch (_: Exception) {}
            } else {
                stop(appCtx)
            }
        }

        fun stop(context: Context) {
            try {
                context.applicationContext.stopService(Intent(context.applicationContext, DuyBoxCastSessionService::class.java))
            } catch (_: Exception) {}
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var mediaSession: MediaSession? = null
    @Volatile
    private var lastVolAdjustMs: Long = 0L
    @Volatile
    private var currentSubtitle: String = "Phím cứng Âm lượng & Mini-Remote đang điều khiển Tivi"

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        initMediaSession()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sub = intent?.getStringExtra(EXTRA_SUBTITLE)?.takeIf { it.isNotBlank() }
        if (sub != null) currentSubtitle = sub

        if (!WirelessTvCastEngine.isWifiSessionActive(applicationContext) && intent?.action != ACTION_POWER_OFF) {
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        val tvName = WirelessTvCastEngine.getActiveTargetName(applicationContext)
        val tvIp = WirelessTvCastEngine.getActiveTargetIp(applicationContext)
        updateMediaMetadata(tvName, tvIp, currentSubtitle)
        promoteToForeground(tvName, tvIp, currentSubtitle)

        when (intent?.action) {
            ACTION_PLAY_PAUSE -> dispatchRemoteTvKeyOrCommand("PLAY_PAUSE", "tạm dừng")
            ACTION_VOL_DOWN -> dispatchRemoteTvKeyOrCommand("VOLUME_DOWN", "giảm âm lượng")
            ACTION_VOL_UP -> dispatchRemoteTvKeyOrCommand("VOLUME_UP", "tăng âm lượng")
            ACTION_NEXT_CH -> dispatchRemoteTvKeyOrCommand("UP", "kênh tiếp")
            ACTION_PREV_CH -> dispatchRemoteTvKeyOrCommand("DOWN", "kênh trước")
            ACTION_POWER_OFF -> {
                scope.launch {
                    val (_, msg) = WirelessTvCastEngine.disconnectSessionAndHandlePower(
                        context = applicationContext,
                        forcePowerOff = true
                    )
                    withContext(Dispatchers.Main) {
                        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                        stopForegroundCompat()
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        try {
            mediaSession?.isActive = false
            mediaSession?.release()
        } catch (_: Exception) {}
        mediaSession = null
        scope.cancel()
        super.onDestroy()
    }

    private fun initMediaSession() {
        if (mediaSession != null) return
        val session = MediaSession(this, "DuyBoxTvCastSession")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = dispatchRemoteTvKeyOrCommand("PLAY_PAUSE", "tiếp tục")
            override fun onPause() = dispatchRemoteTvKeyOrCommand("PLAY_PAUSE", "tạm dừng")
            override fun onSkipToNext() = dispatchRemoteTvKeyOrCommand("UP", "kênh tiếp")
            override fun onSkipToPrevious() = dispatchRemoteTvKeyOrCommand("DOWN", "kênh trước")
        })
        session.setPlaybackToRemote(object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 50) {
            override fun onAdjustVolume(direction: Int) {
                if (direction == 0 || VoiceAntiNoiseBridge.isTtsCurrentlyActive()) return
                val now = System.currentTimeMillis()
                if (now - lastVolAdjustMs < 140L) return
                lastVolAdjustMs = now
                if (direction > 0) {
                    dispatchRemoteTvKeyOrCommand("VOLUME_UP", "tăng âm lượng")
                } else {
                    dispatchRemoteTvKeyOrCommand("VOLUME_DOWN", "giảm âm lượng")
                }
            }
        })
        val pbState = PlaybackState.Builder()
            .setActions(
                PlaybackState.ACTION_PLAY or
                    PlaybackState.ACTION_PAUSE or
                    PlaybackState.ACTION_PLAY_PAUSE or
                    PlaybackState.ACTION_SKIP_TO_NEXT or
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS
            )
            .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f)
            .build()
        session.setPlaybackState(pbState)
        session.isActive = true
        mediaSession = session
    }

    private fun updateMediaMetadata(tvName: String, tvIp: String, subtitle: String) {
        val session = mediaSession ?: return
        val meta = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "📺 $tvName ($tvIp)")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
            .build()
        session.setMetadata(meta)
    }

    private fun dispatchRemoteTvKeyOrCommand(keyName: String, fallbackCommand: String) {
        scope.launch {
            if (keyName == "VOLUME_UP" || keyName == "VOLUME_DOWN" || keyName == "PLAY_PAUSE") {
                val (dpadOk, _) = WirelessTvCastEngine.sendDpadToActiveTv(applicationContext, keyName)
                if (!dpadOk) {
                    WirelessTvCastEngine.sendCommandToActiveTv(applicationContext, fallbackCommand)
                }
            } else {
                WirelessTvCastEngine.sendCommandToActiveTv(applicationContext, fallbackCommand)
            }
        }
    }

    private fun promoteToForeground(tvName: String, tvIp: String, subtitle: String) {
        val openRemoteIntent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra("open_tab", 4)
        }
        val contentPi = PendingIntent.getActivity(
            this,
            4100,
            openRemoteIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        val mediaStyle = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        mediaSession?.sessionToken?.let { mediaStyle.setMediaSession(it) }

        val notif = builder
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("📺 Đang nối: $tvName ($tvIp)")
            .setContentText(subtitle)
            .setContentIntent(contentPi)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(buildServiceAction(4102, android.R.drawable.ic_media_pause, "Dừng/Phát", ACTION_PLAY_PAUSE))
            .addAction(buildServiceAction(4103, android.R.drawable.ic_media_rew, "Tiếng-", ACTION_VOL_DOWN))
            .addAction(buildServiceAction(4104, android.R.drawable.ic_media_ff, "Tiếng+", ACTION_VOL_UP))
            .addAction(buildServiceAction(4105, android.R.drawable.ic_lock_power_off, "Tắt TV", ACTION_POWER_OFF))
            .setStyle(mediaStyle)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun buildServiceAction(reqCode: Int, iconRes: Int, title: String, action: String): Notification.Action {
        val i = Intent(this, DuyBoxCastSessionService::class.java).setAction(action)
        val pi = PendingIntent.getService(
            this,
            reqCode,
            i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        return Notification.Action.Builder(iconRes, title, pi).build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Điều khiển Tivi màn hình khóa & Cover Screen",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Mini-Remote & đồng bộ phím cứng Âm lượng khi kết nối Tivi Wi-Fi"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun stopForegroundCompat() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Exception) {}
    }
}
