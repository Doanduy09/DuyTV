package com.duytv.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import com.duytv.app.util.SeasonalThemeHelper
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.core.content.ContextCompat
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.duytv.app.data.*
import com.duytv.app.ui.components.FootballMatchCard
import com.duytv.app.ui.components.MovieCard
import com.duytv.app.ui.components.TvBanner
import com.duytv.app.ui.components.TvChannelCard
import com.duytv.app.ui.theme.*
import com.duytv.app.util.AppUpdateManager
import com.duytv.app.util.AppVersionInfo
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean

private val hasAutoPlayedOnAppStart = AtomicBoolean(false)

data class NavCategory(
    val id: String,
    val title: String,
    val endpoint: String
)

val NAV_CATEGORIES = listOf(
    NavCategory("all", "🔥 TẤT CẢ", ""),
    NavCategory("fav-movies", "❤️ PHIM YÊU THÍCH", "fav-movies"),
    NavCategory("tv-live", "⚽ BÓNG ĐÁ & TV", "tv-live"),
    NavCategory("co-trang", "🏯 CỔ TRANG & TVB", "the-loai/co-trang"),
    NavCategory("phim-chieu-rap", "🎟️ PHIM CHIẾU RẠP", "phim-chieu-rap"),
    NavCategory("torrent-4k", "💎 4K CINEMA TORRENT", "torrent-4k"),
    NavCategory("phim-bo", "📺 PHIM BỘ", "phim-bo"),
    NavCategory("phim-le", "🎬 PHIM LẺ", "phim-le"),
    NavCategory("phim-thuyet-minh", "🎙️ PHIM BỘ THUYẾT MINH", "phim-thuyet-minh"),
    NavCategory("hoat-hinh", "🧸 HOẠT HÌNH", "hoat-hinh"),
    NavCategory("tv-shows", "🎙️ TV SHOWS", "tv-shows"),
    NavCategory("hanh-dong", "⚡ HÀNH ĐỘNG", "the-loai/hanh-dong"),
    NavCategory("kinh-di", "👻 KINH DỊ", "the-loai/kinh-di"),
    NavCategory("vien-tuong", "🚀 VIỄN TƯỞNG", "the-loai/vien-tuong"),
    NavCategory("hai-huoc", "😂 HÀI HƯỚC", "the-loai/hai-huoc")
)

