package com.vortexmax.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.vortexmax.app.data.NetworkSecurityHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class KaraokeActivity : AppCompatActivity() {

    private lateinit var rootContainer: FrameLayout
    private lateinit var nativeVideoView: PlayerView
    private lateinit var webView: WebView
    private var karaokeExo: ExoPlayer? = null
    private var activeReqId: Int = 0
    private var isMuted: Boolean = false
    private var nativeVideoVisible: Boolean = false
    private var audioFocusRequest: AudioFocusRequest? = null

    @OptIn(UnstableApi::class)
    private val onsetProcessor = KaraokeOnsetAudioProcessor(
        onAudioStartDetected = { onsetSec ->
            emitNativeAudioEvent("onset", onsetSec, 0.0)
        },
        onPostVignetteDetected = { postVignetteSec, firstSoundSec ->
            emitNativeAudioEvent("vignette_end", postVignetteSec, firstSoundSec)
        }
    )

    private val uiHandler = Handler(Looper.getMainLooper())
    private val exoTicker = object : Runnable {
        override fun run() {
            val exo = karaokeExo
            if (exo != null && !isFinishing && !isDestroyed) {
                val posMs = exo.currentPosition.coerceAtLeast(0L)
                val durMs = exo.duration.coerceAtLeast(0L)
                if (durMs > 0L) {
                    emitNativeAudioEvent("time", posMs / 1000.0, durMs / 1000.0)
                }
                uiHandler.postDelayed(this, 120L)
            }
        }
    }

    private val http = NetworkSecurityHelper.createCompatOkHttpClient(
        connectTimeoutSec = 10,
        readTimeoutSec = 18
    )

    private val vrUserAgent =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private val iosUserAgent =
        "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)"
    private val desktopUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private data class LrcCandidate(
        val syncedLyrics: String,
        val plainLyrics: String,
        val durationSec: Int,
        val firstLineSec: Double,
        val lastLineSec: Double,
        val isLive: Boolean,
        val matchQuality: Int
    )

    /**
     * Detector acústico PCM de 2 estágios (sem alterar nenhum sample de áudio):
     * 1) Estágio 1 ("onset"): mede vinhetas silenciosas de abertura (até 45s) até o 1º acorde real.
     * 2) Estágio 2 ("vignette_end"): detecta vinhetas sonoras de canais de karaokê (jingle/efeito de abertura
     *    seguido de vale de silêncio >= 250ms e reentrada sustentada da introdução musical real).
     */
    @UnstableApi
    private class KaraokeOnsetAudioProcessor(
        private val onAudioStartDetected: (Double) -> Unit,
        private val onPostVignetteDetected: (Double, Double) -> Unit
    ) : BaseAudioProcessor() {

        @Volatile private var trackingEnabled = false
        @Volatile private var firstOnsetReported = false
        @Volatile private var postVignetteReported = false

        private var totalFramesRead = 0L
        private var windowStartFrame = 0L
        private var windowFramesAccum = 0L
        private var windowAbsSum = 0L
        private var windowSamplesAccum = 0

        private var activeWindows = 0
        private var candidateOnsetSec = 0.0
        private var firstSoundSec = 0.0

        private var jingleWindows = 0
        private var jingleAmpSum = 0L
        private var quietWindows = 0
        private var inPostJingleGap = false
        private var gapWindowsTotal = 0
        private var reentryWindows = 0
        private var reentryDipTolerance = 0
        private var reentryCandidateSec = 0.0

        fun resetForNewTrack(enableDetection: Boolean) {
            trackingEnabled = enableDetection
            firstOnsetReported = false
            postVignetteReported = false
            totalFramesRead = 0L
            windowStartFrame = 0L
            windowFramesAccum = 0L
            windowAbsSum = 0L
            windowSamplesAccum = 0
            activeWindows = 0
            candidateOnsetSec = 0.0
            firstSoundSec = 0.0
            jingleWindows = 0
            jingleAmpSum = 0L
            quietWindows = 0
            inPostJingleGap = false
            gapWindowsTotal = 0
            reentryWindows = 0
            reentryDipTolerance = 0
            reentryCandidateSec = 0.0
        }

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            val validEncoding = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
            return if (validEncoding && inputAudioFormat.channelCount >= 1) {
                inputAudioFormat
            } else {
                AudioProcessor.AudioFormat.NOT_SET
            }
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            val remaining = inputBuffer.remaining()
            if (remaining == 0) return

            if (trackingEnabled && (!firstOnsetReported || !postVignetteReported) && inputAudioFormat.sampleRate > 0) {
                val sr = inputAudioFormat.sampleRate
                val ch = inputAudioFormat.channelCount.coerceAtLeast(1)
                val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
                val bytesPerSample = if (isFloat) 4 else 2
                val bytesPerFrame = bytesPerSample * ch
                val maxInspectFrames = sr * 45L
                val framesPerWindow = (sr / 20).coerceAtLeast(1).toLong() // Janelas de 50ms

                if (totalFramesRead < maxInspectFrames && remaining >= bytesPerFrame) {
                    val view = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                    val basePos = view.position()
                    val framesInBuf = remaining / bytesPerFrame
                    var f = 0
                    while (f < framesInBuf) {
                        if (windowFramesAccum == 0L) {
                            windowStartFrame = totalFramesRead + f
                        }
                        if ((f and 3) == 0) {
                            val byteOffset = basePos + f * bytesPerFrame
                            val sampleAmp = if (isFloat) {
                                val fl = view.getFloat(byteOffset)
                                if (fl.isNaN() || fl.isInfinite()) 0 else (abs(fl).coerceAtMost(1.0f) * 32767f).toInt()
                            } else {
                                abs(view.getShort(byteOffset).toInt())
                            }
                            windowAbsSum += sampleAmp
                            windowSamplesAccum++
                        }
                        windowFramesAccum++
                        if (windowFramesAccum >= framesPerWindow) {
                            val avgAmp = if (windowSamplesAccum > 0) (windowAbsSum / windowSamplesAccum) else 0L
                            val winSec = windowStartFrame.toDouble() / sr.toDouble()
                            evaluateWindow(winSec, avgAmp)
                            windowFramesAccum = 0L
                            windowAbsSum = 0L
                            windowSamplesAccum = 0
                        }
                        f++
                    }
                    totalFramesRead += framesInBuf
                } else if (totalFramesRead >= maxInspectFrames) {
                    firstOnsetReported = true
                    postVignetteReported = true
                }
            }

            replaceOutputBuffer(remaining).put(inputBuffer).flip()
        }

        private fun evaluateWindow(winSec: Double, avgAmp: Long) {
            if (!firstOnsetReported) {
                if (avgAmp > 420L) {
                    if (activeWindows == 0) {
                        candidateOnsetSec = winSec
                    }
                    activeWindows++
                    // 200ms (4 janelas de 50ms) confirmam o 1º som real
                    if (activeWindows >= 4) {
                        firstOnsetReported = true
                        firstSoundSec = candidateOnsetSec
                        jingleWindows = activeWindows
                        jingleAmpSum = avgAmp * activeWindows
                        onAudioStartDetected(firstSoundSec)
                        // Se já começou após 5.5s de silêncio, a abertura já era silenciosa (sem jingle prévio)
                        if (firstSoundSec >= 5.5) {
                            postVignetteReported = true
                        }
                    }
                } else {
                    activeWindows = 0
                }
                return
            }

            if (postVignetteReported) return

            // Monitora até os primeiros 25s para detectar fim de vinheta sonora (jingle + vale de energia/silêncio + música real)
            if (winSec > 25.0 || firstSoundSec >= 5.5) {
                postVignetteReported = true
                return
            }

            val jingleAvg = if (jingleWindows > 0) (jingleAmpSum / jingleWindows) else 0L
            // Detecta tanto silêncio absoluto (< 250) quanto vale relativo de reverb (> 72% de queda na energia da vinheta)
            val relativeValleyThreshold = maxOf(250L, (jingleAvg * 28L) / 100L)

            if (!inPostJingleGap) {
                if (avgAmp >= relativeValleyThreshold) {
                    jingleWindows++
                    jingleAmpSum += avgAmp
                    quietWindows = 0
                    if (jingleWindows > 340) {
                        postVignetteReported = true
                    }
                } else {
                    quietWindows++
                    // Vinheta sonora entre 0.7s (14 janelas) e 16.5s (330 janelas) seguida de >= 200ms (4 janelas) de vale
                    if (jingleWindows in 14..330 && jingleAvg >= 520L && quietWindows >= 4) {
                        inPostJingleGap = true
                        gapWindowsTotal = quietWindows
                        reentryWindows = 0
                        reentryDipTolerance = 0
                    }
                }
            } else {
                val reentryThreshold = maxOf(440L, (relativeValleyThreshold * 18L) / 10L)
                if (avgAmp > reentryThreshold) {
                    if (reentryWindows == 0) {
                        reentryCandidateSec = winSec
                    }
                    reentryWindows++
                    reentryDipTolerance = 0
                    // Confirma entrada real da introdução musical ao sustentar >= 750ms (15 janelas)
                    if (reentryWindows >= 15) {
                        postVignetteReported = true
                        onPostVignetteDetected(reentryCandidateSec, firstSoundSec)
                    }
                } else if (reentryWindows > 0 && avgAmp >= 240L && reentryDipTolerance < 2) {
                    reentryDipTolerance++
                    reentryWindows++
                } else {
                    reentryWindows = 0
                    reentryDipTolerance = 0
                    gapWindowsTotal++
                    if (gapWindowsTotal > 120) {
                        postVignetteReported = true
                    }
                }
            }
        }
    }

    @OptIn(UnstableApi::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        rootContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#040B1A"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        nativeVideoView = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }

        rootContainer.addView(nativeVideoView)
        rootContainer.addView(webView)
        setContentView(rootContainer)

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
            val rawUa = runCatching { WebSettings.getDefaultUserAgent(this@KaraokeActivity) }.getOrNull().orEmpty()
            userAgentString = if (rawUa.isNotBlank()) {
                rawUa.replace("; wv)", ")").replace("Version/4.0 ", "")
            } else {
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            }
        }

        requestKaraokeAudioFocus()

        webView.addJavascriptInterface(KaraokeBridge(), "ZyveronKaraokeBridge")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                runCatching {
                    (webView.parent as? ViewGroup)?.removeView(webView)
                    webView.destroy()
                }
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this@KaraokeActivity,
                        "Karaokê reiniciado para liberar memória do aparelho.",
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                }
                return true
            }
        }

        val html = assets.open("zyveron_karaoke.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        webView.loadDataWithBaseURL(
            "https://flix.loja-am.top",
            html,
            "text/html",
            "utf-8",
            null
        )
    }

    private fun requestKaraokeAudioFocus() {
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val attrs = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener { }
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        }
    }

    private fun abandonKaraokeAudioFocus() {
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
            audioFocusRequest = null
        }
    }

    private fun emitNativeAudioEvent(event: String, posSec: Double = 0.0, durSec: Double = 0.0, info: String = "") {
        val safeInfo = JSONObject.quote(info)
        val js = "if(window.__zyvKaraokeNative){window.__zyvKaraokeNative('$event',$posSec,$durSec,$safeInfo);}"
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                runCatching { webView.evaluateJavascript(js, null) }
            }
        }
    }

    @OptIn(UnstableApi::class)
    private fun buildExoPlayerWithOnsetDetector(): ExoPlayer {
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(true)
                    .setAudioProcessors(arrayOf(onsetProcessor))
                    .build()
            }
        }
        return ExoPlayer.Builder(this, renderersFactory).build().also { created ->
            created.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    emitNativeAudioEvent(if (isPlaying) "playing" else "paused")
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) {
                        emitNativeAudioEvent("ended")
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    emitNativeAudioEvent("error", 0.0, 0.0, "Fallback para player secundário.")
                }
            })
        }
    }

    @OptIn(UnstableApi::class)
    private fun startNativePlayback(url: String, customUa: String, startSec: Int = 0, showVideo: Boolean = false) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            uiHandler.removeCallbacks(exoTicker)
            onsetProcessor.resetForNewTrack(enableDetection = (startSec == 0 && !showVideo))
            val exo = karaokeExo ?: buildExoPlayerWithOnsetDetector().also { karaokeExo = it }

            nativeVideoVisible = showVideo
            if (showVideo) {
                nativeVideoView.player = exo
                nativeVideoView.visibility = View.VISIBLE
            } else {
                nativeVideoView.player = null
                nativeVideoView.visibility = View.GONE
            }

            val ua = customUa.ifBlank { desktopUserAgent }
            val httpFactory = OkHttpDataSource.Factory(http).setUserAgent(ua)
            val isHls = url.contains(".m3u8", ignoreCase = true) || url.contains("manifest", ignoreCase = true)
            val mediaItem = if (isHls) {
                MediaItem.Builder()
                    .setUri(Uri.parse(url))
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build()
            } else {
                MediaItem.fromUri(Uri.parse(url))
            }
            val mediaSrc = if (isHls) {
                DefaultMediaSourceFactory(httpFactory).createMediaSource(mediaItem)
            } else {
                ProgressiveMediaSource.Factory(httpFactory).createMediaSource(mediaItem)
            }
            exo.volume = if (isMuted) 0f else 1f
            exo.setMediaSource(mediaSrc)
            exo.prepare()
            if (startSec > 0) {
                exo.seekTo(startSec.toLong() * 1000L)
            }
            exo.play()
            uiHandler.post(exoTicker)
        }
    }

    inner class KaraokeBridge {

        @JavascriptInterface
        fun searchCatalog(reqId: Int, query: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                val payload = JSONObject()
                try {
                    val tracks = searchSongsWithYoutubeFallback(query)
                    payload.put("ok", true)
                    payload.put("data", tracks)
                } catch (e: Exception) {
                    payload.put("ok", false)
                    payload.put("error", e.message ?: "Catálogo de Karaokê indisponível no momento.")
                }
                deliverCallback(reqId, payload)
            }
        }

        @JavascriptInterface
        fun prepareKaraokeSession(reqId: Int, title: String, artist: String, directVideoId: String, targetDurationSec: Int) {
            lifecycleScope.launch(Dispatchers.IO) {
                val payload = JSONObject()
                try {
                    coroutineScope {
                        val lyricsDeferred = async { fetchAllLyricsCandidates(title, artist) }
                        val videosDeferred = async {
                            val fetched = fetchKaraokeYoutubeCandidates(title, artist, targetDurationSec)
                            if (directVideoId.isNotBlank()) {
                                val arr = JSONArray()
                                arr.put(JSONObject().apply {
                                    put("id", directVideoId)
                                    put("title", "$title - $artist (Karaokê)")
                                    put("durationSec", targetDurationSec)
                                })
                                for (i in 0 until fetched.length()) {
                                    val item = fetched.optJSONObject(i) ?: continue
                                    if (item.optString("id") != directVideoId) arr.put(item)
                                }
                                arr
                            } else {
                                fetched
                            }
                        }

                        val lrcCandidates = lyricsDeferred.await()
                        val rawVideos = videosDeferred.await()

                        // Pareamento Matriz Ótimo: escolhe o par (Vídeo Karaokê × Versão LRCLIB) com mesma duração musical!
                        val requestedLive = title.contains("ao vivo", ignoreCase = true) || title.contains("live", ignoreCase = true)
                        val syncedList = lrcCandidates.filter { it.syncedLyrics.isNotBlank() }
                        val bestPlain = lrcCandidates.firstOrNull { it.plainLyrics.isNotBlank() }?.plainLyrics.orEmpty()

                        var chosenLrc: LrcCandidate? = null
                        var orderedVideos = rawVideos
                        var bestDurationDiff = 999

                        if (syncedList.isNotEmpty() && rawVideos.length() > 0) {
                            data class VideoEntry(
                                val obj: JSONObject,
                                val idx: Int,
                                val durSec: Int,
                                val baseScore: Int,
                                val isLiveVideo: Boolean
                            )
                            val videoEntries = mutableListOf<VideoEntry>()
                            for (i in 0 until rawVideos.length()) {
                                val v = rawVideos.optJSONObject(i) ?: continue
                                val dSec = v.optInt("durationSec", parseDurationSec(v.optString("duration", "")))
                                val bScore = v.optInt("karaokeScore", 50) - (i * 4)
                                val vTitle = v.optString("title", "")
                                val vLive = vTitle.contains("ao vivo", ignoreCase = true) ||
                                    vTitle.contains("dvd", ignoreCase = true) ||
                                    vTitle.contains("acústico", ignoreCase = true) ||
                                    vTitle.contains("acustico", ignoreCase = true)
                                videoEntries.add(VideoEntry(v, i, dSec, bScore, vLive))
                            }

                            var bestPairScore = Int.MIN_VALUE
                            var bestVideoIdx = 0

                            for (vEntry in videoEntries) {
                                for (lrc in syncedList) {
                                    var pairScore = vEntry.baseScore + lrc.matchQuality
                                    if (requestedLive || vEntry.isLiveVideo) {
                                        pairScore += if (lrc.isLive) 18 else -12
                                    } else if (lrc.isLive) {
                                        pairScore -= 35
                                    }

                                    // Dá preferência ao .LRC cuja duração bate com a gravação oficial do catálogo (evita LRC de videoclipe longo)
                                    if (targetDurationSec > 30 && lrc.durationSec > 30) {
                                        val catalogDiff = abs(targetDurationSec - lrc.durationSec)
                                        pairScore += when {
                                            catalogDiff <= 3 -> 16
                                            catalogDiff <= 8 -> 6
                                            catalogDiff > 22 -> -18
                                            else -> 0
                                        }
                                    }

                                    val signedDiff = if (vEntry.durSec > 30 && lrc.durationSec > 30) {
                                        vEntry.durSec - lrc.durationSec
                                    } else if (targetDurationSec > 30 && lrc.durationSec > 30) {
                                        targetDurationSec - lrc.durationSec
                                    } else {
                                        4
                                    }
                                    val absDiff = abs(signedDiff)

                                    pairScore += when {
                                        // Duração idêntica
                                        signedDiff in -2..3 -> 98
                                        // Vídeo com vinheta padrão de canal de karaokê (+4s a +12s sobre o áudio original)
                                        signedDiff in 4..12 -> 82
                                        signedDiff in -6..-3 || signedDiff in 13..18 -> 50
                                        // Playback de karaokê com introdução longa encurtada (compensável automaticamente!)
                                        signedDiff in -28..-7 && lrc.firstLineSec >= 12.0 && (lrc.firstLineSec + signedDiff) >= 3.0 -> 34
                                        // Vídeo com vinheta longa (+19s a +24s)
                                        signedDiff in 19..24 -> 18
                                        else -> -75
                                    }

                                    if (pairScore > bestPairScore) {
                                        bestPairScore = pairScore
                                        chosenLrc = lrc
                                        bestVideoIdx = vEntry.idx
                                        bestDurationDiff = absDiff
                                    }
                                }
                            }

                            // Coloca o vídeo de karaokê cujo tempo melhor casou com o .LRC na posição 0!
                            if (bestVideoIdx > 0) {
                                val reordered = JSONArray()
                                rawVideos.optJSONObject(bestVideoIdx)?.let { reordered.put(it) }
                                for (i in 0 until rawVideos.length()) {
                                    if (i != bestVideoIdx) {
                                        rawVideos.optJSONObject(i)?.let { reordered.put(it) }
                                    }
                                }
                                orderedVideos = reordered
                            }
                        } else if (syncedList.isNotEmpty()) {
                            chosenLrc = syncedList.maxByOrNull { cand ->
                                var sc = cand.matchQuality
                                if (!requestedLive && cand.isLive) sc -= 35
                                if (targetDurationSec > 30 && cand.durationSec > 30) {
                                    val diff = abs(targetDurationSec - cand.durationSec)
                                    sc -= diff * 2
                                    bestDurationDiff = minOf(bestDurationDiff, diff)
                                } else {
                                    bestDurationDiff = 0
                                }
                                sc
                            }
                        }

                        // Sempre prioriza legendas manuais sincronizadas pelo próprio canal de karaokê do vídeo vencedor, se existirem!
                        val topVideoObj = orderedVideos.optJSONObject(0)
                        val topVideoId = topVideoObj?.optString("id", "").orEmpty()
                        val topVideoDur = topVideoObj?.optInt("durationSec", 0) ?: 0
                        var finalSynced = chosenLrc?.syncedLyrics.orEmpty()
                        var finalLrcDuration = chosenLrc?.durationSec ?: 0
                        var finalFirstLineSec = chosenLrc?.firstLineSec ?: 0.0
                        var finalLastLineSec = chosenLrc?.lastLineSec ?: 0.0
                        var nativeVideoSynced = false

                        val canCompensateLongIntro = chosenLrc != null &&
                            chosenLrc.firstLineSec >= 12.0 &&
                            topVideoDur > 30 &&
                            chosenLrc.durationSec > 30 &&
                            (topVideoDur - chosenLrc.durationSec) in -28..24

                        var syncTrusted = bestDurationDiff <= 22 || canCompensateLongIntro

                        if (topVideoId.isNotBlank()) {
                            val captionLrc = extractManualYoutubeSubtitlesAsLrc(topVideoId)
                            if (captionLrc.isNotBlank()) {
                                val subBounds = parseLrcTimeBounds(captionLrc)
                                finalSynced = captionLrc
                                finalLrcDuration = if (topVideoDur > 0) topVideoDur else finalLrcDuration
                                finalFirstLineSec = subBounds.first
                                finalLastLineSec = subBounds.second
                                nativeVideoSynced = true
                                syncTrusted = true
                            }
                        }

                        // Sincronia LRC estrita garantida: legenda manual própria do vídeo OU mesma gravação/BPM (diferença <= 4s)
                        val strictLrcMatch = finalSynced.isNotBlank() && (
                            nativeVideoSynced ||
                                (topVideoDur > 30 && finalLrcDuration > 30 && abs(topVideoDur - finalLrcDuration) <= 4)
                            )

                        payload.put("ok", true)
                        payload.put("syncedLyrics", finalSynced)
                        payload.put("plainLyrics", chosenLrc?.plainLyrics?.ifBlank { bestPlain } ?: bestPlain)
                        payload.put("lrcDurationSec", finalLrcDuration)
                        payload.put("targetDurationSec", targetDurationSec)
                        payload.put("firstLineSec", finalFirstLineSec)
                        payload.put("lastLineSec", finalLastLineSec)
                        payload.put("nativeVideoSynced", nativeVideoSynced)
                        payload.put("strictLrcMatch", strictLrcMatch)
                        payload.put("durationDiffSec", if (bestDurationDiff == 999) 0 else bestDurationDiff)
                        payload.put("syncTrusted", syncTrusted && finalSynced.isNotBlank())
                        payload.put("videos", orderedVideos)
                    }
                } catch (e: Exception) {
                    payload.put("ok", false)
                    payload.put("error", e.message ?: "Não foi possível preparar o playback de Karaokê.")
                }
                deliverCallback(reqId, payload)
            }
        }

        @JavascriptInterface
        fun startNativeFallback(reqId: Int, videoId: String, fallbackQuery: String, startSec: Int) {
            startNativeMedia(reqId, videoId, fallbackQuery, startSec, false)
        }

        @JavascriptInterface
        fun startNativeMedia(reqId: Int, videoId: String, fallbackQuery: String, startSec: Int, includeVideo: Boolean) {
            activeReqId = reqId
            val safeStart = startSec.coerceAtLeast(0)
            lifecycleScope.launch(Dispatchers.IO) {
                var streamPair: Pair<String, String>? = null
                runCatching {
                    if (videoId.isNotBlank()) {
                        streamPair = if (includeVideo) extractVideoStream(videoId) else extractAudioStream(videoId)
                    }
                    if (streamPair == null && fallbackQuery.isNotBlank()) {
                        val rawList = fetchYouTubeSearch("$fallbackQuery karaoke instrumental")
                        val list = filterAndRankKaraokeVideos(rawList, fallbackQuery, "", 0)
                        val max = minOf(list.length(), 3)
                        for (i in 0 until max) {
                            if (activeReqId != reqId) return@launch
                            val vid = list.optJSONObject(i)?.optString("id", "").orEmpty()
                            if (vid.isNotBlank()) {
                                val cand = if (includeVideo) extractVideoStream(vid) else extractAudioStream(vid)
                                if (cand != null) {
                                    streamPair = cand
                                    break
                                }
                            }
                        }
                    }
                }
                if (activeReqId != reqId) return@launch
                val resolved = streamPair
                if (resolved != null) {
                    emitNativeAudioEvent("ready", safeStart.toDouble(), 0.0, if (includeVideo) "video" else "audio")
                    startNativePlayback(resolved.first, resolved.second, safeStart, showVideo = includeVideo)
                } else {
                    emitNativeAudioEvent("error", 0.0, 0.0, "Alternando para reprodutor web.")
                }
            }
        }

        @JavascriptInterface
        fun setNativeVideoBounds(cssLeft: Float, cssTop: Float, cssWidth: Float, cssHeight: Float, cssViewportW: Float, cssViewportH: Float, visible: Boolean) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                nativeVideoVisible = visible
                if (!visible || cssWidth <= 2f || cssHeight <= 2f || cssViewportW <= 0f || cssViewportH <= 0f) {
                    nativeVideoView.visibility = View.GONE
                    return@runOnUiThread
                }
                val rootW = rootContainer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                val rootH = rootContainer.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
                val scaleX = rootW.toFloat() / cssViewportW
                val scaleY = rootH.toFloat() / cssViewportH
                val lp = FrameLayout.LayoutParams(
                    (cssWidth * scaleX).toInt().coerceAtLeast(2),
                    (cssHeight * scaleY).toInt().coerceAtLeast(2),
                    Gravity.TOP or Gravity.START
                ).apply {
                    leftMargin = (cssLeft * scaleX).toInt().coerceAtLeast(0)
                    topMargin = (cssTop * scaleY).toInt().coerceAtLeast(0)
                }
                nativeVideoView.layoutParams = lp
                if (nativeVideoView.player != null) {
                    nativeVideoView.visibility = View.VISIBLE
                }
            }
        }

        @JavascriptInterface
        fun toggleNativePlay() {
            runOnUiThread {
                val exo = karaokeExo ?: return@runOnUiThread
                if (exo.isPlaying) exo.pause() else exo.play()
            }
        }

        @JavascriptInterface
        fun seekNative(sec: Int) {
            runOnUiThread {
                karaokeExo?.seekTo(sec.coerceAtLeast(0).toLong() * 1000L)
            }
        }

        @JavascriptInterface
        fun setMuted(muted: Boolean) {
            isMuted = muted
            runOnUiThread {
                karaokeExo?.volume = if (muted) 0f else 1f
            }
        }

        @JavascriptInterface
        fun stopNative() {
            activeReqId++
            runOnUiThread {
                uiHandler.removeCallbacks(exoTicker)
                nativeVideoVisible = false
                nativeVideoView.visibility = View.GONE
                nativeVideoView.player = null
                karaokeExo?.stop()
            }
        }

        @JavascriptInterface
        fun closeScreen() {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) finish()
            }
        }
    }

    private fun deliverCallback(reqId: Int, payload: JSONObject) {
        val js = "if(window.__zyvKaraokeResolve){window.__zyvKaraokeResolve($reqId, $payload);}"
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                runCatching { webView.evaluateJavascript(js, null) }
            }
        }
    }

    private fun searchSongsWithYoutubeFallback(query: String): JSONArray {
        val cleanQuery = query.trim()
        val out = JSONArray()

        // 1) Busca faixas limpas com capa, título, artista completo e duração exata de estúdio via iTunes Catalog
        runCatching {
            val cleanTerm = cleanQuery.replace(Regex("\\bkaraok[eê]\\b", RegexOption.IGNORE_CASE), "").trim().ifBlank { cleanQuery }
            val encoded = URLEncoder.encode(cleanTerm, "UTF-8")
            val url = "https://itunes.apple.com/search?country=BR&media=music&entity=song&limit=20&term=$encoded"
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val root = JSONObject(resp.body?.string().orEmpty())
                    val results = root.optJSONArray("results") ?: JSONArray()
                    val seenKeys = HashSet<String>()
                    for (i in 0 until results.length()) {
                        val s = results.optJSONObject(i) ?: continue
                        val title = s.optString("trackName", "").trim()
                        val artist = s.optString("artistName", "").trim()
                        val trackId = s.optLong("trackId", 0L)
                        if (title.isBlank() || artist.isBlank() || trackId <= 0L) continue
                        val dedupKey = "${normalizeForCompare(title)}|${normalizeForCompare(artist)}"
                        if (!seenKeys.add(dedupKey)) continue

                        val durMs = s.optLong("trackTimeMillis", 0L)
                        val durLabel = if (durMs > 0L) {
                            val totalSec = (durMs / 1000L).toInt()
                            String.format("%d:%02d", totalSec / 60, totalSec % 60)
                        } else ""

                        out.put(JSONObject().apply {
                            put("id", "it_$trackId")
                            put("videoId", "")
                            put("title", title)
                            put("artist", artist)
                            put("duration", durLabel)
                            put("image", s.optString("artworkUrl100", "").replace("100x100bb", "300x300bb").replace("http://", "https://"))
                        })
                    }
                }
            }
        }

        if (out.length() >= 6) return out

        // 2) Complementa com resultados estritamente de Karaokê/Playback do YouTube caso seja música regional
        runCatching {
            val ytItems = fetchYouTubeSearch("$cleanQuery karaoke instrumental")
            val filtered = filterAndRankKaraokeVideos(ytItems, cleanQuery, "", 0)
            for (i in 0 until filtered.length()) {
                if (out.length() >= 20) break
                val item = filtered.optJSONObject(i) ?: continue
                val vid = item.optString("id", "")
                if (vid.isBlank()) continue
                val rawTitle = item.optString("title", "")
                val cleanedTitle = rawTitle
                    .replace(Regex("\\(?\\[?\\s*karaok[eê].*?\\)?\\]?", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("\\(?\\[?\\s*(instrumental|playback|com letra|hd|oficial).*?\\)?\\]?", RegexOption.IGNORE_CASE), "")
                    .trim(' ', '-', '–', '|', '•')
                    .ifBlank { rawTitle }

                out.put(JSONObject().apply {
                    put("id", "yt_$vid")
                    put("videoId", vid)
                    put("title", cleanedTitle)
                    put("artist", item.optString("artist", "Karaokê"))
                    put("duration", item.optString("duration", ""))
                    put("image", item.optString("image", "https://i.ytimg.com/vi/$vid/mqdefault.jpg"))
                })
            }
        }

        return out
    }

    private fun parseDurationSec(durStr: String): Int {
        val parts = durStr.trim().split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    private fun filterAndRankKaraokeVideos(raw: JSONArray, title: String, artist: String, targetDurationSec: Int): JSONArray {
        data class Scored(val obj: JSONObject, val score: Int)
        val positiveTokens = listOf("karaoke", "karaokê", "videoke", "videokê", "playback", "instrumental", "sem voz", "backing track", "off vocal")
        val negativeTokens = listOf("clipe oficial", "official video", "official music video", "dvd ", "cover", "show completo", "pot-pourri", "medley", "react")
        val list = mutableListOf<Scored>()

        for (i in 0 until raw.length()) {
            val item = raw.optJSONObject(i) ?: continue
            val tLow = item.optString("title", "").lowercase()
            val cLow = item.optString("artist", "").lowercase()
            val combined = "$tLow $cLow"

            val hasPositive = positiveTokens.any { combined.contains(it) }
            if (!hasPositive) continue
            if (negativeTokens.any { tLow.contains(it) } && !tLow.contains("karaok") && !tLow.contains("playback")) continue

            var score = 0
            if (tLow.contains("karaoke") || tLow.contains("karaokê")) score += 50
            if (tLow.contains("playback") || tLow.contains("instrumental")) score += 35
            if (tLow.contains("sem voz") || tLow.contains("backing track")) score += 30
            if (tLow.contains("tom original") || tLow.contains("versão original") || tLow.contains("versao original")) score += 20
            if (cLow.contains("karaoke") || cLow.contains("karaokê") || cLow.contains("playback")) score += 20
            if (tLow.contains("com voz") || tLow.contains("guia vocal") || tLow.contains("c/ voz")) score -= 50
            if (tLow.contains("ao vivo") && !title.contains("ao vivo", ignoreCase = true)) score -= 18

            val candDur = parseDurationSec(item.optString("duration", ""))
            if (targetDurationSec > 30 && candDur > 30) {
                val diff = abs(candDur - targetDurationSec)
                score += when {
                    diff <= 3 -> 38
                    diff <= 8 -> 22
                    diff <= 15 -> 8
                    else -> -25
                }
            }
            val enriched = JSONObject(item.toString()).apply {
                put("durationSec", candDur)
                put("karaokeScore", score)
            }
            list.add(Scored(enriched, score))
        }

        val sorted = list.sortedByDescending { it.score }
        val out = JSONArray()
        sorted.forEach { out.put(it.obj) }
        return out
    }

    private fun fetchKaraokeYoutubeCandidates(title: String, artist: String, targetDurationSec: Int = 0): JSONArray {
        val cleanTitle = title
            .replace(Regex("\\(feat\\..*?\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\(ao vivo\\)", RegexOption.IGNORE_CASE), "")
            .trim()
        val cleanArtist = if (artist.equals("Karaokê", ignoreCase = true)) "" else artist.trim()

        val queries = listOf(
            listOf(cleanTitle, cleanArtist, "karaokê").filter { it.isNotBlank() }.joinToString(" "),
            listOf(cleanTitle, cleanArtist, "playback instrumental").filter { it.isNotBlank() }.joinToString(" ")
        )

        val merged = JSONArray()
        val seenIds = HashSet<String>()
        for (q in queries) {
            val raw = runCatching { fetchYouTubeSearch(q) }.getOrNull() ?: continue
            val ranked = filterAndRankKaraokeVideos(raw, cleanTitle, cleanArtist, targetDurationSec)
            for (i in 0 until ranked.length()) {
                val obj = ranked.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                if (id.isNotBlank() && seenIds.add(id)) {
                    merged.put(obj)
                }
            }
            if (merged.length() >= 6) break
        }
        return merged
    }

    private fun normalizeForCompare(input: String): String {
        val noAccents = Normalizer.normalize(input.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noAccents
            .replace("&", " e ")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun parseLrcTimeBounds(lrc: String): Pair<Double, Double> {
        val rx = Regex("\\[(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?\\]\\s*(.*)")
        var first = -1.0
        var last = 0.0
        for (line in lrc.lines()) {
            val m = rx.find(line) ?: continue
            val min = m.groupValues[1].toIntOrNull() ?: 0
            val sec = m.groupValues[2].toIntOrNull() ?: 0
            val fracRaw = m.groupValues[3]
            val frac = if (fracRaw.isEmpty()) 0.0 else {
                (fracRaw.toIntOrNull() ?: 0) / when (fracRaw.length) {
                    3 -> 1000.0
                    2 -> 100.0
                    else -> 10.0
                }
            }
            val t = min * 60.0 + sec + frac
            val text = m.groupValues[4].trim()
            if (text.isNotEmpty() && first < 0.0) first = t
            if (t > last) last = t
        }
        return (if (first < 0.0) 0.0 else first) to last
    }

    /**
     * Busca TODOS os candidatos de letras na LRCLIB preservando nomes completos de duplas (ex: "Chitãozinho & Xororó" e "Chitãozinho e Xororó")
     * para parear exatamente a versão (Estúdio vs Ao Vivo) com a duração real do vídeo de Karaokê!
     */
    private fun fetchAllLyricsCandidates(title: String, artist: String): List<LrcCandidate> {
        val cleanTitle = title
            .replace(Regex("\\(feat\\..*?\\)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\[.*?\\]"), "")
            .substringBefore(" - ")
            .trim()
            .ifBlank { title.trim() }
        val baseTitleNoParens = cleanTitle.replace(Regex("\\(.*?\\)"), "").trim().ifBlank { cleanTitle }

        val fullArtist = artist
            .takeIf { !it.equals("Karaokê", ignoreCase = true) }
            ?.replace(Regex("\\(feat\\..*?\\)", RegexOption.IGNORE_CASE), "")
            ?.substringBefore(" feat.")
            ?.substringBefore(" ft.")
            ?.trim()
            .orEmpty()

        // Mantém a dupla completa e testa tanto "&" quanto " e " (padrão Brasil na LRCLIB)
        val artistVariants = LinkedHashSet<String>()
        if (fullArtist.isNotBlank()) {
            artistVariants.add(fullArtist)
            if (fullArtist.contains("&")) {
                artistVariants.add(fullArtist.replace("&", " e ").replace(Regex("\\s+"), " ").trim())
            } else if (fullArtist.contains(" e ", ignoreCase = true)) {
                artistVariants.add(fullArtist.replace(Regex("\\s+e\\s+", RegexOption.IGNORE_CASE), " & ").trim())
            }
        }

        val normTargetTitle = normalizeForCompare(baseTitleNoParens)
        val normTargetArtist = normalizeForCompare(fullArtist)
        val artistTokens = normTargetArtist.split(" ").filter { it.length >= 3 }

        val urlsToQuery = mutableListOf<String>()
        if (artistVariants.isNotEmpty()) {
            for (artVar in artistVariants) {
                urlsToQuery.add(
                    "https://lrclib.net/api/search?track_name=${URLEncoder.encode(baseTitleNoParens, "UTF-8")}&artist_name=${URLEncoder.encode(artVar, "UTF-8")}"
                )
            }
        }
        urlsToQuery.add(
            "https://lrclib.net/api/search?q=${URLEncoder.encode("$baseTitleNoParens $fullArtist".trim(), "UTF-8")}"
        )

        val collected = mutableListOf<LrcCandidate>()
        val seenHashes = HashSet<Int>()

        for (qUrl in urlsToQuery) {
            runCatching {
                val req = Request.Builder()
                    .url(qUrl)
                    .header("User-Agent", "ZyveronPlusKaraoke/3.0 (https://flix.loja-am.top)")
                    .header("Accept", "application/json")
                    .build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val synced = obj.optString("syncedLyrics", "").trim()
                        val plain = obj.optString("plainLyrics", "").trim()
                        if (synced.isBlank() && plain.isBlank()) continue

                        val hash = (synced.ifBlank { plain }).hashCode()
                        if (!seenHashes.add(hash)) continue

                        val resTrack = obj.optString("trackName", "")
                        val resArtist = obj.optString("artistName", "")
                        val resAlbum = obj.optString("albumName", "")
                        val normResTrack = normalizeForCompare(resTrack)
                        val normResArtist = normalizeForCompare(resArtist)

                        var quality = 0
                        if (normResTrack == normTargetTitle) quality += 40
                        else if (normResTrack.contains(normTargetTitle) || normTargetTitle.contains(normResTrack)) quality += 22
                        else continue // Ignora músicas com título completamente diferente

                        if (artistTokens.isNotEmpty()) {
                            val matchedTokens = artistTokens.count { normResArtist.contains(it) }
                            if (matchedTokens == 0) continue // Evita letra de outro artista homônimo
                            quality += (matchedTokens * 25) / artistTokens.size.coerceAtLeast(1)
                            if (normResArtist == normTargetArtist) quality += 20
                        }

                        val isLive = listOf("ao vivo", "live", "acustico", "acústico", "dvd", "unplugged")
                            .any { resTrack.contains(it, ignoreCase = true) || resAlbum.contains(it, ignoreCase = true) }

                        val validSynced = if (synced.contains("[0")) synced else ""
                        val bounds = if (validSynced.isNotBlank()) parseLrcTimeBounds(validSynced) else (0.0 to 0.0)
                        val apiDur = obj.optDouble("duration", 0.0).toInt()
                        val effectiveDur = when {
                            apiDur > 30 && bounds.second <= apiDur + 4 -> apiDur
                            bounds.second > 30.0 -> bounds.second.toInt() + 8
                            else -> apiDur
                        }

                        collected.add(
                            LrcCandidate(
                                syncedLyrics = validSynced,
                                plainLyrics = plain,
                                durationSec = effectiveDur,
                                firstLineSec = bounds.first,
                                lastLineSec = bounds.second,
                                isLive = isLive,
                                matchQuality = quality
                            )
                        )
                    }
                }
            }
            if (collected.count { it.syncedLyrics.isNotBlank() } >= 20) break
        }

        return collected
    }

    /**
     * Se o próprio vídeo de Karaokê no YouTube possuir legenda manual sincronizada pelo canal,
     * converte VTT/SRT para .LRC (100% sincronizado com o próprio vídeo!).
     */
    private fun extractManualYoutubeSubtitlesAsLrc(videoId: String): String {
        val viaNp = runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val subs = info.subtitles ?: return@runCatching ""
            val manualSub = subs.firstOrNull { !it.isAutoGenerated && it.languageTag.startsWith("pt", ignoreCase = true) }
                ?: subs.firstOrNull { !it.isAutoGenerated && it.languageTag.startsWith("en", ignoreCase = true) }
                ?: subs.firstOrNull { !it.isAutoGenerated }
                ?: return@runCatching ""

            val subUrl = manualSub.content ?: return@runCatching ""
            if (!subUrl.startsWith("http")) return@runCatching ""
            val req = Request.Builder().url(subUrl).header("User-Agent", desktopUserAgent).build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                convertVttOrXmlToLrc(resp.body?.string().orEmpty())
            }
        }.getOrDefault("")
        if (viaNp.isNotBlank()) return viaNp

        // Fallback via Innertube captionTracks (pega legendas manuais mesmo quando NewPipe não lista)
        return runCatching {
            val payload =
                """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.60.19","androidSdkVersion":32,"hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", vrUserAgent)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            val trackUrl = http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use ""
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val tracks = root.getAsJsonObject("captions")
                    ?.getAsJsonObject("playerCaptionsTracklistRenderer")
                    ?.getAsJsonArray("captionTracks")
                    ?: return@use ""
                var chosenUrl = ""
                for (el in tracks) {
                    val obj = el.asJsonObject
                    val kind = obj.get("kind")?.asString.orEmpty()
                    if (kind.equals("asr", ignoreCase = true)) continue // Ignora legenda automática de voz
                    val baseUrl = obj.get("baseUrl")?.asString.orEmpty()
                    if (baseUrl.startsWith("http")) {
                        val lang = obj.get("languageCode")?.asString.orEmpty()
                        if (chosenUrl.isBlank() || lang.startsWith("pt", ignoreCase = true)) {
                            chosenUrl = baseUrl
                        }
                    }
                }
                chosenUrl
            }
            if (trackUrl.isBlank()) return@runCatching ""
            val subReq = Request.Builder().url(trackUrl).header("User-Agent", vrUserAgent).build()
            http.newCall(subReq).execute().use { r ->
                if (!r.isSuccessful) "" else convertVttOrXmlToLrc(r.body?.string().orEmpty())
            }
        }.getOrDefault("")
    }

    private fun convertVttOrXmlToLrc(raw: String): String {
        val out = StringBuilder()
        var count = 0
        // Suporte a TTML/srv1 XML (<text start="12.34">Linha</text>)
        if (raw.contains("<text") && raw.contains("start=")) {
            val rx = Regex("<text[^>]*start=\"([0-9.]+)\"[^>]*>(.*?)</text>", RegexOption.DOT_MATCHES_ALL)
            for (m in rx.findAll(raw)) {
                val sec = m.groupValues[1].toDoubleOrNull() ?: continue
                val txt = m.groupValues[2]
                    .replace(Regex("<[^>]+>"), "")
                    .replace("&amp;", "&")
                    .replace("&quot;", "\"")
                    .replace("&#39;", "'")
                    .replace("\n", " ")
                    .trim()
                if (txt.isNotBlank()) {
                    val mm = (sec / 60).toInt()
                    val ss = sec % 60
                    out.append(String.format(java.util.Locale.US, "[%02d:%05.2f] %s\n", mm, ss, txt))
                    count++
                }
            }
        } else {
            // Suporte a WebVTT / SRT (00:00:12.340 --> 00:00:16.000)
            val lines = raw.lines()
            val timeRx = Regex("(?:(\\d{1,2}):)?(\\d{2}):(\\d{2})[.,](\\d{2,3})\\s*-->")
            var currentStamp: String? = null
            val textBuf = mutableListOf<String>()

            fun flushCue() {
                val st = currentStamp
                if (st != null && textBuf.isNotEmpty()) {
                    val clean = textBuf.joinToString(" ").replace(Regex("<[^>]+>"), "").trim()
                    if (clean.isNotBlank()) {
                        out.append(st).append(' ').append(clean).append('\n')
                        count++
                    }
                }
                currentStamp = null
                textBuf.clear()
            }

            for (line in lines) {
                val m = timeRx.find(line)
                if (m != null) {
                    flushCue()
                    val hh = m.groupValues[1].toIntOrNull() ?: 0
                    val mm = (m.groupValues[2].toIntOrNull() ?: 0) + hh * 60
                    val ss = m.groupValues[3].toIntOrNull() ?: 0
                    val msStr = m.groupValues[4].take(2).padEnd(2, '0')
                    currentStamp = String.format(java.util.Locale.US, "[%02d:%02d.%s]", mm, ss, msStr)
                } else if (currentStamp != null) {
                    if (line.isBlank()) flushCue() else textBuf.add(line.trim())
                }
            }
            flushCue()
        }
        return if (count >= 5) out.toString() else ""
    }

    /**
     * Extrai stream de VÍDEO + ÁUDIO (MP4 720p/360p ou HLS) do próprio vídeo de Videokê/Karaokê
     * para reprodução nativa limpa no PlayerView do ExoPlayer (100% sincronizado sílaba por sílaba, 0% anúncios!).
     */
    private fun extractVideoStream(videoId: String): Pair<String, String>? {
        val np = runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            @Suppress("DEPRECATION")
            val muxed = info.videoStreams
                .filter { !it.isVideoOnly && !it.content.isNullOrBlank() }
                .maxByOrNull { it.resolution?.replace("p", "")?.toIntOrNull() ?: 0 }
                ?.content
            if (!muxed.isNullOrBlank()) return@runCatching muxed to desktopUserAgent
            val hls = info.hlsUrl
            if (!hls.isNullOrBlank()) return@runCatching hls to desktopUserAgent
            null
        }.getOrNull()
        if (np != null) return np

        val vrVideo = runCatching {
            val payload =
                """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.60.19","androidSdkVersion":32,"hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", vrUserAgent)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                if (root.getAsJsonObject("playabilityStatus")?.get("status")?.asString != "OK") return@runCatching null
                val sd = root.getAsJsonObject("streamingData") ?: return@runCatching null
                val muxed = sd.getAsJsonArray("formats")?.mapNotNull { el ->
                    val o = el.asJsonObject
                    val u = o.get("url")?.asString.orEmpty()
                    val h = o.get("height")?.asInt ?: 0
                    if (u.isNotBlank()) h to u else null
                }?.maxByOrNull { it.first }?.second
                muxed ?: sd.get("hlsManifestUrl")?.asString
            }
        }.getOrNull()
        if (!vrVideo.isNullOrBlank()) return vrVideo to vrUserAgent

        val iosVideo = runCatching {
            val payload =
                """{"context":{"client":{"clientName":"IOS","clientVersion":"19.45.4","deviceMake":"Apple","deviceModel":"iPhone16,2","hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", iosUserAgent)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                if (root.getAsJsonObject("playabilityStatus")?.get("status")?.asString != "OK") return@runCatching null
                val sd = root.getAsJsonObject("streamingData") ?: return@runCatching null
                sd.get("hlsManifestUrl")?.asString ?: sd.getAsJsonArray("formats")?.mapNotNull { el ->
                    el.asJsonObject.get("url")?.asString?.takeIf { it.isNotBlank() }
                }?.lastOrNull()
            }
        }.getOrNull()
        return if (iosVideo.isNullOrBlank()) null else iosVideo to iosUserAgent
    }

    private fun extractAudioStream(videoId: String): Pair<String, String>? {
        val np = runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            // Prioriza M4A/MP4 AAC (timestamps PTS precisos para seek e decodificação PCM 16-bit universal)
            val m4a = info.audioStreams
                .filter { !it.content.isNullOrBlank() && it.format?.mimeType?.contains("mp4", ignoreCase = true) == true }
                .maxByOrNull { it.averageBitrate }
                ?.content
            if (!m4a.isNullOrBlank()) return@runCatching m4a to desktopUserAgent
            val audio = info.audioStreams
                .filter { !it.content.isNullOrBlank() }
                .maxByOrNull { it.averageBitrate }
                ?.content
            if (!audio.isNullOrBlank()) return@runCatching audio to desktopUserAgent
            val hls = info.hlsUrl
            if (!hls.isNullOrBlank()) return@runCatching hls to desktopUserAgent
            null
        }.getOrNull()
        if (np != null) return np

        val vrUrl = runCatching {
            val payload =
                """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.60.19","androidSdkVersion":32,"hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", vrUserAgent)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                if (root.getAsJsonObject("playabilityStatus")?.get("status")?.asString != "OK") return@runCatching null
                val sd = root.getAsJsonObject("streamingData") ?: return@runCatching null
                val formats = sd.getAsJsonArray("adaptiveFormats")
                val m4a = formats?.mapNotNull { el ->
                    val o = el.asJsonObject
                    val mime = o.get("mimeType")?.asString.orEmpty()
                    val u = o.get("url")?.asString.orEmpty()
                    if (mime.startsWith("audio/mp4") && u.isNotBlank()) u else null
                }?.lastOrNull()
                if (!m4a.isNullOrBlank()) return@runCatching m4a
                val audio = formats?.mapNotNull { el ->
                    val o = el.asJsonObject
                    val mime = o.get("mimeType")?.asString.orEmpty()
                    val u = o.get("url")?.asString.orEmpty()
                    if (mime.startsWith("audio/") && u.isNotBlank()) u else null
                }?.lastOrNull()
                audio ?: sd.get("hlsManifestUrl")?.asString
            }
        }.getOrNull()

        if (!vrUrl.isNullOrBlank()) return vrUrl to vrUserAgent

        val iosUrl = runCatching {
            val payload =
                """{"context":{"client":{"clientName":"IOS","clientVersion":"19.45.4","deviceMake":"Apple","deviceModel":"iPhone16,2","hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", iosUserAgent)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                if (root.getAsJsonObject("playabilityStatus")?.get("status")?.asString != "OK") return@runCatching null
                val sd = root.getAsJsonObject("streamingData") ?: return@runCatching null
                val audio = sd.getAsJsonArray("adaptiveFormats")?.mapNotNull { el ->
                    val o = el.asJsonObject
                    val mime = o.get("mimeType")?.asString.orEmpty()
                    val u = o.get("url")?.asString.orEmpty()
                    if (mime.startsWith("audio/") && u.isNotBlank()) u else null
                }?.lastOrNull()
                audio ?: sd.get("hlsManifestUrl")?.asString
            }
        }.getOrNull()

        return if (iosUrl.isNullOrBlank()) null else iosUrl to iosUserAgent
    }

    private fun fetchYouTubeSearch(query: String): JSONArray {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://www.youtube.com/results?hl=pt&gl=BR&search_query=$encoded"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", desktopUserAgent)
            .header("Accept-Language", "pt-BR,pt;q=0.9")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Serviço de busca indisponível (${resp.code}).")
            val html = resp.body?.string().orEmpty()
            val regex = Regex("var ytInitialData\\s*=\\s*(\\{.*?\\});\\s*</script>", RegexOption.DOT_MATCHES_ALL)
            val match = regex.find(html) ?: return JSONArray()
            val data = JsonParser.parseString(match.groupValues[1]).asJsonObject
            val seen = LinkedHashMap<String, JSONObject>()
            walkYtNodes(data.get("contents"), seen)
            val out = JSONArray()
            seen.values.forEach { out.put(it) }
            return out
        }
    }

    private fun walkYtNodes(node: JsonElement?, out: LinkedHashMap<String, JSONObject>) {
        if (node == null || out.size >= 16) return
        if (node.isJsonArray) {
            for (child in node.asJsonArray) {
                if (out.size >= 16) break
                walkYtNodes(child, out)
            }
            return
        }
        if (!node.isJsonObject) return
        val obj = node.asJsonObject
        if (obj.has("lockupViewModel")) {
            runCatching {
                val v = obj.getAsJsonObject("lockupViewModel")
                val id = v.get("contentId")?.asString.orEmpty()
                val meta = v.getAsJsonObject("metadata")?.getAsJsonObject("lockupMetadataViewModel")
                val title = meta?.getAsJsonObject("title")?.get("content")?.asString.orEmpty()
                if (id.matches(Regex("^[a-zA-Z0-9_-]{11}$")) && title.isNotBlank()) {
                    val artist = meta?.getAsJsonObject("metadata")
                        ?.getAsJsonArray("metadataRows")?.firstOrNull()?.asJsonObject
                        ?.getAsJsonArray("metadataParts")?.firstOrNull()?.asJsonObject
                        ?.getAsJsonObject("text")?.get("content")?.asString.orEmpty()
                    out[id] = JSONObject().apply {
                        put("id", id)
                        put("title", title)
                        put("artist", artist)
                        put("image", "https://i.ytimg.com/vi/$id/mqdefault.jpg")
                    }
                }
            }
            return
        }
        if (obj.has("videoRenderer")) {
            runCatching {
                val v = obj.getAsJsonObject("videoRenderer")
                val id = v.get("videoId")?.asString.orEmpty()
                if (id.matches(Regex("^[a-zA-Z0-9_-]{11}$"))) {
                    val title = v.getAsJsonObject("title")?.getAsJsonArray("runs")?.firstOrNull()?.asJsonObject?.get("text")?.asString ?: "Karaokê"
                    val artist = v.getAsJsonObject("longBylineText")?.getAsJsonArray("runs")?.firstOrNull()?.asJsonObject?.get("text")?.asString.orEmpty()
                    val dur = v.getAsJsonObject("lengthText")?.get("simpleText")?.asString.orEmpty()
                    out[id] = JSONObject().apply {
                        put("id", id)
                        put("title", title)
                        put("artist", artist)
                        put("duration", dur)
                        put("image", "https://i.ytimg.com/vi/$id/mqdefault.jpg")
                    }
                }
            }
            return
        }
        for ((_, value) in obj.entrySet()) {
            if (out.size >= 16) break
            walkYtNodes(value, out)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        runCatching {
            webView.evaluateJavascript("if(window.__zyvKaraokeBack){window.__zyvKaraokeBack();}else{ZyveronKaraokeBridge.closeScreen();}", null)
        }.onFailure {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onPause() {
        if (isFinishing) {
            runCatching { webView.onPause() }
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        runCatching {
            webView.onResume()
            webView.resumeTimers()
        }
        requestKaraokeAudioFocus()
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(exoTicker)
        abandonKaraokeAudioFocus()
        runCatching {
            nativeVideoView.player = null
            karaokeExo?.release()
            karaokeExo = null
        }
        runCatching {
            webView.stopLoading()
            webView.removeJavascriptInterface("ZyveronKaraokeBridge")
            webView.loadUrl("about:blank")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }
}
