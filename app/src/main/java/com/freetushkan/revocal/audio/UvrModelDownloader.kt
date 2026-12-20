package com.freetushkan.revocal.audio

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import com.freetushkan.revocal.util.AppLogger
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Uses Android's system download service so model transfers survive screen changes,
 * process death, connectivity loss, and device restarts.
 */
internal object UvrModelDownloader {
    const val MODEL_SIZE_BYTES = 66_762_795L

    private const val MODEL_NAME = "UVR-MDX-NET-Voc_FT.onnx"
    private const val DOWNLOAD_NAME = "$MODEL_NAME.download"
    private const val MODEL_SHA256 =
        "e411182ce2c53541fefdcc99a8f46f2fe03978eb22038b9497c1d9d95a00fad4"
    private const val PREFS_NAME = "ai_model_download"
    private const val KEY_DOWNLOAD_ID = "download_id"
    private const val KEY_DOWNLOAD_URL = "download_url"
    private const val POLL_INTERVAL_MS = 400L

    // The pinned model is immutable. Verify it once per process, then reuse the
    // successful checksum while its path, size and modification time stay unchanged.
    @Volatile
    private var verifiedModelPath: String? = null

    @Volatile
    private var verifiedModelLength: Long = -1L

    @Volatile
    private var verifiedModelLastModified: Long = -1L

    // Hugging Face mirror of the exact upstream file, pinned to an immutable revision.
    // The GitHub release remains available as a fallback.
    private val downloadUrls = listOf(
        "https://huggingface.co/k2-fsa/sherpa-onnx-models/resolve/17675a4a2ff249e3ff98554623ac3dd8939565e8/source-separation-models/UVR-MDX-NET-Voc_FT.onnx",
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/source-separation-models/UVR-MDX-NET-Voc_FT.onnx",
    )

    fun isModelReady(context: Context): Boolean {
        val file = modelFile(context)
        return file.isFile && file.length() == MODEL_SIZE_BYTES
    }

    fun needsDownloadConfirmation(context: Context): Boolean =
        !isModelReady(context) && !hasPendingDownload(context)

    /** Removes the persistent DownloadManager transfer after an explicit cancel action. */
    fun cancelPendingDownload(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (id >= 0L) manager?.remove(id)
        clearDownload(prefs)
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?.let { File(it, DOWNLOAD_NAME).delete() }
    }

