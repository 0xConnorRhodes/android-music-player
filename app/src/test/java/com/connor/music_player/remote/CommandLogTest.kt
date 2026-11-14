package com.connor.music_player.remote

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
}
