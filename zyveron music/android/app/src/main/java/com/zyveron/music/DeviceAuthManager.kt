package com.zyveron.music

import android.content.Context
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.random.Random

object DeviceAuthManager {
    private const val PREFS = "zyveron_music_auth"
    private const val KEY_MAC = "mac"
    private const val KEY_PIN = "device_key"
    private const val FIREBASE_PROJECT = "zyveronplay"
    private const val FIREBASE_KEY = "AIzaSyD_keI8HrRiu2zmXXi0JybhBFBu7xn8cbw"

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun getOrCreateIdentity(context: Context): DeviceIdentity {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var mac = prefs.getString(KEY_MAC, null)
        var pin = prefs.getString(KEY_PIN, null)
        if (mac.isNullOrBlank() || pin.isNullOrBlank()) {
            val bytes = ByteArray(6) { Random.nextInt(256).toByte() }
            bytes[0] = (bytes[0].toInt() and 0xFC or 0x02).toByte()
            mac = bytes.joinToString(":") { "%02X".format(it) }
            pin = Random.nextInt(100000, 999999).toString()
            prefs.edit().putString(KEY_MAC, mac).putString(KEY_PIN, pin).apply()
        }
        return DeviceIdentity(mac, pin)
    }

    fun saveIdentity(context: Context, mac: String, key: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_MAC, mac.trim().uppercase(Locale.ROOT).replace('-', ':'))
            .putString(KEY_PIN, key.trim())
            .apply()
    }

    suspend fun verifyActivation(identity: DeviceIdentity, force: Boolean = false): AuthResult =
        withContext(Dispatchers.IO) {
            val cleanMac = identity.mac.trim().uppercase(Locale.ROOT).replace('-', ':')
            val cleanKey = identity.deviceKey.trim()

            // 1) Tenta primeiro pelo backend PHP (com cache de 10 min para economizar cota do Firestore)
            try {
                val payload = JSONObject()
                    .put("mac", cleanMac)
                    .put("deviceKey", cleanKey)
                    .put("force", force)
                    .toString()
                val req = Request.Builder()
                    .url("${BuildConfig.API_BASE_URL}/api/auth.php")
                    .post(payload.toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        val json = JsonParser.parseString(body).asJsonObject
                        if (resp.isSuccessful && json.get("ok")?.asBoolean == true) {
                            val exp = json.getAsJsonObject("device")?.get("expirationDate")?.asString ?: ""
                            return@withContext AuthResult.Active(cleanMac, exp)
                        }
                        if (resp.code in 400..499) {
                            val err = json.get("error")?.asString ?: "Aparelho não ativado."
                            return@withContext AuthResult.BlockedOrPending(err)
                        }
                    }
                }
            } catch (_: Exception) {
                // Fallback direto para o Firestore REST caso o domínio ainda não esteja publicado
            }

            // 2) Fallback direto no Firestore REST (mesma coleção devices/{MAC} do Painel Gestor)
            try {
                val encodedMac = URLEncoder.encode(cleanMac, "UTF-8")
                val url = "https://firestore.googleapis.com/v1/projects/$FIREBASE_PROJECT/databases/(default)/documents/devices/$encodedMac?key=$FIREBASE_KEY"
                val req = Request.Builder().url(url).get().build()
                client.newCall(req).execute().use { resp ->
                    if (resp.code == 404) {
                        return@withContext AuthResult.BlockedOrPending(
                            "Aparelho não ativado no Painel Gestor. Envie o MAC e a Chave ao seu revendedor."
                        )
                    }
                    if (!resp.isSuccessful) {
                        return@withContext AuthResult.BlockedOrPending(
                            "Painel gestor indisponível (${resp.code}). Tente novamente."
                        )
                    }
                    val root = JsonParser.parseString(resp.body?.string().orEmpty()).asJsonObject
                    val fields = root.getAsJsonObject("fields")
                        ?: return@withContext AuthResult.BlockedOrPending("Cadastro incompleto no painel.")

                    fun strField(name: String): String =
                        fields.getAsJsonObject(name)?.get("stringValue")?.asString?.trim().orEmpty()

                    val storedKey = strField("deviceKey")
                    if (storedKey.isNotEmpty() && storedKey != cleanKey) {
                        return@withContext AuthResult.BlockedOrPending("Chave (Device Key) incorreta para este MAC.")
                    }
                    val status = strField("status").lowercase(Locale.ROOT)
                    if (status == "blocked") {
                        return@withContext AuthResult.BlockedOrPending("Este aparelho está bloqueado no Painel Gestor.")
                    }
                    val exp = strField("expirationDate")
                    if (status == "expired" || isExpired(exp)) {
                        return@withContext AuthResult.BlockedOrPending("Assinatura vencida. Renove com seu revendedor.")
                    }
                    return@withContext AuthResult.Active(cleanMac, exp)
                }
            } catch (e: Exception) {
                return@withContext AuthResult.BlockedOrPending(
                    "Sem conexão com o painel gestor: ${e.message ?: "verifique sua internet"}"
                )
            }
        }

    private fun isExpired(exp: String): Boolean {
        if (exp.isBlank()) return false
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd", "dd/MM/yyyy")
        for (p in patterns) {
            try {
                val sdf = SimpleDateFormat(p, Locale.US)
                val dt = sdf.parse(exp.take(19)) ?: continue
                return dt.time < System.currentTimeMillis()
            } catch (_: Exception) {}
        }
        return false
    }
}
