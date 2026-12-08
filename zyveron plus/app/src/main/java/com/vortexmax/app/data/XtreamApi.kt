package com.vortexmax.app.data

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URLEncoder

data class XtreamCategory(
    val category_id: String = "",
    val category_name: String = ""
)

data class LiveChannel(
    val stream_id: Int = 0,
    val name: String = "",
    val stream_icon: String = "",
    val category_id: String = ""
)

data class VodItem(
    val stream_id: Int = 0,
    val name: String = "",
    val stream_icon: String = "",
    val category_id: String = "",
    val rating: String = "",
    val container_extension: String = "mp4"
)

data class SeriesItem(
    val series_id: Int = 0,
    val name: String = "",
    val cover: String = "",
    val category_id: String = "",
    val rating: String = "",
    val plot: String = ""
)

data class EpisodeItem(
    val id: String = "",
    val episode_num: Int = 1,
    val title: String = "",
    val container_extension: String = "mp4",
    val season: Int = 1
)

data class VodDetailInfo(
    val title: String = "",
    val cover: String = "",
    val backdrop: String = "",
    val plot: String = "",
    val genre: String = "",
    val releaseDate: String = "",
    val duration: String = "",
    val rating: String = "",
    val cast: String = "",
    val director: String = ""
)

data class SeriesDetailInfo(
    val title: String = "",
    val cover: String = "",
    val backdrop: String = "",
    val plot: String = "",
    val genre: String = "",
    val releaseDate: String = "",
    val rating: String = "",
    val cast: String = "",
    val episodes: List<EpisodeItem> = emptyList()
)

object XtreamApi {
    private val gson = Gson()
    private val adultKeywords = listOf(
        "adult", "adulto", "adulta", "xxx", "+18", "18+", "porn", "erotic", "erótico",
        "sexo", "sexhot", "sexy", "hentai", "hot ", "playboy", "venus", "penthouse",
        "brazzers", "priv", "spicy", "nude", "xvideos", "onlyfans"
    )
    private val kidsKeywords = listOf("kid", "infantil", "desenho", "crian", "animac", "animaç", "animation", "cartoon", "nick", "gloob", "discovery kids", "disney junior", "disney channel")
    private val kidsMoviesKeywords = listOf("infantil", "animaç", "animac", "animation", "desenho", "kids", "crian")
    private val kidsSeriesKeywords = listOf("anime", "animes", "animaç", "animac", "animation")
    private val internationalKeywords = listOf(
        "internacional", "internacionais", "international", "usa", "eua", "portugal",
        "espanha", "latino", "hispan", "english", "uk", "italia", "frança", "france", "alemanh"
    )
    private val sportsKeywords = listOf(
        "esport", "sport", "futebol", "football", "soccer", "premiere", "sportv",
        "espn", "cazé", "caze", "combate", "ufc", "luta", "fight", "boxe", "mma",
        "wwe", "nba", "nfl", "dazn", "bandsports", "fox sports", "tnt sports",
        "nosso futebol", "paramount", "goat", "f1", "formula", "tenis", "tênis",
        "jogos", "jogo do dia", "ppv", "pay-per-view", "max & disney", "max&disney", "disney+"
    )
    private val todayGamesKeywords = listOf(
        "jogo", "jogos", "ao vivo hoje", "ppv", "pay-per-view", "premiere",
        "brasileir", "paulist", "carioca", "libertadores", "sul-americana",
        "champions", "copa do brasil", "cazé", "caze", "paramount",
        "nosso futebol", "sportv", "espn", "tnt sports", "max & disney", "max&disney"
    )
    private val novelaKeywords = listOf(
        "novela", "dorama", "k-drama", "kdrama", "c-drama", "cdrama",
        "reelshort", "reel short", "reelsshorts", "reels short",
        "dramashort", "drama curto", "dramas curtos", "short drama",
        "microdrama", "minidrama", "mini drama", "romance curto",
        "turca", "turcas", "folhetim", "mexicana", "mexicanas",
        "televisa", "telemundo", "viva", "globoplay novelas", "tln"
    )
    private val musicBlockedKeywords = listOf(
        "hbo", "24h", "24 h", "24 horas", "24hrs", "24 hrs", "séries 24", "series 24"
    )
    private val musicKeywords = listOf(
        "music", "músic", "musica", "shows", "live show", "lives", "concert",
        "acústico", "acustico", "mtv", "multishow", "canal bis", "vh1",
        "trace", "sertanej", "pagode", "samba", "gospel",
        "rádio", "radio", "karaok", "festival", "clipe", "music box"
    )

