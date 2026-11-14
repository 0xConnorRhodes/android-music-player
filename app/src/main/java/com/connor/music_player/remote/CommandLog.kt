package com.connor.music_player.remote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One row in the app's recent-command history (also the refusal log). */
data class HistoryEntry(
    val atMs: Long,
    val commandId: String,
    val summary: String,
    val outcome: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("at", atMs).put("id", commandId).put("summary", summary).put("outcome", outcome)

    companion object {
        fun fromJson(o: JSONObject) = HistoryEntry(
            atMs = o.optLong("at"),
            commandId = o.optString("id"),
            summary = o.optString("summary"),
            outcome = o.optString("outcome")
        )
    }
}

/**
 * SharedPreferences persistence for remote commands (the old PushStore,
 * minus everything UnifiedPush): the recent-history list, and the result
 * documents that could not be written to CouchDB yet (offline, or the PUT
 * failed). Pending results persist and are flushed on the next app open or
 * command, the same re-ship-until-confirmed pattern the push path used.
 */
object CommandLog {
    private const val PREFS = "music_remote"
    private const val KEY_HISTORY = "history_json"
    private const val KEY_PENDING_RESULTS = "pending_results_json"
    private const val MAX_HISTORY = 50

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun history(ctx: Context): List<HistoryEntry> {
        val raw = prefs(ctx).getString(KEY_HISTORY, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            arr.optJSONObject(it)?.let(HistoryEntry::fromJson)
        }.reversed()
    }

    fun addHistory(ctx: Context, entry: HistoryEntry) {
        val current = history(ctx).reversed().toMutableList()
        current.add(entry)
        while (current.size > MAX_HISTORY) current.removeAt(0)
        val arr = JSONArray().apply { current.forEach { put(it.toJson()) } }
        prefs(ctx).edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    /** New device id for this install (used as the result doc's device field). */
    fun deviceId(ctx: Context): String {
        val p = prefs(ctx)
        return p.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            p.edit().putString("device_id", it).apply()
        }
    }

    // --- result docs that could not be written yet ---------------------
    // A command that runs while the phone is offline cannot reach CouchDB.
    // The result doc is built once, persisted verbatim, and the flush only
    // has to PUT it, so a rebuild can never disagree with what was logged.

    data class PendingResult(val commandId: String, val docJson: String)

    fun queueResult(ctx: Context, pending: PendingResult) {
        val current = pendingResults(ctx).filter { it.commandId != pending.commandId }
            .toMutableList()
        current.add(pending)
        val arr = JSONArray().apply {
            current.forEach { put(JSONObject().put("id", it.commandId).put("doc", it.docJson)) }
        }
        prefs(ctx).edit().putString(KEY_PENDING_RESULTS, arr.toString()).apply()
    }

    fun pendingResults(ctx: Context): List<PendingResult> {
        val raw = prefs(ctx).getString(KEY_PENDING_RESULTS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            arr.optJSONObject(it)?.let { o ->
                val doc = o.optString("doc")
                if (o.optString("id").isNotBlank() && doc.isNotBlank()) {
                    PendingResult(o.optString("id"), doc)
                } else {
                    null
                }
            }
        }
    }

    fun removePendingResult(ctx: Context, commandId: String) {
        val current = pendingResults(ctx).filter { it.commandId != commandId }
        val arr = JSONArray().apply {
            current.forEach { put(JSONObject().put("id", it.commandId).put("doc", it.docJson)) }
        }
        prefs(ctx).edit().putString(KEY_PENDING_RESULTS, arr.toString()).apply()
    }
}
