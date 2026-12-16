package com.duytv.launcher.utils

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

// [VERIFIED-GOLDEN: smart-seasonal-wallpaper-engine | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
data class SmartWallpaperItem(
    val id: String,
    val title: String,
    val url: String,
    val seasonKey: String
)

enum class WallpaperRotateInterval(val key: String, val intervalMs: Long, val shortLabel: String) {
    ONE_MIN("1m", 60_000L, "1 phút"),
    THREE_MIN("3m", 180_000L, "3 phút"),
    TEN_MIN("10m", 600_000L, "10 phút"),
    OFF("off", 0L, "Tắt tự đổi");

    fun next(): WallpaperRotateInterval {
        val all = values()
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromKey(raw: String?): WallpaperRotateInterval =
            values().firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: THREE_MIN
    }
}

/**
 * Động cơ Màn Hình Đẹp & Thông Minh (Smart Auto-Rotating Seasonal Wallpapers):
 * - Tự chọn đúng bộ sưu tập 4K theo mùa (Xuân/Tết, Hạ, Thu, Đông/Giáng Sinh) theo Lịch Âm/Dương Việt Nam.
 * - Tự động phối cảnh dịu mắt vào ban đêm (21:00 - 05:00) để không chói mắt phòng khách.
 * - Tự động xoay đổi hình nền mượt mà theo chu kỳ (mặc định 3 phút) với Crossfade 1100ms & preload ảnh kế tiếp.
 * - Đồng bộ danh sách từ GitHub Cloud (`config/wallpapers.json`) + fallback jsDelivr CDN + 20 ảnh tích hợp sẵn.
 */
object SmartWallpaperEngine {
    private const val PREFS_NAME = "duytv_launcher_wallpaper_cache"
    private const val KEY_CACHED_JSON = "wallpapers_json"
    private const val KEY_ROTATE_INTERVAL = "rotate_interval"

    private const val REMOTE_URL = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/wallpapers.json"
    private const val CDN_FALLBACK_URL = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/wallpapers.json"

    val BUILTIN_CATALOG: Map<String, List<SmartWallpaperItem>> = mapOf(
        "spring_tet" to listOf(
            SmartWallpaperItem("sp1", "Hoa Anh Đào Nở Rộ", "https://images.unsplash.com/photo-1522383225653-ed111181a951?auto=format&fit=crop&w=1920&q=85", "spring_tet"),
            SmartWallpaperItem("sp2", "Anh Đào Bình Minh", "https://images.unsplash.com/photo-1490750967868-88aa4486c946?auto=format&fit=crop&w=1920&q=85", "spring_tet"),
            SmartWallpaperItem("sp3", "Thung Lũng Hoa Xuân", "https://images.unsplash.com/photo-1462275646964-a0e3386b89fa?auto=format&fit=crop&w=1920&q=85", "spring_tet"),
            SmartWallpaperItem("sp4", "Đèn Lồng Phố Đêm Tết", "https://images.unsplash.com/photo-1518998053901-5348d3961a04?auto=format&fit=crop&w=1920&q=85", "spring_tet")
        ),
        "summer" to listOf(
            SmartWallpaperItem("su1", "Vịnh Hạ Long Sớm Mai", "https://images.unsplash.com/photo-1528127269322-539801943592?auto=format&fit=crop&w=1920&q=85", "summer"),
            SmartWallpaperItem("su2", "Biển Xanh Nhiệt Đới", "https://images.unsplash.com/photo-1507525428034-b723cf961d3e?auto=format&fit=crop&w=1920&q=85", "summer"),
            SmartWallpaperItem("su3", "Vịnh Đảo Xanh Mùa Hạ", "https://images.unsplash.com/photo-1506929562872-bb421503ef21?auto=format&fit=crop&w=1920&q=85", "summer"),
            SmartWallpaperItem("su4", "Hoàng Hôn Trên Biển", "https://images.unsplash.com/photo-1473496169904-658ba7c44d8a?auto=format&fit=crop&w=1920&q=85", "summer")
        ),
        "autumn" to listOf(
            SmartWallpaperItem("au1", "Rừng Lá Vàng Nắng Thu", "https://images.unsplash.com/photo-1477414348463-c0eb7f1359b6?auto=format&fit=crop&w=1920&q=85", "autumn"),
            SmartWallpaperItem("au2", "Con Đường Mùa Thu", "https://images.unsplash.com/photo-1476820865390-c52aeebb9891?auto=format&fit=crop&w=1920&q=85", "autumn"),
            SmartWallpaperItem("au3", "Hồ Nước Rừng Thu", "https://images.unsplash.com/photo-1508739773434-c26b3d09e071?auto=format&fit=crop&w=1920&q=85", "autumn"),
            SmartWallpaperItem("au4", "Sương Sớm Đồi Lá Đỏ", "https://images.unsplash.com/photo-1441974231531-c6227db76b6e?auto=format&fit=crop&w=1920&q=85", "autumn")
        ),
        "winter_xmas" to listOf(
            SmartWallpaperItem("wi1", "Cực Quang Đêm Đông", "https://images.unsplash.com/photo-1531366936337-7c912a4589a7?auto=format&fit=crop&w=1920&q=85", "winter_xmas"),
            SmartWallpaperItem("wi2", "Rừng Thông Giáng Sinh", "https://images.unsplash.com/photo-1482517967863-00e15c9b44be?auto=format&fit=crop&w=1920&q=85", "winter_xmas"),
            SmartWallpaperItem("wi3", "Đỉnh Núi Tuyết Trắng", "https://images.unsplash.com/photo-1483921020237-2ff51e8e4b22?auto=format&fit=crop&w=1920&q=85", "winter_xmas"),
            SmartWallpaperItem("wi4", "Hồ Băng Hoàng Hôn Đông", "https://images.unsplash.com/photo-1491002052546-bf38f186af56?auto=format&fit=crop&w=1920&q=85", "winter_xmas")
        ),
        "night_ambient" to listOf(
            SmartWallpaperItem("ni1", "Đêm Cực Quang Xanh Ngọc", "https://images.unsplash.com/photo-1519681393784-d120267933ba?auto=format&fit=crop&w=1920&q=85", "night_ambient"),
            SmartWallpaperItem("ni2", "Dải Ngân Hà Đêm Khuya", "https://images.unsplash.com/photo-1419242902214-272b3f66ee7a?auto=format&fit=crop&w=1920&q=85", "night_ambient"),
            SmartWallpaperItem("ni3", "Hồ Tĩnh Lặng Chạng Vạng", "https://images.unsplash.com/photo-1470770841072-f978cf4d019e?auto=format&fit=crop&w=1920&q=85", "night_ambient"),
            SmartWallpaperItem("ni4", "Bầu Trời Sao Núi Đêm", "https://images.unsplash.com/photo-1506744038136-46273834b3fb?auto=format&fit=crop&w=1920&q=85", "night_ambient")
        )
    )

