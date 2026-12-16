package com.zyveron.music

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch

class YouTubePlayerActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null

    @androidx.media3.common.util.UnstableApi
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_youtube)

        val videoId = intent.getStringExtra("video_id").orEmpty()
        val title = intent.getStringExtra("video_title").orEmpty()

        findViewById<TextView>(R.id.tvYtTitle).text = title
        findViewById<View>(R.id.btnYtBack).setOnClickListener { finish() }

        val playerView = findViewById<PlayerView>(R.id.ytPlayerView)
        val loading = findViewById<ProgressBar>(R.id.ytLoading)

        val exo = ExoPlayer.Builder(this).build().also { player = it }
        playerView.player = exo

        if (videoId.isBlank()) {
            Toast.makeText(this, "Vídeo inválido.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        lifecycleScope.launch {
            val resolved = MusicRepository.resolveYouTubeVideoUrl(videoId)
            loading.visibility = View.GONE
            if (resolved == null) {
                Toast.makeText(this@YouTubePlayerActivity, "Não foi possível carregar este vídeo.", Toast.LENGTH_LONG).show()
                finish()
                return@launch
            }
            val (videoUrl, audioUrl) = resolved
            if (audioUrl == null) {
                exo.setMediaItem(MediaItem.fromUri(Uri.parse(videoUrl)))
            } else {
                val dsFactory = DefaultHttpDataSource.Factory()
                    .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                val vSrc = ProgressiveMediaSource.Factory(dsFactory).createMediaSource(MediaItem.fromUri(Uri.parse(videoUrl)))
                val aSrc = ProgressiveMediaSource.Factory(dsFactory).createMediaSource(MediaItem.fromUri(Uri.parse(audioUrl)))
                exo.setMediaSource(MergingMediaSource(vSrc, aSrc))
            }
            exo.prepare()
            exo.playWhenReady = true
        }
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
