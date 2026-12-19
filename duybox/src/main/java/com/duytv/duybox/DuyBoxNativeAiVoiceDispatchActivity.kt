package com.duytv.duybox

import android.app.Activity
import android.app.SearchManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.util.Log
import com.duytv.duybox.engine.DuyBoxSuperIntelligenceEngine

/**
 * DuyBoxNativeAiVoiceDispatchActivity (v5.7.0):
 * - Cổng tiếp nhận lệnh điều khiển TV trực tiếp từ TẤT CẢ AI cài sẵn trên điện thoại:
 *   1) Google Gemini & Google Assistant Media Extension (`MEDIA_PLAY_FROM_SEARCH`, `actions.intent.PLAY_MEDIA`).
 *   2) Google Voice Search (`com.google.android.gms.actions.SEARCH_ACTION` / `ACTION_SEARCH`).
 *   3) Samsung Bixby, Modes & Routines & Dynamic Shortcuts (`duybox://ai/command?q=...&tv=...`).
 * - Chạy ẩn hoàn toàn (Translucent, 0 giật màn hình), qua lớp lọc an ninh Red-Team chống chèn URL độc hại / vòng lặp AI,
 *   thực thi thẳng lệnh lên Tivi đích rồi tự đóng tức thì!
 */
class DuyBoxNativeAiVoiceDispatchActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        dispatchIncomingNativeAiIntent(intent)
        finish()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        dispatchIncomingNativeAiIntent(intent)
        finish()
    }

    private fun dispatchIncomingNativeAiIntent(incoming: Intent?) {
        if (incoming == null) return
        val act = incoming.action.orEmpty()
        var rawQuery = ""
        var explicitRoom = ""

        when (act) {
            MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH,
            "com.google.android.gms.actions.SEARCH_ACTION",
            Intent.ACTION_SEARCH -> {
                rawQuery = incoming.getStringExtra(SearchManager.QUERY)
                    ?: incoming.getStringExtra("query")
                    ?: incoming.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                    ?: ""
            }
            Intent.ACTION_VIEW -> {
                val uri = incoming.data
                if (uri != null && uri.scheme.equals("duybox", ignoreCase = true)) {
                    rawQuery = uri.getQueryParameter("q").orEmpty()
                    explicitRoom = uri.getQueryParameter("tv").orEmpty()
                }
            }
        }

        Log.i("DuyBoxNativeAiBridge", "Incoming Native Phone AI intent action='$act' query='$rawQuery' tv='$explicitRoom'")
        DuyBoxSuperIntelligenceEngine.dispatchExternalPhoneAiCommandAsync(
            context = applicationContext,
            rawQuery = rawQuery,
            explicitRoomToken = explicitRoom
        )
    }
}
