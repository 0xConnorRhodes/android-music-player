package com.connor.music_player

import com.connor.music_player.data.*
import org.junit.Assert.*
import org.junit.Test

class DownloadPlannerTest {
    private fun track(p: String, album: String = "A", variant: Variant? = null) =
        ManifestTrack(p, 100, 1, variant, album)
    private fun plan(m: List<ManifestTrack>, local: Map<String, LocalDownload> = emptyMap(),
        manual: Set<String> = emptySet(), albums: Set<String> = emptySet(),
        playlists: Set<String> = emptySet(), all: Boolean = false, low: Boolean = false) =
        DownloadPlanner.plan(m, local, manual, albums, playlists, all, low)

    @Test fun pinDownloadsFutureAdditions() {
        val p = plan(listOf(track("a/1.flac"), track("b/2.flac", "B")), albums = setOf("A"))
        assertEquals(listOf("a/1.flac"), p.download.map { it.first.relPath })
    }
    @Test fun unpinDeletesUnlessSharedClaim() {
        val local = mapOf("a/1.flac" to LocalDownload("a/1.flac", 100, 1, false))
        assertEquals(listOf("a/1.flac"), plan(listOf(track("a/1.flac")), local).delete)
        assertTrue(plan(listOf(track("a/1.flac")), local, manual = setOf("a/1.flac")).delete.isEmpty())
    }
    @Test fun lowStorageSwapAndVariantAppears() {
        val v = Variant("a/1.opus", 10, 2)
        val local = mapOf("a/1.flac" to LocalDownload("a/1.flac", 100, 1, false))
        val p = plan(listOf(track("a/1.flac", variant = v)), local, manual = setOf("a/1.flac"), low = true)
        assertEquals(listOf(true), p.download.map { it.second })
    }
    @Test fun deleteAndRenameRemoveDownload() {
        val local = mapOf("old.flac" to LocalDownload("old.flac", 100, 1, false))
        val p = plan(listOf(track("new.flac")), local, albums = setOf("A"))
        assertEquals(listOf("old.flac"), p.delete)
        assertEquals(listOf("new.flac"), p.download.map { it.first.relPath })
    }
    @Test fun changedFileReplaces() {
        val local = mapOf("a.flac" to LocalDownload("a.flac", 100, 1, false))
        val changed = ManifestTrack("a.flac", 200, 2)
        assertEquals(1, plan(listOf(changed), local, manual = setOf("a.flac")).download.size)
    }
    @Test fun storageFullOrder() {
        assertEquals("evict-cache-retry", DownloadPlanner.storageFullAction(1000, false))
        assertEquals("stop-report", DownloadPlanner.storageFullAction(1000, true))
        assertEquals("stop-report", DownloadPlanner.storageFullAction(0, false))
    }
    @Test fun cacheLruEviction() {
        val e = listOf(Triple("a", 100L, 1L), Triple("b", 100L, 2L), Triple("c", 100L, 3L))
        assertEquals(listOf("a"), DownloadPlanner.cacheEvictions(e, 200))
    }
}
