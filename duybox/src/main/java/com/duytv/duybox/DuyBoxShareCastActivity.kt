package com.duytv.duybox

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import com.duytv.duybox.engine.WirelessTvCastEngine

/**
 * Cầu Nối Chia Sẻ 1 Chạm Từ App YouTube Thật / TikTok / Chrome / Thư Viện Ảnh Lên Tivi:
 * - Xuất hiện ngay trong bảng Chia sẻ hệ thống với tên "📺 Chiếu lên Tivi (DuyBox)".
 * - Chạy ẩn (Translucent, 0 giật màn hình), bàn giao gói tin sang bgBeamScope của ứng dụng
 *   rồi đóng ngay lập tức để người dùng tiếp tục lướt video trên app YouTube thật của điện thoại!
 */
class DuyBoxShareCastActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        handleIncomingShare(intent)
        finish()
    }

    private fun handleIncomingShare(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_SEND) return
        val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)
        val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
        val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        val preRegisteredEntry = if (streamUri != null) {
            com.duytv.duybox.engine.ZeroAppTvCasterEngine.registerLocalMediaUri(
                context = this,
                uri = streamUri,
                title = sharedSubject?.trim()?.takeIf { it.isNotBlank() } ?: "Ảnh/Video từ Điện Thoại",
                explicitMimeHint = intent.type,
                snapshotBeforeActivityFinish = true
            )
        } else null
        WirelessTvCastEngine.beamSharedContentInBackground(
            context = applicationContext,
            sharedText = sharedText,
            sharedSubject = sharedSubject,
            mediaUri = streamUri,
            preRegisteredMedia = preRegisteredEntry
        )
    }
}
