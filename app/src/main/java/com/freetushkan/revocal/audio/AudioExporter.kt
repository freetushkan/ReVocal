package com.freetushkan.revocal.audio

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.media.MediaCodecList
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.DefaultGainProvider
import androidx.media3.common.audio.GainProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.FileOutputStreamSeekableMuxerOutput
import androidx.media3.muxer.Muxer
import androidx.media3.muxer.OggMuxer
import androidx.media3.muxer.WavMuxer
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.DefaultMuxer
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import java.io.File
import java.io.FileOutputStream
import java.nio.channels.Channels
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.math.pow

/**
 * Exports live processing and AI mixes using the user's shared export profile.
 * Supported outputs are AAC in M4A, Opus in OGG (when the device encoder exists),
 * and uncompressed 16-bit PCM in WAV. MP3 is accepted as input but not encoded.
 */
@UnstableApi
object AudioExporter {

    fun suggestedFileName(
        inputName: String,
        settings: AudioExportSettings,
    ): String {
        val dot = inputName.lastIndexOf('.')
        val baseName = if (dot > 0) inputName.substring(0, dot) else inputName.ifBlank { "Audio" }
        return baseName + "_processed." + settings.format.extension
    }

    fun hasOpusEncoder(): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec ->
            codec.isEncoder && codec.supportedTypes.any { type ->
                type.equals("audio/opus", ignoreCase = true)
            }
        }
    }.getOrDefault(false)

    suspend fun exportToFile(
        context: Context,
        sourceUri: Uri,
        inputName: String,
        intensity: Float,
        pitchHalves: Int,
        bitrateSourceUri: Uri = sourceUri,
        preferredBitrate: Int? = null,
        exportSettings: AudioExportSettings? = null,
        clipStartMs: Int = 0,
        clipEndMs: Int? = null,
        onProgress: ((Float) -> Unit)? = null,
    ): File {
        val settings = (exportSettings ?: AudioExportSettings()).normalized(hasOpusEncoder())
        val profile = profileFor(settings.format)
        val sourceBitrate = if (exportSettings == null && preferredBitrate == null) {
            withContext(Dispatchers.IO) { readSourceBitrate(context, bitrateSourceUri) }
        } else {
            0
        }
        val targetBitrate = (
            preferredBitrate?.takeIf { it > 0 }
                ?: sourceBitrate.takeIf { it > 0 }
                ?: settings.bitrateKbps * 1_000
            ).coerceIn(profile.minimumBitrate, profile.maximumBitrate)

        val outputPrefix = inputName.substringBeforeLast('.', inputName)
            .filter { it.isLetterOrDigit() }
            .take(12)
            .ifBlank { "audio" }
            .padEnd(3, '_') + "_"
        val outputFile = File.createTempFile(
            outputPrefix,
            "." + profile.extension,
            context.cacheDir,
        )

        val centerProcessor = CenterChannelAudioProcessor().apply {
            setIntensity(intensity)
        }
        val channelMixingProcessor = createChannelMixingProcessor(settings.channelCount)
        val sonicProcessor = SonicAudioProcessor().apply {
            setSpeed(1f)
            setPitch(2f.pow(pitchHalves.coerceIn(-24, 24) / 24f))
            setOutputSampleRateHz(settings.sampleRateHz)
        }
        val clippedSource = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(clipStartMs.coerceAtLeast(0).toLong())
                    .apply {
                        clipEndMs?.takeIf { it > clipStartMs }?.let {
                            setEndPositionMs(it.toLong())
                        }
                    }
                    .build(),
            )
            .build()
        val editedMediaItem = EditedMediaItem.Builder(clippedSource)
            .setRemoveVideo(true)
            .setEffects(Effects(listOf(centerProcessor, channelMixingProcessor, sonicProcessor), emptyList()))
            .build()

        val encoderFactory = createEncoderFactory(context, profile, targetBitrate)

        try {
            return suspendCancellableCoroutine { continuation ->
                val progressHandler = Handler(Looper.getMainLooper())
                var progressPoller: Runnable? = null
                val transformer = Transformer.Builder(context)
                    .setAudioMimeType(profile.audioMimeType)
                    .setEncoderFactory(encoderFactory)
                    .setMuxerFactory(profile.muxerFactory)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(
                            composition: androidx.media3.transformer.Composition,
                            exportResult: ExportResult,
                        ) {
                            progressPoller?.let(progressHandler::removeCallbacks)
                            if (continuation.isActive) {
                                onProgress?.invoke(1f)
                                if (outputFile.exists() && outputFile.length() > 0L) {
                                    continuation.resume(outputFile)
                                } else {
                                    continuation.resumeWithException(
                                        IllegalStateException("The exported file is empty.")
                                    )
                                }
                            } else {
                                outputFile.delete()
                            }
                        }

                        override fun onError(
                            composition: androidx.media3.transformer.Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            progressPoller?.let(progressHandler::removeCallbacks)
                            if (continuation.isActive) {
                                continuation.resumeWithException(exportException)
                            }
                        }
                    })
                    .build()
                progressPoller = onProgress?.let {
                    createProgressPoller(transformer, progressHandler, it)
                }

                continuation.invokeOnCancellation {
                    progressPoller?.let(progressHandler::removeCallbacks)
                    runCatching { transformer.cancel() }
                    outputFile.delete()
                }

                transformer.start(editedMediaItem, outputFile.absolutePath)
                progressPoller?.let(progressHandler::post)
            }
        } catch (error: Exception) {
            outputFile.delete()
            throw error
        }
    }


    private fun createProgressPoller(
        transformer: Transformer,
        handler: Handler,
        onProgress: (Float) -> Unit,
    ): Runnable {
        val holder = ProgressHolder()
        return object : Runnable {
            override fun run() {
                val state = transformer.getProgress(holder)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(holder.progress.coerceIn(0, 100) / 100f)
                    handler.postDelayed(this, 250L)
                } else if (state == Transformer.PROGRESS_STATE_WAITING_FOR_AVAILABILITY) {
                    handler.postDelayed(this, 250L)
                }
            }
        }
    }

    /**
     * Joins compressed audio segments in order. Media3 reads each source sequentially
     * and writes one AAC stream; the full track is never decoded into RAM.
     * A single segment is copied unchanged to avoid another AAC encode.
     */
    suspend fun concatenateAudioFiles(
        context: Context,
        inputFiles: List<File>,
        outputFile: File,
        preferredBitrate: Int = AI_MIX_BITRATE,
        onProgress: ((Float) -> Unit)? = null,
    ): File {
        require(inputFiles.isNotEmpty()) { "At least one audio segment is required." }
        require(inputFiles.all { it.isFile && it.length() > 0L }) {
            "One or more compressed audio segments are missing or empty."
        }
        outputFile.parentFile?.mkdirs()
        outputFile.delete()

        if (inputFiles.size == 1) {
            inputFiles.single().copyTo(outputFile, overwrite = true)
            onProgress?.invoke(1f)
            return outputFile
        }

        val items = inputFiles.map { file ->
            EditedMediaItem.Builder(
                MediaItem.Builder().setUri(Uri.fromFile(file)).build(),
            )
                .setRemoveVideo(true)
                .build()
        }
        val sequence = EditedMediaItemSequence.withAudioFrom(items)
        val composition = Composition.Builder(listOf(sequence)).build()
        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedAudioEncoderSettings(
                AudioEncoderSettings.Builder()
                    .setBitrate(preferredBitrate.coerceIn(32_000, 320_000))
                    .build(),
            )
            .build()

        try {
            return suspendCancellableCoroutine { continuation ->
                val progressHandler = Handler(Looper.getMainLooper())
                var progressPoller: Runnable? = null
                val transformer = Transformer.Builder(context)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .setMuxerFactory(DefaultMuxer.Factory())
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(
                            composition: Composition,
                            exportResult: ExportResult,
                        ) {
                            progressPoller?.let(progressHandler::removeCallbacks)
                            if (continuation.isActive) {
                                onProgress?.invoke(1f)
                                if (outputFile.isFile && outputFile.length() > MIN_AI_MIX_SIZE_BYTES) {
                                    continuation.resume(outputFile)
                                } else {
                                    continuation.resumeWithException(
                                        IllegalStateException("The concatenated audio file is empty."),
                                    )
                                }
                            } else {
                                outputFile.delete()
                            }
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            progressPoller?.let(progressHandler::removeCallbacks)
                            if (continuation.isActive) {
                                continuation.resumeWithException(exportException)
                            }
                        }
                    })
                    .build()
                progressPoller = onProgress?.let {
                    createProgressPoller(transformer, progressHandler, it)
                }

                continuation.invokeOnCancellation {
                    progressPoller?.let(progressHandler::removeCallbacks)
                    runCatching { transformer.cancel() }
                    outputFile.delete()
                }
                transformer.start(composition, outputFile.absolutePath)
                progressPoller?.let(progressHandler::post)
            }
        } catch (error: Exception) {
            outputFile.delete()
            throw error
        }
    }

    /**
     * Exports a selected source-timeline range. Every unprocessed gap uses the
     * original audio; processed intervals substitute their aligned AI music/vocal stems.
     */
    internal suspend fun exportCompositeAiMixToFile(
        context: Context,
        sourceUri: Uri,
        sourceDurationMs: Int,
        processedSegments: List<AiProcessedSegment>,
        musicGain: Float,
        vocalsGain: Float,
        pitchHalves: Int,
        outputDirectory: File,
        clipStartMs: Int,
        clipEndMs: Int,
        exportSettings: AudioExportSettings,
        smartVocalPitch: Boolean = false,
    ): File {
        require(sourceDurationMs > 0) { "The source track duration must be positive." }
        val settings = exportSettings.normalized(hasOpusEncoder())
        val profile = profileFor(settings.format)
        val exportStart = clipStartMs.coerceIn(0, sourceDurationMs - 1)
        val exportEnd = clipEndMs.coerceIn(exportStart + 1, sourceDurationMs)
        outputDirectory.mkdirs()
        val outputFile = File.createTempFile("ReVocal_AI_Composite_", "." + profile.extension, outputDirectory)
        val pitch = 2f.pow(pitchHalves.coerceIn(-24, 24) / 24f)
        val smartPitchActive = smartVocalPitch && pitchHalves != 0

        fun createItem(
            uri: Uri,
            sourceStartMs: Int,
            sourceEndMs: Int,
            mediaDurationMs: Int,
            gain: Float,
            isVocalStem: Boolean = false,
        ): EditedMediaItem {
            require(sourceEndMs > sourceStartMs)
            require(mediaDurationMs > 0 && sourceEndMs <= mediaDurationMs) {
                "AI composition clipping range exceeds its source media duration."
            }
            // setDurationUs describes the untrimmed input; clipping positions below
            // are offsets from the beginning of that same source file.
            val mediaDurationUs = mediaDurationMs.toLong() * 1_000L
            val mediaItem = MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(sourceStartMs.toLong())
                        .setEndPositionMs(sourceEndMs.toLong())
                        .build(),
                )
                .build()
            val gainProcessor = GainProcessor(
                DefaultGainProvider.Builder(gain.coerceIn(0f, 1f)).build(),
            )
            val processors = mutableListOf<AudioProcessor>()
            if (smartPitchActive && isVocalStem) {
                processors += VocalFormantPitchAudioProcessor(pitchHalves)
            }
            val channelMixingProcessor = createChannelMixingProcessor(settings.channelCount)
            val pitchProcessor = SonicAudioProcessor().apply {
                setSpeed(1f)
                setPitch(if (smartPitchActive && isVocalStem) 1f else pitch)
                setOutputSampleRateHz(settings.sampleRateHz)
            }
            processors += gainProcessor
            processors += channelMixingProcessor
            processors += pitchProcessor
            return EditedMediaItem.Builder(mediaItem)
                .setRemoveVideo(true)
                .setEffects(Effects(processors, emptyList()))
                .setDurationUs(mediaDurationUs)
                .build()
        }

        val ordered = processedSegments.sortedBy { it.rangeStartMs }
        var cursorMs = exportStart
        val musicItems = mutableListOf<EditedMediaItem>()
        val vocalsItems = mutableListOf<EditedMediaItem>()
        ordered.forEach { segment ->
            val start = maxOf(exportStart, segment.rangeStartMs)
            val end = minOf(exportEnd, segment.rangeEndMs)
            if (end <= start) return@forEach
            if (start < cursorMs) {
                throw IllegalArgumentException("AI processed intervals must not overlap.")
            }
            if (start > cursorMs) {
                musicItems += createItem(sourceUri, cursorMs, start, sourceDurationMs, 1f)
                vocalsItems += createItem(sourceUri, cursorMs, start, sourceDurationMs, 0f)
            }
            val localStart = start - segment.sourceStartMs
            val localEnd = end - segment.sourceStartMs
            val musicUri = Uri.fromFile(segment.files.music)
            val vocalsUri = Uri.fromFile(segment.files.vocals)
            musicItems += createItem(
                musicUri, localStart, localEnd,
                segment.sourceEndMs - segment.sourceStartMs, musicGain,
            )
            vocalsItems += createItem(
                vocalsUri, localStart, localEnd,
                segment.sourceEndMs - segment.sourceStartMs, vocalsGain,
                isVocalStem = true,
            )
            cursorMs = end
        }
        if (cursorMs < exportEnd) {
            musicItems += createItem(sourceUri, cursorMs, exportEnd, sourceDurationMs, 1f)
            vocalsItems += createItem(sourceUri, cursorMs, exportEnd, sourceDurationMs, 0f)
        }
        if (musicItems.isEmpty()) {
            musicItems += createItem(sourceUri, exportStart, exportEnd, sourceDurationMs, 1f)
            vocalsItems += createItem(sourceUri, exportStart, exportEnd, sourceDurationMs, 0f)
        }

        val composition = Composition.Builder(
            listOf(
                EditedMediaItemSequence.withAudioFrom(musicItems),
                EditedMediaItemSequence.withAudioFrom(vocalsItems),
            ),
        ).build()
        val encoderFactory = createEncoderFactory(context, profile, settings.bitrateKbps * 1_000)

        try {
            return suspendCancellableCoroutine { continuation ->
                val transformer = Transformer.Builder(context)
                    .setAudioMimeType(profile.audioMimeType)
                    .setEncoderFactory(encoderFactory)
                    .setMuxerFactory(profile.muxerFactory)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(
                            composition: Composition,
                            exportResult: ExportResult,
                        ) {
                            if (continuation.isActive) {
                                if (outputFile.isFile && outputFile.length() > MIN_AI_MIX_SIZE_BYTES) {
                                    continuation.resume(outputFile)
                                } else {
                                    continuation.resumeWithException(
                                        IllegalStateException("The composite AI export is empty."),
                                    )
                                }
                            } else {
                                outputFile.delete()
                            }
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(exportException)
                            }
                        }
                    })
                    .build()
                continuation.invokeOnCancellation {
                    runCatching { transformer.cancel() }
                    outputFile.delete()
                }
                transformer.start(composition, outputFile.absolutePath)
            }
        } catch (error: Exception) {
            outputFile.delete()
            throw error
        }
    }

    /**
     * Mixes the cached AI music and vocal stems into one M4A file.
     *
     * Each source remains a separate audio sequence for the duration of export.
     * Its gain matches the corresponding playback slider and pitch is applied equally
     * to both sequences, preserving their alignment in the final single-track file.
     */
    suspend fun exportAiMixToFile(
        context: Context,
        musicUri: Uri,
        vocalsUri: Uri,
        musicGain: Float,
        vocalsGain: Float,
        pitchHalves: Int,
        outputDirectory: File,
        clipStartMs: Int = 0,
        clipEndMs: Int? = null,
    ): File {
        outputDirectory.mkdirs()
        val outputFile = File.createTempFile(
            "ReVocal_AI_Mix_",
            ".m4a",
            outputDirectory,
        )

        fun createStem(uri: Uri, gain: Float): EditedMediaItem {
            val gainProcessor = GainProcessor(
                DefaultGainProvider.Builder(gain.coerceIn(0f, 1f)).build(),
            )
            val pitchProcessor = SonicAudioProcessor().apply {
                setSpeed(1f)
                setPitch(2f.pow(pitchHalves.coerceIn(-24, 24) / 24f))
            }
            val clippedSource = MediaItem.Builder()
                .setUri(uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clipStartMs.coerceAtLeast(0).toLong())
                        .apply {
                            clipEndMs?.takeIf { it > clipStartMs }?.let {
                                setEndPositionMs(it.toLong())
                            }
                        }
                        .build(),
                )
                .build()
            return EditedMediaItem.Builder(clippedSource)
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(gainProcessor, pitchProcessor), emptyList()))
                .build()
        }

        val composition = Composition.Builder(
            listOf(
                EditedMediaItemSequence.withAudioFrom(
                    listOf(createStem(musicUri, musicGain)),
                ),
                EditedMediaItemSequence.withAudioFrom(
                    listOf(createStem(vocalsUri, vocalsGain)),
                ),
            ),
        ).build()

        val encoderFactory = DefaultEncoderFactory.Builder(context)
            .setRequestedAudioEncoderSettings(
                AudioEncoderSettings.Builder()
                    .setBitrate(AI_MIX_BITRATE)
                    .build(),
            )
            .build()

        try {
            return suspendCancellableCoroutine { continuation ->
                val transformer = Transformer.Builder(context)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(encoderFactory)
                    .setMuxerFactory(DefaultMuxer.Factory())
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(
                            composition: Composition,
                            exportResult: ExportResult,
                        ) {
                            if (continuation.isActive) {
                                if (outputFile.isFile && outputFile.length() > MIN_AI_MIX_SIZE_BYTES) {
                                    continuation.resume(outputFile)
                                } else {
                                    continuation.resumeWithException(
                                        IllegalStateException("The mixed AI audio file is empty."),
                                    )
                                }
                            } else {
                                outputFile.delete()
                            }
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException,
                        ) {
                            if (continuation.isActive) {
                                continuation.resumeWithException(exportException)
                            }
                        }
                    })
                    .build()

                continuation.invokeOnCancellation {
                    runCatching { transformer.cancel() }
                    outputFile.delete()
                }
                transformer.start(composition, outputFile.absolutePath)
            }
        } catch (error: Exception) {
            outputFile.delete()
            throw error
        }
    }

    private fun readSourceBitrate(context: Context, uri: Uri): Int {
        val extractor = MediaExtractor()
        var bitrate = 0
        var durationUs = 0L
        var hasVideoTrack = false
        try {
            extractor.setDataSource(context, uri, null)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) hasVideoTrack = true
                if (mime.startsWith("audio/")) {
                    if (format.containsKey(MediaFormat.KEY_BIT_RATE)) bitrate = format.getInteger(MediaFormat.KEY_BIT_RATE)
                    if (format.containsKey(MediaFormat.KEY_DURATION)) durationUs = format.getLong(MediaFormat.KEY_DURATION)
                    break
                }
            }
        } catch (_: Exception) {
            // Fall back to the configured bitrate when source metadata is unavailable.
        } finally {
            runCatching { extractor.release() }
        }
        if (bitrate > 0) return bitrate
        if (!hasVideoTrack && durationUs > 0L) {
            val size = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull() ?: -1L
            if (size > 0L) {
                val estimate = (size * 8_000_000L / durationUs).coerceAtMost(Int.MAX_VALUE.toLong())
                if (estimate > 0L) return estimate.toInt()
            }
        }
        return 160_000
    }

    private fun profileFor(format: AudioExportFormat): ExportProfile = when (format) {
        AudioExportFormat.AAC_M4A -> ExportProfile(
            extension = format.extension,
            audioMimeType = MimeTypes.AUDIO_AAC,
            muxerFactory = DefaultMuxer.Factory(),
            minimumBitrate = 32_000,
            maximumBitrate = 320_000,
        )
        AudioExportFormat.OPUS_OGG -> ExportProfile(
            extension = format.extension,
            audioMimeType = MimeTypes.AUDIO_OPUS,
            muxerFactory = OggOpusMuxerFactory(),
            minimumBitrate = 24_000,
            maximumBitrate = 256_000,
        )
        AudioExportFormat.PCM_WAV -> ExportProfile(
            extension = format.extension,
            audioMimeType = MimeTypes.AUDIO_RAW,
            muxerFactory = WavMuxerFactory(),
            minimumBitrate = 32_000,
            maximumBitrate = 320_000,
        )
    }

    private fun createEncoderFactory(
        context: Context,
        profile: ExportProfile,
        bitrate: Int,
    ): DefaultEncoderFactory {
        val builder = DefaultEncoderFactory.Builder(context)
        if (profile.audioMimeType != MimeTypes.AUDIO_RAW) {
            builder.setRequestedAudioEncoderSettings(
                AudioEncoderSettings.Builder().setBitrate(bitrate).build(),
            )
        }
        return builder.build()
    }

    private fun createChannelMixingProcessor(outputChannels: Int): ChannelMixingAudioProcessor =
        ChannelMixingAudioProcessor().apply {
            // Register all standard channel layouts supported by Media3's channel mixer.
            for (inputChannels in 1..6) {
                putChannelMixingMatrix(
                    ChannelMixingMatrix.createForConstantPower(inputChannels, outputChannels),
                )
            }
        }

    private data class ExportProfile(
        val extension: String,
        val audioMimeType: String,
        val muxerFactory: Muxer.Factory,
        val minimumBitrate: Int,
        val maximumBitrate: Int,
    )

    private class WavMuxerFactory : Muxer.Factory {
        override fun create(path: String): Muxer =
            WavMuxer(
                FileOutputStreamSeekableMuxerOutput(FileOutputStream(path))
            )

        override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
            if (trackType == C.TRACK_TYPE_AUDIO) {
                ImmutableList.of(MimeTypes.AUDIO_RAW)
            } else {
                ImmutableList.of()
            }
    }

    private class OggOpusMuxerFactory : Muxer.Factory {
        override fun create(path: String): Muxer =
            OggMuxer.Builder(Channels.newChannel(FileOutputStream(path))).build()

        override fun getSupportedSampleMimeTypes(trackType: Int): ImmutableList<String> =
            if (trackType == C.TRACK_TYPE_AUDIO) {
                ImmutableList.of(MimeTypes.AUDIO_OPUS)
            } else {
                ImmutableList.of()
            }
    }

    private const val AI_MIX_BITRATE = 256_000
    private const val MIN_AI_MIX_SIZE_BYTES = 1_024L
}
