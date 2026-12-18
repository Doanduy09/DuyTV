package com.duytv.duybox

import android.annotation.SuppressLint
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Màn Hình OLED VFD & Trackpad Phổ Quát Cho MỌI Smartphone (Z Flip5 Cover 3.4" & Mọi Điện Thoại Thanh):
 * - Nền đen tuyệt đối #000000 + screenBrightness = 0.01f (giữ cảm ứng nhưng siêu mát/tiết kiệm pin).
 * - Dịch chuyển điểm ảnh (Pixel-Shift ±6px mỗi 45 giây) chống lưu ảnh burn-in OLED.
 * - Vùng chống chạm nhầm viền 15 dp (Edge Rejection) khi đặt máy trên kệ TV.
 * - Tích hợp Touchpad (Vuốt Lên/Xuống đổi kênh, Trái/Phải âm lượng, Chạm Pause, Chạm đúp về Home)
 *   + Nút Giọng Nói Chống Nhiễu (ưu tiên Mic Remote Bluetooth / USB Mic + Auto-Duck/Pause).
 */
class CoverVfdActivity : ComponentActivity() {

    private var onVoiceKey: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // 0.01f giữ cảm ứng hoạt động trên mọi OEM (tránh 0f bị khóa chạm ở một số máy)
        window.attributes = window.attributes.apply { screenBrightness = 0.01f }
        hideBars()

        setContent {
            CoverVfdScreen(
                registerVoiceKeyHandler = { handler -> onVoiceKey = handler },
                onOpenMain = {
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
            )
        }
    }

    override fun onResume() {
        super.onResume()
        hideBars()
    }

    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_VOICE_ASSIST || event.keyCode == KeyEvent.KEYCODE_SEARCH) {
                onVoiceKey?.invoke()
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun hideBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val ctrl = WindowCompat.getInsetsController(window, window.decorView)
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Exception) {}
    }
}

