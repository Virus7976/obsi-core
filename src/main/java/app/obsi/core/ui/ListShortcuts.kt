package app.obsi.core.ui

import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext

/** What a key on a real keyboard does on a home screen or a list. */
enum class ListKey { Down, Up, Open, Save, Hide, Actions, Search, Add, Refresh, Help, Tab1, Tab2, Tab3, Tab4, Tab5 }

/**
 * Keyboard shortcuts for an app's home and lists, on a tablet, a Chromebook or a phone with a keyboard. Hidden
 * until needed: nothing shows, the keys just work, and ? lists them. J and K walk a list (the row gets a soft
 * fill), Enter opens it, S saves, X hides, / searches, N adds, 1 to 5 pick a tab.
 *
 * The Activity passes key presses to [handle] after [ReaderShortcuts]. The on-screen keyboard is never taken,
 * and nothing is taken while a text box has the keyboard, so typing a search on a hardware keyboard works.
 */
object ListShortcuts {
    @Volatile private var onKey: ((ListKey) -> Boolean)? = null
    @Volatile private var imm: android.view.inputmethod.InputMethodManager? = null

    /** The key a press means, or null. Pure: the key code and its modifiers only. */
    fun actionOf(code: Int, shift: Boolean, ctrl: Boolean, alt: Boolean): ListKey? {
        if (alt) return null
        if (ctrl) return when (code) {
            KeyEvent.KEYCODE_F, KeyEvent.KEYCODE_K -> ListKey.Search
            KeyEvent.KEYCODE_N -> ListKey.Add
            KeyEvent.KEYCODE_R -> ListKey.Refresh
            else -> null
        }
        return when (code) {
            KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_DPAD_DOWN -> ListKey.Down
            KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_DPAD_UP -> ListKey.Up
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_O -> ListKey.Open
            KeyEvent.KEYCODE_S -> ListKey.Save
            KeyEvent.KEYCODE_X, KeyEvent.KEYCODE_E, KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL -> ListKey.Hide
            KeyEvent.KEYCODE_M, KeyEvent.KEYCODE_MENU -> ListKey.Actions
            KeyEvent.KEYCODE_SLASH -> if (shift) ListKey.Help else ListKey.Search
            KeyEvent.KEYCODE_N -> ListKey.Add
            KeyEvent.KEYCODE_R, KeyEvent.KEYCODE_F5 -> ListKey.Refresh
            KeyEvent.KEYCODE_1 -> if (shift) null else ListKey.Tab1
            KeyEvent.KEYCODE_2 -> if (shift) null else ListKey.Tab2
            KeyEvent.KEYCODE_3 -> if (shift) null else ListKey.Tab3
            KeyEvent.KEYCODE_4 -> if (shift) null else ListKey.Tab4
            KeyEvent.KEYCODE_5 -> if (shift) null else ListKey.Tab5
            else -> null
        }
    }

    /** The list ? shows: the keys, then what they do. */
    val help: List<Pair<String, String>> = listOf(
        "J and K, \u2193 and \u2191" to "Move down and up the list",
        "Enter or O" to "Open",
        "S" to "Save to your library",
        "X or E" to "Hide",
        "M" to "More actions",
        "/ or Ctrl F" to "Search",
        "N" to "Add",
        "R" to "Check for new posts",
        "1 to 5" to "Pick a tab",
        "?" to "These shortcuts",
    )

    /**
     * Call from Activity.dispatchKeyEvent. True when the screen used the key: a key the screen does not want
     * where it is (S with no row picked) goes on to the system.
     */
    fun handle(event: KeyEvent): Boolean {
        val act = onKey ?: return false
        if (event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD) return false
        if (imm?.isAcceptingText == true) return false
        val key = actionOf(event.keyCode, event.isShiftPressed, event.isCtrlPressed, event.isAltPressed || event.isMetaPressed) ?: return false
        val repeats = key == ListKey.Down || key == ListKey.Up
        if (event.action != KeyEvent.ACTION_DOWN) return wanted.contains(event.keyCode).also { if (event.action == KeyEvent.ACTION_UP) wanted.remove(event.keyCode) }
        if (event.repeatCount > 0 && !repeats) return wanted.contains(event.keyCode)
        val used = act(key)
        if (used) wanted.add(event.keyCode)
        return used
    }

    /** Keys whose press the screen used, so their release is swallowed too and nothing sees half a key. */
    private val wanted = java.util.Collections.synchronizedSet(HashSet<Int>())

    internal fun install(handler: (ListKey) -> Boolean, ctx: android.content.Context) {
        onKey = handler
        imm = ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
    }

    internal fun uninstall(handler: (ListKey) -> Boolean) {
        if (onKey === handler) onKey = null
    }
}

/** While this is on screen and [enabled], list keys call [onKey]; it returns true when it used the key. */
@Composable
fun ListShortcutKeys(enabled: Boolean, onKey: (ListKey) -> Boolean) {
    val latest by rememberUpdatedState(onKey)
    val ctx = LocalContext.current
    DisposableEffect(enabled) {
        val mine: (ListKey) -> Boolean = { latest(it) }
        if (enabled) ListShortcuts.install(mine, ctx)
        onDispose { ListShortcuts.uninstall(mine) }
    }
}

