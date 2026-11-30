package com.vortexmax.app.data

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request as NpRequest
import org.schabi.newpipe.extractor.downloader.Response as NpResponse
import java.util.concurrent.TimeUnit

class NewPipeDownloaderImpl : Downloader() {

    private val ytClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    override fun execute(request: NpRequest): NpResponse {
        val builder = Request.Builder().url(request.url())

        var hasUserAgent = false
        var hasCookie = false
        var hasAcceptLang = false
        var contentType: String? = null

        for ((k, values) in request.headers()) {
            if (k.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
            if (k.equals("Cookie", ignoreCase = true)) hasCookie = true
            if (k.equals("Accept-Language", ignoreCase = true)) hasAcceptLang = true
            if (k.equals("Content-Type", ignoreCase = true)) {
                contentType = values.firstOrNull()
                continue
            }
            for (v in values) {
                builder.addHeader(k, v)
            }
        }
        if (!hasUserAgent) {
            builder.header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
            )
        }
        if (!hasAcceptLang) {
            builder.header("Accept-Language", "pt-BR,pt;q=0.9,en-US;q=0.8")
        }
        if (!hasCookie && request.url().contains("youtube.com", ignoreCase = true)) {
            builder.header("Cookie", "CONSENT=YES+cb; SOCS=CAI")
        }

        val data = request.dataToSend()
        val mediaType = (contentType ?: "application/json; charset=utf-8").toMediaTypeOrNull()
        if (request.httpMethod().equals("POST", ignoreCase = true)) {
            builder.post((data ?: ByteArray(0)).toRequestBody(mediaType))
        } else if (!request.httpMethod().equals("GET", ignoreCase = true)) {
            builder.method(request.httpMethod(), data?.toRequestBody(mediaType))
        }

        ytClient.newCall(builder.build()).execute().use { resp ->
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
