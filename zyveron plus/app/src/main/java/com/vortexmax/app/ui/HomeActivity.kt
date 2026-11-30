package com.vortexmax.app.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.vortexmax.app.R
import com.vortexmax.app.data.DeviceIdentityHelper
import com.vortexmax.app.data.FirebaseDeviceService
import com.vortexmax.app.data.PanelApi
import com.vortexmax.app.data.PlusAuthState
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.SportMatch
import com.vortexmax.app.data.WifiMonitor
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityHomeBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HomeActivity : AppCompatActivity() {
    private lateinit var binding: ActivityHomeBinding

    data class Highlight(val title: String, val poster: String, val isSeries: Boolean, val id: Int, val ext: String)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val cfg = SessionStore.cachedConfig
        if (cfg.logo.isNotBlank()) Glide.with(this).load(cfg.logo).placeholder(R.drawable.vortex_logo).into(binding.homeLogo)
        if (cfg.background.isNotBlank()) Glide.with(this).load(cfg.background).into(binding.homeBackground)
        binding.cardLive.visibility = if (cfg.live_enabled == "0") View.GONE else View.VISIBLE

        binding.cardLive.setOnClickListener { startActivity(Intent(this, LiveTvActivity::class.java)) }
        binding.cardSports.setOnClickListener { startActivity(Intent(this, SportsActivity::class.java)) }
        binding.btnAgenda.setOnClickListener { startActivity(Intent(this, SportsActivity::class.java)) }
        binding.cardMovies.setOnClickListener {
            startActivity(Intent(this, VodActivity::class.java).putExtra("mode", "movies"))
        }
        binding.cardSeries.setOnClickListener {
            startActivity(Intent(this, VodActivity::class.java).putExtra("mode", "series"))
        }
        binding.cardKids.setOnClickListener {
            startActivity(Intent(this, VodActivity::class.java).putExtra("mode", "kids"))
        }
        binding.cardYoutube.setOnClickListener { startActivity(Intent(this, YouTubeActivity::class.java)) }

        binding.btnLogout.setOnClickListener {
            showExitOrAccountDialog()
        }

        binding.recyclerHighlights.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.recyclerSports.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)

        binding.cardLive.requestFocus()
        startClockAndWifiLoop()
        observeFirebaseSession()
        loadHighlightsAndSports()
    }

    private fun observeFirebaseSession() {
        FirebaseDeviceService.startListening(this)
        lifecycleScope.launch {
            var lastLoadedDns = SessionStore.serverUrl(this@HomeActivity)
            var lastLoadedUser = SessionStore.username(this@HomeActivity)
            FirebaseDeviceService.authState.collectLatest { state ->
                when (state) {
                    is PlusAuthState.Blocked, is PlusAuthState.Expired, is PlusAuthState.Unregistered -> {
                        startActivity(Intent(this@HomeActivity, LoginActivity::class.java))
                        finish()
                    }
                    is PlusAuthState.Active -> {
                        XtreamApi.activeFallbackDns = state.fallbackDns
                        if (state.serverDns != lastLoadedDns || state.username != lastLoadedUser) {
                            lastLoadedDns = state.serverDns
                            lastLoadedUser = state.username
                            XtreamApi.clearCache()
                            loadHighlightsAndSports()
                        }
                    }
                    else -> {}
                }
            }
        }
    }

    private fun showExitOrAccountDialog() {
        val state = FirebaseDeviceService.authState.value as? PlusAuthState.Active
        val mac = DeviceIdentityHelper.getVirtualMac(this)
        val key = DeviceIdentityHelper.getDeviceKey(this)
        val serverName = state?.serverName ?: SessionStore.serverName(this)

        val options = mutableListOf("Sair do Aplicativo")
        val playlists = state?.playlists ?: emptyList()
        if (playlists.size > 1) {
            val nextIdx = if ((state?.activePlaylistIndex ?: 0) == 0) 1 else 0
            options.add("Alternar para Lista ${nextIdx + 1} (${playlists[nextIdx].serverName})")
        }
        options.add("Ver MAC / Chave ($mac)")

        AlertDialog.Builder(this)
            .setTitle("Zyveron Plus • $serverName")
            .setItems(options.toTypedArray()) { _, which ->
                val choice = options[which]
                when {
                    choice.startsWith("Sair") -> finishAffinity()
                    choice.startsWith("Alternar") -> {
                        val nextIdx = if ((state?.activePlaylistIndex ?: 0) == 0) 1 else 0
                        XtreamApi.clearCache()
                        FirebaseDeviceService.switchPlaylist(this, nextIdx)
                        Toast.makeText(this, "Alternando para Lista ${nextIdx + 1}...", Toast.LENGTH_SHORT).show()
                    }
                    choice.startsWith("Ver MAC") -> {
                        AlertDialog.Builder(this)
                            .setTitle("Identidade do Dispositivo")
                            .setMessage("MAC: $mac\nDevice Key: $key\nServidor Ativo: $serverName")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun startClockAndWifiLoop() {
        val fmt = SimpleDateFormat("HH:mm · E, dd MMM", Locale("pt", "BR"))
        lifecycleScope.launch {
            while (isActive) {
                binding.homeClock.text = fmt.format(Date())
                val q = WifiMonitor.checkQuality(this@HomeActivity)
                binding.wifiIcon.setColorFilter(ContextCompat.getColor(this@HomeActivity, q.colorRes))
                binding.wifiLabel.text = q.label
                delay(5000)
            }
        }
    }

    private fun loadHighlightsAndSports() {
        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)

        lifecycleScope.launch {
            XtreamApi.loadVod(server, user, pass)
            XtreamApi.loadSeries(server, user, pass)

            val blockedVodCats = XtreamApi.vodCategories.filter { XtreamApi.isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
            val blockedSeriesCats = XtreamApi.seriesCategories.filter { XtreamApi.isAdultCategory(it.category_name) }.map { it.category_id }.toSet()

            val movies = XtreamApi.vodItems
                .filter { !blockedVodCats.contains(it.category_id) && !XtreamApi.isAdultCategory(it.name) }
                .take(4)
                .map { Highlight(it.name, it.stream_icon, false, it.stream_id, it.container_extension) }

            val series = XtreamApi.seriesItems
                .filter { !blockedSeriesCats.contains(it.category_id) && !XtreamApi.isAdultCategory(it.name) }
                .take(4)
                .map { Highlight(it.name, it.cover, true, it.series_id, "mp4") }

            val highlights = movies + series
            binding.recyclerHighlights.adapter = HighlightAdapter(highlights) { item ->
                if (item.isSeries) {
                    startActivity(Intent(this@HomeActivity, SeriesDetailActivity::class.java).putExtra("series_id", item.id).putExtra("title", item.title))
                } else {
                    val url = XtreamApi.vodStreamUrl(server, user, pass, item.id, item.ext)
                    startActivity(Intent(this@HomeActivity, PlayerActivity::class.java).putExtra("url", url).putExtra("title", item.title))
                }
            }
        }

        lifecycleScope.launch {
            val cfg = SessionStore.cachedConfig
            val today = PanelApi.fetchSports(cfg.sports_api_url)
            val tomorrow = PanelApi.fetchSports(cfg.sports_tomorrow_api_url)
            val all = (today + tomorrow).take(12)
            binding.recyclerSports.adapter = SportAdapter(all)
        }
    }

    class HighlightAdapter(
        private val items: List<Highlight>,
        private val onClick: (Highlight) -> Unit
    ) : RecyclerView.Adapter<HighlightAdapter.VH>() {
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val img: ImageView = v.findViewById(R.id.posterImage)
            val title: TextView = v.findViewById(R.id.posterTitle)
        }
        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_highlight_card, p, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(h: VH, pos: Int) {
            val it = items[pos]
            h.title.text = it.title
            Glide.with(h.img).load(it.poster).placeholder(R.drawable.vortex_logo).into(h.img)
            h.itemView.setOnClickListener { _ -> onClick(it) }
        }
    }

    class SportAdapter(private val items: List<SportMatch>) : RecyclerView.Adapter<SportAdapter.VH>() {
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val league: TextView = v.findViewById(R.id.sportLeague)
            val vs: TextView = v.findViewById(R.id.sportVs)
            val time: TextView = v.findViewById(R.id.sportTime)
            val home: ImageView = v.findViewById(R.id.logoHome)
            val away: ImageView = v.findViewById(R.id.logoAway)
        }
        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_sport_card, p, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(h: VH, pos: Int) {
            val m = items[pos]
            h.league.text = m.campeonato ?: m.league ?: m.competicao ?: "Futebol"
            val homeName = m.time_casa ?: m.casa ?: m.home ?: "Casa"
            val awayName = m.time_fora ?: m.fora ?: m.away ?: "Fora"
            h.vs.text = "$homeName x $awayName"
            h.time.text = m.horario ?: m.hora ?: m.time ?: ""
            Glide.with(h.home).load(m.escudo_casa ?: m.logo_casa ?: m.home_logo).into(h.home)
            Glide.with(h.away).load(m.escudo_fora ?: m.logo_fora ?: m.away_logo).into(h.away)
        }
    }
}
