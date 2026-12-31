/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.network

import com.metrolist.shared.utils.Logger
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * A parsed HTTP(S) or SOCKS proxy value. The unresolved address leaves DNS resolution to connect time.
 * Userinfo is decoded for Basic proxy authentication, which all platforms share.
 */
internal data class ProxyEndpoint(
    val scheme: String,
    val host: String,
    val port: Int,
    val username: String? = null,
    val password: String? = null,
    private val rawUserInfo: String? = null,
) {
    val proxy: Proxy =
        Proxy(
            if (scheme == "socks" || scheme == "socks5") Proxy.Type.SOCKS else Proxy.Type.HTTP,
            InetSocketAddress.createUnresolved(host, port),
        )

    val basicAuthorization: String?
        get() = username?.let { user -> Credentials.basic(user, password.orEmpty()) }

    fun matches(proxy: Proxy): Boolean =
        proxy.type() == this.proxy.type() &&
            (proxy.address() as? InetSocketAddress)?.let {
                it.hostString.equals(host, ignoreCase = true) && it.port == port
            } == true

    /** Proxy URL suitable for FFmpeg and other CLIs; credentials are included only when requested. */
    fun url(includeCredentials: Boolean = false): String {
        val hostPart = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val authPart =
            if (includeCredentials && !rawUserInfo.isNullOrEmpty()) {
                "$rawUserInfo@"
            } else {
                ""
            }
        return "$scheme://$authPart$hostPart:$port"
    }
}

/** Parses http:// and socks(5|5h):// proxy values; blank, unsupported or malformed values yield null. */
internal fun parseProxyEndpoint(value: String?): ProxyEndpoint? {
    val text = value?.trim().orEmpty()
    if (text.isEmpty()) return null
    val uri =
        try {
            URI(text)
        } catch (_: URISyntaxException) {
            return null
        }
    val rawScheme = uri.scheme?.lowercase() ?: return null
    if (rawScheme == "https") {
        // Plain HTTP proxy clients cannot speak TLS to an HTTPS proxy; never downgrade it to plaintext.
        val host = uri.host?.removeSurrounding("[", "]")?.takeIf { it.isNotBlank() }
        val port = if (uri.port != -1) uri.port else 443
        Logger.w(
            "EnvProxy",
            "Ignoring unsupported https:// proxy" + (host?.let { " at $it:$port" } ?: ""),
        )
        return null
    }
    val scheme =
        when (rawScheme) {
            "http" -> "http"
            "socks", "socks5", "socks5h" -> "socks5"
            else -> return null
        }
    val host = uri.host?.removeSurrounding("[", "]")?.takeIf { it.isNotBlank() } ?: return null
    val defaultPort = if (scheme == "http") 80 else 1080
    val port = if (uri.port != -1) uri.port else defaultPort
    if (port !in 1..65535) return null
    val rawUserInfo = uri.rawUserInfo?.takeIf { it.isNotEmpty() }
    val separator = rawUserInfo?.indexOf(':') ?: -1
    val username =
        rawUserInfo
            ?.let { decodeUserInfo(if (separator >= 0) it.substring(0, separator) else it) }
            ?.takeIf { it.isNotEmpty() }
    val password =
        rawUserInfo?.takeIf { separator >= 0 }?.substring(separator + 1)?.let(::decodeUserInfo)
    return ProxyEndpoint(scheme, host, port, username, password, rawUserInfo)
}

internal fun parseProxyUrl(value: String?): Proxy? = parseProxyEndpoint(value)?.proxy

private fun decodeUserInfo(value: String): String =
    try {
        URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8)
    } catch (_: IllegalArgumentException) {
        value
    }

private fun firstEndpoint(
    env: Map<String, String>,
    vararg keys: String,
): ProxyEndpoint? = keys.firstNotNullOfOrNull { key -> env[key]?.let(::parseProxyEndpoint) }

