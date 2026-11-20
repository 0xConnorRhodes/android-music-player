package com.connor.music_player.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The stage trace embedded in result docs and history (see CommandTrace). */
@RunWith(RobolectricTestRunner::class)
class CommandTraceTest {

    @Test
    fun `stages recorded in order with elapsed ms`() {
        val trace = CommandTrace("RemoteCommand", "c1")
        trace.mark("activity_created")
        trace.mark("executor_started")
        val json = trace.toJson()
        assertTrue(json.getLong("start") > 0)
        val stages = json.getJSONObject("stages")
        assertEquals(2, stages.length())
        val created = stages.getLong("activity_created")
        val started = stages.getLong("executor_started")
        assertTrue(created >= 0)
        assertTrue("elapsed must be monotonic", started >= created)
    }

    @Test
    fun `first mark for a stage name wins`() {
        val trace = CommandTrace("RemoteCommand", "c1")
        trace.mark("controller_ready")
        trace.mark("controller_ready", "again")
        assertEquals(1, trace.toJson().getJSONObject("stages").length())
    }

    @Test
    fun `attempts carry outcome http and error fields`() {
        val trace = CommandTrace("RemoteCommand", "c1")
        trace.addAttempt(
            target = "ack", attempt = 1, startElapsedMs = 10, endElapsedMs = 95,
            ok = false, httpCode = null, error = "SocketTimeoutException: timeout", online = true,
        )
        trace.addAttempt(
            target = "result", attempt = 1, startElapsedMs = 100, endElapsedMs = 140,
            ok = true, httpCode = 201, error = null, online = true,
        )
        val attempts = trace.toJson().getJSONArray("attempts")
        assertEquals(2, attempts.length())
        val first = attempts.getJSONObject(0)
        assertFalse(first.getBoolean("ok"))
        assertEquals(85L, first.getLong("durationMs"))
        assertEquals("SocketTimeoutException: timeout", first.getString("error"))
        assertTrue(first.getBoolean("online"))
        assertFalse(first.has("http"))
        val second = attempts.getJSONObject(1)
        assertTrue(second.getBoolean("ok"))
        assertEquals(201, second.getInt("http"))
        assertFalse(second.has("error"))
        assertEquals("ack", first.getString("target"))
        assertEquals("result", second.getString("target"))
    }
}
