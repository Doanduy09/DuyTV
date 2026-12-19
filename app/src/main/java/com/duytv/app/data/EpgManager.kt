package com.duytv.app.data

import android.content.Context
import com.google.gson.JsonParser
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Request
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

// [VERIFIED-GOLDEN: realtime-epg-manager-v213 | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
/**
 * Bộ quản lý Lịch Phát Sóng Truyền Hình (EPG) 2 tầng:
 * 1. Lịch thời gian thực từ GitHub Auto-Pilot (`config/epg_vn.json`, ~25KB gzip) kèm thanh tiến trình chính xác từng phút.
 * 2. Lịch dự kiến ngoại tuyến (fallback 0ms khi mất mạng hoặc kênh địa phương chưa có XMLTV).
 */
object EpgManager {

    private const val REMOTE_EPG_URL = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/epg_vn.json"
    private const val REMOTE_EPG_CDN = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/epg_vn.json"
    private const val CACHE_FILE_NAME = "duytv_epg_vn_v1.json"
    private const val REFRESH_INTERVAL_MS = 3 * 60 * 60 * 1000L

    data class LiveProgramInfo(
        val title: String,
        val startSec: Long = 0L,
        val stopSec: Long = 0L,
        val isRealtime: Boolean = false
    ) {
        fun progressFraction(nowMs: Long): Float {
            if (!isRealtime || stopSec <= startSec) return 0f
            val nowSec = nowMs / 1000L
            return ((nowSec - startSec).toFloat() / (stopSec - startSec).toFloat()).coerceIn(0f, 1f)
        }

        fun formatTimeRange(): String {
            if (!isRealtime || startSec <= 0L || stopSec <= startSec) return ""
            val fmt = SimpleDateFormat("HH:mm", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("GMT+7")
            }
            return "${fmt.format(Date(startSec * 1000L))}–${fmt.format(Date(stopSec * 1000L))}"
        }
    }

    private val dynamicEpgCache = ConcurrentHashMap<String, String>()

    @Volatile
    private var realtimeChannels: Map<String, List<LiveProgramInfo>> = emptyMap()

    private val _epgRevision = MutableStateFlow(0)
    val epgRevision: StateFlow<Int> = _epgRevision.asStateFlow()

    @Volatile
    private var lastFetchTimeMs: Long = 0L

    private val refreshInFlight = AtomicBoolean(false)

    data class TimeSlot(
        val startHour: Int,
        val startMin: Int,
        val endHour: Int,
        val endMin: Int,
        val title: String
    ) {
        fun matches(hour: Int, minute: Int): Boolean {
            val currentMinutes = hour * 60 + minute
            val startMinutes = startHour * 60 + startMin
            val endMinutes = endHour * 60 + endMin
            return if (startMinutes <= endMinutes) {
                currentMinutes in startMinutes until endMinutes
            } else {
                currentMinutes >= startMinutes || currentMinutes < endMinutes
            }
        }
    }

    private val VTV1_SCHEDULE = listOf(
        TimeSlot(5, 30, 7, 0, "Chào Buổi Sáng"),
        TimeSlot(7, 0, 8, 30, "Bản Tin Tài Chính - Kinh Doanh"),
        TimeSlot(8, 30, 11, 30, "Chuyên Đề VTV1 Đặc Sắc"),
        TimeSlot(11, 30, 12, 15, "Thời Sự 12h & Tiêu Điểm"),
        TimeSlot(12, 15, 13, 0, "Phim Truyện VTV1"),
        TimeSlot(13, 0, 17, 30, "Việt Nam Hôm Nay & Văn Hóa Số"),
        TimeSlot(17, 30, 18, 30, "Chuyển Động 24h"),
        TimeSlot(18, 30, 19, 0, "Thể Thao 24/7 & Dự Báo Thời Tiết"),
        TimeSlot(19, 0, 19, 50, "Thời Sự 19h (Trực Tiếp)"),
        TimeSlot(19, 50, 20, 30, "Thời Sự Quốc Tế & Tiêu Điểm"),
        TimeSlot(20, 30, 21, 40, "Phim Truyện Giờ Vàng VTV1"),
        TimeSlot(21, 40, 22, 30, "Vấn Đề Hôm Nay & Thể Thao"),
        TimeSlot(22, 30, 5, 30, "Phim Tài Liệu & Đêm Khuya")
    )

