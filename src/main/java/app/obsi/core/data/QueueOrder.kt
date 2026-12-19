package app.obsi.core.data

/**
 * Where new things go in the play queue. The apps offer two: Play next ([AFTER_PICKS]) and Add to queue ([END]).
 * Play next works like Spotify's: several picked one after another play in the order you picked them.
 */
enum class QueueAt {
    /** Right after what is playing now: first in the queue, in front of earlier picks. */
    NEXT,
    /** Play next: after what is playing now and after everything you added with Play next since it started. */
    AFTER_PICKS,
    /** Add to queue: at the end. */
    END,
}

/**
 * The queue holds only what is waiting: what plays now is not in it. [picks] are the ids you put in with
 * Play next since the current item started. They sit together at the front, so
 * the next Play next goes after them, and several adds keep the order you added them in.
 */
data class QueueOrder(val ids: List<String> = emptyList(), val picks: Set<String> = emptySet()) {

    /** [add] put in at [at]. Something already queued moves there instead of showing twice. */
    fun put(add: List<String>, at: QueueAt): QueueOrder {
        val adding = add.distinct()
        if (adding.isEmpty()) return this
        val rest = ids.filter { it !in adding }
        val index = when (at) {
            QueueAt.NEXT -> 0
            QueueAt.END -> rest.size
            // the picks run from the front; the first id that is not one is where the run ends
            QueueAt.AFTER_PICKS -> rest.indexOfFirst { it !in picks }.let { if (it < 0) rest.size else it }
        }
        val next = rest.take(index) + adding + rest.drop(index)
        val nextPicks = if (at == QueueAt.END) picks - adding.toSet() else picks + adding
        return QueueOrder(next, nextPicks.filterTo(LinkedHashSet()) { it in next })
    }

    /** The current item changed: what you add next with Play next goes right after it again. */
    fun newCurrent(): QueueOrder = if (picks.isEmpty()) this else copy(picks = emptySet())

    /** [id] taken out of the queue. */
    fun without(id: String): QueueOrder = if (id !in ids) this else QueueOrder(ids - id, picks - id)
}
