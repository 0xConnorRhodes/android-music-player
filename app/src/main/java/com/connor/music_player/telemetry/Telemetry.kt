package com.connor.music_player.telemetry

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.connor.music_player.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Local-only diagnostic logging: events and the crash record, written to
 * files the user can read without root. Nothing is ever sent anywhere by
 * this code; there is no network path in it at all. The files exist so a
 * failure reproducible away from adb still leaves evidence on the device
 * for manual retrieval.
 *
 * This is the same pattern as the Movie Player and Podcasts apps'
 * telemetry: everything written is gated by the user's diagnostics
 * toggle ([enabled], wired to SettingsStore.diagnosticsEnabled, default
 * OFF). While the toggle is off, [event] is a no-op and [reportCrash]
 * writes nothing: no events file, no crash file, nothing on disk from
 * this code, and the crash handler leaves normal behavior unchanged.
 * While on, events are buffered and appended on the dedicated telemetry
 * thread to `telemetry/events.jsonl` under the app-specific external
 * files directory (rotated by [TelemetryLogWriter], ~5 MB per file, at
 * most two files), and a crash writes `last_crash.json` synchronously at
 * crash time, so a crash that kills the app still leaves the record
 * behind. The external files directory is readable from a file manager
 * or over USB without root; when external storage is unavailable the
 * app's internal files directory is used instead.
 *
 * [event] only enqueues on the caller, so JSON + file appends never run
 * on the UI thread or steal Dispatchers.IO from sync and downloads.
 */
class Telemetry(
    context: Context,
    private val enabled: () -> Boolean = { false },
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val rng = SecureRandom()
    private val queue = ConcurrentLinkedQueue<PendingEvent>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val workerStarted = AtomicBoolean(false)

    private val device: String = Build.MODEL ?: "android-device"
    private val session: String = newId()
    private val sourceHash: String = BuildConfig.SOURCE_HASH

    /** Where the diagnostics files live: the app-specific external
     *  files directory when available, else internal files. */
    val diagnosticsDir: File =
        context.applicationContext.getExternalFilesDir(null)
            ?: context.applicationContext.filesDir
    private val writer = TelemetryLogWriter(File(diagnosticsDir, "telemetry"))

    init {
        startWorker()
    }

    fun event(type: String, payload: Map<String, Any?> = emptyMap()) {
        if (!enabled()) return
        queue.add(
            PendingEvent(
                type = type,
                payload = if (payload.isEmpty()) emptyMap() else HashMap(payload),
                ts = nowIso(),
            ),
        )
        wake.trySend(Unit)
    }

    fun reportCrash(thread: Thread, throwable: Throwable) {
        if (enabled()) {
            val payload = JSONObject().apply {
                put("thread", thread.name)
                put("exception", throwable.javaClass.name)
                put("message", throwable.message ?: "")
                put("stack", throwable.stackTraceToString())
                put("appVersion", BuildConfig.VERSION_NAME)
                put("appVersionCode", BuildConfig.VERSION_CODE)
                put("androidRelease", Build.VERSION.RELEASE ?: "")
                put("sdkInt", Build.VERSION.SDK_INT)
                put("manufacturer", Build.MANUFACTURER ?: "")
                put("model", Build.MODEL ?: "")
            }
            val doc = baseDoc("crash", nowIso(), payload)
            runCatching {
                val f = File(diagnosticsDir, CRASH_FILE)
                f.parentFile?.mkdirs()
                f.writeText(doc.toString())
            }.onFailure { Log.e(TAG, "crash write failed", it) }
        }
        Log.e(TAG, "crash on ${thread.name}: $throwable")
    }

    private fun startWorker() {
        if (!workerStarted.compareAndSet(false, true)) return
        scope.launch {
            for (signal in wake) {
                delay(COALESCE_MS)
                flushQueue()
            }
        }
    }

    private fun flushQueue() {
        while (true) {
            val batch = ArrayList<PendingEvent>(MAX_BATCH)
            while (batch.size < MAX_BATCH) {
                val next = queue.poll() ?: break
                batch.add(next)
            }
            if (batch.isEmpty()) return
            runCatching { writer.append(batch.map { docFrom(it).toString() }) }
        }
    }

    /** Drain the queue synchronously; for unit tests only. */
    @VisibleForTesting
    internal fun flushNow() = flushQueue()

    private fun docFrom(event: PendingEvent): JSONObject =
        baseDoc(event.type, event.ts, toJson(event.payload).takeIf { event.payload.isNotEmpty() })

    private fun baseDoc(type: String, ts: String, payloadJson: JSONObject?): JSONObject {
        val doc = JSONObject()
        doc.put("type", type)
        doc.put("device", device)
        doc.put("session", session)
        doc.put("ts", ts)
        doc.put("source_hash", sourceHash)
        if (payloadJson != null) doc.put("payload", payloadJson)
        return doc
    }

    private fun toJson(map: Map<String, Any?>): JSONObject {
        val o = JSONObject()
        for ((k, v) in map) {
            when (v) {
                null -> {}
                is Map<*, *> -> @Suppress("UNCHECKED_CAST") o.put(k, toJson(v as Map<String, Any?>))
                is List<*> -> o.put(k, JSONArray(v))
                is Number, is Boolean, is String -> o.put(k, v)
                else -> o.put(k, v.toString())
            }
        }
        return o
    }

    /** ISO-8601 UTC timestamp. java.time is API 26+, and this app runs
     *  on API 24, so the timestamp is built from java.util.Date. */
    private fun nowIso(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    private fun newId(): String {
        val bytes = ByteArray(8)
        rng.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private data class PendingEvent(
        val type: String,
        val payload: Map<String, Any?>,
        val ts: String,
    )

    companion object {
        private const val TAG = "Telemetry"
        private const val CRASH_FILE = "last_crash.json"
        private const val COALESCE_MS = 75L
        private const val MAX_BATCH = 64
        private val dispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "telemetry").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }
        }.asCoroutineDispatcher()

        /** The diagnostics files under an app files dir that are safe
         *  to share: the rotated events file, then the current one,
         *  then the crash record, each only when it exists. Missing
         *  files stay absent and are never turned into empty ones. */
        fun shareableDiagnosticsFiles(dir: File): List<File> =
            listOfNotNull(
                File(dir, "telemetry/${TelemetryLogWriter.ROTATED_NAME}").takeIf { it.exists() },
                File(dir, "telemetry/${TelemetryLogWriter.CURRENT_NAME}").takeIf { it.exists() },
                File(dir, CRASH_FILE).takeIf { it.exists() },
            )
    }
}
