package com.duytv.launcher.utils

import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Singleton HTTP Client siêu nhẹ kèm DNS-over-HTTPS (Cloudflare 1.1.1.1 / Google 8.8.8.8)
 * dùng bootstrap IP tĩnh để chống ISP chặn DNS và không tốn RAM trên Android 8 Sharp TV.
 */
object LauncherHttpClient {
    private const val DOH_CACHE_TTL_MS = 10L * 60L * 1000L
    private const val MAX_CACHE_ENTRIES = 64

    private data class CachedDnsEntry(val addresses: List<InetAddress>, val expiresAtMs: Long)

    private val dnsCache = ConcurrentHashMap<String, CachedDnsEntry>()

    private val bootstrapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(2, 1, TimeUnit.MINUTES))
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    private fun isPublicAddress(addr: InetAddress): Boolean =
        !(addr.isLoopbackAddress || addr.isAnyLocalAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress)

    private fun queryDoh(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        val cached = dnsCache[hostname]
        if (cached != null && cached.expiresAtMs > now && cached.addresses.isNotEmpty()) {
            return cached.addresses
        }

        val endpoints = listOf(
            "https://1.1.1.1/dns-query?name=$hostname&type=A",
            "https://8.8.8.8/resolve?name=$hostname&type=A"
        )
        for (url in endpoints) {
            try {
                val req = Request.Builder()
                    .url(url)
                    .header("Accept", "application/dns-json")
                    .build()
                bootstrapClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val raw = res.body?.string().orEmpty()
                    val answers = JSONObject(raw).optJSONArray("Answer") ?: return@use
                    val resolved = mutableListOf<InetAddress>()
                    for (i in 0 until answers.length()) {
                        val obj = answers.optJSONObject(i) ?: continue
                        if (obj.optInt("type", -1) != 1) continue
                        val ipStr = obj.optString("data", "").trim()
                        if (ipStr.isBlank()) continue
                        val addr = InetAddress.getByName(ipStr)
                        if (isPublicAddress(addr)) resolved.add(addr)
                    }
                    if (resolved.isNotEmpty()) {
                        if (dnsCache.size >= MAX_CACHE_ENTRIES) dnsCache.clear()
                        dnsCache[hostname] = CachedDnsEntry(resolved, now + DOH_CACHE_TTL_MS)
                        return resolved
                    }
                }
            } catch (_: Exception) {}
        }
        return emptyList()
    }

    private val dohDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val sysClean = try {
                Dns.SYSTEM.lookup(hostname)
                    .filter { isPublicAddress(it) }
                    .sortedBy { if (it is Inet4Address) 0 else 1 }
            } catch (_: UnknownHostException) {
                emptyList()
            }
            if (sysClean.isNotEmpty()) return sysClean

            val doh = queryDoh(hostname)
            if (doh.isNotEmpty()) return doh
            throw UnknownHostException("Unable to resolve host $hostname via system DNS or DoH")
        }
    }

    val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(dohDns)
            .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(7, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    fun getText(url: String, headers: Map<String, String> = emptyMap(), noCache: Boolean = false): String? {
        return try {
            val reqBuilder = Request.Builder().url(url)
            for ((k, v) in headers) reqBuilder.header(k, v)
            if (noCache) reqBuilder.header("Cache-Control", "no-cache")
            client.newCall(reqBuilder.build()).execute().use { res ->
                if (res.isSuccessful) res.body?.string() else null
            }
        } catch (_: Exception) {
            null
        }
    }
}
