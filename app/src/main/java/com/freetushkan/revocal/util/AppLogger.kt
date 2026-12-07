package com.freetushkan.revocal.util

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Persistent diagnostics stored in app-private storage, independent of Logcat.
 */
object AppLogger {
    private const val LOG_FILE_NAME = "revocal.log"
    private const val MAX_LOG_BYTES = 1024L * 1024L
    private const val MAX_READ_CHARS = 96 * 1024
    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "ReVocal-log-writer").apply { isDaemon = true }
    }

    @Volatile
    private var logFile: File? = null

    fun initialize(context: Context) {
        val file = File(context.applicationContext.filesDir, "logs/$LOG_FILE_NAME")
        file.parentFile?.mkdirs()
        logFile = file
        i("App", "Application session started")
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
        runCatching {
            writer.execute {
                synchronized(lock) {
                    runCatching {
                        if (target.exists() && target.length() + record.length > MAX_LOG_BYTES) {
                            val backup = File(target.parentFile, "$LOG_FILE_NAME.1")
                            backup.delete()
                            target.renameTo(backup)
                        }
                        target.appendText(record, Charsets.UTF_8)
                    }
                }
            }
        }
    }

    fun readLogs(): String {
        val target = logFile ?: return "Logger has not been initialized."
        val task = runCatching {
            writer.submit<String> {
                synchronized(lock) {
                    val backup = File(target.parentFile, "$LOG_FILE_NAME.1")
                    buildString {
                        if (backup.isFile) {
                            append(backup.readText(Charsets.UTF_8))
                            if (isNotEmpty() && last() != '\n') append('\n')
                        }
                        if (target.isFile) append(target.readText(Charsets.UTF_8))
                    }
                }
            }
        }.getOrNull()
        val content = runCatching {
            task?.get(3, TimeUnit.SECONDS)
                ?: target.takeIf { it.isFile }?.readText(Charsets.UTF_8).orEmpty()
        }.getOrElse { error ->
            "Unable to read the log: ${error.javaClass.simpleName}: ${error.message}"
        }
        if (content.isBlank()) return "No log entries yet."
        return if (content.length > MAX_READ_CHARS) {
            "[Earlier log content omitted; showing the most recent entries]\n" + content.takeLast(MAX_READ_CHARS)
        } else content
    }
}
