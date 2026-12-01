package com.vortexmax.app.ui

import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.vortexmax.app.R
import com.vortexmax.app.data.FavoritesManager
import com.vortexmax.app.data.FirebaseDeviceService
import com.vortexmax.app.data.PanelApi
import com.vortexmax.app.data.PlusAuthState
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.SportMatch
import com.vortexmax.app.data.WeatherService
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
    private var currentFeaturedMatch: SportMatch? = null

    data class Highlight(val title: String, val poster: String, val isSeries: Boolean, val id: Int, val ext: String)

    data class NavButtonItem(
        val id: String,
        val title: String,
        val iconRes: Int,
        val ringColorHex: String,
        val centerColorHex: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyRoundedClipping(binding.bannerImage, 12f)
        binding.homeServerName.text = SessionStore.serverName(this)

        setupHeaderButtons()
        setupNavCarousel()
        setupBottomSection()
        applyResponsiveHomeLayout()

        startClockAndWifiLoop()
        loadWeather()
        observeFirebaseSession()
        loadHighlightsAndSports()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveHomeLayout()
    }

    private fun applyResponsiveHomeLayout() {
        val sw = resources.configuration.screenWidthDp
        val d = resources.displayMetrics.density
        val compact = sw < 650

        binding.bannerContainer.layoutParams = (binding.bannerContainer.layoutParams as LinearLayout.LayoutParams).apply {
            height = ((if (compact) 115 else 152) * d).toInt()
        }
        binding.homeBottomColumns.orientation = if (compact) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL

        binding.homeHighlightsCol.layoutParams = LinearLayout.LayoutParams(
            if (compact) ViewGroup.LayoutParams.MATCH_PARENT else 0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (compact) 0f else 1.22f
        ).apply {
            marginEnd = if (compact) 0 else (14 * d).toInt()
        }

        binding.homeAgendaCol.layoutParams = LinearLayout.LayoutParams(
            if (compact) ViewGroup.LayoutParams.MATCH_PARENT else 0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (compact) 0f else 1f
        ).apply {
            topMargin = if (compact) (14 * d).toInt() else 0
        }
    }

    private fun attachFocusScale(vararg views: View) {
        for (view in views) {
            view.setOnFocusChangeListener { v, hasFocus ->
                val s = if (hasFocus) 1.06f else 1.0f
                v.animate().scaleX(s).scaleY(s).setDuration(110).start()
            }
        }
    }

    private fun applyRoundedClipping(view: View, radiusDp: Float) {
        val px = radiusDp * resources.displayMetrics.density
        view.clipToOutline = true
        view.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, outline: Outline) {
                outline.setRoundRect(0, 0, v.width, v.height, px)
            }
        }
    }

    private fun setupHeaderButtons() {
        binding.btnRefreshHome.setOnClickListener {
            android.widget.Toast.makeText(this, "🔄 Sincronizando listas e placares...", android.widget.Toast.LENGTH_SHORT).show()
            lifecycleScope.launch {
                FirebaseDeviceService.checkDeviceOnce(this@HomeActivity)
                XtreamApi.clearCache()
                loadWeather(forceRefresh = true)
                loadHighlightsAndSports()
            }
        }
        binding.wifiBadge.setOnClickListener {
            val st = WifiMonitor.checkStatus(this)
            val srv = SessionStore.serverName(this)
            android.widget.Toast.makeText(
                this,
                "Rede: ${st.statusText} (${st.detailText}) • Servidor: $srv",
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
        binding.weatherBadge.setOnClickListener {
            android.widget.Toast.makeText(this, "⛅ Atualizando clima...", android.widget.Toast.LENGTH_SHORT).show()
            loadWeather(forceRefresh = true)
        }
        binding.btnAccounts.setOnClickListener { startActivity(Intent(this, AccountsActivity::class.java)) }
        binding.btnSettings.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        binding.btnLogout.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Sair do Aplicativo")
                .setMessage("Deseja realmente sair do Zyveron Plus?")
                .setPositiveButton("Sim, Sair") { _, _ -> finishAffinity() }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        attachFocusScale(
            binding.wifiBadge,
            binding.btnRefreshHome,
            binding.weatherBadge,
            binding.btnSettings,
            binding.btnAccounts,
            binding.btnLogout
        )
    }

    private fun setupNavCarousel() {
        val cfg = SessionStore.cachedConfig
        val items = mutableListOf<NavButtonItem>()
        if (cfg.live_enabled != "0") {
            items.add(NavButtonItem("live", "TV AO VIVO", R.drawable.ic_nav_livetv, "#00D4FF", "#0A2B4C"))
        }
        items.add(NavButtonItem("movies", "FILMES", R.drawable.ic_nav_movies, "#3B82F6", "#0D2454"))
        items.add(NavButtonItem("series", "SÉRIES", R.drawable.ic_nav_series, "#C026D3", "#31104E"))
        items.add(NavButtonItem("kids", "KIDS", R.drawable.ic_nav_kids, "#EC4899", "#421236"))
        items.add(NavButtonItem("sports", "ESPORTES", R.drawable.ic_nav_sports, "#22C55E", "#0B3522"))
        items.add(NavButtonItem("novelas", "NOVELAS", R.drawable.ic_nav_novelas, "#F59E0B", "#3F2608"))
        items.add(NavButtonItem("music", "MÚSICA", R.drawable.ic_nav_music, "#14B8A6", "#0B3438"))
        items.add(NavButtonItem("youtube", "YouTube", R.drawable.ic_nav_youtube, "#EF4444", "#5C1216"))

        val lm = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.recyclerNavCircles.layoutManager = lm
        binding.recyclerNavCircles.adapter = NavCircleAdapter(items) { nav ->
            when (nav.id) {
                "live" -> startActivity(Intent(this, LiveTvActivity::class.java).putExtra("filter", "all"))
                "movies" -> startActivity(Intent(this, VodActivity::class.java).putExtra("mode", "movies"))
                "series" -> startActivity(Intent(this, VodActivity::class.java).putExtra("mode", "series"))
                "sports" -> startActivity(Intent(this, LiveTvActivity::class.java).putExtra("filter", "sports"))
                "novelas" -> startActivity(Intent(this, VodActivity::class.java).putExtra("mode", "novelas"))
                "music" -> startActivity(Intent(this, LiveTvActivity::class.java).putExtra("filter", "music"))
                "youtube" -> startActivity(Intent(this, YouTubeActivity::class.java))
                "kids" -> startActivity(Intent(this, VodActivity::class.java).putExtra("mode", "kids"))
            }
        }

        binding.btnNavLeft.setOnClickListener {
            binding.recyclerNavCircles.smoothScrollBy(-240, 0)
        }
        binding.btnNavRight.setOnClickListener {
            binding.recyclerNavCircles.smoothScrollBy(240, 0)
        }
        binding.recyclerNavCircles.post {
            binding.recyclerNavCircles.getChildAt(0)?.requestFocus()
        }
    }

    private fun setupBottomSection() {
        binding.recyclerHighlights.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.btnSeeMoreHighlights.setOnClickListener {
            startActivity(Intent(this, VodActivity::class.java).putExtra("mode", "movies"))
        }
        binding.btnSeeAllAgenda.setOnClickListener {
            startActivity(Intent(this, SportsActivity::class.java))
        }
        binding.btnAgenda.setOnClickListener {
            startActivity(Intent(this, SportsActivity::class.java))
        }
        binding.btnTodayGames.setOnClickListener {
            startActivity(Intent(this, LiveTvActivity::class.java).putExtra("filter", "today_games"))
        }
        binding.featuredMatchCard.setOnClickListener {
            openFeaturedMatchStream()
        }
        TvUiHelpers.applyActionButtonFocus(binding.btnAgenda, "#0284C7", "#0EA5E9", "#38BDF8", radiusDp = 8f)
        TvUiHelpers.applyActionButtonFocus(binding.btnTodayGames, "#0284C7", "#0EA5E9", "#38BDF8", radiusDp = 10f)
        attachFocusScale(
            binding.btnNavLeft,
            binding.btnNavRight,
            binding.btnSeeMoreHighlights,
            binding.btnSeeAllAgenda,
            binding.featuredMatchCard
        )
    }

    private fun openFeaturedMatchStream() {
        val match = currentFeaturedMatch
        if (match == null) {
            startActivity(Intent(this, SportsActivity::class.java))
            return
        }
        val homeName = match.time_casa ?: match.casa ?: match.home ?: ""
        val awayName = match.time_fora ?: match.fora ?: match.away ?: ""
        Toast.makeText(this, "📺 Buscando transmissão: $homeName x $awayName...", Toast.LENGTH_SHORT).show()

        val server = SessionStore.serverUrl(this)
        val user = SessionStore.username(this)
        val pass = SessionStore.password(this)
        lifecycleScope.launch {
            if (XtreamApi.liveChannels.isEmpty()) {
                XtreamApi.loadLive(server, user, pass)
            }
            val channels = XtreamApi.findLiveChannelsForMatch(match)
            if (channels.isNotEmpty()) {
                val chosen = channels.first()
                XtreamApi.activeLivePlaylist = channels
                XtreamApi.activeLiveMode = "sports"
                Toast.makeText(this@HomeActivity, "▶ Abrindo ${chosen.name}", Toast.LENGTH_SHORT).show()
                startActivity(
                    Intent(this@HomeActivity, PlayerActivity::class.java)
                        .putExtra("mode", "live")
                        .putExtra("stream_id", chosen.stream_id)
                        .putExtra("url", XtreamApi.liveStreamUrl(server, user, pass, chosen.stream_id))
                        .putExtra("title", chosen.name)
                        .putExtra("cover", chosen.stream_icon)
                )
            } else {
                Toast.makeText(this@HomeActivity, "Abrindo Agenda completa de jogos...", Toast.LENGTH_SHORT).show()
                startActivity(Intent(this@HomeActivity, SportsActivity::class.java))
            }
        }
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
                        binding.homeServerName.text = state.serverName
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

    private fun startClockAndWifiLoop() {
        val timeFmt = SimpleDateFormat("HH:mm", Locale("pt", "BR"))
        val dateFmt = SimpleDateFormat("E, dd MMM", Locale("pt", "BR"))
        lifecycleScope.launch {
            while (isActive) {
                val now = Date()
                binding.homeClock.text = timeFmt.format(now)
                binding.homeDate.text = dateFmt.format(now).replace(".", "")

                val status = WifiMonitor.checkStatus(this@HomeActivity)
                binding.wifiIcon.setColorFilter(ContextCompat.getColor(this@HomeActivity, status.quality.colorRes))
                binding.wifiLabel.text = status.statusText
                binding.wifiPercent.text = status.detailText
                delay(5000)
            }
        }
    }

    private var sportsTickerJob: kotlinx.coroutines.Job? = null

    private fun loadWeather(forceRefresh: Boolean = false) {
        lifecycleScope.launch {
            val info = WeatherService.fetchCurrentWeather(this@HomeActivity, forceRefresh)
            if (info != null) {
                binding.weatherEmoji.text = info.iconEmoji
                binding.weatherTemp.text = info.tempLabel
                binding.weatherCity.text = info.cityLabel
            } else {
                binding.weatherTemp.text = "--°C"
                binding.weatherCity.text = "Clima"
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

            val vodCatMap = XtreamApi.vodCategories.associateBy { it.category_id }
            val seriesCatMap = XtreamApi.seriesCategories.associateBy { it.category_id }

            val movies = XtreamApi.vodItems
                .filter { item ->
                    val cName = vodCatMap[item.category_id]?.category_name.orEmpty()
                    !XtreamApi.isAdultCategory(cName) && !XtreamApi.isAdultCategory(item.name)
                }
                .take(4)
                .map { Highlight(it.name, it.stream_icon, false, it.stream_id, it.container_extension) }

            val series = XtreamApi.seriesItems
                .filter { item ->
                    val cName = seriesCatMap[item.category_id]?.category_name.orEmpty()
                    !XtreamApi.isAdultCategory(cName) && !XtreamApi.isAdultCategory(item.name)
                }
                .take(4)
                .map { Highlight(it.name, it.cover, true, it.series_id, "mp4") }

            val highlights = (movies.take(2) + series.take(2) + movies.drop(2) + series.drop(2)).take(6)
            binding.recyclerHighlights.adapter = HighlightAdapter(
                items = highlights,
                onLongPress = { item ->
                    val type = if (item.isSeries) FavoritesManager.TYPE_SERIES else FavoritesManager.TYPE_VOD
                    val nowFav = FavoritesManager.toggle(this@HomeActivity, type, item.id)
                    Toast.makeText(
                        this@HomeActivity,
                        if (nowFav) "⭐ ${item.title} adicionado aos Favoritos!" else "${item.title} removido dos Favoritos.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            ) { item ->
                if (item.isSeries) {
                    startActivity(
                        Intent(this@HomeActivity, SeriesDetailActivity::class.java)
                            .putExtra("series_id", item.id)
                            .putExtra("title", item.title)
                            .putExtra("cover", item.poster)
                    )
                } else {
                    startActivity(
                        Intent(this@HomeActivity, MovieDetailActivity::class.java)
                            .putExtra("vod_id", item.id)
                            .putExtra("title", item.title)
                            .putExtra("cover", item.poster)
                            .putExtra("ext", item.ext)
                    )
                }
            }
        }

        sportsTickerJob?.cancel()
        sportsTickerJob = lifecycleScope.launch {
            val cfg = SessionStore.cachedConfig
            val all = PanelApi.fetchSports(cfg.sports_api_url)
            if (all.isEmpty()) {
                bindFeaturedMatch(null, 0, 0)
                return@launch
            }
            val displayList = all.take(15)
            var idx = 0
            while (isActive) {
                bindFeaturedMatch(displayList[idx], idx + 1, displayList.size)
                delay(5000)
                idx = (idx + 1) % displayList.size
            }
        }
    }

    private fun bindFeaturedMatch(match: SportMatch?, pos: Int, total: Int) {
        currentFeaturedMatch = match
        if (match == null) {
            binding.featuredLeague.text = "⚽ Agenda de Jogos"
            binding.featuredTeamHome.text = "Confira a"
            binding.featuredTeamAway.text = "Programação"
            binding.featuredScore.text = "VS"
            binding.featuredStatusBadge.text = "AGENDA"
            binding.featuredChannelHint.visibility = View.GONE
            return
        }

        val league = match.campeonato ?: match.league ?: match.competicao ?: "Campeonato"
        val homeName = match.time_casa ?: match.casa ?: match.home ?: "Casa"
        val awayName = match.time_fora ?: match.fora ?: match.away ?: "Fora"
        val horario = match.horario ?: match.hora ?: match.time ?: "Em breve"

        val counter = if (total > 1) " ($pos/$total)" else ""
        binding.featuredLeague.text = "⚽ $league$counter"
        binding.featuredTeamHome.text = homeName.uppercase()
        binding.featuredTeamAway.text = awayName.uppercase()

        Glide.with(this).load(match.escudo_casa ?: match.logo_casa ?: match.home_logo).into(binding.featuredLogoHome)
        Glide.with(this).load(match.escudo_fora ?: match.logo_fora ?: match.away_logo).into(binding.featuredLogoAway)

        val parts = horario.split("•").map { it.trim() }
        val isLiveNow = horario.contains("AO VIVO", ignoreCase = true)
        if ((isLiveNow || horario.contains("Encerrado", ignoreCase = true)) && parts.size >= 2) {
            binding.featuredScore.text = parts[1].replace("x", "-")
            binding.featuredStatusBadge.text = if (isLiveNow) "((•)) AO VIVO" else "ENCERRADO"
        } else {
            binding.featuredScore.text = "VS"
            binding.featuredStatusBadge.text = horario.uppercase()
        }

        val broadcast = match.canais?.takeIf { it.isNotBlank() } ?: match.channel?.takeIf { it.isNotBlank() }
        if (!broadcast.isNullOrBlank()) {
            binding.featuredChannelHint.text = "📺 $broadcast • OK p/ assistir"
            binding.featuredChannelHint.visibility = View.VISIBLE
        } else if (isLiveNow) {
            binding.featuredChannelHint.text = "📺 OK para abrir transmissão"
            binding.featuredChannelHint.visibility = View.VISIBLE
        } else {
            binding.featuredChannelHint.visibility = View.GONE
        }
    }

    class NavCircleAdapter(
        private val items: List<NavButtonItem>,
        private val onClick: (NavButtonItem) -> Unit
    ) : RecyclerView.Adapter<NavCircleAdapter.VH>() {
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val ring: FrameLayout = v.findViewById(R.id.navCircleRing)
            val icon: ImageView = v.findViewById(R.id.navCircleIcon)
            val title: TextView = v.findViewById(R.id.navCircleTitle)
        }

        override fun onCreateViewHolder(p: ViewGroup, t: Int) =
            VH(LayoutInflater.from(p.context).inflate(R.layout.item_nav_circle, p, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val item = items[pos]
            h.title.text = item.title
            h.icon.setImageResource(item.iconRes)
            h.ring.background = buildNeonRingDrawable(item.ringColorHex, item.centerColorHex, h.ring.resources.displayMetrics.density)

            h.itemView.setOnFocusChangeListener { v, hasFocus ->
                val scale = if (hasFocus) 1.12f else 1.0f
                v.animate().scaleX(scale).scaleY(scale).setDuration(140).start()
                h.title.setTextColor(if (hasFocus) Color.parseColor("#38BDF8") else Color.parseColor("#F3F7FF"))
            }
            h.itemView.setOnClickListener { onClick(item) }
        }

        private fun buildNeonRingDrawable(ringHex: String, centerHex: String, density: Float): StateListDrawable {
            val ringColor = Color.parseColor(ringHex)
            val centerColor = Color.parseColor(centerHex)

            val normal = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(centerColor, Color.parseColor("#081124"))).apply {
                shape = GradientDrawable.OVAL
                setStroke((2.5f * density).toInt(), ringColor)
            }
            val focused = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(ringColor, centerColor)).apply {
                shape = GradientDrawable.OVAL
                setStroke((3.5f * density).toInt(), Color.WHITE)
            }

            return StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), focused)
                addState(intArrayOf(), normal)
            }
        }
    }

    class HighlightAdapter(
        private val items: List<Highlight>,
        private val onLongPress: ((Highlight) -> Unit)? = null,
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
            val r = 9f * h.img.resources.displayMetrics.density
            h.img.clipToOutline = true
            h.img.outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, r)
                }
            }
            Glide.with(h.img).load(it.poster).placeholder(R.drawable.vortex_logo).into(h.img)
            h.itemView.setOnFocusChangeListener { v, hasFocus ->
                val s = if (hasFocus) 1.05f else 1.0f
                v.animate().scaleX(s).scaleY(s).setDuration(110).start()
            }
            h.itemView.setOnClickListener { _ -> onClick(it) }
            if (onLongPress != null) {
                TvUiHelpers.attachLongPressOk(h.itemView) { onLongPress.invoke(it) }
            }
        }
    }

    class SportAdapter(
        private val items: List<SportMatch>,
        private val onClick: ((SportMatch) -> Unit)? = null
    ) : RecyclerView.Adapter<SportAdapter.VH>() {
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
            val leagueLabel = m.campeonato ?: m.league ?: m.competicao ?: "Futebol"
            val chHint = m.canais?.takeIf { it.isNotBlank() } ?: m.channel?.takeIf { it.isNotBlank() }
            h.league.text = if (!chHint.isNullOrBlank()) "$leagueLabel • 📺 $chHint" else leagueLabel
            val homeName = m.time_casa ?: m.casa ?: m.home ?: "Casa"
            val awayName = m.time_fora ?: m.fora ?: m.away ?: "Fora"
            h.vs.text = "$homeName x $awayName"
            h.time.text = m.horario ?: m.hora ?: m.time ?: ""
            Glide.with(h.home).load(m.escudo_casa ?: m.logo_casa ?: m.home_logo).into(h.home)
            Glide.with(h.away).load(m.escudo_fora ?: m.logo_fora ?: m.away_logo).into(h.away)
            h.itemView.setOnFocusChangeListener { v, hasFocus ->
                val s = if (hasFocus) 1.05f else 1.0f
                v.animate().scaleX(s).scaleY(s).setDuration(110).start()
            }
            h.itemView.setOnClickListener { onClick?.invoke(m) }
        }
    }
}
