package com.duytv.duybox.engine

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

// [VERIFIED-GOLDEN: dynamic-ram-hypercache-lookahead-and-coalescing | 2026-12-20 | DO NOT MODIFY UNLESS TARGETED]
/**
 * DuyBoxRamHyperCacheEngine (v6.5.0):
 * - Tận dụng nguồn RAM vật lý còn dư rất lớn trên Galaxy Z Flip5 (~3.66 GB MemAvailable / 512 MB largeHeap)
 *   và Galaxy Z Flip3 (~2.38 GB MemAvailable / 512 MB largeHeap) làm Bộ Đệm Siêu Tốc Trong RAM (L1 RAM Hyper-Cache):
 *   1) Cấp phát động 96 MB – 144 MB bộ đệm RAM (tính cả byte đang lưu `currentBytes` LẪN byte đệm đang tải `inFlightReservedBytes`
 *      luôn nằm trong ngân sách `maxBudgetBytes`, tự động xả 50%–100% qua `ComponentCallbacks2.onTrimMemory`).
 *   2) Khóa định danh tổ hợp `URL + Referer + User-Agent` (`buildCacheKeyPure`) cho cả LRU lẫn In-Flight Coalescing
 *      để không bao giờ lẫn biểu diễn giữa các nguồn có header khác nhau.
 *   3) Cổng giới hạn tải đệm đồng thời `downloadBufferGate(6)` + `ZeroCopyByteArrayBuffer` (0 nhân đôi mảng byte khi khớp `Content-Length`).
 *   4) Gộp luồng nguyên tử 1-bước `inFlightMap.putIfAbsent`: nếu luồng gốc trả về `null`/timeout (>6MB hoặc lỗi upstream),
 *      luồng chờ rơi thẳng xuống chế độ stream-through 32KB mà KHÔNG mở lượt tải đệm thứ hai!
 */
object DuyBoxRamHyperCacheEngine : ComponentCallbacks2 {
    private const val TAG = "DuyBoxRamHyperCache"
    private const val MB = 1024L * 1024L
    const val HARD_CAP_BYTES = 144L * MB
    const val MAX_CACHEABLE_SEGMENT_BYTES = 6 * 1024 * 1024 // 6 MiB/segment; file >6 MiB tự động stream-through 32KB
    private const val SEGMENT_TTL_MS = 180_000L
    private const val DEFAULT_LOOKAHEAD_SEGMENTS = 4
    private val STRICT_MIME_ESSENCE_RX = Regex("^[A-Za-z0-9!#\$&^_.+-]+/[A-Za-z0-9!#\$&^_.+-]+$")

    class CacheEntry(
        val bytes: ByteArray,
        val contentType: String,
        val fetchedAtMs: Long = System.currentTimeMillis()
    ) {
        internal val activePins = java.util.concurrent.atomic.AtomicInteger(0)
        internal val inLru = java.util.concurrent.atomic.AtomicBoolean(false)
        internal val accountedInCurrentBytes = java.util.concurrent.atomic.AtomicBoolean(false)
    }

    data class HttpByteRange(
        val start: Long,
        val endInclusive: Long,
        val totalLength: Long
    ) {
        val sliceLength: Int get() = (endInclusive - start + 1L).toInt()
    }

    data class RamCacheTelemetry(
        val usedBytes: Long,
        val reservedBytes: Long = 0L,
        val peakLiveBytes: Long = 0L,
        val budgetBytes: Long,
        val targetBudgetBytes: Long = budgetBytes,
        val cachedEntries: Int,
        val pinnedEntries: Int = 0,
        val inFlightCount: Int,
        val hitCount: Long,
        val coalescedCount: Long,
        val missCount: Long,
        val prefetchedCount: Long,
        val hitRatePct: Double,
        val phoneTotalRamMb: Long,
        val phoneAvailRamMb: Long,
        val jvmHeapUsedMb: Long,
        val jvmHeapMaxMb: Long
    )

