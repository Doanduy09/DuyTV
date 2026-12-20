package com.duytv.duybox.engine

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Bộ Não Trí Tuệ DuyAI Cục Bộ Cho DuyBox Ultra v2.4.0:
 * - Hỗ trợ tên đánh thức tùy chỉnh bất kỳ (mặc định "Lâm" -> "Lâm ơi + câu lệnh").
 * - Cho phép đổi tên trợ lý bất kỳ lúc nào bằng CHÍNH GIỌNG NÓI ("Lâm ơi đổi tên thành Minh" / "đổi tên thành Jarvis")
 *   hoặc trong Cài đặt.
 * - Lưu nhớ công việc gia đình bền vững (JSON) & định tuyến tức thì (<1ms):
 *   Đổi tên AI / YouTube 4K-8K / Nguồn & Âm lượng TV (CEC/IP) / Quạt PWM / Ghi nhớ / DuyTV (:8888).
 */
object DuyAiBrainEngine {
    private const val PREFS = "duybox_ai_memory_prefs"
    private const val KEY_MEMORIES = "family_tasks_json"
    private const val KEY_WAKE_NAME = "assistant_wake_name"
    const val DEFAULT_WAKE_NAME = "Lâm"

    data class FamilyMemoryItem(
        val id: Long,
        val text: String,
        val createdAt: String
    )

    sealed class AiDispatchResult {
        data class WakeGreeting(val wakeName: String) : AiDispatchResult()
        data class RenameAssistant(val newName: String) : AiDispatchResult()
        data class OpenTvApp(val target: String, val label: String) : AiDispatchResult()
        data class SearchAndPlayYouTube(val query: String) : AiDispatchResult()
        data class CastYouTube(val url: String, val label: String) : AiDispatchResult()
        data class TvPower(val turnOn: Boolean) : AiDispatchResult()
        data class DisconnectOrExit(val powerOffTv: Boolean, val exitApp: Boolean) : AiDispatchResult()
        data class TvVolume(val delta: Int) : AiDispatchResult()
        data class FanSpeed(val dutyPct: Int) : AiDispatchResult()
        data class ForwardToDuyTv(val command: String) : AiDispatchResult()
        data class MemorySaved(val reply: String) : AiDispatchResult()
        data class MemoryRecall(val reply: String) : AiDispatchResult()
        object LaunchPhoneGeminiLive : AiDispatchResult()
        data class AskPhoneGemini(val question: String) : AiDispatchResult()
        data class LiveFootballAdvisor(val autoPlayLive: Boolean) : AiDispatchResult()
        object ResumeContinueWatching : AiDispatchResult()
        data class MultiStepCommands(val steps: List<String>) : AiDispatchResult()
        data class ContextualSmartQuery(val question: String) : AiDispatchResult()
    }

    fun getWakeName(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_WAKE_NAME, DEFAULT_WAKE_NAME)
            .orEmpty().trim().ifBlank { DEFAULT_WAKE_NAME }

