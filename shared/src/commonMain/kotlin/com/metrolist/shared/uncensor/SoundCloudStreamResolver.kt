/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * SoundCloud session and candidate ranking adapted from spicetify-uncensor
 * (MIT, see shared/src/commonMain/composeResources/files/licenses/spicetify-uncensor/LICENSE.txt).
 */

package com.metrolist.shared.uncensor

import com.metrolist.shared.model.SongItem
import com.metrolist.shared.network.bodyAsTextLimited
import com.metrolist.shared.network.createHttpClient
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.getSystemLanguage
import com.metrolist.shared.youtube.playback.PlaybackResource
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.utils.io.cancel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

data class ResolvedSoundCloudTrack(
    val streamUrl: String,
    val mimeType: String?,
    val headers: Map<String, String>,
    val trackId: Long?,
    val title: String,
    val artist: String?,
    val durationSeconds: Long?,
    val contentLengthBytes: Long?,
    val isHls: Boolean,
    val fetchedAtMs: Long = 0L,
)

object SoundCloudStreamResolver {
    const val PROFILE_ID = "soundcloud-uncensor"
    const val HLS_MIME = "application/vnd.apple.mpegurl"

    private const val TAG = "SoundCloudStreamResolver"
    private const val API_URL = "https://api-v2.soundcloud.com"
    private const val SITE_URL = "https://soundcloud.com"
    private const val USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val MAX_JSON_BYTES = 5_000_000
    private const val MAX_DOWNLOAD_BYTES = 512L * 1024L * 1024L
    private const val DEFAULT_TIMEOUT_MS = 20_000L
    private const val DOWNLOAD_REQUEST_TIMEOUT_MS = 600_000L
    private const val DOWNLOAD_CONNECT_TIMEOUT_MS = 30_000L
    private const val MAX_CACHE_ENTRIES = 256
    private val sessionTtlMs = 6.hours.inWholeMilliseconds
    private val resolveTtlMs = 4.minutes.inWholeMilliseconds
    private val failureTtlMs = 15.minutes.inWholeMilliseconds
    private val json = Json { ignoreUnknownKeys = true }
    private val client: HttpClient by lazy { createHttpClient() }

    private data class Session(
        val clientId: String,
        val appVersion: String?,
        val fetchedAtMs: Long,
    ) {
        fun isFresh(nowMs: Long = Clock.System.now().toEpochMilliseconds()): Boolean = fetchedAtMs > 0 && nowMs - fetchedAtMs < sessionTtlMs
    }

    private class AuthException(
        message: String,
    ) : Exception(message)

    private class SoundCloudException(
        message: String,
    ) : Exception(message)

    @Serializable
    private data class ScSearchResponse(
        val collection: List<ScTrack> = emptyList(),
    )

    @Serializable
    private data class ScUser(
        val username: String? = null,
    )

    @Serializable
    private data class ScPublisherMetadata(
        val artist: String? = null,
    )

    @Serializable
    private data class ScFormat(
        val protocol: String? = null,
        val mime_type: String? = null,
    )

    @Serializable
    private data class ScTranscoding(
        val url: String = "",
        val preset: String? = null,
        val snipped: Boolean = false,
        val format: ScFormat? = null,
    )

    @Serializable
    private data class ScMedia(
        val transcodings: List<ScTranscoding> = emptyList(),
    )

    @Serializable
    private data class ScTrack(
        val id: Long? = null,
        val title: String? = null,
        val user: ScUser? = null,
        val publisher_metadata: ScPublisherMetadata? = null,
        val duration: Long? = null,
        val full_duration: Long? = null,
        val permalink_url: String? = null,
        val playback_count: Long? = null,
        val likes_count: Long? = null,
        val policy: String? = null,
        val track_authorization: String? = null,
        val media: ScMedia = ScMedia(),
    ) {
        val durationMs: Long? get() = duration?.takeIf { it > 0 } ?: full_duration?.takeIf { it > 0 }
    }

    @Serializable
    private data class ScStreamResponse(
        val url: String = "",
    )

    private data class ResolvedTrack(
        val track: ScTrack,
        val transcoding: ScTranscoding,
        val streamUrl: String,
    )

