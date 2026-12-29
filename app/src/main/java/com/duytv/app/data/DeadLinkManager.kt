package com.duytv.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Tạm tránh nguồn lỗi và ghi nhớ nguồn phát thành công. */
object DeadLinkManager {
    private const val TAG = "DeadLinkManager"
    private const val PREFS_DEAD_LINKS = "duytv_dead_links_prefs_v2"
    private const val PREFS_WORKING_STREAMS = "duytv_working_streams_prefs"
    private const val KEY_DEAD_SET = "dead_url_hashes_v1"
    private const val KEY_DEAD_UNTIL_PREFIX = "dead_until_"
    private const val KEY_FAIL_COUNT_PREFIX = "fail_count_"

    // RAM Caches (Zero-Latency Lookup)
    private val deadUntilTimestamp = ConcurrentHashMap<String, Long>()
    private val remoteDeadUntilTimestamp = ConcurrentHashMap<String, Long>()
    private val failureCounts = ConcurrentHashMap<String, Int>()
    private val workingStreamByChannel = ConcurrentHashMap<String, String>()
    private const val MAX_REMOTE_TOMBSTONE_TTL_MS = 6 * 3600_000L

    @Volatile
    private var lastSyncedGeneration: Long = 0L

    @Volatile
    private var deadPrefs: SharedPreferences? = null
    @Volatile
    private var workingPrefs: SharedPreferences? = null
    private const val MAX_DEAD_ENTRIES = 200
    private val ioScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            Log.w(TAG, "DeadLinkManager ioScope error: ${e.message}")
        }
    )
    @Volatile
    private var isInitialized = false

    @Synchronized
    fun init(context: Context) {
        if (isInitialized) return
        val appContext = context.applicationContext
        val dPrefs = appContext.getSharedPreferences(PREFS_DEAD_LINKS, Context.MODE_PRIVATE)
        val wPrefs = appContext.getSharedPreferences(PREFS_WORKING_STREAMS, Context.MODE_PRIVATE)
        deadPrefs = dPrefs
        workingPrefs = wPrefs

        val expiredKeys = mutableListOf<String>()
        try {
            val now = System.currentTimeMillis()
            dPrefs.all.forEach { (key, value) ->
                if (key.startsWith(KEY_DEAD_UNTIL_PREFIX) && value is Long) {
                    val urlHash = key.removePrefix(KEY_DEAD_UNTIL_PREFIX)
                    if (value > now) {
                        deadUntilTimestamp.putIfAbsent(urlHash, value)
                    } else {
                        expiredKeys.add(urlHash)
                    }
                } else if (key.startsWith(KEY_FAIL_COUNT_PREFIX) && value is Int) {
                    val urlHash = key.removePrefix(KEY_FAIL_COUNT_PREFIX)
                    failureCounts.putIfAbsent(urlHash, value)
                }
            }
            expiredKeys.forEach { failureCounts.remove(it) }
            wPrefs.all.forEach { (channelKey, url) ->
                if (url is String && url.isNotBlank()) {
                    workingStreamByChannel.putIfAbsent(channelKey, url)
                }
            }
            Log.i(TAG, "Đã khởi tạo: ${deadUntilTimestamp.size} link chết được cách ly, ${workingStreamByChannel.size} link ưa thích.")
        } catch (e: Exception) {
            Log.w(TAG, "Khởi tạo DeadLinkManager lỗi nhẹ: ${e.message}")
        }
        isInitialized = true

        if (expiredKeys.isNotEmpty()) {
            ioScope.launch {
                try {
                    dPrefs.edit().apply {
                        expiredKeys.forEach { u ->
                            remove(KEY_DEAD_UNTIL_PREFIX + u)
                            remove(KEY_FAIL_COUNT_PREFIX + u)
                        }
                        apply()
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun normalizeKey(rawUrl: String): String {
        return StreamPolicy.key(rawUrl)
    }

    private fun isLocalDead(url: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (url.isBlank()) return true
        val key = normalizeKey(url)
        val until = deadUntilTimestamp[key] ?: return false
        if (until <= nowMs) {
            deadUntilTimestamp.remove(key, until)
            return false
        }
        return true
    }

    fun isRemoteDead(url: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (url.isBlank()) return true
        val key = normalizeKey(url)
        val until = remoteDeadUntilTimestamp[key] ?: return false
        if (until <= nowMs) {
            remoteDeadUntilTimestamp.remove(key, until)
            return false
        }
        return true
    }

    @Synchronized
    fun syncRemoteDeadStreams(
        generation: Long,
        entries: List<DeadStreamEntry>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (lastSyncedGeneration > 0L && generation <= lastSyncedGeneration) return
        val nextMap = HashMap<String, Long>()
        for (entry in entries) {
            val cleanUrl = entry.url.trim()
            if (cleanUrl.isBlank()) continue
            val rawExpiresMs = if (entry.expiresAt > 1_000_000_000_000L) entry.expiresAt else entry.expiresAt * 1000L
            if (rawExpiresMs <= nowMs) continue
            val rawConfirmedMs = when {
                entry.confirmedAt > 1_000_000_000_000L -> entry.confirmedAt
                entry.confirmedAt > 0L -> entry.confirmedAt * 1000L
                else -> nowMs
            }
            val clampedUntil = minOf(
                rawExpiresMs,
                rawConfirmedMs + MAX_REMOTE_TOMBSTONE_TTL_MS,
                nowMs + MAX_REMOTE_TOMBSTONE_TTL_MS
            )
            if (clampedUntil > nowMs) {
                nextMap[normalizeKey(cleanUrl)] = clampedUntil
            }
        }
        remoteDeadUntilTimestamp.keys.retainAll(nextMap.keys)
        remoteDeadUntilTimestamp.putAll(nextMap)
        if (generation > 0L) {
            lastSyncedGeneration = generation
        }
    }

    fun isDead(url: String): Boolean {
        if (url.isBlank()) return true
        val now = System.currentTimeMillis()
        return isRemoteDead(url, now) || isLocalDead(url, now)
    }

    fun markStreamFailed(url: String, isFatal: Boolean = false) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return
        val key = normalizeKey(cleanUrl)
        val currentCount = failureCounts.merge(key, 1, Int::plus) ?: 1

        val ttlMs = StreamPolicy.cooldownMs(currentCount, isFatal)
        val now = System.currentTimeMillis()
        val untilTimestamp = now + ttlMs

        if (deadUntilTimestamp.size >= MAX_DEAD_ENTRIES) {
            val expired = deadUntilTimestamp.entries.filter { it.value <= now }.map { it.key }
            expired.forEach { k ->
                deadUntilTimestamp.remove(k)
                failureCounts.remove(k)
            }
            if (deadUntilTimestamp.size >= MAX_DEAD_ENTRIES) {
                deadUntilTimestamp.entries.minByOrNull { it.value }?.key?.let { oldest ->
                    deadUntilTimestamp.remove(oldest)
                    failureCounts.remove(oldest)
                }
            }
        }
        deadUntilTimestamp[key] = untilTimestamp
        Log.w(TAG, "Tạm bỏ qua nguồn trong $ttlMs ms, lần $currentCount")

        // Lưu bền vững vào Disk SharedPreferences chạy ngầm (Non-blocking IO)
        ioScope.launch {
            deadPrefs?.edit()?.apply {
                putLong(KEY_DEAD_UNTIL_PREFIX + key, untilTimestamp)
                putInt(KEY_FAIL_COUNT_PREFIX + key, currentCount)
                apply()
            }
        }
    }

    /**
     * Ghi nhận link đã phát mượt thành công:
     * Xóa khỏi danh sách lỗi, đồng thời đặt làm link ưu tiên số 1 cho kênh/phim này.
     * Bỏ qua ghi đĩa nếu trạng thái không đổi (chống mòn flash eMMC trên TV chạy 24/7).
     */
    fun markStreamSuccess(channelOrTitleKey: String, url: String) {
        val cleanUrl = url.trim()
        val cleanChannel = channelOrTitleKey.trim().uppercase()
        if (cleanUrl.isBlank() || cleanChannel.isBlank()) return
        val key = normalizeKey(cleanUrl)

        val hadDead = (failureCounts.remove(key) != null) or (deadUntilTimestamp.remove(key) != null)
        val prevWorking = workingStreamByChannel.put(cleanChannel, cleanUrl)
        val workingChanged = prevWorking != cleanUrl
        if (!hadDead && !workingChanged) return

        ioScope.launch {
            if (hadDead) {
                deadPrefs?.edit()?.apply {
                    remove(KEY_DEAD_UNTIL_PREFIX + key)
                    remove(KEY_FAIL_COUNT_PREFIX + key)
                    apply()
                }
            }
            if (workingChanged) {
                workingPrefs?.edit()?.putString(cleanChannel, cleanUrl)?.apply()
            }
        }
    }

    /**
     * Lọc bỏ link chết và sắp xếp luồng mượt nhất lên đầu:
     * 0. Loại bỏ tuyệt đối remote tombstone từ GitHub (không bao giờ hồi sinh bởi preferredUrl hoặc fallback).
     * 1. Link đã lưu phát thành công (Working Stream) -> Ưu tiên số 1
     * 2. Các link lành mạnh còn lại (loại trừ 100% link chết đã đánh dấu)
     * 3. Fallback: Nếu tất cả link non-remote-dead đều lỗi cục bộ, trả về link ít lỗi nhất.
     */
    fun rankHealthyStreams(channelOrTitleKey: String, urls: List<String>): List<String> {
        val now = System.currentTimeMillis()
        val distinctUrls = urls.filter { it.isNotBlank() }.distinct()
        val nonRemoteDead = distinctUrls.filterNot { isRemoteDead(it, now) }
        if (nonRemoteDead.isEmpty()) return emptyList()
        if (nonRemoteDead.size == 1) return nonRemoteDead

        val cleanChannel = channelOrTitleKey.trim().uppercase()
        val preferredUrl = workingStreamByChannel[cleanChannel]

        val healthy = nonRemoteDead.filterNot { isLocalDead(it, now) }
        val baseList = if (healthy.isNotEmpty()) {
            healthy
        } else {
            // Nếu tất cả link non-remote-dead đều bị đánh dấu lỗi cục bộ, lấy link có fail count thấp nhất
            Log.w(TAG, "Tất cả link của $cleanChannel đều bị đánh dấu lỗi! Kích hoạt chế độ fallback thử lại.")
            nonRemoteDead.sortedBy { failureCounts[normalizeKey(it)] ?: 0 }
        }

        if (preferredUrl != null) {
            val prefKey = normalizeKey(preferredUrl)
            val matched = baseList.firstOrNull { it == preferredUrl || normalizeKey(it) == prefKey }
            if (matched != null) {
                return listOf(matched) + baseList.filterNot { it == matched }
            }
        }
        return baseList
    }

    internal fun resetForTests() {
        deadUntilTimestamp.clear()
        remoteDeadUntilTimestamp.clear()
        failureCounts.clear()
        workingStreamByChannel.clear()
        lastSyncedGeneration = 0L
    }

    fun getDeadLinksCount(): Int {
        val now = System.currentTimeMillis()
        return deadUntilTimestamp.values.count { it > now }
    }

    fun clearAllDeadLinks() {
        deadUntilTimestamp.clear()
        failureCounts.clear()
        ioScope.launch {
            deadPrefs?.edit()?.clear()?.apply()
        }
    }
}
