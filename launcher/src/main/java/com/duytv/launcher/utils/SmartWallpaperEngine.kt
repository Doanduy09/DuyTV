package com.duytv.launcher.utils

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Calendar

// [VERIFIED-GOLDEN: smart-seasonal-daily-wallpaper-engine-v220 | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
data class SmartWallpaperItem(
    val id: String,
    val title: String,
    val url: String,
    val seasonKey: String
)

enum class WallpaperRotateInterval(val key: String, val intervalMs: Long, val shortLabel: String) {
    DAILY("daily", 86_400_000L, "Theo ngày"),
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

enum class WallpaperSourceMode(val key: String, val shortLabel: String, val description: String) {
    SMART_MIX("mix", "Mùa + Đẹp mỗi ngày", "Kết hợp ảnh đẹp Bing hôm nay + 4 mùa Việt Nam + đêm dịu mắt"),
    DAILY_BING("daily_bing", "Ảnh đẹp mỗi ngày", "Ảnh nghệ thuật thế giới Bing Photo of the Day tự đổi mỗi ngày"),
    SEASONAL_AUTO("seasonal", "4 Mùa Việt Nam", "Bộ sưu tập 40 ảnh nghệ thuật theo Xuân/Tết, Hạ, Thu, Đông & Đêm");

    fun next(): WallpaperSourceMode {
        val all = values()
        return all[(ordinal + 1) % all.size]
    }

    companion object {
        fun fromKey(raw: String?): WallpaperSourceMode =
            values().firstOrNull { it.key.equals(raw, ignoreCase = true) } ?: SMART_MIX
    }
}

/**
 * Động cơ Màn Hình Đẹp & Thông Minh v2.2.0 (Smart Seasonal + Daily Bing 4K Wallpapers):
 * - 40 ảnh nghệ thuật 1920x1080 tuyển chọn theo 4 mùa Việt Nam (Xuân/Tết, Hạ, Thu/Trung Thu, Đông/Giáng Sinh, Đêm 21h-5h).
 * - Tích hợp nguồn Bing Daily Photo of the Day tự động cập nhật ảnh nghệ thuật mới mỗi ngày 365 ngày/năm (cache đĩa 6 giờ,
 *   fallback GitHub `config/wallpapers.json` -> jsDelivr CDN -> 40 ảnh tích hợp sẵn -> ảnh offline).
 * - Hỗ trợ chế độ xoay theo chu kỳ (Theo ngày / 1 phút / 3 phút / 10 phút / Tắt) & lưu cache vào `cacheDir` (0 ANR trên Android 8).
 */
object SmartWallpaperEngine {
    private const val PREFS_NAME = "duytv_launcher_wallpaper_cache"
    private const val KEY_CACHED_JSON = "wallpapers_json"
    private const val KEY_ROTATE_INTERVAL = "rotate_interval"
    private const val KEY_SOURCE_MODE = "wallpaper_source_mode"

    private const val CATALOG_CACHE_FILE = "wallpapers_catalog_v22.json"
    private const val BING_CACHE_FILE = "bing_daily_cache_v1.json"
    private const val BING_CACHE_TTL_MS = 6L * 60L * 60L * 1000L

    private const val REMOTE_URL = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/wallpapers.json"
    private const val CDN_FALLBACK_URL = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/wallpapers.json"
    private const val BING_DAILY_API_URL = "https://www.bing.com/HPImageArchive.aspx?format=js&idx=0&n=8&mkt=en-US"
    private val REGEX_BING_COPYRIGHT = Regex("\\s*\\(©.*$")

