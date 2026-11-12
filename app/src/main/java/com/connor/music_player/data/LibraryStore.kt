package com.connor.music_player.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest

/** Result of one scan, for the catalog publisher. */
data class ScanResult(
    val tracks: List<Track>,
    val removedPaths: List<String>,
    val changedPaths: List<String>
)

/**
 * The music library index: scans the synced music folder (and nothing
 * else - MediaStore is never touched), reads embedded tags, and keeps
 * the index in a JSON file so unchanged files are not re-parsed.
 *
 * Tag precedence: embedded tags are the index (they are near-universal
 * in this library). The album artist falls back to the artist, the
 * artist to the top folder name, the album to its folder name, and the
 * title to the file name - the folder structure is Connor's curation
 * and wins wherever a tag is absent. Track ordering within an album is
 * disc, then tag track number, then file name for the files whose tags
 * carry no number.
 */
class LibraryStore(private val context: Context) {

    private val _tracks = MutableStateFlow<List<Track>>(emptyList())
    val tracks: StateFlow<List<Track>> = _tracks

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private val indexFile: File get() = File(context.filesDir, "library-index.json")
    private val artDir: File get() = File(context.filesDir, "art").apply { mkdirs() }

    init {
        loadIndex()?.let { _tracks.value = it }
    }

    fun track(relPath: String): Track? = _tracks.value.firstOrNull { it.relPath == relPath }

    fun albums(): List<Album> =
        _tracks.value
            .groupBy { it.albumArtist.lowercase() to it.album.lowercase() }
            .values
            .map { group ->
                val sorted = group.sortedWith(trackOrder)
                Album(
                    artist = sorted.first().albumArtist,
                    name = sorted.first().album,
                    tracks = sorted
                )
            }
            .sortedWith(compareBy({ it.artist.lowercase() }, { it.name.lowercase() }))

    fun artists(): List<Pair<String, List<Track>>> =
        _tracks.value
            .groupBy { it.albumArtist }
            .map { (artist, tracks) -> artist to tracks.sortedWith(trackOrder) }
            .sortedBy { it.first.lowercase() }

    fun albumTracks(artist: String, album: String): List<Track> =
        _tracks.value.filter {
            it.albumArtist.equals(artist, ignoreCase = true) &&
                it.album.equals(album, ignoreCase = true)
        }.sortedWith(trackOrder)

    fun artistTracks(artist: String): List<Track> =
        _tracks.value.filter { it.albumArtist.equals(artist, ignoreCase = true) }
            .sortedWith(compareBy<Track>({ it.album.lowercase() }, { it.discNumber ?: 0 }).then(trackOrder))

    suspend fun scan(rootPath: String): ScanResult = withContext(Dispatchers.IO) {
        _scanning.value = true
        try {
            val root = File(rootPath)
            val previous = _tracks.value.associateBy { it.relPath }
            val found = mutableListOf<File>()
            if (root.isDirectory) {
                root.walkTopDown()
                    .onEnter { dir -> !dir.name.startsWith(".") }
                    .filter { it.isFile && it.extension.lowercase() in AUDIO_EXTENSIONS }
                    .forEach { found.add(it) }
            }
            val coverByDir = mutableMapOf<String, String>()
            val result = mutableListOf<Track>()
            val changed = mutableListOf<String>()
            for (file in found) {
                val rel = file.relativeTo(root).path.replace(File.separatorChar, '/')
                val old = previous[rel]
                if (old != null && old.sizeBytes == file.length() && old.mtimeMs == file.lastModified()) {
                    result.add(old)
                    continue
                }
                changed.add(rel)
                val tags = runCatching { com.connor.music_player.tags.TagReader.read(file) }.getOrNull()
                val parentName = file.parentFile?.name ?: ""
                val artistFolder = rel.split('/').firstOrNull() ?: ""
                val artist = tags?.artist ?: artistFolder
                val albumArtist = tags?.albumArtist ?: artist
                val cover = coverByDir.getOrPut(file.parentFile?.absolutePath ?: "") {
                    findCover(file.parentFile)?.absolutePath ?: ""
                }
                val artworkPath = cover.ifEmpty { null }
                    ?: tags?.artwork?.let { bytes -> cacheArtwork(rel, bytes) }
                result.add(
                    Track(
                        relPath = rel,
                        title = tags?.title ?: file.nameWithoutExtension,
                        artist = artist,
                        album = tags?.album ?: parentName,
                        albumArtist = albumArtist,
                        genre = tags?.genre,
                        trackNumber = tags?.trackNumber,
                        discNumber = tags?.discNumber,
                        durationMs = tags?.durationMs ?: 0,
                        sizeBytes = file.length(),
                        mtimeMs = file.lastModified(),
                        artworkPath = artworkPath,
                        replayGain = tags?.replayGain
                            ?: com.connor.music_player.tags.ReplayGainTags()
                    )
                )
            }
            val removed = previous.keys - result.map { it.relPath }.toSet()
            val sorted = result.sortedWith(
                compareBy<Track>({ it.albumArtist.lowercase() }, { it.album.lowercase() }).then(trackOrder)
            )
            _tracks.value = sorted
            persistIndex(sorted)
            ScanResult(sorted, removed.sorted(), changed)
        } finally {
            _scanning.value = false
        }
    }

    private fun findCover(dir: File?): File? {
        if (dir == null) return null
        val names = listOf("cover.jpg", "cover.png", "cover.jpeg", "Cover.jpg", "Cover.png")
        for (name in names) {
            val f = File(dir, name)
            if (f.isFile) return f
        }
        return dir.listFiles()?.firstOrNull {
            it.isFile && it.name.lowercase() in COVER_NAMES
        }
    }

    private fun cacheArtwork(relPath: String, bytes: ByteArray): String? {
        return try {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest(relPath.toByteArray()).joinToString("") { "%02x".format(it) }
            val out = File(artDir, "$digest.jpg")
            if (!out.exists() || out.length() != bytes.size.toLong()) {
                out.writeBytes(bytes)
            }
            out.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private fun loadIndex(): List<Track>? {
        return try {
            if (!indexFile.isFile) return null
            val arr = JSONArray(indexFile.readText())
            List(arr.length()) { Track.fromJson(arr.getJSONObject(it)) }
        } catch (_: Exception) {
            null
        }
    }

    private fun persistIndex(tracks: List<Track>) {
        try {
            val arr = JSONArray()
            tracks.forEach { arr.put(it.toJson()) }
            indexFile.writeText(arr.toString())
        } catch (_: Exception) {
        }
    }

    companion object {
        private val AUDIO_EXTENSIONS = setOf("flac", "mp3", "m4a", "aac", "ogg", "wav", "aiff", "aif")
        private val COVER_NAMES = setOf("cover.jpg", "cover.png", "cover.jpeg", "folder.jpg", "folder.png")

        /** Disc, then tag track number, then file name (for untagged numbers). */
        val trackOrder: Comparator<Track> =
            compareBy<Track> { it.discNumber ?: 0 }
                .thenBy { it.trackNumber ?: Int.MAX_VALUE }
                .thenBy { it.relPath.substringAfterLast('/').lowercase() }
    }
}
