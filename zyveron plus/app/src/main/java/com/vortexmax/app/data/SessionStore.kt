package com.vortexmax.app.data

import android.content.Context
import android.util.Base64
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.util.UUID

data class ConnectionTokenPayload(
    val url: String = "",
    val key: String = ""
)

data class ConnectionJson(
    val token: String = ""
)

data class PanelConfig(
    val app_name: String = "Zyveron Plus",
    val logo: String = "",
    val background: String = "",
    val intro_enabled: String = "1",
    val live_enabled: String = "1",
    val home_notice: String = "",
    val sports_api_url: String = "",
    val sports_tomorrow_api_url: String = "",
    val support_name: String = "Suporte",
    val support_phone: String = "",
    val support_whatsapp: String = "",
    val support_telegram: String = "",
    val support_text: String = "",
    val login_enter_text: String = "Recarregar / Entrar",
    val login_trial_text: String = "Login Manual",
    val login_help_text: String = "Sair",
    val loading_title: String = "ZYVERON PLUS",
    val loading_subtitle: String = "Preparando seu catálogo..."
)

data class PanelServer(
    val id: Int = 0,
    val name: String = "",
    val url: String = "",
    val priority: Int = 10,
    val avatar: String = ""
)

data class SportMatch(
    val campeonato: String? = null,
    val league: String? = null,
    val competicao: String? = null,
    val time_casa: String? = null,
    val casa: String? = null,
    val home: String? = null,
    val time_fora: String? = null,
    val fora: String? = null,
    val away: String? = null,
    val escudo_casa: String? = null,
    val logo_casa: String? = null,
    val home_logo: String? = null,
    val escudo_fora: String? = null,
    val logo_fora: String? = null,
    val away_logo: String? = null,
    val horario: String? = null,
    val hora: String? = null,
    val time: String? = null,
    val canais: String? = null,
    val channel: String? = null
)

object SessionStore {
    private const val PREF = "zyveron_plus_prefs"
    private val gson = Gson()

    fun loadConnection(context: Context): Pair<String, String> {
        val raw = context.assets.open("connection.json").bufferedReader().use { it.readText() }
        val conn = gson.fromJson(raw, ConnectionJson::class.java)
        val token = conn.token.trim()
        require(token.startsWith("sp1.")) { "Token inválido" }
        val b64 = token.removePrefix("sp1.").replace('-', '+').replace('_', '/')
        val pad = when (b64.length % 4) {
            2 -> "=="
            3 -> "="
            else -> ""
        }
        val decoded = String(Base64.decode(b64 + pad, Base64.DEFAULT), Charsets.UTF_8)
        val payload = gson.fromJson(decoded, ConnectionTokenPayload::class.java)
        return payload.url.trimEnd('/') to token
    }

    fun getDeviceId(context: Context): String = DeviceIdentityHelper.getVirtualMac(context)

    fun getFriendlyId(context: Context): String = DeviceIdentityHelper.getDeviceKey(context)

    fun saveSession(
        context: Context,
        serverUrl: String,
        username: String,
        password: String,
        bearer: String = "",
        serverName: String = "Zyveron Plus",
        expirationDate: String = "",
        fallbackDns: List<String> = emptyList()
    ) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString("server_url", FirebaseDeviceService.normalizeUrl(serverUrl))
            .putString("username", username)
            .putString("password", password)
            .putString("bearer", bearer)
            .putString("server_name", serverName)
            .putString("expiration_date", expirationDate)
            .putString("fallback_dns_json", gson.toJson(fallbackDns))
            .apply()
    }

    fun clearSession(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .remove("server_url")
            .remove("username")
            .remove("password")
            .remove("bearer")
            .remove("server_name")
            .remove("expiration_date")
            .remove("fallback_dns_json")
            .apply()
    }

    fun serverUrl(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("server_url", "") ?: ""

    fun username(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("username", "") ?: ""

    fun password(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("password", "") ?: ""

    fun bearer(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("bearer", "") ?: ""

    fun serverName(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("server_name", "Zyveron Plus") ?: "Zyveron Plus"

    fun expirationDate(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("expiration_date", "") ?: ""

    fun fallbackDns(context: Context): List<String> {
        val raw = context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("fallback_dns_json", null) ?: return emptyList()
        return runCatching {
            val type = object : com.google.gson.reflect.TypeToken<List<String>>() {}.type
            gson.fromJson<List<String>>(raw, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun selectedPlaylistIndex(context: Context): Int =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getInt("selected_playlist_idx", 0)

    fun saveSelectedPlaylistIndex(context: Context, index: Int) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putInt("selected_playlist_idx", index)
            .apply()
    }

    var cachedConfig: PanelConfig = PanelConfig()
    var cachedServers: List<PanelServer> = emptyList()
}
