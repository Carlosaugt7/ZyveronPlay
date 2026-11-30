package com.vortexmax.app

import android.app.Application
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.vortexmax.app.data.NewPipeDownloaderImpl
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

class VortexApp : Application() {
    override fun onCreate() {
        super.onCreate()
        initFirebase()
        NewPipe.init(
            NewPipeDownloaderImpl(),
            Localization("pt", "BR"),
            ContentCountry("BR")
        )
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
