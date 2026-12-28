package com.connor.music_player.data

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest

/** Result of one catalog sync, for the catalog publisher. */
data class ScanResult(
    val tracks: List<Track>,
    val removedPaths: List<String>,
    val changedPaths: List<String>
)

/**
 * The music library index: the catalog is the music server's manifest,
 * applied to a JSON index on disk so browsing works offline. Track
 * identity is [Track.relPath]; the change-detection key is the
 * manifest's sizeBytes + mtimeMs, so unchanged entries (and their
 * ReplayGain values read off stored files, and their cached artwork)
 * survive every sync untouched.
 *
 * Audio is never read from any user-picked or shared folder. Playback
 * resolves to app-private storage first (a download, then the rolling
 * stream cache) and streams from the server only when neither exists;
 * see [DownloadStore] and the player's data sources.
 */
class LibraryStore(private val context: Context) {

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    val tracks: StateFlow<List<Track>> = _tracks

    /** Opens when the initial index load attempt has finished; see
     *  [awaitIndexLoaded]. A catalog apply also opens it: the applied
     *  catalog supersedes the persisted index. */
    private val indexGate = LoadGate()
    val indexLoaded: StateFlow<Boolean> = indexGate.loaded

    private val indexFile: File get() = File(context.filesDir, "library-index.json")
    private val firstSeenFile: File get() = File(context.filesDir, "first-seen.json")
    private val pendingFile: File get() = File(context.filesDir, "pending-deletes.json")

    private val _pendingDeletes = MutableStateFlow<List<PendingDelete>>(emptyList())
    /** Delete-from-library requests filed from this device that the
     *  server has not finished; their tracks are hidden everywhere. */
    val pendingDeletes: StateFlow<List<PendingDelete>> = _pendingDeletes
    private val artDir: File get() = File(context.filesDir, "art").apply { mkdirs() }

    /** Set once a catalog apply has run; the background initial load
     *  must not overwrite an applied catalog with the stale index. */
    @Volatile private var catalogApplied = false

    /** relPath -> firstSeenMs (see RecentlyAdded). Null until loaded;
     *  a null map at merge time means "no map on disk", which is the
     *  first-run seed signal, so load failure must stay null, not empty. */
    @Volatile private var firstSeen: Map<String, Long>? = null
    @Volatile private var firstSeenLoaded = false

    /** The current firstSeen map, or empty before the first sync. */
    fun firstSeenMap(): Map<String, Long> = firstSeen ?: emptyMap()

    /** Recently Added membership for [tracks] (defaults to the index). */
    fun recentlyAddedTrackIds(tracks: List<Track> = _tracks.value): List<String> =
        RecentlyAdded.trackIds(firstSeenMap(), tracks)

