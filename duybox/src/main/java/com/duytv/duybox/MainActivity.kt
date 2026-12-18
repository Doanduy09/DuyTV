package com.duytv.duybox

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.duytv.duybox.engine.CecAndTvControlBridge
import com.duytv.duybox.engine.DuyAiBrainEngine
import com.duytv.duybox.engine.DuyBoxHardwareCore
import com.duytv.duybox.engine.UniversalDisplayEngine
import com.duytv.duybox.engine.UniversalThermalPowerGuard
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import com.duytv.duybox.engine.WirelessTvCastEngine
import com.duytv.duybox.engine.ZeroAppTvCasterEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * DuyBox Ultra OS v2.0 — Siêu TV Box Phổ Quát Cho Mọi Điện Thoại Xuất Màn Hình / DeX / Ready For / Desktop Mode:
 * - Tự nhận diện 5 hệ sinh thái (Samsung DeX, Moto Ready For, Huawei Desktop, Android 15/16 DP Alt Mode, DisplayLink).
 * - Cắm nóng HDMI tự phóng TvBoxDisplayActivity 16:9 chuẩn DPI lên TV ngoài & chuyển màn điện thoại thành OLED Trackpad/VFD.
 * - Điều khiển giọng nói chống nhiễu loa TV (ưu tiên Mic Remote Bluetooth / USB Mic + Auto-Duck/Pause Passthrough).
 */
class MainActivity : ComponentActivity() {

    private var onDigitKey: ((Int) -> Unit)? = null
    private var onVoiceKey: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ZeroAppTvCasterEngine.ensureServerRunning(this)
        hideSystemBars()

