package com.vortexmax.app.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.LiveChannel
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.SeriesItem
import com.vortexmax.app.data.WatchProgressManager
import com.vortexmax.app.data.VodItem
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.data.XtreamCategory
import com.vortexmax.app.databinding.ActivityVodBinding
import kotlinx.coroutines.launch

class VodActivity : AppCompatActivity() {
    private lateinit var binding: ActivityVodBinding

    private var currentMode: String = "movies"
    private var currentSubTab: String = "movies"
    private var currentFilterMode: String = "all"

    private var catMovies: List<VodItem> = emptyList()
    private var catSeries: List<SeriesItem> = emptyList()
    private var catLive: List<LiveChannel> = emptyList()
    private var selectedCatId: String = ""
    private var selectedCatPos: Int = 0
    private var initialFocusApplied = false
    private var lastOpenedGridPos: Int? = null

    private var allNonAdultMovies: List<VodItem> = emptyList()
    private var allNonAdultSeries: List<SeriesItem> = emptyList()
    private var allLiveBase: List<LiveChannel> = emptyList()

    companion object {
        const val CAT_FAVORITES = "__FAV__"
        const val CAT_CONTINUE = "__CONTINUE__"
        const val CAT_RELEASES = "__RELEASES__"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVodBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recyclerVodCategories.layoutManager = LinearLayoutManager(this)
        applyResponsiveLayout()
        setupActionButtons()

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
                binding.tabKidsLive.setOnClickListener {
                    highlightSubTab("live")
                    loadFilteredLive("kids")
                }
                binding.tabKidsMovies.setOnClickListener {
                    highlightSubTab("movies")
                    loadMovies(filterMode = "kids")
                }
                binding.tabKidsSeries.setOnClickListener {
                    highlightSubTab("series")
                    loadSeries(filterMode = "kids")
                }
                highlightSubTab("live")
                loadFilteredLive("kids")
            }
            "novelas" -> {
                binding.vodHeader.text = "Novelas"
                binding.kidsTabs.visibility = View.VISIBLE
                binding.tabKidsSeries.text = "Novelas (Séries)"
                binding.tabKidsMovies.text = "Novelas (VOD)"
                binding.tabKidsLive.text = "Canais de Novela"
                binding.tabKidsSeries.setOnClickListener {
                    highlightSubTab("series")
                    loadSeries(filterMode = "novelas")
                }
                binding.tabKidsMovies.setOnClickListener {
                    highlightSubTab("movies")
                    loadMovies(filterMode = "novelas")
                }
                binding.tabKidsLive.setOnClickListener {
                    highlightSubTab("live")
                    loadFilteredLive("novelas")
                }
                highlightSubTab("series")
                loadSeries(filterMode = "novelas")
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
    }

