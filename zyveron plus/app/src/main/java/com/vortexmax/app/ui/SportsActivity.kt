package com.vortexmax.app.ui

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.vortexmax.app.data.PanelApi
import com.vortexmax.app.data.SessionStore
import com.vortexmax.app.databinding.ActivityListBinding
import kotlinx.coroutines.launch

class SportsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityListBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityListBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.listHeader.text = "Agenda de Jogos (Hoje e Amanhã)"
        binding.recyclerList.layoutManager = GridLayoutManager(this, 3)

        val cfg = SessionStore.cachedConfig
        lifecycleScope.launch {
            val matches = PanelApi.fetchSports(cfg.sports_api_url)
            if (matches.isEmpty()) {
                Toast.makeText(this@SportsActivity, "Nenhum jogo encontrado no momento.", Toast.LENGTH_SHORT).show()
            }
            binding.recyclerList.adapter = HomeActivity.SportAdapter(matches)
        }
    }
}
