package com.vortexmax.app.ui

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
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
    private var navigated = false
    private var bootstrapDone = false
    private var nextTarget: Class<*> = LoginActivity::class.java
    private var pulseAnimator: ObjectAnimator? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySplashBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.splashTitle.text = "ZYVERON PLUS"
        binding.splashSubtitle.text = "Verificando vinculação do aparelho..."
        binding.splashOverlay.setOnClickListener {
            if (bootstrapDone) goNext()
        }

        startZyveronVignetteAnimation()

        lifecycleScope.launch {
            val startTime = System.currentTimeMillis()
            try {
                val hasCachedSession = SessionStore.serverUrl(this@SplashActivity).isNotBlank() &&
                    SessionStore.username(this@SplashActivity).isNotBlank() &&
                    SessionStore.password(this@SplashActivity).isNotBlank()

                if (hasCachedSession) {
                    XtreamApi.activeFallbackDns = SessionStore.fallbackDns(this@SplashActivity)
                    XtreamApi.resolvedServerOverride = null
                    binding.splashSubtitle.text = "Conectado: ${SessionStore.serverName(this@SplashActivity)}"
                    nextTarget = HomeActivity::class.java
                } else {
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
            } catch (_: Throwable) {
                nextTarget = LoginActivity::class.java
            }

            runCatching { PanelApi.bootstrapPanel(this@SplashActivity) }

            bootstrapDone = true
            binding.skipHint.visibility = View.VISIBLE

            val elapsed = System.currentTimeMillis() - startTime
            val remaining = (2300L - elapsed).coerceAtLeast(350L)
            delay(remaining)
            goNext()
        }
    }

    private fun startZyveronVignetteAnimation() {
        // Glow de fundo
        binding.splashGlow.scaleX = 0.5f
        binding.splashGlow.scaleY = 0.5f
        binding.splashGlow.alpha = 0f
        binding.splashGlow.animate()
            .alpha(0.14f)
            .scaleX(1.35f)
            .scaleY(1.35f)
            .setDuration(1100)
            .setInterpolator(DecelerateInterpolator())
            .start()

        // Logo Zyveron Plus
        binding.splashLogo.alpha = 0f
        binding.splashLogo.scaleX = 0.68f
        binding.splashLogo.scaleY = 0.68f
        binding.splashLogo.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(800)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (isFinishing || isDestroyed) return@withEndAction
                val pulse = ObjectAnimator.ofPropertyValuesHolder(
                    binding.splashLogo,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.05f, 1f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.05f, 1f)
                )
                pulse.duration = 1500
                pulse.repeatCount = ObjectAnimator.INFINITE
                pulse.interpolator = AccelerateDecelerateInterpolator()
                pulseAnimator = pulse
                pulse.start()
            }
            .start()

        // Título ZYVERON PLUS
        binding.splashTitle.alpha = 0f
        binding.splashTitle.translationY = 26f
        binding.splashTitle.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(220)
            .setDuration(680)
            .setInterpolator(DecelerateInterpolator())
            .start()

        // Tagline + Barra + Subtítulo
        binding.splashTagline.alpha = 0f
        binding.splashTagline.translationY = 18f
        binding.splashTagline.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(420)
            .setDuration(600)
            .setInterpolator(DecelerateInterpolator())
            .start()

        binding.splashProgress.alpha = 0f
        binding.splashSubtitle.alpha = 0f
        binding.splashProgress.animate().alpha(1f).setStartDelay(560).setDuration(450).start()
        binding.splashSubtitle.animate().alpha(1f).setStartDelay(560).setDuration(450).start()
    }

    private fun goNext() {
        if (navigated) return
        navigated = true
        startActivity(Intent(this, nextTarget))
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out)
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (bootstrapDone &&
            (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
        ) {
            goNext()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        super.onDestroy()
    }
}
