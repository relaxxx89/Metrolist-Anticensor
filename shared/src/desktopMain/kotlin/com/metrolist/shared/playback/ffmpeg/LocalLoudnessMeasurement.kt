/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.playback.ffmpeg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds

private const val MAX_MEASURED_FILE_BYTES = 512L * 1024 * 1024
private const val MAX_LOG_CHARS = 64 * 1024

private val MEASURE_TIMEOUT = 90.seconds
private val DRAIN_TIMEOUT = 5.seconds

/** Integrated loudness below this is treated as silence and never reported. */
private const val SILENCE_LUFS = -60.0

private val integratedLoudness = Regex("""I:\s*(-?\d+(?:\.\d+)?)\s*LUFS""")

internal fun parseEbur128LoudnessDb(log: String): Double? {
    val summary = log.substringAfterLast("Integrated loudness:", "").takeIf { it.isNotEmpty() } ?: return null
    val value =
        integratedLoudness
            .find(summary)
            ?.groupValues
            ?.get(1)
            ?.toDoubleOrNull() ?: return null
    return value.takeIf { it.isFinite() && it in -70.0..0.0 && it > SILENCE_LUFS }
}

/** Keeps only the last [MAX_LOG_CHARS] characters, reading in fixed-size chunks. */
private fun drainBoundedTail(input: InputStream): String {
    val tail = StringBuilder(MAX_LOG_CHARS)
    val buffer = CharArray(8192)
    try {
        input.bufferedReader().use { reader ->
            while (true) {
                val read = reader.read(buffer)
                if (read < 0) break
                tail.append(buffer, 0, read)
                if (tail.length > MAX_LOG_CHARS) tail.delete(0, tail.length - MAX_LOG_CHARS)
            }
        }
    } catch (_: Exception) {
        // Process destroyed or stream closed; return whatever was captured.
    }
    return tail.toString()
}

/**
 * Measures integrated loudness with the system ffmpeg's ebur128 filter.
 *
 * The file is passed as a single argv entry (never through a shell) with input restricted to the
 * local file protocol and the same format whitelist as [readLocalAudioTags]. Returns null on any
 * failure, timeout, invalid output, or silence. The caller owns concurrency control; this
 * function only bounds its own running time.
 */
suspend fun measureLocalLoudnessDb(file: File): Double? {
    if (!file.isAbsolute || Files.isSymbolicLink(file.toPath()) || !file.isFile) return null
    if (file.length() !in 1024..MAX_MEASURED_FILE_BYTES) return null
    val process =
        try {
            ProcessBuilder(
                "ffmpeg",
                "-hide_banner",
                "-nostdin",
                "-protocol_whitelist",
                "file",
                "-format_whitelist",
                "mp3,flac,ogg,wav,mov,matroska,aac",
                "-probesize",
                "1048576",
                "-analyzeduration",
                "1000000",
                "-threads",
                "1",
                "-i",
                file.absolutePath,
                "-vn",
                "-sn",
                "-dn",
                "-filter:a",
                "ebur128",
                "-f",
                "null",
                "-",
            ).redirectErrorStream(false)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: Exception) {
            return null
        }
    try {
        return coroutineScope {
            val drain = async(Dispatchers.IO) { drainBoundedTail(process.errorStream) }
            // waitFor() blocks a thread and ignores coroutine cancellation, so it runs under
            // runInterruptible with its own bounded wait; the withTimeoutOrNull deadline covers
            // the case where the interrupt is not honoured. On timeout or cancellation the
            // process is destroyed BEFORE the drainer is joined/cancelled.
            val finished: Boolean
            try {
                finished =
                    withTimeoutOrNull(MEASURE_TIMEOUT) {
                        runInterruptible(Dispatchers.IO) {
                            process.waitFor(MEASURE_TIMEOUT.inWholeSeconds, TimeUnit.SECONDS)
                        }
                    } ?: false
            } catch (error: CancellationException) {
                process.destroyForcibly()
                withContext(NonCancellable) {
                    withTimeoutOrNull(DRAIN_TIMEOUT) {
                        runInterruptible(Dispatchers.IO) {
                            process.waitFor(DRAIN_TIMEOUT.inWholeSeconds, TimeUnit.SECONDS)
                        }
                    }
                    withTimeoutOrNull(DRAIN_TIMEOUT) { drain.await() }
                }
                throw error
            }
            if (!finished) {
                process.destroyForcibly()
                withTimeoutOrNull(DRAIN_TIMEOUT) {
                    runInterruptible(Dispatchers.IO) {
                        process.waitFor(DRAIN_TIMEOUT.inWholeSeconds, TimeUnit.SECONDS)
                    }
                }
                drain.cancel()
                return@coroutineScope null
            }
            val log =
                withTimeoutOrNull(DRAIN_TIMEOUT) { drain.await() } ?: run {
                    drain.cancel()
                    return@coroutineScope null
                }
            if (process.exitValue() != 0) null else parseEbur128LoudnessDb(log)
        }
    } catch (error: CancellationException) {
        process.destroyForcibly()
        throw error
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}
