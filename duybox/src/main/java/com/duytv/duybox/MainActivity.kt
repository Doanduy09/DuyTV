package com.duytv.duybox

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.duytv.duybox.engine.CecAndTvControlBridge
import com.duytv.duybox.engine.DuyAiBrainEngine
import com.duytv.duybox.engine.DuyBoxHardwareCore
import com.duytv.duybox.engine.InstalledTvAppsCatalog
import com.duytv.duybox.engine.UniversalDisplayEngine
import com.duytv.duybox.engine.UniversalThermalPowerGuard
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import com.duytv.duybox.engine.WirelessTvCastEngine
import com.duytv.duybox.engine.YouTubeAndLiveTvCatalogEngine
import com.duytv.duybox.engine.ZeroAppTvCasterEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * DuyBox Ultra OS v3.0 — Giao Diện TV Box Thực Thụ (Google TV / NVIDIA SHIELD / Apple TV)
 * + Điều Khiển Từ Xa Siêu Trực Quan (D-Pad Tròn, Vol/CH Rocker, Giọng Nói "Lâm ơi" Trả Lời TTS).
 * Toàn bộ công cụ phần cứng (Pin, Quạt, USB Internet, OLED VFD, CEC/IP, Overscan) được gom gọn vào ⚙️ Cài Đặt.
 */
class MainActivity : ComponentActivity() {

    private var onDigitKey: ((Int) -> Unit)? = null
    private var onVoiceKey: (() -> Unit)? = null
    private var onMediaActionKey: ((String) -> Unit)? = null
    private var lastHwVolStepMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ZeroAppTvCasterEngine.ensureServerRunning(this)
        VoiceAntiNoiseBridge.warmUpTts(this)
        hideSystemBars()

        setContent {
            DuyBoxUltraHome(
                isExternalTvWindow = false,
                registerDigitHandler = { handler -> onDigitKey = handler },
                registerVoiceKeyHandler = { handler -> onVoiceKey = handler },
                registerMediaActionHandler = { handler -> onMediaActionKey = handler },
                onLaunchCoverVfd = {
                    startActivity(Intent(this, CoverVfdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
            )
        }
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Phím cứng Âm lượng điện thoại điều khiển thẳng Tivi đang giữ kết nối Wi-Fi (Throttle 150ms, nhường TTS "Lâm ơi")
        if ((event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            WirelessTvCastEngine.isWifiSessionActive(this) &&
            !VoiceAntiNoiseBridge.isTtsCurrentlyActive()
        ) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val now = System.currentTimeMillis()
                if (now - lastHwVolStepMs >= 150L) {
                    lastHwVolStepMs = now
                    val cmd = if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) "tăng âm lượng" else "giảm âm lượng"
                    onMediaActionKey?.invoke(cmd)
                }
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST || event.keyCode == KeyEvent.KEYCODE_SEARCH) {
                onVoiceKey?.invoke()
                return true
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                    onMediaActionKey?.invoke("kênh tiếp"); return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    onMediaActionKey?.invoke("kênh trước"); return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    onMediaActionKey?.invoke("tạm dừng"); return true
                }
            }
            val digit = mapKeyCodeToDigit(event.keyCode)
            if (digit in 0..9) {
                onDigitKey?.invoke(digit)
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun hideSystemBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val ctrl = WindowCompat.getInsetsController(window, window.decorView)
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Exception) {}
    }
}

internal fun mapKeyCodeToDigit(keyCode: Int): Int = when (keyCode) {
    KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> 0
    KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> 1
    KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> 2
    KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> 3
    KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> 4
    KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> 5
    KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> 6
    KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> 7
    KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> 8
    KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> 9
    else -> -1
}

private enum class DuyBoxMode { TV_BOX, REMOTE }

private data class QuickChannelCard(
    val id: String,
    val badge: String,
    val title: String,
    val subtitle: String,
    val gradientStart: Color,
    val gradientEnd: Color,
    val command: String? = null,
    val youtubeUrl: String? = null
)

private data class PendingCastRequest(
    val title: String,
    val action: suspend (targetIp: String, targetName: String) -> String
)

