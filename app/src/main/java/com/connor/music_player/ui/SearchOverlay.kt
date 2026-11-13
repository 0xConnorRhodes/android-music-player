package com.connor.music_player.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.music_player.App
import com.connor.music_player.data.QueueContext
import com.connor.music_player.data.QueueContextType
import com.connor.music_player.data.Track

/**
 * The global search overlay (Notes NoteSearchOverlay shape): a
 * full-screen surface whose top bar IS the search field, autofocused;
 * entry animates in, dismissal is instant. One search across titles,
 * artists, albums and playlists, results grouped Songs / Albums /
 * Artists / Playlists.
 *
 * Default behavior: a song tap plays it with the search results as the
 * queue context; album, artist and playlist taps navigate. When
 * [onPickTrack] is set (the playlist editor's Add tracks), a song tap
 * picks the track instead and the rest of the navigation is inert.
 */
@Composable
fun SearchOverlay(
    onDismiss: () -> Unit,
    onPickTrack: ((Track) -> Unit)? = null,
    onOpenAlbum: (artist: String, album: String) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenPlaylist: (String) -> Unit
) {
    val app = App.get()
    val tracks by app.library.tracks.collectAsState()
    val playlists by app.playlists.playlists.collectAsState()
    var query by remember { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        visible = true
        focusRequester.requestFocus()
    }

    val q = query.trim().lowercase()
    val songResults = remember(q, tracks) {
        if (q.isEmpty()) emptyList() else tracks.filter {
            it.title.lowercase().contains(q) ||
                it.artist.lowercase().contains(q) ||
                it.album.lowercase().contains(q)
        }
    }
    val albumResults = remember(q, tracks) {
        if (q.isEmpty()) emptyList() else app.library.albums().filter {
            it.name.lowercase().contains(q) || it.artist.lowercase().contains(q)
        }
    }
    val artistResults = remember(q, tracks) {
        if (q.isEmpty()) emptyList() else app.library.artists()
            .filter { it.first.lowercase().contains(q) }
    }
    val playlistResults = remember(q, playlists) {
        if (q.isEmpty()) emptyList() else playlists.filter {
            !it.deleted && it.name.lowercase().contains(q)
        }
    }

    BackHandler(onBack = onDismiss)
    // Entry animation via graphicsLayer on always-composed content.
    // (AnimatedVisibility here crashed: it does not compose its content
    // while invisible, so the LaunchedEffect's requestFocus() ran before
    // the field's focusRequester modifier attached - FocusRequester not
    // initialized, found by e2e 03-search.)
    val entry by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(180, easing = FastOutSlowInEasing),
        label = "searchEntry"
    )
    Surface(
        shadowElevation = 8.dp,
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = entry
                translationY = (1f - entry) * 48.dp.toPx()
            }
    ) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 8.dp)
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Close search")
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("Search songs, albums, artists") },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            val first = songResults.firstOrNull()
                            if (first != null) {
                                if (onPickTrack != null) {
                                    onPickTrack(first)
                                } else {
                                    playSearchResults(app, songResults, first)
                                    onDismiss()
                                }
                            }
                        }),
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Filled.Clear, contentDescription = "Clear search")
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                    )
                }
                if (q.isEmpty()) {
                    Text(
                        "Start typing to search your library.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                } else if (songResults.isEmpty() && albumResults.isEmpty() &&
                    artistResults.isEmpty() && playlistResults.isEmpty()
                ) {
                    Text(
                        "No matches for \"$query\".",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                } else {
                    LazyColumn(Modifier.fillMaxSize()) {
                        if (songResults.isNotEmpty()) {
                            item { SectionHeader("Songs") }
                            items(songResults, key = { "song:" + it.relPath }) { track ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    TrackRow(
                                        track = track,
                                        onTap = {
                                            if (onPickTrack != null) {
                                                onPickTrack(track)
                                            } else {
                                                playSearchResults(app, songResults, track)
                                                onDismiss()
                                            }
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (onPickTrack != null) {
                                        Icon(
                                            Icons.Filled.Add,
                                            contentDescription = "Add track",
                                            modifier = Modifier.padding(end = 16.dp)
                                        )
                                    }
                                }
                            }
                        }
                        if (albumResults.isNotEmpty()) {
                            item { SectionHeader("Albums") }
                            items(albumResults, key = { "album:" + it.artist + "|" + it.name }) { album ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onOpenAlbum(album.artist, album.name)
                                            onDismiss()
                                        }
                                        .padding(horizontal = 16.dp, vertical = 8.dp)
                                ) {
                                    TrackArtwork(album.artworkPath, album.name, Modifier.size(44.dp))
                                    Column(Modifier.padding(start = 12.dp)) {
                                        Text(album.name, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            "${album.artist} • ${album.tracks.size} tracks",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        if (artistResults.isNotEmpty()) {
                            item { SectionHeader("Artists") }
                            items(artistResults, key = { "artist:" + it.first }) { (artist, artistTracks) ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onOpenArtist(artist)
                                            onDismiss()
                                        }
                                        .padding(horizontal = 16.dp, vertical = 8.dp)
                                ) {
                                    TrackArtwork(
                                        artistTracks.firstOrNull { it.artworkPath != null }?.artworkPath,
                                        artist, Modifier.size(44.dp)
                                    )
                                    Column(Modifier.padding(start = 12.dp)) {
                                        Text(artist, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            "${artistTracks.size} tracks",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        if (playlistResults.isNotEmpty()) {
                            item { SectionHeader("Playlists") }
                            items(playlistResults, key = { "playlist:" + it.id }) { playlist ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onOpenPlaylist(playlist.id)
                                            onDismiss()
                                        }
                                        .padding(horizontal = 16.dp, vertical = 8.dp)
                                ) {
                                    TrackArtwork(null, playlist.name, Modifier.size(44.dp))
                                    Column(Modifier.padding(start = 12.dp)) {
                                        Text(playlist.name, maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            "${playlist.trackIds.size} tracks",
                                            style = MaterialTheme.typography.bodyMedium,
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
}

@Composable
private fun SectionHeader(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
    )
}

private fun playSearchResults(app: App, results: List<Track>, picked: Track) {
    val ids = results.map { it.relPath }
    app.player.playQueue(
        ids, ids.indexOf(picked.relPath),
        QueueContext(QueueContextType.SEARCH, "Search results")
    )
}
