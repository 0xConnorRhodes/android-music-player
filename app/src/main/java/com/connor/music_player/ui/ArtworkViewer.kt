package com.connor.music_player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import coil.compose.AsyncImage
import java.io.File

/**
 * Pinch-zoom + pan state for the artwork viewer. Pure transform math so
 * it unit-tests without a screen: [addGesture] multiplies the pinch
 * zoom (clamped to [MIN_SCALE]..[MAX_SCALE]), accumulates the pan, and
 * clamps the pan to half the viewport per axis scaled by the current
 * zoom, so the image cannot be dragged fully offscreen while zoomed and
 * always snaps back to a stable state at scale 1.
 */
class ArtworkZoomState {
    var scale by mutableFloatStateOf(1f)
        private set
    var offset by mutableStateOf(Offset.Zero)
        private set

    /** One transform-gesture frame (pan/zoom deltas from the detector). */
    fun addGesture(pan: Offset, zoom: Float, viewport: IntSize) {
        scale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
        if (scale <= 1f) {
            offset = Offset.Zero
            return
        }
        val next = offset + pan
        val maxX = viewport.width / 2f * (scale - 1f)
        val maxY = viewport.height / 2f * (scale - 1f)
        offset = Offset(
            next.x.coerceIn(-maxX, maxX),
            next.y.coerceIn(-maxY, maxY)
        )
    }

    /** Double-tap: jump between fit-to-screen and [DOUBLE_TAP_SCALE]. */
    fun toggleZoom(viewport: IntSize) {
        if (scale > 1f) {
            reset()
        } else {
            addGesture(Offset.Zero, DOUBLE_TAP_SCALE, viewport)
        }
    }

    fun reset() {
        scale = 1f
        offset = Offset.Zero
    }

    companion object {
        const val MIN_SCALE = 1f
        const val MAX_SCALE = 6f
        const val DOUBLE_TAP_SCALE = 2.5f
    }
}

/**
 * Fullscreen gallery-style viewer for one track's album art, opened by
 * long-pressing the artwork on the player page: pinch to zoom, pan
 * while zoomed, double-tap to toggle 1x/2.5x, tap to close, and the
 * system back gesture closes it back onto the player page
 * ([BackHandler]; the player overlay itself is not a back target).
 */
@Composable
fun ArtworkViewerOverlay(artworkPath: String, title: String, onDismiss: () -> Unit) {
    BackHandler(onBack = onDismiss)
    val zoom = remember(artworkPath) { ArtworkZoomState() }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoomChange, _ ->
                    zoom.addGesture(pan, zoomChange, size)
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onDismiss() },
                    onDoubleTap = { zoom.toggleZoom(size) }
                )
            }
    ) {
        AsyncImage(
            model = File(artworkPath),
            contentDescription = "Zoomed album art",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offset.x
                    translationY = zoom.offset.y
                }
        )
    }
}