    private val VTV3_SCHEDULE = listOf(
        TimeSlot(6, 0, 8, 0, "Cà Phê Sáng Cùng VTV3"),
        TimeSlot(8, 0, 11, 0, "Phim Truyện Buổi Sáng VTV3"),
        TimeSlot(11, 0, 12, 0, "Gameshow Truyền Hình Thực Tế"),
        TimeSlot(12, 0, 13, 0, "Phim Truyện Trưa VTV3"),
        TimeSlot(13, 0, 17, 0, "Gameshow & Ca Nhạc Giải Trí"),
        TimeSlot(17, 0, 18, 0, "Phim Truyện Châu Á"),
        TimeSlot(18, 0, 18, 45, "Chuyển Động 24h VTV3"),
        TimeSlot(18, 45, 19, 0, "Thông Điệp Cuộc Sống"),
        TimeSlot(19, 0, 20, 0, "Thời Sự 19h VTV"),
        TimeSlot(20, 0, 21, 30, "Phim Truyện Giờ Vàng VTV3"),
        TimeSlot(21, 30, 22, 45, "Show Truyền Hình Thực Tế Hot"),
        TimeSlot(22, 45, 6, 0, "Phim Truyện Đêm Khuya VTV3")
    )

    private val VTV2_SCHEDULE = listOf(
        TimeSlot(6, 0, 11, 30, "Khoa Học Giáo Dục & Đời Sống"),
        TimeSlot(11, 30, 13, 0, "Phim Truyện Khoa Học"),
        TimeSlot(13, 0, 19, 0, "Thế Giới Động Vật & Khám Phá"),
        TimeSlot(19, 0, 20, 30, "Bản Tin Y Tế & Sức Khỏe"),
        TimeSlot(20, 30, 22, 0, "Phim Truyện VTV2"),
        TimeSlot(22, 0, 6, 0, "Khám Phá Thế Giới Đêm")
    )

    private val HTV7_SCHEDULE = listOf(
        TimeSlot(6, 0, 8, 0, "Chào Ngày Mới HTV7"),
        TimeSlot(8, 0, 11, 30, "Phim Truyện HTV7"),
        TimeSlot(11, 30, 12, 30, "Chương Trình 60 Giây Trưa"),
        TimeSlot(12, 30, 18, 30, "Gameshow HTV7 & Phim Chiều"),
        TimeSlot(18, 30, 19, 0, "Chương Trình 60 Giây Tối"),
        TimeSlot(19, 0, 20, 30, "Gameshow Ăn Khách HTV7"),
        TimeSlot(20, 30, 22, 30, "Phim Truyện Giờ Vàng HTV7"),
        TimeSlot(22, 30, 6, 0, "Thế Giới Muôn Màu & Phim Đêm")
    )

    private val HTV9_SCHEDULE = listOf(
        TimeSlot(6, 0, 7, 0, "Thời Sự Buổi Sáng HTV9"),
        TimeSlot(7, 0, 11, 30, "Tạp Chí Kinh Tế & Đô Thị"),
        TimeSlot(11, 30, 12, 30, "Thời Sự 11h30 HTV9"),
        TimeSlot(12, 30, 17, 30, "Phim Truyện Việt Nam"),
        TimeSlot(17, 30, 18, 30, "Thời Sự 18h30"),
        TimeSlot(18, 30, 20, 0, "Chương Trình 60 Giây Tối"),
        TimeSlot(20, 0, 21, 30, "Thời Sự 20h & Tiêu Điểm"),
        TimeSlot(21, 30, 22, 30, "Phim Tài Liệu HTV9"),
        TimeSlot(22, 30, 6, 0, "Thời Sự Quốc Tế & Phim Đêm")
    )

    private val SPORTS_SCHEDULE = listOf(
        TimeSlot(6, 0, 10, 0, "Highlight Bóng Đá Ngoại Hạng Anh & Cúp C1"),
        TimeSlot(10, 0, 12, 30, "Tạp Chí Thể Thao Quốc Tế & Phân Tích"),
        TimeSlot(12, 30, 17, 0, "Phát Lại Trận Cầu Tâm Điểm Cuối Tuần"),
        TimeSlot(17, 0, 19, 0, "Bản Tin Thể Thao 24/7 & Điểm Tin Nóng"),
        TimeSlot(19, 0, 20, 30, "Bình Luận Trước Trận Đấu & Đội Hình"),
        TimeSlot(20, 30, 23, 30, "🔴 Trực Tiếp Trận Cầu Tâm Điểm Đỉnh Cao"),
        TimeSlot(23, 30, 6, 0, "Tổng Hợp Bàn Thắng & Khoảnh Khắc Vàng")
    )

