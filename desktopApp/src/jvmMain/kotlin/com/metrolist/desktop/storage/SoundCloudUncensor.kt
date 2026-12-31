/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 * SoundCloud session, candidate ranking and HLS handling adapted from
 * spicetify-uncensor (MIT, see UncensorMatcher.kt).
 */

package com.metrolist.desktop.storage

import com.metrolist.desktop.utils.AppLogger
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.network.desktopOkHttpClient
import com.metrolist.shared.playback.ffmpeg.isTrustedSoundCloudMediaUrl
import com.metrolist.shared.playback.ffmpeg.soundCloudMediaClient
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
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

internal object SoundCloudUncensor {
    const val PROFILE_ID = "soundcloud-uncensor"
    private const val HLS_MIME = "application/vnd.apple.mpegurl"
    private const val API_URL = "https://api-v2.soundcloud.com"
    private const val SITE_URL = "https://soundcloud.com"
    private const val USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val MAX_JSON_BYTES = 5_000_000L
    private const val MAX_AUDIO_BYTES = 512L * 1024L * 1024L
    private const val MIN_AUDIO_BYTES = 1024L
    private const val MAX_HLS_SEGMENTS = 2_000
    private val sessionTtlMs = 6.hours.inWholeMilliseconds
    private val failureCooldownMs = 15.minutes.inWholeMilliseconds
    private val resolveTtlMs = 4.minutes.inWholeMilliseconds
    private val downloadTimeout = 90.seconds
    private val streamTimeout = 20.seconds
    private val json = Json { ignoreUnknownKeys = true }
    private val downloadPermit = Semaphore(1)

