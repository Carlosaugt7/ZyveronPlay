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
        lifecycleScope.launch {
            val results = withContext(Dispatchers.IO) {
                runCatching {
                    val extractor = ServiceList.YouTube.getSearchExtractor(query)
                    extractor.fetchPage()
                    extractor.initialPage.items.filterIsInstance<StreamInfoItem>()
                }.getOrDefault(emptyList())
            }
            binding.recyclerYt.adapter = LiveTvActivity.SimpleRowAdapter(results.map { "${it.name} — ${it.uploaderName}" }) { idx ->
                playVideo(results[idx])
            }
        }
    }

    private fun playVideo(item: StreamInfoItem) {
        lifecycleScope.launch {
            val url = withContext(Dispatchers.IO) {
                runCatching {
                    val info = StreamInfo.getInfo(ServiceList.YouTube, item.url)
                    info.videoStreams.firstOrNull { it.isVideoOnly == false }?.content
                        ?: info.hlsUrl
                        ?: info.dashMpdUrl
                }.getOrNull()
            }
            if (url.isNullOrBlank()) {
                Toast.makeText(this@YouTubeActivity, "Não foi possível extrair o vídeo.", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(Intent(this@YouTubeActivity, PlayerActivity::class.java).putExtra("url", url).putExtra("title", item.name))
            }
        }
    }
}
