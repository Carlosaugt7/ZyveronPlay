package com.vortexmax.app.ui

import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.LiveChannel
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.SeriesItem
import com.vortexmax.app.data.VodItem
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.data.XtreamCategory
import com.vortexmax.app.databinding.ActivityVodBinding
import kotlinx.coroutines.launch

class VodActivity : AppCompatActivity() {
    private lateinit var binding: ActivityVodBinding

    private var currentMode: String = "movies"
    private var currentSubTab: String = "movies" // "movies", "series", "live"
    private var currentFilterMode: String = "all"

    private var catMovies: List<VodItem> = emptyList()
    private var catSeries: List<SeriesItem> = emptyList()
    private var catLive: List<LiveChannel> = emptyList()
    private var selectedCatId: String = ""

    private var allNonAdultMovies: List<VodItem> = emptyList()
    private var allNonAdultSeries: List<SeriesItem> = emptyList()
    private var allLiveBase: List<LiveChannel> = emptyList()

    companion object {
        const val CAT_FAVORITES = "__FAV__"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVodBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recyclerVodCategories.layoutManager = LinearLayoutManager(this)
        binding.recyclerVodGrid.layoutManager = GridLayoutManager(this, 5)

        binding.btnVodBack.setOnClickListener { finish() }
        binding.btnVodHome.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        setupSearch()

        currentMode = intent.getStringExtra("mode") ?: "movies"
        when (currentMode) {
            "movies" -> {
                binding.vodHeader.text = "Filmes"
                loadMovies(filterMode = "all")
            }
            "series" -> {
                binding.vodHeader.text = "Séries"
                loadSeries(filterMode = "all")
            }
            "kids" -> {
                binding.vodHeader.text = "Kids"
                binding.kidsTabs.visibility = View.VISIBLE
                binding.tabKidsLive.text = "TV Infantil"
                binding.tabKidsMovies.text = "Filmes Infantil"
                binding.tabKidsSeries.text = "Séries Infantil"
                binding.tabKidsLive.setOnClickListener { loadFilteredLive("kids") }
                binding.tabKidsMovies.setOnClickListener { loadMovies(filterMode = "kids") }
                binding.tabKidsSeries.setOnClickListener { loadSeries(filterMode = "kids") }
                loadFilteredLive("kids")
            }
            "novelas" -> {
                binding.vodHeader.text = "Novelas"
                binding.kidsTabs.visibility = View.VISIBLE
                binding.tabKidsSeries.text = "Novelas (Séries)"
                binding.tabKidsMovies.text = "Novelas (VOD)"
                binding.tabKidsLive.text = "Canais de Novela"
                binding.tabKidsSeries.setOnClickListener { loadSeries(filterMode = "novelas") }
                binding.tabKidsMovies.setOnClickListener { loadMovies(filterMode = "novelas") }
                binding.tabKidsLive.setOnClickListener { loadFilteredLive("novelas") }
                loadSeries(filterMode = "novelas")
            }
        }
    }

