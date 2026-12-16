package com.zyveron.music

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.abs

object MusicRepository {
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    @Volatile
    private var npReady = false

    val genres = listOf(
        GenreItem("top-brasil", "Top 100 Brasil", "Top Brasil Hits", 0xFF10B981),
        GenreItem("sertanejo", "Sertanejo", "Sertanejo Universitario", 0xFFF59E0B),
        GenreItem("pop", "Pop Atual", "Pop Hits Brasil", 0xFF0EA5E9),
        GenreItem("rock", "Rock Clássico", "Classic Rock Hits", 0xFFEF4444),
        GenreItem("eletronica", "Eletrônica", "Electronic Dance", 0xFF6366F1),
        GenreItem("funk", "Funk & Trap", "Funk Brasil Hits", 0xFFEC4899),
        GenreItem("gospel", "Gospel", "Louvor Gospel Brasil", 0xFF14B8A6),
        GenreItem("pagode", "Pagode", "Pagode Sucessos", 0xFFF97316)
    )

    private fun ensureNewPipe() {
        if (npReady) return
        synchronized(this) {
            if (npReady) return
            NewPipe.init(object : Downloader() {
                override fun execute(request: NpRequest): NpResponse {
                    val builder = Request.Builder().url(request.url())
                        .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36")
                    request.headers().forEach { (k, vals) ->
                        vals.forEach { v -> builder.addHeader(k, v) }
                    }
                    val req = if (request.httpMethod() == "POST") {
                        val bodyBytes = request.dataToSend() ?: ByteArray(0)
                        builder.post(okhttp3.RequestBody.create(null, bodyBytes)).build()
                    } else {
                        builder.get().build()
                    }
                    client.newCall(req).execute().use { resp ->
                        val bodyStr = resp.body?.string().orEmpty()
                        return NpResponse(resp.code, resp.message, resp.headers.toMultimap(), bodyStr, resp.request.url.toString())
                    }
                }
            })
            npReady = true
        }
    }

