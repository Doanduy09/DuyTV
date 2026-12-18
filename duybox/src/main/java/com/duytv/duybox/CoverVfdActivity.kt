package com.duytv.duybox

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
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
import com.duytv.duybox.engine.DuyBoxHardwareCore
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

/**
 * Màn Hình Phụ Cover Screen 3.4" (748x720) Front-Panel OLED VFD cho Samsung Galaxy Z Flip5:
 * - Thiết kế nền đen tuyệt đối #000000 (tắt điểm ảnh AMOLED) + tự dịch chuyển pixel mỗi 45 giây chống burn-in.
 * - Hiển thị thời gian thực: Đồng hồ số lớn, Kênh/Phim đang phát trên DuyTV (:8888), Nhiệt độ SoC (°C),
 *   Điện áp nguồn mod 4.10V (kèm cảnh báo sụt áp/quá áp), Tốc độ quạt PWM (%) và trạng thái AI "Lâm ơi".
 * - Kiêm Touchpad điều khiển trực tiếp ngay trên mặt trước hộp TV Box:
 *   + Vuốt Lên/Xuống: Chuyển kênh | Vuốt Trái/Phải: Âm lượng | Chạm: Tạm dừng | Chạm đúp: Về giao diện chính.
 */
class CoverVfdActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = 0.08f }
        hideBars()

        setContent {
            CoverVfdScreen(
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
private fun CoverVfdScreen(onOpenMain: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var clockText by remember { mutableStateOf("--:--") }
    var dateText by remember { mutableStateOf("") }
    var telemetry by remember { mutableStateOf(DuyBoxHardwareCore.readTelemetry(context)) }
    var liveStatus by remember { mutableStateOf(CecAndTvControlBridge.DuyTvLiveStatus()) }
    var gestureToast by remember { mutableStateOf("") }
    var pixelShiftX by remember { mutableIntStateOf(0) }
    var pixelShiftY by remember { mutableIntStateOf(0) }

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
                liveStatus = CecAndTvControlBridge.pollLocalDuyTvStatus()
                // Đồng bộ tự động tốc độ quạt 5V PWM xuống ESP32 mỗi 15 giây
                if (tick % 15 == 0) {
                    CecAndTvControlBridge.syncFanPwmToEsp32(context, telemetry.recommendedFanDutyPct)
                }
            }
            // Anti-Burn-In Pixel Shift mỗi 45 giây (±6px)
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
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        scope.launch {
                            CecAndTvControlBridge.sendCommandToLocalDuyTv(context, "tạm dừng")
                            gestureToast = "⏯️ Tạm dừng / Phát"
                        }
                    },
                    onDoubleTap = { onOpenMain() }
                )
            }
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { dragX = 0f; dragY = 0f },
                    onDrag = { _, dragAmount ->
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                    },
                    onDragEnd = {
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
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(pixelShiftX, pixelShiftY) },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "DUYBOX ULTRA · VFD OLED",
                color = Color(0xFF38BDF8),
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 1.5.sp
            )

            Text(
                text = clockText,
                color = Color(0xFF00E676),
                fontSize = 38.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace
            )

            Text(
                text = dateText,
                color = Color(0xFF94A3B8),
                fontSize = 12.sp
            )

            Spacer(Modifier.height(4.dp))

            val playingLabel = when {
                liveStatus.title.isNotBlank() -> (if (liveStatus.playing) "▶ " else "⏸ ") + liveStatus.title
                liveStatus.online -> "📺 DuyTV Sẵn Sàng (LAN :8888)"
                else -> "🎙️ LÂM ƠI — SẴN SÀNG"
            }
            Text(
                text = playingLabel,
                color = Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = telemetry.summaryBadge(),
                color = if (telemetry.voltageAlert != null || telemetry.tempC >= 43f) Color(0xFFF97316) else Color(0xFF64748B),
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace
            )

            if (telemetry.voltageAlert != null) {
                Text(
                    text = telemetry.voltageAlert.orEmpty(),
                    color = Color(0xFFEF4444),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
            } else if (gestureToast.isNotBlank()) {
                Text(
                    text = gestureToast,
                    color = Color(0xFF38BDF8),
                    fontSize = 11.sp
                )
            }
        }
    }
}