@Composable
internal fun DuyBoxUltraHome(
    isExternalTvWindow: Boolean,
    registerDigitHandler: ((Int) -> Unit) -> Unit,
    registerVoiceKeyHandler: (() -> Unit) -> Unit,
    registerMediaActionHandler: ((String) -> Unit) -> Unit = {},
    onLaunchCoverVfd: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var mode by remember { mutableStateOf(DuyBoxMode.TV_BOX) }
    var overscan by remember { mutableStateOf(DuyBoxHardwareCore.getOverscan(context)) }
    var telemetry by remember { mutableStateOf(DuyBoxHardwareCore.readTelemetry(context)) }
    var powerGuard by remember { mutableStateOf(UniversalThermalPowerGuard.readUniversalPowerGuard(context)) }
    var externalTv by remember { mutableStateOf(UniversalDisplayEngine.inspectExternalDisplays(context).firstOrNull()) }
    var platform by remember { mutableStateOf(UniversalDisplayEngine.detectDesktopPlatform(context, externalTv)) }
    var usbTetherOn by remember { mutableStateOf(DuyBoxHardwareCore.isUsbTetheringActive()) }
    var usbTetherBusy by remember { mutableStateOf(false) }
    var wakeName by remember { mutableStateOf(DuyAiBrainEngine.getWakeName(context)) }
    var nextPowerToggleOn by remember { mutableStateOf(true) }
    var isMuted by remember { mutableStateOf(false) }
    var clockStr by remember { mutableStateOf("--:--") }
    var activeTargetIp by remember { mutableStateOf(WirelessTvCastEngine.getActiveTargetIp(context)) }
    var activeTargetName by remember { mutableStateOf(WirelessTvCastEngine.getActiveTargetName(context)) }
    var activeTvLive by remember { mutableStateOf(CecAndTvControlBridge.DuyTvLiveStatus()) }
    var knownTvsStatus by remember {
        mutableStateOf(
            listOf(
                WirelessTvCastEngine.LinkedTvQuickStatus("192.168.1.218", "SHIELD TV", reachable = false, duyTvOnline = false),
                WirelessTvCastEngine.LinkedTvQuickStatus("192.168.1.170", "Tivi SHARP", reachable = false, duyTvOnline = false)
            )
        )
    }
    var continuousWifiVoice by remember { mutableStateOf(VoiceAntiNoiseBridge.isContinuousWifiVoiceEnabled(context)) }
    var autoConnectTv by remember { mutableStateOf(WirelessTvCastEngine.isAutoConnectTvEnabled(context)) }
    var sessionLocked by remember { mutableStateOf(WirelessTvCastEngine.isSessionLocked()) }
    var autoScanningLan by remember { mutableStateOf(false) }
    var pendingCastRequest by remember { mutableStateOf<PendingCastRequest?>(null) }
    var installedApps by remember { mutableStateOf<List<InstalledTvAppsCatalog.TvAppEntry>>(emptyList()) }
    var tvChannelsCatalog by remember { mutableStateOf(YouTubeAndLiveTvCatalogEngine.builtInChannels) }
    var statusBanner by remember { mutableStateOf("🤫 Êm lặng chờ gọi \"$wakeName ơi\"") }

    var showSettingsPanel by remember { mutableStateOf(false) }
    var showAiPanel by remember { mutableStateOf(false) }
    var showWirelessPanel by remember { mutableStateOf(false) }
    var showAllAppsPanel by remember { mutableStateOf(false) }
    var showDuyTvHubPanel by remember { mutableStateOf(false) }
    var showYouTubeHubPanel by remember { mutableStateOf(false) }

    var lastAutoLaunchedDisplayId by remember { mutableIntStateOf(-1) }
    var cancelVoice by remember { mutableStateOf<(() -> Unit)?>(null) }
    var continuousStopRef by remember { mutableStateOf<(() -> Unit)?>(null) }
    var isManualVoiceActive by remember { mutableStateOf(false) }
    var hasAudioPerm by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        )
    }
    val audioPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasAudioPerm = granted
        statusBanner = if (granted) {
            "🟢 Đã cấp quyền Micro — đang tự nghe \"$wakeName ơi\"!"
        } else {
            "⚠️ Cần cấp quyền Micro để gọi \"$wakeName ơi\"!"
        }
    }

    LaunchedEffect(Unit) {
        if (!hasAudioPerm) audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        installedApps = withContext(Dispatchers.IO) { InstalledTvAppsCatalog.loadInstalledApps(context) }
        launch {
            tvChannelsCatalog = YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
        }
        // Tự động tìm & kết nối lại Tivi/Box lần trước (nếu bật Tự nối) + quét toàn mạng Wi-Fi (mDNS + SSDP DLNA/DIAL + :8888)
        autoScanningLan = true
        val reconnected = WirelessTvCastEngine.tryAutoReconnectSavedTv(context)
        if (reconnected != null) {
            activeTargetIp = reconnected.ip
            activeTargetName = WirelessTvCastEngine.friendlyTvName(reconnected.ip, reconnected.name)
            sessionLocked = true
            statusBanner = "🟢 Đã tự tìm & giữ kết nối $activeTargetName (${reconnected.ip})!"
        } else {
            withContext(Dispatchers.IO) { WirelessTvCastEngine.discoverWirelessTvs(context) }
        }
        knownTvsStatus = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
        activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
        autoScanningLan = false
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var isActivityResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isActivityResumed = true
                Lifecycle.Event.ON_PAUSE -> isActivityResumed = false
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val startVoiceCommand: () -> Unit = {
        if (!hasAudioPerm) {
            audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        } else {
            val hadLoop = continuousStopRef != null
            isManualVoiceActive = true
            continuousStopRef?.invoke()
            continuousStopRef = null
            cancelVoice?.invoke()
            scope.launch {
                if (hadLoop) delay(180L)
                cancelVoice = VoiceAntiNoiseBridge.startVietnameseVoiceCapture(
                    context = context,
                    scope = scope,
                    onStatus = { s -> statusBanner = s },
                    onPartial = { p -> statusBanner = "👂 Nghe thấy: \"$p\"" },
                    onTranscript = { spoken ->
                        scope.launch {
                            val outcome = VoiceAntiNoiseBridge.executeNaturalCommandDetailed(context, spoken)
                            statusBanner = outcome.uiBanner
                            wakeName = DuyAiBrainEngine.getWakeName(context)
                            if (outcome.spokenReply.isNotBlank()) {
                                VoiceAntiNoiseBridge.speakVietnamese(context, outcome.spokenReply) {
                                    isManualVoiceActive = false
                                }
                            } else {
                                isManualVoiceActive = false
                            }
                        }
                    },
                    onErrorCode = { isManualVoiceActive = false }
                )
            }
        }
    }

    val canAutoListenNow = VoiceAntiNoiseBridge.shouldRunContinuousWakeLoop(
        targetTvIp = activeTargetIp,
        hasExternalHdmiTv = externalTv != null,
        continuousEnabled = continuousWifiVoice
    )

    // Tự động bật vòng nghe giọng nói rảnh tay "<Tên> ơi + lệnh" khi mở app ở Foreground
    DisposableEffect(activeTargetIp, canAutoListenNow, externalTv, isActivityResumed, isManualVoiceActive, hasAudioPerm, wakeName) {
        val stopLoop = if (canAutoListenNow && isActivityResumed && !isManualVoiceActive && hasAudioPerm) {
            VoiceAntiNoiseBridge.startWifiSofaContinuousLoop(
                context = context,
                scope = scope,
                hasExternalHdmiTv = externalTv != null,
                onStatus = { s -> statusBanner = s },
                onCommandExecuted = { msg ->
                    statusBanner = msg
                    wakeName = DuyAiBrainEngine.getWakeName(context)
                }
            )
        } else {
            null
        }
        continuousStopRef = stopLoop
        onDispose {
            stopLoop?.invoke()
            if (continuousStopRef == stopLoop) continuousStopRef = null
        }
    }

    // Cắm nóng HDMI / DeX tự phóng TvBoxDisplayActivity 16:9 lên TV ngoài
    DisposableEffect(isExternalTvWindow) {
        val monitor = UniversalDisplayEngine.DisplayHotPlugMonitor(context) { ext ->
            externalTv = ext
            platform = UniversalDisplayEngine.detectDesktopPlatform(context, ext)
            if (ext != null) {
                mode = DuyBoxMode.TV_BOX
                statusBanner = "🖥️ Đã nối TV ngoài: ${ext.resolutionLabel()} · ${platform.shortBadge}"
                if (!isExternalTvWindow &&
                    UniversalDisplayEngine.isAutoLaunchExternalEnabled(context) &&
                    ext.displayId != lastAutoLaunchedDisplayId
                ) {
                    lastAutoLaunchedDisplayId = ext.displayId
                    UniversalDisplayEngine.launchTvBoxOnExternalDisplay(context, ext)
                }
            } else {
                lastAutoLaunchedDisplayId = -1
            }
        }
        monitor.start()
        onDispose {
            monitor.stop()
            cancelVoice?.invoke()
        }
    }

    // Sharp 0–9 Channel Dialer + Phím Mic / Media trên Remote Bluetooth
    var digitBuffer by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        registerDigitHandler { d -> if (digitBuffer.length < 3) digitBuffer += d.toString() }
        registerVoiceKeyHandler(startVoiceCommand)
        registerMediaActionHandler { mediaCmd ->
            scope.launch {
                val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, mediaCmd)
                statusBanner = msg
            }
        }
    }
    LaunchedEffect(digitBuffer) {
        if (digitBuffer.isNotEmpty()) {
            delay(1400L)
            val num = digitBuffer.toIntOrNull() ?: 0
            digitBuffer = ""
            if (num > 0) {
                DuyBoxHardwareCore.recordTunedChannel(context, num)
                statusBanner = "📺 Nhảy tới kênh số #$num..."
                WirelessTvCastEngine.sendCommandToActiveTv(context, "mở kênh $num")
            }
        }
    }

    val quickPhotoVideoCaster = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val (_, msg) = WirelessTvCastEngine.castLocalFileUriToActiveTv(context, uri)
                statusBanner = msg
            }
        }
    }

    // Đồng hồ + Heartbeat giữ kết nối thông minh mỗi 5s khi app đang mở (tự nối lại khi Tivi vừa bật nguồn)
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") } }
    LaunchedEffect(isActivityResumed) {
        if (!isActivityResumed) return@LaunchedEffect
        var tick = 0
        while (true) {
            clockStr = timeFmt.format(Date())
            telemetry = DuyBoxHardwareCore.readTelemetry(context)
            powerGuard = UniversalThermalPowerGuard.readUniversalPowerGuard(context)
            usbTetherOn = DuyBoxHardwareCore.isUsbTetheringActive()
            activeTargetIp = WirelessTvCastEngine.getActiveTargetIp(context)
            activeTargetName = WirelessTvCastEngine.getActiveTargetName(context)
            wakeName = DuyAiBrainEngine.getWakeName(context)
            val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
            knownTvsStatus = polled
            activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
            if (autoConnectTv && !WirelessTvCastEngine.isSessionLocked() && activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                val savedOnline = polled.firstOrNull { it.ip == activeTargetIp }?.reachable == true || activeTvLive.online
                if (savedOnline) {
                    WirelessTvCastEngine.lockSession()
                    sessionLocked = true
                    statusBanner = "🟢 Đã tự kết nối lại $activeTargetName ($activeTargetIp)!"
                }
            } else {
                sessionLocked = WirelessTvCastEngine.isSessionLocked()
            }
            if (tick % 3 == 0) {
                CecAndTvControlBridge.syncFanPwmToEsp32(context, telemetry.recommendedFanDutyPct)
            }
            tick++
            delay(5000L)
        }
    }

    val runRemoteCmd: (String) -> Unit = { cmd ->
        scope.launch {
            val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, cmd)
            statusBanner = msg
        }
    }

    val runDpadKey: (String) -> Unit = { dpadKey ->
        scope.launch {
            val (_, msg) = WirelessTvCastEngine.sendDpadToActiveTv(context, dpadKey)
            statusBanner = msg
        }
    }

    val launchWatchNow: () -> Unit = {
        if (activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP) {
            val ok = CecAndTvControlBridge.launchDuyTvApp(context)
            statusBanner = if (ok) "📺 Đang mở DuyTV 4K trên máy này..." else "⚠️ Chưa cài DuyTV"
        } else {
            showDuyTvHubPanel = true
            scope.launch {
                val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, "duytv", "DuyTV 4K")
                statusBanner = msg
            }
        }
    }

    val toggleAutoConnectTv: (Boolean) -> Unit = { enabled ->
        autoConnectTv = enabled
        WirelessTvCastEngine.setAutoConnectTvEnabled(context, enabled)
        if (enabled) {
            statusBanner = "🔄 Đã BẬT Tự nối — tự tìm & giữ kết nối Tivi ngay cả sau khi khởi động lại!"
            scope.launch {
                val hit = WirelessTvCastEngine.tryAutoReconnectSavedTv(context)
                if (hit != null) {
                    activeTargetIp = hit.ip
                    activeTargetName = WirelessTvCastEngine.friendlyTvName(hit.ip, hit.name)
                    sessionLocked = true
                    statusBanner = "🟢 Tự nối thành công: $activeTargetName (${hit.ip})!"
                }
            }
        } else {
            statusBanner = "⚪ Đã TẮT Tự nối khi khởi động — vẫn giữ kết nối phiên hiện tại!"
        }
    }

    val dispatchWithTvChoice: (String, suspend (String, String) -> String) -> Unit = { contentTitle, runner ->
        scope.launch {
            WirelessTvCastEngine.awaitReconnectProbeIfBusy()
            var lockedNow = WirelessTvCastEngine.isSessionLocked()
            var curIp = WirelessTvCastEngine.getActiveTargetIp(context)
            var curName = WirelessTvCastEngine.getActiveTargetName(context)
            var reachableNow = curIp == WirelessTvCastEngine.LOCAL_HOST_IP ||
                knownTvsStatus.firstOrNull { it.ip == curIp }?.reachable == true ||
                activeTvLive.online

            if (!lockedNow && autoConnectTv && curIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                val hit = WirelessTvCastEngine.tryAutoReconnectSavedTv(context)
                if (hit != null) {
                    lockedNow = true
                    curIp = hit.ip
                    curName = WirelessTvCastEngine.friendlyTvName(hit.ip, hit.name)
                    activeTargetIp = curIp
                    activeTargetName = curName
                    sessionLocked = true
                    reachableNow = true
                }
            }

            val needAsk = WirelessTvCastEngine.shouldPromptTvPickerOnAction(
                isSessionLocked = lockedNow,
                activeTargetIp = curIp,
                isActiveTargetReachable = reachableNow
            )
            if (needAsk) {
                pendingCastRequest = PendingCastRequest(contentTitle, runner)
            } else {
                statusBanner = runner(curIp, curName)
            }
        }
    }

    val handleTvAppSelection: (InstalledTvAppsCatalog.TvAppEntry) -> Unit = { app ->
        val pkg = app.packageName.lowercase(Locale.ROOT)
        when {
            pkg == "com.duytv.app" -> {
                dispatchWithTvChoice("DuyTV 4K Android TV") { ip, _ ->
                    if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                        val ok = CecAndTvControlBridge.launchDuyTvApp(context)
                        if (ok) "📱 Đang mở DuyTV 4K trên máy này..." else "⚠️ Chưa cài DuyTV"
                    } else {
                        showDuyTvHubPanel = true
                        val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, "duytv", "DuyTV 4K")
                        msg
                    }
                }
            }
            pkg.contains("youtube") || pkg.contains("smarttube") -> {
                dispatchWithTvChoice("Chọn Video YouTube") { ip, _ ->
                    if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                        val ok = InstalledTvAppsCatalog.launchInstalledApp(context, app.packageName)
                        if (ok) "📱 Đang mở YouTube trên máy này..." else "⚠️ Không mở được YouTube"
                    } else {
                        showYouTubeHubPanel = true
                        "▶️ Hãy tìm hoặc chọn video YouTube bên dưới để phát lên $activeTargetName!"
                    }
                }
            }
            pkg.contains("photos") || pkg.contains("gallery") -> {
                dispatchWithTvChoice("Chiếu Ảnh / Video từ máy") { ip, _ ->
                    if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                        InstalledTvAppsCatalog.launchInstalledApp(context, app.packageName)
                        "🖼️ Đang mở ${app.label} trên máy này..."
                    } else {
                        quickPhotoVideoCaster.launch(arrayOf("image/*", "video/*"))
                        "🖼️ Chọn Ảnh hoặc Video để truyền lên $activeTargetName..."
                    }
                }
            }
            else -> {
                dispatchWithTvChoice("Mở ${app.label}") { ip, _ ->
                    if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                        val ok = InstalledTvAppsCatalog.launchInstalledApp(context, app.packageName)
                        if (ok) "📱 Đang mở ${app.label} trên máy này..." else "⚠️ Không mở được ${app.label}"
                    } else {
                        val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, app.packageName, app.label)
                        msg
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF070B14), Color(0xFF0F172A), Color(0xFF090D16))
                )
            )
            .padding(
                top = (10 + overscan.topDp).dp,
                bottom = (10 + overscan.bottomDp).dp,
                start = (14 + overscan.leftDp).dp,
                end = (14 + overscan.rightDp).dp
            )
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ================= TOP BAR SIÊU GỌN CHUẨN GOOGLE TV / APPLE TV =================
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("DUY", color = Color(0xFFE50914), fontSize = 18.sp, fontWeight = FontWeight.Black)
                        Text("BOX", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black)
                    }
                    // Thanh chuyển 2 chế độ rạch ròi: 📺 TV Box | 🎮 Remote
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color(0xFF161F33))
                            .border(1.dp, Color(0x3360A5FA), RoundedCornerShape(999.dp))
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        ModeTabPill(
                            label = "📺 TV Box",
                            selected = mode == DuyBoxMode.TV_BOX,
                            onClick = { mode = DuyBoxMode.TV_BOX }
                        )
                        ModeTabPill(
                            label = "🎮 Remote",
                            selected = mode == DuyBoxMode.REMOTE,
                            onClick = { mode = DuyBoxMode.REMOTE }
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Nút Mic "Lâm ơi" nổi bật gọn gàng
                    val micActive = canAutoListenNow && hasAudioPerm
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (micActive) Color(0x3316A34A) else Color(0xFF1E293B))
                            .border(1.dp, if (micActive) Color(0xFF22C55E) else Color(0xFF475569), RoundedCornerShape(999.dp))
                            .clickable(onClick = startVoiceCommand)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (micActive) "🤫 🎙️ $wakeName" else "🎙️ $wakeName",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    Text(
                        text = clockStr,
                        color = Color(0xFFE2E8F0),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace
                    )
                    // Nút Cài Đặt duy nhất (gom Pin, Quạt, USB Internet, OLED, CEC, Đổi tên AI)
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E293B))
                            .border(1.dp, Color(0x4494A3B8), CircleShape)
                            .clickable { showSettingsPanel = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("⚙️", fontSize = 15.sp)
                    }
                }
            }

    val anyOverlayOpen = showSettingsPanel || showAiPanel || showWirelessPanel ||
        showAllAppsPanel || showDuyTvHubPanel || showYouTubeHubPanel || pendingCastRequest != null
    BackHandler(enabled = anyOverlayOpen) {
        pendingCastRequest = null
        showDuyTvHubPanel = false
        showYouTubeHubPanel = false
        showSettingsPanel = false
        showAiPanel = false
        showWirelessPanel = false
        showAllAppsPanel = false
    }

    // Dòng trạng thái giọng nói / thông báo mảnh, gọn (chỉ cảnh báo đỏ khi thật sự quá nhiệt >=45°C hoặc lỗi nguồn)
            val criticalAlert = if ((powerGuard.isThermalCritical && telemetry.tempC >= 44.5f) ||
                powerGuard.alertMessage?.contains("NGUỒN") == true
            ) {
                powerGuard.alertMessage
            } else {
                null
            }
            Text(
                text = criticalAlert ?: statusBanner,
                color = if (criticalAlert != null) Color(0xFFF87171) else Color(0xFF93C5FD),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp, bottom = 5.dp)
            )

            // ================= THANH LIÊN KẾT & GIỮ KẾT NỐI TIVI (CHỌN 1 LẦN · TỰ NỐI BẬT/TẮT 1 CHẠM!) =================
            val selectTvTarget: (String, String) -> Unit = { ip, friendly ->
                WirelessTvCastEngine.setActiveTarget(context, ip, friendly, lockCurrentSession = true)
                activeTargetIp = ip
                activeTargetName = WirelessTvCastEngine.friendlyTvName(ip, friendly)
                sessionLocked = true
                scope.launch {
                    knownTvsStatus = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                    activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
                }
                statusBanner = if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                    "📱 Đã khóa phiên phát trực tiếp trên máy này"
                } else {
                    "🟢 Đã giữ kết nối ${WirelessTvCastEngine.friendlyTvName(ip, friendly)} ($ip) — bấm mọi kênh/phim truyền ngay không hỏi lại!"
                }
            }

            LinkedTvSelectorStrip(
                activeTargetIp = activeTargetIp,
                knownTvs = knownTvsStatus,
                autoConnectTv = autoConnectTv,
                sessionLocked = sessionLocked,
                autoScanningLan = autoScanningLan,
                nextPowerToggleOn = nextPowerToggleOn,
                showPowerBtn = mode == DuyBoxMode.REMOTE,
                onSelectTarget = selectTvTarget,
                onToggleAutoConnect = { toggleAutoConnectTv(!autoConnectTv) },
                onDisconnectSession = {
                    WirelessTvCastEngine.disconnectSession()
                    sessionLocked = false
                    statusBanner = "🔌 Đã ngắt giữ kết nối — lần bấm nội dung tiếp theo sẽ cho chọn lại Tivi!"
                },
                onScanMore = { showWirelessPanel = true },
                onTogglePower = {
                    val turnOn = nextPowerToggleOn
                    nextPowerToggleOn = !turnOn
                    scope.launch { statusBanner = CecAndTvControlBridge.powerTv(context, turnOn) }
                }
            )

            Spacer(Modifier.height(8.dp))

            val activeWifiTvInfo = knownTvsStatus.firstOrNull { it.ip == activeTargetIp }
            val isActiveTargetReachable = activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP ||
                activeWifiTvInfo?.reachable == true ||
                activeTvLive.online

            val nationalShelf = remember(tvChannelsCatalog) {
                tvChannelsCatalog.filter {
                    it.group.contains("VTV", true) || it.group.contains("HTV", true) || it.group.contains("THVL", true)
                }.map { ch ->
                    val isHtv = ch.title.contains("HTV", true) || ch.title.contains("THVL", true)
                    QuickChannelCard(
                        id = ch.id,
                        badge = if (isHtv) "🟢 TRỰC TIẾP" else "🔴 VTV HD",
                        title = ch.title,
                        subtitle = ch.group,
                        gradientStart = if (ch.title.contains("VTV3", true)) Color(0xFF1D4ED8) else if (isHtv) Color(0xFF047857) else Color(0xFFB91C1C),
                        gradientEnd = if (ch.title.contains("VTV3", true)) Color(0xFF172554) else if (isHtv) Color(0xFF022C22) else Color(0xFF450A0A),
                        command = ch.command
                    )
                }
            }

            val sctvAndRegionalShelf = remember(tvChannelsCatalog) {
                tvChannelsCatalog.filter {
                    it.group.contains("SCTV", true) || it.group.contains("Tỉnh", true)
                }.map { ch ->
                    val isSctv = ch.group.contains("SCTV", true)
                    QuickChannelCard(
                        id = "reg_${ch.id}",
                        badge = if (isSctv) "🎬 SCTV HD" else "📡 ĐỊA PHƯƠNG",
                        title = ch.title,
                        subtitle = ch.group,
                        gradientStart = if (isSctv) Color(0xFF7E22CE) else Color(0xFF0369A1),
                        gradientEnd = if (isSctv) Color(0xFF2E1065) else Color(0xFF0C4A6E),
                        command = ch.command
                    )
                }
            }

            // ================= NỘI DUNG CHÍNH THEO CHẾ ĐỘ =================
            if (mode == DuyBoxMode.TV_BOX) {
                TvBoxLauncherContent(
                    activeTargetIp = activeTargetIp,
                    activeTargetName = activeTargetName,
                    isTargetReachable = isActiveTargetReachable,
                    activeTvLive = activeTvLive,
                    wakeName = wakeName,
                    installedApps = installedApps,
                    nationalChannels = nationalShelf,
                    sctvRegionalChannels = sctvAndRegionalShelf,
                    totalChannelCount = tvChannelsCatalog.size,
                    onOpenTargetSelector = { showWirelessPanel = true },
                    onOpenDuyTvHub = {
                        dispatchWithTvChoice("DuyTV 4K Android TV") { ip, _ ->
                            if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                                val ok = CecAndTvControlBridge.launchDuyTvApp(context)
                                if (ok) "📱 Đang mở DuyTV 4K trên máy này..." else "⚠️ Chưa cài DuyTV"
                            } else {
                                showDuyTvHubPanel = true
                                val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, "duytv", "DuyTV 4K")
                                msg
                            }
                        }
                    },
                    onOpenYouTubePicker = {
                        dispatchWithTvChoice("Chọn Video YouTube") { ip, _ ->
                            if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                                InstalledTvAppsCatalog.launchInstalledApp(context, "com.google.android.youtube")
                                "📱 Đang mở YouTube trên máy này..."
                            } else {
                                showYouTubeHubPanel = true
                                "▶️ Tìm hoặc chọn video YouTube bất kỳ để phát lên $activeTargetName!"
                            }
                        }
                    },
                    onOpenCast = { showWirelessPanel = true },
                    onLaunchApp = handleTvAppSelection,
                    onOpenAllApps = { showAllAppsPanel = true },
                    onSelectChannel = { card ->
                        dispatchWithTvChoice(card.title) { _, _ ->
                            if (card.youtubeUrl != null) {
                                val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                                    context, card.youtubeUrl, card.title, usePhoneProxy = false
                                )
                                msg
                            } else if (card.command != null) {
                                val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, card.command)
                                msg
                            } else {
                                "⚠️ Nội dung trống"
                            }
                        }
                    }
                )
            } else {
                SmartTvRemoteContent(
                    wakeName = wakeName,
                    isMuted = isMuted,
                    onCommand = runRemoteCmd,
                    onDpad = runDpadKey,
                    onToggleMute = {
                        isMuted = !isMuted
                        runRemoteCmd(if (isMuted) "tắt tiếng" else "bật tiếng")
                    },
                    onOpenTv = launchWatchNow,
                    onOpenYouTube = { showYouTubeHubPanel = true },
                    onVoice = startVoiceCommand
                )
            }
        }

        // Sharp 0–9 Channel Dialer OSD
        if (digitBuffer.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .background(Color(0xEE000000), RoundedCornerShape(14.dp))
                    .border(2.dp, Color(0xFF00E676), RoundedCornerShape(14.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "KÊNH #$digitBuffer",
                    color = Color(0xFF00E676),
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Black,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        // Hộp Thoại Chọn Tivi 1 Lần Duy Nhất Khi Chưa Nối (chọn xong giữ kết nối suốt phiên đến khi tắt app!)
        val activePending = pendingCastRequest
        if (activePending != null) {
            AskWhichTvBeforeCastOverlay(
                contentTitle = activePending.title,
                knownTvs = knownTvsStatus,
                currentActiveIp = activeTargetIp,
                autoConnectDefault = autoConnectTv,
                isScanning = autoScanningLan,
                onRescan = {
                    if (!autoScanningLan) {
                        autoScanningLan = true
                        scope.launch {
                            withContext(Dispatchers.IO) { WirelessTvCastEngine.discoverWirelessTvs(context) }
                            knownTvsStatus = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                            autoScanningLan = false
                        }
                    }
                },
                onPickTarget = { chosenIp, chosenName, enableAutoConnectFuture ->
                    pendingCastRequest = null
                    autoConnectTv = enableAutoConnectFuture
                    WirelessTvCastEngine.setAutoConnectTvEnabled(context, enableAutoConnectFuture)
                    WirelessTvCastEngine.setActiveTarget(context, chosenIp, chosenName, lockCurrentSession = true)
                    activeTargetIp = chosenIp
                    activeTargetName = WirelessTvCastEngine.friendlyTvName(chosenIp, chosenName)
                    sessionLocked = true
                    scope.launch {
                        statusBanner = activePending.action(chosenIp, activeTargetName)
                        knownTvsStatus = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                        activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
                    }
                },
                onOpenSmartViewMirror = {
                    pendingCastRequest = null
                    statusBanner = WirelessTvCastEngine.openSystemWirelessCastOrSmartView(context)
                },
                onClose = { pendingCastRequest = null }
            )
        }

        // Kho Ứng Dụng Đầy Đủ (App Drawer — mở thẳng trên Tivi đang nối, KHÔNG mở nhầm trên điện thoại!)
        if (showAllAppsPanel) {
            AllAppsDrawerOverlay(
                apps = installedApps,
                activeTargetName = activeTargetName,
                isLocalTarget = activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP,
                onLaunchApp = { app ->
                    showAllAppsPanel = false
                    handleTvAppSelection(app)
                },
                onClose = { showAllAppsPanel = false }
            )
        }

        // Trung Tâm DuyTV Android TV Thực Thụ (Toàn Bộ 40+ Kênh VTV/SCTV/HTV/THVL/Đài Tỉnh + Rạp Phim + D-Pad Điều Khiển Tivi!)
        if (showDuyTvHubPanel) {
            DuyTvAndroidTvHubOverlay(
                targetTvName = activeTargetName,
                channels = tvChannelsCatalog,
                onPickChannel = { ch ->
                    scope.launch {
                        val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, ch.command)
                        statusBanner = msg
                    }
                },
                onCommand = runRemoteCmd,
                onDpad = runDpadKey,
                onOpenTvHome = {
                    scope.launch {
                        val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, "duytv", "DuyTV 4K")
                        statusBanner = msg
                    }
                },
                onClose = { showDuyTvHubPanel = false }
            )
        }

        // Trung Tâm Chọn & Tìm Kiếm Video YouTube Thực Tế (Tìm bất kỳ video/nhạc/thời sự/karaoke nào phát thẳng 4K lên Tivi!)
        if (showYouTubeHubPanel) {
            YouTubeTvHubOverlay(
                targetTvName = activeTargetName,
                onPlayVideo = { video ->
                    scope.launch {
                        statusBanner = "▶️ Đang phát \"${video.title}\" lên $activeTargetName..."
                        val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                            context = context,
                            mediaUrl = video.watchUrl,
                            title = video.title,
                            usePhoneProxy = false
                        )
                        statusBanner = msg
                    }
                },
                onOpenNativeYouTubeOnTv = {
                    scope.launch {
                        val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, "youtube", "YouTube TV")
                        statusBanner = msg
                    }
                },
                onDpad = runDpadKey,
                onFeedback = { msg -> statusBanner = msg },
                onClose = { showYouTubeHubPanel = false }
            )
        }

        // Cài Đặt TV Box Toàn Diện (gom toàn bộ Pin/Quạt/USB/OLED/CEC/AI + Tự nối TV)
        if (showSettingsPanel) {
            DuyBoxSettingsOverlay(
                telemetryBadge = "${telemetry.summaryBadge()} · ${platform.shortBadge}",
                autoConnectTvOn = autoConnectTv,
                continuousVoiceOn = continuousWifiVoice,
                usbTetherOn = usbTetherOn,
                usbTetherBusy = usbTetherBusy,
                hasExternalTv = externalTv != null,
                initialOverscan = overscan,
                initialWakeName = wakeName,
                onToggleAutoConnectTv = toggleAutoConnectTv,
                onToggleContinuousVoice = { enabled ->
                    continuousWifiVoice = enabled
                    VoiceAntiNoiseBridge.setContinuousWifiVoiceEnabled(context, enabled)
                    statusBanner = if (enabled) "🤫 Đã BẬT chế độ êm lặng chờ \"$wakeName ơi\" (0 tiếng típ)!" else "⏸️ Đã TẮT chờ đánh thức ngầm"
                },
                onToggleUsbTether = {
                    if (!usbTetherBusy) {
                        usbTetherBusy = true
                        val targetEnable = !usbTetherOn
                        scope.launch {
                            val (_, msg) = DuyBoxHardwareCore.setUsbTetheringEnabled(
                                enable = targetEnable,
                                keepAutoShareOnPlug = true
                            )
                            statusBanner = msg
                            delay(1800L)
                            usbTetherOn = DuyBoxHardwareCore.isUsbTetheringActive()
                            usbTetherBusy = false
                        }
                    }
                },
                onLaunchTvOrVfd = {
                    showSettingsPanel = false
                    val ext = externalTv
                    if (ext != null && !isExternalTvWindow) {
                        UniversalDisplayEngine.launchTvBoxOnExternalDisplay(context, ext)
                    }
                    onLaunchCoverVfd()
                },
                onOpenAiMemory = {
                    showSettingsPanel = false
                    showAiPanel = true
                },
                onSaveWakeName = { saved ->
                    wakeName = saved
                    statusBanner = "✅ Đã đổi tên trợ lý thành \"$saved ơi\"!"
                },
                onSaveOverscan = { overscan = DuyBoxHardwareCore.saveOverscan(context, it) },
                onClose = { showSettingsPanel = false }
            )
        }

        // DuyAI Family Memory & Command Panel
        if (showAiPanel) {
            DuyAiMemoryOverlay(
                currentWakeName = wakeName,
                onWakeNameChanged = { saved -> wakeName = saved },
                onDispatchResult = { msg ->
                    statusBanner = msg
                    wakeName = DuyAiBrainEngine.getWakeName(context)
                },
                onClose = { showAiPanel = false }
            )
        }

        // Chiếu 4K / Quét TV Wi-Fi / DLNA / Bàn Phím
        if (showWirelessPanel) {
            WirelessTvCompanionOverlay(
                currentTargetIp = activeTargetIp,
                currentTargetName = activeTargetName,
                continuousVoiceEnabled = continuousWifiVoice,
                onToggleContinuousVoice = { enabled ->
                    continuousWifiVoice = enabled
                    VoiceAntiNoiseBridge.setContinuousWifiVoiceEnabled(context, enabled)
                    statusBanner = if (enabled) "🟢 Đã bật Tự Nghe \"$wakeName ơi\"" else "⏸️ Đã tắt Tự Nghe liên tục"
                },
                onTriggerVoiceNow = startVoiceCommand,
                onSelectTarget = { ip, name, dlnaUrl ->
                    WirelessTvCastEngine.setActiveTarget(context, ip, name, dlnaUrl, lockCurrentSession = true)
                    activeTargetIp = ip
                    activeTargetName = WirelessTvCastEngine.friendlyTvName(ip, name)
                    sessionLocked = true
                    statusBanner = "📡 Đã giữ kết nối $activeTargetName ($ip) — truyền thẳng không hỏi lại!"
                },
                onFeedback = { msg -> statusBanner = msg },
                onClose = { showWirelessPanel = false }
            )
        }
    }
}

