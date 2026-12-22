package com.duytv.launcher.utils

import android.content.Context
import com.duytv.launcher.data.AppItem
import com.duytv.launcher.data.LauncherMatchItem
import com.duytv.launcher.data.MatchLiveStatus
import com.duytv.launcher.ui.TvChannelItem

// [VERIFIED-GOLDEN: duylauncher-v2-cinema-glass | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
enum class LauncherLayoutMode(
    val key: String,
    val label: String,
    val tagline: String
) {
    CINEMA_GLASS("cinema_glass", "Cinema Glass", "Apple tvOS 26 • Kính nổi"),
    ZEN_GALLERY("zen_gallery", "Zen Phòng Khách", "Projectivy • Tối giản sang trọng"),
    FAMILY_SENIOR("family_senior", "Gia Đình", "6 Ô Khổng Lồ • Dễ Bấm");

    fun next(): LauncherLayoutMode {
        val all = values()
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromKey(raw: String?): LauncherLayoutMode =
            values().firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: CINEMA_GLASS
    }
}

data class AmbientSpotlightSpec(
    val eyebrow: String,
    val headline: String,
    val subtitle: String,
    val ctaLabel: String,
    val glowColorHex: Long,
    val accentHex: Long,
    val isLivePulse: Boolean = false
)

/**
 * Bộ lọc rác hệ thống thông minh (Zero-Clutter Smart Dock — học hỏi Projectivy & Apple tvOS):
 * Tự ẩn các dịch vụ hệ thống/nhà máy gây rối mặt tiền phòng khách (EngMenu, Remote Service, Thư viện stock,
 * gói MediaTek/Realtek/Sharp nội bộ) trong khi vẫn cho phép bật lại bất cứ lúc nào trong Quản Lý Ẩn/Hiện App.
 */
object SystemJunkAppFilter {
    private val JUNK_PACKAGE_EXACT = setOf(
        "com.mediatek.ui",
        "com.mediatek.tvinput",
        "jp.co.sharp.av.android.aquostvappasia",
        "jp.co.sharp.av.android.epglinker",
        "jp.co.sharp.av.android.epgasia",
        "jp.co.sharp.av.android.pouf",
        "jp.co.sharp.av.android.systemupdate",
        "jp.co.sharp.av.android.tvcore",
        "jp.co.sharp.av.android.storedemoapplication",
        "jp.co.sharp.av.android.emanual",
        "jp.co.sharp.av.android.bmode",
        "com.nvidia.ota",
        "com.nvidia.shieldbeta",
        "com.nvidia.shield.beta",
        "com.nvidia.inputviewer",
        "com.nvidia.remotelocator",
        "com.nvidia.tegrazone3",
        "com.nvidia.shield.welcome",
        "com.nvidia.feedback",
        "com.nvidia.diagtools",
        "com.nvidia.stats",
        "com.nvidia.nvgamecast",
        "com.nvidia.nvcplupdater",
        "com.nvidia.developerwidget",
        "com.plexapp.android",
        "com.plexapp.mediaserver.smb",
        "com.amazon.amazonvideo.livingroom",
        "com.amazon.amazonvideo.livingroom.nvidia",
        "com.amazon.music.tv",
        "com.google.android.music",
        "com.google.android.videos",
        "com.google.android.play.games",
        "com.google.android.youtube.tvmusic",
        "com.google.android.tv",
        "com.googlecode.eyesfree.setorientation",
        "com.artemis.helper",
        "vn.duytv.r1cast",
        "com.redantz.game.zombie3",
        "com.minhtamvn.customchannels",
        "com.lonelycatgames.xplore",
        "studio.scillarium.ottnavigator",
        "org.videolan.vlc",
        "com.google.android.tv.remote.service",
        "com.google.android.katniss",
        "com.google.android.tts",
        "com.android.gallery3d",
        "com.android.documentsui",
        "com.android.tv.feedback"
    )

