package com.duytv.launcher.utils

import java.util.Calendar
import kotlin.math.floor
import kotlin.math.sin

object LunarCalendar {

    private const val PI = 3.141592653589793

    private fun jdFromDate(d: Int, m: Int, y: Int): Int {
        val a = (14 - m) / 12
        val y2 = y + 4800 - a
        val m2 = m + 12 * a - 3
        return d + (153 * m2 + 2) / 5 + 365 * y2 + y2 / 4 - y2 / 100 + y2 / 400 - 32045
    }

    private fun getNewMoonDay(k: Int, timeZone: Double): Int {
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
        val deltat = if (t < -11) {
            0.001 + 0.000839 * t + 0.0002261 * t2 - 0.00000845 * t3 - 0.000000081 * t * t3
        } else {
            -0.000078 + 0.000014 * t
        }
        val jdNew = jd1 + c1 - deltat
        return floor(jdNew + 0.5 + timeZone / 24.0).toInt()
    }

    private fun getSunLongitude(jdn: Int, timeZone: Double): Int {
        val t = (jdn - 2451545.0 + 0.5 - timeZone / 24.0) / 36525.0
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

    private fun getLunarMonth11(yy: Int, timeZone: Double): Int {
        val off = jdFromDate(31, 12, yy) - 2415021
        val k = floor(off / 29.530588853).toInt()
        var nm = getNewMoonDay(k, timeZone)
        val sunLong = getSunLongitude(nm, timeZone)
        if (sunLong >= 9) {
            nm = getNewMoonDay(k - 1, timeZone)
        }
        return nm
    }

    private fun getLeapMonthOffset(a11: Int, timeZone: Double): Int {
        val k = floor((a11 - 2415021.0769986) / 29.530588853 + 0.5).toInt()
        var last: Int
        var i = 1
        var arc = getSunLongitude(getNewMoonDay(k + i, timeZone), timeZone)
        do {
            last = arc
            i++
            arc = getSunLongitude(getNewMoonDay(k + i, timeZone), timeZone)
        } while (arc != last && i < 14)
        return i - 1
    }

    fun convertSolar2Lunar(dd: Int, mm: Int, yy: Int, timeZone: Double = 7.0): Pair<Int, Int> {
        val dayNumber = jdFromDate(dd, mm, yy)
        val k = floor((dayNumber - 2415021.0769986) / 29.530588853).toInt()
        var monthStart = getNewMoonDay(k + 1, timeZone)
        if (monthStart > dayNumber) {
            monthStart = getNewMoonDay(k, timeZone)
        }
        var a11 = getLunarMonth11(yy, timeZone)
        var b11 = a11
        if (a11 >= monthStart) {
            a11 = getLunarMonth11(yy - 1, timeZone)
        } else {
            b11 = getLunarMonth11(yy + 1, timeZone)
        }
        val lunarDay = dayNumber - monthStart + 1
        val diff = floor((monthStart - a11) / 29.0).toInt()
        var lunarMonth = diff + 11
        if (b11 - a11 > 365) {
            val leapMonthDiff = getLeapMonthOffset(a11, timeZone)
            if (diff >= leapMonthDiff) {
                lunarMonth = diff + 10
            }
        }
        if (lunarMonth > 12) {
            lunarMonth -= 12
        }
        return Pair(lunarDay, lunarMonth)
    }

    data class HolidayCountdown(
        val label: String,
        val daysRemaining: Int,
        val targetDateText: String,
        val accentHex: Long
    )

    fun getUpcomingHolidays(
        cal: Calendar = Calendar.getInstance(),
        limit: Int = 3
    ): List<HolidayCountdown> {
        val base = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val candidates = mutableListOf<HolidayCountdown>()
        var foundNoel = false
        var foundSolarNewYear = false
        var foundLunarNewYear = false
        var foundHungKings = false
        var foundLiberation = false
        var foundLabor = false
        var foundMidAutumn = false
        var foundNationalDay = false

        val scan = base.clone() as Calendar
        for (offset in 0..400) {
            val dd = scan.get(Calendar.DAY_OF_MONTH)
            val mm = scan.get(Calendar.MONTH) + 1
            val yy = scan.get(Calendar.YEAR)
            val (lDay, lMonth) = convertSolar2Lunar(dd, mm, yy)
            val dateText = "%02d/%02d/%d".format(dd, mm, yy)

            if (!foundNoel && mm == 12 && dd == 25) {
                foundNoel = true
                candidates.add(HolidayCountdown("NOEL", offset, dateText, 0xFFF3D27AL))
            }
            if (!foundSolarNewYear && mm == 1 && dd == 1) {
                foundSolarNewYear = true
                candidates.add(HolidayCountdown("TẾT DƯƠNG LỊCH", offset, dateText, 0xFFE2E8F0L))
            }
            if (!foundLunarNewYear && lMonth == 1 && lDay == 1) {
                foundLunarNewYear = true
                candidates.add(HolidayCountdown("TẾT ÂM LỊCH", offset, dateText, 0xFFFBBF24L))
            }
            if (!foundHungKings && lMonth == 3 && lDay == 10) {
                foundHungKings = true
                candidates.add(HolidayCountdown("GIỖ TỔ", offset, dateText, 0xFFF3D27AL))
            }
            if (!foundLiberation && mm == 4 && dd == 30) {
                foundLiberation = true
                candidates.add(HolidayCountdown("30/4", offset, dateText, 0xFFFCA5A5L))
            }
            if (!foundLabor && mm == 5 && dd == 1) {
                foundLabor = true
                candidates.add(HolidayCountdown("1/5", offset, dateText, 0xFFFDE68AL))
            }
            if (!foundMidAutumn && lMonth == 8 && lDay == 15) {
                foundMidAutumn = true
                candidates.add(HolidayCountdown("TRUNG THU", offset, dateText, 0xFFFBBF24L))
            }
            if (!foundNationalDay && mm == 9 && dd == 2) {
                foundNationalDay = true
                candidates.add(HolidayCountdown("QUỐC KHÁNH", offset, dateText, 0xFFFCA5A5L))
            }
            scan.add(Calendar.DAY_OF_YEAR, 1)
        }
        return candidates.sortedBy { it.daysRemaining }.take(limit)
    }

    fun getTodayLunarString(): String {
        val cal = Calendar.getInstance()
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val mm = cal.get(Calendar.MONTH) + 1
        val yy = cal.get(Calendar.YEAR)
        val (lDay, lMonth) = convertSolar2Lunar(dd, mm, yy)
        return "Âm lịch · Ngày $lDay Tháng $lMonth"
    }

    fun getTodaySolarString(): String {
        val cal = Calendar.getInstance()
        val dayOfWeek = when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> "THỨ HAI"
            Calendar.TUESDAY -> "THỨ BA"
            Calendar.WEDNESDAY -> "THỨ TƯ"
            Calendar.THURSDAY -> "THỨ NĂM"
            Calendar.FRIDAY -> "THỨ SÁU"
            Calendar.SATURDAY -> "THỨ BẢY"
            Calendar.SUNDAY -> "CHỦ NHẬT"
            else -> "HÔM NAY"
        }
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val mm = cal.get(Calendar.MONTH) + 1
        return "$dayOfWeek, NGÀY $dd THÁNG $mm"
    }

