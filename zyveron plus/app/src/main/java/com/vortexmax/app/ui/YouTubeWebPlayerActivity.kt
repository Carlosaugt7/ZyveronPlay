package com.vortexmax.app.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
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
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.YtFavVideo
import java.io.ByteArrayInputStream

/**
 * Reprodutor Web embutido e sem anúncios para vídeos do YouTube.
 * Ao pressionar OK (TV) ou tocar na tela (smartphone), exibe a barra interativa de controles:
 * -10s, Pausar/Retomar, +10s, Favoritar e Voltar para a tela do YouTube.
 */
class YouTubeWebPlayerActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var loadingSpinner: ProgressBar
    private lateinit var topBanner: TextView
    private lateinit var controlsBarContainer: LinearLayout
    private lateinit var btnRewind: AppCompatButton
    private lateinit var btnPlayPause: AppCompatButton
    private lateinit var btnForward: AppCompatButton
    private lateinit var btnFav: AppCompatButton
    private lateinit var btnBack: AppCompatButton

    private var videoId: String = ""
    private var videoTitle: String = ""
    private var videoChannel: String = "YouTube"
    private var thumbUrl: String = ""
    private var durationText: String = ""
    private var watchUrl: String = ""

    private var isPausedByUser = false
    private var switchedToMobilePage = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val autoHideControlsRunnable = Runnable {
        hideControls()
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

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        videoId = intent.getStringExtra("video_id").orEmpty().trim()
        videoTitle = intent.getStringExtra("title").orEmpty().ifBlank { "YouTube" }
        videoChannel = intent.getStringExtra("channel").orEmpty().ifBlank { "YouTube" }
        thumbUrl = intent.getStringExtra("thumb_url").orEmpty().ifBlank {
            if (videoId.isNotBlank()) "https://i.ytimg.com/vi/$videoId/hqdefault.jpg" else ""
        }
        durationText = intent.getStringExtra("duration_text").orEmpty()
        watchUrl = intent.getStringExtra("watch_url").orEmpty().ifBlank {
            "https://www.youtube.com/watch?v=$videoId"
        }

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
            isFocusable = false
            isFocusableInTouchMode = false
        }

        loadingSpinner = ProgressBar(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val d = resources.displayMetrics.density

        topBanner = TextView(this).apply {
            text = "▶ $videoTitle  •  OK / Toque: Controles  •  Voltar: Sair"
            setTextColor(Color.WHITE)
            textSize = 13f
            setBackgroundColor(0xBB040B1A.toInt())
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        controlsBarContainer = buildControlsBar(d)

        // Botão compacto sempre tocável em smartphones no canto inferior direito quando barra recolhida?
        // Melhor: tap simples em qualquer área da tela abre os controles no celular!
        val tapDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (controlsBarContainer.visibility == View.VISIBLE) {
                    hideControls()
                } else {
                    showControls(focusPlayPause = false)
                }
                return false
            }
        })
        webView.setOnTouchListener { _, event ->
            tapDetector.onTouchEvent(event)
            false
        }

        root.addView(webView)
        root.addView(loadingSpinner)
        root.addView(topBanner)
        root.addView(controlsBarContainer)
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
            userAgentString =
                "Mozilla/5.0 (Linux; Android 13; TV Box) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        }

        webView.addJavascriptInterface(PlayerBridge(), "ZyveronYtBridge")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress >= 75) {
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
        showControls(focusPlayPause = true)
    }

    private fun buildControlsBar(d: Float): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xDD040B1A.toInt())
            setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        val hint = TextView(this).apply {
            text = "Controles YouTube • ◀ ▶ Navegar • OK Confirmar • Voltar Sair"
            setTextColor(0xFF93C5FD.toInt())
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (8 * d).toInt())
        }

        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            isFillViewport = true
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        fun makeBtn(label: String, textColor: Int, bgHex: String, focusHex: String, strokeHex: String): AppCompatButton {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (42 * d).toInt()
            ).apply {
                marginEnd = (8 * d).toInt()
            }
            return AppCompatButton(this).apply {
                text = label
                isAllCaps = false
                textSize = 12.5f
                setTextColor(textColor)
                setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
                isFocusable = true
                layoutParams = lp
                TvUiHelpers.applyActionButtonFocus(this, bgHex, focusHex, strokeHex)
            }
        }

        btnRewind = makeBtn("◀ -10s", Color.WHITE, "#1E293B", "#0EA5E9", "#38BDF8")
        btnPlayPause = makeBtn("⏸ Pausar", Color.WHITE, "#0284C7", "#0EA5E9", "#7DD3FC")
        btnForward = makeBtn("+10s ▶", Color.WHITE, "#1E293B", "#0EA5E9", "#38BDF8")
        btnFav = makeBtn(if (FavoritesManager.isYoutubeFavorite(this, videoId)) "★ Favoritado" else "☆ Favoritar", 0xFFF5D061.toInt(), "#1E293B", "#D97706", "#F59E0B")
        btnBack = makeBtn("← Voltar ao YouTube", Color.WHITE, "#331B24", "#EF4444", "#FCA5A5")

        btnRewind.setOnClickListener {
            seekBy(-10)
            showControls(focusPlayPause = false)
        }
        btnPlayPause.setOnClickListener {
            togglePlayPause()
            showControls(focusPlayPause = false)
        }
        btnForward.setOnClickListener {
            seekBy(10)
            showControls(focusPlayPause = false)
        }
        btnFav.setOnClickListener {
            val nowFav = FavoritesManager.toggleYoutubeFavorite(
                this,
                YtFavVideo(
                    videoId = videoId,
                    title = videoTitle,
                    channel = videoChannel,
                    thumbUrl = thumbUrl,
                    durationText = durationText,
                    watchUrl = watchUrl
                )
            )
            btnFav.text = if (nowFav) "★ Favoritado" else "☆ Favoritar"
            Toast.makeText(
                this,
                if (nowFav) "⭐ Vídeo adicionado aos Favoritos!" else "Removido dos Favoritos.",
                Toast.LENGTH_SHORT
            ).show()
            showControls(focusPlayPause = false)
        }
        btnBack.setOnClickListener {
            finish()
        }

        row.addView(btnRewind)
        row.addView(btnPlayPause)
        row.addView(btnForward)
        row.addView(btnFav)
        row.addView(btnBack)
        scroll.addView(row)
        bar.addView(hint)
        bar.addView(scroll)
        return bar
    }

    private fun togglePlayPause() {
        isPausedByUser = !isPausedByUser
        btnPlayPause.text = if (isPausedByUser) "▶ Retomar" else "⏸ Pausar"
        webView.evaluateJavascript("if (window.zyvTogglePlay) zyvTogglePlay();", null)
    }

    private fun seekBy(deltaSeconds: Int) {
        webView.evaluateJavascript("if (window.zyvSeek) zyvSeek($deltaSeconds);", null)
    }

    private fun showControls(focusPlayPause: Boolean) {
        uiHandler.removeCallbacks(autoHideControlsRunnable)
        topBanner.visibility = View.VISIBLE
        controlsBarContainer.visibility = View.VISIBLE
        if (focusPlayPause) {
            btnPlayPause.post { btnPlayPause.requestFocus() }
        }
        uiHandler.postDelayed(autoHideControlsRunnable, 6000L)
    }

    private fun hideControls() {
        topBanner.visibility = View.GONE
        controlsBarContainer.visibility = View.GONE
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) {
            finish()
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            if (controlsBarContainer.visibility != View.VISIBLE) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN,
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        showControls(focusPlayPause = true)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        seekBy(-10)
                        showControls(focusPlayPause = false)
                        btnRewind.post { btnRewind.requestFocus() }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        seekBy(10)
                        showControls(focusPlayPause = false)
                        btnForward.post { btnForward.requestFocus() }
                        return true
                    }
                }
            } else {
                uiHandler.removeCallbacks(autoHideControlsRunnable)
                uiHandler.postDelayed(autoHideControlsRunnable, 6000L)
                if (code == KeyEvent.KEYCODE_MEDIA_REWIND) {
                    seekBy(-10)
                    return true
                }
                if (code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                    seekBy(10)
                    return true
                }
                if (code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                    togglePlayPause()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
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
                      onStateChange: function(e) {
                        try { ZyveronYtBridge.onPlayerState(e.data); } catch(_) {}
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
            switchToMobileWatchFallback()
        }

        @JavascriptInterface
        fun onPlayerState(state: Int) {
            runOnUiThread {
                // 1 = PLAYING, 2 = PAUSED
                if (state == 1) {
                    isPausedByUser = false
                    btnPlayPause.text = "⏸ Pausar"
                } else if (state == 2) {
                    isPausedByUser = true
                    btnPlayPause.text = "▶ Retomar"
                }
            }
        }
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
        uiHandler.removeCallbacks(autoHideControlsRunnable)
        webView.loadUrl("about:blank")
        webView.destroy()
        super.onDestroy()
    }
}
