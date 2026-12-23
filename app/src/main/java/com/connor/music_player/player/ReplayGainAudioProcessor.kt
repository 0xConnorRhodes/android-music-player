package com.connor.music_player.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Shared ReplayGain state between PlayerConnection (which computes the
 * effective dB for the current track from its tags, the settings, and
 * the playback context) and the audio processor (which applies it).
 * Linear multiplier form; 1.0 = no adjustment.
 */
object ReplayGainState {
    @Volatile
    var linearGain: Float = 1.0f

    @Volatile
    var effectiveDb: Float = 0f
}

/**
 * Applies [ReplayGainState.linearGain] to PCM in the audio sink chain,
 * with a hard clamp to full scale as the backstop (the primary clipping
 * protection is the peak cap in the gain computation). Output is forced
 * to PCM 16-bit so the sample math is exact; the sink chain inserts any
 * resampling it needs around this processor.
 */
class ReplayGainAudioProcessor : BaseAudioProcessor() {

    private var inputEncoding: Int = C.ENCODING_PCM_16BIT

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        AudioPathProbe.processorConfigureCalls.incrementAndGet()
        AudioPathProbe.processorInputFormat =
            "sr=${inputAudioFormat.sampleRate} ch=${inputAudioFormat.channelCount} enc=${inputAudioFormat.encoding}"
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT
        ) {
            return AudioProcessor.AudioFormat.NOT_SET
        }
        inputEncoding = inputAudioFormat.encoding
        val outputFormat = AudioProcessor.AudioFormat(
            inputAudioFormat.sampleRate,
            inputAudioFormat.channelCount,
            C.ENCODING_PCM_16BIT
        )
        AudioPathProbe.processorOutputFormat =
            "sr=${outputFormat.sampleRate} ch=${outputFormat.channelCount} enc=${outputFormat.encoding}"
        return outputFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        AudioPathProbe.processorInputCalls.incrementAndGet()
        AudioPathProbe.processorInputBytes.addAndGet(remaining.toLong())
        val gain = ReplayGainState.linearGain
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        if (inputEncoding == C.ENCODING_PCM_FLOAT) {
            val samples = remaining / 4
            val output = replaceOutputBuffer(samples * 2)
            var i = 0
            while (i < samples) {
                val scaled = (inputBuffer.float * gain).coerceIn(-1.0f, 1.0f)
                output.putShort((scaled * Short.MAX_VALUE).toInt().toShort())
                i++
            }
            output.flip()
            AudioPathProbe.processorOutputBytes.addAndGet(output.remaining().toLong())
        } else {
            val output = replaceOutputBuffer(remaining)
            while (inputBuffer.hasRemaining()) {
                val sample = inputBuffer.short.toInt()
                val scaled = (sample * gain).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                output.putShort(scaled.toShort())
            }
            output.flip()
            AudioPathProbe.processorOutputBytes.addAndGet(output.remaining().toLong())
        }
    }
}
