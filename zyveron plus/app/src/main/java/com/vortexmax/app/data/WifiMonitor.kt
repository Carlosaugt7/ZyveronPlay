package com.vortexmax.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import com.vortexmax.app.R

object WifiMonitor {
    enum class Quality(val colorRes: Int, val label: String) {
        GOOD(R.color.wifi_good, "Sinal Ótimo"),
        MEDIUM(R.color.wifi_medium, "Sinal Médio"),
        WEAK(R.color.wifi_weak, "Sinal Fraco / Offline")
    }

    @Suppress("DEPRECATION")
    fun checkQuality(context: Context): Quality {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return Quality.WEAK
        val caps = cm.getNetworkCapabilities(net) ?: return Quality.WEAK

        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
            return Quality.GOOD
        }
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
            return if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) Quality.MEDIUM else Quality.WEAK
        }

        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val rssi = wm.connectionInfo?.rssi ?: -100
        return when {
            rssi >= -62 -> Quality.GOOD
            rssi >= -76 -> Quality.MEDIUM
            else -> Quality.WEAK
        }
    }
}
