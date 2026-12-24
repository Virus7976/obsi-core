package app.obsi.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.ai.Ai
import app.obsi.core.ai.AiAuto
import app.obsi.core.ai.AutoTags
import app.obsi.core.ai.TagIdeas
import kotlinx.coroutines.launch

/**
 * A few tags for [text] and your [note] read together, your own tags first; tap one to add it.
 * Settings › AI service › Tag ideas decides how: "By themselves" asks quietly once you stop
 * [writing], "When I tap" shows a small "Suggest tags" chip, and only while the tag field is [open].
 *
 * With Auto on (Settings › AI service, [AiAuto]) and [onAutoAdd] given, the ideas are not chips to tap: they are
 * added by themselves, once, and a quiet "Added #a #b · Undo" line says so. [onUndo] takes them back, and those
 * tags are never added by themselves again for this quote.
 * Shows nothing when no AI works right now, online or on the phone.
 */
@Composable
fun TagIdeasRow(
    text: String, known: List<String>, current: List<String>, onAdd: (String) -> Unit,
    modifier: Modifier = Modifier, open: Boolean = true, note: String = "", writing: Boolean = false,
    /** Adds several tags in one change. Given together with [onUndo], Auto adds the ideas by itself. */
    onAutoAdd: ((List<String>) -> Unit)? = null,
    onUndo: ((List<String>) -> Unit)? = null,
    /**
     * The library item this sheet edits, when it is one. Tags [app.obsi.core.ai.AutoTags] added to it in the
     * background show here once, as "Added #a #b · Undo", the same as tags Auto adds while the sheet is open.
     */
    itemId: String? = null,
) {
    val ctx = LocalContext.current
    val ai by remember { Ai.store(ctx) }.state.collectAsState()
    val usable by Ai.usable.collectAsState()
    if (!usable || text.isBlank()) return
    val adds = AiAuto.tagsAdded(ai) && onAutoAdd != null && onUndo != null
    val auto = AiAuto.tagsBySelf(ai)
    // What Auto added here, shown under the tags with Undo until the sheet closes.
    // Tags added in the background (AutoTags) start it off, once: the next time the sheet opens they are just tags.
    var added by remember(text, itemId) {
        mutableStateOf(
            itemId?.takeUnless { AutoTags.shown(ctx, it) }
                ?.let { id -> AutoTags.addedTo(ctx, id).filter { t -> current.any { it.equals(t, true) } } }.orEmpty(),
        )
    }
    LaunchedEffect(itemId) { if (itemId != null && added.isNotEmpty()) AutoTags.markShown(ctx, itemId) }
    val scheme = MaterialTheme.colorScheme
    val addedLine: @Composable () -> Unit = {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Text(
                AiAuto.addedLine(added), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
            )
            TextButton(onClick = {
                val back = added
                added = emptyList()
                TagIdeas.markUndone(ctx, text, back)
                itemId?.let { AutoTags.forget(ctx, it) }
                onUndo?.invoke(back)
            }) { Text("Undo") }
        }
    }
    if (!auto && !open) { if (added.isNotEmpty()) addedLine(); return }
    // While the note is being typed, nothing is asked and nothing shows: half a thought gets bad tags.
    if (auto && writing) { if (added.isNotEmpty()) addedLine(); return }
    val scope = rememberCoroutineScope()
    var ideas by remember(text, note) { mutableStateOf(TagIdeas.cached(ctx, text, note, itemId.orEmpty())) }
    var busy by remember(text, note) { mutableStateOf(false) }
    var failed by remember(text, note) { mutableStateOf(false) }
    val now by rememberUpdatedState(current)
    val put by rememberUpdatedState(onAutoAdd)
    fun ask() {
        if (busy) return
        busy = true; failed = false
        scope.launch {
            // Finishes and is kept even if the sheet closes, so the same question is never paid for twice.
            runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { TagIdeas.suggest(ctx, text, known, note, itemId = itemId.orEmpty()) } }
                .onSuccess { ideas = it }.onFailure { failed = true }
            busy = false
        }
    }
    // By themselves: asked once, after a short wait, so tapping into the note first sends nothing.
    // A failure waits for a tap, so it never retries on its own.
    // With no note yet, it waits longer: people usually start to write one first.
    LaunchedEffect(text, note, auto) { if (auto && ideas == null) { kotlinx.coroutines.delay(if (note.isBlank()) 4000 else 1500); ask() } }
    // Auto: the ideas go straight onto the item, once per quote and note, never one that was undone.
    LaunchedEffect(ideas, adds) {
        val got = ideas ?: return@LaunchedEffect
        if (!adds || TagIdeas.autoDone(ctx, text, note)) return@LaunchedEffect
        val list = AiAuto.toAdd(got, now + TagIdeas.undone(ctx, text), known)
        TagIdeas.markAutoDone(ctx, text, note)
        if (list.isEmpty()) return@LaunchedEffect
        put?.invoke(list)
        added = (added + list).distinctBy { it.lowercase() }
    }
    // Only Auto or the background fill [added], so this is the Auto line, whichever added them.
    if (added.isNotEmpty()) { addedLine(); return }
    val left = ideas?.filter { i -> current.none { it.equals(i, true) } }
    if (auto && left != null && left.isEmpty()) return
    // By themselves and nothing came back (no internet, no model on the phone): show nothing. Settings › AI says why.
    if (auto && left == null && !busy) return
    // Auto adds quietly: no "Tag ideas" chip while it asks.
    if (adds && left == null) return

    LazyRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (left == null) item(key = "ask") {
            AssistChip(
                onClick = { ask() },
                label = { Text(if (failed) "Try again" else if (busy && auto) "Tag ideas" else "Suggest tags") },
                leadingIcon = if (busy) ({ CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) }) else null,
            )
        } else items(left, key = { "idea$it" }) { t ->
            FilterChip(
                selected = false, onClick = { onAdd(t) },
                label = { Text("#$t", color = if (known.any { it.equals(t, true) }) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary) },
            )
        }
    }
}
