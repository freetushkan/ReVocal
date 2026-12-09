package com.freetushkan.revocal.audio

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.CompositionPlayer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import com.freetushkan.revocal.util.AppLogger
import kotlin.math.pow

/**
 * Media3 controller with one source-timeline clock for every mode.
 *
 * In AI mode a monotonic system clock drives the source timeline, while only
 * the two separated stems create audio output. Outside the available profile
 * range both stems are paused, so missing audio remains silence without any
 * original-source fallback.
 */
@androidx.annotation.OptIn(markerClass = [ExperimentalApi::class])
@UnstableApi
class PlayerController(context: Context) {
    private val appContext = context.applicationContext
    private val centerProcessor = CenterChannelAudioProcessor()

    /** Source timeline / audible source player in Original and Fast modes. */
    private var player: ExoPlayer? = null
    private var compositionPlayer: CompositionPlayer? = null
    private var musicGainProcessor: StemGainAudioProcessor? = null
    private var vocalsGainProcessor: StemGainAudioProcessor? = null

    private var currentUri: String? = null
    private var currentMusicUri: String? = null
    private var currentVocalsUri: String? = null
    private var stemTimelineEnabled = false
    private var stemRangeStartMs = 0L
    private var stemRangeEndMs = Long.MAX_VALUE

    private var onPreparedCallback: (() -> Unit)? = null
    private var onPlaybackErrorCallback: ((androidx.media3.common.PlaybackException) -> Unit)? = null
    private var currentDurationMs = 0
    private var playbackRequested = false
    private var playerGeneration = 0L
    private var currentPitchHalves = 0
    private var currentVocalReduction = DEFAULT_VOCAL_REDUCTION
    private var musicVolume = 1f
    private var vocalsVolume = 1f
    private var playbackLoopStartMs = 0
    private var playbackLoopEndMs = Int.MAX_VALUE
    private var stemClockPositionMs = 0L
    private var stemClockStartedAtMs = 0L
    private var stemLoadedEndMs = 0L
    private var stemsInsideAvailableRange = false

    val isPlaying: Boolean
        get() = if (stemTimelineEnabled) playbackRequested else player?.isPlaying == true

    val playWhenReady: Boolean
        get() = playbackRequested

    val positionMs: Int
        get() {
            if (stemTimelineEnabled) {
                return currentStemTimelinePosition()
                    .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
            }
            val main = player ?: return 0
            return runCatching {
                val position = main.currentPosition.coerceIn(0L, Int.MAX_VALUE.toLong())
                position.toInt()
            }.getOrDefault(0)
        }

    val durationMs: Int
        get() = currentDurationMs

    fun open(
        uri: String,
        startPositionMs: Int = 0,
        playWhenReady: Boolean = false,
        onError: ((androidx.media3.common.PlaybackException) -> Unit)? = null,
        onPrepared: () -> Unit,
    ) {
        playbackRequested = playWhenReady
        currentUri = uri
        currentMusicUri = null
        currentVocalsUri = null
        stemTimelineEnabled = false
        stemRangeStartMs = 0L
        stemRangeEndMs = Long.MAX_VALUE
        onPreparedCallback = onPrepared
        onPlaybackErrorCallback = onError
        createPlayer(uri, startPositionMs)
    }

    fun openStems(
        timelineUri: String,
        musicUri: String,
        vocalsUri: String,
        segmentStartMs: Int,
        segmentEndMs: Int,
        startPositionMs: Int = 0,
        playWhenReady: Boolean = false,
        onError: ((androidx.media3.common.PlaybackException) -> Unit)? = null,
        onPrepared: () -> Unit,
    ) {
        playbackRequested = playWhenReady
        currentUri = timelineUri
        currentMusicUri = musicUri
        currentVocalsUri = vocalsUri
        stemTimelineEnabled = true
        stemRangeStartMs = segmentStartMs.coerceAtLeast(0).toLong()
        stemRangeEndMs = segmentEndMs.coerceAtLeast(segmentStartMs + 1).toLong()
        onPreparedCallback = onPrepared
        onPlaybackErrorCallback = onError
        AppLogger.i(
            "Audio",
            "AI stems open: rangeMs=$stemRangeStartMs..$stemRangeEndMs startMs=$startPositionMs " +
                "musicVolume=$musicVolume vocalsVolume=$vocalsVolume pitchHalves=$currentPitchHalves",
        )
        createCompositionPlayer(musicUri, vocalsUri, startPositionMs)
    }

