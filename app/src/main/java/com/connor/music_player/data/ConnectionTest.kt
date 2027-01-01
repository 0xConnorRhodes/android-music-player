package com.connor.music_player.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Settings "Test connection" probe: the same kind of request the sync
 * engine makes, with the values as saved or typed, and a plain-text
 * result for the UI — the raw HTTP status and body, or the raw
 * exception. Nothing is sanitized into a friendly message.
 */
object ConnectionTest {

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .apply { Tls.configure(this) }
        .build()

    /** GET the database info document with HTTP Basic auth, the same
     *  base URL, database, and credentials the sync engine uses. */
    suspend fun couch(url: String, db: String, user: String, password: String): String {
        val missing = listOf(
            "server URL" to url, "database" to db,
            "username" to user, "password" to password,
        ).filter { it.second.isBlank() }.map { it.first }
        if (missing.isNotEmpty()) {
            return "Failed: ${missing.joinToString(", ")} is blank. No request was sent."
        }
        return withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder()
                    .url("${url.trim().trimEnd('/')}/${db.trim()}")
                    .header("Authorization", Credentials.basic(user.trim(), password))
                    .header("Accept", "application/json")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty().take(300)
                    val verdict = if (resp.isSuccessful) "OK" else "Failed"
                    "$verdict: HTTP ${resp.code} ${resp.message}\n$body".trimEnd()
                }
            } catch (e: Exception) {
                "Failed: ${e.javaClass.name}: ${e.message}"
            }
        }
    }
}
