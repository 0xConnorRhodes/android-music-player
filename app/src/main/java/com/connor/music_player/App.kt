package com.connor.music_player

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.connor.music_player.data.LibraryStore
import com.connor.music_player.data.PlaylistStore
import com.connor.music_player.data.QueueStore
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.player.PlayerConnection
import com.connor.music_player.sync.CatalogSyncWorker
import com.connor.music_player.sync.CouchApi
import com.connor.music_player.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class App : Application() {
    /** Scope for background work that outlives a screen. */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var settings: SettingsStore
        private set
    lateinit var library: LibraryStore
        private set
    lateinit var playlists: PlaylistStore
        private set
    lateinit var queue: QueueStore
        private set
    lateinit var player: PlayerConnection
        private set
    lateinit var sync: SyncEngine
        private set

    private var nowPlayingPublishJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        instance = this

        // JAudiotagger logs verbosely through java.util.logging; silence it.
        java.util.logging.Logger.getLogger("org.jaudiotagger").level =
            java.util.logging.Level.OFF

        settings = SettingsStore(this)
        library = LibraryStore(this)
        playlists = PlaylistStore(this)
        queue = QueueStore(this)
        player = PlayerConnection(
            appContext = this,
            settings = settings,
            queueStore = queue,
            trackFor = { library.track(it) },
            onNowPlayingChanged = { scheduleNowPlayingPublish() }
        )
        player.connect()
        sync = SyncEngine(
            api = CouchApi(),
            library = library,
            playlists = playlists,
            queue = queue,
            player = player,
            deviceName = { settings.deviceName },
            online = { isOnline() }
        )

        applicationScope.launch {
            rescanAndPublish()
            sync.syncPlaylists()
        }
        applicationScope.launch {
            com.connor.music_player.push.CommandHandler.flushPendingReports(this@App)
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
    }

    /**
     * Scan the picked music folder, publish the catalog, reconcile
     * playlists. Without a picked folder (fresh install, or a v1
     * upgrade that has not picked one yet) there is nothing to scan -
     * the UI prompts for the pick.
     */
    suspend fun rescanAndPublish() {
        val treeUri = settings.musicRootUri.value ?: return
        val root = runCatching {
            androidx.documentfile.provider.DocumentFile.fromTreeUri(this, android.net.Uri.parse(treeUri))
        }.getOrNull() ?: return
        if (!root.isDirectory || !root.canRead()) return
        val scan = runCatching { library.scan(root) }.getOrNull()
            ?: return
        sync.publishCatalog(scan, treeUri)
        sync.syncPlaylists()
    }

    private fun scheduleNowPlayingPublish() {
        nowPlayingPublishJob?.cancel()
        nowPlayingPublishJob = applicationScope.launch {
            delay(1_000)
            sync.publishNowPlaying()
        }
    }

    private fun isOnline(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        private lateinit var instance: App
        fun get(): App = instance
    }
}
