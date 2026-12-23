package app.obsi.core.ui

import android.view.KeyEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Keyboard keys for a player screen, for a tablet or a Chromebook with a keyboard. The same keys as the
 * big video sites, so nothing has to be learnt: Space or K plays and pauses, J and L go 10 seconds,
 * the arrows 5, Shift+. and Shift+, change the speed, 0 to 9 jump through it, Shift+N and Shift+P go to
 * the next and previous one, F fills the screen, and ? lists them. Nothing happens while you type.
 */
object MediaKeys {
    sealed interface Action {
        data object Toggle : Action
        data class Skip(val sec: Double) : Action
        /** Jump to this part of the whole: 0 for the start, 0.9 for 90%. */
        data class Jump(val fraction: Double) : Action
        data class Speed(val faster: Boolean) : Action
        data object Next : Action
        data object Previous : Action
        data object FullScreen : Action
        data object Help : Action
    }

    /** The speeds the keys step through. */
    val SPEEDS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

    /** The speed one step from [now]. A speed between two steps goes to the nearer step in that direction. */
    fun stepSpeed(now: Float, faster: Boolean): Float =
        if (faster) SPEEDS.firstOrNull { it > now + 0.01f } ?: SPEEDS.last()
        else SPEEDS.lastOrNull { it < now - 0.01f } ?: SPEEDS.first()

    /** What [keyCode] does, or null for a key this leaves alone. Ctrl, Alt and Meta keys are left to the phone. */
    fun actionFor(keyCode: Int, shift: Boolean, ctrlAltMeta: Boolean = false): Action? {
        if (ctrlAltMeta) return null
        return when (keyCode) {
            KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_K -> Action.Toggle
            KeyEvent.KEYCODE_J -> Action.Skip(-10.0)
            KeyEvent.KEYCODE_L -> Action.Skip(10.0)
            KeyEvent.KEYCODE_DPAD_LEFT -> Action.Skip(-5.0)
            KeyEvent.KEYCODE_DPAD_RIGHT -> Action.Skip(5.0)
            KeyEvent.KEYCODE_PERIOD -> if (shift) Action.Speed(true) else null
            KeyEvent.KEYCODE_COMMA -> if (shift) Action.Speed(false) else null
            KeyEvent.KEYCODE_RIGHT_BRACKET -> Action.Speed(true)
            KeyEvent.KEYCODE_LEFT_BRACKET -> Action.Speed(false)
            KeyEvent.KEYCODE_N -> if (shift) Action.Next else null
            KeyEvent.KEYCODE_P -> if (shift) Action.Previous else null
            KeyEvent.KEYCODE_F -> Action.FullScreen
            KeyEvent.KEYCODE_SLASH -> if (shift) Action.Help else null
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if (shift) null else Action.Jump((keyCode - KeyEvent.KEYCODE_0) / 10.0)
            else -> null
        }
    }

    /** The list ? shows: key, then what it does. */
    val HELP = listOf(
        "Space or K" to "Play or pause",
        "J and L" to "Back or forward 10 seconds",
        "Left and Right" to "Back or forward 5 seconds",
        "Shift+. and Shift+," to "Faster or slower",
        "0 to 9" to "Jump to that part",
        "Shift+N and Shift+P" to "Next or previous",
        "F" to "Fill the screen",
    )

    @Volatile private var handler: ((Action) -> Unit)? = null
    @Volatile private var imm: android.view.inputmethod.InputMethodManager? = null

    /**
     * Call from Activity.dispatchKeyEvent. True when a player screen used the key. A key is left alone while
     * a text box has the keyboard, so typing a note never pauses the lesson.
     */
    fun handle(event: KeyEvent): Boolean {
        val h = handler ?: return false
        if (imm?.isAcceptingText == true || event.deviceId == android.view.KeyCharacterMap.VIRTUAL_KEYBOARD) return false
        val action = actionFor(event.keyCode, event.isShiftPressed, event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) ?: return false
        // The key is used on its way down; its way up is swallowed too, so nothing else sees half a key.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 || event.action == KeyEvent.ACTION_DOWN && action is Action.Skip) h(action)
        return true
    }

    /** While this is on screen, the keys go to [onAction]. */
    @Composable
    fun Listen(onAction: (Action) -> Unit) {
        val latest by rememberUpdatedState(onAction)
        val ctx = LocalContext.current
        DisposableEffect(Unit) {
            val mine: (Action) -> Unit = { latest(it) }
            handler = mine
            imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            onDispose { if (handler === mine) handler = null }
        }
    }

    /** The list of keys, from ?. */
    @Composable
    fun HelpDialog(onDismiss: () -> Unit) {
        AlertDialog(
            onDismissRequest = onDismiss,
            confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
            title = { Text("Keyboard keys") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HELP.forEach { (key, what) ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(key, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(150.dp))
                            Text(what, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
        )
    }
}
