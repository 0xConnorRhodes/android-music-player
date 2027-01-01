package com.connor.music_player.sync

import com.connor.music_player.data.Tls
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** One sync connection, read fresh from Settings for every call: filling
 *  the fields in turns sync on without a process restart, and clearing any
 *  of them turns it off. */
data class SyncConfig(val url: String, val db: String, val user: String, val password: String)

/**
 * Minimal CouchDB client for the sync database, following the Podcasts
 * SyncApi shape: Basic auth with the user-entered credentials, reads
 * through _all_docs (GET-by-id paths with %2F get mangled by some
 * proxies), writes as GET-rev-then-PUT with one 409 retry, bulk writes
 * through _bulk_docs. Nothing is baked into the build: the connection
 * comes from [config], read fresh per call, and while it returns null
 * (sync not configured) every method reads as a miss.
 */
class CouchApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .apply { Tls.configure(this) }
        .build(),
    private val config: () -> SyncConfig? = { null }
) {
    /** The connection for one call: (dbUrl, Authorization header), or null
     *  when sync is not configured (every method then reads as a miss). */
    private fun session(): Pair<String, String>? {
        val c = config() ?: return null
        val url = c.url.trimEnd('/')
        if (url.isBlank() || c.db.isBlank() || c.user.isBlank()) return null
        return "$url/${c.db}" to Credentials.basic(c.user, c.password)
    }

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** Fetch docs by exact ids via _all_docs?keys=. Missing ids are absent. */
    fun getDocs(ids: List<String>): Map<String, JSONObject> {
        if (ids.isEmpty()) return emptyMap()
        val (base, auth) = session() ?: return emptyMap()
        val body = JSONObject().put("keys", JSONArray(ids)).toString()
        val req = Request.Builder()
            .url("$base/_all_docs?include_docs=true")
            .header("Authorization", auth)
            .post(body.toRequestBody(jsonType))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyMap()
            val rows = JSONObject(resp.body!!.string()).optJSONArray("rows") ?: JSONArray()
            val out = mutableMapOf<String, JSONObject>()
            for (i in 0 until rows.length()) {
                val doc = rows.getJSONObject(i).optJSONObject("doc") ?: continue
                out[doc.getString("_id")] = doc
            }
            return out
        }
    }

    /** All docs whose _id starts with [prefix], via a range query. */
    fun getByPrefix(prefix: String): List<JSONObject> {
        val (base, auth) = session() ?: return emptyList()
        val start = URLEncoder.encode("\"$prefix\"", "UTF-8")
        val end = URLEncoder.encode("\"$prefix\\ufff0\"", "UTF-8")
        val req = Request.Builder()
            .url("$base/_all_docs?include_docs=true&startkey=$start&endkey=$end")
            .header("Authorization", auth)
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return emptyList()
            val rows = JSONObject(resp.body!!.string()).optJSONArray("rows") ?: JSONArray()
            return List(rows.length()) { rows.getJSONObject(it).optJSONObject("doc") }
                .filterNotNull()
        }
    }

    fun getDoc(id: String): JSONObject? = getDocs(listOf(id))[id]

    /** Outcome of one PUT request. [httpCode] set when a response came
     *  back, [error] carries the exception class/message otherwise. The
     *  elapsed start/end are elapsedRealtime stamps for callers that
     *  time their writes. */
    data class PutAttempt(
        val ok: Boolean,
        val httpCode: Int?,
        val error: String?,
        val startElapsedMs: Long = 0,
        val endElapsedMs: Long = 0,
    )

    /** Aggregated putDocReported result. */
    data class PutReport(val ok: Boolean, val attempts: List<PutAttempt>)

    /**
     * PUT a document, fetching its current _rev first (via _all_docs) and
     * retrying once on a 409. Returns true on success.
     */
    fun putDoc(doc: JSONObject): Boolean = putDocReported(doc).ok

    /**
     * PUT with per-attempt reporting for the command trace.
     *
     * [knownNew]: the caller guarantees (or is willing to bet) the doc is
     * brand-new, so the rev-fetch round trip is SKIPPED and the PUT goes
     * out directly - one round trip instead of the old two to four. On a
     * 409 the rev is fetched and the PUT retried (bounded), so a wrong
     * bet only costs what the old path always cost.
     */
    fun putDocReported(doc: JSONObject, knownNew: Boolean = false): PutReport {
        val id = doc.getString("_id")
        val body = JSONObject(doc.toString())
        val attempts = mutableListOf<PutAttempt>()
        var firstAttempt = true
        // Upper bound: direct PUT + (rev fetch + retry) x2 for races.
        repeat(3) {
            if (knownNew && firstAttempt) {
                // bet on a fresh doc: no GET first
            } else {
                val existing = runCatching { getDoc(id) }.getOrNull()
                if (existing != null) body.put("_rev", existing.getString("_rev"))
            }
            firstAttempt = false
            val attempt = executePut(id, body)
            attempts.add(attempt)
            if (attempt.ok) return PutReport(true, attempts)
            if (attempt.httpCode != 409) return PutReport(false, attempts)
        }
        return PutReport(false, attempts)
    }

    private fun executePut(id: String, doc: JSONObject): PutAttempt {
        val (base, auth) = session()
            ?: return PutAttempt(false, null, "sync not configured")
        val encodedId = URLEncoder.encode(id, "UTF-8").replace("+", "%20")
        val req = Request.Builder()
            .url("$base/$encodedId")
            .header("Authorization", auth)
            .put(doc.toString().toRequestBody(jsonType))
            .build()
        val start = android.os.SystemClock.elapsedRealtime()
        return try {
            client.newCall(req).execute().use { resp ->
                PutAttempt(resp.isSuccessful, resp.code, null, start, android.os.SystemClock.elapsedRealtime())
            }
        } catch (e: Exception) {
            PutAttempt(
                false, null,
                e.javaClass.simpleName + ": " + (e.message ?: "no message"),
                start, android.os.SystemClock.elapsedRealtime(),
            )
        }
    }

    /**
     * Bulk-write documents: revs are fetched for the ids first, then the
     * batch goes in chunks of 1000 through _bulk_docs (Podcasts pattern).
     * Returns the number of documents accepted.
     */
    fun bulkPut(docs: List<JSONObject>): Int {
        if (docs.isEmpty()) return 0
        var accepted = 0
        for (chunk in docs.chunked(1000)) {
            val revs = getDocs(chunk.map { it.getString("_id") })
            val arr = JSONArray()
            for (doc in chunk) {
                val body = JSONObject(doc.toString())
                revs[doc.getString("_id")]?.let { body.put("_rev", it.getString("_rev")) }
                arr.put(body)
            }
            accepted += postBulkChunk(arr)
        }
        return accepted
    }

    private fun postBulkChunk(arr: JSONArray): Int {
        val (base, auth) = session() ?: return 0
        val req = Request.Builder()
            .url("$base/_bulk_docs")
            .header("Authorization", auth)
            .post(JSONObject().put("docs", arr).toString().toRequestBody(jsonType))
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return 0
            val results = JSONArray(resp.body!!.string())
            var ok = 0
            for (i in 0 until results.length()) {
                if (results.getJSONObject(i).optBoolean("ok")) ok++
            }
            return ok
        }
    }

    companion object {
        const val DB_NAME = "infra-music_player"
    }
}