    private val JUNK_PACKAGE_SUBSTRINGS = listOf(
        "engmenu",
        "factory",
        "engineer",
        "remote.service",
        "storedemo",
        "demoapp",
        "realtek.tv",
        "rtk.tv",
        "mediatek.wwtv",
        "packageinstaller",
        "provision",
        "wallpaper"
    )

    private val JUNK_LABEL_KEYWORDS = listOf(
        "engmenu",
        "android tv remote service",
        "factory menu",
        "system update",
        "thư viện"
    )

    private val PROTECTED_ENTERTAINMENT_PACKAGES = setOf(
        "com.duytv.app",
        "com.google.android.youtube.tv",
        "com.google.android.youtube",
        "com.liskovsoft.videomanager",
        "com.liskovsoft.smarttubetv.beta",
        "com.netflix.ninja",
        "com.spotify.tv.android",
        "com.android.tv.settings",
        "com.android.vending"
    )

    fun isJunkSystemApp(packageName: String, label: String = ""): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isBlank()) return true
        if (PROTECTED_ENTERTAINMENT_PACKAGES.contains(pkg)) return false
        if (JUNK_PACKAGE_EXACT.contains(pkg)) return true
        if (JUNK_PACKAGE_SUBSTRINGS.any { pkg.contains(it) }) return true
        val cleanLabel = label.trim().lowercase()
        if (cleanLabel.isNotBlank() && JUNK_LABEL_KEYWORDS.any { cleanLabel == it || cleanLabel.contains("engmenu") || cleanLabel.contains("remote service") }) {
            return true
        }
        return false
    }
}

/**
 * Động cơ Top-Shelf Cinema Spotlight & Monet Dynamic Glow cho DuyLauncher v2.0:
 * Sinh nội dung sân khấu nổi & ánh sáng nền theo đúng màu nhận diện của Kênh TV / Trận Bóng / Ứng Dụng đang focus.
 */
object LauncherDesignEngine {
    private const val PREFS_NAME = "duytv_launcher_prefs"
    private const val KEY_LAYOUT_MODE = "launcher_layout_mode_v2"

