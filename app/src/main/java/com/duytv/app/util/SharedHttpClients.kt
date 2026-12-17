package com.duytv.app.util

import android.os.Build
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * Trung tâm dùng chung 1 ConnectionPool & Dispatcher duy nhất cho toàn bộ ứng dụng DuyTV.
 * Triết lý Karpathy Anti-Bloat cho TV 1.5GB RAM (Sharp Aquos / Casper / Box Android 7.1):
 * - Tái sử dụng kết nối & tiết kiệm RAM trên mọi thiết bị.
 * - Tự động bật TLS 1.2+ tương thích ngược cho Android 7.0/7.1 (API 24-25) chống lỗi SSL GitHub/IPTV.
 */
// [VERIFIED-GOLDEN: shared-http-clients-v212 | 2026-12-17 | DO NOT MODIFY UNLESS TARGETED]
object SharedHttpClients {
    // Giữ ấm kết nối HTTP/2 & TLS Keep-Alive dài hơn khi chuyển kênh liên tục trên cùng CDN (VTV/SCTV)
    private val sharedConnectionPool = ConnectionPool(10, 60, TimeUnit.SECONDS)

    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 48
        maxRequestsPerHost = 8
    }

    internal fun buildConnectionSpecs(): List<ConnectionSpec> {
        val tls12Spec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS)
            .tlsVersions(TlsVersion.TLS_1_3, TlsVersion.TLS_1_2)
            .build()
        return listOf(tls12Spec, ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT)
    }

    private class Tls12SocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {
        private val protocols = arrayOf("TLSv1.2", "TLSv1.3")
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
            patch(delegate.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket = patch(delegate.createSocket(host, port))
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            patch(delegate.createSocket(host, port, localHost, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = patch(delegate.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
            patch(delegate.createSocket(address, port, localAddress, localPort))

        private fun patch(socket: Socket): Socket {
            if (socket is SSLSocket) {
                try {
                    val supported = socket.supportedProtocols.toSet()
                    val enabled = protocols.filter { it in supported }.toTypedArray()
                    if (enabled.isNotEmpty()) socket.enabledProtocols = enabled
                } catch (_: Exception) {}
            }
            return socket
        }
    }

    val baseClient: OkHttpClient by lazy {
        val builder = OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .dns(HlsAdBlockEngine.ipv4PreferredDns)
            .connectionSpecs(buildConnectionSpecs())
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            try {
                val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
                tmf.init(null as java.security.KeyStore?)
                val trustManager = tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
                if (trustManager != null) {
                    val sslContext = SSLContext.getInstance("TLSv1.2")
                    sslContext.init(null, arrayOf(trustManager), null)
                    builder.sslSocketFactory(Tls12SocketFactory(sslContext.socketFactory), trustManager)
                }
            } catch (_: Exception) {}
        }
        builder.build()
    }

    fun newClientBuilder(): OkHttpClient.Builder = baseClient.newBuilder()
}