    val BUILTIN_CATALOG: Map<String, List<SmartWallpaperItem>> = mapOf(
        "spring_tet" to listOf(
            SmartWallpaperItem("sp1", "Hoa Anh Đào Nở Rộ", "https://images.unsplash.com/photo-1522383225653-ed111181a951?auto=format&fit=crop&w=1920&q=90", "spring_tet"),
            SmartWallpaperItem("sp2", "Anh Đào Bình Minh", "https://images.unsplash.com/photo-1490750967868-88aa4486c946?auto=format&fit=crop&w=1920&q=90", "spring_tet"),
            SmartWallpaperItem("sp3", "Thung Lũng Hoa Xuân", "https://images.unsplash.com/photo-1462275646964-a0e3386b89fa?auto=format&fit=crop&w=1920&q=90", "spring_tet"),
            SmartWallpaperItem("sp4", "Đèn Lồng Phố Đêm Tết", "https://images.unsplash.com/photo-1518998053901-5348d3961a04?auto=format&fit=crop&w=1920&q=90", "spring_tet"),
            SmartWallpaperItem("sp5", "Phố Cổ Hội An Đèn Lồng", "https://images.unsplash.com/photo-1559592413-7cec4d0cae2b?auto=format&fit=crop&w=1920&q=90", "spring_tet"),
            SmartWallpaperItem("sp6", "Vườn Hoa Xuân Rực Rỡ", "https://images.unsplash.com/photo-1457530378978-8bac673b8062?auto=format&fit=crop&w=1920&q=90", "spring_tet"),
            SmartWallpaperItem("sp7", "Núi Phú Sĩ & Hoa Anh Đào", "https://images.unsplash.com/photo-1493976040374-85c8e12f0c0e?auto=format&fit=crop&w=1920&q=90", "spring_tet"),
            SmartWallpaperItem("sp8", "Hoa Đào Nở Sớm Mai", "https://images.unsplash.com/photo-1524413840807-0c3cb6fa808d?auto=format&fit=crop&w=1920&q=90", "spring_tet")
        ),
        "summer" to listOf(
            SmartWallpaperItem("su1", "Vịnh Hạ Long Sớm Mai", "https://images.unsplash.com/photo-1528127269322-539801943592?auto=format&fit=crop&w=1920&q=90", "summer"),
            SmartWallpaperItem("su2", "Biển Xanh Nhiệt Đới", "https://images.unsplash.com/photo-1507525428034-b723cf961d3e?auto=format&fit=crop&w=1920&q=90", "summer"),
            SmartWallpaperItem("su3", "Vịnh Đảo Xanh Mùa Hạ", "https://images.unsplash.com/photo-1506929562872-bb421503ef21?auto=format&fit=crop&w=1920&q=90", "summer"),
            SmartWallpaperItem("su4", "Hoàng Hôn Trên Biển", "https://images.unsplash.com/photo-1473496169904-658ba7c44d8a?auto=format&fit=crop&w=1920&q=90", "summer"),
            SmartWallpaperItem("su5", "Ninh Bình Non Nước Hữu Tình", "https://images.unsplash.com/photo-1557750255-c76072a7aad1?auto=format&fit=crop&w=1920&q=90", "summer"),
            SmartWallpaperItem("su6", "Bờ Biển Ngọc Lam", "https://images.unsplash.com/photo-1505118380757-91f5f5632de0?auto=format&fit=crop&w=1920&q=90", "summer"),
            SmartWallpaperItem("su7", "Đảo Xanh Nắng Vàng", "https://images.unsplash.com/photo-1519046904884-53103b34b206?auto=format&fit=crop&w=1920&q=90", "summer"),
            SmartWallpaperItem("su8", "Thác Nước Rừng Xanh", "https://images.unsplash.com/photo-1432405972618-c60b0225b8f9?auto=format&fit=crop&w=1920&q=90", "summer")
        ),
        "autumn" to listOf(
            SmartWallpaperItem("au1", "Rừng Lá Vàng Nắng Thu", "https://images.unsplash.com/photo-1477414348463-c0eb7f1359b6?auto=format&fit=crop&w=1920&q=90", "autumn"),
            SmartWallpaperItem("au2", "Con Đường Mùa Thu", "https://images.unsplash.com/photo-1476820865390-c52aeebb9891?auto=format&fit=crop&w=1920&q=90", "autumn"),
            SmartWallpaperItem("au3", "Hồ Nước Rừng Thu", "https://images.unsplash.com/photo-1508739773434-c26b3d09e071?auto=format&fit=crop&w=1920&q=90", "autumn"),
            SmartWallpaperItem("au4", "Sương Sớm Đồi Lá Đỏ", "https://images.unsplash.com/photo-1441974231531-c6227db76b6e?auto=format&fit=crop&w=1920&q=90", "autumn"),
            SmartWallpaperItem("au5", "Ruộng Bậc Thang Mùa Lúa Chín", "https://images.unsplash.com/photo-1509030450996-dd1a26dda07a?auto=format&fit=crop&w=1920&q=90", "autumn"),
            SmartWallpaperItem("au6", "Rừng Phong Lá Đỏ Chiều Thu", "https://images.unsplash.com/photo-1507041957456-9c397ce39c97?auto=format&fit=crop&w=1920&q=90", "autumn"),
            SmartWallpaperItem("au7", "Sương Mù Rừng Thông Đà Lạt", "https://images.unsplash.com/photo-1448375240586-882707db888b?auto=format&fit=crop&w=1920&q=90", "autumn"),
            SmartWallpaperItem("au8", "Trăng Rằm Đêm Trung Thu", "https://images.unsplash.com/photo-1532693322450-2cb5c511067d?auto=format&fit=crop&w=1920&q=90", "autumn")
        ),
        "winter_xmas" to listOf(
            SmartWallpaperItem("wi1", "Cực Quang Đêm Đông", "https://images.unsplash.com/photo-1531366936337-7c912a4589a7?auto=format&fit=crop&w=1920&q=90", "winter_xmas"),
            SmartWallpaperItem("wi2", "Hồ Tuyết Nắng Vàng Alps", "https://images.unsplash.com/photo-1517299321609-52687d1bc55a?auto=format&fit=crop&w=1920&q=90", "winter_xmas"),
            SmartWallpaperItem("wi3", "Đỉnh Núi Tuyết Trắng", "https://images.unsplash.com/photo-1483921020237-2ff51e8e4b22?auto=format&fit=crop&w=1920&q=90", "winter_xmas"),
            SmartWallpaperItem("wi4", "Hồ Băng Hoàng Hôn Đông", "https://images.unsplash.com/photo-1491002052546-bf38f186af56?auto=format&fit=crop&w=1920&q=90", "winter_xmas"),
            SmartWallpaperItem("wi5", "Thung Lũng Tuyết Trắng Nắng Mai", "https://images.unsplash.com/photo-1548777123-e216912df7d8?auto=format&fit=crop&w=1920&q=90", "winter_xmas"),
            SmartWallpaperItem("wi6", "Rừng Tuyết Trắng Bình Minh", "https://images.unsplash.com/photo-1478265409131-1f65c88f965c?auto=format&fit=crop&w=1920&q=90", "winter_xmas"),
            SmartWallpaperItem("wi7", "Đỉnh Tuyết Xanh Ngọc Bích", "https://images.unsplash.com/photo-1464822759023-fed622ff2c3b?auto=format&fit=crop&w=1920&q=90", "winter_xmas"),
            SmartWallpaperItem("wi8", "Dãy Alps Tuyết Phủ", "https://images.unsplash.com/photo-1454496522488-7a8e488e8606?auto=format&fit=crop&w=1920&q=90", "winter_xmas")
        ),
        "night_ambient" to listOf(
            SmartWallpaperItem("ni1", "Đêm Cực Quang Xanh Ngọc", "https://images.unsplash.com/photo-1519681393784-d120267933ba?auto=format&fit=crop&w=1920&q=90", "night_ambient"),
            SmartWallpaperItem("ni2", "Bờ Biển Xanh Chạng Vạng", "https://images.unsplash.com/photo-1507525428034-b723cf961d3e?auto=format&fit=crop&w=1920&q=90", "night_ambient"),
            SmartWallpaperItem("ni3", "Hồ Tĩnh Lặng Chạng Vạng", "https://images.unsplash.com/photo-1470770841072-f978cf4d019e?auto=format&fit=crop&w=1920&q=90", "night_ambient"),
            SmartWallpaperItem("ni4", "Bầu Trời Sao Núi Đêm", "https://images.unsplash.com/photo-1506744038136-46273834b3fb?auto=format&fit=crop&w=1920&q=90", "night_ambient"),
            SmartWallpaperItem("ni5", "Thành Phố Lung Linh Về Đêm", "https://images.unsplash.com/photo-1477959858617-67f85cf4f1df?auto=format&fit=crop&w=1920&q=90", "night_ambient"),
            SmartWallpaperItem("ni6", "Cực Quang Xanh Tím Bắc Cực", "https://images.unsplash.com/photo-1483347756197-71ef80e95f73?auto=format&fit=crop&w=1920&q=90", "night_ambient"),
            SmartWallpaperItem("ni7", "Đường Chân Trời Ánh Vàng", "https://images.unsplash.com/photo-1514565131-fce0801e5785?auto=format&fit=crop&w=1920&q=90", "night_ambient"),
            SmartWallpaperItem("ni8", "Cực Quang Đỉnh Núi Xanh Lam", "https://images.unsplash.com/photo-1531366936337-7c912a4589a7?auto=format&fit=crop&w=1920&q=90", "night_ambient")
        )
    )

