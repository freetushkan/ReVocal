package com.freetushkan.revocal.audio

import android.app.ActivityManager
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Properties
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext

/** Two synchronized, compressed outputs from one source-separation run. */
internal data class AiSeparationFiles(
    val music: File,
    val vocals: File,
)

/** A valid growing WAV snapshot that can be listened to while later windows are processed. */
internal data class AiSeparationPreview(
    val music: File,
    val vocals: File,
    val durationMs: Int,
)

/** Parameters for the app-level blocks passed to Sherpa-ONNX. */
@UnstableApi
internal data class AiSeparationSettings(
    val overlapSeconds: Float = AiVocalRemover.DEFAULT_OVERLAP_SECONDS,
    val windowSeconds: Int = AiVocalRemover.DEFAULT_WINDOW_SECONDS,
)

/** Elapsed processing time and throughput persisted with a completed AI profile. */
internal data class AiProcessingStats(
    val elapsedMs: Long,
    val speedFactor: Double,
)

/** A complete cached pair of stems, settings, and saved processing statistics. */
@UnstableApi
internal data class AiSeparationVariant(
    val settings: AiSeparationSettings,
    val files: AiSeparationFiles,
    val processingStats: AiProcessingStats? = null,
)

/**
 * Offline neural source separation. UVR-MDX-NET returns synchronized music and vocal
 * stems; both are retained as compact M4A files for independent playback mixing.
 */
@UnstableApi
internal object AiVocalRemover {
    const val MODEL_SIZE_BYTES = 66_762_795L

    fun isModelReady(context: Context): Boolean =
        UvrModelDownloader.isModelReady(context)

    fun requiresModelDownloadConfirmation(context: Context): Boolean =
        UvrModelDownloader.needsDownloadConfirmation(context)

    fun cancelModelDownload(context: Context) {
        UvrModelDownloader.cancelPendingDownload(context)
    }

    const val DEFAULT_OVERLAP_SECONDS = 0.25f
    const val MIN_OVERLAP_SECONDS = 0.25f
    const val MAX_OVERLAP_SECONDS = 5f
    const val MIN_WINDOW_SECONDS = 20

    private const val ARM64_DEFAULT_WINDOW_SECONDS = 60
    private const val ARM64_MAX_WINDOW_SECONDS = 60
    private const val ARMV7_DEFAULT_WINDOW_SECONDS = 20
    private const val ARMV7_MAX_WINDOW_SECONDS = 30

    val DEFAULT_WINDOW_SECONDS: Int
        get() = if (Process.is64Bit()) ARM64_DEFAULT_WINDOW_SECONDS else ARMV7_DEFAULT_WINDOW_SECONDS

    val MAX_WINDOW_SECONDS: Int
        get() = if (Process.is64Bit()) ARM64_MAX_WINDOW_SECONDS else ARMV7_MAX_WINDOW_SECONDS

    private const val LEGACY_PROFILE_WINDOW_SECONDS = 30
    private const val CRITICAL_AVAILABLE_RAM_BYTES = 512L * 1024L * 1024L
    private const val REDUCED_AVAILABLE_RAM_BYTES = 1_024L * 1024L * 1024L

    private data class AiThreadConfiguration(
        val count: Int,
        val availableRamBytes: Long?,
        val lowMemory: Boolean,
        val memoryThresholdBytes: Long?,
    )

    private fun selectThreadConfiguration(context: Context, cpuCount: Int): AiThreadConfiguration {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return AiThreadConfiguration(cpuCount, null, false, null)
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)