    private fun createPlayer(uri: String, startPositionMs: Int) {
        val generation = ++playerGeneration
        releasePlayers()
        currentDurationMs = 0
        centerProcessor.setIntensity(currentVocalReduction)

        player = buildPlayer(
            uri = uri,
            startPositionMs = clampPlaybackPosition(startPositionMs.toLong()).toInt(),
            generation = generation,
            applyCenterProcessor = true,
            role = "source",
        ) { exo ->
            if (generation == playerGeneration && exo === player) {
                currentDurationMs = readDuration(exo)
                exo.volume = 1f
                exo.playWhenReady = playbackRequested
                onPreparedCallback?.invoke()
            }
        }
    }

    /**
     * Play both AI stems through one CompositionPlayer. Its composition mixer aligns
     * the two decoded PCM streams on a shared timeline and writes one audio output.
     */
    private fun createCompositionPlayer(
        musicUri: String,
        vocalsUri: String,
        startPositionMs: Int,
    ) {
        val generation = ++playerGeneration
        releasePlayers()
        val start = clampPlaybackPosition(startPositionMs.toLong())
        val rangeDurationMs = (stemRangeEndMs - stemRangeStartMs).coerceAtLeast(1L)
        val durationUs = rangeDurationMs * 1_000L
        stemClockPositionMs = start
        stemClockStartedAtMs = if (playbackRequested) SystemClock.elapsedRealtime() else 0L
        stemLoadedEndMs = stemRangeEndMs
        stemsInsideAvailableRange = start >= stemRangeStartMs && start < stemRangeEndMs

        // Each stem owns its gain processor. Its target survives AudioGraph flushes,
        // source recreation and seeks, without relying on mixer source-add ordering.
        val musicGain = StemGainAudioProcessor(musicVolume)
        val vocalsGain = StemGainAudioProcessor(vocalsVolume)
        musicGainProcessor = musicGain
        vocalsGainProcessor = vocalsGain

        // CompositionPlayer 1.11.1 does not support PlaybackParameters. Apply the same
        // pitch-preserving time stretch to both inputs before they enter the shared mixer.
        val pitchRatio = playbackParameters().pitch
        fun editedStem(uri: String, gainProcessor: StemGainAudioProcessor): EditedMediaItem {
            val pitchProcessor = SonicAudioProcessor().apply {
                setSpeed(1f)
                setPitch(pitchRatio)
            }
            return EditedMediaItem.Builder(MediaItem.fromUri(uri))
                .setDurationUs(durationUs)
                .setEffects(Effects(listOf(pitchProcessor, gainProcessor), emptyList()))
                .build()
        }

        val composition = Composition.Builder(
            listOf(
                EditedMediaItemSequence.withAudioFrom(listOf(editedStem(musicUri, musicGain))),
                EditedMediaItemSequence.withAudioFrom(listOf(editedStem(vocalsUri, vocalsGain))),
            ),
        ).build()

        // Keep the mixer and output queues short so live stem-volume changes are audible promptly.
        val audioTrackBufferSizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
            .setTargetPcmBufferDurationUs(AUDIO_TRACK_BUFFER_DURATION_US)
            .build()
        val audioOutputProvider = AudioTrackAudioOutputProvider.Builder(appContext)
            .setAudioTrackBufferSizeProvider(audioTrackBufferSizeProvider)
            .build()
        val audioSink = DefaultAudioSink.Builder(appContext)
            .setAudioOutputProvider(audioOutputProvider)
            .build()
        val audioMixerFactory = LowLatencyAudioMixerFactory(
            bufferSizeMs = MIXER_BUFFER_DURATION_MS,
        )
        val compositionPlayerInstance = CompositionPlayer.Builder(appContext)
            .setAudioSink(audioSink)
            .setAudioMixerFactory(audioMixerFactory)
            .build()
        compositionPlayer = compositionPlayerInstance
        var prepared = false

        compositionPlayerInstance.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (generation != playerGeneration || compositionPlayerInstance !== compositionPlayer) return

                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> playbackState.toString()
                }
                AppLogger.d(
                    "Audio",
                    "composition state=$stateName positionMs=${compositionPlayerInstance.currentPosition} " +
                        "playWhenReady=${compositionPlayerInstance.playWhenReady} " +
                        "isPlaying=${compositionPlayerInstance.isPlaying} loading=${compositionPlayerInstance.isLoading}",
                )

