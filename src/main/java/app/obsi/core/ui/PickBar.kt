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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.size
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.draw.clip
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
    /** Holding Add to queue asks where: Play next or Add to end. A tap still runs [onQueue]. */
    onQueueAt: ((app.obsi.core.data.QueueAt) -> Unit)? = null,
) {
    var choosing by remember { mutableStateOf(false) }
    if (choosing && onQueueAt != null) QueueChoiceSheet(onPick = onQueueAt, onDismiss = { choosing = false }, picks = false)
    val hold: (() -> Unit)? = if (onQueueAt != null) ({ choosing = true }) else null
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
                if (any && onSelectAll != null) IconButton(onClick = onSelectAll) { Icon(Icons.Rounded.SelectAll, "Select all") }
                if (any && onSave != null) IconButton(onClick = onSave) { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, "Save to a playlist") }
                if (any) actions()
                if (onSelectAll != null || onSave != null) HoldButton(onQueue, hold, any, round = true) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, "Add to queue") }
                else HoldButton(onQueue, hold, any, round = false) {
                    Text("Add to queue", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary.copy(alpha = if (any) 1f else 0.38f))
                }
                Button(onClick = onPlay, enabled = shown[0] > 0, shapes = ButtonDefaults.shapes(), modifier = Modifier.padding(end = 4.dp)) { Text("Play") }
            }
        }
    }
}

/**
 * A button that also does something when held: a round icon button, or a text button. Without [onLongClick]
 * it is the plain Material button, so bars that pass none look and act as before.
 */
@Composable
internal fun HoldButton(onClick: () -> Unit, onLongClick: (() -> Unit)?, enabled: Boolean, round: Boolean, content: @Composable () -> Unit) {
    if (onLongClick == null) {
        if (round) IconButton(onClick = onClick, enabled = enabled) { content() } else TextButton(onClick = onClick, enabled = enabled) { content() }
        return
    }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val shape = if (round) androidx.compose.foundation.shape.CircleShape else RoundedCornerShape(20.dp)
    androidx.compose.foundation.layout.Box(
        Modifier.minimumInteractiveComponentSize().clip(shape)
            .combinedClickable(
                enabled = enabled, role = androidx.compose.ui.semantics.Role.Button,
                onLongClickLabel = "Choose where",
                onLongClick = { haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress); onLongClick() },
                onClick = onClick,
            )
            .then(if (round) Modifier.size(40.dp) else Modifier.padding(horizontal = 12.dp, vertical = 10.dp)),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (enabled) 1f else 0.38f),
        ) { content() }
    }
}
