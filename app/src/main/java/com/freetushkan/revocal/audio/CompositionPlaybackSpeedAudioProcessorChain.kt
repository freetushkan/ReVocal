package com.freetushkan.revocal.audio

import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi

/**
 * Applies time-stretch after the AI stems have been mixed, while keeping
 * DefaultAudioSink's playout-to-media position mapping in sync with Sonic.
 */
@UnstableApi
internal class CompositionPlaybackSpeedAudioProcessorChain(
    speed: Float,
) : AudioProcessorChain {
    private val sonicProcessor = SonicAudioProcessor().apply {
        setSpeed(speed.coerceAtLeast(MIN_PLAYBACK_SPEED))
        setPitch(1f)
    }

    override fun getAudioProcessors(): Array<AudioProcessor> =
        arrayOf(sonicProcessor)

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        sonicProcessor.setSpeed(playbackParameters.speed)
        sonicProcessor.setPitch(playbackParameters.pitch)
        return playbackParameters
    }

    override fun applySkipSilenceEnabled(skipSilenceEnabled: Boolean): Boolean = false

    override fun getMediaDuration(playoutDuration: Long): Long =
        if (sonicProcessor.isActive) {
            sonicProcessor.getMediaDuration(playoutDuration)
        } else {
            playoutDuration
        }

    override fun getSkippedOutputFrameCount(): Long = 0L

    private companion object {
        const val MIN_PLAYBACK_SPEED = 0.1f
    }
}
