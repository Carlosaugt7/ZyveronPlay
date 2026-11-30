package com.vortexmax.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityListBinding
import kotlinx.coroutines.launch

class SeriesDetailActivity : AppCompatActivity() {
    private lateinit var binding: ActivityListBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val seriesId = intent.getIntExtra("series_id", 0)
        val title = intent.getStringExtra("title") ?: "Série"
        binding.listHeader.text = title
        binding.recyclerList.layoutManager = LinearLayoutManager(this)

        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            val eps = XtreamApi.loadSeriesEpisodes(server, user, pass, seriesId)
            val labels = eps.map { "T${it.season} · Ep ${it.episode_num} — ${it.title}" }
            binding.recyclerList.adapter = LiveTvActivity.SimpleRowAdapter(labels) { idx ->
                val ep = eps[idx]
                val url = XtreamApi.seriesStreamUrl(server, user, pass, ep.id, ep.container_extension)
                startActivity(Intent(this@SeriesDetailActivity, PlayerActivity::class.java).putExtra("url", url).putExtra("title", "$title · ${ep.title}"))
            }
        }
    }
}
