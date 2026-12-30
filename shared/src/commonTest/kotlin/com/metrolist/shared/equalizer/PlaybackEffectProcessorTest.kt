package com.metrolist.shared.equalizer

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val SAMPLE_RATE = 48000
private const val CHANNELS = 2
private const val BURST_HZ = 100.0

class PlaybackEffectProcessorTest {
    @Test
    fun legacyChopTimingStaysFixed() {
        val frames = SAMPLE_RATE * 3
        val random = Random(11)
        val dry = stereoSignal(frames) { (random.nextFloat() * 2f - 1f) * 0.2f }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 1000,
                chopSliceMs = 100,
                chopRepeatCount = 2,
            ),
        )
        processor.processPcmFloat(wet)

        assertEquals(dry.size, wet.size)
        val beforeFirstInterval = SAMPLE_RATE * 9 / 10
        for (frame in 0 until beforeFirstInterval) {
            for (channel in 0 until CHANNELS) {
                val index = frame * CHANNELS + channel
                assertEquals(dry[index], wet[index], "legacy chop changed frame $frame before first interval")
            }
        }
        val runs = changedFrameRuns(dry, wet)
        assertTrue(runs.isNotEmpty(), "legacy chop never fired")
        assertTrue(runs.first().first >= SAMPLE_RATE - 10, "legacy chop started too early at ${runs.first().first}")
    }

    @Test
    fun smartChopsAlignToOnsets() {
        val durationSeconds = 8
        val frames = SAMPLE_RATE * durationSeconds
        val random = Random(22)
        val kickPeriod = SAMPLE_RATE / 2
        val kickLength = (SAMPLE_RATE * 0.08).toInt()
        val dry =
            stereoSignal(frames) { frame ->
                val noise = (random.nextFloat() * 2f - 1f) * 0.015f
                val positionInKick = frame % kickPeriod
                val kick =
                    if (positionInKick < kickLength) {
                        val t = positionInKick.toDouble() / SAMPLE_RATE
                        (sin(2.0 * PI * 70.0 * t) * exp(-t / 0.02) * 0.8).toFloat()
                    } else {
                        0f
                    }
                noise + kick
            }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 2000,
                chopSliceMs = 160,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        val events = changedFrameRuns(dry, wet).filter { it.last - it.first >= SAMPLE_RATE / 5 }
        assertTrue(events.size >= 2, "expected at least two smart chop events, got ${events.size}")
        val kickTimesMs = (0..durationSeconds * 2).map { it * 500.0 }
        for (event in events) {
            val startMs = event.first * 1000.0 / SAMPLE_RATE
            val durationMs = (event.last - event.first + 1) * 1000.0 / SAMPLE_RATE
            assertTrue(
                kickTimesMs.any { abs(startMs - it) <= 40.0 },
                "chop starting at $startMs ms is not near a kick onset",
            )
            assertTrue(
                abs(durationMs - 1000.0) <= 250.0,
                "chop duration $durationMs ms should track two 500 ms beats",
            )
        }
    }

    @Test
    fun smartChopsSkipSilentTail() {
        val frames = SAMPLE_RATE * 6
        val loudFrames = (SAMPLE_RATE * 1.5).toInt()
        val random = Random(33)
        val dry =
            stereoSignal(frames) { frame ->
                val amplitude = if (frame < loudFrames) 0.2f else 0.001f
                (random.nextFloat() * 2f - 1f) * amplitude
            }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 2500,
                chopSliceMs = 160,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        for (frame in loudFrames until frames) {
            for (channel in 0 until CHANNELS) {
                val index = frame * CHANNELS + channel
                assertEquals(dry[index], wet[index], "silent tail frame $frame was chopped")
            }
        }
    }

    @Test
    fun makeupGainBoostsBeforeSoftClip() {
        val frames = SAMPLE_RATE * 2
        val random = Random(44)
        val dry = stereoSignal(frames) { (random.nextFloat() * 2f - 1f) * 0.25f }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(PlaybackEffectConfig(makeupGainDb = 2f))
        processor.processPcmFloat(wet)

        val ratioDb = 20.0 * log10(rms(wet) / rms(dry))
        assertTrue(ratioDb in 1.7..2.3, "makeup gain measured $ratioDb dB, expected ~+2 dB")

        val clampedFrames = SAMPLE_RATE / 2
        val clampedDry = stereoSignal(clampedFrames) { (random.nextFloat() * 2f - 1f) * 0.05f }
        val clampedWet = clampedDry.copyOf()
        val clampedProcessor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        clampedProcessor.update(PlaybackEffectConfig(makeupGainDb = 20f))
        clampedProcessor.processPcmFloat(clampedWet)
        val clampedRatioDb = 20.0 * log10(rms(clampedWet) / rms(clampedDry))
        assertTrue(clampedRatioDb in 8.6..9.4, "makeup gain clamp measured $clampedRatioDb dB, expected ~+9 dB")
    }

    @Test
    fun smartChopFallsBackToTimerWithoutOnsets() {
        val frames = SAMPLE_RATE * 6
        val dry =
            stereoSignal(frames) { frame ->
                val t = frame.toDouble() / SAMPLE_RATE
                (0.25 * sin(2.0 * PI * 997.0 * t)).toFloat()
            }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 1500,
                chopSliceMs = 160,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        val runs = changedFrameRuns(dry, wet, epsilon = 1e-4f, mergeGapFrames = SAMPLE_RATE * 5 / 100)
        assertTrue(runs.any { it.first >= SAMPLE_RATE * 15 / 10 - 100 }, "expected a fallback chop after the timer interval")
    }

    @Test
    fun smartChopDoesNotRepeatSilenceBeforeFirstOnset() {
        val frames = SAMPLE_RATE * 6
        val attackFrame = SAMPLE_RATE * 22 / 10
        val random = Random(55)
        val noiseAmplitude = (0.3 * sqrt(3.0)).toFloat()
        val dry =
            stereoSignal(frames) { frame ->
                if (frame < attackFrame) 0f else (random.nextFloat() * 2f - 1f) * noiseAmplitude
            }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 1000,
                chopSliceMs = 160,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        assertEquals(dry.size, wet.size)
        // A chop is pending from 1.0 s; with no prior onset before the attack at 2.2 s the fallback
        // timer (SMART_NO_BEAT_TIMEOUT_MS = 1500 ms) only fires at 2.5 s. The attack must play
        // untouched up to just before that fallback rather than repeating 700 ms of silence.
        val safeEnd = SAMPLE_RATE * 245 / 100
        for (frame in attackFrame until safeEnd) {
            for (channel in 0 until CHANNELS) {
                val index = frame * CHANNELS + channel
                assertEquals(dry[index], wet[index], "attack frame $frame was altered at ${frame * 1000 / SAMPLE_RATE} ms")
            }
        }
        val runs = changedFrameRuns(dry, wet)
        assertTrue(
            runs.any { it.first in SAMPLE_RATE * 245 / 100..SAMPLE_RATE * 26 / 10 },
            "pending chop fallback never fired after the first-onset skip",
        )
    }

    @Test
    fun smartSecondChopRepeatsFreshestBeatNotStaleSlice() {
        val frames = SAMPLE_RATE * 7
        val beatFrames = SAMPLE_RATE / 2
        val burstFrames = SAMPLE_RATE * 30 / 1000
        val hopFrames = SAMPLE_RATE * 5 / 1000
        val random = Random(71)
        // Each 500 ms beat carries constant-level uniform noise at a rising level, preceded by a
        // 30 ms 100 Hz burst that forces a reliable onset at the beat boundary without dominating
        // the beat's broadband RMS.
        val dry =
            stereoSignal(frames) { frame ->
                val beat = frame / beatFrames
                val level = beatLevel(beat)
                val noise = (random.nextFloat() * 2f - 1f) * level.toFloat()
                val positionInBeat = frame % beatFrames
                if (positionInBeat < burstFrames) {
                    val t = positionInBeat.toDouble() / SAMPLE_RATE
                    (sin(2.0 * PI * BURST_HZ * t) * 0.9).toFloat()
                } else {
                    noise
                }
            }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 2000,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        val chops = changedFrameRuns(dry, wet, epsilon = 1e-4f, mergeGapFrames = SAMPLE_RATE / 50)
        assertTrue(chops.size >= 2, "expected at least two smart chop events, got ${chops.size}")
        val second = chops[1]
        // A chop first takes effect one frame after the triggering hop, and the slice ends before
        // that hop. Rounding to the hop grid finds the trigger despite the one-frame fade delay.
        val triggerFrame = ((second.first + hopFrames / 2) / hopFrames) * hopFrames
        val freshBeat = (triggerFrame - hopFrames - 1).coerceAtLeast(0) / beatFrames
        val freshRms = beatLevel(freshBeat) / sqrt(3.0)
        val staleRms = beatLevel(freshBeat - 2) / sqrt(3.0)
        val chopRms = stereoRms(wet, second.first + SAMPLE_RATE / 200, second.last - SAMPLE_RATE / 200)
        assertTrue(
            abs(chopRms - freshRms) <= freshRms * 0.15,
            "second chop RMS $chopRms should match fresh beat $freshBeat RMS $freshRms",
        )
        val freshDistance = abs(chopRms - freshRms)
        val staleDistance = abs(chopRms - staleRms)
        assertTrue(
            freshDistance * 2.0 < staleDistance,
            "second chop RMS $chopRms should be closer to fresh $freshRms than stale $staleRms",
        )
    }

    @Test
    fun smartThirdChopUsesHalfBeatSlice() {
        val frames = SAMPLE_RATE * 14
        val beatFrames = SAMPLE_RATE / 2
        // Uniform noise at ~-25 dBFS RMS keeps the silent trailing half above the -42 dBFS slice gate.
        val dry = kickNoiseSignal(frames, seed = 81, noiseAmplitude = 0.097f)
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 2000,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        val chops =
            changedFrameRuns(dry, wet, epsilon = 1e-4f, mergeGapFrames = SAMPLE_RATE / 50)
                .filter { it.last - it.first >= SAMPLE_RATE / 2 }
        assertTrue(chops.size >= 3, "expected at least three smart chop events, got ${chops.size}")
        val windowOffsetFrames = SAMPLE_RATE * 100 / 1000
        val windowFrames = SAMPLE_RATE * 20 / 1000
        val searchMin = -(beatFrames + SAMPLE_RATE * 60 / 1000)
        val searchMax = -beatFrames / 4

        fun sourceShift(event: IntRange): Int {
            // The first fade-free play is an exact copy of a dry segment: find the dry frame that
            // correlates with wet during the chop, which reveals how far back the slice reaches.
            val wetStart = event.first + windowOffsetFrames
            var bestShift = searchMin
            var bestScore = Double.NEGATIVE_INFINITY
            for (shift in searchMin..searchMax) {
                var score = 0.0
                for (i in 0 until windowFrames) {
                    val w = wet[(wetStart + i) * CHANNELS].toDouble()
                    val d = dry[(wetStart + i + shift) * CHANNELS].toDouble()
                    score += w * d
                }
                if (score > bestScore) {
                    bestScore = score
                    bestShift = shift
                }
            }
            return bestShift
        }

        val fullShift = sourceShift(chops[0])
        val halfShift = sourceShift(chops[2])
        assertTrue(
            abs(fullShift + beatFrames) <= SAMPLE_RATE * 30 / 1000,
            "first chop should repeat the full beat, measured shift $fullShift frames",
        )
        assertTrue(
            abs(halfShift + beatFrames / 2) <= SAMPLE_RATE * 30 / 1000,
            "third chop should repeat the trailing half beat, measured shift $halfShift frames",
        )
    }

    @Test
    fun smartSpacingVariesDeterministically() {
        val frames = SAMPLE_RATE * 22
        val dry = kickNoiseSignal(frames, seed = 82, noiseAmplitude = 0.097f)
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 2000,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        val chopStarts =
            changedFrameRuns(dry, wet, epsilon = 1e-4f, mergeGapFrames = SAMPLE_RATE / 50)
                .filter { it.last - it.first >= SAMPLE_RATE / 2 }
                .map { it.first }
        assertTrue(chopStarts.size >= 4, "expected at least four smart chops, got ${chopStarts.size}")
        val gapsMs = chopStarts.zipWithNext { a, b -> (b - a) * 1000.0 / SAMPLE_RATE }
        val maxGapMs = gapsMs.maxOrNull() ?: 0.0
        val minGapMs = gapsMs.minOrNull() ?: 0.0
        val spreadMs = maxGapMs - minGapMs
        assertTrue(spreadMs > 300.0, "smart chop gaps should vary, spread was $spreadMs ms: $gapsMs")
        assertTrue(minGapMs >= 2000 * 0.7, "smart chop gap $minGapMs ms fell below 0.7 * interval: $gapsMs")
    }

    @Test
    fun chopEventEmittedOnLegacyTrigger() {
        val frames = SAMPLE_RATE * 2
        val random = Random(91)
        val dry = stereoSignal(frames) { (random.nextFloat() * 2f - 1f) * 0.2f }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        val events = mutableListOf<ChopEvent>()
        processor.onChopStarted = { events += it }
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 1000,
                chopSliceMs = 120,
                chopRepeatCount = 2,
            ),
        )
        processor.processPcmFloat(wet)

        assertEquals(1, events.size)
        val event = events.single()
        val expectedSlice = SAMPLE_RATE * 120 / 1000
        val expectedTrigger = SAMPLE_RATE.toLong()
        assertEquals(expectedTrigger, event.triggerFrame)
        assertEquals(expectedTrigger - expectedSlice, event.sliceStartFrame)
        assertEquals(expectedSlice, event.sliceFrames)
        assertEquals(expectedSlice * 2, event.totalFrames)
    }

    @Test
    fun chopEventEmittedOnSmartTrigger() {
        val frames = SAMPLE_RATE * 8
        val dry = kickNoiseSignal(frames, seed = 92)
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        val events = mutableListOf<ChopEvent>()
        processor.onChopStarted = { events += it }
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 2000,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        assertTrue(events.isNotEmpty(), "expected at least one smart chop event")
        val event = events.first()
        val beatFrames = SAMPLE_RATE / 2
        val hopFrames = SAMPLE_RATE * 5 / 1000
        val nearestKick = ((event.triggerFrame + beatFrames / 2) / beatFrames) * beatFrames
        assertTrue(
            abs(event.triggerFrame - nearestKick) <= 2L * hopFrames,
            "trigger frame ${event.triggerFrame} should land within two hops of the kick at $nearestKick",
        )
        assertTrue(event.sliceStartFrame < event.triggerFrame, "slice should precede the trigger")
        assertTrue(event.sliceFrames > 0, "slice should be non-empty")
        assertTrue(event.totalFrames >= event.sliceFrames, "total frames should include at least one play")
    }

    @Test
    fun choppedScrewedPredicateRequiresEnabledSmartChop() {
        assertTrue(PlaybackEffectConfig(chopEnabled = true, chopSmart = true).isChoppedScrewed)
        assertFalse(PlaybackEffectConfig(chopEnabled = true, chopSmart = false).isChoppedScrewed)
        assertFalse(PlaybackEffectConfig(chopEnabled = false, chopSmart = true).isChoppedScrewed)
    }

    @Test
    fun smartHalfBeatChopSkipsSilentTrailingHalf() {
        val frames = SAMPLE_RATE * 14
        val beatFrames = SAMPLE_RATE / 2
        val kickLength = SAMPLE_RATE * 80 / 1000
        val dry =
            stereoSignal(frames) { frame ->
                val positionInKick = frame % beatFrames
                if (positionInKick < kickLength) {
                    val t = positionInKick.toDouble() / SAMPLE_RATE
                    (sin(2.0 * PI * 70.0 * t) * exp(-t / 0.02) * 0.8).toFloat()
                } else {
                    0f
                }
            }
        val wet = dry.copyOf()
        val processor = PlaybackEffectProcessor(SAMPLE_RATE, CHANNELS)
        val events = mutableListOf<ChopEvent>()
        processor.onChopStarted = { events += it }
        processor.update(
            PlaybackEffectConfig(
                chopEnabled = true,
                chopIntervalMs = 2000,
                chopRepeatCount = 2,
                chopSmart = true,
            ),
        )
        processor.processPcmFloat(wet)

        assertTrue(events.size >= 2, "expected full-beat smart chops, got ${events.size} events")
        for (event in events) {
            val sliceRms = stereoRms(dry, event.sliceStartFrame.toInt(), (event.sliceStartFrame + event.sliceFrames - 1).toInt())
            val sliceDb = 20.0 * log10(sliceRms + 1e-12)
            assertTrue(
                sliceDb > -50.0,
                "half-beat chop repeated a silent slice at frame ${event.sliceStartFrame} ($sliceDb dBFS, ${event.sliceFrames} frames)",
            )
        }
        // After the second full-beat chop, a half-beat edit is due one 1.6x spacing interval after
        // it ends. Its trailing-half slice is digital silence, so the gate must skip it and leave
        // output untouched across two beats from the would-be timer point.
        val second = events[1]
        val chopIntervalFrames = SAMPLE_RATE * 2000 / 1000L
        val nextChopAt = second.triggerFrame + second.totalFrames + (chopIntervalFrames * 1.6).toLong()
        val windowEnd = (nextChopAt + 2L * beatFrames).coerceAtMost(frames.toLong())
        for (frame in nextChopAt.toInt() until windowEnd.toInt()) {
            for (channel in 0 until CHANNELS) {
                val index = frame * CHANNELS + channel
                assertEquals(
                    dry[index],
                    wet[index],
                    "silent trailing half-beat was chopped at frame $frame",
                )
            }
        }
    }

    private fun kickNoiseSignal(
        frames: Int,
        seed: Int,
        noiseAmplitude: Float = 0.004f,
    ): FloatArray {
        val beatFrames = SAMPLE_RATE / 2
        val kickLength = SAMPLE_RATE * 80 / 1000
        val random = Random(seed)
        return stereoSignal(frames) { frame ->
            val positionInKick = frame % beatFrames
            val kick =
                if (positionInKick < kickLength) {
                    val t = positionInKick.toDouble() / SAMPLE_RATE
                    (sin(2.0 * PI * 70.0 * t) * exp(-t / 0.02) * 0.8).toFloat()
                } else {
                    0f
                }
            // Broadband noise gives every slice non-repeating content so cross-correlation
            // identifies which dry frames a chop repeats; with the default level it stays below the
            // slice gate while the kick keeps onsets on the beat.
            val noise = (random.nextFloat() * 2f - 1f) * noiseAmplitude
            kick + noise
        }
    }

    private fun beatLevel(beat: Int): Double = 0.15 + 0.07 * beat.coerceIn(0, 11)

    private fun stereoRms(
        samples: FloatArray,
        startFrame: Int,
        endFrame: Int,
    ): Double {
        var sum = 0.0
        var count = 0
        for (frame in startFrame..endFrame) {
            for (channel in 0 until CHANNELS) {
                val value = samples[frame * CHANNELS + channel].toDouble()
                sum += value * value
                count++
            }
        }
        return sqrt(sum / count.coerceAtLeast(1))
    }

    private fun stereoSignal(
        frames: Int,
        mono: (Int) -> Float,
    ): FloatArray {
        val samples = FloatArray(frames * CHANNELS)
        for (frame in 0 until frames) {
            val value = mono(frame)
            samples[frame * CHANNELS] = value
            samples[frame * CHANNELS + 1] = value
        }
        return samples
    }

    private fun rms(samples: FloatArray): Double {
        var sum = 0.0
        for (sample in samples) sum += sample.toDouble() * sample
        return sqrt(sum / samples.size)
    }

    private fun changedFrameRuns(
        dry: FloatArray,
        wet: FloatArray,
        epsilon: Float = 1e-5f,
        mergeGapFrames: Int = SAMPLE_RATE / 50,
    ): List<IntRange> {
        val frames = dry.size / CHANNELS
        val runs = mutableListOf<IntRange>()
        var runStart = -1
        var lastChanged = -1
        for (frame in 0 until frames) {
            var diff = 0f
            for (channel in 0 until CHANNELS) {
                val index = frame * CHANNELS + channel
                diff = maxOf(diff, abs(wet[index] - dry[index]))
            }
            if (diff > epsilon) {
                if (runStart < 0) {
                    runStart = frame
                } else if (frame - lastChanged > mergeGapFrames) {
                    runs.add(runStart..lastChanged)
                    runStart = frame
                }
                lastChanged = frame
            }
        }
        if (runStart >= 0) runs.add(runStart..lastChanged)
        return runs
    }
}
