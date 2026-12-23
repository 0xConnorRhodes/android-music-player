package com.connor.music_player.player

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Diagnostic counters for the audio path, written by the renderers
 * factory, the ReplayGain processor, and the player's analytics
 * listener, and read back by PlaybackService's periodic telemetry
 * probe. Exists to answer one question on a device where playback
 * reports playing but no AudioTrack reaches the system mixer: which
 * stage of the path stops. Counters only; no behavior change.
 */
object AudioPathProbe {
    val sinkBuilt = AtomicInteger(0)
    val processorConfigureCalls = AtomicInteger(0)
    val processorInputCalls = AtomicInteger(0)
    val processorInputBytes = AtomicLong(0)
    val processorOutputBytes = AtomicLong(0)

    @Volatile
    var processorInputFormat: String = ""

    @Volatile
    var processorOutputFormat: String = ""

    @Volatile
    var decoderName: String = ""

    @Volatile
    var decoderInputFormat: String = ""

    @Volatile
    var lastError: String = ""
}
