package app.obsi.core.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.obsi.core.ai.Ai
import app.obsi.core.ai.AiAuto
import app.obsi.core.ai.FillIn
import kotlinx.coroutines.launch

/** Only fields that hold words, or a list of words (like Topics), get it: not tags, dates, numbers or checkboxes. */
fun canFillIn(name: String, type: String): Boolean =
    type in setOf("", "text", "multitext") && !name.equals("tags", true) && !name.equals("aliases", true)

/**
 * Under a field you fill when you save, like "Big Idea". "When I tap" shows a small Write it for me
 * button while the field is empty. "By themselves" (or Auto, [AiAuto]) writes an empty field once, from your
 * highlights, and shows Undo under it while the text is the one it wrote. After Undo, Write it for me is back.
 * Shows nothing when no AI works right now.
 */
@Composable
fun FillInRow(field: String, value: String, vars: Map<String, String>, onFill: (String) -> Unit, modifier: Modifier = Modifier, list: Boolean = false) {
    val ctx = LocalContext.current
    val ai by remember { Ai.store(ctx) }.state.collectAsState()
    val usable by Ai.usable.collectAsState()
    if (!usable) return
    val auto = AiAuto.fillsBySelf(ai)
    val title = vars["title"].orEmpty()
    val highlights = vars["highlights"].orEmpty()
    val now by rememberUpdatedState(value)
    val fill by rememberUpdatedState(onFill)
    val scope = rememberCoroutineScope()
    var busy by remember(field) { mutableStateOf(false) }
    var failed by remember(field) { mutableStateOf(false) }
    // The text it wrote by itself, while the field still holds it: Undo shows. Undone: the button is back.
    var wrote by remember(field) { mutableStateOf("") }
    var undone by remember(field) { mutableStateOf(false) }
    fun write(bySelf: Boolean = false) {
        if (busy) return
        busy = true; failed = false
        scope.launch {
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    FillIn.write(ctx, field, title, vars["author"].orEmpty(), highlights, vars["transcript"]?.ifBlank { null } ?: vars["content"].orEmpty(), list, itemId = vars["url"].orEmpty())
                }
            }.onSuccess { if (now.isBlank()) { fill(it); if (bySelf) wrote = it } }.onFailure { failed = true }
            busy = false
        }
    }
    // By themselves: once, for an empty field. A failure waits for a tap.
    LaunchedEffect(field, auto) {
        if (!auto || now.isNotBlank()) return@LaunchedEffect
        FillIn.cached(ctx, FillIn.keyField(field, list), title, highlights, vars["url"].orEmpty())?.let { fill(it); wrote = it; return@LaunchedEffect }
        write(bySelf = true)
    }
    if (wrote.isNotBlank() && value == wrote && !busy) {
        TextButton(onClick = { wrote = ""; undone = true; fill("") }, modifier = modifier) { Text("Undo") }
        return
    }
    if (value.isNotBlank() && !busy) return
    if (auto && !busy && !failed && !undone) return
    TextButton(onClick = { write() }, enabled = !busy, modifier = modifier) {
        if (busy) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
        Text(if (busy) "  Writing…" else if (failed) "Try again" else "Write it for me")
    }
}
