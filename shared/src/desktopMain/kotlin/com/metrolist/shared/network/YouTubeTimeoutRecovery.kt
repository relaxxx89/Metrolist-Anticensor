package com.metrolist.shared.network

import okhttp3.Call
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Let existing retries use a different route or a smaller ClientHello without replaying API requests. */
internal fun OkHttpClient.withYouTubeTimeoutRecovery(): OkHttpClient {
    val hosts = listOf("music.youtube.com", "www.youtube.com", "youtubei.googleapis.com").associateWith { HostRecovery() }
    val trustManager = x509TrustManager ?: return this
    return newBuilder()
        .eventListenerFactory { call ->
            val original = eventListenerFactory.create(call)
            val recovery = hosts[call.request().url.host] ?: return@eventListenerFactory original
            original + recovery.listener()
        }.dns(
            Dns { host ->
                val addresses = dns.lookup(host)
                // OkHttp's fast fallback interleaves IPv6 first even if the resolver puts IPv4 first.
                if (hosts[host]?.preferIPv4 == true) addresses.filterIsInstance<Inet4Address>().ifEmpty { addresses } else addresses
            },
        ).sslSocketFactory(YouTubeSocketFactory(sslSocketFactory, hosts), trustManager)
        .build()
}

private class HostRecovery {
    @Volatile private var ipv6Timeout: TimeMark? = null

    @Volatile private var handshakeTimeout: TimeMark? = null

    val preferIPv4 get() = ipv6Timeout.isRecent()
    val compactHello get() = handshakeTimeout.isRecent()

    private fun TimeMark?.isRecent() = this != null && elapsedNow() < 5.minutes

    fun listener() =
        object : EventListener() {
            @Volatile private var handshaking = false

            override fun secureConnectStart(call: Call) {
                handshaking = true
            }

            override fun secureConnectEnd(
                call: Call,
                handshake: Handshake?,
            ) {
                handshaking = false
            }

            override fun connectFailed(
                call: Call,
                inetSocketAddress: InetSocketAddress,
                proxy: Proxy,
                protocol: Protocol?,
                ioe: IOException,
            ) {
                val duringTls = handshaking
                handshaking = false
                if (call.isCanceled()) return
                val direct = proxy.type() == Proxy.Type.DIRECT
                // IPv4 unreachable: stop preferring it so later calls can retry IPv6, even on non-timeout errors.
                if (direct && inetSocketAddress.address is Inet4Address) ipv6Timeout = null
                if (ioe !is SocketTimeoutException) return
                val now = TimeSource.Monotonic.markNow()
                if (duringTls) handshakeTimeout = now
                if (direct && inetSocketAddress.address is Inet6Address) ipv6Timeout = now
            }
        }
}

private class YouTubeSocketFactory(
    private val delegate: SSLSocketFactory,
    private val hosts: Map<String, HostRecovery>,
) : SSLSocketFactory() {
    // OkHttp layers TLS over an already connected socket and resets the timeout for HTTP/1 or HTTP/2.
    override fun createSocket(
        socket: Socket,
        host: String,
        port: Int,
        autoClose: Boolean,
    ): Socket {
        val tls = delegate.createSocket(socket, host, port, autoClose) as SSLSocket
        val recovery = hosts[host] ?: return tls
        // Report a stalled handshake before Ktor cancels the entire request at 30 seconds.
        if (tls.soTimeout == 0 || tls.soTimeout > 10_000) tls.soTimeout = 10_000
        if (recovery.compactHello && System.getProperty("jdk.tls.namedGroups") == null) {
            val parameters = tls.sslParameters
            // JSSE sends initial key shares for the first two group families. Keep hybrid groups negotiable.
            val groups = parameters.namedGroups ?: return tls
            parameters.namedGroups = groups.sortedBy { it.contains("MLKEM", ignoreCase = true) }.toTypedArray()
            tls.sslParameters = parameters
        }
        return tls
    }

    override fun getDefaultCipherSuites() = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites() = delegate.supportedCipherSuites

    override fun createSocket() = delegate.createSocket()

    override fun createSocket(
        host: String,
        port: Int,
    ) = delegate.createSocket(host, port)

    override fun createSocket(
        host: InetAddress,
        port: Int,
    ) = delegate.createSocket(host, port)

    override fun createSocket(
        host: String,
        port: Int,
        local: InetAddress,
        localPort: Int,
    ) = delegate.createSocket(host, port, local, localPort)

    override fun createSocket(
        host: InetAddress,
        port: Int,
        local: InetAddress,
        localPort: Int,
    ) = delegate.createSocket(host, port, local, localPort)
}