    var liveCategories: List<XtreamCategory> = emptyList()
    var liveChannels: List<LiveChannel> = emptyList()
    var activeLivePlaylist: List<LiveChannel> = emptyList()
    var activeLiveMode: String = "all"
    var vodCategories: List<XtreamCategory> = emptyList()
    var vodItems: List<VodItem> = emptyList()
    var seriesCategories: List<XtreamCategory> = emptyList()
    var seriesItems: List<SeriesItem> = emptyList()
    var activeSeriesEpisodes: List<EpisodeItem> = emptyList()
    var activeSeriesTitle: String = ""

    fun isAdultCategory(name: String): Boolean {
        val low = name.lowercase()
        return adultKeywords.any { low.contains(it) }
    }

    fun isKidsCategory(name: String): Boolean {
        if (isAdultCategory(name)) return false
        val low = name.lowercase()
        // Garante que "MAX & Disney+" (esportes) ou categorias esportivas não entrem em Kids
        if (low.contains("max & disney") || low.contains("max&disney") || low.contains("disney+") || isSportsMatch("", name)) {
            return false
        }
        return kidsKeywords.any { low.contains(it) } || (low.contains("disney") && !low.contains("max"))
    }

    fun isKidsMoviesMatch(catName: String, itemName: String = ""): Boolean {
        if (isAdultCategory(catName) || isAdultCategory(itemName)) return false
        val c = catName.lowercase()
        val n = itemName.lowercase()
        if (c.contains("max & disney") || c.contains("max&disney") || c.contains("disney+") || isSportsMatch(c, n)) {
            return false
        }
        return kidsMoviesKeywords.any { c.contains(it) || n.contains(it) }
    }

    fun isKidsSeriesMatch(catName: String, itemName: String = ""): Boolean {
        if (isAdultCategory(catName) || isAdultCategory(itemName)) return false
        val c = catName.lowercase()
        val n = itemName.lowercase()
        if (c.contains("max & disney") || c.contains("max&disney") || c.contains("disney+") || isSportsMatch(c, n)) {
            return false
        }
        return kidsSeriesKeywords.any { c.contains(it) || n.contains(it) }
    }

    fun isInternationalCategory(name: String): Boolean {
        val low = name.lowercase()
        return internationalKeywords.any { low.contains(it) }
    }

    fun sortCategoriesAdultLast(cats: List<XtreamCategory>): List<XtreamCategory> {
        val (adult, nonAdult) = cats.partition { isAdultCategory(it.category_name) }
        return nonAdult + adult
    }

