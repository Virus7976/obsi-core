package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.obsi.core.time.PathQuery
import app.obsi.core.time.PathRow
import app.obsi.core.time.PickRow
import app.obsi.core.time.TimeDates
import app.obsi.core.time.TimePaths

/** A path's colour for the screen: its own or inherited, else the theme's accent. */
@Composable
fun pathColour(path: String, rows: Map<String, PathRow>): Color {
    val hex = TimePaths.colourOf(path, rows)
    return if (hex.isEmpty()) MaterialTheme.colorScheme.primary
    else runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(MaterialTheme.colorScheme.primary)
}

/** "School / **Math**" (shown without the spaces): the parents quiet, the last level strong. */
@Composable
fun PathText(path: String, modifier: Modifier = Modifier, strong: Boolean = true) {
    val parent = TimePaths.parentOf(path)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Text(
        buildAnnotatedString {
            if (parent.isNotEmpty()) withStyle(SpanStyle(color = muted)) { append("$parent/") }
            withStyle(SpanStyle(fontWeight = if (strong) FontWeight.Medium else FontWeight.Normal)) { append(TimePaths.leafOf(path)) }
        },
        modifier, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

/** The small round colour dot of a path. */
@Composable
fun PathDot(color: Color, modifier: Modifier = Modifier, size: Int = 10) {
    Box(modifier.size(size.dp).clip(CircleShape).background(color))
}

/**
 * The one path picker (design §3.3), the same in the app, the tile, the notification's Switch and the widgets:
 * one search box, recents first, fuzzy per segment ("sch/ma"), keywords and old names, and "Start …" for a new
 * path. Enter starts the top row. "-15" in the box, or a long press on a row, starts it that many minutes ago.
 * [onPick] gets the path and how many minutes ago it started.
 */
@Composable
fun PathPicker(
    known: List<String>,
    recents: List<String>,
    rows: Map<String, PathRow>,
    onPick: (path: String, minutesAgo: Int) -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Start",
    /** Minutes today per path key (rolled up), for "2h today". */
    today: Map<String, Int> = emptyMap(),
    running: String? = null,
    onBack: (() -> Unit)? = null,
    autoFocus: Boolean = true,
) {
    var query by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (autoFocus) { kotlinx.coroutines.delay(250); runCatching { focus.requestFocus() } } }
    val parsed = PathQuery.parse(query)
    val list = remember(query, known, recents, rows) { PathQuery.rows(query, known, recents, rows) }
    val pick: (String, Int) -> Unit = { p, ago -> onPick(p, if (ago > 0) ago else parsed.minutesAgo) }

    Column(modifier.fillMaxWidth()) {
        SheetHeader(title, subtitle = if (parsed.minutesAgo > 0) "Started ${parsed.minutesAgo} min ago" else null, onBack = onBack)
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = 6.dp).focusRequester(focus),
            singleLine = true,
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, "Clear") } },
            placeholder = { Text("Search or type a new path") },
            shape = MaterialTheme.shapes.extraLarge,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { list.firstOrNull()?.let { pick(it.path, 0) } }),
        )
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = Space.l)) {
            val recentRows = if (query.isBlank()) list.filter { it.recent } else emptyList()
            val otherRows = if (query.isBlank()) list.filter { !it.recent } else list
            val key: (PickRow) -> String = { (if (it.isNew) "new:" else "p:") + it.path.lowercase() }
            if (recentRows.isNotEmpty()) item("recent-label") { GroupLabel("Recent", Modifier.padding(horizontal = Space.l, vertical = Space.xs)) }
            items(recentRows, key = key) { r -> PickLine(r, rows, today[TimePaths.keyOf(r.path)] ?: 0, r.path.equals(running, ignoreCase = true), pick) }
            if (recentRows.isNotEmpty() && otherRows.isNotEmpty()) item("all-label") { GroupLabel("All", Modifier.padding(horizontal = Space.l, vertical = Space.xs)) }
            items(otherRows, key = key) { r -> PickLine(r, rows, today[TimePaths.keyOf(r.path)] ?: 0, r.path.equals(running, ignoreCase = true), pick) }
            if (list.isEmpty()) item("empty") { Caption("Type a name to make your first path, like School/Math") }
        }
    }
}

@Composable
private fun PickLine(r: PickRow, rows: Map<String, PathRow>, todayMin: Int, running: Boolean, pick: (String, Int) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    Box {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp)
                .combinedClickable(onClick = { pick(r.path, 0) }, onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); menu = true })
                .padding(horizontal = Space.l + Space.xs, vertical = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (r.isNew) Icon(Icons.Rounded.Add, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            else PathDot(pathColour(r.path, rows), Modifier.padding(horizontal = 4.dp))
            Spacer(Modifier.width(Space.m))
            if (r.isNew) Text(
                "Start \"${r.path}\"", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            ) else PathText(r.path, Modifier.weight(1f))
            val side = when {
                running -> "now"
                todayMin > 0 -> TimeDates.duration(todayMin) + " today"
                else -> null
            }
            if (side != null) Text(side, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            listOf(5, 10, 15, 30).forEach { m ->
                DropdownMenuItem(text = { Text("Started $m min ago") }, onClick = { menu = false; pick(r.path, m) })
            }
        }
    }
}
