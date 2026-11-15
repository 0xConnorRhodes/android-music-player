package com.connor.music_player.sync

import com.connor.music_player.BuildConfig
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Minimal CouchDB client for the infra-music_player database, following
 * the Podcasts SyncApi shape: Basic auth with the build-time credentials,
 * reads through _all_docs (GET-by-id paths with %2F get mangled by the
 * Caddy proxy), writes as GET-rev-then-PUT with one 409 retry, bulk
 * writes through _bulk_docs.
 */
class CouchApi(
    private val dbName: String = DB_NAME,
    baseUrl: String? = null,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()
) {
    // The base-url override exists for unit tests (a closed local port
    // stands in for an unreachable CouchDB); production always passes
    // the default and lands on BuildConfig.COUCH_URL.
    private val base = (baseUrl ?: BuildConfig.COUCH_URL).trimEnd('/') + "/" + dbName
    private val auth = Credentials.basic(BuildConfig.COUCH_USER, BuildConfig.COUCH_PASSWORD)
    private val jsonType = "application/json; charset=utf-8".toMediaType()

    /** Fetch docs by exact ids via _all_docs?keys=. Missing ids are absent. */
    fun getDocs(ids: List<String>): Map<String, JSONObject> {
        if (ids.isEmpty()) return emptyMap()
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

    /**
     * PUT a document, fetching its current _rev first (via _all_docs) and
     * retrying once on a 409. Returns true on success.
     */
    fun putDoc(doc: JSONObject): Boolean {
        val id = doc.getString("_id")
        var attempt = 0
        while (attempt < 2) {
            attempt++
            val existing = getDoc(id)
            val body = JSONObject(doc.toString())
            if (existing != null) body.put("_rev", existing.getString("_rev"))
            val encodedId = URLEncoder.encode(id, "UTF-8").replace("+", "%20")
            val req = Request.Builder()
                .url("$base/$encodedId")
                .header("Authorization", auth)
                .put(body.toString().toRequestBody(jsonType))
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) return true
                if (resp.code != 409) return false
            }
        }
        return false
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