        val availableRam = memoryInfo.availMem.coerceAtLeast(0L)
        val memoryThreshold = memoryInfo.threshold.coerceAtLeast(0L)
        val criticalThreshold = maxOf(CRITICAL_AVAILABLE_RAM_BYTES, memoryThreshold)
        val reducedThreadsThreshold = maxOf(
            REDUCED_AVAILABLE_RAM_BYTES,
            memoryThreshold.coerceAtMost(Long.MAX_VALUE / 2L) * 2L,
        )
        val threads = when {
            memoryInfo.lowMemory || availableRam <= criticalThreshold -> 1
            availableRam <= reducedThreadsThreshold -> ((cpuCount + 1) / 2).coerceAtLeast(1)
            else -> cpuCount
        }
        return AiThreadConfiguration(
            count = threads,
            availableRamBytes = availableRam,
            lowMemory = memoryInfo.lowMemory,
            memoryThresholdBytes = memoryThreshold,
        )
    }

    private val LEGACY_PROFILE_OVERLAPS = floatArrayOf(        2f,
        1.6875f,
        1.375f,
        1.0625f,
        0.75f,
    )

    fun normalizeSettings(settings: AiSeparationSettings): AiSeparationSettings =
        AiSeparationSettings(
            overlapSeconds = (
                settings.overlapSeconds.coerceIn(MIN_OVERLAP_SECONDS, MAX_OVERLAP_SECONDS) * 1_000f
                ).roundToInt() / 1_000f,
            windowSeconds = (
                (settings.windowSeconds.coerceIn(MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS) / 5f)
                    .roundToInt() * 5
                ).coerceIn(MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS),
        )

    fun settingsKey(settings: AiSeparationSettings): String {
        val normalized = normalizeSettings(settings)
        val overlapMillis = (normalized.overlapSeconds * 1_000f).roundToInt()
        return "overlap-${overlapMillis}ms-window-${normalized.windowSeconds}s"
    }

    private fun sourceDigest(sourceUri: Uri): String =
        MessageDigest.getInstance("SHA-256")
            .digest(sourceUri.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun legacyProfileLevel(settings: AiSeparationSettings): Int? {
        if (settings.windowSeconds != LEGACY_PROFILE_WINDOW_SECONDS) return null
        return LEGACY_PROFILE_OVERLAPS.indices.firstOrNull { profile ->
            abs(LEGACY_PROFILE_OVERLAPS[profile] - settings.overlapSeconds) < 0.001f
        }
    }

    fun saveProcessingStats(
        context: Context,
        sourceUri: Uri,
        settings: AiSeparationSettings,
        elapsedMs: Long,
        sourceDurationMs: Int,
    ) {
        if (elapsedMs <= 0L || sourceDurationMs <= 0) return
        val musicFile = cachedOutputFile(context, sourceUri, normalizeSettings(settings))
        if (!musicFile.isFile) return

        val statsFile = processingStatsFile(musicFile)
        val pendingFile = File(statsFile.parentFile, statsFile.name + ".tmp")
        val properties = Properties().apply {
            setProperty("elapsedMs", elapsedMs.toString())
            setProperty("speedFactor", (sourceDurationMs.toDouble() / elapsedMs).toString())
        }
        runCatching {
            statsFile.parentFile?.mkdirs()
            pendingFile.outputStream().use { output ->
                properties.store(output, "ReVocal AI profile statistics")
            }
            if (!pendingFile.renameTo(statsFile)) {
                pendingFile.copyTo(statsFile, overwrite = true)
                pendingFile.delete()
            }
        }.onFailure {
            pendingFile.delete()
            Log.w(TAG, "Could not save processing statistics.", it)
        }
    }

    private fun readProcessingStats(musicFile: File): AiProcessingStats? {
        val statsFile = processingStatsFile(musicFile)
        if (!statsFile.isFile) return null
        return runCatching {
            val properties = Properties()
            statsFile.inputStream().use { input -> properties.load(input) }
            val elapsedMs = properties.getProperty("elapsedMs")?.toLongOrNull() ?: return null
            val speedFactor = properties.getProperty("speedFactor")?.toDoubleOrNull() ?: return null
            if (elapsedMs <= 0L || !speedFactor.isFinite() || speedFactor <= 0.0) {
                null
            } else {
                AiProcessingStats(elapsedMs, speedFactor)
            }
        }.getOrNull()
    }

    private fun processingStatsFile(musicFile: File): File =
        File(musicFile.parentFile, musicFile.nameWithoutExtension + ".stats.properties")

    fun findCachedOutputs(
        context: Context,
        sourceUri: Uri,
        settings: AiSeparationSettings,
    ): AiSeparationFiles? {
        val normalized = normalizeSettings(settings)
        val musicFile = cachedOutputFile(context, sourceUri, normalized)
        val vocalsFile = cachedVocalsOutputFile(context, sourceUri, normalized)
        val musicIsValid = runCatching { validatePlayableM4a(musicFile); true }.getOrDefault(false)
        val vocalsAreValid = runCatching { validatePlayableM4a(vocalsFile); true }.getOrDefault(false)

        // Ignore an interrupted or incomplete pair, without touching other settings.
        if (!musicIsValid || !vocalsAreValid) {
            musicFile.delete()
            vocalsFile.delete()
            processingStatsFile(musicFile).delete()
            return null
        }
        return AiSeparationFiles(musicFile, vocalsFile)
    }

    fun findCachedVariants(context: Context, sourceUri: Uri): List<AiSeparationVariant> {
        val digest = sourceDigest(sourceUri)
        val directory = File(context.noBackupFilesDir, "ai-separation")
        val filePattern = Regex(
            "^" + Regex.escape(digest) + "(?:-profile-(\\d+)|-o(\\d+)-w(\\d+))?\\.m4a$",
        )
        return directory.listFiles().orEmpty().mapNotNull { musicFile ->
            val match = filePattern.matchEntire(musicFile.name) ?: return@mapNotNull null
            val settings = when {
                match.groupValues[1].isNotEmpty() -> {
                    val profile = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                    AiSeparationSettings(
                        overlapSeconds = LEGACY_PROFILE_OVERLAPS.getOrNull(profile)
                            ?: return@mapNotNull null,
                        windowSeconds = LEGACY_PROFILE_WINDOW_SECONDS,
                    )
                }
                match.groupValues[2].isNotEmpty() && match.groupValues[3].isNotEmpty() -> {
                    val overlapMillis = match.groupValues[2].toIntOrNull()
                        ?: return@mapNotNull null
                    val windowSeconds = match.groupValues[3].toIntOrNull()
                        ?: return@mapNotNull null
                    AiSeparationSettings(overlapMillis / 1_000f, windowSeconds)
                }
                // The old unsuffixed cache was generated with the former 2s/30s defaults.
                else -> AiSeparationSettings(overlapSeconds = 2f, windowSeconds = LEGACY_PROFILE_WINDOW_SECONDS)
            }.let(::normalizeSettings)
            val vocalsFile = File(
                musicFile.parentFile,
                musicFile.nameWithoutExtension + "-vocals.m4a",
            )
            val validPair = musicFile.isFile && vocalsFile.isFile &&
                runCatching {
                    validatePlayableM4a(musicFile)
                    validatePlayableM4a(vocalsFile)
                    true
                }.getOrDefault(false)
            // A profile may be observed while its two final files are being published.
            // Never delete from a read-only scan; an incomplete pair is simply hidden.
            if (!validPair) return@mapNotNull null
            AiSeparationVariant(settings, AiSeparationFiles(musicFile, vocalsFile), readProcessingStats(musicFile))
        }.distinctBy { settingsKey(it.settings) }
            .sortedWith(
                compareBy<AiSeparationVariant> { it.settings.overlapSeconds }
                    .thenBy { it.settings.windowSeconds },
            )
    }

    private fun cachedVocalsOutputFile(
        context: Context,
        sourceUri: Uri,
        settings: AiSeparationSettings,
    ): File {
        val musicFile = cachedOutputFile(context, sourceUri, settings)
        return File(musicFile.parentFile, musicFile.nameWithoutExtension + "-vocals.m4a")
    }

    private fun cachedOutputFile(
        context: Context,
        sourceUri: Uri,
        settings: AiSeparationSettings,
    ): File {
        val normalized = normalizeSettings(settings)
        val digest = sourceDigest(sourceUri)
        val legacyLevel = legacyProfileLevel(normalized)
        val suffix = when (legacyLevel) {
            0 -> ""
            null -> "-o${(normalized.overlapSeconds * 1_000f).roundToInt()}-w${normalized.windowSeconds}"
            else -> "-profile-$legacyLevel"
        }
        return File(File(context.noBackupFilesDir, "ai-separation"), "$digest$suffix.m4a")
    }

    fun deleteCachedOutput(context: Context, sourceUri: Uri): Boolean {
        val digest = sourceDigest(sourceUri)
        val persistentFiles = File(context.noBackupFilesDir, "ai-separation")
            .listFiles()
            .orEmpty()
            .filter { it.name.startsWith(digest) }
        val temporaryFiles = File(context.cacheDir, "ai-separation")
            .listFiles()
            .orEmpty()
            .filter { it.name.startsWith(digest) }
        return (persistentFiles + temporaryFiles).distinct().all { !it.exists() || it.delete() }
    }

    fun deleteCachedVariant(
        context: Context,
        sourceUri: Uri,
        settings: AiSeparationSettings,
    ): Boolean {
        val normalized = normalizeSettings(settings)
        val musicFile = cachedOutputFile(context, sourceUri, normalized)
        val vocalsFile = cachedVocalsOutputFile(context, sourceUri, normalized)
        val musicWav = partialOutputFile(context, musicFile)
        val vocalsWav = partialOutputFile(context, vocalsFile)
        val statsFile = processingStatsFile(musicFile)
        return listOf(
            musicFile,
            vocalsFile,
            musicWav,
            vocalsWav,
            statsFile,
            File(statsFile.parentFile, statsFile.name + ".tmp"),
        ).distinct().all { !it.exists() || it.delete() }
    }

    // The large uncompressed PCM exists only as a temporary input to AAC encoding.
    private fun partialOutputFile(context: Context, finalFile: File): File =
        File(
            File(context.cacheDir, "ai-separation"),
            finalFile.nameWithoutExtension + ".wav",
        )

    private fun installTempFile(finalFile: File): File =
        File(finalFile.parentFile, finalFile.name + ".installing")

    suspend fun separate(
        context: Context,
        sourceUri: Uri,
        settings: AiSeparationSettings,
        onProgress: (Float) -> Unit,
        onDownloadProgress: suspend (Long, Long, Boolean) -> Unit = { _, _, _ -> },
        onPreviewAvailable: suspend (AiSeparationPreview) -> Unit = {},
        onThreadCountSelected: (Int) -> Unit = {},
    ): AiSeparationFiles = withContext(Dispatchers.IO) {
        val normalizedSettings = normalizeSettings(settings)
        val selectedOverlapSeconds = normalizedSettings.overlapSeconds
        findCachedOutputs(context, sourceUri, normalizedSettings)?.let { cached ->
            onDownloadProgress(MODEL_SIZE_BYTES, MODEL_SIZE_BYTES, false)
            onProgress(1f)
            return@withContext cached
        }

        val model = UvrModelDownloader.ensureModel(context, onDownloadProgress)
        onProgress(0f)

        File(context.noBackupFilesDir, "ai-separation").mkdirs()
        val musicFinalFile = cachedOutputFile(context, sourceUri, normalizedSettings)
        val vocalsFinalFile = cachedVocalsOutputFile(context, sourceUri, normalizedSettings)
        val musicWavFile = partialOutputFile(context, musicFinalFile).apply {
            parentFile?.mkdirs()
            delete()
        }
        val vocalsWavFile = partialOutputFile(context, vocalsFinalFile).apply {
            parentFile?.mkdirs()
            delete()
        }
        val musicInstallFile = installTempFile(musicFinalFile)
        val vocalsInstallFile = installTempFile(vocalsFinalFile)
        musicFinalFile.delete()
        vocalsFinalFile.delete()
        musicInstallFile.delete()
        vocalsInstallFile.delete()

        // Start with all CPUs Android makes available; reduce concurrency only when
        // the system reports critical or constrained free RAM.
        val availableProcessors = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val threadConfiguration = selectThreadConfiguration(context, availableProcessors)
        val threads = threadConfiguration.count
        val availableRamMb = threadConfiguration.availableRamBytes?.div(1024L * 1024L)
        val memoryThresholdMb = threadConfiguration.memoryThresholdBytes?.div(1024L * 1024L)
        onThreadCountSelected(threads)
        Log.i(
            TAG,
            "AI init: is64BitProcess=${Process.is64Bit()}, cpuCount=$availableProcessors, " +
                "availableRamMb=$availableRamMb, memoryThresholdMb=$memoryThresholdMb, " +
                "lowMemory=${threadConfiguration.lowMemory}, intraOpThreads=$threads; NNAPI preferred",
        )
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "ReVocal:AiSeparation",
        )
        wakeLock?.setReferenceCounted(false)
        wakeLock?.acquire(6L * 60L * 60L * 1000L)

        var engine = 0L
        var compressedMusicFile: File? = null
        var compressedVocalsFile: File? = null
        try {
            engine = UvrNative.create(
                modelPath = model.absolutePath,
                nativeLibraryDir = context.applicationInfo.nativeLibraryDir,
                numThreads = threads,
            )
            if (engine == 0L) {
                throw IllegalStateException("Could not initialize the AI separation engine.")
            }

            decodeAndSeparate(
                context = context,
                sourceUri = sourceUri,
                musicOutputFile = musicWavFile,
                vocalsOutputFile = vocalsWavFile,
                engine = engine,
                overlapSeconds = selectedOverlapSeconds,
                windowSeconds = normalizedSettings.windowSeconds,
                onProgress = onProgress,
                onPreviewAvailable = onPreviewAvailable,
            )
            if (!musicWavFile.exists() || musicWavFile.length() <= WAV_HEADER_SIZE ||
                !vocalsWavFile.exists() || vocalsWavFile.length() <= WAV_HEADER_SIZE
            ) {
                throw IllegalStateException("AI separation produced an empty music or vocal stem.")
            }
            validatePlayableWav(musicWavFile)
            validatePlayableWav(vocalsWavFile)
            onProgress(0.92f)

            // Encode one stem at a time; don't spawn parallel Transformer/codec work on-device.
            val encodedMusic = withContext(Dispatchers.Main) {
                AudioExporter.exportToFile(
                    context = context,
                    sourceUri = Uri.fromFile(musicWavFile),
                    inputName = "ReVocal_Music.m4a",
                    intensity = 0f,
                    pitchHalves = 0,
                    bitrateSourceUri = sourceUri,
                    preferredBitrate = AI_RESULT_BITRATE,
                )
            }
            compressedMusicFile = encodedMusic
            validatePlayableM4a(encodedMusic)
            // Keep the final cache path invisible until both stems are fully encoded.
            // The profile scanner treats a missing counterpart as an interrupted pair.
            encodedMusic.copyTo(musicInstallFile, overwrite = true)
            validatePlayableM4a(musicInstallFile)
            onProgress(0.96f)

            val encodedVocals = withContext(Dispatchers.Main) {
                AudioExporter.exportToFile(
                    context = context,
                    sourceUri = Uri.fromFile(vocalsWavFile),
                    inputName = "ReVocal_Vocals.m4a",
                    intensity = 0f,
                    pitchHalves = 0,
                    bitrateSourceUri = sourceUri,
                    preferredBitrate = AI_RESULT_BITRATE,
                )
            }
            compressedVocalsFile = encodedVocals
            validatePlayableM4a(encodedVocals)
            encodedVocals.copyTo(vocalsInstallFile, overwrite = true)
            validatePlayableM4a(vocalsInstallFile)
            onProgress(0.99f)

            // Publish only after both temporary outputs pass validation. Incomplete
            // pairs therefore never appear during the longer encoding phase.
            if (!musicInstallFile.renameTo(musicFinalFile)) {
                musicInstallFile.copyTo(musicFinalFile, overwrite = true)
                musicInstallFile.delete()
            }
            if (!vocalsInstallFile.renameTo(vocalsFinalFile)) {
                vocalsInstallFile.copyTo(vocalsFinalFile, overwrite = true)
                vocalsInstallFile.delete()
            }
            onProgress(1f)
            AiSeparationFiles(musicFinalFile, vocalsFinalFile)
        } catch (error: Exception) {
            musicWavFile.delete()
            vocalsWavFile.delete()
            musicInstallFile.delete()
            vocalsInstallFile.delete()
            musicFinalFile.delete()
            vocalsFinalFile.delete()
            throw error
        } finally {
            compressedMusicFile?.delete()
            compressedVocalsFile?.delete()
            musicWavFile.delete()
            vocalsWavFile.delete()
            musicInstallFile.delete()
            vocalsInstallFile.delete()
            if (engine != 0L) runCatching { UvrNative.destroy(engine) }
            if (wakeLock?.isHeld == true) {
                runCatching { wakeLock.release() }
            }
        }
    }

    /**
     * Verify the completed PCM container with Android's own demuxer before AAC
     * encoding. This turns malformed/empty output into a visible AI error.
     */
    private fun validatePlayableM4a(file: File) {
        if (!file.isFile || file.length() <= MIN_M4A_SIZE_BYTES) {
            throw IllegalStateException("The AAC encoder produced an empty M4A file.")
        }

        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var foundAudio = false
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/")) continue

                val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                    format.getLong(MediaFormat.KEY_DURATION)
                } else {
                    0L
                }
                if (sampleRate <= 0 || channels <= 0 || durationUs < 0L) {
                    throw IllegalStateException("The saved AAC audio has an invalid format.")
                }

                // A valid container header alone is not enough: verify that it has
                // at least one actual encoded audio packet that ExoPlayer can read.
                extractor.selectTrack(index)
                // getSampleSize() is API 28+, while the app still supports API 26.
                // readSampleData() is available on API 16+ and confirms a real AAC packet.
                val sampleBuffer = ByteBuffer.allocate(1024 * 1024)
                val sampleBytes = extractor.readSampleData(sampleBuffer, 0)
                if (extractor.sampleTrackIndex < 0 || sampleBytes <= 0) {
                    throw IllegalStateException("The saved M4A contains no playable audio samples.")
                }
                foundAudio = true
                break
            }
            if (!foundAudio) {
                throw IllegalStateException("Android could not find an audio track in the saved M4A.")
            }
        } catch (error: Exception) {
            if (error is IllegalStateException) throw error
            throw IllegalStateException(
                "Android could not open the saved AI M4A file: " +
                    (error.localizedMessage ?: error.javaClass.simpleName),
                error,
            )
        } finally {
            extractor.release()
        }
    }

    private fun validatePlayableWav(file: File) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var audioFormat: android.media.MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                val mime = candidate.getString(android.media.MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    audioFormat = candidate
                    break
                }
            }

            val format = audioFormat
                ?: throw IllegalStateException("Android could not read the generated AI audio file.")
            val sampleRate = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
            val channels = format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
            if (sampleRate <= 0 || channels <= 0) {
                throw IllegalStateException("The generated AI audio has an invalid PCM format.")
            }
        } catch (error: Exception) {
            if (error is IllegalStateException) throw error
            throw IllegalStateException(
                "Android could not open the generated AI WAV file: " +
                    (error.localizedMessage ?: error.javaClass.simpleName),
                error,
            )
        } finally {
            extractor.release()
        }
    }

    private suspend fun decodeAndSeparate(
        context: Context,
        sourceUri: Uri,
        musicOutputFile: File,
        vocalsOutputFile: File,
        engine: Long,
        overlapSeconds: Float,
        windowSeconds: Int,
        onProgress: (Float) -> Unit,
        onPreviewAvailable: suspend (AiSeparationPreview) -> Unit,
    ) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        val musicWriter = WavPcmWriter(musicOutputFile)
        val vocalsWriter = WavPcmWriter(vocalsOutputFile)
        var success = false

        try {
            extractor.setDataSource(context, sourceUri, null)
            var sourceFormat: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val candidate = extractor.getTrackFormat(index)
                val mime = candidate.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    extractor.selectTrack(index)
                    sourceFormat = candidate
                    break
                }
            }

            val format = sourceFormat
                ?: throw IllegalArgumentException("No audio track was found in the selected file.")
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: throw IllegalArgumentException("The selected audio format is unknown.")
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                format.getLong(MediaFormat.KEY_DURATION)
            } else {
                0L
            }

            val codec = MediaCodec.createDecoderByType(mime)
            decoder = codec
            codec.configure(format, null, null, 0)
            codec.start()

            var channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var chunkFrames = 0
            var overlapFrames = 0
            val buffer = StereoFloatBuffer()
            var hasWrittenChunk = false
            var processedInputFrames = 0L
            var inputDone = false
            var outputDone = false
            var idleLoops = 0
            var lastProgress = 0f
            val bufferInfo = MediaCodec.BufferInfo()

            suspend fun separateChunk(
                frameCount: Int,
                trimLeading: Boolean,
                trimTrailing: Boolean,
            ) {
                currentCoroutineContext().ensureActive()
                val left = buffer.leftCopy(frameCount)
                val right = buffer.rightCopy(frameCount)
                val inferenceStartedMs = SystemClock.elapsedRealtime()
                val chunkContext = currentCoroutineContext()
                val totalInputFrames = if (durationUs > 0L) {
                    durationUs * sampleRate / 1_000_000L
                } else {
                    0L
                }
                val processedBeforeChunk = processedInputFrames
                val separated = try {
                    UvrNative.process(engine, sampleRate, left, right) { modelProgress ->
                        if (totalInputFrames > 0L) {
                            val currentInputFrame = processedBeforeChunk +
                                (frameCount * modelProgress.coerceIn(0f, 1f)).toLong()
                            val overallProgress = 0.90f *
                                (currentInputFrame.toFloat() / totalInputFrames).coerceIn(0f, 1f)
                            onProgress(overallProgress)
                        }
                        !chunkContext.isActive
                    }
                } catch (error: Exception) {
                    if (!chunkContext.isActive) {
                        throw CancellationException("AI separation canceled by the user.").also {
                            it.initCause(error)
                        }
                    }
                    throw error
                }
                chunkContext.ensureActive()
                val inferenceElapsedMs = SystemClock.elapsedRealtime() - inferenceStartedMs
                val audioDurationMs = frameCount * 1_000L / sampleRate.coerceAtLeast(1)
                val realTimeFactorPercent = if (audioDurationMs > 0L) {
                    (inferenceElapsedMs * 100L / audioDurationMs).toInt()
                } else {
                    0
                }
                Log.i(
                    TAG,
                    "UVR inference: ${inferenceElapsedMs} ms for ${audioDurationMs} ms audio " +
                        "(RTF ${realTimeFactorPercent}%)",
                )

                val stemSize = separated.instrumentalLeft.size
                if (separated.sampleRate <= 0 ||
                    stemSize <= 0 ||
                    separated.instrumentalRight.size != stemSize ||
                    separated.vocalsLeft.size != stemSize ||
                    separated.vocalsRight.size != stemSize
                ) {
                    throw IllegalStateException("The AI model returned invalid or unsynchronized audio stems.")
                }

                val trim = (overlapSeconds * separated.sampleRate).roundToInt()
                val start = if (trimLeading) trim.coerceAtMost(stemSize) else 0
                val end = if (trimTrailing) {
                    (stemSize - trim).coerceAtLeast(start)
                } else {
                    stemSize
                }
                musicWriter.append(
                    separated.instrumentalLeft,
                    separated.instrumentalRight,
                    start,
                    end,
                    separated.sampleRate,
                )
                vocalsWriter.append(
                    separated.vocalsLeft,
                    separated.vocalsRight,
                    start,
                    end,
                    separated.sampleRate,
                )
                val previewDurationMs = minOf(
                    musicWriter.durationMs,
                    vocalsWriter.durationMs,
                )
                if (previewDurationMs > 0) {
                    onPreviewAvailable(
                        AiSeparationPreview(
                            music = musicOutputFile,
                            vocals = vocalsOutputFile,
                            durationMs = previewDurationMs,
                        ),
                    )
                }
            }

            while (!outputDone) {
                currentCoroutineContext().ensureActive()

                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                            ?: throw IllegalStateException("Decoder input buffer is unavailable.")
                        inputBuffer.clear()
                        val size = extractor.readSampleData(inputBuffer, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputDone = true
                        } else {
                            val presentationTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                            codec.queueInputBuffer(
                                inputIndex,
                                0,
                                size,
                                presentationTimeUs,
                                0,
                            )
                            extractor.advance()
                        }
                    }
                }

                when (val outputIndex = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)) {
                    MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        idleLoops++
                        if (idleLoops > MAX_IDLE_LOOPS) {
                            throw IllegalStateException("Audio decoding timed out.")
                        }
                    }

                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val decodedFormat = codec.outputFormat
                        channelCount = decodedFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        sampleRate = decodedFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        pcmEncoding = if (decodedFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            decodedFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        if (channelCount <= 0 || sampleRate <= 0) {
                            throw IllegalStateException("The decoder returned an unsupported audio format.")
                        }
                    }

                    else -> if (outputIndex >= 0) {
                        idleLoops = 0
                        if (bufferInfo.size > 0) {
                            val pcmBuffer = codec.getOutputBuffer(outputIndex)
                                ?: throw IllegalStateException("Decoded audio buffer is unavailable.")
                            val samples = decodeStereo(
                                pcmBuffer = pcmBuffer,
                                offset = bufferInfo.offset,
                                size = bufferInfo.size,
                                channelCount = channelCount,
                                encoding = pcmEncoding,
                            )
                            if (samples.first.isNotEmpty()) {
                                buffer.append(samples.first, samples.second)
                                if (chunkFrames == 0) {
                                    chunkFrames = sampleRate * windowSeconds
                                    overlapFrames = (sampleRate * overlapSeconds).roundToInt()
                                    if (chunkFrames <= overlapFrames * 2) {
                                        throw IllegalStateException("The decoded sample rate is too low.")
                                    }
                                }

                                // A little look-ahead lets adjacent blocks share context;
                                // trimming the overlapping edges avoids audible seams.
                                while (buffer.size >= chunkFrames + overlapFrames) {
                                    separateChunk(
                                        frameCount = chunkFrames,
                                        trimLeading = hasWrittenChunk,
                                        trimTrailing = true,
                                    )
                                    val step = chunkFrames - 2 * overlapFrames
                                    buffer.dropPrefix(step)
                                    hasWrittenChunk = true
                                    processedInputFrames += step
                                    val totalFrames = if (durationUs > 0L) {
                                        durationUs * sampleRate / 1_000_000L
                                    } else {
                                        0L
                                    }
                                    if (totalFrames > 0L) {
                                        val progress = 0.90f *
                                            (processedInputFrames.toFloat() / totalFrames).coerceIn(0f, 1f)
                                        if (progress - lastProgress >= 0.005f) {
                                            lastProgress = progress
                                            onProgress(progress.coerceAtMost(0.97f))
                                        }
                                    } else {
                                        onProgress((hasWrittenChunkCount(processedInputFrames, step) * 0.9f)
                                            .coerceAtMost(0.9f))
                                    }
                                }
                            }
                        }

                        codec.releaseOutputBuffer(outputIndex, false)
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            outputDone = true
                        }
                    }
                }
            }

            if (buffer.size > 0) {
                separateChunk(
                    frameCount = buffer.size,
                    trimLeading = hasWrittenChunk,
                    trimTrailing = false,
                )
            }
            musicWriter.finish(musicWriter.sampleRate.takeIf { it > 0 } ?: sampleRate)
            vocalsWriter.finish(vocalsWriter.sampleRate.takeIf { it > 0 } ?: sampleRate)
            success = true
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            extractor.release()
            musicWriter.close()
            vocalsWriter.close()
            if (!success) {
                musicOutputFile.delete()
                vocalsOutputFile.delete()
            }
        }
    }

    private fun hasWrittenChunkCount(processedFrames: Long, stepFrames: Int): Float =
        (processedFrames / stepFrames.coerceAtLeast(1)).toFloat().coerceIn(0f, 10f) / 10f

    private fun decodeStereo(
        pcmBuffer: ByteBuffer,
        offset: Int,
        size: Int,
        channelCount: Int,
        encoding: Int,
    ): Pair<FloatArray, FloatArray> {
        val bytesPerSample = when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> 2
            AudioFormat.ENCODING_PCM_FLOAT -> 4
            AudioFormat.ENCODING_PCM_8BIT -> 1
            else -> throw IllegalStateException("The decoder returned an unsupported PCM encoding.")
        }
        val frameSize = bytesPerSample * channelCount
        val frameCount = size / frameSize
        if (frameCount <= 0) return FloatArray(0) to FloatArray(0)

        val bytes = pcmBuffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        bytes.position(offset)
        bytes.limit(offset + size)
        val slice = bytes.slice().order(ByteOrder.LITTLE_ENDIAN)
        val left = FloatArray(frameCount)
        val right = FloatArray(frameCount)

        when (encoding) {
            AudioFormat.ENCODING_PCM_16BIT -> {
                val values = slice.asShortBuffer()
                repeat(frameCount) { frame ->
                    val base = frame * channelCount
                    val l = values.get(base).toFloat() / 32768f
                    val r = if (channelCount == 1) l else values.get(base + 1).toFloat() / 32768f
                    left[frame] = l
                    right[frame] = r
                }
            }

            AudioFormat.ENCODING_PCM_FLOAT -> {
                val values = slice.asFloatBuffer()
                repeat(frameCount) { frame ->
                    val base = frame * channelCount
                    val l = values.get(base).coerceIn(-1f, 1f)
                    val r = if (channelCount == 1) l else values.get(base + 1).coerceIn(-1f, 1f)
                    left[frame] = l
                    right[frame] = r
                }
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                repeat(frameCount) { frame ->
                    val base = frame * frameSize
                    val l = ((slice.get(base).toInt() and 0xFF) - 128) / 128f
                    val r = if (channelCount == 1) l else {
                        ((slice.get(base + 1).toInt() and 0xFF) - 128) / 128f
                    }
                    left[frame] = l
                    right[frame] = r
                }
            }
        }
        return left to right
    }

    private class StereoFloatBuffer {
        private var left = FloatArray(INITIAL_BUFFER_FRAMES)
        private var right = FloatArray(INITIAL_BUFFER_FRAMES)
        var size: Int = 0
            private set

        fun append(sourceLeft: FloatArray, sourceRight: FloatArray) {
            require(sourceLeft.size == sourceRight.size)
            val required = size + sourceLeft.size
            if (required > left.size) {
                var capacity = left.size
                while (capacity < required) capacity = (capacity * 2).coerceAtLeast(required)
                left = left.copyOf(capacity)
                right = right.copyOf(capacity)
            }
            sourceLeft.copyInto(left, size)
            sourceRight.copyInto(right, size)
            size = required
        }

        fun leftCopy(count: Int): FloatArray = left.copyOfRange(0, count)
        fun rightCopy(count: Int): FloatArray = right.copyOfRange(0, count)

        fun dropPrefix(count: Int) {
            val remove = count.coerceIn(0, size)
            val remaining = size - remove
            left.copyInto(left, 0, remove, size)
            right.copyInto(right, 0, remove, size)
            size = remaining
        }
    }

    private class WavPcmWriter(private val file: File) {
        private val output = RandomAccessFile(file, "rw")
        private var dataSize = 0L
        var sampleRate: Int = 0
            private set

        init {
            output.setLength(0)
            output.write(ByteArray(WAV_HEADER_SIZE))
            output.seek(WAV_HEADER_SIZE.toLong())
        }

        val durationMs: Int
            get() = if (sampleRate > 0) {
                (dataSize * 1_000L / (sampleRate.toLong() * 4L))
                    .coerceAtMost(Int.MAX_VALUE.toLong())
                    .toInt()
            } else {
                0
            }

        fun append(
            left: FloatArray,
            right: FloatArray,
            start: Int,
            end: Int,
            outputSampleRate: Int,
        ) {
            if (sampleRate == 0) {
                sampleRate = outputSampleRate
            } else if (sampleRate != outputSampleRate) {
                throw IllegalStateException("The AI model changed its output sample rate mid-track.")
            }
            val from = start.coerceIn(0, left.size)
            val to = end.coerceIn(from, left.size)
            if (to == from) return
            val bytes = ByteBuffer.allocate((to - from) * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (index in from until to) {
                val l = (left[index].coerceIn(-1f, 1f) * 32767f).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                val r = (right[index].coerceIn(-1f, 1f) * 32767f).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                bytes.putShort(l.toShort())
                bytes.putShort(r.toShort())
            }
            val chunk = bytes.array()
            output.write(chunk)
            dataSize += chunk.size
            if (dataSize > MAX_WAV_DATA_SIZE) {
                throw IllegalStateException("The processed file is too large for a WAV container.")
            }
            // Keep RIFF/data lengths current so Media3 can open this file as a finite preview.
            updateHeader()
        }

        fun finish(outputSampleRate: Int) {
            if (dataSize <= 0L || outputSampleRate <= 0) {
                throw IllegalStateException("The AI model produced no usable audio.")
            }
            sampleRate = outputSampleRate
            updateHeader()
        }

        private fun updateHeader() {
            if (sampleRate <= 0) return
            val appendPosition = output.filePointer
            output.seek(0)
            writeTag("RIFF")
            writeUInt32(36L + dataSize)
            writeTag("WAVE")
            writeTag("fmt ")
            writeUInt32(16)
            writeUInt16(1)
            writeUInt16(2)
            writeUInt32(sampleRate.toLong())
            writeUInt32(sampleRate.toLong() * 4L)
            writeUInt16(4)
            writeUInt16(16)
            writeTag("data")
            writeUInt32(dataSize)
            output.seek(appendPosition)
            output.fd.sync()
        }

        private fun writeTag(value: String) {
            output.write(value.toByteArray(Charsets.US_ASCII))
        }

        private fun writeUInt16(value: Int) {
            output.write(byteArrayOf(value.toByte(), (value ushr 8).toByte()))
        }

        private fun writeUInt32(value: Long) {
            output.write(
                byteArrayOf(
                    value.toByte(),
                    (value ushr 8).toByte(),
                    (value ushr 16).toByte(),
                    (value ushr 24).toByte(),
                ),
            )
        }

        fun close() {
            runCatching { output.close() }
        }
    }

    private const val TAG = "AiVocalRemover"
    private const val CODEC_TIMEOUT_US = 10_000L
    private const val MAX_IDLE_LOOPS = 20_000
    private const val INITIAL_BUFFER_FRAMES = 65_536
    private const val AI_RESULT_BITRATE = 256_000
    private const val MIN_M4A_SIZE_BYTES = 1_024L
    private const val WAV_HEADER_SIZE = 44
    private const val MAX_WAV_DATA_SIZE = 0xFFFF_FFFFL - 36L
}
