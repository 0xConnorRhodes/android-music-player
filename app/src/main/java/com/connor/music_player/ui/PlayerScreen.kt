package com.connor.music_player.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationEndReason
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.activity.compose.BackHandler
import androidx.compose.animation.graphics.ExperimentalAnimationGraphicsApi
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.connor.music_player.App
import com.connor.music_player.R
import com.connor.music_player.tags.ReplayGain
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The full player: an overlay over the current screen (not a nav
 * destination), so the swipe-down dismiss reveals the live page
 * mid-gesture. Finger-following in both directions: born at the finger
 * when the mini bar's swipe-up births it (PlayerOpenDragMirror), and
 * its own swipe-down tracks the finger and commits at the configurable
 * dismiss distance (SettingsStore.dismissSwipeDp, 50/100/150/200,
 * default 150). Two panes: the player and the Up Next queue.
 */
@Composable
fun PlayerScreen(
    onBack: () -> Unit,
    initialPage: Int,
    onOpenSearch: () -> Unit,
    navPullState: PullToSearchState
) {
    val app = App.get()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val screenH = with(density) { LocalConfiguration.current.screenHeightDp.dp.toPx() }
    val dismissPx = with(density) { app.settings.dismissSwipeDp.collectAsState().value.dp.toPx() }

    var page by rememberSaveable { mutableIntStateOf(initialPage) }

    // Pull-down search from the player page's top header region, the
    // notes app's title-bar gesture: a pull that starts at the very top
    // fills this state instead of the dismiss drag (the header's child
    // detector claims the gesture first and the root detector cancels),
    // and releasing past the threshold opens the search overlay over
    // the player. A pull from anywhere below the header still dismisses.
    val searchPull = rememberPullToSearchState(onTrigger = onOpenSearch)

    // Long-pressing the album art opens the zoomable viewer (path, title).
    var artworkViewer by remember { mutableStateOf<Pair<String, String>?>(null) }

    // The player-page links push the existing detail screens INTO the
    // overlay (artist name -> artist page, album name -> album page) so
    // playback and the queue are untouched and back lands on the player.
    // detailArtist is the artist page currently open; detailAlbum the
    // album page (detailAlbumArtist is its artist argument). The two
    // are INDEPENDENT: an album page opened by the player's album link
    // has no artist page behind it (back returns straight to the
    // player), while an album page opened FROM the artist page keeps
    // detailArtist set (back returns to that artist page). Saveable: a
    // fold posture change recreates the activity and the detail page
    // must survive like a nav destination.
    var detailArtist by rememberSaveable { mutableStateOf<String?>(null) }
    var detailAlbum by rememberSaveable { mutableStateOf<String?>(null) }
    var detailAlbumArtist by rememberSaveable { mutableStateOf<String?>(null) }
    val closeDetail: () -> Unit = {
        if (detailAlbum != null) {
            detailAlbum = null
            detailAlbumArtist = null
        } else {
            detailArtist = null
        }
    }
    BackHandler(enabled = detailArtist != null || detailAlbum != null, onBack = closeDetail)

    // Born at the drag position when the mini bar birthed us; otherwise
    // at 0 (MainActivity's slide-in handles the entrance).
    val dragY = remember {
        Animatable(PlayerOpenDrag.fraction.value?.let { it * screenH } ?: 0f)
    }
    PlayerOpenDragMirror(dragY) { onBack() }

    fun dismiss() {
        scope.launch {
            dragY.animateTo(screenH, tween(240))
            onBack()
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = dragY.value }
            .pointerInput(dismissPx) {
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dragY.value >= dismissPx) {
                            dismiss()
                        } else {
                            scope.launch {
                                dragY.animateTo(
                                    0f,
                                    spring(stiffness = Spring.StiffnessMediumLow)
                                )
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch {
                            dragY.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                        }
                    }
                ) { change, dragAmount ->
                    if (PlayerOpenDrag.fraction.value != null) return@detectVerticalDragGestures
                    val next = (dragY.value + dragAmount).coerceIn(0f, screenH)
                    if (dragAmount > 0 || dragY.value > 0f) {
                        change.consume()
                        scope.launch { dragY.snapTo(next) }
                    }
                }
            }
    ) {
        // The overlay draws edge to edge; the panes' top bars must
        // clear the status bar (and a top camera cutout) themselves.
        // The Surface background still fills the whole window behind
        // them, including during the dismiss drag.
        Box(Modifier.fillMaxSize().statusBarsPadding()) {
            if (page == 1) {
                QueuePane(onShowPlayer = { page = 0 }, onCollapse = { dismiss() })
            } else {
                PlayerPane(
                    onShowQueue = { page = 1 },
                    onCollapse = { dismiss() },
                    searchPull = searchPull,
                    onOpenArtwork = { path, title -> artworkViewer = path to title },
                    onOpenArtist = {
                        detailArtist = it
                        detailAlbum = null
                        detailAlbumArtist = null
                    },
                    onOpenAlbum = { artist, album ->
                        // From the player's album link: NO artist page
                        // behind this one.
                        detailArtist = null
                        detailAlbum = album
                        detailAlbumArtist = artist
                    }
                )
            }
            if (detailArtist == null && detailAlbum == null) {
                PullSearchPill(searchPull, Modifier.align(Alignment.TopCenter))
            }
            val dArtist = detailArtist
            val dAlbum = detailAlbum
            if (dAlbum != null) {
                AlbumDetailScreen(
                    artist = detailAlbumArtist ?: "",
                    album = dAlbum,
                    pullState = navPullState,
                    onBack = closeDetail
                )
            } else if (dArtist != null) {
                ArtistDetailScreen(
                    artist = dArtist,
                    pullState = navPullState,
                    onBack = closeDetail,
                    onOpenAlbum = { artist, album ->
                        // From the artist page: the artist page stays
                        // behind this album page.
                        detailAlbum = album
                        detailAlbumArtist = artist
                    }
                )
            }
        }
        artworkViewer?.let { (path, title) ->
            ArtworkViewerOverlay(path, title, onDismiss = { artworkViewer = null })
        }
    }
}