    private fun setupSearch() {
        binding.btnVodSearch.setOnClickListener { applySearch() }
        binding.btnVodClearSearch.setOnClickListener {
            binding.vodSearchInput.setText("")
            binding.btnVodClearSearch.visibility = View.GONE
            applySearch()
        }
        binding.vodSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.btnVodClearSearch.visibility = if (s.isNullOrBlank()) View.GONE else View.VISIBLE
                applySearch()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun applySearch() {
        val q = binding.vodSearchInput.text?.toString()?.trim().orEmpty()
        when (currentSubTab) {
            "movies" -> {
                val base = if (selectedCatId.isBlank() && q.isNotBlank()) allNonAdultMovies else catMovies
                val filtered = if (q.isBlank()) base else base.filter { it.name.contains(q, ignoreCase = true) }
                showMovieGrid(filtered.take(250))
            }
            "series" -> {
                val base = if (selectedCatId.isBlank() && q.isNotBlank()) allNonAdultSeries else catSeries
                val filtered = if (q.isBlank()) base else base.filter { it.name.contains(q, ignoreCase = true) }
                showSeriesGrid(filtered.take(250))
            }
            "live" -> {
                val base = if (selectedCatId.isBlank() && q.isNotBlank()) allLiveBase else catLive
                val filtered = if (q.isBlank()) base else base.filter { it.name.contains(q, ignoreCase = true) }
                showLiveGrid(filtered.take(250))
            }
        }
    }

    private fun loadFilteredLive(filterMode: String) {
        currentSubTab = "live"
        currentFilterMode = filterMode
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            XtreamApi.loadLive(server, user, pass)
            val (cats, channels) = if (filterMode == "novelas") {
                XtreamApi.filterLiveByMode("novelas")
            } else {
                val kidsCats = XtreamApi.liveCategories.filter { XtreamApi.isKidsCategory(it.category_name) }
                val catIds = kidsCats.map { it.category_id }.toSet()
                val chs = XtreamApi.liveChannels.filter {
                    !XtreamApi.isAdultCategory(it.name) && (catIds.contains(it.category_id) || XtreamApi.isKidsCategory(it.name))
                }
                (listOf(XtreamCategory("", "Todos Infantis")) + kidsCats) to chs
            }

            allLiveBase = channels
            val favIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_LIVE)
            val favCount = allLiveBase.count { favIds.contains(it.stream_id) }

            val firstAll = cats.firstOrNull() ?: XtreamCategory("", "Todos")
            val entries = mutableListOf<Pair<String, String>>()
            entries.add("" to "${firstAll.category_name} (${allLiveBase.size})")
            entries.add(CAT_FAVORITES to "⭐ Favoritos ($favCount)")
            for (c in cats.drop(1)) {
                val cnt = allLiveBase.count { it.category_id == c.category_id }
                entries.add(c.category_id to "${c.category_name} ($cnt)")
            }

            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(entries.map { it.second }) { idx ->
                val cid = entries[idx].first
                selectedCatId = cid
                val fIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_LIVE)
                catLive = when (cid) {
                    CAT_FAVORITES -> allLiveBase.filter { fIds.contains(it.stream_id) }
                    "" -> allLiveBase
                    else -> allLiveBase.filter { it.category_id == cid }
                }
                applySearch()
            }
            selectedCatId = ""
            catLive = allLiveBase
            applySearch()
        }
    }

    private fun showLiveGrid(channels: List<LiveChannel>) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        val items = channels.map { HomeActivity.Highlight(it.name, it.stream_icon, false, it.stream_id, "m3u8") }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(items) { item ->
            XtreamApi.activeLivePlaylist = channels
            val idx = channels.indexOfFirst { it.stream_id == item.id }.let { if (it >= 0) it else 0 }
            val url = XtreamApi.liveStreamUrl(server, user, pass, item.id)
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra("url", url)
                    .putExtra("title", item.title)
                    .putExtra("mode", "live")
                    .putExtra("channel_index", idx)
            )
        }
    }

    private fun loadMovies(filterMode: String) {
        currentSubTab = "movies"
        currentFilterMode = filterMode
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            XtreamApi.loadVod(server, user, pass)
            val adultCatIds = XtreamApi.vodCategories.filter { XtreamApi.isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
            val allSafe = XtreamApi.vodItems.filter { !adultCatIds.contains(it.category_id) && !XtreamApi.isAdultCategory(it.name) }
            val catMap = XtreamApi.vodCategories.associateBy { it.category_id }

            allNonAdultMovies = when (filterMode) {
                "kids" -> allSafe.filter { XtreamApi.isKidsCategory(catMap[it.category_id]?.category_name.orEmpty()) || XtreamApi.isKidsCategory(it.name) }
                "novelas" -> allSafe.filter { XtreamApi.isNovelaMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name) }
                else -> allSafe
            }

            val rawCats = when (filterMode) {
                "kids" -> XtreamApi.vodCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isKidsCategory(it.category_name) }
                "novelas" -> XtreamApi.vodCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isNovelaMatch(it.category_name) }
                else -> XtreamApi.sortCategoriesAdultLast(XtreamApi.vodCategories)
            }

            val favIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_VOD)
            val favPool = if (filterMode == "all") XtreamApi.vodItems else allNonAdultMovies
            val favCount = favPool.count { favIds.contains(it.stream_id) }

            val allTitle = when (filterMode) {
                "kids" -> "Todos Filmes Kids"
                "novelas" -> "Todas Novelas VOD"
                else -> "Todos os Filmes"
            }

            val entries = mutableListOf<Pair<String, String>>()
            entries.add("" to "$allTitle (${allNonAdultMovies.size})")
            entries.add(CAT_FAVORITES to "⭐ Favoritos ($favCount)")
            for (c in rawCats) {
                val cnt = XtreamApi.vodItems.count { it.category_id == c.category_id }
                entries.add(c.category_id to "${c.category_name} ($cnt)")
            }

            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(entries.map { it.second }) { idx ->
                val cid = entries[idx].first
                selectedCatId = cid
                val fIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_VOD)
                catMovies = when (cid) {
                    CAT_FAVORITES -> favPool.filter { fIds.contains(it.stream_id) }
                    "" -> allNonAdultMovies
                    else -> XtreamApi.vodItems.filter { it.category_id == cid }
                }
                applySearch()
            }
            selectedCatId = ""
            catMovies = allNonAdultMovies
            applySearch()
        }
    }

    private fun showMovieGrid(movies: List<VodItem>) {
        val items = movies.map { HomeActivity.Highlight(it.name, it.stream_icon, false, it.stream_id, it.container_extension) }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(items) { item ->
            startActivity(
                Intent(this, MovieDetailActivity::class.java)
                    .putExtra("vod_id", item.id)
                    .putExtra("title", item.title)
                    .putExtra("cover", item.poster)
                    .putExtra("ext", item.ext)
            )
        }
    }

    private fun loadSeries(filterMode: String) {
        currentSubTab = "series"
        currentFilterMode = filterMode
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            XtreamApi.loadSeries(server, user, pass)
            val adultCatIds = XtreamApi.seriesCategories.filter { XtreamApi.isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
            val allSafe = XtreamApi.seriesItems.filter { !adultCatIds.contains(it.category_id) && !XtreamApi.isAdultCategory(it.name) }
            val catMap = XtreamApi.seriesCategories.associateBy { it.category_id }

            allNonAdultSeries = when (filterMode) {
                "kids" -> allSafe.filter { XtreamApi.isKidsCategory(catMap[it.category_id]?.category_name.orEmpty()) || XtreamApi.isKidsCategory(it.name) }
                "novelas" -> allSafe.filter { XtreamApi.isNovelaMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name) }
                else -> allSafe
            }

            val rawCats = when (filterMode) {
                "kids" -> XtreamApi.seriesCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isKidsCategory(it.category_name) }
                "novelas" -> XtreamApi.seriesCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isNovelaMatch(it.category_name) }
                else -> XtreamApi.sortCategoriesAdultLast(XtreamApi.seriesCategories)
            }

            val favIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_SERIES)
            val favPool = if (filterMode == "all") XtreamApi.seriesItems else allNonAdultSeries
            val favCount = favPool.count { favIds.contains(it.series_id) }

            val allTitle = when (filterMode) {
                "kids" -> "Todas Séries Kids"
                "novelas" -> "Todas as Novelas"
                else -> "Todas as Séries"
            }

            val entries = mutableListOf<Pair<String, String>>()
            entries.add("" to "$allTitle (${allNonAdultSeries.size})")
            entries.add(CAT_FAVORITES to "⭐ Favoritos ($favCount)")
            for (c in rawCats) {
                val cnt = XtreamApi.seriesItems.count { it.category_id == c.category_id }
                entries.add(c.category_id to "${c.category_name} ($cnt)")
            }

            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(entries.map { it.second }) { idx ->
                val cid = entries[idx].first
                selectedCatId = cid
                val fIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_SERIES)
                catSeries = when (cid) {
                    CAT_FAVORITES -> favPool.filter { fIds.contains(it.series_id) }
                    "" -> allNonAdultSeries
                    else -> XtreamApi.seriesItems.filter { it.category_id == cid }
                }
                applySearch()
            }
            selectedCatId = ""
            catSeries = allNonAdultSeries
            applySearch()
        }
    }

    private fun showSeriesGrid(series: List<SeriesItem>) {
        val items = series.map { HomeActivity.Highlight(it.name, it.cover, true, it.series_id, "mp4") }
        val plotById = series.associate { it.series_id to it.plot }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(items) { item ->
            startActivity(
                Intent(this, SeriesDetailActivity::class.java)
                    .putExtra("series_id", item.id)
                    .putExtra("title", item.title)
                    .putExtra("cover", item.poster)
                    .putExtra("plot", plotById[item.id].orEmpty())
            )
        }
    }

    override fun onResume() {
        super.onResume()
        // Atualiza contadores de Favoritos ao retornar da tela de Detalhes
        if (currentSubTab == "movies" && XtreamApi.vodItems.isNotEmpty()) {
            loadMovies(currentFilterMode)
        } else if (currentSubTab == "series" && XtreamApi.seriesItems.isNotEmpty()) {
            loadSeries(currentFilterMode)
        }
    }
}
