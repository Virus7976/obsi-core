package app.obsi.core.player

import androidx.compose.foundation.combinedClickable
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
import androidx.compose.runtime.derivedStateOf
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
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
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
    /** Called after a note was deleted, so the app can offer Undo. Null deletes with no offer. */
    onDeleted: ((Highlight) -> Unit)? = null,
    /** Under the notes: how to get a transcript after all. */
    footer: @Composable LazyItemScope.() -> Unit,
) {
    var text by remember(itemId) { mutableStateOf("") }
    // The note belongs to the moment you started writing, not the moment you press Add.
    var stamp by remember(itemId) { mutableStateOf<Double?>(null) }
    // A note held down is being changed: the box holds its text and Save puts it back in its place.
    var editing by remember(itemId) { mutableStateOf<String?>(null) }

    fun add(note: String, t: Double) {
        val id = editing
        if (id != null) edit { list -> list.map { if (it.id == id) it.copy(note = note.trim()) else it } }
        else {
            val h = Highlight(UUID.randomUUID().toString(), t, t, "", note.trim(), highlightColor, createdAt = System.currentTimeMillis())
            edit { it + h }
        }
        text = ""
        stamp = null
        editing = null
    }

    val notes = remember(highlights) { highlights.sortedBy { it.startSec } }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 120.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("intro") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(heading, style = MaterialTheme.typography.titleMedium)
                Text(
                    "Write what you notice as it plays. Each note keeps its time, and goes into your Obsidian note when you save. Hold a note to change it.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item("compose") {
            Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val editingAt = editing?.let { id -> highlights.firstOrNull { it.id == id }?.startSec }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { v ->
                            if (text.isEmpty() && v.isNotEmpty() && editing == null) stamp = now()
                            if (v.isEmpty() && editing == null) stamp = null
                            text = v
                        },
                        label = { NoteTimeLabel(editingAt ?: stamp, now) },
                        minLines = 2, maxLines = 6, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = text.isNotBlank() || editing != null, onClick = { add(text, stamp ?: now()) }, shapes = ButtonDefaults.shapes()) {
                            Text(if (editing != null) "Save" else "Add note")
                        }
                        if (editing != null) TextButton(onClick = { editing = null; text = ""; stamp = null }) { Text("Cancel") }
                        else FilledTonalButton(onClick = { add("", now()) }, shapes = ButtonDefaults.shapes()) { MarkLabel(now) }
                    }
                }
            }
        }
        items(notes, key = { "n" + it.id }) { h ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                    .combinedClickable(
                        onClickLabel = "Play from here",
                        onLongClickLabel = "Change this note",
                        onLongClick = { editing = h.id; text = h.note; stamp = h.startSec },
                        onClick = { onSeek(h.startSec) },
                    )
                    .padding(vertical = 6.dp),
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
                IconButton(onClick = {
                    if (editing == h.id) { editing = null; text = ""; stamp = null }
                    edit { list -> list.filterNot { it.id == h.id } }
                    onDeleted?.invoke(h)
                }, Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.Close, "Delete note", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
                }
            }
        }
        item("retry") { footer() }
    }
}

/** "Note at 1:23". Only this label follows the clock, so the list does not redraw every tick. */
@Composable
private fun NoteTimeLabel(fixed: Double?, now: () -> Double) {
    val at = fixed ?: wholeSecond(now)
    Text("Note at ${Transcripts.formatTime(at)}")
}

/** "Mark 1:23", for the button that keeps this second. */
@Composable
private fun MarkLabel(now: () -> Double) {
    Text("Mark ${Transcripts.formatTime(wholeSecond(now))}")
}

/** The time read in whole seconds, so the label redraws once a second, not every tick. */
@Composable
private fun wholeSecond(now: () -> Double): Double {
    val sec by remember(now) { derivedStateOf { kotlin.math.floor(now()) } }
    return sec
}
