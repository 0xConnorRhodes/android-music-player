package com.connor.music_player.data

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first

/**
 * Download-everything mode is reactive on the store (list screens hide
 * the Downloaded only filter the moment the mode turns on, no app
 * restart) and persists across store rebuilds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class DownloadEverythingModeTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context().getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun defaultIsOff() {
        assertFalse(SettingsStore(context(), PlainCipher()).downloadEverything.value)
    }

    @Test
    fun setterEmitsWithoutARestartAndPersists() = kotlinx.coroutines.runBlocking {
        val store = SettingsStore(context(), PlainCipher())
        // A collector sees the emission without any restart.
        val seen = async { store.downloadEverything.first { it } }
        store.setDownloadEverything(true)
        assertTrue(seen.await())
        assertTrue(store.downloadEverything.value)
        // A fresh store instance (a restart) reads the same mode.
        assertTrue(SettingsStore(context(), PlainCipher()).downloadEverything.value)
        store.setDownloadEverything(false)
        assertFalse(SettingsStore(context(), PlainCipher()).downloadEverything.value)
    }
}
