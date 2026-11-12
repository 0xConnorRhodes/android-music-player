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
 *  application (the local half of the playlist reconcile). */
@RunWith(RobolectricTestRunner::class)
class PlaylistStoreTest {

    private fun newStore(): PlaylistStore =
        PlaylistStore(ApplicationProvider.getApplicationContext())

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
