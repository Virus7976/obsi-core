package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The bar at the top while you pick several items, like Android's own: how many are picked, then what to do
 * with them. It slides down from the top edge, where it lives. Pass [onSelectAll] and [onSave] to offer
 * "Select all" and "Save to a playlist"; they show once one item is picked.
 */
@Composable
fun PickBar(
    picking: Boolean,
    count: Int,
    onCancel: () -> Unit,
    onQueue: () -> Unit,
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    onSelectAll: (() -> Unit)? = null,
    onSave: (() -> Unit)? = null,
) {
    // Keep the last count while the bar slides away, so it does not read "0 picked" on the way out.
    val shown = remember { intArrayOf(0) }
    if (picking) shown[0] = count
    AnimatedVisibility(
        picking, modifier,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
    ) {
        Surface(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 12.dp, vertical = 6.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
        ) {
            Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Stop picking") }
                Text(
                    if (shown[0] == 0) "Tap to pick" else "${shown[0]} picked",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                )
                val any = shown[0] > 0
                if (any && onSelectAll != null) IconButton(onClick = onSelectAll) { Icon(Icons.Rounded.SelectAll, "Select all") }
                if (any && onSave != null) IconButton(onClick = onSave) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Save to a playlist") }
                if (onSelectAll != null || onSave != null) IconButton(onClick = onQueue, enabled = any) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue") }
                else TextButton(onClick = onQueue, enabled = any) { Text("Add to queue") }
                Button(onClick = onPlay, enabled = shown[0] > 0, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(end = 4.dp)) { Text("Play") }
            }
        }
    }
}

/** One thing to do with the picked items, in [PickActionsBar]'s menu. [danger] shows it in the error colour. */
class PickAction(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    val danger: Boolean = false,
    val onClick: () -> Unit,
)

/**
 * The bar at the top while you pick several items, for any kind of item: how many are picked, Select
 * all, and a ⋮ menu of [actions] that unrolls from it. Slides down from the top edge, like [PickBar].
 */
@Composable
fun PickActionsBar(
    picking: Boolean,
    count: Int,
    onCancel: () -> Unit,
    actions: List<PickAction>,
    modifier: Modifier = Modifier,
    onSelectAll: (() -> Unit)? = null,
) {
    val shown = remember { intArrayOf(0) }
    if (picking) shown[0] = count
    var menu by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (!picking) menu = false
    AnimatedVisibility(
        picking, modifier,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
    ) {
        Surface(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.statusBars).padding(horizontal = 12.dp, vertical = 6.dp),
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 6.dp,
        ) {
            Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Stop picking") }
                Text(
                    if (shown[0] == 0) "Tap to pick" else "${shown[0]} picked",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                )
                if (onSelectAll != null) IconButton(onClick = onSelectAll) { Icon(Icons.Rounded.SelectAll, "Select all") }
                androidx.compose.foundation.layout.Box {
                    IconButton(onClick = { menu = true }, enabled = shown[0] > 0) { Icon(androidx.compose.material.icons.Icons.Rounded.MoreVert, "What to do with them") }
                    DrawerMenu(menu, { menu = false }) {
                        actions.forEach { a ->
                            MenuItem(
                                text = { Text(a.label, color = if (a.danger) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified) },
                                onClick = { menu = false; a.onClick() },
                                leadingIcon = a.icon?.let { ic -> { Icon(ic, null, tint = if (a.danger) MaterialTheme.colorScheme.error else androidx.compose.material3.LocalContentColor.current) } },
                            )
                        }
                    }
                }
            }
        }
    }
}
