package com.metrolist.shared.network

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException

/**
 * Snapshot of the built-in desktop proxy: null when disabled, or an [IOException] when enabled settings
 * are invalid or unsupported. Android has no built-in desktop proxy and always returns null.
 */
internal expect fun configuredDesktopProxy(): ProxyEndpoint?

/**
 * True for loopback, LAN literals and mDNS `.local` names. Never resolves DNS names, so external
 * hostnames always pass through to the proxy policy.
 */
internal fun isLocalProxyHost(host: String): Boolean {
    val normalized = normalizeProxyHost(host)
    if (normalized.isEmpty()) return false
    if (normalized == "localhost" ||
        normalized.endsWith(".localhost") ||
        normalized == "local" ||
        normalized.endsWith(".local") ||
        normalized == "ip6-localhost" ||
        normalized == "ip6-loopback"
    ) {
        return true
    }
    parseIpv4(normalized)?.let { bytes ->
        return isLocalIpv4Octets(bytes[0], bytes[1], bytes[2], bytes[3])
    }
    if (!looksLikeIpv6Literal(normalized)) return false
    val address =
        try {
            InetAddress.getByName(normalized)
        } catch (_: UnknownHostException) {
            return false
        }
    return when (address) {
        is Inet4Address -> isLocalIpv4Address(address)
        is Inet6Address -> isLocalIpv6Address(address)
        else -> false
    }
}

/** Validates an IPv6 literal (optionally bracketed or with a zone id) without resolving hostnames. */
internal fun isIpv6LiteralHost(host: String): Boolean {
    val normalized = normalizeProxyHost(host)
    if (!looksLikeIpv6Literal(normalized)) return false
    return try {
        InetAddress.getByName(normalized)
        true
    } catch (_: UnknownHostException) {
        false
    }
}

/**
 * Routes non-local traffic through a single built-in endpoint. An invalid configuration ([endpoint] null)
 * returns a synthetic proxy with an invalid port instead of DIRECT: OkHttp falls back to DIRECT for an
 * empty list or IllegalArgumentException and retries a ProxySelector IOException until call timeout.
 * The port-0 address fails inside route selection before any DNS lookup or socket connect.
 */
internal class DesktopProxySelector(
    private val endpoint: ProxyEndpoint?,
) : ProxySelector() {
    override fun select(uri: URI?): List<Proxy> {
        val host = uri?.host
        if (host != null && isLocalProxyHost(host)) return listOf(Proxy.NO_PROXY)
        return listOf(endpoint?.proxy ?: blockedProxy)
    }

    override fun connectFailed(
        uri: URI?,
        sa: SocketAddress?,
        ioe: IOException?,
    ) = Unit

    private companion object {
        val blockedProxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", 0))
    }
}

/**
 * Keeps Proxy-Authorization on plaintext HTTP requests to the intended HTTP proxy only. A 407 can add the
 * header to a request that is later redirected to a direct local address or tunnelled over HTTPS.
 */
internal class DesktopProxyAuthLeakInterceptor(
    private val endpoint: ProxyEndpoint,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header(PROXY_AUTHORIZATION) == null) return chain.proceed(request)
        val proxy = chain.connection()?.route()?.proxy
        val allowed =
            request.url.scheme == "http" &&
                proxy != null &&
                endpoint.proxy.type() == Proxy.Type.HTTP &&
                endpoint.matches(proxy)
        if (allowed) return chain.proceed(request)
        return chain.proceed(request.newBuilder().removeHeader(PROXY_AUTHORIZATION).build())
    }

    private companion object {
        const val PROXY_AUTHORIZATION = "Proxy-Authorization"
    }
}

private fun normalizeProxyHost(host: String): String {
    var value = host.trim().lowercase()
    if (value.startsWith("[") && value.endsWith("]") && value.length > 1) {
        value = value.substring(1, value.length - 1)
    }
    value = value.trimEnd('.')
    if (value.contains(':')) value = value.substringBefore('%')
    return value
}

private fun looksLikeIpv6Literal(host: String): Boolean =
    host.contains(':') && host.all { it in '0'..'9' || it in 'a'..'f' || it == ':' || it == '.' }

private fun parseIpv4(host: String): IntArray? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    val bytes = IntArray(4)
    for (index in parts.indices) {
        val part = parts[index]
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
        val value = part.toInt()
        if (value > 255) return null
        bytes[index] = value
    }
    return bytes
}

private fun isLocalIpv4Prefix(
    first: Int,
    second: Int,
): Boolean =
    first == 127 ||
        first == 10 ||
        (first == 172 && second in 16..31) ||
        (first == 192 && second == 168) ||
        (first == 169 && second == 254) ||
        (first == 100 && second in 64..127)

private fun isLocalIpv4Octets(
    first: Int,
    second: Int,
    third: Int,
    fourth: Int,
): Boolean = (first == 0 && second == 0 && third == 0 && fourth == 0) || isLocalIpv4Prefix(first, second)

private fun isLocalIpv4Address(address: Inet4Address): Boolean {
    if (address.isAnyLocalAddress ||
        address.isLoopbackAddress ||
        address.isLinkLocalAddress ||
        address.isSiteLocalAddress
    ) {
        return true
    }
    val bytes = address.address
    return isLocalIpv4Octets(
        bytes[0].toInt() and 0xff,
        bytes[1].toInt() and 0xff,
        bytes[2].toInt() and 0xff,
        bytes[3].toInt() and 0xff,
    )
}

private fun isLocalIpv6Address(address: Inet6Address): Boolean {
    if (address.isAnyLocalAddress ||
        address.isLoopbackAddress ||
        address.isLinkLocalAddress ||
        address.isSiteLocalAddress
    ) {
        return true
    }
    val bytes = address.address
    if ((bytes[0].toInt() and 0xfe) == 0xfc) return true
    val mapped =
        (0..9).all { bytes[it] == 0.toByte() } &&
            bytes[10] == 0xff.toByte() &&
            bytes[11] == 0xff.toByte()
    val compatible = (0..11).all { bytes[it] == 0.toByte() }
    if (mapped || compatible) {
        return isLocalIpv4Octets(
            bytes[12].toInt() and 0xff,
            bytes[13].toInt() and 0xff,
            bytes[14].toInt() and 0xff,
            bytes[15].toInt() and 0xff,
        )
    }
    return false
}
