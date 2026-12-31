package com.metrolist.android.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.sharimue.SharimueConfig
import com.metrolist.shared.sharimue.SharimueProcessor
import java.nio.ByteBuffer

/** Bypasses non-16-bit PCM to avoid failing playback on unsupported formats. */
@OptIn(UnstableApi::class)
internal class SharimueAudioProcessor(
    val processor: SharimueProcessor = SharimueProcessor(),
    private val configuration: () -> SharimueConfig = { Settings.shared.sharimueConfig },
) : BaseAudioProcessor() {
    private var periodUid: Any? = null
    private var samples = ShortArray(0)
    private var pendingInput = AudioProcessor.EMPTY_BUFFER
    private var pendingOutput = AudioProcessor.EMPTY_BUFFER
    private val passthrough = PassthroughView()

    @Volatile private var configuredFormat = AudioProcessor.AudioFormat.NOT_SET

    @Volatile private var active = false

    fun diagnosticDetails(): Map<String, String> =
        mapOf(
            "sharimueSampleRate" to configuredFormat.sampleRate.toString(),
            "sharimueChannels" to configuredFormat.channelCount.toString(),
            "sharimueEncoding" to configuredFormat.encoding.toString(),
            "sharimueActive" to active.toString(),
        )

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            active = false
            return AudioProcessor.AudioFormat.NOT_SET
        }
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
        val current = configuration()
        processor.update(current)
        if (!current.enabled) {
            active = false
            pendingInput = inputBuffer
            pendingOutput = passthrough.of(inputBuffer)
            return
        }
        active = true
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
        // Media3 may configure the next format while still draining the previous track.
        configuredFormat = inputAudioFormat
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) {
            processor.configure(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
            val resource = streamMetadata.playbackResource()
            if (resource != null && periodUid != streamMetadata.periodUid) {
                // A preloaded player can already be audible before it is promoted on the main thread.
                periodUid = streamMetadata.periodUid
                processor.onTrackStarted(resource.videoId, playIntro = streamMetadata.positionOffsetUs <= 0L)
            } else {
                processor.resetForSeek()
            }
        }
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        active = false
    }

    override fun onReset() {
        pendingInput = AudioProcessor.EMPTY_BUFFER
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        passthrough.reset()
        periodUid = null
        configuredFormat = AudioProcessor.AudioFormat.NOT_SET
        active = false
    }
}
