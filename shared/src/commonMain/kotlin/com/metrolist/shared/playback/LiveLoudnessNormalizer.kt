package com.metrolist.shared.playback

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Streaming BS.1770-style loudness estimator and gain follower. One instance belongs to one audio
 * pipeline; state is not thread-safe and must be driven from the audio thread only.
 */
class LiveLoudnessNormalizer(
    private val sampleRate: Int,
    private val channelCount: Int,
    targetLufs: Float,
) {
    var targetLufs: Float = targetLufs.coerceIn(MIN_TARGET_LUFS, MAX_TARGET_LUFS)
        set(value) {
            field = value.coerceIn(MIN_TARGET_LUFS, MAX_TARGET_LUFS)
        }

    /** Current smoothed linear gain; stays at unity until enough gated audio has accumulated. */
    val gain: Float
        get() = gainLinear

    /** Gated integrated loudness over accumulated blocks, null until [gatedSeconds] reaches 2. */
    val integratedLoudnessLufs: Double?
        get() = if (gatedSeconds >= MIN_GATED_SECONDS) integratedLufs else null

    // The integrated history still contains the remix after the user turns it off.
    private var containsRemix = false
    val originalLoudnessLufs: Double?
        get() = if (containsRemix) null else integratedLoudnessLufs

    fun markRemixed() {
        containsRemix = true
    }

    /** Seconds of audio from blocks that passed the absolute gate. */
    var gatedSeconds: Double = 0.0
        private set

    private val hopFrames = (sampleRate / HOPS_PER_SECOND).coerceAtLeast(1)
    private val shelfCoefficients = highShelfCoefficients(sampleRate, SHELF_FREQUENCY_HZ, SHELF_GAIN_DB, SHELF_Q)
    private val highpassCoefficients = highpassCoefficients(sampleRate, HIGHPASS_FREQUENCY_HZ, HIGHPASS_Q)
    private val absoluteGatePower = 10.0.pow((ABSOLUTE_GATE_LUFS - LOUDNESS_OFFSET) / 10.0)
    private val relativeGatePowerRatio = 10.0.pow(-RELATIVE_GATE_LU / 10.0)

    private val shelfX1 = FloatArray(channelCount)
    private val shelfX2 = FloatArray(channelCount)
    private val shelfY1 = FloatArray(channelCount)
    private val shelfY2 = FloatArray(channelCount)
    private val highpassX1 = FloatArray(channelCount)
    private val highpassX2 = FloatArray(channelCount)
    private val highpassY1 = FloatArray(channelCount)
    private val highpassY2 = FloatArray(channelCount)

    private var hopAccumulatedFrames = 0
    private var hopSquareSum = 0f
    private val hopMeans = FloatArray(HOP_WINDOW)
    private var hopWritePos = 0
    private var hopFilled = 0

    private var blockPowers = FloatArray(INITIAL_BLOCK_CAPACITY)
    private var blockHead = 0
    private var blockCount = 0
    private var integratedLufs: Double? = null
    private var gainDb = 0.0
    private var gainLinear = 1f

    fun processPcm16(
        samples: ShortArray,
        count: Int = samples.size,
    ) {
        val frames = count.coerceAtMost(samples.size) / channelCount
        var index = 0
        for (frame in 0 until frames) {
            var frameEnergy = 0f
            for (channel in 0 until channelCount) {
                val sample = samples[index++] / PCM16_SCALE
                val weighted = kWeight(channel, sample)
                frameEnergy += weighted * weighted
            }
            consumeFrameEnergy(frameEnergy)
        }
    }

    fun processPcmFloat(
        samples: FloatArray,
        count: Int = samples.size,
    ) {
        val frames = count.coerceAtMost(samples.size) / channelCount
        var index = 0
        for (frame in 0 until frames) {
            var frameEnergy = 0f
            for (channel in 0 until channelCount) {
                val weighted = kWeight(channel, samples[index++])
                frameEnergy += weighted * weighted
            }
            consumeFrameEnergy(frameEnergy)
        }
    }

    fun reset() {
        containsRemix = false
        shelfX1.fill(0f)
        shelfX2.fill(0f)
        shelfY1.fill(0f)
        shelfY2.fill(0f)
        highpassX1.fill(0f)
        highpassX2.fill(0f)
        highpassY1.fill(0f)
        highpassY2.fill(0f)
        hopAccumulatedFrames = 0
        hopSquareSum = 0f
        hopMeans.fill(0f)
        hopWritePos = 0
        hopFilled = 0
        blockHead = 0
        blockCount = 0
        integratedLufs = null
        gatedSeconds = 0.0
        gainDb = 0.0
        gainLinear = 1f
    }

    private fun kWeight(
        channel: Int,
        input: Float,
    ): Float {
        val shelf = shelfCoefficients
        val shelved =
            shelf.b0 * input + shelf.b1 * shelfX1[channel] + shelf.b2 * shelfX2[channel] -
                shelf.a1 * shelfY1[channel] - shelf.a2 * shelfY2[channel]
        shelfX2[channel] = shelfX1[channel]
        shelfX1[channel] = input
        shelfY2[channel] = shelfY1[channel]
        shelfY1[channel] = shelved
        val highpass = highpassCoefficients
        val filtered =
            highpass.b0 * shelved + highpass.b1 * highpassX1[channel] + highpass.b2 * highpassX2[channel] -
                highpass.a1 * highpassY1[channel] - highpass.a2 * highpassY2[channel]
        highpassX2[channel] = highpassX1[channel]
        highpassX1[channel] = shelved
        highpassY2[channel] = highpassY1[channel]
        highpassY1[channel] = filtered
        return filtered
    }

    private fun consumeFrameEnergy(frameEnergy: Float) {
        hopSquareSum += frameEnergy
        hopAccumulatedFrames++
        if (hopAccumulatedFrames < hopFrames) return
        val hopMean = hopSquareSum / hopFrames
        hopSquareSum = 0f
        hopAccumulatedFrames = 0
        hopMeans[hopWritePos] = hopMean
        hopWritePos = (hopWritePos + 1) % HOP_WINDOW
        if (hopFilled < HOP_WINDOW) hopFilled++
        if (hopFilled >= HOP_WINDOW) {
            var blockSum = 0f
            for (value in hopMeans) blockSum += value
            addBlock(blockSum / HOP_WINDOW)
        }
    }

    private fun addBlock(z: Float) {
        val evicted = storeBlock(z)
        if (evicted > 0f && evicted > absoluteGatePower) {
            gatedSeconds = (gatedSeconds - HOP_SECONDS).coerceAtLeast(0.0)
        }
        if (z > 0f && z > absoluteGatePower) gatedSeconds += HOP_SECONDS
        refreshIntegrated()
        if (gatedSeconds >= MIN_GATED_SECONDS) updateGain()
    }

    /** Stores [z] in the circular block buffer and returns the evicted block power, or -1f when none was evicted. */
    private fun storeBlock(z: Float): Float {
        if (blockCount == MAX_BLOCKS) {
            val evicted = blockPowers[blockHead]
            blockPowers[blockHead] = z
            blockHead = (blockHead + 1) % blockPowers.size
            return evicted
        }
        if (blockCount == blockPowers.size) {
            val grown = FloatArray(minOf(blockPowers.size * 2, MAX_BLOCKS))
            for (i in 0 until blockCount) {
                grown[i] = blockPowers[(blockHead + i) % blockPowers.size]
            }
            blockPowers = grown
            blockHead = 0
        }
        blockPowers[(blockHead + blockCount) % blockPowers.size] = z
        blockCount++
        return -1f
    }

    private fun refreshIntegrated() {
        var absoluteSum = 0.0
        var absoluteCount = 0
        for (i in 0 until blockCount) {
            val z = blockPowers[(blockHead + i) % blockPowers.size]
            if (z.toDouble() > absoluteGatePower) {
                absoluteSum += z
                absoluteCount++
            }
        }
        if (absoluteCount == 0) {
            integratedLufs = null
            return
        }
        val relativeGatePower = absoluteSum / absoluteCount * relativeGatePowerRatio
        val gatePower = maxOf(absoluteGatePower, relativeGatePower)
        var gatedSum = 0.0
        var gatedCount = 0
        for (i in 0 until blockCount) {
            val z = blockPowers[(blockHead + i) % blockPowers.size]
            if (z.toDouble() > gatePower) {
                gatedSum += z
                gatedCount++
            }
        }
        integratedLufs =
            if (gatedCount > 0) {
                LOUDNESS_OFFSET + 10.0 * log10(gatedSum / gatedCount)
            } else {
                null
            }
    }

    private fun updateGain() {
        val integrated = integratedLufs ?: return
        val desiredDb = (targetLufs.toDouble() - integrated).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)
        val trust = min(1.0, gatedSeconds / TRUST_SECONDS)
        val targetDb = desiredDb * trust
        val delta = targetDb - gainDb
        val step =
            if (delta > 0.0) {
                min(delta, MAX_GAIN_RISE_DB_PER_HOP)
            } else {
                maxOf(delta, -MAX_GAIN_FALL_DB_PER_HOP)
            }
        gainDb += step
        gainLinear = 10.0.pow(gainDb / 20.0).toFloat()
    }

    private class BiquadCoefficients(
        val b0: Float,
        val b1: Float,
        val b2: Float,
        val a1: Float,
        val a2: Float,
    )

    companion object {
        /** Gated seconds before an integrated loudness estimate may be reported; early provisional reporting was reverted because short windows biased persisted values. */
        const val REPORT_MIN_GATED_SECONDS = 20.0

        /** Gated seconds after which a live estimate covers the accumulated playback reliably. */
        const val REPORT_FULL_GATED_SECONDS = 20.0

        private const val PCM16_SCALE = 32768f
        private const val HOPS_PER_SECOND = 10
        private const val HOP_SECONDS = 0.1
        private const val HOP_WINDOW = 4
        private const val MAX_BLOCKS = 7200
        private const val INITIAL_BLOCK_CAPACITY = 512
        private const val LOUDNESS_OFFSET = -0.691
        private const val ABSOLUTE_GATE_LUFS = -70.0
        private const val RELATIVE_GATE_LU = 10.0
        private const val MIN_GATED_SECONDS = 2.0
        private const val TRUST_SECONDS = 8.0
        private const val MIN_GAIN_DB = -15.0
        private const val MAX_GAIN_DB = NORMALIZATION_MAX_BOOST_DB
        private const val MAX_GAIN_RISE_DB_PER_HOP = 0.04
        private const val MAX_GAIN_FALL_DB_PER_HOP = 0.2
        private const val MIN_TARGET_LUFS = -40f
        private const val MAX_TARGET_LUFS = 0f
        private const val SHELF_FREQUENCY_HZ = 1681.974863
        private const val SHELF_GAIN_DB = 3.9998
        private const val SHELF_Q = 0.7072
        private const val HIGHPASS_FREQUENCY_HZ = 38.9851
        private const val HIGHPASS_Q = 0.50013

        private fun highShelfCoefficients(
            sampleRate: Int,
            f0: Double,
            gainDb: Double,
            q: Double,
        ): BiquadCoefficients {
            val a = 10.0.pow(gainDb / 40.0)
            val w0 = 2.0 * PI * f0 / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val twoSqrtAAlpha = 2.0 * sqrt(a) * alpha
            val b0 = a * ((a + 1.0) + (a - 1.0) * cosW0 + twoSqrtAAlpha)
            val b1 = -2.0 * a * ((a - 1.0) + (a + 1.0) * cosW0)
            val b2 = a * ((a + 1.0) + (a - 1.0) * cosW0 - twoSqrtAAlpha)
            val a0 = (a + 1.0) - (a - 1.0) * cosW0 + twoSqrtAAlpha
            val a1 = 2.0 * ((a - 1.0) - (a + 1.0) * cosW0)
            val a2 = (a + 1.0) - (a - 1.0) * cosW0 - twoSqrtAAlpha
            return BiquadCoefficients(
                b0 = (b0 / a0).toFloat(),
                b1 = (b1 / a0).toFloat(),
                b2 = (b2 / a0).toFloat(),
                a1 = (a1 / a0).toFloat(),
                a2 = (a2 / a0).toFloat(),
            )
        }

        private fun highpassCoefficients(
            sampleRate: Int,
            f0: Double,
            q: Double,
        ): BiquadCoefficients {
            val w0 = 2.0 * PI * f0 / sampleRate
            val cosW0 = cos(w0)
            val alpha = sin(w0) / (2.0 * q)
            val b0 = (1.0 + cosW0) / 2.0
            val b1 = -(1.0 + cosW0)
            val b2 = (1.0 + cosW0) / 2.0
            val a0 = 1.0 + alpha
            val a1 = -2.0 * cosW0
            val a2 = 1.0 - alpha
            return BiquadCoefficients(
                b0 = (b0 / a0).toFloat(),
                b1 = (b1 / a0).toFloat(),
                b2 = (b2 / a0).toFloat(),
                a1 = (a1 / a0).toFloat(),
                a2 = (a2 / a0).toFloat(),
            )
        }
    }
}