    private fun applyResponsiveLayout() {
        val wDp = resources.configuration.screenWidthDp
        val d = resources.displayMetrics.density
        val span = when {
            wDp >= 900 -> 5
            wDp >= 650 -> 4
            wDp >= 480 -> 3
            else -> 2
        }
        binding.recyclerVodGrid.layoutManager = GridLayoutManager(this, span)

        if (wDp < 620) {
            binding.vodBodyContainer.orientation = LinearLayout.VERTICAL
            binding.recyclerVodCategories.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (125 * d).toInt()
            ).apply { bottomMargin = (8 * d).toInt() }
            binding.recyclerVodGrid.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        } else {
            binding.vodBodyContainer.orientation = LinearLayout.HORIZONTAL
            binding.recyclerVodCategories.layoutParams = LinearLayout.LayoutParams(
                (255 * d).toInt(), LinearLayout.LayoutParams.MATCH_PARENT
            ).apply { marginEnd = (12 * d).toInt() }
            binding.recyclerVodGrid.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f
            )
        }
    }

    private fun setupActionButtons() {
        TvUiHelpers.applyActionButtonFocus(binding.btnVodSearch, "#0284C7", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnVodClearSearch, "#1E293B", "#EF4444", "#94A3B8")
        TvUiHelpers.applyActionButtonFocus(binding.btnVodBack, "#1E293B", "#0EA5E9", "#64748B")
        TvUiHelpers.applyActionButtonFocus(binding.btnVodHome, "#0369A1", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.tabKidsLive, "#16294B", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.tabKidsMovies, "#16294B", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.tabKidsSeries, "#16294B", "#0EA5E9", "#38BDF8")
    }

    private fun highlightSubTab(tab: String) {
        binding.tabKidsLive.isSelected = tab == "live"
        binding.tabKidsMovies.isSelected = tab == "movies"
        binding.tabKidsSeries.isSelected = tab == "series"
    }

    private fun focusCategoryZeroIfNeeded() {
        if (!initialFocusApplied) {
            initialFocusApplied = true
            binding.recyclerVodCategories.post {
                binding.recyclerVodCategories.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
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

    private fun focusGridItem(pos: Int) {
        val adapter = binding.recyclerVodGrid.adapter
        val count = adapter?.itemCount ?: 0
        if (count <= 0) {
            binding.recyclerVodCategories.post {
                val safeCat = selectedCatPos.coerceAtLeast(0)
                binding.recyclerVodCategories.findViewHolderForAdapterPosition(safeCat)?.itemView?.requestFocus()
                    ?: binding.recyclerVodCategories.requestFocus()
            }
            return
        }
        val target = pos.coerceIn(0, count - 1)
        binding.recyclerVodGrid.post {
            binding.recyclerVodGrid.scrollToPosition(target)
            binding.recyclerVodGrid.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                ?: binding.recyclerVodGrid.requestFocus()
        }
    }

    private fun applySearch(restoreGridPos: Int? = null) {
        val q = binding.vodSearchInput.text?.toString()?.trim().orEmpty()
        when (currentSubTab) {
            "movies" -> {
                // Pesquisa em TODAS as categorias da pasta Filmes
                val base = if (q.isNotBlank()) allNonAdultMovies else catMovies
                val filtered = if (q.isBlank()) base else base.filter { it.name.contains(q, ignoreCase = true) }
                showMovieGrid(filtered.take(250), restoreGridPos)
            }
            "series" -> {
                // Pesquisa em TODAS as categorias da pasta Séries
                val base = if (q.isNotBlank()) allNonAdultSeries else catSeries
                val filtered = if (q.isBlank()) base else base.filter { it.name.contains(q, ignoreCase = true) }
                showSeriesGrid(filtered.take(250), restoreGridPos)
            }
            "live" -> {
                val base = if (q.isNotBlank()) allLiveBase else catLive
                val filtered = if (q.isBlank()) base else base.filter { it.name.contains(q, ignoreCase = true) }
                showLiveGrid(filtered.take(250), restoreGridPos)
            }
        }
    }

    private fun loadFilteredLive(filterMode: String, keepSelection: Boolean = false, restoreGridPos: Int? = null) {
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

            if (!keepSelection) {
                selectedCatPos = 0
                selectedCatId = ""
            } else {
                selectedCatPos = selectedCatPos.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
            }

            fun pickLiveCategory(idx: Int) {
                selectedCatPos = idx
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

            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(
                items = entries.map { it.second },
                selectedIndex = selectedCatPos,
                onDpadRight = { idx ->
                    if (selectedCatPos != idx) pickLiveCategory(idx)
                    focusGridItem(0)
                }
            ) { idx ->
                pickLiveCategory(idx)
            }

            catLive = when (selectedCatId) {
                CAT_FAVORITES -> allLiveBase.filter { favIds.contains(it.stream_id) }
                "" -> allLiveBase
                else -> allLiveBase.filter { it.category_id == selectedCatId }
            }
            applySearch(restoreGridPos)
            focusCategoryZeroIfNeeded()
        }
    }

    private fun showLiveGrid(channels: List<LiveChannel>, restoreGridPos: Int? = null) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        val favIds = FavoritesManager.getIds(this, FavoritesManager.TYPE_LIVE)
        val items = channels.map {
            val prefix = if (favIds.contains(it.stream_id)) "★ " else ""
            HomeActivity.Highlight("$prefix${it.name}", it.stream_icon, false, it.stream_id, "m3u8")
        }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(
            items = items,
            onLongPress = { item ->
                val gridPos = items.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                val nowFav = FavoritesManager.toggle(this, FavoritesManager.TYPE_LIVE, item.id)
                Toast.makeText(
                    this,
                    if (nowFav) "⭐ Adicionado aos Favoritos!" else "Removido dos Favoritos.",
                    Toast.LENGTH_SHORT
                ).show()
                loadFilteredLive(currentFilterMode, keepSelection = true, restoreGridPos = gridPos)
            }
        ) { item ->
            lastOpenedGridPos = items.indexOfFirst { it.id == item.id }.takeIf { it >= 0 }
            XtreamApi.activeLivePlaylist = channels
            val idx = channels.indexOfFirst { it.stream_id == item.id }.let { if (it >= 0) it else 0 }
            val url = XtreamApi.liveStreamUrl(server, user, pass, item.id)
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra("url", url)
                    .putExtra("title", item.title.removePrefix("★ "))
                    .putExtra("mode", "live")
                    .putExtra("channel_index", idx)
            )
        }
        if (restoreGridPos != null) {
            focusGridItem(restoreGridPos)
        }
    }

    private fun loadMovies(filterMode: String, keepSelection: Boolean = false, restoreGridPos: Int? = null) {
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
                "kids" -> {
                    val strictKids = allSafe.filter {
                        XtreamApi.isKidsMoviesMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name)
                    }
                    strictKids.ifEmpty {
                        allSafe.filter { XtreamApi.isKidsCategory(catMap[it.category_id]?.category_name.orEmpty()) || XtreamApi.isKidsCategory(it.name) }
                    }
                }
                "novelas" -> allSafe.filter { XtreamApi.isNovelaMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name) }
                else -> allSafe
            }

            val rawCats = when (filterMode) {
                "kids" -> {
                    val strictCats = XtreamApi.vodCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isKidsMoviesMatch(it.category_name) }
                    strictCats.ifEmpty { XtreamApi.vodCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isKidsCategory(it.category_name) } }
                }
                "novelas" -> XtreamApi.vodCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isNovelaMatch(it.category_name) }
                else -> XtreamApi.sortVodCategoriesCustomOrder(XtreamApi.vodCategories)
            }

            val favIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_VOD)
            val favPool = if (filterMode == "all") XtreamApi.vodItems else allNonAdultMovies
            val favCount = favPool.count { favIds.contains(it.stream_id) }

            val continueItems = WatchProgressManager.getContinueWatching(this@VodActivity, isSeries = false)
            val continueMap = allNonAdultMovies.associateBy { it.stream_id }
            val continueMovies = continueItems.mapNotNull { prog ->
                continueMap[prog.contentId] ?: VodItem(prog.contentId, prog.title, prog.cover, "", "", prog.ext)
            }

            val releaseMovies = if (filterMode == "all") XtreamApi.filterReleaseMovies(allNonAdultMovies, catMap) else emptyList()

            val allTitle = when (filterMode) {
                "kids" -> "Infantil e Animação"
                "novelas" -> "Todas Novelas & Doramas"
                else -> "Todos os Filmes"
            }

            val entries = mutableListOf<Pair<String, String>>()
            entries.add("" to "$allTitle (${allNonAdultMovies.size})")
            entries.add(CAT_FAVORITES to "⭐ Favoritos ($favCount)")
            entries.add(CAT_CONTINUE to "⏱ Continuar Assistindo (${continueMovies.size})")
            if (filterMode == "all") {
                entries.add(CAT_RELEASES to "🆕 Lançamentos (${releaseMovies.size})")
            }
            for (c in rawCats) {
                val cnt = if (filterMode == "all") {
                    XtreamApi.vodItems.count { it.category_id == c.category_id }
                } else {
                    allNonAdultMovies.count { it.category_id == c.category_id }
                }
                entries.add(c.category_id to "${c.category_name} ($cnt)")
            }

            if (!keepSelection) {
                selectedCatPos = 0
                selectedCatId = ""
            } else {
                selectedCatPos = selectedCatPos.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
            }

            fun pickMovieCategory(idx: Int) {
                selectedCatPos = idx
                val cid = entries[idx].first
                selectedCatId = cid
                val fIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_VOD)
                catMovies = when (cid) {
                    CAT_FAVORITES -> favPool.filter { fIds.contains(it.stream_id) }
                    CAT_CONTINUE -> {
                        val latest = WatchProgressManager.getContinueWatching(this@VodActivity, isSeries = false)
                        latest.mapNotNull { p -> continueMap[p.contentId] ?: VodItem(p.contentId, p.title, p.cover, "", "", p.ext) }
                    }
                    CAT_RELEASES -> releaseMovies
                    "" -> allNonAdultMovies
                    else -> if (filterMode == "all") XtreamApi.vodItems.filter { it.category_id == cid } else allNonAdultMovies.filter { it.category_id == cid }
                }
                applySearch()
            }

            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(
                items = entries.map { it.second },
                selectedIndex = selectedCatPos,
                onDpadRight = { idx ->
                    if (selectedCatPos != idx) pickMovieCategory(idx)
                    focusGridItem(0)
                }
            ) { idx ->
                pickMovieCategory(idx)
            }

            catMovies = when (selectedCatId) {
                CAT_FAVORITES -> favPool.filter { favIds.contains(it.stream_id) }
                CAT_CONTINUE -> continueMovies
                CAT_RELEASES -> releaseMovies
                "" -> allNonAdultMovies
                else -> if (filterMode == "all") XtreamApi.vodItems.filter { it.category_id == selectedCatId } else allNonAdultMovies.filter { it.category_id == selectedCatId }
            }
            applySearch(restoreGridPos)
            focusCategoryZeroIfNeeded()
        }
    }

    private fun showMovieGrid(movies: List<VodItem>, restoreGridPos: Int? = null) {
        val favIds = FavoritesManager.getIds(this, FavoritesManager.TYPE_VOD)
        val items = movies.map {
            val prefix = if (favIds.contains(it.stream_id)) "★ " else ""
            val safeName: String = (it.name as String?) ?: "Filme"
            val safePoster: String = (it.stream_icon as String?) ?: ""
            val safeExt: String = ((it.container_extension as String?) ?: "mp4").ifBlank { "mp4" }
            HomeActivity.Highlight("$prefix$safeName", safePoster, false, it.stream_id, safeExt)
        }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(
            items = items,
            onLongPress = { item ->
                val gridPos = items.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                val nowFav = FavoritesManager.toggle(this, FavoritesManager.TYPE_VOD, item.id)
                Toast.makeText(
                    this,
                    if (nowFav) "⭐ Adicionado aos Favoritos!" else "Removido dos Favoritos.",
                    Toast.LENGTH_SHORT
                ).show()
                loadMovies(currentFilterMode, keepSelection = true, restoreGridPos = gridPos)
            }
        ) { item ->
            lastOpenedGridPos = items.indexOfFirst { it.id == item.id }.takeIf { it >= 0 }
            startActivity(
                Intent(this, MovieDetailActivity::class.java)
                    .putExtra("vod_id", item.id)
                    .putExtra("title", item.title.removePrefix("★ "))
                    .putExtra("cover", item.poster)
                    .putExtra("ext", item.ext)
            )
        }
        if (restoreGridPos != null) {
            focusGridItem(restoreGridPos)
        }
    }

    private fun loadSeries(filterMode: String, keepSelection: Boolean = false, restoreGridPos: Int? = null) {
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
                "kids" -> {
                    val strictAnimeAnim = allSafe.filter {
                        XtreamApi.isKidsSeriesMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name)
                    }
                    strictAnimeAnim.ifEmpty {
                        allSafe.filter { XtreamApi.isKidsCategory(catMap[it.category_id]?.category_name.orEmpty()) || XtreamApi.isKidsCategory(it.name) }
                    }
                }
                "novelas" -> allSafe.filter { XtreamApi.isNovelaMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name) }
                else -> allSafe
            }

            val rawCats = when (filterMode) {
                "kids" -> {
                    val strictCats = XtreamApi.seriesCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isKidsSeriesMatch(it.category_name) }
                    strictCats.ifEmpty { XtreamApi.seriesCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isKidsCategory(it.category_name) } }
                }
                "novelas" -> XtreamApi.seriesCategories.filter { !adultCatIds.contains(it.category_id) && XtreamApi.isNovelaMatch(it.category_name) }
                else -> XtreamApi.sortSeriesCategoriesCustomOrder(XtreamApi.seriesCategories)
            }

            val favIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_SERIES)
            val favPool = if (filterMode == "all") XtreamApi.seriesItems else allNonAdultSeries
            val favCount = favPool.count { favIds.contains(it.series_id) }

            val continueItems = WatchProgressManager.getContinueWatching(this@VodActivity, isSeries = true)
            val continueMap = allNonAdultSeries.associateBy { it.series_id }
            val continueSeries = continueItems.mapNotNull { prog ->
                continueMap[prog.contentId] ?: SeriesItem(prog.contentId, prog.title, prog.cover)
            }

            val releaseSeries = if (filterMode == "all") XtreamApi.filterReleaseSeries(allNonAdultSeries, catMap) else emptyList()

            val allTitle = when (filterMode) {
                "kids" -> "Animes e Animação"
                "novelas" -> "Todas Novelas, Doramas & Shorts"
                else -> "Todas as Séries"
            }

            val entries = mutableListOf<Pair<String, String>>()
            entries.add("" to "$allTitle (${allNonAdultSeries.size})")
            entries.add(CAT_FAVORITES to "⭐ Favoritos ($favCount)")
            entries.add(CAT_CONTINUE to "⏱ Continuar Assistindo (${continueSeries.size})")
            if (filterMode == "all") {
                entries.add(CAT_RELEASES to "🆕 Lançamentos (${releaseSeries.size})")
            }
            for (c in rawCats) {
                val cnt = if (filterMode == "all") {
                    XtreamApi.seriesItems.count { it.category_id == c.category_id }
                } else {
                    allNonAdultSeries.count { it.category_id == c.category_id }
                }
                entries.add(c.category_id to "${c.category_name} ($cnt)")
            }

            if (!keepSelection) {
                selectedCatPos = 0
                selectedCatId = ""
            } else {
                selectedCatPos = selectedCatPos.coerceIn(0, (entries.size - 1).coerceAtLeast(0))
            }

            fun pickSeriesCategory(idx: Int) {
                selectedCatPos = idx
                val cid = entries[idx].first
                selectedCatId = cid
                val fIds = FavoritesManager.getIds(this@VodActivity, FavoritesManager.TYPE_SERIES)
                catSeries = when (cid) {
                    CAT_FAVORITES -> favPool.filter { fIds.contains(it.series_id) }
                    CAT_CONTINUE -> {
                        val latest = WatchProgressManager.getContinueWatching(this@VodActivity, isSeries = true)
                        latest.mapNotNull { p -> continueMap[p.contentId] ?: SeriesItem(p.contentId, p.title, p.cover) }
                    }
                    CAT_RELEASES -> releaseSeries
                    "" -> allNonAdultSeries
                    else -> if (filterMode == "all") XtreamApi.seriesItems.filter { it.category_id == cid } else allNonAdultSeries.filter { it.category_id == cid }
                }
                applySearch()
            }

            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(
                items = entries.map { it.second },
                selectedIndex = selectedCatPos,
                onDpadRight = { idx ->
                    if (selectedCatPos != idx) pickSeriesCategory(idx)
                    focusGridItem(0)
                }
            ) { idx ->
                pickSeriesCategory(idx)
            }

            catSeries = when (selectedCatId) {
                CAT_FAVORITES -> favPool.filter { favIds.contains(it.series_id) }
                CAT_CONTINUE -> continueSeries
                CAT_RELEASES -> releaseSeries
                "" -> allNonAdultSeries
                else -> if (filterMode == "all") XtreamApi.seriesItems.filter { it.category_id == selectedCatId } else allNonAdultSeries.filter { it.category_id == selectedCatId }
            }
            applySearch(restoreGridPos)
            focusCategoryZeroIfNeeded()
        }
    }

    private fun showSeriesGrid(series: List<SeriesItem>, restoreGridPos: Int? = null) {
        val favIds = FavoritesManager.getIds(this, FavoritesManager.TYPE_SERIES)
        val items = series.map {
            val prefix = if (favIds.contains(it.series_id)) "★ " else ""
            val safeName: String = (it.name as String?) ?: "Série"
            val safeCover: String = (it.cover as String?) ?: ""
            HomeActivity.Highlight("$prefix$safeName", safeCover, true, it.series_id, "mp4")
        }
        val plotById = series.associate { it.series_id to ((it.plot as String?) ?: "") }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(
            items = items,
            onLongPress = { item ->
                val gridPos = items.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
                val nowFav = FavoritesManager.toggle(this, FavoritesManager.TYPE_SERIES, item.id)
                Toast.makeText(
                    this,
                    if (nowFav) "⭐ Série adicionada aos Favoritos!" else "Série removida dos Favoritos.",
                    Toast.LENGTH_SHORT
                ).show()
                loadSeries(currentFilterMode, keepSelection = true, restoreGridPos = gridPos)
            }
        ) { item ->
            lastOpenedGridPos = items.indexOfFirst { it.id == item.id }.takeIf { it >= 0 }
            startActivity(
                Intent(this, SeriesDetailActivity::class.java)
                    .putExtra("series_id", item.id)
                    .putExtra("title", item.title.removePrefix("★ "))
                    .putExtra("cover", item.poster)
                    .putExtra("plot", plotById[item.id].orEmpty())
            )
        }
        if (restoreGridPos != null) {
            focusGridItem(restoreGridPos)
        }
    }

    override fun onResume() {
        super.onResume()
        val restorePos = lastOpenedGridPos
        lastOpenedGridPos = null
        if (currentSubTab == "movies" && XtreamApi.vodItems.isNotEmpty()) {
            loadMovies(currentFilterMode, keepSelection = true, restoreGridPos = restorePos)
        } else if (currentSubTab == "series" && XtreamApi.seriesItems.isNotEmpty()) {
            loadSeries(currentFilterMode, keepSelection = true, restoreGridPos = restorePos)
        } else if (currentSubTab == "live" && XtreamApi.liveChannels.isNotEmpty()) {
            loadFilteredLive(currentFilterMode, keepSelection = true, restoreGridPos = restorePos)
        }
    }
}
