package com.metrolist.shared.playback.ffmpeg

import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.playback.PlaybackHttpStatusCarrier
import com.metrolist.shared.youtube.playback.PlaybackResource
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal const val SOUND_CLOUD_CLIENT_NAME = "soundcloud"
private const val SOUND_CLOUD_AAC_HLS_HOST = "playback.media-streaming.soundcloud.cloud"

internal fun PlaybackResource.isSoundCloudMedia(): Boolean = clientName == SOUND_CLOUD_CLIENT_NAME

internal fun PlaybackResource.isSoundCloudHls(): Boolean {
    if (!isSoundCloudMedia()) return false
    return mimeType.orEmpty().contains("mpegurl", ignoreCase = true) ||
        url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) ||
        (!requireBoundedRange && contentLengthBytes == null)
}

internal fun isTrustedSoundCloudMediaEndpoint(url: HttpUrl): Boolean =
    url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
        (
            url.host == "soundcloud.com" || url.host.endsWith(".soundcloud.com") ||
                url.host == "sndcdn.com" || url.host.endsWith(".sndcdn.com") ||
                url.host == SOUND_CLOUD_AAC_HLS_HOST
        )

fun isTrustedSoundCloudMediaUrl(url: String): Boolean = url.toHttpUrlOrNull()?.let(::isTrustedSoundCloudMediaEndpoint) == true

internal fun soundCloudMediaHttpClient(accepts: (HttpUrl) -> Boolean = ::isTrustedSoundCloudMediaEndpoint): OkHttpClient =
    sharedOkHttpClient
        .newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(MediaRedirectInterceptor(accepts))
        .retryOnConnectionFailure(true)
        .build()

val soundCloudMediaClient: OkHttpClient by lazy { soundCloudMediaHttpClient() }

private const val MAX_HLS_PLAYLIST_BYTES = 5_000_000
private const val MAX_HLS_SEGMENTS = 2_000
private const val MAX_HLS_PART_BYTES = 32L * 1024L * 1024L
private const val MAX_HLS_TOTAL_BYTES = 512L * 1024L * 1024L
private const val HLS_PROBE_PARALLELISM = 6
private const val MAX_HLS_TRANSIENT_RETRIES = 3
private const val HLS_RETRY_BASE_DELAY_MS = 200L
private const val HLS_RETRY_MAX_DELAY_MS = 1_000L
private const val HLS_PREFIX_READ_BYTES = 4_096
private const val MAX_CACHED_HLS_PARTS = 3
private const val MAX_CACHED_HLS_BYTES = 48L * 1024L * 1024L
private const val MAX_CACHED_HLS_PREFIX_BYTES = 8L * 1024L * 1024L
private val hlsContentRangePattern = Regex("""bytes\s+([0-9]+)-([0-9]+)/([0-9]+)""", RegexOption.IGNORE_CASE)
private val hlsUnsatisfiedRangePattern = Regex("""bytes\s+\*/([0-9]+)""", RegexOption.IGNORE_CASE)

/**
 * Proxy-aware SoundCloud HLS audio stream. The playlist and validated segments are fetched through
 * [client] (which preserves the shared OkHttp proxy policy and rejects untrusted redirects), while
 * segment bodies are loaded on demand into a bounded cache so seeking never downloads the whole track.
 */
