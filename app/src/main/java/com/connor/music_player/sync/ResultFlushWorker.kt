package com.connor.music_player.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.connor.music_player.App
import com.connor.music_player.remote.CommandLog
import com.connor.music_player.remote.RemoteResults
import java.util.concurrent.TimeUnit

/**
 * Bounded retry for queued command result/ack docs (RemoteResults).
 *
 * A doc queues when its CouchDB write fails (offline, locked phone,
 * cold network). The flush triggers used to be only the next remote
 * command and process start; the player process lives for days, so a
 * result sat on the phone for over 40 minutes on 2026-12-05 and
 * the agent's confirmation loop saw nothing. This worker is armed
 * whenever a doc is queued (and whenever a flush leaves docs
 * behind): with network required and exponential backoff from 30s,
 * a queued doc lands within a few minutes while the phone has
 * connectivity, and WorkManager keeps the retry alive across
 * process death.
 */
class ResultFlushWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = App.get()
        RemoteResults.flushPending(app)
        val remaining = CommandLog.pendingResults(app).size + CommandLog.pendingAcks(app).size
        return if (shouldRetry(remaining)) Result.retry() else Result.success()
    }

    companion object {
        private const val WORK_NAME = "music-result-flush"

        /** Retry while anything is still queued; success only once
         *  both queues have drained. */
        fun shouldRetry(remaining: Int): Boolean = remaining > 0

        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<ResultFlushWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            // APPEND_OR_REPLACE: a doc queued while an earlier retry
            // chain is still pending gets its own later attempt; a
            // finished chain is replaced outright.
            WorkManager.getInstance(context).enqueueUniqueWork(
                WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request
            )
        }
    }
}
