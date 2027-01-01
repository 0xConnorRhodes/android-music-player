package com.connor.music_player.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * "Ask agent": send a message (typed, or a voice note recorded in the
 * now-playing screen) to the user's assistant with the current song as
 * the context, through the same notes/send endpoint the other apps'
 * agent flows use (source=music_player).
 *
 * The endpoint URL and token are user-entered in Settings (nothing
 * baked into the app); the token is stored Keystore-encrypted like the
 * sync password.
 */

/** Everything one send carries, captured at tap time. A voice send
 *  carries [audioFile] and an empty [message]: the endpoint
 *  transcribes the audio and composes the message from the transcript,
 *  so the two never ride together. */
data class AgentSendPayload(
    val sendId: String,
    val message: String,
    val trackPath: String,
    val trackTitle: String,
    val trackArtist: String,
    val trackAlbum: String,
    val audioFile: File? = null,
)

/** One send attempt's outcome: 2xx done ([transcript] is what the
 *  endpoint echoed back for a voice send; typed sends get null);
 *  anything else keeps the surface open with the raw error text
 *  shown. */
sealed class AgentSendResult {
    /** [status] is the endpoint's status field ("sent", or
     *  "duplicate" when the send_id was already delivered and dedupe
     *  answered instead), null when the body carries none. */
    data class Success(
        val transcript: String? = null,
        val status: String? = null,
    ) : AgentSendResult()

    data class Failure(val httpCode: Int?, val rawError: String) : AgentSendResult()
}

object AgentSendDefaults {
    /** Longest single recording; at the cap the clip auto-stops and
     *  sends (the same cap the voice recorder shows in its sheet). */
    const val MAX_RECORD_MS = 600_000L

    /** How long the sent confirmation (transcript + context) stays up
     *  before the sheet dismisses itself. */
    const val CONFIRM_MS = 2_000L

    /** Read timeout for one agent send. The endpoint answers only
     *  after all of its work is done - audio transcription first,
     *  then the delivery (a voice send routinely takes 20-30
     *  seconds) - so this client must outlast the server's own
     *  delivery timeout. */
    const val READ_TIMEOUT_MS = 120_000L

    /** Write timeout: a recorded audio clip over a local network. */
    const val WRITE_TIMEOUT_MS = 60_000L

    /** Connect timeout. */
    const val CONNECT_TIMEOUT_MS = 15_000L
}

/** The HTTP client for the agent send path and the Settings probe.
 *  One shared instance: the timeouts are the point, and OkHttp
 *  pools connections across sends. */
