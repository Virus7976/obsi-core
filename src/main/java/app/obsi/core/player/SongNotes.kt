package app.obsi.core.player

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Highlight
import app.obsi.core.data.Transcripts
import androidx.compose.foundation.lazy.LazyItemScope
import java.util.UUID

/**
 * For a song, or anything with no transcript: write notes while it plays. Each note keeps the time
 * it was started, and goes into the Obsidian note with the other highlights.
 */
@Composable
fun SongNotes(
    itemId: String,
    highlights: List<Highlight>,
    /** The colour a new note starts with. */
    highlightColor: Int,
    /** The heading, like "No captions for this one". */
    heading: String,
    now: () -> Double,
    onSeek: (Double) -> Unit,
    /** Changes the item's highlights in the library. */
    edit: ((List<Highlight>) -> List<Highlight>) -> Unit,
    /** Under the notes: how to get a transcript after all. */
    footer: @Composable LazyItemScope.() -> Unit,
) {
    var text by remember(itemId) { mutableStateOf("") }
    // The note belongs to the moment you started writing, not the moment you press Add.
    var stamp by remember(itemId) { mutableStateOf<Double?>(null) }
    val nowSec = now()
    val at = stamp ?: nowSec

    fun add(note: String, t: Double) {
        val h = Highlight(UUID.randomUUID().toString(), t, t, "", note.trim(), highlightColor, createdAt = System.currentTimeMillis())
        edit { it + h }
        text = ""
        stamp = null
    }

    val notes = highlights.sortedBy { it.startSec }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("intro") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(heading, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Write what you notice as it plays. Each note keeps its time, and goes into your Obsidian note when you save.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item("compose") {
            Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = text,
                        onValueChange = { v ->
                            if (text.isEmpty() && v.isNotEmpty()) stamp = nowSec
                            if (v.isEmpty()) stamp = null
                            text = v
                        },
                        label = { Text("Note at ${Transcripts.formatTime(at)}") },
                        minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = text.isNotBlank(), onClick = { add(text, at) }, shapes = ButtonDefaults.shapes()) { Text("Add note") }
                        FilledTonalButton(onClick = { add("", nowSec) }, shapes = ButtonDefaults.shapes()) { Text("Mark ${Transcripts.formatTime(nowSec)}") }
                    }
                }
            }
        }
        items(notes, key = { "n" + it.id }) { h ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable { onSeek(h.startSec) }.padding(vertical = 6.dp),
                verticalAlignment = androidx.compose.ui.Alignment.Top,
            ) {
                Text(
                    Transcripts.formatTime(h.startSec), Modifier.padding(end = 12.dp, top = 2.dp),
                    style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    h.note.ifBlank { "Marked" }, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                    color = if (h.note.isBlank()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                )
                IconButton(onClick = { edit { list -> list.filterNot { it.id == h.id } } }, Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Close, "Delete note", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                }
            }
        }
        item("retry") { footer() }
    }
}
