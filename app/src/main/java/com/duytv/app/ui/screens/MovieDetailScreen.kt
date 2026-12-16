package com.duytv.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.duytv.app.data.*
import com.duytv.app.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

@Composable
fun MovieDetailScreen(
    slug: String,
    repository: MovieRepository,
    onBack: () -> Unit,
    onPlayEpisode: (
        slug: String,
        movieTitle: String,
        episodeName: String,
        streamUrl: String,
        posterUrl: String?,
        subtitleUrl: String?,
        initialPositionMs: Long,
        episodes: List<EpisodeItemDto>
    ) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val cachedDetail = remember(slug) { AppCacheManager.getCachedMovieDetail(slug) }
    var isLoading by remember(slug) { mutableStateOf(cachedDetail == null) }
    var detailResponse by remember(slug) { mutableStateOf<MovieDetailResponse?>(cachedDetail) }
    var selectedServerIndex by remember(slug) { androidx.compose.runtime.mutableIntStateOf(0) }
    var vietnameseSubtitleUrl by remember(slug) { mutableStateOf<String?>(null) }
    var savedHistoryState by remember(slug) { mutableStateOf(WatchHistoryManager.getHistoryForMovie(context, slug)) }
    val savedHistory = savedHistoryState
    var isFavMovie by remember(slug) { mutableStateOf(AppCacheManager.isFavoriteMovie(slug)) }

    LaunchedEffect(slug) {
        savedHistoryState = WatchHistoryManager.getHistoryForMovie(context, slug)
        val res = cachedDetail ?: repository.getMovieDetail(slug)?.also {
            AppCacheManager.putCachedMovieDetail(slug, it)
        }
        detailResponse = res
        isLoading = false

        // Tự động tìm mã IMDb và tải phụ đề tiếng Việt cho TẤT CẢ các nguồn phim (KKPhim, OPhim, NguonC, Torrent...)
        // để phục vụ cả hiển thị Phụ đề lẫn tính năng AI Lồng Tiếng Đa Nhân Vật Cảm Xúc
        val explicitImdb = if (slug.startsWith("torrent_")) {
            slug.split("_").getOrNull(2)
        } else null

        val resolvedImdb = if (!explicitImdb.isNullOrBlank()) {
            explicitImdb
        } else if (res?.movie != null) {
            repository.resolveImdbIdByTitle(
                originName = res.movie.originName,
                movieTitle = res.movie.name,
                year = res.movie.year
            )
        } else null

        if (!resolvedImdb.isNullOrBlank()) {
            val subUrl = repository.getVietnameseSubtitle(resolvedImdb)
            vietnameseSubtitleUrl = subUrl
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(DarkBg)
    ) {
        if (isLoading) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = AccentRed)
            }
        } else {
            val movie = detailResponse?.movie
            val serverGroups = detailResponse?.episodes ?: emptyList()
            val currentServer = serverGroups.getOrNull(selectedServerIndex)

            if (movie == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("Không tìm thấy thông tin phim", color = TextWhite, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(16.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(AccentRed)
                                .clickable { onBack() }
                                .padding(horizontal = 18.dp, vertical = 10.dp)
                        ) {
                            Text("QUAY LẠI", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                return
            }

            val backdropUrl = remember(movie.thumbUrl, movie.posterUrl) {
                val p = if (!movie.thumbUrl.isNullOrBlank()) movie.thumbUrl else movie.posterUrl
                RemoteConfigManager.resolveImageUrl(p)
            }

            val backdropRequest = remember(backdropUrl, context) {
                coil.request.ImageRequest.Builder(context)
                    .data(backdropUrl)
                    .size(960, 540)
                    .bitmapConfig(android.graphics.Bitmap.Config.RGB_565)
                    .allowHardware(false)
                    .crossfade(false)
                    .build()
            }

            // Background backdrop with gradients (giới hạn 960x540 để khớp phần cứng giải mã JPEG MediaTek, 0 rớt khung hình)
            AsyncImage(
                model = backdropRequest,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(Color(0xF00A0E17), Color(0xDE0A0E17), Color(0x800A0E17))
                        )
                    )
            )

            val config = LocalConfiguration.current
            val screenConfig = remember(context, config.screenWidthDp, config.screenHeightDp) {
                com.duytv.app.util.HardwareOptimizer.detectScreenConfig(context, config.screenWidthDp, config.screenHeightDp)
            }
            val horizontalPad = screenConfig.horizontalPaddingDp.dp
            val verticalPad = screenConfig.verticalPaddingDp.dp

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                // Android TV Standard 5% Safe Area Margin & Responsive Mobile/Tablet/Foldable/PC Padding
                contentPadding = PaddingValues(horizontal = horizontalPad, vertical = verticalPad),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Back Button & Favorite Watchlist Button
                item {
                    val backInteraction = remember { MutableInteractionSource() }
                    val backFocused by backInteraction.collectIsFocusedAsState()
                    val favInteraction = remember { MutableInteractionSource() }
                    val favFocused by favInteraction.collectIsFocusedAsState()

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (backFocused) AccentRed else CardBg)
                                .clickable(interactionSource = backInteraction, indication = null) {
                                    onBack()
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Quay lại",
                                tint = Color.White,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("QUAY LẠI", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        favFocused -> AccentRed
                                        isFavMovie -> Color(0xFF3E2723)
                                        else -> CardBg
                                    }
                                )
                                .border(
                                    width = if (favFocused || isFavMovie) 1.5.dp else 0.dp,
                                    color = if (favFocused) Color.White else if (isFavMovie) Color(0xFFFFD600) else Color.Transparent,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable(interactionSource = favInteraction, indication = null) {
                                    val dto = MovieItemDto(
                                        id = movie.id ?: slug,
                                        name = movie.name,
                                        slug = slug,
                                        originName = movie.originName ?: "",
                                        posterUrl = backdropUrl,
                                        thumbUrl = backdropUrl,
                                        year = movie.year ?: 2026,
                                        qualityTag = movie.quality,
                                        badge = movie.episodeCurrent
                                    )
                                    isFavMovie = AppCacheManager.toggleFavoriteMovie(context, dto)
                                }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = if (isFavMovie) "❤️ ĐÃ LƯU TỦ PHIM YÊU THÍCH" else "🤍 LƯU PHIM YÊU THÍCH",
                                color = if (isFavMovie && !favFocused) Color(0xFFFFD600) else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                // Title & Metadata
                item {
                    Column(modifier = Modifier.widthIn(max = 700.dp).fillMaxWidth()) {
                        Text(
                            text = movie.name,
                            color = TextWhite,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        if (!movie.originName.isNullOrBlank()) {
                            Text(
                                text = movie.originName,
                                color = TextDim,
                                fontSize = 16.sp,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Badges: Quality, Year, Episode, Lang, Subtitle
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            Badge(text = movie.quality ?: "FHD", isHighlight = movie.quality?.contains("4K") == true)
                            Badge(text = "${movie.year ?: 2026}")
                            Badge(text = movie.episodeCurrent ?: "Trọn bộ")
                            Badge(text = movie.lang ?: "Vietsub")

                            if (vietnameseSubtitleUrl != null) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(Color(0xFF00E676))
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = "💬 VIETSUB TỰ ĐỘNG: SẴN SÀNG",
                                        color = Color.Black,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Black
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        val cleanContent = movie.content
                            ?.replace(Regex("<[^>]*>"), "")
                            ?.replace("&nbsp;", " ")
                            ?.trim() ?: "Nội dung đang cập nhật..."

                        Text(
                            text = cleanContent,
                            color = Color(0xFFD0D7DE),
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Server Selector (if more than 1 server)
                if (serverGroups.size > 1) {
                    item {
                        Column {
                            Text(
                                text = "CHỌN NGUỒN PHÁT (${serverGroups.size} nguồn):",
                                color = TextDim,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(serverGroups.indices.toList()) { idx ->
                                    val s = serverGroups[idx]
                                    val isSelected = (idx == selectedServerIndex)
                                    val sInter = remember { MutableInteractionSource() }
                                    val isFoc by sInter.collectIsFocusedAsState()

                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(
                                                if (isFoc) AccentRed
                                                else if (isSelected) Color(0xFF252B3B)
                                                else CardBg
                                            )
                                            .border(
                                                width = if (isFoc) 2.dp else if (isSelected) 1.5.dp else 0.dp,
                                                color = if (isFoc) Color.White else if (isSelected) AccentRed else Color.Transparent,
                                                shape = RoundedCornerShape(6.dp)
                                            )
                                            .clickable(interactionSource = sInter, indication = null) {
                                                selectedServerIndex = idx
                                            }
                                            .padding(horizontal = 16.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = s.serverName,
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected || isFoc) FontWeight.Bold else FontWeight.Medium
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Episode List or Torrent Stream Qualities
                item {
                    val episodes = remember(currentServer, serverGroups) {
                        MovieRepository.mergeAndGroupEpisodes(
                            currentServer?.serverData ?: emptyList(),
                            serverGroups,
                            currentServer?.serverName ?: ""
                        )
                    }
                    val isTorrentServer = currentServer?.serverName?.contains("Torrent") == true
                    val episodeRowState = rememberLazyListState()
                    val primaryActionFocusRequester = remember { FocusRequester() }
                    val isTv = remember(context) { com.duytv.app.util.HardwareOptimizer.isTvDevice(context) }

                    val chunkSize = 50
                    LaunchedEffect(episodes, savedHistory?.episodeName) {
                        val watchedName = savedHistory?.episodeName
                        if (!watchedName.isNullOrBlank() && episodes.isNotEmpty()) {
                            val watchedKey = MovieRepository.normalizeEpisodeKey(watchedName)
                            val idx = episodes.indexOfFirst { MovieRepository.normalizeEpisodeKey(it.name) == watchedKey }
                            if (idx > 0) {
                                val localIdx = if (episodes.size > chunkSize) idx % chunkSize else idx
                                episodeRowState.scrollToItem(maxOf(0, localIdx - 1))
                            }
                        }
                        if (isTv && episodes.isNotEmpty()) {
                            delay(120)
                            try { primaryActionFocusRequester.requestFocus() } catch (_: Exception) {}
                        }
                    }

                    Column {
                        if (savedHistory != null && !isTorrentServer) {
                            val resumeInter = remember { MutableInteractionSource() }
                            val isResumeFoc by resumeInter.collectIsFocusedAsState()
                            val resumePosLabel = formatDetailTime(savedHistory.positionMs)

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .focusRequester(primaryActionFocusRequester)
                                    .padding(bottom = 16.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isResumeFoc) AccentRed else Color(0xFF00C853))
                                    .border(
                                        width = if (isResumeFoc) 2.5.dp else 1.5.dp,
                                        color = Color.White,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable(interactionSource = resumeInter, indication = null) {
                                        val watchedKey = MovieRepository.normalizeEpisodeKey(savedHistory.episodeName)
                                        val matchedEp = episodes.firstOrNull {
                                            MovieRepository.normalizeEpisodeKey(it.name) == watchedKey
                                        }
                                        scope.launch {
                                            val rawCandidates = buildList {
                                                matchedEp?.linkM3u8?.let { add(it) }
                                                if (matchedEp != null && (matchedEp.slug.startsWith("cobe_ep_") || matchedEp.slug.startsWith("vsmov_vid_"))) add(matchedEp.slug)
                                                matchedEp?.backupStreams?.let { addAll(it) }
                                                add(savedHistory.streamUrl)
                                            }.filter { it.isNotBlank() }.distinct()
                                            var streamUrl = ""
                                            for (cand in rawCandidates) {
                                                val resolved = repository.resolveAnyVodCandidate(cand)
                                                if (!resolved.isNullOrBlank()) {
                                                    streamUrl = resolved
                                                    break
                                                }
                                            }
                                            if (streamUrl.isNotBlank()) {
                                                val resumeStartPos = if (savedHistory.durationMs <= 0L ||
                                                    savedHistory.positionMs < savedHistory.durationMs - 15_000L
                                                ) {
                                                    savedHistory.positionMs
                                                } else 0L
                                                onPlayEpisode(
                                                    slug,
                                                    movie.name,
                                                    matchedEp?.name ?: savedHistory.episodeName,
                                                    streamUrl,
                                                    backdropUrl,
                                                    vietnameseSubtitleUrl,
                                                    resumeStartPos,
                                                    episodes
                                                )
                                            } else {
                                                Toast.makeText(context, "⚠️ Nguồn tập này tạm thời gián đoạn, hãy chọn server khác.", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                    .padding(horizontal = 20.dp, vertical = 12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    tint = if (isResumeFoc) Color.White else Color.Black,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "TIẾP TỤC XEM: ${MovieRepository.formatCanonicalEpisodeName(savedHistory.episodeName).uppercase()} (TỪ $resumePosLabel)",
                                    color = if (isResumeFoc) Color.White else Color.Black,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Black
                                )
                            }
                        }

                        Text(
                            text = if (isTorrentServer) "CHỌN CHẤT LƯỢNG STREAM 4K / BLURAY:" else "DANH SÁCH TẬP (${episodes.size} tập):",
                            color = TextWhite,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 12.dp)
                        )

                        val totalChunks = if (episodes.size > chunkSize) (episodes.size + chunkSize - 1) / chunkSize else 1
                        val initialChunkIdx = remember(episodes, savedHistory?.episodeName) {
                            val watchedName = savedHistory?.episodeName
                            val watchedIdx = if (!watchedName.isNullOrBlank()) {
                                val watchedKey = MovieRepository.normalizeEpisodeKey(watchedName)
                                episodes.indexOfFirst { MovieRepository.normalizeEpisodeKey(it.name) == watchedKey }
                            } else -1
                            if (watchedIdx >= 0) watchedIdx / chunkSize else 0
                        }
                        var selectedChunkIdx by remember(initialChunkIdx, selectedServerIndex) {
                            mutableIntStateOf(initialChunkIdx)
                        }

                        if (totalChunks > 1 && !isTorrentServer) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(bottom = 12.dp)
                            ) {
                                items((0 until totalChunks).toList()) { cIdx ->
                                    val startEp = cIdx * chunkSize + 1
                                    val endEp = minOf((cIdx + 1) * chunkSize, episodes.size)
                                    val isChunkSel = (cIdx == selectedChunkIdx)
                                    val cInter = remember { MutableInteractionSource() }
                                    val isCFoc by cInter.collectIsFocusedAsState()
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(
                                                when {
                                                    isCFoc -> AccentRed
                                                    isChunkSel -> Color(0xFF00C853)
                                                    else -> CardBg
                                                }
                                            )
                                            .border(
                                                width = if (isCFoc || isChunkSel) 1.5.dp else 1.dp,
                                                color = if (isCFoc || isChunkSel) Color.White else Color(0x33FFFFFF),
                                                shape = RoundedCornerShape(6.dp)
                                            )
                                            .clickable(interactionSource = cInter, indication = null) {
                                                selectedChunkIdx = cIdx
                                            }
                                            .padding(horizontal = 12.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            text = "Tập $startEp – $endEp",
                                            color = if (isChunkSel && !isCFoc) Color.Black else Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }

                        val visibleEpisodes = if (totalChunks > 1 && !isTorrentServer) {
                            val from = (selectedChunkIdx * chunkSize).coerceIn(0, episodes.size)
                            val to = minOf(from + chunkSize, episodes.size)
                            episodes.subList(from, to)
                        } else {
                            episodes
                        }

                        LazyRow(
                            state = episodeRowState,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(end = 40.dp)
                        ) {
                            items(visibleEpisodes) { ep ->
                                val isCurrentWatched = savedHistory?.episodeName?.let {
                                    MovieRepository.normalizeEpisodeKey(it) == MovieRepository.normalizeEpisodeKey(ep.name)
                                } == true
                                val isFirstEpisode = (savedHistory == null || isTorrentServer) && ep == visibleEpisodes.firstOrNull()
                                EpisodeButton(
                                    name = ep.name,
                                    isQualityBadge = isTorrentServer,
                                    isCurrentlyWatched = isCurrentWatched,
                                    modifier = if (isFirstEpisode) Modifier.focusRequester(primaryActionFocusRequester) else Modifier,
                                    onClick = {
                                        scope.launch {
                                            val rawCandidates = buildList {
                                                ep.linkM3u8?.let { add(it) }
                                                if (ep.slug.startsWith("cobe_ep_") || ep.slug.startsWith("vsmov_vid_")) add(ep.slug)
                                                addAll(ep.backupStreams)
                                            }.filter { it.isNotBlank() }.distinct()
                                            var streamUrl = ""
                                            for (cand in rawCandidates) {
                                                val resolved = repository.resolveAnyVodCandidate(cand)
                                                if (!resolved.isNullOrBlank()) {
                                                    streamUrl = resolved
                                                    break
                                                }
                                            }
                                            if (streamUrl.isNotBlank()) {
                                                val resumePos = if (isCurrentWatched) {
                                                    savedHistory?.takeIf {
                                                        it.durationMs <= 0L || it.positionMs < it.durationMs - 15_000L
                                                    }?.positionMs ?: 0L
                                                } else {
                                                    0L
                                                }
                                                onPlayEpisode(
                                                    slug,
                                                    movie.name,
                                                    ep.name,
                                                    streamUrl,
                                                    backdropUrl,
                                                    vietnameseSubtitleUrl,
                                                    resumePos,
                                                    episodes
                                                )
                                            } else {
                                                Toast.makeText(context, "⚠️ Không thể lấy luồng phát cho ${ep.name}, thử đổi server khác.", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    }
                                )
                            }
                        }
                    }
                }

                item {
                    Spacer(modifier = Modifier.height(30.dp))
                }
            }
        }
    }
}

private fun formatDetailTime(ms: Long): String {
    if (ms <= 0) return "00:00"
    val totalSec = ms / 1000
    val s = totalSec % 60
    val m = (totalSec / 60) % 60
    val h = totalSec / 3600
    return if (h > 0) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.getDefault(), "%02d:%02d", m, s)
    }
}

@Composable
fun Badge(text: String, isHighlight: Boolean = false) {
    Box(
        modifier = Modifier
            .background(
                if (isHighlight) AccentRed else CardBg,
                RoundedCornerShape(4.dp)
            )
            .border(0.5.dp, if (isHighlight) Color.White else Color(0xFF30363D), RoundedCornerShape(4.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun EpisodeButton(
    name: String,
    isQualityBadge: Boolean = false,
    isCurrentlyWatched: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val isFocused by interaction.collectIsFocusedAsState()

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = if (isQualityBadge) 160.dp else 80.dp)
            .height(48.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(
                when {
                    isFocused -> AccentGlow
                    isCurrentlyWatched -> Color(0xFF1A3828)
                    else -> CardBg
                }
            )
            .border(
                width = if (isFocused) 2.dp else if (isCurrentlyWatched) 1.5.dp else 1.dp,
                color = when {
                    isFocused -> Color.White
                    isCurrentlyWatched -> Color(0xFF00E676)
                    else -> Color(0xFF30363D)
                },
                shape = RoundedCornerShape(6.dp)
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = null,
                tint = when {
                    isFocused -> Color.White
                    isCurrentlyWatched -> Color(0xFF00E676)
                    else -> AccentRed
                },
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (isCurrentlyWatched) "$name • ĐANG COI" else name,
                color = if (isCurrentlyWatched && !isFocused) Color(0xFF00E676) else Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}