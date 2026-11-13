package com.connor.music_player.push

import android.content.Context
import android.os.Build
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
 * SharedPreferences persistence (Launcher LocalStore pattern): push
 * endpoint + device id, used command IDs (replay guard, capped), and
 * the recent-history list.
 */
object PushStore {
    private const val PREFS = "music_push"
    private const val KEY_ENDPOINT = "push_endpoint"
    private const val KEY_DEVICE = "device_id"
    private const val KEY_REGISTERED = "endpoint_registered"
    private const val KEY_USED = "used_command_ids"
    private const val KEY_HISTORY = "history_json"
    private const val MAX_USED = 200
    private const val MAX_HISTORY = 50

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun deviceId(ctx: Context): String {
        val p = prefs(ctx)
        return p.getString(KEY_DEVICE, null) ?: UUID.randomUUID().toString().also {
            p.edit().putString(KEY_DEVICE, it).apply()
        }
    }

    fun deviceName(): String = Build.MODEL ?: "Android device"
    fun deviceModel(): String = listOfNotNull(Build.MANUFACTURER, Build.MODEL)
        .joinToString(" ").trim()

    fun saveEndpoint(ctx: Context, endpoint: String) {
        prefs(ctx).edit().putString(KEY_ENDPOINT, endpoint)
            .putBoolean(KEY_REGISTERED, false).apply()
    }

    fun endpoint(ctx: Context): String? = prefs(ctx).getString(KEY_ENDPOINT, null)
    fun markRegistered(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_REGISTERED, true).apply()
    }

    fun clearEndpoint(ctx: Context) {
        prefs(ctx).edit().remove(KEY_ENDPOINT).putBoolean(KEY_REGISTERED, false).apply()
    }

    fun isUsed(ctx: Context, id: String): Boolean =
        prefs(ctx).getStringSet(KEY_USED, emptySet())?.contains(id) == true

    fun markUsed(ctx: Context, id: String) {
        val p = prefs(ctx)
        val current = (p.getStringSet(KEY_USED, emptySet()) ?: emptySet()).toMutableList()
        current.remove(id)
        current.add(id)
        while (current.size > MAX_USED) current.removeAt(0)
        p.edit().putStringSet(KEY_USED, current.toSet()).apply()
    }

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

    // --- result reports that could not be delivered -------------------
    // A push-woken process can be frozen by the cached-app freezer
    // before its result POST completes (v1 spike: handlers finished,
    // reports never arrived). Undelivered reports persist here and are
    // flushed on the next wake or app open, the same re-ship-until-
    // confirmed pattern as push registration.

    private const val KEY_PENDING_REPORTS = "pending_reports_json"

    data class PendingReport(val commandId: String, val status: String, val reason: String)

    fun queueReport(ctx: Context, report: PendingReport) {
        val current = pendingReports(ctx).filter { it.commandId != report.commandId }
            .toMutableList()
        current.add(report)
        val arr = JSONArray().apply {
            current.forEach {
                put(
                    JSONObject().put("id", it.commandId).put("status", it.status)
                        .put("reason", it.reason)
                )
            }
        }
        prefs(ctx).edit().putString(KEY_PENDING_REPORTS, arr.toString()).apply()
    }

    fun pendingReports(ctx: Context): List<PendingReport> {
        val raw = prefs(ctx).getString(KEY_PENDING_REPORTS, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until arr.length()).mapNotNull {
            arr.optJSONObject(it)?.let { o ->
                PendingReport(o.optString("id"), o.optString("status"), o.optString("reason"))
            }
        }
    }

    fun removePendingReport(ctx: Context, commandId: String) {
        val current = pendingReports(ctx).filter { it.commandId != commandId }
        val arr = JSONArray().apply {
            current.forEach {
                put(
                    JSONObject().put("id", it.commandId).put("status", it.status)
                        .put("reason", it.reason)
                )
            }
        }
        prefs(ctx).edit().putString(KEY_PENDING_REPORTS, arr.toString()).apply()
    }
}