@Composable
private fun LinkedTvSelectorStrip(
    activeTargetIp: String,
    knownTvs: List<WirelessTvCastEngine.LinkedTvQuickStatus>,
    autoConnectTv: Boolean,
    sessionLocked: Boolean,
    autoScanningLan: Boolean,
    nextPowerToggleOn: Boolean,
    showPowerBtn: Boolean,
    onSelectTarget: (String, String) -> Unit,
    onToggleAutoConnect: () -> Unit,
    onDisconnectSession: () -> Unit,
    onScanMore: () -> Unit,
    onTogglePower: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Nút Bật / Tắt Auto Kết Nối Tivi 1 chạm ngay đầu thanh điều khiển!
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(if (autoConnectTv) Color(0xFF0E7490) else Color(0xFF1E293B))
                .border(1.dp, if (autoConnectTv) Color(0xFF38BDF8) else Color(0x5564748B), RoundedCornerShape(999.dp))
                .clickable(onClick = onToggleAutoConnect)
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Text(
                text = when {
                    autoScanningLan -> "🔄 Đang tự tìm TV..."
                    autoConnectTv -> "🔄 Tự nối: BẬT"
                    else -> "⚪ Tự nối: TẮT"
                },
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
        }
        knownTvs.forEach { tv ->
            val selected = sessionLocked && activeTargetIp == tv.ip
            val savedTarget = !sessionLocked && activeTargetIp == tv.ip
            val dot = if (tv.reachable) "🟢" else "⚪"
            val stateWord = when {
                selected && tv.reachable -> "· Đang giữ nối"
                selected && !tv.reachable -> "· Chờ thức"
                savedTarget -> "· Đã lưu"
                else -> ""
            }
            val label = "${if (selected) "✓ " else ""}$dot ${tv.friendlyName} $stateWord".trim()
            val bg = when {
                selected && tv.reachable -> Color(0xFF15803D)
                selected && !tv.reachable -> Color(0xFFB45309)
                else -> Color(0xFF172033)
            }
            val border = when {
                selected && tv.reachable -> Color(0xFF4ADE80)
                selected && !tv.reachable -> Color(0xFFFBBF24)
                tv.reachable -> Color(0x6638BDF8)
                else -> Color(0x3364748B)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(bg)
                    .border(if (selected) 1.5.dp else 1.dp, border, RoundedCornerShape(999.dp))
                    .clickable { onSelectTarget(tv.ip, tv.friendlyName) }
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        if (sessionLocked && activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
            TargetChip("✕ Ngắt", false, onDisconnectSession)
        }
        val localSel = sessionLocked && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP
        TargetChip(
            label = if (localSel) "✓ 📱 Máy này" else "📱 Máy này",
            selected = localSel,
            onClick = { onSelectTarget(WirelessTvCastEngine.LOCAL_HOST_IP, "Máy này") }
        )
        TargetChip("🔍 Đổi / Quét TV", false, onScanMore)
        if (showPowerBtn) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (nextPowerToggleOn) Color(0xFF15803D) else Color(0xFFB91C1C))
                    .clickable(onClick = onTogglePower)
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(if (nextPowerToggleOn) "⚡ Bật TV" else "⚡ Tắt TV", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// ==================== CHẾ ĐỘ 1: GIAO DIỆN TV BOX THỰC THỤ (GOOGLE TV / SHIELD / APPLE TV) ====================

@Composable
private fun TvBoxLauncherContent(
    activeTargetIp: String,
    activeTargetName: String,
    isTargetReachable: Boolean,
    activeTvLive: CecAndTvControlBridge.DuyTvLiveStatus,
    wakeName: String,
    installedApps: List<InstalledTvAppsCatalog.TvAppEntry>,
    nationalChannels: List<QuickChannelCard>,
    sctvRegionalChannels: List<QuickChannelCard>,
    totalChannelCount: Int,
    onOpenTargetSelector: () -> Unit,
    onOpenDuyTvHub: () -> Unit,
    onOpenYouTubePicker: () -> Unit,
    onOpenCast: () -> Unit,
    onLaunchApp: (InstalledTvAppsCatalog.TvAppEntry) -> Unit,
    onOpenAllApps: () -> Unit,
    onSelectChannel: (QuickChannelCard) -> Unit
) {
    val isLocal = activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP
    val heroTitle = activeTvLive.title.ifBlank { "DuyTV 4K · Rạp Phim & Truyền Hình Android TV" }
    val heroSub = when {
        isLocal -> "Đang phát trực tiếp trên màn hình máy này (hoặc cáp HDMI)"
        activeTvLive.playing && activeTvLive.episode.isNotBlank() ->
            "${activeTvLive.episode} · Đang phát trên $activeTargetName"
        isTargetReachable ->
            "Bấm DuyTV, YouTube, chọn kênh bên dưới hoặc gọi \"$wakeName ơi\" sẽ mở thẳng trên $activeTargetName"
        else ->
            "$activeTargetName ($activeTargetIp) đang tắt/chờ — bấm kênh hoặc mở DuyTV để đánh thức Tivi"
    }
    val linkBadgeText = when {
        isLocal -> "📱 ĐANG XEM TRỰC TIẾP TRÊN MÁY NÀY"
        isTargetReachable -> "🟢 ĐANG ĐIỀU KHIỂN: ${activeTargetName.uppercase(Locale.ROOT)} ($activeTargetIp)"
        else -> "⚪ ĐANG CHỌN: ${activeTargetName.uppercase(Locale.ROOT)} ($activeTargetIp) · CHỜ ĐÁNH THỨC"
    }
    val linkBadgeBg = when {
        isLocal -> Color(0x330EA5E9)
        isTargetReachable -> Color(0x3316A34A)
        else -> Color(0x33D97706)
    }
    val linkBadgeBorder = when {
        isLocal -> Color(0xFF38BDF8)
        isTargetReachable -> Color(0xFF4ADE80)
        else -> Color(0xFFFBBF24)
    }
    val watchBtnLabel = if (isLocal) "📺 MỞ DUYTV MÁY NÀY" else "📺 MỞ DUYTV TRÊN ${activeTargetName.uppercase(Locale.ROOT)}"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. HERO BANNER CHUẨN ANDROID TV / GOOGLE TV
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1E1B4B), Color(0xFF172554), Color(0xFF0F172A))
                    )
                )
                .border(1.dp, Color(0x4460A5FA), RoundedCornerShape(18.dp))
                .padding(horizontal = 15.dp, vertical = 12.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(linkBadgeBg)
                            .border(1.dp, linkBadgeBorder, RoundedCornerShape(999.dp))
                            .clickable(onClick = onOpenTargetSelector)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = linkBadgeText,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1
                        )
                    }
                    if (activeTvLive.playing) {
                        Text(
                            text = "● ĐANG PHÁT",
                            color = Color(0xFF4ADE80),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Black
                        )
                    }
                }

                Text(
                    text = heroTitle,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = heroSub,
                    color = Color(0xFFCBD5E1),
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                ) {
                    HeroPillButton(
                        label = watchBtnLabel,
                        bgColor = Color(0xFFE50914),
                        onClick = onOpenDuyTvHub
                    )
                    HeroPillButton(
                        label = "▶️ Chọn Video YouTube",
                        bgColor = Color(0xFFB91C1C),
                        borderColor = Color(0x88FCA5A5),
                        onClick = onOpenYouTubePicker
                    )
                    HeroPillButton(
                        label = "🎬 Chiếu Link / Ảnh",
                        bgColor = Color(0xFF1E293B),
                        borderColor = Color(0x6638BDF8),
                        onClick = onOpenCast
                    )
                }
            }
        }

        // 2. HÀNG ỨNG DỤNG MỞ TRỰC TIẾP LÊN TIVI (KHÔNG MỞ NHẦM TRÊN ĐIỆN THOẠI)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isLocal) "ỨNG DỤNG TRÊN MÁY" else "ỨNG DỤNG MỞ TRÊN ${activeTargetName.uppercase(Locale.ROOT)}",
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp
                )
                Text(
                    text = "Xem tất cả (${installedApps.size}) →",
                    color = Color(0xFF38BDF8),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable(onClick = onOpenAllApps)
                )
            }
            val appsRowState = rememberLazyListState()
            LaunchedEffect(installedApps.size) {
                if (installedApps.isNotEmpty()) appsRowState.scrollToItem(0)
            }
            LazyRow(
                state = appsRowState,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(installedApps.take(10), key = { it.packageName }) { app ->
                    AppDockTile(app = app, onClick = { onLaunchApp(app) })
                }
                if (installedApps.isNotEmpty()) {
                    item(key = "all_apps_more") {
                        val inter = remember { MutableInteractionSource() }
                        val foc by inter.collectIsFocusedAsState()
                        Column(
                            modifier = Modifier
                                .size(width = 86.dp, height = 92.dp)
                                .scale(if (foc) 1.07f else 1f)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (foc) Color(0xFF0284C7) else Color(0xFF151E30))
                                .border(if (foc) 2.5.dp else 1.dp, if (foc) Color.White else Color(0x3394A3B8), RoundedCornerShape(16.dp))
                                .clickable(interactionSource = inter, indication = null, onClick = onOpenAllApps)
                                .padding(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text("⊞", color = Color.White, fontSize = 26.sp)
                            Spacer(Modifier.height(4.dp))
                            Text("Tất cả App", color = Color(0xFFE2E8F0), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                }
            }
        }

        // 3. KỆ ANDROID TV 1: VTV QUỐC GIA · HTV · THVL (1 CHẠM PHÁT TRÊN TIVI!)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("TRUYỀN HÌNH VTV · HTV · THVL", color = Color(0xFFCBD5E1), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.8.sp)
                Text(
                    text = "Tất cả $totalChannelCount kênh & Phim →",
                    color = Color(0xFF4ADE80),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable(onClick = onOpenDuyTvHub)
                )
            }
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(nationalChannels, key = { it.id }) { card ->
                    ChannelPosterTile(card = card, onClick = { onSelectChannel(card) })
                }
            }
        }

        // 4. KỆ ANDROID TV 2: TRUYỀN HÌNH CÁP SCTV · PHIM 4K · BÓNG ĐÁ & ĐÀI TỈNH
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("SCTV CÁP · RẠP PHIM 4K · BÓNG ĐÁ & ĐỊA PHƯƠNG", color = Color(0xFFCBD5E1), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.8.sp)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                item(key = "cinema_4k") {
                    ChannelPosterTile(
                        card = QuickChannelCard("movies", "🎬 RẠP PHIM 4K", "Kho Phim 4K", "Phim chiếu rạp mới", Color(0xFFB45309), Color(0xFF451A03), command = "mở phim"),
                        onClick = {
                            onSelectChannel(QuickChannelCard("movies", "🎬 RẠP PHIM 4K", "Kho Phim 4K", "Phim chiếu rạp mới", Color(0xFFB45309), Color(0xFF451A03), command = "mở phim"))
                        }
                    )
                }
                item(key = "football_live") {
                    ChannelPosterTile(
                        card = QuickChannelCard("sport", "⚽ TRỰC TIẾP", "Bóng Đá", "Các trận cầu nóng", Color(0xFF15803D), Color(0xFF052E16), command = "mở bóng đá"),
                        onClick = {
                            onSelectChannel(QuickChannelCard("sport", "⚽ TRỰC TIẾP", "Bóng Đá", "Các trận cầu nóng", Color(0xFF15803D), Color(0xFF052E16), command = "mở bóng đá"))
                        }
                    )
                }
                items(sctvRegionalChannels, key = { it.id }) { card ->
                    ChannelPosterTile(card = card, onClick = { onSelectChannel(card) })
                }
            }
        }
    }
}

