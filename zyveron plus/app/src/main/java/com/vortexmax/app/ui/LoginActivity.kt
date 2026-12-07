package com.vortexmax.app.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.vortexmax.app.BuildConfig
import com.vortexmax.app.data.DeviceIdentityHelper
import com.vortexmax.app.data.FirebaseDeviceService
import com.vortexmax.app.data.PlusAuthState
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityLoginBinding
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLoginBinding
    private var navigatedToHome = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val mac = DeviceIdentityHelper.getVirtualMac(this)
        val deviceKey = DeviceIdentityHelper.getDeviceKey(this)

        binding.loginVersionText.text = "v${BuildConfig.VERSION_NAME}"
        binding.loginMacValue.text = mac
        binding.loginKeyValue.text = deviceKey
        applyResponsiveLayout()

        // Escuta em tempo real pelo Firebase: apenas ativação por MAC + Device Key
        FirebaseDeviceService.startListening(this)
        lifecycleScope.launch {
            FirebaseDeviceService.authState.collectLatest { state ->
                when (state) {
                    is PlusAuthState.Active -> {
                        if (!navigatedToHome) {
                            navigatedToHome = true
                            XtreamApi.clearCache()
                            XtreamApi.activeFallbackDns = state.fallbackDns
                            startActivity(Intent(this@LoginActivity, HomeActivity::class.java))
                            finish()
                        }
                    }
                    is PlusAuthState.Blocked -> {
                        binding.loginCardTitle.text = "Aparelho Bloqueado"
                        binding.loginStatusIndicator.text = "⛔ ${state.reason}"
                        binding.loginError.text = "Entre em contato com seu revendedor para verificar o status."
                        binding.loginError.visibility = View.VISIBLE
                    }
                    is PlusAuthState.Expired -> {
                        binding.loginCardTitle.text = "Mensalidade Vencida"
                        binding.loginStatusIndicator.text = "⏳ Plano vencido em ${state.expirationDate.take(10)}"
                        binding.loginError.text = "Renove sua assinatura no painel para liberar o reprodutor."
                        binding.loginError.visibility = View.VISIBLE
                    }
                    is PlusAuthState.Unregistered -> {
                        binding.loginCardTitle.text = "Aparelho Não Vinculado"
                        binding.loginStatusIndicator.text = "● Aguardando liberação no painel (atualiza sozinho assim que for liberado)..."
                        binding.loginError.visibility = View.GONE
                    }
                    PlusAuthState.Loading -> {
                        binding.loginStatusIndicator.text = "Consultando servidor..."
                    }
                }
            }
        }

        // Rede de segurança: se o ouvinte em tempo real falhar (rede/cota), reconsulta a cada 60s por até 30 min.
        lifecycleScope.launch {
            var rounds = 0
            while (isActive && !navigatedToHome && rounds < 30) {
                delay(60_000L)
                rounds++
                if (navigatedToHome || FirebaseDeviceService.authState.value is PlusAuthState.Active) break
                FirebaseDeviceService.startListening(this@LoginActivity)
                FirebaseDeviceService.checkDeviceOnce(this@LoginActivity)
            }
        }

        binding.btnEnter.setOnClickListener {
            binding.btnEnter.isEnabled = false
            binding.loginStatusIndicator.text = "Verificando vinculação no servidor..."
            FirebaseDeviceService.startListening(this)
            lifecycleScope.launch {
                val res = FirebaseDeviceService.checkDeviceOnce(this@LoginActivity)
                binding.btnEnter.isEnabled = true
                if (res !is PlusAuthState.Active) {
                    Toast.makeText(
                        this@LoginActivity,
                        "Dispositivo ainda aguardando vinculação no painel.",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        binding.btnExit.setOnClickListener {
            finishAffinity()
        }

        binding.btnEnter.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        // Retoma o ouvinte caso a TV/celular tenha ficado em segundo plano sem rede
        FirebaseDeviceService.startListening(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
    }

    private fun applyResponsiveLayout() {
        val sw = resources.configuration.screenWidthDp
        val d = resources.displayMetrics.density
        val narrow = sw < 600

        binding.loginCard.layoutParams = (binding.loginCard.layoutParams as LinearLayout.LayoutParams).apply {
            width = if (narrow) ViewGroup.LayoutParams.MATCH_PARENT else (540 * d).toInt()
        }
        val pad = ((if (narrow) 16 else 26) * d).toInt()
        binding.loginCard.setPadding(pad, pad, pad, pad)

        binding.loginCredsRow.orientation = if (narrow) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        binding.loginMacBox.layoutParams = LinearLayout.LayoutParams(
            if (narrow) ViewGroup.LayoutParams.MATCH_PARENT else 0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (narrow) 0f else 1.2f
        ).apply {
            if (narrow) bottomMargin = (8 * d).toInt() else marginEnd = (8 * d).toInt()
        }
        binding.loginKeyBox.layoutParams = LinearLayout.LayoutParams(
            if (narrow) ViewGroup.LayoutParams.MATCH_PARENT else 0,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            if (narrow) 0f else 0.9f
        ).apply {
            if (!narrow) marginStart = (8 * d).toInt()
        }
    }
}
