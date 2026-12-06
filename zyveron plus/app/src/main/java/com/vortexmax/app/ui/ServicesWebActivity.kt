package com.vortexmax.app.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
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
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ServicesWebActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var serviceMode: String = "youtube"

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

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
            userAgentString =
                "Mozilla/5.0 (Linux; Android 13; TV Box) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        }

        webView.addJavascriptInterface(ServicesBridge(), "ZyveronFlixBridge")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString()?.lowercase().orEmpty()
                if (adUrlTokens.any { url.contains(it) }) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return super.shouldInterceptRequest(view, request)
            }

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
            "https://www.youtube.com",
            injectedHtml,
            "text/html",
            "utf-8",
            null
        )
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
        fun closeScreen() {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) finish()
            }
        }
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
        runCatching { webView.onPause() }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        runCatching { webView.onResume() }
    }

    override fun onDestroy() {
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
