package com.connor.music_player

import com.connor.music_player.tags.TagReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * TagReader against real fixture files (src/test/resources/fixtures):
 * the same 2-second tone tagged three ways, once per container, with
 * the ReplayGain values rsgain would write (track -7.89, album -9.12,
 * peaks 0.998871 / 0.999969). FLAC and MP3 fixtures were written by
 * ffmpeg (Vorbis comments; ID3v2.3 TXXX frames); the M4A's freeform
 * atoms were written by mutagen because ffmpeg drops unknown MP4 keys.
 */
class TagReaderTest {

    private fun fixture(name: String): File {
        val url = javaClass.getResource("/fixtures/$name")!!
        return File(url.toURI())
    }

    private fun assertGainTags(name: String) {
        val tags = TagReader.read(fixture(name))
        assertEquals("Gain Song", tags.title)
        assertEquals("Fixture Artist", tags.artist)
        assertEquals("Fixture Album", tags.album)
        assertEquals("Fixture Artist", tags.albumArtist)
        assertEquals(3, tags.trackNumber)
        assertTrue("duration for $name", tags.durationMs in 1500..2500)
        assertEquals(-7.89f, tags.replayGain.trackGainDb!!, 0.001f)
        assertEquals(-9.12f, tags.replayGain.albumGainDb!!, 0.001f)
        assertEquals(0.998871f, tags.replayGain.trackPeak!!, 0.000001f)
        assertEquals(0.999969f, tags.replayGain.albumPeak!!, 0.000001f)
    }

    @Test
    fun flacVorbisComments() = assertGainTags("rg.flac")

    @Test
    fun mp3Id3TxxxFrames() = assertGainTags("rg.mp3")

    @Test
    fun m4aFreeformAtoms() = assertGainTags("rg.m4a")

    @Test
    fun untaggedFileHasNoReplayGain() {
        val tags = TagReader.read(fixture("plain.flac"))
        assertEquals("Plain Song", tags.title)
        assertNull(tags.replayGain.trackGainDb)
        assertNull(tags.replayGain.albumGainDb)
        assertNull(tags.replayGain.trackPeak)
        assertNull(tags.replayGain.albumPeak)
        assertTrue(tags.replayGain.isEmpty)
    }

    @Test
    fun parseLeadingIntForms() {
        assertEquals(3, TagReader.parseLeadingInt("3"))
        assertEquals(3, TagReader.parseLeadingInt("3/12"))
        assertEquals(12, TagReader.parseLeadingInt(" 12 "))
        assertNull(TagReader.parseLeadingInt("A1"))
        assertNull(TagReader.parseLeadingInt(null))
        assertNull(TagReader.parseLeadingInt(""))
    }
}
