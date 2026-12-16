package com.duytv.launcher.utils

import java.text.Normalizer

// [VERIFIED-GOLDEN: launcher-channel-logo-resolver | 2026-12-16 | DO NOT MODIFY UNLESS TARGETED]
object ChannelLogoResolver {
    private const val ASSET_PREFIX = "file:///android_asset/logos/"

    private val DEAD_IMGUR_IDS = setOf(
        "removed.png",
        "8qdy2kh", "ugz8x2m", "3n4w1by", "4n3ylzg", "5o4wmzh",
        "7p5wnzi", "8q6wozj", "9r7wpzk", "8t4q4py", "8m2qnpe",
        "39xkju9", "u8cw2xj", "h1tn9qp", "d1nw8xk", "ctnw7xl"
    )

    private val NON_ALNUM = Regex("[^a-z0-9]+")
    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val SCTV_NUM_REGEX = Regex("sctv(\\d{1,2})(?:$|[^0-9])")
    private val SCTV_BUNDLED_NUMS = setOf("2", "3", "4", "6", "7", "9", "11", "12", "13", "14", "16", "18", "19", "20")

    private fun normalize(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val decomposed = Normalizer.normalize(raw, Normalizer.Form.NFD)
        return DIACRITICS.replace(decomposed, "")
            .replace('đ', 'd')
            .replace('Đ', 'd')
            .lowercase()
            .replace(NON_ALNUM, "")
    }

    fun resolveSlug(id: String?, name: String?): String? {
        val candidates = listOf(normalize(id), normalize(name)).filter { it.isNotEmpty() }
        for (k in candidates) {
            when {
                k.contains("vtv10") -> return null
                k.contains("vtv1") -> return "vtv1"
                k.contains("vtv2") -> return "vtv2"
                k.contains("vtv3") -> return "vtv3"
                k.contains("vtv4") -> return "vtv4"
                k.contains("vtv5") -> return "vtv5"
                k.contains("vtv6") || k.contains("vtvcantho") -> return "vtv6"
                k.contains("vtv7") -> return "vtv7"
                k.contains("vtv8") -> return "vtv8"
                k.contains("vtv9") -> return "vtv9"

                k.contains("thvl1") || k.contains("vinhlong1") -> return "thvl1"
                k.contains("thvl2") || k.contains("vinhlong2") -> return "thvl2"
                k.contains("thvl3") || k.contains("vinhlong3") -> return "thvl3"
                k.contains("thvl4") || k.contains("vinhlong4") -> return "thvl4"

                !k.contains("htvc") && k.contains("htv1") -> return "htv1"
                !k.contains("htvc") && k.contains("htv2") -> return "htv2"
                !k.contains("htvc") && k.contains("htv3") -> return "htv3"
                !k.contains("htvc") && k.contains("htv7") -> return "htv7"
                !k.contains("htvc") && k.contains("htv9") -> return "htv9"

                k.contains("sctvphim") || k.contains("sctvpth") -> return "sctvpth"
                k.contains("sctv") -> {
                    val num = SCTV_NUM_REGEX.find(k)?.groupValues?.get(1)
                    if (num != null && num in SCTV_BUNDLED_NUMS) return "sctv$num"
                }

                k.startsWith("antv") || k.contains("anninh") -> return "antv"
                k.contains("qpvn") || k.contains("qptv") || k.contains("quocphong") -> return "qpvn"

                k.contains("hanoi2") || k.contains("hanoitv2") || k == "h2" -> return "hanoi2"
                k.contains("hanoi1") || k.contains("hanoitv1") || k == "hanoi" || k == "h1" -> return "hanoi1"
                k.contains("dongthap") || k.contains("thdt") -> return "dongthap"
                k.contains("danang") || k.contains("dnrt") || k.contains("drt1") -> return "danang1"
                k.contains("cantho") || k.contains("thtpct") -> return "cantho"
                k.contains("angiang") || k.contains("atv1") -> return "angiang"
                k.contains("camau") || k.contains("ctvcamau") -> return "camau"
                k.contains("nghean") || k.contains("ngheantv") -> return "nghean"
                k.contains("thainguyen") || k.contains("tntv") -> return "thainguyen"
                k.contains("tayninh") || k.contains("ttv11") -> return "tayninh"
                k.contains("langson") || k.contains("lstv") -> return "langson"
                k.contains("bacninh") || k.contains("bacninhtv") -> return "bacninh"
                k.contains("hue") || k == "trt" || k == "trthd" -> return "hue"
            }
        }
        return null
    }

    fun resolveBundledLogoUri(id: String?, name: String?): String? {
        val slug = resolveSlug(id, name) ?: return null
        return "$ASSET_PREFIX$slug.png"
    }

    fun isBrokenPlaceholderUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        val lower = url.lowercase()
        if (lower.contains("wikimedia.org")) return true
        return DEAD_IMGUR_IDS.any { lower.contains(it) }
    }

    fun isImgurRemovedPlaceholder(width: Int, height: Int): Boolean {
        if (width <= 1 || height <= 1) return true
        return width == 161 && height == 81
    }

    fun resolveEffectiveLogo(id: String?, name: String?, remoteUrl: String?): String {
        resolveBundledLogoUri(id, name)?.let { return it }
        return remoteUrl?.takeUnless { isBrokenPlaceholderUrl(it) }.orEmpty()
    }
}
// [/VERIFIED-GOLDEN]
