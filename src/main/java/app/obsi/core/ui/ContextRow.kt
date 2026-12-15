package app.obsi.core.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import app.obsi.core.ai.HighlightContext

/** What the "Make context" row in a menu says, so you can tell at a glance whether it is done. */
data class ContextRow(val label: String, val note: String, val icon: ImageVector, val enabled: Boolean)

/** The menu row for [itemId]'s context. Greyed out while it is up to date or being made. */
@Composable
fun contextRow(itemId: String): ContextRow {
    val webs by HighlightContext.webs.collectAsState()
    val working by HighlightContext.working.collectAsState()
    return remember(itemId, webs, working) {
        val day = HighlightContext.madeAt(itemId).takeIf { it > 0 }?.let {
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it))
        }
        when (HighlightContext.status(itemId)) {
            HighlightContext.Status.Working -> ContextRow("Making context…", "It shows at the top while it runs", Icons.Rounded.Hub, false)
            HighlightContext.Status.Made -> ContextRow("Context made", if (day != null) "Up to date. Made $day" else "Up to date", Icons.Rounded.CheckCircle, false)
            HighlightContext.Status.Changed -> ContextRow("Update context", if (day != null) "Your highlights changed since $day" else "Your highlights changed since", Icons.Rounded.Sync, true)
            HighlightContext.Status.Missing -> ContextRow("Make context", "Context and links for your highlights", Icons.Rounded.Hub, true)
        }
    }
}

/**
 * The "Make context" row for a ⋮ menu, the same in every app and every reader. Shown only when [itemId] has
 * highlights and the AI is set up. [onPicked] closes the menu.
 */
@Composable
fun ContextMenuItem(itemId: String, hasHighlights: Boolean, onPicked: () -> Unit = {}) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    if (!hasHighlights || !HighlightContext.allowed(ctx)) return
    val cr = contextRow(itemId)
    MenuItem(
        text = { androidx.compose.material3.Text(cr.label) },
        leadingIcon = { androidx.compose.material3.Icon(cr.icon, null) },
        enabled = cr.enabled,
        onClick = { onPicked(); HighlightContext.makeNow(ctx, itemId) },
    )
}
