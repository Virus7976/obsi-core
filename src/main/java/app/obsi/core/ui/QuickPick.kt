package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.data.Omni
import app.obsi.core.search.Words

/** One choice in a [QuickPick]. [tag] is a short label on the right, like a price or "Free". */
data class PickItem(val id: String, val title: String, val subtitle: String = "", val tag: String = "")

/**
 * An Obsidian-style quick switcher for any list: type a few letters, skipped letters forgiven,
 * best match first. Every picker in the Obsi apps is one of these, never a plain dropdown.
 */
@Composable
fun QuickPick(
    title: String,
    items: List<PickItem>,
    selected: String?,
    onPick: (PickItem) -> Unit,
    onDismiss: () -> Unit,
    placeholder: String = "Type to find",
    /** Shown when the list is empty, for example while it loads. */
    empty: String = "Nothing here yet.",
    /** Lets you pick what you typed when nothing matches, for example a model name the list does not show. */
    allowTyped: Boolean = false,
    /** With [allowTyped]: the row that uses what you typed, like "New tag #work". */
    typedTitle: (String) -> String = { "Use \"$it\"" },
) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        QuickPickPanel(title, items, selected, onPick, placeholder, empty, allowTyped, ready = { sheet.awaitOpen() }, typedTitle = typedTitle)
    }
}

/**
 * What [QuickPick] shows, without the sheet around it, so a sheet can slide it in as a deeper step.
 * [onBack] puts a back arrow in the header. The keyboard comes up once [ready] returns.
 */
@Composable
fun QuickPickPanel(
    title: String,
    items: List<PickItem>,
    selected: String?,
    onPick: (PickItem) -> Unit,
    placeholder: String = "Type to find",
    empty: String = "Nothing here yet.",
    allowTyped: Boolean = false,
    onBack: (() -> Unit)? = null,
    ready: suspend () -> Unit = { kotlinx.coroutines.delay(350) },
    /** With [allowTyped]: the row that uses what you typed, like "New folder \"Work\"". */
    typedTitle: (String) -> String = { "Use \"$it\"" },
    typedSubtitle: String = "Not in the list, but you can still use it",
) {
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { ready(); runCatching { focus.requestFocus() } }
    val scheme = MaterialTheme.colorScheme
    val shown = remember(items, query) {
        val q = query.trim()
        if (q.isEmpty()) items.map { it to emptyList<Int>() }
        else items.mapNotNull { item ->
            val tokens = q.split(' ').filter { it.isNotEmpty() }
            var score = 0.0
            var at: List<Int> = emptyList()
            for (t in tokens) {
                // Accents and case do not count, initials work ("gpt4o"), and a small slip in a long word is forgiven.
                val f = Words.fuzzyName(item.title, t) ?: Words.fuzzyName(item.id, t)?.let { Omni.Fuzzy(it.score * 0.8, emptyList()) }
                    ?: Words.fuzzyName(item.subtitle, t)?.let { Omni.Fuzzy(it.score * 0.5, emptyList()) }
                    ?: Words.fuzzyName(item.tag, t)?.let { Omni.Fuzzy(it.score * 0.4, emptyList()) } ?: return@mapNotNull null
                score += f.score
                if (tokens.size == 1) at = f.at
            }
            Triple(item, at, score)
        }.sortedByDescending { it.third }.map { it.first to it.second }
    }
    run {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).imePadding().navigationBarsPadding()) {
            SheetHeader(title, onBack = onBack, modifier = Modifier.padding(start = if (onBack != null) 4.dp else 22.dp, end = 22.dp))
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).focusRequester(focus),
                singleLine = true,
                placeholder = { Text(placeholder) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Clear") } },
                shape = RoundedCornerShape(50),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {
                    shown.firstOrNull()?.let { onPick(it.first) }
                        ?: if (allowTyped && query.isNotBlank()) onPick(PickItem(query.trim(), query.trim())) else Unit
                }),
            )
            val typed = query.trim()
            // What you typed can be used when nothing in the list is called exactly that, also below near matches.
            val offerTyped = allowTyped && typed.isNotEmpty() && items.none { it.id.equals(typed, true) || it.title.equals(typed, true) }
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                if (items.isEmpty() && !offerTyped) item { Text(empty, Modifier.padding(24.dp), color = scheme.onSurfaceVariant) }
                else if (shown.isEmpty() && !offerTyped) item { Text("Nothing matches \"$typed\".", Modifier.padding(24.dp), color = scheme.onSurfaceVariant) }
                items(shown, key = { it.first.id }) { (item, at) -> PickRow(item, at, item.id == selected) { onPick(item) } }
                if (offerTyped) item(key = "\u0000typed") {
                    PickRow(PickItem(typed, typedTitle(typed), typedSubtitle), emptyList(), false) { onPick(PickItem(typed, typed)) }
                }
            }
        }
    }
}

@Composable
private fun PickRow(item: PickItem, at: List<Int>, picked: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 1.dp).clip(RoundedCornerShape(16.dp))
            .background(if (picked) scheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(marked(item.title, at, scheme.primary), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.subtitle.isNotBlank()) Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (item.tag.isNotBlank()) Text(item.tag, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 10.dp))
        if (picked) Icon(Icons.Rounded.Check, "Picked", tint = scheme.primary, modifier = Modifier.padding(start = 8.dp))
    }
}
