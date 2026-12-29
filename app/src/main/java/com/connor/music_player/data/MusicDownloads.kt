package com.connor.music_player.data

import android.content.Context
import com.connor.music_player.tags.ReplayGainTags
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Music server contract: the bearer-token app API. The catalog is the
 * server's manifest (identity is relPath); audio streams with Range
 * support; album art comes per track path (the track's folder cover,
 * or its embedded art).
 */
class MusicServerClient(private val baseUrl: String, private val token: String) {
    private fun get(path: String): HttpURLConnection {
        val c = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        c.setRequestProperty("Authorization", "Bearer $token")
        c.connectTimeout = 15000; c.readTimeout = 60000
        return c
    }
    fun ping(): String {
        val c = get("/api/app/ping")
        if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}: " + c.errorStream?.bufferedReader()?.readText().orEmpty())
        return c.inputStream.bufferedReader().readText()
    }
    fun manifest(): List<ManifestTrack> {
        val c = get("/api/app/manifest")
        if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}: " + c.errorStream?.bufferedReader()?.readText().orEmpty())
        val root = JSONObject(c.inputStream.bufferedReader().readText())
        val arr = root.getJSONArray("tracks")
        return (0 until arr.length()).map { i ->
            val t = arr.getJSONObject(i)
            val v = if (t.isNull("variant")) null else t.getJSONObject("variant").let {
                Variant(it.getString("relPath"), it.getLong("sizeBytes"), it.getLong("mtimeMs"))
            }
            ManifestTrack(
                relPath = t.getString("relPath"),
                sizeBytes = t.getLong("sizeBytes"),
                mtimeMs = t.getLong("mtimeMs"),
                variant = v,
                album = t.optString("album").orEmpty(),
                title = t.optString("title").orEmpty(),
                artist = t.optString("artist").orEmpty(),
                albumArtist = t.optString("albumArtist").orEmpty(),
                genre = t.optStringOrNull("genre"),
                trackNumber = t.optIntOrNull("trackNumber"),
                discNumber = t.optIntOrNull("discNumber"),
                durationMs = t.optLong("durationMs"),
                replayGain = ReplayGainTags(
                    trackGainDb = t.optFloatOrNull("rgTrackGain"),
                    albumGainDb = t.optFloatOrNull("rgAlbumGain"),
                    trackPeak = t.optFloatOrNull("rgTrackPeak"),
                    albumPeak = t.optFloatOrNull("rgAlbumPeak")
                )
            )
        }
    }
    /**
     * Stream one track to a local file. [variant] fetches the manifest's
     * declared low-storage variant instead of the original.
     *
     * The bytes land in a .part file and are renamed into place only
     * when complete, so a partial file is never played. A partial left
     * by an earlier attempt is resumed with a Range request when the
     * server answers 206, and restarted when it answers 200 instead.
     * [onProgress] reports (bytesDone, totalBytes) as bytes land.
     * When [shouldContinue] turns false (pause, cancel, or the
     * connection going metered) the transfer stops with
     * [DownloadAbortedException] and the partial stays for a resume.
     */
    fun download(
        relPath: String, variant: Boolean, dest: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
        shouldContinue: () -> Boolean = { true },
    ) {
        val q = URLEncoder.encode(relPath, "UTF-8")
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        var offset = if (part.isFile) part.length() else 0L
        val c = get("/api/app/audio?path=$q" + if (variant) "&variant=1" else "")
        if (offset > 0) c.setRequestProperty("Range", "bytes=$offset-")
        val code = c.responseCode
        if (code !in 200..299) error("HTTP $code")
        if (offset > 0 && code != 206) offset = 0L
        val total = if (c.contentLengthLong >= 0) {
            offset + c.contentLengthLong
        } else -1L
        onProgress(offset, total)
        c.inputStream.use { input ->
            java.io.FileOutputStream(part, offset > 0).use { out ->
                val buffer = ByteArray(64 * 1024)
                var done = offset
                while (true) {
                    if (!shouldContinue()) throw DownloadAbortedException()
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    done += read
                    onProgress(done, total)
                }
                out.flush()
            }
        }
        if (!shouldContinue()) throw DownloadAbortedException()
        if (!part.renameTo(dest)) { part.copyTo(dest, overwrite = true); part.delete() }
    }
    /** Fetch a track's album art into the app-private art cache. */
    fun art(relPath: String, dest: File): Boolean {
        val q = URLEncoder.encode(relPath, "UTF-8")
        val c = get("/api/app/art?path=$q")
        if (c.responseCode !in 200..299) return false
        return try {
            c.inputStream.use { input -> dest.outputStream().use { input.copyTo(it) } }
            dest.length() > 0
        } catch (_: Exception) {
            dest.delete()
            false
        }
    }
}

enum class TrackBadge { DOWNLOADED, CACHED, DOWNLOADING, NOT_DOWNLOADED }

/** A download stopped on purpose (pause, cancel, or the connection
 *  going metered). The .part file stays on disk for a later resume;
 *  this is not a failure and carries no error text. */
class DownloadAbortedException : Exception("download aborted")
/** Whether a track row shows the downloaded marker: only for a
 *  downloaded track, and never when Download everything is on
 *  (every track is downloaded or will be, so the marker carries
 *  no information). */
fun downloadedMarkerVisible(badge: TrackBadge, downloadEverything: Boolean): Boolean =
    badge == TrackBadge.DOWNLOADED && !downloadEverything

