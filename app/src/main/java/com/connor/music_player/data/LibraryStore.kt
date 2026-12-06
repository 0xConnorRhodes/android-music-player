package com.connor.music_player.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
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

/** Result of one scan, for the catalog publisher. */
data class ScanResult(
    val tracks: List<Track>,
    val removedPaths: List<String>,
    val changedPaths: List<String>
)

/**
 * The music library index: scans the music folder the user picked with
 * the system folder picker (and nothing else - MediaStore is never
 * touched, and the app holds no storage permission), reads embedded
 * tags, and keeps the index in a JSON file so unchanged files are not
 * re-parsed.
 *
 * Access is SAF end to end: the tree is enumerated with one
 * ContentResolver query per directory over the child-documents URI,
 * audio files are opened through their content URIs, and each track's
 * content URI is stored in the index for the player. Tag parsing
 * (JAudiotagger) needs a seekable java.io.File, so a changed file is
 * copied once through its content stream into a cache-dir temp file
 * and parsed from there; the temp file is deleted right after.
 *
 * Tag precedence: embedded tags are the index (they are near-universal
 * in this library). The album artist falls back to the artist, the
 * artist to the top folder name, the album to its folder name, and the
 * title to the file name - the folder structure is Connor's curation
 * and wins wherever a tag is absent. Track ordering within an album is
 * disc, then tag track number, then file name for the files whose tags
 * carry no number.
 */
class LibraryStore(private val context: Context) {

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    val tracks: StateFlow<List<Track>> = _tracks

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    /** Opens when the initial index load attempt has finished; see
     *  [awaitIndexLoaded]. A scan also opens it: a scan's track list
     *  supersedes the persisted index. */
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

    /** relPath -> firstSeenMs (see RecentlyAdded). Null until loaded;
     *  a null map at merge time means "no map on disk", which is the
     *  first-run seed signal, so load failure must stay null, not empty. */
    @Volatile private var firstSeen: Map<String, Long>? = null
    @Volatile private var firstSeenLoaded = false

