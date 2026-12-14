package com.duytv.launcher.utils

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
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
        try {
            val apkFile = File(context.cacheDir, "DuyLauncher-update.apk")
            if (apkFile.exists()) apkFile.delete()

            val conn = URL(info.apkUrlCloud).openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            if (conn.responseCode !in 200..299) {
                withContext(Dispatchers.Main) { onError("Lỗi tải APK (${conn.responseCode})") }
                return@withContext
            }

            val totalBytes = conn.contentLengthLong.coerceAtLeast(1L)
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        output.write(buf, 0, r)
                        digest.update(buf, 0, r)
                        downloaded += r
                        val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(1, 99)
                        withContext(Dispatchers.Main) { onProgress(pct) }
                    }
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02X".format(it) }
            val expectedSha = info.sha256.trim().uppercase()
            if (expectedSha.length == 64 && expectedSha != actualSha) {
                apkFile.delete()
                withContext(Dispatchers.Main) { onError("Sai mã kiểm tra SHA-256, hủy cài đặt!") }
                return@withContext
            }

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
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { onError("Lỗi cập nhật: ${e.message ?: "Không xác định"}") }
        }
    }
}
