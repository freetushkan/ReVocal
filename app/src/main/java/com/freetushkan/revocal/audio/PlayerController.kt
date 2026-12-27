package com.freetushkan.revocal.audio

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessorChain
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
class PlayerController(
    context: Context,
    smartVocalPitch: Boolean = false,
) {
    private val appContext = context.applicationContext
    private var smartVocalPitchEnabled = smartVocalPitch && SignalsmithPitchNative.isAvailable()
    private val smartVocalPitchActive: Boolean
        get() = smartVocalPitchEnabled && currentPitchHalves != 0

    init {
        if (smartVocalPitch && !smartVocalPitchEnabled) {
            AppLogger.w("Audio", "Smart vocal pitch was requested but the native processor is unavailable.")
        }
    }
    private val centerProcessor = CenterChannelAudioProcessor()

    /** Source timeline / audible source player in Original and Fast modes. */
    private var player: ExoPlayer? = null
    private var compositionPlayer: CompositionPlayer? = null
    private var musicGainProcessors: List<StemGainAudioProcessor> = emptyList()
    private var vocalsGainProcessors: List<StemGainAudioProcessor> = emptyList()

    private var currentUri: String? = null
    private var currentMusicUris: List<String> = emptyList()
    private var currentVocalsUris: List<String> = emptyList()
    private var currentMusicSegmentDurationsUs: List<Long> = emptyList()
    private var currentVocalsSegmentDurationsUs: List<Long> = emptyList()
    private var compositeTimelineEnabled = false
    private var currentCompositeSegments: List<AiProcessedSegment> = emptyList()
    private var stemTimelineEnabled = false
    private var stemRangeStartMs = 0L
    private var stemRangeEndMs = Long.MAX_VALUE

    private var onPreparedCallback: (() -> Unit)? = null
    private var onPlaybackErrorCallback: ((androidx.media3.common.PlaybackException) -> Unit)? = null
    private var currentDurationMs = 0
    private var playbackRequested = false
    private var playerGeneration = 0L
    private var currentPitchHalves = 0
    private var currentPlaybackSpeed = 1f
    private var currentVocalReduction = DEFAULT_VOCAL_REDUCTION
    private var musicVolume = 1f
    private var vocalsVolume = 1f
    private var playbackLoopStartMs = 0
    private var playbackLoopEndMs = Int.MAX_VALUE
    private var stemClockPositionMs = 0L
    private var stemClockStartedAtMs = 0L
    private var stemLoadedEndMs = 0L
    private var stemsInsideAvailableRange = false
    private var compositionHasReachedReady = false
    private var compositionLastProgressPositionMs = C.TIME_UNSET
    private var compositionLastProgressAtMs = 0L
    private var compositionRecoveryAttempts = 0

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
        currentMusicUris = emptyList()
        currentVocalsUris = emptyList()
        currentMusicSegmentDurationsUs = emptyList()
        currentVocalsSegmentDurationsUs = emptyList()
        compositeTimelineEnabled = false
        currentCompositeSegments = emptyList()
        stemTimelineEnabled = false
        stemRangeStartMs = 0L
        stemRangeEndMs = Long.MAX_VALUE
        onPreparedCallback = onPrepared
        onPlaybackErrorCallback = onError
        createPlayer(uri, startPositionMs)
    }

    fun openStems(
        timelineUri: String,
        musicUris: List<String>,
        vocalsUris: List<String>,
        segmentStartMs: Int,
        segmentEndMs: Int,
        startPositionMs: Int = 0,
        playWhenReady: Boolean = false,
        musicSegmentDurationsUs: List<Long> = emptyList(),
        vocalsSegmentDurationsUs: List<Long> = emptyList(),
        onError: ((androidx.media3.common.PlaybackException) -> Unit)? = null,
        onPrepared: () -> Unit,
    ) {
        require(musicUris.isNotEmpty() && musicUris.size == vocalsUris.size) {
            "The AI preview must contain matching, non-empty music and vocal segments."
        }
        if (musicUris.size > 1) {
            require(
                musicSegmentDurationsUs.size == musicUris.size &&
                    vocalsSegmentDurationsUs.size == vocalsUris.size &&
                    musicSegmentDurationsUs.all { it > 0L } &&
                    vocalsSegmentDurationsUs.all { it > 0L },
            ) {
                "Every AI preview segment must have a valid encoded duration."
            }
        }
        playbackRequested = playWhenReady
        resetCompositionRecoveryState()
        currentUri = timelineUri
        currentMusicUris = musicUris.toList()
        currentVocalsUris = vocalsUris.toList()
        currentMusicSegmentDurationsUs = musicSegmentDurationsUs.toList()
        currentVocalsSegmentDurationsUs = vocalsSegmentDurationsUs.toList()
        compositeTimelineEnabled = false
        currentCompositeSegments = emptyList()
        stemTimelineEnabled = true
        stemRangeStartMs = segmentStartMs.coerceAtLeast(0).toLong()
        stemRangeEndMs = segmentEndMs.coerceAtLeast(segmentStartMs + 1).toLong()
        onPreparedCallback = onPrepared
        onPlaybackErrorCallback = onError
        AppLogger.i(
            "Audio",
            "AI stems open: rangeMs=$stemRangeStartMs..$stemRangeEndMs startMs=$startPositionMs " +
                "segments=${musicUris.size} musicVolume=$musicVolume vocalsVolume=$vocalsVolume " +
                "pitchHalves=$currentPitchHalves",
        )
        createCompositionPlayer(
            currentMusicUris,
            currentVocalsUris,
            currentMusicSegmentDurationsUs,
            currentVocalsSegmentDurationsUs,
            startPositionMs,
        )
    }

    /**
     * Opens a full source-timeline composition. Original audio fills every gap,
     * while processed slices replace it only inside their saved A-B intervals.
     */
    internal fun openComposite(
        timelineUri: String,
        sourceDurationMs: Int,
        segments: List<AiProcessedSegment>,
        startPositionMs: Int = 0,
        playWhenReady: Boolean = false,
        onError: ((androidx.media3.common.PlaybackException) -> Unit)? = null,
        onPrepared: () -> Unit,
    ) {
        if (sourceDurationMs <= 0) {
            AppLogger.w(
                "Audio",
                "Cannot open AI composite without a valid source duration; falling back to original audio.",
            )
            open(
                uri = timelineUri,
                startPositionMs = startPositionMs,
                playWhenReady = playWhenReady,
                onError = onError,
                onPrepared = onPrepared,
            )
            return
        }
        val ordered = AiVocalRemover.normalizeProcessedSegments(segments, sourceDurationMs)
        if (ordered != segments.sortedBy { it.rangeStartMs }) {
            AppLogger.w(
                "Audio",
                "Normalized AI intervals before opening composite: input=${segments.size} " +
                    "usable=${ordered.size} sourceDurationMs=$sourceDurationMs",
            )
        }

        playbackRequested = playWhenReady
        resetCompositionRecoveryState()
        currentUri = timelineUri
        currentMusicUris = emptyList()
        currentVocalsUris = emptyList()
        currentMusicSegmentDurationsUs = emptyList()
        currentVocalsSegmentDurationsUs = emptyList()
        compositeTimelineEnabled = true
        currentCompositeSegments = ordered.toList()
        stemTimelineEnabled = true
        currentDurationMs = sourceDurationMs
        stemRangeStartMs = 0L
        stemRangeEndMs = sourceDurationMs.toLong()
        stemLoadedEndMs = stemRangeEndMs
        stemsInsideAvailableRange = true
        onPreparedCallback = onPrepared
        onPlaybackErrorCallback = onError
        createCompositePlayer(ordered, sourceDurationMs, startPositionMs)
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
        musicUris: List<String>,
        vocalsUris: List<String>,
        musicSegmentDurationsUs: List<Long>,
        vocalsSegmentDurationsUs: List<Long>,
        startPositionMs: Int,
    ) {
        require(musicUris.isNotEmpty() && musicUris.size == vocalsUris.size) {
            "The AI composition must have matching, non-empty stem sequences."
        }
        if (musicUris.size > 1) {
            require(
                musicSegmentDurationsUs.size == musicUris.size &&
                    vocalsSegmentDurationsUs.size == vocalsUris.size &&
                    musicSegmentDurationsUs.all { it > 0L } &&
                    vocalsSegmentDurationsUs.all { it > 0L },
            ) {
                "Every AI composition item must have a positive duration."
            }
        }
        val generation = ++playerGeneration
        releasePlayers()
        val requestedStart = clampPlaybackPosition(startPositionMs.toLong())
        val start = safeCompositionPosition(requestedStart)
        if (start != requestedStart) {
            AppLogger.d("Audio", "Moved AI preview start to item boundary: $requestedStart -> $start")
        }
        val rangeDurationMs = (stemRangeEndMs - stemRangeStartMs).coerceAtLeast(1L)
        val durationUs = rangeDurationMs * 1_000L
        stemClockPositionMs = start
        stemClockStartedAtMs = if (playbackRequested) SystemClock.elapsedRealtime() else 0L
        stemLoadedEndMs = stemRangeEndMs
        stemsInsideAvailableRange = start >= stemRangeStartMs && start < stemRangeEndMs

        // Every encoded segment is an item in one continuous stem sequence. Each
        // item owns a gain processor; both sequences share the same composition clock.
        val musicGains = mutableListOf<StemGainAudioProcessor>()
        val vocalsGains = mutableListOf<StemGainAudioProcessor>()
        musicGainProcessors = musicGains
        vocalsGainProcessors = vocalsGains

        // One CompositionPlayer keeps the shared timeline/mixer. Music stays on its current
        // Sonic path; optional formant-aware processing replaces pitch shifting on AI vocals.
        val pitchRatio = playbackParameters().pitch
        val smartPitchActive = smartVocalPitchActive
        fun editedStem(
            uri: String,
            gainProcessors: MutableList<StemGainAudioProcessor>,
            targetVolume: Float,
            durationUs: Long,
            isVocalStem: Boolean,
        ): EditedMediaItem {
            val gainProcessor = StemGainAudioProcessor(targetVolume)
            gainProcessors += gainProcessor
            val processors = mutableListOf<AudioProcessor>()
            if (smartPitchActive && isVocalStem) {
                processors += VocalFormantPitchAudioProcessor(currentPitchHalves)
            }
            val pitchProcessor = SonicAudioProcessor().apply {
                setSpeed(1f)
                setPitch(if (smartPitchActive && isVocalStem) 1f else pitchRatio)
            }
            processors += pitchProcessor
            processors += gainProcessor
            return EditedMediaItem.Builder(MediaItem.fromUri(uri))
                .setEffects(Effects(processors, emptyList()))
                .setDurationUs(durationUs)
                .build()
        }

        // CompositionPlayer requires an explicit positive duration for every item.
        // Completed single-file profiles retain their bounded range; growing previews
        // use the actual encoded AAC duration for each independent piece.
        val compositionSequences = listOf(
            EditedMediaItemSequence.withAudioFrom(
                musicUris.mapIndexed { index, itemUri ->
                    val itemDurationUs = if (musicUris.size == 1) {
                        durationUs
                    } else {
                        musicSegmentDurationsUs[index]
                    }
                    editedStem(itemUri, musicGains, musicVolume, itemDurationUs, isVocalStem = false)
                },
            ),
            EditedMediaItemSequence.withAudioFrom(
                vocalsUris.mapIndexed { index, itemUri ->
                    val itemDurationUs = if (vocalsUris.size == 1) {
                        durationUs
                    } else {
                        vocalsSegmentDurationsUs[index]
                    }
                    editedStem(itemUri, vocalsGains, vocalsVolume, itemDurationUs, isVocalStem = true)
                },
            ),
        )
        val composition = Composition.Builder(compositionSequences).build()

        val compositionStartMs = (start - stemRangeStartMs)
            .coerceIn(0L, (rangeDurationMs - 1L).coerceAtLeast(0L))
        AppLogger.i(
            "Audio",
            "AI composition open: rangeMs=$stemRangeStartMs..$stemRangeEndMs " +
                "startMs=$start compositionPositionMs=$compositionStartMs " +
                "musicVolume=$musicVolume vocalsVolume=$vocalsVolume pitchHalves=$currentPitchHalves " +
                "playbackSpeed=$currentPlaybackSpeed",
        )
        launchCompositionPlayer(composition, generation, compositionStartMs)
    }

    private fun createCompositePlayer(
        segments: List<AiProcessedSegment>,
        sourceDurationMs: Int,
        startPositionMs: Int,
    ) {
        val generation = ++playerGeneration
        releasePlayers()
        currentDurationMs = sourceDurationMs
        val durationMs = sourceDurationMs.toLong()
        val requestedStart = startPositionMs.toLong().coerceIn(
            0L,
            (durationMs - 1L).coerceAtLeast(0L),
        )
        stemRangeStartMs = 0L
        stemRangeEndMs = durationMs
        stemLoadedEndMs = durationMs
        val start = safeCompositionPosition(requestedStart)
        if (start != requestedStart) {
            AppLogger.d("Audio", "Moved AI composite start to item boundary: $requestedStart -> $start")
        }
        stemClockPositionMs = start
        stemClockStartedAtMs = if (playbackRequested) SystemClock.elapsedRealtime() else 0L
        stemsInsideAvailableRange = true

        val musicGains = mutableListOf<StemGainAudioProcessor>()
        val vocalsGains = mutableListOf<StemGainAudioProcessor>()
        musicGainProcessors = musicGains
        vocalsGainProcessors = vocalsGains
        val pitchRatio = playbackParameters().pitch
        val smartPitchActive = smartVocalPitchActive

        fun sourceItem(startMs: Int, endMs: Int, gain: Float): EditedMediaItem {
            require(endMs > startMs)
            // Clipping positions are absolute in the original track, so Media3 needs
            // the complete source duration, not the duration of this clipped gap.
            val mediaDurationUs = durationMs * 1_000L
            val mediaItem = MediaItem.Builder()
                .setUri(requireNotNull(currentUri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(startMs.toLong())
                        .setEndPositionMs(endMs.toLong())
                        .build(),
                )
                .build()
            val pitchProcessor = SonicAudioProcessor().apply {
                setSpeed(1f)
                setPitch(pitchRatio)
            }
            val gainProcessor = StemGainAudioProcessor(gain)
            return EditedMediaItem.Builder(mediaItem)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(pitchProcessor, gainProcessor), emptyList()))
                .setDurationUs(mediaDurationUs)
                .build()
        }

        fun processedItem(segment: AiProcessedSegment, isMusic: Boolean): EditedMediaItem {
            // A saved segment may be clipped to a smaller range after a newer run
            // replaces only part of it. Keep the untrimmed stem duration for Media3.
            val mediaDurationUs = (segment.sourceEndMs - segment.sourceStartMs).toLong() * 1_000L
            require(mediaDurationUs > 0L) { "AI source segment duration must be positive." }
            val localStartMs = segment.rangeStartMs - segment.sourceStartMs
            val localEndMs = segment.rangeEndMs - segment.sourceStartMs
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.fromFile(if (isMusic) segment.files.music else segment.files.vocals))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(localStartMs.toLong())
                        .setEndPositionMs(localEndMs.toLong())
                        .build(),
                )
                .build()
            val processors = mutableListOf<AudioProcessor>()
            if (smartPitchActive && !isMusic) {
                processors += VocalFormantPitchAudioProcessor(currentPitchHalves)
            }
            val pitchProcessor = SonicAudioProcessor().apply {
                setSpeed(1f)
                setPitch(if (smartPitchActive && !isMusic) 1f else pitchRatio)
            }
            val gainProcessor = StemGainAudioProcessor(if (isMusic) musicVolume else vocalsVolume)
            if (isMusic) musicGains += gainProcessor else vocalsGains += gainProcessor
            processors += pitchProcessor
            processors += gainProcessor
            return EditedMediaItem.Builder(mediaItem)
                .setRemoveVideo(true)
                .setEffects(Effects(processors, emptyList()))
                .setDurationUs(mediaDurationUs)
                .build()
        }

        val musicItems = mutableListOf<EditedMediaItem>()
        val vocalsItems = mutableListOf<EditedMediaItem>()
        var cursorMs = 0
        segments.forEach { segment ->
            if (segment.rangeStartMs > cursorMs) {
                musicItems += sourceItem(cursorMs, segment.rangeStartMs, 1f)
                vocalsItems += sourceItem(cursorMs, segment.rangeStartMs, 0f)
            }
            musicItems += processedItem(segment, isMusic = true)
            vocalsItems += processedItem(segment, isMusic = false)
            cursorMs = segment.rangeEndMs
        }
        if (cursorMs < sourceDurationMs) {
            musicItems += sourceItem(cursorMs, sourceDurationMs, 1f)
            vocalsItems += sourceItem(cursorMs, sourceDurationMs, 0f)
        }
        if (musicItems.isEmpty()) {
            musicItems += sourceItem(0, sourceDurationMs, 1f)
            vocalsItems += sourceItem(0, sourceDurationMs, 0f)
        }
        require(musicItems.size == vocalsItems.size) {
            "The original and processed AI timelines are not aligned."
        }
        val composition = Composition.Builder(
            listOf(
                EditedMediaItemSequence.withAudioFrom(musicItems),
                EditedMediaItemSequence.withAudioFrom(vocalsItems),
            ),
        ).build()
        AppLogger.i(
            "Audio",
            "AI composite open: durationMs=$sourceDurationMs intervals=${segments.size} " +
                "startMs=$start musicGain=$musicVolume vocalsGain=$vocalsVolume pitchHalves=$currentPitchHalves " +
                "playbackSpeed=$currentPlaybackSpeed",
        )
        launchCompositionPlayer(composition, generation, start)
    }

    private fun launchCompositionPlayer(
        composition: Composition,
        generation: Long,
        compositionStartMs: Long,
    ) {
        // Keep the mixer and output queues short so live stem-volume changes are audible promptly.
        val audioTrackBufferSizeProvider = DefaultAudioTrackBufferSizeProvider.Builder()
            .setTargetPcmBufferDurationUs(AUDIO_TRACK_BUFFER_DURATION_US)
            .build()
        val audioOutputProvider = AudioTrackAudioOutputProvider.Builder(appContext)
            .setAudioTrackBufferSizeProvider(audioTrackBufferSizeProvider)
            .build()
        // Time-stretch the already mixed music/vocal output once. The custom chain
        // also maps playout duration back to media duration so CompositionPlayer's
        // timeline remains aligned when speed differs from 1x.
        val compositionSpeedChain = CompositionPlaybackSpeedAudioProcessorChain(currentPlaybackSpeed)
        val audioSink = DefaultAudioSink.Builder(appContext)
            .setAudioOutputProvider(audioOutputProvider)
            .setAudioProcessorChain(compositionSpeedChain)
            .build()
        val audioMixerFactory = LowLatencyAudioMixerFactory(bufferSizeMs = MIXER_BUFFER_DURATION_MS)
        compositionHasReachedReady = false
        compositionLastProgressPositionMs = C.TIME_UNSET
        compositionLastProgressAtMs = 0L

        val compositionPlayerInstance = CompositionPlayer.Builder(appContext)
            .setAudioSink(audioSink)
            .setAudioMixerFactory(audioMixerFactory)
            .setPerStreamMediaProgressionEnabled(true)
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
                if (playbackState == Player.STATE_READY) {
                    compositionHasReachedReady = true
                    compositionLastProgressPositionMs = compositionPlayerInstance.currentPosition
                    compositionLastProgressAtMs = SystemClock.elapsedRealtime()
                }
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
     * A growing preview segment sequence is opened as a finite snapshot. When its current
     * composition reaches the loaded boundary and more segments are available,
     * reopen the composition at the same source-timeline position.
     */
    private fun refreshStemPlayersAtAvailableBoundary() {
        if (!stemTimelineEnabled || stemRangeEndMs <= stemLoadedEndMs) return
        val position = currentStemTimelinePosition()
        val reachedEnd = position >= stemLoadedEndMs ||
            compositionPlayer?.playbackState == Player.STATE_ENDED
        if (!reachedEnd) return

        val musicUris = currentMusicUris
        val vocalsUris = currentVocalsUris
        if (musicUris.isEmpty() || vocalsUris.isEmpty()) return
        createCompositionPlayer(
            musicUris,
            vocalsUris,
            currentMusicSegmentDurationsUs,
            currentVocalsSegmentDurationsUs,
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
            stemClockPositionMs = safeCompositionPosition(clampPlaybackPosition(target))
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
            if (recoverStalledComposition()) return
            val timelinePosition = currentStemTimelinePosition()
            val safeBoundaryPosition = safeCompositionPosition(timelinePosition)
            if (safeBoundaryPosition != timelinePosition) {
                AppLogger.d(
                    "Audio",
                    "Skipping the final boundary window: $timelinePosition -> $safeBoundaryPosition",
                )
                seekPlayersTo(safeBoundaryPosition)
                return
            }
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
        musicGainProcessors.forEach { it.setGain(musicVolume) }
        vocalsGainProcessors.forEach { it.setGain(vocalsVolume) }
    }

    fun setSmartVocalPitch(enabled: Boolean) {
        val processorAvailable = !enabled || SignalsmithPitchNative.isAvailable()
        val nextEnabled = enabled && processorAvailable
        if (enabled && !processorAvailable) {
            AppLogger.w("Audio", "Smart vocal pitch was requested but the native processor is unavailable.")
        }
        if (nextEnabled == smartVocalPitchEnabled) return

        // Rebuild the active AI stem pipeline at its current source position so
        // changing this app setting takes effect without restarting the track.
        val stemPosition = if (currentPitchHalves != 0) currentStemTimelinePositionOrNull() else null
        smartVocalPitchEnabled = nextEnabled
        AppLogger.i("Audio", "Smart vocal pitch enabled=$smartVocalPitchEnabled")
        stemPosition?.let(::rebuildStemPlayerAt)
    }

    fun setPitchHalves(halves: Int) {
        val nextPitch = halves.coerceIn(-MAX_HALF_SEMITONES, MAX_HALF_SEMITONES)
        if (nextPitch == currentPitchHalves) return
        val stemPosition = currentStemTimelinePositionOrNull()

        currentPitchHalves = nextPitch
        player?.setPlaybackParameters(playbackParameters())
        stemPosition?.let(::rebuildStemPlayerAt)
    }

    fun setPlaybackSpeed(speed: Float) {
        val nextSpeed = speed.coerceIn(MIN_PLAYBACK_SPEED, MAX_PLAYBACK_SPEED)
        if (nextSpeed == currentPlaybackSpeed) return
        val stemPosition = currentStemTimelinePositionOrNull()

        currentPlaybackSpeed = nextSpeed
        player?.setPlaybackParameters(playbackParameters())
        stemPosition?.let(::rebuildStemPlayerAt)
    }

    private fun currentStemTimelinePositionOrNull(): Int? =
        if (stemTimelineEnabled) {
            currentStemTimelinePosition()
                .coerceIn(0L, Int.MAX_VALUE.toLong())
                .toInt()
        } else {
            null
        }

    private fun rebuildStemPlayerAt(positionMs: Int) {
        if (compositeTimelineEnabled) {
            createCompositePlayer(currentCompositeSegments, currentDurationMs, positionMs)
            return
        }
        if (currentMusicUris.isEmpty() || currentVocalsUris.isEmpty()) return

        // Recreate both Sonic pipelines at the same source position, keeping
        // pitch and playback speed identical for all music and vocal segments.
        createCompositionPlayer(
            currentMusicUris,
            currentVocalsUris,
            currentMusicSegmentDurationsUs,
            currentVocalsSegmentDurationsUs,
            positionMs,
        )
    }

    fun release() {
        playbackRequested = false
        playerGeneration++
        releasePlayers()
        currentUri = null
        currentMusicUris = emptyList()
        currentVocalsUris = emptyList()
        currentMusicSegmentDurationsUs = emptyList()
        currentVocalsSegmentDurationsUs = emptyList()
        compositeTimelineEnabled = false
        currentCompositeSegments = emptyList()
        stemTimelineEnabled = false
        onPreparedCallback = null
        onPlaybackErrorCallback = null
        currentDurationMs = 0
        resetCompositionRecoveryState()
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
        musicGainProcessors = emptyList()
        vocalsGainProcessors = emptyList()
    }

    private fun clampPlaybackPosition(positionMs: Long): Long {
        val start = playbackLoopStartMs.toLong().coerceAtLeast(0L)
        val durationLimit = currentDurationMs.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE
        val end = playbackLoopEndMs.toLong().coerceAtLeast(start + 1L).coerceAtMost(durationLimit)
        return positionMs.coerceIn(start, (end - 1L).coerceAtLeast(start))
    }

    private fun resetCompositionRecoveryState() {
        compositionHasReachedReady = false
        compositionLastProgressPositionMs = C.TIME_UNSET
        compositionLastProgressAtMs = 0L
        compositionRecoveryAttempts = 0
    }

    private fun compositionItemBoundariesMs(): List<Long> {
        val boundaries = mutableListOf<Long>()
        if (compositeTimelineEnabled) {
            var sourceCursorMs = 0L
            var compositionCursorMs = 0L
            currentCompositeSegments.sortedBy { it.rangeStartMs }.forEach { segment ->
                val gapMs = (segment.rangeStartMs.toLong() - sourceCursorMs).coerceAtLeast(0L)
                if (gapMs > 0L) {
                    compositionCursorMs += gapMs
                    boundaries += compositionCursorMs
                }
                compositionCursorMs += (segment.rangeEndMs - segment.rangeStartMs).toLong().coerceAtLeast(0L)
                boundaries += compositionCursorMs
                sourceCursorMs = segment.rangeEndMs.toLong()
            }
        } else if (currentMusicUris.size > 1) {
            fun appendBoundaries(durationsUs: List<Long>) {
                var cursorMs = stemRangeStartMs
                durationsUs.forEachIndexed { index, durationUs ->
                    cursorMs += (durationUs / 1_000L).coerceAtLeast(1L)
                    if (index < durationsUs.lastIndex) boundaries += cursorMs
                }
            }
            appendBoundaries(currentMusicSegmentDurationsUs)
            appendBoundaries(currentVocalsSegmentDurationsUs)
        }
        return boundaries.distinct().sorted()
    }

    /**
     * Avoid seeking into the final 120 ms before a sequence-item transition.
     * Media3 1.11.1 can leave CompositionPlayer waiting for the next stream there.
     */
    private fun safeCompositionPosition(positionMs: Long): Long {
        val loopEnd = playbackLoopEndMs.toLong().coerceAtMost(
            currentDurationMs.takeIf { it > 0 }?.toLong() ?: Long.MAX_VALUE,
        )
        val nextBoundary = compositionItemBoundariesMs().firstOrNull { boundary ->
            boundary > positionMs &&
                boundary < loopEnd &&
                boundary - positionMs <= COMPOSITION_ITEM_BOUNDARY_GUARD_MS
        }
        return nextBoundary ?: positionMs
    }

    private fun recoverStalledComposition(): Boolean {
        val composition = compositionPlayer ?: return false
        if (!playbackRequested || !composition.playWhenReady || !compositionHasReachedReady) return false
        if (composition.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return false

        val state = composition.playbackState
        if (state != Player.STATE_READY && state != Player.STATE_BUFFERING) return false

        val now = SystemClock.elapsedRealtime()
        val position = composition.currentPosition.coerceAtLeast(0L)
        if (position != compositionLastProgressPositionMs) {
            compositionLastProgressPositionMs = position
            compositionLastProgressAtMs = now
            return false
        }
        if (compositionLastProgressAtMs <= 0L ||
            now - compositionLastProgressAtMs < COMPOSITION_STALL_TIMEOUT_MS ||
            compositionRecoveryAttempts >= MAX_COMPOSITION_RECOVERY_ATTEMPTS
        ) {
            return false
        }

        val sourcePosition = stemRangeStartMs + position
        if (sourcePosition >= stemRangeEndMs - COMPOSITION_END_GUARD_MS) return false

        val requestedRecoveryPosition = clampPlaybackPosition(
            sourcePosition + COMPOSITION_RECOVERY_SEEK_OFFSET_MS,
        )
        val recoveryPosition = safeCompositionPosition(requestedRecoveryPosition)
        if (recoveryPosition <= sourcePosition) return false

        compositionRecoveryAttempts++
        AppLogger.w(
            "Audio",
            "AI composition stopped advancing near " + sourcePosition + "ms; rebuilding at " +
                recoveryPosition + "ms (attempt " + compositionRecoveryAttempts + ").",
        )
        if (compositeTimelineEnabled) {
            createCompositePlayer(currentCompositeSegments, currentDurationMs, recoveryPosition.toInt())
        } else if (currentMusicUris.isNotEmpty() && currentVocalsUris.isNotEmpty()) {
            createCompositionPlayer(
                currentMusicUris,
                currentVocalsUris,
                currentMusicSegmentDurationsUs,
                currentVocalsSegmentDurationsUs,
                recoveryPosition.toInt(),
            )
        } else {
            return false
        }
        return true
    }

    private fun seekPlayersTo(positionMs: Long) {
        if (stemTimelineEnabled) {
            stemClockPositionMs = safeCompositionPosition(clampPlaybackPosition(positionMs))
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
            stemClockPositionMs + (elapsed * currentPlaybackSpeed).toLong()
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
        PlaybackParameters(currentPlaybackSpeed, 2f.pow(currentPitchHalves / 24f))

    private companion object {
        const val TAG = "PlayerController"
        const val MAX_HALF_SEMITONES = 24
        const val MIN_PLAYBACK_SPEED = 0.75f
        const val MAX_PLAYBACK_SPEED = 1.25f
        const val DEFAULT_VOCAL_REDUCTION = 1f
        const val LOOP_TRIGGER_LEAD_MS = 35L
        const val MIXER_BUFFER_DURATION_MS = 200
        const val AUDIO_TRACK_BUFFER_DURATION_US = 200_000
        const val COMPOSITION_ITEM_BOUNDARY_GUARD_MS = 120L
        const val COMPOSITION_STALL_TIMEOUT_MS = 1_500L
        const val COMPOSITION_RECOVERY_SEEK_OFFSET_MS = 120L
        const val COMPOSITION_END_GUARD_MS = 250L
        const val MAX_COMPOSITION_RECOVERY_ATTEMPTS = 1
    }
}
