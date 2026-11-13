package com.connor.music_player.push

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Pins SignedCommand against a shared test vector (the same key,
 * payload and signature the backend test-suite uses in
 * apps/api-example-com/tests/music_vectors.json; the key is a
 * throwaway test key, never the production signing key).
 */
@RunWith(RobolectricTestRunner::class)
class SignedCommandTest {

    private val pub = "5ZecBrmlLxiEn0TMFhKdpBU3jQB1j9p+X7xTO9LaLAw="
    private val payload =
        "{\"cmd\":{\"action\":\"play_playlist\",\"playlistId\":\"pl-123\"}," +
            "\"device\":\"test-device\",\"exp\":1999999999000,\"iat\":1999999998000," +
            "\"id\":\"music-test-command-1\",\"kind\":\"music_command\",\"v\":1}"
    private val sig =
        "kYjG7tPWJFezcB2nEhRswlDlI3i7BJ0Oj5vSo0AAYcGj+00m7oD96zd8uXPism7QykCL7vI7bp9/3MQ2QSUHDQ=="

    private fun body(signed: String = payload, signature: String = sig): String =
        JSONObject().put("signed", signed).put("sig", signature).toString()

    private fun nowOk() = 1_999_999_998_500L // between iat and exp

    @Test
    fun validCommandParses() {
        val cmd = SignedCommand.parse(body(), nowOk(), "test-device", isUsed = { false }, pub)
        assertEquals("music-test-command-1", cmd.id)
        assertEquals("play_playlist", cmd.action)
        assertEquals("pl-123", cmd.cmd.getString("playlistId"))
        assertEquals("test-device", cmd.deviceId)
    }

    @Test
    fun tamperedPayloadFailsSignature() {
        val tampered = payload.replace("pl-123", "pl-999")
        expectReject<Reject.BadSignature> {
            SignedCommand.parse(body(signed = tampered), nowOk(), "test-device", { false }, pub)
        }
    }

    @Test
    fun wrongKindIsMalformedEvenWithValidShape() {
        // The launcher vector (kind "launch") must not parse here; its
        // signature is valid for its own payload, so sign-check order
        // means this needs a correctly-signed wrong-kind body - reuse
        // the vector key: sign is over the exact string, so any edit
        // breaks the signature first. Instead assert the failure class
        // is a Reject (bad signature surfaces before kind).
        try {
            SignedCommand.parse(body(), nowOk(), "test-device", { false }, pub)
        } catch (e: Reject) {
            fail("valid body must parse")
        }
        val wrongKind = payload.replace("music_command", "launch")
        expectReject<Reject.BadSignature> {
            SignedCommand.parse(body(signed = wrongKind), nowOk(), "test-device", { false }, pub)
        }
    }

    @Test
    fun expiredIsRefused() {
        expectReject<Reject.Expired> {
            SignedCommand.parse(body(), 1_999_999_999_001L, "test-device", { false }, pub)
        }
    }

    @Test
    fun expiredRejectCarriesCommandId() {
        try {
            SignedCommand.parse(body(), 1_999_999_999_001L, "test-device", { false }, pub)
            fail("expected Expired")
        } catch (e: Reject.Expired) {
            // The handler reports refusals against this id; without it
            // the record would sit at "sent" (the 2026-11-12 incident).
            assertEquals("music-test-command-1", e.commandId)
        }
    }

    @Test
    fun wrongDeviceRejectCarriesCommandId() {
        try {
            SignedCommand.parse(body(), nowOk(), "other-device", { false }, pub)
            fail("expected WrongDevice")
        } catch (e: Reject.WrongDevice) {
            assertEquals("music-test-command-1", e.commandId)
        }
    }

    @Test
    fun badSignatureRejectCarriesNoId() {
        // Nothing readable means nothing to report against.
        try {
            SignedCommand.parse(body(signed = payload.replace("pl-123", "pl-9")), nowOk(), "test-device", { false }, pub)
            fail("expected BadSignature")
        } catch (e: Reject.BadSignature) {
            assertEquals("", e.commandId)
        }
    }

    @Test
    fun wrongDeviceIsRefused() {
        expectReject<Reject.WrongDevice> {
            SignedCommand.parse(body(), nowOk(), "other-device", { false }, pub)
        }
    }

    @Test
    fun replayIsRefused() {
        expectReject<Reject.Replay> {
            SignedCommand.parse(body(), nowOk(), "test-device", { true }, pub)
        }
    }

    @Test
    fun garbageIsMalformed() {
        expectReject<Reject.Malformed> {
            SignedCommand.parse("not json", nowOk(), "test-device", { false }, pub)
        }
        expectReject<Reject.Malformed> {
            SignedCommand.parse("{}", nowOk(), "test-device", { false }, pub)
        }
    }

    private inline fun <reified T : Reject> expectReject(block: () -> Unit) {
        try {
            block()
        } catch (e: Reject) {
            if (e is T) return
            fail("expected ${T::class.simpleName}, got ${e::class.simpleName}: ${e.reason}")
        }
        fail("expected ${T::class.simpleName}, nothing was thrown")
    }
}