@Composable
private fun AppDockTile(app: InstalledTvAppsCatalog.TvAppEntry, onClick: () -> Unit) {
    val inter = remember { MutableInteractionSource() }
    val foc by inter.collectIsFocusedAsState()
    Column(
        modifier = Modifier
            .size(width = 86.dp, height = 92.dp)
            .scale(if (foc) 1.08f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .background(if (foc) Color(0xFF1E3A5F) else Color(0xFF151E30))
            .border(if (foc) 2.5.dp else 1.dp, if (foc) Color.White else Color(0x3364748B), RoundedCornerShape(16.dp))
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (app.icon != null) {
            Image(
                bitmap = app.icon,
                contentDescription = app.label,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(11.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(Color(0xFF334155)),
                contentAlignment = Alignment.Center
            ) {
                Text(app.label.take(1).uppercase(), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = app.label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun ChannelPosterTile(card: QuickChannelCard, onClick: () -> Unit) {
    val inter = remember { MutableInteractionSource() }
    val foc by inter.collectIsFocusedAsState()
    Column(
        modifier = Modifier
            .size(width = 148.dp, height = 88.dp)
            .scale(if (foc) 1.06f else 1f)
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(card.gradientStart, card.gradientEnd)))
            .border(if (foc) 2.5.dp else 1.dp, if (foc) Color.White else Color(0x33FFFFFF), RoundedCornerShape(14.dp))
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(11.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Text(card.badge, color = Color(0xFFE2E8F0), fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Column {
            Text(card.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Black, maxLines = 1)
            Text(card.subtitle, color = Color(0xCCFFFFFF), fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ==================== CHẾ ĐỘ 2: ĐIỀU KHIỂN TỪ XA THỰC THỤ (APPLE TV / SHIELD REMOTE) ====================

@Composable
private fun SmartTvRemoteContent(
    wakeName: String,
    isMuted: Boolean,
    onCommand: (String) -> Unit,
    onDpad: (String) -> Unit,
    onToggleMute: () -> Unit,
    onOpenTv: () -> Unit,
    onOpenYouTube: () -> Unit,
    onVoice: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // 1. BÀN ĐIỀU KHIỂN TRUNG TÂM: VOL ROCKER | D-PAD DI CHUYỂN CON TRỎ ANDROID TV THỰC THỤ | CH ROCKER
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Cột trái: Âm lượng (VOL + / MUTE / VOL -)
            RemoteRockerColumn(
                topLabel = "🔊 +",
                midLabel = if (isMuted) "🔈" else "🔇",
                botLabel = "🔉 -",
                caption = "TIẾNG",
                onTop = { onCommand("tăng âm lượng") },
                onMid = onToggleMute,
                onBot = { onCommand("giảm âm lượng") }
            )

            // Trung tâm: Vòng D-Pad Tròn Di Chuyển Con Trỏ Lên/Xuống/Trái/Phải/OK Chuẩn Android TV!
            Box(
                modifier = Modifier
                    .size(210.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(listOf(Color(0xFF243047), Color(0xFF131B2E)))
                    )
                    .border(2.dp, Color(0x5538BDF8), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                DPadDirButton("▲", Modifier.align(Alignment.TopCenter).padding(top = 8.dp)) {
                    onDpad("UP")
                }
                DPadDirButton("▼", Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
                    onDpad("DOWN")
                }
                DPadDirButton("◄", Modifier.align(Alignment.CenterStart).padding(start = 8.dp)) {
                    onDpad("LEFT")
                }
                DPadDirButton("►", Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) {
                    onDpad("RIGHT")
                }
                Box(
                    modifier = Modifier
                        .size(82.dp)
                        .clip(CircleShape)
                        .background(Brush.verticalGradient(listOf(Color(0xFF0284C7), Color(0xFF1D4ED8))))
                        .border(2.dp, Color(0xAA93C5FD), CircleShape)
                        .clickable { onDpad("CENTER") },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("OK", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black)
                        Text("CHỌN", color = Color(0xFFDBEAFE), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Cột phải: Chuyển Kênh (CH + / DuyTV / CH -)
            RemoteRockerColumn(
                topLabel = "CH ▲",
                midLabel = "📺 TV",
                botLabel = "CH ▼",
                caption = "KÊNH",
                onTop = { onCommand("kênh tiếp") },
                onMid = onOpenTv,
                onBot = { onCommand("kênh trước") }
            )
        }

        // 2. THANH TUA PHIM & TẠM DỪNG NHANH
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SmallBtn("⏪ Lùi 15s") { onCommand("tua lùi 15 giây") }
            SmallBtn("⏯ Phát / Dừng") { onCommand("tạm dừng") }
            SmallBtn("⏩ Tới 15s") { onCommand("tua tới 15 giây") }
            SmallBtn("▶️ YouTube") { onOpenYouTube() }
        }

        // 3. HÀNG 4 NÚT NGÓN CÁI LỚN DƯỚI CÙNG (QUAY LẠI | TRANG CHỦ | MIC "LÂM ƠI" | DUYTV)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RemoteBottomBtn("↩ Quay lại", Color(0xFF1E293B), Modifier.weight(1f)) { onDpad("BACK") }
            RemoteBottomBtn("🏠 Home TV", Color(0xFF1E293B), Modifier.weight(1f)) { onDpad("HOME") }
            RemoteBottomBtn("🎙️ $wakeName ơi", Color(0xFF16A34A), Modifier.weight(1.25f), onVoice)
            RemoteBottomBtn("📺 DuyTV", Color(0xFFE50914), Modifier.weight(1f), onOpenTv)
        }
    }
}

@Composable
private fun RemoteRockerColumn(
    topLabel: String,
    midLabel: String,
    botLabel: String,
    caption: String,
    onTop: () -> Unit,
    onMid: () -> Unit,
    onBot: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(
            modifier = Modifier
                .width(74.dp)
                .height(198.dp)
                .clip(RoundedCornerShape(37.dp))
                .background(Color(0xFF151E30))
                .border(1.5.dp, Color(0x4464748B), RoundedCornerShape(37.dp)),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).clickable(onClick = onTop),
                contentAlignment = Alignment.Center
            ) {
                Text(topLabel, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .background(Color(0xFF1E293B))
                    .clickable(onClick = onMid),
                contentAlignment = Alignment.Center
            ) {
                Text(midLabel, color = Color(0xFF93C5FD), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).clickable(onClick = onBot),
                contentAlignment = Alignment.Center
            ) {
                Text(botLabel, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
            }
        }
        Text(caption, color = Color(0xFF64748B), fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DPadDirButton(symbol: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .size(54.dp)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = Color(0xFFE2E8F0), fontSize = 22.sp, fontWeight = FontWeight.Black)
    }
}

@Composable
private fun RemoteBottomBtn(label: String, bg: Color, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier
            .height(52.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun TargetChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) Color(0xFF16A34A) else Color(0xFF1E293B))
            .border(1.dp, if (selected) Color(0xFF86EFAC) else Color(0x4464748B), RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun ModeTabPill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) Color(0xFF0284C7) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFF94A3B8),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun HeroPillButton(
    label: String,
    bgColor: Color,
    borderColor: Color = Color(0x44FFFFFF),
    onClick: () -> Unit
) {
    val inter = remember { MutableInteractionSource() }
    val foc by inter.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .scale(if (foc) 1.05f else 1f)
            .clip(RoundedCornerShape(999.dp))
            .background(bgColor)
            .border(if (foc) 2.5.dp else 1.dp, if (foc) Color.White else borderColor, RoundedCornerShape(999.dp))
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 9.dp)
    ) {
        Text(label, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black, maxLines = 1)
    }
}

// ==================== OVERLAYS: KHO ỨNG DỤNG · CHIẾU 4K · CÀI ĐẶT · DUYAI ====================

@Composable
private fun AskWhichTvBeforeCastOverlay(
    contentTitle: String,
    knownTvs: List<WirelessTvCastEngine.LinkedTvQuickStatus>,
    currentActiveIp: String,
    autoConnectDefault: Boolean,
    isScanning: Boolean,
    onRescan: () -> Unit,
    onPickTarget: (ip: String, name: String, enableAutoConnect: Boolean) -> Unit,
    onOpenSmartViewMirror: () -> Unit,
    onClose: () -> Unit
) {
    var autoConnectFuture by remember { mutableStateOf(autoConnectDefault) }
    val sortedTvs = remember(knownTvs) {
        knownTvs.sortedByDescending { it.reachable }
    }
    val onlineCount = sortedTvs.count { it.reachable }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xDC030712)).padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 620.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(18.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "📺 Truyền \"$contentTitle\" vào Tivi nào?",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isScanning) "🔄 Đang tự động dò Tivi cùng mạng Wi-Fi..."
                        else "Tìm thấy $onlineCount Tivi đang bật trên cùng mạng Wi-Fi",
                        color = Color(0xFF7DD3FC),
                        fontSize = 11.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallBtn(if (isScanning) "🔄..." else "🔄 Dò lại", onRescan)
                    SmallBtn("✕", onClose)
                }
            }

            // Danh sách các Tivi cùng mạng Wi-Fi (Online xếp lên đầu)
            sortedTvs.forEach { tv ->
                val isCur = tv.ip == currentActiveIp
                val bg = if (tv.reachable) Color(0xFF132A46) else Color(0xFF1A2234)
                val border = when {
                    tv.reachable && isCur -> Color(0xFF4ADE80)
                    tv.reachable -> Color(0xFF38BDF8)
                    else -> Color(0x4464748B)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(bg)
                        .border(if (tv.reachable) 1.5.dp else 1.dp, border, RoundedCornerShape(14.dp))
                        .clickable { onPickTarget(tv.ip, tv.friendlyName, autoConnectFuture) }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "${if (tv.reachable) "🟢" else "⚪"} ${tv.friendlyName} (${tv.ip})",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black
                        )
                        Text(
                            text = when {
                                tv.reachable && tv.playing && tv.nowPlayingTitle.isNotBlank() ->
                                    "Đang phát: ${tv.nowPlayingTitle} · Bấm để chuyển sang nội dung này"
                                tv.reachable && tv.duyTvOnline ->
                                    "Sẵn sàng truyền 4K/8K siêu tốc (DuyTV Direct + Cast)"
                                tv.reachable ->
                                    "Sẵn sàng trên Wi-Fi (Google Cast / Zero-App DLNA)"
                                else ->
                                    "Tivi đang tắt hoặc chế độ chờ — bấm để thử đánh thức & truyền"
                            },
                            color = if (tv.reachable) Color(0xFFBAE6FD) else Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = if (tv.reachable) "TRUYỀN →" else "THỬ →",
                        color = if (tv.reachable) Color(0xFF4ADE80) else Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black
                    )
                }
            }

            // Tùy chọn Xem ngay trên điện thoại này
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF1E293B))
                    .border(1.dp, Color(0x6694A3B8), RoundedCornerShape(14.dp))
                    .clickable {
                        onPickTarget(WirelessTvCastEngine.LOCAL_HOST_IP, "Máy này", autoConnectFuture)
                    }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("📱 Xem trực tiếp trên điện thoại này", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Text("Phát ngay trên màn hình Z Flip5 hoặc cáp HDMI", color = Color(0xFFCBD5E1), fontSize = 11.sp)
                }
                Text("MỞ NGAY →", color = Color(0xFF38BDF8), fontSize = 12.sp, fontWeight = FontWeight.Black)
            }

            // Tùy chọn Phản chiếu cả màn hình (Smart View / Miracast P2P không cần chung Wi-Fi)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF172033))
                    .border(1.dp, Color(0x4464748B), RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenSmartViewMirror)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text("🪞 Phản chiếu cả màn hình (Smart View / Miracast / DeX)", color = Color(0xFFE2E8F0), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text("Truyền toàn bộ khung hình điện thoại qua Wi-Fi Direct P2P", color = Color(0xFF94A3B8), fontSize = 10.sp)
                }
                Text("MỞ →", color = Color(0xFF93C5FD), fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }

            // Công tắc Tự động tìm & giữ kết nối cho các lần khởi động sau (trong phiên hiện tại LUÔN giữ nối 100%)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF111827))
                    .clickable { autoConnectFuture = !autoConnectFuture }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(if (autoConnectFuture) "☑️" else "⬜", fontSize = 15.sp)
                Text(
                    text = "Tự động tìm & kết nối lại Tivi này khi khởi động lại app/máy (trong phiên này chọn 1 lần là giữ suốt)",
                    color = Color(0xFFCBD5E1),
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun AllAppsDrawerOverlay(
    apps: List<InstalledTvAppsCatalog.TvAppEntry>,
    activeTargetName: String,
    isLocalTarget: Boolean,
    onLaunchApp: (InstalledTvAppsCatalog.TvAppEntry) -> Unit,
    onClose: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xE0050810)).padding(18.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 720.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.dp, Color(0xFF38BDF8), RoundedCornerShape(18.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (isLocalTarget) "⊞ ỨNG DỤNG TRÊN MÁY (${apps.size})"
                    else "⊞ MỞ ỨNG DỤNG LÊN ${activeTargetName.uppercase(Locale.ROOT)} (${apps.size})",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black
                )
                SmallBtn("✕ ĐÓNG", onClose)
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 90.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(apps, key = { it.packageName }) { app ->
                    AppDockTile(app = app, onClick = { onLaunchApp(app) })
                }
            }
        }
    }
}

