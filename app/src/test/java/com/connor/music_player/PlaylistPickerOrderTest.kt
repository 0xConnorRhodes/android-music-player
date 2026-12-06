package com.connor.music_player

import com.connor.music_player.data.Playlist
import com.connor.music_player.data.playlistPickerOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Add-to-playlist picker's order: most recently edited first.
 * The "New playlist" row is not part of this list: it is a fixed row
 * the sheet renders below the list, so it is last by construction.
 */
class PlaylistPickerOrderTest {

    private fun p(id: String, name: String, updatedAt: String) =
        Playlist(id = id, name = name, updatedAt = updatedAt)

    @Test
    fun mostRecentlyEditedFirst() {
        val old = p("1", "Old", "2026-11-01T10:00:00Z")
        val mid = p("2", "Mid", "2026-12-01T10:00:00Z")
        val fresh = p("3", "Fresh", "2026-12-06T10:00:00Z")
        assertEquals(
            listOf(fresh, mid, old),
            playlistPickerOrder(listOf(old, fresh, mid))
        )
    }

    @Test
    fun tiesFallBackToNameOrder() {
        val stamp = "2026-12-06T10:00:00Z"
        val beta = p("1", "Beta", stamp)
        val alpha = p("2", "Alpha", stamp)
        val gamma = p("3", "Gamma", stamp)
        assertEquals(
            listOf(alpha, beta, gamma),
            playlistPickerOrder(listOf(gamma, beta, alpha))
        )
    }

    @Test
    fun missingUpdatedAtSortsOldestThenByName() {
        val stamped = p("1", "Stamped", "2025-01-01T00:00:00Z")
        val noStampB = p("2", "Beta", "")
        val noStampA = p("3", "Alpha", "")
        // Even the oldest real stamp beats no stamp at all; the two
        // unstamped playlists order by name among themselves.
        assertEquals(
            listOf(stamped, noStampA, noStampB),
            playlistPickerOrder(listOf(noStampB, stamped, noStampA))
        )
    }

    @Test
    fun sameNameAndStampFallsBackToId() {
        val stamp = "2026-12-06T10:00:00Z"
        val b = p("b-id", "Same", stamp)
        val a = p("a-id", "Same", stamp)
        assertEquals(
            listOf(a, b),
            playlistPickerOrder(listOf(b, a))
        )
    }

    @Test
    fun orderDoesNotDependOnInputOrder() {
        val stamp = "2026-12-06T10:00:00Z"
        val items = listOf(
            p("1", "Beta", stamp),
            p("2", "Alpha", "2026-12-05T10:00:00Z"),
            p("3", "Alpha", stamp),
            p("4", "Beta", "")
        )
        assertEquals(
            playlistPickerOrder(items),
            playlistPickerOrder(items.reversed())
        )
        assertEquals(
            playlistPickerOrder(items),
            playlistPickerOrder(items.shuffled(java.util.Random(42)))
        )
    }

    @Test
    fun emptyAndSingletonPassThrough() {
        assertTrue(playlistPickerOrder(emptyList()).isEmpty())
        val one = p("1", "One", "2026-12-06T10:00:00Z")
        assertEquals(listOf(one), playlistPickerOrder(listOf(one)))
    }
}
