package app.obsi.core.ui

import android.content.Context
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/** What a key on a real keyboard does in a reader. */
enum class ReaderKey { NextPage, PrevPage, Start, End, Find, Bookmark, Marks, Contents, Listen, Done, Bigger, Smaller, NextChapter, PrevChapter, Text, Help }

/**
 * Keyboard shortcuts for a reader on a tablet, a Chromebook or a phone with a keyboard. Hidden until needed:
 * nothing shows on screen, the keys simply work, and ? lists them.
 *
 * The app's Activity passes its key presses to [handle] (before [ReaderKeys]). Keys from the on-screen keyboard are
 * never taken, so typing a note or a search is never eaten. A reader turns the keys off while a text box is open.
 */
object ReaderShortcuts {
    @Volatile var onKey: ((ReaderKey) -> Unit)? = null

    /** The key a press means, or null when it means nothing here. Pure: the key code and its modifiers only. */
    fun actionOf(code: Int, shift: Boolean, ctrl: Boolean, alt: Boolean): ReaderKey? {
        if (alt) return null
        if (ctrl) return when (code) {
            KeyEvent.KEYCODE_F -> ReaderKey.Find
            KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> ReaderKey.Bigger
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> ReaderKey.Smaller
            KeyEvent.KEYCODE_D -> ReaderKey.Bookmark
            KeyEvent.KEYCODE_MOVE_HOME -> ReaderKey.Start
            KeyEvent.KEYCODE_MOVE_END -> ReaderKey.End
            else -> null
        }
        return when (code) {
            KeyEvent.KEYCODE_SPACE -> if (shift) ReaderKey.PrevPage else ReaderKey.NextPage
            KeyEvent.KEYCODE_J, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PAGE_DOWN -> ReaderKey.NextPage
            KeyEvent.KEYCODE_K, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_PAGE_UP -> ReaderKey.PrevPage
            KeyEvent.KEYCODE_MOVE_HOME -> ReaderKey.Start
            KeyEvent.KEYCODE_MOVE_END -> ReaderKey.End
            KeyEvent.KEYCODE_G -> if (shift) ReaderKey.End else ReaderKey.Start
            KeyEvent.KEYCODE_SLASH -> if (shift) ReaderKey.Help else ReaderKey.Find
            KeyEvent.KEYCODE_F -> ReaderKey.Find
            KeyEvent.KEYCODE_B -> ReaderKey.Bookmark
            KeyEvent.KEYCODE_H, KeyEvent.KEYCODE_M -> ReaderKey.Marks
            KeyEvent.KEYCODE_C -> ReaderKey.Contents
            KeyEvent.KEYCODE_L -> ReaderKey.Listen
            KeyEvent.KEYCODE_D -> if (shift) ReaderKey.Done else null
            KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> ReaderKey.Bigger
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> ReaderKey.Smaller
            KeyEvent.KEYCODE_N, KeyEvent.KEYCODE_RIGHT_BRACKET -> ReaderKey.NextChapter
            KeyEvent.KEYCODE_P, KeyEvent.KEYCODE_LEFT_BRACKET -> ReaderKey.PrevChapter
            KeyEvent.KEYCODE_T -> ReaderKey.Text
            else -> null
        }
    }

    /** The list ? shows: the keys, then what they do. */
    val help: List<Pair<String, String>> = listOf(
        "Space, J, \u2193" to "Next page",
        "Shift Space, K, \u2191" to "Page back",
        "N or ]" to "Next chapter",
        "P or [" to "Chapter back",
        "G, Home" to "Go to the start",
        "Shift G, End" to "Go to the end",
        "F, / or Ctrl F" to "Find",
        "B" to "Bookmark this place",
        "H" to "Bookmarks and highlights",
        "C" to "Contents",
        "L" to "Listen, or pause",
        "+ and \u2212" to "Text size",
        "T" to "Text and layout",
        "Shift D" to "Mark done and go back",
        "?" to "These shortcuts",
    )

    /** Call from Activity.dispatchKeyEvent. Returns true when the key was a reader shortcut. */
    fun handle(event: KeyEvent): Boolean {
        val act = onKey ?: return false
        // The on-screen keyboard: typing, never a shortcut.
        if (event.deviceId == KeyCharacterMap.VIRTUAL_KEYBOARD) return false
        val key = actionOf(event.keyCode, event.isShiftPressed, event.isCtrlPressed, event.isAltPressed) ?: return false
        // A held key repeats page turns, but not the one-off actions.
        val repeats = key == ReaderKey.NextPage || key == ReaderKey.PrevPage || key == ReaderKey.Bigger || key == ReaderKey.Smaller
        if (event.action == KeyEvent.ACTION_DOWN && (event.repeatCount == 0 || repeats)) act(key)
        return true
    }

    private const val PREFS = "obsi_reader_shortcuts"

    /** True once: the first time a keyboard shortcut is used, so the reader can say "Press ? for all shortcuts". */
    fun firstUse(context: Context): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (p.getBoolean("told", false)) return false
        p.edit().putBoolean("told", true).apply()
        return true
    }
}

/** While this is on screen and [enabled], keyboard shortcuts call [onKey]. Off while a text box takes the keys. */
@Composable
fun ReaderShortcutKeys(enabled: Boolean, onKey: (ReaderKey) -> Unit) {
    val latest by rememberUpdatedState(onKey)
    DisposableEffect(enabled) {
        val mine: (ReaderKey) -> Unit = { latest(it) }
        if (enabled) ReaderShortcuts.onKey = mine
        onDispose { if (ReaderShortcuts.onKey === mine) ReaderShortcuts.onKey = null }
    }
}
