package com.vortexmax.app.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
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
    private var selectedCategoryPos: Int = 0
    private var selectedIndex: Int = 0
    private var initialFocusRequested = false

    companion object {
        const val CAT_FAVORITES = "__FAV__"
        const val CAT_TODAY_GAMES = "__TODAY_GAMES__"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLiveTvBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyResponsiveLayout()
        setupActionButtons()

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
            toggleFavoriteChannel(ch, keepFocusOnFavButton = true)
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
    }

    private fun applyResponsiveLayout() {
        val wDp = resources.configuration.screenWidthDp
        val isNarrow = wDp < 650
        val d = resources.displayMetrics.density
        if (isNarrow) {
            binding.liveColumnsContainer.orientation = LinearLayout.VERTICAL
            binding.liveCatColumn.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (115 * d).toInt()
            ).apply { bottomMargin = (6 * d).toInt() }
            binding.liveChanColumn.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply { bottomMargin = (6 * d).toInt() }
            binding.livePreviewColumn.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (190 * d).toInt()
            )
        } else {
            binding.liveColumnsContainer.orientation = LinearLayout.HORIZONTAL
            binding.liveCatColumn.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f
            ).apply { marginEnd = (10 * d).toInt() }
            binding.liveChanColumn.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1.2f
            ).apply { marginEnd = (10 * d).toInt() }
            binding.livePreviewColumn.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1.45f
            )
        }
    }

    private fun setupActionButtons() {
        TvUiHelpers.applyActionButtonFocus(binding.btnLiveSearch, "#0284C7", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnLiveClearSearch, "#1E293B", "#EF4444", "#94A3B8")
        TvUiHelpers.applyActionButtonFocus(binding.btnLiveBack, "#1E293B", "#0EA5E9", "#64748B")
        TvUiHelpers.applyActionButtonFocus(binding.btnLiveHome, "#0369A1", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnLiveFavorite, "#1E293B", "#D97706", "#F59E0B")
        TvUiHelpers.applyActionButtonFocus(binding.btnFullscreen, "#0284C7", "#22C55E", "#38BDF8")
    }

    private fun toggleFavoriteChannel(ch: LiveChannel, restoreChannelPos: Int? = null, keepFocusOnFavButton: Boolean = false) {
        val nowFav = FavoritesManager.toggle(this, FavoritesManager.TYPE_LIVE, ch.stream_id)
        if (selectedChannel?.stream_id == ch.stream_id) {
            updateFavButton(ch)
        }
        renderCategoryList()
        if (selectedCategoryId == CAT_FAVORITES) {
            selectCategory(CAT_FAVORITES)
        } else {
            showChannels(currentChannels, autoPreview = false)
        }

        when {
            keepFocusOnFavButton -> binding.btnLiveFavorite.post { binding.btnLiveFavorite.requestFocus() }
            restoreChannelPos != null && currentChannels.isNotEmpty() -> {
                val targetPos = restoreChannelPos.coerceIn(0, currentChannels.lastIndex)
                binding.recyclerChannels.post {
                    binding.recyclerChannels.findViewHolderForAdapterPosition(targetPos)?.itemView?.requestFocus()
                }
            }
            else -> binding.recyclerCategories.post {
                val safeCat = selectedCategoryPos.coerceAtLeast(0)
                binding.recyclerCategories.findViewHolderForAdapterPosition(safeCat)?.itemView?.requestFocus()
            }
        }

        Toast.makeText(
            this,
            if (nowFav) "⭐ ${ch.name} adicionado aos Favoritos!" else "${ch.name} removido dos Favoritos.",
            Toast.LENGTH_SHORT
        ).show()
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
        if (filterMode == "all") {
            val catMap = XtreamApi.liveCategories.associateBy { it.category_id }
            val todayGames = baseChannels.filter { ch ->
                XtreamApi.isTodayGamesMatch(catMap[ch.category_id]?.category_name.orEmpty(), ch.name)
            }
            if (todayGames.isNotEmpty()) {
                entries.add(CAT_TODAY_GAMES to "⚽ Jogos do Dia (${todayGames.size})")
            }
        }
        for (c in restCats) {
            // Evita duplicar categoria chamada apenas Jogos do Dia se já inserida logo após Favoritos
            if (filterMode == "all" && c.category_name.lowercase().contains("jogo") && entries.any { it.first == CAT_TODAY_GAMES }) {
                val count = XtreamApi.liveChannels.count { it.category_id == c.category_id }
                if (c.category_name.lowercase().contains("jogos do dia") || c.category_name.lowercase().contains("jogos de hoje")) {
                    continue
                }
                entries.add(c.category_id to "${c.category_name} ($count)")
                continue
            }
            val count = XtreamApi.liveChannels.count { it.category_id == c.category_id }
            entries.add(c.category_id to "${c.category_name} ($count)")
        }

        val catAdapter = SimpleRowAdapter(
            items = entries.map { it.second },
            selectedIndex = selectedCategoryPos.coerceIn(0, (entries.size - 1).coerceAtLeast(0)),
            onDpadRight = { idx ->
                if (idx in entries.indices) {
                    if (selectedCategoryPos != idx) {
                        selectedCategoryPos = idx
                        selectCategory(entries[idx].first)
                        renderCategoryList()
                    }
                    binding.recyclerChannels.post {
                        binding.recyclerChannels.scrollToPosition(0)
                        binding.recyclerChannels.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                            ?: binding.recyclerChannels.requestFocus()
                    }
                }
            },
            onClick = { idx ->
                selectedCategoryPos = idx
                selectCategory(entries[idx].first)
                if (currentChannels.isNotEmpty()) {
                    binding.recyclerChannels.post {
                        binding.recyclerChannels.scrollToPosition(0)
                        binding.recyclerChannels.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                            ?: binding.recyclerChannels.requestFocus()
                    }
                }
            }
        )
        binding.recyclerCategories.adapter = catAdapter

        if (!initialFocusRequested && entries.isNotEmpty()) {
            initialFocusRequested = true
            binding.recyclerCategories.post {
                binding.recyclerCategories.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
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
            catId == CAT_TODAY_GAMES -> {
                val catMap = XtreamApi.liveCategories.associateBy { it.category_id }
                baseChannels.filter { ch ->
                    XtreamApi.isTodayGamesMatch(catMap[ch.category_id]?.category_name.orEmpty(), ch.name)
                }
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
            // Pesquisa em TODAS as categorias da pasta
            baseChannels.filter { it.name.contains(q, ignoreCase = true) }
        }
        showChannels(list)
    }

    private fun showChannels(channels: List<LiveChannel>, autoPreview: Boolean = true) {
        currentChannels = channels
        binding.liveChannelsHeader.text = "Canais (${channels.size})"
        val favIds = FavoritesManager.getIds(this, FavoritesManager.TYPE_LIVE)
        val labels = channels.map { ch ->
            if (favIds.contains(ch.stream_id)) "★ ${ch.name}" else ch.name
        }
        binding.recyclerChannels.adapter = SimpleRowAdapter(
            items = labels,
            selectedIndex = channels.indexOfFirst { it.stream_id == selectedChannel?.stream_id },
            onClick = { idx ->
                val ch = channels[idx]
                selectedIndex = idx
                if (selectedChannel?.stream_id == ch.stream_id) {
                    openFullscreen()
                } else {
                    startPreview(ch)
                }
            },
            onLongPress = { idx ->
                channels.getOrNull(idx)?.let { toggleFavoriteChannel(it, restoreChannelPos = idx) }
            }
        )
        if (autoPreview && channels.isNotEmpty() && selectedChannel == null) {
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
        private var selectedIndex: Int = -1,
        private val onLongPress: ((Int) -> Unit)? = null,
        private val onDpadRight: ((Int) -> Unit)? = null,
        private val onClick: (Int) -> Unit
    ) : RecyclerView.Adapter<SimpleRowAdapter.VH>() {
        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)
        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_text_row, p, false) as TextView)
        override fun getItemCount() = items.size
        override fun onBindViewHolder(h: VH, pos: Int) {
            h.tv.text = items[pos]
            h.tv.isSelected = pos == selectedIndex
            h.tv.setOnClickListener {
                val old = selectedIndex
                selectedIndex = h.bindingAdapterPosition
                if (old >= 0) notifyItemChanged(old)
                if (selectedIndex >= 0) notifyItemChanged(selectedIndex)
                onClick(pos)
            }
            if (onLongPress != null) {
                TvUiHelpers.attachLongPressOk(h.tv) {
                    onLongPress.invoke(pos)
                }
            }
            if (onDpadRight != null) {
                h.tv.setOnKeyListener { _, keyCode, event ->
                    if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        onDpadRight.invoke(pos)
                        true
                    } else false
                }
            }
        }
    }
}
