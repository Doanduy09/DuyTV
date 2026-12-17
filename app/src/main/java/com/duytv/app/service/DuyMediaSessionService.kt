package com.duytv.app.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.duytv.app.MainActivity
import java.lang.ref.WeakReference

/**
 * Cầu nối MediaSession dùng chung đúng 1 ExoPlayer duy nhất (Zero-Duplicate-Player):
 * - Mở khóa điều khiển chuẩn cho Tai nghe Bluetooth, Màn hình khóa, Samsung DeX, PiP
 *   và chế độ nghe nền tắt màn hình (Android Auto / Xe hơi).
 */
object DuyMediaSessionBridge {
    private const val TAG = "DuyMediaSessionBridge"

    @Volatile
    private var activePlayerRef: WeakReference<Player>? = null

    @Volatile
    var isAudioOnlyBackgroundEnabled: Boolean = false

    @Volatile
    private var activeSessionRef: WeakReference<MediaSession>? = null

    fun attachPlayer(context: Context, player: Player) {
        activePlayerRef = WeakReference(player)
        try {
            val session = activeSessionRef?.get()
            if (session != null && session.player !== player) {
                session.player = player
            }
            if (isAudioOnlyBackgroundEnabled) {
                startBackgroundService(context)
            }
        } catch (e: Exception) {
            Log.w(TAG, "attachPlayer skipped: ${e.message}")
        }
    }

    fun detachPlayer(player: Player) {
        if (activePlayerRef?.get() === player) {
            activePlayerRef = null
        }
    }

    fun getActivePlayer(): Player? = activePlayerRef?.get()

    internal fun registerSession(session: MediaSession?) {
        activeSessionRef = session?.let { WeakReference(it) }
    }

    fun setAudioOnlyBackground(context: Context, enabled: Boolean) {
        isAudioOnlyBackgroundEnabled = enabled
        if (enabled && getActivePlayer() != null) {
            startBackgroundService(context)
        } else if (!enabled) {
            stopBackgroundService(context)
        }
    }

    private fun startBackgroundService(context: Context) {
        try {
            val intent = Intent(context.applicationContext, DuyMediaSessionService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.applicationContext.startForegroundService(intent)
            } else {
                context.applicationContext.startService(intent)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startBackgroundService skipped: ${e.message}")
        }
    }

    fun stopBackgroundService(context: Context) {
        try {
            context.applicationContext.stopService(
                Intent(context.applicationContext, DuyMediaSessionService::class.java)
            )
        } catch (_: Exception) {}
    }
}

@OptIn(UnstableApi::class)
class DuyMediaSessionService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = DuyMediaSessionBridge.getActivePlayer() ?: return
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val sessionActivity = PendingIntent.getActivity(this, 101, launchIntent, piFlags)

        mediaSession = MediaSession.Builder(this, player)
            .setId("duytv_main_session")
            .setSessionActivity(sessionActivity)
            .build()
        DuyMediaSessionBridge.registerSession(mediaSession)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (!DuyMediaSessionBridge.isAudioOnlyBackgroundEnabled || player == null || !player.playWhenReady) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        DuyMediaSessionBridge.registerSession(null)
        try {
            mediaSession?.release()
        } catch (_: Exception) {}
        mediaSession = null
        super.onDestroy()
    }
}
