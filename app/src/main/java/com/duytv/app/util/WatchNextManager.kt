package com.duytv.app.util

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import com.duytv.app.MainActivity

/**
 * Tích hợp hàng "Tiếp tục xem" (Watch Next) ngay ngoài màn hình chính Android TV / Google TV / NVIDIA SHIELD:
 * - Tự động bỏ qua an toàn trên điện thoại/tablet hoặc Android < 8.0.
 */
@SuppressLint("RestrictedApi")
object WatchNextManager {
    private const val TAG = "WatchNextManager"

    fun publishContinueWatching(
        context: Context,
        slug: String,
        title: String,
        episodeName: String,
        posterUrl: String?,
        positionMs: Long,
        durationMs: Long,
        isLive: Boolean
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!HardwareOptimizer.isTvDevice(context)) return
        if (title.isBlank() || slug.isBlank()) return

        Thread({
            try {
                val appCtx = context.applicationContext
                val cr = appCtx.contentResolver
                val internalId = "duytv_$slug"

                // Xóa bản cũ trùng internalProviderId nếu có để tránh trùng thẻ trên màn hình chính TV
                val existingId = findExistingWatchNextId(appCtx, internalId)

                val launchUri = Uri.Builder()
                    .scheme("duytv")
                    .authority("play")
                    .appendQueryParameter("slug", slug)
                    .appendQueryParameter("title", title)
                    .build()

                val builder = WatchNextProgram.Builder()
                    .setType(
                        if (isLive) TvContractCompat.WatchNextPrograms.TYPE_CHANNEL
                        else TvContractCompat.WatchNextPrograms.TYPE_MOVIE
                    )
                    .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                    .setLastEngagementTimeUtcMillis(System.currentTimeMillis())
                    .setTitle(title)
                    .setDescription(episodeName.ifBlank { if (isLive) "Truyền hình trực tiếp" else "DuyTV 4K" })
                    .setInternalProviderId(internalId)
                    .setIntentUri(launchUri)

                if (!posterUrl.isNullOrBlank() && posterUrl.startsWith("http", true)) {
                    builder.setPosterArtUri(Uri.parse(posterUrl))
                }
                if (!isLive && durationMs > 0L) {
                    builder.setDurationMillis(durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                    builder.setLastPlaybackPositionMillis(positionMs.coerceIn(0L, durationMs).toInt())
                }

                val values = builder.build().toContentValues()
                if (existingId != null) {
                    cr.update(TvContractCompat.buildWatchNextProgramUri(existingId), values, null, null)
                } else {
                    cr.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
                }
            } catch (e: Exception) {
                Log.d(TAG, "WatchNext publish skipped: ${e.message}")
            }
        }, "duytv-watchnext").apply { isDaemon = true }.start()
    }

    private fun findExistingWatchNextId(context: Context, internalProviderId: String): Long? {
        return try {
            val projection = arrayOf(
                TvContractCompat.WatchNextPrograms._ID,
                TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID
            )
            context.contentResolver.query(
                TvContractCompat.WatchNextPrograms.CONTENT_URI,
                projection,
                null,
                null,
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    if (cursor.getString(1) == internalProviderId) {
                        return cursor.getLong(0)
                    }
                }
                null
            }
        } catch (_: Exception) {
            null
        }
    }
}
