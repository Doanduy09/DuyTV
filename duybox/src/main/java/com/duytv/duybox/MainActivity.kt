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
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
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
import com.duytv.duybox.engine.AtvRemoteV2Client
import com.duytv.duybox.engine.BluetoothRemoteEngine
import com.duytv.duybox.engine.CecAndTvControlBridge
import com.duytv.duybox.engine.DuyAiBrainEngine
import com.duytv.duybox.engine.DuyBoxHardwareCore
import com.duytv.duybox.engine.DuyBoxTvPresentationEngine
import com.duytv.duybox.engine.DuyTvLiveSyncEngine
import com.duytv.duybox.engine.InstalledTvAppsCatalog
import com.duytv.duybox.engine.MultiTvSplitWindowsGrid
import com.duytv.duybox.engine.PerTvWorkspaceDockBar
import com.duytv.duybox.engine.PerTvWorkspaceEngine
import com.duytv.duybox.engine.PhoneGeminiBridgeEngine
import com.duytv.duybox.engine.TvBoxProjectionAndRemoteOverlay
import com.duytv.duybox.engine.UniversalDisplayEngine
import com.duytv.duybox.engine.UniversalThermalPowerGuard
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import com.duytv.duybox.engine.WirelessTvCastEngine
import com.duytv.duybox.engine.YouTubeAndLiveTvCatalogEngine
import com.duytv.duybox.engine.ZeroAppTvCasterEngine
import com.duytv.duybox.engine.tvRemoteFocusRing
import com.duytv.duybox.ui.AtvPinPairingOverlay
import com.duytv.duybox.ui.ContinueWatchingAndLiveFootballSection
import com.duytv.duybox.ui.DualSleepWakeTimerOverlay
import com.duytv.duybox.ui.GeminiSharedSuggestionsOverlay
import com.duytv.duybox.ui.GoogleTvNativeMoviesTab
import com.duytv.duybox.ui.HomeMoviesPreviewShelf
import com.duytv.duybox.ui.PhoneGeminiCoPilotOverlay
import com.duytv.duybox.ui.PowerAndExitOverlay
import com.duytv.duybox.ui.UsbShareAssistOverlay
import com.duytv.duybox.ui.VoiceAssistantLiveOverlay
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

    companion object {
        const val ACTION_HANDOFF_STREAM = "com.duytv.duybox.ACTION_HANDOFF_STREAM"
        const val EXTRA_HANDOFF_URL = "extra_stream_url"
        const val EXTRA_HANDOFF_TITLE = "extra_stream_title"
    }

    private var onDigitKey: ((Int) -> Unit)? = null
    private var onVoiceKey: (() -> Unit)? = null
    private var onMediaActionKey: ((String) -> Unit)? = null
    private var onRemoteIntentKey: ((BluetoothRemoteEngine.RemoteKeyIntent) -> Unit)? = null
    private var requestedOpenTabState = mutableIntStateOf(-1)
    private var requestedOpenTabTick = mutableIntStateOf(0)
    private var handoffUrlState = mutableStateOf("")
    private var handoffTitleState = mutableStateOf("")
    private var remoteMatrixToastBanner = mutableStateOf("")
    private val activityBgScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val curDisplay = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        UniversalDisplayEngine.enableMax120HzRefreshRate(window, curDisplay)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        ZeroAppTvCasterEngine.ensureServerRunning(this)
        BluetoothRemoteEngine.ensureInputMonitor(this)
        BluetoothRemoteEngine.ensureMatrixLoaded(this)
        BluetoothRemoteEngine.tryAutoEnableAccessibilityKeyFilter(this)
        VoiceAntiNoiseBridge.warmUpTts(this)
        if (VoiceAntiNoiseBridge.isContinuousWifiVoiceEnabled(this)) {
            // Bật app lên là tự kích hoạt chạy cùng app & trực 24/24 chờ gọi "Lâm ơi" kể cả khi tắt màn hình!
            VoiceAntiNoiseBridge.setStandby24x7Armed(this, true)
        }
        if (WirelessTvCastEngine.isAutoConnectTvEnabled(this) &&
            WirelessTvCastEngine.getActiveTargetIp(this) != WirelessTvCastEngine.LOCAL_HOST_IP
        ) {
            WirelessTvCastEngine.lockSession()
        }
        DuyBoxCastSessionService.syncWithActiveSession(this)
        VoiceAntiNoiseBridge.onRequestExitApp = {
            runOnUiThread { closeDuyBoxAppCleanly() }
        }
        consumeOpenTabIntent(intent)
        hideSystemBars()

        setContent {
            DuyBoxUltraHome(
                isExternalTvWindow = false,
                requestedTabIndex = requestedOpenTabState.intValue,
                requestedTabTick = requestedOpenTabTick.intValue,
                incomingHandoffUrl = handoffUrlState.value,
                incomingHandoffTitle = handoffTitleState.value,
                externalMatrixBanner = remoteMatrixToastBanner.value,
                onConsumeHandoff = {
                    handoffUrlState.value = ""
                    handoffTitleState.value = ""
                },
                registerDigitHandler = { handler -> onDigitKey = handler },
                registerVoiceKeyHandler = { handler -> onVoiceKey = handler },
                registerMediaActionHandler = { handler -> onMediaActionKey = handler },
                registerRemoteIntentHandler = { handler -> onRemoteIntentKey = handler },
                onLaunchCoverVfd = {
                    startActivity(Intent(this, CoverVfdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                },
                onExitApp = { closeDuyBoxAppCleanly() }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeOpenTabIntent(intent)
    }

    private fun consumeOpenTabIntent(incoming: Intent?) {
        val idx = incoming?.getIntExtra("open_tab", -1) ?: -1
        if (idx in 0..4) {
            requestedOpenTabState.intValue = idx
            requestedOpenTabTick.intValue++
        }
        if (incoming?.action == ACTION_HANDOFF_STREAM) {
            val url = incoming.getStringExtra(EXTRA_HANDOFF_URL).orEmpty().trim()
            if (url.startsWith("http://", true) || url.startsWith("https://", true)) {
                handoffTitleState.value = incoming.getStringExtra(EXTRA_HANDOFF_TITLE).orEmpty().ifBlank { "Phát tiếp từ DuyTV" }
                handoffUrlState.value = url
            }
        }
    }

    override fun onDestroy() {
        DuyBoxTvPresentationEngine.dismissPresentation()
        VoiceAntiNoiseBridge.onRequestExitApp = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val curDisplay = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) display else @Suppress("DEPRECATION") windowManager.defaultDisplay
        UniversalDisplayEngine.enableMax120HzRefreshRate(window, curDisplay)
    }

    private fun closeDuyBoxAppCleanly() {
        try {
            VoiceAntiNoiseBridge.onRequestExitApp = null
            VoiceAntiNoiseBridge.setStandby24x7Armed(this, false)
            VoiceAntiNoiseBridge.stopGlobalContinuousVoiceLoop()
            DuyBoxCastSessionService.stop(this)
            finishAndRemoveTask()
        } catch (_: Exception) {
            finish()
        }
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val isEditingText = currentFocus is android.widget.EditText
        if (isEditingText &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN &&
            event.keyCode != KeyEvent.KEYCODE_CHANNEL_UP &&
            event.keyCode != KeyEvent.KEYCODE_CHANNEL_DOWN
        ) {
            return super.dispatchKeyEvent(event)
        }
        val primaryIp = WirelessTvCastEngine.getActiveTargetIp(this)
        val (learnedBanner, resolvedTvIp) = BluetoothRemoteEngine.interceptLearnOrResolveTargetTv(
            context = this,
            event = event,
            fallbackPrimaryTvIp = primaryIp
        )
        if (learnedBanner != null) {
            if (learnedBanner.isNotBlank()) {
                remoteMatrixToastBanner.value = learnedBanner
                Toast.makeText(this, learnedBanner, Toast.LENGTH_SHORT).show()
            }
            return true
        }

        val interceptVol = (WirelessTvCastEngine.isWifiSessionActive(this) ||
            BluetoothRemoteEngine.lockedRoomsFlow.value.isNotEmpty() ||
            DuyBoxTvPresentationEngine.isPresentationMountedFlow.value) &&
            !VoiceAntiNoiseBridge.isTtsCurrentlyActive()
        val translated = BluetoothRemoteEngine.translateKeyEvent(
            event = event,
            interceptVolumeKeys = interceptVol
        )
        if (translated != null) {
            if (translated is BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand && translated.command.isBlank()) {
                return true
            }
            val dev = event.device
            if (dev != null && BluetoothRemoteEngine.isExternalRemoteOrController(dev)) {
                val desc = dev.descriptor?.trim().orEmpty()
                val vpKey = "%04x:%04x".format(dev.vendorId, dev.productId)
                val devName = dev.name?.trim().orEmpty().ifBlank { "BT Remote" }
                if (com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.readConfig(applicationContext).role ==
                    com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.MeshRole.SATELLITE_NODE
                ) {
                    com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.dispatchBtKeyViaMeshAsync(
                        context = applicationContext,
                        keyCode = event.keyCode,
                        descriptor = desc,
                        vpKey = vpKey,
                        remoteName = devName
                    )
                    return true
                }
                com.duytv.duybox.engine.DuyBoxPhoneMeshEngine.noteLocalMasterKeyDispatched(
                    descriptor = desc.ifBlank { vpKey },
                    keyCode = event.keyCode
                )
            }
            val routeDirectlyToTvOs = resolvedTvIp != WirelessTvCastEngine.LOCAL_HOST_IP && (
                resolvedTvIp != primaryIp ||
                    DuyBoxTvPresentationEngine.oledBlackoutRemoteModeFlow.value ||
                    DuyBoxTvPresentationEngine.isTvShowingProjectedDashboard(resolvedTvIp)
                )
            if (routeDirectlyToTvOs) {
                val roomName = BluetoothRemoteEngine.lockedRoomsFlow.value
                    .firstOrNull { it.tvIp == resolvedTvIp }?.tvName
                    ?: WirelessTvCastEngine.friendlyTvName(resolvedTvIp, resolvedTvIp)
                val isWakeKey = translated is BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction ||
                    event.keyCode == KeyEvent.KEYCODE_HOME ||
                    event.keyCode == KeyEvent.KEYCODE_WAKEUP
                activityBgScope.launch {
                    if (translated !is BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction) {
                        BluetoothRemoteEngine.ensureTargetTvAwakeOnRemotePress(
                            context = applicationContext,
                            targetTvIp = resolvedTvIp,
                            targetTvName = roomName,
                            isExplicitWakeKey = isWakeKey
                        )
                    }
                    val msg = DuyBoxTvPresentationEngine.handleSecondaryRoomRemoteIntent(
                        context = applicationContext,
                        roomTvIp = resolvedTvIp,
                        roomTvName = roomName,
                        intent = translated
                    )
                    if (msg.isNotBlank() && !DuyBoxTvPresentationEngine.oledBlackoutRemoteModeFlow.value) {
                        withContext(Dispatchers.Main) { remoteMatrixToastBanner.value = msg }
                    }
                }
                return true
            }
            onRemoteIntentKey?.invoke(translated)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent): Boolean {
        if (BluetoothRemoteEngine.interceptExternalMouseForProjectedTv(this, ev)) return true
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (BluetoothRemoteEngine.interceptExternalMouseForProjectedTv(this, ev)) return true
        return super.dispatchTouchEvent(ev)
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

private enum class GoogleTvTab(val label: String) {
    FOR_YOU("🏠 Trang chủ"),
    LIVE_TV("📡 Truyền hình"),
    MOVIES_CAST("🎬 Kho Phim"),
    APPS("⊞ Ứng dụng"),
    REMOTE("🎮 Điều khiển")
}

private data class QuickChannelCard(
    val id: String,
    val badge: String,
    val title: String,
    val subtitle: String,
    val gradientStart: Color,
    val gradientEnd: Color,
    val command: String? = null,
    val streamUrl: String? = null,
    val youtubeUrl: String? = null
)

private data class PendingCastRequest(
    val title: String,
    val action: suspend (targetIp: String, targetName: String) -> String
)

@Composable
internal fun DuyBoxUltraHome(
    isExternalTvWindow: Boolean,
    pinnedWindowTvIp: String? = null,
    pinnedWindowTvName: String? = null,
    requestedTabIndex: Int = -1,
    requestedTabTick: Int = 0,
    incomingHandoffUrl: String = "",
    incomingHandoffTitle: String = "",
    externalMatrixBanner: String = "",
    onConsumeHandoff: () -> Unit = {},
    registerDigitHandler: ((Int) -> Unit) -> Unit,
    registerVoiceKeyHandler: (() -> Unit) -> Unit,
    registerMediaActionHandler: ((String) -> Unit) -> Unit = {},
    registerRemoteIntentHandler: ((BluetoothRemoteEngine.RemoteKeyIntent) -> Unit) -> Unit = {},
    onLaunchCoverVfd: () -> Unit,
    onExitApp: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var activeTab by remember {
        val initTab = GoogleTvTab.entries.getOrNull(requestedTabIndex) ?: GoogleTvTab.FOR_YOU
        mutableStateOf(initTab)
    }
    LaunchedEffect(requestedTabTick) {
        GoogleTvTab.entries.getOrNull(requestedTabIndex)?.let { activeTab = it }
    }
    var overscan by remember { mutableStateOf(DuyBoxHardwareCore.getOverscan(context)) }
    var telemetry by remember { mutableStateOf(DuyBoxHardwareCore.readTelemetry(context)) }
    var powerGuard by remember { mutableStateOf(UniversalThermalPowerGuard.readUniversalPowerGuard(context)) }
    var externalTv by remember { mutableStateOf(UniversalDisplayEngine.inspectExternalDisplays(context).firstOrNull()) }
    var platform by remember { mutableStateOf(UniversalDisplayEngine.detectDesktopPlatform(context, externalTv)) }
    var usbTetherOn by remember { mutableStateOf(DuyBoxHardwareCore.isUsbTetheringActive()) }
    var usbTetherBusy by remember { mutableStateOf(false) }
    var autoUsbOnPlug by remember { mutableStateOf(DuyBoxHardwareCore.isAutoUsbShareOnPlugEnabled(context)) }
    var usbRootPrompt by remember { mutableStateOf<DuyBoxHardwareCore.UsbTetherResult.RootRequired?>(null) }
    var settingsFeedbackBanner by remember { mutableStateOf("") }
    var wakeName by remember { mutableStateOf(DuyAiBrainEngine.getWakeName(context)) }
    var nextPowerToggleOn by remember { mutableStateOf(true) }
    var isMuted by remember { mutableStateOf(false) }
    var clockStr by remember { mutableStateOf("--:--") }
    var activeTargetIp by remember {
        mutableStateOf(pinnedWindowTvIp ?: WirelessTvCastEngine.getActiveTargetIp(context))
    }
    var activeTargetName by remember {
        mutableStateOf(pinnedWindowTvName ?: WirelessTvCastEngine.getActiveTargetName(context))
    }
    var activeTvLive by remember { mutableStateOf(CecAndTvControlBridge.DuyTvLiveStatus()) }
    var knownTvsStatus by remember {
        mutableStateOf(
            listOf(
                WirelessTvCastEngine.LinkedTvQuickStatus("192.168.1.218", "SHIELD TV", reachable = false, duyTvOnline = false),
                WirelessTvCastEngine.LinkedTvQuickStatus("192.168.1.169", "Tivi SHARP", reachable = false, duyTvOnline = false),
                WirelessTvCastEngine.LinkedTvQuickStatus("192.168.1.139", "Mi Box", reachable = false, duyTvOnline = false)
            )
        )
    }
    var liveHubSnapshot by remember { mutableStateOf(DuyTvLiveSyncEngine.LiveHubSnapshot()) }
    var showAtvPinPanel by remember { mutableStateOf(false) }
    var continuousWifiVoice by remember { mutableStateOf(VoiceAntiNoiseBridge.isContinuousWifiVoiceEnabled(context)) }
    var autoConnectTv by remember { mutableStateOf(WirelessTvCastEngine.isAutoConnectTvEnabled(context)) }
    var powerOffOnDisconnect by remember { mutableStateOf(WirelessTvCastEngine.isPowerOffOnDisconnectEnabled(context)) }
    var sessionLocked by remember { mutableStateOf(WirelessTvCastEngine.isSessionLocked()) }
    var autoScanningLan by remember { mutableStateOf(false) }
    var pendingCastRequest by remember { mutableStateOf<PendingCastRequest?>(null) }
    var installedApps by remember { mutableStateOf<List<InstalledTvAppsCatalog.TvAppEntry>>(emptyList()) }
    var tvChannelsCatalog by remember { mutableStateOf(YouTubeAndLiveTvCatalogEngine.builtInChannels) }
    var statusBanner by remember { mutableStateOf("🤫 Êm lặng chờ gọi \"$wakeName ơi\"") }

    var showSettingsPanel by remember { mutableStateOf(false) }
    var showAiPanel by remember { mutableStateOf(false) }
    var showGeminiPanel by remember { mutableStateOf(false) }
    var showWirelessPanel by remember { mutableStateOf(false) }
    var showAllAppsPanel by remember { mutableStateOf(false) }
    var showDuyTvHubPanel by remember { mutableStateOf(false) }
    var showYouTubeHubPanel by remember { mutableStateOf(false) }
    var showTimerPanel by remember { mutableStateOf(false) }
    var showProjectionPanel by remember { mutableStateOf(false) }
    var showPowerExitPanel by remember { mutableStateOf(false) }
    var showMultiTvGridMode by remember { mutableStateOf(false) }
    val savedTvWorkspaces by PerTvWorkspaceEngine.workspacesFlow.collectAsState()
    val perTvStateHolder = rememberSaveableStateHolder()
    LaunchedEffect(Unit) { PerTvWorkspaceEngine.ensureLoaded(context) }
    LaunchedEffect(activeTab, activeTargetIp) {
        if (activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
            PerTvWorkspaceEngine.saveTabForTv(context, activeTargetIp, activeTab.ordinal)
        }
    }
    var powerExitBusy by remember { mutableStateOf(false) }
    var activeMovieCategory by remember {
        mutableStateOf(com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW)
    }
    var homePreviewMovies by remember {
        mutableStateOf<List<com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieSummary>>(emptyList())
    }
    var currentTabMovies by remember {
        mutableStateOf<List<com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieSummary>>(emptyList())
    }
    var liveTvSelectedGroup by remember { mutableStateOf("Tất cả") }
    var remoteConfirmTick by remember { mutableIntStateOf(0) }
    var homeMoviesLoading by remember { mutableStateOf(true) }
    var isSearchingText by remember { mutableStateOf(false) }
    var lastUserTouchMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var lastOledWakeTapMs by remember { mutableLongStateOf(0L) }
    var showOledSingleTapHint by remember { mutableStateOf(false) }

    val connectedRemotes by BluetoothRemoteEngine.connectedRemotesFlow.collectAsState()
    val lockedTvRooms by BluetoothRemoteEngine.lockedRoomsFlow.collectAsState()
    val pendingRemoteLearn by BluetoothRemoteEngine.pendingLearnFlow.collectAsState()
    val tvCursor by BluetoothRemoteEngine.cursorFlow.collectAsState()
    val isPresentationMounted by DuyBoxTvPresentationEngine.isPresentationMountedFlow.collectAsState()
    val isZeroAppMenuOnTv by DuyBoxTvPresentationEngine.isZeroAppMenuProjectedFlow.collectAsState()
    val isOledBlackout by DuyBoxTvPresentationEngine.oledBlackoutRemoteModeFlow.collectAsState()

    LaunchedEffect(externalMatrixBanner) {
        if (externalMatrixBanner.isNotBlank()) statusBanner = externalMatrixBanner
    }

    var lastAutoLaunchedDisplayId by remember { mutableIntStateOf(-1) }
    var cancelVoice by remember { mutableStateOf<(() -> Unit)?>(null) }
    var isManualVoiceActive by remember { mutableStateOf(false) }
    val voiceOverlayState by VoiceAntiNoiseBridge.liveOverlayState.collectAsState()
    val globalVoiceBanner by VoiceAntiNoiseBridge.globalVoiceStatusFlow.collectAsState()
    val globalVoiceExecutedTick by VoiceAntiNoiseBridge.globalVoiceExecutedTick.collectAsState()
    val targetChangedTick by WirelessTvCastEngine.targetChangedTickFlow.collectAsState()
    val geminiSuggestions by PhoneGeminiBridgeEngine.pendingGeminiSuggestions.collectAsState()
    val wakeProgressBanner by com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.wakeProgressFlow.collectAsState()
    val sleepRemainingSec by com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.sleepRemainingSecFlow.collectAsState()
    val wakeRemainingSec by com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.wakeRemainingSecFlow.collectAsState()
    val wakeChannelLabel by com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.wakeChannelLabelFlow.collectAsState()
    val privateListeningActive by com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.privateListeningActiveFlow.collectAsState()
    val previousChannelByIp by com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.previousChannelByIpFlow.collectAsState()

    val screenCfg = androidx.compose.ui.platform.LocalConfiguration.current
    val uiFormTier = remember(screenCfg.screenWidthDp, screenCfg.screenHeightDp) {
        classifyUiFormTier(screenCfg.screenWidthDp, screenCfg.screenHeightDp)
    }
    val isCoverCompact = uiFormTier == UiFormTier.COVER_SQUARE
    val hasCellularModem = remember { DuyBoxHardwareCore.hasCellularModem(context) }
    val hasSpeechService = remember { VoiceAntiNoiseBridge.isSpeechRecognitionSupported(context) }
    var isBatteryOptimizationExempt by remember {
        mutableStateOf(DuyBoxHardwareCore.isIgnoringBatteryOptimizations(context))
    }

    LaunchedEffect(activeTvLive.isMuted, activeTvLive.online) {
        if (activeTvLive.online) {
            isMuted = activeTvLive.isMuted
        }
    }

    LaunchedEffect(wakeProgressBanner) {
        if (wakeProgressBanner.isNotBlank()) {
            statusBanner = wakeProgressBanner
        }
    }

    LaunchedEffect(globalVoiceBanner) {
        if (globalVoiceBanner.isNotBlank() && !isManualVoiceActive) {
            statusBanner = globalVoiceBanner
        }
    }
    LaunchedEffect(globalVoiceExecutedTick, targetChangedTick, pinnedWindowTvIp) {
        if (globalVoiceExecutedTick > 0L || targetChangedTick > 0L) {
            wakeName = DuyAiBrainEngine.getWakeName(context)
            if (pinnedWindowTvIp != null) {
                activeTargetIp = pinnedWindowTvIp
                val alias = BluetoothRemoteEngine.getCustomTvAlias(pinnedWindowTvIp).trim()
                val base = pinnedWindowTvName ?: WirelessTvCastEngine.friendlyTvName(pinnedWindowTvIp, pinnedWindowTvIp)
                activeTargetName = if (alias.isNotEmpty() && !alias.equals(base, true)) "$alias · $base" else base
                sessionLocked = true
            } else {
                activeTargetIp = WirelessTvCastEngine.getActiveTargetIp(context)
                activeTargetName = WirelessTvCastEngine.getActiveTargetName(context)
                sessionLocked = WirelessTvCastEngine.isSessionLocked()
            }
        }
    }
    // Khi đang ở màn đen thuần OLED 0.0W hoặc có Remote BT đa phòng đang khóa: giữ Window tỉnh (0.000 nit đen tuyệt đối) để cả 4 Remote BT nhận 100% phím D-Pad/0-9!
    LaunchedEffect(activeTargetIp, externalTv, isOledBlackout, connectedRemotes.size, lockedTvRooms.size) {
        val act = context as? android.app.Activity ?: return@LaunchedEffect
        val needScreenAlwaysOn = isExternalTvWindow || externalTv != null ||
            activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP ||
            isOledBlackout || (connectedRemotes.isNotEmpty() && lockedTvRooms.isNotEmpty())
        if (needScreenAlwaysOn) {
            act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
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

    val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        DuyBoxCastSessionService.syncWithActiveSession(context)
    }

    LaunchedEffect(Unit) {
        com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.syncPreviousChannelsOnResume(context)
        if (hasSpeechService && !hasAudioPerm) audioPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        installedApps = withContext(Dispatchers.IO) { InstalledTvAppsCatalog.loadInstalledApps(context) }
        launch {
            tvChannelsCatalog = YouTubeAndLiveTvCatalogEngine.loadFullTvChannelCatalog()
        }
        launch {
            homePreviewMovies = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.fetchMoviesByCategory(
                com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW
            )
            homeMoviesLoading = false
        }
        launch {
            liveHubSnapshot = DuyTvLiveSyncEngine.fetchLiveHub(context)
        }
        // Tự động tìm & kết nối lại Tivi/Box lần trước (nếu bật Tự nối) + quét toàn mạng Wi-Fi (mDNS + SSDP DLNA/DIAL + :8888)
        autoScanningLan = true
        val reconnected = WirelessTvCastEngine.tryAutoReconnectSavedTv(context)
        if (reconnected != null) {
            if (pinnedWindowTvIp == null) {
                activeTargetIp = reconnected.ip
                activeTargetName = WirelessTvCastEngine.friendlyTvName(reconnected.ip, reconnected.name)
                sessionLocked = true
                statusBanner = "🟢 Đã tự tìm & giữ kết nối $activeTargetName (${reconnected.ip})!"
            }
            // Vẫn quét ngầm toàn mạng LAN để tự nhận diện tất cả Tivi / TV Box mới khác trong nhà mà không chặn luồng chính
            launch(Dispatchers.IO) {
                WirelessTvCastEngine.discoverWirelessTvs(context)
                val refreshed = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                withContext(Dispatchers.Main) { knownTvsStatus = refreshed }
            }
        } else {
            withContext(Dispatchers.IO) { WirelessTvCastEngine.discoverWirelessTvs(context) }
        }
        knownTvsStatus = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
        activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
        liveHubSnapshot = DuyTvLiveSyncEngine.fetchLiveHub(context, forceRefresh = true)
        DuyBoxCastSessionService.syncWithActiveSession(
            context,
            activeTvLive.title.takeIf { it.isNotBlank() }
        )
        autoScanningLan = false
    }

    // Khi cắm cáp USB-C to HDMI: tự bật Bảo vệ pin 80% 24/7 + tự chuyển thân máy Z Flip5 sang màn đen OLED VFD sau 3.5s
    LaunchedEffect(externalTv?.displayId, isExternalTvWindow) {
        val ext = externalTv ?: return@LaunchedEffect
        if (isExternalTvWindow) return@LaunchedEffect
        if (DuyBoxHardwareCore.isAutoProtectBatteryEnabled(context)) {
            DuyBoxHardwareCore.setSamsungBatteryProtection80Pct(context, enable = true)
        }
        if (DuyBoxHardwareCore.isAutoOledOnHdmiEnabled(context)) {
            statusBanner = "🖥️ Đã xuất 16:9 lên ${ext.resolutionLabel()} — tự tắt đen OLED máy sau 3s..."
            delay(3500L)
            if (UniversalDisplayEngine.inspectExternalDisplays(context).isNotEmpty()) {
                onLaunchCoverVfd()
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    var isActivityResumed by remember {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    VoiceAntiNoiseBridge.setUiForegroundState(context, true)
                }
                Lifecycle.Event.ON_RESUME -> {
                    VoiceAntiNoiseBridge.clearExternalAiMicHold()
                    isActivityResumed = true
                    isBatteryOptimizationExempt = DuyBoxHardwareCore.isIgnoringBatteryOptimizations(context)
                    com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.syncSleepTimerOnResume(context)
                    com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.syncPreviousChannelsOnResume(context)
                    if (VoiceAntiNoiseBridge.isContinuousWifiVoiceEnabled(context)) {
                        VoiceAntiNoiseBridge.setStandby24x7Armed(context, true)
                    }
                    VoiceAntiNoiseBridge.setUiForegroundState(context, true)
                    DuyBoxCastSessionService.syncWithActiveSession(context)
                }
                Lifecycle.Event.ON_PAUSE -> isActivityResumed = false
                Lifecycle.Event.ON_STOP -> {
                    // Nếu đang dở phiên bấm Mic tay mà người dùng bấm nút Nguồn tắt màn hình -> nhả ngay cờ manual để vòng nghe nền 24/24 tiếp quản 100%!
                    if (isManualVoiceActive) {
                        cancelVoice?.invoke()
                        isManualVoiceActive = false
                        VoiceAntiNoiseBridge.setManualVoiceCaptureActive(context, false)
                    }
                    if (isOledBlackout && !isPresentationMounted) {
                        (context as? ComponentActivity)?.let { act ->
                            DuyBoxTvPresentationEngine.setOledBlackoutRemoteMode(act, false)
                        }
                    }
                    // Khi tắt màn hình điện thoại: UI lùi về nền nhưng nếu đang nối Tivi Wi-Fi thì vòng nghe giọng nói VẪN SỐNG 100% trong DuyBoxCastSessionService!
                    VoiceAntiNoiseBridge.setUiForegroundState(context, false)
                }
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
            val hadLoop = VoiceAntiNoiseBridge.isGlobalContinuousVoiceRunning()
            isManualVoiceActive = true
            VoiceAntiNoiseBridge.setManualVoiceCaptureActive(context, true)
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
                            VoiceAntiNoiseBridge.publishOverlayResult(
                                heardText = spoken,
                                replyBanner = outcome.uiBanner,
                                isFollowUpGreeting = false
                            )
                            if (outcome.spokenReply.isNotBlank()) {
                                VoiceAntiNoiseBridge.speakVietnamese(context, outcome.spokenReply) {
                                    isManualVoiceActive = false
                                    VoiceAntiNoiseBridge.setManualVoiceCaptureActive(context, false)
                                    if (outcome.requestExitApp) onExitApp()
                                }
                            } else {
                                isManualVoiceActive = false
                                VoiceAntiNoiseBridge.setManualVoiceCaptureActive(context, false)
                                if (outcome.requestExitApp) onExitApp()
                            }
                        }
                    },
                    onErrorCode = {
                        isManualVoiceActive = false
                        VoiceAntiNoiseBridge.setManualVoiceCaptureActive(context, false)
                    }
                )
            }
        }
    }

    val canAutoListenNow = VoiceAntiNoiseBridge.shouldRunContinuousWakeLoop(
        targetTvIp = activeTargetIp,
        hasExternalHdmiTv = externalTv != null,
        continuousEnabled = continuousWifiVoice
    )

    // Đồng bộ vòng nghe giọng nói toàn cục 24/7 (KHÔNG phụ thuộc isActivityResumed để tắt màn hình điện thoại vẫn nghe lệnh 100%!)
    LaunchedEffect(activeTargetIp, canAutoListenNow, externalTv, isManualVoiceActive, hasAudioPerm, continuousWifiVoice, sessionLocked, wakeName) {
        VoiceAntiNoiseBridge.setManualVoiceCaptureActive(context, isManualVoiceActive)
        DuyBoxCastSessionService.syncWithActiveSession(context)
        VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(context)
    }

    // Cắm nóng HDMI / Smart View / Google Cast Screen / Miracast tự bung DuyBoxNative16x9Presentation 1920x1080 60fps tràn viền 16:9 lên Tivi (0 viền đen!)
    DisposableEffect(isExternalTvWindow) {
        val act = context as? ComponentActivity
        val monitor = UniversalDisplayEngine.DisplayHotPlugMonitor(context) { ext ->
            externalTv = ext
            platform = UniversalDisplayEngine.detectDesktopPlatform(context, ext)
            if (!isExternalTvWindow && act != null) {
                val mounted = DuyBoxTvPresentationEngine.syncExternalPresentation(act) {
                    DuyBoxUltraHome(
                        isExternalTvWindow = true,
                        registerDigitHandler = {},
                        registerVoiceKeyHandler = {},
                        onLaunchCoverVfd = onLaunchCoverVfd,
                        onExitApp = onExitApp
                    )
                }
                if (mounted && ext != null) {
                    statusBanner = "📺 Đang chiếu Full 16:9 60fps lên ${ext.name} (${ext.resolutionLabel()}) — dùng Remote Bluetooth điều khiển trực tiếp!"
                }
            }
            if (ext != null) {
                activeTab = GoogleTvTab.FOR_YOU
                if (!isPresentationMounted && !isExternalTvWindow &&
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

    // Sharp 0–9 Channel Dialer + Phím Mic / Media / D-Pad trên Remote Bluetooth
    var digitBuffer by remember { mutableStateOf("") }
    val tuneChannelByNumberNow: (Int) -> Unit = { num ->
        if (num > 0) {
            DuyBoxHardwareCore.recordTunedChannel(context, num)
            val matchedCh = YouTubeAndLiveTvCatalogEngine.findChannelByNumber(num, tvChannelsCatalog)
            if (matchedCh != null && DuyBoxTvPresentationEngine.playStreamInsidePresentation(
                    context = context,
                    title = "#%02d · %s".format(num, matchedCh.title),
                    subtitle = matchedCh.group,
                    rawStreamUrl = matchedCh.streamUrl
                )
            ) {
                statusBanner = "📺 Đang phát #%02d ${matchedCh.title} trực tiếp 16:9 trên Tivi!".format(num)
            } else {
                val label = matchedCh?.title ?: "kênh #$num"
                statusBanner = "📺 Mở kênh #$num ($label)..."
                scope.launch {
                    val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(
                        context = context,
                        command = matchedCh?.command ?: "mở kênh $num",
                        directFallbackStreamUrl = matchedCh?.streamUrl,
                        directFallbackTitle = matchedCh?.title
                    )
                    statusBanner = msg
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        registerDigitHandler { d -> if (digitBuffer.length < 3) digitBuffer += d.toString() }
        registerVoiceKeyHandler(startVoiceCommand)
        registerMediaActionHandler { mediaCmd ->
            if (mediaCmd.isNotBlank()) {
                scope.launch {
                    val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, mediaCmd)
                    statusBanner = msg
                }
            }
        }
    }
    LaunchedEffect(digitBuffer) {
        if (digitBuffer.isNotEmpty()) {
            delay(1200L)
            val num = digitBuffer.toIntOrNull() ?: 0
            digitBuffer = ""
            tuneChannelByNumberNow(num)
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
            if (pinnedWindowTvIp != null) {
                activeTargetIp = pinnedWindowTvIp
                val alias = BluetoothRemoteEngine.getCustomTvAlias(pinnedWindowTvIp).trim()
                val base = pinnedWindowTvName ?: WirelessTvCastEngine.friendlyTvName(pinnedWindowTvIp, pinnedWindowTvIp)
                activeTargetName = if (alias.isNotEmpty() && !alias.equals(base, true)) "$alias · $base" else base
            } else {
                activeTargetIp = WirelessTvCastEngine.getActiveTargetIp(context)
                activeTargetName = WirelessTvCastEngine.getActiveTargetName(context)
            }
            wakeName = DuyAiBrainEngine.getWakeName(context)
            val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
            knownTvsStatus = polled
            activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
            PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, activeTargetIp, activeTvLive.title)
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
            if (tick % 5 == 0) {
                liveHubSnapshot = DuyTvLiveSyncEngine.fetchLiveHub(context)
            }
            DuyBoxCastSessionService.syncWithActiveSession(
                context,
                activeTvLive.title.takeIf { it.isNotBlank() }
            )
            tick++
            delay(5000L)
        }
    }

    // Tự động tắt hẳn màn hình điện thoại (0.000-nit AMOLED Pitch-Black) sau 20s không chạm khi đã kết nối Tivi:
    // Lúc này chỉ điều khiển qua Remote Bluetooth hoặc Giọng nói "Lâm ơi" mà màn hình điện thoại vẫn tắt đen 100%!
    LaunchedEffect(isActivityResumed, isOledBlackout, isExternalTvWindow, activeTargetIp, lockedTvRooms.size, isSearchingText) {
        if (!isActivityResumed || isOledBlackout || isExternalTvWindow || isSearchingText) return@LaunchedEffect
        val hasConnectedWifiTv = activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP || lockedTvRooms.isNotEmpty()
        if (!hasConnectedWifiTv) return@LaunchedEffect
        while (true) {
            delay(2000L)
            if (!DuyBoxTvPresentationEngine.isAutoPhoneScreenOffEnabled(context)) continue
            val delayMs = DuyBoxTvPresentationEngine.getAutoPhoneScreenOffDelaySec(context) * 1000L
            val idleMs = System.currentTimeMillis() - lastUserTouchMs
            if (idleMs >= delayMs && !isSearchingText && !isManualVoiceActive) {
                (context as? ComponentActivity)?.let { act ->
                    DuyBoxTvPresentationEngine.setOledBlackoutRemoteMode(act, true)
                }
                break
            }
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

    val triggerUsbTetherToggle: () -> Unit = {
        if (!usbTetherBusy) {
            usbTetherBusy = true
            val targetEnable = !usbTetherOn
            scope.launch {
                val res = DuyBoxHardwareCore.setUsbTetheringDetailed(
                    context = context,
                    enable = targetEnable,
                    keepAutoShareOnPlug = autoUsbOnPlug
                )
                usbTetherOn = DuyBoxHardwareCore.isUsbTetheringActive()
                usbTetherBusy = false
                when (res) {
                    is DuyBoxHardwareCore.UsbTetherResult.Success -> {
                        statusBanner = res.message
                        settingsFeedbackBanner = res.message
                        Toast.makeText(context, res.message, Toast.LENGTH_SHORT).show()
                    }
                    is DuyBoxHardwareCore.UsbTetherResult.RootRequired -> {
                        statusBanner = res.message
                        settingsFeedbackBanner = res.message
                        usbRootPrompt = res
                    }
                }
            }
        }
    }

    val disconnectCurrentTransmission: () -> Unit = {
        scope.launch {
            statusBanner = if (powerOffOnDisconnect) {
                "🔌 Đang ngắt đường truyền & tắt $activeTargetName..."
            } else {
                "🔌 Đang ngắt đường truyền khỏi $activeTargetName..."
            }
            val (_, msg) = WirelessTvCastEngine.disconnectSessionAndHandlePower(context)
            sessionLocked = false
            nextPowerToggleOn = true
            statusBanner = msg
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            knownTvsStatus = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
            activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
        }
    }

    val executePowerOrExit: (Boolean, Boolean) -> Unit = { powerOffTv, exitApp ->
        if (!powerExitBusy) {
            powerExitBusy = true
            if (exitApp) {
                VoiceAntiNoiseBridge.stopGlobalContinuousVoiceLoop()
                cancelVoice?.invoke()
            }
            scope.launch {
                if (powerOffTv) {
                    statusBanner = "🔴 Đang tắt $activeTargetName..."
                    val (_, msg) = if (pinnedWindowTvIp != null || savedTvWorkspaces.size >= 2) {
                        val targetOffIp = pinnedWindowTvIp ?: activeTargetIp
                        kotlinx.coroutines.withTimeoutOrNull(3000L) {
                            WirelessTvCastEngine.powerOffTargetTvOrBox(
                                context = context,
                                targetIp = targetOffIp,
                                targetName = activeTargetName,
                                cascadeCompanionTvs = false
                            )
                        } ?: (false to "🔴 Đã gửi lệnh tắt riêng $activeTargetName")
                    } else {
                        val res = kotlinx.coroutines.withTimeoutOrNull(2600L) {
                            WirelessTvCastEngine.disconnectSessionAndHandlePower(context, forcePowerOff = true)
                        } ?: (false to "🔴 Đã gửi lệnh tắt $activeTargetName")
                        sessionLocked = false
                        res
                    }
                    nextPowerToggleOn = true
                    statusBanner = msg
                    if (!exitApp) {
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                        knownTvsStatus = polled
                        PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, activeTargetIp, activeTvLive.title)
                        activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
                    }
                }
                powerExitBusy = false
                showPowerExitPanel = false
                if (exitApp) {
                    onExitApp()
                }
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

            if (!lockedNow && autoConnectTv) {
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

    DisposableEffect(Unit) {
        VoiceAntiNoiseBridge.onRequestOpenMovieCategory = { cat ->
            activeMovieCategory = cat
            activeTab = GoogleTvTab.MOVIES_CAST
        }
        VoiceAntiNoiseBridge.onRequestSwitchTabIndex = { idx ->
            GoogleTvTab.entries.getOrNull(idx)?.let { activeTab = it }
        }
        VoiceAntiNoiseBridge.onRequestOpenYouTubeTvHub = {
            scope.launch {
                val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, "youtube", "YouTube TV")
                statusBanner = msg
            }
        }
        onDispose {
            VoiceAntiNoiseBridge.onRequestOpenMovieCategory = null
            VoiceAntiNoiseBridge.onRequestSwitchTabIndex = null
            VoiceAntiNoiseBridge.onRequestOpenYouTubeTvHub = null
        }
    }

    LaunchedEffect(incomingHandoffUrl) {
        if (incomingHandoffUrl.isNotBlank()) {
            val url = incomingHandoffUrl
            val title = incomingHandoffTitle.ifBlank { "Phát từ DuyTV" }
            onConsumeHandoff()
            val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                context = context,
                mediaUrl = url,
                title = title,
                usePhoneProxy = true
            )
            statusBanner = msg
        }
    }

    val openRealYouTubeNow: () -> Unit = {
        // Độc lập 100% ngay trên DuyBox:
        // - Nếu đang nối Tivi Wi-Fi, đồng bộ chiếu luôn Màn Hình Chính YouTube TV 4K (1920x1080) lên Tivi!
        // - Trên máy phát: ưu tiên SmartTube nếu đã cài, else mở YouTubeTvWebActivity (youtube.com/tv Leanback).
        if (externalTv == null && activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
            scope.launch {
                val (_, msg) = DuyBoxTvPresentationEngine.navigateHeadlessToYouTubeTvAndProject(
                    context = context,
                    topicIdx = 0,
                    explicitTargetIp = activeTargetIp
                )
                statusBanner = msg
            }
        }
        val pm = context.packageManager
        val tvPkg = listOf("com.teamsmart.videomanager.tv", "com.google.android.youtube.tv")
            .firstOrNull { pkg -> pm.getLaunchIntentForPackage(pkg) != null }
        if (tvPkg != null) {
            pm.getLaunchIntentForPackage(tvPkg)?.let { intent ->
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            }
            statusBanner = "▶️ Đã mở YouTube TV ($tvPkg)"
        } else {
            context.startActivity(
                android.content.Intent(context, YouTubeTvWebActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            statusBanner = "▶️ Đã mở YouTube TV độc lập (youtube.com/tv)"
        }
    }

    val castMovieHlsToTv: (String, String) -> Unit = { movieTitle, m3u8Url ->
        if (DuyBoxTvPresentationEngine.playStreamInsidePresentation(
                context = context,
                title = movieTitle,
                subtitle = "Kho Phim DuyBox Ultra 16:9",
                rawStreamUrl = m3u8Url
            )
        ) {
            statusBanner = "📺 Đang phát $movieTitle toàn màn hình 16:9 trực tiếp trên Tivi!"
        } else if (externalTv != null && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP) {
            val ok = CecAndTvControlBridge.launchDuyTvApp(context, streamUrl = m3u8Url, channelName = movieTitle)
            statusBanner = if (ok) "🖥️ Đang chiếu $movieTitle 16:9 lên HDMI!" else "⚠️ Chưa cài DuyTV"
        } else {
            dispatchWithTvChoice(movieTitle) { ip, _ ->
                if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                    val ok = CecAndTvControlBridge.launchDuyTvApp(context, streamUrl = m3u8Url, channelName = movieTitle)
                    if (ok) "📱 Đang phát $movieTitle..." else {
                        try {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(m3u8Url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                            "📱 Đang phát $movieTitle trên máy..."
                        } catch (_: Exception) {
                            "⚠️ Chọn một Tivi Wi-Fi phía trên để chiếu phim lên màn hình lớn!"
                        }
                    }
                } else {
                    val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                        context = context,
                        mediaUrl = m3u8Url,
                        title = movieTitle,
                        usePhoneProxy = !WirelessTvCastEngine.isYouTubeUrl(m3u8Url),
                        isLiveStreamHint = false,
                        explicitTargetIp = ip
                    )
                    msg
                }
            }
        }
    }

    val playChannelCardSmart: (QuickChannelCard) -> Unit = { card ->
        val hasExtHdmi = externalTv != null
        if (card.streamUrl != null && DuyBoxTvPresentationEngine.playStreamInsidePresentation(
                context = context,
                title = card.title,
                subtitle = card.subtitle,
                rawStreamUrl = card.streamUrl
            )
        ) {
            statusBanner = "📺 Đang phát ${card.title} toàn màn hình 16:9 trực tiếp trên Tivi!"
        } else if (hasExtHdmi && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP) {
            val ok = CecAndTvControlBridge.launchDuyTvApp(context, streamUrl = card.streamUrl, channelName = card.title)
            statusBanner = if (ok) "🖥️ Đang phát ${card.title} toàn màn hình 16:9 qua USB-HDMI!" else "⚠️ Chưa cài DuyTV"
        } else {
            dispatchWithTvChoice(card.title) { ip, _ ->
                if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                    val ok = CecAndTvControlBridge.launchDuyTvApp(context, streamUrl = card.streamUrl, channelName = card.title)
                    if (ok) "📱 Đang phát ${card.title} trên DuyTV 4K..." else "⚠️ Chưa cài DuyTV"
                } else if (card.youtubeUrl != null) {
                    val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                        context, card.youtubeUrl, card.title, usePhoneProxy = false
                    )
                    msg
                } else if (card.command != null) {
                    val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(
                        context = context,
                        command = card.command,
                        directFallbackStreamUrl = card.streamUrl,
                        directFallbackTitle = card.title
                    )
                    msg
                } else if (card.streamUrl != null) {
                    val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                        context = context,
                        mediaUrl = card.streamUrl,
                        title = card.title,
                        usePhoneProxy = true,
                        isLiveStreamHint = true
                    )
                    msg
                } else {
                    "⚠️ Nội dung trống"
                }
            }
        }
    }

    val handleTvAppSelection: (InstalledTvAppsCatalog.TvAppEntry) -> Unit = { app ->
        val pkg = app.packageName.lowercase(Locale.ROOT)
        when {
            pkg.contains("youtube") || pkg.contains("smarttube") -> {
                // Liên kết trực tiếp với ứng dụng YouTube THẬT của điện thoại (hỗ trợ cả USB-HDMI 16:9 lẫn Cast/Chia sẻ Wi-Fi!)
                openRealYouTubeNow()
            }
            pkg == "com.duytv.app" -> {
                if (externalTv != null && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP) {
                    val ok = CecAndTvControlBridge.launchDuyTvApp(context)
                    statusBanner = if (ok) "🖥️ Đã mở DuyTV 4K 16:9 trên Tivi USB-HDMI!" else "⚠️ Chưa cài DuyTV"
                } else {
                    dispatchWithTvChoice("DuyTV 4K Android TV") { ip, _ ->
                        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                            val ok = CecAndTvControlBridge.launchDuyTvApp(context)
                            if (ok) "📱 Đang mở DuyTV 4K..." else "⚠️ Chưa cài DuyTV"
                        } else {
                            activeTab = GoogleTvTab.LIVE_TV
                            val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, "duytv", "DuyTV 4K")
                            msg
                        }
                    }
                }
            }
            pkg.contains("photos") || pkg.contains("gallery") -> {
                if (externalTv != null && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP) {
                    InstalledTvAppsCatalog.launchInstalledApp(context, app.packageName)
                    statusBanner = "🖥️ Đang mở ${app.label} trên Tivi USB-HDMI..."
                } else {
                    dispatchWithTvChoice("Chiếu Ảnh / Video từ máy") { ip, _ ->
                        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                            InstalledTvAppsCatalog.launchInstalledApp(context, app.packageName)
                            "🖼️ Đang mở ${app.label}..."
                        } else {
                            quickPhotoVideoCaster.launch(arrayOf("image/*", "video/*"))
                            "🖼️ Chọn Ảnh hoặc Video để truyền lên $activeTargetName..."
                        }
                    }
                }
            }
            else -> {
                if (externalTv != null && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP) {
                    val ok = InstalledTvAppsCatalog.launchInstalledApp(context, app.packageName)
                    statusBanner = if (ok) "🖥️ Đã mở ${app.label} 16:9 trên Tivi USB-HDMI!" else "⚠️ Không mở được ${app.label}"
                } else {
                    dispatchWithTvChoice("Mở ${app.label}") { ip, _ ->
                        if (ip == WirelessTvCastEngine.LOCAL_HOST_IP) {
                            val ok = InstalledTvAppsCatalog.launchInstalledApp(context, app.packageName)
                            if (ok) "📱 Đang mở ${app.label}..." else "⚠️ Không mở được ${app.label}"
                        } else {
                            val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(context, app.packageName, app.label)
                            msg
                        }
                    }
                }
            }
        }
    }

    val baseDensity = androidx.compose.ui.platform.LocalDensity.current
    val clampedFontScale = remember(baseDensity.fontScale, screenCfg.screenHeightDp) {
        val maxFs = if (screenCfg.screenHeightDp < 500) 0.96f else 1.05f
        baseDensity.fontScale.coerceIn(0.85f, maxFs)
    }
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(
            density = baseDensity.density,
            fontScale = clampedFontScale
        )
    ) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial)
                        lastUserTouchMs = System.currentTimeMillis()
                    }
                }
            }
            .background(
                remember(clockStr) {
                    val cal = java.util.Calendar.getInstance(TimeZone.getTimeZone("GMT+7"))
                    val mm = cal.get(java.util.Calendar.MONTH) + 1
                    val mins = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE)
                    val isDay = mins in 300 until 1020
                    val isSunset = mins in 1020 until 1125
                    val topCol = when {
                        mm in 1..3 && isDay -> Color(0xFF281018)
                        mm in 1..3 -> Color(0xFF1C0A12)
                        mm in 4..7 && isDay -> Color(0xFF0A263C)
                        mm in 4..7 && isSunset -> Color(0xFF1C1532)
                        mm in 8..10 -> Color(0xFF24140B)
                        isDay -> Color(0xFF0D2238)
                        isSunset -> Color(0xFF19152E)
                        else -> Color(0xFF081426)
                    }
                    Brush.verticalGradient(listOf(topCol, Color(0xFF0C1324), Color(0xFF070A12)))
                }
            )
            .padding(
                top = (10 + overscan.topDp).dp,
                bottom = (10 + overscan.bottomDp).dp,
                start = (14 + overscan.leftDp).dp,
                end = (14 + overscan.rightDp).dp
            )
    ) {
        val triggerZeroAppDashboardProjection: () -> Unit = {
            scope.launch {
                statusBanner = "📺 Đang chiếu toàn bộ giao diện TV Box 16:9 lên $activeTargetName..."
                val (_, msg) = DuyBoxTvPresentationEngine.projectDashboardToWifiTvNow(context)
                statusBanner = msg
            }
        }
        val digitPreviewCh = remember(digitBuffer, tvChannelsCatalog) {
            val n = digitBuffer.toIntOrNull() ?: 0
            if (n > 0) YouTubeAndLiveTvCatalogEngine.findChannelByNumber(n, tvChannelsCatalog)?.title.orEmpty() else ""
        }

        val activeWifiTvInfo = knownTvsStatus.firstOrNull { it.ip == activeTargetIp }
        val isActiveTargetReachable = activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP ||
            activeWifiTvInfo?.reachable == true ||
            activeTvLive.online

        val selectTvTarget: (String, String) -> Unit = { ip, friendly ->
                if (activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                    PerTvWorkspaceEngine.saveTabForTv(context, activeTargetIp, activeTab.ordinal)
                }
                VoiceAntiNoiseBridge.triggerVoiceHapticTick(context)
                showWirelessPanel = false
                showMultiTvGridMode = false
                val cleanName = WirelessTvCastEngine.friendlyTvName(ip, friendly)
                WirelessTvCastEngine.setActiveTarget(context, ip, cleanName, lockCurrentSession = true)
                val normIp = WirelessTvCastEngine.getActiveTargetIp(context)
                activeTargetIp = normIp
                activeTargetName = cleanName
                sessionLocked = true
                GoogleTvTab.entries.getOrNull(PerTvWorkspaceEngine.getSavedTabForTv(context, normIp))?.let {
                    activeTab = it
                }
                scope.launch {
                    val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                    knownTvsStatus = polled
                    activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
                    PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, normIp, activeTvLive.title)
                    // Khi bấm kết nối tới Tivi hoặc TV Box bất kỳ -> tự động truyền nguyên màn hình Tivi/SHIELD gốc (3 kệ + ảnh nền mùa) lên Tivi đó ngay!
                    if (normIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
                        val liveTarget = withContext(Dispatchers.IO) {
                            com.duytv.duybox.engine.GoogleCastV2Client.queryLiveStatusViaCastV2(normIp)
                        }
                        val isPlayingRealVideo = (liveTarget?.playerState == "PLAYING" || liveTarget?.playerState == "BUFFERING") &&
                            !liveTarget.contentId.contains("/tvbox-screen.jpg")
                        if (!isPlayingRealVideo) {
                            val (_, projMsg) = DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(
                                context = context,
                                silentIfBusy = false,
                                explicitTargetIp = normIp
                            )
                            if (projMsg.isNotBlank()) statusBanner = projMsg
                        }
                    }
                }
                statusBanner = if (normIp == WirelessTvCastEngine.LOCAL_HOST_IP) {
                    "📱 Đã chọn phát trực tiếp trên máy này"
                } else {
                    "🟢 Đã chuyển toàn bộ màn hình sang $cleanName ($normIp)!"
                }
            }

        Column(modifier = Modifier.fillMaxSize()) {
            // ================= THANH ĐỈNH CINEMA GLASS GỌN ĐẸP CHUẨN TIVI & SHIELD (LOGO · 120FPS · CHỌN TIVI · MIC · CÀI ĐẶT · NGUỒN) =================
            val isNarrowTopBar = isCoverCompact || screenCfg.screenWidthDp < 440
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("DUY", color = Color(0xFFE50914), fontSize = 16.sp, fontWeight = FontWeight.Black, maxLines = 1, softWrap = false)
                        Text("TV", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Black, maxLines = 1, softWrap = false)
                    }
                    if (!isNarrowTopBar) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0x330284C7))
                                .border(1.dp, Color(0x6638BDF8), RoundedCornerShape(999.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text("⚡120fps", color = Color(0xFF7DD3FC), fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, softWrap = false)
                        }
                    }

                    val tvDot = when {
                        activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP -> "📱"
                        activeTvLive.isStandbyReachable -> "💤"
                        isActiveTargetReachable -> "🟢"
                        else -> "⚪"
                    }
                    val roomCntSuffix = if (lockedTvRooms.size >= 2) " · ${lockedTvRooms.size}TV" else ""
                    val topTvLabel = "$tvDot $activeTargetName$roomCntSuffix ▾"
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (isActiveTargetReachable && activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP) Color(0xFF14532D) else Color(0xFF1E293B))
                            .border(1.dp, if (isActiveTargetReachable) Color(0xFF4ADE80) else Color(0xFF475569), RoundedCornerShape(999.dp))
                            .clickable { showWirelessPanel = true }
                            .padding(horizontal = 9.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = topTvLabel,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    val projectingActive = isPresentationMounted || isZeroAppMenuOnTv
                    val topProjectFocused = tvCursor.cursorVisible &&
                        tvCursor.zone == BluetoothRemoteEngine.ZONE_TOP_NAV &&
                        tvCursor.topNavIndex == 5
                    Box(
                        modifier = Modifier
                            .tvRemoteFocusRing(topProjectFocused, RoundedCornerShape(999.dp))
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (projectingActive) Color(0xFF065F46) else Color(0xFF172554))
                            .border(1.dp, if (projectingActive) Color(0xFF34D399) else Color(0xFF38BDF8), RoundedCornerShape(999.dp))
                            .clickable { showProjectionPanel = true }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = if (isNarrowTopBar) "📺" else "📺 Chiếu TV",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    val micActive = canAutoListenNow && hasAudioPerm
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (micActive) Color(0x3316A34A) else Color(0xFF1E293B))
                            .border(1.dp, if (micActive) Color(0xFF22C55E) else Color(0xFF475569), RoundedCornerShape(999.dp))
                            .clickable(onClick = startVoiceCommand)
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = "🎙️ $wakeName",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    if (!isNarrowTopBar) {
                        Text(
                            text = clockStr,
                            color = Color(0xFFE2E8F0),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(31.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1E293B))
                            .border(1.dp, Color(0x4494A3B8), CircleShape)
                            .clickable { showSettingsPanel = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("⚙️", fontSize = 13.sp)
                    }

                    Box(
                        modifier = Modifier
                            .size(31.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFDC2626))
                            .border(1.5.dp, Color(0xFFFCA5A5), CircleShape)
                            .clickable { showPowerExitPanel = true },
                        contentAlignment = Alignment.Center
                    ) {
                        PowerSymbolIcon(modifier = Modifier.size(14.dp))
                    }
                }
            }

            val anyOverlayOpen = showSettingsPanel || showAiPanel || showGeminiPanel || showWirelessPanel ||
                showAllAppsPanel || showDuyTvHubPanel || showYouTubeHubPanel || showTimerPanel || showProjectionPanel ||
                showPowerExitPanel || usbRootPrompt != null || pendingCastRequest != null || geminiSuggestions.isNotEmpty()

            // Khóa màn đen OLED 0.0W tự động sau 22s không chạm tay khi đang kết nối Tivi (giữ nguyên 60fps HDMI Presentation, Remote BT & Mic "Lâm ơi"!)
            val isTvConnectedForOled = isPresentationMounted || (sessionLocked && activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP)
            LaunchedEffect(
                isExternalTvWindow, isTvConnectedForOled, anyOverlayOpen, isSearchingText,
                isManualVoiceActive, isOledBlackout, isActivityResumed
            ) {
                if (isExternalTvWindow || !isActivityResumed || !isTvConnectedForOled ||
                    anyOverlayOpen || isSearchingText || isManualVoiceActive || isOledBlackout ||
                    !DuyBoxHardwareCore.isAutoOledSleep15sEnabled(context)
                ) {
                    return@LaunchedEffect
                }
                while (true) {
                    delay(3000L)
                    if (!isOledBlackout && System.currentTimeMillis() - lastUserTouchMs >= 22_000L &&
                        DuyBoxHardwareCore.isAutoOledSleep15sEnabled(context)
                    ) {
                        (context as? ComponentActivity)?.let { act ->
                            showOledSingleTapHint = false
                            DuyBoxTvPresentationEngine.setOledBlackoutRemoteMode(act, true)
                        }
                        break
                    }
                }
            }
            BackHandler(enabled = anyOverlayOpen) {
                if (geminiSuggestions.isNotEmpty()) {
                    PhoneGeminiBridgeEngine.clearSharedSuggestions()
                } else if (usbRootPrompt != null) {
                    usbRootPrompt = null
                } else if (showPowerExitPanel) {
                    showPowerExitPanel = false
                } else if (showProjectionPanel) {
                    showProjectionPanel = false
                } else if (showTimerPanel) {
                    showTimerPanel = false
                } else {
                    pendingCastRequest = null
                    showDuyTvHubPanel = false
                    showYouTubeHubPanel = false
                    showSettingsPanel = false
                    showAiPanel = false
                    showGeminiPanel = false
                    showWirelessPanel = false
                    showAllAppsPanel = false
                }
            }

            // ================= DẢI CHUYỂN TIVI 1 CHẠM ("BẤM TIVI NÀO HIỆN TOÀN BỘ TIVI ĐÓ") & MULTI-WINDOW ĐA TIVI =================
            val phoneLanIpForDock = remember(activeTargetIp, knownTvsStatus.size) {
                ZeroAppTvCasterEngine.getLocalPhoneIpv4(context)
            }
            if (savedTvWorkspaces.isNotEmpty()) {
                PerTvWorkspaceDockBar(
                    workspaces = savedTvWorkspaces,
                    activeTargetIp = activeTargetIp,
                    activeTargetName = activeTargetName,
                    isMultiGridActive = showMultiTvGridMode,
                    pinnedWindowTvIp = pinnedWindowTvIp,
                    phoneLanIp = phoneLanIpForDock,
                    onSelectTvFullWorkspace = { ip, name ->
                        if (pinnedWindowTvIp != null && ip != pinnedWindowTvIp) {
                            PerTvWorkspaceEngine.launchDedicatedTvAppWindow(context, ip, name)
                        } else {
                            selectTvTarget(ip, name)
                        }
                    },
                    onToggleMultiGrid = { showMultiTvGridMode = !showMultiTvGridMode },
                    onSpawnDedicatedWindow = { ip, name ->
                        if (PerTvWorkspaceEngine.launchDedicatedTvAppWindow(context, ip, name)) {
                            statusBanner = "↗ Đã mở cửa sổ App riêng cho $name ($ip)!"
                        }
                    },
                    onSpawnAllMultiAppWindows = {
                        val cnt = PerTvWorkspaceEngine.spawnAllConnectedTvAppWindows(context)
                        statusBanner = "🚀 Đã tách $cnt cửa sổ App độc lập cho từng Tivi trong Đa nhiệm!"
                        Toast.makeText(context, statusBanner, Toast.LENGTH_SHORT).show()
                    },
                    onPowerOffActiveTvOnly = { ip, name ->
                        scope.launch {
                            statusBanner = "🔴 Đang tắt riêng $name ($ip)..."
                            val (_, msg) = WirelessTvCastEngine.powerOffTargetTvOrBox(
                                context = context,
                                targetIp = ip,
                                targetName = name,
                                cascadeCompanionTvs = false
                            )
                            statusBanner = msg
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                            knownTvsStatus = polled
                            PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, activeTargetIp, activeTvLive.title)
                        }
                    },
                    onPowerOnActiveTvOnly = { ip, name ->
                        scope.launch {
                            statusBanner = "🟢 Đang đánh thức $name ($ip)..."
                            val msg = CecAndTvControlBridge.powerTv(context, true, explicitTargetIp = ip, explicitTargetName = name)
                            statusBanner = msg
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                            knownTvsStatus = polled
                            PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, activeTargetIp, activeTvLive.title)
                        }
                    }
                )
            }

            // ================= THANH 5 TAB GỌN THOÁNG CHUẨN GOOGLE TV (0 RỚT DÒNG, 0 RƯỜM RÀ, HỖ TRỢ REMOTE BLUETOOTH) =================
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 5.dp)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GoogleTvTab.entries.forEachIndexed { tabIdx, tab ->
                    val tabRemoteFocused = tvCursor.cursorVisible &&
                        tvCursor.zone == BluetoothRemoteEngine.ZONE_TOP_NAV &&
                        tvCursor.topNavIndex == tabIdx
                    ModeTabPill(
                        label = tab.label,
                        selected = activeTab == tab,
                        isRemoteFocused = tabRemoteFocused,
                        onClick = {
                            showMultiTvGridMode = false
                            if (pinnedWindowTvIp != null) {
                                WirelessTvCastEngine.setActiveTarget(context, pinnedWindowTvIp, activeTargetName, lockCurrentSession = true)
                            }
                            activeTab = tab
                            BluetoothRemoteEngine.revealCursorAndSync(
                                zone = BluetoothRemoteEngine.ZONE_TOP_NAV,
                                topNavIndex = tabIdx,
                                filterIndex = 0,
                                contentIndex = 0
                            )
                        }
                    )
                }
            }

            val criticalAlert = if ((powerGuard.isThermalCritical && telemetry.tempC >= 44.5f) ||
                powerGuard.alertMessage?.contains("NGUỒN") == true
            ) {
                powerGuard.alertMessage
            } else {
                null
            }
            Text(
                text = criticalAlert ?: wakeProgressBanner.takeIf { it.isNotBlank() } ?: statusBanner,
                color = when {
                    criticalAlert != null -> Color(0xFFF87171)
                    wakeProgressBanner.isNotBlank() -> Color(0xFFFBBF24)
                    else -> Color(0xFF93C5FD)
                },
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 3.dp, bottom = 5.dp)
            )

            val nationalShelf = remember(tvChannelsCatalog) {
                tvChannelsCatalog.mapIndexedNotNull { index, ch ->
                    if (ch.group.contains("VTV", true) || ch.group.contains("HTV", true) || ch.group.contains("THVL", true)) {
                        val isHtv = ch.title.contains("HTV", true) || ch.title.contains("THVL", true)
                        val numBadge = "%02d".format(index + 1)
                        QuickChannelCard(
                            id = ch.id,
                            badge = if (isHtv) "🟢 #$numBadge · LIVE" else "🔴 #$numBadge · VTV",
                            title = ch.title,
                            subtitle = ch.group,
                            gradientStart = if (ch.title.contains("VTV3", true)) Color(0xFF1D4ED8) else if (isHtv) Color(0xFF047857) else Color(0xFFB91C1C),
                            gradientEnd = if (ch.title.contains("VTV3", true)) Color(0xFF172554) else if (isHtv) Color(0xFF022C22) else Color(0xFF450A0A),
                            command = ch.command,
                            streamUrl = ch.streamUrl
                        )
                    } else null
                }
            }

            val liveTvGroups = remember { listOf("Tất cả", "VTV", "SCTV", "HTV & THVL", "Đài Tỉnh") }
            val filteredLiveTvChannels = remember(tvChannelsCatalog, liveTvSelectedGroup) {
                tvChannelsCatalog.filter { ch ->
                    when (liveTvSelectedGroup) {
                        "Tất cả" -> true
                        "VTV" -> ch.group.contains("VTV", true)
                        "SCTV" -> ch.group.contains("SCTV", true)
                        "HTV & THVL" -> ch.group.contains("HTV", true) || ch.group.contains("THVL", true)
                        else -> ch.group.contains("Tỉnh", true)
                    }
                }
            }

            LaunchedEffect(
                activeTab, tvCursor, digitBuffer, digitPreviewCh, activeTargetName,
                connectedRemotes, clockStr, sleepRemainingSec, wakeRemainingSec,
                nationalShelf, filteredLiveTvChannels, liveTvSelectedGroup,
                currentTabMovies, activeMovieCategory, homePreviewMovies, installedApps
            ) {
                val timerText = when {
                    sleepRemainingSec > 0L -> com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.formatSleepCountdown(sleepRemainingSec)
                    wakeRemainingSec > 0L -> com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.formatWakeCountdown(wakeRemainingSec)
                    else -> ""
                }
                val (filters, selFilter, dashCards) = when (activeTab) {
                    GoogleTvTab.FOR_YOU -> Triple(
                        listOf("📡 Xem Truyền Hình", "🎬 Vào Kho Phim", "▶️ Mở YouTube", "📺 Chiếu Lên Tivi"),
                        0,
                        nationalShelf.map { c ->
                            DuyBoxTvPresentationEngine.DashboardCardItem(
                                badge = c.badge,
                                title = c.title,
                                subtitle = c.subtitle,
                                accentArgb = c.gradientStart.toArgb(),
                                streamUrl = c.streamUrl.orEmpty(),
                                actionCommand = c.command.orEmpty()
                            )
                        }
                    )
                    GoogleTvTab.LIVE_TV -> Triple(
                        liveTvGroups,
                        liveTvGroups.indexOf(liveTvSelectedGroup).coerceAtLeast(0),
                        filteredLiveTvChannels.map { ch ->
                            val chNo = (tvChannelsCatalog.indexOfFirst { it.id == ch.id } + 1).coerceAtLeast(1)
                            val accent = when {
                                ch.group.contains("SCTV", true) -> 0xFF6B21A8.toInt()
                                ch.group.contains("HTV", true) || ch.group.contains("THVL", true) -> 0xFF047857.toInt()
                                else -> 0xFFB91C1C.toInt()
                            }
                            DuyBoxTvPresentationEngine.DashboardCardItem(
                                badge = "#%02d · %s".format(chNo, ch.group.take(10)),
                                title = ch.title,
                                subtitle = "Truyền hình trực tiếp HD",
                                accentArgb = accent,
                                streamUrl = ch.streamUrl,
                                actionCommand = ch.command
                            )
                        }
                    )
                    GoogleTvTab.MOVIES_CAST -> {
                        val cats = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.entries
                        val shownMovies = currentTabMovies.ifEmpty { homePreviewMovies }
                        Triple(
                            cats.map { it.label },
                            cats.indexOf(activeMovieCategory).coerceAtLeast(0),
                            shownMovies.map { m ->
                                DuyBoxTvPresentationEngine.DashboardCardItem(
                                    badge = m.episodeBadge.ifBlank { m.quality.ifBlank { "FHD" } },
                                    title = m.title,
                                    subtitle = m.metaBadge().ifBlank { if (m.isSeries) "Phim bộ" else "Phim lẻ" },
                                    posterUrl = m.posterUrl,
                                    accentArgb = 0xFFB45309.toInt(),
                                    actionCommand = "mở phim ${m.title}",
                                    movieSlug = m.slug,
                                    movieSource = m.source,
                                    isSeries = m.isSeries
                                )
                            }
                        )
                    }
                    GoogleTvTab.APPS -> Triple(
                        emptyList(),
                        0,
                        installedApps.map { a ->
                            DuyBoxTvPresentationEngine.DashboardCardItem(
                                badge = "ỨNG DỤNG",
                                title = a.label,
                                subtitle = a.packageName,
                                accentArgb = 0xFF1E3A8A.toInt()
                            )
                        }
                    )
                    GoogleTvTab.REMOTE -> Triple(
                        emptyList(),
                        0,
                        nationalShelf.take(8).map { c ->
                            DuyBoxTvPresentationEngine.DashboardCardItem(
                                badge = c.badge,
                                title = c.title,
                                subtitle = "Chế độ truyền thẳng phím D-Pad sang Tivi",
                                accentArgb = 0xFF0F766E.toInt()
                            )
                        }
                    )
                }
                val prevSnap = DuyBoxTvPresentationEngine.snapshotFlow.value
                val snap = DuyBoxTvPresentationEngine.TvDashboardSnapshot(
                    tvName = activeTargetName,
                    remoteLabel = connectedRemotes.firstOrNull() ?: "Remote Bluetooth Sẵn Sàng",
                    clockStr = clockStr,
                    timerBadge = timerText,
                    activeTabIdx = activeTab.ordinal,
                    filterLabels = filters,
                    selectedFilterIdx = selFilter,
                    cards = dashCards,
                    cursor = tvCursor,
                    digitBuffer = digitBuffer,
                    digitPreviewTitle = digitPreviewCh,
                    statusBanner = statusBanner,
                    homeRow = prevSnap.homeRow,
                    homeCol = prevSnap.homeCol
                )
                // TUYỆT ĐỐI triggerZeroAppRefresh = false trong LaunchedEffect đồng hồ/bộ đếm thụ động để Tivi 0 bao giờ bị chớp màn hình!
                DuyBoxTvPresentationEngine.updateDashboardSnapshot(
                    context = context,
                    snapshot = snap,
                    triggerZeroAppRefresh = false
                )
            }

            LaunchedEffect(
                activeTab, nationalShelf, filteredLiveTvChannels, liveTvSelectedGroup,
                currentTabMovies, installedApps, uiFormTier, screenCfg.screenWidthDp
            ) {
                registerRemoteIntentHandler { intent ->
                    when (intent) {
                        is BluetoothRemoteEngine.RemoteKeyIntent.VoiceTrigger -> startVoiceCommand()
                        is BluetoothRemoteEngine.RemoteKeyIntent.ToggleTvProjectionMenu -> {
                            if (!DuyBoxTvPresentationEngine.closeEmbeddedPresentationPlayer()) {
                                if (activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP && !isPresentationMounted) {
                                    triggerZeroAppDashboardProjection()
                                } else {
                                    showProjectionPanel = !showProjectionPanel
                                }
                            }
                        }
                        is BluetoothRemoteEngine.RemoteKeyIntent.ChannelDigit -> {
                            if (digitBuffer.length < 3) digitBuffer += intent.digit.toString()
                        }
                        is BluetoothRemoteEngine.RemoteKeyIntent.MediaCommand -> {
                            if (intent.command.isNotBlank()) runRemoteCmd(intent.command)
                        }
                        is BluetoothRemoteEngine.RemoteKeyIntent.ToggleMute -> {
                            val targetMute = !isMuted
                            isMuted = targetMute
                            runRemoteCmd(if (targetMute) "tắt tiếng" else "bật tiếng")
                        }
                        is BluetoothRemoteEngine.RemoteKeyIntent.QuickJumpTab -> {
                            GoogleTvTab.entries.getOrNull(intent.tabIndex)?.let { t ->
                                activeTab = t
                                BluetoothRemoteEngine.revealCursorAndSync(
                                    zone = BluetoothRemoteEngine.ZONE_CONTENT,
                                    topNavIndex = t.ordinal,
                                    filterIndex = 0,
                                    contentIndex = 0,
                                    visible = true
                                )
                            }
                        }
                        is BluetoothRemoteEngine.RemoteKeyIntent.OpenTimers -> { showTimerPanel = true }
                        is BluetoothRemoteEngine.RemoteKeyIntent.OpenDefaultYouTube -> openRealYouTubeNow()
                        is BluetoothRemoteEngine.RemoteKeyIntent.TvPowerAction -> {
                            val on = intent.forceTurnOn ?: nextPowerToggleOn
                            scope.launch {
                                statusBanner = CecAndTvControlBridge.powerTv(context, on)
                                nextPowerToggleOn = !on
                            }
                        }
                        is BluetoothRemoteEngine.RemoteKeyIntent.Back -> {
                            when {
                                DuyBoxTvPresentationEngine.closeEmbeddedPresentationPlayer() -> {
                                    statusBanner = "📺 Đã quay lại Giao diện TV Box 16:9"
                                }
                                showProjectionPanel -> showProjectionPanel = false
                                showTimerPanel -> showTimerPanel = false
                                showPowerExitPanel -> showPowerExitPanel = false
                                showSettingsPanel -> showSettingsPanel = false
                                showWirelessPanel -> showWirelessPanel = false
                                activeTab == GoogleTvTab.REMOTE -> runDpadKey("BACK")
                                tvCursor.zone != BluetoothRemoteEngine.ZONE_TOP_NAV -> {
                                    BluetoothRemoteEngine.revealCursorAndSync(
                                        zone = BluetoothRemoteEngine.ZONE_TOP_NAV,
                                        topNavIndex = activeTab.ordinal,
                                        visible = true
                                    )
                                }
                                activeTab != GoogleTvTab.FOR_YOU -> {
                                    activeTab = GoogleTvTab.FOR_YOU
                                    BluetoothRemoteEngine.revealCursorAndSync(
                                        zone = BluetoothRemoteEngine.ZONE_TOP_NAV,
                                        topNavIndex = 0,
                                        visible = true
                                    )
                                }
                            }
                        }
                        is BluetoothRemoteEngine.RemoteKeyIntent.Navigate -> {
                            if (activeTab == GoogleTvTab.REMOTE && tvCursor.zone != BluetoothRemoteEngine.ZONE_TOP_NAV) {
                                val dpadName = when (intent.dir) {
                                    BluetoothRemoteEngine.DpadDir.UP -> "UP"
                                    BluetoothRemoteEngine.DpadDir.DOWN -> "DOWN"
                                    BluetoothRemoteEngine.DpadDir.LEFT -> "LEFT"
                                    BluetoothRemoteEngine.DpadDir.RIGHT -> "RIGHT"
                                }
                                runDpadKey(dpadName)
                            } else {
                                val (filterCnt, contentCnt, cols) = when (activeTab) {
                                    GoogleTvTab.FOR_YOU -> Triple(4, nationalShelf.size, nationalShelf.size.coerceAtLeast(1))
                                    GoogleTvTab.LIVE_TV -> {
                                        val c = (screenCfg.screenWidthDp / uiFormTier.channelGridMinDp).coerceAtLeast(2)
                                        Triple(liveTvGroups.size, filteredLiveTvChannels.size, c)
                                    }
                                    GoogleTvTab.MOVIES_CAST -> {
                                        val mMin = when (uiFormTier) {
                                            UiFormTier.LARGE_TABLET -> 172
                                            UiFormTier.COMPACT_LANDSCAPE -> 148
                                            UiFormTier.PHONE_PORTRAIT -> 136
                                            UiFormTier.COVER_SQUARE -> 124
                                        }
                                        val c = (screenCfg.screenWidthDp / mMin).coerceAtLeast(2)
                                        Triple(
                                            com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.entries.size,
                                            currentTabMovies.size.coerceAtLeast(1),
                                            c
                                        )
                                    }
                                    GoogleTvTab.APPS -> {
                                        val c = (screenCfg.screenWidthDp / uiFormTier.appGridMinDp).coerceAtLeast(3)
                                        Triple(0, installedApps.size, c)
                                    }
                                    GoogleTvTab.REMOTE -> Triple(0, 1, 1)
                                }
                                val next = BluetoothRemoteEngine.stepCursor(
                                    dir = intent.dir,
                                    topNavCount = 6,
                                    filterCount = filterCnt,
                                    contentCount = contentCnt,
                                    gridColumns = cols
                                )
                                if (next.zone == BluetoothRemoteEngine.ZONE_TOP_NAV && next.topNavIndex in 0..4) {
                                    GoogleTvTab.entries.getOrNull(next.topNavIndex)?.let { newTab ->
                                        if (activeTab != newTab) activeTab = newTab
                                    }
                                }
                            }
                        }
                        is BluetoothRemoteEngine.RemoteKeyIntent.ConfirmShort -> {
                            if (digitBuffer.isNotEmpty()) {
                                val num = digitBuffer.toIntOrNull() ?: 0
                                digitBuffer = ""
                                tuneChannelByNumberNow(num)
                                return@registerRemoteIntentHandler
                            }
                            val cur = BluetoothRemoteEngine.cursorFlow.value
                            if (!cur.cursorVisible) {
                                BluetoothRemoteEngine.revealCursorAndSync(visible = true)
                                return@registerRemoteIntentHandler
                            }
                            if (cur.zone == BluetoothRemoteEngine.ZONE_TOP_NAV) {
                                if (cur.topNavIndex == 5) {
                                    showProjectionPanel = true
                                } else {
                                    GoogleTvTab.entries.getOrNull(cur.topNavIndex)?.let { activeTab = it }
                                }
                                return@registerRemoteIntentHandler
                            }
                            when (activeTab) {
                                GoogleTvTab.FOR_YOU -> {
                                    if (cur.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW) {
                                        when (cur.filterIndex) {
                                            0 -> activeTab = GoogleTvTab.LIVE_TV
                                            1 -> {
                                                activeMovieCategory = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW
                                                activeTab = GoogleTvTab.MOVIES_CAST
                                            }
                                            2 -> openRealYouTubeNow()
                                            3 -> showProjectionPanel = true
                                        }
                                    } else {
                                        nationalShelf.getOrNull(cur.contentIndex)?.let { playChannelCardSmart(it) }
                                    }
                                }
                                GoogleTvTab.LIVE_TV -> {
                                    if (cur.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW) {
                                        liveTvGroups.getOrNull(cur.filterIndex)?.let { liveTvSelectedGroup = it }
                                    } else {
                                        filteredLiveTvChannels.getOrNull(cur.contentIndex)?.let { ch ->
                                            playChannelCardSmart(
                                                QuickChannelCard(
                                                    id = ch.id,
                                                    badge = ch.group,
                                                    title = ch.title,
                                                    subtitle = ch.group,
                                                    gradientStart = Color(0xFF1D4ED8),
                                                    gradientEnd = Color(0xFF0F172A),
                                                    command = ch.command,
                                                    streamUrl = ch.streamUrl
                                                )
                                            )
                                        }
                                    }
                                }
                                GoogleTvTab.MOVIES_CAST -> {
                                    remoteConfirmTick++
                                }
                                GoogleTvTab.APPS -> {
                                    installedApps.getOrNull(cur.contentIndex)?.let { handleTvAppSelection(it) }
                                }
                                GoogleTvTab.REMOTE -> {
                                    runDpadKey("CENTER")
                                }
                            }
                        }
                    }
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
                        command = ch.command,
                        streamUrl = ch.streamUrl
                    )
                }
            }

            // ================= NỘI DUNG CHÍNH THEO 5 TAB CHUẨN GOOGLE TV HOẶC BÀN CHIA ĐA CỬA SỔ MULTI-TV =================
            if (showMultiTvGridMode && savedTvWorkspaces.isNotEmpty()) {
                MultiTvSplitWindowsGrid(
                    workspaces = savedTvWorkspaces,
                    phoneLanIp = phoneLanIpForDock,
                    onFocusFullSingleTv = { ip, name -> selectTvTarget(ip, name) },
                    onSpawnAndroidAppWindow = { ip, name ->
                        PerTvWorkspaceEngine.launchDedicatedTvAppWindow(context, ip, name)
                    },
                    onPinHomeShortcut = { ip, name ->
                        val ok = PerTvWorkspaceEngine.requestPinTvWindowShortcutToHome(context, ip, name)
                        statusBanner = if (ok) "📌 Đã gửi yêu cầu ghim cửa sổ $name ra Màn hình chính!" else "⚠️ Launcher chưa hỗ trợ ghim nhanh"
                        Toast.makeText(context, statusBanner, Toast.LENGTH_SHORT).show()
                    },
                    onSendExplicitTvCommand = { ip, name, cmd ->
                        scope.launch {
                            statusBanner = "⚡ [$name] Đang thực thi: $cmd..."
                            val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(
                                context = context,
                                command = cmd,
                                explicitTargetIp = ip,
                                explicitTargetName = name
                            )
                            statusBanner = msg
                            val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                            knownTvsStatus = polled
                            PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, activeTargetIp, activeTvLive.title)
                        }
                    },
                    onProjectHomeToTv = { ip, name ->
                        scope.launch {
                            val (_, msg) = DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(
                                context = context,
                                silentIfBusy = false,
                                explicitTargetIp = ip
                            )
                            statusBanner = msg
                        }
                    },
                    onOpenYouTubeOnTv = { ip, name ->
                        scope.launch {
                            val (_, msg) = WirelessTvCastEngine.openAppOnActiveTv(
                                context = context,
                                targetPkgOrName = "youtube",
                                appLabel = "YouTube TV",
                                explicitTargetIp = ip,
                                explicitTargetName = name
                            )
                            statusBanner = msg
                        }
                    },
                    onPowerToggleTv = { ip, name ->
                        scope.launch {
                            val isOnlineNow = savedTvWorkspaces.firstOrNull { it.tvIp == ip }?.reachable == true ||
                                knownTvsStatus.firstOrNull { it.ip == ip }?.reachable == true
                            if (!isOnlineNow) {
                                statusBanner = "🟢 Đang đánh thức $name ($ip)..."
                                val msg = CecAndTvControlBridge.powerTv(context, true, explicitTargetIp = ip, explicitTargetName = name)
                                statusBanner = msg
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            } else {
                                statusBanner = "🔴 Đang tắt riêng $name ($ip)..."
                                val (_, msg) = WirelessTvCastEngine.powerOffTargetTvOrBox(
                                    context = context,
                                    targetIp = ip,
                                    targetName = name,
                                    cascadeCompanionTvs = false
                                )
                                statusBanner = msg
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            }
                            val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                            knownTvsStatus = polled
                            PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, activeTargetIp, activeTvLive.title)
                        }
                    },
                    onPowerWakeTv = { ip, name ->
                        scope.launch {
                            statusBanner = "🟢 Đang đánh thức $name ($ip)..."
                            val msg = CecAndTvControlBridge.powerTv(context, true, explicitTargetIp = ip, explicitTargetName = name)
                            statusBanner = msg
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                            knownTvsStatus = polled
                            PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, activeTargetIp, activeTvLive.title)
                        }
                    },
                    onPlayLiveFootballOnTv = { ip, name ->
                        scope.launch {
                            statusBanner = "⚽ [$name] Đang mở Trực Tiếp Đá Banh..."
                            val snap = DuyTvLiveSyncEngine.fetchLiveHub(context)
                            val match = snap.liveMatches.firstOrNull { it.isLive } ?: snap.liveMatches.firstOrNull()
                            val (_, msg) = if (match != null) {
                                DuyTvLiveSyncEngine.castFootballMatchWithFailover(context, match, ip, name)
                            } else {
                                WirelessTvCastEngine.sendCommandToActiveTv(context, "mở vtv5", explicitTargetIp = ip, explicitTargetName = name)
                            }
                            statusBanner = msg
                            val polled = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                            knownTvsStatus = polled
                            PerTvWorkspaceEngine.syncFromPolledTvs(context, polled, activeTargetIp, activeTvLive.title)
                        }
                    }
                )
            } else perTvStateHolder.SaveableStateProvider(activeTargetIp) {
            when (activeTab) {
                GoogleTvTab.FOR_YOU -> {
                    TvBoxLauncherContent(
                        uiFormTier = uiFormTier,
                        activeTargetIp = activeTargetIp,
                        activeTargetName = activeTargetName,
                        knownTvs = knownTvsStatus,
                        sessionLocked = sessionLocked,
                        previousChannelTitle = previousChannelByIp[activeTargetIp].orEmpty(),
                        privateListeningActive = privateListeningActive,
                        externalTv = externalTv,
                        platformBadge = platform.shortBadge,
                        isTargetReachable = isActiveTargetReachable,
                        activeTvLive = activeTvLive,
                        installedApps = installedApps,
                        nationalChannels = nationalShelf,
                        sctvRegionalChannels = sctvAndRegionalShelf,
                        totalChannelCount = tvChannelsCatalog.size,
                        homeMovies = homePreviewMovies,
                        homeMoviesLoading = homeMoviesLoading,
                        liveHubSnapshot = liveHubSnapshot,
                        onSelectTvQuick = selectTvTarget,
                        onRecallPreviousChannel = {
                            scope.launch {
                                val (_, msg) = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.recallPreviousChannel(context)
                                statusBanner = msg
                            }
                        },
                        onTogglePrivateListening = {
                            scope.launch {
                                val (_, msg) = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.togglePrivateListening(context)
                                statusBanner = msg
                            }
                        },
                        onOpenTimerPanel = { showTimerPanel = true },
                        onOpenMovieCategory = { cat ->
                            activeMovieCategory = cat
                            activeTab = GoogleTvTab.MOVIES_CAST
                        },
                        onQuickClickHomeMovie = { movie ->
                            if (movie.isSeries) {
                                activeMovieCategory = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory.SERIES
                                activeTab = GoogleTvTab.MOVIES_CAST
                            } else {
                                scope.launch {
                                    statusBanner = "🎬 Đang mở phim \"${movie.title}\"..."
                                    val detail = com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.fetchMovieDetail(movie.slug, movie.source)
                                    val ep = detail?.firstPlayableEpisode()?.second
                                    if (ep != null) {
                                        castMovieHlsToTv("🎬 ${movie.title}", ep.m3u8Url)
                                    } else {
                                        activeTab = GoogleTvTab.MOVIES_CAST
                                    }
                                }
                            }
                        },
                        onResumeWatching = { cw ->
                            dispatchWithTvChoice(cw.title) { _, _ ->
                                val (_, msg) = DuyTvLiveSyncEngine.resumeContinueWatchingOnTv(context, cw)
                                msg
                            }
                        },
                        onPlayFootballMatch = { fb ->
                            dispatchWithTvChoice("${fb.homeTeam} vs ${fb.awayTeam}") { ip, name ->
                                val (_, msg) = DuyTvLiveSyncEngine.castFootballMatchWithFailover(
                                    context = context,
                                    match = fb,
                                    explicitTargetIp = ip.takeIf { it != WirelessTvCastEngine.LOCAL_HOST_IP },
                                    explicitTargetName = name
                                )
                                msg
                            }
                        },
                        onRefreshLiveHub = {
                            scope.launch {
                                liveHubSnapshot = DuyTvLiveSyncEngine.fetchLiveHub(context, forceRefresh = true)
                                statusBanner = "🔄 Đã đồng bộ Xem tiếp & Lịch bóng đá trực tiếp!"
                            }
                        },
                        onOpenTargetSelector = { showWirelessPanel = true },
                        onOpenProjectionPanel = { showProjectionPanel = true },
                        isProjectingToTv = isPresentationMounted || isZeroAppMenuOnTv,
                        cursorState = tvCursor,
                        onOpenRealYouTube = openRealYouTubeNow,
                        onLaunchApp = handleTvAppSelection,
                        onOpenAllApps = { activeTab = GoogleTvTab.APPS },
                        onOpenLiveTab = { activeTab = GoogleTvTab.LIVE_TV },
                        onSelectChannel = playChannelCardSmart
                    )
                }
                GoogleTvTab.LIVE_TV -> {
                    GoogleTvLiveChannelsTab(
                        uiFormTier = uiFormTier,
                        targetTvName = if (externalTv != null && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP) "Tivi USB-HDMI" else activeTargetName,
                        channels = tvChannelsCatalog,
                        selectedGroup = liveTvSelectedGroup,
                        onSelectGroup = { liveTvSelectedGroup = it },
                        cursorState = tvCursor,
                        onPickChannel = { ch ->
                            playChannelCardSmart(
                                QuickChannelCard(
                                    id = ch.id,
                                    badge = ch.group,
                                    title = ch.title,
                                    subtitle = ch.group,
                                    gradientStart = Color(0xFF1D4ED8),
                                    gradientEnd = Color(0xFF0F172A),
                                    command = ch.command,
                                    streamUrl = ch.streamUrl
                                )
                            )
                        },
                        onSearchVisibilityChange = { isSearchingText = it },
                        onCommand = runRemoteCmd
                    )
                }
                GoogleTvTab.MOVIES_CAST -> {
                    val movieGridMinDp = when (uiFormTier) {
                        UiFormTier.LARGE_TABLET -> 172
                        UiFormTier.COMPACT_LANDSCAPE -> 148
                        UiFormTier.PHONE_PORTRAIT -> 136
                        UiFormTier.COVER_SQUARE -> 114
                    }
                    val moviePosterHeightDp = when (uiFormTier) {
                        UiFormTier.LARGE_TABLET -> 224
                        UiFormTier.COMPACT_LANDSCAPE -> 184
                        UiFormTier.PHONE_PORTRAIT -> 204
                        UiFormTier.COVER_SQUARE -> 146
                    }
                    GoogleTvNativeMoviesTab(
                        targetTvName = if (externalTv != null && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP) "Tivi USB-HDMI" else activeTargetName,
                        gridMinWidthDp = movieGridMinDp,
                        posterHeightDp = moviePosterHeightDp,
                        selectedCategory = activeMovieCategory,
                        cursorState = tvCursor,
                        remoteConfirmTick = remoteConfirmTick,
                        onMoviesLoaded = { loaded -> currentTabMovies = loaded },
                        onSearchBarVisibilityChange = { isSearchingText = it },
                        onSelectCategory = { activeMovieCategory = it },
                        onVoiceSearchRequest = { deliverQuery ->
                            VoiceAntiNoiseBridge.startVietnameseVoiceCapture(
                                context = context,
                                scope = scope,
                                onStatus = { s -> statusBanner = s },
                                onTranscript = { spoken ->
                                    val clean = DuyAiBrainEngine.stripWakeWord(spoken, wakeName)
                                        .replace(Regex("""^(?:tìm phim|mở phim|xem phim)\s+""", RegexOption.IGNORE_CASE), "")
                                        .trim()
                                    if (clean.isNotEmpty()) deliverQuery(clean)
                                }
                            )
                        },
                        onCastMovieStream = castMovieHlsToTv,
                        onStatusMessage = { msg -> statusBanner = msg }
                    )
                }
                GoogleTvTab.APPS -> {
                    GoogleTvAppsGridTab(
                        uiFormTier = uiFormTier,
                        apps = installedApps,
                        cursorState = tvCursor,
                        targetLabel = when {
                            externalTv != null && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP ->
                                "Tivi USB-HDMI (${externalTv!!.resolutionLabel()})"
                            activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP -> activeTargetName
                            else -> "Máy này"
                        },
                        onSearchVisibilityChange = { isSearchingText = it },
                        onLaunchApp = handleTvAppSelection
                    )
                }
                GoogleTvTab.REMOTE -> {
                    SmartTvRemoteContent(
                        uiFormTier = uiFormTier,
                        wakeName = wakeName,
                        isMuted = isMuted,
                        previousChannelTitle = previousChannelByIp[activeTargetIp].orEmpty(),
                        isAtvPaired = AtvRemoteV2Client.isPaired(context, activeTargetIp),
                        onCommand = runRemoteCmd,
                        onDpad = runDpadKey,
                        onToggleMute = {
                            val targetMute = !isMuted
                            isMuted = targetMute
                            runRemoteCmd(if (targetMute) "tắt tiếng" else "bật tiếng")
                        },
                        onRecallPrevChannel = {
                            scope.launch {
                                val (_, msg) = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.recallPreviousChannel(context)
                                statusBanner = msg
                            }
                        },
                        onOpenTimers = { showTimerPanel = true },
                        onOpenTv = { activeTab = GoogleTvTab.LIVE_TV },
                        onOpenMovies = { activeTab = GoogleTvTab.MOVIES_CAST },
                        onOpenYouTube = openRealYouTubeNow,
                        onOpenAtvPinPairing = { showAtvPinPanel = true },
                        onVoice = startVoiceCommand
                    )
                }
            }
            }
        }

        // Sharp / SHIELD 0–9 Channel Dialer OSD (kèm tên đài xem trước & chốt tức thì khi bấm OK)
        if (digitBuffer.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .background(Color(0xF0020617), RoundedCornerShape(14.dp))
                    .border(2.dp, Color(0xFF00E676), RoundedCornerShape(14.dp))
                    .padding(horizontal = 20.dp, vertical = 10.dp)
            ) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = "📺 KÊNH #$digitBuffer",
                        color = Color(0xFF00E676),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Black,
                        fontFamily = FontFamily.Monospace
                    )
                    if (digitPreviewCh.isNotBlank()) {
                        Text(
                            text = "▶ $digitPreviewCh (Bấm OK mở ngay)",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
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
                        val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(
                            context = context,
                            command = ch.command,
                            directFallbackStreamUrl = ch.streamUrl,
                            directFallbackTitle = ch.title
                        )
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

        // Cài Đặt TV Box Toàn Diện (gom toàn bộ Pin/Quạt/USB/OLED/CEC/AI + Tự nối TV + Tự tắt khi ngắt truyền)
        if (showSettingsPanel) {
            DuyBoxSettingsOverlay(
                telemetryBadge = "${telemetry.summaryBadge()} · ${platform.shortBadge}",
                liveFeedbackMessage = settingsFeedbackBanner,
                autoConnectTvOn = autoConnectTv,
                powerOffOnDisconnectOn = powerOffOnDisconnect,
                continuousVoiceOn = continuousWifiVoice,
                usbTetherOn = usbTetherOn,
                usbTetherBusy = usbTetherBusy,
                autoUsbOnPlugOn = autoUsbOnPlug,
                hasExternalTv = externalTv != null,
                initialOverscan = overscan,
                initialWakeName = wakeName,
                onToggleAutoConnectTv = toggleAutoConnectTv,
                onTogglePowerOffOnDisconnect = { enabled ->
                    powerOffOnDisconnect = enabled
                    WirelessTvCastEngine.setPowerOffOnDisconnectEnabled(context, enabled)
                    val msg = if (enabled) {
                        "🔴 Đã BẬT: Khi ngắt đường truyền sẽ tự động Tắt Tivi & Tắt Box!"
                    } else {
                        "⚪ Đã TẮT tự tắt Tivi khi ngắt đường truyền (giữ Tivi vẫn sáng)"
                    }
                    statusBanner = msg
                    settingsFeedbackBanner = msg
                },
                onToggleContinuousVoice = { enabled ->
                    continuousWifiVoice = enabled
                    VoiceAntiNoiseBridge.setContinuousWifiVoiceEnabled(context, enabled)
                    VoiceAntiNoiseBridge.setStandby24x7Armed(context, enabled)
                    DuyBoxCastSessionService.syncWithActiveSession(context)
                    VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(context)
                    val msg = if (enabled) "🤫 Đã BẬT trực 24/24 chờ gọi \"$wakeName ơi\" (kể cả khi tắt màn hình)!" else "⏸️ Đã TẮT trực 24/24 chờ đánh thức ngầm"
                    statusBanner = msg
                    settingsFeedbackBanner = msg
                },
                onToggleUsbTether = triggerUsbTetherToggle,
                onToggleAutoUsbOnPlug = { enabled ->
                    autoUsbOnPlug = enabled
                    DuyBoxHardwareCore.setAutoUsbShareOnPlugEnabled(context, enabled)
                    val msg = if (enabled) {
                        "🔌 Đã BẬT mặc định tự chia sẻ USB khi cắm cáp"
                    } else {
                        "⚪ Đã TẮT tự chia sẻ USB khi cắm cáp (chỉ bật khi anh bấm nút USB)"
                    }
                    statusBanner = msg
                    settingsFeedbackBanner = msg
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
                    showGeminiPanel = true
                },
                onOpenPowerExit = {
                    showSettingsPanel = false
                    showPowerExitPanel = true
                },
                onOpenAtvPinPairing = {
                    showSettingsPanel = false
                    showAtvPinPanel = true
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
                    VoiceAntiNoiseBridge.setStandby24x7Armed(context, enabled)
                    DuyBoxCastSessionService.syncWithActiveSession(context)
                    VoiceAntiNoiseBridge.syncGlobalContinuousVoiceLoop(context)
                    statusBanner = if (enabled) "🟢 Đã bật Trực 24/24 \"$wakeName ơi\" (kể cả khi tắt màn hình)" else "⏸️ Đã tắt Trực 24/24 liên tục"
                },
                onTriggerVoiceNow = startVoiceCommand,
                onSelectTarget = { ip, name, dlnaUrl ->
                    if (dlnaUrl != null) {
                        WirelessTvCastEngine.setActiveTarget(context, ip, name, dlnaUrl, lockCurrentSession = true)
                    }
                    selectTvTarget(ip, name)
                },
                onFeedback = { msg -> statusBanner = msg },
                onClose = { showWirelessPanel = false }
            )
        }

        // Bảng Điều Khiển Nguồn Trực Quan: Tắt Tivi / Tắt Box & Thoát App + Ngắt Truyền Tự Tắt Tivi
        if (showPowerExitPanel) {
            PowerAndExitOverlay(
                activeTargetName = activeTargetName,
                activeTargetIp = activeTargetIp,
                isWifiTarget = activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP,
                powerOffOnDisconnect = powerOffOnDisconnect,
                isBusy = powerExitBusy,
                onShutdownTvAndExitApp = { executePowerOrExit(true, true) },
                onShutdownTvOnly = { executePowerOrExit(true, false) },
                onWakeTvOnly = {
                    scope.launch {
                        statusBanner = "⚡ Đang đánh thức $activeTargetName..."
                        val msg = CecAndTvControlBridge.powerTv(context, true)
                        nextPowerToggleOn = false
                        statusBanner = msg
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        showPowerExitPanel = false
                        knownTvsStatus = WirelessTvCastEngine.pollKnownTvsQuickStatus(context)
                        activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
                    }
                },
                onExitAppOnly = { executePowerOrExit(false, true) },
                onTogglePowerOffOnDisconnect = { enabled ->
                    powerOffOnDisconnect = enabled
                    WirelessTvCastEngine.setPowerOffOnDisconnectEnabled(context, enabled)
                },
                onClose = { if (!powerExitBusy) showPowerExitPanel = false }
            )
        }

        // Bảng Hướng Dẫn 1 Chạm Mở KernelSU / Cài Đặt Chia Sẻ USB (hiện nổi trên mọi lớp phủ, KHÔNG BAO GIỜ bị ẩn dưới nền!)
        val activeUsbPrompt = usbRootPrompt
        if (activeUsbPrompt != null) {
            UsbShareAssistOverlay(
                prompt = activeUsbPrompt,
                onOpenKernelSu = {
                    usbRootPrompt = null
                    if (!DuyBoxHardwareCore.openRootManagerForGrant(context)) {
                        Toast.makeText(context, "Không tìm thấy ứng dụng KernelSU/Magisk", Toast.LENGTH_SHORT).show()
                    }
                },
                onOpenSamsungTether = {
                    usbRootPrompt = null
                    DuyBoxHardwareCore.openSystemTetherSettings(context)
                },
                onOpenAirplaneSettings = {
                    usbRootPrompt = null
                    DuyBoxHardwareCore.openAirplaneModeSettings(context)
                },
                onClose = { usbRootPrompt = null }
            )
        }

        if (showGeminiPanel) {
            PhoneGeminiCoPilotOverlay(
                targetTvName = activeTargetName,
                nowPlayingTitle = activeTvLive.title,
                onFeedback = { msg -> statusBanner = msg },
                onOpenMemoryPanel = {
                    showGeminiPanel = false
                    showAiPanel = true
                },
                onClose = { showGeminiPanel = false }
            )
        }

        if (geminiSuggestions.isNotEmpty()) {
            GeminiSharedSuggestionsOverlay(
                suggestions = geminiSuggestions,
                targetTvName = activeTargetName,
                onPickSuggestion = { picked ->
                    PhoneGeminiBridgeEngine.clearSharedSuggestions()
                    scope.launch {
                        val msg = VoiceAntiNoiseBridge.executeGeminiSuggestionOnTv(context, picked)
                        statusBanner = msg
                        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                    }
                },
                onClose = { PhoneGeminiBridgeEngine.clearSharedSuggestions() }
            )
        }

        if (showTimerPanel) {
            DualSleepWakeTimerOverlay(
                targetTvName = activeTargetName,
                sleepRemainingSec = sleepRemainingSec,
                wakeRemainingSec = wakeRemainingSec,
                wakeChannelLabel = wakeChannelLabel,
                onArmSleepMinutes = { mins ->
                    statusBanner = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.armSleepTimer(context, mins)
                },
                onArmWakeMinutes = { mins, chCmd, chLabel ->
                    statusBanner = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.armWakeTimerMinutes(context, mins, chCmd, chLabel)
                },
                onArmWakeClock = { hr, mn, chCmd, chLabel ->
                    statusBanner = com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.armWakeTimerAtClock(context, hr, mn, chCmd, chLabel)
                },
                onClose = { showTimerPanel = false }
            )
        }

        if (showProjectionPanel) {
            TvBoxProjectionAndRemoteOverlay(
                targetTvName = activeTargetName,
                isWifiTvSelected = activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP,
                isPresentation60fpsActive = isPresentationMounted,
                isZeroAppMenuOnTv = isZeroAppMenuOnTv,
                connectedRemotes = connectedRemotes,
                onProjectZeroAppDashboardNow = {
                    showProjectionPanel = false
                    triggerZeroAppDashboardProjection()
                },
                onOpenWirelessDisplay60fps = {
                    showProjectionPanel = false
                    statusBanner = WirelessTvCastEngine.openSystemWirelessCastOrSmartView(context)
                },
                onEnableOledBlackoutTrackpad = {
                    showProjectionPanel = false
                    (context as? ComponentActivity)?.let { act ->
                        DuyBoxTvPresentationEngine.setOledBlackoutRemoteMode(act, true)
                    }
                },
                onOpenBluetoothRemotePairing = {
                    showProjectionPanel = false
                    statusBanner = BluetoothRemoteEngine.openBluetoothPairingSettings(context)
                },
                onClose = { showProjectionPanel = false }
            )
        }

        if (showAtvPinPanel) {
            AtvPinPairingOverlay(
                targetIp = activeTargetIp,
                targetName = activeTargetName,
                onPairedStatusChanged = { msg -> statusBanner = msg },
                onClose = { showAtvPinPanel = false }
            )
        }

        // Thẻ Trợ Lý Giọng Nói Trực Tiếp Nổi Bật Chuẩn DuyTV (Sóng âm động + Lời đang nghe + Phản hồi tức thì!)
        VoiceAssistantLiveOverlay(
            state = voiceOverlayState,
            onDismiss = {
                cancelVoice?.invoke()
                isManualVoiceActive = false
                VoiceAntiNoiseBridge.dismissLiveOverlay()
            }
        )
        // Màn Đen Thuần OLED 0.0W Trên Điện Thoại Khi Đang Nối Tivi (Chống chạm nhầm 1 chạm · Chạm Đúp 2 Lần <=450ms Để Mở Lại!)
        if (isOledBlackout && !isExternalTvWindow) {
            LaunchedEffect(showOledSingleTapHint) {
                if (showOledSingleTapHint) {
                    delay(1800L)
                    showOledSingleTapHint = false
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        val now = System.currentTimeMillis()
                        if (now - lastOledWakeTapMs <= 650L) {
                            lastOledWakeTapMs = 0L
                            showOledSingleTapHint = false
                            lastUserTouchMs = now
                            (context as? ComponentActivity)?.let { act ->
                                DuyBoxTvPresentationEngine.setOledBlackoutRemoteMode(act, false)
                            }
                        } else {
                            lastOledWakeTapMs = now
                            showOledSingleTapHint = true
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                if (showOledSingleTapHint) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text("📺 Đang kết nối $activeTargetName · Giọng nói \"$wakeName ơi\" hoạt động 100%", color = Color(0xFF475569), fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        Text("👆 Chạm đúp 2 lần liên tiếp để bật sáng lại màn hình điện thoại", color = Color(0xFF38BDF8), fontSize = 11.sp)
                    }
                }
            }
        }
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
    powerOffOnDisconnect: Boolean,
    showUsbTetherPill: Boolean,
    usbTetherOn: Boolean,
    usbTetherBusy: Boolean,
    onSelectTarget: (String, String) -> Unit,
    onToggleAutoConnect: () -> Unit,
    onDisconnectSession: () -> Unit,
    onToggleUsbTether: () -> Unit,
    onScanMore: () -> Unit,
    onOpenPowerMenu: () -> Unit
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
        val prioritizedTvs = knownTvs.sortedWith(
            compareByDescending<WirelessTvCastEngine.LinkedTvQuickStatus> { sessionLocked && it.ip == activeTargetIp }
                .thenByDescending { it.reachable }
        )
        prioritizedTvs.firstOrNull { (sessionLocked && it.ip == activeTargetIp) || it.reachable }?.let { firstTv ->
            val selected = sessionLocked && activeTargetIp == firstTv.ip
            val dot = if (firstTv.reachable) "🟢" else "⚪"
            val label = "${if (selected) "✓ " else ""}$dot ${firstTv.friendlyName}"
            val bg = when {
                selected && firstTv.reachable -> Color(0xFF15803D)
                selected -> Color(0xFFB45309)
                else -> Color(0xFF172033)
            }
            val border = when {
                selected && firstTv.reachable -> Color(0xFF4ADE80)
                selected -> Color(0xFFFBBF24)
                else -> Color(0x6638BDF8)
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(bg)
                    .border(if (selected) 1.5.dp else 1.dp, border, RoundedCornerShape(999.dp))
                    .clickable { onSelectTarget(firstTv.ip, firstTv.friendlyName) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        if (activeTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP && sessionLocked) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (powerOffOnDisconnect) Color(0xFF991B1B) else Color(0xFF334155))
                    .border(1.dp, if (powerOffOnDisconnect) Color(0xFFF87171) else Color(0x6694A3B8), RoundedCornerShape(999.dp))
                    .clickable(onClick = onDisconnectSession)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = if (powerOffOnDisconnect) "🔌 Ngắt & Tắt TV" else "🔌 Ngắt truyền",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1
                )
            }
        }
        // Nút 1 chạm Bật / Tắt Chia Sẻ Dữ Liệu USB ngay mặt tiền (ẩn tự động trên Máy Tính Bảng Wi-Fi không có modem SIM di động!)
        if (showUsbTetherPill) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        when {
                            usbTetherBusy -> Color(0xFF92400E)
                            usbTetherOn -> Color(0xFF0369A1)
                            else -> Color(0xFF1E293B)
                        }
                    )
                    .border(
                        1.dp,
                        if (usbTetherOn) Color(0xFF38BDF8) else Color(0x5564748B),
                        RoundedCornerShape(999.dp)
                    )
                    .clickable(onClick = onToggleUsbTether)
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(
                    text = when {
                        usbTetherBusy -> "⏳ USB..."
                        usbTetherOn -> "🌐 USB: BẬT"
                        else -> "🔌 USB: TẮT"
                    },
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
        val firstIp = prioritizedTvs.firstOrNull { (sessionLocked && it.ip == activeTargetIp) || it.reachable }?.ip
        prioritizedTvs.filter { it.ip != firstIp }.forEach { tv ->
            val selected = sessionLocked && activeTargetIp == tv.ip
            val dot = if (tv.reachable) "🟢" else "⚪"
            val label = "${if (selected) "✓ " else ""}$dot ${tv.friendlyName}"
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(if (selected) Color(0xFF15803D) else Color(0xFF172033))
                    .border(1.dp, if (tv.reachable) Color(0x6638BDF8) else Color(0x3364748B), RoundedCornerShape(999.dp))
                    .clickable { onSelectTarget(tv.ip, tv.friendlyName) }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            ) {
                Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        val localSel = sessionLocked && activeTargetIp == WirelessTvCastEngine.LOCAL_HOST_IP
        TargetChip(
            label = if (localSel) "✓ 📱 Máy này" else "📱 Máy này",
            selected = localSel,
            onClick = { onSelectTarget(WirelessTvCastEngine.LOCAL_HOST_IP, "Máy này") }
        )
        TargetChip("🔍 Đổi / Quét TV", false, onScanMore)
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0xFFB91C1C))
                .border(1.dp, Color(0xFFFCA5A5), RoundedCornerShape(999.dp))
                .clickable(onClick = onOpenPowerMenu)
                .padding(horizontal = 11.dp, vertical = 6.dp)
        ) {
            Text("🔴 Tắt TV & App", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        }
    }
}

