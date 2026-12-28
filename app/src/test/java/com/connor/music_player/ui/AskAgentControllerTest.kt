package com.connor.music_player.ui

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.connor.music_player.data.AgentSendPayload
import com.connor.music_player.data.AgentSendResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * The voice-first Ask agent state machine: tap records immediately,
 * "type instead" discards and opens the composer, stop-and-send posts
 * the audio with an empty message and the song context, a failed send
 * keeps the recording and Retry resends with the SAME send_id (the
 * endpoint dedupes on it), and the sent confirmation shows the echoed
 * transcript (or confirms without one) before auto-dismissing.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class AskAgentControllerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Recorder double: canned start results, levels, and cap. */
    private class FakeRecorder(
        private val startFile: File? = File("/dev/null"),
        override val lastError: String? = null,
    ) : AgentClipRecorder {
        var started = false
        var stopped = false
        var discarded = false
        var level = 0f
        var cap = false
        override val capReached: Boolean get() = cap
        override fun start(): File? { started = true; return startFile }
        override fun stop() { stopped = true }
        override fun discard() { discarded = true }
        override fun file(): File? = startFile
        override fun level(): Float = level
    }

    private fun capture() = AgentCapture(
        trackPath = "Artist/Album/01 Song.flac",
        trackTitle = "Song",
        trackArtist = "Artist",
        trackAlbum = "Album",
    )

    private class Harness(
        val scope: TestScope,
        val recorder: FakeRecorder,
        val sends: MutableList<AgentSendPayload>,
        var result: AgentSendResult,
        var now: Long,
    ) {
        var done: Boolean? = null
        val composerCaptures = mutableListOf<Pair<AgentCapture, String?>>()
        val controller = AskAgentController(
            scope,
            clock = { now },
            recorderFactory = { recorder },
            send = { payload ->
                sends.add(payload)
                result
            },
            confirmMs = 2_000L,
        )

        fun advance(ms: Long) {
            now += ms
            scope.advanceTimeBy(ms)
            scope.runCurrent()
        }
    }

    private fun TestScope.harness(
        result: AgentSendResult = AgentSendResult.Success(transcript = "hello", status = "sent"),
    ): Harness {
        val recorder = FakeRecorder(startFile = tmp.newFile("rec.ogg"))
        val h = Harness(this, recorder, mutableListOf(), result, 1_000L)
        h.controller.onDone = { h.done = true }
        h.controller.onComposer = { c, e -> h.composerCaptures.add(c to e) }
        return h
    }

    @Test
    fun tapStartsRecordingImmediately() = runTest {
        val h = harness()
        assertTrue(h.controller.start(capture()))
        h.scope.runCurrent()
        assertEquals(AskAgentPhase.RECORDING, h.controller.phase)
        assertTrue(h.recorder.started)
        // Close the session out so the ticker is not left running.
        h.controller.dismiss()
        h.scope.runCurrent()
        assertEquals(AskAgentPhase.IDLE, h.controller.phase)
    }

    @Test
    fun levelAndElapsedFollowTheClock() = runTest {
        val h = harness()
        h.controller.start(capture())
        h.recorder.level = 0.5f
        h.advance(500)
        assertEquals(500L, h.controller.elapsedMs)
        assertEquals(0.5f, h.controller.level, 0.001f)
        h.controller.dismiss()
        h.scope.runCurrent()
    }

    @Test
    fun capReachedAutoStopsAndSends() = runTest {
        val h = harness()
        h.controller.start(capture())
        h.recorder.cap = true
        h.advance(200)
        // The send resolves without suspension under virtual time, so
        // the phase has already moved to SENT; the payloads are the point.
        assertEquals(AskAgentPhase.SENT, h.controller.phase)
        assertEquals(1, h.sends.size)
        assertEquals("", h.sends[0].message)
        assertEquals("Song", h.sends[0].trackTitle)
        assertEquals("Artist", h.sends[0].trackArtist)
        assertEquals("Album", h.sends[0].trackAlbum)
        assertEquals("Artist/Album/01 Song.flac", h.sends[0].trackPath)
        assertNotNull(h.sends[0].audioFile)
        h.controller.dismiss()
        h.scope.runCurrent()
    }

    @Test
    fun stopAndSendDeliversTheContext() = runTest {
        val h = harness()
        h.controller.start(capture())
        h.advance(100)
        h.controller.stopAndSend()
        h.scope.runCurrent()
        assertEquals(AskAgentPhase.SENT, h.controller.phase)
        assertEquals("hello", h.controller.transcript)
        assertEquals(1, h.sends.size)
        assertEquals("", h.sends[0].message)
        h.advance(2_000)
        assertEquals(AskAgentPhase.IDLE, h.controller.phase)
        assertEquals(true, h.done)
    }

    @Test
    fun typeInsteadDiscardsAndOpensTheComposer() = runTest {
        val h = harness()
        h.controller.start(capture())
        h.advance(100)
        h.controller.cancelToComposer()
        assertEquals(AskAgentPhase.IDLE, h.controller.phase)
        assertTrue(h.recorder.discarded)
        assertEquals(0, h.sends.size)
        assertEquals(1, h.composerCaptures.size)
        assertEquals("Song", h.composerCaptures[0].first.trackTitle)
        assertNull(h.composerCaptures[0].second)
    }

    @Test
    fun failedRecorderStartFallsBackToTheComposerWithTheRawError() = runTest {
        val h = harness()
        h.recorder.started = false
        val failing = FakeRecorder(startFile = null, lastError = "no supported record format")
        val controller = AskAgentController(
            h.scope, clock = { h.now }, recorderFactory = { failing },
            send = { AgentSendResult.Success() },
        )
        controller.onComposer = { c, e -> h.composerCaptures.add(c to e) }
        assertFalse(controller.start(capture()))
        assertEquals(AskAgentPhase.IDLE, controller.phase)
        assertEquals(
            listOf(capture() to "no supported record format"),
            h.composerCaptures,
        )
    }

    @Test
    fun failedSendKeepsTheRecordingAndRetryResendsTheSameSendId() = runTest {
        val h = harness(result = AgentSendResult.Failure(502, "Muse send failed"))
        h.controller.start(capture())
        h.advance(100)
        h.controller.stopAndSend()
        h.scope.runCurrent()
        assertEquals(AskAgentPhase.ERROR, h.controller.phase)
        assertTrue(h.controller.error!!.contains("Muse send failed"))
        val firstId = h.sends[0].sendId
        h.controller.retry()
        h.scope.runCurrent()
        assertEquals(1 + 1, h.sends.size)
        assertEquals(firstId, h.sends[1].sendId)
    }

    @Test
    fun sentWithoutTranscriptFieldStillConfirms() = runTest {
        val h = harness(result = AgentSendResult.Success(transcript = null, status = "sent"))
        h.controller.start(capture())
        h.controller.stopAndSend()
        h.scope.runCurrent()
        assertEquals(AskAgentPhase.SENT, h.controller.phase)
        assertNull(h.controller.transcript)
        h.advance(2_000)
        assertEquals(true, h.done)
    }

    @Test
    fun dismissFromTheSheetDiscardsWithoutSending() = runTest {
        val h = harness()
        h.controller.start(capture())
        h.advance(100)
        h.controller.dismiss()
        assertEquals(AskAgentPhase.IDLE, h.controller.phase)
        assertTrue(h.recorder.discarded)
        assertEquals(0, h.sends.size)
        assertEquals(true, h.done)
    }

    @Test
    fun formatElapsedIsMinuteSeconds() {
        assertEquals("0:05", formatElapsed(5_400L))
        assertEquals("10:00", formatElapsed(600_000L))
    }

    @Test
    fun recordFormatOrderKeepsAacBelowApi29() {
        assertEquals(
            listOf(RecordFormat.MPEG4_AAC, RecordFormat.THREE_GP_AMR),
            RecordFormat.preferenceOrder(24, opusEncoder = true, aacEncoder = true),
        )
        assertEquals(
            listOf(
                RecordFormat.OGG_OPUS, RecordFormat.MPEG4_AAC, RecordFormat.THREE_GP_AMR
            ),
            RecordFormat.preferenceOrder(35, opusEncoder = true, aacEncoder = true),
        )
        assertEquals(
            listOf(RecordFormat.THREE_GP_AMR),
            RecordFormat.preferenceOrder(35, opusEncoder = false, aacEncoder = false),
        )
    }
}
