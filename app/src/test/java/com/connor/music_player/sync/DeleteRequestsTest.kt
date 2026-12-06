package com.connor.music_player.sync

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The delete-request doc contract the server-side executor reads:
 *  id scheme, type, the Uri.encode track doc id, and the pending
 *  status the executor picks up. */
@RunWith(RobolectricTestRunner::class)
class DeleteRequestsTest {

    @Test
    fun requestDocCarriesTheExecutorContract() {
        val doc = DeleteRequests.requestDoc(
            requestId = "req-1",
            relPath = "ANtarcticbreeze/Technology Solution.flac",
            title = "Technology Solution",
            artist = "Antarcticbreeze",
            album = "Technology Solution",
            device = "Pixel 9 Pro Fold",
            createdAtIso = "2026-12-06T00:00:00Z"
        )
        assertEquals("library_delete_request:req-1", doc.getString("_id"))
        assertEquals("library_delete_request", doc.getString("type"))
        // The catalog doc id the executor must tombstone: the same
        // encoding the app's catalog publish uses (Uri.encode).
        assertEquals(
            "track:ANtarcticbreeze%2FTechnology%20Solution.flac",
            doc.getString("trackId")
        )
        assertEquals("ANtarcticbreeze/Technology Solution.flac",
            doc.getString("relPath"))
        assertEquals("pending", doc.getString("status"))
        assertEquals("2026-12-06T00:00:00Z", doc.getString("createdAt"))
        assertEquals("Pixel 9 Pro Fold", doc.getString("device"))
    }

    @Test
    fun statusAndErrorParsing() {
        val pending = JSONObject().put("status", "pending")
        assertEquals("pending", DeleteRequests.statusOf(pending))
        assertNull(DeleteRequests.errorOf(pending))

        val failed = JSONObject()
            .put("status", "error")
            .put("error", "delete_file: RuntimeError: disk on fire")
        assertEquals("error", DeleteRequests.statusOf(failed))
        assertEquals("delete_file: RuntimeError: disk on fire",
            DeleteRequests.errorOf(failed))

        assertNull(DeleteRequests.statusOf(JSONObject()))
    }
}