    suspend fun fetchTopBrasil(): List<Track> = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("https://api.deezer.com/chart/0/tracks?limit=25").build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val data = JsonParser.parseString(resp.body?.string().orEmpty())
                        .asJsonObject.getAsJsonArray("data")
                    return@withContext data.mapNotNull { el ->
                        val o = el.asJsonObject
                        val album = o.getAsJsonObject("album")
                        val artist = o.getAsJsonObject("artist")
                        val cover = album?.get("cover_xl")?.asString
                            ?: album?.get("cover_big")?.asString
                            ?: artist?.get("picture_big")?.asString ?: ""
                        Track(
                            id = "dz_${o.get("id")?.asString ?: return@mapNotNull null}",
                            title = o.get("title")?.asString ?: "",
                            artist = artist?.get("name")?.asString ?: "Artista",
                            album = album?.get("title")?.asString ?: "",
                            cover = cover,
                            duration = o.get("duration")?.asInt ?: 0
                        )
                    }
                }
            }
        } catch (_: Exception) {}
        searchTracks("Top Brasil 2026")
    }

    suspend fun searchTracks(query: String): List<Track> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val encoded = URLEncoder.encode(q, "UTF-8")
        try {
            val req = Request.Builder().url("https://api.deezer.com/search?limit=28&q=$encoded").build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val data = JsonParser.parseString(resp.body?.string().orEmpty())
                        .asJsonObject.getAsJsonArray("data")
                    val list = data.mapNotNull { el ->
                        val o = el.asJsonObject
                        val album = o.getAsJsonObject("album")
                        val artist = o.getAsJsonObject("artist")
                        val cover = album?.get("cover_xl")?.asString
                            ?: album?.get("cover_big")?.asString
                            ?: artist?.get("picture_big")?.asString ?: ""
                        Track(
                            id = "dz_${o.get("id")?.asString ?: return@mapNotNull null}",
                            title = o.get("title")?.asString ?: "",
                            artist = artist?.get("name")?.asString ?: "Artista",
                            album = album?.get("title")?.asString ?: "",
                            cover = cover,
                            duration = o.get("duration")?.asInt ?: 0
                        )
                    }
                    if (list.isNotEmpty()) return@withContext list
                }
            }
        } catch (_: Exception) {}

        // Fallback iTunes
        try {
            val req = Request.Builder().url("https://itunes.apple.com/search?country=BR&media=music&entity=song&limit=25&term=$encoded").build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val results = JsonParser.parseString(resp.body?.string().orEmpty())
                        .asJsonObject.getAsJsonArray("results")
                    return@withContext results.mapNotNull { el ->
                        val o = el.asJsonObject
                        val title = o.get("trackName")?.asString ?: return@mapNotNull null
                        val art = o.get("artworkUrl100")?.asString?.replace("100x100bb", "600x600bb") ?: ""
                        Track(
                            id = "it_${o.get("trackId")?.asString ?: title.hashCode()}",
                            title = title,
                            artist = o.get("artistName")?.asString ?: "Artista",
                            album = o.get("collectionName")?.asString ?: "",
                            cover = art,
                            duration = ((o.get("trackTimeMillis")?.asLong ?: 0L) / 1000L).toInt()
                        )
                    }
                }
            }
        } catch (_: Exception) {}
        emptyList()
    }

    suspend fun searchYouTube(query: String): List<YouTubeVideo> = withContext(Dispatchers.IO) {
        try {
            ensureNewPipe()
            val extractor = ServiceList.YouTube.getSearchExtractor(query)
            extractor.fetchPage()
            return@withContext extractor.initialPage.items
                .filterIsInstance<StreamInfoItem>()
                .take(18)
                .map { item ->
                    val id = item.url.substringAfter("v=").substringBefore("&")
                    val thumb = item.thumbnails.maxByOrNull { it.width }?.url
                        ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
                    val dur = if (item.duration > 0) {
                        "${item.duration / 60}:${"%02d".format(item.duration % 60)}"
                    } else ""
                    YouTubeVideo(
                        id = id,
                        title = item.name,
                        channel = item.uploaderName ?: "YouTube",
                        duration = dur,
                        thumbnail = thumb
                    )
                }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun resolveAudioStreamUrl(track: Track): String? = withContext(Dispatchers.IO) {
        if (track.localPath.isNotBlank() && File(track.localPath).exists()) {
            return@withContext track.localPath
        }
        try {
            ensureNewPipe()
            val search = ServiceList.YouTube.getSearchExtractor("${track.artist} ${track.title} audio")
            search.fetchPage()
            val candidates = search.initialPage.items.filterIsInstance<StreamInfoItem>().take(6)
            val chosen = if (track.duration > 0) {
                candidates.minByOrNull { item ->
                    if (item.duration > 0) abs(item.duration - track.duration) else 999L
                }
            } else {
                candidates.firstOrNull()
            } ?: return@withContext null

            val info = StreamInfo.getInfo(ServiceList.YouTube, chosen.url)
            val m4aAudio = info.audioStreams
                .filter { it.content.isNotBlank() && (it.format?.name?.contains("M4A", ignoreCase = true) == true) }
                .maxByOrNull { it.averageBitrate }
            if (m4aAudio != null) return@withContext m4aAudio.content

            val anyAudio = info.audioStreams
                .filter { it.content.isNotBlank() }
                .maxByOrNull { it.averageBitrate }
            if (anyAudio != null) return@withContext anyAudio.content

            val muxedFallback = info.videoStreams
                .filter { it.content.isNotBlank() }
                .minByOrNull { it.resolution.replace("p", "").toIntOrNull() ?: 9999 }
            if (muxedFallback != null) return@withContext muxedFallback.content
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun resolveYouTubeVideoUrl(videoId: String): Pair<String, String?>? = withContext(Dispatchers.IO) {
        try {
            ensureNewPipe()
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$videoId")
            val muxed = info.videoStreams
                .filter { it.content.isNotBlank() }
                .maxByOrNull { it.resolution.replace("p", "").toIntOrNull() ?: 0 }
            if (muxed != null) return@withContext muxed.content to null
            val vid = info.videoOnlyStreams.firstOrNull { it.content.isNotBlank() }?.content
            val aud = info.audioStreams.maxByOrNull { it.averageBitrate }?.content
            if (vid != null) return@withContext vid to aud
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun fetchLyrics(track: Track): Pair<List<LyricLine>, String> = withContext(Dispatchers.IO) {
        try {
            val t = URLEncoder.encode(track.title, "UTF-8")
            val a = URLEncoder.encode(track.artist, "UTF-8")
            val req = Request.Builder().url("https://lrclib.net/api/search?track_name=$t&artist_name=$a").build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonArray
                    for (el in arr) {
                        val o = el.asJsonObject
                        val synced = o.get("syncedLyrics")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        val plain = o.get("plainLyrics")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        if (synced.isNotBlank()) {
                            return@withContext parseLrc(synced) to plain
                        }
                        if (plain.isNotBlank()) {
                            return@withContext emptyList<LyricLine>() to plain
                        }
                    }
                }
            }
        } catch (_: Exception) {}
        emptyList<LyricLine>() to ""
    }

    private fun parseLrc(lrc: String): List<LyricLine> {
        val regex = Regex("""^\[(\d{2}):(\d{2})(?:\.(\d{2,3}))?\]\s*(.*)$""")
        return lrc.lines().mapNotNull { line ->
            val m = regex.matchEntire(line.trim()) ?: return@mapNotNull null
            val min = m.groupValues[1].toInt()
            val sec = m.groupValues[2].toInt()
            val ms = m.groupValues[3].padEnd(3, '0').toIntOrNull() ?: 0
            val text = m.groupValues[4].trim()
            if (text.isEmpty()) null else LyricLine(min * 60.0 + sec + ms / 1000.0, text)
        }
    }

    // --- Offline, Favoritos e Listas ---
    fun getOfflineTracks(context: Context): List<Track> = loadList(context, "offline_tracks")
    fun getFavorites(context: Context): List<Track> = loadList(context, "favorite_tracks")
    fun getPlaylist(context: Context): List<Track> = loadList(context, "playlist_tracks")

    fun toggleFavorite(context: Context, track: Track): Boolean {
        val list = getFavorites(context).toMutableList()
        val exists = list.any { it.id == track.id }
        if (exists) list.removeAll { it.id == track.id } else list.add(0, track)
        saveList(context, "favorite_tracks", list)
        return !exists
    }

    fun getPlaylists(context: Context): MutableList<UserPlaylist> {
        val json = context.getSharedPreferences("zm_library", Context.MODE_PRIVATE)
            .getString("user_playlists", null)
        val type = object : TypeToken<MutableList<UserPlaylist>>() {}.type
        val parsed = if (json != null) {
            runCatching { gson.fromJson<MutableList<UserPlaylist>>(json, type) }.getOrNull()
        } else null
        if (!parsed.isNullOrEmpty()) return parsed
        val legacy = getPlaylist(context).toMutableList()
        val def = mutableListOf(UserPlaylist("pl-1", "Minhas Favoritas", legacy))
        savePlaylists(context, def)
        return def
    }

    fun savePlaylists(context: Context, list: List<UserPlaylist>) {
        context.getSharedPreferences("zm_library", Context.MODE_PRIVATE)
            .edit().putString("user_playlists", gson.toJson(list)).apply()
    }

    fun createPlaylist(context: Context, name: String): UserPlaylist {
        val clean = name.trim().ifEmpty { "Nova Lista" }
        val all = getPlaylists(context)
        val pl = UserPlaylist("pl-${System.currentTimeMillis()}", clean)
        all.add(pl)
        savePlaylists(context, all)
        return pl
    }

    fun deletePlaylist(context: Context, playlistId: String) {
        val all = getPlaylists(context)
        if (all.size <= 1) {
            all.firstOrNull()?.tracks?.clear()
        } else {
            all.removeAll { it.id == playlistId }
        }
        savePlaylists(context, all)
    }

    fun addToPlaylist(context: Context, track: Track, playlistId: String? = null) {
        val all = getPlaylists(context)
        val target = all.firstOrNull { it.id == playlistId } ?: all.first()
        if (target.tracks.none { it.id == track.id }) {
            target.tracks.add(0, track)
            savePlaylists(context, all)
        }
    }

    fun removeFromPlaylist(context: Context, playlistId: String, trackId: String) {
        val all = getPlaylists(context)
        val target = all.firstOrNull { it.id == playlistId } ?: return
        target.tracks.removeAll { it.id == trackId }
        savePlaylists(context, all)
    }

    fun importFavoritesToPlaylist(context: Context, playlistId: String) {
        val all = getPlaylists(context)
        val target = all.firstOrNull { it.id == playlistId } ?: return
        getFavorites(context).forEach { fav ->
            if (target.tracks.none { it.id == fav.id }) {
                target.tracks.add(fav)
            }
        }
        savePlaylists(context, all)
    }

    fun removeOfflineTrack(context: Context, trackId: String) {
        val list = getOfflineTracks(context).toMutableList()
        val removed = list.firstOrNull { it.id == trackId }
        if (removed != null && removed.localPath.isNotBlank()) {
            runCatching { File(removed.localPath).delete() }
        }
        list.removeAll { it.id == trackId }
        saveList(context, "offline_tracks", list)
    }

    suspend fun downloadTrackOffline(context: Context, track: Track): Track? = withContext(Dispatchers.IO) {
        val url = resolveAudioStreamUrl(track) ?: return@withContext null
        val dir = File(context.filesDir, "offline_music").apply { mkdirs() }
        val safeId = track.id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val outFile = File(dir, "$safeId.m4a")
        val req = Request.Builder().url(url).build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@withContext null
            val body = resp.body ?: return@withContext null
            outFile.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        val saved = track.copy(localPath = outFile.absolutePath)
        val list = getOfflineTracks(context).toMutableList()
        list.removeAll { it.id == track.id }
        list.add(0, saved)
        saveList(context, "offline_tracks", list)
        saved
    }

    private fun loadList(context: Context, key: String): List<Track> {
        val json = context.getSharedPreferences("zm_library", Context.MODE_PRIVATE).getString(key, null) ?: return emptyList()
        val type = object : TypeToken<List<Track>>() {}.type
        return runCatching { gson.fromJson<List<Track>>(json, type) }.getOrDefault(emptyList())
    }

    private fun saveList(context: Context, key: String, list: List<Track>) {
        context.getSharedPreferences("zm_library", Context.MODE_PRIVATE)
            .edit().putString(key, gson.toJson(list)).apply()
    }
}
