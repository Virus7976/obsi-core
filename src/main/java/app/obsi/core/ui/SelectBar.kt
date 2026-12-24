package app.obsi.core.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/**
 * One thing a [SelectBar] can do with what is picked. [main] ones show as icons; the rest sit in the ⋮ menu.
 * Give the add-to-queue action [playNext]: its icon then unrolls a small menu, Play next and Add to queue
 * ([onClick], the end). In the ⋮ menu it shows as those two rows.
 */
data class SelectAction(
    val icon: ImageVector,
    val label: String,
    val main: Boolean = false,
    val playNext: (() -> Unit)? = null,
    val onClick: () -> Unit,
)

/**
 * The bar at the top while you pick several items: how many are picked, a few icons for what you do most,
 * and the rest in ⋮. It slides down from the top edge. Unlike [PickBar] it plays nothing, so any list can use it.
 */
@Composable
fun SelectBar(
    picking: Boolean,
    count: Int,
    onCancel: () -> Unit,
    actions: List<SelectAction>,
    modifier: Modifier = Modifier,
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
            Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Stop picking") }
                Text(if (shown[0] == 0) "Tap to pick" else "${shown[0]} picked", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                val any = shown[0] > 0
                // Select all sits in the bar as "All", as in Save and share, not two taps away in ⋮.
                val all = actions.firstOrNull { it.label == SELECT_ALL }
                if (all != null) TextButton(onClick = all.onClick) { Text("All") }
                actions.filter { it.main && it !== all }.forEach { a ->
                    val next = a.playNext
                    if (next != null) QueueMenuButton(any, onPlayNext = next, onAdd = a.onClick)
                    else IconButton(onClick = a.onClick, enabled = any) { Icon(a.icon, a.label) }
                }
                MoreActions(actions.filter { !it.main && it !== all })
            }
        }
    }
}

/** The label of the Select all action; a pick bar shows it as "All" in the bar. */
internal const val SELECT_ALL = "Select all"

/** The ⋮ of a pick bar: [more] as menu rows, in their order. Shows nothing when [more] is empty. */
@Composable
internal fun MoreActions(more: List<SelectAction>, enabled: Boolean = true) {
    if (more.isEmpty()) return
    Box {
        var open by remember { mutableStateOf(false) }
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, "More") }
        DrawerMenu(open, { open = false }) {
            more.forEach { a ->
                a.playNext?.let { next ->
                    MenuItem(
                        text = { Text(QueueWords.next) },
                        onClick = { open = false; next() },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, null) },
                        enabled = enabled,
                    )
                }
                MenuItem(
                    text = { Text(a.label) },
                    onClick = { open = false; a.onClick() },
                    leadingIcon = { Icon(a.icon, null) },
                    // Select all works with nothing picked yet; the rest need something picked.
                    enabled = enabled || a.label == SELECT_ALL,
                )
            }
        }
    }
}