    fun parseCatalogJson(rawJson: String): Map<String, List<SmartWallpaperItem>> {
        val out = linkedMapOf<String, List<SmartWallpaperItem>>()
        try {
            val root = JSONObject(rawJson)
            for (seasonKey in listOf("spring_tet", "summer", "autumn", "winter_xmas", "night_ambient")) {
                val arr = root.optJSONArray(seasonKey) ?: continue
                val items = mutableListOf<SmartWallpaperItem>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("url", "").trim()
                    if (!url.startsWith("https://")) continue
                    items.add(
                        SmartWallpaperItem(
                            id = obj.optString("id", "${seasonKey}_$i"),
                            title = obj.optString("title", "Cảnh đẹp 4K"),
                            url = url,
                            seasonKey = seasonKey
                        )
                    )
                }
                if (items.isNotEmpty()) out[seasonKey] = items
            }
        } catch (_: Exception) {}
        return out
    }

    fun loadCachedCatalog(context: Context): Map<String, List<SmartWallpaperItem>> {
        val cached = try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_CACHED_JSON, null)
        } catch (_: Exception) { null }
        if (!cached.isNullOrBlank()) {
            val parsed = parseCatalogJson(cached)
            if (parsed.isNotEmpty()) return parsed
        }
        return BUILTIN_CATALOG
    }

    fun fetchRemoteCatalog(context: Context): Map<String, List<SmartWallpaperItem>>? {
        for (url in listOf(REMOTE_URL, CDN_FALLBACK_URL)) {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("User-Agent", "DuyTV-Launcher/2.1.0")
                }
                if (conn.responseCode in 200..299) {
                    val raw = conn.inputStream.bufferedReader().use { it.readText() }
                    conn.disconnect()
                    val parsed = parseCatalogJson(raw)
                    if (parsed.isNotEmpty()) {
                        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit().putString(KEY_CACHED_JSON, raw).apply()
                        return parsed
                    }
                } else {
                    conn.disconnect()
                }
            } catch (_: Exception) {}
        }
        return null
    }

    fun getRotateInterval(context: Context): WallpaperRotateInterval {
        return try {
            val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_ROTATE_INTERVAL, WallpaperRotateInterval.THREE_MIN.key)
            WallpaperRotateInterval.fromKey(raw)
        } catch (_: Exception) {
            WallpaperRotateInterval.THREE_MIN
        }
    }

    fun saveRotateInterval(context: Context, interval: WallpaperRotateInterval) {
        try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_ROTATE_INTERVAL, interval.key).apply()
        } catch (_: Exception) {}
    }

    /**
     * Chọn danh sách hình nền thông minh theo đúng mùa hiện tại + khung giờ đêm (21:00–05:00).
     */
    fun resolveActivePlaylist(
        effectiveSeason: LunarCalendar.SeasonMode,
        hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        catalog: Map<String, List<SmartWallpaperItem>> = BUILTIN_CATALOG
    ): List<SmartWallpaperItem> {
        val seasonKey = when (effectiveSeason) {
            LunarCalendar.SeasonMode.SPRING -> "spring_tet"
            LunarCalendar.SeasonMode.SUMMER -> "summer"
            LunarCalendar.SeasonMode.AUTUMN -> "autumn"
            LunarCalendar.SeasonMode.WINTER -> "winter_xmas"
            else -> null
        }
        val seasonalList = if (seasonKey != null) {
            catalog[seasonKey].orEmpty().ifEmpty { BUILTIN_CATALOG[seasonKey].orEmpty() }
        } else {
            listOf("winter_xmas", "spring_tet", "summer", "autumn")
                .mapNotNull { (catalog[it] ?: BUILTIN_CATALOG[it])?.firstOrNull() }
        }

        val isNightHours = hourOfDay >= 21 || hourOfDay < 5
        if (!isNightHours) return seasonalList

        val nightList = catalog["night_ambient"].orEmpty().ifEmpty { BUILTIN_CATALOG["night_ambient"].orEmpty() }
        // Ban đêm: xen kẽ ảnh mùa hiện tại + ảnh bầu trời đêm/cực quang dịu mắt
        val blended = mutableListOf<SmartWallpaperItem>()
        val maxLen = maxOf(seasonalList.size, nightList.size)
        for (i in 0 until maxLen) {
            seasonalList.getOrNull(i)?.let { blended.add(it) }
            nightList.getOrNull(i)?.let { blended.add(it) }
        }
        return blended.distinctBy { it.id }
    }
}
// [/VERIFIED-GOLDEN]
