package com.connor.music_player.ui

import com.connor.music_player.data.Album
import com.connor.music_player.data.Playlist
import com.connor.music_player.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FuzzySearchTest {

    private fun track(
        title: String,
        artist: String = "E2E Artist",
        album: String = "First Album",
        albumArtist: String = artist
    ) = Track(
        relPath = "$albumArtist - $title.mp3",
        title = title,
        artist = artist,
        album = album,
        albumArtist = albumArtist
    )

    // --- normalization -------------------------------------------------

    @Test
    fun `normalize strips punctuation and spaces and lowercases`() {
        assertEquals("kda", FuzzySearch.normalize("K/DA"))
        assertEquals("thebeatles", FuzzySearch.normalize("The Beatles!"))
        assertEquals("popstars", FuzzySearch.normalize("POP/STARS"))
        assertEquals("a1b2", FuzzySearch.normalize("A-1 B_2"))
        assertEquals("", FuzzySearch.normalize(" .-/ "))
    }

    // --- scoring -------------------------------------------------------

    @Test
    fun `query without punctuation finds punctuated catalog text`() {
        val s = FuzzySearch.score("K/DA", "kda")
        assertNotNull(s)
        assertTrue(s!! > 0)
    }

    @Test
    fun `punctuated query also finds punctuated catalog text`() {
        assertNotNull(FuzzySearch.score("K/DA", "k/da"))
    }

    @Test
    fun `no match scores null`() {
        assertNull(FuzzySearch.score("K/DA", "xyz"))
        assertNull(FuzzySearch.score("", "kda"))
    }

    @Test
    fun `out-of-order subsequence still matches but scores lower than exact`() {
        val exact = FuzzySearch.score("Alpha Tone", "alpha tone")!!
        val scattered = FuzzySearch.score("Alpha Tone", "atn") // letters spread through the title
        assertNotNull(scattered)
        assertTrue(exact > scattered!!)
    }

    // --- ranking -------------------------------------------------------

    @Test
    fun `songs rank by best of title artist album`() {
        val tracks = listOf(
            track("Delta Tone"),                                  // no match at all
            track("Beta Tone", artist = "Gamma artist"),          // artist-field match only
            track("Gamma")                                        // exact full-title match
        )
        val ranked = FuzzySearch.rankTracks(tracks, "gamma")
        // Exact title hit outranks the artist-field hit; the non-matching
        // track is dropped.
        assertEquals(listOf("Gamma", "Beta Tone"), ranked.map { it.title })
    }

    @Test
    fun `song matching any one field is kept`() {
        val tracks = listOf(
            track("Unrelated Title", artist = "Someone", album = "Other Album"),
            track("Quiet Song", artist = "K/DA", album = "ALL OUT", albumArtist = "K/DA")
        )
        val ranked = FuzzySearch.rankTracks(tracks, "kda")
        assertEquals(listOf("Quiet Song"), ranked.map { it.title })
    }

    @Test
    fun `albums artists and playlists rank and filter`() {
        val albums = listOf(
            Album(artist = "E2E Artist", name = "First Album", tracks = emptyList()),
            Album(artist = "K/DA", name = "ALL OUT", tracks = emptyList())
        )
        assertEquals(listOf("ALL OUT"), FuzzySearch.rankAlbums(albums, "kda").map { it.name })

        val artists = listOf("E2E Artist" to emptyList<Track>(), "K/DA" to emptyList<Track>())
        assertEquals(listOf("K/DA"), FuzzySearch.rankArtists(artists, "kda").map { it.first })

        val playlists = listOf(
            Playlist(id = "1", name = "Road trip"),
            Playlist(id = "2", name = "kda deleted", deleted = true),
            Playlist(id = "3", name = "K/DA mix"),
            Playlist(id = "4", name = "kdj something")
        )
        // Deleted playlists never match (the kda-named deleted one is
        // gone); "kdj something" has no 'a' so kda is no subsequence.
        assertEquals(listOf("K/DA mix"), FuzzySearch.rankPlaylists(playlists, "kda").map { it.name })
    }

    @Test
    fun `empty or punctuation-only query matches nothing`() {
        val tracks = listOf(track("Alpha Tone"))
        assertTrue(FuzzySearch.rankTracks(tracks, "!!").isEmpty())
        assertTrue(FuzzySearch.rankTracks(tracks, "").isEmpty())
    }
}
