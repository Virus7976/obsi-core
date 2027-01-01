package app.obsi.core.player

import android.view.KeyEvent

/**
 * Keyboard shortcuts for a player, the same keys YouTube uses on the web, for a tablet or a phone with a
 * keyboard. Keys never reach a screen while you type: the screen says when a text box has the keyboard.
 *
 * The keys are decided here, from plain key codes, so the rules are tested without a phone. A screen registers
 * one handler with [KeyRouter] while it is on show; the activity hands it every key first.
 */
object PlayerKeys {
    enum class Action {
        PLAY_PAUSE, BACK_10, FORWARD_10, BACK_5, FORWARD_5, SLOWER, FASTER,
        FULL_SCREEN, MUTE, FIND, TO_START, TO_END, PREVIOUS_HIGHLIGHT, NEXT_HIGHLIGHT,
        PREVIOUS_CHAPTER, NEXT_CHAPTER, HIGHLIGHT_NOW, NEXT_VIDEO, PREVIOUS_VIDEO, BACK_TO_NOW, SHOW_KEYS, ESCAPE,
    }

    /** A key that seeks to a tenth of the way: 0 is the start, 9 is nine tenths. */
    data class Decided(val action: Action, val tenth: Int = -1)

    /** Actions that may repeat while the key is held, like holding an arrow to keep seeking. */
    private val REPEATS = setOf(Action.BACK_10, Action.FORWARD_10, Action.BACK_5, Action.FORWARD_5, Action.PREVIOUS_HIGHLIGHT, Action.NEXT_HIGHLIGHT)

    /**
     * What key [code] does, with the modifiers held. [typing] true: a text box has the keyboard, so only Escape
     * is ours. [repeat] is how many times the key has repeated while held. Null: not a shortcut, let it through.
     */
    fun decide(code: Int, shift: Boolean, ctrl: Boolean, alt: Boolean, typing: Boolean, repeat: Int = 0): Decided? {
        if (code == KeyEvent.KEYCODE_ESCAPE) return if (repeat == 0) Decided(Action.ESCAPE) else null
        if (typing || alt) return null
        val d = when {
            ctrl && code == KeyEvent.KEYCODE_F -> Decided(Action.FIND)
            ctrl -> null
            code == KeyEvent.KEYCODE_SPACE || code == KeyEvent.KEYCODE_K -> Decided(Action.PLAY_PAUSE)
            code == KeyEvent.KEYCODE_J -> Decided(Action.BACK_10)
            code == KeyEvent.KEYCODE_L -> Decided(Action.FORWARD_10)
            code == KeyEvent.KEYCODE_DPAD_LEFT && shift -> Decided(Action.PREVIOUS_CHAPTER)
            code == KeyEvent.KEYCODE_DPAD_RIGHT && shift -> Decided(Action.NEXT_CHAPTER)
            code == KeyEvent.KEYCODE_DPAD_LEFT -> Decided(Action.BACK_5)
            code == KeyEvent.KEYCODE_DPAD_RIGHT -> Decided(Action.FORWARD_5)
            // < and > are shift with , and . on most keyboards.
            code == KeyEvent.KEYCODE_COMMA && shift -> Decided(Action.SLOWER)
            code == KeyEvent.KEYCODE_PERIOD && shift -> Decided(Action.FASTER)
            code == KeyEvent.KEYCODE_SLASH && shift -> Decided(Action.SHOW_KEYS)
            code == KeyEvent.KEYCODE_SLASH -> Decided(Action.FIND)
            code == KeyEvent.KEYCODE_F -> Decided(Action.FULL_SCREEN)
            code == KeyEvent.KEYCODE_M -> Decided(Action.MUTE)
            code == KeyEvent.KEYCODE_H -> Decided(Action.HIGHLIGHT_NOW)
            code == KeyEvent.KEYCODE_N && shift -> Decided(Action.NEXT_VIDEO)
            code == KeyEvent.KEYCODE_P && shift -> Decided(Action.PREVIOUS_VIDEO)
            code == KeyEvent.KEYCODE_LEFT_BRACKET -> Decided(Action.PREVIOUS_HIGHLIGHT)
            code == KeyEvent.KEYCODE_RIGHT_BRACKET -> Decided(Action.NEXT_HIGHLIGHT)
            code == KeyEvent.KEYCODE_PERIOD -> Decided(Action.BACK_TO_NOW)
            code == KeyEvent.KEYCODE_MOVE_HOME -> Decided(Action.TO_START)
            code == KeyEvent.KEYCODE_MOVE_END -> Decided(Action.TO_END)
            !shift && code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> Decided(Action.TO_START, code - KeyEvent.KEYCODE_0)
            !shift && code in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> Decided(Action.TO_START, code - KeyEvent.KEYCODE_NUMPAD_0)
            else -> null
        } ?: return null
        if (repeat > 0 && d.action !in REPEATS) return null
        return d
    }

    /** The speeds the < and > keys step through. */
    val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)

    /** The next speed from [now], [up] or down, staying within [SPEEDS]. A speed between two steps goes to the nearer one that way. */
    fun stepSpeed(now: Float, up: Boolean): Float =
        if (up) SPEEDS.firstOrNull { it > now + 0.01f } ?: SPEEDS.last()
        else SPEEDS.lastOrNull { it < now - 0.01f } ?: SPEEDS.first()

    /** Where a number key goes: [tenth] tenths of [durationSec]. */
    fun tenthAt(tenth: Int, durationSec: Double): Double = if (durationSec <= 0) 0.0 else durationSec * tenth.coerceIn(0, 9) / 10.0

    /** One line of the shortcuts list: the keys, and what they do. */
    data class Help(val keys: String, val does: String)

    /** The shortcuts list, in groups. */
    val HELP: List<Pair<String, List<Help>>> = listOf(
        "Playing" to listOf(
            Help("Space or K", "Play or pause"),
            Help("J  /  L", "Back or forward 10 seconds"),
            Help("←  /  →", "Back or forward 5 seconds"),
            Help("Shift + ←  /  →", "Previous or next chapter"),
            Help("0 to 9", "Go to that tenth of the video"),
            Help("Home  /  End", "Start or end"),
            Help("<  /  >", "Slower or faster"),
            Help("M", "Mute"),
            Help("Shift + P  /  N", "Previous or next in the queue"),
        ),
        "Reading" to listOf(
            Help("H", "Highlight the sentence being said"),
            Help("[  /  ]", "Previous or next highlight"),
            Help(".", "Back to the spoken word"),
            Help("/ or Ctrl + F", "Find in this video"),
            Help("F", "Full screen"),
            Help("Esc", "Close or leave"),
            Help("?", "This list"),
        ),
    )
}

/**
 * The one key handler of the screen on show. The activity calls [dispatch] with every key before anything else
 * sees it; a screen sets [handler] while it is on show and clears it when it goes. Main thread only.
 */
object KeyRouter {
    private var current: ((KeyEvent) -> Boolean)? = null
    private var owner: Any? = null

    /** Makes [handler] the one that gets keys, for [who]. A later [set] wins, and [clear] only clears its own. */
    fun set(who: Any, handler: (KeyEvent) -> Boolean) { owner = who; current = handler }

    fun clear(who: Any) { if (owner === who) { owner = null; current = null } }

    /** True when the key was used and must go no further. */
    fun dispatch(e: KeyEvent): Boolean = runCatching { current?.invoke(e) == true }.getOrDefault(false)
}
