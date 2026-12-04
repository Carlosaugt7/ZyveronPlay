package com.vortexmax.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.google.firebase.firestore.FirebaseFirestore
import com.vortexmax.app.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

data class PlusUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val releaseNotes: String,
    val isMandatory: Boolean = false
)

sealed class PlusUpdateResult {
    data class UpToDate(val currentVersion: String) : PlusUpdateResult()
    data class UpdateAvailable(val info: PlusUpdateInfo) : PlusUpdateResult()
    data class Error(val message: String) : PlusUpdateResult()
}

object PlusUpdateManager {

    private const val TAG = "PlusUpdateManager"
    private const val DEFAULT_APK_URL = "https://github.com/Carlosaugt7/ZyveronPlay/raw/main/zyveron-plus-tv.apk"
    private const val FALLBACK_JSON_URL = "https://raw.githubusercontent.com/Carlosaugt7/ZyveronPlay/main/zyveron-plus-update.json"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    suspend fun checkForUpdates(): PlusUpdateResult = withContext(Dispatchers.IO) {
        val currentCode = BuildConfig.VERSION_CODE
        val currentName = BuildConfig.VERSION_NAME
        var bestRemote: PlusUpdateInfo? = null

        // 1. Consulta primeiro o JSON direto no GitHub (0 leituras no Firestore)
        try {
            val req = Request.Builder().url(FALLBACK_JSON_URL).build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    if (body.isNotBlank()) {
                        val json = JSONObject(body)
                        val remoteCode = json.optInt("versionCode", 0)
                        val remoteName = json.optString("versionName", "")
                        val apkUrl = json.optString("apkUrl", DEFAULT_APK_URL)
                        val notes = json.optString("releaseNotes", "Melhorias de estabilidade.")
                        val mandatory = json.optBoolean("isMandatory", false)
                        if (remoteCode > 0 && apkUrl.isNotBlank()) {
                            bestRemote = PlusUpdateInfo(remoteCode, remoteName.ifBlank { "Nova Versão" }, apkUrl, notes, mandatory)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "GitHub OTA fallback para Firestore: ${e.message}")
        }

        // 2. Fallback para Firestore apenas se o manifesto GitHub não responder
        if (bestRemote == null) {
            try {
                val doc = FirebaseFirestore.getInstance()
                    .collection("system_config")
                    .document("app_update_plus")
                    .get()
                    .await()

                if (doc.exists()) {
                    val remoteCode = doc.getLong("versionCode")?.toInt() ?: 0
                    val remoteName = doc.getString("versionName")?.trim() ?: ""
                    val apkUrl = doc.getString("apkUrl")?.trim()?.ifBlank { DEFAULT_APK_URL } ?: DEFAULT_APK_URL
                    val notes = doc.getString("releaseNotes")?.trim() ?: "Melhorias e novidades do Zyveron Plus."
                    val mandatory = doc.getBoolean("isMandatory") ?: false

                    if (remoteCode > 0 && apkUrl.isNotBlank()) {
                        bestRemote = PlusUpdateInfo(remoteCode, remoteName.ifBlank { "Nova Versão" }, apkUrl, notes, mandatory)
                    }
                }
            } catch (e: Exception) {
                return@withContext PlusUpdateResult.Error("Falha ao verificar atualização: ${e.message}")
            }
        }

        val candidate = bestRemote
        if (candidate != null && candidate.versionCode > currentCode) {
            PlusUpdateResult.UpdateAvailable(candidate)
        } else {
            PlusUpdateResult.UpToDate(currentName)
        }
    }

    suspend fun downloadApk(context: Context, apkUrl: String, onProgress: (Int) -> Unit): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching {
                val outFile = File(context.cacheDir, "zyveron-plus-update.apk")
                if (outFile.exists()) outFile.delete()

                val req = Request.Builder().url(apkUrl).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code} ao baixar APK")
                    val body = resp.body ?: throw IllegalStateException("Resposta vazia")
                    val total = body.contentLength()
                    var downloaded = 0L
                    val buf = ByteArray(16 * 1024)

                    body.byteStream().use { input ->
                        FileOutputStream(outFile).use { output ->
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                output.write(buf, 0, read)
                                downloaded += read
                                if (total > 0) {
                                    onProgress(((downloaded * 100) / total).toInt().coerceIn(0, 100))
                                }
                            }
                        }
                    }
                }
                outFile
            }
        }

    fun hasInstallPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
    }

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }
    }

    fun installApk(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
