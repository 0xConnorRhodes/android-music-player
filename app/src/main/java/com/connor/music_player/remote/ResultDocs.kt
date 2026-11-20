package com.connor.music_player.remote

import org.json.JSONObject

/**
 * The command-result and receipt-ack documents the agent reads from the
 * infra-music_player database. Pure builder, JVM-testable.
 *
 * Result doc (`command:<command-id>`, type `command_result`): the
 * execution verdict - {_id, type, id, action, status: started|failed,
 * reason?, device, receivedVia, updatedAt, trace?, deduped?}. the agent
 * polls status == "started" as the success signal; trace carries the
 * stage timing (see [CommandTrace]).
 *
 * Receipt ack (`ack:<command-id>`, type `command_ack`): written as
 * early as possible when the activity takes a command, BEFORE
 * execution, so the agent can see receipt even when execution or the
 * result write never lands. Shape: {_id, type, id, action, device,
 * receivedVia, receivedAt, coldStart, processAgeMs}. coldStart=true
 * means the process was started for this command (App.onCreate ran
 * within COLD_START_WINDOW_MS of the activity start); false = warm
 * process. processAgeMs is the raw ms since App.onCreate began.
 */
object ResultDocs {

    const val RECEIVED_VIA = "muse_launcher"

    /** A process younger than this when the activity starts was woken by
     *  this command (cold); anything older was already running (warm). */
    const val COLD_START_WINDOW_MS = 2_000L

    fun doc(
        commandId: String,
        action: String,
        status: String,
        reason: String?,
        device: String,
        updatedAtIso: String,
        trace: JSONObject? = null,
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
        if (trace != null) put("trace", trace)
    }

    fun docId(commandId: String): String = "command:$commandId"

    /** Receipt ack doc id: ack:<command_id>, distinct from the result doc. */
    fun ackDocId(commandId: String): String = "ack:$commandId"

    fun ackDoc(
        commandId: String,
        action: String,
        device: String,
        receivedAtIso: String,
        coldStart: Boolean,
        processAgeMs: Long,
    ): JSONObject = JSONObject().apply {
        put("_id", ackDocId(commandId))
        put("type", "command_ack")
        put("id", commandId)
        put("action", action)
        put("device", device)
        put("receivedVia", RECEIVED_VIA)
        put("receivedAt", receivedAtIso)
        put("coldStart", coldStart)
        put("processAgeMs", processAgeMs)
    }
}