    private val THVL_SCHEDULE = listOf(
        TimeSlot(6, 0, 8, 30, "Lời Chào Buổi Sáng & Tin Tức"),
        TimeSlot(8, 30, 11, 30, "Phim Truyện Miền Tây THVL"),
        TimeSlot(11, 30, 12, 30, "Thời Sự THVL"),
        TimeSlot(12, 30, 18, 30, "Phim Truyện Đặc Sắc & Ca Nhạc"),
        TimeSlot(18, 30, 19, 0, "Thời Sự Truyền Hình Vĩnh Long"),
        TimeSlot(19, 0, 20, 0, "Chuyện Hôm Nay THVL"),
        TimeSlot(20, 0, 21, 30, "Phim Truyện Giờ Vàng Miền Tây THVL1"),
        TimeSlot(21, 30, 22, 30, "Gameshow THVL"),
        TimeSlot(22, 30, 6, 0, "Phim Truyện Khuya THVL")
    )

    const val UNKNOWN = "Chưa có lịch phát sóng"
    private val channelId = Regex("""(?<![a-z0-9])(vtv|htv|thvl)\s*([0-9]+)""")
    private val diacriticsRegex = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val bracketParenRegex = Regex("""\[[^\]]*]|\([^)]*\)""")
    private val qualityWordsRegex = Regex("""\b(hd|fhd|uhd|sd|4k|1080p|720p|hevc|h265|vn|vietnam|kenh|channel|du phong|backup|server\s*\d+|s\d+|vie\s*channel)\b""")
    private val nonAlnumRegex = Regex("[^a-z0-9]+")
    private val sctvNumRegex = Regex("""\bsctv\s*0?(\d{1,2})\b""")
    private val vtvNumRegex = Regex("""\bvtv\s*0?(\d{1,2})\b""")
    private val thvlNumRegex = Regex("""\b(?:thvl|vinh\s*long)\s*0?(\d{1,2})\b""")
    private val htvNumRegex = Regex("""\bhtv\s*0?(\d{1,2})\b""")
    private val vtcNumRegex = Regex("""\bvtc\s*0?(\d{1,2})\b""")
    private val hanoi1Regex = Regex("""\b(?:hanoi|ha\s*noi)\s*(?:tv\s*)?0?1\b""")
    private val hanoi2Regex = Regex("""\b(?:hanoi|ha\s*noi)\s*(?:tv\s*)?0?2\b""")

    /** Chuẩn hóa tên kênh khớp 1-1 với khóa trong `config/epg_vn.json` (chống đụng độ VTV1/VTV10, SCTV2/SCTV20). */
    internal fun normalizeEpgChannelKey(rawName: String): String {
        if (rawName.isBlank()) return ""
        val noDiacritics = Normalizer.normalize(rawName, Normalizer.Form.NFD)
            .replace(diacriticsRegex, "")
            .replace('đ', 'd')
            .replace('Đ', 'd')
            .lowercase(Locale.US)
        val cleaned = noDiacritics
            .replace(bracketParenRegex, " ")
            .replace(qualityWordsRegex, " ")
            .replace(nonAlnumRegex, " ")
            .trim()
        val compact = cleaned.replace(" ", "")

        if (compact.contains("sctvphim") || compact.contains("sctvpth")) return "sctvpth"
        sctvNumRegex.find(cleaned)?.let { return "sctv${it.groupValues[1]}" }
        vtvNumRegex.find(cleaned)?.let { return "vtv${it.groupValues[1]}" }
        thvlNumRegex.find(cleaned)?.let { return "thvl${it.groupValues[1]}" }
        if (!cleaned.contains("htvc")) {
            htvNumRegex.find(cleaned)?.let { return "htv${it.groupValues[1]}" }
        }
        vtcNumRegex.find(cleaned)?.let { return "vtc${it.groupValues[1]}" }

        return when {
            compact.contains("htvthethao") -> "htvthethao"
            compact.contains("vtvcantho") -> "vtvcantho"
            compact.startsWith("thdt1") || compact.contains("dongthap1") || compact == "dongthap" || compact == "thdt" -> "dongthap1"
            hanoi1Regex.containsMatchIn(cleaned) || compact == "h1" -> "hanoi1"
            hanoi2Regex.containsMatchIn(cleaned) || compact == "h2" -> "hanoi2"
            compact.contains("danang1") || compact == "drt1" || compact == "danangtv1" -> "danang1"
            compact.contains("cantho") || compact == "thtpct" -> "cantho"
            compact.contains("camau") || compact == "ctvcamau" -> "camau"
            compact.contains("nghean") || compact == "ntvnghean" -> "nghean"
            compact.contains("thainguyen") || compact == "tntv" -> "thainguyen"
            compact.contains("tayninh") || compact == "ttv11" -> "tayninh"
            compact.contains("langson") || compact == "lstv" -> "langson"
            compact.contains("bacninh") || compact == "btvbacninh" -> "bacninh"
            compact.contains("angiang") || compact == "atvangiang" -> "angiang"
            compact.contains("huetrt") || compact.contains("thuathienhue") || compact == "trt" -> "hue"
            compact.startsWith("antv") || compact.contains("anninh") -> "antv"
            compact.startsWith("qpvn") || compact.contains("quocphong") -> "qpvn"
            else -> compact
        }
    }

