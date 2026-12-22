package com.connor.music_player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.data.LibraryStore
import com.connor.music_player.data.PendingDelete
import com.connor.music_player.data.PlaylistStore
import com.connor.music_player.data.QueueStore
import com.connor.music_player.data.Track
import com.connor.music_player.data.nowIso
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The delete-from-library sequence at SDK 24, the app's minSdk.
 *  Before the fix, Models.nowIso() used java.time (API 26+), so the
 *  playlist strip in this sequence threw NoClassDefFoundError and
 *  crashed the app on API 24 and 25 devices. This class runs the
 *  same steps the UI drives, at the API level where the crash
 *  happened. Note Robolectric runs on a host JVM that does have
 *  java.time, so this test alone cannot catch that class; the
 *  source scan in DeleteFromLibraryTest is the guard for it, and
 *  it was verified to fail on the pre-fix tree. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24])
class DeleteFromLibraryApi24Test {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun nowIsoWorksOnApi24() {
        assertTrue(nowIso().endsWith("Z"))
    }

    @Test
    fun deleteSequenceCompletesOnApi24() {
        val song = Track("Artist/Album/01 - Song.flac", "Song", "Artist", "Album", "Artist")
        val other = Track("Artist/Album/02 - Other.flac", "Other", "Artist", "Album", "Artist")
        val arr = JSONArray()
        listOf(song, other).forEach { arr.put(it.toJson()) }
        File(context().filesDir, "library-index.json").writeText(arr.toString())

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

        library.markDeletePending(
            PendingDelete("req-24", song.relPath, "Song", "Artist", "Album"))
        playlists.removeTrackEverywhere(song.relPath)
        assertTrue(queue.removeAllOccurrences(song.relPath))

        assertNull(library.track(song.relPath))
        assertEquals(listOf(other.relPath), playlists.byId(list.id)?.trackIds)
        assertEquals(listOf(other.relPath), queue.items)
    }
}