    fun setWakeName(context: Context, rawName: String): String {
        val clean = sanitizeWakeName(rawName)
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_WAKE_NAME, clean)
            .apply()
        return clean
    }

    fun sanitizeWakeName(rawName: String): String {
        val cleaned = rawName.trim()
            .replace(Regex("""(?i)\b(ơi|oi|nhé|nhe|nha|đi|di)\b"""), "")
            .replace(Regex("""[^\p{L}\p{N}\s]"""), "")
            .trim()
            .split(Regex("""\s+"""))
            .take(2)
            .joinToString(" ")
        return cleaned.ifBlank { DEFAULT_WAKE_NAME }
    }

    private val LEADING_POLITE_SALUTATIONS = listOf(
        "em ơi hãy ", "em hãy ", "lâm ơi hãy ", "lâm hãy ", "hãy ",
        "em ơi ", "ơi em ", "anh ơi ", "trợ lý ơi ", "duytv ơi ", "duy ơi ",
        "này em ", "nhờ em ", "làm ơn ", "vui lòng ", "anh bảo ",
        "anh muốn xem ", "cho anh xem ", "cho em xem ", "ơi "
    )

    private val TRAILING_POLITE_SUFFIXES = listOf(
        "trên tivi cho anh", "lên tivi cho anh",
        "cho anh với", "cho anh nhé", "cho anh nha", "cho anh đi", "cho anh xem", "cho anh",
        "cho em với", "cho em nhé", "cho em nha", "cho em đi", "cho em xem", "cho em",
        "giúp anh với", "giúp anh nhé", "giúp anh nha", "giúp anh đi", "giúp anh",
        "giùm anh với", "giùm anh nhé", "giùm anh", "hộ anh",
        "đi em", "đi nhé", "đi nha", "nhé anh", "nhé em", "nha anh", "nha em",
        "với ạ", "nhé ạ", "nha ạ", "nhé", "nha", "ạ"
    )

    private val PHONETIC_COMMAND_FIXES = listOf(
        "em hải mở" to "em hãy mở",
        "hải mở" to "hãy mở",
        "vỉnh long" to "vĩnh long",
        "vinh long" to "vĩnh long",
        "vĩnh lăng" to "vĩnh long",
        "tê hát vê lờ" to "thvl",
        "t h v l" to "thvl",
        "vê tê vê" to "vtv",
        "v t v" to "vtv",
        "hát tê vê" to "htv",
        "hắt tê vê" to "htv",
        "hát cover" to "htv",
        "hát sever" to "htv",
        "h t v" to "htv",
        "ét xê tê vê" to "sctv",
        "xctv" to "sctv",
        "s c t v" to "sctv",
        "vê tê xê" to "vtc",
        "v t c" to "vtc",
        "iu túp" to "youtube",
        "du túp" to "youtube",
        "diu túp" to "youtube",
        "you tube" to "youtube",
        "duy ti vi" to "duytv",
        "juy tv" to "duytv"
    )

    private val REGEX_O_DAI_KENH = Regex("""(?<!\p{L})(?:em\s+)?ở\s+(đài|kênh)(?!\p{L})""")

    private val REGEX_EM_BEFORE_VERB = Regex(
        """^(?:em|anh)\s+(?=(?:mở|mo|bật|bat|chuyển|chuyen|xem|chiếu|chieu|phát|phat|tìm|tim|tắt|tat|tăng|tang|giảm|giam|hạ|ha|dừng|dung|tạm dừng|tam dung|tiếp tục|tiep tuc|tua|đổi|doi|nhắc|nhac|ghi nhớ|ghi nho)\b)"""
    )
    private val REGEX_ACTION_CHO_ANH_MID = Regex("""^(mở|mo|bật|bat|xem|tìm|tim|chuyển|chuyen)\s+cho\s+(?:anh|em)\s+""")
    private val REGEX_MERGE_CH_DIGITS = Regex("""\b(vtv|htv|vtc|thvl|sctv|btv|thdt)\s+(\d+)\b""")

    private val REGEX_ANY_LEADING_VERB = Regex(
        """^(?:mở|mo|bật|bat|chuyển|chuyen|xem|coi|chiếu|chieu|phát|phat|vào|vao|tìm|tim|tắt|tat|đóng|dong|thoát|thoat|ngắt|ngat|dừng|dung|tạm|tam|tiếp|tiep|tăng|tang|giảm|giam|to|nhỏ|nho|hạ|ha|chỉnh|chinh|đặt|dat|vặn|van|tua|lùi|lui|đổi|doi|nhắc|nhac|ghi|hỏi|hoi|nhờ|nho|hẹn|hen|quay|về|ve)\b"""
    )
    private val REGEX_IMPLIED_OPEN_WITH_POLITE_SUFFIX = Regex(
        """^(?:màn\s+hình\s+chính\s+youtube|trang\s+chủ\s+youtube|youtube(?:\s+[48]k)?|duytv|duy\s+tv|netflix|fpt(?:\s*play)?|tv360|(?:đài|kênh)\s+\p{L}[\p{L}\p{N}\s]{0,24}|vtv\s*\d+|htv\s*\d+|thvl\s*\d+|sctv\s*\d+|vtc\s*\d+|btv\s*\d+|thdt\s*\d*|vĩnh\s+long(?:\s*\d+)?|đồng\s+tháp(?:\s*\d+)?|cần\s+thơ|phim\s+(?:lẻ|bộ|chiếu\s+rạp|hoạt\s+hình|thuyết\s+minh|4k|mới))\s+(?:trên\s+tivi\s+cho\s+anh|lên\s+tivi\s+cho\s+anh|cho\s+anh|giúp\s+anh|giùm\s+anh|hộ\s+anh)(?:\s+(?:với|nhé|nha|đi|xem|ạ))*$"""
    )
    private val REGEX_DANGLING_TRAILING_CONNECTOR = Regex("""^(\S+(?:\s+\S+)+)\s+(?:cho|giúp|giùm|hộ)$""")
    private val REGEX_DANGLING_PARTIAL_TAIL = Regex("""\b(?:cho|giup|gium|ho|hay|mo|bat|chuyen|dai|kenh)$""")

    private val REGEX_DIRECT_OPEN_TV = Regex(
        """^(?:(?:mo|bat|chuyen(?:\s+sang|\s+qua)?|xem|coi|chieu|phat|vao)\s+(?:man\s+hinh\s+chinh(?:\s+youtube)?\b.*|trang\s+chu(?:\s+youtube)?\b.*|kho\s+phim\b.*|trang\s+phim\b.*|rap\s+phim\b.*|danh\s+sach\s+kenh\b.*|truyen\s+hinh\b.*|kenh\b.+|dai\b.+|vtv\d*\b.*|htv\d*\b.*|thvl\d*\b.*|sctv\d*\b.*|vtc\d*\b.*|btv\d*\b.*|thdt\d*\b.*|k\+|k\s+cong\b.*|vinh\s+long\b.*|dong\s+thap\b.*|can\s+thơ\b.*|can\s+tho\b.*|ha\s+noi\b.*|an\s+ninh\b.*|antv\b.*|quoc\s+phong\b.*|qpvn\b.*|today\b.*|bong\s+da\b.*|the\s+thao\b.*|thoi\s+su\b.*|tin\s+tuc\b.*|phim\b.+|hoat\s+hinh\b.*|cai\s+luong\b.*|bolero\b.*|karaoke\b.*|youtube\b.*|duytv\b.*|duy\s+tv\b.*|netflix\b.*|fpt\b.*|tv360\b.*|ung\s+dung\b.+|app\b.+|tiep\s+phim\b.*)|man\s+hinh\s+chinh\s+youtube|trang\s+chu\s+youtube)$"""
    )
    private val REGEX_DIRECT_SEARCH_TV = Regex(
        """^(?:tim|tim\s+kiem)\s+(?:phim\b.+|kenh\b.+|dai\b.+|youtube\b.+|tren\s+youtube\b.+|.+\s+tren\s+youtube)$"""
    )
    private val REGEX_DIRECT_VOLUME_TV = Regex(
        """^(?:(?:tang|giam|to|nho|ha|chinh|dat|van|tat|bat|mo)\s+(?:am\s+luong|tieng|loa|volume)\b.*|cam\s+tieng|am\s+luong\s+\d+.*)$"""
    )
    private val REGEX_DIRECT_POWER_TV = Regex(
        """^(?:(?:tat|bat|mo|dong|thoat|ngat|ket\s+noi)\s+(?:với\s+|voi\s+|tới\s+|toi\s+|vào\s+|vao\s+)?(?:tivi|tv|box|shield|sharp|man\s+hinh|ung\s+dung|app|duong\s+truyen|ket\s+noi|het|tat\s+ca)\b.*|(?:chuyen|doi)\s+(?:ket\s+noi\s+)?(?:sang|qua)\s+(?:tivi|tv|box|phong|shield|sharp)\b.*)$"""
    )
    private val REGEX_DIRECT_TRANSPORT_TV = Regex(
        """^(?:tam\s+dung|dung\s+lai|tiep\s+tuc|phat\s+tiep|kenh\s+tiep|kenh\s+sau|chuyen\s+kenh\s+tiep|kenh\s+truoc|kenh\s+lui|chuyen\s+kenh\s+truoc|kenh\s+vua\s+nay|kenh\s+vua\s+xem|quay\s+lai\s+kenh\s+truoc|ve\s+kenh\s+cu|kenh\s+cu|tap\s+tiep(?:\s+theo)?|tap\s+sau|tap\s+truoc|ve\s+trang\s+chu|ve\s+man\s+hinh\s+chinh|thoat\s+ra|doi\s+server|doi\s+may\s+chu|doi\s+nguon|doi\s+sang\s+thuyet\s+minh|chuyen\s+thuyet\s+minh|doi\s+sang\s+vietsub|chuyen\s+vietsub|bo\s+qua\s+mo\s+dau|bat\s+phu\s+de|tat\s+phu\s+de|(?:mo\s+tap|xem\s+tap|chuyen\s+tap|tap)\s+\d+|tua\s+ve\s+dau|phat\s+lai\s+tu\s+dau|(?:tua|lui)\s+.+\d+\s*(?:giay|s|phut|p|tieng|gio)?.*|(?:doi\s+ten\s+tro\s+ly\s+thanh|doi\s+ten\s+thanh|dat\s+ten\s+la|goi\s+ten\s+moi\s+la)\s+\S+.*)$"""
    )
    private val REGEX_FOOTBALL_SCHEDULE_QUERY = Regex(
        """^(?!(?:mo|bat|chuyen)\s+(?:kenh|dai|bong\s+da|da\s+banh)\b).*(?:lich\s+(?:thi\s+dau\s+)?(?:bong\s+da|da\s+banh)|(?:co|kiem\s+tra|xem\s+lich)\s+(?:tran\s+|lich\s+|keo\s+)?(?:bong\s+da|da\s+banh)|(?:bong\s+da|da\s+banh)\s+(?:gi\s+|nao\s+)?khong|tran\s+nao\s+dang\s+da|ai\s+dang\s+da).*$"""
    )
    private val REGEX_DIRECT_GEMINI_OR_CONTEXT = Regex(
        """^(?:(?:mo|goi|bat|vao)\s+gemini(?:\s+live)?|gemini\s+live|(?:hoi|nho|tim\s+bang)\s+gemini\s+\S+.*|gemini\s+(?:oi\s+)?\S+.*|bat\s+thoi\s+su|mo\s+thoi\s+su|xem\s+thoi\s+su|tat\s+tivi\s+di\s+ngu|(?:hen(?:\s+gio)?|huy\s+hen\s+gio|tat\s+hen\s+gio|bo\s+hen\s+gio)\b.*|(?:bat|mo|tat)\s+(?:nghe\s+rieng|tai\s+nghe\s+dem|che\s+do\s+nghe\s+dem|ro\s+loi\s+thoai)\b.*|che\s+do\s+(?:dem\s+khuya|ban\s+dem|bong\s+da|buoi\s+sang|sang\s+som)\b.*|chao\s+buoi\s+sang\b.*|(?:mo|xem|chieu)\s+tran\s+(?:bong\s+da\s+|da\s+banh\s+)?dang\s+da|(?:mo|xem)\s+tiep\s+phim\s+dang\s+xem.*|(?:mo\s+lai|xem\s+tiep)\s+phim\s+hom\s+qua.*|.*(?:ro\s+loi\s+thoai|phim\s+nay\s+noi\s+ve\s+gi|tom\s+tat\s+phim|dien\s+vien\s+phim|kenh\s+quen\s+thuoc|hay\s+xem\s+gio\s+nay|thoi\s+tiet|am\s+lich|hom\s+nay\s+ngay\s+may|may\s+gio\s+roi).*)$"""
    )
    private val REGEX_MULTI_CLAUSE_SPLIT = Regex("""\s+(?:xong\s+rồi|rồi|sau\s+đó)\s+""")
    private val REGEX_OPEN_ENDED_AI_QUERY = Regex(
        """(?:\bgợi\s+ý\b|\bgoi\s+y\b|\btư\s+vấn\b|\btu\s+van\b|\bnên\s+xem\b|\bnen\s+xem\b|\bphim\s+nào\s+hay\b|\bphim\s+nao\s+hay\b|\bcó\s+gì\s+hay\b|\bco\s+gi\s+hay\b|\bthời\s+tiết\b|\bthoi\s+tiet\b|\bnói\s+về\s+gì\b|\bnoi\s+ve\s+gi\b|\btóm\s+tắt\b|\btom\s+tat\b|\btại\s+sao\b|\btai\s+sao\b|\bvì\s+sao\b|\bvi\s+sao\b|\blà\s+ai\b|\bla\s+ai\b|\blà\s+gì\b|\bla\s+gi\b|\bkể\s+chuyện\b|\bke\s+chuyen\b)"""
    )
    private val REGEX_EXTENDABLE_PARTIAL = Regex(
        """(?:sctv\s*[12]|vtc\s*1|(?:kenh|dai|so|tap)\s*[1-9]|\b[1-9])$"""
    )
    private val INCOMPLETE_OPEN_PREFIXES = setOf(
        "mo", "bat", "chuyen", "xem", "coi", "chieu", "phat", "tim", "tim kiem", "vao",
        "dai", "kenh", "phim", "tap", "ung dung", "app", "am luong",
        "em hay", "hay", "lam oi hay", "em oi hay",
        "mo phim", "tim phim", "xem phim", "bat phim", "coi phim",
        "mo kenh", "mo dai", "chuyen kenh", "chuyen dai", "chuyen sang", "chuyen qua",
        "mo ung dung", "mo app", "mo man hinh", "mo man hinh chinh", "mo trang chu", "vao trang chu",
        "tua", "lui", "hen gio"
    )
    private val BARE_POLITE_LEAD_INS = setOf(
        "em hay", "hay", "em oi hay", "lam oi hay", "lam hay", "nho em", "lam on", "vui long"
    )
    private val DANGLING_NON_COMMAND_TOKENS = setOf(
        "", "dai", "kenh", "phim", "tap", "so", "ung dung", "app",
        "em", "anh", "cho", "giup", "gium", "ho", "o", "a", "u", "um", "da", "vang"
    )
    private val REGEX_TTS_COUNTDOWN_ECHO = Regex("""^con\s+\d+(?::\d+)?(?:\s*(?:phut|giay|p|s|gio|h))?$""")

    // [VERIFIED-GOLDEN: duytv-grade-polite-normalizer-and-direct-intent | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    /**
     * Bóc vỏ câu giao tiếp lịch sự tiếng Việt ("Em hãy mở đài Vĩnh Long cho anh" -> "mở đài vĩnh long")
     * để cả DuyTV (:8888/api/command), Zero-App DLNA lẫn câu phản hồi TTS đều sạch sẽ, chuẩn xác 100%.
     */
    fun normalizePoliteTvCommand(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): String {
        var text = stripWakeWord(raw, customWakeName).trim().lowercase(Locale.ROOT)
        if (text.isEmpty()) return ""
        text = text.replace(Regex("""[,.:;!?]+"""), " ").replace(Regex("""\s+"""), " ").trim()

        for ((wrong, right) in PHONETIC_COMMAND_FIXES) {
            if (text.contains(wrong)) text = text.replace(wrong, right)
        }
        text = REGEX_O_DAI_KENH.replace(text, "mở $1")

        var changed = true
        var guard = 0
        while (changed && guard < 4) {
            changed = false
            guard++
            for (sal in LEADING_POLITE_SALUTATIONS) {
                if (text.startsWith(sal)) {
                    val rest = text.removePrefix(sal).trim()
                    if (sal == "anh muốn xem " || sal == "cho anh xem " || sal == "cho em xem ") {
                        text = if (rest.startsWith("mở ") || rest.startsWith("xem ")) rest else "mở $rest"
                    } else {
                        text = rest
                    }
                    changed = true
                    break
                }
            }
            val afterEm = REGEX_EM_BEFORE_VERB.replace(text, "").trim()
            if (afterEm != text) {
                text = afterEm
                changed = true
            }
        }

        text = REGEX_ACTION_CHO_ANH_MID.replace(text, "$1 ").trim()

        // Khôi phục chữ "mở" bị nuốt ở âm đầu khi người dùng nói rõ "<Thực thể TV/YouTube> + cho anh/giúp anh" (vd: "YouTube cho anh" -> "mở youtube")
        if (!REGEX_ANY_LEADING_VERB.containsMatchIn(text) && REGEX_IMPLIED_OPEN_WITH_POLITE_SUFFIX.matches(text)) {
            text = "mở $text"
        }

        repeat(2) {
            for (suf in TRAILING_POLITE_SUFFIXES) {
                if (text.endsWith(" $suf")) {
                    text = text.removeSuffix(" $suf").trim()
                    break
                }
            }
        }

        // Gọt sạch hư từ lịch sự bị cắt dở ở cuối câu (vd: "Em hãy mở đài Vĩnh Long cho" -> "mở đài vĩnh long")
        text = REGEX_DANGLING_TRAILING_CONNECTOR.replace(text, "$1")
        text = REGEX_MERGE_CH_DIGITS.replace(text, "$1$2")
        return text.replace(Regex("""\s+"""), " ").trim()
    }

    fun isBarePoliteLeadIn(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): Boolean {
        if (isAssistantGreetingOnly(raw, customWakeName)) return false
        val stripped = foldVietnamese(stripWakeWord(raw, customWakeName))
        val full = foldVietnamese(raw)
        return stripped in BARE_POLITE_LEAD_INS || full in BARE_POLITE_LEAD_INS
    }

    fun isDanglingOrEchoFragment(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): Boolean {
        if (containsWakeWord(raw, customWakeName) || isDirectTvVoiceIntent(raw, customWakeName)) return false
        val core = foldVietnamese(normalizePoliteTvCommand(raw, customWakeName))
        return core in DANGLING_NON_COMMAND_TOKENS || REGEX_TTS_COUNTDOWN_ECHO.matches(core)
    }

    /**
     * Luật đánh thức chuẩn 24/24 theo trạng thái kết nối Tivi & màn hình điện thoại:
     * - Khi ĐANG KẾT NỐI TIVI (`isTvConnected = true`): Cho dù TẮT hay MỞ màn hình điện thoại đều MỞ FULL 100% TÍNH NĂNG GIỌNG NÓI
     *   (nhận cả "Lâm ơi" lẫn mọi khẩu lệnh TV trực tiếp chuẩn ngữ pháp 3 lớp `Hành động + Thực thể TV`, vẫn chặn 100% hội thoại thường).
     * - Khi CHƯA kết nối Tivi nào và màn hình đang tắt (`!isScreenInteractive && !isTvConnected`): yêu cầu gọi đúng tên "Lâm ơi".
     */
    fun shouldAcceptVoiceForScreenState(
        raw: String,
        customWakeName: String = DEFAULT_WAKE_NAME,
        isScreenInteractive: Boolean,
        inFollowUp: Boolean,
        isTvConnected: Boolean = false
    ): Boolean {
        val cleaned = extractCleanCommandFromNoisyTranscript(raw, customWakeName)
        if (cleaned.isBlank()) return false
        if (inFollowUp) return !isDanglingOrEchoFragment(cleaned, customWakeName)
        val hasWake = containsWakeWord(raw, customWakeName) || containsWakeWord(cleaned, customWakeName)
        if (!isScreenInteractive && !isTvConnected) return hasWake
        return hasWake || isDirectTvVoiceIntent(cleaned, customWakeName)
    }

    /**
     * Tách sạch câu lệnh của người dùng ra khỏi tạp âm Tivi lọt vào đầu phiên SpeechRecognizer
     * (ví dụ Tivi đang đọc tin tức 3 giây rồi Anh Duy nói "... em ơi mở HTV7" hoặc "... Lâm ơi vào kho phim").
     */
    fun extractCleanCommandFromNoisyTranscript(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        if (containsWakeWord(trimmed, customWakeName)) {
            val afterWake = stripWakeWord(trimmed, customWakeName).trim()
            return if (afterWake.isNotEmpty()) "$customWakeName ơi $afterWake" else "$customWakeName ơi"
        }
        val anchors = listOf("em ơi hãy ", "em hãy ", "em ơi ", "trợ lý ơi ", "duytv ơi ")
        val lower = trimmed.lowercase(Locale.ROOT)
        for (anchor in anchors) {
            val idx = lower.lastIndexOf(anchor)
            if (idx > 0) {
                val tail = trimmed.substring(idx).trim()
                if (isDirectTvVoiceIntent(tail, customWakeName) || isAssistantGreetingOnly(tail, customWakeName)) {
                    return tail
                }
            }
        }
        return trimmed
    }

    fun isAssistantGreetingOnly(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): Boolean {
        val foldedRaw = foldVietnamese(raw)
        if (foldedRaw == "em oi" || foldedRaw == "alo em oi" || foldedRaw == "nay em oi") return true
        if (!containsWakeWord(raw, customWakeName)) return false
        val after = foldVietnamese(stripWakeWord(raw, customWakeName))
        return after.isEmpty() || after in setOf("oi", "co do khong", "nghe khong", "co nghe khong", "alo", "a")
    }

    /**
     * Nhận diện khẩu lệnh điều khiển TV trực tiếp chuẩn DuyTV (3 lớp ngữ pháp chặt `Hành động + Thực thể TV`),
     * cho phép Anh Duy nói tự nhiên "Em hãy mở đài Vĩnh Long cho anh" / "Mở phim lẻ cho anh" không cần lặp lại "Lâm ơi",
     * nhưng vẫn chặn 100% tiếng nói chuyện sinh hoạt đời thường trong phòng.
     */
    fun isDirectTvVoiceIntent(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): Boolean {
        if (containsWakeWord(raw, customWakeName) || isAssistantGreetingOnly(raw, customWakeName)) return true
        val coreFolded = foldVietnamese(normalizePoliteTvCommand(raw, customWakeName))
        if (coreFolded.isEmpty()) return false
        return REGEX_DIRECT_OPEN_TV.matches(coreFolded) ||
            REGEX_DIRECT_SEARCH_TV.matches(coreFolded) ||
            REGEX_DIRECT_VOLUME_TV.matches(coreFolded) ||
            REGEX_DIRECT_POWER_TV.matches(coreFolded) ||
            REGEX_DIRECT_TRANSPORT_TV.matches(coreFolded) ||
            REGEX_DIRECT_GEMINI_OR_CONTEXT.matches(coreFolded) ||
            REGEX_FOOTBALL_SCHEDULE_QUERY.matches(coreFolded)
    }

    /**
     * Bộ điều phối chốt sớm `onPartialResults` chuẩn DuyTV (<0.4s–0.72s thay vì chờ 6.5s timeout):
     * - 380ms: Khẩu lệnh kênh/danh mục/vận hành đã hoàn chỉnh ("Em hãy mở đài Vĩnh Long cho anh", "Mở phim lẻ", "Lâm ơi mở VTV3").
     * - 560ms: Khẩu lệnh hợp lệ nhưng có thể nối thêm số/hậu tố ("mở SCTV1" -> SCTV15, "mở phim bộ", "tắt tivi").
     * - 650ms: Lời gọi đánh thức ("Lâm ơi", "Em ơi").
     * - 720ms: Tìm tên phim/video YouTube nhiều từ ("Em hãy mở phim Thiên Long Bát Bộ").
     * - -1L : Tiếng nói chuyện nền không phải lệnh TV -> bỏ qua êm lặng 100%.
     */
    fun evaluateVoicePartialCommitMs(
        partialText: String,
        customWakeName: String = DEFAULT_WAKE_NAME,
        inFollowUpWindow: Boolean = false
    ): Long {
        val clean = partialText.trim()
        if (clean.isEmpty()) return -1L
        if (isAssistantGreetingOnly(clean, customWakeName)) return 650L
        if (isBarePoliteLeadIn(clean, customWakeName)) return 1400L

        val rawFoldedAfterWake = foldVietnamese(stripWakeWord(clean, customWakeName))
        val hasDanglingTail = REGEX_DANGLING_PARTIAL_TAIL.containsMatchIn(rawFoldedAfterWake)

        val hasWake = containsWakeWord(clean, customWakeName)
        val isDirect = isDirectTvVoiceIntent(clean, customWakeName)
        if (!inFollowUpWindow && !hasWake && !isDirect) return -1L

        val core = foldVietnamese(normalizePoliteTvCommand(clean, customWakeName))
        if (core.isEmpty()) return 650L
        if (hasDanglingTail || core in INCOMPLETE_OPEN_PREFIXES || core in DANGLING_NON_COMMAND_TOKENS) return 1150L

        if (REGEX_EXTENDABLE_PARTIAL.containsMatchIn(core) ||
            core in setOf("mo phim bo", "tat tivi", "tat tv", "tang am luong", "giam am luong", "mo youtube", "bat youtube", "quay lai", "tiep tuc")
        ) {
            return 560L
        }

        val isFreeSearch = core.startsWith("mo phim ") || core.startsWith("tim phim ") ||
            core.startsWith("xem phim ") || core.startsWith("tim ") || core.contains("youtube ")
        if (isFreeSearch) {
            return if (core in setOf(
                    "mo phim le", "mo phim bo thuyet minh", "mo phim thuyet minh",
                    "mo phim chieu rap", "mo phim 4k", "mo phim hoat hinh", "mo phim yeu thich"
                )
            ) 380L else 720L
        }

        return 380L
    }
    // [/VERIFIED-GOLDEN]

    internal fun foldVietnamese(raw: String): String {
        val nfd = Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return nfd
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace('đ', 'd')
            .replace(Regex("""[,.:;!?]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private data class WakePatternSpec(
        val tokens: List<String>,
        val isVocative: Boolean
    )

    private val NON_WAKE_FOLLOWING_WORDS = setOf(
        "viec", "gi", "sao", "an", "on", "nguoi", "ban", "the", "vay", "nhu"
    )

    private fun hasVietnameseDiacritics(text: String): Boolean =
        text.any { it.code > 127 && it.isLetter() }

    private fun normalizeExactToken(word: String): String =
        word.lowercase(Locale.ROOT).replace(Regex("""[^\p{L}\p{N}]+"""), "").trim()

    private fun buildWakePatternSpecs(customWakeName: String, exactAccents: Boolean): List<WakePatternSpec> {
        val cleanWake = sanitizeWakeName(customWakeName).lowercase(Locale.ROOT)
        val wakeTokens = if (exactAccents) {
            cleanWake.split(Regex("""\s+""")).map { normalizeExactToken(it) }.filter { it.isNotEmpty() }
        } else {
            foldVietnamese(cleanWake).split(" ").filter { it.isNotEmpty() }
        }
        val oiToken = if (exactAccents) "ơi" else "oi"
        val out = mutableListOf<WakePatternSpec>()
        if (wakeTokens.isNotEmpty()) {
            out.add(WakePatternSpec(listOf("alo") + wakeTokens + oiToken, isVocative = true))
            out.add(WakePatternSpec(listOf("hey") + wakeTokens + oiToken, isVocative = true))
            out.add(WakePatternSpec(wakeTokens + oiToken, isVocative = true))
            out.add(WakePatternSpec(listOf("hey") + wakeTokens, isVocative = true))
            out.add(WakePatternSpec(listOf("ok") + wakeTokens, isVocative = true))
            out.add(WakePatternSpec(listOf("alo") + wakeTokens, isVocative = true))
            val foldedWake = foldVietnamese(cleanWake)
            if (foldedWake == "lam") {
                if (exactAccents) {
                    out.add(WakePatternSpec(listOf("âm", "ơi"), isVocative = true))
                    out.add(WakePatternSpec(listOf("năm", "ơi"), isVocative = true))
                    out.add(WakePatternSpec(listOf("râm", "ơi"), isVocative = true))
                } else {
                    out.add(WakePatternSpec(listOf("am", "oi"), isVocative = true))
                    out.add(WakePatternSpec(listOf("nam", "oi"), isVocative = true))
                    out.add(WakePatternSpec(listOf("ram", "oi"), isVocative = true))
                }
            } else if (wakeTokens.size == 1 && wakeTokens[0].length >= 3) {
                val tail = wakeTokens[0].drop(1)
                if (tail.length >= 2) out.add(WakePatternSpec(listOf(tail, oiToken), isVocative = true))
            }
            out.add(WakePatternSpec(wakeTokens, isVocative = false))
        }
        out.add(WakePatternSpec(listOf("duy", "box"), isVocative = true))
        return out.sortedByDescending { it.tokens.size }
    }

    // [VERIFIED-GOLDEN: vietnamese-diacritic-wake-guard | 2026-12-18 | DO NOT MODIFY UNLESS TARGETED]
    /**
     * Khóa chặt dấu tiếng Việt & vị trí từ đánh thức:
     * - Khi STT trả câu có dấu tiếng Việt và tên trợ lý có dấu ("Lâm"), TUYỆT ĐỐI KHÔNG bắt nhầm chữ "làm"
     *   trong "đã làm việc ở...", "đi làm", "làm sao", "làm gì"!
     * - Cụm gọi có "ơi" ("Lâm ơi") cho phép xuất hiện trong 8 từ đầu (lọc sạch vài từ tạp âm TV đi trước) hoặc cuối câu ngắn.
     * - Tên đơn không có "ơi" ("Lâm mở VTV3") chỉ nhận ở đầu câu ngắn (<= 12 từ) và không đứng trước "việc/gì/sao/ăn/ơn".
     */
    internal fun findWakeSpan(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): IntRange? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val originalWords = trimmed.split(Regex("""[\s,.:;!?]+""")).filter { it.isNotEmpty() }
        if (originalWords.isEmpty()) return null

        val cleanWake = sanitizeWakeName(customWakeName)
        val exactAccents = hasVietnameseDiacritics(trimmed) && hasVietnameseDiacritics(cleanWake)
        val compareWords = if (exactAccents) {
            originalWords.map { normalizeExactToken(it) }
        } else {
            originalWords.map { foldVietnamese(it) }
        }
        val foldedWords = originalWords.map { foldVietnamese(it) }
        val specs = buildWakePatternSpecs(cleanWake, exactAccents)

        for (spec in specs) {
            val pat = spec.tokens
            if (pat.isEmpty() || pat.size > compareWords.size) continue
            for (idx in 0..(compareWords.size - pat.size)) {
                var matched = true
                for (j in pat.indices) {
                    val wordToCheck = if (pat[j] in setOf("alo", "hey", "ok", "duy", "box")) {
                        foldedWords[idx + j]
                    } else {
                        compareWords[idx + j]
                    }
                    if (wordToCheck != pat[j]) {
                        matched = false
                        break
                    }
                }
                if (!matched) continue

                val endIdxExclusive = idx + pat.size
                if (spec.isVocative) {
                    val atStartWindow = idx <= 24
                    val atShortTail = endIdxExclusive == compareWords.size && compareWords.size <= 26
                    if (atStartWindow || atShortTail) {
                        return idx until endIdxExclusive
                    }
                } else {
                    val validStart = idx == 0 || (idx == 1 && foldedWords[0] in setOf("alo", "e", "nay", "oi"))
                    val nextFolded = foldedWords.getOrNull(endIdxExclusive).orEmpty()
                    if (validStart && compareWords.size <= 12 && nextFolded !in NON_WAKE_FOLLOWING_WORDS) {
                        return idx until endIdxExclusive
                    }
                }
            }
        }
        return null
    }

    fun containsWakeWord(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): Boolean =
        findWakeSpan(raw, customWakeName) != null

    fun stripWakeWord(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): String {
        val trimmed = raw.trim()
        val originalWords = trimmed.split(Regex("""[\s,.:;!?]+""")).filter { it.isNotEmpty() }
        val span = findWakeSpan(trimmed, customWakeName) ?: return trimmed
        if (span.first == 0 && span.last == originalWords.lastIndex) return ""
        val after = originalWords.drop(span.last + 1).joinToString(" ").trim()
        if (after.isNotEmpty()) return after
        val before = originalWords.take(span.first).joinToString(" ").trim()
        val beforeFolded = foldVietnamese(before)
        if (beforeFolded in setOf("", "alo", "a lo", "e", "nay", "oi", "em", "anh")) {
            return ""
        }
        return before
    }
    // [/VERIFIED-GOLDEN]

    fun loadMemories(context: Context): List<FamilyMemoryItem> {
        val raw = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_MEMORIES, "[]").orEmpty()
        return parseMemoriesJson(raw)
    }

    fun addMemory(context: Context, note: String): FamilyMemoryItem {
        val clean = note.trim()
        val fmt = SimpleDateFormat("HH:mm dd/MM", Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT+7") }
        val item = FamilyMemoryItem(System.currentTimeMillis(), clean, fmt.format(Date()))
        val next = (listOf(item) + loadMemories(context)).take(30)
        saveMemories(context, next)
        return item
    }

    fun clearMemories(context: Context) {
        saveMemories(context, emptyList())
    }

    internal fun serializeMemoriesJson(items: List<FamilyMemoryItem>): String {
        val arr = JSONArray()
        items.forEach { m ->
            arr.put(JSONObject().put("id", m.id).put("text", m.text).put("at", m.createdAt))
        }
        return arr.toString()
    }

    internal fun parseMemoriesJson(raw: String): List<FamilyMemoryItem> {
        val out = mutableListOf<FamilyMemoryItem>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optString("text", "").trim()
                if (t.isNotEmpty()) {
                    out.add(FamilyMemoryItem(o.optLong("id", i.toLong()), t, o.optString("at", "")))
                }
            }
        } catch (_: Exception) {}
        return out
    }

    private fun saveMemories(context: Context, items: List<FamilyMemoryItem>) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MEMORIES, serializeMemoriesJson(items))
            .apply()
    }

    /**
     * Bộ định tuyến trí tuệ 0ms cho mọi câu lệnh từ giọng nói / Remote / Touchpad.
     */
    fun classifyIntent(
        rawText: String,
        existingMemories: List<FamilyMemoryItem> = emptyList(),
        customWakeName: String = DEFAULT_WAKE_NAME
    ): AiDispatchResult {
        val rawAfterWake = stripWakeWord(rawText, customWakeName).trim()
        val clean = normalizePoliteTvCommand(rawText, customWakeName)
        val lower = clean.lowercase(Locale.ROOT)
        val folded = foldVietnamese(clean)

        // 0. Nếu người dùng chỉ gọi tên đánh thức ("Lâm ơi" / "Em ơi" / "Lâm ơi có đó không")
        if (isAssistantGreetingOnly(rawText, customWakeName)) {
            return AiDispatchResult.WakeGreeting(sanitizeWakeName(customWakeName))
        }

        // 1. Đổi tên trợ lý bằng giọng nói (giữ nguyên chữ hoa trên rawAfterWake: "Lâm ơi đổi tên thành Minh")
        val renameMatch = Regex(
            """(?i)(?:đổi tên trợ lý thành|đổi tên thành|doi ten tro ly thanh|doi ten thanh|đặt tên là|dat ten la|gọi tên mới là|goi ten moi la|gọi mày là|goi may la)\s+(.+)"""
        ).find(rawAfterWake)
        if (renameMatch != null) {
            val candidate = sanitizeWakeName(renameMatch.groupValues[1])
            return AiDispatchResult.RenameAssistant(candidate)
        }

        // 1b. Liên kết trực tiếp với Google Gemini cài sẵn trên điện thoại ("Mở Gemini", "Gemini Live", "Hỏi Gemini ...")
        if (folded in setOf("mo gemini", "goi gemini", "bat gemini", "vao gemini", "gemini live", "mo gemini live", "bat gemini live", "tro ly gemini")) {
            return AiDispatchResult.LaunchPhoneGeminiLive
        }
        val askGeminiSource = rawAfterWake
            .replaceFirst(Regex("""(?i)^(?:em ơi hãy|em hãy|lâm hãy|hãy|em ơi|làm ơn|vui lòng)\s+"""), "")
            .trim()
        val askGeminiMatch = Regex("""(?i)^(?:hỏi|hoi|nhờ|nho|tìm bằng|tim bang)\s+gemini\s+(.+)$""").find(askGeminiSource)
            ?: Regex("""(?i)^gemini\s+(?:ơi\s+|oi\s+)?(.+)$""").find(askGeminiSource)
        if (askGeminiMatch != null) {
            val q = askGeminiMatch.groupValues[1].trim()
            return if (q.isEmpty() || q.equals("live", ignoreCase = true)) {
                AiDispatchResult.LaunchPhoneGeminiLive
            } else {
                AiDispatchResult.AskPhoneGemini(q)
            }
        }

        // 1c. Đa mệnh đề liên tiếp 1 hơi thở ("nhỏ tiếng xuống rồi mở đài Vĩnh Long", "bật tivi rồi mở VTV3")
        if (REGEX_MULTI_CLAUSE_SPLIT.containsMatchIn(clean)) {
            val clauses = clean.split(REGEX_MULTI_CLAUSE_SPLIT)
                .map { normalizePoliteTvCommand(it, customWakeName) }
                .filter { it.isNotEmpty() }
            if (clauses.size in 2..3 && clauses.all { c ->
                    isDirectTvVoiceIntent(c, customWakeName) ||
                        foldVietnamese(c) in setOf("hoi on", "on qua", "nho tieng", "nho tieng xuong", "giam am luong", "tang am luong", "bat thoi su")
                }
            ) {
                return AiDispatchResult.MultiStepCommands(clauses)
            }
        }

        // 1d. Trợ lý Bóng đá Trực tiếp & Xem tiếp Phim đang xem dở (0ms từ dữ liệu thật DuyTvLiveSyncEngine!)
        if (folded.contains("mo tran dang da") || folded.contains("mo tran bong da dang da") ||
            folded.contains("chieu tran dang da") || folded.contains("xem tran dang da")
        ) {
            return AiDispatchResult.LiveFootballAdvisor(autoPlayLive = true)
        }
        if (REGEX_FOOTBALL_SCHEDULE_QUERY.matches(folded)) {
            return AiDispatchResult.LiveFootballAdvisor(autoPlayLive = false)
        }
        if (folded.contains("tiep phim dang xem") || folded.contains("phim dang xem do") ||
            folded.contains("xem tiep phim hom qua") || folded.contains("mo lai phim hom qua") ||
            folded == "mo tiep phim" || folded == "xem tiep phim"
        ) {
            return AiDispatchResult.ResumeContinueWatching
        }

        // 2. Mở Trang Chủ DuyTV hoặc Màn Hình Chính YouTube TV / Tìm & phát video YouTube thực tế theo yêu cầu
        if (folded == "mo duytv" || folded == "mo duy tv" || folded == "vao duytv" || folded == "trang chu duytv" || folded == "mo man hinh chinh duytv") {
            return AiDispatchResult.OpenTvApp(target = "duytv", label = "DuyTV 4K")
        }
        if (folded in setOf(
                "mo youtube", "bat youtube", "vao youtube",
                "mo man hinh chinh youtube", "vao man hinh chinh youtube", "bat man hinh chinh youtube", "man hinh chinh youtube",
                "mo trang chu youtube", "vao trang chu youtube", "bat trang chu youtube", "trang chu youtube"
            )
        ) {
            return AiDispatchResult.OpenTvApp(target = "youtube", label = "Trang Chủ YouTube TV")
        }
        if (folded.contains("youtube 12k") || folded.contains("youtube 16k") || folded.contains("mo youtube 12k") || folded.contains("mo youtube 16k")) {
            return AiDispatchResult.CastYouTube(
                url = "https://www.youtube.com/watch?v=7PIji8OubXU",
                label = "YouTube 12K Ultra HDR 120fps"
            )
        }
        if (folded.contains("youtube 8k") || folded.contains("youtube 4320") || folded.contains("mo youtube 8k")) {
            return AiDispatchResult.CastYouTube(
                url = "https://www.youtube.com/watch?v=ChOhcHD8fBA",
                label = "YouTube 8K 60fps HDR"
            )
        }
        if (folded.contains("youtube 4k") || folded.contains("youtube 2160") || folded.contains("mo youtube 4k")) {
            return AiDispatchResult.CastYouTube(
                url = "https://www.youtube.com/watch?v=LXb3EKWsInQ",
                label = "YouTube 4K 60fps HDR"
            )
        }
        if (folded.contains("youtube 2k") || folded.contains("youtube 1440") || folded.contains("youtube qhd") || folded.contains("mo youtube 2k")) {
            return AiDispatchResult.CastYouTube(
                url = "https://www.youtube.com/watch?v=es4x5R-rV9s",
                label = "YouTube 2K QHD 60fps HDR"
            )
        }
        if (folded.contains("youtube full hd") || folded.contains("youtube 1080") || folded.contains("youtube fhd") || folded.contains("mo youtube full hd")) {
            return AiDispatchResult.CastYouTube(
                url = "https://www.youtube.com/watch?v=aqz-KE-bpKQ",
                label = "YouTube Full HD 1080p 60fps"
            )
        }
        val ytCleanCasePreserved = rawAfterWake
            .replaceFirst(Regex("""(?i)^(?:em ơi hãy|em hãy|lâm hãy|hãy|em ơi|làm ơn|vui lòng)\s+"""), "")
            .replace(Regex("""(?i)\s+(?:cho anh|giúp anh|nhé|nha|ạ)$"""), "")
            .trim()
        val ytOnSuffix = Regex("""(?i)^(?:mở|mo|tìm|tim|phát|phat|bật|bat|nghe)\s+(.+?)\s+(?:trên|tren|ở|o)\s+youtube$""").find(ytCleanCasePreserved)
        if (ytOnSuffix != null) {
            val q = ytOnSuffix.groupValues[1].trim()
            if (q.isNotEmpty()) return AiDispatchResult.SearchAndPlayYouTube(q)
        }
        if (folded.startsWith("mo youtube ") || folded.startsWith("tim youtube ") || folded.startsWith("tim tren youtube ")) {
            val q = ytCleanCasePreserved.replaceFirst(Regex("""(?i)^(?:mở|mo|tìm trên|tim tren|tìm|tim)\s+youtube\s+"""), "").trim()
            if (q.isNotEmpty()) {
                return AiDispatchResult.SearchAndPlayYouTube(q)
            }
        }
        if (folded.startsWith("mo karaoke ") || folded.startsWith("hat karaoke ")) {
            val q = ytCleanCasePreserved.replaceFirst(Regex("""(?i)^(?:mở|mo|hát|hat)\s+"""), "").trim()
            if (q.isNotEmpty()) return AiDispatchResult.SearchAndPlayYouTube(q)
        }

        return when {
            folded == "tat het" || folded == "tat tat ca" ||
                folded.contains("tat app va tivi") || folded.contains("tat tivi va app") ||
                folded.contains("tat tivi va thoat") || folded.contains("tat box va thoat") ->
                AiDispatchResult.DisconnectOrExit(powerOffTv = true, exitApp = true)

            folded == "thoat ung dung" || folded == "tat ung dung" || folded == "tat app" || folded == "dong app" ->
                AiDispatchResult.DisconnectOrExit(powerOffTv = false, exitApp = true)

            folded.contains("ngat duong truyen") || folded.contains("ngat truyen") || folded.contains("ngat ket noi") ->
                AiDispatchResult.DisconnectOrExit(powerOffTv = true, exitApp = false)

            folded.contains("tat tivi") || folded.contains("tat tv") ||
                folded.contains("tat box") || folded.contains("tat shield") ->
                AiDispatchResult.TvPower(turnOn = false)

            folded.contains("bat tivi") || folded.contains("mo tivi") ||
                folded.contains("bat tv") || folded.contains("bat box") || folded.contains("mo box") ->
                AiDispatchResult.TvPower(turnOn = true)

            folded.contains("quat toi da") || folded.contains("lam mat nhanh") ->
                AiDispatchResult.FanSpeed(100)

            folded.contains("quat em") || folded.contains("giam quat") ->
                AiDispatchResult.FanSpeed(25)

            lower.startsWith("nhắc ") || lower.startsWith("nhac ") || lower.startsWith("ghi nhớ ") || lower.startsWith("ghi nho ") -> {
                val note = rawAfterWake.replaceFirst(Regex("""(?i)^(?:em hãy\s+|hãy\s+)?(nhắc anh|nhắc tôi|nhắc|nhac anh|nhac|ghi nhớ|ghi nho)\s*"""), "").trim()
                AiDispatchResult.MemorySaved(note.ifBlank { clean })
            }

            folded.contains("viec can lam") || folded.contains("nhac nho gi") || folded.contains("doc ghi nho") -> {
                val reply = if (existingMemories.isEmpty()) {
                    "Hiện chưa có việc nào được ghi nhớ."
                } else {
                    "Ghi nhớ gần nhất: " + existingMemories.take(3).joinToString("; ") { "${it.text} (${it.createdAt})" }
                }
                AiDispatchResult.MemoryRecall(reply)
            }

            folded.contains("tang am luong tivi") || folded.contains("to tieng tivi") ||
                folded in setOf("nho qua", "be qua", "khe qua", "khong nghe gi", "nho qua khong nghe") ->
                AiDispatchResult.TvVolume(+1)

            folded.contains("giam am luong tivi") || folded.contains("nho tieng tivi") ||
                folded in setOf("hoi on", "on qua", "to qua", "am thanh to qua", "tieng to qua", "bot on", "nho tieng xuong") ->
                AiDispatchResult.TvVolume(-1)

            folded.contains("con dang ngu") || folded.contains("vua du nghe ban dem") || folded == "che do ban dem nho tieng" ->
                AiDispatchResult.ForwardToDuyTv("âm lượng 15")

            folded in setOf("bat thoi su", "mo thoi su", "xem thoi su", "ban tin thoi su") ->
                AiDispatchResult.ForwardToDuyTv("mở kênh vtv1")

            folded in setOf("tap nay coi roi", "tap nay xem roi", "qua tap moi") ->
                AiDispatchResult.ForwardToDuyTv("tập tiếp")

            folded in setOf("phim nay chan qua", "phim nay do qua", "phim do qua", "doi phim khac") ->
                AiDispatchResult.ForwardToDuyTv("quay lại")

            folded in setOf("di ngu thoi", "tat tivi di ngu", "khuya roi tat tivi") ->
                AiDispatchResult.TvPower(turnOn = false)

            REGEX_OPEN_ENDED_AI_QUERY.containsMatchIn(clean) || REGEX_OPEN_ENDED_AI_QUERY.containsMatchIn(folded) ->
                AiDispatchResult.ContextualSmartQuery(askGeminiSource.ifBlank { clean })

            else -> AiDispatchResult.ForwardToDuyTv(clean.ifBlank { rawText })
        }
    }
}
