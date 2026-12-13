package com.freetushkan.revocal.util

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Reads Android's retained process-death records so a later app launch can report
 * whether a previous process was killed by the system or crashed in native code.
 */
internal object ProcessExitDiagnostics {
    private const val HISTORY_LIMIT = 8
    private const val MAX_TRACE_BYTES = 256 * 1024
    private const val MAX_TRACE_TEXT_CHARS = 32 * 1024

    fun read(context: Context): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return "Unavailable: Android process-exit history requires API 30 or later."
        }

        return runCatching {
            readApi30(context.applicationContext)
        }.getOrElse { error ->
            "Could not read process-exit history: ${error.javaClass.simpleName}: " +
                (error.message ?: "no details")
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun readApi30(context: Context): String {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return "Unavailable: ActivityManager service was not found."

        val exits = manager.getHistoricalProcessExitReasons(
            context.packageName,
            0,
            HISTORY_LIMIT,
        ).orEmpty()
            .filter { info ->
                info.processName == context.packageName ||
                    info.processName.startsWith(context.packageName + ":")
            }
            .sortedByDescending { it.timestamp }

        if (exits.isEmpty()) {
            return "No previous process-exit records are currently available from Android."
        }

        return buildString {
            exits.forEachIndexed { index, info ->
                if (index > 0) appendLine()
                appendLine("Exit #${index + 1}")
                appendLine("  time: ${formatTimestamp(info.timestamp)}")
                appendLine("  process: ${info.processName}")
                appendLine("  pid: ${info.pid}")
                appendLine("  reason: ${reasonName(info.reason)} (${info.reason})")
                appendLine("  status/signal: ${statusDescription(info)}")
                appendLine("  importance: ${info.importance}")
                appendLine("  PSS: ${memoryMb(info.pss)}")
                appendLine("  RSS: ${memoryMb(info.rss)}")
                val description = info.description
                    ?.replace(Regex("[\\r\\n]+"), " ")
                    ?.take(512)
                    ?.takeIf { it.isNotBlank() }
                if (description != null) appendLine("  description: $description")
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
        if (info.reason != ApplicationExitInfo.REASON_ANR &&
            info.reason != ApplicationExitInfo.REASON_CRASH_NATIVE
        ) {
            return
        }

        val trace = runCatching {
            info.traceInputStream?.use { input -> readLimited(input, MAX_TRACE_BYTES) }
        }.getOrNull()

        if (trace == null) {
            output.appendLine("  system trace: unavailable (Android may have no retained trace)")
            return
        }

        output.appendLine("  system trace: captured ${trace.size} bytes")
        val mostlyText = trace.count { byte ->
            val value = byte.toInt() and 0xff
            value == 9 || value == 10 || value == 13 || value in 32..126
        }.toDouble() / trace.size.coerceAtLeast(1) > 0.8

        if (mostlyText) {
            val text = String(trace, Charsets.UTF_8)
                .replace(Regex("[\\u0000-\\u0008\\u000B\\u000C\\u000E-\\u001F]"), "")
                .take(MAX_TRACE_TEXT_CHARS)
            output.appendLine("  system trace text:")
            text.lineSequence().forEach { output.appendLine("    $it") }
        } else {
            val strings = extractPrintableStrings(trace)
            output.appendLine("  native tombstone readable strings:")
            if (strings.isEmpty()) {
                output.appendLine("    No printable strings could be extracted from the binary trace.")
            } else {
                var written = 0
                for (value in strings) {
                    if (written + value.length > MAX_TRACE_TEXT_CHARS) break
                    output.appendLine("    $value")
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
            if (current.length >= 4) {
                values += current.toString().trim()
            }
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
