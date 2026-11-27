package com.connor.music_player

import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.data.PlaylistStore
import com.connor.music_player.data.QueueContext
import com.connor.music_player.data.QueueContextType
import com.connor.music_player.data.QueueStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Playlist store: CRUD, dirty tracking for the sync push, and remote
 *  application (the local half of the playlist reconcile). Plus the
 *  cold-start persistence contract: atomic writes, the snapshot
 *  fallback, and the loaded gate the UI's empty state waits on. */
@RunWith(RobolectricTestRunner::class)
class PlaylistStoreTest {

    private fun newStore(): PlaylistStore =
        PlaylistStore(ApplicationProvider.getApplicationContext())

    private fun filesDir(): java.io.File =
        ApplicationProvider.getApplicationContext<android.content.Context>().filesDir

    @Test
    fun createRenameDeleteAndTracks() {
        val store = newStore()
        val p = store.create("Road")
        assertEquals(listOf(p), store.live())
        assertTrue(store.dirtyPlaylists().contains(p))

        store.rename(p.id, "Road Trip")
        assertEquals("Road Trip", store.byId(p.id)?.name)

        store.addTrack(p.id, "a/b.mp3")
        store.addTrack(p.id, "c/d.flac")
        assertEquals(listOf("a/b.mp3", "c/d.flac"), store.byId(p.id)?.trackIds)

        store.moveTrack(p.id, 1, 0)
        assertEquals(listOf("c/d.flac", "a/b.mp3"), store.byId(p.id)?.trackIds)

        store.removeTrackAt(p.id, 0)
        assertEquals(listOf("a/b.mp3"), store.byId(p.id)?.trackIds)

        store.delete(p.id)
        assertTrue(store.live().isEmpty())
        assertTrue(store.byId(p.id)?.deleted == true)
    }

    @Test
    fun applyRemoteClearsDirtyAndReplaces() {
        val store = newStore()
        val p = store.create("Local")
        store.markClean(p.id)
        assertFalse(store.dirtyPlaylists().any { it.id == p.id })

        val remote = p.copy(name = "Remote", updatedAt = "2999-01-01T00:00:00Z")
        store.applyRemote(remote)
        assertEquals("Remote", store.byId(p.id)?.name)
        assertFalse(store.dirtyPlaylists().any { it.id == p.id })
    }

    @Test
    fun mutationsBumpUpdatedAt() {
        val store = newStore()
        val p = store.create("X")
        val before = p.updatedAt
        Thread.sleep(5)
        store.rename(p.id, "Y")
        assertTrue(store.byId(p.id)!!.updatedAt >= before)
    }

    @Test
    fun persistenceSurvivesReload() {
        val store = newStore()
        val a = store.create("Alpha")
        val b = store.create("Beta")
        store.addTrack(a.id, "x/y.mp3")
        val aAfter = store.byId(a.id)!!

        store.awaitDiskLoad()
        val reloaded = newStore()
        reloaded.awaitDiskLoad()
        assertEquals(listOf(aAfter, b), reloaded.live())
        assertEquals(listOf("x/y.mp3"), reloaded.byId(a.id)?.trackIds)
        // Disk state is unpushed until the first reconcile proves it.
        assertTrue(reloaded.dirtyPlaylists().map { it.id }.containsAll(listOf(a.id, b.id)))
        // Both files land, with no temp leftovers.
        assertTrue(java.io.File(filesDir(), "playlists.json").isFile)
        assertTrue(java.io.File(filesDir(), "playlists-snapshot.json").isFile)
        assertTrue(filesDir().listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test
    fun snapshotRecoversWhenPrimaryFileLost() {
        val store = newStore()
        val p = store.create("Survivor")

        // The cold-start bug's precondition: the primary file is gone or
        // truncated (killed mid-write); the snapshot carries the data.
        java.io.File(filesDir(), "playlists.json")
            .writeText("{\"playlists\": [{\"id\": \"tru")

        store.awaitDiskLoad()
        val reloaded = newStore()
        reloaded.awaitDiskLoad()
        assertEquals(listOf(p), reloaded.live())
        assertEquals("Survivor", reloaded.byId(p.id)?.name)
    }

    @Test
    fun corruptFilesLoadEmptyWithoutCrashing() {
        java.io.File(filesDir(), "playlists.json").writeText("not json at all")
        java.io.File(filesDir(), "playlists-snapshot.json").writeText("{")
        val store = newStore()
        assertTrue(store.live().isEmpty())
        // and the store still works from here
        assertEquals(1, store.create("Fresh").let { store.live() }.size)
    }

    @Test
    fun loadedGateStartsClosedAndFlipsOnce() {
        val store = newStore()
        assertFalse(store.loaded.value)
        store.markLoaded()
        assertTrue(store.loaded.value)
        // A fresh process starts unloaded again - the gate is per-run.
        assertFalse(newStore().loaded.value)
    }
}

/** Queue store: index bookkeeping for remove/move around the current. */
@RunWith(RobolectricTestRunner::class)
class QueueStoreTest {

    private fun newStore(): QueueStore =
        QueueStore(ApplicationProvider.getApplicationContext())

    private val ctx = QueueContext(QueueContextType.ALL_TRACKS, "All tracks")

    @Test
    fun setQueueAndCurrent() {
        val q = newStore()
        q.setQueue(listOf("a", "b", "c"), 1, ctx)
        assertEquals("b", q.currentId())
        assertEquals(1, q.currentIndex)
    }

    @Test
    fun playNextInsertsAfterCurrent() {
        val q = newStore()
        q.setQueue(listOf("a", "b", "c"), 0, ctx)
        q.playNext("x")
        assertEquals(listOf("a", "x", "b", "c"), q.items)
        q.playLast("z")
        assertEquals(listOf("a", "x", "b", "c", "z"), q.items)
    }

    @Test
    fun removeBeforeCurrentShiftsIndex() {
        val q = newStore()
        q.setQueue(listOf("a", "b", "c"), 2, ctx)
        q.removeAt(0)
        assertEquals(1, q.currentIndex)
        assertEquals("c", q.currentId())
    }

    @Test
    fun removeCurrentKeepsPosition() {
        val q = newStore()
        q.setQueue(listOf("a", "b", "c"), 1, ctx)
        q.removeAt(1)
        assertEquals(listOf("a", "c"), q.items)
        assertEquals("c", q.currentId())
    }

    @Test
    fun moveCurrentFollows() {
        val q = newStore()
        q.setQueue(listOf("a", "b", "c", "d"), 0, ctx)
        q.move(0, 2)
        assertEquals(listOf("b", "c", "a", "d"), q.items)
        assertEquals(2, q.currentIndex)
        q.move(2, 0)
        assertEquals(0, q.currentIndex)
    }

    @Test
    fun moveAcrossCurrentAdjusts() {
        val q = newStore()
        q.setQueue(listOf("a", "b", "c", "d"), 2, ctx) // current c
        q.move(0, 3)
        assertEquals(listOf("b", "c", "d", "a"), q.items)
        assertEquals(1, q.currentIndex)
        assertEquals("c", q.currentId())
    }
}
