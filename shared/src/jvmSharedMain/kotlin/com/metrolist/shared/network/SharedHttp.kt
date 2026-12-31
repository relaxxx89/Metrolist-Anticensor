package com.metrolist.shared.network

import com.metrolist.shared.utils.Logger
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
import java.net.ProxySelector
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

actual val sharedHttpTransportHandlesFailures = true

actual fun Throwable.isHttpTransportException(): Boolean = this is IOException

val sharedOkHttpClient: OkHttpClient by lazy {
    // The built-in desktop proxy takes precedence over environment and JVM proxy settings.
    var desktopProxy: ProxyEndpoint? = null
    var desktopProxyInvalid = false
    try {
        desktopProxy = configuredDesktopProxy()
    } catch (error: IOException) {
        desktopProxyInvalid = true
        Logger.w("HttpClientProvider", "Desktop proxy settings invalid; blocking non-local connections: ${error.message}")
    }
    val builtInProxyActive = desktopProxy != null || desktopProxyInvalid
    val envSelector =
        if (builtInProxyActive) {
            null
        } else {
            // Explicit JVM proxy properties stay authoritative; otherwise honor the environment like other CLI tools.
            val explicitProxyProps =
                System.getProperty("http.proxyHost") != null || System.getProperty("https.proxyHost") != null
            proxySelectorForEnv(
                env = System.getenv().orEmpty(),
                explicitPropsSet = explicitProxyProps,
                delegate = ProxySelector.getDefault(),
            )
        }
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
            if (builtInProxyActive) {
                proxySelector(DesktopProxySelector(desktopProxy))
                desktopProxy?.let { addNetworkInterceptor(DesktopProxyAuthLeakInterceptor(it)) }
            } else {
                envSelector?.let { proxySelector(it) }
            }
        }.proxyAuthenticator(
            desktopProxy?.let { BasicProxyAuthenticator(it, systemProxyAuthenticator()) }
                ?: if (builtInProxyActive) Authenticator.NONE else EnvProxyAuthenticator(envSelector, systemProxyAuthenticator()),
        ).eventListenerFactory {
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