    private data class Session(
        val clientId: String,
        val appVersion: String?,
        val fetchedAtMs: Long,
    ) {
        fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean {
            val age = nowMs - fetchedAtMs
            return fetchedAtMs > 0 && age >= 0 && age < sessionTtlMs
        }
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
                if (!LocalUncensor.isAudio(file) || !looksLikeAudio(file)) {
                    file.delete()
                    throw IOException("SoundCloud download produced no audio file")
                }
                synchronized(locksLock) { failures.remove(song.id) }
                file
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                synchronized(locksLock) { failures[song.id] = System.currentTimeMillis() }
                AppLogger.warning("SoundCloudUncensor", "Could not download an uncensored recording for ${song.title}", error)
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
                AppLogger.warning("SoundCloudUncensor", "Could not resolve a SoundCloud stream for ${song.title}", error)
                return null
            } ?: return null
        val resolved = cached.resolved
        val hls = isHls(resolved)
        val durationSeconds = song.duration ?: resolved.track.durationMs?.div(1000)
        return PlaybackResource(
            videoId = song.id,
            url = resolved.streamUrl,
            headers = mediaHeaders(),
            loudnessDb = null,
            expiresAt = Clock.System.now() + 4.minutes,
            perceptualLoudnessDb = resolved.track.id?.let { LocalUncensor.streamLoudness(it) },
            loudnessIdentity = resolved.track.id?.let { "track:$it" },
            contentLengthBytes = if (hls) null else cached.contentLengthBytes,
            mimeType =
                if (hls) {
                    HLS_MIME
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
            val age = cached?.let { System.currentTimeMillis() - it.fetchedAtMs }
            if (cached != null && age != null && age >= 0 && age < resolveTtlMs) return cached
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
        val headBuilder =
            Request
                .Builder()
                .url(url)
                .head()
                .header("Accept-Encoding", "identity")
        mediaHeaders().forEach { (name, value) -> headBuilder.header(name, value) }
        val head =
            try {
                executeHeaders(headBuilder.build())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        head
            ?.takeIf { it.code in 200..299 }
            ?.contentLength
            ?.takeIf { it > 0L }
            ?.let { return it }
        val rangeBuilder =
            Request
                .Builder()
                .url(url)
                .header("Range", "bytes=0-0")
                .header("Accept-Encoding", "identity")
        mediaHeaders().forEach { (name, value) -> rangeBuilder.header(name, value) }
        val ranged =
            try {
                executeHeaders(rangeBuilder.build())
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        return soundCloudProbeContentLength(
            headCode = head?.code,
            headContentLength = head?.contentLength,
            rangeCode = ranged?.code,
            rangeContentRange = ranged?.contentRange,
            rangeContentLength = ranged?.contentLength,
        )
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
            .mapNotNull { extension -> File(outputDir, "$stem.$extension").takeIf(LocalUncensor::isAudio) }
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
            val resolved = resolve(song) ?: return@withContext null
            outputDir.mkdirs()
            val stem = fileStem(song)
            val token = System.nanoTime()
            val source = File(outputDir, ".$stem.$token.source")
            var rendered: File? = null
            try {
                downloadMedia(resolved, source)
                val taggedSong =
                    song.copy(
                        title = song.canonicalTitle ?: song.title,
                        artists = song.canonicalArtists ?: song.artists,
                    )
                rendered =
                    try {
                        AudioDownloadTranscoder
                            .streamCopy(source, taggedSong, { extension ->
                                File(outputDir, ".$stem.$token.validate.$extension")
                            })
                            ?.file
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        AppLogger.warning("SoundCloudUncensor", "Stream copy failed; transcoding instead", error)
                        null
                    }
                val candidate =
                    rendered ?: File(outputDir, ".$stem.$token.validate.m4a").also { destination ->
                        rendered = destination
                        AudioDownloadTranscoder.transcodeToM4a(source, destination, taggedSong)
                    }
                validateRenderedAudio(candidate)
                val destination = File(outputDir, "$stem.${candidate.extension.lowercase()}")
                if (!DownloadManager.promoteTempFile(candidate, destination, MIN_AUDIO_BYTES)) {
                    throw IOException("Failed to publish the SoundCloud audio file")
                }
                rendered = null
                destination
            } finally {
                source.delete()
                rendered?.delete()
            }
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
            if (streamUrl.isBlank()) continue
            if (!isTrustedSoundCloudMediaUrl(streamUrl)) {
                val protocol = transcoding.format?.protocol?.lowercase(Locale.ROOT) ?: "unknown"
                AppLogger.warning(
                    "SoundCloudUncensor",
                    "Skipped a SoundCloud $protocol transcoding because its stream endpoint is not trusted",
                )
                continue
            }
            return ResolvedTrack(track, transcoding, streamUrl)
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
    ) {
        destination.parentFile?.mkdirs()
        if (isHls(resolved)) {
            downloadHls(resolved.streamUrl, destination)
        } else {
            downloadToFile(resolved.streamUrl, destination, append = false, totalBytes = longArrayOf(0))
        }
        validateRenderedAudio(destination)
    }

    private fun validateRenderedAudio(file: File) {
        if (!file.isFile || file.length() < MIN_AUDIO_BYTES) throw IOException("SoundCloud returned too little audio")
        if (file.length() > MAX_AUDIO_BYTES) throw IOException("SoundCloud audio is too large")
        if (!looksLikeAudio(file)) throw IOException("SoundCloud response is not audio")
    }

    private fun looksLikeAudio(file: File): Boolean {
        val header =
            try {
                file.inputStream().use { it.readNBytes(256) }
            } catch (_: IOException) {
                return false
            }
        if (header.size < 4) return false

        fun ascii(
            offset: Int,
            text: String,
        ): Boolean =
            header.size >= offset + text.length &&
                text.indices.all { header[offset + it] == text[it].code.toByte() }
        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        if (ascii(0, "ID3") || ascii(0, "fLaC") || ascii(0, "OggS")) return true
        if (ascii(0, "RIFF") && ascii(8, "WAVE")) return true
        if (ascii(4, "ftyp")) return true
        if (b0 == 0x1A && b1 == 0x45 && header[2].toInt() and 0xFF == 0xDF && header[3].toInt() and 0xFF == 0xA3) return true
        // MP3/ADTS frame sync.
        if (b0 == 0xFF && (b1 and 0xE0) == 0xE0) return true
        // MPEG-TS segments from HLS start with sync byte 0x47 at 188-byte intervals.
        if (b0 == 0x47 && header.size > 188 && header[188].toInt() and 0xFF == 0x47) return true
        return false
    }

    private fun validateMediaContentType(value: String?) {
        val type = value?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return
        if (type.isEmpty()) return
        val accepted =
            type.startsWith("audio/") || type.startsWith("video/") ||
                type == "application/octet-stream" || type == "binary/octet-stream" ||
                type == "application/ogg" || type == "application/mp4" || type == "application/x-matroska"
        if (!accepted) throw IOException("SoundCloud media response has unsupported content type")
    }

    private fun isHls(resolved: ResolvedTrack): Boolean =
        isSoundCloudHlsStream(
            protocol = resolved.transcoding.format?.protocol,
            mimeType = resolved.transcoding.format?.mime_type,
            streamUrl = resolved.streamUrl,
        )

    private suspend fun downloadHls(
        manifestUrl: String,
        destination: File,
    ) {
        val first = fetchText(manifestUrl, mediaHeaders())
        val (effectiveUrl, manifest) =
            if (!first.contains("#EXTINF:") && first.contains("#EXT-X-STREAM-INF")) {
                val variant = firstVariantUrl(first, manifestUrl) ?: manifestUrl
                variant to if (variant == manifestUrl) first else fetchText(variant, mediaHeaders())
            } else {
                manifestUrl to first
            }
        val segments = mutableListOf<String>()
        var initUrl: String? = null
        for (rawLine in manifest.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-KEY", ignoreCase = true) || line.startsWith("#EXT-X-SESSION-KEY", ignoreCase = true)) {
                throw IOException("Encrypted SoundCloud HLS is not supported")
            }
            if (line.startsWith("#EXT-X-MAP:")) {
                initUrl = extractUriAttribute(line) ?: initUrl
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                segments += resolveUrl(effectiveUrl, line)
            }
        }
        if (segments.isEmpty()) throw IOException("SoundCloud HLS playlist has no segments")
        if (segments.size > MAX_HLS_SEGMENTS) throw IOException("SoundCloud HLS playlist has too many segments")
        val totalBytes = longArrayOf(0)
        var append = false
        initUrl?.let { init ->
            downloadToFile(resolveUrl(effectiveUrl, init), destination, append = false, totalBytes = totalBytes)
            append = true
        }
        for (segment in segments) {
            currentCoroutineContext().ensureActive()
            downloadToFile(segment, destination, append = append, totalBytes = totalBytes)
            append = true
        }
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

    private suspend fun downloadToFile(
        url: String,
        destination: File,
        append: Boolean,
        totalBytes: LongArray,
    ) {
        val builder = Request.Builder().url(url)
        mediaHeaders().forEach { (name, value) -> builder.header(name, value) }
        val request = builder.build()
        suspendCancellableCoroutine<Unit> { continuation ->
            val call = desktopOkHttpClient.newCall(request)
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
                                validateMediaContentType(response.header("Content-Type"))
                                val declaredLength = response.header("Content-Length")?.toLongOrNull()
                                if (declaredLength != null) {
                                    if (declaredLength <= 0L || declaredLength > MAX_AUDIO_BYTES ||
                                        totalBytes[0] + declaredLength > MAX_AUDIO_BYTES
                                    ) {
                                        throw IOException("SoundCloud media has an invalid content length")
                                    }
                                }
                                val contentEncoding = response.header("Content-Encoding")
                                val verifyLength =
                                    declaredLength != null &&
                                        (contentEncoding == null || contentEncoding.equals("identity", ignoreCase = true))
                                val body = response.body
                                destination.parentFile?.mkdirs()
                                var responseBytes = 0L
                                body.byteStream().buffered().use { input ->
                                    FileOutputStream(destination, append).buffered().use { output ->
                                        val buffer = ByteArray(64 * 1024)
                                        while (true) {
                                            if (call.isCanceled()) throw IOException("SoundCloud download cancelled")
                                            val read = input.read(buffer)
                                            if (read < 0) break
                                            responseBytes += read
                                            totalBytes[0] += read
                                            if (totalBytes[0] > MAX_AUDIO_BYTES) throw IOException("SoundCloud audio is too large")
                                            output.write(buffer, 0, read)
                                        }
                                    }
                                }
                                if (verifyLength && responseBytes != declaredLength) {
                                    throw IOException("SoundCloud media length does not match Content-Length")
                                }
                                if (continuation.isActive) continuation.resume(Unit)
                            } catch (error: Throwable) {
                                if (continuation.isActive) continuation.resumeWithException(error)
                            }
                        }
                    }
                },
            )
        }
    }

    private suspend fun fetchText(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): String {
        val builder = Request.Builder().url(url)
        headers.forEach { (name, value) -> builder.header(name, value) }
        val result = execute(builder.build(), MAX_JSON_BYTES)
        if (result.code !in 200..299) throw IOException("SoundCloud request returned ${result.code}")
        return result.bytes.decodeToString()
    }

    private suspend fun execute(
        request: Request,
        maxBytes: Long,
    ): HttpResult =
        suspendCancellableCoroutine { continuation ->
            val call = desktopOkHttpClient.newCall(request)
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
                                    continuation.resume(HttpResult(response.code, bytes, contentRange, contentLength))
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
            val call = soundCloudMediaClient.newCall(request)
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

internal fun isSoundCloudHlsStream(
    protocol: String?,
    mimeType: String?,
    streamUrl: String,
): Boolean =
    protocol.equals("hls", ignoreCase = true) ||
        mimeType.orEmpty().contains("mpegurl", ignoreCase = true) ||
        streamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true)

internal fun soundCloudProbeContentLength(
    headCode: Int?,
    headContentLength: Long?,
    rangeCode: Int?,
    rangeContentRange: String?,
    rangeContentLength: Long?,
): Long? {
    if (headCode != null && headCode in 200..299) {
        headContentLength?.takeIf { it > 0L }?.let { return it }
    }
    return when (rangeCode) {
        200 -> {
            rangeContentLength?.takeIf { it > 0L }
        }

        206 -> {
            rangeContentRange
                ?.substringAfterLast('/')
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        }

        416 -> {
            rangeContentRange
                ?.substringAfterLast('/')
                ?.trim()
                ?.toLongOrNull()
                ?.takeIf { it > 0L }
        }

        else -> {
            null
        }
    }
}
