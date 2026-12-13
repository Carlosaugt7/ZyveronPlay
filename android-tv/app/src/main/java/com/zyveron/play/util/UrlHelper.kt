package com.zyveron.play.util

object UrlHelper {

    /**
     * Normaliza a URL do servidor Xtream / IPTV.
     * Garante que possua esquema http:// ou https:// e remove barras finais,
     * prevenindo exceções de 'unexpected url' do OkHttp / Media3.
     */
    fun normalizeUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        var trimmed = rawUrl.trim().replace("\"", "").replace("'", "").trimEnd('/')
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed = "http://$trimmed"
        }
        // Remove sufixos acidentais de endpoints Xtream caso colados no campo DNS
        val accidentalSuffixes = listOf("/player_api.php", "/get.php", "/xmltv.php")
        for (suffix in accidentalSuffixes) {
            val idx = trimmed.indexOf(suffix, ignoreCase = true)
            if (idx > 0) {
                trimmed = trimmed.substring(0, idx)
            }
        }
        // Normaliza usando java.net.URI para remover barras extras e portas padrão (:80/:443)
        return try {
            val uri = java.net.URI(trimmed)
            val scheme = (uri.scheme ?: "http").lowercase()
            val host = uri.host ?: return trimmed.trimEnd('/')
            val port = when {
                uri.port == 80 && scheme == "http" -> ""
                uri.port == 443 && scheme == "https" -> ""
                uri.port > 0 -> ":${uri.port}"
                else -> ""
            }
            "$scheme://$host$port"
        } catch (_: Exception) {
            trimmed.trimEnd('/')
        }
    }

    fun normalizeStreamUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        var trimmed = rawUrl.trim().replace("\"", "").replace("'", "")
        if (!trimmed.startsWith("http://", ignoreCase = true) &&
            !trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed = "http://$trimmed"
        }
        return trimmed
    }

    fun buildLiveStreamUrl(serverDns: String, username: String, password: String, streamId: Int, protocol: String = "ts"): String {
        val cleanDns = normalizeUrl(serverDns)
        val ext = if (protocol.equals("hls", ignoreCase = true)) "m3u8" else "ts"
        val cleanUser = username.trim()
        val cleanPass = password.trim()
        return if (cleanDns.isNotBlank()) "$cleanDns/live/$cleanUser/$cleanPass/$streamId.$ext" else ""
    }

    fun buildVodStreamUrl(serverDns: String, username: String, password: String, streamId: Int, containerExt: String = "mp4"): String {
        val cleanDns = normalizeUrl(serverDns)
        val ext = containerExt.ifBlank { "mp4" }
        val cleanUser = username.trim()
        val cleanPass = password.trim()
        return if (cleanDns.isNotBlank()) "$cleanDns/movie/$cleanUser/$cleanPass/$streamId.$ext" else ""
    }

    fun buildSeriesStreamUrl(serverDns: String, username: String, password: String, episodeId: String, containerExt: String = "mp4"): String {
        val cleanDns = normalizeUrl(serverDns)
        val ext = containerExt.ifBlank { "mp4" }
        val cleanUser = username.trim()
        val cleanPass = password.trim()
        return if (cleanDns.isNotBlank()) "$cleanDns/series/$cleanUser/$cleanPass/$episodeId.$ext" else ""
    }
}