@Composable
private fun DuyTvAndroidTvHubOverlay(
    targetTvName: String,
    channels: List<YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem>,
    onPickChannel: (YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem) -> Unit,
    onCommand: (String) -> Unit,
    onDpad: (String) -> Unit,
    onOpenTvHome: () -> Unit,
    onClose: () -> Unit
) {
    val groups = remember(channels) {
        listOf("Tất cả") + channels.map { it.group }.distinct()
    }
    var selectedGroup by remember { mutableStateOf("Tất cả") }
    var filterQuery by remember { mutableStateOf("") }
    val filtered = remember(channels, selectedGroup, filterQuery) {
        channels.filter { ch ->
            (selectedGroup == "Tất cả" || ch.group == selectedGroup) &&
                (filterQuery.isBlank() || ch.title.contains(filterQuery.trim(), ignoreCase = true))
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xEA030712)).padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFFE50914), RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "📺 DUYTV ANDROID TV → ${targetTvName.uppercase(Locale.ROOT)}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1
                    )
                    Text(
                        text = "Đã mở DuyTV trên $targetTvName · Bấm kênh bên dưới hoặc dùng phím ▲▼◄► OK để chọn trên Tivi",
                        color = Color(0xFF93C5FD),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SmallBtn("✕ ĐÓNG", onClose)
            }

            // Hàng chuyển nhanh Trang chủ DuyTV / Rạp Phim 4K / Bóng đá trên Tivi
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                SmallBtn("🏠 Trang chủ DuyTV", onOpenTvHome)
                SmallBtn("🎬 Mở Rạp Phim 4K") { onCommand("mở phim") }
                SmallBtn("⚽ Mở Bóng Đá") { onCommand("mở bóng đá") }
                groups.forEach { grp ->
                    TargetChip(
                        label = grp,
                        selected = selectedGroup == grp,
                        onClick = { selectedGroup = grp }
                    )
                }
            }

            OutlinedTextField(
                value = filterQuery,
                onValueChange = { filterQuery = it },
                label = { Text("Tìm nhanh kênh (vd: VTV3, SCTV14, THVL1, Hà Nội...)") },
                singleLine = true,
                colors = darkTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )

            // Lưới kênh Android TV thực tế (40+ kênh Việt Nam)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 132.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(filtered, key = { it.id }) { ch ->
                    val isSctv = ch.group.contains("SCTV", true)
                    val isVtv = ch.group.contains("VTV", true)
                    Column(
                        modifier = Modifier
                            .height(62.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                Brush.linearGradient(
                                    when {
                                        isVtv -> listOf(Color(0xFF991B1B), Color(0xFF1E293B))
                                        isSctv -> listOf(Color(0xFF6B21A8), Color(0xFF1E293B))
                                        else -> listOf(Color(0xFF065F46), Color(0xFF1E293B))
                                    }
                                )
                            )
                            .border(1.dp, Color(0x4493C5FD), RoundedCornerShape(12.dp))
                            .clickable { onPickChannel(ch) }
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(ch.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${ch.group} · Phát ngay →", color = Color(0xFFBAE6FD), fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }

            // Cụm D-Pad Mini Neo Dưới Đáy Để Di Chuyển Con Trỏ Ngay Trên Màn Hình Tivi!
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF161F33))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SmallBtn("↩ Back") { onDpad("BACK") }
                SmallBtn("◄") { onDpad("LEFT") }
                SmallBtn("▲") { onDpad("UP") }
                SmallBtn("OK") { onDpad("CENTER") }
                SmallBtn("▼") { onDpad("DOWN") }
                SmallBtn("►") { onDpad("RIGHT") }
            }
        }
    }
}

