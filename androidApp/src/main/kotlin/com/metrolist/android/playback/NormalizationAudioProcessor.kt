package com.metrolist.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.metrolist.shared.playback.LiveLoudnessNormalizer
import com.metrolist.shared.playback.LookaheadLimiter
import com.metrolist.shared.youtube.playback.PlaybackResource
import java.nio.ByteBuffer
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
internal class NormalizationAudioProcessor(
    /** Known gain for the resource, or null to fall back to live loudness estimation. */
    private val gain: (PlaybackResource?) -> Float?,
    private val liveTargetLufs: () -> Float,
    private val onMeasuredLoudness: ((PlaybackResource?, Double) -> Unit)? = null,
    /** Notified when the PCM stream switches to a different resource, so output attenuation can follow it. */
    private val onStreamResourceChanged: ((PlaybackResource?) -> Unit)? = null,
) : BaseAudioProcessor() {
    @Volatile
    var resource: PlaybackResource? = null
        @Synchronized set(value) {
            if (field === value) return
            field = value
            refreshGain()
        }

    /** The resource whose PCM is currently being shaped; stream metadata wins once the sink flushes it. */
    val effectiveResource: PlaybackResource?
        get() = streamResource ?: resource

    @Volatile
    var normalizationGain: Float = 1f
        private set

    @Volatile
    private var streamResource: PlaybackResource? = null
    private var lastNotifiedStreamResource: PlaybackResource? = null
    private var hasNotifiedStreamResource = false

    @Volatile private var knownGain: Float? = null

    @Volatile private var streamGainKnown: Float? = 1f
    private var lastEstimatorResource: PlaybackResource? = null

    // Live fallback for streams without loudness metadata. Accessed on the audio thread only.
    private var estimator: LiveLoudnessNormalizer? = null
    private var estimatorRate = 0
    private var estimatorChannels = 0
    private var pendingSampleRate = 0
    private var pendingChannelCount = 0
    private var prevLiveGain = 1f
    private var framesSinceReport = 0L
    private var provisionalReported = false
    private var scratch = ShortArray(0)
    private var limiter: LookaheadLimiter? = null
    private var limiterRate = 0
    private var limiterChannels = 0
    private var floatScratch = FloatArray(0)

    private var pendingInput = AudioProcessor.EMPTY_BUFFER
    private var pendingOutput = AudioProcessor.EMPTY_BUFFER
    private val passthrough = PassthroughView()

    @Synchronized
    fun refreshGain() {
        val known = gain(resource)
        knownGain = known
        // A null streamResource means no flush metadata yet; the app resource is the stream in that case.
        val effective = if (streamResource == null || streamResource === resource) resource else streamResource
        streamGainKnown = if (effective === resource) known else gain(effective)
        if (effective !== lastEstimatorResource) resetEstimatorState(effective)
        normalizationGain = known ?: liveGain()
        notifyStreamResource(effective)
    }

    private fun liveGain(): Float = estimator?.gain ?: 1f

    private fun resetEstimatorState(target: PlaybackResource? = streamResource ?: resource) {
        estimator?.reset()
        prevLiveGain = 1f
        framesSinceReport = 0L
        provisionalReported = false
        lastEstimatorResource = target
        normalizationGain = knownGain ?: 1f
    }

    private fun notifyStreamResource(resource: PlaybackResource?) {
        if (hasNotifiedStreamResource && lastNotifiedStreamResource === resource) return
        hasNotifiedStreamResource = true
        lastNotifiedStreamResource = resource
        val callback = onStreamResourceChanged ?: return
        runCatching { callback(resource) }
    }

    @Synchronized
    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        installPendingEstimator()
        limiter?.reset()
        // The next item's PCM can reach the sink before the playlist transition reaches the app.
        val nextStreamResource = streamMetadata.playbackResource()
        if (streamResource !== nextStreamResource) {
            streamResource = nextStreamResource
            resetEstimatorState()
            refreshGain()
        }
    }

    @Synchronized
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // Bypass non-PCM16 output instead of failing sink configuration.
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            pendingSampleRate = 0
            pendingChannelCount = 0
            return AudioProcessor.AudioFormat.NOT_SET
        }
        pendingSampleRate = inputAudioFormat.sampleRate
        pendingChannelCount = inputAudioFormat.channelCount
        return inputAudioFormat
    }

    private fun installPendingEstimator() {
        val sampleRate = pendingSampleRate
        val channelCount = pendingChannelCount
        pendingSampleRate = 0
        pendingChannelCount = 0
        if (sampleRate <= 0 || channelCount <= 0) return
        if (estimator == null || estimatorRate != sampleRate || estimatorChannels != channelCount) {
            estimatorRate = sampleRate
            estimatorChannels = channelCount
            estimator = LiveLoudnessNormalizer(sampleRate, channelCount, liveTargetLufs())
            resetEstimatorState()
        }
        if (limiter == null || limiterRate != sampleRate || limiterChannels != channelCount) {
            limiterRate = sampleRate
            limiterChannels = channelCount
            limiter = LookaheadLimiter(sampleRate = sampleRate, channelCount = channelCount)
        }
    }

    var applyAtSplice = false

    val spliceGain get() = if (applyAtSplice) streamGainKnown ?: 1f else 1f

    fun normalizeMix(pcm: ByteBuffer) {
        val gain = spliceGain
        if (gain == 1f) return
        val start = pcm.position()
        val sampleCount = pcm.remaining() / 2
        if (sampleCount <= 0) return
        ensureFloatScratch(sampleCount)
        for (index in 0 until sampleCount) {
            floatScratch[index] = pcm.getShort(start + index * 2) / PCM16_SCALE * gain
        }
        limiter?.processPcmFloat(floatScratch, sampleCount)
        for (index in 0 until sampleCount) {
            pcm.putShort(start + index * 2, toPcm16(floatScratch[index]))
        }
    }

    private fun ensureFloatScratch(sampleCount: Int) {
        if (floatScratch.size < sampleCount) floatScratch = FloatArray(sampleCount)
    }

    private fun toPcm16(sample: Float): Short =
        (sample * PCM16_SCALE)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()

    private fun writePcm16(
        output: ByteBuffer,
        sampleCount: Int,
    ) {
        for (index in 0 until sampleCount) {
            output.putShort(toPcm16(floatScratch[index]))
        }
    }

    @Synchronized
    override fun queueInput(inputBuffer: ByteBuffer) {
        if (pendingOutput.hasRemaining()) return
        if (pendingInput !== AudioProcessor.EMPTY_BUFFER) {
            pendingInput.position(pendingInput.limit())
            pendingInput = AudioProcessor.EMPTY_BUFFER
            pendingOutput = AudioProcessor.EMPTY_BUFFER
        }
        // An empty replaceOutputBuffer() can return the shared EMPTY_BUFFER that is also our input.
        if (!inputBuffer.hasRemaining()) return
        // In a mix the splice already rescaled the mixed PCM and the buffer is mix-domain, so it
        // must neither be normalized again nor measured as a single resource.
        val gain = if (applyAtSplice) 1f else streamGainKnown
        if (gain == null) {
            queueLive(inputBuffer)
            return
        }
        if (gain == 1f) {
            pendingInput = inputBuffer
            pendingOutput = passthrough.of(inputBuffer)
            return
        }
        val start = inputBuffer.position()
        val sampleCount = inputBuffer.remaining() / 2
        if (sampleCount <= 0) {
            pendingInput = inputBuffer
            pendingOutput = passthrough.of(inputBuffer)
            return
        }
        ensureFloatScratch(sampleCount)
        for (index in 0 until sampleCount) {
            floatScratch[index] = inputBuffer.getShort(start + index * 2) / PCM16_SCALE * gain
        }
        inputBuffer.position(start + sampleCount * 2)
        limiter?.processPcmFloat(floatScratch, sampleCount)
        val output = replaceOutputBuffer(sampleCount * 2)
        writePcm16(output, sampleCount)
        output.flip()
    }

    private fun queueLive(inputBuffer: ByteBuffer) {
        val estimator = estimator
        if (estimator == null) {
            pendingInput = inputBuffer
            pendingOutput = passthrough.of(inputBuffer)
            return
        }
        val start = inputBuffer.position()
        val sampleCount = inputBuffer.remaining() / 2
        if (scratch.size < sampleCount) scratch = ShortArray(sampleCount)
        for (index in 0 until sampleCount) {
            scratch[index] = inputBuffer.getShort(start + index * 2)
        }
        inputBuffer.position(inputBuffer.limit())
        estimator.targetLufs = liveTargetLufs()
        estimator.processPcm16(scratch, sampleCount)
        val from = prevLiveGain
        val to = estimator.gain
        ensureFloatScratch(sampleCount)
        for (index in 0 until sampleCount) {
            val progress = if (sampleCount <= 1) 1f else index.toFloat() / (sampleCount - 1)
            val gain = from + (to - from) * progress
            floatScratch[index] = scratch[index] / PCM16_SCALE * gain
        }
        limiter?.processPcmFloat(floatScratch, sampleCount)
        val output = replaceOutputBuffer(sampleCount * 2)
        writePcm16(output, sampleCount)
        output.flip()
        prevLiveGain = to
        normalizationGain = to
        framesSinceReport += sampleCount / estimatorChannels.coerceAtLeast(1)
        val integrated = estimator.integratedLoudnessLufs
        val measuredResource = streamResource ?: resource
        if (!provisionalReported && integrated != null &&
            estimator.gatedSeconds >= REPORT_PROVISIONAL_GATED_SECONDS
        ) {
            provisionalReported = true
            runCatching { onMeasuredLoudness?.invoke(measuredResource, integrated) }
        }
        if (estimator.gatedSeconds >= REPORT_MIN_GATED_SECONDS && integrated != null &&
            framesSinceReport >= REPORT_INTERVAL_SECONDS * estimatorRate
        ) {
            framesSinceReport = 0L
            runCatching { onMeasuredLoudness?.invoke(measuredResource, integrated) }
        }
    }

    override fun getOutput(): ByteBuffer {
        if (pendingInput !== AudioProcessor.EMPTY_BUFFER) {
            super.getOutput()
            return pendingOutput
        }
        return super.getOutput()
    }

    override fun isEnded(): Boolean = super.isEnded() && !pendingOutput.hasRemaining()

    override fun onQueueEndOfStream() {
        if (!pendingOutput.hasRemaining() && pendingInput !== AudioProcessor.EMPTY_BUFFER) {
            pendingInput.position(pendingInput.limit())
            pendingInput = AudioProcessor.EMPTY_BUFFER
            pendingOutput = AudioProcessor.EMPTY_BUFFER
        }
    }

    @Synchronized
    override fun onReset() {
        applyAtSplice = false
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        passthrough.reset()
        estimator = null
        estimatorRate = 0
        estimatorChannels = 0
        limiter = null
        limiterRate = 0
        limiterChannels = 0
        floatScratch = FloatArray(0)
        pendingSampleRate = 0
        pendingChannelCount = 0
        resetEstimatorState()
    }

    private companion object {
        // Provisional report saves a measurement for tracks that end before the full threshold.
        // Keep in sync with the shared loudness report thresholds once they are centralized.
        const val REPORT_PROVISIONAL_GATED_SECONDS = 8.0
        const val REPORT_MIN_GATED_SECONDS = 20.0
        const val REPORT_INTERVAL_SECONDS = 15L
        const val PCM16_SCALE = 32768f
    }
}

/** The resource of the item whose PCM this stream carries. */
@OptIn(UnstableApi::class)
internal fun AudioProcessor.StreamMetadata.playbackResource(): PlaybackResource? {
    val uid = periodUid?.takeUnless { timeline.isEmpty } ?: return null
    val windowIndex = timeline.getPeriodByUid(uid, Timeline.Period()).windowIndex
    return timeline
        .getWindow(windowIndex, Timeline.Window())
        .mediaItem.localConfiguration
        ?.tag as? PlaybackResource
}