    private data class HttpResult(
        val code: Int,
        val body: String,
        val contentRange: String? = null,
        val contentLength: Long? = null,
    )

    private data class CachedResolve(
        val resolved: ResolvedTrack,
        val contentLengthBytes: Long?,
        val fetchedAtMs: Long,
    )

    private val sessionLock = Mutex()
    private val cacheLock = Mutex()
    private var session: Session? = null
    private val resolveCache = mutableMapOf<String, CachedResolve>()
    private val failureCache = mutableMapOf<String, Long>()

    private sealed interface CachedLookup {
        data class Hit(
            val value: CachedResolve,
        ) : CachedLookup

        data object Cooldown : CachedLookup

        data object Miss : CachedLookup
    }

    /**
     * Resolves the best uncensored SoundCloud recording for [song] within [timeoutMs].
     * Results, including the probed content length, are cached for four minutes.
     */
    suspend fun resolve(
        song: SongItem,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): ResolvedSoundCloudTrack? {
        val cached =
            try {
                withTimeoutOrNull(timeoutMs) { resolveCached(song) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w(TAG, "Could not resolve a SoundCloud stream for ${song.title}", error)
                markResolveFailure(song)
                return null
            }
        if (cached == null) {
            markResolveFailure(song)
            return null
        }
        val resolved = cached.resolved
        val hls = isHls(resolved)
        return ResolvedSoundCloudTrack(
            streamUrl = resolved.streamUrl,
            mimeType = if (hls) HLS_MIME else transcodingMime(resolved.transcoding),
            headers = mediaHeaders(),
            trackId = resolved.track.id,
            title = resolved.track.title.orEmpty(),
            artist = resolved.track.publisher_metadata?.artist ?: resolved.track.user?.username,
            durationSeconds = resolved.track.durationMs?.div(1000),
            contentLengthBytes = cached.contentLengthBytes,
            isHls = hls,
            fetchedAtMs = cached.fetchedAtMs,
        )
    }

    /**
     * Downloads a progressive SoundCloud recording in chunks. Returns false when only an HLS
     * transcoding is available, the response is too large, or the request is not successful.
     */
    suspend fun downloadProgressive(
        song: SongItem,
        writeBytes: suspend (ByteArray) -> Unit,
    ): Boolean {
        val resolved = resolve(song) ?: return false
        if (resolved.isHls || resolved.mimeType.orEmpty().contains("mpegurl", ignoreCase = true)) return false
        val expectedLen = resolved.contentLengthBytes
        if (expectedLen != null && expectedLen > MAX_DOWNLOAD_BYTES) return false
        return client
            .prepareGet(resolved.streamUrl) {
                resolved.headers.forEach { (name, value) -> header(name, value) }
                // Track downloads can outlast the client's 30 s default request timeout.
                timeout {
                    requestTimeoutMillis = DOWNLOAD_REQUEST_TIMEOUT_MS
                    connectTimeoutMillis = DOWNLOAD_CONNECT_TIMEOUT_MS
                    socketTimeoutMillis = DOWNLOAD_REQUEST_TIMEOUT_MS
                }
            }.execute { response ->
                if (response.status.value !in 200..299) return@execute false
                val contentType = response.headers[HttpHeaders.ContentType]
                if (isHtmlContentType(contentType)) return@execute false
                val contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (contentLength != null && contentLength > MAX_DOWNLOAD_BYTES) return@execute false
                val channel = response.bodyAsChannel()
                try {
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = channel.readAvailable(buffer, 0, buffer.size)
                        if (count < 0) break
                        if (count == 0) continue
                        total += count
                        if (total > MAX_DOWNLOAD_BYTES) return@execute false
                        writeBytes(if (count == buffer.size) buffer.copyOf() else buffer.copyOf(count))
                    }
                    validateDownloaded(expectedLen ?: contentLength, total, contentType)
                } finally {
                    channel.cancel(null)
                }
            }
    }

