package com.connor.music_player.ui

import com.connor.music_player.data.Album
import com.connor.music_player.data.Playlist
import com.connor.music_player.data.Track
import com.github.androidpasswordstore.sublimefuzzy.Fuzzy

/**
 * Fuzzy search over the catalog, backed by sublime-fuzzy for both
 * matching and scoring. The query and the catalog text are normalized
 * before matching - lowercase, punctuation and spaces stripped - so
 * "kda" finds "K/DA" and "thebeatles" finds "The Beatles". Each result
 * section (Songs / Albums / Artists / Playlists) ranks its own
 * candidates by score, best first; equal scores keep catalog order.
 * Songs score against title, artist and album and order by the best of
 * the three (no tiers).
 */
object FuzzySearch {

    /**
     * lowercase; keep letters and digits only, so all punctuation and
     * spaces vanish from both sides of the comparison.
     */
    fun normalize(s: String): String = buildString {
        for (c in s.lowercase()) if (c.isLetterOrDigit()) append(c)
    }

    /** Fuzzy score of query against text, or null when it doesn't match. */
    fun score(text: String, query: String): Int? {
        val q = normalize(query)
        if (q.isEmpty()) return null
        val t = normalize(text)
        if (t.isEmpty()) return null
        // fuzzyMatchSimple is the same subsequence walk without the
        // scoring recursion; a miss there can never become a scored hit,
        // so it is a safe cheap prefilter before fuzzyMatch.
        if (!Fuzzy.fuzzyMatchSimple(q, t)) return null
        val (matched, s) = Fuzzy.fuzzyMatch(q, t)
        return if (matched) s else null
    }

    /** Best score across the candidate's fields, or null when none match. */
    fun bestScore(fields: List<String>, query: String): Int? =
        fields.mapNotNull { score(it, query) }.maxOrNull()

    fun rankTracks(tracks: List<Track>, query: String): List<Track> =
        rank(tracks, query) { listOf(it.title, it.artist, it.album) }

    fun rankAlbums(albums: List<Album>, query: String): List<Album> =
        rank(albums, query) { listOf(it.name, it.artist) }

    /** [artists] is LibraryStore.artists(): name to its tracks. */
    fun rankArtists(artists: List<Pair<String, List<Track>>>, query: String): List<Pair<String, List<Track>>> =
        rank(artists, query) { listOf(it.first) }

    fun rankPlaylists(playlists: List<Playlist>, query: String): List<Playlist> =
        rank(playlists.filter { !it.deleted }, query) { listOf(it.name) }

    /** Stable sort by score, best first; non-matching items are dropped. */
    private inline fun <T> rank(items: List<T>, query: String, fields: (T) -> List<String>): List<T> {
        if (normalize(query).isEmpty()) return emptyList()
        return items.map { it to bestScore(fields(it), query) }
            .filter { it.second != null }
            .sortedByDescending { it.second }
            .map { it.first }
    }
}
