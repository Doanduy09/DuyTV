package com.duytv.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ChannelLogoResolverTest {

    @Test
    fun allOfficialChannelsResolveToExistingBundledPngs() {
        val sampleChannels = listOf(
            "vtv1_hd" to "VTV1 HD" to "vtv1",
            "vtv2_hd" to "VTV2 HD" to "vtv2",
            "vtv3_hd" to "VTV3 HD" to "vtv3",
            "vtv4_hd" to "VTV4 HD" to "vtv4",
            "vtv5_tnb" to "VTV5 Tây Nam Bộ" to "vtv5",
            "vtv6_hd" to "VTV6 HD (VTV Cần Thơ)" to "vtv6",
            "vtv7_hd" to "VTV7 HD" to "vtv7",
            "vtv8_hd" to "VTV8 HD" to "vtv8",
            "vtv9_hd" to "VTV9 HD" to "vtv9",
            "thvl1_hd" to "THVL1 HD" to "thvl1",
            "thvl2_hd" to "THVL2 HD" to "thvl2",
            "thvl3_hd" to "THVL3 HD" to "thvl3",
            "thvl4_hd" to "THVL4 HD" to "thvl4",
            "htv1_hd_fpt" to "HTV1 HD - Thông Tin Công Cộng" to "htv1",
            "htv2_hd_fpt" to "HTV2 HD - Vie Channel" to "htv2",
            "htv3_sd_fpt" to "HTV3 - Thiếu Nhi & Gia Đình" to "htv3",
            "htv7_hd_fpt" to "HTV7 HD - Giải Trí Đặc Sắc" to "htv7",
            "htv9_hd_fpt" to "HTV9 HD - Tin Tức & Thời Sự" to "htv9",
            "antv_hd" to "ANTV HD" to "antv",
            "qpvn_hd" to "QPVN HD" to "qpvn",
            "hanoi1_hd" to "Hà Nội 1 HD" to "hanoi1",
            "hanoi2_hd_prime" to "Hà Nội 2 HD" to "hanoi2",
            "đồng_tháp_1_hd" to "Đồng Tháp 1 HD" to "dongthap",
            "đà_nẵng_1_hd" to "Đà Nẵng 1 HD" to "danang1",
            "cần_thơ_hd" to "Cần Thơ HD" to "cantho",
            "angiang_sd_fpt" to "An Giang TV" to "angiang",
            "camau_hd_cdn" to "Cà Mau TV (CTV)" to "camau",
            "nghean_tv_cdn" to "Nghệ An TV (NTV)" to "nghean",
            "thainguyen_tv_cdn" to "Thái Nguyên TV (TNTV)" to "thainguyen",
            "tayninh_tv_cdn" to "Tây Ninh TV (TTV11)" to "tayninh",
            "langson_tv_cdn" to "Lạng Sơn TV" to "langson",
            "bacninh_tv_cdn" to "Bắc Ninh TV (BTV)" to "bacninh",
            "hue_tv_cdn" to "Huế TRT" to "hue",
            "sctv2_hd" to "SCTV2 HD - AMC Giải Trí" to "sctv2",
            "sctv3_hd" to "SCTV3 HD - SeeTV Thiếu Nhi" to "sctv3",
            "sctv4_hd" to "SCTV4 HD - Giải Trí Tổng Hợp" to "sctv4",
            "sctv6_hd" to "SCTV6 HD - FIM360 Phim Truyện" to "sctv6",
            "sctv7_hd" to "SCTV7 HD - Sân Khấu & Văn Nghệ" to "sctv7",
            "sctv9_hd" to "SCTV9 HD - Phim Châu Á TVB" to "sctv9",
            "sctv11_hd" to "SCTV11 HD - TVSTAR Văn Hóa" to "sctv11",
            "sctv12_hd" to "SCTV12 HD - Du Lịch & Khám Phá" to "sctv12",
            "sctv13_hd" to "SCTV13 HD - LadyTV Gia Đình" to "sctv13",
            "sctv14_hd" to "SCTV14 HD - Phim Việt" to "sctv14",
            "sctv16_hd" to "SCTV16 HD - Phim Nước Ngoài" to "sctv16",
            "sctv18_hd" to "SCTV18 HD - Giải Trí Tổng Hợp" to "sctv18",
            "sctv19_hd" to "SCTV19 HD - Channel T Thời Trang" to "sctv19",
            "sctv20_hd" to "SCTV20 HD - iTV Âm Nhạc" to "sctv20",
            "sctvpth_hd" to "SCTV Phim Tổng Hợp HD" to "sctvpth"
        )

        val appAssetsDir = File("src/main/assets/logos")
        assertTrue("Missing app/src/main/assets/logos directory", appAssetsDir.isDirectory)

        for ((idAndName, expectedSlug) in sampleChannels) {
            val (id, name) = idAndName
            assertEquals("Slug mismatch for $name", expectedSlug, ChannelLogoResolver.resolveSlug(id, name))
            assertEquals("Name-only slug mismatch for $name", expectedSlug, ChannelLogoResolver.resolveSlug(null, name))
            val uri = ChannelLogoResolver.resolveBundledLogoUri(id, name)
            assertEquals("file:///android_asset/logos/$expectedSlug.png", uri)
            val pngFile = File(appAssetsDir, "$expectedSlug.png")
            assertTrue("Missing bundled PNG: ${pngFile.path}", pngFile.isFile && pngFile.length() > 500)
        }
    }

    @Test
    fun avoidsFalsePositiveSlugCollisions() {
        assertNull(ChannelLogoResolver.resolveSlug("vtv10", "VTV10 HD"))
        assertNull(ChannelLogoResolver.resolveSlug("htvc_phim", "HTVC Phim"))
        assertNull(ChannelLogoResolver.resolveSlug("trt_world", "TRT World"))
        assertNull(ChannelLogoResolver.resolveSlug("sctv15_hd", "SCTV15 HD"))
        assertEquals("sctv2", ChannelLogoResolver.resolveSlug("sctv2_hd", "SCTV2 SD (720p)"))
        assertEquals("sctv20", ChannelLogoResolver.resolveSlug("sctv20_hd", "SCTV20 HD"))
    }

    @Test
    fun rejectsBrokenImgurUrlsAndRemovedPlaceholderDimensions() {
        assertTrue(ChannelLogoResolver.isBrokenPlaceholderUrl("https://i.imgur.com/uGz8x2M.png"))
        assertTrue(ChannelLogoResolver.isBrokenPlaceholderUrl("https://i.imgur.com/removed.png"))
        assertTrue(ChannelLogoResolver.isBrokenPlaceholderUrl("https://upload.wikimedia.org/foo.png"))
        assertTrue(ChannelLogoResolver.isBrokenPlaceholderUrl(""))
        assertFalse(ChannelLogoResolver.isBrokenPlaceholderUrl("https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/logos/vtv2.png"))

        assertTrue(ChannelLogoResolver.isImgurRemovedPlaceholder(161, 81))
        assertTrue(ChannelLogoResolver.isImgurRemovedPlaceholder(0, 0))
        assertFalse(ChannelLogoResolver.isImgurRemovedPlaceholder(240, 83))

        // Remote dead Imgur URL for unknown channel returns null (triggers crisp Broadcast Badge)
        assertNull(ChannelLogoResolver.resolveEffectiveLogo("unknown_ch", "Unknown TV", "https://i.imgur.com/uGz8x2M.png"))
        // Known channel ALWAYS upgrades to 0ms bundled asset even if remote M3U has dead Imgur link
        val resolved = ChannelLogoResolver.resolveEffectiveLogo("vtv2_hd", "VTV2 HD", "https://i.imgur.com/uGz8x2M.png")
        assertNotNull(resolved)
        assertEquals("file:///android_asset/logos/vtv2.png", resolved)
    }
}
