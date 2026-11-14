package com.connor.music_player.remote

import com.connor.music_player.App
import com.connor.music_player.data.nowIso
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Publishes one command result to CouchDB, persisting the doc verbatim
 * when the write cannot land (offline, PUT failed) so a later flush sends
 * exactly what was logged. Fired after every remote command, from the
 * command activity (delivery) and on app open (flush).
 */
object RemoteResults {

    /** Build, PUT, and queue-on-failure. Returns true when the doc landed. */
    suspend fun publish(
        app: App,
        commandId: String,
        action: String,
        status: String,
        reason: String?,
    ): Boolean {
        val doc = ResultDocs.doc(
            commandId = commandId,
            action = action,
            status = status,
            reason = reason,
            device = app.settings.deviceName,
            updatedAtIso = nowIso(),
        )
        return publishDoc(app, commandId, doc)
    }

    suspend fun publishDoc(app: App, commandId: String, doc: JSONObject): Boolean {
        val landed = app.sync.putResultDoc(doc)
        if (!landed) {
            CommandLog.queueResult(
                app,
                CommandLog.PendingResult(commandId, doc.toString()),
            )
        }
        return landed
    }

    /** Send everything earlier runs could not. Called on app open. */
    suspend fun flushPending(app: App) = withContext(Dispatchers.IO) {
        for (pending in CommandLog.pendingResults(app)) {
            val doc = runCatching { JSONObject(pending.docJson) }.getOrNull() ?: continue
            if (app.sync.putResultDoc(doc)) {
                CommandLog.removePendingResult(app, pending.commandId)
            }
        }
    }
}
