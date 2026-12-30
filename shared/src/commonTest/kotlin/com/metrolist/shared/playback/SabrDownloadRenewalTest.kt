package com.metrolist.shared.playback

import com.metrolist.innertubex.sabr.ExperimentalSabrApi
import com.metrolist.innertubex.sabr.SabrBootstrap
import com.metrolist.innertubex.sabr.SabrChunk
import com.metrolist.innertubex.sabr.SabrFormatId
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@OptIn(ExperimentalSabrApi::class)
class SabrDownloadRenewalTest {
    @Test
    fun renewalTrimsOverlappingBoundaryChunk() =
        runTest {
            val sessions = mutableListOf<Long>()
            val streams =
                listOf(
                    flowOf(chunk(startRange = 0L, bytes = ByteArray(10) { it.toByte() }, startMs = 0L, durationMs = 50_000L)),
                    flowOf(chunk(startRange = 6L, bytes = ByteArray(8) { (6 + it).toByte() })),
                )
            val output =
                renewingSabrDownload(
                    resource = resource(),
                    openStream = { _, sessionStartMs ->
                        sessions += sessionStartMs
                        streams[sessions.lastIndex]
                    },
                    renew = { it },
                ).toList()
            assertEquals(listOf(0L, 50_000L), sessions)
            assertEquals(listOf(0L, 10L), output.map { it.startRange })
            assertContentEquals((0 until 14).map { it.toByte() }.toByteArray(), output.flatMap { it.data.toList() }.toByteArray())
        }

    @Test
    fun renewalSkipsStaleChunksIncludingOverlapLargerThanPayload() =
        runTest {
            val sessions = mutableListOf<Long>()
            val streams: List<Flow<SabrChunk>> =
                listOf(
                    flowOf(chunk(startRange = 0L, bytes = ByteArray(10) { it.toByte() }, startMs = 0L, durationMs = 50_000L)),
                    flowOf(
                        // Far behind the written offset: overlap (10) exceeds the payload (2).
                        chunk(startRange = 0L, bytes = ByteArray(2) { (100 + it).toByte() }),
                        // Exactly duplicates an already written boundary segment.
                        chunk(startRange = 5L, bytes = ByteArray(5) { (110 + it).toByte() }),
                        chunk(startRange = 10L, bytes = ByteArray(4) { (10 + it).toByte() }),
                    ),
                )
            val output =
                renewingSabrDownload(
                    resource = resource(),
                    openStream = { _, sessionStartMs ->
                        sessions += sessionStartMs
                        streams[sessions.lastIndex]
                    },
                    renew = { it },
                ).toList()
            assertEquals(listOf(0L, 50_000L), sessions)
            assertEquals(listOf(0L, 10L), output.map { it.startRange })
            assertContentEquals((0 until 14).map { it.toByte() }.toByteArray(), output.flatMap { it.data.toList() }.toByteArray())
        }

    @Test
    fun renewalConvertsInvalidChunkRangeToIncompleteDownload() =
        runTest {
            val sessions = mutableListOf<Long>()
            val streams =
                listOf(
                    flowOf(chunk(startRange = 0L, bytes = ByteArray(10) { it.toByte() }, startMs = 0L, durationMs = 50_000L)),
                    flowOf(chunk(startRange = -1L, bytes = ByteArray(2))),
                )
            assertFailsWith<IncompleteAudioDownloadException> {
                renewingSabrDownload(
                    resource = resource(),
                    openStream = { _, sessionStartMs ->
                        sessions += sessionStartMs
                        streams[sessions.lastIndex]
                    },
                    renew = { it },
                ).toList()
            }
        }

    private fun chunk(
        startRange: Long,
        bytes: ByteArray,
        startMs: Long? = null,
        durationMs: Long? = null,
    ): SabrChunk = SabrChunk(bytes, startRange, isInitialization = false, sequenceNumber = null, startMs = startMs, durationMs = durationMs)

    private fun resource(): PlaybackResource =
        PlaybackResource(
            videoId = "video",
            url = "sabr://audio",
            headers = emptyMap(),
            loudnessDb = null,
            expiresAt = null,
            contentLengthBytes = 100L,
            clientName = "WEB",
            profileId = "TEST__nopo",
            sabrBootstrap =
                SabrBootstrap(
                    videoId = "video",
                    serverAbrStreamingUrl = "https://example.com/sabr",
                    videoPlaybackUstreamerConfig = byteArrayOf(),
                    clientName = 1,
                    clientVersion = "1.0",
                    audioFormat = SabrFormatId(itag = 251, lastModified = 1L),
                    discardVideoFormat = SabrFormatId(itag = 0, lastModified = 0L),
                    discardVideoHeight = 0,
                    durationMs = 120_000L,
                    contentLengthBytes = 100L,
                    mimeType = "audio/webm",
                ),
        )
}
