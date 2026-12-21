package com.connor.music_player.data

import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.tags.ReplayGainTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The catalog store behind the server-manifest design: the manifest is
 * applied as a diff keyed on relPath with sizeBytes + mtimeMs as the
 * change signal, unchanged entries carry over verbatim (their cached
 * art and locally-read ReplayGain survive every sync), removed
 * entries drop (and clear stale delete marks), and the whole catalog
 * can be wiped for delete-all (the next sync rebuilds it).
 */
// Robolectric: Context filesDir, org.json. A plain Application: the app
// class binds the media session service, which has nothing to bind to
// on the JVM.
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class LibraryStoreCatalogTest {

    private fun context() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun store(): LibraryStore = LibraryStore(context())

    private fun track(
        relPath: String,
        size: Long = 100,
        mtime: Long = 1,
        artworkPath: String? = null,
        replayGain: ReplayGainTags = ReplayGainTags()
    ) = Track(
        relPath = relPath,
        title = relPath.substringAfterLast('/'),
        artist = relPath.substringBefore('/'),
        album = relPath.substringBeforeLast('/').substringAfterLast('/'),
        albumArtist = relPath.substringBefore('/'),
        sizeBytes = size,
        mtimeMs = mtime,
        artworkPath = artworkPath,
        replayGain = replayGain
    )

    @Test
    fun applyAddsAndSortsTheCatalog() = runBlocking {
        val s = store()
        val scan = s.applyCatalog(listOf(track("b/2.mp3"), track("a/1.mp3")))
        assertEquals(listOf("a/1.mp3", "b/2.mp3"), scan.tracks.map { it.relPath })
        assertEquals(listOf("a/1.mp3", "b/2.mp3"), scan.changedPaths)
        assertTrue(scan.removedPaths.isEmpty())
        assertEquals(2, s.tracks.value.size)
    }

    @Test
    fun unchangedEntriesCarryOverLocalReads() = runBlocking {
        val s = store()
        val art = File(context().filesDir, "art/x.jpg").apply {
            parentFile?.mkdirs(); writeText("art")
        }
        val local = track(
            "a/1.mp3", artworkPath = art.absolutePath,
            replayGain = ReplayGainTags(trackGainDb = -7.5f, trackPeak = 0.99f)
        )
        s.applyCatalog(listOf(local))
        // The server row arrives with no art and no ReplayGain (its
        // manifest fields are unset): the stored entry must win, since
        // the local reads are ground truth.
        val serverRow = track("a/1.mp3")
        val scan = s.applyCatalog(listOf(serverRow))
        assertEquals(0, scan.changedPaths.size)
        assertEquals(art.absolutePath, s.track("a/1.mp3")?.artworkPath)
        assertEquals(-7.5f, s.track("a/1.mp3")?.replayGain?.trackGainDb)
    }

    @Test
    fun changedMediaReplacesButKeepsUsableArt() = runBlocking {
        val s = store()
        val art = File(context().filesDir, "art/x.jpg").apply {
            parentFile?.mkdirs(); writeText("art")
        }
        s.applyCatalog(listOf(track("a/1.mp3", artworkPath = art.absolutePath)))
        val scan = s.applyCatalog(listOf(track("a/1.mp3", size = 200, mtime = 2)))
        assertEquals(listOf("a/1.mp3"), scan.changedPaths)
        assertEquals(art.absolutePath, s.track("a/1.mp3")?.artworkPath)
    }

    @Test
    fun removedEntriesDropAndClearTheirDeleteMarks() = runBlocking {
        val s = store()
        s.applyCatalog(listOf(track("a/1.mp3"), track("b/2.mp3")))
        s.markDeletePending(
            PendingDelete("req-1", "a/1.mp3", "1.mp3", "a", "1")
        )
        // The delete mark hides the track immediately.
        assertNull(s.track("a/1.mp3"))
        // The manifest no longer lists it: the mark has propagated and
        // is dropped; the listed track stays.
        val scan = s.applyCatalog(listOf(track("b/2.mp3")))
        assertFalse(s.isDeletePending("a/1.mp3"))
        assertEquals(listOf("b/2.mp3"), scan.tracks.map { it.relPath })
    }

    @Test
    fun pendingDeleteShieldsTheTrackFromTheManifest() = runBlocking {
        val s = store()
        s.applyCatalog(listOf(track("a/1.mp3")))
        s.markDeletePending(PendingDelete("req-1", "a/1.mp3", "1.mp3", "a", "1"))
        // The manifest still lists it: the track stays hidden while the
        // deletion is in flight.
        s.applyCatalog(listOf(track("a/1.mp3")))
        assertNull(s.track("a/1.mp3"))
        assertTrue(s.isDeletePending("a/1.mp3"))
    }

    @Test
    fun catalogPersistsAcrossARebuild() = runBlocking {
        val rg = ReplayGainTags(trackGainDb = -7.5f)
        store().applyCatalog(listOf(track("a/1.mp3", replayGain = rg)))
        val reopened = store()
        assertTrue(reopened.awaitIndexLoaded(5_000))
        assertEquals("a/1.mp3", reopened.tracks.value.single().relPath)
        assertEquals(-7.5f, reopened.track("a/1.mp3")?.replayGain?.trackGainDb)
    }

    @Test
    fun updateReplayGainWritesTheStoredFileRead() = runBlocking {
        val s = store()
        s.applyCatalog(listOf(track("a/1.mp3")))
        s.updateReplayGain("a/1.mp3", ReplayGainTags(trackGainDb = -9.12f, trackPeak = 0.9988f))
        assertEquals(-9.12f, s.track("a/1.mp3")?.replayGain?.trackGainDb)
        // Persisted: a rebuilt store sees it.
        val reopened = store()
        assertTrue(reopened.awaitIndexLoaded(5_000))
        assertEquals(-9.12f, reopened.track("a/1.mp3")?.replayGain?.trackGainDb)
    }

    @Test
    fun artCacheKeysOnTheFolder() = runBlocking {
        val s = store()
        assertFalse(s.hasCachedArt("a/1.mp3"))
        val path = s.cacheArt("a/1.mp3", "bytes".toByteArray())
        assertTrue(s.hasCachedArt("a/1.mp3"))
        // Same folder: same cache file (the cover is per folder).
        assertEquals(path, s.cacheArt("a/2.mp3", "bytes".toByteArray()))
        // Different folder: different file.
        assertTrue(s.cacheArt("b/1.mp3", "bytes".toByteArray()) != path)
        assertTrue(File(path!!).isFile)
    }

    @Test
    fun clearCatalogWipesEverythingAndTheNextApplyRebuilds() = runBlocking {
        val s = store()
        s.cacheArt("a/1.mp3", "bytes".toByteArray())
        s.applyCatalog(listOf(track("a/1.mp3")))
        s.clearCatalog()
        assertTrue(s.tracks.value.isEmpty())
        assertFalse(s.hasCachedArt("a/1.mp3"))
        assertFalse(File(context().filesDir, "library-index.json").isFile)
        val scan = s.applyCatalog(listOf(track("a/1.mp3", size = 111)))
        assertEquals(1, scan.tracks.size)
        val reopened = store()
        assertTrue(reopened.awaitIndexLoaded(5_000))
        assertEquals(1, reopened.tracks.value.size)
    }

    @Test
    fun recentlyAddedSeesAppliedTracks() = runBlocking {
        val s = store()
        s.applyCatalog(listOf(track("a/1.mp3"), track("a/2.mp3")))
        assertEquals(setOf("a/1.mp3", "a/2.mp3"), s.recentlyAddedTrackIds().toSet())
    }
}
