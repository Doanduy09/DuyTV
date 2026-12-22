package com.duytv.launcher.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Network
import android.provider.Settings
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.ui.focus.focusProperties
import com.duytv.launcher.utils.LauncherUpdateManager
import com.duytv.launcher.utils.LauncherVersionInfo
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.automirrored.filled.ViewQuilt
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.text.style.TextAlign
import com.duytv.launcher.utils.AmbientSpotlightSpec
import com.duytv.launcher.utils.LauncherDesignEngine
import com.duytv.launcher.utils.LauncherLayoutMode
import com.duytv.launcher.utils.SmartWallpaperEngine
import com.duytv.launcher.utils.WallpaperRotateInterval
import com.duytv.launcher.utils.WallpaperSourceMode
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.imageLoader
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Size
import com.duytv.launcher.R
import com.duytv.launcher.data.AppItem
import com.duytv.launcher.data.AppRepository
import com.duytv.launcher.data.LauncherMatchItem
import com.duytv.launcher.data.MatchLiveStatus
import com.duytv.launcher.data.SportsRepository
import com.duytv.launcher.utils.ChannelLogoResolver
import com.duytv.launcher.utils.LunarCalendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.Locale

private fun isTvOkKey(keyCode: Int): Boolean {
    return keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == KeyEvent.KEYCODE_ENTER ||
        keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER ||
        keyCode == KeyEvent.KEYCODE_BUTTON_A
}

private fun isTvMenuKey(keyCode: Int): Boolean {
    return keyCode == KeyEvent.KEYCODE_MENU ||
        keyCode == KeyEvent.KEYCODE_INFO ||
        keyCode == KeyEvent.KEYCODE_BOOKMARK ||
        keyCode == KeyEvent.KEYCODE_SETTINGS
}

private fun extractDigitFromKeyCode(keyCode: Int): Int? {
    return when (keyCode) {
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> keyCode - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> keyCode - KeyEvent.KEYCODE_NUMPAD_0
        else -> null
    }
}

private fun getAvailableRamMb(context: Context): Int {
    return try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val memInfo = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(memInfo)
        (memInfo.availMem / (1024L * 1024L)).toInt()
    } catch (_: Exception) {
        320
    }
}

private fun cleanBackgroundRam(context: Context): Pair<Int, Int> {
    val beforeMb = getAvailableRamMb(context)
    try {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val targetPackages = mutableSetOf(
            "com.google.android.youtube.tv",
            "com.lonelycatgames.Xplore",
            "com.android.tv.settings",
            "studio.scillarium.ottnavigator",
            "com.android.vending",
            "com.google.android.katniss",
            "com.android.htmlviewer",
            "com.android.defcontainer",
            "com.google.android.packageinstaller",
            "jp.co.sharp.av.android.aquostvappasia"
        )
        AppRepository.getInstalledApps(context).forEach { appItem ->
            val pkg = appItem.packageName
            if (pkg != "com.duytv.launcher" && pkg != "com.duytv.app") {
                targetPackages.add(pkg)
            }
        }
        targetPackages.forEach { pkg ->
            try {
                am?.killBackgroundProcesses(pkg)
            } catch (_: Exception) {}
        }
    } catch (_: Exception) {}
    val afterMb = getAvailableRamMb(context)
    val freed = (afterMb - beforeMb).coerceAtLeast(0)
    return Pair(freed, afterMb)
}

private const val PREFS_LAUNCHER_UTILITY = "duytv_launcher_utility_prefs"

private fun saveLastWatchedItem(
    context: Context,
    id: String,
    name: String,
    streamUrl: String,
    logoUrl: String,
    backupUrls: List<String>
) {
    try {
        context.getSharedPreferences(PREFS_LAUNCHER_UTILITY, Context.MODE_PRIVATE)
            .edit()
            .putString("last_id", id)
            .putString("last_name", name)
            .putString("last_url", streamUrl)
            .putString("last_logo", logoUrl)
            .putString("last_backups", backupUrls.joinToString("|||"))
            .apply()
    } catch (_: Exception) {}
}

private fun getLastWatchedId(context: Context): String {
    return try {
        context.getSharedPreferences(PREFS_LAUNCHER_UTILITY, Context.MODE_PRIVATE)
            .getString("last_id", "thvl1_hd") ?: "thvl1_hd"
    } catch (_: Exception) {
        "thvl1_hd"
    }
}

private fun getLastWatchedName(context: Context): String {
    return try {
        context.getSharedPreferences(PREFS_LAUNCHER_UTILITY, Context.MODE_PRIVATE)
            .getString("last_name", "THVL1 HD") ?: "THVL1 HD"
    } catch (_: Exception) {
        "THVL1 HD"
    }
}

private fun resumeLastWatched(context: Context) {
    try {
        val prefs = context.getSharedPreferences(PREFS_LAUNCHER_UTILITY, Context.MODE_PRIVATE)
        val id = prefs.getString("last_id", null)
        val name = prefs.getString("last_name", null)
        val url = prefs.getString("last_url", null)
        val logo = prefs.getString("last_logo", "") ?: ""
        val backupsRaw = prefs.getString("last_backups", "") ?: ""
        val backups = if (backupsRaw.isBlank()) emptyList() else backupsRaw.split("|||").filter { it.isNotBlank() }

        if (!id.isNullOrBlank() && !name.isNullOrBlank() && !url.isNullOrBlank()) {
            val intent = context.packageManager.getLaunchIntentForPackage("com.duytv.app")
                ?: context.packageManager.getLeanbackLaunchIntentForPackage("com.duytv.app")
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                intent.putExtra("channel_id", id)
                intent.putExtra("channel_name", name)
                intent.putExtra("stream_url", url)
                intent.putExtra("logo_url", logo)
                intent.putStringArrayListExtra("backup_urls", ArrayList(backups))
                Toast.makeText(context, "▶ Mở tiếp: $name", Toast.LENGTH_SHORT).show()
                context.startActivity(intent)
                return
            }
        }
        // Fallback: mở kênh THVL1 HD hoặc kênh đầu tiên
        val fallback = DEFAULT_TV_CHANNELS.firstOrNull { it.id == "thvl1_hd" } ?: DEFAULT_TV_CHANNELS.first()
        launchTvChannel(context, fallback)
    } catch (_: Exception) {}
}

data class TvChannelItem(
    val id: String,
    val name: String,
    val logoUrl: String,
    val streamUrl: String,
    val groupTitle: String,
    val backupUrls: List<String> = emptyList()
)

private enum class FocusedRowType {
    CHANNEL,
    FOOTBALL,
    APP
}

