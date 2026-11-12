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
 */
class PlaylistStore(context: Context) {
    private val file = File(context.filesDir, "playlists.json")

    private val _playlists = MutableStateFlow(load())
    val playlists: StateFlow<List<Playlist>> = _playlists

    /** Ids with local changes not yet pushed. */
    private val dirty = mutableSetOf<String>()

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

    /** Apply a remote (CouchDB) version when it wins the reconcile. */
    fun applyRemote(playlist: Playlist) {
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
        val current = _playlists.value
        val target = current.firstOrNull { it.id == id } ?: return
        val next = change(target).copy(updatedAt = nowIso())
        mutate(current.map { if (it.id == id) next else it }, dirty + id)
    }

    private fun mutate(playlists: List<Playlist>, newDirty: Set<String>) {
        _playlists.value = playlists
        dirty.clear()
        dirty.addAll(newDirty)
        persist(playlists)
    }

    private fun load(): List<Playlist> {
        return try {
            if (!file.isFile) return emptyList()
            val o = JSONObject(file.readText())
            val arr = o.optJSONArray("playlists") ?: JSONArray()
            val list = List(arr.length()) { Playlist.fromJson(arr.getJSONObject(it)) }
            // Everything on disk at load time is unpushed until proven
            // synced by the first reconcile.
            dirty.addAll(list.map { it.id })
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persist(playlists: List<Playlist>) {
        try {
            val arr = JSONArray()
            playlists.forEach { arr.put(it.toJson()) }
            file.writeText(JSONObject().put("playlists", arr).toString())
        } catch (_: Exception) {
        }
    }
}