/** All proxy endpoints configured in the environment, in precedence order. */
internal fun envProxyEndpoints(env: Map<String, String> = System.getenv().orEmpty()): List<ProxyEndpoint> =
    listOf("HTTPS_PROXY", "https_proxy", "ALL_PROXY", "all_proxy", "HTTP_PROXY", "http_proxy")
        .mapNotNull { key -> env[key]?.let(::parseProxyEndpoint) }
        .distinct()

/**
 * Selects proxies from HTTP(S)_PROXY, ALL_PROXY and NO_PROXY environment variables, which the JVM's
 * default selector ignores. Without a matching environment proxy, selection falls back to [delegate].
 */
internal class EnvProxySelector(
    env: Map<String, String>,
    private val delegate: ProxySelector?,
) : ProxySelector() {
    private val httpsEndpoint: ProxyEndpoint? =
        firstEndpoint(env, "HTTPS_PROXY", "https_proxy", "ALL_PROXY", "all_proxy", "HTTP_PROXY", "http_proxy")
    private val httpEndpoint: ProxyEndpoint? =
        firstEndpoint(env, "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy")

    private val noProxyEntries: List<String> =
        listOfNotNull(env["NO_PROXY"], env["no_proxy"])
            .flatMap { it.split(',') }
            .map(::normalizeNoProxyEntry)
            .filter { it.isNotEmpty() }

    val endpoints: List<ProxyEndpoint> =
        listOfNotNull(httpsEndpoint, httpEndpoint).distinct()

    private data class CredentialKey(
        val host: String,
        val port: Int,
        val scheme: String,
    )

    // Credentials stay keyed by destination protocol so shared proxy host:port values with different
    // HTTPS_PROXY/HTTP_PROXY credentials do not overwrite each other during deduplication.
    private val credentialEndpoints: Map<CredentialKey, ProxyEndpoint> =
        buildMap {
            httpsEndpoint?.let { put(CredentialKey(it.host.lowercase(), it.port, "https"), it) }
            httpEndpoint?.let { put(CredentialKey(it.host.lowercase(), it.port, "http"), it) }
        }

    override fun select(uri: URI?): List<Proxy> {
        val endpoint =
            when (uri?.scheme?.lowercase()) {
                "https" -> httpsEndpoint
                "http" -> httpEndpoint
                else -> null
            }
        val host = uri?.host
        if (endpoint != null && host != null && !isBypassed(host)) return listOf(endpoint.proxy)
        return delegate?.select(uri) ?: listOf(Proxy.NO_PROXY)
    }

    override fun connectFailed(
        uri: URI?,
        sa: SocketAddress?,
        ioe: IOException?,
    ) {
        delegate?.connectFailed(uri, sa, ioe)
    }

    /** Basic authorization header for a selected proxy when the environment proxy URL carried userinfo. */
    fun proxyAuthorization(
        proxy: Proxy,
        requestScheme: String? = null,
    ): String? {
        val address = proxy.address() as? InetSocketAddress ?: return null
        val host = address.hostString.lowercase()
        val port = address.port
        val endpoint =
            requestScheme?.lowercase()?.let { credentialEndpoints[CredentialKey(host, port, it)] }
                ?: credentialEndpoints[CredentialKey(host, port, "http")]
        return endpoint?.takeIf { it.matches(proxy) }?.basicAuthorization
    }

    /** Resolved proxy URL for [targetUrl], or null when direct or bypassed; with userinfo for CLI clients. */
    fun proxyUrlFor(targetUrl: String): String? = endpointForUrl(targetUrl)?.url(includeCredentials = true)

    private fun endpointForUrl(targetUrl: String): ProxyEndpoint? {
        val uri =
            try {
                URI(targetUrl)
            } catch (_: URISyntaxException) {
                return null
            }
        val endpoint =
            when (uri.scheme?.lowercase()) {
                "https" -> httpsEndpoint
                "http" -> httpEndpoint
                else -> null
            } ?: return null
        val host = uri.host ?: return null
        return endpoint.takeUnless { isBypassed(host) }
    }

    private fun isBypassed(host: String): Boolean {
        val normalized = host.lowercase().removeSuffix(".")
        val bare = normalized.removePrefix("[").removeSuffix("]")
        return noProxyEntries.any { entry ->
            if (entry == "*") {
                true
            } else if (entry.startsWith("[") || entry.contains(':')) {
                normalized == entry || bare == entry.removePrefix("[").removeSuffix("]")
            } else {
                normalized == entry || normalized.endsWith(".$entry") || bare == entry
            }
        }
    }
}

