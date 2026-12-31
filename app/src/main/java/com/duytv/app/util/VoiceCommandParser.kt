package com.duytv.app.util

import com.duytv.app.data.TvChannel
import com.duytv.app.data.MovieRepository
import com.duytv.app.data.AppCacheManager
import java.text.Normalizer
import java.util.regex.Pattern

sealed class VoiceCommand {
    data class SwitchChannel(val index: Int, val channel: TvChannel) : VoiceCommand()
    object NextChannel : VoiceCommand()
    object PreviousChannel : VoiceCommand()
    object Pause : VoiceCommand()
    object Resume : VoiceCommand()
    object SwitchBackupSource : VoiceCommand()
    object ToggleStretch : VoiceCommand()
    data class SearchMovie(val query: String) : VoiceCommand()
    data class OpenMovie(val query: String) : VoiceCommand()
    data class BrowseCategory(val categoryId: String, val categoryName: String) : VoiceCommand()
    object AskFootballAdvisor : VoiceCommand()
    
    // 🎬 Điều khiển video chuyên sâu (Deep Playback NLP)
    data class SeekTo(val positionMs: Long, val label: String) : VoiceCommand()
    data class SeekDelta(val deltaSeconds: Int, val label: String) : VoiceCommand()
    data class SwitchEpisode(val episodeNumber: Int) : VoiceCommand()
    object NextEpisode : VoiceCommand()
    object PreviousEpisode : VoiceCommand()
    data class SetPlaybackSpeed(val speed: Float, val label: String) : VoiceCommand()
    object ToggleClearDialog : VoiceCommand()
    object ToggleSubtitle : VoiceCommand()
    object SwitchAudioTrack : VoiceCommand()
    object SkipIntro : VoiceCommand()

    // 💡 Tiện ích thông minh (Smart Utilities)
    data class SetSleepTimer(val minutes: Int, val label: String) : VoiceCommand()
    object ToggleNightMode : VoiceCommand()
    object ActivateScreenOffAudio : VoiceCommand()
    object ToggleTouchLock : VoiceCommand()
    object EnterPip : VoiceCommand()
    object CycleCinematicFilter : VoiceCommand()
    object ShowDiagnostics : VoiceCommand()
    object ContinueWatching : VoiceCommand()
    data class SwitchDubbingMode(val preferDub: Boolean? = null) : VoiceCommand()

    // 🌐 Lệnh điều khiển toàn năng hệ thống TV & Mở mọi ứng dụng
    data class OpenApp(val target: String) : VoiceCommand()
    enum class SettingType { WIFI, BLUETOOTH, SOUND, DISPLAY, APPS, SYSTEM, DATE, ACCESSIBILITY }
    data class OpenSetting(val settingType: SettingType) : VoiceCommand()
    data class YouTubeSearch(val query: String) : VoiceCommand()
    data class AdjustVolume(
        val isIncrease: Boolean,
        val deltaPercent: Int = 15,
        val scaleFactor: Float? = null
    ) : VoiceCommand()
    data class SetVolumePercent(
        val percent: Int,
        val directionHint: Int = 0
    ) : VoiceCommand()
    object ToggleMute : VoiceCommand()
    enum class SystemActionType { HOME, BACK, POWER, WAKEUP, RECENTS, QUICK_SETTINGS, SCREENSHOT }
    data class SystemAction(val type: SystemActionType) : VoiceCommand()
    data class SwitchHdmiInput(val inputQuery: String) : VoiceCommand()
    enum class MediaKeyAction { PLAY_PAUSE, NEXT, PREVIOUS, FAST_FORWARD, REWIND }
    data class GlobalMediaControl(val action: MediaKeyAction) : VoiceCommand()
    data class UiClickText(val targetText: String) : VoiceCommand()
    data class UiScroll(val forward: Boolean) : VoiceCommand()
    data class RenameDevice(val newName: String) : VoiceCommand()
    
    data class Unknown(val rawText: String) : VoiceCommand()
}

enum class PartialDispatchMode {
    INSTANT,
    SHORT_CONFIRM,
    WAIT_MORE
}

data class PartialDispatchPlan(
    val mode: PartialDispatchMode,
    val delayMs: Long
)

object VoiceCommandParser {

    private val VIETNAMESE_SINGLE_DIGITS = mapOf(
        "chín" to 9, "tám" to 8, "bảy" to 7, "bẩy" to 7,
        "sáu" to 6, "năm" to 5, "lăm" to 5, "bốn" to 4, "tư" to 4,
        "ba" to 3, "hai" to 2, "một" to 1, "mốt" to 1
    )

    // Pre-compiled Regexes (0ms allocation — tránh re-compile hàng chục nghìn Regex trên Main Thread khi duyệt 900+ kênh TV!)
    private val REGEX_ONE_HUNDRED = Regex("(?<!\\p{L})một\\s+trăm(?!\\p{L})")
    private val REGEX_CHUC = Regex("(?<!\\p{L})(một|hai|ba|bốn|tư|năm|sáu|bảy|bẩy|tám|chín)\\s+chục(?!\\p{L})")
    private val REGEX_BARE_CHUC = Regex("(?<!\\p{L})(thêm|bớt|lên|xuống|tăng|giảm|hạ|cỡ|tầm|khoảng|mức|về)\\s+chục(?!\\p{L})")
    private val REGEX_TENS_UNIT = Regex("(?<!\\p{L})(hai|ba|bốn|năm|sáu|bảy|bẩy|tám|chín)\\s+mươi(?:\\s+(một|mốt|hai|ba|bốn|tư|năm|lăm|sáu|bảy|bẩy|tám|chín))?(?!\\p{L})")
    private val REGEX_SHORT_COMPOUND = Regex("(?<!\\p{L})(hai|ba|bốn|năm|sáu|bảy|bẩy|tám|chín)\\s+(lăm|mốt|tư)(?!\\p{L})")
    private val REGEX_TEENS = Regex("(?<!\\p{L})mười\\s+(một|mốt|hai|ba|bốn|tư|năm|lăm|sáu|bảy|bẩy|tám|chín)(?!\\p{L})")
    private val REGEX_SINGLE_NUMBERS = listOf(
        Regex("(?<!\\p{L})mười(?!\\p{L})") to "10",
        Regex("(?<!\\p{L})chín(?!\\p{L})") to "9",
        Regex("(?<!\\p{L})tám(?!\\p{L})") to "8",
        Regex("(?<!\\p{L})b[ảẩ]y(?!\\p{L})") to "7",
        Regex("(?<!\\p{L})sáu(?!\\p{L})") to "6",
        Regex("(?<!\\p{L})năm(?!\\p{L})") to "5",
        Regex("(?<!\\p{L})bốn(?!\\p{L})") to "4",
        Regex("(?<=(?:kênh|đài|tập|số|thứ|phần|mùa|vtv|htv|vtc|thvl|sctv|btv|hdmi|av)\\s)tư(?!\\p{L})") to "4",
        Regex("(?<!\\p{L})ba(?!\\p{L})") to "3",
        Regex("(?<!\\p{L})hai(?!\\p{L})") to "2",
        Regex("(?<!\\p{L})m[ộố]t(?!\\p{L})") to "1"
    )
    private val REGEX_ZERO_IN_CONTEXT = Regex("(?<!\\p{L})(âm lượng|âm thanh|loa|tiếng|volume|mức|về|còn|tới|đến|tầm|cỡ|khoảng|thành|đặt|chỉnh|vặn|để|nhỏ|giảm|xuống|số|tập|phút|giây)\\s+không(?!\\p{L})")
    private val REGEX_VE_MO = Regex("(?<!\\p{L})về\\s+mo(?!\\p{L})")
    private val REGEX_THUYET_MIN = Regex("(?<!\\p{L})thuyết\\s+min(?!\\p{L})")
    private val REGEX_O_DAI_KENH = Regex("(?<!\\p{L})(em\\s+)?ở\\s+(đài|kênh)(?!\\p{L})")
    private val REGEX_BAI_CHANNEL = Regex("\\b(mở|bật|xem|chiếu|chuyển|nghe)?\\s*(bài|bài\\s+hát)\\s+(htv|vtv|vtc|thvl|sctv|k\\+|thdt|đồng tháp|vĩnh long|today|btv|kênh)")
    private val REGEX_HAY_TYPO_MID = Regex("\\b(hải|tải|thử)\\s+(mở|bật|tăng|giảm|tìm|xem|chiếu|phát|chuyển|chạy|vào)\\b")
    private val REGEX_HAY_TYPO_START = Regex("^\\s*(hải|tải|thử)\\s+")
    private val REGEX_MERGE_CHANNEL_DIGITS = Regex("(?<!\\p{L})(vtv|htv|vtc|thvl|sctv|ctv|btv|thdt|on|k)\\s+(\\d+)")
    private val REGEX_CLIPPED_VTV_CHANNEL = Regex("^(?:(?:mở|bật|xem|chuyển|chiếu|coi)\\s+(?:cho\\s+(?:anh|em)\\s+)?)?(?:kênh\\s+|đài\\s+)?(?:tivi|tv|tê\\s*vê)\\s*([1-9])(?!\\d)(?:\\s+(?:cho\\s+(?:anh|em)|đi|nhé|nha|giúp\\s+(?:anh|em)))?$")
    private val REGEX_QUICK_NAMED_CH = Regex("(?:\\b|(?<=\\D))(?:vtv|htv|vtc|thvl|sctv|ctv|btv|thdt|on|k)\\s*\\d+\\b")
    private val REGEX_QUICK_NUM_CH = Regex("\\b(?:kênh|đài|số)\\s*\\d+\\b")
    private val REGEX_RENAME_DEVICE = Regex("^(?:đổi|đặt|gọi|lưu)\\s+tên\\s+(?:tivi|tv|thiết bị|box|tivi box|máy)(?:\\s+này)?\\s+(?:thành|là)\\s+(.+)$")
    private val REGEX_NON_ALNUM = Regex("[^a-z0-9]")
    private val REGEX_SPECIFIC_SCTV = Regex("(?:sctv|ctv|s\\s*c\\s*t\\s*v|sc\\s*tv|xctv|et\\s*xe\\s*te\\s*ve)\\s*(\\d{1,2})(?!\\d)")
    private val REGEX_LANGUAGE_TIENG = Regex("tiếng\\s+(?:anh|việt|hàn|nhật|trung|pháp|đức|nga|thái|hoa|tây ban nha)")
    private val REGEX_DURATION_TIENG = Regex("\\b\\d+\\s*(?:tiếng|giờ|phút|giây)\\b")
    private val REGEX_NON_VOL_NUMBERS = Regex("(?:kênh|đài|tập|vtv|htv|thvl|sctv|vtc|btv|hdmi|av)\\s*\\d+|\\b\\d+\\s*(?:giây|phút|giờ|tiếng|tập|kênh)\\b")
    private val REGEX_GENTLE_QUANTIFIER = Regex("(?:một|1)\\s*(?:chút|tí|tẹo|xíu|ít)")
    private val REGEX_VOL_NUMBER = Regex("\\b(\\d{1,3})\\s*(%|phần trăm|nấc|bậc|đơn vị|độ|mức|nữa)?")
    private val REGEX_DELTA_DI_NUM = Regex("(?:giảm|nhỏ|hạ|xuống)\\s+(?:bớt\\s+)?đi\\s+\\d+")
    private val REGEX_TOO_QUIET_COMPLAINT = Regex("(?:nhỏ|bé|khẽ|yếu)\\s*(?:quá|thế|vậy|dữ|lắm|xíu\\s+à)")
    private val REGEX_TOO_LOUD_COMPLAINT = Regex("(?:to|lớn|ồn|vang|chói)\\s*(?:quá|thế|vậy|dữ|lắm|trời)")
    private val REGEX_STANDALONE_VOL_NUM = Regex("(?:(?:tăng|giảm|hạ|vặn|chỉnh|đặt|mức|cho\\s+lên|cho\\s+xuống|to\\s+lên|lớn\\s+lên|nhỏ\\s+xuống|nhỏ\\s+lại|nhỏ\\s+còn|nhỏ\\s+tầm|nhỏ\\s+cỡ|lên\\s+mức|xuống\\s+mức|về\\s+mức)\\s+(?:lên|xuống|thêm|bớt|đi|về|mức|tầm|cỡ|khoảng|còn|tới|đến)?\\s*\\d{1,3}|\\b\\d{1,3}\\s*(?:%|phần trăm))")
    private val REGEX_CONTINUE_WATCHING = Regex("^(?:mở|xem|coi|phát)?\\s*(?:tiếp|lại)?\\s*(?:bộ\\s*)?phim\\s*(?:đang\\s*(?:xem|coi)|hôm\\s*qua|hôm\\s*trước|vừa\\s*rồi|dở)(?:\\s*(?:đi|nhé|nha|giúp anh|cho anh))?$")
    private val REGEX_RENAME_SUFFIX = Regex("\\s+(?:đi em|nhé|nha|cho anh|giúp anh|đi)$")
    private val REGEX_WHITESPACE = Regex("\\s+")
    private val REGEX_SEEK_TIME_UNIT = Regex("\\d+\\s*(?:giây|s|phút|p)")
    private val REGEX_POWER_OFF_AFTER = Regex("tắt\\s+(?:tivi|tv|màn hình)\\s+sau")
    private val REGEX_HDMI_INPUT = Regex("(?:chuyển|mở|vào|sang|đổi)\\s*(?:cổng|đầu vào|ngõ)?\\s*(hdmi\\s*\\d*|av\\s*\\d*|tivi tuner|đầu thu)")
    private val REGEX_UI_CLICK = Regex("^(?:bấm vào|nhấn vào|chọn mục|bấm nút|nhấn nút|chọn nút|bấm|nhấn)\\s+(.+)$")
    private val REGEX_EPISODE_NUM = Regex("(?:mở\\s+tập|xem\\s+tập|phát\\s+tập|chuyển\\s+tập|tập\\s+số|tập)\\s*(\\d+)")
    private val REGEX_SEEK_TO = Regex("(?:tua\\s+(?:tới|đến|qua)|nhảy\\s+(?:tới|đến))\\s*(?:(\\d+)\\s*(?:giờ|tiếng)\\s*(?:(\\d+)\\s*(?:phút|p)?)?|(?:phút\\s+(?:thứ\\s+)?|giây\\s+thứ\\s+)(\\d+))")
    private val REGEX_SPEED_X = Regex("\\d+(?:\\.\\d+)?\\s*x\\b")
    private val REGEX_SEEK_FORWARD = Regex("(?:tua\\s+(?:qua|nhanh|tới|thêm|đi)?|nhanh)\\s+(\\d+)\\s*(giây|s|phút|p)?")
    private val REGEX_SEEK_BACK = Regex("(?:tua\\s+lại|lùi\\s+lại|lùi|xem\\s+lại|quay\\s+lại)\\s+(\\d+)\\s*(giây|s|phút|p)?")
    private val REGEX_SLEEP_TIMER = Regex("(?:hẹn\\s+giờ\\s+tắt(?:\\s+(?:tivi|tv|màn hình))?|hẹn\\s+giờ\\s+ngủ|tắt(?:\\s+(?:tivi|tv|màn hình))?\\s+sau|tự\\s+tắt(?:\\s+sau)?|hẹn\\s+giờ)\\s*(\\d+)?\\s*(phút|tiếng|giờ)?")
    private val REGEX_CHANNEL_NUMBER_ONLY = Regex("^\\s*(?:kênh\\s+|số\\s+)?(\\d{1,3})\\s*$")
    private val REGEX_SPECIFIC_THVL = Regex("(?:thvl|vinh\\s*long)\\s*([1-5])")
    private val REGEX_EXTENDABLE_CHANNEL = Regex("(?:(?:s?ctv)\\s*[12]|vtv\\s*1|vtc\\s*1|(?:kênh|đài|số)\\s*[1-9])$")
    private val REGEX_COMPLETE_VOL_NUMBER = Regex("(?:\\b(?:100|[1-9]\\d)\\b|\\b\\d{1,3}\\s*(?:%|phần trăm|nấc|bậc))")
    private val REGEX_SINGLE_DIGIT_VOL = Regex("\\b[1-9]\\s*$")
    private val REGEX_TRAILING_SINGLE_DIGIT_EP = Regex("(?:tập\\s*(?:số\\s*)?)[1-9]$")
    private val REGEX_TWO_DIGIT_EP = Regex("(?:tập\\s*(?:số\\s*)?)\\d{2,3}$")
    private val REGEX_HDMI_COMPLETE = Regex("(?:hdmi|av)\\s*[1-9]$")
    private val KNOWN_SHORT_APP_REGEXES = listOf("kodi", "vlc", "fb").associateWith { app ->
        Regex("(?<!\\p{L})${Regex.escape(app)}(?!\\p{L})")
    }
    private val PATTERN_DIACRITICS = Pattern.compile("\\p{InCombiningDiacriticalMarks}+")

