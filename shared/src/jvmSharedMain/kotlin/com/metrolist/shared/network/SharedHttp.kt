package com.metrolist.shared.network

import com.metrolist.shared.youtube.playback.ExtractionHttpCooldown
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.OkHttpClient
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

actual val sharedHttpTransportHandlesFailures = true

actual fun Throwable.isHttpTransportException(): Boolean = this is IOException

val sharedOkHttpClient: OkHttpClient by lazy {
    OkHttpClient
        .Builder()
        // A blackholed TLS handshake (e.g. an IPv6 route that drops the ClientHello) must time out so
        // fast fallback can try the next address; reads bound both the handshake and idle streams.
        // No call timeout: long-lived streams and websockets must not be capped.
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
        .apply {
            platformTrustManager()?.let { trustManager ->
                val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustManager), null) }
                sslSocketFactory(context.socketFactory, trustManager)
            }
        }.apply {
            // Explicit JVM proxy properties stay authoritative; otherwise honor the environment like other CLI tools.
            val explicitProxyProps =
                System.getProperty("http.proxyHost") != null || System.getProperty("https.proxyHost") != null
            proxySelectorForEnv(
                env = System.getenv().orEmpty(),
                explicitPropsSet = explicitProxyProps,
                delegate = ProxySelector.getDefault(),
            )?.let { proxySelector(it) }
        }.proxyAuthenticator(systemProxyAuthenticator())
        .eventListenerFactory {
            object : EventListener() {
                override fun callFailed(
                    call: Call,
                    ioe: IOException,
                ) {
                    if (!shouldLogHttpCallFailure(call.isCanceled(), ioe)) return
                    PlaybackEventLog.error(
                        PlaybackEventKind.NETWORK,
                        "HttpClient",
                        "HTTP call failed for ${call.request().url.host}",
                        ioe,
                    )
                }
            }
        }.build()
}

internal fun shouldLogHttpCallFailure(
    callWasCanceled: Boolean,
    error: IOException,
): Boolean =
    !callWasCanceled ||
        error is SocketTimeoutException ||
        (error is InterruptedIOException && error.message == "timeout")

/** Returns null when explicit JVM proxy properties are set, so the default selector stays in charge. */
internal fun proxySelectorForEnv(
    env: Map<String, String>,
    explicitPropsSet: Boolean,
    delegate: ProxySelector?,
): ProxySelector? = if (explicitPropsSet) null else EnvProxySelector(env, delegate)

/**
 * Selects proxies from HTTP(S)_PROXY, ALL_PROXY and NO_PROXY environment variables, which the JVM's
 * default selector ignores. Without a matching environment proxy, selection falls back to [delegate].
 */
internal class EnvProxySelector(
    env: Map<String, String>,
    private val delegate: ProxySelector?,
) : ProxySelector() {
    private val httpsProxy: Proxy? = firstProxy(env, "HTTPS_PROXY", "https_proxy", "ALL_PROXY", "all_proxy")
    private val httpProxy: Proxy? = firstProxy(env, "HTTP_PROXY", "http_proxy", "ALL_PROXY", "all_proxy")

    // Comma-separated hosts; ports and a leading dot are ignored for matching.
    private val noProxyEntries: List<String> =
        listOfNotNull(env["NO_PROXY"], env["no_proxy"])
            .flatMap { it.split(',') }
            .map(::normalizeNoProxyEntry)
            .filter { it.isNotEmpty() }

    override fun select(uri: URI?): List<Proxy> {
        val envProxy =
            when (uri?.scheme?.lowercase()) {
                "https" -> httpsProxy
                "http" -> httpProxy
                else -> null
            }
        val host = uri?.host
        if (envProxy != null && host != null && !isBypassed(host)) return listOf(envProxy)
        return delegate?.select(uri) ?: listOf(Proxy.NO_PROXY)
    }

    override fun connectFailed(
        uri: URI?,
        sa: SocketAddress?,
        ioe: IOException?,
    ) {
        delegate?.connectFailed(uri, sa, ioe)
    }

    private fun isBypassed(host: String): Boolean {
        val normalized = host.lowercase()
        return noProxyEntries.any { it == "*" || normalized == it || normalized.endsWith(".$it") }
    }
}

private fun firstProxy(
    env: Map<String, String>,
    vararg keys: String,
): Proxy? = keys.firstNotNullOfOrNull { key -> env[key]?.let(::parseProxyUrl) }

private fun normalizeNoProxyEntry(entry: String): String =
    entry
        .trim()
        .lowercase()
        .substringBefore(':')
        .removePrefix(".")

/**
 * Parses http(s):// and socks(5):// proxy values into a proxy with an unresolved address, leaving DNS to
 * connect time. Userinfo is ignored: proxyAuthenticator answers 407 challenges with OS credentials on Windows.
 * Blank, unsupported or malformed values yield null.
 */
internal fun parseProxyUrl(value: String?): Proxy? {
    val text = value?.trim().orEmpty()
    if (text.isEmpty()) return null
    val uri =
        try {
            URI(text)
        } catch (_: URISyntaxException) {
            return null
        }
    val host = uri.host?.removeSurrounding("[", "]")?.takeIf { it.isNotBlank() } ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val type =
        when (scheme) {
            "http", "https" -> Proxy.Type.HTTP
            "socks", "socks5" -> Proxy.Type.SOCKS
            else -> return null
        }
    val defaultPort =
        when (scheme) {
            "https" -> 443
            "http" -> 80
            else -> 1080
        }
    val port = if (uri.port != -1) uri.port else defaultPort
    if (port !in 1..65535) return null
    return Proxy(type, InetSocketAddress.createUnresolved(host, port))
}

internal expect fun apiOkHttpClient(): OkHttpClient

/** Trust for HTTPS clients when the platform's certificate store adds roots the JDK lacks; null keeps the JDK default. */
internal expect fun platformTrustManager(): X509TrustManager?

/** Answers 407 challenges from the system proxy with the signed-in OS user, where the platform supports it. */
internal expect fun systemProxyAuthenticator(): Authenticator

/** Share the Ktor engine; closing a client-owned engine would shut down the shared OkHttp dispatcher. */
val sharedHttpEngine: HttpClientEngine by lazy {
    OkHttp.create { preconfigured = apiOkHttpClient() }
}

actual fun createHttpClient(): HttpClient =
    HttpClient(sharedHttpEngine) {
        install(HttpFailureLog) { transportHandledByEngine = true }
        install(ExtractionHttpCooldown)
        install(ContentNegotiation) {
            json(
                Json {
                    ignoreUnknownKeys = true
                    explicitNulls = false
                },
            )
        }
        install(WebSockets)
        install(ContentEncoding) {
            gzip(0.9F)
            deflate(0.8F)
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 30_000
        }
        expectSuccess = false
    }