                if (playbackState == Player.STATE_READY && !prepared) {
                    prepared = true
                    if (stemsInsideAvailableRange) {
                        stemClockPositionMs = stemRangeStartMs +
                            compositionPlayerInstance.currentPosition.coerceAtLeast(0L)
                    }
                    stemClockStartedAtMs = if (playbackRequested) SystemClock.elapsedRealtime() else 0L
                    onPreparedCallback?.invoke()
                }
                if (playbackState == Player.STATE_ENDED) {
                    stemClockPositionMs = stemRangeEndMs
                    stemClockStartedAtMs = if (playbackRequested) SystemClock.elapsedRealtime() else 0L
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (generation != playerGeneration || compositionPlayerInstance !== compositionPlayer) return
                Log.e(TAG, "Could not play AI audio composition.", error)
                AppLogger.e("Audio", "Composition player error", error)
                onPlaybackErrorCallback?.invoke(error)
            }
        })

        compositionPlayerInstance.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) {
                AppLogger.d(
                    "Audio",
                    "UNDERRUN role=composition positionMs=${eventTime.currentPlaybackPositionMs} " +
                        "bufferBytes=$bufferSize bufferMs=$bufferSizeMs idleMs=$elapsedSinceLastFeedMs",
                )
            }

            override fun onAudioSinkError(
                eventTime: AnalyticsListener.EventTime,
                audioSinkError: Exception,
            ) {
                AppLogger.e("Audio", "Composition audio sink error", audioSinkError)
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                AppLogger.d(
                    "Audio",
                    "composition decoder name=$decoderName initMs=$initializationDurationMs",
                )
            }
        })

        val compositionStartMs = (start - stemRangeStartMs)
            .coerceIn(0L, (rangeDurationMs - 1L).coerceAtLeast(0L))
        AppLogger.i(
            "Audio",
            "AI composition open: rangeMs=$stemRangeStartMs..$stemRangeEndMs " +
                "startMs=$start compositionPositionMs=$compositionStartMs " +
                "musicVolume=$musicVolume vocalsVolume=$vocalsVolume pitchHalves=$currentPitchHalves",
        )
        compositionPlayerInstance.repeatMode = Player.REPEAT_MODE_OFF
        compositionPlayerInstance.setComposition(composition, compositionStartMs)
        compositionPlayerInstance.playWhenReady = playbackRequested && stemsInsideAvailableRange
        compositionPlayerInstance.prepare()
    }

    /**
     * Align both stems to the source timeline. When the current position is outside
     * the stored profile/preview range, pause both stems and let the timeline clock run.
     */
    fun updateStemRange(segmentStartMs: Int, segmentEndMs: Int) {
        if (!stemTimelineEnabled) return
        stemRangeStartMs = segmentStartMs.coerceAtLeast(0).toLong()
        stemRangeEndMs = segmentEndMs.coerceAtLeast(segmentStartMs + 1).toLong()
        refreshStemPlayersAtAvailableBoundary()
    }

    /**
     * A growing preview WAV is opened as a finite snapshot. When its current
     * composition reaches the loaded boundary and more samples are available,
     * reopen the composition at the same source-timeline position.
     */
    private fun refreshStemPlayersAtAvailableBoundary() {
        if (!stemTimelineEnabled || stemRangeEndMs <= stemLoadedEndMs) return
        val position = currentStemTimelinePosition()
        val reachedEnd = position >= stemLoadedEndMs ||
            compositionPlayer?.playbackState == Player.STATE_ENDED
        if (!reachedEnd) return

        val musicUri = currentMusicUri ?: return
        val vocalsUri = currentVocalsUri ?: return
        createCompositionPlayer(
            musicUri,
            vocalsUri,
            position.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    private fun synchronizeStems(timelinePositionMs: Long, forceSeek: Boolean) {
        if (!stemTimelineEnabled) return
        val composition = compositionPlayer ?: return
        val available = stemRangeEndMs > stemRangeStartMs &&
            timelinePositionMs >= stemRangeStartMs &&
            timelinePositionMs < stemRangeEndMs

        if (!available) {
            stemsInsideAvailableRange = false
            composition.pause()
            if (timelinePositionMs < stemRangeStartMs && composition.currentPosition > 0L) {
                composition.seekTo(0L)
            }
            return
        }

        stemsInsideAvailableRange = true
        val targetPositionMs = (timelinePositionMs - stemRangeStartMs)
            .coerceIn(0L, (stemRangeEndMs - stemRangeStartMs - 1L).coerceAtLeast(0L))
        if (forceSeek) composition.seekTo(targetPositionMs)
        composition.playWhenReady = playbackRequested
    }

    private fun buildPlayer(
        uri: String,
        startPositionMs: Int,
        generation: Long,
        applyCenterProcessor: Boolean,
        role: String,
        onReady: (ExoPlayer) -> Unit,
    ): ExoPlayer {
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioOutputPlaybackParams: Boolean,
            ): AudioSink {
                val processors: Array<AudioProcessor> = if (applyCenterProcessor) {
                    arrayOf(centerProcessor)
                } else {
                    emptyArray()
                }
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioOutputPlaybackParameters(false)
                    .setAudioProcessors(processors)
                    .build()
            }
        }

        val exo = ExoPlayer.Builder(appContext, renderersFactory).build()
        var prepared = false
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (generation != playerGeneration || exo !== player) return
                val stateName = when (playbackState) {
                    Player.STATE_IDLE -> "IDLE"
                    Player.STATE_BUFFERING -> "BUFFERING"
                    Player.STATE_READY -> "READY"
                    Player.STATE_ENDED -> "ENDED"
                    else -> playbackState.toString()
                }
                AppLogger.d(
                    "Audio",
                    "player role=$role state=$stateName positionMs=${exo.currentPosition} " +
                        "playWhenReady=${exo.playWhenReady} isPlaying=${exo.isPlaying} loading=${exo.isLoading}",
                )
                if (playbackState == Player.STATE_READY && !prepared) {
                    prepared = true
                    onReady(exo)
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (generation != playerGeneration || exo !== player) return
                Log.e(TAG, "Could not play audio source.", error)
                AppLogger.e("Audio", "Player error role=$role", error)
                onPlaybackErrorCallback?.invoke(error)
            }
        })
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) {
                AppLogger.d(
                    "Audio",
                    "UNDERRUN role=$role positionMs=${eventTime.currentPlaybackPositionMs} " +
                        "bufferBytes=$bufferSize bufferMs=$bufferSizeMs idleMs=$elapsedSinceLastFeedMs",
                )
            }

            override fun onAudioSinkError(
                eventTime: AnalyticsListener.EventTime,
                audioSinkError: Exception,
            ) {
                AppLogger.e("Audio", "Audio sink error role=$role", audioSinkError)
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                AppLogger.d(
                    "Audio",
                    "decoder role=$role name=$decoderName initMs=$initializationDurationMs",
                )
            }
        })

        exo.repeatMode = Player.REPEAT_MODE_ONE
        exo.setMediaItem(
            MediaItem.fromUri(uri),
            startPositionMs.coerceAtLeast(0).toLong(),
        )
        exo.setPlaybackParameters(playbackParameters())
        exo.playWhenReady = false
        exo.prepare()
        return exo
    }

    fun togglePlayPause() {
        if (stemTimelineEnabled) {
            if (playbackRequested) {
                pause()
                return
            }
            val current = currentStemTimelinePosition()
            val end = playbackLoopEndMs.toLong().coerceAtMost(
                currentDurationMs.takeIf { it > 0 }?.toLong() ?: playbackLoopEndMs.toLong(),
            )
            val target = if (current < playbackLoopStartMs.toLong() || current >= end) {
                playbackLoopStartMs.toLong()
            } else current
            stemClockPositionMs = clampPlaybackPosition(target)
            playbackRequested = true
            synchronizeStems(stemClockPositionMs, forceSeek = true)
            stemClockStartedAtMs = SystemClock.elapsedRealtime()
            return
        }

        val master = player ?: return
        val shouldPlay = !playbackRequested
        playbackRequested = shouldPlay
        if (shouldPlay) {
            val current = master.currentPosition
            val end = playbackLoopEndMs.toLong().coerceAtMost(
                currentDurationMs.takeIf { it > 0 }?.toLong() ?: playbackLoopEndMs.toLong(),
            )
            if (master.playbackState == Player.STATE_ENDED ||
                current < playbackLoopStartMs.toLong() || current >= end
            ) {
                seekPlayersTo(playbackLoopStartMs.toLong())
            }
        }
        master.playWhenReady = shouldPlay
    }

    fun pause() {
        if (stemTimelineEnabled) {
            stemClockPositionMs = currentStemTimelinePosition()
            stemClockStartedAtMs = 0L
            playbackRequested = false
            compositionPlayer?.pause()
            return
        }
        playbackRequested = false
        player?.pause()
        compositionPlayer?.pause()
    }

    fun seekTo(ms: Int) {
        seekPlayersTo(clampPlaybackPosition(ms.toLong()))
    }

    fun skip(deltaMs: Int) {
        val current = if (stemTimelineEnabled) currentStemTimelinePosition() else {
            player?.currentPosition ?: return
        }
        seekPlayersTo(clampPlaybackPosition(current + deltaMs))
    }

    fun resetPlaybackLoopRange() {
        playbackLoopStartMs = 0
        playbackLoopEndMs = Int.MAX_VALUE
    }

    fun setPlaybackLoopRange(startMs: Int, endMs: Int) {
        val durationLimit = currentDurationMs.takeIf { it > 0 } ?: endMs.coerceAtLeast(1)
        val safeEnd = endMs.coerceIn(1, durationLimit)
        val safeStart = startMs.coerceIn(0, safeEnd - 1)
        playbackLoopStartMs = safeStart
        playbackLoopEndMs = safeEnd

        val current = if (stemTimelineEnabled) {
            currentStemTimelinePosition()
        } else {
            player?.currentPosition ?: return
        }
        val target = if (current < safeStart.toLong() || current >= safeEnd.toLong()) {
            safeStart.toLong()
        } else current
        if (current != target) seekPlayersTo(target)
    }

    fun enforcePlaybackLoop() {
        if (stemTimelineEnabled) {
            if (!playbackRequested) return
            refreshStemPlayersAtAvailableBoundary()
            val timelinePosition = currentStemTimelinePosition()
            val inAvailableRange = timelinePosition >= stemRangeStartMs &&
                timelinePosition < stemRangeEndMs
            if (inAvailableRange && !stemsInsideAvailableRange) {
                // One seek when the timeline actually enters an available AI range.
                // Never chase ExoPlayer.isPlaying during READY/buffering transitions.
                synchronizeStems(timelinePosition, forceSeek = true)
            } else if (!inAvailableRange && stemsInsideAvailableRange) {
                // Pause only on the actual exit from the generated range.
                synchronizeStems(timelinePosition, forceSeek = false)
            }
        } else {
            val activePlayer = player ?: return
            if (!activePlayer.isPlaying) return
        }

        val loopStart = playbackLoopStartMs.toLong()
        val durationLimit = currentDurationMs.takeIf { it > 0 }?.toLong()
            ?: playbackLoopEndMs.toLong()
        val loopEnd = playbackLoopEndMs.toLong().coerceAtMost(durationLimit)
        if (loopEnd <= loopStart) return

        val current = if (stemTimelineEnabled) {
            currentStemTimelinePosition()
        } else {
            player?.currentPosition ?: return
        }
        if (current < loopStart || current >= loopEnd - LOOP_TRIGGER_LEAD_MS) {
            seekPlayersTo(loopStart)
        }
    }

    fun setVocalReduction(intensity: Float) {
        currentVocalReduction = intensity.coerceIn(0f, 1f)
        centerProcessor.setIntensity(currentVocalReduction)
    }

    fun setStemVolumes(music: Float, vocals: Float) {
        musicVolume = music.coerceIn(0f, 1f)
        vocalsVolume = vocals.coerceIn(0f, 1f)
        musicGainProcessor?.setGain(musicVolume)
        vocalsGainProcessor?.setGain(vocalsVolume)
    }

    fun setPitchHalves(halves: Int) {
        val nextPitch = halves.coerceIn(-MAX_HALF_SEMITONES, MAX_HALF_SEMITONES)
        if (nextPitch == currentPitchHalves) return

        currentPitchHalves = nextPitch
        player?.setPlaybackParameters(playbackParameters())

        if (!stemTimelineEnabled) return
        val musicUri = currentMusicUri ?: return
        val vocalsUri = currentVocalsUri ?: return

        // Recreate both Sonic processors together at the current source position.
        // This drains/reinitializes their processing pipelines without splitting the
        // common composition timeline or allowing the stems to drift apart.
        val currentPosition = currentStemTimelinePosition()
            .coerceIn(0L, Int.MAX_VALUE.toLong())
            .toInt()
        createCompositionPlayer(musicUri, vocalsUri, currentPosition)
    }

    fun release() {
        playbackRequested = false
        playerGeneration++
        releasePlayers()
        currentUri = null
        currentMusicUri = null
        currentVocalsUri = null
        stemTimelineEnabled = false
        onPreparedCallback = null
        onPlaybackErrorCallback = null
        currentDurationMs = 0
        stemClockPositionMs = 0L
        stemClockStartedAtMs = 0L
        stemLoadedEndMs = 0L
        stemsInsideAvailableRange = false
        resetPlaybackLoopRange()
    }

    private fun releasePlayers() {
        player?.let { runCatching { it.release() } }
        compositionPlayer?.let { runCatching { it.release() } }
        player = null
        compositionPlayer = null
        musicGainProcessor = null
        vocalsGainProcessor = null
    }

    private fun clampPlaybackPosition(positionMs: Long): Long {
        val start = playbackLoopStartMs.toLong().coerceAtLeast(0L)
        val durationLimit = currentDurationMs.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE
        val end = playbackLoopEndMs.toLong().coerceAtLeast(start + 1L).coerceAtMost(durationLimit)
        return positionMs.coerceIn(start, (end - 1L).coerceAtLeast(start))
    }

    private fun seekPlayersTo(positionMs: Long) {
        if (stemTimelineEnabled) {
            stemClockPositionMs = clampPlaybackPosition(positionMs)
            stemClockStartedAtMs = if (playbackRequested) SystemClock.elapsedRealtime() else 0L
            synchronizeStems(stemClockPositionMs, forceSeek = true)
        } else {
            player?.seekTo(positionMs)
        }
    }

    private fun currentStemTimelinePosition(): Long {
        if (!playbackRequested) return stemClockPositionMs

        // The composition position is already a shared clock for both stems.
        // Fall back to the monotonic source timeline only outside loaded audio or
        // after the current preview snapshot reaches its end.
        val composition = compositionPlayer
        val compositionHasEnded = composition?.playbackState == Player.STATE_ENDED
        val position = if (stemsInsideAvailableRange && composition != null && !compositionHasEnded) {
            stemRangeStartMs + composition.currentPosition.coerceAtLeast(0L)
        } else if (stemClockStartedAtMs > 0L) {
            val elapsed = (SystemClock.elapsedRealtime() - stemClockStartedAtMs).coerceAtLeast(0L)
            stemClockPositionMs + elapsed
        } else {
            stemClockPositionMs
        }
        val durationLimit = currentDurationMs.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE
        return position.coerceAtMost(durationLimit)
    }

    private fun readDuration(exo: ExoPlayer): Int {
        val duration = exo.duration
        return if (duration == C.TIME_UNSET || duration < 0L) {
            0
        } else {
            duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
    }

    private fun playbackParameters(): PlaybackParameters =
        PlaybackParameters(1f, 2f.pow(currentPitchHalves / 24f))

    private companion object {
        const val TAG = "PlayerController"
        const val MAX_HALF_SEMITONES = 24
        const val DEFAULT_VOCAL_REDUCTION = 1f
        const val LOOP_TRIGGER_LEAD_MS = 35L
        const val MIXER_BUFFER_DURATION_MS = 100
        const val AUDIO_TRACK_BUFFER_DURATION_US = 150_000
    }
}