    private class ChannelLookupIndex(
        val identityHash: Int,
        val size: Int,
        val firstId: String,
        val midId: String,
        val lastId: String,
        val normalizedKeyToIndex: Map<String, Int>,
        val compactKeys: Array<String>,
        val noAccentNames: Array<String>
    )

    @Volatile
    private var cachedChannelIndex: ChannelLookupIndex? = null

    private fun getOrBuildChannelIndex(channels: List<TvChannel>): ChannelLookupIndex {
        val idHash = System.identityHashCode(channels)
        val size = channels.size
        val firstId = channels.firstOrNull()?.id.orEmpty()
        val midId = channels.getOrNull(size / 2)?.id.orEmpty()
        val lastId = channels.lastOrNull()?.id.orEmpty()
        val existing = cachedChannelIndex
        if (existing != null &&
            existing.identityHash == idHash &&
            existing.size == size &&
            existing.firstId == firstId &&
            existing.midId == midId &&
            existing.lastId == lastId
        ) {
            return existing
        }
        val keyMap = HashMap<String, Int>(size * 2)
        val compactArr = Array(size) { "" }
        val noAccentArr = Array(size) { "" }
        for (i in channels.indices) {
            val name = channels[i].name
            val normKey = MovieRepository.normalizeChannelKey(name)
            if (normKey.isNotBlank() && !keyMap.containsKey(normKey)) {
                keyMap[normKey] = i
            }
            compactArr[i] = REGEX_NON_ALNUM.replace(normKey, "")
            noAccentArr[i] = removeAccents(name)
        }
        val built = ChannelLookupIndex(idHash, size, firstId, midId, lastId, keyMap, compactArr, noAccentArr)
        cachedChannelIndex = built
        return built
    }

    private val PHONETIC_CORRECTIONS = listOf(
        "than tóc đỏ" to "thanh tóc đỏ",
        "than tóc" to "thanh tóc",
        "em hải mở" to "em hãy mở",
        "hải mở" to "hãy mở",
        "phim long bát bộ" to "thiên long bát bộ",
        "thiên long bát bộc" to "thiên long bát bộ",
        "thiên long bát bộ của" to "thiên long bát bộ",
        "hát tôi vô bạn" to "htv7",
        "hát tôi vô" to "htv7",
        "mở bài hát tôi vô bạn" to "mở đài htv7",
        "mở bài hát cover 7" to "mở đài htv7",
        "mở bài hát sever 7" to "mở đài htv7",
        "mở bài hát sevo 7" to "mở đài htv7",
        "mở bài hát bolero 7" to "mở đài htv7",
        "bài hát cover 7" to "đài htv7",
        "bài hát sever 7" to "đài htv7",
        "bài hát sevo 7" to "đài htv7",
        "hát cover 7" to "htv7",
        "hát sever 7" to "htv7",
        "hát sevo 7" to "htv7",
        "mở bài htv" to "mở đài htv",
        "mở bài vtv" to "mở đài vtv",
        "mở bài vtc" to "mở đài vtc",
        "mở bài thvl" to "mở đài thvl",
        "mở bài k+" to "mở đài k+",
        "mở bài đồng tháp" to "mở đài đồng tháp",
        "mở bài vĩnh long" to "mở đài vĩnh long",
        "châu tinh tri" to "châu tinh trì",
        "trâu tinh trì" to "châu tinh trì",
        "vỉnh long" to "vĩnh long",
        "vinh long" to "vĩnh long",
        "vĩnh lăng" to "vĩnh long",
        "xctv" to "sctv",
        "ét xê tê ve" to "sctv",
        "tuyết minh" to "thuyết minh",
        "việt sấp" to "vietsub",
        "việt sub" to "vietsub",
        "duy ti vi" to "duytv",
        "juy tv" to "duytv"
    )

    private val LATTICE_ACTION_VERBS = listOf(
        "mở", "bật", "xem", "tăng", "giảm", "dừng", "phát", "tua", "tập", "kênh", "tìm", "chiếu"
    )

    // Chuyển số ghép & khẩu ngữ tiếng Việt ("mười lăm"->15, "hai chục"->20, "bảy lăm"->75, "hai mươi ba"->23, "một trăm"->100)
    // Giữ nguyên từ "không" trong câu phủ định ("không xem nữa", "nghe không rõ"), chỉ đổi sang "0" trong ngữ cảnh số!
    private fun convertVietnameseNumbers(input: String): String {
        var text = REGEX_ONE_HUNDRED.replace(input, "100")
        text = REGEX_CHUC.replace(text) { m ->
            val tens = VIETNAMESE_SINGLE_DIGITS[m.groupValues[1]] ?: 0
            (tens * 10).toString()
        }
        text = REGEX_BARE_CHUC.replace(text, "$1 10")
        text = REGEX_TENS_UNIT.replace(text) { m ->
            val tens = VIETNAMESE_SINGLE_DIGITS[m.groupValues[1]] ?: 0
            val unit = VIETNAMESE_SINGLE_DIGITS[m.groupValues[2]] ?: 0
            (tens * 10 + unit).toString()
        }
        text = REGEX_SHORT_COMPOUND.replace(text) { m ->
            val tens = VIETNAMESE_SINGLE_DIGITS[m.groupValues[1]] ?: 0
            val unit = VIETNAMESE_SINGLE_DIGITS[m.groupValues[2]] ?: 0
            (tens * 10 + unit).toString()
        }
        text = REGEX_TEENS.replace(text) { m ->
            val unit = VIETNAMESE_SINGLE_DIGITS[m.groupValues[1]] ?: 0
            (10 + unit).toString()
        }
        for ((rx, digit) in REGEX_SINGLE_NUMBERS) {
            text = rx.replace(text, digit)
        }
        text = REGEX_VE_MO.replace(text, "về 0")
        return REGEX_ZERO_IN_CONTEXT.replace(text, "$1 0")
    }

    private val PHONETIC_ALIASES = listOf(
        // HTV TP.HCM (mở rộng đầy đủ mọi cách phát âm tự nhiên)
        "hát tê vê" to "htv",
        "hat te ve" to "htv",
        "hắt tê vê" to "htv",
        "hát tivi" to "htv",
        "hắt tivi" to "htv",
        "hát tv" to "htv",
        "h t v" to "htv",
        "hát cover" to "htv",
        "hát sever" to "htv",
        "hát sevo" to "htv",
        "hát cever" to "htv",
        "hát cevo" to "htv",
        "hát xever" to "htv",
        "hát xevo" to "htv",
        "hát tơ ve" to "htv",
        "hát te ve" to "htv",
        "hát ti vi" to "htv",
        "hát tôi vô" to "htv",
        "hắc tê vê" to "htv",
        "át tê vê" to "htv",

        // VTV Đài Truyền hình Việt Nam
        "vê tê vê" to "vtv",
        "ve te ve" to "vtv",
        "vê tivi" to "vtv",
        "vê ti vi" to "vtv",
        "vi ti vi" to "vtv",
        "vê tv" to "vtv",
        "v tv" to "vtv",
        "v t v" to "vtv",

        // ANTV & QPVN & Đài tỉnh hay đọc nhầm
        "an ninh tivi" to "antv",
        "an ninh tv" to "antv",
        "ăn ti vi" to "antv",
        "an ti vi" to "antv",
        "quốc phòng việt nam" to "qpvn",
        "quốc phòng tv" to "qpvn",
        "cu bê vê en" to "qpvn",
        "quy phê vê en" to "qpvn",
        "tê hát đê tê" to "thdt",
        "t h d t" to "thdt",
        "thtpct" to "cần thơ",

        // VTC Kỹ thuật số
        "vê tê xê" to "vtc",
        "ve te xe" to "vtc",
        "v t c" to "vtc",

        // THVL Truyền hình Vĩnh Long
        "tê hát vê lờ" to "thvl",
        "te hat ve lo" to "thvl",
        "t h v l" to "thvl",
        "th v l" to "thvl",
        "vĩnh long" to "thvl",
        "vinh long" to "thvl",

        // SCTV
        "ét xê tê vê" to "sctv",
        "ét xê tivi" to "sctv",
        "s c t v" to "sctv",

        // K+ Thể thao
        "k cộng" to "k+",
        "ca cộng" to "k+",
        "k plus" to "k+",

        // Kênh Giải trí khác
        "tu đây" to "today",
        "thô đây" to "today",
        "bê tê vê" to "btv",

        // Phim & Hoạt hình quốc tế phổ biến (Bilingual Phonetic Movie Mapping)
        "người nhện" to "spider man",
        "nguoi nhen" to "spider man",
        "spiderman" to "spider man",
        "người dơi" to "batman",
        "nguoi doi" to "batman",
        "biệt đội siêu anh hùng" to "avengers",
        "avenger" to "avengers",
        "đại chiến vô cực" to "avengers infinity war",
        "hồi kết" to "avengers endgame",
        "chú bé thám tử" to "conan",
        "thám tử lừng danh" to "conan",
        "thám tử conan" to "conan",
        "vua hải tặc" to "one piece",
        "đảo hải tặc" to "one piece",
        "bảy viên ngọc rồng" to "dragon ball",
        "ngọc rồng" to "dragon ball",
        "quá nhanh quá nguy hiểm" to "fast and furious",
        "fast & furious" to "fast and furious",
        "chiến tranh giữa các vì sao" to "star wars",
        "harry potter" to "harry potter",
        "chúa tể những chiếc nhẫn" to "lord of the rings",
        "lưỡi gươm diệt quỷ" to "kimetsu no yaiba",
        "thanh gươm diệt quỷ" to "kimetsu no yaiba",
        "chú thuật hồi chiến" to "jujutsu kaisen"
    )

    // Tiền tố câu chào giao tiếp tự nhiên của người Việt
    private val CONVERSATIONAL_SALUTATIONS = listOf(
        "lâm ơi hãy ", "lâm hãy ", "lâm ơi ", "lâm em hãy ", "lâm em ơi ", "lâm em ", "lâm à ", "lâm ", "ơi lâm ", "ê lâm ",
        "em ơi hãy ", "em hãy ", "em ơi ", "ơi em ", "anh ơi ", "chị ơi ", "bạn ơi ",
        "trợ lý ơi ", "duy ơi ", "duytv ơi ", "ok google ", "ê duy ", "này em ", "này duy ",
        "làm ơn ", "vui lòng "
    )

    // Tiền tố hành động phong phú
    private val ACTION_PREFIXES = listOf(
        "lâm hãy mở cho anh kênh ", "lâm hãy mở cho anh đài ", "lâm hãy mở cho anh ", "lâm hãy mở ",
        "lâm mở cho anh kênh ", "lâm mở cho anh đài ", "lâm mở cho anh ", "lâm mở đài ", "lâm mở kênh ", "lâm mở ",
        "em hãy mở cho anh kênh ", "em hãy mở cho em kênh ", "em hãy mở cho anh đài ", "em hãy mở cho em đài ",
        "em hãy mở cho anh ứng dụng ", "em hãy mở ứng dụng ", "em hãy mở app ", "em hãy mở cho anh ", "em hãy mở cho em ",
        "em hãy mở đài ", "em hãy mở kênh ", "em hãy mở phim ", "em hãy mở ",
        "hãy mở cho anh kênh ", "hãy mở cho em kênh ", "hãy mở cho anh đài ", "hãy mở cho em đài ",
        "hãy mở cho anh ứng dụng ", "hãy mở ứng dụng ", "hãy mở app ", "hãy mở cho anh ", "hãy mở cho em ",
        "hãy mở đài ", "hãy mở kênh ", "hãy mở phim ", "hãy mở ",
        "em mở cho anh kênh ", "em mở cho anh đài ", "em mở cho anh ứng dụng ", "em mở ứng dụng ", "em mở app ",
        "em mở cho anh ", "em mở đài ", "em mở kênh ", "em mở phim ", "em mở ",
        "anh muốn xem kênh ", "anh muốn xem đài ", "anh muốn xem phim ", "anh muốn xem ", "anh muốn mở ",
        "cho anh xem phim ", "cho anh xem kênh ", "cho anh xem đài ", "cho anh xem ", "cho em xem ",
        "chuyển sang kênh ", "chuyển qua kênh ", "chuyển đến kênh ", "chuyển tới kênh ",
        "chuyển sang đài ", "chuyển qua đài ", "chuyển kênh ", "chuyển đài ",
        "mở ứng dụng ", "mở app ", "bật ứng dụng ", "bật app ", "chạy ứng dụng ", "chạy app ", "vào ứng dụng ", "vào app ",
        "mở kênh ", "mở đài ", "mở phim ", "bật phim ", "chiếu phim ", "xem phim ", "tìm phim ", "coi phim ",
        "mở cho anh kênh ", "mở cho anh đài ", "mở cho anh ", "mở cho em kênh ", "mở cho em đài ", "mở cho em ",
        "bật cho anh kênh ", "bật cho anh đài ", "bật cho anh ", "bật cho em kênh ", "bật cho em đài ", "bật cho em ",
        "bật kênh ", "bật đài ", "bật ",
        "xem cho anh kênh ", "xem cho anh đài ", "xem cho anh ", "xem cho em ",
        "xem kênh ", "xem đài ", "xem ",
        "mở ", "chiếu ", "tìm kiếm ", "tìm ", "kênh số ", "kênh ", "đài "
    )