private val DEFAULT_TV_CHANNELS = listOf(
    TvChannelItem(
        id = "vtv1_hd",
        name = "VTV1 HD",
        logoUrl = "file:///android_asset/logos/vtv1.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv1/master.m3u8",
        groupTitle = "VTV Quốc Gia",
        backupUrls = listOf("https://luuchieu.truyenhinhso.vn/media/live/C90B082632CD4A75F4B3EDB3/index.m3u8")
    ),
    TvChannelItem(
        id = "vtv3_hd",
        name = "VTV3 HD",
        logoUrl = "file:///android_asset/logos/vtv3.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv3/master.m3u8",
        groupTitle = "VTV Quốc Gia",
        backupUrls = listOf("https://dethich.pw/vtv3/index.m3u8")
    ),
    TvChannelItem(
        id = "vtv2_hd",
        name = "VTV2 HD",
        logoUrl = "file:///android_asset/logos/vtv2.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv2/master.m3u8",
        groupTitle = "VTV Quốc Gia",
        backupUrls = listOf("https://dethich.pw/vtv2/index.m3u8")
    ),
    TvChannelItem(
        id = "thvl1_hd",
        name = "THVL1 HD",
        logoUrl = "file:///android_asset/logos/thvl1.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong1tv/playlist_720p.m3u8",
        groupTitle = "THVL Vĩnh Long",
        backupUrls = listOf("https://liveh34.vtvprime.vn/hls/VINHLONG1TV/index.m3u8")
    ),
    TvChannelItem(
        id = "thvl2_hd",
        name = "THVL2 HD",
        logoUrl = "file:///android_asset/logos/thvl2.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong2tv/playlist_720p.m3u8",
        groupTitle = "THVL Vĩnh Long",
        backupUrls = listOf("https://liveh34.vtvprime.vn/hls/VINHLONG2TV/index.m3u8")
    ),
    TvChannelItem(
        id = "thvl3_hd",
        name = "THVL3 HD",
        logoUrl = "file:///android_asset/logos/thvl3.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong3tv/playlist_720p.m3u8",
        groupTitle = "THVL Vĩnh Long",
        backupUrls = listOf("https://liveh34.vtvprime.vn/hls/VINHLONG3TV/index.m3u8")
    ),
    TvChannelItem(
        id = "thvl4_hd",
        name = "THVL4 HD",
        logoUrl = "file:///android_asset/logos/thvl4.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/dp-vinhlong4tv/playlist_720p.m3u8",
        groupTitle = "THVL Vĩnh Long",
        backupUrls = listOf("https://liveh34.vtvprime.vn/hls/VINHLONG4TV/index.m3u8")
    ),
    TvChannelItem(
        id = "htv7_hd",
        name = "HTV7 HD",
        logoUrl = "file:///android_asset/logos/htv7.png",
        streamUrl = "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/htv7/playlist.m3u8",
        groupTitle = "HTV TP.HCM",
        backupUrls = listOf("https://liveh34.vtvprime.vn/hls/HTV7/index.m3u8")
    ),
    TvChannelItem(
        id = "htv9_hd",
        name = "HTV9 HD",
        logoUrl = "file:///android_asset/logos/htv9.png",
        streamUrl = "https://vtvgoliveapp1-aws-plus-tn.vtvdigital.vn/aws-dp/hcmtv/playlist.m3u8",
        groupTitle = "HTV TP.HCM",
        backupUrls = listOf("https://dethich.pw/htv9/index.m3u8")
    ),
    TvChannelItem(
        id = "vtv4_hd",
        name = "VTV4 HD",
        logoUrl = "file:///android_asset/logos/vtv4.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv4/master.m3u8",
        groupTitle = "VTV Quốc Gia",
        backupUrls = listOf("https://dethich.pw/vtv4/index.m3u8")
    ),
    TvChannelItem(
        id = "vtv5_hd",
        name = "VTV5 HD",
        logoUrl = "file:///android_asset/logos/vtv5.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv5/master.m3u8",
        groupTitle = "VTV Quốc Gia",
        backupUrls = listOf("https://dethich.pw/vtv5/index.m3u8")
    ),
    TvChannelItem(
        id = "vtv7_hd",
        name = "VTV7 HD",
        logoUrl = "file:///android_asset/logos/vtv7.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv7/master.m3u8",
        groupTitle = "VTV Quốc Gia",
        backupUrls = listOf("https://dethich.pw/vtv7/index.m3u8")
    ),
    TvChannelItem(
        id = "vtv8_hd",
        name = "VTV8 HD",
        logoUrl = "file:///android_asset/logos/vtv8.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv8/master.m3u8",
        groupTitle = "VTV Quốc Gia",
        backupUrls = listOf("https://dethich.pw/vtv8/index.m3u8")
    ),
    TvChannelItem(
        id = "vtv9_hd",
        name = "VTV9 HD",
        logoUrl = "file:///android_asset/logos/vtv9.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/vtv9/master.m3u8",
        groupTitle = "VTV Quốc Gia",
        backupUrls = listOf("https://dethich.pw/vtv9/index.m3u8")
    ),
    TvChannelItem(
        id = "antv_hd",
        name = "ANTV HD",
        logoUrl = "file:///android_asset/logos/antv.png",
        streamUrl = "https://liveh12.vtvprime.vn/hls/ANNINHTV/index.m3u8",
        groupTitle = "VTV Quốc Gia"
    ),
    TvChannelItem(
        id = "qpvn_hd",
        name = "QPVN HD",
        logoUrl = "file:///android_asset/logos/qpvn.png",
        streamUrl = "https://liveh12.vtvprime.vn/hls/QPTV/index.m3u8",
        groupTitle = "VTV Quốc Gia"
    ),
    TvChannelItem(
        id = "hanoi1_hd",
        name = "Hà Nội 1 HD",
        logoUrl = "file:///android_asset/logos/hanoi1.png",
        streamUrl = "https://luuchieu.truyenhinhso.vn/media/live/D8F673B9DBBAECC4D440A0B4/index.m3u8",
        groupTitle = "Đài Tỉnh Thành",
        backupUrls = listOf("https://liveh34.vtvprime.vn/hls/HANOI1TV/index.m3u8")
    ),
    TvChannelItem(
        id = "dongthap_1_hd",
        name = "Đồng Tháp 1 HD",
        logoUrl = "file:///android_asset/logos/dongthap.png",
        streamUrl = "https://618b88f69e53b.streamlock.net/THDT/thdttv/playlist.m3u8",
        groupTitle = "Đài Tỉnh Thành",
        backupUrls = listOf("https://liveh34.vtvprime.vn/hls/DONGTHAPTV/index.m3u8")
    ),
    TvChannelItem(
        id = "danang_1_hd",
        name = "Đà Nẵng 1 HD",
        logoUrl = "file:///android_asset/logos/danang1.png",
        streamUrl = "https://live.mediatech.vn/live/285b59a111d76974225a8e3004bfc31a509/chunklist.m3u8",
        groupTitle = "Đài Tỉnh Thành"
    ),
    TvChannelItem(
        id = "cantho_tv_cdn",
        name = "Cần Thơ HD",
        logoUrl = "file:///android_asset/logos/cantho.png",
        streamUrl = "https://live.canthotv.vn/live/tv/chunklist.m3u8",
        groupTitle = "Đài Tỉnh Thành",
        backupUrls = listOf("https://live.canthotv.vn/cs2/live.stream/chunklist.m3u8")
    ),
    TvChannelItem(
        id = "angiang_sd_fpt",
        name = "An Giang TV",
        logoUrl = "file:///android_asset/logos/angiang.png",
        streamUrl = "https://luuchieu.truyenhinhso.vn/media/live/EC0F7C1B237EB60327827853/index.m3u8",
        groupTitle = "Đài Tỉnh Thành"
    ),
    TvChannelItem(
        id = "sctv2_hd",
        name = "SCTV2 HD",
        logoUrl = "file:///android_asset/logos/sctv2.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv2/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv3_hd",
        name = "SCTV3 HD",
        logoUrl = "file:///android_asset/logos/sctv3.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv3/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv4_hd",
        name = "SCTV4 HD",
        logoUrl = "file:///android_asset/logos/sctv4.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv4/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv6_hd",
        name = "SCTV6 HD",
        logoUrl = "file:///android_asset/logos/sctv6.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv6/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv7_hd",
        name = "SCTV7 HD",
        logoUrl = "file:///android_asset/logos/sctv7.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv7/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv9_hd",
        name = "SCTV9 HD",
        logoUrl = "file:///android_asset/logos/sctv9.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv9/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv11_hd",
        name = "SCTV11 HD",
        logoUrl = "file:///android_asset/logos/sctv11.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv11/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv12_hd",
        name = "SCTV12 HD",
        logoUrl = "file:///android_asset/logos/sctv12.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv12/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv13_hd",
        name = "SCTV13 HD",
        logoUrl = "file:///android_asset/logos/sctv13.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv13/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv14_hd",
        name = "SCTV14 HD",
        logoUrl = "file:///android_asset/logos/sctv14.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv14/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv16_hd",
        name = "SCTV16 HD",
        logoUrl = "file:///android_asset/logos/sctv16.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv16/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv18_hd",
        name = "SCTV18 HD",
        logoUrl = "file:///android_asset/logos/sctv18.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv18/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv19_hd",
        name = "SCTV19 HD",
        logoUrl = "file:///android_asset/logos/sctv19.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv19/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctv20_hd",
        name = "SCTV20 HD",
        logoUrl = "file:///android_asset/logos/sctv20.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctv20/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    ),
    TvChannelItem(
        id = "sctvpth_hd",
        name = "SCTV Phim Tổng Hợp HD",
        logoUrl = "file:///android_asset/logos/sctvpth.png",
        streamUrl = "https://vtvgolive-sctvdrm.vtvdigital.vn/manifest/sctvpth/master.m3u8",
        groupTitle = "Truyền Hình SCTV"
    )
)

private const val LAUNCHER_CLEAN_M3U_URL =
    "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/tv_channels_clean.m3u"
private const val LAUNCHER_CLEAN_M3U_CDN_FALLBACK =
    "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/tv_channels_clean.m3u"
private const val LAUNCHER_M3U_PREF = "duytv_launcher_m3u_cache"

private fun parseCleanM3uChannels(rawM3u: String): List<TvChannelItem> {
    val primaryMap = linkedMapOf<String, TvChannelItem>()
    val backupsMap = linkedMapOf<String, MutableList<String>>()
    val lines = rawM3u.lines().map { it.trim() }.filter { it.isNotEmpty() }
    var pendingMeta: String? = null
    for (line in lines) {
        if (line.startsWith("#EXTINF", ignoreCase = true)) {
            pendingMeta = line
        } else if (!line.startsWith("#") && pendingMeta != null) {
            val meta = pendingMeta
            pendingMeta = null
            val rawId = Regex("""tvg-id="([^"]+)"""").find(meta)?.groupValues?.getOrNull(1).orEmpty()
            val name = Regex("""tvg-name="([^"]+)"""").find(meta)?.groupValues?.getOrNull(1)
                ?: meta.substringAfterLast(",", "").trim()
            val logo = Regex("""tvg-logo="([^"]+)"""").find(meta)?.groupValues?.getOrNull(1).orEmpty()
            val group = Regex("""group-title="([^"]+)"""").find(meta)?.groupValues?.getOrNull(1) ?: "Truyền Hình"
            if (name.isBlank()) continue
            val isBackup = rawId.endsWith("_bk") || name.contains("(Dự Phòng)", ignoreCase = true)
            val baseId = rawId.removeSuffix("_bk").ifBlank { name.lowercase().replace(Regex("[^a-z0-9]+"), "_") }
            if (isBackup) {
                backupsMap.getOrPut(baseId) { mutableListOf() }.add(line)
            } else {
                val fallbackLogo = DEFAULT_TV_CHANNELS.firstOrNull {
                    it.id == baseId || it.name.equals(name, ignoreCase = true)
                }?.logoUrl.orEmpty()
                primaryMap[baseId] = TvChannelItem(
                    id = baseId,
                    name = name,
                    logoUrl = ChannelLogoResolver.resolveEffectiveLogo(baseId, name, fallbackLogo.ifBlank { logo }),
                    streamUrl = line,
                    groupTitle = group
                )
            }
        }
    }
    if (primaryMap.isEmpty()) return emptyList()
    return primaryMap.values.map { ch ->
        val bks = backupsMap[ch.id].orEmpty()
        if (bks.isNotEmpty()) ch.copy(backupUrls = bks) else ch
    }
}

private fun loadCachedLauncherChannels(context: Context): List<TvChannelItem> {
    val cached = context.getSharedPreferences(LAUNCHER_M3U_PREF, Context.MODE_PRIVATE)
        .getString("raw_m3u", null)
    if (!cached.isNullOrBlank()) {
        val parsed = parseCleanM3uChannels(cached)
        if (parsed.isNotEmpty()) return parsed
    }
    return DEFAULT_TV_CHANNELS
}

private fun fetchAndCacheLauncherChannels(context: Context): List<TvChannelItem>? {
    for (url in listOf(LAUNCHER_CLEAN_M3U_URL, LAUNCHER_CLEAN_M3U_CDN_FALLBACK)) {
        try {
            val conn = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", "DuyTV-Launcher/1.1.4")
            if (conn.responseCode in 200..299) {
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val parsed = parseCleanM3uChannels(raw)
                if (parsed.isNotEmpty()) {
                    context.getSharedPreferences(LAUNCHER_M3U_PREF, Context.MODE_PRIVATE)
                        .edit()
                        .putString("raw_m3u", raw)
                        .apply()
                    return parsed
                }
            } else {
                conn.disconnect()
            }
        } catch (_: Exception) {}
    }
    return null
}

/**
 * Tách riêng Header Đồng hồ & Lịch Âm Dương để chỉ recompose 1 lần mỗi phút,
 * triệt tiêu hoàn toàn hiện tượng giật khung hình (Janky Frames) trên toàn bộ màn hình chính.
 */
@Composable
private fun SeasonalParticleOverlay(
    kind: LunarCalendar.SeasonalParticleKind,
    modifier: Modifier = Modifier
) {
    if (kind == LunarCalendar.SeasonalParticleKind.NONE) return
    val transition = rememberInfiniteTransition(label = "seasonal_particles")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "particle_phase"
    )
    val particleColor = when (kind) {
        LunarCalendar.SeasonalParticleKind.SNOW -> Color(0xFFE0F2FE)
        LunarCalendar.SeasonalParticleKind.BLOSSOM -> Color(0xFFFDE047)
        LunarCalendar.SeasonalParticleKind.SUN_MOTE -> Color(0xFF7DD3FC)
        LunarCalendar.SeasonalParticleKind.LEAF -> Color(0xFFFBBF24)
        LunarCalendar.SeasonalParticleKind.NONE -> Color.Transparent
    }
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val count = 16
        for (i in 0 until count) {
            val seed = (i * 73 + 19) % 100
            val speedMul = 0.7f + (seed % 5) * 0.15f
            val baseX = ((i + 0.5f) / count.toFloat()) * w
            val drift = kotlin.math.sin((phase * 6.283f + i) * 1.2f) * (w * 0.025f)
            val yNorm = (phase * speedMul + (seed / 100f)) % 1f
            val x = (baseX + drift).coerceIn(0f, w)
            val y = yNorm * h
            val radius = (3.5f + (seed % 4) * 1.8f)
            val alpha = if (kind == LunarCalendar.SeasonalParticleKind.SUN_MOTE) 0.18f else 0.36f
            drawCircle(
                color = particleColor.copy(alpha = alpha),
                radius = radius,
                center = androidx.compose.ui.geometry.Offset(x, y)
            )
        }
    }
}

private val CRYSTAL_TEXT_SHADOW = Shadow(
    color = Color(0xB8000000),
    offset = Offset(0f, 1.5f),
    blurRadius = 6f
)

private val CRYSTAL_GLASS_IDLE_BG = Brush.verticalGradient(
    colors = listOf(Color(0x46FFFFFF), Color(0x200C1628), Color(0x3608101E))
)

private val CRYSTAL_GLASS_FOCUS_BG = Brush.verticalGradient(
    colors = listOf(Color(0x7038BDF8), Color(0x5A1E3A8A))
)

private val CRYSTAL_GLASS_LIVE_BG = Brush.verticalGradient(
    colors = listOf(Color(0x52EF4444), Color(0x3A1E1B2E))
)

private val CRYSTAL_GLASS_IDLE_BORDER = Brush.verticalGradient(
    colors = listOf(Color(0x88FFFFFF), Color(0x22FFFFFF))
)

private val CRYSTAL_GLASS_FOCUS_BORDER = Brush.verticalGradient(
    colors = listOf(Color.White, Color(0xFF7DD3FC))
)

@Composable
private fun ClockAndCalendarHeader(
    seasonalTheme: LunarCalendar.SeasonalThemeSpec,
    modifier: Modifier = Modifier
) {
    var currentTimeString by remember { mutableStateOf(SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())) }
    var solarDateString by remember { mutableStateOf(LunarCalendar.getTodaySolarString()) }
    var lunarDateString by remember { mutableStateOf(LunarCalendar.getTodayLunarString()) }
    var greetingString by remember { mutableStateOf(LunarCalendar.getGreetingString()) }

    LaunchedEffect(Unit) {
        while (true) {
            val now = Date()
            currentTimeString = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
            solarDateString = LunarCalendar.getTodaySolarString()
            lunarDateString = LunarCalendar.getTodayLunarString()
            greetingString = LunarCalendar.getGreetingString()
            val delayMs = (60_000L - (System.currentTimeMillis() % 60_000L)).coerceAtLeast(1_000L)
            delay(delayMs)
        }
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "DUY",
                    color = Color(0xFFE50914),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp
                )
                Text(
                    text = "TV",
                    color = Color(0xFF38BDF8),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = 1.sp
                )
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(seasonalTheme.accentHex).copy(alpha = 0.2f))
                        .border(0.8.dp, Color(seasonalTheme.accentHex), RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (seasonalTheme.effectiveSeason == LunarCalendar.SeasonMode.OFF) {
                            "4K CINEMA"
                        } else {
                            seasonalTheme.badgeText
                        },
                        color = Color(seasonalTheme.accentHex),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp
                    )
                }
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = seasonalTheme.greetingHint?.let { "$greetingString · $it" } ?: greetingString,
                color = Color.White.copy(alpha = 0.90f),
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
            )
        }

        Box(
            modifier = Modifier
                .width(1.dp)
                .height(40.dp)
                .background(Color(0x55FFFFFF))
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = currentTimeString,
                color = Color.White,
                fontSize = 44.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-1).sp,
                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column {
                Text(
                    text = solarDateString,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = lunarDateString,
                    color = Color(0xFFFDE047),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    // Smart Seasonal + Daily Bing 4K Wallpaper Engine + Offline RGB_565 Fallback
    val wallpapers = remember { listOf(R.drawable.wallpaper_default, R.drawable.wallpaper_alt) }
    val isLowRamDevice = remember(context) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)
        val totalRamMb = if (mi.totalMem > 0) mi.totalMem / (1024 * 1024) else 2048L
        am?.isLowRamDevice == true || totalRamMb <= 2400L
    }
    val wallpaperDecodeSize = remember { Size(1920, 1080) }
    var wallpaperCatalog by remember { mutableStateOf(SmartWallpaperEngine.loadCachedCatalog(context)) }
    var dailyBingWallpapers by remember { mutableStateOf(SmartWallpaperEngine.loadCachedBingDaily(context)) }
    var rotateInterval by remember { mutableStateOf(SmartWallpaperEngine.getRotateInterval(context)) }
    var wallpaperSourceMode by remember { mutableStateOf(SmartWallpaperEngine.getSourceMode(context)) }
    var currentHour by remember { mutableIntStateOf(java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)) }
    var currentDayOfYear by remember { mutableIntStateOf(java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR)) }
    var currentYear by remember { mutableIntStateOf(java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)) }
    var isLauncherResumed by remember { mutableStateOf(true) }
    var lastAutoRamCleanMs by remember { mutableLongStateOf(0L) }
    var currentWallpaperIndex by remember { mutableIntStateOf(0) }
    var seasonalMode by remember {
        mutableStateOf(
            LunarCalendar.SeasonMode.fromKey(
                context.getSharedPreferences(LAUNCHER_M3U_PREF, Context.MODE_PRIVATE)
                    .getString("seasonal_mode", LunarCalendar.SeasonMode.AUTO.key)
            )
        )
    }
    val seasonalTheme = remember(seasonalMode, currentDayOfYear, currentYear) { LunarCalendar.getSeasonalTheme(seasonalMode) }
    val activeWallpaperPlaylist = remember(
        seasonalTheme.effectiveSeason,
        currentHour,
        wallpaperCatalog,
        wallpaperSourceMode,
        dailyBingWallpapers
    ) {
        SmartWallpaperEngine.resolveActivePlaylist(
            effectiveSeason = seasonalTheme.effectiveSeason,
            hourOfDay = currentHour,
            catalog = wallpaperCatalog,
            sourceMode = wallpaperSourceMode,
            dailyBingItems = dailyBingWallpapers
        )
    }
    LaunchedEffect(seasonalTheme.effectiveSeason, wallpaperSourceMode, rotateInterval, currentDayOfYear, activeWallpaperPlaylist.size) {
        currentWallpaperIndex = if (rotateInterval == WallpaperRotateInterval.DAILY) {
            SmartWallpaperEngine.selectDeterministicDailyIndex(
                year = currentYear,
                dayOfYear = currentDayOfYear,
                playlistSize = activeWallpaperPlaylist.size,
                sourceMode = wallpaperSourceMode
            )
        } else {
            0
        }
    }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val rawKey = intent?.getStringExtra("season_mode") ?: return
                val synced = LunarCalendar.SeasonMode.fromKey(rawKey)
                if (synced != seasonalMode) {
                    seasonalMode = synced
                    context.getSharedPreferences(LAUNCHER_M3U_PREF, Context.MODE_PRIVATE)
                        .edit()
                        .putString("seasonal_mode", synced.key)
                        .apply()
                }
            }
        }
        val filter = IntentFilter("com.duytv.ACTION_SEASON_SYNC")
        try {
            androidx.core.content.ContextCompat.registerReceiver(
                context,
                receiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
            )
        } catch (_: Exception) {}
        onDispose {
            try { context.unregisterReceiver(receiver) } catch (_: Exception) {}
        }
    }

    // Apps & Sports & Live TV state
    var tvChannels by remember { mutableStateOf(loadCachedLauncherChannels(context)) }
    var apps by remember { mutableStateOf<List<AppItem>>(emptyList()) }
    var matches by remember { mutableStateOf<List<LauncherMatchItem>>(emptyList()) }
    var isSyncingMatches by remember { mutableStateOf(false) }

    var focusedChannel by remember { mutableStateOf<TvChannelItem?>(tvChannels.firstOrNull()) }
    var focusedMatch by remember { mutableStateOf<LauncherMatchItem?>(null) }
    var focusedApp by remember { mutableStateOf<AppItem?>(null) }
    var focusedRowType by remember { mutableStateOf(FocusedRowType.CHANNEL) }
    var layoutMode by remember { mutableStateOf(LauncherDesignEngine.getLayoutMode(context)) }

    var appToManage by remember { mutableStateOf<AppItem?>(null) }
    var showVisibilityManagerDialog by remember { mutableStateOf(false) }
    var launcherUpdateInfo by remember { mutableStateOf<LauncherVersionInfo?>(null) }
    var showLauncherUpdateDialog by remember { mutableStateOf(false) }

    // Tiện ích nâng cao: Bộ nhớ RAM thực tế, Kênh vừa xem gần nhất, Hẹn giờ tắt TV, Bấm số chọn kênh
    var freeRamMb by remember { mutableIntStateOf(getAvailableRamMb(context)) }
    var lastWatchedId by remember { mutableStateOf(getLastWatchedId(context)) }
    var lastWatchedName by remember { mutableStateOf(getLastWatchedName(context)) }
    var sleepTimerMinutes by remember { mutableIntStateOf(0) }
    var isNightScreenOff by remember { mutableStateOf(false) }
    var numberInputBuffer by remember { mutableStateOf("") }
    var numberInputJob by remember { mutableStateOf<Job?>(null) }

    val channelsListState = rememberLazyListState()
    val matchesListState = rememberLazyListState()
    val appsListState = rememberLazyListState()

    fun triggerRamCleanup(showToast: Boolean) {
        scope.launch(Dispatchers.IO) {
            val (freed, afterMb) = cleanBackgroundRam(context)
            withContext(Dispatchers.Main) {
                freeRamMb = afterMb
                if (showToast) {
                    Toast.makeText(
                        context,
                        "🚀 Đã dọn RAM ngầm (+${freed} MB) • Trống khả dụng: $afterMb MB",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    fun cycleSleepTimer() {
        val next = when (sleepTimerMinutes) {
            0 -> 30
            30 -> 60
            60 -> 90
            90 -> 120
            else -> 0
        }
        sleepTimerMinutes = next
        val msg = if (next > 0) {
            "⏱️ Đã bật hẹn giờ nghỉ Tivi sau $next phút"
        } else {
            "⏱️ Đã tắt hẹn giờ nghỉ Tivi"
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    fun handleChannelNumberDigit(digit: Int) {
        val nextBuf = if (numberInputBuffer.length >= 2) "$digit" else "$numberInputBuffer$digit"
        numberInputBuffer = nextBuf
        numberInputJob?.cancel()
        numberInputJob = scope.launch {
            delay(1050L)
            val chNum = numberInputBuffer.toIntOrNull()
            numberInputBuffer = ""
            if (chNum != null && chNum in 1..tvChannels.size) {
                val targetCh = tvChannels[chNum - 1]
                lastWatchedId = targetCh.id
                lastWatchedName = targetCh.name
                launchTvChannel(context, targetCh)
            } else if (chNum != null) {
                Toast.makeText(
                    context,
                    "Chỉ hỗ trợ kênh số 1 đến ${tvChannels.size}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun reloadAppsAsync() {
        scope.launch(Dispatchers.IO) {
            val loaded = AppRepository.getInstalledApps(context)
            withContext(Dispatchers.Main) {
                apps = loaded
                if (focusedApp == null || !loaded.any { it.packageName == focusedApp?.packageName }) {
                    focusedApp = loaded.firstOrNull()
                }
            }
        }
    }

    fun reloadSportsAsync(showToast: Boolean = false) {
        scope.launch {
            if (matches.isEmpty()) {
                val cached = withContext(Dispatchers.IO) { SportsRepository.getCachedMatches(context) }
                if (cached.isNotEmpty()) {
                    matches = cached
                    if (focusedMatch == null) focusedMatch = cached.firstOrNull()
                }
            }
            isSyncingMatches = true
            val fresh = SportsRepository.fetchLatestMatches(context)
            isSyncingMatches = false
            if (fresh.isNotEmpty()) {
                matches = fresh
                if (focusedMatch == null) focusedMatch = fresh.firstOrNull()
                if (showToast) {
                    Toast.makeText(context, "⚽ Đã cập nhật ${fresh.size} trận bóng đá mới nhất", Toast.LENGTH_SHORT).show()
                }
            } else if (showToast) {
                Toast.makeText(context, "⚽ Đang dùng lịch bóng đá đã lưu (${matches.size} trận)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Tự động đồng bộ danh sách kênh TV sạch + Bộ sưu tập 40 hình nền theo mùa & Bing Daily từ GitHub + kiểm tra OTA
    LaunchedEffect(Unit) {
        val synced = withContext(Dispatchers.IO) { fetchAndCacheLauncherChannels(context) }
        if (!synced.isNullOrEmpty()) {
            tvChannels = synced
            if (focusedChannel == null) focusedChannel = synced.firstOrNull()
        }
        val remoteWallpapers = withContext(Dispatchers.IO) { SmartWallpaperEngine.fetchRemoteCatalog(context) }
        if (!remoteWallpapers.isNullOrEmpty()) {
            wallpaperCatalog = remoteWallpapers
        }
        val freshBing = withContext(Dispatchers.IO) { SmartWallpaperEngine.fetchBingDailyWallpapers(context) }
        if (freshBing.isNotEmpty()) {
            dailyBingWallpapers = freshBing
        }
        val remoteVer = LauncherUpdateManager.checkForUpdate()
        if (remoteVer != null && remoteVer.versionCode > LauncherUpdateManager.getCurrentVersionCode(context)) {
            launcherUpdateInfo = remoteVer
        }
    }

    // Tự động xoay đổi hình nền theo mùa / theo ngày + preload sẵn ảnh tiếp theo (tạm dừng 0% CPU khi TV nghỉ hoặc mở app khác)
    LaunchedEffect(activeWallpaperPlaylist, rotateInterval, isNightScreenOff, isLauncherResumed, wallpaperDecodeSize) {
        if (!isLauncherResumed || isNightScreenOff || rotateInterval == WallpaperRotateInterval.OFF || activeWallpaperPlaylist.size <= 1) {
            return@LaunchedEffect
        }
        while (true) {
            if (rotateInterval == WallpaperRotateInterval.DAILY) {
                delay(60_000L)
                val cal = java.util.Calendar.getInstance()
                val newDay = cal.get(java.util.Calendar.DAY_OF_YEAR)
                val newYear = cal.get(java.util.Calendar.YEAR)
                currentHour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                if (newDay != currentDayOfYear || newYear != currentYear) {
                    currentDayOfYear = newDay
                    currentYear = newYear
                    val freshBing = withContext(Dispatchers.IO) { SmartWallpaperEngine.fetchBingDailyWallpapers(context, forceRefresh = true) }
                    if (freshBing.isNotEmpty()) dailyBingWallpapers = freshBing
                }
                continue
            }
            val nextIdx = (currentWallpaperIndex + 1) % activeWallpaperPlaylist.size
            val nextItem = activeWallpaperPlaylist[nextIdx]
            try {
                context.imageLoader.enqueue(
                    ImageRequest.Builder(context)
                        .data(nextItem.url)
                        .size(wallpaperDecodeSize)
                        .bitmapConfig(Bitmap.Config.ARGB_8888)
                        .allowHardware(false)
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .memoryCachePolicy(CachePolicy.ENABLED)
                        .build()
                )
            } catch (_: Exception) {}
            delay(rotateInterval.intervalMs)
            val cal = java.util.Calendar.getInstance()
            currentHour = cal.get(java.util.Calendar.HOUR_OF_DAY)
            currentDayOfYear = cal.get(java.util.Calendar.DAY_OF_YEAR)
            currentYear = cal.get(java.util.Calendar.YEAR)
            currentWallpaperIndex = (currentWallpaperIndex + 1) % activeWallpaperPlaylist.size
        }
    }

    // Định kỳ mỗi 30 giây lọc bỏ trận đã hết giờ (chỉ chạy khi Launcher đang hiện trên màn hình)
    LaunchedEffect(isLauncherResumed, isNightScreenOff) {
        if (!isLauncherResumed || isNightScreenOff) return@LaunchedEffect
        while (true) {
            delay(30_000L)
            if (matches.isNotEmpty()) {
                val filtered = SportsRepository.filterAndSortActiveMatches(matches)
                if (filtered.size != matches.size || filtered.map { it.id } != matches.map { it.id }) {
                    matches = filtered
                }
            }
        }
    }

    // Initial load & periodic auto-refresh of football schedule (tạm dừng khi ở nền)
    LaunchedEffect(Unit) {
        reloadAppsAsync()
        reloadSportsAsync(showToast = false)
    }
    LaunchedEffect(isLauncherResumed, isNightScreenOff) {
        if (!isLauncherResumed || isNightScreenOff) return@LaunchedEffect
        while (true) {
            delay(180_000L) // Tự động cập nhật lịch bóng đá mỗi 3 phút khi đang mở màn hình chính
            reloadSportsAsync(showToast = false)
        }
    }

    // Lifecycle observer: làm mới ngày/giờ, ứng dụng & chỉ dọn RAM tự động khi bộ nhớ thực sự thấp (<280MB, cách nhau >=5 phút)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                isLauncherResumed = true
                val cal = java.util.Calendar.getInstance()
                currentHour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val newDay = cal.get(java.util.Calendar.DAY_OF_YEAR)
                if (newDay != currentDayOfYear) {
                    currentDayOfYear = newDay
                    currentYear = cal.get(java.util.Calendar.YEAR)
                    scope.launch(Dispatchers.IO) {
                        val freshBing = SmartWallpaperEngine.fetchBingDailyWallpapers(context)
                        if (freshBing.isNotEmpty()) {
                            withContext(Dispatchers.Main) { dailyBingWallpapers = freshBing }
                        }
                    }
                }
                lastWatchedId = getLastWatchedId(context)
                lastWatchedName = getLastWatchedName(context)
                val availNow = getAvailableRamMb(context)
                freeRamMb = availNow
                val nowMs = System.currentTimeMillis()
                if (availNow < 280 && (nowMs - lastAutoRamCleanMs) > 300_000L) {
                    lastAutoRamCleanMs = nowMs
                    triggerRamCleanup(showToast = false)
                }
                reloadAppsAsync()
                reloadSportsAsync(showToast = false)
            } else if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                isLauncherResumed = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // BroadcastReceiver cho Package thay đổi + Khi màn hình Tivi bật sáng (ACTION_SCREEN_ON) + Khi có mạng sau khi khởi động
    DisposableEffect(context) {
        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_FULLY_REMOVED)
            addDataScheme("package")
        }
        val pkgReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                reloadAppsAsync()
            }
        }

        val powerFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        val powerReceiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                val act = intent?.action
                if (act == Intent.ACTION_SCREEN_OFF) {
                    isLauncherResumed = false
                    return
                }
                val cal = java.util.Calendar.getInstance()
                currentHour = cal.get(java.util.Calendar.HOUR_OF_DAY)
                val newDay = cal.get(java.util.Calendar.DAY_OF_YEAR)
                val dayChanged = newDay != currentDayOfYear
                currentDayOfYear = newDay
                currentYear = cal.get(java.util.Calendar.YEAR)
                if (act == Intent.ACTION_DATE_CHANGED || act == Intent.ACTION_TIME_CHANGED || dayChanged) {
                    scope.launch(Dispatchers.IO) {
                        val freshBing = SmartWallpaperEngine.fetchBingDailyWallpapers(context, forceRefresh = dayChanged)
                        if (freshBing.isNotEmpty()) {
                            withContext(Dispatchers.Main) { dailyBingWallpapers = freshBing }
                        }
                    }
                    if (act == Intent.ACTION_DATE_CHANGED || act == Intent.ACTION_TIME_CHANGED) return
                }
                isLauncherResumed = true
                reloadSportsAsync(showToast = false)
                reloadAppsAsync()
            }
        }

        context.registerReceiver(pkgReceiver, pkgFilter)
        context.registerReceiver(powerReceiver, powerFilter)

        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val netCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                reloadSportsAsync(showToast = false)
            }
        }
        try {
            cm?.registerDefaultNetworkCallback(netCallback)
        } catch (_: Exception) {}

        onDispose {
            try { context.unregisterReceiver(pkgReceiver) } catch (_: Exception) {}
            try { context.unregisterReceiver(powerReceiver) } catch (_: Exception) {}
            try { cm?.unregisterNetworkCallback(netCallback) } catch (_: Exception) {}
        }
    }

    val initialFocusRequester = remember { FocusRequester() }

    LaunchedEffect(apps.size) {
        if (apps.isNotEmpty() && focusedRowType != FocusedRowType.APP) {
            try { appsListState.scrollToItem(0) } catch (_: Exception) {}
        }
    }

    LaunchedEffect(Unit) {
        delay(180)
        try {
            initialFocusRequester.requestFocus()
        } catch (_: Exception) {}
    }

    val safeWallpaperIndex = if (activeWallpaperPlaylist.isNotEmpty()) {
        currentWallpaperIndex % activeWallpaperPlaylist.size
    } else 0
    val activeWallpaperItem = activeWallpaperPlaylist.getOrNull(safeWallpaperIndex)
    val offlineFallbackRes = wallpapers[safeWallpaperIndex % wallpapers.size]

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                if (isNightScreenOff) {
                    if (event.type == KeyEventType.KeyDown) {
                        isNightScreenOff = false
                    }
                    return@onPreviewKeyEvent true
                }
                if (appToManage != null || showVisibilityManagerDialog) {
                    return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                    val code = event.nativeKeyEvent.keyCode
                    val digit = extractDigitFromKeyCode(code)
                    if (digit != null) {
                        handleChannelNumberDigit(digit)
                        return@onPreviewKeyEvent true
                    }
                    when (code) {
                        KeyEvent.KEYCODE_PROG_RED -> {
                            triggerRamCleanup(showToast = true)
                            return@onPreviewKeyEvent true
                        }
                        KeyEvent.KEYCODE_PROG_GREEN -> {
                            showVisibilityManagerDialog = true
                            return@onPreviewKeyEvent true
                        }
                        KeyEvent.KEYCODE_PROG_YELLOW -> {
                            reloadSportsAsync(showToast = true)
                            return@onPreviewKeyEvent true
                        }
                        KeyEvent.KEYCODE_PROG_BLUE -> {
                            resumeLastWatched(context)
                            return@onPreviewKeyEvent true
                        }
                    }
                }
                false
            }
    ) {
        // === FULLSCREEN SMART SEASONAL & DAILY 4K WALLPAPER (CROSSFADE 700ms + ADAPTIVE FHD/HD + RGB_565 + OFFLINE SAFE) ===
        Crossfade(
            targetState = activeWallpaperItem,
            animationSpec = tween(durationMillis = 700),
            label = "smartSeasonalWallpaper"
        ) { wpItem ->
            val req = remember(wpItem?.url, offlineFallbackRes, context, wallpaperDecodeSize) {
                ImageRequest.Builder(context)
                    .data(wpItem?.url ?: offlineFallbackRes)
                    .placeholder(offlineFallbackRes)
                    .error(offlineFallbackRes)
                    .fallback(offlineFallbackRes)
                    .size(wallpaperDecodeSize)
                    .bitmapConfig(Bitmap.Config.ARGB_8888)
                    .allowHardware(false)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .crossfade(false)
                    .build()
            }
            AsyncImage(
                model = req,
                contentDescription = wpItem?.title ?: "Wallpaper",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        val spotlightSpec: AmbientSpotlightSpec = remember(focusedRowType, focusedChannel, focusedMatch, focusedApp, tvChannels, matches, apps) {
            when (focusedRowType) {
                FocusedRowType.CHANNEL -> {
                    val ch = focusedChannel ?: tvChannels.firstOrNull()
                    if (ch != null) {
                        val idx = tvChannels.indexOfFirst { it.id == ch.id }.coerceAtLeast(0)
                        LauncherDesignEngine.resolveChannelSpotlight(ch, idx)
                    } else {
                        AmbientSpotlightSpec("DUYTV 4K CINEMA", "Sẵn sàng giải trí", "Chọn kênh truyền hình hoặc bấm nút giọng nói trên remote", "▶ KHÁM PHÁ", 0x5538BDF8L, 0xFF38BDF8L)
                    }
                }
                FocusedRowType.FOOTBALL -> {
                    val m = focusedMatch ?: matches.firstOrNull()
                    if (m != null) LauncherDesignEngine.resolveMatchSpotlight(m)
                    else AmbientSpotlightSpec("BÓNG ĐÁ TRỰC TIẾP", "Lịch thi đấu hôm nay", "Tự động đồng bộ từ 6 nguồn thể thao HD", "⚽ TẢI LỊCH", 0x661D4ED8L, 0xFFFBBF24L)
                }
                FocusedRowType.APP -> {
                    val a = focusedApp ?: apps.firstOrNull()
                    if (a != null) LauncherDesignEngine.resolveAppSpotlight(a)
                    else AmbientSpotlightSpec("ỨNG DỤNG PHÒNG KHÁCH", "DuyTV Universal", "Giải trí 4K, truyền hình và trợ lý giọng nói AI", "▶ MỞ NGAY", 0x66E50914L, 0xFF38BDF8L)
                }
            }
        }

        // Crystal Daylight Cinema Scrim (giữ 85-90% ảnh nền 4K sáng trong trẻo, không phủ đỏ/đen u ám)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.00f to Color(0x4D040914),
                            0.20f to Color.Transparent,
                            0.52f to Color.Transparent,
                            0.76f to Color(0x38060C1A),
                            1.00f to Color(0x7A060C1A)
                        )
                    )
                )
        )

        if (isLauncherResumed && !isLowRamDevice && !isNightScreenOff && seasonalTheme.particleKind != LunarCalendar.SeasonalParticleKind.NONE) {
            SeasonalParticleOverlay(kind = seasonalTheme.particleKind)
        }

        // === TOP-LEFT: BRANDING + CLOCK & DUAL CALENDAR (ISOLATED RECOMPOSITION) ===
        ClockAndCalendarHeader(
            seasonalTheme = seasonalTheme,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 16.dp, top = 14.dp)
        )

        // === TOP-RIGHT: LIQUID GLASS ACTION CAPSULE (CÓ NÚT ĐỔI 3 KIỂU GIAO DIỆN) ===
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(end = 16.dp, top = 16.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(CRYSTAL_GLASS_IDLE_BG)
                .border(
                    width = 1.dp,
                    brush = CRYSTAL_GLASS_IDLE_BORDER,
                    shape = RoundedCornerShape(24.dp)
                )
                .padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            TopBarIconButton(
                icon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ViewQuilt,
                        contentDescription = "Đổi kiểu giao diện Launcher",
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    val nextMode = layoutMode.next()
                    layoutMode = nextMode
                    LauncherDesignEngine.saveLayoutMode(context, nextMode)
                    Toast.makeText(context, "🎨 Kiểu màn hình: ${nextMode.label} (${nextMode.tagline})", Toast.LENGTH_SHORT).show()
                }
            )

            TopBarIconButton(
                icon = {
                    Icon(
                        imageVector = Icons.Default.Visibility,
                        contentDescription = "Quản lý Ẩn/Hiện App",
                        tint = Color(0xFF34D399),
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    showVisibilityManagerDialog = true
                }
            )

            TopBarIconButton(
                icon = {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Cập nhật Lịch Bóng Đá & Dọn RAM",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    triggerRamCleanup(showToast = true)
                    reloadAppsAsync()
                    reloadSportsAsync(showToast = true)
                }
            )

            TopBarIconButton(
                icon = {
                    Icon(
                        imageVector = Icons.Default.AutoAwesome,
                        contentDescription = "Đổi giao diện theo mùa",
                        tint = Color(seasonalTheme.accentHex),
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    val allModes = LunarCalendar.SeasonMode.values()
                    val next = allModes[(seasonalMode.ordinal + 1) % allModes.size]
                    seasonalMode = next
                    context.getSharedPreferences(LAUNCHER_M3U_PREF, Context.MODE_PRIVATE)
                        .edit()
                        .putString("seasonal_mode", next.key)
                        .apply()
                    try {
                        context.sendBroadcast(
                            Intent("com.duytv.ACTION_SEASON_SYNC")
                                .setPackage("com.duytv.app")
                                .putExtra("season_mode", next.key)
                        )
                    } catch (_: Exception) {}
                    val preview = LunarCalendar.getSeasonalTheme(next)
                    Toast.makeText(
                        context,
                        "Giao diện mùa: ${next.label} (${preview.badgeText})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )

            TopBarIconButton(
                icon = {
                    Icon(
                        imageVector = Icons.Default.Image,
                        contentDescription = "Đổi hình nền thông minh theo mùa",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    if (activeWallpaperPlaylist.isNotEmpty()) {
                        val nextIdx = (safeWallpaperIndex + 1) % activeWallpaperPlaylist.size
                        currentWallpaperIndex = nextIdx
                        val nextWp = activeWallpaperPlaylist[nextIdx]
                        Toast.makeText(
                            context,
                            "🖼️ ${nextWp.title} (${nextIdx + 1}/${activeWallpaperPlaylist.size}) · ${rotateInterval.shortLabel}",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        currentWallpaperIndex = (currentWallpaperIndex + 1) % wallpapers.size
                    }
                }
            )

            TopBarIconButton(
                icon = {
                    val hasOta = launcherUpdateInfo != null
                    Icon(
                        imageVector = Icons.Default.SystemUpdate,
                        contentDescription = "Cập nhật DuyLauncher",
                        tint = if (hasOta) Color(0xFF00E676) else Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    showLauncherUpdateDialog = true
                }
            )

            TopBarIconButton(
                icon = {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Cài đặt TV",
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                },
                onClick = {
                    try {
                        val intent = Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            )
        }

        // === SMART WALLPAPER SOURCE & AUTO-ROTATE PILLS (CHỌN NGUỒN MÙA/BING HÀNG NGÀY + CHU KỲ THEO NGÀY/1p/3p/10p/TẮT) ===
        if (activeWallpaperItem != null && layoutMode != LauncherLayoutMode.FAMILY_SENIOR) {
            val srcPillInteraction = remember { MutableInteractionSource() }
            val srcPillFocused by srcPillInteraction.collectIsFocusedAsState()
            val wpPillInteraction = remember { MutableInteractionSource() }
            val wpPillFocused by wpPillInteraction.collectIsFocusedAsState()
            val wpPillShape = RoundedCornerShape(16.dp)
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 16.dp, top = 62.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .clip(wpPillShape)
                        .background(if (srcPillFocused) Color(0x880F766E) else Color(0x300B1324))
                        .border(
                            width = if (srcPillFocused) 1.5.dp else 0.8.dp,
                            color = if (srcPillFocused) Color(0xFF5EEAD4) else Color(0x66FFFFFF),
                            shape = wpPillShape
                        )
                        .onPreviewKeyEvent { ev ->
                            if (isTvOkKey(ev.nativeKeyEvent.keyCode)) {
                                if (ev.type == KeyEventType.KeyUp) {
                                    val nextSrc = wallpaperSourceMode.next()
                                    wallpaperSourceMode = nextSrc
                                    SmartWallpaperEngine.saveSourceMode(context, nextSrc)
                                    Toast.makeText(context, "🎨 Nguồn ảnh nền: ${nextSrc.shortLabel}", Toast.LENGTH_SHORT).show()
                                }
                                true
                            } else false
                        }
                        .clickable(interactionSource = srcPillInteraction, indication = null) {
                            val nextSrc = wallpaperSourceMode.next()
                            wallpaperSourceMode = nextSrc
                            SmartWallpaperEngine.saveSourceMode(context, nextSrc)
                            Toast.makeText(context, "🎨 Nguồn ảnh nền: ${nextSrc.shortLabel}", Toast.LENGTH_SHORT).show()
                        }
                        .focusable(interactionSource = srcPillInteraction)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "✨ ${wallpaperSourceMode.shortLabel}",
                        color = Color(0xFF7DD3FC),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(wpPillShape)
                        .background(if (wpPillFocused) Color(0x881E3A8A) else Color(0x300B1324))
                        .border(
                            width = if (wpPillFocused) 1.5.dp else 0.8.dp,
                            color = if (wpPillFocused) Color(0xFF7DD3FC) else Color(0x66FFFFFF),
                            shape = wpPillShape
                        )
                        .onPreviewKeyEvent { ev ->
                            if (isTvOkKey(ev.nativeKeyEvent.keyCode)) {
                                if (ev.type == KeyEventType.KeyUp) {
                                    val nextInt = rotateInterval.next()
                                    rotateInterval = nextInt
                                    SmartWallpaperEngine.saveRotateInterval(context, nextInt)
                                    Toast.makeText(context, "⏱️ Tự đổi hình nền: ${nextInt.shortLabel}", Toast.LENGTH_SHORT).show()
                                }
                                true
                            } else false
                        }
                        .clickable(interactionSource = wpPillInteraction, indication = null) {
                            val nextInt = rotateInterval.next()
                            rotateInterval = nextInt
                            SmartWallpaperEngine.saveRotateInterval(context, nextInt)
                            Toast.makeText(context, "⏱️ Tự đổi hình nền: ${nextInt.shortLabel}", Toast.LENGTH_SHORT).show()
                        }
                        .focusable(interactionSource = wpPillInteraction)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "🖼️ ${activeWallpaperItem.title}",
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "· ⏱ ${rotateInterval.shortLabel}",
                        color = Color(seasonalTheme.accentHex),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }

        // =========================================================================
        // 3 CHẾ ĐỘ GIAO DIỆN THIÊN TÀI: CINEMA GLASS | ZEN PHÒNG KHÁCH | GIA ĐÌNH
        // =========================================================================
        when (layoutMode) {
            LauncherLayoutMode.CINEMA_GLASS -> {
                // --- TOP-SHELF CINEMA SPOTLIGHT (APPLE tvOS 26 + DISPATCH) ---
                Column(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 16.dp, end = 16.dp, top = 76.dp)
                        .fillMaxWidth(0.74f),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0x6608101E))
                                .border(
                                    0.9.dp,
                                    Color(spotlightSpec.accentHex).copy(alpha = 0.85f),
                                    RoundedCornerShape(20.dp)
                                )
                                .padding(horizontal = 10.dp, vertical = 3.dp)
                        ) {
                            Text(
                                text = spotlightSpec.eyebrow,
                                color = Color(spotlightSpec.accentHex),
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Black,
                                letterSpacing = 0.7.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                            )
                        }
                        Text(
                            text = "· ${layoutMode.label}",
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = spotlightSpec.headline,
                        color = Color.White,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.5).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(CRYSTAL_GLASS_IDLE_BG)
                                .border(
                                    1.dp,
                                    CRYSTAL_GLASS_IDLE_BORDER,
                                    RoundedCornerShape(18.dp)
                                )
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = spotlightSpec.ctaLabel,
                                color = Color.White,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                            )
                        }
                        Text(
                            text = spotlightSpec.subtitle,
                            color = Color.White.copy(alpha = 0.92f),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                        )
                    }
                }

                // --- 3 HÀNG KÍNH NỔI FULL 100% CHIỀU NGANG MÀN HÌNH (EDGE-TO-EDGE) ---
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // HÀNG 1: TRUYỀN HÌNH TRỰC TIẾP
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 16.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF38BDF8))
                            )
                            Text(
                                text = "TRUYỀN HÌNH TRỰC TIẾP · ${tvChannels.size} KÊNH HD",
                                color = Color.White.copy(alpha = 0.92f),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.sp,
                                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                            )
                        }
                        LazyRow(
                            state = channelsListState,
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 3.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            itemsIndexed(tvChannels, key = { _, item -> item.id }) { index, ch ->
                                TvChannelCard(
                                    channel = ch,
                                    channelNumber = index + 1,
                                    isLastWatched = ch.id == lastWatchedId,
                                    focusRequester = if (index == 0) initialFocusRequester else null,
                                    onFocused = {
                                        focusedChannel = ch
                                        focusedRowType = FocusedRowType.CHANNEL
                                    },
                                    onClick = {
                                        lastWatchedId = ch.id
                                        lastWatchedName = ch.name
                                        launchTvChannel(context, ch)
                                    },
                                    onLongClick = {
                                        showVisibilityManagerDialog = true
                                    }
                                )
                            }
                        }
                    }

                    // HÀNG 2: BÓNG ĐÁ HÔM NAY
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 16.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFF59E0B))
                            )
                            Text(
                                text = if (matches.isNotEmpty()) "LỊCH BÓNG ĐÁ TRỰC TIẾP · ${matches.size} TRẬN" else "LỊCH BÓNG ĐÁ TRỰC TIẾP",
                                color = Color(0xFFFDE68A),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.sp,
                                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                            )
                        }
                        if (matches.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp)
                                    .height(74.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(CRYSTAL_GLASS_IDLE_BG)
                                    .border(
                                        1.dp,
                                        CRYSTAL_GLASS_IDLE_BORDER,
                                        RoundedCornerShape(16.dp)
                                    )
                                    .clickable { reloadSportsAsync(showToast = true) }
                                    .padding(horizontal = 18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (isSyncingMatches) {
                                        "⚽ Đang đồng bộ lịch thi đấu từ 6 nguồn thể thao HD..."
                                    } else {
                                        "⚽ Chưa có trận đang đá — Bấm [OK] để tải lịch mới nhất"
                                    },
                                    color = Color.White.copy(alpha = 0.88f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text("TẢI LẠI", color = Color(0xFFFBBF24), fontSize = 11.sp, fontWeight = FontWeight.Black)
                            }
                        } else {
                            LazyRow(
                                state = matchesListState,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                itemsIndexed(matches, key = { idx, item -> "${item.id}_$idx" }) { _, match ->
                                    FootballMatchCardItem(
                                        match = match,
                                        onFocused = {
                                            focusedMatch = match
                                            focusedRowType = FocusedRowType.FOOTBALL
                                        },
                                        onClick = { launchFootballMatch(context, match) },
                                        onLongClick = { showVisibilityManagerDialog = true }
                                    )
                                }
                            }
                        }
                    }

                    // HÀNG 3: SMART DOCK ỨNG DỤNG PHÒNG KHÁCH (FULL ĐỀU 2 BÊN MÀN HÌNH)
                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 16.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFF34D399))
                            )
                            Text(
                                text = "ỨNG DỤNG PHÒNG KHÁCH · GIỮ OK ĐỂ ẨN/QUẢN LÝ",
                                color = Color(0xFFA7F3D0),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 1.sp,
                                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                            )
                        }
                        if (apps.size + 1 <= 7) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                apps.forEach { app ->
                                    AppCardItem(
                                        app = app,
                                        focusRequester = null,
                                        widthModifier = Modifier.weight(1f),
                                        onFocused = {
                                            focusedApp = app
                                            focusedRowType = FocusedRowType.APP
                                        },
                                        onClick = { app.launch(context) },
                                        onLongClick = { appToManage = app }
                                    )
                                }
                                ManageAppsVisibilityCard(
                                    widthModifier = Modifier.weight(1f),
                                    onFocused = { focusedRowType = FocusedRowType.APP },
                                    onClick = { showVisibilityManagerDialog = true }
                                )
                            }
                        } else {
                            LazyRow(
                                state = appsListState,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 3.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                itemsIndexed(apps, key = { _, item -> item.id }) { _, app ->
                                    AppCardItem(
                                        app = app,
                                        focusRequester = null,
                                        onFocused = {
                                            focusedApp = app
                                            focusedRowType = FocusedRowType.APP
                                        },
                                        onClick = { app.launch(context) },
                                        onLongClick = { appToManage = app }
                                    )
                                }
                                item(key = "manage_app_visibility_card") {
                                    ManageAppsVisibilityCard(
                                        onFocused = { focusedRowType = FocusedRowType.APP },
                                        onClick = { showVisibilityManagerDialog = true }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            LauncherLayoutMode.ZEN_GALLERY -> {
                // --- CHẾ ĐỘ 2: ZEN PHÒNG KHÁCH (PROJECTIVY SIÊU THOÁNG + 1 THANH DOCK KÍNH ĐÁY) ---
                Column(
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 20.dp, bottom = 74.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0x990B1324))
                            .border(1.dp, Color(0x66FDE047), RoundedCornerShape(20.dp))
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "✨ KHÔNG GIAN PHÒNG KHÁCH · ${seasonalTheme.badgeText}",
                            color = Color(0xFFFDE047),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = 1.2.sp
                        )
                    }
                    Text(
                        text = LunarCalendar.getGreetingString(),
                        color = Color.White,
                        fontSize = 38.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.8).sp
                    )
                    val topMatch = matches.firstOrNull()
                    if (topMatch != null) {
                        Text(
                            text = "⚽ Trận nổi bật: ${topMatch.homeTeam} vs ${topMatch.awayTeam} (${topMatch.kickoffTime})",
                            color = Color(0xFFFDE68A),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Text(
                            text = "📺 Kênh gần nhất: $lastWatchedName · Bấm số 1–9 hoặc Mic để mở ngay",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 13.5.sp
                        )
                    }
                }

                // Thanh Floating Liquid Glass Dock duy nhất sát đáy (full đều 2 bên màn hình)
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = 18.dp, start = 16.dp, end = 16.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(CRYSTAL_GLASS_IDLE_BG)
                        .border(
                            1.2.dp,
                            CRYSTAL_GLASS_IDLE_BORDER,
                            RoundedCornerShape(24.dp)
                        )
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val zenDockApps = apps.take(4)
                    zenDockApps.forEachIndexed { idx, app ->
                        AppCardItem(
                            app = app,
                            focusRequester = if (idx == 0) initialFocusRequester else null,
                            widthModifier = Modifier.weight(1f),
                            onFocused = {
                                focusedApp = app
                                focusedRowType = FocusedRowType.APP
                            },
                            onClick = { app.launch(context) },
                            onLongClick = { appToManage = app }
                        )
                    }
                    ManageAppsVisibilityCard(
                        widthModifier = Modifier.weight(1f),
                        onFocused = { focusedRowType = FocusedRowType.APP },
                        onClick = { showVisibilityManagerDialog = true }
                    )
                }
            }

            LauncherLayoutMode.FAMILY_SENIOR -> {
                // --- CHẾ ĐỘ 3: GIA ĐÌNH / ÔNG BÀ (6 Ô KHỔNG LỒ DỄ BẤM) ---
                val famChannels = remember(tvChannels) { LauncherDesignEngine.selectFamilyChannels(tvChannels) }
                val duytvApp = remember(apps) { apps.firstOrNull { it.packageName == "com.duytv.app" } }
                val youtubeApp = remember(apps) {
                    apps.firstOrNull { it.packageName == "com.google.android.youtube.tv" || it.packageName.contains("youtube") }
                }
                val seniorTiles: List<Triple<String, String, () -> Unit>> = listOf(
                    Triple("🎬 DUYTV 4K", "Kho Phim Chiếu Rạp & TV", {
                        duytvApp?.launch(context) ?: resumeLastWatched(context)
                    }),
                    Triple("📺 ${famChannels.getOrNull(0)?.name ?: "VTV1 HD"}", "Thời Sự & Tin Tức", {
                        famChannels.getOrNull(0)?.let { launchTvChannel(context, it) } ?: resumeLastWatched(context)
                    }),
                    Triple("🎞️ ${(famChannels.getOrNull(1)?.name ?: "SCTV Phim").replace(" HD", "")}", "Phim Truyện Hấp Dẫn", {
                        famChannels.getOrNull(1)?.let { launchTvChannel(context, it) } ?: resumeLastWatched(context)
                    }),
                    Triple("⚽ BÓNG ĐÁ LIVE", matches.firstOrNull()?.let { "${it.homeTeam} vs ${it.awayTeam}" } ?: "Xem Trực Tiếp Bóng Đá", {
                        matches.firstOrNull()?.let { launchFootballMatch(context, it) } ?: reloadSportsAsync(showToast = true)
                    }),
                    Triple("▶ YOUTUBE", "Nhạc Bolero & Giải Trí", {
                        youtubeApp?.launch(context) ?: Toast.makeText(context, "Chưa cài YouTube TV", Toast.LENGTH_SHORT).show()
                    }),
                    Triple("🎨 ĐỔI GIAO DIỆN", "Quay lại Cinema Glass", {
                        layoutMode = LauncherLayoutMode.CINEMA_GLASS
                        LauncherDesignEngine.saveLayoutMode(context, LauncherLayoutMode.CINEMA_GLASS)
                    })
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 92.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    seniorTiles.chunked(3).forEachIndexed { rowIdx, rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth().height(164.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            rowItems.forEachIndexed { colIdx, (title, sub, onAction) ->
                                var tileFocused by remember { mutableStateOf(false) }
                                val tileScale by animateFloatAsState(if (tileFocused) 1.05f else 1.0f, label = "seniorTile")
                                val tileShape = RoundedCornerShape(22.dp)
                                var tileMod = Modifier
                                    .weight(1f)
                                    .fillMaxSize()
                                    .graphicsLayer { scaleX = tileScale; scaleY = tileScale }
                                if (rowIdx == 0 && colIdx == 0) {
                                    tileMod = tileMod.focusRequester(initialFocusRequester)
                                }
                                Column(
                                    modifier = tileMod
                                        .clip(tileShape)
                                        .background(
                                            if (tileFocused) Color(0xEBDC2626) else Color(0xBB0B1324)
                                        )
                                        .border(
                                            width = if (tileFocused) 3.dp else 1.2.dp,
                                            brush = Brush.verticalGradient(
                                                if (tileFocused) listOf(Color.White, Color(0xFFFDE047))
                                                else listOf(Color(0x99FFFFFF), Color(0x22FFFFFF))
                                            ),
                                            shape = tileShape
                                        )
                                        .onFocusChanged { tileFocused = it.isFocused }
                                        .onPreviewKeyEvent { ev ->
                                            if (isTvOkKey(ev.nativeKeyEvent.keyCode)) {
                                                if (ev.type == KeyEventType.KeyUp) onAction()
                                                true
                                            } else false
                                        }
                                        .clickable { onAction() }
                                        .focusable()
                                        .padding(18.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        text = title,
                                        color = Color.White,
                                        fontSize = 19.sp,
                                        fontWeight = FontWeight.Black,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = sub,
                                        color = Color.White.copy(alpha = 0.85f),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        textAlign = TextAlign.Center,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // === HIỂN THỊ OSD KHI BẤM PHÍM SỐ 1-9 TRÊN REMOTE SHARP ===
        if (numberInputBuffer.isNotEmpty()) {
            val previewNum = numberInputBuffer.toIntOrNull() ?: 0
            val previewCh = tvChannels.getOrNull(previewNum - 1)
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 22.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xEE0F172A))
                    .border(2.dp, Color(0xFF38BDF8), RoundedCornerShape(16.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp)
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "🔢 KÊNH SỐ: $numberInputBuffer",
                        color = Color(0xFFFDE047),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = previewCh?.let { "Đang mở: ${it.name}" }
                            ?: "Chọn từ kênh 1 đến ${tvChannels.size}",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Cho phép bấm phím BACK trên remote thoát ngay mọi màn hình phủ (cập nhật, nghỉ đêm, nhập số kênh)
        BackHandler(enabled = showLauncherUpdateDialog || isNightScreenOff || numberInputBuffer.isNotEmpty()) {
            when {
                showLauncherUpdateDialog -> showLauncherUpdateDialog = false
                isNightScreenOff -> isNightScreenOff = false
                numberInputBuffer.isNotEmpty() -> numberInputBuffer = ""
            }
        }

        // === DIALOG 1: SINGLE APP ACTION DIALOG (UNINSTALL / HIDE / MANAGE ALL / DETAILS) ===
        appToManage?.let { targetApp ->
            AppActionDialog(
                app = targetApp,
                onDismiss = { appToManage = null },
                onUninstall = {
                    appToManage = null
                    targetApp.uninstall(context)
                },
                onHide = {
                    AppRepository.hideApp(context, targetApp.packageName)
                    reloadAppsAsync()
                    Toast.makeText(context, "Đã ẩn ${targetApp.label} khỏi ô Ứng Dụng", Toast.LENGTH_SHORT).show()
                    appToManage = null
                },
                onOpenVisibilityManager = {
                    appToManage = null
                    showVisibilityManagerDialog = true
                },
                onOpenDetails = {
                    appToManage = null
                    targetApp.openDetails(context)
                }
            )
        }

        // === DIALOG 2: FULL APP VISIBILITY MANAGER (HIỆN / ẨN CÁC APP THEO MONG MUỐN) ===
        if (showVisibilityManagerDialog) {
            AppVisibilityManagerDialog(
                onDismiss = {
                    showVisibilityManagerDialog = false
                    reloadAppsAsync()
                },
                onChanged = {
                    reloadAppsAsync()
                }
            )
        }

        // === CHẾ ĐỘ NGHỈ ĐÊM TẮT MÀN HÌNH KHI HẾT HẸN GIỜ ===
        if (isNightScreenOff) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable { isNightScreenOff = false },
                contentAlignment = Alignment.BottomEnd
            ) {
                Text(
                    text = "🌙 Đang ở chế độ nghỉ hẹn giờ • Bấm phím bất kỳ để bật sáng",
                    color = Color.White.copy(alpha = 0.22f),
                    fontSize = 10.sp,
                    modifier = Modifier.padding(24.dp)
                )
            }
        }

        LauncherUpdateDialog(
            visible = showLauncherUpdateDialog,
            initialInfo = launcherUpdateInfo,
            onInfoLoaded = { launcherUpdateInfo = it },
            onDismiss = { showLauncherUpdateDialog = false }
        )
    }
}

@Composable
private fun LauncherUpdateDialog(
    visible: Boolean,
    initialInfo: LauncherVersionInfo?,
    onInfoLoaded: (LauncherVersionInfo) -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentCode = remember { LauncherUpdateManager.getCurrentVersionCode(context) }
    val currentName = remember { LauncherUpdateManager.getCurrentVersionName(context) }
    var info by remember(initialInfo) { mutableStateOf(initialInfo) }
    var isDownloading by remember { mutableStateOf(false) }
    var progress by remember { mutableIntStateOf(0) }
    var statusText by remember { mutableStateOf<String?>(null) }
    val installFocusRequester = remember { FocusRequester() }
    val closeFocusRequester = remember { FocusRequester() }
    val currentInfo = info
    val hasNew = currentInfo != null && currentInfo.versionCode > currentCode

    LaunchedEffect(Unit) {
        delay(100L)
        try {
            if (hasNew) installFocusRequester.requestFocus() else closeFocusRequester.requestFocus()
        } catch (_: Exception) {}
        val fetched = LauncherUpdateManager.checkForUpdate()
        if (fetched != null) {
            info = fetched
            onInfoLoaded(fetched)
        }
    }

    Dialog(
        onDismissRequest = { if (!isDownloading) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = !isDownloading,
            dismissOnClickOutside = !isDownloading,
            usePlatformDefaultWidth = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xCC000000))
                .onPreviewKeyEvent { keyEvent ->
                    if (!isDownloading && keyEvent.type == KeyEventType.KeyDown &&
                        (keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_BACK ||
                            keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_ESCAPE)
                    ) {
                        onDismiss()
                        true
                    } else {
                        false
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { if (!isDownloading) onDismiss() },
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .width(500.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF141824))
                    .border(2.dp, if (hasNew) Color(0xFF00E676) else Color(0xFF38BDF8), RoundedCornerShape(16.dp))
                    .padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = if (hasNew) "🚀 CẬP NHẬT DUY LAUNCHER v${currentInfo?.versionName.orEmpty()}" else "🔄 DUY LAUNCHER v$currentName",
                    color = if (hasNew) Color(0xFF00E676) else Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Black
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = currentInfo?.releaseNotes?.ifBlank { "Đã ở phiên bản mới nhất (#$currentCode)." }
                        ?: "Đang kiểm tra phiên bản mới từ GitHub...",
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp
                )
                if (isDownloading) {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("⬇️ Đang tải & kiểm tra SHA-256... $progress%", color = Color(0xFF00E676), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                val currentStatus = statusText
                if (!currentStatus.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(currentStatus, color = Color(0xFFFACC15), fontSize = 12.sp)
                }
                Spacer(modifier = Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    val upInter = remember { MutableInteractionSource() }
                    val upFoc by upInter.collectIsFocusedAsState()
                    Box(
                        modifier = Modifier
                            .weight(1.5f)
                            .height(44.dp)
                            .focusRequester(installFocusRequester)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (upFoc) Color(0xFFE50914) else if (hasNew) Color(0xFF00C853) else Color(0xFF1E293B))
                            .border(if (upFoc) 2.dp else 1.dp, Color.White, RoundedCornerShape(10.dp))
                            .focusable(enabled = !isDownloading, interactionSource = upInter)
                            .clickable(interactionSource = upInter, indication = null, enabled = !isDownloading) {
                                val target = info
                                if (!hasNew || target == null) {
                                    onDismiss()
                                } else {
                                    isDownloading = true
                                    statusText = null
                                    scope.launch {
                                        LauncherUpdateManager.downloadAndInstall(
                                            context = context,
                                            info = target,
                                            onProgress = { progress = it },
                                            onError = { err ->
                                                isDownloading = false
                                                statusText = err
                                            }
                                        )
                                        isDownloading = false
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isDownloading) "⏳ $progress%" else if (hasNew) "⬇️ CẬP NHẬT NGAY" else "✅ ĐÃ MỚI NHẤT",
                            color = Color.White,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    val closeInter = remember { MutableInteractionSource() }
                    val closeFoc by closeInter.collectIsFocusedAsState()
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .focusRequester(closeFocusRequester)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (closeFoc) Color(0xFFE50914) else Color(0xFF334155))
                            .border(if (closeFoc) 2.dp else 1.dp, Color.White, RoundedCornerShape(10.dp))
                            .focusable(enabled = !isDownloading, interactionSource = closeInter)
                            .clickable(interactionSource = closeInter, indication = null, enabled = !isDownloading) { onDismiss() },
                        contentAlignment = Alignment.Center
                    ) {
                        Text("ĐÓNG", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun launchTvChannel(context: Context, channel: TvChannelItem) {
    try {
        saveLastWatchedItem(
            context = context,
            id = channel.id,
            name = channel.name,
            streamUrl = channel.streamUrl,
            logoUrl = channel.logoUrl,
            backupUrls = channel.backupUrls
        )
        val intent = context.packageManager.getLaunchIntentForPackage("com.duytv.app")
            ?: context.packageManager.getLeanbackLaunchIntentForPackage("com.duytv.app")
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            intent.putExtra("channel_id", channel.id)
            intent.putExtra("channel_name", channel.name)
            intent.putExtra("stream_url", channel.streamUrl)
            intent.putExtra("logo_url", channel.logoUrl)
            intent.putStringArrayListExtra("backup_urls", ArrayList(channel.backupUrls))
            context.startActivity(intent)
        } else {
            Toast.makeText(context, "Chưa cài đặt DuyTV để phát ${channel.name}", Toast.LENGTH_LONG).show()
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

private fun launchFootballMatch(context: Context, match: LauncherMatchItem) {
    try {
        val displayTitle = "⚽ ${match.homeTeam} vs ${match.awayTeam}"
        saveLastWatchedItem(
            context = context,
            id = match.id,
            name = displayTitle,
            streamUrl = match.streamUrl,
            logoUrl = match.logoUrl ?: "",
            backupUrls = match.backupUrls
        )
        val intent = context.packageManager.getLaunchIntentForPackage("com.duytv.app")
            ?: context.packageManager.getLeanbackLaunchIntentForPackage("com.duytv.app")
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            intent.putExtra("channel_id", match.id)
            intent.putExtra("channel_name", displayTitle)
            intent.putExtra("stream_url", match.streamUrl)
            intent.putExtra("logo_url", match.logoUrl ?: "")
            intent.putStringArrayListExtra("backup_urls", ArrayList(match.backupUrls))
            context.startActivity(intent)
        } else {
            Toast.makeText(context, "Chưa cài đặt DuyTV để phát trận đấu", Toast.LENGTH_LONG).show()
        }
    } catch (e: Exception) {
        e.printStackTrace()
    }
}

@Composable
fun TvChannelCard(
    channel: TvChannelItem,
    channelNumber: Int = 1,
    isLastWatched: Boolean = false,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scope = rememberCoroutineScope()
    var okDownTime by remember { mutableStateOf(0L) }
    var longPressTriggered by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }
    val effectiveLogo = remember(channel.id, channel.name, channel.logoUrl) {
        ChannelLogoResolver.resolveEffectiveLogo(channel.id, channel.name, channel.logoUrl)
    }
    var logoFailed by remember(effectiveLogo) { mutableStateOf(false) }
    val totalSources = remember(channel) { 1 + channel.backupUrls.size }
    val callSign = remember(channel.name) {
        channel.name.substringBefore(" - ")
            .replace(" HD", "", ignoreCase = true)
            .replace(" SD", "", ignoreCase = true)
            .trim()
            .take(10)
    }

    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.06f else 1.0f,
        animationSpec = tween(durationMillis = 140),
        label = "channelScale"
    )

    LaunchedEffect(isFocused) {
        if (isFocused) {
            onFocused()
        } else {
            holdJob?.cancel()
            okDownTime = 0L
            longPressTriggered = false
        }
    }

    val bgBrush = if (isFocused) CRYSTAL_GLASS_FOCUS_BG else CRYSTAL_GLASS_IDLE_BG

    val cardShape = RoundedCornerShape(16.dp)
    var modifier = Modifier
        .width(146.dp)
        .height(74.dp)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }

    if (focusRequester != null) {
        modifier = modifier.focusRequester(focusRequester)
    }

    Box(
        modifier = modifier
            .clip(cardShape)
            .background(brush = bgBrush)
            .border(
                width = if (isFocused) 2.2.dp else if (isLastWatched) 1.4.dp else 1.dp,
                brush = when {
                    isFocused -> CRYSTAL_GLASS_FOCUS_BORDER
                    isLastWatched -> Brush.verticalGradient(listOf(Color(0xFFFDE047), Color(0x66F59E0B)))
                    else -> CRYSTAL_GLASS_IDLE_BORDER
                },
                shape = cardShape
            )
            .onPreviewKeyEvent { keyEvent ->
                val code = keyEvent.nativeKeyEvent.keyCode
                when {
                    keyEvent.type == KeyEventType.KeyDown && isTvMenuKey(code) -> {
                        holdJob?.cancel()
                        longPressTriggered = true
                        onLongClick()
                        true
                    }
                    keyEvent.type == KeyEventType.KeyDown && isTvOkKey(code) -> {
                        if (keyEvent.nativeKeyEvent.repeatCount == 0 && !keyEvent.nativeKeyEvent.isLongPress) {
                            okDownTime = System.currentTimeMillis()
                            longPressTriggered = false
                            holdJob?.cancel()
                            holdJob = scope.launch {
                                delay(400L)
                                if (!longPressTriggered && okDownTime > 0L) {
                                    longPressTriggered = true
                                    onLongClick()
                                }
                            }
                        } else if (!longPressTriggered) {
                            holdJob?.cancel()
                            longPressTriggered = true
                            onLongClick()
                        }
                        true
                    }
                    keyEvent.type == KeyEventType.KeyUp && isTvOkKey(code) -> {
                        holdJob?.cancel()
                        val wasDown = okDownTime > 0L
                        val heldMs = if (wasDown) System.currentTimeMillis() - okDownTime else 9999L
                        okDownTime = 0L
                        if (wasDown && !longPressTriggered && heldMs < 400L) {
                            onClick()
                        }
                        longPressTriggered = false
                        true
                    }
                    else -> false
                }
            }
            .focusable(interactionSource = interactionSource)
            .padding(horizontal = 10.dp, vertical = 7.dp)
    ) {
        // Giữ khoảng thở sạch chuẩn Apple tvOS — không đặt badge chồng đè lên logo VTV/SCTV
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (isFocused) 1.0f else 0.84f },
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(1.dp))

            if (effectiveLogo.isNotBlank() && !logoFailed) {
                val logoCtx = LocalContext.current
                val isLocalAsset = effectiveLogo.startsWith("file:///android_asset/")
                val logoReq = remember(effectiveLogo) {
                    ImageRequest.Builder(logoCtx)
                        .data(effectiveLogo)
                        .addHeader("User-Agent", "Mozilla/5.0")
                        .size(220, 120)
                        .allowRgb565(false)
                        .diskCachePolicy(if (isLocalAsset) CachePolicy.DISABLED else CachePolicy.ENABLED)
                        .build()
                }
                AsyncImage(
                    model = logoReq,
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
                        .height(32.dp)
                        .fillMaxWidth(0.76f),
                    contentScale = ContentScale.Fit
                )
            } else {
                val upper = callSign.uppercase()
                val (badgeBg, badgeBorder) = when {
                    upper.startsWith("VTV1") -> Color(0xFF991B1B) to Color(0xFFFCA5A5)
                    upper.startsWith("VTV") -> Color(0xFF1E40AF) to Color(0xFF93C5FD)
                    upper.startsWith("THVL") -> Color(0xFF0369A1) to Color(0xFFFDE047)
                    upper.startsWith("HTV") -> Color(0xFF0F766E) to Color(0xFF5EEAD4)
                    upper.contains("ANTV") -> Color(0xFF7F1D1D) to Color(0xFFF87171)
                    upper.contains("QPVN") -> Color(0xFF166534) to Color(0xFF86EFAC)
                    upper.contains("HÀ NỘI") || upper.contains("HANOI") -> Color(0xFFC2410C) to Color(0xFFFDBA74)
                    else -> Color(0xFF1E293B) to Color(0x44FFFFFF)
                }
                Box(
                    modifier = Modifier
                        .height(32.dp)
                        .fillMaxWidth(0.84f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(badgeBg)
                        .border(1.dp, badgeBorder, RoundedCornerShape(8.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = callSign,
                        color = Color.White,
                        fontSize = if (callSign.length <= 6) 13.sp else 10.5.sp,
                        fontWeight = FontWeight.Black,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isLastWatched) "★ ${channel.name}" else "$channelNumber. ${channel.name}",
                    color = if (isLastWatched) Color(0xFFFDE047) else Color.White.copy(alpha = 0.92f),
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isFocused) Color(0xFF00E676) else Color(0xFFEF4444))
                )
            }
        }
    }
}

@Composable
fun FootballMatchCardItem(
    match: LauncherMatchItem,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scope = rememberCoroutineScope()
    var okDownTime by remember { mutableStateOf(0L) }
    var longPressTriggered by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }
    val status = match.getStatus()
    val totalServers = remember(match) { 1 + match.backupUrls.size }

    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.05f else 1.0f,
        animationSpec = tween(durationMillis = 140),
        label = "matchScale"
    )

    LaunchedEffect(isFocused) {
        if (isFocused) {
            onFocused()
        } else {
            holdJob?.cancel()
            okDownTime = 0L
            longPressTriggered = false
        }
    }

    val bgBrush = when {
        isFocused -> CRYSTAL_GLASS_FOCUS_BG
        status == MatchLiveStatus.LIVE -> CRYSTAL_GLASS_LIVE_BG
        else -> CRYSTAL_GLASS_IDLE_BG
    }

    val cardShape = RoundedCornerShape(16.dp)

    Box(
        modifier = Modifier
            .width(210.dp)
            .height(76.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(cardShape)
            .background(brush = bgBrush)
            .border(
                width = if (isFocused) 2.2.dp else 1.dp,
                brush = when {
                    isFocused -> Brush.verticalGradient(listOf(Color.White, Color(0xFFFDE047)))
                    status == MatchLiveStatus.LIVE -> Brush.verticalGradient(listOf(Color(0xB8F87171), Color(0x33EF4444)))
                    else -> CRYSTAL_GLASS_IDLE_BORDER
                },
                shape = cardShape
            )
            .onPreviewKeyEvent { keyEvent ->
                val code = keyEvent.nativeKeyEvent.keyCode
                when {
                    keyEvent.type == KeyEventType.KeyDown && isTvMenuKey(code) -> {
                        holdJob?.cancel()
                        longPressTriggered = true
                        onLongClick()
                        true
                    }
                    keyEvent.type == KeyEventType.KeyDown && isTvOkKey(code) -> {
                        if (keyEvent.nativeKeyEvent.repeatCount == 0 && !keyEvent.nativeKeyEvent.isLongPress) {
                            okDownTime = System.currentTimeMillis()
                            longPressTriggered = false
                            holdJob?.cancel()
                            holdJob = scope.launch {
                                delay(400L)
                                if (!longPressTriggered && okDownTime > 0L) {
                                    longPressTriggered = true
                                    onLongClick()
                                }
                            }
                        } else if (!longPressTriggered) {
                            holdJob?.cancel()
                            longPressTriggered = true
                            onLongClick()
                        }
                        true
                    }
                    keyEvent.type == KeyEventType.KeyUp && isTvOkKey(code) -> {
                        holdJob?.cancel()
                        val wasDown = okDownTime > 0L
                        val heldMs = if (wasDown) System.currentTimeMillis() - okDownTime else 9999L
                        okDownTime = 0L
                        if (wasDown && !longPressTriggered && heldMs < 400L) {
                            onClick()
                        }
                        longPressTriggered = false
                        true
                    }
                    else -> false
                }
            }
            .focusable(interactionSource = interactionSource)
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (isFocused) 1.0f else 0.86f },
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Row: Live/Time Badge + Server Count / BLV
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(
                            when (status) {
                                MatchLiveStatus.LIVE -> Color(0xFFEF4444)
                                MatchLiveStatus.UPCOMING -> Color(0xFF0284C7)
                                MatchLiveStatus.FINISHED -> Color(0xFF475569)
                            }
                        )
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = when (status) {
                            MatchLiveStatus.LIVE -> "● LIVE ${match.kickoffTime}"
                            MatchLiveStatus.UPCOMING -> "🕒 ${match.kickoffTime}"
                            MatchLiveStatus.FINISHED -> "KT ${match.kickoffTime}"
                        },
                        color = Color.White,
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Black
                    )
                }

                Text(
                    text = if (totalServers > 1) "${match.commentator} • $totalServers link" else match.commentator,
                    color = Color(0xFFFBBF24),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Middle: Home Team vs Away Team
            Text(
                text = match.homeTeam,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "vs ${match.awayTeam}",
                    color = Color(0xFFBAE6FD),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "XEM ►",
                    color = if (isFocused) Color(0xFF00E676) else Color.White.copy(alpha = 0.55f),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.Black
                )
            }
        }
    }
}

