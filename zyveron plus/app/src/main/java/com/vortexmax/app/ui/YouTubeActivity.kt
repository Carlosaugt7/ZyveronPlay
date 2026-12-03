package com.vortexmax.app.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Outline
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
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
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.PanelApi
import com.vortexmax.app.data.YtFavVideo
import com.vortexmax.app.databinding.ActivityYoutubeBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class YouTubeActivity : AppCompatActivity() {
    private lateinit var binding: ActivityYoutubeBinding
    private var initialFocusApplied = false
    private var currentTab: String = "results" // "results" ou "favorites"
    private var lastSearchCards: List<YtVideoCard> = emptyList()

    companion object {
        private const val VR_USER_AGENT =
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

        private val fastClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(2500, TimeUnit.MILLISECONDS)
                .readTimeout(2500, TimeUnit.MILLISECONDS)
                .callTimeout(3000, TimeUnit.MILLISECONDS)
                .build()
        }
    }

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
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        binding = ActivityYoutubeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyResponsiveGrid()
        setupButtons()

        binding.btnYtBack.setOnClickListener { finish() }
        binding.btnYtHome.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        binding.tabYtResults.setOnClickListener {
            switchTab("results")
        }
        binding.tabYtFavorites.setOnClickListener {
            switchTab("favorites")
        }

        binding.btnYtSearch.setOnClickListener {
            val q = binding.ytSearchInput.text.toString().trim()
            if (q.isNotBlank()) {
                hideKeyboard()
                search(q)
            }
        }
        binding.ytSearchInput.setOnEditorActionListener { _, _, _ ->
            val q = binding.ytSearchInput.text.toString().trim()
            if (q.isNotBlank()) {
                hideKeyboard()
                search(q)
            }
            true
        }
        binding.ytSearchInput.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_ENTER) {
                val q = binding.ytSearchInput.text.toString().trim()
                if (q.isNotBlank()) {
                    hideKeyboard()
                    search(q)
                }
                true
            } else false
        }

        // Impede o campo de texto de abrir o teclado virtual ao entrar na tela
        binding.ytSearchInput.clearFocus()
        binding.tabYtResults.requestFocus()
        updateFavoritesTabLabel()
        switchTab("results")
        search("músicas brasileiras ao vivo", fromUserAction = false)
    }

    override fun onResume() {
        super.onResume()
        updateFavoritesTabLabel()
        if (currentTab == "favorites") {
            renderFavorites(restorePos = 0)
        } else if (lastSearchCards.isNotEmpty()) {
            renderCards(lastSearchCards)
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveGrid()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.ytSearchInput.windowToken, 0)
        binding.ytSearchInput.clearFocus()
    }

    private fun applyResponsiveGrid() {
        val wDp = resources.configuration.screenWidthDp
        val span = when {
            wDp >= 850 -> 4
            wDp >= 600 -> 3
            else -> 2
        }
        binding.recyclerYt.layoutManager = GridLayoutManager(this, span)
    }

    private fun setupButtons() {
        TvUiHelpers.applyActionButtonFocus(binding.btnYtSearch, "#DC2626", "#EF4444", "#FCA5A5")
        TvUiHelpers.applyActionButtonFocus(binding.btnYtBack, "#1E293B", "#0EA5E9", "#64748B")
        TvUiHelpers.applyActionButtonFocus(binding.btnYtHome, "#0369A1", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.tabYtResults, "#16294B", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.tabYtFavorites, "#16294B", "#D97706", "#F59E0B")
    }

    private fun updateFavoritesTabLabel() {
        val count = FavoritesManager.getYoutubeFavorites(this).size
        binding.tabYtFavorites.text = "⭐ Favoritos ($count)"
    }

    private fun switchTab(tab: String) {
        currentTab = tab
        binding.tabYtResults.isSelected = tab == "results"
        binding.tabYtFavorites.isSelected = tab == "favorites"
        if (tab == "favorites") {
            renderFavorites(restorePos = null)
        } else {
            renderCards(lastSearchCards)
        }
    }

    private fun renderFavorites(restorePos: Int? = null) {
        val favs = FavoritesManager.getYoutubeFavorites(this).map {
            YtVideoCard(it.videoId, it.title, it.channel, it.thumbUrl, it.durationText, it.watchUrl)
        }
        binding.ytStatusText.text = if (favs.isEmpty()) {
            "Nenhum favorito ainda • Segure OK 2s em qualquer vídeo para favoritar ⭐"
        } else {
            "⭐ ${favs.size} vídeos favoritos • Segure OK 2s para remover"
        }
        renderCards(favs, restorePos)
    }

    private fun search(query: String, fromUserAction: Boolean = true) {
        currentTab = "results"
        binding.tabYtResults.isSelected = true
        binding.tabYtFavorites.isSelected = false
        binding.ytStatusText.text = "Buscando \"$query\"..."

        lifecycleScope.launch {
            val cards = withContext(Dispatchers.IO) {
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

            lastSearchCards = cards
            if (cards.isEmpty()) {
                binding.ytStatusText.text = "Nenhum resultado encontrado para \"$query\"."
                Toast.makeText(this@YouTubeActivity, "Nenhum vídeo encontrado. Tente outra busca.", Toast.LENGTH_SHORT).show()
            } else {
                binding.ytStatusText.text = "${cards.size} vídeos • Segure OK 2s no card para Favoritar ⭐"
            }

            val focusPos = if ((fromUserAction || !initialFocusApplied) && cards.isNotEmpty()) {
                initialFocusApplied = true
                0
            } else null

            renderCards(cards, restorePos = focusPos)
        }
    }

    private fun renderCards(cards: List<YtVideoCard>, restorePos: Int? = null) {
        val favIds = FavoritesManager.getYoutubeFavorites(this).map { it.videoId }.toSet()
        binding.recyclerYt.adapter = YtCardAdapter(
            items = cards,
            favoriteIds = favIds,
            onLongPress = { idx, card ->
                val vid = card.videoId.ifBlank { extractVideoId(card.watchUrl) }
                val nowFav = FavoritesManager.toggleYoutubeFavorite(
                    this,
                    YtFavVideo(
                        videoId = vid,
                        title = card.title,
                        channel = card.channel,
                        thumbUrl = card.thumbUrl,
                        durationText = card.durationText,
                        watchUrl = card.watchUrl
                    )
                )
                updateFavoritesTabLabel()
                Toast.makeText(
                    this,
                    if (nowFav) "⭐ Adicionado aos Favoritos do YouTube!" else "Removido dos Favoritos do YouTube.",
                    Toast.LENGTH_SHORT
                ).show()
                if (currentTab == "favorites") {
                    renderFavorites(restorePos = idx)
                } else {
                    renderCards(lastSearchCards, restorePos = idx)
                }
            }
        ) { card ->
            playVideo(card)
        }

        if (restorePos != null) {
            if (cards.isNotEmpty()) {
                val safePos = restorePos.coerceIn(0, cards.lastIndex)
                binding.recyclerYt.post {
                    binding.recyclerYt.scrollToPosition(safePos)
                    binding.recyclerYt.findViewHolderForAdapterPosition(safePos)?.itemView?.requestFocus()
                        ?: binding.recyclerYt.requestFocus()
                }
            } else {
                binding.tabYtResults.post { binding.tabYtResults.requestFocus() }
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
        val vid = card.videoId.ifBlank { extractVideoId(card.watchUrl) }
        Toast.makeText(this, "Abrindo \"${card.title}\"...", Toast.LENGTH_SHORT).show()

        lifecycleScope.launch {
            // Tentativa ultra-rápida (<= 2.5s): se ANDROID_VR retornar direto sem LOGIN_REQUIRED, abre ExoPlayer nativo;
            // Caso contrário, abre imediatamente YouTubeWebPlayerActivity sem esperar 15s por extratores bloqueados.
            val direct = withContext(Dispatchers.IO) {
                if (vid.isNotBlank()) extractViaAndroidVrFast(vid) else null
            }

            if (direct != null && direct.first.isNotBlank()) {
                startActivity(
                    Intent(this@YouTubeActivity, PlayerActivity::class.java)
                        .putExtra("url", direct.first)
                        .putExtra("audio_url", direct.second)
                        .putExtra("custom_ua", direct.third)
                        .putExtra("youtube_video_id", vid)
                        .putExtra("title", card.title)
                        .putExtra("mode", "vod")
                )
            } else if (vid.isNotBlank()) {
                startActivity(
                    Intent(this@YouTubeActivity, YouTubeWebPlayerActivity::class.java)
                        .putExtra("video_id", vid)
                        .putExtra("title", card.title)
                        .putExtra("channel", card.channel)
                        .putExtra("thumb_url", card.thumbUrl)
                        .putExtra("duration_text", card.durationText)
                        .putExtra("watch_url", card.watchUrl)
                )
            } else {
                Toast.makeText(this@YouTubeActivity, "Vídeo inválido.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun extractViaAndroidVrFast(videoId: String): Triple<String, String, String>? {
        val payload =
            """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"1.60.19","androidSdkVersion":32,"hl":"pt","gl":"BR"}},"videoId":"$videoId","contentCheckOk":true,"racyCheckOk":true}"""
        return runCatching {
            val req = Request.Builder()
                .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .header("User-Agent", VR_USER_AGENT)
                .header("Content-Type", "application/json")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            fastClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val status = root.getAsJsonObject("playabilityStatus")?.get("status")?.asString.orEmpty()
                if (status != "OK") return@runCatching null
                val sd = root.getAsJsonObject("streamingData") ?: return@runCatching null

                val hls = sd.get("hlsManifestUrl")?.asString
                if (!hls.isNullOrBlank()) return@runCatching Triple(hls, "", VR_USER_AGENT)

                val formats = sd.getAsJsonArray("formats")
                val muxed = formats?.mapNotNull { it.asJsonObject.get("url")?.asString }?.lastOrNull()
                if (!muxed.isNullOrBlank()) return@runCatching Triple(muxed, "", VR_USER_AGENT)
                null
            }
        }.getOrNull()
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
        private val favoriteIds: Set<String> = emptySet(),
        private val onLongPress: ((Int, YtVideoCard) -> Unit)? = null,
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
            val prefix = if (favoriteIds.contains(item.videoId)) "★ " else ""
            h.title.text = "$prefix${item.title}"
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
            h.itemView.setOnFocusChangeListener { v, hasFocus ->
                val s = if (hasFocus) 1.04f else 1.0f
                v.animate().scaleX(s).scaleY(s).setDuration(110).start()
            }
            h.itemView.setOnClickListener { onClick(item) }
            if (onLongPress != null) {
                TvUiHelpers.attachLongPressOk(h.itemView) {
                    val idx = h.bindingAdapterPosition.takeIf { it >= 0 } ?: pos
                    onLongPress.invoke(idx, item)
                }
            }
        }
    }
}
