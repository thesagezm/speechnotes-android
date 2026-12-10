package com.speechnotes.app.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.speechnotes.app.data.DownloadState
import com.speechnotes.app.data.SpeechnotesViewModel

/**
 * The OCR models' row — one place, two surfaces: the Models card in
 * Settings and the PDF reader's Contents sheet, right next to the
 * Force-OCR switch (the one place where "is this document a scan" is the
 * question being asked).
 *
 * The row says which engine reads a page right now: RapidOCR when its
 * graphs are installed, the bundled ML Kit reader otherwise. ML Kit is
 * Latin-only and slow on scans; the graphs are the answer to that.
 */
@Composable
fun OcrModelRow(vm: SpeechnotesViewModel, showEngine: Boolean = true) {
    val state by vm.models.ocrState.collectAsState()

    ListItem(
        headlineContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Default.CloudDownload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.size(8.dp))
                Text("OCR — scanned PDFs", style = MaterialTheme.typography.bodyLarge)
            }
        },
        supportingContent = {
            when (val s = state) {
                is DownloadState.Downloading ->
                    "Downloading… ${(s.progress * 100).toInt()}%"
                is DownloadState.Failed -> s.message
                is DownloadState.Ready ->
                    if (showEngine) "Ready — RapidOCR reads pages, fully offline"
                    else "Ready — fully offline"
                DownloadState.NotDownloaded ->
                    if (showEngine) "Not downloaded — ML Kit reads pages meanwhile"
                    else "Not downloaded"
            }
        },
        trailingContent = {
            when (val s = state) {
                is DownloadState.NotDownloaded -> {
                    Button(onClick = { vm.downloadOcrModels() }) { Text("Download") }
                }
                is DownloadState.Downloading -> {
                    LinearProgressIndicator(
                        progress = { s.progress.toFloat() },
                        modifier = Modifier.size(56.dp, 8.dp),
                    )
                }
                is DownloadState.Failed -> {
                    OutlinedButton(onClick = { vm.downloadOcrModels() }) { Text("Retry") }
                }
                is DownloadState.Ready -> {
                    OutlinedButton(onClick = { vm.deleteOcrModels() }) { Text("Delete") }
                }
            }
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}
