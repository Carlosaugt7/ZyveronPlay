package com.vortexmax.app.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.vortexmax.app.R
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.WatchProgressManager
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityMovieDetailBinding
import kotlinx.coroutines.launch

class MovieDetailActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMovieDetailBinding
    private var vodId: Int = 0
    private var movieTitle: String = ""
    private var movieCover: String = ""
    private var ext: String = "mp4"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMovieDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vodId = intent.getIntExtra("vod_id", 0)
        movieTitle = intent.getStringExtra("title") ?: "Filme"
        movieCover = intent.getStringExtra("cover").orEmpty()
        ext = intent.getStringExtra("ext") ?: "mp4"

        applyResponsiveLayout()
        setupActionButtons()

        binding.movieTitle.text = movieTitle
        Glide.with(this).load(movieCover).placeholder(R.drawable.vortex_logo).into(binding.moviePoster)

        binding.btnMovieBack.setOnClickListener { finish() }
        binding.btnMovieHome.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        updateFavButton()
        binding.btnMovieFavorite.setOnClickListener {
            val nowFav = FavoritesManager.toggle(this, FavoritesManager.TYPE_VOD, vodId)
            updateFavButton()
            Toast.makeText(
                this,
                if (nowFav) "⭐ Adicionado aos Favoritos!" else "Removido dos Favoritos.",
                Toast.LENGTH_SHORT
            ).show()
        }

        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        binding.btnMoviePlay.setOnClickListener {
            val prog = WatchProgressManager.getMovieProgress(this, vodId)
            openPlayer(server, user, pass, prog?.positionMs ?: 0L)
        }
        binding.btnMovieRestart.setOnClickListener {
            WatchProgressManager.removeMovieProgress(this, vodId)
            refreshPlayButtons()
            openPlayer(server, user, pass, 0L)
        }

        refreshPlayButtons()
        binding.btnMoviePlay.requestFocus()

        lifecycleScope.launch {
            val detail = XtreamApi.loadVodDetail(server, user, pass, vodId, movieTitle, movieCover)
            if (isFinishing || isDestroyed) return@launch
            movieTitle = detail.title.ifBlank { movieTitle }
            if (detail.cover.isNotBlank()) movieCover = detail.cover
            binding.movieTitle.text = movieTitle
            if (movieCover.isNotBlank()) {
                runCatching { Glide.with(this@MovieDetailActivity).load(movieCover).placeholder(R.drawable.vortex_logo).into(binding.moviePoster) }
            }
            if (detail.backdrop.isNotBlank()) {
                runCatching { Glide.with(this@MovieDetailActivity).load(detail.backdrop).into(binding.movieBackdrop) }
            }

            val metaParts = mutableListOf<String>()
            if (detail.releaseDate.isNotBlank()) metaParts.add(detail.releaseDate.take(4))
            if (detail.rating.isNotBlank() && detail.rating != "0") metaParts.add("⭐ ${detail.rating}")
            if (detail.genre.isNotBlank()) metaParts.add(detail.genre)
            if (detail.duration.isNotBlank()) metaParts.add(detail.duration)
            metaParts.add(ext.uppercase())
            binding.movieMeta.text = metaParts.joinToString("  •  ")

            binding.movieSynopsis.text = detail.plot.ifBlank {
                "Sinopse não disponibilizada pelo servidor para este título."
            }
            if (detail.cast.isNotBlank()) {
                binding.movieCast.text = "Elenco: ${detail.cast}"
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
        if (wDp < 620) {
            binding.movieDetailContentRow.orientation = LinearLayout.VERTICAL
            binding.movieDetailContentRow.gravity = Gravity.CENTER_HORIZONTAL
            binding.moviePoster.layoutParams = LinearLayout.LayoutParams((160 * d).toInt(), (230 * d).toInt()).apply {
                bottomMargin = (12 * d).toInt()
            }
            binding.movieInfoCol.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
            binding.movieActionsRow.orientation = LinearLayout.VERTICAL
        } else {
            binding.movieDetailContentRow.orientation = LinearLayout.HORIZONTAL
            binding.movieDetailContentRow.gravity = Gravity.TOP
            binding.moviePoster.layoutParams = LinearLayout.LayoutParams((205 * d).toInt(), (295 * d).toInt())
            binding.movieInfoCol.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { marginStart = (22 * d).toInt() }
            binding.movieActionsRow.orientation = LinearLayout.HORIZONTAL
        }
    }

    private fun setupActionButtons() {
        TvUiHelpers.applyActionButtonFocus(binding.btnMovieBack, "#1E293B", "#0EA5E9", "#64748B")
        TvUiHelpers.applyActionButtonFocus(binding.btnMovieHome, "#0369A1", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnMoviePlay, "#16A34A", "#22C55E", "#4ADE80")
        TvUiHelpers.applyActionButtonFocus(binding.btnMovieRestart, "#1E293B", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnMovieFavorite, "#1E293B", "#D97706", "#F59E0B")
    }

    private fun refreshPlayButtons() {
        val prog = WatchProgressManager.getMovieProgress(this, vodId)
        if (prog != null) {
            binding.btnMoviePlay.text = "▶ Continuar (${WatchProgressManager.formatShortDuration(prog.positionMs)})"
            binding.btnMovieRestart.visibility = View.VISIBLE
        } else {
            binding.btnMoviePlay.text = "▶ Iniciar Filme"
            binding.btnMovieRestart.visibility = View.GONE
        }
    }

    private fun openPlayer(server: String, user: String, pass: String, startPosMs: Long) {
        val url = XtreamApi.vodStreamUrl(server, user, pass, vodId, ext)
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("url", url)
                .putExtra("title", movieTitle)
                .putExtra("cover", movieCover)
                .putExtra("ext", ext)
                .putExtra("vod_id", vodId)
                .putExtra("start_position_ms", startPosMs)
                .putExtra("mode", "vod")
        )
    }

    override fun onResume() {
        super.onResume()
        refreshPlayButtons()
        updateFavButton()
    }

    private fun updateFavButton() {
        val fav = FavoritesManager.isFavorite(this, FavoritesManager.TYPE_VOD, vodId)
        binding.btnMovieFavorite.text = if (fav) "★ Favoritado" else "☆ Favoritar"
    }
}
