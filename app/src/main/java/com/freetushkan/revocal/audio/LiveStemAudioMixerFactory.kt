package com.freetushkan.revocal.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.AudioMixer
import androidx.media3.transformer.DefaultAudioMixer
import java.nio.ByteBuffer

/**
 * Mutable gains shared by the UI and the composition's playback-thread audio mixer.
 * Volatile values let the mixer pick up slider changes without touching the mixer from the UI thread.
 */
@UnstableApi
internal class LiveStemGainState(
    musicGain: Float,
    vocalsGain: Float,
) {
    @Volatile
    private var currentMusicGain = musicGain.coerceIn(0f, 1f)

    @Volatile
    private var currentVocalsGain = vocalsGain.coerceIn(0f, 1f)

    val music: Float
        get() = currentMusicGain

    val vocals: Float
        get() = currentVocalsGain

    fun setVolumes(music: Float, vocals: Float) {
        currentMusicGain = music.coerceIn(0f, 1f)
        currentVocalsGain = vocals.coerceIn(0f, 1f)
    }
}

/**
 * Uses Media3's source-volume control rather than an upstream audio processor.
 * This applies gain as PCM enters the shared mixer, avoiding an extra decoder-side processing queue.
 */
@UnstableApi
internal class LiveStemAudioMixerFactory(
    private val gains: LiveStemGainState,
    private val bufferSizeMs: Int,
) : AudioMixer.Factory {
    init {
        require(bufferSizeMs > 0)
    }

    override fun create(): AudioMixer = LiveStemAudioMixer(
        delegate = DefaultAudioMixer.Factory().create(),
        gains = gains,
        bufferSizeMs = bufferSizeMs,
    )
}

@UnstableApi
private class LiveStemAudioMixer(
    private val delegate: AudioMixer,
    private val gains: LiveStemGainState,
    private val bufferSizeMs: Int,
) : AudioMixer {
    private enum class Stem {
        MUSIC,
        VOCALS,
    }

    private val sourceStems = mutableMapOf<Int, Stem>()
    private val appliedVolumes = mutableMapOf<Int, Float>()
    private var nextSourceIndex = 0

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

    override fun addSource(sourceFormat: AudioFormat, startTimeUs: Long): Int {
        val sourceId = delegate.addSource(sourceFormat, startTimeUs)
        val stem = when (nextSourceIndex++) {
            0 -> Stem.MUSIC
            1 -> Stem.VOCALS
            else -> null
        }
        if (stem != null) {
            sourceStems[sourceId] = stem
            applyLatestVolume(sourceId)
        }
        return sourceId
    }

    override fun hasSource(sourceId: Int): Boolean = delegate.hasSource(sourceId)

    override fun setSourceVolume(sourceId: Int, volume: Float) {
        delegate.setSourceVolume(sourceId, volume)
        appliedVolumes[sourceId] = volume
    }

    override fun removeSource(sourceId: Int) {
        delegate.removeSource(sourceId)
        sourceStems.remove(sourceId)
        appliedVolumes.remove(sourceId)
    }

    override fun queueInput(sourceId: Int, sourceBuffer: ByteBuffer) {
        applyLatestVolume(sourceId)
        delegate.queueInput(sourceId, sourceBuffer)
    }

    private fun applyLatestVolume(sourceId: Int) {
        val targetVolume = when (sourceStems[sourceId]) {
            Stem.MUSIC -> gains.music
            Stem.VOCALS -> gains.vocals
            null -> return
        }
        if (appliedVolumes[sourceId] != targetVolume) {
            delegate.setSourceVolume(sourceId, targetVolume)
            appliedVolumes[sourceId] = targetVolume
        }
    }

    override fun getOutput(): ByteBuffer = delegate.getOutput()

    override fun isEnded(): Boolean = delegate.isEnded()

    override fun reset() {
        delegate.reset()
        sourceStems.clear()
        appliedVolumes.clear()
        nextSourceIndex = 0
    }
}
