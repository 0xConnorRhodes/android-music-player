package com.connor.music_player.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.connor.music_player.App
import java.util.concurrent.TimeUnit

/**
 * Periodic safety net for the catalog: every 6 hours on an unmetered-
 * or-any connection, rescan the music folder and republish the catalog
 * + playlists (publish is a no-op diff when nothing changed). The main
 * publish triggers are app open, rescan, and connectivity regain; this
 * worker covers a library that changed while the app stayed closed
 * (Podcasts' periodic sync shape).
 */
class CatalogSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            // Refresh the push registration while we have connectivity:
            // the backend reads this as the device's heartbeat, so a row
            // in daily use never looks stale (see PushStore / STALE_MS on
            // the server).
            com.connor.music_player.push.PushRegistrar.shipSavedEndpoint(applicationContext)
            App.get().rescanAndPublish()
            Result.success()
        } catch (t: Throwable) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "music-catalog-sync"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<CatalogSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