    /** Nạp JSON lịch phát sóng nén từ GitHub Auto-Pilot (`config/epg_vn.json`). */
    fun loadRealtimeEpgJson(rawJson: String): Int {
        if (rawJson.isBlank()) return 0
        return try {
            val root = JsonParser.parseString(rawJson).asJsonObject
            val chObj = root.getAsJsonObject("channels") ?: return 0
            val parsed = HashMap<String, List<LiveProgramInfo>>(chObj.size())
            for ((key, value) in chObj.entrySet()) {
                if (!value.isJsonArray) continue
                val arr = value.asJsonArray
                val list = ArrayList<LiveProgramInfo>(arr.size())
                for (elem in arr) {
                    if (!elem.isJsonArray) continue
                    val tuple = elem.asJsonArray
                    if (tuple.size() < 3) continue
                    val start = try { tuple[0].asLong } catch (_: Exception) { 0L }
                    val stop = try { tuple[1].asLong } catch (_: Exception) { 0L }
                    val title = try { tuple[2].asString.trim() } catch (_: Exception) { "" }
                    if (start > 0L && stop > start && title.isNotBlank()) {
                        list.add(LiveProgramInfo(title = title, startSec = start, stopSec = stop, isRealtime = true))
                    }
                }
                if (list.isNotEmpty()) {
                    list.sortBy { it.startSec }
                    parsed[key.lowercase(Locale.US)] = list
                }
            }
            if (parsed.isNotEmpty()) {
                realtimeChannels = parsed
                _epgRevision.value = _epgRevision.value + 1
            }
            parsed.size
        } catch (_: Exception) {
            0
        }
    }

    /** Đọc cache đĩa 0ms rồi đồng bộ ngầm `epg_vn.json` từ GitHub (giới hạn tối đa 1 lần / 3 giờ). */
    fun initAndRefreshAsync(context: Context, force: Boolean = false) {
        val appCtx = context.applicationContext
        val cacheFile = File(appCtx.cacheDir, CACHE_FILE_NAME)
        val now = System.currentTimeMillis()
        val needsCacheHydrate = realtimeChannels.isEmpty()
        val needsNetworkRefresh = force || lastFetchTimeMs <= 0L || (now - lastFetchTimeMs) >= REFRESH_INTERVAL_MS
        if (!needsCacheHydrate && !needsNetworkRefresh) return
        if (!refreshInFlight.compareAndSet(false, true)) return

        Thread({
            try {
                if (realtimeChannels.isEmpty() && cacheFile.exists()) {
                    try {
                        loadRealtimeEpgJson(cacheFile.readText(Charsets.UTF_8))
                    } catch (_: Exception) {}
                }
                if (!needsNetworkRefresh) return@Thread
                val client = com.duytv.app.util.SharedHttpClients.baseClient
                for (url in listOf(REMOTE_EPG_URL, REMOTE_EPG_CDN)) {
                    try {
                        val req = Request.Builder()
                            .url(url)
                            .header("User-Agent", "DuyTV-EPG/2.13.0")
                            .build()
                        val ok = client.newCall(req).execute().use { res ->
                            if (res.isSuccessful) {
                                val text = res.body?.string().orEmpty()
                                val count = loadRealtimeEpgJson(text)
                                if (count > 0) {
                                    lastFetchTimeMs = System.currentTimeMillis()
                                    try { cacheFile.writeText(text, Charsets.UTF_8) } catch (_: Exception) {}
                                    true
                                } else false
                            } else false
                        }
                        if (ok) break
                    } catch (_: Exception) {}
                }
            } finally {
                refreshInFlight.set(false)
            }
        }, "duytv-epg-sync").apply { isDaemon = true }.start()
    }

