package app.obsi.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import app.obsi.core.ObsiHost
import app.obsi.core.data.CardsNote
import app.obsi.core.data.VocabWord
import app.obsi.core.data.Vocabulary
import app.obsi.core.obsidian.ObsiFolder

/**
 * Add to Review by hand, like Anki's Add. Word: type it, see its meaning, save it. Card: a front and a back.
 * Quote: the words and where they are from. The sheet stays open, so you can add many in a row.
 */
@Composable
fun AddCardSheet(onDismiss: () -> Unit, onOpenUrl: (String) -> Unit, startWith: String = "word") {
    val ctx = LocalContext.current
    val vocab = remember { Vocabulary.get(ctx) }
    val scheme = MaterialTheme.colorScheme
    var kind by rememberSaveable { mutableStateOf(startWith) }
    var front by rememberSaveable { mutableStateOf("") }
    var back by rememberSaveable { mutableStateOf("") }
    var said by remember { mutableStateOf("") }
    var lookUp by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(kind) { said = ""; runCatching { focus.requestFocus() } }

    fun add() {
        val f = front.trim().replace(Regex("\\s+"), " ")
        if (f.isBlank()) return
        if (kind == "word") { lookUp = f; return }
        val have = vocab.get(f)
        if (have != null) { said = "You already have this one."; return }
        vocab.put(
            if (kind == "card") VocabWord(f, "learning", meaning = back.trim(), app = app.obsi.core.Brand.app.title, kind = "card")
            else VocabWord(f, "learning", source = back.trim(), app = app.obsi.core.Brand.app.title, kind = "quote"),
        )
        front = ""; back = ""
        said = "Added. It comes up in Review."
        runCatching { focus.requestFocus() }
    }

    SmoothSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding().padding(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
            Text("Add to Review", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("word" to "Word", "card" to "Card", "quote" to "Quote").forEach { (id, label) ->
                    FilterChip(selected = kind == id, onClick = { kind = id }, label = { Text(label) })
                }
            }
            Spacer(Modifier.height(12.dp))
            val (first, second) = when (kind) {
                "word" -> "Word" to null
                "card" -> "Front" to "Back"
                else -> "Quote" to "From (optional)"
            }
            OutlinedTextField(
                front, { front = it; said = "" }, Modifier.fillMaxWidth().focusRequester(focus),
                label = { Text(first) }, singleLine = kind == "word", minLines = if (kind == "word") 1 else 2,
                keyboardOptions = KeyboardOptions(
                    capitalization = if (kind == "word") KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                    imeAction = if (kind == "word") ImeAction.Search else ImeAction.Default,
                ),
                keyboardActions = KeyboardActions(onSearch = { add() }),
            )
            if (second != null) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    back, { back = it; said = "" }, Modifier.fillMaxWidth(), label = { Text(second) },
                    minLines = if (kind == "card") 2 else 1,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = ::add, enabled = front.isNotBlank() && (kind != "card" || back.isNotBlank()),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(if (kind == "word") "Look up" else if (kind == "card") "Add card" else "Add quote") }
            if (said.isNotBlank()) Text(said, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = scheme.primary)
            Spacer(Modifier.height(16.dp))
            val s = (ctx.applicationContext as? ObsiHost)?.settings?.value
            val where = CardsNote.path(s?.let { ObsiFolder.root(it) } ?: ObsiFolder.DEFAULT)
            Text(
                "On a computer, write cards in $where. A line like Front :: Back is a card. A line that starts with > is a quote.",
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
        }
    }
    lookUp?.let { w ->
        LookupSheet(w, onOpenUrl = onOpenUrl, onDismiss = { lookUp = null; if (vocab.get(w) != null) { front = ""; said = "Saved. It comes up in Review." } })
    }
}

/** Change or delete a card or quote you wrote. */
@Composable
fun EditCardDialog(card: VocabWord, onDismiss: () -> Unit, onDeleted: () -> Unit = {}) {
    val ctx = LocalContext.current
    val vocab = remember { Vocabulary.get(ctx) }
    val quote = card.kind == "quote"
    var front by remember(card.key) { mutableStateOf(card.word) }
    var back by remember(card.key) { mutableStateOf(if (quote) card.source else card.meaning) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (quote) "Edit quote" else "Edit card") },
        text = {
            Column {
                OutlinedTextField(front, { front = it }, Modifier.fillMaxWidth(), label = { Text(if (quote) "Quote" else "Front") }, minLines = 2)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(back, { back = it }, Modifier.fillMaxWidth(), label = { Text(if (quote) "From" else "Back") }, minLines = if (quote) 1 else 2)
            }
        },
        confirmButton = {
            TextButton(enabled = front.isNotBlank(), onClick = {
                val f = front.trim()
                val next = if (quote) card.copy(word = f, source = back.trim()) else card.copy(word = f, meaning = back.trim())
                // A new front is a new key: the old one goes, the schedule stays with the card.
                if (next.key != card.key) vocab.remove(card.word)
                vocab.put(next)
                onDismiss()
            }) { Text("Save") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { vocab.remove(card.word); onDeleted(); onDismiss() }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}
