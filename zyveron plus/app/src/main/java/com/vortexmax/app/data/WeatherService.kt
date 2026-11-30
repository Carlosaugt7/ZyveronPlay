package com.vortexmax.app.data

import android.content.Context
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlin.math.roundToInt

data class WeatherInfo(
    val tempLabel: String,
    val cityLabel: String,
    val iconEmoji: String
)

object WeatherService {
    private const val PREF = "zyveron_plus_weather"
    private const val CACHE_TTL_MS = 30 * 60 * 1000L

    private val ufMap = mapOf(
        "acre" to "AC", "alagoas" to "AL", "amapa" to "AP", "amapá" to "AP",
        "amazonas" to "AM", "bahia" to "BA", "ceara" to "CE", "ceará" to "CE",
        "distrito federal" to "DF", "espirito santo" to "ES", "espírito santo" to "ES",
        "goias" to "GO", "goiás" to "GO", "maranhao" to "MA", "maranhão" to "MA",
        "mato grosso" to "MT", "mato grosso do sul" to "MS", "minas gerais" to "MG",
        "para" to "PA", "pará" to "PA", "paraiba" to "PB", "paraíba" to "PB",
        "parana" to "PR", "paraná" to "PR", "pernambuco" to "PE", "piaui" to "PI",
        "piauí" to "PI", "rio de janeiro" to "RJ", "rio grande do norte" to "RN",
        "rio grande do sul" to "RS", "rondonia" to "RO", "rondônia" to "RO",
        "roraima" to "RR", "santa catarina" to "SC", "sao paulo" to "SP",
        "são paulo" to "SP", "sergipe" to "SE", "tocantins" to "TO"
    )

    suspend fun fetchCurrentWeather(context: Context, forceRefresh: Boolean = false): WeatherInfo? = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val cachedAt = prefs.getLong("ts", 0L)
        if (!forceRefresh && System.currentTimeMillis() - cachedAt < CACHE_TTL_MS) {
            val t = prefs.getString("temp", null)
            val c = prefs.getString("city", null)
            val e = prefs.getString("emoji", "⛅") ?: "⛅"
            if (!t.isNullOrBlank() && !c.isNullOrBlank()) {
                return@withContext WeatherInfo(t, c, e)
            }
        }

        val geo = fetchGeoByIp() ?: return@withContext null
        val (lat, lon, cityLabel) = geo
        val weather = fetchOpenMeteo(lat, lon) ?: return@withContext null
        val info = WeatherInfo(weather.first, cityLabel, weather.second)

        prefs.edit()
            .putLong("ts", System.currentTimeMillis())
            .putString("temp", info.tempLabel)
            .putString("city", info.cityLabel)
            .putString("emoji", info.iconEmoji)
            .apply()

        info
    }

    private fun fetchGeoByIp(): Triple<Double, Double, String>? {
        runCatching {
            val req = Request.Builder().url("https://ipwho.is/").build()
            PanelApi.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching
                val obj = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                if (obj.get("success")?.asBoolean != true) return@runCatching
                val city = obj.get("city")?.asString.orEmpty().trim()
                val region = obj.get("region_code")?.asString
                    ?: formatRegion(obj.get("region")?.asString.orEmpty())
                val lat = obj.get("latitude")?.asDouble ?: return@runCatching
                val lon = obj.get("longitude")?.asDouble ?: return@runCatching
                if (city.isNotBlank()) {
                    val label = if (region.isNotBlank()) "$city - $region" else city
                    return Triple(lat, lon, label)
                }
            }
        }

        runCatching {
            val req = Request.Builder().url("http://ip-api.com/json/?fields=status,city,region,regionName,lat,lon").build()
            PanelApi.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching
                val obj = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                if (obj.get("status")?.asString != "success") return@runCatching
                val city = obj.get("city")?.asString.orEmpty().trim()
                val region = obj.get("region")?.asString
                    ?: formatRegion(obj.get("regionName")?.asString.orEmpty())
                val lat = obj.get("lat")?.asDouble ?: return@runCatching
                val lon = obj.get("lon")?.asDouble ?: return@runCatching
                if (city.isNotBlank()) {
                    val label = if (region.isNotBlank()) "$city - $region" else city
                    return Triple(lat, lon, label)
                }
            }
        }
        return null
    }

    private fun formatRegion(region: String): String {
        val clean = region.trim()
        if (clean.length <= 3) return clean.uppercase()
        return ufMap[clean.lowercase()] ?: clean.take(2).uppercase()
    }

    private fun fetchOpenMeteo(lat: Double, lon: Double): Pair<String, String>? {
        return runCatching {
            val url = "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code&timezone=auto"
            val req = Request.Builder().url(url).build()
            PanelApi.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                val curr = root.getAsJsonObject("current") ?: return null
                val temp = curr.get("temperature_2m")?.asDouble ?: return null
                val code = curr.get("weather_code")?.asInt ?: 2
                val emoji = when (code) {
                    0 -> "☀️"
                    1, 2 -> "⛅"
                    3, 45, 48 -> "☁️"
                    in 51..67, in 80..82 -> "🌧️"
                    in 95..99 -> "⛈️"
                    else -> "⛅"
                }
                "${temp.roundToInt()}°C" to emoji
            }
        }.getOrNull()
    }
}
