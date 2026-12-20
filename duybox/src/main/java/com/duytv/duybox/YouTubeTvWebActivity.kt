package com.duytv.duybox

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.duytv.duybox.engine.WirelessTvCastEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Standalone YouTube TV (Google Leanback UI at https://www.youtube.com/tv) built directly into DuyBox.
 * Applies VacuumTube / TizenTube Leanback architecture:
 * - Cobalt Smart-TV User-Agent for full 10-foot Leanback layout & high-res streams.
 * - SPA-safe Escape (keyCode=27) for Back & Mouse Right-Click (double-Back at root exits).
 * - Mouse wheel translated to throttled ArrowUp / ArrowDown shelf navigation.
 * - Ad-slot CSS hiding & @JavascriptInterface bridge to cast the currently playing video 4K to a Wi-Fi TV.
 */
class YouTubeTvWebActivity : ComponentActivity() {
    companion object {
        private const val YT_TV_URL = "https://www.youtube.com/tv"
        private const val COBALT_TV_UA =
            "Mozilla/5.0 (SMART-TV; LINUX; Tizen 6.5) AppleWebKit/537.36 (KHTML, like Gecko) 85.0.4183.93/6.5 TV Safari/537.36"
    }

    private lateinit var webView: WebView
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile private var currentVideoId: String = ""
    @Volatile private var currentVideoTitle: String = ""
    @Volatile private var atRootHash: Boolean = true
    private var lastBackAtRootMs: Long = 0L

    private inner class DuyBoxYtBridge {
        @JavascriptInterface
        fun onRouteState(videoId: String, title: String, isRoot: Boolean) {
            currentVideoId = videoId.trim()
            currentVideoTitle = title.trim()
            atRootHash = isRoot
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            isFocusable = true
            isFocusableInTouchMode = true
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                loadWithOverviewMode = true
                useWideViewPort = true
                cacheMode = WebSettings.LOAD_DEFAULT
                userAgentString = COBALT_TV_UA
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            addJavascriptInterface(DuyBoxYtBridge(), "DuyBoxYtBridge")
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val host = request?.url?.host?.lowercase().orEmpty()
                    return !(host.endsWith("youtube.com") || host.endsWith("google.com") ||
                        host.endsWith("youtu.be") || host.endsWith("googlevideo.com") || host.endsWith("ytimg.com"))
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    injectLeanbackEnhancements(view)
                }
            }
        }
        root.addView(
            webView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        // Compact floating top-right translucent bridge bar
        val activeIp = WirelessTvCastEngine.getActiveTargetIp(this)
        val hasWifiTv = activeIp.isNotBlank() && activeIp != WirelessTvCastEngine.LOCAL_HOST_IP
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(12, 8, 12, 8)
            background = GradientDrawable().apply {
                setColor(0x99060B16.toInt())
                setStroke(2, 0x557DD3FC)
                cornerRadius = 999f
            }
        }
        if (hasWifiTv) {
            val tvName = WirelessTvCastEngine.friendlyTvName(activeIp, activeIp)
            val castBtn = TextView(this).apply {
                text = "📺 Phát Lên TV"
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 12f
                setPadding(20, 10, 20, 10)
                setOnClickListener {
                    val vid = currentVideoId
                    if (vid.length == 11) {
                        val watchUrl = "https://www.youtube.com/watch?v=$vid"
                        val title = currentVideoTitle.ifBlank { "YouTube TV 4K" }
                        uiScope.launch {
                            val (_, msg) = WirelessTvCastEngine.castVideoUrlToActiveTv(
                                context = this@YouTubeTvWebActivity,
                                mediaUrl = watchUrl,
                                title = title,
                                usePhoneProxy = false,
                                isLiveStreamHint = false,
                                explicitTargetIp = activeIp,
                                explicitTargetName = tvName
                            )
                            Toast.makeText(this@YouTubeTvWebActivity, msg, Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(this@YouTubeTvWebActivity, "▶ Mở 1 video trước rồi bấm Phát Lên TV", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            bar.addView(castBtn)
        }
        val closeBtn = TextView(this).apply {
            text = "✕ Đóng"
            setTextColor(0xFFFCA5A5.toInt())
            textSize = 12f
            setPadding(20, 10, 20, 10)
            setOnClickListener { finish() }
        }
        bar.addView(closeBtn)

        val barLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply { setMargins(0, 18, 22, 0) }
        root.addView(bar, barLp)

        setContentView(root)
        runCatching { hideSystemBars() }
        webView.requestFocus()
        webView.loadUrl(intent.getStringExtra("url")?.takeIf { it.startsWith("https://") } ?: YT_TV_URL)
    }

    private fun injectLeanbackEnhancements(view: WebView?) {
        val js = """
            (function(){
              if (window.__duyboxYtLeanbackReady) return;
              window.__duyboxYtLeanbackReady = true;
              try {
                var st = document.createElement('style');
                st.textContent = 'ytlr-ad-slot-renderer, ytlr-masthead-ad-renderer, [is-ad="true"], .ytp-ad-module, .ytp-ad-overlay-container { display: none !important; }';
                (document.head || document.documentElement).appendChild(st);
              } catch(e){}
              function sendKey(key, code, kc){
                var target = document.activeElement || document.body || document;
                ['keydown','keyup'].forEach(function(ev){
                  target.dispatchEvent(new KeyboardEvent(ev, { key: key, code: code, keyCode: kc, which: kc, bubbles: true, cancelable: true }));
                });
              }
              var lastWheel = 0;
              window.addEventListener('wheel', function(e){
                var now = Date.now();
                if (now - lastWheel < 110) return;
                if (Math.abs(e.deltaY) < 8) return;
                lastWheel = now;
                if (e.deltaY > 0) sendKey('ArrowDown', 'ArrowDown', 40);
                else sendKey('ArrowUp', 'ArrowUp', 38);
              }, { passive: true });
              window.addEventListener('contextmenu', function(e){
                e.preventDefault();
                sendKey('Escape', 'Escape', 27);
              });
              // Hỗ trợ click chuột trái trên YouTube TV Cobalt SPA (vì Cobalt thuần D-Pad Enter)
              document.addEventListener('click', function(e){
                if (e.button !== 0) return;
                var prevHref = location.href;
                var target = e.target && e.target.closest
                  ? e.target.closest('ytlr-tile-renderer, ytlr-video-card-renderer, ytlr-button, ytlr-compact-link-renderer, ytlr-pivot-tab, [role="button"], [tabindex], button, a')
                  : null;
                if (target) {
                  try { target.focus(); } catch(_){}
                  setTimeout(function(){
                    if (location.href === prevHref) {
                      try { target.focus(); } catch(_){}
                      sendKey('Enter', 'Enter', 13);
                    }
                  }, 140);
                }
              }, true);
              function report(){
                try {
                  var href = location.href || '';
                  var hash = location.hash || '';
                  var m = href.match(/[?&]v=([A-Za-z0-9_-]{11})/);
                  var vid = m ? m[1] : '';
                  var isRoot = (!vid) && (hash === '' || hash === '#/' || hash === '#');
                  if (window.DuyBoxYtBridge) window.DuyBoxYtBridge.onRouteState(vid, document.title || '', isRoot);
                } catch(e){}
              }
              window.addEventListener('hashchange', report);
              setInterval(report, 1000);
              report();
            })();
        """.trimIndent()
        view?.evaluateJavascript(js, null)
    }

    private fun dispatchEscapeToSpa() {
        if (!::webView.isInitialized) return
        val js = """
            (function(){
              var t = document.activeElement || document.body || document;
              ['keydown','keyup'].forEach(function(ev){
                t.dispatchEvent(new KeyboardEvent(ev, { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true, cancelable: true }));
              });
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    private fun handleSpaBack(): Boolean {
        val now = System.currentTimeMillis()
        if (atRootHash && (now - lastBackAtRootMs) < 1100L) {
            finish()
            return true
        }
        if (atRootHash) {
            lastBackAtRootMs = now
            Toast.makeText(this, "Bấm Back lần nữa để đóng YouTube TV", Toast.LENGTH_SHORT).show()
        }
        dispatchEscapeToSpa()
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE)
        ) {
            return handleSpaBack()
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(ev: MotionEvent): Boolean {
        val w = window?.decorView?.width ?: 0
        val h = window?.decorView?.height ?: 0
        if (w in 1..820 && h in 1..820 &&
            com.duytv.duybox.engine.BluetoothRemoteEngine.interceptExternalMouseForProjectedTv(this, ev)
        ) {
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
            val btn = ev.actionButton
            if (btn == MotionEvent.BUTTON_SECONDARY || btn == MotionEvent.BUTTON_BACK) {
                return handleSpaBack()
            }
        }
        return super.dispatchGenericMotionEvent(ev)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val w = window?.decorView?.width ?: 0
        val h = window?.decorView?.height ?: 0
        if (w in 1..820 && h in 1..820 &&
            com.duytv.duybox.engine.BluetoothRemoteEngine.interceptExternalMouseForProjectedTv(this, ev)
        ) {
            return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun hideSystemBars() {
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { ctrl ->
                ctrl.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                ctrl.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                )
        }
    }

    override fun onDestroy() {
        uiScope.cancel()
        if (::webView.isInitialized) {
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }
}
