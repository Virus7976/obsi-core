package app.obsi.core.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.search.SearchHistory
import app.obsi.core.search.SearchOpen
import kotlinx.coroutines.delay

/** The one Undo an empty search box offers after you forget a recent: what went, and how to put it back. */
@Stable
class SearchUndo {
    var text by mutableStateOf<String?>(null)
        private set
    private var back: (() -> Unit)? = null
    /** Counts up per forget, so a second forget restarts the time the Undo stays. */
    var serial by mutableStateOf(0)
        private set

    fun offer(text: String, undo: () -> Unit) { this.text = text; back = undo; serial++ }
    fun undo() { back?.invoke(); clear() }
    fun clear() { text = null; back = null }
}

@Composable
fun rememberSearchUndo(): SearchUndo = remember { SearchUndo() }

/** How long an Undo stays. */
private const val UNDO_MS = 6000L

/**
 * Your last searches for an empty search box, newest first, above everything else it shows. A tap searches
 * again; the arrow puts the words in the box to change them; hold a row, or pull it sideways, to forget it.
 * Forgetting one, or Clear, offers Undo. [onForget] removes one and gives back how to put it back.
 */
@OptIn(ExperimentalFoundationApi::class)
fun LazyListScope.recentSearches(
    searches: List<String>,
    undo: SearchUndo,
    onSearch: (String) -> Unit,
    onFill: (String) -> Unit,
    onForget: (String) -> (() -> Unit),
    /** Forgets them all and gives back how to put them back. */
    onClear: () -> (() -> Unit),
    max: Int = SearchHistory.SHOWN,
) {
    undoRow(undo)
    if (searches.isEmpty()) return
    item("recent-searches-head") { RecentHead("Recent searches", "Clear") { val back = onClear(); undo.offer("Cleared recent searches", back) } }
    items(searches.distinct().take(max), key = { "rs|$it" }) { s ->
        val forgetIt = { val back = onForget(s); undo.offer("Forgot \"$s\"", back) }
        val forget = SwipeAction("Forget", Icons.Rounded.DeleteOutline) { forgetIt() }
        SwipeRow(start = forget, end = forget, inset = 0.dp) {
            Row(
                Modifier.fillMaxWidth()
                    .combinedClickable(onClickLabel = "Search again", onLongClickLabel = "Forget", onLongClick = forgetIt) { onSearch(s) }.padding(start = 20.dp, end = 8.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.History, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(16.dp))
                Text(s, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { onFill(s) }) { Icon(Icons.Rounded.NorthWest, "Put in the box", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
    }
}

/**
 * What was opened from search lately, newest first: one tap opens it again, at the same place. Pull a row
 * sideways to forget it. [icon] picks each row's small picture; [leading] can draw a richer one instead (a thumbnail).
 */
fun LazyListScope.recentOpens(
    opens: List<SearchOpen>,
    undo: SearchUndo,
    onOpen: (SearchOpen) -> Unit,
    onForget: (SearchOpen) -> (() -> Unit),
    icon: (SearchOpen) -> ImageVector,
    max: Int = 5,
    leading: (@Composable (SearchOpen) -> Unit)? = null,
) {
    if (opens.isEmpty()) return
    item("recent-opens-head") { RecentHead("Opened from search", null, {}) }
    items(opens.take(max), key = { "ro|" + it.key }) { o ->
        val forget = SwipeAction("Forget", Icons.Rounded.DeleteOutline) { val back = onForget(o); undo.offer("Forgot \"${o.title}\"", back) }
        SwipeRow(start = forget, end = forget, inset = 0.dp) {
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(o) }.padding(horizontal = 20.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leading != null) leading(o) else Icon(icon(o), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(16.dp))
                androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                    Text(o.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (o.subtitle.isNotBlank()) Text(o.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private fun LazyListScope.undoRow(undo: SearchUndo) {
    item("search-undo") {
        val text = undo.text ?: return@item
        LaunchedEffect(undo.serial) { delay(UNDO_MS); undo.clear() }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextButton(onClick = { undo.undo() }) { Text("Undo") }
        }
    }
}

@Composable
private fun RecentHead(title: String, action: String?, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(vertical = 12.dp))
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}