@Composable
private fun YouTubeTvHubOverlay(
    targetTvName: String,
    onPlayVideo: (YouTubeAndLiveTvCatalogEngine.YouTubeVideoItem) -> Unit,
    onOpenNativeYouTubeOnTv: () -> Unit,
    onDpad: (String) -> Unit,
    onFeedback: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var selectedTopicId by remember { mutableStateOf(YouTubeAndLiveTvCatalogEngine.youtubeTopics.first().id) }
    var searchInput by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var videos by remember { mutableStateOf<List<YouTubeAndLiveTvCatalogEngine.YouTubeVideoItem>>(emptyList()) }
    var currentHeading by remember { mutableStateOf(YouTubeAndLiveTvCatalogEngine.youtubeTopics.first().label) }

    val runSearch: (String, String) -> Unit = { query, heading ->
        loading = true
        currentHeading = heading
        scope.launch {
            videos = YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(query)
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        val first = YouTubeAndLiveTvCatalogEngine.youtubeTopics.first()
        videos = YouTubeAndLiveTvCatalogEngine.searchYouTubeVideos(first.query)
        loading = false
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xEA030712)).padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFFEF4444), RoundedCornerShape(18.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "▶️ CHỌN & TÌM VIDEO YOUTUBE → ${targetTvName.uppercase(Locale.ROOT)}",
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1
                    )
                    Text(
                        text = "Tìm bất kỳ bài hát, thời sự, bóng đá, karaoke nào để phát 4K lên $targetTvName",
                        color = Color(0xFFFCA5A5),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallBtn("📺 Mở App YT trên TV", onOpenNativeYouTubeOnTv)
                    SmallBtn("✕ ĐÓNG", onClose)
                }
            }

            // Ô tìm kiếm tự do + nút Tìm & Tìm bằng Giọng Nói
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchInput,
                    onValueChange = { searchInput = it },
                    label = { Text("Nhập tên video, ca sĩ, bài hát, thời sự, phim...") },
                    singleLine = true,
                    colors = darkTextFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                SmallBtn("🔍 Tìm") {
                    val q = searchInput.trim()
                    if (q.isNotEmpty()) {
                        selectedTopicId = ""
                        runSearch(q, "🔍 Kết quả: \"$q\"")
                    }
                }
                SmallBtn("🎙️") {
                    VoiceAntiNoiseBridge.startVietnameseVoiceCapture(
                        context = context,
                        scope = scope,
                        onStatus = onFeedback,
                        onPartial = { p -> searchInput = p },
                        onTranscript = { spoken ->
                            val q = DuyAiBrainEngine.stripWakeWord(spoken, DuyAiBrainEngine.getWakeName(context)).trim()
                            if (q.isNotEmpty()) {
                                searchInput = q
                                selectedTopicId = ""
                                runSearch(q, "🎙️ Tìm giọng nói: \"$q\"")
                            }
                        }
                    )
                }
            }

            // Hàng chủ đề tiếng Việt thực tế 1 chạm
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                YouTubeAndLiveTvCatalogEngine.youtubeTopics.forEach { topic ->
                    TargetChip(
                        label = topic.label,
                        selected = selectedTopicId == topic.id,
                        onClick = {
                            selectedTopicId = topic.id
                            runSearch(topic.query, topic.label)
                        }
                    )
                }
            }

            Text(
                text = if (loading) "⏳ Đang tải danh sách video YouTube mới nhất..."
                else "$currentHeading (${videos.size} video — bấm chọn để phát ngay lên $targetTvName):",
                color = Color(0xFF93C5FD),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )

            // Danh sách video YouTube thật để chọn phát tùy ý!
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (!loading && videos.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF1E293B))
                            .clickable {
                                val q = searchInput.trim().ifBlank { "tin tức giải trí hôm nay" }
                                scope.launch {
                                    val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, "tìm trên youtube $q")
                                    onFeedback(msg)
                                }
                            }
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("🔍 Bấm để tìm trực tiếp trên ứng dụng YouTube của $targetTvName →", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                videos.forEach { vid ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF172033))
                            .border(1.dp, Color(0x44EF4444), RoundedCornerShape(12.dp))
                            .clickable { onPlayVideo(vid) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                text = vid.title,
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = buildString {
                                    append(vid.channelTitle)
                                    if (vid.viewCountBadge.isNotBlank()) append(" · ${vid.viewCountBadge}")
                                    append(" · ⏱ ${vid.durationBadge}")
                                },
                                color = Color(0xFF94A3B8),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0xFFDC2626))
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Text("▶ PHÁT", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
                        }
                    }
                }
            }

            // Thanh điều khiển nhanh khi YouTube đang phát trên Tivi
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF161F33))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                SmallBtn("↩ Back TV") { onDpad("BACK") }
                SmallBtn("⏯ Tạm dừng/Phát") { onDpad("PLAY_PAUSE") }
                SmallBtn("🏠 Home TV") { onDpad("HOME") }
            }
        }
    }
}

