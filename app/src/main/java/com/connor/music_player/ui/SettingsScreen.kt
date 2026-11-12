package com.connor.music_player.ui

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
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.connor.music_player.App
import com.connor.music_player.data.SettingsStore
import com.connor.music_player.tags.ReplayGainMode
import kotlinx.coroutines.launch

/**
 * Settings, Podcasts shape: one scrollable screen, a titleSmall heading
 * plus a bodySmall explanation per setting, and a read-only Library
 * section at the bottom.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val app = App.get()
    val scope = rememberCoroutineScope()
    val dismissDp by app.settings.dismissSwipeDp.collectAsState()
    val rgMode by app.settings.replayGainMode.collectAsState()
    val preampWith by app.settings.preampWithDb.collectAsState()
    val preampWithout by app.settings.preampWithoutDb.collectAsState()
    val rootPath by app.settings.musicRootPath.collectAsState()
    val tracks by app.library.tracks.collectAsState()
    val scanning by app.library.scanning.collectAsState()

    Scaffold(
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
                label = "Preamp with ReplayGain",
                value = preampWith,
                onChange = { app.settings.setPreampWithDb(it); app.player.updateReplayGain() }
            )
            PreampRow(
                label = "Preamp without ReplayGain",
                value = preampWithout,
                onChange = { app.settings.setPreampWithoutDb(it); app.player.updateReplayGain() }
            )

            Spacer(Modifier.height(16.dp))
            SettingHeading("Remote control")
            SettingNote(
                "This player takes signed playback commands from the agent " +
                    "over UnifiedPush. Device: ${app.settings.deviceName}."
            )

            Spacer(Modifier.height(16.dp))
            SettingHeading("Library")
            SettingNote(
                "The player reads only the synced music folder below. " +
                    "Nothing else on the phone is indexed."
            )
            var rootDraft by remember(rootPath) { mutableStateOf(rootPath) }
            OutlinedTextField(
                value = rootDraft,
                onValueChange = { rootDraft = it },
                label = { Text("Music folder") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (rootDraft != rootPath) {
                Button(
                    onClick = {
                        app.settings.setMusicRootPath(rootDraft)
                        scope.launch { app.rescanAndPublish() }
                    },
                    modifier = Modifier.padding(top = 8.dp)
                ) { Text("Save and rescan") }
            }
            Text(
                "${tracks.size} tracks indexed",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 12.dp)
            )
            Button(
                onClick = { scope.launch { app.rescanAndPublish() } },
                enabled = !scanning,
                modifier = Modifier.padding(top = 8.dp)
            ) { Text(if (scanning) "Scanning…" else "Rescan library") }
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
            valueRange = -15f..15f,
            steps = 59,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
