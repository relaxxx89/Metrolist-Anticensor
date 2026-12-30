/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * Uncensor catalog data adapted from FckCensorData and Volna Uncensored Data.
 */

package com.metrolist.shared.uncensor

import androidx.compose.runtime.snapshotFlow
import com.metrolist.shared.network.bodyAsTextLimited
import com.metrolist.shared.network.createHttpClient
import com.metrolist.shared.settings.Settings
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

object UncensorCatalog {
    private const val MAX_BYTES = 8_000_000

    private val trackLink = Regex("""<a href="https://music\.yandex\.ru/track/\d+">(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val artistLink = Regex("""<a href="https://music\.yandex\.ru/artist/\d+">(.*?)</a>""", RegexOption.DOT_MATCHES_ALL)
    private val pipeTrackLink = Regex("""\[([^\]]+)\]\(https://music\.yandex\.ru/track/\d+\)""")
    private val pipeArtistLink = Regex("""\[([^\]]+)\]\(https://music\.yandex\.ru/artist/\d+\)""")
    private val htmlTags = Regex("""<[^>]+>""")
    private val markdownEscapes = Regex("""\\([\\`*_{}\[\]()#+\-.!])""")
    private val headings = Regex("(?m)^## +")
    private val json = Json { ignoreUnknownKeys = true }
    private val client: HttpClient by lazy { createHttpClient() }

    private val baseSources =
        listOf(
            "https://raw.githubusercontent.com/Hazzz895/FckCensorData/main/README.md" to ::parseHtmlReadme,
            "https://raw.githubusercontent.com/fcensor-data/FkCensorData/main/README.md" to ::parsePipeReadme,
            "https://raw.githubusercontent.com/fcensor-data/FkCensorData/main/list_v2.json" to ::parseListV2,
            "https://raw.githubusercontent.com/Kamilhik/Volna-Uncensored-Data/main/catalog.json" to ::parseCatalog,
            "https://raw.githubusercontent.com/Mag1c3R/Yandex-Music-UnCensored-Data/main/extra.json" to ::parseListV2,
        )

    private val extraSources =
        listOf(
            "https://raw.githubusercontent.com/ItIsJameSSS/jverse/main/list_v2.json" to ::parseListV2,
            "https://raw.githubusercontent.com/Kajitsy/FckCensorData/main/list_v2.json" to ::parseListV2,
            "https://raw.githubusercontent.com/yumshanova/FckCensorData/main/list_v2.json" to ::parseListV2,
            "https://raw.githubusercontent.com/wemkk1/SpotifyLibertyDB/main/list.json" to ::parseSpotify,
            "https://raw.githubusercontent.com/Yunex-data/Yunex_data03/main/catalog.json" to ::parseCatalog,
        )

    private val refreshLock = Mutex()

    // Toggling the optional sources never invalidates or refetches the base.
    fun start(
        scope: CoroutineScope,
        onError: (Exception) -> Unit,
    ) {
        val settings = Settings.shared
        for (extra in listOf(false, true)) {
            scope.launch(Dispatchers.IO) {
                snapshotFlow { settings.localUncensorEnabled && (!extra || settings.localUncensorExtended) }
                    .collectLatest { enabled ->
                        if (!enabled) return@collectLatest
                        while (true) {
                            try {
                                refreshGroup(settings, ::fetchCatalog, extra)
                                delay(6.hours)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                onError(error)
                                delay(15.minutes)
                            }
                        }
                    }
            }
        }
    }

    suspend fun refresh(settings: Settings = Settings.shared) {
        refresh(settings) { url -> fetchCatalog(url) }
    }

    internal suspend fun refresh(
        settings: Settings,
        fetch: suspend (String) -> String?,
    ) {
        withContext(Dispatchers.IO) {
            var failure: Exception? = null
            for (extra in listOf(false, true)) {
                try {
                    refreshGroup(settings, fetch, extra)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    failure = error
                }
            }
            failure?.let { throw it }
        }
    }

    private suspend fun refreshGroup(
        settings: Settings,
        fetch: suspend (String) -> String?,
        extra: Boolean,
    ) = refreshLock.withLock {
        val result = mutableSetOf<String>()
        var lastError: Exception? = null
        for ((url, parser) in if (extra) extraSources else baseSources) {
            currentCoroutineContext().ensureActive()
            if (!settings.localUncensorEnabled || (extra && !settings.localUncensorExtended)) return@withLock
            try {
                val body = fetch(url) ?: error("Catalog request failed: $url")
                val parsed = parser(body)
                check(parsed.isNotEmpty()) { "Empty catalog: $url" }
                result.addAll(parsed)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                lastError = error
            }
        }
        currentCoroutineContext().ensureActive()
        // Only a complete refresh can remove old rows. A failed mirror must not shrink the cache.
        if (lastError != null) {
            val previous = if (extra) settings.localUncensorExtraCatalog else settings.localUncensorBaseCatalog
            previous.lineSequence().filter(String::isNotBlank).toCollection(result)
        }
        if (result.isNotEmpty()) {
            val text = result.sorted().joinToString("\n")
            if (extra) settings.localUncensorExtraCatalog = text else settings.localUncensorBaseCatalog = text
        }
        lastError?.let { throw it }
    }

    private suspend fun fetchCatalog(url: String): String {
        val body =
            client.prepareGet(url).execute { response ->
                check(response.status.isSuccess()) { "HTTP ${response.status.value} for $url" }
                response.bodyAsTextLimited(MAX_BYTES)
            }
        return checkNotNull(body) { "Catalog response is too large: $url" }
    }

    // Ignore Spotify audio links and verification details; only index recording metadata.
    @Serializable
    private data class SpotifyIndex(
        val tracks: Map<String, SpotifyTrack>,
    )

    @Serializable
    private data class SpotifyTrack(
        val title: String = "",
        val artists: List<String> = emptyList(),
        val version: String? = null,
    )

    internal fun parseSpotify(jsonText: String): Set<String> =
        json.decodeFromString<SpotifyIndex>(jsonText).tracks.values.mapNotNullTo(mutableSetOf()) { track ->
            val artists =
                track.artists
                    .map(String::trim)
                    .filter(String::isNotBlank)
                    .joinToString(";")
            val title = track.title.trim()
            if (artists.isEmpty() || title.isEmpty()) return@mapNotNullTo null
            val version = track.version?.trim()
            if (version.isNullOrEmpty() || version.equals("Оригинал", ignoreCase = true) || title.contains(version, ignoreCase = true)) {
                "$artists\t$title"
            } else {
                "$artists\t$title ($version)"
            }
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