    /** The current firstSeen map, or empty before the first scan. */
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
                    _tracks.value = loaded.filter { it.relPath !in pending }
                }
            } finally {
                indexGate.markLoaded()
            }
        }
    }

    /**
     * True once the initial index load has finished; suspends until
     * then, for up to [timeoutMs]. Remote commands call this before
     * resolving tracks: a command that wakes the process cold must not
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

    /** One audio file found in the picked tree. */
    private data class FoundDoc(
        val relPath: String,
        val uri: Uri,
        val name: String,
        val sizeBytes: Long,
        val mtimeMs: Long,
        val parentRel: String
    )

    suspend fun scan(root: DocumentFile): ScanResult = withContext(Dispatchers.IO) {
        _scanning.value = true
        try {
            val treeUri = root.uri
            val previous = _tracks.value.associateBy { it.relPath }
            val found = mutableListOf<FoundDoc>()
            val coverByDir = mutableMapOf<String, Uri>()
            if (root.isDirectory && root.canRead()) {
                walk(treeUri, DocumentsContract.getTreeDocumentId(treeUri), "", found, coverByDir)
            }
            // Tracks with a delete in flight stay out of the index
            // while their file is still on the phone: the server-side
            // deletion and the sync that removes the phone copy land
            // later. A pending mark whose file is already gone has
            // fully propagated, so the mark is dropped.
            val pendingPaths = pendingDeletePaths()
            if (pendingPaths.isNotEmpty()) {
                val foundPaths = found.map { it.relPath }.toSet()
                val stale = _pendingDeletes.value.filter {
                    it.relPath !in foundPaths
                }
                if (stale.isNotEmpty()) {
                    _pendingDeletes.value = _pendingDeletes.value - stale.toSet()
                    persistPendingDeletes()
                }
                found.removeAll { it.relPath in pendingPaths }
            }
            val coverCache = mutableMapOf<String, String?>()
            val result = mutableListOf<Track>()
            val changed = mutableListOf<String>()
            for (doc in found) {
                val old = previous[doc.relPath]
                // A v1-persisted entry has no content URI yet; it must
                // be re-parsed once so the track becomes playable.
                if (old != null && old.uri != null &&
                    old.sizeBytes == doc.sizeBytes && old.mtimeMs == doc.mtimeMs
                ) {
                    result.add(old)
                    continue
                }
                changed.add(doc.relPath)
                val tags = readTags(doc)
                val parentName = doc.parentRel.substringAfterLast('/')
                val artistFolder = doc.relPath.split('/').firstOrNull() ?: ""
                val artist = tags?.artist ?: artistFolder
                val albumArtist = tags?.albumArtist ?: artist
                val artworkPath = coverCache.getOrPut(doc.parentRel) {
                    coverByDir[doc.parentRel]?.let { cacheStreamedArtwork(doc.parentRel, it) }
                } ?: tags?.artwork?.let { bytes -> cacheArtwork(doc.relPath, bytes) }
                result.add(
                    Track(
                        relPath = doc.relPath,
                        title = tags?.title ?: doc.name.substringBeforeLast('.'),
                        artist = artist,
                        album = tags?.album ?: parentName,
                        albumArtist = albumArtist,
                        genre = tags?.genre,
                        trackNumber = tags?.trackNumber,
                        discNumber = tags?.discNumber,
                        durationMs = tags?.durationMs ?: 0,
                        sizeBytes = doc.sizeBytes,
                        mtimeMs = doc.mtimeMs,
                        artworkPath = artworkPath,
                        replayGain = tags?.replayGain
                            ?: com.connor.music_player.tags.ReplayGainTags(),
                        uri = doc.uri.toString()
                    )
                )
            }
            val removed = previous.keys - result.map { it.relPath }.toSet()
            val sorted = result.sortedWith(
                compareBy<Track>({ it.albumArtist.lowercase() }, { it.album.lowercase() }).then(trackOrder)
            )
            _tracks.value = sorted
            indexGate.markLoaded()
            persistIndex(sorted)
            // firstSeen merge, inside the rescan: new tracks stamped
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
            ScanResult(sorted, removed.sorted(), changed)
        } finally {
            _scanning.value = false
        }
    }

    /**
     * Recursive enumeration of the picked tree: one query per directory
     * over its child-documents URI returns every child's id, name,
     * type, size, and mtime at once (DocumentFile would re-query per
     * property per file). Hidden (dot) entries are skipped, as are
     * non-audio files; cover images are remembered per directory.
     */
    private fun walk(
        treeUri: Uri,
        parentDocId: String,
        parentRel: String,
        found: MutableList<FoundDoc>,
        coverByDir: MutableMap<String, Uri>
    ) {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )
        val cursor = runCatching {
            context.contentResolver.query(childrenUri, projection, null, null, null)
        }.getOrNull() ?: return
        cursor.use {
            while (it.moveToNext()) {
                val docId = it.getString(0) ?: continue
                val name = it.getString(1) ?: continue
                if (name.startsWith(".")) continue
                val mime = it.getString(2)
                val rel = if (parentRel.isEmpty()) name else "$parentRel/$name"
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    walk(treeUri, docId, rel, found, coverByDir)
                } else if (name.lowercase() in COVER_NAMES) {
                    if (!coverByDir.containsKey(parentRel)) {
                        coverByDir[parentRel] =
                            DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    }
                } else if (name.substringAfterLast('.', "").lowercase() in AUDIO_EXTENSIONS) {
                    found.add(
                        FoundDoc(
                            relPath = rel,
                            uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId),
                            name = name,
                            sizeBytes = if (it.isNull(3)) 0 else it.getLong(3),
                            mtimeMs = if (it.isNull(4)) 0 else it.getLong(4),
                            parentRel = parentRel
                        )
                    )
                }
            }
        }
    }

    /**
     * Parse one file's tags. JAudiotagger reads a seekable File, so the
     * content is copied through its URI stream into a temp file first
     * (the audiobook player reads its metadata the same way, off file
     * descriptors); the temp file keeps the real extension because the
     * parser dispatches on it.
     */
    private fun readTags(doc: FoundDoc): com.connor.music_player.tags.FileTags? {
        val ext = doc.name.substringAfterLast('.', "bin")
        val tmp = runCatching {
            File.createTempFile("tagscan-", ".$ext", context.cacheDir)
        }.getOrNull() ?: return null
        return try {
            val copied = context.contentResolver.openInputStream(doc.uri)?.use { input ->
                tmp.outputStream().use { input.copyTo(it) }
                true
            } ?: false
            if (!copied) null
            else runCatching { com.connor.music_player.tags.TagReader.read(tmp) }.getOrNull()
        } catch (_: Exception) {
            null
        } finally {
            tmp.delete()
        }
    }

    /** Copy a cover file out of the tree into the app-private art cache. */
    private fun cacheStreamedArtwork(dirRel: String, coverUri: Uri): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("cover:$dirRel".toByteArray()).joinToString("") { "%02x".format(it) }
            val out = File(artDir, "cover-$digest.jpg")
            val ok = context.contentResolver.openInputStream(coverUri)?.use { input ->
                out.outputStream().use { input.copyTo(it) }
                true
            } ?: false
            if (ok && out.length() > 0) out.absolutePath else null
        } catch (_: Exception) {
            null
        }
    }

    private fun cacheArtwork(relPath: String, bytes: ByteArray): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(relPath.toByteArray()).joinToString("") { "%02x".format(it) }
            val out = File(artDir, "$digest.jpg")
            if (!out.exists() || out.length() != bytes.size.toLong()) {
                out.writeBytes(bytes)
            }
            out.absolutePath
        } catch (_: Exception) {
            null
        }
    }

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
        private val AUDIO_EXTENSIONS = setOf("flac", "mp3", "m4a", "aac", "ogg", "wav", "aiff", "aif")
        private val COVER_NAMES = setOf("cover.jpg", "cover.png", "cover.jpeg", "folder.jpg", "folder.png")

        /** Disc, then tag track number, then file name (for untagged numbers). */
        val trackOrder: Comparator<Track> =
            compareBy<Track> { it.discNumber ?: 0 }
                .thenBy { it.trackNumber ?: Int.MAX_VALUE }
                .thenBy { it.relPath.substringAfterLast('/').lowercase() }
    }
}
