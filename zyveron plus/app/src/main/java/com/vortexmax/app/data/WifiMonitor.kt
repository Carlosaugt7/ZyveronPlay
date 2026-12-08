package com.vortexmax.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import com.vortexmax.app.R

object WifiMonitor {
    enum class Quality(val colorRes: Int, val label: String) {
        GOOD(R.color.wifi_good, "Conectado"),
        MEDIUM(R.color.wifi_medium, "Sinal Médio"),
        WEAK(R.color.wifi_weak, "Sem Internet")
    }

    data class WifiStatus(
        val quality: Quality,
        val percent: Int,
        val statusText: String,
        val detailText: String
    )

    fun checkQuality(context: Context): Quality = checkStatus(context).quality

    @Suppress("DEPRECATION")
    fun checkStatus(context: Context): WifiStatus {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return WifiStatus(Quality.WEAK, 0, "Sem Rede", "0%")
            val net = cm.activeNetwork ?: return WifiStatus(Quality.WEAK, 0, "Sem Rede", "0%")
            val caps = cm.getNetworkCapabilities(net) ?: return WifiStatus(Quality.WEAK, 0, "Sem Rede", "0%")

            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (!hasInternet) return WifiStatus(Quality.WEAK, 0, "Sem Internet", "0%")

            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                return WifiStatus(Quality.GOOD, 100, "Conectado", "Cabo 100%")
            }

            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return WifiStatus(Quality.GOOD, 90, "Dados Móveis", "4G/5G")
            }

            // Android 10+ (API 29+): NetworkCapabilities.signalStrength não exige permissão de localização
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val sig = caps.signalStrength
                if (sig != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && sig > -110) {
                    return statusFromRssi(sig)
                }
            }

            // Fallback via WifiManager RSSI (quando disponível e válido)
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val rssi = runCatching { wm?.connectionInfo?.rssi ?: -127 }.getOrDefault(-127)
            if (rssi in -105..-1) {
                return statusFromRssi(rssi)
            }

            // Se o Android ocultou o RSSI por privacidade, verifica a velocidade de link / validação
            val downKbps = caps.linkDownstreamBandwidthKbps
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            when {
                validated && downKbps >= 15000 -> WifiStatus(Quality.GOOD, 95, "Conectado", "95%")
                validated -> WifiStatus(Quality.GOOD, 88, "Conectado", "88%")
                downKbps >= 5000 -> WifiStatus(Quality.MEDIUM, 65, "Conectado", "65%")
                else -> WifiStatus(Quality.MEDIUM, 50, "Instável", "50%")
            }
        } catch (_: Throwable) {
            WifiStatus(Quality.GOOD, 85, "Conectado", "Online")
        }
    }

    private fun statusFromRssi(rssi: Int): WifiStatus {
        val pct = ((rssi + 100) * 100 / 50).coerceIn(15, 100)
        val q = when {
            rssi >= -65 -> Quality.GOOD
            rssi >= -80 -> Quality.MEDIUM
            else -> Quality.WEAK
        }
        val title = when (q) {
            Quality.GOOD -> "Conectado"
            Quality.MEDIUM -> "Sinal Médio"
            Quality.WEAK -> "Sinal Fraco"
        }
        return WifiStatus(q, pct, title, "$pct%")
    }
}
