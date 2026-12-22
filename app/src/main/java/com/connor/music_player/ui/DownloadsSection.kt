package com.connor.music_player.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.connor.music_player.App
import com.connor.music_player.data.DownloadRecord
import com.connor.music_player.data.DownloadStatus
import com.connor.music_player.data.formatDownloadSize

/**
 * The Downloads section inside Settings, modeled on Movie Player's
 * DownloadsUi rows: every current queue record with its track name,
 * its status, and its progress. Failed records show their error text
 * raw. When nothing is queued or downloading, the section says so
 * plainly.
 */
@Composable
fun DownloadsQueueSection() {
    val app = App.get()
    val records by app.downloadQueue.records.collectAsState()
    if (records.isEmpty()) {
        Text(
            "No downloads queued.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp)
        )
        return
    }
    Column(Modifier.padding(top = 8.dp)) {
        records.forEach { record ->
            DownloadRecordRow(record)
        }
    }
}

@Composable
private fun DownloadRecordRow(record: DownloadRecord) {
    val app = App.get()
    val queue = app.downloadQueue
    val waiting = queue.waitingForWifi(record)
    val progress = if (record.size > 0) {
        (record.bytesDone.toFloat() / record.size).coerceIn(0f, 1f)
    } else 0f
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                record.title.ifBlank { record.name },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    record.status == DownloadStatus.FAILED ->
                        record.error ?: "Download failed"
                    waiting -> "Waiting for Wi-Fi"
                    record.status == DownloadStatus.DOWNLOADING ->
                        "Downloading ${formatDownloadSize(record.bytesDone)} of " +
                            formatDownloadSize(record.size)
                    record.status == DownloadStatus.PAUSED ->
                        "Paused at ${formatDownloadSize(record.bytesDone)} of " +
                            formatDownloadSize(record.size)
                    else -> "Queued, ${formatDownloadSize(record.size)}"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (record.status == DownloadStatus.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            if (record.status == DownloadStatus.DOWNLOADING ||
                record.status == DownloadStatus.QUEUED ||
                record.status == DownloadStatus.PAUSED
            ) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        when (record.status) {
            DownloadStatus.DOWNLOADING -> IconButton(
                onClick = { queue.pause(record.relPath) }
            ) { Icon(Icons.Filled.Pause, contentDescription = "Pause") }
            DownloadStatus.QUEUED -> {
                if (waiting) {
                    TextButton(onClick = { queue.downloadNow(record.relPath) }) {
                        Text("Download now")
                    }
                }
                IconButton(onClick = { queue.pause(record.relPath) }) {
                    Icon(Icons.Filled.Pause, contentDescription = "Pause")
                }
            }
            DownloadStatus.PAUSED, DownloadStatus.FAILED -> IconButton(
                onClick = { queue.resume(record.relPath) }
            ) { Icon(Icons.Filled.PlayArrow, contentDescription = "Resume") }
        }
        IconButton(onClick = { queue.cancel(record.relPath) }) {
            Icon(Icons.Filled.Close, contentDescription = "Cancel download")
        }
    }
}
