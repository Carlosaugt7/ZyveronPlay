package com.vortexmax.app.data

import android.content.Context

object FavoritesManager {
    private const val PREF = "zyveron_plus_favorites"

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
}
