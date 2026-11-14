package com.connor.music_player.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The result-document contract the agent polls (see the protocol doc). */
@RunWith(RobolectricTestRunner::class)
class ResultDocsTest {

    @Test
    fun `started doc carries action device and via, no reason`() {
        val doc = ResultDocs.doc(
            commandId = "abc123",
            action = "play_track",
            status = "started",
            reason = null,
            device = "Pixel 9 Pro Fold",
            updatedAtIso = "2026-11-14T10:00:00Z",
        )
        assertEquals("command:abc123", doc.getString("_id"))
        assertEquals("command_result", doc.getString("type"))
        assertEquals("abc123", doc.getString("id"))
        assertEquals("play_track", doc.getString("action"))
        assertEquals("started", doc.getString("status"))
        assertEquals("Pixel 9 Pro Fold", doc.getString("device"))
        assertEquals("muse_launcher", doc.getString("receivedVia"))
        assertEquals("2026-11-14T10:00:00Z", doc.getString("updatedAt"))
        assertFalse(doc.has("reason"))
    }

    @Test
    fun `failed doc carries the raw reason verbatim`() {
        val reason = "track not in library: music/x.flac"
        val doc = ResultDocs.doc("id1", "play_track", "failed", reason, "d", "t")
        assertEquals(reason, doc.getString("reason"))
        assertTrue(JSONObject(doc.toString()).has("reason"))
    }

    @Test
    fun `blank reason is omitted`() {
        val doc = ResultDocs.doc("id2", "pause", "started", "", "d", "t")
        assertFalse(doc.has("reason"))
    }
}
