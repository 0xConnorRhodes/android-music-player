package com.connor.music_player

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.data.AppTheme
import com.connor.music_player.data.PlainCipher
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.ui.theme.isDarkTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The theme choice persists across store instances and maps to the
 *  applied dark/light theme as System/Dark/Light say. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ThemeSettingTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context().getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun defaultIsSystem() {
        val store = SettingsStore(context(), PlainCipher())
        assertEquals(AppTheme.SYSTEM, store.theme.value)
    }

    @Test
    fun choicePersistsAcrossStoreInstances() {
        SettingsStore(context(), PlainCipher()).setTheme(AppTheme.DARK)
        assertEquals(AppTheme.DARK, SettingsStore(context(), PlainCipher()).theme.value)

        SettingsStore(context(), PlainCipher()).setTheme(AppTheme.LIGHT)
        assertEquals(AppTheme.LIGHT, SettingsStore(context(), PlainCipher()).theme.value)

        SettingsStore(context(), PlainCipher()).setTheme(AppTheme.SYSTEM)
        assertEquals(AppTheme.SYSTEM, SettingsStore(context(), PlainCipher()).theme.value)
    }

    @Test
    fun unmappedStoredValueFallsBackToSystem() {
        context().getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().putString("theme", "garbage").commit()
        assertEquals(AppTheme.SYSTEM, SettingsStore(context(), PlainCipher()).theme.value)
    }

    @Test
    fun storedValueMapsToAppliedTheme() {
        assertTrue(isDarkTheme(AppTheme.DARK, systemDark = false))
        assertTrue(isDarkTheme(AppTheme.DARK, systemDark = true))
        assertFalse(isDarkTheme(AppTheme.LIGHT, systemDark = false))
        assertFalse(isDarkTheme(AppTheme.LIGHT, systemDark = true))
        assertEquals(false, isDarkTheme(AppTheme.SYSTEM, systemDark = false))
        assertEquals(true, isDarkTheme(AppTheme.SYSTEM, systemDark = true))
    }
}
