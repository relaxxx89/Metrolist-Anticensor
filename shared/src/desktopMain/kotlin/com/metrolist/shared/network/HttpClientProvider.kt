package com.metrolist.shared.network

import com.metrolist.shared.constants.DesktopProxyType
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.OsUtil
import okhttp3.Authenticator
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.Proxy
import javax.net.ssl.X509TrustManager

internal actual fun apiOkHttpClient(): OkHttpClient = desktopOkHttpClient

/**
 * Desktop client sharing [sharedOkHttpClient]'s built-in/env proxy policy, with the Windows YouTube
 * timeout recovery. Proxy setting changes apply after restart.
 */
val desktopOkHttpClient: OkHttpClient by lazy {
    if (OsUtil.isWindows) sharedOkHttpClient.withYouTubeTimeoutRecovery() else sharedOkHttpClient
}

/**
 * Safe built-in desktop proxy address for WebKit, Windows network APIs and diagnostics. It carries no
 * credentials, returns null when disabled and throws [IOException] when the enabled settings are invalid.
 */
fun desktopNetworkProxy(): Proxy? = configuredDesktopProxy()?.proxy

private sealed interface DesktopProxySnapshot {
    val settings: Settings

    data class Disabled(
        override val settings: Settings,
    ) : DesktopProxySnapshot

    data class Configured(
        override val settings: Settings,
        val endpoint: ProxyEndpoint,
    ) : DesktopProxySnapshot

    data class Invalid(
        override val settings: Settings,
        val message: String,
    ) : DesktopProxySnapshot
}

private val desktopProxySnapshotLock = Any()
private var desktopProxySnapshot: DesktopProxySnapshot? = null

internal actual fun configuredDesktopProxy(): ProxyEndpoint? {
    val settings = Settings.shared
    val snapshot =
        synchronized(desktopProxySnapshotLock) {
            desktopProxySnapshot?.takeIf { it.settings === settings }
                ?: readDesktopProxySnapshot(settings).also { desktopProxySnapshot = it }
        }
    return when (snapshot) {
        is DesktopProxySnapshot.Disabled -> null
        is DesktopProxySnapshot.Configured -> snapshot.endpoint
        is DesktopProxySnapshot.Invalid -> throw IOException(snapshot.message)
    }
}

private fun readDesktopProxySnapshot(settings: Settings): DesktopProxySnapshot {
    if (!settings.desktopProxyEnabled) return DesktopProxySnapshot.Disabled(settings)
    if (settings.desktopProxyType == DesktopProxyType.HTTPS) {
        return invalidDesktopProxySnapshot(settings, "HTTPS proxies are not supported")
    }
    val host =
        parseDesktopProxyHost(settings.desktopProxyHost)
            ?: return invalidDesktopProxySnapshot(settings, "Invalid host")
    val port =
        settings.desktopProxyPort
            .trim()
            .toIntOrNull()
            ?.takeIf { it in 1..65535 }
            ?: return invalidDesktopProxySnapshot(settings, "Invalid port")
    val type = settings.desktopProxyType
    val scheme = if (type == DesktopProxyType.SOCKS5) "socks5" else "http"
    val username = settings.desktopProxyUsername.takeIf { type == DesktopProxyType.HTTP && it.isNotBlank() }
    val password = if (username != null) settings.desktopProxyPassword else null
    val endpoint = ProxyEndpoint(scheme, host, port, username, password)
    return DesktopProxySnapshot.Configured(settings, endpoint)
}

private fun invalidDesktopProxySnapshot(
    settings: Settings,
    message: String,
): DesktopProxySnapshot.Invalid {
    Logger.w("HttpClientProvider", "Desktop proxy settings rejected: $message")
    return DesktopProxySnapshot.Invalid(settings, "Desktop proxy settings rejected: $message")
}

private fun parseDesktopProxyHost(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty() || value.length > 253) return null
    val bracketed = value.startsWith("[") && value.endsWith("]")
    val host = if (bracketed) value.substring(1, value.length - 1) else value
    if (host.isEmpty() || host.length > 253) return null
    if (host.any { it.isWhitespace() || it.isISOControl() || it in "/\\?#@[]" }) return null
    if (bracketed) return host.takeIf(::isIpv6LiteralHost)
    if (host.contains(':')) return host.takeIf(::isIpv6LiteralHost)
    if (host == "." || host.startsWith(".") || host.contains("..")) return null
    return host
}

internal actual fun platformTrustManager(): X509TrustManager? = WindowsTrustStore.trustManager

internal actual fun systemProxyAuthenticator(): Authenticator = if (OsUtil.isWindows) WindowsProxyAuthenticator else Authenticator.NONE
