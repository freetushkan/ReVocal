package com.freetushkan.revocal.audio

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.os.PowerManager
import androidx.media3.common.util.UnstableApi
import com.freetushkan.revocal.util.AppLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

enum class AiQueueStatus {
    WAITING,
    PROCESSING,
    FINALIZING,
}

data class AiQueueTask(
    val id: String,
    val uri: String,
    val title: String,
    val settingsKey: String,
    val overlapSeconds: Float,
    val windowSeconds: Int,
    val threads: Int,
    val profileName: String,
    val clipStartMs: Int,
    val clipEndMs: Int,
    val sourceDurationMs: Int,
    val combineWithProfileId: String? = null,
    val status: AiQueueStatus = AiQueueStatus.WAITING,
    val progress: Float = 0f,
    val downloadingModel: Boolean = false,
    val downloadedBytes: Long = 0L,
    val downloadTotalBytes: Long = 66_762_795L,
    val waitingForNetwork: Boolean = false,
    val threadCount: Int = 0,
    val previewMusicPaths: List<String> = emptyList(),
    val previewVocalsPaths: List<String> = emptyList(),
    val previewMusicDurationsUs: List<Long> = emptyList(),
    val previewVocalsDurationsUs: List<Long> = emptyList(),
    val previewDurationMs: Int = 0,
    val previewStartMs: Int = 0,
)

/**
 * Owns AI jobs independently of Compose destinations. Navigating away from a player
 * releases its playback controller, but does not cancel the queued separation job.
 * The mutex guarantees that only one model inference/encoding operation runs at a time.
 */
@UnstableApi
internal object AiProcessingQueue {
    const val OUT_OF_MEMORY_FAILURE = "__AI_OUT_OF_MEMORY__"
    private val mutex = Mutex()
    private val stateLock = Any()
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val taskJobs = mutableMapOf<String, Job>()
    private var queueWakeLock: PowerManager.WakeLock? = null
    private val mutableTasks = MutableStateFlow<List<AiQueueTask>>(emptyList())
    private val mutableFailures = MutableStateFlow<Map<String, String>>(emptyMap())

    val tasks: StateFlow<List<AiQueueTask>> = mutableTasks.asStateFlow()
    val failures: StateFlow<Map<String, String>> = mutableFailures.asStateFlow()

    fun enqueue(
        context: Context,
        sourceUri: Uri,
        title: String,
        settings: AiSeparationSettings,
        sourceDurationMs: Int,
        clipStartMs: Int,
        clipEndMs: Int,
        profileName: String,
        combineWithProfileId: String? = null,
        requestedProfileId: String? = null,
    ): String {
        val uri = sourceUri.toString()
        val existingTask = synchronized(stateLock) {
            mutableTasks.value.firstOrNull { it.uri == uri }
        }
        if (existingTask != null) return existingTask.id

        val id = requestedProfileId ?: UUID.randomUUID().toString()
        val appContext = context.applicationContext
        val normalized = AiVocalRemover.settingsForDevice(appContext, settings)
        val task = AiQueueTask(
            id = id,
            uri = uri,
            title = title,
            settingsKey = AiVocalRemover.settingsKey(normalized),
            overlapSeconds = normalized.overlapSeconds,
            windowSeconds = normalized.windowSeconds,
            threads = normalized.threads,
            profileName = profileName,
            clipStartMs = clipStartMs.coerceAtLeast(0),
            clipEndMs = clipEndMs.coerceAtLeast(clipStartMs + 1),
            sourceDurationMs = sourceDurationMs,
            combineWithProfileId = combineWithProfileId,
        )
        synchronized(stateLock) {
            mutableTasks.value = mutableTasks.value + task
            mutableFailures.value = mutableFailures.value - uri
            acquireQueueWakeLockLocked(appContext)
        }

        val job = workerScope.launch(start = CoroutineStart.LAZY) {
            try {
                mutex.withLock {
                    update(id) { it.copy(status = AiQueueStatus.PROCESSING) }
                    var computeStartedAtMs = 0L
                    AiVocalRemover.separate(
                        context = appContext,
                        sourceUri = sourceUri,
                        settings = normalized,
                        profileId = id,
                        profileName = profileName,
                        clipStartMs = task.clipStartMs,
                        clipEndMs = task.clipEndMs,
                        onProgress = { progress ->
                            if (computeStartedAtMs == 0L) {
                                computeStartedAtMs = SystemClock.elapsedRealtime()
                            }
                            update(id) {
                                it.copy(
                                    progress = maxOf(it.progress, progress.coerceIn(0f, 1f)),
                                    downloadingModel = false,
                                    waitingForNetwork = false,
                                )
                            }
                        },
                        onDownloadProgress = { downloaded, total, waiting ->
                            update(id) {
                                it.copy(
                                    downloadedBytes = downloaded,
                                    downloadTotalBytes = total.coerceAtLeast(AiVocalRemover.MODEL_SIZE_BYTES),
                                    downloadingModel = downloaded < total,
                                    waitingForNetwork = waiting,
                                )
                            }
                        },
                        onPreviewAvailable = { preview ->
                            update(id) {
                                it.copy(
                                    previewMusicPaths = preview.musicSegments.map { it.absolutePath },
                                    previewVocalsPaths = preview.vocalsSegments.map { it.absolutePath },
                                    previewMusicDurationsUs = preview.musicSegmentDurationsUs,
                                    previewVocalsDurationsUs = preview.vocalsSegmentDurationsUs,
                                    previewDurationMs = preview.durationMs,
                                    previewStartMs = preview.startMs,
                                )
                            }
                        },
                        onThreadCountSelected = { count ->
                            update(id) { it.copy(threadCount = count) }
                        },
                    )

                    update(id) {
                        it.copy(status = AiQueueStatus.FINALIZING, progress = 1f)
                    }
                    val elapsedMs = if (computeStartedAtMs > 0L) {
                        (SystemClock.elapsedRealtime() - computeStartedAtMs).coerceAtLeast(1L)
                    } else {
                        0L
                    }
                    withContext(Dispatchers.IO) {
                        if (elapsedMs > 0L && sourceDurationMs > 0) {
                            AiVocalRemover.saveProcessingStats(
                                context = appContext,
                                sourceUri = sourceUri,
                                profileId = id,
                                elapsedMs = elapsedMs,
                                sourceDurationMs = (task.clipEndMs - task.clipStartMs).coerceAtLeast(1),
                            )
                        }
                        task.combineWithProfileId?.let { baseProfileId ->
                            check(
                                AiVocalRemover.appendCachedVariant(
                                    context = appContext,
                                    sourceUri = sourceUri,
                                    baseProfileId = baseProfileId,
                                    addedProfileId = id,
                                ),
                            ) {
                                "The new AI segment could not be added to the selected result."
                            }
                        }
                    }
                }
            } catch (error: CancellationException) {
                AppLogger.i("AI", "Queued separation cancelled: " + title)
            } catch (error: OutOfMemoryError) {
                AppLogger.e("AI", "Out of memory during separation: " + title, error)
                System.gc()
                synchronized(stateLock) {
                    mutableFailures.value = mutableFailures.value + (uri to OUT_OF_MEMORY_FAILURE)
                }
            } catch (error: Exception) {
                val detail = error.localizedMessage ?: error.javaClass.simpleName
                AppLogger.e("AI", "Queued separation failed: " + title, error)
                synchronized(stateLock) {
                    mutableFailures.value = mutableFailures.value + (uri to detail)
                }
            } finally {
                finish(id)
            }
        }
        synchronized(stateLock) {
            taskJobs[id] = job
        }
        job.start()
        return id
    }

