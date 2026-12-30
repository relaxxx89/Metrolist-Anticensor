package com.metrolist.desktop.storage

import com.metrolist.desktop.utils.AppLogger
import com.metrolist.shared.utils.moveReplacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Offline slowed + reverb export through the system FFmpeg CLI. */
internal object LocalUncensorRender {
    private const val FFMPEG = "ffmpeg"
    private const val MIN_RENDER_BYTES = 1024L

    // Values mirror the shared Slowed + Reverb preset in TempoPitchControls.
    private const val SPEED = 0.85
    private const val PITCH = 0.85
    private const val REVERB_WET = 0.32
    private const val REVERB_ROOM = 0.85
    private const val LOWPASS_HZ = 6000

    private val sampleRatePattern = Regex("""Audio:.*?(\d+)\s*Hz""")
    private val anySampleRatePattern = Regex("""\b(\d{4,6})\s*Hz\b""")
    private val durationPattern = Regex("""Duration:\s*(\d+):(\d+):(\d+(?:\.\d+)?)""")

    enum class Error {
        FFMPEG_MISSING,
        INVALID_SOURCE,
        INVALID_DESTINATION,
        PROBE_FAILED,
        RENDER_FAILED,
    }

    data class Status(
        val running: Boolean,
        val progress: Float? = null,
        val output: File? = null,
        val error: Error? = null,
    ) {
        val finished: Boolean get() = !running && (output != null || error != null)
    }

    private val _status = MutableStateFlow<Status?>(null)
    val status = _status.asStateFlow()

    fun dismiss() {
        if (_status.value?.running != true) _status.value = null
    }

    internal fun normalizeDestination(chosen: File): File {
        val absolute = chosen.absoluteFile
        return if (absolute.name.endsWith(".m4a", ignoreCase = true)) {
            absolute.normalize()
        } else {
            File(absolute.parentFile, "${absolute.nameWithoutExtension}.m4a").normalize()
        }
    }

    internal fun isSameDestination(
        source: File,
        destination: File,
    ): Boolean = canonical(source) == canonical(destination)

    private fun canonical(file: File): File = runCatching { file.canonicalFile }.getOrElse { file.absoluteFile.normalize() }

