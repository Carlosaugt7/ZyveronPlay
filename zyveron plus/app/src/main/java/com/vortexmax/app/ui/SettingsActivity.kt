package com.vortexmax.app.ui

import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.vortexmax.app.BuildConfig
import com.vortexmax.app.data.PlusUpdateInfo
import com.vortexmax.app.data.PlusUpdateManager
import com.vortexmax.app.data.PlusUpdateResult
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivitySettingsBinding
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.setVersionTitle.text = "Zyveron Plus v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})"

        TvUiHelpers.applyActionButtonFocus(binding.btnBackSettings, "#1E293B", "#0EA5E9", "#475569")
        TvUiHelpers.applyActionButtonFocus(binding.btnCheckOta, "#D4AF37", "#FBBF24", "#FDE68A")
        TvUiHelpers.applyActionButtonFocus(binding.btnClearCache, "#1E293B", "#0EA5E9", "#475569")
        TvUiHelpers.applyActionButtonFocus(binding.btnTermsInfo, "#1E293B", "#0EA5E9", "#475569")

        binding.btnBackSettings.setOnClickListener { finish() }

        binding.btnCheckOta.setOnClickListener { checkForUpdates() }

        binding.btnClearCache.setOnClickListener {
            XtreamApi.clearCache()
            Toast.makeText(this, "Cache limpo! O catálogo será recarregado.", Toast.LENGTH_SHORT).show()
        }

        binding.btnTermsInfo.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Termos de Uso e Responsabilidade")
                .setMessage(
                    "O Zyveron Plus é estritamente um software reprodutor multimídia (Media Player) e NÃO fornece, hospeda ou comercializa conteúdos próprios.\n\n" +
                    "O usuário é o único responsável pela legalidade e fornecimento das listas vinculadas ao seu dispositivo."
                )
                .setPositiveButton("Entendido", null)
                .show()
        }

        binding.btnCheckOta.requestFocus()
    }

    private fun checkForUpdates() {
        binding.btnCheckOta.isEnabled = false
        binding.setUpdateStatus.text = "Consultando servidor de atualizações..."
        lifecycleScope.launch {
            when (val res = PlusUpdateManager.checkForUpdates()) {
                is PlusUpdateResult.UpToDate -> {
                    binding.btnCheckOta.isEnabled = true
                    binding.setUpdateStatus.text = "✅ Seu Zyveron Plus já está na versão mais recente (v${res.currentVersion})."
                }
                is PlusUpdateResult.UpdateAvailable -> {
                    binding.btnCheckOta.isEnabled = true
                    showUpdateDialog(res.info)
                }
                is PlusUpdateResult.Error -> {
                    binding.btnCheckOta.isEnabled = true
                    binding.setUpdateStatus.text = "⚠️ ${res.message}"
                }
            }
        }
    }

    private fun showUpdateDialog(info: PlusUpdateInfo) {
        AlertDialog.Builder(this)
            .setTitle("Nova Atualização Disponível: v${info.versionName}")
            .setMessage("${info.releaseNotes}\n\nDeseja baixar e instalar agora?")
            .setPositiveButton("Baixar e Instalar") { _, _ ->
                if (!PlusUpdateManager.hasInstallPermission(this)) {
                    Toast.makeText(
                        this,
                        "Permita 'Instalar apps desconhecidos' para o Zyveron Plus e tente novamente.",
                        Toast.LENGTH_LONG
                    ).show()
                    PlusUpdateManager.openInstallPermissionSettings(this)
                } else {
                    startDownloadAndInstall(info)
                }
            }
            .setNegativeButton("Depois", null)
            .show()
    }

    private fun startDownloadAndInstall(info: PlusUpdateInfo) {
        binding.btnCheckOta.isEnabled = false
        binding.setUpdateProgress.visibility = View.VISIBLE
        binding.setUpdateProgress.progress = 0
        binding.setUpdateStatus.text = "Baixando atualização v${info.versionName}..."

        lifecycleScope.launch {
            val res = PlusUpdateManager.downloadApk(this@SettingsActivity, info.apkUrl) { pct ->
                runOnUiThread {
                    binding.setUpdateProgress.progress = pct
                    binding.setUpdateStatus.text = "Baixando v${info.versionName}... $pct%"
                }
            }
            binding.btnCheckOta.isEnabled = true
            res.onSuccess { file ->
                binding.setUpdateStatus.text = "Download concluído! Abrindo instalador..."
                PlusUpdateManager.installApk(this@SettingsActivity, file)
            }.onFailure { err ->
                binding.setUpdateProgress.visibility = View.GONE
                binding.setUpdateStatus.text = "⚠️ Erro no download: ${err.message}"
            }
        }
    }
}
