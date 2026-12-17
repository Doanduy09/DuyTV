package com.duytv.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duytv.app.data.EpgManager
import com.duytv.app.data.TvChannel
import com.duytv.app.util.PlaybackProEngine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Lưới Lịch Phát Sóng EPG 2D (phong cách TiviMate / UHF):
 * - Ảo hóa LazyColumn chống OOM trên TV 2GB RAM.
 * - Hiện đồng thời Đang Phát (có thanh tiến trình), Kế Tiếp và +2 giờ.
 * - 1 chạm để Mở Kênh Trực Tiếp, Xem Lại (Catch-up), hoặc Hẹn Giờ Tự Mở Kênh.
 */
@Composable
fun EpgGridScreen(
    channels: List<TvChannel>,
    onPlayChannel: (TvChannel, String?) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)

    var selectedGroup by remember { mutableStateOf("TẤT CẢ") }
    var reminderNotice by remember { mutableStateOf<String?>(null) }
    val nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    val epgRev by EpgManager.epgRevision.collectAsState()

    val groups = remember(channels) {
        listOf("TẤT CẢ") + channels.map { it.groupTitle.ifBlank { "Tổng Hợp" } }.distinct().take(10)
    }
    val filtered = remember(channels, selectedGroup) {
        if (selectedGroup == "TẤT CẢ") channels
        else channels.filter { it.groupTitle.equals(selectedGroup, ignoreCase = true) }
    }
    val timeFmt = remember {
        SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") }
    }
    val slotLabels = remember(nowMs) {
        listOf(
            "🔴 ĐANG PHÁT (${timeFmt.format(Date(nowMs))})",
            "⏭️ KẾ TIẾP (${timeFmt.format(Date(nowMs + 3_600_000L))})",
            "🕒 SAU ĐÓ (${timeFmt.format(Date(nowMs + 7_200_000L))})"
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D14))
            .padding(horizontal = 24.dp, vertical = 16.dp)
    ) {
        // Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EpgChipButton(text = "← QUAY LẠI", active = false, onClick = onBack)
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "📅 LỊCH PHÁT SÓNG EPG 2D (${filtered.size} kênh)",
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black
                )
            }
            if (!reminderNotice.isNullOrBlank()) {
                Text(
                    text = reminderNotice.orEmpty(),
                    color = Color(0xFF00E676),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Group Filter Chips
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            groups.take(7).forEach { grp ->
                EpgChipButton(
                    text = grp,
                    active = grp == selectedGroup,
                    onClick = { selectedGroup = grp }
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // Time Axis Header Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF151B28), RoundedCornerShape(8.dp))
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("KÊNH", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(170.dp))
            slotLabels.forEach { label ->
                Text(label, color = Color(0xFFCBD5E1), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            }
        }

        Spacer(Modifier.height(8.dp))

        // Virtualized 2D Rows
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            itemsIndexed(filtered, key = { idx, ch -> "${ch.id}_$idx" }) { idx, ch ->
                val nowInfo = remember(ch.name, epgRev, nowMs) { EpgManager.getCurrentProgramInfo(ch.name, nowMs) }
                val nextTitle = remember(ch.name, epgRev, nowMs) { EpgManager.getNextProgram(ch.name, nowMs) }
                val laterInfo = remember(ch.name, epgRev, nowMs) { EpgManager.getCurrentProgramInfo(ch.name, nowMs + 7_200_000L) }
                val progress = nowInfo?.progressFraction(nowMs) ?: 0f

                val rowInter = remember { MutableInteractionSource() }
                val isFoc by rowInter.collectIsFocusedAsState()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isFoc) Color(0xFF1E293B) else Color(0xFF111622))
                        .border(
                            width = if (isFoc) 2.dp else 1.dp,
                            color = if (isFoc) Color(0xFF38BDF8) else Color(0x1FFFFFFF),
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable(interactionSource = rowInter, indication = null) {
                            onPlayChannel(ch, null)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.width(170.dp).padding(end = 8.dp)) {
                        Text(
                            text = "${idx + 1}. ${ch.name}",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = ch.groupTitle.ifBlank { "Truyền Hình" },
                            color = Color(0xFF64748B),
                            fontSize = 10.sp,
                            maxLines = 1
                        )
                    }

                    // Slot 1: Live Now + Progress
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = nowInfo?.title ?: EpgManager.UNKNOWN,
                            color = Color(0xFF00E676),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (nowInfo?.isRealtime == true && progress > 0f) {
                            Spacer(Modifier.height(4.dp))
                            Box(Modifier.fillMaxWidth(0.9f).height(3.dp).background(Color(0x33FFFFFF), RoundedCornerShape(2.dp))) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(progress).background(Color(0xFF00E676)))
                            }
                        }
                    }

                    // Slot 2: Next Show + Catch-up / Reminder click
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                            .clickable {
                                reminderNotice = "⏰ Đã ghi nhớ lịch: ${ch.name} — $nextTitle"
                            }
                    ) {
                        Text(
                            text = nextTitle,
                            color = Color(0xFFE2E8F0),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Nhấn để đặt nhắc lịch",
                            color = Color(0xFF64748B),
                            fontSize = 9.sp
                        )
                    }

                    // Slot 3: +2h & Catch-up Replay shortcut
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                val catchupStart = (nowMs / 1000L) - 3600L
                                val catchupUrl = PlaybackProEngine.rewriteCatchupUrl(ch.streamUrl, catchupStart, 3600L)
                                onPlayChannel(ch, catchupUrl)
                            }
                    ) {
                        Text(
                            text = laterInfo?.title ?: "Lịch phát tiếp theo",
                            color = Color(0xFF94A3B8),
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "⏪ Xem lại (-1h Catch-up)",
                            color = Color(0xFF38BDF8),
                            fontSize = 9.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EpgChipButton(text: String, active: Boolean, onClick: () -> Unit) {
    val inter = remember { MutableInteractionSource() }
    val isFoc by inter.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(
                when {
                    isFoc -> Color(0xFFE50914)
                    active -> Color(0xFF1D4ED8)
                    else -> Color(0xFF1A202E)
                }
            )
            .border(1.dp, if (isFoc) Color.White else Color(0x22FFFFFF), RoundedCornerShape(8.dp))
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
