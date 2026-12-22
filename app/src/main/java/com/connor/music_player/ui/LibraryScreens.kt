package com.connor.music_player.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.music_player.App
import com.connor.music_player.data.Playlist
import com.connor.music_player.data.playlistPickerOrder
import com.connor.music_player.data.QueueContext
import com.connor.music_player.data.QueueContextType
import com.connor.music_player.data.Track
import com.connor.music_player.data.DownloadStore
import com.connor.music_player.data.TrackBadge
import com.connor.music_player.data.playQueueForTap
import kotlinx.coroutines.launch

/** Shared track row: artwork, title over artist, duration, and the
 *  overflow menu (Play next / Play last / Add to playlist /
 *  Delete from library). */
@Composable
fun TrackRow(
    track: Track,
    subtitle: String? = null,
    isCurrent: Boolean = false,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val app = App.get()
    var addToPlaylist by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val pendingDeletes by app.library.pendingDeletes.collectAsState()
    val deletePending = pendingDeletes.any { it.relPath == track.relPath }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onTap)
            .padding(horizontal = 16.dp, vertical = 6.dp)
    ) {
        TrackArtwork(track.artworkPath, track.title, Modifier.size(48.dp))
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(
                track.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
                color = if (isCurrent) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface
            )
            Text(
                subtitle ?: "${track.artist} • ${track.album}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val downloadRecords by app.downloadQueue.records.collectAsState()
        val downloading = remember(downloadRecords) {
            downloadRecords.filter {
                it.status == com.connor.music_player.data.DownloadStatus.QUEUED ||
                    it.status == com.connor.music_player.data.DownloadStatus.DOWNLOADING
            }.map { it.relPath }.toSet()
        }
        val badge = remember(track.relPath, downloading) {
            DownloadStore(app).badge(track.relPath, downloading)
        }
        if (com.connor.music_player.data.downloadedMarkerVisible(badge, app.settings.downloadEverything)) {
            Icon(
                Icons.Filled.ArrowDownward,
                contentDescription = "Downloaded",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 4.dp).size(16.dp)
            )
        } else if (badge == TrackBadge.CACHED || badge == TrackBadge.DOWNLOADING) {
            Text(
                if (badge == TrackBadge.CACHED) "Cached" else "Downloading",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(end = 4.dp)
            )
        }
        Text(
            formatDuration(track.durationMs),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TrackMenu(
            onPlayNext = { app.player.queuePlayNext(track.relPath) },
            onPlayLast = { app.player.queuePlayLast(track.relPath) },
            onAddToPlaylist = { addToPlaylist = true },
            // A track whose deletion is already in flight offers no
            // second Delete: one track, one request.
            onDelete = if (deletePending) null else ({ confirmDelete = true })
        )
    }
    if (addToPlaylist) {
        AddToPlaylistSheet(
            track = track,
            onDismiss = { addToPlaylist = false }
        )
    }
    if (confirmDelete) {
        DeleteTrackDialog(
            track = track,
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                app.requestLibraryDelete(track)
            }
        )
    }
}

/** Delete-from-library confirmation: names the song, says what
 *  happens (out of the library and every playlist), and that the
 *  archive copy is kept. */
