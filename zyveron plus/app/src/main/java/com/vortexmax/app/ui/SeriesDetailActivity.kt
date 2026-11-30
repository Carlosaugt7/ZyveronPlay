package com.vortexmax.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.vortexmax.app.R
import com.vortexmax.app.data.EpisodeItem
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivitySeriesDetailBinding
import kotlinx.coroutines.launch

class SeriesDetailActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySeriesDetailBinding
    private var seriesId: Int = 0
    private var seriesTitle: String = ""
    private var allEpisodes: List<EpisodeItem> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeriesDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        seriesId = intent.getIntExtra("series_id", 0)
        seriesTitle = intent.getStringExtra("title") ?: "Série"
        val cover = intent.getStringExtra("cover").orEmpty()
        val initialPlot = intent.getStringExtra("plot").orEmpty()

        binding.seriesTitle.text = seriesTitle
        if (cover.isNotBlank()) {
            Glide.with(this).load(cover).placeholder(R.drawable.vortex_logo).into(binding.seriesPoster)
        }

        binding.recyclerSeasons.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.recyclerEpisodes.layoutManager = LinearLayoutManager(this)

        binding.btnSeriesBack.setOnClickListener { finish() }
        binding.btnSeriesHome.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        updateFavButton()
        binding.btnSeriesFavorite.setOnClickListener {
            val nowFav = FavoritesManager.toggle(this, FavoritesManager.TYPE_SERIES, seriesId)
            updateFavButton()
            Toast.makeText(
                this,
                if (nowFav) "⭐ Série adicionada aos Favoritos!" else "Série removida dos Favoritos.",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnSeriesPlayFirst.setOnClickListener {
            if (allEpisodes.isNotEmpty()) {
                openEpisodeAt(0)
            } else {
                Toast.makeText(this, "Aguardando carregamento dos episódios...", Toast.LENGTH_SHORT).show()
            }
        }

        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            val detail = XtreamApi.loadSeriesDetail(server, user, pass, seriesId, seriesTitle, cover, initialPlot)
            seriesTitle = detail.title.ifBlank { seriesTitle }
            binding.seriesTitle.text = seriesTitle
            if (detail.cover.isNotBlank()) {
                Glide.with(this@SeriesDetailActivity).load(detail.cover).placeholder(R.drawable.vortex_logo).into(binding.seriesPoster)
            }
            if (detail.backdrop.isNotBlank()) {
                Glide.with(this@SeriesDetailActivity).load(detail.backdrop).into(binding.seriesBackdrop)
            }

            val metaParts = mutableListOf<String>()
            if (detail.releaseDate.isNotBlank()) metaParts.add(detail.releaseDate.take(4))
            if (detail.rating.isNotBlank() && detail.rating != "0") metaParts.add("⭐ ${detail.rating}")
            if (detail.genre.isNotBlank()) metaParts.add(detail.genre)
            binding.seriesMeta.text = metaParts.joinToString("  •  ")

            binding.seriesSynopsis.text = detail.plot.ifBlank {
                "Sinopse não disponibilizada pelo servidor para esta série."
            }

            allEpisodes = detail.episodes
            if (allEpisodes.isEmpty()) {
                Toast.makeText(this@SeriesDetailActivity, "Nenhum episódio encontrado para esta série.", Toast.LENGTH_SHORT).show()
                return@launch
            }

            val firstEp = allEpisodes.first()
            binding.btnSeriesPlayFirst.text = "▶ Iniciar (T${firstEp.season} · Ep ${firstEp.episode_num})"

            val seasons = allEpisodes.map { it.season }.distinct().sorted()
            binding.recyclerSeasons.adapter = LiveTvActivity.SimpleRowAdapter(
                seasons.map { "Temporada $it (${allEpisodes.count { ep -> ep.season == it }})" }
            ) { sIdx ->
                showEpisodesForSeason(seasons[sIdx])
            }
            showEpisodesForSeason(seasons.first())
            binding.btnSeriesPlayFirst.requestFocus()
        }
    }

    private fun showEpisodesForSeason(season: Int) {
        val seasonEps = allEpisodes.filter { it.season == season }
        binding.recyclerEpisodes.adapter = LiveTvActivity.SimpleRowAdapter(
            seasonEps.map { "T${it.season} · Ep ${it.episode_num} — ${it.title}" }
        ) { idx ->
            val ep = seasonEps[idx]
            val globalIdx = allEpisodes.indexOfFirst { it.id == ep.id }.let { if (it >= 0) it else 0 }
            openEpisodeAt(globalIdx)
        }
    }

    private fun openEpisodeAt(index: Int) {
        if (allEpisodes.isEmpty()) return
        val safeIdx = index.coerceIn(0, allEpisodes.lastIndex)
        val ep = allEpisodes[safeIdx]
        XtreamApi.activeSeriesEpisodes = allEpisodes
        XtreamApi.activeSeriesTitle = seriesTitle

        val url = XtreamApi.seriesStreamUrl(
            SessionStore.serverUrl(this),
            SessionStore.username(this),
            SessionStore.password(this),
            ep.id,
            ep.container_extension
        )
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("url", url)
                .putExtra("title", "$seriesTitle · T${ep.season} Ep ${ep.episode_num} — ${ep.title}")
                .putExtra("mode", "series")
                .putExtra("episode_index", safeIdx)
        )
    }

    private fun updateFavButton() {
        val fav = FavoritesManager.isFavorite(this, FavoritesManager.TYPE_SERIES, seriesId)
        binding.btnSeriesFavorite.text = if (fav) "★ Favoritado" else "☆ Favoritar"
    }
}
