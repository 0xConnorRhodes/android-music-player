package com.connor.music_player.tags

import org.jaudiotagger.audio.AudioFileIO
import org.jaudiotagger.tag.FieldKey
import org.jaudiotagger.tag.Tag
import org.jaudiotagger.tag.id3.AbstractID3v2Frame
import org.jaudiotagger.tag.id3.framebody.FrameBodyTXXX
import java.io.File

/** Raw tag values for one audio file, before library-level overrides. */
data class FileTags(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val genre: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val durationMs: Long = 0,
    val artwork: ByteArray? = null,
    val replayGain: ReplayGainTags = ReplayGainTags()
)

/**
 * Reads embedded tags from FLAC, MP3 and M4A files with JAudiotagger.
 * Pure JVM (java.io.File in, data out), so the ReplayGain extraction is
 * unit-tested against real fixture files.
 *
 * ReplayGain lives in three different places per format:
 * - FLAC: Vorbis comments REPLAYGAIN_TRACK_GAIN / _ALBUM_GAIN /
 *   _TRACK_PEAK / _ALBUM_PEAK.
 * - MP3: ID3v2 TXXX frames whose description is one of those names
 *   (matched case-insensitively). RVA2/RGAD and LAME-header values are
 *   legacy and deliberately ignored.
 * - M4A: freeform atoms ----:com.apple.iTunes:REPLAYGAIN_*.
 * The extraction tries a direct keyed read first, then scans every tag
 * field so all three storages (and any casing) are covered.
 */
object TagReader {

    private const val RG_TRACK_GAIN = "REPLAYGAIN_TRACK_GAIN"
    private const val RG_ALBUM_GAIN = "REPLAYGAIN_ALBUM_GAIN"
    private const val RG_TRACK_PEAK = "REPLAYGAIN_TRACK_PEAK"
    private const val RG_ALBUM_PEAK = "REPLAYGAIN_ALBUM_PEAK"
    private const val ITUNES_PREFIX = "----:com.apple.iTunes:"

    fun read(file: File): FileTags {
        val audioFile = AudioFileIO.read(file)
        val tag = audioFile.tag
        val durationSec = runCatching { audioFile.audioHeader.trackLength }.getOrDefault(0)
        if (tag == null) {
            return FileTags(durationMs = durationSec * 1000L)
        }
        return FileTags(
            title = tag.first(FieldKey.TITLE),
            artist = tag.first(FieldKey.ARTIST),
            album = tag.first(FieldKey.ALBUM),
            albumArtist = tag.first(FieldKey.ALBUM_ARTIST),
            genre = tag.first(FieldKey.GENRE),
            trackNumber = parseLeadingInt(tag.first(FieldKey.TRACK)),
            discNumber = parseLeadingInt(tag.first(FieldKey.DISC_NO)),
            durationMs = durationSec * 1000L,
            artwork = runCatching { tag.firstArtwork?.binaryData }.getOrNull(),
            replayGain = ReplayGainTags(
                trackGainDb = ReplayGainTags.parseGainDb(replayGainValue(tag, RG_TRACK_GAIN)),
                albumGainDb = ReplayGainTags.parseGainDb(replayGainValue(tag, RG_ALBUM_GAIN)),
                trackPeak = ReplayGainTags.parsePeak(replayGainValue(tag, RG_TRACK_PEAK)),
                albumPeak = ReplayGainTags.parsePeak(replayGainValue(tag, RG_ALBUM_PEAK))
            )
        )
    }

    private fun Tag.first(key: FieldKey): String? =
        runCatching { getFirst(key) }.getOrNull()?.trim()?.ifEmpty { null }

    /** "3", "3/12", "03" all parse to 3; anything else is null. */
    fun parseLeadingInt(raw: String?): Int? {
        if (raw == null) return null
        val head = raw.trim().split('/', ' ', ';').firstOrNull() ?: return null
        return head.toIntOrNull()
    }

    private fun replayGainValue(tag: Tag, key: String): String? {
        // Direct keyed reads: Vorbis comment keys and MP4 freeform atoms.
        for (candidate in listOf(key, ITUNES_PREFIX + key)) {
            val v = runCatching { tag.getFirst(candidate) }.getOrNull()
            if (!v.isNullOrBlank()) return v
        }
        // Field scan: covers TXXX (description lives in the frame body)
        // and any casing of the stored key.
        val fields = runCatching { tag.fields }.getOrNull() ?: return null
        while (fields.hasNext()) {
            val field = fields.next()
            val id = runCatching { field.id }.getOrNull() ?: continue
            if (id.equals(key, ignoreCase = true) ||
                id.equals(ITUNES_PREFIX + key, ignoreCase = true)
            ) {
                val v = runCatching { field.toString() }.getOrNull()
                if (!v.isNullOrBlank()) return v
            }
            if (id.equals("TXXX", ignoreCase = true)) {
                val frame = field as? AbstractID3v2Frame ?: continue
                val body = frame.body as? FrameBodyTXXX ?: continue
                if (body.description.equals(key, ignoreCase = true)) {
                    val v = runCatching { body.text }.getOrNull()
                    if (!v.isNullOrBlank()) return v
                }
            }
        }
        return null
    }
}
