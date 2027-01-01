package app.obsi.core.player

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Previous and Next between the things in a queue, the way music players do it (Media3's seekToPrevious,
 * NewPipe, AntennaPod): Previous early in a track goes to the one before, later in it starts this one again.
 */
object TrackSteps {
    /** Past this many seconds, Previous starts the one playing again. Media3's default is 3 seconds too. */
    const val RESTART_AFTER_SEC = 3.0

    enum class Back { RESTART, PREVIOUS }

    /** What Previous does at [positionSec], with or without something before this one. */
    fun back(positionSec: Double, hasPrevious: Boolean): Back =
        if (hasPrevious && positionSec <= RESTART_AFTER_SEC) Back.PREVIOUS else Back.RESTART

    /**
     * True when the notification and the lock screen card show Previous and Next in place of back and forward 10
     * seconds: a song (sound only), in an app with a queue, with something before or after it. A talk keeps the
     * 10 second skips, like a podcast player.
     */
    fun cardButtons(queue: Boolean, previous: Boolean, next: Boolean, song: Boolean): Boolean =
        song && queue && (previous || next)
}

/**
 * What played before, newest on top, so Previous can go back through the queue. The same id twice in a row is
 * kept once. [max] keeps it small: nobody steps back fifty tracks.
 */
class StepHistory<T>(private val max: Int = 50, private val idOf: (T) -> String) {
    private val items = ArrayDeque<T>()

    fun push(item: T) {
        if (items.lastOrNull()?.let(idOf) == idOf(item)) return
        items.addLast(item)
        while (items.size > max) items.removeFirst()
    }

    fun peek(): T? = items.lastOrNull()
    fun pop(): T? = items.removeLastOrNull()
    fun clear() = items.clear()
    val size: Int get() = items.size
}

/**
 * Holds going on to the next one while you are working on the text. It ended while held: it waits on the last
 * one, and goes on once you let go, if it is still at its end (you did not press play again meanwhile).
 */
class AdvanceGate {
    private var waiting = false

    /** It ended. True: go on now. False: held, it waits. */
    fun ended(held: Boolean): Boolean {
        if (!held) { waiting = false; return true }
        waiting = true
        return false
    }

    /** The hold was let go. True: go on now. [stillEnded] false: you played it again, so nothing moves. */
    fun release(stillEnded: Boolean): Boolean {
        val go = waiting && stillEnded
        waiting = false
        return go
    }

    /** Something else started: nothing waits any more. */
    fun reset() { waiting = false }

    val isWaiting: Boolean get() = waiting
}

/**
 * True while text is picked, or a highlight has its handles out, on any page of the app. The player then does not
 * go on to the next one by itself (see [AdvanceGate]), so the page never changes under your finger.
 */
object ReadingHold {
    private val owners = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Any, Boolean>())
    private val _held = MutableStateFlow(false)
    val held: StateFlow<Boolean> = _held.asStateFlow()

    /** [owner] is (or is no longer) working on its text. */
    @Synchronized
    fun set(owner: Any, on: Boolean) {
        if (on) owners.add(owner) else owners.remove(owner)
        _held.value = owners.isNotEmpty()
    }
}
