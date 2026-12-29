package com.connor.music_player.data

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class DownloadStatus { QUEUED, DOWNLOADING, PAUSED, FAILED }

/**
 * One queued track download. Persisted, so the queue survives app
 * and device restarts. [bytesDone] is the last reported progress;
 * the partial (.part) file's real length is the resume truth.
 */
data class DownloadRecord(
    val relPath: String,
    val title: String,
    val size: Long,
    val useVariant: Boolean = false,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val bytesDone: Long = 0L,
    /** Download now: ignore the Wi-Fi-only wait for this one. */
    val overrideNetwork: Boolean = false,
    val error: String? = null,
) {
    val name: String get() = relPath.substringAfterLast('/')
}

/** A track the planner (or a manual download action) wants fetched. */
data class DownloadJob(val track: ManifestTrack, val useVariant: Boolean)

/**
 * The background download queue, on the Movie Player pattern: the
 * queue owns the work. It runs on its own scope on Dispatchers.IO,
 * one download at a time, and exposes records as a StateFlow the UI
 * observes. Records persist across restarts; a record left
 * DOWNLOADING by a dead process resumes as QUEUED. The queue engine
 * is the only thing that downloads track files: the catalog sync
 * plans and enqueues, and returns without waiting.
 *
 * Preserved from the in-sync engine this replaces: ReplayGain is
 * read off each finished file into the catalog, a failed download
 * evicts the stream cache and retries once before the failure is
 * recorded, one track's failure never stops the queue, and the
 * Wi-Fi-only rule from sess-8ee962e91b8a is the per-record waiting
 * state below (a record waits, it is not dropped).
 */
