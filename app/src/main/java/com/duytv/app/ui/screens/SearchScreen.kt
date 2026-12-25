package com.duytv.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardHide
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import android.content.Context
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.duytv.app.data.MovieItemDto
import com.duytv.app.data.MovieRepository
import com.duytv.app.ui.components.MovieCard
import com.duytv.app.ui.theme.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(
    repository: MovieRepository,
    onMovieSelected: (String) -> Unit,
    onBack: () -> Unit,
    onPlayLiveChannel: (com.duytv.app.data.TvChannel) -> Unit = {},
    initialQuery: String = "",
    modifier: Modifier = Modifier
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var allResults by remember { mutableStateOf<List<MovieItemDto>>(emptyList()) }
    var matchedChannels by remember { mutableStateOf<List<com.duytv.app.data.TvChannel>>(emptyList()) }
    var recentSearches by remember { mutableStateOf(com.duytv.app.data.AppCacheManager.getRecentSearches(context)) }
    var selectedSourceFilter by remember { mutableStateOf("ALL") }
    var isSearching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    val defaultKeywords = listOf(
        "Đắc Kỷ Trụ Vương",
        "Bao Thanh Thiên",
        "Thiên Long Bát Bộ",
        "Tây Du Ký",
        "Thần Điêu Đại Hiệp",
        "Phim Chiếu Rạp",
        "Avengers",
        "Dune",
        "Avatar",
        "Lật Mặt",
        "Deadpool",
        "Hành động",
        "Kinh dị",
        "Hoạt hình"
    )
    val popularKeywords = remember(recentSearches) {
        val recentLower = recentSearches.map { it.trim().lowercase() }.toSet()
        val dedupDefaults = defaultKeywords.filterNot { it.trim().lowercase() in recentLower }
        recentSearches.map { "🕒 $it" } + dedupDefaults
    }

    fun stripAccents(input: String): String {
        val norm = java.text.Normalizer.normalize(input, java.text.Normalizer.Form.NFD)
        return norm.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace('đ', 'd').replace('Đ', 'D').lowercase()
    }

    fun performSearch(text: String) {
        val cleanText = text.removePrefix("🕒 ").trim()
        searchJob?.cancel()
        if (cleanText.isBlank()) {
            allResults = emptyList()
            matchedChannels = emptyList()
            selectedSourceFilter = "ALL"
            isSearching = false
            return
        }
        selectedSourceFilter = "ALL"
        val normQuery = stripAccents(cleanText)
        matchedChannels = com.duytv.app.data.AppCacheManager.activeChannels.filter { ch ->
            stripAccents(ch.name).contains(normQuery) || stripAccents(ch.groupTitle).contains(normQuery)
        }.take(12)
        searchJob = scope.launch {
            isSearching = true
            try {
                delay(350)
                com.duytv.app.data.AppCacheManager.saveRecentSearch(context, cleanText)
                recentSearches = com.duytv.app.data.AppCacheManager.getRecentSearches(context)
                val res = repository.searchAllSources(cleanText)
                allResults = res
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                allResults = emptyList()
            } finally {
                isSearching = false
            }
        }
    }

    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank()) {
            query = initialQuery
            performSearch(initialQuery)
        }
    }

    val filteredResults = remember(allResults, selectedSourceFilter) {
        when (selectedSourceFilter) {
            "COBEPHIM" -> allResults.filter { it.source == "CoBePhim" }
            "TORRENT" -> allResults.filter { it.source == "Torrent4K" }
            "KKPHIM" -> allResults.filter { it.source == "KKPhim" }
            "VSMOV" -> allResults.filter { it.source == "VSMOV" }
            "NGUONC" -> allResults.filter { it.source == "NguonC" }
            else -> allResults
        }
    }

    val config = LocalConfiguration.current
    val screenConfig = remember(context, config.screenWidthDp, config.screenHeightDp) {
        com.duytv.app.util.HardwareOptimizer.detectScreenConfig(context, config.screenWidthDp, config.screenHeightDp)
    }
    var showTvKeyboard by remember(screenConfig.isTv) {
        mutableStateOf(screenConfig.isTv && initialQuery.isBlank())
    }
    val firstKeyFocusRequester = remember { FocusRequester() }
    LaunchedEffect(showTvKeyboard) {
        if (showTvKeyboard && screenConfig.isTv) {
            delay(60)
            runCatching { firstKeyFocusRequester.requestFocus() }
        }
    }
    val discoveryMovies = remember {
        val home = com.duytv.app.data.AppCacheManager.cachedHomeData
        (home?.cinemaMovies.orEmpty() + home?.latestMovies.orEmpty())
            .distinctBy { it.slug }
            .take(12)
    }
    val discoveryChannels = remember {
        com.duytv.app.data.AppCacheManager.activeChannels.take(10)
    }
    val horizontalPad = screenConfig.horizontalPaddingDp.dp
    val verticalPad = screenConfig.verticalPaddingDp.dp

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(DarkBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
            .padding(horizontal = horizontalPad, vertical = verticalPad)
    ) {
        // Top Bar: Back & Search Pill
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            val backInter = remember { MutableInteractionSource() }
            val backFoc by backInter.collectIsFocusedAsState()

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (backFoc) AccentRed else Color(0xFF151C2C))
                    .border(
                        width = 1.dp,
                        color = if (backFoc) Color.White else Color(0x2EFFFFFF),
                        shape = RoundedCornerShape(12.dp)
                    )
                    .clickable(interactionSource = backInter, indication = null, onClick = onBack)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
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

            Spacer(modifier = Modifier.width(12.dp))

            var isSearchFieldFocused by remember { mutableStateOf(false) }
            var okPressedWhileFocused by remember { mutableStateOf(false) }
            val searchFocusRequester = remember { FocusRequester() }
            val keyboardController = LocalSoftwareKeyboardController.current
            val hostView = LocalView.current

            fun openSoftKeyboard() {
                runCatching { searchFocusRequester.requestFocus() }
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                if (screenConfig.isTv && imm?.enabledInputMethodList.isNullOrEmpty()) {
                    showTvKeyboard = true
                    return
                }
                keyboardController?.show()
                runCatching {
                    imm?.showSoftInput(hostView, InputMethodManager.SHOW_IMPLICIT)
                }
            }

            // Search input pill + TV Keyboard toggle + Voice Mic button
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF131926))
                    .border(
                        width = if (isSearchFieldFocused) 2.dp else 1.dp,
                        color = if (isSearchFieldFocused) AccentRed else Color(0x33FFFFFF),
                        shape = RoundedCornerShape(14.dp)
                    )
                    .padding(horizontal = 14.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = AccentRed,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                BasicTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        performSearch(it)
                    },
                    textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
                    cursorBrush = SolidColor(AccentRed),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { performSearch(query) }),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(searchFocusRequester)
                        .onFocusChanged {
                            isSearchFieldFocused = it.isFocused
                            if (!it.isFocused) okPressedWhileFocused = false
                        }
                        .onPreviewKeyEvent { ev ->
                            if (ev.type == KeyEventType.KeyUp &&
                                (ev.key == Key.DirectionCenter || ev.key == Key.Enter || ev.key == Key.NumPadEnter)
                            ) {
                                if (screenConfig.isTv && isSearchFieldFocused && okPressedWhileFocused && !showTvKeyboard) {
                                    showTvKeyboard = true
                                } else {
                                    okPressedWhileFocused = true
                                    openSoftKeyboard()
                                }
                                true
                            } else {
                                false
                            }
                        }
                        .clickable { openSoftKeyboard() },
                    decorationBox = { innerTextField ->
                        if (query.isEmpty()) {
                            Text(
                                text = "Nhập tên phim hoặc kênh TV (tìm đồng thời mọi nguồn)...",
                                color = TextDim,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }
                )
                if (query.isNotEmpty()) {
                    val clearInputInter = remember { MutableInteractionSource() }
                    val clearInputFoc by clearInputInter.collectIsFocusedAsState()
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (clearInputFoc) AccentRed else Color(0x33FFFFFF))
                            .clickable(interactionSource = clearInputInter, indication = null) {
                                query = ""
                                performSearch("")
                            }
                            .padding(6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Xóa",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
                if (screenConfig.isTv || showTvKeyboard) {
                    val kbInter = remember { MutableInteractionSource() }
                    val kbFoc by kbInter.collectIsFocusedAsState()
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (kbFoc) AccentRed else if (showTvKeyboard) Color(0x44E50914) else Color(0x26FFFFFF))
                            .border(1.dp, if (kbFoc) Color.White else if (showTvKeyboard) AccentRed else Color(0x44FFFFFF), CircleShape)
                            .clickable(interactionSource = kbInter, indication = null) {
                                showTvKeyboard = !showTvKeyboard
                            }
                            .padding(7.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (showTvKeyboard) Icons.Default.KeyboardHide else Icons.Default.Keyboard,
                            contentDescription = "Bàn phím",
                            tint = Color.White,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                }
                val micInter = remember { MutableInteractionSource() }
                val micFoc by micInter.collectIsFocusedAsState()
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(if (micFoc) AccentRed else Color(0x3300E5FF))
                        .border(1.dp, if (micFoc) Color.White else Color(0x8800E5FF), CircleShape)
                        .clickable(interactionSource = micInter, indication = null) {
                            com.duytv.app.MainActivity.triggerInAppVoice()
                        }
                        .padding(7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Mic,
                        contentDescription = "Tìm bằng giọng nói",
                        tint = if (micFoc) Color.White else Color(0xFF00E5FF),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Quick Suggestion Pills
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (recentSearches.isNotEmpty()) {
                item {
                    val clearRecentInter = remember { MutableInteractionSource() }
                    val clearRecentFoc by clearRecentInter.collectIsFocusedAsState()
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (clearRecentFoc) AccentRed else Color(0x33E50914))
                            .border(
                                width = if (clearRecentFoc) 1.5.dp else 1.dp,
                                color = if (clearRecentFoc) Color.White else AccentRed,
                                shape = RoundedCornerShape(20.dp)
                            )
                            .clickable(interactionSource = clearRecentInter, indication = null) {
                                com.duytv.app.data.AppCacheManager.clearRecentSearches(context)
                                recentSearches = emptyList()
                            }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(text = "🗑️ Xóa lịch sử tìm", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            items(popularKeywords) { tag ->
                val tagInter = remember { MutableInteractionSource() }
                val tagFoc by tagInter.collectIsFocusedAsState()

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (tagFoc) AccentRed else Color(0xFF171F30))
                        .border(
                            width = if (tagFoc) 1.5.dp else 1.dp,
                            color = if (tagFoc) Color.White else Color(0x26FFFFFF),
                            shape = RoundedCornerShape(20.dp)
                        )
                        .clickable(interactionSource = tagInter, indication = null) {
                            val cleanTag = tag.removePrefix("🕒 ").trim()
                            query = cleanTag
                            performSearch(cleanTag)
                        }
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(text = tag, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        // Source Filters if results are found
        if (allResults.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            val filters = listOf(
                Triple("ALL", "TẤT CẢ (${allResults.size})", Color(0xFF252B3B)),
                Triple("COBEPHIM", "🌸 COBEPHIM (${allResults.count { it.source == "CoBePhim" }})", Color(0xFFD81B60)),
                Triple("TORRENT", "💎 4K TORRENT (${allResults.count { it.source == "Torrent4K" }})", Color(0xFFE50914)),
                Triple("KKPHIM", "⚡ KKPHIM (${allResults.count { it.source == "KKPhim" }})", Color(0xFF00897B)),
                Triple("VSMOV", "🔥 VSMOV (${allResults.count { it.source == "VSMOV" }})", Color(0xFFEF6C00)),
                Triple("NGUONC", "🌐 NGUỒN C (${allResults.count { it.source == "NguonC" }})", Color(0xFF5E35B1))
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(filters, key = { it.first }) { (id, title, color) ->
                    val isSelected = (selectedSourceFilter == id)
                    val fInter = remember { MutableInteractionSource() }
                    val isFFoc by fInter.collectIsFocusedAsState()

                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (isFFoc) AccentRed else if (isSelected) color else CardBg)
                            .border(
                                width = if (isFFoc) 1.5.dp else 1.dp,
                                color = if (isFFoc || isSelected) Color.White else Color(0x26FFFFFF),
                                shape = RoundedCornerShape(18.dp)
                            )
                            .clickable(interactionSource = fInter, indication = null) {
                                selectedSourceFilter = id
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = title,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = if (isSelected || isFFoc) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Middle Results & Discovery Stage (weight(1f) keeps keyboard docked at bottom)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(top = 10.dp)
        ) {
            if (isSearching) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = AccentRed)
                        Spacer(modifier = Modifier.height(12.dp))
                        Text("Đang tìm kiếm đồng thời trên tất cả nguồn phim...", color = TextDim, fontSize = 13.sp)
                    }
                }
            } else if (query.isBlank()) {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (discoveryMovies.isNotEmpty()) {
                        Text(
                            text = "🔥 PHIM ĐỀ XUẤT XEM NGAY",
                            color = Color(0xFFFFD54F),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(minSize = screenConfig.gridMinCardWidthDp.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(discoveryMovies, key = { "disc_" + it.source + "_" + it.slug }) { movie ->
                                MovieCard(
                                    movie = movie,
                                    cardWidth = null,
                                    onClick = { onMovieSelected(movie.slug) }
                                )
                            }
                        }
                    } else if (discoveryChannels.isNotEmpty()) {
                        Text(
                            text = "📺 KÊNH TRUYỀN HÌNH NỔI BẬT",
                            color = Color(0xFF00E676),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(discoveryChannels, key = { "dch_" + it.id + "_" + it.name }) { ch ->
                                com.duytv.app.ui.components.TvChannelCard(
                                    channel = ch,
                                    onClick = { onPlayLiveChannel(ch) }
                                )
                            }
                        }
                    }
                }
            } else if (allResults.isEmpty() && matchedChannels.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Không tìm thấy kết quả cho \"$query\" trên bất kỳ nguồn phim nào.", color = TextDim, fontSize = 14.sp)
                }
            } else if (filteredResults.isEmpty() && allResults.isNotEmpty() && selectedSourceFilter != "ALL") {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Nguồn đang chọn chưa có kết quả cho \"$query\".",
                            color = TextDim,
                            fontSize = 14.sp
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        val resetInter = remember { MutableInteractionSource() }
                        val resetFoc by resetInter.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (resetFoc) AccentRed else Color(0xFF00897B))
                                .border(1.5.dp, Color.White, RoundedCornerShape(10.dp))
                                .clickable(interactionSource = resetInter, indication = null) {
                                    selectedSourceFilter = "ALL"
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = "🔎 Xem tất cả (${allResults.size} kết quả)",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (matchedChannels.isNotEmpty()) {
                        Text(
                            text = "📺 KÊNH TRUYỀN HÌNH TRỰC TIẾP (${matchedChannels.size} kênh):",
                            color = Color(0xFF00E676),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(bottom = 10.dp)
                        ) {
                            items(matchedChannels, key = { it.id + "_" + it.name }) { ch ->
                                com.duytv.app.ui.components.TvChannelCard(
                                    channel = ch,
                                    onClick = { onPlayLiveChannel(ch) }
                                )
                            }
                        }
                    }
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = screenConfig.gridMinCardWidthDp.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        items(filteredResults, key = { it.source + "_" + it.slug + "_" + it.name }) { movie ->
                            MovieCard(
                                movie = movie,
                                cardWidth = null,
                                onClick = { onMovieSelected(movie.slug) }
                            )
                        }
                    }
                }
            }
        }

        // Bottom-Docked Cinema-Glass TV Keyboard (default expanded on TV)
        if (showTvKeyboard) {
            Spacer(modifier = Modifier.height(8.dp))
            val kbRows = listOf(
                listOf("A", "B", "C", "D", "E", "F", "G", "H", "I", "J", "K", "L", "M"),
                listOf("N", "O", "P", "Q", "R", "S", "T", "U", "V", "W", "X", "Y", "Z"),
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", "CÁCH", "XÓA", "ẨN")
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .widthIn(max = 860.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xF5171F30), Color(0xFC0D121D))
                        )
                    )
                    .border(1.dp, Color(0x38FFFFFF), RoundedCornerShape(18.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                kbRows.forEach { rowKeys ->
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        rowKeys.forEach { label ->
                            val kInter = remember(label) { MutableInteractionSource() }
                            val kFoc by kInter.collectIsFocusedAsState()
                            val isAction = label.length > 1
                            val keyWeight = when (label) {
                                "CÁCH" -> 1.6f
                                "XÓA" -> 1.4f
                                "ẨN" -> 1.3f
                                else -> 1f
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(keyWeight)
                                    .height(40.dp)
                                    .then(if (label == "A") Modifier.focusRequester(firstKeyFocusRequester) else Modifier)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (kFoc) AccentRed else if (isAction) Color(0xFF2A354D) else Color(0xFF1E2638))
                                    .border(
                                        width = if (kFoc) 1.5.dp else 1.dp,
                                        color = if (kFoc) Color.White else if (isAction) Color(0x40FFFFFF) else Color(0x26FFFFFF),
                                        shape = RoundedCornerShape(9.dp)
                                    )
                                    .clickable(interactionSource = kInter, indication = null) {
                                        when (label) {
                                            "CÁCH" -> { query += " "; performSearch(query) }
                                            "XÓA" -> if (query.isNotEmpty()) { query = query.dropLast(1); performSearch(query) }
                                            "ẨN" -> showTvKeyboard = false
                                            else -> { query += label.lowercase(); performSearch(query) }
                                        }
                                    }
                            ) {
                                Text(
                                    text = label,
                                    color = Color.White,
                                    fontSize = if (isAction) 11.sp else 15.sp,
                                    fontWeight = if (kFoc || isAction) FontWeight.Bold else FontWeight.SemiBold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}