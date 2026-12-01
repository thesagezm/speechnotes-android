package com.speechnotes.app.ui.books

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * What the reader selected in the web surface: the passage itself, the text
 * of the block it sits in, and the passage's start offset inside that block.
 *
 * The block is what makes "read from here" possible — it is the unit the
 * speech extraction keeps as one paragraph, so the offset can be mapped
 * onto the chapter's speech text (iOS `BookSelection`).
 */
internal data class ReaderSelection(
    val selectedText: String,
    val blockText: String,
    val blockOffset: Int,
)

/**
 * The reader's selection action bar — Android's half of iOS's native
 * selection menu (BookWebView.swift's `UIEditMenuInteraction`, which carries
 * "Read from here" + Copy).
 *
 * WHY A BAR AND NOT THE PLATFORM MENU: the WebView's own text-selection
 * action mode cannot be extended from the public SDK —
 * `WebView.setCustomSelectionActionModeCallback` is a HIDDEN (`@hide`)
 * platform API, so there is no supported way to add an item to the menu
 * Android raises on a long press. The app therefore raises its OWN action
 * bar while a selection is live: the same affordance, one UI instead of two,
 * and no hidden-API dependency. The platform's own Copy/Share toolbar stays
 * exactly where it was.
 */
@Composable
internal fun ReaderSelectionBar(
    selection: ReaderSelection,
    onReadFromHere: () -> Unit,
    onCopy: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            // What will be read — the user must see the passage they picked.
            Text(
                text = selection.selectedText.replace(Regex("\\s+"), " ").trim(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(onClick = onReadFromHere) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text("Read from here", Modifier.padding(start = 6.dp))
                }
                if (onCopy != null) {
                    TextButton(onClick = onCopy) { Text("Copy") }
                }
            }
        }
    }
}

/** Copies a passage to the clipboard (the selection bar's Copy row). */
internal fun copySelectionToClipboard(context: Context, text: String) {
    if (text.isBlank()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("Speechnotes", text))
}
