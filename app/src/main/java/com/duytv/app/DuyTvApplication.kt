package com.duytv.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.duytv.app.data.AppCacheManager
import com.duytv.app.data.MovieRepository
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

// [VERIFIED-GOLDEN: app-ram-trim-guard-v212 | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
class DuyTvApplication : Application(), ImageLoaderFactory {
    @Volatile
    private var appImageLoader: ImageLoader? = null

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= TRIM_MEMORY_BACKGROUND -> {
                try { appImageLoader?.memoryCache?.clear() } catch (_: Exception) {}
                // ConcurrentHashMap <= 128 mục, dọn lock-free tức thì (~5µs) không cần tạo luồng phụ
                try { com.duytv.app.util.HlsAdBlockEngine.purgeExpiredDnsCache() } catch (_: Exception) {}
            }
            level == TRIM_MEMORY_UI_HIDDEN -> {
                try { appImageLoader?.memoryCache?.clear() } catch (_: Exception) {}
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        // Crash Diagnostics: Ghi log lỗi chi tiết trước khi bàn giao lại cho hệ thống (tránh tạo zombie thread)
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            android.util.Log.e("CrashShield", "Uncaught exception on thread ${thread.name}: ${throwable.message}", throwable)
            defaultHandler?.uncaughtException(thread, throwable)
        }
        // Dọn sạch Coil disk cache cũ 1 lần duy nhất khi nâng cấp sang logo bundled offline để xóa ảnh Imgur removed.png
        try {
            val prefs = getSharedPreferences("duytv_app_prefs", MODE_PRIVATE)
            if (prefs.getInt("logo_cache_epoch", 0) < 3) {
                cacheDir.resolve("image_cache").deleteRecursively()
                prefs.edit().putInt("logo_cache_epoch", 3).apply()
            }
        } catch (_: Exception) {}

        AppCacheManager.init(this, MovieRepository.getVerifiedOfficialChannels())
        com.duytv.app.util.GeminiVoiceClient.init(this)

        // Nạp lịch phát sóng EPG Việt Nam thời gian thực từ đĩa & đồng bộ ngầm (không cản Cold Start)
        val appCtx = applicationContext
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            com.duytv.app.data.EpgManager.initAndRefreshAsync(appCtx)
        }, 800L)

        // Lazy-start các máy chủ LAN/DLNA ở luồng nền sau khi UI sẵn sàng để không chậm Cold Start;
        // Chỉ tự động giữ máy chủ LAN 24/7 trên Android TV (tránh hao pin trên Điện thoại / Tablet).
        if (com.duytv.app.util.HardwareOptimizer.isTvDevice(appCtx)) {
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                com.duytv.app.util.LanCommandReceiver.start(appCtx)
                com.duytv.app.util.LanMediaServer.start(appCtx)
                com.duytv.app.util.DlnaMediaRenderer.start(appCtx)
                com.duytv.app.service.LanCastKeepAliveService.startIfTvDevice(appCtx)
            }, 600L)
        }
    }

    override fun newImageLoader(): ImageLoader {
        val imageHttpClient = com.duytv.app.util.SharedHttpClients.newClientBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/124.0.0.0 Safari/537.36")
                    .build()
                chain.proceed(req)
            }
            .build()

        val hwProfile = com.duytv.app.util.HardwareOptimizer.getProfile(this)
        val ramCacheBytes = when {
            hwProfile.totalRamMb <= 1300L -> 8 * 1024 * 1024 // 8MB cho TV Box 1GB RAM (TX3 Mini, X96 Mini)
            hwProfile.isLowRamDevice -> 12 * 1024 * 1024 // 12MB RAM cho TV 1.5GB - 2GB RAM (Sharp, TCL, Chromecast 4K)
            hwProfile.totalRamMb >= 5500L -> 64 * 1024 * 1024 // 64MB RAM cho Tablet 3.2K 144Hz (Xiaomi Pad 7 Pro) & Z Fold
            else -> 24 * 1024 * 1024 // 24MB RAM cho TV Box cao cấp (Nvidia Shield 3GB, Mecool 4GB)
        }
        val diskCacheBytes = if (hwProfile.isLowRamDevice) 50L * 1024 * 1024 else 100L * 1024 * 1024
        return ImageLoader.Builder(this)
            .okHttpClient(imageHttpClient)
            .allowHardware(hwProfile.allowHardwareBitmaps)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(ramCacheBytes)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(diskCacheBytes)
                    .build()
            }
            .allowRgb565(true) // Dùng RGB_565 cho ảnh JPEG poster (tiết kiệm 50% RAM) nhưng giữ kênh trong suốt Alpha cho logo PNG truyền hình
            .crossfade(false)
            .respectCacheHeaders(false) // Cache triệt để poster phim & logo kênh để lướt siêu mượt 60fps
            .build()
            .also { appImageLoader = it }
    }
}
