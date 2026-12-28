package com.connor.music_player.ui

import android.media.MediaCodecList
import android.media.MediaRecorder

/**
 * Recorder container + encoder choices for voice sends, in preference
 * order. OGG output and the Opus encoder are an API 29 pairing (both
 * added in Q); below that the platform MediaRecorder rejects them
 * outright - setOutputFormat(OGG) throws "Invalid output format"
 * before a single frame is captured, which is the API 24 crash that
 * produced empty voice sends. MPEG-4/AAC is the universally available
 * voice recording path below 29 (the platform audio codec set ships
 * an AAC encoder at every level back to 21, vendor stacks included).
 * 3GP/AMR-NB is the last-resort container for a device without any
 * AAC encoder. The agent endpoint hands uploads to transcription
 * that accepts m4a and 3gp, so a fallback clip is transcribed on the
 * receiving side unchanged.
 */
enum class RecordFormat(
    val outputFormat: Int,
    val audioEncoder: Int,
    /** Encoder mime the format needs, for the MediaCodecList probes. */
    val encoderMime: String,
    val fileExtension: String,
) {
    OGG_OPUS(MediaRecorder.OutputFormat.OGG, MediaRecorder.AudioEncoder.OPUS, "audio/opus", "ogg"),
    MPEG4_AAC(MediaRecorder.OutputFormat.MPEG_4, MediaRecorder.AudioEncoder.AAC, "audio/mp4a-latm", "m4a"),
    THREE_GP_AMR(MediaRecorder.OutputFormat.THREE_GPP, MediaRecorder.AudioEncoder.AMR_NB, "audio/3gpp", "3gp");

    companion object {
        /**
         * Formats to attempt on this device, best first. OGG/Opus only
         * where the platform can record it (API 29+) and an Opus
         * encoder is advertised; AAC wherever an AAC encoder exists;
         * AMR-NB always last, unconditionally, so even a codec-starved
         * device gets an attempt. [opusEncoder]/[aacEncoder] are
         * injected probe results so the selection is unit-testable.
         */
        fun preferenceOrder(
            apiLevel: Int,
            opusEncoder: Boolean = true,
            aacEncoder: Boolean = true,
        ): List<RecordFormat> = buildList {
            if (apiLevel >= 29 && opusEncoder) add(OGG_OPUS)
            if (aacEncoder) add(MPEG4_AAC)
            add(THREE_GP_AMR)
        }
    }
}

/** True when the device advertises an encoder for any of [mimes]. */
fun hasEncoder(vararg mimes: String): Boolean = runCatching {
    val types = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder }
        .flatMap { it.supportedTypes.toList() }
    mimes.any { it in types }
}.getOrDefault(false)

/**
 * The sample rates [mime] encoders advertise, or null when the
 * platform says nothing (no matching encoder info, or no audio
 * capabilities for the type). A null means "let MediaRecorder use its
 * own default", which is device-supported by construction.
 */
fun advertisedSampleRates(mime: String): IntArray? = runCatching {
    val rates = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        .filter { it.isEncoder && mime in it.supportedTypes }
        .mapNotNull { info ->
            runCatching {
                info.getCapabilitiesForType(mime).audioCapabilities.supportedSampleRates
            }.getOrNull()
        }
        .flatMap { it.toList() }
    if (rates.isEmpty()) null else rates.toIntArray()
}.getOrNull()

/**
 * The sample rate to request for a format advertising [rates]:
 * 48 kHz first (Opus requires it anyway), then 44.1 kHz, then the
 * highest advertised rate; null (platform default) when the device
 * advertises nothing. Always a rate [rates] lists, so the request
 * cannot exceed what the encoder accepts.
 */
fun pickSampleRate(rates: IntArray?): Int? {
    if (rates == null || rates.isEmpty()) return null
    if (48_000 in rates) return 48_000
    if (44_100 in rates) return 44_100
    return rates.max()
}