    /**
     * Ordena categorias de TV ao Vivo na ordem solicitada:
     * Jogos do Dia / Guia de Jogos / Área de Clientes -> Regionais/Abertos (Globo, SBT, Record, Band...) ->
     * Filmes e Séries (Telecine, HBO...) -> Notícias -> Variedades -> Documentários -> Religiosos ->
     * Outras -> 24 horas -> Internacionais -> Adultos sempre por último.
     */
    fun sortLiveCategoriesCustomOrder(cats: List<XtreamCategory>): List<XtreamCategory> {
        fun rankOf(name: String): Int {
            if (isAdultCategory(name)) return 99
            val low = name.lowercase()
            return when {
                listOf("jogo", "guia de jogos", "área de clientes", "area de clientes", "cliente").any { low.contains(it) } -> 0
                listOf("regional", "regionais", "aberto", "abertos", "tv aberta", "globo", "sbt", "record", "band", "redetv", "cultura").any { low.contains(it) }
                    && !low.contains("globonews") && !low.contains("bandsports") && !low.contains("bandnews") && !low.contains("record news") -> 1
                listOf("filme", "série", "serie", "cine", "telecine", "hbo", "megapix", "cinema", "tnt", "space", "warner", "universal", "axn", "sony", "paramount", "star").any { low.contains(it) }
                    && !low.contains("tnt sports") -> 2
                listOf("notíc", "notic", "jornal", "news", "globonews", "cnn", "jovem pan", "bandnews", "record news").any { low.contains(it) } -> 3
                listOf("variedade", "entretenimento", "novela", "multishow", "gnt", "viva", "infantil", "kids", "música", "musica", "show", "culin", "reality").any { low.contains(it) } -> 4
                listOf("document", "discovery", "history", "natgeo", "national geographic", "animal planet", "ciência", "ciencia").any { low.contains(it) } -> 5
                listOf("religios", "gospel", "igreja", "aparecida", "canção nova", "cancao nova", "novo tempo", "evangel", "católic", "catolic", "fé").any { low.contains(it) } -> 6
                listOf("24h", "24 h", "24 horas", "24hrs", "24 hrs").any { low.contains(it) } -> 8
                isInternationalCategory(low) -> 9
                else -> 7
            }
        }
        return cats.sortedWith(compareBy { rankOf(it.category_name) })
    }

    private val platformKeywords = listOf(
        "netflix", "prime", "amazon", "disney", "hbo", "max", "globoplay", "paramount",
        "apple tv", "appletv", "star+", "star plus", "telecine", "claro", "crunchyroll",
        "looke", "mubi", "pluto", "discovery", "lionsgate"
    )

    private fun isPlatformCategory(name: String): Boolean {
        val low = name.lowercase()
        return platformKeywords.any { low.contains(it) }
    }

    private fun isCollectionCategory(name: String): Boolean {
        val low = name.lowercase()
        return listOf("coletânea", "coletanea", "coleção", "colecao", "saga", "franquia", "trilogia").any { low.contains(it) }
    }

    fun sortVodCategoriesCustomOrder(cats: List<XtreamCategory>): List<XtreamCategory> {
        fun rankOf(name: String): Int {
            if (isAdultCategory(name)) return 99
            if (isReleaseMatch(name)) return 0
            if (isCollectionCategory(name)) return 98
            if (isPlatformCategory(name)) return 1
            return 2
        }
        return cats.sortedWith(compareBy<XtreamCategory> { rankOf(it.category_name) }.thenBy { it.category_name.lowercase() })
    }

    fun sortSeriesCategoriesCustomOrder(cats: List<XtreamCategory>): List<XtreamCategory> {
        fun rankOf(name: String): Int {
            if (isAdultCategory(name)) return 99
            if (isReleaseMatch(name)) return 0
            if (isPlatformCategory(name)) return 1
            return 2
        }
        return cats.sortedWith(compareBy<XtreamCategory> { rankOf(it.category_name) }.thenBy { it.category_name.lowercase() })
    }

    private val releaseKeywords = listOf("lançament", "lancament", "novidade", "estreia", "estréia", "recente", "2025", "2026")

    fun isReleaseMatch(catName: String, itemName: String = ""): Boolean {
        if (isAdultCategory(catName) || isAdultCategory(itemName)) return false
        val c = catName.lowercase()
        val n = itemName.lowercase()
        return releaseKeywords.any { c.contains(it) || n.contains(it) }
    }

