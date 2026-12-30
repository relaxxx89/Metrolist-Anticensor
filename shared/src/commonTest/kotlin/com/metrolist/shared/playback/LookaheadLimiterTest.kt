package com.metrolist.shared.playback

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val SAMPLE_RATE = 48000
private const val CHANNELS = 2
private const val PI2 = PI * 2.0

class LookaheadLimiterTest {
    @Test
    fun boostedBassNeverExceedsCeiling() {
        val ceiling = LookaheadLimiter(SAMPLE_RATE, CHANNELS).ceilingLinear
        assertEquals(0.891251f, ceiling, 1e-4f)
        for (boostDb in listOf(6.0, 9.0)) {
            val boost = 10.0.pow(boostDb / 20.0).toFloat()
            for (frequency in listOf(40.0, 60.0, 100.0)) {
                for (blockFrames in listOf(64, 137, 1024)) {
                    val signal = boostedSine(SAMPLE_RATE / 10, frequency, amplitude = 0.5f, gain = boost)
                    val prePeak = signal.maxOf { abs(it) }
                    assertTrue(prePeak > ceiling, "input peak $prePeak should exceed ceiling for $boostDb dB at $frequency Hz")

                    val floatLimiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
                    val floatOutput = processFloatBlocks(floatLimiter, signal, blockFrames)
                    assertTrue(
                        floatOutput.maxOf { abs(it) } <= ceiling + 1e-4f,
                        "float peak exceeded ceiling for $boostDb dB, $frequency Hz, block $blockFrames",
                    )
                    assertTrue(floatLimiter.gainReductionDb > 0f, "gain reduction should be reported")

                    val pcm16 = ShortArray(signal.size) { index -> toPcm16(signal[index]) }
                    val pcm16Limiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
                    val pcm16Output = processPcm16Blocks(pcm16Limiter, pcm16, blockFrames)
                    val pcm16Peak = pcm16Output.maxOf { abs(it.toInt()) }
                    assertTrue(
                        pcm16Peak <= ceiling * PCM16_SCALE + 1.5f,
                        "PCM16 peak $pcm16Peak exceeded ceiling for $boostDb dB, $frequency Hz, block $blockFrames",
                    )
                }
            }
        }
    }

    @Test
    fun blockBoundariesMatchSingleBlockWithoutClicks() {
        val boost = 10.0.pow(6.0 / 20.0).toFloat()
        val frames = SAMPLE_RATE / 3
        val signal = boostedSine(frames, 50.0, amplitude = 0.5f, gain = boost)
        val referenceLimiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
        val reference = signal.copyOf()
        referenceLimiter.processPcmFloat(reference)
        for (blockFrames in listOf(97, 128, 512, 4096)) {
            val limiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
            val split = processFloatBlocks(limiter, signal, blockFrames)
            var maxDifference = 0f
            for (index in reference.indices) {
                maxDifference = maxOf(maxDifference, abs(split[index] - reference[index]))
            }
            assertTrue(
                maxDifference <= 1e-3f,
                "block size $blockFrames diverged from single block by $maxDifference",
            )

            var maxSeamJump = 0f
            var maxInteriorJump = 0f
            for (frame in 1 until frames) {
                val jump = abs(split[frame * CHANNELS] - split[(frame - 1) * CHANNELS])
                if (frame % blockFrames == 0) {
                    maxSeamJump = maxOf(maxSeamJump, jump)
                } else {
                    maxInteriorJump = maxOf(maxInteriorJump, jump)
                }
            }
            assertTrue(
                maxSeamJump <= maxInteriorJump + 1e-4f,
                "block size $blockFrames seam jump $maxSeamJump exceeded interior slope $maxInteriorJump",
            )
        }
    }