class MusicDownloadQueue(
    context: Context,
    private val clientProvider: () -> MusicServerClient?,
    private val store: DownloadStore,
    private val library: LibraryStore,
    private val settings: SettingsStore,
    private val networkAllowed: () -> Boolean = { true },
    private val startService: (Context) -> Unit = { DownloadService.start(it) },
) {
    private val appContext = context.applicationContext
    private val prefs = appContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _records = MutableStateFlow(load())
    val records: StateFlow<List<DownloadRecord>> = _records

    /** Called on every queue change so the foreground service can
     *  keep its progress notification current. */
    var onQueueChanged: ((List<DownloadRecord>) -> Unit)? = null

    private var engineJob: Job? = null
    @Volatile private var pauseRequested: String? = null
    @Volatile private var cancelRequested: String? = null

    init {
        // A record left DOWNLOADING by a dead process resumes as queued.
        val reset = _records.value.map {
            if (it.status == DownloadStatus.DOWNLOADING) {
                it.copy(status = DownloadStatus.QUEUED)
            } else it
        }
        if (reset != _records.value) update(reset)
    }

    fun recordFor(relPath: String): DownloadRecord? =
        _records.value.firstOrNull { it.relPath == relPath }

    /** True when [record] is queued but held by the Wi-Fi-only rule. */
    fun waitingForWifi(record: DownloadRecord): Boolean =
        record.status == DownloadStatus.QUEUED &&
            !record.overrideNetwork &&
            !networkAllowed()

    /**
     * Queue tracks for download. A track already on disk, already
     * queued or downloading, or paused by the user is left alone; a
     * failed record is re-queued with its error cleared. Returns at
     * once: the engine works through the queue in the background.
     */
    fun enqueue(jobs: List<DownloadJob>, downloadNow: Boolean = false) {
        if (jobs.isEmpty()) return
        val current = _records.value.toMutableList()
        var changed = false
        for (job in jobs) {
            val track = job.track
            // Already on this device, in either location: never
            // re-download a copy into the other one.
            if (store.storedFileFor(track.relPath) != null) continue
            val wantSize = if (job.useVariant) {
                track.variant?.sizeBytes ?: track.sizeBytes
            } else track.sizeBytes
            val existing = current.firstOrNull { it.relPath == track.relPath }
            when {
                existing == null -> {
                    current += DownloadRecord(
                        relPath = track.relPath,
                        title = track.title.ifBlank { track.relPath.substringAfterLast('/') },
                        size = wantSize,
                        useVariant = job.useVariant,
                        overrideNetwork = downloadNow,
                    )
                    changed = true
                }
                existing.status == DownloadStatus.FAILED -> {
                    val i = current.indexOf(existing)
                    current[i] = existing.copy(
                        status = DownloadStatus.QUEUED,
                        size = wantSize,
                        useVariant = job.useVariant,
                        overrideNetwork = existing.overrideNetwork || downloadNow,
                        error = null,
                    )
                    changed = true
                }
                downloadNow && !existing.overrideNetwork &&
                    existing.status == DownloadStatus.QUEUED -> {
                    val i = current.indexOf(existing)
                    current[i] = existing.copy(overrideNetwork = true)
                    changed = true
                }
            }
        }
        if (changed) update(current)
        kick()
    }

    /** Enqueue one track by hand (track, album, and playlist download
     *  actions all land here, the same path the sync plan uses). */
    fun enqueueTrack(track: ManifestTrack, downloadNow: Boolean = false) =
        enqueue(listOf(DownloadJob(track, settings.lowStorage && track.variant != null)), downloadNow)

    fun pause(relPath: String) {
        val record = recordFor(relPath) ?: return
        if (record.status == DownloadStatus.DOWNLOADING) {
            pauseRequested = relPath
        } else if (record.status == DownloadStatus.QUEUED) {
            update(_records.value.map {
                if (it.relPath == relPath) it.copy(status = DownloadStatus.PAUSED) else it
            })
        }
    }

    fun resume(relPath: String) {
        update(_records.value.map {
            if (it.relPath == relPath) {
                it.copy(status = DownloadStatus.QUEUED, error = null)
            } else it
        })
        kick()
    }

    /** Download now: resume and ignore the Wi-Fi-only wait. */
    fun downloadNow(relPath: String) {
        update(_records.value.map {
            if (it.relPath == relPath) {
                it.copy(
                    status = DownloadStatus.QUEUED,
                    overrideNetwork = true,
                    error = null,
                )
            } else it
        })
        kick()
    }

    /** Delete the partial (.part) file from every download location:
     *  a paused or queued record may predate a toggle flip that moved
     *  new downloads to the other one. */
    private fun deletePartEverywhere(relPath: String) {
        for (dir in store.downloadDirs()) {
            File(dir, relPath + PART_SUFFIX).delete()
        }
    }

    /** Cancel and delete the partial file. */
    fun cancel(relPath: String) {
        val record = recordFor(relPath) ?: return
        if (record.status == DownloadStatus.DOWNLOADING) {
            cancelRequested = relPath
        } else {
            scope.launch {
                deletePartEverywhere(relPath)
                update(_records.value.filterNot { it.relPath == relPath })
            }
        }
    }

    /** Drop a record and its partial without touching the finished
     *  file (the plan no longer claims this track; the sync deletes
     *  the stored file itself). */
    fun forget(relPath: String) {
        val record = recordFor(relPath) ?: return
        if (record.status == DownloadStatus.DOWNLOADING) {
            cancelRequested = relPath
        }
        deletePartEverywhere(relPath)
        update(_records.value.filterNot { it.relPath == relPath })
    }

    /** Start the engine if there is runnable work. Safe to call
     *  often: on enqueue, on network change, on app open. */
    fun kick() {
        if (engineJob?.isActive == true) return
        if (_records.value.none { it.status == DownloadStatus.QUEUED }) return
        startService(appContext)
        engineJob = scope.launch { runEngine() }
    }

    /** True when nothing is queued or downloading. Tests and the
     *  service use this; [awaitIdle] waits for it. */
    fun isIdle(): Boolean = _records.value.none {
        it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING
    }

    /** Wait until the queue drains (or [timeoutMs] passes). */
    suspend fun awaitIdle(timeoutMs: Long = 120_000): Boolean =
        withTimeoutOrNull(timeoutMs) {
            records.first { list ->
                list.none {
                    it.status == DownloadStatus.QUEUED ||
                        it.status == DownloadStatus.DOWNLOADING
                }
            }
            true
        } ?: false

    private suspend fun runEngine() {
        while (true) {
            val next = _records.value.firstOrNull {
                it.status == DownloadStatus.QUEUED && !waitingForWifi(it)
            } ?: return
            downloadOne(next)
        }
    }

    private fun downloadOne(record: DownloadRecord) {
        val client = clientProvider() ?: run {
            fail(record, "Music server is not configured.")
            return
        }
        setStatus(record.relPath, DownloadStatus.DOWNLOADING, error = null)
        // The destination is chosen when the download starts, so a
        // toggle flip and a card (un)plug between enqueue and start
        // are both honored; this download keeps writing to it once
        // begun, across the storage-full retry too.
        val dest = store.downloadDest(record.relPath)
        var retriedAfterEvict = false
        while (true) {
            try {
                client.download(
                    record.relPath, record.useVariant, dest,
                    onProgress = { done, _ -> reportProgress(record.relPath, done) },
                    shouldContinue = {
                        pauseRequested != record.relPath &&
                            cancelRequested != record.relPath &&
                            (record.overrideNetwork || networkAllowed())
                    }
                )
                // Complete: the partial was renamed by download().
                // ReplayGain lands before the record leaves the queue,
                // so a drained queue means the catalog is final too.
                library.applyReplayGainFromFile(record.relPath, dest)
                update(_records.value.filterNot { it.relPath == record.relPath })
                android.util.Log.i("MusicDownloads", "downloaded: ${record.relPath}")
                return
            } catch (e: DownloadAbortedException) {
                when {
                    cancelRequested == record.relPath -> {
                        cancelRequested = null
                        deletePartEverywhere(record.relPath)
                        update(_records.value.filterNot { it.relPath == record.relPath })
                    }
                    pauseRequested == record.relPath -> {
                        pauseRequested = null
                        setStatus(record.relPath, DownloadStatus.PAUSED)
                    }
                    else -> {
                        // The connection went metered mid-track: the
                        // record waits for Wi-Fi, partial kept.
                        setStatus(record.relPath, DownloadStatus.QUEUED)
                    }
                }
                return
            } catch (e: Exception) {
                if (cancelRequested == record.relPath || pauseRequested == record.relPath) {
                    // The abort raced the failure: honor the request.
                    cancelRequested = null; pauseRequested = null
                    return
                }
                // Storage full: evict the stream cache once, retry
                // the same track; still failing records the error
                // on the record and the queue continues.
                val action = DownloadPlanner.storageFullAction(
                    store.cacheDir.walkTopDown()
                        .filter { it.isFile }.sumOf { it.length() },
                    retriedAfterEvict
                )
                if (action == "evict-cache-retry") {
                    retriedAfterEvict = true
                    store.evictCache(settings.cacheLimitMb * 1024L * 1024L)
                    continue
                }
                android.util.Log.w("MusicDownloads", "download failed ${record.relPath}", e)
                fail(record, e.toString())
                return
            }
        }
    }

    private fun reportProgress(relPath: String, done: Long) {
        update(_records.value.map {
            if (it.relPath == relPath) it.copy(bytesDone = done) else it
        }, persist = false)
    }

    private fun setStatus(relPath: String, status: DownloadStatus, error: String? = null) {
        update(_records.value.map {
            if (it.relPath == relPath) it.copy(status = status, error = error) else it
        })
    }

    private fun fail(record: DownloadRecord, message: String) {
        setStatus(record.relPath, DownloadStatus.FAILED, error = message)
    }

    @Synchronized
    private fun update(records: List<DownloadRecord>, persist: Boolean = true) {
        _records.value = records
        if (persist) {
            prefs.edit { putString(KEY, encode(records)) }
        }
        onQueueChanged?.invoke(records)
    }

    /** Persist current progress (called when the service stops). */
    fun persistNow() {
        prefs.edit { putString(KEY, encode(_records.value)) }
    }

    private fun load(): List<DownloadRecord> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return runCatching { decode(raw) }.getOrDefault(emptyList())
    }

    companion object {
        const val PREFS = "music_download_queue"
        const val PART_SUFFIX = ".part"
        private const val KEY = "queue"

        fun encode(records: List<DownloadRecord>): String {
            val arr = JSONArray()
            for (r in records) {
                arr.put(
                    JSONObject()
                        .put("relPath", r.relPath)
                        .put("title", r.title)
                        .put("size", r.size)
                        .put("useVariant", r.useVariant)
                        .put("status", r.status.name)
                        .put("bytesDone", r.bytesDone)
                        .put("override", r.overrideNetwork)
                        .put("error", r.error ?: JSONObject.NULL)
                )
            }
            return arr.toString()
        }

        fun decode(raw: String): List<DownloadRecord> {
            val arr = JSONArray(raw)
            val out = ArrayList<DownloadRecord>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val relPath = o.optString("relPath")
                if (relPath.isEmpty()) continue
                out.add(
                    DownloadRecord(
                        relPath = relPath,
                        title = o.optString("title"),
                        size = o.optLong("size"),
                        useVariant = o.optBoolean("useVariant"),
                        status = runCatching {
                            DownloadStatus.valueOf(o.optString("status"))
                        }.getOrDefault(DownloadStatus.QUEUED),
                        bytesDone = o.optLong("bytesDone"),
                        overrideNetwork = o.optBoolean("override"),
                        error = if (o.isNull("error")) null else o.optString("error").ifEmpty { null },
                    )
                )
            }
            return out
        }
    }
}