@Composable
private fun PlayerPane(
    onShowQueue: () -> Unit,
    onCollapse: () -> Unit,
    searchPull: PullToSearchState,
    onOpenArtwork: (String, String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAlbum: (String, String) -> Unit
) {
    val app = App.get()
    val np by app.player.nowPlaying.collectAsState()
    val position by app.player.positionMs.collectAsState()
    val repeatMode by app.player.repeatMode.collectAsState()
    val shuffle by app.player.shuffle.collectAsState()
    val queueState by app.queue.state.collectAsState()
    val scope = rememberCoroutineScope()
    var seekDrag by remember { mutableStateOf<Float?>(null) }
    var menuOpen by remember { mutableStateOf(false) }
    var addToPlaylist by remember { mutableStateOf(false) }
    val context = LocalContext.current

    // Ask agent: voice-first from the song menu. The captured context
    // is the song the menu was opened for; the send delivers the
    // message with that song attached.
    var agentCapture by remember { mutableStateOf<AgentCapture?>(null) }
    var showAgentComposer by remember { mutableStateOf(false) }
    var agentInitialError by remember { mutableStateOf<String?>(null) }
    val ask = remember {
        AskAgentController(
            scope,
            recorderFactory = { AgentVoiceRecorder(context) },
            send = { payload ->
                com.connor.music_player.data.sendToAgent(
                    app.settings.agentUrl.value,
                    app.settings.agentToken.value,
                    payload,
                )
            },
        )
    }
    DisposableEffect(Unit) {
        onDispose { ask.dispose() }
    }
    androidx.compose.runtime.SideEffect {
        ask.onDone = { }
        ask.onComposer = { captured, err ->
            agentCapture = captured
            agentInitialError = err
            showAgentComposer = true
        }
    }
    // RECORD_AUDIO gate for the voice-first tap: request on the tap,
    // start recording on grant; a denial falls back to the text
    // composer with the raw permission error shown.
    val askPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val captured = ask.pendingCapture
        ask.pendingCapture = null
        if (captured == null) return@rememberLauncherForActivityResult
        if (granted) {
            ask.start(captured)
        } else {
            agentCapture = captured
            agentInitialError = "android.permission.RECORD_AUDIO: permission denied"
            showAgentComposer = true
        }
    }

    fun startAsk(captured: AgentCapture) {
        val granted = ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.RECORD_AUDIO
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (granted) {
            ask.start(captured)
        } else {
            ask.pendingCapture = captured
            askPermission.launch(android.Manifest.permission.RECORD_AUDIO)
        }
    }

    // Per-track Replay gain adjustment (the song menu's slider).
    var showGainAdjust by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .titlePullToSearch(searchPull)
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = onCollapse) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Close player")
            }
            Text(
                queueState.context?.label ?: "",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Box {
                IconButton(onClick = onShowQueue) {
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
                            .padding(top = 1.dp, end = 2.dp)
                    )
                }
            }
            // Top-bar overflow (option 1, approved 2026-12-07): three
            // vertical dots at the top right, next to the queue icon.
            // "Add to playlist" opens the existing playlist picker for
            // the current song; "Ask agent" sends a message about it;
            // "Replay gain" sets that track's own gain adjustment.
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Now Playing options"
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Add to playlist") },
                        onClick = { menuOpen = false; addToPlaylist = true }
                    )
                    val current = np
                    if (current != null) {
                        DropdownMenuItem(
                            text = { Text("Ask agent") },
                            onClick = {
                                menuOpen = false
                                startAsk(
                                    AgentCapture(
                                        trackPath = current.relPath,
                                        trackTitle = current.title,
                                        trackArtist = current.artist,
                                        trackAlbum = current.album,
                                    )
                                )
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Replay gain") },
                            onClick = { menuOpen = false; showGainAdjust = true }
                        )
                    }
                }
            }
        }

        val now = np
        if (now == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Nothing playing", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }

        if (addToPlaylist) {
            // Reuse the existing add-to-playlist sheet (the library
            // track-row flow): same picker, same "New playlist" row,
            // same most-recently-edited-first ordering. The sheet
            // only needs the track; resolve it from the library
            // index by relPath, falling back to the now-playing
            // fields if the index has not caught up.
            val track = app.library.track(now.relPath)
                ?: com.connor.music_player.data.Track(
                    relPath = now.relPath,
                    title = now.title,
                    artist = now.artist,
                    album = now.album,
                    albumArtist = now.albumArtist,
                    durationMs = now.durationMs,
                    artworkPath = now.artworkPath
                )
            AddToPlaylistSheet(
                track = track,
                onDismiss = { addToPlaylist = false }
            )
        }

        if (ask.phase != AskAgentPhase.IDLE) {
            AskAgentRecordingSheet(ask)
        }
        if (showAgentComposer) {
            AgentComposer(
                capture = agentCapture ?: AgentCapture(
                    trackPath = now.relPath,
                    trackTitle = now.title,
                    trackArtist = now.artist,
                    trackAlbum = now.album,
                ),
                initialError = agentInitialError,
                onDismiss = {
                    showAgentComposer = false
                    agentInitialError = null
                },
                send = { payload ->
                    com.connor.music_player.data.sendToAgent(
                        app.settings.agentUrl.value,
                        app.settings.agentToken.value,
                        payload,
                    )
                },
            )
        }
        if (showGainAdjust) {
            GainAdjustDialog(
                relPath = now.relPath,
                title = now.title,
                onDismiss = { showGainAdjust = false }
            )
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sideBySide = maxWidth >= 480.dp && maxHeight <= 760.dp
            if (sideBySide) {
                Row(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    ArtworkPane(
                        now.artworkPath,
                        now.title,
                        Modifier.weight(1f).fillMaxHeight(),
                        playing = now.isPlaying,
                        onPlayPause = { app.player.togglePlayPause() },
                        onLongPress = {
                            now.artworkPath?.let { onOpenArtwork(it, now.title) }
                        }
                    )
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(start = 16.dp),
                        verticalArrangement = Arrangement.Center
                    ) {
                        TrackTitles(
                            now.title, now.artist, now.album, now.albumArtist,
                            onOpenArtist, onOpenAlbum
                        )
                        SeekBar(
                            positionMs = position,
                            durationMs = now.durationMs,
                            seekDrag = seekDrag,
                            onDragChange = { seekDrag = it },
                            onSeek = { app.player.seekTo(it) }
                        )
                        TransportRow(
                            isPlaying = now.isPlaying,
                            repeatMode = repeatMode,
                            shuffle = shuffle,
                            onToggle = { app.player.togglePlayPause() },
                            onNext = { app.player.next() },
                            onPrevious = { app.player.previous() },
                            onCycleRepeat = { app.player.cycleRepeatMode() },
                            onToggleShuffle = { app.player.setShuffle(!shuffle) }
                        )
                        Spacer(Modifier.height(12.dp))
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    // The artwork pane is the flexible element: any space
                    // pressure lands here, never on the controls.
                    ArtworkPane(
                        now.artworkPath,
                        now.title,
                        Modifier.weight(1f).fillMaxWidth(),
                        playing = now.isPlaying,
                        onPlayPause = { app.player.togglePlayPause() },
                        onLongPress = {
                            now.artworkPath?.let { onOpenArtwork(it, now.title) }
                        }
                    )
                    TrackTitles(
                        now.title, now.artist, now.album, now.albumArtist,
                        onOpenArtist, onOpenAlbum
                    )
                    SeekBar(
                        positionMs = position,
                        durationMs = now.durationMs,
                        seekDrag = seekDrag,
                        onDragChange = { seekDrag = it },
                        onSeek = { app.player.seekTo(it) }
                    )
                    TransportRow(
                        isPlaying = now.isPlaying,
                        repeatMode = repeatMode,
                        shuffle = shuffle,
                        onToggle = { app.player.togglePlayPause() },
                        onNext = { app.player.next() },
                        onPrevious = { app.player.previous() },
                        onCycleRepeat = { app.player.cycleRepeatMode() },
                        onToggleShuffle = { app.player.setShuffle(!shuffle) }
                    )
                    // Bottom breathing room under the transport row
                    // (PROVISIONAL, v11: 12->24dp, pending Connor's
                    // sign-off on a screenshot - the row sat too close
                    // to the screen's bottom edge). The side-by-side
                    // pane keeps 12dp; its controls are centered, not
                    // at the edge.
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

/** Longest press that still counts as a two-finger tap (not a hold). */
private const val TWO_FINGER_TAP_MAX_MS = 500L

/**
 * A two-finger tap on the album art toggles play/pause: at least two
 * pointers went down together, none travelled past touch slop (a swipe
 * or drag is not a tap), the press was short, and every finger landed
 * inside the art's centered square. Pure so the rule is unit-testable.
 * Mirrors the podcasts player's isTwoFingerTap.
 */
internal fun isTwoFingerTap(
    maxPointers: Int,
    movedBeyondSlop: Boolean,
    durationMs: Long,
    allInBand: Boolean
): Boolean =
    maxPointers >= 2 && !movedBeyondSlop &&
        durationMs in 0..TWO_FINGER_TAP_MAX_MS && allInBand

/**
 * The song menu's Replay gain slider: a per-track adjustment in dB,
 * saved in the track's catalog entry and applied every time the track
 * plays. One dB steps from the -50 dB floor to the +50 dB ceiling;
 * saving applies the change to the current playback at once.
 */
@Composable
private fun GainAdjustDialog(
    relPath: String,
    title: String,
    onDismiss: () -> Unit
) {
    val app = App.get()
    val stored = remember(relPath) { app.library.track(relPath)?.gainAdjustDb ?: 0f }
    var value by remember(relPath) { mutableFloatStateOf(stored) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Replay gain") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "%+.0f dB".format(value),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(top = 12.dp, bottom = 4.dp)
                )
                Slider(
                    value = value,
                    onValueChange = { value = it.roundToInt().toFloat() },
                    valueRange = ReplayGain.ADJUST_MIN_DB..ReplayGain.ADJUST_MAX_DB,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.fillMaxWidth()) {
                    Text("-50", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text("0", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.weight(1f))
                    Text("+50", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                app.library.setGainAdjust(relPath, value)
                app.player.updateReplayGain()
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    value = 0f
                    app.library.setGainAdjust(relPath, 0f)
                    app.player.updateReplayGain()
                    onDismiss()
                }) { Text("Reset to 0") }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

/**
 * The player-page album art pane. The gestures hang on the pane
 * itself, not on the artwork, so they work the same when the track
 * has no artwork and the pane shows the placeholder tile:
 * double-tap toggles play/pause with the podcasts player's play/pause
 * burst, a dark circle pops from the center while a pause/play glyph
 * morphs inside it (the shared avd_pause_to_play animated vector).
 * Two-finger tap toggles play/pause with the cover pulse used by the
 * audiobooks and podcasts players, the whole cover presses in to 92%
 * and springs back, with no burst. Long-press opens the zoomable
 * artwork viewer (the call sites no-op it when there is no artwork).
 * A lone tap is a no-op; detectTapGestures
 * disambiguates double-tap and long-press, and the two-finger detector
 * only fires once every finger has lifted with at least two pointers
 * seen, so it never fires on the first finger alone and never delays
 * or swallows a single-finger gesture.
 */
@OptIn(ExperimentalAnimationGraphicsApi::class)
@Composable
internal fun ArtworkPane(
    artworkPath: String?,
    title: String,
    modifier: Modifier,
    playing: Boolean,
    onPlayPause: () -> Unit,
    onLongPress: () -> Unit
) {
    // The play/pause burst, mirrored from the podcasts player's
    // CoverWithPlayPauseBurst (same sizes, colors, specs, glyph AVD):
    // burstKey fires the animation, burstShowsPause remembers whether
    // the tap PAUSED (pre-toggle playing state). pointerInput is keyed
    // on `playing` for the same reason podcasts keys it: the
    // onDoubleTap closure must see the current state to pick the glyph
    // direction.
    var burstKey by remember { mutableIntStateOf(0) }
    var burstShowsPause by remember { mutableStateOf(false) }
    var coverPulseKey by remember { mutableIntStateOf(0) }
    // Double-tap trigger: remembers whether the tap PAUSED (pre-toggle
    // playing state) so the glyph morphs the right way, fires the
    // burst, then toggles.
    val firePlayPauseBurst: () -> Unit = {
        burstShowsPause = playing
        burstKey += 1
        onPlayPause()
    }
    // Two-finger tap trigger: fires the cover pulse, then toggles.
    // It must not fire the burst.
    val firePlayPausePulse: () -> Unit = {
        coverPulseKey += 1
        onPlayPause()
    }
    val overlayAlpha = remember { Animatable(0f) }
    val overlayScale = remember { Animatable(0.75f) }
    val coverScale = remember { Animatable(1f) }
    val pulseKeyState = rememberUpdatedState(coverPulseKey)

    // Test hook: log the cover scale while a pulse runs so e2e can assert
    // it dips below 1f and returns to 1f (scenario 12-two-finger-tap-toggle).
    LaunchedEffect(Unit) {
        snapshotFlow { coverScale.value }.collect { v ->
            if (pulseKeyState.value > 0) {
                android.util.Log.d("CoverPulse", "scale=$v")
            }
        }
    }

    LaunchedEffect(coverPulseKey) {
        if (coverPulseKey == 0) return@LaunchedEffect
        coverScale.snapTo(1f)
        val pressed = coverScale.animateTo(
            targetValue = 0.92f,
            animationSpec = tween(durationMillis = 80, easing = FastOutSlowInEasing)
        )
        if (pressed.endReason != AnimationEndReason.Finished) {
            coverScale.snapTo(1f)
            return@LaunchedEffect
        }
        val released = coverScale.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium
            )
        )
        if (released.endReason != AnimationEndReason.Finished) {
            coverScale.snapTo(1f)
        }
    }

    LaunchedEffect(burstKey) {
        if (burstKey == 0) return@LaunchedEffect
        overlayAlpha.snapTo(0.95f)
        overlayScale.snapTo(0.72f)
        coroutineScope {
            val scaleAnim = launch {
                overlayScale.animateTo(
                    targetValue = 1.18f,
                    animationSpec = tween(durationMillis = 450, easing = FastOutSlowInEasing)
                )
            }
            val fadeAnim = launch {
                overlayAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(
                        durationMillis = 400,
                        delayMillis = 140,
                        easing = FastOutLinearInEasing
                    )
                )
            }
            scaleAnim.join()
            fadeAnim.join()
        }
    }

    Box(
        modifier = modifier
            .clipToBounds()
            .graphicsLayer {
                scaleX = coverScale.value
                scaleY = coverScale.value
            }
            // Names the node for uiautomator/accessibility; the
            // long-press opens the zoomable artwork viewer, the
            // double-tap fires the play/pause burst above. Attached
            // unconditionally: with no artwork the pane still takes
            // both play/pause gestures (the long-press callback
            // no-ops at the call sites, which guard on artworkPath).
            .semantics { contentDescription = "Album art" }
            // Two-finger tap detector (podcasts pattern),
            // in the Initial pass so that once a second
            // finger is down its changes are consumed before
            // the tap detector below can read the gesture as
            // a double-tap or a long-press. Single-finger
            // gestures are never consumed and never acted on
            // here: the detector only fires after every
            // finger has lifted, with at least two pointers
            // seen, so it cannot fire on the first finger
            // alone of a two-finger touch.
            .pointerInput(playing) {
                awaitEachGesture {
                    var event = awaitPointerEvent(PointerEventPass.Initial)
                    while (event.changes.none { it.changedToDown() }) {
                        event = awaitPointerEvent(PointerEventPass.Initial)
                    }
                    val slop = viewConfiguration.touchSlop
                    val origins = mutableMapOf<PointerId, Offset>()
                    var maxPointers = 0
                    var moved = false
                    var startMs = Long.MAX_VALUE
                    var endMs = 0L
                    fun consider(e: androidx.compose.ui.input.pointer.PointerEvent) {
                        maxPointers = maxOf(
                            maxPointers,
                            e.changes.count { it.pressed }
                        )
                        for (c in e.changes) {
                            startMs = minOf(startMs, c.uptimeMillis)
                            endMs = maxOf(endMs, c.uptimeMillis)
                            val origin = origins.getOrPut(c.id) { c.position }
                            if ((c.position - origin).getDistance() > slop) {
                                moved = true
                            }
                            if (maxPointers >= 2) c.consume()
                        }
                    }
                    consider(event)
                    while (event.changes.any { it.pressed }) {
                        event = awaitPointerEvent(PointerEventPass.Initial)
                        consider(event)
                    }
                    // The art is the centered square of
                    // side min(w, h) inside this pane (see
                    // the TrackArtwork sizing below); every
                    // finger must have landed on it.
                    val side = minOf(size.width, size.height).toFloat()
                    val left = (size.width - side) / 2f - slop
                    val right = (size.width + side) / 2f + slop
                    val top = (size.height - side) / 2f - slop
                    val bottom = (size.height + side) / 2f + slop
                    val allInBand = origins.values.all {
                        it.x in left..right && it.y in top..bottom
                    }
                    if (isTwoFingerTap(
                            maxPointers, moved, endMs - startMs, allInBand
                        )
                    ) {
                        firePlayPausePulse()
                    }
                }
            }
            .pointerInput(playing) {
                detectTapGestures(
                    onDoubleTap = { firePlayPauseBurst() },
                    onLongPress = { onLongPress() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        BoxWithConstraints {
            val size = if (maxWidth < maxHeight) maxWidth else maxHeight
            if (size >= 48.dp) {
                TrackArtwork(
                    artworkPath = artworkPath,
                    title = title,
                    cornerRadius = 12.dp,
                    modifier = Modifier.size(size)
                )
            }
        }
        // The burst circle + morphing glyph. The pane centers the art, so
        // the pane center is the art center; 88dp circle / 44dp glyph /
        // 60% black - podcasts' exact values. Alpha 0 until a double-tap.
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(88.dp)
                .graphicsLayer {
                    alpha = overlayAlpha.value
                    scaleX = overlayScale.value
                    scaleY = overlayScale.value
                }
                .background(Color(0x99000000), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                modifier = Modifier.size(44.dp),
                painter = rememberAnimatedVectorPainter(
                    animatedImageVector = AnimatedImageVector.animatedVectorResource(
                        id = R.drawable.avd_pause_to_play
                    ),
                    atEnd = !burstShowsPause
                ),
                contentDescription = null,
                tint = Color.White
            )
        }
    }
}

@Composable
private fun TrackTitles(
    title: String,
    artist: String,
    album: String,
    albumArtist: String,
    onOpenArtist: (String) -> Unit,
    onOpenAlbum: (String, String) -> Unit
) {
    // The artist string ("A feat. B" stays one string) and the album
    // name are inline links: primary color, tap opens the existing
    // detail pages. The artist link targets the track's albumArtist
    // (what the Artists tab groups by), falling back to the artist
    // field when the tag is missing.
    val artistTarget = albumArtist.ifBlank { artist }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Text(
            title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleLarge
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (artistTarget.isNotBlank()) {
                LinkText(
                    artist,
                    "Artist link",
                    Modifier.weight(1f, fill = false)
                ) { onOpenArtist(artistTarget) }
            } else {
                Text(
                    artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
            if (album.isNotBlank()) {
                Text(
                    " • ",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinkText(
                    album,
                    "Album link",
                    Modifier.weight(1f, fill = false)
                ) { onOpenAlbum(artistTarget, album) }
            }
        }
    }
}

@Composable
private fun LinkText(
    text: String,
    desc: String,
    modifier: Modifier = Modifier,
    onTap: () -> Unit
) {
    Text(
        text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .clickable(onClick = onTap)
            // Names the node for uiautomator/accessibility; the text
            // stays in the desc so screen readers still read the name.
            .semantics { contentDescription = "$desc: $text" }
    )
}

@Composable
private fun SeekBar(
    positionMs: Long,
    durationMs: Long,
    seekDrag: Float?,
    onDragChange: (Float?) -> Unit,
    onSeek: (Long) -> Unit
) {
    val fraction = if (durationMs > 0) {
        seekDrag ?: (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
    } else {
        0f
    }
    Column(Modifier.fillMaxWidth()) {
        Slider(
            value = fraction,
            onValueChange = { onDragChange(it) },
            onValueChangeFinished = {
                seekDrag?.let { onSeek((it * durationMs).toLong()) }
                onDragChange(null)
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(Modifier.fillMaxWidth()) {
            Text(
                formatDuration(if (seekDrag != null) (seekDrag * durationMs).toLong() else positionMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            Text(
                formatDuration(durationMs),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun TransportRow(
    isPlaying: Boolean,
    repeatMode: Int,
    shuffle: Boolean,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleShuffle: () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        IconButton(onClick = onToggleShuffle) {
            Icon(
                Icons.Filled.Shuffle,
                contentDescription = if (shuffle) "Shuffle on" else "Shuffle off",
                tint = if (shuffle) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        IconButton(onClick = onPrevious, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Filled.SkipPrevious, contentDescription = "Previous track",
                modifier = Modifier.size(36.dp))
        }
        FilledIconButton(
            onClick = onToggle,
            modifier = Modifier.size(76.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary
            )
        ) {
            Icon(
                if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
                modifier = Modifier.size(40.dp)
            )
        }
        IconButton(onClick = onNext, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Filled.SkipNext, contentDescription = "Next track",
                modifier = Modifier.size(36.dp))
        }
        IconButton(onClick = onCycleRepeat) {
            when (repeatMode) {
                Player.REPEAT_MODE_ONE -> Icon(
                    Icons.Filled.RepeatOne, contentDescription = "Repeat one",
                    tint = MaterialTheme.colorScheme.primary
                )
                Player.REPEAT_MODE_ALL -> Icon(
                    Icons.Filled.Repeat, contentDescription = "Repeat queue",
                    tint = MaterialTheme.colorScheme.primary
                )
                else -> Icon(
                    Icons.Filled.Repeat, contentDescription = "Repeat off",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueuePane(onShowPlayer: () -> Unit, onCollapse: () -> Unit) {
    val app = App.get()
    val queueState by app.queue.state.collectAsState()
    val np by app.player.nowPlaying.collectAsState()
    val listState = rememberLazyListState()
    val reorder = rememberReorderState(listState) { from, to -> app.player.queueMove(from, to) }

    Column(Modifier.fillMaxSize()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp, vertical = 4.dp)
        ) {
            IconButton(onClick = onCollapse) {
                Icon(Icons.Filled.KeyboardArrowDown, contentDescription = "Close player")
            }
            Column(Modifier.weight(1f)) {
                Text("Up Next", style = MaterialTheme.typography.titleMedium)
                queueState.context?.label?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            androidx.compose.material3.TextButton(onClick = { app.player.queueClear() }) {
                Text("Clear")
            }
            IconButton(onClick = onShowPlayer) {
                Icon(Icons.Filled.PlayArrow, contentDescription = "Back to player")
            }
        }
        if (queueState.items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("The queue is empty", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Column
        }
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
            itemsIndexed(queueState.items, key = { index, id -> "$index:$id" }) { index, id ->
                val track = app.library.track(id)
                val isCurrent = index == queueState.currentIndex
                val dismissState = rememberSwipeToDismissBoxState(
                    confirmValueChange = { value ->
                        if (value != SwipeToDismissBoxValue.Settled) {
                            app.player.queueRemoveAt(index)
                            true
                        } else {
                            false
                        }
                    }
                )
                SwipeToDismissBox(
                    state = dismissState,
                    backgroundContent = {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.errorContainer)
                        )
                    },
                    modifier = reorder.itemModifier(index)
                ) {
                    Surface(color = MaterialTheme.colorScheme.background) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isCurrent) {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    } else {
                                        MaterialTheme.colorScheme.background
                                    }
                                )
                                .padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                Icons.Filled.DragHandle,
                                contentDescription = "Reorder",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = reorder.handleModifier(index).padding(4.dp)
                            )
                            TrackArtwork(
                                artworkPath = track?.artworkPath,
                                title = track?.title ?: id,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clickable {
                                        app.player.playIndex(index)
                                    }
                            )
                            Column(
                                Modifier
                                    .weight(1f)
                                    .padding(horizontal = 10.dp)
                                    .clickable {
                                        app.player.playIndex(index)
                                    }
                            ) {
                                Text(
                                    track?.title ?: id.substringAfterLast('/'),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isCurrent) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
                                    }
                                )
                                Text(
                                    track?.artist ?: "",
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isCurrent && np?.isPlaying == true) {
                                Icon(
                                    Icons.Filled.Pause,
                                    contentDescription = "Now playing",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(end = 8.dp)
                                )
                            }
                            QueueItemMenu(
                                onPlayNext = {
                                    // Move (or insert) right after current.
                                    if (index != queueState.currentIndex) {
                                        app.player.queueMove(
                                            index,
                                            (queueState.currentIndex + 1).coerceAtMost(queueState.items.size - 1)
                                        )
                                    }
                                },
                                onPlayLast = {
                                    app.player.queueMove(index, queueState.items.size - 1)
                                },
                                onRemove = { app.player.queueRemoveAt(index) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueItemMenu(
    onPlayNext: () -> Unit,
    onPlayLast: () -> Unit,
    onRemove: () -> Unit
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Queue item options")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Play next") },
                onClick = { open = false; onPlayNext() }
            )
            DropdownMenuItem(
                text = { Text("Play last") },
                onClick = { open = false; onPlayLast() }
            )
            DropdownMenuItem(
                text = { Text("Remove from queue") },
                onClick = { open = false; onRemove() }
            )
        }
    }
}