    private data class IndexedPlaylist(
        val playlistUrl: String,
        val referer: String,
        val userAgent: String,
        val segments: List<String>,
        val indexByUrl: Map<String, Int>
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lruLock = Any()
    private val lruMap = object : LinkedHashMap<String, CacheEntry>(128, 0.75f, true) {}
    private val playlistIndexLock = Any()
    private val recentPlaylistsLru = object : LinkedHashMap<String, IndexedPlaylist>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IndexedPlaylist>?): Boolean = size > 8
    }
    // Tín hiệu gộp luồng chỉ mang Boolean (KHÔNG BAO GIỜ giữ tham chiếu CacheEntry/ByteArray trong CompletableFuture!)
    private val inFlightMap = ConcurrentHashMap<String, CompletableFuture<Boolean>>()
    private val prefetchGate = Semaphore(4)
    private val downloadBufferGate = java.util.concurrent.Semaphore(6)
    private val callbacksRegistered = AtomicBoolean(false)

    private val currentBytes = AtomicLong(0L)
    private val inFlightReservedBytes = AtomicLong(0L)
    private val peakLiveAccountedBytes = AtomicLong(0L)
    private val activePinnedEntriesCount = AtomicLong(0L)
    private val hitCounter = AtomicLong(0L)
    private val coalescedCounter = AtomicLong(0L)
    private val missCounter = AtomicLong(0L)
    private val prefetchedCounter = AtomicLong(0L)

    @Volatile private var targetAdmissionBudgetBytes: Long = 96L * MB
    @Volatile private var maxBudgetBytes: Long = 96L * MB
    @Volatile private var lastSysTotalBytes: Long = 0L
    @Volatile private var lastSysAvailBytes: Long = 0L
    @Volatile private var lastBudgetRefreshAtMs: Long = 0L

    internal fun buildCacheKeyPure(url: String, referer: String = "", userAgent: String = ""): String {
        return "${url.trim()}\n${referer.trim()}\n${userAgent.trim()}"
    }

    internal fun sanitizeContentTypePure(raw: String?, fallback: String = "video/mp2t"): String {
        if (raw.isNullOrBlank() || raw.indexOf('\r') >= 0 || raw.indexOf('\n') >= 0) return fallback
        val essence = raw.substringBefore(';').trim()
        return if (STRICT_MIME_ESSENCE_RX.matches(essence)) essence else fallback
    }

    internal fun computeSafeBudgetBytesPure(
        jvmMaxBytes: Long,
        sysAvailBytes: Long,
        lowMemory: Boolean
    ): Long {
        if (lowMemory || sysAvailBytes in 1 until (600L * MB)) {
            return minOf((jvmMaxBytes * 0.12).toLong(), 24L * MB).coerceAtLeast(8L * MB)
        }
        val heapCeiling = ((jvmMaxBytes * 9L) / 32L).coerceAtMost(144L * MB)
        val sysCeiling = when {
            sysAvailBytes >= 1800L * MB -> 144L * MB
            sysAvailBytes >= 1100L * MB -> 96L * MB
            else -> 48L * MB
        }
        return minOf(heapCeiling, sysCeiling).coerceAtLeast(16L * MB)
    }

    internal fun parseHttpByteRangePure(rangeHeader: String?, totalBytes: Long): HttpByteRange? {
        if (totalBytes <= 0L || rangeHeader.isNullOrBlank() || !rangeHeader.startsWith("bytes=", ignoreCase = true)) {
            return null
        }
        val spec = rangeHeader.substring(6).substringBefore(",").trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val left = spec.substring(0, dash).trim()
        val right = spec.substring(dash + 1).trim()
        val start: Long
        val end: Long
        if (left.isEmpty()) {
            val suffix = right.toLongOrNull() ?: return null
            if (suffix <= 0L) return null
            start = (totalBytes - suffix).coerceAtLeast(0L)
            end = totalBytes - 1L
        } else {
            start = left.toLongOrNull() ?: return null
            end = if (right.isEmpty()) (totalBytes - 1L) else (right.toLongOrNull() ?: return null)
        }
        if (start < 0L || start >= totalBytes || end < start) return null
        val clampedEnd = end.coerceAtMost(totalBytes - 1L)
        if (clampedEnd - start + 1L > Int.MAX_VALUE) return null
        return HttpByteRange(start = start, endInclusive = clampedEnd, totalLength = totalBytes)
    }

    internal fun isLikelyCacheableHlsSegmentUrlPure(rawUrl: String): Boolean {
        val path = rawUrl.trim().substringBefore("?").substringBefore("#").lowercase(Locale.ROOT)
        if (path.isEmpty() || path.endsWith(".m3u8") || path.endsWith(".mpd")) return false
        return path.endsWith(".ts") ||
            path.endsWith(".m4s") ||
            path.endsWith(".m4v") ||
            path.endsWith(".m4a") ||
            path.endsWith(".aac") ||
            path.endsWith(".cmfv") ||
            path.endsWith(".cmfa") ||
            (path.endsWith(".mp4") && (path.contains("seg") || path.contains("chunk") || path.contains("frag"))) ||
            path.endsWith(".key") ||
            path.endsWith(".vtt")
    }

    internal fun extractHlsSegmentUrlsPure(playlistBody: String, playlistUpstreamUrl: String): List<String> {
        if (!playlistBody.contains("#EXTINF", ignoreCase = true)) return emptyList()
        val baseUri = runCatching { URI(playlistUpstreamUrl) }.getOrNull() ?: return emptyList()
        val out = ArrayList<String>(16)
        for (raw in playlistBody.lineSequence()) {
            val t = raw.trim()
            if (t.isEmpty() || t.startsWith("#")) continue
            val resolved = runCatching { baseUri.resolve(t).toString() }.getOrDefault(t)
            val pathOnly = resolved.substringBefore("?")
            if (!pathOnly.endsWith(".m3u8", ignoreCase = true) &&
                ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(resolved)
            ) {
                out.add(resolved)
            }
        }
        return out
    }

    fun ensureInitialized(context: Context) {
        val appCtx = context.applicationContext
        if (callbacksRegistered.compareAndSet(false, true)) {
            runCatching { appCtx.registerComponentCallbacks(this) }
        }
        refreshMemoryBudget(appCtx)
    }

    fun refreshMemoryBudget(context: Context, force: Boolean = false): Long {
        val now = System.currentTimeMillis()
        if (!force && now - lastBudgetRefreshAtMs < 3_000L && lastSysTotalBytes > 0L) {
            return maxBudgetBytes
        }
        val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        if (am != null) {
            runCatching { am.getMemoryInfo(mi) }
            lastSysTotalBytes = mi.totalMem
            lastSysAvailBytes = mi.availMem
        }
        lastBudgetRefreshAtMs = now
        val jvmMax = Runtime.getRuntime().maxMemory()
        val nextBudget = computeSafeBudgetBytesPure(
            jvmMaxBytes = jvmMax,
            sysAvailBytes = if (mi.availMem > 0L) mi.availMem else 1500L * MB,
            lowMemory = mi.lowMemory
        )
        return applyTargetBudgetForTestOrRuntime(nextBudget)
    }

    internal fun applyTargetBudgetForTestOrRuntime(nextTargetBytes: Long): Long = synchronized(lruLock) {
        val clampedTarget = nextTargetBytes.coerceIn(1024L, HARD_CAP_BYTES)
        targetAdmissionBudgetBytes = clampedTarget
        evictTo((clampedTarget - inFlightReservedBytes.get()).coerceAtLeast(0L))
        reconcileCeilingAndPeakLocked()
        maxBudgetBytes
    }

    private fun reconcileCeilingAndPeakLocked() {
        val liveNow = (currentBytes.get() + inFlightReservedBytes.get()).coerceAtLeast(0L)
        while (true) {
            val prevPeak = peakLiveAccountedBytes.get()
            if (liveNow <= prevPeak || peakLiveAccountedBytes.compareAndSet(prevPeak, liveNow)) break
        }
        maxBudgetBytes = maxOf(targetAdmissionBudgetBytes, liveNow).coerceAtMost(HARD_CAP_BYTES)
    }

    private fun incrementEntryPinLocked(entry: CacheEntry) {
        if (entry.activePins.getAndIncrement() == 0) {
            activePinnedEntriesCount.incrementAndGet()
        }
    }

    private fun tryReleaseAccountedBytesLocked(entry: CacheEntry) {
        if (!entry.inLru.get() && entry.activePins.get() <= 0) {
            if (entry.accountedInCurrentBytes.compareAndSet(true, false)) {
                currentBytes.addAndGet(-entry.bytes.size.toLong())
            }
        }
        reconcileCeilingAndPeakLocked()
    }

    fun releasePinnedEntry(entry: CacheEntry?) {
        if (entry == null) return
        synchronized(lruLock) {
            val prev = entry.activePins.get()
            if (prev <= 0) return@synchronized
            val rem = entry.activePins.decrementAndGet()
            if (rem <= 0) {
                if (rem < 0) entry.activePins.set(0)
                activePinnedEntriesCount.updateAndGet { if (it > 0L) it - 1L else 0L }
                tryReleaseAccountedBytesLocked(entry)
            }
        }
    }

    fun hasValidSegmentInLru(
        url: String,
        referer: String = "",
        userAgent: String = "",
        ttlMs: Long = SEGMENT_TTL_MS
    ): Boolean = synchronized(lruLock) {
        val key = buildCacheKeyPure(url, referer, userAgent)
        val entry = lruMap[key] ?: return@synchronized false
        if (ttlMs > 0L && System.currentTimeMillis() - entry.fetchedAtMs > ttlMs) {
            lruMap.remove(key)
            entry.inLru.set(false)
            tryReleaseAccountedBytesLocked(entry)
            return@synchronized false
        }
        entry.accountedInCurrentBytes.get()
    }

    fun peekValidSegment(
        url: String,
        referer: String = "",
        userAgent: String = "",
        ttlMs: Long = SEGMENT_TTL_MS
    ): CacheEntry? = synchronized(lruLock) {
        val key = buildCacheKeyPure(url, referer, userAgent)
        val entry = lruMap[key] ?: return null
        if (ttlMs > 0L && System.currentTimeMillis() - entry.fetchedAtMs > ttlMs) {
            lruMap.remove(key)
            entry.inLru.set(false)
            tryReleaseAccountedBytesLocked(entry)
            return null
        }
        entry
    }

    fun getCachedSegmentCountingHit(
        url: String,
        referer: String = "",
        userAgent: String = "",
        ttlMs: Long = SEGMENT_TTL_MS
    ): CacheEntry? {
        val entry = peekValidSegment(url, referer, userAgent, ttlMs)
        if (entry != null) hitCounter.incrementAndGet()
        return entry
    }

    fun acquirePinnedSegmentCountingHit(
        url: String,
        referer: String = "",
        userAgent: String = "",
        ttlMs: Long = SEGMENT_TTL_MS
    ): CacheEntry? = acquirePinnedValidSegment(url, referer, userAgent, ttlMs, countHit = true)

    private fun acquirePinnedValidSegment(
        url: String,
        referer: String,
        userAgent: String,
        ttlMs: Long,
        countHit: Boolean
    ): CacheEntry? {
        val hit = synchronized(lruLock) {
            val key = buildCacheKeyPure(url, referer, userAgent)
            val entry = lruMap[key] ?: return@synchronized null
            if (ttlMs > 0L && System.currentTimeMillis() - entry.fetchedAtMs > ttlMs) {
                lruMap.remove(key)
                entry.inLru.set(false)
                tryReleaseAccountedBytesLocked(entry)
                return@synchronized null
            }
            if (!entry.accountedInCurrentBytes.get()) return@synchronized null
            incrementEntryPinLocked(entry)
            entry
        }
        if (hit != null && countHit) hitCounter.incrementAndGet()
        return hit
    }

    internal fun resetForUnitTest(budgetBytes: Long = 96L * MB) {
        val safeBudget = budgetBytes.coerceIn(1024L, HARD_CAP_BYTES)
        synchronized(lruLock) {
            for (e in lruMap.values) {
                e.inLru.set(false)
                e.activePins.set(0)
                e.accountedInCurrentBytes.set(false)
            }
            lruMap.clear()
            currentBytes.set(0L)
            inFlightReservedBytes.set(0L)
            peakLiveAccountedBytes.set(0L)
            activePinnedEntriesCount.set(0L)
            targetAdmissionBudgetBytes = safeBudget
            maxBudgetBytes = safeBudget
        }
        synchronized(playlistIndexLock) {
            recentPlaylistsLru.clear()
        }
        inFlightMap.clear()
        hitCounter.set(0L)
        coalescedCounter.set(0L)
        missCounter.set(0L)
        prefetchedCounter.set(0L)
    }

    internal fun putEntryForTestOrRuntime(
        url: String,
        entry: CacheEntry,
        referer: String = "",
        userAgent: String = "",
        pinForCaller: Boolean = false
    ): CacheEntry? {
        if (entry.bytes.isEmpty() || entry.bytes.size > MAX_CACHEABLE_SEGMENT_BYTES) return null
        val key = buildCacheKeyPure(url, referer, userAgent)
        return commitReservedDownloadAtomically(
            key = key,
            exactBytes = entry.bytes,
            sanitizedContentType = sanitizeContentTypePure(entry.contentType, "video/mp2t"),
            reservedToRelease = 0L,
            pinForCaller = pinForCaller,
            explicitFetchedAtMs = entry.fetchedAtMs
        )
    }

    private fun tryReserveDownloadBudget(bytesToReserve: Long, useHalfBudgetSingleCap: Boolean): Boolean = synchronized(lruLock) {
        val admissionCap = targetAdmissionBudgetBytes.coerceAtMost(HARD_CAP_BYTES)
        val maxSingleAllowed = if (useHalfBudgetSingleCap) (admissionCap / 2L) else admissionCap
        if (bytesToReserve <= 0L || bytesToReserve > maxSingleAllowed || bytesToReserve > admissionCap) return@synchronized false
        val nextReserved = inFlightReservedBytes.get() + bytesToReserve
        if (nextReserved > admissionCap) return@synchronized false
        val targetCache = (admissionCap - nextReserved).coerceAtLeast(0L)
        if (currentBytes.get() > targetCache) {
            evictTo(targetCache)
        }
        if (currentBytes.get() + nextReserved > admissionCap) return@synchronized false
        inFlightReservedBytes.addAndGet(bytesToReserve)
        reconcileCeilingAndPeakLocked()
        true
    }

    private fun commitReservedDownloadAtomically(
        key: String,
        exactBytes: ByteArray,
        sanitizedContentType: String,
        reservedToRelease: Long,
        pinForCaller: Boolean,
        explicitFetchedAtMs: Long = System.currentTimeMillis()
    ): CacheEntry? = synchronized(lruLock) {
        // Chuyển giao nguyên tử trong cùng 1 khóa lruLock: trả chỗ đặt trước inFlightReservedBytes ĐỒNG THỜI ghi nhận currentBytes
        // (0 micro-giây hở ngân sách; các mảng bị trục xuất khỏi LRU nhưng vẫn còn activePins > 0 tiếp tục được tính trong currentBytes!)
        if (reservedToRelease > 0L) {
            inFlightReservedBytes.addAndGet(-reservedToRelease)
        }
        val admissionCap = targetAdmissionBudgetBytes.coerceAtMost(HARD_CAP_BYTES)
        val entryBytes = exactBytes.size.toLong()
        if (entryBytes <= 0L || entryBytes > MAX_CACHEABLE_SEGMENT_BYTES || entryBytes > admissionCap / 2L) {
            reconcileCeilingAndPeakLocked()
            return@synchronized null
        }
        lruMap.remove(key)?.let { old ->
            old.inLru.set(false)
            tryReleaseAccountedBytesLocked(old)
        }
        val allowedBeforeInsert = (admissionCap - inFlightReservedBytes.get() - entryBytes).coerceAtLeast(0L)
        if (currentBytes.get() > allowedBeforeInsert) {
            evictTo(allowedBeforeInsert)
        }
        if (currentBytes.get() + inFlightReservedBytes.get() + entryBytes > admissionCap) {
            reconcileCeilingAndPeakLocked()
            return@synchronized null
        }
        val committed = CacheEntry(
            bytes = exactBytes,
            contentType = sanitizedContentType,
            fetchedAtMs = explicitFetchedAtMs
        )
        committed.inLru.set(true)
        committed.accountedInCurrentBytes.set(true)
        if (pinForCaller) {
            incrementEntryPinLocked(committed)
        }
        lruMap[key] = committed
        currentBytes.addAndGet(entryBytes)
        reconcileCeilingAndPeakLocked()
        committed
    }

    private fun evictTo(targetBytes: Long) = synchronized(lruLock) {
        val safeTarget = targetBytes.coerceAtLeast(0L)
        val iter = lruMap.entries.iterator()
        while (currentBytes.get() > safeTarget && iter.hasNext()) {
            val evicted = iter.next().value
            iter.remove()
            evicted.inLru.set(false)
            tryReleaseAccountedBytesLocked(evicted)
        }
        if (safeTarget == 0L && lruMap.isNotEmpty()) {
            val all = lruMap.values.toList()
            lruMap.clear()
            for (e in all) {
                e.inLru.set(false)
                tryReleaseAccountedBytesLocked(e)
            }
        }
    }

    /**
     * Lấy tức thì từ RAM (`HIT`), gộp luồng qua tín hiệu `CompletableFuture<Boolean>` 0 giữ payload (`COALESCED`),
     * hoặc tải mới có kiểm soát ngân sách cứng (`MISS`). Mọi `CacheEntry` trả ra cho luồng phát đều đã được ghim `activePins >= 1`
     * bên trong `synchronized(lruLock)` cho tới khi caller gọi `releasePinnedEntry`.
     */
    fun getOrFetchBlocking(
        context: Context,
        httpClient: OkHttpClient,
        url: String,
        referer: String,
        userAgent: String,
        ttlMs: Long = SEGMENT_TTL_MS,
        countStats: Boolean = true,
        pinForCaller: Boolean = true
    ): Pair<CacheEntry?, String> {
        ensureInitialized(context)
        if (!pinForCaller) {
            val ok = prefetchSegmentToLruBlocking(context, httpClient, url, referer, userAgent, ttlMs)
            return null to if (ok) "PREFETCH" else "MISS"
        }
        acquirePinnedValidSegment(url, referer, userAgent, ttlMs, countHit = countStats)?.let { fastHit ->
            return fastHit to "HIT"
        }

        val key = buildCacheKeyPure(url, referer, userAgent)
        val future = CompletableFuture<Boolean>()
        val existing = inFlightMap.putIfAbsent(key, future)
        if (existing != null) {
            val signaledOk = runCatching { existing.get(9_000L, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (signaledOk) {
                val pinnedCoalesced = acquirePinnedValidSegment(url, referer, userAgent, ttlMs, countHit = false)
                if (pinnedCoalesced != null) {
                    if (countStats) {
                        hitCounter.incrementAndGet()
                        coalescedCounter.incrementAndGet()
                    }
                    return pinnedCoalesced to "COALESCED"
                }
            }
            return null to "MISS"
        }

        var committedOk = false
        try {
            acquirePinnedValidSegment(url, referer, userAgent, ttlMs, countHit = countStats)?.let { lateHit ->
                committedOk = true
                return lateHit to "HIT"
            }
            val committed = downloadAndCommitCacheableObject(httpClient, key, url, referer, userAgent, pinForCaller = true)
            committedOk = committed != null
            if (countStats) missCounter.incrementAndGet()
            return committed to "MISS"
        } finally {
            future.complete(committedOk)
            inFlightMap.remove(key, future)
        }
    }

    private fun prefetchSegmentToLruBlocking(
        context: Context,
        httpClient: OkHttpClient,
        url: String,
        referer: String,
        userAgent: String,
        ttlMs: Long = SEGMENT_TTL_MS
    ): Boolean {
        ensureInitialized(context)
        if (hasValidSegmentInLru(url, referer, userAgent, ttlMs)) return false
        val key = buildCacheKeyPure(url, referer, userAgent)
        val future = CompletableFuture<Boolean>()
        val existing = inFlightMap.putIfAbsent(key, future)
        if (existing != null) return false
        var committedOk = false
        try {
            if (hasValidSegmentInLru(url, referer, userAgent, ttlMs)) {
                committedOk = true
                return false
            }
            committedOk = downloadAndCommitCacheableObject(httpClient, key, url, referer, userAgent, pinForCaller = false) != null
            return committedOk
        } finally {
            future.complete(committedOk)
            inFlightMap.remove(key, future)
        }
    }

    private fun downloadAndCommitCacheableObject(
        httpClient: OkHttpClient,
        cacheKey: String,
        url: String,
        referer: String,
        userAgent: String,
        pinForCaller: Boolean
    ): CacheEntry? {
        if (!downloadBufferGate.tryAcquire(3_500L, TimeUnit.MILLISECONDS)) {
            return null
        }
        var reserved = 0L
        try {
            val stepClient = if (httpClient.followRedirects) {
                httpClient.newBuilder().followRedirects(false).followSslRedirects(false).build()
            } else {
                httpClient
            }
            var currentUrl = url.trim()
            var hop = 0
            while (hop < 5) {
                if (!ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(currentUrl)) return null
                val reqBuilder = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", userAgent)
                if (referer.isNotBlank()) reqBuilder.header("Referer", referer)
                val candidate = stepClient.newCall(reqBuilder.build()).execute()
                if (candidate.code in listOf(301, 302, 303, 307, 308)) {
                    val loc = candidate.header("Location")?.trim().orEmpty()
                    candidate.close()
                    if (loc.isEmpty()) return null
                    currentUrl = runCatching { URI(currentUrl).resolve(loc).toString() }.getOrDefault(loc)
                    hop++
                    continue
                }
                return candidate.use { res ->
                    if (!res.isSuccessful) return@use null
                    val declaredLen = res.header("Content-Length")?.toLongOrNull() ?: -1L
                    if (declaredLen == 0L || declaredLen > MAX_CACHEABLE_SEGMENT_BYTES) return@use null
                    val ctype = sanitizeContentTypePure(res.header("Content-Type"), "video/mp2t")
                    val inp = res.body?.byteStream() ?: return@use null

                    if (declaredLen in 1L..MAX_CACHEABLE_SEGMENT_BYTES.toLong()) {
                        if (!tryReserveDownloadBudget(declaredLen, useHalfBudgetSingleCap = true)) return@use null
                        reserved = declaredLen

                        val exact = ByteArray(declaredLen.toInt())
                        var offset = 0
                        while (offset < exact.size) {
                            val r = inp.read(exact, offset, exact.size - offset)
                            if (r <= 0) break
                            offset += r
                        }
                        if (offset != exact.size || inp.read() != -1) return@use null
                        val toHandOff = reserved
                        reserved = 0L
                        return@use commitReservedDownloadAtomically(
                            key = cacheKey,
                            exactBytes = exact,
                            sanitizedContentType = ctype,
                            reservedToRelease = toHandOff,
                            pinForCaller = pinForCaller
                        )
                    }

                    // Không có Content-Length (chunked): đặt chỗ trọn đỉnh bộ nhớ tạm (tối đa 6 MiB danh sách khối + 6 MiB mảng gộp + 64 KiB đệm đọc)
                    val worstUnknownPeak = 2L * MAX_CACHEABLE_SEGMENT_BYTES.toLong() + 64L * 1024L
                    if (!tryReserveDownloadBudget(worstUnknownPeak, useHalfBudgetSingleCap = false)) return@use null
                    reserved = worstUnknownPeak

                    val chunkSize = 64 * 1024
                    val chunks = ArrayList<ByteArray>(16)
                    var currentChunk = ByteArray(chunkSize)
                    var chunkPos = 0
                    var total = 0
                    while (true) {
                        val r = inp.read(currentChunk, chunkPos, chunkSize - chunkPos)
                        if (r <= 0) break
                        total += r
                        if (total > MAX_CACHEABLE_SEGMENT_BYTES) return@use null
                        chunkPos += r
                        if (chunkPos == chunkSize) {
                            chunks.add(currentChunk)
                            currentChunk = ByteArray(chunkSize)
                            chunkPos = 0
                        }
                    }
                    if (total <= 0) return@use null
                    val exact = ByteArray(total)
                    var dst = 0
                    for (c in chunks) {
                        System.arraycopy(c, 0, exact, dst, c.size)
                        dst += c.size
                    }
                    if (chunkPos > 0) {
                        System.arraycopy(currentChunk, 0, exact, dst, chunkPos)
                    }
                    chunks.clear()
                    val toHandOff = reserved
                    reserved = 0L
                    commitReservedDownloadAtomically(
                        key = cacheKey,
                        exactBytes = exact,
                        sanitizedContentType = ctype,
                        reservedToRelease = toHandOff,
                        pinForCaller = pinForCaller
                    )
                }
            }
            return null
        } finally {
            if (reserved > 0L) {
                synchronized(lruLock) {
                    inFlightReservedBytes.addAndGet(-reserved)
                    reconcileCeilingAndPeakLocked()
                }
            }
            downloadBufferGate.release()
        }
    }

    fun scheduleSlidingLookaheadAsync(
        context: Context,
        httpClient: OkHttpClient,
        playlistUpstreamUrl: String,
        playlistBody: String,
        referer: String,
        userAgent: String,
        currentSegmentUrl: String? = null,
        lookaheadCount: Int = DEFAULT_LOOKAHEAD_SEGMENTS
    ) {
        ensureInitialized(context)
        val segs = extractHlsSegmentUrlsPure(playlistBody, playlistUpstreamUrl).take(2500)
        if (segs.isEmpty()) return
        val idxMap = HashMap<String, Int>(segs.size * 2)
        segs.forEachIndexed { idx, sUrl -> idxMap.putIfAbsent(sUrl, idx) }
        val plKey = buildCacheKeyPure(playlistUpstreamUrl, referer, userAgent)
        synchronized(playlistIndexLock) {
            recentPlaylistsLru[plKey] = IndexedPlaylist(playlistUpstreamUrl, referer, userAgent, segs, idxMap)
        }
        val startIdx = if (currentSegmentUrl.isNullOrBlank()) {
            0
        } else {
            val found = idxMap[currentSegmentUrl] ?: -1
            if (found >= 0) found + 1 else 0
        }
        enqueuePrefetchTargets(context, httpClient, segs.drop(startIdx).take(lookaheadCount.coerceIn(1, 6)), referer, userAgent)
    }

    fun onSegmentServedTriggerLookaheadAsync(
        context: Context,
        httpClient: OkHttpClient,
        servedSegmentUrl: String,
        referer: String,
        userAgent: String,
        lookaheadCount: Int = DEFAULT_LOOKAHEAD_SEGMENTS
    ) {
        val nextTargets: List<String> = synchronized(playlistIndexLock) {
            var matched: List<String>? = null
            for (pl in recentPlaylistsLru.values) {
                if (pl.referer != referer.trim() || pl.userAgent != userAgent.trim()) continue
                val idx = pl.indexByUrl[servedSegmentUrl]
                if (idx != null && idx + 1 < pl.segments.size) {
                    matched = pl.segments.subList(idx + 1, minOf(pl.segments.size, idx + 1 + lookaheadCount.coerceIn(1, 6))).toList()
                    break
                }
            }
            matched ?: emptyList()
        }
        if (nextTargets.isNotEmpty()) {
            enqueuePrefetchTargets(context, httpClient, nextTargets, referer, userAgent)
        }
    }

    private fun enqueuePrefetchTargets(
        context: Context,
        httpClient: OkHttpClient,
        targets: List<String>,
        referer: String,
        userAgent: String
    ) {
        for (segUrl in targets) {
            val key = buildCacheKeyPure(segUrl, referer, userAgent)
            if (hasValidSegmentInLru(segUrl, referer, userAgent) || inFlightMap.containsKey(key)) continue
            scope.launch {
                prefetchGate.withPermit {
                    if (!hasValidSegmentInLru(segUrl, referer, userAgent) && !inFlightMap.containsKey(key)) {
                        val ok = runCatching {
                            prefetchSegmentToLruBlocking(
                                context = context,
                                httpClient = httpClient,
                                url = segUrl,
                                referer = referer,
                                userAgent = userAgent,
                                ttlMs = SEGMENT_TTL_MS
                            )
                        }.getOrDefault(false)
                        if (ok) {
                            prefetchedCounter.incrementAndGet()
                        }
                    }
                }
            }
        }
    }

    fun warmTopLiveChannelsAsync(context: Context, httpClient: OkHttpClient, userAgent: String) {
        ensureInitialized(context)
        val topStreams = YouTubeAndLiveTvCatalogEngine.builtInChannels
            .mapNotNull { it.streamUrl.takeIf { u -> ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(u) } }
            .distinct()
            .take(4)
        for (m3uUrl in topStreams) {
            scope.launch {
                prefetchGate.withPermit {
                    runCatching {
                        val req = Request.Builder().url(m3uUrl).header("User-Agent", userAgent).build()
                        val (finalUrl, body) = httpClient.newCall(req).execute().use { res ->
                            if (!res.isSuccessful) return@use "" to ""
                            val txt = res.body?.byteStream()?.use { ZeroAppTvCasterEngine.readBoundedPlaylistTextPure(it) }.orEmpty()
                            res.request.url.toString() to txt
                        }
                        if (body.isBlank()) return@runCatching
                        if (body.contains("#EXTINF", ignoreCase = true)) {
                            scheduleSlidingLookaheadAsync(
                                context = context,
                                httpClient = httpClient,
                                playlistUpstreamUrl = finalUrl,
                                playlistBody = body,
                                referer = "",
                                userAgent = userAgent,
                                lookaheadCount = 2
                            )
                        } else if (body.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                            val base = runCatching { URI(finalUrl) }.getOrNull()
                            val firstChild = body.lineSequence()
                                .map { it.trim() }
                                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                                ?.let { rel -> base?.let { runCatching { it.resolve(rel).toString() }.getOrNull() } ?: rel }
                            if (!firstChild.isNullOrBlank() && ZeroAppTvCasterEngine.isAllowedPublicUpstreamUrl(firstChild)) {
                                val (cUrl, cBody) = httpClient.newCall(
                                    Request.Builder().url(firstChild).header("User-Agent", userAgent).build()
                                ).execute().use { cr ->
                                    if (!cr.isSuccessful) "" to ""
                                    else cr.request.url.toString() to cr.body?.byteStream()?.use { ZeroAppTvCasterEngine.readBoundedPlaylistTextPure(it) }.orEmpty()
                                }
                                if (cBody.contains("#EXTINF", ignoreCase = true)) {
                                    scheduleSlidingLookaheadAsync(
                                        context = context,
                                        httpClient = httpClient,
                                        playlistUpstreamUrl = cUrl,
                                        playlistBody = cBody,
                                        referer = "",
                                        userAgent = userAgent,
                                        lookaheadCount = 2
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun writeEntryToHttpStream(
        entry: CacheEntry,
        rangeHeader: String?,
        headOnly: Boolean,
        cacheBadge: String,
        corsAndPnaHeaders: String,
        out: OutputStream
    ): Long {
        val total = entry.bytes.size.toLong()
        val safeCtype = sanitizeContentTypePure(entry.contentType, "video/mp2t")
        val safeBadge = if (cacheBadge == "COALESCED" || cacheBadge == "MISS" || cacheBadge == "PREFETCH") cacheBadge else "HIT"
        if (!rangeHeader.isNullOrBlank()) {
            val parsed = parseHttpByteRangePure(rangeHeader, total)
            if (parsed == null) {
                val hdr416 = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                    "Content-Range: bytes */$total\r\n" +
                    "Content-Length: 0\r\n" +
                    corsAndPnaHeaders +
                    "Connection: close\r\n\r\n"
                out.write(hdr416.toByteArray(Charsets.US_ASCII))
                out.flush()
                return 0L
            }
            val hdr206 = "HTTP/1.1 206 Partial Content\r\n" +
                "Content-Type: $safeCtype\r\n" +
                "Content-Length: ${parsed.sliceLength}\r\n" +
                "Content-Range: bytes ${parsed.start}-${parsed.endInclusive}/$total\r\n" +
                "Accept-Ranges: bytes\r\n" +
                "X-DuyBox-RamCache: $safeBadge\r\n" +
                "X-DuyBox-Prefetch: $safeBadge\r\n" +
                "transferMode.dlna.org: Streaming\r\n" +
                "contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n" +
                corsAndPnaHeaders +
                "Connection: close\r\n\r\n"
            out.write(hdr206.toByteArray(Charsets.US_ASCII))
            if (!headOnly) {
                out.write(entry.bytes, parsed.start.toInt(), parsed.sliceLength)
            }
            out.flush()
            return if (headOnly) 0L else parsed.sliceLength.toLong()
        }

        val hdr200 = "HTTP/1.1 200 OK\r\n" +
            "Content-Type: $safeCtype\r\n" +
            "Content-Length: $total\r\n" +
            "Accept-Ranges: bytes\r\n" +
            "X-DuyBox-RamCache: $safeBadge\r\n" +
            "X-DuyBox-Prefetch: $safeBadge\r\n" +
            "transferMode.dlna.org: Streaming\r\n" +
            "contentFeatures.dlna.org: DLNA.ORG_OP=01;DLNA.ORG_CI=0\r\n" +
            corsAndPnaHeaders +
            "Connection: close\r\n\r\n"
        out.write(hdr200.toByteArray(Charsets.US_ASCII))
        if (!headOnly) {
            out.write(entry.bytes)
        }
        out.flush()
        return if (headOnly) 0L else total
    }

    fun snapshotTelemetry(context: Context? = null): RamCacheTelemetry {
        if (context != null) refreshMemoryBudget(context)
        val rt = Runtime.getRuntime()
        val jvmUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L) / MB
        val jvmMax = rt.maxMemory() / MB
        val hits = hitCounter.get()
        val misses = missCounter.get()
        val totalReq = hits + misses
        val hitPct = if (totalReq > 0L) (hits.toDouble() * 100.0 / totalReq.toDouble()) else 0.0
        var entries = 0
        var usedNow = 0L
        var resNow = 0L
        var peakNow = 0L
        var budNow = 0L
        var targetNow = 0L
        var pinnedNow = 0
        synchronized(lruLock) {
            entries = lruMap.size
            usedNow = currentBytes.get()
            resNow = inFlightReservedBytes.get()
            peakNow = peakLiveAccountedBytes.get()
            budNow = maxBudgetBytes
            targetNow = targetAdmissionBudgetBytes
            pinnedNow = activePinnedEntriesCount.get().toInt()
        }
        return RamCacheTelemetry(
            usedBytes = usedNow,
            reservedBytes = resNow,
            peakLiveBytes = peakNow,
            budgetBytes = budNow,
            targetBudgetBytes = targetNow,
            cachedEntries = entries,
            pinnedEntries = pinnedNow,
            inFlightCount = inFlightMap.size,
            hitCount = hits,
            coalescedCount = coalescedCounter.get(),
            missCount = misses,
            prefetchedCount = prefetchedCounter.get(),
            hitRatePct = kotlin.math.round(hitPct * 10.0) / 10.0,
            phoneTotalRamMb = lastSysTotalBytes / MB,
            phoneAvailRamMb = lastSysAvailBytes / MB,
            jvmHeapUsedMb = jvmUsed,
            jvmHeapMaxMb = jvmMax
        )
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE ||
                level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                Log.w(TAG, "onTrimMemory($level): flushing 100% RAM Hyper-Cache cleanly")
                evictTo(0L)
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                Log.i(TAG, "onTrimMemory($level): trimming RAM Hyper-Cache to 50% target budget minus in-flight reservations")
                synchronized(lruLock) {
                    evictTo(((targetAdmissionBudgetBytes / 2L) - inFlightReservedBytes.get()).coerceAtLeast(0L))
                }
            }
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onLowMemory() {
        evictTo(0L)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {}
}
// [/VERIFIED-GOLDEN]