    fun hasPendingDownload(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        if (id < 0L) return false

        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: return false
        val snapshot = query(manager, id)
        if (snapshot == null || snapshot.status == DownloadManager.STATUS_FAILED) {
            prefs.edit().remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_URL).apply()
            return false
        }
        // A completed transfer may still be waiting for checksum validation/install.
        return true
    }

    suspend fun ensureModel(
        context: Context,
        onProgress: suspend (downloadedBytes: Long, totalBytes: Long, waitingForNetwork: Boolean) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        AppLogger.aiAttempt(
            "ensureModel entered: thread=" + Thread.currentThread().name,
        )
        val modelDir = File(context.filesDir, "models")
        AppLogger.aiAttempt("ensureModel: preparing model directory")
        if (!modelDir.exists() && !modelDir.mkdirs()) {
            throw IllegalStateException("Could not create the AI model directory.")
        }
        val destination = File(modelDir, MODEL_NAME)
        val installTemp = File(modelDir, "$MODEL_NAME.installing")

        val modelExists = destination.isFile
        val modelLength = if (modelExists) destination.length() else -1L
        val modelModified = if (modelExists) destination.lastModified() else -1L
        AppLogger.aiAttempt(
            "ensureModel: model probe exists=" + modelExists +
                " bytes=" + modelLength + " lastModified=" + modelModified,
        )
        val identityCached = modelExists &&
            modelLength == MODEL_SIZE_BYTES &&
            verifiedModelPath == destination.absolutePath &&
            verifiedModelLength == modelLength &&
            verifiedModelLastModified == modelModified
        val modelChecksumValid = when {
            !modelExists || modelLength != MODEL_SIZE_BYTES -> false
            identityCached -> {
                AppLogger.aiAttempt("ensureModel: SHA-256 skipped; this exact model file was verified in this process")
                true
            }
            else -> {
                AppLogger.aiAttempt("ensureModel: SHA-256 validation started")
                val actualSha256 = sha256(destination)
                val matches = actualSha256 == MODEL_SHA256
                AppLogger.aiAttempt("ensureModel: SHA-256 validation finished; matches=" + matches)
                if (matches) {
                    verifiedModelPath = destination.absolutePath
                    verifiedModelLength = modelLength
                    verifiedModelLastModified = modelModified
                }
                matches
            }
        }

        if (modelChecksumValid) {
            AppLogger.aiAttempt("ensureModel: existing model accepted")
            cleanupCompletedTransfer(context)
            AppLogger.aiAttempt("ensureModel: download-manager cleanup completed")
            onProgress(MODEL_SIZE_BYTES, MODEL_SIZE_BYTES, false)
            return@withContext destination
        }

        AppLogger.aiAttempt("ensureModel: existing model absent or invalid; preparing download")
        verifiedModelPath = null
        verifiedModelLength = -1L
        verifiedModelLastModified = -1L
        destination.delete()
        installTemp.delete()

        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
            ?: throw IllegalStateException("Android's download service is unavailable.")
        val externalDownloads = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?: throw IllegalStateException("App download storage is unavailable.")
        externalDownloads.mkdirs()
        val stagingFile = File(externalDownloads, DOWNLOAD_NAME)
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        var downloadUrl = prefs.getString(KEY_DOWNLOAD_URL, null)
            ?.takeIf { it in downloadUrls } ?: downloadUrls.first()
        var usedFallback = downloadUrl == downloadUrls.last()
        var downloadId = prefs.getLong(KEY_DOWNLOAD_ID, -1L)

        while (true) {
            currentCoroutineContext().ensureActive()

            var snapshot = if (downloadId >= 0L) query(manager, downloadId) else null
            if (snapshot == null) {
                if (downloadId >= 0L) {
                    // A missing row means the user or system removed this transfer.
                    // Do not silently enqueue it again; let the user explicitly retry.
                    manager.remove(downloadId)
                    clearDownload(prefs)
                    stagingFile.delete()
                    throw IllegalStateException(
                        "The AI model download was canceled or is no longer available. Tap AI to try again.",
                    )
                }
                clearDownload(prefs)
                stagingFile.delete()
                downloadId = enqueue(context, manager, prefs, downloadUrl)
                snapshot = query(manager, downloadId)
                    ?: throw IllegalStateException("Could not start the AI model download.")
            }

            when (snapshot.status) {
                DownloadManager.STATUS_PENDING,
                DownloadManager.STATUS_RUNNING,
                DownloadManager.STATUS_PAUSED -> {
                    val total = snapshot.totalBytes.takeIf { it > 0L } ?: MODEL_SIZE_BYTES
                    onProgress(
                        snapshot.downloadedBytes.coerceAtLeast(0L).coerceAtMost(total),
                        total,
                        snapshot.status == DownloadManager.STATUS_PAUSED,
                    )
                    delay(POLL_INTERVAL_MS)
                }

                DownloadManager.STATUS_SUCCESSFUL -> {
                    val validFile = stagingFile.isFile &&
                        stagingFile.length() == MODEL_SIZE_BYTES &&
                        sha256(stagingFile) == MODEL_SHA256

                    if (!validFile) {
                        manager.remove(downloadId)
                        clearDownload(prefs)
                        stagingFile.delete()
                        downloadId = -1L
                        if (!usedFallback) {
                            downloadUrl = downloadUrls.last()
                            usedFallback = true
                            continue
                        }
                        throw IllegalStateException(
                            "The AI model download completed, but its size or SHA-256 checksum is incorrect.",
                        )
                    }

                    stagingFile.copyTo(installTemp, overwrite = true)
                    if (!installTemp.renameTo(destination)) {
                        installTemp.copyTo(destination, overwrite = true)
                        installTemp.delete()
                    }
                    verifiedModelPath = destination.absolutePath
                    verifiedModelLength = destination.length()
                    verifiedModelLastModified = destination.lastModified()
                    AppLogger.aiAttempt(
                        "ensureModel: downloaded model installed and checksum identity cached; bytes=" +
                            verifiedModelLength,
                    )
                    manager.remove(downloadId)
                    clearDownload(prefs)
                    onProgress(MODEL_SIZE_BYTES, MODEL_SIZE_BYTES, false)
                    return@withContext destination
                }

                DownloadManager.STATUS_FAILED -> {
                    val reason = snapshot.reason
                    manager.remove(downloadId)
                    clearDownload(prefs)
                    stagingFile.delete()
                    downloadId = -1L
                    if (!usedFallback) {
                        downloadUrl = downloadUrls.last()
                        usedFallback = true
                        continue
                    }
                    throw IllegalStateException("The AI model download failed (error $reason).")
                }

                else -> {
                    manager.remove(downloadId)
                    clearDownload(prefs)
                    stagingFile.delete()
                    downloadId = -1L
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        destination
    }

    private fun enqueue(
        context: Context,
        manager: DownloadManager,
        prefs: android.content.SharedPreferences,
        url: String,
    ): Long {
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle("ReVocal AI model")
            .setDescription("UVR-MDX-NET · 66.8 MB")
            .setMimeType("application/octet-stream")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(false)
            .setDestinationInExternalFilesDir(
                context,
                Environment.DIRECTORY_DOWNLOADS,
                DOWNLOAD_NAME,
            )

        val id = manager.enqueue(request)
        if (!prefs.edit()
                .putLong(KEY_DOWNLOAD_ID, id)
                .putString(KEY_DOWNLOAD_URL, url)
                .commit()
        ) {
            manager.remove(id)
            throw IllegalStateException("Could not save the AI download state.")
        }
        return id
    }

    private fun cleanupCompletedTransfer(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val id = prefs.getLong(KEY_DOWNLOAD_ID, -1L)
        val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (id >= 0L) manager?.remove(id)
        clearDownload(prefs)
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            ?.let { File(it, DOWNLOAD_NAME).delete() }
    }

    private fun clearDownload(prefs: android.content.SharedPreferences) {
        prefs.edit().remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_URL).commit()
    }

    private data class DownloadSnapshot(
        val status: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val reason: Int,
    )

    private fun query(manager: DownloadManager, id: Long): DownloadSnapshot? {
        manager.query(DownloadManager.Query().setFilterById(id)).use { cursor ->
            if (cursor == null || !cursor.moveToFirst()) return null
            return DownloadSnapshot(
                status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                downloadedBytes = cursor.getLong(
                    cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR),
                ),
                totalBytes = cursor.getLong(
                    cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES),
                ),
                reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)),
            )
        }
    }

    private fun modelFile(context: Context): File =
        File(File(context.filesDir, "models"), MODEL_NAME)

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val block = ByteArray(256 * 1024)
            while (true) {
                val count = input.read(block)
                if (count < 0) break
                digest.update(block, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
