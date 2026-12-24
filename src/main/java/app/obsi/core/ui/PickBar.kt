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
    /** More buttons for the picked items, before Add to queue. Shown once one item is picked. */
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    /** Only the number, for a bar with many buttons: "3" instead of "3 picked". */
    short: Boolean = false,
    /**
     * Play next for the picked items. With it, the queue button unrolls a small menu: Play next, and Add to
     * queue ([onQueue], the end). Without it, the button adds to the end at once.
     */
    onPlayNext: (() -> Unit)? = null,
    /**
     * What else can be done with the picked items, the same in every app (see [BulkActions]): Done and Move go
     * on top beside Queue, the rest in ⋮ after Play.
     */
    bulk: BulkActions? = null,
) {
    val (bulkTop, bulkMoreAll) = remember(bulk) { bulk?.forPickBar() ?: (emptyList<SelectAction>() to emptyList()) }
    // Select all sits in the bar as "All", as in Save and share and every other pick bar.
    val bulkAll = (bulkTop + bulkMoreAll).firstOrNull { it.label == SELECT_ALL }
    val bulkMore = bulkMoreAll.filter { it !== bulkAll }
    val selectAll = onSelectAll ?: bulkAll?.onClick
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
                    if (shown[0] == 0) (if (short) "Pick" else "Tap to pick") else if (short) "${shown[0]}" else "${shown[0]} picked",
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1,
                )
                val any = shown[0] > 0
                if (selectAll != null) TextButton(onClick = selectAll) { Text("All") }
                if (any && onSave != null) IconButton(onClick = onSave) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Save to a playlist") }
                if (any) actions()
                if (any) bulkTop.filter { it !== bulkAll }.forEach { a -> IconButton(onClick = a.onClick) { Icon(a.icon, a.label) } }
                val round = onSelectAll != null || onSave != null || bulk != null
                if (onPlayNext != null) QueueMenuButton(any, onPlayNext = onPlayNext, onAdd = onQueue, round = round)
                else if (round) IconButton(onClick = onQueue, enabled = any) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue") }
                else TextButton(onClick = onQueue, enabled = any) { Text("Add to queue") }
                Button(onClick = onPlay, enabled = shown[0] > 0, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(end = if (bulkMore.isEmpty()) 4.dp else 0.dp)) { Text("Play") }
                MoreActions(bulkMore, any)
            }
        }
    }
}