    suspend fun render(
        source: File,
        destination: File,
    ) {
        if (_status.value?.running == true) return
        _status.value = Status(running = true)
        if (!source.isFile || !source.canRead() || !LocalUncensor.isAudio(source)) {
            _status.value = Status(running = false, error = Error.INVALID_SOURCE)
            return
        }
        val finalDestination = normalizeDestination(destination)
        if (finalDestination.isDirectory || isSameDestination(source, finalDestination)) {
            _status.value = Status(running = false, error = Error.INVALID_DESTINATION)
            return
        }
        withContext(Dispatchers.IO) {
            val parent = finalDestination.parentFile ?: source.absoluteFile.parentFile ?: File(".")
            val temp = File(parent, ".${finalDestination.name}.${System.nanoTime()}.render.tmp.m4a")
            var process: Process? = null
            try {
                parent.mkdirs()
                val probe =
                    try {
                        probeAudio(source)
                    } catch (_: FfmpegUnavailableException) {
                        _status.value = Status(running = false, error = Error.FFMPEG_MISSING)
                        return@withContext
                    } catch (_: ProbeException) {
                        _status.value = Status(running = false, error = Error.PROBE_FAILED)
                        return@withContext
                    }
                val command =
                    listOf(
                        FFMPEG,
                        "-hide_banner",
                        "-nostdin",
                        "-y",
                        "-i",
                        source.absolutePath,
                        "-vn",
                        "-sn",
                        "-dn",
                        "-filter:a",
                        buildFilter(probe.sampleRate),
                        "-c:a",
                        "aac",
                        "-b:a",
                        "192k",
                        "-movflags",
                        "+faststart",
                        "-progress",
                        "pipe:1",
                        "-nostats",
                        temp.absolutePath,
                    )
                val active =
                    try {
                        ProcessBuilder(command).redirectErrorStream(true).start()
                    } catch (_: IOException) {
                        _status.value = Status(running = false, error = Error.FFMPEG_MISSING)
                        return@withContext
                    }
                process = active
                val logTail = StringBuilder()
                active.inputStream.bufferedReader().use { reader ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val line = reader.readLine() ?: break
                        val timeUs = progressTimeUs(line)
                        if (timeUs != null && probe.durationSeconds > 0.0) {
                            val fraction = (timeUs / 1_000_000.0 / probe.durationSeconds).toFloat().coerceIn(0f, 1f)
                            _status.value = Status(running = true, progress = fraction)
                        } else if (line.isNotBlank() && !line.contains('=')) {
                            logTail.append(line).append('\n')
                            if (logTail.length > 4096) logTail.delete(0, logTail.length - 4096)
                        }
                    }
                }
                val exit = active.waitFor()
                if (exit != 0 || !temp.isFile || temp.length() < MIN_RENDER_BYTES) {
                    AppLogger.warning(
                        "LocalUncensorRender",
                        "FFmpeg render failed with exit $exit",
                        IOException(logTail.toString().trim().takeLast(500)),
                    )
                    temp.delete()
                    _status.value = Status(running = false, error = Error.RENDER_FAILED)
                    return@withContext
                }
                moveReplacing(temp.toPath(), finalDestination.toPath())
                _status.value = Status(running = false, output = finalDestination)
            } catch (error: CancellationException) {
                process?.destroyForcibly()
                temp.delete()
                _status.value = null
                throw error
            } catch (error: Exception) {
                AppLogger.warning("LocalUncensorRender", "Could not render local audio", error)
                temp.delete()
                _status.value = Status(running = false, error = Error.RENDER_FAILED)
            } finally {
                process?.let { if (it.isAlive) it.destroyForcibly() }
                temp.delete()
            }
        }
    }

    private fun progressTimeUs(line: String): Long? {
        if (!line.startsWith("out_time_us=") && !line.startsWith("out_time_ms=")) return null
        val value = line.substringAfter('=').trim().toLongOrNull() ?: return null
        return value.takeIf { it >= 0 }
    }

    internal fun buildFilter(sampleRate: Int): String {
        val filters = mutableListOf<String>()
        val pitchRate = (sampleRate * PITCH).roundToInt().coerceAtLeast(1)
        val tempo = SPEED * sampleRate / pitchRate
        if (abs(tempo - 1.0) > 1e-4) {
            val stages =
                if (tempo < 0.5 || tempo > 2.0) {
                    listOf(sqrt(tempo), sqrt(tempo))
                } else {
                    listOf(tempo)
                }
            for (stage in stages) filters += "atempo=${number(stage)}"
        }
        filters += "asetrate=$pitchRate"
        filters += "aresample=$sampleRate"
        if (LOWPASS_HZ > 0) filters += "lowpass=f=$LOWPASS_HZ"
        filters += echoFilter()
        filters += "alimiter=limit=0.95:level=false"
        filters += "loudnorm=I=-14:TP=-1.0:LRA=11"
        filters += "aresample=$sampleRate"
        return filters.joinToString(",")
    }

    private fun echoFilter(): String {
        val delayMs = (35.0 + REVERB_ROOM * 75.0).roundToInt().coerceAtLeast(10)
        val decay = ((0.2 + REVERB_ROOM * 0.4) * (0.45 + REVERB_WET)).coerceIn(0.05, 0.85)
        val delays = listOf(delayMs, (delayMs * 1.5).roundToInt(), (delayMs * 2.2).roundToInt()).joinToString("|")
        val decays = listOf(decay, decay * 0.65, decay * 0.4).joinToString("|") { number(it) }
        val inGain = (1.0 - REVERB_WET * 0.25).coerceIn(0.5, 1.0)
        val outGain = (1.0 - REVERB_WET * 0.2).coerceIn(0.5, 1.0)
        return "aecho=${number(inGain)}:${number(outGain)}:$delays:$decays"
    }

    private fun number(value: Double): String = String.format(Locale.ROOT, "%.4f", value)

    private data class Probe(
        val sampleRate: Int,
        val durationSeconds: Double,
    )

    private class FfmpegUnavailableException : IOException()

    private class ProbeException : IOException()

    private fun probeAudio(source: File): Probe {
        val process =
            try {
                ProcessBuilder(FFMPEG, "-hide_banner", "-nostdin", "-i", source.absolutePath)
                    .redirectErrorStream(true)
                    .start()
            } catch (_: IOException) {
                throw FfmpegUnavailableException()
            }
        val output = StringBuilder()
        val outputLock = Any()
        val reader =
            Thread {
                try {
                    process.inputStream.bufferedReader().use { stream ->
                        var count = 0
                        while (true) {
                            val line = stream.readLine() ?: break
                            if (count++ < 80) synchronized(outputLock) { output.append(line).append('\n') }
                        }
                    }
                } catch (_: IOException) {
                }
            }.apply {
                isDaemon = true
                name = "ffmpeg-probe-output"
                start()
            }
        val finished =
            try {
                process.waitFor(10, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
        if (!finished) {
            process.destroyForcibly()
            runCatching { process.inputStream.close() }
        }
        try {
            reader.join(2_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        val text = synchronized(outputLock) { output.toString() }
        val sampleRate =
            (sampleRatePattern.find(text) ?: anySampleRatePattern.find(text))
                ?.groupValues
                ?.get(1)
                ?.toIntOrNull()
                ?.takeIf { it in 1_000..384_000 }
                ?: throw ProbeException()
        val match = durationPattern.find(text) ?: throw ProbeException()
        val hours = match.groupValues[1].toDoubleOrNull() ?: throw ProbeException()
        val minutes = match.groupValues[2].toDoubleOrNull() ?: throw ProbeException()
        val seconds = match.groupValues[3].toDoubleOrNull() ?: throw ProbeException()
        val durationSeconds = hours * 3600.0 + minutes * 60.0 + seconds
        if (!durationSeconds.isFinite() || durationSeconds <= 0.0) throw ProbeException()
        return Probe(sampleRate, durationSeconds)
    }
}
