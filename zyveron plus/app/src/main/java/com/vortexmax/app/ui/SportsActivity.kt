package com.vortexmax.app.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.vortexmax.app.data.PanelApi
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.SportMatch
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityListBinding
import kotlinx.coroutines.launch

class SportsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityListBinding
    private lateinit var gridLayoutManager: GridLayoutManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val todayOnly = intent.getBooleanExtra("today_only", false)
        binding.listHeader.text = if (todayOnly) "Jogos de Hoje (Ao Vivo e Programação)" else "Agenda de Jogos (Hoje e Amanhã)"
        TvUiHelpers.applyActionButtonFocus(binding.btnListBack, "#1E293B", "#0EA5E9", "#475569")
        TvUiHelpers.applyActionButtonFocus(binding.btnListHome, "#0284C7", "#0EA5E9", "#38BDF8")

        binding.btnListBack.setOnClickListener { finish() }
        binding.btnListHome.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        gridLayoutManager = GridLayoutManager(this, calcSpanCount())
        binding.recyclerList.layoutManager = gridLayoutManager

        val cfg = SessionStore.cachedConfig
        lifecycleScope.launch {
            val raw = PanelApi.fetchSports(cfg.sports_api_url)
            val matches = if (todayOnly) {
                val filtered = raw.filter { m ->
                    val h = (m.horario ?: m.hora ?: m.time ?: "").lowercase()
                    h.contains("ao vivo") || h.contains("hoje") || h.contains("encerrado")
                }
                if (filtered.isNotEmpty()) filtered else raw
            } else raw

            if (matches.isEmpty()) {
                Toast.makeText(this@SportsActivity, "Nenhum jogo encontrado no momento.", Toast.LENGTH_SHORT).show()
            }
            binding.recyclerList.adapter = HomeActivity.SportAdapter(matches) { match ->
                openMatchBroadcast(match)
            }
            binding.recyclerList.post {
                binding.recyclerList.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::gridLayoutManager.isInitialized) {
            gridLayoutManager.spanCount = calcSpanCount()
        }
    }

    private fun calcSpanCount(): Int {
        val sw = resources.configuration.screenWidthDp
        return when {
            sw < 520 -> 1
            sw < 840 -> 2
            else -> 3
        }
    }

    private fun openMatchBroadcast(match: SportMatch) {
        val home = match.time_casa ?: match.casa ?: match.home ?: ""
        val away = match.time_fora ?: match.fora ?: match.away ?: ""
        val horario = (match.horario ?: match.hora ?: match.time ?: "").trim()
        val low = horario.lowercase()
        val isLiveNow = low.contains("ao vivo") && !low.contains("encerrado")

        if (!isLiveNow) {
            val msg = if (low.contains("encerrado")) {
                "🏁 Jogo encerrado: $home x $away ($horario)"
            } else {
                "📅 Jogo programado: $home x $away • $horario"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            return
        }

        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        Toast.makeText(this, "📺 Buscando transmissão ao vivo de $home x $away...", Toast.LENGTH_SHORT).show()

        lifecycleScope.launch {
            if (XtreamApi.liveChannels.isEmpty()) {
                XtreamApi.loadLive(server, user, pass)
            }
            val channels = XtreamApi.findLiveChannelsForMatch(match)
            if (channels.isNotEmpty()) {
                val chosen = channels.first()
                XtreamApi.activeLivePlaylist = channels
                XtreamApi.activeLiveMode = "sports"
                Toast.makeText(this@SportsActivity, "▶ Abrindo ${chosen.name}", Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(this@SportsActivity, PlayerActivity::class.java)
                        .putExtra("mode", "live")
                        .putExtra("stream_id", chosen.stream_id)
                        .putExtra("url", XtreamApi.liveStreamUrl(server, user, pass, chosen.stream_id))
                        .putExtra("title", chosen.name)
                        .putExtra("cover", chosen.stream_icon)
                )
            } else {
                val broadcast = match.canais?.takeIf { it.isNotBlank() } ?: match.channel?.takeIf { it.isNotBlank() }
                val info = if (!broadcast.isNullOrBlank()) " ($broadcast)" else ""
                Toast.makeText(
                    this@SportsActivity,
                    "Transmissão ao vivo$info não encontrada na lista IPTV.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
