package com.duytv.app.data

internal data class EpisodeLabel(val season: Int?, val number: Int) {
    companion object {
        private val seasonTag = Regex("""(?:phần|phan|season|s)\s*(\d{1,3})(?!\d)""", RegexOption.IGNORE_CASE)
        private val episodeTag = Regex("""(?:tập|tap|episode|ep|e)\s*[-.:#]?\s*(\d{1,4})(?!\d|[pi]\b)""", RegexOption.IGNORE_CASE)
        private val plain = Regex("""^(\d{1,4})(?=$|[ /-])""")

        fun parse(raw: String?): EpisodeLabel? {
            val text = raw?.trim() ?: return null
            val match = episodeTag.find(text) ?: plain.find(text) ?: return null
            val number = match.groupValues[1].toInt()
            if (number == 0) return null
            return EpisodeLabel(seasonTag.find(text)?.groupValues?.get(1)?.toInt(), number)
        }

        fun hasNewer(watched: String?, latest: String?): Boolean {
            val from = parse(watched) ?: return false
            val to = parse(latest) ?: return false
            if (from.season != null && to.season != null && from.season != to.season) {
                return to.season > from.season
            }
            return to.number > from.number
        }
    }
}