@Composable
fun HomeScreen(
    repository: MovieRepository,
    onMovieSelected: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onResumePlayback: (WatchHistoryItem) -> Unit,
    onPlayLiveStream: (title: String, streamUrl: String, posterUrl: String?, backupUrls: List<String>) -> Unit = { _, _, _, _ -> },
    initialCategoryId: String? = null,
    listState: LazyListState = rememberLazyListState(),
    persistedCategoryId: String? = null,
    onCategoryChanged: (String) -> Unit = {},
    onOpenEpgGrid: () -> Unit = {},
    onOpenMultiview: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Khởi tạo ngay tức thì từ bộ nhớ đệm L1 RAM / L2 Disk để mở app không độ trễ (< 30ms)
    val cachedHome = AppCacheManager.cachedHomeData
    val initialTvSports = AppCacheManager.cachedTvSports ?: TvSportsData(channels = AppCacheManager.activeChannels)
    val hasCache = (cachedHome != null && cachedHome.latestMovies.isNotEmpty()) || initialTvSports.channels.isNotEmpty()

    // Luôn mở giao diện ngay lập tức mà không chặn bằng màn hình xoay xoay (Stale-While-Revalidate)
    var isLoading by remember { mutableStateOf(false) }
    var isSilentSyncing by remember { mutableStateOf(!hasCache) }
    var selectedCategory by remember {
        val initId = initialCategoryId ?: persistedCategoryId
        mutableStateOf(NAV_CATEGORIES.firstOrNull { it.id == initId } ?: NAV_CATEGORIES.first())
    }

    // Swimlane lists for "TẤT CẢ" view - Nạp trực tiếp từ Cache
    var latestMovies by remember { mutableStateOf<List<MovieItemDto>>(cachedHome?.latestMovies ?: emptyList()) }
    var cinemaMovies by remember { mutableStateOf<List<MovieItemDto>>(cachedHome?.cinemaMovies ?: emptyList()) }
    var torrentMovies by remember { mutableStateOf<List<MovieItemDto>>(cachedHome?.torrentMovies ?: emptyList()) }
    var seriesMovies by remember { mutableStateOf<List<MovieItemDto>>(cachedHome?.seriesMovies ?: emptyList()) }
    var singleMovies by remember { mutableStateOf<List<MovieItemDto>>(cachedHome?.singleMovies ?: emptyList()) }
    var animeMovies by remember { mutableStateOf<List<MovieItemDto>>(cachedHome?.animeMovies ?: emptyList()) }
    var watchHistory by remember { mutableStateOf<List<WatchHistoryItem>>(emptyList()) }

    // Dữ liệu Bóng đá & TV Live đa luồng
    var tvSportsData by remember { mutableStateOf<TvSportsData?>(initialTvSports) }
    var currentHeartbeatMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var selectedMatchForStreams by remember { mutableStateOf<FootballMatchGroup?>(null) }
    var tvSubFilter by remember { mutableStateOf("all") }

    // 1 duy nhất Heartbeat Clock coroutine (cập nhật mỗi 30 giây để tránh recompose toàn màn hình mỗi giây trên chip TV)
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            currentHeartbeatMillis = System.currentTimeMillis()
        }
    }

    // Specific Category list & pagination state
    fun cachedListForCategory(catId: String): List<MovieItemDto> = when (catId) {
        "phim-le" -> singleMovies
        "phim-bo" -> seriesMovies
        "phim-thuyet-minh" -> animeMovies
        "phim-chieu-rap" -> cinemaMovies
        "torrent-4k" -> torrentMovies
        "fav-movies" -> AppCacheManager.favoriteMovies
        else -> emptyList()
    }
    var categoryMovies by remember { mutableStateOf<List<MovieItemDto>>(cachedListForCategory(selectedCategory.id)) }
    var categoryPage by remember { mutableIntStateOf(1) }
    var isCategoryLoadingMore by remember { mutableStateOf(false) }
    var categoryJob by remember { mutableStateOf<Job?>(null) }
    var favChannelsVersion by remember { mutableIntStateOf(0) }
    var assistantRoleRefreshTick by remember { mutableIntStateOf(0) }
    val assistantRoleLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        assistantRoleRefreshTick++
    }
    var showSourceSettingsDialog by remember { mutableStateOf(false) }
    var showSportsSourceDialog by remember { mutableStateOf(false) }
    var showPhoneCastHelpDialog by remember { mutableStateOf(false) }
    var showAppUpdateDialog by remember { mutableStateOf(false) }
    var remoteUpdateInfo by remember { mutableStateOf<AppVersionInfo?>(null) }
    var favoriteMoviesList by remember { mutableStateOf(AppCacheManager.favoriteMovies) }
    val currentVersionCode = remember { AppUpdateManager.getCurrentVersionCode(context) }
    val currentVersionName = remember { AppUpdateManager.getCurrentVersionName(context) }

    val currentTime = remember(currentHeartbeatMillis / 60_000L) {
        val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
        sdf.format(Date(currentHeartbeatMillis))
    }

    fun reloadAllMovies(silent: Boolean = true, forceRefreshSports: Boolean = false, showSuccessToast: Boolean = false) {
        scope.launch {
            if (!silent) {
                isLoading = true
            } else {
                isSilentSyncing = true
            }
            try {
                try { RemoteConfigManager.refreshIfStale() } catch (_: Exception) {}
                if (selectedCategory.id == "all") {
                    val latestDef = async { try { repository.getNewUpdatedMovies(1) } catch (_: Exception) { emptyList() } }
                    val cinemaDef = async { try { repository.getMoviesByCategory("phim-chieu-rap", 1) } catch (_: Exception) { emptyList() } }
                    val torrentDef = async { try { repository.getTop4KTorrents(1) } catch (_: Exception) { emptyList() } }
                    val seriesDef = async { try { repository.getMoviesByCategory("phim-bo", 1) } catch (_: Exception) { emptyList() } }
                    val singleDef = async { try { repository.getMoviesByCategory("phim-le", 1) } catch (_: Exception) { emptyList() } }
                    val animeDef = async { try { repository.getMoviesByCategory("phim-thuyet-minh", 1) } catch (_: Exception) { emptyList() } }
                    val tvSportsDef = async { try { repository.getTvAndSportsData(forceRefresh = forceRefreshSports) } catch (_: Exception) { TvSportsData() } }

                    val resLatest = latestDef.await()
                    val resCinema = cinemaDef.await()
                    val resTorrent = torrentDef.await()
                    val resSeries = seriesDef.await()
                    val resSingle = singleDef.await()
                    val resAnime = animeDef.await()
                    val resTvSports = tvSportsDef.await()

                    // Kiểm tra diff trước khi gán để chống nhảy focus trên remote Android TV
                    if (resLatest.isNotEmpty() && resLatest != latestMovies) latestMovies = resLatest
                    if (resCinema.isNotEmpty() && resCinema != cinemaMovies) cinemaMovies = resCinema
                    if (resTorrent.isNotEmpty() && resTorrent != torrentMovies) torrentMovies = resTorrent
                    if (resSeries.isNotEmpty() && resSeries != seriesMovies) seriesMovies = resSeries
                    if (resSingle.isNotEmpty() && resSingle != singleMovies) singleMovies = resSingle
                    if (resAnime.isNotEmpty() && resAnime != animeMovies) animeMovies = resAnime
                    if (resTvSports.channels.isNotEmpty() || resTvSports.matches.isNotEmpty()) {
                        if (resTvSports != tvSportsData) {
                            tvSportsData = resTvSports
                            AppCacheManager.saveTvSports(resTvSports, context)
                        }
                    }

                    // Lưu snapshot vào cache L1/L2
                    AppCacheManager.saveHomeData(
                        HomeCacheData(
                            latestMovies = latestMovies,
                            cinemaMovies = cinemaMovies,
                            torrentMovies = torrentMovies,
                            seriesMovies = seriesMovies,
                            singleMovies = singleMovies,
                            animeMovies = animeMovies
                        ),
                        context
                    )
                } else if (selectedCategory.id == "fav-movies") {
                    favoriteMoviesList = AppCacheManager.favoriteMovies
                    categoryPage = 1
                    categoryMovies = favoriteMoviesList
                } else if (selectedCategory.id == "tv-live") {
                    val res = try { repository.getTvAndSportsData(forceRefresh = true) } catch (_: Exception) { TvSportsData() }
                    if (res.channels.isNotEmpty() || res.matches.isNotEmpty()) {
                        tvSportsData = res
                        AppCacheManager.saveTvSports(res, context)
                    }
                } else {
                    val fetched = try { repository.getMoviesByCategory(selectedCategory.endpoint, 1) } catch (_: Exception) { emptyList() }
                    if (fetched.isNotEmpty()) {
                        categoryPage = 1
                        categoryMovies = fetched
                    }
                }
                if (showSuccessToast) {
                    Toast.makeText(context, "✅ Đã cập nhật kho phim mới & lịch bóng đá trực tiếp!", Toast.LENGTH_SHORT).show()
                }
            } finally {
                isLoading = false
                isSilentSyncing = false
            }
        }
    }

    fun reloadSportsOnly() {
        scope.launch {
            isSilentSyncing = true
            try {
                val res = try { repository.getTvAndSportsData(forceRefresh = true) } catch (_: Exception) { TvSportsData() }
                if (res.channels.isNotEmpty() || res.matches.isNotEmpty()) {
                    tvSportsData = res
                    AppCacheManager.saveTvSports(res, context)
                }
            } finally {
                isSilentSyncing = false
            }
        }
    }

    // [✅ ĐÃ CHUẨN - CẤM SỬA]: Khởi tạo lastAutoSyncMillis = System.currentTimeMillis() để tránh ON_RESUME
    // chạy trùng lặp reloadAllMovies() lần thứ 2 ngay lúc vừa mở app.
    var lastAutoSyncMillis by remember { mutableLongStateOf(System.currentTimeMillis()) }

    fun checkAndPromptGitHubUpdate(isManual: Boolean = false) {
        scope.launch {
            if (!isManual && !AppUpdateManager.shouldAutoCheck(context)) {
                return@launch
            }
            try {
                val latestVer = AppUpdateManager.checkForUpdate()
                if (latestVer != null) {
                    AppUpdateManager.recordCheckSuccess(context)
                    remoteUpdateInfo = latestVer
                    val hasNewer = latestVer.versionCode > currentVersionCode
                    if (hasNewer) {
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            AppUpdateManager.preDownloadIfNeeded(context, latestVer)
                        }
                        if (!isManual && AppUpdateManager.isVersionIgnored(context, latestVer.versionCode)) {
                            return@launch
                        }
                        showAppUpdateDialog = true
                    } else if (isManual) {
                        Toast.makeText(
                            context,
                            "✅ Bạn đang dùng phiên bản mới nhất v$currentVersionName (Build #$currentVersionCode)!",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } else if (isManual) {
                    Toast.makeText(context, "⚠️ Không thể kiểm tra máy chủ cập nhật lúc này.", Toast.LENGTH_SHORT).show()
                }
            } catch (_: Exception) {
                if (isManual) {
                    Toast.makeText(context, "⚠️ Lỗi khi kiểm tra bản cập nhật.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        AppCacheManager.init(context, MovieRepository.getVerifiedOfficialChannels())
        RemoteConfigManager.loadLocalCustomSources(context)
        watchHistory = WatchHistoryManager.getHistory(context)
        favoriteMoviesList = AppCacheManager.favoriteMovies
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            WatchHistoryManager.syncWithLanHub(context)
            val synced = WatchHistoryManager.getHistory(context)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                watchHistory = synced
            }
        }
        if (AppCacheManager.getPreferredAutoPlayLastChannel(context) &&
            selectedCategory.id == "all" &&
            hasAutoPlayedOnAppStart.compareAndSet(false, true)
        ) {
            val lastChName = AppCacheManager.lastWatchedChannelName
            val lastCh = AppCacheManager.activeChannels.firstOrNull {
                it.name.equals(lastChName, ignoreCase = true)
            } ?: AppCacheManager.activeChannels.firstOrNull()
            if (lastCh != null) {
                val allUrls = AppCacheManager.rankHealthyStreams(lastCh.name, lastCh.allStreamUrls())
                onPlayLiveStream(lastCh.name, allUrls.firstOrNull() ?: lastCh.streamUrl, lastCh.logoUrl, allUrls.drop(1))
            }
        }
        checkAndPromptGitHubUpdate(isManual = false)
        scope.launch {
            RemoteConfigManager.fetchRemoteConfig()
            lastAutoSyncMillis = System.currentTimeMillis()
            reloadAllMovies(silent = true, forceRefreshSports = true)
        }
    }

    // Tự động đồng bộ ngầm định kỳ (Auto-Sync Daemon):
    // - Mỗi 3 phút cập nhật lịch & luồng bóng đá trực tiếp
    // - Mỗi 6 phút cập nhật phim mới từ tất cả các trang web
    // (Bản cập nhật app chỉ kiểm tra 1 lần khi mở app, không thăm dò liên tục gây phiền)
    LaunchedEffect(Unit) {
        var cycle = 0
        while (true) {
            delay(180_000L) // 3 phút
            cycle++
            lastAutoSyncMillis = System.currentTimeMillis()
            if (cycle % 2 == 0) {
                reloadAllMovies(silent = true, forceRefreshSports = true)
            } else {
                reloadSportsOnly()
            }
        }
    }

    // Tự động đồng bộ thông minh mỗi khi mở lại ứng dụng (ON_RESUME) trên Tivi / Box
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                watchHistory = WatchHistoryManager.getHistory(context)
                favoriteMoviesList = AppCacheManager.favoriteMovies
                val now = System.currentTimeMillis()
                if (now - lastAutoSyncMillis > 60_000L) {
                    lastAutoSyncMillis = now
                    reloadAllMovies(silent = true, forceRefreshSports = true)
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // When switching category tabs
    fun switchCategory(category: NavCategory) {
        categoryJob?.cancel()
        selectedCategory = category
        onCategoryChanged(category.id)
        if (category.id == "fav-movies") {
            favoriteMoviesList = AppCacheManager.favoriteMovies
            categoryPage = 1
            categoryMovies = favoriteMoviesList
            isCategoryLoadingMore = false
        } else if (category.id == "tv-live") {
            isCategoryLoadingMore = false
            if (tvSportsData == null) {
                categoryJob = scope.launch {
                    isCategoryLoadingMore = true
                    try {
                        tvSportsData = try { repository.getTvAndSportsData() } catch (_: Exception) { TvSportsData() }
                    } finally {
                        isCategoryLoadingMore = false
                    }
                }
            }
        } else if (category.id != "all") {
            val prefill = cachedListForCategory(category.id)
            categoryMovies = prefill
            categoryJob = scope.launch {
                isCategoryLoadingMore = true
                categoryPage = 1
                try {
                    val fetched = if (category.id == "torrent-4k") {
                        repository.getTop4KTorrents(1)
                    } else {
                        repository.getMoviesByCategory(category.endpoint, 1)
                    }
                    if (fetched.isNotEmpty()) {
                        categoryMovies = fetched
                    }
                } finally {
                    isCategoryLoadingMore = false
                }
            }
        } else {
            isCategoryLoadingMore = false
        }
    }

    LaunchedEffect(initialCategoryId) {
        if (!initialCategoryId.isNullOrBlank()) {
            val target = NAV_CATEGORIES.firstOrNull { it.id == initialCategoryId }
            if (target != null && (target != selectedCategory || categoryMovies.isEmpty())) {
                switchCategory(target)
            }
        } else if (selectedCategory.id != "all" && categoryMovies.isEmpty()) {
            switchCategory(selectedCategory)
        }
    }

    // Function to load more movies for specific category
    fun loadMoreCategoryMovies() {
        if (isCategoryLoadingMore || selectedCategory.id == "fav-movies" || selectedCategory.id == "tv-live" || selectedCategory.id == "all") return
        val activeCat = selectedCategory
        categoryJob?.cancel()
        categoryJob = scope.launch {
            isCategoryLoadingMore = true
            try {
                val nextPage = categoryPage + 1
                val newItems = if (activeCat.id == "torrent-4k") {
                    repository.getTop4KTorrents(nextPage)
                } else {
                    repository.getMoviesByCategory(activeCat.endpoint, nextPage)
                }
                if (newItems.isNotEmpty() && selectedCategory.id == activeCat.id) {
                    categoryMovies = categoryMovies + newItems
                    categoryPage = nextPage
                }
            } finally {
                isCategoryLoadingMore = false
            }
        }
    }

    val config = LocalConfiguration.current
    val screenWidthDp = config.screenWidthDp
    val screenHeightDp = config.screenHeightDp
    val isInMultiWindow = (context as? android.app.Activity)?.isInMultiWindowMode == true
    val screenConfig = remember(context, screenWidthDp, screenHeightDp, config.orientation) {
        com.duytv.app.util.HardwareOptimizer.detectScreenConfig(context, screenWidthDp, screenHeightDp)
    }
    val capabilityProfile = remember(context, screenWidthDp, screenHeightDp, isInMultiWindow) {
        com.duytv.app.util.HardwareOptimizer.getCapabilityProfile(
            context = context,
            screenWidthDp = screenWidthDp,
            screenHeightDp = screenHeightDp,
            isInMultiWindow = isInMultiWindow
        )
    }
    val deviceIdentity = remember(context) {
        com.duytv.app.util.HardwareOptimizer.getDeviceIdentity(context)
    }
    var showTvCompanionDialog by remember { mutableStateOf(false) }
    var showSystemDiagDialog by remember { mutableStateOf(false) }
    var isSeniorModeActive by remember { mutableStateOf(com.duytv.app.util.SeniorModeManager.isSeniorMode(context)) }
    val isDefaultVoiceAssistant = remember(currentHeartbeatMillis, showSystemDiagDialog, assistantRoleRefreshTick) {
        com.duytv.app.service.AssistantRoleHelper.isDefaultAssistant(context)
    }
    LaunchedEffect(tvSportsData) {
        if (screenConfig.isTv) {
            val bootId = com.duytv.app.util.SeniorModeManager.getBootChannelId(context)
            if (bootId.isNotBlank()) {
                val ch = (tvSportsData?.channels.orEmpty() + AppCacheManager.activeChannels)
                    .firstOrNull { it.id == bootId || it.name.equals(bootId, ignoreCase = true) }
                if (ch != null && hasAutoPlayedOnAppStart.compareAndSet(false, true)) {
                    val ranked = AppCacheManager.rankHealthyStreams(ch.name, ch.allStreamUrls())
                    onPlayLiveStream(ch.name, ranked.firstOrNull() ?: ch.streamUrl, ch.logoUrl, ranked.drop(1))
                }
            }
        }
    }
    // Ẩn banner "Đã tự nhận dạng thiết bị" khỏi màn hình chính theo yêu cầu Anh Duy
    // (tự nhận dạng & tối ưu phần cứng vẫn chạy ngầm 100%, thông số vẫn xem được trong mục Hệ thống).
    var showDeviceOnboardingBanner by remember { mutableStateOf(false) }
    val isCompactScreen = screenWidthDp < 960
    val horizontalPad = screenConfig.horizontalPaddingDp.dp
    val isTvDeviceCheck = screenConfig.isTv
    val verticalPad = screenConfig.verticalPaddingDp.dp
    val effectiveContentWidthDp = if (capabilityProfile.uiShellMode == com.duytv.app.util.HardwareOptimizer.UiShellMode.TABLET_NAV_RAIL) {
        (screenWidthDp - 74).coerceAtLeast(320)
    } else screenWidthDp
    val gridColumns = when {
        screenConfig.isTv -> 6
        effectiveContentWidthDp >= 900 -> 5
        effectiveContentWidthDp >= 580 -> 4
        else -> 3
    }

    // Lưu đệm (Memoize) phân nhóm 588 kênh truyền hình 1 lần duy nhất khi tvSportsData đổi để cuộn 144Hz/60fps 0ms độ trễ
    val channelGroupsMemo = remember(tvSportsData) {
        val chs = tvSportsData?.channels ?: emptyList()
        val vtv = chs.filter {
            it.groupTitle == "VTV Quốc Gia" || (it.name.startsWith("VTV", ignoreCase = true) && !it.name.startsWith("VTVcab", ignoreCase = true)) || it.name.contains("ANTV") || it.name.contains("QPVN")
        }
        val thvl = chs.filter {
            it.groupTitle == "THVL Vĩnh Long" || it.name.contains("THVL", ignoreCase = true) || it.name.contains("Vĩnh Long", ignoreCase = true)
        }
        val htv = chs.filter {
            it.groupTitle == "HTV TP.HCM" || it.name.startsWith("HTV", ignoreCase = true)
        }
        val sctv = chs.filter {
            it.groupTitle == "Truyền Hình SCTV" || it.name.startsWith("SCTV", ignoreCase = true)
        }
        val vtvcab = chs.filter {
            it.groupTitle == "Truyền Hình VTVcab" || it.name.startsWith("VTVcab", ignoreCase = true) || it.name.startsWith("ON ", ignoreCase = true)
        }
        val quocte = chs.filter {
            it.groupTitle == "Kênh Quốc Tế VIP"
        }
        val used = (vtv + thvl + htv + sctv + vtvcab + quocte)
            .map { MovieRepository.normalizeChannelKey(it.name) }
            .toSet()
        val tinh = chs.filter { MovieRepository.normalizeChannelKey(it.name) !in used }
        arrayOf(vtv, thvl, htv, sctv, vtvcab, quocte, tinh)
    }
    val favChannelsMemo = remember(tvSportsData, favChannelsVersion) {
        tvSportsData?.channels.orEmpty().filter { AppCacheManager.isFavoriteChannel(it.name) }
    }

    var seasonalMode by remember { mutableStateOf(SeasonalThemeHelper.getSavedMode(context)) }
    val phaseBucket = currentHeartbeatMillis / (15 * 60_000L)
    val seasonalTheme = remember(seasonalMode, phaseBucket) {
        SeasonalThemeHelper.getTheme(seasonalMode, Calendar.getInstance().apply { timeInMillis = currentHeartbeatMillis })
    }
    DisposableEffect(context) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context?, intent: android.content.Intent?) {
                val rawKey = intent?.getStringExtra(SeasonalThemeHelper.EXTRA_SEASON_MODE) ?: return
                val synced = SeasonalThemeHelper.SeasonMode.fromKey(rawKey)
                if (synced != seasonalMode) {
                    seasonalMode = synced
                    SeasonalThemeHelper.saveMode(context, synced, broadcast = false)
                }
            }
        }
        val filter = android.content.IntentFilter(SeasonalThemeHelper.ACTION_SEASON_SYNC)
        try {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        } catch (_: Exception) {}
        onDispose {
            try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        }
    }
    val isLowRamSeasonal = remember(context) {
        com.duytv.app.util.HardwareOptimizer.getProfile(context).isLowRamDevice
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                androidx.compose.ui.graphics.Brush.verticalGradient(
                    colors = listOf(
                        Color(seasonalTheme.topBgHex),
                        Color(seasonalTheme.midBgHex),
                        Color(seasonalTheme.bottomBgHex)
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .displayCutoutPadding()
    ) {
        if (!isLowRamSeasonal && seasonalTheme.particleKind != SeasonalThemeHelper.ParticleKind.NONE) {
            val trans = rememberInfiniteTransition(label = "app_seasonal_particles")
            val phase by trans.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 15_000, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "app_particle_phase"
            )
            val pColor = when (seasonalTheme.particleKind) {
                SeasonalThemeHelper.ParticleKind.SNOW -> Color(0xFFE0F2FE)
                SeasonalThemeHelper.ParticleKind.BLOSSOM -> Color(0xFFFDE047)
                SeasonalThemeHelper.ParticleKind.SUN_MOTE -> Color(0xFF7DD3FC)
                SeasonalThemeHelper.ParticleKind.LEAF -> Color(0xFFFBBF24)
                SeasonalThemeHelper.ParticleKind.NONE -> Color.Transparent
            }
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val count = 12
                for (i in 0 until count) {
                    val seed = (i * 67 + 13) % 100
                    val speedMul = 0.7f + (seed % 5) * 0.14f
                    val baseX = ((i + 0.5f) / count.toFloat()) * w
                    val drift = kotlin.math.sin((phase * 6.283f + i) * 1.1f) * (w * 0.02f)
                    val yNorm = (phase * speedMul + (seed / 100f)) % 1f
                    drawCircle(
                        color = pColor.copy(alpha = 0.22f),
                        radius = 3f + (seed % 3) * 1.5f,
                        center = androidx.compose.ui.geometry.Offset((baseX + drift).coerceIn(0f, w), yNorm * h)
                    )
                }
            }
        }
        val isMobileBottomShell = capabilityProfile.uiShellMode == com.duytv.app.util.HardwareOptimizer.UiShellMode.MOBILE_BOTTOM_BAR
        val isTabletRailShell = capabilityProfile.uiShellMode == com.duytv.app.util.HardwareOptimizer.UiShellMode.TABLET_NAV_RAIL
        val epgMinuteBucket = currentHeartbeatMillis / 60_000L
        val epgRevision by com.duytv.app.data.EpgManager.epgRevision.collectAsState()
        val hotMatchAlert = remember(tvSportsData, currentHeartbeatMillis / 30_000L) {
            com.duytv.app.util.MatchAlertEngine.findHotMatchAlert(tvSportsData?.matches.orEmpty(), currentHeartbeatMillis)
        }
        if (!isSeniorModeActive) {
        Row(modifier = Modifier.fillMaxSize()) {
            if (isTabletRailShell) {
                Column(
                    modifier = Modifier
                        .width(74.dp)
                        .fillMaxHeight()
                        .background(Color(0xCC0D1322))
                        .border(1.dp, Color(0x22FFFFFF))
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 14.dp, horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val railItems = listOf(
                        Triple("Trang\nChủ", "🏠", selectedCategory.id == "all") to { switchCategory(NAV_CATEGORIES.first()) },
                        Triple("TV &\nBóng", "⚽", selectedCategory.id == "tv-live") to {
                            NAV_CATEGORIES.firstOrNull { it.id == "tv-live" }?.let { switchCategory(it) }
                        },
                        Triple("Giọng\nNói", "🎙️", false) to { com.duytv.app.MainActivity.triggerInAppVoice() },
                        Triple("Tìm\nKiếm", "🔍", false) to { onOpenSearch() },
                        Triple("Nguồn\nPhim", "⚙", false) to { showSourceSettingsDialog = true },
                        Triple("TV\nRemote", "📡", showTvCompanionDialog) to { showTvCompanionDialog = true }
                    )
                    for ((meta, action) in railItems) {
                        val (lbl, iconEmoji, active) = meta
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (active) AccentRed.copy(alpha = 0.85f) else Color.Transparent)
                                .clickable { action() }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(text = iconEmoji, fontSize = 18.sp)
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = lbl,
                                color = if (active) Color.White else TextDim,
                                fontSize = 10.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                lineHeight = 12.sp
                            )
                        }
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(
                    start = horizontalPad,
                    end = horizontalPad,
                    top = verticalPad,
                    bottom = if (isMobileBottomShell) 78.dp else verticalPad
                ),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // 0. Thẻ tự nhận dạng thiết bị lần đầu (1-Time Smart Onboarding Banner theo loại máy)
                if (showDeviceOnboardingBanner) {
                    item(key = "device_onboarding_v1") {
                        val dismissInter = remember { MutableInteractionSource() }
                        val dismissFoc by dismissInter.collectIsFocusedAsState()
                        val onboardingButtons: @Composable () -> Unit = {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = if (isMobileBottomShell) {
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                } else {
                                    Modifier
                                }
                            ) {
                                if (!isDefaultVoiceAssistant) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF059669))
                                            .clickable {
                                                try {
                                                    assistantRoleLauncher.launch(
                                                        com.duytv.app.service.AssistantRoleHelper.createSetDefaultAssistantIntent(context)
                                                    )
                                                } catch (_: Exception) {
                                                    showSystemDiagDialog = true
                                                }
                                            }
                                            .padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            text = if (isMobileBottomShell) "🎙️ Giọng Nói DuyTV" else "🎙️ Đặt Giọng Nói DuyTV Mặc Định",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1
                                        )
                                    }
                                }
                                if (!isTvDeviceCheck) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF0284C7))
                                            .clickable { showTvCompanionDialog = true }
                                            .padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("📡 Điều khiển TV", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                    }
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF334155))
                                        .clickable { showSystemDiagDialog = true }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("🩺 Hệ thống", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (dismissFoc) AccentRed else Color(0xFF26334D))
                                        .border(if (dismissFoc) 1.5.dp else 0.dp, Color.White, RoundedCornerShape(8.dp))
                                        .clickable(interactionSource = dismissInter, indication = null) {
                                            showDeviceOnboardingBanner = false
                                            context.getSharedPreferences("duytv_app_prefs", android.content.Context.MODE_PRIVATE)
                                                .edit().putBoolean("onboarding_device_v1_seen", true).apply()
                                        }
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("Đã hiểu ✓", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                            }
                        }
                        val bannerContainerMod = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xDD132238))
                            .border(1.dp, Color(0xFF00E5FF), RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp)
                        if (isMobileBottomShell) {
                            Column(
                                modifier = bannerContainerMod,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "✨ Đã tự nhận dạng: ${deviceIdentity.displayName} (${deviceIdentity.totalRamMb}MB RAM)",
                                    color = Color(0xFF00E5FF),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${capabilityProfile.autoTuneSummary} • ${deviceIdentity.socName}",
                                    color = Color(0xFFD1D5DB),
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                onboardingButtons()
                            }
                        } else {
                            Row(
                                modifier = bannerContainerMod,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "✨ Đã tự nhận dạng: ${deviceIdentity.displayName} (${deviceIdentity.totalRamMb}MB RAM)",
                                        color = Color(0xFF00E5FF),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "${capabilityProfile.autoTuneSummary} • ${deviceIdentity.socName}",
                                        color = Color(0xFFD1D5DB),
                                        fontSize = 11.sp
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                onboardingButtons()
                            }
                        }
                    }
                }

                // 1B. Thẻ Nhắc Trận Cầu Đinh Thông Minh (Smart Match Alert)
                if (hotMatchAlert != null && !isSeniorModeActive) {
                    item(key = "smart_hot_match_alert") {
                        val alertInter = remember { MutableInteractionSource() }
                        val alertFoc by alertInter.collectIsFocusedAsState()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (alertFoc) AccentRed else Color(0xCC1E293B))
                                .border(1.dp, if (alertFoc) Color.White else Color(0xFFEF4444), RoundedCornerShape(10.dp))
                                .clickable(interactionSource = alertInter, indication = null) {
                                    selectedMatchForStreams = hotMatchAlert.match
                                }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Text(
                                    text = hotMatchAlert.badgeText,
                                    color = Color(0xFFFDE047),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Black
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = hotMatchAlert.headline,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text("XEM NGAY ▶", color = Color(0xFF34D399), fontSize = 11.sp, fontWeight = FontWeight.Black)
                        }
                    }
                }

                // 1. Top TV Header (Brand, Status, Search, Clock)
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .horizontalScroll(rememberScrollState())
                        ) {
                            Text(
                                text = "DUY",
                                color = AccentRed,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Black
                            )
                            Text(
                                text = "TV",
                                color = TextWhite,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Black
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Box(
                                modifier = Modifier
                                    .background(CardBg, RoundedCornerShape(4.dp))
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = if (isSilentSyncing || isLoading) "⚡ ĐANG ĐỒNG BỘ..." else "4K ULTRA HD",
                                    color = if (isSilentSyncing || isLoading) Color(0xFFFFD600) else Color(0xFF00E676),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))
                            val seasonInter = remember { MutableInteractionSource() }
                            val seasonFoc by seasonInter.collectIsFocusedAsState()
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (seasonFoc) AccentRed else Color(seasonalTheme.accentHex).copy(alpha = 0.18f))
                                    .border(
                                        width = if (seasonFoc) 1.5.dp else 1.dp,
                                        color = if (seasonFoc) Color.White else Color(seasonalTheme.accentHex),
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = seasonInter, indication = null) {
                                        val modes = SeasonalThemeHelper.SeasonMode.values()
                                        val next = modes[(seasonalMode.ordinal + 1) % modes.size]
                                        seasonalMode = next
                                        SeasonalThemeHelper.saveMode(context, next)
                                        Toast.makeText(context, "Giao diện mùa: ${next.label}", Toast.LENGTH_SHORT).show()
                                    }
                                    .padding(horizontal = 7.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = seasonalTheme.badgeText,
                                    color = if (seasonFoc) Color.White else Color(seasonalTheme.accentHex),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(8.dp))

                            // Search Button
                            val searchInter = remember { MutableInteractionSource() }
                            val searchFoc by searchInter.collectIsFocusedAsState()
                            val searchPress by searchInter.collectIsPressedAsState()
                            val searchActive = searchFoc || searchPress

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (searchActive) AccentRed else CardBg)
                                    .border(
                                        width = if (searchActive) 1.5.dp else 0.dp,
                                        color = Color.White,
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = searchInter, indication = null, onClick = onOpenSearch)
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = "Tìm kiếm",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "TÌM KIẾM",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // 🎙️ Nút Trợ Lý Giọng Nói 1-Chạm (cho Điện thoại, Tablet & TV)
                            val voiceBtnInter = remember { MutableInteractionSource() }
                            val voiceBtnFoc by voiceBtnInter.collectIsFocusedAsState()
                            val voiceBtnPress by voiceBtnInter.collectIsPressedAsState()
                            val voiceBtnActive = voiceBtnFoc || voiceBtnPress
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (voiceBtnActive) AccentRed else Color(0xFF0E3A4D))
                                    .border(
                                        width = if (voiceBtnActive) 1.5.dp else 1.dp,
                                        color = if (voiceBtnActive) Color.White else Color(0xFF00E5FF),
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = voiceBtnInter, indication = null) {
                                        com.duytv.app.MainActivity.triggerInAppVoice()
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = "Điều khiển giọng nói",
                                    tint = if (voiceBtnActive) Color.White else Color(0xFF00E5FF),
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "NÓI",
                                    color = if (voiceBtnActive) Color.White else Color(0xFF00E5FF),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Black
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // Nút 🩺 Chẩn Đoán, Trợ Lý Giọng Nói Mặc Định & Chế Độ Ông Bà
                            val diagInter = remember { MutableInteractionSource() }
                            val diagFoc by diagInter.collectIsFocusedAsState()
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (diagFoc) AccentRed else if (isDefaultVoiceAssistant) Color(0xFF1E293B) else Color(0xFF065F46))
                                    .border(1.dp, if (diagFoc) Color.White else Color(0xFF38BDF8), RoundedCornerShape(6.dp))
                                    .clickable(interactionSource = diagInter, indication = null) { showSystemDiagDialog = true }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (isDefaultVoiceAssistant) "🩺 HỆ THỐNG" else "🎙️ ĐẶT VOICE",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // Nút 1-Chạm Mở Nhanh Kênh Truyền Hình Vừa Xem (#16)
                            val lastWatchedChName = AppCacheManager.lastWatchedChannelName
                            val lastWatchedChObj = remember(lastWatchedChName, tvSportsData) {
                                if (lastWatchedChName.isBlank()) null
                                else AppCacheManager.activeChannels.firstOrNull {
                                    it.name.equals(lastWatchedChName, ignoreCase = true)
                                }
                            }
                            if (lastWatchedChObj != null) {
                                val lastChInter = remember { MutableInteractionSource() }
                                val lastChFoc by lastChInter.collectIsFocusedAsState()
                                val lastChPress by lastChInter.collectIsPressedAsState()
                                val lastChActive = lastChFoc || lastChPress

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .widthIn(max = 135.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (lastChActive) AccentRed else Color(0xFF065F46))
                                        .border(
                                            width = if (lastChActive) 1.5.dp else 1.dp,
                                            color = if (lastChActive) Color.White else Color(0xFF10B981),
                                            shape = RoundedCornerShape(6.dp)
                                        )
                                        .clickable(interactionSource = lastChInter, indication = null) {
                                            val ranked = AppCacheManager.rankHealthyStreams(lastWatchedChObj.name, lastWatchedChObj.allStreamUrls())
                                            val primary = ranked.firstOrNull() ?: lastWatchedChObj.streamUrl
                                            onPlayLiveStream(lastWatchedChObj.name, primary, lastWatchedChObj.logoUrl, ranked.drop(1))
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "📺 ${lastWatchedChObj.name}",
                                        color = Color.White,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                            }

                            // Manual Refresh New Movies & Football Button (Cập nhật phim mới thủ công)
                            val refreshMoviesInter = remember { MutableInteractionSource() }
                            val refreshMoviesFoc by refreshMoviesInter.collectIsFocusedAsState()
                            val refreshMoviesPress by refreshMoviesInter.collectIsPressedAsState()
                            val refreshMoviesActive = refreshMoviesFoc || refreshMoviesPress
                            val isRefreshingNow = isLoading || isSilentSyncing

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        when {
                                            refreshMoviesActive -> AccentRed
                                            isRefreshingNow -> Color(0xFF065F46)
                                            else -> Color(0xFF1E293B)
                                        }
                                    )
                                    .border(
                                        width = if (refreshMoviesActive) 1.5.dp else 1.dp,
                                        color = if (refreshMoviesActive) Color.White else Color(0xFF00E676),
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = refreshMoviesInter, indication = null) {
                                        lastAutoSyncMillis = System.currentTimeMillis()
                                        reloadAllMovies(silent = true, forceRefreshSports = true, showSuccessToast = true)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (isRefreshingNow) "⏳ ĐANG TẢI..." else "🔄 LÀM MỚI",
                                    color = if (refreshMoviesActive) Color.White else Color(0xFF00E676),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // Source Settings Button
                            val sourceInter = remember { MutableInteractionSource() }
                            val sourceFoc by sourceInter.collectIsFocusedAsState()
                            val sourcePress by sourceInter.collectIsPressedAsState()
                            val sourceActive = sourceFoc || sourcePress

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (sourceActive) AccentRed else CardBg)
                                    .border(
                                        width = if (sourceActive) 1.5.dp else 0.dp,
                                        color = Color.White,
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = sourceInter, indication = null) {
                                        showSourceSettingsDialog = true
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Cài đặt nguồn",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "NGUỒN PHIM",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // Sports Source Settings Button
                            val sportsSourceInter = remember { MutableInteractionSource() }
                            val sportsSourceFoc by sportsSourceInter.collectIsFocusedAsState()
                            val sportsSourcePress by sportsSourceInter.collectIsPressedAsState()
                            val sportsSourceActive = sportsSourceFoc || sportsSourcePress

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (sportsSourceActive) AccentRed else CardBg)
                                    .border(
                                        width = if (sportsSourceActive) 1.5.dp else 0.dp,
                                        color = Color.White,
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = sportsSourceInter, indication = null) {
                                        showSportsSourceDialog = true
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = "Thêm nguồn bóng đá",
                                    tint = Color(0xFF00E676),
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "BÓNG ĐÁ",
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // 📲 Nút Hướng Dẫn Truyền Từ Điện Thoại
                            val phoneCastInter = remember { MutableInteractionSource() }
                            val phoneCastFoc by phoneCastInter.collectIsFocusedAsState()
                            val phoneCastPress by phoneCastInter.collectIsPressedAsState()
                            val phoneCastActive = phoneCastFoc || phoneCastPress

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (phoneCastActive) AccentRed else Color(0xFF0F172A))
                                    .border(
                                        width = if (phoneCastActive) 1.5.dp else 1.dp,
                                        color = if (phoneCastActive) Color.White else Color(0xFF00E5FF),
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = phoneCastInter, indication = null) {
                                        showPhoneCastHelpDialog = true
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "📲 TRUYỀN ĐT",
                                    color = if (phoneCastActive) Color.White else Color(0xFF00E5FF),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // 📅 EPG 2D Matrix Guide Button
                            val epgBtnInter = remember { MutableInteractionSource() }
                            val epgBtnFoc by epgBtnInter.collectIsFocusedAsState()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (epgBtnFoc) AccentRed else Color(0xFF0F172A))
                                    .border(1.dp, if (epgBtnFoc) Color.White else Color(0xFF38BDF8), RoundedCornerShape(6.dp))
                                    .clickable(interactionSource = epgBtnInter, indication = null) { onOpenEpgGrid() }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "📅 EPG 2D",
                                    color = if (epgBtnFoc) Color.White else Color(0xFF38BDF8),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // 📺 Hardware-Gated Multiview Button (2-4 màn hình)
                            val mvBtnInter = remember { MutableInteractionSource() }
                            val mvBtnFoc by mvBtnInter.collectIsFocusedAsState()
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (mvBtnFoc) AccentRed else Color(0xFF0F172A))
                                    .border(1.dp, if (mvBtnFoc) Color.White else Color(0xFFA855F7), RoundedCornerShape(6.dp))
                                    .clickable(interactionSource = mvBtnInter, indication = null) { onOpenMultiview() }
                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = "📺 MULTIVIEW",
                                    color = if (mvBtnFoc) Color.White else Color(0xFFC084FC),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            // 📦 Chế độ Siêu TV Box (DuyBox Ultra) dành cho Điện thoại / Tablet cắm HDMI (Z Flip5 / Z Fold / Pad)
                            val isPhysicalTv = remember(context) { com.duytv.app.util.HardwareOptimizer.isPhysicalTvHardware(context) }
                            if (!isPhysicalTv) {
                                Spacer(modifier = Modifier.width(6.dp))
                                var superBoxOn by remember(context) {
                                    mutableStateOf(com.duytv.app.util.SuperTvBoxEngine.isManualSuperTvBoxEnabled(context))
                                }
                                val boxInter = remember { MutableInteractionSource() }
                                val boxFoc by boxInter.collectIsFocusedAsState()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(
                                            when {
                                                boxFoc -> AccentRed
                                                superBoxOn -> Color(0xFF065F46)
                                                else -> Color(0xFF0F172A)
                                            }
                                        )
                                        .border(1.dp, if (boxFoc) Color.White else if (superBoxOn) Color(0xFF00E676) else Color(0xFFF59E0B), RoundedCornerShape(6.dp))
                                        .clickable(interactionSource = boxInter, indication = null) {
                                            val next = !superBoxOn
                                            superBoxOn = next
                                            com.duytv.app.util.SuperTvBoxEngine.setManualSuperTvBoxEnabled(context, next)
                                            if (next) {
                                                val pushed = com.duytv.app.util.SuperTvBoxEngine.launchFullscreenOnExternalDisplay(context)
                                                val health = com.duytv.app.util.SuperTvBoxEngine.readHardwareHealth(context)
                                                Toast.makeText(
                                                    context,
                                                    if (pushed) "📦 Siêu TV Box HDMI 16:9 BẬT • ${health.formatSummary()}"
                                                    else "📦 Siêu TV Box BẬT (LAN :8888 sẵn sàng) • ${health.formatSummary()}",
                                                    Toast.LENGTH_LONG
                                                ).show()
                                            } else {
                                                Toast.makeText(context, "📱 Đã chuyển về chế độ Di Động bình thường", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = if (superBoxOn) "📦 TV BOX: BẬT" else "📦 TV BOX",
                                        color = if (boxFoc || superBoxOn) Color.White else Color(0xFFFBBF24),
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            // 🚀 In-App OTA Self-Update Button (Cập nhật trực tiếp ngay trên App)
                            val updateInter = remember { MutableInteractionSource() }
                            val updateFoc by updateInter.collectIsFocusedAsState()
                            val updatePress by updateInter.collectIsPressedAsState()
                            val updateActive = updateFoc || updatePress
                            val updateInfoSnap = remoteUpdateInfo
                            val hasNewUpdate = updateInfoSnap != null && updateInfoSnap.versionCode > currentVersionCode

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        when {
                                            updateActive -> AccentRed
                                            hasNewUpdate -> Color(0xFF00C853)
                                            else -> Color(0xFF1E293B)
                                        }
                                    )
                                    .border(
                                        width = 1.dp,
                                        color = if (updateActive) Color.White else if (hasNewUpdate) Color(0xFF00E676) else Color(0xFF38BDF8),
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = updateInter, indication = null) {
                                        checkAndPromptGitHubUpdate(isManual = true)
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = if (updateInfoSnap != null && updateInfoSnap.versionCode > currentVersionCode) {
                                        "🚀 BẢN MỚI v${updateInfoSnap.versionName}"
                                    } else {
                                        "🔄 v$currentVersionName"
                                    },
                                    color = if (hasNewUpdate && !updateActive) Color.Black else Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Black
                                )
                            }
                        }

                        val isTv = remember(context) { com.duytv.app.util.HardwareOptimizer.isTvDevice(context) }
                        if (isTv && screenWidthDp >= 960) {
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = currentTime,
                                color = TextWhite,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                // 1C. KHUNG LUXURY CINEMA GLASS THEO MÙA & KHUNG GIỜ NGÀY/ĐÊM (Đồng hồ mảnh · Âm lịch Can Chi · Đếm ngược Lễ/Tết · Thời tiết · Danh ngôn)
                if (selectedCategory.id == "all" && !isSeniorModeActive) {
                    item(key = "luxury_seasonal_cinema_hero") {
                        LuxurySeasonalCinemaHeroPanel(
                            seasonalMode = seasonalMode,
                            accentColor = Color(seasonalTheme.accentHex),
                            isCompactMobile = isMobileBottomShell || screenWidthDp < 720,
                            onCycleSeason = {
                                val modes = SeasonalThemeHelper.SeasonMode.values()
                                val next = modes[(seasonalMode.ordinal + 1) % modes.size]
                                seasonalMode = next
                                SeasonalThemeHelper.saveMode(context, next)
                                Toast.makeText(context, "Giao diện mùa & giờ ngày: ${next.label}", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                }

                // 2. Category Selector Bar (D-pad navigable tabs)
                item {
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 4.dp)
                    ) {
                        items(NAV_CATEGORIES) { cat ->
                            val isSelected = (selectedCategory.id == cat.id)
                            val catInter = remember { MutableInteractionSource() }
                            val isCatFoc by catInter.collectIsFocusedAsState()
                            val isCatPress by catInter.collectIsPressedAsState()
                            val isCatActive = isCatFoc || isCatPress

                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(
                                        if (isCatActive) AccentRed
                                        else if (isSelected) Color(0xFF252B3B)
                                        else CardBg
                                    )
                                    .border(
                                        width = if (isCatActive) 2.dp else if (isSelected) 1.dp else 0.dp,
                                        color = if (isCatActive) Color.White else if (isSelected) AccentRed else Color.Transparent,
                                        shape = RoundedCornerShape(20.dp)
                                    )
                                    .clickable(interactionSource = catInter, indication = null) {
                                        switchCategory(cat)
                                    }
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                Text(
                                    text = cat.title,
                                    color = if (isCatActive || isSelected) TextWhite else TextDim,
                                    fontSize = 13.sp,
                                    fontWeight = if (isSelected || isCatFoc) FontWeight.Bold else FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                // 3. MAIN CONTENT: "TẤT CẢ" view vs SPECIFIC CATEGORY view
                if (selectedCategory.id == "all") {
                    // Spotlight Hero Banner
                    if (latestMovies.isNotEmpty()) {
                        item {
                            TvBanner(
                                featuredMovie = latestMovies.firstOrNull(),
                                onPlayClick = { movie -> onMovieSelected(movie.slug) }
                            )
                        }
                    }

                    // Watch History / Continue Watching Row (if any)
                    if (watchHistory.isNotEmpty()) {
                        item {
                            Column {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "⏱️ TIẾP TỤC XEM (TỰ NHỚ TẬP & PHÚT ĐANG COI)",
                                        color = TextWhite,
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                                    )
                                    val clearHistInter = remember { MutableInteractionSource() }
                                    val clearHistFoc by clearHistInter.collectIsFocusedAsState()
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (clearHistFoc) AccentRed else Color(0x33FFFFFF))
                                            .clickable(interactionSource = clearHistInter, indication = null) {
                                                WatchHistoryManager.clearAllHistory(context)
                                                watchHistory = emptyList()
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "🗑️ Xóa lịch sử",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    items(watchHistory, key = { it.slug + it.episodeName }) { item ->
                                        val itemInter = remember { MutableInteractionSource() }
                                        val isFoc by itemInter.collectIsFocusedAsState()
                                        val totalSec = (item.positionMs / 1000L).coerceAtLeast(0L)
                                        val minStr = String.format(Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
                                        val progressFraction = if (item.durationMs > 0L) {
                                            (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0.06f, 1f)
                                        } else 0.15f

                                        Box(
                                            modifier = Modifier
                                                .width(225.dp)
                                                .height(136.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(CardBg)
                                                .border(
                                                    width = if (isFoc) 2.5.dp else 0.dp,
                                                    color = if (isFoc) AccentRed else Color.Transparent,
                                                    shape = RoundedCornerShape(8.dp)
                                                )
                                                .clickable(interactionSource = itemInter, indication = null) {
                                                    onResumePlayback(item)
                                                }
                                        ) {
                                            val historyImgRequest = remember(item.posterUrl, context) {
                                                coil.request.ImageRequest.Builder(context)
                                                    .data(item.posterUrl)
                                                    .size(300, 450)
                                                    .bitmapConfig(android.graphics.Bitmap.Config.RGB_565)
                                                    .allowHardware(false)
                                                    .crossfade(false)
                                                    .build()
                                            }
                                            AsyncImage(
                                                model = historyImgRequest,
                                                contentDescription = item.movieTitle,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(Color(0xA60A0E17))
                                            )

                                            // Nút ✕ xóa nhanh khỏi danh sách đang xem
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.TopEnd)
                                                    .padding(6.dp)
                                                    .clip(CircleShape)
                                                    .background(Color(0xCC1F2430))
                                                    .clickable {
                                                        WatchHistoryManager.removeHistoryItem(context, item.slug)
                                                        watchHistory = WatchHistoryManager.getHistory(context)
                                                    }
                                                    .padding(horizontal = 7.dp, vertical = 3.dp)
                                            ) {
                                                Text(
                                                    text = "✕",
                                                    color = Color(0xFFA0AAB8),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                            }

                                            Column(
                                                modifier = Modifier
                                                    .align(Alignment.BottomStart)
                                                    .fillMaxWidth()
                                            ) {
                                                val matchedLatest = (latestMovies + seriesMovies + animeMovies)
                                                    .firstOrNull { it.slug == item.slug }
                                                val hasNewEp = WatchHistoryManager.hasNewerEpisode(
                                                    item.episodeName,
                                                    matchedLatest?.qualityTag
                                                )
                                                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                                                    if (hasNewEp) {
                                                        Box(
                                                            modifier = Modifier
                                                                .padding(bottom = 4.dp)
                                                                .clip(RoundedCornerShape(4.dp))
                                                                .background(AccentRed)
                                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                                        ) {
                                                            Text(
                                                                text = "🔥 CÓ TẬP MỚI (${matchedLatest?.qualityTag})",
                                                                color = Color.White,
                                                                fontSize = 9.sp,
                                                                fontWeight = FontWeight.Black
                                                            )
                                                        }
                                                    }
                                                    Text(
                                                        text = item.movieTitle,
                                                        color = TextWhite,
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Spacer(modifier = Modifier.height(2.dp))
                                                    val epLabel = if (item.episodeName.startsWith("Tập", ignoreCase = true) || item.episodeName.startsWith("Full", ignoreCase = true)) {
                                                        item.episodeName
                                                    } else {
                                                        "Tập ${item.episodeName}"
                                                    }
                                                    Text(
                                                        text = "▶ $epLabel • $minStr",
                                                        color = Color(0xFF00E676),
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.Bold
                                                    )
                                                }
                                                // Thanh tiến độ màu đỏ chuẩn Netflix dưới đáy thẻ
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(4.dp)
                                                        .background(Color(0x55FFFFFF))
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxWidth(progressFraction)
                                                            .fillMaxHeight()
                                                            .background(AccentRed)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // ❤️ TỦ PHIM YÊU THÍCH ĐÃ LƯU
                    if (favoriteMoviesList.isNotEmpty()) {
                        item {
                            MovieSwimlaneWithMore(
                                title = "❤️ TỦ PHIM YÊU THÍCH ĐÃ LƯU (${favoriteMoviesList.size})",
                                movies = favoriteMoviesList,
                                onMovieClick = onMovieSelected,
                                onSeeAllClick = {
                                    val favCat = NAV_CATEGORIES.firstOrNull { it.id == "fav-movies" }
                                    if (favCat != null) {
                                        switchCategory(favCat)
                                    } else if (favoriteMoviesList.isNotEmpty()) {
                                        onMovieSelected(favoriteMoviesList.first().slug)
                                    }
                                }
                            )
                        }
                    }

                    // Swimlane Live: ⚽ BÓNG ĐÁ TRỰC TIẾP & TRUYỀN HÌNH HD HÀNG NGANG
                    val sportsSnapshot = tvSportsData
                    if (sportsSnapshot != null && (sportsSnapshot.matches.isNotEmpty() || sportsSnapshot.channels.isNotEmpty())) {
                        val activeHomeMatches = sportsSnapshot.matches.filter {
                            MatchStateHelper.calculateMatchState(it.kickoffTime, currentHeartbeatMillis).status != MatchStatus.FINISHED
                        }
                        item {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f).padding(end = 8.dp)
                                    ) {
                                        Text(
                                            text = "📺 TRUYỀN HÌNH TRỰC TIẾP & BÓNG ĐÁ HD",
                                            color = TextWhite,
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Box(
                                            modifier = Modifier
                                                .background(Color(0xFFFF1744), RoundedCornerShape(4.dp))
                                                .padding(horizontal = 6.dp, vertical = 2.dp)
                                        ) {
                                            Text("LIVE", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Black)
                                        }
                                    }

                                    val seeAllInter = remember { MutableInteractionSource() }
                                    val seeAllFoc by seeAllInter.collectIsFocusedAsState()
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (seeAllFoc) AccentRed else Color.Transparent)
                                            .clickable(interactionSource = seeAllInter, indication = null) {
                                                switchCategory(NAV_CATEGORIES.first { it.id == "tv-live" })
                                            }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "Xem tất cả (${activeHomeMatches.size} trận • ${sportsSnapshot.channels.size} kênh) >",
                                            color = if (seeAllFoc) Color.White else AccentRed,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                // Thanh Dock Kênh Truyền Hình Hàng Ngang (Phong cách Glass Dock)
                                if (sportsSnapshot.channels.isNotEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(22.dp))
                                            .background(Color(0x2B0F172A))
                                            .border(1.dp, Color(0x42FFFFFF), RoundedCornerShape(22.dp))
                                            .padding(horizontal = 16.dp, vertical = 14.dp)
                                    ) {
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                                            contentPadding = PaddingValues(horizontal = 4.dp)
                                        ) {
                                            itemsIndexed(sportsSnapshot.channels, key = { idx, ch -> "home_ch_${idx}_${ch.id}" }) { _, channel ->
                                                TvChannelCard(
                                                    channel = channel,
                                                    epgMinuteBucket = epgMinuteBucket,
                                                    epgRevision = epgRevision,
                                                    onClick = {
                                                        val ranked = AppCacheManager.rankHealthyStreams(channel.name, channel.allStreamUrls())
                                                        onPlayLiveStream(channel.name, ranked.firstOrNull() ?: channel.streamUrl, channel.logoUrl, ranked.drop(1))
                                                    },
                                                    onLongClick = {
                                                        val nowFav = AppCacheManager.toggleFavoriteChannel(context, channel.name)
                                                        favChannelsVersion++
                                                        Toast.makeText(
                                                            context,
                                                            if (nowFav) "⭐ Đã ghim '${channel.name}' vào Yêu thích" else "Đã bỏ ghim '${channel.name}'",
                                                            Toast.LENGTH_SHORT
                                                        ).show()
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }

                                // Hàng ngang Trận Cầu Đang Diễn Ra / Sắp Đá (Bỏ các trận đã kết thúc)
                                if (activeHomeMatches.isNotEmpty()) {
                                    Spacer(modifier = Modifier.height(12.dp))
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        contentPadding = PaddingValues(vertical = 4.dp)
                                    ) {
                                        items(activeHomeMatches, key = { it.id }) { match ->
                                            FootballMatchCard(
                                                match = match,
                                                nowMillis = currentHeartbeatMillis,
                                                onSelectStream = { streamItem ->
                                                    if (match.streams.size > 1) {
                                                        selectedMatchForStreams = match
                                                    } else {
                                                        onPlayLiveStream(
                                                            "${match.homeTeam} vs ${match.awayTeam}",
                                                            streamItem.streamUrl,
                                                            match.logo,
                                                            emptyList()
                                                        )
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Swimlane 1 (ĐƯA LÊN ĐẦU TIÊN): Phim Mới Cập Nhật Hàng Ngày (KKPhim + NguonC + CoBePhim)
                    if (latestMovies.isNotEmpty()) {
                        item {
                            MovieSwimlaneWithMore(
                                title = "🔥 PHIM MỚI CẬP NHẬT HÔM NAY",
                                movies = latestMovies,
                                onMovieClick = onMovieSelected,
                                onSeeAllClick = {
                                    switchCategory(NAV_CATEGORIES.first { it.id == "phim-le" })
                                }
                            )
                        }
                    }

                    // Swimlane 2: Phim Chiếu Rạp Bom Tấn
                    if (cinemaMovies.isNotEmpty()) {
                        item {
                            MovieSwimlaneWithMore(
                                title = "🎟️ PHIM CHIẾU RẠP MỚI NHẤT",
                                movies = cinemaMovies,
                                onMovieClick = onMovieSelected,
                                onSeeAllClick = {
                                    switchCategory(NAV_CATEGORIES.first { it.id == "phim-chieu-rap" })
                                }
                            )
                        }
                    }

                    // Swimlane 3: Kho Phim 4K Cinema (Torrent & Remux)
                    if (torrentMovies.isNotEmpty()) {
                        item {
                            MovieSwimlaneWithMore(
                                title = "💎 KHO PHIM 4K CINEMA (TORRENT & REMUX)",
                                movies = torrentMovies,
                                onMovieClick = onMovieSelected,
                                onSeeAllClick = {
                                    switchCategory(NAV_CATEGORIES.first { it.id == "torrent-4k" })
                                }
                            )
                        }
                    }

                    // Swimlane 4: Phim Lẻ Đặc Sắc
                    if (singleMovies.isNotEmpty()) {
                        item {
                            MovieSwimlaneWithMore(
                                title = "🎬 PHIM LẺ ĐẶC SẮC",
                                movies = singleMovies,
                                onMovieClick = onMovieSelected,
                                onSeeAllClick = {
                                    switchCategory(NAV_CATEGORIES.first { it.id == "phim-le" })
                                }
                            )
                        }
                    }

                    // Swimlane 5: Phim Bộ Chọn Lọc
                    if (seriesMovies.isNotEmpty()) {
                        item {
                            MovieSwimlaneWithMore(
                                title = "📺 PHIM BỘ CHỌN LỌC",
                                movies = seriesMovies,
                                onMovieClick = onMovieSelected,
                                onSeeAllClick = {
                                    switchCategory(NAV_CATEGORIES.first { it.id == "phim-bo" })
                                }
                            )
                        }
                    }

                    // Swimlane 6: Phim Bộ Thuyết Minh
                    if (animeMovies.isNotEmpty()) {
                        item {
                            MovieSwimlaneWithMore(
                                title = "📺 PHIM BỘ THUYẾT MINH",
                                movies = animeMovies,
                                onMovieClick = onMovieSelected,
                                onSeeAllClick = {
                                    switchCategory(NAV_CATEGORIES.first { it.id == "phim-thuyet-minh" })
                                }
                            )
                        }
                    }

                } else if (selectedCategory.id == "fav-movies") {
                    favoriteMoviesList = AppCacheManager.favoriteMovies
                    categoryPage = 1
                    categoryMovies = favoriteMoviesList
                } else if (selectedCategory.id == "tv-live") {
                    val sports = tvSportsData ?: TvSportsData()

                    // 1. Tiêu đề mục & Bộ lọc nhánh (TẤT CẢ / ĐANG LIVE / SẮP ĐÁ / KÊNH TV)
                    item {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                    Text(
                                        text = "⚽ TRỰC TIẾP BÓNG ĐÁ & KÊNH TRUYỀN HÌNH HD",
                                        color = TextWhite,
                                        fontSize = if (screenWidthDp < 600) 16.sp else 20.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "Gộp kênh trùng & tự nhảy link dự phòng • Đã lọc trận kết thúc • ${sports.channels.size} kênh truyền hình",
                                        color = TextDim,
                                        fontSize = 12.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                val addSportsInter = remember { MutableInteractionSource() }
                                val addSportsFoc by addSportsInter.collectIsFocusedAsState()
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (addSportsFoc) AccentRed else Color(0xFF1E293B))
                                        .border(
                                            width = if (addSportsFoc) 2.dp else 1.dp,
                                            color = if (addSportsFoc) Color.White else Color(0xFF00E676),
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .clickable(interactionSource = addSportsInter, indication = null) {
                                            showSportsSourceDialog = true
                                        }
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        tint = if (addSportsFoc) Color.White else Color(0xFF00E676),
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "THÊM NGUỒN BÓNG ĐÁ / TV",
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            val favChannels = favChannelsMemo
                            val vtvCount = channelGroupsMemo[0].size
                            val thvlCount = channelGroupsMemo[1].size
                            val htvCount = channelGroupsMemo[2].size
                            val sctvCount = channelGroupsMemo[3].size
                            val vtvcabCount = channelGroupsMemo[4].size
                            val quocteCount = channelGroupsMemo[5].size
                            val tinhCount = channelGroupsMemo[6].size
                            val filters = listOf(
                                "all" to "TẤT CẢ",
                                "fav" to "⭐ YÊU THÍCH (${favChannels.size})",
                                "vtv" to "🔴 VTV QUỐC GIA ($vtvCount)",
                                "thvl" to "⭐ THVL VĨNH LONG ($thvlCount)",
                                "htv" to "📺 HTV TP.HCM ($htvCount)",
                                "sctv" to "🎬 SCTV ($sctvCount)",
                                "vtvcab" to "🎬 VTVCAB & ON ($vtvcabCount)",
                                "quocte" to "🌍 QUỐC TẾ VIP ($quocteCount)",
                                "tinh" to "🏛️ ĐÀI TỈNH THÀNH ($tinhCount)",
                                "live" to "🔴 ĐANG LIVE",
                                "upcoming" to "⏳ SẮP ĐÁ"
                            )
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(filters, key = { it.first }) { (key, label) ->
                                    val isFiltSel = (tvSubFilter == key)
                                    val fInter = remember { MutableInteractionSource() }
                                    val fFoc by fInter.collectIsFocusedAsState()

                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(
                                                if (fFoc) AccentRed
                                                else if (isFiltSel) Color(0xFF2B354F)
                                                else CardBg
                                            )
                                            .border(
                                                width = if (fFoc) 1.5.dp else if (isFiltSel) 1.dp else 0.dp,
                                                color = if (fFoc) Color.White else if (isFiltSel) AccentRed else Color.Transparent,
                                                shape = RoundedCornerShape(16.dp)
                                            )
                                            .clickable(interactionSource = fInter, indication = null) {
                                                tvSubFilter = key
                                            }
                                            .padding(horizontal = 14.dp, vertical = 7.dp)
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (fFoc || isFiltSel) Color.White else TextDim,
                                            fontSize = 11.sp,
                                            fontWeight = if (isFiltSel || fFoc) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Danh sách trận đấu: Tự động loại bỏ các trận ĐÃ KẾT THÚC (FINISHED)
                    val allMatchesSorted = sports.matches
                        .filter { MatchStateHelper.calculateMatchState(it.kickoffTime, currentHeartbeatMillis).status != MatchStatus.FINISHED }
                        .sortedBy { m ->
                            val st = MatchStateHelper.calculateMatchState(m.kickoffTime, currentHeartbeatMillis)
                            when (st.status) {
                                MatchStatus.LIVE -> 0
                                MatchStatus.UPCOMING -> 1
                                MatchStatus.FINISHED -> 2
                            }
                        }
                    val filteredMatches = when (tvSubFilter) {
                        "live" -> allMatchesSorted.filter { MatchStateHelper.calculateMatchState(it.kickoffTime, currentHeartbeatMillis).status == MatchStatus.LIVE }
                        "upcoming" -> allMatchesSorted.filter { MatchStateHelper.calculateMatchState(it.kickoffTime, currentHeartbeatMillis).status == MatchStatus.UPCOMING }
                        "tv", "fav", "thvl", "vtv", "htv", "sctv", "vtvcab", "quocte", "tinh" -> emptyList()
                        else -> allMatchesSorted
                    }

                    val showChannels = (tvSubFilter == "all" || tvSubFilter == "fav" || tvSubFilter == "tv" || tvSubFilter == "thvl" || tvSubFilter == "vtv" || tvSubFilter == "htv" || tvSubFilter == "sctv" || tvSubFilter == "vtvcab" || tvSubFilter == "quocte" || tvSubFilter == "tinh")
                    val favChannelList = favChannelsMemo
                    val vtvChannels = channelGroupsMemo[0]
                    val thvlChannels = channelGroupsMemo[1]
                    val htvChannels = channelGroupsMemo[2]
                    val sctvChannels = channelGroupsMemo[3]
                    val vtvcabChannels = channelGroupsMemo[4]
                    val quocteChannels = channelGroupsMemo[5]
                    val tinhChannels = channelGroupsMemo[6]

                    if (filteredMatches.isNotEmpty()) {
                        item {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "🔥 DANH SÁCH TRẬN CẦU ĐANG & SẮP DIỄN RA (${filteredMatches.size} TRẬN)",
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(top = 4.dp, bottom = 10.dp)
                                )
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    contentPadding = PaddingValues(vertical = 4.dp)
                                ) {
                                    items(filteredMatches, key = { it.id }) { match ->
                                        FootballMatchCard(
                                            match = match,
                                            nowMillis = currentHeartbeatMillis,
                                            onSelectStream = { streamItem ->
                                                if (match.streams.size > 1) {
                                                    selectedMatchForStreams = match
                                                } else {
                                                    onPlayLiveStream("${match.homeTeam} vs ${match.awayTeam}", streamItem.streamUrl, match.logo, emptyList())
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (showChannels && sports.channels.isNotEmpty()) {
                        val channelGroupsToDisplay = when (tvSubFilter) {
                            "fav" -> listOf("⭐ KÊNH TRUYỀN HÌNH YÊU THÍCH ĐÃ GHIM" to favChannelList)
                            "vtv" -> listOf("🔴 ĐÀI TRUYỀN HÌNH QUỐC GIA (VTV)" to vtvChannels)
                            "thvl" -> listOf("⭐ ĐÀI TRUYỀN HÌNH VĨNH LONG (THVL1 - THVL5)" to thvlChannels)
                            "htv" -> listOf("📺 ĐÀI TRUYỀN HÌNH TP. HỒ CHÍ MINH (HTV & HTVC)" to htvChannels)
                            "sctv" -> listOf("🎬 TRUYỀN HÌNH CÁP SCTV (${sctvChannels.size} KÊNH HD)" to sctvChannels)
                            "vtvcab" -> listOf("🎬 TRUYỀN HÌNH VTVCAB & ON SPORTS (${vtvcabChannels.size} KÊNH)" to vtvcabChannels)
                            "quocte" -> listOf("🌍 KÊNH QUỐC TẾ VIP (${quocteChannels.size} KÊNH)" to quocteChannels)
                            "tinh" -> listOf("🏛️ ĐÀI TRUYỀN HÌNH TỈNH THÀNH & TỔNG HỢP" to tinhChannels)
                            else -> listOf(
                                "⭐ KÊNH YÊU THÍCH ĐÃ GHIM (${favChannelList.size} KÊNH)" to favChannelList,
                                "🔴 ĐÀI TRUYỀN HÌNH QUỐC GIA (VTV1 - VTV9, ANTV, QPVN)" to vtvChannels,
                                "⭐ ĐÀI TRUYỀN HÌNH VĨNH LONG (THVL1 - THVL5)" to thvlChannels,
                                "📺 ĐÀI TRUYỀN HÌNH TP. HỒ CHÍ MINH (HTV & HTVC)" to htvChannels,
                                "🎬 TRUYỀN HÌNH CÁP SCTV (${sctvChannels.size} KÊNH HD)" to sctvChannels,
                                "🎬 TRUYỀN HÌNH VTVCAB & ON SPORTS (${vtvcabChannels.size} KÊNH)" to vtvcabChannels,
                                "🌍 KÊNH QUỐC TẾ VIP (${quocteChannels.size} KÊNH)" to quocteChannels,
                                "🏛️ ĐÀI TRUYỀN HÌNH TỈNH THÀNH & TỔNG HỢP (${tinhChannels.size} KÊNH)" to tinhChannels
                            )
                        }

                        for ((groupHeader, groupList) in channelGroupsToDisplay) {
                            if (groupList.isNotEmpty()) {
                                item(key = "row_$groupHeader") {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = groupHeader,
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(top = 6.dp, bottom = 8.dp)
                                        )
                                        // Thanh Dock Kênh Hàng Ngang (Phong cách Glass Dock như ảnh mẫu)
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(22.dp))
                                                .background(Color(0x2B0F172A))
                                                .border(1.dp, Color(0x42FFFFFF), RoundedCornerShape(22.dp))
                                                .padding(horizontal = 16.dp, vertical = 14.dp)
                                        ) {
                                            LazyRow(
                                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                                contentPadding = PaddingValues(horizontal = 4.dp)
                                            ) {
                                                itemsIndexed(groupList, key = { idx, ch -> "grp_${groupHeader.hashCode()}_${idx}_${ch.id}" }) { _, channel ->
                                                    TvChannelCard(
                                                        channel = channel,
                                                        epgMinuteBucket = epgMinuteBucket,
                                                        epgRevision = epgRevision,
                                                        onClick = {
                                                            val ranked = AppCacheManager.rankHealthyStreams(channel.name, channel.allStreamUrls())
                                                            onPlayLiveStream(channel.name, ranked.firstOrNull() ?: channel.streamUrl, channel.logoUrl, ranked.drop(1))
                                                        },
                                                        onLongClick = {
                                                            val nowFav = AppCacheManager.toggleFavoriteChannel(context, channel.name)
                                                            favChannelsVersion++
                                                            Toast.makeText(
                                                                context,
                                                                if (nowFav) "⭐ Đã ghim '${channel.name}' vào Yêu thích" else "Đã bỏ ghim '${channel.name}'",
                                                                Toast.LENGTH_SHORT
                                                            ).show()
                                                        }
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                } else {
                    // CATEGORY GRID VIEW WITH INFINITE SCROLL / PAGINATION
                    if (categoryMovies.isEmpty() && isCategoryLoadingMore) {
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(260.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = AccentRed)
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Text("Đang nạp danh mục ${selectedCategory.title}...", color = TextDim, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "DANH MỤC: ${selectedCategory.title}",
                                color = TextWhite,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "Đã nạp ${categoryMovies.size} phim (Trang $categoryPage)",
                                color = TextDim,
                                fontSize = 13.sp
                            )
                        }
                    }

                    // Chia số cột tự động theo thiết bị (6 cột TV, 5 cột Tablet ngang, 4 cột Fold mở/Tablet dọc, 3 cột Phone dọc)
                    val rows = categoryMovies.chunked(gridColumns)
                    val canPaginateCategory = selectedCategory.id != "fav-movies" && selectedCategory.id != "tv-live" && selectedCategory.id != "all"
                    itemsIndexed(rows, key = { idx, row -> "cat_row_${selectedCategory.id}_${idx}_${row.firstOrNull()?.slug ?: idx}" }) { index, rowMovies ->
                        // Auto-load next page when user scrolls near the end of loaded rows
                        if (canPaginateCategory && index >= rows.size - 2 && !isCategoryLoadingMore) {
                            LaunchedEffect(selectedCategory.id, index) {
                                loadMoreCategoryMovies()
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            for (movie in rowMovies) {
                                MovieCard(
                                    movie = movie,
                                    cardWidth = null,
                                    onClick = { onMovieSelected(movie.slug) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            // Fill remaining slots in last row
                            val remaining = gridColumns - rowMovies.size
                            if (remaining > 0) {
                                for (i in 0 until remaining) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }

                    // Bottom "Tải thêm phim" Card (ẩn ở danh sách local Phim Yêu Thích)
                    if (canPaginateCategory) {
                        item {
                            val loadMoreInter = remember { MutableInteractionSource() }
                            val isLoadMoreFoc by loadMoreInter.collectIsFocusedAsState()

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(56.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isLoadMoreFoc) AccentRed else CardBg)
                                    .border(
                                        width = if (isLoadMoreFoc) 2.dp else 0.dp,
                                        color = Color.White,
                                        shape = RoundedCornerShape(8.dp)
                                    )
                                    .clickable(interactionSource = loadMoreInter, indication = null) {
                                        loadMoreCategoryMovies()
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (isCategoryLoadingMore) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        CircularProgressIndicator(
                                            color = Color.White,
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Text("ĐANG TẢI THÊM PHIM MỚI...", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    }
                                } else {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "TẢI THÊM 24 PHIM TIẾP THEO (TRANG ${categoryPage + 1})",
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item {
                    Spacer(modifier = Modifier.height(20.dp))
                }
            }
        }
        }

        // Thanh điều hướng đáy cho Điện thoại cầm dọc (< 600dp) — tối ưu thao tác 1 tay
        if (isMobileBottomShell && !isSeniorModeActive) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Color(0xEE0B101D))
                    .border(1.dp, Color(0x22FFFFFF))
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                val navTabs = listOf(
                    Triple("Trang Chủ", "🏠", selectedCategory.id == "all") to { switchCategory(NAV_CATEGORIES.first()) },
                    Triple("TV & Bóng", "⚽", selectedCategory.id == "tv-live") to {
                        NAV_CATEGORIES.firstOrNull { it.id == "tv-live" }?.let { switchCategory(it) }
                    },
                    Triple("Giọng Nói", "🎙️", false) to { com.duytv.app.MainActivity.triggerInAppVoice() },
                    Triple("Tìm Kiếm", "🔍", false) to { onOpenSearch() },
                    Triple("TV Remote", "📡", showTvCompanionDialog) to { showTvCompanionDialog = true }
                )
                for ((meta, action) in navTabs) {
                    val (label, emoji, active) = meta
                    Column(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (active) AccentRed.copy(alpha = 0.25f) else Color.Transparent)
                            .clickable { action() }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(text = emoji, fontSize = 16.sp)
                        Text(
                            text = label,
                            color = if (active) Color.White else TextDim,
                            fontSize = 10.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (isSeniorModeActive) {
            BackHandler {
                isSeniorModeActive = false
                com.duytv.app.util.SeniorModeManager.setSeniorMode(context, false)
            }
            val seniorChannels = remember(tvSportsData) {
                com.duytv.app.util.SeniorModeManager.selectSeniorChannels(
                    (tvSportsData?.channels.orEmpty() + AppCacheManager.activeChannels)
                        .distinctBy { MovieRepository.normalizeChannelKey(it.name) },
                    limit = 6
                )
            }
            val seniorCols = if (screenWidthDp < 600) 2 else 3
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xF50B101D))
                    .padding(horizontal = if (screenWidthDp < 600) 14.dp else 24.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                val seniorHeaderButtons: @Composable () -> Unit = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = if (screenWidthDp < 600) Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()) else Modifier
                    ) {
                        val voiceInter = remember { MutableInteractionSource() }
                        val voiceFoc by voiceInter.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (voiceFoc) AccentRed else Color(0xFF059669))
                                .border(if (voiceFoc) 2.dp else 1.dp, Color.White, RoundedCornerShape(10.dp))
                                .clickable(interactionSource = voiceInter, indication = null) {
                                    com.duytv.app.MainActivity.triggerInAppVoice()
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text("🎙️ NÓI ĐỂ MỞ KÊNH", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black, maxLines = 1)
                        }
                        val exitInter = remember { MutableInteractionSource() }
                        val exitFoc by exitInter.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (exitFoc) AccentRed else Color(0xFF334155))
                                .border(if (exitFoc) 2.dp else 1.dp, Color.White, RoundedCornerShape(10.dp))
                                .clickable(interactionSource = exitInter, indication = null) {
                                    isSeniorModeActive = false
                                    com.duytv.app.util.SeniorModeManager.setSeniorMode(context, false)
                                }
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                        ) {
                            Text("Thoát chế độ đơn giản", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        }
                    }
                }
                if (screenWidthDp < 600) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("👴 CHẾ ĐỘ XEM NHANH GIA ĐÌNH", color = Color(0xFFFDE047), fontSize = 18.sp, fontWeight = FontWeight.Black)
                        seniorHeaderButtons()
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "👴 CHẾ ĐỘ XEM NHANH GIA ĐÌNH",
                            color = Color(0xFFFDE047),
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 12.dp)
                        )
                        seniorHeaderButtons()
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    for (row in seniorChannels.chunked(seniorCols)) {
                        Row(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            for (ch in row) {
                                val tileInter = remember { MutableInteractionSource() }
                                val tileFoc by tileInter.collectIsFocusedAsState()
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(if (tileFoc) AccentRed else Color(0xFF1E293B))
                                        .border(if (tileFoc) 3.dp else 1.dp, if (tileFoc) Color.White else Color(0xFF475569), RoundedCornerShape(16.dp))
                                        .clickable(interactionSource = tileInter, indication = null) {
                                            val ranked = AppCacheManager.rankHealthyStreams(ch.name, ch.allStreamUrls())
                                            onPlayLiveStream(ch.name, ranked.firstOrNull() ?: ch.streamUrl, ch.logoUrl, ranked.drop(1))
                                        }
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text("📺", fontSize = if (screenWidthDp < 600) 26.sp else 32.sp)
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = ch.name,
                                        color = Color.White,
                                        fontSize = if (screenWidthDp < 600) 16.sp else 20.sp,
                                        fontWeight = FontWeight.Black,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            repeat(seniorCols - row.size) { Spacer(modifier = Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }

        if (showSystemDiagDialog) {
            SystemDiagnosticsAndAssistantDialog(
                deviceIdentity = deviceIdentity,
                capabilityProfile = capabilityProfile,
                isDefaultAssistant = isDefaultVoiceAssistant,
                isSeniorMode = isSeniorModeActive,
                channels = (tvSportsData?.channels.orEmpty() + AppCacheManager.activeChannels)
                    .distinctBy { MovieRepository.normalizeChannelKey(it.name) },
                onRequestDefaultAssistant = {
                    try {
                        assistantRoleLauncher.launch(
                            com.duytv.app.service.AssistantRoleHelper.createSetDefaultAssistantIntent(context)
                        )
                    } catch (_: Exception) {
                        Toast.makeText(context, "Vào Cài đặt -> Ứng dụng mặc định -> Trợ lý kỹ thuật số -> Chọn DuyTV", Toast.LENGTH_LONG).show()
                    }
                },
                onToggleSeniorMode = { enabled ->
                    isSeniorModeActive = enabled
                    com.duytv.app.util.SeniorModeManager.setSeniorMode(context, enabled)
                },
                onOpenCompanion = {
                    showSystemDiagDialog = false
                    showTvCompanionDialog = true
                },
                onDismiss = { showSystemDiagDialog = false }
            )
        }

        if (showTvCompanionDialog) {
            TvCompanionRemoteDialog(
                onDismiss = { showTvCompanionDialog = false },
                onPlayHandoffLocally = { handoff ->
                    showTvCompanionDialog = false
                    com.duytv.app.MainActivity.openHandoffPlayer(
                        context = context,
                        slug = handoff.slug,
                        title = handoff.title,
                        episodeName = handoff.episode,
                        streamUrl = handoff.streamUrl,
                        posterUrl = handoff.posterUrl.ifBlank { null },
                        positionMs = if (handoff.isLive) 0L else handoff.positionMs
                    )
                }
            )
        }

        if (showSourceSettingsDialog) {
            SourceSettingsDialog(
                onDismiss = { showSourceSettingsDialog = false },
                onSaveSuccess = { reloadAllMovies() }
            )
        }

        if (showSportsSourceDialog) {
            SportsSourceSettingsDialog(
                onDismiss = { showSportsSourceDialog = false },
                onSaveSuccess = { reloadSportsOnly() }
            )
        }

        if (showPhoneCastHelpDialog) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            val friendlyName = remember(ctx) { com.duytv.app.util.HardwareOptimizer.getDeviceFriendlyName(ctx) }
            val localIp = remember { com.duytv.app.util.DlnaMediaRenderer.getLocalIpv4Address() }
            val webHubUrl = remember(localIp) { "http://$localIp:8888" }
            val qrMatrix = remember(webHubUrl) { com.duytv.app.util.QrCodeGenerator.encode(webHubUrl) }
            androidx.compose.ui.window.Dialog(
                onDismissRequest = { showPhoneCastHelpDialog = false },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 660.dp)
                        .fillMaxWidth(0.94f)
                        .background(Color(0xFF151D30), RoundedCornerShape(16.dp))
                        .border(1.5.dp, Color(0xFF00E5FF), RoundedCornerShape(16.dp))
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "📲 KẾT NỐI & TRUYỀN TỪ ĐIỆN THOẠI",
                            color = Color.White,
                            fontSize = if (screenWidthDp < 600) 15.sp else 18.sp,
                            fontWeight = FontWeight.Black,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            modifier = Modifier
                                .background(Color(0xFF065F46), RoundedCornerShape(8.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "● Đang phát sóng LAN/Wi-Fi: \"$friendlyName\"",
                                color = Color(0xFF34D399),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(14.dp))
                        val qrBlock: @Composable () -> Unit = {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = if (screenWidthDp >= 600) Modifier.padding(end = 16.dp) else Modifier.padding(bottom = 12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(136.dp)
                                        .background(Color.White, RoundedCornerShape(10.dp))
                                        .padding(10.dp)
                                ) {
                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        val n = qrMatrix.size
                                        val cell = size.width / n.toFloat()
                                        for (y in 0 until n) {
                                            for (x in 0 until n) {
                                                if (qrMatrix[x, y]) {
                                                    drawRect(
                                                        color = Color.Black,
                                                        topLeft = Offset(x * cell, y * cell),
                                                        size = Size(cell + 0.4f, cell + 0.4f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "📷 Quét QR mở ngay",
                                    color = Color(0xFF00E5FF),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                        val instructionsBlock: @Composable (Modifier) -> Unit = { mod ->
                            Column(modifier = mod) {
                                Text(
                                    text = "1. TRUYỀN QUA BỘ SƯU TẬP (SAMSUNG / ANDROID):",
                                    color = Color(0xFF00E5FF),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Mở ảnh/video trong Thư viện -> Bấm biểu tượng [Truyền / Smart View] -> Chọn \"$friendlyName\".",
                                    color = Color(0xFFE2E8F0),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "2. QUÉT QR HOẶC MỞ TRÌNH DUYỆT (IPHONE / ANDROID):",
                                    color = Color(0xFFFFD600),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Đưa Camera điện thoại quét Mã QR hoặc mở trình duyệt vào:\n$webHubUrl\n(Chọn ảnh/video từ máy là bay lên Tivi ngay!)",
                                    color = Color(0xFFE2E8F0),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp
                                )
                            }
                        }
                        if (screenWidthDp < 600) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF0B0F19), RoundedCornerShape(12.dp))
                                    .padding(14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                qrBlock()
                                instructionsBlock(Modifier.fillMaxWidth())
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(Color(0xFF0B0F19), RoundedCornerShape(12.dp))
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                qrBlock()
                                instructionsBlock(Modifier.weight(1f))
                            }
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                        val closeInter = remember { MutableInteractionSource() }
                        val closeFoc by closeInter.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (closeFoc) Color(0xFFE50914) else Color(0xFF334155))
                                .clickable(interactionSource = closeInter, indication = null) {
                                    showPhoneCastHelpDialog = false
                                }
                                .padding(horizontal = 28.dp, vertical = 10.dp)
                        ) {
                            Text("ĐÓNG", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
            }
        }

        if (showAppUpdateDialog) {
            AppUpdateDialog(
                currentVersionCode = currentVersionCode,
                currentVersionName = currentVersionName,
                initialUpdateInfo = remoteUpdateInfo,
                onUpdateInfoFetched = { remoteUpdateInfo = it },
                onDismiss = { showAppUpdateDialog = false }
            )
        }

        selectedMatchForStreams?.let { match ->
            Dialog(
                onDismissRequest = { selectedMatchForStreams = null },
                properties = DialogProperties(usePlatformDefaultWidth = false)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xCC000000)),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = CardBg),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.5.dp, AccentRed),
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .fillMaxWidth(0.94f)
                            .wrapContentHeight()
                            .padding(16.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp)
                        ) {
                            Text(
                                text = "CHỌN NGUỒN PHÁT / BÌNH LUẬN VIÊN",
                                color = Color.White,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "${match.homeTeam} vs ${match.awayTeam} • ${match.kickoffTime}",
                                color = AccentRed,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = match.tournament.ifBlank { "Trực tiếp bóng đá" },
                                color = TextDim,
                                fontSize = 11.sp
                            )
                            Spacer(modifier = Modifier.height(16.dp))

                            Column(
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 320.dp)
                                    .verticalScroll(rememberScrollState())
                            ) {
                                // Nút Phát Ngay Tự Động Chống Lag (Gộp tất cả link dự phòng)
                                val autoInter = remember { MutableInteractionSource() }
                                val autoFoc by autoInter.collectIsFocusedAsState()
                                val autoPress by autoInter.collectIsPressedAsState()
                                val autoActive = autoFoc || autoPress
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (autoActive) Color(0xFF00C853) else Color(0xFF064E3B))
                                        .border(
                                            width = if (autoActive) 2.dp else 1.dp,
                                            color = if (autoActive) Color.White else Color(0xFF00E676),
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                        .clickable(interactionSource = autoInter, indication = null) {
                                            selectedMatchForStreams = null
                                            val allUrls = match.streams.map { it.streamUrl }.distinct()
                                            val primary = allUrls.firstOrNull() ?: return@clickable
                                            onPlayLiveStream(
                                                "${match.homeTeam} vs ${match.awayTeam}",
                                                primary,
                                                match.logo,
                                                allUrls.drop(1)
                                            )
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(
                                            text = "⚡ PHÁT NGAY TỰ ĐỘNG CHỐNG LAG (${match.streams.size} SERVER DỰ PHÒNG)",
                                            color = if (autoActive) Color.Black else Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        Text(
                                            text = "Tự động đổi sang link dự phòng ngay khi link chết hoặc bị đứng hình",
                                            color = if (autoActive) Color.Black.copy(alpha = 0.8f) else Color(0xFFA7F3D0),
                                            fontSize = 11.sp
                                        )
                                    }
                                    Text(
                                        text = "XEM NGAY ▶",
                                        color = if (autoActive) Color.Black else Color(0xFF00E676),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Black
                                    )
                                }

                                match.streams.forEachIndexed { idx, stream ->
                                    val sInter = remember { MutableInteractionSource() }
                                    val sFoc by sInter.collectIsFocusedAsState()
                                    val sPress by sInter.collectIsPressedAsState()
                                    val sActive = sFoc || sPress

                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(if (sActive) AccentRed else Color(0xFF1E2533))
                                            .border(
                                                width = if (sActive) 1.5.dp else 1.dp,
                                                color = if (sActive) Color.White else Color(0x33FFFFFF),
                                                shape = RoundedCornerShape(8.dp)
                                            )
                                            .clickable(interactionSource = sInter, indication = null) {
                                                selectedMatchForStreams = null
                                                val otherStreams = match.streams.map { it.streamUrl }.filter { it != stream.streamUrl }.distinct()
                                                onPlayLiveStream(
                                                    "${match.homeTeam} vs ${match.awayTeam} (${stream.commentator})",
                                                    stream.streamUrl,
                                                    match.logo,
                                                    otherStreams
                                                )
                                            }
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "🎙️",
                                                fontSize = 16.sp
                                            )
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column {
                                                Text(
                                                    text = stream.commentator.ifBlank { "Bình Luận Tiếng Việt ${idx + 1}" },
                                                    color = Color.White,
                                                    fontSize = 13.sp,
                                                    fontWeight = FontWeight.Bold
                                                )
                                                Text(
                                                    text = "Server ${idx + 1} • FHD HLS",
                                                    color = if (sActive) Color.White.copy(alpha = 0.8f) else TextDim,
                                                    fontSize = 11.sp
                                                )
                                            }
                                        }
                                        Text(
                                            text = "PHÁT NGAY ▶",
                                            color = if (sActive) Color.White else AccentRed,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))
                            val closeInter = remember { MutableInteractionSource() }
                            val closeFoc by closeInter.collectIsFocusedAsState()
                            val closePress by closeInter.collectIsPressedAsState()
                            val closeActive = closeFoc || closePress
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (closeActive) Color.White else Color(0xFF2A3142))
                                    .clickable(interactionSource = closeInter, indication = null) {
                                        selectedMatchForStreams = null
                                    }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "ĐÓNG",
                                    color = if (closeFoc) Color.Black else Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AppUpdateDialog(
    currentVersionCode: Int,
    currentVersionName: String,
    initialUpdateInfo: AppVersionInfo?,
    onUpdateInfoFetched: (AppVersionInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isChecking by remember { mutableStateOf(initialUpdateInfo == null) }
    var updateInfo by remember { mutableStateOf(initialUpdateInfo) }
    var isDownloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableIntStateOf(0) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    val installFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(120L)
        try { installFocusRequester.requestFocus() } catch (_: Exception) {}
        isChecking = true
        val fetched = AppUpdateManager.checkForUpdate()
        if (fetched != null) {
            updateInfo = fetched
            onUpdateInfoFetched(fetched)
        }
        isChecking = false
    }

    val targetInfo = updateInfo ?: AppVersionInfo(
        versionCode = currentVersionCode,
        versionName = currentVersionName,
        releaseNotes = "Tự động cập nhật trực tiếp ngay trong App, Góc Bé An, Tự nhảy tập mới, Khóa Trẻ Em, Khuếch đại âm thanh 200%, Đảo nhanh 2 kênh TV..."
    )
    val hasNewerVersion = targetInfo.versionCode > currentVersionCode

    Dialog(
        onDismissRequest = { if (!isDownloading) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xD9000000))
                .focusProperties { canFocus = false }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    if (!isDownloading) onDismiss()
                },
            contentAlignment = Alignment.Center
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF141721)),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(2.dp, if (hasNewerVersion) Color(0xFF00E676) else AccentRed),
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth(0.92f)
                    .fillMaxHeight(0.88f)
                    .focusProperties { canFocus = false }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { /* Chặn click xuyên nền */ }
                    .padding(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // --- 1. TIÊU ĐỀ & PHIÊN BẢN (CỐ ĐỊNH Ở ĐẦU) ---
                    Text(
                        text = if (hasNewerVersion) "🚀 ĐÃ CÓ BẢN CẬP NHẬT MỚI: v${targetInfo.versionName}" else "🔄 CẬP NHẬT TRỰC TIẾP TRÊN APP (OTA)",
                        color = if (hasNewerVersion) Color(0xFF00E676) else Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "Phiên bản đang cài trên máy: v$currentVersionName (Build #$currentVersionCode)\nPhiên bản mới nhất trên máy chủ: v${targetInfo.versionName} (Build #${targetInfo.versionCode})",
                        color = Color(0xFFA0AAB8),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center
                    )

                    if (isChecking) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(color = Color(0xFF00E676), modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Đang kiểm tra máy chủ LAN & GitHub Cloud...", color = Color(0xFF00E676), fontSize = 11.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    // --- 2. THÂN THÔNG BÁO CUỘN CẢM ỨNG MƯỢT MÀ BẰNG TAY (WEIGHT 1F) ---
                    Box(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF0E121A))
                            .border(1.dp, Color(0xFF283042), RoundedCornerShape(10.dp))
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        Column {
                            if (targetInfo.releaseNotes.isNotBlank()) {
                                Text(
                                    text = "✨ TÍNH NĂNG MỚI TRONG BẢN CẬP NHẬT:",
                                    color = Color(0xFFFFD600),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = targetInfo.releaseNotes,
                                    color = Color(0xFFD0D7DE),
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp
                                )
                            }

                            if (isDownloading) {
                                Spacer(modifier = Modifier.height(14.dp))
                                Text(
                                    text = "⬇️ Đang tải gói cập nhật trực tiếp... $downloadProgress%",
                                    color = Color(0xFF00E676),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(10.dp)
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color(0xFF252B3B))
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth((downloadProgress / 100f).coerceIn(0.03f, 1f))
                                            .fillMaxHeight()
                                            .background(Color(0xFF00E676))
                                    )
                                }
                            }

                            val currentStatusMsg = statusMessage
                            if (!currentStatusMsg.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = currentStatusMsg,
                                    color = Color(0xFFFFD600),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // --- 3. BĂNG NÚT BẤM CỐ ĐỊNH Ở ĐÁY: 100% LUÔN HIỂN THỊ & 1-CHẠM TỨC THÌ ---
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        val installInter = remember { MutableInteractionSource() }
                        val isInstallFoc by installInter.collectIsFocusedAsState()
                        val isInstallPress by installInter.collectIsPressedAsState()
                        val isInstallActive = isInstallFoc || isInstallPress

                        Box(
                            modifier = Modifier
                                .weight(1.6f)
                                .height(48.dp)
                                .focusRequester(installFocusRequester)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isDownloading) Color(0xFF2D3748)
                                    else if (isInstallActive) AccentRed
                                    else Color(0xFF00C853)
                                )
                                .border(
                                    width = if (isInstallActive) 2.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable(
                                    interactionSource = installInter,
                                    indication = null,
                                    enabled = !isDownloading
                                ) {
                                    if (!hasNewerVersion) {
                                        onDismiss()
                                        return@clickable
                                    }
                                    isDownloading = true
                                    downloadProgress = 1
                                    statusMessage = "Đang tải từ máy chủ tốc độ cao..."
                                    scope.launch {
                                        try {
                                            AppUpdateManager.downloadAndInstallApk(
                                                context = context,
                                                versionInfo = targetInfo,
                                                onProgress = { pct -> downloadProgress = pct },
                                                onError = { err ->
                                                    statusMessage = err
                                                }
                                            )
                                        } finally {
                                            isDownloading = false
                                        }
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isDownloading) "⏳ ĐANG TẢI ($downloadProgress%)..."
                                else if (hasNewerVersion) "⬇️ CẬP NHẬT NGAY LÊN v${targetInfo.versionName}"
                                else "✅ ĐÃ Ở BẢN MỚI NHẤT",
                                color = if (!isDownloading && !isInstallActive) Color.Black else Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Black
                            )
                        }

                        val closeInter = remember { MutableInteractionSource() }
                        val isCloseFoc by closeInter.collectIsFocusedAsState()
                        val isClosePress by closeInter.collectIsPressedAsState()
                        val isCloseActive = isCloseFoc || isClosePress

                        Box(
                            modifier = Modifier
                                .weight(0.9f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isCloseActive) AccentRed else Color(0xFF252A38))
                                .border(
                                    width = if (isCloseActive) 2.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable(
                                    interactionSource = closeInter,
                                    indication = null,
                                    enabled = !isDownloading
                                ) {
                                    if (hasNewerVersion) {
                                        AppUpdateManager.setIgnoredVersion(context, targetInfo.versionCode)
                                    }
                                    onDismiss()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (hasNewerVersion) "ĐỂ SAU" else "ĐÓNG",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun MovieSwimlaneWithMore(
    title: String,
    movies: List<MovieItemDto>,
    onMovieClick: (String) -> Unit,
    onSeeAllClick: () -> Unit
) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                color = TextWhite,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(bottom = 12.dp, end = 8.dp)
            )

            val seeAllInter = remember { MutableInteractionSource() }
            val isSeeAllFoc by seeAllInter.collectIsFocusedAsState()

            Text(
                text = "XEM TẤT CẢ ➔",
                color = if (isSeeAllFoc) AccentRed else TextDim,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable(interactionSource = seeAllInter, indication = null, onClick = onSeeAllClick)
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            contentPadding = PaddingValues(end = 32.dp)
        ) {
            itemsIndexed(movies, key = { idx, m -> "swim_${idx}_${m.source}_${m.slug}" }) { _, movie ->
                MovieCard(
                    movie = movie,
                    onClick = { onMovieClick(movie.slug) }
                )
            }

            // "Xem tất cả & Tải thêm" Card at the end of the swimlane
            item {
                val moreInter = remember { MutableInteractionSource() }
                val isMoreFoc by moreInter.collectIsFocusedAsState()

                Box(
                    modifier = Modifier
                        .width(150.dp)
                        .height(235.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (isMoreFoc) AccentRed else CardBg)
                        .border(
                            width = if (isMoreFoc) 2.5.dp else 1.dp,
                            color = if (isMoreFoc) Color.White else Color(0x33FFFFFF),
                            shape = RoundedCornerShape(8.dp)
                        )
                        .clickable(interactionSource = moreInter, indication = null, onClick = onSeeAllClick),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(16.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(if (isMoreFoc) Color.White else Color(0xFF1F2430)),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "➔",
                                color = if (isMoreFoc) AccentRed else Color.White,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "XEM TẤT CẢ\n& TẢI THÊM",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SourceSettingsDialog(
    onDismiss: () -> Unit,
    onSaveSuccess: () -> Unit
) {
    val context = LocalContext.current
    var inputUrl by remember { mutableStateOf("") }
    var lanAiUrl by remember { mutableStateOf(com.duytv.app.util.GeminiVoiceClient.hermesHostUrl) }
    var geminiApiKey by remember { mutableStateOf(com.duytv.app.util.GeminiVoiceClient.geminiDirectApiKey) }
    val currentSources = remember { RemoteConfigManager.getSavedCustomSources(context) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xD9000000)),
            contentAlignment = Alignment.Center
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF141721)),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.5.dp, Color(0xFF333A4D)),
                modifier = Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth(0.94f)
                    .wrapContentHeight()
                    .padding(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                tint = AccentRed,
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "QUẢN LÝ NGUỒN PHIM (DUYTV)",
                                color = TextWhite,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        val closeInter = remember { MutableInteractionSource() }
                        val closeFoc by closeInter.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (closeFoc) AccentRed else Color(0xFF252A38))
                                .border(
                                    width = if (closeFoc) 1.5.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable(interactionSource = closeInter, indication = null) { onDismiss() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("✕ ĐÓNG", color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Nhập đường link nguồn mới hoặc chọn nguồn nhanh bên dưới. App sẽ tự động lưu và tải phim từ nguồn mới ngay lập tức mà không cần cài lại app!",
                        color = TextDim,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Input box
                    Text(
                        text = "ĐƯỜNG LINK NGUỒN PHIM MỚI (URL):",
                        color = Color(0xFFFFD700),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    OutlinedTextField(
                        value = inputUrl,
                        onValueChange = { inputUrl = it },
                        placeholder = { Text("Ví dụ: https://phimapi.com hoặc https://ophim.cc", color = Color(0xFF6E7687), fontSize = 13.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color(0xFF0F1118),
                            unfocusedContainerColor = Color(0xFF0F1118),
                            focusedIndicatorColor = AccentRed,
                            unfocusedIndicatorColor = Color(0xFF333A4D)
                        )
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Quick presets
                    Text(
                        text = "CHỌN NHANH NGUỒN SẴN CÓ:",
                        color = TextWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    val presets = listOf(
                        "KKPhim (Chuan)" to "https://phimapi.com",
                        "OPhim" to "https://ophim.cc",
                        "NguonC" to "https://phim.nguonc.com/api/film",
                        "CoBePhim" to "https://cobephim.rest"
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        presets.forEach { (name, url) ->
                            val pInter = remember { MutableInteractionSource() }
                            val pFoc by pInter.collectIsFocusedAsState()
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (pFoc) AccentRed else Color(0xFF1E2330))
                                    .border(
                                        width = if (pFoc) 1.5.dp else 1.dp,
                                        color = if (pFoc) Color.White else Color(0xFF333A4D),
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = pInter, indication = null) {
                                        inputUrl = url
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = name,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // Action buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // SAVE & UPDATE BUTTON
                        val saveInter = remember { MutableInteractionSource() }
                        val isSaveFoc by saveInter.collectIsFocusedAsState()

                        Box(
                            modifier = Modifier
                                .weight(1.5f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSaveFoc) Color(0xFFE50914) else Color(0xFFB81D24))
                                .border(
                                    width = if (isSaveFoc) 2.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable(interactionSource = saveInter, indication = null) {
                                    if (inputUrl.isNotBlank()) {
                                        val saved = RemoteConfigManager.saveCustomSource(context, inputUrl)
                                        Toast.makeText(context, "✅ Đã lưu: $saved. Đang làm mới dữ liệu...", Toast.LENGTH_SHORT).show()
                                        onSaveSuccess()
                                        onDismiss()
                                    } else {
                                        Toast.makeText(context, "Vui lòng nhập hoặc chọn một đường link nguồn!", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "💾 LƯU & CẬP NHẬT NGAY",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // RESET BUTTON
                        val resetInter = remember { MutableInteractionSource() }
                        val isResetFoc by resetInter.collectIsFocusedAsState()

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isResetFoc) Color(0xFF4A5568) else Color(0xFF2D3748))
                                .border(
                                    width = if (isResetFoc) 2.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable(interactionSource = resetInter, indication = null) {
                                    RemoteConfigManager.resetToDefaults(context)
                                    Toast.makeText(context, "🔄 Đã đặt lại nguồn phim mặc định!", Toast.LENGTH_SHORT).show()
                                    onSaveSuccess()
                                    onDismiss()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "🔄 ĐẶT LẠI GỐC",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    var autoPlayLastTv by remember { mutableStateOf(AppCacheManager.getPreferredAutoPlayLastChannel(context)) }
                    val elderInter = remember { MutableInteractionSource() }
                    val elderFoc by elderInter.collectIsFocusedAsState()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (elderFoc) AccentRed else if (autoPlayLastTv) Color(0xFF0D3B2E) else Color(0xFF0F1118))
                            .border(1.5.dp, if (elderFoc) Color.White else if (autoPlayLastTv) Color(0xFF00E676) else Color(0xFF2D3748), RoundedCornerShape(10.dp))
                            .clickable(interactionSource = elderInter, indication = null) {
                                autoPlayLastTv = !autoPlayLastTv
                                AppCacheManager.savePreferredAutoPlayLastChannel(context, autoPlayLastTv)
                                Toast.makeText(
                                    context,
                                    if (autoPlayLastTv) "✅ Đã bật: Tự mở kênh TV cuối cùng khi khởi động app" else "Đã tắt tự mở kênh TV khi khởi động",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "📺 TỰ MỞ KÊNH TV GẦN NHẤT KHI BẬT APP",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Tiện cho người lớn tuổi: mở DuyTV lên là vào thẳng đài đang coi lần trước",
                                color = TextDim,
                                fontSize = 11.sp
                            )
                        }
                        Text(
                            text = if (autoPlayLastTv) "ĐANG BẬT" else "TẮT",
                            color = if (autoPlayLastTv) Color(0xFF00E676) else TextDim,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Black
                        )
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // Current Active Sources List
                    Text(
                        text = "NGUỒN HIỆN TẠI ĐANG SỬ DỤNG TRÊN APP:",
                        color = Color(0xFFA0AEC0),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0F1118))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        currentSources.forEach { (name, url) ->
                            SourceItemRow(name = name, url = url)
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // Gemini Pro Brain Configuration
                    Text(
                        text = "CẤU HÌNH TRỢ LÝ AI (GOOGLE GEMINI PRO BRAIN):",
                        color = Color(0xFF00E5FF),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    OutlinedTextField(
                        value = lanAiUrl,
                        onValueChange = { lanAiUrl = it },
                        label = { Text("Cổng LAN AI Bridge (VD: 192.168.1.100:8100)", color = Color(0xFF8892B0), fontSize = 11.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color(0xFF0F1118),
                            unfocusedContainerColor = Color(0xFF0F1118),
                            focusedIndicatorColor = Color(0xFF00E5FF),
                            unfocusedIndicatorColor = Color(0xFF333A4D)
                        )
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    OutlinedTextField(
                        value = geminiApiKey,
                        onValueChange = { geminiApiKey = it },
                        label = { Text("Google Gemini API Key (Chạy trực tiếp khi vắng PC LAN)", color = Color(0xFF8892B0), fontSize = 11.sp) },
                        placeholder = { Text("AIzaSy...", color = Color(0xFF6E7687), fontSize = 12.sp) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color(0xFF0F1118),
                            unfocusedContainerColor = Color(0xFF0F1118),
                            focusedIndicatorColor = Color(0xFF00E5FF),
                            unfocusedIndicatorColor = Color(0xFF333A4D)
                        )
                    )

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val saveAiInter = remember { MutableInteractionSource() }
                        val isSaveAiFoc by saveAiInter.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .weight(1.5f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSaveAiFoc) Color(0xFF00B8D4) else Color(0xFF007791))
                                .border(
                                    width = if (isSaveAiFoc) 2.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable(interactionSource = saveAiInter, indication = null) {
                                    com.duytv.app.util.GeminiVoiceClient.saveConfig(context, lanAiUrl, geminiApiKey)
                                    lanAiUrl = com.duytv.app.util.GeminiVoiceClient.hermesHostUrl
                                    geminiApiKey = com.duytv.app.util.GeminiVoiceClient.geminiDirectApiKey
                                    Toast.makeText(context, "✅ Đã lưu cấu hình Gemini AI!", Toast.LENGTH_SHORT).show()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "🤖 LƯU CẤU HÌNH GEMINI",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        val resetAiInter = remember { MutableInteractionSource() }
                        val isResetAiFoc by resetAiInter.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isResetAiFoc) Color(0xFF4A5568) else Color(0xFF2D3748))
                                .border(
                                    width = if (isResetAiFoc) 2.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable(interactionSource = resetAiInter, indication = null) {
                                    com.duytv.app.util.GeminiVoiceClient.resetConfig(context)
                                    lanAiUrl = com.duytv.app.util.GeminiVoiceClient.hermesHostUrl
                                    geminiApiKey = com.duytv.app.util.GeminiVoiceClient.geminiDirectApiKey
                                    Toast.makeText(context, "🔄 Đã đặt lại Gemini mặc định!", Toast.LENGTH_SHORT).show()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "MẶC ĐỊNH AI",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceItemRow(name: String, url: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF00FF66))
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = name,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Text(
            text = url,
            color = Color(0xFF8892B0),
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SportsSourceSettingsDialog(
    onDismiss: () -> Unit,
    onSaveSuccess: () -> Unit
) {
    val context = LocalContext.current
    var inputUrl by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    val currentSportsSources = remember(refreshKey) {
        RemoteConfigManager.getSavedSportsSourcesDisplay(context)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xD9000000)),
            contentAlignment = Alignment.Center
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF141721)),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.5.dp, Color(0xFF00E676)),
                modifier = Modifier
                    .widthIn(max = 740.dp)
                    .fillMaxWidth(0.94f)
                    .wrapContentHeight()
                    .padding(16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    // Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = Color(0xFF00E676),
                                modifier = Modifier.size(26.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "QUẢN LÝ & THÊM NGUỒN BÓNG ĐÁ / TV (DUYTV)",
                                color = TextWhite,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        val closeInter = remember { MutableInteractionSource() }
                        val closeFoc by closeInter.collectIsFocusedAsState()
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (closeFoc) AccentRed else Color(0xFF252A38))
                                .border(
                                    width = if (closeFoc) 1.5.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .clickable(interactionSource = closeInter, indication = null) { onDismiss() }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("✕ ĐÓNG", color = TextWhite, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Nhập link danh sách M3U / IPTV bóng đá, link trực tiếp (.m3u8) hoặc cú pháp 'Tên trận | Link .m3u8'. App sẽ tự động gộp trận/kênh trùng lặp và đưa link phụ vào nguồn dự phòng!",
                        color = TextDim,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Input box
                    Text(
                        text = "ĐƯỜNG LINK NGUỒN BÓNG ĐÁ / M3U / LUỒNG .M3U8 MỚI:",
                        color = Color(0xFF00E676),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    OutlinedTextField(
                        value = inputUrl,
                        onValueChange = { inputUrl = it },
                        placeholder = {
                            Text(
                                "VD: https://paste.c-net.org/... hoặc Việt Nam vs Thái Lan | https://.../live.m3u8",
                                color = Color(0xFF6E7687),
                                fontSize = 13.sp
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedContainerColor = Color(0xFF0F1118),
                            unfocusedContainerColor = Color(0xFF0F1118),
                            focusedIndicatorColor = Color(0xFF00E676),
                            unfocusedIndicatorColor = Color(0xFF333A4D)
                        )
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Quick presets
                    Text(
                        text = "CHỌN NHANH NGUỒN BÓNG ĐÁ & IPTV SẴN CÓ:",
                        color = TextWhite,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    val sportsPresets = listOf(
                        "CooCaa Thể Thao" to "https://raw.githubusercontent.com/KevinNitroG/Entertainment/m3u/playlists/coocaa.m3u",
                        "All-In-One IPTV" to "https://raw.githubusercontent.com/khanh71/All-In-One-IPTV/main/http-iptv.m3u",
                        "IPTV Việt Nam" to "https://iptv-org.github.io/iptv/countries/vn.m3u"
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        sportsPresets.forEach { (name, url) ->
                            val pInter = remember { MutableInteractionSource() }
                            val pFoc by pInter.collectIsFocusedAsState()
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (pFoc) AccentRed else Color(0xFF1E2330))
                                    .border(
                                        width = if (pFoc) 1.5.dp else 1.dp,
                                        color = if (pFoc) Color.White else Color(0xFF333A4D),
                                        shape = RoundedCornerShape(6.dp)
                                    )
                                    .clickable(interactionSource = pInter, indication = null) {
                                        inputUrl = url
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    text = name,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // Action buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // SAVE & UPDATE BUTTON
                        val saveInter = remember { MutableInteractionSource() }
                        val isSaveFoc by saveInter.collectIsFocusedAsState()

                        Box(
                            modifier = Modifier
                                .weight(1.5f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isSaveFoc) Color(0xFF00C853) else Color(0xFF009624))
                                .border(
                                    width = if (isSaveFoc) 2.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable(interactionSource = saveInter, indication = null) {
                                    if (inputUrl.isNotBlank()) {
                                        val saved = RemoteConfigManager.saveCustomSportsSource(context, inputUrl)
                                        refreshKey++
                                        Toast.makeText(context, "✅ Đã thêm nguồn bóng đá: $saved", Toast.LENGTH_SHORT).show()
                                        onSaveSuccess()
                                        onDismiss()
                                    } else {
                                        Toast.makeText(context, "Vui lòng nhập hoặc chọn đường link nguồn bóng đá!", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "💾 THÊM & CẬP NHẬT BÓNG ĐÁ NGAY",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        // RESET BUTTON
                        val resetInter = remember { MutableInteractionSource() }
                        val isResetFoc by resetInter.collectIsFocusedAsState()

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (isResetFoc) Color(0xFF4A5568) else Color(0xFF2D3748))
                                .border(
                                    width = if (isResetFoc) 2.dp else 0.dp,
                                    color = Color.White,
                                    shape = RoundedCornerShape(8.dp)
                                )
                                .clickable(interactionSource = resetInter, indication = null) {
                                    RemoteConfigManager.resetSportsSourcesToDefaults(context)
                                    refreshKey++
                                    Toast.makeText(context, "🔄 Đã đặt lại nguồn bóng đá & TV mặc định!", Toast.LENGTH_SHORT).show()
                                    onSaveSuccess()
                                    onDismiss()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "🔄 ĐẶT LẠI GỐC",
                                color = Color.White,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    // Current Active Sports Sources List
                    Text(
                        text = "DANH SÁCH NGUỒN BÓNG ĐÁ & TV ĐANG HOẠT ĐỘNG:",
                        color = Color(0xFFA0AEC0),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0F1118))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val customSportsSet = remember(refreshKey) {
                            RemoteConfigManager.getCustomSportsSources(context).toSet()
                        }
                        currentSportsSources.forEachIndexed { _, (name, url) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.weight(1f)) {
                                    SourceItemRow(name = name, url = url)
                                }
                                if (url in customSportsSet) {
                                    Spacer(modifier = Modifier.width(8.dp))
                                    val delInter = remember { MutableInteractionSource() }
                                    val delFoc by delInter.collectIsFocusedAsState()
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (delFoc) AccentRed else Color(0xFF2D3748))
                                            .clickable(interactionSource = delInter, indication = null) {
                                                RemoteConfigManager.removeCustomSportsSource(context, url)
                                                refreshKey++
                                                onSaveSuccess()
                                            }
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text("✕ XÓA", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SystemDiagnosticsAndAssistantDialog(
    deviceIdentity: com.duytv.app.util.HardwareOptimizer.TvDeviceIdentity,
    capabilityProfile: com.duytv.app.util.HardwareOptimizer.DeviceCapabilityProfile,
    isDefaultAssistant: Boolean,
    isSeniorMode: Boolean,
    channels: List<TvChannel>,
    onRequestDefaultAssistant: () -> Unit,
    onToggleSeniorMode: (Boolean) -> Unit,
    onOpenCompanion: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val accessibilityOk = remember { com.duytv.app.service.DuyVoiceAccessibilityService.isServiceConnected() }
    var bootChannelId by remember { mutableStateOf(com.duytv.app.util.SeniorModeManager.getBootChannelId(context)) }
    val defaultBootCh = remember(channels) {
        channels.firstOrNull { it.name.contains("VTV1", ignoreCase = true) } ?: channels.firstOrNull()
    }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0F172A), RoundedCornerShape(16.dp))
                .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "🩺 CHẨN ĐOÁN & GIỌNG NÓI MẶC ĐỊNH",
                    color = Color(0xFF38BDF8),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 8.dp)
                )
                val closeInter = remember { MutableInteractionSource() }
                val closeFoc by closeInter.collectIsFocusedAsState()
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (closeFoc) AccentRed else Color(0xFF334155))
                        .border(if (closeFoc) 1.5.dp else 0.dp, Color.White, RoundedCornerShape(8.dp))
                        .clickable(interactionSource = closeInter, indication = null) { onDismiss() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text("Đóng", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF1E293B), RoundedCornerShape(10.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Thiết bị: ${deviceIdentity.displayName} (${deviceIdentity.formFactor})", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text("Phần cứng: ${deviceIdentity.socName} • ${deviceIdentity.totalRamMb}MB RAM", color = Color(0xFFCBD5E1), fontSize = 11.sp)
                Text("Tự tối ưu: ${capabilityProfile.autoTuneSummary} • ${capabilityProfile.surfaceMode.name}", color = Color(0xFF93C5FD), fontSize = 11.sp)
                Text(
                    text = "Trợ lý giọng nói mặc định: " + if (isDefaultAssistant) "✅ Độc quyền DuyTV (0 chớp Google)" else "⚠️ Chưa đặt mặc định (Google Voice có thể giành nút Mic)",
                    color = if (isDefaultAssistant) Color(0xFF34D399) else Color(0xFFFBBF24),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Bộ chặn phím OEM (Accessibility): " + if (accessibilityOk) "✅ Đang hoạt động" else "ℹ️ Chưa bật (dùng dự phòng cho remote hãng)",
                    color = if (accessibilityOk) Color(0xFF34D399) else Color(0xFF94A3B8),
                    fontSize = 11.sp
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val roleInter = remember { MutableInteractionSource() }
                val roleFoc by roleInter.collectIsFocusedAsState()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (roleFoc) AccentRed else Color(0xFF059669))
                        .border(if (roleFoc) 2.dp else 0.dp, Color.White, RoundedCornerShape(8.dp))
                        .clickable(interactionSource = roleInter, indication = null) {
                            onRequestDefaultAssistant()
                        }
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("🎙️ Đặt DuyTV làm Trợ Lý Mặc Định", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
                }
                val seniorInter = remember { MutableInteractionSource() }
                val seniorFoc by seniorInter.collectIsFocusedAsState()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (seniorFoc) AccentRed else if (isSeniorMode) Color(0xFFB91C1C) else Color(0xFF1D4ED8))
                        .border(if (seniorFoc) 2.dp else 0.dp, Color.White, RoundedCornerShape(8.dp))
                        .clickable(interactionSource = seniorInter, indication = null) {
                            onToggleSeniorMode(!isSeniorMode)
                            onDismiss()
                        }
                        .padding(vertical = 10.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (isSeniorMode) "👴 Tắt Chế Độ Ông Bà" else "👴 Bật Chế Độ Ông Bà",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val bootInter = remember { MutableInteractionSource() }
                val bootFoc by bootInter.collectIsFocusedAsState()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (bootFoc) AccentRed else if (bootChannelId.isNotBlank()) Color(0xFF0F766E) else Color(0xFF334155))
                        .border(if (bootFoc) 2.dp else 0.dp, Color.White, RoundedCornerShape(8.dp))
                        .clickable(interactionSource = bootInter, indication = null) {
                            val nextId = if (bootChannelId.isNotBlank()) "" else (defaultBootCh?.id ?: "vtv1")
                            bootChannelId = nextId
                            com.duytv.app.util.SeniorModeManager.setBootChannelId(context, nextId)
                            Toast.makeText(
                                context,
                                if (nextId.isNotBlank()) "✅ Bật TV sẽ tự mở thẳng ${defaultBootCh?.name ?: "VTV1"}" else "Đã tắt tự mở kênh khi khởi động",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        .padding(vertical = 9.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        if (bootChannelId.isNotBlank()) "📺 Tự bật kênh: ĐANG BẬT" else "📺 Bật TV tự mở VTV1",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
                val compInter = remember { MutableInteractionSource() }
                val compFoc by compInter.collectIsFocusedAsState()
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (compFoc) AccentRed else Color(0xFF0284C7))
                        .border(if (compFoc) 2.dp else 0.dp, Color.White, RoundedCornerShape(8.dp))
                        .clickable(interactionSource = compInter, indication = null) { onOpenCompanion() }
                        .padding(vertical = 9.dp, horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text("📡 Điều khiển đa TV", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun TvCompanionRemoteDialog(
    onDismiss: () -> Unit,
    onPlayHandoffLocally: (com.duytv.app.util.TvPlaybackHandoff) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var discovered by remember { mutableStateOf<List<com.duytv.app.util.DiscoveredTvDevice>>(emptyList()) }
    var selectedTv by remember { mutableStateOf<com.duytv.app.util.DiscoveredTvDevice?>(null) }
    var isScanning by remember { mutableStateOf(true) }
    var statusText by remember { mutableStateOf("Đang tự quét các TV & TV Box trong Wi-Fi...") }
    var commandInput by remember { mutableStateOf("") }
    var manualIpInput by remember { mutableStateOf("") }
    var showManualIpRow by remember { mutableStateOf(false) }
    var isPrivateListening by remember { mutableStateOf(false) }

    val phoneMicManager = remember {
        com.duytv.app.util.VoiceAssistantManager(context.applicationContext) { spoken, _ ->
            val target = selectedTv
            if (target != null && spoken.isNotBlank()) {
                scope.launch {
                    val ok = com.duytv.app.util.TvCompanionClient.sendVoiceCommand(target.ip, spoken, target.port)
                    if (ok) {
                        statusText = "🎙️ Đã nói tới ${target.name}: \"$spoken\""
                        reportSuccess("Đã gửi lệnh: $spoken")
                    } else {
                        statusText = "❌ Không gửi được giọng nói tới ${target.ip}"
                        reportError("Không kết nối được ${target.ip}")
                    }
                }
            } else {
                reportError("Chưa chọn TV mục tiêu")
            }
        }
    }
    DisposableEffect(phoneMicManager) {
        onDispose { phoneMicManager.destroy() }
    }
    val phoneMicState by phoneMicManager.state.collectAsState()

    val darkFieldColors = TextFieldDefaults.colors(
        focusedTextColor = Color.White,
        unfocusedTextColor = Color.White,
        focusedContainerColor = Color(0xFF0F172A),
        unfocusedContainerColor = Color(0xFF0F172A),
        focusedIndicatorColor = Color(0xFF00E5FF),
        unfocusedIndicatorColor = Color(0xFF334155),
        cursorColor = Color(0xFF00E5FF)
    )

    fun scanNow() {
        scope.launch {
            isScanning = true
            statusText = "Đang quét UDP 8991 & TCP 8990..."
            val saved = com.duytv.app.util.TvCompanionClient.getRememberedIps(context)
            val list = com.duytv.app.util.TvCompanionClient.discoverLanTvs(knownIps = saved)
            list.forEach { com.duytv.app.util.TvCompanionClient.rememberIp(context, it.ip) }
            discovered = list
            if (selectedTv == null || list.none { it.ip == selectedTv?.ip }) {
                selectedTv = list.firstOrNull()
            }
            isScanning = false
            statusText = if (list.isEmpty()) {
                "Chưa thấy TV đang mở DuyTV. Nhập IP TV hoặc bấm Quét lại."
            } else {
                "Đã tự nhận dạng ${list.size} thiết bị TV/Box trong nhà."
            }
        }
    }

    LaunchedEffect(Unit) { scanNow() }

    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF111827), RoundedCornerShape(16.dp))
                .border(1.5.dp, Color(0xFF00E5FF), RoundedCornerShape(16.dp))
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("📡 ĐIỀU KHIỂN ĐA TV / BOX", color = Color(0xFF00E5FF), fontSize = 15.sp, fontWeight = FontWeight.Black)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1E3A5F))
                            .clickable { showManualIpRow = !showManualIpRow }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Text("+ IP", color = Color(0xFF7DD3FC), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF1E3A5F))
                            .clickable { scanNow() }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(if (isScanning) "Đang quét..." else "🔄 Quét lại", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF374151))
                            .clickable { onDismiss() }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text("Đóng", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Text(statusText, color = Color(0xFFA0AAB8), fontSize = 11.sp)

            if (discovered.isNotEmpty()) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(discovered, key = { it.ip }) { tv ->
                        val isSel = selectedTv?.ip == tv.ip
                        Column(
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isSel) Color(0xFF0284C7) else Color(0xFF1F2937))
                                .border(1.dp, if (isSel) Color.White else Color(0x33FFFFFF), RoundedCornerShape(10.dp))
                                .clickable { selectedTv = tv }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Text(tv.name, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            Text("${tv.deviceType} • ${tv.ip}", color = Color(0xFFD1D5DB), fontSize = 10.sp)
                        }
                    }
                }
            }
            if (discovered.isEmpty() || showManualIpRow) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = manualIpInput,
                        onValueChange = { manualIpInput = it },
                        placeholder = { Text("Nhập IP TV (VD: 192.168.1.164)", color = Color(0xFF94A3B8), fontSize = 12.sp) },
                        singleLine = true,
                        colors = darkFieldColors,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(AccentRed)
                            .clickable {
                                val ip = manualIpInput.trim()
                                if (ip.isNotBlank()) {
                                    com.duytv.app.util.TvCompanionClient.rememberIp(context, ip)
                                    manualIpInput = ""
                                    showManualIpRow = false
                                    scanNow()
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 12.dp)
                    ) {
                        Text("Kết nối", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            selectedTv?.let { target ->
                // Hàng điều khiển đặc biệt: Phone-as-TV-Mic + Kéo TV về Điện thoại + Nghe Tai Nghe Riêng
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val isMicListening = phoneMicState is com.duytv.app.util.VoiceState.Listening
                    Box(
                        modifier = Modifier
                            .weight(1.2f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isMicListening) AccentRed else Color(0xFF059669))
                            .clickable {
                                if (isMicListening) {
                                    phoneMicManager.stopListening()
                                } else {
                                    statusText = "🎙️ Hãy nói lệnh cho ${target.name}..."
                                    phoneMicManager.startListening()
                                }
                            }
                            .padding(vertical = 9.dp, horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            if (isMicListening) "⏹ Đang nghe..." else "🎙️ Nói cho TV",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Black,
                            maxLines = 1
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF0284C7))
                            .clickable {
                                scope.launch {
                                    val st = com.duytv.app.util.TvCompanionClient.fetchTvPlaybackState(target.ip, target.port)
                                    if (st != null) {
                                        onPlayHandoffLocally(st)
                                    } else {
                                        statusText = "ℹ️ ${target.name} hiện chưa phát video để kéo về"
                                    }
                                }
                            }
                            .padding(vertical = 9.dp, horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("📱 Kéo về ĐT", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isPrivateListening) Color(0xFF7C3AED) else Color(0xFF334155))
                            .clickable {
                                scope.launch {
                                    val nextEnable = !isPrivateListening
                                    val st = com.duytv.app.util.TvCompanionClient.toggleTvPrivateListening(target.ip, nextEnable, target.port)
                                    isPrivateListening = nextEnable
                                    if (nextEnable && st != null) {
                                        statusText = "🎧 Đã tắt loa ${target.name} — đang phát ra tai nghe ĐT"
                                        onPlayHandoffLocally(st)
                                    } else {
                                        statusText = if (nextEnable) "🎧 Đã tắt loa ${target.name}" else "🔊 Đã bật lại loa ${target.name}"
                                    }
                                }
                            }
                            .padding(vertical = 9.dp, horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(if (isPrivateListening) "🔊 Mở loa TV" else "🎧 Tai nghe", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xFF0F766E))
                        .clickable {
                            scope.launch {
                                statusText = "🔄 Đang đồng bộ 2 chiều với ${target.name}..."
                                val res = com.duytv.app.util.TvCompanionClient.syncBackupWithTv(context, target.ip)
                                statusText = res.fold(
                                    onSuccess = { cnt -> "✅ Đã đồng bộ 2 chiều Lịch sử & Kênh yêu thích với ${target.name} ($cnt mục)" },
                                    onFailure = { err -> "⚠️ Không đồng bộ được: ${err.message ?: "Kiểm tra cùng Wi-Fi"}" }
                                )
                            }
                        }
                        .padding(vertical = 8.dp, horizontal = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "🔄 Đồng bộ 2 chiều Lịch sử xem & Kênh yêu thích (LAN)",
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = commandInput,
                        onValueChange = { commandInput = it },
                        placeholder = { Text("VD: mở SCTV 9 / nhỏ xuống 25", color = Color(0xFF94A3B8), fontSize = 12.sp) },
                        singleLine = true,
                        colors = darkFieldColors,
                        modifier = Modifier.weight(1f)
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF059669))
                            .clickable {
                                val cmd = commandInput.trim()
                                if (cmd.isNotBlank()) {
                                    scope.launch {
                                        val ok = com.duytv.app.util.TvCompanionClient.sendVoiceCommand(target.ip, cmd, target.port)
                                        statusText = if (ok) "✅ Đã gửi tới ${target.name}: \"$cmd\"" else "❌ Không gửi được tới ${target.ip}"
                                        if (ok) commandInput = ""
                                    }
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        Text("Gửi", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                val quickCmds = listOf(
                    "🏠 Home" to "về trang chủ",
                    "↩ Back" to "quay lại",
                    "🔉 -10%" to "giảm bớt 10",
                    "🔇 Mute" to "tắt tiếng",
                    "🔊 +10%" to "tăng thêm 10",
                    "⏮ Kênh -" to "kênh trước",
                    "⏭ Kênh +" to "kênh tiếp",
                    "🌙 Tắt TV" to "tắt tivi"
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (rowChunk in quickCmds.chunked(4)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            for ((btnLabel, voicePhrase) in rowChunk) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color(0xFF1F2937))
                                        .clickable {
                                            scope.launch {
                                                val ok = com.duytv.app.util.TvCompanionClient.sendVoiceCommand(target.ip, voicePhrase, target.port)
                                                statusText = if (ok) "✅ ${target.name}: $btnLabel" else "❌ Mất kết nối ${target.ip}"
                                            }
                                        }
                                        .padding(vertical = 9.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(btnLabel, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// [VERIFIED-GOLDEN: luxury-seasonal-daynight-cinema-glass-hero | 2026-12-19 | ISOLATED LEAF COMPOSABLE 0 ROOT RECOMPOSE]
@Composable
private fun LuxurySeasonalCinemaHeroPanel(
    seasonalMode: SeasonalThemeHelper.SeasonMode,
    accentColor: Color,
    isCompactMobile: Boolean,
    onCycleSeason: () -> Unit
) {
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        delay(3500L) // Cập nhật lại 1 nhịp sau khi Open-Meteo nền trả nhiệt độ thật
        nowMs = System.currentTimeMillis()
        while (true) {
            delay(60_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    val snap = remember(seasonalMode, nowMs / 30_000L) {
        SeasonalThemeHelper.buildAtmosphereSnapshot(seasonalMode, nowMs)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    colors = listOf(
                        Color(0xD8131B2E),
                        Color(0xBA1A1325),
                        Color(0xDC0D1322)
                    )
                )
            )
            .border(1.dp, accentColor.copy(alpha = 0.42f), RoundedCornerShape(22.dp))
            .padding(horizontal = if (isCompactMobile) 14.dp else 22.dp, vertical = if (isCompactMobile) 14.dp else 18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (isCompactMobile) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                LuxuryClockAndLunarBlock(snap = snap, accentColor = accentColor, isCompact = true)
                LuxuryHolidayCountdownGlassCard(snap = snap, isCompact = true)
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(modifier = Modifier.weight(1.15f).padding(end = 18.dp)) {
                    LuxuryClockAndLunarBlock(snap = snap, accentColor = accentColor, isCompact = false)
                }
                Box(modifier = Modifier.weight(0.95f)) {
                    LuxuryHolidayCountdownGlassCard(snap = snap, isCompact = false)
                }
            }
        }

        // Hàng 3 Thẻ Kính Mờ Ambient (Thời tiết thực tế °C · Lịch Âm Dương Can Chi · Cảnh đẹp theo mùa & giờ ngày)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AmbientInfoGlassPill(
                iconText = "🌤️",
                headline = "${snap.weatherTempC} · ${snap.weatherCityVi}",
                subline = snap.weatherDetailVi,
                accentColor = Color(0xFF7DD3FC)
            )
            AmbientInfoGlassPill(
                iconText = snap.solarDayNumber,
                isDayBadge = true,
                headline = "${snap.dayOfWeekVi} · Tháng ${snap.solarMonthNumber}",
                subline = snap.lunarShortVi,
                accentColor = Color(0xFFFBBF24)
            )
            val scenicInter = remember { MutableInteractionSource() }
            val scenicFoc by scenicInter.collectIsFocusedAsState()
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (scenicFoc) AccentRed else Color(0x88151E30))
                    .border(
                        width = if (scenicFoc) 2.dp else 1.dp,
                        color = if (scenicFoc) Color.White else accentColor.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(14.dp)
                    )
                    .clickable(interactionSource = scenicInter, indication = null, onClick = onCycleSeason)
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("🖼️", fontSize = 18.sp)
                    Column {
                        Text(
                            text = snap.scenicLabelVi,
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Text(
                            text = "Tự đổi theo mùa & giờ · Bấm OK đổi mùa",
                            color = Color(0xFFCBD5E1),
                            fontSize = 10.5.sp,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LuxuryClockAndLunarBlock(
    snap: SeasonalThemeHelper.AtmosphereSnapshot,
    accentColor: Color,
    isCompact: Boolean
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = snap.kickerText,
            color = accentColor,
            fontSize = if (isCompact) 9.5.sp else 11.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = if (isCompact) 0.8.sp else 1.4.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = snap.clockHm,
            color = Color.White,
            fontSize = if (isCompact) 42.sp else 58.sp,
            fontWeight = FontWeight.Light,
            letterSpacing = 1.sp,
            maxLines = 1
        )
        Text(
            text = snap.solarDateVi,
            color = Color(0xFFF8FAFC),
            fontSize = if (isCompact) 13.5.sp else 17.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1
        )
        Text(
            text = snap.lunarCanChiVi,
            color = Color(0xFFFDE68A),
            fontSize = if (isCompact) 11.5.sp else 14.sp,
            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "${snap.greetingVi}  ${snap.dailyQuoteVi}",
            color = Color(0xFFCBD5E1),
            fontSize = if (isCompact) 11.sp else 12.sp,
            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun LuxuryHolidayCountdownGlassCard(
    snap: SeasonalThemeHelper.AtmosphereSnapshot,
    isCompact: Boolean
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(
                androidx.compose.ui.graphics.Brush.linearGradient(
                    colors = listOf(Color(0xAD3B121E), Color(0xB8211224), Color(0xCC151221))
                )
            )
            .border(1.dp, Color(0x77F59E0B), RoundedCornerShape(18.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = snap.countdownTitle,
            color = Color(0xFFFDE68A),
            fontSize = if (isCompact) 12.5.sp else 13.5.sp,
            fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CountdownDigitGlassTile(snap.countdownDays, "NGÀY", isGold = true, modifier = Modifier.weight(1f))
            CountdownDigitGlassTile(snap.countdownHours, "GIỜ", isGold = false, modifier = Modifier.weight(1f))
            CountdownDigitGlassTile(snap.countdownMinutes, "PHÚT", isGold = false, modifier = Modifier.weight(1f))
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color(0x33FFFFFF))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(snap.countdownProgress)
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        androidx.compose.ui.graphics.Brush.horizontalGradient(
                            listOf(Color(0xFFF97316), Color(0xFFFACC15))
                        )
                    )
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(snap.countdownLeftSub, color = Color(0xFFE2E8F0), fontSize = 10.5.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Text(snap.countdownRightSub, color = Color(0xFFFDE68A), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun CountdownDigitGlassTile(
    valueText: String,
    unitLabel: String,
    isGold: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0x770D111C))
            .border(1.dp, Color(0x2EFFFFFF), RoundedCornerShape(12.dp))
            .padding(vertical = 7.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = valueText,
            color = if (isGold) Color(0xFFFBBF24) else Color(0xFFF8FAFC),
            fontSize = 24.sp,
            fontWeight = FontWeight.Light,
            maxLines = 1
        )
        Text(
            text = unitLabel,
            color = Color(0xFF94A3B8),
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun AmbientInfoGlassPill(
    iconText: String,
    headline: String,
    subline: String,
    accentColor: Color,
    isDayBadge: Boolean = false
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0x88151E30))
            .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isDayBadge) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(Color(0xFFF59E0B), Color(0xFFD97706))
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(iconText, color = Color(0xFF0F172A), fontSize = 15.sp, fontWeight = FontWeight.Black)
            }
        } else {
            Text(iconText, fontSize = 20.sp)
        }
        Column {
            Text(headline, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            Text(subline, color = accentColor.copy(alpha = 0.9f), fontSize = 10.5.sp, maxLines = 1)
        }
    }
}
// [/VERIFIED-GOLDEN]
