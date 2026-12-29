/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * Uncensor catalog data adapted from FckCensorData and Volna Uncensored Data.
 */

package com.metrolist.shared.uncensor

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

object UncensorCatalog {
    private const val MAX_BYTES = 5_000_000

    private val trackLink = Regex("""<a href="https://music\.yandex\.ru/track/\d+">(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val artistLink = Regex("""<a href="https://music\.yandex\.ru/artist/\d+">(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val pipeTrackLink = Regex("""\[([^\]]+)\]\(https://music\.yandex\.ru/track/\d+\)""")
    private val pipeArtistLink = Regex("""\[([^\]]+)\]\(https://music\.yandex\.ru/artist/\d+\)""")
    private val htmlTags = Regex("""<[^>]+>""")
    private val markdownEscapes = Regex("""\\([\\`*_{}\[\]()#+\-.!])""")
    private val headings = Regex("(?m)^## +")
    private val json = Json { ignoreUnknownKeys = true }

    private val sources =
        listOf(
            "https://raw.githubusercontent.com/Hazzz895/FckCensorData/main/README.md" to ::parseHtmlReadme,
            "https://raw.githubusercontent.com/fcensor-data/FkCensorData/main/README.md" to ::parsePipeReadme,
            "https://raw.githubusercontent.com/fcensor-data/FkCensorData/main/list_v2.json" to ::parseListV2,
            "https://raw.githubusercontent.com/Kamilhik/Volna-Uncensored-Data/main/catalog.json" to ::parseCatalog,
            "https://raw.githubusercontent.com/Mag1c3R/Yandex-Music-UnCensored-Data/main/extra.json" to ::parseListV2,
        )

    fun fetch(
        client: OkHttpClient,
        maxBytes: Int = MAX_BYTES,
    ): Set<String> {
        var result = emptySet<String>()
        var lastError: Exception? = null
        for ((url, parser) in sources) {
            try {
                val request = Request.Builder().url(url).build()
                client.newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "HTTP ${response.code} for $url" }
                    val body = response.body.byteStream().readNBytes(maxBytes + 1)
                    check(body.size <= maxBytes) { "Catalog response is too large: $url" }
                    val parsed = parser(body.decodeToString())
                    if (parsed.isNotEmpty()) result = result + parsed
                }
            } catch (error: Exception) {
                lastError = error
            }
        }
        check(result.isNotEmpty()) { lastError?.message ?: "No uncensor catalog sources available" }
        return result
    }

    internal fun parseHtmlReadme(markdown: String): Set<String> {
        val section = headings.split(markdown, limit = 3).getOrNull(1) ?: return emptySet()
        if (!section.contains("</table>")) return emptySet()

        fun text(link: MatchResult): String = decode(link.groupValues[1])

        return section
            .splitToSequence("<tr>")
            .drop(1)
            .mapNotNull { row ->
                val title = trackLink.find(row)?.let(::text)?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val artists =
                    artistLink
                        .findAll(row)
                        .map(::text)
                        .filter(String::isNotBlank)
                        .joinToString(";")
                if (artists.isEmpty()) null else "$artists\t$title"
            }.toSet()
    }

    internal fun parsePipeReadme(markdown: String): Set<String> =
        markdown
            .lineSequence()
            .mapNotNull { line ->
                val trimmed = line.trim()
                if (!trimmed.startsWith("|")) return@mapNotNull null
                val cells = trimmed.removeSurrounding("|").split('|').map(String::trim)
                if (cells.size < 3) return@mapNotNull null
                val title =
                    pipeTrackLink
                        .find(cells[1])
                        ?.groupValues
                        ?.get(1)
                        ?.let(::decode)
                        ?.takeIf(String::isNotBlank)
                        ?: return@mapNotNull null
                val linkedArtists =
                    pipeArtistLink
                        .findAll(cells[2])
                        .map { decode(it.groupValues[1]) }
                        .filter(String::isNotBlank)
                        .toList()
                val artists =
                    if (linkedArtists.isNotEmpty()) {
                        linkedArtists.joinToString(";")
                    } else {
                        decode(cells[2].replace(htmlTags, " ").replace(Regex("""\s+"""), " "))
                    }
                if (artists.isBlank()) null else "$artists\t$title"
            }.toSet()

    internal fun parseCatalog(jsonText: String): Set<String> {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val tracks = root["tracks"]?.jsonArray ?: return emptySet()
        return tracks
            .mapNotNull { element ->
                val item = element as? JsonObject ?: return@mapNotNull null
                val title = item.string("title") ?: return@mapNotNull null
                val artists = item.string("artists") ?: return@mapNotNull null
                if (title.isBlank() || artists.isBlank()) null else "$artists\t$title"
            }.toSet()
    }

    internal fun parseListV2(jsonText: String): Set<String> {
        val root = json.parseToJsonElement(jsonText).jsonObject
        val sources = root["sources"]?.jsonArray ?: return emptySet()
        val result = linkedSetOf<String>()
        for (sourceElement in sources) {
            val source = sourceElement as? JsonObject ?: continue
            val tracks = source["tracks"] as? JsonObject ?: continue
            for ((_, trackElement) in tracks) {
                val item = trackElement as? JsonObject ?: continue
                val title = item.string("title") ?: continue
                val artists =
                    (item["artists"] as? JsonArray)
                        ?.mapNotNull { artistElement ->
                            (artistElement as? JsonObject)?.string("name")
                        }.orEmpty()
                        .filter(String::isNotBlank)
                if (title.isNotBlank() && artists.isNotEmpty()) {
                    result += artists.joinToString(";") + "\t" + title
                }
            }
        }
        return result
    }

    private fun JsonObject.string(name: String): String? = this[name]?.jsonPrimitive?.contentOrNull?.trim()

    private fun decode(value: String): String =
        value
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace('\t', ' ')
            .replace(markdownEscapes, "$1")
            .trim()
}
