package com.duytv.duybox

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.duytv.duybox.engine.DuyAiBrainEngine
import com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine
import com.duytv.duybox.engine.DuyBoxTvPresentationEngine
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
        const val ACTION_BT_REMOTE_SIM = "com.duytv.duybox.cast.BT_REMOTE_SIM"
        const val EXTRA_SUBTITLE = "extra_subtitle"
        const val EXTRA_BT_DESCRIPTOR = "extra_bt_descriptor"
        const val EXTRA_BT_VP_KEY = "extra_bt_vp_key"
        const val EXTRA_BT_KEY_CODE = "extra_bt_key_code"
        const val EXTRA_BT_REMOTE_NAME = "extra_bt_remote_name"

        private fun isMeshSatelliteArmed(ctx: Context): Boolean {
            val cfg = com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.readConfig(ctx)
            return cfg.role == com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.MeshRole.SATELLITE_NODE &&
                cfg.masterHubIp.isNotBlank()
        }

        fun syncWithActiveSession(context: Context, subtitle: String? = null) {
            val appCtx = context.applicationContext
            if (WirelessTvCastEngine.isWifiSessionActive(appCtx) ||
                VoiceAntiNoiseBridge.shouldRun24x7StandbyService(appCtx) ||
                isMeshSatelliteArmed(appCtx)
            ) {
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
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var castWifiLock: WifiManager.WifiLock? = null
    @Volatile
    private var lastVolAdjustMs: Long = 0L
    @Volatile
    private var currentSubtitle: String = "🎙️ Tắt màn hình vẫn nghe giọng nói · Phím cứng Âm lượng TV"

    override fun onCreate() {
        super.onCreate()
        if (!WirelessTvCastEngine.isSessionLocked() &&
            WirelessTvCastEngine.isAutoConnectTvEnabled(applicationContext) &&
            WirelessTvCastEngine.getActiveTargetIp(applicationContext) != WirelessTvCastEngine.LOCAL_HOST_IP
        ) {
            WirelessTvCastEngine.lockSession()
        }
        ensureChannel()
        initMediaSession()
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.ensureInitialized(applicationContext)
        if (!WirelessTvCastEngine.isWifiSessionActive(applicationContext) && !isMeshSatelliteArmed(applicationContext)) {
            com.duytv.duybox.engine.DuyBoxWifiTurboEngine.reconcileOrphanBackupIfIdleAsync(applicationContext)
        }
        acquireScreenOffVoiceLocks()
        com.duytv.duybox.engine.BluetoothRemoteEngine.tryAutoEnableAccessibilityKeyFilter(applicationContext)
        com.duytv.duybox.engine.BluetoothRemoteEngine.syncRootedScreenOffHidWatcher(applicationContext)
        // Tuần tra nền Headless TV Box mỗi 4s (tự dãn 12s khi TV tắt nguồn):
        // 1) Tự chiếu màn hình Home 16:9 lên Tivi ngay khi kết nối mà Tivi đang chờ rảnh.
        // 2) Tự lưu mốc phút phim đang xem (ResumeSec) & tự chuyển sang Tập N+1 khi hết Tập N kể cả lúc TẮT MÀN HÌNH điện thoại!
        scope.launch {
            var consecutiveOffline = 0
            while (true) {
                if (WirelessTvCastEngine.isWifiSessionActive(applicationContext)) {
                    runCatching { DuyBoxTvPresentationEngine.autoProjectBootHomeIfTvIdle(applicationContext) }
                    val online = runCatching {
                        DuyBoxSmartFeaturesEngine.patrolPlaybackForResumeAndAutoNext(applicationContext)
                    }.getOrDefault(false)
                    consecutiveOffline = if (online) 0 else (consecutiveOffline + 1).coerceAtMost(10)
                    kotlinx.coroutines.delay(if (consecutiveOffline >= 3) 12_000L else 4_500L)
                } else {
                    consecutiveOffline = 0
                    kotlinx.coroutines.delay(8_000L)
                }
            }
        }
        // Gia hạn tự động WakeLock & WifiLock mỗi 20 phút để trực 24/24 suốt ngày đêm không bao giờ ngủ đông khi tắt màn hình!
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(20L * 60L * 1000L)
                if (WirelessTvCastEngine.isWifiSessionActive(applicationContext) ||
                    VoiceAntiNoiseBridge.shouldRun24x7StandbyService(applicationContext) ||
                    isMeshSatelliteArmed(applicationContext)
                ) {
                    acquireScreenOffVoiceLocks()
                    VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(applicationContext)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val sub = intent?.getStringExtra(EXTRA_SUBTITLE)?.takeIf { it.isNotBlank() }
        if (sub != null) {
            val wake = DuyAiBrainEngine.getWakeName(applicationContext)
            currentSubtitle = if (VoiceAntiNoiseBridge.isContinuousWifiVoiceEnabled(applicationContext)) {
                "🎙️ Tắt màn hình vẫn nghe \"$wake ơi\" · Đang phát: $sub"
            } else {
                sub
            }
        } else {
            val wake = DuyAiBrainEngine.getWakeName(applicationContext)
            currentSubtitle = if (VoiceAntiNoiseBridge.isContinuousWifiVoiceEnabled(applicationContext)) {
                "🎙️ Tắt màn hình vẫn nghe \"$wake ơi\" · Phím cứng Âm lượng TV"
            } else {
                "Phím cứng Âm lượng & Mini-Remote đang điều khiển Tivi"
            }
        }

        val shouldStayAlive = WirelessTvCastEngine.isWifiSessionActive(applicationContext) ||
            VoiceAntiNoiseBridge.shouldRun24x7StandbyService(applicationContext) ||
            isMeshSatelliteArmed(applicationContext)
        if (!shouldStayAlive && intent?.action != ACTION_POWER_OFF) {
            releaseAllVoiceAndLocks()
            stopForegroundCompat()
            stopSelf()
            return START_NOT_STICKY
        }

        acquireScreenOffVoiceLocks()
        com.duytv.duybox.engine.ZeroAppTvCasterEngine.ensureServerRunning(applicationContext)
        val tvName = WirelessTvCastEngine.getActiveTargetName(applicationContext)
        val tvIp = WirelessTvCastEngine.getActiveTargetIp(applicationContext)
        if (!WirelessTvCastEngine.isWifiSessionActive(applicationContext)) {
            val wake = DuyAiBrainEngine.getWakeName(applicationContext)
            currentSubtitle = "🤫 Trực 24/24 chờ gọi \"$wake ơi\" (kể cả khi tắt màn hình)"
        }
        updateMediaMetadata(tvName, tvIp, currentSubtitle)
        promoteToForeground(tvName, tvIp, currentSubtitle)
        VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(applicationContext)
        com.duytv.duybox.engine.BluetoothRemoteEngine.syncRootedScreenOffHidWatcher(applicationContext)
        com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.syncDynamicShortcutsForPhoneAi(applicationContext)

        when (intent?.action) {
            ACTION_BT_REMOTE_SIM -> {
                val keyCode = intent.getIntExtra(EXTRA_BT_KEY_CODE, KeyEvent.KEYCODE_UNKNOWN)
                val desc = intent.getStringExtra(EXTRA_BT_DESCRIPTOR).orEmpty().trim()
                val vpKey = intent.getStringExtra(EXTRA_BT_VP_KEY).orEmpty().trim()
                val remName = intent.getStringExtra(EXTRA_BT_REMOTE_NAME).orEmpty().trim().ifBlank { "Bluetooth HID Remote" }
                if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                    scope.launch {
                        com.duytv.duybox.engine.BluetoothRemoteEngine.dispatchScreenOffExternalKey(
                            context = applicationContext,
                            keyCode = keyCode,
                            descriptor = desc,
                            vpKey = vpKey,
                            remoteName = remName
                        )
                    }
                }
            }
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
                        releaseAllVoiceAndLocks()
                        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                        stopForegroundCompat()
                        stopSelf()
                    }
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Người dùng chủ động vuốt đóng hẳn DuyBox khỏi Đa nhiệm -> nhả sạch 100% Mic + WakeLock + WifiLock (0 ăn ngầm pin!)
        VoiceAntiNoiseBridge.setStandby24x7Armed(applicationContext, false)
        WirelessTvCastEngine.disconnectSession()
        releaseAllVoiceAndLocks()
        stopForegroundCompat()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releaseAllVoiceAndLocks()
        try {
            mediaSession?.isActive = false
            mediaSession?.release()
        } catch (_: Exception) {}
        mediaSession = null
        scope.cancel()
        super.onDestroy()
    }

    private fun acquireScreenOffVoiceLocks() {
        try {
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                val wl = cpuWakeLock ?: pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DuyBox:ScreenOffVoiceLock").apply {
                    setReferenceCounted(false)
                    cpuWakeLock = this
                }
                // Bảo hiểm tự nhả sau tối đa 6 giờ (gia hạn mỗi nhịp heartbeat) để 0% nguy cơ kẹt pin ngầm
                wl.acquire(6L * 60L * 60L * 1000L)
            }
        } catch (_: Exception) {}

        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                val needLowLatencyWifi = WirelessTvCastEngine.isWifiSessionActive(applicationContext) ||
                    isMeshSatelliteArmed(applicationContext)
                if (needLowLatencyWifi) {
                    val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    } else {
                        @Suppress("DEPRECATION")
                        WifiManager.WIFI_MODE_FULL_HIGH_PERF
                    }
                    val wLock = castWifiLock ?: wm.createWifiLock(mode, "DuyBox:CastLowLatencyWifi").apply {
                        setReferenceCounted(false)
                        castWifiLock = this
                    }
                    if (!wLock.isHeld) wLock.acquire()
                    scope.launch {
                        runCatching {
                            com.duytv.duybox.engine.DuyBoxWifiTurboEngine.engageHighThroughputCastingMode(applicationContext)
                        }
                    }
                } else {
                    if (castWifiLock?.isHeld == true) {
                        // Khi chưa nối Tivi (chỉ trực 24/24 chờ "Lâm ơi mở tivi +"), nhả WIFI_MODE_FULL_LOW_LATENCY
                        // để chip Wi-Fi ngủ DTIM chuẩn IEEE 802.11 (tiết kiệm ~35-45 mA pin mà vẫn đánh thức tức thì <10ms!)
                        castWifiLock?.release()
                        scope.launch { com.duytv.duybox.engine.DuyBoxWifiTurboEngine.releaseHighThroughputCastingMode() }
                    } else {
                        com.duytv.duybox.engine.DuyBoxWifiTurboEngine.reconcileOrphanBackupIfIdleAsync(applicationContext)
                    }
                }
            }
        } catch (_: Exception) {}
    }

    private fun releaseAllVoiceAndLocks() {
        VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(applicationContext)
        val keepStandby = WirelessTvCastEngine.isWifiSessionActive(applicationContext) ||
            VoiceAntiNoiseBridge.shouldRun24x7StandbyService(applicationContext) ||
            isMeshSatelliteArmed(applicationContext)
        if (!keepStandby) {
            VoiceAntiNoiseBridge.stopGlobalContinuousVoiceLoop()
        }
        com.duytv.duybox.engine.BluetoothRemoteEngine.stopRootedScreenOffHidWatcher()
        com.duytv.duybox.engine.DuyBoxWifiTurboEngine.releaseHighThroughputCastingMode()
        try {
            if (castWifiLock?.isHeld == true) castWifiLock?.release()
        } catch (_: Throwable) {}
        castWifiLock = null

        try {
            if (cpuWakeLock?.isHeld == true) cpuWakeLock?.release()
        } catch (_: Throwable) {}
        cpuWakeLock = null
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.onTrimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.onLowMemory()
    }

    private fun initMediaSession() {
        if (mediaSession != null) return
        val session = MediaSession(this, "DuyBoxTvCastSession")
        session.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val ke = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                }
                if (ke != null && ke.device != null && com.duytv.duybox.engine.BluetoothRemoteEngine.isExternalRemoteOrController(ke.device)) {
                    val primaryIp = WirelessTvCastEngine.getActiveTargetIp(applicationContext)
                    val (_, targetIp) = com.duytv.duybox.engine.BluetoothRemoteEngine.interceptLearnOrResolveTargetTv(
                        applicationContext, ke, primaryIp
                    )
                    val translated = com.duytv.duybox.engine.BluetoothRemoteEngine.translateKeyEvent(ke, interceptVolumeKeys = true)
                    if (translated != null && targetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                        val targetName = WirelessTvCastEngine.friendlyTvName(targetIp, targetIp)
                        VoiceAntiNoiseBridge.wakePhoneScreenBrieflyOnVoiceWake(applicationContext)
                        scope.launch {
                            if (translated !is com.duytv.duybox.engine.BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction) {
                                com.duytv.duybox.engine.BluetoothRemoteEngine.ensureTargetTvAwakeOnRemotePress(
                                    applicationContext, targetIp, targetName
                                )
                            }
                            DuyBoxTvPresentationEngine.handleSecondaryRoomRemoteIntent(
                                applicationContext, targetIp, targetName, translated
                            )
                        }
                        return true
                    }
                }
                return super.onMediaButtonEvent(mediaButtonIntent)
            }
            override fun onPlay() = dispatchRemoteTvKeyOrCommand("PLAY_PAUSE", "tiếp tục")
            override fun onPause() = dispatchRemoteTvKeyOrCommand("PLAY_PAUSE", "tạm dừng")
            override fun onSkipToNext() = dispatchRemoteTvKeyOrCommand("UP", "kênh tiếp")
            override fun onSkipToPrevious() = dispatchRemoteTvKeyOrCommand("DOWN", "kênh trước")
            override fun onPlayFromSearch(query: String?, extras: android.os.Bundle?) {
                com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.dispatchExternalPhoneAiCommandAsync(
                    context = applicationContext,
                    rawQuery = query.orEmpty()
                )
            }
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
                    PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                    PlaybackState.ACTION_PLAY_FROM_SEARCH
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

        val hasMicPerm = ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val wantScreenOffMic = hasMicPerm && VoiceAntiNoiseBridge.isContinuousWifiVoiceEnabled(applicationContext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wantScreenOffMic) {
            try {
                startForeground(
                    NOTIF_ID,
                    notif,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                )
            } catch (e: Exception) {
                Log.w("DuyBoxCastSessionSvc", "MICROPHONE FGS upgrade deferred (${e.message}), using MEDIA_PLAYBACK")
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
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
