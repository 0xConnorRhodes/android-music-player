package com.connor.music_player

import com.connor.music_player.data.playQueueForTap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The playlist-detail row tap -> play-queue mapping (playQueueForTap,
 * pure logic in Models.kt). The Recently Added case is the point of
 * the fix: its rows carry relPath ids like every playlist's, and a
 * tap must queue the list in its shown order starting at the tapped
 * track.
 */
class PlaylistTapPlayTest {

    private val recentIds = listOf(
        "Fixture Artist/Fixture Album/01 Fixture Song A.flac",
        "Fixture Artist/Fixture Album/05 Fixture Song B.flac",
        "Fixture Artist/Fixture Album/06 Fixture Song C.flac"
    )

    @Test
    fun recentlyAddedTapStartsAtTappedTrackWithShownOrder() {
        val result = playQueueForTap(recentIds, recentIds[1], recentIds.toSet())
        assertEquals(recentIds to 1, result)
    }

    @Test
    fun firstRowTapStartsAtZero() {
        val result = playQueueForTap(recentIds, recentIds[0], recentIds.toSet())
        assertEquals(recentIds to 0, result)
    }

    @Test
    fun unresolvableIdsDropOutAndIndexAdjusts() {
        val resolvable = setOf(recentIds[0], recentIds[2])
        val result = playQueueForTap(recentIds, recentIds[2], resolvable)
        assertEquals(listOf(recentIds[0], recentIds[2]) to 1, result)
    }

    @Test
    fun unresolvableTapPlaysNothing() {
        assertNull(playQueueForTap(recentIds, recentIds[1], setOf(recentIds[0])))
    }

    @Test
    fun emptyPlaylistPlaysNothing() {
        assertNull(playQueueForTap(emptyList(), "x", emptySet()))
    }
}
