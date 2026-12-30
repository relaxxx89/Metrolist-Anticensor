package com.metrolist.shared.playback

import com.metrolist.shared.settings.LoudnessLevel
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.youtube.playback.PlaybackResource
import com.russhwolf.settings.MapSettings
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val SAMPLE_RATE = 48000
private const val CHANNELS = 2

class LoudnessNormalizerTest {
    @Test
    fun normalizationGainCapsBoostAtSixDb() {
        val boosted =
            playbackNormalizationGain(
                loudnessDb = null,
                enabled = true,
                level = LoudnessLevel.BALANCED,
                perceptualLoudnessDb = -30.0,
            )
        assertEquals(10.0.pow(6.0 / 20.0).toFloat(), boosted, 0.01f)

        val attenuated =
            playbackNormalizationGain(
                loudnessDb = null,
                enabled = true,
                level = LoudnessLevel.BALANCED,
                perceptualLoudnessDb = -5.0,
            )
        assertEquals(10.0.pow(-9.0 / 20.0).toFloat(), attenuated, 0.005f)

        assertEquals(1f, playbackNormalizationGain(null, true, LoudnessLevel.BALANCED, null))
        assertEquals(1f, playbackNormalizationGain(null, false, LoudnessLevel.BALANCED, -30.0))

        assertEquals(-30.0, measuredLoudnessLufs(123.0, -30.0)!!, 1e-9)
        assertEquals(0.0, measuredLoudnessLufs(7.0, null)!!, 1e-9)
        assertNull(measuredLoudnessLufs(null, null))
        assertNull(measuredLoudnessLufs(Double.NaN, Double.POSITIVE_INFINITY))
    }

    @Test
    fun knownNormalizationGainReportsUnknownLoudnessAsNull() {
        val previous = Settings.sharedOverrideForTest()
        val settings = Settings(MapSettings())
        Settings.replaceSharedForTest(settings)
        try {
            assertTrue(settings.audioNormalization)
            val unknown = PlaybackResource(videoId = "v", url = "u", headers = emptyMap(), loudnessDb = null, expiresAt = null)
            assertNull(unknown.knownNormalizationGain())

            val measured = unknown.copy(perceptualLoudnessDb = -30.0)
            assertEquals(10.0.pow(6.0 / 20.0).toFloat(), measured.knownNormalizationGain()!!, 0.01f)

            settings.audioNormalization = false
            assertEquals(1f, unknown.knownNormalizationGain())
            assertEquals(1f, measured.knownNormalizationGain())

            settings.audioNormalization = true
            settings.loudnessLevel = LoudnessLevel.QUIET
            assertEquals(10.0.pow(6.0 / 20.0).toFloat(), measured.knownNormalizationGain()!!, 0.01f)
        } finally {
            Settings.replaceSharedForTest(previous)
        }
    }

    @Test
    fun audioNormalizationDefaultsToEnabled() {
        val backing = MapSettings()
        val settings = Settings(backing)
        assertTrue(settings.audioNormalization)
        settings.audioNormalization = false
        assertFalse(settings.audioNormalization)
        assertFalse(backing.getBoolean("audioNormalization", true))
    }

    @Test
    fun liveNormalizerMatchesBs1770Reference() {
        val sineNormalizer = LiveLoudnessNormalizer(SAMPLE_RATE, CHANNELS, -14f)
        processSine(sineNormalizer, seconds = 20.0, frequency = 1000.0, amplitude = (0.1 * sqrt(2.0)).toFloat())
        val sineIntegrated = sineNormalizer.integratedLoudnessLufs ?: error("sine loudness missing")
        // ffmpeg ebur128 reference: stereo identical 1 kHz sine, RMS -20 dBFS per channel -> -17.0 LUFS.
        assertEquals(-17.0, sineIntegrated, 1.0, "sine integrated loudness was $sineIntegrated")

        val noiseNormalizer = LiveLoudnessNormalizer(SAMPLE_RATE, CHANNELS, -14f)
        processWhiteNoise(noiseNormalizer, seconds = 20.0, rmsDb = -18.0, seed = 1234)
        val noiseIntegrated = noiseNormalizer.integratedLoudnessLufs ?: error("noise loudness missing")
        // ffmpeg ebur128 reference: stereo white noise, RMS -18 dBFS per channel -> -11.9 LUFS.
        assertEquals(-11.9, noiseIntegrated, 1.0, "noise integrated loudness was $noiseIntegrated")
    }

    @Test
    fun liveNormalizerGatesSilenceAndSmoothsGain() {
        val normalizer = LiveLoudnessNormalizer(SAMPLE_RATE, CHANNELS, -14f)
        processSilence(normalizer, 10.0)
        assertNull(normalizer.integratedLoudnessLufs)
        assertEquals(0.0, normalizer.gatedSeconds, 1e-9)
        assertEquals(1f, normalizer.gain)

        val loudAmplitude = (10.0.pow(-8.0 / 20.0) * sqrt(2.0)).toFloat()
        processSine(normalizer, seconds = 3.0, frequency = 1000.0, amplitude = loudAmplitude)
        val integratedAfterThreeSeconds = normalizer.integratedLoudnessLufs ?: error("loudness missing after loud signal")
        assertEquals(-5.0, integratedAfterThreeSeconds, 1.0, "stereo -8 dBFS sine should read near -5 LUFS")
        assertTrue(normalizer.gain > 0.7f, "gain fell too fast: ${normalizer.gain}")

        processSine(normalizer, seconds = 9.0, frequency = 1000.0, amplitude = loudAmplitude)
        assertTrue(normalizer.gain < 0.6f, "gain did not converge: ${normalizer.gain}")
        assertTrue(normalizer.gain > 0.2f, "gain overshot attenuation: ${normalizer.gain}")

        normalizer.reset()
        assertEquals(1f, normalizer.gain)
        assertNull(normalizer.integratedLoudnessLufs)

        val quietAmplitude = (10.0.pow(-35.0 / 20.0) * sqrt(2.0)).toFloat()
        processSine(normalizer, seconds = 8.0, frequency = 1000.0, amplitude = quietAmplitude)
        assertTrue(normalizer.gain > 1.05f, "boost did not start: ${normalizer.gain}")
        assertTrue(normalizer.gain < 1.5f, "boost ignored rate limit: ${normalizer.gain}")
    }

