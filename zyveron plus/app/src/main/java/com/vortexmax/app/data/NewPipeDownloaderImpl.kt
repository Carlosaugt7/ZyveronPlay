package com.vortexmax.app.data

import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse

class NewPipeDownloaderImpl : Downloader() {
    override fun execute(request: NpRequest): NpResponse {
        val builder = Request.Builder()
            .url(request.url())
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/125.0.0.0 Safari/537.36")

        for ((k, values) in request.headers()) {
            for (v in values) {
                builder.addHeader(k, v)
            }
        }

        val data = request.dataToSend()
        if (request.httpMethod().equals("POST", ignoreCase = true)) {
            builder.post((data ?: ByteArray(0)).toRequestBody(null))
        } else {
            builder.method(request.httpMethod(), null)
        }

        PanelApi.client.newCall(builder.build()).execute().use { resp ->
            val headers = mutableMapOf<String, MutableList<String>>()
            for (name in resp.headers.names()) {
                headers[name] = resp.headers.values(name).toMutableList()
            }
            return NpResponse(
                resp.code,
                resp.message,
                headers,
                resp.body?.string().orEmpty(),
                resp.request.url.toString()
            )
        }
    }
}
