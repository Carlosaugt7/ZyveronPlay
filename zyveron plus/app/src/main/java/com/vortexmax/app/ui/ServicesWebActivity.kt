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
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ServicesWebActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var serviceMode: String = "youtube"
    private var musicExo: ExoPlayer? = null
    private var activeMusicReqId: Int = 0
    private var currentPreviewFallback: String = ""
    private var triedPreviewFallback: Boolean = false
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
    private fun startNativeMusicStream(url: String, customUa: String, startSec: Int = 0) {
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
                        if (!triedPreviewFallback && currentPreviewFallback.isNotBlank()) {
                            triedPreviewFallback = true
                            emitMusicEvent("fallback")
                            startNativeMusicStream(currentPreviewFallback, webUserAgent, 0)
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
            val isHls = url.contains(".m3u8", ignoreCase = true) || url.contains("manifest", ignoreCase = true)
            val mediaSrc = if (isHls) {
                DefaultMediaSourceFactory(httpFactory).createMediaSource(MediaItem.fromUri(Uri.parse(url)))
            } else {
                ProgressiveMediaSource.Factory(httpFactory).createMediaSource(MediaItem.fromUri(Uri.parse(url)))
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
            playMusicTrackFrom(reqId, query, previewUrl, 0, "")
        }

        @JavascriptInterface
        fun playMusicTrackFrom(reqId: Int, query: String, previewUrl: String, startSec: Int, preferredVideoId: String) {
            activeMusicReqId = reqId
            currentPreviewFallback = previewUrl.trim()
            triedPreviewFallback = false
            val safeStart = startSec.coerceAtLeast(0)
            val prefVid = preferredVideoId.trim()
            lifecycleScope.launch(Dispatchers.IO) {
                var resolved: Pair<String, String>? = null
                var matchedTitle = ""
                runCatching {
                    if (prefVid.isNotBlank()) {
                        val directCand = extractViaNewPipe(prefVid, audioOnlyPreferred = true)
                            ?: extractViaAndroidVr(prefVid, audioOnlyPreferred = true)?.let { it to vrUserAgent }
                        if (directCand != null && directCand.first.isNotBlank()) {
                            resolved = directCand
                            matchedTitle = query
                        }
                    }
                    if (resolved == null) {
                        val results = fetchYouTube(query)
                        val limit = minOf(results.length(), 3)
                        for (idx in 0 until limit) {
                            if (activeMusicReqId != reqId) return@launch
                            val item = results.getJSONObject(idx)
                            val vid = item.optString("id", "")
                            if (vid.isBlank()) continue
                            val cand = extractViaNewPipe(vid, audioOnlyPreferred = true)
                                ?: extractViaAndroidVr(vid, audioOnlyPreferred = true)?.let { it to vrUserAgent }
                            if (cand != null && cand.first.isNotBlank()) {
                                resolved = cand
                                matchedTitle = item.optString("title", "")
                                break
                            }
                        }
                    }
                }
                if (activeMusicReqId != reqId) return@launch
                if (resolved != null) {
                    emitMusicEvent("full", safeStart, 0, matchedTitle)
                    startNativeMusicStream(resolved!!.first, resolved!!.second, safeStart)
                } else if (currentPreviewFallback.isNotBlank()) {
                    triedPreviewFallback = true
                    emitMusicEvent("fallback")
                    startNativeMusicStream(currentPreviewFallback, webUserAgent, 0)
                } else {
                    emitMusicEvent("error", 0, 0, "Áudio indisponível.")
                }
            }
        }

        @JavascriptInterface
        fun playPreviewOnly(previewUrl: String) {
            val url = previewUrl.trim()
            if (url.isBlank()) return
            currentPreviewFallback = url
            triedPreviewFallback = true
            startNativeMusicStream(url, webUserAgent)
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
        val url = "https://itunes.apple.com/search?country=BR&media=music&entity=song&limit=24&term=$encoded"
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        http.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("Catálogo de músicas indisponível (${resp.code}).")
            val body = resp.body?.string().orEmpty()
            val root = JSONObject(body)
            val results = root.optJSONArray("results") ?: JSONArray()
            val out = JSONArray()
            for (i in 0 until results.length()) {
                val s = results.optJSONObject(i) ?: continue
                val preview = s.optString("previewUrl", "")
                val trackId = s.optLong("trackId", 0L)
                if (preview.isBlank() || trackId <= 0L) continue
                val obj = JSONObject()
                obj.put("id", trackId.toString())
                obj.put("type", "preview")
                obj.put("title", s.optString("trackName", ""))
                obj.put("artist", s.optString("artistName", ""))
                obj.put("album", s.optString("collectionName", ""))
                obj.put("image", s.optString("artworkUrl100", "").replace("http://", "https://"))
                obj.put("url", preview.replace("http://", "https://"))
                obj.put("store", s.optString("trackViewUrl", "").replace("http://", "https://"))
                out.put(obj)
            }
            return out
        }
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
