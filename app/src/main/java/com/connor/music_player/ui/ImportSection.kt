package com.connor.music_player.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.connor.music_player.App
import com.connor.music_player.data.ConnectionTest
import com.connor.music_player.data.ImportBundle
import com.connor.music_player.data.ImportSectionResult
import com.connor.music_player.data.InvalidBundleException
import com.connor.music_player.data.AdbImport
import com.connor.music_player.data.SettingsImport
import com.connor.music_player.data.WrongAppException
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.text.font.FontWeight

/**
 * Settings import: pick (or be handed) a settings bundle from the
 * synced settings folder, see which sections it fills, approve once,
 * and the values land through the same store the settings page saves
 * with (the password Keystore-encrypted through it). The sync section
 * is then probed and the raw outcome shown — the same request the
 * Test connection button makes.
 *
 * Values are never displayed: the summary names fields, the result
 * names the section. One approval tap stands between the file and
 * the store, and a bundle addressed to another app is refused
 * outright.
 */
@Composable
fun ImportSection(pendingUri: String? = null) {
    val context = LocalContext.current
    val app = App.get()
    val scope = rememberCoroutineScope()

    var bundle by remember { mutableStateOf<ImportBundle?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var applying by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<ImportSectionResult>?>(null) }

    fun loadBundle(uri: Uri) {
        scope.launch {
            try {
                val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)
                        ?.bufferedReader()?.use { it.readText() }
                        ?: throw InvalidBundleException("Could not read the selected file.")
                }
                val parsed = SettingsImport.parse(text)
                error = null
                results = null
                bundle = parsed
            } catch (e: WrongAppException) {
                bundle = null
                results = null
                error = e.message
            } catch (e: Exception) {
                bundle = null
                results = null
                error = e.message ?: e.toString()
            }
        }
    }

    // A bundle opened from outside (the synced folder's file browser →
    // open with this app) arrives as the pending Uri; take it once.
    LaunchedEffect(pendingUri) {
        if (!pendingUri.isNullOrBlank()) {
            loadBundle(Uri.parse(pendingUri))
        }
    }

    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) loadBundle(uri) }

    Text("Import settings", style = MaterialTheme.typography.titleMedium)
    Spacer(Modifier.height(4.dp))
    Text(
        "Fill the sync section from a settings file in your synced " +
            "folder. You approve what it changes before anything is written.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(8.dp))

    // The ADB pairing: when allowed, an adb shell can apply a bundle
    // for this app without the tap (data/AdbImport.kt). Toggled here
    // so it can also be revoked without touching app data.
    var adbAllowed by remember { mutableStateOf(AdbImport.approved(context)) }
    Spacer(Modifier.height(4.dp))
    Row {
        Text(
            "ADB import: " + if (adbAllowed) "always allowed" else "asks every time",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
        )
        Text(
            if (adbAllowed) "Revoke" else "Allow",
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .clickable {
                    AdbImport.setApproved(context, !adbAllowed)
                    adbAllowed = !adbAllowed
                }
                .padding(vertical = 8.dp, horizontal = 4.dp),
        )
    }

    if (bundle == null && error == null && results == null) {
        Text(
            "Choose settings file",
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable {
                    picker.launch(
                        arrayOf("*/*")
                    )
                }
                .padding(vertical = 8.dp, horizontal = 4.dp),
        )
    }

    bundle?.let { parsed ->
        Spacer(Modifier.height(4.dp))
        val sections = parsed.fields.mapNotNull { SettingsImport.FIELD_SECTIONS[it.key] }
            .distinct()
        if (sections.isNotEmpty()) {
            Text(
                "Fills: " + sections.joinToString(", "),
                style = MaterialTheme.typography.bodySmall,
            )
            val skipped = parsed.fields.keys.filter { it !in SettingsImport.FIELD_SECTIONS }
            if (skipped.isNotEmpty()) {
                Text(
                    "Not used by this app: " + skipped.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Text(
                "No fields this app uses.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                if (applying) return@Button
                applying = true
                scope.launch {
                    val b = bundle
                    if (b != null) {
                        val appliedFields = SettingsImport.apply(b, app.settings)
                        val s = app.settings
                        val outcomes = mutableListOf<ImportSectionResult>()
                        if ("Playback sync" in appliedFields.map { SettingsImport.FIELD_SECTIONS[it] }) {
                            val detail = if (s.couchUrl.value.isBlank() || s.couchDbName.value.isBlank() ||
                                s.couchUser.value.isBlank() || s.couchPassword.value.isBlank()
                            ) {
                                "Failed: server URL, database, username, and password are all needed."
                            } else {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    ConnectionTest.couch(
                                        s.couchUrl.value, s.couchDbName.value,
                                        s.couchUser.value, s.couchPassword.value,
                                    )
                                }
                            }
                            outcomes.add(
                                ImportSectionResult("Playback sync", detail.startsWith("OK"), detail)
                            )
                        }
                        // The Ask agent section probes the same way its
                        // own Test connection button does, only when the
                        // bundle actually filled it.
                        if ("Ask agent" in appliedFields.map { SettingsImport.FIELD_SECTIONS[it] }) {
                            val detail = com.connor.music_player.data.testAgentConnection(
                                s.agentUrl.value, s.agentToken.value,
                            )
                            outcomes.add(
                                ImportSectionResult("Ask agent", detail.startsWith("OK"), detail)
                            )
                        }
                        results = outcomes
                        bundle = null
                    }
                    applying = false
                }
            },
            enabled = !applying && sections.isNotEmpty(),
        ) { Text(if (applying) "Importing…" else "Import") }
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = {
            bundle = null
            error = null
        }) { Text("Cancel") }
    }

    error?.let { message ->
        Spacer(Modifier.height(4.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }

    results?.let { lines ->
        Spacer(Modifier.height(8.dp))
        Column {
            lines.forEach { line ->
                Text(
                    "${line.section}: ${line.detail.replace("\n", " | ")}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = if (line.ok) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.error,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "Choose another settings file",
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable {
                    picker.launch(
                        arrayOf("*/*")
                    )
                }
                .padding(vertical = 8.dp, horizontal = 4.dp),
        )
    }
}
