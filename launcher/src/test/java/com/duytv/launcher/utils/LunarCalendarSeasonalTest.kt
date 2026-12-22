package com.duytv.launcher.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

class LunarCalendarSeasonalTest {

    @Test
    fun `test seasonal theme detection for winter christmas spring summer autumn and off`() {
        val xmas = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 24) }
        val winterTheme = LunarCalendar.getSeasonalTheme(LunarCalendar.SeasonMode.AUTO, xmas)
        assertEquals(LunarCalendar.SeasonMode.WINTER, winterTheme.effectiveSeason)
        assertEquals("🎄 GIÁNG SINH", winterTheme.badgeText)
        assertEquals(LunarCalendar.SeasonalParticleKind.SNOW, winterTheme.particleKind)

        val summer = Calendar.getInstance().apply { set(2026, Calendar.JUNE, 15) }
        val summerTheme = LunarCalendar.getSeasonalTheme(LunarCalendar.SeasonMode.AUTO, summer)
        assertEquals(LunarCalendar.SeasonMode.SUMMER, summerTheme.effectiveSeason)
        assertEquals(LunarCalendar.SeasonalParticleKind.SUN_MOTE, summerTheme.particleKind)

        val springManual = LunarCalendar.getSeasonalTheme(LunarCalendar.SeasonMode.SPRING, xmas)
        assertEquals(LunarCalendar.SeasonMode.SPRING, springManual.effectiveSeason)
        assertEquals(LunarCalendar.SeasonalParticleKind.BLOSSOM, springManual.particleKind)

        val autumnManual = LunarCalendar.getSeasonalTheme(LunarCalendar.SeasonMode.AUTUMN, xmas)
        assertEquals(LunarCalendar.SeasonMode.AUTUMN, autumnManual.effectiveSeason)
        assertEquals(LunarCalendar.SeasonalParticleKind.LEAF, autumnManual.particleKind)

        val off = LunarCalendar.getSeasonalTheme(LunarCalendar.SeasonMode.OFF, xmas)
        assertEquals(LunarCalendar.SeasonMode.OFF, off.effectiveSeason)
        assertEquals(LunarCalendar.SeasonalParticleKind.NONE, off.particleKind)
        assertNull(off.greetingHint)
        assertNotNull(winterTheme.greetingHint)
    }

    @Test
    fun `test upcoming holidays countdown from dec 22 2026`() {
        val dec22 = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 22) }
        val upcoming = LunarCalendar.getUpcomingHolidays(dec22, limit = 3)
        assertEquals(3, upcoming.size)
        assertEquals("NOEL", upcoming[0].label)
        assertEquals(3, upcoming[0].daysRemaining)
        assertEquals("TẾT DƯƠNG LỊCH", upcoming[1].label)
        assertEquals(10, upcoming[1].daysRemaining)
        assertEquals("TẾT ÂM LỊCH", upcoming[2].label)
        assertEquals(46, upcoming[2].daysRemaining)
    }

    @Test
    fun `test leap month conversion accuracy for mid autumn 2025`() {
        // Trung thu 2025 (15/08 Am lich) falls on 06/10/2025 Duong lich after leap month 6
        val (lDay, lMonth) = LunarCalendar.convertSolar2Lunar(6, 10, 2025)
        assertEquals(15, lDay)
        assertEquals(8, lMonth)
    }
}
