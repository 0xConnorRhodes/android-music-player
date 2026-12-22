package com.connor.music_player.media

import com.connor.music_player.data.Album
import com.connor.music_player.data.Playlist
import com.connor.music_player.data.QueueContext
import com.connor.music_player.data.QueueContextType
import com.connor.music_player.data.Track
import com.connor.music_player.ui.FuzzySearch

/** Focus of a media play-from-search request. The Muse app (as the
 *  phone's assistant) sends one of these with its media.play command;
 *  the platform forms are the MediaStore focus content types and the
 *  plain words an assistant may use instead. */
enum class SearchFocus { SONG, ALBUM, ARTIST, PLAYLIST, ANY }

/** One play-from-search request: a text query plus its focus. A text
 *  query is a search, not a catalog ID, so resolution quality is the
 *  app's search quality (FuzzySearch), with exact matches first. */
data class PlayFromSearchRequest(
    val query: String,
    val focus: SearchFocus = SearchFocus.ANY,
    val artist: String = "",
    val album: String = ""
)

/** What a resolved request plays: queue ids, the index to start at,
 *  and the queue context, in the same shape PlayerConnection.playQueue
 *  takes. */
data class PlayTarget(
    val ids: List<String>,
    val startIndex: Int,
    val context: QueueContext
)

object PlayFromSearch {

    /** Map a raw focus extra (a MediaStore content type such as
     *  "vnd.android.cursor.item/audio", or a plain word such as
     *  "artist") to a [SearchFocus]. Unknown or missing means ANY. */
    fun parseFocus(raw: String?): SearchFocus {
        val f = raw?.trim()?.lowercase().orEmpty()
        return when {
            f.isEmpty() -> SearchFocus.ANY
            "playlist" in f -> SearchFocus.PLAYLIST
            "album" in f -> SearchFocus.ALBUM
            "artist" in f -> SearchFocus.ARTIST
            "audio" in f || "song" in f || "track" in f -> SearchFocus.SONG
            else -> SearchFocus.ANY
        }
    }

    /**
     * Resolve [request] against the catalog. Exact (case-insensitive,
     * trimmed) title, album, artist, and playlist matches play
     * immediately; otherwise the best fuzzy match plays. A song plays
     * inside its album context, an album or artist plays its tracks in
     * catalog order, and a playlist plays its tracks that are in the
     * catalog. Null when nothing matches.
     */
    fun resolve(
        request: PlayFromSearchRequest,
        tracks: List<Track>,
        albums: List<Album>,
        artists: List<Pair<String, List<Track>>>,
        playlists: List<Playlist>
    ): PlayTarget? {
        val query = request.query.trim()
        return when (request.focus) {
            SearchFocus.SONG -> songTarget(request, tracks, albums)
            SearchFocus.ALBUM -> albumTarget(request.album.ifBlank { query }, albums)
            SearchFocus.ARTIST -> artistTarget(request.artist.ifBlank { query }, artists)
            SearchFocus.PLAYLIST -> playlistTarget(query, playlists, tracks)
            SearchFocus.ANY ->
                songTarget(request, tracks, albums)
                    ?: albumTarget(query, albums)
                    ?: artistTarget(query, artists)
                    ?: playlistTarget(query, playlists, tracks)
        }
    }

    private fun songTarget(
        request: PlayFromSearchRequest,
        tracks: List<Track>,
        albums: List<Album>
    ): PlayTarget? {
        val query = request.query.trim()
        if (query.isEmpty() && request.album.isBlank() && request.artist.isBlank()) return null
        val scoped = tracks.filter { t ->
            (request.artist.isBlank() || t.artist.equals(request.artist.trim(), ignoreCase = true) ||
                t.albumArtist.equals(request.artist.trim(), ignoreCase = true)) &&
                (request.album.isBlank() || t.album.equals(request.album.trim(), ignoreCase = true))
        }
        val pool = scoped.ifEmpty { tracks }
        val track = pool.firstOrNull { it.title.equals(query, ignoreCase = true) }
            ?: FuzzySearch.rankTracks(pool, query).firstOrNull()
            ?: return null
        val albumTracks = albums.firstOrNull {
            it.name.equals(track.album, ignoreCase = true) &&
                it.artist.equals(track.albumArtist, ignoreCase = true)
        }?.tracks ?: listOf(track)
        val ids = albumTracks.map { it.relPath }
        return PlayTarget(
            ids = ids,
            startIndex = ids.indexOf(track.relPath).coerceAtLeast(0),
            context = QueueContext(
                QueueContextType.ALBUM, track.album,
                track.albumArtist + "|" + track.album
            )
        )
    }

    private fun albumTarget(query: String, albums: List<Album>): PlayTarget? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val album = albums.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: FuzzySearch.rankAlbums(albums, q).firstOrNull()
            ?: return null
        if (album.tracks.isEmpty()) return null
        return PlayTarget(
            ids = album.tracks.map { it.relPath },
            startIndex = 0,
            context = QueueContext(
                QueueContextType.ALBUM, album.name,
                album.artist + "|" + album.name
            )
        )
    }

    private fun artistTarget(
        query: String,
        artists: List<Pair<String, List<Track>>>
    ): PlayTarget? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val artist = artists.firstOrNull { it.first.equals(q, ignoreCase = true) }
            ?: FuzzySearch.rankArtists(artists, q).firstOrNull()
            ?: return null
        if (artist.second.isEmpty()) return null
        return PlayTarget(
            ids = artist.second.map { it.relPath },
            startIndex = 0,
            context = QueueContext(QueueContextType.ARTIST, artist.first, artist.first)
        )
    }

    private fun playlistTarget(
        query: String,
        playlists: List<Playlist>,
        tracks: List<Track>
    ): PlayTarget? {
        val q = query.trim()
        if (q.isEmpty()) return null
        val live = playlists.filter { !it.deleted }
        val playlist = live.firstOrNull { it.name.equals(q, ignoreCase = true) }
            ?: FuzzySearch.rankPlaylists(live, q).firstOrNull()
            ?: return null
        val known = tracks.map { it.relPath }.toSet()
        val ids = playlist.trackIds.filter { it in known }
        if (ids.isEmpty()) return null
        return PlayTarget(
            ids = ids,
            startIndex = 0,
            context = QueueContext(QueueContextType.PLAYLIST, playlist.name, playlist.id)
        )
    }
}
