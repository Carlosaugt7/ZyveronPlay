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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.google.gson.JsonElement
import com.google.gson.JsonParser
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

    private lateinit var webView: WebView
    private var karaokeExo: ExoPlayer? = null
    private var activeReqId: Int = 0
    private var isMuted: Boolean = false
    private var audioFocusRequest: AudioFocusRequest? = null

    @OptIn(UnstableApi::class)
    private val onsetProcessor = KaraokeOnsetAudioProcessor { onsetSec ->
        emitNativeAudioEvent("onset", onsetSec, 0.0)
    }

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

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val vrUserAgent =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private val desktopUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private data class LrcCandidate(
        val syncedLyrics: String,
        val plainLyrics: String,
        val durationSec: Int,
        val firstLineSec: Double,
        val isLive: Boolean,
        val matchQuality: Int
    )

    /**
     * Detector PCM transparente: analisa os primeiros 22 segundos de áudio sem alterar nenhum sample
     * para medir exatamente quantos segundos de vinheta silenciosa existem antes do 1º acorde musical.
     */
    @UnstableApi
    private class KaraokeOnsetAudioProcessor(
        private val onAudioStartDetected: (Double) -> Unit
    ) : BaseAudioProcessor() {

        @Volatile private var trackingEnabled = false
        @Volatile private var reported = false
        private var totalFramesRead = 0L
        private var activeConsecutiveFrames = 0L
        private var candidateOnsetFrame = -1L

        fun resetForNewTrack(enableDetection: Boolean) {
            trackingEnabled = enableDetection
            reported = false
            totalFramesRead = 0L
            activeConsecutiveFrames = 0L
            candidateOnsetFrame = -1L
        }

        override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
            return if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount in 1..2) {
                inputAudioFormat
            } else {
                AudioProcessor.AudioFormat.NOT_SET
            }
        }

        override fun queueInput(inputBuffer: ByteBuffer) {
            val remaining = inputBuffer.remaining()
            if (remaining == 0) return

            if (trackingEnabled && !reported && inputAudioFormat.sampleRate > 0) {
                val sr = inputAudioFormat.sampleRate
                val ch = inputAudioFormat.channelCount.coerceAtLeast(1)
                val bytesPerFrame = 2 * ch
                val maxInspectFrames = sr * 22L

                if (totalFramesRead < maxInspectFrames && remaining >= bytesPerFrame) {
                    val view = inputBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
                    val framesInBuf = remaining / bytesPerFrame
                    var sumAbs = 0L
                    var samplesCount = 0
                    val step = 4 // Subamostragem leve para custo de CPU próximo de zero
                    var f = 0
                    while (f < framesInBuf) {
                        val bytePos = view.position() + f * bytesPerFrame
                        val sample = view.getShort(bytePos).toInt()
                        sumAbs += abs(sample)
                        samplesCount++
                        f += step
                    }
                    val avgAmp = if (samplesCount > 0) (sumAbs / samplesCount) else 0L
                    // Limiar ~ -37 dBFS (ignora chiado de fundo da vinheta muda, detecta entrada real de instrumento)
                    if (avgAmp > 450L) {
                        if (candidateOnsetFrame < 0L) {
                            candidateOnsetFrame = totalFramesRead
                        }
                        activeConsecutiveFrames += framesInBuf
                        // Confirma início musical ao sustentar som por >= 150ms
                        if (activeConsecutiveFrames >= (sr * 15) / 100) {
                            reported = true
                            val onsetSec = candidateOnsetFrame.toDouble() / sr.toDouble()
                            onAudioStartDetected(onsetSec)
                        }
                    } else {
                        activeConsecutiveFrames = 0L
                        candidateOnsetFrame = -1L
                    }
                    totalFramesRead += framesInBuf
                } else if (totalFramesRead >= maxInspectFrames) {
                    reported = true
                }
            }

            replaceOutputBuffer(remaining).put(inputBuffer).flip()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#040B1A"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        setContentView(webView)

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
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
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
    private fun startNativePlayback(url: String, customUa: String, startSec: Int = 0) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            uiHandler.removeCallbacks(exoTicker)
            onsetProcessor.resetForNewTrack(enableDetection = (startSec == 0))
            val exo = karaokeExo ?: buildExoPlayerWithOnsetDetector().also { karaokeExo = it }

            val ua = customUa.ifBlank { desktopUserAgent }
            val httpFactory = DefaultHttpDataSource.Factory()
                .setUserAgent(ua)
                .setAllowCrossProtocolRedirects(true)
            val isHls = url.contains(".m3u8", ignoreCase = true) || url.contains("manifest", ignoreCase = true)
            val mediaSrc = if (isHls) {
                DefaultMediaSourceFactory(httpFactory).createMediaSource(MediaItem.fromUri(Uri.parse(url)))
            } else {
                ProgressiveMediaSource.Factory(httpFactory).createMediaSource(MediaItem.fromUri(Uri.parse(url)))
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
                            data class VideoEntry(val obj: JSONObject, val idx: Int, val durSec: Int, val baseScore: Int)
                            val videoEntries = mutableListOf<VideoEntry>()
                            for (i in 0 until rawVideos.length()) {
                                val v = rawVideos.optJSONObject(i) ?: continue
                                val dSec = v.optInt("durationSec", parseDurationSec(v.optString("duration", "")))
                                val bScore = v.optInt("karaokeScore", 50) - (i * 4)
                                videoEntries.add(VideoEntry(v, i, dSec, bScore))
                            }

                            var bestPairScore = Int.MIN_VALUE
                            var bestVideoIdx = 0

                            for (vEntry in videoEntries) {
                                for (lrc in syncedList) {
                                    var pairScore = vEntry.baseScore + lrc.matchQuality
                                    if (!requestedLive && lrc.isLive) {
                                        pairScore -= 35
                                    }
                                    val diff = if (vEntry.durSec > 30 && lrc.durationSec > 30) {
                                        abs(vEntry.durSec - lrc.durationSec)
                                    } else if (targetDurationSec > 30 && lrc.durationSec > 30) {
                                        abs(targetDurationSec - lrc.durationSec)
                                    } else {
                                        8
                                    }

                                    pairScore += when {
                                        diff <= 2 -> 95
                                        diff <= 5 -> 72
                                        diff <= 9 -> 45
                                        diff <= 14 -> 20
                                        diff <= 20 -> 0
                                        else -> -75
                                    }

                                    if (pairScore > bestPairScore) {
                                        bestPairScore = pairScore
                                        chosenLrc = lrc
                                        bestVideoIdx = vEntry.idx
                                        bestDurationDiff = diff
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

                        // Verifica se o vídeo vencedor possui legenda manual própria sincronizada pelo canal de karaokê
                        val topVideoId = orderedVideos.optJSONObject(0)?.optString("id", "").orEmpty()
                        var finalSynced = chosenLrc?.syncedLyrics.orEmpty()
                        var finalLrcDuration = chosenLrc?.durationSec ?: 0
                        var syncTrusted = bestDurationDiff <= 18

                        if (topVideoId.isNotBlank() && (finalSynced.isBlank() || bestDurationDiff > 16)) {
                            val captionLrc = extractManualYoutubeSubtitlesAsLrc(topVideoId)
                            if (captionLrc.isNotBlank()) {
                                finalSynced = captionLrc
                                finalLrcDuration = orderedVideos.optJSONObject(0)?.optInt("durationSec", 0) ?: 0
                                syncTrusted = true
                            }
                        }

                        payload.put("ok", true)
                        payload.put("syncedLyrics", finalSynced)
                        payload.put("plainLyrics", chosenLrc?.plainLyrics?.ifBlank { bestPlain } ?: bestPlain)
                        payload.put("lrcDurationSec", finalLrcDuration)
                        payload.put("firstLineSec", chosenLrc?.firstLineSec ?: 0.0)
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
            activeReqId = reqId
            val safeStart = startSec.coerceAtLeast(0)
            lifecycleScope.launch(Dispatchers.IO) {
                var streamPair: Pair<String, String>? = null
                runCatching {
                    if (videoId.isNotBlank()) {
                        streamPair = extractAudioStream(videoId)
                    }
                    if (streamPair == null && fallbackQuery.isNotBlank()) {
                        val rawList = fetchYouTubeSearch("$fallbackQuery karaoke instrumental")
                        val list = filterAndRankKaraokeVideos(rawList, fallbackQuery, "", 0)
                        val max = minOf(list.length(), 3)
                        for (i in 0 until max) {
                            if (activeReqId != reqId) return@launch
                            val vid = list.optJSONObject(i)?.optString("id", "").orEmpty()
                            if (vid.isNotBlank()) {
                                val cand = extractAudioStream(vid)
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
                    emitNativeAudioEvent("ready", safeStart.toDouble(), 0.0)
                    startNativePlayback(resolved.first, resolved.second, safeStart)
                } else {
                    emitNativeAudioEvent("error", 0.0, 0.0, "Alternando para reprodutor web.")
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
                        val effectiveDur = if (apiDur > 30) apiDur else if (bounds.second > 30.0) (bounds.second.toInt() + 10) else 0

                        collected.add(
                            LrcCandidate(
                                syncedLyrics = validSynced,
                                plainLyrics = plain,
                                durationSec = effectiveDur,
                                firstLineSec = bounds.first,
                                isLive = isLive,
                                matchQuality = quality
                            )
                        )
                    }
                }
            }
            if (collected.count { it.syncedLyrics.isNotBlank() } >= 6) break
        }

        return collected
    }

    /**
     * Se o próprio vídeo de Karaokê no YouTube possuir legenda manual sincronizada pelo canal,
     * converte VTT/SRT para .LRC (100% sincronizado com o próprio vídeo!).
     */
    private fun extractManualYoutubeSubtitlesAsLrc(videoId: String): String {
        return runCatching {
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
                val rawSub = resp.body?.string().orEmpty()
                convertVttOrXmlToLrc(rawSub)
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

    private fun extractAudioStream(videoId: String): Pair<String, String>? {
        val np = runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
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
                val audio = sd.getAsJsonArray("adaptiveFormats")?.mapNotNull { el ->
                    val o = el.asJsonObject
                    val mime = o.get("mimeType")?.asString.orEmpty()
                    val u = o.get("url")?.asString.orEmpty()
                    if (mime.startsWith("audio/") && u.isNotBlank()) u else null
                }?.lastOrNull()
                audio ?: sd.get("hlsManifestUrl")?.asString
            }
        }.getOrNull()

        return if (vrUrl.isNullOrBlank()) null else vrUrl to vrUserAgent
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