@Composable
private fun WirelessTvCompanionOverlay(
    currentTargetIp: String,
    currentTargetName: String,
    continuousVoiceEnabled: Boolean,
    onToggleContinuousVoice: (Boolean) -> Unit,
    onTriggerVoiceNow: () -> Unit,
    onSelectTarget: (String, String, String?) -> Unit,
    onFeedback: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scanning by remember { mutableStateOf(true) }
    var devices by remember { mutableStateOf<List<WirelessTvCastEngine.WirelessTvDevice>>(emptyList()) }
    var beamText by remember { mutableStateOf("") }
    val phoneIp = remember { ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) }
    val isWifiTarget = currentTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP
    var liveNotice by remember {
        mutableStateOf(
            if (isWifiTarget) "🟢 Đang kết nối $currentTargetName · Proxy :${ZeroAppTvCasterEngine.PROXY_PORT}"
            else "Đang quét SHIELD / SHARP / DLNA Smart TV trên Wi-Fi..."
        )
    }

    val mediaPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val (_, msg) = WirelessTvCastEngine.castLocalFileUriToActiveTv(context, uri)
                liveNotice = msg
                onFeedback(msg)
            }
        }
    }

    LaunchedEffect(Unit) {
        ZeroAppTvCasterEngine.ensureServerRunning(context)
        devices = WirelessTvCastEngine.discoverWirelessTvs(context)
        scanning = false
        liveNotice = "Tìm thấy ${devices.size} thiết bị TV trên Wi-Fi."
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xD8000000)).padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 720.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFF06B6D4), RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("📡 CHIẾU 4K KHÔNG DÂY & CHỌN TV", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
                SmallBtn("✕ ĐÓNG", onClose)
            }
            Text("Đang chọn: $currentTargetName ($currentTargetIp) · $liveNotice", color = Color(0xFF67E8F9), fontSize = 11.sp)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                SmallBtn(if (scanning) "🔄 Đang quét..." else "🔍 Quét TV Wi-Fi") {
                    if (!scanning) {
                        scanning = true
                        scope.launch {
                            devices = WirelessTvCastEngine.discoverWirelessTvs(context)
                            scanning = false
                            liveNotice = "Tìm thấy ${devices.size} thiết bị TV."
                        }
                    }
                }
                SmallBtn("🖼️ Chiếu Ảnh/Video") { mediaPicker.launch(arrayOf("image/*", "video/*")) }
                SmallBtn("📺 Smart View / Cast") {
                    val msg = WirelessTvCastEngine.openSystemWirelessCastOrSmartView(context)
                    liveNotice = msg; onFeedback(msg)
                }
                SmallBtn("🧪 Smart View Labs (Chromecast)") {
                    val msg = WirelessTvCastEngine.openSamsungSmartViewLabs(context)
                    liveNotice = msg; onFeedback(msg)
                }
                SmallBtn("🎙️ Nói lệnh") { onTriggerVoiceNow() }
                SmallBtn(if (continuousVoiceEnabled) "🟢 Tự Nghe: BẬT" else "⚪ Tự Nghe: TẮT") {
                    onToggleContinuousVoice(!continuousVoiceEnabled)
                }
            }

            if (phoneIp != null) {
                Text("🌐 TV không cài app: mở trình duyệt TV vào http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/tv", color = Color(0xFF93C5FD), fontSize = 11.sp)
            }

            devices.forEach { dev ->
                val selected = dev.ip == currentTargetIp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (selected) Color(0xFF0E7490) else Color(0xFF1E293B))
                        .border(if (selected) 2.dp else 1.dp, if (selected) Color.White else Color(0x4438BDF8), RoundedCornerShape(12.dp))
                        .clickable {
                            onSelectTarget(dev.ip, dev.name, dev.dlnaControlUrl)
                            liveNotice = "✅ Đã chọn ${dev.name} (${dev.ip})"
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "${if (selected) "✓ " else ""}${dev.name} (${dev.ip})",
                            color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = buildString {
                                append(dev.protocolBadge())
                                if (dev.nowPlayingTitle.isNotBlank()) append(" · ▶ ${dev.nowPlayingTitle}")
                            },
                            color = Color(0xFFCBD5E1), fontSize = 11.sp, maxLines = 1
                        )
                    }
                    Text(if (selected) "ĐANG CHỌN" else "CHỌN →", color = Color(0xFF67E8F9), fontSize = 11.sp, fontWeight = FontWeight.Black)
                }
            }

            OutlinedTextField(
                value = beamText,
                onValueChange = { beamText = it },
                label = { Text("Dán link YouTube 4K/8K, phim .m3u8/.mp4 hoặc tên phim / thông báo...") },
                colors = darkTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                SmallBtn("🎬 Chiếu Link / YT") {
                    val txt = beamText.trim()
                    if (txt.isEmpty()) return@SmallBtn
                    beamText = ""
                    scope.launch {
                        val (_, msg) = if (txt.startsWith("http://", true) || txt.startsWith("https://", true)) {
                            WirelessTvCastEngine.castVideoUrlToActiveTv(context, txt, "Chiếu từ DuyBox", usePhoneProxy = !WirelessTvCastEngine.isYouTubeUrl(txt))
                        } else {
                            WirelessTvCastEngine.sendCommandToActiveTv(context, txt)
                        }
                        liveNotice = msg; onFeedback(msg)
                    }
                }
                SmallBtn("📋 Dán Clipboard") {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                    if (clip.isEmpty()) {
                        Toast.makeText(context, "Clipboard đang trống", Toast.LENGTH_SHORT).show()
                    } else {
                        beamText = clip
                        scope.launch {
                            val (_, msg) = if (clip.startsWith("http://", true) || clip.startsWith("https://", true)) {
                                WirelessTvCastEngine.castVideoUrlToActiveTv(context, clip, "Link từ Clipboard")
                            } else {
                                WirelessTvCastEngine.sendCommandToActiveTv(context, clip)
                            }
                            liveNotice = msg; onFeedback(msg)
                        }
                    }
                }
                SmallBtn("📢 Gửi Thông Báo") {
                    val txt = beamText.trim()
                    if (txt.isEmpty()) return@SmallBtn
                    beamText = ""
                    scope.launch {
                        val (_, msg) = WirelessTvCastEngine.sendFamilyBroadcastToActiveTv(context, txt)
                        liveNotice = msg; onFeedback(msg)
                    }
                }
            }
        }
    }
}