// ==================== CHẾ ĐỘ 1: GIAO DIỆN TV BOX THỰC THỤ (GOOGLE TV / SHIELD / APPLE TV) ====================

@Composable
private fun TvBoxLauncherContent(
    uiFormTier: UiFormTier,
    activeTargetIp: String,
    activeTargetName: String,
    knownTvs: List<WirelessTvCastEngine.LinkedTvQuickStatus>,
    sessionLocked: Boolean,
    previousChannelTitle: String,
    privateListeningActive: Boolean,
    externalTv: UniversalDisplayEngine.ExternalDisplayInfo?,
    platformBadge: String,
    isTargetReachable: Boolean,
    activeTvLive: CecAndTvControlBridge.DuyTvLiveStatus,
    installedApps: List<InstalledTvAppsCatalog.TvAppEntry>,
    nationalChannels: List<QuickChannelCard>,
    sctvRegionalChannels: List<QuickChannelCard>,
    totalChannelCount: Int,
    homeMovies: List<com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieSummary>,
    homeMoviesLoading: Boolean,
    liveHubSnapshot: DuyTvLiveSyncEngine.LiveHubSnapshot,
    onSelectTvQuick: (String, String) -> Unit,
    onRecallPreviousChannel: () -> Unit,
    onTogglePrivateListening: () -> Unit,
    onOpenTimerPanel: () -> Unit,
    onOpenMovieCategory: (com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieCategory) -> Unit,
    onQuickClickHomeMovie: (com.duytv.duybox.engine.DuyBoxMovieCatalogEngine.MovieSummary) -> Unit,
    onResumeWatching: (DuyTvLiveSyncEngine.ContinueWatchingEntry) -> Unit,
    onPlayFootballMatch: (DuyTvLiveSyncEngine.LiveFootballEntry) -> Unit,
    onRefreshLiveHub: () -> Unit,
    onOpenTargetSelector: () -> Unit,
    onOpenProjectionPanel: () -> Unit = {},
    isProjectingToTv: Boolean = false,
    cursorState: BluetoothRemoteEngine.TvCursorState = BluetoothRemoteEngine.TvCursorState(),
    onOpenRealYouTube: () -> Unit,
    onLaunchApp: (InstalledTvAppsCatalog.TvAppEntry) -> Unit,
    onOpenAllApps: () -> Unit,
    onOpenLiveTab: () -> Unit,
    onSelectChannel: (QuickChannelCard) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 0. KHUNG LUXURY SEASONAL & DAY-NIGHT CINEMA GLASS (Đồng hồ mảnh · Lịch Âm Dương Can Chi · Đếm ngược Lễ/Tết · Thời tiết thực tế · Đổi Cảnh Mùa)
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        DuyBoxLuxurySeasonalHeroCard(
            onRotateSeasonalWallpaperOnTv = {
                scope.launch {
                    val msg = DuyBoxTvPresentationEngine.rotateScenicWallpaper(context, activeTargetIp)
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }
            }
        )

        // 1. MA TRẬN ĐA TIVI ĐỘC LẬP (1 ĐIỆN THOẠI -> 2..4 TIVI SONG SONG) & KHÓA RIÊNG REMOTE BLUETOOTH CHO TỪNG TIVI!
        val lockedRooms by BluetoothRemoteEngine.lockedRoomsFlow.collectAsState()
        val pendingLearn by BluetoothRemoteEngine.pendingLearnFlow.collectAsState()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0x990F172A))
                .border(1.dp, if (pendingLearn != null) Color(0xFF00E5FF) else Color(0x3338BDF8), RoundedCornerShape(14.dp))
                .padding(horizontal = 11.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (pendingLearn != null) {
                        "🎯 HÃY BẤM 1 PHÍM BẤT KỲ TRÊN REMOTE BLUETOOTH ĐỂ KHÓA VÀO ${pendingLearn!!.tvName.uppercase()}..."
                    } else {
                        "📺 ĐA TIVI ĐỘC LẬP (${knownTvs.size} TV) · KHÓA TỪNG TIVI & REMOTE BLUETOOTH RIÊNG"
                    },
                    color = if (pendingLearn != null) Color(0xFF00E5FF) else Color(0xFF93C5FD),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (pendingLearn != null) {
                    SmallBtn("✕ Hủy gán") { BluetoothRemoteEngine.cancelLearnRemote() }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                knownTvs.forEach { tv ->
                    val sel = sessionLocked && activeTargetIp == tv.ip
                    val room = lockedRooms.firstOrNull { it.tvIp == tv.ip }
                    val dot = if (tv.reachable) "🟢" else "⚪"
                    val remTag = room?.lockedRemoteName?.takeIf { it.isNotBlank() }?.let { " · 🎮${it.take(10)}" }.orEmpty()
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (sel) Color(0xFF14532D) else if (room != null) Color(0xFF172554) else Color(0xFF1E293B))
                            .border(1.dp, if (sel) Color(0xFF4ADE80) else if (room != null) Color(0xFF38BDF8) else Color(0x4464748B), RoundedCornerShape(999.dp))
                            .clickable { onSelectTvQuick(tv.ip, tv.friendlyName) }
                            .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "${if (sel) "✓ " else ""}$dot ${tv.friendlyName}$remTag",
                            color = Color.White,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(Color(0xFF065F46))
                                .clickable {
                                    scope.launch {
                                        DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(
                                            context = context,
                                            silentIfBusy = false,
                                            explicitTargetIp = tv.ip
                                        )
                                    }
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = "📺 Chiếu",
                                color = Color.White,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (room?.lockedRemoteName?.isNotBlank() == true) Color(0xFF0369A1) else Color(0xFF334155))
                                .clickable {
                                    if (room?.lockedRemoteName?.isNotBlank() == true) {
                                        BluetoothRemoteEngine.unbindRemoteFromTv(context, tv.ip)
                                    } else {
                                        BluetoothRemoteEngine.armLearnRemoteForTv(context, tv.ip, tv.friendlyName)
                                        scope.launch {
                                            DuyBoxTvPresentationEngine.navigateHeadlessToHomeAndProject(
                                                context = context,
                                                silentIfBusy = true,
                                                explicitTargetIp = tv.ip
                                            )
                                        }
                                    }
                                }
                                .padding(horizontal = 7.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = if (room?.lockedRemoteName?.isNotBlank() == true) "🔒 Đổi" else "🔒 Khóa BT",
                                color = Color.White,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                    }
                }
                TargetChip(
                    label = if (previousChannelTitle.isNotBlank()) "↺ ${previousChannelTitle.take(10)}" else "↺ Kênh cũ",
                    selected = false,
                    onClick = onRecallPreviousChannel
                )
                TargetChip("⏰ Hẹn giờ", false, onOpenTimerPanel)
                TargetChip("🔍 Thêm TV", false, onOpenTargetSelector)
            }
        }

        // 2. KỆ TRUYỀN HÌNH QUỐC GIA & MIỀN NAM (VTV · HTV7 · HTV9 · THVL)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "📡 TRUYỀN HÌNH VTV · HTV7 · HTV9 · THVL",
                    color = Color(0xFFE2E8F0),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                Text(
                    text = "Tất cả $totalChannelCount kênh →",
                    color = Color(0xFF4ADE80),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.clickable(onClick = onOpenLiveTab)
                )
            }
            val homeChannelsRowState = rememberLazyListState()
            LaunchedEffect(cursorState.zone, cursorState.contentIndex, nationalChannels.size) {
                if (cursorState.cursorVisible &&
                    cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT &&
                    cursorState.contentIndex in nationalChannels.indices
                ) {
                    runCatching { homeChannelsRowState.animateScrollToItem(cursorState.contentIndex) }
                }
            }
            LazyRow(
                state = homeChannelsRowState,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                itemsIndexed(nationalChannels, key = { _, it -> it.id }) { idx, card ->
                    val remFocused = cursorState.cursorVisible &&
                        cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT &&
                        cursorState.contentIndex == idx
                    ChannelPosterTile(
                        card = card,
                        uiFormTier = uiFormTier,
                        isRemoteFocused = remFocused,
                        onClick = { onSelectChannel(card) }
                    )
                }
            }
        }

        // 3. KỆ KHO PHIM THẬT (POSTER MỚI CẬP NHẬT · PHIM CHIẾU RẠP · PHIM LẺ · PHIM BỘ)
        HomeMoviesPreviewShelf(
            movies = homeMovies,
            loading = homeMoviesLoading,
            posterWidthDp = if (uiFormTier == UiFormTier.LARGE_TABLET) 144 else 118,
            onOpenMovieCategory = onOpenMovieCategory,
            onClickMovie = onQuickClickHomeMovie
        )

        // 4. LỊCH BÓNG ĐÁ TRỰC TIẾP & XEM TIẾP
        ContinueWatchingAndLiveFootballSection(
            snapshot = liveHubSnapshot,
            targetTvName = activeTargetName,
            onResumeMovie = onResumeWatching,
            onPlayFootballMatch = onPlayFootballMatch,
            onRefreshHub = onRefreshLiveHub
        )

        // 5. KỆ SCTV CÁP & ĐÀI ĐỊA PHƯƠNG
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("📺 TRUYỀN HÌNH CÁP SCTV & ĐÀI ĐỊA PHƯƠNG", color = Color(0xFFE2E8F0), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(sctvRegionalChannels, key = { it.id }) { card ->
                    ChannelPosterTile(card = card, uiFormTier = uiFormTier, onClick = { onSelectChannel(card) })
                }
            }
        }

        // 6. HÀNG ỨNG DỤNG NHANH
        if (installedApps.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "⊞ ỨNG DỤNG (${installedApps.size})",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                    )
                    Text(
                        text = "Xem tất cả →",
                        color = Color(0xFF38BDF8),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.clickable(onClick = onOpenAllApps)
                    )
                }
                val maxQuickApps = if (uiFormTier == UiFormTier.LARGE_TABLET) 14 else 10
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(installedApps.take(maxQuickApps), key = { it.packageName }) { app ->
                        AppDockTile(app = app, uiFormTier = uiFormTier, onClick = { onLaunchApp(app) })
                    }
                }
            }
        }
    }
}

