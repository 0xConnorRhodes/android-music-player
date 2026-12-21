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
 * Periodic safety net for the catalog: every 6 hours on any
 * connection, re-fetch the server manifest, apply the catalog, and
 * bring downloads in line (the publish is a no-op diff when nothing
 * changed). The main sync triggers are app open and Settings; this
 * worker covers a server library that changed while the app stayed
 * closed (Podcasts' periodic sync shape).
 */
class CatalogSyncWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        return try {
            App.get().syncCatalogAndDownloads(force = true)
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
