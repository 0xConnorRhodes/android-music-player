package com.connor.music_player.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The download pipeline: plan from the manifest against local storage,
 * remove downloads the plan no longer claims, fetch the rest
 * sequentially under the progress notification (cancelable), and read
 * ReplayGain tags off every finished file into the catalog. Runs
 * whenever the catalog syncs (app open, Settings, the periodic
 * worker), so a toggle flip or a manifest change lands without a
 * restart.
 *
 * Threading rule, enforced here by construction: every part of a
 * download run (planning against local storage, deletes, network
 * fetches, tag reads, and the index writes those reads trigger)
 * runs on Dispatchers.IO, no matter which dispatcher the caller is
 * on. Callers include Compose scopes on the main thread, so the
 * engine itself shifts dispatchers instead of trusting each call
 * site to launch it in the background. Without the shift, one
 * Download everything run blocked the main thread for the whole
 * catalog and the app ignored every tap until it finished.
 */
object DownloadEngine {

    @Volatile private var cancelled = false
    @Volatile private var running = false

    /** The notification's Cancel button lands here. */
    fun cancel() { cancelled = true }

    /**
     * Bring local downloads in line with the manifest and the
     * download settings. Best effort per track: one failed download
     * logs and the rest continue; the next sync retries.
     */
    suspend fun syncDownloads(
        context: Context,
        client: MusicServerClient,
        manifest: List<ManifestTrack>,
        library: LibraryStore,
        settings: SettingsStore,
        downloads: DownloadStore
    ) = withContext(Dispatchers.IO) {
        if (running) return@withContext
        running = true
        cancelled = false
        try {
            val byPath = manifest.associateBy { it.relPath }
            // A stored file whose size matches the manifest's declared
            // variant IS the variant (files store under the track's own
            // relPath either way); the planner re-downloads on any
            // other mismatch.
            val local = downloads.localDownloads().mapValues { (rel, ld) ->
                val v = byPath[rel]?.variant
                if (v != null && ld.sizeBytes == v.sizeBytes) ld.copy(isVariant = true) else ld
            }
            val plan = DownloadPlanner.plan(
                manifest = manifest,
                local = local,
                manual = emptySet(),
                albumPins = emptySet(),
                playlistPins = emptySet(),
                downloadEverything = settings.downloadEverything,
                lowStorage = settings.lowStorage
            )
            android.util.Log.i(
                "MusicDownloads",
                "plan: download=${plan.download.size} delete=${plan.delete.size} " +
                    "everything=${settings.downloadEverything} low=${settings.lowStorage}"
            )
            plan.delete.forEach {
                android.util.Log.i("MusicDownloads", "delete unclaimed: $it")
                downloads.deleteLocal(it)
            }
            if (plan.download.isEmpty()) return@withContext

            cancelled = false
            var retriedAfterEvict = false
            val total = plan.download.size
            for ((i, job) in plan.download.withIndex()) {
                if (cancelled) break
                val (track, useVariant) = job
                DownloadNotification.show(
                    context, i, total, DownloadNotification.cancelIntent(context)
                )
                try {
                    val dest = downloads.fileFor(track.relPath)
                    client.download(track.relPath, useVariant, dest)
                    library.applyReplayGainFromFile(track.relPath, dest)
                    android.util.Log.i("MusicDownloads", "downloaded: ${track.relPath}")
                } catch (first: Exception) {
                    // Storage full: evict the stream cache once, retry
                    // the same track; still no room means stop.
                    val action = DownloadPlanner.storageFullAction(
                        downloads.cacheDir.walkTopDown()
                            .filter { it.isFile }.sumOf { it.length() },
                        retriedAfterEvict
                    )
                    when (action) {
                        "evict-cache-retry" -> {
                            retriedAfterEvict = true
                            downloads.evictCache(settings.cacheLimitMb * 1024L * 1024L)
                            try {
                                val dest = downloads.fileFor(track.relPath)
                                client.download(track.relPath, useVariant, dest)
                                library.applyReplayGainFromFile(track.relPath, dest)
                            } catch (e: Exception) {
                                android.util.Log.w("MusicDownloads", "download failed ${track.relPath}", e)
                                break
                            }
                        }
                        else -> {
                            android.util.Log.w("MusicDownloads", "download failed ${track.relPath}", first)
                            break
                        }
                    }
                }
            }
        } finally {
            DownloadNotification.clear(context)
            running = false
            cancelled = false
        }
    }
}