    // Hậu tố chỉ định mở trên YouTube
    private val YOUTUBE_MARKERS = listOf(
        "trên ứng dụng youtube cho anh", "trên ứng dụng youtube cho em", "trên ứng dụng youtube",
        "ở ứng dụng youtube cho anh", "ở ứng dụng youtube cho em", "ở ứng dụng youtube",
        "trong ứng dụng youtube", "vào ứng dụng youtube",
        "trên youtube cho anh", "trên youtube cho em", "trên youtube",
        "ở youtube cho anh", "ở youtube cho em", "ở youtube",
        "trong youtube", "qua youtube", "bằng youtube"
    )

    // Hậu tố câu nói giao tiếp thân mật của người Việt
    private val GENERAL_SUFFIXES = listOf(
        "cho anh với", "cho anh nhé", "cho anh nha", "cho anh đi", "cho anh xem", "cho anh",
        "cho em với", "cho em nhé", "cho em nha", "cho em đi", "cho em xem", "cho em",
        "cho tôi với", "cho tôi nhé", "cho tôi nha", "cho tôi đi", "cho tôi xem", "cho tôi",
        "cho tao với", "cho tao xem", "cho tao",
        "giúp anh với", "giúp anh nhé", "giúp anh nha", "giúp anh đi", "giúp anh",
        "giúp em với", "giúp em nhé", "giúp em nha", "giúp em đi", "giúp em",
        "giùm anh với", "giùm anh nhé", "giùm anh nha", "giùm anh đi", "giùm anh",
        "giùm em với", "giùm em nhé", "giùm em nha", "giùm em đi", "giùm em", "giùm với", "giùm",
        "hộ anh với", "hộ anh nhé", "hộ anh nha", "hộ anh đi", "hộ anh",
        "hộ em với", "hộ em nhé", "hộ em nha", "hộ em đi", "hộ em", "hộ tôi", "hộ",
        "lên tivi", "lên tv", "lên", "đi mà", "đi nào", "đi nhé", "đi nha", "đi",
        "nhé anh", "nhé em", "nhé", "nha anh", "nha em", "nha", "nào", "với", "ơi"
    )

    fun normalizeQuery(raw: String): String {
        var text = raw.lowercase().trim()

        // 1. Tự động sửa lỗi phát âm và nhận diện sai của SpeechRecognizer (Phonetic Auto-Correction — zero per-call list alloc)
        for ((wrong, right) in PHONETIC_CORRECTIONS) {
            if (text.contains(wrong)) {
                text = text.replace(wrong, right)
            }
        }
        text = REGEX_THUYET_MIN.replace(text, "thuyết minh")

        // Tự động sửa lỗi Google STT nhận nhầm "mở đài" thành "ở đài" hoặc "ở kênh" (dùng ranh giới Unicode tránh hỏng "mở đài" -> "mmở đài")
        text = REGEX_O_DAI_KENH.replace(text, "mở $2")

        // Tự động sửa lỗi Google STT nhận nhầm "đài" thành "bài" khi đi cùng tên kênh truyền hình
        text = REGEX_BAI_CHANNEL.replace(text, "mở đài $3")

        // Tự động sửa lỗi Google STT nhận nhầm "hãy" thành "hải" hoặc "tải" trước các động từ
        text = REGEX_HAY_TYPO_MID.replace(text, "hãy $2")
        text = REGEX_HAY_TYPO_START.replace(text, "hãy ")

        // 2. Thay thế phiên âm đài tiếng Việt (vê tê vê -> vtv, hát tê vê -> htv...)
        for ((phonetic, standard) in PHONETIC_ALIASES) {
            if (text.contains(phonetic)) {
                text = text.replace(phonetic, standard)
            }
        }

        // 3. Chuyển đổi chữ số & số ghép tiếng Việt sang số (mười lăm -> 15, hai mươi ba -> 23, chín -> 9...)
        text = convertVietnameseNumbers(text)

        // 4. Gom chữ viết tắt đài với chữ số liền nhau ("htv 9" -> "htv9", "vtv 1" -> "vtv1") — không gom chữ tiếng Việt như "tập 12"
        text = REGEX_MERGE_CHANNEL_DIGITS.replace(text, "$1$2")

        // 4.5 Khôi phục phụ âm đầu "V" bị cắt trên micro BLE/Katniss ("mở tivi 3" / "bật tv 1" / "tivi 7" -> "vtv3" / "vtv1" / "vtv7")
        val clippedGuard = text.contains("hdmi") || text.contains("av") || text.contains("sctv") ||
            text.contains("htv") || text.contains("vtv") || text.contains("btv") || text.contains("ctv") ||
            text.contains("antv") || text.contains("fpt") || text.contains("tv360") || text.contains("smart") ||
            text.contains("monster") || text.contains("apple") || text.contains("android") || text.contains("google") ||
            text.contains("box")
        if (!clippedGuard) {
            val clippedMatch = REGEX_CLIPPED_VTV_CHANNEL.find(text)
            if (clippedMatch != null) {
                text = "vtv${clippedMatch.groupValues[1]}"
            }
        }

        // 5. Chuẩn hóa tên ứng dụng thông dụng (kể cả lỗi phát âm STT phổ biến trên remote TV)
        text = text.replace("you tube", "youtube")
            .replace("du tu be", "youtube")
            .replace("du tu bi", "youtube")
            .replace("du tu bơ", "youtube")
            .replace("iu túp", "youtube")
            .replace("du túp", "youtube")
            .replace("diu túp", "youtube")
            .replace("dootube", "youtube")
            .replace("u tube", "youtube")
            .replace("chplay", "ch play")
            .replace("x plore", "xplore")

        return text.trim()
    }

    private fun stripLeadingSalutation(normalized: String): String {
        var core = normalized
        for (salutation in CONVERSATIONAL_SALUTATIONS) {
            if (core.startsWith(salutation)) {
                core = core.removePrefix(salutation).trim()
                break
            }
        }
        return core
    }

    // [VERIFIED-GOLDEN: realtime-partial-dispatch | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
    /**
     * Bộ điều phối kích hoạt thời gian thực trên onPartialResults (3 tầng thông minh):
     * - INSTANT (0ms): Lệnh hoàn chỉnh, dứt khoát và không có khả năng nối tiếp (VTV2..9, HTV7/9, THVL1..5,
     *   SCTV3..22, âm lượng đã đủ số 2 chữ số hoặc %/nấc, tạm dừng, chuyển kênh/tập, tua có đơn vị giây,
     *   hẹn giờ có phút, chế độ ban đêm, khóa trẻ em, PiP, về trang chủ...).
     * - SHORT_CONFIRM (380..520ms): Lệnh hợp lệ nhưng người nói có thể còn nối tiếp (tăng/giảm âm lượng chưa nói số,
     *   âm lượng/tập 1 chữ số, VTV1/SCTV1/SCTV2/VTC1/kênh 1..9, tắt tivi/tắt màn hình, quay lại, tiếp tục,
     *   tắt tiếng, mở YouTube/Netflix/phim bộ, tua theo phút, hẹn giờ theo tiếng).
     * - WAIT_MORE: Cụm từ chưa hoàn chỉnh hoặc tìm phim/nhạc tự do.
     */
    fun evaluatePartialDispatch(raw: String): PartialDispatchPlan {
        val norm = normalizeQuery(raw).trim()
        if (norm.isBlank()) return PartialDispatchPlan(PartialDispatchMode.WAIT_MORE, 0L)
        val t = stripLeadingSalutation(norm)
        if (t.isBlank()) return PartialDispatchPlan(PartialDispatchMode.WAIT_MORE, 0L)

        // Tuyệt đối không ngắt sớm câu tìm/mở phim, tìm kiếm tự do hoặc xem lại
        val isSearchPhrase = t.startsWith("mở phim ") || t.startsWith("tìm phim ") ||
            t.startsWith("xem phim ") || t.startsWith("bật phim ") || t.startsWith("coi phim ") ||
            t.startsWith("tìm kiếm ") || t.startsWith("tìm ") || t.startsWith("xem lại ") ||
            (t.startsWith("phim ") && !t.contains("miền tây") && !t.contains("vĩnh long"))
        if (isSearchPhrase) {
            return when (t) {
                "mở phim lẻ", "mở phim bộ thuyết minh", "mở phim thuyết minh",
                "mở phim chiếu rạp", "mở phim 4k", "mở phim yêu thích", "mở phim hoạt hình" ->
                    PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
                "mở phim bộ" -> PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 420L)
                else -> PartialDispatchPlan(PartialDispatchMode.WAIT_MORE, 0L)
            }
        }

