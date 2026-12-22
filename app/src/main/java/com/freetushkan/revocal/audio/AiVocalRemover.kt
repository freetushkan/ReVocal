package com.freetushkan.revocal.audio

import android.app.ActivityManager
import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.util.UnstableApi
import com.freetushkan.revocal.util.AppLogger
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Properties
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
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

/** A compressed segment preview that can be listened to while later windows are processed. */
internal data class AiSeparationPreview(
    val music: File,
    val vocals: File,
    val durationMs: Int,
    val startMs: Int = 0,
    val musicSegments: List<File> = listOf(music),
    val vocalsSegments: List<File> = listOf(vocals),
    val musicSegmentDurationsUs: List<Long> = emptyList(),
    val vocalsSegmentDurationsUs: List<Long> = emptyList(),
)

/** Parameters for fixed model windows and their overlap. */
@UnstableApi
internal data class AiSeparationSettings(
    val overlapSeconds: Float = AiVocalRemover.DEFAULT_OVERLAP_SECONDS,
    val windowSeconds: Int = AiVocalRemover.DEFAULT_WINDOW_SECONDS,
    /** 0 selects automatic thread configuration; positive values request a fixed count. */
    val threads: Int = AiVocalRemover.AUTO_THREAD_COUNT,
)

/** Elapsed processing time and throughput persisted with a completed AI profile. */
internal data class AiProcessingStats(
    val elapsedMs: Long,
    val speedFactor: Double,
    val sourceDurationMs: Int = 0,
)

/** One processed time slice, optionally clipped to a sub-range of its source result. */
@UnstableApi
internal data class AiProcessedSegment(
    val id: String,
    val files: AiSeparationFiles,
    val sourceStartMs: Int,
    val sourceEndMs: Int,
    val rangeStartMs: Int,
    val rangeEndMs: Int,
    val settings: AiSeparationSettings,
    val processingStats: AiProcessingStats? = null,
)

