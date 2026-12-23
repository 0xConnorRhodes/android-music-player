package com.connor.music_player.player

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.connor.music_player.App
import com.connor.music_player.MainActivity

/** Renderers factory whose audio sink carries the ReplayGain processor. */
private class MusicRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    init {
        // Extension renderers (the bundled libflac decoder) join after
        // the platform renderers, so a format the device has no
        // platform decoder for still gets a renderer instead of an
        // unselected track that plays silently. Devices with a
        // platform decoder keep using it, exactly as before.
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_ON)
    }

    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
        AudioPathProbe.sinkBuilt.incrementAndGet()
        return DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            .setAudioProcessorChain(
                DefaultAudioSink.DefaultAudioProcessorChain(ReplayGainAudioProcessor())
            )
            .build()
    }
}

/**
 * Media3 playback service. Deliberately thin: the player and session are
 * created here, all state and policy live in PlayerConnection and the
 * stores. Started on demand by MediaController connections - including
 * from the play-from-search path: that activity runs in the foreground
 * (where audio focus is granted and plain startService is allowed; see
 * media/PlayFromSearchActivity).
 *
 * The notification is Media3's own media notification (MediaStyle,
 * transport controls, artwork), provided by
 * DefaultMediaNotificationProvider and managed entirely by
 * MediaSessionService: it exists while the service is foreground
 * for playback and is gone when playback stops.
 * There is no app-drawn notification and no always-on foreground
 * service. v1 hand-posted a plain "Music Player" notification from
 * onStartCommand to satisfy the foreground-service start window; it
 * suppressed Media3's manager (which will not fight an app-managed
 * foreground state) and, because nothing ever tore it down, sat in
 * the shade permanently. MediaSessionService posts its own media
 * notification for a started service, so the hand-rolled one is gone.
 */
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null
    private val probeHandler = Handler(Looper.getMainLooper())
    private var probeTicker: Runnable? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this, MusicRenderersFactory(this))
            // Server streams go through the authenticated, cache-writing
            // data source (StreamDataSources); downloads and cached
            // tracks are file URIs the default file source handles.
            .setMediaSourceFactory(
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                    PlayerDataSourceFactory(this)
                )
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(true)
            .build()

        attachAudioProbe(player)

        val sessionActivity = Intent(this, MainActivity::class.java)
            .apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP }
        val pendingIntent = android.app.PendingIntent.getActivity(
            this, 0, sessionActivity,
            android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        mediaSession = MediaSession.Builder(this, player)
            .setSessionActivity(pendingIntent)
            .setCallback(SessionCallback())
            .build()
        // Media3's media notification: MediaStyle with the player's
        // transport controls and the current track's metadata/artwork,
        // on Media3's own channel and notification id (the defaults).
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build()
        )
    }

    /**
     * Audio-path diagnostics: analytics events and a periodic counter
     * snapshot into the telemetry file, so a device where playback
     * reports playing but no AudioTrack reaches the mixer leaves
     * evidence of which stage stopped. Gated by the same diagnostics
     * toggle as every other telemetry event.
     */
    private fun attachAudioProbe(player: ExoPlayer) {
        val telemetry = App.get().telemetry
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                AudioPathProbe.decoderName = decoderName
                telemetry.event("audio_decoder", mapOf("name" to decoderName))
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?
            ) {
                AudioPathProbe.decoderInputFormat =
                    "mime=${format.sampleMimeType} sr=${format.sampleRate} ch=${format.channelCount} enc=${format.pcmEncoding}"
                telemetry.event(
                    "audio_input_format",
                    mapOf("format" to AudioPathProbe.decoderInputFormat)
                )
            }

            override fun onAudioSinkError(
                eventTime: AnalyticsListener.EventTime,
                audioSinkError: Exception
            ) {
                AudioPathProbe.lastError = "sink: $audioSinkError"
                telemetry.event("audio_sink_error", mapOf("error" to audioSinkError.toString()))
            }

            override fun onPlayerError(
                eventTime: AnalyticsListener.EventTime,
                error: PlaybackException
            ) {
                AudioPathProbe.lastError = "player: $error"
                telemetry.event("player_error", mapOf("error" to error.toString()))
            }

            override fun onPlaybackStateChanged(
                eventTime: AnalyticsListener.EventTime,
                @Player.State state: Int
            ) {
                telemetry.event("playback_state", mapOf("state" to state))
            }

            override fun onTracksChanged(
                eventTime: AnalyticsListener.EventTime,
                tracks: androidx.media3.common.Tracks
            ) {
                telemetry.event("tracks_changed", mapOf("tracks" to describeTracks(tracks)))
            }
        })
        val ticker = object : Runnable {
            override fun run() {
                if (player.isPlaying) {
                    telemetry.event(
                        "audio_probe",
                        mapOf(
                            "sinkBuilt" to AudioPathProbe.sinkBuilt.get(),
                            "configureCalls" to AudioPathProbe.processorConfigureCalls.get(),
                            "inputCalls" to AudioPathProbe.processorInputCalls.get(),
                            "inputBytes" to AudioPathProbe.processorInputBytes.get(),
                            "outputBytes" to AudioPathProbe.processorOutputBytes.get(),
                            "inputFormat" to AudioPathProbe.processorInputFormat,
                            "outputFormat" to AudioPathProbe.processorOutputFormat,
                            "decoder" to AudioPathProbe.decoderName,
                            "decoderFormat" to AudioPathProbe.decoderInputFormat,
                            "lastError" to AudioPathProbe.lastError,
                            "positionMs" to player.currentPosition,
                            "bufferedMs" to player.bufferedPosition,
                            "state" to player.playbackState,
                            "tracks" to describeTracks(player.currentTracks),
                            "itemUri" to (
                                player.currentMediaItem?.localConfiguration?.uri?.let {
                                    "${it.scheme}://.../${it.lastPathSegment}"
                                } ?: ""
                                )
                        )
                    )
                }
                probeHandler.postDelayed(this, 5000)
            }
        }
        probeTicker = ticker
        probeHandler.postDelayed(ticker, 5000)
    }

    /** One line per track group: type, mime types, and the selected /
     *  supported flags the track selector saw. */
    private fun describeTracks(tracks: androidx.media3.common.Tracks): String {
        val sb = StringBuilder()
        for (group in tracks.groups) {
            if (sb.isNotEmpty()) sb.append(" | ")
            sb.append("type=").append(group.type)
                .append(" sel=").append(group.isSelected)
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                sb.append(" [").append(format.sampleMimeType)
                    .append(" container=").append(format.containerMimeType)
                    .append(" codecs=").append(format.codecs)
                    .append(" trackSup=").append(group.isTrackSupported(i))
                    .append(" fmtSup=").append(group.getTrackSupport(i))
                    .append("]")
            }
        }
        return sb.toString()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onDestroy() {
        probeTicker?.let { probeHandler.removeCallbacks(it) }
        probeTicker = null
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    /**
     * Session callback: transport, seek, and volume commands from any
     * controller (including the Muse app as the phone's assistant) are
     * handled by the session's default command handling against the
     * player; this callback only adds playback resumption, handing back
     * the player's current items so a controller reconnecting after the
     * process died can resume what was playing.
     */
    private inner class SessionCallback : MediaSession.Callback {
        override fun onPlaybackResumption(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): com.google.common.util.concurrent.ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val player = session.player
            val items = (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }
            val start = if (items.isEmpty()) 0 else player.currentMediaItemIndex
            return com.google.common.util.concurrent.Futures.immediateFuture(
                MediaSession.MediaItemsWithStartPosition(items, start, player.currentPosition)
            )
        }
    }

    companion object {
        /**
         * Start the playback service before touching the player, from a
         * foreground external entry point (the play-from-search
         * activity), where a plain start is legal. startForegroundService
         * stays as the fallback for any caller that is not foreground
         * (e.g. a MediaController client connecting from the background).
         * Returns false when the platform refuses the start.
         */
        fun startForExternalPlay(context: Context): Boolean = runCatching {
            // The play-from-search activity runs in the foreground, so
            // a plain start is allowed; startForegroundService stays as
            // the fallback for any caller that is not (e.g. a MediaController
            // client connecting from the background).
            ContextCompat.startForegroundService(
                context, Intent(context, PlaybackService::class.java)
            )
            true
        }.getOrDefault(false)
    }
}
