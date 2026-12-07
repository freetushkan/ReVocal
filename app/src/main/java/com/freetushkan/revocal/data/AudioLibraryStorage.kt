package com.freetushkan.revocal.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.Locale
import java.util.UUID

class AudioImportException(
    val reason: Reason,
    cause: Throwable? = null,
) : IOException(cause) {
    enum class Reason {
        UNSUPPORTED_FORMAT,
        INVALID_LINK,
        SOURCE_UNAVAILABLE,
        SERVER_ERROR,
        TOO_LARGE,
        EMPTY_FILE,
        STORAGE_ERROR,
        NETWORK_ERROR,
    }
}

/**
 * Owns durable copies of imported audio. The original source is never modified.
 */
class AudioLibraryStorage(context: Context) {

    private val appContext = context.applicationContext
    private val libraryDirectory = File(appContext.filesDir, LIBRARY_DIRECTORY)

    fun importFromUri(source: Uri, suppliedName: String? = null): Track {
        val resolver = appContext.contentResolver
        val mimeType = resolver.getType(source)?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        val sourceName = suppliedName ?: queryDisplayName(source) ?: source.lastPathSegment
        if (!isAudioCandidate(sourceName, mimeType)) {
            throw AudioImportException(AudioImportException.Reason.UNSUPPORTED_FORMAT)
        }
        val extension = chooseExtension(sourceName, mimeType)
        val displayName = normalizeDisplayName(sourceName, extension)
        return copyIntoLibrary(displayName, extension) {
            resolver.openInputStream(source)
                ?: throw AudioImportException(AudioImportException.Reason.SOURCE_UNAVAILABLE)
        }
    }