/** A complete cached pair of stems, settings, and saved processing statistics. */
@UnstableApi
internal data class AiSeparationVariant(
    val settings: AiSeparationSettings,
    val files: AiSeparationFiles,
    val processingStats: AiProcessingStats? = null,
    val id: String = files.music.nameWithoutExtension,
    val name: String = "Profile",
    val startMs: Int = 0,
    val endMs: Int = 0,
    val createdAt: Long = files.music.lastModified(),
    val processedSegments: List<AiProcessedSegment> = emptyList(),
    val isDraft: Boolean = false,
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

    // Android reports kernel-visible RAM, while phone specs advertise decimal GB
    // and reserve part of physical memory for hardware. This floor admits typical
    // 6 GB devices without treating Android's independent low-RAM flag as capacity.
    private const val MINIMUM_AI_TOTAL_RAM_BYTES = 5_400_000_000L

    fun isAvailableOnDevice(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return false
        val memoryInfo = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(memoryInfo)
        val available = memoryInfo.totalMem >= MINIMUM_AI_TOTAL_RAM_BYTES
        val totalRamGb = memoryInfo.totalMem.toDouble() / 1_000_000_000.0
        AppLogger.i(
            "AI",
            "AI tab memory check: totalMemBytes=${memoryInfo.totalMem} " +
                "totalMemGb=${"%.2f".format(java.util.Locale.US, totalRamGb)} " +
                "minimumBytes=$MINIMUM_AI_TOTAL_RAM_BYTES lowRamDevice=${manager.isLowRamDevice} " +
                "systemLowMemory=${memoryInfo.lowMemory} available=$available",
        )
        return available
    }

    const val DEFAULT_OVERLAP_SECONDS = 2f
    const val MIN_OVERLAP_SECONDS = 1f
    const val MAX_OVERLAP_SECONDS = 5f
    const val MODEL_WINDOW_SECONDS = 15
    const val MIN_WINDOW_SECONDS = MODEL_WINDOW_SECONDS
    const val DEFAULT_WINDOW_SECONDS = MODEL_WINDOW_SECONDS
    const val MAX_WINDOW_SECONDS = 60
    const val AUTO_THREAD_COUNT = 0
    const val MAX_MANUAL_THREAD_COUNT = 8

    private const val LAST_SETTINGS_PREFERENCES = "ai_extended_settings"
    private const val TWO_THREAD_AVAILABLE_RAM_BYTES = 3L * 1024L * 1024L * 1024L

    private const val LEGACY_PROFILE_WINDOW_SECONDS = 30
    private const val CRITICAL_AVAILABLE_RAM_BYTES = 512L * 1024L * 1024L

    private data class AiThreadConfiguration(
        val count: Int,
        val availableRamBytes: Long?,
        val lowMemory: Boolean,
        val memoryThresholdBytes: Long?,
    )

    private fun selectThreadConfiguration(
        context: Context,
        cpuCount: Int,
        requestedThreads: Int,
    ): AiThreadConfiguration {
        val fallbackThreads = if (requestedThreads > AUTO_THREAD_COUNT) {
            requestedThreads.coerceIn(1, minOf(cpuCount, MAX_MANUAL_THREAD_COUNT))
        } else {
            minOf(cpuCount, 2).coerceAtLeast(1)
        }
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return AiThreadConfiguration(fallbackThreads, null, false, null)
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)

        val availableRam = memoryInfo.availMem.coerceAtLeast(0L)
        val memoryThreshold = memoryInfo.threshold.coerceAtLeast(0L)
        val criticalThreshold = maxOf(CRITICAL_AVAILABLE_RAM_BYTES, memoryThreshold)
        val reducedThreadsThreshold = maxOf(
            TWO_THREAD_AVAILABLE_RAM_BYTES,
            memoryThreshold.coerceAtMost(Long.MAX_VALUE / 2L) * 2L,
        )
        val lowMemory = activityManager.isLowRamDevice || memoryInfo.lowMemory ||
            availableRam <= criticalThreshold
        val automaticThreads = when {
            availableRam <= reducedThreadsThreshold -> minOf(2, cpuCount).coerceAtLeast(1)
            // Four workers are used only when there is a larger free-memory reserve.
            else -> minOf(cpuCount, 4)
        }
        // Android's critical-memory signal always wins; otherwise honor an explicit selection.
        val threads = when {
            lowMemory -> 1
            requestedThreads > AUTO_THREAD_COUNT ->
                requestedThreads.coerceIn(1, minOf(cpuCount, MAX_MANUAL_THREAD_COUNT))
            else -> automaticThreads
        }
        return AiThreadConfiguration(
            count = threads,
            availableRamBytes = availableRam,
            lowMemory = lowMemory,
            memoryThresholdBytes = memoryThreshold,
        )
    }

    private fun memorySnapshot(context: Context): String {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val systemMemory = ActivityManager.MemoryInfo()
        if (activityManager != null) activityManager.getMemoryInfo(systemMemory)

        val processMemory = Debug.MemoryInfo()
        val pssMb = runCatching {
            Debug.getMemoryInfo(processMemory)
            processMemory.totalPss.toLong() / 1024L
        }.getOrNull()
        val rssMb = runCatching {
            File("/proc/self/status").useLines { lines ->
                lines.firstOrNull { it.startsWith("VmRSS:") }
                    ?.substringAfter(':')
                    ?.trim()
                    ?.substringBefore(' ')
                    ?.toLongOrNull()
                    ?.div(1024L)
            }
        }.getOrNull()

        return "totalRamMb=${systemMemory.totalMem / (1024L * 1024L)} " +
            "availableRamMb=${systemMemory.availMem / (1024L * 1024L)} " +
            "systemLowMemory=${systemMemory.lowMemory} " +
            "processPssMb=$pssMb processRssMb=$rssMb"
    }

    private val LEGACY_PROFILE_OVERLAPS = floatArrayOf(        2f,
        1.6875f,
        1.375f,
        1.0625f,
        0.75f,
    )

    fun normalizeSettings(settings: AiSeparationSettings): AiSeparationSettings =
        AiSeparationSettings(
            // Legacy saved profiles may contain values below the current UI minimum.
            // Normalize them at the shared boundary so loading or selecting an old result
            // cannot reintroduce a setting that current controls no longer permit.
            overlapSeconds = (
                settings.overlapSeconds.coerceIn(MIN_OVERLAP_SECONDS, MAX_OVERLAP_SECONDS) * 1_000f
                ).roundToInt() / 1_000f,
            windowSeconds = (
                (settings.windowSeconds.coerceIn(MODEL_WINDOW_SECONDS, MAX_WINDOW_SECONDS) / 5f)
                    .roundToInt() * 5
                ).coerceIn(MODEL_WINDOW_SECONDS, MAX_WINDOW_SECONDS),
            threads = settings.threads.coerceIn(AUTO_THREAD_COUNT, MAX_MANUAL_THREAD_COUNT),
        )

    fun loadLastSettings(context: Context): AiSeparationSettings {
        val preferences = context.getSharedPreferences(LAST_SETTINGS_PREFERENCES, Context.MODE_PRIVATE)
        return normalizeSettings(
            AiSeparationSettings(
                overlapSeconds = preferences.getFloat("overlapSeconds", DEFAULT_OVERLAP_SECONDS),
                windowSeconds = preferences.getInt("windowSeconds", DEFAULT_WINDOW_SECONDS),
                threads = preferences.getInt("threads", AUTO_THREAD_COUNT),
            ),
        )
    }

    fun saveLastSettings(context: Context, settings: AiSeparationSettings) {
        val normalized = normalizeSettings(settings)
        context.getSharedPreferences(LAST_SETTINGS_PREFERENCES, Context.MODE_PRIVATE)
            .edit()
            .putFloat("overlapSeconds", normalized.overlapSeconds)
            .putInt("windowSeconds", normalized.windowSeconds)
            .putInt("threads", normalized.threads)
            .apply()
    }

    @Suppress("UNUSED_PARAMETER")
    fun settingsForDevice(context: Context, settings: AiSeparationSettings): AiSeparationSettings {
        val normalized = normalizeSettings(settings)
        val cpuCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val configuredThreads = normalized.threads.takeIf { it > AUTO_THREAD_COUNT }
            ?.coerceAtMost(minOf(cpuCount, MAX_MANUAL_THREAD_COUNT))
            ?: AUTO_THREAD_COUNT
        return normalized.copy(
            overlapSeconds = normalized.overlapSeconds.coerceAtLeast(MIN_OVERLAP_SECONDS),
            windowSeconds = MODEL_WINDOW_SECONDS,
            threads = configuredThreads,
        )
    }

    fun settingsKey(settings: AiSeparationSettings): String {
        val normalized = normalizeSettings(settings)
        val overlapMillis = (normalized.overlapSeconds * 1_000f).roundToInt()
        return "overlap-${overlapMillis}ms-window-${normalized.windowSeconds}s-threads-${normalized.threads}"
    }

    private fun sourceDigest(sourceUri: Uri): String =
        MessageDigest.getInstance("SHA-256")
            .digest(sourceUri.toString().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun legacyProfileLevel(settings: AiSeparationSettings): Int? {
        if (settings.threads != AUTO_THREAD_COUNT) return null
        if (settings.windowSeconds != LEGACY_PROFILE_WINDOW_SECONDS) return null
        return LEGACY_PROFILE_OVERLAPS.indices.firstOrNull { profile ->
            abs(LEGACY_PROFILE_OVERLAPS[profile] - settings.overlapSeconds) < 0.001f
        }
    }

    fun saveProcessingStats(
        context: Context,
        sourceUri: Uri,
        profileId: String,
        elapsedMs: Long,
        sourceDurationMs: Int,
    ) {
        if (elapsedMs <= 0L || sourceDurationMs <= 0) return
        val musicFile = profileOutputFile(context, sourceUri, profileId)
        if (!musicFile.isFile) return

        val statsFile = processingStatsFile(musicFile)
        val pendingFile = File(statsFile.parentFile, statsFile.name + ".tmp")
        val properties = Properties().apply {
            setProperty("elapsedMs", elapsedMs.toString())
            setProperty("sourceDurationMs", sourceDurationMs.toString())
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
            val sourceDurationMs = properties.getProperty("sourceDurationMs")?.toIntOrNull() ?: 0
            if (elapsedMs <= 0L || !speedFactor.isFinite() || speedFactor <= 0.0) {
                null
            } else {
                AiProcessingStats(elapsedMs, speedFactor, sourceDurationMs)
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
        val newPattern = Regex("^" + Regex.escape(digest) + "-run-([a-fA-F0-9-]+)\\.m4a$")
        val legacyPattern = Regex(
            "^" + Regex.escape(digest) +
                "(?:-profile-(\\d+)|-o(\\d+)-w(\\d+)(?:-t(\\d+))?)?\\.m4a$",
        )
        val candidates = directory.listFiles().orEmpty().mapNotNull { musicFile ->
            val newMatch = newPattern.matchEntire(musicFile.name)
            val legacyMatch = legacyPattern.matchEntire(musicFile.name)
            if (newMatch == null && legacyMatch == null) return@mapNotNull null

            val vocalsFile = File(musicFile.parentFile, musicFile.nameWithoutExtension + "-vocals.m4a")
            val validPair = musicFile.isFile && vocalsFile.isFile &&
                runCatching {
                    validatePlayableM4a(musicFile)
                    validatePlayableM4a(vocalsFile)
                    true
                }.getOrDefault(false)
            if (!validPair) return@mapNotNull null

            if (newMatch != null) {
                val id = newMatch.groupValues[1]
                val properties = readProfileProperties(musicFile)
                val overlap = properties.getProperty("overlapSeconds")?.toFloatOrNull()
                    ?: return@mapNotNull null
                val window = properties.getProperty("windowSeconds")?.toIntOrNull()
                    ?: return@mapNotNull null
                val threads = properties.getProperty("threads")?.toIntOrNull() ?: AUTO_THREAD_COUNT
                val startMs = properties.getProperty("startMs")?.toIntOrNull() ?: 0
                val endMs = properties.getProperty("endMs")?.toIntOrNull()
                    ?: (startMs + musicDurationMs(musicFile))
                val createdAt = properties.getProperty("createdAt")?.toLongOrNull() ?: musicFile.lastModified()
                val name = properties.getProperty("name")?.takeIf { it.isNotBlank() } ?: "Profile"
                val defaultSettings = normalizeSettings(AiSeparationSettings(overlap, window, threads))
                val segmentCount = properties.getProperty("segmentCount")?.toIntOrNull()?.coerceIn(1, 200) ?: 0
                val segments = mutableListOf<AiProcessedSegment>()
                if (segmentCount > 0) {
                    for (index in 0 until segmentCount) {
                        val segmentId = properties.getProperty("segment.$index.id") ?: return@mapNotNull null
                        val sourceStart = properties.getProperty("segment.$index.sourceStartMs")?.toIntOrNull()
                            ?: return@mapNotNull null
                        val sourceEnd = properties.getProperty("segment.$index.sourceEndMs")?.toIntOrNull()
                            ?: return@mapNotNull null
                        val rangeStart = properties.getProperty("segment.$index.rangeStartMs")?.toIntOrNull() ?: sourceStart
                        val rangeEnd = properties.getProperty("segment.$index.rangeEndMs")?.toIntOrNull() ?: sourceEnd
                        if (sourceEnd <= sourceStart || rangeStart < sourceStart || rangeEnd > sourceEnd || rangeEnd <= rangeStart) {
                            return@mapNotNull null
                        }
                        val segmentMusic = resolveProfileMusicFile(context, sourceUri, segmentId)
                            ?: return@mapNotNull null
                        val segmentVocals = File(segmentMusic.parentFile, segmentMusic.nameWithoutExtension + "-vocals.m4a")
                        if (!segmentMusic.isFile || !segmentVocals.isFile) return@mapNotNull null
                        runCatching { validatePlayableM4a(segmentMusic); validatePlayableM4a(segmentVocals) }
                            .getOrElse { return@mapNotNull null }
                        val segmentProperties = readProfileProperties(segmentMusic)
                        val segmentSettings = normalizeSettings(
                            AiSeparationSettings(
                                overlapSeconds = segmentProperties.getProperty("overlapSeconds")?.toFloatOrNull() ?: overlap,
                                windowSeconds = segmentProperties.getProperty("windowSeconds")?.toIntOrNull() ?: window,
                                threads = segmentProperties.getProperty("threads")?.toIntOrNull() ?: threads,
                            ),
                        )
                        segments += AiProcessedSegment(
                            id = segmentId,
                            files = AiSeparationFiles(segmentMusic, segmentVocals),
                            sourceStartMs = sourceStart,
                            sourceEndMs = sourceEnd,
                            rangeStartMs = rangeStart,
                            rangeEndMs = rangeEnd,
                            settings = segmentSettings,
                            processingStats = readProcessingStats(segmentMusic),
                        )
                    }
                } else {
                    val safeEnd = endMs.coerceAtLeast(startMs + 1)
                    segments += AiProcessedSegment(
                        id = id,
                        files = AiSeparationFiles(musicFile, vocalsFile),
                        sourceStartMs = startMs,
                        sourceEndMs = safeEnd,
                        rangeStartMs = startMs,
                        rangeEndMs = safeEnd,
                        settings = defaultSettings,
                        processingStats = readProcessingStats(musicFile),
                    )
                }
                if (segments.isEmpty()) return@mapNotNull null
                val uniqueSegments = segments.distinctBy { it.id }
                val elapsedMs = uniqueSegments.sumOf { it.processingStats?.elapsedMs ?: 0L }
                val processedDurationMs = uniqueSegments.sumOf {
                    (it.processingStats?.sourceDurationMs?.takeIf { duration -> duration > 0 }
                        ?: (it.sourceEndMs - it.sourceStartMs).coerceAtLeast(0)).toLong()
                }
                val aggregateStats = if (elapsedMs > 0L && processedDurationMs > 0L) {
                    AiProcessingStats(
                        elapsedMs = elapsedMs,
                        speedFactor = processedDurationMs.toDouble() / elapsedMs.toDouble(),
                        sourceDurationMs = processedDurationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                    )
                } else null
                AiSeparationVariant(
                    settings = segments.last().settings,
                    files = AiSeparationFiles(musicFile, vocalsFile),
                    processingStats = aggregateStats,
                    id = id,
                    name = name,
                    startMs = segments.minOf { it.rangeStartMs },
                    endMs = segments.maxOf { it.rangeEndMs },
                    createdAt = createdAt,
                    processedSegments = segments.sortedBy { it.rangeStartMs },
                )
            } else {
                val match = legacyMatch!!
                val legacyProperties = readProfileProperties(musicFile)
                val legacyThreads = legacyProperties.getProperty("threads")?.toIntOrNull()
                    ?: match.groupValues.getOrNull(4)?.toIntOrNull() ?: AUTO_THREAD_COUNT
                val settings = when {
                    match.groupValues[1].isNotEmpty() -> {
                        val profile = match.groupValues[1].toIntOrNull() ?: return@mapNotNull null
                        AiSeparationSettings(
                            overlapSeconds = LEGACY_PROFILE_OVERLAPS.getOrNull(profile) ?: return@mapNotNull null,
                            windowSeconds = LEGACY_PROFILE_WINDOW_SECONDS,
                            threads = legacyThreads,
                        )
                    }
                    match.groupValues[2].isNotEmpty() && match.groupValues[3].isNotEmpty() -> {
                        val overlapMillis = match.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                        val windowSeconds = match.groupValues[3].toIntOrNull() ?: return@mapNotNull null
                        AiSeparationSettings(overlapMillis / 1_000f, windowSeconds, legacyThreads)
                    }
                    else -> AiSeparationSettings(2f, LEGACY_PROFILE_WINDOW_SECONDS, legacyThreads)
                }.let(::normalizeSettings)
                val startMs = legacyProperties.getProperty("startMs")?.toIntOrNull() ?: 0
                val endMs = (legacyProperties.getProperty("endMs")?.toIntOrNull() ?:
                    (startMs + musicDurationMs(musicFile))).coerceAtLeast(startMs + 1)
                val files = AiSeparationFiles(musicFile, vocalsFile)
                val id = musicFile.nameWithoutExtension
                val stats = readProcessingStats(musicFile)
                AiSeparationVariant(
                    settings = settings,
                    files = files,
                    processingStats = stats,
                    id = id,
                    name = legacyProperties.getProperty("name")?.takeIf { it.isNotBlank() }
                        ?: "Legacy · " + settingsKey(settings),
                    startMs = startMs,
                    endMs = endMs,
                    createdAt = musicFile.lastModified(),
                    processedSegments = listOf(
                        AiProcessedSegment(
                            id = id, files = files, sourceStartMs = startMs, sourceEndMs = endMs,
                            rangeStartMs = startMs, rangeEndMs = endMs, settings = settings, processingStats = stats,
                        ),
                    ),
                )
            }
        }
        val compositeRootIds = candidates.filter { variant ->
            readProfileProperties(variant.files.music).getProperty("segmentCount")?.toIntOrNull()?.let { it > 0 } == true
        }.map { it.id }.toSet()
        val referencedIds = candidates.filter { it.id in compositeRootIds }
            .flatMap { it.processedSegments.map(AiProcessedSegment::id) }.toSet()
        val hiddenIds = referencedIds - compositeRootIds
        return candidates.filterNot { it.id in hiddenIds }.distinctBy { it.id }.sortedByDescending { it.createdAt }
    }
    private fun resolveProfileMusicFile(
        context: Context,
        sourceUri: Uri,
        profileId: String,
    ): File? {
        if (profileId.matches(Regex("[a-fA-F0-9-]{8,64}"))) {
            return profileOutputFile(context, sourceUri, profileId)
        }
        val digest = sourceDigest(sourceUri)
        if (!profileId.startsWith(digest + "-")) return null
        val directory = File(context.noBackupFilesDir, "ai-separation").canonicalFile
        val candidate = File(directory, "$profileId.m4a").canonicalFile
        return candidate.takeIf { it.parentFile == directory && it.isFile }
    }

    fun overlayProcessedSegments(
        existing: List<AiProcessedSegment>,
        added: List<AiProcessedSegment>,
    ): List<AiProcessedSegment> {
        var result = existing
        added.sortedBy { it.rangeStartMs }.forEach { incoming ->
            val next = mutableListOf<AiProcessedSegment>()
            result.forEach { current ->
                if (current.rangeEndMs <= incoming.rangeStartMs ||
                    current.rangeStartMs >= incoming.rangeEndMs
                ) {
                    next += current
                } else {
                    if (current.rangeStartMs < incoming.rangeStartMs) {
                        next += current.copy(rangeEndMs = incoming.rangeStartMs)
                    }
                    if (current.rangeEndMs > incoming.rangeEndMs) {
                        next += current.copy(rangeStartMs = incoming.rangeEndMs)
                    }
                }
            }
            next += incoming
            result = next.sortedBy { it.rangeStartMs }
        }
        return result.filter { it.rangeEndMs > it.rangeStartMs }
    }

    /**
     * Makes persisted/preview intervals safe for the current source track.
     * Invalid files and empty/out-of-track ranges are discarded, ranges are clipped
     * to their source slices, and overlaps are resolved deterministically.
     */
    fun normalizeProcessedSegments(
        segments: List<AiProcessedSegment>,
        sourceDurationMs: Int,
    ): List<AiProcessedSegment> {
        if (sourceDurationMs <= 0) return emptyList()

        val candidates = segments.mapNotNull { segment ->
            if (!segment.files.music.isFile || segment.files.music.length() <= 0L ||
                !segment.files.vocals.isFile || segment.files.vocals.length() <= 0L
            ) {
                return@mapNotNull null
            }

            val sourceStart = segment.sourceStartMs.coerceAtLeast(0)
            val sourceEnd = segment.sourceEndMs.coerceAtMost(sourceDurationMs)
            if (sourceEnd <= sourceStart) return@mapNotNull null

            val rangeStart = maxOf(segment.rangeStartMs, sourceStart)
            val rangeEnd = minOf(segment.rangeEndMs, sourceEnd)
            if (rangeEnd <= rangeStart) return@mapNotNull null

            segment.copy(
                sourceStartMs = sourceStart,
                sourceEndMs = sourceEnd,
                rangeStartMs = rangeStart,
                rangeEndMs = rangeEnd,
            )
        }.sortedWith(
            compareBy<AiProcessedSegment> { it.rangeStartMs }.thenBy { it.rangeEndMs },
        )

        var normalized = emptyList<AiProcessedSegment>()
        candidates.forEach { candidate ->
            normalized = overlayProcessedSegments(normalized, listOf(candidate))
        }
        return normalized
    }

    fun appendCachedVariant(
        context: Context,
        sourceUri: Uri,
        baseProfileId: String,
        addedProfileId: String,
    ): Boolean {
        if (baseProfileId == addedProfileId) return false
        val variants = findCachedVariants(context, sourceUri)
        val base = variants.firstOrNull { it.id == baseProfileId } ?: return false
        val added = variants.firstOrNull { it.id == addedProfileId } ?: return false
        if (added.processedSegments.isEmpty()) return false
        val merged = overlayProcessedSegments(base.processedSegments, added.processedSegments)
        if (merged.isEmpty()) return false

        val properties = readProfileProperties(base.files.music)
        properties.stringPropertyNames()
            .filter { it.startsWith("segment.") }
            .forEach(properties::remove)
        properties.setProperty("segmentCount", merged.size.toString())
        val latestSettings = merged.last().settings
        properties.setProperty("overlapSeconds", latestSettings.overlapSeconds.toString())
        properties.setProperty("windowSeconds", latestSettings.windowSeconds.toString())
        properties.setProperty("threads", latestSettings.threads.toString())
        merged.forEachIndexed { index, segment ->
            properties.setProperty("segment.$index.id", segment.id)
            properties.setProperty("segment.$index.sourceStartMs", segment.sourceStartMs.toString())
            properties.setProperty("segment.$index.sourceEndMs", segment.sourceEndMs.toString())
            properties.setProperty("segment.$index.rangeStartMs", segment.rangeStartMs.toString())
            properties.setProperty("segment.$index.rangeEndMs", segment.rangeEndMs.toString())
        }
        properties.setProperty("startMs", merged.minOf { it.rangeStartMs }.toString())
        properties.setProperty("endMs", merged.maxOf { it.rangeEndMs }.toString())
        properties.setProperty("createdAt", System.currentTimeMillis().toString())
        return writeProfileProperties(base.files.music, properties)
    }

    /**
     * Persists an edited set of processed intervals for a saved result. Passing an
     * empty list removes the now-empty composite result and its unshared stem files.
     */
    fun updateCachedVariantSegments(
        context: Context,
        sourceUri: Uri,
        profileId: String,
        processedSegments: List<AiProcessedSegment>,
    ): Boolean {
        val variant = findCachedVariants(context, sourceUri).firstOrNull { it.id == profileId }
            ?: return false
        if (processedSegments.isEmpty()) {
            return deleteCachedVariant(context, sourceUri, variant)
        }

        val ordered = processedSegments.sortedBy { it.rangeStartMs }
        var previousEnd = -1
        ordered.forEach { segment ->
            if (segment.sourceEndMs <= segment.sourceStartMs ||
                segment.rangeStartMs < segment.sourceStartMs ||
                segment.rangeEndMs > segment.sourceEndMs ||
                segment.rangeEndMs <= segment.rangeStartMs ||
                segment.rangeStartMs < previousEnd ||
                !segment.files.music.isFile || segment.files.music.length() <= 0L ||
                !segment.files.vocals.isFile || segment.files.vocals.length() <= 0L
            ) {
                return false
            }
            previousEnd = segment.rangeEndMs
        }

        val properties = readProfileProperties(variant.files.music)
        properties.stringPropertyNames()
            .filter { it.startsWith("segment.") }
            .forEach(properties::remove)
        properties.setProperty("segmentCount", ordered.size.toString())
        val latestSettings = ordered.last().settings
        properties.setProperty("overlapSeconds", latestSettings.overlapSeconds.toString())
        properties.setProperty("windowSeconds", latestSettings.windowSeconds.toString())
        properties.setProperty("threads", latestSettings.threads.toString())
        ordered.forEachIndexed { index, segment ->
            properties.setProperty("segment.$index.id", segment.id)
            properties.setProperty("segment.$index.sourceStartMs", segment.sourceStartMs.toString())
            properties.setProperty("segment.$index.sourceEndMs", segment.sourceEndMs.toString())
            properties.setProperty("segment.$index.rangeStartMs", segment.rangeStartMs.toString())
            properties.setProperty("segment.$index.rangeEndMs", segment.rangeEndMs.toString())
        }
        properties.setProperty("startMs", ordered.minOf { it.rangeStartMs }.toString())
        properties.setProperty("endMs", ordered.maxOf { it.rangeEndMs }.toString())
        return writeProfileProperties(variant.files.music, properties)
    }

    private fun writeProfileProperties(musicFile: File, properties: Properties): Boolean {
        val metadata = profileMetadataFile(musicFile)
        val pending = File(metadata.parentFile, metadata.name + ".tmp")
        return runCatching {
            metadata.parentFile?.mkdirs()
            pending.outputStream().use { properties.store(it, "ReVocal AI profile") }
            if (!pending.renameTo(metadata)) {
                pending.copyTo(metadata, overwrite = true)
                pending.delete()
            }
            true
        }.getOrElse {
            pending.delete()
            Log.w(TAG, "Could not write AI profile metadata.", it)
            false
        }
    }

    private fun mediaDurationUs(file: File): Long {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).firstNotNullOfOrNull { index ->
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: return@firstNotNullOfOrNull null
                if (!mime.startsWith("audio/") || !format.containsKey(MediaFormat.KEY_DURATION)) {
                    return@firstNotNullOfOrNull null
                }
                format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0L }
            } ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            extractor.release()
        }
    }

    private fun musicDurationMs(file: File): Int =
        (mediaDurationUs(file) / 1_000L)
            .coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()

    private fun profileMetadataFile(musicFile: File): File =
        File(musicFile.parentFile, musicFile.nameWithoutExtension + ".profile.properties")

    private fun readProfileProperties(musicFile: File): Properties =
        Properties().also { properties ->
            runCatching {
                profileMetadataFile(musicFile).inputStream().use { input ->
                    properties.load(input)
                }
            }
        }

    private fun profileOutputFile(context: Context, sourceUri: Uri, profileId: String): File {
        require(profileId.matches(Regex("[a-fA-F0-9-]{8,64}"))) { "Invalid AI profile ID." }
        val digest = sourceDigest(sourceUri)
        return File(File(context.noBackupFilesDir, "ai-separation"), "$digest-run-$profileId.m4a")
    }

    private fun temporarySegmentOutputFile(
        context: Context,
        sourceUri: Uri,
        segmentId: String,
        stem: String,
    ): File {
        require(segmentId.matches(Regex("[a-fA-F0-9-]{8,64}")))
        require(stem == "music" || stem == "vocals")
        val digest = sourceDigest(sourceUri)
        val directory = File(context.cacheDir, "ai-separation")
        directory.mkdirs()
        return File(directory, "$digest-segment-$segmentId-$stem.m4a")
    }

    fun renameProfile(
        context: Context,
        sourceUri: Uri,
        profileId: String,
        requestedName: String,
    ): Boolean {
        val musicFile = findCachedVariants(context, sourceUri)
            .firstOrNull { it.id == profileId }?.files?.music ?: return false
        val safeName = requestedName.trim().take(48)
        if (safeName.isBlank()) return false
        val metadata = profileMetadataFile(musicFile)
        val properties = readProfileProperties(musicFile)
        properties.setProperty("name", safeName)
        val temporary = File(metadata.parentFile, metadata.name + ".tmp")
        return runCatching {
            metadata.parentFile?.mkdirs()
            temporary.outputStream().use { properties.store(it, "ReVocal AI profile") }
            if (!temporary.renameTo(metadata)) {
                temporary.copyTo(metadata, overwrite = true)
                temporary.delete()
            }
            true
        }.getOrElse {
            temporary.delete()
            Log.w(TAG, "Could not rename AI profile.", it)
            false
        }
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
        val baseSuffix = when (legacyLevel) {
            0 -> ""
            null -> "-o${(normalized.overlapSeconds * 1_000f).roundToInt()}-w${normalized.windowSeconds}"
            else -> "-profile-$legacyLevel"
        }
        val suffix = if (normalized.threads == AUTO_THREAD_COUNT) {
            baseSuffix
        } else {
            "$baseSuffix-t${normalized.threads}"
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

    fun deleteCachedVariant(
        context: Context,
        sourceUri: Uri,
        variant: AiSeparationVariant,
    ): Boolean {
        val otherReferencedIds = findCachedVariants(context, sourceUri)
            .filterNot { it.id == variant.id }
            .flatMap { it.processedSegments.map(AiProcessedSegment::id) }
            .toSet()
        val segments = variant.processedSegments.ifEmpty {
            listOf(
                AiProcessedSegment(
                    id = variant.id,
                    files = variant.files,
                    sourceStartMs = variant.startMs,
                    sourceEndMs = variant.endMs.coerceAtLeast(variant.startMs + 1),
                    rangeStartMs = variant.startMs,
                    rangeEndMs = variant.endMs.coerceAtLeast(variant.startMs + 1),
                    settings = variant.settings,
                    processingStats = variant.processingStats,
                ),
            )
        }
        val ownedSegments = segments.distinctBy { it.id }
            .filterNot { it.id in otherReferencedIds }
        val ownedFiles = ownedSegments.flatMap { segment ->
            val musicFile = segment.files.music
            val vocalsFile = segment.files.vocals
            val statsFile = processingStatsFile(musicFile)
            val metadataFile = profileMetadataFile(musicFile)
            val previewMusic = temporarySegmentOutputFile(context, sourceUri, segment.id, "music")
            val previewVocals = temporarySegmentOutputFile(context, sourceUri, segment.id, "vocals")
            listOf(
                musicFile,
                vocalsFile,
                partialOutputFile(context, musicFile),
                partialOutputFile(context, vocalsFile),
                installTempFile(musicFile),
                installTempFile(vocalsFile),
                statsFile,
                File(statsFile.parentFile, statsFile.name + ".tmp"),
                metadataFile,
                File(metadataFile.parentFile, metadataFile.name + ".tmp"),
                previewMusic,
                previewVocals,
                partialOutputFile(context, previewMusic),
                partialOutputFile(context, previewVocals),
                installTempFile(previewMusic),
                installTempFile(previewVocals),
            )
        }
        val rootStats = processingStatsFile(variant.files.music)
        val rootMetadata = profileMetadataFile(variant.files.music)
        val rootFiles = if (variant.id in otherReferencedIds) {
            emptyList()
        } else {
            listOf(
                variant.files.music,
                variant.files.vocals,
                rootStats,
                File(rootStats.parentFile, rootStats.name + ".tmp"),
                rootMetadata,
                File(rootMetadata.parentFile, rootMetadata.name + ".tmp"),
            )
        }
        return (ownedFiles + rootFiles).distinct().all { !it.exists() || it.delete() }
    }

    // The large uncompressed PCM exists only as a temporary input to AAC encoding.
    private fun partialOutputFile(context: Context, finalFile: File): File =
        File(
            File(context.cacheDir, "ai-separation"),
            finalFile.nameWithoutExtension + ".wav",
        )

    private fun installTempFile(finalFile: File): File =
        File(finalFile.parentFile, finalFile.name + ".installing")

    /**
     * Splits the selected A-B range into overlapping 15-second model windows.
     * Each window is a complete A-B job: decoder and ONNX session are closed,
     * PCM WAVs are compressed, and only then does the next window start.
     */
    suspend fun separate(
        context: Context,
        sourceUri: Uri,
        settings: AiSeparationSettings,
        profileId: String,
        profileName: String,
        clipStartMs: Int,
        clipEndMs: Int,
        onProgress: (Float) -> Unit,
        onDownloadProgress: suspend (Long, Long, Boolean) -> Unit = { _, _, _ -> },
        onPreviewAvailable: suspend (AiSeparationPreview) -> Unit = {},
        onThreadCountSelected: (Int) -> Unit = {},
    ): AiSeparationFiles = withContext(Dispatchers.IO) {
        check(isAvailableOnDevice(context)) {
            "AI separation requires a device advertised with at least 6 GB of RAM."
        }
        val normalizedSettings = settingsForDevice(
            context,
            settings.copy(windowSeconds = MODEL_WINDOW_SECONDS),
        )
        val safeStartMs = clipStartMs.coerceAtLeast(0)
        val safeEndMs = clipEndMs.coerceAtLeast(safeStartMs + 1)
        val windowMs = MODEL_WINDOW_SECONDS * 1_000
        val overlapMs = (normalizedSettings.overlapSeconds * 1_000f).roundToInt()
        val stepMs = (windowMs - 2 * overlapMs).coerceAtLeast(1)

        // ETA needs a task-wide work fraction, not a fraction of the source timeline.
        // Overlapping windows are processed again, so include them in the denominator.
        var plannedSegmentStartMs = safeStartMs
        var totalSegmentWorkMs = 0L
        while (plannedSegmentStartMs < safeEndMs) {
            val plannedSegmentEndMs = minOf(
                plannedSegmentStartMs.toLong() + windowMs,
                safeEndMs.toLong(),
            ).toInt()
            val plannedDurationMs = plannedSegmentEndMs - plannedSegmentStartMs
            check(plannedDurationMs > 0) { "The selected A-B range contains an invalid model window." }
            totalSegmentWorkMs += plannedDurationMs.toLong()
            if (plannedSegmentEndMs >= safeEndMs) break
            plannedSegmentStartMs += stepMs
        }
        check(totalSegmentWorkMs > 0L) { "The selected A-B range is empty." }

        val musicFinalFile = profileOutputFile(context, sourceUri, profileId)
        val vocalsFinalFile = File(
            musicFinalFile.parentFile,
            musicFinalFile.nameWithoutExtension + "-vocals.m4a",
        )
        val musicInstallFile = File(
            musicFinalFile.parentFile,
            musicFinalFile.nameWithoutExtension + ".installing.m4a",
        )
        val vocalsInstallFile = File(
            vocalsFinalFile.parentFile,
            vocalsFinalFile.nameWithoutExtension + ".installing.m4a",
        )
        val segmentOutputs = ArrayList<AiSeparationFiles>()
        val musicSegmentDurationsUs = ArrayList<Long>()
        val vocalsSegmentDurationsUs = ArrayList<Long>()
        var previousMusicTail: ShortArray? = null
        var previousVocalsTail: ShortArray? = null
        var previewDurationMs = 0
        var completedSegmentWorkMs = 0L
        var cumulativeInferenceElapsedMs = 0L
        var cumulativePostProcessingElapsedMs = 0L
        var modelProgressWeight = 0.80f
        var success = false

        try {
            musicFinalFile.parentFile?.mkdirs()
            listOf(musicFinalFile, vocalsFinalFile, musicInstallFile, vocalsInstallFile)
                .forEach { it.delete() }
            // Remove orphaned compressed window previews left by a process kill or older run.
            val segmentCache = File(context.cacheDir, "ai-separation")
            val sourcePrefix = sourceDigest(sourceUri) + "-segment-"
            segmentCache.listFiles().orEmpty()
                .filter { it.name.startsWith(sourcePrefix) }
                .forEach { it.delete() }

            var segmentStartMs = safeStartMs
            var segmentIndex = 0
            while (segmentStartMs < safeEndMs) {
                currentCoroutineContext().ensureActive()
                val segmentEndMs = minOf(segmentStartMs + windowMs, safeEndMs)
                if (segmentEndMs <= segmentStartMs) {
                    throw IllegalStateException("The selected A-B range could not be split into valid windows.")
                }
                val firstSegment = segmentIndex == 0
                val lastSegment = segmentEndMs >= safeEndMs
                val segmentId = if (firstSegment) profileId else java.util.UUID.randomUUID().toString()
                val segmentDurationMs = segmentEndMs - segmentStartMs
                val inferenceStartedAtMs = SystemClock.elapsedRealtime()

                val reportSegmentProgress: (Float) -> Unit = { segmentProgress ->
                    val segmentWorkDoneMs = (
                        segmentDurationMs * segmentProgress.coerceIn(0f, 1f)
                    ).toLong()
                    val overallWorkDone = completedSegmentWorkMs + segmentWorkDoneMs
                    val overall = overallWorkDone.toFloat() / totalSegmentWorkMs.toFloat()
                    onProgress((overall * 0.90f).coerceIn(0f, 0.90f))
                }

                AppLogger.i(
                    "AI",
                    "Starting A-B segment #${segmentIndex + 1}: " +
                        "$segmentStartMs..$segmentEndMs ms; modelWindowSeconds=$MODEL_WINDOW_SECONDS " +
                        "overlapSeconds=${normalizedSettings.overlapSeconds}",
                )

                val segmentWav = separateSingleRange(
                    context = context,
                    sourceUri = sourceUri,
                    settings = normalizedSettings,
                    profileId = segmentId,
                    profileName = "$profileName · ${segmentIndex + 1}",
                    clipStartMs = segmentStartMs,
                    clipEndMs = segmentEndMs,
                    trimLeadingOverlap = !firstSegment,
                    trimTrailingOverlap = !lastSegment,
                    temporaryOutput = true,
                    retainWavOutput = true,
                    onProgress = { segmentProgress ->
                        reportSegmentProgress(
                            segmentProgress.coerceIn(0f, 1f) * modelProgressWeight,
                        )
                    },
                    onDownloadProgress = onDownloadProgress,
                    onPreviewAvailable = {},
                    onThreadCountSelected = onThreadCountSelected,
                )
                val inferenceElapsedMs = (
                    SystemClock.elapsedRealtime() - inferenceStartedAtMs
                ).coerceAtLeast(1L)
                val postProcessingStartedAtMs = SystemClock.elapsedRealtime()
                try {
                    val musicPcm = readPcm16Wav(segmentWav.music)
                    val vocalsPcm = readPcm16Wav(segmentWav.vocals)
                    if (musicPcm.sampleRate != vocalsPcm.sampleRate ||
                        musicPcm.interleaved.size != vocalsPcm.interleaved.size
                    ) {
                        throw IllegalStateException("The generated music and vocal PCM segments are not aligned.")
                    }
                    val overlapFrames = (musicPcm.sampleRate * normalizedSettings.overlapSeconds)
                        .roundToInt()
                    val prepared = prepareCrossfadedSegment(
                        music = musicPcm,
                        vocals = vocalsPcm,
                        previousMusicTail = previousMusicTail,
                        previousVocalsTail = previousVocalsTail,
                        overlapFrames = overlapFrames,
                        firstSegment = firstSegment,
                        lastSegment = lastSegment,
                    )
                    previousMusicTail = prepared.nextMusicTail
                    previousVocalsTail = prepared.nextVocalsTail
                    val encodedPiece = encodePcmSegment(
                        context = context,
                        sourceUri = sourceUri,
                        sampleRate = prepared.sampleRate,
                        musicSamples = prepared.musicSamples,
                        vocalsSamples = prepared.vocalsSamples,
                        onProgress = { encodingProgress ->
                            reportSegmentProgress(
                                modelProgressWeight +
                                    encodingProgress.coerceIn(0f, 1f) * (1f - modelProgressWeight),
                            )
                        },
                    )
                    segmentOutputs += encodedPiece.files
                    musicSegmentDurationsUs += encodedPiece.musicDurationUs
                    vocalsSegmentDurationsUs += encodedPiece.vocalsDurationUs
                    previewDurationMs += encodedPiece.durationMs
                    if (previewDurationMs > 0) {
                        onPreviewAvailable(
                            AiSeparationPreview(
                                music = segmentOutputs.first().music,
                                vocals = segmentOutputs.first().vocals,
                                durationMs = previewDurationMs,
                                startMs = safeStartMs,
                                musicSegments = segmentOutputs.map { it.music },
                                vocalsSegments = segmentOutputs.map { it.vocals },
                                musicSegmentDurationsUs = musicSegmentDurationsUs.toList(),
                                vocalsSegmentDurationsUs = vocalsSegmentDurationsUs.toList(),
                            ),
                        )
                    }
                } finally {
                    segmentWav.music.delete()
                    segmentWav.vocals.delete()
                }

                val postProcessingElapsedMs = (
                    SystemClock.elapsedRealtime() - postProcessingStartedAtMs
                ).coerceAtLeast(1L)
                cumulativeInferenceElapsedMs += inferenceElapsedMs
                cumulativePostProcessingElapsedMs += postProcessingElapsedMs
                val measuredChunkTimeMs =
                    cumulativeInferenceElapsedMs + cumulativePostProcessingElapsedMs
                if (measuredChunkTimeMs > 0L) {
                    modelProgressWeight = (
                        cumulativeInferenceElapsedMs.toFloat() / measuredChunkTimeMs.toFloat()
                    ).coerceIn(0.20f, 0.95f)
                }

                completedSegmentWorkMs += segmentDurationMs.toLong()
                segmentIndex++
                // The native session and both temporary WAV writers are already closed.
                System.gc()
                AppLogger.i(
                    "AI",
                    "Completed A-B segment #$segmentIndex; memoryAfterCleanup=${memorySnapshot(context)}",
                )
                if (lastSegment) break
                segmentStartMs += stepMs
            }

            currentCoroutineContext().ensureActive()
            onProgress(0.90f)
            AppLogger.i("AI", "All $segmentIndex model windows processed; joining music stems.")
            withContext(Dispatchers.Main) {
                AudioExporter.concatenateAudioFiles(
                    context = context,
                    inputFiles = segmentOutputs.map { it.music },
                    outputFile = musicInstallFile,
                    preferredBitrate = AI_RESULT_BITRATE,
                    onProgress = { joinProgress ->
                        onProgress(0.90f + joinProgress.coerceIn(0f, 1f) * 0.04f)
                    },
                )
            }
            validatePlayableM4a(musicInstallFile)
            onProgress(0.94f)

            AppLogger.i("AI", "Music stem joined; joining vocal stems.")
            withContext(Dispatchers.Main) {
                AudioExporter.concatenateAudioFiles(
                    context = context,
                    inputFiles = segmentOutputs.map { it.vocals },
                    outputFile = vocalsInstallFile,
                    preferredBitrate = AI_RESULT_BITRATE,
                    onProgress = { joinProgress ->
                        onProgress(0.94f + joinProgress.coerceIn(0f, 1f) * 0.04f)
                    },
                )
            }
            validatePlayableM4a(vocalsInstallFile)
            onProgress(0.98f)

            if (!musicInstallFile.renameTo(musicFinalFile)) {
                musicInstallFile.copyTo(musicFinalFile, overwrite = true)
                musicInstallFile.delete()
            }
            if (!vocalsInstallFile.renameTo(vocalsFinalFile)) {
                vocalsInstallFile.copyTo(vocalsFinalFile, overwrite = true)
                vocalsInstallFile.delete()
            }
            validatePlayableM4a(musicFinalFile)
            validatePlayableM4a(vocalsFinalFile)

            val outputDurationMs = musicDurationMs(musicFinalFile)
            writeProfileMetadata(
                musicFile = musicFinalFile,
                profileName = profileName,
                settings = normalizedSettings,
                startMs = safeStartMs,
                endMs = (safeStartMs + outputDurationMs)
                    .coerceIn(safeStartMs + 1, safeEndMs),
                createdAt = System.currentTimeMillis(),
            )
            onProgress(1f)
            AppLogger.i(
                "AI",
                "SUCCESS: segmented A-B processing complete; segments=$segmentIndex " +
                    "musicBytes=${musicFinalFile.length()} vocalsBytes=${vocalsFinalFile.length()} " +
                    "memory=${memorySnapshot(context)}",
            )
            success = true
            AiSeparationFiles(musicFinalFile, vocalsFinalFile)
        } catch (error: OutOfMemoryError) {
            AppLogger.e("AI", "Out of memory during segmented A-B separation.", error)
            throw error
        } catch (error: Exception) {
            AppLogger.e("AI", "Segmented A-B separation failed.", error)
            throw error
        } finally {
            // Preview pieces are only needed while the queue is active. The complete
            // profile replaces them as soon as finalization finishes.
            segmentOutputs.forEach { files ->
                files.music.delete()
                files.vocals.delete()
            }
            musicInstallFile.delete()
            vocalsInstallFile.delete()
            if (!success) {
                musicFinalFile.delete()
                vocalsFinalFile.delete()
                profileMetadataFile(musicFinalFile).delete()
            }
            System.gc()
        }
    }

    private suspend fun separateSingleRange(
        context: Context,
        sourceUri: Uri,
        settings: AiSeparationSettings,
        profileId: String,
        profileName: String,
        clipStartMs: Int,
        clipEndMs: Int,
        trimLeadingOverlap: Boolean,
        trimTrailingOverlap: Boolean,
        temporaryOutput: Boolean,
        retainWavOutput: Boolean = false,
        onProgress: (Float) -> Unit,
        onDownloadProgress: suspend (Long, Long, Boolean) -> Unit,
        onPreviewAvailable: suspend (AiSeparationPreview) -> Unit,
        onThreadCountSelected: (Int) -> Unit,
    ): AiSeparationFiles = withContext(Dispatchers.IO) {
        check(isAvailableOnDevice(context)) {
            "AI separation requires a device advertised with at least 6 GB of RAM."
        }
        val normalizedSettings = settingsForDevice(
            context,
            settings.copy(windowSeconds = MODEL_WINDOW_SECONDS),
        )
        val safeStartMs = clipStartMs.coerceAtLeast(0)
        val safeEndMs = clipEndMs.coerceAtLeast(safeStartMs + 1)
        val musicFinalFile = if (temporaryOutput) {
            temporarySegmentOutputFile(context, sourceUri, profileId, "music")
        } else {
            profileOutputFile(context, sourceUri, profileId)
        }
        val vocalsFinalFile = if (temporaryOutput) {
            temporarySegmentOutputFile(context, sourceUri, profileId, "vocals")
        } else {
            File(
                musicFinalFile.parentFile,
                musicFinalFile.nameWithoutExtension + "-vocals.m4a",
            )
        }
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

        val availableProcessors = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val threadConfiguration = selectThreadConfiguration(
            context,
            availableProcessors,
            normalizedSettings.threads,
        )
        val threads = threadConfiguration.count
        val availableRamMb = threadConfiguration.availableRamBytes?.div(1024L * 1024L)
        val memoryThresholdMb = threadConfiguration.memoryThresholdBytes?.div(1024L * 1024L)
        onThreadCountSelected(threads)
        Log.i(
            TAG,
            "AI init: profile=$profileId, range=$safeStartMs..$safeEndMs ms, " +
                "is64BitProcess=${Process.is64Bit()}, cpuCount=$availableProcessors, " +
                "availableRamMb=$availableRamMb, memoryThresholdMb=$memoryThresholdMb, " +
                "lowMemory=${threadConfiguration.lowMemory}, intraOpThreads=$threads, " +
                "windowSeconds=${normalizedSettings.windowSeconds}; NNAPI preferred",
        )
        AppLogger.i(
            "AI",
            "engine config profile=$profileId range=$safeStartMs..$safeEndMs ms " +
                "cpuCount=$availableProcessors availableRamMb=$availableRamMb " +
                "requestedThreads=${normalizedSettings.threads.takeIf { it > AUTO_THREAD_COUNT } ?: "auto"} " +
                "intraOpThreads=$threads windowSeconds=${normalizedSettings.windowSeconds} " +
                "overlapSeconds=${normalizedSettings.overlapSeconds}",
        )
        AppLogger.beginAiAttempt(
            context,
            "profile=$profileId range=$safeStartMs..$safeEndMs ms " +
                "process64Bit=${Process.is64Bit()} abi=${Build.SUPPORTED_ABIS.joinToString(",")} " +
                "android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} " +
                "cpuCount=$availableProcessors ramAvailableMb=$availableRamMb " +
                "lowMemory=${threadConfiguration.lowMemory} " +
                "requestedThreads=${normalizedSettings.threads.takeIf { it > AUTO_THREAD_COUNT } ?: "auto"} " +
                "threads=$threads windowSeconds=${normalizedSettings.windowSeconds} " +
                "overlapSeconds=${normalizedSettings.overlapSeconds}",
        )
        AppLogger.aiAttempt("Memory at start: ${memorySnapshot(context)}")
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
        var aiAttemptFinished = false
        var preserveWavOutput = false
        try {
            AppLogger.aiAttempt("Checking/downloading the ONNX model")
            val modelFile = UvrModelDownloader.ensureModel(context, onDownloadProgress)
            AppLogger.aiAttempt(
                "Model ready: exists=${modelFile.isFile} bytes=${modelFile.length()} " +
                    "lastModified=${modelFile.lastModified()}",
            )
            AppLogger.aiAttempt("Memory before native engine creation: ${memorySnapshot(context)}")
            AppLogger.aiAttempt("Creating native engine; requested provider=NNAPI (CPU fallback)")
            engine = UvrNative.create(
                modelPath = modelFile.absolutePath,
                nativeLibraryDir = context.applicationInfo.nativeLibraryDir,
                numThreads = threads,
            )
            AppLogger.aiAttempt("Native engine created: handleValid=${engine != 0L}")
            AppLogger.aiAttempt("Memory after native engine creation: ${memorySnapshot(context)}")
            if (engine == 0L) {
                throw IllegalStateException("Could not initialize the AI separation engine.")
            }
            onProgress(0f)

            decodeAndSeparate(
                context = context,
                sourceUri = sourceUri,
                musicOutputFile = musicWavFile,
                vocalsOutputFile = vocalsWavFile,
                engine = engine,
                overlapSeconds = normalizedSettings.overlapSeconds,
                windowSeconds = MODEL_WINDOW_SECONDS,
                clipStartMs = safeStartMs,
                clipEndMs = safeEndMs,
                trimLeadingOverlap = trimLeadingOverlap,
                trimTrailingOverlap = trimTrailingOverlap,
                onProgress = onProgress,
                onPreviewAvailable = { preview ->
                    onPreviewAvailable(preview.copy(startMs = safeStartMs))
                },
            )
            // Free the native ONNX session before encoding these small A-B WAV files.
            if (engine != 0L) {
                UvrNative.destroy(engine)
                engine = 0L
                AppLogger.aiAttempt(
                    "Native A-B session destroyed before AAC compression; memory=${memorySnapshot(context)}",
                )
            }
            if (!musicWavFile.exists() || musicWavFile.length() <= WAV_HEADER_SIZE ||
                !vocalsWavFile.exists() || vocalsWavFile.length() <= WAV_HEADER_SIZE
            ) {
                throw IllegalStateException("AI separation produced an empty music or vocal stem.")
            }
            validatePlayableWav(musicWavFile)
            validatePlayableWav(vocalsWavFile)
            if (retainWavOutput) {
                preserveWavOutput = true
                AppLogger.finishAiAttempt(
                    "SUCCESS: retained PCM A-B segment; musicBytes=${musicWavFile.length()} " +
                        "vocalsBytes=${vocalsWavFile.length()}",
                )
                aiAttemptFinished = true
                onProgress(1f)
                return@withContext AiSeparationFiles(musicWavFile, vocalsWavFile)
            }
            onProgress(0.92f)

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

            if (!musicInstallFile.renameTo(musicFinalFile)) {
                musicInstallFile.copyTo(musicFinalFile, overwrite = true)
                musicInstallFile.delete()
            }
            if (!vocalsInstallFile.renameTo(vocalsFinalFile)) {
                vocalsInstallFile.copyTo(vocalsFinalFile, overwrite = true)
                vocalsInstallFile.delete()
            }
            if (!temporaryOutput) {
                writeProfileMetadata(
                    musicFile = musicFinalFile,
                    profileName = profileName,
                    settings = normalizedSettings,
                    startMs = safeStartMs,
                    endMs = (safeStartMs + musicDurationMs(musicFinalFile))
                        .coerceIn(safeStartMs + 1, safeEndMs.coerceAtLeast(safeStartMs + 1)),
                    createdAt = System.currentTimeMillis(),
                )
            }
            onProgress(1f)
            AppLogger.finishAiAttempt(
                "SUCCESS: musicBytes=${musicFinalFile.length()} vocalsBytes=${vocalsFinalFile.length()}",
            )
            aiAttemptFinished = true
            AiSeparationFiles(musicFinalFile, vocalsFinalFile)
        } catch (error: OutOfMemoryError) {
            AppLogger.finishAiAttempt("FAILED with OutOfMemoryError: ${error.message}")
            aiAttemptFinished = true
            musicWavFile.delete()
            vocalsWavFile.delete()
            musicInstallFile.delete()
            vocalsInstallFile.delete()
            musicFinalFile.delete()
            vocalsFinalFile.delete()
            throw error
        } catch (error: Exception) {
            AppLogger.finishAiAttempt(
                "FAILED with ${error.javaClass.simpleName}: ${error.localizedMessage}",
            )
            aiAttemptFinished = true
            musicWavFile.delete()
            vocalsWavFile.delete()
            musicInstallFile.delete()
            vocalsInstallFile.delete()
            musicFinalFile.delete()
            vocalsFinalFile.delete()
            throw error
        } finally {
            if (!aiAttemptFinished) {
                AppLogger.finishAiAttempt("ABORTED: cleanup reached before a terminal result")
            }
            compressedMusicFile?.delete()
            compressedVocalsFile?.delete()
            if (!preserveWavOutput) {
                musicWavFile.delete()
                vocalsWavFile.delete()
            }
            musicInstallFile.delete()
            vocalsInstallFile.delete()
            if (engine != 0L) runCatching { UvrNative.destroy(engine) }
            if (wakeLock?.isHeld == true) {
                runCatching { wakeLock.release() }
            }
        }
    }


    private data class PcmWavData(
        val sampleRate: Int,
        val interleaved: ShortArray,
    ) {
        val frameCount: Int get() = interleaved.size / 2
    }

    private data class PreparedPcmSegment(
        val sampleRate: Int,
        val musicSamples: ShortArray,
        val vocalsSamples: ShortArray,
        val nextMusicTail: ShortArray?,
        val nextVocalsTail: ShortArray?,
        val durationMs: Int,
    )

    private data class EncodedPcmSegment(
        val files: AiSeparationFiles,
        val durationMs: Int,
        val musicDurationUs: Long,
        val vocalsDurationUs: Long,
    )

    /** Reads one short, stereo PCM16 WAV segment into memory after the ONNX session is gone. */
    private fun readPcm16Wav(file: File): PcmWavData {
        RandomAccessFile(file, "r").use { input ->
            require(input.length() >= WAV_HEADER_SIZE) { "The generated PCM segment is incomplete." }
            val header = ByteArray(WAV_HEADER_SIZE)
            input.readFully(header)
            val fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val channels = fields.getShort(22).toInt() and 0xffff
            val sampleRate = fields.getInt(24)
            val bitsPerSample = fields.getShort(34).toInt() and 0xffff
            val dataSize = fields.getInt(40).toLong() and 0xffff_ffffL
            val availableBytes = input.length() - WAV_HEADER_SIZE
            require(channels == 2 && bitsPerSample == 16 && sampleRate > 0) {
                "The generated PCM segment has an unsupported WAV format."
            }
            require(dataSize > 0L && dataSize <= availableBytes && dataSize % 4L == 0L &&
                dataSize <= Int.MAX_VALUE.toLong()
            ) {
                "The generated PCM segment has an invalid data size."
            }
            val bytes = ByteArray(dataSize.toInt())
            input.seek(WAV_HEADER_SIZE.toLong())
            input.readFully(bytes)
            val samples = ShortArray(bytes.size / 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
            return PcmWavData(sampleRate, samples)
        }
    }

    /**
     * Keeps a short overlap tail in memory and linearly crossfades it with the next
     * segment's head. Linear weights avoid the +3 dB bump that equal-power fades can
     * introduce when the two estimates are strongly correlated.
     */
    private fun prepareCrossfadedSegment(
        music: PcmWavData,
        vocals: PcmWavData,
        previousMusicTail: ShortArray?,
        previousVocalsTail: ShortArray?,
        overlapFrames: Int,
        firstSegment: Boolean,
        lastSegment: Boolean,
    ): PreparedPcmSegment {
        require(music.sampleRate == vocals.sampleRate && music.frameCount == vocals.frameCount) {
            "The generated music and vocal stems have different PCM timelines."
        }
        val frames = music.frameCount
        if (firstSegment && lastSegment) {
            val durationMs = frames * 1_000L / music.sampleRate
            return PreparedPcmSegment(
                music.sampleRate, music.interleaved, vocals.interleaved, null, null, durationMs.toInt(),
            )
        }

        require(overlapFrames > 0 && frames > overlapFrames) {
            "The model returned too little audio for overlap processing."
        }
        val keepTail = !lastSegment
        if (!firstSegment) {
            require(previousMusicTail != null && previousVocalsTail != null) {
                "The preceding AI overlap is missing."
            }
            require(previousMusicTail.size == overlapFrames * 2 &&
                previousVocalsTail.size == overlapFrames * 2
            ) {
                "Adjacent AI overlap windows have different lengths."
            }
        }
        val trailingFrames = if (keepTail) overlapFrames else 0
        val bodyStartFrame = if (firstSegment) 0 else overlapFrames
        val bodyEndFrame = frames - trailingFrames
        require(bodyEndFrame > bodyStartFrame) {
            "The model returned too little audio between adjacent overlap windows."
        }

        val musicPrefix = if (firstSegment) {
            ShortArray(0)
        } else {
            crossfadePcm(previousMusicTail!!, music.interleaved, overlapFrames)
        }
        val vocalsPrefix = if (firstSegment) {
            ShortArray(0)
        } else {
            crossfadePcm(previousVocalsTail!!, vocals.interleaved, overlapFrames)
        }
        val musicBody = music.interleaved.copyOfRange(bodyStartFrame * 2, bodyEndFrame * 2)
        val vocalsBody = vocals.interleaved.copyOfRange(bodyStartFrame * 2, bodyEndFrame * 2)
        val musicOutput = ShortArray(musicPrefix.size + musicBody.size).also {
            musicPrefix.copyInto(it)
            musicBody.copyInto(it, musicPrefix.size)
        }
        val vocalsOutput = ShortArray(vocalsPrefix.size + vocalsBody.size).also {
            vocalsPrefix.copyInto(it)
            vocalsBody.copyInto(it, vocalsPrefix.size)
        }
        val nextMusicTail = if (keepTail) {
            music.interleaved.copyOfRange((frames - overlapFrames) * 2, frames * 2)
        } else null
        val nextVocalsTail = if (keepTail) {
            vocals.interleaved.copyOfRange((frames - overlapFrames) * 2, frames * 2)
        } else null
        val durationMs = musicOutput.size.toLong() / 2L * 1_000L / music.sampleRate
        return PreparedPcmSegment(
            music.sampleRate,
            musicOutput,
            vocalsOutput,
            nextMusicTail,
            nextVocalsTail,
            durationMs.toInt(),
        )
    }

    private fun crossfadePcm(
        previousTail: ShortArray,
        current: ShortArray,
        overlapFrames: Int,
    ): ShortArray {
        require(previousTail.size == overlapFrames * 2 && current.size >= overlapFrames * 2)
        val output = ShortArray(overlapFrames * 2)
        for (frame in 0 until overlapFrames) {
            val mix = (frame + 1).toFloat() / (overlapFrames + 1).toFloat()
            val oldWeight = 1f - mix
            val sampleOffset = frame * 2
            for (channel in 0..1) {
                val previous = previousTail[sampleOffset + channel].toFloat()
                val next = current[sampleOffset + channel].toFloat()
                output[sampleOffset + channel] =
                    (previous * oldWeight + next * mix).roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
            }
        }
        return output
    }

    /** Writes one small, crossfaded PCM16 WAV piece for immediate AAC encoding. */
    private fun writePcm16Wav(file: File, sampleRate: Int, samples: ShortArray) {
        require(sampleRate > 0 && samples.isNotEmpty() && samples.size % 2 == 0)
        val dataSize = samples.size.toLong() * 2L
        require(dataSize <= MAX_WAV_DATA_SIZE) { "A temporary AI audio piece is too large." }
        val pcmBytes = ByteBuffer.allocate(dataSize.toInt())
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply { samples.forEach { putShort(it) } }
            .array()
        RandomAccessFile(file, "rw").use { output ->
            output.setLength(0)
            output.write(ByteArray(WAV_HEADER_SIZE))
            output.write(pcmBytes)
            output.seek(0)
            output.write("RIFF".toByteArray(Charsets.US_ASCII))
            writeLittleEndianUInt32(output, 36L + dataSize)
            output.write("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            writeLittleEndianUInt32(output, 16L)
            writeLittleEndianUInt16(output, 1)
            writeLittleEndianUInt16(output, 2)
            writeLittleEndianUInt32(output, sampleRate.toLong())
            writeLittleEndianUInt32(output, sampleRate.toLong() * 4L)
            writeLittleEndianUInt16(output, 4)
            writeLittleEndianUInt16(output, 16)
            output.write("data".toByteArray(Charsets.US_ASCII))
            writeLittleEndianUInt32(output, dataSize)
            output.fd.sync()
        }
    }

    private fun writeLittleEndianUInt16(output: RandomAccessFile, value: Int) {
        output.write(value and 0xff)
        output.write((value ushr 8) and 0xff)
    }

    private fun writeLittleEndianUInt32(output: RandomAccessFile, value: Long) {
        output.write((value and 0xffL).toInt())
        output.write(((value ushr 8) and 0xffL).toInt())
        output.write(((value ushr 16) and 0xffL).toInt())
        output.write(((value ushr 24) and 0xffL).toInt())
    }

    /** Encodes a short PCM piece immediately, keeping disk and RAM use bounded by a window. */
    private suspend fun encodePcmSegment(
        context: Context,
        sourceUri: Uri,
        sampleRate: Int,
        musicSamples: ShortArray,
        vocalsSamples: ShortArray,
        onProgress: (Float) -> Unit,
    ): EncodedPcmSegment = withContext(Dispatchers.IO) {
        require(musicSamples.size == vocalsSamples.size && musicSamples.isNotEmpty())
        val pieceId = java.util.UUID.randomUUID().toString()
        val musicFile = temporarySegmentOutputFile(context, sourceUri, pieceId, "music")
        val vocalsFile = temporarySegmentOutputFile(context, sourceUri, pieceId, "vocals")
        val musicWav = partialOutputFile(context, musicFile)
        val vocalsWav = partialOutputFile(context, vocalsFile)
        var encodedMusic: File? = null
        var encodedVocals: File? = null
        var success = false
        val expectedDurationUs = musicSamples.size.toLong() / 2L * 1_000_000L / sampleRate
        try {
            writePcm16Wav(musicWav, sampleRate, musicSamples)
            writePcm16Wav(vocalsWav, sampleRate, vocalsSamples)
            encodedMusic = withContext(Dispatchers.Main) {
                AudioExporter.exportToFile(
                    context = context,
                    sourceUri = Uri.fromFile(musicWav),
                    inputName = "ReVocal_AI_Piece.m4a",
                    intensity = 0f,
                    pitchHalves = 0,
                    bitrateSourceUri = sourceUri,
                    preferredBitrate = AI_RESULT_BITRATE,
                    onProgress = { encodeProgress ->
                        onProgress(encodeProgress.coerceIn(0f, 1f) * 0.5f)
                    },
                )
            }
            encodedMusic.copyTo(musicFile, overwrite = true)
            validatePlayableM4a(musicFile)
            encodedVocals = withContext(Dispatchers.Main) {
                AudioExporter.exportToFile(
                    context = context,
                    sourceUri = Uri.fromFile(vocalsWav),
                    inputName = "ReVocal_AI_Piece.m4a",
                    intensity = 0f,
                    pitchHalves = 0,
                    bitrateSourceUri = sourceUri,
                    preferredBitrate = AI_RESULT_BITRATE,
                    onProgress = { encodeProgress ->
                        onProgress(0.5f + encodeProgress.coerceIn(0f, 1f) * 0.5f)
                    },
                )
            }
            encodedVocals.copyTo(vocalsFile, overwrite = true)
            validatePlayableM4a(vocalsFile)
            val musicDurationUs = mediaDurationUs(musicFile).takeIf { it > 0L } ?: expectedDurationUs
            val vocalsDurationUs = mediaDurationUs(vocalsFile).takeIf { it > 0L } ?: expectedDurationUs
            if (musicDurationUs <= 0L || vocalsDurationUs <= 0L) {
                throw IllegalStateException("The encoded AI preview segment has no valid duration.")
            }
            val durationMs = (minOf(musicDurationUs, vocalsDurationUs) / 1_000L)
                .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            success = true
            EncodedPcmSegment(
                files = AiSeparationFiles(musicFile, vocalsFile),
                durationMs = durationMs,
                musicDurationUs = musicDurationUs,
                vocalsDurationUs = vocalsDurationUs,
            )
        } finally {
            encodedMusic?.delete()
            encodedVocals?.delete()
            musicWav.delete()
            vocalsWav.delete()
            if (!success) {
                musicFile.delete()
                vocalsFile.delete()
            }
        }
    }

    private fun writeProfileMetadata(
        musicFile: File,
        profileName: String,
        settings: AiSeparationSettings,
        startMs: Int,
        endMs: Int,
        createdAt: Long,
    ) {
        val metadata = profileMetadataFile(musicFile)
        val pending = File(metadata.parentFile, metadata.name + ".tmp")
        val properties = Properties().apply {
            setProperty("name", profileName.trim().take(48).ifBlank { "Profile" })
            setProperty("overlapSeconds", settings.overlapSeconds.toString())
            setProperty("windowSeconds", settings.windowSeconds.toString())
            setProperty("threads", settings.threads.toString())
            setProperty("startMs", startMs.toString())
            setProperty("endMs", endMs.toString())
            setProperty("createdAt", createdAt.toString())
        }
        writeProfileProperties(musicFile, properties)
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
        clipStartMs: Int,
        clipEndMs: Int,
        trimLeadingOverlap: Boolean,
        trimTrailingOverlap: Boolean,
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
            val clipStartUs = clipStartMs.coerceAtLeast(0).toLong() * 1_000L
            val requestedEndUs = clipEndMs.coerceAtLeast(clipStartMs + 1).toLong() * 1_000L
            val clipEndUs = if (durationUs > 0L) minOf(requestedEndUs, durationUs) else requestedEndUs
            if (clipEndUs <= clipStartUs) {
                throw IllegalArgumentException("The selected A–B range is empty.")
            }
            val selectedDurationUs = clipEndUs - clipStartUs
            extractor.seekTo(clipStartUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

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

            var inferenceChunkIndex = 0
            suspend fun separateChunk(
                frameCount: Int,
                trimLeading: Boolean,
                trimTrailing: Boolean,
            ) {
                currentCoroutineContext().ensureActive()
                inferenceChunkIndex++
                val realLeft = buffer.leftCopy(frameCount)
                val realRight = buffer.rightCopy(frameCount)
                val modelFrameCount = sampleRate * windowSeconds
                val inputFrames = minOf(frameCount, modelFrameCount)
                val left = if (inputFrames == modelFrameCount) {
                    realLeft.copyOf(inputFrames)
                } else {
                    FloatArray(modelFrameCount).also { realLeft.copyInto(it, endIndex = inputFrames) }
                }
                val right = if (inputFrames == modelFrameCount) {
                    realRight.copyOf(inputFrames)
                } else {
                    FloatArray(modelFrameCount).also { realRight.copyInto(it, endIndex = inputFrames) }
                }
                val inferenceStartedMs = SystemClock.elapsedRealtime()
                val chunkContext = currentCoroutineContext()
                val totalInputFrames = if (durationUs > 0L) {
                    selectedDurationUs * sampleRate / 1_000_000L
                } else {
                    0L
                }
                val processedBeforeChunk = processedInputFrames
                AppLogger.aiAttempt(
                    "Inference chunk #$inferenceChunkIndex ENTER: sourceFrames=$frameCount " +
                        "modelFrames=$modelFrameCount modelSeconds=$windowSeconds " +
                        "sampleRate=$sampleRate leftBytes=${left.size * Float.SIZE_BYTES} " +
                        "rightBytes=${right.size * Float.SIZE_BYTES} " +
                        "memoryBefore=${memorySnapshot(context)}",
                )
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
                AppLogger.aiAttempt(
                    "Inference chunk #$inferenceChunkIndex RETURN: sampleRate=${separated.sampleRate} " +
                        "vocalsSamples=${separated.vocalsLeft.size} musicSamples=${separated.instrumentalLeft.size} " +
                        "memoryAfter=${memorySnapshot(context)}",
                )
                chunkContext.ensureActive()
                val inferenceElapsedMs = SystemClock.elapsedRealtime() - inferenceStartedMs
                val audioDurationMs = frameCount * 1_000L / sampleRate.coerceAtLeast(1)
                val realTimeFactorPercent = if (audioDurationMs > 0L) {
                    (inferenceElapsedMs * 100L / audioDurationMs).toInt()
                } else {
                    0
                }
                val inferenceSummary =
                    "UVR inference: $inferenceElapsedMs ms for $audioDurationMs ms audio " +
                        "(RTF $realTimeFactorPercent%)"
                Log.i(TAG, inferenceSummary)
                AppLogger.d("AI", inferenceSummary)

                val stemSize = separated.instrumentalLeft.size
                if (separated.sampleRate <= 0 ||
                    stemSize <= 0 ||
                    separated.instrumentalRight.size != stemSize ||
                    separated.vocalsLeft.size != stemSize ||
                    separated.vocalsRight.size != stemSize
                ) {
                    throw IllegalStateException("The AI model returned invalid or unsynchronized audio stems.")
                }

                // Exclude the zero-padded tail of the final short A-B window.
                val expectedOutputFrames = (
                    frameCount.toDouble() * separated.sampleRate / sampleRate.coerceAtLeast(1)
                    ).roundToInt()
                val usableStemSize = minOf(expectedOutputFrames, stemSize)
                // Leave half the configured context on each edge. The remaining
                // configured overlap is blended with the neighbouring window.
                val trim = (overlapSeconds * 0.5f * separated.sampleRate).roundToInt()
                val start = if (trimLeading) trim.coerceAtMost(usableStemSize) else 0
                val end = if (trimTrailing) {
                    (usableStemSize - trim).coerceAtLeast(start)
                } else {
                    usableStemSize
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
                            startMs = clipStartMs,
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
                        val nextSampleTimeUs = extractor.sampleTime
                        val size = if (nextSampleTimeUs < 0L || nextSampleTimeUs >= clipEndUs) {
                            -1
                        } else {
                            extractor.readSampleData(inputBuffer, 0)
                        }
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
                                val blockStartUs = bufferInfo.presentationTimeUs
                                val startOffset = ceil(
                                    (clipStartUs - blockStartUs).coerceAtLeast(0L) *
                                        sampleRate.toDouble() / 1_000_000.0,
                                ).toInt().coerceIn(0, samples.first.size)
                                val endOffset = floor(
                                    (clipEndUs - blockStartUs).coerceAtLeast(0L) *
                                        sampleRate.toDouble() / 1_000_000.0,
                                ).toInt().coerceIn(startOffset, samples.first.size)
                                if (endOffset > startOffset) {
                                    buffer.append(samples.first, samples.second, startOffset, endOffset)
                                }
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
                                        selectedDurationUs * sampleRate / 1_000_000L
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
                    trimLeading = hasWrittenChunk || trimLeadingOverlap,
                    trimTrailing = trimTrailingOverlap,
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

        fun append(
            sourceLeft: FloatArray,
            sourceRight: FloatArray,
            start: Int = 0,
            end: Int = sourceLeft.size,
        ) {
            require(sourceLeft.size == sourceRight.size)
            val from = start.coerceIn(0, sourceLeft.size)
            val to = end.coerceIn(from, sourceLeft.size)
            val length = to - from
            if (length <= 0) return
            val required = size + length
            if (required > left.size) {
                var capacity = left.size
                while (capacity < required) capacity = (capacity * 2).coerceAtLeast(required)
                left = left.copyOf(capacity)
                right = right.copyOf(capacity)
            }
            sourceLeft.copyInto(left, size, from, to)
            sourceRight.copyInto(right, size, from, to)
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
            output.fd.sync()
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
