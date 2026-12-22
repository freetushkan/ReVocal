package com.freetushkan.revocal.data

/** Optional embedded audio tags. Blank values mean that the field is not set. */
data class AudioTags(
    val artist: String = "",
    val title: String = "",
    val album: String = "",
    val trackNumber: String = "",
    val year: String = "",
    val genre: String = "",
) {
    val hasAny: Boolean
        get() = artist.isNotBlank() || title.isNotBlank() || album.isNotBlank() ||
            trackNumber.isNotBlank() || year.isNotBlank() || genre.isNotBlank()
}
