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

object XtreamApi {
    private val gson = Gson()
    private val adultKeywords = listOf("adult", "adulto", "xxx", "+18", "18+", "porn", "erotic", "sex", "hentai", "hot ")
    private val kidsKeywords = listOf("kid", "infantil", "desenho", "crian", "animac", "disney", "cartoon", "nick", "gloob", "discovery kids")
    private val sportsKeywords = listOf(
        "esport", "sport", "futebol", "football", "soccer", "premiere", "sportv",
        "espn", "cazé", "caze", "combate", "ufc", "luta", "fight", "boxe", "mma",
        "wwe", "nba", "nfl", "dazn", "bandsports", "fox sports", "tnt sports",
        "nosso futebol", "paramount", "goat", "f1", "formula", "tenis", "tênis",
        "jogos", "jogo do dia", "ppv", "pay-per-view"
    )
    private val todayGamesKeywords = listOf(
        "jogo", "jogos", "ao vivo hoje", "ppv", "pay-per-view", "premiere",
        "brasileir", "paulist", "carioca", "libertadores", "sul-americana",
        "champions", "copa do brasil", "cazé", "caze", "paramount",
        "nosso futebol", "sportv", "espn", "tnt sports"
    )
    private val novelaKeywords = listOf(
        "novela", "turca", "turcas", "folhetim", "mexicana", "mexicanas",
        "televisa", "telemundo", "viva", "globoplay novelas", "tln"
    )
    private val musicKeywords = listOf(
        "music", "músic", "show", "shows", "live show", "lives", "live ", "concert",
        "acústico", "acustico", "mtv", "multishow", "canal bis", "bis ", "vh1",
        "trace", "sertanej", "pagode", "samba", "rock", "pop", "gospel",
        "rádio", "radio", "karaok", "festival", "dvd"
    )

    var liveCategories: List<XtreamCategory> = emptyList()
    var liveChannels: List<LiveChannel> = emptyList()
    var activeLivePlaylist: List<LiveChannel> = emptyList()
    var vodCategories: List<XtreamCategory> = emptyList()
    var vodItems: List<VodItem> = emptyList()
    var seriesCategories: List<XtreamCategory> = emptyList()
    var seriesItems: List<SeriesItem> = emptyList()

    fun isAdultCategory(name: String): Boolean {
        val low = name.lowercase()
        return adultKeywords.any { low.contains(it) }
    }

    fun isKidsCategory(name: String): Boolean {
        val low = name.lowercase()
        return kidsKeywords.any { low.contains(it) }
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
        // Evita falso positivo em categorias genéricas chamadas "Live TV"
        val cleanCat = if (c == "live" || c == "live tv" || c == "tv ao vivo") "" else c
        return musicKeywords.any { cleanCat.contains(it) || n.contains(it) }
    }

    fun filterLiveByMode(mode: String): Pair<List<XtreamCategory>, List<LiveChannel>> {
        val blockedCatIds = liveCategories.filter { isAdultCategory(it.category_name) }.map { it.category_id }.toSet()
        val safeCats = liveCategories.filter { !blockedCatIds.contains(it.category_id) }
        val safeChannels = liveChannels.filter { !blockedCatIds.contains(it.category_id) && !isAdultCategory(it.name) }

        if (mode == "all" || mode.isBlank()) {
            return (listOf(XtreamCategory("", "Todos os Canais")) + safeCats) to safeChannels
        }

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

    suspend fun loadLive(server: String, user: String, pass: String) = withContext(Dispatchers.IO) {
        if (liveCategories.isEmpty()) {
            liveCategories = fetchListWithFailover(server, user, pass, "get_live_categories")
        }
        if (liveChannels.isEmpty()) {
            liveChannels = fetchListWithFailover(server, user, pass, "get_live_streams")
        }
    }

    suspend fun loadVod(server: String, user: String, pass: String) = withContext(Dispatchers.IO) {
        if (vodCategories.isEmpty()) {
            vodCategories = fetchListWithFailover(server, user, pass, "get_vod_categories")
        }
        if (vodItems.isEmpty()) {
            vodItems = fetchListWithFailover(server, user, pass, "get_vod_streams")
        }
    }

    suspend fun loadSeries(server: String, user: String, pass: String) = withContext(Dispatchers.IO) {
        if (seriesCategories.isEmpty()) {
            seriesCategories = fetchListWithFailover(server, user, pass, "get_series_categories")
        }
        if (seriesItems.isEmpty()) {
            seriesItems = fetchListWithFailover(server, user, pass, "get_series")
        }
    }

    suspend fun loadSeriesEpisodes(server: String, user: String, pass: String, seriesId: Int): List<EpisodeItem> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder().url(apiUrl(server, user, pass, "get_series_info", "&series_id=$seriesId")).build()
            PanelApi.client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val root = JsonParser.parseString(body).asJsonObject
                val episodesObj = root.getAsJsonObject("episodes") ?: return@runCatching emptyList()
                val list = mutableListOf<EpisodeItem>()
                for ((seasonKey, el) in episodesObj.entrySet()) {
                    val seasonNum = seasonKey.toIntOrNull() ?: 1
                    if (!el.isJsonArray) continue
                    for (item in el.asJsonArray) {
                        val obj = item.asJsonObject
                        list.add(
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
                list.sortedWith(compareBy({ it.season }, { it.episode_num }))
            }
        }.getOrDefault(emptyList())
    }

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
        return runCatching {
            val req = Request.Builder().url(url).build()
            PanelApi.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return emptyList()
                val body = resp.body?.string().orEmpty().trim()
                if (!body.startsWith("[")) return emptyList()
                val type = TypeToken.getParameterized(List::class.java, T::class.java).type
                gson.fromJson<List<T>>(body, type) ?: emptyList()
            }
        }.getOrDefault(emptyList())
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
