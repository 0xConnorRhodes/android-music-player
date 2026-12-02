package com.connor.music_player.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.music_player.App

/** The queue-count badge: monochrome (dark-gray pill, white text), the
 *  Podcasts convention, so a full queue never reads as an alert. */
@Composable
fun QueueCountBadge(count: Int, modifier: Modifier = Modifier) {
    Badge(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.onSurfaceVariant,
        contentColor = MaterialTheme.colorScheme.surface
    ) { Text("$count") }
}

/**
 * The mini player, Podcasts NowPlayingBar spec: 114dp row on
 * surfaceContainerHigh, 84dp cover (8dp corners), title over artist, a
 * queue button with the monochrome count badge, a bare play/pause
 * button, and a 3dp progress hairline under the row. The surface runs
 * to the physical bottom edge (behind the gesture strip). Tap opens
 * the full player; swipe up is the drag-linked expand
 * (MiniPlayerExpandDrag).
 */
@Composable
fun MiniPlayer(onOpenPlayer: () -> Unit, onOpenQueue: () -> Unit) {
    val app = App.get()
    val np by app.player.nowPlaying.collectAsState()
    val position by app.player.positionMs.collectAsState()
    val queueState by app.queue.state.collectAsState()

    AnimatedVisibility(visible = np != null) {
        np?.let { now ->
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(114.dp)
                            .clickable(onClick = onOpenPlayer)
                            .expandPlayerOnDrag(onOpenPlayer)
                            .padding(horizontal = 12.dp)
                    ) {
                        TrackArtwork(
                            artworkPath = now.artworkPath,
                            title = now.title,
                            modifier = Modifier.size(84.dp)
                        )
                        Column(
                            Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp)
                        ) {
                            Text(
                                now.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                now.artist,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Box {
                            IconButton(onClick = onOpenQueue) {
                                Icon(
                                    Icons.AutoMirrored.Filled.PlaylistPlay,
                                    contentDescription = "Up Next queue"
                                )
                            }
                            if (queueState.items.isNotEmpty()) {
                                QueueCountBadge(
                                    queueState.items.size,
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .offset(x = (-2).dp, y = 1.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = { app.player.togglePlayPause() },
                            modifier = Modifier.size(72.dp)
                        ) {
                            Icon(
                                if (now.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (now.isPlaying) "Pause" else "Play",
                                modifier = Modifier.size(36.dp)
                            )
                        }
                    }
                    if (now.durationMs > 0) {
                        LinearProgressIndicator(
                            progress = { (position.toFloat() / now.durationMs).coerceIn(0f, 1f) },
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                        )
                    }
                    Spacer(
                        Modifier
                            .fillMaxWidth()
                            .windowInsetsBottomHeight(WindowInsets.navigationBars)
                            .clickable(onClick = onOpenPlayer)
                    )
                }
            }
        }
    }
}
