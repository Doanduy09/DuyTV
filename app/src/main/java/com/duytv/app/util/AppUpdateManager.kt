package com.duytv.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.duytv.app.BuildConfig
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class AppVersionInfo(
    val versionCode: Int = 0,
    val versionName: String = "",
    val apkUrlLan: String = "",
    val apkUrlCloud: String = "https://github.com/Doanduy09/DuyTV/releases/latest/download/DuyTV-Full-Latest.apk",
    val releaseNotes: String = "",
    val sha256: String? = null
)

object AppUpdateManager {
    private const val CLOUD_VERSION_URL = "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/version.json"
    private const val CLOUD_VERSION_CDN_MIRROR = "https://cdn.jsdelivr.net/gh/Doanduy09/DuyTV@main/config/version.json"
    private const val LATEST_RELEASE_APK_URL = "https://github.com/Doanduy09/DuyTV/releases/latest/download/DuyTV-Full-Latest.apk"
    private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")

    private val gson = Gson()
    private val downloadMutex = Mutex()

    private val cloudClient: OkHttpClient by lazy {
        SharedHttpClients.newClientBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        SharedHttpClients.newClientBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    internal fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(16 * 1024)
            var n: Int
            while (fis.read(buf).also { n = it } != -1) {
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal fun isValidSha256(expectedSha256: String?): Boolean {
        val clean = expectedSha256?.trim()?.lowercase() ?: return false
        return SHA256_HEX_REGEX.matches(clean)
    }

    internal fun verifyRequiredSha256(file: File, expectedSha256: String?): Boolean {
        val cleanExpected = expectedSha256?.trim()?.lowercase() ?: return false
        if (!SHA256_HEX_REGEX.matches(cleanExpected)) return false
        return try {
            computeFileSha256(file).equals(cleanExpected, ignoreCase = true)
        } catch (_: Exception) {
            false
        }
    }

    internal fun verifyOptionalSha256(file: File, expectedSha256: String?): Boolean =
        verifyRequiredSha256(file, expectedSha256)

    internal fun hasVerifiedCachedApk(file: File, expectedSha256: String?, minBytes: Long = 1_000_000L): Boolean {
        return try {
            file.exists() && file.length() >= minBytes && verifyRequiredSha256(file, expectedSha256)
        } catch (_: Exception) {
            false
        }
    }

    private const val PREFS_NAME = "duytv_update_prefs"
    private const val KEY_LAST_CHECK_TIME = "last_check_timestamp"
    private const val KEY_IGNORED_VERSION = "ignored_version_code"
    private const val COOLDOWN_HOURS_MS = 12 * 60 * 60 * 1000L // Tối thiểu 12 tiếng giữa 2 lần tự động kiểm tra

    private fun getPrefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun shouldAutoCheck(context: Context): Boolean {
        val lastCheck = getPrefs(context).getLong(KEY_LAST_CHECK_TIME, 0L)
        val now = System.currentTimeMillis()
        return (now - lastCheck) >= COOLDOWN_HOURS_MS
    }

    fun recordCheckSuccess(context: Context) {
        getPrefs(context).edit()
            .putLong(KEY_LAST_CHECK_TIME, System.currentTimeMillis())
            .apply()
    }

    fun setIgnoredVersion(context: Context, versionCode: Int) {
        getPrefs(context).edit()
            .putInt(KEY_IGNORED_VERSION, versionCode)
            .apply()
    }

    fun isVersionIgnored(context: Context, versionCode: Int): Boolean {
        return getPrefs(context).getInt(KEY_IGNORED_VERSION, -1) == versionCode
    }

    fun getCurrentVersionCode(context: Context? = null): Int {
        return try {
            BuildConfig.VERSION_CODE
        } catch (_: Exception) {
            try {
                if (context != null) {
                    val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        pInfo.longVersionCode.toInt()
                    } else {
                        @Suppress("DEPRECATION")
                        pInfo.versionCode
                    }
                } else 73
            } catch (_: Exception) {
                73
            }
        }
    }

    fun getCurrentVersionName(context: Context? = null): String {
        return try {
            BuildConfig.VERSION_NAME
        } catch (_: Exception) {
            try {
                context?.packageManager?.getPackageInfo(context.packageName, 0)?.versionName ?: "2.5.7"
            } catch (_: Exception) {
                "2.5.7"
            }
        }
    }

    suspend fun checkForUpdate(): AppVersionInfo? = withContext(Dispatchers.IO) {
        for (baseUrl in listOf(CLOUD_VERSION_URL, CLOUD_VERSION_CDN_MIRROR)) {
            try {
                val req = Request.Builder()
                    .url("$baseUrl?t=${System.currentTimeMillis()}")
                    .header("Cache-Control", "no-cache")
                    .build()
                cloudClient.newCall(req).execute().use { res ->
                    if (res.isSuccessful) {
                        val body = res.body?.string()
                        if (!body.isNullOrBlank() && !HlsAdBlockEngine.isIspHtmlBlockPageResponse(res.header("Content-Type"), body)) {
                            val parsed = gson.fromJson(body, AppVersionInfo::class.java)
                            if (parsed != null && parsed.versionCode > 0) {
                                return@withContext parsed
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
            }
        }
        null
    }

    @Suppress("USELESS_ELVIS")
    private fun buildCandidateApkUrls(versionInfo: AppVersionInfo, ts: Long): List<String> {
        val lanUrl = (versionInfo.apkUrlLan as String?).orEmpty().trim()
        val cloudUrl = (versionInfo.apkUrlCloud as String?).orEmpty().trim()
        val rawUrls = listOfNotNull(
            lanUrl.takeIf { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) },
            cloudUrl.takeIf { it.startsWith("https://", ignoreCase = true) },
            LATEST_RELEASE_APK_URL
        ).distinct()
        return rawUrls.map { u -> if (u.contains("?")) "$u&t=$ts" else "$u?t=$ts" }
    }

    suspend fun preDownloadIfNeeded(context: Context, versionInfo: AppVersionInfo): Boolean = withContext(Dispatchers.IO) {
        if (!isValidSha256(versionInfo.sha256)) return@withContext false
        downloadMutex.withLock {
            val outFile = File(context.cacheDir, "DuyTV-ota-update.apk")
            if (hasVerifiedCachedApk(outFile, versionInfo.sha256)) return@withLock true
            if (context.cacheDir.usableSpace < 150L * 1024 * 1024) return@withLock false

            val tmpFile = File(context.cacheDir, "DuyTV-ota-update.apk.tmp")
            try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}

            val candidateUrls = buildCandidateApkUrls(versionInfo, System.currentTimeMillis())
            for (url in candidateUrls) {
                try {
                    val req = Request.Builder().url(url).header("Cache-Control", "no-cache").build()
                    downloadClient.newCall(req).execute().use { res ->
                        if (!res.isSuccessful) return@use
                        val body = res.body ?: return@use
                        body.byteStream().use { input ->
                            FileOutputStream(tmpFile).use { output ->
                                input.copyTo(output, 32 * 1024)
                                output.flush()
                            }
                        }
                        if (hasVerifiedCachedApk(tmpFile, versionInfo.sha256)) {
                            if (outFile.exists()) outFile.delete()
                            if (tmpFile.renameTo(outFile)) return@withLock true
                        } else {
                            tmpFile.delete()
                        }
                    }
                } catch (e: Exception) {
                    try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}
                    if (e is kotlinx.coroutines.CancellationException) throw e
                }
            }
            false
        }
    }

    suspend fun downloadAndInstallApk(
        context: Context,
        versionInfo: AppVersionInfo,
        onProgress: (Int) -> Unit,
        onError: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (!isValidSha256(versionInfo.sha256)) {
            withContext(Dispatchers.Main) {
                onError("Thiếu chữ ký kiểm chứng SHA-256 của gói cập nhật. Vui lòng thử lại sau.")
            }
            return@withContext
        }
        val outFile = File(context.cacheDir, "DuyTV-ota-update.apk")
        val readyToInstall = downloadMutex.withLock {
            if (hasVerifiedCachedApk(outFile, versionInfo.sha256)) {
                true
            } else if (context.cacheDir.usableSpace < 80L * 1024 * 1024) {
                withContext(Dispatchers.Main) {
                    onError("Bộ nhớ máy còn quá ít (< 80MB) để tải gói cập nhật.")
                }
                return@withContext
            } else {
                val tmpFile = File(context.cacheDir, "DuyTV-ota-update.apk.dl.tmp")
                try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}
                val candidateUrls = buildCandidateApkUrls(versionInfo, System.currentTimeMillis())
                var downloadedSuccess = false
                for (url in candidateUrls) {
                    try {
                        val req = Request.Builder()
                            .url(url)
                            .header("Cache-Control", "no-cache")
                            .build()
                        downloadClient.newCall(req).execute().use { res ->
                            if (!res.isSuccessful) return@use
                            val body = res.body ?: return@use
                            val totalBytes = body.contentLength()
                            var totalRead = 0L
                            body.byteStream().use { input ->
                                FileOutputStream(tmpFile).use { output ->
                                    val buffer = ByteArray(32 * 1024)
                                    var bytesRead: Int
                                    var lastProgress = -1
                                    while (input.read(buffer).also { bytesRead = it } != -1) {
                                        output.write(buffer, 0, bytesRead)
                                        totalRead += bytesRead
                                        if (totalBytes > 0) {
                                            val pct = ((totalRead * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                            if (pct != lastProgress) {
                                                lastProgress = pct
                                                withContext(Dispatchers.Main) { onProgress(pct) }
                                            }
                                        }
                                    }
                                    output.flush()
                                }
                            }
                            val sizeMatches = totalBytes <= 0L || totalRead == totalBytes
                            if (sizeMatches && hasVerifiedCachedApk(tmpFile, versionInfo.sha256)) {
                                if (outFile.exists()) outFile.delete()
                                downloadedSuccess = tmpFile.renameTo(outFile)
                            } else {
                                android.util.Log.w("AppUpdateManager", "OTA APK invalid size or SHA-256 mismatch from $url (size=${tmpFile.length()})")
                                try { tmpFile.delete() } catch (_: Exception) {}
                            }
                        }
                        if (downloadedSuccess) break
                    } catch (e: Exception) {
                        try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        android.util.Log.w("AppUpdateManager", "OTA download failed from $url: ${e.message}")
                    }
                }
                if (!downloadedSuccess) {
                    try { if (tmpFile.exists()) tmpFile.delete() } catch (_: Exception) {}
                }
                downloadedSuccess && outFile.exists()
            }
        }

        if (!readyToInstall) {
            withContext(Dispatchers.Main) {
                onError("Không thể tải gói cập nhật. Vui lòng kiểm tra kết nối mạng Wi-Fi.")
            }
            return@withContext
        }

        withContext(Dispatchers.Main) {
            onProgress(100)
            triggerInstallIntent(context, outFile, onError)
        }
    }

    fun triggerInstallIntent(context: Context, apkFile: File, onError: (String) -> Unit) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (!context.packageManager.canRequestPackageInstalls()) {
                    val permCandidates = listOf(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${context.packageName}")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        Intent(Settings.ACTION_SECURITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    val pm = context.packageManager
                    for (candidate in permCandidates) {
                        val resolved = try { pm.resolveActivity(candidate, 0) } catch (_: Exception) { null }
                        if (resolved != null && !VoiceTakeoverManager.isStubSettingsComponent(
                                resolved.activityInfo?.packageName,
                                resolved.activityInfo?.name
                            )
                        ) {
                            try {
                                context.startActivity(candidate)
                                onError("Vui lòng bật 'Cho phép cài đặt từ nguồn này' 1 lần duy nhất rồi bấm Cập nhật lại.")
                                return
                            } catch (_: Exception) {}
                        }
                    }
                    // Nếu Android TV / FPT Box không có màn hình Settings thật (hoặc chỉ có Stub), tiếp tục gọi bộ cài trực tiếp
                }
            }

            val apkUri: Uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )

            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            @Suppress("DEPRECATION")
            val legacyInstallIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                data = apkUri
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
                putExtra(Intent.EXTRA_RETURN_RESULT, false)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    context.startActivity(viewIntent)
                } catch (_: Exception) {
                    context.startActivity(legacyInstallIntent)
                }
            } else {
                try {
                    context.startActivity(legacyInstallIntent)
                } catch (_: Exception) {
                    context.startActivity(viewIntent)
                }
            }
        } catch (e: Exception) {
            onError("Không thể mở trình cài đặt: ${e.localizedMessage ?: "Lỗi hệ thống"}")
        }
    }
}
