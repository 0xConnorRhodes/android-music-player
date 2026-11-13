package com.connor.music_player

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.connor.music_player.push.PushRegistrar
import com.connor.music_player.ui.AlbumDetailScreen
import com.connor.music_player.ui.AlbumsTab
import com.connor.music_player.ui.ArtistDetailScreen
import com.connor.music_player.ui.ArtistsTab
import com.connor.music_player.ui.MiniPlayer
import com.connor.music_player.ui.PlayerOpenDrag
import com.connor.music_player.ui.PlayerScreen
import com.connor.music_player.ui.PlaylistDetailScreen
import com.connor.music_player.ui.PlaylistsTab
import com.connor.music_player.ui.PullSearchPill
import com.connor.music_player.ui.PullToSearchState
import com.connor.music_player.ui.SearchOverlay
import com.connor.music_player.ui.SettingsScreen
import com.connor.music_player.ui.TracksTab
import com.connor.music_player.ui.pullToSearch
import com.connor.music_player.ui.rememberPullToSearchState
import com.connor.music_player.ui.theme.MusicPlayerTheme
import com.connor.music_player.ui.titlePullToSearch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        // UnifiedPush: register with the distributor and re-ship the
        // saved endpoint (Launcher/Reminders pattern, every app open).
        PushRegistrar.register(this)
        CoroutineScope(Dispatchers.IO).launch { PushRegistrar.shipSavedEndpoint(this@MainActivity) }
        setContent {
            MusicPlayerTheme {
                AppNav()
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun AppNav() {
    val app = App.get()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val nav = rememberNavController()
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val pullState = rememberPullToSearchState(onTrigger = { searchOpen = true })

    // The library folder picker (audiobook player pattern): the system
    // picker opens, the chosen tree's read grant is persisted, and the
    // library rescans. Used by the first-run prompt in MainScreen and
    // by Settings' Change folder button.
    val pickFolderLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                val name = runCatching { DocumentFile.fromTreeUri(context, uri)?.name }
                    .getOrNull()?.ifBlank { null } ?: "Music folder"
                app.settings.setMusicRoot(uri.toString(), name)
                scope.launch { app.rescanAndPublish() }
            }
        }
    val onPickFolder: () -> Unit = { pickFolderLauncher.launch(null) }

    // The player is NOT a nav destination: it is an overlay drawn on top
    // of the current screen (Podcasts architecture), so the swipe-down
    // dismiss reveals the live page mid-gesture.
    var playerOpen by rememberSaveable { mutableStateOf(false) }
    var playerOpenPage by rememberSaveable { mutableIntStateOf(0) }
    var playerOpenFromDrag by rememberSaveable { mutableStateOf(false) }
    val openPlayer: () -> Unit = {
        playerOpenFromDrag = PlayerOpenDrag.fraction.value != null
        playerOpenPage = 0
        playerOpen = true
    }
    val openQueue: () -> Unit = { playerOpenPage = 1; playerOpen = true }

    // The mini player yields to the full player: while the player is
    // up, the bar is not composed at all. The one exception is the
    // bar's own swipe-up birth - the drag is still streaming through
    // the bar until it settles, so the bar stays until the fraction
    // clears and the player owns the screen.
    val dragActive = PlayerOpenDrag.fraction.value != null
    val showMiniPlayer = !playerOpen || dragActive

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .pullToSearch(pullState)
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            translationY = pullState.fraction * 64.dp.toPx()
                        }
                ) {
                    NavRoutes(
                        nav,
                        pullState,
                        onOpenSettings = { nav.navigate("settings") },
                        onPickFolder = onPickFolder
                    )
                }
                PullSearchPill(
                    pullState,
                    Modifier.align(Alignment.TopCenter)
                )
            }
            AnimatedVisibility(
                visible = showMiniPlayer,
                enter = slideInVertically { it },
                exit = slideOutVertically { it }
            ) {
                MiniPlayer(onOpenPlayer = openPlayer, onOpenQueue = openQueue)
            }
        }
        PlayerOverlayHost(
            open = playerOpen,
            fromDrag = playerOpenFromDrag,
            page = playerOpenPage,
            onBack = {
                playerOpen = false
                playerOpenFromDrag = false
            }
        )
        if (searchOpen) {
            SearchOverlay(
                onDismiss = { searchOpen = false },
                onOpenAlbum = { artist, album ->
                    nav.navigate("album/${Uri.encode(artist)}/${Uri.encode(album)}")
                },
                onOpenArtist = { artist -> nav.navigate("artist/${Uri.encode(artist)}") },
                onOpenPlaylist = { id -> nav.navigate("playlist/$id") }
            )
        }
    }
}

/**
 * The player overlay, hoisted out of AppNav's Column (an
 * AnimatedVisibility inside a Column binds the ColumnScope overload)
 * and sized to the whole window: maximized means the whole screen,
 * with no mini player underneath it. Same behavior otherwise.
 */
@Composable
private fun PlayerOverlayHost(
    open: Boolean,
    fromDrag: Boolean,
    page: Int,
    onBack: () -> Unit
) {
    AnimatedVisibility(
        visible = open,
        enter = if (fromDrag) EnterTransition.None
        else slideInVertically(tween(300, easing = FastOutSlowInEasing)) { it },
        exit = ExitTransition.None,
        modifier = Modifier.fillMaxSize()
    ) {
        key(page) {
            PlayerScreen(onBack = onBack, initialPage = page)
        }
    }
}

