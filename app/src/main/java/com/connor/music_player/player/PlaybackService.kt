package com.connor.music_player.player

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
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
 * from the UnifiedPush command path in a process that was woken by a
 * push (see push/MusicPushService and the v1 spike notes in the
 * changelog).
 */
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this, MusicRenderersFactory(this))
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
    }

    /**
     * A started (not just bound) service goes foreground immediately.
     * This is what lets a push-woken process actually play: Android's
     * audio-focus hardening DENIES focus requests from background apps
     * (seen in the v1 spike logcat: "Focus request DENIED ... procState"
     * from ExoPlayer's AudioFocusManager, playback never starts), but
     * an app with a running mediaPlayback foreground service is a
     * normal focus holder. The controller bind alone never promotes
     * the service before playback, and playback cannot begin without
     * focus - the pre-start breaks that circle. Uses Media3's own
     * notification channel and id, so the Media3 notification manager
     * takes this notification over (same id) once playback runs.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        return super.onStartCommand(intent, flags, startId)
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(MEDIA_CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    MEDIA_CHANNEL_ID, "Playback", NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val notification = NotificationCompat.Builder(this, MEDIA_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Music Player")
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this,
            MEDIA_NOTIFICATION_ID,
            notification,
            if (Build.VERSION.SDK_INT >= 29) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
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
        // Media3's DefaultMediaNotification ids, so the pre-start
        // notification and Media3's playback notification are one.
        private const val MEDIA_NOTIFICATION_ID = 1001
        private const val MEDIA_CHANNEL_ID = "media3.session"

        /**
         * Start the playback service in foreground mode (the command
         * path calls this before touching the player). Returns false
         * when the platform refuses the start; the caller then falls
         * back to the trampoline.
         */
        fun startForCommand(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(
                context, Intent(context, PlaybackService::class.java)
            )
            true
        }.getOrDefault(false)
    }
}
