package com.connor.music_player.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import com.connor.music_player.App
import com.connor.music_player.data.nowIso
import com.connor.music_player.player.CommandExecutor
import com.connor.music_player.player.CommandResult
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The remote front door (since v4): Muse Launcher fires this activity with
 * the gadget `intent` command - component
 * `com.connor.music_player/.remote.RemoteCommandActivity`, action
 * [ACTION_COMMAND], extras [EXTRA_CMD] (string, JSON command object with
 * the same shape the signed push carried) and [EXTRA_COMMAND_ID] (string,
 * the agent's command id; result documents are keyed by it). This replaces
 * the signed UnifiedPush path entirely.
 *
 * A translucent trampoline, exactly like the push path's fallback: being
 * an activity puts the app in the foreground, where Android grants
 * audio focus (the spike finding - background processes are denied, and
 * playback then never begins).
 *
 * Since v9, the sequence is instrumented end to end (the latency work):
 *
 * 1. Receipt ack doc `ack:<command_id>` is queued for write BEFORE
 *    execution, in its own coroutine on the application scope - a slow
 *    or failed ack write never delays playback. Carries coldStart
 *    (was this process woken by the command?) and processAgeMs.
 * 2. Pending result/ack docs from earlier runs flush on every command
 *    (not just app open), also out of band.
 * 3. A [CommandTrace] marks each stage (activity created, executor
 *    started, service start, controller ready, play called, playing
 *    confirmed, execution done, result built) and every CouchDB write
 *    attempt; the trace lands in the result doc, the on-phone history,
 *    and structured RemoteCommand logcat lines.
 * 4. A duplicate command_id (caller retry) does NOT execute again -
 *    the stored result doc is re-published with a fresh updatedAt and
 *    deduped=true, because next/previous/queue edits are not idempotent.
 *
 * Executes against [CommandExecutor], logs to the command history,
 * publishes a result document to CouchDB for the agent, and finishes
 * immediately. A failed command posts a notification with the raw
 * reason (Connor's rule: no sanitized errors).
 */
class RemoteCommandActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext as App
        val cmdJson = intent?.getStringExtra(EXTRA_CMD) ?: ""
        val commandId = intent?.getStringExtra(EXTRA_COMMAND_ID) ?: ""
        val action = runCatching { JSONObject(cmdJson).optString("action", "") }.getOrDefault("")
        val trace = CommandTrace(TAG, commandId)
        trace.mark("activity_created")

        // Out-of-band work (ack write, pending flush) must never delay
        // execution: both run on the application scope, not this
        // activity's lifecycle scope.
        if (commandId.isNotBlank()) {
            app.applicationScope.launch {
                val ageMs = SystemClock.elapsedRealtime() - app.startedElapsedMs
                val ack = ResultDocs.ackDoc(
                    commandId = commandId,
                    action = action,
                    device = app.settings.deviceName,
                    receivedAtIso = nowIso(),
                    coldStart = ageMs < ResultDocs.COLD_START_WINDOW_MS,
                    processAgeMs = ageMs,
                )
                RemoteResults.publishAck(app, ack, trace)
            }
            app.applicationScope.launch { RemoteResults.flushPending(app) }
        }

        lifecycleScope.launch {
            val result: CommandResult
            var doc: JSONObject? = null
            if (commandId.isNotBlank() && isDuplicate(app, commandId)) {
                // Duplicate delivery (caller retried with the same id):
                // never execute again; refresh + re-publish the stored doc.
                result = republishDuplicate(app, commandId, trace)
                trace.mark("execution_done")
            } else {
                result = runCatching {
                    val cmd = JSONObject(cmdJson)
                    trace.mark("executor_started")
                    val executed = CommandExecutor.execute(app, cmd, trace)
                    executed
                }.getOrElse { e ->
                    // Unreadable or blank cmd, or a crash mid-execution: the raw
                    // error is the report (history + result doc + notification).
                    trace.mark("executor_started", "threw ${e.javaClass.simpleName}")
                    CommandResult.failed(e.message ?: e.javaClass.simpleName)
                }
                trace.mark("execution_done")
                doc = ResultDocs.doc(
                    commandId = commandId,
                    action = action,
                    status = result.status,
                    reason = result.reason.ifBlank { null },
                    device = app.settings.deviceName,
                    updatedAtIso = nowIso(),
                    trace = trace.toJson(),
                )
                trace.mark("result_built")
                if (commandId.isNotBlank()) {
                    // Consumed the id the moment the command EXECUTED, not
                    // when the publish lands: a caller retry while offline
                    // must never double-execute next/previous/queue edits.
                    CommandLog.recordUsedResult(app, CommandLog.UsedResult(commandId, doc.toString()))
                    publishResult(app, commandId, doc, knownNew = true, trace)
                }
            }
            logToHistory(this@RemoteCommandActivity, commandId, action, result, trace)
            if (result.status != "started") {
                notifyFailure(this@RemoteCommandActivity, result.reason)
            }
            Log.i(TAG, "remote command id=$commandId status=${result.status} reason=${result.reason}")
            finish()
        }
    }

    /** True when this command id already has a (executed-and-recorded)
     *  result in the used-command store. */
    private fun isDuplicate(app: App, commandId: String): Boolean =
        CommandLog.usedResultDoc(app, commandId) != null

    /** Re-publish the stored result doc with a fresh updatedAt (and
     *  deduped=true) so the agent's poll loop sees the re-delivery. The
     *  doc already exists in CouchDB, so knownNew=false. Never executes
     *  (next/previous/queue edits are not idempotent). The prior run's
     *  status AND reason come back, so a retried failure still reports
     *  its real reason. */
    private suspend fun republishDuplicate(app: App, commandId: String, trace: CommandTrace): CommandResult {
        val stored = CommandLog.usedResultDoc(app, commandId)
            ?: return CommandResult.failed("duplicate command id with no stored result")
        val prior = runCatching { JSONObject(stored) }.getOrElse {
            return CommandResult.failed("stored result unreadable")
        }
        val status = prior.optString("status", "unknown")
        val reason = prior.optString("reason", "")
        Log.w(TAG, "duplicate command id=$commandId (prior status=$status) - not executing again")
        trace.mark("duplicate_detected", "prior status=$status")
        val doc = prior.put("updatedAt", nowIso()).put("deduped", true)
        publishResult(app, commandId, doc, knownNew = false, trace)
        return if (status == "failed") CommandResult.failed(reason.ifBlank { "prior run failed" }) else CommandResult(status, reason)
    }

    private suspend fun publishResult(app: App, commandId: String, doc: JSONObject, knownNew: Boolean, trace: CommandTrace? = null) {
        val put = RemoteResults.publishDoc(app, commandId, doc, knownNew)
        trace?.let { t ->
            put.attempts.forEachIndexed { i, attempt ->
                t.addAttempt(
                    target = "result",
                    attempt = i + 1,
                    startElapsedMs = attempt.startElapsedMs,
                    endElapsedMs = attempt.endElapsedMs,
                    ok = attempt.ok,
                    httpCode = attempt.httpCode,
                    error = attempt.error,
                    online = put.online,
                )
            }
        }
        Log.i(
            TAG,
            "result publish id=$commandId landed=${put.landed} attempts=${put.attempts.size} online=${put.online}",
        )
        if (!put.landed) {
            Log.w(TAG, "result publish failed: id=$commandId ${put.failureInfo()}")
        }
    }

    private fun logToHistory(ctx: Context, commandId: String, action: String, result: CommandResult, trace: CommandTrace) {
        CommandLog.addHistory(
            ctx,
            HistoryEntry(
                atMs = System.currentTimeMillis(),
                commandId = commandId,
                summary = action,
                outcome = if (result.status == "started") "started" else "failed: ${result.reason}",
                traceJson = trace.toJson().toString(),
            ),
        )
    }

    private fun notifyFailure(ctx: Context, reason: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Remote commands", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        val notification: Notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Music command failed")
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    companion object {
        private const val TAG = "RemoteCommand"
        private const val CHANNEL_ID = "remote_commands"
        private const val NOTIFICATION_ID = 4712

        /** The action Muse Launcher's `intent` command fires. */
        const val ACTION_COMMAND = "com.connor.music_player.remote.COMMAND"
        const val EXTRA_CMD = "cmd"
        const val EXTRA_COMMAND_ID = "command_id"

        fun intent(ctx: Context, commandId: String, cmd: JSONObject): Intent =
            Intent(ctx, RemoteCommandActivity::class.java).apply {
                setAction(ACTION_COMMAND)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
                putExtra(EXTRA_CMD, cmd.toString())
                if (commandId.isNotBlank()) putExtra(EXTRA_COMMAND_ID, commandId)
            }
    }
}
