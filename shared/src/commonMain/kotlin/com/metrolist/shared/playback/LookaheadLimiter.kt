package com.metrolist.shared.playback

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

const val NORMALIZATION_LIMITER_CEILING_DB = -1f
const val NORMALIZATION_LIMITER_LOOKAHEAD_MS = 5f
const val NORMALIZATION_LIMITER_RELEASE_MS = 100f

/**
 * Stereo-linked lookahead peak limiter. Each block is pre-scanned so a peak is approached with
 * the gain curve computed over the following lookahead frames. One instance belongs to one audio
 * pipeline; state is not thread-safe and must be driven from the audio thread only.
 */
class LookaheadLimiter(
    sampleRate: Int,
    private val channelCount: Int,
    ceilingDb: Float = NORMALIZATION_LIMITER_CEILING_DB,
    lookaheadMs: Float = NORMALIZATION_LIMITER_LOOKAHEAD_MS,
    releaseMs: Float = NORMALIZATION_LIMITER_RELEASE_MS,
) {
    val ceilingLinear: Float = 10f.pow(ceilingDb / 20f)

    val lookaheadFrames: Int = (sampleRate * lookaheadMs / 1000f).roundToInt().coerceAtLeast(1)

    var gainReductionDb: Float = 0f
        private set

    private val releaseCoef = 1f - exp(-1f / ((releaseMs * sampleRate / 1000f).coerceAtLeast(1f)))
    private var gainState = 1f
    private var required = FloatArray(0)
    private var planned = FloatArray(0)
    private var dequeIndices = IntArray(0)
    private var dequeValues = FloatArray(0)
    private var pcmFloat = FloatArray(0)

    init {
        require(sampleRate > 0) { "sampleRate must be positive" }
        require(channelCount > 0) { "channelCount must be positive" }
    }

    /** In-place float block; [count] is the interleaved sample count. */
    fun processPcmFloat(
        samples: FloatArray,
        count: Int = samples.size,
    ) {
        val usable = minOf(count, samples.size)
        val frames = usable / channelCount
        if (frames <= 0) return
        if (required.size < frames) {
            required = FloatArray(frames)
            planned = FloatArray(frames)
            dequeIndices = IntArray(frames + 1)
            dequeValues = FloatArray(frames + 1)
        }
        var maxPeak = 0f
        var offset = 0
        for (frame in 0 until frames) {
            var peak = 0f
            for (channel in 0 until channelCount) {
                val magnitude = abs(samples[offset++])
                if (magnitude > peak) peak = magnitude
            }
            required[frame] = peak
            if (peak > maxPeak) maxPeak = peak
        }
        if (gainState == 1f && maxPeak <= ceilingLinear) {
            gainReductionDb = 0f
            return
        }
        for (frame in 0 until frames) {
            val peak = required[frame]
            required[frame] = if (peak > ceilingLinear) ceilingLinear / peak else 1f
        }

        val invLookahead = 1f / lookaheadFrames
        var head = 0
        var tail = 0
        var nextAdd = 0
        for (frame in 0 until frames) {
            val windowEnd = minOf(frames - 1, frame + lookaheadFrames)
            while (nextAdd <= windowEnd) {
                val value = required[nextAdd] + nextAdd * invLookahead
                while (tail > head && dequeValues[tail - 1] >= value) tail--
                dequeIndices[tail] = nextAdd
                dequeValues[tail] = value
                tail++
                nextAdd++
            }
            while (dequeIndices[head] < frame) head++
            val gain = dequeValues[head] - frame * invLookahead
            planned[frame] = if (gain < 1f) gain else 1f
        }

        var gain = gainState
        var minGain = 1f
        var sampleIndex = 0
        for (frame in 0 until frames) {
            val target = planned[frame]
            gain =
                if (target < gain) {
                    target
                } else {
                    val released = gain + (target - gain) * releaseCoef
                    if (target - released < RELEASE_SNAP_EPSILON) target else released
                }
            if (gain < minGain) minGain = gain
            if (gain != 1f) {
                for (channel in 0 until channelCount) {
                    samples[sampleIndex + channel] *= gain
                }
            }
            sampleIndex += channelCount
        }
        gainState = gain
        gainReductionDb = if (minGain < 1f) -20f * log10(minGain.coerceAtLeast(1e-6f)) else 0f
    }

    /** In-place PCM16 block; [count] is the interleaved sample count. */
    fun processPcm16(
        samples: ShortArray,
        count: Int = samples.size,
    ) {
        val usable = minOf(count, samples.size)
        val frames = usable / channelCount
        if (frames <= 0) return
        val sampleCount = frames * channelCount
        if (pcmFloat.size < sampleCount) pcmFloat = FloatArray(sampleCount)
        for (index in 0 until sampleCount) {
            pcmFloat[index] = samples[index] / PCM16_SCALE
        }
        processPcmFloat(pcmFloat, sampleCount)
        for (index in 0 until sampleCount) {
            samples[index] =
                (pcmFloat[index] * PCM16_SCALE)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    .toShort()
        }
    }

    fun reset() {
        gainState = 1f
        gainReductionDb = 0f
    }

    private companion object {
        const val PCM16_SCALE = 32768f
        const val RELEASE_SNAP_EPSILON = 1e-6f
    }
}
