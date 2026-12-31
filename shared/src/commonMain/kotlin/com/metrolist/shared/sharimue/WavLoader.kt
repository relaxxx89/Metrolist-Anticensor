/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:Suppress("ktlint:standard:filename")

package com.metrolist.shared.sharimue

import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.utils.Logger
import kotlinx.coroutines.CancellationException

class SharimueLoadedSample(
    val def: SharimueSampleDef,
    val samples: FloatArray,
    val sampleRate: Int,
    val peak: Float,
)

/**
 * Pure-Kotlin PCM16 WAV decoder. Mono stays mono, stereo mixes down to mono, and the
 * source sample rate is preserved for the processor's resampler.
 */
fun parseWavPcm16(
    bytes: ByteArray,
    def: SharimueSampleDef,
): SharimueLoadedSample? {
    if (bytes.size < 44) return null
    if (!tagEquals(bytes, 0, 'R', 'I', 'F', 'F') || !tagEquals(bytes, 8, 'W', 'A', 'V', 'E')) return null
    var pos = 12
    var audioFormat = -1
    var channels = 0
    var sampleRate = 0
    var bitsPerSample = 0
    var dataOffset = -1
    var dataSize = -1
    while (pos + 8 <= bytes.size) {
        val size = intLe(bytes, pos + 4)
        if (size < 0) return null
        val body = pos + 8
        if (tagEquals(bytes, pos, 'f', 'm', 't', ' ')) {
            if (size < 16 || body + 16 > bytes.size) return null
            audioFormat = shortLe(bytes, body) and 0xFFFF
            channels = shortLe(bytes, body + 2) and 0xFFFF
            sampleRate = intLe(bytes, body + 4)
            bitsPerSample = shortLe(bytes, body + 14) and 0xFFFF
            if (audioFormat == 0xFFFE && size >= 40 && body + 26 <= bytes.size) {
                // WAVE_FORMAT_EXTENSIBLE carries the actual PCM format code in its subformat GUID.
                val subFormat = shortLe(bytes, body + 24) and 0xFFFF
                if (subFormat == 1) audioFormat = 1
            }
        } else if (tagEquals(bytes, pos, 'd', 'a', 't', 'a')) {
            dataOffset = body
            dataSize = size
            if (audioFormat != -1) break
        }
        val next = body.toLong() + size.toLong() + (size and 1).toLong()
        if (next > bytes.size.toLong()) break
        pos = next.toInt()
    }
    if (audioFormat != 1 || bitsPerSample != 16 || channels !in 1..2 || sampleRate <= 0) return null
    if (dataOffset < 0 || dataSize <= 0 || dataOffset >= bytes.size) return null
    val usableBytes = minOf(dataSize.toLong(), (bytes.size - dataOffset).toLong()).toInt()
    val bytesPerFrame = channels * 2
    val frames = usableBytes / bytesPerFrame
    if (frames <= 0) return null
    val samples = FloatArray(frames)
    var offset = dataOffset
    var peak = 0f
    if (channels == 1) {
        for (frame in 0 until frames) {
            val value = shortLe(bytes, offset) / 32768f
            samples[frame] = value
            val magnitude = if (value < 0f) -value else value
            if (magnitude > peak) peak = magnitude
            offset += 2
        }
    } else {
        for (frame in 0 until frames) {
            val left = shortLe(bytes, offset)
            val right = shortLe(bytes, offset + 2)
            val value = (left + right) / 65536f
            samples[frame] = value
            val magnitude = if (value < 0f) -value else value
            if (magnitude > peak) peak = magnitude
            offset += 4
        }
    }
    return SharimueLoadedSample(def = def, samples = samples, sampleRate = sampleRate, peak = peak)
}

suspend fun loadSharimueSample(def: SharimueSampleDef): SharimueLoadedSample? {
    val bytes =
        try {
            Res.readBytes(def.file)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("Sharimue", "Cannot read ${def.file}", error)
            return null
        }
    val sample = parseWavPcm16(bytes, def)
    if (sample == null) Logger.w("Sharimue", "Invalid PCM16 sample: ${def.file}")
    return sample
}

private fun tagEquals(
    bytes: ByteArray,
    offset: Int,
    a: Char,
    b: Char,
    c: Char,
    d: Char,
): Boolean =
    offset + 4 <= bytes.size &&
        bytes[offset].toInt() == a.code &&
        bytes[offset + 1].toInt() == b.code &&
        bytes[offset + 2].toInt() == c.code &&
        bytes[offset + 3].toInt() == d.code

private fun shortLe(
    bytes: ByteArray,
    offset: Int,
): Int {
    val lo = bytes[offset].toInt() and 0xFF
    val hi = bytes[offset + 1].toInt()
    return (lo or (hi shl 8)).toShort().toInt()
}

private fun intLe(
    bytes: ByteArray,
    offset: Int,
): Int {
    val b0 = bytes[offset].toInt() and 0xFF
    val b1 = bytes[offset + 1].toInt() and 0xFF
    val b2 = bytes[offset + 2].toInt() and 0xFF
    val b3 = bytes[offset + 3].toInt() and 0xFF
    return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
}
