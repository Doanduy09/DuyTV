package com.duytv.duybox.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duytv.duybox.engine.BluetoothRemoteEngine
import com.duytv.duybox.engine.DuyBoxMovieCatalogEngine
import com.duytv.duybox.engine.DuyBoxSmartFeaturesEngine
import com.duytv.duybox.engine.tvRemoteFocusRing
import kotlinx.coroutines.launch

@Composable
internal fun rememberMoviePosterBitmap(posterUrl: String): ImageBitmap? {
    var bmp by remember(posterUrl) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(posterUrl) {
        if (posterUrl.isNotBlank()) {
            bmp = DuyBoxMovieCatalogEngine.loadPosterBitmap(posterUrl)
        }
    }
    return bmp
}

@Composable
internal fun HomeMoviesPreviewShelf(
    movies: List<DuyBoxMovieCatalogEngine.MovieSummary>,
    loading: Boolean,
    posterWidthDp: Int,
    onOpenMovieCategory: (DuyBoxMovieCatalogEngine.MovieCategory) -> Unit,
    onClickMovie: (DuyBoxMovieCatalogEngine.MovieSummary) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "🎬 KHO PHIM MỚI · PHIM CHIẾU RẠP · PHIM LẺ & PHIM BỘ",
                color = Color(0xFFE2E8F0),
                fontSize = 12.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp)
            )
            Text(
                text = "Vào trang phim →",
                color = Color(0xFFFBBF24),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier.clickable {
                    onOpenMovieCategory(DuyBoxMovieCatalogEngine.MovieCategory.DEFAULT_NEW)
                }
            )
        }

        // Hàng phím tắt vào thẳng từng mục Phim (100% mở ra danh sách phim thật!)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            DuyBoxMovieCatalogEngine.MovieCategory.entries.forEach { cat ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(Color(0xFF1E293B))
                        .border(1.dp, Color(0x55F59E0B), RoundedCornerShape(999.dp))
                        .clickable { onOpenMovieCategory(cat) }
                        .padding(horizontal = 11.dp, vertical = 6.dp)
                ) {
                    Text(cat.label, color = Color(0xFFFEF3C7), fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
        }

        if (loading && movies.isEmpty()) {
            Text("⏳ Đang tải danh sách phim mới cập nhật...", color = Color(0xFF93C5FD), fontSize = 11.sp)
        } else if (movies.isNotEmpty()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(movies.take(14), key = { it.slug }) { movie ->
                    MoviePosterTile(
                        movie = movie,
                        modifier = Modifier.width(posterWidthDp.dp).height((posterWidthDp * 1.38f).toInt().dp),
                        onClick = { onClickMovie(movie) }
                    )
                }
            }
        }
    }
}

