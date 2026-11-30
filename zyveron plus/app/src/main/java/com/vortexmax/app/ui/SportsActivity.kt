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

        val todayOnly = intent.getBooleanExtra("today_only", false)
        binding.listHeader.text = if (todayOnly) "Jogos de Hoje (Ao Vivo e Programação)" else "Agenda de Jogos (Hoje e Amanhã)"
        binding.btnListBack.setOnClickListener { finish() }
        binding.btnListHome.setOnClickListener {
            startActivity(android.content.Intent(this, HomeActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP))
            finish()
        }
        binding.recyclerList.layoutManager = GridLayoutManager(this, 3)

        val cfg = SessionStore.cachedConfig
        lifecycleScope.launch {
            val raw = PanelApi.fetchSports(cfg.sports_api_url)
            val matches = if (todayOnly) {
                val filtered = raw.filter { m ->
                    val h = (m.horario ?: m.hora ?: m.time ?: "").lowercase()
                    h.contains("ao vivo") || h.contains("hoje") || h.contains("encerrado")
                }
                if (filtered.isNotEmpty()) filtered else raw
            } else raw

            if (matches.isEmpty()) {
                Toast.makeText(this@SportsActivity, "Nenhum jogo encontrado no momento.", Toast.LENGTH_SHORT).show()
            }
            binding.recyclerList.adapter = HomeActivity.SportAdapter(matches)
        }
    }
}
