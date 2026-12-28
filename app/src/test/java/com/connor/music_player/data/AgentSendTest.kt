package com.connor.music_player.data

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The agent send path: the multipart contract (send_id, message,
 * source=music_player, the four song-context fields, the audio part's
 * name and MIME by extension), the raw-error failure shape, the
 * transcript/status echo parse, and the Settings probe's plain-text
 * verdict.
 */
// Robolectric: the unit-test config returns default values (null) for
// android.jar stubs, so plain JUnit would get a null-returning org.json.
@RunWith(RobolectricTestRunner::class)
class AgentSendTest {

    private lateinit var server: MockWebServer
    private val client = OkHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun payload(audio: File? = null) = AgentSendPayload(
        sendId = "00000000-0000-4000-8000-000000000001",
        message = "change this album artwork",
        trackPath = "Artist/Album/01 Song.flac",
        trackTitle = "Song",
        trackArtist = "Artist",
        trackAlbum = "Album",
        audioFile = audio,
    )

    /** The UTF-8 text of the form part named [name]. */
    private fun partText(body: okhttp3.MultipartBody, name: String): String {
        val part = body.parts.first {
            (it.headers?.get("Content-Disposition") ?: "").contains("name=\"$name\"")
        }
        val buf = okio.Buffer()
        part.body.writeTo(buf)
        return buf.readUtf8()
    }

    @Test
    fun bodyCarriesSourceAndSongContext() {
        val body = agentRequestBody(payload())
        assertEquals("music_player", partText(body, "source"))
        assertEquals("change this album artwork", partText(body, "message"))
        assertEquals("Artist/Album/01 Song.flac", partText(body, "track_path"))
        assertEquals("Song", partText(body, "track_title"))
        assertEquals("Artist", partText(body, "track_artist"))
        assertEquals("Album", partText(body, "track_album"))
    }

    @Test
    fun voiceSendCarriesAudioWithMimeByExtension() {
        for ((ext, mime) in listOf("ogg" to "audio/ogg", "m4a" to "audio/mp4", "3gp" to "audio/3gpp")) {
            val f = File.createTempFile("rec", ".$ext")
            f.writeText("clip")
            val body = agentRequestBody(payload(audio = f))
            val audioPart = body.parts.last()
            val disposition = audioPart.headers?.get("Content-Disposition") ?: ""
            val contentType = audioPart.body.contentType()?.toString() ?: ""
            assertTrue("audio part name: $disposition", disposition.contains("name=\"audio\""))
            assertTrue("audio filename: $disposition", disposition.contains("filename="))
            assertTrue("extension in filename: $disposition", disposition.contains(ext))
            assertEquals(mime, contentType.substringBefore(';'))
            f.delete()
        }
    }

    @Test
    fun typedSendCarriesNoAudioPart() {
        val body = agentRequestBody(payload())
        val hasAudio = body.parts.any {
            (it.headers?.get("Content-Disposition") ?: "").contains("name=\"audio\"")
        }
        assertTrue("no audio part on a typed send", !hasAudio)
    }

    @Test
    fun successParsesTranscriptAndStatus() = runBlocking {
        server.enqueue(
            MockResponse().setBody(
                """{"status":"sent","send_id":"00000000-0000-4000-8000-000000000001","transcript":"hello"}"""
            )
        )
        val result = sendToAgent(
            server.url("/notes/send").toString(), "tok", payload(), client
        )
        assertTrue(result is AgentSendResult.Success)
        assertEquals("hello", (result as AgentSendResult.Success).transcript)
        assertEquals("sent", result.status)
        val req = server.takeRequest()
        assertEquals("tok", req.getHeader("x-agent-token"))
        assertTrue(
            "multipart content type",
            req.getHeader("Content-Type")!!.startsWith("multipart/form-data")
        )
    }

    @Test
    fun httpFailureCarriesTheRawBody() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("bad token"))
        val result = sendToAgent(
            server.url("/notes/send").toString(), "tok", payload(), client
        )
        assertTrue(result is AgentSendResult.Failure)
        assertEquals(401, (result as AgentSendResult.Failure).httpCode)
        assertEquals("bad token", result.rawError)
    }

    @Test
    fun blankConfigFailsWithoutARequest() = runBlocking {
        val result = sendToAgent("", "", payload(), client)
        assertTrue(result is AgentSendResult.Failure)
        assertTrue(
            "not configured: " + (result as AgentSendResult.Failure).rawError,
            result.rawError.contains("not configured"),
        )
        assertEquals(0, server.requestCount)
    }

    @Test
    fun testProbeReportsOkAndFailedVerbatim() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"status":"sent"}"""))
        val ok = testAgentConnection(
            server.url("/notes/send").toString(), "tok", client
        )
        assertTrue("ok verdict: $ok", ok.startsWith("OK: HTTP 200"))
        server.enqueue(MockResponse().setResponseCode(403).setBody("denied"))
        val failed = testAgentConnection(
            server.url("/notes/send").toString(), "tok", client
        )
        assertTrue("failed verdict: $failed", failed.startsWith("Failed: HTTP 403"))
        assertTrue("raw body: $failed", failed.contains("denied"))
    }

    @Test
    fun testProbeNamesBlankFieldsWithoutSending() = runBlocking {
        val result = testAgentConnection("", "tok", client)
        assertTrue("names the blank field: $result", result.contains("endpoint URL"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun transcriptAndStatusAbsentAreNotErrors() {
        assertNull(transcriptOf("""{"status":"sent"}"""))
        assertNull(transcriptOf("plain text body"))
        assertNull(responseStatusOf("plain text body"))
        assertEquals("duplicate", responseStatusOf("""{"status":"duplicate"}"""))
    }
}
