package com.connor.music_player.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The settings bundle: parse (format, app-id rejection, scalar
 * coercion), apply through the same store the settings page uses
 * (the password encrypted at rest, surviving a rebuild), and the
 * field-to-section map the summary and the probe are driven from.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class SettingsImportTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun store() = SettingsStore(context, PlainCipher())

    private fun bundle(fields: String, appId: String = SettingsImport.APP_ID) = """
        {"appId": "$appId", "formatVersion": 1, "fields": {$fields}}
    """.trimIndent()

    @Test
    fun parseValidBundle() {
        val parsed = SettingsImport.parse(
            bundle("\"Server URL\": \"https://db.example.com\", \"Username\": \"music-player\"")
        )
        assertEquals(SettingsImport.APP_ID, parsed.appId)
        assertEquals(1, parsed.formatVersion)
        assertEquals("https://db.example.com", parsed.fields["Server URL"])
        assertEquals("music-player", parsed.fields["Username"])
    }

    @Test
    fun wrongAppIsRejectedByName() {
        try {
            SettingsImport.parse(
                bundle("\"Server URL\": \"x\"", appId = "com.connor.notes")
            )
            fail("expected WrongAppException")
        } catch (e: WrongAppException) {
            assertEquals("com.connor.notes", e.bundleAppId)
            assertTrue(e.message!!.contains("com.connor.notes"))
        }
    }

    @Test
    fun malformedAndUnversionedFilesAreRefused() {
        for (text in listOf(
            "not json at all",
            "{\"fields\": {}}",
            "{\"appId\": \"${SettingsImport.APP_ID}\"}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 2, \"fields\": {}}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 1}",
            "{\"appId\": \"${SettingsImport.APP_ID}\", \"formatVersion\": 1, " +
                "\"fields\": {\"Password\": {\"nested\": true}}}",
        )) {
            try {
                SettingsImport.parse(text)
                fail("expected InvalidBundleException for: $text")
            } catch (expected: InvalidBundleException) {
                // one of the six malformed shapes above
            } catch (wrong: WrongAppException) {
                fail("wrong-app rejection must not fire for: $text")
            }
        }
    }

    @Test
    fun rejectedFilesChangeNoSetting() {
        val s = store()
        val seed = SettingsImport.parse(bundle("\"Server URL\": \"https://db.example.com\""))
        SettingsImport.apply(seed, s)
        assertEquals("https://db.example.com", s.couchUrl.value)
        try {
            SettingsImport.parse("this is not json")
            fail("expected InvalidBundleException for non-JSON file")
        } catch (expected: InvalidBundleException) {
        }
        try {
            SettingsImport.parse(bundle("\"Server URL\": \"https://evil.example.com\"", appId = "com.connor.notes"))
            fail("expected WrongAppException for other app bundle")
        } catch (expected: WrongAppException) {
            assertEquals("com.connor.notes", expected.bundleAppId)
        }
        assertEquals("https://db.example.com", s.couchUrl.value)
        assertEquals(SettingsStore.DEFAULT_SYNC_DB, s.couchDbName.value)
        assertEquals("", s.couchUser.value)
    }

    @Test
    fun applyWritesTheSameStoreTheSettingsPageUses() {
        val s = store()
        val parsed = SettingsImport.parse(
            bundle(
                "\"Server URL\": \"https://db.example.com\"," +
                    "\"Database\": \"infra-music_player\"," +
                    "\"Username\": \"music-player\"," +
                    "\"Password\": \"pw-123\"," +
                    "\"futureField\": \"ignored\""
            )
        )
        val applied = SettingsImport.apply(parsed, s)
        assertEquals(
            listOf("Server URL", "Database", "Username", "Password"),
            applied,
        )
        assertEquals("https://db.example.com", s.couchUrl.value)
        assertEquals("infra-music_player", s.couchDbName.value)
        assertEquals("music-player", s.couchUser.value)
        assertEquals("pw-123", s.couchPassword.value)
        assertTrue(s.syncConfigured())
    }

    @Test
    fun importedPasswordSurvivesARebuild() {
        val parsed = SettingsImport.parse(bundle("\"Password\": \"pw-123\""))
        SettingsImport.apply(parsed, store())
        assertEquals("pw-123", store().couchPassword.value)
    }

    /** Applies every field FIELD_SECTIONS declares and asserts each
     *  one landed in the store, so a declared field without an apply
     *  branch fails here twice over: the applied list comes up short,
     *  and [storedValue] has no arm for the new name. */
    @Test
    fun applyWritesEveryDeclaredField() {
        val s = store()
        // Padded values pin the trimming each branch applies; the
        // password is written as typed, exactly like the settings page.
        val inputs = mapOf(
            "Server URL" to " https://db.example.com ",
            "Database" to " infra-music_player ",
            "Username" to " music-player ",
            "Password" to "pw-123",
            "Music server URL" to " https://srv.example.com ",
            "Music server token" to "tok-123",
            "Agent endpoint URL" to " https://api.example.com/notes/send ",
            "Agent token" to "agtok-123",
            "Diagnostics enabled" to " true ",
            "Download to SD card" to " true ",
        )
        val parsed = SettingsImport.parse(
            bundle(inputs.entries.joinToString(",") { "\"${it.key}\": \"${it.value}\"" })
        )
        val applied = SettingsImport.apply(parsed, s)
        assertEquals(SettingsImport.FIELD_SECTIONS.keys.toList(), applied)
        for (name in SettingsImport.FIELD_SECTIONS.keys) {
            val expected = if (name == "Password") inputs.getValue(name)
            else inputs.getValue(name).trim()
            assertEquals(name, expected, storedValue(s, name))
        }
        // The token at rest is ciphertext, never the value itself.
        val rawToken = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getString("serverToken", null)
        assertNotEquals(inputs.getValue("Music server token"), rawToken)
        val rawAgentToken = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getString("agent_token_enc", null)
        assertNotEquals(inputs.getValue("Agent token"), rawAgentToken)
    }

    /** Reads each declared field back from the store property the
     *  settings page and the app read. */
    private fun storedValue(s: SettingsStore, name: String): String = when (name) {
        "Server URL" -> s.couchUrl.value
        "Database" -> s.couchDbName.value
        "Username" -> s.couchUser.value
        "Password" -> s.couchPassword.value
        "Music server URL" -> s.serverUrl.value
        "Music server token" -> s.serverToken.value
        "Agent endpoint URL" -> s.agentUrl.value
        "Agent token" -> s.agentToken.value
        "Diagnostics enabled" -> s.diagnosticsEnabled.value.toString()
        "Download to SD card" -> s.sdCardDownloads.value.toString()
        else -> throw AssertionError(
            "FIELD_SECTIONS declares \"$name\" but the test cannot read it back."
        )
    }

    @Test
    fun diagnosticsToggleRoundTripsThroughImport() {
        val s = store()
        // A JSON boolean in the bundle parses to the string "true".
        val on = SettingsImport.parse(bundle("\"Diagnostics enabled\": true"))
        assertEquals(listOf("Diagnostics enabled"), SettingsImport.apply(on, s))
        assertTrue(s.diagnosticsEnabled.value)
        // The value survives a store rebuild, like the settings page toggle.
        assertTrue(store().diagnosticsEnabled.value)
        val off = SettingsImport.parse(bundle("\"Diagnostics enabled\": false"))
        assertEquals(listOf("Diagnostics enabled"), SettingsImport.apply(off, s))
        assertTrue(!s.diagnosticsEnabled.value)
        // A value that is not a plain boolean applies nothing.
        val bad = SettingsImport.parse(bundle("\"Diagnostics enabled\": \"yes\""))
        assertEquals(emptyList<String>(), SettingsImport.apply(bad, s))
        assertTrue(!s.diagnosticsEnabled.value)
    }

    @Test
    fun fieldSectionsCoverEveryKnownField() {
        assertEquals(
            setOf(
                "Server URL", "Database", "Username", "Password",
                "Music server URL", "Music server token",
                "Agent endpoint URL", "Agent token",
                "Diagnostics enabled", "Download to SD card",
            ),
            SettingsImport.FIELD_SECTIONS.keys,
        )
        assertEquals(
            setOf("Playback sync", "Server", "Ask agent", "Local diagnostics", "Downloads"),
            SettingsImport.FIELD_SECTIONS.values.toSet(),
        )
    }

    @Test
    fun importedAgentTokenSurvivesARebuild() {
        val parsed = SettingsImport.parse(
            bundle(
                "\"Agent endpoint URL\": \"https://api.example.com/notes/send\"," +
                    "\"Agent token\": \"agtok-123\""
            )
        )
        SettingsImport.apply(parsed, store())
        val s = store()
        assertEquals("https://api.example.com/notes/send", s.agentUrl.value)
        assertEquals("agtok-123", s.agentToken.value)
    }
}