val agentHttpClient: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(AgentSendDefaults.CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .writeTimeout(AgentSendDefaults.WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .readTimeout(AgentSendDefaults.READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    .apply { Tls.configure(this) }
    .build()

/** Multipart body exactly as the endpoint's contract reads it: the
 *  song context selects the music path; a voice send's message is
 *  empty and the transcript rides separately. */
internal fun agentRequestBody(payload: AgentSendPayload): MultipartBody {
    val body = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("send_id", payload.sendId)
        .addFormDataPart("message", payload.message)
        .addFormDataPart("source", "music_player")
        .addFormDataPart("track_path", payload.trackPath)
        .addFormDataPart("track_title", payload.trackTitle)
        .addFormDataPart("track_artist", payload.trackArtist)
        .addFormDataPart("track_album", payload.trackAlbum)
    payload.audioFile?.let { f ->
        body.addFormDataPart(
            "audio", f.name, f.asRequestBody(audioMime(f.name).toMediaType())
        )
    }
    return body.build()
}

/**
 * Multipart content type for a recorded clip, by file extension: the
 * recorder writes ogg, m4a, or 3gp depending on the device's
 * supported format, and the transcription side detects the format
 * from the part. Unknown extensions ride as audio/ogg.
 */
internal fun audioMime(fileName: String): String =
    when (fileName.substringAfterLast('.', "").lowercase()) {
        "m4a" -> "audio/mp4"
        "3gp" -> "audio/3gpp"
        else -> "audio/ogg"
    }

/**
 * One POST to the configured endpoint. Returns [AgentSendResult.Failure]
 * with the RAW response body (or the exception text) on any failure -
 * the sheet shows it verbatim, never a sanitized message.
 */
suspend fun sendToAgent(
    endpoint: String,
    token: String,
    payload: AgentSendPayload,
    client: OkHttpClient = agentHttpClient,
): AgentSendResult = withContext(Dispatchers.IO) {
    if (endpoint.isBlank() || token.isBlank()) {
        return@withContext AgentSendResult.Failure(
            null, "Ask agent is not configured: set the endpoint URL and token in Settings."
        )
    }
    try {
        val request = Request.Builder()
            .url(endpoint)
            .header("x-agent-token", token)
            .post(agentRequestBody(payload))
            .build()
        client.newCall(request).execute().use { resp ->
            if (resp.isSuccessful) {
                val body = resp.body?.string()
                AgentSendResult.Success(transcriptOf(body), responseStatusOf(body))
            } else {
                AgentSendResult.Failure(resp.code, resp.body?.string()?.ifBlank { "HTTP ${resp.code}" }
                    ?: "HTTP ${resp.code}")
            }
        }
    } catch (e: Exception) {
        AgentSendResult.Failure(null, "${e.javaClass.simpleName}: ${e.message}")
    }
}

/**
 * The Settings test probe: one POST through the same endpoint, token
 * header, and multipart shape the send path uses, carrying a clearly
 * labeled no-action message (the send endpoint is POST-only, so a GET
 * probe would report a misleading 405 on a perfectly working pair).
 * Plain-text result in the same shape the other sections show:
 * "OK: HTTP <code> ..." or "Failed: ...", raw body or exception,
 * nothing sanitized. Blank fields fail without a request, naming
 * what is missing.
 */
suspend fun testAgentConnection(
    endpoint: String,
    token: String,
    client: OkHttpClient = agentHttpClient,
): String = withContext(Dispatchers.IO) {
    val missing = listOf(
        "endpoint URL" to endpoint, "token" to token,
    ).filter { it.second.isBlank() }.map { it.first }
    if (missing.isNotEmpty()) {
        return@withContext "Failed: ${missing.joinToString(", ")} is blank. No request was sent."
    }
    try {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("send_id", UUID.randomUUID().toString())
            .addFormDataPart(
                "message",
                "Connection test from the music player's Ask agent settings. No action needed."
            )
            .addFormDataPart("source", "music_player")
            .addFormDataPart("track_path", "connection-test")
            .addFormDataPart("track_title", "Connection test")
            .addFormDataPart("track_artist", "")
            .addFormDataPart("track_album", "")
            .build()
        val request = Request.Builder()
            .url(endpoint)
            .header("x-agent-token", token)
            .post(body)
            .build()
        client.newCall(request).execute().use { resp ->
            val respBody = resp.body?.string().orEmpty().take(300)
            val verdict = if (resp.isSuccessful) "OK" else "Failed"
            "$verdict: HTTP ${resp.code} ${resp.message}\n$respBody".trimEnd()
        }
    } catch (e: Exception) {
        "Failed: ${e.javaClass.name}: ${e.message}"
    }
}

/** A fresh send id, minted once per send (the endpoint dedupes on it). */
fun newAgentSendId(): String = UUID.randomUUID().toString()

/** The endpoint's status field ("sent", "duplicate"), or null when
 *  the body carries none or is not JSON. */
internal fun responseStatusOf(responseBody: String?): String? {
    if (responseBody.isNullOrBlank()) return null
    return runCatching { JSONObject(responseBody).optString("status") }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
}

/** The transcript a voice send's response echoes back, or null when
 *  the body carries none (a typed send, or an older server). A
 *  non-JSON body is not an error: the send succeeded, only the echo
 *  is absent. */
internal fun transcriptOf(responseBody: String?): String? {
    if (responseBody.isNullOrBlank()) return null
    return runCatching { JSONObject(responseBody).optString("transcript") }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
}
