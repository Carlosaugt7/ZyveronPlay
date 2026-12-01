package com.vortexmax.app.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class WatchProgressItem(
    val key: String = "",
    val isSeries: Boolean = false,
    val contentId: Int = 0, // vod stream_id ou series_id
    val title: String = "",
    val cover: String = "",
    val ext: String = "mp4",
    val episodeId: String = "",
    val episodeIndex: Int = 0,
    val season: Int = 1,
    val episodeNum: Int = 1,
    val episodeTitle: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val updatedAt: Long = 0L
)

object WatchProgressManager {
    private const val PREF = "zyveron_plus_watch_progress"
    private const val KEY_MAP = "progress_items_json"
    private const val MIN_CONTINUE_MS = 60_000L // Entra em Continuar Assistindo após 1 minuto assistido
    private val gson = Gson()

    private fun keyForMovie(vodId: Int) = "vod_$vodId"
    private fun keyForSeries(seriesId: Int) = "series_$seriesId"

    private fun loadAllMap(context: Context): MutableMap<String, WatchProgressItem> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY_MAP, null)
            ?: return mutableMapOf()
        return runCatching {
            val type = object : TypeToken<MutableMap<String, WatchProgressItem>>() {}.type
            gson.fromJson<MutableMap<String, WatchProgressItem>>(raw, type) ?: mutableMapOf()
        }.getOrDefault(mutableMapOf())
    }

    private fun saveAllMap(context: Context, map: Map<String, WatchProgressItem>) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MAP, gson.toJson(map))
            .apply()
    }

    fun saveMovieProgress(
        context: Context,
        vodId: Int,
        title: String,
        cover: String,
        ext: String,
        positionMs: Long,
        durationMs: Long
    ) {
        if (vodId <= 0) return
        val map = loadAllMap(context)
        val k = keyForMovie(vodId)
        if (durationMs > 0L && positionMs >= (durationMs * 0.92).toLong()) {
            map.remove(k)
            saveAllMap(context, map)
            return
        }
        if (positionMs < 5_000L) return
        map[k] = WatchProgressItem(
            key = k,
            isSeries = false,
            contentId = vodId,
            title = title,
            cover = cover,
            ext = ext,
            positionMs = positionMs,
            durationMs = durationMs,
            updatedAt = System.currentTimeMillis()
        )
        saveAllMap(context, map)
    }

    fun saveSeriesEpisodeProgress(
        context: Context,
        seriesId: Int,
        seriesTitle: String,
        cover: String,
        episodeId: String,
        episodeIndex: Int,
        season: Int,
        episodeNum: Int,
        episodeTitle: String,
        positionMs: Long,
        durationMs: Long,
        isLastEpisode: Boolean
    ) {
        if (seriesId <= 0) return
        val map = loadAllMap(context)
        val k = keyForSeries(seriesId)
        if (isLastEpisode && durationMs > 0L && positionMs >= (durationMs * 0.92).toLong()) {
            map.remove(k)
            saveAllMap(context, map)
            return
        }
        if (positionMs < 5_000L) return
        map[k] = WatchProgressItem(
            key = k,
            isSeries = true,
            contentId = seriesId,
            title = seriesTitle,
            cover = cover,
            episodeId = episodeId,
            episodeIndex = episodeIndex,
            season = season,
            episodeNum = episodeNum,
            episodeTitle = episodeTitle,
            positionMs = positionMs,
            durationMs = durationMs,
            updatedAt = System.currentTimeMillis()
        )
        saveAllMap(context, map)
    }

    fun getMovieProgress(context: Context, vodId: Int): WatchProgressItem? {
        if (vodId <= 0) return null
        return loadAllMap(context)[keyForMovie(vodId)]?.takeIf { it.positionMs >= 10_000L }
    }

    fun getSeriesProgress(context: Context, seriesId: Int): WatchProgressItem? {
        if (seriesId <= 0) return null
        return loadAllMap(context)[keyForSeries(seriesId)]?.takeIf { it.positionMs >= 10_000L }
    }

    fun removeMovieProgress(context: Context, vodId: Int) {
        val map = loadAllMap(context)
        if (map.remove(keyForMovie(vodId)) != null) saveAllMap(context, map)
    }

    fun removeSeriesProgress(context: Context, seriesId: Int) {
        val map = loadAllMap(context)
        if (map.remove(keyForSeries(seriesId)) != null) saveAllMap(context, map)
    }

    fun getContinueWatching(context: Context, isSeries: Boolean): List<WatchProgressItem> {
        return loadAllMap(context).values
            .filter { item ->
                item.isSeries == isSeries &&
                    item.positionMs >= MIN_CONTINUE_MS &&
                    (item.durationMs <= 0L || item.positionMs < (item.durationMs * 0.92).toLong())
            }
            .sortedByDescending { it.updatedAt }
    }

    fun formatShortDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60
        val sec = totalSec % 60
        return if (min > 0) "${min}m ${sec}s" else "${sec}s"
    }
}
