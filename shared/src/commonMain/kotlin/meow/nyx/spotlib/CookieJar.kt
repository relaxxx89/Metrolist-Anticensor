package meow.nyx.spotlib

import com.metrolist.shared.network.TextResponse
import com.metrolist.shared.network.bodyAsTextLimited
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.statement.HttpStatement
import io.ktor.http.HttpHeaders
import io.ktor.http.Url

class SpotifyCookieJar {
    data class Cookie(
        val name: String,
        val value: String,
        val domain: String,
        val path: String,
    )

    private val cookies = mutableMapOf<CookieKey, Cookie>()
    private val cookieExemptHosts = setOf("api-partner.spotify.com", "clienttoken.spotify.com")

    fun requestCookies(url: Url): String? {
        if (url.host in cookieExemptHosts) return null
        val matching = matchingCookies(url)
        if (matching.isEmpty()) return null
        return matching.joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun cookieValue(
        url: Url,
        name: String,
    ): String? = matchingCookies(url).firstOrNull { it.name == name }?.value

    fun capture(
        url: Url,
        setCookieHeaders: List<String>,
    ) {
        for (raw in setCookieHeaders) {
            val parts = raw.split(';')
            val pair = parts.firstOrNull()?.trim().orEmpty()
            val separator = pair.indexOf('=')
            if (separator <= 0) continue
            val name = pair.substring(0, separator).trim()
            val value = pair.substring(separator + 1).trim()
            if (name.isEmpty()) continue
            var domain = url.host
            var path = "/"
            var expired = false
            for (attribute in parts.drop(1)) {
                val trimmed = attribute.trim()
                val attributeName = trimmed.substringBefore('=').trim().lowercase()
                val attributeValue = trimmed.substringAfter('=', "").trim()
                when (attributeName) {
                    "domain" -> if (attributeValue.isNotEmpty()) domain = attributeValue
                    "path" -> if (attributeValue.isNotEmpty()) path = attributeValue
                    "max-age" -> if (attributeValue.toLongOrNull()?.let { it <= 0L } == true) expired = true
                }
            }
            if (!hostMatches(url.host, domain)) continue
            val normalizedPath = if (path.startsWith("/")) path else "/$path"
            if (expired) {
                cookies.remove(CookieKey(normalizeDomain(domain), normalizedPath, name))
            } else {
                put(Cookie(name, value, normalizeDomain(domain), normalizedPath))
            }
        }
    }

    fun store(
        url: Url,
        name: String,
        value: String,
    ) {
        put(Cookie(name, value, normalizeDomain(url.host), "/"))
    }

    fun all(): List<Cookie> = cookies.values.toList()

    fun clear() = cookies.clear()

    private fun put(cookie: Cookie) {
        cookies[CookieKey(cookie.domain, cookie.path, cookie.name)] = cookie
    }

    private fun matchingCookies(url: Url): List<Cookie> {
        val path = url.encodedPath.ifEmpty { "/" }
        return cookies.values.filter { hostMatches(url.host, it.domain) && pathMatches(path, it.path) }
    }

    private fun hostMatches(
        host: String,
        domain: String,
    ): Boolean {
        val normalizedHost = host.lowercase()
        val normalizedDomain = normalizeDomain(domain)
        return normalizedHost == normalizedDomain || normalizedHost.endsWith(".$normalizedDomain")
    }

    private fun normalizeDomain(domain: String): String = domain.trim().lowercase().removePrefix(".")

    private fun pathMatches(
        requestPath: String,
        cookiePath: String,
    ): Boolean = requestPath == cookiePath || requestPath.startsWith(cookiePath.trimEnd('/') + "/")

    private data class CookieKey(
        val domain: String,
        val path: String,
        val name: String,
    )
}

internal class ApiHttp(
    private val client: HttpClient,
    private val jar: SpotifyCookieJar,
) {
    suspend fun get(
        url: String,
        maxBytes: Int = 256 * 1024,
        block: HttpRequestBuilder.() -> Unit = {},
    ): TextResponse = send(client.prepareGet(url) { applyCommon(url, block) }, maxBytes)

    suspend fun post(
        url: String,
        maxBytes: Int = 256 * 1024,
        block: HttpRequestBuilder.() -> Unit = {},
    ): TextResponse = send(client.preparePost(url) { applyCommon(url, block) }, maxBytes)

    private fun HttpRequestBuilder.applyCommon(
        url: String,
        block: HttpRequestBuilder.() -> Unit,
    ) {
        jar.requestCookies(Url(url))?.let { header(HttpHeaders.Cookie, it) }
        block()
    }

    private suspend fun send(
        statement: HttpStatement,
        maxBytes: Int,
    ): TextResponse =
        statement.execute { response ->
            response.headers.getAll(HttpHeaders.SetCookie)?.let { jar.capture(response.call.request.url, it) }
            val request = response.call.request
            Log.info("${request.method.value} ${request.url.host}${request.url.encodedPath} -> ${response.status.value}")
            TextResponse(response.status, response.headers, response.bodyAsTextLimited(maxBytes))
        }
}
