/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.network

import okhttp3.Credentials
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnvProxySelectorTest {
    private fun assertProxy(
        proxy: Proxy?,
        type: Proxy.Type,
        host: String,
        port: Int,
    ) {
        assertNotNull(proxy)
        assertEquals(type, proxy.type())
        val address = proxy.address() as InetSocketAddress
        assertEquals(host, address.hostString)
        assertEquals(port, address.port)
    }

    @Test
    fun parseProxyUrlReadsHttpAndSocksValuesAndRejectsHttpsProxies() {
        assertProxy(parseProxyUrl("http://127.0.0.1:2080"), Proxy.Type.HTTP, "127.0.0.1", 2080)
        assertProxy(parseProxyUrl("http://proxy.example"), Proxy.Type.HTTP, "proxy.example", 80)
        assertProxy(parseProxyUrl("socks5://127.0.0.1:1080"), Proxy.Type.SOCKS, "127.0.0.1", 1080)
        assertProxy(parseProxyUrl("socks5h://127.0.0.1:1080"), Proxy.Type.SOCKS, "127.0.0.1", 1080)
        assertProxy(parseProxyUrl("socks://proxy.example"), Proxy.Type.SOCKS, "proxy.example", 1080)
        assertNull(parseProxyUrl("https://user:pass@proxy.example"))
        assertNull(parseProxyUrl("https://proxy.example:8443"))
        assertNull(parseProxyEndpoint("https://user:pass@proxy.example:8443"))
    }

    @Test
    fun parseProxyEndpointReadsAndDecodesUserinfo() {
        val endpoint = assertNotNull(parseProxyEndpoint("http://user:p%40ss@proxy.example:8080"))
        assertEquals("user", endpoint.username)
        assertEquals("p@ss", endpoint.password)
        assertEquals(Credentials.basic("user", "p@ss"), endpoint.basicAuthorization)
        assertEquals("http://proxy.example:8080", endpoint.url())
        assertEquals("http://user:p%40ss@proxy.example:8080", endpoint.url(includeCredentials = true))
        assertNull(parseProxyEndpoint("socks5h://[::1]:1080")?.username)
    }

    @Test
    fun parseProxyUrlRejectsBlankUnsupportedAndHostlessValues() {
        assertNull(parseProxyUrl(null))
        assertNull(parseProxyUrl(""))
        assertNull(parseProxyUrl("   "))
        assertNull(parseProxyUrl("not a url"))
        assertNull(parseProxyUrl("http://"))
        assertNull(parseProxyUrl("proxy.example:8080"))
        assertNull(parseProxyUrl("ftp://proxy.example:21"))
        assertNull(parseProxyUrl("http://proxy.example:99999"))
    }

    @Test
    fun httpsPrefersHttpsProxyOverAllProxy() {
        val delegate = RecordingSelector()
        val selector =
            EnvProxySelector(
                mapOf(
                    "HTTPS_PROXY" to "http://https-proxy.example:8443",
                    "ALL_PROXY" to "socks5://127.0.0.1:1080",
                ),
                delegate,
            )
        val proxies = selector.select(URI("https://music.youtube.com/"))
        assertEquals(1, proxies.size)
        assertProxy(proxies.single(), Proxy.Type.HTTP, "https-proxy.example", 8443)
        assertTrue(delegate.selected.isEmpty())
    }

    @Test
    fun httpsProxyEndpointIsIgnoredInsteadOfDowngradedToPlainHttp() {
        val uri = URI("https://example.com/")
        val onlyHttps = EnvProxySelector(mapOf("HTTPS_PROXY" to "https://user:pass@proxy.example:8443"), null)
        assertEquals(listOf(Proxy.NO_PROXY), onlyHttps.select(uri))
        val env = mapOf("HTTPS_PROXY" to "https://user:pass@proxy.example:8443")
        assertTrue(envProxyEndpoints(env).isEmpty())
        val options = mutableMapOf<String, String>()
        applyEnvProxyOptions(options, "https://example.com/stream", env)
        assertTrue(options.isEmpty())

        val fallback =
            EnvProxySelector(
                mapOf(
                    "HTTPS_PROXY" to "https://user:pass@bad.example:8443",
                    "HTTP_PROXY" to "http://ok.example:8080",
                ),
                null,
            )
        assertProxy(fallback.select(uri).single(), Proxy.Type.HTTP, "ok.example", 8080)
    }

    @Test
    fun httpUsesHttpProxyAndIgnoresHttpsProxy() {
        val delegate = RecordingSelector()
        val selector =
            EnvProxySelector(
                mapOf(
                    "HTTP_PROXY" to "http://http-proxy.example:2080",
                    "HTTPS_PROXY" to "http://https-proxy.example:8443",
                ),
                delegate,
            )
        val proxies = selector.select(URI("http://music.youtube.com/"))
        assertEquals(1, proxies.size)
        assertProxy(proxies.single(), Proxy.Type.HTTP, "http-proxy.example", 2080)

        val onlyHttps = EnvProxySelector(mapOf("HTTPS_PROXY" to "http://https-proxy.example:8443"), delegate)
        val fallback = onlyHttps.select(URI("http://music.youtube.com/"))
        assertEquals(delegate.result, fallback)
        assertEquals(listOf<URI?>(URI("http://music.youtube.com/")), delegate.selected)
    }

    @Test
    fun lowercaseAndAllProxyFallbackApplyToBothSchemes() {
        val lowercase =
            EnvProxySelector(
                mapOf("https_proxy" to "http://lowercase.example:8443", "http_proxy" to "http://lowerhttp.example:2080"),
                null,
            )
        assertProxy(
            lowercase.select(URI("https://example.com/")).single(),
            Proxy.Type.HTTP,
            "lowercase.example",
            8443,
        )
        assertProxy(
            lowercase.select(URI("http://example.com/")).single(),
            Proxy.Type.HTTP,
            "lowerhttp.example",
            2080,
        )

        val all = EnvProxySelector(mapOf("ALL_PROXY" to "socks5://127.0.0.1:1080"), null)
        assertProxy(all.select(URI("https://example.com/")).single(), Proxy.Type.SOCKS, "127.0.0.1", 1080)
        assertProxy(all.select(URI("http://example.com/")).single(), Proxy.Type.SOCKS, "127.0.0.1", 1080)
    }

    @Test
    fun noProxyMatchesExactSuffixWildcardAndStripsPorts() {
        val delegate = RecordingSelector()
        val selector =
            EnvProxySelector(
                mapOf(
                    "HTTPS_PROXY" to "http://proxy.example:8080",
                    "NO_PROXY" to "localhost, .example.com, music.youtube.com:443",
                ),
                delegate,
            )
        for (host in listOf("localhost", "example.com", "sub.example.com", "music.youtube.com")) {
            assertEquals(delegate.result, selector.select(URI("https://$host/")), host)
        }
        assertEquals(4, delegate.selected.size)

        val proxy = selector.select(URI("https://notexample.com/")).single()
        assertProxy(proxy, Proxy.Type.HTTP, "proxy.example", 8080)

        val wildcard = EnvProxySelector(mapOf("HTTPS_PROXY" to "http://proxy.example:8080", "no_proxy" to "*"), delegate)
        assertEquals(delegate.result, wildcard.select(URI("https://music.youtube.com/")))
    }

    @Test
    fun noProxyHandlesIpv6BracketsAndWildcardSuffixes() {
        val delegate = RecordingSelector()
        val selector =
            EnvProxySelector(
                mapOf(
                    "HTTPS_PROXY" to "http://proxy.example:8080",
                    "NO_PROXY" to "[::1]:8443, *.wild.example, ::2",
                ),
                delegate,
            )
        assertEquals(delegate.result, selector.select(URI("https://[::1]/")))
        assertEquals(delegate.result, selector.select(URI("https://[::2]/")))
        assertEquals(delegate.result, selector.select(URI("https://wild.example/")))
        assertEquals(delegate.result, selector.select(URI("https://a.b.wild.example/")))
        assertProxy(selector.select(URI("https://notwild.example/")).single(), Proxy.Type.HTTP, "proxy.example", 8080)
    }

    @Test
    fun httpsFallsBackToHttpProxyAndAppliesUserinfoBasicAuth() {
        val selector =
            EnvProxySelector(
                mapOf("HTTP_PROXY" to "http://user:pass@proxy.example:2080", "HTTPS_PROXY" to "http://other.example:8443"),
                null,
            )
        val proxy = selector.select(URI("https://example.com/")).single()
        assertProxy(proxy, Proxy.Type.HTTP, "other.example", 8443)
        assertNull(selector.proxyAuthorization(proxy, "https"))

        val fallback =
            EnvProxySelector(
                mapOf("HTTP_PROXY" to "http://user:pass@proxy.example:2080"),
                null,
            )
        val fallbackProxy = fallback.select(URI("https://example.com/")).single()
        assertProxy(fallbackProxy, Proxy.Type.HTTP, "proxy.example", 2080)
        assertEquals(Credentials.basic("user", "pass"), fallback.proxyAuthorization(fallbackProxy, "https"))
        assertEquals(Credentials.basic("user", "pass"), fallback.proxyAuthorization(fallbackProxy, "http"))
    }

    @Test
    fun credentialsStaySeparatePerDestinationSchemeForSharedProxyHostPort() {
        val selector =
            EnvProxySelector(
                mapOf(
                    "HTTPS_PROXY" to "http://https-user:https-pass@proxy.example:8080",
                    "HTTP_PROXY" to "http://http-user:http-pass@proxy.example:8080",
                ),
                null,
            )
        val proxy = selector.select(URI("https://example.com/")).single()
        assertProxy(proxy, Proxy.Type.HTTP, "proxy.example", 8080)
        assertEquals(2, selector.endpoints.size)
        assertEquals(Credentials.basic("https-user", "https-pass"), selector.proxyAuthorization(proxy, "https"))
        assertEquals(Credentials.basic("http-user", "http-pass"), selector.proxyAuthorization(proxy, "http"))
        // Unknown or absent request schemes use the HTTP entry.
        assertEquals(Credentials.basic("http-user", "http-pass"), selector.proxyAuthorization(proxy, "ftp"))
        assertEquals(Credentials.basic("http-user", "http-pass"), selector.proxyAuthorization(proxy))
    }

    @Test
    fun ffmpegProxyOptionsFollowSchemePrecedenceAndNoProxy() {
        val env =
            mapOf(
                "HTTPS_PROXY" to "http://user:pass@https-proxy.example:8443",
                "HTTP_PROXY" to "http://http-proxy.example:2080",
                "NO_PROXY" to "localhost, .bypass.example",
            )
        val httpsOptions = mutableMapOf<String, String>()
        applyEnvProxyOptions(httpsOptions, "https://music.youtube.com/stream", env)
        assertEquals("http://user:pass@https-proxy.example:8443", httpsOptions["https_proxy"])
        assertEquals("http://user:pass@https-proxy.example:8443", httpsOptions["http_proxy"])

        val httpOptions = mutableMapOf<String, String>()
        applyEnvProxyOptions(httpOptions, "http://music.youtube.com/stream", env)
        assertEquals("http://http-proxy.example:2080", httpOptions["http_proxy"])
        assertNull(httpOptions["https_proxy"])

        val bypassed = mutableMapOf<String, String>()
        applyEnvProxyOptions(bypassed, "https://sub.bypass.example/stream", env)
        assertTrue(bypassed.isEmpty())

        val local = mutableMapOf<String, String>()
        applyEnvProxyOptions(local, "http://localhost:8080/stream", env)
        assertTrue(local.isEmpty())
    }

    @Test
    fun envProxyEndpointsListConfiguredHostsForMonitoring() {
        val endpoints =
            envProxyEndpoints(
                mapOf(
                    "HTTPS_PROXY" to "http://https-proxy.example:8443",
                    "ALL_PROXY" to "socks5h://127.0.0.1:1080",
                    "HTTP_PROXY" to "http://http-proxy.example:2080",
                ),
            )
        assertEquals(listOf("https-proxy.example", "127.0.0.1", "http-proxy.example"), endpoints.map { it.host })
    }

    @Test
    fun envAbsentDelegatesAndNullDelegateUsesDirect() {
        val delegate = RecordingSelector()
        val uri = URI("https://example.com/")
        val selector = EnvProxySelector(emptyMap(), delegate)
        assertEquals(delegate.result, selector.select(uri))
        assertEquals(listOf<URI?>(uri), delegate.selected)

        val direct = EnvProxySelector(emptyMap(), null)
        assertEquals(listOf(Proxy.NO_PROXY), direct.select(uri))
    }

    @Test
    fun explicitProxyPropertiesDisableEnvSelector() {
        val env = mapOf("HTTPS_PROXY" to "http://proxy.example:8080")
        assertNull(proxySelectorForEnv(env, explicitPropsSet = true, delegate = null))
        val selector = proxySelectorForEnv(env, explicitPropsSet = false, delegate = null)
        assertNotNull(selector)
        assertProxy(selector.select(URI("https://example.com/")).single(), Proxy.Type.HTTP, "proxy.example", 8080)
    }

    @Test
    fun sharedClientBoundsHandshakeAndIdleReads() {
        assertEquals(15_000, sharedOkHttpClient.connectTimeoutMillis)
        assertEquals(30_000, sharedOkHttpClient.readTimeoutMillis)
        assertEquals(30_000, sharedOkHttpClient.writeTimeoutMillis)
        assertEquals(0, sharedOkHttpClient.callTimeoutMillis)
    }

    private class RecordingSelector(
        val result: List<Proxy> = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("delegate.example", 3128))),
    ) : ProxySelector() {
        val selected = mutableListOf<URI?>()

        override fun select(uri: URI?): List<Proxy> {
            selected += uri
            return result
        }

        override fun connectFailed(
            uri: URI?,
            sa: SocketAddress?,
            ioe: IOException?,
        ) = Unit
    }
}
