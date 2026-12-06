package com.connor.music_player.sync

import android.net.Uri
import com.connor.music_player.data.LibraryStore
import com.connor.music_player.data.PendingDelete
import com.connor.music_player.data.Playlist
import com.connor.music_player.data.PlaylistStore
import com.connor.music_player.data.QueueStore
import com.connor.music_player.data.ScanResult
import com.connor.music_player.data.Track
import com.connor.music_player.data.nowIso
import com.connor.music_player.player.PlayerConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reconciles the local stores with the infra-music_player database:
 * playlists (two-way, last-writer-wins by updatedAt), the track catalog
 * (one-way publish after each scan), and the now-playing document
 * (one-way publish on playback changes). Everything is best-effort: a
 * failure leaves the local state authoritative and the next trigger
 * retries (the android-dev local-first rule). A document's updatedAt is
 * written by the mutator and pushed verbatim, so this device's own
 * pushes read back as "already synced" rather than as newer remote
 * state (the reconcile trap).
 */
class SyncEngine(
    private val api: CouchApi,
    private val library: LibraryStore,
    private val playlists: PlaylistStore,
    private val queue: QueueStore,
    private val player: PlayerConnection,
    private val deviceName: () -> String,
    private val online: () -> Boolean,
    /** Separate CouchApi for command result/ack docs, built with the
     *  dedicated short-timeout client (connect 3s, read 5s): a stalled
     *  network fails fast, queues the doc, and lets the command activity
     *  finish. Defaults to [api] for tests and anything else that does
     *  not care. */
    private val resultApi: CouchApi = api
) {

    // --- Playlists ---

    suspend fun syncPlaylists() = withContext(Dispatchers.IO) {
        try {
            playlists.awaitDiskLoad()
            if (!online()) return@withContext
            runCatching {
                val remote = api.getByPrefix("playlist:").map { docToPlaylist(it) }
                val remoteById = remote.associateBy { it.id }
                // Pull: remote wins where its updatedAt is newer than local.
                for (r in remote) {
                    val local = playlists.byId(r.id)
                    if (local == null || r.updatedAt > local.updatedAt) {
                        playlists.applyRemote(r)
                    }
                }
                // Push: local wins where it is newer (or unknown remotely).
                for (local in playlists.dirtyPlaylists()) {
                    val r = remoteById[local.id]
                    if (r == null || local.updatedAt >= r.updatedAt) {
                        if (api.putDoc(playlistToDoc(local))) {
                            playlists.markClean(local.id)
                        }
                    } else {
                        playlists.markClean(local.id)
                    }
                }
            }
        } finally {
            // The first attempt completing - whatever it returned - is
            // the "first real load" the UI's empty state waits for.
            playlists.markLoaded()
        }
    }

    private fun playlistToDoc(p: Playlist): JSONObject = JSONObject().apply {
        put("_id", "playlist:" + p.id)
        put("type", "playlist")
        put("name", p.name)
        put("trackIds", JSONArray(p.trackIds))
        put("updatedAt", p.updatedAt)
        put("deleted", p.deleted)
        put("device", deviceName())
        // Machine-maintained marker (Recently Added): present only on
        // the dynamic playlist, so every client can recognize it.
        if (p.dynamic != null) put("dynamic", p.dynamic)
    }

    private fun docToPlaylist(doc: JSONObject): Playlist {
        val ids = doc.optJSONArray("trackIds") ?: JSONArray()
        return Playlist(
            id = doc.getString("_id").removePrefix("playlist:"),
            name = doc.optString("name"),
            trackIds = List(ids.length()) { ids.optString(it) },
            updatedAt = doc.optString("updatedAt"),
            deleted = doc.optBoolean("deleted"),
            dynamic = if (doc.isNull("dynamic")) null else doc.optString("dynamic").ifEmpty { null }
        )
    }

    // --- Catalog ---

    /** Publish scan results: changed tracks up, removed tracks tombstoned,
     *  and the summary doc refreshed. [rootLabel] is the picked tree URI,
     *  recorded on the catalog doc so the agent can see which folder the
     *  catalog describes. */
    suspend fun publishCatalog(scan: ScanResult, rootLabel: String) = withContext(Dispatchers.IO) {
        if (!online()) return@withContext
        runCatching {
            val docs = mutableListOf<JSONObject>()
            val byPath = scan.tracks.associateBy { it.relPath }
            for (path in scan.changedPaths) {
                byPath[path]?.let { docs.add(trackToDoc(it)) }
            }
            val now = nowIso()
            for (path in scan.removedPaths) {
                docs.add(JSONObject().apply {
                    put("_id", trackDocId(path))
                    put("type", "track")
                    put("relPath", path)
                    put("deleted", true)
                    put("updatedAt", now)
                    put("device", deviceName())
                })
            }
            if (docs.isNotEmpty()) api.bulkPut(docs)
            api.putDoc(JSONObject().apply {
                put("_id", "catalog")
                put("type", "catalog")
                put("trackCount", scan.tracks.size)
                put("updatedAt", now)
                put("device", deviceName())
                put("root", rootLabel)
            })
        }
    }

    private fun trackToDoc(t: Track): JSONObject = JSONObject().apply {
        put("_id", trackDocId(t.relPath))
        put("type", "track")
        put("title", t.title)
        put("artist", t.artist)
        put("album", t.album)
        put("albumArtist", t.albumArtist)
        put("relPath", t.relPath)
        put("trackNumber", t.trackNumber ?: JSONObject.NULL)
        put("discNumber", t.discNumber ?: JSONObject.NULL)
        put("durationMs", t.durationMs)
        put("genre", t.genre ?: JSONObject.NULL)
        put("sizeBytes", t.sizeBytes)
        put("updatedAt", nowIso())
        put("device", deviceName())
    }

    // --- Now playing ---

    suspend fun publishNowPlaying() = withContext(Dispatchers.IO) {
        if (!online()) return@withContext
        runCatching {
            val np = player.nowPlaying.value
            val q = queue.state.value
            val doc = JSONObject().apply {
                put("_id", "now_playing")
                put("type", "now_playing")
                if (np == null) {
                    put("state", "stopped")
                    put("relPath", JSONObject.NULL)
                } else {
                    put("state", if (np.isPlaying) "playing" else "paused")
                    put("relPath", np.relPath)
                    put("title", np.title)
                    put("artist", np.artist)
                    put("album", np.album)
                    put("durationMs", np.durationMs)
                }
                put("positionMs", player.positionMs.value)
                put("queue", JSONArray(q.items))
                put("queueIndex", q.currentIndex)
                put("contextType", q.context?.type?.name ?: JSONObject.NULL)
                put("contextLabel", q.context?.label ?: JSONObject.NULL)
                put("updatedAt", nowIso())
                put("device", deviceName())
            }
            api.putDoc(doc)
        }
    }

    // --- Command results ---

    /** What one result/ack-doc publish did, for the command trace and
     *  the queue failure info: landed verdict, the online-check result,
     *  and every PUT attempt's outcome. The old path returned a bare
     *  false and left offline-vs-error guesses to the caller. */
    data class ResultPut(
        val landed: Boolean,
        val online: Boolean,
        val attempts: List<CouchApi.PutAttempt>,
    ) {
        /** Short failure summary for the queue state and logcat. */
        fun failureInfo(): String {
            val last = attempts.lastOrNull()
            return "attempts=${attempts.size} online=$online " + when {
                last == null -> "no attempt"
                last.error != null -> last.error
                last.httpCode != null -> "http=${last.httpCode}"
                else -> "unknown"
            }
        }
    }

    /** One-way publish of a remote-command result or receipt-ack doc
     *  (the agent polls these to learn whether a playback command ran and
     *  when it was received). Best-effort like the rest of this engine:
     *  the caller queues the doc verbatim when this fails, and the
     *  returned [ResultPut] says exactly what happened. Goes through
     *  [resultApi] - the short-timeout client - so a stalled network
     *  cannot hold the command activity open. [knownNew] skips the
     *  rev-fetch round trip for brand-new docs (CouchApi). */
    suspend fun putResultDoc(doc: JSONObject, knownNew: Boolean = false): ResultPut =
        withContext(Dispatchers.IO) {
            val isOnline = online()
            if (!isOnline) {
                return@withContext ResultPut(false, false, emptyList())
            }
            val report = runCatching { resultApi.putDocReported(doc, knownNew) }
                .getOrElse { CouchApi.PutReport(false, listOf(CouchApi.PutAttempt(false, null, it.javaClass.simpleName + ": " + (it.message ?: "no message")))) }
            ResultPut(report.ok, true, report.attempts)
        }

    // --- Library delete requests ---

    /** Write one delete request for the server-side executor. False
     *  when offline or the write failed: the caller un-hides the track
     *  and surfaces the failure (no request, no deletion). */
    suspend fun requestLibraryDelete(requestId: String, pending: PendingDelete): Boolean =
        withContext(Dispatchers.IO) {
            if (!online()) return@withContext false
            runCatching {
                api.putDoc(
                    DeleteRequests.requestDoc(
                        requestId, pending.relPath, pending.title,
                        pending.artist, pending.album, deviceName()
                    )
                )
            }.getOrDefault(false)
        }

    /** All delete-request docs (every device's), for reconciling this
     *  device's pending set against the executor's outcomes. */
    suspend fun fetchDeleteRequests(): List<JSONObject> = withContext(Dispatchers.IO) {
        if (!online()) return@withContext emptyList()
        runCatching { api.getByPrefix(DeleteRequests.PREFIX) }
            .getOrDefault(emptyList())
    }

    companion object {
        fun trackDocId(relPath: String): String = "track:" + Uri.encode(relPath)
    }
}
