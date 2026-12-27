package com.freetushkan.revocal.ui

import com.freetushkan.revocal.R

import android.content.ClipData
import android.content.res.Configuration
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.FileProvider
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.freetushkan.revocal.audio.AiProcessingQueue
import com.freetushkan.revocal.audio.AiQueueTask
import com.freetushkan.revocal.audio.AiQueueStatus
import com.freetushkan.revocal.audio.AiProcessedSegment
import com.freetushkan.revocal.audio.AiProcessingStats
import com.freetushkan.revocal.audio.AiSeparationPreview
import com.freetushkan.revocal.audio.AiSeparationSettings
import com.freetushkan.revocal.audio.AiSeparationVariant
import com.freetushkan.revocal.audio.AiVocalRemover
import com.freetushkan.revocal.audio.AudioExporter
import com.freetushkan.revocal.audio.AudioExportSettings
import com.freetushkan.revocal.audio.AudioTagEditor
import com.freetushkan.revocal.audio.PlayerController
import com.freetushkan.revocal.data.AppLanguage
import com.freetushkan.revocal.data.AudioTags
import com.freetushkan.revocal.data.PitchShiftSettings
import com.freetushkan.revocal.data.PitchShiftUnit
import com.freetushkan.revocal.util.AppLogger
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Offers three paths: untouched audio, lightweight live center cancellation, and
 * offline UVR neural source separation. The original source is never modified.
 */
