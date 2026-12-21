package com.vortexmax.app

import android.app.Application
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.vortexmax.app.data.NetworkSecurityHelper
import com.vortexmax.app.data.NewPipeDownloaderImpl
import com.vortexmax.app.ui.CrashActivity
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.io.PrintWriter
import java.io.StringWriter

class VortexApp : Application() {
    override fun onCreate() {
        super.onCreate()
        installCrashHandler()
        NetworkSecurityHelper.installGlobalHttpsCompat()
        try {
            initFirebase()
        } catch (t: Throwable) {
            Log.e("VortexApp", "Erro ao iniciar Firebase: ${t.message}", t)
        }
        try {
            NewPipe.init(
                NewPipeDownloaderImpl(),
                Localization("pt", "BR"),
                ContentCountry("BR")
            )
        } catch (t: Throwable) {
            Log.e("VortexApp", "Erro ao iniciar NewPipe: ${t.message}", t)
        }
    }

    private fun installCrashHandler() {
        val defaultHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val stackTrace = sw.toString()
                Log.e("ZyveronPlusCrash", "FATAL na thread ${thread.name}: ${throwable.message}", throwable)

                val intent = Intent(this, CrashActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    putExtra("CRASH_ERROR", throwable.localizedMessage ?: throwable.toString())
                    putExtra("CRASH_STACKTRACE", stackTrace)
                }
                startActivity(intent)
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {}
                android.os.Process.killProcess(android.os.Process.myPid())
                System.exit(10)
            } catch (_: Throwable) {
                defaultHandler?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun initFirebase() {
        if (FirebaseApp.getApps(this).isEmpty()) {
            val options = FirebaseOptions.Builder()
                .setProjectId("zyveronplay")
                .setApplicationId("1:37945698653:android:4cf82d2f42f8c9644520b4")
                .setApiKey("AIzaSyD_keI8HrRiu2zmXXi0JybhBFBu7xn8cbw")
                .setStorageBucket("zyveronplay.firebasestorage.app")
                .setGcmSenderId("37945698653")
                .build()
            FirebaseApp.initializeApp(this, options)
        }
    }
}