    @Test
    fun suddenPeakAtBlockStartIsStillCeilingLimited() {
        val limiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
        val ceiling = limiter.ceilingLinear
        val frames = 256
        val block = FloatArray(frames * CHANNELS)
        for (frame in 0 until 4) {
            block[frame * CHANNELS] = 2.5f
            block[frame * CHANNELS + 1] = -2.5f
        }
        val output = block.copyOf()
        limiter.processPcmFloat(output)
        assertTrue(output.maxOf { abs(it) } <= ceiling + 1e-4f, "burst peak exceeded ceiling")
        assertTrue(abs(output[0]) <= ceiling + 1e-4f && abs(output[1]) <= ceiling + 1e-4f, "first peak exceeded ceiling")
        assertTrue(limiter.gainReductionDb > 0f)

        val pcmLimiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
        val pcm = ShortArray(frames * CHANNELS) { index -> if (index < 8) toPcm16(if (index % 2 == 0) 2.5f else -2.5f) else 0 }
        pcmLimiter.processPcm16(pcm)
        val pcmPeak = pcm.maxOf { abs(it.toInt()) }
        assertTrue(pcmPeak <= ceiling * PCM16_SCALE + 1.5f, "PCM16 burst peak $pcmPeak exceeded ceiling")
    }

    @Test
    fun quietSignalPassesThroughUnchanged() {
        val limiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
        val quiet =
            ShortArray(256) { index ->
                when (index % 4) {
                    0 -> 12000
                    1 -> -12000
                    2 -> 20000
                    else -> -20000
                }
            }
        val original = quiet.copyOf()
        val blocked = original.copyOf()
        val blockSize = 64
        var position = 0
        while (position < blocked.size) {
            val count = minOf(blockSize, blocked.size - position)
            val chunk = blocked.copyOfRange(position, position + count)
            limiter.processPcm16(chunk, count)
            chunk.copyInto(blocked, position)
            position += count
        }
        assertTrue(blocked.contentEquals(original), "quiet PCM16 changed")
        assertEquals(0f, limiter.gainReductionDb)

        val quietFloat =
            FloatArray(128) { index ->
                when (index % 4) {
                    0 -> 0.25f
                    1 -> -0.25f
                    2 -> 0.5f
                    else -> -0.5f
                }
            }
        val floatOriginal = quietFloat.copyOf()
        limiter.processPcmFloat(quietFloat)
        assertTrue(quietFloat.contentEquals(floatOriginal), "quiet float changed")
        assertEquals(0f, limiter.gainReductionDb)

        val loud = FloatArray(4800 * CHANNELS) { 2f }
        limiter.processPcmFloat(loud)
        assertTrue(limiter.gainReductionDb > 0f)
        limiter.reset()
        assertEquals(0f, limiter.gainReductionDb)
        val afterReset = floatOriginal.copyOf()
        limiter.processPcmFloat(afterReset)
        assertTrue(afterReset.contentEquals(floatOriginal), "reset did not restore unity gain")
    }

    @Test
    fun releaseRecoversSmoothly() {
        val limiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
        val burstFrames = 100
        val quietFrames = SAMPLE_RATE / 2
        val input =
            FloatArray((burstFrames + quietFrames) * CHANNELS) { index ->
                if (index / CHANNELS < burstFrames) 2f else 0.5f
            }
        val output = input.copyOf()
        limiter.processPcmFloat(output)
        val gains = FloatArray(burstFrames + quietFrames) { frame -> output[frame * CHANNELS] / input[frame * CHANNELS] }
        var previous = gains[burstFrames]
        var maxStep = 0f
        for (frame in burstFrames + 1 until gains.size) {
            val current = gains[frame]
            assertTrue(current + 1e-5f >= previous, "gain recovery was not monotonic at frame $frame")
            maxStep = maxOf(maxStep, current - previous)
            previous = current
        }
        assertTrue(maxStep < 0.001f, "release jumped by $maxStep in one frame")
        val recovered = gains.last()
        assertTrue(recovered > 0.99f && recovered <= 1f, "release did not approach unity: $recovered")
        assertTrue(abs(output.last() - 0.5f) < 0.005f, "quiet tail did not return to input level")
    }

