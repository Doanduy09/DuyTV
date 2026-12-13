package com.duytv.app.data

internal object StreamPolicy {
    private val authority = Regex("""^https?://(?:[^/?#@]*@)?([^/?#:]+)""", RegexOption.IGNORE_CASE)

    fun key(url: String): String {
        val raw = url.trim()
        val host = authority.find(raw)?.groups?.get(1) ?: return raw
        return raw.replaceRange(host.range, host.value.lowercase())
            .replaceBefore(":", raw.substringBefore(":").lowercase())
    }

    fun isMissing(status: Int?) = status == 404 || status == 410

    fun cooldownMs(count: Int, missing: Boolean) = when {
        missing -> 15 * 60_000L
        count >= 2 -> 5 * 60_000L
        else -> 60_000L
    }
}

/** One round per target. A new error callback must not restart the backoff. */
internal class StreamAttempts {
    private val tried = mutableSetOf<String>()
    private var target: Pair<Int, String>? = null
    private var retries = 0
    private val delays = longArrayOf(2500, 4000, 6000, 8000, 10000)

    fun failed(channel: Int, episode: String, url: String) {
        val current = channel to episode
        if (current != target) reset()
        target = current
        tried.add(StreamPolicy.key(url))
    }

    fun canTry(url: String) = url.isNotBlank() && StreamPolicy.key(url) !in tried

    fun nextDelay(): Long? {
        val delay = delays.getOrNull(retries) ?: return null
        retries++
        return delay
    }

    fun beginRound() = tried.clear()

    fun reset() {
        beginRound()
        retries = 0
        target = null
    }
}
