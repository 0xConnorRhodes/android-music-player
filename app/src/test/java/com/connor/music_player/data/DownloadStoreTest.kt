package com.connor.music_player.data

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * App-private storage for track audio: files mirror the relPath as
 * real subdirectories (no flat-name collisions), badges read the two
 * stores, the local scan feeds the planner, and deletes prune empty
 * parents and clear the whole footprint for delete-all.
 */
// Robolectric: Context filesDir. A plain Application: the app class
// binds the media session service, which has nothing to bind to on the
// JVM.
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class DownloadStoreTest {

    private fun context() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun store(): DownloadStore = DownloadStore(context())

    private fun touch(f: File, bytes: String = "x") {
        f.parentFile?.mkdirs()
        f.writeText(bytes)
    }

    @Test
    fun pathsMirrorTheRelPath() {
        val s = store()
        assertEquals(
            File(s.downloadsDir, "E2E Artist/First Album/01.mp3"),
            s.fileFor("E2E Artist/First Album/01.mp3")
        )
        assertEquals(File(s.cacheDir, "a/b.flac"), s.cacheFileFor("a/b.flac"))
    }

    @Test
    fun badgePrefersDownloadThenCache() {
        val s = store()
        assertEquals(TrackBadge.NOT_DOWNLOADED, s.badge("a/1.mp3", emptySet()))
        touch(s.cacheFileFor("a/1.mp3"))
        assertEquals(TrackBadge.CACHED, s.badge("a/1.mp3", emptySet()))
        touch(s.fileFor("a/1.mp3"))
        assertEquals(TrackBadge.DOWNLOADED, s.badge("a/1.mp3", emptySet()))
        assertEquals(TrackBadge.DOWNLOADING, s.badge("a/2.mp3", setOf("a/2.mp3")))
    }

    @Test
    fun downloadedMarkerVisibleOnlyForDownloadedAndNotWhenDownloadingEverything() {
        assertTrue(downloadedMarkerVisible(TrackBadge.DOWNLOADED, downloadEverything = false))
        assertFalse(downloadedMarkerVisible(TrackBadge.DOWNLOADED, downloadEverything = true))
        assertFalse(downloadedMarkerVisible(TrackBadge.CACHED, downloadEverything = false))
        assertFalse(downloadedMarkerVisible(TrackBadge.DOWNLOADING, downloadEverything = false))
        assertFalse(downloadedMarkerVisible(TrackBadge.NOT_DOWNLOADED, downloadEverything = false))
    }

    @Test
    fun localDownloadsScansBothStoresByRelPath() {
        val s = store()
        touch(s.fileFor("a/1.mp3"), "12345")
        touch(s.cacheFileFor("b/2.flac"), "x")
        touch(File(s.cacheDir, "b/2.flac.part"))
        val local = s.localDownloads()
        assertEquals(setOf("a/1.mp3", "b/2.flac"), local.keys)
        assertEquals(5L, local["a/1.mp3"]?.sizeBytes)
        assertEquals(1L, local["b/2.flac"]?.sizeBytes)
    }

    @Test
    fun deleteLocalRemovesTheFileAndPrunesEmptyParents() {
        val s = store()
        touch(s.fileFor("a/1.mp3"))
        assertTrue(s.fileFor("a/1.mp3").exists())
        s.deleteLocal("a/1.mp3")
        assertFalse(s.fileFor("a/1.mp3").exists())
        assertFalse(File(s.downloadsDir, "a").exists())
    }

    @Test
    fun deleteAllClearsBothStores() {
        val s = store()
        touch(s.fileFor("a/1.mp3"))
        touch(s.cacheFileFor("b/2.flac"))
        s.deleteAll()
        assertTrue(s.localDownloads().isEmpty())
    }

    @Test
    fun evictCacheDropsOldestFirstWithinTheLimit() {
        val s = store()
        val old = s.cacheFileFor("a/1.mp3").apply { touch(this, "xxxxx") }
        Thread.sleep(5)
        val mid = s.cacheFileFor("a/2.mp3").apply { touch(this, "xx") }
        Thread.sleep(5)
        val new = s.cacheFileFor("b/3.flac").apply { touch(this, "xx") }
        // Limit 8 bytes: evict 5 → the oldest goes, the rest stay.
        s.evictCache(8)
        assertFalse(old.exists())
        assertTrue(mid.exists())
        assertTrue(new.exists())
    }

    @Test
    fun playableOfflineListsOnlyStoredTracks() {
        val s = store()
        touch(s.fileFor("a/1.mp3"))
        touch(s.cacheFileFor("a/2.mp3"))
        assertEquals(listOf("a/1.mp3", "a/2.mp3"), s.playableOffline(listOf("a/1.mp3", "a/2.mp3", "a/3.mp3")))
    }
}
