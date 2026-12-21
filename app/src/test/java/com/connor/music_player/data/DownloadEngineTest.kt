package com.connor.music_player.data

import androidx.test.core.app.ApplicationProvider
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * The download engine end to end against a fixture server: with
 * "download everything" on, the plan fetches every manifest row into
 * app-private storage and reads ReplayGain off each finished file into
 * the catalog; with it off and nothing pinned, nothing downloads and
 * unclaimed leftovers are removed. Served bytes are the real rg.flac
 * fixture, so the tag read is the real one.
 */
// Robolectric: Context filesDir, org.json. A plain Application: the app
// class binds the media session service, which has nothing to bind to
// on the JVM.
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [35])
class DownloadEngineTest {

    private lateinit var server: MockWebServer

    private fun context() = ApplicationProvider.getApplicationContext<android.content.Context>()

    private val fixture: File by lazy {
        val url = javaClass.getResource("/fixtures/rg.flac")!!
        File(url.toURI())
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun manifestEntry(rel: String) = ManifestTrack(
        relPath = rel, sizeBytes = fixture.length(), mtimeMs = 1,
        title = "Gain Song", artist = "Fixture Artist",
        album = "Fixture Album", albumArtist = "Fixture Artist"
    )

    private fun newEngine(): Triple<DownloadStore, LibraryStore, SettingsStore> {
        // PlainCipher: the real AndroidKeyStore does not exist on the JVM.
        val settings = SettingsStore(context(), PlainCipher())
        settings.setServerUrl(server.url("/").toString())
        settings.setServerToken("tok")
        val library = LibraryStore(context())
        val downloads = DownloadStore(context())
        return Triple(downloads, library, settings)
    }

    @Test
    fun downloadsEverythingAndReadsReplayGain() = kotlinx.coroutines.runBlocking {
        val (downloads, library, settings) = newEngine()
        settings.downloadEverything = true
        val entry = manifestEntry("Fixture Artist/rg.flac")
        library.applyCatalog(listOf(entry.toTrack(null)))
        server.enqueue(
            MockResponse().setBody(
                okio.Buffer().write(fixture.readBytes())
            )
        )
        DownloadEngine.syncDownloads(
            context = context(),
            client = MusicServerClient(server.url("/").toString(), "tok"),
            manifest = listOf(entry),
            library = library,
            settings = settings,
            downloads = downloads
        )
        val stored = downloads.fileFor("Fixture Artist/rg.flac")
        assertEquals(fixture.length(), stored.length())
        assertEquals(TrackBadge.DOWNLOADED, downloads.badge("Fixture Artist/rg.flac", emptySet()))
        // The tag read landed in the catalog: track -7.89 dB.
        assertEquals(
            -7.89f,
            library.track("Fixture Artist/rg.flac")?.replayGain?.trackGainDb ?: 0f,
            0.001f
        )
        // Download complete: notification cleared (no leaked ongoing one).
        assertEquals(0, countNotifications())
    }

    @Test
    fun nothingClaimedDownloadsNothingAndRemovesLeftovers() = kotlinx.coroutines.runBlocking {
        val (downloads, library, settings) = newEngine()
        // downloadEverything off; no pins: the plan claims nothing, and
        // an unclaimed leftover from an earlier state is removed.
        touch(downloads.fileFor("old/1.mp3"), "x")
        DownloadEngine.syncDownloads(
            context = context(),
            client = MusicServerClient(server.url("/").toString(), "tok"),
            manifest = listOf(manifestEntry("Fixture Artist/rg.flac")),
            library = library,
            settings = settings,
            downloads = downloads
        )
        assertFalse(downloads.fileFor("old/1.mp3").exists())
        assertFalse(downloads.fileFor("Fixture Artist/rg.flac").exists())
        assertEquals(0, server.requestCount)
    }

    private fun touch(f: File, bytes: String = "x") {
        f.parentFile?.mkdirs()
        f.writeText(bytes)
    }

    private fun countNotifications(): Int {
        val nm = context().getSystemService(android.app.NotificationManager::class.java)
        return nm.activeNotifications.size
    }
}