internal class SoundCloudHlsInputStream(
    private val playlistUrl: String,
    private val headers: Map<String, String>,
    private val client: OkHttpClient = soundCloudMediaClient,
    private val probeParallelism: Int = HLS_PROBE_PARALLELISM,
) : InputStream(),
    SeekableMediaInput,
    PlaybackPositionInput {
    private data class Part(
        val url: String,
        val size: Long,
        val start: Long,
    )

    private val initLock = Any()
    private val partLock = Any()
    private val positionLock = Any()

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val retryLock = Object()
    private val activeCalls = mutableSetOf<Call>()
    private val cache = LinkedHashMap<Int, ByteArray>(MAX_CACHED_HLS_PARTS, 0.75f, true)
    private val prefixCache = LinkedHashMap<Int, ByteArray>(16, 0.75f, true)

    @Volatile
    private var initialized = false

    @Volatile
    private var closed = false

    @Volatile
    private var failure: Throwable? = null

    @Volatile
    private var rangeUnsupported = false

    private var initializationFailure: IOException? = null
    private var parts: List<Part> = emptyList()
    private var mediaPartStartIndex = 0
    private var totalSize: Long = 0L
    private var position: Long = 0L

    override val mediaSize: Long?
        get() {
            if (closed) return null
            ensureInitialized()
            return totalSize
        }

    override val mediaPosition: Long
        get() = synchronized(positionLock) { position }

    override val bufferedBytePosition: Long
        get() {
            val current = synchronized(positionLock) { position }
            if (closed || !initialized || current >= totalSize) return current
            val index = findPartIndex(current)
            val part = parts[index]
            val cached = synchronized(partLock) { cache.containsKey(index) }
            return if (cached) part.start + part.size else current
        }

    override val streamFailure: Throwable?
        get() = failure

    override fun updatePlaybackPosition(positionMs: Long) = Unit

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkBounds(buffer, offset, length)
        if (length == 0) return 0
        ensureInitialized()
        val current = synchronized(positionLock) { position }
        val count = readAtMediaPosition(current, buffer, offset, length)
        if (count > 0) {
            synchronized(positionLock) { position += count }
        }
        return count
    }

    override fun readAtMediaPosition(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkBounds(buffer, offset, length)
        if (length == 0) return 0
        ensureInitialized()
        checkOpen()
        if (position < 0L || position > totalSize) {
            throw IOException("SoundCloud HLS read position is outside the stream")
        }
        if (position == totalSize) return -1
        val index = findPartIndex(position)
        val part = parts[index]
        val withinPart = (position - part.start).toInt()
        val count = minOf(length.toLong(), part.size - withinPart).toInt()
        val readCount =
            try {
                readPartSliceInto(index, part, withinPart, count, buffer, offset)
            } catch (error: IOException) {
                throw recordFailure(error)
            } catch (error: Exception) {
                throw recordFailure(IOException("SoundCloud HLS segment read failed", error))
            }
        if (readCount <= 0) throw recordFailure(IOException("SoundCloud HLS segment read returned no data"))
        return readCount
    }

    override fun seekToMediaPosition(position: Long): Long {
        ensureInitialized()
        checkOpen()
        require(position >= 0L) { "SoundCloud HLS seek position cannot be negative" }
        val bounded = position.coerceAtMost(totalSize)
        synchronized(positionLock) { this.position = bounded }
        return bounded
    }

    override fun skip(n: Long): Long {
        if (n <= 0L) return 0L
        ensureInitialized()
        val old = synchronized(positionLock) { position }
        val bounded = minOf(old + n, totalSize)
        seekToMediaPosition(bounded)
        return bounded - old
    }

    override fun available(): Int {
        if (closed || !initialized) return 0
        val current = synchronized(positionLock) { position }
        if (current >= totalSize) return 0
        val index = findPartIndex(current)
        val cached = synchronized(partLock) { cache.containsKey(index) }
        if (!cached) return 0
        val part = parts[index]
        return minOf(part.start + part.size - current, Int.MAX_VALUE.toLong()).toInt()
    }

    override fun close() {
        synchronized(partLock) {
            if (closed) return
            closed = true
            cache.clear()
            prefixCache.clear()
        }
        synchronized(activeCalls) { activeCalls.toList().forEach(Call::cancel) }
        synchronized(retryLock) { retryLock.notifyAll() }
    }

    private fun ensureInitialized() {
        if (initialized) return
        synchronized(initLock) {
            if (initialized) return
            checkOpen()
            initializationFailure?.let { throw it }
            try {
                initialize()
                initialized = true
            } catch (error: Exception) {
                val failure = asIOException(error, "SoundCloud HLS stream initialization failed")
                initializationFailure = failure
                throw recordFailure(failure)
            }
        }
    }

    private fun initialize() {
        val media = resolveMediaPlaylist()
        val (initUrl, segments) = parseMediaPlaylist(media.url, media.text)
        val urls =
            buildList {
                initUrl?.let(::add)
                addAll(segments)
            }
        val sizes = probePartSizes(urls)
        mediaPartStartIndex = if (initUrl != null) 1 else 0
        var offset = 0L
        parts =
            urls.mapIndexed { index, url ->
                val size = sizes[index]
                if (size !in 1L..MAX_HLS_PART_BYTES) {
                    throw IOException("SoundCloud HLS segment has an invalid size")
                }
                if (offset + size > MAX_HLS_TOTAL_BYTES) {
                    throw IOException("SoundCloud HLS audio is too large")
                }
                Part(url, size, offset).also { offset += size }
            }
        totalSize = offset
    }

    private data class Playlist(
        val url: String,
        val text: String,
    )

    private fun resolveMediaPlaylist(): Playlist {
        var playlist = fetchPlaylist(playlistUrl)
        repeat(2) {
            if (playlist.text.contains("#EXTINF:", ignoreCase = true) ||
                !playlist.text.contains("#EXT-X-STREAM-INF", ignoreCase = true)
            ) {
                return playlist
            }
            val variant =
                firstVariantUrl(playlist.text, playlist.url)
                    ?: throw IOException("SoundCloud HLS master playlist has no variant")
            playlist = fetchPlaylist(variant)
        }
        if (!playlist.text.contains("#EXTINF:", ignoreCase = true) &&
            playlist.text.contains("#EXT-X-STREAM-INF", ignoreCase = true)
        ) {
            throw IOException("SoundCloud HLS master playlist has no media playlist")
        }
        return playlist
    }

    private fun fetchPlaylist(url: String): Playlist {
        val request =
            Request
                .Builder()
                .url(url)
                .apply {
                    headers.forEach { (name, value) -> header(name, value) }
                    header("Accept", "*/*")
                    header("Accept-Encoding", "identity")
                }.build()
        val (resolvedUrl, bytes) =
            withTransientRetries {
                execute(request) { response ->
                    if (!response.isSuccessful) {
                        throw hlsStatusException("SoundCloud HLS playlist returned", response.code)
                    }
                    val body = response.body.byteStream().readNBytes(MAX_HLS_PLAYLIST_BYTES + 1)
                    if (body.size > MAX_HLS_PLAYLIST_BYTES) {
                        throw HlsRequestException("SoundCloud HLS playlist is too large", retryable = false)
                    }
                    val declaredLength = response.header("Content-Length")?.toLongOrNull()
                    if (declaredLength != null && body.size.toLong() < declaredLength) {
                        throw IOException("SoundCloud HLS playlist is truncated")
                    }
                    response.request.url.toString() to body
                }
            }
        val text = bytes.decodeToString().removePrefix("\uFEFF")
        if (!text.trimStart().startsWith("#EXTM3U")) {
            throw HlsRequestException("SoundCloud HLS playlist is invalid", retryable = false)
        }
        return Playlist(resolvedUrl, text)
    }

    private fun parseMediaPlaylist(
        playlistUrl: String,
        text: String,
    ): Pair<String?, List<String>> {
        var initUrl: String? = null
        val segments = mutableListOf<String>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                if (line.startsWith("#EXT-X-KEY", ignoreCase = true) ||
                    line.startsWith("#EXT-X-SESSION-KEY", ignoreCase = true)
                ) {
                    throw IOException("Encrypted SoundCloud HLS is not supported")
                }
                if (line.startsWith("#EXT-X-BYTERANGE", ignoreCase = true)) {
                    throw IOException("Byte-range SoundCloud HLS is not supported")
                }
                if (line.startsWith("#EXT-X-MAP:", ignoreCase = true)) {
                    if (line.contains("BYTERANGE=", ignoreCase = true)) {
                        throw IOException("Byte-range SoundCloud HLS is not supported")
                    }
                    val uri =
                        extractUriAttribute(line)
                            ?: throw IOException("SoundCloud HLS init segment has no URI")
                    if (initUrl != null) throw IOException("SoundCloud HLS playlist has multiple init segments")
                    initUrl = resolveHlsUrl(playlistUrl, uri)
                }
                continue
            }
            if (segments.size >= MAX_HLS_SEGMENTS) throw IOException("SoundCloud HLS playlist has too many segments")
            segments += resolveHlsUrl(playlistUrl, line)
        }
        if (segments.isEmpty()) throw IOException("SoundCloud HLS playlist has no segments")
        return initUrl to segments
    }

    private fun firstVariantUrl(
        playlist: String,
        baseUrl: String,
    ): String? {
        val lines = playlist.lineSequence().map(String::trim).toList()
        val index = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF", ignoreCase = true) }
        if (index < 0) return null
        val variant = lines.drop(index + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: return null
        return resolveHlsUrl(baseUrl, variant)
    }

    private fun extractUriAttribute(line: String): String? {
        val start = line.indexOf("URI=\"")
        if (start < 0) return null
        val rest = line.substring(start + 5)
        val end = rest.indexOf('"')
        return rest.takeIf { end >= 0 }?.substring(0, end)
    }

    private fun resolveHlsUrl(
        baseUrl: String,
        value: String,
    ): String {
        val resolved =
            try {
                URI(baseUrl).resolve(value.trim()).toString()
            } catch (error: Exception) {
                throw IOException("Invalid SoundCloud HLS URL", error)
            }
        if (!resolved.startsWith("http://", ignoreCase = true) &&
            !resolved.startsWith("https://", ignoreCase = true)
        ) {
            throw IOException("Invalid SoundCloud HLS URL scheme")
        }
        return resolved
    }

    private fun probePartSizes(urls: List<String>): List<Long> {
        if (urls.size == 1) return listOf(probePartSize(urls[0]))
        val results = arrayOfNulls<Long>(urls.size)
        val nextIndex = AtomicInteger(0)
        val failure = AtomicReference<Throwable?>()
        val workerCount = minOf(probeParallelism.coerceAtLeast(1), urls.size)
        val threads =
            (0 until workerCount).map { worker ->
                Thread(
                    {
                        try {
                            while (failure.get() == null) {
                                checkOpen()
                                val index = nextIndex.getAndIncrement()
                                if (index >= urls.size) break
                                results[index] = probePartSize(urls[index])
                            }
                        } catch (error: Throwable) {
                            failure.compareAndSet(null, error)
                        }
                    },
                    "SoundCloudHlsProbe-$worker",
                ).apply {
                    isDaemon = true
                    start()
                }
            }
        try {
            threads.forEach { it.join() }
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("SoundCloud HLS probe interrupted", error)
        }
        checkOpen()
        failure.get()?.let { error ->
            if (error is Error) throw error
            throw asIOException(error, "SoundCloud HLS segment probe failed")
        }
        return results.mapIndexed { index, size ->
            size ?: throw IOException("SoundCloud HLS segment $index size is unavailable")
        }
    }

    private fun probePartSize(url: String): Long =
        withTransientRetries {
            val size = probePartSizeOnce(url)
            validatePartSize(size)
        }

    private data class ProbeOutcome(
        val size: Long?,
        val status: Int?,
    )

    private fun probePartSizeOnce(url: String): Long {
        var headError: IOException? = null
        var status: Int? = null
        try {
            val head = probeHeadSize(url)
            status = head.status
            head.size?.let { return it }
        } catch (error: IOException) {
            checkOpen()
            headError = error
        } catch (error: Exception) {
            checkOpen()
            headError = asIOException(error, "SoundCloud HLS segment probe failed")
        }
        try {
            val range = probeRangeSize(url)
            status = range.status ?: status
            range.size?.let { return it }
        } catch (error: IOException) {
            checkOpen()
            throw error
        } catch (error: Exception) {
            checkOpen()
            throw asIOException(error, "SoundCloud HLS segment probe failed")
        }
        if (headError != null && isRetryable(headError)) throw headError
        throw HlsRequestException(
            "SoundCloud HLS segment size is unavailable",
            retryable = false,
            playbackHttpStatusCode = status,
            cause = headError,
        )
    }

    private fun probeHeadSize(url: String): ProbeOutcome {
        val request =
            Request
                .Builder()
                .url(url)
                .apply {
                    headers.forEach { (name, value) -> header(name, value) }
                    header("Accept", "*/*")
                    header("Accept-Encoding", "identity")
                }.head()
                .build()
        return execute(request) { response ->
            if (!response.isSuccessful) {
                if (response.code in 500..599) {
                    throw hlsStatusException("SoundCloud HLS segment probe returned", response.code)
                }
                return@execute ProbeOutcome(null, response.code)
            }
            validateHlsSegmentContentType(response.header("Content-Type"))
            ProbeOutcome(
                response.header("Content-Length")?.toLongOrNull()?.takeIf { length -> length > 0L },
                response.code,
            )
        }
    }

    private fun probeRangeSize(url: String): ProbeOutcome {
        val request =
            Request
                .Builder()
                .url(url)
                .apply {
                    headers.forEach { (name, value) -> header(name, value) }
                    header("Accept", "*/*")
                    header("Accept-Encoding", "identity")
                    header("Range", "bytes=0-0")
                }.build()
        return execute(request) { response ->
            when (response.code) {
                206 -> {
                    validateHlsSegmentContentType(response.header("Content-Type"))
                    val range =
                        hlsContentRangePattern
                            .matchEntire(response.header("Content-Range")?.trim().orEmpty())
                            ?: throw HlsRequestException(
                                "SoundCloud HLS segment response has no valid Content-Range",
                                retryable = false,
                            )
                    if (range.groupValues[1] != "0" || range.groupValues[2] != "0") {
                        throw HlsRequestException(
                            "SoundCloud HLS segment response did not match the probe range",
                            retryable = false,
                        )
                    }
                    ProbeOutcome(
                        range.groupValues[3].toLongOrNull()?.takeIf { size -> size > 0L }
                            ?: throw HlsRequestException("SoundCloud HLS segment has no content length", retryable = false),
                        response.code,
                    )
                }

                200 -> {
                    validateHlsSegmentContentType(response.header("Content-Type"))
                    ProbeOutcome(
                        response.header("Content-Length")?.toLongOrNull()?.takeIf { size -> size > 0L }
                            ?: throw HlsRequestException("SoundCloud HLS segment has no content length", retryable = false),
                        response.code,
                    )
                }

                416 -> {
                    val range =
                        hlsUnsatisfiedRangePattern
                            .matchEntire(response.header("Content-Range")?.trim().orEmpty())
                            ?: throw HlsRequestException(
                                "SoundCloud HLS segment response has no valid Content-Range",
                                retryable = false,
                            )
                    ProbeOutcome(
                        range.groupValues[1].toLongOrNull()?.takeIf { size -> size > 0L }
                            ?: throw HlsRequestException("SoundCloud HLS segment has no content length", retryable = false),
                        response.code,
                    )
                }

                404, 405, 410 -> {
                    ProbeOutcome(null, response.code)
                }

                else -> {
                    throw hlsStatusException("SoundCloud HLS segment returned", response.code)
                }
            }
        }
    }

    private fun validatePartSize(size: Long): Long {
        if (size !in 1L..MAX_HLS_PART_BYTES) {
            throw HlsRequestException("SoundCloud HLS segment has an invalid size", retryable = false)
        }
        return size
    }

    private fun validateHlsSegmentContentType(value: String?) {
        val type = value?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return
        if (type.isEmpty()) return
        if (type.startsWith("text/") || type.contains("mpegurl")) {
            throw HlsRequestException("SoundCloud HLS segment has an unsupported content type", retryable = false)
        }
        val accepted =
            type.startsWith("audio/") || type.startsWith("video/") ||
                type == "application/octet-stream" || type == "binary/octet-stream" ||
                type == "application/ogg" || type == "application/mp4"
        if (!accepted) throw HlsRequestException("SoundCloud HLS segment has an unsupported content type", retryable = false)
    }

    private fun findPartIndex(position: Long): Int {
        var low = 0
        var high = parts.lastIndex
        while (low <= high) {
            val middle = (low + high) ushr 1
            val part = parts[middle]
            when {
                position < part.start -> high = middle - 1
                position >= part.start + part.size -> low = middle + 1
                else -> return middle
            }
        }
        throw IOException("SoundCloud HLS position is outside the stream")
    }

    private fun loadPart(index: Int): ByteArray {
        checkOpen()
        synchronized(partLock) { cache[index]?.let { return it } }
        val bytes = fetchPart(index)
        checkOpen()
        putCache(index, bytes)
        return bytes
    }

    private fun readPartSliceInto(
        index: Int,
        part: Part,
        withinPart: Int,
        count: Int,
        buffer: ByteArray,
        offset: Int,
    ): Int {
        synchronized(partLock) { cache[index] }?.let { full ->
            if (full.size.toLong() != part.size) throw IOException("SoundCloud HLS segment length changed")
            full.copyInto(buffer, offset, withinPart, withinPart + count)
            return count
        }
        if (!rangeUnsupported && mediaPartStartIndex > 0 && index >= mediaPartStartIndex && part.size > HLS_PREFIX_READ_BYTES) {
            val prefixLen = HLS_PREFIX_READ_BYTES
            if (withinPart < prefixLen) {
                loadPartPrefix(index, part, prefixLen)
                synchronized(partLock) { cache[index] }?.let { full ->
                    if (full.size.toLong() != part.size) throw IOException("SoundCloud HLS segment length changed")
                    full.copyInto(buffer, offset, withinPart, withinPart + count)
                    return count
                }
                val prefix = synchronized(partLock) { prefixCache[index] }
                if (prefix != null) {
                    val end = minOf(withinPart + count, prefix.size)
                    if (end > withinPart) {
                        prefix.copyInto(buffer, offset, withinPart, end)
                        return end - withinPart
                    }
                }
            } else if (withinPart == prefixLen) {
                val prefix = synchronized(partLock) { prefixCache[index] }
                if (prefix != null && prefix.size == prefixLen) {
                    val loaded =
                        try {
                            fetchPartRange(index, part, prefixLen, part.size.toInt())
                        } catch (_: HlsRangeUnsupportedException) {
                            rangeUnsupported = true
                            null
                        }
                    when (loaded) {
                        is PartRange.Full -> {
                            if (loaded.bytes.size.toLong() != part.size) {
                                throw IOException("SoundCloud HLS segment length changed")
                            }
                            putCache(index, loaded.bytes)
                            loaded.bytes.copyInto(buffer, offset, withinPart, withinPart + count)
                            return count
                        }

                        is PartRange.Slice -> {
                            if (loaded.bytes.size != part.size.toInt() - prefixLen) {
                                throw IOException("SoundCloud HLS segment length changed")
                            }
                            val full = ByteArray(part.size.toInt())
                            prefix.copyInto(full, 0)
                            loaded.bytes.copyInto(full, prefixLen)
                            putCache(index, full)
                            full.copyInto(buffer, offset, withinPart, withinPart + count)
                            return count
                        }

                        null -> {}
                    }
                }
            }
        }
        val full = loadPart(index)
        if (full.size.toLong() != part.size) throw IOException("SoundCloud HLS segment length changed")
        full.copyInto(buffer, offset, withinPart, withinPart + count)
        return count
    }

    private fun loadPartPrefix(
        index: Int,
        part: Part,
        prefixLen: Int,
    ) {
        synchronized(partLock) {
            prefixCache[index]?.let { if (it.size >= prefixLen) return }
        }
        val loaded =
            try {
                fetchPartRange(index, part, 0, prefixLen)
            } catch (_: HlsRangeUnsupportedException) {
                rangeUnsupported = true
                null
            }
        when (loaded) {
            is PartRange.Full -> {
                putCache(index, loaded.bytes)
            }

            is PartRange.Slice -> {
                putPrefixCache(index, loaded.bytes)
            }

            null -> {
                val full = loadPart(index)
                putPrefixCache(index, full.copyOfRange(0, minOf(prefixLen, full.size)))
            }
        }
    }

    private sealed interface PartRange {
        class Slice(
            val bytes: ByteArray,
        ) : PartRange

        class Full(
            val bytes: ByteArray,
        ) : PartRange
    }

    private fun fetchPartRange(
        index: Int,
        part: Part,
        from: Int,
        to: Int,
    ): PartRange {
        checkOpen()
        val expected = to - from
        val request =
            Request
                .Builder()
                .url(part.url)
                .apply {
                    headers.forEach { (name, value) -> header(name, value) }
                    header("Accept", "*/*")
                    header("Accept-Encoding", "identity")
                    header("Range", "bytes=$from-${to - 1}")
                }.build()
        var unsupported = false
        val result =
            withTransientRetries {
                execute(request) { response ->
                    when {
                        response.code == 206 -> {
                            validateHlsSegmentContentType(response.header("Content-Type"))
                            checkSegmentEncoding(response)
                            val range = hlsContentRangePattern.matchEntire(response.header("Content-Range")?.trim().orEmpty())
                            if (range == null ||
                                range.groupValues[1].toIntOrNull() != from ||
                                range.groupValues[2].toIntOrNull() != to - 1 ||
                                range.groupValues[3].toLongOrNull() != part.size
                            ) {
                                unsupported = true
                                return@execute null
                            }
                            val declaredLength = response.header("Content-Length")?.toLongOrNull()
                            if (declaredLength != null && declaredLength != expected.toLong()) {
                                throw HlsRequestException("SoundCloud HLS segment length changed", retryable = false)
                            }
                            val bytes = response.body.byteStream().readNBytes(expected + 1)
                            if (bytes.size > expected) {
                                throw HlsRequestException("SoundCloud HLS segment exceeds its expected range", retryable = false)
                            }
                            if (bytes.size < expected) throw IOException("SoundCloud HLS segment is truncated")
                            PartRange.Slice(bytes)
                        }

                        response.code == 200 -> {
                            validateHlsSegmentContentType(response.header("Content-Type"))
                            checkSegmentEncoding(response)
                            val declaredLength = response.header("Content-Length")?.toLongOrNull()
                            if (declaredLength != null && declaredLength > part.size) {
                                throw HlsRequestException("SoundCloud HLS segment length changed", retryable = false)
                            }
                            val bytes = response.body.byteStream().readNBytes(part.size.toInt() + 1)
                            if (bytes.size > part.size) {
                                throw HlsRequestException("SoundCloud HLS segment exceeds its expected size", retryable = false)
                            }
                            if (bytes.size.toLong() < part.size) {
                                unsupported = true
                                return@execute null
                            }
                            PartRange.Full(bytes)
                        }

                        response.code == 400 || response.code == 405 || response.code == 416 -> {
                            // Accessing a segment with a Range header can be rejected even when the whole segment is available.
                            unsupported = true
                            null
                        }

                        !response.isSuccessful -> {
                            throw hlsStatusException("SoundCloud HLS segment returned", response.code)
                        }

                        else -> {
                            unsupported = true
                            null
                        }
                    }
                }
            }
        if (result != null) return result
        if (unsupported) throw HlsRangeUnsupportedException()
        throw IOException("SoundCloud HLS segment range response is unavailable")
    }

    private fun checkSegmentEncoding(response: Response) {
        val contentEncoding = response.header("Content-Encoding")
        if (contentEncoding != null && !contentEncoding.equals("identity", ignoreCase = true)) {
            throw HlsRequestException(
                "SoundCloud HLS segment has an unsupported content encoding",
                retryable = false,
            )
        }
    }

    private fun fetchPart(index: Int): ByteArray {
        checkOpen()
        val part =
            parts.getOrElse(index) {
                throw HlsRequestException("SoundCloud HLS segment is unavailable", retryable = false)
            }
        val request =
            Request
                .Builder()
                .url(part.url)
                .apply {
                    headers.forEach { (name, value) -> header(name, value) }
                    header("Accept", "*/*")
                    header("Accept-Encoding", "identity")
                }.build()
        return withTransientRetries {
            execute(request) { response ->
                if (!response.isSuccessful) {
                    throw hlsStatusException("SoundCloud HLS segment returned", response.code)
                }
                validateHlsSegmentContentType(response.header("Content-Type"))
                checkSegmentEncoding(response)
                val declaredLength = response.header("Content-Length")?.toLongOrNull()
                if (declaredLength != null && declaredLength != part.size) {
                    throw HlsRequestException("SoundCloud HLS segment length changed", retryable = false)
                }
                val bytes = response.body.byteStream().readNBytes(part.size.toInt() + 1)
                if (bytes.size > part.size) {
                    throw HlsRequestException("SoundCloud HLS segment exceeds its expected size", retryable = false)
                }
                if (bytes.size.toLong() < part.size) throw IOException("SoundCloud HLS segment is truncated")
                bytes
            }
        }
    }

    private fun putCache(
        index: Int,
        bytes: ByteArray,
    ) {
        synchronized(partLock) {
            if (closed) return
            cache[index] = bytes
            while (cache.size > MAX_CACHED_HLS_PARTS || cachedBytes() > MAX_CACHED_HLS_BYTES) {
                if (cache.size <= 1) break
                val oldest = cache.entries.firstOrNull { it.key != index }?.key ?: break
                cache.remove(oldest)
            }
        }
    }

    private fun cachedBytes(): Long = cache.values.sumOf { it.size.toLong() }

    private fun putPrefixCache(
        index: Int,
        bytes: ByteArray,
    ) {
        synchronized(partLock) {
            if (closed) return
            prefixCache[index] = bytes
            while (prefixCache.values.sumOf { it.size.toLong() } > MAX_CACHED_HLS_PREFIX_BYTES && prefixCache.size > 1) {
                val oldest = prefixCache.entries.firstOrNull()?.key ?: break
                prefixCache.remove(oldest)
            }
        }
    }

    private fun <T> withTransientRetries(block: () -> T): T {
        var lastError: IOException? = null
        for (attempt in 0..MAX_HLS_TRANSIENT_RETRIES) {
            checkOpen()
            try {
                return block()
            } catch (error: IOException) {
                checkOpen()
                lastError = error
                if (!isRetryable(error) || attempt == MAX_HLS_TRANSIENT_RETRIES) throw error
                awaitRetry(attempt + 1)
            }
        }
        throw lastError ?: IOException("SoundCloud HLS request failed")
    }

    private fun isRetryable(error: IOException): Boolean =
        when (error) {
            is HlsRequestException -> error.retryable
            else -> true
        }

    private fun hlsStatusException(
        prefix: String,
        status: Int,
    ): HlsRequestException =
        HlsRequestException(
            "$prefix $status",
            retryable = status in 500..599,
            playbackHttpStatusCode = status,
        )

    private fun awaitRetry(attempt: Int) {
        val delayMs = (HLS_RETRY_BASE_DELAY_MS shl (attempt - 1)).coerceAtMost(HLS_RETRY_MAX_DELAY_MS)
        val deadlineNanos = System.nanoTime() + delayMs * 1_000_000L
        synchronized(retryLock) {
            while (!closed) {
                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) break
                val waitMs = (remainingNanos / 1_000_000L).coerceAtLeast(1L)
                try {
                    retryLock.wait(waitMs)
                } catch (error: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("SoundCloud HLS retry interrupted", error)
                }
            }
        }
        checkOpen()
    }

    private inline fun <T> execute(
        request: Request,
        block: (Response) -> T,
    ): T {
        checkOpen()
        val call = client.newCall(request)
        synchronized(activeCalls) {
            if (closed) {
                call.cancel()
                throw IOException("SoundCloud media stream is closed")
            }
            activeCalls += call
        }
        try {
            call.execute().use { response ->
                if (closed) throw IOException("SoundCloud media stream is closed")
                return block(response)
            }
        } catch (error: IOException) {
            if (closed) throw IOException("SoundCloud media stream is closed", error)
            throw error
        } finally {
            synchronized(activeCalls) { activeCalls -= call }
        }
    }

    private fun checkOpen() {
        if (closed) throw IOException("SoundCloud media stream is closed")
    }

    private fun recordFailure(error: IOException): IOException {
        if (!closed) failure = error
        return error
    }

    private fun asIOException(
        error: Throwable?,
        message: String,
    ): IOException =
        when (error) {
            is IOException -> error
            null -> IOException(message)
            else -> IOException(message, error)
        }
}

private class HlsRequestException(
    message: String,
    val retryable: Boolean,
    override val playbackHttpStatusCode: Int? = null,
    cause: Throwable? = null,
) : IOException(message, cause),
    PlaybackHttpStatusCarrier

private class HlsRangeUnsupportedException : Exception()
