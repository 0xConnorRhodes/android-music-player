package com.connor.music_player.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.core.app.NotificationCompat
import androidx.lifecycle.lifecycleScope
import com.connor.music_player.App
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
 * playback then never begins). Executes the command against
 * [CommandExecutor], logs to the command history, publishes a result
 * document to CouchDB for the agent, and finishes immediately. A failed
 * command posts a notification with the raw reason (Connor's rule: no
 * sanitized errors).
 */
class RemoteCommandActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cmdJson = intent?.getStringExtra(EXTRA_CMD) ?: ""
        val commandId = intent?.getStringExtra(EXTRA_COMMAND_ID) ?: ""
        lifecycleScope.launch {
            val app = applicationContext as App
            val result = runCatching {
                val cmd = JSONObject(cmdJson)
                val action = cmd.optString("action", "")
                val executed = CommandExecutor.execute(app, cmd)
                publishResult(app, commandId, action, executed)
                executed
            }.getOrElse { e ->
                // Unreadable or blank cmd, or a crash mid-execution: the raw
                // error is the report (history + result doc + notification).
                val reason = e.message ?: e.javaClass.simpleName
                CommandResult.failed(reason).also {
                    publishResult(app, commandId, "", it)
                }
            }
            logToHistory(this@RemoteCommandActivity, commandId, cmdJson, result)
            if (result.status != "started") {
                notifyFailure(this@RemoteCommandActivity, result.reason)
            }
            Log.i(TAG, "remote command id=$commandId status=${result.status} reason=${result.reason}")
            finish()
        }
    }

    private suspend fun publishResult(app: App, commandId: String, action: String, result: CommandResult) {
        if (commandId.isBlank()) return
        RemoteResults.publish(app, commandId, action, result.status, result.reason.ifBlank { null })
    }

    private fun logToHistory(ctx: Context, commandId: String, cmdJson: String, result: CommandResult) {
        val action = runCatching { JSONObject(cmdJson).optString("action", "") }.getOrDefault("")
        CommandLog.addHistory(
            ctx,
            HistoryEntry(
                atMs = System.currentTimeMillis(),
                commandId = commandId,
                summary = action,
                outcome = if (result.status == "started") "started" else "failed: ${result.reason}",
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
