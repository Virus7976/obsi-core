package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Omni

/*
 * Small sheet steps for editing highlights outside the reader: their note, their tags, and picking
 * many things from a long list. Every list here is fuzzy, like Obsidian's quick switcher.
 */

/** Sends [text] to another app, as plain text. */
fun shareText(context: android.content.Context, text: String, subject: String = "") {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
        .putExtra(android.content.Intent.EXTRA_TEXT, text)
        .apply { if (subject.isNotBlank()) putExtra(android.content.Intent.EXTRA_SUBJECT, subject) }
    runCatching {
        context.startActivity(android.content.Intent.createChooser(send, "Share").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** A highlight as a quote to copy or send: its words (or note), then where it is from. */
fun quoteText(words: String, title: String, place: String): String =
    "> " + words.trim().replace("\n", "\n> ") + "\n— " + listOf(title, place).filter { it.isNotBlank() }.joinToString(", ")

/** [items] that match [query], best first, with the letters that matched in each title. Empty query: all of them. */
internal fun fuzzyPick(items: List<PickItem>, query: String): List<Pair<PickItem, List<Int>>> {
    val q = query.trim()
    if (q.isEmpty()) return items.map { it to emptyList() }
    val tokens = q.split(' ').filter { it.isNotEmpty() }
    return items.mapNotNull { item ->
        var score = 0.0
        var at: List<Int> = emptyList()
        for (t in tokens) {
            val f = Omni.fuzzy(item.title, t) ?: Omni.fuzzy(item.subtitle, t)?.let { Omni.Fuzzy(it.score * 0.5, emptyList()) } ?: return@mapNotNull null
            score += f.score
            if (tokens.size == 1) at = f.at
        }
        Triple(item, at, score)
    }.sortedByDescending { it.third }.map { it.first to it.second }
}

/** A search box that takes the keyboard once the sheet is open. */
@Composable
private fun PickSearch(value: TextFieldValue, onChange: (TextFieldValue) -> Unit, placeholder: String, onDone: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(350); runCatching { focus.requestFocus() } }
    OutlinedTextField(
        value = value, onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).focusRequester(focus),
        singleLine = true,
        placeholder = { Text(placeholder) },
        leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (value.text.isNotEmpty()) IconButton(onClick = { onChange(TextFieldValue("")) }) { Icon(Icons.Rounded.Close, "Clear") } },
        shape = RoundedCornerShape(50),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
    )
}

@Composable
private fun PickLine(title: androidx.compose.ui.text.AnnotatedString, subtitle: String, picked: Boolean, onClick: () -> Unit, lead: (@Composable () -> Unit)? = null) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 1.dp).clip(RoundedCornerShape(16.dp))
            .background(if (picked) scheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        lead?.invoke()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (picked) Icon(Icons.Rounded.Check, "Picked", tint = scheme.primary, modifier = Modifier.padding(start = 8.dp))
    }
}

/**
 * Pick any number of [items], found by typing a few letters. A tap turns one on or off; [onChange] gets
 * the new set at once. Clear turns them all off.
 */
@Composable
fun MultiPickPanel(
    title: String,
    items: List<PickItem>,
    picked: Set<String>,
    onChange: (Set<String>) -> Unit,
    onDone: () -> Unit,
    placeholder: String = "Type to find",
) {
    var query by remember { mutableStateOf(TextFieldValue("")) }
    val shown = remember(items, query.text) { fuzzyPick(items, query.text) }
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().navigationBarsPadding()) {
        SheetHeader(
            title, modifier = Modifier.padding(start = 22.dp, end = 12.dp),
            trailing = {
                Row {
                    if (picked.isNotEmpty()) TextButton(onClick = { onChange(emptySet()) }) { Text("Clear") }
                    TextButton(onClick = onDone) { Text("Done") }
                }
            },
        )
        PickSearch(query, { query = it }, placeholder) {
            shown.firstOrNull()?.let { (item, _) -> onChange(if (item.id in picked) picked - item.id else picked + item.id); query = TextFieldValue("") }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            if (shown.isEmpty()) item { Text("Nothing matches \"${query.text.trim()}\".", Modifier.padding(24.dp), color = scheme.onSurfaceVariant) }
            items(shown, key = { it.first.id }) { (item, at) ->
                val on = item.id in picked
                PickLine(marked(item.title, at, scheme.primary), item.subtitle, on, onClick = { onChange(if (on) picked - item.id else picked + item.id) })
            }
        }
    }
}

