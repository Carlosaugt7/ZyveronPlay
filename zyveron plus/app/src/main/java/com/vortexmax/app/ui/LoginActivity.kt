package com.vortexmax.app.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.vortexmax.app.BuildConfig
import com.vortexmax.app.data.DeviceIdentityHelper
import com.vortexmax.app.data.FirebaseDeviceService
import com.vortexmax.app.data.PlusAuthState
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityLoginBinding
import kotlinx.coroutines.flow.collectLatest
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

        // Escuta em tempo real pelo Firebase: ao ativar o MAC no Painel, entra automaticamente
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
                        binding.loginStatusIndicator.text = "● Aguardando vinculação no painel web (Sincronização em tempo real)..."
                        binding.loginError.visibility = View.GONE
                    }
                    PlusAuthState.Loading -> {
                        binding.loginStatusIndicator.text = "Consultando servidor..."
                    }
                }
            }
        }

        binding.btnEnter.setOnClickListener {
            binding.btnEnter.isEnabled = false
            binding.loginStatusIndicator.text = "Verificando vinculação no servidor..."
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

        binding.btnManualLogin.setOnClickListener {
            showManualLoginDialog()
        }

        binding.btnExit.setOnClickListener {
            finishAffinity()
        }

        binding.btnEnter.requestFocus()
    }

    private fun showManualLoginDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val inputDns = EditText(this).apply {
            hint = "DNS / URL (ex: http://servidor.com:80)"
            setText(SessionStore.serverUrl(this@LoginActivity))
        }
        val inputUser = EditText(this).apply {
            hint = "Usuário"
            setText(SessionStore.username(this@LoginActivity))
        }
        val inputPass = EditText(this).apply {
            hint = "Senha"
            setText(SessionStore.password(this@LoginActivity))
        }
        container.addView(inputDns)
        container.addView(inputUser)
        container.addView(inputPass)

        AlertDialog.Builder(this)
            .setTitle("Login Manual (Xtream)")
            .setView(container)
            .setPositiveButton("Conectar") { _, _ ->
                val dns = inputDns.text.toString().trim()
                val user = inputUser.text.toString().trim()
                val pass = inputPass.text.toString()
                if (dns.isBlank() || user.isBlank() || pass.isBlank()) {
                    Toast.makeText(this, "Preencha DNS, usuário e senha.", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                performManualLogin(dns, user, pass)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun performManualLogin(server: String, user: String, pass: String) {
        binding.btnEnter.isEnabled = false
        binding.loginError.visibility = View.GONE
        lifecycleScope.launch {
            val auth = XtreamApi.authenticate(server, user, pass)
            binding.btnEnter.isEnabled = true
            auth.onSuccess {
                SessionStore.saveSession(this@LoginActivity, server, user, pass, "", "Login Manual", "", emptyList())
                XtreamApi.clearCache()
                startActivity(Intent(this@LoginActivity, HomeActivity::class.java))
                finish()
            }.onFailure { err ->
                binding.loginError.text = err.message ?: "Falha na autenticação manual."
                binding.loginError.visibility = View.VISIBLE
            }
        }
    }
}