@Composable
private fun CoverVfdScreen(
    registerVoiceKeyHandler: (() -> Unit) -> Unit,
    onOpenMain: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val edgeMarginPx = with(LocalDensity.current) { 15.dp.toPx() }

    var clockText by remember { mutableStateOf("--:--") }
    var dateText by remember { mutableStateOf("") }
    var telemetry by remember { mutableStateOf(DuyBoxHardwareCore.readTelemetry(context)) }
    var powerGuard by remember { mutableStateOf(UniversalThermalPowerGuard.readUniversalPowerGuard(context)) }
    var micRoute by remember { mutableStateOf(VoiceAntiNoiseBridge.detectActiveMicRoute(context)) }
    var externalTv by remember { mutableStateOf(UniversalDisplayEngine.inspectExternalDisplays(context).firstOrNull()) }
    var activeTargetName by remember { mutableStateOf(WirelessTvCastEngine.getActiveTargetName(context)) }
    var liveStatus by remember { mutableStateOf(CecAndTvControlBridge.DuyTvLiveStatus()) }
    var gestureToast by remember { mutableStateOf("") }
    var pixelShiftX by remember { mutableIntStateOf(0) }
    var pixelShiftY by remember { mutableIntStateOf(0) }
    var cancelVoice by remember { mutableStateOf<(() -> Unit)?>(null) }

    val triggerVoice: () -> Unit = {
        cancelVoice?.invoke()
        cancelVoice = VoiceAntiNoiseBridge.startVietnameseVoiceCapture(
            context = context,
            scope = scope,
            onStatus = { s -> gestureToast = s },
            onTranscript = { spoken ->
                scope.launch {
                    gestureToast = VoiceAntiNoiseBridge.executeNaturalCommand(context, spoken)
                }
            }
        )
    }

    LaunchedEffect(Unit) {
        registerVoiceKeyHandler(triggerVoice)
    }

    DisposableEffect(Unit) {
        onDispose { cancelVoice?.invoke() }
    }

    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") } }
    val dateFmt = remember { SimpleDateFormat("EEE dd/MM", Locale.forLanguageTag("vi-VN")).apply { timeZone = TimeZone.getTimeZone("GMT+7") } }

    LaunchedEffect(Unit) {
        var tick = 0
        while (true) {
            val now = Date()
            clockText = timeFmt.format(now)
            dateText = dateFmt.format(now)
            if (tick % 3 == 0) {
                telemetry = DuyBoxHardwareCore.readTelemetry(context)
                powerGuard = UniversalThermalPowerGuard.readUniversalPowerGuard(context)
                micRoute = VoiceAntiNoiseBridge.detectActiveMicRoute(context)
                externalTv = UniversalDisplayEngine.inspectExternalDisplays(context).firstOrNull()
                activeTargetName = WirelessTvCastEngine.getActiveTargetName(context)
                liveStatus = WirelessTvCastEngine.pollActiveTvStatus(context)
                if (tick % 15 == 0) {
                    CecAndTvControlBridge.syncFanPwmToEsp32(context, telemetry.recommendedFanDutyPct)
                }
            }
            if (tick % 45 == 0) {
                val pattern = listOf(-6 to -4, 6 to -4, 6 to 4, -6 to 4, 0 to 0)
                val (sx, sy) = pattern[(tick / 45) % pattern.size]
                pixelShiftX = sx
                pixelShiftY = sy
            }
            tick++
            delay(1000L)
        }
    }

    var dragX = 0f
    var dragY = 0f

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(edgeMarginPx) {
                detectTapGestures(
                    onTap = { pos ->
                        // Edge Rejection 15dp tránh chạm nhầm mép kệ TV
                        if (pos.x < edgeMarginPx || pos.x > size.width - edgeMarginPx ||
                            pos.y < edgeMarginPx || pos.y > size.height - edgeMarginPx
                        ) return@detectTapGestures
                        scope.launch {
                            CecAndTvControlBridge.sendCommandToLocalDuyTv(context, "tạm dừng")
                            gestureToast = "⏯️ Tạm dừng / Phát"
                        }
                    },
                    onDoubleTap = { onOpenMain() }
                )
            }
            .pointerInput(edgeMarginPx) {
                detectDragGestures(
                    onDragStart = { start ->
                        if (start.x < edgeMarginPx || start.x > size.width - edgeMarginPx) {
                            dragX = Float.NaN; dragY = Float.NaN
                        } else {
                            dragX = 0f; dragY = 0f
                        }
                    },
                    onDrag = { _, dragAmount ->
                        if (!dragX.isNaN()) {
                            dragX += dragAmount.x
                            dragY += dragAmount.y
                        }
                    },
                    onDragEnd = {
                        if (dragX.isNaN()) return@detectDragGestures
                        scope.launch {
                            if (abs(dragY) > abs(dragX) && abs(dragY) > 60f) {
                                val cmd = if (dragY < 0f) "kênh tiếp theo" else "kênh trước"
                                CecAndTvControlBridge.sendCommandToLocalDuyTv(context, cmd)
                                gestureToast = if (dragY < 0f) "⏭️ Kênh tiếp" else "⏮️ Kênh trước"
                            } else if (abs(dragX) > abs(dragY) && abs(dragX) > 60f) {
                                val cmd = if (dragX > 0f) "tăng âm lượng" else "giảm âm lượng"
                                CecAndTvControlBridge.sendCommandToLocalDuyTv(context, cmd)
                                gestureToast = if (dragX > 0f) "🔊 Tăng tiếng" else "🔉 Giảm tiếng"
                            }
                        }
                    }
                )
            }
            .padding(16.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(pixelShiftX, pixelShiftY) },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val tvBadge = externalTv?.let { " · TV ${it.resolutionLabel()}" } ?: " · $activeTargetName"
            Text(
                text = "DUYBOX OLED TRACKPAD$tvBadge",
                color = Color(0x9938BDF8),
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.2.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = clockText,
                color = Color(0xCC00E676),
                fontSize = 38.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace
            )

            val isWifiMode = VoiceAntiNoiseBridge.shouldAutoActivateSofaVoice(
                WirelessTvCastEngine.getActiveTargetIp(context),
                VoiceAntiNoiseBridge.isWifiSofaVoiceAutoEnabled(context)
            )
            Text(
                text = if (isWifiMode) "$dateText · 🟢 Mic Wi-Fi → $activeTargetName" else "$dateText · ${micRoute.badge}",
                color = if (isWifiMode) Color(0xCC4ADE80) else Color(0x9994A3B8),
                fontSize = 11.sp
            )

            Spacer(Modifier.height(4.dp))

            val wakeName = DuyAiBrainEngine.getWakeName(context)
            val playingLabel = when {
                liveStatus.title.isNotBlank() -> (if (liveStatus.playing) "▶ " else "⏸ ") + liveStatus.title
                liveStatus.online -> "📺 DuyTV Sẵn Sàng (LAN :8888)"
                else -> "🎙️ ${wakeName.uppercase(Locale.ROOT)} ƠI — SẴN SÀNG"
            }
            Text(
                text = playingLabel,
                color = Color(0xDDFFFFFF),
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Nút bấm nhanh Mic 1 chạm chống nhiễu + Tự về Home
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x22A855F7))
                        .border(1.dp, Color(0x88A855F7), RoundedCornerShape(999.dp))
                        .clickable(onClick = triggerVoice)
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text("🎙️ NÓI LỆNH", color = Color(0xFFD8B4FE), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0x2238BDF8))
                        .border(1.dp, Color(0x8838BDF8), RoundedCornerShape(999.dp))
                        .clickable(onClick = onOpenMain)
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text("🏠 HOME", color = Color(0xFF7DD3FC), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            Text(
                text = telemetry.summaryBadge(),
                color = if (powerGuard.isThermalWarning || telemetry.voltageAlert != null) Color(0xFFF97316) else Color(0x9964748B),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )

            val alert = powerGuard.alertMessage
            if (alert != null) {
                Text(
                    text = alert,
                    color = Color(0xFFEF4444),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (gestureToast.isNotBlank()) {
                Text(
                    text = gestureToast,
                    color = Color(0xFF38BDF8),
                    fontSize = 11.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