        // 1. Kênh truyền hình có số xác định rõ (VTV2..9, HTV1..9, THVL1..5, SCTV3..22 -> 0ms; VTV1/SCTV1-2/VTC1/kênh 1..9 -> 450ms)
        if (REGEX_QUICK_NAMED_CH.containsMatchIn(t) || REGEX_QUICK_NUM_CH.containsMatchIn(t)) {
            return if (REGEX_EXTENDABLE_CHANNEL.containsMatchIn(t)) {
                PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 450L)
            } else {
                PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
            }
        }

        // 2. Kênh độc lập không cần số (không bắt nhầm tên phim như "bộ phim an ninh")
        if (!t.contains("phim") && (
                t.contains("đồng tháp") || t.contains("thdt") || t.contains("quốc phòng") || t.contains("qpvn") ||
                t.contains("an ninh") || t.contains("antv") || t.contains("today")
            )
        ) {
            return PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
        }
        if (t.contains("thể thao") || t.contains("bóng đá") || t.contains("thời sự") || t.contains("tin tức")) {
            return PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 450L)
        }

        // 3. Âm lượng tự nhiên: phân biệt rõ đã chốt số (0ms!) vs mới nói tiền tố/1 chữ số (480-500ms)
        val volCmd = parseNaturalVolumeCommand(t)
        if (volCmd != null) {
            return when (volCmd) {
                is VoiceCommand.ToggleMute -> {
                    // "tắt tiếng" / "bật tiếng" chờ ngắn 380ms phòng người nói "tắt tiếng Việt"; "câm tiếng"/"mute"/"im lặng" chạy 0ms!
                    if (t == "tắt tiếng" || t == "bật tiếng" || t == "mở tiếng") {
                        PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 380L)
                    } else {
                        PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
                    }
                }
                is VoiceCommand.SetVolumePercent -> {
                    when {
                        t == "hết cỡ" -> PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 420L)
                        REGEX_COMPLETE_VOL_NUMBER.containsMatchIn(t) ||
                            t.contains("về 0") || t.contains("hết cỡ") || t.contains("tối đa") ||
                            t.contains("max") || t.contains("vừa đủ nghe") || t.contains("nhỏ xíu") ||
                            t.contains("một nửa") || t.contains("1 nửa") ->
                            PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
                        REGEX_SINGLE_DIGIT_VOL.containsMatchIn(t) ->
                            PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 480L)
                        else -> PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
                    }
                }
                is VoiceCommand.AdjustVolume -> {
                    when {
                        volCmd.scaleFactor != null ||
                            REGEX_COMPLETE_VOL_NUMBER.containsMatchIn(t) ->
                            PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
                        REGEX_SINGLE_DIGIT_VOL.containsMatchIn(t) ->
                            PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 480L)
                        else -> PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 500L)
                    }
                }
                else -> PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 450L)
            }
        }

        // 4. Lệnh tua & hẹn giờ & chọn tập có cấu trúc rõ ràng
        if (t.contains("hẹn giờ") || t.contains("tự tắt") || REGEX_POWER_OFF_AFTER.containsMatchIn(t)) {
            if (t.contains("tắt hẹn giờ") || t.contains("hủy hẹn giờ")) {
                return PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
            }
            if (t.contains("phút")) return PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
            if (t.contains("tiếng") || t.contains("giờ")) return PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 450L)
            return PartialDispatchPlan(PartialDispatchMode.WAIT_MORE, 0L)
        }
        if (t.contains("tua ") || t.startsWith("lùi ")) {
            if (t.contains("giây") || t.contains("đoạn này") || t.contains("khúc này")) {
                return PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
            }
            if (t.contains("phút") || t.contains("giờ") || t.contains("tiếng")) {
                return PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 420L)
            }
            return PartialDispatchPlan(PartialDispatchMode.WAIT_MORE, 0L)
        }
        if (REGEX_TWO_DIGIT_EP.containsMatchIn(t)) {
            return PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
        }
        if (REGEX_TRAILING_SINGLE_DIGIT_EP.containsMatchIn(t)) {
            return PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 450L)
        }
        if (REGEX_HDMI_COMPLETE.containsMatchIn(t) && (t.contains("chuyển") || t.contains("mở") || t.contains("sang") || t.contains("vào") || t.contains("cổng"))) {
            return PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
        }

        // 5. Lệnh dứt khoát 0ms không thể nối tiếp
        if (t == "dừng" || t == "tạm dừng" || t == "pause" || t == "dừng lại" ||
            t == "kênh tiếp" || t == "tiếp theo" || t == "kênh sau" ||
            t == "chuyển kênh tiếp" || t == "chuyển kênh sau" ||
            t == "kênh trước" || t == "kênh lùi" || t == "chuyển kênh trước" ||
            t == "tập tiếp" || t == "tập tiếp theo" || t == "tập sau" || t == "tập trước" ||
            t == "chuyển tập tiếp" || t == "chuyển tập sau" || t == "chuyển tập trước" ||
            t == "tràn viền" || t == "toàn màn hình" ||
            t == "thoát" || t == "thoát ra" || t == "về trang chủ" || t == "về màn hình chính" ||
            t == "mở đa nhiệm" || t == "chụp màn hình" ||
            t == "mở duytv" || t == "vào duytv" ||
            t == "mở tiếp phim" || t == "mở tiếp phim đang xem" || t == "xem tiếp phim" || t == "coi tiếp phim" ||
            t == "đổi sang thuyết minh" || t == "chuyển thuyết minh" ||
            t == "đổi sang vietsub" || t == "chuyển vietsub" ||
            t == "đổi server" || t == "đổi máy chủ" || t == "đổi nguồn" || t == "đổi link" ||
            t == "bỏ qua mở đầu" || t == "skip intro" || t == "qua mở đầu" ||
            t == "lọc giọng nói" || t == "rõ lời thoại" || t == "bật phụ đề" || t == "tắt phụ đề" ||
            t == "nhanh hơn" || t == "chậm lại" || t == "tốc độ bình thường" ||
            t == "chế độ ban đêm" || t == "bật chế độ ban đêm" || t == "dịu mắt" || t == "bật chế độ dịu mắt" ||
            t == "chế độ đi ngủ" || t == "bật chế độ đi ngủ" ||
            t == "tắt màn hình nghe nhạc" || t == "tắt màn hình chỉ nghe tiếng" || t == "chỉ nghe tiếng" ||
            t == "khóa trẻ em" || t == "khóa cảm ứng" || t == "hình trong hình" || t == "chế độ pip" ||
            t == "đổi bộ lọc" || t == "đổi bộ lọc điện ảnh" || t == "thông số luồng" || t == "kiểm tra thông số luồng" ||
            t == "mở hoạt hình" || t == "mở phim chiếu rạp" || t == "mở phim 4k" || t == "mở phim yêu thích" ||
            t == "cuộn xuống" || t == "cuộn lên" || t == "qua bài" || t == "bài trước"
        ) {
            return PartialDispatchPlan(PartialDispatchMode.INSTANT, 0L)
        }

        // 6. Lệnh có thể nối tiếp (Red-Team verified: tránh cắt "quay lại 10 giây", "tiếp tục xem phim", "tắt tivi sau 30 phút", "mở YouTube nhạc...")
        if (t == "quay lại" || t == "trở lại") {
            return PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 420L)
        }
        if (t == "tiếp tục" || t == "phát tiếp" || t == "play" || t == "phát") {
            return PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 380L)
        }
        if (t == "tắt tivi" || t == "tắt tv" || t == "tắt màn hình") {
            return PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 520L)
        }
        if (t == "youtube" || t == "mở youtube" || t == "bật youtube" || t == "vào youtube" ||
            t == "mở netflix" || t == "vào netflix" || t == "mở fpt play" || t == "mở tv360" ||
            t == "mở kodi" || t == "mở vlc" || t == "mở spotify"
        ) {
            return PartialDispatchPlan(PartialDispatchMode.SHORT_CONFIRM, 420L)
        }

        return PartialDispatchPlan(PartialDispatchMode.WAIT_MORE, 0L)
    }
    // [/VERIFIED-GOLDEN]

    /**
     * Kiểm tra xem câu nói có phải là khẩu lệnh ngắn cần kích hoạt tức thì hay không.
     */
    fun isQuickTriggerCommand(raw: String): Boolean {
        return evaluatePartialDispatch(raw).mode != PartialDispatchMode.WAIT_MORE
    }

    /**
     * Giải mã lưới âm tiết đa ứng viên (N-Candidate Speech Lattice) trong MỘT lượt duy nhất,
     * trả về cả câu ứng viên tốt nhất lẫn [VoiceCommand] đã phân tích để tránh parse lặp 2 lần!
     */
    fun resolveBestCommand(candidates: List<String>, availableChannels: List<TvChannel>): Pair<String, VoiceCommand> {
        if (candidates.isEmpty()) return "" to VoiceCommand.Unknown("")
        val channels = if (availableChannels.isNotEmpty()) availableChannels else MovieRepository.getVerifiedOfficialChannels()
        if (candidates.size == 1) {
            val single = candidates[0].trim()
            return single to parse(single, channels)
        }

        val uniqueCandidates = candidates.map { it.trim() }
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }
            .take(5)
        if (uniqueCandidates.isEmpty()) return "" to VoiceCommand.Unknown("")
        if (uniqueCandidates.size == 1) {
            val single = uniqueCandidates[0]
            return single to parse(single, channels)
        }

        var bestCandidate = uniqueCandidates[0]
        var bestCommand: VoiceCommand = VoiceCommand.Unknown(bestCandidate)
        var bestScore = -100

        for ((idx, raw) in uniqueCandidates.withIndex()) {
            val norm = normalizeQuery(raw)
            val parsed = parse(raw, channels)
            // Ưu tiên nhẹ theo thứ hạng âm học từ Google STT (candidate #0 được +18, giảm dần)
            var score = (18 - idx * 4).coerceAtLeast(0)

            // 0. Chấm điểm toàn diện theo cấu trúc lệnh đã parse thành công
            score += when (parsed) {
                is VoiceCommand.SwitchChannel -> 300
                is VoiceCommand.SetVolumePercent,
                is VoiceCommand.SwitchEpisode,
                is VoiceCommand.SeekTo,
                is VoiceCommand.SeekDelta,
                is VoiceCommand.SetSleepTimer,
                is VoiceCommand.SwitchHdmiInput,
                is VoiceCommand.SwitchDubbingMode -> 210
                is VoiceCommand.YouTubeSearch,
                is VoiceCommand.OpenApp,
                is VoiceCommand.BrowseCategory,
                is VoiceCommand.OpenSetting,
                is VoiceCommand.ContinueWatching,
                is VoiceCommand.AskFootballAdvisor -> 165
                is VoiceCommand.AdjustVolume,
                is VoiceCommand.ToggleMute,
                is VoiceCommand.Pause,
                is VoiceCommand.Resume,
                is VoiceCommand.SystemAction,
                is VoiceCommand.NextChannel,
                is VoiceCommand.PreviousChannel,
                is VoiceCommand.NextEpisode,
                is VoiceCommand.PreviousEpisode,
                is VoiceCommand.SkipIntro,
                is VoiceCommand.ToggleSubtitle,
                is VoiceCommand.ToggleClearDialog,
                is VoiceCommand.SwitchBackupSource,
                is VoiceCommand.ToggleStretch,
                is VoiceCommand.SetPlaybackSpeed,
                is VoiceCommand.GlobalMediaControl,
                is VoiceCommand.UiClickText,
                is VoiceCommand.UiScroll -> 145
                is VoiceCommand.OpenMovie,
                is VoiceCommand.SearchMovie -> 125
                is VoiceCommand.Unknown -> -50
                else -> 110
            }

            // 1. Khẩu lệnh nhanh 0ms (Ưu tiên thêm cho lệnh TV / điều khiển rõ ràng)
            if (isQuickTriggerCommand(norm)) {
                score += 80
            }

            // 2. Chứa động từ hành động điều khiển chuẩn
            for (verb in LATTICE_ACTION_VERBS) {
                if (norm.startsWith("$verb ") || norm.contains(" $verb ")) {
                    score += 12
                }
            }

            // 3. Trừ điểm nếu bị Google STT nhét từ rác đầu câu
            val rawLower = raw.lowercase()
            if (rawLower.startsWith("tải ") || rawLower.startsWith("hải ") || rawLower.startsWith("thử ")) {
                score -= 10
            }

            if (score > bestScore) {
                bestScore = score
                bestCandidate = raw
                bestCommand = parsed
            }
        }
        return bestCandidate to bestCommand
    }

    fun selectBestCandidate(candidates: List<String>, availableChannels: List<TvChannel>): String {
        return resolveBestCommand(candidates, availableChannels).first
    }

    fun parse(rawText: String, availableChannels: List<TvChannel>): VoiceCommand {
        val query = normalizeQuery(rawText)
        if (query.isBlank()) return VoiceCommand.Unknown(rawText)

        // Tách bỏ lời chào giao tiếp thân mật đầu câu ("Em ơi hãy...", "Em ơi...", "Em hãy...", "Duy ơi...")
        var core = query
        for (salutation in CONVERSATIONAL_SALUTATIONS) {
            if (core.startsWith(salutation)) {
                core = core.removePrefix(salutation).trim()
                break
            }
        }

        // 0.05 Mở tiếp phim đang coi dở từ Lịch sử xem & chuyển bản Thuyết Minh / Vietsub
        if (REGEX_CONTINUE_WATCHING.matches(core) ||
            core == "mở tiếp phim" || core == "xem tiếp phim" || core == "coi tiếp phim"
        ) {
            return VoiceCommand.ContinueWatching
        }
        if (core.contains("chế độ thuyết minh") || core.contains("sang thuyết minh") || core.contains("qua thuyết minh") ||
            core.contains("sang lồng tiếng") || core.contains("qua lồng tiếng") || core.contains("chuyển sang thuyết minh") ||
            core.contains("đổi sang thuyết minh") || core.contains("đổi sang lồng tiếng")
        ) {
            return VoiceCommand.SwitchDubbingMode(preferDub = true)
        }
        if (core.contains("sang vietsub") || core.contains("qua vietsub") || core.contains("sang phụ đề") ||
            core.contains("đổi sang vietsub") || core.contains("đổi sang phụ đề") || core.contains("chuyển sang vietsub")
        ) {
            return VoiceCommand.SwitchDubbingMode(preferDub = false)
        }

        // ⚡ 0. ƯU TIÊN TUYỆT ĐỐI: KHỚP KÊNH TRUYỀN HÌNH & NHÀ ĐÀI TỨC THÌ 0ms
        // Chỉ chạy khi câu lệnh KHÔNG phải là yêu cầu mở phim / danh mục phim hoặc hỏi tư vấn bóng đá
        val hasExplicitChannelCue = core.contains("kênh") || core.contains("đài") ||
            core.contains("vtv") || core.contains("htv") || core.contains("vtc") ||
            core.contains("thvl") || core.contains("sctv") || core.contains("k+") ||
            core.contains("thời sự") || core.contains("tin tức") || core.contains("miền tây") ||
            core.contains("vĩnh long") || core.contains("đồng tháp")
        val isFootballAdvisorIntent = !hasExplicitChannelCue && (
            core.contains("bóng đá") || core.contains("đá banh") || core.contains("trận nào") ||
            core.contains("ngoại hạng") || core.contains("cúp c1") || core.contains("champions league") ||
            core.contains("v-league") || core.contains("lịch thi đấu") || core.contains("lịch bóng") ||
            core.contains("tư vấn bóng") || core.contains("ai đang đá")
        )
        if (isFootballAdvisorIntent) {
            return VoiceCommand.AskFootballAdvisor
        }
        val isMovieIntentNotChannel = (core.contains("phim") && !core.contains("phim miền tây") && !core.contains("phim vĩnh long")) && !hasExplicitChannelCue
        val isSleepOrUtilityIntent = core.contains("đi ngủ") || core.contains("chế độ") || core.contains("hẹn giờ") || core.contains("tắt sau")
        val isExplicitNonTvIntent = !hasExplicitChannelCue && (
            core.contains("youtube") || core.contains("nhạc") || core.contains("karaoke") ||
            core.contains("netflix") || core.contains("spotify") || core.contains("cài đặt") ||
            core.contains("đổi tên") || core.contains("đặt tên") ||
            core.contains("âm lượng") || core.contains("âm thanh") || core.contains("volume") ||
            core.contains("tắt tiếng") || core.contains("bật tiếng") || core.contains("tăng loa") ||
            core.contains("giảm loa") || core.contains("vặn loa") || core.contains("nhỏ xuống") ||
            core.contains("nhỏ lại") || core.contains("nhỏ bớt") || core.contains("to lên") ||
            core.contains("lớn lên") || core.contains("hết cỡ") || core.contains("vừa đủ nghe") ||
            core.contains("ồn quá") || core.contains("hơi ồn") || core.contains("nhỏ quá") ||
            core.contains("tua ") || core.contains("tập ") ||
            core == "dừng" || core == "tạm dừng" || core == "tiếp tục" || core == "quay lại" || core == "về trang chủ"
        )
        if (availableChannels.isNotEmpty() && !isMovieIntentNotChannel && !isSleepOrUtilityIntent && !isExplicitNonTvIntent) {
            val channelMatch = matchTvChannel(core, availableChannels)
            if (channelMatch != null) {
                return channelMatch
            }
        }

        // 0.06 Đổi tên TV / TV Box bằng giọng nói tự nhiên ("đổi tên tivi này thành Phòng Khách")
        val renameMatch = REGEX_RENAME_DEVICE.find(core)
        if (renameMatch != null) {
            val rawNewName = REGEX_RENAME_SUFFIX.replace(renameMatch.groupValues[1], "").trim()
            if (rawNewName.length in 2..48) {
                val titled = rawNewName.split(REGEX_WHITESPACE).joinToString(" ") { w ->
                    w.replaceFirstChar { ch -> ch.uppercase() }
                }
                return VoiceCommand.RenameDevice(titled)
            }
        }

        // I. LỆNH ĐIỀU KHIỂN ÂM LƯỢNG TỰ NHIÊN (Compositional On-Device NLU — không phụ thuộc mẫu câu cứng!)
        parseNaturalVolumeCommand(core)?.let { return it }

        // II. LỆNH ĐIỀU KHIỂN HỆ THỐNG TIVI (HOME, BACK, POWER) & TIỆN ÍCH MÀN HÌNH
        if (core.contains("tắt màn hình nghe nhạc") || core.contains("tắt màn hình chỉ nghe tiếng") || core.contains("chỉ nghe tiếng") ||
            core.contains("nghe nhạc tắt màn hình") || core.contains("tắt màn hình nghe âm thanh")) {
            return VoiceCommand.ActivateScreenOffAudio
        }
        val isExitYoutubeToHome = core.contains("youtube") && (
            core.startsWith("thoát ") || core.startsWith("tắt ") || core.startsWith("đóng ") || core.startsWith("rời ")
        )
        if ((!core.contains("youtube") || isExitYoutubeToHome) && (
            core.contains("về trang chủ") || core.contains("về màn hình chính") || core.contains("màn hình chính") || core.contains("về home") || core == "home" || core == "trang chủ"
        )) {
            return VoiceCommand.SystemAction(VoiceCommand.SystemActionType.HOME)
        }
        val isSeekBackOrPrevContext = core.contains("kênh") || core.contains("tập") ||
            core.contains("đoạn") || core.contains("khúc") ||
            REGEX_SEEK_TIME_UNIT.containsMatchIn(core)
        if (((core.contains("quay lại") || core.contains("trở lại")) && !isSeekBackOrPrevContext) ||
            core == "thoát" ||
            core.contains("phim dở quá") || core.contains("đổi phim khác") || core.contains("không coi nữa") || core.contains("không xem nữa")
        ) {
            return VoiceCommand.SystemAction(VoiceCommand.SystemActionType.BACK)
        }
        if (core.contains("chế độ đi ngủ") || core.contains("chế độ ngủ") || core.contains("chuẩn bị ngủ") || core.contains("chuẩn bị đi ngủ")) {
            return VoiceCommand.SetSleepTimer(30, "30 phút")
        }
        if (!core.contains("màn hình chính") && !core.contains("youtube") && (
            core.contains("sáng màn hình") || core.contains("bật màn hình") || core.contains("mở màn hình") ||
            core.contains("đánh thức tivi") || core.contains("thức dậy")
        )) {
            return VoiceCommand.SystemAction(VoiceCommand.SystemActionType.WAKEUP)
        }
        val isScheduledPowerOff = core.contains("hẹn giờ") || core.contains("tắt sau") || core.contains("tự tắt") ||
            REGEX_POWER_OFF_AFTER.containsMatchIn(core)
        if (!isScheduledPowerOff && (
            core.contains("tắt tivi") || core.contains("tắt màn hình") || core.contains("tắt tv") ||
            core.contains("tắt đi ngủ") || core.contains("tao đi ngủ") || core == "đi ngủ" || core == "ngủ thôi"
        )) {
            return VoiceCommand.SystemAction(VoiceCommand.SystemActionType.POWER)
        }
        if (core.contains("đa nhiệm") || core.contains("ứng dụng gần đây") || core.contains("các app đang mở")) {
            return VoiceCommand.SystemAction(VoiceCommand.SystemActionType.RECENTS)
        }
        if (core.contains("cài đặt nhanh") || core.contains("bảng điều khiển nhanh") || core.contains("thanh thông báo")) {
            return VoiceCommand.SystemAction(VoiceCommand.SystemActionType.QUICK_SETTINGS)
        }
        if (core.contains("chụp màn hình") || core.contains("chụp ảnh màn hình")) {
            return VoiceCommand.SystemAction(VoiceCommand.SystemActionType.SCREENSHOT)
        }

        // II.B. CHUYỂN CỔNG HDMI / AV & ĐIỀU KHIỂN MEDIA / UI TOÀN CỤC
        val hdmiMatch = REGEX_HDMI_INPUT.find(core)
        if (hdmiMatch != null) {
            return VoiceCommand.SwitchHdmiInput(hdmiMatch.groupValues[1].trim())
        }
        if (core == "qua bài" || core == "bài tiếp theo" || core == "bài sau" || core == "video tiếp theo") {
            return VoiceCommand.GlobalMediaControl(VoiceCommand.MediaKeyAction.NEXT)
        }
        if (core == "bài trước" || core == "lùi bài" || core == "video trước") {
            return VoiceCommand.GlobalMediaControl(VoiceCommand.MediaKeyAction.PREVIOUS)
        }
        val uiClickMatch = REGEX_UI_CLICK.find(core)
        if (uiClickMatch != null) {
            val target = uiClickMatch.groupValues[1].trim()
            if (target.isNotBlank() && !target.contains("tập ") && !target.contains("kênh ")) {
                return VoiceCommand.UiClickText(target)
            }
        }
        if (core == "cuộn xuống" || core == "kéo xuống" || core == "lướt xuống" || core == "xuống dưới") {
            return VoiceCommand.UiScroll(forward = true)
        }
        if (core == "cuộn lên" || core == "kéo lên" || core == "lướt lên" || core == "lên trên") {
            return VoiceCommand.UiScroll(forward = false)
        }
        if (core == "mở tivi" || core == "bật tivi" || core == "xem tivi" || core == "bật tv" || core == "mở tv") {
            return VoiceCommand.Resume
        }

        // III. LỆNH ĐIỀU KHIỂN PHÁT (Playback Controls)
        val hasEpisodeOrMediaWord = core.contains("tập") || core.contains("bài") || core.contains("video")
        when {
            !hasEpisodeOrMediaWord && (
                core.contains("kênh tiếp") || core.contains("tiếp theo") || core.contains("chuyển tiếp") || core.contains("kênh sau") ||
                core.contains("kênh khác") || core.contains("đổi kênh")
            ) -> {
                return VoiceCommand.NextChannel
            }
            core.contains("kênh trước") || core.contains("kênh lùi") || core.contains("kênh vừa xem") ||
            core.contains("kênh hồi nãy") || core.contains("quay lại kênh cũ") -> {
                return VoiceCommand.PreviousChannel
            }
            core.contains("tạm dừng") || core == "dừng" || core == "pause" || core.contains("dừng lại") ||
            core.contains("ngưng lại") || core.contains("chờ tí") || core == "đứng im" -> {
                return VoiceCommand.Pause
            }
            core.contains("phát tiếp") || core.contains("tiếp tục") || core == "play" || core == "phát" ||
            core.contains("coi tiếp") || core.contains("xem tiếp") || core.contains("chạy tiếp") -> {
                return VoiceCommand.Resume
            }
            core.contains("đổi nguồn") || core.contains("đổi server") || core.contains("server dự phòng") ||
            core.contains("đổi link") || core.contains("link này lag") || core.contains("lag quá") ||
            core.contains("giật quá") || core.contains("đứng hình") || core.contains("đổi luồng") -> {
                return VoiceCommand.SwitchBackupSource
            }
            core.contains("tràn viền") || core.contains("toàn màn hình") || core.contains("tỷ lệ") ||
            core.contains("co giãn") || core.contains("phóng to màn hình") -> {
                return VoiceCommand.ToggleStretch
            }
        }

        // III.B. LỆNH ĐIỀU KHIỂN VIDEO CHUYÊN SÂU (Tua thời gian & Chọn tập phim)
        if (core.contains("tập tiếp") || core.contains("tập sau") || core.contains("qua tập mới") ||
            core.contains("tập này coi rồi") || core.contains("tập này xem rồi") || core.contains("chán tập này") ||
            core.contains("qua tập sau") || core.contains("tập kế tiếp") || core.contains("chuyển tập sau")) {
            return VoiceCommand.NextEpisode
        }
        if (core.contains("tập trước") || core.contains("lùi tập") || core.contains("tập vừa rồi") ||
            core.contains("xem lại tập trước") || core.contains("lùi lại tập trước") || core.contains("chuyển tập trước")) {
            return VoiceCommand.PreviousEpisode
        }

        val epMatch = REGEX_EPISODE_NUM.find(core)
        if (epMatch != null) {
            val epNum = epMatch.groupValues[1].toIntOrNull()
            if (epNum != null && epNum > 0) {
                return VoiceCommand.SwitchEpisode(epNum)
            }
        }

        val seekToMatch = REGEX_SEEK_TO.find(core)
        if (seekToMatch != null && (core.contains("phút") || core.contains("giờ") || core.contains("tiếng"))) {
            val hours = seekToMatch.groupValues[1].toIntOrNull() ?: 0
            val minutes = seekToMatch.groupValues[2].toIntOrNull() ?: seekToMatch.groupValues[3].toIntOrNull() ?: 0
            if (hours > 0 || minutes > 0) {
                val totalMs = (hours * 3600L + minutes * 60L) * 1000L
                val label = if (hours > 0) "${hours}h${minutes}p" else "phút thứ $minutes"
                return VoiceCommand.SeekTo(totalMs, label)
            }
        }

        val isPlaybackSpeedPhrase = core.contains("tốc độ") || core.contains("phát nhanh") ||
            core.contains("phát chậm") || REGEX_SPEED_X.containsMatchIn(core) ||
            core.contains("chút") || core.contains("tí") || core.contains("nửa")
        val seekForwardMatch = REGEX_SEEK_FORWARD.find(core)
        if (seekForwardMatch != null && !isPlaybackSpeedPhrase && (core.contains("tua") || core.contains("nhanh"))) {
            val num = seekForwardMatch.groupValues[1].toIntOrNull()
            val unit = seekForwardMatch.groupValues[2]
            if (num != null && num > 0) {
                val sec = if (unit == "phút" || unit == "p") num * 60 else num
                return VoiceCommand.SeekDelta(sec, "+${sec}s")
            }
        }

        val seekBackMatch = REGEX_SEEK_BACK.find(core)
        if (seekBackMatch != null) {
            val num = seekBackMatch.groupValues[1].toIntOrNull()
            val unit = seekBackMatch.groupValues[2]
            if (num != null && num > 0) {
                val sec = if (unit == "phút" || unit == "p") num * 60 else num
                return VoiceCommand.SeekDelta(-sec, "-${sec}s")
            }
        }

        // Tua ngôn ngữ tự nhiên không có số giây cụ thể (Natural seek conversational default)
        if (core.contains("tua qua đoạn này") || core.contains("tua qua khúc này") || core.contains("bỏ qua đoạn này") ||
            core.contains("qua đoạn này") || core == "tua nhanh" || core == "tua đi" || core == "tua tới" || core == "nhanh lên") {
            return VoiceCommand.SeekDelta(30, "+30s")
        }
        if (core.contains("tua lại chút") || core.contains("tua lại tí") || core.contains("lùi lại chút") ||
            core.contains("lùi lại tí") || core.contains("nghe không kịp") || core.contains("nghe không rõ đoạn này") ||
            core.contains("xem lại đoạn này") || core == "tua lại" || core == "lùi lại") {
            return VoiceCommand.SeekDelta(-15, "-15s")
        }

        // III.C. LỆNH ĐIỀU KHIỂN TÍNH NĂNG XEM PHIM NÂNG CAO
        // 0. Tiện ích hẹn giờ ngủ (Sleep Timer & Chế độ đi ngủ)
        if (core.contains("hẹn giờ") || core.contains("tắt sau") || core.contains("tự tắt") ||
            REGEX_POWER_OFF_AFTER.containsMatchIn(core) ||
            core.contains("chế độ đi ngủ") || core.contains("đi ngủ thôi") || core.contains("chuẩn bị ngủ") || core == "ngủ thôi"
        ) {
            val sleepMatch = REGEX_SLEEP_TIMER.find(core)
            val num = sleepMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
            val unit = sleepMatch?.groupValues?.getOrNull(2)
            if (core.contains("tắt hẹn giờ") || core.contains("hủy hẹn giờ") || (num == 0)) {
                return VoiceCommand.SetSleepTimer(0, "Tắt hẹn giờ")
            } else if (num != null && num > 0) {
                val mins = if (unit == "tiếng" || unit == "giờ") num * 60 else num
                return VoiceCommand.SetSleepTimer(mins, "${mins} phút")
            } else if (core.contains("chế độ đi ngủ") || core.contains("đi ngủ thôi") || core.contains("chuẩn bị ngủ") || core == "ngủ thôi" || core.contains("30 phút")) {
                return VoiceCommand.SetSleepTimer(30, "30 phút")
            } else if (core.contains("60 phút") || core.contains("1 tiếng") || core.contains("1 giờ")) {
                return VoiceCommand.SetSleepTimer(60, "60 phút")
            }
        }

        // 0.1 Chế độ ban đêm / Dịu mắt / Lọc ánh sáng xanh
        if (core.contains("chế độ ban đêm") || core.contains("dịu mắt") || core.contains("lọc ánh sáng xanh") || core.contains("chống mỏi mắt")) {
            return VoiceCommand.ToggleNightMode
        }

        // 0.2 Tắt màn hình chỉ nghe tiếng (Audio Only / Screen Off Saver)
        if (core.contains("tắt màn hình nghe nhạc") || core.contains("tắt màn hình chỉ nghe tiếng") || core.contains("chỉ nghe tiếng") ||
            core.contains("nghe nhạc tắt màn hình") || core.contains("tắt màn hình nghe âm thanh")) {
            return VoiceCommand.ActivateScreenOffAudio
        }

        // 0.3 Khóa trẻ em / Khóa cảm ứng
        if (core.contains("khóa màn hình") || core.contains("khóa trẻ em") || core.contains("khóa cảm ứng") || core.contains("chế độ trẻ em")) {
            return VoiceCommand.ToggleTouchLock
        }

        // 0.4 Hình trong hình (Picture-in-Picture / Thu nhỏ màn hình)
        if (core.contains("thu nhỏ màn hình") || core.contains("hình trong hình") || core.contains("chế độ pip") || core.contains("cửa sổ nổi") || core == "pip") {
            return VoiceCommand.EnterPip
        }

        // 0.5 Bộ lọc màu điện ảnh (Cinematic Filter)
        if (core.contains("đổi bộ lọc") || core.contains("bộ lọc điện ảnh") || core.contains("màu điện ảnh") || core.contains("chế độ điện ảnh")) {
            return VoiceCommand.CycleCinematicFilter
        }

        // 0.6 Chẩn đoán luồng phát & Phần cứng (Diagnostics HUD)
        if (core.contains("thông số luồng") || core.contains("kiểm tra luồng") || core.contains("chẩn đoán mạng") || core.contains("xem thông số") || core.contains("thông số phát")) {
            return VoiceCommand.ShowDiagnostics
        }

        // 1. Bỏ qua mở đầu (Skip Intro)
        if (core.contains("bỏ qua mở đầu") || core.contains("skip intro") || core.contains("qua phần mở đầu") ||
            core.contains("bỏ qua giới thiệu") || core.contains("bỏ giới thiệu") || core.contains("qua mở đầu")) {
            return VoiceCommand.SkipIntro
        }

        // 2. Bật / Tắt phụ đề (Subtitles)
        if (core.contains("bật phụ đề") || core.contains("tắt phụ đề") || core == "phụ đề" || core == "subtitle") {
            return VoiceCommand.ToggleSubtitle
        }

        // 3. Lọc rõ lời thoại & tăng giọng nói (DRC Clear Voice Boost)
        if (core.contains("lọc giọng nói") || core.contains("rõ lời thoại") || core.contains("tăng giọng nói") ||
            core.contains("lọc âm đàm thoại") || core.contains("chế độ lời thoại") || core.contains("voice boost") ||
            core.contains("lọc tiếng") || core.contains("lọc thoại")) {
            return VoiceCommand.ToggleClearDialog
        }

        // 4. Chuyển kênh âm thanh / Thuyết minh / Audio Boost
        if (core.contains("đổi thuyết minh") || core.contains("đổi lồng tiếng") || core.contains("đổi ngôn ngữ") ||
            core.contains("chuyển thuyết minh") || core.contains("chuyển lồng tiếng")) {
            return VoiceCommand.SwitchAudioTrack
        }

        // 5. Điều chỉnh tốc độ phát video (Playback Speed)
        if (core.contains("tốc độ") || core.contains("nhanh hơn") || core.contains("chậm lại") ||
            core.contains("phát nhanh") || core.contains("phát chậm") ||
            core.contains("chậm 1 nửa") || core.contains("chậm một nửa") ||
            core.contains("nhanh 1 chút") || core.contains("nhanh một chút")
        ) {
            return when {
                core.contains("0.5") || core.contains("chậm một nửa") || core.contains("chậm 1 nửa") -> VoiceCommand.SetPlaybackSpeed(0.5f, "0.5x")
                core.contains("0.75") || core.contains("chậm") -> VoiceCommand.SetPlaybackSpeed(0.75f, "0.75x")
                core.contains("bình thường") || core.contains("1.0") || core.contains("1x") || core == "tốc độ chuẩn" -> VoiceCommand.SetPlaybackSpeed(1.0f, "1.0x")
                core.contains("1.25") || core.contains("nhanh một chút") || core.contains("nhanh 1 chút") || core.contains("nhanh hơn một chút") || core.contains("nhanh hơn 1 chút") -> VoiceCommand.SetPlaybackSpeed(1.25f, "1.25x")
                core.contains("1.5") || core.contains("nhanh vừa") -> VoiceCommand.SetPlaybackSpeed(1.5f, "1.5x")
                core.contains("2.0") || core.contains("2x") || core.contains("nhanh gấp đôi") || core.contains("cực nhanh") -> VoiceCommand.SetPlaybackSpeed(2.0f, "2.0x")
                core.contains("phát nhanh") -> VoiceCommand.SetPlaybackSpeed(1.5f, "1.5x")
                core.contains("nhanh hơn") -> VoiceCommand.SetPlaybackSpeed(1.25f, "1.25x")
                else -> VoiceCommand.SetPlaybackSpeed(1.0f, "1.0x")
            }
        }

        // IV. CÀI ĐẶT HỆ THỐNG TIVI (Wifi, Bluetooth, Cài đặt ứng dụng, Âm thanh, Màn hình...)
        if (core.contains("wifi") || core.contains("mạng internet") || core.contains("cài đặt mạng")) {
            return VoiceCommand.OpenSetting(VoiceCommand.SettingType.WIFI)
        }
        if (core.contains("bluetooth")) {
            return VoiceCommand.OpenSetting(VoiceCommand.SettingType.BLUETOOTH)
        }
        if (core.contains("cài đặt âm thanh") || core.contains("chỉnh âm thanh")) {
            return VoiceCommand.OpenSetting(VoiceCommand.SettingType.SOUND)
        }
        if (core.contains("cài đặt màn hình") || core.contains("cài đặt hiển thị")) {
            return VoiceCommand.OpenSetting(VoiceCommand.SettingType.DISPLAY)
        }
        if (core.contains("quản lý ứng dụng") || core.contains("cài đặt ứng dụng") || core.contains("danh sách ứng dụng")) {
            return VoiceCommand.OpenSetting(VoiceCommand.SettingType.APPS)
        }
        if (core.contains("cài đặt ngày giờ") || core.contains("chỉnh giờ")) {
            return VoiceCommand.OpenSetting(VoiceCommand.SettingType.DATE)
        }
        if (core.contains("trợ năng") || core.contains("accessibility")) {
            return VoiceCommand.OpenSetting(VoiceCommand.SettingType.ACCESSIBILITY)
        }
        if (core.contains("cài đặt hệ thống") || core.contains("cài đặt tivi") || core == "cài đặt" || core == "settings" ||
            core.startsWith("mở cài đặt") || core.startsWith("vào cài đặt")) {
            return VoiceCommand.OpenSetting(VoiceCommand.SettingType.SYSTEM)
        }

        // V. KIỂM TRA PHIM & DUYỆT THỂ LOẠI / DANH MỤC (BrowseCategory)
        val isCategoryIntent = core.contains("kiểm tra ") || core.contains("danh mục ") || core.contains("thể loại ") ||
                               core.contains("danh sách ") || core.startsWith("xem danh mục") || core.startsWith("chọn thể loại")

        if (core.contains("phim yêu thích") || core.contains("tủ phim yêu thích") || (isCategoryIntent && core.contains("yêu thích"))) {
            return VoiceCommand.BrowseCategory("fav-movies", "Phim Yêu Thích")
        }
        if (core.contains("phim mới") || (isCategoryIntent && core.contains("mới"))) {
            return VoiceCommand.BrowseCategory("all", "Phim Mới Cập Nhật")
        }
        if (core.contains("phim lẻ") || (isCategoryIntent && core.contains("lẻ"))) {
            return VoiceCommand.BrowseCategory("phim-le", "Phim Lẻ")
        }
        if (core.contains("phim bộ thuyết minh") || core.contains("phim thuyết minh") || (isCategoryIntent && core.contains("thuyết minh"))) {
            return VoiceCommand.BrowseCategory("phim-thuyet-minh", "Phim Bộ Thuyết Minh")
        }
        if (core.contains("phim bộ") || (isCategoryIntent && core.contains("bộ"))) {
            return VoiceCommand.BrowseCategory("phim-bo", "Phim Bộ")
        }
        if (core.contains("hoạt hình") || core.contains("anime")) {
            return VoiceCommand.BrowseCategory("hoat-hinh", "Phim Hoạt Hình")
        }
        if (core.contains("phim chiếu rạp") || core.contains("chiếu rạp") || core.contains("phim rạp")) {
            return VoiceCommand.BrowseCategory("phim-chieu-rap", "Phim Chiếu Rạp")
        }
        if (core.contains("cổ trang") || core.contains("tvb") || core.contains("phim tvb")) {
            return VoiceCommand.BrowseCategory("co-trang", "Cổ Trang & TVB")
        }
        if (core.contains("phim 4k") || core.contains("4k cinema") || core.contains("torrent")) {
            return VoiceCommand.BrowseCategory("torrent-4k", "Phim 4K Cinema")
        }
        if (isCategoryIntent && (core.contains("bóng đá") || core.contains("thể thao"))) {
            return VoiceCommand.BrowseCategory("tv-live", "Bóng Đá & TV")
        }
        if (core.contains("phim hành động") || (isCategoryIntent && core.contains("hành động"))) {
            return VoiceCommand.BrowseCategory("hanh-dong", "Hành Động")
        }
        if (core.contains("phim kinh dị") || (isCategoryIntent && core.contains("kinh dị"))) {
            return VoiceCommand.BrowseCategory("kinh-di", "Kinh Dị")
        }
        if (core.contains("phim viễn tưởng") || (isCategoryIntent && core.contains("viễn tưởng"))) {
            return VoiceCommand.BrowseCategory("vien-tuong", "Viễn Tưởng")
        }
        if (core.contains("phim hài") || (isCategoryIntent && core.contains("hài hước"))) {
            return VoiceCommand.BrowseCategory("hai-huoc", "Hài Hước")
        }
        if (core.contains("tv show") || (isCategoryIntent && core.contains("shows"))) {
            return VoiceCommand.BrowseCategory("tv-shows", "TV Shows")
        }

        // VI. LỆNH TÌM KIẾM & PHÁT NHẠC / VIDEO CHUYÊN SÂU TRÊN YOUTUBE
        val isYoutubeExplicit = core.contains("youtube")
        val isMusicOrKaraoke = core.contains("nhạc") || core.contains("karaoke") ||
                               core.contains("bài hát") || core.contains("ca khúc") ||
                               core.contains("ca sĩ") || core.contains("hài kịch") ||
                               core.contains("hài ") || core.contains("bolero") ||
                               core.contains("remix") || core.contains("acoustic") ||
                               core.contains("cover") || core.contains("live music") ||
                               core.contains("mv ") || core.contains("clip ")

        if (isYoutubeExplicit || isMusicOrKaraoke) {
            // Kiểm tra nếu người dùng chỉ muốn mở ứng dụng YouTube (không tìm kiếm video cụ thể)
            var justAppCheck = core
            for (p in listOf(
                "mở màn hình chính ", "vào màn hình chính ", "bật màn hình chính ", "về màn hình chính ", "màn hình chính ",
                "mở trang chủ ", "vào trang chủ ", "bật trang chủ ", "về trang chủ ", "trang chủ ",
                "mở ứng dụng ", "bật ứng dụng ", "chạy ứng dụng ", "vào ứng dụng ",
                "mở app ", "bật app ", "chạy app ", "vào app ",
                "mở ", "bật ", "chạy ", "vào "
            )) {
                if (justAppCheck.startsWith(p)) {
                    justAppCheck = justAppCheck.removePrefix(p).trim()
                    break
                }
            }
            for (s in GENERAL_SUFFIXES) {
                if (justAppCheck.endsWith(s)) {
                    justAppCheck = justAppCheck.removeSuffix(s).trim()
                    break
                }
            }
            if (justAppCheck == "youtube" || justAppCheck == "youtube trang chủ" || justAppCheck == "youtube màn hình chính") {
                return VoiceCommand.OpenApp("youtube")
            }

            // Người dùng tìm bài hát, ca sĩ, video:
            // 1. Tách bỏ các chỉ định YouTube
            var searchTarget = core
            for (ym in YOUTUBE_MARKERS) {
                if (searchTarget.contains(ym)) {
                    searchTarget = searchTarget.replace(ym, "").trim()
                }
            }
            searchTarget = searchTarget.replace("youtube", "").trim()

            // 2. Multi-Pass Query Sanitizer: Gọt sạch toàn bộ từ rác, tiền tố hành động & từ đệm
            val noisePrefixes = listOf(
                "em hãy ", "hãy ", "tải ", "hải ", "thử ", "làm ơn ", "vui lòng ",
                "mở bài hát ", "bật bài hát ", "nghe bài hát ", "tìm bài hát ",
                "mở ca khúc ", "bật ca khúc ", "nghe ca khúc ", "tìm ca khúc ",
                "mở ca sĩ ", "bật ca sĩ ", "nghe ca sĩ ", "tìm ca sĩ ", "ca sĩ ",
                "mở bài ", "bật bài ", "nghe bài ", "tìm bài ",
                "mở nhạc ", "bật nhạc ", "nghe nhạc ", "tìm nhạc ",
                "mở karaoke ", "bật karaoke ", "hát karaoke ", "karaoke ",
                "mở hài ", "xem hài ", "bật hài ", "hài kịch ", "hài ",
                "mở ", "bật ", "nghe ", "tìm kiếm ", "tìm ", "xem ", "chiếu ", "phát "
            )
            var cleanedMore = true
            while (cleanedMore) {
                cleanedMore = false
                for (p in noisePrefixes) {
                    if (searchTarget.startsWith(p)) {
                        searchTarget = searchTarget.removePrefix(p).trim()
                        cleanedMore = true
                        break
                    }
                }
            }

            if (searchTarget == "mở nhạc" || searchTarget == "bật nhạc" || searchTarget == "nghe nhạc") {
                searchTarget = ""
            }

            // 3. Tách bỏ các hậu tố thân mật giao tiếp tiếng Việt ("cho anh", "giúp em"...)
            for (s in GENERAL_SUFFIXES) {
                if (searchTarget.endsWith(s)) {
                    searchTarget = searchTarget.removeSuffix(s).trim()
                    break
                }
            }

            // 4. Nếu sau khi tách chỉ còn trống hoặc từ "nhạc", đề xuất mở nhạc tuyển chọn hot nhất
            val finalSearch = when {
                searchTarget.isBlank() || searchTarget == "nhạc" -> "nhạc tuyển chọn hay nhất"
                core.contains("karaoke") && !searchTarget.contains("karaoke") -> "karaoke $searchTarget"
                else -> searchTarget
            }

            return VoiceCommand.YouTubeSearch(finalSearch)
        }

        // VII. MỞ MỌI ỨNG DỤNG BẤT KỲ TRÊN TIVI (Universal App Launcher)
        val isAppCommand = core.startsWith("mở ứng dụng ") || core.startsWith("mở app ") ||
                           core.startsWith("bật ứng dụng ") || core.startsWith("bật app ") ||
                           core.startsWith("chạy ứng dụng ") || core.startsWith("chạy app ") ||
                           core.startsWith("vào ứng dụng ") || core.startsWith("vào app ") ||
                           core.startsWith("khởi động ứng dụng ") || core.startsWith("khởi động app ")

        if (isAppCommand) {
            var appName = core
            for (p in listOf(
                "mở ứng dụng ", "mở app ", "bật ứng dụng ", "bật app ",
                "chạy ứng dụng ", "chạy app ", "vào ứng dụng ", "vào app ",
                "khởi động ứng dụng ", "khởi động app "
            )) {
                if (appName.startsWith(p)) {
                    appName = appName.removePrefix(p).trim()
                    break
                }
            }
            for (s in GENERAL_SUFFIXES) {
                if (appName.endsWith(s)) {
                    appName = appName.removeSuffix(s).trim()
                    break
                }
            }
            if (appName.isNotBlank()) {
                return VoiceCommand.OpenApp(appName)
            }
        }

        // Tên các ứng dụng phổ biến trên TV khi người dùng nói trực tiếp (VD: "mở netflix", "vào vlc", "kodi")
        // Không để knownApps đánh chặn câu lệnh mở phim hoặc tìm kiếm rõ ràng (VD: "mở phim Cửa Hàng Ánh Sáng")
        val isMovieOrSearchPrefix = core.startsWith("mở phim ") || core.startsWith("bật phim ") ||
            core.startsWith("xem phim ") || core.startsWith("chiếu phim ") ||
            core.startsWith("coi phim ") || core.startsWith("tìm phim ") ||
            core.startsWith("phim ") || core.startsWith("tìm kiếm ") || core.startsWith("tìm ")
        if (!isMovieOrSearchPrefix) {
            val knownApps = listOf(
                "netflix", "kodi", "vlc", "spotify", "vieon", "fpt play", "tv360",
                "vtvgo", "xplore", "x-plore", "monster tv", "smarttube", "tiktok", "zing mp3",
                "ch play", "google play", "cửa hàng ứng dụng", "facebook", "fb", "chrome", "trình duyệt"
            )
            for (app in knownApps) {
                val matched = if (app.length <= 4) {
                    (KNOWN_SHORT_APP_REGEXES[app] ?: Regex("(?<!\\p{L})${Regex.escape(app)}(?!\\p{L})")).containsMatchIn(core)
                } else {
                    core.contains(app)
                }
                if (matched) {
                    return VoiceCommand.OpenApp(app)
                }
            }
            if (core == "cửa hàng" || core == "mở cửa hàng" || core == "vào cửa hàng") {
                return VoiceCommand.OpenApp("ch play")
            }
        }

        // VIII. LỆNH MỞ PHIM & TÌM KIẾM PHIM TRONG DUYTV
        val isMovieExplicit = core.startsWith("mở phim ") || core.startsWith("bật phim ") ||
                              core.startsWith("xem phim ") || core.startsWith("chiếu phim ") ||
                              core.startsWith("coi phim ") || core.startsWith("phim ") ||
                              core.startsWith("tìm phim ")

        if (isMovieExplicit) {
            var movieTitle = core
            for (p in listOf(
                "mở phim ", "bật phim ", "xem phim ", "chiếu phim ", "coi phim ", "tìm phim ", "phim "
            )) {
                if (movieTitle.startsWith(p)) {
                    movieTitle = movieTitle.removePrefix(p).trim()
                    break
                }
            }
            for (s in GENERAL_SUFFIXES) {
                if (movieTitle.endsWith(s)) {
                    movieTitle = movieTitle.removeSuffix(s).trim()
                    break
                }
            }
            if (movieTitle.isNotBlank()) {
                return VoiceCommand.OpenMovie(movieTitle)
            }
        }

        if (core.startsWith("tìm kiếm ") || core.startsWith("tìm ")) {
            var searchTxt = core.removePrefix("tìm kiếm ").removePrefix("tìm ").trim()
            for (s in GENERAL_SUFFIXES) {
                if (searchTxt.endsWith(s)) {
                    searchTxt = searchTxt.removeSuffix(s).trim()
                    break
                }
            }
            if (searchTxt.isNotBlank()) {
                return VoiceCommand.SearchMovie(searchTxt)
            }
        }

        return VoiceCommand.Unknown(rawText)
    }

    /**
     * Khớp kênh truyền hình & nhà đài cực nhanh 0ms (VTV, HTV, VTC, THVL, SCTV, K+, BTV, Today...)
     */
    fun matchTvChannel(core: String, availableChannels: List<TvChannel>): VoiceCommand.SwitchChannel? {
        val channels = if (availableChannels.isNotEmpty()) availableChannels else MovieRepository.getVerifiedOfficialChannels()
        if (channels.isEmpty()) return null

        val trimmed = core.trim()
        // 0. Khẩu lệnh chung muốn xem truyền hình: "mở đài", "xem đài", "bật đài", "đài", "kênh", "truyền hình", "mở tivi", "bật tivi", "xem tivi"
        if (trimmed == "đài" || trimmed == "kênh" || trimmed == "truyền hình" ||
            trimmed == "mở đài" || trimmed == "xem đài" || trimmed == "bật đài" ||
            trimmed == "mở tivi" || trimmed == "bật tivi" || trimmed == "xem tivi" ||
            trimmed == "đài truyền hình" || trimmed == "kênh tivi") {
            val lastIdx = channels.indexOfFirst {
                it.name.equals(AppCacheManager.lastWatchedChannelName, ignoreCase = true)
            }
            val targetIdx = if (lastIdx >= 0) lastIdx else 0
            return VoiceCommand.SwitchChannel(targetIdx, channels[targetIdx])
        }

        // 1. Loại bỏ tiền tố hành động
        var cleanedTarget = core
        for (prefix in ACTION_PREFIXES) {
            if (cleanedTarget.startsWith(prefix)) {
                cleanedTarget = cleanedTarget.removePrefix(prefix).trim()
                break
            }
        }

        // 2. Loại bỏ hậu tố thân mật giao tiếp tiếng Việt ("cho anh", "giúp em", "hộ tôi"...)
        for (suffix in GENERAL_SUFFIXES) {
            if (cleanedTarget.endsWith(suffix)) {
                cleanedTarget = cleanedTarget.removeSuffix(suffix).trim()
                break
            }
        }

        if (cleanedTarget.isBlank() || cleanedTarget == "đài" || cleanedTarget == "kênh" ||
            cleanedTarget == "tivi" || cleanedTarget == "tv" || cleanedTarget == "truyền hình" ||
            cleanedTarget == "đài truyền hình" || cleanedTarget == "kênh tivi") {
            val lastIdx = channels.indexOfFirst {
                it.name.equals(AppCacheManager.lastWatchedChannelName, ignoreCase = true)
            }
            val targetIdx = if (lastIdx >= 0) lastIdx else 0
            return VoiceCommand.SwitchChannel(targetIdx, channels[targetIdx])
        }

        // A. Khớp theo số kênh trực tiếp ("kênh 5", "số 10")
        val numberMatch = REGEX_CHANNEL_NUMBER_ONLY.find(cleanedTarget)
        if (numberMatch != null) {
            val channelNumber = numberMatch.groupValues[1].toIntOrNull()
            if (channelNumber != null && channelNumber in 1..channels.size) {
                val targetIdx = channelNumber - 1
                return VoiceCommand.SwitchChannel(targetIdx, channels[targetIdx])
            }
        }

        val chIndex = getOrBuildChannelIndex(channels)

        // B. Khớp nhà đài chính khi người dùng không đọc số (Flagship Defaults)
        val targetNoAccent = removeAccents(cleanedTarget)
        if (cleanedTarget == "vtv" || targetNoAccent == "vtv" || cleanedTarget == "thời sự" ||
            cleanedTarget == "tin tức" || cleanedTarget.contains("thời sự") || cleanedTarget.contains("tin tức") ||
            targetNoAccent.contains("thoi su") || targetNoAccent.contains("tin tuc")) {
            val idx = chIndex.normalizedKeyToIndex["vtv1"] ?: channels.indexOfFirst { it.name.startsWith("VTV1", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (cleanedTarget == "htv" || targetNoAccent == "htv") {
            val idx = chIndex.normalizedKeyToIndex["htv7"] ?: channels.indexOfFirst { it.name.startsWith("HTV7", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (cleanedTarget == "vtc" || targetNoAccent == "vtc") {
            val idx = chIndex.normalizedKeyToIndex["vtc1"] ?: channels.indexOfFirst { it.name.startsWith("VTC1", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        // Chỉ mặc định THVL1 khi người dùng KHÔNG đọc rõ số kênh 2, 3, 4 hoặc 5
        val specificThvlMatch = REGEX_SPECIFIC_THVL.find(targetNoAccent)
        if (specificThvlMatch != null) {
            val num = specificThvlMatch.groupValues[1]
            val idx = chIndex.normalizedKeyToIndex["thvl$num"] ?: channels.indexOfFirst { it.name.startsWith("THVL$num", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        // Truyền Hình Cáp SCTV (khớp O(1) theo mã kênh chuẩn để SCTV2 không bắt nhầm SCTV20)
        if (targetNoAccent.contains("sctv phim") || targetNoAccent.contains("sctv tong hop") || targetNoAccent.contains("sctvpth")) {
            val idx = chIndex.normalizedKeyToIndex["sctvpth"] ?: -1
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        val specificSctvMatch = REGEX_SPECIFIC_SCTV.find(targetNoAccent)
        if (specificSctvMatch != null) {
            val sctvKey = "sctv${specificSctvMatch.groupValues[1]}"
            val idx = chIndex.normalizedKeyToIndex[sctvKey] ?: -1
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (cleanedTarget == "sctv" || targetNoAccent == "sctv") {
            val idx = chIndex.normalizedKeyToIndex["sctv9"]
                ?: channels.indexOfFirst { it.name.startsWith("SCTV", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (cleanedTarget == "thvl" || targetNoAccent == "thvl" ||
            cleanedTarget == "vinh long" || targetNoAccent == "vinh long" || cleanedTarget == "vĩnh long" ||
            cleanedTarget.contains("vĩnh long") || targetNoAccent.contains("vinh long") ||
            cleanedTarget.contains("miền tây") || targetNoAccent.contains("mientay") || targetNoAccent.contains("mien tay")) {
            val idx = chIndex.normalizedKeyToIndex["thvl1"] ?: channels.indexOfFirst { it.name.startsWith("THVL1", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (cleanedTarget == "k+" || targetNoAccent == "k+") {
            val idx = channels.indexOfFirst { it.name.contains("K+", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (cleanedTarget.contains("đồng tháp") || targetNoAccent.contains("dong thap") || targetNoAccent.contains("thdt") || targetNoAccent.contains("dongthap")) {
            val idx = channels.indexOfFirst { it.name.contains("Đồng Tháp", ignoreCase = true) || it.name.contains("THĐT", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (targetNoAccent == "antv" || targetNoAccent.startsWith("antv ") || targetNoAccent.contains("an ninh")) {
            val idx = channels.indexOfFirst { it.name.contains("ANTV", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (targetNoAccent.contains("qpvn") || targetNoAccent.contains("quoc phong")) {
            val idx = channels.indexOfFirst { it.name.contains("QPVN", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (targetNoAccent.contains("ha noi") || targetNoAccent.contains("hanoi")) {
            val targetName = if (targetNoAccent.contains("2")) "Hà Nội 2" else "Hà Nội 1"
            val idx = channels.indexOfFirst { it.name.contains(targetName, ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (targetNoAccent.contains("da nang") || targetNoAccent.contains("danang") || targetNoAccent == "drt") {
            val idx = channels.indexOfFirst { it.name.contains("Đà Nẵng", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (targetNoAccent.contains("can tho") && !targetNoAccent.contains("vtv")) {
            val idx = channels.indexOfFirst { it.name.startsWith("Cần Thơ", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }
        if (targetNoAccent.contains("an giang")) {
            val idx = channels.indexOfFirst { it.name.contains("An Giang", ignoreCase = true) }
            if (idx >= 0) return VoiceCommand.SwitchChannel(idx, channels[idx])
        }

        // C. Khớp O(1) theo mã định danh kênh chuẩn (ChannelLookupIndex)
        val normalizedTargetKey = MovieRepository.normalizeChannelKey(cleanedTarget)
        if (normalizedTargetKey.isNotBlank()) {
            val directKeyMatchIdx = chIndex.normalizedKeyToIndex[normalizedTargetKey] ?: -1
            if (directKeyMatchIdx >= 0) {
                return VoiceCommand.SwitchChannel(directKeyMatchIdx, channels[directKeyMatchIdx])
            }
        }

        // D. Khớp mờ theo khoảng cách ngữ âm Levenshtein & Substring (dùng mảng precomputed O(1) không re-allocate)
        val compactTarget = REGEX_NON_ALNUM.replace(targetNoAccent, "")
        if (compactTarget.isNotBlank()) {
            val fuzzyIdx = fuzzyMatchChannel(compactTarget, channels, chIndex)
            if (fuzzyIdx >= 0) {
                return VoiceCommand.SwitchChannel(fuzzyIdx, channels[fuzzyIdx])
            }

            // Thử khớp theo tên gốc không dấu đã precompute
            if (targetNoAccent.length >= 2) {
                val noAccentNames = chIndex.noAccentNames
                for (i in noAccentNames.indices) {
                    val chNoAccent = noAccentNames[i]
                    if (chNoAccent.length >= 3 && (chNoAccent.contains(targetNoAccent) || targetNoAccent.contains(chNoAccent))) {
                        return VoiceCommand.SwitchChannel(i, channels[i])
                    }
                }
            }
        }

        // E. Khớp từ khóa thể thao / bóng đá
        if (core.contains("bóng đá") || core.contains("thể thao") || core.contains("ngoại hạng")) {
            val sportsIdx = channels.indexOfFirst { ch ->
                val group = ch.groupTitle?.uppercase() ?: ""
                val name = ch.name.uppercase()
                group.contains("THỂ THAO") || group.contains("SPORTS") || name.contains("SPORTS") ||
                name.contains("ON FOOTBALL") || name.contains("ON SPORTS") || name.contains("K+")
            }
            if (sportsIdx >= 0) {
                return VoiceCommand.SwitchChannel(sportsIdx, channels[sportsIdx])
            }
        }

        return null
    }

    fun levenshteinDistance(s1: String, s2: String): Int {
        val dp = Array(s1.length + 1) { IntArray(s2.length + 1) }
        for (i in 0..s1.length) dp[i][0] = i
        for (j in 0..s2.length) dp[0][j] = j
        for (i in 1..s1.length) {
            for (j in 1..s2.length) {
                val cost = if (s1[i - 1] == s2[j - 1]) 0 else 1
                dp[i][j] = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost
                )
            }
        }
        return dp[s1.length][s2.length]
    }

    fun fuzzyMatchChannel(query: String, channels: List<TvChannel>): Int {
        return fuzzyMatchChannel(query, channels, getOrBuildChannelIndex(channels))
    }

    private fun fuzzyMatchChannel(query: String, channels: List<TvChannel>, chIndex: ChannelLookupIndex): Int {
        val cleanQuery = REGEX_NON_ALNUM.replace(removeAccents(query), "")
        if (cleanQuery.length < 3) return -1

        var bestIdx = -1
        var bestDistance = Int.MAX_VALUE
        val maxAllowedDist = when {
            cleanQuery.length <= 4 -> 1
            cleanQuery.length <= 7 -> 2
            else -> 3
        }

        val compactKeys = chIndex.compactKeys
        for (i in channels.indices) {
            val cleanCh = compactKeys[i]
            if (cleanCh.isBlank()) continue
            if (cleanCh == cleanQuery) return i
            if (cleanQuery.length >= 3 && cleanCh.contains(cleanQuery)) return i
            if (cleanCh.length >= 4 && cleanQuery.contains(cleanCh)) return i
            if (kotlin.math.abs(cleanQuery.length - cleanCh.length) > maxAllowedDist) continue

            val dist = levenshteinDistance(cleanQuery, cleanCh)
            if (dist <= maxAllowedDist && dist < bestDistance) {
                bestDistance = dist
                bestIdx = i
            }
        }
        return bestIdx
    }

    // [VERIFIED-GOLDEN: natural-volume-nlu | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
    /**
     * Phân tích ngôn ngữ tự nhiên cho âm lượng (Compositional NLU 0ms offline):
     * Không phụ thuộc mẫu câu cứng — tách ngữ nghĩa theo 4 trục:
     * 1. Miền âm thanh + Bộ lọc chống bắt nhầm (phim, tập, kênh, ngôn ngữ "tiếng Anh", thời lượng "2 tiếng", màn hình).
     * 2. Tắt tiếng / Tỉ lệ ("giảm một nửa", "tăng gấp đôi") / Mức tự nhiên ("hết cỡ", "vừa đủ nghe", "nhỏ xíu").
     * 3. Số tùy ý 0..100 (tuyệt đối: "nhỏ xuống tầm 25", "tăng lên hai chục", "để loa 40" vs tương đối: "tăng thêm 15", "nhỏ bớt 20", "tăng 3 nấc").
     * 4. Sắc thái tự nhiên + Đảo cực phàn nàn ("nhỏ quá không nghe" -> TĂNG; "ồn quá/to quá" -> GIẢM; "một chút" -> ±8%, thường -> ±15%, "nhiều/mạnh" -> ±25%).
     */
    private fun parseNaturalVolumeCommand(core: String): VoiceCommand? {
        // 0. Loại trừ các miền ngoài âm lượng (chống False Positive)
        if (core.contains("tắt màn hình") || core.contains("phóng to") || core.contains("thu nhỏ") ||
            core.contains("chữ nhỏ") || core.contains("chữ to") || core.contains("màn hình lớn") ||
            core.contains("màn hình nhỏ") || core.contains("tràn viền") || core.contains("độ sáng") ||
            core.contains("sáng màn hình") || core.contains("tối màn hình") ||
            core.contains("phụ đề") || core.contains("vietsub") || core.contains("thuyết minh") ||
            core.contains("lồng tiếng") || core.contains("tốc độ") || core.contains("tắt tivi") ||
            core.contains("tắt tv") || core.contains("đi ngủ") || core.contains("tắt hẹn giờ") ||
            core.contains("cuộn ") || core.contains("kéo ") || core.contains("lướt ") ||
            core == "lên trên" || core == "xuống dưới" || core.contains("nhanh hơn") ||
            core.contains("chậm lại") || core.contains("nhanh lên") ||
            core.contains("phát nhanh") || core.contains("phát chậm") ||
            core.contains("chậm 1 nửa") || core.contains("chậm một nửa") ||
            core.contains("nhanh 1 chút") || core.contains("nhanh một chút")
        ) {
            return null
        }

        val hasStrongAudioNoun = core.contains("âm lượng") || core.contains("âm thanh") ||
            core.contains("volume") || core.contains(" vol ") || core.endsWith(" vol") || core.startsWith("vol ") ||
            core.contains("loa") ||
            core.contains("tắt tiếng") || core.contains("bật tiếng") || core.contains("mở tiếng") ||
            core.contains("câm tiếng") || core.contains("ngắt tiếng") || core.contains("nhỏ tiếng") ||
            core.contains("to tiếng") || core.contains("lớn tiếng") || core.contains("hạ tiếng") ||
            core.contains("tăng tiếng") || core.contains("giảm tiếng") || core.contains("kích tiếng") ||
            core.contains("dìm tiếng") || core.contains("có tiếng lại")

        if (!hasStrongAudioNoun) {
            if (REGEX_LANGUAGE_TIENG.containsMatchIn(core) || REGEX_DURATION_TIENG.containsMatchIn(core)) return null
            if (core.startsWith("tìm ") || core.startsWith("tìm kiếm ") ||
                core.startsWith("mở ứng dụng ") || core.startsWith("mở app ") ||
                core.contains("hẹn giờ") || core.contains("tắt sau") || core.contains("tua ") ||
                core.contains("tập ") || core.contains("kênh ") || core.contains("đài ") ||
                core.contains("vtv") || core.contains("htv") || core.contains("thvl") || core.contains("sctv") ||
                core.contains("phim") || core.contains("youtube") || core.contains("karaoke") ||
                core.contains("bài hát") || core.contains("nhạc") || core.contains("hdmi")
            ) {
                return null
            }
        }

        val hasTiengAudio = core.contains("tiếng") &&
            !REGEX_LANGUAGE_TIENG.containsMatchIn(core) &&
            !REGEX_DURATION_TIENG.containsMatchIn(core)
        val hasAudioNoun = hasStrongAudioNoun || hasTiengAudio

        val hasMuteCue = core.contains("tắt tiếng") || core.contains("câm tiếng") || core.contains("tắt âm") ||
            core.contains("ngắt tiếng") || core.contains("mute") || core.contains("im lặng") ||
            core.contains("yên lặng") || core.contains("nghe điện thoại") || core.contains("không có tiếng") ||
            (core.contains("bật tiếng") && !REGEX_VOL_NUMBER.containsMatchIn(core)) ||
            (core.contains("mở tiếng") && !REGEX_VOL_NUMBER.containsMatchIn(core)) ||
            core.contains("có tiếng lại") || core.contains("bỏ tắt tiếng") || core.contains("unmute")
        if (hasMuteCue) {
            return VoiceCommand.ToggleMute
        }

        val hasQuietComplaint = REGEX_TOO_QUIET_COMPLAINT.containsMatchIn(core) ||
            core.contains("hơi nhỏ") || core.contains("hơi bé") || core.contains("còn nhỏ") || core.contains("còn bé") ||
            core.contains("nghe không rõ") || core.contains("khó nghe") || core.contains("không nghe thấy") ||
            core.contains("không nghe gì") || core.contains("chả nghe") || core.contains("nghe nhỏ") || core.contains("nghe bé")
        val hasLoudComplaint = REGEX_TOO_LOUD_COMPLAINT.containsMatchIn(core) ||
            core.contains("hơi ồn") || core.contains("bớt ồn") || core.contains("ồn ") || core.endsWith(" ồn") ||
            core == "ồn" || core.contains("điếc") || core.contains("nhức đầu") || core.contains("chói tai")

        val hasMaxCue = core.contains("hết cỡ") || core.contains("hết ga") || core.contains("hết số") ||
            core.contains("kịch kim") || core.contains("tới nóc") || core.contains("tối đa") ||
            (hasAudioNoun && Regex("\\bmax\\b").containsMatchIn(core)) ||
            core == "max" || core == "max volume" || core == "max loa" || core == "max âm lượng" ||
            core.contains("to hết mức") || core.contains("lớn hết cỡ") ||
            core.contains("to nhất") || core.contains("lớn nhất")
        val hasMediumCue = core.contains("vừa đủ nghe") || core.contains("vừa phải") || core.contains("vừa vừa") ||
            core.contains("vừa nghe") || core.contains("mức vừa") || core.contains("mức giữa") ||
            core.contains("trung bình") || core.contains("êm êm")
        val hasWhisperCue = !hasQuietComplaint && (
            core.contains("nhỏ xíu") || core.contains("nhỏ nhất") || core.contains("bé tí") ||
            core.contains("bé xíu") || core.contains("thật nhỏ") || core.contains("khẽ thôi") ||
            core.contains("đêm rồi mở nhỏ") || core.contains("đêm rồi nhỏ thôi") || core.contains("nhỏ thôi để ngủ")
        )

        val wantsUpPhrase = core.contains("tăng âm") || core.contains("tăng loa") || core.contains("tăng tiếng") ||
            core.contains("tăng volume") || core.contains("tăng thêm") || core.contains("tăng lên") ||
            core.contains("tăng chút") || core.contains("tăng 1 chút") || core.contains("tăng tí") || core.contains("tăng 1 tí") ||
            core.contains("tăng nhiều") || core.contains("tăng mạnh") || core == "tăng" ||
            core.contains("to lên") || core.contains("lớn lên") || core.contains("to hơn") || core.contains("lớn hơn") ||
            core.contains("cho to") || core.contains("cho lớn") || core.contains("vặn to") || core.contains("vặn lớn") ||
            core.contains("mở to") || core.contains("mở lớn") || core.contains("lớn tiếng") || core.contains("to tiếng") ||
            core.contains("kích tiếng")
        val wantsDownPhrase = core.contains("giảm âm") || core.contains("giảm loa") || core.contains("giảm tiếng") ||
            core.contains("giảm volume") || core.contains("giảm xuống") || core.contains("giảm bớt") ||
            core.contains("giảm đi") || core.contains("giảm lại") || core.contains("giảm chút") || core.contains("giảm 1 chút") ||
            core.contains("giảm tí") || core.contains("giảm 1 tí") || core.contains("giảm mạnh") || core.contains("giảm nhiều") ||
            core == "giảm" || core.contains("nhỏ lại") || core.contains("nhỏ xuống") || core.contains("nhỏ hơn") ||
            core.contains("nhỏ bớt") || core.contains("nhỏ đi") || core.contains("nhỏ thôi") || core.contains("nhỏ hẳn") ||
            core.contains("cho nhỏ") || core.contains("cho bé") || core.contains("bé lại") || core.contains("bé xuống") ||
            core.contains("vặn nhỏ") || core.contains("hạ xuống") || core.contains("hạ bớt") || core.contains("hạ nhỏ") ||
            core.contains("hạ tiếng") || core.contains("dìm tiếng")

        val hasRatioCue = core.contains("phân nửa") || core.contains("1 nửa") || core.contains("một nửa") ||
            core.contains("gấp đôi") || core.contains("gấp 2")
        val hasVolumeCue = hasAudioNoun || hasQuietComplaint || hasLoudComplaint ||
            hasMaxCue || hasMediumCue || hasWhisperCue || hasRatioCue ||
            wantsUpPhrase || wantsDownPhrase || REGEX_STANDALONE_VOL_NUM.containsMatchIn(core)
        if (!hasVolumeCue) return null

        val wantsUpWord = wantsUpPhrase || core.contains("tăng") || core.contains("thêm") || core.contains("to ") || core.contains("lớn ")
        val wantsDownWord = wantsDownPhrase || core.contains("giảm") || core.contains("hạ") || core.contains("bớt") || core.contains("nhỏ") || core.contains("bé")

        // 1. Tỉ lệ tự nhiên ("giảm một nửa", "để một nửa", "tăng gấp đôi")
        if (core.contains("phân nửa") || core.contains("1 nửa") || core.contains("một nửa") ||
            (hasAudioNoun && core.contains("nửa"))
        ) {
            return if (core.contains("giảm") || core.contains("bớt") || core.contains("hạ") ||
                core.contains("nhỏ") || core.contains("xuống") || core.contains("chia")
            ) {
                VoiceCommand.AdjustVolume(isIncrease = false, deltaPercent = 50, scaleFactor = 0.5f)
            } else {
                VoiceCommand.SetVolumePercent(50, directionHint = 0)
            }
        }
        if (core.contains("gấp đôi") || core.contains("gấp 2") || (hasAudioNoun && core.contains("2 lần"))) {
            return VoiceCommand.AdjustVolume(isIncrease = true, deltaPercent = 100, scaleFactor = 2.0f)
        }

        // 2. Xóa các cụm số phi âm lượng & định lượng mềm ("1 chút", "1 tí") trước khi bóc tách số 0..100
        val hasGentle = REGEX_GENTLE_QUANTIFIER.containsMatchIn(core) ||
            core.contains("chút") || core.contains("xíu") || core.contains("tí") ||
            core.contains("tẹo") || core.contains("nhẹ") || core.contains("ít thôi")
        val hasStrong = core.contains("nhiều") || core.contains("mạnh") || core.contains("thật to") ||
            core.contains("rất to") || core.contains("rất lớn") || core.contains("hẳn") ||
            core.contains("sâu") || core.contains("quá trời") || core.contains("điếc")

        val sanitizedForNum = REGEX_GENTLE_QUANTIFIER.replace(
            REGEX_NON_VOL_NUMBERS.replace(core, " "),
            " "
        )
        val numMatch = REGEX_VOL_NUMBER.find(sanitizedForNum)
        if (numMatch != null) {
            val rawNum = numMatch.groupValues[1].toIntOrNull()
            val unit = numMatch.groupValues[2].trim()
            if (rawNum != null && rawNum in 0..100) {
                val isStepUnit = unit == "nấc" || unit == "bậc"
                val hasTargetPrep = core.contains("lên") || core.contains("xuống") || core.contains("về") ||
                    core.contains("tới") || core.contains("đến") || core.contains("mức") || core.contains("còn") ||
                    core.contains("là") || core.contains("thành") || core.contains("tầm") || core.contains("cỡ") ||
                    core.contains("khoảng") || core.contains("chừng") || core.contains("đặt") || core.contains("để") ||
                    core.contains("chỉnh") || core.contains("vặn") || core.contains("mở")
                val isBareAdjustDelta = !hasTargetPrep && rawNum in 1..50 &&
                    (core.startsWith("tăng") || core.startsWith("giảm") || core.startsWith("hạ"))
                val isExplicitDelta = core.contains("thêm") || core.contains("bớt") ||
                    REGEX_DELTA_DI_NUM.containsMatchIn(core) ||
                    isStepUnit || unit == "đơn vị" || unit == "độ" || unit == "nữa" || isBareAdjustDelta
                val directionHint = when {
                    wantsDownWord && !wantsUpWord -> -1
                    wantsUpWord && !wantsDownWord -> 1
                    core.contains("giảm") || core.contains("nhỏ") || core.contains("hạ") || core.contains("xuống") -> -1
                    core.contains("tăng") || core.contains("to") || core.contains("lớn") || core.contains("lên") -> 1
                    else -> 0
                }
                if (isExplicitDelta && rawNum > 0) {
                    val deltaPct = if (isStepUnit) (rawNum * 5).coerceIn(5, 100) else rawNum.coerceIn(1, 100)
                    val inc = if (directionHint < 0) false else true
                    return VoiceCommand.AdjustVolume(isIncrease = inc, deltaPercent = deltaPct)
                }
                val hasExplicitLevelWord = core.contains("mức") || core.contains("tầm") || core.contains("cỡ") ||
                    core.contains("khoảng") || core.contains("chừng") || core.contains("về") ||
                    core.contains("đến") || core.contains("tới") || core.contains("còn") ||
                    core.contains("đặt") || core.contains("để")
                val effectiveHint = if (hasExplicitLevelWord) 0 else directionHint
                // Đặt mức tuyệt đối 0..100 (nếu nói mơ hồ "tăng lên 15" không có từ "mức/về/tầm" thì giữ directionHint để runtime suy luận thông minh!)
                return VoiceCommand.SetVolumePercent(percent = rawNum, directionHint = effectiveHint)
            }
        }

        // 3. Mức định tính tự nhiên không cần nói số
        if (hasMaxCue) return VoiceCommand.SetVolumePercent(100, directionHint = 1)
        if (hasMediumCue) return VoiceCommand.SetVolumePercent(45, directionHint = 0)
        if (hasWhisperCue) return VoiceCommand.SetVolumePercent(12, directionHint = -1)

        // 4. Đảo cực phàn nàn tự nhiên + mức độ điều chỉnh (nhẹ ±8%, chuẩn ±15%, mạnh ±25%)
        val stepPct = when {
            hasStrong -> 25
            hasGentle -> 8
            else -> 15
        }
        if (hasQuietComplaint) return VoiceCommand.AdjustVolume(isIncrease = true, deltaPercent = stepPct)
        if (hasLoudComplaint) return VoiceCommand.AdjustVolume(isIncrease = false, deltaPercent = stepPct)
        if (wantsUpWord && !wantsDownWord) return VoiceCommand.AdjustVolume(isIncrease = true, deltaPercent = stepPct)
        if (wantsDownWord) return VoiceCommand.AdjustVolume(isIncrease = false, deltaPercent = stepPct)
        return null
    }
    // [/VERIFIED-GOLDEN]

    private fun removeAccents(text: String): String {
        val nfd = Normalizer.normalize(text, Normalizer.Form.NFD)
        return PATTERN_DIACRITICS.matcher(nfd)
            .replaceAll("")
            .replace('đ', 'd').replace('Đ', 'D')
            .lowercase()
    }
}
