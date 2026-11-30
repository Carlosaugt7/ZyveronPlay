package com.vortexmax.app.ui

import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.vortexmax.app.data.DeviceIdentityHelper
import com.vortexmax.app.data.FirebaseDeviceService
import com.vortexmax.app.data.PlusAuthState
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.data.XtreamApi
import com.vortexmax.app.databinding.ActivityAccountsBinding

class AccountsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityAccountsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAccountsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBackAccounts.setOnClickListener { finish() }

        renderAccountInfo()
        binding.btnBackAccounts.requestFocus()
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
                binding.pl1StatusBadge.text = "ATIVAR"
                binding.pl1StatusBadge.setBackgroundColor(0xFF1E293B.toInt())
                binding.pl1StatusBadge.setTextColor(0xFFFFFFFF.toInt())
            }

            binding.cardPlaylist1.setOnClickListener {
                if (activeIdx != 0) {
                    XtreamApi.clearCache()
                    FirebaseDeviceService.switchPlaylist(this, 0)
                    Toast.makeText(this, "Lista 1 selecionada!", Toast.LENGTH_SHORT).show()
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
                    binding.pl2StatusBadge.text = "ATIVAR"
                    binding.pl2StatusBadge.setBackgroundColor(0xFF1E293B.toInt())
                    binding.pl2StatusBadge.setTextColor(0xFFFFFFFF.toInt())
                }

                binding.cardPlaylist2.setOnClickListener {
                    if (activeIdx != 1) {
                        XtreamApi.clearCache()
                        FirebaseDeviceService.switchPlaylist(this, 1)
                        Toast.makeText(this, "Lista 2 selecionada!", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }
            } else {
                binding.cardPlaylist2.visibility = View.GONE
            }
        } else {
            binding.pl1Title.text = "Lista 1 • ${SessionStore.serverName(this)}"
            binding.pl1Subtitle.text = "Usuário: ${SessionStore.username(this)}"
        }
    }
}
