package com.freetushkan.revocal.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Stores up to [MAX] audio sources and their added/opened timestamps in SharedPreferences.
 */
class FileHistory(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun all(sortOrder: TrackSortOrder = currentSortOrder()): List<Track> {
        val raw = prefs.getString(KEY_TRACKS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                Track(
                    uri = o.optString("uri"),
                    name = o.optString("name", "Audio file"),
                    addedAt = o.optLong("addedAt"),
                    lastOpenedAt = o.optLong("lastOpenedAt", 0L),
                    internalFileName = o.optString("internalFileName").takeIf { it.isNotBlank() },
                ).takeIf { it.uri.isNotBlank() }
            }.sortedByDescending { track ->
                when (sortOrder) {
                    TrackSortOrder.ADDED -> track.addedAt
                    TrackSortOrder.LAST_OPENED -> track.lastOpenedAt.takeIf { it > 0L } ?: track.addedAt
                }
            }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    fun add(track: Track) {
        val list = all(TrackSortOrder.ADDED).filterNot { it.uri == track.uri }.toMutableList()
        val openedAt = track.lastOpenedAt.takeIf { it > 0L } ?: track.addedAt
        list.add(0, track.copy(lastOpenedAt = openedAt))
        save(list.take(MAX))
    }

    fun update(track: Track) {
        save(all(TrackSortOrder.ADDED).map { existing ->
            if (existing.uri == track.uri) track else existing
        })
    }

    /** Replace a legacy external-URI entry with its app-private copy. */
    fun replace(oldUri: String, track: Track) {
        val list = all(TrackSortOrder.ADDED)
            .map { existing -> if (existing.uri == oldUri) track else existing }
            .distinctBy { it.uri }
        save(list.take(MAX))
    }

    fun markOpened(uri: String, openedAt: Long = System.currentTimeMillis()) {
        save(all(TrackSortOrder.ADDED).map { track ->
            if (track.uri == uri) track.copy(lastOpenedAt = openedAt) else track
        })
    }

    fun currentSortOrder(): TrackSortOrder =
        if (prefs.getString(KEY_SORT_ORDER, TrackSortOrder.ADDED.name) == TrackSortOrder.LAST_OPENED.name) {
            TrackSortOrder.LAST_OPENED
        } else {
            TrackSortOrder.ADDED
        }

    fun setSortOrder(sortOrder: TrackSortOrder) {
        prefs.edit().putString(KEY_SORT_ORDER, sortOrder.name).apply()
    }

    fun remove(uri: String) {
        save(all(TrackSortOrder.ADDED).filterNot { it.uri == uri })
    }

    fun clear() {
        prefs.edit().remove(KEY_TRACKS).apply()
    }

    private fun save(list: List<Track>) {
        val arr = JSONArray()
        list.forEach { t ->
            val item = JSONObject()
                .put("uri", t.uri)
                .put("name", t.name)
                .put("addedAt", t.addedAt)
                .put("lastOpenedAt", t.lastOpenedAt)
            t.internalFileName?.let { item.put("internalFileName", it) }
            arr.put(item)
        }
        prefs.edit().putString(KEY_TRACKS, arr.toString()).apply()
    }

    private companion object {
        const val PREFS_NAME = "file_history"
        const val KEY_TRACKS = "tracks"
        const val KEY_SORT_ORDER = "sortOrder"
        const val MAX = 200
    }
}
