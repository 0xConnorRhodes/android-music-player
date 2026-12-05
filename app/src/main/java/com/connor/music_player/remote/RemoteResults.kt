package com.connor.music_player.remote

import com.connor.music_player.App
import com.connor.music_player.data.nowIso
import com.connor.music_player.sync.ResultFlushWorker
import com.connor.music_player.sync.SyncEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Publishes command result and receipt-ack docs to CouchDB, persisting
 * the doc verbatim when the write cannot land (offline, PUT failed) so
 * a later flush sends exactly what was logged. Fired after every remote
 * command (the command activity) and flushed on app open AND on every
 * remote command, so a queued doc retries on the next opportunity.
 * Queueing also arms a bounded WorkManager retry ([ResultFlushWorker]),
 * so a doc no longer waits on those triggers alone: the player process
 * lives for days, and a result queued on a cold, locked phone sat for
 * over 40 minutes on 2026-12-05 before another command flushed it.
 *
 * Every publish returns a [SyncEngine.ResultPut]: landed verdict, the
 * online-check result, and each PUT attempt's outcome - recorded in the
 * command trace, the queue state, and logcat. Publish failures are
 * never silent anymore.
 */
object RemoteResults {

    private const val TAG = "RemoteCommand"

    /**
     * PUT the result doc (usually `knownNew = true`: a fresh command id
     * skips the rev-fetch round trip; a 409 still self-heals). On
     * failure the doc is queued with the failure details. Returns the
     * write report for the trace.
     */
    suspend fun publishDoc(
        app: App,
        commandId: String,
        doc: JSONObject,
        knownNew: Boolean = true,
    ): SyncEngine.ResultPut {
        val put = app.sync.putResultDoc(doc, knownNew)
        if (!put.landed) {
            val info = put.failureInfo()
            CommandLog.queueResult(app, CommandLog.PendingResult(commandId, doc.toString(), info))
            android.util.Log.w(TAG, "result publish failed, queued: id=$commandId $info")
            scheduleFlushRetry(app)
        }
        return put
    }

    /**
     * Write the receipt ack doc. Fire-and-forget from the caller's
     * perspective (the activity launches it in its own coroutine BEFORE
     * execution): a slow or failed ack write never delays playback.
     * Failures queue the ack (flushed with the results) and log.
     */
    suspend fun publishAck(app: App, ackDoc: JSONObject, trace: CommandTrace?): SyncEngine.ResultPut {
        val ackId = ackDoc.getString("_id")
        val start = android.os.SystemClock.elapsedRealtime()
        val put = app.sync.putResultDoc(ackDoc, knownNew = true)
        val end = android.os.SystemClock.elapsedRealtime()
        if (trace != null) {
            trace.addAttempt(
                target = "ack",
                attempt = 1,
                startElapsedMs = start,
                endElapsedMs = end,
                ok = put.landed,
                httpCode = put.attempts.lastOrNull()?.httpCode,
                error = put.attempts.lastOrNull()?.error,
                online = put.online,
            )
        }
        if (!put.landed) {
            val info = put.failureInfo()
            CommandLog.queueAck(app, ackId, ackDoc.toString(), info)
            android.util.Log.w(TAG, "ack publish failed, queued: id=$ackId $info")
            scheduleFlushRetry(app)
        }
        return put
    }

    /**
     * Send everything earlier runs could not. Called on app open AND on
     * every remote command (the activity), per the protocol doc's
     * "flushes on the next app open or command" promise - which the old
     * code only half-kept (app open only).
     */
    suspend fun flushPending(app: App) = withContext(Dispatchers.IO) {
        for (pending in CommandLog.pendingAcks(app)) {
            val doc = runCatching { JSONObject(pending.docJson) }.getOrNull() ?: continue
            // 08: retries report their outcome too - no silent flushes.
            val put = app.sync.putResultDoc(doc, knownNew = false)
            if (put.landed) {
                CommandLog.removePendingAck(app, pending.commandId)
            } else {
                android.util.Log.w(TAG, "ack flush failed, still queued: id=${pending.commandId} ${put.failureInfo()}")
            }
        }
        for (pending in CommandLog.pendingResults(app)) {
            val doc = runCatching { JSONObject(pending.docJson) }.getOrNull() ?: continue
            val put = app.sync.putResultDoc(doc, knownNew = false)
            if (put.landed) {
                CommandLog.removePendingResult(app, pending.commandId)
                CommandLog.recordUsedResult(app, CommandLog.UsedResult(pending.commandId, pending.docJson))
            } else {
                android.util.Log.w(TAG, "result flush failed, still queued: id=${pending.commandId} ${put.failureInfo()}")
            }
        }
        if (CommandLog.pendingResults(app).isNotEmpty() || CommandLog.pendingAcks(app).isNotEmpty()) {
            android.util.Log.w(TAG, "flush left docs queued; bounded retry armed")
            scheduleFlushRetry(app)
        }
    }

    /**
     * Arm the bounded WorkManager retry for the queued docs
     * ([ResultFlushWorker]). Called whenever a doc is queued and
     * whenever a flush leaves docs behind. A scheduling failure (no
     * WorkManager, e.g. under unit tests) must never break the
     * publish path, so it is caught and logged.
     */
    private fun scheduleFlushRetry(app: App) {
        runCatching { ResultFlushWorker.schedule(app) }
            .onFailure { android.util.Log.w(TAG, "flush retry not scheduled: ${it.message}") }
    }
}
