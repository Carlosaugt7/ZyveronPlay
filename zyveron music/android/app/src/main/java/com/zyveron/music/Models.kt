package com.zyveron.music

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val cover: String = "",
    val duration: Int = 0,
    val localPath: String = ""
)

data class GenreItem(
    val id: String,
    val title: String,
    val query: String,
    val colorHex: Long
)

data class YouTubeVideo(
    val id: String,
    val title: String,
    val channel: String,
    val duration: String = "",
    val thumbnail: String = ""
)

data class LyricLine(
    val timeSec: Double,
    val text: String
)

data class DeviceIdentity(
    val mac: String,
    val deviceKey: String
)

data class UserPlaylist(
    val id: String,
    val name: String,
    val tracks: MutableList<Track> = mutableListOf()
)

sealed class AuthResult {
    data class Active(val mac: String, val expirationDate: String) : AuthResult()
    data class BlockedOrPending(val message: String) : AuthResult()
}