    fun cancel(context: Context, taskId: String) {
        val task = synchronized(stateLock) {
            mutableTasks.value.firstOrNull { it.id == taskId }
        } ?: return
        if (task.downloadingModel) {
            AiVocalRemover.cancelModelDownload(context.applicationContext)
        }
        val job = synchronized(stateLock) { taskJobs[taskId] }
        job?.cancel(CancellationException("Canceled by user."))
    }

    fun updateTitle(uri: String, title: String) {
        synchronized(stateLock) {
            mutableTasks.value = mutableTasks.value.map { task ->
                if (task.uri == uri) task.copy(title = title) else task
            }
        }
    }

    fun dismissFailure(uri: String) {
        synchronized(stateLock) {
            mutableFailures.value = mutableFailures.value - uri
        }
    }

    private fun finish(taskId: String) {
        synchronized(stateLock) {
            mutableTasks.value = mutableTasks.value.filterNot { it.id == taskId }
            taskJobs.remove(taskId)
            if (mutableTasks.value.isEmpty()) releaseQueueWakeLockLocked()
        }
    }

    /** Keep the CPU awake across queued jobs, including the gap between two tasks. */
    private fun acquireQueueWakeLockLocked(context: Context) {
        if (queueWakeLock?.isHeld == true) return
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        runCatching {
            powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "ReVocal:AiQueue",
            ).apply {
                setReferenceCounted(false)
                acquire(6L * 60L * 60L * 1_000L)
            }
        }.onSuccess { lock ->
            queueWakeLock = lock
            AppLogger.i("AI", "Queue wake lock acquired for ${mutableTasks.value.size} task(s).")
        }.onFailure { error ->
            AppLogger.e("AI", "Could not acquire the AI queue wake lock.", error)
        }
    }

    private fun releaseQueueWakeLockLocked() {
        val lock = queueWakeLock ?: return
        if (lock.isHeld) {
            runCatching { lock.release() }
                .onFailure { error -> AppLogger.e("AI", "Could not release the AI queue wake lock.", error) }
        }
        queueWakeLock = null
        AppLogger.i("AI", "Queue wake lock released; no queued tasks remain.")
    }

    private fun update(taskId: String, transform: (AiQueueTask) -> AiQueueTask) {
        synchronized(stateLock) {
            mutableTasks.value = mutableTasks.value.map { task ->
                if (task.id == taskId) transform(task) else task
            }
        }
    }
}
