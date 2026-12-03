package com.vortexmax.app.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.vortexmax.app.data.FirebaseDeviceService
import com.vortexmax.app.data.PanelApi
import com.vortexmax.app.data.PlusAuthState
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivitySplashBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class SplashActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySplashBinding
    private var player: ExoPlayer? = null
    private var navigated = false
    private var introFinished = false
    private var bootstrapDone = false
    private var nextTarget: Class<*> = LoginActivity::class.java

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.splashTitle.text = "ZYVERON PLUS"
        binding.splashSubtitle.text = "Verificando vinculação do aparelho..."
        startLogoAnimation()

        lifecycleScope.launch {
            val hasCachedSession = SessionStore.serverUrl(this@SplashActivity).isNotBlank() &&
                SessionStore.username(this@SplashActivity).isNotBlank() &&
                SessionStore.password(this@SplashActivity).isNotBlank()

            if (hasCachedSession) {
                // Evita leitura extra (.get) no Splash quando já há sessão cacheada; HomeActivity valida em tempo real via listener único.
                XtreamApi.activeFallbackDns = SessionStore.fallbackDns(this@SplashActivity)
                XtreamApi.resolvedServerOverride = null
                binding.splashSubtitle.text = "Conectado: ${SessionStore.serverName(this@SplashActivity)}"
                nextTarget = HomeActivity::class.java
            } else {
                // Primeiro acesso: consulta única no Firestore para verificar vinculação por MAC
                val authState = FirebaseDeviceService.checkDeviceOnce(this@SplashActivity)
                if (authState is PlusAuthState.Active) {
                    XtreamApi.activeFallbackDns = authState.fallbackDns
                    XtreamApi.resolvedServerOverride = null
                    binding.splashSubtitle.text = "Conectado: ${authState.serverName}"
                    nextTarget = HomeActivity::class.java
                } else {
                    nextTarget = LoginActivity::class.java
                }
            }

            // Opcional: busca feed de esportes se configurado no painel antigo sem bloquear abertura
            runCatching { PanelApi.bootstrapPanel(this@SplashActivity) }

            bootstrapDone = true
            val playIntro = SessionStore.cachedConfig.intro_enabled == "1"
            if (playIntro && !introFinished) {
                playIntroVideo()
            } else {
                delay(700)
                goNext()
            }
        }
    }

    private fun startLogoAnimation() {
        binding.splashLogo.alpha = 0f
        binding.splashLogo.scaleX = 0.78f
        binding.splashLogo.scaleY = 0.78f

        binding.splashLogo.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(850)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                val pulse = ObjectAnimator.ofPropertyValuesHolder(
                    binding.splashLogo,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.05f, 1f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.05f, 1f)
                )
                pulse.duration = 1400
                pulse.repeatCount = ObjectAnimator.INFINITE
                pulse.start()
            }
            .start()
    }

    private fun playIntroVideo() {
        runCatching {
            val exo = ExoPlayer.Builder(this).build()
            player = exo
            binding.introPlayerView.player = exo
            binding.introPlayerView.visibility = View.VISIBLE
            binding.splashOverlay.visibility = View.GONE
            binding.skipHint.visibility = View.VISIBLE

            binding.introPlayerView.setOnClickListener { finishIntro() }
            exo.setMediaItem(MediaItem.fromUri(Uri.parse("asset:///intro.mp4")))
            exo.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) finishIntro()
                }
            })
            exo.prepare()
            exo.play()
        }.onFailure {
            finishIntro()
        }
    }

    private fun finishIntro() {
        introFinished = true
        player?.release()
        player = null
        if (bootstrapDone) goNext()
    }

    private fun goNext() {
        if (navigated) return
        navigated = true
        startActivity(Intent(this, nextTarget))
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (binding.introPlayerView.visibility == View.VISIBLE &&
            (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_BACK)
        ) {
            finishIntro()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }
}
