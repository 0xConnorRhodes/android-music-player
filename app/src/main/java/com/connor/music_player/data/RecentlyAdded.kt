package com.connor.music_player.data

/**
 * Recently Added: the dynamic playlist of the 50 most recently added
 * tracks. Pure logic (no Android, no JSON) so unit tests pin it
 * without a screen.
 *
 * A track's "added" time is its firstSeen stamp: the first scan that
 * saw its relPath. File mtime is NOT the signal (sync tools preserve
 * original file times, and re-tagging an old song bumps its mtime).
 * The map is seeded from mtime on the very first run only, so the
 * initial list is ordered sensibly; after that, stamps only come
 * from scans. A track that leaves the library is dropped from the
 * map, so a removed-then-re-added song counts as newly added, and a
 * renamed or moved file (a new relPath) looks new, matching how
 * relPath is a track's identity everywhere in this app.
 */
object RecentlyAdded {
    const val PLAYLIST_ID = "recently-added"
    const val PLAYLIST_NAME = "Recently Added"
    const val DYNAMIC = "recentlyAdded"
    const val LIMIT = 50

    fun isReserved(playlistId: String): Boolean = playlistId == PLAYLIST_ID
    fun isDynamic(playlist: Playlist): Boolean =
        playlist.id == PLAYLIST_ID || playlist.dynamic == DYNAMIC

    /**
     * Merge one scan into the firstSeen map. [existing] null means the
     * first run ever: seed from each track's mtimeMs (falling back to
     * [nowMs] when a file reports no mtime). Otherwise a track keeps
     * its stamp, a new track gets [nowMs], and tracks absent from
     * [tracks] are dropped.
     */
    fun mergeFirstSeen(
        existing: Map<String, Long>?,
        tracks: List<Track>,
        nowMs: Long
    ): Map<String, Long> {
        if (existing == null) {
            return tracks.associate { it.relPath to (it.mtimeMs.takeIf { m -> m > 0 } ?: nowMs) }
        }
        return tracks.associate { it.relPath to (existing[it.relPath] ?: nowMs) }
    }

    /**
     * The playlist membership: relPaths ordered by firstSeen
     * descending, mtimeMs descending as the tiebreak, relPath as a
     * final deterministic tiebreak, capped at [LIMIT].
     */
    fun trackIds(firstSeen: Map<String, Long>, tracks: List<Track>, limit: Int = LIMIT): List<String> =
        tracks
            .sortedWith(
                compareByDescending<Track> { firstSeen[it.relPath] ?: 0L }
                    .thenByDescending { it.mtimeMs }
                    .thenBy { it.relPath }
            )
            .take(limit)
            .map { it.relPath }
}
