package com.connor.music_player.data

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Queue persistence and the dead-process resume: records are stored
 * in SharedPreferences, and a record left DOWNLOADING by a dead
 * process comes back as QUEUED when a new queue loads them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class DownloadQueueTest {

    private fun context() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun newQueue(): MusicDownloadQueue {
        val ctx = context()
        val settings = SettingsStore(ctx, PlainCipher())
        return MusicDownloadQueue(
            context = ctx,
            clientProvider = { null },
            store = DownloadStore(ctx),
            library = LibraryStore(ctx),
            settings = settings,
            networkAllowed = { true },
            startService = { }
        )
    }

    @Test
    fun encodeDecodeRoundTripsRecords() {
        val records = listOf(
            DownloadRecord(
                relPath = "Artist/song.flac", title = "Song", size = 1234,
                useVariant = true, status = DownloadStatus.PAUSED,
                bytesDone = 500, overrideNetwork = true, error = "HTTP 500"
            ),
            DownloadRecord(relPath = "Artist/two.mp3", title = "Two", size = 10)
        )
        assertEquals(records, MusicDownloadQueue.decode(MusicDownloadQueue.encode(records)))
    }

    @Test
    fun recordLeftDownloadingResumesAsQueued() {
        val ctx = context()
        val stuck = DownloadRecord(
            relPath = "Artist/stuck.flac", title = "Stuck", size = 42,
            status = DownloadStatus.DOWNLOADING, bytesDone = 7
        )
        ctx.getSharedPreferences(MusicDownloadQueue.PREFS, android.content.Context.MODE_PRIVATE)
            .edit()
            .putString("queue", MusicDownloadQueue.encode(listOf(stuck)))
            .commit()
        val queue = newQueue()
        val loaded = queue.records.value.single()
        assertEquals(DownloadStatus.QUEUED, loaded.status)
        assertEquals(7L, loaded.bytesDone)
        assertTrue(queue.recordFor("Artist/stuck.flac") != null)
    }

    @Test
    fun waitingForWifiHoldsRecordUntilOverride() {
        val ctx = context()
        val settings = SettingsStore(ctx, PlainCipher())
        val queue = MusicDownloadQueue(
            context = ctx,
            clientProvider = { null },
            store = DownloadStore(ctx),
            library = LibraryStore(ctx),
            settings = settings,
            networkAllowed = { false },
            startService = { }
        )
        val record = DownloadRecord(relPath = "A/b.flac", title = "B", size = 1)
        assertTrue(queue.waitingForWifi(record))
        assertTrue(!queue.waitingForWifi(record.copy(overrideNetwork = true)))
    }

    /** A track stored only on the SD card is already downloaded: the
     *  queue never re-downloads a copy into the other location. */
    @Test
    fun enqueueSkipsATrackStoredOnlyOnTheCard() {
        val ctx = context()
        val card = File(ctx.cacheDir, "card-files").apply { mkdirs() }
        val store = DownloadStore(ctx, sdCardDownloads = { true }, cardRoot = { card })
        File(card, "downloads/A/b.flac").let {
            it.parentFile?.mkdirs(); it.writeText("x")
        }
        val settings = SettingsStore(ctx, PlainCipher())
        val queue = MusicDownloadQueue(
            context = ctx,
            clientProvider = { null },
            store = store,
            library = LibraryStore(ctx),
            settings = settings,
            startService = { }
        )
        queue.enqueue(
            listOf(DownloadJob(ManifestTrack("A/b.flac", 1, 1, null, "Album"), false))
        )
        assertTrue(queue.records.value.isEmpty())
    }
}
