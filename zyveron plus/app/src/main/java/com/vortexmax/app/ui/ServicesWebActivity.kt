package com.vortexmax.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.YtFavVideo
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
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
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.text.Normalizer
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class ServicesWebActivity : AppCompatActivity() {

    private data class ResolvedMusicStream(
        val url: String,
        val userAgent: String,
        val isHls: Boolean = false,
        val source: String = "full"
    )

    companion object {
        @Volatile
        private var cachedSoundCloudClientId: String = ""
    }

    private lateinit var webView: WebView
    private var serviceMode: String = "youtube"
    private var musicExo: ExoPlayer? = null
    private var activeMusicReqId: Int = 0
    private var currentPreviewFallback: String = ""
    private var triedPreviewFallback: Boolean = false
    private val alternateFullStreams = ArrayDeque<ResolvedMusicStream>()
    private var isMusicMuted: Boolean = false
    private var audioFocusRequest: AudioFocusRequest? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val progressTicker = object : Runnable {
        override fun run() {
            val exo = musicExo
            if (exo != null && !isFinishing && !isDestroyed) {
                val posSec = (exo.currentPosition / 1000L).toInt().coerceAtLeast(0)
                val durSec = (exo.duration / 1000L).toInt().coerceAtLeast(0)
                if (durSec > 0) {
                    emitMusicEvent("time", posSec, durSec)
                }
                uiHandler.postDelayed(this, 500L)
            }
        }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val vrUserAgent =
        "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
    private val iosUserAgent =
        "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1_0 like Mac OS X;)"
    private val webUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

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
        "youtube.com/pagead"
    )

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        serviceMode = if (intent.getStringExtra("service") == "music") "music" else "youtube"

        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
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
            val rawUa = runCatching { WebSettings.getDefaultUserAgent(this@ServicesWebActivity) }.getOrNull().orEmpty()
            userAgentString = if (rawUa.isNotBlank()) {
                rawUa.replace("; wv)", ")").replace("Version/4.0 ", "")
            } else {
                "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            }
        }

        if (serviceMode == "music") {
            requestMusicAudioFocus()
        }

        webView.addJavascriptInterface(ServicesBridge(), "ZyveronFlixBridge")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                runCatching {
                    (webView.parent as? ViewGroup)?.removeView(webView)
                    webView.destroy()
                }
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(
                        this@ServicesWebActivity,
                        "Reprodução reiniciada por limite de memória do dispositivo.",
                        Toast.LENGTH_SHORT
                    ).show()
                    finish()
                }
                return true
            }
        }

        val rawHtml = assets.open("zyveron_services.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val injectedHtml = rawHtml.replace(
            "<script>",
            "<script>window.__ZYV_SERVICE = \"$serviceMode\";</script><script>"
        )
        webView.loadDataWithBaseURL(
            "https://flix.loja-am.top",
            injectedHtml,
            "text/html",
            "utf-8",
            null
        )
    }

    private fun emitMusicEvent(event: String, posSec: Int = 0, durSec: Int = 0, info: String = "") {
        val safeInfo = JSONObject.quote(info)
        val js = "if(window.__zyvNativeAudio){window.__zyvNativeAudio('$event',$posSec,$durSec,$safeInfo);}"
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                runCatching { webView.evaluateJavascript(js, null) }
            }
        }
    }

    private fun requestMusicAudioFocus() {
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
                    .setOnAudioFocusChangeListener { /* Mantém música ativa sem auto-pausa espúria na TV */ }
                    .build()
                audioFocusRequest = req
                am.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        }
    }

    private fun abandonMusicAudioFocus() {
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

    @OptIn(UnstableApi::class)
    private fun startNativeMusicStream(
        url: String,
        customUa: String,
        startSec: Int = 0,
        forceHls: Boolean = false
    ) {
        runOnUiThread {
            if (isFinishing || isDestroyed) return@runOnUiThread
            uiHandler.removeCallbacks(progressTicker)
            val exo = musicExo ?: ExoPlayer.Builder(this).build().also { created ->
                musicExo = created
                created.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        emitMusicEvent(if (isPlaying) "playing" else "paused")
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) {
                            emitMusicEvent("ended")
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val nextFull = alternateFullStreams.removeFirstOrNull()
                        if (nextFull != null) {
                            startNativeMusicStream(nextFull.url, nextFull.userAgent, 0, nextFull.isHls)
                        } else if (!triedPreviewFallback && currentPreviewFallback.isNotBlank()) {
                            triedPreviewFallback = true
                            emitMusicEvent("fallback")
                            startNativeMusicStream(currentPreviewFallback, webUserAgent, 0, false)
                        } else {
                            emitMusicEvent("error", 0, 0, "Não foi possível reproduzir esta música.")
                        }
                    }
                })
            }

            val ua = customUa.ifBlank { webUserAgent }
            val httpFactory = DefaultHttpDataSource.Factory()
                .setUserAgent(ua)
                .setAllowCrossProtocolRedirects(true)
            val isHls = forceHls ||
                url.contains(".m3u8", ignoreCase = true) ||
                url.contains("manifest", ignoreCase = true)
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
            exo.volume = if (isMusicMuted) 0f else 1f
            exo.setMediaSource(mediaSrc)
            exo.prepare()
            if (startSec > 0) {
                exo.seekTo(startSec.toLong() * 1000L)
            }
            exo.play()
            uiHandler.post(progressTicker)
        }
    }

    inner class ServicesBridge {
        @JavascriptInterface
        fun discover(reqId: Int, service: String, query: String) {
            lifecycleScope.launch(Dispatchers.IO) {
                val payload = JSONObject()
                try {
                    val items = if (service == "music") {
                        fetchMusic(query)
                    } else {
                        fetchYouTube(query)
                    }
                    payload.put("ok", true)
                    payload.put("data", items)
                } catch (e: Exception) {
                    payload.put("ok", false)
                    payload.put("error", e.message ?: "Serviço indisponível.")
                }
                val jsCall = "window.__zyvResolve($reqId, $payload);"
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        runCatching { webView.evaluateJavascript(jsCall, null) }
                    }
                }
            }
        }

        @JavascriptInterface
        fun openYouTubeVideo(videoId: String, title: String) {
            openYouTubeVideoFull(videoId, title, "YouTube", "", "")
        }

        @JavascriptInterface
        fun openYouTubeVideoFull(videoId: String, title: String, channel: String, duration: String, thumbUrl: String) {
            val vid = videoId.trim()
            if (vid.isBlank()) return
            val safeThumb = thumbUrl.trim().ifBlank { "https://i.ytimg.com/vi/$vid/hqdefault.jpg" }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                startActivity(
                    Intent(this@ServicesWebActivity, YouTubeWebPlayerActivity::class.java)
                        .putExtra("video_id", vid)
                        .putExtra("title", title.ifBlank { "YouTube" })
                        .putExtra("channel", channel.ifBlank { "YouTube" })
                        .putExtra("duration_text", duration)
                        .putExtra("thumb_url", safeThumb)
                        .putExtra("watch_url", "https://www.youtube.com/watch?v=$vid")
                )
            }
        }

        @JavascriptInterface
        fun getYoutubeListsJson(): String {
            val root = JSONObject()
            fun mapList(list: List<YtFavVideo>): JSONArray {
                val arr = JSONArray()
                for (v in list) {
                    if (v.videoId.isBlank()) continue
                    arr.put(JSONObject().apply {
                        put("id", v.videoId)
                        put("type", "youtube")
                        put("title", v.title.ifBlank { "YouTube" })
                        put("artist", v.channel)
                        put("duration", v.durationText)
                        put("image", v.thumbUrl.ifBlank { "https://i.ytimg.com/vi/${v.videoId}/mqdefault.jpg" })
                    })
                }
                return arr
            }
            root.put("favorites", mapList(FavoritesManager.getYoutubeFavorites(this@ServicesWebActivity)))
            root.put("later", mapList(FavoritesManager.getYoutubeWatchLater(this@ServicesWebActivity)))
            return root.toString()
        }

        @JavascriptInterface
        fun syncYoutubeList(bucket: String, itemsJson: String) {
            runCatching {
                val arr = JSONArray(itemsJson)
                val parsed = mutableListOf<YtFavVideo>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "").trim()
                    if (id.isBlank()) continue
                    parsed.add(
                        YtFavVideo(
                            videoId = id,
                            title = o.optString("title", "YouTube"),
                            channel = o.optString("artist", "YouTube"),
                            thumbUrl = o.optString("image", "https://i.ytimg.com/vi/$id/mqdefault.jpg"),
                            durationText = o.optString("duration", ""),
                            watchUrl = "https://www.youtube.com/watch?v=$id"
                        )
                    )
                }
                if (bucket == "favorites") {
                    FavoritesManager.setYoutubeFavorites(this@ServicesWebActivity, parsed)
                } else if (bucket == "later") {
                    FavoritesManager.setYoutubeWatchLater(this@ServicesWebActivity, parsed)
                }
            }
        }

        @JavascriptInterface
        fun playMusicTrack(reqId: Int, query: String, previewUrl: String) {
            playMusicTrackFull(reqId, query, "", 0, previewUrl, 0, "")
        }

        @JavascriptInterface
        fun playMusicTrackFrom(reqId: Int, query: String, previewUrl: String, startSec: Int, preferredVideoId: String) {
            playMusicTrackFull(reqId, query, "", 0, previewUrl, startSec, preferredVideoId)
        }

        @JavascriptInterface
        fun playMusicTrackFull(
            reqId: Int,
            title: String,
            artist: String,
            durationSec: Int,
            previewUrl: String,
            startSec: Int,
            preferredVideoId: String
        ) {
            activeMusicReqId = reqId
            currentPreviewFallback = previewUrl.trim()
            triedPreviewFallback = false
            val safeStart = startSec.coerceAtLeast(0)
            val prefVid = preferredVideoId.trim()
            val cleanTitle = title.trim()
            val cleanArtist = artist.trim()
            val combinedQuery = listOf(cleanArtist, cleanTitle)
                .filter { it.isNotBlank() }
                .joinToString(" ")
                .ifBlank { cleanTitle }

            lifecycleScope.launch(Dispatchers.IO) {
                val streams = resolveFullMusicStreams(
                    title = cleanTitle,
                    artist = cleanArtist,
                    durationSec = durationSec,
                    fallbackQuery = combinedQuery,
                    prefVid = prefVid,
                    reqId = reqId
                )
                if (activeMusicReqId != reqId) return@launch

                if (streams.isNotEmpty()) {
                    val primary = streams.first()
                    val backups = streams.drop(1)
                    runOnUiThread {
                        alternateFullStreams.clear()
                        alternateFullStreams.addAll(backups)
                    }
                    emitMusicEvent("full", safeStart, 0, cleanTitle.ifBlank { combinedQuery })
                    startNativeMusicStream(primary.url, primary.userAgent, safeStart, primary.isHls)
                } else if (currentPreviewFallback.isNotBlank()) {
                    runOnUiThread { alternateFullStreams.clear() }
                    triedPreviewFallback = true
                    emitMusicEvent("fallback")
                    startNativeMusicStream(currentPreviewFallback, webUserAgent, 0, false)
                } else {
                    emitMusicEvent("error", 0, 0, "Áudio indisponível.")
                }
            }
        }

        @JavascriptInterface
        fun playPreviewOnly(previewUrl: String) {
            val url = previewUrl.trim()
            if (url.isBlank()) return
            runOnUiThread { alternateFullStreams.clear() }
            currentPreviewFallback = url
            triedPreviewFallback = true
            startNativeMusicStream(url, webUserAgent, 0, false)
        }

        @JavascriptInterface
        fun toggleMusicPlay() {
            runOnUiThread {
                val exo = musicExo ?: return@runOnUiThread
                if (exo.isPlaying) exo.pause() else exo.play()
            }
        }

        @JavascriptInterface
        fun seekMusic(sec: Int) {
            runOnUiThread {
                val exo = musicExo ?: return@runOnUiThread
                exo.seekTo((sec.coerceAtLeast(0) * 1000L))
            }
        }

        @JavascriptInterface
        fun setMusicMuted(muted: Boolean) {
            isMusicMuted = muted
            runOnUiThread {
                musicExo?.volume = if (muted) 0f else 1f
            }
        }

        @JavascriptInterface
        fun stopMusic() {
            activeMusicReqId++
            runOnUiThread {
                uiHandler.removeCallbacks(progressTicker)
                musicExo?.stop()
            }
        }

        @JavascriptInterface
        fun closeScreen() {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) finish()
            }
        }
    }

    private fun normalizeCompareText(raw: String): String {
        val noAccents = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noAccents
            .replace("&", " ")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun parseDurationTextSec(durText: String): Int {
        val parts = durText.trim().split(":").mapNotNull { it.toIntOrNull() }
        return when (parts.size) {
            2 -> parts[0] * 60 + parts[1]
            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
            else -> 0
        }
    }

    private suspend fun resolveFullMusicStreams(
        title: String,
        artist: String,
        durationSec: Int,
        fallbackQuery: String,
        prefVid: String,
        reqId: Int
    ): List<ResolvedMusicStream> = coroutineScope {
        val out = mutableListOf<ResolvedMusicStream>()

        if (prefVid.isNotBlank()) {
            extractYouTubeBestAudio(prefVid)?.let { out.add(it) }
        }

        val scDeferred = async {
            if (title.isNotBlank()) resolveViaSoundCloud(title, artist, durationSec) else null
        }
        val audiusDeferred = async {
            if (title.isNotBlank()) resolveViaAudius(title, artist, durationSec) else null
        }
        val ytDeferred = async {
            resolveViaYouTubeSearch(title, artist, durationSec, fallbackQuery, reqId)
        }

        val audiusStream = runCatching { audiusDeferred.await() }.getOrNull()
        val scStream = runCatching { scDeferred.await() }.getOrNull()
        val ytStreams = runCatching { ytDeferred.await() }.getOrDefault(emptyList())

        // Fontes de áudio completo direto sem bloqueio de bot vêm com alta prioridade + backups automáticos no ExoPlayer
        if (scStream != null) out.add(scStream)
        if (audiusStream != null) out.add(audiusStream)
        out.addAll(ytStreams)

        out.distinctBy { it.url }
    }

    private fun resolveViaAudius(title: String, artist: String, targetDurSec: Int): ResolvedMusicStream? {
        return runCatching {
            val cleanTitle = title.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), "").trim().ifBlank { title.trim() }
            val query = listOf(artist.trim(), cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
            if (query.isBlank()) return@runCatching null

            val url = "https://discoveryprovider.audius.co/v1/tracks/search?limit=8&query=${URLEncoder.encode(query, "UTF-8")}"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", webUserAgent)
                .header("Accept", "application/json")
                .build()

            val titleWords = normalizeCompareText(cleanTitle).split(" ").filter { it.length >= 3 }
            val artistWords = normalizeCompareText(artist).split(" ").filter { it.length >= 3 }

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val data = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data") ?: return@runCatching null
                var bestUrl: String? = null
                var bestScore = -1

                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    if (!item.optBoolean("is_streamable", true)) continue
                    val streamUrl = item.optJSONObject("stream")?.optString("url", "").orEmpty().trim()
                    if (!streamUrl.startsWith("http")) continue
                    val dur = item.optInt("duration", 0)
                    if (dur in 1..44) continue
                    if (targetDurSec > 45 && dur > 0 && abs(dur - targetDurSec) > 40) continue

                    val hay = normalizeCompareText(
                        "${item.optString("title", "")} ${item.optJSONObject("user")?.optString("name", "").orEmpty()}"
                    )
                    var score = 0
                    for (w in titleWords) if (hay.contains(w)) score += 3
                    for (w in artistWords) if (hay.contains(w)) score += 2
                    if (titleWords.isNotEmpty() && score < 3) continue
                    if (artistWords.isNotEmpty() && artistWords.none { hay.contains(it) }) continue

                    if (score > bestScore) {
                        bestScore = score
                        bestUrl = streamUrl
                    }
                }

                bestUrl?.let { ResolvedMusicStream(it, webUserAgent, isHls = false, source = "audius") }
            }
        }.getOrNull()
    }

    private fun getSoundCloudClientId(forceRefresh: Boolean = false): String {
        if (!forceRefresh && cachedSoundCloudClientId.length == 32) {
            return cachedSoundCloudClientId
        }
        return runCatching {
            val homeReq = Request.Builder()
                .url("https://soundcloud.com")
                .header("User-Agent", webUserAgent)
                .build()
            val html = http.newCall(homeReq).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string().orEmpty()
            }
            if (html.isBlank()) return@runCatching ""
            val scripts = Regex("https://a-v2\\.sndcdn\\.com/assets/[^\"]+\\.js")
                .findAll(html)
                .map { it.value }
                .toList()
                .takeLast(5)
                .asReversed()

            val cidRegex = Regex("client_id:\"([a-zA-Z0-9]{32})\"")
            for (scriptUrl in scripts) {
                val jsReq = Request.Builder().url(scriptUrl).header("User-Agent", webUserAgent).build()
                val js = http.newCall(jsReq).execute().use { r ->
                    if (!r.isSuccessful) "" else r.body?.string().orEmpty()
                }
                val match = cidRegex.find(js)
                if (match != null) {
                    val cid = match.groupValues[1]
                    cachedSoundCloudClientId = cid
                    return@runCatching cid
                }
            }
            ""
        }.getOrDefault("")
    }

    private fun resolveViaSoundCloud(title: String, artist: String, targetDurSec: Int): ResolvedMusicStream? {
        return runCatching {
            var cid = getSoundCloudClientId(false)
            if (cid.isBlank()) return@runCatching null

            val cleanTitle = title.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), "").trim().ifBlank { title.trim() }
            val query = listOf(artist.trim(), cleanTitle).filter { it.isNotBlank() }.joinToString(" ")
            if (query.isBlank()) return@runCatching null

            fun executeSearch(clientId: String): Pair<Int, String> {
                val searchUrl =
                    "https://api-v2.soundcloud.com/search/tracks?limit=10&q=${URLEncoder.encode(query, "UTF-8")}&client_id=$clientId"
                val req = Request.Builder()
                    .url(searchUrl)
                    .header("User-Agent", webUserAgent)
                    .header("Accept", "application/json")
                    .build()
                return http.newCall(req).execute().use { r -> r.code to r.body?.string().orEmpty() }
            }

            var (code, body) = executeSearch(cid)
            if (code == 401 || code == 403) {
                cid = getSoundCloudClientId(true)
                if (cid.isBlank()) return@runCatching null
                val retry = executeSearch(cid)
                code = retry.first
                body = retry.second
            }
            if (code !in 200..299 || body.isBlank()) return@runCatching null

            val collection = JSONObject(body).optJSONArray("collection") ?: return@runCatching null
            val titleWords = normalizeCompareText(cleanTitle).split(" ").filter { it.length >= 3 }
            val artistWords = normalizeCompareText(artist).split(" ").filter { it.length >= 3 }
            val origNorm = normalizeCompareText(title)
            val noiseWords = listOf("remix", "pancadao", "slowed", "sped up", "karaoke", "cover", "instrumental", "8d")

            var bestItem: JSONObject? = null
            var bestScore = -999

            for (i in 0 until collection.length()) {
                val item = collection.optJSONObject(i) ?: continue
                if (item.optString("policy", "") != "ALLOW") continue
                val durSec = (item.optLong("duration", 0L) / 1000L).toInt()
                if (durSec < 45) continue
                if (targetDurSec > 45 && abs(durSec - targetDurSec) > 48) continue
                val transcodings = item.optJSONObject("media")?.optJSONArray("transcodings") ?: continue
                if (transcodings.length() == 0) continue

                val hay = normalizeCompareText(
                    "${item.optString("title", "")} ${item.optJSONObject("user")?.optString("username", "").orEmpty()}"
                )
                var score = 0
                for (w in titleWords) if (hay.contains(w)) score += 4
                for (w in artistWords) if (hay.contains(w)) score += 3
                if (titleWords.isNotEmpty() && score < 4) continue
                if (artistWords.isNotEmpty() && artistWords.none { hay.contains(it) }) score -= 6
                for (nw in noiseWords) {
                    if (hay.contains(nw) && !origNorm.contains(nw)) score -= 6
                }
                if (targetDurSec > 45) {
                    score -= abs(durSec - targetDurSec) / 8
                }
                if (score > bestScore) {
                    bestScore = score
                    bestItem = item
                }
            }

            val winner = bestItem ?: return@runCatching null
            val transcodings = winner.optJSONObject("media")?.optJSONArray("transcodings") ?: return@runCatching null
            var chosenTr: JSONObject? = null
            for (i in 0 until transcodings.length()) {
                val tr = transcodings.optJSONObject(i) ?: continue
                val proto = tr.optJSONObject("format")?.optString("protocol", "").orEmpty()
                if (proto == "progressive") {
                    chosenTr = tr
                    break
                }
            }
            if (chosenTr == null) chosenTr = transcodings.optJSONObject(0)
            val trUrl = chosenTr?.optString("url", "").orEmpty()
            if (trUrl.isBlank()) return@runCatching null
            val sep = if (trUrl.contains("?")) "&" else "?"
            val streamReq = Request.Builder()
                .url("${trUrl}${sep}client_id=$cid")
                .header("User-Agent", webUserAgent)
                .header("Accept", "application/json")
                .build()
            val resolvedUrl = http.newCall(streamReq).execute().use { r ->
                if (!r.isSuccessful) "" else JSONObject(r.body?.string().orEmpty()).optString("url", "").trim()
            }
            if (!resolvedUrl.startsWith("http")) return@runCatching null
            val isHls = chosenTr?.optJSONObject("format")?.optString("protocol", "") == "hls"
            ResolvedMusicStream(resolvedUrl, webUserAgent, isHls = isHls, source = "soundcloud")
        }.getOrNull()
    }

    private fun resolveViaYouTubeSearch(
        title: String,
        artist: String,
        targetDurSec: Int,
        fallbackQuery: String,
        reqId: Int
    ): List<ResolvedMusicStream> {
        val out = mutableListOf<ResolvedMusicStream>()
        runCatching {
            val searchQ = if (title.isNotBlank() && artist.isNotBlank()) {
                "$artist $title official audio"
            } else {
                fallbackQuery
            }
            val results = fetchYouTube(searchQ)
            val candidates = mutableListOf<String>()
            for (idx in 0 until minOf(results.length(), 8)) {
                val item = results.optJSONObject(idx) ?: continue
                val vid = item.optString("id", "")
                if (vid.isBlank()) continue
                val durSec = parseDurationTextSec(item.optString("duration", ""))
                // Ignora Shorts ou prévias curtas de 15-40s
                if (durSec in 1..44) continue
                if (targetDurSec > 45 && durSec > 0 && abs(durSec - targetDurSec) > 90) continue
                candidates.add(vid)
                if (candidates.size >= 4) break
            }
            for (vid in candidates) {
                if (activeMusicReqId != reqId) break
                val stream = extractYouTubeBestAudio(vid)
                if (stream != null) {
                    out.add(stream)
                    if (out.size >= 2) break
                }
            }
        }
        return out
    }

    private fun extractYouTubeBestAudio(videoId: String): ResolvedMusicStream? {
        extractViaNewPipe(videoId, audioOnlyPreferred = true)?.let { (u, ua) ->
            if (u.isNotBlank()) return ResolvedMusicStream(u, ua, isHls = u.contains(".m3u8", true), source = "newpipe")
        }
        extractViaAndroidVr(videoId, audioOnlyPreferred = true)?.let { u ->
            if (u.isNotBlank()) return ResolvedMusicStream(u, vrUserAgent, isHls = u.contains(".m3u8", true), source = "yt_vr")
        }
        extractViaIosClient(videoId)?.let { u ->
            if (u.isNotBlank()) return ResolvedMusicStream(u, iosUserAgent, isHls = u.contains(".m3u8", true), source = "yt_ios")
        }
        return null
    }

    private fun extractViaIosClient(videoId: String): String? {
        val payload =
            """{"context":{"client":{"clientName":"IOS","clientVersion":"19.45.4","deviceMake":"Apple","deviceModel":"iPhone16,2","hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
        return runCatching {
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
                val adaptive = sd.getAsJsonArray("adaptiveFormats")
                val audioUrl = adaptive?.mapNotNull { el ->
                    val o = el.asJsonObject
                    val mime = o.get("mimeType")?.asString.orEmpty()
                    val u = o.get("url")?.asString.orEmpty()
                    if (mime.startsWith("audio/") && u.isNotBlank()) u else null
                }?.lastOrNull()
                if (!audioUrl.isNullOrBlank()) return@runCatching audioUrl
                sd.get("hlsManifestUrl")?.asString
            }
        }.getOrNull()
    }

    private fun extractViaNewPipe(videoId: String, audioOnlyPreferred: Boolean): Pair<String, String>? {
        return runCatching {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            if (audioOnlyPreferred) {
                val audio = info.audioStreams
                    .filter { !it.content.isNullOrBlank() }
                    .maxByOrNull { it.averageBitrate }
                    ?.content
                if (!audio.isNullOrBlank()) return@runCatching audio to webUserAgent
            }
            val muxed = info.videoStreams
                .filter { !it.isVideoOnly && !it.content.isNullOrBlank() }
                .maxByOrNull { it.resolution?.replace("p", "")?.toIntOrNull() ?: 0 }
                ?.content
            if (!muxed.isNullOrBlank()) return@runCatching muxed to webUserAgent
            val hls = info.hlsUrl
            if (!hls.isNullOrBlank()) return@runCatching hls to webUserAgent
            null
        }.getOrNull()
    }

    private fun extractViaAndroidVr(videoId: String, audioOnlyPreferred: Boolean): String? {
        val payload =
            """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.60.19","androidSdkVersion":32,"hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
        return runCatching {
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", vrUserAgent)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val status = root.getAsJsonObject("playabilityStatus")?.get("status")?.asString.orEmpty()
                if (status != "OK") return@runCatching null
                val sd = root.getAsJsonObject("streamingData") ?: return@runCatching null

                if (audioOnlyPreferred) {
                    val adaptive = sd.getAsJsonArray("adaptiveFormats")
                    val audioUrl = adaptive?.mapNotNull { el ->
                        val o = el.asJsonObject
                        val mime = o.get("mimeType")?.asString.orEmpty()
                        val u = o.get("url")?.asString.orEmpty()
                        if (mime.startsWith("audio/") && u.isNotBlank()) u else null
                    }?.lastOrNull()
                    if (!audioUrl.isNullOrBlank()) return@runCatching audioUrl
                }

                val hls = sd.get("hlsManifestUrl")?.asString
                if (!hls.isNullOrBlank()) return@runCatching hls

                val formats = sd.getAsJsonArray("formats")
                val muxed = formats?.mapNotNull { it.asJsonObject.get("url")?.asString }?.lastOrNull()
                if (!muxed.isNullOrBlank()) return@runCatching muxed
                null
            }
        }.getOrNull()
    }

    private fun fetchMusic(query: String): JSONArray {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val out = JSONArray()

        runCatching {
            val url = "https://itunes.apple.com/search?country=BR&media=music&entity=song&limit=24&term=$encoded"
            val req = Request.Builder().url(url).header("Accept", "application/json").build()
            http.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    val results = JSONObject(body).optJSONArray("results") ?: JSONArray()
                    for (i in 0 until results.length()) {
                        val s = results.optJSONObject(i) ?: continue
                        val preview = s.optString("previewUrl", "")
                        val trackId = s.optLong("trackId", 0L)
                        if (preview.isBlank() || trackId <= 0L) continue
                        val durSec = (s.optLong("trackTimeMillis", 0L) / 1000L).toInt()
                        val obj = JSONObject()
                        obj.put("id", trackId.toString())
                        obj.put("type", "preview")
                        obj.put("title", s.optString("trackName", ""))
                        obj.put("artist", s.optString("artistName", ""))
                        obj.put("album", s.optString("collectionName", ""))
                        obj.put("durationSec", durSec)
                        if (durSec > 0) {
                            obj.put("duration", String.format("%d:%02d", durSec / 60, durSec % 60))
                        }
                        obj.put("image", s.optString("artworkUrl100", "").replace("http://", "https://"))
                        obj.put("url", preview.replace("http://", "https://"))
                        obj.put("store", s.optString("trackViewUrl", "").replace("http://", "https://"))
                        out.put(obj)
                    }
                }
            }
        }

        if (out.length() > 0) return out

        // Fallback complementar via catálogo público Deezer
        val dzUrl = "https://api.deezer.com/search?limit=24&q=$encoded"
        val dzReq = Request.Builder().url(dzUrl).header("Accept", "application/json").build()
        http.newCall(dzReq).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Catálogo de músicas indisponível (${resp.code}).")
            val results = JSONObject(resp.body?.string().orEmpty()).optJSONArray("data") ?: JSONArray()
            for (i in 0 until results.length()) {
                val s = results.optJSONObject(i) ?: continue
                val trackId = s.optLong("id", 0L)
                val preview = s.optString("preview", "")
                if (trackId <= 0L || preview.isBlank()) continue
                val durSec = s.optInt("duration", 0)
                val artistObj = s.optJSONObject("artist")
                val albumObj = s.optJSONObject("album")
                val cover = albumObj?.optString("cover_big", "")
                    ?.ifBlank { albumObj.optString("cover_medium", "") }
                    .orEmpty()
                out.put(JSONObject().apply {
                    put("id", "dz_$trackId")
                    put("type", "preview")
                    put("title", s.optString("title", ""))
                    put("artist", artistObj?.optString("name", "").orEmpty())
                    put("album", albumObj?.optString("title", "").orEmpty())
                    put("durationSec", durSec)
                    if (durSec > 0) {
                        put("duration", String.format("%d:%02d", durSec / 60, durSec % 60))
                    }
                    put("image", cover.replace("http://", "https://"))
                    put("url", preview.replace("http://", "https://"))
                    put("store", s.optString("link", "").replace("http://", "https://"))
                })
            }
        }
        return out
    }

    private fun fetchYouTube(query: String): JSONArray {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val url = "https://www.youtube.com/results?hl=pt&gl=BR&search_query=$encoded"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
            .header("Accept-Language", "pt-BR,pt;q=0.9")
            .build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("O catálogo do YouTube está indisponível (${resp.code}).")
            val html = resp.body?.string().orEmpty()
            val regex = Regex("var ytInitialData\\s*=\\s*(\\{.*?\\});\\s*</script>", RegexOption.DOT_MATCHES_ALL)
            val match = regex.find(html) ?: throw RuntimeException("O YouTube não forneceu a lista.")
            val data = JsonParser.parseString(match.groupValues[1]).asJsonObject
            val seen = LinkedHashMap<String, JSONObject>()
            walkYouTubeNodes(data.get("contents"), seen)
            val out = JSONArray()
            seen.values.forEach { out.put(it) }
            return out
        }
    }

    private fun walkYouTubeNodes(node: JsonElement?, out: LinkedHashMap<String, JSONObject>) {
        if (node == null || out.size >= 20) return
        if (node.isJsonArray) {
            for (child in node.asJsonArray) {
                if (out.size >= 20) break
                walkYouTubeNodes(child, out)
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
                        put("type", "youtube")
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
                    val title = v.getAsJsonObject("title")?.getAsJsonArray("runs")?.firstOrNull()?.asJsonObject?.get("text")?.asString ?: "YouTube"
                    val artist = v.getAsJsonObject("longBylineText")?.getAsJsonArray("runs")?.firstOrNull()?.asJsonObject?.get("text")?.asString.orEmpty()
                    val dur = v.getAsJsonObject("lengthText")?.get("simpleText")?.asString.orEmpty()
                    out[id] = JSONObject().apply {
                        put("id", id)
                        put("type", "youtube")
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
            if (out.size >= 20) break
            walkYouTubeNodes(value, out)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        runCatching { webView.evaluateJavascript("if(window.__zyvBack){window.__zyvBack();}else{ZyveronFlixBridge.closeScreen();}", null) }
            .onFailure {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
    }

    override fun onPause() {
        // No modo Música, evita suspender o WebView caso seja apenas um overlay do sistema Android TV
        if (serviceMode != "music" || isFinishing) {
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
        if (serviceMode == "music") {
            requestMusicAudioFocus()
        } else if (serviceMode == "youtube") {
            runCatching {
                webView.evaluateJavascript("if(window.__zyvSyncYtLists){window.__zyvSyncYtLists();}", null)
            }
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(progressTicker)
        abandonMusicAudioFocus()
        runCatching {
            musicExo?.release()
            musicExo = null
        }
        runCatching {
            webView.stopLoading()
            webView.removeJavascriptInterface("ZyveronFlixBridge")
            webView.loadUrl("about:blank")
            (webView.parent as? ViewGroup)?.removeView(webView)
            webView.destroy()
        }
        super.onDestroy()
    }
}