@Composable
private fun DuyBoxSettingsOverlay(
    telemetryBadge: String,
    autoConnectTvOn: Boolean,
    continuousVoiceOn: Boolean,
    usbTetherOn: Boolean,
    usbTetherBusy: Boolean,
    hasExternalTv: Boolean,
    initialOverscan: DuyBoxHardwareCore.OverscanInsets,
    initialWakeName: String,
    onToggleAutoConnectTv: (Boolean) -> Unit,
    onToggleContinuousVoice: (Boolean) -> Unit,
    onToggleUsbTether: () -> Unit,
    onLaunchTvOrVfd: () -> Unit,
    onOpenAiMemory: () -> Unit,
    onSaveWakeName: (String) -> Unit,
    onSaveOverscan: (DuyBoxHardwareCore.OverscanInsets) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wakeNameInput by remember { mutableStateOf(initialWakeName) }
    var esp32Ip by remember { mutableStateOf(CecAndTvControlBridge.getEsp32Ip(context)) }
    var sharpIp by remember { mutableStateOf(CecAndTvControlBridge.getSharpTvIp(context)) }
    var wolMac by remember { mutableStateOf(CecAndTvControlBridge.getWolMac(context)) }
    var curOverscan by remember { mutableStateOf(initialOverscan) }
    var fanAuto by remember { mutableStateOf(DuyBoxHardwareCore.isFanAuto(context)) }
    var fanManual by remember { mutableIntStateOf(DuyBoxHardwareCore.getManualFanDuty(context)) }
    var autoLaunchTv by remember { mutableStateOf(UniversalDisplayEngine.isAutoLaunchExternalEnabled(context)) }
    var passthroughAudio by remember { mutableStateOf(VoiceAntiNoiseBridge.isPassthroughAudioEnabled(context)) }
    val powerReport = remember { UniversalThermalPowerGuard.readUniversalPowerGuard(context) }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xD8000000)).padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("⚙️ CÀI ĐẶT HỆ THỐNG DUYBOX ULTRA", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
                SmallBtn("✕ ĐÓNG", onClose)
            }

            // Thông số phần cứng gom gọn trong Cài đặt
            Text("⚡ Phần cứng: $telemetryBadge", color = Color(0xFF4ADE80), fontSize = 11.sp, fontFamily = FontFamily.Monospace)

            // Các công tắc nhanh (Tự nối TV · Tự nghe giọng nói · USB Internet · OLED Trackpad · Ghi nhớ AI)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                SmallBtn(if (autoConnectTvOn) "🔄 Tự Nối Tivi: BẬT" else "⚪ Tự Nối Tivi: TẮT") {
                    onToggleAutoConnectTv(!autoConnectTvOn)
                }
                SmallBtn(if (continuousVoiceOn) "🤫 Êm Lặng Chờ \"$initialWakeName ơi\": BẬT" else "⚪ Chờ Đánh Thức: TẮT") {
                    onToggleContinuousVoice(!continuousVoiceOn)
                }
                SmallBtn(if (usbTetherBusy) "⏳ USB Internet..." else if (usbTetherOn) "🌐 USB Internet: BẬT" else "🔌 USB Internet: TẮT") {
                    onToggleUsbTether()
                }
                SmallBtn(if (hasExternalTv) "🖥️ Phóng TV 16:9" else "🖥️ OLED Trackpad") { onLaunchTvOrVfd() }
                SmallBtn("🧠 Ghi Nhớ DuyAI") { onOpenAiMemory() }
            }

            OutlinedTextField(
                value = wakeNameInput,
                onValueChange = { wakeNameInput = it },
                label = { Text("Tên Gọi Trợ Lý (vd: Lâm, Minh, Jarvis — gọi \"<Tên> ơi + lệnh\")") },
                colors = darkTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallBtn("💾 Lưu Tên AI") {
                    val saved = DuyAiBrainEngine.setWakeName(context, wakeNameInput)
                    wakeNameInput = saved
                    onSaveWakeName(saved)
                }
                SmallBtn("🔔 Tìm Remote") { CecAndTvControlBridge.playRemoteLocatorChime() }
            }

            Text("📐 Overscan TV: Trên=${curOverscan.topDp} · Dưới=${curOverscan.bottomDp} · Trái=${curOverscan.leftDp} · Phải=${curOverscan.rightDp}dp", color = Color(0xFFCBD5E1), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallBtn("+4dp Viền") {
                    curOverscan = DuyBoxHardwareCore.OverscanInsets(
                        curOverscan.topDp + 4, curOverscan.bottomDp + 4, curOverscan.leftDp + 4, curOverscan.rightDp + 4
                    ).clamped()
                    onSaveOverscan(curOverscan)
                }
                SmallBtn("-4dp Viền") {
                    curOverscan = DuyBoxHardwareCore.OverscanInsets(
                        curOverscan.topDp - 4, curOverscan.bottomDp - 4, curOverscan.leftDp - 4, curOverscan.rightDp - 4
                    ).clamped()
                    onSaveOverscan(curOverscan)
                }
                SmallBtn("Đặt 0dp") {
                    curOverscan = DuyBoxHardwareCore.OverscanInsets()
                    onSaveOverscan(curOverscan)
                }
            }

            Text("🌀 Quạt Tản Nhiệt 5V PWM (ESP32): ${if (fanAuto) "Tự động theo °C" else "Thủ công $fanManual%"}", color = Color(0xFFCBD5E1), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallBtn(if (fanAuto) "✓ Tự Động" else "Bật Tự Động") {
                    fanAuto = true; DuyBoxHardwareCore.setFanAuto(context, true)
                }
                listOf(30, 60, 100).forEach { pct ->
                    SmallBtn("$pct%") {
                        fanAuto = false; fanManual = pct
                        DuyBoxHardwareCore.setFanAuto(context, false)
                        DuyBoxHardwareCore.setManualFanDuty(context, pct)
                        scope.launch { CecAndTvControlBridge.syncFanPwmToEsp32(context, pct) }
                    }
                }
            }

            OutlinedTextField(value = esp32Ip, onValueChange = { esp32Ip = it }, label = { Text("IP Mạch ESP32 HDMI-CEC (vd: 192.168.1.240)") }, colors = darkTextFieldColors(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = sharpIp, onValueChange = { sharpIp = it }, label = { Text("IP Tivi Sharp IP Control (192.168.1.170)") }, colors = darkTextFieldColors(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = wolMac, onValueChange = { wolMac = it }, label = { Text("MAC Wake-on-LAN Smart TV") }, colors = darkTextFieldColors(), modifier = Modifier.fillMaxWidth())

            Text("🔋 Bảo vệ pin (${powerReport.brandLabel}): ${powerReport.bypassAdvice}", color = Color(0xFF93C5FD), fontSize = 11.sp)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                SmallBtn(if (autoLaunchTv) "✓ Tự Phóng TV Khi Cắm HDMI" else "Tự Phóng TV: TẮT") {
                    autoLaunchTv = !autoLaunchTv
                    UniversalDisplayEngine.setAutoLaunchExternalEnabled(context, autoLaunchTv)
                }
                SmallBtn(if (passthroughAudio) "✓ Passthrough: Pause Khi Nói" else "AudioFocus Duck Khi Nói") {
                    passthroughAudio = !passthroughAudio
                    VoiceAntiNoiseBridge.setPassthroughAudioEnabled(context, passthroughAudio)
                }
            }

            SmallBtn("💾 LƯU TẤT CẢ CÀI ĐẶT") {
                val saved = DuyAiBrainEngine.setWakeName(context, wakeNameInput)
                onSaveWakeName(saved)
                CecAndTvControlBridge.setEsp32Ip(context, esp32Ip)
                CecAndTvControlBridge.setSharpTvIp(context, sharpIp)
                CecAndTvControlBridge.setWolMac(context, wolMac)
                onClose()
            }
        }
    }
}

@Composable
private fun DuyAiMemoryOverlay(
    currentWakeName: String,
    onWakeNameChanged: (String) -> Unit,
    onDispatchResult: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var inputCmd by remember { mutableStateOf("") }
    var memories by remember { mutableStateOf(DuyAiBrainEngine.loadMemories(context)) }
    var activeName by remember { mutableStateOf(currentWakeName) }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xD8000000)).padding(18.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFFA855F7), RoundedCornerShape(16.dp))
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("🧠 DUYAI \"${activeName.uppercase(Locale.ROOT)} ƠI\" — TRỢ LÝ & GHI NHỚ", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
                SmallBtn("✕ ĐÓNG", onClose)
            }
            OutlinedTextField(
                value = inputCmd,
                onValueChange = { inputCmd = it },
                label = { Text("Gọi: \"$activeName ơi\" / \"$activeName ơi mở VTV3\" / \"đổi tên thành Minh\"") },
                colors = darkTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallBtn("🚀 THỰC THI LỆNH") {
                    val txt = inputCmd.trim()
                    if (txt.isEmpty()) return@SmallBtn
                    inputCmd = ""
                    scope.launch {
                        val reply = VoiceAntiNoiseBridge.executeNaturalCommand(context, txt)
                        memories = DuyAiBrainEngine.loadMemories(context)
                        val updated = DuyAiBrainEngine.getWakeName(context)
                        if (updated != activeName) {
                            activeName = updated
                            onWakeNameChanged(updated)
                        }
                        onDispatchResult(reply)
                    }
                }
                SmallBtn("🗑️ Xóa ghi nhớ") {
                    DuyAiBrainEngine.clearMemories(context)
                    memories = emptyList()
                }
            }
            Text("📌 Ghi nhớ gia đình (${memories.size}):", color = Color(0xFFC084FC), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            memories.take(6).forEach { m ->
                Text("• [${m.createdAt}] ${m.text}", color = Color(0xFFE2E8F0), fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun darkTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    cursorColor = Color(0xFF38BDF8),
    focusedBorderColor = Color(0xFF38BDF8),
    unfocusedBorderColor = Color(0xFF475569),
    focusedLabelColor = Color(0xFF7DD3FC),
    unfocusedLabelColor = Color(0xFF94A3B8)
)

@Composable
private fun SmallBtn(text: String, onClick: () -> Unit) {
    val inter = remember { MutableInteractionSource() }
    val foc by inter.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (foc) Color(0xFF0284C7) else Color(0xFF1E293B))
            .border(if (foc) 2.dp else 1.dp, if (foc) Color.White else Color(0x5538BDF8), RoundedCornerShape(10.dp))
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
