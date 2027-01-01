package com.metrolist.shared.uncensor

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SoundCloudStreamResolverTest {
    private val playlistUrl = "https://cf-hls-media.sndcdn.com/playlist/abc.m3u8?Policy=token"

    @Test
    fun parseHlsPlaylistResolvesRelativeSegmentUrls() {
        val body =
            """
            #EXTM3U
            #EXT-X-VERSION:6
            #EXT-X-TARGETDURATION:10
            #EXTINF:10.0,
            seg-0.aac
            #EXTINF:10.0,
            /segments/seg-1.aac?token=1
            #EXTINF:10.0,
            https://cdn.example.com/seg-2.aac
            #EXT-X-ENDLIST
            """.trimIndent()
        assertEquals(
            listOf(
                "https://cf-hls-media.sndcdn.com/playlist/seg-0.aac",
                "https://cf-hls-media.sndcdn.com/segments/seg-1.aac?token=1",
                "https://cdn.example.com/seg-2.aac",
            ),
            parseHlsPlaylist(playlistUrl, body),
        )
    }

    @Test
    fun parseHlsPlaylistRejectsEncryptionAndByteRanges() {
        val encrypted =
            """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="https://example.com/key"
            #EXTINF:10.0,
            seg-0.aac
            """.trimIndent()
        assertFailsWith<IllegalArgumentException> { parseHlsPlaylist(playlistUrl, encrypted) }

        val byteRange =
            """
            #EXTM3U
            #EXT-X-BYTERANGE:100@0
            #EXTINF:10.0,
            seg-0.aac
            """.trimIndent()
        assertFailsWith<IllegalArgumentException> { parseHlsPlaylist(playlistUrl, byteRange) }
    }

    @Test
    fun parseHlsPlaylistFailsBeyondTwoThousandSegments() {
        val segments = (1..MAX_HLS_SEGMENTS).joinToString("\n") { index -> "#EXTINF:1.0,\nseg-$index.aac" }
        assertEquals(MAX_HLS_SEGMENTS, parseHlsPlaylist(playlistUrl, "#EXTM3U\n$segments").size)

        val tooMany = (1..MAX_HLS_SEGMENTS + 1).joinToString("\n") { index -> "#EXTINF:1.0,\nseg-$index.aac" }
        assertFailsWith<IllegalArgumentException> { parseHlsPlaylist(playlistUrl, "#EXTM3U\n$tooMany") }
    }

    @Test
    fun validateDownloadedRejectsHtmlAndTruncatedResponses() {
        assertFalse(validateDownloaded(100L, 100L, "text/html; charset=utf-8"))
        assertFalse(validateDownloaded(100L, 100L, "TEXT/HTML"))
        assertTrue(validateDownloaded(100L, 100L, "audio/mpeg"))
        assertFalse(validateDownloaded(100L, 99L, "audio/mpeg"))
        assertTrue(validateDownloaded(null, 100L, "audio/mpeg"))
        assertFalse(validateDownloaded(null, 0L, "audio/mpeg"))
        assertTrue(validateDownloaded(100L, 100L, null))
    }

    @Test
    fun streamExpiryIsAnchoredToCacheFetchTime() {
        val fetchedAtMs = 1_000_000L
        val expiry = SoundCloudStreamResolver.cacheExpiresAt(fetchedAtMs)
        assertEquals(fetchedAtMs + 4L * 60L * 1000L, expiry.toEpochMilliseconds())
        assertEquals(expiry, SoundCloudStreamResolver.cacheExpiresAt(fetchedAtMs))
    }

    @Test
    fun policyRejectsSnipBlockAndSnippedPreviews() {
        assertTrue(SoundCloudStreamPolicy.isRejectedTrackPolicy("SNIP"))
        assertTrue(SoundCloudStreamPolicy.isRejectedTrackPolicy(" block "))
        assertFalse(SoundCloudStreamPolicy.isRejectedTrackPolicy("ALLOW"))
        assertFalse(SoundCloudStreamPolicy.isRejectedTrackPolicy(null))

        val url = "https://cf-media.sndcdn.com/track.audio?token=1"
        assertTrue(SoundCloudStreamPolicy.isPlayableTranscoding(url, "progressive", snipped = false))
        assertTrue(SoundCloudStreamPolicy.isPlayableTranscoding(url, "HLS", snipped = false))
        assertFalse(SoundCloudStreamPolicy.isPlayableTranscoding(url, "progressive", snipped = true))
        assertFalse(SoundCloudStreamPolicy.isPlayableTranscoding(url, "encrypted", snipped = false))
        assertFalse(SoundCloudStreamPolicy.isPlayableTranscoding("", "progressive", snipped = false))
    }

    @Test
    fun hlsProtocolIsDetectedEvenWithMpegMimeAndNoUrlSuffix() {
        assertTrue(
            SoundCloudStreamPolicy.isHlsStream(
                protocol = "hls",
                mimeType = "audio/mpeg",
                streamUrl = "https://playback.media-streaming.soundcloud.cloud/stream?token=1",
            ),
        )
        assertTrue(
            SoundCloudStreamPolicy.isHlsStream(
                protocol = "progressive",
                mimeType = "application/vnd.apple.mpegurl",
                streamUrl = "https://cf-media.sndcdn.com/stream",
            ),
        )
        assertTrue(
            SoundCloudStreamPolicy.isHlsStream(
                protocol = "progressive",
                mimeType = "audio/mpeg",
                streamUrl = "https://cf-hls-media.sndcdn.com/playlist.m3u8?token=1",
            ),
        )
        assertFalse(
            SoundCloudStreamPolicy.isHlsStream(
                protocol = "progressive",
                mimeType = "audio/mpeg",
                streamUrl = "https://cf-media.sndcdn.com/track.audio?token=1",
            ),
        )
    }
}
