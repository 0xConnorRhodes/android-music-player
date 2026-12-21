package com.connor.music_player.data

import com.connor.music_player.tags.ReplayGainTags

/** Pure download planning: pins, low-storage variants, library changes. */
data class ManifestTrack(
    val relPath: String, val sizeBytes: Long, val mtimeMs: Long,
    val variant: Variant? = null,
    val album: String = "", val playlists: Set<String> = emptySet(),
    val title: String = "",
    val artist: String = "",
    val albumArtist: String = "",
    val genre: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val durationMs: Long = 0,
    val replayGain: ReplayGainTags = ReplayGainTags(),
) {
    /** True when the manifest carried at least one ReplayGain value. */
    val hasReplayGain: Boolean
        get() = replayGain.hasAny

    /** The catalog entry for this manifest row. [artworkPath] is the
     *  app-private art cache file the sync resolved for the track's
     *  folder (or embedded art). */
    fun toTrack(artworkPath: String?): Track = Track(
        relPath = relPath,
        title = title.ifBlank { relPath.substringAfterLast('/').substringBeforeLast('.') },
        artist = artist.ifBlank { albumArtist.ifBlank { relPath.substringBefore('/').ifBlank { relPath } } },
        album = album.ifBlank { relPath.substringBeforeLast('/').substringAfterLast('/') },
        albumArtist = albumArtist.ifBlank { artist },
        genre = genre,
        trackNumber = trackNumber,
        discNumber = discNumber,
        durationMs = durationMs,
        sizeBytes = sizeBytes,
        mtimeMs = mtimeMs,
        artworkPath = artworkPath,
        replayGain = replayGain
    )
}
data class Variant(val relPath: String, val sizeBytes: Long, val mtimeMs: Long)
data class LocalDownload(val relPath: String, val sizeBytes: Long, val mtimeMs: Long, val isVariant: Boolean)
data class Plan(
    val download: List<Pair<ManifestTrack, Boolean>>, // track to useVariant
    val delete: List<String>,
)

object DownloadPlanner {
    fun plan(
        manifest: List<ManifestTrack>,
        local: Map<String, LocalDownload>,
        manual: Set<String>,
        albumPins: Set<String>,
        playlistPins: Set<String>,
        downloadEverything: Boolean,
        lowStorage: Boolean,
    ): Plan {
        val byPath = manifest.associateBy { it.relPath }
        fun claimed(t: ManifestTrack) =
            downloadEverything || t.relPath in manual ||
            t.album in albumPins || t.playlists.any { it in playlistPins }
        val download = mutableListOf<Pair<ManifestTrack, Boolean>>()
        for (t in manifest) {
            if (!claimed(t)) continue
            val useVariant = lowStorage && t.variant != null
            val want = if (useVariant) t.variant!! else Variant(t.relPath, t.sizeBytes, t.mtimeMs)
            val have = local[t.relPath]
            if (have == null || have.isVariant != useVariant ||
                have.sizeBytes != want.sizeBytes || have.mtimeMs != want.mtimeMs) {
                download += t to useVariant
            }
        }
        val delete = local.keys.filter { path ->
            val t = byPath[path]
            t == null || !claimed(t)
        }
        return Plan(download, delete)
    }

    /** Storage-full order: evict stream cache first, retry once, then stop. */
    fun storageFullAction(cacheBytes: Long, alreadyRetried: Boolean): String = when {
        cacheBytes > 0 && !alreadyRetried -> "evict-cache-retry"
        else -> "stop-report"
    }

    /** LRU eviction for the rolling stream cache; downloads never evicted. */
    fun cacheEvictions(entries: List<Triple<String, Long, Long>>, limitBytes: Long): List<String> {
        var total = entries.sumOf { it.second }
        val out = mutableListOf<String>()
        for (e in entries.sortedBy { it.third }) {
            if (total <= limitBytes) break
            out += e.first; total -= e.second
        }
        return out
    }
}
