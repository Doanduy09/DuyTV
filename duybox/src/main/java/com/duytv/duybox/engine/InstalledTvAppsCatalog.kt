package com.duytv.duybox.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Danh Mục Ứng Dụng TV Box Thật Đã Cài Trên Máy (chuẩn Google TV / NVIDIA SHIELD / Apple TV):
 * - Quét toàn bộ ứng dụng có thể mở (LAUNCHER & LEANBACK_LAUNCHER) kèm icon thật.
 * - Ưu tiên ghim lên đầu các app giải trí TV Box: DuyTV, YouTube, SmartTube, Netflix, Spotify, Chrome, Ảnh.
 */
object InstalledTvAppsCatalog {

    data class TvAppEntry(
        val packageName: String,
        val label: String,
        val icon: ImageBitmap? = null
    )

    private val PRIORITY_PACKAGES = listOf(
        "com.duytv.app",
        "com.liskovsoft.smarttubetv.beta",
        "com.google.android.youtube.tv",
        "com.google.android.youtube",
        "com.netflix.mediaclient",
        "com.spotify.music",
        "com.android.chrome",
        "com.sec.android.app.sbrowser",
        "com.google.android.apps.photos",
        "com.sec.android.gallery3d",
        "com.mxtech.videoplayer.ad",
        "org.videolan.vlc"
    )

    internal fun rankTvBoxApps(entries: List<TvAppEntry>): List<TvAppEntry> {
        return entries.sortedWith(
            compareBy<TvAppEntry> { entry ->
                val idx = PRIORITY_PACKAGES.indexOf(entry.packageName)
                if (idx >= 0) idx else Int.MAX_VALUE
            }.thenBy { it.label.lowercase() }
        )
    }

    fun loadInstalledApps(context: Context): List<TvAppEntry> {
        val pm = context.packageManager
        val selfPkg = context.packageName
        val seen = linkedMapOf<String, TvAppEntry>()

        val intents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        )
        for (queryIntent in intents) {
            val resolved = try {
                pm.queryIntentActivities(queryIntent, PackageManager.MATCH_ALL)
            } catch (_: Exception) {
                emptyList()
            }
            for (ri in resolved) {
                val pkg = ri.activityInfo?.packageName ?: continue
                if (pkg == selfPkg || seen.containsKey(pkg)) continue
                val label = try {
                    ri.loadLabel(pm).toString().trim().ifBlank { pkg.substringAfterLast('.') }
                } catch (_: Exception) {
                    pkg.substringAfterLast('.')
                }
                val bmp = try {
                    drawableToImageBitmap(ri.loadIcon(pm), 96)
                } catch (_: Exception) {
                    null
                }
                seen[pkg] = TvAppEntry(packageName = pkg, label = label, icon = bmp)
            }
        }
        return rankTvBoxApps(seen.values.toList())
    }

    fun launchInstalledApp(context: Context, packageName: String): Boolean {
        if (packageName == "com.duytv.app") {
            return CecAndTvControlBridge.launchDuyTvApp(context)
        }
        val pm = context.packageManager
        val intent = pm.getLeanbackLaunchIntentForPackage(packageName)
            ?: pm.getLaunchIntentForPackage(packageName)
            ?: return false
        val extId = DuyBoxHardwareCore.findExternalDisplayId(context)
        return if (extId != null) {
            DuyBoxHardwareCore.launchActivityOnDisplay(context, intent, extId)
        } else {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun drawableToImageBitmap(drawable: Drawable, sizePx: Int): ImageBitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null &&
            drawable.bitmap.width <= sizePx * 2 && drawable.bitmap.height <= sizePx * 2
        ) {
            return drawable.bitmap.asImageBitmap()
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, sizePx, sizePx)
        drawable.draw(canvas)
        return bitmap.asImageBitmap()
    }
}
