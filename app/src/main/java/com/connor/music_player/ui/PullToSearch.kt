package com.connor.music_player.ui

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Pull-down-at-the-top → search, hand-rolled on [NestedScrollConnection].
 *
 *  Why not material3's `PullToRefreshBox`: with `isRefreshing` pinned false
 *  (there is no refresh to run - the "result" is the search overlay opening),
 *  its [androidx.compose.material3.pulltorefresh.PullToRefreshState.distanceFraction]
 *  never settles back to 0 after a triggering release, so anything drawn from
 *  it (our search-pill affordance) floats over the note forever. This
 *  connection owns the whole lifecycle: drag progress, release, settle -
 *  [fraction] always returns to 0.
 *
 *  Semantics match the files screen's pull-to-search: overscrolling downward
 *  at the top of the list accumulates progress toward [threshold]; releasing
 *  past it fires [onTrigger]. The overscroll that reaches this connection is
 *  by definition unconsumed by the list, i.e. the list is already at its top
 *  - no extra at-top bookkeeping is needed. */
@Stable
class PullToSearchState internal constructor(
    private val thresholdPx: Float,
    private val scope: CoroutineScope,
    onTrigger: () -> Unit,
) {
    internal var onTrigger by mutableStateOf(onTrigger)

    /** Gesture progress toward the trigger threshold, 0..1. */
    var fraction by mutableFloatStateOf(0f)
        private set

    private var settle: Job? = null

    internal val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            // Dragging back up while pulled: collapse the pull first, hand the
            // rest to the list so it starts scrolling exactly when the pill
            // has fully folded away.
            if (source != NestedScrollSource.Drag || available.y >= 0f || fraction <= 0f) {
                return Offset.Zero
            }
            val collapse = (available.y / thresholdPx).coerceAtLeast(-fraction)
            settleIfNeeded()
            fraction += collapse
            return Offset(0f, collapse * thresholdPx)
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            // Downward drag the list couldn't consume (already at top):
            // that overscroll IS the pull.
            if (source != NestedScrollSource.Drag || available.y <= 0f || fraction >= 1f) {
                return Offset.Zero
            }
            settleIfNeeded()
            fraction = (fraction + available.y / thresholdPx).coerceIn(0f, 1f)
            return available
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            if (fraction >= 1f) onTrigger()
            animateSettle()
            return Velocity.Zero
        }
    }

    private fun settleIfNeeded() {
        settle?.cancel()
    }

    /** Direct drag input for non-scrollable surfaces (the title pull,
     *  below): feed raw vertical drag deltas in px (positive = down) into
     *  the same [fraction] the overscroll path fills, so the pill and
     *  content offset animate identically. Dragging up collapses the pull,
     *  like the nested-scroll path does. */
    fun dragBy(deltaPx: Float) {
        if (deltaPx == 0f) return
        settleIfNeeded()
        fraction = (fraction + deltaPx / thresholdPx).coerceIn(0f, 1f)
    }

    /** Release of a direct drag: same semantics as [onPostFling] - trigger
     *  past the threshold, then always settle back to 0. */
    fun dragRelease() {
        if (fraction >= 1f) onTrigger()
        animateSettle()
    }

    /** Cancelled drag (gesture stolen by the system): settle without
     *  triggering. */
    fun dragCancel() {
        animateSettle()
    }

    internal fun animateSettle() {
        settle?.cancel()
        settle = scope.launch {
            animate(
                initialValue = fraction,
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.8f, stiffness = 400f),
            ) { v, _ -> fraction = v }
        }
    }
}

/** Threshold-style factory: fires [onTrigger] on release once the overscroll
 *  exceeded [threshold] (80dp, matching material3's pull-to-refresh). */
@Composable
fun rememberPullToSearchState(
    threshold: Dp = 80.dp,
    onTrigger: () -> Unit,
): PullToSearchState {
    val thresholdPx = with(LocalDensity.current) { threshold.toPx() }
    val scope = rememberCoroutineScope()
    val trigger by rememberUpdatedState(onTrigger)
    return remember(thresholdPx) {
        PullToSearchState(thresholdPx, scope) { trigger() }
    }
}

/** Install the pull-to-search gesture on an ancestor of the scrollable. */
fun Modifier.pullToSearch(state: PullToSearchState): Modifier =
    nestedScroll(state.connection)

/** Install pull-to-search on a non-scrollable surface - the note title in
 *  the top bar. Dragging down fills the same [PullToSearchState.fraction]
 *  the overscroll path uses (identical pill + content-shift animation) and
 *  releasing past the threshold fires [PullToSearchState.onTrigger]. This
 *  works from anywhere in the note: no need to scroll to the top first. */
fun Modifier.titlePullToSearch(state: PullToSearchState): Modifier =
    pointerInput(state) {
        detectVerticalDragGestures(
            onDragEnd = { state.dragRelease() },
            onDragCancel = { state.dragCancel() },
        ) { change, dragAmount ->
            change.consume()
            state.dragBy(dragAmount)
        }
    }

/** Affordance shown while pulling down at the top of a note: a small search
 *  pill that scales/fades in with [PullToSearchState.fraction], hinting that
 *  releasing past the threshold opens the note-switcher overlay. Aligned by
 *  the caller (top-center over the document). Hidden when the pull
 *  collapses. */
@Composable
fun PullSearchPill(state: PullToSearchState, modifier: Modifier = Modifier) {
    val fraction = state.fraction
    if (fraction <= 0.005f) return
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 4.dp,
        modifier = modifier
            .padding(top = 8.dp)
            .graphicsLayer {
                alpha = fraction
                scaleX = 0.5f + 0.5f * fraction
                scaleY = 0.5f + 0.5f * fraction
            },
    ) {
        Icon(
            Icons.Filled.Search,
            contentDescription = "Search music",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(10.dp),
        )
    }
}
