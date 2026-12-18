package com.duytv.duybox.engine

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Bộ Não Trí Tuệ DuyAI Cục Bộ Cho DuyBox Ultra:
 * - Lưu nhớ công việc/lịch nhắc gia đình bền vững (JSON SharedPreferences).
 * - Phân loại tức thì (<1ms) từ đánh thức "Lâm ơi" & lệnh điều khiển đa tầng:
 *   1) Lệnh HDMI-CEC / Nguồn TV / Quạt tản nhiệt -> CecAndTvControlBridge
 *   2) Lệnh Ghi nhớ / Hỏi công việc -> FamilyMemoryStore
 *   3) Lệnh Truyền hình / Phim / Kênh số -> DuyTV (:app) qua localhost :8888
 */
object DuyAiBrainEngine {
    private const val PREFS = "duybox_ai_memory_prefs"
    private const val KEY_MEMORIES = "family_tasks_json"

    data class FamilyMemoryItem(
        val id: Long,
        val text: String,
        val createdAt: String
    )

    sealed class AiDispatchResult {
        data class TvPower(val turnOn: Boolean) : AiDispatchResult()
        data class TvVolume(val delta: Int) : AiDispatchResult()
        data class FanSpeed(val dutyPct: Int) : AiDispatchResult()
        data class ForwardToDuyTv(val command: String) : AiDispatchResult()
        data class MemorySaved(val reply: String) : AiDispatchResult()
        data class MemoryRecall(val reply: String) : AiDispatchResult()
    }

    fun stripWakeWord(raw: String): String {
        return raw.trim()
            .replace(Regex("""(?i)^(lâm ơi|lam oi|duy ơi|duy oi|duy box|hey duy)[,\s]*"""), "")
            .trim()
    }

    fun containsWakeWord(raw: String): Boolean {
        val l = raw.lowercase(Locale.ROOT)
        return l.contains("lâm ơi") || l.contains("lam oi") || l.contains("duy box") || l.contains("duy ơi")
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
    fun classifyIntent(rawText: String, existingMemories: List<FamilyMemoryItem> = emptyList()): AiDispatchResult {
        val clean = stripWakeWord(rawText)
        val lower = clean.lowercase(Locale.ROOT)
        return when {
            lower.contains("tắt tivi") || lower.contains("tat tivi") || lower.contains("tắt tv") ->
                AiDispatchResult.TvPower(turnOn = false)

            lower.contains("bật tivi") || lower.contains("bat tivi") || lower.contains("mở tivi") || lower.contains("mo tivi") ->
                AiDispatchResult.TvPower(turnOn = true)

            lower.contains("quạt tối đa") || lower.contains("quat toi da") || lower.contains("làm mát nhanh") ->
                AiDispatchResult.FanSpeed(100)

            lower.contains("quạt êm") || lower.contains("giảm quạt") ->
                AiDispatchResult.FanSpeed(25)

            lower.startsWith("nhắc ") || lower.startsWith("nhac ") || lower.startsWith("ghi nhớ ") || lower.startsWith("ghi nho ") -> {
                val note = clean.replaceFirst(Regex("""(?i)^(nhắc anh|nhắc tôi|nhắc|nhac anh|nhac|ghi nhớ|ghi nho)\s*"""), "").trim()
                AiDispatchResult.MemorySaved(note.ifBlank { clean })
            }

            lower.contains("việc cần làm") || lower.contains("nhắc nhở gì") || lower.contains("đọc ghi nhớ") -> {
                val reply = if (existingMemories.isEmpty()) {
                    "Hiện chưa có việc nào được ghi nhớ."
                } else {
                    "Ghi nhớ gần nhất: " + existingMemories.take(3).joinToString("; ") { "${it.text} (${it.createdAt})" }
                }
                AiDispatchResult.MemoryRecall(reply)
            }

            lower.contains("tăng âm lượng tivi") || lower.contains("to tiếng tivi") ->
                AiDispatchResult.TvVolume(+1)

            lower.contains("giảm âm lượng tivi") || lower.contains("nhỏ tiếng tivi") ->
                AiDispatchResult.TvVolume(-1)

            else -> AiDispatchResult.ForwardToDuyTv(clean.ifBlank { rawText })
        }
    }
}
