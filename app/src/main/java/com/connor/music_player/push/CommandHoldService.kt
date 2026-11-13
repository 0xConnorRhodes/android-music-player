package com.connor.music_player.push

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * A transient foreground service that holds the process out of the
 * cached-app freezer for the duration of one remote command.
 *
 * The freezer is the silent killer of the failure path: when the
 * direct attempt fails (focus denied) and the handler waits up to 20s
 * on the trampoline, Media3 has already dropped the playback
 * service's foreground state (no playback), the process falls back to
 * cached, and Android can freeze it mid-handler - before any result
 * report exists to persist. The command record then sits at "sent"
 * with nothing on the device to flush later (measured 2026-11-12,
 * deny/asleep). A foreground process cannot be frozen.
 *
 * Started by [CommandHandler] before execution, stopped after the
 * result is reported. It is allowed to start from the push wake (same
 * exemption the v1 spike proved for the playback-service pre-start)
 * and uses the SHORT_SERVICE type: Android caps that type at a few
 * minutes, which is exactly the lifetime of one command.
 */
class CommandHoldService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification: Notification =
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Handling remote command")
                .setPriority(NotificationCompat.PRIORITY_MIN)
                .setOngoing(true)
                .build()
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE
        )
        holding = true
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        holding = false
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "command_hold"
        private const val NOTIFICATION_ID = 4712

        /** True while this service holds the process foreground; the
         *  playback service consults it to pick a legal start mode. */
        @Volatile
        var holding: Boolean = false
            private set

        /** Called at the start of one command handling; best-effort -
         *  if the start is refused we degrade to the pre-fix behavior. */
        fun hold(ctx: Context) {
            runCatching {
                val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(
                        android.app.NotificationChannel(
                            CHANNEL_ID, "Remote command in progress",
                            android.app.NotificationManager.IMPORTANCE_MIN
                        )
                    )
                }
                ctx.startForegroundService(
                    Intent(ctx, CommandHoldService::class.java)
                )
            }
        }

        fun release(ctx: Context) {
            runCatching { ctx.stopService(Intent(ctx, CommandHoldService::class.java)) }
        }
    }
}
