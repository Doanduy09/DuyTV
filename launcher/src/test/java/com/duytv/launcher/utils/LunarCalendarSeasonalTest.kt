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
}
