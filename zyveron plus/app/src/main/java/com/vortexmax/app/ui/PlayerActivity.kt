package com.vortexmax.app.ui

import android.content.Intent
import android.annotation.SuppressLint
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.recyclerview.widget.LinearLayoutManager
import com.vortexmax.app.data.EpisodeItem
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.LiveChannel
import com.vortexmax.app.data.NetworkSecurityHelper
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.WatchProgressManager
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.data.XtreamCategory
import com.vortexmax.app.databinding.ActivityPlayerBinding

class PlayerActivity : AppCompatActivity() {
    private lateinit var binding: ActivityPlayerBinding
    private var player: ExoPlayer? = null

    private var mode: String = "vod"
    private var channelIndex: Int = -1
    private var channels: List<LiveChannel> = emptyList()

    private var episodes: List<EpisodeItem> = emptyList()
    private var episodeIndex: Int = 0
    private var seriesTitle: String = ""
    private var seriesId: Int = 0
    private var vodId: Int = 0
    private var itemTitle: String = ""
    private var itemCover: String = ""
    private var itemExt: String = "mp4"
    private var pendingSeekMs: Long = 0L

    private var customUserAgent: String = ""
    private var fallbackVideoUrl: String = ""
    private var fallbackAudioUrl: String = ""
    private var fallbackUserAgent: String = ""
    private var youtubeVideoId: String = ""
    private var usedFallback: Boolean = false
    private var streamCandidates: List<String> = emptyList()
    private var candidateIdx: Int = 0
    private var currentVideoUa: String = ""
    private var isSeekingByUser: Boolean = false
    private var subtitlesEnabled: Boolean = false
    private var lastProgressSaveAt: Long = 0L

    private val streamHttpClient by lazy {
        NetworkSecurityHelper.createCompatOkHttpClient(
            connectTimeoutSec = 20,
            readTimeoutSec = 120,
            iptvStreamingHeaders = true
        )
    }

    private val uiHandler = Handler(Looper.getMainLooper())
    private val hideOsdRunnable = Runnable {
        binding.playerOsdBanner.visibility = View.GONE
        if (mode != "live") {
            binding.vodControlBar.visibility = View.GONE
        }
    }
    private val progressTicker = object : Runnable {
        override fun run() {
            updateVodProgressUi()
            saveCurrentWatchProgress(force = false)
            uiHandler.postDelayed(this, 1000)
        }
    }

    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Painel lateral de canais não pode ultrapassar a largura da tela (celulares)
        val dm = resources.displayMetrics
        binding.quickChannelPanel.layoutParams = binding.quickChannelPanel.layoutParams.apply {
            width = minOf((560 * dm.density).toInt(), (dm.widthPixels * 0.92f).toInt())
        }
        setupTouchGestures()

        mode = intent.getStringExtra("mode") ?: "vod"
        channelIndex = intent.getIntExtra("channel_index", -1)
        episodeIndex = intent.getIntExtra("episode_index", 0)
        vodId = intent.getIntExtra("vod_id", 0)
        seriesId = intent.getIntExtra("series_id", 0)
        itemTitle = intent.getStringExtra("title").orEmpty()
        itemCover = intent.getStringExtra("cover").orEmpty()
        itemExt = intent.getStringExtra("ext") ?: "mp4"
        pendingSeekMs = intent.getLongExtra("start_position_ms", 0L)

        val url = intent.getStringExtra("url").orEmpty()
        val audioUrl = intent.getStringExtra("audio_url").orEmpty()
        customUserAgent = intent.getStringExtra("custom_ua").orEmpty()
        fallbackVideoUrl = intent.getStringExtra("fallback_url").orEmpty()
        fallbackAudioUrl = intent.getStringExtra("fallback_audio_url").orEmpty()
        fallbackUserAgent = intent.getStringExtra("fallback_ua").orEmpty()
        youtubeVideoId = intent.getStringExtra("youtube_video_id").orEmpty()

