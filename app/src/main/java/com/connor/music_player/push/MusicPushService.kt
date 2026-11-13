package com.connor.music_player.push

import android.app.Activity
import android.content.Context
import android.util.Log
import com.connor.music_player.App
import com.connor.music_player.player.CommandExecutor
import com.connor.music_player.player.CommandResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.UnifiedPush
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage

/**
 * UnifiedPush wake via the ntfy distributor app (the Launcher and
 * Reminders pattern). No foreground service of its own, no persistent
 * notification: the distributor starts this service to deliver a
 * command, and playback runs in the Media3 PlaybackService.
 */
class MusicPushService : PushService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        // Persist FIRST, before any network call (one-shot callback).
        PushStore.saveEndpoint(applicationContext, endpoint.url)
        scope.launch { PushRegistrar.shipSavedEndpoint(applicationContext) }
    }

    override fun onMessage(message: PushMessage, instance: String) {
        val raw = runCatching { String(message.content) }.getOrDefault("")
        scope.launch { CommandHandler.handle(applicationContext, raw) }
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        Log.w(TAG, "registration failed: $reason")
    }

    override fun onUnregistered(instance: String) {
        val deviceId = PushStore.deviceId(applicationContext)
        val hadEndpoint = PushStore.endpoint(applicationContext) != null
        PushStore.clearEndpoint(applicationContext)
        if (hadEndpoint) scope.launch { ApiClient.unregisterPush(deviceId) }
    }

    companion object {
        private const val TAG = "MusicPush"
    }
}

object PushRegistrar {
    /** Re-ship the saved endpoint on every app open until the server
     *  confirms it. The server upserts by deviceId, so retries are
     *  idempotent. */
    fun shipSavedEndpoint(ctx: Context): Boolean {
        val endpoint = PushStore.endpoint(ctx) ?: return false
        val ok = ApiClient.registerPush(
            PushStore.deviceId(ctx), endpoint,
            PushStore.deviceName(), PushStore.deviceModel()
        )
        if (ok) PushStore.markRegistered(ctx)
        return ok
    }

    /** Idempotent UnifiedPush registration; safe on every app open. */
    fun register(activity: Activity) {
        if (UnifiedPush.getDistributors(activity).isEmpty()) return
        UnifiedPush.tryUseCurrentOrDefaultDistributor(activity) { success ->
            if (success) {
                UnifiedPush.register(activity, messageForDistributor = "Music Player")
            }
        }
    }
}

/**
 * One signed push in, one command execution and one result report out.
 * Refusals with a known command id are reported as failed results (the
 * 2026-11-12 incident: refused pushes sat at "sent" with no trace);
 * replays and unreadable payloads stay silent. Every received push also
 * refreshes this device's registration as a liveness heartbeat.
 */
object CommandHandler {
    private const val TAG = "MusicCommandHandler"

    suspend fun handle(ctx: Context, raw: String, nowMs: Long = System.currentTimeMillis()) {
        val deviceId = PushStore.deviceId(ctx)
        // Hold the process in the foreground for the duration of the
        // command: a failed direct attempt leaves the process cached
        // and the cached-app freezer can strike mid-handler (before any
        // result report exists to persist), stranding the record at
        // "sent" (measured 2026-11-12, deny/asleep). Foreground
        // processes cannot be frozen; SHORT_SERVICE caps the hold.
        CommandHoldService.hold(ctx)
        // A received push proves this device is alive: refresh its
        // registration (idempotent upsert server-side) so the backend
        // can tell live rows from stale ones. Do this even if the push
        // turns out to be refused - a refusal is exactly the moment the
        // backend most needs a fresh timestamp on the receiving row.
        PushRegistrar.shipSavedEndpoint(ctx)
        // Deliver any reports earlier wakes could not get out (the
        // process may have been frozen before their POSTs completed).
        flushPendingReports(ctx, deviceId)
        val command = try {
            SignedCommand.parse(raw, nowMs, deviceId, isUsed = { PushStore.isUsed(ctx, it) })
        } catch (e: Reject) {
            Log.w(TAG, "refused push: ${e.reason}")
            PushStore.addHistory(ctx, HistoryEntry(nowMs, e.commandId, "push", "rejected: ${e.reason}"))
            // Break the silence that left the 2026-11-12 incident stuck
            // at "sent": an expired/wrong-device/malformed push the app
            // RECEIVED is reported back (with the receiving device id in
            // the body, so the backend can land it as a wrong-device
            // diagnosis). Replays and id-less refusals stay silent - a
            // replay's record already holds the original result.
            if (e.commandId.isNotBlank() && e !is Reject.Replay) {
                report(ctx, e.commandId, deviceId, CommandResult.failed("refused: ${e.reason}"))
            }
            CommandHoldService.release(ctx)
            return
        }
        // Mark used BEFORE acting, so a replay can never execute twice
        // even if the first attempt fails.
        PushStore.markUsed(ctx, command.id)
        val summary = command.action
        val app = ctx.applicationContext as App
        var result = CommandExecutor.execute(app, command.cmd)
        var path = if (result.status == "started") "direct" else "direct-failed"
        if (result.status != "started" && command.action.startsWith("play_")) {
            // Direct background execution could not start playback:
            // audio-focus hardening denies focus to background apps, so
            // the player never unpauses. Fall back to the trampoline,
            // launched through a full-screen-intent notification (a
            // plain startActivity is BAL-blocked from a woken process).
            // The trampoline runs the same command with the app in the
            // foreground, where focus is granted.
            Log.i(TAG, "direct attempt failed for ${command.id}: ${result.reason}")
            val deferred = CommandRelay.register(command.id)
            if (TrampolineLauncher.launch(ctx, command.id, command.cmd)) {
                result = runCatching {
                    kotlinx.coroutines.withTimeout(20_000) { deferred.await() }
                }.getOrDefault(result)
                if (result.status == "started") path = "trampoline"
            }
        }
        // Which start path carried the command is the v1 spike question;
        // keep it observable in logcat and in the app's history.
        Log.i(TAG, "command ${command.id} action=$summary path=$path status=${result.status}")
        PushStore.addHistory(
            ctx,
            HistoryEntry(
                System.currentTimeMillis(), command.id, summary,
                if (result.status == "started") "started" else "failed: ${result.reason}"
            )
        )
        report(ctx, command.id, deviceId, result)
        CommandHoldService.release(ctx)
    }

    /** Report now; if the POST does not land, persist and retry on the
     *  next wake or app open (see PushStore's pending reports). */
    private fun report(ctx: Context, commandId: String, deviceId: String, result: CommandResult) {
        if (!ApiClient.reportResult(commandId, deviceId, result.status, result.reason)) {
            PushStore.queueReport(
                ctx,
                PushStore.PendingReport(commandId, result.status, result.reason)
            )
        }
    }

    fun flushPendingReports(ctx: Context, deviceId: String = PushStore.deviceId(ctx)) {
        for (pending in PushStore.pendingReports(ctx)) {
            if (ApiClient.reportResult(pending.commandId, deviceId, pending.status, pending.reason)) {
                PushStore.removePendingReport(ctx, pending.commandId)
            }
        }
    }
}