    /**
     * Streams the best uncensored SoundCloud recording in place. The resource is valid for four
     * minutes so the preloaded next track and the actual play share one signed URL.
     */
    suspend fun streamResource(song: SongItem): PlaybackResource? {
        val resolved = resolve(song) ?: return null
        return PlaybackResource(
            videoId = song.id,
            url = resolved.streamUrl,
            headers = resolved.headers,
            loudnessDb = null,
            expiresAt = cacheExpiresAt(resolved.fetchedAtMs),
            perceptualLoudnessDb = null,
            loudnessIdentity = resolved.trackId?.let { "track:$it" },
            contentLengthBytes = resolved.contentLengthBytes,
            mimeType = resolved.mimeType,
            durationSeconds = song.duration ?: resolved.durationSeconds,
            clientName = "soundcloud",
            profileId = PROFILE_ID,
            requireBoundedRange = false,
        )
    }

    internal fun cacheExpiresAt(fetchedAtMs: Long): Instant = Instant.fromEpochMilliseconds(fetchedAtMs + resolveTtlMs)

    private fun cacheKey(song: SongItem): String = "${song.id}\n${song.duration}"

    private suspend fun markResolveFailure(song: SongItem) {
        val now = Clock.System.now().toEpochMilliseconds()
        val key = cacheKey(song)
        cacheLock.withLock {
            val existing = failureCache[key]
            // Keep the original failure timestamp so repeated lookups cannot extend the cooldown.
            if (existing == null || now - existing >= failureTtlMs) {
                failureCache[key] = now
            }
            failureCache.entries.removeAll { (_, failedAt) -> now - failedAt >= failureTtlMs }
            while (failureCache.size > MAX_CACHE_ENTRIES) {
                val oldest = failureCache.minByOrNull { it.value }?.key ?: break
                failureCache.remove(oldest)
            }
        }
    }

