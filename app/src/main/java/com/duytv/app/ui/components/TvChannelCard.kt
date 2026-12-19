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

    // Contrast-Smart Satin-Pearl Plate (chuẩn Editorial TV Launcher):
    // Các logo chính chủ nhiều màu (VTV1..VTV9, HTV, THVL, ANTV, QPVN...) nổi bật rực rỡ trên nền Ngọc Trai Mờ Satin-Pearl;
    // riêng các logo chữ trắng thuần (SCTV*) hoặc thẻ chữ fallback tự động giữ nền Kính Đen Sapphire để tương phản 100%!
    val isWhiteGlyphLogo = remember(channel.name, effectiveLogo) {
        channel.name.startsWith("SCTV", ignoreCase = true) ||
            effectiveLogo?.contains("/sctv", ignoreCase = true) == true
    }
    val useSatinPearlPlate = !effectiveLogo.isNullOrBlank() && !logoFailed && !isWhiteGlyphLogo

    val bgBrush = when {
        useSatinPearlPlate && isHighlighted -> Brush.verticalGradient(
            colors = listOf(Color(0xFFFFFFFF), Color(0xFFECF1F7))
        )
        useSatinPearlPlate -> Brush.verticalGradient(
            colors = listOf(Color(0xFFF4F7FB), Color(0xFFE3E9F2))
        )
        isHighlighted -> Brush.verticalGradient(
            colors = listOf(Color(0xFF283754), Color(0xFF162033))
        )
        else -> Brush.verticalGradient(
            colors = listOf(Color(0xFF161D2C), Color(0xFF0E131F))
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
                width = if (isHighlighted) 2.8.dp else 1.dp,
                color = when {
                    isHighlighted -> Color(0xFF38BDF8)
                    useSatinPearlPlate -> Color(0xAAFFFFFF)
                    else -> Color(0x2EFFFFFF)
                },
                shape = RoundedCornerShape(18.dp)
            )
            .combinedClickable(
                interactionSource = inter,
                indication = null,
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(2.dp))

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
                        .height(54.dp)
                        .fillMaxWidth(0.88f),
                    contentScale = ContentScale.Fit
                )
            } else {
                val upper = callSign.uppercase()
                val (badgeColors, borderColor) = when {
                    upper.startsWith("VTV1") -> listOf(Color(0xFFB91C1C), Color(0xFF7F1D1D)) to Color(0xFFFCA5A5)
                    upper.startsWith("VTV") -> listOf(Color(0xFF1D4ED8), Color(0xFF1E3A8A)) to Color(0xFF93C5FD)
                    upper.startsWith("THVL") -> listOf(Color(0xFF0369A1), Color(0xFF0C4A6E)) to Color(0xFFFDE047)
                    upper.startsWith("HTV") -> listOf(Color(0xFF0F766E), Color(0xFF134E4A)) to Color(0xFF5EEAD4)
                    upper.contains("ANTV") -> listOf(Color(0xFF991B1B), Color(0xFF450A0A)) to Color(0xFFF87171)
                    upper.contains("QPVN") -> listOf(Color(0xFF166534), Color(0xFF052E16)) to Color(0xFF86EFAC)
                    upper.contains("HÀ NỘI") || upper.contains("HANOI") -> listOf(Color(0xFFC2410C), Color(0xFF7C2D12)) to Color(0xFFFDBA74)
                    else -> listOf(Color(0xFF232B3E), Color(0xFF1A202E)) to Color(0x44FFFFFF)
                }
                Box(
                    modifier = Modifier
                        .height(50.dp)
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

            // Channel Name, Live Dot & Current EPG Program
            val titleTextColor = if (useSatinPearlPlate) Color(0xFF0F172A) else Color.White
            val subTextColor = when {
                useSatinPearlPlate && isHighlighted -> Color(0xFF0369A1)
                useSatinPearlPlate -> Color(0xFF475569)
                isHighlighted -> Color(0xFF00E676)
                else -> Color(0xFF9E9E9E)
            }
            val liveBadgeColor = when {
                useSatinPearlPlate && isHighlighted -> Color(0xFF059669)
                useSatinPearlPlate -> Color(0xFFDC2626)
                isHighlighted -> Color(0xFF00E676)
                else -> Color(0xFFFF5252)
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = channel.name,
                        color = titleTextColor,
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
                            .background(if (useSatinPearlPlate) Color(0x220F172A) else Color(0x33FFFFFF))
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