    @Test
    fun liveNormalizerRespectsBoostCap() {
        val normalizer = LiveLoudnessNormalizer(SAMPLE_RATE, CHANNELS, -14f)
        val quietAmplitude = (10.0.pow(-35.0 / 20.0) * sqrt(2.0)).toFloat()
        processSine(normalizer, seconds = 20.0, frequency = 1000.0, amplitude = quietAmplitude)
        val cap = 10.0.pow(NORMALIZATION_MAX_BOOST_DB / 20.0).toFloat()
        assertTrue(normalizer.gain > 1.9f, "boost did not approach cap: ${normalizer.gain}")
        assertTrue(normalizer.gain <= cap + 1e-4f, "boost exceeded cap: ${normalizer.gain} > $cap")
    }

    @Test
    fun evictionKeepsGatedSecondsConsistentWithRetainedBlocks() {
        // 8 kHz keeps 13 minutes of audio fast; the estimator's hops and blocks are time-based.
        val sampleRate = 8000
        val normalizer = LiveLoudnessNormalizer(sampleRate, CHANNELS, -14f)
        val oneSecond = sampleRate * CHANNELS
        val loudBuffer = FloatArray(oneSecond)
        val amplitude = (10.0.pow(-10.0 / 20.0) * sqrt(2.0)).toFloat()
        for (frame in 0 until sampleRate) {
            val value = (sin(2.0 * PI * 1000.0 * frame / sampleRate) * amplitude).toFloat()
            loudBuffer[frame * CHANNELS] = value
            loudBuffer[frame * CHANNELS + 1] = value
        }
        val silenceBuffer = FloatArray(oneSecond)

        repeat(20) { normalizer.processPcmFloat(loudBuffer) }
        assertTrue(normalizer.integratedLoudnessLufs != null, "loud lead-in should have enough gated audio")

        // 13 minutes of silence outlasts the 7200-block (12 minute) retention, evicting every loud block.
        repeat(780) { normalizer.processPcmFloat(silenceBuffer) }
        val tailSamples = (sampleRate * 0.3).toInt() * CHANNELS
        normalizer.processPcmFloat(loudBuffer, tailSamples)

        assertNull(normalizer.integratedLoudnessLufs)
        assertTrue(normalizer.gatedSeconds < 2.0, "gatedSeconds counted evicted blocks: ${normalizer.gatedSeconds}")
    }

    private fun processSine(
        normalizer: LiveLoudnessNormalizer,
        seconds: Double,
        frequency: Double,
        amplitude: Float,
    ) {
        val chunkFrames = 4096
        val buffer = FloatArray(chunkFrames * CHANNELS)
        val totalFrames = (seconds * SAMPLE_RATE).toInt()
        var frame = 0
        while (frame < totalFrames) {
            val framesThisChunk = minOf(chunkFrames, totalFrames - frame)
            for (offset in 0 until framesThisChunk) {
                val t = (frame + offset).toDouble() / SAMPLE_RATE
                val value = (sin(2.0 * PI * frequency * t) * amplitude).toFloat()
                buffer[offset * CHANNELS] = value
                buffer[offset * CHANNELS + 1] = value
            }
            normalizer.processPcmFloat(buffer, framesThisChunk * CHANNELS)
            frame += framesThisChunk
        }
    }

    private fun processWhiteNoise(
        normalizer: LiveLoudnessNormalizer,
        seconds: Double,
        rmsDb: Double,
        seed: Int,
    ) {
        val random = Random(seed)
        val amplitude = (sqrt(3.0) * 10.0.pow(rmsDb / 20.0)).toFloat()
        val chunkFrames = 4096
        val buffer = FloatArray(chunkFrames * CHANNELS)
        val totalFrames = (seconds * SAMPLE_RATE).toInt()
        var frame = 0
        while (frame < totalFrames) {
            val framesThisChunk = minOf(chunkFrames, totalFrames - frame)
            for (offset in 0 until framesThisChunk) {
                buffer[offset * CHANNELS] = (random.nextFloat() * 2f - 1f) * amplitude
                buffer[offset * CHANNELS + 1] = (random.nextFloat() * 2f - 1f) * amplitude
            }
            normalizer.processPcmFloat(buffer, framesThisChunk * CHANNELS)
            frame += framesThisChunk
        }
    }

    private fun processSilence(
        normalizer: LiveLoudnessNormalizer,
        seconds: Double,
    ) {
        val chunkFrames = 4096
        val buffer = FloatArray(chunkFrames * CHANNELS)
        var remainingFrames = (seconds * SAMPLE_RATE).toInt()
        while (remainingFrames > 0) {
            val framesThisChunk = minOf(chunkFrames, remainingFrames)
            normalizer.processPcmFloat(buffer, framesThisChunk * CHANNELS)
            remainingFrames -= framesThisChunk
        }
    }
}
