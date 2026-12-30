/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.android.uncensor

internal enum class SoundCloudAudioContainer(
    val extension: String,
) {
    MP3("mp3"),
    M4A("m4a"),
}

internal object SoundCloudValidation {
    const val MAX_HLS_SEGMENTS = 2_000
    const val RESOLVE_TTL_MS = 4 * 60 * 1_000L

    fun isResolveCacheFresh(
        fetchedAtMs: Long,
        nowMs: Long,
        ttlMs: Long = RESOLVE_TTL_MS,
    ): Boolean = fetchedAtMs > 0L && nowMs < resolveExpiryEpochMs(fetchedAtMs, ttlMs)

    fun resolveExpiryEpochMs(
        fetchedAtMs: Long,
        ttlMs: Long = RESOLVE_TTL_MS,
    ): Long = fetchedAtMs + ttlMs

    fun isHtmlContentType(value: String?): Boolean {
        val type =
            value
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase()
                .orEmpty()
        return type == "text/html" || type == "application/xhtml+xml"
    }

    fun looksLikeHtml(text: String): Boolean = text.trimStart().startsWith("<")

    fun looksLikeHlsPlaylist(text: String): Boolean =
        text
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            .startsWith("#EXTM3U")

    fun isEncryptedHlsPlaylist(manifest: String): Boolean =
        manifest.contains("#EXT-X-KEY", ignoreCase = true) ||
            manifest.contains("#EXT-X-SESSION-KEY", ignoreCase = true)

    fun hasHlsByteRanges(manifest: String): Boolean =
        manifest.lineSequence().any { rawLine ->
            val line = rawLine.trimStart()
            line.startsWith("#EXT-X-BYTERANGE") ||
                (line.startsWith("#EXT-X-MAP:") && line.contains("BYTERANGE=", ignoreCase = true))
        }

    fun exceedsHlsSegmentLimit(count: Int): Boolean = count > MAX_HLS_SEGMENTS

    fun probeContentLength(
        statusCode: Int,
        contentLength: Long?,
        contentRange: String?,
    ): Long? =
        when (statusCode) {
            200 -> contentLength?.takeIf { it > 0L }
            206 -> contentRange?.substringAfterLast('/')?.toLongOrNull()?.takeIf { it > 0L }
            else -> null
        }

    fun sniffAudioContainer(header: ByteArray): SoundCloudAudioContainer? {
        if (header.size >= 3 &&
            header[0] == 'I'.code.toByte() &&
            header[1] == 'D'.code.toByte() &&
            header[2] == '3'.code.toByte()
        ) {
            return SoundCloudAudioContainer.MP3
        }
        if (header.size >= 2 &&
            (header[0].toInt() and 0xFF) == 0xFF &&
            (header[1].toInt() and 0xE0) == 0xE0
        ) {
            return SoundCloudAudioContainer.MP3
        }
        if (header.size >= 8) {
            val boxType = String(header, 4, 4, Charsets.ISO_8859_1)
            if (boxType in ISO_BMFF_BOX_TYPES) return SoundCloudAudioContainer.M4A
        }
        return null
    }

    private val ISO_BMFF_BOX_TYPES =
        setOf("ftyp", "styp", "moov", "moof", "mdat", "free", "skip", "wide", "sidx")
}