    @Test
    fun stereoGainIsLinked() {
        val limiter = LookaheadLimiter(SAMPLE_RATE, CHANNELS)
        val frames = 512
        val left = 1.5f
        val right = 0.5f
        val input = FloatArray(frames * CHANNELS) { index -> if (index % 2 == 0) left else right }
        val output = input.copyOf()
        limiter.processPcmFloat(output)
        val ceiling = limiter.ceilingLinear
        for (frame in 1 until frames) {
            val leftGain = output[frame * 2] / left
            val rightGain = output[frame * 2 + 1] / right
            assertEquals(leftGain, rightGain, 1e-5f, "stereo channels were not limited together at frame $frame")
            assertTrue(output[frame * 2] <= ceiling + 1e-4f)
        }
    }

    @Test
    fun sampleRatesAndPartialBlocksHoldCeiling() {
        for (sampleRate in listOf(44100, 48000, 96000)) {
            val limiter = LookaheadLimiter(sampleRate, CHANNELS)
            val boost = 10.0.pow(9.0 / 20.0).toFloat()
            val frames = sampleRate / 20
            val input =
                FloatArray(frames * CHANNELS) { index ->
                    val frame = index / CHANNELS
                    (0.5 * sin(PI2 * 50.0 * frame / sampleRate) * boost.toDouble()).toFloat()
                }
            val output = FloatArray(input.size)
            var position = 0
            while (position < frames) {
                val block = minOf(113, frames - position)
                val count = block * CHANNELS
                val chunk = input.copyOfRange(position * CHANNELS, position * CHANNELS + count)
                limiter.processPcmFloat(chunk, count)
                chunk.copyInto(output, position * CHANNELS)
                position += block
            }
            assertTrue(output.maxOf { abs(it) } <= limiter.ceilingLinear + 1e-4f, "ceiling failed at $sampleRate Hz")
        }

        val mono = LookaheadLimiter(44100, channelCount = 1)
        val partial = floatArrayOf(2f, 2f, 2f, 0.123f)
        mono.processPcmFloat(partial, count = 3)
        assertTrue(abs(partial[0]) <= mono.ceilingLinear + 1e-4f)
        assertTrue(abs(partial[1]) <= mono.ceilingLinear + 1e-4f)
        assertTrue(abs(partial[2]) <= mono.ceilingLinear + 1e-4f)
        assertEquals(0.123f, partial[3], 0f, "trailing partial sample should not be touched")
    }

    private fun boostedSine(
        frames: Int,
        frequency: Double,
        amplitude: Float,
        gain: Float,
    ): FloatArray =
        FloatArray(frames * CHANNELS) { index ->
            val frame = index / CHANNELS
            (sin(PI2 * frequency * frame / SAMPLE_RATE.toDouble()) * amplitude.toDouble() * gain.toDouble()).toFloat()
        }

    private fun processFloatBlocks(
        limiter: LookaheadLimiter,
        input: FloatArray,
        blockFrames: Int,
    ): FloatArray {
        val output = FloatArray(input.size)
        val totalFrames = input.size / CHANNELS
        var position = 0
        while (position < totalFrames) {
            val frames = minOf(blockFrames, totalFrames - position)
            val count = frames * CHANNELS
            val block = input.copyOfRange(position * CHANNELS, position * CHANNELS + count)
            limiter.processPcmFloat(block, count)
            block.copyInto(output, position * CHANNELS)
            position += frames
        }
        return output
    }

    private fun processPcm16Blocks(
        limiter: LookaheadLimiter,
        input: ShortArray,
        blockFrames: Int,
    ): ShortArray {
        val output = ShortArray(input.size)
        val totalFrames = input.size / CHANNELS
        var position = 0
        while (position < totalFrames) {
            val frames = minOf(blockFrames, totalFrames - position)
            val count = frames * CHANNELS
            val block = input.copyOfRange(position * CHANNELS, position * CHANNELS + count)
            limiter.processPcm16(block, count)
            block.copyInto(output, position * CHANNELS)
            position += frames
        }
        return output
    }

    private fun toPcm16(sample: Float): Short =
        (sample * PCM16_SCALE)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()

    private companion object {
        const val PCM16_SCALE = 32768f
    }
}