        setContent {
            DuyBoxUltraHome(
                isExternalTvWindow = false,
                registerDigitHandler = { handler -> onDigitKey = handler },
                registerVoiceKeyHandler = { handler -> onVoiceKey = handler },
                onLaunchCoverVfd = {
                    startActivity(Intent(this, CoverVfdActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
            )
        }
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST || event.keyCode == KeyEvent.KEYCODE_SEARCH) {
                onVoiceKey?.invoke()
                return true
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

private data class BoxTile(
    val id: String,
    val icon: String,
    val title: String,
    val subtitle: String,
    val accent: Color
)

@Composable
internal fun DuyBoxUltraHome(
    isExternalTvWindow: Boolean,
    registerDigitHandler: ((Int) -> Unit) -> Unit,
    registerVoiceKeyHandler: (() -> Unit) -> Unit,
    onLaunchCoverVfd: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var overscan by remember { mutableStateOf(DuyBoxHardwareCore.getOverscan(context)) }
    var telemetry by remember { mutableStateOf(DuyBoxHardwareCore.readTelemetry(context)) }
    var powerGuard by remember { mutableStateOf(UniversalThermalPowerGuard.readUniversalPowerGuard(context)) }
    var externalTv by remember { mutableStateOf(UniversalDisplayEngine.inspectExternalDisplays(context).firstOrNull()) }
    var platform by remember { mutableStateOf(UniversalDisplayEngine.detectDesktopPlatform(context, externalTv)) }
    var micRoute by remember { mutableStateOf(VoiceAntiNoiseBridge.detectActiveMicRoute(context)) }
    var picturePreset by remember { mutableStateOf(DuyBoxHardwareCore.getPicturePreset(context)) }
    var soundPreset by remember { mutableStateOf(DuyBoxHardwareCore.getSoundPreset(context)) }
    var usbTetherOn by remember { mutableStateOf(DuyBoxHardwareCore.isUsbTetheringActive()) }
    var usbTetherBusy by remember { mutableStateOf(false) }
    var clockStr by remember { mutableStateOf("--:--") }
    var statusBanner by remember {
        mutableStateOf("${platform.label} · ${micRoute.badge}")
    }
    var showSettingsPanel by remember { mutableStateOf(false) }
    var showAiPanel by remember { mutableStateOf(false) }
    var showWirelessPanel by remember { mutableStateOf(false) }
    var activeTargetIp by remember { mutableStateOf(WirelessTvCastEngine.getActiveTargetIp(context)) }
    var activeTargetName by remember { mutableStateOf(WirelessTvCastEngine.getActiveTargetName(context)) }
    var activeTvLive by remember { mutableStateOf(CecAndTvControlBridge.DuyTvLiveStatus()) }
    var wifiVoiceAuto by remember { mutableStateOf(VoiceAntiNoiseBridge.isWifiSofaVoiceAutoEnabled(context)) }
    var continuousWifiVoice by remember { mutableStateOf(VoiceAntiNoiseBridge.isContinuousWifiVoiceEnabled(context)) }
    var lastAutoLaunchedDisplayId by remember { mutableIntStateOf(-1) }
    var cancelVoice by remember { mutableStateOf<(() -> Unit)?>(null) }

    val startVoiceCommand: () -> Unit = {
        cancelVoice?.invoke()
        cancelVoice = VoiceAntiNoiseBridge.startVietnameseVoiceCapture(
            context = context,
            scope = scope,
            onStatus = { s -> statusBanner = s },
            onTranscript = { spoken ->
                scope.launch {
                    statusBanner = VoiceAntiNoiseBridge.executeNaturalCommand(context, spoken)
                }
            }
        )
    }

    // Tự động bật vòng nghe giọng nói Sofa khi đang điều khiển TV qua Wi-Fi & người dùng bật chế độ nghe liên tục
    DisposableEffect(activeTargetIp, continuousWifiVoice, wifiVoiceAuto) {
        val stopLoop = if (continuousWifiVoice && VoiceAntiNoiseBridge.shouldAutoActivateSofaVoice(activeTargetIp, wifiVoiceAuto)) {
            VoiceAntiNoiseBridge.startWifiSofaContinuousLoop(
                context = context,
                scope = scope,
                onStatus = { s -> statusBanner = s },
                onCommandExecuted = { msg -> statusBanner = msg }
            )
        } else {
            null
        }
        onDispose { stopLoop?.invoke() }
    }

    // DisplayManager.DisplayListener bắt cắm nóng HDMI / DeX / DisplayLink
    DisposableEffect(isExternalTvWindow) {
        val monitor = UniversalDisplayEngine.DisplayHotPlugMonitor(context) { ext ->
            externalTv = ext
            platform = UniversalDisplayEngine.detectDesktopPlatform(context, ext)
            if (ext != null) {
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

    // Sharp 0–9 Direct Channel Number Dialer + Bluetooth Voice Remote Key
    var digitBuffer by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        registerDigitHandler { d ->
            if (digitBuffer.length < 3) digitBuffer += d.toString()
        }
        registerVoiceKeyHandler(startVoiceCommand)
    }
    LaunchedEffect(digitBuffer) {
        if (digitBuffer.isNotEmpty()) {
            delay(1400L)
            val num = digitBuffer.toIntOrNull() ?: 0
            digitBuffer = ""
            if (num > 0) {
                DuyBoxHardwareCore.recordTunedChannel(context, num)
                statusBanner = "📺 Nhảy tới kênh số #$num trên DuyTV..."
                CecAndTvControlBridge.sendCommandToLocalDuyTv(context, "mở kênh $num")
            }
        }
    }

    // Live telemetry + clock + auto ESP32 Fan PWM curve every 5s
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") } }
    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            clockStr = timeFmt.format(Date())
            telemetry = DuyBoxHardwareCore.readTelemetry(context)
            powerGuard = UniversalThermalPowerGuard.readUniversalPowerGuard(context)
            micRoute = VoiceAntiNoiseBridge.detectActiveMicRoute(context)
            usbTetherOn = DuyBoxHardwareCore.isUsbTetheringActive()
            activeTargetIp = WirelessTvCastEngine.getActiveTargetIp(context)
            activeTargetName = WirelessTvCastEngine.getActiveTargetName(context)
            activeTvLive = WirelessTvCastEngine.pollActiveTvStatus(context)
            if (tick % 3 == 0) {
                CecAndTvControlBridge.syncFanPwmToEsp32(context, telemetry.recommendedFanDutyPct)
            }
            tick++
            delay(5000L)
        }
    }

    val tiles = remember(picturePreset, soundPreset, telemetry, usbTetherOn, usbTetherBusy, externalTv, micRoute, platform, activeTargetIp, activeTargetName, activeTvLive, continuousWifiVoice, wifiVoiceAuto) {
        val isWifiRemoteMode = VoiceAntiNoiseBridge.shouldAutoActivateSofaVoice(activeTargetIp, wifiVoiceAuto)
        val micSubtitle = when {
            isWifiRemoteMode && continuousWifiVoice -> "🟢 ĐANG TỰ NGHE WI-FI → $activeTargetName (0 nhiễu)"
            isWifiRemoteMode -> "🟢 Đã bật Giọng Nói Wi-Fi → $activeTargetName (bấm để nói)"
            else -> VoiceAntiNoiseBridge.evaluateAcousticRiskHint(micRoute, externalTv != null)
        }
        val wifiSubtitle = when {
            isWifiRemoteMode && activeTvLive.title.isNotBlank() -> "▶ ${activeTvLive.title}"
            isWifiRemoteMode -> "$activeTargetIp · Giọng nói Wi-Fi ĐANG BẬT"
            else -> "Quét TV Wi-Fi · Smart View · DLNA · Bàn phím"
        }
        listOf(
            BoxTile("duytv", "📺", "DuyTV 4K Live", "Mở ngay kênh #${DuyBoxHardwareCore.getLastChannelNumber(context)} · In-Place 0ms", Color(0xFFE50914)),
            BoxTile("wifi_cast", "📡", if (isWifiRemoteMode) "Wi-Fi: $activeTargetName" else "Truyền Wi-Fi / Chọn TV", wifiSubtitle, Color(0xFF06B6D4)),
            BoxTile("voice_cmd", "🎙️", if (isWifiRemoteMode) "Mic Wi-Fi: BẬT" else "Giọng Nói (${micRoute.badge})", micSubtitle, if (isWifiRemoteMode) Color(0xFF22C55E) else Color(0xFFA855F7)),
            BoxTile(
                "tv_out",
                "🖥️",
                if (externalTv != null) "Phóng TV ${externalTv!!.resolutionLabel()}" else "OLED Trackpad / VFD",
                if (externalTv != null) "Đẩy TV 16:9 chuẩn DPI · Máy làm Trackpad" else "${platform.shortBadge} · Touchpad mù & Đồng hồ",
                Color(0xFF10B981)
            ),
            BoxTile(
                "usb_tether",
                if (usbTetherOn) "🌐" else "🔌",
                if (usbTetherBusy) "USB Internet..." else if (usbTetherOn) "USB Internet: BẬT" else "USB Internet: TẮT",
                if (usbTetherOn) "Bấm tắt tạm (giữ ADB & mặc định)" else "Bấm bật chia sẻ mạng qua cáp USB",
                if (usbTetherOn) Color(0xFF0284C7) else Color(0xFF475569)
            ),
            BoxTile("last_ch", "↩️", "Quay Lại Kênh Trước", "Phím Last Channel kiểu Sharp TV", Color(0xFF0EA5E9)),
            BoxTile("cec_on", "⚡", "Bật Tivi (CEC/IP)", "Bật nguồn + nhảy cổng HDMI tự động", Color(0xFF22C55E)),
            BoxTile("cec_off", "🌙", "Tắt Tivi (CEC/IP)", "Standby TV qua ESP32-CEC / Sharp IP", Color(0xFF6366F1)),
            BoxTile("ai", "🧠", "DuyAI \"Lâm Ơi\"", "Ghi nhớ việc gia đình & lệnh thông minh", Color(0xFF9333EA)),
            BoxTile("picture", "🎨", "Ảnh: ${picturePreset.label}", "Chuyển nhanh chế độ hình kiểu Sharp", Color(0xFFF59E0B)),
            BoxTile("sound", "🔊", "Tiếng: ${soundPreset.label}", "Rõ thoại / Passthrough / DRC Đêm", Color(0xFF14B8A6)),
            BoxTile("settings", "⚙️", "TV · Mic · Quạt · Pin", "DPI · Passthrough · CEC · Tìm Remote", Color(0xFF64748B))
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0A0D14), Color(0xFF101726))))
            .padding(
                top = (16 + overscan.topDp).dp,
                bottom = (16 + overscan.bottomDp).dp,
                start = (20 + overscan.leftDp).dp,
                end = (20 + overscan.rightDp).dp
            )
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Top Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("DUYBOX ", color = Color(0xFFE50914), fontSize = 24.sp, fontWeight = FontWeight.Black)
                        Text("ULTRA", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black)
                        Spacer(Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .background(Color(0x3300E676), RoundedCornerShape(999.dp))
                                .border(1.dp, Color(0xFF00E676), RoundedCornerShape(999.dp))
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = telemetry.summaryBadge(),
                                color = Color(0xFF00E676),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    val headerAlert = powerGuard.alertMessage
                    Text(
                        text = headerAlert ?: statusBanner,
                        color = if (headerAlert != null) Color(0xFFEF4444) else Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        maxLines = 1
                    )
                }

                Text(
                    text = clockStr,
                    color = Color.White,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            Spacer(Modifier.height(14.dp))

            // Main Tile Grid (adapts cleanly from 3.4" Cover Screen to 16:9 4K TV)
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 175.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(tiles, key = { it.id }) { tile ->
                    val inter = remember { MutableInteractionSource() }
                    val foc by inter.collectIsFocusedAsState()
                    Column(
                        modifier = Modifier
                            .height(106.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (foc) tile.accent else Color(0xFF151C2C))
                            .border(
                                width = if (foc) 2.5.dp else 1.dp,
                                color = if (foc) Color.White else tile.accent.copy(alpha = 0.45f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable(interactionSource = inter, indication = null) {
                                when (tile.id) {
                                    "duytv" -> {
                                        val ok = CecAndTvControlBridge.launchDuyTvApp(context)
                                        statusBanner = if (ok) "📺 Đang mở DuyTV 4K trên màn hình TV..." else "⚠️ Chưa cài DuyTV (com.duytv.app)"
                                    }
                                    "wifi_cast" -> showWirelessPanel = true
                                    "voice_cmd" -> startVoiceCommand()
                                    "tv_out" -> {
                                        val ext = externalTv
                                        if (ext != null && !isExternalTvWindow) {
                                            val launched = UniversalDisplayEngine.launchTvBoxOnExternalDisplay(context, ext)
                                            statusBanner = if (launched) "🖥️ Đã phóng TV Box 16:9 (${ext.resolutionLabel()}) lên TV ngoài!" else "⚠️ Không mở được trên màn ngoài"
                                            onLaunchCoverVfd()
                                        } else {
                                            onLaunchCoverVfd()
                                        }
                                    }
                                    "usb_tether" -> if (!usbTetherBusy) {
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
                                    "last_ch" -> {
                                        val prev = DuyBoxHardwareCore.swapToPreviousChannel(context)
                                        scope.launch {
                                            CecAndTvControlBridge.sendCommandToLocalDuyTv(context, "mở kênh $prev")
                                            statusBanner = "↩️ Đã quay lại kênh #$prev"
                                        }
                                    }
                                    "cec_on" -> scope.launch { statusBanner = CecAndTvControlBridge.powerTv(context, true) }
                                    "cec_off" -> scope.launch { statusBanner = CecAndTvControlBridge.powerTv(context, false) }
                                    "ai" -> showAiPanel = true
                                    "picture" -> {
                                        val all = DuyBoxHardwareCore.PicturePreset.entries
                                        picturePreset = all[(all.indexOf(picturePreset) + 1) % all.size]
                                        DuyBoxHardwareCore.setPicturePreset(context, picturePreset)
                                        statusBanner = "🎨 Chế độ hình ảnh: ${picturePreset.label}"
                                    }
                                    "sound" -> {
                                        val all = DuyBoxHardwareCore.SoundPreset.entries
                                        soundPreset = all[(all.indexOf(soundPreset) + 1) % all.size]
                                        DuyBoxHardwareCore.setSoundPreset(context, soundPreset)
                                        statusBanner = "🔊 Chế độ âm thanh: ${soundPreset.label}"
                                    }
                                    "locator" -> {
                                        CecAndTvControlBridge.playRemoteLocatorChime()
                                        statusBanner = "🔔 Đang phát chuông định vị Remote..."
                                    }
                                    "settings" -> showSettingsPanel = true
                                }
                            }
                            .padding(14.dp),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(tile.icon, fontSize = 24.sp)
                        Column {
                            Text(tile.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black, maxLines = 1)
                            Text(tile.subtitle, color = if (foc) Color.White else Color(0xFF94A3B8), fontSize = 11.sp, maxLines = 1)
                        }
                    }
                }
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
                    text = "KÊNH #${digitBuffer}",
                    color = Color(0xFF00E676),
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Black,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        // Settings Panel (Overscan + ESP32-CEC IP + Sharp IP + Fan PWM)
        if (showSettingsPanel) {
            DuyBoxSettingsOverlay(
                initialOverscan = overscan,
                onSaveOverscan = { overscan = DuyBoxHardwareCore.saveOverscan(context, it) },
                onClose = { showSettingsPanel = false }
            )
        }

        // DuyAI Family Memory & Command Panel
        if (showAiPanel) {
            DuyAiMemoryOverlay(
                onDispatchResult = { msg -> statusBanner = msg },
                onClose = { showAiPanel = false }
            )
        }

        // Flagship 2026 Wireless Wi-Fi Cast & Companion Hub (Auto-Discovery + Keyboard/Clipboard + 4K Cast + Cinema)
        if (showWirelessPanel) {
            WirelessTvCompanionOverlay(
                currentTargetIp = activeTargetIp,
                currentTargetName = activeTargetName,
                continuousVoiceEnabled = continuousWifiVoice,
                onToggleContinuousVoice = { enabled ->
                    continuousWifiVoice = enabled
                    VoiceAntiNoiseBridge.setContinuousWifiVoiceEnabled(context, enabled)
                    statusBanner = if (enabled) {
                        "🟢 Đã bật Tự Nghe Giọng Nói Wi-Fi → $activeTargetName"
                    } else {
                        "⏸️ Đã tắt Tự Nghe liên tục (vẫn bấm 1 chạm nói được)"
                    }
                },
                onTriggerVoiceNow = startVoiceCommand,
                onSelectTarget = { ip, name, dlnaUrl ->
                    WirelessTvCastEngine.setActiveTarget(context, ip, name, dlnaUrl)
                    activeTargetIp = ip
                    activeTargetName = name
                    val autoVoice = VoiceAntiNoiseBridge.shouldAutoActivateSofaVoice(ip, wifiVoiceAuto)
                    statusBanner = if (autoVoice) {
                        "📡 Đã chọn $name ($ip) · 🟢 Tự bật Chế Độ Giọng Nói Wi-Fi (gần người, ít nhiễu)!"
                    } else {
                        "📡 Đã chuyển điều khiển sang $name ($ip)"
                    }
                },
                onFeedback = { msg -> statusBanner = msg },
                onClose = { showWirelessPanel = false }
            )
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
            if (isWifiTarget) "🟢 Giọng Nói Wi-Fi BẬT → $currentTargetName · Proxy :${ZeroAppTvCasterEngine.PROXY_PORT}"
            else "Đang quét SSDP DLNA + Google Cast + DuyTV trên Wi-Fi..."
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
        liveNotice = if (currentTargetIp != WirelessTvCastEngine.LOCAL_HOST_IP) {
            "Tìm thấy ${devices.size} thiết bị (DLNA/Cast/DuyTV) · 🟢 Mic Wi-Fi → $currentTargetName"
        } else {
            "Tìm thấy ${devices.size} thiết bị TV/Box · Chọn TV để tự bật Giọng Nói & Zero-App Cast!"
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xD9000000)).padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF0F172A))
                .border(1.dp, Color(0xFF06B6D4), RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("📡 TRUYỀN WI-FI & ĐIỀU KHIỂN TV THÔNG MINH", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
                SmallBtn("✕ ĐÓNG", onClose)
            }
            Text(liveNotice, color = Color(0xFF67E8F9), fontSize = 11.sp)

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                SmallBtn("🎙️ Nói Lệnh → $currentTargetName") {
                    liveNotice = "🎙️ Đang nghe giọng nói gửi sang $currentTargetName..."
                    onTriggerVoiceNow()
                }
                SmallBtn(if (continuousVoiceEnabled) "🟢 Tự Nghe Wi-Fi: BẬT" else "⚪ Tự Nghe Wi-Fi: TẮT") {
                    onToggleContinuousVoice(!continuousVoiceEnabled)
                    liveNotice = if (!continuousVoiceEnabled) {
                        "🟢 Đã BẬT tự nghe giọng nói liên tục cho $currentTargetName"
                    } else {
                        "⏸️ Đã TẮT tự nghe liên tục"
                    }
                }
                SmallBtn(if (scanning) "⏳ Quét..." else "🔄 Quét Wi-Fi") {
                    if (!scanning) {
                        scanning = true
                        scope.launch {
                            devices = WirelessTvCastEngine.discoverWirelessTvs(context)
                            scanning = false
                            liveNotice = "Tìm thấy ${devices.size} thiết bị TV/Box trên Wi-Fi"
                        }
                    }
                }
                SmallBtn("📺 Smart View / DeX") {
                    val m = WirelessTvCastEngine.openSystemWirelessCastOrSmartView(context)
                    liveNotice = m
                    onFeedback(m)
                }
            }

            // Danh sách TV phát hiện qua mDNS Google Cast & DuyTV LAN :8888
            devices.forEach { dev ->
                val selected = dev.ip == currentTargetIp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (selected) Color(0x3306B6D4) else Color(0xFF1E293B))
                        .border(1.dp, if (selected) Color(0xFF22D3EE) else Color(0x33475569), RoundedCornerShape(10.dp))
                        .clickable {
                            onSelectTarget(dev.ip, dev.name, dev.dlnaControlUrl)
                            liveNotice = "✅ Đã chọn ${dev.name} (${dev.ip}) · ${dev.protocolBadge()}"
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${if (selected) "✓ " else ""}${dev.name} (${dev.ip})",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val extra = if (dev.nowPlayingTitle.isNotBlank()) " · ▶ ${dev.nowPlayingTitle}" else ""
                        Text(
                            text = "${dev.protocolBadge()}$extra",
                            color = Color(0xFF94A3B8),
                            fontSize = 11.sp,
                            maxLines = 1
                        )
                    }
                }
            }

            // Bàn phím điện thoại + Dán Clipboard 1 chạm (Apple TV 4K Continuity + Zidoo Cast)
            OutlinedTextField(
                value = beamText,
                onValueChange = { beamText = it },
                label = { Text("Gõ tên phim / dán link 4K (.m3u8/.mp4) hoặc lời nhắn lên TV") },
                colors = darkTextFieldColors(),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                SmallBtn("📋 Dán Clipboard") {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                    if (clip.isNotEmpty()) {
                        beamText = clip
                        liveNotice = "📋 Đã dán từ bộ nhớ tạm điện thoại"
                    } else {
                        liveNotice = "⚠️ Clipboard đang trống"
                    }
                }
                SmallBtn("🔍 Tìm Trên TV") {
                    val q = beamText.trim()
                    if (q.isNotEmpty()) scope.launch {
                        val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, "tìm $q")
                        liveNotice = msg; onFeedback(msg)
                    }
                }
                SmallBtn("🎬 Chiếu Link 4K") {
                    val u = beamText.trim()
                    if (u.isNotEmpty()) scope.launch {
                        val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(context, u)
                        liveNotice = msg; onFeedback(msg)
                    }
                }
                SmallBtn("🖼️ Ảnh/Video Máy") {
                    mediaPicker.launch(arrayOf("video/*", "image/*"))
                }
                SmallBtn("📢 Nhắn Lên TV") {
                    val t = beamText.trim()
                    if (t.isNotEmpty()) scope.launch {
                        val (_, msg) = WirelessTvCastEngine.sendFamilyBroadcastToActiveTv(context, t)
                        liveNotice = msg; onFeedback(msg)
                    }
                }
            }
            if (!phoneIp.isNullOrBlank()) {
                Text(
                    text = "🌐 TV không có app/DLNA? Mở trình duyệt TV vào: http://$phoneIp:${ZeroAppTvCasterEngine.PROXY_PORT}/tv",
                    color = Color(0xFF94A3B8),
                    fontSize = 10.sp
                )
            }

            // Thanh điều khiển Rạp Phim Màn Hình Phụ (không che màn hình TV — kiểu Zidoo / Apple TV 4K)
            Text("🎛️ Điều khiển không dây nhanh tới $currentTargetName:", color = Color(0xFFCBD5E1), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                listOf("⏯️ Pause" to "tạm dừng", "⏭️ Kênh+" to "kênh tiếp theo", "⏮️ Kênh-" to "kênh trước", "🔊 +Tiếng" to "tăng âm lượng", "🔉 -Tiếng" to "giảm âm lượng").forEach { (label, cmd) ->
                    SmallBtn(label) {
                        scope.launch {
                            val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, cmd)
                            liveNotice = msg; onFeedback(msg)
                        }
                    }
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.horizontalScroll(rememberScrollState())
            ) {
                listOf("📺 VTV1" to "mở kênh vtv1", "⚽ Bóng Đá" to "mở bóng đá", "🔄 Đổi Server" to "đổi server", "💬 Phụ Đề" to "bật phụ đề", "🕒 Ngủ 30p" to "hẹn giờ tắt 30 phút").forEach { (label, cmd) ->
                    SmallBtn(label) {
                        scope.launch {
                            val (_, msg) = WirelessTvCastEngine.sendCommandToActiveTv(context, cmd)
                            liveNotice = msg; onFeedback(msg)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DuyBoxSettingsOverlay(
    initialOverscan: DuyBoxHardwareCore.OverscanInsets,
    onSaveOverscan: (DuyBoxHardwareCore.OverscanInsets) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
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
        modifier = Modifier.fillMaxSize().background(Color(0xCC000000)).padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 680.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF111827))
                .border(1.dp, Color(0xFF38BDF8), RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("⚙️ CÀI ĐẶT DUYBOX ULTRA (OVERSCAN · CEC · QUẠT)", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Black)
                SmallBtn("✕ ĐÓNG", onClose)
            }

            Text("📐 Căn Lề Overscan TV (tránh cắt cạnh): Trên=${curOverscan.topDp} · Dưới=${curOverscan.bottomDp} · Trái=${curOverscan.leftDp} · Phải=${curOverscan.rightDp}dp", color = Color(0xFFCBD5E1), fontSize = 12.sp)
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

            Text("🌀 Quạt Tản Nhiệt 5V PWM (qua ESP32): ${if (fanAuto) "Tự động theo °C" else "Thủ công $fanManual%"}", color = Color(0xFFCBD5E1), fontSize = 12.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallBtn(if (fanAuto) "✓ Tự Động" else "Bật Tự Động") {
                    fanAuto = true
                    DuyBoxHardwareCore.setFanAuto(context, true)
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
            OutlinedTextField(value = sharpIp, onValueChange = { sharpIp = it }, label = { Text("IP Tivi Sharp IP Control (mặc định: 192.168.1.170)") }, colors = darkTextFieldColors(), modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = wolMac, onValueChange = { wolMac = it }, label = { Text("MAC Wake-on-LAN Smart TV (LG/Samsung/Sony)") }, colors = darkTextFieldColors(), modifier = Modifier.fillMaxWidth())

            Text("🔋 Bảo vệ pin (${powerReport.brandLabel}): ${powerReport.bypassAdvice}", color = Color(0xFF93C5FD), fontSize = 11.sp)

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallBtn(if (autoLaunchTv) "✓ Tự Phóng TV Khi Cắm HDMI" else "Tự Phóng TV: TẮT") {
                    autoLaunchTv = !autoLaunchTv
                    UniversalDisplayEngine.setAutoLaunchExternalEnabled(context, autoLaunchTv)
                }
                SmallBtn(if (passthroughAudio) "✓ Passthrough: Pause Khi Nói" else "AudioFocus Duck Khi Nói") {
                    passthroughAudio = !passthroughAudio
                    VoiceAntiNoiseBridge.setPassthroughAudioEnabled(context, passthroughAudio)
                }
            }

            SmallBtn("💾 LƯU CẤU HÌNH CEC & IP") {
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
    onDispatchResult: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var inputCmd by remember { mutableStateOf("") }
    var memories by remember { mutableStateOf(DuyAiBrainEngine.loadMemories(context)) }

    Box(
        modifier = Modifier.fillMaxSize().background(Color(0xCC000000)).padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF111827))
                .border(1.dp, Color(0xFFA855F7), RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("🧠 DUYAI \"LÂM ƠI\" — LỆNH THÔNG MINH & GHI NHỚ", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Black)
                SmallBtn("✕ ĐÓNG", onClose)
            }
            OutlinedTextField(
                value = inputCmd,
                onValueChange = { inputCmd = it },
                label = { Text("Nhập lệnh (vd: Lâm ơi nhắc anh 8h xem C1 / mở vtv3 / tắt tivi)") },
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
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp)
    ) {
        Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}
