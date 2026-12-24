package com.zyveron.play.data.repository

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import android.util.LruCache
import com.zyveron.play.data.local.CategoryEntity
import com.zyveron.play.data.local.ChannelDao
import com.zyveron.play.data.local.ChannelEntity
import com.zyveron.play.data.local.EpisodeItem
import com.zyveron.play.data.local.SeasonEpisodes
import com.zyveron.play.data.local.SeriesEntity
import com.zyveron.play.data.local.VodEntity
import com.zyveron.play.data.local.ZyveronDatabase
import com.zyveron.play.data.model.EpgProgram
import com.zyveron.play.util.ContentSafetyFilter
import com.zyveron.play.util.EpgHelper
import com.zyveron.play.util.NetworkSecurityHelper
import com.zyveron.play.util.SettingsHelper
import com.zyveron.play.util.UrlHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

data class VodRealInfo(
    val plot: String = "",
    val genre: String = "",
    val releaseDate: String = "",
    val duration: String = "",
    val rating: String = "",
    val cast: String = "",
    val director: String = ""
)

class ZyveronRepository(private val context: Context) {

    private val channelDao: ChannelDao = ZyveronDatabase.getInstance(context).channelDao()
    private val prefs = context.getSharedPreferences("zyveron_vod_progress", Context.MODE_PRIVATE)
    private val client = NetworkSecurityHelper.createUnsafeOkHttpClient(connectTimeoutSec = 20, readTimeoutSec = 180)

    // Cache em memória de EPG com capacidade para 150 canais (evita requisições repetidas no zapping)
    private val epgCache = object : LruCache<Int, Pair<Long, List<EpgProgram>>>(150) {}

    private val _liveCount = MutableStateFlow(0)
    val liveCount: StateFlow<Int> = _liveCount.asStateFlow()

    private val _vodCount = MutableStateFlow(0)
    val vodCount: StateFlow<Int> = _vodCount.asStateFlow()

    private val _seriesCount = MutableStateFlow(0)
    val seriesCount: StateFlow<Int> = _seriesCount.asStateFlow()

    private val repoScope = CoroutineScope(Dispatchers.IO)

    init {
        repoScope.launch {
            try {
                _liveCount.value = channelDao.getChannelCount()
                _vodCount.value = channelDao.getVodCount()
                _seriesCount.value = channelDao.getSeriesCount()
            } catch (_: Exception) {}
        }
    }

    // --- CANAIS AO VIVO ---
    fun getCategories(): Flow<List<CategoryEntity>> = channelDao.getCategoriesByType("live")

    fun getAllChannels(): Flow<List<ChannelEntity>> = channelDao.getAllChannels()

    fun getChannelsByCategory(categoryId: String): Flow<List<ChannelEntity>> =
        channelDao.getChannelsByCategory(categoryId)

    fun getFavorites(): Flow<List<ChannelEntity>> = channelDao.getFavoriteChannels()

    fun getSportsChannels(): Flow<List<ChannelEntity>> = channelDao.getSportsChannels()

    suspend fun getChannelCount(): Int {
        val count = channelDao.getChannelCount()
        _liveCount.value = count
        return count
    }

    suspend fun searchChannels(query: String): List<ChannelEntity> =
        channelDao.searchChannels(query)

    suspend fun toggleFavorite(channel: ChannelEntity) = withContext(Dispatchers.IO) {
        channelDao.setChannelFavorite(channel.streamId, !channel.isFavorite)
    }

    suspend fun toggleChannelFavorite(channel: ChannelEntity) = withContext(Dispatchers.IO) {
        channelDao.setChannelFavorite(channel.streamId, !channel.isFavorite)
    }

    // --- GUIA DE PROGRAMAÇÃO (EPG) ---
    fun clearEpgCache() {
        epgCache.evictAll()
    }

    /**
     * Busca o guia de programação (EPG) do canal sob demanda via Xtream API.
     * Utiliza cache em memória de 10 minutos para garantir fluidez no controle remoto (zapping instantâneo).
     */
    suspend fun getChannelEpg(
        serverDns: String,
        username: String,
        password: String,
        streamId: Int,
        forceRefresh: Boolean = false
    ): List<EpgProgram> = withContext(Dispatchers.IO) {
        if (streamId <= 0 || serverDns.isBlank() || username.isBlank()) {
            return@withContext emptyList()
        }

        val now = System.currentTimeMillis()
        val cached = epgCache.get(streamId)
        if (!forceRefresh && cached != null && (now - cached.first) < 10 * 60 * 1000L) {
            return@withContext cached.second
        }

        val cleanDns = UrlHelper.normalizeUrl(serverDns)
        val encUser = java.net.URLEncoder.encode(username.trim(), "UTF-8")
        val encPass = java.net.URLEncoder.encode(password.trim(), "UTF-8")

        // 1. Tenta endpoint padrão leve de EPG rápido
        val shortEpgUrl = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_short_epg&stream_id=$streamId&limit=6"
        var programs = tryFetchEpg(shortEpgUrl)

        // 2. Fallback para tabela simples caso get_short_epg não retorne dados
        if (programs.isEmpty()) {
            val tableEpgUrl = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_simple_data_table&stream_id=$streamId"
            programs = tryFetchEpg(tableEpgUrl)
        }

        // Armazena no cache LRU em memória
        epgCache.put(streamId, Pair(now, programs))
        programs
    }

