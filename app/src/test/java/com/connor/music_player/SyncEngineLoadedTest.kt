package com.connor.music_player

import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.data.LibraryStore
import com.connor.music_player.data.PlaylistStore
import com.connor.music_player.data.QueueStore
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.player.PlayerConnection
import com.connor.music_player.sync.CouchApi
import com.connor.music_player.sync.SyncConfig
import com.connor.music_player.sync.SyncEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The cold-start loaded gate: the first syncPlaylists attempt completes
 * the "first real load" even when it has nothing to do (offline, or a
 * failed network call) - the UI's empty state waits on exactly this,
 * so a process that never reaches the network still settles instead of
 * spinning forever.
 */
@RunWith(RobolectricTestRunner::class)
class SyncEngineLoadedTest {

    private fun engine(playlists: PlaylistStore, online: () -> Boolean) = SyncEngine(
        api = CouchApi(config = { SyncConfig("http://127.0.0.1:1", "unused-by-this-test", "test", "test") }),
        library = LibraryStore(ApplicationProvider.getApplicationContext()),
        playlists = playlists,
        queue = QueueStore(ApplicationProvider.getApplicationContext()),
        player = PlayerConnection(
            appContext = ApplicationProvider.getApplicationContext(),
            settings = SettingsStore(ApplicationProvider.getApplicationContext()),
            queueStore = QueueStore(ApplicationProvider.getApplicationContext()),
            trackFor = { null },
            resolveUri = { null },
            onNowPlayingChanged = { }
        ),
        deviceName = { "test" },
        online = online
    )

    @Test
    fun offlineAttemptMarksLoaded() {
        val playlists = PlaylistStore(ApplicationProvider.getApplicationContext())
        assertFalse(playlists.loaded.value)
        runBlocking { engine(playlists, online = { false }).syncPlaylists() }
        assertTrue(playlists.loaded.value)
    }

    @Test
    fun failedNetworkAttemptMarksLoaded() {
        val playlists = PlaylistStore(ApplicationProvider.getApplicationContext())
        // Online, but the endpoint (a closed local port) refuses: the
        // runCatching inside the engine swallows the failure and the
        // attempt still settles the gate.
        runBlocking { engine(playlists, online = { true }).syncPlaylists() }
        assertTrue(playlists.loaded.value)
    }
}
