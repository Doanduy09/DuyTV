package com.duytv.launcher.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChannelLogoResolverTest {

    @Test
    fun allLauncherChannelsResolveToBundledPngAssets() {
        val cases = listOf(
            "vtv1_hd" to "VTV1 HD" to "vtv1",
            "vtv2_hd" to "VTV2 HD" to "vtv2",
            "vtv3_hd" to "VTV3 HD" to "vtv3",
            "vtv4_hd" to "VTV4 HD" to "vtv4",
            "vtv5_hd" to "VTV5 HD" to "vtv5",
            "vtv7_hd" to "VTV7 HD" to "vtv7",
            "vtv8_hd" to "VTV8 HD" to "vtv8",
            "vtv9_hd" to "VTV9 HD" to "vtv9",
            "thvl1_hd" to "THVL1 HD" to "thvl1",
            "thvl2_hd" to "THVL2 HD" to "thvl2",
            "thvl3_hd" to "THVL3 HD" to "thvl3",
            "thvl4_hd" to "THVL4 HD" to "thvl4",
            "htv7_hd" to "HTV7 HD" to "htv7",
            "htv9_hd" to "HTV9 HD" to "htv9",
            "antv_hd" to "ANTV HD" to "antv",
            "qpvn_hd" to "QPVN HD" to "qpvn",
            "hanoi1_hd" to "Hà Nội 1 HD" to "hanoi1",
            "đồng_tháp_1_hd" to "Đồng Tháp 1 HD" to "dongthap",
            "đà_nẵng_1_hd" to "Đà Nẵng 1 HD" to "danang1",
            "cần_thơ_hd" to "Cần Thơ HD" to "cantho",
            "angiang_sd_fpt" to "An Giang TV" to "angiang"
        )

        val assetsDir = File("src/main/assets/logos")
        assertTrue("Missing launcher/src/main/assets/logos", assetsDir.isDirectory)

        for ((idAndName, slug) in cases) {
            val (id, name) = idAndName
            val resolved = ChannelLogoResolver.resolveEffectiveLogo(id, name, "https://i.imgur.com/uGz8x2M.png")
            assertEquals("file:///android_asset/logos/$slug.png", resolved)
            val png = File(assetsDir, "$slug.png")
            assertTrue("Missing launcher logo PNG: ${png.path}", png.isFile && png.length() > 500)
        }
    }

    @Test
    fun rejectsImgurRemovedPlaceholder() {
        assertTrue(ChannelLogoResolver.isImgurRemovedPlaceholder(161, 81))
        assertEquals("", ChannelLogoResolver.resolveEffectiveLogo("x", "Unknown", "https://i.imgur.com/uGz8x2M.png"))
    }
}