@Composable
fun DeleteTrackDialog(
    track: Track,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete from library") },
        text = {
            Text(
                "\"${track.title}\" by ${track.artist} will be deleted " +
                    "from your music library and removed from all " +
                    "playlists. The archive copy is kept."
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
fun TrackMenu(
    onPlayNext: () -> Unit,
    onPlayLast: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDelete: (() -> Unit)? = null
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(Icons.Filled.MoreVert, contentDescription = "Track options")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Play next") },
                onClick = { open = false; onPlayNext() })
            DropdownMenuItem(text = { Text("Play last") },
                onClick = { open = false; onPlayLast() })
            DropdownMenuItem(text = { Text("Add to playlist") },
                onClick = { open = false; onAddToPlaylist() })
            if (onDelete != null) {
                DropdownMenuItem(text = { Text("Delete from library") },
                    onClick = { open = false; onDelete() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddToPlaylistSheet(track: Track, onDismiss: () -> Unit) {
    val app = App.get()
    val playlists by app.playlists.playlists.collectAsState()
    var creating by remember { mutableStateOf(false) }
    // skipPartiallyExpanded: never park at the half-height anchor; the
    // sheet opens at its full content height in one tap.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(
                "Add to playlist",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            // The playlist list is the one scrolling part: it shrinks to the
            // sheet's available height (weight, fill = false) so the fixed
            // "New playlist" row below it is always fully on screen, no
            // matter how many playlists exist. A plain Column here pushed
            // that row below the sheet fold (see 01-library.sh).
            // The dynamic Recently Added playlist is not an edit
            // target: it never appears as an add destination. The
            // rest are most recently edited first (playlistPickerOrder):
            // Connor adds several songs to the same playlist in a row,
            // and every edit bumps updatedAt, so the playlist he just
            // used leads the list next time the sheet opens.
            val live = playlistPickerOrder(
                playlists.filter { !it.deleted && !com.connor.music_player.data.RecentlyAdded.isDynamic(it) }
            )
            LazyColumn(Modifier.weight(1f, fill = false)) {
                items(live, key = { it.id }) { playlist ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                app.playlists.addTrack(playlist.id, track.relPath)
                                onDismiss()
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                    ) {
                        Text(playlist.name, Modifier.weight(1f))
                        Text(
                            "${playlist.trackIds.size} tracks",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { creating = true }
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Text("New playlist", Modifier.padding(start = 8.dp))
            }
        }
    }
    if (creating) {
        PlaylistNameDialog(
            title = "New playlist",
            initial = "",
            onDismiss = { creating = false },
            onConfirm = { name ->
                val p = app.playlists.create(name)
                app.playlists.addTrack(p.id, track.relPath)
                creating = false
                onDismiss()
            }
        )
    }
}

@Composable
fun PlaylistNameDialog(
    title: String,
    initial: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Playlist name") },
                singleLine = true
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

// ---------------------------------------------------------------------------
// Tabs
// ---------------------------------------------------------------------------

@Composable
fun PlaylistsTab(
    pullState: PullToSearchState,
    onOpenPlaylist: (Playlist) -> Unit,
    modifier: Modifier = Modifier
) {
    val app = App.get()
    val playlists by app.playlists.playlists.collectAsState()
    val loaded by app.playlists.loaded.collectAsState()
    var creating by remember { mutableStateOf(false) }
    // Recently Added pinned at the top, then the stored playlists.
    val live = playlists.filter { !it.deleted }
        .sortedByDescending { com.connor.music_player.data.RecentlyAdded.isDynamic(it) }

    Box(modifier.fillMaxSize()) {
        when {
            live.isNotEmpty() -> {
                LazyColumn(Modifier.fillMaxSize().pullToSearch(pullState)) {
                    items(live, key = { it.id }) { playlist ->
                        PlaylistRow(playlist, onOpen = { onOpenPlaylist(playlist) })
                    }
                }
            }
            // Only a COMPLETED first load may show the empty state: before
            // that an empty list means the snapshot or the sync may still
            // deliver playlists (cold start), and saying "No playlists
            // yet" would flash a lie for the roundtrip's duration.
            loaded -> EmptyNote("No playlists yet. Create one, or add a track to a new playlist from its menu.")
            else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        FloatingActionButton(
            onClick = { creating = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
        ) {
            Icon(Icons.Filled.Add, contentDescription = "New playlist")
        }
    }
    if (creating) {
        PlaylistNameDialog(
            title = "New playlist",
            initial = "",
            onDismiss = { creating = false },
            onConfirm = { name ->
                val p = app.playlists.create(name)
                creating = false
                onOpenPlaylist(p)
            }
        )
    }
}

@Composable
private fun PlaylistRow(playlist: Playlist, onOpen: () -> Unit) {
    val app = App.get()
    var menuOpen by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val firstTrack = playlist.trackIds.firstOrNull()?.let { app.library.track(it) }
    val totalMs = playlist.trackIds.sumOf { app.library.track(it)?.durationMs ?: 0 }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        TrackArtwork(firstTrack?.artworkPath, playlist.name, Modifier.size(52.dp))
        Column(
            Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(
                playlist.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge
            )
            Text(
                "${playlist.trackIds.size} tracks • ${formatDuration(totalMs)}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(Icons.Filled.MoreVert, contentDescription = "Playlist options")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Play") }, onClick = {
                    menuOpen = false
                    val ids = playlist.trackIds.filter { app.library.track(it) != null }
                    if (ids.isNotEmpty()) {
                        app.player.playQueue(
                            ids, 0,
                            QueueContext(QueueContextType.PLAYLIST, playlist.name, playlist.id)
                        )
                    }
                })
                // Editing actions are hidden for the dynamic playlist.
                if (!com.connor.music_player.data.RecentlyAdded.isDynamic(playlist)) {
                    DropdownMenuItem(text = { Text("Rename") },
                        onClick = { menuOpen = false; renaming = true })
                    DropdownMenuItem(text = { Text("Delete") },
                        onClick = { menuOpen = false; deleting = true })
                }
            }
        }
    }
    if (renaming) {
        PlaylistNameDialog(
            title = "Rename playlist",
            initial = playlist.name,
            onDismiss = { renaming = false },
            onConfirm = { name -> app.playlists.rename(playlist.id, name); renaming = false }
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text("Delete playlist") },
            text = { Text("Delete \"${playlist.name}\"? This syncs to your other devices.") },
            confirmButton = {
                TextButton(onClick = {
                    app.playlists.delete(playlist.id)
                    deleting = false
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleting = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun TracksTab(pullState: PullToSearchState, modifier: Modifier = Modifier) {
    val app = App.get()
    val tracks by app.library.tracks.collectAsState()
    val np by app.player.nowPlaying.collectAsState()
    if (tracks.isEmpty()) {
        EmptyNote("No tracks in the catalog yet. Sync your music server from Settings.")
        return
    }
    var downloadedOnly by remember { mutableStateOf(false) }
    val shown = if (downloadedOnly) {
        val store = DownloadStore(app)
        tracks.filter { store.badge(it.relPath, emptySet()) == TrackBadge.DOWNLOADED }
    } else tracks
    Column(modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text("Downloaded only", Modifier.weight(1f))
            androidx.compose.material3.Switch(checked = downloadedOnly,
                onCheckedChange = { downloadedOnly = it })
        }
        LazyColumn(Modifier.fillMaxSize().pullToSearch(pullState)) {
        items(shown, key = { it.relPath }) { track ->
            TrackRow(
                track = track,
                isCurrent = np?.relPath == track.relPath,
                onTap = {
                    val ids = shown.map { it.relPath }
                    app.player.playQueue(
                        ids, ids.indexOf(track.relPath),
                        QueueContext(QueueContextType.ALL_TRACKS, "All tracks")
                    )
                }
            )
        }
        }
    }
}

@Composable
fun AlbumsTab(
    pullState: PullToSearchState,
    onOpenAlbum: (artist: String, album: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val app = App.get()
    val tracks by app.library.tracks.collectAsState()
    val albums = remember(tracks) { app.library.albums() }
    if (albums.isEmpty()) {
        EmptyNote("No albums in the catalog yet. Sync your music server from Settings.")
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        contentPadding = PaddingValues(8.dp),
        modifier = modifier.fillMaxSize().pullToSearch(pullState)
    ) {
        items(albums, key = { it.artist + "|" + it.name }) { album ->
            Column(
                Modifier
                    .padding(6.dp)
                    .clickable { onOpenAlbum(album.artist, album.name) }
            ) {
                TrackArtwork(
                    album.artworkPath, album.name,
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f),
                    cornerRadius = 10.dp
                )
                Text(
                    album.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = 6.dp)
                )
                Text(
                    album.artist,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun ArtistsTab(
    pullState: PullToSearchState,
    onOpenArtist: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val app = App.get()
    val tracks by app.library.tracks.collectAsState()
    val artists = remember(tracks) { app.library.artists() }
    if (artists.isEmpty()) {
        EmptyNote("No artists in the catalog yet. Sync your music server from Settings.")
        return
    }
    LazyColumn(modifier.fillMaxSize().pullToSearch(pullState)) {
        items(artists, key = { it.first }) { (artist, artistTracks) ->
            val albumCount = artistTracks.map { it.album }.distinct().size
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenArtist(artist) }
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                TrackArtwork(
                    artistTracks.firstOrNull { it.artworkPath != null }?.artworkPath,
                    artist, Modifier.size(48.dp)
                )
                Column(Modifier.padding(start = 12.dp)) {
                    Text(artist, style = MaterialTheme.typography.bodyLarge, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                    Text(
                        "$albumCount ${if (albumCount == 1) "album" else "albums"} • ${artistTracks.size} tracks",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
fun EmptyNote(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------------------
// Detail screens
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    playlistId: String,
    pullState: PullToSearchState,
    onBack: () -> Unit
) {
    val app = App.get()
    val playlists by app.playlists.playlists.collectAsState()
    val playlist = playlists.firstOrNull { it.id == playlistId }
    // Subscribe to the library index, like the Albums and Artists
    // screens: rows resolve their tracks from it, and it loads in
    // the background after a cold start. Without this subscription
    // the screen composed from the instantly loaded playlist
    // snapshot never recomposed when the index landed, so every row
    // stayed on the non-clickable file-name fallback (the Recently
    // Added dead-rows bug).
    val libraryTracks by app.library.tracks.collectAsState()
    val trackById = remember(libraryTracks) { libraryTracks.associateBy { it.relPath } }
    var addSearchOpen by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(playlist?.name ?: "Playlist", maxLines = 1,
                    overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    // No Add tracks for the dynamic playlist.
                    if (playlist == null || !com.connor.music_player.data.RecentlyAdded.isDynamic(playlist)) {
                        IconButton(onClick = { addSearchOpen = true }) {
                            Icon(Icons.Filled.Add, contentDescription = "Add tracks")
                        }
                    }
                },
                modifier = Modifier.titlePullToSearch(pullState)
            )
        }
    ) { padding ->
        if (playlist == null || playlist.deleted) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("This playlist is gone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }
        val listState = rememberLazyListState()
        val reorder = rememberReorderState(listState) { from, to ->
            app.playlists.moveTrack(playlist.id, from, to)
        }
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Button(onClick = {
                    val ids = playlist.trackIds.filter { it in trackById }
                    if (ids.isNotEmpty()) {
                        app.player.playQueue(
                            ids, 0,
                            QueueContext(QueueContextType.PLAYLIST, playlist.name, playlist.id)
                        )
                    }
                }) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                    Text("Play", Modifier.padding(start = 4.dp))
                }
                Text(
                    "${playlist.trackIds.size} tracks",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 12.dp)
                )
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                itemsIndexed(
                    playlist.trackIds,
                    key = { index, id -> "$index:$id" }
                ) { index, id ->
                    val track = trackById[id]
                    val playFromHere: () -> Unit = {
                        playQueueForTap(playlist.trackIds, id, trackById.keys)
                            ?.let { (ids, start) ->
                                app.player.playQueue(
                                    ids, start,
                                    QueueContext(QueueContextType.PLAYLIST, playlist.name, playlist.id)
                                )
                            }
                    }
                    if (com.connor.music_player.data.RecentlyAdded.isDynamic(playlist)) {
                        // Dynamic playlist: plain rows only. No swipe to
                        // remove, no drag handle, no reorder.
                        if (track != null) {
                            TrackRow(track = track, subtitle = track.artist, onTap = playFromHere)
                        } else {
                            Text(
                                id.substringAfterLast('/'),
                                Modifier.padding(16.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        return@itemsIndexed
                    }
                    val dismissState = rememberSwipeToDismissBoxState(
                        confirmValueChange = { value ->
                            if (value != SwipeToDismissBoxValue.Settled) {
                                app.playlists.removeTrackAt(playlist.id, index)
                                true
                            } else false
                        }
                    )
                    SwipeToDismissBox(
                        state = dismissState,
                        backgroundContent = {},
                        modifier = reorder.itemModifier(index)
                    ) {
                        Surface(color = MaterialTheme.colorScheme.background) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Filled.DragHandle,
                                    contentDescription = "Reorder",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = reorder.handleModifier(index)
                                        .padding(start = 12.dp, end = 4.dp)
                                )
                                if (track != null) {
                                    TrackRow(
                                        track = track,
                                        subtitle = track.artist,
                                        onTap = playFromHere,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Text(
                                        id.substringAfterLast('/'),
                                        Modifier.padding(16.dp),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (addSearchOpen) {
        SearchOverlay(
            onDismiss = { addSearchOpen = false },
            onPickTrack = { track ->
                app.playlists.addTrack(playlistId, track.relPath)
                addSearchOpen = false
            },
            onOpenAlbum = { _, _ -> },
            onOpenArtist = { },
            onOpenPlaylist = { }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    artist: String,
    album: String,
    pullState: PullToSearchState,
    onBack: () -> Unit
) {
    val app = App.get()
    val tracks = remember(artist, album) { app.library.albumTracks(artist, album) }
    val np by app.player.nowPlaying.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(album, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                modifier = Modifier.titlePullToSearch(pullState)
            )
        }
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(16.dp)
                ) {
                    TrackArtwork(
                        tracks.firstOrNull { it.artworkPath != null }?.artworkPath,
                        album, Modifier.size(96.dp), cornerRadius = 12.dp
                    )
                    Column(Modifier.padding(start = 16.dp)) {
                        Text(album, style = MaterialTheme.typography.titleLarge)
                        Text(
                            artist,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            "${tracks.size} tracks • " +
                                formatDuration(tracks.sumOf { it.durationMs }),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            onClick = {
                                app.player.playQueue(
                                    tracks.map { it.relPath }, 0,
                                    QueueContext(QueueContextType.ALBUM, album, "$artist|$album")
                                )
                            },
                            modifier = Modifier.padding(top = 8.dp)
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null)
                            Text("Play", Modifier.padding(start = 4.dp))
                        }
                    }
                }
            }
            items(tracks, key = { it.relPath }) { track ->
                TrackRow(
                    track = track,
                    subtitle = track.trackNumber?.let { "Track $it" } ?: track.artist,
                    isCurrent = np?.relPath == track.relPath,
                    onTap = {
                        app.player.playQueue(
                            tracks.map { it.relPath },
                            tracks.indexOf(track),
                            QueueContext(QueueContextType.ALBUM, album, "$artist|$album")
                        )
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    artist: String,
    pullState: PullToSearchState,
    onBack: () -> Unit,
    onOpenAlbum: (String, String) -> Unit
) {
    val app = App.get()
    val allTracks = remember(artist) { app.library.artistTracks(artist) }
    val albums = remember(artist) {
        allTracks.groupBy { it.album }
    }
    val np by app.player.nowPlaying.collectAsState()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                modifier = Modifier.titlePullToSearch(pullState)
            )
        }
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding)) {
            albums.forEach { (albumName, albumTracks) ->
                item(key = "album:$albumName") {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenAlbum(artist, albumName) }
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        TrackArtwork(
                            albumTracks.firstOrNull { it.artworkPath != null }?.artworkPath,
                            albumName, Modifier.size(44.dp)
                        )
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(albumName, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${albumTracks.size} tracks",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                items(albumTracks, key = { it.relPath }) { track ->
                    TrackRow(
                        track = track,
                        isCurrent = np?.relPath == track.relPath,
                        onTap = {
                            app.player.playQueue(
                                allTracks.map { it.relPath },
                                allTracks.indexOf(track),
                                QueueContext(QueueContextType.ARTIST, artist, artist)
                            )
                        }
                    )
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
        }
    }
}