@Composable
internal fun GoogleTvNativeMoviesTab(
    targetTvName: String,
    gridMinWidthDp: Int,
    posterHeightDp: Int = 204,
    selectedCategory: DuyBoxMovieCatalogEngine.MovieCategory,
    cursorState: BluetoothRemoteEngine.TvCursorState = BluetoothRemoteEngine.TvCursorState(),
    remoteConfirmTick: Int = 0,
    onMoviesLoaded: (List<DuyBoxMovieCatalogEngine.MovieSummary>) -> Unit = {},
    onSearchBarVisibilityChange: (Boolean) -> Unit = {},
    onSelectCategory: (DuyBoxMovieCatalogEngine.MovieCategory) -> Unit,
    onVoiceSearchRequest: ((onSpokenQuery: (String) -> Unit) -> Unit),
    onCastMovieStream: (title: String, m3u8Url: String) -> Unit,
    onStatusMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    var searchQuery by remember { mutableStateOf("") }
    var committedSearch by remember { mutableStateOf("") }
    var showSearchBar by remember { mutableStateOf(false) }
    var movies by remember { mutableStateOf<List<DuyBoxMovieCatalogEngine.MovieSummary>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadingSlug by remember { mutableStateOf("") }
    var episodePickerDetail by remember { mutableStateOf<DuyBoxMovieCatalogEngine.MovieDetail?>(null) }

    LaunchedEffect(showSearchBar, episodePickerDetail) {
        onSearchBarVisibilityChange(showSearchBar || episodePickerDetail != null)
    }

    LaunchedEffect(selectedCategory, committedSearch) {
        loading = true
        val fetched = if (committedSearch.isNotBlank()) {
            DuyBoxMovieCatalogEngine.searchMovies(committedSearch)
        } else {
            DuyBoxMovieCatalogEngine.fetchMoviesByCategory(selectedCategory)
        }
        movies = fetched
        onMoviesLoaded(fetched)
        loading = false
    }

    LaunchedEffect(cursorState.zone, cursorState.contentIndex, movies.size) {
        if (cursorState.cursorVisible &&
            cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT &&
            episodePickerDetail == null &&
            cursorState.contentIndex in movies.indices
        ) {
            runCatching { gridState.animateScrollToItem(cursorState.contentIndex) }
        }
    }

    val openOrPlayMovie: (DuyBoxMovieCatalogEngine.MovieSummary, Boolean) -> Unit = { movie, forcePicker ->
        if (loadingSlug.isEmpty()) {
            loadingSlug = movie.slug
            onStatusMessage("🎬 Đang nạp phim \"${movie.title}\"...")
            scope.launch {
                val detail = DuyBoxMovieCatalogEngine.fetchMovieDetail(movie.slug, movie.source)
                loadingSlug = ""
                if (detail == null) {
                    onStatusMessage("⚠️ Nguồn phim \"${movie.title}\" đang bảo trì — hãy thử phim khác.")
                } else if (forcePicker || detail.summary.isSeries || detail.totalEpisodeCount() > 1) {
                    episodePickerDetail = detail
                } else {
                    val first = detail.firstPlayableEpisode()
                    if (first != null) {
                        DuyBoxSmartFeaturesEngine.clearSeriesQueueOnNonSeriesMedia()
                        onCastMovieStream("🎬 ${detail.summary.title}", first.second.m3u8Url)
                    } else {
                        onStatusMessage("⚠️ Phim \"${movie.title}\" chưa có luồng phát HLS.")
                    }
                }
            }
        }
    }

    var lastHandledConfirmTick by remember { mutableIntStateOf(remoteConfirmTick) }
    LaunchedEffect(remoteConfirmTick) {
        if (remoteConfirmTick != lastHandledConfirmTick) {
            lastHandledConfirmTick = remoteConfirmTick
            val activeDetail = episodePickerDetail
            if (activeDetail != null) {
                val eps = activeDetail.servers.firstOrNull()?.episodes.orEmpty()
                val safeIdx = cursorState.contentIndex.coerceIn(0, (eps.size - 1).coerceAtLeast(0))
                val chosenEp = eps.getOrNull(safeIdx)
                if (chosenEp != null) {
                    episodePickerDetail = null
                    val isMultiEp = activeDetail.summary.isSeries || eps.size > 1
                    if (isMultiEp) {
                        DuyBoxSmartFeaturesEngine.registerSeriesEpisodePlayback(activeDetail.summary.title, eps, safeIdx)
                    } else {
                        DuyBoxSmartFeaturesEngine.clearSeriesQueueOnNonSeriesMedia()
                    }
                    val epSuffix = if (isMultiEp) " - ${chosenEp.name}" else ""
                    onCastMovieStream("🎬 ${activeDetail.summary.title}$epSuffix", chosenEp.m3u8Url)
                }
            } else if (cursorState.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW) {
                val cat = DuyBoxMovieCatalogEngine.MovieCategory.entries.getOrNull(cursorState.filterIndex)
                if (cat != null) {
                    searchQuery = ""
                    committedSearch = ""
                    onSelectCategory(cat)
                }
            } else if (cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT) {
                movies.getOrNull(cursorState.contentIndex)?.let { movie ->
                    openOrPlayMovie(movie, false)
                }
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // 1. Thanh Danh Mục Phim Gọn 1 Hàng + Nút 🔍 / 🎙️ Thu Gọn (0 chiếm diện tích màn hình Cover Z Flip5!)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DuyBoxMovieCatalogEngine.MovieCategory.entries.forEachIndexed { catIdx, cat ->
                        val active = committedSearch.isBlank() && selectedCategory == cat
                        val remoteFocused = cursorState.cursorVisible &&
                            episodePickerDetail == null &&
                            cursorState.zone == BluetoothRemoteEngine.ZONE_FILTER_ROW &&
                            cursorState.filterIndex == catIdx
                        Box(
                            modifier = Modifier
                                .tvRemoteFocusRing(remoteFocused, RoundedCornerShape(999.dp))
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (active) Color(0xFFD97706) else Color(0xFF172033))
                                .border(1.dp, if (active) Color(0xFFFDE68A) else Color(0x4464748B), RoundedCornerShape(999.dp))
                                .clickable {
                                    BluetoothRemoteEngine.revealCursorAndSync(
                                        zone = BluetoothRemoteEngine.ZONE_FILTER_ROW,
                                        filterIndex = catIdx
                                    )
                                    searchQuery = ""
                                    committedSearch = ""
                                    showSearchBar = false
                                    onSelectCategory(cat)
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = cat.label,
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                MovieSmallActionBtn(
                    text = if (committedSearch.isNotBlank()) "🔍 ${committedSearch.take(8)}" else "🔍 Tìm",
                    bg = if (showSearchBar || committedSearch.isNotBlank()) Color(0xFF0369A1) else Color(0xFF1E293B)
                ) {
                    showSearchBar = !showSearchBar
                }
                MovieSmallActionBtn("🎙️") {
                    onVoiceSearchRequest { spoken ->
                        searchQuery = spoken
                        committedSearch = spoken.trim()
                        showSearchBar = false
                    }
                }
                if (committedSearch.isNotBlank() && !showSearchBar) {
                    MovieSmallActionBtn("✕", bg = Color(0xFF7F1D1D)) {
                        searchQuery = ""
                        committedSearch = ""
                    }
                }
            }

            // 1.5. Thanh Chọn Nhanh Phim Chuẩn Phân Giải Cao (Full HD · 2K QHD · 4K HDR · 8K FUHD) bấm trực tiếp từ màn hình điện thoại lên Tivi đang chọn!
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MovieSmallActionBtn("🎞️ Phim Full HD", bg = Color(0xFF0F766E)) {
                    scope.launch {
                        onStatusMessage("🎞️ Đang mở Phim Chiếu Rạp Full HD 1080p...")
                        val pool = movies.filter { !it.isSeries }.ifEmpty {
                            DuyBoxMovieCatalogEngine.fetchMoviesByCategory(DuyBoxMovieCatalogEngine.MovieCategory.THEATER)
                        }
                        var played = false
                        for (cand in pool.take(5)) {
                            val detail = DuyBoxMovieCatalogEngine.fetchMovieDetail(cand.slug, cand.source)
                            val firstEp = detail?.firstPlayableEpisode()
                            if (detail != null && firstEp != null) {
                                DuyBoxSmartFeaturesEngine.clearSeriesQueueOnNonSeriesMedia()
                                onCastMovieStream("🎬 [Full HD 1080p] ${detail.summary.title}", firstEp.second.m3u8Url)
                                played = true
                                break
                            }
                        }
                        if (!played) {
                            movies.firstOrNull()?.let { openOrPlayMovie(it, false) }
                        }
                    }
                }
                MovieSmallActionBtn("🎞️ Phim 2K QHD", bg = Color(0xFF0369A1)) {
                    onCastMovieStream(
                        "🎞️ [2K QHD 1440p60] Swiss Alps Cinema Film",
                        "https://www.youtube.com/watch?v=sdheM2I3Rgg"
                    )
                }
                MovieSmallActionBtn("🎞️ Phim 4K HDR", bg = Color(0xFF1D4ED8)) {
                    onCastMovieStream(
                        "🎞️ [4K UHD 2160p60 HDR] Amazing Colors of Nature 4K",
                        "https://www.youtube.com/watch?v=NNS5Piu-EII"
                    )
                }
                MovieSmallActionBtn("🎞️ Phim 8K Ultra", bg = Color(0xFF6D28D9)) {
                    onCastMovieStream(
                        "🎞️ [8K FUHD 4320p60 HDR] Wild World Dolby Vision 8K",
                        "https://www.youtube.com/watch?v=Rwe5Aw3KPHY"
                    )
                }
            }

            // 2. Ô tìm kiếm 1 dòng siêu gọn CHỈ mở ra khi người dùng chủ động bấm "🔍 Tìm"
            if (showSearchBar) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Nhập tên phim → phát trên $targetTvName", fontSize = 12.sp, maxLines = 1) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            cursorColor = Color(0xFFFBBF24),
                            focusedBorderColor = Color(0xFFFBBF24),
                            unfocusedBorderColor = Color(0xFF475569)
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    MovieSmallActionBtn("✅ Mở", bg = Color(0xFF0284C7)) {
                        committedSearch = searchQuery.trim()
                        showSearchBar = false
                    }
                    MovieSmallActionBtn("✕") {
                        showSearchBar = false
                    }
                }
            }

            // 3. Lưới Poster Phim Thật
            when {
                loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("⏳ Đang tải kho phim ${if (committedSearch.isNotBlank()) "\"$committedSearch\"" else selectedCategory.label}...", color = Color(0xFFFDE68A), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
                movies.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("⚠️ Chưa tìm thấy phim khớp yêu cầu", color = Color(0xFFCBD5E1), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            MovieSmallActionBtn("🔄 Tải lại trang phim mặc định") {
                                searchQuery = ""
                                committedSearch = ""
                                scope.launch {
                                    loading = true
                                    movies = DuyBoxMovieCatalogEngine.fetchMoviesByCategory(selectedCategory, forceRefresh = true)
                                    loading = false
                                }
                            }
                        }
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(minSize = gridMinWidthDp.dp),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        itemsIndexed(movies, key = { _, it -> it.slug }) { idx, movie ->
                            val remoteFocused = cursorState.cursorVisible &&
                                episodePickerDetail == null &&
                                cursorState.zone == BluetoothRemoteEngine.ZONE_CONTENT &&
                                cursorState.contentIndex == idx
                            MoviePosterTile(
                                movie = movie,
                                isBusy = loadingSlug == movie.slug,
                                isRemoteFocused = remoteFocused,
                                modifier = Modifier.fillMaxWidth().height(posterHeightDp.dp),
                                onClick = {
                                    BluetoothRemoteEngine.revealCursorAndSync(
                                        zone = BluetoothRemoteEngine.ZONE_CONTENT,
                                        contentIndex = idx
                                    )
                                    openOrPlayMovie(movie, false)
                                },
                                onOpenEpisodes = {
                                    BluetoothRemoteEngine.revealCursorAndSync(
                                        zone = BluetoothRemoteEngine.ZONE_CONTENT,
                                        contentIndex = idx
                                    )
                                    openOrPlayMovie(movie, true)
                                }
                            )
                        }
                    }
                }
            }
        }

        episodePickerDetail?.let { detail ->
            BackHandler { episodePickerDetail = null }
            MovieEpisodePickerOverlay(
                detail = detail,
                targetTvName = targetTvName,
                focusedEpisodeIndex = if (cursorState.cursorVisible) cursorState.contentIndex else -1,
                onPlayEpisode = { serverEpisodes, epIndex, ep ->
                    episodePickerDetail = null
                    val isMulti = detail.summary.isSeries || serverEpisodes.size > 1
                    if (isMulti) {
                        DuyBoxSmartFeaturesEngine.registerSeriesEpisodePlayback(detail.summary.title, serverEpisodes, epIndex)
                    } else {
                        DuyBoxSmartFeaturesEngine.clearSeriesQueueOnNonSeriesMedia()
                    }
                    val epSuffix = if (isMulti) " - ${ep.name}" else ""
                    onCastMovieStream("🎬 ${detail.summary.title}$epSuffix", ep.m3u8Url)
                },
                onClose = { episodePickerDetail = null }
            )
        }
    }
}

