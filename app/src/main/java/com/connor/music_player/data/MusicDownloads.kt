package com.connor.music_player.data

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Manifest client and download/cache storage for the music server contract. */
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
        if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
        val root = JSONObject(c.inputStream.bufferedReader().readText())
        val arr = root.getJSONArray("tracks")
        return (0 until arr.length()).map { i ->
            val t = arr.getJSONObject(i)
            val v = if (t.isNull("variant")) null else t.getJSONObject("variant").let {
                Variant(it.getString("relPath"), it.getLong("sizeBytes"), it.getLong("mtimeMs"))
            }
            ManifestTrack(t.getString("relPath"), t.getLong("sizeBytes"), t.getLong("mtimeMs"), v,
                t.optString("album"))
        }
    }
    fun download(relPath: String, variant: Boolean, dest: File) {
        val q = URLEncoder.encode(relPath, "UTF-8")
        val c = get("/api/app/audio?path=$q" + if (variant) "&variant=1" else "")
        if (c.responseCode !in 200..299) error("HTTP ${c.responseCode}")
        dest.parentFile?.mkdirs()
        val part = File(dest.path + ".part")
        c.inputStream.use { input -> part.outputStream().use { input.copyTo(it) } }
        if (!part.renameTo(dest)) { part.copyTo(dest, overwrite = true); part.delete() }
    }
}

enum class TrackBadge { DOWNLOADED, CACHED, DOWNLOADING, NOT_DOWNLOADED }

class DownloadStore(context: Context) {
    val downloadsDir = File(context.filesDir, "downloads").apply { mkdirs() }
    val cacheDir = File(context.filesDir, "stream-cache").apply { mkdirs() }
    fun fileFor(relPath: String) = File(downloadsDir, relPath.replace('/', '_'))
    fun cacheFileFor(relPath: String) = File(cacheDir, relPath.replace('/', '_'))
    fun badge(relPath: String, downloading: Set<String>): TrackBadge = when {
        relPath in downloading -> TrackBadge.DOWNLOADING
        fileFor(relPath).exists() -> TrackBadge.DOWNLOADED
        cacheFileFor(relPath).exists() -> TrackBadge.CACHED
        else -> TrackBadge.NOT_DOWNLOADED
    }
    /** Offline queue: skip tracks neither downloaded nor cached. */
    fun playableOffline(relPaths: List<String>) =
        relPaths.filter { fileFor(it).exists() || cacheFileFor(it).exists() }
    fun evictCache(limitBytes: Long) {
        val entries = cacheDir.listFiles().orEmpty().map {
            Triple(it.name, it.length(), it.lastModified())
        }
        DownloadPlanner.cacheEvictions(entries, limitBytes).forEach { File(cacheDir, it).delete() }
    }
    fun deleteAll() { downloadsDir.deleteRecursively(); cacheDir.deleteRecursively() }
}

object DownloadNotification {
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
}
