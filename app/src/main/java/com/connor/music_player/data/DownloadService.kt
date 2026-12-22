package com.connor.music_player.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.connor.music_player.App
import com.connor.music_player.MainActivity

/**
 * Foreground service that keeps downloads running with the app in
 * the background and shows progress. The queue itself lives in
 * [MusicDownloadQueue]; this service only owns the notification and
 * the process lifetime, mirroring Movie Player's DownloadService.
 * It stops itself when nothing is queued or downloading (paused,
 * failed, and Wi-Fi-waiting records do not hold it open once the
 * engine has nothing runnable; a queue of only waiting records
 * renders the waiting state and stops).
 */
class DownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // Channels exist only on API 26+; on 24/25 NotificationCompat
        // falls back to the pre-channel behavior, which is the
        // intended floor.
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val queue = App.get().downloadQueue
        queue.onQueueChanged = { records -> render(records) }
        startForegroundWith(queue.records.value)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val queue = App.get().downloadQueue
        when (intent?.action) {
            ACTION_PAUSE -> intent.getStringExtra(EXTRA_RELPATH)
                ?.let { queue.pause(it) }
            ACTION_CANCEL -> intent.getStringExtra(EXTRA_RELPATH)
                ?.let { queue.cancel(it) }
        }
        render(queue.records.value)
        return START_STICKY
    }

    override fun onDestroy() {
        val queue = App.get().downloadQueue
        if (queue.onQueueChanged != null) queue.onQueueChanged = null
        queue.persistNow()
        super.onDestroy()
    }

    private fun render(records: List<DownloadRecord>) {
        val active = records.filter {
            it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.QUEUED
        }
        if (active.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager?.notify(NOTIFICATION_ID, buildNotification(active))
    }

    private fun startForegroundWith(records: List<DownloadRecord>) {
        val active = records.filter {
            it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.QUEUED
        }
        val notification = buildNotification(active)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(active: List<DownloadRecord>): Notification {
        val current = active.firstOrNull {
            it.status == DownloadStatus.DOWNLOADING
        } ?: active.firstOrNull()
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentIntent(openIntent)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (current == null) {
            builder.setContentTitle("Downloads")
        } else {
            val queue = App.get().downloadQueue
            val waiting = queue.waitingForWifi(current)
            builder.setContentTitle(
                when {
                    waiting -> "Waiting for Wi-Fi"
                    current.status == DownloadStatus.DOWNLOADING -> "Downloading music"
                    else -> "Download queued"
                }
            )
            val position = active.indexOf(current) + 1
            builder.setContentText(
                current.title +
                    if (active.size > 1) " ($position of ${active.size})" else ""
            )
            if (current.size > 0 && !waiting) {
                val percent = (current.bytesDone * 100 / current.size)
                    .toInt().coerceIn(0, 100)
                builder.setProgress(100, percent, false)
                builder.setSubText(
                    "${formatSize(current.bytesDone)} of ${formatSize(current.size)}"
                )
            } else {
                builder.setProgress(0, 0, true)
            }
            builder.addAction(
                0, "Pause",
                actionIntent(ACTION_PAUSE, current.relPath, 1),
            )
            builder.addAction(
                0, "Cancel",
                actionIntent(ACTION_CANCEL, current.relPath, 2),
            )
        }
        return builder.build()
    }

    private fun actionIntent(action: String, relPath: String, code: Int): PendingIntent =
        PendingIntent.getService(
            this, code,
            Intent(this, DownloadService::class.java)
                .setAction(action)
                .putExtra(EXTRA_RELPATH, relPath),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val NOTIFICATION_ID = 7001
        private const val ACTION_PAUSE = "com.connor.music_player.downloads.PAUSE"
        private const val ACTION_CANCEL = "com.connor.music_player.downloads.CANCEL"
        private const val EXTRA_RELPATH = "relpath"

        fun start(context: Context) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) {
                    context.startForegroundService(
                        Intent(context, DownloadService::class.java)
                    )
                } else {
                    context.startService(
                        Intent(context, DownloadService::class.java)
                    )
                }
            }
        }
    }
}

/** "1.2 MB" style sizes for notifications and the Downloads section. */
fun formatDownloadSize(bytes: Long): String = when {
    bytes < 0 -> "?"
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024 * 1024 * 1024 -> {
        val mb = bytes / (1024.0 * 1024.0)
        if (mb >= 100) "${mb.toInt()} MB" else "${(mb * 10).toInt() / 10.0} MB"
    }
    else -> {
        val gb = bytes / (1024.0 * 1024.0 * 1024.0)
        "${(gb * 10).toInt() / 10.0} GB"
    }
}

private fun formatSize(bytes: Long): String = formatDownloadSize(bytes)
