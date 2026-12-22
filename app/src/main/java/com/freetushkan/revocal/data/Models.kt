package com.freetushkan.revocal.data

/** An audio file selected by the user through SAF. */
data class Track(
    val uri: String,
    val name: String,
    val addedAt: Long,
    val lastOpenedAt: Long = 0L,
    /** File name of the app-private copy; null for entries created by older app versions. */
    val internalFileName: String? = null,
    val tags: AudioTags = AudioTags(),
    /** Distinguishes an intentionally blank tag set from tags not yet imported from source. */
    val tagsEdited: Boolean = false,
)

enum class TrackSortOrder {
    ADDED,
    LAST_OPENED,
}

/** A player source: processed instrumental audio or the original track. */
data class PlaybackSource(
    val label: String,
    val uri: String,
)

/** Data passed to the player when it opens. */
data class PlayerTarget(
    val title: String,
    val sources: List<PlaybackSource>,
    val startIndex: Int,
)
