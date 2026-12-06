package com.connor.music_player.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Playlists, local-first: the JSON file on disk is authoritative; the
 * CouchDB documents in infra-music_player are the mirror the sync engine
 * reconciles against (last-writer-wins by updatedAt). Every mutation
 * bumps updatedAt and marks the playlist dirty for the next push.
 *
 * Persistence is redundant so a cold start never shows an empty tab
 * after a run that had playlists: writes go through write-then-rename
 * (a process kill mid-persist can no longer truncate the store), and a
 * second file, the snapshot, is kept alongside the primary - load()
 * falls back to it when the primary file is missing or corrupt.
 */
class PlaylistStore(context: Context) {
    private val file = File(context.filesDir, "playlists.json")
    private val snapshotFile = File(context.filesDir, "playlists-snapshot.json")

    private val _loaded = MutableStateFlow(false)

    /** Ids with local changes not yet pushed. Declared before _playlists:
     *  load() (its initializer) marks everything on disk dirty, so the
     *  set must exist by then. */
    private val dirty = mutableSetOf<String>()

    /** Serializes the two-file persist: mutations arrive from the main
     *  thread (UI) and Dispatchers.IO (remote apply) concurrently, and
     *  both writes share one temp path per target. */
    private val persistLock = Any()

    private val _playlists = MutableStateFlow<List<Playlist>>(emptyList())
    val playlists: StateFlow<List<Playlist>> = _playlists

    // Background load + merge (cold-start gardening, Podcasts pattern):
    // the constructor used to read + parse both playlist files on the
    // caller's thread (App.onCreate). The disk state is adopted when it
    // lands UNLESS a mutation landed first (early writes win), and
    // persist() is gated until the load lands, so a pre-load write can
    // never serialize the empty initial state over the saved files.
    private val loadLock = Any()
    @Volatile private var diskLoaded = false
    @Volatile private var mutated = false
    private val loaderThread = Thread {
        val disk = loadFiles()
        synchronized(loadLock) {
            if (!mutated) {
                dirty.addAll(disk.map { it.id })
                _playlists.value = disk
            }
            diskLoaded = true
            if (mutated) persist(_playlists.value)
        }
    }.apply { isDaemon = true; name = "playlist-load" }

    init {
        loaderThread.start()
    }

    /** Blocks until the background disk load has landed. The sync
     *  engine calls this before reconciling so it never diffs remote
     *  state against a not-yet-loaded local list. */
    fun awaitDiskLoad(timeoutMs: Long = 10_000) {
        loaderThread.join(timeoutMs)
    }

    /**
     * True once the first real load has completed: the disk state is
     * applied (background load; sync awaits it via [awaitDiskLoad])
     * and the first sync attempt has run
     * (SyncEngine calls [markLoaded] on every exit path). The UI may
     * only show its empty state after this flips - before that an empty
     * list means "not loaded yet", not "no playlists" (the cold-start
     * empty-flash bug).
     */
    val loaded: StateFlow<Boolean> = _loaded

    /** Called by the sync engine when its first attempt has finished. */
    fun markLoaded() {
        _loaded.value = true
    }

    fun live(): List<Playlist> = _playlists.value.filter { !it.deleted }

    fun byId(id: String): Playlist? = _playlists.value.firstOrNull { it.id == id }

    fun create(name: String): Playlist {
        val p = Playlist(id = UUID.randomUUID().toString(), name = name, updatedAt = nowIso())
        mutate(_playlists.value + p, dirty + p.id)
        return p
    }

    fun rename(id: String, name: String) =
        edit(id) { it.copy(name = name) }

    fun setTracks(id: String, trackIds: List<String>) =
        edit(id) { it.copy(trackIds = trackIds) }

    fun addTrack(id: String, relPath: String) =
        edit(id) { it.copy(trackIds = it.trackIds + relPath) }

    fun removeTrackAt(id: String, index: Int) =
        edit(id) { p ->
            if (index in p.trackIds.indices) {
                p.copy(trackIds = p.trackIds.toMutableList().apply { removeAt(index) })
            } else p
        }

    fun moveTrack(id: String, from: Int, to: Int) =
        edit(id) { p ->
            if (from in p.trackIds.indices && to in p.trackIds.indices && from != to) {
                val ids = p.trackIds.toMutableList()
                val t = ids.removeAt(from)
                ids.add(to, t)
                p.copy(trackIds = ids)
            } else p
        }

    fun delete(id: String) =
        edit(id) { it.copy(deleted = true) }

