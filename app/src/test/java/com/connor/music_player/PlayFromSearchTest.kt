package com.connor.music_player

import com.connor.music_player.data.Album
import com.connor.music_player.data.Playlist
import com.connor.music_player.data.QueueContextType
import com.connor.music_player.data.Track
import com.connor.music_player.media.PlayFromSearch
import com.connor.music_player.media.PlayFromSearchRequest
import com.connor.music_player.media.SearchFocus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PlayFromSearchTest {

    private fun track(rel: String, title: String, artist: String, album: String) = Track(
        relPath = rel, title = title, artist = artist, album = album, albumArtist = artist
    )

    private val songA = track("a/one.mp3", "First Song", "Artist A", "Album One")
    private val songB = track("a/two.mp3", "Second Song", "Artist A", "Album One")
    private val songC = track("b/three.mp3", "Third Song", "Artist B", "Album Two")
    private val tracks = listOf(songA, songB, songC)
    private val albums = listOf(
        Album(artist = "Artist A", name = "Album One", tracks = listOf(songA, songB)),
        Album(artist = "Artist B", name = "Album Two", tracks = listOf(songC))
    )
    private val artists = listOf(
        "Artist A" to listOf(songA, songB),
        "Artist B" to listOf(songC)
    )
    private val playlists = listOf(
        Playlist(id = "p1", name = "Road Mix", trackIds = listOf("b/three.mp3", "a/one.mp3"))
    )

    private fun resolve(query: String, focus: SearchFocus) = PlayFromSearch.resolve(
        PlayFromSearchRequest(query = query, focus = focus),
        tracks, albums, artists, playlists
    )

    @Test
    fun songTitleStartsThatTrackInItsAlbum() {
        val target = resolve("Second Song", SearchFocus.SONG)!!
        assertEquals(listOf("a/one.mp3", "a/two.mp3"), target.ids)
        assertEquals(1, target.startIndex)
        assertEquals(QueueContextType.ALBUM, target.context.type)
    }

    @Test
    fun albumFocusResolvesAndPlays() {
        val target = resolve("Album Two", SearchFocus.ALBUM)!!
        assertEquals(listOf("b/three.mp3"), target.ids)
        assertEquals(0, target.startIndex)
    }

    @Test
    fun artistFocusResolvesAndPlays() {
        val target = resolve("Artist B", SearchFocus.ARTIST)!!
        assertEquals(listOf("b/three.mp3"), target.ids)
        assertEquals(QueueContextType.ARTIST, target.context.type)
    }

    @Test
    fun playlistFocusResolvesAndPlays() {
        val target = resolve("Road Mix", SearchFocus.PLAYLIST)!!
        assertEquals(listOf("b/three.mp3", "a/one.mp3"), target.ids)
        assertEquals(QueueContextType.PLAYLIST, target.context.type)
    }

    @Test
    fun anyFocusFallsThroughToPlaylist() {
        val target = resolve("Road Mix", SearchFocus.ANY)!!
        assertEquals(QueueContextType.PLAYLIST, target.context.type)
    }

    @Test
    fun noMatchResolvesToNothing() {
        assertNull(resolve("zzzz qqqq", SearchFocus.SONG))
        assertNull(resolve("", SearchFocus.ANY))
    }

    @Test
    fun focusParsingHandlesPlatformAndPlainForms() {
        assertEquals(SearchFocus.SONG, PlayFromSearch.parseFocus("vnd.android.cursor.item/audio"))
        assertEquals(SearchFocus.ALBUM, PlayFromSearch.parseFocus("vnd.android.cursor.dir/albums"))
        assertEquals(SearchFocus.ARTIST, PlayFromSearch.parseFocus("artist"))
        assertEquals(SearchFocus.PLAYLIST, PlayFromSearch.parseFocus("playlist"))
        assertEquals(SearchFocus.ANY, PlayFromSearch.parseFocus(null))
    }
}

/** The gadget command path is gone: no remote-command receiver in the
 *  manifest, and no gadget command sources left in the tree. */
class NoGadgetCodeTest {
    @Test
    fun noGadgetCommandCodeRemains() {
        val root = listOf(File("src/main"), File("app/src/main")).first { it.exists() }
        val manifest = File(root, "AndroidManifest.xml").readText()
        assertTrue("RemoteCommandActivity still in manifest", !manifest.contains("RemoteCommandActivity"))
        assertTrue("gadget command action still in manifest", !manifest.contains("music_player.remote.COMMAND"))
        assertTrue("gadget permission still in manifest", !manifest.contains("REMOTE_COMMAND"))
        val offenders = root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val text = file.readText()
                text.contains("RemoteCommandActivity") || text.contains("CommandExecutor") ||
                    text.contains("ResultDocs") || text.contains("musegadget")
            }
            .map { it.path }
            .toList()
        assertTrue("gadget code remains: $offenders", offenders.isEmpty())
        assertTrue(
            "play-from-search activity missing from manifest",
            manifest.contains("PlayFromSearchActivity")
        )
    }
}
