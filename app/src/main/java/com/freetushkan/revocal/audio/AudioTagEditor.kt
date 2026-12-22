package com.freetushkan.revocal.audio

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.freetushkan.revocal.data.AudioTags
import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import java.io.File
import java.nio.charset.Charset

/**
 * Reads source tags without modifying the imported original and embeds user-edited tags
 * into ReVocal's newly exported file.
 */
object AudioTagEditor {

    fun read(context: Context, sourceUri: Uri): AudioTags {
        // Android can read the usual tags directly from the content URI. Prefer this
        // path to avoid making a full temporary copy of large imported audio files.
        val platformTags = readWithPlatform(context, sourceUri)
        if (platformTags.hasAny) return platformTags

        // Fall back to the wider format support in Jaudiotagger only when Android
        // could not recover any usable metadata (including when its text was garbled).
        val temporary = copySourceToCache(context, sourceUri) ?: return AudioTags()
        return try {
            runCatching { readWithJaudiotagger(temporary) }.getOrDefault(AudioTags())
        } finally {
            temporary.delete()
        }
    }

    /** Writes all six fields, clearing empty ones instead of leaving stale source metadata. */
    fun write(file: File, tags: AudioTags) {
        require(file.isFile && file.length() > 0L) { "The exported audio file is missing." }
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tag ?: audioFile.createDefaultTag().also { audioFile.setTag(it) }
        setField(tag, FieldKey.ARTIST, tags.artist)
        setField(tag, FieldKey.TITLE, tags.title)
        setField(tag, FieldKey.ALBUM, tags.album)
        setField(tag, FieldKey.TRACK, tags.trackNumber.substringBefore('/').filter(Char::isDigit))
        setField(tag, FieldKey.YEAR, tags.year.filter(Char::isDigit).take(4))
        setField(tag, FieldKey.GENRE, tags.genre)
        AudioFileIO.write(audioFile)
    }

    private fun readWithJaudiotagger(file: File): AudioTags {
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tag ?: return AudioTags()
        fun value(key: FieldKey): String =
            cleanImportedText(runCatching { tag.getFirst(key) }.getOrNull())
        return AudioTags(
            artist = value(FieldKey.ARTIST),
            title = value(FieldKey.TITLE),
            album = value(FieldKey.ALBUM),
            trackNumber = value(FieldKey.TRACK).substringBefore('/'),
            year = value(FieldKey.YEAR),
            genre = value(FieldKey.GENRE),
        )
    }

    private fun readWithPlatform(context: Context, uri: Uri): AudioTags {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            fun value(key: Int): String = cleanImportedText(retriever.extractMetadata(key))
            AudioTags(
                artist = value(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                title = value(MediaMetadataRetriever.METADATA_KEY_TITLE),
                album = value(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                trackNumber = value(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER).substringBefore('/'),
                year = value(MediaMetadataRetriever.METADATA_KEY_YEAR),
                genre = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    value(MediaMetadataRetriever.METADATA_KEY_GENRE)
                } else {
                    ""
                },
            )
        } catch (_: Exception) {
            AudioTags()
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun copySourceToCache(context: Context, uri: Uri): File? = runCatching {
        val displayName = context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
        }
        val extension = displayName?.substringAfterLast('.', "")?.lowercase()
            ?.takeIf { it.matches(Regex("[a-z0-9]{2,6}")) }
            ?: uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
                ?.takeIf { it.matches(Regex("[a-z0-9]{2,6}")) }
            ?: "m4a"
        val temporary = File.createTempFile("revocal_tags_", ".$extension", context.cacheDir)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IllegalStateException("Could not open source audio for reading tags.")
            input.use { source ->
                temporary.outputStream().use { output -> source.copyTo(output) }
            }
            temporary
        } catch (error: Exception) {
            temporary.delete()
            throw error
        }
    }.getOrNull()

    private fun setField(
        tag: org.jaudiotagger.tag.Tag,
        key: FieldKey,
        value: String,
    ) {
        val cleaned = value.trim()
        if (cleaned.isBlank()) {
            runCatching { tag.deleteField(key) }
        } else {
            tag.setField(key, cleaned)
        }
    }

    /**
     * Recover common UTF-8/Windows-1251 and UTF-8/Windows-1252 mojibake only when a
     * complete round-trip candidate removes the tell-tale sequences. Unknown or
     * replacement-character text is left blank rather than shown as corrupted Cyrillic.
     */
    private fun cleanImportedText(raw: String?): String {
        val text = raw.orEmpty()
            .replace(Regex("[\\u0000-\\u001F\\u007F]"), "")
            .trim()
        if (text.isBlank() || '\uFFFD' in text) return ""

        val windows1251Mojibake = Regex("(?:[РС]\\p{IsCyrillic}){2,}")
        val windows1252Mojibake = Regex("(?:[ÐÑÃÂ].){2,}")
        val suspicious = windows1251Mojibake.containsMatchIn(text) ||
            windows1252Mojibake.containsMatchIn(text)
        if (!suspicious) return text

        val candidates = mutableListOf<String>()
        runCatching {
            val charset = Charset.forName("windows-1251")
            if (charset.newEncoder().canEncode(text)) {
                candidates += String(text.toByteArray(charset), Charsets.UTF_8)
            }
        }
        runCatching {
            val charset = Charset.forName("windows-1252")
            if (charset.newEncoder().canEncode(text)) {
                candidates += String(text.toByteArray(charset), Charsets.UTF_8)
            }
        }
        val repaired = candidates.firstOrNull { candidate ->
            candidate.isNotBlank() && '\uFFFD' !in candidate &&
                !windows1251Mojibake.containsMatchIn(candidate) &&
                !windows1252Mojibake.containsMatchIn(candidate) &&
                candidate.any { it in 'А'..'я' || it == 'Ё' || it == 'ё' }
        }
        return repaired?.trim().orEmpty()
    }
}
