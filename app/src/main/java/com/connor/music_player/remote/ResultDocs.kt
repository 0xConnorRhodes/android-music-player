package com.connor.music_player.remote

import org.json.JSONObject

/**
 * The command-result document the agent reads from the infra-music_player
 * database (`command:<command-id>`) to learn whether a playback command
 * actually ran: the launcher's own result only says the intent was fired,
 * not that playback started. Pure builder, JVM-testable. Shape:
 * {_id, type, id, action, status: started|failed, reason?, device,
 * receivedVia, updatedAt}.
 */
object ResultDocs {

    const val RECEIVED_VIA = "muse_launcher"

    fun doc(
        commandId: String,
        action: String,
        status: String,
        reason: String?,
        device: String,
        updatedAtIso: String,
    ): JSONObject = JSONObject().apply {
        put("_id", docId(commandId))
        put("type", "command_result")
        put("id", commandId)
        put("action", action)
        put("status", status)
        if (!reason.isNullOrEmpty()) put("reason", reason)
        put("device", device)
        put("receivedVia", RECEIVED_VIA)
        put("updatedAt", updatedAtIso)
    }

    fun docId(commandId: String): String = "command:$commandId"
}