    fun getGreetingString(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 4..11 -> "Chào buổi sáng"
            in 12..17 -> "Chào buổi chiều"
            in 18..23 -> "Chào buổi tối"
            else -> "Chào đêm muộn"
        }
    }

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

    enum class SeasonalParticleKind {
        NONE, SNOW, BLOSSOM, SUN_MOTE, LEAF
    }

    data class SeasonalThemeSpec(
        val effectiveSeason: SeasonMode,
        val badgeText: String,
        val greetingHint: String?,
        val accentHex: Long,
        val topTintHex: Long,
        val midTintHex: Long,
        val bottomTintHex: Long,
        val particleKind: SeasonalParticleKind
    )

    fun detectCurrentSeason(cal: Calendar = Calendar.getInstance()): SeasonMode {
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val mm = cal.get(Calendar.MONTH) + 1
        val yy = cal.get(Calendar.YEAR)
        val (lDay, lMonth) = convertSolar2Lunar(dd, mm, yy)
        if ((lMonth == 12 && lDay >= 20) || (lMonth == 1 && lDay <= 15)) {
            return SeasonMode.SPRING
        }
        if (lMonth == 8 && lDay in 10..17) {
            return SeasonMode.AUTUMN
        }
        return when (mm) {
            2, 3 -> SeasonMode.SPRING
            4, 5, 6, 7 -> SeasonMode.SUMMER
            8, 9, 10 -> SeasonMode.AUTUMN
            else -> SeasonMode.WINTER
        }
    }

    fun getSeasonalTheme(mode: SeasonMode, cal: Calendar = Calendar.getInstance()): SeasonalThemeSpec {
        if (mode == SeasonMode.OFF) {
            return SeasonalThemeSpec(
                effectiveSeason = SeasonMode.OFF,
                badgeText = "MẶC ĐỊNH",
                greetingHint = null,
                accentHex = 0xFF38BDF8L,
                topTintHex = 0xB3070A12L,
                midTintHex = 0x55070A12L,
                bottomTintHex = 0xE6070A12L,
                particleKind = SeasonalParticleKind.NONE
            )
        }
        val active = if (mode == SeasonMode.AUTO) detectCurrentSeason(cal) else mode
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val mm = cal.get(Calendar.MONTH) + 1
        val yy = cal.get(Calendar.YEAR)
        val (lDay, lMonth) = convertSolar2Lunar(dd, mm, yy)
        val isTet = (lMonth == 12 && lDay >= 23) || (lMonth == 1 && lDay <= 10)
        val isNoel = (mm == 12 && dd in 15..26)
        val isMidAutumn = (lMonth == 8 && lDay in 12..16)

        return when (active) {
            SeasonMode.SPRING -> SeasonalThemeSpec(
                effectiveSeason = SeasonMode.SPRING,
                badgeText = if (isTet) "🧧 TẾT SUM VẦY" else "🌸 MÙA XUÂN",
                greetingHint = if (isTet) "Chúc Mừng Năm Mới · An Khang Thịnh Vượng" else "Xuân an lành",
                accentHex = 0xFFFACC15L,
                topTintHex = 0xB82A0910L,
                midTintHex = 0x5A1C070BL,
                bottomTintHex = 0xEB0E0407L,
                particleKind = SeasonalParticleKind.BLOSSOM
            )
            SeasonMode.SUMMER -> SeasonalThemeSpec(
                effectiveSeason = SeasonMode.SUMMER,
                badgeText = "☀️ MÙA HẠ",
                greetingHint = "Ngày hè rực rỡ",
                accentHex = 0xFF38BDF8L,
                topTintHex = 0xB3061B2EL,
                midTintHex = 0x52071524L,
                bottomTintHex = 0xE8040B14L,
                particleKind = SeasonalParticleKind.SUN_MOTE
            )
            SeasonMode.AUTUMN -> SeasonalThemeSpec(
                effectiveSeason = SeasonMode.AUTUMN,
                badgeText = if (isMidAutumn) "🏮 TRUNG THU" else "🍂 MÙA THU",
                greetingHint = if (isMidAutumn) "Trung Thu đoàn viên" else "Thu dịu nhẹ",
                accentHex = 0xFFF59E0BL,
                topTintHex = 0xB8241308L,
                midTintHex = 0x5A160D09L,
                bottomTintHex = 0xEB0B0710L,
                particleKind = SeasonalParticleKind.LEAF
            )
            else -> SeasonalThemeSpec(
                effectiveSeason = SeasonMode.WINTER,
                badgeText = if (isNoel) "🎄 GIÁNG SINH" else "❄️ MÙA ĐÔNG",
                greetingHint = if (isNoel) "Giáng Sinh An Lành" else "Đông ấm áp",
                accentHex = if (isNoel) 0xFFFDE047L else 0xFF7DD3FCL,
                topTintHex = 0x4D071628L,
                midTintHex = 0x00071120L,
                bottomTintHex = 0x7A040812L,
                particleKind = SeasonalParticleKind.SNOW
            )
        }
    }
}