    fun parseCatalogJson(rawJson: String): Map<String, List<SmartWallpaperItem>> {
        val out = linkedMapOf<String, List<SmartWallpaperItem>>()
        try {
            val root = JSONObject(rawJson)
            for (seasonKey in listOf("daily_bing", "spring_tet", "summer", "autumn", "winter_xmas", "night_ambient")) {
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

    /**
     * Phân tích JSON từ Bing Daily Wallpaper API (`HPImageArchive.aspx`):
     * - Ghép chuẩn `https://www.bing.com` cho đường dẫn tương đối (`urlbase` -> `_1920x1080.jpg`).
     * - Lọc sạch chú thích bản quyền `(© ...)` để tiêu đề gọn đẹp trên màn hình phòng khách.
     */
    fun parseBingDailyJson(rawJson: String): List<SmartWallpaperItem> {
        val out = mutableListOf<SmartWallpaperItem>()
        try {
            val root = JSONObject(rawJson)
            val arr = root.optJSONArray("images") ?: return emptyList()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val urlBase = obj.optString("urlbase", "").trim()
                val rawUrl = if (urlBase.isNotBlank()) "${urlBase}_1920x1080.jpg" else obj.optString("url", "").trim()
                if (rawUrl.isBlank()) continue
                val fullUrl = when {
                    rawUrl.startsWith("https://") -> rawUrl
                    rawUrl.startsWith("/") -> "https://www.bing.com$rawUrl"
                    else -> continue
                }
                val rawTitle = obj.optString("title", "").trim()
                val cleanCopyright = REGEX_BING_COPYRIGHT.replace(obj.optString("copyright", ""), "").trim()
                val label = when {
                    rawTitle.isNotBlank() && !rawTitle.equals("info", ignoreCase = true) -> "Bing Hôm Nay · $rawTitle"
                    cleanCopyright.isNotBlank() -> "Bing Hôm Nay · $cleanCopyright"
                    else -> "Bing Ảnh Đẹp Hôm Nay"
                }
                val startDate = obj.optString("startdate", "").trim().ifBlank { "$i" }
                out.add(
                    SmartWallpaperItem(
                        id = "bing_$startDate",
                        title = label,
                        url = fullUrl,
                        seasonKey = "daily_bing"
                    )
                )
            }
        } catch (_: Exception) {}
        return out
    }

    fun loadCachedCatalog(context: Context): Map<String, List<SmartWallpaperItem>> {
        try {
            val file = File(context.applicationContext.cacheDir, CATALOG_CACHE_FILE)
            if (file.exists() && file.length() in 16L..512_000L) {
                val parsed = parseCatalogJson(file.readText())
                if (parsed.isNotEmpty()) return parsed
            }
        } catch (_: Exception) {}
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

    fun loadCachedBingDaily(context: Context): List<SmartWallpaperItem> {
        return try {
            val file = File(context.applicationContext.cacheDir, BING_CACHE_FILE)
            if (file.exists() && file.length() in 16L..256_000L) {
                parseBingDailyJson(file.readText())
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun fetchRemoteCatalog(context: Context): Map<String, List<SmartWallpaperItem>>? {
        for (url in listOf(REMOTE_URL, CDN_FALLBACK_URL)) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 4000
                    readTimeout = 5000
                    setRequestProperty("User-Agent", "DuyTV-Launcher/2.2.0")
                }
                if (conn.responseCode in 200..299) {
                    val raw = conn.inputStream.bufferedReader().use { it.readText() }
                    val parsed = parseCatalogJson(raw)
                    if (parsed.isNotEmpty()) {
                        try {
                            File(context.applicationContext.cacheDir, CATALOG_CACHE_FILE).writeText(raw)
                        } catch (_: Exception) {}
                        return parsed
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { conn?.disconnect() } catch (_: Exception) {}
            }
        }
        return null
    }

    /**
     * Tải danh sách 8 ảnh đẹp Bing Daily mới nhất (cache đĩa 6 giờ trong `cacheDir`, không làm nghẽn SharedPreferences trên Android 8).
     */
    fun fetchBingDailyWallpapers(context: Context, forceRefresh: Boolean = false): List<SmartWallpaperItem> {
        val cacheFile = File(context.applicationContext.cacheDir, BING_CACHE_FILE)
        if (!forceRefresh && cacheFile.exists() && (System.currentTimeMillis() - cacheFile.lastModified()) < BING_CACHE_TTL_MS) {
            val cached = loadCachedBingDaily(context)
            if (cached.isNotEmpty()) return cached
        }
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(BING_DAILY_API_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 4000
                readTimeout = 5000
                setRequestProperty("User-Agent", "DuyTV-Launcher/2.2.0")
            }
            if (conn.responseCode in 200..299) {
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                val parsed = parseBingDailyJson(raw)
                if (parsed.isNotEmpty()) {
                    try { cacheFile.writeText(raw) } catch (_: Exception) {}
                    return parsed
                }
            }
        } catch (_: Exception) {
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
        return loadCachedBingDaily(context)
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

    fun getSourceMode(context: Context): WallpaperSourceMode {
        return try {
            val raw = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_SOURCE_MODE, WallpaperSourceMode.SMART_MIX.key)
            WallpaperSourceMode.fromKey(raw)
        } catch (_: Exception) {
            WallpaperSourceMode.SMART_MIX
        }
    }

    fun saveSourceMode(context: Context, mode: WallpaperSourceMode) {
        try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_SOURCE_MODE, mode.key).apply()
        } catch (_: Exception) {}
    }

    /**
     * Chọn vị trí ảnh cố định theo ngày dương lịch cho chế độ "Theo ngày" (không chia cho 0, tự đổi mới mỗi sáng 00:00).
     */
    fun selectDeterministicDailyIndex(
        year: Int,
        dayOfYear: Int,
        playlistSize: Int,
        sourceMode: WallpaperSourceMode = WallpaperSourceMode.SMART_MIX
    ): Int {
        if (playlistSize <= 0) return 0
        if (sourceMode == WallpaperSourceMode.DAILY_BING) return 0
        val seed = (year * 366 + dayOfYear).coerceAtLeast(0)
        return seed % playlistSize
    }

    /**
     * Chọn danh sách hình nền thông minh theo đúng mùa Việt Nam + ảnh đẹp mỗi ngày Bing Daily + khung giờ đêm (21:00–05:00).
     */
    fun resolveActivePlaylist(
        effectiveSeason: LunarCalendar.SeasonMode,
        hourOfDay: Int = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
        catalog: Map<String, List<SmartWallpaperItem>> = BUILTIN_CATALOG,
        sourceMode: WallpaperSourceMode = WallpaperSourceMode.SEASONAL_AUTO,
        dailyBingItems: List<SmartWallpaperItem> = emptyList()
    ): List<SmartWallpaperItem> {
        val effectiveBing = dailyBingItems.ifEmpty { catalog["daily_bing"].orEmpty() }
        if (sourceMode == WallpaperSourceMode.DAILY_BING && effectiveBing.isNotEmpty()) {
            return effectiveBing.distinctBy { it.id }
        }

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
        val baseSeasonal = if (!isNightHours) {
            seasonalList
        } else {
            val nightList = catalog["night_ambient"].orEmpty().ifEmpty { BUILTIN_CATALOG["night_ambient"].orEmpty() }
            val blended = mutableListOf<SmartWallpaperItem>()
            val maxLen = maxOf(seasonalList.size, nightList.size)
            for (i in 0 until maxLen) {
                seasonalList.getOrNull(i)?.let { blended.add(it) }
                nightList.getOrNull(i)?.let { blended.add(it) }
            }
            blended.distinctBy { it.id }
        }

        if (sourceMode == WallpaperSourceMode.SMART_MIX && effectiveBing.isNotEmpty()) {
            // Xen kẽ ảnh đẹp Bing hôm nay + ảnh theo mùa để vừa có cảnh đẹp mỗi ngày vừa giữ đúng không khí mùa Việt Nam!
            val mixed = mutableListOf<SmartWallpaperItem>()
            val maxLen = maxOf(effectiveBing.size, baseSeasonal.size)
            for (i in 0 until maxLen) {
                if (i < effectiveBing.size) mixed.add(effectiveBing[i])
                if (i < baseSeasonal.size) mixed.add(baseSeasonal[i])
            }
            return mixed.distinctBy { it.id }
        }

        return baseSeasonal
    }
}
// [/VERIFIED-GOLDEN]
