package com.duytv.app.ui.screens

import android.annotation.SuppressLint
import android.content.Context
import android.view.LayoutInflater
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.duytv.app.R
import com.duytv.app.data.TvChannel
import com.duytv.app.util.HardwareOptimizer
import com.duytv.app.util.HlsAdBlockEngine

/**
 * Chế độ Đa Màn Hình Multiview (2 hoặc 4 kênh song song — phong cách TiviMate / UHF):
 * - Bắt buộc Hardware-Gated theo SocQuirkProfile.maxConcurrentHardwareDecoders:
 *   + TV < 2.6GB RAM (Sharp Android 8, TV Box 1.5GB) hoặc Rockchip/Allwinner -> khóa an toàn chống OOM/CodecException.
 *   + >= 2.8GB RAM (NVIDIA SHIELD TV) -> 2 màn hình song song.
 *   + >= 5.5GB RAM (Xiaomi Pad 7 Pro, Galaxy Z Fold, Flagships) -> tùy chọn 2 hoặc 4 màn hình (2x2).
 * - Chạm hoặc focus vào khung nào -> tự động bật tiếng khung đó và tắt tiếng các khung còn lại.
 */
@OptIn(UnstableApi::class)
@Composable
fun MultiviewScreen(
    channels: List<TvChannel>,
    onExpandChannel: (TvChannel) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val quirk = remember(context) { HardwareOptimizer.getSocQuirkProfile(context) }
    val hw = remember(context) { HardwareOptimizer.getProfile(context) }

    if (quirk.maxConcurrentHardwareDecoders < 2 || channels.size < 2) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color(0xFF0A0D14))
                .padding(32.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "🛡️ BẢO VỆ PHẦN CỨNG — ĐA MÀN HÌNH ĐƯỢC KHÓA AN TOÀN",
                    color = Color(0xFFFACC15),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "Thiết bị hiện tại (${hw.socFamily.displayName} · ${hw.totalRamMb} MB RAM) hỗ trợ tối ưu ${quirk.maxConcurrentHardwareDecoders} bộ giải mã video phần cứng đồng thời.\nDuyTV tự khóa Multiview để tránh tràn RAM/OOM và đảm bảo phát 1 kênh siêu mượt.",
                    color = Color(0xFFCBD5E1),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 640.dp)
                )
                Spacer(Modifier.height(20.dp))
                MultiviewPillButton(text = "← QUAY LẠI TRANG CHỦ", active = true, onClick = onBack)
            }
        }
        return
    }

    val maxSlots = quirk.maxConcurrentHardwareDecoders.coerceAtMost(4)
    var slotCount by remember(maxSlots) { mutableIntStateOf(if (maxSlots >= 4) 4 else 2) }
    var activeAudioSlot by remember { mutableIntStateOf(0) }
    var slotChannelIndices by remember(channels) {
        mutableStateOf(List(4) { i -> i % channels.size.coerceAtLeast(1) })
    }

    val activeSlots = slotChannelIndices.take(slotCount).map { channels[it % channels.size] }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(10.dp)
    ) {
        // Control Header
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MultiviewPillButton(text = "← THOÁT", active = false, onClick = onBack)
                Text(
                    text = "📺 MULTIVIEW (${slotCount} KÊNH · ${hw.socFamily.displayName})",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MultiviewPillButton(text = "2 MÀN HÌNH", active = slotCount == 2, onClick = {
                    slotCount = 2
                    if (activeAudioSlot >= 2) activeAudioSlot = 0
                })
                if (maxSlots >= 4) {
                    MultiviewPillButton(text = "4 MÀN HÌNH (2×2)", active = slotCount == 4, onClick = { slotCount = 4 })
                }
                MultiviewPillButton(text = "⛶ TOÀN MÀN HÌNH", active = false, onClick = {
                    activeSlots.getOrNull(activeAudioSlot)?.let(onExpandChannel)
                })
            }
        }

        // Video Grid
        if (slotCount == 2) {
            Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                activeSlots.forEachIndexed { idx, ch ->
                    MultiviewCell(
                        context = context,
                        channel = ch,
                        isAudioActive = idx == activeAudioSlot,
                        onSelectAudio = { activeAudioSlot = idx },
                        onNextChannel = {
                            slotChannelIndices = slotChannelIndices.toMutableList().also { list ->
                                list[idx] = (list[idx] + 1) % channels.size
                            }
                        },
                        onExpand = { onExpandChannel(ch) },
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in 0..1) {
                    Row(modifier = Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (col in 0..1) {
                            val idx = row * 2 + col
                            val ch = activeSlots[idx]
                            MultiviewCell(
                                context = context,
                                channel = ch,
                                isAudioActive = idx == activeAudioSlot,
                                onSelectAudio = { activeAudioSlot = idx },
                                onNextChannel = {
                                    slotChannelIndices = slotChannelIndices.toMutableList().also { list ->
                                        list[idx] = (list[idx] + 1) % channels.size
                                    }
                                },
                                onExpand = { onExpandChannel(ch) },
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            )
                        }
                    }
                }
            }
        }
    }
}