        val renderersFactory = DefaultRenderersFactory(this).apply {
            setEnableDecoderFallback(true)
        }
        val exo = ExoPlayer.Builder(this, renderersFactory).build()
        exo.trackSelectionParameters = exo.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled)
            .build()
        player = exo
        binding.playerView.player = exo
        exo.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                if (candidateIdx + 1 < streamCandidates.size) {
                    candidateIdx++
                    val nextCandidate = streamCandidates[candidateIdx]
                    playSingleCandidate(nextCandidate, "", currentVideoUa)
                } else if (!usedFallback && fallbackVideoUrl.isNotBlank()) {
                    usedFallback = true
                    Toast.makeText(this@PlayerActivity, "Alternando rota de vídeo...", Toast.LENGTH_SHORT).show()
                    playMediaUrl(itemTitle, fallbackVideoUrl, fallbackAudioUrl, fallbackUserAgent)
                } else if (youtubeVideoId.isNotBlank()) {
                    val resumeSec = runCatching { (exo.currentPosition / 1000L).toInt().coerceAtLeast(0) }.getOrDefault(0)
                    runCatching {
                        exo.stop()
                        exo.release()
                    }
                    player = null
                    uiHandler.postDelayed({
                        if (isFinishing || isDestroyed) return@postDelayed
                        startActivity(
                            Intent(this@PlayerActivity, YouTubeWebPlayerActivity::class.java)
                                .putExtra("video_id", youtubeVideoId)
                                .putExtra("title", itemTitle)
                                .putExtra("start_sec", resumeSec)
                        )
                        finish()
                    }, 250L)
                } else {
                    Toast.makeText(
                        this@PlayerActivity,
                        "Erro na reprodução: ${error.errorCodeName}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY && pendingSeekMs > 0L) {
                    val seekTarget = pendingSeekMs
                    pendingSeekMs = 0L
                    exo.seekTo(seekTarget)
                }
                if (playbackState == Player.STATE_ENDED) {
                    saveCurrentWatchProgress(force = true, completed = true)
                    if (mode == "series" && episodeIndex + 1 < episodes.size) {
                        Toast.makeText(this@PlayerActivity, "Iniciando próximo episódio...", Toast.LENGTH_SHORT).show()
                        playEpisodeAt(episodeIndex + 1, 0L)
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                binding.btnPlayPause.text = if (isPlaying) "⏸ Pausar" else "▶ Retomar"
            }
        })

        when {
            mode == "live" && XtreamApi.activeLivePlaylist.isNotEmpty() -> {
                channels = XtreamApi.activeLivePlaylist
                if (channelIndex !in channels.indices) channelIndex = 0
                binding.playerHint.visibility = View.VISIBLE
                binding.playerNextPrevHint.visibility = View.VISIBLE
                setupLiveDrawer()
                playLiveChannelAt(channelIndex)
            }
            mode == "series" && XtreamApi.activeSeriesEpisodes.isNotEmpty() -> {
                episodes = XtreamApi.activeSeriesEpisodes
                seriesTitle = XtreamApi.activeSeriesTitle
                if (episodeIndex !in episodes.indices) episodeIndex = 0
                setupVodControls()
                playEpisodeAt(episodeIndex, pendingSeekMs)
                uiHandler.post(progressTicker)
            }
            else -> {
                setupVodControls()
                playMediaUrl(itemTitle, url, audioUrl, customUserAgent)
                uiHandler.post(progressTicker)
            }
        }
    }

    private fun setupLiveDrawer() {
        TvUiHelpers.applyActionButtonFocus(binding.btnPlayerFavChannel, "#1E293B", "#D97706", "#F59E0B")
        TvUiHelpers.applyActionButtonFocus(binding.btnQuickPanelClose, "#1E293B", "#EF4444", "#94A3B8")

        binding.recyclerQuickCategories.layoutManager = LinearLayoutManager(this)
        binding.recyclerQuickChannels.layoutManager = LinearLayoutManager(this)

        binding.btnQuickPanelClose.setOnClickListener { toggleQuickDrawer(false) }
        binding.btnPlayerFavChannel.setOnClickListener {
            val ch = channels.getOrNull(channelIndex) ?: return@setOnClickListener
            val nowFav = FavoritesManager.toggle(this, FavoritesManager.TYPE_LIVE, ch.stream_id)
            updatePlayerFavButton(ch)
            populateQuickCategories()
            Toast.makeText(
                this,
                if (nowFav) "⭐ ${ch.name} favoritado!" else "${ch.name} removido dos favoritos.",
                Toast.LENGTH_SHORT
            ).show()
        }

        populateQuickCategories()
        bindQuickChannelList(channels)
    }

    private fun populateQuickCategories() {
        val (cats, baseChannels) = XtreamApi.filterLiveByMode(XtreamApi.activeLiveMode)
        val favIds = FavoritesManager.getIds(this, FavoritesManager.TYPE_LIVE)
        val pool = if (XtreamApi.activeLiveMode == "all") XtreamApi.liveChannels else baseChannels
        val favCount = pool.count { favIds.contains(it.stream_id) }

        val firstAll = cats.firstOrNull() ?: XtreamCategory("", "Todos os Canais")
        val entries = mutableListOf<Pair<String, String>>()
        entries.add("" to "${firstAll.category_name} (${baseChannels.size})")
        entries.add(LiveTvActivity.CAT_FAVORITES to "⭐ Favoritos ($favCount)")
        for (c in cats.drop(1)) {
            val cnt = XtreamApi.liveChannels.count { it.category_id == c.category_id }
            entries.add(c.category_id to "${c.category_name} ($cnt)")
        }

        binding.recyclerQuickCategories.adapter = LiveTvActivity.SimpleRowAdapter(entries.map { it.second }) { idx ->
            val cid = entries[idx].first
            val fIds = FavoritesManager.getIds(this, FavoritesManager.TYPE_LIVE)
            val newList = when {
                cid == LiveTvActivity.CAT_FAVORITES -> pool.filter { fIds.contains(it.stream_id) }
                cid.isBlank() -> baseChannels
                XtreamApi.activeLiveMode == "all" -> XtreamApi.liveChannels.filter { it.category_id == cid }
                else -> baseChannels.filter { it.category_id == cid }
            }
            if (newList.isEmpty()) {
                Toast.makeText(this, "Nenhum canal nesta categoria.", Toast.LENGTH_SHORT).show()
            } else {
                channels = newList
                XtreamApi.activeLivePlaylist = newList
                bindQuickChannelList(newList)
                binding.recyclerQuickChannels.requestFocus()
            }
        }
    }

    private fun bindQuickChannelList(list: List<LiveChannel>) {
        binding.recyclerQuickChannels.adapter = LiveTvActivity.SimpleRowAdapter(
            items = list.mapIndexed { idx, ch -> "${idx + 1}. ${ch.name}" },
            selectedIndex = channelIndex
        ) { idx ->
            toggleQuickDrawer(false)
            playLiveChannelAt(idx)
        }
    }

    private fun playLiveChannelAt(idx: Int) {
        if (channels.isEmpty()) return
        val safeIdx = ((idx % channels.size) + channels.size) % channels.size
        channelIndex = safeIdx
        val ch = channels[safeIdx]
        val prevCh = channels[((safeIdx - 1) + channels.size) % channels.size]
        val nextCh = channels[(safeIdx + 1) % channels.size]

        binding.playerNextPrevHint.text = "▲ Próximo: ${nextCh.name}   |   ▼ Anterior: ${prevCh.name}"
        updatePlayerFavButton(ch)

        val url = XtreamApi.liveStreamUrl(
            SessionStore.serverUrl(this),
            SessionStore.username(this),
            SessionStore.password(this),
            ch.stream_id
        )
        playMediaUrl("${safeIdx + 1} • ${ch.name}", url, "", "")
    }

    private fun updatePlayerFavButton(ch: LiveChannel) {
        val fav = FavoritesManager.isFavorite(this, FavoritesManager.TYPE_LIVE, ch.stream_id)
        binding.btnPlayerFavChannel.text = if (fav) "★ Favorito" else "☆ Favoritar"
    }

    private fun setupVodControls() {
        TvUiHelpers.applyActionButtonFocus(binding.btnPrevEpisode, "#1E293B", "#0EA5E9", "#64748B")
        TvUiHelpers.applyActionButtonFocus(binding.btnRewind10, "#1E293B", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnPlayPause, "#0284C7", "#0EA5E9", "#7DD3FC")
        TvUiHelpers.applyActionButtonFocus(binding.btnForward10, "#1E293B", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnNextEpisode, "#15803D", "#22C55E", "#4ADE80")
        TvUiHelpers.applyActionButtonFocus(binding.btnSubtitlesCc, "#1E293B", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnVodPlayerBack, "#331B24", "#EF4444", "#FCA5A5")

        binding.playerHint.visibility = View.VISIBLE
        binding.playerHint.text = "◀ -10s  •  ▶ +10s  •  OK Controles/Barra de Tempo  •  Voltar Sair"

        binding.vodSeekBar.keyProgressIncrement = 15
        binding.vodSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val exo = player ?: return
                val dur = exo.duration.coerceAtLeast(0L)
                if (dur > 0L) {
                    val target = (dur * progress) / 1000L
                    exo.seekTo(target)
                    binding.vodTimePosition.text = formatTime(target)
                }
                showOsdBriefly()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeekingByUser = true
                showOsdBriefly()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isSeekingByUser = false
                saveCurrentWatchProgress(force = true)
            }
        })

        binding.btnRewind10.setOnClickListener { seekRelative(-10_000L) }
        binding.btnForward10.setOnClickListener { seekRelative(10_000L) }
        binding.btnPlayPause.setOnClickListener {
            player?.let { if (it.isPlaying) it.pause() else it.play() }
            showOsdBriefly()
        }
        binding.btnSubtitlesCc.setOnClickListener {
            subtitlesEnabled = !subtitlesEnabled
            player?.let { exo ->
                exo.trackSelectionParameters = exo.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !subtitlesEnabled)
                    .build()
            }
            binding.btnSubtitlesCc.text = if (subtitlesEnabled) "CC: ON" else "CC: OFF"
            binding.btnSubtitlesCc.setTextColor(if (subtitlesEnabled) 0xFF4ADE80.toInt() else 0xFF94A3B8.toInt())
            Toast.makeText(
                this,
                if (subtitlesEnabled) "Legendas (CC) ativadas" else "Legendas (CC) desativadas",
                Toast.LENGTH_SHORT
            ).show()
            showOsdBriefly()
        }
        binding.btnVodPlayerBack.setOnClickListener { finish() }

        if (mode == "series" && episodes.isNotEmpty()) {
            binding.btnPrevEpisode.visibility = View.VISIBLE
            binding.btnNextEpisode.visibility = View.VISIBLE
            binding.btnPrevEpisode.setOnClickListener {
                if (episodeIndex > 0) playEpisodeAt(episodeIndex - 1, 0L)
                else Toast.makeText(this, "Já está no primeiro episódio.", Toast.LENGTH_SHORT).show()
            }
            binding.btnNextEpisode.setOnClickListener {
                if (episodeIndex + 1 < episodes.size) playEpisodeAt(episodeIndex + 1, 0L)
                else Toast.makeText(this, "Já está no último episódio.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun playEpisodeAt(index: Int, startMs: Long) {
        if (episodes.isEmpty()) return
        val safeIdx = index.coerceIn(0, episodes.lastIndex)
        episodeIndex = safeIdx
        pendingSeekMs = startMs
        val ep = episodes[safeIdx]
        val url = XtreamApi.seriesStreamUrl(
            SessionStore.serverUrl(this),
            SessionStore.username(this),
            SessionStore.password(this),
            ep.id,
            ep.container_extension
        )
        binding.btnPrevEpisode.isEnabled = safeIdx > 0
        binding.btnNextEpisode.isEnabled = safeIdx + 1 < episodes.size
        itemTitle = "$seriesTitle · T${ep.season} Ep ${ep.episode_num} — ${ep.title}"
        playMediaUrl(itemTitle, url, "", "")
    }

    private fun seekRelative(deltaMs: Long) {
        val exo = player ?: return
        val dur = exo.duration.coerceAtLeast(0L)
        val target = (exo.currentPosition + deltaMs).coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
        exo.seekTo(target)
        updateVodProgressUi()
        saveCurrentWatchProgress(force = true)
        showOsdBriefly()
    }

    private fun updateVodProgressUi() {
        val exo = player ?: return
        if (mode == "live" || isSeekingByUser) return
        val pos = exo.currentPosition.coerceAtLeast(0L)
        val dur = exo.duration.coerceAtLeast(0L)
        binding.vodTimePosition.text = formatTime(pos)
        binding.vodTimeDuration.text = formatTime(dur)
        binding.vodSeekBar.progress = if (dur > 0) ((pos * 1000L) / dur).toInt() else 0
    }

    private fun saveCurrentWatchProgress(force: Boolean, completed: Boolean = false) {
        if (mode == "live") return
        val exo = player ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastProgressSaveAt < 5000L) return
        lastProgressSaveAt = now

        val pos = if (completed && exo.duration > 0) exo.duration else exo.currentPosition.coerceAtLeast(0L)
        val dur = exo.duration.coerceAtLeast(0L)

        if (mode == "vod" && vodId > 0) {
            WatchProgressManager.saveMovieProgress(this, vodId, itemTitle, itemCover, itemExt, pos, dur)
        } else if (mode == "series" && seriesId > 0 && episodeIndex in episodes.indices) {
            val ep = episodes[episodeIndex]
            WatchProgressManager.saveSeriesEpisodeProgress(
                context = this,
                seriesId = seriesId,
                seriesTitle = seriesTitle,
                cover = itemCover,
                episodeId = ep.id,
                episodeIndex = episodeIndex,
                season = ep.season,
                episodeNum = ep.episode_num,
                episodeTitle = ep.title,
                positionMs = pos,
                durationMs = dur,
                isLastEpisode = (episodeIndex == episodes.lastIndex)
            )
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    @OptIn(UnstableApi::class)
    private fun buildStreamCandidates(rawUrl: String): List<String> {
        val base = rawUrl.trim()
        if (base.isBlank()) return emptyList()
        val list = mutableListOf(base)
        if (mode == "live") {
            if (base.contains(".m3u8", true)) {
                list.add(base.replace(".m3u8", ".ts", true))
                list.add(base.replace(".m3u8", "", true))
            } else if (base.contains(".ts", true)) {
                list.add(base.replace(".ts", ".m3u8", true))
            }
        } else {
            when {
                base.endsWith(".mp4", true) -> {
                    list.add(base.dropLast(4) + ".mkv")
                    list.add(base.dropLast(4) + ".avi")
                }
                base.endsWith(".mkv", true) -> {
                    list.add(base.dropLast(4) + ".mp4")
                }
                base.endsWith(".avi", true) -> {
                    list.add(base.dropLast(4) + ".mp4")
                    list.add(base.dropLast(4) + ".mkv")
                }
            }
        }
        val schemeAlts = list.mapNotNull { u ->
            when {
                u.startsWith("https://", true) -> u.replaceFirst("https://", "http://", true)
                u.startsWith("http://", true) -> u.replaceFirst("http://", "https://", true)
                else -> null
            }
        }
        for (alt in schemeAlts) if (!list.contains(alt)) list.add(alt)
        return list
    }

    @OptIn(UnstableApi::class)
    private fun playMediaUrl(title: String, videoUrl: String, audioUrl: String, ua: String) {
        binding.playerTitle.text = title
        showOsdBriefly()
        currentVideoUa = ua
        streamCandidates = if (audioUrl.isNotBlank()) listOf(videoUrl) else buildStreamCandidates(videoUrl)
        candidateIdx = 0
        playSingleCandidate(streamCandidates.firstOrNull() ?: videoUrl, audioUrl, ua)
    }

    @OptIn(UnstableApi::class)
    private fun playSingleCandidate(videoUrl: String, audioUrl: String, ua: String) {
        val exo = player ?: return
        val effectiveUa = ua.ifBlank { "IPTVSmartersPro" }
        val httpFactory = OkHttpDataSource.Factory(streamHttpClient).setUserAgent(effectiveUa)

        val itemBuilder = MediaItem.Builder().setUri(Uri.parse(videoUrl))
        if (videoUrl.contains(".m3u8", ignoreCase = true)) {
            itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        } else if (videoUrl.contains(".ts", ignoreCase = true)) {
            itemBuilder.setMimeType(MimeTypes.VIDEO_MP2T)
        }
        val mediaItem = itemBuilder.build()

        if (audioUrl.isNotBlank()) {
            val videoSrc = ProgressiveMediaSource.Factory(httpFactory).createMediaSource(mediaItem)
            val audioSrc = ProgressiveMediaSource.Factory(httpFactory).createMediaSource(MediaItem.fromUri(Uri.parse(audioUrl)))
            exo.setMediaSource(MergingMediaSource(videoSrc, audioSrc))
        } else {
            val mediaSrc = DefaultMediaSourceFactory(httpFactory).createMediaSource(mediaItem)
            exo.setMediaSource(mediaSrc)
        }
        exo.prepare()
        exo.play()
    }

    private fun showOsdBriefly() {
        uiHandler.removeCallbacks(hideOsdRunnable)
        binding.playerOsdBanner.visibility = View.VISIBLE
        if (mode != "live") {
            binding.vodControlBar.visibility = View.VISIBLE
        }
        uiHandler.postDelayed(hideOsdRunnable, 6000)
    }

    /**
     * Gestos para celular/tablet: toque abre/fecha controles (filmes/séries) ou lista de canais (TV ao vivo);
     * deslizar para cima/baixo troca de canal ao vivo.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun setupTouchGestures() {
        val detector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (mode == "live") {
                    toggleQuickDrawer(binding.quickChannelPanel.visibility != View.VISIBLE)
                } else if (binding.vodControlBar.visibility == View.VISIBLE) {
                    uiHandler.removeCallbacks(hideOsdRunnable)
                    binding.vodControlBar.visibility = View.GONE
                    binding.playerOsdBanner.visibility = View.GONE
                } else {
                    showOsdBriefly()
                }
                return true
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (mode != "live" || channels.isEmpty() || e1 == null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (kotlin.math.abs(dy) > kotlin.math.abs(dx) && kotlin.math.abs(dy) > 120f) {
                    if (dy < 0) playLiveChannelAt(channelIndex + 1) else playLiveChannelAt(channelIndex - 1)
                    return true
                }
                return false
            }
        })
        binding.playerView.setOnTouchListener { _, ev -> detector.onTouchEvent(ev) }
    }

    private fun toggleQuickDrawer(show: Boolean) {
        if (mode != "live") return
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
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && binding.recyclerQuickCategories.hasFocus()) {
                        binding.recyclerQuickChannels.requestFocus()
                        return true
                    }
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
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    toggleQuickDrawer(true)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    toggleQuickDrawer(true)
                    binding.recyclerQuickCategories.requestFocus()
                    return true
                }
            }
        } else {
            if (binding.vodControlBar.visibility != View.VISIBLE) {
                when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        seekRelative(-10_000L)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        seekRelative(10_000L)
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                        showOsdBriefly()
                        binding.btnPlayPause.requestFocus()
                        return true
                    }
                }
            } else {
                showOsdBriefly()
                if (keyCode == KeyEvent.KEYCODE_MEDIA_REWIND) {
                    seekRelative(-10_000L)
                    return true
                }
                if (keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
                    seekRelative(10_000L)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            binding.quickChannelPanel.visibility == View.VISIBLE -> toggleQuickDrawer(false)
            mode != "live" && binding.vodControlBar.visibility == View.VISIBLE -> {
                binding.vodControlBar.visibility = View.GONE
                binding.playerOsdBanner.visibility = View.GONE
            }
            else -> {
                @Suppress("DEPRECATION")
                super.onBackPressed()
            }
        }
    }

    override fun onPause() {
        saveCurrentWatchProgress(force = true)
        super.onPause()
    }

    override fun onDestroy() {
        saveCurrentWatchProgress(force = true)
        uiHandler.removeCallbacks(hideOsdRunnable)
        uiHandler.removeCallbacks(progressTicker)
        player?.release()
        player = null
        super.onDestroy()
    }
}