    fun filterReleaseMovies(safeMovies: List<VodItem>, catMap: Map<String, XtreamCategory>): List<VodItem> {
        val matched = safeMovies.filter {
            isReleaseMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name)
        }
        return if (matched.isNotEmpty()) matched.sortedByDescending { it.stream_id }
        else safeMovies.sortedByDescending { it.stream_id }.take(120)
    }

    fun filterReleaseSeries(safeSeries: List<SeriesItem>, catMap: Map<String, XtreamCategory>): List<SeriesItem> {
        val matched = safeSeries.filter {
            isReleaseMatch(catMap[it.category_id]?.category_name.orEmpty(), it.name)
        }
        return if (matched.isNotEmpty()) matched.sortedByDescending { it.series_id }
        else safeSeries.sortedByDescending { it.series_id }.take(120)
    }

    /**
     * Tenta localizar na lista IPTV ao vivo o canal que está transmitindo o jogo selecionado.
     */
    fun findLiveChannelsForMatch(match: SportMatch): List<LiveChannel> {
        val blockedCatIds = liveCategories.filter { isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
        val safeChannels = liveChannels.filter { !blockedCatIds.contains(it.category_id) && !isAdultCategory(it.name) }
        if (safeChannels.isEmpty()) return emptyList()

        val hintText = listOfNotNull(match.canais, match.channel, match.campeonato, match.time_casa, match.time_fora)
            .joinToString(" ")
            .lowercase()

        val broadcastTokens = listOf(
            "premiere", "sportv", "espn", "globo", "cazé", "caze", "band", "sbt", "record",
            "tnt", "space", "max", "paramount", "prime", "dazn", "fox", "nosso futebol", "goat",
            "combate", "ufc", "disney", "nbc"
        ).filter { hintText.contains(it) }

        if (broadcastTokens.isNotEmpty()) {
            val numberedMatches = broadcastTokens.flatMap { token ->
                val numMatch = Regex("$token\\s*(\\d)").find(hintText)?.groupValues?.getOrNull(1)
                if (numMatch != null) {
                    safeChannels.filter { ch ->
                        val low = ch.name.lowercase()
                        low.contains(token) && low.contains(numMatch)
                    }
                } else emptyList()
            }.distinctBy { it.stream_id }
            if (numberedMatches.isNotEmpty()) return numberedMatches

            val matchedByChannel = safeChannels.filter { ch ->
                val low = ch.name.lowercase()
                broadcastTokens.any { low.contains(it) }
            }
            if (matchedByChannel.isNotEmpty()) return matchedByChannel
        }

        val teamTokens = listOfNotNull(match.time_casa, match.time_fora, match.casa, match.fora, match.home, match.away)
            .map { it.trim().lowercase() }
            .filter { it.length >= 4 }
        if (teamTokens.isNotEmpty()) {
            val matchedByTeam = safeChannels.filter { ch ->
                val low = ch.name.lowercase()
                teamTokens.any { low.contains(it) }
            }
            if (matchedByTeam.isNotEmpty()) return matchedByTeam
        }

        return emptyList()
    }

    fun isSportsMatch(catName: String, itemName: String = ""): Boolean {
        if (isAdultCategory(catName) || isAdultCategory(itemName)) return false
        val c = catName.lowercase()
        val n = itemName.lowercase()
        return sportsKeywords.any { c.contains(it) || n.contains(it) }
    }

    fun isTodayGamesMatch(catName: String, itemName: String = ""): Boolean {
        if (isAdultCategory(catName) || isAdultCategory(itemName)) return false
        val c = catName.lowercase()
        val n = itemName.lowercase()
        return todayGamesKeywords.any { c.contains(it) || n.contains(it) }
    }

    fun isNovelaMatch(catName: String, itemName: String = ""): Boolean {
        if (isAdultCategory(catName) || isAdultCategory(itemName)) return false
        val c = catName.lowercase()
        val n = itemName.lowercase()
        return novelaKeywords.any { c.contains(it) || n.contains(it) }
    }

    fun isMusicMatch(catName: String, itemName: String = ""): Boolean {
        if (isAdultCategory(catName) || isAdultCategory(itemName)) return false
        val c = catName.lowercase()
        val n = itemName.lowercase()
        if (isInternationalCategory(c) || isInternationalCategory(n)) return false
        if (musicBlockedKeywords.any { c.contains(it) || n.contains(it) }) return false
        val cleanCat = if (c == "live" || c == "live tv" || c == "tv ao vivo") "" else c
        return musicKeywords.any { cleanCat.contains(it) || n.contains(it) }
    }

    fun filterLiveByMode(mode: String): Pair<List<XtreamCategory>, List<LiveChannel>> {
        if (mode == "all" || mode.isBlank()) {
            // Ordem solicitada com Favoritos/Jogos do Dia/Regionais/... e Adultos sempre em último
            val orderedCats = sortLiveCategoriesCustomOrder(liveCategories)
            val adultCatIds = liveCategories.filter { isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
            val nonAdultChannels = liveChannels.filter { !adultCatIds.contains(it.category_id) && !isAdultCategory(it.name) }
            return (listOf(XtreamCategory("", "Todos os Canais")) + orderedCats) to nonAdultChannels
        }

        val blockedCatIds = liveCategories.filter { isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
        val safeCats = liveCategories.filter { !blockedCatIds.contains(it.category_id) }
        val safeChannels = liveChannels.filter { !blockedCatIds.contains(it.category_id) && !isAdultCategory(it.name) }

        val matcher: (String, String) -> Boolean = when (mode) {
            "sports" -> ::isSportsMatch
            "today_games" -> ::isTodayGamesMatch
            "music" -> ::isMusicMatch
            "novelas" -> ::isNovelaMatch
            else -> { _, _ -> true }
        }

        val catMap = safeCats.associateBy { it.category_id }
        val filteredChannels = safeChannels.filter { ch ->
            val catName = catMap[ch.category_id]?.category_name.orEmpty()
            matcher(catName, ch.name)
        }
        val activeCatIds = filteredChannels.map { it.category_id }.toSet()
        val filteredCats = safeCats.filter { activeCatIds.contains(it.category_id) || matcher(it.category_name, "") }

        val allLabel = when (mode) {
            "sports" -> "Todos de Esportes e Lutas"
            "today_games" -> "Jogos de Hoje & Esportes"
            "music" -> "Todas as Músicas e Shows"
            "novelas" -> "Todos os Canais de Novela"
            else -> "Todos"
        }
        return (listOf(XtreamCategory("", allLabel)) + filteredCats) to filteredChannels
    }

    private fun apiUrl(server: String, user: String, pass: String, action: String? = null, extra: String = ""): String {
        val cleanServer = FirebaseDeviceService.normalizeUrl(server)
        val u = URLEncoder.encode(user.trim(), "UTF-8")
        val p = URLEncoder.encode(pass.trim(), "UTF-8")
        val base = "$cleanServer/player_api.php?username=$u&password=$p"
        return if (action != null) "$base&action=$action$extra" else base
    }

    var activeFallbackDns: List<String> = emptyList()
    var resolvedServerOverride: String? = null

    private fun candidateServers(primary: String): List<String> {
        val normPrimary = FirebaseDeviceService.normalizeUrl(resolvedServerOverride ?: primary)
        val list = mutableListOf<String>()
        if (normPrimary.isNotBlank()) list.add(normPrimary)
        val orig = FirebaseDeviceService.normalizeUrl(primary)
        if (orig.isNotBlank() && !list.contains(orig)) list.add(orig)
        for (fb in activeFallbackDns) {
            val n = FirebaseDeviceService.normalizeUrl(fb)
            if (n.isNotBlank() && !list.contains(n)) list.add(n)
        }
        return list
    }

    private fun safeStr(v: String?, fallback: String = ""): String {
        @Suppress("USELESS_ELVIS")
        return (v ?: fallback).ifBlank { fallback }
    }

    suspend fun loadLive(server: String, user: String, pass: String) = withContext(Dispatchers.IO) {
        if (liveCategories.isEmpty()) {
            liveCategories = fetchListWithFailover<XtreamCategory>(server, user, pass, "get_live_categories")
                .map { it.copy(category_id = safeStr(it.category_id), category_name = safeStr(it.category_name, "Geral")) }
        }
        if (liveChannels.isEmpty()) {
            liveChannels = fetchListWithFailover<LiveChannel>(server, user, pass, "get_live_streams")
                .map { it.copy(name = safeStr(it.name, "Canal"), stream_icon = safeStr(it.stream_icon), category_id = safeStr(it.category_id, "0")) }
        }
    }

    suspend fun loadVod(server: String, user: String, pass: String) = withContext(Dispatchers.IO) {
        if (vodCategories.isEmpty()) {
            vodCategories = fetchListWithFailover<XtreamCategory>(server, user, pass, "get_vod_categories")
                .map { it.copy(category_id = safeStr(it.category_id), category_name = safeStr(it.category_name, "Geral")) }
        }
        if (vodItems.isEmpty()) {
            vodItems = fetchListWithFailover<VodItem>(server, user, pass, "get_vod_streams")
                .map {
                    it.copy(
                        name = safeStr(it.name, "Filme"),
                        stream_icon = safeStr(it.stream_icon),
                        category_id = safeStr(it.category_id, "0"),
                        rating = safeStr(it.rating),
                        container_extension = safeStr(it.container_extension, "mp4")
                    )
                }
        }
    }

    suspend fun loadSeries(server: String, user: String, pass: String) = withContext(Dispatchers.IO) {
        if (seriesCategories.isEmpty()) {
            seriesCategories = fetchListWithFailover<XtreamCategory>(server, user, pass, "get_series_categories")
                .map { it.copy(category_id = safeStr(it.category_id), category_name = safeStr(it.category_name, "Geral")) }
        }
        if (seriesItems.isEmpty()) {
            seriesItems = fetchListWithFailover<SeriesItem>(server, user, pass, "get_series")
                .map {
                    it.copy(
                        name = safeStr(it.name, "Série"),
                        cover = safeStr(it.cover),
                        category_id = safeStr(it.category_id, "0"),
                        rating = safeStr(it.rating),
                        plot = safeStr(it.plot)
                    )
                }
        }
    }

    suspend fun loadVodDetail(
        server: String,
        user: String,
        pass: String,
        vodId: Int,
        fallbackTitle: String,
        fallbackCover: String
    ): VodDetailInfo = withContext(Dispatchers.IO) {
        var detail = VodDetailInfo(title = fallbackTitle, cover = fallbackCover)
        for (candidate in candidateServers(server)) {
            val found = runCatching {
                val req = Request.Builder().url(apiUrl(candidate, user, pass, "get_vod_info", "&vod_id=$vodId")).build()
                PanelApi.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val body = resp.body?.string().orEmpty()
                    val root = JsonParser.parseString(body).asJsonObject
                    val info = root.getAsJsonObject("info")
                    val movieData = root.getAsJsonObject("movie_data")
                    val plot = info?.get("plot")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        ?: info?.get("description")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        ?: info?.get("overview")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        ?: ""
                    val backdropArr = info?.getAsJsonArray("backdrop_path")
                    val backdrop = backdropArr?.firstOrNull()?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    VodDetailInfo(
                        title = info?.get("name")?.takeIf { !it.isJsonNull }?.asString
                            ?: movieData?.get("name")?.takeIf { !it.isJsonNull }?.asString
                            ?: fallbackTitle,
                        cover = info?.get("movie_image")?.takeIf { !it.isJsonNull }?.asString?.ifBlank { fallbackCover }
                            ?: fallbackCover,
                        backdrop = backdrop,
                        plot = plot,
                        genre = info?.get("genre")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        releaseDate = info?.get("releasedate")?.takeIf { !it.isJsonNull }?.asString
                            ?: info?.get("releaseDate")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        duration = info?.get("duration")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        rating = info?.get("rating")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        cast = info?.get("cast")?.takeIf { !it.isJsonNull }?.asString
                            ?: info?.get("actors")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        director = info?.get("director")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    )
                }
            }.getOrNull()
            if (found != null) {
                detail = found
                break
            }
        }
        if (detail.plot.isBlank()) {
            val wiki = fetchWikipediaSynopsis(detail.title.ifBlank { fallbackTitle }, isSeries = false)
            if (wiki.isNotBlank()) detail = detail.copy(plot = wiki)
        }
        detail
    }

    suspend fun loadSeriesDetail(
        server: String,
        user: String,
        pass: String,
        seriesId: Int,
        fallbackTitle: String,
        fallbackCover: String,
        fallbackPlot: String = ""
    ): SeriesDetailInfo = withContext(Dispatchers.IO) {
        var detail = SeriesDetailInfo(title = fallbackTitle, cover = fallbackCover, plot = fallbackPlot)
        for (candidate in candidateServers(server)) {
            val found = runCatching {
                val req = Request.Builder().url(apiUrl(candidate, user, pass, "get_series_info", "&series_id=$seriesId")).build()
                PanelApi.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val body = resp.body?.string().orEmpty()
                    val root = JsonParser.parseString(body).asJsonObject
                    val info = root.getAsJsonObject("info")
                    val plot = info?.get("plot")?.takeIf { !it.isJsonNull }?.asString?.trim()
                        ?: fallbackPlot
                    val backdropArr = info?.getAsJsonArray("backdrop_path")
                    val backdrop = backdropArr?.firstOrNull()?.takeIf { !it.isJsonNull }?.asString.orEmpty()

                    val episodesObj = root.getAsJsonObject("episodes")
                    val epList = mutableListOf<EpisodeItem>()
                    if (episodesObj != null) {
                        for ((seasonKey, el) in episodesObj.entrySet()) {
                            val seasonNum = seasonKey.toIntOrNull() ?: 1
                            if (!el.isJsonArray) continue
                            for (item in el.asJsonArray) {
                                val obj = item.asJsonObject
                                epList.add(
                                    EpisodeItem(
                                        id = obj.get("id")?.asString.orEmpty(),
                                        episode_num = obj.get("episode_num")?.asInt ?: 1,
                                        title = obj.get("title")?.asString ?: "Episódio",
                                        container_extension = obj.get("container_extension")?.asString ?: "mp4",
                                        season = seasonNum
                                    )
                                )
                            }
                        }
                    }

                    SeriesDetailInfo(
                        title = info?.get("name")?.takeIf { !it.isJsonNull }?.asString ?: fallbackTitle,
                        cover = info?.get("cover")?.takeIf { !it.isJsonNull }?.asString?.ifBlank { fallbackCover } ?: fallbackCover,
                        backdrop = backdrop,
                        plot = plot,
                        genre = info?.get("genre")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        releaseDate = info?.get("releaseDate")?.takeIf { !it.isJsonNull }?.asString
                            ?: info?.get("releasedate")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        rating = info?.get("rating")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        cast = info?.get("cast")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                        episodes = epList.sortedWith(compareBy({ it.season }, { it.episode_num }))
                    )
                }
            }.getOrNull()
            if (found != null) {
                detail = found
                break
            }
        }
        if (detail.plot.isBlank()) {
            val wiki = fetchWikipediaSynopsis(detail.title.ifBlank { fallbackTitle }, isSeries = true)
            if (wiki.isNotBlank()) detail = detail.copy(plot = wiki)
        }
        detail
    }

    private fun fetchWikipediaSynopsis(rawTitle: String, isSeries: Boolean): String {
        val cleanTitle = rawTitle
            .replace(Regex("\\[.*?\\]|\\(.*?\\)"), " ")
            .replace(Regex("\\b(DUB|LEG|DUBLADO|LEGENDADO|4K|FHD|HD|SD|CAM|WEB-DL)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleanTitle.length < 2) return ""
        val query = if (isSeries) "$cleanTitle série" else "$cleanTitle filme"
        return runCatching {
            val encQ = URLEncoder.encode(query, "UTF-8")
            val searchUrl = "https://pt.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encQ&srlimit=1&format=json"
            val req1 = Request.Builder().url(searchUrl).header("User-Agent", "ZyveronPlus/3.0").build()
            var pageTitle = ""
            PanelApi.client.newCall(req1).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                pageTitle = root.getAsJsonObject("query")
                    ?.getAsJsonArray("search")
                    ?.firstOrNull()?.asJsonObject
                    ?.get("title")?.asString.orEmpty()
            }
            if (pageTitle.isBlank()) return@runCatching ""
            val encT = URLEncoder.encode(pageTitle, "UTF-8")
            val extractUrl = "https://pt.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=1&explaintext=1&exsentences=4&titles=$encT&format=json"
            val req2 = Request.Builder().url(extractUrl).header("User-Agent", "ZyveronPlus/3.0").build()
            PanelApi.client.newCall(req2).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val pages = root.getAsJsonObject("query")?.getAsJsonObject("pages") ?: return@runCatching ""
                val firstEntry = pages.entrySet().firstOrNull()?.value?.asJsonObject ?: return@runCatching ""
                firstEntry.get("extract")?.asString?.trim().orEmpty()
            }
        }.getOrDefault("")
    }

    suspend fun loadSeriesEpisodes(server: String, user: String, pass: String, seriesId: Int): List<EpisodeItem> =
        loadSeriesDetail(server, user, pass, seriesId, "", "").episodes

    fun clearCache() {
        resolvedServerOverride = null
        liveCategories = emptyList()
        liveChannels = emptyList()
        vodCategories = emptyList()
        vodItems = emptyList()
        seriesCategories = emptyList()
        seriesItems = emptyList()
    }

    fun liveStreamUrl(server: String, user: String, pass: String, streamId: Int): String =
        "${FirebaseDeviceService.normalizeUrl(resolvedServerOverride ?: server)}/live/${user.trim()}/${pass.trim()}/$streamId.m3u8"

    fun vodStreamUrl(server: String, user: String, pass: String, streamId: Int, ext: String): String =
        "${FirebaseDeviceService.normalizeUrl(resolvedServerOverride ?: server)}/movie/${user.trim()}/${pass.trim()}/$streamId.${ext.ifBlank { "mp4" }}"

    fun seriesStreamUrl(server: String, user: String, pass: String, episodeId: String, ext: String): String =
        "${FirebaseDeviceService.normalizeUrl(resolvedServerOverride ?: server)}/series/${user.trim()}/${pass.trim()}/$episodeId.${ext.ifBlank { "mp4" }}"

    private inline fun <reified T> fetchListWithFailover(server: String, user: String, pass: String, action: String): List<T> {
        for (candidate in candidateServers(server)) {
            val result = fetchList<T>(apiUrl(candidate, user, pass, action))
            if (result.isNotEmpty()) {
                if (candidate != FirebaseDeviceService.normalizeUrl(server)) {
                    resolvedServerOverride = candidate
                }
                return result
            }
        }
        return emptyList()
    }

    private inline fun <reified T> fetchList(url: String): List<T> {
        return try {
            val req = Request.Builder().url(url).build()
            PanelApi.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body ?: return emptyList()
                val type = TypeToken.getParameterized(List::class.java, T::class.java).type
                // Leitura em streaming: evita carregar listas gigantes inteiras na memória (TV Box com pouca RAM)
                body.charStream().buffered().use { reader ->
                    val jr = com.google.gson.stream.JsonReader(reader)
                    if (jr.peek() != com.google.gson.stream.JsonToken.BEGIN_ARRAY) return emptyList()
                    gson.fromJson<List<T>>(jr, type) ?: emptyList()
                }
            }
        } catch (_: Exception) {
            emptyList()
        } catch (_: OutOfMemoryError) {
            emptyList()
        }
    }

    suspend fun authenticate(server: String, user: String, pass: String): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        var lastError: Throwable? = null
        for (candidate in candidateServers(server)) {
            val attempt = runCatching {
                val req = Request.Builder().url(apiUrl(candidate, user, pass)).build()
                PanelApi.client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful || body.isBlank()) throw IllegalStateException("Servidor não respondeu (${resp.code})")
                    val root = JsonParser.parseString(body).asJsonObject
                    val info = root.getAsJsonObject("user_info") ?: throw IllegalStateException("Resposta inválida do servidor")
                    val auth = info.get("auth")?.asInt ?: 0
                    if (auth != 1) throw IllegalStateException("Usuário ou senha inválidos no provedor")
                    val status = info.get("status")?.asString ?: "Active"
                    val exp = info.get("exp_date")?.takeIf { !it.isJsonNull }?.asString ?: ""
                    resolvedServerOverride = candidate
                    status to exp
                }
            }
            if (attempt.isSuccess) return@withContext attempt
            lastError = attempt.exceptionOrNull()
        }
        Result.failure(lastError ?: IllegalStateException("Falha ao autenticar no servidor"))
    }
}
