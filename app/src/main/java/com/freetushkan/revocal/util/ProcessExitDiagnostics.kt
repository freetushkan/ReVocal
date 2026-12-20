package com.freetushkan.revocal.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Reads Android's retained process-death records so a later app launch can report
 * whether a previous process was killed by the system or crashed in native code.
 */
internal object ProcessExitDiagnostics {
    private const val HISTORY_LIMIT = 8
    private const val MAX_TRACE_BYTES = 256 * 1024
    private const val MAX_TRACE_TEXT_CHARS = 32 * 1024
    private val TRACE_RETENTION_MS = TimeUnit.DAYS.toMillis(7)

    fun read(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "Unavailable: Android process-exit history requires API 30 or later."
        }

        return runCatching {
            readApi30(context.applicationContext)
        }.getOrElse { error ->
            "Could not read process-exit history: " + error.javaClass.simpleName + ": " +
                (error.message ?: "no details")
        }
    }

    /**
     * Copies system-retained ANR traces and native tombstones into app-private logs.
     * Android keeps these in a shared circular buffer, so capture them at next startup.
     */
    fun persistRecentSystemTraces(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching { persistRecentSystemTracesApi30(context.applicationContext) }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun persistRecentSystemTracesApi30(context: Context) {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
        val now = System.currentTimeMillis()
        val earliest = now - TRACE_RETENTION_MS
        val exits = manager.getHistoricalProcessExitReasons(
            context.packageName,
            0,
            HISTORY_LIMIT,
        ).orEmpty()
            .filter { info ->
                (info.processName == context.packageName ||
                    info.processName.startsWith(context.packageName + ":")) &&
                    info.timestamp in earliest..now &&
                    (info.reason == ApplicationExitInfo.REASON_ANR ||
                        info.reason == ApplicationExitInfo.REASON_CRASH ||
                        info.reason == ApplicationExitInfo.REASON_CRASH_NATIVE)
            }
            .sortedByDescending { it.timestamp }
            .take(4)

        val directory = File(context.filesDir, "logs/crashes")
        if (!directory.exists() && !directory.mkdirs()) return

        exits.forEach { info ->
            val target = File(directory, "system-" + info.timestamp + "-" + info.pid + ".log")
            if (target.exists()) return@forEach
            val trace = runCatching {
                info.traceInputStream?.use { input -> readLimited(input, MAX_TRACE_BYTES) }
            }.getOrNull()

            val details = "reason=" + reasonName(info.reason) +
                " status=" + statusDescription(info) +
                " description=" + (info.description ?: "none")
            AppLogger.recordProcessExit(context, info.timestamp, info.pid, details)

            if (trace == null &&
                info.reason != ApplicationExitInfo.REASON_CRASH
            ) return@forEach

            val contents = buildString {
                appendLine("SYSTEM-CAPTURED PROCESS EXIT")
                appendLine("time: " + formatTimestamp(info.timestamp))
                appendLine("process: " + info.processName)
                appendLine("pid: " + info.pid)
                appendLine("reason: " + reasonName(info.reason) + " (" + info.reason + ")")
                appendLine("status/signal: " + statusDescription(info))
                appendLine("description: " + (info.description ?: "none"))
                appendLine()
                if (trace == null) {
                    appendLine("Java crash: Android did not provide a system stack-trace stream.")
                    appendLine("The app-side uncaught-exception handler should create crash-*.log.")
                } else {
                    appendTraceBytes(this, trace)
                }
            }
            runCatching {
                FileOutputStream(target, false).use { output ->
                    output.write(contents.toByteArray(Charsets.UTF_8))
                    output.fd.sync()
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readApi30(context: Context): String {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return "Unavailable: ActivityManager service was not found."

        val now = System.currentTimeMillis()
        val earliest = now - TRACE_RETENTION_MS
        val exits = manager.getHistoricalProcessExitReasons(
            context.packageName,
            0,
            HISTORY_LIMIT,
        ).orEmpty()
            .filter { info ->
                info.timestamp in earliest..now &&
                    (info.processName == context.packageName ||
                        info.processName.startsWith(context.packageName + ":"))
            }
            .sortedByDescending { it.timestamp }

        if (exits.isEmpty()) {
            return "No previous process-exit records are currently available from Android."
        }

        return buildString {
            exits.forEachIndexed { index, info ->
                if (index > 0) appendLine()
                appendLine("Exit #" + (index + 1))
                appendLine("  time: " + formatTimestamp(info.timestamp))
                appendLine("  process: " + info.processName)
                appendLine("  pid: " + info.pid)
                appendLine("  reason: " + reasonName(info.reason) + " (" + info.reason + ")")
                appendLine("  status/signal: " + statusDescription(info))
                appendLine("  importance: " + info.importance)
                appendLine("  PSS: " + memoryMb(info.pss))
                appendLine("  RSS: " + memoryMb(info.rss))
                val description = info.description
                    ?.replace(Regex("[\\r\\n]+"), " ")
                    ?.take(512)
                    ?.takeIf { it.isNotBlank() }
                if (description != null) appendLine("  description: " + description)
                appendTrace(this, info)
            }
        }.trimEnd()
    }

    private fun reasonName(reason: Int): String = when (reason) {
        0 -> "UNKNOWN"
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "DEPENDENCY_DIED"
        13 -> "OTHER"
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        16 -> "PACKAGE_UPDATED"
        17 -> "UNDELIVERED_BROADCAST"
        18 -> "UNDELIVERED_RESULT"
        else -> "UNKNOWN"
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun statusDescription(info: ApplicationExitInfo): String {
        val status = info.status
        if (info.reason != ApplicationExitInfo.REASON_SIGNALED &&
            info.reason != ApplicationExitInfo.REASON_CRASH_NATIVE
        ) {
            return status.toString()
        }
        val signal = when (status) {
            4 -> "SIGILL"
            5 -> "SIGTRAP"
            6 -> "SIGABRT"
            7 -> "SIGBUS"
            8 -> "SIGFPE"
            9 -> "SIGKILL"
            11 -> "SIGSEGV"
            13 -> "SIGPIPE"
            else -> null
        }
        return if (signal == null) status.toString() else "$status ($signal)"
    }

    private fun memoryMb(kilobytes: Long): String =
        if (kilobytes <= 0L) {
            "unavailable"
        } else {
            String.format(Locale.US, "%.1f MiB", kilobytes / 1024.0)
        }

    private fun formatTimestamp(timestamp: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z", Locale.US).format(Date(timestamp))

    @RequiresApi(Build.VERSION_CODES.R)
    private fun appendTrace(output: StringBuilder, info: ApplicationExitInfo) {
        if (info.reason == ApplicationExitInfo.REASON_CRASH) {
            output.appendLine(
                "  Java stack trace: not exposed by Android process-exit history; " +
                    "look for app-private logs/crashes/crash-*.log.",
            )
            return
        }
        if (info.reason != ApplicationExitInfo.REASON_ANR &&
            info.reason != ApplicationExitInfo.REASON_CRASH_NATIVE
        ) return

        val trace = runCatching {
            info.traceInputStream?.use { input -> readLimited(input, MAX_TRACE_BYTES) }
        }.getOrNull()

        if (trace == null) {
            output.appendLine("  system trace: unavailable (Android may have no retained trace)")
            return
        }
        appendTraceBytes(output, trace, "  ")
    }

    private fun appendTraceBytes(output: StringBuilder, trace: ByteArray, indent: String = "") {
        if (trace.isEmpty()) {
            output.appendLine(indent + "system trace: empty")
            return
        }
        output.appendLine(indent + "system trace: captured " + trace.size + " bytes")
        val mostlyText = trace.count { byte ->
            val value = byte.toInt() and 0xff
            value == 9 || value == 10 || value == 13 || value in 32..126
        }.toDouble() / trace.size.coerceAtLeast(1) > 0.8

        if (mostlyText) {
            val text = String(trace, Charsets.UTF_8)
                .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
                .take(MAX_TRACE_TEXT_CHARS)
            output.appendLine(indent + "system trace text:")
            text.lineSequence().forEach { output.appendLine(indent + "  " + it) }
        } else {
            val strings = extractPrintableStrings(trace)
            output.appendLine(indent + "native tombstone readable strings:")
            if (strings.isEmpty()) {
                output.appendLine(indent + "  No printable strings could be extracted from the binary trace.")
            } else {
                var written = 0
                for (value in strings) {
                    if (written + value.length > MAX_TRACE_TEXT_CHARS) break
                    output.appendLine(indent + "  " + value)
                    written += value.length + 1
                }
            }
        }
    }

    private fun readLimited(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4 * 1024)
        while (output.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
            if (count <= 0) break
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun extractPrintableStrings(bytes: ByteArray): List<String> {
        val values = mutableListOf<String>()
        val current = StringBuilder()
        fun flush() {
            if (current.length >= 4) values += current.toString().trim()
            current.setLength(0)
        }

        bytes.forEach { byte ->
            val value = byte.toInt() and 0xff
            if (value in 32..126 || value == 9) {
                if (current.length < 1024) current.append(value.toChar())
            } else {
                flush()
            }
        }
        flush()
        return values.asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
            .take(256)
            .toList()
    }
}
