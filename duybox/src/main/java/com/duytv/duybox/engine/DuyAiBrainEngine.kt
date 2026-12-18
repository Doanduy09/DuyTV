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

    internal fun foldVietnamese(raw: String): String {
        val nfd = Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return nfd
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .replace('đ', 'd')
            .replace(Regex("""[,.:;!?]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    private fun buildWakePatterns(customWakeName: String): List<String> {
        val foldedCustom = foldVietnamese(sanitizeWakeName(customWakeName))
        val out = linkedSetOf<String>()
        if (foldedCustom.isNotEmpty()) {
            out.add("alo $foldedCustom oi")
            out.add("hey $foldedCustom oi")
            out.add("$foldedCustom oi")
            out.add("hey $foldedCustom")
            out.add("ok $foldedCustom")
            out.add("alo $foldedCustom")
            // Khớp biến thể mất 40ms phụ âm đầu khi chuyển tiếp mic (chỉ khớp khi đi kèm chữ "ơi" để 0 kích hoạt nhầm!)
            if (foldedCustom == "lam") {
                out.add("am oi")
                out.add("nam oi")
                out.add("ram oi")
            } else if (!foldedCustom.contains(" ") && foldedCustom.length >= 3) {
                val tail = foldedCustom.drop(1)
                if (tail.length >= 2) out.add("$tail oi")
            }
            out.add(foldedCustom)
        }
        out.add("duy box")
        return out.toList()
    }

    fun containsWakeWord(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): Boolean {
        val folded = foldVietnamese(raw)
        if (folded.isEmpty()) return false
        return buildWakePatterns(customWakeName).any { pat ->
            folded == pat ||
                folded.startsWith("$pat ") ||
                folded.endsWith(" $pat") ||
                folded.contains(" $pat ")
        }
    }

    fun stripWakeWord(raw: String, customWakeName: String = DEFAULT_WAKE_NAME): String {
        val trimmed = raw.trim()
        val folded = foldVietnamese(trimmed)
        val originalWords = trimmed.split(Regex("""[\s,.:;!?]+""")).filter { it.isNotEmpty() }
        val foldedWords = originalWords.map { foldVietnamese(it) }
        val patterns = buildWakePatterns(customWakeName).sortedByDescending { it.length }
        for (pat in patterns) {
            if (folded == pat) return ""
            val patWords = pat.split(" ").filter { it.isNotEmpty() }
            if (patWords.isEmpty() || patWords.size > foldedWords.size) continue
            for (idx in 0..(foldedWords.size - patWords.size)) {
                var matched = true
                for (j in patWords.indices) {
                    if (foldedWords[idx + j] != patWords[j]) {
                        matched = false
                        break
                    }
                }
                if (matched) {
                    val after = originalWords.drop(idx + patWords.size).joinToString(" ").trim()
                    if (after.isNotEmpty()) return after
                    val before = originalWords.take(idx).joinToString(" ").trim()
                    val beforeFolded = foldVietnamese(before)
                    if (beforeFolded in setOf("", "alo", "a lo", "e", "nay", "oi", "em", "anh")) {
                        return ""
                    }
                    return before
                }
            }
        }
        return trimmed
    }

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
        val hadWake = containsWakeWord(rawText, customWakeName)
        val clean = stripWakeWord(rawText, customWakeName)
        val lower = clean.lowercase(Locale.ROOT)
        val folded = foldVietnamese(clean)

        // 0. Nếu người dùng chỉ gọi tên đánh thức ("Lâm ơi" / "Lâm ơi có đó không" / "Lâm ơi nghe không")
        if (hadWake && (folded.isEmpty() || folded == "oi" || folded == "co do khong" || folded == "nghe khong" || folded == "co nghe khong" || folded == "alo")) {
            return AiDispatchResult.WakeGreeting(sanitizeWakeName(customWakeName))
        }

        // 1. Đổi tên trợ lý bằng giọng nói (vd: "Lâm ơi đổi tên thành Minh", "gọi tên mới là Jarvis")
        val renameMatch = Regex(
            """(?i)(?:đổi tên trợ lý thành|đổi tên thành|doi ten tro ly thanh|doi ten thanh|đặt tên là|dat ten la|gọi tên mới là|goi ten moi la|gọi mày là|goi may la)\s+(.+)"""
        ).find(clean)
        if (renameMatch != null) {
            val candidate = sanitizeWakeName(renameMatch.groupValues[1])
            return AiDispatchResult.RenameAssistant(candidate)
        }

        // 2. Mở Trang Chủ DuyTV hoặc YouTube TV / Tìm & phát video YouTube thực tế theo yêu cầu
        if (folded == "mo duytv" || folded == "mo duy tv" || folded == "vao duytv" || folded == "trang chu duytv") {
            return AiDispatchResult.OpenTvApp(target = "duytv", label = "DuyTV 4K")
        }
        if (folded == "mo youtube" || folded == "bat youtube" || folded == "vao youtube") {
            return AiDispatchResult.OpenTvApp(target = "youtube", label = "YouTube TV")
        }
        if (folded.contains("youtube 8k") || folded.contains("mo youtube 8k")) {
            return AiDispatchResult.CastYouTube(
                url = "https://www.youtube.com/watch?v=ChOhcHD8fBA",
                label = "YouTube 8K 60fps HDR"
            )
        }
        if (folded.contains("youtube 4k") || folded.contains("mo youtube 4k")) {
            return AiDispatchResult.CastYouTube(
                url = "https://www.youtube.com/watch?v=LXb3EKWsInQ",
                label = "YouTube 4K 60fps HDR"
            )
        }
        val ytOnSuffix = Regex("""(?i)^(?:mở|mo|tìm|tim|phát|phat|bật|bat|nghe)\s+(.+?)\s+(?:trên|tren|ở|o)\s+youtube$""").find(clean)
        if (ytOnSuffix != null) {
            val q = ytOnSuffix.groupValues[1].trim()
            if (q.isNotEmpty()) return AiDispatchResult.SearchAndPlayYouTube(q)
        }
        if (folded.startsWith("mo youtube ") || folded.startsWith("tim youtube ") || folded.startsWith("tim tren youtube ")) {
            val q = clean.replaceFirst(Regex("""(?i)^(?:mở|mo|tìm trên|tim tren|tìm|tim)\s+youtube\s+"""), "").trim()
            if (q.isNotEmpty()) {
                return AiDispatchResult.SearchAndPlayYouTube(q)
            }
        }
        if (folded.startsWith("mo karaoke ") || folded.startsWith("hat karaoke ")) {
            val q = clean.replaceFirst(Regex("""(?i)^(?:mở|mo|hát|hat)\s+"""), "").trim()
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
                val note = clean.replaceFirst(Regex("""(?i)^(nhắc anh|nhắc tôi|nhắc|nhac anh|nhac|ghi nhớ|ghi nho)\s*"""), "").trim()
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

            folded.contains("tang am luong tivi") || folded.contains("to tieng tivi") ->
                AiDispatchResult.TvVolume(+1)

            folded.contains("giam am luong tivi") || folded.contains("nho tieng tivi") ->
                AiDispatchResult.TvVolume(-1)

            else -> AiDispatchResult.ForwardToDuyTv(clean.ifBlank { rawText })
        }
    }
}