    init {
        // Background index load (cold-start gardening, Podcasts pattern):
        // the constructor used to read + parse library-index.json on the
        // caller's thread during startup. Tracks land in the StateFlow
        // when the parse does; the UI already renders from the flow.
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                // Pending deletes load first: a track whose deletion
                // is still in flight stays hidden across a restart,
                // so the loaded index is filtered by the pending set.
                _pendingDeletes.value = loadPendingDeletes()
                val pending = pendingDeletePaths()
                loadIndex()?.let { loaded ->
                    if (!catalogApplied) {
                        _tracks.value = loaded.filter { it.relPath !in pending }
                    }
                }
            } finally {
                indexGate.markLoaded()
            }
        }
    }

    /**
     * True once the initial index load has finished; suspends until
     * then, for up to [timeoutMs]. Play-from-search calls this before
     * resolving tracks: a request that wakes the process cold must not
     * read the still-empty index and report its track "not in library"
     * (the 2026-12-05 Hibari failure, diagnosed live).
     */
    suspend fun awaitIndexLoaded(timeoutMs: Long = 10_000): Boolean =
        indexGate.awaitLoaded(timeoutMs)

    fun track(relPath: String): Track? = _tracks.value.firstOrNull { it.relPath == relPath }

    fun isDeletePending(relPath: String): Boolean =
        _pendingDeletes.value.any { it.relPath == relPath }

    fun pendingDeletePaths(): Set<String> =
        _pendingDeletes.value.map { it.relPath }.toSet()

    /** Record a filed delete request and hide the track at once (the
     *  live index and its persisted copy both drop it). A second mark
     *  for the same track is a no-op: one track, one request. */
    fun markDeletePending(pending: PendingDelete) {
        if (isDeletePending(pending.relPath)) return
        _pendingDeletes.value = _pendingDeletes.value + pending
        persistPendingDeletes()
        val kept = _tracks.value.filter { it.relPath != pending.relPath }
        if (kept.size != _tracks.value.size) {
            _tracks.value = kept
            persistIndex(kept)
        }
    }

    fun clearDeletePending(relPath: String) {
        if (!isDeletePending(relPath)) return
        _pendingDeletes.value =
            _pendingDeletes.value.filter { it.relPath != relPath }
        persistPendingDeletes()
    }

    fun albums(): List<Album> =
        _tracks.value
            .groupBy { it.albumArtist.lowercase() to it.album.lowercase() }
            .values
            .map { group ->
                val sorted = group.sortedWith(trackOrder)
                Album(
                    artist = sorted.first().albumArtist,
                    name = sorted.first().album,
                    tracks = sorted
                )
            }
            .sortedWith(compareBy({ it.artist.lowercase() }, { it.name.lowercase() }))

    fun artists(): List<Pair<String, List<Track>>> =
        _tracks.value
            .groupBy { it.albumArtist }
            .map { (artist, tracks) -> artist to tracks.sortedWith(trackOrder) }
            .sortedBy { it.first.lowercase() }

    fun albumTracks(artist: String, album: String): List<Track> =
        _tracks.value.filter {
            it.albumArtist.equals(artist, ignoreCase = true) &&
                it.album.equals(album, ignoreCase = true)
        }.sortedWith(trackOrder)

    fun artistTracks(artist: String): List<Track> =
        _tracks.value.filter { it.albumArtist.equals(artist, ignoreCase = true) }
            .sortedWith(compareBy<Track>({ it.album.lowercase() }, { it.discNumber ?: 0 }).then(trackOrder))

    /**
     * Apply one server manifest as the catalog. Entries whose media
     * (sizeBytes + mtimeMs) is unchanged carry over verbatim, so local
     * reads (ReplayGain from a stored file) and cached art survive
     * every sync. New and changed entries replace; manifest entries
     * that vanished are dropped. Tracks with a delete in flight stay
     * out of the index while their file is still on the phone; a
     * pending mark whose track has left the manifest has fully
     * propagated, so the mark is dropped.
     */
    suspend fun applyCatalog(tracks: List<Track>): ScanResult = withContext(Dispatchers.IO) {
        val previous = _tracks.value.associateBy { it.relPath }
        val pendingPaths = pendingDeletePaths()
        val result = mutableListOf<Track>()
        val changed = mutableListOf<String>()
        for (new in tracks) {
            if (new.relPath in pendingPaths) continue
            val old = previous[new.relPath]
            if (old != null && old.sizeBytes == new.sizeBytes && old.mtimeMs == new.mtimeMs) {
                result.add(old)
                continue
            }
            changed.add(new.relPath)
            result.add(
                new.copy(
                    artworkPath = new.artworkPath
                        ?: old?.artworkPath?.takeIf { File(it).isFile },
                    replayGain = if (new.replayGain.hasAny) new.replayGain
                    else old?.replayGain?.takeIf { it.hasAny } ?: new.replayGain,
                    // The per-track adjustment is user intent for this
                    // track, not catalog data: it survives every sync,
                    // changed media included.
                    gainAdjustDb = old?.gainAdjustDb ?: new.gainAdjustDb
                )
            )
        }
        val removed = previous.keys - result.map { it.relPath }.toSet()
        // A pending mark whose track has left the manifest has fully
        // propagated (the deletion landed server-side), so the mark is
        // dropped. The old scan dropped these the same way.
        val newPaths = tracks.map { it.relPath }.toSet()
        val staleMarks = _pendingDeletes.value.filter { it.relPath !in newPaths }
        if (staleMarks.isNotEmpty()) {
            _pendingDeletes.value = _pendingDeletes.value - staleMarks.toSet()
            persistPendingDeletes()
        }
        val sorted = result.sortedWith(
            compareBy<Track>({ it.albumArtist.lowercase() }, { it.album.lowercase() }).then(trackOrder)
        )
        catalogApplied = true
        _tracks.value = sorted
        indexGate.markLoaded()
        persistIndex(sorted)
        // firstSeen merge, inside the apply: new tracks stamped
        // now, existing stamps kept, removed tracks dropped. The
        // merged map persists alongside the index (its own file,
        // same write-then-rename discipline).
        val merged = RecentlyAdded.mergeFirstSeen(
            ensureFirstSeenLoaded(), sorted, System.currentTimeMillis()
        )
        if (merged != firstSeen) {
            firstSeen = merged
            persistFirstSeen(merged)
        }
        ScanResult(sorted, removed.sorted(), changed.sorted())
    }

    /**
     * Read ReplayGain tags off a stored (downloaded, or stream-cached)
     * file and write them into the track's catalog entry. The file on
     * disk is the ground truth for these tags, so this replaces any
     * manifest-provided values.
     */
    fun applyReplayGainFromFile(relPath: String, file: File) {
        val tags = runCatching {
            com.connor.music_player.tags.TagReader.read(file)
        }.getOrNull() ?: return
        val rg = tags.replayGain
        if (!rg.hasAny) return
        updateReplayGain(relPath, rg)
    }

    /** Write ReplayGain tags into one track's catalog entry and
     *  persist when anything changed. */
    fun updateReplayGain(relPath: String, rg: com.connor.music_player.tags.ReplayGainTags) {
        val current = _tracks.value
        val index = current.indexOfFirst { it.relPath == relPath }
        if (index < 0) return
        val t = current[index]
        if (t.replayGain == rg) return
        val updated = current.toMutableList().apply { set(index, t.copy(replayGain = rg)) }
        _tracks.value = updated
        persistIndex(updated)
    }

    /** Set the per-track Replay gain adjustment (dB) on one track and
     *  persist. The value is already clamped by the caller (the
     *  adjustment slider's range). */
    fun setGainAdjust(relPath: String, adjustDb: Float) {
        val current = _tracks.value
        val index = current.indexOfFirst { it.relPath == relPath }
        if (index < 0) return
        val t = current[index]
        if (t.gainAdjustDb == adjustDb) return
        val updated = current.toMutableList().apply { set(index, t.copy(gainAdjustDb = adjustDb)) }
        _tracks.value = updated
        persistIndex(updated)
    }

    /** Art cache file for one track's folder (all tracks in the same
     *  folder share the cover file the server serves for them). */
    fun artFileFor(relPath: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("cover:${folderOf(relPath)}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(artDir, "cover-$digest.jpg")
    }

    /** True when the art cache already holds this track's folder cover. */
    fun hasCachedArt(relPath: String): Boolean = artFileFor(relPath).isFile

    /** Store fetched art bytes for a track's folder; returns the cache
     *  path, or null when the fetch produced nothing. */
    fun cacheArt(relPath: String, bytes: ByteArray): String? {
        if (bytes.isEmpty()) return null
        return try {
            val out = artFileFor(relPath)
            if (!out.isFile || out.length() != bytes.size.toLong()) out.writeBytes(bytes)
            out.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Wipe the catalog: the index, the art cache, and the live track
     * list. The next catalog sync rebuilds all of it from the server
     * manifest. (Downloads and the stream cache are separate stores;
     * delete-all clears those alongside.)
     */
    fun clearCatalog() {
        catalogApplied = false
        _tracks.value = emptyList()
        indexFile.delete()
        File(artDir.parentFile ?: return, "art").deleteRecursively()
        artDir.mkdirs()
    }

    private fun folderOf(relPath: String): String = relPath.substringBeforeLast('/')

    private fun loadIndex(): List<Track>? {
        return try {
            if (!indexFile.isFile) return null
            val arr = JSONArray(indexFile.readText())
            List(arr.length()) { Track.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            null
        }
    }

    /** Load the firstSeen map once, on the caller's (IO) thread.
     *  Returns null when no map file exists: the first-run seed. */
    private fun ensureFirstSeenLoaded(): Map<String, Long>? {
        if (firstSeenLoaded) return firstSeen
        firstSeenLoaded = true
        firstSeen = try {
            if (!firstSeenFile.isFile) null
            else {
                val o = org.json.JSONObject(firstSeenFile.readText())
                val out = mutableMapOf<String, Long>()
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    out[k] = o.optLong(k)
                }
                out
            }
        } catch (_: Exception) {
            null
        }
        return firstSeen
    }

    private fun persistFirstSeen(map: Map<String, Long>) {
        try {
            val o = org.json.JSONObject()
            map.forEach { (k, v) -> o.put(k, v) }
            val tmp = File(context.filesDir, "first-seen.json.tmp")
            tmp.writeText(o.toString())
            if (!tmp.renameTo(firstSeenFile)) {
                firstSeenFile.delete()
                tmp.renameTo(firstSeenFile)
            }
        } catch (_: Exception) {
        }
    }

    private fun loadPendingDeletes(): List<PendingDelete> {
        return try {
            if (!pendingFile.isFile) return emptyList()
            val arr = JSONArray(pendingFile.readText())
            List(arr.length()) { PendingDelete.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persistPendingDeletes() {
        try {
            val arr = JSONArray()
            _pendingDeletes.value.forEach { arr.put(it.toJson()) }
            // Write-then-rename, same discipline as the index.
            val tmp = File(context.filesDir, "pending-deletes.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(pendingFile)) {
                pendingFile.delete()
                tmp.renameTo(pendingFile)
            }
        } catch (_: Exception) {
        }
    }

    private fun persistIndex(tracks: List<Track>) {
        try {
            val arr = JSONArray()
            tracks.forEach { arr.put(it.toJson()) }
            // Write-then-rename: a killed process must not truncate the
            // index (the playlist store's cold-start bug, same class).
            val tmp = File(context.filesDir, "library-index.json.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(indexFile)) {
                indexFile.delete()
                tmp.renameTo(indexFile)
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        /** Disc, then tag track number, then file name (for untagged numbers). */
        val trackOrder: Comparator<Track> =
            compareBy<Track> { it.discNumber ?: 0 }
                .thenBy { it.trackNumber ?: Int.MAX_VALUE }
                .thenBy { it.relPath.substringAfterLast('/').lowercase() }
    }
}
