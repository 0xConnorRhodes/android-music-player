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
 * from the remote command path: the launcher-fired command activity
 * runs in the foreground (where audio focus is granted and plain
 * startService is allowed; see remote/RemoteCommandActivity and the
 * v1 spike notes in the changelog).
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

    companion object {
        /**
         * Start the playback service before touching the player. While
         * the command hold runs the process is foreground, so a plain
         * startService is legal - and it does NOT create a
         * startForegroundService obligation that Media3 would only
         * satisfy once playback actually runs. That obligation was the
         * silent killer on the failure path: a command that could not
         * start playback (focus denied) left it open and Android ANR-
         * killed the process ~10s later, before the result report
         * could land (2026-11-12, deny/asleep: record stuck at
         * "sent", no ANR dialog shown for this type).
         *
         * The hold itself is what lets a push-woken process hold audio
         * focus: Android's hardening DENIES focus requests from
         * background apps (v1 spike logcat), an app with a running
         * foreground service is a normal focus holder. Returns false
         * when the platform refuses the start; the caller then falls
         * back to the trampoline.
         */
        fun startForCommand(context: Context): Boolean = runCatching {
            // The remote command activity runs in the foreground, so a
            // plain start is allowed; startForegroundService stays as the
            // fallback for any caller that is not (e.g. a MediaController
            // client connecting from the background).
            ContextCompat.startForegroundService(
                context, Intent(context, PlaybackService::class.java)
            )
            true
        }.getOrDefault(false)
    }
}
