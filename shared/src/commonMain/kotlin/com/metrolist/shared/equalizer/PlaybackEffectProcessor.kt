/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.shared.equalizer

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tanh

data class ChopEvent(
    val triggerFrame: Long,
    val sliceStartFrame: Long,
    val sliceFrames: Int,
    val totalFrames: Int,
)

data class PlaybackEffectConfig(
    val reverbWet: Float = 0f,
    val reverbRoom: Float = 0.8f,
    val lowpassHz: Float = 0f,
    val chopEnabled: Boolean = false,
    val chopIntervalMs: Int = 4000,
    val chopSliceMs: Int = 120,
    val chopRepeatCount: Int = 2,
    val chopSmart: Boolean = false,
    val makeupGainDb: Float = 0f,
) {
    val isActive: Boolean
        get() = reverbWet > 0.001f || lowpassHz > 0f || chopEnabled || makeupGainDb != 0f

    /** Canonical "chopped & screwed mode active" predicate for UI tinting: smart beat chops. */
    val isChoppedScrewed: Boolean
        get() = chopEnabled && chopSmart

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
    private val smartChopFadeFrames = (sampleRate * SMART_CHOP_FADE_MS / 1000).coerceAtLeast(1)
    private val chopRing = Array(channelCount) { FloatArray(chopCapacity) }
    private val chopSnapshot = Array(channelCount) { FloatArray(chopCapacity) }
    private val lowpassState = FloatArray(channelCount)
    private val wetHighpassState = FloatArray(channelCount)
    private val wetHighpassCoeff = 1f - exp(-2f * PI.toFloat() * WET_HIGHPASS_HZ / sampleRate)
    private val reverb = Reverb(sampleRate, channelCount)

    private val hopFrames = (sampleRate.toLong() * SMART_HOP_MS / 1000L).toInt().coerceAtLeast(1)
    private val beatChopGrid = BeatChopGrid(hopFrames, smartChopFadeFrames)
    private val hopHistorySize = ((sampleRate.toLong() + hopFrames - 1L) / hopFrames).toInt().coerceAtLeast(1)
    private val smartMinSliceFrames = (sampleRate.toLong() * SMART_MIN_SLICE_MS / 1000L).toInt().coerceAtLeast(1)
    private val smartMaxSliceFrames = (sampleRate.toLong() * SMART_MAX_SLICE_MS / 1000L).toInt().coerceAtLeast(1)
    private val smartRefractoryFrames = (sampleRate.toLong() * SMART_REFRACTORY_MS / 1000L).toInt().coerceAtLeast(1)
    private val smartFallbackMinFrames = (sampleRate.toLong() * SMART_FALLBACK_MIN_MS / 1000L).toInt().coerceAtLeast(1)
    private val smartNoBeatTimeoutFrames = (sampleRate.toLong() * SMART_NO_BEAT_TIMEOUT_MS / 1000L).toInt().coerceAtLeast(1)
    private val smartLowBandCoeff = 1f - exp(-2f * PI.toFloat() * SMART_LOW_BAND_HZ / sampleRate)
    private val smartHighBandCoeff = 1f - exp(-2f * PI.toFloat() * SMART_HIGH_BAND_HZ / sampleRate)
    private val hopEnergyHistory = FloatArray(hopHistorySize)
    private val onsetFrames = LongArray(SMART_ONSET_HISTORY)
    private val beatScratch = FloatArray(SMART_BEAT_INTERVALS)
    private val beatDeviationScratch = FloatArray(SMART_BEAT_INTERVALS)

    private var appliedConfig: PlaybackEffectConfig? = null
    private var reverbWet = 0f
    private var lowpassCoeff = 0f
    private var makeupGainLinear = 1f
    private var chopEnabled = false
    private var chopSmart = false
    private var chopIntervalFrames = 0
    private var chopSliceFrames = 0
    private var chopRepeatCount = 2
    private var chopEventIndex = 0
    private var smartOnsetChopCount = 0

    private var ringWritePos = 0
    private var ringFilled = 0
    private var inputFramesProcessed = 0L
    private var nextChopAt = 0L
    private var chopRemaining = 0
    private var chopTotalFrames = 0
    private var chopActiveSliceFrames = 0
    private var chopPlayedFrames = 0
    private var chopReleaseRemaining = 0
    private var activeChopFadeFrames = chopFadeFrames

    private var lowBandLp = 0f
    private var highBandLp = 0f
    private var hopSamples = 0
    private var hopLowSum = 0f
    private var hopHighSum = 0f
    private var hopFullSum = 0f
    private var hopPrimed = false
    private var prevLogLow = LOW_STATE_LOG_DB
    private var prevLogHigh = LOW_STATE_LOG_DB
    private var prevFlux = 0f
    private var fluxMean = 0f
    private var fluxDeviation2 = 0f
    private var hopWritePos = 0
    private var hopFilled = 0
    private var runningEnergy = 0f
    private var onsetCount = 0
    private var onsetWritePos = 0
    private var lastOnsetFrame = -1L
    private var beatPeriodFrames = 0f
    private var beatConfident = false
    private var pendingChop = false
    private var pendingStartFrame = 0L

    /** Receives each chop in the processor's own post-tempo frame domain; failures stay off the audio path. */
    var onChopStarted: ((ChopEvent) -> Unit)? = null

    init {
        require(sampleRate > 0 && channelCount > 0)
        update(PlaybackEffectConfig.IDENTITY)
    }

    private fun emitChop(event: ChopEvent) {
        val listener = onChopStarted ?: return
        runCatching { listener(event) }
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
                chopSmart = config.chopSmart,
                makeupGainDb = config.makeupGainDb.coerceIn(MIN_MAKEUP_GAIN_DB, MAX_MAKEUP_GAIN_DB),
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
        chopSmart = normalized.chopSmart
        makeupGainLinear = 10.0.pow(normalized.makeupGainDb / 20.0).toFloat()
        val chopParamsChanged =
            previous == null ||
                previous.chopEnabled != normalized.chopEnabled ||
                previous.chopSmart != normalized.chopSmart ||
                previous.chopIntervalMs != normalized.chopIntervalMs ||
                previous.chopSliceMs != normalized.chopSliceMs ||
                previous.chopRepeatCount != normalized.chopRepeatCount
        if (!chopEnabled || chopParamsChanged) clearSmartState()
        val reschedule =
            previous == null ||
                previous.chopIntervalMs != normalized.chopIntervalMs ||
                previous.chopSliceMs != normalized.chopSliceMs ||
                previous.chopSmart != normalized.chopSmart ||
                (normalized.chopSmart && previous.chopRepeatCount != normalized.chopRepeatCount) ||
                (!previous.chopEnabled && normalized.chopEnabled)
        if (!chopEnabled) {
            chopRemaining = 0
            chopReleaseRemaining = 0
        } else if (reschedule) {
            nextChopAt = inputFramesProcessed + chopIntervalFrames
        }
    }

    fun reset() {
        clearChopState()
        clearSmartState()
        inputFramesProcessed = 0L
        nextChopAt = if (chopEnabled) chopIntervalFrames.toLong() else 0L
        lowpassState.fill(0f)
        wetHighpassState.fill(0f)
        reverb.reset()
    }

    private fun clearChopState() {
        chopRing.forEach { it.fill(0f) }
        chopSnapshot.forEach { it.fill(0f) }
        ringWritePos = 0
        ringFilled = 0
        chopRemaining = 0
        chopTotalFrames = 0
        chopActiveSliceFrames = 0
        chopPlayedFrames = 0
        chopReleaseRemaining = 0
        activeChopFadeFrames = chopFadeFrames
        chopEventIndex = 0
    }

    /** Copies the newest [slice] ring frames ending at [endPos] (exclusive) into [chopSnapshot]. */
    private fun captureChopSlice(
        slice: Int,
        endPos: Int = ringWritePos,
    ) {
        val wrapped = (slice - endPos).coerceAtLeast(0)
        for (channel in 0 until channelCount) {
            val ring = chopRing[channel]
            val snapshot = chopSnapshot[channel]
            if (wrapped > 0) ring.copyInto(snapshot, 0, chopCapacity - wrapped, chopCapacity)
            ring.copyInto(snapshot, wrapped, endPos - slice + wrapped, endPos)
        }
    }

    private fun clearSmartState() {
        beatChopGrid.reset()
        lowBandLp = 0f
        highBandLp = 0f
        hopSamples = 0
        hopLowSum = 0f
        hopHighSum = 0f
        hopFullSum = 0f
        hopPrimed = false
        prevLogLow = LOW_STATE_LOG_DB
        prevLogHigh = LOW_STATE_LOG_DB
        prevFlux = 0f
        fluxMean = 0f
        fluxDeviation2 = 0f
        hopWritePos = 0
        hopFilled = 0
        hopEnergyHistory.fill(0f)
        runningEnergy = 0f
        onsetCount = 0
        onsetWritePos = 0
        lastOnsetFrame = -1L
        onsetFrames.fill(0L)
        beatPeriodFrames = 0f
        beatConfident = false
        pendingChop = false
        pendingStartFrame = 0L
        smartOnsetChopCount = 0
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
            if (chopEnabled && !chopSmart && chopRemaining == 0 && chopReleaseRemaining == 0 && inputFramesProcessed >= nextChopAt &&
                ringFilled >= chopSliceFrames
            ) {
                val slice = chopSliceFrames.coerceAtMost(ringFilled)
                captureChopSlice(slice)
                chopPlayedFrames = 0
                chopReleaseRemaining = 0
                chopActiveSliceFrames = slice
                activeChopFadeFrames = chopFadeFrames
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
                val event =
                    ChopEvent(
                        triggerFrame = inputFramesProcessed,
                        sliceStartFrame = inputFramesProcessed - slice,
                        sliceFrames = slice,
                        totalFrames = slice * plays,
                    )
                emitChop(event)
                chopTotalFrames = event.totalFrames
                chopRemaining = event.totalFrames
                chopEventIndex++
            }
            val chopping = chopRemaining > 0
            val releasing = !chopping && chopReleaseRemaining > 0
            val chopFade = activeChopFadeFrames
            val fadeWeight =
                when {
                    chopping -> {
                        val elapsed = chopTotalFrames - chopRemaining
                        minOf(elapsed, chopFade).toFloat() / chopFade
                    }

                    releasing -> {
                        chopReleaseRemaining.toFloat() / chopFade
                    }

                    else -> {
                        0f
                    }
                }
            val sliceFrames = chopActiveSliceFrames
            // A single deck cut never wraps. Blending its tail into the attack would smear it.
            val wrapHalf =
                if (chopSmart && chopTotalFrames == sliceFrames) 0 else (chopFade / 2).coerceIn(1, (sliceFrames / 2).coerceAtLeast(1))
            // The final play ends on the raw slice tail so the release fade continues from it without a jump.
            val finalPlay = chopping && chopRemaining <= sliceFrames
            val currentOffset: Int
            val otherOffset: Int
            val wrapWeight: Float
            val blendFromOther: Boolean
            if (releasing) {
                currentOffset = (sliceFrames - 1).coerceAtLeast(0)
                otherOffset = currentOffset
                wrapWeight = 0f
                blendFromOther = false
            } else if (chopping && !finalPlay && chopPlayedFrames >= sliceFrames - wrapHalf) {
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
            var monoSum = 0f
            for (channel in 0 until channelCount) {
                val index = base + channel
                val input = read(index)
                monoSum += input
                // Input keeps writing to the ring during chops so the next slice captures fresh audio;
                // the active chop reads the snapshot taken when it started.
                chopRing[channel][ringWritePos] = input
                var sample: Float
                if (chopping || releasing) {
                    // Chops substitute repeated frames for incoming frames without inserting frames, so
                    // output frame counts and playback position clocks stay aligned.
                    val repeated =
                        if (wrapWeight > 0f && otherOffset != currentOffset) {
                            val current = chopSnapshot[channel][currentOffset]
                            val other = chopSnapshot[channel][otherOffset]
                            if (blendFromOther) other + (current - other) * wrapWeight else current + (other - current) * wrapWeight
                        } else {
                            chopSnapshot[channel][currentOffset]
                        }
                    sample = input + (repeated - input) * fadeWeight
                } else {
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
                if (makeupGainLinear != 1f) sample *= makeupGainLinear
                write(index, softClip(sample))
            }
            inputFramesProcessed++
            if (chopping) {
                chopPlayedFrames++
                if (chopPlayedFrames >= chopActiveSliceFrames) chopPlayedFrames = 0
                chopRemaining--
                if (chopRemaining == 0) {
                    chopPlayedFrames = chopActiveSliceFrames - 1
                    chopReleaseRemaining = chopFade
                }
            } else if (releasing) {
                chopReleaseRemaining--
                if (chopReleaseRemaining == 0) {
                    chopPlayedFrames = 0
                    if (!(chopSmart && chopRepeatCount == 1)) {
                        nextChopAt =
                            inputFramesProcessed +
                            if (chopSmart) smartChopSpacingFrames() else chopIntervalFrames
                    }
                }
            }
            ringWritePos++
            if (ringWritePos >= chopCapacity) ringWritePos = 0
            if (ringFilled < chopCapacity) ringFilled++
            if (chopEnabled && chopSmart) {
                val mono = monoSum / channelCount
                lowBandLp += smartLowBandCoeff * (mono - lowBandLp)
                highBandLp += smartHighBandCoeff * (mono - highBandLp)
                val low = lowBandLp
                val high = mono - highBandLp
                hopLowSum += low * low
                hopHighSum += high * high
                hopFullSum += mono * mono
                hopSamples++
                if (hopSamples >= hopFrames) processSmartHop()
            }
        }
    }

    private fun processSmartHop() {
        val invHop = 1f / hopFrames
        val lowMean = hopLowSum * invHop
        val highMean = hopHighSum * invHop
        val fullMean = hopFullSum * invHop
        val highDb = 10f * log10(highMean + ENERGY_EPS)
        hopLowSum = 0f
        hopHighSum = 0f
        hopFullSum = 0f
        hopSamples = 0

        runningEnergy += (fullMean - runningEnergy) * SMART_LEVEL_EMA_ALPHA

        hopEnergyHistory[hopWritePos] = fullMean
        hopWritePos++
        if (hopWritePos >= hopHistorySize) hopWritePos = 0
        if (hopFilled < hopHistorySize) hopFilled++

        // One repeat is a deck double. Multi-repeat presets retain the onset-driven stutter
        // pattern, including their half-beat fills and timer fallback.
        if (chopRepeatCount == 1) {
            val beat = beatChopGrid.advance(inputFramesProcessed, highDb, lowMean, chopIntervalFrames, chopSliceFrames)
            if (beat > 0) {
                if (chopRemaining == 0 && chopReleaseRemaining == 0 && ringFilled >= beat &&
                    passesSliceGate(sliceRmsDb(beat, excludedNewestHops = 2, trimExcludedHops = true))
                ) {
                    captureChopSlice(beat)
                    startSmartChop(beat, plays = 1, sourceEndFrame = inputFramesProcessed)
                } else {
                    beatChopGrid.onChopRejected(inputFramesProcessed, chopIntervalFrames)
                }
            }
            return
        }
        val lowDb = 10f * log10(lowMean + ENERGY_EPS)
        val fullDb = 10f * log10(fullMean + ENERGY_EPS)
        val flux =
            if (!hopPrimed) {
                hopPrimed = true
                prevLogLow = lowDb
                prevLogHigh = highDb
                0f
            } else {
                val risingLow = maxOf(0f, lowDb - prevLogLow)
                val risingHigh = maxOf(0f, highDb - prevLogHigh)
                prevLogLow = lowDb
                prevLogHigh = highDb
                risingLow + risingHigh
            }
        val threshold = fluxMean + SMART_FLUX_THRESHOLD_K * sqrt(fluxDeviation2)
        val fluxDelta = flux - fluxMean
        fluxMean += SMART_FLUX_EMA_ALPHA * fluxDelta
        fluxDeviation2 += SMART_FLUX_EMA_ALPHA * (fluxDelta * fluxDelta - fluxDeviation2)
        val nowFrame = inputFramesProcessed
        val onset =
            flux > threshold && flux > prevFlux &&
                (lastOnsetFrame < 0L || nowFrame - lastOnsetFrame >= smartRefractoryFrames) &&
                fullDb > SMART_ONSET_FLOOR_DB
        prevFlux = flux

        var previousOnsetFrame = -1L
        if (onset) {
            previousOnsetFrame = lastOnsetFrame
            recordOnset(nowFrame)
        }
        if (!chopEnabled || !chopSmart || chopRemaining > 0 || chopReleaseRemaining > 0) return
        if (!pendingChop && nowFrame >= nextChopAt) {
            pendingChop = true
            pendingStartFrame = nextChopAt
        }
        if (!pendingChop) return
        if (onset && previousOnsetFrame >= 0L) {
            val span = nowFrame - previousOnsetFrame - hopFrames
            if (span >= smartMinSliceFrames) {
                if (tryStartSmartChop(span, fromOnset = true)) return
            }
        }
        val timeoutFrames =
            if (beatConfident && beatPeriodFrames > 0f) {
                maxOf(
                    (beatPeriodFrames * SMART_BEAT_FALLBACK_MULTIPLIER).roundToInt().toLong(),
                    smartFallbackMinFrames.toLong(),
                )
            } else {
                smartNoBeatTimeoutFrames.toLong()
            }
        if (nowFrame - pendingStartFrame >= timeoutFrames) {
            val fallbackSlice = chopSliceFrames.coerceAtMost(ringFilled)
            if (fallbackSlice > 0 && tryStartSmartChop(fallbackSlice.toLong(), fromOnset = false)) return
            pendingChop = false
            nextChopAt = nowFrame + (chopIntervalFrames / 2).coerceAtLeast(1)
        }
    }

    private fun tryStartSmartChop(
        requestedSliceFrames: Long,
        fromOnset: Boolean,
    ): Boolean {
        if (ringFilled <= 0) return false
        val rawSlice =
            if (fromOnset) {
                // Every third onset-triggered chop takes the second half of the last beat interval so
                // edits cluster on the half beat as well as the full beat; repeats re-fit to the beat.
                val sliceFrames =
                    if (smartOnsetChopCount % SMART_CHOP_HALF_BEAT_EVERY == SMART_CHOP_HALF_BEAT_EVERY - 1) {
                        requestedSliceFrames / 2
                    } else {
                        requestedSliceFrames
                    }
                sliceFrames.coerceIn(smartMinSliceFrames.toLong(), smartMaxSliceFrames.toLong()).toInt()
            } else {
                requestedSliceFrames.toInt()
            }
        val slice = rawSlice.coerceAtMost(ringFilled).coerceAtMost(chopCapacity).coerceAtLeast(1)
        val excludedHops = if (fromOnset) 1 else 2
        if (!passesSliceGate(sliceRmsDb(slice, excludedNewestHops = excludedHops, trimExcludedHops = !fromOnset))) {
            return false
        }
        val plays = smartPlaysFor(slice)
        if (fromOnset) {
            // End one hop before the newest frame so the slice spans the audio between onset hops.
            val shifted = ringWritePos - hopFrames
            captureChopSlice(slice, if (shifted < 0) shifted + chopCapacity else shifted)
        } else {
            captureChopSlice(slice)
        }
        // processSmartHop runs after the frame that completed the hop, so inputFramesProcessed is
        // already the index of the first substituted frame; the onset slice ends one hop earlier.
        val sourceEndFrame = inputFramesProcessed - if (fromOnset) hopFrames else 0
        startSmartChop(slice, plays, sourceEndFrame)
        if (fromOnset) smartOnsetChopCount++
        pendingChop = false
        return true
    }

    private fun startSmartChop(
        slice: Int,
        plays: Int,
        sourceEndFrame: Long,
    ) {
        val event =
            ChopEvent(
                triggerFrame = inputFramesProcessed,
                sliceStartFrame = sourceEndFrame - slice,
                sliceFrames = slice,
                totalFrames = slice * plays,
            )
        chopPlayedFrames = 0
        chopReleaseRemaining = 0
        chopActiveSliceFrames = slice
        activeChopFadeFrames = smartChopFadeFrames
        chopTotalFrames = event.totalFrames
        chopRemaining = event.totalFrames
        chopEventIndex++
        emitChop(event)
    }

    /**
     * Wait after a completed smart chop, scaled by a deterministic eight-event pattern indexed by
     * [chopEventIndex] at scheduling time (already advanced past the chop that just finished). The
     * wait is capped at the user's interval plus at most one confident beat so smart pauses stay
     * short while edits still cluster unevenly instead of following a strict timer.
     */
    private fun smartChopSpacingFrames(): Int {
        val scaled =
            (chopIntervalFrames * SMART_CHOP_SPACING_FACTORS[chopEventIndex % SMART_CHOP_SPACING_FACTORS.size])
                .roundToInt()
        val maxWait =
            if (beatConfident && beatPeriodFrames > 0f) {
                chopIntervalFrames + beatPeriodFrames.roundToInt()
            } else {
                chopIntervalFrames
            }
        return scaled.coerceIn(1, maxWait)
    }

    private fun smartPlaysFor(sliceFrames: Int): Int {
        if (!beatConfident || beatPeriodFrames <= 0f) return chopRepeatCount
        val scaled = chopRepeatCount.toFloat() * beatPeriodFrames / sliceFrames.toFloat()
        return scaled.roundToInt().coerceIn(1, MAX_CHOP_REPEAT_COUNT)
    }

    /**
     * RMS of the hops inside [sliceFrames]. An onset slice is captured shifted back one hop, so
     * skipping the triggering hop leaves the slice window intact. Other slices are unshifted:
     * skipping [excludedNewestHops] also shrinks the hop window by the same whole hops (rounded
     * down), so the gate never averages hops from before the slice start.
     */
    private fun sliceRmsDb(
        sliceFrames: Int,
        excludedNewestHops: Int = 0,
        trimExcludedHops: Boolean = false,
    ): Float {
        val availableHops = hopFilled - excludedNewestHops
        if (availableHops <= 0) return LOW_STATE_LOG_DB
        val hopWindow =
            if (trimExcludedHops) {
                sliceFrames / hopFrames - excludedNewestHops
            } else {
                (sliceFrames + hopFrames - 1) / hopFrames
            }
        if (hopWindow <= 0) return LOW_STATE_LOG_DB
        val hops = hopWindow.coerceAtMost(availableHops)
        var sum = 0f
        val first = 1 + excludedNewestHops
        for (i in first until first + hops) {
            var index = hopWritePos - i
            if (index < 0) index += hopHistorySize
            sum += hopEnergyHistory[index]
        }
        return 10f * log10(sum / hops + ENERGY_EPS)
    }

    private fun passesSliceGate(sliceDb: Float): Boolean {
        val runningDb = 10f * log10(runningEnergy + ENERGY_EPS)
        return sliceDb >= SMART_SLICE_FLOOR_DB && sliceDb >= runningDb - SMART_RELATIVE_GATE_DB
    }

    private fun recordOnset(frame: Long) {
        onsetFrames[onsetWritePos] = frame
        onsetWritePos++
        if (onsetWritePos >= SMART_ONSET_HISTORY) onsetWritePos = 0
        if (onsetCount < SMART_ONSET_HISTORY) onsetCount++
        lastOnsetFrame = frame
        updateBeatEstimate()
    }

    private fun onsetAtChronological(offset: Int): Long {
        val start = if (onsetCount < SMART_ONSET_HISTORY) 0 else onsetWritePos
        var index = start + offset
        if (index >= SMART_ONSET_HISTORY) index -= SMART_ONSET_HISTORY
        return onsetFrames[index]
    }

    private fun updateBeatEstimate() {
        val intervalCount = onsetCount - 1
        if (intervalCount <= 0) {
            beatPeriodFrames = 0f
            beatConfident = false
            return
        }
        val used = minOf(intervalCount, SMART_BEAT_INTERVALS)
        for (i in 0 until used) {
            val newer = onsetAtChronological(onsetCount - 1 - i)
            val older = onsetAtChronological(onsetCount - 2 - i)
            var seconds = (newer - older).toFloat() / sampleRate
            while (seconds < SMART_MIN_BEAT_SECONDS) seconds *= 2f
            while (seconds > SMART_MAX_BEAT_SECONDS) seconds *= 0.5f
            beatScratch[i] = seconds
        }
        sortScratch(beatScratch, used)
        val median =
            if (used % 2 == 1) {
                beatScratch[used / 2]
            } else {
                (beatScratch[used / 2 - 1] + beatScratch[used / 2]) * 0.5f
            }
        for (i in 0 until used) beatDeviationScratch[i] = abs(beatScratch[i] - median)
        sortScratch(beatDeviationScratch, used)
        val mad =
            if (used % 2 == 1) {
                beatDeviationScratch[used / 2]
            } else {
                (beatDeviationScratch[used / 2 - 1] + beatDeviationScratch[used / 2]) * 0.5f
            }
        beatPeriodFrames = median * sampleRate
        beatConfident = used >= SMART_MIN_BEAT_INTERVALS && median > 0f && mad / median < SMART_BEAT_MAD_RATIO
    }

    private fun sortScratch(
        values: FloatArray,
        count: Int,
    ) {
        for (i in 1 until count) {
            val value = values[i]
            var j = i - 1
            while (j >= 0 && values[j] > value) {
                values[j + 1] = values[j]
                j--
            }
            values[j + 1] = value
        }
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
        const val CHOP_RING_MS = 900
        const val CHOP_FADE_MS = 4
        const val SMART_CHOP_FADE_MS = 16
        const val SMART_CHOP_HALF_BEAT_EVERY = 3
        val SMART_CHOP_SPACING_FACTORS = floatArrayOf(1.0f, 1.0f, 1.6f, 0.8f, 1.0f, 2.2f, 1.0f, 1.3f)
        const val REVERB_WET_EPSILON = 0.001f
        const val SOFT_CLIP_KNEE = 0.95f
        const val MIN_MAKEUP_GAIN_DB = -6f
        const val MAX_MAKEUP_GAIN_DB = 9f
        const val SMART_HOP_MS = 5
        const val SMART_ONSET_HISTORY = 24
        const val SMART_BEAT_INTERVALS = 12
        const val SMART_MIN_SLICE_MS = 120
        const val SMART_MAX_SLICE_MS = 700
        const val SMART_REFRACTORY_MS = 120
        const val SMART_ONSET_FLOOR_DB = -50f
        const val SMART_SLICE_FLOOR_DB = -42f
        const val SMART_RELATIVE_GATE_DB = 32f
        const val SMART_FALLBACK_MIN_MS = 600
        const val SMART_NO_BEAT_TIMEOUT_MS = 1500
        const val SMART_BEAT_FALLBACK_MULTIPLIER = 1.5f
        const val SMART_MIN_BEAT_SECONDS = 0.28f
        const val SMART_MAX_BEAT_SECONDS = 1f
        const val SMART_BEAT_MAD_RATIO = 0.18f
        const val SMART_MIN_BEAT_INTERVALS = 6
        const val SMART_FLUX_EMA_ALPHA = 0.05f
        const val SMART_FLUX_THRESHOLD_K = 3f
        const val SMART_LEVEL_EMA_ALPHA = 0.02f
        const val SMART_LOW_BAND_HZ = 180f
        const val SMART_HIGH_BAND_HZ = 1200f
        const val ENERGY_EPS = 1e-12f
        const val LOW_STATE_LOG_DB = -120f
    }
}
