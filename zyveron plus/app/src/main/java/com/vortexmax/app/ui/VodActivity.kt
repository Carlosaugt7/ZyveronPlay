package com.vortexmax.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.data.XtreamCategory
import com.vortexmax.app.databinding.ActivityVodBinding
import kotlinx.coroutines.launch

class VodActivity : AppCompatActivity() {
    private lateinit var binding: ActivityVodBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVodBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recyclerVodCategories.layoutManager = LinearLayoutManager(this)
        binding.recyclerVodGrid.layoutManager = GridLayoutManager(this, 5)

        val mode = intent.getStringExtra("mode") ?: "movies"
        when (mode) {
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
                binding.tabKidsMovies.text = "Novelas (Filmes/VOD)"
                binding.tabKidsLive.text = "Canais de Novela"
                binding.tabKidsSeries.setOnClickListener { loadSeries(filterMode = "novelas") }
                binding.tabKidsMovies.setOnClickListener { loadMovies(filterMode = "novelas") }
                binding.tabKidsLive.setOnClickListener { loadFilteredLive("novelas") }
                loadSeries(filterMode = "novelas")
            }
        }
    }

    private fun loadFilteredLive(filterMode: String) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        lifecycleScope.launch {
            XtreamApi.loadLive(server, user, pass)
            if (filterMode == "novelas") {
                val (cats, channels) = XtreamApi.filterLiveByMode("novelas")
                binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(cats.map { it.category_name }) { idx ->
                    val cid = cats[idx].category_id
                    val list = if (cid.isBlank()) channels else channels.filter { it.category_id == cid }
                    showLiveGrid(list)
                }
                showLiveGrid(channels)
            } else {
                val kidsCats = XtreamApi.liveCategories.filter { XtreamApi.isKidsCategory(it.category_name) }
                val catIds = kidsCats.map { it.category_id }.toSet()
                val channels = XtreamApi.liveChannels.filter { catIds.contains(it.category_id) || XtreamApi.isKidsCategory(it.name) }
                val catsWithAll = listOf(XtreamCategory("", "Todos Infantis")) + kidsCats
                binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(catsWithAll.map { it.category_name }) { idx ->
                    val cid = catsWithAll[idx].category_id
                    val list = if (cid.isBlank()) channels else channels.filter { it.category_id == cid }
                    showLiveGrid(list)
                }
                showLiveGrid(channels)
            }
        }
    }

    private fun showLiveGrid(channels: List<com.vortexmax.app.data.LiveChannel>) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        val items = channels.map { HomeActivity.Highlight(it.name, it.stream_icon, false, it.stream_id, "m3u8") }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(items) { item ->
            val url = XtreamApi.liveStreamUrl(server, user, pass, item.id)
            startActivity(Intent(this, PlayerActivity::class.java).putExtra("url", url).putExtra("title", item.title))
        }
    }

    private fun loadMovies(filterMode: String) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        lifecycleScope.launch {
            XtreamApi.loadVod(server, user, pass)
            val blockedIds = XtreamApi.vodCategories.filter { XtreamApi.isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
            val safeCats = XtreamApi.vodCategories.filter { !blockedIds.contains(it.category_id) }
            val safeItems = XtreamApi.vodItems.filter { !blockedIds.contains(it.category_id) && !XtreamApi.isAdultCategory(it.name) }
            val catMap = safeCats.associateBy { it.category_id }

            val baseList = when (filterMode) {
                "kids" -> safeItems.filter { XtreamApi.isKidsCategory(catMap[it.category_id]?.category_name.orEmpty()) || XtreamApi.isKidsCategory(it.name) }
                "novelas" -> safeItems.filter { XtreamApi.isNovelaMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name) }
                else -> safeItems
            }
            val activeIds = baseList.map { it.category_id }.toSet()
            val cats = when (filterMode) {
                "kids" -> listOf(XtreamCategory("", "Todos Filmes Kids")) + safeCats.filter { activeIds.contains(it.category_id) || XtreamApi.isKidsCategory(it.category_name) }
                "novelas" -> listOf(XtreamCategory("", "Todas Novelas VOD")) + safeCats.filter { activeIds.contains(it.category_id) || XtreamApi.isNovelaMatch(it.category_name) }
                else -> listOf(XtreamCategory("", "Todos os Filmes")) + safeCats
            }

            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(cats.map { it.category_name }) { idx ->
                val cid = cats[idx].category_id
                val list = if (cid.isBlank()) baseList else baseList.filter { it.category_id == cid }
                showMovieGrid(list)
            }
            showMovieGrid(baseList.take(250))
        }
    }

    private fun showMovieGrid(movies: List<com.vortexmax.app.data.VodItem>) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        val items = movies.map { HomeActivity.Highlight(it.name, it.stream_icon, false, it.stream_id, it.container_extension) }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(items) { item ->
            val url = XtreamApi.vodStreamUrl(server, user, pass, item.id, item.ext)
            startActivity(Intent(this, PlayerActivity::class.java).putExtra("url", url).putExtra("title", item.title))
        }
    }

    private fun loadSeries(filterMode: String) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        lifecycleScope.launch {
            XtreamApi.loadSeries(server, user, pass)
            val blockedIds = XtreamApi.seriesCategories.filter { XtreamApi.isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
            val safeCats = XtreamApi.seriesCategories.filter { !blockedIds.contains(it.category_id) }
            val safeItems = XtreamApi.seriesItems.filter { !blockedIds.contains(it.category_id) && !XtreamApi.isAdultCategory(it.name) }
            val catMap = safeCats.associateBy { it.category_id }

            val baseList = when (filterMode) {
                "kids" -> safeItems.filter { XtreamApi.isKidsCategory(catMap[it.category_id]?.category_name.orEmpty()) || XtreamApi.isKidsCategory(it.name) }
                "novelas" -> safeItems.filter { XtreamApi.isNovelaMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name) }
                else -> safeItems
            }
            val activeIds = baseList.map { it.category_id }.toSet()
            val cats = when (filterMode) {
                "kids" -> listOf(XtreamCategory("", "Todas Séries Kids")) + safeCats.filter { activeIds.contains(it.category_id) || XtreamApi.isKidsCategory(it.category_name) }
                "novelas" -> listOf(XtreamCategory("", "Todas as Novelas")) + safeCats.filter { activeIds.contains(it.category_id) || XtreamApi.isNovelaMatch(it.category_name) }
                else -> listOf(XtreamCategory("", "Todas as Séries")) + safeCats
            }

            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(cats.map { it.category_name }) { idx ->
                val cid = cats[idx].category_id
                val list = if (cid.isBlank()) baseList else baseList.filter { it.category_id == cid }
                showSeriesGrid(list)
            }
            showSeriesGrid(baseList.take(250))
        }
    }

    private fun showSeriesGrid(series: List<com.vortexmax.app.data.SeriesItem>) {
        val items = series.map { HomeActivity.Highlight(it.name, it.cover, true, it.series_id, "mp4") }
        binding.recyclerVodGrid.adapter = HomeActivity.HighlightAdapter(items) { item ->
            startActivity(Intent(this, SeriesDetailActivity::class.java).putExtra("series_id", item.id).putExtra("title", item.title))
        }
    }
}
