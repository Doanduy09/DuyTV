package com.duytv.app.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.duytv.app.data.EpgManager
import com.duytv.app.data.TvChannel
import com.duytv.app.util.ChannelLogoResolver

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvChannelCard(
    channel: TvChannel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    epgMinuteBucket: Long = System.currentTimeMillis() / 60_000L,
    epgRevision: Int = 0,
    onLongClick: (() -> Unit)? = null
) {
    val inter = remember { MutableInteractionSource() }
    val isFoc by inter.collectIsFocusedAsState()
    val isPress by inter.collectIsPressedAsState()
    val isHighlighted = isFoc || isPress
    val totalSources = remember(channel) { channel.allStreamUrls().size }
    val effectiveLogo = remember(channel.id, channel.name, channel.logoUrl) {
        ChannelLogoResolver.resolveEffectiveLogo(channel.id, channel.name, channel.logoUrl)
    }
    var logoFailed by remember(effectiveLogo) { mutableStateOf(false) }
    val callSign = remember(channel.name) {
        channel.name.substringBefore(" - ")
            .replace(" HD", "", ignoreCase = true)
            .replace(" SD", "", ignoreCase = true)
            .trim()
            .take(12)
    }
    val programInfo = remember(channel.name, epgMinuteBucket, epgRevision) {
        EpgManager.getCurrentProgramInfo(channel.name, epgMinuteBucket * 60_000L)
    }
    val currentShow = remember(programInfo) {
        when {
            programInfo == null -> EpgManager.UNKNOWN
            programInfo.isRealtime -> programInfo.title
            else -> "Dự kiến: ${programInfo.title}"
        }
    }
    val liveProgress = remember(programInfo, epgMinuteBucket) {
        programInfo?.progressFraction(epgMinuteBucket * 60_000L) ?: 0f
    }

    // Translucent Crystal Liquid-Glass Tile (~24%–28% alpha + luminous crystal rim + compact smoked caption strip >= 6.5:1 contrast):
    // Toàn bộ logo VTV/HTV/THVL/ANTV/QPVN/SCTV nổi trong suốt trên ảnh nền bốn mùa mà không còn tấm nền trắng đục che cảnh!
    val bgBrush = when {
        isHighlighted -> Brush.verticalGradient(
            colors = listOf(Color(0x5C1E3A5F), Color(0x6811223B))
        )
        else -> Brush.verticalGradient(
            colors = listOf(Color(0x3D141E33), Color(0x4F0B1220))
        )
    }

    Box(
        modifier = modifier
            .zIndex(if (isHighlighted) 1f else 0f)
            .width(176.dp)
            .height(112.dp)
            .graphicsLayer {
                val sc = if (isHighlighted) 1.07f else 1.0f
                scaleX = sc
                scaleY = sc
            }
            .clip(RoundedCornerShape(18.dp))
            .background(brush = bgBrush)
            .border(
                width = if (isHighlighted) 2.8.dp else 1.1.dp,
                color = if (isHighlighted) Color(0xFF38BDF8) else Color(0x59FFFFFF),
                shape = RoundedCornerShape(18.dp)
            )
            .combinedClickable(
                interactionSource = inter,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(1.dp))

            // Channel Logo centered large & crisp like TV Dock (giới hạn decode 240x160 giữ kênh Alpha PNG)
            if (!effectiveLogo.isNullOrBlank() && !logoFailed) {
                val context = LocalContext.current
                val isLocalAsset = effectiveLogo.startsWith("file:///android_asset/")
                val logoRequest = remember(effectiveLogo) {
                    ImageRequest.Builder(context)
                        .data(effectiveLogo)
                        .addHeader("User-Agent", "Mozilla/5.0")
                        .size(240, 160)
                        .allowRgb565(false)
                        .diskCachePolicy(if (isLocalAsset) CachePolicy.DISABLED else CachePolicy.ENABLED)
                        .build()
                }
                AsyncImage(
                    model = logoRequest,
                    contentDescription = channel.name,
                    onSuccess = { state ->
                        if (!isLocalAsset) {
                            val d = state.result.drawable
                            if (ChannelLogoResolver.isImgurRemovedPlaceholder(d.intrinsicWidth, d.intrinsicHeight)) {
                                logoFailed = true
                            }
                        }
                    },
                    onError = { logoFailed = true },
                    modifier = Modifier
                        .height(52.dp)
                        .fillMaxWidth(0.88f),
                    contentScale = ContentScale.Fit
                )
            } else {
                val upper = callSign.uppercase()
                val (badgeColors, borderColor) = when {
                    upper.startsWith("VTV1") -> listOf(Color(0x6BB91C1C), Color(0x7A7F1D1D)) to Color(0xFFFCA5A5)
                    upper.startsWith("VTV") -> listOf(Color(0x6B1D4ED8), Color(0x7A1E3A8A)) to Color(0xFF93C5FD)
                    upper.startsWith("THVL") -> listOf(Color(0x6B0369A1), Color(0x7A0C4A6E)) to Color(0xFFFDE047)
                    upper.startsWith("HTV") -> listOf(Color(0x6B0F766E), Color(0x7A134E4A)) to Color(0xFF5EEAD4)
                    upper.contains("ANTV") -> listOf(Color(0x6B991B1B), Color(0x7A450A0A)) to Color(0xFFF87171)
                    upper.contains("QPVN") -> listOf(Color(0x6B166534), Color(0x7A052E16)) to Color(0xFF86EFAC)
                    upper.contains("HÀ NỘI") || upper.contains("HANOI") -> listOf(Color(0x6BC2410C), Color(0x7A7C2D12)) to Color(0xFFFDBA74)
                    else -> listOf(Color(0x66232B3E), Color(0x751A202E)) to Color(0x55FFFFFF)
                }
                Box(
                    modifier = Modifier
                        .height(48.dp)
                        .fillMaxWidth(0.9f)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Brush.horizontalGradient(colors = badgeColors))
                        .border(1.2.dp, borderColor, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = callSign,
                        color = Color.White,
                        fontSize = if (callSign.length <= 6) 20.sp else 14.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Compact smoked-glass caption capsule (>= 6.5:1 WCAG contrast on bright seasonal snow/sky)
            val subTextColor = if (isHighlighted) Color(0xFF6EE7B7) else Color(0xFFCBD5E1)
            val liveBadgeColor = if (isHighlighted) Color(0xFF00E676) else Color(0xFFFF5252)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xAD0B111E))
                    .padding(horizontal = 6.dp, vertical = 3.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = channel.name,
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Text(
                        text = "● LIVE",
                        color = liveBadgeColor,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Black
                    )
                }

                Text(
                    text = currentShow,
                    color = subTextColor,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (programInfo?.isRealtime == true && liveProgress > 0.01f) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(Color(0x33FFFFFF))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(liveProgress)
                                .background(if (isHighlighted) Color(0xFF0284C7) else Color(0xFFE50914))
                        )
                    }
                }
            }
        }

        if (totalSources > 1) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .zIndex(2f)
                    .background(Color(0xCC0D111A), RoundedCornerShape(6.dp))
                    .border(0.75.dp, Color(0x5500E676), RoundedCornerShape(6.dp))
                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
            ) {
                Text(
                    text = "$totalSources link",
                    color = Color(0xFF00E676),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}
