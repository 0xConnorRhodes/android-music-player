package com.connor.music_player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.data.LibraryStore
import com.connor.music_player.data.PendingDelete
import com.connor.music_player.data.PlaylistStore
import com.connor.music_player.data.QueueStore
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.data.Track
import com.connor.music_player.player.PlayerConnection
import com.connor.music_player.sync.CouchApi
import com.connor.music_player.sync.SyncConfig
import com.connor.music_player.sync.SyncEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Delete-from-library, the local halves: the queue removal math
 *  (including the currently-playing case), the playlist strip, the
 *  library's pending-delete hide + persistence, and the sync
 *  engine's write verdicts. The server executor has its own suite
 *  (api-example-com tests/test_music_delete.py). */
@RunWith(RobolectricTestRunner::class)
class DeleteFromLibraryTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    // --- Queue removal math ------------------------------------------------

    private fun state(items: List<String>, current: Int) =
        QueueStore.State(items = items, currentIndex = current)

    @Test
    fun queueRemovalCurrentDeletedLandsOnFollower() {
        val (next, removedCurrent) = QueueStore.stateWithout(
            state(listOf("a", "b", "c"), 1), "b")
        assertTrue(removedCurrent)
        assertEquals(listOf("a", "c"), next.items)
        assertEquals(1, next.currentIndex) // "c", the follower
    }

    @Test
    fun queueRemovalCurrentDeletedAtEndLandsOnLast() {
        val (next, removedCurrent) = QueueStore.stateWithout(
            state(listOf("a", "b"), 1), "b")
        assertTrue(removedCurrent)
        assertEquals(listOf("a"), next.items)
        assertEquals(0, next.currentIndex)
    }

    @Test
    fun queueRemovalBeforeCurrentShiftsIndex() {
        val (next, removedCurrent) = QueueStore.stateWithout(
            state(listOf("a", "b", "c"), 2), "a")
        assertFalse(removedCurrent)
        assertEquals(listOf("b", "c"), next.items)
        assertEquals(1, next.currentIndex) // still "c"
    }

    @Test
    fun queueRemovalDeletesEveryOccurrence() {
        val (next, removedCurrent) = QueueStore.stateWithout(
            state(listOf("x", "a", "x", "b", "x"), 3), "x")
        assertFalse(removedCurrent)
        assertEquals(listOf("a", "b"), next.items)
        assertEquals(1, next.currentIndex) // still "b"
    }

    @Test
    fun queueRemovalOfOnlyTrackEmptiesQueue() {
        val (next, removedCurrent) = QueueStore.stateWithout(
            state(listOf("a"), 0), "a")
        assertTrue(removedCurrent)
        assertEquals(emptyList<String>(), next.items)
        assertEquals(-1, next.currentIndex)
    }

    @Test
    fun queueRemovalAbsentTrackIsNoOp() {
        val s = state(listOf("a", "b"), 0)
        val (next, removedCurrent) = QueueStore.stateWithout(s, "zzz")
        assertFalse(removedCurrent)
        assertEquals(s, next)
    }

    @Test
    fun queueStoreRemoveAllOccurrencesAppliesTheMath() {
        val store = QueueStore(context())
        store.setQueue(listOf("a", "b", "c"), 2,
            com.connor.music_player.data.QueueContext(
                com.connor.music_player.data.QueueContextType.ALL_TRACKS, "All"))
        assertTrue(store.removeAllOccurrences("c"))
        assertEquals(listOf("a", "b"), store.items)
        assertEquals(1, store.currentIndex)
        assertFalse(store.removeAllOccurrences("zzz"))
    }

    // --- Playlist strip ------------------------------------------------------

    @Test
    fun playlistRemovalStripsEveryPlaylist() {
        val store = PlaylistStore(context())
        val one = store.create("One")
        val two = store.create("Two")
        store.addTrack(one.id, "a/song.flac")
        store.addTrack(one.id, "a/other.flac")
        store.addTrack(two.id, "a/song.flac")

        store.removeTrackEverywhere("a/song.flac")

        assertEquals(listOf("a/other.flac"), store.byId(one.id)?.trackIds)
        assertEquals(emptyList<String>(), store.byId(two.id)?.trackIds)
        // Both edits are dirty: the strip syncs out like any edit.
        assertTrue(store.dirtyPlaylists().map { it.id }
            .containsAll(listOf(one.id, two.id)))
    }

    // --- Library pending hide --------------------------------------------------

    private fun track(relPath: String, title: String) = Track(
        relPath = relPath, title = title, artist = "Artist",
        album = "Album", albumArtist = "Artist"
    )

    private fun seedIndex(tracks: List<Track>) {
        val arr = JSONArray()
        tracks.forEach { arr.put(it.toJson()) }
        File(context().filesDir, "library-index.json").writeText(arr.toString())
    }

    @Test
    fun pendingDeleteHidesTrackAndPersistsAcrossInstances() {
        val song = track("Artist/Album/01 - Song.flac", "Song")
        val other = track("Artist/Album/02 - Other.flac", "Other")
        seedIndex(listOf(song, other))

        val first = LibraryStore(context())
        runBlocking { assertTrue(first.awaitIndexLoaded()) }
        assertEquals(2, first.tracks.value.size)

        first.markDeletePending(
            PendingDelete("req-1", song.relPath, "Song", "Artist", "Album"))
        assertNull(first.track(song.relPath))
        assertEquals(listOf(other), first.tracks.value)
        assertTrue(first.isDeletePending(song.relPath))

        // A fresh store (a restarted process) loads the same state:
        // the mark persisted, and the loaded index is filtered by it.
        val second = LibraryStore(context())
        runBlocking { assertTrue(second.awaitIndexLoaded()) }
        assertTrue(second.isDeletePending(song.relPath))
        assertNull(second.track(song.relPath))
        assertEquals(listOf(other), second.tracks.value)

        second.clearDeletePending(song.relPath)
        assertFalse(second.isDeletePending(song.relPath))
    }

    @Test
    fun duplicatePendingMarkIsNoOp() {
        val store = LibraryStore(context())
        runBlocking { assertTrue(store.awaitIndexLoaded()) }
        store.markDeletePending(
            PendingDelete("req-1", "a/b.flac", "B", "A", "Al"))
        store.markDeletePending(
            PendingDelete("req-2", "a/b.flac", "B", "A", "Al"))
        assertEquals(1, store.pendingDeletes.value.size)
        assertEquals("req-1", store.pendingDeletes.value[0].requestId)
    }

    // --- Sync engine verdicts ---------------------------------------------------

    private fun engine(online: () -> Boolean) = SyncEngine(
        api = CouchApi(config = { SyncConfig("http://127.0.0.1:1", "unused-by-this-test", "test", "test") }),
        library = LibraryStore(context()),
        playlists = PlaylistStore(context()),
        queue = QueueStore(context()),
        player = PlayerConnection(
            appContext = context(),
            settings = SettingsStore(context()),
            queueStore = QueueStore(context()),
            trackFor = { null },
            resolveUri = { null },
            onNowPlayingChanged = { }
        ),
        deviceName = { "test" },
        online = online
    )

    @Test
    fun deleteRequestOfflineWritesNothing() {
        val pending = PendingDelete("req-1", "a/b.flac", "B", "A", "Al")
        val e = engine(online = { false })
        assertFalse(runBlocking { e.requestLibraryDelete("req-1", pending) })
        assertEquals(emptyList<Any>(), runBlocking { e.fetchDeleteRequests() })
    }

    @Test
    fun deleteRequestUnreachableServerFails() {
        val pending = PendingDelete("req-1", "a/b.flac", "B", "A", "Al")
        val e = engine(online = { true })
        assertFalse(runBlocking { e.requestLibraryDelete("req-1", pending) })
    }

    // --- The API 24 crash (2026-12-22) -------------------------------------
    //
    // Models.nowIso() built its timestamp with java.time, which is
    // API 26+. This app's minSdk is 24 and it has no core library
    // desugaring, so on API 24/25 every call threw
    // NoClassDefFoundError. The delete path stamps the request doc
    // and every playlist edit through nowIso, and the playlist strip
    // in App.requestLibraryDelete is not wrapped in a catch, so
    // deleting a song that was in a playlist crashed the app. The
    // unit suite never caught it because its Robolectric tests run
    // at SDK 35, where java.time exists. The scan below is the
    // deterministic guard: no main source may reference java.time
    // classes at all.

    @Test
    fun noJavaTimeAnywhereInMainSources() {
        val root = listOf(java.io.File("src/main"), java.io.File("app/src/main"))
            .first { it.exists() }
        val files = root.walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java") }
            .toList()
        assertTrue("source scan found nothing; the layout changed", files.size > 20)
        for (file in files) {
            val text = file.readText()
            assertTrue(
                "$file references java.time classes: API 26+ code in an API 24 app",
                !text.contains("java.time.") && !text.contains("import java.time")
            )
        }
    }

    @Test
    fun nowIsoProducesUtcIso8601() {
        val stamp = com.connor.music_player.data.nowIso()
        assertTrue(stamp.endsWith("Z"))
        val fmt = java.text.SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
        fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
        assertTrue(fmt.parse(stamp) != null)
    }

    /** The delete sequence the UI drives after the request is filed,
     *  for a track that is in a playlist and is the current track in
     *  the queue: hide in the library, strip from playlists, remove
     *  from the queue. Every step must complete. */
    @Test
    fun deleteSequenceForPlaylistAndCurrentTrackCompletes() {
        val song = track("Artist/Album/01 - Song.flac", "Song")
        val other = track("Artist/Album/02 - Other.flac", "Other")
        seedIndex(listOf(song, other))
        val library = LibraryStore(context())
        runBlocking { assertTrue(library.awaitIndexLoaded()) }

        val playlists = PlaylistStore(context())
        val list = playlists.create("Mix")
        playlists.addTrack(list.id, song.relPath)
        playlists.addTrack(list.id, other.relPath)

        val queue = QueueStore(context())
        queue.setQueue(listOf(song.relPath, other.relPath), 0,
            com.connor.music_player.data.QueueContext(
                com.connor.music_player.data.QueueContextType.ALL_TRACKS, "All"))

        // App.requestLibraryDelete's local sequence, in its order.
        library.markDeletePending(
            PendingDelete("req-9", song.relPath, "Song", "Artist", "Album"))
        playlists.removeTrackEverywhere(song.relPath)
        assertTrue(queue.removeAllOccurrences(song.relPath))

        assertNull(library.track(song.relPath))
        assertEquals(listOf(other), library.tracks.value)
        assertEquals(listOf(other.relPath), playlists.byId(list.id)?.trackIds)
        assertEquals(listOf(other.relPath), queue.items)
        assertEquals(0, queue.currentIndex)
    }
}
