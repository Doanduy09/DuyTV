package com.duytv.app.util

import android.content.Context
import android.content.Intent
import java.util.Calendar
import kotlin.math.floor
import kotlin.math.sin

object SeasonalThemeHelper {
    const val ACTION_SEASON_SYNC = "com.duytv.ACTION_SEASON_SYNC"
    const val EXTRA_SEASON_MODE = "season_mode"
    private const val PREFS = "duytv_seasonal_prefs"
    private const val KEY_MODE = "seasonal_mode"
    private const val PI = 3.141592653589793

    enum class SeasonMode(val key: String, val label: String) {
        AUTO("AUTO", "Tự động theo mùa"),
        SPRING("SPRING", "Xuân · Tết"),
        SUMMER("SUMMER", "Mùa Hạ"),
        AUTUMN("AUTUMN", "Thu · Trung Thu"),
        WINTER("WINTER", "Đông · Giáng Sinh"),
        OFF("OFF", "Tắt giao diện mùa");

        companion object {
            fun fromKey(k: String?): SeasonMode =
                values().firstOrNull { it.key.equals(k, ignoreCase = true) } ?: AUTO
        }
    }

    enum class ParticleKind { NONE, SNOW, BLOSSOM, SUN_MOTE, LEAF }

    data class ThemeSpec(
        val effectiveSeason: SeasonMode,
        val badgeText: String,
        val accentHex: Long,
        val topBgHex: Long,
        val midBgHex: Long,
        val bottomBgHex: Long,
        val particleKind: ParticleKind
    )