private fun normalizeNoProxyEntry(entry: String): String {
    var value = entry.trim().lowercase()
    if (value.isEmpty() || value == "*") return value
    if (value.startsWith("[")) {
        val close = value.indexOf(']')
        return if (close > 0) value.substring(0, close + 1) else value
    }
    // A bare IPv6 literal has several colons, so only a single colon can introduce a port.
    if (value.count { it == ':' } == 1) {
        val colon = value.indexOf(':')
        val port = value.substring(colon + 1)
        if (port.isNotEmpty() && port.all(Char::isDigit)) value = value.substring(0, colon)
    }
    return value.removePrefix("*.").removePrefix(".")
}

/** Adds FFmpeg's proxy AVOptions for a remote input URL, leaving them unset when NO_PROXY bypasses it. */
internal fun applyEnvProxyOptions(
    options: MutableMap<String, String>,
    url: String,
    env: Map<String, String> = System.getenv().orEmpty(),
) {
    val scheme = url.substringBefore("://", "").lowercase()
    if (scheme != "http" && scheme != "https") return
    val selector = EnvProxySelector(env, null)
    val proxyUrl = selector.proxyUrlFor(url) ?: return
    if (scheme == "https") {
        // FFmpeg's HTTP protocol tunnels HTTPS through http_proxy; newer builds also read https_proxy.
        options["http_proxy"] = proxyUrl
        options["https_proxy"] = proxyUrl
    } else {
        options["http_proxy"] = proxyUrl
    }
}

/** Returns null when explicit JVM proxy properties are set, so the default selector stays in charge. */
internal fun proxySelectorForEnv(
    env: Map<String, String>,
    explicitPropsSet: Boolean,
    delegate: ProxySelector?,
): EnvProxySelector? = if (explicitPropsSet) null else EnvProxySelector(env, delegate)

/** Answers proxy 407 challenges with Basic credentials from env userinfo, then delegates to the platform. */
internal class EnvProxyAuthenticator(
    private val selector: EnvProxySelector?,
    private val fallback: Authenticator = Authenticator.NONE,
) : Authenticator {
    override fun authenticate(
        route: Route?,
        response: Response,
    ): Request? {
        if (response.code == 407) {
            val authorization =
                route?.proxy?.let { selector?.proxyAuthorization(it, response.request.url.scheme) }
            if (authorization != null) {
                if (response.request.header(PROXY_AUTHORIZATION) != null) return null
                return response.request
                    .newBuilder()
                    .header(PROXY_AUTHORIZATION, authorization)
                    .build()
            }
        }
        return fallback.authenticate(route, response)
    }

    private companion object {
        const val PROXY_AUTHORIZATION = "Proxy-Authorization"
    }
}

/** Answers proxy 407 challenges for the configured desktop proxy, never for another route. */
internal class BasicProxyAuthenticator(
    private val endpoint: ProxyEndpoint,
    private val fallback: Authenticator = Authenticator.NONE,
) : Authenticator {
    override fun authenticate(
        route: Route?,
        response: Response,
    ): Request? {
        val proxy = route?.proxy
        if (proxy == null || !endpoint.matches(proxy)) return null
        if (response.code != 407) return fallback.authenticate(route, response)
        if (response.request.header(PROXY_AUTHORIZATION) != null) return null
        val authorization = endpoint.basicAuthorization ?: return fallback.authenticate(route, response)
        return response.request
            .newBuilder()
            .header(PROXY_AUTHORIZATION, authorization)
            .build()
    }

    private companion object {
        const val PROXY_AUTHORIZATION = "Proxy-Authorization"
    }
}