    /** Remove a track from every playlist that contains it (the local
     *  half of delete-from-library; the server executor cleans the
     *  same playlist docs independently). The dynamic Recently Added
     *  playlist is skipped by edit(), like every local edit flow: its
     *  membership follows the library, which no longer has the track. */
    fun removeTrackEverywhere(relPath: String) {
        for (p in _playlists.value) {
            if (relPath in p.trackIds) {
                edit(p.id) {
                    it.copy(trackIds = it.trackIds.filter { id -> id != relPath })
                }
            }
        }
    }

    /**
     * Maintain the Recently Added dynamic playlist. Writes ONLY when
     * the ordered membership (or name/marker/deleted state) actually
     * changed: an unchanged rescan returns false and leaves updatedAt
     * and the dirty set untouched, so there is no sync churn. The
     * phone is the single writer; a copy deleted elsewhere is
     * recreated by the next call (the tombstone differs, so it writes).
     */
    fun upsertRecentlyAdded(trackIds: List<String>): Boolean {
        val current = byId(RecentlyAdded.PLAYLIST_ID)
        if (current != null && !current.deleted &&
            current.name == RecentlyAdded.PLAYLIST_NAME &&
            current.dynamic == RecentlyAdded.DYNAMIC &&
            current.trackIds == trackIds
        ) {
            return false
        }
        val next = Playlist(
            id = RecentlyAdded.PLAYLIST_ID,
            name = RecentlyAdded.PLAYLIST_NAME,
            trackIds = trackIds,
            updatedAt = nowIso(),
            deleted = false,
            dynamic = RecentlyAdded.DYNAMIC
        )
        val all = _playlists.value
        mutate(
            if (all.any { it.id == next.id }) all.map { if (it.id == next.id) next else it }
            else all + next,
            dirty + next.id
        )
        return true
    }

    /** Apply a remote (CouchDB) version when it wins the reconcile. */
    fun applyRemote(playlist: Playlist) {
        // Recently Added is phone-maintained: a remote copy (including
        // a tombstone from another client) never overwrites local
        // state. The next rescan recreates or refreshes the document
        // through the normal push.
        if (RecentlyAdded.isReserved(playlist.id)) return
        val current = _playlists.value
        val next = if (current.any { it.id == playlist.id }) {
            current.map { if (it.id == playlist.id) playlist else it }
        } else {
            current + playlist
        }
        mutate(next, dirty - playlist.id)
    }

    /** Remote ids this store has never seen (for tombstone cleanup). */
    fun markClean(id: String) {
        dirty.remove(id)
    }

    fun dirtyPlaylists(): List<Playlist> = _playlists.value.filter { it.id in dirty }

    private fun edit(id: String, change: (Playlist) -> Playlist) {
        // Every local edit flow (rename, add, remove, move, delete)
        // funnels through here: the reserved dynamic playlist is
        // excluded from all of them.
        if (RecentlyAdded.isReserved(id)) return
        val current = _playlists.value
        val target = current.firstOrNull { it.id == id } ?: return
        val next = change(target).copy(updatedAt = nowIso())
        mutate(current.map { if (it.id == id) next else it }, dirty + id)
    }

    private fun mutate(playlists: List<Playlist>, newDirty: Set<String>) {
        synchronized(loadLock) {
            _playlists.value = playlists
            dirty.clear()
            dirty.addAll(newDirty)
            if (!diskLoaded) {
                mutated = true
                return
            }
        }
        persist(playlists)
    }

    private fun loadFiles(): List<Playlist> {
        // Primary file first; the snapshot (the same data, at worst one
        // write behind) covers it when the primary was lost or corrupted.
        // Everything on disk at load time is unpushed until proven synced
        // by the first reconcile: the loader marks these ids dirty.
        loadFile(file)?.let { return it }
        loadFile(snapshotFile)?.let { return it }
        return emptyList()
    }

    private fun loadFile(target: File): List<Playlist>? {
        return try {
            if (!target.isFile) return null
            val o = JSONObject(target.readText())
            val arr = o.optJSONArray("playlists") ?: JSONArray()
            List(arr.length()) { Playlist.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            null
        }
    }

    private fun persist(playlists: List<Playlist>) {
        val arr = JSONArray()
        playlists.forEach { arr.put(it.toJson()) }
        val json = JSONObject().put("playlists", arr).toString()
        synchronized(persistLock) {
            writeAtomic(file, json)
            writeAtomic(snapshotFile, json)
        }
    }

    /** Write to a temp file, then rename over the target: a kill between
     *  the two leaves the previous good content intact. */
    private fun writeAtomic(target: File, text: String) {
        try {
            val tmp = File(target.parentFile, target.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        } catch (_: Exception) {
        }
    }
}