    fun getLayoutMode(context: Context): LauncherLayoutMode {
        return try {
            val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_LAYOUT_MODE, LauncherLayoutMode.CINEMA_GLASS.key)
            LauncherLayoutMode.fromKey(raw)
        } catch (_: Exception) {
            LauncherLayoutMode.CINEMA_GLASS
        }
    }

    fun saveLayoutMode(context: Context, mode: LauncherLayoutMode) {
        try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_LAYOUT_MODE, mode.key)
                .apply()
        } catch (_: Exception) {}
    }

    fun resolveChannelSpotlight(channel: TvChannelItem, channelIndex: Int): AmbientSpotlightSpec {
        val upper = channel.name.uppercase()
        val (glowHex, accentHex) = when {
            upper.startsWith("VTV1") -> 0x66DC2626L to 0xFFFCA5A5L
            upper.startsWith("VTV") -> 0x662563EBL to 0xFF93C5FDL
            upper.contains("SCTV") -> 0x66D97706L to 0xFFFDE047L
            upper.startsWith("THVL") -> 0x660284C7L to 0xFF7DD3FCL
            upper.startsWith("HTV") -> 0x660D9488L to 0xFF5EEAD4L
            else -> 0x5538BDF8L to 0xFF7DD3FCL
        }
        val sources = 1 + channel.backupUrls.size
        val sourceNote = if (sources > 1) "$sources luồng HD dự phòng tự đổi" else "Luồng HD trực tiếp ổn định"
        return AmbientSpotlightSpec(
            eyebrow = "TRUYỀN HÌNH TRỰC TIẾP · KÊNH #${channelIndex + 1} · ${channel.groupTitle.uppercase()}",
            headline = channel.name,
            subtitle = "$sourceNote · Bấm phím số ${channelIndex + 1} trên remote để mở tức thì",
            ctaLabel = "▶ XEM TRỰC TIẾP",
            glowColorHex = glowHex,
            accentHex = accentHex,
            isLivePulse = true
        )
    }

    fun resolveMatchSpotlight(match: LauncherMatchItem): AmbientSpotlightSpec {
        val status = match.getStatus()
        val isLive = status == MatchLiveStatus.LIVE
        val servers = 1 + match.backupUrls.size
        val eyebrow = when (status) {
            MatchLiveStatus.LIVE -> "🔴 ĐANG ĐÁ TRỰC TIẾP · ${match.kickoffTime} · ${match.commentator.uppercase()}"
            MatchLiveStatus.UPCOMING -> "⚽ SẮP DIỄN RA · ${match.kickoffTime} · ${match.commentator.uppercase()}"
            MatchLiveStatus.FINISHED -> "🏁 KẾT THÚC · ${match.kickoffTime}"
        }
        val glowHex = if (isLive) 0x70DC2626L else 0x661D4ED8L
        val accentHex = if (isLive) 0xFFF87171L else 0xFFFBBF24L
        return AmbientSpotlightSpec(
            eyebrow = eyebrow,
            headline = "${match.homeTeam}  vs  ${match.awayTeam}",
            subtitle = "$servers server dự phòng chống đứng hình · Tự chuyển link khi nghẽn mạng",
            ctaLabel = if (isLive) "⚽ XEM TRỰC TIẾP NGAY" else "⚽ MỞ SẴN PHÒNG ĐẤU",
            glowColorHex = glowHex,
            accentHex = accentHex,
            isLivePulse = isLive
        )
    }

    fun resolveAppSpotlight(app: AppItem): AmbientSpotlightSpec {
        val (glowHex, accentHex, desc) = when (app.packageName) {
            "com.duytv.app" -> Triple(0x66E50914L, 0xFF38BDF8L, "Kho phim 4K chiếu rạp, 45+ kênh TV & SCTV HD, Trợ lý giọng nói AI tiếng Việt")
            "com.google.android.youtube.tv", "com.liskovsoft.videomanager", "com.liskovsoft.smarttubetv.beta" ->
                Triple(0x66DC2626L, 0xFFFCA5A5L, "Video giải trí, nhạc Bolero & tin tức trực tuyến độ nét cao")
            "com.netflix.ninja" -> Triple(0x66B91C1CL, 0xFFF87171L, "Phim bộ & điện ảnh bản quyền quốc tế chuẩn Dolby Vision")
            "com.spotify.tv.android" -> Triple(0x6616A34AL, 0xFF4ADE80L, "Âm nhạc chất lượng cao cho không gian phòng khách")
            "com.android.tv.settings" -> Triple(0x55475569L, 0xFFCBD5E1L, "Thiết lập Wi-Fi, hình ảnh, âm thanh và trợ lý giọng nói mặc định")
            else -> Triple(0x550284C7L, 0xFF93C5FDL, "Giữ phím OK hoặc bấm Menu để ẩn hoặc quản lý ứng dụng này")
        }
        return AmbientSpotlightSpec(
            eyebrow = "ỨNG DỤNG PHÒNG KHÁCH${app.customBadge?.let { " · $it" }.orEmpty()}",
            headline = app.label,
            subtitle = desc,
            ctaLabel = "▶ MỞ ${app.label.uppercase()}",
            glowColorHex = glowHex,
            accentHex = accentHex,
            isLivePulse = false
        )
    }

    fun selectFamilyChannels(allChannels: List<TvChannelItem>): List<TvChannelItem> {
        val patterns = listOf("vtv1", "sctv phim", "vtv3", "sctv9")
        val picked = linkedMapOf<String, TvChannelItem>()
        for (p in patterns) {
            val found = allChannels.firstOrNull { it.name.lowercase().contains(p) && !picked.containsKey(it.id) }
            if (found != null) picked[found.id] = found
        }
        for (ch in allChannels) {
            if (picked.size >= 4) break
            if (!picked.containsKey(ch.id)) picked[ch.id] = ch
        }
        return picked.values.take(4)
    }
}
// [/VERIFIED-GOLDEN]
