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
                loadMovies(kidsOnly = false)
            }
            "series" -> {
                binding.vodHeader.text = "Séries"
                loadSeries(kidsOnly = false)
            }
            "kids" -> {
                binding.vodHeader.text = "Kids"
                binding.kidsTabs.visibility = View.VISIBLE
                binding.tabKidsLive.setOnClickListener { loadKidsLive() }
                binding.tabKidsMovies.setOnClickListener { loadMovies(kidsOnly = true) }
                binding.tabKidsSeries.setOnClickListener { loadSeries(kidsOnly = true) }
                loadKidsLive()
            }
        }
    }

    private fun loadKidsLive() {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        lifecycleScope.launch {
            XtreamApi.loadLive(server, user, pass)
            val kidsCats = XtreamApi.liveCategories.filter { XtreamApi.isKidsCategory(it.category_name) }
            val catIds = kidsCats.map { it.category_id }.toSet()
            val channels = XtreamApi.liveChannels.filter { catIds.contains(it.category_id) || XtreamApi.isKidsCategory(it.name) }
            binding.recyclerVodCategories.adapter = LiveTvActivity.SimpleRowAdapter(kidsCats.map { it.category_name }) { idx ->
                val cid = kidsCats[idx].category_id
                showLiveGrid(channels.filter { it.category_id == cid })
            }
            showLiveGrid(channels)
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

    private fun loadMovies(kidsOnly: Boolean) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        lifecycleScope.launch {
            XtreamApi.loadVod(server, user, pass)
            val cats = if (kidsOnly) {
                XtreamApi.vodCategories.filter { XtreamApi.isKidsCategory(it.category_name) }
            } else {
                listOf(XtreamCategory("", "Todos os Filmes")) + XtreamApi.vodCategories
            }
            val catIds = cats.map { it.category_id }.toSet()
            val baseList = if (kidsOnly) {
                XtreamApi.vodItems.filter { catIds.contains(it.category_id) || XtreamApi.isKidsCategory(it.name) }
            } else XtreamApi.vodItems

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

    private fun loadSeries(kidsOnly: Boolean) {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        lifecycleScope.launch {
            XtreamApi.loadSeries(server, user, pass)
            val cats = if (kidsOnly) {
                XtreamApi.seriesCategories.filter { XtreamApi.isKidsCategory(it.category_name) }
            } else {
                listOf(XtreamCategory("", "Todas as Séries")) + XtreamApi.seriesCategories
            }
            val catIds = cats.map { it.category_id }.toSet()
            val baseList = if (kidsOnly) {
                XtreamApi.seriesItems.filter { catIds.contains(it.category_id) || XtreamApi.isKidsCategory(it.name) }
            } else XtreamApi.seriesItems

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
