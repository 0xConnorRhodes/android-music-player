package com.connor.music_player.data

import com.connor.music_player.tags.ReplayGainTags
import org.json.JSONArray
import org.json.JSONObject

/**
 * One indexed audio file. [relPath] is the path relative to the music
 * root, '/'-separated; it is the track's identity everywhere (queue,
 * playlists, catalog docs, commands).
 */
data class Track(
    val relPath: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumArtist: String,
    val genre: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val durationMs: Long = 0,
    val sizeBytes: Long = 0,
    val mtimeMs: Long = 0,
    /** App-private cached embedded art, or the album folder's cover file. */
    val artworkPath: String? = null,
    val replayGain: ReplayGainTags = ReplayGainTags(),
    /** Per-track Replay gain adjustment in dB, set from the now-playing
     *  menu. Deliberate user intent for exactly this track; applies on
     *  top of the ReplayGain leveling. 0 = no adjustment. */
    val gainAdjustDb: Float = 0f
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("relPath", relPath)
        put("title", title)
        put("artist", artist)
        put("album", album)
        put("albumArtist", albumArtist)
        put("genre", genre ?: JSONObject.NULL)
        put("trackNumber", trackNumber ?: JSONObject.NULL)
        put("discNumber", discNumber ?: JSONObject.NULL)
        put("durationMs", durationMs)
        put("sizeBytes", sizeBytes)
        put("mtimeMs", mtimeMs)
        put("artworkPath", artworkPath ?: JSONObject.NULL)
        put("rgTrackGain", replayGain.trackGainDb?.toDouble() ?: JSONObject.NULL)
        put("rgAlbumGain", replayGain.albumGainDb?.toDouble() ?: JSONObject.NULL)
        put("rgTrackPeak", replayGain.trackPeak?.toDouble() ?: JSONObject.NULL)
        put("rgAlbumPeak", replayGain.albumPeak?.toDouble() ?: JSONObject.NULL)
        put("gainAdjustDb", gainAdjustDb.toDouble())
    }

    companion object {
        fun fromJson(o: JSONObject): Track = Track(
            relPath = o.getString("relPath"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            album = o.optString("album"),
            albumArtist = o.optString("albumArtist"),
            genre = o.optStringOrNull("genre"),
            trackNumber = o.optIntOrNull("trackNumber"),
            discNumber = o.optIntOrNull("discNumber"),
            durationMs = o.optLong("durationMs"),
            sizeBytes = o.optLong("sizeBytes"),
            mtimeMs = o.optLong("mtimeMs"),
            artworkPath = o.optStringOrNull("artworkPath"),
            replayGain = ReplayGainTags(
                trackGainDb = o.optFloatOrNull("rgTrackGain"),
                albumGainDb = o.optFloatOrNull("rgAlbumGain"),
                trackPeak = o.optFloatOrNull("rgTrackPeak"),
                albumPeak = o.optFloatOrNull("rgAlbumPeak")
            ),
            gainAdjustDb = o.optDouble("gainAdjustDb", 0.0).toFloat()
        )
    }
}

/** An album as the UI groups it: same albumArtist + album name. */
data class Album(
    val artist: String,
    val name: String,
    val tracks: List<Track>
) {
    val artworkPath: String? get() = tracks.firstOrNull { it.artworkPath != null }?.artworkPath
}

/** A playlist. [id] is a UUID (or the reserved Recently Added id);
 *  [trackIds] are track relPaths, in order. [dynamic] marks a
 *  machine-maintained playlist (Recently Added); null for user ones. */
data class Playlist(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val updatedAt: String = "",
    val deleted: Boolean = false,
    val dynamic: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("name", name)
        put("trackIds", JSONArray(trackIds))
        put("updatedAt", updatedAt)
        put("deleted", deleted)
        put("dynamic", dynamic ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(o: JSONObject): Playlist {
            val ids = o.optJSONArray("trackIds") ?: JSONArray()
            return Playlist(
                id = o.getString("id"),
                name = o.optString("name"),
                trackIds = List(ids.length()) { ids.optString(it) },
                updatedAt = o.optString("updatedAt"),
                deleted = o.optBoolean("deleted"),
                dynamic = o.optStringOrNull("dynamic")
            )
        }
    }
}

