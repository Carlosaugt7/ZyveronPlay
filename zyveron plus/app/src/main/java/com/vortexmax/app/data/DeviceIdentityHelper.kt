package com.vortexmax.app.data

import android.content.Context
import android.media.MediaDrm
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import kotlin.random.Random

/**
 * Gerador determinístico de Virtual MAC e Device Key para o Zyveron Plus.
 * Compatível com o Painel Gestor Zyveron (mesmo padrão do Zyveron Play).
 */
object DeviceIdentityHelper {

    private const val PREFS_NAME = "zyveron_plus_identity"
    private const val KEY_VIRTUAL_MAC = "cached_virtual_mac"
    private const val KEY_DEVICE_KEY = "cached_device_key"

    private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)

    fun getVirtualMac(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedMac = prefs.getString(KEY_VIRTUAL_MAC, null)
        if (!cachedMac.isNullOrEmpty()) {
            return cachedMac
        }

        val hardwareId = getWidevineUniqueId() ?: getAndroidId(context)
        val sha256 = MessageDigest.getInstance("SHA-256").digest(("PLUS:$hardwareId").toByteArray())

        val macBuilder = StringBuilder("02") // Prefixo distinto para Zyveron Plus
        for (i in 1..5) {
            macBuilder.append(String.format(Locale.US, ":%02X", sha256[i]))
        }

        val generatedMac = macBuilder.toString()
        prefs.edit().putString(KEY_VIRTUAL_MAC, generatedMac).apply()
        return generatedMac
    }

    fun getDeviceKey(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cachedKey = prefs.getString(KEY_DEVICE_KEY, null)
        if (!cachedKey.isNullOrEmpty()) {
            return cachedKey
        }

        val generatedKey = String.format(Locale.US, "%06d", Random.nextInt(100000, 999999))
        prefs.edit().putString(KEY_DEVICE_KEY, generatedKey).apply()
        return generatedKey
    }

    private fun getWidevineUniqueId(): String? {
        return try {
            val mediaDrm = MediaDrm(WIDEVINE_UUID)
            val uniqueIdBytes = mediaDrm.getPropertyByteArray(MediaDrm.PROPERTY_DEVICE_UNIQUE_ID)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mediaDrm.close()
            } else {
                @Suppress("DEPRECATION")
                mediaDrm.release()
            }
            uniqueIdBytes.joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) {
            null
        }
    }

    private fun getAndroidId(context: Context): String {
        return Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ANDROID_ID
        ) ?: ("plus-" + Build.BOARD + "-" + Build.MODEL)
    }
}
