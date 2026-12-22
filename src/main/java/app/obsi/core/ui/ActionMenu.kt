package app.obsi.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.obsi.core.quick.QuickNoteMenuItem

/** One quick button at the top of a ⋮ menu. [key] is what the Quick buttons page stores. */
class QuickAction(
    val key: String,
    val label: String,
    val icon: ImageVector,
    val on: Boolean = false,
    val enabled: Boolean = true,
    /** The name in the list, when it is not a quick button. */
    val rowLabel: String = label,
    val run: () -> Unit,
)

/** A group that opens inside the menu, with a back arrow, so the first page stays short. */
class MenuPage(val key: String, val title: String, val content: @Composable ColumnScope.() -> Unit)

/** The most quick buttons that fit in one row. */
const val MAX_QUICK = 4

/**
 * The ⋮ menu every Obsi app uses on a reading screen. The top has up to four quick buttons you pick yourself.
 * Under them, [main] adds the rows; a row made with [MenuGroupRow] opens one of [pages] in the same menu.
 * The last row opens the Quick buttons page. [picked] is the keys you chose, in order; [onPicked] saves them.
 */
@Composable
fun ColumnScope.ActionMenu(
    quick: List<QuickAction>,
    picked: List<String>,
    onPicked: (List<String>) -> Unit,
    pages: List<MenuPage> = emptyList(),
    /** Quick buttons that must always be reachable: when one is not picked for the top, it is the first row. */
    always: List<String> = emptyList(),
    /** Closes the menu. Quick note, always last, calls it before its sheet opens. */
    close: () -> Unit = {},
    main: @Composable ColumnScope.(open: (String) -> Unit) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    var page by remember { mutableStateOf<String?>(null) }
    val setPage: (String?) -> Unit = { page = it }
    val customise = "quick-buttons"
    // A group opens inside the menu, sliding in from the side, and Back slides it out again.
    SheetPages(page, onBack = { page = null }) { at -> Column {
    val page = at
    val shownPage = pages.firstOrNull { it.key == page }
    if (page != null) {
        Row(Modifier.padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { setPage(null) }) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
            Text(shownPage?.title ?: "Quick buttons", style = MaterialTheme.typography.titleMedium)
        }
        MenuDivider()
    }
    when {
        page == null -> {
            // What the ring on ⋮ means, while a long job runs.
            JobsMenuRows()
            val shown = picked.mapNotNull { k -> quick.firstOrNull { it.key == k } }.take(MAX_QUICK)
            if (shown.isNotEmpty()) {
                // The quick buttons share the whole row, however many there are, like the buttons at the top of a system menu.
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    shown.forEach { q -> MenuTile(q.label, q.icon, q.on, q.enabled, Modifier.weight(1f)) { q.run() } }
                }
                MenuDivider()
            }
            always.mapNotNull { k -> quick.firstOrNull { it.key == k } }.filter { q -> shown.none { it.key == q.key } }.forEach { q ->
                MenuItem(text = { Text(q.rowLabel) }, leadingIcon = { Icon(q.icon, null) }, enabled = q.enabled, onClick = q.run)
            }
            main { setPage(it) }
            MenuDivider()
            // The same in every Obsi app: a line into today's daily note, for the idea you have while reading.
            QuickNoteMenuItem(close)
            MenuGroupRow("Edit quick buttons", Icons.Rounded.Tune, "") { setPage(customise) }
        }
        page == customise -> {
            Text(
                "Up to $MAX_QUICK. They show in the order you tick them.",
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp).width(260.dp),
                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
            )
            quick.forEach { q ->
                val on = q.key in picked
                val full = !on && picked.count { k -> quick.any { it.key == k } } >= MAX_QUICK
                MenuItem(
                    text = { Text(q.label) },
                    leadingIcon = { Icon(q.icon, null) },
                    trailingIcon = { Checkbox(on, null, enabled = !full) },
                    enabled = !full,
                    onClick = { onPicked(if (on) picked - q.key else picked + q.key) },
                )
            }
        }
        shownPage != null -> shownPage.content(this)
        else -> androidx.compose.runtime.LaunchedEffect(page) { setPage(null) }
    }
    } }
}

/** A row that opens a group: its name, what is in it now, and a › at the end. */
@Composable
fun MenuGroupRow(title: String, icon: ImageVector, now: String, onClick: () -> Unit) {
    MenuItem(
        text = {
            Column {
                Text(title)
                if (now.isNotBlank()) Text(now, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        leadingIcon = { Icon(icon, null) },
        trailingIcon = { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null) },
        onClick = onClick,
    )
}

/** An action with one line under it that says what it does. */
@Composable
fun MenuActionRow(title: String, about: String, icon: ImageVector, onClick: () -> Unit) {
    MenuItem(
        text = {
            Column(Modifier.width(220.dp)) {
                Text(title)
                Text(about, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        leadingIcon = { Icon(icon, null) },
        onClick = onClick,
    )
}

/** A square quick button: an icon over a short name, filled while it is on. */
@Composable
fun MenuTile(label: String, icon: ImageVector, on: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier.width(68.dp), onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier.height(60.dp).clip(RoundedCornerShape(14.dp))
            .background(if (on) scheme.primaryContainer else scheme.surfaceContainerHighest)
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        val tint = when {
            !enabled -> scheme.outline
            on -> scheme.onPrimaryContainer
            else -> scheme.onSurface
        }
        Icon(icon, null, Modifier.size(20.dp), tint = tint)
        Spacer(Modifier.height(5.dp))
        Text(label, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.sp), color = tint, maxLines = 1)
    }
}
