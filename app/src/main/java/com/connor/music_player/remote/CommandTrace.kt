package com.connor.music_player.remote

import android.os.SystemClock
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Per-command stage trace (the v9 latency work): wall-clock start plus
 * elapsed-ms stage marks for the command's whole life, mirrored three
 * ways - into the result doc's `trace` field, the on-phone CommandLog
 * history entry, and structured RemoteCommand logcat lines - so the
 * evidence survives even when CouchDB is unreachable.
 *
 * Stage vocabulary (elapsed ms from [startWallMs]):
 *   activity_created      RemoteCommandActivity.onCreate entered
 *   executor_started      CommandExecutor.execute called
 *   service_start_ok / service_start_failed   PlaybackService.startForCommand result
 *   controller_ready / controller_timeout     MediaController awaitReady outcome
 *   play_called           playQueue issued
 *   playing_confirmed / playing_timeout       awaitPlaying outcome
 *   execution_done        executor returned
 *   result_built          result doc JSON assembled
 *
 * Publish/ack write attempts are recorded separately (see
 * [addAttempt]): each attempt's start/end elapsed, outcome (http code
 * or exception class), and the online-check result.
 */
class CommandTrace(private val tag: String, private val commandId: String) {

    /** Epoch wall clock (ms) at trace start; anchors the elapsed stages. */
    val startWallMs: Long = System.currentTimeMillis()

    private val t0 = SystemClock.elapsedRealtime()
    private val stages = LinkedHashMap<String, Long>()
    private val attempts = JSONArray()

    /** Mark a stage now; the first mark for a name wins (retry loops must
     *  use distinct names). Also emits the structured logcat line.
     *  Synchronized: the ack write reports into the trace from the
     *  application scope while the execution coroutine marks stages. */
    @Synchronized
    fun mark(stage: String, detail: String? = null) {
        val elapsed = SystemClock.elapsedRealtime() - t0
        stages.putIfAbsent(stage, elapsed)
        Log.i(
            tag,
            buildString {
                append("trace id=$commandId stage=$stage ms=$elapsed")
                if (detail != null) append(" detail=$detail")
            },
        )
    }

    /** Record one CouchDB write attempt (result or ack doc). [ok] is the
     *  landed verdict; [httpCode] is set for HTTP failures that returned
     *  a code, [error] carries the exception class/message otherwise. */
    @Synchronized
    fun addAttempt(target: String, attempt: Int, startElapsedMs: Long, endElapsedMs: Long, ok: Boolean, httpCode: Int?, error: String?, online: Boolean) {
        val entry = JSONObject()
            .put("target", target)
            .put("attempt", attempt)
            .put("startMs", startElapsedMs)
            .put("endMs", endElapsedMs)
            .put("durationMs", endElapsedMs - startElapsedMs)
            .put("ok", ok)
            .put("online", online)
        if (httpCode != null) entry.put("http", httpCode)
        if (error != null) entry.put("error", error)
        attempts.put(entry)
        Log.i(
            tag,
            "trace id=$commandId ${target}_put attempt=$attempt ok=$ok online=$online" +
                (httpCode?.let { " http=$it" } ?: "") +
                (error?.let { " error=$it" } ?: "") +
                " ms=${endElapsedMs - startElapsedMs}",
        )
    }

    /** The `trace` object embedded in the result doc and history entry:
     *  {start, stages: {name: elapsedMs}, attempts: [...]}. */
    @Synchronized
    fun toJson(): JSONObject = JSONObject()
        .put("start", startWallMs)
        .put("stages", JSONObject().apply { stages.forEach { (k, v) -> put(k, v) } })
        .put("attempts", attempts)

    /** Snapshot for logging when no doc is built (e.g. duplicate command). */
    fun summary(): String = "trace id=$commandId stages=$stages"
}
