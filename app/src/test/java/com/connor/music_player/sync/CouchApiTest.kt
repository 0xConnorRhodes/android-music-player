package com.connor.music_player.sync

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The putDoc write strategies behind the v9 latency work:
 * knownNew=true skips the rev-fetch round trip (1 PUT for a new doc
 * instead of GET+PUT), and a 409 self-heals by fetching the rev and
 * retrying. Every attempt is reported with its outcome for the trace.
 */
// Robolectric: the unit-test config returns default values (null) for
// android.jar stubs, so plain JUnit would get a null-returning org.json.
@RunWith(RobolectricTestRunner::class)
class CouchApiTest {

    private lateinit var server: MockWebServer
    private lateinit var api: CouchApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = CouchApi(config = { SyncConfig(server.url("/").toString(), "infra-music_player", "test", "test") })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `knownNew puts directly without fetching the rev`() {
        server.enqueue(MockResponse().setBody("""{"ok":true,"id":"command:c1","rev":"1-x"}"""))
        val report = api.putDocReported(JSONObject().put("_id", "command:c1").put("type", "command_result"), knownNew = true)
        assertTrue(report.ok)
        assertEquals(1, report.attempts.size)
        // exactly one request, and it is the PUT (no _all_docs rev fetch)
        val req = server.takeRequest()
        assertEquals("PUT", req.method)
        assertTrue(req.path!!.contains("command%3Ac1"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `default path still fetches the rev first`() {
        server.enqueue(MockResponse().setBody("""{"rows":[{"id":"playlist:p1","doc":{"_id":"playlist:p1","_rev":"2-q"}}]}"""))
        server.enqueue(MockResponse().setBody("""{"ok":true}"""))
        val ok = api.putDoc(JSONObject().put("_id", "playlist:p1").put("type", "playlist"))
        assertTrue(ok)
        assertEquals("POST", server.takeRequest().method) // rev fetch (_all_docs keys POST)
        assertEquals("PUT", server.takeRequest().method)
    }

    @Test
    fun `knownNew recovers from a 409 by fetching the rev and retrying`() {
        // direct PUT -> 409 (the doc already existed), then GET rev, then PUT
        server.enqueue(MockResponse().setResponseCode(409))
        server.enqueue(MockResponse().setBody("""{"rows":[{"id":"command:c1","doc":{"_id":"command:c1","_rev":"3-old"}}]}"""))
        server.enqueue(MockResponse().setResponseCode(201).setBody("""{"ok":true,"rev":"4-new"}"""))
        val report = api.putDocReported(JSONObject().put("_id", "command:c1"), knownNew = true)
        assertTrue(report.ok)
        assertEquals(2, report.attempts.size)
        assertFalse(report.attempts[0].ok)
        assertEquals(409, report.attempts[0].httpCode)
        assertTrue(report.attempts[1].ok)
        assertEquals("PUT", server.takeRequest().method) // the failed direct PUT
        assertEquals("POST", server.takeRequest().method) // rev fetch (_all_docs keys POST)
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertTrue("retry must carry the fetched rev", put.body.readUtf8().contains("\"_rev\":\"3-old\""))
    }

    @Test
    fun `http failure reports the code, exception reports the class`() {
        server.enqueue(MockResponse().setResponseCode(500))
        val report = api.putDocReported(JSONObject().put("_id", "command:x"), knownNew = true)
        assertFalse(report.ok)
        assertEquals(500, report.attempts.single().httpCode)
        assertNull(report.attempts.single().error)

        // connection refused on a closed port -> exception, no http code
        val dead = CouchApi(config = { SyncConfig("http://127.0.0.1:1", "infra-music_player", "test", "test") })
        val failed = dead.putDocReported(JSONObject().put("_id", "command:x"), knownNew = true)
        assertFalse(failed.ok)
        assertTrue(failed.attempts.single().error!!.isNotBlank())
        assertNull(failed.attempts.single().httpCode)
    }
}