@UnstableApi
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
)
@Composable
fun PlayerScreen(
    language: AppLanguage,
    title: String,
    uri: String,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    openAiTab: Boolean = false,
    exportSettings: AudioExportSettings,
    pitchSettings: PitchShiftSettings,
    initialTrackTags: AudioTags,
    trackTagsEdited: Boolean,
    onRenameTrack: (String, AudioTags) -> Unit,
    onShowNotice: (String, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val aiAvailableOnDevice = remember(context) {
        AiVocalRemover.isAvailableOnDevice(context)
    }
    val initialAiSettings = remember(context) {
        AiVocalRemover.settingsForDevice(context, AiVocalRemover.loadLastSettings(context))
    }
    val maxConfigurableAiThreads = remember(context) {
        minOf(
            Runtime.getRuntime().availableProcessors().coerceAtLeast(1),
            AiVocalRemover.MAX_MANUAL_THREAD_COUNT,
        )
    }
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val aiQueueTasks by AiProcessingQueue.tasks.collectAsState()
    val aiQueueFailures by AiProcessingQueue.failures.collectAsState()
    val activeQueueTask = aiQueueTasks.firstOrNull { it.uri == uri }
    var aiQueueTaskId by remember(uri) { mutableStateOf<String?>(null) }
    var trackUiStateLoaded by remember(uri) { mutableStateOf(false) }
    val controller = remember {
        PlayerController(context, smartVocalPitch = pitchSettings.smartVocalPitch)
    }

    LaunchedEffect(pitchSettings.smartVocalPitch) {
        controller.setSmartVocalPitch(pitchSettings.smartVocalPitch)
    }

    LaunchedEffect(uri) {
        AppLogger.i("Player", "Opened audio track: $title")
    }

    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableIntStateOf(0) }
    var durationMs by remember { mutableIntStateOf(0) }
    var loopStartMs by remember { mutableIntStateOf(0) }
    var loopEndMs by remember { mutableIntStateOf(0) }
    var pitchHalves by remember(uri) { mutableIntStateOf(0) }
    var lastCustomPitchHalves by remember(uri) { mutableIntStateOf(0) }
    var playbackSpeedPercent by remember(uri) { mutableIntStateOf(100) }
    var lastCustomPlaybackSpeedPercent by remember(uri) { mutableIntStateOf(100) }
    var isSeeking by remember { mutableStateOf(false) }
    var selectedMode by remember(uri) {
        mutableStateOf(if (openAiTab && aiAvailableOnDevice) PlaybackMode.AI else PlaybackMode.LIVE)
    }
    var reductionIntensity by remember { mutableFloatStateOf(1f) }
    var aiProcessing by remember { mutableStateOf(false) }
    var aiCancelRequested by remember { mutableStateOf(false) }
    var aiPreviewMusicFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var aiPreviewVocalsFiles by remember { mutableStateOf<List<File>>(emptyList()) }
    var aiOpenedMusicPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var aiOpenedVocalsPaths by remember { mutableStateOf<List<String>>(emptyList()) }
    var aiPreviewDurationMs by remember { mutableIntStateOf(0) }
    var aiPreviewActive by remember { mutableStateOf(false) }
    var aiPreviewWantsPlayback by remember { mutableStateOf(false) }
    var aiPreviewStartPositionMs by remember { mutableIntStateOf(0) }
    var aiOutputSettingsKey by remember { mutableStateOf<String?>(null) }
    var aiOutputProfileId by remember { mutableStateOf<String?>(null) }
    var aiOutputSegments by remember { mutableStateOf<List<AiProcessedSegment>>(emptyList()) }
    var aiAppendTargetProfileId by remember { mutableStateOf<String?>(null) }
    var aiAppendBaseSegments by remember { mutableStateOf<List<AiProcessedSegment>>(emptyList()) }
    var aiAppendRequested by remember { mutableStateOf(false) }
    var aiPendingDraftProfileId by remember { mutableStateOf<String?>(null) }
    var aiPendingDraftProfileName by remember { mutableStateOf<String?>(null) }
    var aiOutputStartMs by remember { mutableIntStateOf(0) }
    var aiOutputEndMs by remember { mutableIntStateOf(0) }
    var aiOutputSettings by remember { mutableStateOf<AiSeparationSettings?>(null) }
    var aiProcessingSettings by remember { mutableStateOf<AiSeparationSettings?>(null) }
    var aiProfileSelectedDuringProcessing by remember { mutableStateOf(false) }
    var restoreSavedAiProfileOnEntry by remember(uri) {
        mutableStateOf(openAiTab && aiAvailableOnDevice)
    }
    var aiResultsExpanded by remember { mutableStateOf(true) }
    var showHelpMenu by remember { mutableStateOf(false) }
    var showPlayerActionsMenu by remember { mutableStateOf(false) }
    var showRenameResultDialog by remember { mutableStateOf(false) }
    var resultRenameText by remember { mutableStateOf("") }
    var aiAdvancedSettingsExpanded by remember { mutableStateOf(false) }
    var aiSessionProcessingStats by remember { mutableStateOf<AiProcessingStats?>(null) }
    var aiOverlapSeconds by remember(context) {
        mutableFloatStateOf(initialAiSettings.overlapSeconds)
    }
    var aiWindowSeconds by remember(context) {
        mutableIntStateOf(initialAiSettings.windowSeconds)
    }
    var aiConfiguredThreadCount by remember(context) {
        mutableIntStateOf(initialAiSettings.threads.coerceAtMost(maxConfigurableAiThreads))
    }
    var aiCachedVariants by remember(uri) { mutableStateOf<List<AiSeparationVariant>>(emptyList()) }
    var aiResultsLoaded by remember(uri) { mutableStateOf(false) }
    var aiProgress by remember { mutableFloatStateOf(0f) }
    var aiEtaSeconds by remember { mutableLongStateOf(-1L) }
    var aiThreadCount by remember { mutableIntStateOf(0) }
    var aiEtaDeadlineMs by remember { mutableLongStateOf(0L) }
    var aiEtaTargetDeadlineMs by remember { mutableLongStateOf(0L) }
    var aiProgressStartedAtMs by remember { mutableLongStateOf(0L) }
    var aiLastDownloadAtMs by remember { mutableLongStateOf(0L) }
    var aiLastDownloadedBytes by remember { mutableLongStateOf(0L) }
    var aiSmoothedDownloadRate by remember { mutableFloatStateOf(0f) }
    var aiDownloadingModel by remember { mutableStateOf(false) }
    var aiDownloadedBytes by remember { mutableLongStateOf(0L) }
    var aiDownloadTotal by remember { mutableLongStateOf(AiVocalRemover.MODEL_SIZE_BYTES) }
    var aiWaitingForNetwork by remember { mutableStateOf(false) }
    var showAiDownloadConfirmation by remember { mutableStateOf(false) }
    var showDeleteAiConfirmation by remember { mutableStateOf(false) }
    var pendingProcessedSegmentDeletion by remember { mutableStateOf<Pair<String, AiProcessedSegment>?>(null) }
    var aiOutputFile by remember { mutableStateOf<File?>(null) }
    var aiVocalOutputFile by remember { mutableStateOf<File?>(null) }
    var musicIntensity by remember { mutableFloatStateOf(1f) }
    var vocalsIntensity by remember { mutableFloatStateOf(0f) }
    val aiQueueFailure = aiQueueFailures[uri]
    LaunchedEffect(aiQueueFailure) {
        if (aiQueueFailure != null) {
            val outOfMemoryMessage = context.getString(R.string.ai_not_enough_memory)
            onShowNotice(
                if (aiQueueFailure == AiProcessingQueue.OUT_OF_MEMORY_FAILURE) outOfMemoryMessage
                else context.getString(R.string.ai_separation_failed),
                true,
            )
            AiProcessingQueue.dismissFailure(uri)
        }
    }
    var exportInProgress by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember(title) { mutableStateOf(title) }
    var trackTags by remember(uri, trackTagsEdited, initialTrackTags) {
        mutableStateOf(initialTrackTags)
    }
    var trackTagsLoaded by remember(uri) { mutableStateOf(trackTagsEdited) }
    var renameTags by remember { mutableStateOf(AudioTags()) }

    fun openRenameDialog() {
        scope.launch {
            if (!trackTagsLoaded) {
                trackTags = withContext(Dispatchers.IO) {
                    AudioTagEditor.read(context, Uri.parse(uri))
                }
                trackTagsLoaded = true
            }
            renameText = title
            renameTags = trackTags
            showRenameDialog = true
        }
    }

    val aiProfilePreferences = remember(context) {
        context.getSharedPreferences("ai_profile_selection", Context.MODE_PRIVATE)
    }
    val trackPlaybackPreferences = remember(context) {
        context.getSharedPreferences("track_playback_state", Context.MODE_PRIVATE)
    }

    fun rememberAiProfileSelection(profileId: String) {
        aiProfilePreferences.edit().putString("last-profile:$uri", profileId).apply()
    }

    fun rememberTrackMode(mode: PlaybackMode) {
        if (mode == PlaybackMode.AI && !aiAvailableOnDevice) return
        trackPlaybackPreferences.edit()
            .putString("mode:$uri", mode.name)
            .apply()
    }

    fun rememberTrackRange(startMs: Int = loopStartMs, endMs: Int = loopEndMs) {
        if (!trackUiStateLoaded || startMs < 0 || endMs <= startMs) return
        trackPlaybackPreferences.edit()
            .putInt("range-start:$uri", startMs)
            .putInt("range-end:$uri", endMs)
            .apply()
    }

    fun rememberTrackPosition(position: Int = controller.positionMs) {
        if (!trackUiStateLoaded || durationMs <= 0) return
        val safePosition = position.coerceIn(0, (durationMs - 1).coerceAtLeast(0))
        trackPlaybackPreferences.edit().putInt("position:$uri", safePosition).apply()
    }

    fun setPitchValue(value: Int) {
        val nextPitch = value.coerceIn(-24, 24)
        pitchHalves = nextPitch
        val editor = trackPlaybackPreferences.edit().putInt("pitch:$uri", nextPitch)
        if (nextPitch != 0) {
            lastCustomPitchHalves = nextPitch
            editor.putInt("pitch-last-custom:$uri", nextPitch)
        }
        editor.apply()
        controller.setPitchHalves(nextPitch)
    }

    fun changePitch(direction: Int) {
        val nextPitch = pitchHalves + direction * pitchSettings.stepInQuarterTones
        setPitchValue(nextPitch)
    }

    fun togglePitch() {
        setPitchValue(if (pitchHalves == 0) lastCustomPitchHalves else 0)
    }

    fun setPlaybackSpeedValue(value: Int) {
        val nextSpeed = value.coerceIn(MIN_PLAYBACK_SPEED_PERCENT, MAX_PLAYBACK_SPEED_PERCENT)
        playbackSpeedPercent = nextSpeed
        val editor = trackPlaybackPreferences.edit().putInt("speed-percent:$uri", nextSpeed)
        if (nextSpeed != 100) {
            lastCustomPlaybackSpeedPercent = nextSpeed
            editor.putInt("speed-percent-last-custom:$uri", nextSpeed)
        }
        editor.apply()
        controller.setPlaybackSpeed(nextSpeed / 100f)
    }

    fun changePlaybackSpeed(direction: Int) {
        val nextSpeed = playbackSpeedPercent + direction * PLAYBACK_SPEED_STEP_PERCENT
        setPlaybackSpeedValue(nextSpeed)
    }

    fun togglePlaybackSpeed() {
        setPlaybackSpeedValue(if (playbackSpeedPercent == 100) lastCustomPlaybackSpeedPercent else 100)
    }

    fun isProfileBeingProcessed(profileId: String): Boolean =
        aiProcessing && activeQueueTask?.let { task ->
            task.id == profileId || task.combineWithProfileId == profileId
        } == true

    val normalizedExportSettings = exportSettings.normalized(AudioExporter.hasOpusEncoder())
    val suggestedOutputName = remember(title, normalizedExportSettings) {
        AudioExporter.suggestedFileName(title, normalizedExportSettings)
    }
    val suggestedAiMixName = remember(title, normalizedExportSettings) {
        title.substringBeforeLast('.', title) + "_AI_mix." + normalizedExportSettings.format.extension
    }

    fun currentAiSettings(): AiSeparationSettings =
        AiVocalRemover.settingsForDevice(
            context,
            AiVocalRemover.normalizeSettings(
                AiSeparationSettings(
                    overlapSeconds = aiOverlapSeconds,
                    windowSeconds = aiWindowSeconds,
                    threads = aiConfiguredThreadCount,
                ),
            ),
        )

    fun hasUnprocessedAudio(
        startMs: Int,
        endMs: Int,
        segments: List<AiProcessedSegment>,
    ): Boolean {
        if (endMs <= startMs) return false
        var cursor = startMs
        for (segment in segments.sortedBy { it.rangeStartMs }) {
            if (segment.rangeEndMs <= cursor || segment.rangeStartMs >= endMs) continue
            if (segment.rangeStartMs > cursor) return true
            cursor = maxOf(cursor, segment.rangeEndMs)
            if (cursor >= endMs) return false
        }
        return cursor < endMs
    }

    LaunchedEffect(aiWindowSeconds, aiConfiguredThreadCount) {
        val effectiveSettings = AiVocalRemover.settingsForDevice(
            context,
            AiSeparationSettings(
                overlapSeconds = aiOverlapSeconds,
                windowSeconds = aiWindowSeconds,
                threads = aiConfiguredThreadCount,
            ),
        )
        if (effectiveSettings.windowSeconds != aiWindowSeconds) {
            aiWindowSeconds = effectiveSettings.windowSeconds
        }
        if (effectiveSettings.threads != aiConfiguredThreadCount) {
            aiConfiguredThreadCount = effectiveSettings.threads
        }
    }

    LaunchedEffect(aiOverlapSeconds, aiWindowSeconds, aiConfiguredThreadCount) {
        AiVocalRemover.saveLastSettings(
            context,
            AiSeparationSettings(
                overlapSeconds = aiOverlapSeconds,
                windowSeconds = aiWindowSeconds,
                threads = aiConfiguredThreadCount,
            ),
        )
    }

    fun resetAiEstimate() {
        aiEtaSeconds = -1L
        aiEtaDeadlineMs = 0L
        aiEtaTargetDeadlineMs = 0L
        aiProgressStartedAtMs = 0L
        aiLastDownloadAtMs = 0L
        aiLastDownloadedBytes = 0L
        aiSmoothedDownloadRate = 0f
    }

    fun updateAiProgressEstimate(progress: Float) {
        val safeProgress = progress.coerceIn(0f, 1f)
        val now = SystemClock.elapsedRealtime()

        // Measure throughput over the whole run. A rate calculated from the last pair
        // of callbacks is unstable because model inference and per-chunk encoding emit
        // progress at different intervals.
        if (aiProgressStartedAtMs <= 0L) {
            aiProgressStartedAtMs = now
            aiEtaDeadlineMs = 0L // Discard the model-download estimate.
            aiEtaTargetDeadlineMs = 0L
            return
        }

        // Avoid producing a very large estimate from the first tiny progress values.
        if (safeProgress < 0.02f) return
        val elapsedMs = now - aiProgressStartedAtMs
        if (elapsedMs < 5_000L) return

        // Overall average throughput gives a much steadier prediction across chunk
        // boundaries and includes the time spent encoding each completed chunk.
        val remainingMs = (
            elapsedMs.toDouble() * (1.0 - safeProgress.toDouble()) /
                safeProgress.toDouble()
            ).toLong().coerceAtLeast(0L)
        val targetDeadlineMs = now + remainingMs

        if (aiEtaDeadlineMs <= 0L) {
            aiEtaDeadlineMs = targetDeadlineMs
        }
        // Keep the new prediction separate from the displayed deadline. The UI ticker
        // moves the displayed ETA toward this target at a bounded rate, so a delayed
        // progress callback cannot apply a minute-sized correction in one frame.
        aiEtaTargetDeadlineMs = targetDeadlineMs
    }

    fun updateAiDownloadEstimate(downloaded: Long, total: Long, waiting: Boolean) {
        val now = SystemClock.elapsedRealtime()
        aiEtaTargetDeadlineMs = 0L
        if (waiting) {
            aiEtaSeconds = -1L
            aiEtaDeadlineMs = 0L
            aiLastDownloadAtMs = now
            aiLastDownloadedBytes = downloaded
            return
        }
        val elapsedMs = now - aiLastDownloadAtMs
        val deltaBytes = downloaded - aiLastDownloadedBytes
        if (aiLastDownloadAtMs > 0L && elapsedMs >= 250L && deltaBytes > 0L) {
            val instantRate = deltaBytes * 1_000f / elapsedMs.toFloat()
            aiSmoothedDownloadRate = if (aiSmoothedDownloadRate <= 0f) {
                instantRate
            } else {
                aiSmoothedDownloadRate * 0.78f + instantRate * 0.22f
            }
            if (aiSmoothedDownloadRate > 0f) {
                val remaining = (total - downloaded).coerceAtLeast(0L) / aiSmoothedDownloadRate
                aiEtaDeadlineMs = now + (remaining * 1_000f).toLong()
            }
        }
        aiLastDownloadAtMs = now
        aiLastDownloadedBytes = downloaded
    }

    suspend fun createCurrentExportFile(outputDirectory: File): File {
        outputDirectory.mkdirs()
        if (!trackTagsLoaded) {
            trackTags = withContext(Dispatchers.IO) {
                AudioTagEditor.read(context, Uri.parse(uri))
            }
            trackTagsLoaded = true
        }
        val tagsToWrite = trackTags
        val settings = exportSettings.normalized(AudioExporter.hasOpusEncoder())

        var exportedFile: File? = null
        try {
            val result = if (selectedMode == PlaybackMode.AI) {
                if (durationMs <= 0 || loopEndMs <= loopStartMs) {
                    throw IllegalStateException(context.getString(R.string.export_range_outside_result))
                }
                AudioExporter.exportCompositeAiMixToFile(
                    context = context,
                    sourceUri = Uri.parse(uri),
                    sourceDurationMs = durationMs,
                    processedSegments = aiOutputSegments,
                    musicGain = musicIntensity,
                    vocalsGain = vocalsIntensity,
                    pitchHalves = pitchHalves,
                    outputDirectory = outputDirectory,
                    clipStartMs = loopStartMs,
                    clipEndMs = loopEndMs,
                    exportSettings = settings,
                    smartVocalPitch = pitchSettings.smartVocalPitch,
                )
            } else {
                val encoded = AudioExporter.exportToFile(
                    context = context,
                    sourceUri = Uri.parse(uri),
                    inputName = title,
                    intensity = if (selectedMode == PlaybackMode.LIVE) reductionIntensity else 0f,
                    pitchHalves = pitchHalves,
                    bitrateSourceUri = Uri.parse(uri),
                    exportSettings = settings,
                    clipStartMs = loopStartMs,
                    clipEndMs = loopEndMs.takeIf { it > 0 },
                )
                if (encoded.parentFile?.canonicalFile == outputDirectory.canonicalFile) {
                    encoded
                } else {
                    val copied = File.createTempFile(
                        "ReVocal_Processed_",
                        "." + encoded.extension,
                        outputDirectory,
                    )
                    try {
                        withContext(Dispatchers.IO) {
                            encoded.copyTo(copied, overwrite = true)
                        }
                    } catch (error: Exception) {
                        copied.delete()
                        throw error
                    } finally {
                        encoded.delete()
                    }
                    copied
                }
            }
            exportedFile = result
            if (tagsToWrite.hasAny) {
                withContext(Dispatchers.IO) {
                    AudioTagEditor.write(result, tagsToWrite)
                }
            }
            return result
        } catch (error: Exception) {
            exportedFile?.delete()
            throw error
        }
    }

    fun shareCurrentAudio() {
        if (exportInProgress || aiProcessing) return
        scope.launch {
            exportInProgress = true
            try {
                val shareDirectory = File(context.cacheDir, "ai-share").apply { mkdirs() }
                shareDirectory.listFiles()?.forEach { oldFile ->
                    if (System.currentTimeMillis() - oldFile.lastModified() > SHARE_FILE_MAX_AGE_MS) {
                        oldFile.delete()
                    }
                }
                val sharedFile = createCurrentExportFile(shareDirectory)
                val shareUri = FileProvider.getUriForFile(
                    context,
                    context.packageName + ".fileprovider",
                    sharedFile,
                )
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "audio/*"
                    putExtra(Intent.EXTRA_STREAM, shareUri)
                    clipData = ClipData.newUri(
                        context.contentResolver,
                        if (selectedMode == PlaybackMode.AI) "Mixed AI track" else "Processed audio",
                        shareUri,
                    )
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val chooser = Intent.createChooser(
                    sendIntent,
                    context.getString(if (selectedMode == PlaybackMode.AI) R.string.share_mixed_ai_track else R.string.share_processed_audio),
                )
                context.startActivity(chooser)
                onShowNotice(context.getString(R.string.audio_ready_to_share), false)
            } catch (error: Exception) {
                AppLogger.e("Player", "Could not prepare audio for sharing", error)
                onShowNotice(context.getString(R.string.share_audio_error), true)
            } finally {
                // Keep the shared file available until the receiving app opens it.
                exportInProgress = false
            }
        }
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("audio/*")
    ) { destinationUri ->
        if (destinationUri != null) {
            scope.launch {
                exportInProgress = true
                var tempFile: File? = null
                try {
                    tempFile = createCurrentExportFile(context.cacheDir)
                    val fileToCopy = tempFile
                    withContext(Dispatchers.IO) {
                        val output = context.contentResolver.openOutputStream(
                            destinationUri,
                            "wt",
                        ) ?: throw IllegalStateException("Could not open the destination file.")
                        output.use { stream ->
                            fileToCopy.inputStream().use { input ->
                                input.copyTo(stream)
                            }
                        }
                    }
                    onShowNotice(
                        context.getString(R.string.processed_copy_saved_as, tempFile.extension),
                        false,
                    )
                } catch (error: Exception) {
                    AppLogger.e("Player", "Could not export processed audio", error)
                    onShowNotice(context.getString(R.string.export_failed), true)
                } finally {
                    tempFile?.delete()
                    exportInProgress = false
                }
            }
        }
    }

    fun syncPlaybackTimeline() {
        val previousDuration = durationMs
        val previousStart = loopStartMs
        val previousEnd = loopEndMs.takeIf { it > 0 } ?: previousDuration
        val nextDuration = controller.durationMs.coerceAtLeast(0)
        durationMs = nextDuration
        if (nextDuration > 0) {
            val minimumSpan = minOf(MIN_PLAYBACK_LOOP_MS, nextDuration)
            val startIsPinned = previousStart <= 0
            val endIsPinned = previousEnd <= 0 ||
                (previousDuration > 0 && previousEnd >= previousDuration)
            val requestedStart = if (startIsPinned) 0 else previousStart.coerceIn(0, nextDuration)
            val requestedEnd = if (endIsPinned) nextDuration else previousEnd.coerceIn(0, nextDuration)
            var nextStart = requestedStart.coerceIn(0, (nextDuration - minimumSpan).coerceAtLeast(0))
            var nextEnd = requestedEnd.coerceIn(nextStart + minimumSpan, nextDuration)
            if (nextEnd - nextStart < minimumSpan) {
                if (startIsPinned) nextEnd = (nextStart + minimumSpan).coerceAtMost(nextDuration)
                else nextStart = (nextEnd - minimumSpan).coerceAtLeast(0)
            }
            loopStartMs = nextStart
            loopEndMs = nextEnd
            controller.setPlaybackLoopRange(nextStart, nextEnd)
            rememberTrackRange(nextStart, nextEnd)
        }
        val visibleEnd = loopEndMs.takeIf { it > 0 } ?: nextDuration
        positionMs = controller.positionMs.coerceIn(
            loopStartMs.coerceAtMost(visibleEnd),
            visibleEnd.coerceAtLeast(loopStartMs),
        )
        isPlaying = controller.isPlaying
    }

    LaunchedEffect(uri) {
        trackUiStateLoaded = false
        val modeKey = "mode:$uri"
        val hadSavedMode = trackPlaybackPreferences.contains(modeKey)
        val savedMode = trackPlaybackPreferences.getString(modeKey, null)
            ?.let { saved -> PlaybackMode.entries.firstOrNull { it.name == saved } }
        val preferredMode = when {
            openAiTab && aiAvailableOnDevice -> PlaybackMode.AI
            savedMode == PlaybackMode.AI && !aiAvailableOnDevice -> PlaybackMode.LIVE
            savedMode != null -> savedMode
            else -> PlaybackMode.LIVE
        }
        selectedMode = preferredMode
        if (!hadSavedMode || (openAiTab && aiAvailableOnDevice)) {
            rememberTrackMode(preferredMode)
        }

        loopStartMs = trackPlaybackPreferences.getInt("range-start:$uri", 0).coerceAtLeast(0)
        loopEndMs = trackPlaybackPreferences.getInt("range-end:$uri", 0).coerceAtLeast(0)
        val savedPitch = trackPlaybackPreferences.getInt("pitch:$uri", 0).coerceIn(-24, 24)
        pitchHalves = savedPitch
        lastCustomPitchHalves = trackPlaybackPreferences
            .getInt("pitch-last-custom:$uri", savedPitch)
            .coerceIn(-24, 24)
            .let { if (it != 0) it else savedPitch }
        val savedSpeed = trackPlaybackPreferences.getInt("speed-percent:$uri", 100)
            .coerceIn(MIN_PLAYBACK_SPEED_PERCENT, MAX_PLAYBACK_SPEED_PERCENT)
        playbackSpeedPercent = savedSpeed
        lastCustomPlaybackSpeedPercent = trackPlaybackPreferences
            .getInt("speed-percent-last-custom:$uri", savedSpeed)
            .coerceIn(MIN_PLAYBACK_SPEED_PERCENT, MAX_PLAYBACK_SPEED_PERCENT)
            .let { if (it != 100) it else savedSpeed }
        restoreSavedAiProfileOnEntry = preferredMode == PlaybackMode.AI && aiAvailableOnDevice
        trackUiStateLoaded = true

        val savedPosition = trackPlaybackPreferences.getInt("position:$uri", 0).coerceAtLeast(0)
        val restoredPosition = if (loopEndMs > loopStartMs) {
            savedPosition.coerceIn(loopStartMs, (loopEndMs - 1).coerceAtLeast(loopStartMs))
        } else {
            savedPosition
        }

        durationMs = 0
        positionMs = 0
        controller.resetPlaybackLoopRange()
        // Release the previous track's AI composition before restoring this track's
        // parameters. Otherwise the setters can rebuild the old composition during
        // track navigation, using stale segment URIs and durations.
        controller.open(uri, startPositionMs = restoredPosition, playWhenReady = false) {
            syncPlaybackTimeline()
        }
        controller.setPitchHalves(pitchHalves)
        controller.setPlaybackSpeed(playbackSpeedPercent / 100f)
    }

    LaunchedEffect(uri) {
        var lastUiRefreshMs = 0L
        var lastPositionSaveMs = 0L
        while (true) {
            controller.enforcePlaybackLoop()
            val now = SystemClock.elapsedRealtime()
            if (now - lastUiRefreshMs >= 200L) {
                if (!isSeeking) {
                    val visibleEnd = loopEndMs.takeIf { it > 0 } ?: durationMs
                    positionMs = controller.positionMs.coerceIn(
                        loopStartMs.coerceAtMost(visibleEnd),
                        visibleEnd.coerceAtLeast(loopStartMs),
                    )
                }
                isPlaying = controller.isPlaying
                lastUiRefreshMs = now
            }
            if (now - lastPositionSaveMs >= 1_000L) {
                rememberTrackPosition()
                lastPositionSaveMs = now
            }
            delay(PLAYBACK_LOOP_CHECK_INTERVAL_MS)
        }
    }

    LaunchedEffect(visible) {
        if (!visible) {
            controller.pause()
            isPlaying = false
            aiPreviewWantsPlayback = false
            view.keepScreenOn = false
        }
    }

    LaunchedEffect(view, isPlaying, aiProcessing, visible) {
        if (visible) view.keepScreenOn = isPlaying || aiProcessing
    }

    BackHandler(enabled = visible, onBack = onBack)

    DisposableEffect(view, visible) {
        onDispose {
            if (visible) view.keepScreenOn = false
        }
    }

    LaunchedEffect(aiProcessing) {
        var lastTickAtMs = SystemClock.elapsedRealtime()
        while (aiProcessing) {
            val now = SystemClock.elapsedRealtime()
            val elapsedSinceTickMs = (now - lastTickAtMs).coerceAtLeast(0L)
            lastTickAtMs = now

            val displayedDeadlineMs = aiEtaDeadlineMs
            val targetDeadlineMs = aiEtaTargetDeadlineMs
            if (displayedDeadlineMs > 0L && targetDeadlineMs > 0L) {
                // Correct by at most two extra seconds per second of wall-clock time.
                // elapsedSinceTickMs is already milliseconds; cap one delayed tick
                // so a scheduler pause cannot cause a large visible jump.
                // The normal countdown still removes one second independently.
                val maxCorrectionMs = (elapsedSinceTickMs * 5L).coerceAtMost(10_000L)
                val correctionMs = (targetDeadlineMs - displayedDeadlineMs)
                    .coerceIn(-maxCorrectionMs, maxCorrectionMs)
                if (correctionMs != 0L) {
                    aiEtaDeadlineMs = displayedDeadlineMs + correctionMs
                }
            }

            val deadline = aiEtaDeadlineMs
            aiEtaSeconds = if (deadline > 0L) {
                ((deadline - now) / 1_000L).coerceAtLeast(0L)
            } else {
                -1L
            }
            delay(1_000L)
        }
        aiEtaSeconds = -1L
    }

    DisposableEffect(uri) {
        onDispose {
            rememberTrackPosition()
            // AI processing is owned by the application queue and survives this screen.
            controller.release()
        }
    }

    fun openSourceMode(mode: PlaybackMode, rememberSelection: Boolean = true) {
        if (mode != PlaybackMode.AI) aiSessionProcessingStats = null
        val startPosition = controller.positionMs
        val resumePlayback = controller.playWhenReady
        if (aiProcessing) {
            aiPreviewActive = false
            aiPreviewWantsPlayback = resumePlayback
        }
        selectedMode = mode
        if (rememberSelection) rememberTrackMode(mode)
        controller.setVocalReduction(
            if (mode == PlaybackMode.LIVE) reductionIntensity else 0f,
        )
        controller.open(
            uri = uri,
            startPositionMs = startPosition,
            playWhenReady = resumePlayback,
        ) {
            syncPlaybackTimeline()
        }
    }

    fun openAiComposite(
        segments: List<AiProcessedSegment>,
        startPositionMs: Int,
        resumePlayback: Boolean,
    ) {
        val validSegments = AiVocalRemover.normalizeProcessedSegments(segments, durationMs)
        if (validSegments != segments.sortedBy { it.rangeStartMs }) {
            AppLogger.w(
                "AI",
                "Normalized AI intervals for source track: input=${segments.size} " +
                    "usable=${validSegments.size} sourceDurationMs=$durationMs",
            )
        }
        aiOutputSegments = validSegments
        aiOutputFile = validSegments.firstOrNull()?.files?.music
        aiVocalOutputFile = validSegments.firstOrNull()?.files?.vocals
        aiOpenedMusicPaths = validSegments.map { it.files.music.absolutePath }
        aiOpenedVocalsPaths = validSegments.map { it.files.vocals.absolutePath }
        controller.setVocalReduction(0f)
        if (validSegments.isEmpty()) {
            controller.open(
                uri = uri,
                startPositionMs = startPositionMs,
                playWhenReady = resumePlayback,
            ) {
                syncPlaybackTimeline()
            }
            return
        }
        controller.setStemVolumes(musicIntensity, vocalsIntensity)
        controller.openComposite(
            timelineUri = uri,
            sourceDurationMs = durationMs,
            segments = validSegments,
            startPositionMs = startPositionMs,
            playWhenReady = resumePlayback,
            onError = { error ->
                AppLogger.e("Player", "Could not open the composite AI timeline", error)
                controller.pause()
                aiPreviewWantsPlayback = false
                isPlaying = false
                onShowNotice(context.getString(R.string.playback_stems_failed), true)
            },
        ) {
            syncPlaybackTimeline()
        }
    }

    fun buildAiPreviewSegments(task: AiQueueTask): List<AiProcessedSegment> {
        val pairCount = minOf(task.previewMusicPaths.size, task.previewVocalsPaths.size)
        if (pairCount == 0) return emptyList()
        val settings = AiSeparationSettings(task.overlapSeconds, task.windowSeconds, task.threads)
        val musicDurations = task.previewMusicDurationsUs
        val vocalsDurations = task.previewVocalsDurationsUs
        if ((musicDurations.size != pairCount || vocalsDurations.size != pairCount) && pairCount > 1) {
            AppLogger.w("AI", "Preview segment durations are incomplete; waiting for the next preview update.")
            return emptyList()
        }
        var cursorMs = task.previewStartMs
        val result = mutableListOf<AiProcessedSegment>()
        for (index in 0 until pairCount) {
            val musicFile = File(task.previewMusicPaths[index])
            val vocalsFile = File(task.previewVocalsPaths[index])
            if (!musicFile.isFile || !vocalsFile.isFile) break
            val durationUs = if (musicDurations.size == pairCount && vocalsDurations.size == pairCount) {
                minOf(musicDurations[index], vocalsDurations[index])
            } else {
                task.previewDurationMs.toLong() * 1_000L
            }
            val pieceDurationMs = (durationUs / 1_000L).coerceAtLeast(1L)
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val endMs = minOf(task.clipEndMs, cursorMs + pieceDurationMs)
            if (endMs <= cursorMs) break
            result += AiProcessedSegment(
                id = "preview-${task.id}-$index",
                files = com.freetushkan.revocal.audio.AiSeparationFiles(musicFile, vocalsFile),
                sourceStartMs = cursorMs,
                sourceEndMs = endMs,
                rangeStartMs = cursorMs,
                rangeEndMs = endMs,
                settings = settings,
            )
            cursorMs = endMs
            if (cursorMs >= task.clipEndMs) break
        }
        return result
    }

    fun openAiStems(
        musicFiles: List<File>,
        vocalsFiles: List<File>,
        segmentStartMs: Int,
        segmentEndMs: Int,
        startPositionMs: Int,
        resumePlayback: Boolean,
        musicSegmentDurationsUs: List<Long> = emptyList(),
        vocalsSegmentDurationsUs: List<Long> = emptyList(),
    ) {
        if (musicFiles.isEmpty() || musicFiles.size != vocalsFiles.size) {
            openAiComposite(emptyList(), startPositionMs, resumePlayback)
            return
        }
        val count = musicFiles.size
        val settings = currentAiSettings()
        var cursorMs = segmentStartMs
        val segments = mutableListOf<AiProcessedSegment>()
        for (index in musicFiles.indices) {
            val musicFile = musicFiles[index]
            val vocalsFile = vocalsFiles[index]
            if (!musicFile.isFile || !vocalsFile.isFile) break
            val durationUs = if (musicSegmentDurationsUs.size == count &&
                vocalsSegmentDurationsUs.size == count
            ) {
                minOf(musicSegmentDurationsUs[index], vocalsSegmentDurationsUs[index])
            } else {
                (segmentEndMs - segmentStartMs).toLong() * 1_000L
            }
            val durationMs = (durationUs / 1_000L).coerceAtLeast(1L)
                .coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val endMs = if (count == 1) segmentEndMs else minOf(segmentEndMs, cursorMs + durationMs)
            if (endMs <= cursorMs) break
            segments += AiProcessedSegment(
                id = "preview-open-${index}-${musicFile.name}",
                files = com.freetushkan.revocal.audio.AiSeparationFiles(musicFile, vocalsFile),
                sourceStartMs = cursorMs,
                sourceEndMs = endMs,
                rangeStartMs = cursorMs,
                rangeEndMs = endMs,
                settings = settings,
            )
            cursorMs = endMs
            if (cursorMs >= segmentEndMs) break
        }
        openAiComposite(segments, startPositionMs, resumePlayback)
    }

    fun stopAiPlaybackAfterFailure() {
        if (selectedMode == PlaybackMode.AI) {
            controller.release()
            isPlaying = false
            positionMs = controller.positionMs
            isSeeking = false
        }
    }

    LaunchedEffect(activeQueueTask?.id, aiAvailableOnDevice) {
        val task = activeQueueTask ?: return@LaunchedEffect
        if (!aiAvailableOnDevice) {
            AppLogger.w("AI", "Canceled queued AI task because this device is below the RAM requirement.")
            AiProcessingQueue.cancel(context, task.id)
            selectedMode = PlaybackMode.LIVE
            return@LaunchedEffect
        }
        if (aiQueueTaskId != task.id) {
            aiQueueTaskId = task.id
            aiProcessing = true
            restoreSavedAiProfileOnEntry = false
            selectedMode = PlaybackMode.AI
            val taskSettings = AiSeparationSettings(task.overlapSeconds, task.windowSeconds, task.threads)
            aiProcessingSettings = taskSettings
            if (task.combineWithProfileId != null) {
                aiAppendTargetProfileId = task.combineWithProfileId
                if (aiAppendBaseSegments.isEmpty()) {
                    aiAppendBaseSegments = aiCachedVariants.firstOrNull {
                        it.id == task.combineWithProfileId
                    }?.processedSegments.orEmpty()
                }
                aiOutputProfileId = task.combineWithProfileId
            } else {
                aiOutputSettings = taskSettings
                aiOutputSettingsKey = task.settingsKey
                aiOutputProfileId = task.id
                aiOutputFile = null
                aiVocalOutputFile = null
                aiOutputSegments = emptyList()
                aiAppendTargetProfileId = null
                aiAppendBaseSegments = emptyList()
                aiOutputStartMs = task.clipStartMs
                aiOutputEndMs = task.clipEndMs
            }
            aiOverlapSeconds = task.overlapSeconds
            aiWindowSeconds = task.windowSeconds
            aiConfiguredThreadCount = task.threads
            loopStartMs = task.clipStartMs
            loopEndMs = task.clipEndMs
            if (durationMs > 0) controller.setPlaybackLoopRange(loopStartMs, loopEndMs)
            aiPreviewActive = true
            aiPreviewWantsPlayback = false
            aiPreviewStartPositionMs = task.clipStartMs
            aiProfileSelectedDuringProcessing = false
            aiCancelRequested = false
            controller.pause()
            isPlaying = false
        }
    }

    LaunchedEffect(activeQueueTask) {
        val task = activeQueueTask
        if (task != null) {
            aiProgress = maxOf(aiProgress, task.progress)
            aiDownloadingModel = task.downloadingModel
            aiDownloadedBytes = task.downloadedBytes
            aiDownloadTotal = task.downloadTotalBytes
            aiWaitingForNetwork = task.waitingForNetwork
            aiThreadCount = task.threadCount
            if (task.downloadingModel) {
                updateAiDownloadEstimate(aiDownloadedBytes, aiDownloadTotal, aiWaitingForNetwork)
            } else if (task.status == AiQueueStatus.PROCESSING) {
                updateAiProgressEstimate(aiProgress)
            }

            val previewSegments = buildAiPreviewSegments(task)
            aiPreviewMusicFiles = previewSegments.map { it.files.music }
            aiPreviewVocalsFiles = previewSegments.map { it.files.vocals }
            aiPreviewDurationMs = previewSegments.sumOf {
                (it.rangeEndMs - it.rangeStartMs).coerceAtLeast(0)
            }
            aiPreviewStartPositionMs = task.clipStartMs

            if (selectedMode == PlaybackMode.AI && aiPreviewActive && previewSegments.isNotEmpty()) {
                val combinedSegments = if (task.combineWithProfileId != null) {
                    AiVocalRemover.overlayProcessedSegments(aiAppendBaseSegments, previewSegments)
                } else {
                    previewSegments
                }
                if (combinedSegments != aiOutputSegments) {
                    val current = controller.positionMs
                    val previewPosition = current.takeIf {
                        it in 0 until durationMs
                    } ?: task.clipStartMs
                    if (task.combineWithProfileId == null) {
                        aiOutputSettings = AiSeparationSettings(
                            task.overlapSeconds,
                            task.windowSeconds,
                            task.threads,
                        )
                        aiOutputSettingsKey = task.settingsKey
                        aiOutputProfileId = task.id
                    }
                    aiOutputStartMs = combinedSegments.minOf { it.rangeStartMs }
                    aiOutputEndMs = combinedSegments.maxOf { it.rangeEndMs }
                    openAiComposite(
                        segments = combinedSegments,
                        startPositionMs = previewPosition,
                        resumePlayback = aiPreviewWantsPlayback,
                    )
                }
            }
        } else if (aiQueueTaskId != null && aiProcessing) {
            val wasCancelled = aiCancelRequested
            val finishedTaskId = aiQueueTaskId
            val appendProfileId = aiAppendTargetProfileId
            val shouldResume = aiPreviewWantsPlayback && visible
            aiProcessing = false
            aiQueueTaskId = null
            aiDownloadingModel = false
            aiWaitingForNetwork = false
            aiEtaSeconds = -1L
            aiThreadCount = 0
            aiPreviewActive = false

            if (wasCancelled) {
                val fallbackSegments = if (appendProfileId != null) {
                    aiAppendBaseSegments
                } else {
                    emptyList()
                }
                aiOutputProfileId = appendProfileId
                if (appendProfileId == null) {
                    aiOutputFile = null
                    aiVocalOutputFile = null
                    aiOutputSettingsKey = null
                    aiOutputSettings = null
                }
                openAiComposite(
                    segments = fallbackSegments,
                    startPositionMs = controller.positionMs,
                    resumePlayback = shouldResume,
                )
                restoreSavedAiProfileOnEntry = false
                onShowNotice(context.getString(R.string.ai_processing_canceled), false)
            } else if (selectedMode == PlaybackMode.AI) {
                val cachedVariants = withContext(Dispatchers.IO) {
                    AiVocalRemover.findCachedVariants(context, Uri.parse(uri))
                }
                aiCachedVariants = cachedVariants
                val wantedProfileId = appendProfileId ?: if (aiProfileSelectedDuringProcessing) {
                    aiOutputProfileId
                } else {
                    finishedTaskId
                }
                val readyVariant = cachedVariants.firstOrNull { it.id == wantedProfileId }
                    ?: cachedVariants.firstOrNull { it.id == finishedTaskId }
                if (readyVariant != null) {
                    aiOutputFile = readyVariant.files.music
                    aiVocalOutputFile = readyVariant.files.vocals
                    aiOutputSettings = readyVariant.settings
                    aiOutputSettingsKey = AiVocalRemover.settingsKey(readyVariant.settings)
                    aiOutputProfileId = readyVariant.id
                    aiOutputStartMs = readyVariant.startMs
                    aiOutputEndMs = readyVariant.endMs
                    aiOutputSegments = readyVariant.processedSegments
                    // The task already ran for the A-B range selected by the user.
                    // Do not replace it with the full extent of a composite saved result.
                    if (durationMs > 0) {
                        val minimumSpan = minOf(MIN_PLAYBACK_LOOP_MS, durationMs)
                        loopStartMs = loopStartMs.coerceIn(
                            0,
                            (durationMs - minimumSpan).coerceAtLeast(0),
                        )
                        loopEndMs = loopEndMs.coerceIn(loopStartMs + minimumSpan, durationMs)
                        controller.setPlaybackLoopRange(loopStartMs, loopEndMs)
                        rememberTrackRange(loopStartMs, loopEndMs)
                    }
                    rememberAiProfileSelection(readyVariant.id)
                    val selectedPosition = controller.positionMs.coerceIn(
                        loopStartMs,
                        (loopEndMs - 1).coerceAtLeast(loopStartMs),
                    )
                    openAiComposite(
                        segments = readyVariant.processedSegments,
                        startPositionMs = selectedPosition,
                        resumePlayback = shouldResume,
                    )
                } else {
                    aiOutputFile = null
                    aiVocalOutputFile = null
                    aiOutputSettings = null
                    aiOutputSettingsKey = null
                    aiOutputProfileId = null
                    openAiComposite(emptyList(), controller.positionMs, shouldResume)
                }
            }

            aiAppendTargetProfileId = null
            aiAppendBaseSegments = emptyList()
            aiAppendRequested = false
            aiPendingDraftProfileId = null
            aiPendingDraftProfileName = null
            aiCancelRequested = false
            aiProgress = 0f
            aiProcessingSettings = null
            aiProfileSelectedDuringProcessing = false
            aiPreviewWantsPlayback = false
            aiPreviewMusicFiles = emptyList()
            aiPreviewVocalsFiles = emptyList()
            aiPreviewDurationMs = 0
            aiOpenedMusicPaths = emptyList()
            aiOpenedVocalsPaths = emptyList()
        }
    }

    fun startAiSeparation(
        skipDownloadConfirmation: Boolean = false,
        addToCurrent: Boolean = false,
        draftProfileId: String? = null,
        draftProfileName: String? = null,
    ) {
        if (!aiAvailableOnDevice || aiProcessing) {
            if (!aiAvailableOnDevice) selectedMode = PlaybackMode.LIVE
            return
        }

        val requestedSettings = currentAiSettings()
        AiVocalRemover.saveLastSettings(context, requestedSettings)
        val clipStart = loopStartMs.coerceAtLeast(0)
        val clipEnd = loopEndMs.coerceAtLeast(clipStart + 1)
        if (durationMs <= 0 || clipEnd <= clipStart) return

        val appendTarget = if (addToCurrent) {
            aiOutputProfileId?.takeIf { id -> aiCachedVariants.any { it.id == id && !it.isDraft } }
        } else {
            null
        }
        var requestedDraftProfileId = draftProfileId
        var requestedDraftProfileName = draftProfileName
        if (!addToCurrent && requestedDraftProfileId == null &&
            aiResultsLoaded && aiCachedVariants.isEmpty()
        ) {
            val runNumberKey = "next-run:$uri"
            val runNumber = aiProfilePreferences.getInt(runNumberKey, 1).coerceAtLeast(1)
            aiProfilePreferences.edit().putInt(runNumberKey, runNumber + 1).apply()
            val dateTime = java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm",
                language.locale(),
            ).format(java.util.Date())
            val generatedName = context.getString(R.string.ai_run_name, runNumber, dateTime)
            val draft = createAiDraftVariant(
                context = context,
                id = java.util.UUID.randomUUID().toString(),
                name = generatedName,
                settings = requestedSettings,
                startMs = clipStart,
                endMs = clipEnd,
            )
            aiCachedVariants = listOf(draft) + aiCachedVariants
            aiResultsExpanded = true
            aiOutputProfileId = draft.id
            aiOutputSettingsKey = AiVocalRemover.settingsKey(requestedSettings)
            aiOutputSettings = requestedSettings
            aiOutputStartMs = clipStart
            aiOutputEndMs = clipEnd
            aiOutputSegments = emptyList()
            requestedDraftProfileId = draft.id
            requestedDraftProfileName = generatedName
        }
        val draftTarget = requestedDraftProfileId?.takeIf { id ->
            !addToCurrent && aiCachedVariants.any { it.id == id && it.isDraft }
        }
        if (requestedDraftProfileId != null && draftTarget == null) return
        if (addToCurrent && !hasUnprocessedAudio(clipStart, clipEnd, aiOutputSegments)) {
            return
        }
        if (addToCurrent && appendTarget == null) {
            onShowNotice(context.getString(R.string.select_result_to_append), true)
            return
        }

        if (!skipDownloadConfirmation &&
            AiVocalRemover.requiresModelDownloadConfirmation(context)
        ) {
            aiAppendRequested = addToCurrent
            aiPendingDraftProfileId = draftTarget
            aiPendingDraftProfileName = requestedDraftProfileName
            showAiDownloadConfirmation = true
            return
        }

        val baseVariant = appendTarget?.let { id -> aiCachedVariants.firstOrNull { it.id == id } }
        if (appendTarget != null && baseVariant == null) {
            onShowNotice(context.getString(R.string.select_result_to_append), true)
            return
        }

        val startPosition = controller.positionMs
        val resumePlayback = controller.playWhenReady || aiPreviewWantsPlayback
        val profileName = requestedDraftProfileName?.takeIf { it.isNotBlank() } ?: run {
            val runNumberKey = "next-run:$uri"
            val runNumber = aiProfilePreferences.getInt(runNumberKey, aiCachedVariants.size + 1)
                .coerceAtLeast(1)
            aiProfilePreferences.edit().putInt(runNumberKey, runNumber + 1).apply()
            val dateTime = java.text.SimpleDateFormat(
                "yyyy-MM-dd HH:mm",
                language.locale(),
            ).format(java.util.Date())
            context.getString(R.string.ai_run_name, runNumber, dateTime)
        }

        aiAppendTargetProfileId = appendTarget
        aiAppendBaseSegments = baseVariant?.processedSegments.orEmpty()
        aiAppendRequested = false
        aiPendingDraftProfileId = null
        aiPendingDraftProfileName = null
        selectedMode = PlaybackMode.AI
        aiProcessing = true
        aiCancelRequested = false
        aiSessionProcessingStats = null
        aiAdvancedSettingsExpanded = false
        aiThreadCount = 0
        aiProcessingSettings = requestedSettings
        aiProfileSelectedDuringProcessing = false
        aiPreviewMusicFiles = emptyList()
        aiPreviewVocalsFiles = emptyList()
        aiOpenedMusicPaths = emptyList()
        aiOpenedVocalsPaths = emptyList()
        aiPreviewDurationMs = 0
        aiPreviewActive = true
        aiPreviewWantsPlayback = resumePlayback
        aiPreviewStartPositionMs = startPosition.coerceIn(clipStart, (clipEnd - 1).coerceAtLeast(clipStart))
        aiDownloadingModel = !AiVocalRemover.isModelReady(context)
        aiDownloadedBytes = 0L
        aiDownloadTotal = AiVocalRemover.MODEL_SIZE_BYTES
        aiWaitingForNetwork = false
        aiProgress = 0f
        resetAiEstimate()
        controller.pause()
        controller.setPlaybackLoopRange(clipStart, clipEnd)
        isPlaying = false

        if (appendTarget == null) {
            aiOutputSettingsKey = AiVocalRemover.settingsKey(requestedSettings)
            aiOutputSettings = requestedSettings
            aiOutputProfileId = null
            aiOutputStartMs = clipStart
            aiOutputEndMs = clipEnd
            openAiComposite(emptyList(), startPosition, resumePlayback = false)
        } else {
            aiOutputProfileId = appendTarget
            openAiComposite(aiAppendBaseSegments, startPosition, resumePlayback = false)
        }

        aiQueueTaskId = AiProcessingQueue.enqueue(
            context = context,
            sourceUri = Uri.parse(uri),
            title = title,
            settings = requestedSettings,
            sourceDurationMs = durationMs,
            clipStartMs = clipStart,
            clipEndMs = clipEnd,
            profileName = profileName,
            combineWithProfileId = appendTarget,
            requestedProfileId = draftTarget,
        )
        if (appendTarget == null) aiOutputProfileId = aiQueueTaskId
    }

    fun cancelAiSeparation() {
        if (!aiProcessing || aiCancelRequested) return
        aiCancelRequested = true
        val taskId = aiQueueTaskId ?: return
        AiProcessingQueue.cancel(context, taskId)
    }

    fun selectAiMode() {
        if (selectedMode == PlaybackMode.AI) return

        val currentPosition = controller.positionMs
        val resumePlayback = controller.playWhenReady
        controller.pause()
        isPlaying = false
        selectedMode = PlaybackMode.AI
        rememberTrackMode(PlaybackMode.AI)
        aiPreviewWantsPlayback = resumePlayback
        controller.setVocalReduction(0f)
        aiSessionProcessingStats = null
        aiAdvancedSettingsExpanded = false

        if (aiProcessing) {
            aiProfileSelectedDuringProcessing = false
            aiPreviewActive = true
            val task = activeQueueTask
            val previewSegments = task?.let(::buildAiPreviewSegments).orEmpty()
            val visibleSegments = if (task?.combineWithProfileId != null) {
                AiVocalRemover.overlayProcessedSegments(aiAppendBaseSegments, previewSegments)
            } else {
                previewSegments
            }
            val fallbackSegments = if (visibleSegments.isNotEmpty()) {
                visibleSegments
            } else if (task?.combineWithProfileId != null) {
                aiAppendBaseSegments
            } else {
                emptyList()
            }
            val previewPosition = currentPosition.coerceIn(
                0,
                (durationMs - 1).coerceAtLeast(0),
            )
            openAiComposite(fallbackSegments, previewPosition, resumePlayback)
            return
        }

        aiPreviewActive = false
        restoreSavedAiProfileOnEntry = true
        // Saved intervals are restored asynchronously; until then AI mode plays the original.
        openAiComposite(emptyList(), currentPosition, resumePlayback)
    }

    fun selectCachedAiVariant(
        variant: AiSeparationVariant,
        preferredStartPositionMs: Int? = null,
        rememberMode: Boolean = true,
    ) {
        if (exportInProgress) return
        if (aiProcessing) aiProfileSelectedDuringProcessing = true
        val shouldResume = controller.playWhenReady || aiPreviewWantsPlayback
        val positionBeforeSelection = preferredStartPositionMs ?: controller.positionMs
        aiPreviewActive = false
        aiPreviewWantsPlayback = shouldResume
        val selectedSettings = AiVocalRemover.settingsForDevice(context, variant.settings)
        aiOverlapSeconds = selectedSettings.overlapSeconds
        aiWindowSeconds = selectedSettings.windowSeconds
        aiConfiguredThreadCount = selectedSettings.threads.coerceAtMost(maxConfigurableAiThreads)
        val effectiveSelectedSettings = selectedSettings.copy(threads = aiConfiguredThreadCount)
        AiVocalRemover.saveLastSettings(context, effectiveSelectedSettings)
        if (rememberMode) rememberTrackMode(PlaybackMode.AI)
        aiOutputFile = variant.files.music.takeUnless { variant.isDraft }
        aiVocalOutputFile = variant.files.vocals.takeUnless { variant.isDraft }
        aiOutputSettingsKey = AiVocalRemover.settingsKey(effectiveSelectedSettings)
        aiOutputSettings = effectiveSelectedSettings
        aiOutputProfileId = variant.id
        aiOutputStartMs = if (variant.isDraft) loopStartMs else variant.startMs
        aiOutputEndMs = if (variant.isDraft) loopEndMs else variant.endMs
        aiOutputSegments = variant.processedSegments
        if (!variant.isDraft) rememberAiProfileSelection(variant.id)
        selectedMode = PlaybackMode.AI
        val selectedPosition = positionBeforeSelection.coerceIn(
            loopStartMs,
            (loopEndMs - 1).coerceAtLeast(loopStartMs),
        )
        openAiComposite(
            segments = variant.processedSegments,
            startPositionMs = selectedPosition,
            resumePlayback = shouldResume,
        )
    }

    fun createEmptyAiResult() {
        if (!aiAvailableOnDevice || aiProcessing || exportInProgress || durationMs <= 0) return
        val settings = currentAiSettings()
        AiVocalRemover.saveLastSettings(context, settings)
        val runNumberKey = "next-run:$uri"
        val runNumber = aiProfilePreferences.getInt(runNumberKey, aiCachedVariants.size + 1)
            .coerceAtLeast(1)
        aiProfilePreferences.edit().putInt(runNumberKey, runNumber + 1).apply()
        val dateTime = java.text.SimpleDateFormat(
            "yyyy-MM-dd HH:mm",
            language.locale(),
        ).format(java.util.Date())
        val profileName = context.getString(R.string.ai_run_name, runNumber, dateTime)
        val draft = createAiDraftVariant(
            context = context,
            id = java.util.UUID.randomUUID().toString(),
            name = profileName,
            settings = settings,
            startMs = loopStartMs,
            endMs = loopEndMs,
        )
        aiCachedVariants = listOf(draft) + aiCachedVariants
        aiResultsExpanded = true
        selectCachedAiVariant(draft, controller.positionMs)
    }

    fun selectProcessingAiProfile() {
        val task = activeQueueTask ?: return
        if (!aiProcessing || exportInProgress) return
        controller.pause()
        isPlaying = false
        aiPreviewActive = true
        aiProfileSelectedDuringProcessing = false
        aiPreviewWantsPlayback = false
        aiOverlapSeconds = task.overlapSeconds
        aiWindowSeconds = task.windowSeconds
        aiConfiguredThreadCount = task.threads
        aiOutputSettings = AiSeparationSettings(task.overlapSeconds, task.windowSeconds, task.threads)
        AiVocalRemover.saveLastSettings(
            context,
            AiSeparationSettings(task.overlapSeconds, task.windowSeconds, task.threads),
        )
        aiOutputSettingsKey = task.settingsKey
        if (task.combineWithProfileId == null) {
            aiOutputProfileId = task.id
        } else {
            aiOutputProfileId = task.combineWithProfileId
        }
        val preview = buildAiPreviewSegments(task)
        val visibleSegments = if (task.combineWithProfileId != null) {
            AiVocalRemover.overlayProcessedSegments(aiAppendBaseSegments, preview)
        } else {
            preview
        }
        openAiComposite(
            segments = if (visibleSegments.isNotEmpty()) visibleSegments else aiAppendBaseSegments,
            startPositionMs = task.clipStartMs,
            resumePlayback = false,
        )
    }

    LaunchedEffect(uri, selectedMode, aiProcessing, activeQueueTask?.id, trackUiStateLoaded, durationMs) {
        if (!trackUiStateLoaded || durationMs <= 0) return@LaunchedEffect
        if (selectedMode == PlaybackMode.AI && !aiProcessing && activeQueueTask == null) {
            val cachedVariants = withContext(Dispatchers.IO) {
                AiVocalRemover.findCachedVariants(context, Uri.parse(uri))
            }
            aiCachedVariants = cachedVariants
            aiResultsLoaded = true

            if (restoreSavedAiProfileOnEntry && !aiProcessing) {
                restoreSavedAiProfileOnEntry = false
                val rememberedId = aiProfilePreferences.getString("last-profile:$uri", null)
                val rememberedVariant = cachedVariants.firstOrNull { it.id == rememberedId }
                val newestVariant = cachedVariants.maxByOrNull { it.createdAt }
                val restoredVariant = when {
                    rememberedVariant == null -> newestVariant
                    newestVariant == null -> rememberedVariant
                    newestVariant.id != rememberedVariant.id &&
                        newestVariant.createdAt >= rememberedVariant.createdAt -> newestVariant
                    else -> rememberedVariant
                }

                if (restoredVariant != null) {
                    selectCachedAiVariant(
                        restoredVariant,
                        rememberMode = false,
                    )
                } else {
                    aiOutputFile = null
                    aiVocalOutputFile = null
                    aiOutputSegments = emptyList()
                    aiOutputSettingsKey = null
                    aiOutputSettings = null
                    aiOutputProfileId = null
                    openAiComposite(
                        emptyList(),
                        controller.positionMs,
                        controller.playWhenReady,
                    )
                }
            }
        }
    }

    if (showRenameResultDialog) {
        AlertDialog(
            onDismissRequest = { showRenameResultDialog = false },
            title = { Text(context.getString(R.string.rename_result_title)) },
            text = {
                OutlinedTextField(
                    value = resultRenameText,
                    onValueChange = { resultRenameText = it },
                    singleLine = true,
                    label = { Text(context.getString(R.string.result_name)) },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val profileId = aiOutputProfileId
                        val selectedVariant = aiCachedVariants.firstOrNull { it.id == profileId }
                        if (selectedVariant?.isDraft == true) {
                            val safeName = resultRenameText.trim().take(48)
                            if (safeName.isNotBlank()) {
                                aiCachedVariants = aiCachedVariants.map { variant ->
                                    if (variant.id == profileId) variant.copy(name = safeName) else variant
                                }
                            }
                        } else if (profileId != null && AiVocalRemover.renameProfile(
                                context, Uri.parse(uri), profileId, resultRenameText,
                            )
                        ) {
                            scope.launch {
                                aiCachedVariants = withContext(Dispatchers.IO) {
                                    AiVocalRemover.findCachedVariants(context, Uri.parse(uri))
                                }
                            }
                        }
                        showRenameResultDialog = false
                    },
                    enabled = resultRenameText.isNotBlank(),
                ) { Text(context.getString(R.string.done)) }
            },
            dismissButton = {
                TextButton(onClick = { showRenameResultDialog = false }) {
                    Text(context.getString(R.string.cancel))
                }
            },
        )
    }

    if (showAiDownloadConfirmation) {
        AlertDialog(
            onDismissRequest = { showAiDownloadConfirmation = false },
            title = {
                Text(context.getString(R.string.download_ai_model_title))
            },
            text = {
                Text(
                    context.getString(R.string.download_ai_model_message),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAiDownloadConfirmation = false
                        val pendingDraftId = aiPendingDraftProfileId
                        val pendingDraftName = aiPendingDraftProfileName
                        val appendRequested = aiAppendRequested
                        aiPendingDraftProfileId = null
                        aiPendingDraftProfileName = null
                        startAiSeparation(
                            skipDownloadConfirmation = true,
                            addToCurrent = appendRequested,
                            draftProfileId = pendingDraftId,
                            draftProfileName = pendingDraftName,
                        )
                    },
                ) {
                    Text(context.getString(R.string.download_and_continue))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showAiDownloadConfirmation = false
                        aiPendingDraftProfileId = null
                        aiPendingDraftProfileName = null
                        aiAppendRequested = false
                    },
                ) {
                    Text(context.getString(R.string.not_now))
                }
            },
        )
    }

    if (showDeleteAiConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteAiConfirmation = false },
            title = { Text(context.getString(R.string.delete_profile_title)) },
            text = {
                val selectedIsDraft = aiCachedVariants.firstOrNull { it.id == aiOutputProfileId }?.isDraft == true
                Text(
                    context.getString(
                        if (selectedIsDraft) R.string.delete_draft_profile_message
                        else R.string.delete_profile_message,
                    ),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAiConfirmation = false
                        val selectedVariant = aiCachedVariants.firstOrNull {
                            it.id == aiOutputProfileId
                        }
                        val deleted = selectedVariant
                            ?.takeUnless { variant -> isProfileBeingProcessed(variant.id) }
                            ?.let { variant ->
                                variant.isDraft ||
                                    AiVocalRemover.deleteCachedVariant(context, Uri.parse(uri), variant)
                            } == true
                        if (selectedVariant != null && deleted) {
                            aiCachedVariants = aiCachedVariants.filterNot { it.id == selectedVariant.id }
                            aiOutputFile = null
                            aiVocalOutputFile = null
                            aiOutputSettingsKey = null
                            aiOutputSettings = null
                            aiOutputProfileId = null
                            onShowNotice(context.getString(R.string.profile_deleted), false)
                            val nextProfile = aiCachedVariants.firstOrNull()
                            if (nextProfile != null) {
                                selectCachedAiVariant(nextProfile)
                            } else {
                                aiProfilePreferences.edit().remove("last-profile:$uri").apply()
                                openSourceMode(PlaybackMode.LIVE, rememberSelection = false)
                            }
                        } else {
                            onShowNotice(context.getString(R.string.profile_delete_failed), true)
                        }
                    },
                ) { Text(context.getString(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAiConfirmation = false }) {
                    Text(context.getString(R.string.cancel))
                }
            },
        )
    }

    pendingProcessedSegmentDeletion?.let { (profileId, segmentToDelete) ->
        val rangeLabel = "${formatTime(segmentToDelete.rangeStartMs)}–${formatTime(segmentToDelete.rangeEndMs)}"
        AlertDialog(
            onDismissRequest = { pendingProcessedSegmentDeletion = null },
            title = { Text(context.getString(R.string.delete_processed_segment_title)) },
            text = {
                Text(context.getString(R.string.delete_processed_segment_message, rangeLabel))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingProcessedSegmentDeletion = null
                        val isSelectedResult = profileId == aiOutputProfileId
                        val segmentsBeforeDeletion = if (isSelectedResult) {
                            aiOutputSegments
                        } else {
                            aiCachedVariants.firstOrNull { it.id == profileId }
                                ?.processedSegments.orEmpty()
                        }
                        val remainingSegments = segmentsBeforeDeletion.filterNot { segment ->
                            segment.id == segmentToDelete.id &&
                                segment.sourceStartMs == segmentToDelete.sourceStartMs &&
                                segment.sourceEndMs == segmentToDelete.sourceEndMs &&
                                segment.rangeStartMs == segmentToDelete.rangeStartMs &&
                                segment.rangeEndMs == segmentToDelete.rangeEndMs
                        }
                        val resumePlayback = isSelectedResult &&
                            (controller.playWhenReady || aiPreviewWantsPlayback)
                        val positionBeforeDeletion = controller.positionMs
                        if (isSelectedResult) {
                            aiPreviewWantsPlayback = resumePlayback
                            // Release the active composition before the last reference to a stem
                            // can be removed from disk.
                            controller.pause()
                            controller.open(
                                uri = uri,
                                startPositionMs = positionBeforeDeletion,
                                playWhenReady = false,
                            ) {
                                syncPlaybackTimeline()
                            }
                        }
                        scope.launch {
                            val saved = withContext(Dispatchers.IO) {
                                AiVocalRemover.updateCachedVariantSegments(
                                    context,
                                    Uri.parse(uri),
                                    profileId,
                                    remainingSegments,
                                )
                            }
                            if (!saved) {
                                if (isSelectedResult) {
                                    openAiComposite(
                                        segmentsBeforeDeletion,
                                        positionBeforeDeletion,
                                        resumePlayback,
                                    )
                                }
                                onShowNotice(context.getString(R.string.profile_delete_failed), true)
                                return@launch
                            }
                            val refreshedVariants = withContext(Dispatchers.IO) {
                                AiVocalRemover.findCachedVariants(context, Uri.parse(uri))
                            }
                            aiCachedVariants = refreshedVariants
                            aiResultsLoaded = true
                            if (isSelectedResult) {
                                val nextVariant = refreshedVariants.firstOrNull { it.id == profileId }
                                    ?: refreshedVariants.firstOrNull()
                                if (nextVariant != null) {
                                    selectCachedAiVariant(nextVariant, positionBeforeDeletion)
                                } else {
                                    aiOutputFile = null
                                    aiVocalOutputFile = null
                                    aiOutputSettingsKey = null
                                    aiOutputSettings = null
                                    aiOutputProfileId = null
                                    aiOutputSegments = emptyList()
                                    openAiComposite(
                                        emptyList(),
                                        positionBeforeDeletion,
                                        resumePlayback,
                                    )
                                }
                            }
                            onShowNotice(context.getString(R.string.processed_segment_deleted), false)
                        }
                    },
                ) { Text(context.getString(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingProcessedSegmentDeletion = null }) {
                    Text(context.getString(R.string.cancel))
                }
            },
        )
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text(context.getString(R.string.rename_file_title)) },
            text = {
                Column(
                    modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it },
                        singleLine = true,
                        label = { Text(context.getString(R.string.file_name)) },
                    )
                    OutlinedTextField(
                        value = renameTags.artist,
                        onValueChange = { renameTags = renameTags.copy(artist = it) },
                        singleLine = true,
                        label = { Text(context.getString(R.string.tag_artist)) },
                    )
                    OutlinedTextField(
                        value = renameTags.title,
                        onValueChange = { renameTags = renameTags.copy(title = it) },
                        singleLine = true,
                        label = { Text(context.getString(R.string.tag_title)) },
                    )
                    OutlinedTextField(
                        value = renameTags.album,
                        onValueChange = { renameTags = renameTags.copy(album = it) },
                        singleLine = true,
                        label = { Text(context.getString(R.string.tag_album)) },
                    )
                    OutlinedTextField(
                        value = renameTags.trackNumber,
                        onValueChange = { renameTags = renameTags.copy(trackNumber = it) },
                        singleLine = true,
                        label = { Text(context.getString(R.string.tag_track_number)) },
                    )
                    OutlinedTextField(
                        value = renameTags.year,
                        onValueChange = { renameTags = renameTags.copy(year = it) },
                        singleLine = true,
                        label = { Text(context.getString(R.string.tag_year)) },
                    )
                    OutlinedTextField(
                        value = renameTags.genre,
                        onValueChange = { renameTags = renameTags.copy(genre = it) },
                        singleLine = true,
                        label = { Text(context.getString(R.string.tag_genre)) },
                    )
                    val tagNameParts = listOf(renameTags.artist.trim(), renameTags.title.trim())
                        .filter { it.isNotBlank() }
                    val tagNameBase = tagNameParts.joinToString(" - ")
                        .replace(Regex("""[\u0000-\u001F\u007F\\/:*?"<>|]"""), "_")
                        .trim()
                        .trim('.', ' ')
                    val currentExtension = renameText.substringAfterLast('.', "")
                        .takeIf { renameText.lastIndexOf('.') > 0 && it.isNotBlank() }
                    val generatedFileName = tagNameBase.takeIf { it.isNotBlank() }
                        ?.let { base -> currentExtension?.let { "$base.$it" } ?: base }
                    TextButton(
                        onClick = { generatedFileName?.let { renameText = it } },
                        enabled = generatedFileName != null,
                    ) {
                        Text(context.getString(R.string.file_name_from_tags))
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        trackTags = renameTags
                        trackTagsLoaded = true
                        onRenameTrack(renameText, renameTags)
                        showRenameDialog = false
                    },
                    enabled = renameText.isNotBlank(),
                ) {
                    Text(context.getString(R.string.done))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text(context.getString(R.string.cancel))
                }
            },
        )
    }

    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        // Keep vertical system-bar spacing here; landscape side insets are applied
        // explicitly to the scrolling content below to account for display cutouts.
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical),
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            // Use both Android's current orientation and the measured Compose viewport.
            // This also handles devices where insets or windowing make the viewport nearly square.
            val configuration = LocalConfiguration.current
            val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
                maxWidth > maxHeight
            LaunchedEffect(configuration.orientation, maxWidth, maxHeight) {
                AppLogger.i(
                    "Player",
                    "Player layout: orientation=${configuration.orientation}; " +
                        "bounds=${maxWidth.value.toInt()}x${maxHeight.value.toInt()}dp; " +
                        "landscape=$isLandscape",
                )
            }
            val canControlPlayback = !exportInProgress
            val hasSelectedAiResult = aiOutputFile?.isFile == true &&
                aiVocalOutputFile?.isFile == true
            val selectedVariantForCurrentSettings = aiCachedVariants.firstOrNull {
                it.id == aiOutputProfileId
            }
            val canProcessFragment = selectedVariantForCurrentSettings != null &&
                selectedVariantForCurrentSettings.id == aiOutputProfileId &&
                (selectedVariantForCurrentSettings.isDraft ||
                    (aiOutputSegments.isNotEmpty() &&
                        hasUnprocessedAudio(loopStartMs, loopEndMs, aiOutputSegments)))
            val aiProcessedRanges = aiOutputSegments
                .sortedBy { it.rangeStartMs }
                .map { it.rangeStartMs to it.rangeEndMs }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isLandscape) {
                            Modifier.windowInsetsPadding(
                                WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = if (isLandscape) 12.dp else 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(bottom = if (isLandscape) 8.dp else 16.dp),
            ) {
            // Keep the title inside the scrolling content so it moves with the user's gesture.
            item(key = "player-header") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerActionTooltip(text = context.getString(R.string.back)) {
                        IconButton(onClick = onBack) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = context.getString(R.string.back),
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    }
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (isLandscape) {
                        PlayerActionTooltip(text = context.getString(R.string.save)) {
                            IconButton(
                                onClick = {
                                    createDocumentLauncher.launch(
                                        if (selectedMode == PlaybackMode.AI) suggestedAiMixName else suggestedOutputName,
                                    )
                                },
                                enabled = !exportInProgress && !aiProcessing &&
                                    (selectedMode != PlaybackMode.AI || hasSelectedAiResult),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Save,
                                    contentDescription = context.getString(R.string.save),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        PlayerActionTooltip(text = context.getString(R.string.share)) {
                            IconButton(
                                onClick = { shareCurrentAudio() },
                                enabled = !exportInProgress && !aiProcessing &&
                                    (selectedMode != PlaybackMode.AI || hasSelectedAiResult),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Share,
                                    contentDescription = context.getString(R.string.share),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        PlayerActionTooltip(text = context.getString(R.string.rename_file)) {
                            IconButton(
                                onClick = { openRenameDialog() },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = context.getString(R.string.rename_file),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Box {
                        if (isLandscape) {
                            PlayerActionTooltip(text = context.getString(R.string.help)) {
                                IconButton(onClick = { showHelpMenu = true }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                        contentDescription = context.getString(R.string.help),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            PlayerActionTooltip(text = context.getString(R.string.more_actions)) {
                                IconButton(onClick = { showPlayerActionsMenu = true }) {
                                    Icon(
                                        imageVector = Icons.Default.MoreVert,
                                        contentDescription = context.getString(R.string.more_actions),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = showPlayerActionsMenu,
                                onDismissRequest = { showPlayerActionsMenu = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text(context.getString(R.string.save)) },
                                    leadingIcon = { Icon(Icons.Default.Save, contentDescription = null) },
                                    enabled = !exportInProgress && !aiProcessing &&
                                        (selectedMode != PlaybackMode.AI || hasSelectedAiResult),
                                    onClick = {
                                        showPlayerActionsMenu = false
                                        createDocumentLauncher.launch(
                                            if (selectedMode == PlaybackMode.AI) suggestedAiMixName else suggestedOutputName,
                                        )
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(context.getString(R.string.share)) },
                                    leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                                    enabled = !exportInProgress && !aiProcessing &&
                                        (selectedMode != PlaybackMode.AI || hasSelectedAiResult),
                                    onClick = {
                                        showPlayerActionsMenu = false
                                        shareCurrentAudio()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(context.getString(R.string.rename_file)) },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                    onClick = {
                                        showPlayerActionsMenu = false
                                        openRenameDialog()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(context.getString(R.string.help)) },
                                    leadingIcon = {
                                        Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null)
                                    },
                                    onClick = {
                                        showPlayerActionsMenu = false
                                        showHelpMenu = true
                                    },
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = showHelpMenu,
                            onDismissRequest = { showHelpMenu = false },
                            modifier = Modifier.widthIn(max = 320.dp),
                        ) {
                            Column(
                                modifier = Modifier.widthIn(max = 320.dp).padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = context.getString(R.string.help_title),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = context.getString(R.string.help_ab_range),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                when (selectedMode) {
                                    PlaybackMode.ORIGINAL -> Text(
                                        text = context.getString(R.string.help_original_mode),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    PlaybackMode.LIVE -> Text(
                                        text = context.getString(R.string.fast_stereo_cancellation_note),
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                    PlaybackMode.AI -> {
                                        Text(
                                            text = context.getString(R.string.help_ai_mode),
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                        Text(
                                            text = context.getString(R.string.stems_aligned_note),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = context.getString(R.string.overlap_explanation),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            text = context.getString(R.string.ai_threads_explanation),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "player-controls") {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        // A-B range comes before the playback position in both orientations.
                        if (durationMs > 0) {
                            val rangeBaseColor = MaterialTheme.colorScheme.surfaceVariant
                            val availableRangeColor = MaterialTheme.colorScheme.primary
                            val selectionRangeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = formatTime(0),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (!isLandscape) {
                                    Box(
                                        modifier = Modifier.weight(1f),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = context.getString(R.string.ab_range),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                } else {
                                    Spacer(Modifier.weight(1f))
                                }
                                Text(
                                    text = formatTime(durationMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box(
                                modifier = Modifier.fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier.fillMaxWidth(0.9f),
                                    contentAlignment = Alignment.Center,
                                ) {
                                Canvas(
                                    modifier = Modifier.fillMaxWidth().height(4.dp),
                                ) {
                                    val centerY = size.height / 2f
                                    val stroke = 4.dp.toPx()
                                    val width = size.width
                                    fun xFor(timeMs: Int): Float =
                                        (timeMs.toFloat() / durationMs.coerceAtLeast(1))
                                            .coerceIn(0f, 1f) * width
                                    drawLine(
                                        color = rangeBaseColor,
                                        start = Offset(0f, centerY),
                                        end = Offset(width, centerY),
                                        strokeWidth = stroke,
                                        cap = StrokeCap.Round,
                                    )
                                    drawLine(
                                        color = selectionRangeColor,
                                        start = Offset(xFor(loopStartMs), centerY),
                                        end = Offset(xFor(loopEndMs), centerY),
                                        strokeWidth = stroke,
                                        cap = StrokeCap.Round,
                                    )
                                    aiProcessedRanges.forEach { range ->
                                        drawLine(
                                            color = availableRangeColor,
                                            start = Offset(xFor(range.first), centerY),
                                            end = Offset(xFor(range.second), centerY),
                                            strokeWidth = stroke * 1.8f,
                                            cap = StrokeCap.Round,
                                        )
                                    }
                                }
                                RangeSlider(
                                    modifier = Modifier.fillMaxWidth(),
                                    value = loopStartMs.toFloat()..loopEndMs.toFloat(),
                                    enabled = !exportInProgress && durationMs > 0,
                                onValueChange = { proposedRange ->
                                    val minimumSpan = minOf(MIN_PLAYBACK_LOOP_MS, durationMs)
                                    var nextStart = proposedRange.start.roundToInt()
                                    var nextEnd = proposedRange.endInclusive.roundToInt()
                                    if (nextEnd - nextStart < minimumSpan) {
                                        val startMoved = abs(nextStart - loopStartMs) > abs(nextEnd - loopEndMs)
                                        if (startMoved) {
                                            nextStart = (nextEnd - minimumSpan).coerceAtLeast(0)
                                        } else {
                                            nextEnd = (nextStart + minimumSpan).coerceAtMost(durationMs)
                                        }
                                    }
                                    loopStartMs = nextStart.coerceIn(0, durationMs - minimumSpan)
                                    loopEndMs = nextEnd.coerceIn(
                                        loopStartMs + minimumSpan,
                                        durationMs,
                                    )
                                },
                                onValueChangeFinished = {
                                    controller.setPlaybackLoopRange(loopStartMs, loopEndMs)
                                    rememberTrackRange(loopStartMs, loopEndMs)
                                    positionMs = controller.positionMs
                                },
                                valueRange = 0f..durationMs.toFloat(),
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.secondary,
                                        activeTrackColor = Color.Transparent,
                                        inactiveTrackColor = Color.Transparent,
                                    ),
                                )
                                }
                                if (isLandscape) {
                                    Text(
                                        text = context.getString(R.string.ab_range),
                                        modifier = Modifier.align(Alignment.CenterStart).width(32.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        val playbackRangeEndMs = loopEndMs.coerceAtLeast(loopStartMs + 1)
                        Slider(
                            modifier = Modifier.fillMaxWidth(0.9f),
                            value = positionMs.coerceIn(loopStartMs, playbackRangeEndMs).toFloat(),
                            enabled = canControlPlayback && durationMs > 0,
                            onValueChange = {
                                isSeeking = true
                                positionMs = it.toInt().coerceIn(loopStartMs, playbackRangeEndMs)
                            },
                            onValueChangeFinished = {
                                controller.seekTo(positionMs)
                                positionMs = controller.positionMs
                                isSeeking = false
                            },
                            valueRange = loopStartMs.toFloat()..playbackRangeEndMs.toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = MaterialTheme.colorScheme.primary,
                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = formatTime((positionMs - loopStartMs).coerceAtLeast(0)),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = formatTime((playbackRangeEndMs - loopStartMs).coerceAtLeast(0)),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PlaybackAdjustmentControl(
                                title = context.getString(R.string.pitch_shift),
                                value = formatPitch(pitchHalves, pitchSettings.unit),
                                enabled = canControlPlayback,
                                resetEnabled = pitchHalves != 0 || lastCustomPitchHalves != 0,
                                resetLabel = context.getString(
                                    if (pitchHalves == 0 && lastCustomPitchHalves != 0) {
                                        R.string.restore_previous_value
                                    } else {
                                        R.string.reset
                                    },
                                ),
                                isLandscape = isLandscape,
                                modifier = Modifier.weight(1f),
                                onDecrease = { changePitch(-1) },
                                onIncrease = { changePitch(1) },
                                onToggleReset = { togglePitch() },
                            )
                            PlaybackTransportControls(
                                isLandscape = isLandscape,
                                modifier = Modifier.weight(1f),
                                enabled = canControlPlayback,
                                isPlaying = isPlaying,
                                onSkipBack = { controller.skip(-5_000) },
                                onTogglePlayback = {
                                    controller.togglePlayPause()
                                    isPlaying = controller.playWhenReady
                                    if (selectedMode == PlaybackMode.AI) {
                                        aiPreviewWantsPlayback = controller.playWhenReady
                                    }
                                },
                                onSkipForward = { controller.skip(5_000) },
                            )
                            PlaybackAdjustmentControl(
                                title = context.getString(R.string.playback_speed),
                                value = String.format(
                                    language.locale(),
                                    "%.2f×",
                                    playbackSpeedPercent / 100f,
                                ),
                                enabled = canControlPlayback,
                                resetEnabled = playbackSpeedPercent != 100 ||
                                    lastCustomPlaybackSpeedPercent != 100,
                                resetLabel = context.getString(
                                    if (playbackSpeedPercent == 100 &&
                                        lastCustomPlaybackSpeedPercent != 100
                                    ) {
                                        R.string.restore_previous_value
                                    } else {
                                        R.string.reset
                                    },
                                ),
                                isLandscape = isLandscape,
                                modifier = Modifier.weight(1f),
                                onDecrease = { changePlaybackSpeed(-1) },
                                onIncrease = { changePlaybackSpeed(1) },
                                onToggleReset = { togglePlaybackSpeed() },
                            )
                        }
                        Spacer(Modifier.height(if (isLandscape) 4.dp else 8.dp))
                    }
                }
            }

            stickyHeader(key = "mode-tabs") {
                Surface(
                    color = MaterialTheme.colorScheme.background,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FilterChip(
                            selected = selectedMode == PlaybackMode.ORIGINAL,
                            enabled = !exportInProgress,
                            onClick = { openSourceMode(PlaybackMode.ORIGINAL) },
                            label = { Text(context.getString(R.string.original)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        )
                        Spacer(Modifier.width(8.dp))
                        FilterChip(
                            selected = selectedMode == PlaybackMode.LIVE,
                            enabled = !exportInProgress,
                            onClick = { openSourceMode(PlaybackMode.LIVE) },
                            label = { Text(context.getString(R.string.suppression)) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primary,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                        )
                        Spacer(Modifier.width(8.dp))
                        if (aiAvailableOnDevice) {
                            FilterChip(
                                selected = selectedMode == PlaybackMode.AI,
                                enabled = !exportInProgress,
                                onClick = { selectAiMode() },
                                label = { Text(context.getString(R.string.ai_split)) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                            )
                        }
                    }
                }
            }

            item(key = "mode-content") {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (selectedMode == PlaybackMode.AI) {
                        val queueTask = activeQueueTask



                        if (aiProcessing || aiSessionProcessingStats != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                if (aiProcessing && queueTask?.status == AiQueueStatus.WAITING) {
                                    val tasksBefore = aiQueueTasks.takeWhile { it.id != queueTask.id }
                                    val position = tasksBefore.count { it.status == AiQueueStatus.WAITING } + 1
                                    Text(
                                        text = context.getString(R.string.ai_waiting_in_queue, position),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                } else if (aiProcessing) {
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = when {
                                            queueTask?.status == AiQueueStatus.FINALIZING ->
                                                context.getString(R.string.ai_queue_finalizing)
                                            aiDownloadingModel ->
                                                context.getString(R.string.downloading_ai_model)
                                            else ->
                                                context.getString(R.string.ai_separating_audio)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    if (aiDownloadingModel) {
                                        val downloadFraction = (
                                            aiDownloadedBytes.toFloat() /
                                                aiDownloadTotal.coerceAtLeast(1L).toFloat()
                                            ).coerceIn(0f, 1f)
                                        LinearProgressIndicator(
                                            progress = { downloadFraction },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Text(
                                            text = if (aiWaitingForNetwork) {
                                                context.getString(R.string.waiting_for_network)
                                            } else {
                                                context.getString(R.string.download_progress, formatMegabytes(aiDownloadedBytes, language.locale()), formatMegabytes(aiDownloadTotal, language.locale()))
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            progress = { aiProgress.coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        Text(
                                            text = "${(aiProgress * 100).toInt()}%",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    if (aiEtaSeconds >= 0L) {
                                        Text(
                                            text = if (aiThreadCount > 0) {
                                                context.getString(
                                                    R.string.estimated_remaining_with_threads,
                                                    formatEta(aiEtaSeconds, context.getString(R.string.seconds_short)),
                                                    aiThreadCount,
                                                )
                                            } else {
                                                context.getString(
                                                    R.string.estimated_remaining,
                                                    formatEta(aiEtaSeconds, context.getString(R.string.seconds_short)),
                                                )
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                } else {
                                    val completedStats = aiSessionProcessingStats
                                    if (completedStats != null) {
                                        Text(
                                            text = context.getString(
                                                R.string.processed_in,
                                                formatEta(
                                                    completedStats.elapsedMs / 1_000L,
                                                    context.getString(R.string.seconds_short),
                                                ),
                                                formatRate(completedStats.speedFactor, language.locale()),
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                if (aiProcessing) {
                                    Spacer(Modifier.height(8.dp))
                                    Button(
                                        onClick = { cancelAiSeparation() },
                                        enabled = !aiCancelRequested,
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                    ) {
                                        if (aiCancelRequested) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(context.getString(R.string.canceling))
                                        } else {
                                            Text(context.getString(R.string.cancel_ai))
                                        }
                                    }
                                }

                            }
                        }
                        }

                    }

 



                    if (selectedMode == PlaybackMode.LIVE) {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = context.getString(R.string.live_vocal_reduction),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = (reductionIntensity * 100).toInt().toString() + "%",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Slider(

                                    modifier = Modifier.fillMaxWidth(0.9f),
                                    value = reductionIntensity,
                                    onValueChange = { value ->
                                        reductionIntensity = value
                                        if (selectedMode == PlaybackMode.LIVE) controller.setVocalReduction(value)
                                    },
                                    enabled = selectedMode == PlaybackMode.LIVE && !aiProcessing && !exportInProgress,
                                    valueRange = 0f..1f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.primary,
                                        activeTrackColor = MaterialTheme.colorScheme.primary,
                                    ),
                                )
                            }
                        }

                    }

                    val hasCachedAiStems = aiOutputFile?.isFile == true &&
                        aiVocalOutputFile?.isFile == true
                    val hasPreviewAiStems = aiProcessing &&
                        aiPreviewMusicFiles.isNotEmpty() &&
                        aiPreviewVocalsFiles.isNotEmpty()
                    if (selectedMode == PlaybackMode.AI && (hasCachedAiStems || hasPreviewAiStems)) {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            ) {
                                Text(
                                    text = context.getString(R.string.ai_stem_levels),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Spacer(Modifier.height(8.dp))
                                if (isLandscape) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        AiStemVolumeControl(
                                            label = context.getString(R.string.music),
                                            value = musicIntensity,
                                            enabled = !exportInProgress,
                                            modifier = Modifier.weight(1f),
                                            onValueChange = { value ->
                                                musicIntensity = value
                                                controller.setStemVolumes(musicIntensity, vocalsIntensity)
                                            },
                                        )
                                        AiStemVolumeControl(
                                            label = context.getString(R.string.vocals),
                                            value = vocalsIntensity,
                                            enabled = !exportInProgress,
                                            modifier = Modifier.weight(1f),
                                            onValueChange = { value ->
                                                vocalsIntensity = value
                                                controller.setStemVolumes(musicIntensity, vocalsIntensity)
                                            },
                                        )
                                    }
                                } else {
                                    Column(
                                        modifier = Modifier.fillMaxWidth(0.9f).align(Alignment.CenterHorizontally),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        AiStemVolumeControl(
                                            label = context.getString(R.string.music),
                                            value = musicIntensity,
                                            enabled = !exportInProgress,
                                            onValueChange = { value ->
                                                musicIntensity = value
                                                controller.setStemVolumes(musicIntensity, vocalsIntensity)
                                            },
                                        )
                                        AiStemVolumeControl(
                                            label = context.getString(R.string.vocals),
                                            value = vocalsIntensity,
                                            enabled = !exportInProgress,
                                            onValueChange = { value ->
                                                vocalsIntensity = value
                                                controller.setStemVolumes(musicIntensity, vocalsIntensity)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    if (
                        selectedMode == PlaybackMode.AI &&
                        !aiProcessing &&
                        aiResultsLoaded &&
                        aiCachedVariants.isEmpty()
                    ) {
                        Spacer(Modifier.height(8.dp))
                        Button(
                            onClick = { startAiSeparation() },
                            enabled = !exportInProgress,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                context.getString(R.string.start_ai_processing),
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    if (exportInProgress) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = context.getString(R.string.exporting),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
 


                    if (selectedMode == PlaybackMode.AI && aiCachedVariants.isNotEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier.fillMaxWidth().animateContentSize(),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = context.getString(
                                            R.string.saved_profiles_count,
                                            aiCachedVariants.size,
                                        ),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    IconButton(
                                        onClick = { createEmptyAiResult() },
                                        enabled = aiAvailableOnDevice && !exportInProgress && !aiProcessing,
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = context.getString(R.string.new_ai_result),
                                            tint = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    IconButton(
                                        onClick = { aiResultsExpanded = !aiResultsExpanded },
                                    ) {
                                        Icon(
                                            if (aiResultsExpanded) Icons.Default.ExpandLess
                                            else Icons.Default.ExpandMore,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (aiResultsExpanded) {
                                    aiCachedVariants.forEach { variant ->
                                        val isSelected = variant.id == aiOutputProfileId
                                        val isProcessingVariant = isProfileBeingProcessed(variant.id)
                                        Surface(
                                            onClick = { selectCachedAiVariant(variant) },
                                            shape = RoundedCornerShape(14.dp),
                                            color = if (isSelected) {
                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.62f)
                                            } else {
                                                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.38f)
                                            },
                                            modifier = Modifier.fillMaxWidth().animateContentSize(),
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(
                                                    horizontal = 12.dp,
                                                    vertical = if (isSelected) 12.dp else 10.dp,
                                                ),
                                                verticalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Text(
                                                        text = variant.name,
                                                        modifier = Modifier.weight(1f),
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                                        color = MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    if (isProcessingVariant) {
                                                        CircularProgressIndicator(
                                                            modifier = Modifier.size(18.dp),
                                                            strokeWidth = 2.dp,
                                                        )
                                                    }
                                                    if (isSelected) {
                                                        IconButton(
                                                            onClick = {
                                                                resultRenameText = variant.name
                                                                showRenameResultDialog = true
                                                            },
                                                            modifier = Modifier.size(36.dp),
                                                        ) {
                                                            Icon(
                                                                Icons.Default.Edit,
                                                                contentDescription = context.getString(R.string.rename_result),
                                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                            )
                                                        }
                                                        if (!isProcessingVariant) {
                                                            IconButton(
                                                                onClick = { showDeleteAiConfirmation = true },
                                                                modifier = Modifier.size(36.dp),
                                                            ) {
                                                                Icon(
                                                                    Icons.Default.Delete,
                                                                    contentDescription = context.getString(R.string.delete_selected_profile),
                                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                                if (isSelected && variant.processedSegments.isNotEmpty()) {
                                                    FlowRow(
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                                ) {
                                                    variant.processedSegments.sortedBy { it.rangeStartMs }
                                                        .forEach { segment ->
                                                            Surface(
                                                                shape = RoundedCornerShape(50.dp),
                                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                            ) {
                                                                Row(
                                                                    modifier = Modifier.padding(
                                                                        start = 10.dp,
                                                                        end = 2.dp,
                                                                        top = 2.dp,
                                                                        bottom = 2.dp,
                                                                    ),
                                                                    verticalAlignment = Alignment.CenterVertically,
                                                                ) {
                                                                    Text(
                                                                        text = "${formatTime(segment.rangeStartMs)}–${formatTime(segment.rangeEndMs)}",
                                                                        style = MaterialTheme.typography.labelMedium,
                                                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                    )
                                                                    IconButton(
                                                                        onClick = {
                                                                            pendingProcessedSegmentDeletion =
                                                                                variant.id to segment
                                                                        },
                                                                        enabled = !exportInProgress && !aiProcessing,
                                                                        modifier = Modifier.size(28.dp),
                                                                    ) {
                                                                        Icon(
                                                                            imageVector = Icons.Default.Close,
                                                                            contentDescription = context.getString(R.string.delete),
                                                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                                            modifier = Modifier.size(16.dp),
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                                if (isSelected && canProcessFragment && !aiProcessing && !exportInProgress) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.End,
                                                    ) {
                                                        Button(
                                                            onClick = {
                                                                if (variant.isDraft) {
                                                                    startAiSeparation(
                                                                        draftProfileId = variant.id,
                                                                        draftProfileName = variant.name,
                                                                    )
                                                                } else {
                                                                    startAiSeparation(addToCurrent = true)
                                                                }
                                                            },
                                                            enabled = !aiCancelRequested,
                                                            modifier = Modifier.fillMaxWidth(),
                                                            shape = RoundedCornerShape(12.dp),
                                                        ) {
                                                            Text(
                                                                context.getString(
                                                                    R.string.add_fragment_range,
                                                                    formatTime(loopStartMs),
                                                                    formatTime(loopEndMs),
                                                                ),
                                                                maxLines = 1,
                                                                style = MaterialTheme.typography.labelLarge,
                                                            )
                                                        }
                                                    }
                                                }
                                                if (isSelected) {
                                                    Text(
                                                        text = context.getString(
                                                            R.string.result_settings,
                                                            formatSeconds(variant.settings.overlapSeconds, language.locale()),
                                                            variant.settings.windowSeconds,
                                                            if (variant.settings.threads == AiVocalRemover.AUTO_THREAD_COUNT) {
                                                                context.getString(R.string.ai_threads_auto)
                                                            } else {
                                                                variant.settings.threads.toString()
                                                            },
                                                        ),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                    variant.processingStats?.let { stats ->
                                                        Text(
                                                            text = context.getString(
                                                                R.string.processed_in,
                                                                formatEta(
                                                                    stats.elapsedMs / 1_000L,
                                                                    context.getString(R.string.seconds_short),
                                                                ),
                                                                formatRate(stats.speedFactor, language.locale()),
                                                            ),
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }

                    if (selectedMode == PlaybackMode.AI) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(
                                onClick = { aiAdvancedSettingsExpanded = !aiAdvancedSettingsExpanded },
                                enabled = !exportInProgress,
                            ) {
                                Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    context.getString(
                                        if (aiAdvancedSettingsExpanded) R.string.hide_advanced_settings
                                        else R.string.advanced_settings,
                                    ),
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    if (aiAdvancedSettingsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        if (aiAdvancedSettingsExpanded) {
                            Surface(
                                color = MaterialTheme.colorScheme.surface,
                                shape = RoundedCornerShape(16.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = context.getString(R.string.window_overlap),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            text = context.getString(
                                                R.string.seconds_value,
                                                formatSeconds(aiOverlapSeconds, language.locale()),
                                            ),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Slider(

                                        modifier = Modifier.fillMaxWidth(0.9f),
                                        value = aiOverlapSeconds,
                                        onValueChange = { aiOverlapSeconds = (it * 4f).roundToInt() / 4f },
                                        enabled = !aiProcessing && !exportInProgress,
                                        valueRange = AiVocalRemover.MIN_OVERLAP_SECONDS..AiVocalRemover.MAX_OVERLAP_SECONDS,
                                        steps = 15,
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(context.getString(R.string.faster), style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(context.getString(R.string.more_overlap), style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            context.getString(R.string.ai_thread_count),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Text(
                                            if (aiConfiguredThreadCount == AiVocalRemover.AUTO_THREAD_COUNT) {
                                                context.getString(R.string.ai_threads_auto)
                                            } else {
                                                aiConfiguredThreadCount.toString()
                                            },
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Slider(
                                        modifier = Modifier.fillMaxWidth(0.9f),
                                        value = aiConfiguredThreadCount.toFloat()
                                            .coerceIn(0f, maxConfigurableAiThreads.toFloat()),
                                        onValueChange = { aiConfiguredThreadCount = it.roundToInt() },
                                        enabled = !aiProcessing && !exportInProgress,
                                        valueRange = 0f..maxConfigurableAiThreads.toFloat(),
                                        steps = (maxConfigurableAiThreads - 1).coerceAtLeast(0),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            context.getString(R.string.ai_threads_auto),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Text(
                                            maxConfigurableAiThreads.toString(),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }

                                }
                            }
                        

}
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
            }
        }
    }
}

private enum class PlaybackMode {
    ORIGINAL,
    LIVE,
    AI,
}

@UnstableApi
private fun createAiDraftVariant(
    context: Context,
    id: String,
    name: String,
    settings: AiSeparationSettings,
    startMs: Int,
    endMs: Int,
): AiSeparationVariant {
    val draftFiles = File(context.cacheDir, "ai-drafts")
    return AiSeparationVariant(
        settings = settings,
        files = com.freetushkan.revocal.audio.AiSeparationFiles(
            File(draftFiles, "$id-music.m4a"),
            File(draftFiles, "$id-vocals.m4a"),
        ),
        id = id,
        name = name,
        startMs = startMs,
        endMs = endMs,
        createdAt = System.currentTimeMillis(),
        processedSegments = emptyList(),
        isDraft = true,
    )
}

@Composable
private fun PlaybackAdjustmentControl(
    title: String,
    value: String,
    enabled: Boolean,
    resetEnabled: Boolean,
    resetLabel: String,
    isLandscape: Boolean,
    modifier: Modifier = Modifier,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    onToggleReset: () -> Unit,
) {
    val narrowScreen = LocalConfiguration.current.screenWidthDp < 350
    val stepWidth = when {
        isLandscape -> 40.dp
        narrowScreen -> 28.dp
        else -> 34.dp
    }
    val stepHeight = if (isLandscape) 30.dp else 27.dp
    val valueWidth = when {
        isLandscape -> 82.dp
        narrowScreen -> 52.dp
        else -> 62.dp
    }
    val valueHeight = if (isLandscape) 62.dp else 56.dp

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            style = if (isLandscape) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
        Spacer(Modifier.height(3.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Surface(
                    onClick = onIncrease,
                    enabled = enabled,
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.size(width = stepWidth, height = stepHeight),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(
                            "+",
                            style = if (isLandscape) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Surface(
                    onClick = onDecrease,
                    enabled = enabled,
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.size(width = stepWidth, height = stepHeight),
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(
                            "−",
                            style = if (isLandscape) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Surface(
                onClick = onToggleReset,
                enabled = enabled && resetEnabled,
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = if (resetEnabled) 0.14f else 0.08f),
                modifier = Modifier.size(width = valueWidth, height = valueHeight),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = value,
                        style = if (isLandscape) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                    if (resetEnabled) {
                        Text(
                            text = resetLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackTransportControls(
    isLandscape: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean,
    isPlaying: Boolean,
    onSkipBack: () -> Unit,
    onTogglePlayback: () -> Unit,
    onSkipForward: () -> Unit,
) {
    val narrowScreen = LocalConfiguration.current.screenWidthDp < 350
    val controlSize = when {
        isLandscape -> 34.dp
        narrowScreen -> 24.dp
        else -> 28.dp
    }
    val iconSize = when {
        isLandscape -> 22.dp
        narrowScreen -> 16.dp
        else -> 19.dp
    }
    val playSize = when {
        isLandscape -> 48.dp
        narrowScreen -> 36.dp
        else -> 40.dp
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = onSkipBack,
            enabled = enabled,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0f),
            modifier = Modifier.size(controlSize),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    imageVector = Icons.Default.Replay5,
                    contentDescription = LocalContext.current.getString(R.string.back_5_seconds),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
        Surface(
            onClick = onTogglePlayback,
            enabled = enabled,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(playSize),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = LocalContext.current.getString(
                        if (isPlaying) R.string.pause else R.string.play,
                    ),
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(if (isLandscape) 30.dp else if (narrowScreen) 22.dp else 26.dp),
                )
            }
        }
        Surface(
            onClick = onSkipForward,
            enabled = enabled,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0f),
            modifier = Modifier.size(controlSize),
        ) {
            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                Icon(
                    imageVector = Icons.Default.Forward5,
                    contentDescription = LocalContext.current.getString(R.string.forward_5_seconds),
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

@Composable
private fun AiStemVolumeControl(
    label: String,
    value: Float,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onValueChange: (Float) -> Unit,
) {
    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "${(value * 100).toInt()}%",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            modifier = Modifier.fillMaxWidth(),
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            valueRange = 0f..1f,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.primary,
                activeTrackColor = MaterialTheme.colorScheme.primary,
            ),
        )
    }
}

private fun formatPitch(quarterTones: Int, unit: PitchShiftUnit): String {
    if (quarterTones == 0) return "0"
    val sign = if (quarterTones > 0) "+" else "−"
    val divisor = if (unit == PitchShiftUnit.SEMITONE) 2 else 4
    val absoluteValue = abs(quarterTones)
    val wholeUnits = absoluteValue / divisor
    val fraction = when (absoluteValue % divisor) {
        1 -> if (unit == PitchShiftUnit.SEMITONE) "½" else "¼"
        2 -> if (unit == PitchShiftUnit.SEMITONE) "" else "½"
        3 -> "¾"
        else -> ""
    }
    return "$sign$wholeUnits$fraction"
}

private fun formatTime(ms: Int): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

private fun formatMegabytes(bytes: Long, locale: Locale): String =
    String.format(locale, "%.1f", bytes.coerceAtLeast(0L) / (1024f * 1024f))

private const val MIN_PLAYBACK_SPEED_PERCENT = 75
private const val MAX_PLAYBACK_SPEED_PERCENT = 125
private const val PLAYBACK_SPEED_STEP_PERCENT = 5
private const val MIN_PLAYBACK_LOOP_MS = 500
private const val PLAYBACK_LOOP_CHECK_INTERVAL_MS = 25L
private const val SHARE_FILE_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1_000L

private fun formatRate(value: Double, locale: Locale): String =
    String.format(locale, "%.2f", value)

private fun formatSeconds(value: Float, locale: Locale): String =
    String.format(locale, "%.2f", value)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerActionTooltip(
    text: String,
    content: @Composable () -> Unit,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(text) } },
        state = rememberTooltipState(),
    ) {
        content()
    }
}

private fun formatEta(seconds: Long, secondsSuffix: String): String {
    val safeSeconds = seconds.coerceAtLeast(0L)
    val hours = safeSeconds / 3_600L
    val minutes = (safeSeconds % 3_600L) / 60L
    val remainingSeconds = safeSeconds % 60L
    return when {
        hours > 0L -> "%d:%02d:%02d".format(hours, minutes, remainingSeconds)
        minutes > 0L -> "%d:%02d".format(minutes, remainingSeconds)
        else -> "$remainingSeconds $secondsSuffix"
    }
}