    fun getSavedMode(context: Context): SeasonMode {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_MODE, SeasonMode.AUTO.key)
        return SeasonMode.fromKey(raw)
    }

    fun saveMode(context: Context, mode: SeasonMode, broadcast: Boolean = true) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MODE, mode.key)
            .apply()
        if (broadcast) {
            try {
                context.sendBroadcast(
                    Intent(ACTION_SEASON_SYNC)
                        .setPackage("com.duytv.launcher")
                        .putExtra(EXTRA_SEASON_MODE, mode.key)
                )
            } catch (_: Exception) {}
        }
    }

    private fun jdFromDate(d: Int, m: Int, y: Int): Int {
        val a = (14 - m) / 12
        val y2 = y + 4800 - a
        val m2 = m + 12 * a - 3
        return d + (153 * m2 + 2) / 5 + 365 * y2 + y2 / 4 - y2 / 100 + y2 / 400 - 32045
    }

    private fun getNewMoonDay(k: Int, tz: Double): Int {
        val t = k / 1236.85
        val t2 = t * t
        val t3 = t2 * t
        val dr = PI / 180.0
        var jd1 = 2415020.75933 + 29.53058868 * k + 0.0001178 * t2 - 0.000000155 * t3
        jd1 += 0.00033 * sin((166.56 + 132.87 * t - 0.009173 * t2) * dr)
        val m = 359.2242 + 29.10535608 * k - 0.0000333 * t2 - 0.00000347 * t3
        val mpr = 306.0253 + 385.81691806 * k + 0.0107306 * t2 + 0.00001236 * t3
        val f = 21.2964 + 390.67050646 * k - 0.0016528 * t2 - 0.00000239 * t3
        var c1 = (0.1734 - 0.000393 * t) * sin(m * dr) + 0.0021 * sin(2.0 * dr * m)
        c1 -= 0.4068 * sin(mpr * dr) - 0.0161 * sin(2.0 * dr * mpr)
        c1 -= 0.0004 * sin(3.0 * dr * mpr)
        c1 += 0.0104 * sin(2.0 * dr * f) - 0.0051 * sin((m + mpr) * dr)
        c1 -= 0.0074 * sin((m - mpr) * dr) + 0.0004 * sin((2.0 * f + m) * dr)
        c1 -= 0.0004 * sin((2.0 * f - m) * dr) - 0.0006 * sin((2.0 * f + mpr) * dr)
        c1 += 0.0010 * sin((2.0 * f - mpr) * dr) + 0.0005 * sin((2.0 * mpr + m) * dr)
        val deltat = if (t < -11) 0.001 + 0.000839 * t + 0.0002261 * t2 - 0.00000845 * t3 - 0.000000081 * t * t3
        else -0.000078 + 0.000014 * t
        return floor(jd1 + c1 - deltat + 0.5 + tz / 24.0).toInt()
    }

    private fun getSunLongitude(jdn: Int, tz: Double): Int {
        val t = (jdn - 2451545.0 + 0.5 - tz / 24.0) / 36525.0
        val t2 = t * t
        val dr = PI / 180.0
        val l0 = 280.46645 + 36000.76983 * t + 0.0003032 * t2
        val m = 357.52910 + 35999.05030 * t - 0.0001559 * t2 - 0.00000048 * t * t2
        var c = (1.914600 - 0.004817 * t - 0.000014 * t2) * sin(m * dr)
        c += (0.019993 - 0.000101 * t) * sin(2.0 * m * dr) + 0.000290 * sin(3.0 * m * dr)
        var theta = l0 + c
        theta -= 360.0 * floor(theta / 360.0)
        return floor(theta / 30.0).toInt()
    }

    fun solarToLunar(dd: Int, mm: Int, yy: Int): Pair<Int, Int> = convertSolar2Lunar(dd, mm, yy)

    private fun getLunarMonth11(yy: Int, tz: Double): Int {
        val off = jdFromDate(31, 12, yy) - 2415021
        val k = floor(off / 29.530588853).toInt()
        var nm = getNewMoonDay(k, tz)
        if (getSunLongitude(nm, tz) >= 9) nm = getNewMoonDay(k - 1, tz)
        return nm
    }

    private fun getLeapMonthOffset(a11: Int, tz: Double): Int {
        val k = floor((a11 - 2415021.076998695) / 29.530588853 + 0.5).toInt()
        var last = 0
        var i = 1
        var arc = getSunLongitude(getNewMoonDay(k + i, tz), tz)
        do {
            last = arc
            i++
            arc = getSunLongitude(getNewMoonDay(k + i, tz), tz)
        } while (arc != last && i < 14)
        return i - 1
    }

    private fun convertSolar2Lunar(dd: Int, mm: Int, yy: Int, tz: Double = 7.0): Pair<Int, Int> {
        val dayNumber = jdFromDate(dd, mm, yy)
        val k = floor((dayNumber - 2415021.076998695) / 29.530588853).toInt()
        var monthStart = getNewMoonDay(k + 1, tz)
        if (monthStart > dayNumber) monthStart = getNewMoonDay(k, tz)
        var a11 = getLunarMonth11(yy, tz)
        var b11 = a11
        if (a11 >= monthStart) {
            a11 = getLunarMonth11(yy - 1, tz)
        } else {
            b11 = getLunarMonth11(yy + 1, tz)
        }
        val lunarDay = dayNumber - monthStart + 1
        val diff = floor((monthStart - a11) / 29.0).toInt()
        var lunarMonth = diff + 11
        if (b11 - a11 > 365) {
            val leapMonthDiff = getLeapMonthOffset(a11, tz)
            if (diff >= leapMonthDiff) {
                lunarMonth = diff + 10
            }
        }
        if (lunarMonth > 12) lunarMonth -= 12
        return Pair(lunarDay, lunarMonth)
    }

    fun getTheme(mode: SeasonMode, cal: Calendar = Calendar.getInstance()): ThemeSpec {
        if (mode == SeasonMode.OFF) {
            return ThemeSpec(
                effectiveSeason = SeasonMode.OFF,
                badgeText = "MẶC ĐỊNH",
                accentHex = 0xFF38BDF8L,
                topBgHex = 0xFF0B0D14L,
                midBgHex = 0xFF0B0D14L,
                bottomBgHex = 0xFF0B0D14L,
                particleKind = ParticleKind.NONE
            )
        }
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val mm = cal.get(Calendar.MONTH) + 1
        val yy = cal.get(Calendar.YEAR)
        val (lDay, lMonth) = convertSolar2Lunar(dd, mm, yy)
        val active = if (mode == SeasonMode.AUTO) {
            when {
                (lMonth == 12 && lDay >= 20) || (lMonth == 1 && lDay <= 15) -> SeasonMode.SPRING
                lMonth == 8 && lDay in 10..17 -> SeasonMode.AUTUMN
                mm in 2..3 -> SeasonMode.SPRING
                mm in 4..7 -> SeasonMode.SUMMER
                mm in 8..10 -> SeasonMode.AUTUMN
                else -> SeasonMode.WINTER
            }
        } else mode

        val isTet = (lMonth == 12 && lDay >= 23) || (lMonth == 1 && lDay <= 10)
        val isNoel = (mm == 12 && dd in 15..26)
        val isMidAutumn = (lMonth == 8 && lDay in 12..16)

        return when (active) {
            SeasonMode.SPRING -> ThemeSpec(
                effectiveSeason = SeasonMode.SPRING,
                badgeText = if (isTet) "🧧 TẾT SUM VẦY" else "🌸 XUÂN",
                accentHex = 0xFFFACC15L,
                topBgHex = 0xFF1F090EL,
                midBgHex = 0xFF12070BL,
                bottomBgHex = 0xFF0A060AL,
                particleKind = ParticleKind.BLOSSOM
            )
            SeasonMode.SUMMER -> ThemeSpec(
                effectiveSeason = SeasonMode.SUMMER,
                badgeText = "☀️ MÙA HẠ",
                accentHex = 0xFF38BDF8L,
                topBgHex = 0xFF071929L,
                midBgHex = 0xFF08121EL,
                bottomBgHex = 0xFF090C14L,
                particleKind = ParticleKind.SUN_MOTE
            )
            SeasonMode.AUTUMN -> ThemeSpec(
                effectiveSeason = SeasonMode.AUTUMN,
                badgeText = if (isMidAutumn) "🏮 TRUNG THU" else "🍂 MÙA THU",
                accentHex = 0xFFF59E0BL,
                topBgHex = 0xFF1D1008L,
                midBgHex = 0xFF130B0CL,
                bottomBgHex = 0xFF0B0812L,
                particleKind = ParticleKind.LEAF
            )
            else -> ThemeSpec(
                effectiveSeason = SeasonMode.WINTER,
                badgeText = if (isNoel) "🎄 GIÁNG SINH" else "❄️ MÙA ĐÔNG",
                accentHex = if (isNoel) 0xFFF43F5EL else 0xFF7DD3FCL,
                topBgHex = 0xFF081628L,
                midBgHex = 0xFF09111FL,
                bottomBgHex = 0xFF080A12L,
                particleKind = ParticleKind.SNOW
            )
        }
    }
}
