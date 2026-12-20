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
    const val MAX_CACHEABLE_SEGMENT_BYTES = 6 * 1024 * 1024 // 6 MiB/segment; file >6 MiB tự động stream-through 32KB
    private const val SEGMENT_TTL_MS = 180_000L
    private const val DEFAULT_LOOKAHEAD_SEGMENTS = 4

    data class CacheEntry(
        val bytes: ByteArray,
        val contentType: String,
        val fetchedAtMs: Long = System.currentTimeMillis()
    )

    data class HttpByteRange(
        val start: Long,
        val endInclusive: Long,
        val totalLength: Long
    ) {
        val sliceLength: Int get() = (endInclusive - start + 1L).toInt()
    }

    data class RamCacheTelemetry(
        val usedBytes: Long,
        val budgetBytes: Long,
        val cachedEntries: Int,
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

    private class ZeroCopyByteArrayBuffer(initialCapacity: Int) : ByteArrayOutputStream(initialCapacity) {
        fun toExactByteArray(): ByteArray = if (count == buf.size) buf else super.toByteArray()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lruLock = Any()
    private val lruMap = object : LinkedHashMap<String, CacheEntry>(128, 0.75f, true) {}
    private val playlistIndexLock = Any()
    private val recentPlaylistsLru = object : LinkedHashMap<String, IndexedPlaylist>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, IndexedPlaylist>?): Boolean = size > 8
    }
    private val inFlightMap = ConcurrentHashMap<String, CompletableFuture<CacheEntry?>>()
    private val prefetchGate = Semaphore(4)
    private val downloadBufferGate = java.util.concurrent.Semaphore(6)
    private val callbacksRegistered = AtomicBoolean(false)

    private val currentBytes = AtomicLong(0L)
    private val inFlightReservedBytes = AtomicLong(0L)
    private val hitCounter = AtomicLong(0L)
    private val coalescedCounter = AtomicLong(0L)
    private val missCounter = AtomicLong(0L)
    private val prefetchedCounter = AtomicLong(0L)

    @Volatile private var maxBudgetBytes: Long = 96L * MB
    @Volatile private var lastSysTotalBytes: Long = 0L
    @Volatile private var lastSysAvailBytes: Long = 0L
    @Volatile private var lastBudgetRefreshAtMs: Long = 0L

    internal fun buildCacheKeyPure(url: String, referer: String = "", userAgent: String = ""): String {
        return "${url.trim()}\n${referer.trim()}\n${userAgent.trim()}"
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
        maxBudgetBytes = nextBudget
        evictTo((nextBudget - inFlightReservedBytes.get()).coerceAtLeast(0L))
        return nextBudget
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
            currentBytes.addAndGet(-entry.bytes.size.toLong())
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

    internal fun resetForUnitTest(budgetBytes: Long = 96L * MB) {
        synchronized(lruLock) {
            lruMap.clear()
            currentBytes.set(0L)
        }
        synchronized(playlistIndexLock) {
            recentPlaylistsLru.clear()
        }
        inFlightMap.clear()
        inFlightReservedBytes.set(0L)
        hitCounter.set(0L)
        coalescedCounter.set(0L)
        missCounter.set(0L)
        prefetchedCounter.set(0L)
        maxBudgetBytes = budgetBytes
    }

    internal fun putEntryForTestOrRuntime(
        url: String,
        entry: CacheEntry,
        referer: String = "",
        userAgent: String = ""
    ) {
        if (entry.bytes.isEmpty() || entry.bytes.size > MAX_CACHEABLE_SEGMENT_BYTES) return
        if (entry.bytes.size.toLong() > maxBudgetBytes / 2L) return
        val key = buildCacheKeyPure(url, referer, userAgent)
        synchronized(lruLock) {
            lruMap.remove(key)?.let { old -> currentBytes.addAndGet(-old.bytes.size.toLong()) }
            lruMap[key] = entry
            currentBytes.addAndGet(entry.bytes.size.toLong())
        }
        evictTo((maxBudgetBytes - inFlightReservedBytes.get()).coerceAtLeast(0L))
    }

    private fun evictTo(targetBytes: Long) = synchronized(lruLock) {
        val safeTarget = targetBytes.coerceAtLeast(0L)
        val iter = lruMap.entries.iterator()
        while (currentBytes.get() > safeTarget && iter.hasNext()) {
            val evicted = iter.next().value
            iter.remove()
            currentBytes.addAndGet(-evicted.bytes.size.toLong())
        }
        if (safeTarget == 0L) {
            lruMap.clear()
            currentBytes.set(0L)
        }
    }

    /**
     * Lấy tức thì từ RAM (`HIT`), gộp luồng nguyên tử 1-bước `putIfAbsent` (`COALESCED`), hoặc tải mới có kiểm soát ngân sách (`MISS`).
     * Nếu luồng đang chạy trả về `null` hoặc quá hạn chờ, trả thẳng `null to "MISS"` để `serveStreamProxy` stream-through 32KB (0 mở tải đệm trùng!).
     */
    fun getOrFetchBlocking(
        context: Context,
        httpClient: OkHttpClient,
        url: String,
        referer: String,
        userAgent: String,
        ttlMs: Long = SEGMENT_TTL_MS,
        countStats: Boolean = true
    ): Pair<CacheEntry?, String> {
        ensureInitialized(context)
        peekValidSegment(url, referer, userAgent, ttlMs)?.let { hit ->
            if (countStats) hitCounter.incrementAndGet()
            return hit to "HIT"
        }

        val key = buildCacheKeyPure(url, referer, userAgent)
        val future = CompletableFuture<CacheEntry?>()
        val existing = inFlightMap.putIfAbsent(key, future)
        if (existing != null) {
            val awaited = runCatching { existing.get(9_000L, TimeUnit.MILLISECONDS) }.getOrNull()
            if (awaited != null) {
                if (countStats) {
                    hitCounter.incrementAndGet()
                    coalescedCounter.incrementAndGet()
                }
                return awaited to "COALESCED"
            }
            return null to "MISS"
        }

        var result: CacheEntry? = null
        try {
            result = downloadCacheableObject(httpClient, url, referer, userAgent)
            if (result != null) {
                putEntryForTestOrRuntime(url, result, referer, userAgent)
            }
            if (countStats) missCounter.incrementAndGet()
            return result to "MISS"
        } finally {
            future.complete(result)
            inFlightMap.remove(key, future)
        }
    }

    private fun downloadCacheableObject(
        httpClient: OkHttpClient,
        url: String,
        referer: String,
        userAgent: String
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
                    if (declaredLen > MAX_CACHEABLE_SEGMENT_BYTES) return@use null
                    reserved = if (declaredLen in 1L..MAX_CACHEABLE_SEGMENT_BYTES.toLong()) declaredLen else (2L * MB)
                    val totalReserved = inFlightReservedBytes.addAndGet(reserved)
                    evictTo((maxBudgetBytes - totalReserved).coerceAtLeast(0L))

                    val inp = res.body?.byteStream() ?: return@use null
                    val initCap = if (declaredLen in 1024..MAX_CACHEABLE_SEGMENT_BYTES.toLong()) declaredLen.toInt() else 256 * 1024
                    val baos = ZeroCopyByteArrayBuffer(initCap)
                    val buf = ByteArray(32 * 1024)
                    var total = 0
                    while (true) {
                        val r = inp.read(buf)
                        if (r <= 0) break
                        total += r
                        if (total > MAX_CACHEABLE_SEGMENT_BYTES) return@use null
                        baos.write(buf, 0, r)
                    }
                    if (total <= 0) return@use null
                    val ctype = res.header("Content-Type") ?: "video/mp2t"
                    CacheEntry(bytes = baos.toExactByteArray(), contentType = ctype)
                }
            }
            return null
        } finally {
            if (reserved > 0L) inFlightReservedBytes.addAndGet(-reserved)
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
            if (peekValidSegment(segUrl, referer, userAgent) != null || inFlightMap.containsKey(key)) continue
            scope.launch {
                prefetchGate.withPermit {
                    if (peekValidSegment(segUrl, referer, userAgent) == null && !inFlightMap.containsKey(key)) {
                        val (fetched, _) = runCatching {
                            getOrFetchBlocking(
                                context = context,
                                httpClient = httpClient,
                                url = segUrl,
                                referer = referer,
                                userAgent = userAgent,
                                ttlMs = SEGMENT_TTL_MS,
                                countStats = false
                            )
                        }.getOrDefault(null to "ERR")
                        if (fetched != null) {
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
                "Content-Type: ${entry.contentType}\r\n" +
                "Content-Length: ${parsed.sliceLength}\r\n" +
                "Content-Range: bytes ${parsed.start}-${parsed.endInclusive}/$total\r\n" +
                "Accept-Ranges: bytes\r\n" +
                "X-DuyBox-RamCache: $cacheBadge\r\n" +
                "X-DuyBox-Prefetch: $cacheBadge\r\n" +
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
            "Content-Type: ${entry.contentType}\r\n" +
            "Content-Length: $total\r\n" +
            "Accept-Ranges: bytes\r\n" +
            "X-DuyBox-RamCache: $cacheBadge\r\n" +
            "X-DuyBox-Prefetch: $cacheBadge\r\n" +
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
        val entries = synchronized(lruLock) { lruMap.size }
        return RamCacheTelemetry(
            usedBytes = currentBytes.get(),
            budgetBytes = maxBudgetBytes,
            cachedEntries = entries,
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
                Log.i(TAG, "onTrimMemory($level): trimming RAM Hyper-Cache to 50% budget")
                evictTo(maxBudgetBytes / 2L)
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