@Composable
private fun NavRoutes(
    nav: NavHostController,
    pullState: PullToSearchState,
    onOpenSettings: () -> Unit,
    onPickFolder: () -> Unit
) {
    NavHost(
        navController = nav,
        startDestination = "main",
        enterTransition = { fadeIn(tween(220)) },
        exitTransition = { fadeOut(tween(220)) },
        popEnterTransition = { fadeIn(tween(220)) },
        popExitTransition = { fadeOut(tween(220)) }
    ) {
        composable("main") {
            MainScreen(
                pullState = pullState,
                onOpenSettings = onOpenSettings,
                onPickFolder = onPickFolder,
                onOpenPlaylist = { id -> nav.navigate("playlist/$id") },
                onOpenAlbum = { artist, album ->
                    nav.navigate("album/${Uri.encode(artist)}/${Uri.encode(album)}")
                },
                onOpenArtist = { artist -> nav.navigate("artist/${Uri.encode(artist)}") }
            )
        }
        composable("playlist/{id}") { entry ->
            val id = entry.arguments?.getString("id") ?: return@composable
            PlaylistDetailScreen(
                playlistId = id,
                pullState = pullState,
                onBack = { nav.popBackStack() }
            )
        }
        composable("album/{artist}/{album}") { entry ->
            val artist = entry.arguments?.getString("artist") ?: return@composable
            val album = entry.arguments?.getString("album") ?: return@composable
            AlbumDetailScreen(
                artist = artist,
                album = album,
                pullState = pullState,
                onBack = { nav.popBackStack() }
            )
        }
        composable("artist/{name}") { entry ->
            val name = entry.arguments?.getString("name") ?: return@composable
            ArtistDetailScreen(
                artist = name,
                pullState = pullState,
                onBack = { nav.popBackStack() },
                onOpenAlbum = { artist, album ->
                    nav.navigate("album/${Uri.encode(artist)}/${Uri.encode(album)}")
                }
            )
        }
        composable("settings") {
            SettingsScreen(onBack = { nav.popBackStack() }, onPickFolder = onPickFolder)
        }
    }
}

private data class TabDef(
    val label: String,
    val icon: @Composable () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MainScreen(
    pullState: PullToSearchState,
    onOpenSettings: () -> Unit,
    onPickFolder: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenAlbum: (String, String) -> Unit,
    onOpenArtist: (String) -> Unit
) {
    val app = App.get()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf(
        TabDef("Playlists") { Icon(Icons.AutoMirrored.Filled.PlaylistPlay, contentDescription = "Playlists") },
        TabDef("Tracks") { Icon(Icons.Filled.MusicNote, contentDescription = "Tracks") },
        TabDef("Albums") { Icon(Icons.Filled.Album, contentDescription = "Albums") },
        TabDef("Artists") { Icon(Icons.Filled.Person, contentDescription = "Artists") }
    )
    // The tabs are pager pages: a horizontal swipe moves between them,
    // and tapping the bottom bar animates to the page. The two stay in
    // sync both ways - the pager's current page drives the bar's
    // selection, and a bar tap scrolls the pager.
    val pagerState = rememberPagerState(initialPage = tab) { tabs.size }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { page ->
            if (tab != page) tab = page
        }
    }
    // No picked folder, or the persisted grant for it is gone: the
    // player can read nothing. The banner is also the v1-upgrade
    // prompt - a path from the all-files era cannot become a SAF
    // grant, so the pick has to happen once here.
    val rootUri by app.settings.musicRootUri.collectAsState()
    val folderGrantOk = rootUri != null && context.contentResolver.persistedUriPermissions.any {
        it.uri.toString() == rootUri && it.isReadPermission
    }
    // Remote play commands reach this app through a push; when a cold
    // background start cannot begin playback directly, the fallback
    // launches a full-screen-intent notification that carries the app
    // to the foreground. Without the system's full-screen-intent
    // permission that fallback degrades to a heads-up notification
    // nobody taps, and remote plays from a dead-cold phone fail. The
    // permission is a one-time user grant, so surface its absence.
    val fullScreenIntentOk = remember {
        Build.VERSION.SDK_INT < 34 ||
            context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Music Player") },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
                modifier = Modifier.titlePullToSearch(pullState)
            )
        },
        bottomBar = {
            NavigationBar {
                tabs.forEachIndexed { i, def ->
                    NavigationBarItem(
                        selected = tab == i,
                        onClick = {
                            tab = i
                            scope.launch { pagerState.animateScrollToPage(i) }
                        },
                        icon = def.icon,
                        label = { Text(def.label) }
                    )
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (!folderGrantOk) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onPickFolder)
                ) {
                    Text(
                        if (rootUri == null) {
                            "Tap to choose the music folder the player may read."
                        } else {
                            "Access to the music folder was lost. Tap to choose it again."
                        },
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            if (!fullScreenIntentOk) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth().clickable {
                        context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                        })
                    }
                ) {
                    Text(
                        "Remote play needs the full-screen notification permission. Tap to open settings.",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize()
            ) { page ->
                when (page) {
                    0 -> PlaylistsTab(
                        pullState = pullState,
                        onOpenPlaylist = { onOpenPlaylist(it.id) }
                    )
                    1 -> TracksTab(pullState = pullState)
                    2 -> AlbumsTab(
                        pullState = pullState,
                        onOpenAlbum = onOpenAlbum
                    )
                    else -> ArtistsTab(
                        pullState = pullState,
                        onOpenArtist = onOpenArtist
                    )
                }
            }
        }
    }
}
