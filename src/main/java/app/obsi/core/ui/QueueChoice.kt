package app.obsi.core.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.obsi.core.Brand
import app.obsi.core.ObsiApp
import app.obsi.core.data.PlayQueue
import app.obsi.core.data.QueueAdded
import app.obsi.core.data.QueueAt
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull

/** The words for the queue in this app. ObsiRead calls it Up next, and you listen rather than play. */
object QueueWords {
    private val read get() = Brand.app == ObsiApp.Read
    /** "the queue", or "Up next" in ObsiRead. */
    val name: String get() = if (read) "Up next" else "the queue"
    /** The settings page: "Queue", or "Up next" in ObsiRead. */
    val title: String get() = if (read) "Up next" else "Queue"
    /** "Play next", or "Listen next" in ObsiRead. */
    val next: String get() = if (read) "Listen next" else "Play next"

    /** The name of each place, as a button or a row. */
    fun label(at: QueueAt): String = when (at) {
        QueueAt.NEXT -> next
        QueueAt.AFTER_PICKS -> "Add after your picks"
        QueueAt.END -> "Add to end"
    }

    /** One line under each place in the hold sheet. */
    fun about(at: QueueAt): String = when (at) {
        QueueAt.NEXT -> "Right after what is on now"
        QueueAt.AFTER_PICKS -> "After what you added with ${next.lowercase()}, in order"
        QueueAt.END -> "After everything in $name"
    }

    /** What the bar says once [n] items went in at [at]. */
    fun added(at: QueueAt, n: Int): String {
        val what = if (n == 1) "" else " $n"
        return when (at) {
            QueueAt.NEXT -> "Added$what to ${next.lowercase()}"
            QueueAt.AFTER_PICKS -> "Added$what after your picks"
            QueueAt.END -> "Added$what to $name"
        }
    }

    /** The bar's button for the other place. */
    fun instead(at: QueueAt): String = if (at == QueueAt.END) "Add to end instead" else "$next instead"
}

/**
 * The bar shown after an add: what went where, the other place, and Undo. [SnackbarVisuals.actionLabel] is
 * Undo, so a host that draws plain snackbars still offers Undo; [ObsiSnackbar] draws both buttons.
 */
class QueueSnack(val added: QueueAdded) : SnackbarVisuals {
    override val message: String = QueueWords.added(added.at, added.ids.size)
    override val actionLabel: String = "Undo"
    override val withDismissAction: Boolean = false
    override val duration: SnackbarDuration = SnackbarDuration.Short
    /** The label of the second button: the other place. */
    val otherLabel: String = QueueWords.instead(added.other)
    /** Set just before the action runs when the other place was tapped rather than Undo. */
    @Volatile var switched: Boolean = false
}

/**
 * Draws a snackbar. Pass it to SnackbarHost: `SnackbarHost(state) { ObsiSnackbar(it) }`. A queue add gets two
 * buttons, the other place and Undo, on their own line; everything else looks as before.
 */
@Composable
fun ObsiSnackbar(data: SnackbarData) {
    val v = data.visuals as? QueueSnack
    if (v == null) { Snackbar(data); return }
    val colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)
    Snackbar(
        action = {
            Row {
                TextButton(onClick = { v.switched = true; data.performAction() }, colors = colors) { Text(v.otherLabel) }
                TextButton(onClick = { v.switched = false; data.performAction() }, colors = colors) { Text("Undo") }
            }
        },
        actionOnNewLine = true,
    ) { Text(v.message) }
}

/**
 * Shows the bar after each add to the queue made anywhere: a chip, a row, the pick bar. Put it on each screen
 * that has a snackbar, and draw that host with [ObsiSnackbar]. Only one screen shows each add.
 */
@Composable
fun QueueAddedHost(queue: PlayQueue, snackbar: SnackbarHostState) {
    LaunchedEffect(queue, snackbar) {
        // A newer add replaces the bar at once. Taking one sets null, which is skipped, so it never cancels itself.
        queue.added.filterNotNull().collectLatest { a ->
            // Made a while ago on a screen with no bar: too late to offer the choice.
            if (System.currentTimeMillis() - a.time > 3_000 || !queue.added.compareAndSet(a, null)) return@collectLatest
            snackbar.currentSnackbarData?.dismiss()
            val v = QueueSnack(a)
            if (snackbar.showSnackbar(v) != SnackbarResult.ActionPerformed) return@collectLatest
            if (v.switched) {
                val at = queue.switch(a)
                snackbar.showSnackbar(QueueWords.added(at, a.ids.size), duration = SnackbarDuration.Short)
            } else queue.undo(a)
        }
    }
}

/**
 * The hold menu of a Queue button: Play next, Add after your picks, Add to end. [picks] hides the middle one,
 * for adding many at once where it means the same as Play next.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueChoiceSheet(onPick: (QueueAt) -> Unit, onDismiss: () -> Unit, picks: Boolean = true) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    SmoothSheet(onDismissRequest = onDismiss, sheetState = sheet) {
        Column(Modifier.navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 20.dp)) {
            SheetHeader("Add to ${QueueWords.name}")
            GroupCard {
                val places = if (picks) QueueAt.entries else listOf(QueueAt.NEXT, QueueAt.END)
                places.forEach { at ->
                    ListRow(
                        when (at) {
                            QueueAt.NEXT -> Icons.Rounded.PlayArrow
                            QueueAt.AFTER_PICKS -> Icons.AutoMirrored.Rounded.QueueMusic
                            QueueAt.END -> Icons.AutoMirrored.Rounded.PlaylistAdd
                        },
                        QueueWords.label(at), subtitle = QueueWords.about(at),
                    ) { onPick(at); onDismiss() }
                }
            }
        }
    }
}
