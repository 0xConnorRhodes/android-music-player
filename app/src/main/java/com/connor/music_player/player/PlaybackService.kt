package com.connor.music_player.player

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.connor.music_player.MainActivity

/** Renderers factory whose audio sink carries the ReplayGain processor. */
private class MusicRenderersFactory(context: Context) : DefaultRenderersFactory(context) {
    override fun buildAudioSink(
        context: Context,
        enableFloatOutput: Boolean,
        enableAudioTrackPlaybackParams: Boolean
    ): AudioSink {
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

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onDestroy() {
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
            // a plain start is allowed; startForegroundService stays as the
            // fallback for any caller that is not (e.g. a MediaController
            // client connecting from the background).
            ContextCompat.startForegroundService(
                context, Intent(context, PlaybackService::class.java)
            )
            true
        }.getOrDefault(false)
    }
}
