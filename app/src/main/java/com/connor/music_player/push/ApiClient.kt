package com.connor.music_player.push

import com.connor.music_player.BuildConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Minimal blocking JSON client for the /music API; background threads
 *  only. The app token (x-music-token) is scoped server side to push
 *  registration and result reporting, nothing else. */
object ApiClient {
    fun request(method: String, path: String, body: JSONObject?): Pair<Int, JSONObject?> {
        val connection = URL(BuildConfig.SERVER_API_BASE + path).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("x-music-token", BuildConfig.MUSIC_PLAYER_TOKEN)
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.readBytes()?.toString(Charsets.UTF_8)
            return code to text?.let { runCatching { JSONObject(it) }.getOrNull() }
        } catch (e: Exception) {
            return 0 to null
        } finally {
            connection.disconnect()
        }
    }

    fun registerPush(deviceId: String, endpoint: String, name: String, model: String): Boolean {
        val body = JSONObject().put("deviceId", deviceId).put("endpoint", endpoint)
            .put("name", name).put("model", model)
        return request("POST", "/music/push/register", body).first in 200..299
    }

    fun unregisterPush(deviceId: String) {
        request(
            "DELETE",
            "/music/push/register/" + URLEncoder.encode(deviceId, "UTF-8"),
            null
        )
    }

    fun reportResult(commandId: String, deviceId: String, status: String, reason: String): Boolean {
        val body = JSONObject().put("deviceId", deviceId).put("status", status)
            .put("reason", reason)
        return request("POST", "/music/commands/$commandId/result", body).first in 200..299
    }
}
