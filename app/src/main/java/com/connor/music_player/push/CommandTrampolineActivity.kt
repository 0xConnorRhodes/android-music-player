package com.connor.music_player.push

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.connor.music_player.App
import com.connor.music_player.player.CommandExecutor
import com.connor.music_player.player.CommandResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Hands a command execution between the push handler (background) and
 * the trampoline activity (foreground), by command id.
 */
object CommandRelay {
    private val pending = mutableMapOf<String, CompletableDeferred<CommandResult>>()

    @Synchronized
    fun register(commandId: String): CompletableDeferred<CommandResult> {
        val deferred = CompletableDeferred<CommandResult>()
        pending[commandId] = deferred
        return deferred
    }

    @Synchronized
    fun complete(commandId: String, result: CommandResult) {
        pending.remove(commandId)?.complete(result)
    }
}

/**
 * Launches the trampoline activity past Android's background activity
 * launch (BAL) block. A plain startActivity from a push-woken process
 * is BAL_BLOCKed (spike evidence in the changelog), but a full-screen
 * intent notification is launched by the system with BAL allowance -
 * the alarm/call mechanism. With the FSI permission not granted (or
 * notifications off) this degrades to a heads-up notification the user
 * taps, or to nothing, and the handler simply reports the direct
 * failure after its wait.
 */
object TrampolineLauncher {
    const val NOTIFICATION_ID = 4711
    private const val CHANNEL_ID = "remote_commands"

    fun launch(ctx: Context, commandId: String, cmd: JSONObject): Boolean {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                android.app.NotificationChannel(
                    CHANNEL_ID,
                    "Remote commands",
                    android.app.NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
        val intent = CommandTrampolineActivity.intent(ctx, commandId, cmd)
        val pendingIntent = android.app.PendingIntent.getActivity(
            ctx,
            commandId.hashCode(),
            intent,
            android.app.PendingIntent.FLAG_IMMUTABLE or
                android.app.PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = androidx.core.app.NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Playing your request")
            .setContentText("Remote command from the agent")
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_CALL)
            .setContentIntent(pendingIntent)
            .setFullScreenIntent(pendingIntent, true)
            .setAutoCancel(true)
            .build()
        return runCatching {
            nm.notify(NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
    }
}

/**
 * The trampoline fallback for remote play commands: a translucent
 * activity that exists only to put the app in the foreground while the
 * command executes, then finishes immediately. The push handler routes
 * a command here when direct background execution fails to start
 * playback; see the v1 spike notes in the changelog for the evidence.
 */
class CommandTrampolineActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dismiss the full-screen-intent notification that woke us.
        runCatching {
            getSystemService(android.app.NotificationManager::class.java)
                .cancel(TrampolineLauncher.NOTIFICATION_ID)
        }
        val commandId = intent.getStringExtra(EXTRA_COMMAND_ID) ?: ""
        val cmdJson = intent.getStringExtra(EXTRA_CMD_JSON) ?: ""
        lifecycleScope.launch {
            val result = try {
                val cmd = JSONObject(cmdJson)
                CommandExecutor.execute(applicationContext as App, cmd)
            } catch (e: Exception) {
                CommandResult.failed(e.message ?: "trampoline execution failed")
            }
            if (commandId.isNotEmpty()) CommandRelay.complete(commandId, result)
            finish()
        }
    }

    companion object {
        private const val EXTRA_COMMAND_ID = "command_id"
        private const val EXTRA_CMD_JSON = "cmd_json"

        fun intent(ctx: Context, commandId: String, cmd: JSONObject): Intent =
            Intent(ctx, CommandTrampolineActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION
                putExtra(EXTRA_COMMAND_ID, commandId)
                putExtra(EXTRA_CMD_JSON, cmd.toString())
            }
    }
}
