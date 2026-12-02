package com.connor.music_player

import com.connor.music_player.data.RecentlyAdded
import com.connor.music_player.data.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Recently Added pure logic: the firstSeen merge and the top-50
 *  ordering. No Android, no Robolectric: RecentlyAdded is pure. */
class RecentlyAddedTest {

    private fun track(rel: String, mtime: Long = 0) = Track(
        relPath = rel, title = rel, artist = "A", album = "B", albumArtist = "A",
        mtimeMs = mtime
    )

    @Test
    fun firstRunSeedsFromMtime() {
        val merged = RecentlyAdded.mergeFirstSeen(
            null,
            listOf(track("a.mp3", mtime = 100), track("b.mp3", mtime = 200), track("c.mp3", mtime = 0)),
            nowMs = 999
        )
        assertEquals(100L, merged["a.mp3"])
        assertEquals(200L, merged["b.mp3"])
        // A file with no mtime falls back to now, not to 0 (epoch).
        assertEquals(999L, merged["c.mp3"])
    }

    @Test
    fun newTrackStampedExistingUntouched() {
        val existing = mapOf("a.mp3" to 100L, "b.mp3" to 200L)
        val merged = RecentlyAdded.mergeFirstSeen(
            existing,
            listOf(track("a.mp3", mtime = 5555), track("b.mp3"), track("c.mp3")),
            nowMs = 300
        )
        // Re-tagging a (mtime jumped) does NOT move its stamp.
        assertEquals(100L, merged["a.mp3"])
        assertEquals(200L, merged["b.mp3"])
        assertEquals(300L, merged["c.mp3"])
    }

    @Test
    fun removedTrackDroppedSoReAddCountsAsNew() {
        val existing = mapOf("a.mp3" to 100L, "gone.mp3" to 50L)
        val merged = RecentlyAdded.mergeFirstSeen(existing, listOf(track("a.mp3")), nowMs = 300)
        assertEquals(mapOf("a.mp3" to 100L), merged)
        // Re-added later: not in the map, so it is stamped fresh.
        val reAdded = RecentlyAdded.mergeFirstSeen(
            merged, listOf(track("a.mp3"), track("gone.mp3")), nowMs = 400
        )
        assertEquals(400L, reAdded["gone.mp3"])
    }

    @Test
    fun orderingByFirstSeenDescThenMtimeDesc() {
        val tracks = listOf(
            track("old.mp3", mtime = 9000),
            track("tie-low.mp3", mtime = 100),
            track("tie-high.mp3", mtime = 200),
            track("new.mp3", mtime = 1)
        )
        val firstSeen = mapOf(
            "old.mp3" to 10L, "tie-low.mp3" to 50L, "tie-high.mp3" to 50L, "new.mp3" to 99L
        )
        assertEquals(
            listOf("new.mp3", "tie-high.mp3", "tie-low.mp3", "old.mp3"),
            RecentlyAdded.trackIds(firstSeen, tracks)
        )
    }

    @Test
    fun capAt50MostRecent() {
        val tracks = (1..60).map { track("t%02d.mp3".format(it)) }
        val firstSeen = tracks.associate { it.relPath to it.relPath.removePrefix("t").removeSuffix(".mp3").toLong() }
        val ids = RecentlyAdded.trackIds(firstSeen, tracks)
        assertEquals(50, ids.size)
        assertEquals("t60.mp3", ids.first())
        assertEquals("t11.mp3", ids.last())
        assertFalse(ids.contains("t10.mp3"))
    }

    @Test
    fun reservedIdentity() {
        assertEquals("recently-added", RecentlyAdded.PLAYLIST_ID)
        assertEquals("Recently Added", RecentlyAdded.PLAYLIST_NAME)
        assertTrue(RecentlyAdded.isReserved("recently-added"))
        assertFalse(RecentlyAdded.isReserved("some-uuid"))
    }
}
