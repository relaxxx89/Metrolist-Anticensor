/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * SoundCloud session, candidate ranking and HLS handling adapted from
 * spicetify-uncensor (MIT, see UncensorMatcher.kt).
 */

package com.metrolist.android.uncensor

import androidx.media3.common.MimeTypes
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

internal object SoundCloudUncensor {
    const val PROFILE_ID = "soundcloud-uncensor"
    private const val API_URL = "https://api-v2.soundcloud.com"
    private const val SITE_URL = "https://soundcloud.com"
    private const val USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val MAX_JSON_BYTES = 5_000_000L
    private const val MAX_AUDIO_BYTES = 512L * 1024L * 1024L
    private const val MIN_AUDIO_BYTES = 1024L
    private val sessionTtlMs = 6.hours.inWholeMilliseconds
    private val failureCooldownMs = 15.minutes.inWholeMilliseconds
    private val downloadTimeout = 90.seconds
    private val streamTimeout = 20.seconds
    private val json = Json { ignoreUnknownKeys = true }
    private val downloadPermit = Semaphore(1)

    private data class Session(
        val clientId: String,
        val appVersion: String?,
        val fetchedAtMs: Long,
    ) {
        fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean = fetchedAtMs > 0 && nowMs - fetchedAtMs < sessionTtlMs
    }

