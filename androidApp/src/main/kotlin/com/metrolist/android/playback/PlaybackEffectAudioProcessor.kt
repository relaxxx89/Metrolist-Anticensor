package com.metrolist.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.metrolist.shared.equalizer.PlaybackEffectConfig
import com.metrolist.shared.equalizer.PlaybackEffectProcessor
import com.metrolist.shared.settings.Settings
import java.nio.ByteBuffer

/** Bypasses non-16-bit PCM to avoid failing playback on unsupported formats. */
@OptIn(UnstableApi::class)
internal class PlaybackEffectAudioProcessor(
    private val configuration: () -> PlaybackEffectConfig = { Settings.shared.playbackEffectConfig },
) : BaseAudioProcessor() {
    private var effects: PlaybackEffectProcessor? = null
    private var pendingFormat: AudioProcessor.AudioFormat? = null
    private var samples = ShortArray(0)
    private var pendingInput = AudioProcessor.EMPTY_BUFFER
    private var pendingOutput = AudioProcessor.EMPTY_BUFFER
    private val passthrough = PassthroughView()

    @Volatile private var configuredFormat = AudioProcessor.AudioFormat.NOT_SET

    @Volatile private var effectsActive = false

    fun diagnosticDetails(): Map<String, String> =
        mapOf(
            "playbackEffectsSampleRate" to configuredFormat.sampleRate.toString(),
            "playbackEffectsChannels" to configuredFormat.channelCount.toString(),
            "playbackEffectsEncoding" to configuredFormat.encoding.toString(),
            "playbackEffectsActive" to effectsActive.toString(),
        )

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        configuredFormat = inputAudioFormat
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            pendingFormat = null
            return AudioProcessor.AudioFormat.NOT_SET
        }
        pendingFormat = inputAudioFormat
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (pendingOutput.hasRemaining()) return
        if (pendingInput !== AudioProcessor.EMPTY_BUFFER) {
            pendingInput.position(pendingInput.limit())
            pendingInput = AudioProcessor.EMPTY_BUFFER
            pendingOutput = AudioProcessor.EMPTY_BUFFER
        }
        val size = inputBuffer.remaining()
        if (size == 0) return
        val processor = effects
        val current = configuration()
        processor?.update(current)
        if (processor == null || !current.isActive) {
            effectsActive = false
            pendingInput = inputBuffer
            pendingOutput = passthrough.of(inputBuffer)
            return
        }
        effectsActive = true
        val output = replaceOutputBuffer(size)
        val count = size / 2
        if (samples.size < count) samples = ShortArray(count)
        // Media3 PCM buffers use native byte order, which the short views inherit.
        inputBuffer.asShortBuffer().get(samples, 0, count)
        inputBuffer.position(inputBuffer.limit())
        processor.processPcm16(samples, count)
        output.asShortBuffer().put(samples, 0, count)
        output.position(count * 2)
        output.flip()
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

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        val pending = pendingFormat
        pendingFormat = null
        if (pending != null) {
            effects = PlaybackEffectProcessor(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        } else {
            effects?.reset()
        }
    }

    override fun onReset() {
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        passthrough.reset()
        pendingFormat = null
        effects = null
        configuredFormat = AudioProcessor.AudioFormat.NOT_SET
        effectsActive = false
    }
}
