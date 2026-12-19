package com.duytv.duybox.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duytv.duybox.engine.AtvRemoteV2Client
import com.duytv.duybox.engine.DuyBoxHardwareCore
import com.duytv.duybox.engine.DuyTvLiveSyncEngine
import com.duytv.duybox.engine.PhoneGeminiBridgeEngine
import com.duytv.duybox.engine.VoiceAntiNoiseBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Các mô-đun giao diện tách rời của DuyBox Google TV OS v4.1.0:
 * 1) Khay đồng bộ trực tiếp "▶️ Xem Tiếp Từ Tivi" & "⚽ Lịch Bóng Đá Trực Tiếp".
 * 2) Hộp thoại ghép mã PIN 6 ký tự Google Android TV Remote v2 (:6467 -> :6466).
 * 3) Bảng Nguồn Tắt Tivi/Box & Thoát App (`PowerAndExitOverlay`).
 * 4) Bảng Hướng Dẫn Mở Khóa Chia Sẻ USB 1 Chạm (`UsbShareAssistOverlay`).
 */

@Composable
fun ContinueWatchingAndLiveFootballSection(
    snapshot: DuyTvLiveSyncEngine.LiveHubSnapshot,
    targetTvName: String,
    onResumeMovie: (DuyTvLiveSyncEngine.ContinueWatchingEntry) -> Unit,
    onPlayFootballMatch: (DuyTvLiveSyncEngine.LiveFootballEntry) -> Unit,
    onRefreshHub: () -> Unit
) {
    if (snapshot.continueWatching.isEmpty() && snapshot.liveMatches.isEmpty()) return

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // 1. Khay XEM TIẾP TỪ TIVI (đồng bộ mili-giây đang xem dở trên DuyTV :8888)
        if (snapshot.continueWatching.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "▶️ XEM TIẾP TRÊN ${targetTvName.uppercase(Locale.ROOT)} (${snapshot.continueWatching.size})",
                    color = Color(0xFF93C5FD),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black
                )
                ModularSmallBtn("🔄 Đồng bộ", onRefreshHub)
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(snapshot.continueWatching, key = { "cw_${it.slug}_${it.episode}" }) { item ->
                    Column(
                        modifier = Modifier
                            .width(210.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                Brush.verticalGradient(listOf(Color(0xFF1E293B), Color(0xFF0F172A)))
                            )
                            .border(1.dp, Color(0xFF38BDF8), RoundedCornerShape(14.dp))
                            .clickable { onResumeMovie(item) }
                            .padding(11.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.episode.ifBlank { "Đang xem" },
                                color = Color(0xFF38BDF8),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 1
                            )
                            Text(
                                text = "⏱ ${item.resumeTimeBadge}",
                                color = Color(0xFF4ADE80),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                        Text(
                            text = item.title,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        // Thanh tiến độ đã xem
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(Color(0xFF334155))
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(item.progressFraction)
                                    .fillMaxHeight()
                                    .background(Color(0xFF38BDF8))
                            )
                        }
                    }
                }
            }
        }

        // 2. Khay LỊCH BÓNG ĐÁ TRỰC TIẾP (KhoGa Live + DuyTV Sports)
        if (snapshot.liveMatches.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "⚽ LỊCH BÓNG ĐÁ TRỰC TIẾP (${snapshot.liveMatches.size} TRẬN)",
                    color = Color(0xFFFBBF24),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black
                )
                if (snapshot.continueWatching.isEmpty()) {
                    ModularSmallBtn("🔄 Làm mới", onRefreshHub)
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(snapshot.liveMatches, key = { "fb_${it.id}_${it.homeTeam}" }) { match ->
                    val borderCol = if (match.isLive) Color(0xFFF87171) else Color(0x66FBBF24)
                    val bgStart = if (match.isLive) Color(0xFF450A0A) else Color(0xFF172554)
                    Column(
                        modifier = Modifier
                            .width(215.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.verticalGradient(listOf(bgStart, Color(0xFF0F172A))))
                            .border(1.dp, borderCol, RoundedCornerShape(14.dp))
                            .clickable { onPlayFootballMatch(match) }
                            .padding(11.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = match.statusLabel,
                                color = if (match.isLive) Color(0xFFFCA5A5) else Color(0xFFFDE68A),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Black,
                                maxLines = 1
                            )
                            if (match.commentator.isNotBlank()) {
                                Text(
                                    text = "🎙 ${match.commentator}",
                                    color = Color(0xFF86EFAC),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                        Text(
                            text = "${match.homeTeam} vs ${match.awayTeam}",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = match.tournament,
                            color = Color(0xFF94A3B8),
                            fontSize = 10.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun AtvPinPairingOverlay(
    targetIp: String,
    targetName: String,
    onPairedStatusChanged: (String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pinInput by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var waitingForPin by remember { mutableStateOf(false) }
    var isPairedNow by remember(targetIp) { mutableStateOf(AtvRemoteV2Client.isPaired(context, targetIp)) }
    var statusMsg by remember(targetIp) {
        mutableStateOf(
            if (isPairedNow) "✅ $targetName ($targetIp) đã được ghép đôi chuẩn Google TV Remote (:6466)!"
            else "Ghép mã PIN 6 ký tự 1 lần để điều khiển mọi Android TV / Google TV không cần cài app hay bật ADB."
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE0000000))
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 540.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(18.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("🔐 GHÉP MÃ PIN GOOGLE TV (:6466)", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
                ModularSmallBtn("✕ ĐÓNG", onClose)
            }

            Text(
                text = "Thiết bị đích: $targetName ($targetIp)",
                color = Color(0xFF93C5FD),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )

            Text(text = statusMsg, color = Color(0xFFBAE6FD), fontSize = 11.sp)

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF0284C7))
                    .border(1.dp, Color(0xFF7DD3FC), RoundedCornerShape(12.dp))
                    .clickable(enabled = !busy) {
                        busy = true
                        statusMsg = "⏳ Đang gọi bảng mã PIN 6 ký tự lên màn hình $targetName..."
                        scope.launch {
                            val (ok, msg) = withContext(Dispatchers.IO) {
                                AtvRemoteV2Client.startPairing(context, targetIp)
                            }
                            busy = false
                            waitingForPin = ok
                            statusMsg = msg
                            onPairedStatusChanged(msg)
                        }
                    }
                    .padding(vertical = 12.dp, horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (busy && !waitingForPin) "⏳ ĐANG GỌI MÃ PIN..." else "📺 BƯỚC 1: HIỆN MÃ PIN 6 KÝ TỰ TRÊN TIVI",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black
                )
            }

            OutlinedTextField(
                value = pinInput,
                onValueChange = { raw ->
                    pinInput = raw.uppercase(Locale.ROOT).filter { it in '0'..'9' || it in 'A'..'F' }.take(6)
                },
                label = { Text("Bước 2: Nhập 6 ký tự PIN trên Tivi (0–9, A–F)") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFF38BDF8),
                    unfocusedBorderColor = Color(0xFF475569),
                    focusedLabelColor = Color(0xFF7DD3FC),
                    unfocusedLabelColor = Color(0xFF94A3B8)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (pinInput.length == 6) Color(0xFF15803D) else Color(0xFF1E293B))
                    .border(1.dp, if (pinInput.length == 6) Color(0xFF4ADE80) else Color(0x4464748B), RoundedCornerShape(12.dp))
                    .clickable(enabled = !busy && pinInput.length == 6) {
                        busy = true
                        statusMsg = "⏳ Đang xác thực SHA-256 mTLS với $targetName..."
                        scope.launch {
                            val (ok, msg) = withContext(Dispatchers.IO) {
                                AtvRemoteV2Client.finishPairing(context, targetIp, pinInput)
                            }
                            busy = false
                            isPairedNow = AtvRemoteV2Client.isPaired(context, targetIp)
                            statusMsg = msg
                            onPairedStatusChanged(msg)
                            if (ok) {
                                waitingForPin = false
                                pinInput = ""
                            }
                        }
                    }
                    .padding(vertical = 12.dp, horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "✅ XÁC NHẬN MÃ PIN & LƯU KẾT NỐI",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }
    }
}

@Composable
fun PowerAndExitOverlay(
    activeTargetName: String,
    activeTargetIp: String,
    isWifiTarget: Boolean,
    powerOffOnDisconnect: Boolean,
    isBusy: Boolean,
    onShutdownTvAndExitApp: () -> Unit,
    onShutdownTvOnly: () -> Unit,
    onWakeTvOnly: () -> Unit,
    onExitAppOnly: () -> Unit,
    onTogglePowerOffOnDisconnect: (Boolean) -> Unit,
    onClose: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE0000000))
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFFF87171), RoundedCornerShape(18.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("🔴 TẮT TIVI / TV BOX & THOÁT APP", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Black)
                ModularSmallBtn("✕ ĐÓNG", onClose)
            }

            Text(
                text = if (isWifiTarget) {
                    "Đang liên kết: $activeTargetName ($activeTargetIp)"
                } else {
                    "Đang ở chế độ Máy này (chưa khóa phiên Tivi Wi-Fi)"
                },
                color = Color(0xFF93C5FD),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xFFDC2626), Color(0xFF991B1B))))
                    .border(1.5.dp, Color(0xFFFCA5A5), RoundedCornerShape(14.dp))
                    .clickable(enabled = !isBusy, onClick = onShutdownTvAndExitApp)
                    .padding(vertical = 13.dp, horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = if (isBusy) "⏳ ĐANG TẮT TIVI & ĐÓNG APP..." else "🔴 TẮT ${activeTargetName.uppercase(Locale.ROOT)} & THOÁT APP",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Ngắt đường truyền · đưa Tivi & TV Box về Standby · đóng sạch DuyBox",
                        color = Color(0xFFFEE2E2),
                        fontSize = 10.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF7C2D12))
                        .border(1.dp, Color(0xFFFB923C), RoundedCornerShape(12.dp))
                        .clickable(enabled = !isBusy, onClick = onShutdownTvOnly)
                        .padding(vertical = 11.dp, horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("📺 Chỉ Tắt Tivi/Box", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF14532D))
                        .border(1.dp, Color(0xFF4ADE80), RoundedCornerShape(12.dp))
                        .clickable(enabled = !isBusy, onClick = onWakeTvOnly)
                        .padding(vertical = 11.dp, horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("⚡ Bật Lại Tivi/Box", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1E293B))
                    .border(1.dp, Color(0xFF64748B), RoundedCornerShape(12.dp))
                    .clickable(enabled = !isBusy, onClick = onExitAppOnly)
                    .padding(vertical = 11.dp, horizontal = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("✕ Chỉ Thoát App DuyBox (Giữ Tivi đang mở)", color = Color(0xFFE2E8F0), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (powerOffOnDisconnect) Color(0xFF0E7490) else Color(0xFF172033))
                    .border(1.dp, if (powerOffOnDisconnect) Color(0xFF38BDF8) else Color(0x4464748B), RoundedCornerShape(12.dp))
                    .clickable { onTogglePowerOffOnDisconnect(!powerOffOnDisconnect) }
                    .padding(vertical = 10.dp, horizontal = 12.dp)
            ) {
                Text(
                    text = if (powerOffOnDisconnect) {
                        "✓ Khi bấm \"Ngắt truyền\" tự động Tắt Tivi & Tắt Box: ĐANG BẬT"
                    } else {
                        "⚪ Khi bấm \"Ngắt truyền\" tự động Tắt Tivi & Tắt Box: ĐANG TẮT"
                    },
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
fun UsbShareAssistOverlay(
    prompt: DuyBoxHardwareCore.UsbTetherResult.RootRequired,
    onOpenKernelSu: () -> Unit,
    onOpenSamsungTether: () -> Unit,
    onOpenAirplaneSettings: () -> Unit,
    onClose: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE0000000))
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(18.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("🌐 MỞ KHÓA BẬT/TẮT CHIA SẺ USB 1 CHẠM", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black)
                ModularSmallBtn("✕ ĐÓNG", onClose)
            }

            if (prompt.hasKernelSu || prompt.hasMagisk) {
                val mgrName = if (prompt.hasKernelSu) "KernelSU" else "Magisk"
                Text(
                    text = "Máy đang dùng $mgrName (mặc định ẩn quyền su và không tự bật bảng hỏi). Anh chỉ cần mở $mgrName → mục Superuser → gạt BẬT cho DuyBox Ultra 1 lần duy nhất để bật/tắt chia sẻ USB 1 chạm ngay cả khi bật Chế độ Máy bay!",
                    color = Color(0xFFBAE6FD),
                    fontSize = 11.sp
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(13.dp))
                        .background(Color(0xFF15803D))
                        .border(1.5.dp, Color(0xFF4ADE80), RoundedCornerShape(13.dp))
                        .clickable(onClick = onOpenKernelSu)
                        .padding(vertical = 12.dp, horizontal = 14.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "🔑 MỞ ${mgrName.uppercase(Locale.ROOT)} → BẬT QUYỀN CHO DUYBOX ULTRA",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center
                    )
                }
            }

            if (prompt.airplaneModeOn) {
                Text(
                    text = "✈️ Lưu ý Cài đặt gốc Samsung: Chế độ Máy bay đang BẬT nên Samsung làm mờ không cho gạt công tắc \"Kết nối USB internet\". Nếu gạt bằng Cài đặt Samsung, hãy tắt Chế độ Máy bay trước.",
                    color = Color(0xFFFDE68A),
                    fontSize = 11.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1E293B))
                        .border(1.dp, Color(0xFF38BDF8), RoundedCornerShape(12.dp))
                        .clickable(onClick = onOpenSamsungTether)
                        .padding(vertical = 11.dp, horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("⚙️ Chia sẻ kết nối Samsung", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                }
                if (prompt.airplaneModeOn) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF78350F))
                            .border(1.dp, Color(0xFFFBBF24), RoundedCornerShape(12.dp))
                            .clickable(onClick = onOpenAirplaneSettings)
                            .padding(vertical = 11.dp, horizontal = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("✈️ Cài đặt Máy bay", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }
}

