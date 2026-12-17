package com.duytv.launcher.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartWallpaperEngineLabTest {

    @Test
    fun builtinCatalog_hasAll5CollectionsAnd40HttpsWallpapers() {
        val required = listOf("spring_tet", "summer", "autumn", "winter_xmas", "night_ambient")
        for (key in required) {
            val list = SmartWallpaperEngine.BUILTIN_CATALOG[key].orEmpty()
            assertEquals("Collection $key must have 8 curated wallpapers", 8, list.size)
            for (wp in list) {
                assertTrue("URL must be HTTPS: ${wp.url}", wp.url.startsWith("https://"))
                assertTrue("Title must not be blank", wp.title.isNotBlank())
                assertEquals(key, wp.seasonKey)
            }
        }
        val total = SmartWallpaperEngine.BUILTIN_CATALOG.values.sumOf { it.size }
        assertEquals(40, total)
    }

    @Test
    fun resolveActivePlaylist_selectsExactSeasonDuringDaytime() {
        val springDay = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.SPRING, hourOfDay = 10)
        assertEquals(8, springDay.size)
        assertTrue(springDay.all { it.seasonKey == "spring_tet" })

        val summerDay = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.SUMMER, hourOfDay = 14)
        assertEquals(8, summerDay.size)
        assertTrue(summerDay.all { it.seasonKey == "summer" })

        val autumnDay = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.AUTUMN, hourOfDay = 16)
        assertEquals(8, autumnDay.size)
        assertTrue(autumnDay.all { it.seasonKey == "autumn" })

        val winterDay = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.WINTER, hourOfDay = 19)
        assertEquals(8, winterDay.size)
        assertTrue(winterDay.all { it.seasonKey == "winter_xmas" })
    }

    @Test
    fun resolveActivePlaylist_blendsNightAmbientBetween21And05() {
        val lateNight = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.WINTER, hourOfDay = 22)
        assertEquals(16, lateNight.size)
        assertTrue(lateNight.any { it.seasonKey == "winter_xmas" })
        assertTrue(lateNight.any { it.seasonKey == "night_ambient" })
        // Interleaved: seasonal first, night second
        assertEquals("winter_xmas", lateNight[0].seasonKey)
        assertEquals("night_ambient", lateNight[1].seasonKey)

        val earlyMorning = SmartWallpaperEngine.resolveActivePlaylist(LunarCalendar.SeasonMode.SPRING, hourOfDay = 3)
        assertEquals(16, earlyMorning.size)
        assertEquals("spring_tet", earlyMorning[0].seasonKey)
        assertEquals("night_ambient", earlyMorning[1].seasonKey)
    }

    @Test
    fun parseBingDailyJson_handlesRelativeUrlsAndStripsCopyrightSafely() {
        val bingJson = """
            {
              "images": [
                {
                  "startdate": "20261217",
                  "urlbase": "/th?id=OHR.TadamiLineTrain_EN-US7961115982",
                  "title": "Taking the scenic route",
                  "copyright": "Tadami Line in winter (© Photographer/Getty)"
                },
                {
                  "startdate": "20261216",
                  "urlbase": "/th?id=OHR.Pokljuka_EN-US7749486814",
                  "title": "Info",
                  "copyright": "Pokljuka Plateau, Slovenia (© Author/Alamy)"
                }
              ]
            }
        """.trimIndent()
        val parsed = SmartWallpaperEngine.parseBingDailyJson(bingJson)
        assertEquals(2, parsed.size)
        assertEquals("https://www.bing.com/th?id=OHR.TadamiLineTrain_EN-US7961115982_1920x1080.jpg", parsed[0].url)
        assertEquals("Bing Hôm Nay · Taking the scenic route", parsed[0].title)
        assertEquals("Bing Hôm Nay · Pokljuka Plateau, Slovenia", parsed[1].title)
        assertFalse(parsed[1].title.contains("©"))

        assertTrue(SmartWallpaperEngine.parseBingDailyJson("{bad json").isEmpty())
    }

    @Test
    fun smartMixAndDailyBingModes_andDeterministicDailyIndexWorkSafely() {
        val bing = listOf(
            SmartWallpaperItem("b1", "Bing Day 1", "https://www.bing.com/a.jpg", "daily_bing"),
            SmartWallpaperItem("b2", "Bing Day 2", "https://www.bing.com/b.jpg", "daily_bing")
        )
        val dailyOnly = SmartWallpaperEngine.resolveActivePlaylist(
            effectiveSeason = LunarCalendar.SeasonMode.WINTER,
            hourOfDay = 12,
            sourceMode = WallpaperSourceMode.DAILY_BING,
            dailyBingItems = bing
        )
        assertEquals(2, dailyOnly.size)
        assertEquals("b1", dailyOnly[0].id)

        val smartMix = SmartWallpaperEngine.resolveActivePlaylist(
            effectiveSeason = LunarCalendar.SeasonMode.WINTER,
            hourOfDay = 12,
            sourceMode = WallpaperSourceMode.SMART_MIX,
            dailyBingItems = bing
        )
        assertEquals("b1", smartMix[0].id)
        assertEquals("winter_xmas", smartMix[1].seasonKey)
        assertEquals("b2", smartMix[2].id)

        // Deterministic daily rollover + zero divide-by-zero protection
        assertEquals(0, SmartWallpaperEngine.selectDeterministicDailyIndex(2026, 351, 0))
        assertEquals(0, SmartWallpaperEngine.selectDeterministicDailyIndex(2026, 351, 8, WallpaperSourceMode.DAILY_BING))
        val dayA = SmartWallpaperEngine.selectDeterministicDailyIndex(2026, 351, 10, WallpaperSourceMode.SMART_MIX)
        val dayB = SmartWallpaperEngine.selectDeterministicDailyIndex(2026, 352, 10, WallpaperSourceMode.SMART_MIX)
        assertTrue(dayA in 0..9 && dayB in 0..9 && dayA != dayB)
    }

    @Test
    fun parseCatalogJson_filtersNonHttpsAndHandlesCorruptJsonSafely() {
        val validJson = """
            {
              "daily_bing": [
                {"id": "b1", "title": "Bing Today", "url": "https://www.bing.com/today.jpg"}
              ],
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
        assertEquals(1, parsed["daily_bing"]?.size)
        assertEquals(1, parsed["spring_tet"]?.size)
        assertEquals("x1", parsed["spring_tet"]?.first()?.id)
        assertEquals(1, parsed["summer"]?.size)

        val broken = SmartWallpaperEngine.parseCatalogJson("{corrupt json!!!")
        assertTrue(broken.isEmpty())
    }

    @Test
    fun rotateIntervalAndSourceMode_cycleCleanlyAndDefaultSafely() {
        assertEquals(WallpaperRotateInterval.THREE_MIN, WallpaperRotateInterval.fromKey(null))
        assertEquals(WallpaperRotateInterval.THREE_MIN, WallpaperRotateInterval.fromKey("unknown"))
        assertEquals(WallpaperRotateInterval.DAILY, WallpaperRotateInterval.fromKey("daily"))
        assertEquals(WallpaperRotateInterval.ONE_MIN, WallpaperRotateInterval.DAILY.next())
        assertEquals(WallpaperRotateInterval.THREE_MIN, WallpaperRotateInterval.ONE_MIN.next())
        assertEquals(WallpaperRotateInterval.TEN_MIN, WallpaperRotateInterval.THREE_MIN.next())
        assertEquals(WallpaperRotateInterval.OFF, WallpaperRotateInterval.TEN_MIN.next())
        assertEquals(WallpaperRotateInterval.DAILY, WallpaperRotateInterval.OFF.next())
        assertFalse(WallpaperRotateInterval.OFF.intervalMs > 0L)

        assertEquals(WallpaperSourceMode.SMART_MIX, WallpaperSourceMode.fromKey(null))
        assertEquals(WallpaperSourceMode.DAILY_BING, WallpaperSourceMode.SMART_MIX.next())
        assertEquals(WallpaperSourceMode.SEASONAL_AUTO, WallpaperSourceMode.DAILY_BING.next())
        assertEquals(WallpaperSourceMode.SMART_MIX, WallpaperSourceMode.SEASONAL_AUTO.next())
    }
}