// ==================== TAB 2 GOOGLE TV: TRUYỀN HÌNH TRỰC TIẾP (LIVE TV GUIDE 40+ KÊNH) ====================

@Composable
private fun GoogleTvLiveChannelsTab(
    uiFormTier: UiFormTier,
    targetTvName: String,
    channels: List<YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem>,
    selectedGroup: String = "Tất cả",
    onSelectGroup: (String) -> Unit = {},
    cursorState: BluetoothRemoteEngine.TvCursorState = BluetoothRemoteEngine.TvCursorState(),
    onPickChannel: (YouTubeAndLiveTvCatalogEngine.LiveTvChannelItem) -> Unit,
    onSearchVisibilityChange: (Boolean) -> Unit = {},
    onCommand: (String) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var showChannelSearch by remember { mutableStateOf(false) }
    val groups = listOf("Tất cả", "VTV", "SCTV", "HTV & THVL", "Đài Tỉnh")
    val gridState = rememberLazyGridState()

    LaunchedEffect(showChannelSearch) {
        onSearchVisibilityChange(showChannelSearch)
    }

    val filtered = remember(channels, selectedGroup, searchQuery) {
        val q = searchQuery.trim().lowercase(Locale.ROOT)
        channels.filter { ch ->
            val grpOk = when (selectedGroup) {
                "Tất cả" -> true
                "VTV" -> ch.group.contains("VTV", true)
                "SCTV" -> ch.group.contains("SCTV", true)
                "HTV & THVL" -> ch.group.contains("HTV", true) || ch.group.contains("THVL", true)
                else -> ch.group.contains("Tỉnh", true)
            }
            val searchOk = q.isEmpty() || ch.title.lowercase(Locale.ROOT).contains(q) || ch.group.lowercase(Locale.ROOT).contains(q)
            grpOk && searchOk
        }
    }

    LaunchedEffect(cursorState.zone, cursorState.contentIndex, filtered.size) {
        if (cursorState.cursorVisible &&
            cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT &&
            cursorState.contentIndex in filtered.indices
        ) {
            runCatching { gridState.animateScrollToItem(cursorState.contentIndex) }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            groups.forEachIndexed { gIdx, grp ->
                val grpFocused = cursorState.cursorVisible &&
                    cursorState.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW &&
                    cursorState.filterIndex == gIdx
                ModeTabPill(
                    label = if (grp == "Tất cả") "📡 Tất cả (${channels.size})" else grp,
                    selected = selectedGroup == grp,
                    isRemoteFocused = grpFocused,
                    onClick = { onSelectGroup(grp) }
                )
            }
            SmallBtn("🔍 Tìm") { showChannelSearch = !showChannelSearch }
            SmallBtn("⏮ Kênh-") { onCommand("kênh trước") }
            SmallBtn("⏭ Kênh+") { onCommand("kênh tiếp") }
            SmallBtn("🔉 Vol-") { onCommand("giảm âm lượng") }
            SmallBtn("🔊 Vol+") { onCommand("tăng âm lượng") }
        }

        if (showChannelSearch || searchQuery.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Tìm kênh hoặc bấm 01..31 → $targetTvName", fontSize = 12.sp, maxLines = 1) },
                    singleLine = true,
                    colors = darkTextFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                SmallBtn("✕") {
                    searchQuery = ""
                    showChannelSearch = false
                }
            }
        }

        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(minSize = uiFormTier.channelGridMinDp.dp),
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(filtered, key = { _, it -> it.id }) { idx, ch ->
                val chNumber = (channels.indexOfFirst { it.id == ch.id } + 1).coerceAtLeast(1)
                val remFocused = cursorState.cursorVisible &&
                    cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT &&
                    cursorState.contentIndex == idx
                val isSctv = ch.group.contains("SCTV", true)
                val isHtv = ch.group.contains("HTV", true) || ch.group.contains("THVL", true)
                val bg1 = when {
                    isSctv -> Color(0xFF6B21A8)
                    isHtv -> Color(0xFF047857)
                    ch.title.contains("VTV", true) -> Color(0xFFB91C1C)
                    else -> Color(0xFF0369A1)
                }
                val inter = remember { MutableInteractionSource() }
                val foc by inter.collectIsFocusedAsState()
                Column(
                    modifier = Modifier
                        .height(74.dp)
                        .tvRemoteFocusRing(remFocused, RoundedCornerShape(13.dp))
                        .scale(if (foc) 1.05f else 1f)
                        .clip(RoundedCornerShape(13.dp))
                        .background(Brush.linearGradient(listOf(bg1, Color(0xFF0F172A))))
                        .border(if (foc) 2.5.dp else 1.dp, if (foc) Color.White else Color(0x4493C5FD), RoundedCornerShape(13.dp))
                        .clickable(interactionSource = inter, indication = null) {
                            BluetoothRemoteEngine.revealCursorAndSync(
                                zone = BluetoothRemoteEngine.ZONE_CONTENT,
                                contentIndex = idx
                            )
                            onPickChannel(ch)
                        }
                        .padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("#%02d · %s".format(chNumber, ch.group), color = Color(0xFFBAE6FD), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(ch.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ==================== TAB 3 GOOGLE TV: RẠP PHIM 4K · LIÊN KẾT YOUTUBE THẬT · WI-FI & USB-HDMI ====================

@Composable
private fun GoogleTvMoviesAndCastTab(
    activeTargetName: String,
    activeTargetIp: String,
    externalTv: UniversalDisplayEngine.ExternalDisplayInfo?,
    onRunTvCommand: (title: String, command: String) -> Unit,
    onOpenRealYouTube: () -> Unit,
    onPickLocalPhotoVideo: () -> Unit,
    onOpenSmartViewMirror: () -> Unit,
    onLaunchExternalHdmi: () -> Unit,
    onCastDirectUrlOrText: (String) -> Unit
) {
    val context = LocalContext.current
    var directInput by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Thẻ Liên kết trực tiếp YouTube Thật của Điện Thoại
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(Brush.horizontalGradient(listOf(Color(0xFF991B1B), Color(0xFF450A0A))))
                .border(1.5.dp, Color(0xFFF87171), RoundedCornerShape(16.dp))
                .clickable(onClick = onOpenRealYouTube)
                .padding(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("▶️ MỞ YOUTUBE THẬT CỦA ĐIỆN THOẠI (LIÊN KẾT TIVI)", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
                Text(
                    text = if (externalTv != null) {
                        "Đang cắm cáp USB-C to HDMI → bấm để phóng thẳng app YouTube thật 16:9 Fullscreen lên màn hình Tivi!"
                    } else {
                        "Mở trực tiếp app YouTube thật trên máy & đánh thức YouTube trên $activeTargetName. Anh có thể bấm nút Truyền [📺] chính chủ trong YouTube hoặc bấm Chia sẻ → \"📺 Chiếu lên Tivi (DuyBox)\"!"
                    },
                    color = Color(0xFFFEE2E2),
                    fontSize = 11.sp
                )
            }
        }

        // Kệ danh mục Phim 4K & Giải trí chuẩn Google TV
        Text("DANH MỤC RẠP PHIM 4K & THỂ THAO", color = Color(0xFFCBD5E1), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            ChannelPosterTile(
                card = QuickChannelCard("m_cinema", "🎬 4K HDR", "Phim Chiếu Rạp", "Phim lẻ thuyết minh", Color(0xFFB45309), Color(0xFF451A03)),
                onClick = { onRunTvCommand("Phim Chiếu Rạp 4K", "mở phim lẻ") }
            )
            ChannelPosterTile(
                card = QuickChannelCard("m_series", "📺 PHIM BỘ", "Phim Bộ Mới", "Hàn · Trung · Âu Mỹ", Color(0xFF1D4ED8), Color(0xFF172554)),
                onClick = { onRunTvCommand("Phim Bộ Mới", "mở phim bộ") }
            )
            ChannelPosterTile(
                card = QuickChannelCard("m_sport", "⚽ TRỰC TIẾP", "Bóng Đá & Thể Thao", "Cầu đinh hôm nay", Color(0xFF15803D), Color(0xFF052E16)),
                onClick = { onRunTvCommand("Bóng Đá Trực Tiếp", "mở bóng đá") }
            )
            ChannelPosterTile(
                card = QuickChannelCard("m_kids", "🧒 GIA ĐÌNH", "Hoạt Hình", "Anime & thiếu nhi", Color(0xFF7E22CE), Color(0xFF2E1065)),
                onClick = { onRunTvCommand("Hoạt Hình", "mở hoạt hình") }
            )
        }

        // Kệ 2 phương thức truyền hình ảnh chuẩn TV Box: Không dây Wi-Fi & Cáp USB-C to HDMI
        Text("KẾT NỐI TIVI KHÔNG DÂY (WI-FI) & CÓ DÂY (USB-C TO HDMI)", color = Color(0xFFCBD5E1), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SmallBtn("🖼️ Chiếu Ảnh / Video 4K Trong Máy", onPickLocalPhotoVideo)
            SmallBtn("🪞 Smart View / Wireless DeX (Không Dây)", onOpenSmartViewMirror)
            SmallBtn("🖥️ Xuất 16:9 Qua Cáp USB-C to HDMI", onLaunchExternalHdmi)
        }

        OutlinedTextField(
            value = directInput,
            onValueChange = { directInput = it },
            label = { Text("Dán link YouTube, .m3u8, .mp4 hoặc gõ tên phim muốn mở trên $activeTargetName ($activeTargetIp)...") },
            singleLine = true,
            colors = darkTextFieldColors(),
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallBtn("🎬 Phát Ngay Lên Tivi") {
                val txt = directInput.trim()
                if (txt.isNotEmpty()) {
                    directInput = ""
                    onCastDirectUrlOrText(txt)
                }
            }
            SmallBtn("📋 Phát Link Từ Clipboard") {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                val urlOrText = WirelessTvCastEngine.extractFirstHttpUrl(clip) ?: clip
                if (urlOrText.isEmpty()) {
                    Toast.makeText(context, "Clipboard đang trống", Toast.LENGTH_SHORT).show()
                } else {
                    onCastDirectUrlOrText(urlOrText)
                }
            }
        }
    }
}

// ==================== TAB 4 GOOGLE TV: KHO ỨNG DỤNG TV BOX ĐẦY ĐỦ ====================

@Composable
private fun GoogleTvAppsGridTab(
    uiFormTier: UiFormTier,
    apps: List<InstalledTvAppsCatalog.TvAppEntry>,
    cursorState: BluetoothRemoteEngine.TvCursorState = BluetoothRemoteEngine.TvCursorState(),
    targetLabel: String,
    onSearchVisibilityChange: (Boolean) -> Unit = {},
    onLaunchApp: (InstalledTvAppsCatalog.TvAppEntry) -> Unit
) {
    var appFilter by remember { mutableStateOf("") }
    var showAppSearch by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    LaunchedEffect(showAppSearch) {
        onSearchVisibilityChange(showAppSearch)
    }
    val shown = remember(apps, appFilter) {
        val q = appFilter.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) apps else apps.filter { it.label.lowercase(Locale.ROOT).contains(q) || it.packageName.lowercase(Locale.ROOT).contains(q) }
    }
    LaunchedEffect(cursorState.zone, cursorState.contentIndex, shown.size) {
        if (cursorState.cursorVisible &&
            cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT &&
            cursorState.contentIndex in shown.indices
        ) {
            runCatching { gridState.animateScrollToItem(cursorState.contentIndex) }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "⊞ ${apps.size} ỨNG DỤNG · Đích mở: $targetLabel",
                color = Color(0xFFCBD5E1),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            SmallBtn(if (appFilter.isNotBlank()) "🔍 ${appFilter.take(8)}" else "🔍 Tìm") {
                showAppSearch = !showAppSearch
            }
        }
        if (showAppSearch || appFilter.isNotBlank()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = appFilter,
                    onValueChange = { appFilter = it },
                    placeholder = { Text("Nhập tên ứng dụng...", fontSize = 12.sp, maxLines = 1) },
                    singleLine = true,
                    colors = darkTextFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                SmallBtn("✕") {
                    appFilter = ""
                    showAppSearch = false
                }
            }
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Adaptive(minSize = uiFormTier.appGridMinDp.dp),
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(shown, key = { _, it -> it.packageName }) { idx, app ->
                val remFocused = cursorState.cursorVisible &&
                    cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT &&
                    cursorState.contentIndex == idx
                AppDockTile(
                    app = app,
                    uiFormTier = uiFormTier,
                    isRemoteFocused = remFocused,
                    onClick = { onLaunchApp(app) }
                )
            }
        }
    }
}

@Composable
private fun AppDockTile(
    app: InstalledTvAppsCatalog.TvAppEntry,
    uiFormTier: UiFormTier = UiFormTier.COMPACT_LANDSCAPE,
    isRemoteFocused: Boolean = false,
    onClick: () -> Unit
) {
    val inter = remember { MutableInteractionSource() }
    val foc by inter.collectIsFocusedAsState()
    val tileW = if (uiFormTier == UiFormTier.LARGE_TABLET) 104.dp else 86.dp
    val tileH = if (uiFormTier == UiFormTier.LARGE_TABLET) 108.dp else 92.dp
    val iconSz = if (uiFormTier == UiFormTier.LARGE_TABLET) 52.dp else 44.dp
    Column(
        modifier = Modifier
            .size(width = tileW, height = tileH)
            .tvRemoteFocusRing(isRemoteFocused, RoundedCornerShape(16.dp))
            .scale(if (foc) 1.08f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (foc) Brush.verticalGradient(listOf(Color(0x5E1E3A5F), Color(0x6B12243E)))
                else Brush.verticalGradient(listOf(Color(0x3D162238), Color(0x4D0D1526)))
            )
            .border(if (foc) 2.5.dp else 1.dp, if (foc) Color.White else Color(0x52FFFFFF), RoundedCornerShape(16.dp))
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
                    .size(iconSz)
                    .clip(RoundedCornerShape(11.dp))
            )
        } else {
            Box(
                modifier = Modifier
                    .size(iconSz)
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
            fontSize = if (uiFormTier == UiFormTier.LARGE_TABLET) 12.sp else 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun DuyBoxLuxurySeasonalHeroCard(
    onRotateSeasonalWallpaperOnTv: () -> Unit
) {
    var minuteTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        delay(3000L)
        minuteTick = System.currentTimeMillis()
        while (true) {
            delay(60_000L)
            minuteTick = System.currentTimeMillis()
        }
    }
    val atm = remember(minuteTick / 30_000L) {
        DuyBoxTvPresentationEngine.buildProjectedLuxuryAtmosphere(minuteTick)
    }
    val weather = remember(minuteTick / 30_000L) {
        com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine.peekOrRefreshAmbientWeather()
    }
    val cfg = LocalConfiguration.current
    val isWide = cfg.screenWidthDp >= 560

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xD8131C31), Color(0xC6221122), Color(0xDD0C1222))
                )
            )
            .border(1.dp, Color(atm.phaseAccentArgb).copy(alpha = 0.45f), RoundedCornerShape(18.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp)
    ) {
        if (isWide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1.1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(atm.kickerUpper, color = Color(0xFFFDE68A), fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.1.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") }.format(Date(minuteTick)),
                        color = Color.White,
                        fontSize = 42.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 1
                    )
                    Text(atm.solarFormatted, color = Color(0xFFF8FAFC), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(atm.lunarCanChiFormatted, color = Color(0xFFFCD34D), fontSize = 12.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${atm.greetingFormatted} ${atm.quoteFormatted}", color = Color(0xFFCBD5E1), fontSize = 11.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DuyBoxHolidayCountdownMiniCard(atm = atm, modifier = Modifier.weight(0.95f))
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 6.dp), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text("✦ ${atm.seasonBadgeShort}", color = Color(0xFFFDE68A), fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        text = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") }.format(Date(minuteTick)),
                        color = Color.White,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Light,
                        maxLines = 1
                    )
                    Text(atm.solarFormatted, color = Color(0xFFF8FAFC), fontSize = 10.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(atm.lunarShortBadge, color = Color(0xFFFCD34D), fontSize = 10.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                DuyBoxHolidayCountdownMiniCard(atm = atm, modifier = Modifier.width(152.dp))
            }
            Text("${atm.greetingFormatted} ${atm.quoteFormatted}", color = Color(0xFFCBD5E1), fontSize = 10.5.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x880E1626))
                    .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("🌤️", fontSize = 14.sp)
                Column {
                    Text("${weather.tempC} · ${weather.cityVi}", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("${weather.conditionVi} · Cảm giác ${weather.feelsC}", color = Color(0xFF93C5FD), fontSize = 9.5.sp, maxLines = 1)
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x880E1626))
                    .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(25.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xFFF59E0B), Color(0xFFD97706)))),
                    contentAlignment = Alignment.Center
                ) {
                    Text(atm.solarDayNum, color = Color(0xFF0F172A), fontSize = 11.5.sp, fontWeight = FontWeight.Black)
                }
                Column {
                    Text("${atm.dowFormatted} · Tháng ${atm.solarMonthNum}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(atm.lunarShortBadge, color = Color(0xFFFDE68A), fontSize = 9.5.sp, maxLines = 1)
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x88142238))
                    .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(12.dp))
                    .clickable(onClick = onRotateSeasonalWallpaperOnTv)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text("🖼️", fontSize = 14.sp)
                Column {
                    Text("Đổi cảnh Mùa & Ngày", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("Áp dụng trực tiếp lên Tivi", color = Color(0xFF7DD3FC), fontSize = 9.5.sp, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun DuyBoxHolidayCountdownMiniCard(
    atm: DuyBoxTvPresentationEngine.ProjectedLuxuryAtmosphere,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.linearGradient(listOf(Color(0xB83A101D), Color(0xC8171122))))
            .border(1.dp, Color(0x77F59E0B), RoundedCornerShape(14.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Text(atm.countdownTitle, color = Color(0xFFFDE68A), fontSize = 10.5.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf(Triple(atm.countdownDays, "NGÀY", true), Triple(atm.countdownHours, "GIỜ", false), Triple(atm.countdownMinutes, "PHÚT", false)).forEach { (v, u, gold) ->
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0x77090D18))
                        .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(8.dp))
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(v, color = if (gold) Color(0xFFFBBF24) else Color.White, fontSize = 16.sp, fontWeight = FontWeight.Light, maxLines = 1)
                    Text(u, color = Color(0xFF94A3B8), fontSize = 8.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.5.dp)
                .clip(RoundedCornerShape(99.dp))
                .background(Color(0x33FFFFFF))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(atm.countdownProgress)
                    .clip(RoundedCornerShape(99.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xFFF97316), Color(0xFFFACC15))))
            )
        }
        Text(atm.countdownRightSub, color = Color(0xFFFDE68A), fontSize = 9.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun ChannelPosterTile(
    card: QuickChannelCard,
    uiFormTier: UiFormTier = UiFormTier.COMPACT_LANDSCAPE,
    isRemoteFocused: Boolean = false,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val inter = remember { MutableInteractionSource() }
    val foc by inter.collectIsFocusedAsState()
    val highlighted = foc || isRemoteFocused
    val logoPair: Pair<android.graphics.Bitmap?, Boolean> = remember(card.id, card.title) {
        DuyBoxTvPresentationEngine.loadChannelLogoForCompose(context, card.id.ifBlank { card.title }).let { first ->
            if (first.first != null) first else DuyBoxTvPresentationEngine.loadChannelLogoForCompose(context, card.title)
        }
    }
    val logoBmp = logoPair.first
    val logoImg = remember(logoBmp) { logoBmp?.takeIf { !it.isRecycled }?.asImageBitmap() }
    val bgBrush = when {
        highlighted -> Brush.verticalGradient(listOf(Color(0x5E1E3A5F), Color(0x6B12243E)))
        logoImg != null -> Brush.verticalGradient(listOf(Color(0x3D141E33), Color(0x4D0B1220)))
        else -> Brush.linearGradient(listOf(card.gradientStart.copy(alpha = 0.36f), card.gradientEnd.copy(alpha = 0.44f)))
    }

    Column(
        modifier = Modifier
            .size(width = uiFormTier.posterWidthDp.dp, height = uiFormTier.posterHeightDp.dp)
            .tvRemoteFocusRing(isRemoteFocused, RoundedCornerShape(16.dp))
            .scale(if (foc) 1.06f else 1f)
            .clip(RoundedCornerShape(16.dp))
            .background(bgBrush)
            .border(
                width = if (highlighted) 2.5.dp else 1.dp,
                color = if (highlighted) Color(0xFF38BDF8) else Color(0x55FFFFFF),
                shape = RoundedCornerShape(16.dp)
            )
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        if (logoImg != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    bitmap = logoImg,
                    contentDescription = card.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth(0.84f)
                        .heightIn(max = 44.dp)
                )
            }
        } else {
            Text(card.badge, color = Color(0xFFE2E8F0), fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(7.dp))
                .background(Color(0xAD0D1424))
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                card.title,
                color = Color.White,
                fontSize = if (uiFormTier == UiFormTier.LARGE_TABLET) 13.sp else 12.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                "●",
                color = if (highlighted) Color(0xFF10B981) else Color(0xFFEF4444),
                fontSize = 10.sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

// ==================== CHẾ ĐỘ 2: ĐIỀU KHIỂN TỪ XA THỰC THỤ (APPLE TV / SHIELD REMOTE) ====================

@Composable
private fun SmartTvRemoteContent(
    uiFormTier: UiFormTier,
    wakeName: String,
    isMuted: Boolean,
    previousChannelTitle: String,
    isAtvPaired: Boolean,
    onCommand: (String) -> Unit,
    onDpad: (String) -> Unit,
    onToggleMute: () -> Unit,
    onRecallPrevChannel: () -> Unit,
    onOpenTimers: () -> Unit,
    onOpenTv: () -> Unit,
    onOpenMovies: () -> Unit,
    onOpenYouTube: () -> Unit,
    onOpenAtvPinPairing: () -> Unit,
    onVoice: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val phoneIp = remember { ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) }
    val webPin = remember { com.duytv.duybox.engine.DuyBoxWebControlCenter.getOrCreateWebPairingPin(context) }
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
                rockerHeightDp = uiFormTier.rockerHeightDp,
                topLabel = "🔊 +",
                midLabel = if (isMuted) "🔈" else "🔇",
                botLabel = "🔉 -",
                caption = "TIẾNG",
                onTop = { onCommand("tăng âm lượng") },
                onMid = onToggleMute,
                onBot = { onCommand("giảm âm lượng") }
            )

            // Trung tâm: Vòng D-Pad Tròn Di Chuyển Con Trỏ Lên/Xuống/Trái/Phải/OK Chuẩn Android TV (co giãn mượt từ Cover 3.4" -> Phone -> Tablet 11")!
            Box(
                modifier = Modifier
                    .size(uiFormTier.dpadDiameterDp.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.radialGradient(listOf(Color(0xFF243047), Color(0xFF131B2E)))
                    )
                    .border(2.dp, Color(0x5538BDF8), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                DPadDirButton("▲", Modifier.align(Alignment.TopCenter).padding(top = 6.dp)) {
                    onDpad("UP")
                }
                DPadDirButton("▼", Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)) {
                    onDpad("DOWN")
                }
                DPadDirButton("◄", Modifier.align(Alignment.CenterStart).padding(start = 6.dp)) {
                    onDpad("LEFT")
                }
                DPadDirButton("►", Modifier.align(Alignment.CenterEnd).padding(end = 6.dp)) {
                    onDpad("RIGHT")
                }
                val centerSz = if (uiFormTier == UiFormTier.LARGE_TABLET) 94.dp else if (uiFormTier == UiFormTier.COVER_SQUARE) 68.dp else 78.dp
                Box(
                    modifier = Modifier
                        .size(centerSz)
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
                rockerHeightDp = uiFormTier.rockerHeightDp,
                topLabel = "CH ▲",
                midLabel = "📺 TV",
                botLabel = "CH ▼",
                caption = "KÊNH",
                onTop = { onCommand("kênh tiếp") },
                onMid = onOpenTv,
                onBot = { onCommand("kênh trước") }
            )
        }

        // 2. THANH PHÍM NHANH GỌN THOÁNG (Ẩn mặc định ô gõ chữ để vòng D-Pad rộng đẹp 100%, chỉ hiện 1 dòng khi bấm "⌨️ Gõ tìm")
        var remoteKeyboardText by remember { mutableStateOf("") }
        var showRemoteKeyboard by remember { mutableStateOf(false) }
        if (showRemoteKeyboard) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = remoteKeyboardText,
                    onValueChange = { remoteKeyboardText = it },
                    placeholder = { Text("Nhập kênh / phim gửi lên Tivi...", fontSize = 12.sp, maxLines = 1) },
                    singleLine = true,
                    colors = darkTextFieldColors(),
                    modifier = Modifier.weight(1f)
                )
                SmallBtn("🚀 Gửi") {
                    val q = remoteKeyboardText.trim()
                    if (q.isNotEmpty()) {
                        remoteKeyboardText = ""
                        showRemoteKeyboard = false
                        onCommand(if (q.startsWith("mở ", true) || q.startsWith("tìm ", true)) q else "tìm phim $q")
                    }
                }
                SmallBtn("✕") { showRemoteKeyboard = false }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SmallBtn("⌨️ Gõ tìm") { showRemoteKeyboard = !showRemoteKeyboard }
            SmallBtn("⏪ Lùi 30s") { onCommand("tua lùi 30 giây") }
            SmallBtn("⏯ Phát / Tiếp") { onCommand("phát dừng") }
            SmallBtn("⏩ Tới 30s") { onCommand("tua tới 30 giây") }
            SmallBtn(if (previousChannelTitle.isNotBlank()) "↺ ${previousChannelTitle.take(10)}" else "↺ Kênh cũ") { onRecallPrevChannel() }
            SmallBtn("⏰ Hẹn giờ") { onOpenTimers() }
            SmallBtn("🎬 Kho Phim") { onOpenMovies() }
            SmallBtn("▶️ YouTube") { onOpenYouTube() }
            SmallBtn(if (phoneIp != null) "🌐 Web TV ($phoneIp:8899 · PIN $webPin)" else "🌐 Web Đa Tivi (PIN $webPin)") {
                ZeroAppTvCasterEngine.ensureServerRunning(context)
                val ip = ZeroAppTvCasterEngine.getLocalPhoneIpv4(context) ?: "127.0.0.1"
                val key = com.duytv.duybox.engine.DuyBoxWebControlCenter.getOrCreateWebAccessKey(context)
                val url = "http://$ip:${ZeroAppTvCasterEngine.PROXY_PORT}/web?k=$key"
                runCatching {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("DuyBox Web Control", url))
                }
                Toast.makeText(context, "🌐 Đã chép link Web Đa Tivi (hoặc nhập PIN $webPin tại http://$ip:8899/web)", Toast.LENGTH_LONG).show()
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            SmallBtn("🚀 Wi-Fi 1200M & RAM Cache") {
                scope.launch {
                    val phy = com.duytv.duybox.engine.DuyBoxWifiTurboEngine.engageHighThroughputCastingMode(context, forceInteractiveOptimize = true)
                    com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.warmTopLiveChannelsAsync(
                        context,
                        ZeroAppTvCasterEngine.publicHttpClient,
                        "Mozilla/5.0 (Linux; Android 15; DuyBoxUltra)"
                    )
                    val ram = com.duytv.duybox.engine.DuyBoxRamHyperCacheEngine.snapshotTelemetry(context)
                    Toast.makeText(
                        context,
                        "🚀 Wi-Fi ${phy.linkSpeedMbps} Mbps (CH ${phy.channelNum}) · RAM Hyper-Cache ${ram.budgetBytes / (1024 * 1024)} MB sẵn sàng!",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            SmallBtn(if (isAtvPaired) "✅ Google TV (:6466)" else "🔐 Ghép PIN TV (:6466)") { onOpenAtvPinPairing() }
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
    rockerHeightDp: Int = 198,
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
                .width(if (rockerHeightDp <= 184) 68.dp else 76.dp)
                .height(rockerHeightDp.dp)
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
private fun ModeTabPill(
    label: String,
    selected: Boolean,
    isRemoteFocused: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .tvRemoteFocusRing(isRemoteFocused, RoundedCornerShape(999.dp))
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) Color(0xFF0284C7) else Color(0xFF131C2E))
            .border(1.dp, if (selected) Color(0xFF7DD3FC) else Color(0x33475569), RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else Color(0xFFCBD5E1),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun HeroPillButton(
    label: String,
    bgColor: Color,
    borderColor: Color = Color(0x44FFFFFF),
    isRemoteFocused: Boolean = false,
    onClick: () -> Unit
) {
    val inter = remember { MutableInteractionSource() }
    val foc by inter.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .tvRemoteFocusRing(isRemoteFocused, RoundedCornerShape(999.dp))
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
                    SmallBtn("📺 Trang chủ YT TV", onOpenNativeYouTubeOnTv)
                    SmallBtn("📱 App YT Máy") {
                        val msg = WirelessTvCastEngine.openRealYouTubeLinkedWithTv(context)
                        onFeedback(msg)
                    }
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

            // Thanh D-Pad Điều Khiển Trực Tiếp Con Trỏ Trên Màn Hình YouTube Của Tivi (đồng bộ 100% với Tivi!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF161F33))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SmallBtn("↩ Back") { onDpad("BACK") }
                SmallBtn("◄") { onDpad("LEFT") }
                SmallBtn("▲") { onDpad("UP") }
                SmallBtn("OK") { onDpad("CENTER") }
                SmallBtn("▼") { onDpad("DOWN") }
                SmallBtn("►") { onDpad("RIGHT") }
                SmallBtn("⏯") { onDpad("PLAY_PAUSE") }
                SmallBtn("🏠 Home") { onDpad("HOME") }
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
                val pin6 = remember { com.duytv.duybox.engine.DuyBoxWebControlCenter.getOrCreateWebPairingPin(context) }
                Text("🌐 Web Điều Khiển Đa Tivi: http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/web (Mã PIN: $pin6) · TV Web Receiver: /tv", color = Color(0xFF93C5FD), fontSize = 11.sp)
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
    liveFeedbackMessage: String,
    autoConnectTvOn: Boolean,
    powerOffOnDisconnectOn: Boolean,
    continuousVoiceOn: Boolean,
    usbTetherOn: Boolean,
    usbTetherBusy: Boolean,
    autoUsbOnPlugOn: Boolean,
    hasExternalTv: Boolean,
    initialOverscan: DuyBoxHardwareCore.OverscanInsets,
    initialWakeName: String,
    onToggleAutoConnectTv: (Boolean) -> Unit,
    onTogglePowerOffOnDisconnect: (Boolean) -> Unit,
    onToggleContinuousVoice: (Boolean) -> Unit,
    onToggleUsbTether: () -> Unit,
    onToggleAutoUsbOnPlug: (Boolean) -> Unit,
    onLaunchTvOrVfd: () -> Unit,
    onOpenAiMemory: () -> Unit,
    onOpenPowerExit: () -> Unit,
    onOpenAtvPinPairing: () -> Unit = {},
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
    var autoOledOnHdmi by remember { mutableStateOf(DuyBoxHardwareCore.isAutoOledOnHdmiEnabled(context)) }
    var protectBatt80 by remember { mutableStateOf(DuyBoxHardwareCore.isAutoProtectBatteryEnabled(context)) }
    var battfeedback by remember { mutableStateOf("") }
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
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SmallBtn("🔴 TẮT TV/APP", onOpenPowerExit)
                    SmallBtn("✕ ĐÓNG", onClose)
                }
            }

            // Thông số phần cứng gom gọn trong Cài đặt
            Text("⚡ Phần cứng: $telemetryBadge", color = Color(0xFF4ADE80), fontSize = 11.sp, fontFamily = FontFamily.Monospace)

            if (liveFeedbackMessage.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF172554))
                        .border(1.dp, Color(0xFF38BDF8), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(liveFeedbackMessage, color = Color(0xFFBAE6FD), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Các công tắc nhanh (Tự nối TV · Ngắt truyền tắt TV · USB Internet · Tự chia sẻ khi cắm cáp · Tự nghe giọng nói)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                SmallBtn(if (usbTetherBusy) "⏳ USB..." else if (usbTetherOn) "🌐 USB Internet: BẬT" else "🔌 USB Internet: TẮT") {
                    onToggleUsbTether()
                }
                SmallBtn(if (autoUsbOnPlugOn) "🔌 Cắm cáp tự chia sẻ: BẬT" else "⚪ Cắm cáp tự chia sẻ: TẮT") {
                    onToggleAutoUsbOnPlug(!autoUsbOnPlugOn)
                }
                SmallBtn(if (powerOffOnDisconnectOn) "🔴 Ngắt truyền tắt TV: BẬT" else "⚪ Ngắt truyền tắt TV: TẮT") {
                    onTogglePowerOffOnDisconnect(!powerOffOnDisconnectOn)
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                SmallBtn(if (autoConnectTvOn) "🔄 Tự Nối Tivi: BẬT" else "⚪ Tự Nối Tivi: TẮT") {
                    onToggleAutoConnectTv(!autoConnectTvOn)
                }
                SmallBtn(if (continuousVoiceOn) "🤫 Êm Lặng Chờ \"$initialWakeName ơi\": BẬT" else "⚪ Chờ Đánh Thức: TẮT") {
                    onToggleContinuousVoice(!continuousVoiceOn)
                }
                SmallBtn(if (hasExternalTv) "🖥️ Phóng TV 16:9" else "🖥️ OLED Trackpad") { onLaunchTvOrVfd() }
                SmallBtn("🔐 Ghép PIN Google TV (:6466)") { onOpenAtvPinPairing() }
                SmallBtn("🧠 Ghi Nhớ DuyAI") { onOpenAiMemory() }
            }

            var autoPhoneOffWifi by remember { mutableStateOf(DuyBoxTvPresentationEngine.isAutoPhoneScreenOffEnabled(context)) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                SmallBtn(if (autoPhoneOffWifi) "🌙 Tự tắt màn ĐT sau 20s khi nối TV: BẬT" else "⚪ Tự tắt màn ĐT khi nối TV: TẮT") {
                    autoPhoneOffWifi = !autoPhoneOffWifi
                    DuyBoxTvPresentationEngine.setAutoPhoneScreenOffEnabled(context, autoPhoneOffWifi)
                }
                SmallBtn(if (autoOledOnHdmi) "🌑 Cắm HDMI tự tắt đen OLED: BẬT" else "⚪ Cắm HDMI tắt OLED: TẮT") {
                    autoOledOnHdmi = !autoOledOnHdmi
                    DuyBoxHardwareCore.setAutoOledOnHdmiEnabled(context, autoOledOnHdmi)
                }
                SmallBtn(if (protectBatt80) "🔋 Bảo vệ pin 80% 24/7: BẬT" else "⚪ Bảo vệ pin 80%: TẮT") {
                    protectBatt80 = !protectBatt80
                    DuyBoxHardwareCore.setAutoProtectBatteryEnabled(context, protectBatt80)
                    scope.launch {
                        val (_, msg) = DuyBoxHardwareCore.setSamsungBatteryProtection80Pct(
                            context = context,
                            enable = protectBatt80,
                            openSettingsOnFallback = true
                        )
                        battfeedback = msg
                    }
                }
                if (!DuyBoxHardwareCore.canDrawOverlaysForBoot(context)) {
                    SmallBtn("🚀 Cấp quyền Tự mở khi cấp điện") {
                        DuyBoxHardwareCore.openOverlayPermissionSettings(context)
                    }
                }
            }
            if (battfeedback.isNotBlank()) {
                Text(battfeedback, color = Color(0xFF86EFAC), fontSize = 11.sp)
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
private fun PowerSymbolIcon(modifier: Modifier = Modifier, tint: Color = Color.White) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.14f
        drawArc(
            color = tint,
            startAngle = -55f,
            sweepAngle = 290f,
            useCenter = false,
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawLine(
            color = tint,
            start = androidx.compose.ui.geometry.Offset(size.width / 2f, 0f),
            end = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height * 0.48f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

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

internal enum class UiFormTier(
    val channelGridMinDp: Int,
    val appGridMinDp: Int,
    val posterWidthDp: Int,
    val posterHeightDp: Int,
    val dpadDiameterDp: Int,
    val rockerHeightDp: Int
) {
    COVER_SQUARE(130, 82, 140, 82, 168, 164),
    PHONE_PORTRAIT(146, 88, 152, 90, 184, 184),
    COMPACT_LANDSCAPE(164, 96, 162, 94, 210, 198),
    LARGE_TABLET(196, 112, 188, 106, 246, 224)
}

internal fun isCompactCoverScreen(widthDp: Int, heightDp: Int): Boolean {
    if (widthDp <= 0 || heightDp <= 0) return false
    val ratio = widthDp.toFloat() / heightDp.toFloat()
    return widthDp <= 430 && heightDp <= 480 && ratio in 0.72f..1.38f
}

internal fun classifyUiFormTier(widthDp: Int, heightDp: Int): UiFormTier {
    if (isCompactCoverScreen(widthDp, heightDp)) return UiFormTier.COVER_SQUARE
    return when {
        widthDp < 600 -> UiFormTier.PHONE_PORTRAIT
        widthDp < 840 -> UiFormTier.COMPACT_LANDSCAPE
        else -> UiFormTier.LARGE_TABLET
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SmartLivingRoomQuickBar(
    uiFormTier: UiFormTier,
    wifiHealthBadge: String,
    tvVolumePct: Int,
    tvIsMuted: Boolean,
    previousChannelTitle: String,
    privateListeningActive: Boolean,
    sleepRemainingSec: Long,
    showBatteryKeepAlivePill: Boolean,
    onRecallPreviousChannel: () -> Unit,
    onTogglePrivateListening: () -> Unit,
    onNudgeAudioSyncMs: (Int) -> Unit,
    onCycleSleepTimer: () -> Unit,
    onTriggerScene: (com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.SmartScene) -> Unit,
    onRequestBatteryKeepAlive: () -> Unit
) {
    val isCoverOrPortrait = uiFormTier == UiFormTier.COVER_SQUARE || uiFormTier == UiFormTier.PHONE_PORTRAIT
    val vPad = when (uiFormTier) {
        UiFormTier.LARGE_TABLET -> 6.dp
        UiFormTier.COVER_SQUARE -> 6.dp
        else -> 5.dp
    }
    val fSize = when (uiFormTier) {
        UiFormTier.LARGE_TABLET -> 11.5.sp
        UiFormTier.COVER_SQUARE -> 10.5.sp
        else -> 10.5.sp
    }

    val renderChips: @Composable () -> Unit = {
        if (wifiHealthBadge.isNotBlank() || tvVolumePct in 0..100) {
            val volPart = when {
                tvIsMuted -> " · 🔇"
                tvVolumePct in 0..100 -> " · 🔊${tvVolumePct}%"
                else -> ""
            }
            val label = (wifiHealthBadge + volPart).removePrefix(" · ").trim()
            if (label.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF0F172A))
                        .border(1.dp, Color(0x4438BDF8), RoundedCornerShape(999.dp))
                        .padding(horizontal = 9.dp, vertical = vPad)
                ) {
                    Text(label, color = Color(0xFF7DD3FC), fontSize = fSize, fontWeight = FontWeight.SemiBold, maxLines = 1)
                }
            }
        }

        val recallText = if (previousChannelTitle.isNotBlank()) {
            "↺ ${previousChannelTitle.take(12)}"
        } else {
            "↺ Kênh trước"
        }
        QuickPillAction(
            text = recallText,
            active = previousChannelTitle.isNotBlank(),
            activeColor = Color(0xFF0369A1),
            verticalPad = vPad,
            fontSize = fSize,
            onClick = onRecallPreviousChannel
        )

        QuickPillAction(
            text = if (privateListeningActive) "🎧 Tai nghe: BẬT" else "🎧 Tai nghe đêm",
            active = privateListeningActive,
            activeColor = Color(0xFF7C3AED),
            verticalPad = vPad,
            fontSize = fSize,
            onClick = onTogglePrivateListening
        )
        if (privateListeningActive) {
            QuickPillAction(
                text = "-0.5s",
                active = false,
                activeColor = Color(0xFF475569),
                verticalPad = vPad,
                fontSize = fSize,
                onClick = { onNudgeAudioSyncMs(-500) }
            )
            QuickPillAction(
                text = "+0.5s",
                active = false,
                activeColor = Color(0xFF475569),
                verticalPad = vPad,
                fontSize = fSize,
                onClick = { onNudgeAudioSyncMs(+500) }
            )
        }

        val sleepLabel = if (sleepRemainingSec > 0L) {
            com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.formatSleepCountdown(sleepRemainingSec)
        } else {
            "⏲️ Hẹn tắt"
        }
        QuickPillAction(
            text = sleepLabel,
            active = sleepRemainingSec > 0L,
            activeColor = Color(0xFFB45309),
            verticalPad = vPad,
            fontSize = fSize,
            onClick = onCycleSleepTimer
        )

        com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine.SmartScene.entries.forEach { scene ->
            QuickPillAction(
                text = scene.chipLabel,
                active = false,
                activeColor = Color(0xFF1E293B),
                verticalPad = vPad,
                fontSize = fSize,
                onClick = { onTriggerScene(scene) }
            )
        }

        if (showBatteryKeepAlivePill) {
            QuickPillAction(
                text = "🔋 Giữ mic 24/24",
                active = true,
                activeColor = Color(0xFF047857),
                verticalPad = vPad,
                fontSize = fSize,
                onClick = onRequestBatteryKeepAlive
            )
        }
    }

    if (isCoverOrPortrait) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            renderChips()
        }
    } else {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            renderChips()
        }
    }
}

@Composable
private fun QuickPillAction(
    text: String,
    active: Boolean,
    activeColor: Color,
    verticalPad: androidx.compose.ui.unit.Dp,
    fontSize: androidx.compose.ui.unit.TextUnit,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (active) activeColor else Color(0xFF172033))
            .border(
                width = 1.dp,
                color = if (active) Color(0x99BAE6FD) else Color(0x3394A3B8),
                shape = RoundedCornerShape(999.dp)
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = verticalPad)
    ) {
        Text(
            text = text,
            color = if (active) Color.White else Color(0xFFE2E8F0),
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}