    private class AuthException(
        message: String,
    ) : IOException(message)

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
        val bytes: ByteArray,
        val contentRange: String? = null,
        val contentLength: Long? = null,
        val contentType: String? = null,
    )

    private data class DownloadChunk(
        val bytes: Long,
        val expectedBytes: Long?,
    )

    private data class CachedResolve(
        val resolved: ResolvedTrack,
        val contentLengthBytes: Long?,
        val fetchedAtMs: Long,
    )

    @Volatile private var session: Session? = null
    private val sessionLock = Mutex()
    private val locksLock = Any()
    private val downloadLocks = mutableMapOf<String, Mutex>()
    private val failures = mutableMapOf<String, Long>()
    private val resolveCache = mutableMapOf<String, CachedResolve>()

    suspend fun download(
        song: SongItem,
        outputDir: File,
    ): File? {
        synchronized(locksLock) {
            if (recentFailureLocked(song.id)) return null
        }
        val lock = synchronized(locksLock) { downloadLocks.getOrPut(song.id) { Mutex() } }
        return lock.withLock {
            findExisting(outputDir, song)?.let { return@withLock it }
            synchronized(locksLock) {
                if (recentFailureLocked(song.id)) return@withLock null
            }
            try {
                val file =
                    downloadPermit.withPermit {
                        withTimeoutOrNull(downloadTimeout) { downloadInternal(song, outputDir) }
                            ?: throw IOException("SoundCloud download timed out")
                    }
                if (!AndroidLocalUncensor.isAudioFile(file)) throw IOException("SoundCloud download produced no audio file")
                synchronized(locksLock) { failures.remove(song.id) }
                file
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                synchronized(locksLock) { failures[song.id] = System.currentTimeMillis() }
                Timber.tag("SoundCloudUncensor").w(error, "Could not download an uncensored recording for ${song.title}")
                null
            }
        }
    }

    /**
     * Stream the best uncensored SoundCloud recording in place, as spicetify-uncensor does:
     * resolve only, no permanent file. The signed URL is reused for a few minutes so the
     * preloaded next track and the actual play share one resource.
     */
    suspend fun streamResource(song: SongItem): PlaybackResource? {
        val cached =
            try {
                withTimeoutOrNull(streamTimeout) { resolveCached(song) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag("SoundCloudUncensor").w(error, "Could not resolve a SoundCloud stream for ${song.title}")
                return null
            } ?: return null
        val resolved = cached.resolved
        val hls = isHls(resolved)
        val durationSeconds = song.duration ?: resolved.track.durationMs?.div(1000)
        val trackId = resolved.track.id
        return PlaybackResource(
            videoId = song.id,
            url = resolved.streamUrl,
            headers = mediaHeaders(),
            loudnessDb = null,
            expiresAt = Instant.fromEpochMilliseconds(SoundCloudValidation.resolveExpiryEpochMs(cached.fetchedAtMs)),
            perceptualLoudnessDb = trackId?.let { AndroidLocalUncensor.streamLoudness(it) },
            loudnessIdentity = trackId?.let { "track:$it" },
            contentLengthBytes = cached.contentLengthBytes,
            mimeType =
                if (hls) {
                    MimeTypes.APPLICATION_M3U8
                } else {
                    resolved.transcoding.format
                        ?.mime_type
                        ?.substringBefore(';')
                        ?.trim()
                        ?.takeIf(String::isNotBlank)
                },
            durationSeconds = durationSeconds,
            clientName = "soundcloud",
            profileId = PROFILE_ID,
            requireBoundedRange = !hls,
        )
    }

    private suspend fun resolveCached(song: SongItem): CachedResolve? {
        val key = "${song.id}\n${song.duration}"
        synchronized(locksLock) {
            val cached = resolveCache[key]
            if (cached != null && SoundCloudValidation.isResolveCacheFresh(cached.fetchedAtMs, System.currentTimeMillis())) {
                return cached
            }
        }
        val resolved = resolve(song) ?: return null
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
        val cached = CachedResolve(resolved, contentLength, System.currentTimeMillis())
        synchronized(locksLock) { resolveCache[key] = cached }
        return cached
    }

    private suspend fun probeContentLength(url: String): Long? {
        val headBuilder = Request.Builder().url(url).head()
        mediaHeaders().forEach { (name, value) -> headBuilder.header(name, value) }
        val head =
            try {
                executeHeaders(headBuilder.build())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        head?.let { SoundCloudValidation.probeContentLength(it.code, it.contentLength, it.contentRange) }?.let { return it }
        val rangeBuilder = Request.Builder().url(url).header("Range", "bytes=0-0")
        mediaHeaders().forEach { (name, value) -> rangeBuilder.header(name, value) }
        val ranged =
            try {
                executeHeaders(rangeBuilder.build())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return null
            }
        return SoundCloudValidation.probeContentLength(ranged.code, ranged.contentLength, ranged.contentRange)
    }

    private fun recentFailureLocked(songId: String): Boolean {
        val failedAt = failures[songId] ?: return false
        return System.currentTimeMillis() - failedAt < failureCooldownMs
    }

    private fun findExisting(
        outputDir: File,
        song: SongItem,
    ): File? {
        val stem = fileStem(song)
        return listOf("m4a", "opus", "mp3", "ogg", "flac", "wav", "webm", "aac")
            .mapNotNull { extension -> File(outputDir, "$stem.$extension").takeIf(AndroidLocalUncensor::isAudioFile) }
            .firstOrNull()
    }

    private fun fileStem(song: SongItem): String {
        val artist = (song.canonicalArtists ?: song.artists).joinToString(", ") { it.name.trim() }.trim()
        val title = (song.canonicalTitle ?: song.title).trim()
        val raw = if (artist.isBlank()) title else "$artist - $title"
        val cleaned =
            buildString {
                var previousSpace = false
                for (char in raw) {
                    if (char.isISOControl() || char in "<>:\"/\\|?*") {
                        if (!previousSpace && isNotEmpty()) {
                            append(' ')
                            previousSpace = true
                        }
                    } else if (char.isWhitespace()) {
                        if (!previousSpace && isNotEmpty()) {
                            append(' ')
                            previousSpace = true
                        }
                    } else {
                        append(char)
                        previousSpace = false
                    }
                }
            }
        val capped =
            cleaned
                .trim()
                .trimEnd('.', ' ')
                .take(180)
                .trimEnd('.', ' ')
        return capped.ifBlank { "track" }
    }

    private suspend fun downloadInternal(
        song: SongItem,
        outputDir: File,
    ): File? =
        withContext(Dispatchers.IO) {
            val cached = resolveCached(song) ?: return@withContext null
            val resolved = cached.resolved
            outputDir.mkdirs()
            val stem = fileStem(song)
            val source = File(outputDir, ".$stem.${System.nanoTime()}.part")
            try {
                val expectedLength = downloadMedia(resolved, source)
                val extension = validateDownloadedFile(source, expectedLength)
                val destination = File(outputDir, "$stem.$extension")
                if (!source.renameTo(destination)) {
                    if (destination.exists() && !destination.delete()) {
                        throw IOException("Could not replace existing SoundCloud audio file")
                    }
                    if (!source.renameTo(destination)) {
                        source.copyTo(destination, overwrite = true)
                        if (!source.delete()) Timber.tag("SoundCloudUncensor").w("Could not remove temporary download %s", source.name)
                    }
                }
                destination
            } finally {
                source.delete()
            }
        }

    private fun validateDownloadedFile(
        file: File,
        expectedLength: Long?,
    ): String {
        val length = file.length()
        if (!file.isFile || length < MIN_AUDIO_BYTES) throw IOException("SoundCloud returned too little audio")
        if (length > MAX_AUDIO_BYTES) throw IOException("SoundCloud audio is too large")
        if (expectedLength != null && length != expectedLength) {
            throw IOException("SoundCloud audio length mismatch: expected $expectedLength, got $length")
        }
        val header = ByteArray(16)
        val read = runCatching { file.inputStream().use { it.read(header) } }.getOrDefault(-1)
        if (read <= 0) throw IOException("SoundCloud returned empty audio")
        val container =
            SoundCloudValidation.sniffAudioContainer(header.copyOf(read))
                ?: throw IOException("SoundCloud download is not MP3 or MP4 audio")
        return container.extension
    }

    private suspend fun resolve(song: SongItem): ResolvedTrack? {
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
        rank(primary, song, allowReupload = false).let { tryCandidates(it)?.let { return it } }
        rank(primary, song, allowReupload = true).let { tryCandidates(it)?.let { return it } }

        val secondary = mutableListOf<ScTrack>()
        val seenIds = primary.mapNotNull { it.id }.toMutableSet()
        for (query in listOf("$primaryQuery uncensored", "$primaryQuery без цензуры")) {
            runCatching { searchWithSessionRetry(query) }
                .getOrDefault(emptyList())
                .filter { it.id == null || seenIds.add(it.id) }
                .let(secondary::addAll)
        }
        if (secondary.isEmpty()) return null
        rank(secondary, song, allowReupload = false).let { tryCandidates(it)?.let { return it } }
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
        val urlBuilder =
            "$API_URL/search/tracks"
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("client_id", current.clientId)
                .addQueryParameter("limit", "25")
                .addQueryParameter("offset", "0")
                .addQueryParameter("linked_partitioning", "1")
                .addQueryParameter("app_locale", locale())
        current.appVersion?.let { urlBuilder.addQueryParameter("app_version", it) }
        val request =
            Request
                .Builder()
                .url(urlBuilder.build())
                .header("Accept", "application/json, text/javascript, */*; q=0.01")
                .header("Origin", SITE_URL)
                .header("Referer", "$SITE_URL/")
                .header("User-Agent", USER_AGENT)
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "same-site")
                .build()
        val result = execute(request, MAX_JSON_BYTES)
        if (result.code == 401 || result.code == 403) throw AuthException("SoundCloud search returned ${result.code}")
        if (result.code !in 200..299) throw IOException("SoundCloud search returned ${result.code}")
        rejectHtmlResult(result, "SoundCloud search")
        return json.decodeFromString<ScSearchResponse>(result.bytes.decodeToString()).collection
    }

    private suspend fun resolveTrack(track: ScTrack): ResolvedTrack? {
        for (transcoding in playableTranscodingsSorted(track.media.transcodings)) {
            val streamUrl =
                try {
                    resolveTranscoding(transcoding, track.track_authorization, ensureSession(force = false))
                } catch (error: AuthException) {
                    try {
                        resolveTranscoding(transcoding, track.track_authorization, ensureSession(force = true))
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
        val urlBuilder =
            transcoding.url
                .toHttpUrl()
                .newBuilder()
                .addQueryParameter("client_id", current.clientId)
                .addQueryParameter("app_locale", locale())
        trackAuthorization?.takeIf(String::isNotBlank)?.let { urlBuilder.addQueryParameter("track_authorization", it) }
        current.appVersion?.let { urlBuilder.addQueryParameter("app_version", it) }
        val request =
            Request
                .Builder()
                .url(urlBuilder.build())
                .header("Accept", "application/json, text/javascript, */*; q=0.01")
                .header("Origin", SITE_URL)
                .header("Referer", "$SITE_URL/")
                .header("User-Agent", USER_AGENT)
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "same-site")
                .build()
        val result = execute(request, MAX_JSON_BYTES)
        if (result.code == 401 || result.code == 403) throw AuthException("SoundCloud transcoding returned ${result.code}")
        if (result.code !in 200..299) throw IOException("SoundCloud transcoding returned ${result.code}")
        rejectHtmlResult(result, "SoundCloud transcoding")
        return json.decodeFromString<ScStreamResponse>(result.bytes.decodeToString()).url.trim()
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

    private suspend fun downloadMedia(
        resolved: ResolvedTrack,
        destination: File,
    ): Long? {
        destination.parentFile?.mkdirs()
        val expectedLength =
            if (isHls(resolved)) {
                downloadHls(resolved.streamUrl, destination)
            } else {
                downloadToFile(resolved.streamUrl, destination, append = false, totalBytes = longArrayOf(0)).expectedBytes
            }
        if (!destination.isFile || destination.length() < MIN_AUDIO_BYTES) throw IOException("SoundCloud returned too little audio")
        if (expectedLength != null && destination.length() != expectedLength) {
            throw IOException("SoundCloud audio length mismatch: expected $expectedLength, got ${destination.length()}")
        }
        return expectedLength
    }

    private fun isHls(resolved: ResolvedTrack): Boolean {
        val mime =
            resolved.transcoding.format
                ?.mime_type
                .orEmpty()
        return mime.contains("mpegurl", ignoreCase = true) ||
            resolved.streamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true)
    }

    private suspend fun downloadHls(
        manifestUrl: String,
        destination: File,
    ): Long? {
        val first = fetchText(manifestUrl, mediaHeaders(), rejectHtml = true)
        validateHlsPlaylist(first)
        val (effectiveUrl, manifest) =
            if (!first.contains("#EXTINF:") && first.contains("#EXT-X-STREAM-INF")) {
                val variant = firstVariantUrl(first, manifestUrl) ?: manifestUrl
                val child = if (variant == manifestUrl) first else fetchText(variant, mediaHeaders(), rejectHtml = true)
                if (variant != manifestUrl) validateHlsPlaylist(child)
                variant to child
            } else {
                manifestUrl to first
            }
        val segments = mutableListOf<String>()
        var initUrl: String? = null
        for (rawLine in manifest.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-MAP:")) {
                if (initUrl != null) throw IOException("SoundCloud HLS playlist has multiple init segments")
                initUrl =
                    extractUriAttribute(line)
                        ?: throw IOException("SoundCloud HLS init segment has no URI")
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                segments += resolveUrl(effectiveUrl, line)
            }
        }
        if (segments.isEmpty()) throw IOException("SoundCloud HLS playlist has no segments")
        if (SoundCloudValidation.exceedsHlsSegmentLimit(segments.size)) {
            throw IOException("SoundCloud HLS playlist has too many segments: ${segments.size}")
        }
        val totalBytes = longArrayOf(0)
        var append = false
        var expectedTotal: Long? = 0L

        fun addExpected(chunk: DownloadChunk) {
            val expected = chunk.expectedBytes
            expectedTotal = if (expected != null) expectedTotal?.plus(expected) else null
        }
        initUrl?.let { init ->
            val chunk = downloadToFile(resolveUrl(effectiveUrl, init), destination, append = false, totalBytes = totalBytes)
            addExpected(chunk)
            append = true
        }
        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            val chunk = downloadToFile(segment, destination, append = append, totalBytes = totalBytes)
            addExpected(chunk)
            append = true
        }
        expectedTotal?.let { expected ->
            if (destination.length() != expected) {
                throw IOException("SoundCloud HLS length mismatch: expected $expected, got ${destination.length()}")
            }
        }
        return expectedTotal
    }

    private fun firstVariantUrl(
        manifest: String,
        baseUrl: String,
    ): String? {
        val lines = manifest.lineSequence().map(String::trim).toList()
        val index = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
        if (index < 0) return null
        return lines.drop(index + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.let { resolveUrl(baseUrl, it) }
    }

    private fun extractUriAttribute(line: String): String? {
        val start = line.indexOf("URI=\"")
        if (start < 0) return null
        val rest = line.substring(start + 5)
        val end = rest.indexOf('"')
        return rest.takeIf { end >= 0 }?.substring(0, end)
    }

    private fun resolveUrl(
        baseUrl: String,
        value: String,
    ): String =
        try {
            URI(baseUrl).resolve(value).toString()
        } catch (_: Exception) {
            value
        }

    private fun mediaHeaders(): Map<String, String> =
        mapOf(
            "User-Agent" to USER_AGENT,
            "Referer" to "$SITE_URL/",
        )

    private fun validateHlsPlaylist(manifest: String) {
        if (!SoundCloudValidation.looksLikeHlsPlaylist(manifest)) {
            throw IOException("SoundCloud HLS manifest does not start with #EXTM3U")
        }
        if (SoundCloudValidation.isEncryptedHlsPlaylist(manifest)) {
            throw IOException("SoundCloud HLS playlist is encrypted")
        }
        if (SoundCloudValidation.hasHlsByteRanges(manifest)) {
            throw IOException("SoundCloud HLS playlist uses byte ranges")
        }
    }

    private fun rejectHtmlResult(
        result: HttpResult,
        source: String,
    ) {
        if (SoundCloudValidation.isHtmlContentType(result.contentType) ||
            SoundCloudValidation.looksLikeHtml(result.bytes.decodeToString())
        ) {
            throw IOException("$source returned HTML")
        }
    }

    private suspend fun downloadToFile(
        url: String,
        destination: File,
        append: Boolean,
        totalBytes: LongArray,
    ): DownloadChunk =
        suspendCancellableCoroutine { continuation ->
            val builder = Request.Builder().url(url)
            mediaHeaders().forEach { (name, value) -> builder.header(name, value) }
            val request = builder.build()
            val call = sharedOkHttpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        response.use {
                            try {
                                if (!response.isSuccessful) throw IOException("SoundCloud media returned ${response.code}")
                                if (SoundCloudValidation.isHtmlContentType(response.header("Content-Type"))) {
                                    throw IOException("SoundCloud media returned HTML")
                                }
                                val expectedLength =
                                    response
                                        .header("Content-Length")
                                        ?.toLongOrNull()
                                        ?.takeIf { it >= 0L }
                                        ?.also { if (it > MAX_AUDIO_BYTES) throw IOException("SoundCloud audio is too large") }
                                var written = 0L
                                val body = response.body
                                destination.parentFile?.mkdirs()
                                body.byteStream().buffered().use { input ->
                                    FileOutputStream(destination, append).buffered().use { output ->
                                        val buffer = ByteArray(64 * 1024)
                                        while (true) {
                                            if (call.isCanceled()) throw IOException("SoundCloud download cancelled")
                                            val read = input.read(buffer)
                                            if (read < 0) break
                                            written += read
                                            totalBytes[0] += read
                                            if (totalBytes[0] > MAX_AUDIO_BYTES) throw IOException("SoundCloud audio is too large")
                                            output.write(buffer, 0, read)
                                        }
                                    }
                                }
                                if (expectedLength != null && written != expectedLength) {
                                    throw IOException("SoundCloud media length mismatch: expected $expectedLength, got $written")
                                }
                                if (continuation.isActive) continuation.resume(DownloadChunk(written, expectedLength))
                            } catch (error: Throwable) {
                                if (continuation.isActive) continuation.resumeWithException(error)
                            }
                        }
                    }
                },
            )
        }

    private suspend fun fetchText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        rejectHtml: Boolean = false,
    ): String {
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        val result = execute(builder.build(), MAX_JSON_BYTES)
        if (result.code !in 200..299) throw IOException("SoundCloud request returned ${result.code}")
        val text = result.bytes.decodeToString()
        if (rejectHtml && (SoundCloudValidation.isHtmlContentType(result.contentType) || SoundCloudValidation.looksLikeHtml(text))) {
            throw IOException("SoundCloud returned HTML instead of a media playlist")
        }
        return text
    }

    private suspend fun execute(
        request: Request,
        maxBytes: Long,
    ): HttpResult =
        suspendCancellableCoroutine { continuation ->
            val call = sharedOkHttpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        response.use {
                            try {
                                val contentRange = response.header("Content-Range")
                                val contentLength = response.header("Content-Length")?.toLongOrNull()
                                val bytes = response.body.byteStream().readNBytes((maxBytes + 1).toInt())
                                if (bytes.size > maxBytes) throw IOException("SoundCloud response is too large")
                                if (continuation.isActive) {
                                    continuation.resume(
                                        HttpResult(response.code, bytes, contentRange, contentLength, response.header("Content-Type")),
                                    )
                                }
                            } catch (error: Throwable) {
                                if (continuation.isActive) continuation.resumeWithException(error)
                            }
                        }
                    }
                },
            )
        }

    private suspend fun executeHeaders(request: Request): HttpResult =
        suspendCancellableCoroutine { continuation ->
            val call = sharedOkHttpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (continuation.isActive) continuation.resumeWithException(e)
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        response.use {
                            if (continuation.isActive) {
                                continuation.resume(
                                    HttpResult(
                                        code = response.code,
                                        bytes = ByteArray(0),
                                        contentRange = response.header("Content-Range"),
                                        contentLength = response.header("Content-Length")?.toLongOrNull(),
                                        contentType = response.header("Content-Type"),
                                    ),
                                )
                            }
                        }
                    }
                },
            )
        }

    private suspend fun ensureSession(force: Boolean): Session {
        if (!force) session?.takeIf { it.isFresh() }?.let { return it }
        return sessionLock.withLock {
            if (!force) session?.takeIf { it.isFresh() }?.let { return@withLock it }
            fetchSession().also { session = it }
        }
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
        if (scripts.isEmpty()) throw IOException("No SoundCloud asset script URLs found")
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
                return Session(clientId, appVersion, System.currentTimeMillis())
            }
        }
        throw IOException("Could not locate SoundCloud client_id")
    }

    private fun locale(): String =
        GlobalYouTube.contentLocale.hl
            .takeIf(String::isNotBlank)
            ?.substringBefore('-')
            ?.lowercase(Locale.ROOT)
            ?: Locale.getDefault().language.lowercase(Locale.ROOT)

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
