package com.connor.music_player.sync

import com.connor.music_player.data.Track
import com.connor.music_player.data.nowIso
import org.json.JSONObject

/**
 * The library_delete_request documents: the app's half of the
 * delete-from-library flow. A confirmed delete writes one of these to
 * infra-music_player (status "pending"); the server-side executor in
 * api-example-com (modules/music_delete) performs the deletion
 * (library file, playlist cleanup, catalog tombstone, library sync to
 * the phone) and flips the doc's status to "done" or "error", with the
 * raw error text in "error". Pure builders/parsers, JVM-testable.
 */
object DeleteRequests {

    const val TYPE = "library_delete_request"
    const val PREFIX = "library_delete_request:"

    fun docId(requestId: String): String = PREFIX + requestId

    fun requestDoc(
        requestId: String,
        relPath: String,
        title: String,
        artist: String,
        album: String,
        device: String,
        createdAtIso: String = nowIso()
    ): JSONObject = JSONObject().apply {
        put("_id", docId(requestId))
        put("type", TYPE)
        put("trackId", SyncEngine.trackDocId(relPath))
        put("relPath", relPath)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("status", "pending")
        put("createdAt", createdAtIso)
        put("device", device)
    }

    fun requestDoc(requestId: String, track: Track, device: String): JSONObject =
        requestDoc(requestId, track.relPath, track.title, track.artist,
            track.album, device)

    fun statusOf(doc: JSONObject): String? =
        doc.optString("status").ifEmpty { null }

    fun errorOf(doc: JSONObject): String? =
        if (doc.isNull("error")) null
        else doc.optString("error").ifEmpty { null }
}
