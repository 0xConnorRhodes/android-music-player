package com.connor.music_player.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pinch/pan math for the artwork viewer (ArtworkZoomState). */
class ArtworkZoomStateTest {

    private val viewport = IntSize(1000, 2000)

    @Test
    fun `pinch zooms in and clamps to max scale`() {
        val s = ArtworkZoomState()
        s.addGesture(Offset.Zero, 2f, viewport)
        assertEquals(2f, s.scale)
        s.addGesture(Offset.Zero, 10f, viewport)
        assertEquals(ArtworkZoomState.MAX_SCALE, s.scale)
    }

    @Test
    fun `zoom never goes below fit-to-screen`() {
        val s = ArtworkZoomState()
        s.addGesture(Offset.Zero, 0.1f, viewport)
        assertEquals(1f, s.scale)
    }

    @Test
    fun `pan accumulates while zoomed`() {
        val s = ArtworkZoomState()
        s.addGesture(Offset.Zero, 2f, viewport)
        s.addGesture(Offset(40f, 60f), 1f, viewport)
        assertEquals(Offset(40f, 60f), s.offset)
    }

    @Test
    fun `pan clamps to half the viewport scaled by zoom`() {
        val s = ArtworkZoomState()
        s.addGesture(Offset.Zero, 2f, viewport)
        // maxX = 1000/2 * (2-1) = 500; maxY = 2000/2 * (2-1) = 1000.
        s.addGesture(Offset(900f, -1500f), 1f, viewport)
        assertEquals(Offset(500f, -1000f), s.offset)
    }

    @Test
    fun `pan stays zero while not zoomed`() {
        val s = ArtworkZoomState()
        s.addGesture(Offset(30f, 40f), 1f, viewport)
        assertEquals(Offset.Zero, s.offset)
    }

    @Test
    fun `pinch back to one resets the offset`() {
        val s = ArtworkZoomState()
        s.addGesture(Offset.Zero, 3f, viewport)
        s.addGesture(Offset(100f, 0f), 1f, viewport)
        assertTrue(s.offset != Offset.Zero)
        s.addGesture(Offset.Zero, 0.2f, viewport)
        assertEquals(1f, s.scale)
        assertEquals(Offset.Zero, s.offset)
    }

    @Test
    fun `double tap toggles between fit and double-tap zoom`() {
        val s = ArtworkZoomState()
        s.toggleZoom(viewport)
        assertEquals(ArtworkZoomState.DOUBLE_TAP_SCALE, s.scale)
        s.toggleZoom(viewport)
        assertEquals(1f, s.scale)
        assertEquals(Offset.Zero, s.offset)
    }
}