@SuppressLint("InflateParams")
@OptIn(UnstableApi::class)
@Composable
private fun MultiviewCell(
    context: Context,
    channel: TvChannel,
    isAudioActive: Boolean,
    onSelectAudio: () -> Unit,
    onNextChannel: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val player = remember(context) {
        val compactLoadControl = DefaultLoadControl.Builder()
            .setAllocator(DefaultAllocator(true, 32 * 1024))
            .setBufferDurationsMs(1500, 6000, 500, 1000)
            .setTargetBufferBytes(6 * 1024 * 1024)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        ExoPlayer.Builder(context)
            .setLoadControl(compactLoadControl)
            .build()
    }

    LaunchedEffect(channel.streamUrl, player) {
        try {
            val url = channel.streamUrl
            val ds = HlsAdBlockEngine.buildAdBlockingDataSourceFactory(context, "DuyTV-Multiview/2.15", emptyMap())
            val errPolicy = HlsAdBlockEngine.FastFailLiveLoadErrorPolicy(isLive = true)
            val item = MediaItem.fromUri(url)
            val src = if (url.contains(".m3u8", ignoreCase = true)) {
                HlsMediaSource.Factory(ds)
                    .setAllowChunklessPreparation(HlsAdBlockEngine.isChunklessAllowedForUrl(url))
                    .setLoadErrorHandlingPolicy(errPolicy)
                    .createMediaSource(item)
            } else {
                DefaultMediaSourceFactory(ds).setLoadErrorHandlingPolicy(errPolicy).createMediaSource(item)
            }
            player.setMediaSource(src)
            player.prepare()
            player.playWhenReady = true
        } catch (_: Exception) {}
    }

    LaunchedEffect(isAudioActive, player) {
        player.volume = if (isAudioActive) 1f else 0f
    }

    DisposableEffect(player) {
        onDispose {
            try { player.release() } catch (_: Exception) {}
        }
    }

    val inter = remember { MutableInteractionSource() }
    val isFoc by inter.collectIsFocusedAsState()
    LaunchedEffect(isFoc) { if (isFoc) onSelectAudio() }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0B0E17))
            .border(
                width = if (isAudioActive || isFoc) 2.5.dp else 1.dp,
                color = if (isAudioActive) Color(0xFF00E676) else Color(0x33FFFFFF),
                shape = RoundedCornerShape(10.dp)
            )
            .clickable(interactionSource = inter, indication = null) { onSelectAudio() }
    ) {
        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null) as PlayerView).apply {
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
                    this.player = player
                }
            },
            update = { pv -> if (pv.player !== player) pv.player = player },
            modifier = Modifier.fillMaxSize()
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .background(Color(0xAA000000))
                .padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = (if (isAudioActive) "🔊 " else "🔇 ") + channel.name,
                color = if (isAudioActive) Color(0xFF00E676) else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MultiviewPillButton(text = "ĐỔI KÊNH", active = false, onClick = onNextChannel)
                MultiviewPillButton(text = "⛶", active = false, onClick = onExpand)
            }
        }
    }
}

@Composable
private fun MultiviewPillButton(text: String, active: Boolean, onClick: () -> Unit) {
    val inter = remember { MutableInteractionSource() }
    val isFoc by inter.collectIsFocusedAsState()
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .background(
                when {
                    isFoc -> Color(0xFFE50914)
                    active -> Color(0xFF1D4ED8)
                    else -> Color(0xCC1E293B)
                }
            )
            .border(1.dp, if (isFoc) Color.White else Color(0x33FFFFFF), RoundedCornerShape(7.dp))
            .clickable(interactionSource = inter, indication = null, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
