package com.metrolist.android.uncensor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SoundCloudValidationTest {
    @Test
    fun resolveCacheExpiresFourMinutesAfterFetchWithoutSliding() {
        val fetchedAt = 1_000_000L
        val expiry = fetchedAt + 4 * 60 * 1_000L

        assertEquals(expiry, SoundCloudValidation.resolveExpiryEpochMs(fetchedAt))
        assertTrue(SoundCloudValidation.isResolveCacheFresh(fetchedAt, fetchedAt))
        assertTrue(SoundCloudValidation.isResolveCacheFresh(fetchedAt, expiry - 1L))
        assertFalse(SoundCloudValidation.isResolveCacheFresh(fetchedAt, expiry))
        assertFalse(SoundCloudValidation.isResolveCacheFresh(fetchedAt, expiry + 1L))
        assertFalse(SoundCloudValidation.isResolveCacheFresh(0L, 1L))
    }

    @Test
    fun htmlContentTypesAreRejected() {
        assertTrue(SoundCloudValidation.isHtmlContentType("text/html"))
        assertTrue(SoundCloudValidation.isHtmlContentType("TEXT/HTML; charset=utf-8"))
        assertTrue(SoundCloudValidation.isHtmlContentType("application/xhtml+xml"))
        assertFalse(SoundCloudValidation.isHtmlContentType("audio/mpeg"))
        assertFalse(SoundCloudValidation.isHtmlContentType("application/octet-stream"))
        assertFalse(SoundCloudValidation.isHtmlContentType(null))
    }

    @Test
    fun htmlBodyIsDetected() {
        assertTrue(SoundCloudValidation.looksLikeHtml("  <!DOCTYPE html><html>"))
        assertTrue(SoundCloudValidation.looksLikeHtml("<html"))
        assertFalse(SoundCloudValidation.looksLikeHtml("#EXTM3U\n#EXTINF:1,"))
        assertFalse(SoundCloudValidation.looksLikeHtml("audio"))
    }

    @Test
    fun sniffsMp3MagicBytes() {
        assertEquals(
            SoundCloudAudioContainer.MP3,
            SoundCloudValidation.sniffAudioContainer("ID3\u0004\u0000\u0000".toByteArray(Charsets.ISO_8859_1)),
        )
        assertEquals(
            SoundCloudAudioContainer.MP3,
            SoundCloudValidation.sniffAudioContainer(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x64.toByte())),
        )
    }

    @Test
    fun sniffsMp4MagicBytes() {
        val ftyp = byteArrayOf(0, 0, 0, 0x20) + "ftypisom".toByteArray(Charsets.ISO_8859_1)
        val moof = byteArrayOf(0, 0, 0, 0x20) + "moof".toByteArray(Charsets.ISO_8859_1)
        assertEquals(SoundCloudAudioContainer.M4A, SoundCloudValidation.sniffAudioContainer(ftyp))
        assertEquals(SoundCloudAudioContainer.M4A, SoundCloudValidation.sniffAudioContainer(moof))
    }

    @Test
    fun rejectsUnknownOrShortContainers() {
        assertNull(SoundCloudValidation.sniffAudioContainer("<html>not audio".toByteArray(Charsets.ISO_8859_1)))
        assertNull(SoundCloudValidation.sniffAudioContainer(byteArrayOf(0x00, 0x01, 0x02)))
        assertNull(SoundCloudValidation.sniffAudioContainer(ByteArray(0)))
    }

    @Test
    fun hlsPlaylistRequiresExtm3uHeader() {
        assertTrue(SoundCloudValidation.looksLikeHlsPlaylist("#EXTM3U\n#EXTINF:1,\nsegment.m4s"))
        assertTrue(SoundCloudValidation.looksLikeHlsPlaylist("\uFEFF#EXTM3U"))
        assertFalse(SoundCloudValidation.looksLikeHlsPlaylist("<!DOCTYPE html><html>"))
        assertFalse(SoundCloudValidation.looksLikeHlsPlaylist(""))
    }

    @Test
    fun hlsByteRangesAreDetected() {
        assertTrue(SoundCloudValidation.hasHlsByteRanges("#EXTM3U\n#EXT-X-BYTERANGE:100@0"))
        assertTrue(SoundCloudValidation.hasHlsByteRanges("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\",BYTERANGE=\"100@0\""))
        assertFalse(SoundCloudValidation.hasHlsByteRanges("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:1,\nseg.m4s"))
    }

    @Test
    fun encryptedHlsPlaylistsAreRejected() {
        assertTrue(SoundCloudValidation.isEncryptedHlsPlaylist("#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\""))
        assertTrue(SoundCloudValidation.isEncryptedHlsPlaylist("#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES"))
        assertFalse(SoundCloudValidation.isEncryptedHlsPlaylist("#EXTM3U\n#EXTINF:1,\nhttps://example.com/segment.m4s"))
    }

    @Test
    fun hlsSegmentLimitAllowsMaxAndRejectsMore() {
        assertFalse(SoundCloudValidation.exceedsHlsSegmentLimit(2_000))
        assertTrue(SoundCloudValidation.exceedsHlsSegmentLimit(2_001))
    }

    @Test
    fun probeAcceptsOnlyFullLengthOrRangeTotal() {
        assertEquals(4_000L, SoundCloudValidation.probeContentLength(200, 4_000L, null))
        assertNull(SoundCloudValidation.probeContentLength(200, 0L, null))
        assertEquals(4_000L, SoundCloudValidation.probeContentLength(206, 1L, "bytes 0-0/4000"))
        assertNull(SoundCloudValidation.probeContentLength(206, 1L, null))
        assertNull(SoundCloudValidation.probeContentLength(206, 1L, "bytes 0-0/*"))
        assertNull(SoundCloudValidation.probeContentLength(403, 4_000L, null))
        assertNull(SoundCloudValidation.probeContentLength(416, 1L, "bytes */4000"))
    }
}
