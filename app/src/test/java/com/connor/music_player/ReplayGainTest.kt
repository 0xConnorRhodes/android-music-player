package com.connor.music_player

import com.connor.music_player.tags.PlaybackContext
import com.connor.music_player.tags.ReplayGain
import com.connor.music_player.tags.ReplayGainMode
import com.connor.music_player.tags.ReplayGainTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.log10

class ReplayGainTest {

    // --- Parsing -----------------------------------------------------------

    @Test
    fun parseGainStripsUnitsAndWhitespace() {
        assertEquals(-7.89f, ReplayGainTags.parseGainDb("-7.89 dB")!!, 0.001f)
        assertEquals(-9.12f, ReplayGainTags.parseGainDb("  -9.12 dB ")!!, 0.001f)
        assertEquals(3.5f, ReplayGainTags.parseGainDb("+3.5")!!, 0.001f)
    }

    @Test
    fun parseGainZeroAndGarbageAreAbsent() {
        assertNull(ReplayGainTags.parseGainDb("0.00 dB"))
        assertNull(ReplayGainTags.parseGainDb("0"))
        assertNull(ReplayGainTags.parseGainDb(""))
        assertNull(ReplayGainTags.parseGainDb(null))
        assertNull(ReplayGainTags.parseGainDb("loud"))
    }

    @Test
    fun parsePeak() {
        assertEquals(0.998871f, ReplayGainTags.parsePeak("0.998871")!!, 0.000001f)
        assertNull(ReplayGainTags.parsePeak("0.000000"))
        assertNull(ReplayGainTags.parsePeak(null))
    }

    // --- Selection -----------------------------------------------------------

    private val tags = ReplayGainTags(
        trackGainDb = -7.89f, albumGainDb = -9.12f,
        trackPeak = 0.998871f, albumPeak = 0.999969f
    )

    @Test
    fun smartUsesTrackGainForRepeatOneAndOther() {
        val repeatOne = ReplayGain.effectiveGainDb(
            tags, ReplayGainMode.SMART, PlaybackContext.REPEAT_ONE, 0f, 0f
        )
        assertEquals(-7.89f, repeatOne, 0.01f)
        val other = ReplayGain.effectiveGainDb(
            tags, ReplayGainMode.SMART, PlaybackContext.OTHER, 0f, 0f
        )
        assertEquals(-7.89f, other, 0.01f)
    }

    @Test
    fun smartUsesAlbumGainForOwnAlbum() {
        val v = ReplayGain.effectiveGainDb(
            tags, ReplayGainMode.SMART, PlaybackContext.OWN_ALBUM, 0f, 0f
        )
        assertEquals(-9.12f, v, 0.01f)
    }

    @Test
    fun manualModes() {
        assertEquals(
            -9.12f,
            ReplayGain.effectiveGainDb(tags, ReplayGainMode.ALBUM, PlaybackContext.OTHER, 0f, 0f),
            0.01f
        )
        assertEquals(
            -7.89f,
            ReplayGain.effectiveGainDb(tags, ReplayGainMode.TRACK, PlaybackContext.OWN_ALBUM, 0f, 0f),
            0.01f
        )
    }

    @Test
    fun missingChosenGainFallsBackToTheOther() {
        val onlyAlbum = ReplayGainTags(albumGainDb = -5f, albumPeak = 0.5f)
        assertEquals(
            -5f,
            ReplayGain.effectiveGainDb(
                onlyAlbum, ReplayGainMode.TRACK, PlaybackContext.OTHER, 0f, 0f
            ),
            0.01f
        )
        val onlyTrack = ReplayGainTags(trackGainDb = -4f, trackPeak = 0.5f)
        assertEquals(
            -4f,
            ReplayGain.effectiveGainDb(
                onlyTrack, ReplayGainMode.ALBUM, PlaybackContext.OWN_ALBUM, 0f, 0f
            ),
            0.01f
        )
    }

    @Test
    fun noTagsMeansNoTagPreampOnly() {
        assertEquals(
            -2f,
            ReplayGain.effectiveGainDb(
                ReplayGainTags(), ReplayGainMode.SMART, PlaybackContext.OTHER, 1f, -2f
            ),
            0.001f
        )
    }

    @Test
    fun offModeIgnoresTags() {
        assertEquals(
            -3f,
            ReplayGain.effectiveGainDb(
                tags, ReplayGainMode.OFF, PlaybackContext.OWN_ALBUM, 2f, -3f
            ),
            0.001f
        )
    }

    // --- Preamp and clipping -------------------------------------------------

    @Test
    fun preampWithAddsToGain() {
        assertEquals(
            -5.89f,
            ReplayGain.effectiveGainDb(
                tags, ReplayGainMode.TRACK, PlaybackContext.OTHER, 2f, 0f
            ),
            0.01f
        )
    }

    @Test
    fun clippingCapUsesMatchingPeak() {
        // Quiet track: +10 dB track gain with a 0.25 peak. Cap is
        // -20*log10(0.25) = +12.04 dB, so +10 passes uncapped; with a
        // 0.9 peak the cap is +0.92 dB and wins.
        val quiet = ReplayGainTags(trackGainDb = 10f, trackPeak = 0.25f)
        assertEquals(
            10f,
            ReplayGain.effectiveGainDb(quiet, ReplayGainMode.TRACK, PlaybackContext.OTHER, 0f, 0f),
            0.01f
        )
        val hot = ReplayGainTags(trackGainDb = 10f, trackPeak = 0.9f)
        val cap = (-20 * log10(0.9)).toFloat()
        assertEquals(
            cap,
            ReplayGain.effectiveGainDb(hot, ReplayGainMode.TRACK, PlaybackContext.OTHER, 0f, 0f),
            0.01f
        )
    }

    @Test
    fun missingPeakForbidsPositiveGain() {
        val noPeak = ReplayGainTags(trackGainDb = 6f)
        assertEquals(
            0f,
            ReplayGain.effectiveGainDb(noPeak, ReplayGainMode.TRACK, PlaybackContext.OTHER, 0f, 0f),
            0.001f
        )
        val noPeakNegative = ReplayGainTags(trackGainDb = -6f)
        assertEquals(
            -6f,
            ReplayGain.effectiveGainDb(
                noPeakNegative, ReplayGainMode.TRACK, PlaybackContext.OTHER, 0f, 0f
            ),
            0.001f
        )
    }

    @Test
    fun fallbackGainUsesItsOwnPeakForTheCap() {
        // Album gain chosen data missing; track gain +6 with track peak
        // 0.9 must cap at +0.92 even though the album peak is tiny.
        val t = ReplayGainTags(trackGainDb = 6f, trackPeak = 0.9f, albumPeak = 0.1f)
        val cap = (-20 * log10(0.9)).toFloat()
        assertEquals(
            cap,
            ReplayGain.effectiveGainDb(t, ReplayGainMode.ALBUM, PlaybackContext.OWN_ALBUM, 0f, 0f),
            0.01f
        )
    }

    @Test
    fun dbToLinear() {
        assertEquals(1.0f, ReplayGain.dbToLinear(0f), 0.0001f)
        assertEquals(0.5f, ReplayGain.dbToLinear(-6.02f), 0.01f)
        assertEquals(2.0f, ReplayGain.dbToLinear(6.02f), 0.01f)
    }
}
