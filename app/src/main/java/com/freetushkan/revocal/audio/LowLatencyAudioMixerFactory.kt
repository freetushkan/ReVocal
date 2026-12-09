package com.freetushkan.revocal.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.AudioMixer
import androidx.media3.transformer.DefaultAudioMixer
import java.nio.ByteBuffer

/**
 * Keeps Media3's shared composition mixer on a short buffer without intercepting
 * source IDs. Per-stem processing is attached to each EditedMediaItem instead.
 */
@UnstableApi
internal class LowLatencyAudioMixerFactory(
    private val bufferSizeMs: Int,
) : AudioMixer.Factory {
    init {
        require(bufferSizeMs > 0)
    }

    override fun create(): AudioMixer = LowLatencyAudioMixer(
        delegate = DefaultAudioMixer.Factory().create(),
        bufferSizeMs = bufferSizeMs,
    )
}

@UnstableApi
private class LowLatencyAudioMixer(
    private val delegate: AudioMixer,
    private val bufferSizeMs: Int,
) : AudioMixer {
    override fun configure(outputAudioFormat: AudioFormat, bufferSizeMs: Int, startTimeUs: Long) {
        val effectiveBufferSizeMs = if (bufferSizeMs == C.LENGTH_UNSET) {
            this.bufferSizeMs
        } else {
            bufferSizeMs
        }
        delegate.configure(outputAudioFormat, effectiveBufferSizeMs, startTimeUs)
    }

    override fun setEndTimeUs(endTimeUs: Long) {
        delegate.setEndTimeUs(endTimeUs)
    }

    override fun supportsSourceAudioFormat(sourceFormat: AudioFormat): Boolean =
        delegate.supportsSourceAudioFormat(sourceFormat)

    override fun addSource(sourceFormat: AudioFormat, startTimeUs: Long): Int =
        delegate.addSource(sourceFormat, startTimeUs)

    override fun hasSource(sourceId: Int): Boolean = delegate.hasSource(sourceId)

    override fun setSourceVolume(sourceId: Int, volume: Float) {
        delegate.setSourceVolume(sourceId, volume)
    }

    override fun removeSource(sourceId: Int) {
        delegate.removeSource(sourceId)
    }

    override fun queueInput(sourceId: Int, sourceBuffer: ByteBuffer) {
        delegate.queueInput(sourceId, sourceBuffer)
    }

    override fun getOutput(): ByteBuffer = delegate.getOutput()

    override fun isEnded(): Boolean = delegate.isEnded()

    override fun reset() {
        delegate.reset()
    }
}
