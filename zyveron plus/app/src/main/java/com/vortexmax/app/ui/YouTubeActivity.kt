package com.vortexmax.app.ui

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.vortexmax.app.databinding.ActivityYoutubeBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

class YouTubeActivity : AppCompatActivity() {
    private lateinit var binding: ActivityYoutubeBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityYoutubeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.recyclerYt.layoutManager = LinearLayoutManager(this)
        binding.btnYtSearch.setOnClickListener {
            val q = binding.ytSearchInput.text.toString().trim()
            if (q.isNotBlank()) search(q)
        }
        search("músicas brasileiras ao vivo")
    }

    private fun search(query: String) {
        Toast.makeText(this, "Pesquisando no YouTube...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val extractor = ServiceList.YouTube.getSearchExtractor(query)
                    extractor.fetchPage()
                    extractor.initialPage.items.filterIsInstance<StreamInfoItem>()
                }
            }
            result.onSuccess { results ->
                if (results.isEmpty()) {
                    Toast.makeText(this@YouTubeActivity, "Nenhum vídeo encontrado para \"$query\".", Toast.LENGTH_SHORT).show()
                }
                binding.recyclerYt.adapter = LiveTvActivity.SimpleRowAdapter(
                    results.map { "${it.name} — ${it.uploaderName}" }
                ) { idx ->
                    playVideo(results[idx])
                }
            }.onFailure { err ->
                Toast.makeText(
                    this@YouTubeActivity,
                    "Erro na busca YouTube: ${err.message ?: "tente novamente"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun playVideo(item: StreamInfoItem) {
        Toast.makeText(this, "Abrindo vídeo sem anúncios...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val extracted = withContext(Dispatchers.IO) {
                runCatching {
                    val info = StreamInfo.getInfo(ServiceList.YouTube, item.url)

                    // 1. Tenta stream muxed (vídeo + áudio juntos) de maior qualidade
                    val muxed = info.videoStreams
                        .filter { !it.isVideoOnly && it.content.isNotBlank() }
                        .maxByOrNull { it.height }
                        ?.content

                    if (!muxed.isNullOrBlank()) {
                        return@runCatching Pair(muxed, "")
                    }

                    // 2. Tenta HLS ao vivo ou manifesto DASH
                    val hls = info.hlsUrl?.takeIf { it.isNotBlank() }
                    if (hls != null) {
                        return@runCatching Pair(hls, "")
                    }

                    // 3. Combina vídeo HD (videoOnly) + melhor faixa de áudio no ExoPlayer
                    val videoOnly = info.videoOnlyStreams
                        .filter { it.content.isNotBlank() && it.height <= 1080 }
                        .maxByOrNull { it.height }
                        ?.content
                    val bestAudio = info.audioStreams
                        .filter { it.content.isNotBlank() }
                        .maxByOrNull { it.averageBitrate }
                        ?.content

                    if (!videoOnly.isNullOrBlank() && !bestAudio.isNullOrBlank()) {
                        return@runCatching Pair(videoOnly, bestAudio)
                    }

                    val dash = info.dashMpdUrl?.takeIf { it.isNotBlank() } ?: ""
                    Pair(dash, "")
                }
            }

            extracted.onSuccess { (videoUrl, audioUrl) ->
                if (videoUrl.isBlank()) {
                    Toast.makeText(this@YouTubeActivity, "Stream indisponível para este vídeo.", Toast.LENGTH_SHORT).show()
                } else {
                    startActivity(
                        Intent(this@YouTubeActivity, PlayerActivity::class.java)
                            .putExtra("url", videoUrl)
                            .putExtra("audio_url", audioUrl)
                            .putExtra("title", item.name)
                            .putExtra("mode", "vod")
                    )
                }
            }.onFailure { err ->
                Toast.makeText(
                    this@YouTubeActivity,
                    "Falha ao extrair vídeo: ${err.message ?: "verifique sua conexão"}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