@Composable
fun TopBarPillButton(
    text: String,
    textColor: Color,
    borderColor: Color,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(targetValue = if (isFocused) 1.08f else 1.0f, label = "pillScale")

    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(14.dp))
            .background(if (isFocused) Color.White.copy(alpha = 0.28f) else Color(0x330F172A))
            .border(
                width = if (isFocused) 1.8.dp else 1.dp,
                color = if (isFocused) Color(0xFFFDE047) else borderColor,
                shape = RoundedCornerShape(14.dp)
            )
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (isTvOkKey(event.nativeKeyEvent.keyCode)) {
                    if (event.type == KeyEventType.KeyUp) {
                        onClick()
                    }
                    true
                } else false
            }
            .focusable()
            .padding(horizontal = 9.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = if (isFocused) Color.White else textColor,
            fontSize = 10.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1
        )
    }
}

@Composable
fun TopBarIconButton(
    icon: @Composable () -> Unit,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(targetValue = if (isFocused) 1.18f else 1.0f, label = "iconScale")

    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(if (isFocused) Color.White.copy(alpha = 0.35f) else Color.Transparent)
            .onFocusChanged { isFocused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (isTvOkKey(event.nativeKeyEvent.keyCode)) {
                    if (event.type == KeyEventType.KeyUp) {
                        onClick()
                    }
                    true
                } else false
            }
            .focusable()
            .padding(5.dp),
        contentAlignment = Alignment.Center
    ) {
        icon()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppCardItem(
    app: AppItem,
    focusRequester: FocusRequester?,
    widthModifier: Modifier = Modifier.width(142.dp),
    onFocused: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scope = rememberCoroutineScope()
    var okDownTime by remember { mutableStateOf(0L) }
    var longPressTriggered by remember { mutableStateOf(false) }
    var holdJob by remember { mutableStateOf<Job?>(null) }

    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.06f else 1.0f,
        animationSpec = tween(durationMillis = 140),
        label = "cardScale"
    )

    LaunchedEffect(isFocused) {
        if (isFocused) {
            onFocused()
        } else {
            holdJob?.cancel()
            okDownTime = 0L
            longPressTriggered = false
        }
    }

    val cardShape = RoundedCornerShape(16.dp)
    var modifier = widthModifier
        .height(72.dp)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }

    if (focusRequester != null) {
        modifier = modifier.focusRequester(focusRequester)
    }

    Box(
        modifier = modifier
            .clip(cardShape)
            .background(brush = if (isFocused) CRYSTAL_GLASS_FOCUS_BG else CRYSTAL_GLASS_IDLE_BG)
            .border(
                width = if (isFocused) 2.2.dp else 1.dp,
                brush = if (isFocused) CRYSTAL_GLASS_FOCUS_BORDER else CRYSTAL_GLASS_IDLE_BORDER,
                shape = cardShape
            )
            .onPreviewKeyEvent { keyEvent ->
                val code = keyEvent.nativeKeyEvent.keyCode
                when {
                    keyEvent.type == KeyEventType.KeyDown && isTvMenuKey(code) -> {
                        holdJob?.cancel()
                        longPressTriggered = true
                        onLongClick()
                        true
                    }
                    keyEvent.type == KeyEventType.KeyDown && isTvOkKey(code) -> {
                        if (keyEvent.nativeKeyEvent.repeatCount == 0 && !keyEvent.nativeKeyEvent.isLongPress) {
                            okDownTime = System.currentTimeMillis()
                            longPressTriggered = false
                            holdJob?.cancel()
                            holdJob = scope.launch {
                                delay(360L)
                                if (!longPressTriggered && okDownTime > 0L) {
                                    longPressTriggered = true
                                    onLongClick()
                                }
                            }
                        } else if (!longPressTriggered) {
                            holdJob?.cancel()
                            longPressTriggered = true
                            onLongClick()
                        }
                        true
                    }
                    keyEvent.type == KeyEventType.KeyUp && isTvOkKey(code) -> {
                        holdJob?.cancel()
                        val wasDown = okDownTime > 0L
                        val heldMs = if (wasDown) System.currentTimeMillis() - okDownTime else 9999L
                        okDownTime = 0L
                        if (wasDown && !longPressTriggered && heldMs < 360L) {
                            onClick()
                        }
                        longPressTriggered = false
                        true
                    }
                    else -> false
                }
            }
            .focusable(interactionSource = interactionSource),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = if (isFocused) 1.0f else 0.82f },
            contentAlignment = Alignment.Center
        ) {
            when (app.packageName) {
                "com.duytv.app" -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "DUY",
                                color = Color(0xFFFF3B45),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Black,
                                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                            )
                            Text(
                                text = "TV",
                                color = Color(0xFF38BDF8),
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Black,
                                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xFF38BDF8).copy(alpha = 0.22f))
                                .border(0.8.dp, Color(0xAA7DD3FC), RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = "4K CINEMA",
                                color = Color(0xFFE0F2FE),
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                "com.google.android.youtube.tv" -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(horizontal = 6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 30.dp, height = 22.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0xFFFF0000).copy(alpha = if (isFocused) 1f else 0.88f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = "YouTube",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "YouTube",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                        )
                    }
                }

                "com.netflix.ninja" -> {
                    Text(
                        text = "NETFLIX",
                        color = Color(0xFFE50914),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.5.sp,
                        style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                    )
                }

                "com.quang.monstertv" -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(text = "Viet", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW))
                            Text(text = "Mi", color = Color(0xFF10B981), fontSize = 18.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW))
                            Text(text = "TV", color = Color(0xFFEF4444), fontSize = 18.sp, fontWeight = FontWeight.Black, style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW))
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "TRUYỀN HÌNH",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                "com.sports.tv" -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0xFFEF4444).copy(alpha = 0.88f))
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = "LIVE SPORT",
                                color = Color.White,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = "STREAM",
                            color = Color(0xFFFDE047),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Black,
                            style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                        )
                    }
                }

                else -> {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(5.dp)
                    ) {
                        if (app.iconBitmap != null) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Image(
                                    bitmap = app.iconBitmap,
                                    contentDescription = app.label,
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Default.Tv,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(28.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(3.dp))

                        Text(
                            text = app.label,
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ManageAppsVisibilityCard(
    widthModifier: Modifier = Modifier.width(138.dp),
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.06f else 1.0f,
        animationSpec = tween(durationMillis = 140),
        label = "manageScale"
    )

    LaunchedEffect(isFocused) {
        if (isFocused) onFocused()
    }

    val cardShape = RoundedCornerShape(16.dp)
    Box(
        modifier = widthModifier
            .height(72.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(cardShape)
            .background(
                brush = if (isFocused) {
                    Brush.verticalGradient(listOf(Color(0x7010B981), Color(0x5A065F46)))
                } else {
                    CRYSTAL_GLASS_IDLE_BG
                }
            )
            .border(
                width = if (isFocused) 2.2.dp else 1.dp,
                brush = if (isFocused) {
                    Brush.verticalGradient(listOf(Color.White, Color(0xFF34D399)))
                } else {
                    CRYSTAL_GLASS_IDLE_BORDER
                },
                shape = cardShape
            )
            .onPreviewKeyEvent { keyEvent ->
                val code = keyEvent.nativeKeyEvent.keyCode
                if (keyEvent.type == KeyEventType.KeyDown && (isTvOkKey(code) || isTvMenuKey(code))) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .focusable(interactionSource = interactionSource)
            .padding(6.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Visibility,
                contentDescription = "Ẩn / Hiện App",
                tint = Color(0xFF34D399),
                modifier = Modifier.size(24.dp)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Ẩn / Hiện App",
                color = Color.White,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                style = TextStyle(shadow = CRYSTAL_TEXT_SHADOW)
            )
        }
    }
}

@Composable
fun AppActionDialog(
    app: AppItem,
    onDismiss: () -> Unit,
    onUninstall: () -> Unit,
    onHide: () -> Unit,
    onOpenVisibilityManager: () -> Unit,
    onOpenDetails: () -> Unit
) {
    val firstFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        try { firstFocusRequester.requestFocus() } catch (_: Exception) {}
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF0F172A).copy(alpha = 0.97f),
            border = BorderStroke(1.5.dp, Color(0x6638BDF8)),
            shadowElevation = 20.dp,
            modifier = Modifier.width(450.dp)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (app.iconBitmap != null) {
                    Image(
                        bitmap = app.iconBitmap,
                        contentDescription = app.label,
                        modifier = Modifier.size(48.dp)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Tv,
                        contentDescription = null,
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(44.dp)
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = app.label,
                    color = Color.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )

                Text(
                    text = app.packageName,
                    color = Color.White.copy(alpha = 0.5f),
                    fontSize = 10.5.sp
                )

                Spacer(modifier = Modifier.height(14.dp))

                DialogActionButton(
                    icon = Icons.Default.VisibilityOff,
                    text = "Ẩn Ứng Dụng Này",
                    subtext = "Ẩn ${app.label} khỏi ô Ứng Dụng (có thể bật hiện lại bất kỳ lúc nào)",
                    accentColor = Color(0xFFF59E0B),
                    focusRequester = firstFocusRequester,
                    onClick = onHide
                )

                Spacer(modifier = Modifier.height(8.dp))

                DialogActionButton(
                    icon = Icons.Default.Visibility,
                    text = "Quản Lý Ẩn / Hiện Tất Cả App",
                    subtext = "Tùy chọn bật hiện hoặc ẩn bất kỳ ứng dụng nào trên Tivi",
                    accentColor = Color(0xFF10B981),
                    onClick = onOpenVisibilityManager
                )

                Spacer(modifier = Modifier.height(8.dp))

                if (!app.isSystemApp && app.packageName != "com.duytv.launcher") {
                    DialogActionButton(
                        icon = Icons.Default.Delete,
                        text = "Gỡ Cài Đặt Khỏi TV",
                        subtext = "Xóa hoàn toàn ứng dụng này khỏi bộ nhớ TV",
                        accentColor = Color(0xFFEF4444),
                        onClick = onUninstall
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                }

                DialogActionButton(
                    icon = Icons.Default.Info,
                    text = "Thông Tin & Bộ Nhớ",
                    subtext = "Mở cài đặt chi tiết, xóa cache hoặc buộc dừng",
                    accentColor = Color(0xFF38BDF8),
                    onClick = onOpenDetails
                )

                Spacer(modifier = Modifier.height(8.dp))

                DialogActionButton(
                    icon = Icons.Default.Close,
                    text = "Đóng (Quay Lại)",
                    subtext = null,
                    accentColor = Color.White.copy(alpha = 0.6f),
                    onClick = onDismiss
                )
            }
        }
    }
}

/**
 * Bảng Quản Lý Ẩn / Hiện Ứng Dụng Theo Mong Muốn:
 * Cho phép Anh Duy xem toàn bộ app trong Tivi và bấm [OK] để bật HIỆN hoặc ẨN từng app tùy ý.
 */
@Composable
fun AppVisibilityManagerDialog(
    onDismiss: () -> Unit,
    onChanged: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var appEntries by remember { mutableStateOf<List<Pair<AppItem, Boolean>>>(emptyList()) }
    val firstRowFocusRequester = remember { FocusRequester() }
    var initialFocusDone by remember { mutableStateOf(false) }

    fun refreshList() {
        scope.launch(Dispatchers.IO) {
            val all = AppRepository.getAllAppsForManagement(context)
            withContext(Dispatchers.Main) {
                appEntries = all
            }
        }
    }

    LaunchedEffect(Unit) {
        refreshList()
    }

    LaunchedEffect(appEntries.isNotEmpty()) {
        if (appEntries.isNotEmpty() && !initialFocusDone) {
            initialFocusDone = true
            delay(80)
            try { firstRowFocusRequester.requestFocus() } catch (_: Exception) {}
        }
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF0F172A).copy(alpha = 0.98f),
            border = BorderStroke(1.5.dp, Color(0xFF34D399)),
            shadowElevation = 24.dp,
            modifier = Modifier
                .width(560.dp)
                .heightIn(max = 470.dp)
        ) {
            Column(
                modifier = Modifier.padding(20.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "TÙY CHỌN ẨN / HIỆN ỨNG DỤNG",
                            color = Color(0xFF34D399),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Black
                        )
                        Text(
                            text = "Bấm [OK] vào ứng dụng bất kỳ để chuyển đổi giữa HIỆN và ẨN",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 11.sp
                        )
                    }

                    val visibleCount = appEntries.count { it.second }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFF065F46))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "Đang hiện: $visibleCount/${appEntries.size}",
                            color = Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                LazyColumn(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(appEntries, key = { _, pair -> pair.first.packageName }) { index, (appItem, isVisible) ->
                        var rowFocused by remember { mutableStateOf(false) }
                        var sawFreshDown by remember { mutableStateOf(false) }
                        val rowAction = {
                            AppRepository.toggleAppVisibility(context, appItem.packageName)
                            refreshList()
                            onChanged()
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = when {
                                rowFocused -> Color(0xFF1E293B)
                                isVisible -> Color(0x14FFFFFF)
                                else -> Color(0x0AFFFFFF)
                            },
                            border = BorderStroke(
                                width = if (rowFocused) 2.dp else 1.dp,
                                color = when {
                                    rowFocused -> Color(0xFF38BDF8)
                                    isVisible -> Color(0x4434D399)
                                    else -> Color(0x22FFFFFF)
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (index == 0) Modifier.focusRequester(firstRowFocusRequester) else Modifier)
                                .onPreviewKeyEvent { keyEvent ->
                                    val code = keyEvent.nativeKeyEvent.keyCode
                                    when {
                                        keyEvent.type == KeyEventType.KeyDown && isTvOkKey(code) -> {
                                            if (keyEvent.nativeKeyEvent.repeatCount == 0 && !keyEvent.nativeKeyEvent.isLongPress) {
                                                sawFreshDown = true
                                            }
                                            true
                                        }
                                        keyEvent.type == KeyEventType.KeyUp && isTvOkKey(code) -> {
                                            if (sawFreshDown) {
                                                sawFreshDown = false
                                                rowAction()
                                            }
                                            true
                                        }
                                        else -> false
                                    }
                                }
                                .onFocusChanged {
                                    rowFocused = it.isFocused
                                    if (!it.isFocused) sawFreshDown = false
                                }
                                .focusable()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (appItem.iconBitmap != null) {
                                        Image(
                                            bitmap = appItem.iconBitmap,
                                            contentDescription = appItem.label,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.Tv,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size(28.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = appItem.label,
                                            color = if (isVisible) Color.White else Color.White.copy(alpha = 0.5f),
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = appItem.packageName,
                                            color = Color.White.copy(alpha = 0.45f),
                                            fontSize = 9.5.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (isVisible) Color(0xFF059669) else Color(0xFF78350F)
                                        )
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = if (isVisible) "✓ ĐANG HIỆN" else "✕ ĐANG ẨN",
                                        color = Color.White,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Black
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(modifier = Modifier.weight(1f)) {
                        DialogActionButton(
                            icon = Icons.Default.Refresh,
                            text = "Mặc Định Gọn Đẹp",
                            subtext = null,
                            accentColor = Color(0xFF38BDF8),
                            onClick = {
                                AppRepository.resetHiddenApps(context)
                                refreshList()
                                onChanged()
                                Toast.makeText(context, "Đã đặt lại danh sách gọn đẹp mặc định", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        DialogActionButton(
                            icon = Icons.Default.Visibility,
                            text = "Hiện Tất Cả App",
                            subtext = null,
                            accentColor = Color(0xFF34D399),
                            onClick = {
                                AppRepository.showAllAppsIncludingSystem(context)
                                refreshList()
                                onChanged()
                                Toast.makeText(context, "Đã bật hiển thị tất cả ứng dụng", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                    Box(modifier = Modifier.weight(0.8f)) {
                        DialogActionButton(
                            icon = Icons.Default.Close,
                            text = "Đóng",
                            subtext = null,
                            accentColor = Color(0xFFF59E0B),
                            onClick = onDismiss
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DialogActionButton(
    icon: ImageVector,
    text: String,
    subtext: String?,
    accentColor: Color,
    focusRequester: FocusRequester? = null,
    onClick: () -> Unit
) {
    var isFocused by remember { mutableStateOf(false) }
    var sawFreshDown by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(targetValue = if (isFocused) 1.03f else 1.0f, label = "buttonScale")

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isFocused) accentColor.copy(alpha = 0.28f) else Color(0x1AFFFFFF),
        border = BorderStroke(
            width = if (isFocused) 2.dp else 1.dp,
            color = if (isFocused) accentColor else Color(0x22FFFFFF)
        ),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onPreviewKeyEvent { keyEvent ->
                val code = keyEvent.nativeKeyEvent.keyCode
                when {
                    keyEvent.type == KeyEventType.KeyDown && isTvOkKey(code) -> {
                        if (keyEvent.nativeKeyEvent.repeatCount == 0 && !keyEvent.nativeKeyEvent.isLongPress) {
                            sawFreshDown = true
                        }
                        true
                    }
                    keyEvent.type == KeyEventType.KeyUp && isTvOkKey(code) -> {
                        if (sawFreshDown) {
                            sawFreshDown = false
                            onClick()
                        }
                        true
                    }
                    else -> false
                }
            }
            .onFocusChanged {
                isFocused = it.isFocused
                if (!it.isFocused) sawFreshDown = false
            }
            .focusable()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isFocused) accentColor else Color.White,
                modifier = Modifier.size(18.dp)
            )

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = text,
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtext != null) {
                    Text(
                        text = subtext,
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
