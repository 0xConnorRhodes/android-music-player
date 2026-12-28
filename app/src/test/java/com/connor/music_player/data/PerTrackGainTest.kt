package com.connor.music_player.data

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONObject

/**
 * The per-track Replay gain adjustment: set from the now-playing menu,
 * stored in the track's catalog entry, persisted across store
 * rebuilds, and carried over a catalog refresh even when the track's
 * media changed underneath it.
 */
// Robolectric: Context filesDir, org.json.
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class PerTrackGainTest {

    private fun context() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before
    fun clearFiles() {
        context().filesDir.listFiles()?.forEach { it.deleteRecursively() }
    }

    private fun store() = LibraryStore(context())

    private fun track(relPath: String, size: Long = 100, mtime: Long = 1) = Track(
        relPath = relPath,
        title = relPath.substringAfterLast('/'),
        artist = relPath.substringBefore('/'),
        album = relPath.substringBeforeLast('/').substringAfterLast('/'),
        albumArtist = relPath.substringBefore('/'),
        sizeBytes = size,
        mtimeMs = mtime
    )

    @Test
    fun trackJsonRoundTripsTheAdjustment() {
        val t = track("a/1.mp3").copy(gainAdjustDb = -6.5f)
        val parsed = Track.fromJson(t.toJson())
        assertEquals(-6.5f, parsed.gainAdjustDb, 0.001f)
        // A legacy index entry without the key reads as no adjustment.
        val legacyJson = t.toJson()
        legacyJson.remove("gainAdjustDb")
        assertEquals(0f, Track.fromJson(legacyJson).gainAdjustDb, 0.001f)
    }

    @Test
    fun setGainAdjustUpdatesAndPersists() = runBlocking {
        val s = store()
        s.applyCatalog(listOf(track("a/1.mp3"), track("a/2.mp3")))
        s.setGainAdjust("a/1.mp3", 3f)
        assertEquals(3f, s.track("a/1.mp3")?.gainAdjustDb ?: 0f, 0.001f)
        assertEquals(0f, s.track("a/2.mp3")?.gainAdjustDb ?: 0f, 0.001f)
        // A fresh store instance reads the persisted index.
        val reopened = store()
        assertTrue(reopened.awaitIndexLoaded(5_000))
        assertEquals(3f, reopened.track("a/1.mp3")?.gainAdjustDb ?: 0f, 0.001f)
        // Setting it back to 0 clears it.
        s.setGainAdjust("a/1.mp3", 0f)
        assertEquals(0f, s.track("a/1.mp3")?.gainAdjustDb ?: 0f, 0.001f)
        val reopened2 = store()
        assertTrue(reopened2.awaitIndexLoaded(5_000))
        assertEquals(0f, reopened2.track("a/1.mp3")?.gainAdjustDb ?: 0f, 0.001f)
    }

    @Test
    fun adjustmentSurvivesAnUnchangedCatalogRefresh() = runBlocking {
        val s = store()
        s.applyCatalog(listOf(track("a/1.mp3")))
        s.setGainAdjust("a/1.mp3", -12f)
        val scan = s.applyCatalog(listOf(track("a/1.mp3")))
        assertTrue(scan.changedPaths.isEmpty())
        assertEquals(-12f, s.track("a/1.mp3")?.gainAdjustDb ?: 0f, 0.001f)
    }

    @Test
    fun adjustmentSurvivesChangedMedia() = runBlocking {
        val s = store()
        s.applyCatalog(listOf(track("a/1.mp3")))
        s.setGainAdjust("a/1.mp3", -12f)
        // The file was re-downloaded/re-ripped: new size and mtime.
        val scan = s.applyCatalog(listOf(track("a/1.mp3", size = 200, mtime = 2)))
        assertTrue(scan.changedPaths.contains("a/1.mp3"))
        assertEquals(-12f, s.track("a/1.mp3")?.gainAdjustDb ?: 0f, 0.001f)
    }

    @Test
    fun unknownTrackIsANoOp() = runBlocking {
        val s = store()
        s.applyCatalog(listOf(track("a/1.mp3")))
        s.setGainAdjust("not/in/catalog.mp3", 5f)
        assertEquals(1, s.tracks.value.size)
    }
}
