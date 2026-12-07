package com.freetushkan.revocal.audio

import android.content.Context
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import kotlin.math.abs
import kotlin.math.pow

/**
 * Media3 controller for regular playback and synchronized two-stem AI playback.
 * The music player is the timing master; vocal playback is drift-corrected on reads.
 */
@UnstableApi
class PlayerController(context: Context) {
    private val appContext = context.applicationContext
    private val centerProcessor = CenterChannelAudioProcessor()

    private var player: ExoPlayer? = null
    private var vocalPlayer: ExoPlayer? = null
    private var currentUri: String? = null
    private var currentVocalsUri: String? = null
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

    val isPlaying: Boolean
        get() = player?.isPlaying == true

    val playWhenReady: Boolean
        get() = playbackRequested

    val positionMs: Int
        get() {
            val main = player ?: return 0
            val voice = vocalPlayer
            if (main.isPlaying && voice?.isPlaying == true) {
                val mainPosition = main.currentPosition.coerceAtLeast(0L)
                val vocalPosition = voice.currentPosition.coerceAtLeast(0L)
                if (abs(mainPosition - vocalPosition) > STEM_SYNC_THRESHOLD_MS) {
                    voice.seekTo(mainPosition)
                }
            }
            return runCatching {
                main.currentPosition.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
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
        currentVocalsUri = null
        onPreparedCallback = onPrepared
        onPlaybackErrorCallback = onError
        createPlayer(uri, startPositionMs)
    }

    fun openStems(
        musicUri: String,
        vocalsUri: String,
        startPositionMs: Int = 0,
        playWhenReady: Boolean = false,
        onError: ((androidx.media3.common.PlaybackException) -> Unit)? = null,
        onPrepared: () -> Unit,
    ) {
        playbackRequested = playWhenReady
        currentUri = musicUri
        currentVocalsUri = vocalsUri
        onPreparedCallback = onPrepared
        onPlaybackErrorCallback = onError
        createStemPlayers(musicUri, vocalsUri, startPositionMs)
    }

    private fun createPlayer(uri: String, startPositionMs: Int) {
        val generation = ++playerGeneration
        releasePlayers()
        currentDurationMs = 0
        centerProcessor.setIntensity(currentVocalReduction)

        player = buildPlayer(
            uri,
            clampPlaybackPosition(startPositionMs.toLong()).toInt(),
            generation = generation,
            applyCenterProcessor = true,
        ) { exo ->
            if (generation == playerGeneration && exo === player) {
                currentDurationMs = readDuration(exo)
                exo.volume = 1f
                exo.playWhenReady = playbackRequested
                onPreparedCallback?.invoke()
            }
        }
    }

    private fun createStemPlayers(
        musicUri: String,
        vocalsUri: String,
        startPositionMs: Int,
    ) {
        val generation = ++playerGeneration
        releasePlayers()
        currentDurationMs = 0
        var musicReady = false
        var vocalsReady = false
        var started = false

        fun startWhenBothReady() {
            if (generation != playerGeneration || !musicReady || !vocalsReady || started) return
            val music = player ?: return
            val vocals = vocalPlayer ?: return
            started = true

            currentDurationMs = readDuration(music)
            val upperBound = currentDurationMs.takeIf { it > 0 }?.toLong()
                ?: startPositionMs.coerceAtLeast(0).toLong()
            val start = clampPlaybackPosition(startPositionMs.toLong()).coerceAtMost(upperBound)
            music.seekTo(start)
            vocals.seekTo(start)
            music.volume = musicVolume
            vocals.volume = vocalsVolume
            val shouldPlay = playbackRequested
            music.playWhenReady = shouldPlay
            vocals.playWhenReady = shouldPlay
            onPreparedCallback?.invoke()
        }

        player = buildPlayer(musicUri, startPositionMs, generation, applyCenterProcessor = false) { exo ->
            if (generation == playerGeneration && exo === player) {
                musicReady = true
                startWhenBothReady()
            }
        }
        vocalPlayer = buildPlayer(vocalsUri, startPositionMs, generation, applyCenterProcessor = false) { exo ->
            if (generation == playerGeneration && exo === vocalPlayer) {
                vocalsReady = true
                startWhenBothReady()
            }
        }
        startWhenBothReady()
    }

    private fun buildPlayer(
        uri: String,
        startPositionMs: Int,
        generation: Long,
        applyCenterProcessor: Boolean,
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
                if (generation != playerGeneration ||
                    (exo !== player && exo !== vocalPlayer)
                ) return
                if (playbackState == Player.STATE_READY && !prepared) {
                    prepared = true
                    onReady(exo)
                }
                if (playbackState == Player.STATE_ENDED) {
                    if (exo === player) vocalPlayer?.pause()
                    if (exo === vocalPlayer) player?.pause()
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (generation != playerGeneration ||
                    (exo !== player && exo !== vocalPlayer)
                ) return
                Log.e(TAG, "Could not play audio source.", error)
                onPlaybackErrorCallback?.invoke(error)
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
        vocalPlayer?.playWhenReady = shouldPlay
    }

    fun pause() {
        playbackRequested = false
        player?.pause()
        vocalPlayer?.pause()
    }

    fun seekTo(ms: Int) {
        seekPlayersTo(clampPlaybackPosition(ms.toLong()))
    }

    fun skip(deltaMs: Int) {
        val activePlayer = player ?: return
        val target = activePlayer.currentPosition + deltaMs
        seekPlayersTo(clampPlaybackPosition(target))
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

        val activePlayer = player ?: return
        val current = activePlayer.currentPosition
        val target = if (
            current < safeStart.toLong() || current >= safeEnd.toLong()
        ) {
            safeStart.toLong()
        } else {
            current
        }
        if (current != target) seekPlayersTo(target)
    }

    fun enforcePlaybackLoop() {
        val activePlayer = player ?: return
        if (!activePlayer.isPlaying) return

        val loopStart = playbackLoopStartMs.toLong()
        val durationLimit = currentDurationMs.takeIf { it > 0 }?.toLong() ?: playbackLoopEndMs.toLong()
        val loopEnd = playbackLoopEndMs.toLong().coerceAtMost(durationLimit)
        if (loopEnd <= loopStart) return

        val current = activePlayer.currentPosition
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
        if (vocalPlayer != null) player?.volume = musicVolume
        vocalPlayer?.volume = vocalsVolume
    }

    fun setPitchHalves(halves: Int) {
        val nextPitch = halves.coerceIn(-MAX_HALF_SEMITONES, MAX_HALF_SEMITONES)
        if (nextPitch == currentPitchHalves) return

        currentPitchHalves = nextPitch
        val activePlayer = player ?: return
        val uri = currentUri ?: return

        val position = positionMs
        playbackRequested = playbackRequested &&
            activePlayer.playbackState != Player.STATE_ENDED
        val vocalsUri = currentVocalsUri
        if (vocalsUri != null) {
            createStemPlayers(uri, vocalsUri, position)
        } else {
            createPlayer(uri, position)
        }
    }

    fun release() {
        playbackRequested = false
        playerGeneration++
        releasePlayers()
        currentUri = null
        currentVocalsUri = null
        onPreparedCallback = null
        onPlaybackErrorCallback = null
        currentDurationMs = 0
        resetPlaybackLoopRange()
    }

    private fun releasePlayers() {
        player?.let { runCatching { it.release() } }
        vocalPlayer?.let { runCatching { it.release() } }
        player = null
        vocalPlayer = null
    }

    private fun clampPlaybackPosition(positionMs: Long): Long {
        val start = playbackLoopStartMs.toLong().coerceAtLeast(0L)
        val durationLimit = currentDurationMs.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE
        val end = playbackLoopEndMs.toLong().coerceAtLeast(start + 1L).coerceAtMost(durationLimit)
        return positionMs.coerceIn(start, (end - 1L).coerceAtLeast(start))
    }

    private fun seekPlayersTo(positionMs: Long) {
        player?.seekTo(positionMs)
        vocalPlayer?.seekTo(positionMs)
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
        // Avoid repeated seeks between independent decoders; those cause audible gaps.
        const val STEM_SYNC_THRESHOLD_MS = 250L
        const val LOOP_TRIGGER_LEAD_MS = 35L
    }
}
