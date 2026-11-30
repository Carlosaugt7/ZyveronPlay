package com.vortexmax.app.ui

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.recyclerview.widget.LinearLayoutManager
import com.vortexmax.app.data.LiveChannel
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityPlayerBinding

class PlayerActivity : AppCompatActivity() {
    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null

    private var mode: String = "vod"
    private var channelIndex: Int = -1
    private var channels: List<LiveChannel> = emptyList()

    private val osdHandler = Handler(Looper.getMainLooper())
    private val hideOsdRunnable = Runnable {
        binding.playerOsdBanner.visibility = View.GONE
    }

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        mode = intent.getStringExtra("mode") ?: "vod"
        channelIndex = intent.getIntExtra("channel_index", -1)
        val url = intent.getStringExtra("url").orEmpty()
        val audioUrl = intent.getStringExtra("audio_url").orEmpty()
        val title = intent.getStringExtra("title").orEmpty()

        val exo = ExoPlayer.Builder(this).build()
        player = exo
        binding.playerView.player = exo
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@PlayerActivity,
                    "Erro na reprodução: ${error.errorCodeName}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })

        if (mode == "live" && XtreamApi.activeLivePlaylist.isNotEmpty()) {
            channels = XtreamApi.activeLivePlaylist
            if (channelIndex !in channels.indices) channelIndex = 0
            binding.playerHint.visibility = View.VISIBLE
            setupQuickChannelDrawer()
            playLiveChannelAt(channelIndex)
        } else {
            binding.playerHint.visibility = View.GONE
            playMediaUrl(title, url, audioUrl)
        }
    }

    private fun setupQuickChannelDrawer() {
        binding.recyclerQuickChannels.layoutManager = LinearLayoutManager(this)
        binding.recyclerQuickChannels.adapter = LiveTvActivity.SimpleRowAdapter(
            channels.mapIndexed { idx, ch -> "${idx + 1}. ${ch.name}" }
        ) { idx ->
            binding.quickChannelPanel.visibility = View.GONE
            playLiveChannelAt(idx)
        }
    }

    private fun playLiveChannelAt(idx: Int) {
        if (channels.isEmpty()) return
        val safeIdx = ((idx % channels.size) + channels.size) % channels.size
        channelIndex = safeIdx
        val ch = channels[safeIdx]
        val url = XtreamApi.liveStreamUrl(
            SessionStore.serverUrl(this),
            SessionStore.username(this),
            SessionStore.password(this),
            ch.stream_id
        )
        playMediaUrl("${safeIdx + 1} • ${ch.name}", url, "")
    }

    @OptIn(UnstableApi::class)
    private fun playMediaUrl(title: String, videoUrl: String, audioUrl: String) {
        val exo = player ?: return
        binding.playerTitle.text = title
        showOsdBriefly()

        if (audioUrl.isNotBlank()) {
            val factory = DefaultHttpDataSource.Factory()
                .setUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36")
            val videoSrc = ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(Uri.parse(videoUrl)))
            val audioSrc = ProgressiveMediaSource.Factory(factory).createMediaSource(MediaItem.fromUri(Uri.parse(audioUrl)))
            exo.setMediaSource(MergingMediaSource(videoSrc, audioSrc))
        } else {
            exo.setMediaItem(MediaItem.fromUri(videoUrl))
        }
        exo.prepare()
        exo.play()
    }

    private fun showOsdBriefly() {
        osdHandler.removeCallbacks(hideOsdRunnable)
        binding.playerOsdBanner.visibility = View.VISIBLE
        osdHandler.postDelayed(hideOsdRunnable, 4500)
    }

    private fun toggleQuickDrawer(show: Boolean) {
        if (mode != "live" || channels.isEmpty()) return
        if (show) {
            binding.quickChannelPanel.visibility = View.VISIBLE
            binding.recyclerQuickChannels.scrollToPosition(channelIndex.coerceAtLeast(0))
            binding.recyclerQuickChannels.requestFocus()
        } else {
            binding.quickChannelPanel.visibility = View.GONE
            binding.playerView.requestFocus()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (mode == "live" && channels.isNotEmpty()) {
            if (binding.quickChannelPanel.visibility == View.VISIBLE) {
                if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    toggleQuickDrawer(false)
                    return true
                }
                return super.onKeyDown(keyCode, event)
            }

            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> {
                    playLiveChannelAt(channelIndex + 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    playLiveChannelAt(channelIndex - 1)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MENU -> {
                    toggleQuickDrawer(true)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!binding.playerView.isControllerFullyVisible) {
                        toggleQuickDrawer(true)
                        return true
                    }
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (binding.quickChannelPanel.visibility == View.VISIBLE) {
            toggleQuickDrawer(false)
        } else {
            @Suppress("DEPRECATION")
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        osdHandler.removeCallbacks(hideOsdRunnable)
        player?.release()
        player = null
        super.onDestroy()
    }
}