    private fun tryFetchEpg(url: String): List<EpgProgram> {
        return try {
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    val bodyStr = response.body?.string().orEmpty()
                    EpgHelper.parseEpgJson(bodyStr)
                } else {
                    emptyList()
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // --- FILMES (VOD) ---
    fun getVodCategories(): Flow<List<CategoryEntity>> = channelDao.getCategoriesByType("vod")

    fun getAllVods(): Flow<List<VodEntity>> = channelDao.getAllVods()

    fun getFavoriteVods(): Flow<List<VodEntity>> = channelDao.getFavoriteVods()

    fun getVodsByCategory(categoryId: String): Flow<List<VodEntity>> =
        channelDao.getVodsByCategory(categoryId)

    fun getFeaturedVods(): Flow<List<VodEntity>> = channelDao.getFeaturedVods()

    suspend fun toggleVodFavorite(vod: VodEntity) = withContext(Dispatchers.IO) {
        channelDao.setVodFavorite(vod.streamId, !vod.isFavorite)
    }

    suspend fun getVodCount(): Int {
        val count = channelDao.getVodCount()
        _vodCount.value = count
        return count
    }

    // --- PROGRESSO DE REPRODUÇÃO (CONTINUE ASSISTINDO) ---
    fun saveMovieProgress(streamId: Int, positionMs: Long, durationMs: Long) {
        val editor = prefs.edit()
        val isFinished = durationMs > 0 && positionMs >= (durationMs * 0.95)
        val isEligible = positionMs >= 60_000L && !isFinished

        if (isFinished) {
            editor.remove("vod_$streamId")
            val currentList = getContinueWatchingMovieIds().toMutableList()
            currentList.remove(streamId)
            editor.putString("continue_movie_ids", currentList.joinToString(","))
            editor.apply()
        } else if (isEligible) {
            editor.putLong("vod_$streamId", positionMs)
            editor.putLong("vod_dur_$streamId", durationMs)

            val currentList = getContinueWatchingMovieIds().toMutableList()
            currentList.remove(streamId)
            currentList.add(0, streamId)
            val trimmedList = currentList.take(20)
            editor.putString("continue_movie_ids", trimmedList.joinToString(","))
            editor.apply()
        }
    }

    fun getContinueWatchingMovieIds(): List<Int> {
        val raw = prefs.getString("continue_movie_ids", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }
    }

    fun saveSeriesProgress(seriesId: Int, episodeId: String, positionMs: Long, durationMs: Long) {
        val editor = prefs.edit()
        val isFinished = durationMs > 0 && positionMs >= (durationMs * 0.95)
        val isEligible = positionMs >= 60_000L && !isFinished

        if (isFinished) {
            editor.remove("vod_$episodeId")
            val currentList = getContinueWatchingSeriesIds().toMutableList()
            currentList.remove(seriesId)
            editor.putString("continue_series_ids", currentList.joinToString(","))
            editor.apply()
        } else if (isEligible) {
            editor.putLong("vod_$episodeId", positionMs)
            editor.putLong("vod_dur_$episodeId", durationMs)
            editor.putString("series_last_ep_$seriesId", episodeId)

            val currentList = getContinueWatchingSeriesIds().toMutableList()
            currentList.remove(seriesId)
            currentList.add(0, seriesId)
            val trimmedList = currentList.take(20)
            editor.putString("continue_series_ids", trimmedList.joinToString(","))
            editor.apply()
        }
    }

    fun getContinueWatchingSeriesIds(): List<Int> {
        val raw = prefs.getString("continue_series_ids", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(",").mapNotNull { it.trim().toIntOrNull() }
    }

    fun clearAllContinueWatching() {
        prefs.edit().clear().apply()
    }

    fun saveVodProgress(contentId: String, positionMs: Long) {
        if (positionMs > 5000) {
            prefs.edit().putLong("vod_$contentId", positionMs).apply()
        }
    }

    fun getVodProgress(contentId: String): Long {
        return prefs.getLong("vod_$contentId", 0L)
    }

    fun clearVodProgress(contentId: String) {
        prefs.edit().remove("vod_$contentId").apply()
    }

    fun saveVodProgress(streamId: Int, positionMs: Long) = saveVodProgress(streamId.toString(), positionMs)
    fun getVodProgress(streamId: Int): Long = getVodProgress(streamId.toString())
    fun clearVodProgress(streamId: Int) = clearVodProgress(streamId.toString())

    // --- SÉRIES ---
    fun getSeriesCategories(): Flow<List<CategoryEntity>> = channelDao.getCategoriesByType("series")

    fun getAllSeries(): Flow<List<SeriesEntity>> = channelDao.getAllSeries()

    fun getFavoriteSeries(): Flow<List<SeriesEntity>> = channelDao.getFavoriteSeries()

    fun getSeriesByCategory(categoryId: String): Flow<List<SeriesEntity>> =
        channelDao.getSeriesByCategory(categoryId)

    fun getFeaturedSeries(): Flow<List<SeriesEntity>> = channelDao.getFeaturedSeries()

    suspend fun toggleSeriesFavorite(series: SeriesEntity) = withContext(Dispatchers.IO) {
        channelDao.setSeriesFavorite(series.seriesId, !series.isFavorite)
    }

    suspend fun getSeriesCount(): Int {
        val count = channelDao.getSeriesCount()
        _seriesCount.value = count
        return count
    }

    // --- GERADORES DE URL ---
    fun buildLiveStreamUrl(
        serverDns: String,
        username: String,
        password: String,
        streamId: Int,
        protocol: String? = null
    ): String {
        val prot = protocol ?: SettingsHelper.getLiveProtocol(context)
        return UrlHelper.buildLiveStreamUrl(serverDns, username, password, streamId, prot)
    }

    fun buildVodStreamUrl(serverDns: String, username: String, password: String, streamId: Int, containerExt: String = "mp4"): String =
        UrlHelper.buildVodStreamUrl(serverDns, username, password, streamId, containerExt)

    private val syncMutex = Mutex()

    /** Avisos da última sincronização (ex.: "Filmes: HTTP 502"). Vazio = catálogo completo. */
    @Volatile
    var lastSyncWarnings: List<String> = emptyList()
        private set

    fun buildSeriesStreamUrl(serverDns: String, username: String, password: String, episodeId: String, containerExt: String = "mp4"): String =
        UrlHelper.buildSeriesStreamUrl(serverDns, username, password, episodeId, containerExt)

    /**
     * Limpa completamente o banco de dados e contagens (usado para alternar playlists).
     */
    suspend fun clearAllCatalog() = withContext(Dispatchers.IO) {
        channelDao.clearAllCatalogData()
        _liveCount.value = 0
        _vodCount.value = 0
        _seriesCount.value = 0
        clearEpgCache()
        Log.d("ZyveronRepo", "Catálogo local completamente zerado para nova playlist.")
    }

    /**
     * Sincronização completa e segura de Canais, Filmes e Séries (com preservação estrita de cache e failover automático de DNS)
     */
    suspend fun syncXtreamCatalog(
        serverDns: String,
        username: String,
        password: String,
        forceClearFirst: Boolean = false,
        fallbackDns: List<String> = emptyList(),
        onResolvedWorkingDns: ((String) -> Unit)? = null
    ): Result<Int> = withContext(Dispatchers.IO) {
        // Se uma sincronização anterior foi cancelada (troca de lista), aguarda ela liberar em vez de ignorar a nova
        val locked = syncMutex.tryLock() ||
            (kotlinx.coroutines.withTimeoutOrNull(90_000L) { syncMutex.lock(); true } == true)
        if (!locked) {
            Log.w("ZyveronRepo", "Outra sincronização ainda em andamento após 90s.")
            return@withContext Result.failure(IllegalStateException("Outra atualização ainda em andamento. Tente novamente."))
        }
        val warnings = mutableListOf<String>()
        lastSyncWarnings = emptyList()
        try {
            val cleanDns = UrlHelper.normalizeUrl(serverDns)
            val cleanUser = username.trim()
            val cleanPass = password.trim()

            if (cleanDns.isBlank() || cleanUser.isBlank()) {
                Log.w("ZyveronRepo", "DNS ou usuário ausente para sincronização.")
                return@withContext Result.failure(IllegalArgumentException("DNS ou usuário não configurado"))
            }

            val candidates = (listOf(cleanDns) + fallbackDns.map { UrlHelper.normalizeUrl(it) })
                .filter { it.isNotBlank() }
                .distinct()

            Log.d("ZyveronRepo", "Iniciando sincronização de catálogo em $cleanDns (candidatos=${candidates.size}, forceClear=$forceClearFirst)...")
            clearEpgCache()

            if (forceClearFirst) {
                channelDao.clearAllCatalogData()
                _liveCount.value = 0
                _vodCount.value = 0
                _seriesCount.value = 0
            }

            // 1. SINCRONIZA CANAIS AO VIVO COM FAILOVER AUTOMÁTICO ENTRE DNS PRINCIPAL E CONTINGÊNCIAS
            var liveError: Throwable? = null
            var workingDns = cleanDns
            var liveSuccess = false
            for (candidate in candidates) {
                try {
                    Log.d("ZyveronRepo", "Tentando sincronizar canais em: $candidate")
                    syncLiveStreams(candidate, cleanUser, cleanPass)
                    val currentLive = channelDao.getChannelCount()
                    _liveCount.value = currentLive
                    workingDns = candidate
                    liveSuccess = true
                    liveError = null
                    Log.d("ZyveronRepo", "Live channels sincronizados em $candidate: $currentLive canais.")
                    if (workingDns != cleanDns) {
                        onResolvedWorkingDns?.invoke(workingDns)
                    }
                    break
                } catch (t: Throwable) {
                    if (t is kotlinx.coroutines.CancellationException) throw t
                    liveError = t
                    Log.w("ZyveronRepo", "Falha em $candidate (${t.message}). Tentando próxima rota se disponível...")
                }
            }

            // 2. SINCRONIZA FILMES (VOD) NA ROTA FUNCIONAL
            if (liveSuccess || candidates.size == 1) {
                var vodAttempt = 0
                while (true) {
                    try {
                        syncVodStreams(workingDns, cleanUser, cleanPass)
                        val currentVod = channelDao.getVodCount()
                        _vodCount.value = currentVod
                        Log.d("ZyveronRepo", "VODs sincronizados em $workingDns: $currentVod filmes disponíveis.")
                        break
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        vodAttempt++
                        Log.e("ZyveronRepo", "Falha na sincronização de VODs (tentativa $vodAttempt): ${t.message}", t)
                        if (vodAttempt >= 2) {
                            warnings.add("Filmes: ${t.message ?: "falha ao baixar"}")
                            break
                        }
                        kotlinx.coroutines.delay(1500L)
                    }
                }

                // 3. SINCRONIZA SÉRIES NA ROTA FUNCIONAL
                var seriesAttempt = 0
                while (true) {
                    try {
                        syncSeriesStreams(workingDns, cleanUser, cleanPass)
                        val currentSeries = channelDao.getSeriesCount()
                        _seriesCount.value = currentSeries
                        Log.d("ZyveronRepo", "Séries sincronizadas em $workingDns: $currentSeries séries disponíveis.")
                        break
                    } catch (t: Throwable) {
                        if (t is kotlinx.coroutines.CancellationException) throw t
                        seriesAttempt++
                        Log.e("ZyveronRepo", "Falha na sincronização de Séries (tentativa $seriesAttempt): ${t.message}", t)
                        if (seriesAttempt >= 2) {
                            warnings.add("Séries: ${t.message ?: "falha ao baixar"}")
                            break
                        }
                        kotlinx.coroutines.delay(1500L)
                    }
                }
            } else {
                warnings.add("Canais: ${liveError?.message ?: "servidor indisponível"}")
            }

            val totalChannels = channelDao.getChannelCount()
            _liveCount.value = totalChannels
            _vodCount.value = channelDao.getVodCount()
            _seriesCount.value = channelDao.getSeriesCount()

            if (liveSuccess && totalChannels == 0) warnings.add("Canais: lista vazia no servidor")
            if (_vodCount.value == 0 && warnings.none { it.startsWith("Filmes") }) warnings.add("Filmes: nenhum filme retornado")
            if (_seriesCount.value == 0 && warnings.none { it.startsWith("Séries") }) warnings.add("Séries: nenhuma série retornada")
            lastSyncWarnings = warnings.toList()

            Log.d("ZyveronRepo", "Sincronização concluída: ${_liveCount.value} canais, ${_vodCount.value} filmes, ${_seriesCount.value} séries.")

            if (!liveSuccess && totalChannels == 0 && liveError != null) {
                Result.failure(liveError)
            } else {
                Result.success(totalChannels)
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e("ZyveronRepo", "Erro na sincronização de catálogo", t)
            Result.failure(t)
        } finally {
            syncMutex.unlock()
        }
    }

    // --- PARSERS STREAMING VIA JSONREADER (MÁXIMA VELOCIDADE E ZERO OOM EM TV BOXES) ---

    private fun JsonReader.nextStringOrNull(): String? {
        return try {
            if (peek() == JsonToken.NULL) {
                nextNull()
                null
            } else {
                nextString().trim().takeIf { it.isNotEmpty() }
            }
        } catch (_: Exception) {
            try { skipValue() } catch (_: Exception) {}
            null
        }
    }

    private fun JsonReader.nextIntOrZero(default: Int = 0): Int {
        return try {
            when (peek()) {
                JsonToken.NULL -> {
                    nextNull()
                    default
                }
                JsonToken.NUMBER -> nextInt()
                JsonToken.STRING -> nextString().trim().toIntOrNull() ?: default
                else -> {
                    skipValue()
                    default
                }
            }
        } catch (_: Exception) {
            try { skipValue() } catch (_: Exception) {}
            default
        }
    }

    private fun parseCategoriesStreaming(inputStream: InputStream, type: String): List<CategoryEntity> {
        val categories = ArrayList<CategoryEntity>(300)
        val reader = JsonReader(InputStreamReader(inputStream, Charsets.UTF_8))
        try {
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                reader.beginArray()
                var fallbackIdx = 0
                while (reader.hasNext()) {
                    fallbackIdx++
                    var categoryId = "$fallbackIdx"
                    var categoryName = "Geral"
                    var parentId = 0

                    if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "category_id" -> {
                                    categoryId = if (reader.peek() == JsonToken.NUMBER) {
                                        reader.nextInt().toString()
                                    } else {
                                        reader.nextStringOrNull() ?: "$fallbackIdx"
                                    }
                                }
                                "category_name" -> categoryName = reader.nextStringOrNull() ?: "Geral"
                                "parent_id" -> parentId = reader.nextIntOrZero(0)
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()

                        if (categoryName.isNotBlank()) {
                            categories.add(
                                CategoryEntity(
                                    categoryId = categoryId,
                                    categoryName = categoryName,
                                    parentId = parentId,
                                    type = type
                                )
                            )
                        }
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endArray()
            }
        } catch (e: Exception) {
            Log.w("ZyveronRepo", "Aviso ao ler categorias streaming ($type): ${e.message}")
        } finally {
            try { reader.close() } catch (_: Exception) {}
        }
        return categories
    }

    private fun parseChannelsStreaming(inputStream: InputStream): Pair<List<ChannelEntity>, String?> {
        val channels = ArrayList<ChannelEntity>(3500)
        var authErrorMsg: String? = null
        val reader = JsonReader(InputStreamReader(inputStream, Charsets.UTF_8))
        try {
            val token = reader.peek()
            if (token == JsonToken.BEGIN_ARRAY) {
                reader.beginArray()
                var fallbackIdx = 0
                while (reader.hasNext()) {
                    fallbackIdx++
                    var streamId = 0
                    var num = fallbackIdx
                    var name = ""
                    var streamIcon: String? = null
                    var epgChannelId: String? = null
                    var categoryId = "0"

                    if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "stream_id" -> streamId = reader.nextIntOrZero(0)
                                "num" -> num = reader.nextIntOrZero(fallbackIdx)
                                "name" -> name = reader.nextStringOrNull() ?: ""
                                "stream_icon" -> streamIcon = reader.nextStringOrNull()
                                "epg_channel_id" -> epgChannelId = reader.nextStringOrNull()
                                "category_id" -> {
                                    categoryId = if (reader.peek() == JsonToken.NUMBER) {
                                        reader.nextInt().toString()
                                    } else {
                                        reader.nextStringOrNull() ?: "0"
                                    }
                                }
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()

                        if (streamId > 0 && name.isNotBlank()) {
                            channels.add(
                                ChannelEntity(
                                    streamId = streamId,
                                    num = num,
                                    name = name,
                                    streamIcon = streamIcon,
                                    epgChannelId = epgChannelId,
                                    categoryId = categoryId,
                                    isFavorite = false
                                )
                            )
                        }
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endArray()
            } else if (token == JsonToken.BEGIN_OBJECT) {
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() == "user_info" && reader.peek() == JsonToken.BEGIN_OBJECT) {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "message" -> authErrorMsg = reader.nextStringOrNull()
                                "status" -> if (authErrorMsg == null) authErrorMsg = reader.nextStringOrNull()
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endObject()
            }
        } catch (e: Exception) {
            Log.w("ZyveronRepo", "Aviso ao ler canais ao vivo streaming: ${e.message}")
        } finally {
            try { reader.close() } catch (_: Exception) {}
        }
        return Pair(channels, authErrorMsg)
    }

    private fun parseVodsStreaming(inputStream: InputStream): List<VodEntity> {
        val vods = ArrayList<VodEntity>(16000)
        val reader = JsonReader(InputStreamReader(inputStream, Charsets.UTF_8))
        try {
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                reader.beginArray()
                var fallbackIdx = 0
                while (reader.hasNext()) {
                    fallbackIdx++
                    var streamId = 0
                    var num = fallbackIdx
                    var name = ""
                    var streamIcon: String? = null
                    var rating: String? = null
                    var year: String? = null
                    var categoryId = "0"
                    var containerExtension = "mp4"

                    if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "stream_id" -> streamId = reader.nextIntOrZero(0)
                                "num" -> num = reader.nextIntOrZero(fallbackIdx)
                                "name" -> name = reader.nextStringOrNull() ?: ""
                                "stream_icon" -> streamIcon = reader.nextStringOrNull()
                                "rating" -> rating = reader.nextStringOrNull()
                                "year" -> year = reader.nextStringOrNull()
                                "category_id" -> {
                                    categoryId = if (reader.peek() == JsonToken.NUMBER) {
                                        reader.nextInt().toString()
                                    } else {
                                        reader.nextStringOrNull() ?: "0"
                                    }
                                }
                                "container_extension" -> containerExtension = reader.nextStringOrNull() ?: "mp4"
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()

                        if (streamId > 0 && name.isNotBlank()) {
                            vods.add(
                                VodEntity(
                                    streamId = streamId,
                                    num = num,
                                    name = name,
                                    streamIcon = streamIcon,
                                    rating = rating,
                                    year = year,
                                    categoryId = categoryId,
                                    containerExtension = containerExtension
                                )
                            )
                        }
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endArray()
            }
        } catch (e: Exception) {
            Log.w("ZyveronRepo", "Aviso ao ler VOD streaming: ${e.message}")
        } finally {
            try { reader.close() } catch (_: Exception) {}
        }
        return vods
    }

    private fun parseSeriesStreaming(inputStream: InputStream): List<SeriesEntity> {
        val seriesList = ArrayList<SeriesEntity>(6000)
        val reader = JsonReader(InputStreamReader(inputStream, Charsets.UTF_8))
        try {
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                reader.beginArray()
                var fallbackIdx = 0
                while (reader.hasNext()) {
                    fallbackIdx++
                    var seriesId = 0
                    var num = fallbackIdx
                    var name = ""
                    var cover: String? = null
                    var plot: String? = null
                    var cast: String? = null
                    var rating: String? = null
                    var year: String? = null
                    var genre: String? = null
                    var categoryId = "0"

                    if (reader.peek() == JsonToken.BEGIN_OBJECT) {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            when (reader.nextName()) {
                                "series_id" -> seriesId = reader.nextIntOrZero(0)
                                "num" -> num = reader.nextIntOrZero(fallbackIdx)
                                "name" -> name = reader.nextStringOrNull() ?: ""
                                "cover" -> cover = reader.nextStringOrNull()
                                "plot" -> plot = reader.nextStringOrNull()
                                "cast" -> cast = reader.nextStringOrNull()
                                "rating" -> rating = reader.nextStringOrNull()
                                "year" -> year = reader.nextStringOrNull()
                                "genre" -> genre = reader.nextStringOrNull()
                                "category_id" -> {
                                    categoryId = if (reader.peek() == JsonToken.NUMBER) {
                                        reader.nextInt().toString()
                                    } else {
                                        reader.nextStringOrNull() ?: "0"
                                    }
                                }
                                else -> reader.skipValue()
                            }
                        }
                        reader.endObject()

                        if (seriesId > 0 && name.isNotBlank()) {
                            seriesList.add(
                                SeriesEntity(
                                    seriesId = seriesId,
                                    num = num,
                                    name = name,
                                    cover = cover,
                                    plot = plot,
                                    cast = cast,
                                    rating = rating,
                                    year = year,
                                    genre = genre,
                                    categoryId = categoryId
                                )
                            )
                        }
                    } else {
                        reader.skipValue()
                    }
                }
                reader.endArray()
            }
        } catch (e: Exception) {
            Log.w("ZyveronRepo", "Aviso ao ler séries streaming: ${e.message}")
        } finally {
            try { reader.close() } catch (_: Exception) {}
        }
        return seriesList
    }

    private suspend fun syncLiveStreams(cleanDns: String, username: String, password: String) {
        val savedFavoriteIds = try { channelDao.getFavoriteStreamIds() } catch (_: Throwable) { emptyList() }
        val encUser = java.net.URLEncoder.encode(username.trim(), "UTF-8")
        val encPass = java.net.URLEncoder.encode(password.trim(), "UTF-8")

        // Categorias Live via Streaming
        val parsedCategories = mutableListOf<CategoryEntity>()
        try {
            val catUrl = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_live_categories"
            client.newCall(Request.Builder().url(catUrl).build()).execute().use { response ->
                if (response.isSuccessful) {
                    response.body?.byteStream()?.let { stream ->
                        parsedCategories.addAll(parseCategoriesStreaming(stream, "live"))
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w("ZyveronRepo", "Erro ao buscar categorias de canais: ${t.message}")
        }

        // Streams Live via Streaming
        val parsedChannels = mutableListOf<ChannelEntity>()
        var authErrorMsg: String? = null
        try {
            val liveUrl = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_live_streams"
            client.newCall(Request.Builder().url(liveUrl).build()).execute().use { response ->
                if (response.isSuccessful) {
                    response.body?.byteStream()?.let { stream ->
                        val result = parseChannelsStreaming(stream)
                        parsedChannels.addAll(result.first)
                        authErrorMsg = result.second
                    }
                } else {
                    authErrorMsg = "Servidor retornou erro HTTP ${response.code}"
                }
            }
        } catch (t: Throwable) {
            Log.w("ZyveronRepo", "Erro ao buscar canais ao vivo: ${t.message}")
            throw t
        }

        if (authErrorMsg != null) {
            throw IllegalStateException(authErrorMsg)
        }

        if (parsedChannels.isNotEmpty()) {
            channelDao.replaceLiveCatalog(parsedCategories, parsedChannels)
            if (savedFavoriteIds.isNotEmpty()) {
                try { channelDao.markFavorites(savedFavoriteIds) } catch (_: Throwable) {}
            }
            Log.d("ZyveronRepo", "Atualizados ${parsedChannels.size} canais e ${parsedCategories.size} categorias com sucesso.")
        } else {
            Log.w("ZyveronRepo", "Nenhum canal ao vivo retornado pela API. Mantendo catálogo anterior.")
        }
    }

    private suspend fun syncVodStreams(cleanDns: String, username: String, password: String) {
        val savedFavoriteVodIds = try { channelDao.getFavoriteVodIds() } catch (_: Throwable) { emptyList() }
        val encUser = java.net.URLEncoder.encode(username.trim(), "UTF-8")
        val encPass = java.net.URLEncoder.encode(password.trim(), "UTF-8")

        // Categorias VOD via Streaming
        val parsedCategories = mutableListOf<CategoryEntity>()
        try {
            val catUrl = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_vod_categories"
            client.newCall(Request.Builder().url(catUrl).build()).execute().use { response ->
                if (response.isSuccessful) {
                    response.body?.byteStream()?.let { stream ->
                        parsedCategories.addAll(parseCategoriesStreaming(stream, "vod"))
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w("ZyveronRepo", "Erro ao buscar categorias de VOD: ${t.message}")
        }

        // Filmes VOD via Streaming (zero OOM e velocidade ultra-rápida)
        val parsedVods = mutableListOf<VodEntity>()
        var vodFetchError: String? = null
        try {
            val vodUrl = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_vod_streams"
            client.newCall(Request.Builder().url(vodUrl).build()).execute().use { response ->
                if (response.isSuccessful) {
                    response.body?.byteStream()?.let { stream ->
                        parsedVods.addAll(parseVodsStreaming(stream))
                    }
                } else {
                    vodFetchError = "HTTP ${response.code}"
                }
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w("ZyveronRepo", "Erro ao buscar filmes VOD: ${t.message}")
            vodFetchError = t.message ?: "erro de conexão"
        }
        if (parsedVods.isEmpty() && vodFetchError != null) {
            throw IllegalStateException(vodFetchError)
        }

        if (parsedVods.isNotEmpty()) {
            channelDao.replaceVodCatalog(parsedCategories, parsedVods)
            if (savedFavoriteVodIds.isNotEmpty()) {
                try { channelDao.markVodFavorites(savedFavoriteVodIds) } catch (_: Throwable) {}
            }
            Log.d("ZyveronRepo", "Atualizados ${parsedVods.size} filmes e ${parsedCategories.size} categorias de VOD com sucesso.")
        } else {
            Log.w("ZyveronRepo", "Nenhum filme retornado pela API. Mantendo filmes anteriores no banco.")
        }
    }

    private suspend fun syncSeriesStreams(cleanDns: String, username: String, password: String) {
        val savedFavoriteSeriesIds = try { channelDao.getFavoriteSeriesIds() } catch (_: Throwable) { emptyList() }
        val encUser = java.net.URLEncoder.encode(username.trim(), "UTF-8")
        val encPass = java.net.URLEncoder.encode(password.trim(), "UTF-8")

        // Categorias Séries via Streaming
        val parsedCategories = mutableListOf<CategoryEntity>()
        try {
            val catUrl = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_series_categories"
            client.newCall(Request.Builder().url(catUrl).build()).execute().use { response ->
                if (response.isSuccessful) {
                    response.body?.byteStream()?.let { stream ->
                        parsedCategories.addAll(parseCategoriesStreaming(stream, "series"))
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w("ZyveronRepo", "Erro ao buscar categorias de séries: ${t.message}")
        }

        // Séries via Streaming
        val parsedSeries = mutableListOf<SeriesEntity>()
        var seriesFetchError: String? = null
        try {
            val seriesUrl = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_series"
            client.newCall(Request.Builder().url(seriesUrl).build()).execute().use { response ->
                if (response.isSuccessful) {
                    response.body?.byteStream()?.let { stream ->
                        parsedSeries.addAll(parseSeriesStreaming(stream))
                    }
                } else {
                    seriesFetchError = "HTTP ${response.code}"
                }
            }
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.w("ZyveronRepo", "Erro ao buscar séries: ${t.message}")
            seriesFetchError = t.message ?: "erro de conexão"
        }
        if (parsedSeries.isEmpty() && seriesFetchError != null) {
            throw IllegalStateException(seriesFetchError)
        }

        if (parsedSeries.isNotEmpty()) {
            channelDao.replaceSeriesCatalog(parsedCategories, parsedSeries)
            if (savedFavoriteSeriesIds.isNotEmpty()) {
                try { channelDao.markSeriesFavorites(savedFavoriteSeriesIds) } catch (_: Throwable) {}
            }
            Log.d("ZyveronRepo", "Atualizadas ${parsedSeries.size} séries e ${parsedCategories.size} categorias de séries com sucesso.")
        } else {
            Log.w("ZyveronRepo", "Nenhum série retornada pela API. Mantendo séries anteriores no banco.")
        }
    }

    /**
     * Busca temporadas e episódios de uma série específica via Xtream API
     */
    suspend fun getSeriesSeasonsAndEpisodes(
        serverDns: String,
        username: String,
        password: String,
        seriesId: Int
    ): Result<List<SeasonEpisodes>> = withContext(Dispatchers.IO) {
        try {
            val cleanDns = UrlHelper.normalizeUrl(serverDns)
            val encUser = java.net.URLEncoder.encode(username.trim(), "UTF-8")
            val encPass = java.net.URLEncoder.encode(password.trim(), "UTF-8")
            val url = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_series_info&series_id=$seriesId"
            val request = Request.Builder().url(url).build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("HTTP ${response.code} ao obter episódios"))
                }

                val json = JSONObject(response.body?.string() ?: "{}")
                val episodesObj = json.optJSONObject("episodes") ?: JSONObject()
                val seasonsResult = mutableListOf<SeasonEpisodes>()

                val seasonKeys = episodesObj.keys()
                while (seasonKeys.hasNext()) {
                    val sKey = seasonKeys.next()
                    val sNum = sKey.toIntOrNull() ?: 1
                    val epArray = episodesObj.optJSONArray(sKey) ?: JSONArray()
                    val epList = mutableListOf<EpisodeItem>()

                    for (i in 0 until epArray.length()) {
                        val epObj = epArray.getJSONObject(i)
                        epList.add(
                            EpisodeItem(
                                id = epObj.optString("id", "${seriesId}_${sNum}_$i"),
                                episodeNum = epObj.optInt("episode_num", i + 1),
                                title = epObj.optString("title", "Episódio ${i + 1}"),
                                containerExtension = epObj.optString("container_extension", "mp4")
                            )
                        )
                    }

                    if (epList.isNotEmpty()) {
                        seasonsResult.add(SeasonEpisodes(seasonNumber = sNum, episodes = epList))
                    }
                }

                seasonsResult.sortBy { it.seasonNumber }
                Result.success(seasonsResult)
            }
        } catch (e: Exception) {
            Log.e("ZyveronRepo", "Erro ao carregar episódios da série $seriesId", e)
            Result.failure(e)
        }
    }

    suspend fun getVodRealInfo(
        serverDns: String,
        username: String,
        password: String,
        vodId: Int,
        fallbackTitle: String
    ): VodRealInfo = withContext(Dispatchers.IO) {
        var result = VodRealInfo()
        if (serverDns.isNotBlank() && username.isNotBlank()) {
            try {
                val cleanDns = UrlHelper.normalizeUrl(serverDns)
                val encUser = java.net.URLEncoder.encode(username.trim(), "UTF-8")
                val encPass = java.net.URLEncoder.encode(password.trim(), "UTF-8")
                val url = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_vod_info&vod_id=$vodId"
                val request = Request.Builder().url(url).build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val json = JSONObject(response.body?.string() ?: "{}")
                        val info = json.optJSONObject("info")
                        if (info != null) {
                            val plot = info.optString("plot", "").ifBlank {
                                info.optString("description", "").ifBlank {
                                    info.optString("overview", "")
                                }
                            }.trim()
                            result = VodRealInfo(
                                plot = plot,
                                genre = info.optString("genre", "").trim(),
                                releaseDate = info.optString("releasedate", "").ifBlank {
                                    info.optString("releaseDate", "")
                                }.trim(),
                                duration = info.optString("duration", "").trim(),
                                rating = info.optString("rating", "").trim(),
                                cast = info.optString("cast", "").ifBlank {
                                    info.optString("actors", "")
                                }.trim(),
                                director = info.optString("director", "").trim()
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w("ZyveronRepo", "Aviso ao buscar get_vod_info $vodId: ${e.message}")
            }
        }

        if (result.plot.isBlank()) {
            val wikiPlot = fetchWikipediaSynopsis(fallbackTitle, isSeries = false)
            if (wikiPlot.isNotBlank()) {
                result = result.copy(plot = wikiPlot)
            }
        }
        result
    }

    suspend fun getSeriesRealPlot(
        serverDns: String,
        username: String,
        password: String,
        seriesId: Int,
        fallbackTitle: String,
        existingPlot: String?
    ): String = withContext(Dispatchers.IO) {
        val initial = existingPlot?.trim().orEmpty()
        if (initial.isNotBlank() && !initial.equals("null", ignoreCase = true)) {
            return@withContext initial
        }

        var apiPlot = ""
        if (serverDns.isNotBlank() && username.isNotBlank()) {
            try {
                val cleanDns = UrlHelper.normalizeUrl(serverDns)
                val encUser = java.net.URLEncoder.encode(username.trim(), "UTF-8")
                val encPass = java.net.URLEncoder.encode(password.trim(), "UTF-8")
                val url = "$cleanDns/player_api.php?username=$encUser&password=$encPass&action=get_series_info&series_id=$seriesId"
                val request = Request.Builder().url(url).build()
                client.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val json = JSONObject(response.body?.string() ?: "{}")
                        val info = json.optJSONObject("info")
                        apiPlot = info?.optString("plot", "")?.trim().orEmpty()
                        if (apiPlot.equals("null", ignoreCase = true)) apiPlot = ""
                    }
                }
            } catch (e: Exception) {
                Log.w("ZyveronRepo", "Aviso ao buscar sinopse série $seriesId: ${e.message}")
            }
        }

        if (apiPlot.isNotBlank()) return@withContext apiPlot
        fetchWikipediaSynopsis(fallbackTitle, isSeries = true)
    }

    private fun fetchWikipediaSynopsis(rawTitle: String, isSeries: Boolean): String {
        val cleanTitle = rawTitle
            .replace(Regex("\\[.*?\\]|\\(.*?\\)"), " ")
            .replace(Regex("\\b(DUB|LEG|DUBLADO|LEGENDADO|4K|FHD|HD|SD|CAM|WEB-DL)\\b", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleanTitle.length < 2) return ""
        val query = if (isSeries) "$cleanTitle série" else "$cleanTitle filme"
        return try {
            val encQ = java.net.URLEncoder.encode(query, "UTF-8")
            val searchUrl = "https://pt.wikipedia.org/w/api.php?action=query&list=search&srsearch=$encQ&srlimit=1&format=json"
            val req1 = Request.Builder().url(searchUrl).header("User-Agent", "ZyveronPlay/2.9").build()
            var pageTitle = ""
            client.newCall(req1).execute().use { resp ->
                if (resp.isSuccessful) {
                    val root = JSONObject(resp.body?.string() ?: "{}")
                    val arr = root.optJSONObject("query")?.optJSONArray("search")
                    if (arr != null && arr.length() > 0) {
                        pageTitle = arr.getJSONObject(0).optString("title", "")
                    }
                }
            }
            if (pageTitle.isBlank()) return ""
            val encT = java.net.URLEncoder.encode(pageTitle, "UTF-8")
            val extractUrl = "https://pt.wikipedia.org/w/api.php?action=query&prop=extracts&exintro=1&explaintext=1&exsentences=4&titles=$encT&format=json"
            val req2 = Request.Builder().url(extractUrl).header("User-Agent", "ZyveronPlay/2.9").build()
            client.newCall(req2).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                val root = JSONObject(resp.body?.string() ?: "{}")
                val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return ""
                val keys = pages.keys()
                if (!keys.hasNext()) return ""
                val pageObj = pages.optJSONObject(keys.next()) ?: return ""
                pageObj.optString("extract", "").trim()
            }
        } catch (_: Exception) {
            ""
        }
    }
}
