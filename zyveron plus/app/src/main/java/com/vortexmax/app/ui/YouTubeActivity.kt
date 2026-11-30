package com.vortexmax.app.ui

import android.content.Intent
import android.graphics.Outline
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.gson.JsonParser
import com.vortexmax.app.R
import com.vortexmax.app.data.PanelApi
import com.vortexmax.app.databinding.ActivityYoutubeBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URLEncoder

class YouTubeActivity : AppCompatActivity() {
    private lateinit var binding: ActivityYoutubeBinding

    data class YtVideoCard(
        val videoId: String,
        val title: String,
        val channel: String,
        val thumbUrl: String,
        val durationText: String,
        val watchUrl: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYoutubeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recyclerYt.layoutManager = GridLayoutManager(this, 4)

        binding.btnYtBack.setOnClickListener { finish() }
        binding.btnYtHome.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        binding.btnYtSearch.setOnClickListener {
            val q = binding.ytSearchInput.text.toString().trim()
            if (q.isNotBlank()) search(q)
        }
        binding.ytSearchInput.setOnEditorActionListener { _, _, _ ->
            val q = binding.ytSearchInput.text.toString().trim()
            if (q.isNotBlank()) search(q)
            true
        }
        binding.ytSearchInput.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ENTER) {
                val q = binding.ytSearchInput.text.toString().trim()
                if (q.isNotBlank()) search(q)
                true
            } else false
        }

        search("músicas brasileiras ao vivo")
    }

    private fun search(query: String) {
        binding.ytStatusText.text = "Buscando \"$query\"..."
        lifecycleScope.launch {
            val cards = withContext(Dispatchers.IO) {
                // 1. Tenta via NewPipeExtractor
                val npCards = runCatching {
                    val extractor = ServiceList.YouTube.getSearchExtractor(query)
                    extractor.fetchPage()
                    extractor.initialPage.items.filterIsInstance<StreamInfoItem>().mapNotNull { item ->
                        val vid = extractVideoId(item.url)
                        val thumb = item.thumbnails.maxByOrNull { it.width }?.url
                            ?: if (vid.isNotBlank()) "https://i.ytimg.com/vi/$vid/hqdefault.jpg" else ""
                        YtVideoCard(
                            videoId = vid,
                            title = item.name,
                            channel = item.uploaderName ?: "YouTube",
                            thumbUrl = thumb,
                            durationText = formatDuration(item.duration),
                            watchUrl = item.url
                        )
                    }
                }.getOrDefault(emptyList())

                if (npCards.isNotEmpty()) npCards else searchYoutubeHtmlFallback(query)
            }

            if (cards.isEmpty()) {
                binding.ytStatusText.text = "Nenhum resultado encontrado para \"$query\"."
                Toast.makeText(this@YouTubeActivity, "Nenhum vídeo encontrado. Tente outra busca.", Toast.LENGTH_SHORT).show()
            } else {
                binding.ytStatusText.text = "${cards.size} vídeos encontrados • Sem anúncios"
            }

            binding.recyclerYt.adapter = YtCardAdapter(cards) { card ->
                playVideo(card)
            }
        }
    }

    private fun searchYoutubeHtmlFallback(query: String): List<YtVideoCard> {
        return runCatching {
            val enc = URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://www.youtube.com/results?search_query=$enc")
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
                .header("Accept-Language", "pt-BR,pt;q=0.9")
                .header("Cookie", "CONSENT=YES+cb; SOCS=CAI")
                .build()

            val html = PanelApi.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string().orEmpty()
            }
            val marker = "var ytInitialData = "
            val start = html.indexOf(marker)
            if (start < 0) return emptyList()
            val jsonStart = start + marker.length
            val end = html.indexOf(";</script>", jsonStart)
            if (end <= jsonStart) return emptyList()
            val jsonStr = html.substring(jsonStart, end)
            val root = JsonParser.parseString(jsonStr).asJsonObject

            val out = mutableListOf<YtVideoCard>()
            collectVideoRenderers(root, out)
            out.distinctBy { it.videoId }.take(24)
        }.getOrDefault(emptyList())
    }

    private fun collectVideoRenderers(el: com.google.gson.JsonElement, out: MutableList<YtVideoCard>) {
        if (out.size >= 30) return
        if (el.isJsonObject) {
            val obj = el.asJsonObject
            if (obj.has("videoRenderer")) {
                val vr = obj.getAsJsonObject("videoRenderer")
                val vid = vr.get("videoId")?.asString.orEmpty()
                val title = vr.getAsJsonObject("title")?.getAsJsonArray("runs")
                    ?.firstOrNull()?.asJsonObject?.get("text")?.asString.orEmpty()
                val channel = vr.getAsJsonObject("ownerText")?.getAsJsonArray("runs")
                    ?.firstOrNull()?.asJsonObject?.get("text")?.asString ?: "YouTube"
                val dur = vr.getAsJsonObject("lengthText")?.get("simpleText")?.asString ?: ""
                if (vid.isNotBlank() && title.isNotBlank()) {
                    out.add(
                        YtVideoCard(
                            videoId = vid,
                            title = title,
                            channel = channel,
                            thumbUrl = "https://i.ytimg.com/vi/$vid/hqdefault.jpg",
                            durationText = dur,
                            watchUrl = "https://www.youtube.com/watch?v=$vid"
                        )
                    )
                }
            }
            for ((_, value) in obj.entrySet()) {
                collectVideoRenderers(value, out)
            }
        } else if (el.isJsonArray) {
            for (item in el.asJsonArray) {
                collectVideoRenderers(item, out)
            }
        }
    }

    private fun playVideo(card: YtVideoCard) {
        Toast.makeText(this, "Abrindo \"${card.title}\"...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val extracted = withContext(Dispatchers.IO) {
                // 1. NewPipeExtractor
                val npPair = runCatching {
                    val info = StreamInfo.getInfo(ServiceList.YouTube, card.watchUrl)
                    val muxed = info.videoStreams
                        .filter { !it.isVideoOnly && it.content.isNotBlank() }
                        .maxByOrNull { it.height }?.content
                    if (!muxed.isNullOrBlank()) return@runCatching muxed to ""

                    val hls = info.hlsUrl?.takeIf { it.isNotBlank() }
                    if (hls != null) return@runCatching hls to ""

                    val videoOnly = info.videoOnlyStreams
                        .filter { it.content.isNotBlank() && it.height <= 1080 }
                        .maxByOrNull { it.height }?.content
                    val bestAudio = info.audioStreams
                        .filter { it.content.isNotBlank() }
                        .maxByOrNull { it.averageBitrate }?.content
                    if (!videoOnly.isNullOrBlank() && !bestAudio.isNullOrBlank()) {
                        return@runCatching videoOnly to bestAudio
                    }

                    val dash = info.dashMpdUrl?.takeIf { it.isNotBlank() }.orEmpty()
                    dash to ""
                }.getOrNull()

                if (npPair != null && npPair.first.isNotBlank()) {
                    return@withContext Result.success(npPair)
                }

                // 2. Fallback Innertube Android VR / TV Embedded
                val vid = card.videoId.ifBlank { extractVideoId(card.watchUrl) }
                if (vid.isNotBlank()) {
                    val fallbackPair = extractViaInnertube(vid) ?: extractViaPiped(vid)
                    if (fallbackPair != null && fallbackPair.first.isNotBlank()) {
                        return@withContext Result.success(fallbackPair)
                    }
                }
                Result.failure(IllegalStateException("Não foi possível extrair o fluxo de vídeo neste momento."))
            }

            extracted.onSuccess { (videoUrl, audioUrl) ->
                startActivity(
                    Intent(this@YouTubeActivity, PlayerActivity::class.java)
                        .putExtra("url", videoUrl)
                        .putExtra("audio_url", audioUrl)
                        .putExtra("title", card.title)
                        .putExtra("mode", "vod")
                )
            }.onFailure { err ->
                Toast.makeText(
                    this@YouTubeActivity,
                    "Erro YouTube: ${err.message ?: "tente outro vídeo"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun extractViaInnertube(videoId: String): Pair<String, String>? {
        val clients = listOf(
            """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.60.19","androidSdkVersion":32,"hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}""",
            """{"context":{"client":{"clientName":"IOS","clientVersion":"19.45.4","deviceModel":"iPhone16,2","hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
        )
        for (payload in clients) {
            val res = runCatching {
                val req = Request.Builder()
                    .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                    .header("User-Agent", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip")
                    .header("Content-Type", "application/json")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()

                PanelApi.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                    val sd = root.getAsJsonObject("streamingData") ?: return@runCatching null
                    val hls = sd.get("hlsManifestUrl")?.asString
                    if (!hls.isNullOrBlank()) return@runCatching hls to ""

                    val formats = sd.getAsJsonArray("formats")
                    val muxed = formats?.mapNotNull { it.asJsonObject.get("url")?.asString }?.lastOrNull()
                    if (!muxed.isNullOrBlank()) return@runCatching muxed to ""

                    val adaptive = sd.getAsJsonArray("adaptiveFormats")
                    var bestVid = ""
                    var bestAud = ""
                    adaptive?.forEach { el ->
                        val f = el.asJsonObject
                        val mime = f.get("mimeType")?.asString.orEmpty()
                        val u = f.get("url")?.asString.orEmpty()
                        if (u.isNotBlank()) {
                            if (mime.startsWith("video/mp4") && bestVid.isBlank()) bestVid = u
                            if (mime.startsWith("audio/mp4") && bestAud.isBlank()) bestAud = u
                        }
                    }
                    if (bestVid.isNotBlank() && bestAud.isNotBlank()) bestVid to bestAud else null
                }
            }.getOrNull()
            if (res != null) return res
        }
        return null
    }

    private fun extractViaPiped(videoId: String): Pair<String, String>? {
        val instances = listOf("https://pipedapi.kavin.rocks", "https://pipedapi.adminforge.de")
        for (base in instances) {
            val res = runCatching {
                val req = Request.Builder().url("$base/streams/$videoId").header("User-Agent", "Mozilla/5.0").build()
                PanelApi.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                    val hls = root.get("hls")?.takeIf { !it.isJsonNull }?.asString
                    if (!hls.isNullOrBlank()) return@runCatching hls to ""
                    val vUrl = root.getAsJsonArray("videoStreams")
                        ?.firstOrNull { it.asJsonObject.get("videoOnly")?.asBoolean == false }
                        ?.asJsonObject?.get("url")?.asString
                    if (!vUrl.isNullOrBlank()) vUrl to "" else null
                }
            }.getOrNull()
            if (res != null) return res
        }
        return null
    }

    private fun extractVideoId(url: String): String {
        val m = Regex("(?:v=|youtu\\.be/)([A-Za-z0-9_-]{11})").find(url)
        return m?.groupValues?.getOrNull(1).orEmpty()
    }

    private fun formatDuration(seconds: Long): String {
        if (seconds <= 0) return "AO VIVO"
        val h = seconds / 3600
        val m = (seconds % 3600) / 60
        val s = seconds % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    class YtCardAdapter(
        private val items: List<YtVideoCard>,
        private val onClick: (YtVideoCard) -> Unit
    ) : RecyclerView.Adapter<YtCardAdapter.VH>() {
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val thumb: ImageView = v.findViewById(R.id.ytThumb)
            val dur: TextView = v.findViewById(R.id.ytDuration)
            val title: TextView = v.findViewById(R.id.ytTitle)
            val channel: TextView = v.findViewById(R.id.ytChannel)
        }

        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_youtube_card, p, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = items[pos]
            h.title.text = item.title
            h.channel.text = item.channel
            if (item.durationText.isNotBlank()) {
                h.dur.visibility = View.VISIBLE
                h.dur.text = item.durationText
            } else {
                h.dur.visibility = View.GONE
            }
            val r = 8f * h.thumb.resources.displayMetrics.density
            h.thumb.clipToOutline = true
            h.thumb.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            Glide.with(h.thumb).load(item.thumbUrl).placeholder(R.drawable.vortex_logo).into(h.thumb)
            h.itemView.setOnClickListener { onClick(item) }
        }
    }
}
