package com.duytv.app.util

import android.content.Context
import com.duytv.app.data.FootballMatchGroup
import com.duytv.app.data.TvChannel
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// [VERIFIED-GOLDEN: smart-experience-engines | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
data class HotMatchAlert(
    val match: FootballMatchGroup,
    val badgeText: String,
    val headline: String
)

/**
 * Bộ chọn trận cầu đinh tự động (ĐT Việt Nam, Ngoại Hạng Anh, Champions League, La Liga...)
 * để hiển thị thẻ nhắc giờ bóng lăn 1-chạm trên đầu trang Home mà không gây phiền.
 */
object MatchAlertEngine {
    private val PRIORITY_KEYWORDS = listOf(
        "việt nam", "vietnam", "u23 việt", "v-league", "aff", "asean",
        "premier league", "ngoại hạng anh", "champions league", "cúp c1",
        "la liga", "manchester", "arsenal", "liverpool", "chelsea", "real madrid", "barcelona"
    )

    fun findHotMatchAlert(matches: List<FootballMatchGroup>, nowMillis: Long? = null): HotMatchAlert? {
        val playable = matches.filter { m ->
            if (m.streams.isEmpty()) return@filter false
            if (nowMillis != null) {
                com.duytv.app.data.MatchStateHelper.calculateMatchState(m.kickoffTime, nowMillis).status != com.duytv.app.data.MatchStatus.FINISHED
            } else true
        }
        if (playable.isEmpty()) return null

        val scored = playable.map { m ->
            val text = "${m.homeTeam} ${m.awayTeam} ${m.tournament} ${m.kickoffTime}".lowercase()
            val isLiveNow = m.kickoffTime.contains("LIVE", ignoreCase = true) ||
                m.kickoffTime.contains("ĐANG ĐÁ", ignoreCase = true) ||
                (nowMillis != null && com.duytv.app.data.MatchStateHelper.calculateMatchState(m.kickoffTime, nowMillis).status == com.duytv.app.data.MatchStatus.LIVE)
            var score = 0
            if (text.contains("việt nam") || text.contains("vietnam")) score += 100
            if (PRIORITY_KEYWORDS.any { text.contains(it) }) score += 40
            if (isLiveNow) score += 30
            score += m.streams.size.coerceAtMost(10)
            Triple(m, score, isLiveNow)
        }.maxByOrNull { it.second } ?: return null

        val (top, _, isLiveNow) = scored
        val badge = if (isLiveNow) "🔴 ĐANG ĐÁ TRỰC TIẾP" else "⚽ TRẬN CẦU ĐINH (${top.kickoffTime})"
        return HotMatchAlert(
            match = top,
            badgeText = badge,
            headline = "${top.homeTeam} vs ${top.awayTeam}"
        )
    }
}

/**
 * Chế độ "Ông Bà" (Senior Mode 6 ô khổng lồ dễ bấm) + Boot-to-Channel (bật TV tự vào kênh quen thuộc).
 */
object SeniorModeManager {
    private const val PREFS_NAME = "duytv_app_prefs"
    private const val KEY_SENIOR_MODE = "senior_mode_enabled"
    private const val KEY_BOOT_CHANNEL_ID = "boot_to_channel_id"

    private val PREFERRED_FAMILY_PATTERNS = listOf(
        "vtv1", "vtv3", "sctv phim", "sctv9", "htv7", "thvl1"
    )

    fun isSeniorMode(context: Context): Boolean {
        return try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_SENIOR_MODE, false)
        } catch (_: Exception) {
            false
        }
    }

    fun setSeniorMode(context: Context, enabled: Boolean) {
        try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_SENIOR_MODE, enabled).apply()
        } catch (_: Exception) {}
    }

    fun getBootChannelId(context: Context): String {
        return try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_BOOT_CHANNEL_ID, "").orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun setBootChannelId(context: Context, channelId: String) {
        try {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_BOOT_CHANNEL_ID, channelId.trim()).apply()
        } catch (_: Exception) {}
    }

    fun selectSeniorChannels(allChannels: List<TvChannel>, limit: Int = 6): List<TvChannel> {
        if (allChannels.isEmpty()) return emptyList()
        val picked = linkedMapOf<String, TvChannel>()
        for (pat in PREFERRED_FAMILY_PATTERNS) {
            val found = allChannels.firstOrNull { ch ->
                ch.name.lowercase().contains(pat) && !picked.containsKey(ch.id)
            }
            if (found != null) picked[found.id] = found
        }
        for (ch in allChannels) {
            if (picked.size >= limit) break
            if (!picked.containsKey(ch.id)) picked[ch.id] = ch
        }
        return picked.values.take(limit)
    }
}

/**
 * Bộ trả lời nhanh 0ms không che màn hình (AI Overlay offline-first) cho các câu hỏi đời sống
 * khi đang xem phim/bóng đá (giờ hiện tại, ngày Dương/Âm lịch) mà không dừng video.
 */
object QuickAiAnswerResolver {
    fun tryLocalAnswer(rawQuery: String, nowMs: Long = System.currentTimeMillis()): String? {
        val q = rawQuery.lowercase().trim()
        if (q.isBlank()) return null

        val vnTz = java.util.TimeZone.getTimeZone("GMT+7")
        val cal = Calendar.getInstance(vnTz).apply { timeInMillis = nowMs }
        val timeFmt = SimpleDateFormat("HH:mm", Locale.forLanguageTag("vi-VN")).apply { timeZone = vnTz }
        val dateFmt = SimpleDateFormat("EEEE, dd/MM/yyyy", Locale.forLanguageTag("vi-VN")).apply { timeZone = vnTz }

        return when {
            q.contains("mấy giờ") || q.contains("may gio") || q.contains("bây giờ là") ->
                "🕒 Bây giờ là ${timeFmt.format(Date(nowMs))}"

            q.contains("âm lịch") || q.contains("am lich") || q.contains("mùng mấy") || q.contains("mung may") -> {
                val (lunarDay, lunarMonth) = SeasonalThemeHelper.solarToLunar(
                    cal.get(Calendar.DAY_OF_MONTH),
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.YEAR)
                )
                val dayPrefix = if (lunarDay <= 10) "mùng $lunarDay" else "ngày $lunarDay"
                "🌙 Hôm nay là $dayPrefix tháng $lunarMonth Âm lịch (${dateFmt.format(Date(nowMs))})"
            }

            q.contains("ngày mấy") || q.contains("ngay may") || q.contains("thứ mấy") || q.contains("thu may") -> {
                val (lunarDay, lunarMonth) = SeasonalThemeHelper.solarToLunar(
                    cal.get(Calendar.DAY_OF_MONTH),
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.YEAR)
                )
                "📅 Hôm nay là ${dateFmt.format(Date(nowMs))} (Âm lịch: $lunarDay/$lunarMonth)"
            }

            else -> null
        }
    }
}
// [/VERIFIED-GOLDEN]