/**
 * App-private storage for track audio: files/download/<relPath> holds
 * downloads (the relPath mirrored as real subdirectories), files/
 * stream-cache/<relPath> the rolling stream cache. Both key on
 * relPath; nothing on device can collide, and a delete clears whole
 * directories.
 *
 * A library can span a second location: with the Download to SD card
 * toggle on and a removable card mounted, new downloads land in the
 * app's downloads folder on the card ([DownloadLocation]); with the
 * toggle off or no card present they land in downloadsDir as before.
 * Everything that reads covers both locations ([storedFileFor],
 * [badge], [localDownloads], [deleteLocal], [deleteAll]), so a track
 * is found and removed wherever it sits and existing downloads never
 * orphan when the toggle flips. The stream cache stays internal.
 */
class DownloadStore(
    context: Context,
    /** Where new downloads write: on when the Settings toggle is on.
     *  Read per download, so a flip takes effect in the running
     *  process. */
    private val sdCardDownloads: () -> Boolean = { false },
    /** The app's files dir on the removable card, resolved live so a
     *  card inserted or removed mid-session is honored at once. */
    private val cardRoot: () -> File? = { DownloadLocation.cardRoot(context) },
) {
    val downloadsDir = File(context.filesDir, "downloads").apply { mkdirs() }
    val cacheDir = File(context.filesDir, "stream-cache").apply { mkdirs() }

    /** The downloads dir on a removable SD card, when one is mounted.
     *  Resolved regardless of the toggle: reads must find card copies
     *  written while it was on. */
    val cardDownloadsDir: File? get() = cardRoot()?.let { File(it, "downloads") }

    /** Every dir downloads may live in: internal first (its copy wins
     *  when both hold one), then the card. */
    fun downloadDirs(): List<File> = listOfNotNull(downloadsDir, cardDownloadsDir)

    fun fileFor(relPath: String) = File(downloadsDir, relPath)
    fun cacheFileFor(relPath: String) = File(cacheDir, relPath)

    /** Where a new download for [relPath] writes: the card when the
     *  toggle is on and a card is mounted, else internal storage. */
    fun downloadDest(relPath: String): File =
        File(DownloadLocation.choose(sdCardDownloads(), cardDownloadsDir, downloadsDir), relPath)

    /** The stored download for [relPath], whichever location holds it
     *  (the internal copy wins when both exist). Null when nowhere. */
    fun storedFileFor(relPath: String): File? =
        downloadDirs().map { File(it, relPath) }.firstOrNull { it.isFile }

    fun badge(relPath: String, downloading: Set<String>): TrackBadge = when {
        relPath in downloading -> TrackBadge.DOWNLOADING
        storedFileFor(relPath) != null -> TrackBadge.DOWNLOADED
        cacheFileFor(relPath).exists() -> TrackBadge.CACHED
        else -> TrackBadge.NOT_DOWNLOADED
    }
    /** Offline queue: skip tracks neither downloaded nor cached. */
    fun playableOffline(relPaths: List<String>) =
        relPaths.filter {
            downloadDirs().any { dir -> File(dir, it).isFile } ||
                cacheFileFor(it).exists()
        }

    /** Everything stored locally, by relPath: the planner's view of
     *  what this phone holds. Card copies are included; when one
     *  relpath exists in both locations the internal copy wins. */
    fun localDownloads(): Map<String, LocalDownload> {
        val out = mutableMapOf<String, LocalDownload>()
        for (root in downloadDirs().map { it to true } + listOf(cacheDir to false)) {
            root.first.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.forEach { f ->
                val rel = f.relativeTo(root.first).path
                if (!out.containsKey(rel)) {
                    out[rel] = LocalDownload(
                        relPath = rel,
                        sizeBytes = f.length(),
                        mtimeMs = f.lastModified(),
                        isVariant = false
                    )
                }
            }
        }
        return out
    }

    /** Remove one stored track (download or cache copy) from every
     *  location and prune the empty parent directories it leaves
     *  behind. */
    fun deleteLocal(relPath: String) {
        for (dir in downloadDirs() + cacheDir) {
            var f = File(dir, relPath)
            if (f.delete()) {
                var parent = f.parentFile
                while (parent != null && parent != dir && parent.list()?.isEmpty() == true) {
                    parent.delete(); parent = parent.parentFile
                }
            }
            // A planned delete may only exist as a cache copy.
            f = File(dir, relPath)
            if (f.name.endsWith(".part")) f.delete()
        }
    }

    /** Bytes of finished downloads across every location, for the
     *  Settings footprint line and the delete-all confirmation. */
    fun downloadedBytes(): Long =
        downloadDirs().sumOf { dir ->
            dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }
                .sumOf { it.length() }
        }

    fun evictCache(limitBytes: Long) {
        val entries = cacheDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.map {
            Triple(it.relativeTo(cacheDir).path, it.length(), it.lastModified())
        }.toList()
        DownloadPlanner.cacheEvictions(entries, limitBytes).forEach { File(cacheDir, it).delete() }
    }
    fun deleteAll() {
        downloadsDir.deleteRecursively()
        cacheDir.deleteRecursively()
        cardDownloadsDir?.deleteRecursively()
    }
    fun deleteAllCache() { cacheDir.deleteRecursively(); cacheDir.mkdirs() }
}

/** relPath of the track an audio URL points at (the `path` query
 *  parameter), or null when the URL is not a server audio URL. The
 *  stream cache keys on it. */
fun audioRelPathFromUrl(urlString: String): String? {
    return try {
        val url = URL(urlString)
        if (!url.path.endsWith("/api/app/audio")) return null
        val params = url.query?.split('&').orEmpty().mapNotNull {
            val i = it.indexOf('=')
            if (i <= 0) null else it.substring(0, i) to it.substring(i + 1)
        }
        params.firstOrNull { it.first == "path" }?.second
            ?.let { URLDecoder.decode(it, "UTF-8") }
    } catch (_: Exception) {
        null
    }
}
