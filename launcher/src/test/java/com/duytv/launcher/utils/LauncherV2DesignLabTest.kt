package com.duytv.launcher.utils

import com.duytv.launcher.data.AppItem
import com.duytv.launcher.data.LauncherMatchItem
import com.duytv.launcher.ui.TvChannelItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherV2DesignLabTest {

    @Test
    fun `lab test 3 LauncherLayoutModes cycle cleanly and recover safely from unknown preference`() {
        assertEquals(LauncherLayoutMode.CINEMA_GLASS, LauncherLayoutMode.fromKey(null))
        assertEquals(LauncherLayoutMode.CINEMA_GLASS, LauncherLayoutMode.fromKey("invalid_mode"))
        assertEquals(LauncherLayoutMode.ZEN_GALLERY, LauncherLayoutMode.CINEMA_GLASS.next())
        assertEquals(LauncherLayoutMode.FAMILY_SENIOR, LauncherLayoutMode.ZEN_GALLERY.next())
        assertEquals(LauncherLayoutMode.CINEMA_GLASS, LauncherLayoutMode.FAMILY_SENIOR.next())
        assertEquals(LauncherLayoutMode.ZEN_GALLERY, LauncherLayoutMode.fromKey("zen_gallery"))
        assertEquals(LauncherLayoutMode.FAMILY_SENIOR, LauncherLayoutMode.fromKey("family_senior"))
    }

    @Test
    fun `lab test SystemJunkAppFilter hides Casper and Sharp factory junk while protecting living-room apps`() {
        // Real junk apps seen on Casper ATV R1 & Sharp Aquos screenshots MUST be hidden by default
        assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.google.android.tv.remote.service", "Android TV Remote Service"))
        assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.realtek.engmenu", "EngMenu"))
        assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.vendor.unknown", "EngMenu"))
        assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.android.gallery3d", "Thư viện"))
        assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.mediatek.ui", "MTK UI"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("jp.co.sharp.av.android.tvcore", "TV Core"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("jp.co.sharp.av.android.aquostvappasia", "AQUOS TV"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.nvidia.shieldbeta", "SHIELD Beta"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.nvidia.remotelocator", "Locate Remote"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.nvidia.inputviewer", "Input Viewer"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.google.android.music", "Play Music"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.google.android.videos", "Play Movies"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.artemis.helper", "Artemis Helper"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("vn.duytv.r1cast", "R1 Cast"))
    assertTrue(SystemJunkAppFilter.isJunkSystemApp("com.google.android.katniss", "Google"))

        // Legitimate entertainment & essential TV apps MUST NEVER be hidden
        assertFalse(SystemJunkAppFilter.isJunkSystemApp("com.duytv.app", "DuyTV"))
        assertFalse(SystemJunkAppFilter.isJunkSystemApp("com.google.android.youtube.tv", "YouTube"))
        assertFalse(SystemJunkAppFilter.isJunkSystemApp("com.liskovsoft.videomanager", "SmartTube"))
        assertFalse(SystemJunkAppFilter.isJunkSystemApp("com.netflix.ninja", "Netflix"))
        assertFalse(SystemJunkAppFilter.isJunkSystemApp("com.spotify.tv.android", "Spotify"))
        assertFalse(SystemJunkAppFilter.isJunkSystemApp("com.android.tv.settings", "Cài Đặt"))
        assertFalse(SystemJunkAppFilter.isJunkSystemApp("com.fptplay.activity", "FPT Play"))
    }

    @Test
    fun `lab test AmbientSpotlightSpec resolves Monet Dynamic Glow for Channels, Football and Apps`() {
        val vtv1 = TvChannelItem("vtv1_hd", "VTV1 HD", "", "https://a/vtv1.m3u8", "VTV Quốc Gia", listOf("https://b/vtv1.m3u8"))
        val sctv9 = TvChannelItem("sctv9_hd", "SCTV9 HD", "", "https://a/sctv9.m3u8", "Truyền Hình SCTV")
        val vtvSpot = LauncherDesignEngine.resolveChannelSpotlight(vtv1, 0)
        val sctvSpot = LauncherDesignEngine.resolveChannelSpotlight(sctv9, 5)

        assertEquals(0x66DC2626L, vtvSpot.glowColorHex)
        assertTrue(vtvSpot.isLivePulse)
        assertTrue(vtvSpot.subtitle.contains("2 luồng"))
        assertEquals(0x66D97706L, sctvSpot.glowColorHex)
        assertTrue(sctvSpot.eyebrow.contains("#6"))

        val nowMs = System.currentTimeMillis()
        val liveMatch = LauncherMatchItem(
            id = "m1",
            homeTeam = "Việt Nam",
            awayTeam = "Thái Lan",
            kickoffTime = "20:00",
            tournament = "AFF Cup",
            logoUrl = null,
            streamUrl = "https://a/live.m3u8",
            backupUrls = listOf("https://b/live.m3u8"),
            commentator = "Kho Gà TV",
            kickoffEpochMs = nowMs - 20 * 60_000L
        )
        val matchSpot = LauncherDesignEngine.resolveMatchSpotlight(liveMatch)
        assertTrue(matchSpot.isLivePulse)
        assertTrue(matchSpot.headline.contains("Việt Nam"))
        assertTrue(matchSpot.subtitle.contains("2 server"))

        val duytvApp = AppItem(id = "com.duytv.app", packageName = "com.duytv.app", label = "DuyTV", customBadge = "4K CINEMA")
        val appSpot = LauncherDesignEngine.resolveAppSpotlight(duytvApp)
        assertEquals(0x66E50914L, appSpot.glowColorHex)
        assertTrue(appSpot.eyebrow.contains("4K CINEMA"))
        assertFalse(appSpot.isLivePulse)
    }

    @Test
    fun `lab test selectFamilyChannels prioritizes VTV1, SCTV Phim, VTV3 and SCTV9`() {
        val all = listOf(
            TvChannelItem("c1", "An Giang TV", "", "https://a/1", "Tỉnh"),
            TvChannelItem("c2", "SCTV9 HD", "", "https://a/2", "SCTV"),
            TvChannelItem("c3", "VTV3 HD", "", "https://a/3", "VTV"),
            TvChannelItem("c4", "SCTV Phim Tổng Hợp HD", "", "https://a/4", "SCTV"),
            TvChannelItem("c5", "VTV1 HD", "", "https://a/5", "VTV"),
            TvChannelItem("c6", "HTV7 HD", "", "https://a/6", "HTV")
        )
        val fam = LauncherDesignEngine.selectFamilyChannels(all)
        assertEquals(4, fam.size)
        assertEquals("VTV1 HD", fam[0].name)
        assertEquals("SCTV Phim Tổng Hợp HD", fam[1].name)
        assertEquals("VTV3 HD", fam[2].name)
        assertEquals("SCTV9 HD", fam[3].name)
    }
}
