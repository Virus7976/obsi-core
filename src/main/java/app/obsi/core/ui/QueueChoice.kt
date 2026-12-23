package app.obsi.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.data.PlayQueue
import app.obsi.core.data.QueueAt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The words for the queue in this app. ObsiRead calls it Up next, and you listen rather than play. */
object QueueWords {
    private val read get() = Brand.app == ObsiApp.Read
    /** "the queue", or "Up next" in ObsiRead. */
    val name: String get() = if (read) "Up next" else "the queue"
    /** "Queue", or "Up next" in ObsiRead. */
    val title: String get() = if (read) "Up next" else "Queue"
    /** "Play next", or "Listen next" in ObsiRead. */
    val next: String get() = if (read) "Listen next" else "Play next"
    /** "Add to queue", or "Add to Up next" in ObsiRead. */
    val add: String get() = if (read) "Add to Up next" else "Add to queue"
    /** "Remove from queue", or "Remove from Up next" in ObsiRead. */
    val remove: String get() = if (read) "Remove from Up next" else "Remove from queue"

    /** What the notice says once [n] items went in at [at]: "Added to queue", "Playing next". */
    fun added(at: QueueAt, n: Int): String {
        val where = if (read) "Up next" else "queue"
        val doing = if (read) "listening" else "playing"
        return when (at) {
            QueueAt.END -> if (n == 1) "Added to $where" else "Added $n to $where"
            else -> if (n == 1) "${doing.replaceFirstChar { it.uppercase() }} next" else "$n $doing next"
        }
    }
}

/** The notice after an add: one short line and Undo. */
private class QueueSnack(override val message: String, override val actionLabel: String = "Undo") : SnackbarVisuals {
    override val withDismissAction: Boolean = false
    // The host takes it away after NOTICE_MS; Short would keep it for four seconds.
    override val duration: SnackbarDuration = SnackbarDuration.Indefinite
}

/** How long the queue notice stays. */
private const val NOTICE_MS = 3_000L

/**
 * A short notice, the Obsi way: one compact line on the app's raised surface (the jobs card's colour, corners
 * and shadow), with at most one text button, like Undo. Pass it to SnackbarHost:
 * `SnackbarHost(state) { ObsiSnackbar(it) }`. Every notice on that host gets this look, not only the queue's.
 */
@Composable
fun ObsiSnackbar(data: SnackbarData) {
    val scheme = MaterialTheme.colorScheme
    val action = data.visuals.actionLabel
    Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = scheme.surfaceContainerHighest,
            contentColor = scheme.onSurface,
            shadowElevation = 6.dp,
            modifier = Modifier.widthIn(max = 480.dp),
        ) {
            Row(
                Modifier.heightIn(min = 44.dp).padding(start = 16.dp, end = if (action != null) 4.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    data.visuals.message, Modifier.weight(1f, fill = false).padding(vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                if (action != null) TextButton(onClick = { data.performAction() }) {
                    Text(action, style = MaterialTheme.typography.labelLarge, color = scheme.primary)
                }
            }
        }
    }
}

/**
 * Shows the small notice after each add to the queue made anywhere: a menu, the pick bar. Put it on each
 * screen that has a snackbar, and draw that host with [ObsiSnackbar]. Only one screen shows each add.
 */
@Composable
fun QueueAddedHost(queue: PlayQueue, snackbar: SnackbarHostState) {
    LaunchedEffect(queue, snackbar) {
        // A newer add replaces the notice at once. Taking one sets null, which is skipped, so it never cancels itself.
        queue.added.filterNotNull().collectLatest { a ->
            // Made a while ago on a screen with no notice: too late to offer Undo.
            if (System.currentTimeMillis() - a.time > NOTICE_MS || !queue.added.compareAndSet(a, null)) return@collectLatest
            snackbar.currentSnackbarData?.dismiss()
            // Cancelling showSnackbar (the timeout, or a newer add) takes the notice away.
            val r = withTimeoutOrNull(NOTICE_MS) { snackbar.showSnackbar(QueueSnack(QueueWords.added(a.at, a.ids.size))) }
            if (r == SnackbarResult.ActionPerformed) queue.undo(a)
        }
    }
}

/**
 * The same one-line notice with Undo, for any change: "10 made private · Undo". Gone after three seconds,
 * like the queue's. [undo] runs only when Undo is tapped. Draw [host] with [ObsiSnackbar].
 */
fun CoroutineScope.undoNotice(host: SnackbarHostState, said: String, undo: () -> Unit) {
    launch {
        host.currentSnackbarData?.dismiss()
        // Cancelling showSnackbar (the timeout) takes the notice away.
        val r = withTimeoutOrNull(NOTICE_MS) { host.showSnackbar(QueueSnack(said)) }
        if (r == SnackbarResult.ActionPerformed) undo()
    }
}

/**
 * The same one-line notice with another action than Undo, like "You were signed out of YouTube · Sign in".
 * [onAction] runs only when the action is tapped. Gone after [ms].
 */
fun CoroutineScope.actionNotice(host: SnackbarHostState, said: String, action: String, ms: Long = 5_000L, onAction: () -> Unit) {
    launch {
        host.currentSnackbarData?.dismiss()
        val r = withTimeoutOrNull(ms) { host.showSnackbar(QueueSnack(said, action)) }
        if (r == SnackbarResult.ActionPerformed) onAction()
    }
}

/**
 * The queue button of a pick bar: a tap unrolls a small menu out of it with Play next and Add to queue.
 * [round] is an icon button; otherwise a text button that reads "Queue".
 */
@Composable
fun QueueMenuButton(enabled: Boolean, onPlayNext: () -> Unit, onAdd: () -> Unit, round: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    Box {
        if (round) IconButton(onClick = { open = true }, enabled = enabled) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, QueueWords.title) }
        else TextButton(onClick = { open = true }, enabled = enabled) { Text(QueueWords.title) }
        DrawerMenu(open, { open = false }) {
            MenuItem(
                text = { Text(QueueWords.next) },
                onClick = { open = false; onPlayNext() },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, null) },
            )
            MenuItem(
                text = { Text(QueueWords.add) },
                onClick = { open = false; onAdd() },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.QueueMusic, null) },
            )
        }
    }
}
