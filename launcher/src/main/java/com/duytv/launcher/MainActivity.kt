package com.duytv.launcher

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.duytv.launcher.ui.HomeScreen

class MainActivity : ComponentActivity() {

    private var screenOnReceiver: BroadcastReceiver? = null
    private val wakeHandler = Handler(Looper.getMainLooper())

    private fun applyTrueEdgeToEdgeFullscreen() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                window.attributes = window.attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    } else {
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    }
                }
            }
            window.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } catch (_: Exception) {}
        // Immersive TV Fullscreen flags (tương thích Android 7–14)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyTrueEdgeToEdgeFullscreen()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        try {
            val imageLoader = coil.ImageLoader.Builder(applicationContext)
                .allowHardware(false)
                .bitmapConfig(android.graphics.Bitmap.Config.ARGB_8888)
                .crossfade(false)
                .respectCacheHeaders(false)
                .memoryCache {
                    coil.memory.MemoryCache.Builder(applicationContext)
                        .maxSizeBytes(18 * 1024 * 1024)
                        .build()
                }
                .diskCache {
                    coil.disk.DiskCache.Builder()
                        .directory(java.io.File(applicationContext.cacheDir, "wallpaper_cache"))
                        .maxSizeBytes(32L * 1024L * 1024L)
                        .build()
                }
                .build()
            coil.Coil.setImageLoader(imageLoader)
        } catch (_: Exception) {}

        // Dọn cache cũ trên background thread để không chặn luồng chính (tránh màn hình đen/ANR trên flash TV chậm)
        Thread {
            try {
                val cachePrefs = getSharedPreferences("duytv_launcher_prefs", Context.MODE_PRIVATE)
                if (cachePrefs.getInt("logo_cache_epoch", 0) < 4) {
                    java.io.File(cacheDir, "image_cache").deleteRecursively()
                    java.io.File(cacheDir, "wallpaper_cache").deleteRecursively()
                    java.io.File(cacheDir, "wallpapers_catalog_v22.json").delete()
                    getSharedPreferences("duytv_launcher_m3u_cache", Context.MODE_PRIVATE).edit().clear().apply()
                    cachePrefs.edit().putInt("logo_cache_epoch", 4).apply()
                }
            } catch (_: Exception) {}
        }.start()

        // Chỉ chặn phím BACK ở tầng gốc (khi không còn Dialog/Overlay nào mở) để Compose Dialog & BackHandler luôn thoát được bằng nút BACK!
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // Giữ DuyLauncher làm màn hình chính TV, không thoát ứng dụng
            }
        })

        setContent {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = Color.Black
            ) {
                HomeScreen()
            }
        }

        // Chống Sharp TV (AQUOS) tự nhảy về HDMI2 (màn hình QR loa Bose ARC) khi bật TV từ standby,
        // NHƯNG nhường quyền hoàn toàn nếu TV được đánh thức bởi lệnh truyền không dây từ điện thoại (ACTION_REMOTE_CAST_WAKE)!
        val isSharpTv = Build.MANUFACTURER.contains("SHARP", ignoreCase = true) ||
            Build.BRAND.contains("SHARP", ignoreCase = true) ||
            Build.MODEL.contains("AQUOS", ignoreCase = true)
        if (isSharpTv) {
            var lastRemoteCastWakeMs = 0L
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    when (intent?.action) {
                        "com.duytv.ACTION_REMOTE_CAST_WAKE" -> {
                            lastRemoteCastWakeMs = android.os.SystemClock.elapsedRealtime()
                            wakeHandler.removeCallbacksAndMessages(null)
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            if (android.os.SystemClock.elapsedRealtime() - lastRemoteCastWakeMs < 18_000L) {
                                wakeHandler.removeCallbacksAndMessages(null)
                                return
                            }
                            val bringHome = Runnable {
                                if (android.os.SystemClock.elapsedRealtime() - lastRemoteCastWakeMs < 18_000L) return@Runnable
                                if (!hasWindowFocus()) {
                                    try {
                                        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                                            addCategory(Intent.CATEGORY_HOME)
                                            addFlags(
                                                Intent.FLAG_ACTIVITY_NEW_TASK or
                                                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                                            )
                                        }
                                        startActivity(homeIntent)
                                    } catch (_: Exception) {}
                                }
                            }
                            wakeHandler.removeCallbacksAndMessages(null)
                            wakeHandler.postDelayed(bringHome, 1200L)
                            wakeHandler.postDelayed(bringHome, 2600L)
                            wakeHandler.postDelayed(bringHome, 4200L)
                        }
                    }
                }
            }
            screenOnReceiver = receiver
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction("com.duytv.ACTION_REMOTE_CAST_WAKE")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(receiver, filter)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyTrueEdgeToEdgeFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyTrueEdgeToEdgeFullscreen()
        }
    }

    override fun onDestroy() {
        wakeHandler.removeCallbacksAndMessages(null)
        screenOnReceiver?.let {
            try { unregisterReceiver(it) } catch (_: Exception) {}
        }
        screenOnReceiver = null
        super.onDestroy()
    }

    private fun isVoiceOrAssistKey(keyCode: Int): Boolean {
        return keyCode == KeyEvent.KEYCODE_VOICE_ASSIST ||
               keyCode == KeyEvent.KEYCODE_ASSIST ||
               keyCode == KeyEvent.KEYCODE_SEARCH
    }

    private fun launchDuyTvVoice() {
        try {
            val intent = packageManager.getLaunchIntentForPackage("com.duytv.app")
                ?: packageManager.getLeanbackLaunchIntentForPackage("com.duytv.app")
            if (intent != null) {
                intent.addFlags(
                    android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                )
                intent.putExtra("trigger_voice", true)
                startActivity(intent)
            }
        } catch (_: Exception) {}
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val keyCode = event.keyCode
        val action = event.action

        // 🎙️ Đánh chặn triệt để phím Micro Remote TV (KEYCODE_VOICE_ASSIST, KEYCODE_ASSIST & KEYCODE_SEARCH):
        // Khi người dùng bấm phím Micro trên Remote: Mở ngay DuyTV với giao diện giọng nói thay vì mở Google!
        if (isVoiceOrAssistKey(keyCode)) {
            if (action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                launchDuyTvVoice()
            }
            return true
        }

        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (isVoiceOrAssistKey(keyCode)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (isVoiceOrAssistKey(keyCode)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onSearchRequested(): Boolean {
        launchDuyTvVoice()
        return true
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            try {
                coil.Coil.imageLoader(applicationContext).memoryCache?.clear()
            } catch (_: Exception) {}
        }
    }
}
