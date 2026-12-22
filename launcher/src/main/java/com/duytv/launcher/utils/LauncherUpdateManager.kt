package com.duytv.launcher.utils

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class LauncherVersionInfo(
    val versionCode: Int,
    val versionName: String,
    val sha256: String,
    val apkUrlCloud: String,
    val releaseNotes: String
)

object LauncherUpdateManager {
    private const val VERSION_URL =
        "https://raw.githubusercontent.com/Doanduy09/DuyTV/main/config/launcher_version.json"

    fun getCurrentVersionCode(context: Context): Int {
        return try {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pInfo.longVersionCode.toInt()
            } else {
                @Suppress("DEPRECATION")
                pInfo.versionCode
            }
        } catch (_: Exception) {
            1
        }
    }

    fun getCurrentVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }

    suspend fun checkForUpdate(): LauncherVersionInfo? = withContext(Dispatchers.IO) {
        try {
            val conn = URL(VERSION_URL).openConnection() as HttpURLConnection
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", "DuyLauncher-OTA")
            if (conn.responseCode in 200..299) {
                val raw = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(raw)
                return@withContext LauncherVersionInfo(
                    versionCode = json.optInt("versionCode", 1),
                    versionName = json.optString("versionName", "1.0"),
                    sha256 = json.optString("sha256", ""),
                    apkUrlCloud = json.optString("apkUrlCloud", ""),
                    releaseNotes = json.optString("releaseNotes", "")
                )
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadAndInstall(
        context: Context,
        info: LauncherVersionInfo,
        onProgress: (Int) -> Unit,
        onError: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (info.apkUrlCloud.isBlank()) {
            withContext(Dispatchers.Main) { onError("Chưa có link APK trên máy chủ") }
            return@withContext
        }
        val expectedSha = info.sha256.trim().uppercase()
        if (!expectedSha.matches(Regex("^[0-9A-F]{64}$"))) {
            withContext(Dispatchers.Main) { onError("Thiếu hoặc sai định dạng mã SHA-256 trên máy chủ, hủy cập nhật!") }
            return@withContext
        }
        val apkFile = File(context.cacheDir, "DuyLauncher-update.apk")
        var verified = false
        var conn: HttpURLConnection? = null
        try {
            if (apkFile.exists()) apkFile.delete()

            conn = (URL(info.apkUrlCloud).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 10_000
                readTimeout = 20_000
            }
            if (conn.responseCode !in 200..299) {
                withContext(Dispatchers.Main) { onError("Lỗi tải APK (${conn.responseCode})") }
                return@withContext
            }

            val totalBytes = conn.contentLengthLong.coerceAtLeast(1L)
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        ensureActive()
                        val r = input.read(buf)
                        if (r <= 0) break
                        output.write(buf, 0, r)
                        digest.update(buf, 0, r)
                        downloaded += r
                        val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(1, 99)
                        if (pct != lastPct) {
                            lastPct = pct
                            withContext(Dispatchers.Main) { onProgress(pct) }
                        }
                    }
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02X".format(it) }
            if (expectedSha != actualSha) {
                withContext(Dispatchers.Main) { onError("Sai mã kiểm tra SHA-256, hủy cài đặt!") }
                return@withContext
            }
            verified = true

            withContext(Dispatchers.Main) {
                onProgress(100)
                val uri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(installIntent)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { onError("Lỗi cập nhật: ${e.message ?: "Không xác định"}") }
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
            if (!verified) {
                try { apkFile.delete() } catch (_: Exception) {}
            }
        }
    }
}
