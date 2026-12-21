package com.connor.music_player.data

import android.app.Application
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

/**
 * The music server contract client: the manifest is the catalog source
 * (identity is relPath; every tag the catalog renders comes off these
 * rows), audio downloads write whole files, and album art lands in the
 * art cache. All requests carry the bearer token; a non-2xx surfaces
 * raw.
 */
// Robolectric: the unit-test config returns default values (null) for
// android.jar stubs, so plain JUnit would get a null-returning org.json.
// A plain Application: the app class binds the media session service,
// which has nothing to bind to on the JVM.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class MusicServerClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: MusicServerClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = MusicServerClient(server.url("/").toString(), "tok-123")
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun trackJson(vararg overrides: Pair<String, String>) = """
        {
          "relPath": "E2E Artist/First Album/01 - Alpha Tone.mp3",
          "title": "Alpha Tone",
          "artist": "E2E Artist",
          "album": "First Album",
          "albumArtist": "E2E Artist",
          "genre": "Test Tone",
          "trackNumber": 1,
          "discNumber": 1,
          "durationMs": 30000,
          "sizeBytes": 480000,
          "mtimeMs": 1700000000000,
          "variant": {"relPath": "variants/E2E Artist/First Album/01 - Alpha Tone.ogg",
                      "sizeBytes": 96000, "mtimeMs": 1700000000001, "format": "ogg"}
          ${overrides.joinToString("") { ", \"${it.first}\": ${it.second}" }}
        }
    """.trimIndent()

    @Test
    fun manifestParsesTheFullRow() {
        server.enqueue(
            MockResponse().setBody(
                """{"version": 1, "generatedAt": "2026-12-21T00:00:00Z",
                    "tracks": [${trackJson()}]}"""
            )
        )
        val manifest = client.manifest()
        assertEquals(1, manifest.size)
        val t = manifest[0]
        assertEquals("E2E Artist/First Album/01 - Alpha Tone.mp3", t.relPath)
        assertEquals("Alpha Tone", t.title)
        assertEquals("E2E Artist", t.artist)
        assertEquals("First Album", t.album)
        assertEquals("E2E Artist", t.albumArtist)
        assertEquals("Test Tone", t.genre)
        assertEquals(1, t.trackNumber)
        assertEquals(1, t.discNumber)
        assertEquals(30000L, t.durationMs)
        assertEquals(480000L, t.sizeBytes)
        assertEquals(1700000000000L, t.mtimeMs)
        assertEquals(96000L, t.variant?.sizeBytes)
        assertFalse(t.hasReplayGain)
        // The bearer token authenticates every request.
        assertEquals("Bearer tok-123", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun manifestParsesReplayGainAndMissingOptionals() {
        server.enqueue(
            MockResponse().setBody(
                """{"tracks": [{
                    "relPath": "a/b.mp3", "title": "B", "artist": "A",
                    "album": "", "albumArtist": "",
                    "genre": null, "trackNumber": null, "discNumber": null,
                    "durationMs": 0, "sizeBytes": 10, "mtimeMs": 2,
                    "rgTrackGain": -7.89, "rgAlbumGain": -8.12,
                    "rgTrackPeak": 0.998871, "rgAlbumPeak": 0.999969
                }]}"""
            )
        )
        val t = client.manifest()[0]
        assertTrue(t.hasReplayGain)
        assertEquals(-7.89f, t.replayGain.trackGainDb)
        assertEquals(-8.12f, t.replayGain.albumGainDb)
        assertEquals(0.998871f, t.replayGain.trackPeak)
        assertEquals(0.999969f, t.replayGain.albumPeak)
        assertEquals(null, t.genre)
        assertEquals(null, t.trackNumber)
        assertEquals(null, t.discNumber)
        assertEquals(null, t.variant)
        assertEquals("", t.album)
    }

    @Test
    fun manifestErrorSurfacesRaw() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("unauthorized"))
        var message = ""
        try {
            client.manifest()
        } catch (e: Exception) {
            message = e.message ?: ""
        }
        assertTrue(message.contains("401"))
        assertTrue(message.contains("unauthorized"))
    }

    @Test
    fun downloadWritesTheWholeFileAndNamesTheVariant() {
        server.enqueue(MockResponse().setBody("AUDIOBYTES"))
        val dest = java.io.File(
            ApplicationProvider.getApplicationContext<android.content.Context>().filesDir,
            "dl/E2E Artist/First Album/01 - Alpha Tone.mp3"
        )
        client.download("E2E Artist/First Album/01 - Alpha Tone.mp3", false, dest)
        assertEquals("AUDIOBYTES", dest.readText())
        assertFalse(java.io.File(dest.path + ".part").exists())
        val line = server.takeRequest().path ?: ""
        assertTrue(line.startsWith("/api/app/audio?path="))
        assertFalse(line.contains("variant=1"))
    }

    @Test
    fun downloadVariantAsksForTheVariant() {
        server.enqueue(MockResponse().setBody("VARIANT"))
        val dest = java.io.File(
            ApplicationProvider.getApplicationContext<android.content.Context>().filesDir,
            "dl2/t.mp3"
        )
        client.download("t.mp3", true, dest)
        assertTrue((server.takeRequest().path ?: "").contains("variant=1"))
        assertEquals("VARIANT", dest.readText())
    }

    @Test
    fun artWritesTheCacheFile() {
        server.enqueue(MockResponse().setBody("JPEGBYTES"))
        val dest = java.io.File(
            ApplicationProvider.getApplicationContext<android.content.Context>().filesDir,
            "art/test.jpg"
        )
        dest.parentFile?.mkdirs()
        assertTrue(client.art("a/b.mp3", dest))
        assertEquals("JPEGBYTES", dest.readText())
        val line = server.takeRequest().path ?: ""
        assertTrue(line.startsWith("/api/app/art?path="))
    }

    @Test
    fun artFailureReturnsFalseAndLeavesNoFile() {
        server.enqueue(MockResponse().setResponseCode(404))
        val dest = java.io.File(
            ApplicationProvider.getApplicationContext<android.content.Context>().filesDir,
            "art/missing.jpg"
        )
        assertFalse(client.art("a/b.mp3", dest))
        assertFalse(dest.exists())
    }

    @Test
    fun audioRelPathExtractsFromServerUrls() {
        assertEquals(
            "E2E Artist/First Album/01 - Alpha Tone.mp3",
            audioRelPathFromUrl(
                "https://srv.example.com/api/app/audio?path=" +
                    "E2E%20Artist%2FFirst%20Album%2F01%20-%20Alpha%20Tone.mp3"
            )
        )
        assertEquals("a b.mp3", audioRelPathFromUrl("http://127.0.0.1:1234/api/app/audio?path=a%20b.mp3"))
        assertEquals(null, audioRelPathFromUrl("file:///data/downloads/a.mp3"))
        assertEquals(null, audioRelPathFromUrl("https://srv.example.com/api/app/art?path=a.mp3"))
        assertEquals(null, audioRelPathFromUrl("not a url"))
    }
}
