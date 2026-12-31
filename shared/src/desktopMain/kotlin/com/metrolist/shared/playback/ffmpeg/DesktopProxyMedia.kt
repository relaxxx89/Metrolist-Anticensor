package com.metrolist.shared.playback.ffmpeg

import com.metrolist.shared.network.configuredDesktopProxy
import com.metrolist.shared.network.sharedOkHttpClient
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

private const val FFMPEG_LOCAL_PROTOCOL_WHITELIST = "file,pipe"
private const val FFMPEG_REMOTE_PROTOCOL_WHITELIST = "none"
private const val PROBE_RANGE = "bytes=0-0"
private val contentRangeTotalPattern = Regex("""bytes\s+[0-9]+-[0-9]+/([0-9]+|\*)""", RegexOption.IGNORE_CASE)

internal class OpenedProxyMediaInput(
    val stream: InputStream,
    val seekable: Boolean,
)

/**
 * True when the built-in desktop proxy is enabled (HTTP, SOCKS5 or invalid). Remote HTTP(S) media
 * must then use OkHttp so FFmpeg can never bypass the proxy or receive proxy credentials.
 * Invalid settings still route through OkHttp, whose selector fails closed for non-local hosts.
 */
internal fun desktopProxyRequiresOkHttpMedia(): Boolean =
    try {
        configuredDesktopProxy() != null
    } catch (_: IOException) {
        true
    }

/** Network protocols stay blocked for every FFmpeg input while the built-in proxy is enabled or invalid. */
internal fun desktopProxyProtocolWhitelist(inputStream: InputStream?): String? =
    when {
        !desktopProxyRequiresOkHttpMedia() -> null
        inputStream != null && isRemoteMediaInputStream(inputStream) -> FFMPEG_REMOTE_PROTOCOL_WHITELIST
        else -> FFMPEG_LOCAL_PROTOCOL_WHITELIST
    }

private fun isRemoteMediaInputStream(stream: InputStream): Boolean =
    stream is HttpRangeInputStream ||
        stream is SabrInputStream ||
        stream is ProxyMediaStreamInput ||
        stream is LoopingVideoInput ||
        stream is SoundCloudHlsInputStream

/**
 * Opens remote media through the proxy-aware OkHttp client when the built-in proxy is enabled or
 * invalid. Range-capable servers reuse the existing chunked [HttpRangeInputStream]; servers ignoring
 * Range stream sequentially from the probe response. Nested playlist access is blocked by the
 * FFmpeg protocol whitelist installed before `avformat_open_input`.
 */
internal fun openDesktopProxyMediaInput(
    url: String,
    headers: Map<String, String>,
    chunkSize: Int,
    prefetchAhead: Boolean = true,
): OpenedProxyMediaInput {
    if (isHlsMediaUrl(url)) {
        throw IOException("HLS playback cannot be routed through the desktop proxy")
    }
    val client = proxyMediaHttpClient(url)
    val request =
        Request
            .Builder()
            .url(url)
            .apply {
                headers.forEach { (name, value) -> header(name, value) }
                header("Accept", "*/*")
                header("Accept-Encoding", "identity")
                header("Range", PROBE_RANGE)
            }.build()
    val call = client.newCall(request)
    val response =
        try {
            call.execute()
        } catch (error: IOException) {
            call.cancel()
            throw error
        }
    var handedOff = false
    try {
        if (response.header("Content-Type").orEmpty().contains("mpegurl", ignoreCase = true)) {
            throw IOException("HLS playback cannot be routed through the desktop proxy")
        }
        when (response.code) {
            206 -> {
                val total = parseContentRangeTotal(response.header("Content-Range"))
                val stream =
                    HttpRangeInputStream(
                        httpClient = client,
                        url = url,
                        requestHeaders = headers,
                        mediaSize = total ?: 0L,
                        chunkSize = chunkSize,
                        prefetchAhead = prefetchAhead,
                    )
                return OpenedProxyMediaInput(stream, seekable = true)
            }

            200 -> {
                val mediaSize = response.body.contentLength().takeIf { it >= 0L }
                val stream = ProxyMediaStreamInput(call, response, mediaSize)
                handedOff = true
                return OpenedProxyMediaInput(stream, seekable = false)
            }

            else -> {
                throw HttpMediaStatusException(response.code, response.header("Retry-After"))
            }
        }
    } finally {
        if (!handedOff) response.close()
    }
}

private fun proxyMediaHttpClient(url: String): OkHttpClient {
    val httpUrl = url.toHttpUrlOrNull() ?: return sharedOkHttpClient
    return when {
        isTrustedDirectMediaEndpoint(httpUrl) -> directMediaHttpClient
        isTrustedSoundCloudMediaEndpoint(httpUrl) -> soundCloudMediaClient
        else -> sharedOkHttpClient
    }
}

private fun isHlsMediaUrl(url: String): Boolean {
    val httpUrl = url.toHttpUrlOrNull() ?: return false
    val path = httpUrl.encodedPath
    return path.endsWith(".m3u8", ignoreCase = true) ||
        path.contains("/hls_playlist/", ignoreCase = true) ||
        path.contains("/hls_variant/", ignoreCase = true)
}

private fun parseContentRangeTotal(header: String?): Long? {
    val value = contentRangeTotalPattern.matchEntire(header?.trim().orEmpty())?.groupValues?.get(1) ?: return null
    return value.takeUnless { it == "*" }?.toLongOrNull()
}

/** Sequential OkHttp media stream used only when the server ignored the probe's Range header. */
private class ProxyMediaStreamInput(
    private val call: Call,
    response: Response,
    override val mediaSize: Long?,
) : InputStream(),
    SeekableMediaInput,
    PlaybackPositionInput {
    private val lock = Any()
    private val source = response.body.byteStream()

    @Volatile
    private var closed = false

    @Volatile
    private var eof = false

    @Volatile
    private var failure: Throwable? = null

    @Volatile
    private var position = 0L

    override val mediaPosition: Long
        get() = position

    override val streamFailure: Throwable?
        get() = failure

    override fun read(): Int {
        val single = ByteArray(1)
        return if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 0xff
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkBounds(buffer, offset, length)
        if (length == 0) return 0
        synchronized(lock) {
            if (closed) throw IOException("Proxy media stream is closed")
            if (eof) return -1
        }
        val count =
            try {
                source.read(buffer, offset, length)
            } catch (error: IOException) {
                if (!closed) failure = error
                throw error
            }
        if (count < 0) {
            synchronized(lock) { eof = true }
            return -1
        }
        if (count > 0) {
            synchronized(lock) { position += count }
        }
        return count
    }

    override fun readAtMediaPosition(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (position != mediaPosition) throw IOException("Proxy media stream is not seekable")
        return read(buffer, offset, length)
    }

    override fun seekToMediaPosition(position: Long): Long {
        if (position != mediaPosition) throw IOException("Proxy media stream is not seekable")
        return position
    }

    override fun updatePlaybackPosition(positionMs: Long) = Unit

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
        }
        call.cancel()
        val _ = runCatching { source.close() }
    }
}
