package com.vortexmax.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.vortexmax.app.R
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityMovieDetailBinding
import kotlinx.coroutines.launch

class MovieDetailActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMovieDetailBinding
    private var vodId: Int = 0
    private var movieTitle: String = ""
    private var ext: String = "mp4"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMovieDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        vodId = intent.getIntExtra("vod_id", 0)
        movieTitle = intent.getStringExtra("title") ?: "Filme"
        val cover = intent.getStringExtra("cover").orEmpty()
        ext = intent.getStringExtra("ext") ?: "mp4"

        binding.movieTitle.text = movieTitle
        Glide.with(this).load(cover).placeholder(R.drawable.vortex_logo).into(binding.moviePoster)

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
            val url = XtreamApi.vodStreamUrl(server, user, pass, vodId, ext)
            startActivity(
                Intent(this, PlayerActivity::class.java)
                    .putExtra("url", url)
                    .putExtra("title", movieTitle)
                    .putExtra("mode", "vod")
            )
        }

        binding.btnMoviePlay.requestFocus()

        lifecycleScope.launch {
            val detail = XtreamApi.loadVodDetail(server, user, pass, vodId, movieTitle, cover)
            binding.movieTitle.text = detail.title.ifBlank { movieTitle }
            if (detail.cover.isNotBlank()) {
                Glide.with(this@MovieDetailActivity).load(detail.cover).placeholder(R.drawable.vortex_logo).into(binding.moviePoster)
            }
            if (detail.backdrop.isNotBlank()) {
                Glide.with(this@MovieDetailActivity).load(detail.backdrop).into(binding.movieBackdrop)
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

    private fun updateFavButton() {
        val fav = FavoritesManager.isFavorite(this, FavoritesManager.TYPE_VOD, vodId)
        binding.btnMovieFavorite.text = if (fav) "★ Favoritado" else "☆ Favoritar"
    }
}