    private suspend fun resolveCached(song: SongItem): CachedResolve? {
        val key = cacheKey(song)
        val now = Clock.System.now().toEpochMilliseconds()
        val lookup =
            cacheLock.withLock {
                val existing = resolveCache[key]?.takeIf { now - it.fetchedAtMs < resolveTtlMs }
                if (existing != null) {
                    CachedLookup.Hit(existing)
                } else {
                    resolveCache.remove(key)
                    val failedAt = failureCache[key]
                    if (failedAt != null && now - failedAt < failureTtlMs) {
                        CachedLookup.Cooldown
                    } else {
                        failureCache.remove(key)
                        CachedLookup.Miss
                    }
                }
            }
        when (lookup) {
            is CachedLookup.Hit -> return lookup.value
            CachedLookup.Cooldown -> return null
            CachedLookup.Miss -> Unit
        }
        val resolved = resolveTrackForSong(song)
        if (resolved == null) {
            markResolveFailure(song)
            return null
        }
        val contentLength =
            if (isHls(resolved)) {
                null
            } else {
                try {
                    probeContentLength(resolved.streamUrl)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
            }
        val cached = CachedResolve(resolved, contentLength, Clock.System.now().toEpochMilliseconds())
        cacheLock.withLock {
            failureCache.remove(key)
            resolveCache[key] = cached
            while (resolveCache.size > MAX_CACHE_ENTRIES) {
                val oldest = resolveCache.minByOrNull { it.value.fetchedAtMs }?.key ?: break
                resolveCache.remove(oldest)
            }
        }
        return cached
    }

    private suspend fun probeContentLength(url: String): Long? {
        val head =
            try {
                request(url, headers = mediaHeaders(), method = HttpMethod.Head, readBody = false)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        head
            ?.takeIf { it.code in 200..299 }
            ?.contentLength
            ?.takeIf { it > 0 }
            ?.let { return it }
        val ranged =
            try {
                request(url, headers = mediaHeaders() + ("Range" to "bytes=0-0"), readBody = false)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return null
            }
        if (ranged.code !in 200..299) return null
        val total = ranged.contentRange?.substringAfterLast('/')?.toLongOrNull()
        return total?.takeIf { it > 0 } ?: ranged.contentLength?.takeIf { it > 0 }
    }

    private suspend fun resolveTrackForSong(song: SongItem): ResolvedTrack? {
        val artist = (song.canonicalArtists ?: song.artists).joinToString(", ") { it.name.trim() }.trim()
        val title = (song.canonicalTitle ?: song.title).trim()
        val primaryQuery = if (artist.isBlank()) title else "$artist - $title"
        val triedIds = mutableSetOf<Long?>()

        suspend fun tryCandidates(candidates: List<ScTrack>): ResolvedTrack? {
            for (track in candidates) {
                if (track.id != null && !triedIds.add(track.id)) continue
                resolveTrack(track)?.let { return it }
            }
            return null
        }

        val primary = searchWithSessionRetry(primaryQuery)
        rank(primary, song, allowReupload = false).let { tryCandidates(it)?.let { result -> return result } }
        rank(primary, song, allowReupload = true).let { tryCandidates(it)?.let { result -> return result } }

        val secondary = mutableListOf<ScTrack>()
        val seenIds = primary.mapNotNull { it.id }.toMutableSet()
        for (query in listOf("$primaryQuery uncensored", "$primaryQuery без цензуры")) {
            val results =
                try {
                    searchWithSessionRetry(query)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    emptyList()
                }
            results.filter { it.id == null || seenIds.add(it.id) }.let(secondary::addAll)
        }
        if (secondary.isEmpty()) return null
        rank(secondary, song, allowReupload = false).let { tryCandidates(it)?.let { result -> return result } }
        return tryCandidates(rank(secondary, song, allowReupload = true))
    }

    private suspend fun searchWithSessionRetry(query: String): List<ScTrack> {
        var current = ensureSession(force = false)
        return try {
            search(query, current)
        } catch (error: AuthException) {
            current = ensureSession(force = true)
            search(query, current)
        }
    }

    private suspend fun search(
        query: String,
        current: Session,
    ): List<ScTrack> {
        val result =
            request(
                url = "$API_URL/search/tracks",
                headers = apiHeaders(),
                params =
                    listOf(
                        "q" to query,
                        "client_id" to current.clientId,
                        "limit" to "25",
                        "offset" to "0",
                        "linked_partitioning" to "1",
                        "app_locale" to locale(),
                        "app_version" to current.appVersion,
                    ),
            )
        if (result.code == 401 || result.code == 403) throw AuthException("SoundCloud search returned ${result.code}")
        if (result.code !in 200..299) throw SoundCloudException("SoundCloud search returned ${result.code}")
        return json.decodeFromString<ScSearchResponse>(result.body).collection
    }

    private suspend fun resolveTrack(track: ScTrack): ResolvedTrack? {
        for (transcoding in playableTranscodingsSorted(track.media.transcodings)) {
            val streamUrl =
                try {
                    resolveTranscoding(transcoding, track.track_authorization, ensureSession(force = false))
                } catch (error: AuthException) {
                    try {
                        resolveTranscoding(transcoding, track.track_authorization, ensureSession(force = true))
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        continue
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    continue
                }
            if (streamUrl.isNotBlank()) return ResolvedTrack(track, transcoding, streamUrl)
        }
        return null
    }

    private suspend fun resolveTranscoding(
        transcoding: ScTranscoding,
        trackAuthorization: String?,
        current: Session,
    ): String {
        val result =
            request(
                url = transcoding.url,
                headers = apiHeaders(),
                params =
                    listOf(
                        "client_id" to current.clientId,
                        "app_locale" to locale(),
                        "track_authorization" to trackAuthorization?.takeIf(String::isNotBlank),
                        "app_version" to current.appVersion,
                    ),
            )
        if (result.code == 401 || result.code == 403) throw AuthException("SoundCloud transcoding returned ${result.code}")
        if (result.code !in 200..299) throw SoundCloudException("SoundCloud transcoding returned ${result.code}")
        return json.decodeFromString<ScStreamResponse>(result.body).url.trim()
    }

    private fun rank(
        tracks: List<ScTrack>,
        song: SongItem,
        allowReupload: Boolean,
    ): List<ScTrack> {
        val expectedMs = song.duration?.takeIf { it > 0 }?.times(1000)
        return tracks
            .filter { track ->
                track.policy != "BLOCK" && track.media.transcodings.any(::isPlayableTranscoding) &&
                    durationAcceptable(track, expectedMs)
            }.filter { track ->
                val title = track.title.orEmpty()
                val hints =
                    listOfNotNull(
                        track.user?.username,
                        track.publisher_metadata?.artist,
                    ).filter(String::isNotBlank)
                if (allowReupload) {
                    UncensorMatcher.soundCloudReupload(song, title, hints)
                } else {
                    UncensorMatcher.soundCloudExact(song, title, hints)
                }
            }.sortedWith(
                compareByDescending<ScTrack> { track -> track.media.transcodings.any { isPlayableTranscoding(it) && !it.snipped } }
                    .thenByDescending { durationTier(it, expectedMs) }
                    .thenByDescending { allowReupload && UncensorMatcher.hasUncensoredTag(it.title.orEmpty()) }
                    .thenByDescending { it.playback_count ?: 0L }
                    .thenByDescending { it.likes_count ?: 0L },
            )
    }

    private fun durationAcceptable(
        track: ScTrack,
        expectedMs: Long?,
    ): Boolean {
        val expected = expectedMs?.takeIf { it >= 15_000 } ?: return true
        val candidate = track.durationMs ?: return true
        val maxDiff = maxOf(expected / 4, 20_000)
        return abs(candidate - expected) <= maxDiff
    }

    private fun durationTier(
        track: ScTrack,
        expectedMs: Long?,
    ): Int {
        val expected = expectedMs?.takeIf { it >= 15_000 } ?: return 0
        val candidate = track.durationMs ?: return 0
        val diff = abs(candidate - expected)
        return when {
            diff <= 6_000 -> 2
            diff <= 15_000 -> 1
            else -> 0
        }
    }

    private fun isPlayableTranscoding(transcoding: ScTranscoding): Boolean {
        if (transcoding.url.isBlank()) return false
        val protocol = transcoding.format?.protocol.orEmpty()
        return !protocol.contains("encrypted") && (protocol == "hls" || protocol == "progressive")
    }

    private fun transcodingPriority(transcoding: ScTranscoding): Pair<Boolean, Int> {
        val protocol = transcoding.format?.protocol.orEmpty()
        val mime = transcoding.format?.mime_type.orEmpty()
        val preset = transcoding.preset.orEmpty()
        val isHlsMaster = mime == "audio/mpegurl"
        val isMp3 = !isHlsMaster && (preset.contains("mp3") || mime.contains("audio/mpeg"))
        val tier =
            when {
                protocol == "progressive" -> 5
                protocol == "hls" && isMp3 -> 4
                protocol == "hls" && !isHlsMaster && preset.contains("160") -> 3
                protocol == "hls" && !isHlsMaster -> 2
                protocol == "hls" -> 1
                else -> 0
            }
        return !transcoding.snipped to tier
    }

    private fun playableTranscodingsSorted(transcodings: List<ScTranscoding>): List<ScTranscoding> {
        val playable = transcodings.filter(::isPlayableTranscoding).toMutableList()
        playable.sortWith { left, right ->
            val leftPriority = transcodingPriority(left)
            val rightPriority = transcodingPriority(right)
            if (leftPriority.first != rightPriority.first) {
                rightPriority.first.compareTo(leftPriority.first)
            } else {
                rightPriority.second.compareTo(leftPriority.second)
            }
        }
        return playable
    }

    private fun isHls(resolved: ResolvedTrack): Boolean {
        val mime = resolved.transcoding.format?.mime_type ?: ""
        return mime.contains("mpegurl", ignoreCase = true) ||
            resolved.streamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
    }

    private fun transcodingMime(transcoding: ScTranscoding): String? =
        transcoding.format
            ?.mime_type
            ?.substringBefore(';')
            ?.trim()
            ?.takeIf(String::isNotBlank)

    private fun mediaHeaders(): Map<String, String> =
        mapOf(
            "User-Agent" to USER_AGENT,
            "Referer" to "$SITE_URL/",
        )

    private fun apiHeaders(): Map<String, String> =
        mapOf(
            "Accept" to "application/json, text/javascript, */*; q=0.01",
            "Origin" to SITE_URL,
            "Referer" to "$SITE_URL/",
            "User-Agent" to USER_AGENT,
            "Sec-Fetch-Dest" to "empty",
            "Sec-Fetch-Mode" to "cors",
            "Sec-Fetch-Site" to "same-site",
        )

    private suspend fun request(
        url: String,
        headers: Map<String, String> = emptyMap(),
        params: List<Pair<String, String?>> = emptyList(),
        method: HttpMethod = HttpMethod.Get,
        readBody: Boolean = true,
    ): HttpResult =
        client
            .prepareRequest {
                this.url(url)
                this.method = method
                params.forEach { (name, value) ->
                    if (value != null) parameter(name, value)
                }
                headers.forEach { (name, value) -> header(name, value) }
            }.execute { response ->
                val body =
                    if (readBody) {
                        response.bodyAsTextLimited(MAX_JSON_BYTES)
                            ?: throw SoundCloudException("SoundCloud response is too large")
                    } else {
                        response.bodyAsChannel().cancel(null)
                        ""
                    }
                HttpResult(
                    code = response.status.value,
                    body = body,
                    contentRange = response.headers[HttpHeaders.ContentRange],
                    contentLength = response.headers[HttpHeaders.ContentLength]?.toLongOrNull(),
                )
            }

    private suspend fun fetchText(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String {
        val result = request(url, headers = headers)
        if (result.code !in 200..299) throw SoundCloudException("SoundCloud request returned ${result.code}")
        return result.body
    }

    private suspend fun ensureSession(force: Boolean): Session =
        sessionLock.withLock {
            if (!force) session?.takeIf { it.isFresh() }?.let { return@withLock it }
            fetchSession().also { session = it }
        }

    private suspend fun fetchSession(): Session {
        val headers =
            mapOf(
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                "User-Agent" to USER_AGENT,
                "Sec-Fetch-Dest" to "document",
                "Sec-Fetch-Mode" to "navigate",
                "Sec-Fetch-Site" to "none",
                "Sec-Fetch-User" to "?1",
                "Upgrade-Insecure-Requests" to "1",
            )
        val html = fetchText(SITE_URL, headers)
        val appVersion = extractAppVersion(html)
        val scripts = extractScriptUrls(html)
        if (scripts.isEmpty()) throw SoundCloudException("No SoundCloud asset script URLs found")
        for (scriptUrl in scripts.asReversed()) {
            val js =
                try {
                    fetchText(
                        scriptUrl,
                        mapOf(
                            "Accept" to "*/*",
                            "Referer" to "$SITE_URL/",
                            "User-Agent" to USER_AGENT,
                            "Sec-Fetch-Dest" to "script",
                            "Sec-Fetch-Mode" to "no-cors",
                            "Sec-Fetch-Site" to "cross-site",
                        ),
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    continue
                }
            extractClientId(js)?.let { clientId ->
                return Session(clientId, appVersion, Clock.System.now().toEpochMilliseconds())
            }
        }
        throw SoundCloudException("Could not locate SoundCloud client_id")
    }

    private fun locale(): String =
        GlobalYouTube.contentLocale.hl
            .takeIf(String::isNotBlank)
            ?.substringBefore('-')
            ?.lowercase()
            ?.takeIf(String::isNotBlank)
            ?: getSystemLanguage().substringBefore('-').substringBefore('_').lowercase()

    private fun extractAppVersion(html: String): String? {
        val marker = "window.__sc_version=\""
        val start = html.indexOf(marker)
        if (start < 0) return null
        val rest = html.substring(start + marker.length)
        val end = rest.indexOf('"')
        if (end < 0) return null
        return rest.substring(0, end).takeIf(String::isNotBlank)
    }

    private fun extractScriptUrls(html: String): List<String> {
        val prefix = "https://a-v2.sndcdn.com/assets/"
        val urls = mutableListOf<String>()
        var position = 0
        while (true) {
            val start = html.indexOf(prefix, position)
            if (start < 0) break
            val rest = html.substring(start)
            val end = rest.indexOf('"')
            if (end < 0) break
            val candidate = rest.substring(0, end)
            if (candidate.endsWith(".js")) urls += candidate
            position = start + end
        }
        return urls
    }

    private fun extractClientId(js: String): String? {
        for (pattern in listOf("client_id:\"", "client_id=\"", "client_id:'")) {
            var position = 0
            while (true) {
                val start = js.indexOf(pattern, position)
                if (start < 0) break
                val rest = js.substring(start + pattern.length)
                if (rest.length >= 33) {
                    val id = rest.substring(0, 32)
                    val next = rest[32]
                    if (id.all(Char::isLetterOrDigit) && (next == '"' || next == '\'' || next == '&')) return id
                }
                position = start + pattern.length
            }
        }
        return null
    }
}

internal const val MAX_HLS_SEGMENTS = 2000

internal fun parseHlsPlaylist(
    playlistUrl: String,
    playlistBody: String,
): List<String> {
    val segments = mutableListOf<String>()
    for (rawLine in playlistBody.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        if (line.startsWith("#")) {
            if (line.startsWith("#EXT-X-KEY", ignoreCase = true)) {
                throw IllegalArgumentException("Encrypted HLS playlists are not supported")
            }
            if (line.startsWith("#EXT-X-BYTERANGE", ignoreCase = true)) {
                throw IllegalArgumentException("Byte-range HLS playlists are not supported")
            }
            continue
        }
        if (segments.size >= MAX_HLS_SEGMENTS) {
            throw IllegalArgumentException("HLS playlist has more than $MAX_HLS_SEGMENTS segments")
        }
        segments += resolveRelativeUrl(playlistUrl, line)
    }
    if (segments.isEmpty()) throw IllegalArgumentException("HLS playlist has no segments")
    return segments
}

internal fun validateDownloaded(
    expectedLen: Long?,
    actual: Long,
    contentType: String?,
): Boolean {
    if (isHtmlContentType(contentType)) return false
    if (actual <= 0L) return false
    if (expectedLen != null && expectedLen > 0L && actual < expectedLen) return false
    return true
}

private fun isHtmlContentType(contentType: String?): Boolean =
    contentType?.substringBefore(';')?.trim()?.equals("text/html", ignoreCase = true) == true

/** Resolves an HLS playlist reference against [baseUrl] without platform URL classes. */
internal fun resolveRelativeUrl(
    baseUrl: String,
    reference: String,
): String {
    val ref = reference.trim()
    if (ref.isEmpty()) return baseUrl
    if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) return ref
    val schemeEnd = baseUrl.indexOf("://")
    if (schemeEnd < 0) return ref
    val scheme = baseUrl.substring(0, schemeEnd)
    val afterScheme = baseUrl.substring(schemeEnd + 3)
    if (ref.startsWith("//")) return "$scheme:$ref"
    val authorityEnd = afterScheme.indexOf('/').let { if (it < 0) afterScheme.length else it }
    val authority = afterScheme.substring(0, authorityEnd)
    val basePath = if (authorityEnd < afterScheme.length) afterScheme.substring(authorityEnd) else "/"
    val origin = "$scheme://$authority"
    if (ref.startsWith("#")) {
        val fragmentIndex = baseUrl.indexOf('#')
        return if (fragmentIndex >= 0) baseUrl.substring(0, fragmentIndex) + ref else baseUrl + ref
    }
    val refPath = ref.substringBefore('?').substringBefore('#')
    val refSuffix = ref.removePrefix(refPath)
    if (ref.startsWith("?")) return origin + basePath.substringBefore('?') + ref
    if (refPath.startsWith("/")) return origin + normalizeUrlPath(refPath) + refSuffix
    val baseDirectory = basePath.substringBefore('?').substringBefore('#').substringBeforeLast('/', "")
    return origin + normalizeUrlPath("$baseDirectory/$refPath") + refSuffix
}

private fun normalizeUrlPath(path: String): String {
    val segments = path.split('/')
    val resolved = mutableListOf<String>()
    for (segment in segments) {
        if (segment == ".") continue
        if (segment == "..") {
            if (resolved.size > 1) resolved.removeAt(resolved.lastIndex)
            continue
        }
        resolved.add(segment)
    }
    if (segments.lastOrNull() == "." || segments.lastOrNull() == "..") resolved.add("")
    return resolved.joinToString("/").ifEmpty { "/" }
}
