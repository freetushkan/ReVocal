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
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Forward5
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay5
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import com.freetushkan.revocal.audio.AiQueueStatus
import com.freetushkan.revocal.audio.AiProcessingStats
import com.freetushkan.revocal.audio.AiSeparationPreview
import com.freetushkan.revocal.audio.AiSeparationSettings
import com.freetushkan.revocal.audio.AiSeparationVariant
import com.freetushkan.revocal.audio.AiVocalRemover
import com.freetushkan.revocal.audio.AudioExporter
import com.freetushkan.revocal.audio.PlayerController
import com.freetushkan.revocal.data.AppLanguage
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
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PlayerScreen(
    language: AppLanguage,
    title: String,
    uri: String,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    openAiTab: Boolean = false,
    onRenameTrack: (String) -> Unit,
    onShowNotice: (String, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val aiAvailableOnDevice = remember(context) {
        AiVocalRemover.isAvailableOnDevice(context)
    }
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val aiQueueTasks by AiProcessingQueue.tasks.collectAsState()
    val aiQueueFailures by AiProcessingQueue.failures.collectAsState()
    val activeQueueTask = aiQueueTasks.firstOrNull { it.uri == uri }
    var aiQueueTaskId by remember(uri) { mutableStateOf<String?>(null) }
    val controller = remember { PlayerController(context) }

    LaunchedEffect(uri) {
        AppLogger.i("Player", "Opened audio track: $title")
    }

    var isPlaying by remember { mutableStateOf(false) }
    var positionMs by remember { mutableIntStateOf(0) }
    var durationMs by remember { mutableIntStateOf(0) }
    var loopStartMs by remember { mutableIntStateOf(0) }
    var loopEndMs by remember { mutableIntStateOf(0) }
    var pitchHalves by remember { mutableIntStateOf(0) }
    var isSeeking by remember { mutableStateOf(false) }
    var selectedMode by remember {
        mutableStateOf(if (openAiTab && aiAvailableOnDevice) PlaybackMode.AI else PlaybackMode.LIVE)
    }
    var reductionIntensity by remember { mutableFloatStateOf(1f) }
    var aiProcessing by remember { mutableStateOf(false) }
    var aiCancelRequested by remember { mutableStateOf(false) }
    var aiPreviewMusicFile by remember { mutableStateOf<File?>(null) }
    var aiPreviewVocalsFile by remember { mutableStateOf<File?>(null) }
    var aiPreviewDurationMs by remember { mutableIntStateOf(0) }
    var aiPreviewActive by remember { mutableStateOf(false) }
    var aiPreviewWantsPlayback by remember { mutableStateOf(false) }
    var aiPreviewStartPositionMs by remember { mutableIntStateOf(0) }
    var aiOutputSettingsKey by remember { mutableStateOf<String?>(null) }
    var aiOutputProfileId by remember { mutableStateOf<String?>(null) }
    var aiOutputStartMs by remember { mutableIntStateOf(0) }
    var aiOutputEndMs by remember { mutableIntStateOf(0) }
    var aiOutputSettings by remember { mutableStateOf<AiSeparationSettings?>(null) }
    var aiProcessingSettings by remember { mutableStateOf<AiSeparationSettings?>(null) }
    var aiProfileSelectedDuringProcessing by remember { mutableStateOf(false) }
    var restoreSavedAiProfileOnEntry by remember {
        mutableStateOf(openAiTab && aiAvailableOnDevice)
    }
    var aiResultsExpanded by remember { mutableStateOf(true) }
    var showRenameResultDialog by remember { mutableStateOf(false) }
    var resultRenameText by remember { mutableStateOf("") }
    var aiAdvancedSettingsExpanded by remember { mutableStateOf(false) }
    var aiSessionProcessingStats by remember { mutableStateOf<AiProcessingStats?>(null) }
    var aiOverlapSeconds by remember {
        mutableFloatStateOf(AiVocalRemover.DEFAULT_OVERLAP_SECONDS)
    }
    var aiWindowSeconds by remember {
        mutableIntStateOf(AiVocalRemover.DEFAULT_WINDOW_SECONDS)
    }
    var aiCachedVariants by remember { mutableStateOf<List<AiSeparationVariant>>(emptyList()) }
    var aiProgress by remember { mutableFloatStateOf(0f) }
    var aiEtaSeconds by remember { mutableLongStateOf(-1L) }
    var aiThreadCount by remember { mutableIntStateOf(0) }
    var aiEtaDeadlineMs by remember { mutableLongStateOf(0L) }
    var aiLastProgressAtMs by remember { mutableLongStateOf(0L) }
    var aiLastProgress by remember { mutableFloatStateOf(0f) }
    var aiSmoothedProgressRate by remember { mutableFloatStateOf(0f) }
    var aiLastDownloadAtMs by remember { mutableLongStateOf(0L) }
    var aiLastDownloadedBytes by remember { mutableLongStateOf(0L) }
    var aiSmoothedDownloadRate by remember { mutableFloatStateOf(0f) }
    var aiDownloadingModel by remember { mutableStateOf(false) }
    var aiDownloadedBytes by remember { mutableLongStateOf(0L) }
    var aiDownloadTotal by remember { mutableLongStateOf(AiVocalRemover.MODEL_SIZE_BYTES) }
    var aiWaitingForNetwork by remember { mutableStateOf(false) }
    var showAiDownloadConfirmation by remember { mutableStateOf(false) }
    var showDeleteAiConfirmation by remember { mutableStateOf(false) }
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

    val aiProfilePreferences = remember(context) {
        context.getSharedPreferences("ai_profile_selection", Context.MODE_PRIVATE)
    }

    fun rememberAiProfileSelection(profileId: String) {
        aiProfilePreferences.edit().putString("last-profile:$uri", profileId).apply()
    }

    val suggestedOutputName = remember(title) {
        AudioExporter.suggestedFileName(title)
    }
    val suggestedAiMixName = remember(title) {
        title.substringBeforeLast('.', title) + "_AI_mix.m4a"
    }

    fun currentAiSettings(): AiSeparationSettings =
        AiVocalRemover.settingsForDevice(
            context,
            AiVocalRemover.normalizeSettings(
                AiSeparationSettings(
                    overlapSeconds = aiOverlapSeconds,
                    windowSeconds = aiWindowSeconds,
                ),
            ),
        )

    LaunchedEffect(aiWindowSeconds) {
        val effectiveWindow = AiVocalRemover.settingsForDevice(
            context,
            AiSeparationSettings(
                overlapSeconds = aiOverlapSeconds,
                windowSeconds = aiWindowSeconds,
            ),
        ).windowSeconds
        if (effectiveWindow != aiWindowSeconds) aiWindowSeconds = effectiveWindow
    }

    fun resetAiEstimate() {
        aiEtaSeconds = -1L
        aiEtaDeadlineMs = 0L
        aiLastProgressAtMs = 0L
        aiLastProgress = 0f
        aiSmoothedProgressRate = 0f
        aiLastDownloadAtMs = 0L
        aiLastDownloadedBytes = 0L
        aiSmoothedDownloadRate = 0f
    }

    fun updateAiProgressEstimate(progress: Float) {
        val safeProgress = progress.coerceIn(0f, 1f)
        val now = SystemClock.elapsedRealtime()
        val elapsedMs = now - aiLastProgressAtMs
        val delta = safeProgress - aiLastProgress
        if (aiLastProgressAtMs > 0L && elapsedMs >= 250L && delta > 0.0005f) {
            val instantRate = delta * 1_000f / elapsedMs.toFloat()
            aiSmoothedProgressRate = if (aiSmoothedProgressRate <= 0f) {
                instantRate
            } else {
                aiSmoothedProgressRate * 0.78f + instantRate * 0.22f
            }
            if (aiSmoothedProgressRate > 0f) {
                val remaining = (1f - safeProgress) / aiSmoothedProgressRate
                aiEtaDeadlineMs = now + (remaining * 1_000f).toLong()
            }
        }
        aiLastProgress = maxOf(aiLastProgress, safeProgress)
        aiLastProgressAtMs = now
    }

    fun updateAiDownloadEstimate(downloaded: Long, total: Long, waiting: Boolean) {
        val now = SystemClock.elapsedRealtime()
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
        if (selectedMode == PlaybackMode.AI) {
            val musicFile = aiOutputFile?.takeIf { it.isFile }
                ?: throw IllegalStateException("Run AI separation before exporting the mixed track.")
            val vocalsFile = aiVocalOutputFile?.takeIf { it.isFile }
                ?: throw IllegalStateException("The saved AI vocal stem is unavailable.")
            val exportStart = maxOf(loopStartMs, aiOutputStartMs)
            val exportEnd = minOf(loopEndMs, aiOutputEndMs)
            if (exportEnd <= exportStart) {
                throw IllegalStateException(context.getString(R.string.export_range_outside_result))
            }
            return AudioExporter.exportAiMixToFile(
                context = context,
                musicUri = Uri.fromFile(musicFile),
                vocalsUri = Uri.fromFile(vocalsFile),
                musicGain = musicIntensity,
                vocalsGain = vocalsIntensity,
                pitchHalves = pitchHalves,
                outputDirectory = outputDirectory,
                clipStartMs = exportStart - aiOutputStartMs,
                clipEndMs = exportEnd - aiOutputStartMs,
            )
        }

        val encoded = AudioExporter.exportToFile(
            context = context,
            sourceUri = Uri.parse(uri),
            inputName = title,
            intensity = if (selectedMode == PlaybackMode.LIVE) reductionIntensity else 0f,
            pitchHalves = pitchHalves,
            bitrateSourceUri = Uri.parse(uri),
            clipStartMs = loopStartMs,
            clipEndMs = loopEndMs.takeIf { it > 0 },
        )
        if (encoded.parentFile?.canonicalFile == outputDirectory.canonicalFile) return encoded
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
        return copied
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
        }
        val visibleEnd = loopEndMs.takeIf { it > 0 } ?: nextDuration
        positionMs = controller.positionMs.coerceIn(
            loopStartMs.coerceAtMost(visibleEnd),
            visibleEnd.coerceAtLeast(loopStartMs),
        )
        isPlaying = controller.isPlaying
    }

    LaunchedEffect(uri) {
        loopStartMs = 0
        loopEndMs = 0
        durationMs = 0
        positionMs = 0
        controller.resetPlaybackLoopRange()
        controller.open(uri, playWhenReady = false) {
            syncPlaybackTimeline()
        }
    }

    LaunchedEffect(selectedMode, aiOutputFile, aiVocalOutputFile) {
        val hasAiAudio = aiOutputFile?.isFile == true && aiVocalOutputFile?.isFile == true
        if (selectedMode == PlaybackMode.AI && !hasAiAudio) {
            controller.pause()
            isPlaying = false
        }
    }

    LaunchedEffect(Unit) {
        var lastUiRefreshMs = 0L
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
        while (aiProcessing) {
            val deadline = aiEtaDeadlineMs
            aiEtaSeconds = if (deadline > 0L) {
                ((deadline - SystemClock.elapsedRealtime()) / 1_000L).coerceAtLeast(0L)
            } else {
                -1L
            }
            delay(1_000L)
        }
        aiEtaSeconds = -1L
    }

    DisposableEffect(Unit) {
        onDispose {
            // AI processing is owned by the application queue and survives this screen.
            controller.release()
        }
    }

    fun openSourceMode(mode: PlaybackMode) {
        if (mode != PlaybackMode.AI) aiSessionProcessingStats = null
        val startPosition = controller.positionMs
        val resumePlayback = controller.playWhenReady
        if (aiProcessing) {
            aiPreviewActive = false
            aiPreviewWantsPlayback = resumePlayback
        }
        selectedMode = mode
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

    fun openAiStems(
        musicFile: File,
        vocalsFile: File,
        segmentStartMs: Int,
        segmentEndMs: Int,
        startPositionMs: Int,
        resumePlayback: Boolean,
    ) {
        if (!musicFile.isFile || !vocalsFile.isFile) {
            val error = IllegalStateException("One or both separated audio files are missing.")
            AppLogger.e("Player", "Could not open separated audio tracks", error)
            if (selectedMode == PlaybackMode.AI) {
                aiOutputFile = null
                aiVocalOutputFile = null
                controller.pause()
                isPlaying = false
            }
            onShowNotice(context.getString(R.string.playback_stems_failed), true)
            return
        }
        controller.setStemVolumes(musicIntensity, vocalsIntensity)
        controller.openStems(
            timelineUri = uri,
            musicUri = Uri.fromFile(musicFile).toString(),
            vocalsUri = Uri.fromFile(vocalsFile).toString(),
            segmentStartMs = segmentStartMs,
            segmentEndMs = segmentEndMs,
            startPositionMs = startPositionMs,
            playWhenReady = resumePlayback,
            onError = { error ->
                AppLogger.e("Player", "Could not open separated audio tracks", error)
                if (selectedMode == PlaybackMode.AI) {
                    aiOutputFile = null
                    aiVocalOutputFile = null
                    controller.pause()
                    isPlaying = false
                }
                onShowNotice(context.getString(R.string.playback_stems_failed), true)
            },
        ) {
            syncPlaybackTimeline()
        }
    }

    fun stopAiPlaybackAfterFailure() {
        if (selectedMode == PlaybackMode.AI) {
            controller.release()
            isPlaying = false
            durationMs = 0
            positionMs = 0
            loopStartMs = 0
            loopEndMs = 0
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
            val taskSettings = AiSeparationSettings(task.overlapSeconds, task.windowSeconds)
            aiProcessingSettings = taskSettings
            aiOutputSettings = taskSettings
            aiOutputSettingsKey = task.settingsKey
            aiOutputProfileId = task.id
            aiOutputStartMs = task.clipStartMs
            aiOutputEndMs = task.clipEndMs
            aiOverlapSeconds = task.overlapSeconds
            aiWindowSeconds = task.windowSeconds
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

            val musicPreview = task.previewMusicPath?.let(::File)?.takeIf { it.isFile }
            val vocalsPreview = task.previewVocalsPath?.let(::File)?.takeIf { it.isFile }
            aiPreviewMusicFile = musicPreview
            aiPreviewVocalsFile = vocalsPreview
            aiPreviewDurationMs = task.previewDurationMs
            aiPreviewStartPositionMs = task.previewStartMs
            if (musicPreview != null && vocalsPreview != null) {
                val previewEndMs = minOf(
                    task.clipEndMs,
                    task.clipStartMs + task.previewDurationMs,
                )
                if (selectedMode == PlaybackMode.AI && aiPreviewActive) {
                    val filesChanged =
                        aiOutputFile?.absolutePath != musicPreview.absolutePath ||
                            aiVocalOutputFile?.absolutePath != vocalsPreview.absolutePath
                    aiOutputFile = musicPreview
                    aiVocalOutputFile = vocalsPreview
                    aiOutputSettings = AiSeparationSettings(task.overlapSeconds, task.windowSeconds)
                    aiOutputSettingsKey = task.settingsKey
                    aiOutputProfileId = task.id
                    aiOutputStartMs = task.clipStartMs
                    val rangeChanged = aiOutputEndMs != previewEndMs
                    aiOutputEndMs = previewEndMs
                    controller.setVocalReduction(0f)
                    if (filesChanged) {
                        val current = controller.positionMs
                        val previewPosition = current.takeIf {
                            it >= task.clipStartMs && it < previewEndMs
                        } ?: task.clipStartMs
                        openAiStems(
                            musicFile = musicPreview,
                            vocalsFile = vocalsPreview,
                            segmentStartMs = task.clipStartMs,
                            segmentEndMs = previewEndMs,
                            startPositionMs = previewPosition,
                            resumePlayback = aiPreviewWantsPlayback,
                        )
                    } else if (rangeChanged) {
                        controller.updateStemRange(task.clipStartMs, previewEndMs)
                    }
                } else {
                    aiOutputStartMs = task.clipStartMs
                    aiOutputEndMs = previewEndMs
                }
            } else {
                aiOutputStartMs = task.clipStartMs
                aiOutputEndMs = task.clipEndMs
            }
        } else if (aiQueueTaskId != null && aiProcessing) {
            val wasCancelled = aiCancelRequested
            val finishedTaskId = aiQueueTaskId
            val shouldResume = aiPreviewWantsPlayback && visible
            aiProcessing = false
            aiQueueTaskId = null
            aiDownloadingModel = false
            aiWaitingForNetwork = false
            aiEtaSeconds = -1L
            aiThreadCount = 0
            aiPreviewActive = false

            if (wasCancelled) {
                controller.pause()
                aiOutputFile = null
                aiVocalOutputFile = null
                aiOutputSettingsKey = null
                aiOutputSettings = null
                aiOutputProfileId = null
                restoreSavedAiProfileOnEntry = false
                onShowNotice(context.getString(R.string.ai_processing_canceled), false)
            } else if (selectedMode == PlaybackMode.AI) {
                val cachedVariants = withContext(Dispatchers.IO) {
                    AiVocalRemover.findCachedVariants(context, Uri.parse(uri))
                }
                aiCachedVariants = cachedVariants
                val wantedProfileId = if (aiProfileSelectedDuringProcessing) {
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
                    rememberAiProfileSelection(readyVariant.id)
                    openAiStems(
                        musicFile = readyVariant.files.music,
                        vocalsFile = readyVariant.files.vocals,
                        segmentStartMs = readyVariant.startMs,
                        segmentEndMs = readyVariant.endMs,
                        startPositionMs = controller.positionMs,
                        resumePlayback = shouldResume,
                    )
                } else {
                    aiOutputFile = null
                    aiVocalOutputFile = null
                    aiOutputSettings = null
                    aiOutputSettingsKey = null
                    aiOutputProfileId = null
                }
            }

            aiCancelRequested = false
            aiProgress = 0f
            aiProcessingSettings = null
            aiProfileSelectedDuringProcessing = false
            aiPreviewWantsPlayback = false
            aiPreviewMusicFile = null
            aiPreviewVocalsFile = null
            aiPreviewDurationMs = 0
        }
    }

    fun startAiSeparation(skipDownloadConfirmation: Boolean = false) {
        if (!aiAvailableOnDevice || aiProcessing) {
            if (!aiAvailableOnDevice) selectedMode = PlaybackMode.LIVE
            return
        }

        val requestedSettings = currentAiSettings()
        val clipStart = loopStartMs.coerceAtLeast(0)
        val clipEnd = loopEndMs.coerceAtLeast(clipStart + 1)
        if (durationMs <= 0 || clipEnd <= clipStart) return

        val cachedVariant = aiCachedVariants.firstOrNull {
            it.settings == requestedSettings &&
                it.startMs == clipStart &&
                it.endMs == clipEnd
        }
        if (cachedVariant != null) {
            aiOutputFile = cachedVariant.files.music
            aiVocalOutputFile = cachedVariant.files.vocals
            aiOutputSettingsKey = AiVocalRemover.settingsKey(cachedVariant.settings)
            aiOutputSettings = cachedVariant.settings
            aiOutputProfileId = cachedVariant.id
            aiOutputStartMs = cachedVariant.startMs
            aiOutputEndMs = cachedVariant.endMs
            rememberAiProfileSelection(cachedVariant.id)
            selectedMode = PlaybackMode.AI
            controller.setVocalReduction(0f)
            openAiStems(
                musicFile = cachedVariant.files.music,
                vocalsFile = cachedVariant.files.vocals,
                segmentStartMs = cachedVariant.startMs,
                segmentEndMs = cachedVariant.endMs,
                startPositionMs = controller.positionMs,
                resumePlayback = controller.playWhenReady || aiPreviewWantsPlayback,
            )
            return
        }

        if (!skipDownloadConfirmation &&
            AiVocalRemover.requiresModelDownloadConfirmation(context)
        ) {
            showAiDownloadConfirmation = true
            return
        }

        val startPosition = controller.positionMs
        val resumePlayback = controller.playWhenReady || aiPreviewWantsPlayback
        val runNumberKey = "next-run:$uri"
        val runNumber = aiProfilePreferences.getInt(runNumberKey, aiCachedVariants.size + 1)
            .coerceAtLeast(1)
        aiProfilePreferences.edit().putInt(runNumberKey, runNumber + 1).apply()
        val dateTime = java.text.SimpleDateFormat(
            "yyyy-MM-dd HH:mm",
            language.locale(),
        ).format(java.util.Date())
        val profileName = context.getString(R.string.ai_run_name, runNumber, dateTime)

        selectedMode = PlaybackMode.AI
        aiProcessing = true
        aiCancelRequested = false
        aiSessionProcessingStats = null
        aiAdvancedSettingsExpanded = false
        aiThreadCount = 0
        aiProcessingSettings = requestedSettings
        aiProfileSelectedDuringProcessing = false
        aiOutputSettingsKey = AiVocalRemover.settingsKey(requestedSettings)
        aiOutputSettings = requestedSettings
        aiOutputProfileId = null
        aiOutputStartMs = clipStart
        aiOutputEndMs = clipEnd
        aiOutputFile = null
        aiVocalOutputFile = null
        aiPreviewMusicFile = null
        aiPreviewVocalsFile = null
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
        aiQueueTaskId = AiProcessingQueue.enqueue(
            context = context,
            sourceUri = Uri.parse(uri),
            title = title,
            settings = requestedSettings,
            sourceDurationMs = durationMs,
            clipStartMs = clipStart,
            clipEndMs = clipEnd,
            profileName = profileName,
        )
        aiOutputProfileId = aiQueueTaskId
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
        // Remember the prior play state even while no AI preview is ready yet.
        aiPreviewWantsPlayback = resumePlayback
        controller.setVocalReduction(0f)
        aiSessionProcessingStats = null
        aiAdvancedSettingsExpanded = false

        if (aiProcessing) {
            aiProfileSelectedDuringProcessing = false
            aiPreviewActive = true
            val previewMusic = aiPreviewMusicFile?.takeIf { it.isFile }
            val previewVocals = aiPreviewVocalsFile?.takeIf { it.isFile }
            if (previewMusic != null && previewVocals != null) {
                val previewStart = activeQueueTask?.clipStartMs ?: aiOutputStartMs
                val previewEnd = minOf(
                    activeQueueTask?.clipEndMs ?: aiOutputEndMs,
                    previewStart + aiPreviewDurationMs,
                )
                val previewPosition = currentPosition.takeIf {
                    it >= previewStart && it < previewEnd
                } ?: previewStart
                aiPreviewStartPositionMs = previewPosition
                aiOutputFile = previewMusic
                aiVocalOutputFile = previewVocals
                aiOutputSettings = aiProcessingSettings
                aiOutputSettingsKey = activeQueueTask?.settingsKey
                    ?: aiProcessingSettings?.let { AiVocalRemover.settingsKey(it) }
                aiOutputProfileId = activeQueueTask?.id
                aiOutputStartMs = previewStart
                aiOutputEndMs = previewEnd
                openAiStems(
                    musicFile = previewMusic,
                    vocalsFile = previewVocals,
                    segmentStartMs = previewStart,
                    segmentEndMs = previewEnd,
                    startPositionMs = previewPosition,
                    resumePlayback = resumePlayback,
                )
            } else {
                // A not-yet-produced partial result always starts at the beginning.
                aiPreviewStartPositionMs = activeQueueTask?.clipStartMs ?: aiOutputStartMs
                aiOutputFile = null
                aiVocalOutputFile = null
                aiOutputProfileId = activeQueueTask?.id
                aiOutputSettingsKey = activeQueueTask?.settingsKey
                    ?: aiProcessingSettings?.let(AiVocalRemover::settingsKey)
                aiOutputSettings = aiProcessingSettings
                // Keep the source paused; AI mode must never fall back to original audio.
            }
            return
        }

        aiPreviewActive = false
        aiOutputFile = null
        aiVocalOutputFile = null
        aiOutputSettingsKey = null
        aiOutputSettings = null
        restoreSavedAiProfileOnEntry = true
        // Cached profiles are restored by the AI-mode effect; no processing is started automatically.
    }

    fun selectCachedAiVariant(variant: AiSeparationVariant) {
        if (exportInProgress) return
        if (aiProcessing) aiProfileSelectedDuringProcessing = true
        val shouldResume = controller.playWhenReady || aiPreviewWantsPlayback
        aiPreviewActive = false
        aiPreviewWantsPlayback = shouldResume
        aiOverlapSeconds = variant.settings.overlapSeconds
        aiWindowSeconds = variant.settings.windowSeconds
        aiOutputFile = variant.files.music
        aiVocalOutputFile = variant.files.vocals
        aiOutputSettingsKey = AiVocalRemover.settingsKey(variant.settings)
        aiOutputSettings = variant.settings
        aiOutputProfileId = variant.id
        aiOutputStartMs = variant.startMs
        aiOutputEndMs = variant.endMs
        loopStartMs = variant.startMs
        loopEndMs = variant.endMs
        controller.setPlaybackLoopRange(loopStartMs, loopEndMs)
        rememberAiProfileSelection(variant.id)
        selectedMode = PlaybackMode.AI
        openAiStems(
            musicFile = variant.files.music,
            vocalsFile = variant.files.vocals,
            segmentStartMs = variant.startMs,
            segmentEndMs = variant.endMs,
            startPositionMs = controller.positionMs,
            resumePlayback = shouldResume,
        )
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
        aiOutputSettings = AiSeparationSettings(task.overlapSeconds, task.windowSeconds)
        aiOutputSettingsKey = task.settingsKey
        aiOutputProfileId = task.id
        aiOutputStartMs = task.clipStartMs
        aiOutputEndMs = minOf(task.clipEndMs, task.clipStartMs + task.previewDurationMs)
        aiOutputFile = null
        aiVocalOutputFile = null
        selectedMode = PlaybackMode.AI
        controller.setVocalReduction(0f)
        val musicFile = aiPreviewMusicFile?.takeIf { it.isFile } ?: return
        val vocalsFile = aiPreviewVocalsFile?.takeIf { it.isFile } ?: return
        val previewEnd = minOf(task.clipEndMs, task.clipStartMs + aiPreviewDurationMs)
        loopStartMs = task.clipStartMs
        loopEndMs = task.clipEndMs
        controller.setPlaybackLoopRange(loopStartMs, loopEndMs)
        aiOutputEndMs = previewEnd
        aiOutputFile = musicFile
        aiVocalOutputFile = vocalsFile
        aiOutputEndMs = previewEnd
        openAiStems(
            musicFile = musicFile,
            vocalsFile = vocalsFile,
            segmentStartMs = task.clipStartMs,
            segmentEndMs = previewEnd,
            startPositionMs = task.clipStartMs,
            resumePlayback = false,
        )
    }

    LaunchedEffect(uri, selectedMode, aiProcessing, activeQueueTask?.id) {
        if (selectedMode == PlaybackMode.AI && !aiProcessing && activeQueueTask == null) {
            val cachedVariants = withContext(Dispatchers.IO) {
                AiVocalRemover.findCachedVariants(context, Uri.parse(uri))
            }
            aiCachedVariants = cachedVariants

            if (restoreSavedAiProfileOnEntry && !aiProcessing) {
                restoreSavedAiProfileOnEntry = false
                val rememberedId = aiProfilePreferences.getString("last-profile:$uri", null)
                val restoredVariant = cachedVariants.firstOrNull {
                    it.id == rememberedId
                } ?: cachedVariants.maxByOrNull { it.createdAt }

                if (restoredVariant != null) {
                    selectCachedAiVariant(restoredVariant)
                } else {
                    aiOutputFile = null
                    aiVocalOutputFile = null
                    aiOutputSettingsKey = null
                    aiOutputSettings = null
                    aiOutputProfileId = null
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
                        if (profileId != null && AiVocalRemover.renameProfile(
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
                        startAiSeparation(skipDownloadConfirmation = true)
                    },
                ) {
                    Text(context.getString(R.string.download_and_continue))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAiDownloadConfirmation = false }) {
                    Text(context.getString(R.string.not_now))
                }
            },
        )
    }

    if (showDeleteAiConfirmation) {
        AlertDialog(
            onDismissRequest = { showDeleteAiConfirmation = false },
            title = { Text(context.getString(R.string.delete_profile_title)) },
            text = { Text(context.getString(R.string.delete_profile_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAiConfirmation = false
                        val selectedVariant = aiCachedVariants.firstOrNull {
                            it.id == aiOutputProfileId
                        }
                        if (selectedVariant != null &&
                            AiVocalRemover.deleteCachedVariant(context, Uri.parse(uri), selectedVariant)
                        ) {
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
                                openSourceMode(PlaybackMode.LIVE)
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

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text(context.getString(R.string.rename_file_title)) },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text(context.getString(R.string.file_name)) },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameTrack(renameText)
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
            val hasAvailableAiStems =
                aiOutputFile?.isFile == true && aiVocalOutputFile?.isFile == true
            val canControlPlayback = !exportInProgress &&
                (selectedMode != PlaybackMode.AI || hasAvailableAiStems)
            val selectedAiSettings = currentAiSettings()
            val selectedAiSettingsKey = AiVocalRemover.settingsKey(selectedAiSettings)
            val hasSelectedAiResult = aiOutputFile?.isFile == true &&
                aiVocalOutputFile?.isFile == true
            val selectedVariantForCurrentSettings = aiCachedVariants.firstOrNull {
                it.id == aiOutputProfileId
            }
            val hasCurrentSettingsResult = hasSelectedAiResult &&
                aiOutputSettingsKey == selectedAiSettingsKey &&
                selectedVariantForCurrentSettings != null &&
                selectedVariantForCurrentSettings.settings == selectedAiSettings &&
                selectedVariantForCurrentSettings.startMs == loopStartMs &&
                selectedVariantForCurrentSettings.endMs == loopEndMs
            val hasCachedVariantForCurrentSettings = aiCachedVariants.any {
                it.settings == selectedAiSettings &&
                    it.startMs == loopStartMs &&
                    it.endMs == loopEndMs
            }
            val aiAvailableRange = when {
                aiProcessing && aiPreviewActive && activeQueueTask != null && activeQueueTask.previewDurationMs > 0 -> {
                    activeQueueTask.clipStartMs to minOf(
                        activeQueueTask.clipEndMs,
                        activeQueueTask.clipStartMs + activeQueueTask.previewDurationMs,
                    )
                }
                hasAvailableAiStems && aiOutputProfileId != null -> aiOutputStartMs to aiOutputEndMs
                else -> null
            }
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
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = context.getString(R.string.back),
                            tint = MaterialTheme.colorScheme.onBackground,
                        )
                    }
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    IconButton(
                        onClick = {
                            renameText = title
                            showRenameDialog = true
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = context.getString(R.string.rename_file),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            if (!isLandscape) {
                item(key = "pitch-control") {
                    PitchShiftPanel(
                        pitchHalves = pitchHalves,
                        compact = false,
                        enabled = canControlPlayback,
                        modifier = Modifier.fillMaxWidth(),
                        onDecrease = {
                            pitchHalves = (pitchHalves - 1).coerceAtLeast(-24)
                            controller.setPitchHalves(pitchHalves)
                        },
                        onIncrease = {
                            pitchHalves = (pitchHalves + 1).coerceAtMost(24)
                            controller.setPitchHalves(pitchHalves)
                        },
                        onReset = {
                            pitchHalves = 0
                            controller.setPitchHalves(0)
                        },
                    )
                    Spacer(Modifier.height(6.dp))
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
                            ) {
                                Text(
                                    text = formatTime(0),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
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
                                Canvas(
                                    modifier = Modifier.fillMaxWidth(0.9f).height(4.dp),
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
                                    aiAvailableRange?.let { range ->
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
                                    modifier = Modifier.fillMaxWidth(0.9f),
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

                        if (isLandscape) {
                            Spacer(Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PitchShiftPanel(
                                    pitchHalves = pitchHalves,
                                    compact = true,
                                    enabled = canControlPlayback,
                                    modifier = Modifier.weight(1f).height(132.dp),
                                    onDecrease = {
                                        pitchHalves = (pitchHalves - 1).coerceAtLeast(-24)
                                        controller.setPitchHalves(pitchHalves)
                                    },
                                    onIncrease = {
                                        pitchHalves = (pitchHalves + 1).coerceAtMost(24)
                                        controller.setPitchHalves(pitchHalves)
                                    },
                                    onReset = {
                                        pitchHalves = 0
                                        controller.setPitchHalves(0)
                                    },
                                )
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    shape = RoundedCornerShape(24.dp),
                                    modifier = Modifier.weight(1f).height(132.dp),
                                ) {
                                    Box(
                                        modifier = Modifier.fillMaxSize().padding(6.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        PlaybackTransportControls(
                                            modifier = Modifier.fillMaxWidth(),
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
                                    }
                                }
                            }
                        } else {
                            Spacer(Modifier.height(10.dp))
                            PlaybackTransportControls(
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



                        if (aiProcessing || !hasSelectedAiResult || aiSessionProcessingStats != null) {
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
                                    } else if (!hasSelectedAiResult) {
                                        Spacer(Modifier.height(8.dp))
                                        Text(
                                            text = context.getString(R.string.nothing_starts_automatically),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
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
                                Text(
                                    text = context.getString(R.string.fast_stereo_cancellation_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                    }

                    val hasCachedAiStems = aiOutputFile?.isFile == true &&
                        aiVocalOutputFile?.isFile == true
                    val hasPreviewAiStems = aiProcessing &&
                        aiPreviewMusicFile?.isFile == true &&
                        aiPreviewVocalsFile?.isFile == true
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
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = context.getString(R.string.music),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "${(musicIntensity * 100).toInt()}%",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Slider(

                                    modifier = Modifier.fillMaxWidth(0.9f),
                                    value = musicIntensity,
                                    onValueChange = { value ->
                                        musicIntensity = value
                                        controller.setStemVolumes(musicIntensity, vocalsIntensity)
                                    },
                                    enabled = !exportInProgress,
                                    valueRange = 0f..1f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.primary,
                                        activeTrackColor = MaterialTheme.colorScheme.primary,
                                    ),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = context.getString(R.string.vocals),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "${(vocalsIntensity * 100).toInt()}%",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Slider(

                                    modifier = Modifier.fillMaxWidth(0.9f),
                                    value = vocalsIntensity,
                                    onValueChange = { value ->
                                        vocalsIntensity = value
                                        controller.setStemVolumes(musicIntensity, vocalsIntensity)
                                    },
                                    enabled = !exportInProgress,
                                    valueRange = 0f..1f,
                                    colors = SliderDefaults.colors(
                                        thumbColor = MaterialTheme.colorScheme.primary,
                                        activeTrackColor = MaterialTheme.colorScheme.primary,
                                    ),
                                )
                                Text(
                                    text = context.getString(R.string.stems_aligned_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }

                    val canExportCurrentMode = selectedMode != PlaybackMode.AI ||
                        (aiOutputSettingsKey != null && aiOutputFile?.isFile == true &&
                            aiVocalOutputFile?.isFile == true)

                    if (canExportCurrentMode) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                onClick = {
                                    createDocumentLauncher.launch(
                                        if (selectedMode == PlaybackMode.AI) suggestedAiMixName else suggestedOutputName,
                                    )
                                },
                                enabled = !exportInProgress && !aiProcessing && canExportCurrentMode,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    context.getString(R.string.save),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                )
                            }

                            OutlinedButton(
                                onClick = { shareCurrentAudio() },
                                enabled = !exportInProgress && !aiProcessing && canExportCurrentMode,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                            ) {
                                Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    context.getString(R.string.share),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    if (selectedMode == PlaybackMode.AI && (aiProcessing || !hasCurrentSettingsResult)) {
                        Spacer(Modifier.height(10.dp))
                        Button(
                            onClick = {
                                if (aiProcessing) cancelAiSeparation()
                                else startAiSeparation()
                            },
                            enabled = !aiCancelRequested && (aiProcessing || !exportInProgress),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            if (aiProcessing && aiCancelRequested) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(context.getString(R.string.canceling))
                            } else {
                                val actionLabel = when {
                                    aiProcessing -> R.string.cancel_ai
                                    hasCachedVariantForCurrentSettings -> R.string.load_saved_result
                                    else -> R.string.start_ai_processing
                                }
                                Text(context.getString(actionLabel))
                            }
                        }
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
                        val selectedVariant = aiCachedVariants.firstOrNull {
                            it.id == aiOutputProfileId
                        }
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
                                    modifier = Modifier.fillMaxWidth()
                                        .clickable { aiResultsExpanded = !aiResultsExpanded },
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
                                    Icon(
                                        if (aiResultsExpanded) Icons.Default.ExpandLess
                                        else Icons.Default.ExpandMore,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (aiResultsExpanded) {
                                    aiCachedVariants.forEach { variant ->
                                        val isSelected = variant.id == aiOutputProfileId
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
                                                                tint = MaterialTheme.colorScheme.primary,
                                                            )
                                                        }
                                                        IconButton(
                                                            onClick = { showDeleteAiConfirmation = true },
                                                            modifier = Modifier.size(36.dp),
                                                        ) {
                                                            Icon(
                                                                Icons.Default.Delete,
                                                                contentDescription = context.getString(R.string.delete_selected_profile),
                                                                tint = MaterialTheme.colorScheme.error,
                                                            )
                                                        }
                                                    }
                                                }
                                                if (isSelected) {
                                                    Text(
                                                        text = context.getString(
                                                            R.string.result_range,
                                                            formatTime(variant.startMs),
                                                            formatTime(variant.endMs),
                                                        ),
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                    Text(
                                                        text = context.getString(
                                                            R.string.result_settings,
                                                            formatSeconds(variant.settings.overlapSeconds, language.locale()),
                                                            variant.settings.windowSeconds,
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
                                                } else {
                                                    Text(
                                                        text = context.getString(
                                                            R.string.result_range,
                                                            formatTime(variant.startMs),
                                                            formatTime(variant.endMs),
                                                        ),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                    )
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
                                        steps = 18,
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
                                    Spacer(Modifier.height(8.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(context.getString(R.string.processing_window), style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                                        Text("${aiWindowSeconds} s", style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary)
                                    }
                                    Slider(

                                        modifier = Modifier.fillMaxWidth(0.9f),
                                        value = aiWindowSeconds.toFloat(),
                                        onValueChange = { aiWindowSeconds = (it / 5f).roundToInt() * 5 },
                                        enabled = !aiProcessing && !exportInProgress,
                                        valueRange = AiVocalRemover.MIN_WINDOW_SECONDS.toFloat()..AiVocalRemover.MAX_WINDOW_SECONDS.toFloat(),
                                        steps = ((AiVocalRemover.MAX_WINDOW_SECONDS - AiVocalRemover.MIN_WINDOW_SECONDS) / 5 - 1).coerceAtLeast(0),
                                    )
                                    Text(context.getString(
                                        R.string.overlap_explanation,
                                        AiVocalRemover.MIN_WINDOW_SECONDS,
                                        AiVocalRemover.MAX_WINDOW_SECONDS,
                                    ),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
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

@Composable
private fun PitchShiftPanel(
    pitchHalves: Int,
    compact: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    onReset: () -> Unit,
) {
    val context = LocalContext.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(24.dp),
        modifier = modifier,
    ) {
        if (compact) {
            // In landscape, keep the heading at the top and center the controls vertically.
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = context.getString(R.string.pitch_shift),
                    modifier = Modifier.align(Alignment.TopCenter),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                PitchAdjustControls(
                    pitchHalves = pitchHalves,
                    compact = true,
                    enabled = enabled,
                    modifier = Modifier.align(Alignment.Center),
                    onDecrease = onDecrease,
                    onIncrease = onIncrease,
                    onReset = onReset,
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = context.getString(R.string.pitch_shift),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(10.dp))
                PitchAdjustControls(
                    pitchHalves = pitchHalves,
                    compact = false,
                    enabled = enabled,
                    onDecrease = onDecrease,
                    onIncrease = onIncrease,
                    onReset = onReset,
                )
            }
        }
    }
}

@Composable
private fun PitchAdjustControls(
    pitchHalves: Int,
    compact: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    onReset: () -> Unit,
) {
    val context = LocalContext.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PitchButton(
            label = "−",
            enabled = enabled,
            buttonSize = if (compact) 52.dp else 60.dp,
            onClick = onDecrease,
        )
        Surface(
            onClick = onReset,
            enabled = enabled && pitchHalves != 0,
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0f),
            modifier = Modifier
                .width(if (compact) 88.dp else 112.dp)
                .height(if (compact) 52.dp else 60.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = formatPitch(pitchHalves),
                    style = if (compact) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
                if (pitchHalves != 0) {
                    Text(
                        text = context.getString(R.string.reset),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                    )
                }
            }
        }
        PitchButton(
            label = "+",
            enabled = enabled,
            buttonSize = if (compact) 52.dp else 60.dp,
            onClick = onIncrease,
        )
    }
}

private enum class PlaybackMode {
    ORIGINAL,
    LIVE,
    AI,
}

@Composable
private fun PlaybackTransportControls(
    modifier: Modifier = Modifier,
    enabled: Boolean,
    isPlaying: Boolean,
    onSkipBack: () -> Unit,
    onTogglePlayback: () -> Unit,
    onSkipForward: () -> Unit,
) {
    val controlSize = 56.dp
    val iconSize = 30.dp
    val playSize = 64.dp
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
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
                    modifier = Modifier.size(34.dp),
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
private fun PitchButton(
    label: String,
    enabled: Boolean = true,
    buttonSize: androidx.compose.ui.unit.Dp = 64.dp,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
        modifier = Modifier.size(buttonSize),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxSize(),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private fun formatPitch(halves: Int): String {
    if (halves == 0) return "0"
    val sign = if (halves > 0) "+" else "−"
    val absHalves = abs(halves)
    val value = if (absHalves % 2 == 0) {
        (absHalves / 2).toString()
    } else if (absHalves == 1) {
        "½"
    } else {
        (absHalves / 2).toString() + "½"
    }
    return sign + value
}

private fun formatTime(ms: Int): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

private fun formatMegabytes(bytes: Long, locale: Locale): String =
    String.format(locale, "%.1f", bytes.coerceAtLeast(0L) / (1024f * 1024f))

private const val MIN_PLAYBACK_LOOP_MS = 500
private const val PLAYBACK_LOOP_CHECK_INTERVAL_MS = 25L
private const val SHARE_FILE_MAX_AGE_MS = 7L * 24L * 60L * 60L * 1_000L

private fun formatRate(value: Double, locale: Locale): String =
    String.format(locale, "%.2f", value)

private fun formatSeconds(value: Float, locale: Locale): String =
    String.format(locale, "%.2f", value)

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