    /**
     * Downloads only direct audio resources. A known audio extension or an audio MIME
     * response Content-Type is required; HTML pages and generic web pages are rejected.
     */
    fun importFromUrl(rawUrl: String): Track {
        val sourceUrl = try {
            URL(rawUrl)
        } catch (error: Exception) {
            throw AudioImportException(AudioImportException.Reason.INVALID_LINK, error)
        }
        if (!sourceUrl.protocol.equals("http", true) && !sourceUrl.protocol.equals("https", true)) {
            throw AudioImportException(AudioImportException.Reason.INVALID_LINK)
        }

        val connection = (sourceUrl.openConnection() as? HttpURLConnection)
            ?: throw AudioImportException(AudioImportException.Reason.INVALID_LINK)
        try {
            connection.instanceFollowRedirects = true
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "ReVocal Android")
            val responseCode = try {
                connection.responseCode
            } catch (error: IOException) {
                throw AudioImportException(AudioImportException.Reason.NETWORK_ERROR, error)
            }
            if (responseCode !in 200..299) {
                throw AudioImportException(AudioImportException.Reason.SERVER_ERROR)
            }
            val finalProtocol = connection.url.protocol
            if (!finalProtocol.equals("http", true) && !finalProtocol.equals("https", true)) {
                throw AudioImportException(AudioImportException.Reason.INVALID_LINK)
            }

            val mimeType = connection.contentType
                ?.substringBefore(';')
                ?.trim()
                ?.lowercase(Locale.ROOT)
            val dispositionName = filenameFromContentDisposition(
                connection.getHeaderField("Content-Disposition"),
            )
            val pathName = connection.url.path
                .substringAfterLast('/')
                .takeIf { it.isNotBlank() }
                ?.let { URLDecoder.decode(it, Charsets.UTF_8.name()) }
            val sourceName = dispositionName ?: pathName
            if (!isAudioCandidate(sourceName, mimeType)) {
                throw AudioImportException(AudioImportException.Reason.UNSUPPORTED_FORMAT)
            }

            val extension = chooseExtension(sourceName, mimeType)
            val displayName = normalizeDisplayName(sourceName, extension)
            val contentLength = connection.contentLengthLong
            if (contentLength > MAX_IMPORT_BYTES) {
                throw AudioImportException(AudioImportException.Reason.TOO_LARGE)
            }
            return copyIntoLibrary(displayName, extension) {
                try {
                    connection.inputStream
                } catch (error: IOException) {
                    throw AudioImportException(AudioImportException.Reason.NETWORK_ERROR, error)
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    fun migrateLegacyTrack(track: Track): Track {
        if (!track.internalFileName.isNullOrBlank()) return track
        val copied = importFromUri(Uri.parse(track.uri), track.name)
        return copied.copy(
            addedAt = track.addedAt,
            lastOpenedAt = track.lastOpenedAt,
        )
    }

    fun deleteOwnedCopy(track: Track) {
        val internalName = track.internalFileName ?: return
        val candidate = File(libraryDirectory, internalName)
        if (candidate.canonicalFile.parentFile == libraryDirectory.canonicalFile) {
            candidate.delete()
        }
    }

    private fun copyIntoLibrary(
        displayName: String,
        extension: String,
        openSource: () -> java.io.InputStream,
    ): Track {
        if (!libraryDirectory.exists() && !libraryDirectory.mkdirs()) {
            throw AudioImportException(AudioImportException.Reason.STORAGE_ERROR)
        }
        val internalName = "audio-${UUID.randomUUID()}.$extension"
        val destination = File(libraryDirectory, internalName)
        try {
            openSource().use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(COPY_BUFFER_SIZE)
                    var totalBytes = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        totalBytes += count
                        if (totalBytes > MAX_IMPORT_BYTES) {
                            throw AudioImportException(AudioImportException.Reason.TOO_LARGE)
                        }
                        output.write(buffer, 0, count)
                    }
                    output.fd.sync()
                    if (totalBytes <= 0L) {
                        throw AudioImportException(AudioImportException.Reason.EMPTY_FILE)
                    }
                }
            }
            val fileUri = FileProvider.getUriForFile(
                appContext,
                appContext.packageName + ".fileprovider",
                destination,
            )
            val now = System.currentTimeMillis()
            return Track(
                uri = fileUri.toString(),
                name = displayName,
                addedAt = now,
                lastOpenedAt = now,
                internalFileName = internalName,
            )
        } catch (error: Exception) {
            destination.delete()
            throw error
        }
    }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
        }
    }.getOrNull()

    private fun isAudioCandidate(name: String?, mimeType: String?): Boolean {
        val normalizedMime = mimeType?.lowercase(Locale.ROOT)
        if (normalizedMime?.startsWith("audio/") == true) return true
        // Reject clearly non-audio content, but accept known audio file extensions
        // when messaging apps report a generic or vendor-specific MIME type.
        if (normalizedMime != null && (
                normalizedMime.startsWith("text/") ||
                    normalizedMime.startsWith("image/") ||
                    normalizedMime.startsWith("video/") ||
                    normalizedMime in setOf(
                        "application/pdf",
                        "application/zip",
                        "application/json",
                        "application/xml",
                    )
            )
        ) return false
        val extension = name
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        return extension in AUDIO_EXTENSIONS
    }

    private fun chooseExtension(name: String?, mimeType: String?): String {
        val originalExtension = name
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it in AUDIO_EXTENSIONS }
        return originalExtension ?: extensionForMime(mimeType) ?: "audio"
    }

    private fun normalizeDisplayName(name: String?, extension: String): String {
        val cleaned = (name ?: "Audio file")
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
            .replace('/', '_')
            .replace('\\', '_')
            .trim()
            .take(MAX_DISPLAY_NAME_LENGTH)
            .ifBlank { "Audio file" }
        val currentExtension = cleaned.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (currentExtension in AUDIO_EXTENSIONS) cleaned else "$cleaned.$extension"
    }

    private fun filenameFromContentDisposition(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val encoded = Regex("""filename\*=(?:UTF-8'')?([^;]+)""", RegexOption.IGNORE_CASE)
            .find(value)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.trim('"')
            ?.let { URLDecoder.decode(it, Charsets.UTF_8.name()) }
        if (!encoded.isNullOrBlank()) return encoded
        return Regex("""filename=([^;]+)""", RegexOption.IGNORE_CASE)
            .find(value)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.trim('"')
            ?.takeIf { it.isNotBlank() }
    }

    private fun extensionForMime(mimeType: String?): String? = when (mimeType?.lowercase(Locale.ROOT)) {
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/mp4", "audio/x-m4a" -> "m4a"
        "audio/aac", "audio/aacp" -> "aac"
        "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/ogg", "application/ogg" -> "ogg"
        "audio/opus" -> "opus"
        "audio/webm" -> "webm"
        "audio/x-matroska" -> "mka"
        "audio/x-ms-wma" -> "wma"
        "audio/aiff", "audio/x-aiff" -> "aiff"
        "audio/amr" -> "amr"
        else -> null
    }

    private companion object {
        const val LIBRARY_DIRECTORY = "library"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 30_000
        const val COPY_BUFFER_SIZE = 64 * 1024
        const val MAX_IMPORT_BYTES = 1_073_741_824L
        const val MAX_DISPLAY_NAME_LENGTH = 180
        val AUDIO_EXTENSIONS = setOf(
            "mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus",
            "wma", "aiff", "aif", "amr", "3gp", "webm", "mka",
        )
    }
}