@Composable
fun ModularSmallBtn(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1E293B))
            .border(1.dp, Color(0x4438BDF8), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp)
    ) {
        Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

// [VERIFIED-GOLDEN: duytv-grade-voice-assistant-live-overlay | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
@Composable
fun VoiceAssistantLiveOverlay(
    state: VoiceAntiNoiseBridge.VoiceLiveUiState,
    onDismiss: () -> Unit
) {
    if (state is VoiceAntiNoiseBridge.VoiceLiveUiState.Idle) return

    val transition = rememberInfiniteTransition(label = "voice_wave")
    val bar1 by transition.animateFloat(
        initialValue = 0.25f, targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(380, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b1"
    )
    val bar2 by transition.animateFloat(
        initialValue = 0.95f, targetValue = 0.30f,
        animationSpec = infiniteRepeatable(tween(310, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b2"
    )
    val bar3 by transition.animateFloat(
        initialValue = 0.35f, targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(430, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b3"
    )
    val bar4 by transition.animateFloat(
        initialValue = 0.85f, targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(350, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "b4"
    )

    val borderColor = when (state) {
        is VoiceAntiNoiseBridge.VoiceLiveUiState.Listening -> Color(0xFF22C55E)
        is VoiceAntiNoiseBridge.VoiceLiveUiState.Processing -> Color(0xFF38BDF8)
        is VoiceAntiNoiseBridge.VoiceLiveUiState.Result ->
            if (state.isFollowUpGreeting) Color(0xFF4ADE80) else Color(0xFF38BDF8)
        else -> Color(0xFF38BDF8)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 18.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(
                    Brush.verticalGradient(listOf(Color(0xF50F172A), Color(0xF5020617)))
                )
                .border(2.dp, borderColor, RoundedCornerShape(20.dp))
                .padding(horizontal = 15.dp, vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // Vòng tròn Micro phát sáng + Sóng âm 4 cột chuyển động trực tiếp như DuyTV
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(borderColor.copy(alpha = 0.22f))
                            .border(1.5.dp, borderColor, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("🎙️", fontSize = 15.sp)
                    }
                    Row(
                        modifier = Modifier.height(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        val animateBars = state is VoiceAntiNoiseBridge.VoiceLiveUiState.Listening ||
                            state is VoiceAntiNoiseBridge.VoiceLiveUiState.Processing
                        listOf(bar1, bar2, bar3, bar4).forEach { frac ->
                            val h = if (animateBars) (20f * frac).dp else 6.dp
                            Box(
                                modifier = Modifier
                                    .width(3.5.dp)
                                    .height(h)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(borderColor)
                            )
                        }
                    }
                    val headerTitle = when (state) {
                        is VoiceAntiNoiseBridge.VoiceLiveUiState.Listening ->
                            if (state.isFollowUp) "🟢 ${state.wakeName} ĐANG NGHE LỆNH → ${state.targetTvName}"
                            else "🎙️ ĐANG NGHE GIỌNG NÓI → ${state.targetTvName}"
                        is VoiceAntiNoiseBridge.VoiceLiveUiState.Processing ->
                            "⚡ ĐANG THỰC THI TRÊN ${state.targetTvName.uppercase(Locale.ROOT)}"
                        is VoiceAntiNoiseBridge.VoiceLiveUiState.Result ->
                            if (state.isFollowUpGreeting) "🗣️ TRỢ LÝ TRẢ LỜI — MỜI ANH NÓI LỆNH"
                            else "✅ ĐÃ THỰC THI LỆNH GIỌNG NÓI"
                        else -> ""
                    }
                    Text(
                        text = headerTitle,
                        color = borderColor,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color(0xFF1E293B))
                        .clickable(onClick = onDismiss)
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text("✕", color = Color(0xFFCBD5E1), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            when (state) {
                is VoiceAntiNoiseBridge.VoiceLiveUiState.Listening -> {
                    val mainLine = state.partialText.ifBlank {
                        "Hãy nói câu lệnh (vd: \"Mở đài Vĩnh Long\", \"Mở phim lẻ\", \"Tăng âm lượng 50\")..."
                    }
                    Text(
                        text = if (state.partialText.isNotBlank()) "“${state.partialText}”" else mainLine,
                        color = if (state.partialText.isNotBlank()) Color.White else Color(0xFF94A3B8),
                        fontSize = if (state.partialText.isNotBlank()) 16.sp else 12.sp,
                        fontWeight = if (state.partialText.isNotBlank()) FontWeight.Black else FontWeight.Medium
                    )
                }
                is VoiceAntiNoiseBridge.VoiceLiveUiState.Processing -> {
                    Text(
                        text = "“${state.heardText}”",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Black
                    )
                }
                is VoiceAntiNoiseBridge.VoiceLiveUiState.Result -> {
                    if (state.heardText.isNotBlank()) {
                        Text(
                            text = "🗣️ Anh nói: “${state.heardText}”",
                            color = Color(0xFFCBD5E1),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = state.replyBanner,
                        color = Color.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Black
                    )
                }
                else -> {}
            }
        }
    }
}
// [/VERIFIED-GOLDEN]

// [VERIFIED-GOLDEN: phone-gemini-copilot-ui-overlays | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
@Composable
fun PhoneGeminiCoPilotOverlay(
    targetTvName: String,
    nowPlayingTitle: String,
    onFeedback: (String) -> Unit,
    onOpenMemoryPanel: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var capabilities by remember { mutableStateOf(PhoneGeminiBridgeEngine.detectInstalledPhoneAi(context)) }
    var promptInput by remember { mutableStateOf("") }
    var showBrainConfig by remember { mutableStateOf(false) }
    var apiKeyInput by remember { mutableStateOf(PhoneGeminiBridgeEngine.getGeminiApiKey(context)) }
    var lanUrlInput by remember { mutableStateOf(PhoneGeminiBridgeEngine.getLanAiUrl(context)) }
    var liveReply by remember {
        mutableStateOf(
            if (capabilities.hasGeminiApp || capabilities.hasFloatingGeminiAssist) {
                "✅ Đã liên kết ${capabilities.companionAiLabels.joinToString(", ")} cài sẵn trên điện thoại! Anh có thể bật Gemini Live nổi 1 chạm hoặc nói thẳng yêu cầu."
            } else {
                "⚡ DuyAI Ngữ Cảnh 0ms đã sẵn sàng điều khiển $targetTvName."
            }
        )
    }
    var busy by remember { mutableStateOf(false) }

    val quickPrompts = remember {
        listOf(
            "🎬 InSight: Phim này nói về gì?" to "phim này nói về gì",
            "🗣️ Bật Rõ lời thoại AI" to "bật rõ lời thoại",
            "🌤️ Thời tiết hôm nay" to "thời tiết hôm nay thế nào",
            "🗓️ Hôm nay Âm lịch ngày mấy?" to "hôm nay âm lịch ngày mấy",
            "⭐ Kênh quen xem giờ này" to "mở kênh quen thuộc",
            "⚽ Có trận nào đang đá?" to "hôm nay có trận bóng đá nào không",
            "🎬 Tối nay có phim gì hay?" to "tối nay có phim gì hay",
            "🔋 Kiểm tra Pin & Nhiệt độ" to "kiểm tra pin tivi box"
        )
    }

    val runSmartQuery: (String) -> Unit = { rawQ ->
        val q = rawQ.trim()
        if (q.isNotEmpty() && !busy) {
            busy = true
            liveReply = "⏳ Đang phối hợp DuyAI x Gemini xử lý: \"$q\"..."
            scope.launch {
                val res = VoiceAntiNoiseBridge.executeNaturalCommand(context, q, requireWakeWord = false)
                busy = false
                liveReply = res
                onFeedback(res)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE2000000))
            .padding(12.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF0F172A), Color(0xFF020617))))
                .border(1.5.dp, Color(0xFFA855F7), RoundedCornerShape(20.dp))
                .verticalScroll(rememberScrollState())
                .padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "✨ GEMINI TRÊN MÁY × DUYAI ($targetTvName)",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ModularSmallBtn("📌 Ghi nhớ", onOpenMemoryPanel)
                    ModularSmallBtn("✕ ĐÓNG", onClose)
                }
            }

            // Huy hiệu các AI phát hiện trực tiếp trên điện thoại
            Text(
                text = "${capabilities.summaryBadge()} · Đang phát: ${nowPlayingTitle.ifBlank { "Trang chủ" }}",
                color = Color(0xFFD8B4FE),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold
            )

            // Nút Hero: Bật thẳng Google Gemini Live Nổi đè lên màn hình (tự nhả Micro DuyBox 150ms chống xung đột!)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        Brush.horizontalGradient(listOf(Color(0xFF7C3AED), Color(0xFF2563EB)))
                    )
                    .border(1.5.dp, Color(0xFFC4B5FD), RoundedCornerShape(14.dp))
                    .clickable(enabled = !busy) {
                        scope.launch {
                            val (_, msg) = PhoneGeminiBridgeEngine.launchFloatingPhoneGeminiLive(context)
                            liveReply = msg
                            onFeedback(msg)
                        }
                    }
                    .padding(vertical = 12.dp, horizontal = 14.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "🎙️ BẬT GOOGLE GEMINI LIVE NỔI TRÊN MÀN HÌNH (1 CHẠM)",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center
                )
            }

            // Phím gợi ý ngữ cảnh thông minh 1 chạm
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                quickPrompts.forEach { (chipLabel, cmd) ->
                    ModularSmallBtn(chipLabel) { runSmartQuery(cmd) }
                }
            }

            OutlinedTextField(
                value = promptInput,
                onValueChange = { promptInput = it },
                label = { Text("Hỏi Gemini / Ra lệnh tự nhiên (vd: nhỏ tiếng rồi mở đài Vĩnh Long)") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFFA855F7),
                    unfocusedBorderColor = Color(0xFF475569),
                    focusedLabelColor = Color(0xFFD8B4FE),
                    unfocusedLabelColor = Color(0xFF94A3B8)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0284C7))
                        .border(1.dp, Color(0xFF7DD3FC), RoundedCornerShape(12.dp))
                        .clickable(enabled = !busy && promptInput.isNotBlank()) {
                            val q = promptInput
                            promptInput = ""
                            runSmartQuery(q)
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("🚀 THỰC THI NGAY", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Black)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF4C1D95))
                        .border(1.dp, Color(0xFFC4B5FD), RoundedCornerShape(12.dp))
                        .clickable(enabled = !busy) {
                            val q = promptInput.trim()
                            promptInput = ""
                            scope.launch {
                                val (_, msg) = if (q.isNotEmpty()) {
                                    PhoneGeminiBridgeEngine.handoffQuestionToPhoneGemini(context, q, targetTvName, nowPlayingTitle)
                                } else {
                                    PhoneGeminiBridgeEngine.launchFloatingPhoneGeminiLive(context)
                                }
                                liveReply = msg
                                onFeedback(msg)
                            }
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("✨ HỎI APP GEMINI TRÊN MÁY", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
                }
            }

            Text(
                text = liveReply,
                color = Color(0xFFBAE6FD),
                fontSize = 11.sp
            )

            Text(
                text = "💡 Mẹo 2 chiều: Trong app Google Gemini trên máy, anh bấm Chia sẻ (Share) → chọn \"📺 Chiếu lên Tivi (DuyBox)\" là phim/kênh Gemini vừa gợi ý sẽ tự mở thẳng lên $targetTvName!",
                color = Color(0xFF86EFAC),
                fontSize = 10.5.sp
            )

            // Mở rộng tùy chọn kết nối Gemini 2.5 Flash trực tiếp / LAN AI Pool
            ModularSmallBtn(
                if (showBrainConfig) "▲ Ẩn cấu hình khóa Gemini 2.5 / LAN AI Pool"
                else "🔑 Tùy chọn nâng cao: Gemini 2.5 Flash API / LAN Pool (trả lời thẳng trong app)"
            ) {
                showBrainConfig = !showBrainConfig
            }

            if (showBrainConfig) {
                OutlinedTextField(
                    value = apiKeyInput,
                    onValueChange = { apiKeyInput = it },
                    label = { Text("Google Gemini API Key (AIza... - tùy chọn)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0xFF475569),
                        focusedLabelColor = Color(0xFF7DD3FC),
                        unfocusedLabelColor = Color(0xFF94A3B8)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = lanUrlInput,
                    onValueChange = { lanUrlInput = it },
                    label = { Text("Ollama / LAN AI URL (vd: http://127.0.0.1:11434 hoặc http://192.168.1.239:8100)") },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0xFF475569),
                        focusedLabelColor = Color(0xFF7DD3FC),
                        unfocusedLabelColor = Color(0xFF94A3B8)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ModularSmallBtn("💾 LƯU CẤU HÌNH GEMINI BRAIN") {
                        PhoneGeminiBridgeEngine.saveAiBrainConfig(context, lanUrlInput, apiKeyInput)
                        lanUrlInput = PhoneGeminiBridgeEngine.getLanAiUrl(context)
                        capabilities = PhoneGeminiBridgeEngine.detectInstalledPhoneAi(context)
                        liveReply = "✅ Đã lưu cấu hình Gemini 2.5 / Local AI Brain!"
                        onFeedback(liveReply)
                    }
                    ModularSmallBtn("⚡ TỰ DÒ AI CỤC BỘ (:11434)") {
                        scope.launch {
                            val msg = PhoneGeminiBridgeEngine.autoProbeAndConfigureLocalOrLanAi(context)
                            lanUrlInput = PhoneGeminiBridgeEngine.getLanAiUrl(context)
                            capabilities = PhoneGeminiBridgeEngine.detectInstalledPhoneAi(context)
                            liveReply = msg
                            onFeedback(msg)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun GeminiSharedSuggestionsOverlay(
    suggestions: List<PhoneGeminiBridgeEngine.GeminiCastSuggestion>,
    targetTvName: String,
    onPickSuggestion: (PhoneGeminiBridgeEngine.GeminiCastSuggestion) -> Unit,
    onClose: () -> Unit
) {
    if (suggestions.isEmpty()) return

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE0000000))
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFFA855F7), RoundedCornerShape(18.dp))
                .padding(15.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "✨ GỢI Ý TỪ GEMINI → CHIẾU LÊN ${targetTvName.uppercase(Locale.ROOT)}",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Black,
                    modifier = Modifier.weight(1f)
                )
                ModularSmallBtn("✕ ĐÓNG", onClose)
            }
            Text(
                text = "Chạm 1 mục bất kỳ để mở ngay trên $targetTvName:",
                color = Color(0xFFD8B4FE),
                fontSize = 11.sp
            )
            suggestions.forEach { item ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF1E293B))
                        .border(1.dp, Color(0xFF7DD3FC), RoundedCornerShape(12.dp))
                        .clickable { onPickSuggestion(item) }
                        .padding(vertical = 11.dp, horizontal = 13.dp)
                ) {
                    Text(
                        text = item.title,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
// [/VERIFIED-GOLDEN]
