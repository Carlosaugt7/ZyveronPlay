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
import com.vortexmax.app.data.DeviceIdentityHelper
import com.vortexmax.app.data.FirebaseDeviceService
import com.vortexmax.app.data.PlusAuthState
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityAccountsBinding
import kotlinx.coroutines.launch

class AccountsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAccountsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAccountsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        TvUiHelpers.applyActionButtonFocus(binding.btnSyncAccounts, "#0284C7", "#0EA5E9", "#38BDF8")
        TvUiHelpers.applyActionButtonFocus(binding.btnBackAccounts, "#1E293B", "#0EA5E9", "#475569")

        binding.btnBackAccounts.setOnClickListener {
            startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }

        binding.btnSyncAccounts.setOnClickListener { syncAllContent() }
        applyResponsiveLayout()

        renderAccountInfo()
        lifecycleScope.launch {
            FirebaseDeviceService.checkDeviceOnce(this@AccountsActivity)
            renderAccountInfo()
        }
        binding.btnBackAccounts.requestFocus()
    }

    private fun applyResponsiveLayout() {
        val narrow = resources.configuration.screenWidthDp < 600
        val d = resources.displayMetrics.density
        val row = binding.accInfoRow
        row.orientation = if (narrow) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        for (i in 0 until row.childCount) {
            row.getChildAt(i).layoutParams = LinearLayout.LayoutParams(
                if (narrow) ViewGroup.LayoutParams.MATCH_PARENT else 0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                if (narrow) 0f else 1f
            ).apply {
                if (narrow && i < row.childCount - 1) bottomMargin = (10 * d).toInt()
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
    }

    private fun syncAllContent() {
        binding.btnSyncAccounts.isEnabled = false
        Toast.makeText(this, "🔄 Sincronizando contas e catálogo...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            FirebaseDeviceService.checkDeviceOnce(this@AccountsActivity)
            XtreamApi.clearCache()
            val server = SessionStore.serverUrl(this@AccountsActivity)
            val user = SessionStore.username(this@AccountsActivity)
            val pass = SessionStore.password(this@AccountsActivity)
            XtreamApi.loadLive(server, user, pass)
            XtreamApi.loadVod(server, user, pass)
            XtreamApi.loadSeries(server, user, pass)
            renderAccountInfo()
            binding.btnSyncAccounts.isEnabled = true
            Toast.makeText(
                this@AccountsActivity,
                "✅ Sincronizado: ${XtreamApi.liveChannels.size} canais, ${XtreamApi.vodItems.size} filmes, ${XtreamApi.seriesItems.size} séries!",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun renderAccountInfo() {
        val mac = DeviceIdentityHelper.getVirtualMac(this)
        val key = DeviceIdentityHelper.getDeviceKey(this)
        val state = FirebaseDeviceService.authState.value as? PlusAuthState.Active

        binding.accMacText.text = mac
        binding.accKeyText.text = key

        val rawExp = state?.expirationDate ?: SessionStore.expirationDate(this)
        binding.accExpText.text = if (rawExp.isNotBlank()) rawExp.take(10) else "Ativa"

        val playlists = state?.playlists ?: emptyList()
        val activeIdx = state?.activePlaylistIndex ?: 0

        if (playlists.isNotEmpty()) {
            val p1 = playlists[0]
            binding.pl1Title.text = "Lista 1 • ${p1.serverName}"
            binding.pl1Subtitle.text = "Usuário: ${p1.username}  |  Validade: ${p1.expirationDate.take(10).ifBlank { "Ativa" }}"
            if (activeIdx == 0) {
                binding.pl1StatusBadge.text = "ATIVA"
                binding.pl1StatusBadge.setBackgroundColor(0xFF22C55E.toInt())
                binding.pl1StatusBadge.setTextColor(0xFF050508.toInt())
            } else {
                binding.pl1StatusBadge.text = "SELECIONAR"
                binding.pl1StatusBadge.setBackgroundColor(0xFF0284C7.toInt())
                binding.pl1StatusBadge.setTextColor(0xFFFFFFFF.toInt())
            }

            binding.cardPlaylist1.setOnClickListener {
                if (activeIdx != 0) {
                    XtreamApi.clearCache()
                    FirebaseDeviceService.switchPlaylist(this, 0)
                    Toast.makeText(this, "Lista 1 selecionada!", Toast.LENGTH_SHORT).show()
                    startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                    finish()
                }
            }

            if (playlists.size > 1) {
                val p2 = playlists[1]
                binding.cardPlaylist2.visibility = View.VISIBLE
                binding.pl2Title.text = "Lista 2 • ${p2.serverName}"
                binding.pl2Subtitle.text = "Usuário: ${p2.username}  |  Validade: ${p2.expirationDate.take(10).ifBlank { "Ativa" }}"
                if (activeIdx == 1) {
                    binding.pl2StatusBadge.text = "ATIVA"
                    binding.pl2StatusBadge.setBackgroundColor(0xFF22C55E.toInt())
                    binding.pl2StatusBadge.setTextColor(0xFF050508.toInt())
                } else {
                    binding.pl2StatusBadge.text = "SELECIONAR"
                    binding.pl2StatusBadge.setBackgroundColor(0xFF0284C7.toInt())
                    binding.pl2StatusBadge.setTextColor(0xFFFFFFFF.toInt())
                }

                binding.cardPlaylist2.setOnClickListener {
                    if (activeIdx != 1) {
                        XtreamApi.clearCache()
                        FirebaseDeviceService.switchPlaylist(this, 1)
                        Toast.makeText(this, "Lista 2 selecionada!", Toast.LENGTH_SHORT).show()
                        startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                        finish()
                    }
                }
            } else {
                binding.cardPlaylist2.visibility = View.GONE
            }
        } else {
            binding.pl1Title.text = "Lista 1 • ${SessionStore.serverName(this)}"
            binding.pl1Subtitle.text = "Usuário: ${SessionStore.username(this)}"
            binding.cardPlaylist2.visibility = View.GONE
        }
    }
}
