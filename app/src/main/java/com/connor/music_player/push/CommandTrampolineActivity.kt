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
 * The trampoline fallback for remote play commands: a translucent
 * activity that exists only to put the app in the foreground while the
 * command executes, then finishes immediately. The push handler routes
 * a command here when direct background execution fails to start
 * playback (the Android background foreground-service restriction);
 * see the v1 spike notes in the changelog for which path carries a
 * command on a woken process.
 */
class CommandTrampolineActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
