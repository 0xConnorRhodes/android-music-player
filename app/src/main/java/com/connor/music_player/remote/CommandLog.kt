package com.connor.music_player.remote

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** One row in the app's recent-command history (also the refusal log).
 *  [traceJson] is the optional CommandTrace JSON mirrored from the run
 *  (same object embedded in the result doc), so stage timing survives
 *  on-phone even when CouchDB is unreachable. */
data class HistoryEntry(
    val atMs: Long,
    val commandId: String,
    val summary: String,
    val outcome: String,
    val traceJson: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("at", atMs)
        put("id", commandId)
        put("summary", summary)
        put("outcome", outcome)
        if (traceJson != null) put("trace", JSONObject(traceJson))
    }

    companion object {
        fun fromJson(o: JSONObject) = HistoryEntry(
            atMs = o.optLong("at"),
            commandId = o.optString("id"),
            summary = o.optString("summary"),
            outcome = o.optString("outcome"),
            traceJson = o.optJSONObject("trace")?.toString()
        )
    }
}

/**
 * SharedPreferences persistence for remote commands (the old PushStore,
 * minus everything UnifiedPush): the recent-history list (with the
 * command trace mirrored in), the result documents that could not be
 * written to CouchDB yet (queued verbatim, flushed on the next app open
 * OR next remote command), the same for receipt-ack docs, and the
 * used-command-id map backing duplicate-command dedupe.
 */
object CommandLog {
    private const val PREFS = "music_remote"
    private const val KEY_HISTORY = "history_json"
    private const val KEY_PENDING_RESULTS = "pending_results_json"
    private const val KEY_PENDING_ACKS = "pending_acks_json"
    private const val KEY_USED_RESULTS = "used_results_json"
    private const val MAX_HISTORY = 50
    private const val MAX_USED = 200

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

    // --- used command ids (duplicate-command dedupe) --------------------
    // command_id -> the result doc JSON of the execution that consumed
    // it. A re-delivery of the same id (caller retry after a timeout)
    // must NOT execute again (next/previous/queue edits are not
    // idempotent): the stored doc is re-published with a fresh
    // updatedAt instead. Capped at MAX_USED ids.

    data class UsedResult(val commandId: String, val docJson: String)

    fun recordUsedResult(ctx: Context, used: UsedResult) {
        val current = usedResults(ctx).filter { it.commandId != used.commandId }.toMutableList()
        current.add(used)
        while (current.size > MAX_USED) current.removeAt(0)
        val arr = JSONArray().apply {
            current.forEach { put(JSONObject().put("id", it.commandId).put("doc", it.docJson)) }
        }
        prefs(ctx).edit().putString(KEY_USED_RESULTS, arr.toString()).apply()
    }

    /** The result doc of a prior execution for [commandId], or null. */
    fun usedResultDoc(ctx: Context, commandId: String): String? =
        usedResults(ctx).firstOrNull { it.commandId == commandId }?.docJson

    private fun usedResults(ctx: Context): List<UsedResult> {
        val raw = prefs(ctx).getString(KEY_USED_RESULTS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            arr.optJSONObject(it)?.let { o ->
                val doc = o.optString("doc")
                if (o.optString("id").isNotBlank() && doc.isNotBlank()) {
                    UsedResult(o.optString("id"), doc)
                } else {
                    null
                }
            }
        }
    }

    // --- docs that could not be written yet -----------------------------
    // A command that runs while the phone is offline cannot reach CouchDB.
    // The result/ack doc is built once, persisted verbatim, and the flush
    // only has to PUT it, so a rebuild can never disagree with what was
    // logged. [info] carries the last publish failure details (attempt
    // count, online check, http code or exception) so the failure is
    // visible beyond the silent false the old path returned.

    data class PendingResult(val commandId: String, val docJson: String, val info: String? = null)

    fun queueResult(ctx: Context, pending: PendingResult) {
        val current = pendingResults(ctx).filter { it.commandId != pending.commandId }
            .toMutableList()
        current.add(pending)
        val arr = JSONArray().apply {
            current.forEach {
                put(JSONObject().put("id", it.commandId).put("doc", it.docJson).apply {
                    if (it.info != null) put("info", it.info)
                })
            }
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
                    PendingResult(o.optString("id"), doc, o.optString("info").ifBlank { null })
                } else {
                    null
                }
            }
        }
    }

    fun removePendingResult(ctx: Context, commandId: String) {
        val current = pendingResults(ctx).filter { it.commandId != commandId }
        val arr = JSONArray().apply {
            current.forEach {
                put(JSONObject().put("id", it.commandId).put("doc", it.docJson).apply {
                    if (it.info != null) put("info", it.info)
                })
            }
        }
        prefs(ctx).edit().putString(KEY_PENDING_RESULTS, arr.toString()).apply()
    }

    // Receipt-ack docs queue separately (keyed by the same command id, so
    // they cannot share the result queue) and flush with the results.

    fun queueAck(ctx: Context, ackDocId: String, docJson: String, info: String? = null) {
        val current = pendingAcks(ctx).filter { it.commandId != ackDocId }.toMutableList()
        current.add(PendingResult(ackDocId, docJson, info))
        val arr = JSONArray().apply {
            current.forEach {
                put(JSONObject().put("id", it.commandId).put("doc", it.docJson).apply {
                    if (it.info != null) put("info", it.info)
                })
            }
        }
        prefs(ctx).edit().putString(KEY_PENDING_ACKS, arr.toString()).apply()
    }

    fun pendingAcks(ctx: Context): List<PendingResult> {
        val raw = prefs(ctx).getString(KEY_PENDING_ACKS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            arr.optJSONObject(it)?.let { o ->
                val doc = o.optString("doc")
                if (o.optString("id").isNotBlank() && doc.isNotBlank()) {
                    PendingResult(o.optString("id"), doc, o.optString("info").ifBlank { null })
                } else {
                    null
                }
            }
        }
    }

    fun removePendingAck(ctx: Context, ackDocId: String) {
        val current = pendingAcks(ctx).filter { it.commandId != ackDocId }
        val arr = JSONArray().apply {
            current.forEach {
                put(JSONObject().put("id", it.commandId).put("doc", it.docJson).apply {
                    if (it.info != null) put("info", it.info)
                })
            }
        }
        prefs(ctx).edit().putString(KEY_PENDING_ACKS, arr.toString()).apply()
    }
}
