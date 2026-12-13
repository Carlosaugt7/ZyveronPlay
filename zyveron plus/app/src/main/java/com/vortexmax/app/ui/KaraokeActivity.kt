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
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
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
import java.util.concurrent.TimeUnit

class KaraokeActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var karaokeExo: ExoPlayer? = null
    private var activeReqId: Int = 0
    private var isMuted: Boolean = false
    private var audioFocusRequest: AudioFocusRequest? = null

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
                uiHandler.postDelayed(this, 250L)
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
    private fun startNativePlayback(url: String, customUa: String, startSec: Int = 0) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            uiHandler.removeCallbacks(exoTicker)
            val exo = karaokeExo ?: ExoPlayer.Builder(this).build().also { created ->
                karaokeExo = created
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
                        emitNativeAudioEvent("error", 0.0, 0.0, "Não foi possível carregar este playback.")
                    }
                })
            }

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
                        val lyricsDeferred = async { fetchSyncedLyrics(title, artist) }
                        val videosDeferred = async {
                            val fetched = fetchKaraokeYoutubeCandidates(title, artist, targetDurationSec)
                            if (directVideoId.isNotBlank()) {
                                val arr = JSONArray()
                                arr.put(JSONObject().apply {
                                    put("id", directVideoId)
                                    put("title", "$title - $artist (Karaokê)")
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

                        val lyricsResult = lyricsDeferred.await()
                        val videosResult = videosDeferred.await()

                        payload.put("ok", true)
                        payload.put("syncedLyrics", lyricsResult.first)
                        payload.put("plainLyrics", lyricsResult.second)
                        payload.put("videos", videosResult)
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
                        val list = fetchYouTubeSearch("$fallbackQuery karaoke instrumental")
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
                    emitNativeAudioEvent("error", 0.0, 0.0, "Playback indisponível para esta faixa.")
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

        // 1) Busca faixas limpas com capa, título e artista via iTunes Catalog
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
                        val dedupKey = "${title.lowercase()}|${artist.lowercase()}"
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
        val negativeTokens = listOf("clipe oficial", "official video", "official music video", "ao vivo", "dvd ", "cover", "acústico", "acustico", "show completo", "pot-pourri", "medley", "react")
        val list = mutableListOf<Scored>()

        for (i in 0 until raw.length()) {
            val item = raw.optJSONObject(i) ?: continue
            val tLow = item.optString("title", "").lowercase()
            val cLow = item.optString("artist", "").lowercase()
            val combined = "$tLow $cLow"

            val hasPositive = positiveTokens.any { combined.contains(it) }
            // Descarta músicas normais cantadas que não têm indicação de karaokê/playback/instrumental
            if (!hasPositive) continue
            if (negativeTokens.any { tLow.contains(it) } && !tLow.contains("karaok") && !tLow.contains("playback")) continue

            var score = 0
            if (tLow.contains("karaoke") || tLow.contains("karaokê")) score += 50
            if (tLow.contains("playback") || tLow.contains("instrumental")) score += 35
            if (tLow.contains("sem voz") || tLow.contains("backing track")) score += 30
            if (cLow.contains("karaoke") || cLow.contains("karaokê") || cLow.contains("playback")) score += 20
            if (tLow.contains("com voz") || tLow.contains("guia vocal") || tLow.contains("c/ voz")) score -= 45

            val candDur = parseDurationSec(item.optString("duration", ""))
            if (targetDurationSec > 30 && candDur > 30) {
                val diff = kotlin.math.abs(candDur - targetDurationSec)
                score += when {
                    diff <= 4 -> 30
                    diff <= 10 -> 15
                    diff <= 20 -> 5
                    else -> -25
                }
            }
            list.add(Scored(item, score))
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
            if (merged.length() >= 4) break
        }
        return merged
    }

    /**
     * Busca letra cronometrada (.lrc) na base aberta LRCLIB (0 chaves, 0 anúncios).
     * Retorna Pair(syncedLyrics, plainLyrics).
     */
    private fun fetchSyncedLyrics(title: String, artist: String): Pair<String, String> {
        val cleanTitle = title
            .replace(Regex("\\(.*?\\)"), "")
            .replace(Regex("\\[.*?\\]"), "")
            .substringBefore(" - ")
            .trim()
            .ifBlank { title.trim() }
        val cleanArtist = artist
            .takeIf { !it.equals("Karaokê", ignoreCase = true) }
            ?.substringBefore(",")
            ?.substringBefore("&")
            ?.trim()
            .orEmpty()

        // 1) Busca ranqueada por track_name + artist_name
        runCatching {
            val qUrl = buildString {
                append("https://lrclib.net/api/search?track_name=")
                append(URLEncoder.encode(cleanTitle, "UTF-8"))
                if (cleanArtist.isNotBlank()) {
                    append("&artist_name=")
                    append(URLEncoder.encode(cleanArtist, "UTF-8"))
                }
            }
            val req = Request.Builder()
                .url(qUrl)
                .header("User-Agent", "ZyveronPlusKaraoke/3.0 (https://flix.loja-am.top)")
                .header("Accept", "application/json")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    var bestPlain = ""
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val synced = obj.optString("syncedLyrics", "").trim()
                        val plain = obj.optString("plainLyrics", "").trim()
                        if (synced.contains("[0")) {
                            return synced to plain
                        }
                        if (bestPlain.isBlank() && plain.isNotBlank()) {
                            bestPlain = plain
                        }
                    }
                    if (bestPlain.isNotBlank()) {
                        return "" to bestPlain
                    }
                }
            }
        }

        // 2) Fallback de busca geral q=
        runCatching {
            val q = URLEncoder.encode("$cleanTitle $cleanArtist".trim(), "UTF-8")
            val req = Request.Builder()
                .url("https://lrclib.net/api/search?q=$q")
                .header("User-Agent", "ZyveronPlusKaraoke/3.0 (https://flix.loja-am.top)")
                .header("Accept", "application/json")
                .build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    var bestPlain = ""
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val synced = obj.optString("syncedLyrics", "").trim()
                        val plain = obj.optString("plainLyrics", "").trim()
                        if (synced.contains("[0")) {
                            return synced to plain
                        }
                        if (bestPlain.isBlank() && plain.isNotBlank()) {
                            bestPlain = plain
                        }
                    }
                    if (bestPlain.isNotBlank()) {
                        return "" to bestPlain
                    }
                }
            }
        }

        return "" to ""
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

        return if (!vrUrl.isNullOrBlank()) vrUrl to vrUserAgent else null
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
