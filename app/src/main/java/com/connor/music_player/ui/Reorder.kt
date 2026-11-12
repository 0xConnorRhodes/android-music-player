package com.connor.music_player.ui

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex

/**
 * Long-press drag reorder for LazyColumn rows keyed by position. Live
 * move: while an item is dragged, [onMove] is called whenever its
 * center crosses another visible item's center, so the list reorders
 * under the finger and the dragged row follows through [itemModifier].
 * Used by the queue and the playlist editor.
 */
class ReorderState(
    private val listState: LazyListState,
    private val onMove: (Int, Int) -> Unit
) {
    var draggingIndex by mutableIntStateOf(-1)
        private set
    private var dragOffset by mutableFloatStateOf(0f)
    private var draggedItemHeight = 0

    fun handleModifier(index: Int): Modifier = Modifier.pointerInput(index) {
        detectDragGesturesAfterLongPress(
            onDragStart = {
                draggingIndex = index
                dragOffset = 0f
                draggedItemHeight = listState.layoutInfo.visibleItemsInfo
                    .firstOrNull { it.index == index }?.size ?: 0
            },
            onDragEnd = {
                draggingIndex = -1
                dragOffset = 0f
            },
            onDragCancel = {
                draggingIndex = -1
                dragOffset = 0f
            },
            onDrag = { change, dragAmount ->
                change.consume()
                if (draggingIndex < 0) return@detectDragGesturesAfterLongPress
                dragOffset += dragAmount.y
                val info = listState.layoutInfo
                val dragged = info.visibleItemsInfo.firstOrNull { it.index == draggingIndex }
                    ?: return@detectDragGesturesAfterLongPress
                val center = dragged.offset + dragOffset + dragged.size / 2f
                val target = info.visibleItemsInfo.firstOrNull { item ->
                    item.index != draggingIndex &&
                        center >= item.offset && center <= item.offset + item.size
                } ?: return@detectDragGesturesAfterLongPress
                val from = draggingIndex
                val to = target.index
                // The dragged row's layout position jumps by the height
                // of the rows it swaps with; compensate so the row stays
                // under the finger.
                dragOffset -= (target.offset - dragged.offset).toFloat()
                draggingIndex = to
                draggedItemHeight = dragged.size
                onMove(from, to)
            }
        )
    }

    fun itemModifier(index: Int): Modifier =
        if (index == draggingIndex) {
            Modifier
                .zIndex(1f)
                .graphicsLayer {
                    translationY = dragOffset
                    shadowElevation = 8f
                }
        } else {
            Modifier
        }
}

@Composable
fun rememberReorderState(
    listState: LazyListState,
    onMove: (Int, Int) -> Unit
): ReorderState = remember(listState) { ReorderState(listState, onMove) }