    private fun scheduleFor(normalized: String): List<TimeSlot>? {
        val id = channelId.find(normalized)?.groupValues?.drop(1)?.joinToString("")
        return when {
            id == "vtv1" -> VTV1_SCHEDULE
            id == "vtv3" -> VTV3_SCHEDULE
            id == "vtv2" -> VTV2_SCHEDULE
            id == "htv7" -> HTV7_SCHEDULE
            id == "htv9" -> HTV9_SCHEDULE
            id == "thvl1" || normalized == "thvl" || normalized == "vĩnh long" -> THVL_SCHEDULE
            id != null -> null
            normalized.contains("sport") || normalized.contains("thể thao") ||
                normalized.contains("football") || normalized.contains("bongda") -> SPORTS_SCHEDULE
            else -> null
        }
    }

    private fun lookupRealtime(channelName: String, timestampMs: Long, next: Boolean): LiveProgramInfo? {
        val normKey = normalizeEpgChannelKey(channelName)
        if (normKey.isBlank()) return null
        val list = realtimeChannels[normKey] ?: return null
        val nowSec = timestampMs / 1000L
        val curIdx = list.indexOfFirst { nowSec in it.startSec until it.stopSec }
        if (curIdx >= 0) {
            return if (next) list.getOrNull(curIdx + 1) else list[curIdx]
        }
        return null
    }

    fun getCurrentProgramInfo(channelName: String, timestampMs: Long = System.currentTimeMillis()): LiveProgramInfo? {
        val key = channelName.trim().lowercase()
        dynamicEpgCache[key]?.let { return LiveProgramInfo(title = it, isRealtime = true) }
        lookupRealtime(channelName, timestampMs, next = false)?.let { return it }
        val schedule = scheduleFor(key) ?: return null
        val clock = Calendar.getInstance(TimeZone.getTimeZone("GMT+7")).apply { timeInMillis = timestampMs }
        val index = schedule.indexOfFirst { it.matches(clock.get(Calendar.HOUR_OF_DAY), clock.get(Calendar.MINUTE)) }
        if (index < 0) return null
        return LiveProgramInfo(title = schedule[index].title, isRealtime = false)
    }

    private fun lookup(channelName: String, timestampMs: Long, next: Boolean): String {
        val key = channelName.trim().lowercase()
        dynamicEpgCache[key]?.let { return if (next) UNKNOWN else it }
        lookupRealtime(channelName, timestampMs, next)?.let { return it.title }
        val schedule = scheduleFor(key) ?: return UNKNOWN
        val clock = Calendar.getInstance(TimeZone.getTimeZone("GMT+7")).apply { timeInMillis = timestampMs }
        val index = schedule.indexOfFirst { it.matches(clock.get(Calendar.HOUR_OF_DAY), clock.get(Calendar.MINUTE)) }
        if (index < 0) return UNKNOWN
        return schedule[if (next) (index + 1) % schedule.size else index].title
    }

    fun getCurrentProgram(channelName: String, timestampMs: Long = System.currentTimeMillis()) =
        lookup(channelName, timestampMs, next = false)

    fun getNextProgram(channelName: String, timestampMs: Long = System.currentTimeMillis()) =
        lookup(channelName, timestampMs, next = true)

    fun updateDynamicEpg(channelKey: String, programTitle: String) {
        if (channelKey.isNotBlank() && programTitle.isNotBlank()) {
            dynamicEpgCache[channelKey.lowercase().trim()] = programTitle.trim()
        }
    }

    internal fun clearRealtimeCacheForTest() {
        realtimeChannels = emptyMap()
        dynamicEpgCache.clear()
    }
}
// [/VERIFIED-GOLDEN]