/** Where a queue came from; drives the Up Next label and ReplayGain SMART. */
enum class QueueContextType { PLAYLIST, ALBUM, ARTIST, ALL_TRACKS, SEARCH }

data class QueueContext(
    val type: QueueContextType,
    val label: String,
    /** Playlist id or album key, when the context has one. */
    val ref: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("type", type.name)
        put("label", label)
        put("ref", ref ?: JSONObject.NULL)
    }

    companion object {
        fun fromJson(o: JSONObject): QueueContext = QueueContext(
            type = runCatching { QueueContextType.valueOf(o.getString("type")) }
                .getOrDefault(QueueContextType.ALL_TRACKS),
            label = o.optString("label"),
            ref = o.optStringOrNull("ref")
        )
    }
}

/** A delete-from-library request this device has filed that the
 *  server has not finished: the track stays hidden until the executor
 *  reports done (and the file leaves the phone) or error (the track
 *  comes back). Persisted by LibraryStore so a restart mid-delete
 *  keeps the track hidden and the request reconcilable. */
data class PendingDelete(
    val requestId: String,
    val relPath: String,
    val title: String,
    val artist: String,
    val album: String
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("requestId", requestId)
        put("relPath", relPath)
        put("title", title)
        put("artist", artist)
        put("album", album)
    }

    companion object {
        fun fromJson(o: JSONObject): PendingDelete = PendingDelete(
            requestId = o.getString("requestId"),
            relPath = o.getString("relPath"),
            title = o.optString("title"),
            artist = o.optString("artist"),
            album = o.optString("album")
        )
    }
}

fun JSONObject.optStringOrNull(key: String): String? =
    if (isNull(key)) null else optString(key).ifEmpty { null }

fun JSONObject.optIntOrNull(key: String): Int? =
    if (isNull(key)) null else optInt(key)

fun JSONObject.optFloatOrNull(key: String): Float? =
    if (isNull(key)) null else optDouble(key).toFloat()

/** ISO-8601 UTC timestamp for sync documents. Built from
 *  java.util.Date: java.time is API 26+ and this app runs on
 *  API 24 with no core library desugaring, so a java.time call
 *  throws NoClassDefFoundError there. The delete-from-library
 *  path stamps its request doc and every playlist edit through
 *  this function, which is why deleting a song crashed the app
 *  on API 24 and 25 devices. */
fun nowIso(): String {
    val fmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
    fmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
    return fmt.format(java.util.Date())
}

/**
 * The play queue for tapping one row of a playlist detail: the
 * playlist's ids that resolve against the library ([resolvable]),
 * in shown order, paired with the tapped id's index in that queue.
 * Null when the tapped id does not resolve: nothing to start, and
 * the caller leaves playback alone. Pure, so unit tests pin the
 * mapping the detail screen's rows use.
 */
fun playQueueForTap(
    trackIds: List<String>,
    tappedId: String,
    resolvable: Set<String>
): Pair<List<String>, Int>? {
    val ids = trackIds.filter { it in resolvable }
    val index = ids.indexOf(tappedId)
    return if (index >= 0) ids to index else null
}

/**
 * The Add-to-playlist picker's order: most recently edited first, so
 * the playlist Connor just added to (or renamed, or created) is at
 * the top when the sheet opens again. [Playlist.updatedAt] is an
 * ISO-8601 UTC string, so string order is chronological order (the
 * same comparison the sync reconcile uses); an empty updatedAt (a
 * playlist that predates the field) sorts as oldest. Ties, two empty
 * stamps included, fall back to name order, then id, so the order is
 * total and never depends on the input order. Pure, so unit tests
 * pin it.
 */
fun playlistPickerOrder(playlists: List<Playlist>): List<Playlist> =
    playlists.sortedWith(
        compareByDescending<Playlist> { it.updatedAt }
            .thenBy { it.name.lowercase() }
            .thenBy { it.name }
            .thenBy { it.id }
    )
