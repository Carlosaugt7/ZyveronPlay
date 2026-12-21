package com.vortexmax.app.data

import android.annotation.SuppressLint
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.net.InetAddress
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Garante compatibilidade SSL/TLS (incluindo TLS 1.2 forçado em Android 6/7 e certificados
 * Let's Encrypt / Cloudflare / proxies IPTV sem raiz atualizada no aparelho).
 */
object NetworkSecurityHelper {

    val unsafeTrustManager = @SuppressLint("CustomX509TrustManager")
    object : X509TrustManager {
        @SuppressLint("TrustAllX509TrustManager")
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}

        @SuppressLint("TrustAllX509TrustManager")
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}

        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }

    val unsafeHostnameVerifier = HostnameVerifier { _, _ -> true }

    val compatSslSocketFactory: SSLSocketFactory by lazy {
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, arrayOf<TrustManager>(unsafeTrustManager), SecureRandom())
        TlsCompatSocketFactory(sslContext.socketFactory)
    }

    private val permissiveTlsSpec by lazy {
        ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .allEnabledTlsVersions()
            .allEnabledCipherSuites()
            .build()
    }

    fun installGlobalHttpsCompat() {
        runCatching {
            HttpsURLConnection.setDefaultSSLSocketFactory(compatSslSocketFactory)
            HttpsURLConnection.setDefaultHostnameVerifier(unsafeHostnameVerifier)
        }
    }

    fun createCompatOkHttpClient(
        connectTimeoutSec: Long = 15,
        readTimeoutSec: Long = 25,
        writeTimeoutSec: Long = 25,
        iptvStreamingHeaders: Boolean = false
    ): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .writeTimeout(writeTimeoutSec, TimeUnit.SECONDS)
            .sslSocketFactory(compatSslSocketFactory, unsafeTrustManager)
            .hostnameVerifier(unsafeHostnameVerifier)
            .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
            .connectionSpecs(
                listOf(
                    ConnectionSpec.MODERN_TLS,
                    ConnectionSpec.COMPATIBLE_TLS,
                    permissiveTlsSpec,
                    ConnectionSpec.CLEARTEXT
                )
            )
            .protocols(listOf(Protocol.HTTP_1_1))
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)

        if (iptvStreamingHeaders) {
            builder.addInterceptor { chain ->
                val original = chain.request()
                if (original.header("User-Agent") != null) {
                    return@addInterceptor chain.proceed(original)
                }
                val urlStr = original.url.toString()
                val ua = if (urlStr.contains("player_api.php", ignoreCase = true)) {
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
                } else {
                    "IPTVSmartersPro"
                }
                val req = original.newBuilder()
                    .header("User-Agent", ua)
                    .header("Accept", "*/*")
                    .build()
                chain.proceed(req)
            }
        }
        return builder.build()
    }

    private class TlsCompatSocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(): Socket = enableTls(delegate.createSocket())
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            enableTls(delegate.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket =
            enableTls(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            enableTls(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket =
            enableTls(delegate.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            enableTls(delegate.createSocket(address, port, localAddress, localPort))

        private fun enableTls(socket: Socket): Socket {
            if (socket is SSLSocket) {
                val supported = socket.supportedProtocols?.toSet().orEmpty()
                val wanted = listOf("TLSv1.3", "TLSv1.2", "TLSv1.1", "TLSv1").filter { supported.contains(it) }
                if (wanted.isNotEmpty()) {
                    socket.enabledProtocols = wanted.toTypedArray()
                }
            }
            return socket
        }
    }
}
