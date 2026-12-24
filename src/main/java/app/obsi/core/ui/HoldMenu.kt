package app.obsi.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import app.obsi.core.export.AnalyzeMenuItem
import app.obsi.core.export.AnalyzeState

/** One action in a [LibraryHoldMenu]: its name, its icon, a short value at the end ("Watch later"), and what it does. */
class HoldItem(
    val label: String,
    val icon: ImageVector,
    val value: String? = null,
    val danger: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * What a hold on a library row opens: a menu that grows out of the row and goes back into it, like the Highlights
 * cards and the Save and share rows. Put it in the same Box as the row.
 *
 * The order is the same in every Obsi app, so a hand learns it once: Open, Play next, Add to (the list you used
 * last, then any list), Mark done, Analyze…, Save and share…, then More… and Remove, and Select several last.
 * Leave out what an app has not got. Every row closes the menu before it acts.
 */
@Composable
fun LibraryHoldMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    open: HoldItem? = null,
    playNext: HoldItem? = null,
    /** One tap to the list you added to last ([Usual.LIST]). Shown above [addTo]. */
    addToLast: HoldItem? = null,
    addTo: HoldItem? = null,
    done: HoldItem? = null,
    /** Null when AI is not set up: then no Analyze row. */
    analyze: AnalyzeState? = null,
    analyzeKey: String = "",
    onAnalyze: () -> Unit = {},
    saveShare: HoldItem? = null,
    /** Everything else: the item's full sheet. */
    more: HoldItem? = null,
    remove: HoldItem? = null,
    onSelect: (() -> Unit)? = null,
) {
    DrawerMenu(expanded = expanded, onDismissRequest = onDismiss) {
        listOfNotNull(open, playNext, addToLast, addTo, done).forEach { HoldRow(it, onDismiss) }
        if (analyze != null) AnalyzeMenuItem(analyze, analyzeKey) { onDismiss(); onAnalyze() }
        saveShare?.let { HoldRow(it, onDismiss) }
        if (more != null || remove != null) {
            MenuDivider()
            more?.let { HoldRow(it, onDismiss) }
            remove?.let { HoldRow(it, onDismiss) }
        }
        if (onSelect != null) {
            MenuDivider()
            MenuItem(text = { Text("Select several") }, leadingIcon = { Icon(Icons.Rounded.Checklist, null) }, onClick = { onDismiss(); onSelect() })
        }
    }
}

@Composable
private fun HoldRow(item: HoldItem, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    MenuItem(
        text = { Text(item.label, color = if (item.danger) scheme.error else Color.Unspecified, maxLines = 1) },
        leadingIcon = { Icon(item.icon, null, tint = if (item.danger) scheme.error else scheme.onSurfaceVariant) },
        trailingIcon = if (item.value != null) ({ Text(item.value.orEmpty(), maxLines = 1) }) else null,
        onClick = { onDismiss(); item.onClick() },
    )
}
