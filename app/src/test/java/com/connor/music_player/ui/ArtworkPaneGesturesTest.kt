package com.connor.music_player.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.click
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The player-page artwork pane's three gestures (Robolectric compose UI
 * test, self-verification rung 1). v11 added the podcasts player's
 * double-tap play/pause burst alongside the existing long-press artwork
 * viewer; these tests pin the detectTapGestures disambiguation:
 * double-tap toggles playback, long-press still opens the viewer, and a
 * lone tap is still a no-op (it must not toggle, and neither gesture may
 * swallow another).
 */
@RunWith(AndroidJUnit4::class)
// Plain Application: the app's App.onCreate builds a PlayerConnection whose
// MediaController bind NPEs under Robolectric; the pane under test needs no
// app object.
@Config(sdk = [35], application = Application::class)
class ArtworkPaneGesturesTest {

    @get:Rule val rule = createComposeRule()

    private var toggles = 0
    private var longPresses = 0

    private fun setContent(playing: Boolean = false) {
        toggles = 0
        longPresses = 0
        rule.setContent {
            MaterialTheme {
                ArtworkPane(
                    artworkPath = "/no/such/cover.jpg",
                    title = "T",
                    modifier = Modifier.fillMaxSize(),
                    playing = playing,
                    onPlayPause = { toggles++ },
                    onLongPress = { longPresses++ }
                )
            }
        }
        rule.waitForIdle()
    }

    private fun art() = rule.onNodeWithContentDescription("Album art")

    @Test
    fun `double tap toggles play pause`() {
        setContent(playing = true)
        art().performTouchInput { doubleClick() }
        rule.waitForIdle()
        assertEquals(1, toggles)
        assertEquals(0, longPresses)
    }

    @Test
    fun `long press still opens the artwork viewer path`() {
        setContent()
        art().performTouchInput { longClick() }
        rule.waitForIdle()
        assertEquals(1, longPresses)
        assertEquals(0, toggles)
    }

    @Test
    fun `single tap is still a no-op`() {
        setContent()
        art().performTouchInput { click() }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0, toggles)
        assertEquals(0, longPresses)
    }
}
