package com.metrolist.shared.network

import com.metrolist.shared.constants.DesktopProxyType
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.OsUtil
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.OkHttpClient
import java.net.InetSocketAddress
import java.net.Proxy
import javax.net.ssl.X509TrustManager

internal actual fun apiOkHttpClient(): OkHttpClient = desktopOkHttpClient

/** Proxy-aware client shared by desktop API, download, artwork and update requests. Proxy changes apply after restart. */
val desktopOkHttpClient: OkHttpClient by lazy {
    (desktopProxyClient() ?: sharedOkHttpClient).let { client ->
        if (OsUtil.isWindows) client.withYouTubeTimeoutRecovery() else client
    }
}

private fun desktopProxyClient(): OkHttpClient? {
    val settings = Settings.shared
    if (!settings.desktopProxyEnabled) return null
    val host = settings.desktopProxyHost.trim()
    val port =
        settings.desktopProxyPort
            .trim()
            .toIntOrNull()
            ?.takeIf { it in 1..65535 } ?: return null
    if (host.isEmpty()) return null
    val type =
        when (settings.desktopProxyType) {
            DesktopProxyType.HTTPS -> {
                // OkHttp's HTTP proxy transport is plaintext; never downgrade an HTTPS proxy silently.
                Logger.w("HttpClientProvider", "Ignoring unsupported desktop HTTPS proxy at $host:$port")
                return null
            }

            DesktopProxyType.SOCKS5 -> {
                Proxy.Type.SOCKS
            }

            DesktopProxyType.HTTP -> {
                Proxy.Type.HTTP
            }
        }
    val proxy = Proxy(type, InetSocketAddress.createUnresolved(host, port))
    val username = settings.desktopProxyUsername
    val password = settings.desktopProxyPassword
    val authenticator =
        if (username.isNotBlank() && type == Proxy.Type.HTTP) {
            BasicProxyAuthenticator(Credentials.basic(username, password), systemProxyAuthenticator())
        } else {
            systemProxyAuthenticator()
        }
    return sharedOkHttpClient
        .newBuilder()
        .proxy(proxy)
        .proxyAuthenticator(authenticator)
        .build()
}

internal actual fun platformTrustManager(): X509TrustManager? = WindowsTrustStore.trustManager

internal actual fun systemProxyAuthenticator(): Authenticator = if (OsUtil.isWindows) WindowsProxyAuthenticator else Authenticator.NONE
