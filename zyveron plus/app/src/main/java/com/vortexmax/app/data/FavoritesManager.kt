package com.vortexmax.app.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

data class YtFavVideo(
    val videoId: String = "",
    val title: String = "",
    val channel: String = "",
    val thumbUrl: String = "",
    val durationText: String = "",
    val watchUrl: String = ""
)

object FavoritesManager {
    private const val PREF = "zyveron_plus_favorites"
    private const val KEY_YT_VIDEOS = "fav_youtube_videos"
    private const val KEY_YT_WATCH_LATER = "later_youtube_videos"
    private val gson = Gson()

    const val TYPE_LIVE = "fav_live"
    const val TYPE_VOD = "fav_vod"
    const val TYPE_SERIES = "fav_series"

    fun getIds(context: Context, type: String): Set<Int> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getStringSet(type, emptySet()) ?: emptySet()
        return raw.mapNotNull { it.toIntOrNull() }.toSet()
    }

    fun isFavorite(context: Context, type: String, id: Int): Boolean {
        if (id <= 0) return false
        return getIds(context, type).contains(id)
    }

    fun toggle(context: Context, type: String, id: Int): Boolean {
        if (id <= 0) return false
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val current = (prefs.getStringSet(type, emptySet()) ?: emptySet()).toMutableSet()
        val idStr = id.toString()
        val nowFav = if (current.contains(idStr)) {
            current.remove(idStr)
            false
        } else {
            current.add(idStr)
            true
        }
        prefs.edit().putStringSet(type, current).apply()
        return nowFav
    }

    fun getYoutubeFavorites(context: Context): List<YtFavVideo> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_YT_VIDEOS, null) ?: return emptyList()
        return runCatching {
            val type = TypeToken.getParameterized(List::class.java, YtFavVideo::class.java).type
            gson.fromJson<List<YtFavVideo>>(raw, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun isYoutubeFavorite(context: Context, videoId: String): Boolean {
        if (videoId.isBlank()) return false
        return getYoutubeFavorites(context).any { it.videoId == videoId }
    }

    fun toggleYoutubeFavorite(context: Context, video: YtFavVideo): Boolean {
        if (video.videoId.isBlank()) return false
        val current = getYoutubeFavorites(context).toMutableList()
        val existingIdx = current.indexOfFirst { it.videoId == video.videoId }
        val nowFav = if (existingIdx >= 0) {
            current.removeAt(existingIdx)
            false
        } else {
            current.add(0, video)
            true
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_YT_VIDEOS, gson.toJson(current))
            .apply()
        return nowFav
    }

    fun getYoutubeWatchLater(context: Context): List<YtFavVideo> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY_YT_WATCH_LATER, null) ?: return emptyList()
        return runCatching {
            val type = TypeToken.getParameterized(List::class.java, YtFavVideo::class.java).type
            gson.fromJson<List<YtFavVideo>>(raw, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun isYoutubeWatchLater(context: Context, videoId: String): Boolean {
        if (videoId.isBlank()) return false
        return getYoutubeWatchLater(context).any { it.videoId == videoId }
    }

    fun toggleYoutubeWatchLater(context: Context, video: YtFavVideo): Boolean {
        if (video.videoId.isBlank()) return false
        val current = getYoutubeWatchLater(context).toMutableList()
        val existingIdx = current.indexOfFirst { it.videoId == video.videoId }
        val nowSaved = if (existingIdx >= 0) {
            current.removeAt(existingIdx)
            false
        } else {
            current.add(0, video)
            true
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_YT_WATCH_LATER, gson.toJson(current))
            .apply()
        return nowSaved
    }

    fun setYoutubeFavorites(context: Context, list: List<YtFavVideo>) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_YT_VIDEOS, gson.toJson(list))
            .apply()
    }

    fun setYoutubeWatchLater(context: Context, list: List<YtFavVideo>) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_YT_WATCH_LATER, gson.toJson(list))
            .apply()
    }
}
