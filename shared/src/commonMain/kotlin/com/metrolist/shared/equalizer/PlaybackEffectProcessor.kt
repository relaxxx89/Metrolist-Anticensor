/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.equalizer

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.tanh

data class PlaybackEffectConfig(
    val reverbWet: Float = 0f,
    val reverbRoom: Float = 0.8f,
    val lowpassHz: Float = 0f,
    val chopEnabled: Boolean = false,
    val chopIntervalMs: Int = 4000,
    val chopSliceMs: Int = 120,
    val chopRepeatCount: Int = 2,
) {
    val isActive: Boolean
        get() = reverbWet > 0.001f || lowpassHz > 0f || chopEnabled

    companion object {
        val IDENTITY = PlaybackEffectConfig()
    }
}

/**
 * Reverb, lowpass and chop effects for playback presets. One instance belongs to one audio pipeline;
 * state is not thread-safe and must be driven from the audio thread only.
 */
class PlaybackEffectProcessor(
    private val sampleRate: Int,
    private val channelCount: Int,
) {
    private val chopCapacity = (sampleRate * CHOP_RING_MS / 1000).coerceAtLeast(1)
    private val chopFadeFrames = (sampleRate * CHOP_FADE_MS / 1000).coerceAtLeast(1)
    private val chopWrapHalf = (chopFadeFrames / 2).coerceAtLeast(1)
    private val chopRing = Array(channelCount) { FloatArray(chopCapacity) }
    private val lowpassState = FloatArray(channelCount)
    private val wetHighpassState = FloatArray(channelCount)
    private val wetHighpassCoeff = 1f - exp(-2f * PI.toFloat() * WET_HIGHPASS_HZ / sampleRate)
    private val reverb = Reverb(sampleRate, channelCount)

    private var appliedConfig: PlaybackEffectConfig? = null
    private var reverbWet = 0f
    private var lowpassCoeff = 0f
    private var chopEnabled = false
    private var chopIntervalFrames = 0
    private var chopSliceFrames = 0
    private var chopRepeatCount = 2
    private var chopEventIndex = 0

    private var ringWritePos = 0
    private var ringFilled = 0
    private var inputFramesProcessed = 0L
    private var nextChopAt = 0L
    private var chopRemaining = 0
    private var chopTotalFrames = 0
    private var chopActiveSliceFrames = 0
    private var chopSliceStart = 0
    private var chopPlayedFrames = 0

    init {
        require(sampleRate > 0 && channelCount > 0)
        update(PlaybackEffectConfig.IDENTITY)
    }

    fun update(config: PlaybackEffectConfig) {
        val normalized =
            PlaybackEffectConfig(
                reverbWet = config.reverbWet.coerceIn(0f, MAX_REVERB_WET),
                reverbRoom = config.reverbRoom.coerceIn(0f, 1f),
                lowpassHz = if (config.lowpassHz > 0f) config.lowpassHz.coerceIn(MIN_LOWPASS_HZ, MAX_LOWPASS_HZ) else 0f,
                chopEnabled = config.chopEnabled,
                chopIntervalMs = config.chopIntervalMs.coerceIn(MIN_CHOP_INTERVAL_MS, MAX_CHOP_INTERVAL_MS),
                chopSliceMs = config.chopSliceMs.coerceIn(MIN_CHOP_SLICE_MS, MAX_CHOP_SLICE_MS),
                chopRepeatCount = config.chopRepeatCount.coerceIn(MIN_CHOP_REPEAT_COUNT, MAX_CHOP_REPEAT_COUNT),
            )
        if (normalized == appliedConfig) return
        val previous = appliedConfig
        appliedConfig = normalized
        if (previous != null) {
            val reverbWasActive = previous.reverbWet > REVERB_WET_EPSILON
            val reverbIsActive = normalized.reverbWet > REVERB_WET_EPSILON
            if (reverbWasActive && !reverbIsActive) {
                reverb.reset()
                wetHighpassState.fill(0f)
            }
            if (previous.lowpassHz > 0f && normalized.lowpassHz == 0f) lowpassState.fill(0f)
            if (previous.chopEnabled && !normalized.chopEnabled) clearChopState()
        }
        reverbWet = normalized.reverbWet
        reverb.update(feedback = 0.55f + normalized.reverbRoom * 0.37f, damping = 0.15f + normalized.reverbRoom * 0.25f)
        val cutoff = normalized.lowpassHz
        lowpassCoeff =
            if (cutoff > 0f && cutoff < sampleRate / 2f) {
                1f - exp(-2f * PI.toFloat() * cutoff / sampleRate)
            } else {
                0f
            }
        chopIntervalFrames = (sampleRate.toLong() * normalized.chopIntervalMs / 1000L).toInt().coerceAtLeast(1)
        chopSliceFrames =
            (sampleRate.toLong() * normalized.chopSliceMs / 1000L).toInt().coerceAtLeast(1).coerceAtMost(chopCapacity)
        chopRepeatCount = normalized.chopRepeatCount
        chopEnabled = normalized.chopEnabled
        val reschedule =
            previous == null ||
                previous.chopIntervalMs != normalized.chopIntervalMs ||
                previous.chopSliceMs != normalized.chopSliceMs ||
                (!previous.chopEnabled && normalized.chopEnabled)
        if (!chopEnabled) {
            chopRemaining = 0
        } else if (reschedule) {
            nextChopAt = inputFramesProcessed + chopIntervalFrames
        }
    }

    fun reset() {
        clearChopState()
        inputFramesProcessed = 0L
        nextChopAt = if (chopEnabled) chopIntervalFrames.toLong() else 0L
        lowpassState.fill(0f)
        wetHighpassState.fill(0f)
        reverb.reset()
    }

    private fun clearChopState() {
        chopRing.forEach { it.fill(0f) }
        ringWritePos = 0
        ringFilled = 0
        chopRemaining = 0
        chopTotalFrames = 0
        chopActiveSliceFrames = 0
        chopSliceStart = 0
        chopPlayedFrames = 0
        chopEventIndex = 0
    }

    fun processPcm16(
        samples: ShortArray,
        count: Int = samples.size,
    ) {
        if (count <= 0) return
        processFrames(
            count,
            read = { samples[it] / 32768f },
            write = { index, value ->
                samples[index] = (value * 32768f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            },
        )
    }

    fun processPcmFloat(
        samples: FloatArray,
        count: Int = samples.size,
    ) {
        if (count <= 0) return
        processFrames(
            count,
            read = { samples[it] },
            write = { index, value -> samples[index] = value },
        )
    }

    private inline fun processFrames(
        sampleCount: Int,
        read: (Int) -> Float,
        write: (Int, Float) -> Unit,
    ) {
        val frames = sampleCount / channelCount
        for (frame in 0 until frames) {
            if (chopEnabled && chopRemaining == 0 && inputFramesProcessed >= nextChopAt && ringFilled >= chopSliceFrames) {
                val slice = chopSliceFrames.coerceAtMost(ringFilled)
                var start = ringWritePos - slice
                if (start < 0) start += chopCapacity
                chopSliceStart = start
                chopPlayedFrames = 0
                chopActiveSliceFrames = slice
                // Cycles through eight chop events so most repeats use the configured count while
                // a few hold the slice for one or two extra plays, matching variable edits.
                val cycle = chopEventIndex % CHOP_EVENT_CYCLE
                val extraPlays =
                    when (cycle) {
                        2, 7 -> 1
                        5 -> 2
                        else -> 0
                    }
                val plays = chopRepeatCount + extraPlays
                chopTotalFrames = slice * plays
                chopRemaining = chopTotalFrames
                chopEventIndex++
            }
            val chopping = chopRemaining > 0
            val fadeWeight =
                if (chopping) {
                    val elapsed = chopTotalFrames - chopRemaining
                    minOf(elapsed, chopRemaining - 1, chopFadeFrames).coerceAtLeast(0).toFloat() / chopFadeFrames
                } else {
                    0f
                }
            val sliceFrames = chopActiveSliceFrames
            val wrapHalf = chopWrapHalf.coerceAtMost((sliceFrames / 2).coerceAtLeast(1))
            val currentOffset: Int
            val otherOffset: Int
            val wrapWeight: Float
            val blendFromOther: Boolean
            if (chopping && chopPlayedFrames >= sliceFrames - wrapHalf) {
                val k = chopPlayedFrames - (sliceFrames - wrapHalf)
                currentOffset = chopPlayedFrames
                otherOffset = k
                wrapWeight = k.toFloat() / (2 * wrapHalf - 1)
                blendFromOther = false
            } else if (chopping && chopPlayedFrames < wrapHalf) {
                currentOffset = chopPlayedFrames
                otherOffset = sliceFrames - wrapHalf + chopPlayedFrames
                wrapWeight = (chopPlayedFrames + wrapHalf).toFloat() / (2 * wrapHalf - 1)
                blendFromOther = true
            } else {
                currentOffset = chopPlayedFrames
                otherOffset = chopPlayedFrames
                wrapWeight = 0f
                blendFromOther = false
            }
            val base = frame * channelCount
            for (channel in 0 until channelCount) {
                val index = base + channel
                val input = read(index)
                var sample: Float
                if (chopping) {
                    // Chops consume input frames without writing them to the ring, so output frames match
                    // the input count and playback position clocks stay aligned.
                    val repeated =
                        if (wrapWeight > 0f && otherOffset != currentOffset) {
                            val current = chopRing[channel][sliceRingIndex(currentOffset)]
                            val other = chopRing[channel][sliceRingIndex(otherOffset)]
                            if (blendFromOther) other + (current - other) * wrapWeight else current + (other - current) * wrapWeight
                        } else {
                            chopRing[channel][sliceRingIndex(currentOffset)]
                        }
                    sample = input + (repeated - input) * fadeWeight
                } else {
                    chopRing[channel][ringWritePos] = input
                    sample = input
                }
                if (reverbWet > REVERB_WET_EPSILON) {
                    val wetSignal = reverb.process(channel, sample)
                    // High-pass the wet path only: boomy low frequencies and modal buildup grow with
                    // wet and room, so filtering them keeps the sub dry and avoids LF bloom.
                    val wetLowpass = wetHighpassState[channel] + wetHighpassCoeff * (wetSignal - wetHighpassState[channel])
                    wetHighpassState[channel] = wetLowpass
                    val wetFiltered = wetSignal - wetLowpass
                    sample = sample * (1f - reverbWet * 0.25f) + wetFiltered * reverbWet
                }
                if (lowpassCoeff > 0f) {
                    val filtered = lowpassState[channel] + lowpassCoeff * (sample - lowpassState[channel])
                    lowpassState[channel] = filtered
                    sample = filtered
                }
                write(index, softClip(sample))
            }
            inputFramesProcessed++
            if (chopping) {
                chopPlayedFrames++
                if (chopPlayedFrames >= chopActiveSliceFrames) chopPlayedFrames = 0
                chopRemaining--
                if (chopRemaining == 0) nextChopAt = inputFramesProcessed + chopIntervalFrames
            } else {
                ringWritePos++
                if (ringWritePos >= chopCapacity) ringWritePos = 0
                if (ringFilled < chopCapacity) ringFilled++
            }
        }
    }

    private fun sliceRingIndex(offset: Int): Int {
        var index = chopSliceStart + offset
        if (index >= chopCapacity) index -= chopCapacity
        return index
    }

    private fun softClip(sample: Float): Float {
        val over = abs(sample) - SOFT_CLIP_KNEE
        if (over <= 0f) return sample
        val bent = SOFT_CLIP_KNEE + (1f - SOFT_CLIP_KNEE) * tanh(over / (1f - SOFT_CLIP_KNEE))
        return if (sample < 0f) -bent else bent
    }

    /** Four parallel combs into two all-passes per channel, promoted from the Mix reverb. */
    private class Reverb(
        sampleRate: Int,
        private val channelCount: Int,
    ) {
        private val scale = sampleRate / 44100.0
        private val combs =
            Array(channelCount) { channel ->
                Array(COMB_TUNING.size) { index ->
                    Comb(((COMB_TUNING[index] + channel * STEREO_SPREAD) * scale).roundToInt())
                }
            }
        private val allPasses =
            Array(channelCount) { channel ->
                Array(ALLPASS_TUNING.size) { index ->
                    AllPass(((ALLPASS_TUNING[index] + channel * STEREO_SPREAD) * scale).roundToInt())
                }
            }
        private var feedback = 0.84f
        private var damping = 0.2f

        fun update(
            feedback: Float,
            damping: Float,
        ) {
            this.feedback = feedback
            this.damping = damping
        }

        fun process(
            channel: Int,
            x: Float,
        ): Float {
            var sum = 0f
            for (comb in combs[channel]) sum += comb.process(x, feedback, damping)
            for (allPass in allPasses[channel]) sum = allPass.process(sum)
            // Each comb can resonate up to 1/(1-feedback). Scaling the four-comb sum by
            // 2*(1-feedback) keeps per-comb resonance bounded at ~2x while leaving the wet path
            // audible (comb-sum RMS gain ~1.66 at the preset room, ~1.04 at maximum room).
            // Soft clipping remains a safety net rather than the gain control.
            return sum * ((1f - feedback) * 2f)
        }

        fun reset() {
            combs.forEach { channel -> channel.forEach { it.reset() } }
            allPasses.forEach { channel -> channel.forEach { it.reset() } }
        }

        private class Comb(
            size: Int,
        ) {
            private val buffer = FloatArray(size.coerceAtLeast(1))
            private var index = 0
            private var damped = 0f

            fun process(
                x: Float,
                feedback: Float,
                damping: Float,
            ): Float {
                val out = buffer[index]
                damped = out * (1f - damping) + damped * damping
                buffer[index] = x + damped * feedback
                index = (index + 1) % buffer.size
                return out
            }

            fun reset() {
                buffer.fill(0f)
                index = 0
                damped = 0f
            }
        }

        private class AllPass(
            size: Int,
        ) {
            private val buffer = FloatArray(size.coerceAtLeast(1))
            private var index = 0

            fun process(x: Float): Float {
                val held = buffer[index]
                buffer[index] = x + held * 0.5f
                index = (index + 1) % buffer.size
                return held - x
            }

            fun reset() {
                buffer.fill(0f)
                index = 0
            }
        }

        private companion object {
            val COMB_TUNING = intArrayOf(1116, 1188, 1277, 1356)
            val ALLPASS_TUNING = intArrayOf(556, 441)
            const val STEREO_SPREAD = 23
        }
    }

    private companion object {
        const val MAX_REVERB_WET = 0.6f
        const val MIN_LOWPASS_HZ = 800f
        const val MAX_LOWPASS_HZ = 16000f
        const val MIN_CHOP_INTERVAL_MS = 1000
        const val MAX_CHOP_INTERVAL_MS = 12000
        const val MIN_CHOP_SLICE_MS = 40
        const val MAX_CHOP_SLICE_MS = 300
        const val MIN_CHOP_REPEAT_COUNT = 1
        const val MAX_CHOP_REPEAT_COUNT = 4
        const val CHOP_EVENT_CYCLE = 8
        const val WET_HIGHPASS_HZ = 220f
        const val CHOP_RING_MS = 300
        const val CHOP_FADE_MS = 4
        const val REVERB_WET_EPSILON = 0.001f
        const val SOFT_CLIP_KNEE = 0.95f
    }
}
