package com.duytv.launcher.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartWallpaperEngineLabTest {

    @Test
    fun builtinCatalog_hasAll5CollectionsAnd20HttpsWallpapers() {
        val required = listOf("spring_tet", "summer", "autumn", "winter_xmas", "night_ambient")
        for (key in required) {
            val list = SmartWallpaperEngine.BUILTIN_CATALOG[key].orEmpty()
            assertEquals("Collection $key must have 4 wallpapers", 4, list.size)
            for (wp in list) {
                assertTrue("URL must be HTTPS: ${wp.url}", wp.url.startsWith("https://"))
                assertTrue("Title must not be blank", wp.title.isNotBlank())
                assertEquals(key, wp.seasonKey)
            }
        }
        val total = SmartWallpaperEngine.BUILTIN_CATALOG.values.sumOf { it.size }
        assertEquals(20, total)
    }

    @Test
    fun resolveActivePlaylist_selectsExactSeasonDuringDaytime() {
        val springDay = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.SPRING, hourOfDay = 10)
        assertEquals(4, springDay.size)
        assertTrue(springDay.all { it.seasonKey == "spring_tet" })

        val summerDay = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.SUMMER, hourOfDay = 14)
        assertEquals(4, summerDay.size)
        assertTrue(summerDay.all { it.seasonKey == "summer" })

        val autumnDay = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.AUTUMN, hourOfDay = 16)
        assertEquals(4, autumnDay.size)
        assertTrue(autumnDay.all { it.seasonKey == "autumn" })

        val winterDay = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.WINTER, hourOfDay = 19)
        assertEquals(4, winterDay.size)
        assertTrue(winterDay.all { it.seasonKey == "winter_xmas" })
    }

    @Test
    fun resolveActivePlaylist_blendsNightAmbientBetween21And05() {
        val lateNight = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.WINTER, hourOfDay = 22)
        assertEquals(8, lateNight.size)
        assertTrue(lateNight.any { it.seasonKey == "winter_xmas" })
        assertTrue(lateNight.any { it.seasonKey == "night_ambient" })
        // Interleaved: seasonal first, night second
        assertEquals("winter_xmas", lateNight[0].seasonKey)
        assertEquals("night_ambient", lateNight[1].seasonKey)

        val earlyMorning = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.SPRING, hourOfDay = 3)
        assertEquals(8, earlyMorning.size)
        assertEquals("spring_tet", earlyMorning[0].seasonKey)
        assertEquals("night_ambient", earlyMorning[1].seasonKey)
    }

    @Test
    fun parseCatalogJson_filtersNonHttpsAndHandlesCorruptJsonSafely() {
        val validJson = """
            {
              "spring_tet": [
                {"id": "x1", "title": "Hoa Đào", "url": "https://example.com/a.jpg"},
                {"id": "bad", "title": "HTTP insecure", "url": "http://example.com/b.jpg"}
              ],
              "summer": [
                {"id": "s1", "title": "Hạ Long", "url": "https://example.com/c.jpg"}
              ]
            }
        """.trimIndent()
        val parsed = SmartWallpaperEngine.parseCatalogJson(validJson)
        assertEquals(1, parsed["spring_tet"]?.size)
        assertEquals("x1", parsed["spring_tet"]?.first()?.id)
        assertEquals(1, parsed["summer"]?.size)

        val broken = SmartWallpaperEngine.parseCatalogJson("{corrupt json!!!")
        assertTrue(broken.isEmpty())
    }

    @Test
    fun rotateInterval_cyclesCleanlyAndDefaultsToThreeMin() {
        assertEquals(WallpaperRotateInterval.THREE_MIN, WallpaperRotateInterval.fromKey(null))
        assertEquals(WallpaperRotateInterval.THREE_MIN, WallpaperRotateInterval.fromKey("unknown"))
        assertEquals(WallpaperRotateInterval.ONE_MIN, WallpaperRotateInterval.fromKey("1m"))
        assertEquals(WallpaperRotateInterval.THREE_MIN, WallpaperRotateInterval.ONE_MIN.next())
        assertEquals(WallpaperRotateInterval.TEN_MIN, WallpaperRotateInterval.THREE_MIN.next())
        assertEquals(WallpaperRotateInterval.OFF, WallpaperRotateInterval.TEN_MIN.next())
        assertEquals(WallpaperRotateInterval.ONE_MIN, WallpaperRotateInterval.OFF.next())
        assertFalse(WallpaperRotateInterval.OFF.intervalMs > 0L)
    }
}
