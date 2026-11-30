package com.vortexmax.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.vortexmax.app.R
import com.vortexmax.app.data.LiveChannel
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.data.XtreamCategory
import com.vortexmax.app.databinding.ActivityLiveTvBinding
import kotlinx.coroutines.launch

class LiveTvActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLiveTvBinding
    private var previewPlayer: ExoPlayer? = null
    private var selectedChannel: LiveChannel? = null
    private var currentChannels: List<LiveChannel> = emptyList()
    private var selectedIndex: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLiveTvBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recyclerCategories.layoutManager = LinearLayoutManager(this)
        binding.recyclerChannels.layoutManager = LinearLayoutManager(this)

        val exo = ExoPlayer.Builder(this).build()
        previewPlayer = exo
        binding.previewPlayerView.player = exo

        binding.btnFullscreen.setOnClickListener { openFullscreen() }
        binding.previewPlayerView.setOnClickListener { openFullscreen() }

        val filterMode = intent.getStringExtra("filter") ?: "all"
        binding.liveCategoriesHeader.text = when (filterMode) {
            "sports" -> "Esportes & Lutas"
            "music" -> "Música, Shows & Lives"
            "today_games" -> "Jogos de Hoje"
            else -> "Categorias"
        }

        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            XtreamApi.loadLive(server, user, pass)
            val (cats, filteredBase) = XtreamApi.filterLiveByMode(filterMode)

            if (filteredBase.isEmpty() && filterMode == "today_games") {
                android.widget.Toast.makeText(
                    this@LiveTvActivity,
                    "Sem canais de Jogos do Dia na lista — exibindo Agenda de Hoje",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
                startActivity(Intent(this@LiveTvActivity, SportsActivity::class.java).putExtra("today_only", true))
                finish()
                return@launch
            }

            if (filteredBase.isEmpty()) {
                android.widget.Toast.makeText(
                    this@LiveTvActivity,
                    "Nenhum canal encontrado nesta categoria da lista.",
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }

            binding.recyclerCategories.adapter = SimpleRowAdapter(cats.map { it.category_name }) { idx ->
                val cat = cats[idx]
                val filtered = if (cat.category_id.isBlank()) filteredBase
                else filteredBase.filter { it.category_id == cat.category_id }
                showChannels(filtered)
            }
            showChannels(filteredBase)
        }
    }

    private fun showChannels(channels: List<LiveChannel>) {
        currentChannels = channels
        binding.recyclerChannels.adapter = SimpleRowAdapter(channels.map { it.name }) { idx ->
            val ch = channels[idx]
            selectedIndex = idx
            if (selectedChannel?.stream_id == ch.stream_id) {
                openFullscreen()
            } else {
                startPreview(ch)
            }
        }
        if (channels.isNotEmpty() && selectedChannel == null) {
            selectedIndex = 0
            startPreview(channels.first())
        }
    }

    private fun startPreview(ch: LiveChannel) {
        selectedChannel = ch
        binding.previewTitle.text = ch.name
        val url = XtreamApi.liveStreamUrl(
            SessionStore.serverUrl(this),
            SessionStore.username(this),
            SessionStore.password(this),
            ch.stream_id
        )
        previewPlayer?.apply {
            setMediaItem(MediaItem.fromUri(url))
            prepare()
            play()
        }
    }

    private fun openFullscreen() {
        val ch = selectedChannel ?: return
        previewPlayer?.pause()
        XtreamApi.activeLivePlaylist = currentChannels
        val idx = currentChannels.indexOfFirst { it.stream_id == ch.stream_id }.let { if (it >= 0) it else selectedIndex }
        val url = XtreamApi.liveStreamUrl(
            SessionStore.serverUrl(this),
            SessionStore.username(this),
            SessionStore.password(this),
            ch.stream_id
        )
        startActivity(
            Intent(this, PlayerActivity::class.java)
                .putExtra("url", url)
                .putExtra("title", ch.name)
                .putExtra("mode", "live")
                .putExtra("channel_index", idx)
        )
    }

    override fun onStop() {
        previewPlayer?.pause()
        super.onStop()
    }

    override fun onDestroy() {
        previewPlayer?.release()
        previewPlayer = null
        super.onDestroy()
    }

    class SimpleRowAdapter(
        private val items: List<String>,
        private val onClick: (Int) -> Unit
    ) : RecyclerView.Adapter<SimpleRowAdapter.VH>() {
        class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)
        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_text_row, p, false) as TextView)
        override fun getItemCount() = items.size
        override fun onBindViewHolder(h: VH, pos: Int) {
            h.tv.text = items[pos]
            h.tv.setOnClickListener { onClick(pos) }
        }
    }
}
