package com.connor.music_player

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.data.PlainCipher
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.ui.theme.MusicPlayerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The first-run contract, both states:
 *
 *  - Unconfigured (fresh install, or settings cleared): the store
 *    reports no server, and the gate shows the server setup prompt -
 *    the whole screen is the prompt, with the button that opens
 *    Settings. No error banner: nothing has been asked of any server.
 *  - Configured: the gate hands the screen to the library content,
 *    and the stored values survive a store rebuild (the next process).
 *
 * A legacy install's stale folder prefs (the pre-manifest era wrote
 * them) must be ignored: they never make the store configured and
 * nothing reads them back.
 */
@RunWith(RobolectricTestRunner::class)
// A plain Application: the app class binds the media session service,
// which has nothing to bind to on the JVM and would only throw here.
@Config(application = Application::class, sdk = [35])
class FirstRunServerSetupTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @get:Rule val compose = createComposeRule()

    @Test
    fun freshInstallIsUnconfigured() {
        val store = SettingsStore(context(), PlainCipher())
        assertFalse(store.serverConfigured())
        assertFalse(store.serverUrl.value.isNotBlank() && store.serverToken.value.isNotBlank())
    }

    @Test
    fun legacyFolderPrefsAreIgnored() {
        context().getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit()
            .putString("musicRootPath", "/storage/emulated/0/sync/music")
            .putString("musicRootUri", "content://example/tree/primary%3Amusic")
            .putString("musicRootName", "music")
            .commit()
        val store = SettingsStore(context(), PlainCipher())
        assertFalse(
            "A stale folder pref must never satisfy the server gate",
            store.serverConfigured()
        )
    }

    @Test
    fun gateShowsServerSetupWhenUnconfigured() {
        compose.setContent {
            MusicPlayerTheme {
                ServerGate(configured = false, onOpenSettings = {}) {
                    androidx.compose.material3.Text("LIBRARY CONTENT")
                }
            }
        }
        compose.onNodeWithText("Welcome to Music").assertIsDisplayed()
        compose.onNodeWithText("Open Settings").assertIsDisplayed()
    }

    @Test
    fun gateOpensSettingsFromThePrompt() {
        var opened = false
        compose.setContent {
            MusicPlayerTheme {
                ServerGate(configured = false, onOpenSettings = { opened = true }) {}
            }
        }
        compose.onNodeWithText("Open Settings").performClick()
        assertTrue(opened)
    }

    @Test
    fun gateShowsLibraryWhenConfigured() {
        compose.setContent {
            MusicPlayerTheme {
                ServerGate(configured = true, onOpenSettings = {}) {
                    androidx.compose.material3.Text("LIBRARY CONTENT")
                }
            }
        }
        compose.onNodeWithText("LIBRARY CONTENT").assertIsDisplayed()
        compose.onNodeWithText("Welcome to Music").assertDoesNotExist()
    }

    @Test
    fun configuredStoreSurvivesRebuild() {
        val store = SettingsStore(context(), PlainCipher())
        store.setServerUrl("https://srv.example.com")
        store.setServerToken("tok-123")
        assertTrue(store.serverConfigured())
        // The token at rest is not the value itself (PlainCipher base64s it).
        val rawToken = context().getSharedPreferences("settings", Context.MODE_PRIVATE)
            .getString("serverToken", null)
        assertNotEquals("tok-123", rawToken)
        val reopened = SettingsStore(context(), PlainCipher())
        assertEquals("https://srv.example.com", reopened.serverUrl.value)
        assertEquals("tok-123", reopened.serverToken.value)
        assertTrue(reopened.serverConfigured())
    }

    @Test
    fun urlOnlyIsNotConfigured() {
        val store = SettingsStore(context(), PlainCipher())
        store.setServerUrl("https://srv.example.com")
        assertFalse(store.serverConfigured())
    }
}
