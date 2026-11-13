package com.connor.music_player

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.connor.music_player.data.SettingsStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The v1 → v2 folder-access upgrade: v1 stored a raw path
 * ("musicRootPath") and read it under all-files access. v2 reads only
 * through a SAF tree grant, and a path cannot become one - so a store
 * carrying only the legacy pref must report "no folder picked" (the
 * state the first-run prompt keys on), while the legacy value stays
 * readable for reference.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsStoreUpgradeTest {

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    @Test
    fun legacyPathOnlyInstallHasNoPickedFolder() {
        val ctx = context()
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
            .edit()
            .putString("musicRootPath", "/storage/emulated/0/sync/music")
            .commit()
        val store = SettingsStore(ctx)
        assertNull(store.musicRootUri.value)
        assertEquals("", store.musicRootName.value)
        assertEquals("/storage/emulated/0/sync/music", store.legacyMusicRootPath)
    }

    @Test
    fun pickedFolderRoundTrips() {
        val ctx = context()
        val uri = "content://com.android.externalstorage.documents/tree/primary%3Async%2Fmusic"
        val store = SettingsStore(ctx)
        store.setMusicRoot(uri, "music")
        assertEquals(uri, store.musicRootUri.value)
        assertEquals("music", store.musicRootName.value)
        // A fresh store over the same prefs (the next process) sees it.
        val reopened = SettingsStore(ctx)
        assertEquals(uri, reopened.musicRootUri.value)
        assertEquals("music", reopened.musicRootName.value)
    }
}
