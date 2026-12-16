package com.zyveron.music

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var authGate: View
    private lateinit var mainShell: View
    private lateinit var fullPlayerModal: View
    private lateinit var homeHeaderBox: View
    private lateinit var miniPlayer: View

    private lateinit var etGateMac: EditText
    private lateinit var etGateKey: EditText
    private lateinit var tvGateStatus: TextView
    private lateinit var tvMacBadge: TextView
    private lateinit var tvSectionTitle: TextView
    private lateinit var etSearch: EditText

    private lateinit var rvGenres: RecyclerView
    private lateinit var rvContent: RecyclerView

    private var mediaController: MediaController? = null
    private var currentQueue: List<Track> = emptyList()
    private var currentIndex: Int = -1
    private var currentTrack: Track? = null
    private var currentLyrics: List<LyricLine> = emptyList()
    private var currentPlainLyrics: String = ""
    private var lastLyricIndex: Int = -1

    private var homeTracks: List<Track> = emptyList()
    private var ytVideos: List<YouTubeVideo> = emptyList()
    private var currentTab: String = "home"
    private var activePlaylistId: String = "pl-1"
    private var showingFavoritesInLists: Boolean = false
    private var authPollJob: Job? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val progressTicker = object : Runnable {
        override fun run() {
            updateProgressAndLyrics()
            uiHandler.postDelayed(this, 450)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()
        setupGenreList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 101)
        }
        initMediaController()
        startActivationCheck(force = false)
    }

    private fun bindViews() {
        authGate = findViewById(R.id.authGate)
        mainShell = findViewById(R.id.mainShell)
        fullPlayerModal = findViewById(R.id.fullPlayerModal)
        homeHeaderBox = findViewById(R.id.homeHeaderBox)
        miniPlayer = findViewById(R.id.miniPlayer)

        etGateMac = findViewById(R.id.etGateMac)
        etGateKey = findViewById(R.id.etGateKey)
        tvGateStatus = findViewById(R.id.tvGateStatus)
        tvMacBadge = findViewById(R.id.tvMacBadge)
        tvSectionTitle = findViewById(R.id.tvSectionTitle)
        etSearch = findViewById(R.id.etSearch)

        rvGenres = findViewById(R.id.rvGenres)
        rvContent = findViewById(R.id.rvContent)
        rvContent.layoutManager = LinearLayoutManager(this)

        val identity = DeviceAuthManager.getOrCreateIdentity(this)
        etGateMac.setText(identity.mac)
        etGateKey.setText(identity.deviceKey)

        findViewById<Button>(R.id.btnGateConnect).setOnClickListener {
            DeviceAuthManager.saveIdentity(this, etGateMac.text.toString(), etGateKey.text.toString())
            tvGateStatus.text = "Verificando ativação no painel..."
            startActivationCheck(force = true)
        }

        findViewById<Button>(R.id.btnSearch).setOnClickListener { performSearch() }
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch()
                true
            } else false
        }

        findViewById<Button>(R.id.btnHeroPlay).setOnClickListener {
            if (homeTracks.isNotEmpty()) playTrack(homeTracks.first(), homeTracks)
        }

        findViewById<Button>(R.id.navHome).setOnClickListener { switchTab("home") }
        findViewById<Button>(R.id.navMusic).setOnClickListener { switchTab("music") }
        findViewById<Button>(R.id.navYoutube).setOnClickListener { switchTab("youtube") }
        findViewById<Button>(R.id.navLists).setOnClickListener { switchTab("lists") }
        findViewById<Button>(R.id.navOffline).setOnClickListener { switchTab("offline") }

        miniPlayer.setOnClickListener { fullPlayerModal.visibility = View.VISIBLE }
        findViewById<Button>(R.id.btnCloseFull).setOnClickListener { fullPlayerModal.visibility = View.GONE }

        val togglePlay = View.OnClickListener {
            mediaController?.let { c -> if (c.isPlaying) c.pause() else c.play() }
        }
        findViewById<Button>(R.id.btnMiniPlay).setOnClickListener(togglePlay)
        findViewById<Button>(R.id.btnFullPlay).setOnClickListener(togglePlay)
        findViewById<Button>(R.id.btnMiniNext).setOnClickListener { playNext() }
        findViewById<Button>(R.id.btnFullNext).setOnClickListener { playNext() }
        findViewById<Button>(R.id.btnFullPrev).setOnClickListener { playPrev() }

        findViewById<Button>(R.id.btnFullDownload).setOnClickListener {
            currentTrack?.let { downloadTrack(it) }
        }
        findViewById<Button>(R.id.btnFullFav).setOnClickListener {
            currentTrack?.let { t ->
                val added = MusicRepository.toggleFavorite(this, t)
                Toast.makeText(this, if (added) "Adicionada aos Favoritos" else "Removida dos Favoritos", Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<Button>(R.id.btnFullPl).setOnClickListener {
            currentTrack?.let { t -> promptAddTrackToPlaylist(t) }
        }

        findViewById<Button>(R.id.btnNewList).setOnClickListener { promptCreatePlaylist() }
        findViewById<Button>(R.id.btnImportFavs).setOnClickListener {
            MusicRepository.importFavoritesToPlaylist(this, activePlaylistId)
            showingFavoritesInLists = false
            refreshListsTab()
            Toast.makeText(this, "Favoritos importados para a lista!", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnShowFavs).setOnClickListener {
            showingFavoritesInLists = !showingFavoritesInLists
            refreshListsTab()
        }
        findViewById<Button>(R.id.btnPickList).setOnClickListener { promptPickActivePlaylist() }
        findViewById<Button>(R.id.btnDeleteList).setOnClickListener {
            MusicRepository.deletePlaylist(this, activePlaylistId)
            activePlaylistId = MusicRepository.getPlaylists(this).first().id
            showingFavoritesInLists = false
            refreshListsTab()
            Toast.makeText(this, "Lista atualizada.", Toast.LENGTH_SHORT).show()
        }

        findViewById<SeekBar>(R.id.seekFull).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) mediaController?.seekTo(progress.toLong() * 1000L)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }

    private fun startActivationCheck(force: Boolean) {
        authPollJob?.cancel()
        authPollJob = lifecycleScope.launch {
            while (isActive) {
                val id = DeviceAuthManager.getOrCreateIdentity(this@MainActivity)
                when (val res = DeviceAuthManager.verifyActivation(id, force)) {
                    is AuthResult.Active -> {
                        authGate.visibility = View.GONE
                        mainShell.visibility = View.VISIBLE
                        tvMacBadge.text = res.mac.takeLast(8)
                        if (homeTracks.isEmpty()) loadHomeCatalog()
                        break
                    }
                    is AuthResult.BlockedOrPending -> {
                        authGate.visibility = View.VISIBLE
                        mainShell.visibility = View.GONE
                        tvGateStatus.text = res.message
                    }
                }
                delay(6000)
            }
        }
    }

    private fun initMediaController() {
        startService(Intent(this, MusicPlaybackService::class.java))
        val token = SessionToken(this, ComponentName(this, MusicPlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        future.addListener({
            mediaController = future.get().also { ctrl ->
                ctrl.addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        val icon = if (isPlaying) "❚❚" else "▶"
                        findViewById<Button>(R.id.btnMiniPlay).text = icon
                        findViewById<Button>(R.id.btnFullPlay).text = icon
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_ENDED) {
                            playNext()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Toast.makeText(
                            this@MainActivity,
                            "Erro ao reproduzir áudio: ${error.localizedMessage ?: "tente outra faixa"}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                })
            }
        }, MoreExecutors.directExecutor())
        uiHandler.post(progressTicker)
    }

    private fun setupGenreList() {
        rvGenres.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        rvGenres.adapter = GenreAdapter(MusicRepository.genres) { genre ->
            tvSectionTitle.text = genre.title
            homeHeaderBox.visibility = View.GONE
            lifecycleScope.launch {
                val tracks = MusicRepository.searchTracks(genre.query)
                showTracks(tracks)
            }
        }
    }

    private fun loadHomeCatalog() {
        lifecycleScope.launch {
            homeTracks = MusicRepository.fetchTopBrasil()
            if (currentTab == "home" || currentTab == "music") {
                showTracks(homeTracks)
            }
            ytVideos = MusicRepository.searchYouTube("shows ao vivo musica brasil")
        }
    }

    private fun switchTab(tab: String) {
        currentTab = tab
        val navColors = mapOf(
            "home" to R.id.navHome,
            "music" to R.id.navMusic,
            "youtube" to R.id.navYoutube,
            "lists" to R.id.navLists,
            "offline" to R.id.navOffline
        )
        navColors.forEach { (k, id) ->
            findViewById<Button>(id).setTextColor(
                ContextCompat.getColor(this, if (k == tab) android.R.color.holo_blue_bright else android.R.color.darker_gray)
            )
        }

        val listsToolbar = findViewById<View>(R.id.listsToolbar)
        listsToolbar.visibility = if (tab == "lists") View.VISIBLE else View.GONE

        when (tab) {
            "home" -> {
                homeHeaderBox.visibility = View.VISIBLE
                tvSectionTitle.text = "Músicas em Alta no Brasil"
                showTracks(homeTracks)
            }
            "music" -> {
                homeHeaderBox.visibility = View.GONE
                tvSectionTitle.text = "Todas as Músicas"
                showTracks(homeTracks)
            }
            "youtube" -> {
                homeHeaderBox.visibility = View.GONE
                tvSectionTitle.text = "YouTube (Sem Anúncios)"
                if (ytVideos.isEmpty()) {
                    lifecycleScope.launch {
                        ytVideos = MusicRepository.searchYouTube("musicas mais tocadas brasil")
                        showVideos(ytVideos)
                    }
                } else {
                    showVideos(ytVideos)
                }
            }
            "lists" -> {
                homeHeaderBox.visibility = View.GONE
                refreshListsTab()
            }
            "offline" -> {
                homeHeaderBox.visibility = View.GONE
                tvSectionTitle.text = "Músicas Baixadas (Offline)"
                showTracks(MusicRepository.getOfflineTracks(this), actionLabel = "🗑") { track ->
                    MusicRepository.removeOfflineTrack(this, track.id)
                    showTracks(MusicRepository.getOfflineTracks(this), actionLabel = "🗑") { t ->
                        MusicRepository.removeOfflineTrack(this, t.id)
                        switchTab("offline")
                    }
                    Toast.makeText(this, "Removida do modo Offline.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun refreshListsTab() {
        val playlists = MusicRepository.getPlaylists(this)
        val active = playlists.firstOrNull { it.id == activePlaylistId } ?: playlists.first()
        activePlaylistId = active.id
        findViewById<Button>(R.id.btnPickList).text = "Lista: ${active.name} (${active.tracks.size}) ▾"
        findViewById<Button>(R.id.btnShowFavs).text = if (showingFavoritesInLists) "Ver Lista" else "Ver Favoritos"

        if (showingFavoritesInLists) {
            val favs = MusicRepository.getFavorites(this)
            tvSectionTitle.text = "Favoritos (${favs.size})"
            showTracks(favs, actionLabel = "🗑") { track ->
                MusicRepository.toggleFavorite(this, track)
                refreshListsTab()
            }
        } else {
            tvSectionTitle.text = "Lista: ${active.name}"
            showTracks(active.tracks, actionLabel = "🗑") { track ->
                MusicRepository.removeFromPlaylist(this, active.id, track.id)
                refreshListsTab()
                Toast.makeText(this, "Removida da lista.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun promptCreatePlaylist() {
        val input = EditText(this).apply { hint = "Ex: Treino, Sertanejo, Churrasco" }
        AlertDialog.Builder(this)
            .setTitle("Criar Nova Lista")
            .setView(input)
            .setPositiveButton("Criar") { _, _ ->
                val created = MusicRepository.createPlaylist(this, input.text.toString())
                activePlaylistId = created.id
                showingFavoritesInLists = false
                if (currentTab == "lists") refreshListsTab()
                Toast.makeText(this, "Lista \"${created.name}\" criada!", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun promptPickActivePlaylist() {
        val playlists = MusicRepository.getPlaylists(this)
        val names = playlists.map { "${it.name} (${it.tracks.size})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Selecionar Lista")
            .setItems(names) { _, which ->
                activePlaylistId = playlists[which].id
                showingFavoritesInLists = false
                refreshListsTab()
            }
            .show()
    }

    private fun promptAddTrackToPlaylist(track: Track) {
        val playlists = MusicRepository.getPlaylists(this)
        if (playlists.size == 1) {
            MusicRepository.addToPlaylist(this, track, playlists.first().id)
            Toast.makeText(this, "Adicionada à lista \"${playlists.first().name}\"", Toast.LENGTH_SHORT).show()
            return
        }
        val names = playlists.map { "${it.name} (${it.tracks.size})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Adicionar à Lista")
            .setItems(names) { _, which ->
                val target = playlists[which]
                MusicRepository.addToPlaylist(this, track, target.id)
                Toast.makeText(this, "Adicionada à lista \"${target.name}\"", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("＋ Nova Lista") { _, _ ->
                val input = EditText(this).apply { hint = "Nome da nova lista" }
                AlertDialog.Builder(this)
                    .setTitle("Nova Lista")
                    .setView(input)
                    .setPositiveButton("Criar e Adicionar") { _, _ ->
                        val created = MusicRepository.createPlaylist(this, input.text.toString())
                        MusicRepository.addToPlaylist(this, track, created.id)
                        Toast.makeText(this, "Adicionada à lista \"${created.name}\"", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
            .show()
    }

    private fun performSearch() {
        val q = etSearch.text.toString().trim()
        if (q.isEmpty()) return
        homeHeaderBox.visibility = View.GONE
        tvSectionTitle.text = "Resultados para \"$q\""
        lifecycleScope.launch {
            if (currentTab == "youtube") {
                val vids = MusicRepository.searchYouTube(q)
                showVideos(vids)
            } else {
                val tracks = MusicRepository.searchTracks(q)
                showTracks(tracks)
            }
        }
    }

    private fun showTracks(
        tracks: List<Track>,
        actionLabel: String = "＋",
        onAction: ((Track) -> Unit)? = null
    ) {
        rvContent.adapter = TrackAdapter(
            tracks,
            actionLabel = actionLabel,
            onClick = { track -> playTrack(track, tracks) },
            onDownload = { track -> downloadTrack(track) },
            onAction = onAction ?: { track -> promptAddTrackToPlaylist(track) }
        )
    }

    private fun showVideos(videos: List<YouTubeVideo>) {
        rvContent.adapter = VideoAdapter(videos) { video ->
            startActivity(Intent(this, YouTubePlayerActivity::class.java).apply {
                putExtra("video_id", video.id)
                putExtra("video_title", video.title)
            })
        }
    }

    private fun playTrack(track: Track, queue: List<Track>) {
        currentQueue = queue
        currentIndex = queue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        currentTrack = track
        currentLyrics = emptyList()
        currentPlainLyrics = ""
        lastLyricIndex = -1

        miniPlayer.visibility = View.VISIBLE
        findViewById<TextView>(R.id.tvMiniTitle).text = track.title
        findViewById<TextView>(R.id.tvMiniArtist).text = track.artist
        findViewById<TextView>(R.id.tvFullTitle).text = track.title
        findViewById<TextView>(R.id.tvFullArtist).text = track.artist
        findViewById<TextView>(R.id.tvLyrics).text = "Carregando letra..."

        Glide.with(this).load(track.cover).placeholder(R.drawable.ic_zyveron_music).into(findViewById(R.id.ivMiniCover))
        Glide.with(this).load(track.cover).placeholder(R.drawable.ic_zyveron_music).into(findViewById(R.id.ivFullCover))

        lifecycleScope.launch {
            val streamUrl = MusicRepository.resolveAudioStreamUrl(track)
            if (streamUrl == null) {
                Toast.makeText(this@MainActivity, "Áudio indisponível para esta faixa.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val uri = if (streamUrl.startsWith("/")) Uri.fromFile(File(streamUrl)) else Uri.parse(streamUrl)
            val meta = MediaMetadata.Builder()
                .setTitle(track.title)
                .setArtist(track.artist)
                .setArtworkUri(if (track.cover.isNotBlank()) Uri.parse(track.cover) else null)
                .build()
            val item = MediaItem.Builder().setUri(uri).setMediaMetadata(meta).build()
            var waitCount = 0
            while (mediaController == null && waitCount < 20) {
                delay(100)
                waitCount++
            }
            mediaController?.apply {
                setMediaItem(item)
                prepare()
                play()
            } ?: Toast.makeText(this@MainActivity, "Serviço de áudio não respondeu.", Toast.LENGTH_SHORT).show()
        }

        lifecycleScope.launch {
            val (synced, plain) = MusicRepository.fetchLyrics(track)
            if (currentTrack?.id != track.id) return@launch
            currentLyrics = synced
            currentPlainLyrics = plain
            renderLyrics(0.0)
        }
    }

    private fun playNext() {
        if (currentQueue.isEmpty()) return
        currentIndex = (currentIndex + 1) % currentQueue.size
        playTrack(currentQueue[currentIndex], currentQueue)
    }

    private fun playPrev() {
        if (currentQueue.isEmpty()) return
        currentIndex = (currentIndex - 1 + currentQueue.size) % currentQueue.size
        playTrack(currentQueue[currentIndex], currentQueue)
    }

    private fun downloadTrack(track: Track) {
        Toast.makeText(this, "Baixando \"${track.title}\" para modo offline...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val saved = MusicRepository.downloadTrackOffline(this@MainActivity, track)
            if (saved != null) {
                Toast.makeText(this@MainActivity, "Salva na aba Offline!", Toast.LENGTH_SHORT).show()
                if (currentTab == "offline") showTracks(MusicRepository.getOfflineTracks(this@MainActivity))
            } else {
                Toast.makeText(this@MainActivity, "Erro ao baixar faixa.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateProgressAndLyrics() {
        val ctrl = mediaController ?: return
        val durMs = ctrl.duration.coerceAtLeast(0L)
        val posMs = ctrl.currentPosition.coerceAtLeast(0L)
        val seek = findViewById<SeekBar>(R.id.seekFull)
        if (durMs > 0) {
            seek.max = (durMs / 1000L).toInt()
            seek.progress = (posMs / 1000L).toInt()
            findViewById<TextView>(R.id.tvDurTime).text = fmtSec((durMs / 1000L).toInt())
        }
        findViewById<TextView>(R.id.tvCurTime).text = fmtSec((posMs / 1000L).toInt())
        if (currentLyrics.isNotEmpty()) {
            renderLyrics(posMs / 1000.0)
        }
    }

    private fun renderLyrics(posSec: Double) {
        val tv = findViewById<TextView>(R.id.tvLyrics)
        if (currentLyrics.isEmpty()) {
            tv.text = if (currentPlainLyrics.isNotBlank()) currentPlainLyrics else "Letra não disponível para esta música."
            return
        }
        var active = -1
        for (i in currentLyrics.indices) {
            if (posSec >= currentLyrics[i].timeSec) active = i else break
        }
        if (active == lastLyricIndex && tv.text.isNotBlank()) return
        lastLyricIndex = active

        val sb = SpannableStringBuilder()
        currentLyrics.forEachIndexed { idx, line ->
            val start = sb.length
            sb.append(line.text).append("\n")
            val color = if (idx == active) 0xFF38BDF8.toInt() else 0xFF94A3B8.toInt()
            sb.setSpan(ForegroundColorSpan(color), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        tv.text = sb
    }

    private fun fmtSec(sec: Int): String = "${sec / 60}:${"%02d".format(sec % 60)}"

    override fun onDestroy() {
        uiHandler.removeCallbacks(progressTicker)
        mediaController?.release()
        mediaController = null
        super.onDestroy()
    }
}

private class GenreAdapter(
    private val items: List<GenreItem>,
    private val onClick: (GenreItem) -> Unit
) : RecyclerView.Adapter<GenreAdapter.VH>() {
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val card: LinearLayout = v.findViewById(R.id.genreCard)
        val title: TextView = v.findViewById(R.id.tvGenreTitle)
    }
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_genre, parent, false))
    override fun getItemCount() = items.size
    override fun onBindViewHolder(holder: VH, position: Int) {
        val g = items[position]
        holder.title.text = g.title
        holder.card.setBackgroundColor(g.colorHex.toInt())
        holder.itemView.setOnClickListener { onClick(g) }
    }
}

private class TrackAdapter(
    private val items: List<Track>,
    private val actionLabel: String,
    private val onClick: (Track) -> Unit,
    private val onDownload: (Track) -> Unit,
    private val onAction: (Track) -> Unit
) : RecyclerView.Adapter<TrackAdapter.VH>() {
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val cover: ImageView = v.findViewById(R.id.ivTrackCover)
        val title: TextView = v.findViewById(R.id.tvTrackTitle)
        val artist: TextView = v.findViewById(R.id.tvTrackArtist)
        val btnDl: Button = v.findViewById(R.id.btnTrackDownload)
        val btnAction: Button = v.findViewById(R.id.btnTrackAction)
    }
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_track, parent, false))
    override fun getItemCount() = items.size
    override fun onBindViewHolder(holder: VH, position: Int) {
        val t = items[position]
        holder.title.text = t.title
        holder.artist.text = t.artist
        holder.btnAction.text = actionLabel
        Glide.with(holder.cover).load(t.cover).placeholder(R.drawable.ic_zyveron_music).into(holder.cover)
        holder.itemView.setOnClickListener { onClick(t) }
        holder.btnDl.setOnClickListener { onDownload(t) }
        holder.btnAction.setOnClickListener { onAction(t) }
    }
}

private class VideoAdapter(
    private val items: List<YouTubeVideo>,
    private val onClick: (YouTubeVideo) -> Unit
) : RecyclerView.Adapter<VideoAdapter.VH>() {
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.ivVideoThumb)
        val title: TextView = v.findViewById(R.id.tvVideoTitle)
        val channel: TextView = v.findViewById(R.id.tvVideoChannel)
    }
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_video, parent, false))
    override fun getItemCount() = items.size
    override fun onBindViewHolder(holder: VH, position: Int) {
        val v = items[position]
        holder.title.text = v.title
        holder.channel.text = listOfNotNull(v.channel.takeIf { it.isNotBlank() }, v.duration.takeIf { it.isNotBlank() }).joinToString(" • ")
        Glide.with(holder.thumb).load(v.thumbnail).into(holder.thumb)
        holder.itemView.setOnClickListener { onClick(v) }
    }
}