/**
 * The tags of one highlight, or tags to add to many. The ones on it show as chips (tap one to take it off);
 * the box finds tags you used before, fuzzy, or makes a new one.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagsPanel(
    title: String,
    initial: List<String>,
    known: List<String>,
    onDone: (List<String>) -> Unit,
    onBack: (() -> Unit)? = null,
) {
    var tags by remember { mutableStateOf(initial) }
    var query by remember { mutableStateOf(TextFieldValue("")) }
    val scheme = MaterialTheme.colorScheme
    fun clean(raw: String) = raw.trim().removePrefix("#").replace(' ', '-')
    fun add(raw: String) {
        val t = clean(raw)
        if (t.isNotEmpty() && tags.none { it.equals(t, true) }) tags = tags + t
        query = TextFieldValue("")
    }
    val typed = clean(query.text)
    val ideas = remember(known, tags, typed) { suggestFor(known.filter { k -> tags.none { it.equals(k, true) } }, typed, 30) }
    val isNew = typed.isNotEmpty() && known.none { it.equals(typed, true) } && tags.none { it.equals(typed, true) }
    Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().navigationBarsPadding()) {
        SheetHeader(
            title, onBack = onBack, modifier = Modifier.padding(start = if (onBack != null) 4.dp else 22.dp, end = 12.dp),
            trailing = { TextButton(onClick = { if (typed.isNotEmpty()) add(typed); onDone(tags) }) { Text("Done") } },
        )
        if (tags.isNotEmpty()) FlowRow(
            Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tags.forEach { t ->
                InputChip(
                    selected = false, onClick = { tags = tags - t },
                    label = { Text("#$t") }, trailingIcon = { Icon(Icons.Rounded.Close, "Remove $t", Modifier.size(16.dp)) },
                )
            }
        }
        PickSearch(query, { query = it }, "Find or add a tag") { ideas.firstOrNull()?.let { add(it) } ?: add(typed) }
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(ideas, key = { "t$it" }) { t ->
                val at = if (typed.isEmpty()) emptyList() else Omni.fuzzy(t, typed)?.at.orEmpty()
                PickLine(marked("#$t", at.map { it + 1 }, scheme.primary), "", false, onClick = { add(t) })
            }
            if (isNew) item("new") {
                PickLine(androidx.compose.ui.text.AnnotatedString("Add #$typed"), "New tag", false, onClick = { add(typed) }, lead = {
                    Icon(Icons.Rounded.Add, null, Modifier.padding(end = 12.dp), tint = scheme.primary)
                })
            }
        }
    }
}

/** A highlight's note, to write or change. Empty takes the note away. */
@Composable
fun NotePanel(initial: String, onSave: (String) -> Unit, onBack: (() -> Unit)? = null) {
    var field by androidx.compose.runtime.saveable.rememberSaveable(initial, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(initial, TextRange(initial.length))) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(350); runCatching { focus.requestFocus() } }
    Column(
        Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(start = 8.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SheetHeader(if (initial.isBlank()) "Add a note" else "Edit note", onBack = onBack)
        ObsiField(
            value = field, onValueChange = { field = it }, label = "Note",
            modifier = Modifier.padding(start = 12.dp).focusRequester(focus),
            placeholder = "Leave it empty to take the note away", singleLine = false, minLines = 3, maxLines = 10,
        )
        PillButton(
            "Save", { onSave(field.text.trim()) }, Modifier.fillMaxWidth().padding(start = 12.dp),
            enabled = field.text.trim() != initial.trim(),
        )
    }
}
