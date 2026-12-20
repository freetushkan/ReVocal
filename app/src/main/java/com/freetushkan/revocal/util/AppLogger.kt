package com.freetushkan.revocal.util

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.OutputStreamWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Persistent diagnostics in app-private storage.
 * Logs are split by local calendar day, and all stored diagnostics expire after seven days.
 * Java/Kotlin uncaught exceptions are synchronously written before Android's crash handler.
 */
object AppLogger {
    private const val LOG_FILE_PREFIX = "revocal-"
    private const val LOG_FILE_SUFFIX = ".log"
    private const val MAX_LOG_BYTES = 512L * 1024L
    private const val BACKUP_COUNT = 4
    private const val MAX_READ_CHARS = 5 * 512 * 1024
    private const val MAX_AI_ATTEMPT_FILES = 8
    private val LOG_RETENTION_MS = TimeUnit.DAYS.toMillis(7) - TimeUnit.HOURS.toMillis(1)
    private val PRUNE_INTERVAL_MS = TimeUnit.HOURS.toMillis(1)
    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "ReVocal-log-writer").apply { isDaemon = true }
    }

    @Volatile
    private var logFile: File? = null

    @Volatile
    private var logDirectory: File? = null

    @Volatile
    private var activeAiAttemptFile: File? = null

    @Volatile
    private var applicationContext: Context? = null

    @Volatile
    private var previousDefaultHandler: Thread.UncaughtExceptionHandler? = null

    private val crashTraceWritten = AtomicBoolean(false)
    private val handlerLock = Any()

    private class DefaultCrashHandler : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            handleUncaughtException(thread, error)
        }
    }

    private class ExplicitThreadCrashHandler(
        private val delegate: Thread.UncaughtExceptionHandler,
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            writeCrashTraceSafely(thread, error)
            runCatching { delegate.uncaughtException(thread, error) }
                .onFailure { Log.e("ReVocalCrash", "Previous thread crash handler failed.", it) }
            terminateAfterCrash()
        }
    }

    private val defaultCrashHandler = DefaultCrashHandler()
    private var lastPruneAtMs = 0L

    fun initialize(context: Context) {
        val appContext = context.applicationContext
        applicationContext = appContext
        val directory = File(appContext.filesDir, "logs")
        runCatching { directory.mkdirs() }
        val now = System.currentTimeMillis()
        val target = dailyLogFile(directory, now)
        val isNewProcess = synchronized(lock) {
            logDirectory = directory
            pruneExpiredLogsLocked(directory, now)
            val changed = logFile?.absolutePath != target.absolutePath
            logFile = target
            changed
        }
        installCrashHandler(appContext, Thread.currentThread())
        if (isNewProcess) i("App", "Application session started")
    }

    /**
     * Reasserts the process-wide handler and attaches the same capture path to the
     * current worker thread. AI inference runs on Dispatchers.IO, whose thread may
     * have a thread-specific handler that bypasses the process default.
     */
    private fun installCrashHandler(context: Context, thread: Thread) {
        synchronized(handlerLock) {
            val currentDefault = Thread.getDefaultUncaughtExceptionHandler()
            if (currentDefault !== defaultCrashHandler) {
                if (currentDefault !== null) previousDefaultHandler = currentDefault
                Thread.setDefaultUncaughtExceptionHandler(defaultCrashHandler)
            }

            val currentThreadHandler = thread.uncaughtExceptionHandler
            when {
                currentThreadHandler === defaultCrashHandler -> Unit
                currentThreadHandler is ExplicitThreadCrashHandler -> Unit
                currentThreadHandler is ThreadGroup ->
                    thread.uncaughtExceptionHandler = defaultCrashHandler
                else ->
                    thread.uncaughtExceptionHandler =
                        currentThreadHandler?.let(::ExplicitThreadCrashHandler) ?: defaultCrashHandler
            }
        }
        applicationContext = context.applicationContext
    }

    private fun handleUncaughtException(thread: Thread, error: Throwable) {
        writeCrashTraceSafely(thread, error)
        val delegate = previousDefaultHandler
        if (delegate != null && delegate !== defaultCrashHandler) {
            runCatching { delegate.uncaughtException(thread, error) }
                .onFailure { Log.e("ReVocalCrash", "Previous process crash handler failed.", it) }
        }
        terminateAfterCrash()
    }

    private fun terminateAfterCrash() {
        runCatching { android.os.Process.killProcess(android.os.Process.myPid()) }
        exitProcess(10)
    }

    private fun dailyLogFile(directory: File, timestampMs: Long): File {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(timestampMs))
        return File(directory, LOG_FILE_PREFIX + date + LOG_FILE_SUFFIX)
    }

    private fun currentLogFile(): File? {
        val directory = logDirectory ?: return logFile
        val target = dailyLogFile(directory, System.currentTimeMillis())
        return synchronized(lock) {
            if (logFile?.absolutePath != target.absolutePath) logFile = target
            target
        }
    }

    /**
     * Uses a unique crash file and deliberately avoids the normal logger lock: a
     * fatal exception may occur while another thread is inside the logger.
     * The stack is streamed directly to disk to avoid building a second large copy.
     */
    private fun writeCrashTraceSafely(thread: Thread, error: Throwable) {
        if (!crashTraceWritten.compareAndSet(false, true)) return
        val context = applicationContext
        if (context == null) {
            Log.e("ReVocalCrash", "Uncaught exception before application logging was initialized.", error)
            return
        }

        val directory = logDirectory ?: File(context.filesDir, "logs")
        val timestamp = System.currentTimeMillis()
        val crashDirectory = File(directory, "crashes")
        val target = File(
            crashDirectory,
            "crash-" + timestamp + "-" + android.os.Process.myPid() + "-" +
                Integer.toHexString(System.identityHashCode(thread)) + "-" + System.nanoTime() + ".log",
        )
        val header = buildString {
            appendLine("FATAL UNCAUGHT EXCEPTION")
            appendLine("time: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(timestamp)))
            appendLine("process: " + context.packageName)
            appendLine("pid: " + android.os.Process.myPid())
            appendLine("thread: " + thread.name)
            appendLine("exception: " + error.javaClass.name + ": " + (error.message ?: "no message"))
            appendLine()
        }

        val saved = runCatching {
            if (!crashDirectory.exists() && !crashDirectory.mkdirs()) {
                throw IllegalStateException("Could not create crash-log directory.")
            }
            FileOutputStream(target, false).use { output ->
                output.write(header.toByteArray(Charsets.UTF_8))
                val writer = PrintWriter(OutputStreamWriter(output, Charsets.UTF_8))
                error.printStackTrace(writer)
                writer.flush()
                output.fd.sync()
            }
        }.isSuccess

        if (!saved) {
            Log.e("ReVocalCrash", "Could not persist crash trace to app-private storage.", error)
            runCatching {
                val fallback = dailyLogFile(directory, timestamp)
                FileOutputStream(fallback, true).use { output ->
                    output.write(("\n" + header).toByteArray(Charsets.UTF_8))
                    val writer = PrintWriter(OutputStreamWriter(output, Charsets.UTF_8))
                    error.printStackTrace(writer)
                    writer.flush()
                    output.fd.sync()
                }
            }.onFailure { Log.e("ReVocalCrash", "Could not write fallback crash trace.", it) }
        } else {
            Log.e("ReVocalCrash", "Uncaught exception trace saved to " + target.absolutePath, error)
        }
    }

    /** Starts a separate, synchronously persisted trace for one AI run. */
    fun beginAiAttempt(context: Context, details: String) {
        installCrashHandler(context.applicationContext, Thread.currentThread())
        val directory = File(context.applicationContext.filesDir, "logs/ai-attempts")
        runCatching { directory.mkdirs() }
        val timestamp = System.currentTimeMillis()
        val target = File(
            directory,
            "ai-" + timestamp + "-" + android.os.Process.myPid() + "-" + System.nanoTime() + ".log",
        )
        synchronized(lock) {
            pruneExpiredLogsLocked(directory.parentFile ?: directory, timestamp)
            activeAiAttemptFile = target
            appendAiAttemptLocked(target, "BEGIN: " + details)
            directory.listFiles().orEmpty()
                .filter { it.isFile && it.name.endsWith(".log") }
                .sortedByDescending { it.lastModified() }
                .drop(MAX_AI_ATTEMPT_FILES)
                .forEach { it.delete() }
        }
    }

    /** Writes and fsyncs one breadcrumb before entering a native operation. */
    fun aiAttempt(stage: String) {
        applicationContext?.let { installCrashHandler(it, Thread.currentThread()) }
        synchronized(lock) {
            val target = activeAiAttemptFile ?: return
            if (isExpiredByNameOrTimestamp(target, System.currentTimeMillis())) {
                activeAiAttemptFile = null
                return
            }
            appendAiAttemptLocked(target, stage)
        }
    }

    /** Closes the current AI attempt with a durable result marker. */
    fun finishAiAttempt(result: String) {
        synchronized(lock) {
            val target = activeAiAttemptFile ?: return
            if (!isExpiredByNameOrTimestamp(target, System.currentTimeMillis())) {
                appendAiAttemptLocked(target, "END: " + result)
            }
            activeAiAttemptFile = null
        }
    }

    private fun appendAiAttemptLocked(target: File, message: String) {
        runCatching {
            target.parentFile?.mkdirs()
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val bytes = (timestamp + " AI: " + message + "\n").toByteArray(Charsets.UTF_8)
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
        val target = currentLogFile() ?: return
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
                    val now = System.currentTimeMillis()
                    pruneExpiredLogsIfNeededLocked(target.parentFile, now)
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
        val baseName = current.name
        for (index in BACKUP_COUNT downTo 2) {
            val previous = File(current.parentFile, baseName + "." + (index - 1))
            val destination = File(current.parentFile, baseName + "." + index)
            destination.delete()
            if (previous.exists()) previous.renameTo(destination)
        }
        val newestBackup = File(current.parentFile, baseName + ".1")
        newestBackup.delete()
        if (current.exists()) current.renameTo(newestBackup)
        current.delete()
    }

    private fun pruneExpiredLogsIfNeededLocked(directory: File?, now: Long) {
        if (directory == null || now - lastPruneAtMs < PRUNE_INTERVAL_MS) return
        pruneExpiredLogsLocked(directory, now)
    }

    private fun pruneExpiredLogsLocked(directory: File, now: Long) {
        if (directory.isDirectory) {
            directory.walkBottomUp().forEach { file ->
                if (file.isFile && isExpiredByNameOrTimestamp(file, now)) {
                    runCatching { file.delete() }
                } else if (file.isDirectory && file != directory && file.list().isNullOrEmpty()) {
                    runCatching { file.delete() }
                }
            }
        }
        lastPruneAtMs = now
    }

    private fun isExpiredByNameOrTimestamp(file: File, now: Long): Boolean {
        val dayMatch = Regex("^revocal-(\\d{4}-\\d{2}-\\d{2})\\.log(?:\\.\\d+)?$")
            .matchEntire(file.name)
        val timestamp = if (dayMatch != null) {
            runCatching {
                SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false }
                    .parse(dayMatch.groupValues[1])?.time
            }.getOrNull() ?: file.lastModified()
        } else {
            Regex("^(?:ai|crash|system)-(\\d+)-")
                .find(file.name)?.groupValues?.getOrNull(1)?.toLongOrNull()
                ?: file.lastModified()
        }
        return timestamp <= 0L || now - timestamp > LOG_RETENTION_MS
    }

    /**
     * Appends Android's process-exit metadata to the most recent unfinished AI attempt
     * for the dead PID. This preserves the final processing stage even when the OS
     * cannot provide a Java stack trace stream.
     */
    fun recordProcessExit(
        context: Context,
        timestamp: Long,
        pid: Int,
        details: String,
    ) {
        val directory = File(context.applicationContext.filesDir, "logs/ai-attempts")
        val unfinished = directory.listFiles().orEmpty()
            .filter { file ->
                file.isFile && file.name.startsWith("ai-") &&
                    file.name.removePrefix("ai-").split("-").getOrNull(1) == pid.toString()
            }
            .sortedByDescending { it.lastModified() }
            .firstOrNull() ?: return

        synchronized(lock) {
            val content = runCatching { unfinished.readText(Charsets.UTF_8) }.getOrDefault("")
            if (!content.contains("END: ") && !content.contains("PROCESS EXIT:")) {
                appendAiAttemptLocked(
                    unfinished,
                    "PROCESS EXIT: time=" +
                        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(timestamp)) +
                        " pid=" + pid + " " + details,
                )
            }
        }
    }

    /** Deletes all persisted logs and traces after draining queued writes. */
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
                directory.walkBottomUp()
                    .filter { it.isFile }
                    .forEach { file ->
                        if (!file.delete() && file.exists()) success = false
                    }
                directory.walkBottomUp()
                    .filter { it.isDirectory && it != directory }
                    .forEach { it.delete() }
            }
            lastPruneAtMs = 0L
            success
        }
    }

    fun readLogs(): String {
        val directory = logDirectory ?: return "Logger has not been initialized."
        runCatching { writer.submit {}.get(3, TimeUnit.SECONDS) }
        val content = synchronized(lock) {
            pruneExpiredLogsLocked(directory, System.currentTimeMillis())
            val files = directory.walkTopDown()
                .filter { file ->
                    file.isFile && (
                        file.extension == "log" ||
                            file.name.matches(Regex("^revocal-\\d{4}-\\d{2}-\\d{2}\\.log\\.\\d+$")) ||
                            file.name.matches(Regex("^revocal\\.log\\.\\d+$"))
                        )
                }
                .sortedBy { it.lastModified() }
                .toList()
            buildString {
                files.forEach { file ->
                    append("\n===== ")
                    append(file.relativeTo(directory).path)
                    append(" =====\n")
                    append(runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("[Could not read log file]"))
                    if (isNotEmpty() && last() != '\n') append('\n')
                }
            }
        }
        if (content.isBlank()) return "No log entries yet."
        return if (content.length > MAX_READ_CHARS) {
            "[Earlier log content omitted; showing logs retained for the last seven days]\n" +
                content.takeLast(MAX_READ_CHARS)
        } else content
    }
}
