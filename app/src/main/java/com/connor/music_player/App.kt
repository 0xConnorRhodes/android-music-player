package com.connor.music_player

import androidx.compose.runtime.mutableStateOf
import android.app.Application
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.connor.music_player.data.ConnectionTest
import com.connor.music_player.data.DownloadEngine
import com.connor.music_player.data.MusicDownloadQueue
import com.connor.music_player.data.NetworkGate
import com.connor.music_player.data.DownloadStore
import com.connor.music_player.data.LibraryStore
import com.connor.music_player.data.ManifestTrack
import com.connor.music_player.data.MusicServerClient
import com.connor.music_player.data.PendingDelete
import com.connor.music_player.data.PlaylistStore
import com.connor.music_player.data.QueueStore
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.data.Tls
import com.connor.music_player.player.PlayerConnection
import com.connor.music_player.telemetry.Telemetry
import com.connor.music_player.sync.CatalogSyncWorker
import com.connor.music_player.sync.CouchApi
import com.connor.music_player.sync.SyncConfig
import com.connor.music_player.sync.DeleteRequests
import com.connor.music_player.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class App : Application() {

    /** A settings bundle opened from outside (the synced settings
     *  folder): MainActivity captures the VIEW intent here, the nav
     *  pushes Settings, and the import section takes the file with
     *  one approval tap, then this clears. */
    val pendingImportUri = mutableStateOf<android.net.Uri?>(null)

    /** Scope for background work that outlives a screen. */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var settings: SettingsStore
        private set
    lateinit var telemetry: Telemetry
        private set
    lateinit var library: LibraryStore
        private set
    lateinit var playlists: PlaylistStore
        private set
    lateinit var queue: QueueStore
        private set
    lateinit var downloads: DownloadStore
        private set
    /** The background download queue (Movie Player pattern): the
     *  catalog sync plans and enqueues on it, the Settings Downloads
     *  section observes it, and its engine is the only downloader. */
    lateinit var downloadQueue: MusicDownloadQueue
        private set
    lateinit var player: PlayerConnection
        private set
    lateinit var sync: SyncEngine
        private set

    /** Raw error text of the most recent failed library delete, for
     *  the main screen's dismissible banner; null = nothing to show. */
    private val _deleteError = MutableStateFlow<String?>(null)
    val deleteError: StateFlow<String?> = _deleteError

    fun clearDeleteError() {
        _deleteError.value = null
    }

    private var nowPlayingPublishJob: Job? = null

    /** Serializes catalog syncs; the debounce keeps the app-open and
     *  settings-saved triggers from double-fetching. */
    private val catalogSyncMutex = Mutex()
    @Volatile private var lastCatalogSyncElapsedMs = 0L

    private val _catalogSyncing = MutableStateFlow(false)
    /** True while a catalog sync (manifest + art + downloads) runs. */
    val catalogSyncing: StateFlow<Boolean> = _catalogSyncing

    override fun onCreate() {
        super.onCreate()
        // Conscrypt + bundled CA roots before anything in the process
        // can open a connection: Android 7 cannot TLS to modern servers
        // without them (see data/Tls.kt).
        Tls.install(this)
        // Debug builds only: flag main-thread disk IO in logcat
        // (StrictMode) - the cold-start e2e scenario asserts on these.
        // See apps/android/learnings/cold-start-main-thread-io.md.
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setThreadPolicy(
                android.os.StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build()
            )
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder().detectAll().penaltyLog().build()
            )
        }
        instance = this

        // JAudiotagger logs verbosely through java.util.logging; silence it.
        java.util.logging.Logger.getLogger("org.jaudiotagger").level =
            java.util.logging.Level.OFF

        settings = SettingsStore(this)
        telemetry = Telemetry(this) { settings.diagnosticsEnabled.value }
        installCrashHandler()
        telemetry.event(
            "app_start",
            mapOf(
                "appVersion" to BuildConfig.VERSION_NAME,
                "appVersionCode" to BuildConfig.VERSION_CODE,
                "androidRelease" to (android.os.Build.VERSION.RELEASE ?: ""),
                "sdkInt" to android.os.Build.VERSION.SDK_INT,
                "manufacturer" to (android.os.Build.MANUFACTURER ?: ""),
                "model" to (android.os.Build.MODEL ?: ""),
                "serverConfigured" to settings.serverConfigured(),
                "syncConfigured" to settings.syncConfigured(),
            ),
        )
        maybeForceTestCrash()
        library = LibraryStore(this)
        playlists = PlaylistStore(this)
        queue = QueueStore(this)
        downloads = DownloadStore(this, { settings.sdCardDownloads.value })
        downloadQueue = MusicDownloadQueue(
            context = this,
            clientProvider = {
                if (settings.serverConfigured()) {
                    MusicServerClient(settings.serverUrl.value, settings.serverToken.value)
                } else null
            },
            store = downloads,
            library = library,
            settings = settings,
            networkAllowed = { isUnmeteredConnection() }
        )
        downloadQueue.kick()
        player = PlayerConnection(
            appContext = this,
            settings = settings,
            queueStore = queue,
            trackFor = { library.track(it) },
            resolveUri = { playbackUri(it) },
            onNowPlayingChanged = { scheduleNowPlayingPublish() }
        )
        player.connect()
        // The e2e marker read runs on its own thread, joined here at
        // the end of onCreate (cold-start gardening): the main thread
        // never touches the disk itself, and the join's happens-before
        // makes the value safe to read.
        var couchDbName = CouchApi.DB_NAME
        val markerThread = if (BuildConfig.DEBUG) {
            Thread { couchDbName = e2eCouchDbName(this) }
                .apply { isDaemon = true; name = "e2e-marker" }
                .also { it.start() }
        } else {
            null
        }
        markerThread?.join(2_000)
        val e2eDbOverride = couchDbName.takeIf { it != CouchApi.DB_NAME }
        val syncConfig: () -> SyncConfig? = {
            if (settings.syncConfigured()) SyncConfig(
                url = settings.couchUrl.value,
                db = e2eDbOverride ?: settings.couchDbName.value,
                user = settings.couchUser.value,
                password = settings.couchPassword.value
            ) else null
        }
        sync = SyncEngine(
            api = CouchApi(config = syncConfig),
            library = library,
            playlists = playlists,
            queue = queue,
            player = player,
            deviceName = { settings.deviceName },
            online = { isOnline() && settings.syncConfigured() }
        )

        applicationScope.launch {
            // The playlist reconcile first: it is one CouchDB roundtrip,
            // while the catalog sync fetches the whole manifest and the
            // art cache before it gets to its own playlist push - waiting
            // for it held the playlists back behind the entire sync (the
            // cold-start pop-in). The catalog then continues in the
            // background and syncs again when it finishes.
            sync.syncPlaylists()
            syncCatalogAndDownloads()
            reconcileDeleteRequests()
        }
        // A safety net only: a WorkManager scheduling failure (e.g. no
        // initializer under Robolectric) must never take the app down.
        runCatching { CatalogSyncWorker.schedule(this) }
        // Keep the now-playing position reasonably fresh while playing.
        applicationScope.launch {
            while (true) {
                delay(15_000)
                if (player.nowPlaying.value?.isPlaying == true) {
                    sync.publishNowPlaying()
                }
            }
        }
            AdbInitLatch.countDown()
    }

    /**
     * Catalog sync, the whole pipeline: fetch the server manifest,
     * cache album art, apply the catalog, publish the diff to CouchDB,
     * sync playlists, and bring downloads in line. Without configured
     * server settings there is nothing to fetch - the UI shows the
     * server setup prompt instead. Debounced: the app-open and
     * settings-saved triggers collapse into one run when they land
     * together; [force] bypasses the debounce (Settings' sync button,
     * delete reconcile).
     *
     * Threading rule, enforced here by construction: the whole
     * pipeline runs on Dispatchers.IO no matter which dispatcher the
     * caller is on. Several callers launch from Compose scopes on
     * the main thread (the main screen and Settings), and the
     * pipeline does blocking network, disk, hashing, and index work
     * plus the download planning, so it must never run on the caller's
     * thread. The public entry point shifts dispatchers itself
     * instead of trusting each call site to do it.
     */
    suspend fun syncCatalogAndDownloads(force: Boolean = false) =
        withContext(Dispatchers.IO) { syncCatalogAndDownloadsOnBackground(force) }

    private suspend fun syncCatalogAndDownloadsOnBackground(force: Boolean = false) {
        if (!settings.serverConfigured()) return
        val elapsed = SystemClock.elapsedRealtime()
        if (!force && elapsed - lastCatalogSyncElapsedMs < 15_000) return
        catalogSyncMutex.withLock {
            if (!settings.serverConfigured()) return
            val inner = SystemClock.elapsedRealtime()
            if (!force && inner - lastCatalogSyncElapsedMs < 15_000) return
            _catalogSyncing.value = true
            telemetry.event("catalog_sync_start", mapOf("force" to force))
            try {
                val client = MusicServerClient(
                    settings.serverUrl.value, settings.serverToken.value
                )
                val manifest = withContext(Dispatchers.IO) {
                    client.manifest()
                }
                withContext(Dispatchers.IO) { cacheMissingArt(client, manifest) }
                val tracks = manifest.map { m ->
                    m.toTrack(
                        library.artFileFor(m.relPath).takeIf { library.hasCachedArt(m.relPath) }?.absolutePath
                    )
                }
                val scan = library.applyCatalog(tracks)
                // Recently Added, maintained here after each sync: the
                // apply merged the firstSeen map, so the top-50
                // membership is a pure read. upsert writes only when
                // membership changed, and the syncPlaylists below pushes
                // it through the normal path.
                val recentlyChanged =
                    playlists.upsertRecentlyAdded(library.recentlyAddedTrackIds(scan.tracks))
                android.util.Log.i(
                    "MusicPlayer",
                    "catalog sync: recentlyAdded changed=$recentlyChanged tracks=${scan.tracks.size}"
                )
                sync.publishCatalog(scan, rootLabel = "server " + settings.serverUrl.value)
                sync.syncPlaylists()
                lastCatalogSyncElapsedMs = SystemClock.elapsedRealtime()
                telemetry.event(
                    "catalog_sync_ok",
                    mapOf("tracks" to scan.tracks.size),
                )
                telemetry.event("downloads_sync_start")
                // Plan and enqueue only: the queue downloads in the
                // background and this sync returns without waiting,
                // so a Download everything run can no longer hold
                // the catalog sync (or the caller's thread) hostage.
                DownloadEngine.syncDownloads(
                    manifest = manifest,
                    settings = settings,
                    downloads = downloads,
                    queue = downloadQueue
                )
            } catch (e: Exception) {
                // Offline or a bad server address: the cached catalog
                // stays authoritative for browsing; the next trigger
                // retries. The raw error is in logcat.
                android.util.Log.w("MusicPlayer", "catalog sync failed", e)
                telemetry.event(
                    "catalog_sync_failed",
                    mapOf(
                        "exception" to e.javaClass.name,
                        "message" to (e.message ?: ""),
                        "stack" to e.stackTraceToString(),
                    ),
                )
            } finally {
                _catalogSyncing.value = false
            }
        }
    }

    /** Fetch album art for every track whose folder the art cache does
     *  not hold yet (one fetch per folder; the server serves the
     *  folder cover, or the track's embedded art). Failures leave the
     *  folder unfetched: the next sync retries. */
    private fun cacheMissingArt(client: MusicServerClient, manifest: List<ManifestTrack>) {
        val seenFolders = HashSet<String>()
        for (m in manifest) {
            val folder = m.relPath.substringBeforeLast('/')
            if (!seenFolders.add(folder)) continue
            if (library.hasCachedArt(m.relPath)) continue
            runCatching {
                client.art(m.relPath, library.artFileFor(m.relPath))
            }
        }
    }

    /**
     * What the player opens for a track, in order: the download file
     * (whichever location holds it, internal or SD card), the
     * stream-cache file, then the server stream URL. Null when the
     * track is stored nowhere and no server is configured.
     */
    fun playbackUri(track: com.connor.music_player.data.Track): Uri? {
        downloads.storedFileFor(track.relPath)?.let {
            return Uri.fromFile(it)
        }
        downloads.cacheFileFor(track.relPath).takeIf { it.isFile }?.let {
            return Uri.fromFile(it)
        }
        if (!settings.serverConfigured()) return null
        val q = java.net.URLEncoder.encode(track.relPath, "UTF-8")
        return Uri.parse(settings.serverUrl.value.trimEnd('/') + "/api/app/audio?path=$q")
    }

    /** A finished stream capture landed in the cache: read its
     *  ReplayGain tags into the catalog (the stored file is the
     *  ground truth for those tags). */
    fun onStreamCached(relPath: String, file: java.io.File) {
        applicationScope.launch { library.applyReplayGainFromFile(relPath, file) }
    }

    /**
     * Delete-all, the whole local footprint: downloads, the stream
     * cache, the catalog, and the art cache. The next catalog sync
     * rebuilds the catalog and art from the server manifest.
     */
    fun deleteAllLocalMusic() {
        downloadQueue.records.value.map { it.relPath }
            .forEach { downloadQueue.forget(it) }
        downloads.deleteAll()
        library.clearCatalog()
    }

    /**
     * Delete-from-library, the app side. The request doc is filed
     * FIRST, and only when it lands does the track hide everywhere at
     * once (library index, playlists, queue; playback stops when it
     * is the current track): a delete that cannot reach the server
     * changes nothing locally, so there is no rollback to get wrong.
     * When the write fails (offline), the failure is surfaced
     * verbatim and the song stays. If the app dies between the write
     * and the hide, the executor still deletes the file server-side
     * and the next scan drops the track: self-healing.
     */
    fun requestLibraryDelete(track: com.connor.music_player.data.Track) {
        if (library.isDeletePending(track.relPath)) return
        val pending = PendingDelete(
            requestId = UUID.randomUUID().toString(),
            relPath = track.relPath,
            title = track.title,
            artist = track.artist,
            album = track.album
        )
        applicationScope.launch {
            if (sync.requestLibraryDelete(pending.requestId, pending)) {
                library.markDeletePending(pending)
                playlists.removeTrackEverywhere(track.relPath)
                player.removeTrackEverywhere(track.relPath)
            } else {
                _deleteError.value =
                    "Delete request for \"${track.title}\" could not be sent " +
                        "(the server was not reached). The song was not deleted."
            }
        }
    }

    /**
     * Reconcile this device's pending deletes with the executor's
     * outcomes: a mark whose request doc is missing is re-filed
     * under the same id (the doc is written before the mark, so this
     * is belt and braces), and an errored one un-hides its track and
     * surfaces the executor's raw error text.
     * A done request needs nothing here: the scan drops the pending
     * mark once the file has left the phone.
     */
    suspend fun reconcileDeleteRequests() {
        val pending = library.pendingDeletes.value
        if (pending.isEmpty()) return
        val docs = sync.fetchDeleteRequests()
            .associateBy { it.optString("_id") }
        var needsRescan = false
        for (p in pending) {
            val doc = docs[DeleteRequests.docId(p.requestId)]
            when {
                doc == null -> sync.requestLibraryDelete(p.requestId, p)
                DeleteRequests.statusOf(doc) == "error" -> {
                    library.clearDeletePending(p.relPath)
                    _deleteError.value = DeleteRequests.errorOf(doc)
                        ?: "Delete failed for \"${p.title}\"."
                    needsRescan = true
                }
            }
        }
        if (needsRescan) syncCatalogAndDownloads(force = true)
    }

    /** Crash capture, Movie Player / Podcasts shape: while diagnostics
     *  are on, the crash record is written synchronously before the
     *  previous handler runs, so a crash that kills the app still
     *  leaves last_crash.json behind. While off, Telemetry.reportCrash
     *  writes nothing and this handler changes nothing. */
    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { telemetry.reportCrash(thread, throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Debug builds only, the e2e-marker pattern: a force_test_crash
     *  file in the app's files directory makes the next launch throw
     *  once (the marker is deleted first), so the diagnostics crash
     *  capture can be verified on a device or emulator. Release builds
     *  ignore the marker entirely. */
    private fun maybeForceTestCrash() {
        if (!BuildConfig.DEBUG) return
        val marker = java.io.File(filesDir, "force_test_crash")
        if (marker.isFile) {
            marker.delete()
            throw RuntimeException("test crash for diagnostics verification")
        }
    }

    private fun scheduleNowPlayingPublish() {
        player.nowPlaying.value?.let { np ->
            telemetry.event(
                "playback",
                mapOf(
                    "title" to np.title,
                    "artist" to np.artist,
                    "isPlaying" to np.isPlaying,
                ),
            )
        }
        nowPlayingPublishJob?.cancel()
        nowPlayingPublishJob = applicationScope.launch {
            delay(1_000)
            sync.publishNowPlaying()
        }
    }

    /** True only on an unmetered connection (Wi-Fi in practice):
     *  the gate for background downloads. A queued record waits for
     *  Wi-Fi instead of using mobile data (sess-8ee962e91b8a's rule,
     *  carried into the queue as its waiting state). Playing a track
     *  over the network does not use this; it is Connor's own action
     *  in the moment. */
    private fun isUnmeteredConnection(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        return NetworkGate.allowsBackgroundData(caps, cm.isActiveNetworkMetered)
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    /**
     * E2E-only CouchDB override (the notes app's e2e_no_sync pattern):
     * a debug build reads files/e2e_couch_db and targets that database
     * instead of production, so a scenario that creates playlists can
     * never write into Connor's real data. Release builds ignore the
     * marker file entirely.
     */
    private fun e2eCouchDbName(context: android.content.Context): String {
        if (!BuildConfig.DEBUG) return CouchApi.DB_NAME
        return runCatching {
            java.io.File(context.filesDir, "e2e_couch_db")
                .takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull() ?: CouchApi.DB_NAME
    }

    companion object {
        private lateinit var instance: App
        fun get(): App = instance
    }
}

/** ADB import init gate (see data/AdbImport.kt): the provider binds
 *  during app start, so its calls can outrun onCreate. */
object AdbInitLatch {
    private val done = java.util.concurrent.CountDownLatch(1)

    fun countDown() = done.countDown()

    /** Blocks until onCreate finished (true), or times out (false)
     *  — the caller refuses the import either way. */
    fun await(timeoutSeconds: Long = 15): Boolean =
        done.await(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS)
}