@Composable
internal fun MoviePosterTile(
    movie: DuyBoxMovieCatalogEngine.MovieSummary,
    modifier: Modifier = Modifier,
    isBusy: Boolean = false,
    isRemoteFocused: Boolean = false,
    onClick: () -> Unit,
    onOpenEpisodes: (() -> Unit)? = null
) {
    val poster = rememberMoviePosterBitmap(movie.posterUrl)
    Box(
        modifier = modifier
            .tvRemoteFocusRing(isRemoteFocused, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.verticalGradient(listOf(Color(0xFF1E293B), Color(0xFF0F172A))))
            .border(1.dp, if (isBusy) Color(0xFFFBBF24) else Color(0x3394A3B8), RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        if (poster != null) {
            Image(
                bitmap = poster,
                contentDescription = movie.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        // Lớp phủ chuyển sắc dưới chân Poster giúp chữ nổi bật 100%
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color(0x55000000),
                        0.45f to Color(0x22000000),
                        0.75f to Color(0xCC090D16),
                        1.0f to Color(0xF5090D16)
                    )
                )
                .padding(9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().align(Alignment.TopStart),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (movie.isSeries) Color(0xDD1D4ED8) else Color(0xDDD97706))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = movie.episodeBadge.take(14),
                        color = Color.White,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1
                    )
                }
                if (onOpenEpisodes != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xCC0F172A))
                            .clickable(onClick = onOpenEpisodes)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        Text("Tập/SV", color = Color(0xFFBAE6FD), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Column(modifier = Modifier.align(Alignment.BottomStart)) {
                Text(
                    text = if (isBusy) "⏳ Đang mở..." else movie.title,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = movie.metaBadge(),
                    color = Color(0xFFFDE68A),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun MovieEpisodePickerOverlay(
    detail: DuyBoxMovieCatalogEngine.MovieDetail,
    targetTvName: String,
    focusedEpisodeIndex: Int = -1,
    onPlayEpisode: (List<DuyBoxMovieCatalogEngine.MovieEpisode>, Int, DuyBoxMovieCatalogEngine.MovieEpisode) -> Unit,
    onClose: () -> Unit
) {
    var selectedServerIdx by remember { mutableIntStateOf(0) }
    val activeServer = detail.servers.getOrNull(selectedServerIdx) ?: detail.servers.first()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE6030712))
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 700.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFFF59E0B), RoundedCornerShape(18.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "🎬 ${detail.summary.title}",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${detail.summary.metaBadge()} · ${detail.summary.episodeBadge} → Chiếu lên $targetTvName",
                        color = Color(0xFFFDE68A),
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
                MovieSmallActionBtn("✕ ĐÓNG", onClick = onClose)
            }

            if (detail.description.isNotBlank()) {
                Text(
                    text = detail.description,
                    color = Color(0xFFCBD5E1),
                    fontSize = 11.5.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Nút Phát Ngay Tập Đầu 1 chạm
            activeServer.episodes.firstOrNull()?.let { firstEp ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFFDC2626))
                        .clickable { onPlayEpisode(activeServer.episodes, 0, firstEp) }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "▶️ PHÁT NGAY (${firstEp.name.uppercase()}) LÊN ${targetTvName.uppercase()}",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Black
                    )
                }
            }

            // Chọn Server (Vietsub / Thuyết Minh / Lồng Tiếng)
            if (detail.servers.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    detail.servers.forEachIndexed { idx, srv ->
                        val sel = idx == selectedServerIdx
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (sel) Color(0xFF0284C7) else Color(0xFF1E293B))
                                .border(1.dp, if (sel) Color.White else Color(0x4464748B), RoundedCornerShape(999.dp))
                                .clickable { selectedServerIdx = idx }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(srv.serverName, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Text(
                text = "Chọn tập (${activeServer.episodes.size} tập):",
                color = Color(0xFF93C5FD),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold
            )

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 84.dp),
                modifier = Modifier.heightIn(min = 90.dp, max = 260.dp),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                itemsIndexed(activeServer.episodes, key = { _, ep -> "${activeServer.serverName}_${ep.name}" }) { epIdx, ep ->
                    val epFocused = focusedEpisodeIndex == epIdx
                    Box(
                        modifier = Modifier
                            .tvRemoteFocusRing(epFocused, RoundedCornerShape(10.dp))
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (epFocused) Color(0xFF0369A1) else Color(0xFF1E293B))
                            .border(1.dp, if (epFocused) Color(0xFF00E5FF) else Color(0x5538BDF8), RoundedCornerShape(10.dp))
                            .clickable { onPlayEpisode(activeServer.episodes, epIdx, ep) }
                            .padding(vertical = 9.dp, horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(ep.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DualSleepWakeTimerOverlay(
    targetTvName: String,
    sleepRemainingSec: Long,
    wakeRemainingSec: Long,
    wakeChannelLabel: String,
    onArmSleepMinutes: (Int) -> Unit,
    onArmWakeMinutes: (minutes: Int, channelCmd: String, channelLabel: String) -> Unit,
    onArmWakeClock: (hour24: Int, minute: Int, channelCmd: String, channelLabel: String) -> Unit,
    onClose: () -> Unit
) {
    val wakeChannels = listOf(
        "VTV1 HD" to "mở kênh vtv1",
        "VTV3 HD" to "mở kênh vtv3",
        "HTV7 HD" to "mở kênh htv7",
        "HTV9 HD" to "mở kênh htv9",
        "THVL1 HD" to "mở kênh thvl1"
    )
    var chosenWakeCh by remember {
        mutableStateOf(wakeChannels.firstOrNull { it.first == wakeChannelLabel } ?: wakeChannels.first())
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xE0030712))
            .padding(14.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 620.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xFF0F172A))
                .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(18.dp))
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "⏰ HẸN GIỜ TẮT & HẸN GIỜ BẬT (${targetTvName.uppercase()})",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black
                )
                MovieSmallActionBtn("✕ ĐÓNG", onClick = onClose)
            }

            // PHẦN 1: HẸN GIỜ TẮT TIVI
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF162033))
                    .border(1.dp, Color(0x44F59E0B), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (sleepRemainingSec > 0L) {
                        "🌙 HẸN GIỜ TẮT ĐANG CHẠY: ${DuyBoxSmartFeaturesEngine.formatSleepCountdown(sleepRemainingSec)}"
                    } else {
                        "🌙 HẸN GIỜ TỰ ĐỘNG TẮT TIVI"
                    },
                    color = if (sleepRemainingSec > 0L) Color(0xFFFBBF24) else Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    listOf(15, 30, 60, 90, 120).forEach { mins ->
                        MovieSmallActionBtn("${mins} phút") { onArmSleepMinutes(mins) }
                    }
                    if (sleepRemainingSec > 0L) {
                        MovieSmallActionBtn("✕ Hủy hẹn tắt", bg = Color(0xFF991B1B)) { onArmSleepMinutes(0) }
                    }
                }
            }

            // PHẦN 2: HẸN GIỜ BẬT TIVI & TỰ MỞ ĐÀI
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF162033))
                    .border(1.dp, Color(0x4434D399), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (wakeRemainingSec > 0L) {
                        "🌅 HẸN GIỜ BẬT ĐANG CHẠY: ${DuyBoxSmartFeaturesEngine.formatWakeCountdown(wakeRemainingSec)} → $wakeChannelLabel"
                    } else {
                        "🌅 HẸN GIỜ TỰ ĐỘNG BẬT TIVI & MỞ KÊNH"
                    },
                    color = if (wakeRemainingSec > 0L) Color(0xFF4ADE80) else Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text("Kênh tự phát khi Tivi bật:", color = Color(0xFF93C5FD), fontSize = 11.sp)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    wakeChannels.forEach { pair ->
                        val sel = chosenWakeCh.first == pair.first
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(if (sel) Color(0xFF059669) else Color(0xFF1E293B))
                                .border(1.dp, if (sel) Color(0xFF6EE7B7) else Color(0x4464748B), RoundedCornerShape(999.dp))
                                .clickable { chosenWakeCh = pair }
                                .padding(horizontal = 11.dp, vertical = 5.dp)
                        ) {
                            Text(pair.first, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    MovieSmallActionBtn("⚡ Sau 1 phút") {
                        onArmWakeMinutes(1, chosenWakeCh.second, chosenWakeCh.first)
                    }
                    MovieSmallActionBtn("Sau 15 phút") {
                        onArmWakeMinutes(15, chosenWakeCh.second, chosenWakeCh.first)
                    }
                    MovieSmallActionBtn("Sau 30 phút") {
                        onArmWakeMinutes(30, chosenWakeCh.second, chosenWakeCh.first)
                    }
                    MovieSmallActionBtn("🌅 06:00 Sáng") {
                        onArmWakeClock(6, 0, chosenWakeCh.second, chosenWakeCh.first)
                    }
                    MovieSmallActionBtn("☀️ 07:00 Sáng") {
                        onArmWakeClock(7, 0, chosenWakeCh.second, chosenWakeCh.first)
                    }
                    MovieSmallActionBtn("🌆 18:30 Tối") {
                        onArmWakeClock(18, 30, chosenWakeCh.second, chosenWakeCh.first)
                    }
                    if (wakeRemainingSec > 0L) {
                        MovieSmallActionBtn("✕ Hủy hẹn bật", bg = Color(0xFF991B1B)) {
                            onArmWakeMinutes(0, chosenWakeCh.second, chosenWakeCh.first)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MovieSmallActionBtn(
    text: String,
    bg: Color = Color(0xFF1E293B),
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(bg)
            .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 7.dp)
    ) {
        Text(text, color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}
