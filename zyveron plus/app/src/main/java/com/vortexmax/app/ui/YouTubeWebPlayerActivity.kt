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
import android.webkit.RenderProcessGoneDetail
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
import android.widget.SeekBar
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
    private lateinit var btnWatchLater: AppCompatButton
    private lateinit var btnBack: AppCompatButton
    private lateinit var seekBar: SeekBar
    private lateinit var txtCurrentTime: TextView
    private lateinit var txtTotalDuration: TextView

    private var videoId: String = ""
    private var videoTitle: String = ""
    private var videoChannel: String = "YouTube"
    private var thumbUrl: String = ""
    private var durationText: String = ""
    private var watchUrl: String = ""

    private var isPausedByUser = false
    private var switchedToMobilePage = false
    private var isUserDraggingSeekBar = false
    private var totalDurationSec = 0
    private var initialStartSec = 0
    private var appliedInitialSeek = false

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
        initialStartSec = intent.getIntExtra("start_sec", 0).coerceAtLeast(0)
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
            visibility = View.GONE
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
            true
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
            val rawUa = runCatching { WebSettings.getDefaultUserAgent(this@YouTubeWebPlayerActivity) }.getOrNull().orEmpty()
            userAgentString = if (rawUa.isNotBlank()) {
                rawUa.replace("; wv)", ")").replace("Version/4.0 ", "")
            } else {
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            }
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
                if (switchedToMobilePage) {
                    val url = request?.url?.toString()?.lowercase().orEmpty()
                    if (adUrlTokens.any { url.contains(it) }) {
                        return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (isFinishing || isDestroyed) return
                loadingSpinner.visibility = View.GONE
                if (switchedToMobilePage) {
                    injectAdSkipAndCleanUi()
                }
                super.onPageFinished(view, url)
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                runCatching {
                    (webView.parent as? ViewGroup)?.removeView(webView)
                    webView.destroy()
                }
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this@YouTubeWebPlayerActivity,
                        "Reprodução reiniciada por limite de memória do dispositivo.",
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                }
                return true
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
            text = "Controles YouTube • Barra de Tempo / ◀ ▶ Navegar • OK Confirmar • Voltar Sair"
            setTextColor(0xFF93C5FD.toInt())
            textSize = 11.5f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (6 * d).toInt())
        }

        // Barra de tempo interativa (tempo atual + SeekBar + duração total)
        val timelineRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((4 * d).toInt(), 0, (4 * d).toInt(), (8 * d).toInt())
        }

        txtCurrentTime = TextView(this).apply {
            text = "00:00"
            setTextColor(0xFF34D399.toInt())
            textSize = 12f
            setPadding(0, 0, (8 * d).toInt(), 0)
        }

        txtTotalDuration = TextView(this).apply {
            text = "00:00"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding((8 * d).toInt(), 0, 0, 0)
        }

        seekBar = SeekBar(this).apply {
            max = 100
            progress = 0
            isFocusable = true
            isFocusableInTouchMode = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        txtCurrentTime.text = formatSec(progress)
                        seekToSeconds(progress)
                        uiHandler.removeCallbacks(autoHideControlsRunnable)
                        uiHandler.postDelayed(autoHideControlsRunnable, 6000L)
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar?) {
                    isUserDraggingSeekBar = true
                    uiHandler.removeCallbacks(autoHideControlsRunnable)
                }

                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isUserDraggingSeekBar = false
                    sb?.let { seekToSeconds(it.progress) }
                    showControls(focusPlayPause = false)
                }
            })
        }

        timelineRow.addView(txtCurrentTime)
        timelineRow.addView(seekBar)
        timelineRow.addView(txtTotalDuration)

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
        val initLater = FavoritesManager.isYoutubeWatchLater(this, videoId)
        btnWatchLater = makeBtn(if (initLater) "✓ Assistir mais tarde" else "⏰ Assistir mais tarde", if (initLater) 0xFF4ADE80.toInt() else Color.WHITE, "#1E293B", "#0D9488", "#2DD4BF")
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
        btnWatchLater.setOnClickListener {
            val nowSaved = FavoritesManager.toggleYoutubeWatchLater(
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
            btnWatchLater.text = if (nowSaved) "✓ Assistir mais tarde" else "⏰ Assistir mais tarde"
            btnWatchLater.setTextColor(if (nowSaved) 0xFF4ADE80.toInt() else Color.WHITE)
            Toast.makeText(
                this,
                if (nowSaved) "⏰ Salvo em Assistir mais tarde!" else "Removido de Assistir mais tarde.",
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
        row.addView(btnWatchLater)
        row.addView(btnBack)
        scroll.addView(row)
        bar.addView(hint)
        bar.addView(timelineRow)
        bar.addView(scroll)
        return bar
    }

    private fun formatSec(sec: Int): String {
        val safe = sec.coerceAtLeast(0)
        val h = safe / 3600
        val m = (safe % 3600) / 60
        val s = safe % 60
        return if (h > 0) String.format("%02d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun seekToSeconds(sec: Int) {
        val target = sec.coerceAtLeast(0)
        webView.evaluateJavascript("if (window.zyvSeekTo) zyvSeekTo($target);", null)
    }

    private fun togglePlayPause() {
        isPausedByUser = !isPausedByUser
        btnPlayPause.text = if (isPausedByUser) "▶ Retomar" else "⏸ Pausar"
        webView.evaluateJavascript("window.__zyvUserPaused = $isPausedByUser; if (window.zyvTogglePlay) zyvTogglePlay();", null)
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
                if (seekBar.hasFocus() && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                    val delta = if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 15 else -15
                    val next = (seekBar.progress + delta).coerceIn(0, seekBar.max.coerceAtLeast(1))
                    seekBar.progress = next
                    txtCurrentTime.text = formatSec(next)
                    seekToSeconds(next)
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
              <meta charset="utf-8">
              <meta name="referrer" content="strict-origin-when-cross-origin">
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no">
              <style>
                html, body { margin: 0; padding: 0; width: 100%; height: 100%; background: #000; overflow: hidden; }
                #player, #player iframe { position: fixed; top: 0; left: 0; width: 100%; height: 100%; border: 0; background: #000 !important; }
                #zyvCover { position: fixed; inset: 0; background: #000; z-index: 50; pointer-events: none; display: flex; align-items: center; justify-content: center; transition: opacity .25s; }
                #zyvCover i { width: 46px; height: 46px; border: 4px solid rgba(255,255,255,.18); border-top-color: #0EA5E9; border-radius: 50%; animation: zyvspin .9s linear infinite; }
                @keyframes zyvspin { to { transform: rotate(360deg); } }
              </style>
            </head>
            <body>
              <div id="player"></div>
              <div id="zyvCover"><i></i></div>
              <script src="https://www.youtube.com/iframe_api"></script>
              <script>
                var ytPlayer = null;
                window.__zyvUserPaused = false;
                var __zyvStarted = false;
                function zyvHideCover() {
                  var c = document.getElementById('zyvCover');
                  if (c) { c.style.opacity = '0'; setTimeout(function() { if (c.parentNode) c.parentNode.removeChild(c); }, 300); }
                }
                setTimeout(zyvHideCover, 15000);
                function onYouTubeIframeAPIReady() {
                  ytPlayer = new YT.Player('player', {
                    width: '100%',
                    height: '100%',
                    videoId: '$videoId',
                    playerVars: {
                      autoplay: 1,
                      controls: 0,
                      rel: 0,
                      modestbranding: 1,
                      iv_load_policy: 3,
                      playsinline: 1,
                      fs: 0,
                      disablekb: 1,
                      cc_load_policy: 0,
                      enablejsapi: 1,
                      origin: 'https://flix.loja-am.top',
                      start: $initialStartSec
                    },
                    events: {
                      onReady: function(e) {
                        try {
                          var ifr = e.target.getIframe();
                          if (ifr) {
                            ifr.setAttribute('allow', 'autoplay; encrypted-media; fullscreen; picture-in-picture');
                            ifr.setAttribute('referrerpolicy', 'strict-origin-when-cross-origin');
                          }
                        } catch(_) {}
                        try { if (typeof e.target.unloadModule === 'function') e.target.unloadModule('captions'); } catch(_) {}
                        try { e.target.unMute(); e.target.setVolume(100); } catch(_) {}
                        // Nao dispara playVideo imediato em cima do autoplay=1 para evitar reinicio/icone de mudo;
                        // apenas aciona se apos 1.3s o player ainda nao tiver iniciado sozinho.
                        setTimeout(function() {
                          try {
                            if (!__zyvStarted && !window.__zyvUserPaused && ytPlayer && typeof ytPlayer.getPlayerState === 'function') {
                              var st = ytPlayer.getPlayerState();
                              if (st !== 1 && st !== 3) {
                                ytPlayer.unMute();
                                ytPlayer.setVolume(100);
                                ytPlayer.playVideo();
                              }
                            }
                          } catch(_) {}
                        }, 1300);
                      },
                      onStateChange: function(e) {
                        if (e.data === 1) {
                          __zyvStarted = true;
                          try { e.target.unMute(); e.target.setVolume(100); } catch(_) {}
                          try { if (typeof e.target.unloadModule === 'function') e.target.unloadModule('captions'); } catch(_) {}
                          setTimeout(zyvHideCover, 300);
                        } else if (e.data === 5 && !window.__zyvUserPaused) {
                          setTimeout(function() {
                            if (!window.__zyvUserPaused) { try { e.target.playVideo(); } catch(_) {} }
                          }, 250);
                        } else if (e.data === 2 && !window.__zyvUserPaused) {
                          // Se o YouTube pausar sozinho sem clique do usuario, retoma imediatamente
                          setTimeout(function() {
                            try {
                              if (!window.__zyvUserPaused && ytPlayer) {
                                var d = ytPlayer.getDuration ? (ytPlayer.getDuration() || 0) : 0;
                                var c = ytPlayer.getCurrentTime ? (ytPlayer.getCurrentTime() || 0) : 0;
                                if (!(d > 0 && c >= d - 1.2)) {
                                  ytPlayer.unMute();
                                  ytPlayer.playVideo();
                                }
                              }
                            } catch(_) {}
                          }, 250);
                        }
                        try { ZyveronYtBridge.onPlayerState(e.data); } catch(_) {}
                      },
                      onError: function(e) {
                        zyvHideCover();
                        try { ZyveronYtBridge.onEmbedError(e.data || 150); } catch(_) {}
                      }
                    }
                  });
                }
                function zyvTogglePlay() {
                  if (ytPlayer && typeof ytPlayer.getPlayerState === 'function') {
                    if (window.__zyvUserPaused) {
                      ytPlayer.pauseVideo();
                    } else {
                      try { ytPlayer.unMute(); ytPlayer.setVolume(100); } catch(_) {}
                      ytPlayer.playVideo();
                    }
                    return;
                  }
                  var v = document.querySelector('video');
                  if (v) { if (window.__zyvUserPaused) v.pause(); else { v.muted = false; v.play(); } }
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
                function zyvSeekTo(targetSec) {
                  var t = Math.max(0, targetSec || 0);
                  if (ytPlayer && typeof ytPlayer.seekTo === 'function') {
                    ytPlayer.seekTo(t, true);
                    return;
                  }
                  var v = document.querySelector('video');
                  if (v) { v.currentTime = t; }
                }
                setInterval(function() {
                  try {
                    if (ytPlayer && typeof ytPlayer.getCurrentTime === 'function' && typeof ytPlayer.getDuration === 'function') {
                      var c = ytPlayer.getCurrentTime() || 0;
                      var d = ytPlayer.getDuration() || 0;
                      if (d > 0) ZyveronYtBridge.onTimeUpdate(Math.floor(c), Math.floor(d));
                    }
                  } catch(_) {}
                }, 700);
              </script>
            </body>
            </html>
        """.trimIndent()

        webView.loadDataWithBaseURL(
            "https://flix.loja-am.top",
            html,
            "text/html",
            "utf-8",
            null
        )
    }

    private fun switchToMobileWatchFallback() {
        if (switchedToMobilePage || isFinishing || isDestroyed) return
        switchedToMobilePage = true
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            loadingSpinner.visibility = View.VISIBLE
            val tParam = if (initialStartSec > 0) "&t=${initialStartSec}s" else ""
            runCatching { webView.loadUrl("https://m.youtube.com/watch?v=$videoId$tParam") }
        }
    }

    private fun injectAdSkipAndCleanUi() {
        val pausedFlag = if (isPausedByUser) "true" else "false"
        val js = """
            (function() {
              window.__zyvUserPaused = $pausedFlag;
              if (!document.getElementById('zyv-yt-fullscreen-css')) {
                var st = document.createElement('style');
                st.id = 'zyv-yt-fullscreen-css';
                st.textContent =
                  'html, body { background: #000 !important; overflow: hidden !important; }' +
                  'ytm-mobile-topbar-renderer, ytm-item-section-renderer, .watch-below-the-player, ytm-comments-entry-point-header-renderer, ytm-engagement-panel-section-list-renderer, .related-chips-slot-wrapper { display: none !important; }' +
                  '#player-control-overlay, .player-controls-content, .player-controls-background, ytm-custom-control, .ytp-unmute, .ytp-unmute-inner, .ytm-unmute-button, .ytm-sound-button, [class*="unmute"], [class*="mute-icon"], button[aria-label*="som"], button[aria-label*="Unmute"], button[aria-label*="Mute"], .ytp-bezel, .ytp-bezel-text-wrapper, .ytp-large-play-button, .ytp-cued-thumbnail-overlay, .ytp-cued-thumbnail-overlay-image, .ytm-player-overlay-play-button, .ytp-caption-window-container { display: none !important; visibility: hidden !important; opacity: 0 !important; pointer-events: none !important; }' +
                  '#player-container-id, .player-container, .html5-video-player { position: fixed !important; inset: 0 !important; width: 100vw !important; height: 100vh !important; max-width: 100vw !important; max-height: 100vh !important; z-index: 9999 !important; background: #000 !important; }' +
                  'video.html5-main-video { position: fixed !important; top: 0 !important; left: 0 !important; width: 100vw !important; height: 100vh !important; max-width: 100vw !important; max-height: 100vh !important; z-index: 2147483647 !important; background: #000 !important; object-fit: contain !important; }';
                (document.head || document.documentElement).appendChild(st);
              }
              if (!window.__zyvAdCleaner) {
                window.__zyvAdCleaner = setInterval(function() {
                  try {
                    var skip = document.querySelector('.ytp-ad-skip-button, .ytp-skip-ad-button, .ytp-ad-skip-button-modern');
                    if (skip) skip.click();
                    var adShowing = document.querySelector('.ad-showing');
                    var v = document.querySelector('video');
                    if (v) {
                      if (adShowing) {
                        v.muted = true;
                        if (isFinite(v.duration) && v.duration > 0 && v.duration <= 180 && v.currentTime < v.duration - 0.8) {
                          v.currentTime = v.duration - 0.3;
                        }
                      } else {
                        if (v.muted) {
                          var unmuteBtn = document.querySelector('.ytp-unmute, .ytm-unmute-button, button[aria-label*="Ativar som"], button[aria-label*="Unmute"]');
                          if (unmuteBtn) { try { unmuteBtn.click(); } catch(_) {} }
                          v.muted = false;
                        }
                        if (v.volume < 0.95) v.volume = 1.0;
                        if (v.paused && !window.__zyvUserPaused && !(isFinite(v.duration) && v.duration > 0 && v.currentTime >= v.duration - 0.8)) {
                          try { v.play(); } catch(_) {}
                        }
                        if (isFinite(v.duration) && v.duration > 0) {
                          ZyveronYtBridge.onTimeUpdate(Math.floor(v.currentTime || 0), Math.floor(v.duration));
                        }
                      }
                    }
                    var promos = document.querySelectorAll('ytd-popup-container, tp-yt-paper-dialog, .ytm-promoted-sparkles-web-renderer');
                    promos.forEach(function(p) { p.style.display = 'none'; });
                  } catch(_) {}
                }, 500);
              }
              window.zyvTogglePlay = function() {
                var v = document.querySelector('video');
                if (v) { if (window.__zyvUserPaused) v.pause(); else { v.muted = false; v.play(); } }
              };
              window.zyvSeek = function(delta) {
                var v = document.querySelector('video');
                if (v) { v.currentTime = Math.max(0, (v.currentTime || 0) + delta); }
              };
              window.zyvSeekTo = function(targetSec) {
                var v = document.querySelector('video');
                if (v) { v.currentTime = Math.max(0, targetSec || 0); }
              };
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
        fun onTimeUpdate(currentSec: Int, durationSec: Int) {
            if (isFinishing || isDestroyed) return
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (durationSec > 0 && totalDurationSec != durationSec) {
                    totalDurationSec = durationSec
                    seekBar.max = durationSec
                    txtTotalDuration.text = formatSec(durationSec)
                }
                if (!isUserDraggingSeekBar) {
                    seekBar.progress = currentSec.coerceIn(0, seekBar.max.coerceAtLeast(1))
                    txtCurrentTime.text = formatSec(currentSec)
                }
            }
        }

        @JavascriptInterface
        fun onPlayerState(state: Int) {
            if (isFinishing || isDestroyed) return
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                // Nunca marca isPausedByUser = true por eventos automaticos do YouTube!
                // Apenas sincroniza o rotulo do botao caso esteja tocando e nao pausado pelo usuario.
                if (state == 1 && !isPausedByUser) {
                    btnPlayPause.text = "⏸ Pausar"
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
        webView.resumeTimers()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(autoHideControlsRunnable)
        runCatching {
            webView.stopLoading()
            webView.removeJavascriptInterface("ZyveronYtBridge")
            webView.loadUrl("about:blank")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }
}
