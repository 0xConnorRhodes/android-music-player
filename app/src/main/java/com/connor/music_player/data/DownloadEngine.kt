package com.connor.music_player.data

/**
 * The download plan step of a catalog sync: plan from the manifest
 * against local storage, remove downloads the plan no longer claims,
 * and enqueue the rest on the [MusicDownloadQueue]. This returns as
 * soon as the plan is enqueued; the queue downloads in the
 * background, one track at a time, and the sync never waits for it.
 * Manual track, album, and playlist downloads enqueue through the
 * same queue (MusicDownloadQueue.enqueueTrack / enqueue).
 */
object DownloadEngine {

    /**
     * Bring the queue in line with the manifest and the download
     * settings. The planner semantics are unchanged (download
     * everything, pins, low-storage variant, deletions of unclaimed
     * files); only the execution moved, from this call chain to the
     * queue.
     */
    fun syncDownloads(
        manifest: List<ManifestTrack>,
        settings: SettingsStore,
        downloads: DownloadStore,
        queue: MusicDownloadQueue
    ) {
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
            downloadEverything = settings.downloadEverything.value,
            lowStorage = settings.lowStorage
        )
        android.util.Log.i(
            "MusicDownloads",
            "plan: download=${plan.download.size} delete=${plan.delete.size} " +
                "everything=${settings.downloadEverything.value} low=${settings.lowStorage}"
        )
        plan.delete.forEach {
            android.util.Log.i("MusicDownloads", "delete unclaimed: $it")
            queue.forget(it)
            downloads.deleteLocal(it)
        }
        queue.enqueue(plan.download.map { (track, useVariant) ->
            DownloadJob(track, useVariant)
        })
    }
}
