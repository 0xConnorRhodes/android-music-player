package com.connor.music_player.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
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
    /** Stream one track to a local file. [variant] fetches the manifest's
     *  declared low-storage variant instead of the original. */
    fun download(relPath: String, variant: Boolean, dest: File) {
        val q = URLEncoder.encode(relPath, "UTF-8")
        val c = get("/api/app/audio?path=$q" + if (variant) "&variant=1" else "")
        if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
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
 */
class DownloadStore(context: Context) {
    val downloadsDir = File(context.filesDir, "downloads").apply { mkdirs() }
    val cacheDir = File(context.filesDir, "stream-cache").apply { mkdirs() }
    fun fileFor(relPath: String) = File(downloadsDir, relPath)
    fun cacheFileFor(relPath: String) = File(cacheDir, relPath)

    fun badge(relPath: String, downloading: Set<String>): TrackBadge = when {
        relPath in downloading -> TrackBadge.DOWNLOADING
        fileFor(relPath).exists() -> TrackBadge.DOWNLOADED
        cacheFileFor(relPath).exists() -> TrackBadge.CACHED
        else -> TrackBadge.NOT_DOWNLOADED
    }
    /** Offline queue: skip tracks neither downloaded nor cached. */
    fun playableOffline(relPaths: List<String>) =
        relPaths.filter { fileFor(it).exists() || cacheFileFor(it).exists() }

    /** Everything stored locally, by relPath: the planner's view of
     *  what this phone holds. */
    fun localDownloads(): Map<String, LocalDownload> {
        val out = mutableMapOf<String, LocalDownload>()
        for (root in listOf(downloadsDir to true, cacheDir to false)) {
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

    /** Remove one stored track (download or cache copy) and prune the
     *  empty parent directories it leaves behind. */
    fun deleteLocal(relPath: String) {
        for (dir in listOf(downloadsDir, cacheDir)) {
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

    fun evictCache(limitBytes: Long) {
        val entries = cacheDir.walkTopDown().filter { it.isFile && !it.name.endsWith(".part") }.map {
            Triple(it.relativeTo(cacheDir).path, it.length(), it.lastModified())
        }.toList()
        DownloadPlanner.cacheEvictions(entries, limitBytes).forEach { File(cacheDir, it).delete() }
    }
    fun deleteAll() { downloadsDir.deleteRecursively(); cacheDir.deleteRecursively() }
    fun deleteAllCache() { cacheDir.deleteRecursively(); cacheDir.mkdirs() }
}

/** The stream cache and the cancel broadcast: the engine listens on
 *  the package-internal action, the notification's Cancel button fires
 *  it. */
class DownloadCancelReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        DownloadEngine.cancel()
    }
}

object DownloadNotification {
    const val ACTION_CANCEL = "com.connor.music_player.action.DOWNLOAD_CANCEL"
    fun show(context: Context, done: Int, total: Int, cancel: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel("downloads", "Downloads",
                NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getBroadcast(context, 7, cancel,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, "downloads")
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading music")
            .setContentText("$done of $total")
            .setProgress(total, done, total == 0)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", pi)
            .setOngoing(true).build()
        nm.notify(7001, n)
    }
    fun clear(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(7001)

    /** The cancel intent wired to [DownloadCancelReceiver]. */
    fun cancelIntent(context: Context): Intent =
        Intent(context, DownloadCancelReceiver::class.java).setAction(ACTION_CANCEL)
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
