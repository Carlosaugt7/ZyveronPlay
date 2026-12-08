package com.vortexmax.app.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.vortexmax.app.R
import com.vortexmax.app.data.EpisodeItem
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.WatchProgressManager
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivitySeriesDetailBinding
import kotlinx.coroutines.launch

class SeriesDetailActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySeriesDetailBinding
    private var seriesId: Int = 0
    private var seriesTitle: String = ""
    private var seriesCover: String = ""
    private var allEpisodes: List<EpisodeItem> = emptyList()
    private var seasons: List<Int> = emptyList()
    private var selectedSeasonPos: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySeriesDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        seriesId = intent.getIntExtra("series_id", 0)
        seriesTitle = intent.getStringExtra("title") ?: "Série"
        seriesCover = intent.getStringExtra("cover").orEmpty()
        val initialPlot = intent.getStringExtra("plot").orEmpty()

        applyResponsiveLayout()
        setupActionButtons()

        binding.seriesTitle.text = seriesTitle
        if (seriesCover.isNotBlank()) {
            Glide.with(this).load(seriesCover).placeholder(R.drawable.vortex_logo).into(binding.seriesPoster)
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
            if (allEpisodes.isEmpty()) {
                Toast.makeText(this, "Aguardando carregamento dos episódios...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val prog = WatchProgressManager.getSeriesProgress(this, seriesId)
            if (prog != null) {
                val targetIdx = allEpisodes.indexOfFirst { it.id == prog.episodeId }
                    .let { if (it >= 0) it else prog.episodeIndex.coerceIn(0, allEpisodes.lastIndex) }
                openEpisodeAt(targetIdx, prog.positionMs)
            } else {
                openEpisodeAt(0, 0L)
            }
        }

        binding.btnSeriesRestart.setOnClickListener {
            if (allEpisodes.isEmpty()) return@setOnClickListener
            WatchProgressManager.removeSeriesProgress(this, seriesId)
            refreshPlayButtons()
            openEpisodeAt(0, 0L)
        }

        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            val detail = XtreamApi.loadSeriesDetail(server, user, pass, seriesId, seriesTitle, seriesCover, initialPlot)
            if (isFinishing || isDestroyed) return@launch
            seriesTitle = detail.title.ifBlank { seriesTitle }
            if (detail.cover.isNotBlank()) seriesCover = detail.cover
            binding.seriesTitle.text = seriesTitle
            if (seriesCover.isNotBlank()) {
                runCatching { Glide.with(this@SeriesDetailActivity).load(seriesCover).placeholder(R.drawable.vortex_logo).into(binding.seriesPoster) }
            }
            if (detail.backdrop.isNotBlank()) {
                runCatching { Glide.with(this@SeriesDetailActivity).load(detail.backdrop).into(binding.seriesBackdrop) }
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

            refreshPlayButtons()

            seasons = allEpisodes.map { it.season }.distinct().sorted()
            val prog = WatchProgressManager.getSeriesProgress(this@SeriesDetailActivity, seriesId)
            if (prog != null) {
                val pSeasonIdx = seasons.indexOf(prog.season)
                if (pSeasonIdx >= 0) selectedSeasonPos = pSeasonIdx
            }

            renderSeasons()
            showEpisodesForSeason(seasons[selectedSeasonPos])
            binding.btnSeriesPlayFirst.requestFocus()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
    }

    private fun applyResponsiveLayout() {
        val wDp = resources.configuration.screenWidthDp
        val d = resources.displayMetrics.density
        if (wDp < 620) {
            binding.seriesTopRow.orientation = LinearLayout.VERTICAL
            binding.seriesTopRow.gravity = Gravity.CENTER_HORIZONTAL
            binding.seriesPoster.layoutParams = LinearLayout.LayoutParams((120 * d).toInt(), (165 * d).toInt()).apply {
                bottomMargin = (8 * d).toInt()
            }
            binding.seriesInfoCol.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            binding.seriesActionsRow.orientation = LinearLayout.VERTICAL
        } else {
            binding.seriesTopRow.orientation = LinearLayout.HORIZONTAL
            binding.seriesTopRow.gravity = Gravity.TOP
            binding.seriesPoster.layoutParams = LinearLayout.LayoutParams((138 * d).toInt(), (196 * d).toInt())
            binding.seriesInfoCol.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = (18 * d).toInt() }
            binding.seriesActionsRow.orientation = LinearLayout.HORIZONTAL
        }
    }

    private fun setupActionButtons() {
        TvUiHelpers.applyActionButtonFocus(binding.btnSeriesBack, "#1E293B", "#0EA5E9", "#64748B")
        TvUiHelpers.applyActionButtonFocus(binding.btnSeriesHome, "#0369A1", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnSeriesPlayFirst, "#16A34A", "#22C55E", "#4ADE80")
        TvUiHelpers.applyActionButtonFocus(binding.btnSeriesRestart, "#1E293B", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnSeriesFavorite, "#1E293B", "#D97706", "#F59E0B")
    }

    private fun refreshPlayButtons() {
        val firstEp = allEpisodes.firstOrNull()
        val prog = WatchProgressManager.getSeriesProgress(this, seriesId)
        if (prog != null) {
            binding.btnSeriesPlayFirst.text = "▶ Continuar (T${prog.season}·Ep ${prog.episodeNum} - ${WatchProgressManager.formatShortDuration(prog.positionMs)})"
            binding.btnSeriesRestart.visibility = View.VISIBLE
            if (firstEp != null) {
                binding.btnSeriesRestart.text = "🔄 Iniciar T${firstEp.season}·Ep ${firstEp.episode_num}"
            }
        } else {
            binding.btnSeriesPlayFirst.text = if (firstEp != null) "▶ Iniciar (T${firstEp.season} · Ep ${firstEp.episode_num})" else "▶ Iniciar"
            binding.btnSeriesRestart.visibility = View.GONE
        }
    }

    private fun renderSeasons() {
        val labels = seasons.map { s -> "Temporada $s (${allEpisodes.count { it.season == s }})" }
        binding.recyclerSeasons.adapter = SeasonChipAdapter(labels, selectedSeasonPos) { sIdx ->
            selectedSeasonPos = sIdx
            showEpisodesForSeason(seasons[sIdx])
        }
    }

    private fun showEpisodesForSeason(season: Int) {
        val seasonEps = allEpisodes.filter { it.season == season }
        binding.recyclerEpisodes.adapter = LiveTvActivity.SimpleRowAdapter(
            items = seasonEps.map { "T${it.season} · Ep ${it.episode_num} — ${it.title}" }
        ) { idx ->
            val ep = seasonEps[idx]
            val globalIdx = allEpisodes.indexOfFirst { it.id == ep.id }.let { if (it >= 0) it else 0 }
            openEpisodeAt(globalIdx, 0L)
        }
    }

    private fun openEpisodeAt(index: Int, startPosMs: Long) {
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
                .putExtra("series_id", seriesId)
                .putExtra("cover", seriesCover)
                .putExtra("start_position_ms", startPosMs)
                .putExtra("mode", "series")
                .putExtra("episode_index", safeIdx)
        )
    }

    override fun onResume() {
        super.onResume()
        refreshPlayButtons()
        updateFavButton()
    }

    private fun updateFavButton() {
        val fav = FavoritesManager.isFavorite(this, FavoritesManager.TYPE_SERIES, seriesId)
        binding.btnSeriesFavorite.text = if (fav) "★ Favoritado" else "☆ Favoritar"
    }

    class SeasonChipAdapter(
        private val items: List<String>,
        private var selectedPos: Int,
        private val onClick: (Int) -> Unit
    ) : RecyclerView.Adapter<SeasonChipAdapter.VH>() {
        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)

        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_season_chip, p, false) as TextView)

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            h.tv.text = items[pos]
            val isSel = pos == selectedPos
            h.tv.isSelected = isSel
            h.tv.setTextColor(if (isSel) Color.parseColor("#7DD3FC") else Color.WHITE)
            h.tv.setOnClickListener {
                val old = selectedPos
                selectedPos = h.bindingAdapterPosition
                if (old >= 0) notifyItemChanged(old)
                if (selectedPos >= 0) notifyItemChanged(selectedPos)
                onClick(pos)
            }
        }
    }
}
