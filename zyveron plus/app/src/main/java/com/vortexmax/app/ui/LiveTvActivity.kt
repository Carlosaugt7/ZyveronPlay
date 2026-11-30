package com.vortexmax.app.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vortexmax.app.R
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.LiveChannel
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.data.XtreamCategory
import com.vortexmax.app.databinding.ActivityLiveTvBinding
import kotlinx.coroutines.launch

class LiveTvActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLiveTvBinding
    private var previewPlayer: ExoPlayer? = null
    private var selectedChannel: LiveChannel? = null
    private var filterMode: String = "all"

    private var baseCategories: List<XtreamCategory> = emptyList()
    private var baseChannels: List<LiveChannel> = emptyList()
    private var categoryChannels: List<LiveChannel> = emptyList()
    private var currentChannels: List<LiveChannel> = emptyList()
    private var selectedCategoryId: String = ""
    private var selectedIndex: Int = 0

    companion object {
        const val CAT_FAVORITES = "__FAV__"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLiveTvBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recyclerCategories.layoutManager = LinearLayoutManager(this)
        binding.recyclerChannels.layoutManager = LinearLayoutManager(this)

        val exo = ExoPlayer.Builder(this).build()
        previewPlayer = exo
        binding.previewPlayerView.player = exo

        binding.btnFullscreen.setOnClickListener { openFullscreen() }
        binding.previewPlayerView.setOnClickListener { openFullscreen() }
        binding.btnLiveBack.setOnClickListener { finish() }
        binding.btnLiveHome.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        binding.btnLiveFavorite.setOnClickListener {
            val ch = selectedChannel ?: return@setOnClickListener
            val nowFav = FavoritesManager.toggle(this, FavoritesManager.TYPE_LIVE, ch.stream_id)
            updateFavButton(ch)
            renderCategoryList()
            if (selectedCategoryId == CAT_FAVORITES) {
                selectCategory(CAT_FAVORITES)
            }
            Toast.makeText(
                this,
                if (nowFav) "⭐ ${ch.name} adicionado aos Favoritos!" else "${ch.name} removido dos Favoritos.",
                Toast.LENGTH_SHORT
            ).show()
        }

        setupSearch()

        filterMode = intent.getStringExtra("filter") ?: "all"
        binding.liveCategoriesHeader.text = when (filterMode) {
            "sports" -> "Esportes & Lutas"
            "music" -> "Música, Shows & Lives"
            "today_games" -> "Jogos de Hoje"
            else -> "TV ao Vivo"
        }

        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            XtreamApi.loadLive(server, user, pass)
            val (cats, filteredBase) = XtreamApi.filterLiveByMode(filterMode)
            baseCategories = cats
            baseChannels = filteredBase

            if (filteredBase.isEmpty() && filterMode == "today_games") {
                Toast.makeText(
                    this@LiveTvActivity,
                    "Sem canais de Jogos do Dia na lista — exibindo Agenda de Hoje",
                    Toast.LENGTH_SHORT
                ).show()
                startActivity(Intent(this@LiveTvActivity, SportsActivity::class.java).putExtra("today_only", true))
                finish()
                return@launch
            }

            if (filteredBase.isEmpty()) {
                Toast.makeText(this@LiveTvActivity, "Nenhum canal encontrado nesta categoria.", Toast.LENGTH_SHORT).show()
            }

            renderCategoryList()
            selectCategory("")
        }
    }

    private fun setupSearch() {
        binding.btnLiveSearch.setOnClickListener { applyChannelSearch() }
        binding.btnLiveClearSearch.setOnClickListener {
            binding.liveSearchInput.setText("")
            binding.btnLiveClearSearch.visibility = View.GONE
            applyChannelSearch()
        }
        binding.liveSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.btnLiveClearSearch.visibility = if (s.isNullOrBlank()) View.GONE else View.VISIBLE
                applyChannelSearch()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun renderCategoryList() {
        val favIds = FavoritesManager.getIds(this, FavoritesManager.TYPE_LIVE)
        val allPool = if (filterMode == "all") XtreamApi.liveChannels else baseChannels
        val favCount = allPool.count { favIds.contains(it.stream_id) }

        val firstAll = baseCategories.firstOrNull() ?: XtreamCategory("", "Todos os Canais")
        val restCats = baseCategories.drop(1)

        val entries = mutableListOf<Pair<String, String>>()
        entries.add(firstAll.category_id to "${firstAll.category_name} (${baseChannels.size})")
        entries.add(CAT_FAVORITES to "⭐ Favoritos ($favCount)")
        for (c in restCats) {
            val count = XtreamApi.liveChannels.count { it.category_id == c.category_id }
            entries.add(c.category_id to "${c.category_name} ($count)")
        }

        binding.recyclerCategories.adapter = SimpleRowAdapter(entries.map { it.second }) { idx ->
            selectCategory(entries[idx].first)
        }
    }

    private fun selectCategory(catId: String) {
        selectedCategoryId = catId
        val favIds = FavoritesManager.getIds(this, FavoritesManager.TYPE_LIVE)
        categoryChannels = when {
            catId == CAT_FAVORITES -> {
                val pool = if (filterMode == "all") XtreamApi.liveChannels else baseChannels
                pool.filter { favIds.contains(it.stream_id) }
            }
            catId.isBlank() -> baseChannels
            filterMode == "all" -> XtreamApi.liveChannels.filter { it.category_id == catId }
            else -> baseChannels.filter { it.category_id == catId }
        }
        applyChannelSearch()
    }

    private fun applyChannelSearch() {
        val q = binding.liveSearchInput.text?.toString()?.trim().orEmpty()
        val list = if (q.isBlank()) {
            categoryChannels
        } else {
            val searchPool = if (selectedCategoryId.isBlank()) baseChannels else categoryChannels
            searchPool.filter { it.name.contains(q, ignoreCase = true) }
        }
        showChannels(list)
    }

    private fun showChannels(channels: List<LiveChannel>) {
        currentChannels = channels
        binding.liveChannelsHeader.text = "Canais (${channels.size})"
        binding.recyclerChannels.adapter = SimpleRowAdapter(channels.map { it.name }) { idx ->
            val ch = channels[idx]
            selectedIndex = idx
            if (selectedChannel?.stream_id == ch.stream_id) {
                openFullscreen()
            } else {
                startPreview(ch)
            }
        }
        if (channels.isNotEmpty() && selectedChannel == null) {
            selectedIndex = 0
            startPreview(channels.first())
        }
    }

    private fun startPreview(ch: LiveChannel) {
        selectedChannel = ch
        binding.previewTitle.text = ch.name
        updateFavButton(ch)
        val url = XtreamApi.liveStreamUrl(
            SessionStore.serverUrl(this),
            SessionStore.username(this),
            SessionStore.password(this),
            ch.stream_id
        )
        previewPlayer?.apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            play()
        }
    }

    private fun updateFavButton(ch: LiveChannel) {
        val fav = FavoritesManager.isFavorite(this, FavoritesManager.TYPE_LIVE, ch.stream_id)
        binding.btnLiveFavorite.text = if (fav) "★ Favoritado" else "☆ Favoritar"
    }

    private fun openFullscreen() {
        val ch = selectedChannel ?: return
        previewPlayer?.pause()
        XtreamApi.activeLivePlaylist = currentChannels
        XtreamApi.activeLiveMode = filterMode
        val idx = currentChannels.indexOfFirst { it.stream_id == ch.stream_id }.let { if (it >= 0) it else selectedIndex }
        val url = XtreamApi.liveStreamUrl(
            SessionStore.serverUrl(this),
            SessionStore.username(this),
            SessionStore.password(this),
            ch.stream_id
        )
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("url", url)
                .putExtra("title", ch.name)
                .putExtra("mode", "live")
                .putExtra("channel_index", idx)
        )
    }

    override fun onResume() {
        super.onResume()
        selectedChannel?.let { updateFavButton(it) }
        if (baseCategories.isNotEmpty()) renderCategoryList()
    }

    override fun onStop() {
        previewPlayer?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        previewPlayer?.release()
        previewPlayer = null
        super.onDestroy()
    }

    class SimpleRowAdapter(
        private val items: List<String>,
        private val onClick: (Int) -> Unit
    ) : RecyclerView.Adapter<SimpleRowAdapter.VH>() {
        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)
        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_text_row, p, false) as TextView)
        override fun getItemCount() = items.size
        override fun onBindViewHolder(h: VH, pos: Int) {
            h.tv.text = items[pos]
            h.tv.setOnClickListener { onClick(pos) }
        }
    }
}
