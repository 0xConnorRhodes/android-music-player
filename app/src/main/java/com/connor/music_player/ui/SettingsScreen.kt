package com.connor.music_player.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.connor.music_player.App
import com.connor.music_player.data.AppTheme
import com.connor.music_player.data.ConnectionTest
import com.connor.music_player.data.DownloadLocation
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.tags.ReplayGain
import com.connor.music_player.tags.ReplayGainMode
import com.connor.music_player.telemetry.Telemetry
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings, Podcasts shape: one scrollable screen, a titleSmall heading
 * plus a bodySmall explanation per setting, and a read-only Library
 * section at the bottom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    pendingImportUri: String? = null,
) {
    val app = App.get()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val dismissDp by app.settings.dismissSwipeDp.collectAsState()
    val rgMode by app.settings.replayGainMode.collectAsState()
    val preampWithout by app.settings.preampWithoutDb.collectAsState()
    // Sync fields. Seeded from the store once; saved by the section's
    // Save button (the store is re-read per sync call, so saving is
    // live). The password field starts blank: the stored secret never
    // comes back to the screen, and saving without retyping it keeps
    // the stored one.
    val couchUrl by app.settings.couchUrl.collectAsState()
    val couchDbName by app.settings.couchDbName.collectAsState()
    val couchUser by app.settings.couchUser.collectAsState()
    var urlField by remember(couchUrl) { mutableStateOf(couchUrl) }
    var dbField by remember(couchDbName) { mutableStateOf(couchDbName) }
    var userField by remember(couchUser) { mutableStateOf(couchUser) }
    var passwordField by remember(couchUser) { mutableStateOf("") }
    // The agent token is write-only on screen: the stored value never
    // comes back; this buffer starts empty and writes through on every
    // keystroke.
    var agentTokenField by remember { mutableStateOf("") }
    val tracks by app.library.tracks.collectAsState()
    val syncing by app.catalogSyncing.collectAsState()
    val theme by app.settings.theme.collectAsState()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            SettingHeading("Theme")
            SettingNote(
                "Colors for the whole app, applied immediately. System " +
                    "follows the device's dark mode."
            )
            AppTheme.entries.forEach { t ->
                val label = when (t) {
                    AppTheme.SYSTEM -> "System"
                    AppTheme.DARK -> "Dark"
                    AppTheme.LIGHT -> "Light"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { app.settings.setTheme(t) }
                ) {
                    RadioButton(
                        selected = theme == t,
                        onClick = { app.settings.setTheme(t) }
                    )
                    Text(label)
                }
            }

            SettingHeading("Player dismiss swipe")
            SettingNote(
                "How far you drag the full player down before releasing " +
                    "dismisses it. Lower is more sensitive."
            )
            SettingsStore.DISMISS_SWIPE_OPTIONS.forEachIndexed { i, dp ->
                val label = when (i) {
                    0 -> "$dp dp (most sensitive)"
                    SettingsStore.DISMISS_SWIPE_OPTIONS.lastIndex -> "$dp dp (least sensitive)"
                    else -> "$dp dp"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { app.settings.setDismissSwipeDp(dp) }
                ) {
                    RadioButton(
                        selected = dismissDp == dp,
                        onClick = { app.settings.setDismissSwipeDp(dp) }
                    )
                    Text(label)
                }
            }

            Spacer(Modifier.height(16.dp))
            SettingHeading("ReplayGain")
            SettingNote(
                "Volume leveling from the ReplayGain tags stored in the " +
                    "music files themselves. Smart uses album gain when you " +
                    "play an album in order and track gain for repeat one, " +
                    "playlists, search and shuffle. A missing gain falls " +
                    "back to the other one; peak tags cap the result so a " +
                    "boosted quiet track cannot clip."
            )
            listOf(
                ReplayGainMode.SMART to "Smart (recommended)",
                ReplayGainMode.TRACK to "Track gain",
                ReplayGainMode.ALBUM to "Album gain",
                ReplayGainMode.OFF to "Off"
            ).forEach { (mode, label) ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { app.settings.setReplayGainMode(mode); app.player.updateReplayGain() }
                ) {
                    RadioButton(
                        selected = rgMode == mode,
                        onClick = { app.settings.setReplayGainMode(mode); app.player.updateReplayGain() }
                    )
                    Text(label)
                }
            }
            PreampRow(
                label = "Preamp without ReplayGain",
                value = preampWithout,
                onChange = { app.settings.setPreampWithoutDb(it); app.player.updateReplayGain() }
            )

            Spacer(Modifier.height(16.dp))
            SettingHeading("Remote control")
            SettingNote(
                "the Muse app, set as this phone's assistant, controls this " +
                    "player through standard media commands (play from search, " +
                    "transport, now playing). Device: ${app.settings.deviceName}."
            )

            ImportSection(pendingUri = pendingImportUri)

            Spacer(Modifier.height(16.dp))
            SettingHeading("Sync (CouchDB)")
            SettingNote(
                "Playlists, the track catalog, and the now-playing document " +
                    "sync through a CouchDB database of your own. Configured " +
                    "once here; sync runs as soon as every field is set, and " +
                    "stays off until then."
            )
            OutlinedTextField(
                value = urlField,
                onValueChange = { urlField = it },
                label = { Text("Server URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            OutlinedTextField(
                value = dbField,
                onValueChange = { dbField = it },
                label = { Text("Database") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            OutlinedTextField(
                value = userField,
                onValueChange = { userField = it },
                label = { Text("Username") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            OutlinedTextField(
                value = passwordField,
                onValueChange = { passwordField = it },
                label = { Text(if (app.settings.couchPassword.value.isBlank()) "Password" else "Password (stored; type to replace)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            val syncOn = app.settings.syncConfigured()
            Text(
                if (syncOn) "Configured - sync on" else "Not configured - sync off",
                style = MaterialTheme.typography.bodySmall,
                color = if (syncOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )
            androidx.compose.material3.TextButton(onClick = {
                app.settings.setCouchUrl(urlField)
                app.settings.setCouchDbName(dbField)
                app.settings.setCouchUser(userField)
                if (passwordField.isNotEmpty()) app.settings.setCouchPassword(passwordField)
                passwordField = ""
            }) { Text("Save sync settings") }
            // Test connection: the values as typed (a just-typed password
            // that has not saved yet still counts), raw result shown.
            var testResult by remember { mutableStateOf<String?>(null) }
            var testing by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            androidx.compose.material3.TextButton(onClick = {
                if (testing) return@TextButton
                testing = true
                testResult = null
                scope.launch {
                    testResult = ConnectionTest.couch(
                        urlField, dbField, userField,
                        passwordField.ifEmpty { app.settings.couchPassword.value },
                    )
                    testing = false
                }
            }) { Text(if (testing) "Testing..." else "Test connection") }
            testResult?.let {
                Text(
                    it.replace("\n", " | "),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (it.startsWith("OK")) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(16.dp))
            SettingHeading("Music server")
            SettingNote(
                "Address and token for the catalog, downloads, and " +
                    "streaming. The catalog comes from this server's " +
                    "manifest; a token is necessary."
            )
            var serverField by remember(app.settings.serverUrl.collectAsState().value) { mutableStateOf(app.settings.serverUrl.value) }
            var tokenField by remember { mutableStateOf("") }
            OutlinedTextField(value = serverField, onValueChange = { serverField = it },
                label = { Text("Server address") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            OutlinedTextField(value = tokenField, onValueChange = { tokenField = it },
                label = { Text(if (app.settings.serverToken.value.isBlank()) "Token" else "Token (stored; type to replace)") },
                singleLine = true, visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            var serverTest by remember { mutableStateOf<String?>(null) }
            var serverTesting by remember { mutableStateOf(false) }
            Row {
                androidx.compose.material3.TextButton(onClick = {
                    app.settings.setServerUrl(serverField)
                    if (tokenField.isNotEmpty()) app.settings.setServerToken(tokenField)
                    tokenField = ""
                    // Saving a working server immediately brings the
                    // catalog in; the first-run gate on the main screen
                    // clears as soon as the address and token exist.
                    scope.launch { app.syncCatalogAndDownloads(force = true) }
                }) { Text("Save server settings") }
                androidx.compose.material3.TextButton(onClick = {
                    if (serverTesting) return@TextButton
                    serverTesting = true; serverTest = null
                    scope.launch {
                        serverTest = try {
                            val tok = tokenField.ifEmpty { app.settings.serverToken.value }
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                com.connor.music_player.data.MusicServerClient(serverField, tok).ping()
                            }
                            "OK"
                        } catch (e: Exception) { e.toString() }
                        serverTesting = false
                    }
                }) { Text(if (serverTesting) "Testing..." else "Test connection") }
            }
            serverTest?.let { Text(it, style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = if (it == "OK") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error) }

            Spacer(Modifier.height(16.dp))
            SettingHeading("Ask agent")
            SettingNote(
                "Sends a voice note or a typed message to your agent " +
                    "from the now-playing screen, with the current song " +
                    "as the context. Endpoint and token come from the " +
                    "same agent send endpoint the other apps use."
            )
            // Write-through on every change: a paste followed by leaving
            // Settings must not drop the value (no Done or focus-loss
            // commit path exists here).
            OutlinedTextField(
                value = app.settings.agentUrl.collectAsState().value,
                onValueChange = { app.settings.setAgentUrl(it) },
                label = { Text("Endpoint URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            OutlinedTextField(
                value = agentTokenField,
                onValueChange = {
                    agentTokenField = it
                    app.settings.setAgentToken(it)
                },
                label = { Text(if (app.settings.agentToken.value.isBlank()) "Token" else "Token (stored; type to replace)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            )
            var agentTest by remember { mutableStateOf<String?>(null) }
            var agentTesting by remember { mutableStateOf(false) }
            androidx.compose.material3.TextButton(onClick = {
                if (agentTesting) return@TextButton
                agentTesting = true; agentTest = null
                scope.launch {
                    agentTest = com.connor.music_player.data.testAgentConnection(
                        app.settings.agentUrl.value,
                        agentTokenField.ifEmpty { app.settings.agentToken.value },
                    )
                    agentTesting = false
                }
            }) { Text(if (agentTesting) "Testing..." else "Test connection") }
            agentTest?.let {
                Text(
                    it.replace("\n", " | "),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (it.startsWith("OK")) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(16.dp))
            SettingHeading("Downloads")
            val dlAll by app.settings.downloadEverything.collectAsState()
            var low by remember { mutableStateOf(app.settings.lowStorage) }
            var cacheMb by remember { mutableStateOf(app.settings.cacheLimitMb) }
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { app.settings.setDownloadEverything(!dlAll) }) {
                Text("Download everything", Modifier.weight(1f))
                Switch(checked = dlAll,
                    onCheckedChange = { app.settings.setDownloadEverything(it) })
            }
            Text(
                "Downloads every track in the server catalog to this " +
                    "device's private storage during catalog sync.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { low = !low; app.settings.lowStorage = low }) {
                Text("Low storage", Modifier.weight(1f))
                Switch(checked = low, onCheckedChange = { low = it; app.settings.lowStorage = it })
            }
            Text(
                "Prefers the server's smaller streaming variant over the " +
                    "original file, when one exists.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // "Download to SD card": on and a removable card mounted,
            // new downloads land in the app's own folder on the card;
            // off or no card, internal storage. The summary names the
            // case that applies. Card presence is re-checked when the
            // toggle flips; a card inserted while this screen stays
            // open is picked up on the next flip.
            val sdCardOn by app.settings.sdCardDownloads.collectAsState()
            var cardPresent by remember { mutableStateOf(false) }
            LaunchedEffect(sdCardOn) {
                cardPresent = withContext(Dispatchers.IO) {
                    DownloadLocation.cardRoot(app) != null
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable {
                    app.settings.setSdCardDownloads(!sdCardOn)
                }) {
                Text("Download to SD card", Modifier.weight(1f))
                Switch(checked = sdCardOn,
                    onCheckedChange = { app.settings.setSdCardDownloads(it) })
            }
            Text(
                when {
                    !sdCardOn -> "Off: new downloads go to internal storage."
                    cardPresent -> "New downloads go to the app's folder on " +
                        "the SD card. Tracks already downloaded stay put."
                    else -> "No SD card found: new downloads go to internal " +
                        "storage until one is inserted."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("Stream cache limit: $cacheMb MB", style = MaterialTheme.typography.bodyMedium)
            Slider(value = cacheMb.toFloat(), onValueChange = { cacheMb = it.toInt(); app.settings.cacheLimitMb = cacheMb },
                valueRange = 50f..2000f, modifier = Modifier.fillMaxWidth())
            val store = remember { com.connor.music_player.data.DownloadStore(app) }
            val dlBytes = remember { store.downloadedBytes() }
            val cacheBytes = remember { store.cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
            Text("Downloads: ${dlBytes / 1048576} MB, stream cache: ${cacheBytes / 1048576} MB",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
            var confirmDeleteAll by remember { mutableStateOf(false) }
            Button(onClick = { confirmDeleteAll = true }, modifier = Modifier.padding(top = 8.dp)) {
                Text("Delete all downloaded music")
            }
            if (confirmDeleteAll) {
                androidx.compose.material3.AlertDialog(
                    onDismissRequest = { confirmDeleteAll = false },
                    title = { Text("Delete all downloaded music?") },
                    text = { Text(
                        "All downloads and the stream cache are removed, and " +
                            "the stored catalog and album art are cleared with " +
                            "them. The library returns on the next catalog sync, " +
                            "rebuilt from the server manifest. " +
                            "(${dlBytes / 1048576} MB downloads, ${cacheBytes / 1048576} MB cache.)"
                    ) },
                    confirmButton = { androidx.compose.material3.TextButton(onClick = {
                        app.deleteAllLocalMusic(); confirmDeleteAll = false
                    }) { Text("Delete") } },
                    dismissButton = { androidx.compose.material3.TextButton(onClick = { confirmDeleteAll = false }) { Text("Cancel") } }
                )
            }

            DownloadsQueueSection()
            Text(
                "Downloads run in the background, one track at a time. " +
                    "On a metered connection a queued download waits " +
                    "for Wi-Fi unless you tap Download now on it.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(Modifier.height(16.dp))
            SettingHeading("Local diagnostics")
            SettingNote(
                "Append app events and crash records to a file in the " +
                    "app's own storage, so a problem away from a computer " +
                    "still leaves a record you can send. Nothing leaves " +
                    "the device. Off by default."
            )
            val diagnosticsOn by app.settings.diagnosticsEnabled.collectAsState()
            Row(verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable {
                    app.settings.setDiagnosticsEnabled(!diagnosticsOn)
                }) {
                Text("Enable diagnostics", Modifier.weight(1f))
                Switch(checked = diagnosticsOn,
                    onCheckedChange = { app.settings.setDiagnosticsEnabled(it) })
            }
            if (diagnosticsOn) {
                Text(
                    "Diagnostics file: " +
                        java.io.File(app.telemetry.diagnosticsDir, "telemetry/events.jsonl").path +
                        " (crashes: " +
                        java.io.File(app.telemetry.diagnosticsDir, "last_crash.json").path + ")",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Share the diagnostics files as they exist right now;
            // nothing recorded yet shows its own state instead of
            // sharing nothing.
            TextButton(onClick = {
                scope.launch {
                    val files = withContext(Dispatchers.IO) {
                        Telemetry.shareableDiagnosticsFiles(app.telemetry.diagnosticsDir)
                    }
                    if (files.isEmpty()) {
                        snackbar.showSnackbar("No diagnostics file yet")
                        return@launch
                    }
                    val uris = ArrayList<Uri>(files.size)
                    for (file in files) {
                        uris.add(
                            FileProvider.getUriForFile(
                                context,
                                context.packageName + ".diagnosticsprovider",
                                file,
                            ),
                        )
                    }
                    val send = if (uris.size == 1) {
                        Intent(Intent.ACTION_SEND)
                            .setType("application/json")
                            .putExtra(Intent.EXTRA_STREAM, uris[0])
                    } else {
                        Intent(Intent.ACTION_SEND_MULTIPLE)
                            .setType("application/json")
                            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    }
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    context.startActivity(Intent.createChooser(send, null))
                }
            }) { Text("Share diagnostics") }

            Spacer(Modifier.height(16.dp))
            SettingHeading("Library")
            SettingNote(
                "The catalog is your music server's manifest, cached on " +
                    "this device for offline browsing. Album art is cached " +
                    "alongside it. Nothing on this phone outside this " +
                    "app's storage is indexed."
            )
            Text(
                "${tracks.size} tracks in the catalog",
                style = MaterialTheme.typography.bodyMedium
            )
            Button(
                onClick = { scope.launch { app.syncCatalogAndDownloads(force = true) } },
                enabled = !syncing,
                modifier = Modifier.padding(top = 8.dp)
            ) { Text(if (syncing) "Syncing…" else "Sync catalog") }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
    )
}

@Composable
private fun SettingNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(bottom = 6.dp)
    )
}

@Composable
private fun PreampRow(label: String, value: Float, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(
                "%+.1f dB".format(value),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Slider(
            value = value,
            onValueChange = { onChange((it * 2).toInt() / 2f) },
            valueRange = ReplayGain.PREAMP_MIN_DB..ReplayGain.PREAMP_MAX_DB,
            steps = 89,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
