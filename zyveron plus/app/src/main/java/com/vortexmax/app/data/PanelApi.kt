package com.vortexmax.app.data

import android.content.Context
import android.os.Build
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

object PanelApi {
    val client: OkHttpClient = NetworkSecurityHelper.createCompatOkHttpClient(
        connectTimeoutSec = 18,
        readTimeoutSec = 60,
        writeTimeoutSec = 30,
        iptvStreamingHeaders = true
    )

    private val gson = Gson()
    private val JSON = "application/json; charset=utf-8".toMediaType()

    suspend fun bootstrapPanel(context: Context): Result<PanelConfig> = withContext(Dispatchers.IO) {
        runCatching {
            val (baseUrl, token) = SessionStore.loadConnection(context)

            // 1. Valida conexão
            val connReq = Request.Builder()
                .url("$baseUrl/api/connection.php")
                .header("X-App-Connection", token)
                .build()
            client.newCall(connReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val err = runCatching { JsonParser.parseString(body).asJsonObject.get("error")?.asString }.getOrNull()
                    throw IllegalStateException(err ?: "Falha ao conectar ao painel (${resp.code})")
                }
            }

            // 2. Config
            val cfgReq = Request.Builder()
                .url("$baseUrl/api/config.php")
                .header("X-App-Connection", token)
                .build()
            val config = client.newCall(cfgReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val root = JsonParser.parseString(body).asJsonObject
                if (root.get("success")?.asBoolean != true) {
                    throw IllegalStateException(root.get("error")?.asString ?: "Erro ao carregar config")
                }
                gson.fromJson(root.getAsJsonObject("data"), PanelConfig::class.java)
            }
            SessionStore.cachedConfig = config

            // 3. Servidores
            val srvReq = Request.Builder()
                .url("$baseUrl/api/servers.php")
                .header("X-App-Connection", token)
                .build()
            val servers = client.newCall(srvReq).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val root = JsonParser.parseString(body).asJsonObject
                if (root.get("success")?.asBoolean == true) {
                    val type = object : TypeToken<List<PanelServer>>() {}.type
                    gson.fromJson<List<PanelServer>>(root.getAsJsonArray("data"), type)
                } else emptyList()
            }
            SessionStore.cachedServers = servers
            config
        }
    }

    suspend fun registerDevice(
        context: Context,
        serverUrl: String,
        username: String,
        password: String,
        status: String = "Ativo",
        expiration: String = ""
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (baseUrl, token) = SessionStore.loadConnection(context)
            val payload = mapOf(
                "device_id" to SessionStore.getDeviceId(context),
                "friendly_device_id" to SessionStore.getFriendlyId(context),
                "username" to username,
                "password" to password,
                "server" to serverUrl.trimEnd('/'),
                "model" to "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
                "app_version" to "3.0.0",
                "status" to status,
                "expiration" to expiration
            )
            val reqBuilder = Request.Builder()
                .url("$baseUrl/api/device.php")
                .header("X-App-Connection", token)
                .post(gson.toJson(payload).toRequestBody(JSON))

            val savedBearer = SessionStore.bearer(context)
            if (savedBearer.isNotBlank()) {
                reqBuilder.header("Authorization", "Bearer $savedBearer")
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val root = JsonParser.parseString(body).asJsonObject
                if (root.get("success")?.asBoolean != true) {
                    throw IllegalStateException(root.get("error")?.asString ?: "Acesso recusado pelo painel")
                }
                val data = root.getAsJsonObject("data")
                val newBearer = data.get("token")?.asString.orEmpty()
                if (newBearer.isNotBlank()) newBearer else savedBearer
            }
        }
    }

    suspend fun requestTrial(context: Context): Result<Triple<String, String, String>> = withContext(Dispatchers.IO) {
        runCatching {
            val (baseUrl, token) = SessionStore.loadConnection(context)
            val payload = mapOf(
                "device_id" to SessionStore.getDeviceId(context),
                "friendly_device_id" to SessionStore.getFriendlyId(context)
            )
            val req = Request.Builder()
                .url("$baseUrl/api/trial.php")
                .header("X-App-Connection", token)
                .post(gson.toJson(payload).toRequestBody(JSON))
                .build()
            client.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                val root = JsonParser.parseString(body).asJsonObject
                if (root.get("success")?.asBoolean != true) {
                    throw IllegalStateException(root.get("error")?.asString ?: "Teste automático indisponível")
                }
                val data = root.getAsJsonObject("data")
                val user = data.get("username")?.asString.orEmpty()
                val pass = data.get("password")?.asString.orEmpty()
                val dns = data.get("dns")?.asString.orEmpty()
                Triple(dns, user, pass)
            }
        }
    }

    suspend fun fetchSports(url: String = ""): List<SportMatch> = withContext(Dispatchers.IO) {
        if (url.isNotBlank() && !url.contains("vortexmax.loja-am.top", ignoreCase = true)) {
            val custom = runCatching {
                val req = Request.Builder().url(url).build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty().trim()
                    if (body.isEmpty() || !resp.isSuccessful) return@runCatching emptyList()
                    val type = object : TypeToken<List<SportMatch>>() {}.type
                    if (body.startsWith("[")) {
                        gson.fromJson<List<SportMatch>>(body, type) ?: emptyList()
                    } else {
                        val obj = JsonParser.parseString(body).asJsonObject
                        val arr = obj.getAsJsonArray("jogos") ?: obj.getAsJsonArray("data") ?: obj.getAsJsonArray("matches")
                        if (arr != null) gson.fromJson<List<SportMatch>>(arr, type) else emptyList()
                    }
                }
            }.getOrDefault(emptyList())
            if (custom.isNotEmpty()) return@withContext custom
        }

        fetchEspnSports()
    }

    private suspend fun fetchEspnSports(): List<SportMatch> = coroutineScope {
        val leagues = listOf(
            "bra.1" to "Brasileirão Série A",
            "bra.2" to "Brasileirão Série B",
            "conmebol.libertadores" to "Copa Libertadores",
            "conmebol.sudamericana" to "Copa Sul-Americana",
            "uefa.champions" to "Champions League",
            "eng.1" to "Premier League",
            "esp.1" to "La Liga",
            "ita.1" to "Campeonato Italiano",
            "ger.1" to "Bundesliga",
            "fra.1" to "Ligue 1"
        )

        val isoFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val isoSecFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val localDayFmt = java.text.SimpleDateFormat("dd/MM", java.util.Locale("pt", "BR"))
        val localTimeFmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale("pt", "BR"))
        val todayLabel = localDayFmt.format(java.util.Date())
        val tomorrowLabel = localDayFmt.format(java.util.Date(System.currentTimeMillis() + 86400_000L))

        val deferreds = leagues.map { (slug, fallbackLeague) ->
            async {
                runCatching {
                    val espnUrl = "https://site.api.espn.com/apis/site/v2/sports/soccer/$slug/scoreboard"
                    val req = Request.Builder().url(espnUrl).header("User-Agent", "Mozilla/5.0").build()
                    client.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@runCatching emptyList<Pair<Int, SportMatch>>()
                        val body = resp.body?.string().orEmpty()
                        if (body.isBlank()) return@runCatching emptyList<Pair<Int, SportMatch>>()
                        val root = JsonParser.parseString(body).asJsonObject
                        val leagueName = root.getAsJsonArray("leagues")
                            ?.firstOrNull()?.asJsonObject?.get("name")?.asString ?: fallbackLeague
                        val events = root.getAsJsonArray("events") ?: return@runCatching emptyList<Pair<Int, SportMatch>>()

                        events.mapNotNull { evEl ->
                            val ev = evEl.asJsonObject
                            val comp = ev.getAsJsonArray("competitions")?.firstOrNull()?.asJsonObject ?: return@mapNotNull null
                            val competitors = comp.getAsJsonArray("competitors") ?: return@mapNotNull null
                            if (competitors.size() < 2) return@mapNotNull null

                            val homeObj = competitors.firstOrNull { it.asJsonObject.get("homeAway")?.asString == "home" }?.asJsonObject
                                ?: competitors[0].asJsonObject
                            val awayObj = competitors.firstOrNull { it.asJsonObject.get("homeAway")?.asString == "away" }?.asJsonObject
                                ?: competitors[1].asJsonObject

                            val homeTeam = homeObj.getAsJsonObject("team")
                            val awayTeam = awayObj.getAsJsonObject("team")
                            val homeName = homeTeam?.get("shortDisplayName")?.asString ?: homeTeam?.get("displayName")?.asString ?: "Casa"
                            val awayName = awayTeam?.get("shortDisplayName")?.asString ?: awayTeam?.get("displayName")?.asString ?: "Fora"
                            val homeLogo = homeTeam?.get("logo")?.asString ?: ""
                            val awayLogo = awayTeam?.get("logo")?.asString ?: ""

                            val state = comp.getAsJsonObject("status")?.getAsJsonObject("type")?.get("state")?.asString ?: "pre"
                            val rawDate = ev.get("date")?.asString ?: ""
                            val parsedDate = runCatching { isoFmt.parse(rawDate) }.getOrNull()
                                ?: runCatching { isoSecFmt.parse(rawDate) }.getOrNull()

                            val broadcastNames = mutableListOf<String>()
                            comp.getAsJsonArray("broadcasts")?.forEach { bEl ->
                                val bObj = bEl.asJsonObject
                                bObj.getAsJsonArray("names")?.forEach { nEl ->
                                    nEl?.asString?.trim()?.takeIf { it.isNotBlank() }?.let { broadcastNames.add(it) }
                                }
                                bObj.getAsJsonObject("media")?.get("shortName")?.asString?.trim()?.takeIf { it.isNotBlank() }
                                    ?.let { broadcastNames.add(it) }
                            }
                            val channelsText = broadcastNames.distinct().joinToString(", ")

                            val isToday = parsedDate != null && localDayFmt.format(parsedDate) == todayLabel
                            val (priority, timeLabel) = when (state) {
                                "in" -> {
                                    val hs = homeObj.get("score")?.asString ?: "0"
                                    val aws = awayObj.get("score")?.asString ?: "0"
                                    0 to "AO VIVO • $hs x $aws"
                                }
                                "post" -> {
                                    val hs = homeObj.get("score")?.asString ?: "0"
                                    val aws = awayObj.get("score")?.asString ?: "0"
                                    (if (isToday) 2 else 4) to "Encerrado • $hs x $aws"
                                }
                                else -> {
                                    val lbl = if (parsedDate != null) {
                                        val dStr = localDayFmt.format(parsedDate)
                                        val hStr = localTimeFmt.format(parsedDate)
                                        when (dStr) {
                                            todayLabel -> "Hoje • $hStr"
                                            tomorrowLabel -> "Amanhã • $hStr"
                                            else -> "$dStr • $hStr"
                                        }
                                    } else "Em breve"
                                    (if (isToday) 1 else 3) to lbl
                                }
                            }

                            priority to SportMatch(
                                campeonato = leagueName,
                                time_casa = homeName,
                                time_fora = awayName,
                                escudo_casa = homeLogo,
                                escudo_fora = awayLogo,
                                horario = timeLabel,
                                canais = channelsText.ifBlank { null }
                            )
                        }
                    }
                }.getOrDefault(emptyList())
            }
        }

        deferreds.awaitAll().flatten().sortedBy { it.first }.map { it.second }
    }
}
