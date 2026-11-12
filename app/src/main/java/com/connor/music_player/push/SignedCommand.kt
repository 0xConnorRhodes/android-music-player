package com.connor.music_player.push

import android.util.Base64
import com.connor.music_player.BuildConfig
import org.json.JSONObject

/** A verified music command, parsed from the signed payload. */
data class MusicCommand(
    val id: String,
    val issuedAtMs: Long,
    val expiresAtMs: Long,
    val deviceId: String,
    val cmd: JSONObject
) {
    val action: String get() = cmd.optString("action", "")
}

/** Why a push payload was refused. Refusals are silent: no report back,
 *  only a local history entry (the Launcher convention). */
sealed class Reject(val reason: String) : Exception(reason) {
    class Malformed(msg: String) : Reject("malformed: $msg")
    class BadSignature : Reject("bad signature")
    class Expired : Reject("expired")
    class WrongDevice : Reject("wrong device")
    class Replay : Reject("replay")
}

object SignedCommand {
    const val KIND = "music_command"

    /**
     * Parse and verify a push body {"signed": "<payload json>", "sig":
     * "<base64 ed25519>"}. The signature covers the exact UTF-8 bytes of
     * the `signed` string, so no canonicalization is needed. Checks, in
     * the Launcher's order: well-formed body, signature, kind, command
     * id present, expiry, device match, not already used. The trust
     * anchor is [BuildConfig.COMMAND_PUBLIC_KEY_B64]; [publicKeyB64] is
     * injectable for tests. Throws [Reject] on any refusal.
     */
    fun parse(
        raw: String,
        nowMs: Long,
        expectedDeviceId: String,
        isUsed: (String) -> Boolean,
        publicKeyB64: String = BuildConfig.COMMAND_PUBLIC_KEY_B64
    ): MusicCommand {
        val body = try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw Reject.Malformed("body is not JSON")
        }
        val signed = body.optString("signed", "")
        val sigB64 = body.optString("sig", "")
        if (signed.isBlank() || sigB64.isBlank()) throw Reject.Malformed("missing signed/sig")
        val publicKey = try {
            Base64.decode(publicKeyB64, Base64.DEFAULT)
        } catch (e: Exception) {
            throw Reject.Malformed("bad public key")
        }
        val signature = try {
            Base64.decode(sigB64, Base64.DEFAULT)
        } catch (e: Exception) {
            throw Reject.Malformed("bad signature encoding")
        }
        if (!Ed25519.verify(publicKey, signed.toByteArray(Charsets.UTF_8), signature)) {
            throw Reject.BadSignature()
        }
        val payload = try {
            JSONObject(signed)
        } catch (e: Exception) {
            throw Reject.Malformed("payload is not JSON")
        }
        if (payload.optString("kind") != KIND) throw Reject.Malformed("not a music command payload")
        val id = payload.optString("id", "")
        if (id.isBlank()) throw Reject.Malformed("missing command id")
        val exp = payload.optLong("exp", 0)
        if (exp <= 0) throw Reject.Malformed("missing expiry")
        if (nowMs > exp) throw Reject.Expired()
        val device = payload.optString("device", "")
        if (device.isNotBlank() && device != expectedDeviceId) throw Reject.WrongDevice()
        if (isUsed(id)) throw Reject.Replay()
        val cmd = payload.optJSONObject("cmd")
            ?: throw Reject.Malformed("missing cmd")
        if (cmd.optString("action", "").isBlank()) throw Reject.Malformed("missing cmd.action")
        return MusicCommand(
            id = id,
            issuedAtMs = payload.optLong("iat", 0),
            expiresAtMs = exp,
            deviceId = device,
            cmd = cmd
        )
    }
}
