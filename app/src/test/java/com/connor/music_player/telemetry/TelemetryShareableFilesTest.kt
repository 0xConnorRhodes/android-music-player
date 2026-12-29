package com.connor.music_player.telemetry

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The files the Settings share action hands to the Android share
 *  sheet: the events files and the crash record when each exists, and
 *  nothing fabricated when they do not. */
class TelemetryShareableFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun nothingIsSharedWhenNoDiagnosticsFilesExist() {
        assertEquals(0, Telemetry.shareableDiagnosticsFiles(tmp.newFolder()).size)
    }

    @Test
    fun eventsFileAndCrashRecordAreShared() {
        val dir = tmp.newFolder()
        val events = dir.resolve("telemetry/events.jsonl")
        events.parentFile.mkdirs()
        events.writeText("{\"type\":\"app_start\"}\n")
        val crash = dir.resolve("last_crash.json")
        crash.writeText("{\"type\":\"crash\"}\n")

        assertEquals(listOf(events, crash), Telemetry.shareableDiagnosticsFiles(dir))
    }

    @Test
    fun rotatedEventsFileIsSharedBeforeTheCurrentOne() {
        val dir = tmp.newFolder()
        val rotated = dir.resolve("telemetry/events.1.jsonl")
        rotated.parentFile.mkdirs()
        rotated.writeText("{}\n")
        val current = dir.resolve("telemetry/events.jsonl")
        current.writeText("{}\n")

        assertEquals(listOf(rotated, current), Telemetry.shareableDiagnosticsFiles(dir))
    }

    @Test
    fun anEventsFileOutsideTelemetryIsNotPickedUp() {
        val dir = tmp.newFolder()
        dir.resolve("events.jsonl").writeText("{}\n")

        assertEquals(0, Telemetry.shareableDiagnosticsFiles(dir).size)
    }

    @Test
    fun crashRecordAloneIsStillShared() {
        val dir = tmp.newFolder()
        val crash = dir.resolve("last_crash.json")
        crash.writeText("{}\n")

        assertEquals(listOf(crash), Telemetry.shareableDiagnosticsFiles(dir))
    }
}
