package com.connor.music_player

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.connor.music_player.remote.RemoteResults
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
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A settings bundle opened from the synced settings folder (a
        // VIEW intent for a JSON file): park it for the settings page,
        // which the nav pushes for the one approval tap.
        if (intent?.action == android.content.Intent.ACTION_VIEW &&
            intent.type == "application/json"
        ) {
            intent.data?.let { App.get().pendingImportUri.value = it }
        }
        // Queued command result/ack docs flush when the UI opens too:
        // the other triggers are the next remote command, process
        // start, and the ResultFlushWorker retry, and opening the app
        // is the most common sign of life on a phone whose player
        // process never restarts.
        val app = applicationContext as App
        app.applicationScope.launch { RemoteResults.flushPending(app) }
        requestNotificationPermissionIfNeeded()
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
    val nav = rememberNavController()
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    // A settings bundle opened from outside pushes Settings to the top
    // so the import section is front and center with its approval tap.
    val pendingImportUri = App.get().pendingImportUri.value
    LaunchedEffect(pendingImportUri) {
        if (pendingImportUri != null) {
            nav.navigate("settings?importUri=" + Uri.encode(pendingImportUri.toString()))
            App.get().pendingImportUri.value = null
        }
    }
    val pullState = rememberPullToSearchState(onTrigger = { searchOpen = true })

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
                        onOpenSettings = { nav.navigate("settings") }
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
            pullState = pullState,
            onBack = {
                playerOpen = false
                playerOpenFromDrag = false
            },
            onOpenSearch = { searchOpen = true }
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
    pullState: PullToSearchState,
    onBack: () -> Unit,
    onOpenSearch: () -> Unit
) {
    AnimatedVisibility(
        visible = open,
        enter = if (fromDrag) EnterTransition.None
        else slideInVertically(tween(300, easing = FastOutSlowInEasing)) { it },
        exit = ExitTransition.None,
        modifier = Modifier.fillMaxSize()
    ) {
        key(page) {
            PlayerScreen(
                onBack = onBack,
                initialPage = page,
                onOpenSearch = onOpenSearch,
                navPullState = pullState
            )
        }
    }
}

@Composable
private fun NavRoutes(
    nav: NavHostController,
    pullState: PullToSearchState,
    onOpenSettings: () -> Unit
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
        composable("settings?importUri={importUri}") { entry ->
            SettingsScreen(
                onBack = { nav.popBackStack() },
                pendingImportUri = entry.arguments?.getString("importUri"),
            )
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
    onOpenPlaylist: (String) -> Unit,
    onOpenAlbum: (String, String) -> Unit,
    onOpenArtist: (String) -> Unit
) {
    val app = App.get()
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
    // First run (or cleared settings): no music server configured yet.
    // The whole screen is the setup prompt - open Settings, enter or
    // import the server address and token, use that section's Test
    // connection. No error banner: nothing has failed, nothing was
    // asked of the server yet. Saving the settings makes this gate
    // reactive-disappear and kicks the first catalog sync.
    val serverUrl by app.settings.serverUrl.collectAsState()
    val serverToken by app.settings.serverToken.collectAsState()
    val serverConfigured = serverUrl.isNotBlank() && serverToken.isNotBlank()
    LaunchedEffect(serverConfigured) {
        if (serverConfigured) {
            scope.launch { app.syncCatalogAndDownloads() }
        }
    }
    ServerGate(
        configured = serverConfigured,
        onOpenSettings = onOpenSettings
    ) {
    // Remote commands now arrive as launcher-fired intents into
    // .remote.RemoteCommandActivity, which runs in the foreground; the
    // app itself never needs the system full-screen-intent permission
    // (that requirement moved to Muse Launcher, which posts the
    // fallback notification).
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Music") },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
                modifier = Modifier.titlePullToSearch(pullState)
            )
        },
        bottomBar = {
            // The bar is not the window's bottom edge: the mini player
            // sits below it and already extends behind the gesture
            // strip (its own navigationBars spacer). The stock
            // NavigationBar applies the navigationBars inset as
            // internal padding, which double-counts it here and
            // inflates the bar past its 80dp spec height, so opt out.
            NavigationBar(windowInsets = WindowInsets(0.dp, 0.dp, 0.dp, 0.dp)) {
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
            val deleteError by app.deleteError.collectAsState()
            if (deleteError != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { app.clearDeleteError() }
                ) {
                    Text(
                        "Delete failed: $deleteError Tap to dismiss.",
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
}

/**
 * The first-run gate: an unconfigured install shows the server setup
 * prompt as the whole screen; a configured install shows the library.
 * Pure, so both first-run states are testable without the app graph.
 */
@Composable
fun ServerGate(
    configured: Boolean,
    onOpenSettings: () -> Unit,
    content: @Composable () -> Unit
) {
    if (configured) content() else ServerSetup(onOpenSettings)
}

/**
 * First-run server setup: the whole main screen until a music server
 * is configured. Points at Settings, where the server address and
 * token are entered or imported and checked with Test connection.
 * Pure presentation, so the unconfigured/configured states are
 * testable without the app graph.
 */
@Composable
fun ServerSetup(onOpenSettings: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(96.dp))
        Icon(
            Icons.Filled.MusicNote,
            contentDescription = null,
            modifier = Modifier.height(64.dp),
            tint = MaterialTheme.colorScheme.primary
        )
        Spacer(Modifier.height(24.dp))
        Text(
            "Welcome to Music",
            style = MaterialTheme.typography.headlineSmall
        )
        Spacer(Modifier.height(12.dp))
        Text(
            "This player reads your music from your music server. " +
                "Open Settings and enter - or import - the server " +
                "address and its token, then use Test connection in the " +
                "Music server section to check them.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(24.dp))
        Button(onClick = onOpenSettings) {
            Text("Open Settings")
        }
    }
}
