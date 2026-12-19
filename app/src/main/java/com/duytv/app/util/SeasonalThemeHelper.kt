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

    enum class DayPhase(val code: String, val labelVi: String, val greetingVi: String) {
        DAWN("DAWN", "Bình Minh", "Chào bình minh mới an lành."),
        MORNING("MORNING", "Buổi Sáng", "Chào buổi sáng tràn đầy năng lượng."),
        AFTERNOON("AFTERNOON", "Buổi Chiều", "Chào buổi chiều thư thái."),
        SUNSET("SUNSET", "Hoàng Hôn", "Chào hoàng hôn ấm áp bên gia đình."),
        NIGHT("NIGHT", "Đêm Bình Yên", "Chúc buổi tối bình yên & thư giãn.");

        companion object {
            fun fromHourMinute(hour: Int, minute: Int): DayPhase {
                val mins = hour * 60 + minute
                return when {
                    mins in 300 until 420 -> DAWN       // 05:00 - 06:59
                    mins in 420 until 690 -> MORNING    // 07:00 - 11:29
                    mins in 690 until 1020 -> AFTERNOON // 11:30 - 16:59
                    mins in 1020 until 1125 -> SUNSET   // 17:00 - 18:44
                    else -> NIGHT                       // 18:45 - 04:59
                }
            }
        }
    }

    data class ThemeSpec(
        val effectiveSeason: SeasonMode,
        val badgeText: String,
        val accentHex: Long,
        val topBgHex: Long,
        val midBgHex: Long,
        val bottomBgHex: Long,
        val particleKind: ParticleKind,
        val dayPhase: DayPhase = DayPhase.EVENING_FALLBACK
    ) {
        companion object
    }

    private val DayPhase.Companion.EVENING_FALLBACK: DayPhase get() = DayPhase.NIGHT

    data class AtmosphereSnapshot(
        val kickerText: String,
        val clockHm: String,
        val solarDateVi: String,
        val lunarCanChiVi: String,
        val lunarShortVi: String,
        val solarDayNumber: String,
        val dayOfWeekVi: String,
        val solarMonthNumber: Int,
        val greetingVi: String,
        val dailyQuoteVi: String,
        val countdownTitle: String,
        val countdownDays: String,
        val countdownHours: String,
        val countdownMinutes: String,
        val countdownProgress: Float,
        val countdownLeftSub: String,
        val countdownRightSub: String,
        val weatherTempC: String,
        val weatherDetailVi: String,
        val weatherCityVi: String,
        val scenicLabelVi: String
    )

    private val CAN_NAMES = arrayOf("Giáp", "Ất", "Bính", "Đinh", "Mậu", "Kỷ", "Canh", "Tân", "Nhâm", "Quý")
    private val CHI_NAMES = arrayOf("Tý", "Sửu", "Dần", "Mão", "Thìn", "Tỵ", "Ngọ", "Mùi", "Thân", "Dậu", "Tuất", "Hợi")
    private val ZODIAC_VI = arrayOf(
        "Năm Chuột", "Năm Trâu", "Năm Hổ", "Năm Mèo", "Năm Rồng", "Năm Rắn",
        "Năm Ngựa", "Năm Dê", "Năm Khỉ", "Năm Gà", "Năm Chó", "Năm Heo"
    )
    private val LUNAR_MONTH_NAMES = arrayOf(
        "", "Giêng", "Hai", "Ba", "Tư", "Năm", "Sáu", "Bảy", "Tám", "Chín", "Mười", "Mười Một", "Chạp"
    )
    private val DAILY_QUOTES_VI = listOf(
        "Yêu thương cho đi là yêu thương còn mãi.",
        "Gia đình là nơi cuộc sống bắt đầu và yêu thương không bao giờ kết thúc.",
        "Bình yên không ở đâu xa, bình yên ở ngay mái nhà thân thương.",
        "Mỗi ngày mới là một món quà quý giá để trân trọng và sẻ chia.",
        "Hạnh phúc giản dị nhất là bữa cơm ấm áp bên những người thương yêu.",
        "Giữ tâm an tịnh giữa dòng đời vội vã, mọi điều tốt đẹp sẽ tự tìm về.",
        "Nhà là bến đỗ bình yên nhất sau mọi hành trình dài rộng.",
        "Nụ cười của người thân là ánh nắng đẹp nhất trong ngôi nhà.",
        "Sống chậm lại một nhịp để cảm nhận trọn vẹn hương vị của bốn mùa.",
        "Đi khắp thế gian không ai tốt bằng Mẹ, gánh nặng cuộc đời không ai khổ bằng Cha.",
        "Tri thức mở ra chân trời mới, lòng nhân ái giữ ấm trái tim người.",
        "Mùa nào cũng đẹp khi lòng người ngập tràn hy vọng và bình an."
    )

    @Volatile private var cachedWeatherTemp: String? = null
    @Volatile private var cachedWeatherDetail: String? = null
    @Volatile private var cachedWeatherCity: String = "TP.HCM"
    @Volatile private var lastWeatherFetchMs: Long = 0L
    private val weatherFetchBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun describeWmoVi(code: Int): String = when (code) {
        0 -> "Trời quang đãng"
        1, 2 -> "Ít mây dịu mát"
        3 -> "Nhiều mây"
        45, 48 -> "Sương nhẹ"
        51, 53, 55 -> "Mưa phùn nhẹ"
        61, 63, 65, 80, 81, 82 -> "Có mưa rào"
        95, 96, 99 -> "Mưa dông"
        else -> "Trời dịu mát"
    }

    fun triggerAmbientWeatherRefreshIfNeeded() {
        val now = System.currentTimeMillis()
        if (cachedWeatherTemp != null && now - lastWeatherFetchMs < 30 * 60_000L) return
        if (!weatherFetchBusy.compareAndSet(false, true)) return
        Thread({
            try {
                val url = "https://api.open-meteo.com/v1/forecast?latitude=10.8231&longitude=106.6297" +
                    "&current=temperature_2m,apparent_temperature,weather_code&timezone=Asia%2FHo_Chi_Minh&forecast_days=1"
                val req = okhttp3.Request.Builder().url(url).header("User-Agent", "DuyTV-Weather/2.16").get().build()
                SharedHttpClients.baseClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val raw = res.body?.string().orEmpty()
                        if (!HlsAdBlockEngine.isIspHtmlBlockPageResponse(res.header("Content-Type"), raw)) {
                            val root = org.json.JSONObject(raw)
                            val cur = root.optJSONObject("current")
                            if (cur != null) {
                                val t = kotlin.math.round(cur.optDouble("temperature_2m", 27.0)).toInt()
                                val f = kotlin.math.round(cur.optDouble("apparent_temperature", 29.0)).toInt()
                                val wCode = cur.optInt("weather_code", 1)
                                cachedWeatherTemp = "${t}°C"
                                cachedWeatherDetail = "${describeWmoVi(wCode)} · Cảm giác ${f}°C"
                                lastWeatherFetchMs = System.currentTimeMillis()
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                weatherFetchBusy.set(false)
            }
        }, "duytv-ambient-weather").apply { isDaemon = true }.start()
    }

    fun canChiOfLunarYear(lunarYear: Int): String {
        val can = CAN_NAMES[((lunarYear + 6) % 10 + 10) % 10]
        val chi = CHI_NAMES[((lunarYear + 8) % 12 + 12) % 12]
        return "$can $chi"
    }

    fun zodiacViOfLunarYear(lunarYear: Int): String =
        ZODIAC_VI[((lunarYear + 8) % 12 + 12) % 12]

    private fun findSolarDateOfLunar(targetLunarDay: Int, targetLunarMonth: Int, approxSolarYear: Int): Calendar? {
        val tz = java.util.TimeZone.getTimeZone("GMT+7")
        val cursor = Calendar.getInstance(tz).apply {
            set(approxSolarYear, Calendar.JANUARY, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        for (step in 0 until 430) {
            val d = cursor.get(Calendar.DAY_OF_MONTH)
            val m = cursor.get(Calendar.MONTH) + 1
            val y = cursor.get(Calendar.YEAR)
            val (ld, lm) = convertSolar2Lunar(d, m, y)
            if (ld == targetLunarDay && lm == targetLunarMonth) {
                return cursor.clone() as Calendar
            }
            cursor.add(Calendar.DAY_OF_MONTH, 1)
        }
        return null
    }

    fun buildAtmosphereSnapshot(mode: SeasonMode = SeasonMode.AUTO, nowMillis: Long = System.currentTimeMillis()): AtmosphereSnapshot {
        triggerAmbientWeatherRefreshIfNeeded()
        val tz = java.util.TimeZone.getTimeZone("GMT+7")
        val cal = Calendar.getInstance(tz).apply { timeInMillis = nowMillis }
        val dd = cal.get(Calendar.DAY_OF_MONTH)
        val mm = cal.get(Calendar.MONTH) + 1
        val yy = cal.get(Calendar.YEAR)
        val hh = cal.get(Calendar.HOUR_OF_DAY)
        val min = cal.get(Calendar.MINUTE)
        val phase = DayPhase.fromHourMinute(hh, min)
        val theme = getTheme(mode, cal)

        val dowVi = when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> "Thứ Hai"
            Calendar.TUESDAY -> "Thứ Ba"
            Calendar.WEDNESDAY -> "Thứ Tư"
            Calendar.THURSDAY -> "Thứ Năm"
            Calendar.FRIDAY -> "Thứ Sáu"
            Calendar.SATURDAY -> "Thứ Bảy"
            else -> "Chủ Nhật"
        }
        val clockHm = String.format(java.util.Locale.US, "%02d:%02d", hh, min)
        val solarDateVi = "$dowVi, $dd tháng $mm, $yy"

        val (lDay, lMonth) = convertSolar2Lunar(dd, mm, yy)
        val lunarYear = if (lMonth >= 11 && mm <= 3) yy - 1 else yy
        val canChiYear = canChiOfLunarYear(lunarYear)
        val lMonthName = LUNAR_MONTH_NAMES.getOrElse(lMonth.coerceIn(1, 12)) { lMonth.toString() }
        val lunarCanChiVi = "Âm lịch: ngày $lDay tháng $lMonthName năm $canChiYear"
        val lunarShortVi = "Âm lịch %02d/%02d · %s".format(java.util.Locale.US, lDay, lMonth, canChiYear)

        // Xác định cột mốc Lễ / Tết lớn sắp tới (ưu tiên Đếm ngược Tết Nguyên Đán từ tháng 11..tháng 2, sau đó Giỗ Tổ / 30-4 / Trung Thu / 2-9)
        val upcomingTetYear = if (lMonth >= 10 || mm >= 11) lunarYear + 1 else if (mm <= 2 && lMonth >= 11) lunarYear + 1 else yy + 1
        val tetSolar = findSolarDateOfLunar(1, 1, if (mm >= 3 && lMonth < 10) yy + 1 else if (mm >= 11) yy + 1 else yy)
            ?: findSolarDateOfLunar(1, 1, yy + 1)

        data class MilestoneSpec(
            val title: String,
            val targetMs: Long,
            val spanDays: Int,
            val leftSub: String,
            val rightSub: String,
            val kicker: String
        )

        val candidates = mutableListOf<MilestoneSpec>()
        if (tetSolar != null && tetSolar.timeInMillis > nowMillis - 3 * 86_400_000L) {
            val tetCanChi = canChiOfLunarYear(upcomingTetYear)
            val tetZodiac = zodiacViOfLunarYear(upcomingTetYear)
            val eveCal = (tetSolar.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -1) }
            val eveStr = "%02d/%02d".format(java.util.Locale.US, eveCal.get(Calendar.DAY_OF_MONTH), eveCal.get(Calendar.MONTH) + 1)
            val m1Dow = when (tetSolar.get(Calendar.DAY_OF_WEEK)) {
                Calendar.MONDAY -> "Thứ Hai"
                Calendar.TUESDAY -> "Thứ Ba"
                Calendar.WEDNESDAY -> "Thứ Tư"
                Calendar.THURSDAY -> "Thứ Năm"
                Calendar.FRIDAY -> "Thứ Sáu"
                Calendar.SATURDAY -> "Thứ Bảy"
                else -> "Chủ Nhật"
            }
            val m1Str = "%s, %02d/%02d/%d".format(
                java.util.Locale.US,
                m1Dow,
                tetSolar.get(Calendar.DAY_OF_MONTH),
                tetSolar.get(Calendar.MONTH) + 1,
                tetSolar.get(Calendar.YEAR)
            )
            candidates.add(
                MilestoneSpec(
                    title = "Đếm ngược đến Tết $tetCanChi",
                    targetMs = tetSolar.timeInMillis,
                    spanDays = 75,
                    leftSub = "Giao thừa: $eveStr",
                    rightSub = "Mùng 1: $m1Str",
                    kicker = "XUÂN ${tetCanChi.uppercase(java.util.Locale.ROOT)} ${tetSolar.get(Calendar.YEAR)} · ${tetZodiac.uppercase(java.util.Locale.ROOT)}"
                )
            )
        }
        findSolarDateOfLunar(10, 3, yy)?.takeIf { it.timeInMillis > nowMillis }?.let { gioTo ->
            val dStr = "%02d/%02d/%d".format(java.util.Locale.US, gioTo.get(Calendar.DAY_OF_MONTH), gioTo.get(Calendar.MONTH) + 1, yy)
            candidates.add(MilestoneSpec("Đếm ngược Giỗ Tổ Hùng Vương", gioTo.timeInMillis, 45, "Mùng 10/3 Âm lịch", "Dương lịch: $dStr", "MÙA XUÂN $yy · HƯỚNG VỀ ĐẤT TỔ"))
        }
        Calendar.getInstance(tz).apply { set(yy, Calendar.APRIL, 30, 0, 0, 0); set(Calendar.MILLISECOND, 0) }
            .takeIf { it.timeInMillis > nowMillis }?.let { d304 ->
                candidates.add(MilestoneSpec("Đếm ngược Đại Lễ 30/04", d304.timeInMillis, 40, "30/04 Thống Nhất", "01/05 Quốc Tế Lao Động", "MÙA HẠ $yy · NGÀY HỘI NON SÔNG"))
            }
        findSolarDateOfLunar(15, 8, yy)?.takeIf { it.timeInMillis > nowMillis }?.let { trungThu ->
            val dStr = "%02d/%02d/%d".format(java.util.Locale.US, trungThu.get(Calendar.DAY_OF_MONTH), trungThu.get(Calendar.MONTH) + 1, yy)
            candidates.add(MilestoneSpec("Đếm ngược Tết Trung Thu", trungThu.timeInMillis, 45, "Rằm tháng Tám (15/8 ÂL)", "Đêm hội Trăng Rằm: $dStr", "THU ĐOÀN VIÊN $yy · ĐÊM TRĂNG RẰM"))
        }
        Calendar.getInstance(tz).apply { set(yy, Calendar.SEPTEMBER, 2, 0, 0, 0); set(Calendar.MILLISECOND, 0) }
            .takeIf { it.timeInMillis > nowMillis }?.let { qk ->
                candidates.add(MilestoneSpec("Đếm ngược Quốc Khánh 02/09", qk.timeInMillis, 35, "Tết Độc Lập", "Thứ Năm · 02/09/$yy", "MÙA THU $yy · TẾT ĐỘC LẬP"))
            }

        // Từ 15/11 đến Tết Nguyên Đán: ưu tiên hiển thị Đếm ngược Tết Nguyên Đán (kèm nhắc Giáng Sinh 24/12 nếu trước 26/12)
        val chosen = if ((mm >= 11 || mm <= 2) && candidates.isNotEmpty() && candidates.first().title.contains("Tết ")) {
            val base = candidates.first()
            if (mm == 12 && dd <= 25) {
                val leftNoel = (25 - dd).coerceAtLeast(0)
                base.copy(leftSub = if (leftNoel == 0) "🎄 Giáng Sinh Hôm Nay!" else "🎄 Noel 25/12 (còn ${leftNoel}N) · ${base.leftSub}")
            } else base
        } else {
            candidates.minByOrNull { (it.targetMs - nowMillis).coerceAtLeast(0L) }
                ?: MilestoneSpec("Đếm ngược Năm Mới ${yy + 1}", nowMillis + 86_400_000L * 15, 30, "Chào Năm Mới", "01/01/${yy + 1}", "${theme.badgeText} · ${phase.labelVi.uppercase(java.util.Locale.ROOT)}")
        }

        val remainMs = (chosen.targetMs - nowMillis).coerceAtLeast(0L)
        val totalMinutes = remainMs / 60_000L
        val dLeft = totalMinutes / (24L * 60L)
        val hLeft = (totalMinutes % (24L * 60L)) / 60L
        val mLeft = totalMinutes % 60L
        val spanMs = chosen.spanDays.coerceAtLeast(7) * 86_400_000.0
        val progress = (1.0 - (remainMs.toDouble() / spanMs)).toFloat().coerceIn(0.08f, 1.0f)

        val dayOfYear = cal.get(Calendar.DAY_OF_YEAR)
        val quote = DAILY_QUOTES_VI[dayOfYear % DAILY_QUOTES_VI.size]

        val fallbackTemp = when (theme.effectiveSeason) {
            SeasonMode.WINTER -> "23°C"
            SeasonMode.SPRING -> "25°C"
            SeasonMode.SUMMER -> "30°C"
            else -> "26°C"
        }
        val fallbackCond = when (phase) {
            DayPhase.DAWN -> "Sương mai dịu mát"
            DayPhase.MORNING -> "Nắng nhẹ trong lành"
            DayPhase.AFTERNOON -> "Trời quang dịu nắng"
            DayPhase.SUNSET -> "Gió chiều mát mẻ"
            DayPhase.NIGHT -> "Đêm quang mát dịu"
        }
        val scenicLabel = when (theme.effectiveSeason) {
            SeasonMode.SPRING -> "${phase.labelVi} Xuân $canChiYear"
            SeasonMode.SUMMER -> "${phase.labelVi} Biển Hạ"
            SeasonMode.AUTUMN -> "${phase.labelVi} Thu Vàng"
            else -> if (mm == 12 && dd in 15..26) "${phase.labelVi} Giáng Sinh" else "${phase.labelVi} Mùa Đông"
        }
        val kicker = if (mm == 12 && dd in 15..26) {
            "GIÁNG SINH AN LÀNH · ${chosen.kicker}"
        } else {
            "${chosen.kicker} · ${phase.labelVi.uppercase(java.util.Locale.ROOT)}"
        }

        return AtmosphereSnapshot(
            kickerText = kicker,
            clockHm = clockHm,
            solarDateVi = solarDateVi,
            lunarCanChiVi = lunarCanChiVi,
            lunarShortVi = lunarShortVi,
            solarDayNumber = dd.toString(),
            dayOfWeekVi = dowVi,
            solarMonthNumber = mm,
            greetingVi = phase.greetingVi,
            dailyQuoteVi = "“$quote”",
            countdownTitle = chosen.title,
            countdownDays = String.format(java.util.Locale.US, "%02d", dLeft),
            countdownHours = String.format(java.util.Locale.US, "%02d", hLeft),
            countdownMinutes = String.format(java.util.Locale.US, "%02d", mLeft),
            countdownProgress = progress,
            countdownLeftSub = chosen.leftSub,
            countdownRightSub = chosen.rightSub,
            weatherTempC = cachedWeatherTemp ?: fallbackTemp,
            weatherDetailVi = cachedWeatherDetail ?: fallbackCond,
            weatherCityVi = cachedWeatherCity,
            scenicLabelVi = scenicLabel
        )
    }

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
        val phase = DayPhase.fromHourMinute(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        val isDaylight = phase == DayPhase.DAWN || phase == DayPhase.MORNING || phase == DayPhase.AFTERNOON

        return when (active) {
            SeasonMode.SPRING -> ThemeSpec(
                effectiveSeason = SeasonMode.SPRING,
                badgeText = if (isTet) "🧧 TẾT" else "🌸 MÙA XUÂN",
                accentHex = 0xFFFACC15L,
                topBgHex = if (isDaylight) 0xFF2B1018L else if (phase == DayPhase.SUNSET) 0xFF2A111EL else 0xFF1F090EL,
                midBgHex = if (isDaylight) 0xFF190C14L else 0xFF12070BL,
                bottomBgHex = 0xFF0A060AL,
                particleKind = ParticleKind.BLOSSOM,
                dayPhase = phase
            )
            SeasonMode.SUMMER -> ThemeSpec(
                effectiveSeason = SeasonMode.SUMMER,
                badgeText = "☀️ MÙA HẠ",
                accentHex = if (phase == DayPhase.SUNSET) 0xFFFBBF24L else 0xFF38BDF8L,
                topBgHex = if (isDaylight) 0xFF0A263CL else if (phase == DayPhase.SUNSET) 0xFF1D1532L else 0xFF071929L,
                midBgHex = if (isDaylight) 0xFF0A1828L else 0xFF08121EL,
                bottomBgHex = 0xFF090C14L,
                particleKind = ParticleKind.SUN_MOTE,
                dayPhase = phase
            )
            SeasonMode.AUTUMN -> ThemeSpec(
                effectiveSeason = SeasonMode.AUTUMN,
                badgeText = if (isMidAutumn) "🏮 TRUNG THU" else "🍂 MÙA THU",
                accentHex = 0xFFF59E0BL,
                topBgHex = if (isDaylight) 0xFF27170AL else if (phase == DayPhase.SUNSET) 0xFF291311L else 0xFF1D1008L,
                midBgHex = 0xFF130B0CL,
                bottomBgHex = 0xFF0B0812L,
                particleKind = ParticleKind.LEAF,
                dayPhase = phase
            )
            else -> ThemeSpec(
                effectiveSeason = SeasonMode.WINTER,
                badgeText = if (isNoel) "🎄 GIÁNG SINH" else "❄️ MÙA ĐÔNG",
                accentHex = if (isNoel) 0xFFFB7185L else 0xFF7DD3FCL,
                topBgHex = if (isDaylight) 0xFF0E233BL else if (phase == DayPhase.SUNSET) 0xFF171832L else 0xFF081628L,
                midBgHex = if (isDaylight) 0xFF0B1728L else 0xFF09111FL,
                bottomBgHex = 0xFF080A12L,
                particleKind = ParticleKind.SNOW,
                dayPhase = phase
            )
        }
    }
}
