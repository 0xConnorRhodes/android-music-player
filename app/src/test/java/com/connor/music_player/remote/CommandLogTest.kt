package com.connor.music_player.remote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** History + pending result-doc persistence (SharedPreferences-backed). */
@RunWith(RobolectricTestRunner::class)
class CommandLogTest {

    private val ctx = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun clean() {
        ctx.getSharedPreferences("music_remote", 0).edit().clear().commit()
    }

    @Test
    fun `newest first, capped at 50`() {
        repeat(55) { i ->
            CommandLog.addHistory(ctx, HistoryEntry(i.toLong(), "c$i", "play_track", "started"))
        }
        val history = CommandLog.history(ctx)
        assertEquals(50, history.size)
        assertEquals("c54", history.first().commandId)
        assertEquals("c5", history.last().commandId)
    }

    @Test
    fun `pending result round trip and removal`() {
        val doc = ResultDocs.doc("c1", "pause", "started", null, "d", "t")
        CommandLog.queueResult(ctx, CommandLog.PendingResult("c1", doc.toString()))
        val pending = CommandLog.pendingResults(ctx)
        assertEquals(listOf("c1"), pending.map { it.commandId })
        assertEquals(doc.toString(), pending.single().docJson)
        CommandLog.removePendingResult(ctx, "c1")
        assertTrue(CommandLog.pendingResults(ctx).isEmpty())
    }

    @Test
    fun `re-queueing a command id replaces its pending doc`() {
        CommandLog.queueResult(ctx, CommandLog.PendingResult("c1", """{"stale":true}"""))
        CommandLog.queueResult(ctx, CommandLog.PendingResult("c1", """{"fresh":true}"""))
        val pending = CommandLog.pendingResults(ctx)
        assertEquals(1, pending.size)
        assertTrue(pending.single().docJson.contains("fresh"))
    }

    @Test
    fun `device id is stable across calls`() {
        val first = CommandLog.deviceId(ctx)
        assertEquals(first, CommandLog.deviceId(ctx))
    }

    @Test
    fun `used result records and returns the stored doc for dedupe`() {
        val doc = ResultDocs.doc("c1", "next", "started", null, "d", "t")
        CommandLog.recordUsedResult(ctx, CommandLog.UsedResult("c1", doc.toString()))
        assertEquals(doc.toString(), CommandLog.usedResultDoc(ctx, "c1"))
        assertNull(CommandLog.usedResultDoc(ctx, "other"))
        // re-record replaces (a duplicate delivery of the same id)
        val doc2 = ResultDocs.doc("c1", "next", "failed", "track gone", "d", "t2")
        CommandLog.recordUsedResult(ctx, CommandLog.UsedResult("c1", doc2.toString()))
        assertEquals(doc2.toString(), CommandLog.usedResultDoc(ctx, "c1"))
    }

    @Test
    fun `used results capped`() {
        repeat(220) { i ->
            CommandLog.recordUsedResult(ctx, CommandLog.UsedResult("c$i", """{"i":$i}"""))
        }
        assertNull("oldest evicted", CommandLog.usedResultDoc(ctx, "c0"))
        assertNotNull("newest kept", CommandLog.usedResultDoc(ctx, "c219"))
    }

    @Test
    fun `pending ack round trip and removal`() {
        val ack = ResultDocs.ackDoc("c1", "pause", "d", "t", true, 10)
        CommandLog.queueAck(ctx, ack.getString("_id"), ack.toString(), "attempts=1 online=true http=500")
        val pending = CommandLog.pendingAcks(ctx)
        assertEquals(listOf("ack:c1"), pending.map { it.commandId })
        assertEquals("attempts=1 online=true http=500", pending.single().info)
        CommandLog.removePendingAck(ctx, "ack:c1")
        assertTrue(CommandLog.pendingAcks(ctx).isEmpty())
    }

    @Test
    fun `pending result carries failure info`() {
        CommandLog.queueResult(ctx, CommandLog.PendingResult("c1", "{}", "attempts=2 online=false no attempt"))
        val pending = CommandLog.pendingResults(ctx).single()
        assertEquals("attempts=2 online=false no attempt", pending.info)
        CommandLog.queueResult(ctx, CommandLog.PendingResult("c1", "{}"))
        assertNull(CommandLog.pendingResults(ctx).single().info)
    }

    @Test
    fun `history round trips the mirrored trace`() {
        val trace = """{"start":1,"stages":{"activity_created":0}}"""
        CommandLog.addHistory(ctx, HistoryEntry(1, "c1", "play_track", "started", trace))
        assertEquals(trace, CommandLog.history(ctx).single().traceJson)
        // legacy entries without a trace still load
        CommandLog.addHistory(ctx, HistoryEntry(2, "c2", "pause", "started"))
        assertNull(CommandLog.history(ctx).first { it.commandId == "c2" }.traceJson)
    }
}
