package app.obsi.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import app.obsi.core.data.Highlight
import app.obsi.core.export.ExportOption
import app.obsi.core.export.ExportSheet
import app.obsi.core.export.HighlightExport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The menu a hold on a highlight opens out of its row, for a highlight shown outside the Highlights page (the
 * empty search sheet's Latest highlights): the same rows in the same order as a card's ⋮ there. Copy, Copy as a
 * quote, Find the source, Share as a card, Share as text, Save and share, Delete. Delete offers Undo on
 * [snackbar], the screen's own notice host drawn with [ObsiSnackbar]. Put it in the same Box as the row.
 * [saveShare] gives the app's own Save and share rows for it (a clip of that moment); core adds the text ones.
 * [scope] runs the notices: give one that outlives the row, since a deleted highlight's row goes away and the
 * Undo must stay.
 */
@Composable
fun HighlightHoldMenu(
    source: HighlightSource,
    h: Highlight,
    place: String,
    expanded: Boolean,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
    onRestore: () -> Unit,
    snackbar: SnackbarHostState,
    saveShare: (() -> List<ExportOption>)? = null,
    scope: CoroutineScope? = null,
) {
    val ctx = LocalContext.current
    val ownScope = rememberCoroutineScope()
    val notices = scope ?: ownScope
    val sharer = rememberQuoteShare(snackbar)
    var finding by remember(h.id) { mutableStateOf(false) }
    var saving by remember(h.id) { mutableStateOf(false) }
    val words = h.text.ifBlank { h.note }
    fun copy(text: String) {
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        cm?.setPrimaryClip(android.content.ClipData.newPlainText("highlight", text))
        notices.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar("Copied.") }
    }
    DrawerMenu(expanded = expanded, onDismissRequest = onDismiss) {
        MenuItem(text = { Text("Copy") }, onClick = { onDismiss(); copy(words) })
        MenuItem(text = { Text("Copy as a quote") }, onClick = { onDismiss(); copy(quoteText(words, source.title, place)) })
        if (h.text.isNotBlank()) MenuItem(text = { Text("Find the source") }, onClick = { onDismiss(); finding = true })
        MenuItem(text = { Text("Share as a card") }, onClick = {
            onDismiss()
            sharer.card(QuoteShares.ofHighlight(h, source.title, source.author, place, source.id))
        })
        MenuItem(text = { Text("Share as text") }, onClick = { onDismiss(); shareText(ctx, quoteText(words, source.title, place)) })
        MenuItem(text = { Text("Save and share…") }, onClick = { onDismiss(); saving = true })
        MenuItem(text = { Text("Delete", color = MaterialTheme.colorScheme.error) }, onClick = {
            onDismiss()
            onRemove()
            notices.undoNotice(snackbar, "Highlight deleted", onRestore)
        })
    }
    if (finding) FindSourceSheet(source.id, h, onDismiss = { finding = false })
    if (saving) {
        val options = remember(h) {
            val own = saveShare?.let { f -> runCatching { f() }.getOrDefault(emptyList()) }.orEmpty()
            val ids = own.map { it.id }.toSet()
            own + HighlightExport.options(source, h, place).filter { it.id !in ids }
        }
        ExportSheet(title = HighlightExport.title(source.title, place), options = options, onDismiss = { saving = false })
    }
}
