package com.metrolist.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.metrolist.shared.playback.LiveLoudnessNormalizer
import com.metrolist.shared.playback.normalizationBoostPcm16
import com.metrolist.shared.youtube.playback.PlaybackResource
import java.nio.ByteBuffer

@OptIn(UnstableApi::class)
internal class NormalizationAudioProcessor(
    /** Known gain for the resource, or null to fall back to live loudness estimation. */
    private val gain: (PlaybackResource?) -> Float?,
    private val liveTargetLufs: () -> Float,
    private val onMeasuredLoudness: ((PlaybackResource?, Double) -> Unit)? = null,
) : BaseAudioProcessor() {
    var resource: PlaybackResource? = null
        @Synchronized set(value) {
            if (field === value) return
            field = value
            refreshGain()
        }

    @Volatile
    var normalizationGain: Float = 1f
        private set

    private var streamResource: PlaybackResource? = null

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
    private var scratch = ShortArray(0)

    private var pendingInput = AudioProcessor.EMPTY_BUFFER
    private var pendingOutput = AudioProcessor.EMPTY_BUFFER
    private val passthrough = PassthroughView()

    @Synchronized
    fun refreshGain() {
        val known = gain(resource)
        knownGain = known
        streamGainKnown = if (streamResource == null || streamResource === resource) known else gain(streamResource)
        val target = streamResource ?: resource
        if (target !== lastEstimatorResource) resetEstimatorState(target)
        normalizationGain = known ?: liveGain()
    }

    private fun liveGain(): Float = estimator?.gain ?: 1f

    private fun resetEstimatorState(target: PlaybackResource? = streamResource ?: resource) {
        estimator?.reset()
        prevLiveGain = 1f
        framesSinceReport = 0L
        lastEstimatorResource = target
        normalizationGain = knownGain ?: 1f
    }

    @Synchronized
    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        installPendingEstimator()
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
    }

    var applyAtSplice = false

    val spliceGain get() = if (applyAtSplice) streamGainKnown ?: 1f else 1f

    fun normalizeMix(pcm: ByteBuffer) {
        val gain = spliceGain
        if (gain == 1f) return
        for (offset in pcm.position() until pcm.limit() step 2) {
            pcm.putShort(offset, normalize(pcm.getShort(offset), gain))
        }
    }

    private fun normalize(
        sample: Short,
        gain: Float,
    ) = if (gain < 1f) (sample * gain).toInt().toShort() else normalizationBoostPcm16(sample, gain)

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
        val output = replaceOutputBuffer(inputBuffer.remaining())
        while (inputBuffer.hasRemaining()) {
            output.putShort(normalize(inputBuffer.short, gain))
        }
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
        val output = replaceOutputBuffer(sampleCount * 2)
        for (index in 0 until sampleCount) {
            val progress = if (sampleCount <= 1) 1f else index.toFloat() / (sampleCount - 1)
            output.putShort(normalize(scratch[index], from + (to - from) * progress))
        }
        output.flip()
        prevLiveGain = to
        normalizationGain = to
        framesSinceReport += sampleCount / estimatorChannels.coerceAtLeast(1)
        val integrated = estimator.integratedLoudnessLufs
        if (estimator.gatedSeconds >= REPORT_MIN_GATED_SECONDS && integrated != null &&
            framesSinceReport >= REPORT_INTERVAL_SECONDS * estimatorRate
        ) {
            framesSinceReport = 0L
            runCatching { onMeasuredLoudness?.invoke(streamResource ?: resource, integrated) }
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
        pendingSampleRate = 0
        pendingChannelCount = 0
        resetEstimatorState()
    }

    private companion object {
        const val REPORT_MIN_GATED_SECONDS = 20.0
        const val REPORT_INTERVAL_SECONDS = 15L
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
