package com.metrolist.shared.playback.ffmpeg

import com.metrolist.shared.playback.hasIntactAudioContainer
import com.metrolist.shared.playback.opus.OpusMp4Remuxer
import com.metrolist.shared.storage.FRAGMENTED_MP4_HEADER_BYTES
import com.metrolist.shared.storage.hasOpusMp4SampleEntry
import com.sun.net.httpserver.HttpServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioDecoderTest {
    @Test
    fun containerCheckAcceptsWholeFilesAndRejectsDamagedOnes() {
        val file = File.createTempFile("container", ".tmp")
        try {
            fun isIntact(bytes: ByteArray): Boolean {
                file.writeBytes(bytes)
                return hasIntactAudioContainer(file)
            }
            for (name in listOf("aac-140.m4a", "opus-251.webm")) {
                val whole = javaClass.getResourceAsStream("/ffmpeg/$name")!!.use { it.readBytes() }
                // The check reads boundaries, not audio, so the damage starts before the fixture's single mdat box.
                val damagedTail = whole.copyOf(1000) + ByteArray(whole.size - 1000) { (it * 37 + 5).toByte() }

                assertTrue(isIntact(whole), name)
                assertFalse(isIntact(whole.copyOf(whole.size - 5)), "$name truncated")
                assertFalse(isIntact(damagedTail), "$name mixed with other bytes")
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun detectsRemuxedOpusInCacheHeadersWithoutRejectingAac() {
        val opus = javaClass.getResourceAsStream("/ffmpeg/opus-251.webm")!!.use { OpusMp4Remuxer.remux(it.readBytes()) }
        // Sample tables can extend past the prefix read during cache lookup.
        assertTrue(hasOpusMp4SampleEntry(opus.copyOfRange(0, 1024)))
        assertTrue(hasOpusMp4SampleEntry(opus))
        val aac = javaClass.getResourceAsStream("/ffmpeg/aac-140.m4a")!!.use { it.readNBytes(FRAGMENTED_MP4_HEADER_BYTES) }
        assertFalse(hasOpusMp4SampleEntry(aac))
        assertFalse(hasOpusMp4SampleEntry(aac + "Opus".encodeToByteArray()))
        for (size in listOf(0, 1, 8, 32, 128)) {
            assertFalse(hasOpusMp4SampleEntry(opus.copyOfRange(0, size)))
        }
    }

    @Test(timeout = 30_000)
    fun releaseWaitsForTheGrabbedFrameConsumer() {
        val grabbed = CountDownLatch(1)
        val finishCopy = CountDownLatch(1)
        val releaseStarted = CountDownLatch(1)
        val released = CountDownLatch(1)
        val pcm = AtomicReference<ByteArray?>()
        val failure = AtomicReference<Throwable?>()
        lateinit var decoder: AudioDecoder
        decoder =
            AudioDecoder(javaClass.getResourceAsStream("/ffmpeg/opus-251.webm")!!, 0) { samples ->
                grabbed.countDown()
                check(finishCopy.await(5, TimeUnit.SECONDS))
                check(decoder.frameGrabber.started)
                copyPcmSamples(samples)
            }
        val reader =
            thread {
                runCatching { pcm.set(decoder.readPCMFrame()) }.onFailure(failure::set)
            }
        var closer: Thread? = null
        try {
            assertTrue(grabbed.await(5, TimeUnit.SECONDS))
            closer =
                thread {
                    releaseStarted.countDown()
                    decoder.close()
                    released.countDown()
                }
            assertTrue(releaseStarted.await(5, TimeUnit.SECONDS))
            assertFalse(released.await(100, TimeUnit.MILLISECONDS))
        } finally {
            finishCopy.countDown()
            reader.join(5_000)
            closer?.join(5_000) ?: decoder.close()
        }
        assertEquals(null, failure.get())
        assertTrue(pcm.get()!!.isNotEmpty())
        assertEquals(0L, released.count)
    }

    @Test(timeout = 30_000)
    fun decodesYoutubeAudioContainersThroughStreamInput() {
        for ((name, sampleRate) in listOf("opus-251.webm" to 48_000, "aac-140.m4a" to 44_100)) {
            javaClass.getResourceAsStream("/ffmpeg/$name")!!.use { input ->
                assertPcm(name, AudioDecoder(input, maximumSize = 0), sampleRate)
            }
        }
        // A gapless handover decodes the next song at the current output's rate.
        for ((name, sampleRate) in listOf("opus-251.webm" to 44_100, "aac-140.m4a" to 48_000)) {
            javaClass.getResourceAsStream("/ffmpeg/$name")!!.use { input ->
                assertPcm(name, AudioDecoder(input, maximumSize = 0, outputFormat = AudioOutputFormat(sampleRate, 2)), sampleRate)
            }
        }
    }

    @Test(timeout = 30_000)
    fun decodesHlsAacThroughHttpPlaylistAndSegments() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                val bytes = javaClass.getResourceAsStream("/ffmpeg${exchange.requestURI.path}")!!.use { it.readBytes() }
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
        try {
            assertPcm("hls.m3u8", AudioDecoder("http://127.0.0.1:${server.address.port}/hls.m3u8"), 44_100)
        } finally {
            server.stop(0)
        }
    }

    @Test(timeout = 30_000)
    fun decodesSoundCloudProgressiveThroughProxyAwareRangeInput() {
        val audio = javaClass.getResourceAsStream("/ffmpeg/aac-140.m4a")!!.use { it.readBytes() }
        val ranges = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/progressive") { exchange ->
            exchange.use {
                val range = exchange.requestHeaders.getFirst("Range").orEmpty()
                ranges += range
                exchange.responseHeaders.add("Content-Type", "audio/mp4")
                if (range.isEmpty()) {
                    exchange.sendResponseHeaders(200, audio.size.toLong())
                    exchange.responseBody.write(audio)
                } else {
                    val values = range.removePrefix("bytes=").split("-")
                    val start = values[0].toInt()
                    val end = minOf(values[1].toIntOrNull() ?: (audio.size - 1), audio.size - 1)
                    exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${audio.size}")
                    exchange.sendResponseHeaders(206, (end - start + 1).toLong())
                    exchange.responseBody.write(audio, start, end - start + 1)
                }
            }
        }
        server.start()
        try {
            val client = soundCloudMediaHttpClient { it.host == "127.0.0.1" }
            val stream =
                HttpRangeInputStream(
                    httpClient = client,
                    url = "http://127.0.0.1:${server.address.port}/progressive",
                    requestHeaders = emptyMap(),
                    mediaSize = audio.size.toLong(),
                    chunkSize = 16_384,
                    prefetchAhead = true,
                )
            assertPcm("soundcloud-progressive", AudioDecoder(stream, audio.size), 44_100)
            assertTrue(ranges.isNotEmpty())
            assertTrue(ranges.all { it.startsWith("bytes=") })
        } finally {
            server.stop(0)
        }
    }

    @Test(timeout = 30_000)
    fun decodesSoundCloudHlsThroughProxyAwareInputAndSeeks() {
        val playlist = javaClass.getResourceAsStream("/ffmpeg/hls.m3u8")!!.use { it.readBytes().decodeToString() }
        val segments =
            (0..2).associateWith { index ->
                javaClass.getResourceAsStream("/ffmpeg/hls-$index.ts")!!.use { it.readBytes() }
            }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                when (exchange.requestURI.path) {
                    "/hls/master.m3u8" -> {
                        exchange.responseHeaders.add("Location", "/cdn/master.m3u8")
                        exchange.sendResponseHeaders(302, -1)
                        return@use
                    }

                    "/cdn/master.m3u8" -> {
                        val body = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=128000\nvariant.m3u8\n".encodeToByteArray()
                        exchange.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                        exchange.sendResponseHeaders(200, body.size.toLong())
                        exchange.responseBody.write(body)
                        return@use
                    }

                    "/cdn/variant.m3u8" -> {
                        val body = playlist.encodeToByteArray()
                        exchange.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                        exchange.sendResponseHeaders(200, body.size.toLong())
                        exchange.responseBody.write(body)
                        return@use
                    }
                }
                val path = exchange.requestURI.path
                if (!path.startsWith("/cdn/hls-")) {
                    exchange.sendResponseHeaders(404, -1)
                    return@use
                }
                val index = path.removePrefix("/cdn/hls-").removeSuffix(".ts").toIntOrNull()
                val bytes = index?.let(segments::get) ?: error("Unexpected path $path")
                exchange.responseHeaders.add("Content-Type", "video/mp2t")
                if (exchange.requestMethod == "HEAD") {
                    // Force the proxy-aware HLS probe through its one-byte Range fallback.
                    exchange.sendResponseHeaders(405, -1)
                    return@use
                }
                if (exchange.requestHeaders.getFirst("Range") == "bytes=0-0") {
                    exchange.responseHeaders.add("Content-Range", "bytes 0-0/${bytes.size}")
                    exchange.sendResponseHeaders(206, 1)
                    exchange.responseBody.write(bytes[0].toInt())
                    return@use
                }
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
        try {
            val client = soundCloudMediaHttpClient { it.host == "127.0.0.1" }
            val url = "http://127.0.0.1:${server.address.port}/hls/master.m3u8"
            val stream = SoundCloudHlsInputStream(url, emptyMap(), client)
            assertPcm("soundcloud-hls", AudioDecoder(stream, Int.MAX_VALUE - 8), 44_100)

            val seekStream = SoundCloudHlsInputStream(url, emptyMap(), client)
            val seekDecoder = AudioDecoder(seekStream, Int.MAX_VALUE - 8)
            try {
                assertEquals(44_100, seekDecoder.sampleRate)
                repeat(10) { assertTrue(seekDecoder.readPCMFrame() != null) }
                val beforeSeekMs = seekDecoder.getCurrentPosition()
                seekDecoder.seekTo(1_200)
                val seekPositionMs = seekDecoder.getCurrentPosition()
                var samples = 0L
                while (true) {
                    val pcm = seekDecoder.readPCMFrame() ?: break
                    samples += pcm.size / (Short.SIZE_BYTES * seekDecoder.audioChannels)
                }
                val seconds = samples.toDouble() / seekDecoder.sampleRate
                assertTrue(seekPositionMs > beforeSeekMs, "SoundCloud HLS seek did not advance: $beforeSeekMs -> $seekPositionMs")
                assertTrue(seconds in 0.6..1.0, "SoundCloud HLS seek decoded $seconds seconds instead of about 0.8")
            } finally {
                seekDecoder.close()
            }
        } finally {
            server.stop(0)
        }
    }

    @Test(timeout = 30_000)
    fun decodesSoundCloudFmp4HlsThroughInitMapAndSegments() {
        fun resourceBytes(name: String): ByteArray = javaClass.getResourceAsStream("/ffmpeg/$name")!!.use { it.readBytes() }
        val playlist = resourceBytes("hls-fmp4.m3u8").decodeToString()
        val parts =
            mapOf(
                "/hls-fmp4-init.mp4" to resourceBytes("hls-fmp4-init.mp4"),
                "/hls-fmp4-0.m4s" to resourceBytes("hls-fmp4-0.m4s"),
                "/hls-fmp4-1.m4s" to resourceBytes("hls-fmp4-1.m4s"),
                "/hls-fmp4-2.m4s" to resourceBytes("hls-fmp4-2.m4s"),
            )
        val requested = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                val path = exchange.requestURI.path
                if (path == "/hls-fmp4.m3u8") {
                    val body = playlist.encodeToByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.write(body)
                    return@use
                }
                val bytes = parts[path]
                if (bytes == null) {
                    exchange.sendResponseHeaders(404, -1)
                    return@use
                }
                requested += path
                exchange.responseHeaders.add("Content-Type", "audio/mp4")
                if (exchange.requestMethod == "HEAD") {
                    exchange.responseHeaders.add("Content-Length", bytes.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                    return@use
                }
                if (exchange.requestHeaders.getFirst("Range") == "bytes=0-0") {
                    exchange.responseHeaders.add("Content-Range", "bytes 0-0/${bytes.size}")
                    exchange.sendResponseHeaders(206, 1)
                    exchange.responseBody.write(bytes[0].toInt())
                    return@use
                }
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
        try {
            val client = soundCloudMediaHttpClient { it.host == "127.0.0.1" }
            val url = "http://127.0.0.1:${server.address.port}/hls-fmp4.m3u8"
            val stream = SoundCloudHlsInputStream(url, emptyMap(), client)
            assertPcm("soundcloud-hls-fmp4", AudioDecoder(stream, Int.MAX_VALUE - 8), 44_100)
            assertTrue(requested.containsAll(parts.keys))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun soundCloudMediaClientRejectsUntrustedRedirect() {
        val secretHits = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                if (exchange.requestURI.path == "/start") {
                    exchange.responseHeaders.add("Location", "http://localhost:${server.address.port}/secret")
                    exchange.sendResponseHeaders(302, -1)
                } else {
                    secretHits.incrementAndGet()
                    exchange.sendResponseHeaders(200, 0)
                }
            }
        }
        server.start()
        try {
            val client = soundCloudMediaHttpClient { it.host == "127.0.0.1" }
            val untrustedSource = Request.Builder().url("https://untrusted.example/start").build()
            assertFailsWith<IOException> { client.newCall(untrustedSource).execute().use {} }
            val request = Request.Builder().url("http://127.0.0.1:${server.address.port}/start").build()
            assertFailsWith<IOException> { client.newCall(request).execute().use {} }
            assertEquals(0, secretHits.get())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun soundCloudEndpointValidationOnlyTrustsSoundCloudHttpsHosts() {
        assertTrue(isTrustedSoundCloudMediaEndpoint("https://cf-media.sndcdn.com/stream".toHttpUrl()))
        assertTrue(isTrustedSoundCloudMediaEndpoint("https://cf-hls-media.sndcdn.com/playlist/abc/playlist.m3u8".toHttpUrl()))
        assertTrue(isTrustedSoundCloudMediaEndpoint("https://api-v2.soundcloud.com/media/abc".toHttpUrl()))
        val aacHls = "https://playback.media-streaming.soundcloud.cloud/playlist/abc/playlist.m3u8?token=1"
        assertTrue(isTrustedSoundCloudMediaEndpoint(aacHls.toHttpUrl()))
        assertTrue(isTrustedSoundCloudMediaUrl(aacHls))
        assertFalse(isTrustedSoundCloudMediaEndpoint("http://cf-media.sndcdn.com/stream".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaEndpoint("https://cf-media.sndcdn.com.evil.example/stream".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaEndpoint("https://evilsndcdn.com/stream".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaEndpoint("https://user@cf-media.sndcdn.com/stream".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaEndpoint("https://cf-media.sndcdn.com:8443/stream".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaEndpoint("http://playback.media-streaming.soundcloud.cloud/playlist/abc.m3u8".toHttpUrl()))
        assertFalse(
            isTrustedSoundCloudMediaEndpoint("https://user@playback.media-streaming.soundcloud.cloud/playlist/abc.m3u8".toHttpUrl()),
        )
        assertFalse(
            isTrustedSoundCloudMediaEndpoint("https://playback.media-streaming.soundcloud.cloud:8443/playlist/abc.m3u8".toHttpUrl()),
        )
        assertFalse(
            isTrustedSoundCloudMediaEndpoint("https://playback.media-streaming.soundcloud.cloud.evil.example/playlist.m3u8".toHttpUrl()),
        )
        assertFalse(isTrustedSoundCloudMediaEndpoint("https://evil.playback.media-streaming.soundcloud.cloud/playlist.m3u8".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaEndpoint("https://media-streaming.soundcloud.cloud/playlist.m3u8".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaEndpoint("https://soundcloud.cloud/playlist.m3u8".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaEndpoint("https://random.soundcloud.cloud/playlist.m3u8".toHttpUrl()))
        assertFalse(isTrustedSoundCloudMediaUrl("https://random.soundcloud.cloud/playlist.m3u8"))
    }

    @Test(timeout = 30_000)
    fun retriesTransientSoundCloudHlsPlaylistProbeAndSegmentFailures() {
        val playlist = javaClass.getResourceAsStream("/ffmpeg/hls.m3u8")!!.use { it.readBytes().decodeToString() }
        val segments =
            (0..2).associateWith { index ->
                javaClass.getResourceAsStream("/ffmpeg/hls-$index.ts")!!.use { it.readBytes() }
            }
        val playlistRequests = AtomicInteger()
        val probeRequests = AtomicInteger()
        val segmentRequests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                val path = exchange.requestURI.path
                if (path == "/hls.m3u8") {
                    if (playlistRequests.getAndIncrement() == 0) {
                        exchange.sendResponseHeaders(503, -1)
                        return@use
                    }
                    val body = playlist.encodeToByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.write(body)
                    return@use
                }
                val index = path.removePrefix("/hls-").removeSuffix(".ts").toIntOrNull()
                val bytes = index?.let(segments::get)
                if (bytes == null) {
                    exchange.sendResponseHeaders(404, -1)
                    return@use
                }
                val isProbe =
                    exchange.requestMethod == "HEAD" ||
                        exchange.requestHeaders.getFirst("Range") == "bytes=0-0"
                if (isProbe) {
                    if (index == 2 && probeRequests.getAndIncrement() < 2) {
                        exchange.sendResponseHeaders(503, -1)
                        return@use
                    }
                    exchange.responseHeaders.add("Content-Type", "video/mp2t")
                    if (exchange.requestMethod == "HEAD") {
                        exchange.responseHeaders.add("Content-Length", bytes.size.toString())
                        exchange.sendResponseHeaders(200, -1)
                        return@use
                    }
                    exchange.responseHeaders.add("Content-Range", "bytes 0-0/${bytes.size}")
                    exchange.sendResponseHeaders(206, 1)
                    exchange.responseBody.write(bytes[0].toInt())
                    return@use
                }
                if (index == 2) {
                    val attempt = segmentRequests.getAndIncrement()
                    if (attempt == 0) {
                        exchange.sendResponseHeaders(503, -1)
                        return@use
                    }
                    if (attempt == 1) {
                        exchange.responseHeaders.add("Content-Type", "video/mp2t")
                        exchange.sendResponseHeaders(200, bytes.size.toLong())
                        exchange.responseBody.write(bytes, 0, bytes.size / 3)
                        return@use
                    }
                }
                exchange.responseHeaders.add("Content-Type", "video/mp2t")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
        try {
            val client = soundCloudMediaHttpClient { it.host == "127.0.0.1" }
            val stream =
                SoundCloudHlsInputStream(
                    "http://127.0.0.1:${server.address.port}/hls.m3u8",
                    emptyMap(),
                    client,
                )
            try {
                assertPcm("soundcloud-hls-retry", AudioDecoder(stream, Int.MAX_VALUE - 8), 44_100)
            } finally {
                stream.close()
            }
            assertTrue(playlistRequests.get() >= 2)
            assertTrue(probeRequests.get() >= 3)
            assertTrue(segmentRequests.get() >= 3)
        } finally {
            server.stop(0)
        }
    }

    @Test(timeout = 30_000)
    fun doesNotRetryStrictSoundCloudHlsProbeNotFound() {
        val playlist = javaClass.getResourceAsStream("/ffmpeg/hls.m3u8")!!.use { it.readBytes().decodeToString() }
        val segments =
            (0..2).associateWith { index ->
                javaClass.getResourceAsStream("/ffmpeg/hls-$index.ts")!!.use { it.readBytes() }
            }
        val strictRequests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                val path = exchange.requestURI.path
                if (path == "/hls.m3u8") {
                    val body = playlist.encodeToByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/vnd.apple.mpegurl")
                    exchange.sendResponseHeaders(200, body.size.toLong())
                    exchange.responseBody.write(body)
                    return@use
                }
                val index = path.removePrefix("/hls-").removeSuffix(".ts").toIntOrNull()
                val bytes = index?.let(segments::get)
                if (bytes == null || index == 1) {
                    strictRequests.incrementAndGet()
                    exchange.sendResponseHeaders(404, -1)
                    return@use
                }
                exchange.responseHeaders.add("Content-Type", "video/mp2t")
                if (exchange.requestMethod == "HEAD") {
                    exchange.responseHeaders.add("Content-Length", bytes.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                    return@use
                }
                if (exchange.requestHeaders.getFirst("Range") == "bytes=0-0") {
                    exchange.responseHeaders.add("Content-Range", "bytes 0-0/${bytes.size}")
                    exchange.sendResponseHeaders(206, 1)
                    exchange.responseBody.write(bytes[0].toInt())
                    return@use
                }
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
        }
        server.start()
        try {
            val client = soundCloudMediaHttpClient { it.host == "127.0.0.1" }
            val stream =
                SoundCloudHlsInputStream(
                    "http://127.0.0.1:${server.address.port}/hls.m3u8",
                    emptyMap(),
                    client,
                )
            try {
                assertFailsWith<IOException> { stream.mediaSize }
                assertTrue(strictRequests.get() in 1..2)
            } finally {
                stream.close()
            }
        } finally {
            server.stop(0)
        }
    }

    private fun assertPcm(
        name: String,
        decoder: AudioDecoder,
        sampleRate: Int,
    ) {
        try {
            assertEquals(sampleRate, decoder.sampleRate)
            assertEquals(2, decoder.audioChannels)
            var count = 0L
            var energy = 0.0
            val digest = MessageDigest.getInstance("SHA-256")
            while (true) {
                val pcm = decoder.readPCMFrame() ?: break
                assertEquals(0, pcm.size % (Short.SIZE_BYTES * decoder.audioChannels))
                digest.update(pcm)
                val samples = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                while (samples.hasRemaining()) {
                    val sample = samples.get().toDouble()
                    energy += sample * sample
                    count++
                }
                assertTrue(count < sampleRate * 3L * decoder.audioChannels, "$name did not reach EOF")
            }
            val seconds = count.toDouble() / (sampleRate * decoder.audioChannels)
            assertTrue(abs(seconds - 2.0) < 0.06, "$name decoded $seconds seconds instead of 2")
            val rms = sqrt(energy / count) / Short.MAX_VALUE
            assertTrue(rms in 0.04..0.09, "$name decoded silent or corrupt PCM: RMS=$rms")
            val sha256 = digest.digest().joinToString("") { "%02x".format(it) }
            println("$name: samples=$count seconds=$seconds rms=$rms sha256=$sha256")
        } finally {
            decoder.close()
        }
    }
}
