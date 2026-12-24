package com.connor.music_player.telemetry

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class TelemetryTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val baseDir: File get() = context.getExternalFilesDir(null) ?: context.filesDir
    private val eventsFile: File get() = File(baseDir, "telemetry/events.jsonl")
    private val crashFile: File get() = File(baseDir, "last_crash.json")

    @Before
    fun setUp() {
        File(baseDir, "telemetry").deleteRecursively()
        crashFile.delete()
    }

    @Test
    fun toggleOffWritesNothing() {
        val telemetry = Telemetry(context) { false }

        telemetry.event("evt", mapOf("a" to 1))
        telemetry.flushNow()
        assertFalse(eventsFile.exists())

        telemetry.reportCrash(Thread.currentThread(), RuntimeException("boom"))
        assertFalse(crashFile.exists())
    }

    @Test
    fun toggleOnWritesJsonlEventsAndCrashFile() {
        val telemetry = Telemetry(context) { true }

        telemetry.event("evt_on", mapOf("k" to "v"))
        telemetry.flushNow()
        assertTrue(eventsFile.exists())
        val lines = eventsFile.readLines()
        assertEquals(1, lines.size)
        val doc = JSONObject(lines[0])
        assertEquals("evt_on", doc.getString("type"))
        assertEquals("v", doc.getJSONObject("payload").getString("k"))

        telemetry.reportCrash(Thread.currentThread(), RuntimeException("boom"))
        assertTrue(crashFile.exists())
        val crash = JSONObject(crashFile.readText())
        assertEquals("crash", crash.getString("type"))
        val payload = crash.getJSONObject("payload")
        assertEquals("java.lang.RuntimeException", payload.getString("exception"))
        assertTrue(payload.getString("stack").contains("RuntimeException"))
        // App and device facts ride along on the crash record.
        assertTrue(payload.has("appVersion"))
        assertTrue(payload.has("sdkInt"))
        assertTrue(payload.has("model"))
    }

    @Test
    fun liveToggleFlipStartsWriting() {
        var on = false
        val telemetry = Telemetry(context) { on }

        telemetry.event("before_flip")
        telemetry.flushNow()
        assertFalse(eventsFile.exists())

        on = true
        telemetry.event("after_flip")
        telemetry.flushNow()
        assertTrue(eventsFile.exists())
        assertEquals("after_flip", JSONObject(eventsFile.readLines()[0]).getString("type"))
    }
}
