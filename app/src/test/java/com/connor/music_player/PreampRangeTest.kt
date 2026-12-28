package com.connor.music_player

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.data.PlainCipher
import com.connor.music_player.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The preamp range is -30 to +15 dB everywhere: the store clamps on
 * write and on read, so a value outside the range (an old preset, an
 * imported bundle) can never reach the slider out of bounds. The
 * with-ReplayGain preamp no longer exists; the no-tag preamp is the
 * only one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PreampRangeTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Before
    fun clearPrefs() {
        context().getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun minus25IsStoredUnchanged() {
        val store = SettingsStore(context(), PlainCipher())
        store.setPreampWithoutDb(-25f)
        assertEquals(-25f, store.preampWithoutDb.value, 0.0f)
    }

    @Test
    fun minus30IsStoredUnchanged() {
        val store = SettingsStore(context(), PlainCipher())
        store.setPreampWithoutDb(-30f)
        assertEquals(-30f, store.preampWithoutDb.value, 0.0f)
    }

    @Test
    fun writesOutsideTheRangeAreClamped() {
        val store = SettingsStore(context(), PlainCipher())
        store.setPreampWithoutDb(20f)
        assertEquals(15f, store.preampWithoutDb.value, 0.0f)
    }
}
