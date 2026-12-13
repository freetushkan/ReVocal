package com.freetushkan.revocal.util

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Persistent diagnostics in app-private storage.
 * Each app session gets a new file; four previous sessions are retained.
 */
object AppLogger {
    private const val LOG_FILE_NAME = "revocal.log"
    private const val MAX_LOG_BYTES = 512L * 1024L
    private const val BACKUP_COUNT = 4
    private const val MAX_READ_CHARS = 5 * 512 * 1024
    private const val MAX_AI_ATTEMPT_FILES = 8
    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "ReVocal-log-writer").apply { isDaemon = true }
    }

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var activeAiAttemptFile: File? = null

    fun initialize(context: Context) {
        val file = File(context.applicationContext.filesDir, "logs/$LOG_FILE_NAME")
        file.parentFile?.mkdirs()
        val isNewProcess = synchronized(lock) {
            // MainActivity can be recreated several times in one process. Rotate
            // only once per process, otherwise one session is split over backups.
            if (logFile?.absolutePath == file.absolutePath) {
                false
            } else {
                if (file.isFile && file.length() > 0L) rotateLocked(file)
                logFile = file
                true
            }
        }
        if (isNewProcess) i("App", "Application session started")
    }

    /**
     * Starts a separate, synchronously persisted trace for one AI run.
     * It is not rotated with the normal session log, so a native crash cannot
     * erase the last known processing stage on the next launch.
     */
    fun beginAiAttempt(context: Context, details: String) {
        val directory = File(context.applicationContext.filesDir, "logs/ai-attempts")
        runCatching { directory.mkdirs() }
        val target = File(
            directory,
            "ai-${System.currentTimeMillis()}-${android.os.Process.myPid()}-${System.nanoTime()}.log",
        )
        synchronized(lock) {
            activeAiAttemptFile = target
            appendAiAttemptLocked(target, "BEGIN: $details")
            directory.listFiles().orEmpty()
                .filter { it.isFile && it.name.endsWith(".log") }
                .sortedByDescending { it.lastModified() }
                .drop(MAX_AI_ATTEMPT_FILES)
                .forEach { it.delete() }
        }
    }

    /** Writes and fsyncs one breadcrumb before entering a native operation. */
    fun aiAttempt(stage: String) {
        val target = activeAiAttemptFile ?: return
        synchronized(lock) { appendAiAttemptLocked(target, stage) }
    }

    /** Closes the current AI attempt with a durable result marker. */
    fun finishAiAttempt(result: String) {
        val target = activeAiAttemptFile ?: return
        synchronized(lock) {
            appendAiAttemptLocked(target, "END: $result")
            if (activeAiAttemptFile == target) activeAiAttemptFile = null
        }
    }

    private fun appendAiAttemptLocked(target: File, message: String) {
        runCatching {
            target.parentFile?.mkdirs()
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
                .format(Date())
            val bytes = "$timestamp AI: $message\n".toByteArray(Charsets.UTF_8)
            FileOutputStream(target, true).use { output ->
                output.write(bytes)
                output.fd.sync()
            }
        }
    }

    fun d(tag: String, message: String) = enqueue("DEBUG", tag, message, null)
    fun i(tag: String, message: String) = enqueue("INFO", tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = enqueue("WARN", tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = enqueue("ERROR", tag, message, error)

    private fun enqueue(level: String, tag: String, message: String, error: Throwable?) {
        val target = logFile ?: return
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
        val record = buildString {
            append(timestamp).append(' ').append(level).append('/').append(tag).append(": ")
                .append(message).append('\n')
            if (error != null) {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                append(trace)
                if (!trace.endsWith('\n')) append('\n')
            }
        }
        val write = Runnable {
            synchronized(lock) {
                runCatching {
                    val bytes = record.toByteArray(Charsets.UTF_8)
                    if (target.exists() && target.length() + bytes.size > MAX_LOG_BYTES) {
                        rotateLocked(target)
                    }
                    FileOutputStream(target, true).use { output ->
                        output.write(bytes)
                        if (level == "WARN" || level == "ERROR") output.fd.sync()
                    }
                }
            }
        }
        runCatching {
            if (level == "WARN" || level == "ERROR") {
                writer.submit(write).get(2, TimeUnit.SECONDS)
            } else {
                writer.execute(write)
            }
        }
    }

    private fun rotateLocked(current: File) {
        for (index in BACKUP_COUNT downTo 2) {
            val previous = File(current.parentFile, "$LOG_FILE_NAME.${index - 1}")
            val destination = File(current.parentFile, "$LOG_FILE_NAME.$index")
            destination.delete()
            if (previous.exists()) previous.renameTo(destination)
        }
        val newestBackup = File(current.parentFile, "$LOG_FILE_NAME.1")
        newestBackup.delete()
        if (current.exists()) current.renameTo(newestBackup)
        current.delete()
    }


    /**
     * Deletes the current session log, rotated logs, and all persisted AI-attempt traces.
     * Drain the writer queue first so older queued records cannot re-create deleted files.
     */
    fun clearLogs(context: Context): Boolean {
        val flushed = runCatching {
            writer.submit {}.get(3, TimeUnit.SECONDS)
        }.isSuccess
        if (!flushed) return false

        val directory = File(context.applicationContext.filesDir, "logs")
        return synchronized(lock) {
            activeAiAttemptFile = null
            var success = true
            if (directory.isDirectory) {
                directory.walkTopDown()
                    .filter { file ->
                        file.isFile && (
                            file.name == LOG_FILE_NAME ||
                                file.name.startsWith("$LOG_FILE_NAME.") ||
                                file.name.endsWith(".log")
                            )
                    }
                    .forEach { file ->
                        if (!file.delete() && file.exists()) success = false
                    }
            }
            success
        }
    }

    fun readLogs(): String {
        val target = logFile ?: return "Logger has not been initialized."
        // Flush queued ordinary records first. If this times out, still read every
        // retained file rather than falling back to the current session alone.
        runCatching { writer.submit {}.get(3, TimeUnit.SECONDS) }
        val content = synchronized(lock) {
            buildString {
                for (index in BACKUP_COUNT downTo 1) {
                    val backup = File(target.parentFile, "$LOG_FILE_NAME.$index")
                    if (backup.isFile) {
                        append(backup.readText(Charsets.UTF_8))
                        if (isNotEmpty() && last() != '\n') append('\n')
                    }
                }
                if (target.isFile) {
                    append(target.readText(Charsets.UTF_8))
                    if (isNotEmpty() && last() != '\n') append('\n')
                }

                val attemptsDirectory = File(target.parentFile, "ai-attempts")
                val attempts = attemptsDirectory.listFiles().orEmpty()
                    .filter { it.isFile && it.name.endsWith(".log") }
                    .sortedBy { it.lastModified() }
                    .takeLast(MAX_AI_ATTEMPT_FILES)
                attempts.forEach { attempt ->
                    append("\n===== ")
                    append(attempt.name)
                    append(" =====\n")
                    append(attempt.readText(Charsets.UTF_8))
                    if (isNotEmpty() && last() != '\n') append('\n')
                }
            }
        }
        if (content.isBlank()) return "No log entries yet."
        return if (content.length > MAX_READ_CHARS) {
            "[Earlier log content omitted; showing the most recent sessions and AI attempts]\n" +
                content.takeLast(MAX_READ_CHARS)
        } else content
    }
}
