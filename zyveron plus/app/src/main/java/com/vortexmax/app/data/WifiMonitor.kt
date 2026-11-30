package com.vortexmax.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import com.vortexmax.app.R

object WifiMonitor {
    enum class Quality(val colorRes: Int, val label: String) {
        GOOD(R.color.wifi_good, "Sinal Ótimo"),
        MEDIUM(R.color.wifi_medium, "Sinal Médio"),
        WEAK(R.color.wifi_weak, "Sem Internet")
    }

    @Suppress("DEPRECATION")
    fun checkQuality(context: Context): Quality {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return Quality.WEAK
        val caps = cm.getNetworkCapabilities(net) ?: return Quality.WEAK

        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (!hasInternet) return Quality.WEAK

        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            return Quality.GOOD
        }

        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            return Quality.MEDIUM
        }

        // Android 10+ (API 29+): NetworkCapabilities.signalStrength não exige permissão de localização
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val sig = caps.signalStrength
            if (sig != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && sig > -110) {
                return when {
                    sig >= -65 -> Quality.GOOD
                    sig >= -80 -> Quality.MEDIUM
                    else -> Quality.WEAK
                }
            }
        }

        // Fallback via WifiManager RSSI (quando disponível e válido)
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val rssi = runCatching { wm.connectionInfo?.rssi ?: -127 }.getOrDefault(-127)
        if (rssi in -105..-1) {
            return when {
                rssi >= -65 -> Quality.GOOD
                rssi >= -80 -> Quality.MEDIUM
                else -> Quality.WEAK
            }
        }

        // Se o Android ocultou o RSSI por privacidade, verifica a velocidade de link / validação
        val downKbps = caps.linkDownstreamBandwidthKbps
        val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return when {
            validated && downKbps >= 15000 -> Quality.GOOD
            validated -> Quality.GOOD
            downKbps >= 5000 -> Quality.MEDIUM
            else -> Quality.MEDIUM
        }
    }
}
