package com.vortexmax.app.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.ByteArrayInputStream

/**
 * Reprodutor Web embutido e sem anúncios para vídeos do YouTube protegidos contra extração direta (LOGIN_REQUIRED / 403).
 * Suporta controle remoto (OK = Play/Pause, Esquerda/Direita = -10s/+10s, Voltar = Sair) e smartphones.
 */
class YouTubeWebPlayerActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var overlayBar: TextView
    private lateinit var loadingSpinner: ProgressBar
    private var videoId: String = ""
    private var videoTitle: String = ""
    private var switchedToMobilePage = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideOverlayRunnable = Runnable {
        if (::overlayBar.isInitialized) {
            overlayBar.visibility = View.GONE
        }
    }

    private val adUrlTokens = listOf(
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.",
        "imasdk.googleapis.com",
        "/pagead/",
        "/api/stats/ads",
        "/get_midroll_info",
        "/ptracking",
        "youtube.com/pagead",
        "youtube.com/api/stats/qoe?adformat"
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        videoId = intent.getStringExtra("video_id").orEmpty().trim()
        videoTitle = intent.getStringExtra("title").orEmpty().ifBlank { "YouTube" }
        if (videoId.isBlank()) {
            Toast.makeText(this, "Vídeo inválido.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            isFocusable = true
            isFocusableInTouchMode = true
        }

        loadingSpinner = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        overlayBar = TextView(this).apply {
            text = "▶ $videoTitle  •  OK Play/Pausa  •  ◀ -10s  •  ▶ +10s  •  Voltar Sair"
            setTextColor(Color.WHITE)
            textSize = 13f
            setBackgroundColor(0xAA040B1A.toInt())
            setPadding(24, 14, 24, 14)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        root.addView(webView)
        root.addView(loadingSpinner)
        root.addView(overlayBar)
        setContentView(root)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            useWideViewPort = true
            loadWithOverviewMode = true
            javaScriptCanOpenWindowsAutomatically = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // Remove "; wv" do User-Agent para evitar bloqueio de WebView no player do YouTube
            userAgentString =
                "Mozilla/5.0 (Linux; Android 13; TV Box) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        }

        webView.addJavascriptInterface(PlayerBridge(), "ZyveronYtBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress >= 80) {
                    loadingSpinner.visibility = View.GONE
                }
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString()?.lowercase().orEmpty()
                if (adUrlTokens.any { url.contains(it) }) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                loadingSpinner.visibility = View.GONE
                injectAdSkipAndCleanUi()
                super.onPageFinished(view, url)
            }
        }

        loadEmbedPlayer()
        showOverlayBriefly()
    }

    private fun loadEmbedPlayer() {
        val html = """
            <!DOCTYPE html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
              <style>
                html, body { margin: 0; padding: 0; width: 100%; height: 100%; background: #000; overflow: hidden; }
                #player { position: fixed; top: 0; left: 0; width: 100%; height: 100%; border: 0; }
              </style>
            </head>
            <body>
              <div id="player"></div>
              <script src="https://www.youtube.com/iframe_api"></script>
              <script>
                var ytPlayer = null;
                function onYouTubeIframeAPIReady() {
                  ytPlayer = new YT.Player('player', {
                    width: '100%',
                    height: '100%',
                    videoId: '$videoId',
                    host: 'https://www.youtube-nocookie.com',
                    playerVars: {
                      autoplay: 1,
                      controls: 1,
                      rel: 0,
                      modestbranding: 1,
                      iv_load_policy: 3,
                      playsinline: 1,
                      fs: 1
                    },
                    events: {
                      onReady: function(e) {
                        try { e.target.playVideo(); } catch(_) {}
                      },
                      onError: function(e) {
                        try { ZyveronYtBridge.onEmbedError(e.data || 150); } catch(_) {}
                      }
                    }
                  });
                }
                function zyvTogglePlay() {
                  if (ytPlayer && typeof ytPlayer.getPlayerState === 'function') {
                    var st = ytPlayer.getPlayerState();
                    if (st === 1) ytPlayer.pauseVideo(); else ytPlayer.playVideo();
                    return;
                  }
                  var v = document.querySelector('video');
                  if (v) { if (v.paused) v.play(); else v.pause(); }
                }
                function zyvSeek(delta) {
                  if (ytPlayer && typeof ytPlayer.getCurrentTime === 'function') {
                    var t = Math.max(0, (ytPlayer.getCurrentTime() || 0) + delta);
                    ytPlayer.seekTo(t, true);
                    return;
                  }
                  var v = document.querySelector('video');
                  if (v) { v.currentTime = Math.max(0, (v.currentTime || 0) + delta); }
                }
              </script>
            </body>
            </html>
        """.trimIndent()

        webView.loadDataWithBaseURL(
            "https://www.youtube-nocookie.com",
            html,
            "text/html",
            "utf-8",
            null
        )
    }

    private fun switchToMobileWatchFallback() {
        if (switchedToMobilePage) return
        switchedToMobilePage = true
        runOnUiThread {
            loadingSpinner.visibility = View.VISIBLE
            webView.loadUrl("https://m.youtube.com/watch?v=$videoId")
        }
    }

    private fun injectAdSkipAndCleanUi() {
        val js = """
            (function() {
              if (!window.__zyvAdCleaner) {
                window.__zyvAdCleaner = setInterval(function() {
                  try {
                    var skip = document.querySelector('.ytp-ad-skip-button, .ytp-skip-ad-button, .ytp-ad-skip-button-modern');
                    if (skip) skip.click();
                    var adShowing = document.querySelector('.ad-showing');
                    var v = document.querySelector('video');
                    if (adShowing && v) {
                      v.muted = true;
                      if (isFinite(v.duration) && v.duration > 0) v.currentTime = v.duration;
                    }
                    var promos = document.querySelectorAll('ytd-popup-container, tp-yt-paper-dialog, .ytm-promoted-sparkles-web-renderer');
                    promos.forEach(function(p) { p.style.display = 'none'; });
                  } catch(_) {}
                }, 400);
              }
              if (!window.zyvTogglePlay) {
                window.zyvTogglePlay = function() {
                  var v = document.querySelector('video');
                  if (v) { if (v.paused) v.play(); else v.pause(); }
                };
              }
              if (!window.zyvSeek) {
                window.zyvSeek = function(delta) {
                  var v = document.querySelector('video');
                  if (v) { v.currentTime = Math.max(0, (v.currentTime || 0) + delta); }
                };
              }
            })();
        """.trimIndent()
        webView.evaluateJavascript(js, null)
    }

    inner class PlayerBridge {
        @JavascriptInterface
        fun onEmbedError(code: Int) {
            // Códigos 101 / 150 / 153 indicam incorporação bloqueada pelo canal; abre versão web m.youtube limpa
            switchToMobileWatchFallback()
        }
    }

    private fun showOverlayBriefly() {
        uiHandler.removeCallbacks(hideOverlayRunnable)
        overlayBar.visibility = View.VISIBLE
        uiHandler.postDelayed(hideOverlayRunnable, 5000L)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        showOverlayBriefly()
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                webView.evaluateJavascript("if (window.zyvTogglePlay) zyvTogglePlay();", null)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                webView.evaluateJavascript("if (window.zyvSeek) zyvSeek(-10);", null)
                return true
            }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                webView.evaluateJavascript("if (window.zyvSeek) zyvSeek(10);", null)
                return true
            }
            KeyEvent.KEYCODE_BACK -> {
                finish()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onPause() {
        webView.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(hideOverlayRunnable)
        webView.loadUrl("about:blank")
        webView.destroy()
        super.onDestroy()
    }
}
