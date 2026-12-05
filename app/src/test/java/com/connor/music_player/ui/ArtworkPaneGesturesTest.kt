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
import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * The player-page artwork pane's gestures (Robolectric compose UI
 * test, self-verification rung 1). v11 added the podcasts player's
 * double-tap play/pause burst alongside the existing long-press artwork
 * viewer; these tests pin the disambiguation: double-tap toggles
 * playback, long-press still opens the viewer, and a lone tap is still
 * a no-op (it must not toggle, and no gesture may swallow another).
 * The two-finger tap (cover pulse, same toggle, no burst) is pinned both as the
 * pure isTwoFingerTap rule (podcasts' TwoFingerTapTest, mirrored) and
 * as a real multi-touch injection on the pane, which must toggle
 * exactly once: a second toggle would mean the tap detector also read
 * the gesture as a double-tap, and a long-press would mean it read it
 * as a hold. The double-tap, two-finger tap, and single tap are then
 * pinned again with artworkPath = null: the gestures hang on the pane
 * itself, so a track with no artwork (only the placeholder tile
 * renders) takes them exactly the same.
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

    private fun setContent(
        playing: Boolean = false,
        artworkPath: String? = "/no/such/cover.jpg"
    ) {
        toggles = 0
        longPresses = 0
        rule.setContent {
            MaterialTheme {
                ArtworkPane(
                    artworkPath = artworkPath,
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
    fun `two finger tap toggles play pause exactly once`() {
        setContent(playing = true)
        art().performTouchInput {
            down(0, Offset(center.x - 100f, center.y))
            down(1, Offset(center.x + 100f, center.y))
            up(0)
            up(1)
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(1, toggles)
        assertEquals(0, longPresses)
    }

    @Test
    fun `two finger tap rule qualifies and rejects`() {
        assertTrue(isTwoFingerTap(2, movedBeyondSlop = false, durationMs = 80, allInBand = true))
        assertTrue(isTwoFingerTap(3, movedBeyondSlop = false, durationMs = 500, allInBand = true))
        // Not on the first finger alone.
        assertFalse(isTwoFingerTap(1, movedBeyondSlop = false, durationMs = 80, allInBand = true))
        // A swipe or drag is not a tap.
        assertFalse(isTwoFingerTap(2, movedBeyondSlop = true, durationMs = 80, allInBand = true))
        // A hold is not a tap.
        assertFalse(isTwoFingerTap(2, movedBeyondSlop = false, durationMs = 501, allInBand = true))
        // Fingers off the art do not count.
        assertFalse(isTwoFingerTap(2, movedBeyondSlop = false, durationMs = 80, allInBand = false))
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

    @Test
    fun `double tap toggles play pause with no artwork`() {
        setContent(playing = true, artworkPath = null)
        art().performTouchInput { doubleClick() }
        rule.waitForIdle()
        assertEquals(1, toggles)
        assertEquals(0, longPresses)
    }

    @Test
    fun `two finger tap toggles play pause exactly once with no artwork`() {
        setContent(playing = true, artworkPath = null)
        art().performTouchInput {
            down(0, Offset(center.x - 100f, center.y))
            down(1, Offset(center.x + 100f, center.y))
            up(0)
            up(1)
        }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(1, toggles)
        assertEquals(0, longPresses)
    }

    @Test
    fun `single tap is still a no-op with no artwork`() {
        setContent(artworkPath = null)
        art().performTouchInput { click() }
        rule.waitForIdle()
        rule.mainClock.advanceTimeBy(1_000)
        rule.waitForIdle()
        assertEquals(0, toggles)
        assertEquals(0, longPresses)
    }
}
