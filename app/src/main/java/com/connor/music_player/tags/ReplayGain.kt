package com.connor.music_player.tags

import kotlin.math.log10
import kotlin.math.min
import kotlin.math.pow

/**
 * ReplayGain values as read from a file's tags. All fields nullable: a tag
 * that is missing, unparseable, or exactly 0.0 counts as absent (a real
 * 0.0 dB gain is indistinguishable from unset in the wild and every
 * reference player treats it as absent).
 */
data class ReplayGainTags(
    val trackGainDb: Float? = null,
    val albumGainDb: Float? = null,
    val trackPeak: Float? = null,
    val albumPeak: Float? = null
) {
    val isEmpty: Boolean
        get() = trackGainDb == null && albumGainDb == null

    /** True when any of the four values is present. */
    val hasAny: Boolean
        get() = trackGainDb != null || albumGainDb != null ||
            trackPeak != null || albumPeak != null

    companion object {
        /**
         * Tolerant gain parse: strip everything except digits, '.', '-',
         * '+' (handles "-7.89 dB", "-7,89", stray whitespace), then parse.
         * A parsed 0.0 counts as absent.
         */
        fun parseGainDb(raw: String?): Float? {
            if (raw == null) return null
            val cleaned = raw.filter { it.isDigit() || it == '.' || it == '-' || it == '+' }
            if (cleaned.isEmpty()) return null
            val v = cleaned.toFloatOrNull() ?: return null
            return if (v == 0.0f) null else v
        }

        /** Peaks are linear decimals ("0.998871"); 0.0 counts as absent. */
        fun parsePeak(raw: String?): Float? {
            if (raw == null) return null
            val cleaned = raw.filter { it.isDigit() || it == '.' || it == '-' || it == '+' }
            if (cleaned.isEmpty()) return null
            val v = cleaned.toFloatOrNull() ?: return null
            return if (v == 0.0f) null else v
        }
    }
}

/** Settings-level ReplayGain mode. SMART is the default. */
enum class ReplayGainMode { SMART, TRACK, ALBUM, OFF }

/**
 * What kind of playback is happening, for SMART gain selection:
 * REPEAT_ONE means the repeat-one loop is active, OWN_ALBUM means the
 * queue is the current track's own album played in order, OTHER covers
 * playlists, search results, the all-tracks list, and shuffled playback.
 */
enum class PlaybackContext { REPEAT_ONE, OWN_ALBUM, OTHER }

/**
 * Pure ReplayGain math: which gain applies and the final effective dB.
 *
 * Selection: TRACK mode uses track gain, ALBUM mode album gain, SMART
 * uses track gain for REPEAT_ONE and OTHER contexts and album gain for
 * OWN_ALBUM. When the chosen gain is missing the other one is used; when
 * both are missing there is no gain and the no-tag preamp applies alone.
 *
 * With a gain: effective = min(gain, -20*log10(peak)) using
 * the peak that matches the gain actually used (track peak with track
 * gain, album peak with album gain); a missing peak counts as 1.0, which
 * forbids any net positive gain (the clipping-prevention rule).
 */
object ReplayGain {
    /** Bounds of the preamp setting, in dB: the settings slider, the
     *  settings store, and the gain path all use this one range. */
    const val PREAMP_MIN_DB = -30f
    const val PREAMP_MAX_DB = 15f

    /** Bounds of the per-track Replay gain adjustment set from the
     *  now-playing menu, in dB. Symmetric around 0. */
    const val ADJUST_MIN_DB = -50f
    const val ADJUST_MAX_DB = 50f

    fun effectiveGainDb(
        tags: ReplayGainTags,
        mode: ReplayGainMode,
        context: PlaybackContext,
        preampWithoutDb: Float
    ): Float {
        if (mode == ReplayGainMode.OFF) return preampWithoutDb
        val wantAlbum = when (mode) {
            ReplayGainMode.ALBUM -> true
            ReplayGainMode.TRACK -> false
            ReplayGainMode.SMART -> context == PlaybackContext.OWN_ALBUM
            ReplayGainMode.OFF -> false // unreachable, handled above
        }
        val primaryGain = if (wantAlbum) tags.albumGainDb else tags.trackGainDb
        val primaryPeak = if (wantAlbum) tags.albumPeak else tags.trackPeak
        val fallbackGain = if (wantAlbum) tags.trackGainDb else tags.albumGainDb
        val fallbackPeak = if (wantAlbum) tags.trackPeak else tags.albumPeak
        val gain: Float
        val peak: Float?
        when {
            primaryGain != null -> { gain = primaryGain; peak = primaryPeak }
            fallbackGain != null -> { gain = fallbackGain; peak = fallbackPeak }
            else -> return preampWithoutDb
        }
        val peakOrFull = peak ?: 1.0f
        val clipCapDb = (-20.0 * log10(peakOrFull.toDouble())).toFloat()
        return min(gain, clipCapDb)
    }

    /**
     * The final dB for a track: the ReplayGain leveling above plus the
     * track's own adjustment. The adjustment is deliberate per-track
     * user intent, so it applies after the peak cap (it can push past
     * it on purpose); the audio processor's full-scale clamp stays the
     * backstop against clipping.
     */
    fun finalGainDb(
        tags: ReplayGainTags,
        mode: ReplayGainMode,
        context: PlaybackContext,
        preampWithoutDb: Float,
        trackAdjustDb: Float
    ): Float = effectiveGainDb(tags, mode, context, preampWithoutDb) + trackAdjustDb

    /** dB to linear amplitude multiplier for PCM scaling. */
    fun dbToLinear(db: Float): Float = 10.0.pow(db.toDouble() / 20.0).toFloat()
}
