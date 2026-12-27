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
    // CompositionPlayer does not forward its playback speed to the final AudioSink.
    // Keep the speed selected by PlayerController instead of accepting the sink's
    // initial PlaybackParameters.DEFAULT (1x) and silently replacing it.
    private val compositionSpeed = speed.coerceAtLeast(MIN_PLAYBACK_SPEED)

    private val sonicProcessor = SonicAudioProcessor().apply {
        setSpeed(compositionSpeed)
        setPitch(1f)
    }

    override fun getAudioProcessors(): Array<AudioProcessor> =
        arrayOf(sonicProcessor)

    override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters {
        // DefaultAudioSink calls this with 1x during initialisation. Report the fixed
        // composition speed back so its media-position checkpoints and Sonic stay aligned.
        sonicProcessor.setSpeed(compositionSpeed)
        sonicProcessor.setPitch(1f)
        return PlaybackParameters(compositionSpeed, 1f)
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
