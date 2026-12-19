package app.obsi.core.data

/** Where new things go in the play queue. */
enum class QueueAt {
    /** Right after what is playing now: first in the queue. */
    NEXT,
    /** After what is playing now and after everything you added with Play next or here since it started. */
    AFTER_PICKS,
    /** At the end of the queue. */
    END;

    /** The settings word: "next", "picks" or "end". */
    val key: String get() = when (this) { NEXT -> "next"; AFTER_PICKS -> "picks"; END -> "end" }

    companion object {
        fun of(key: String): QueueAt = entries.firstOrNull { it.key == key } ?: END
    }
}

/**
 * The queue holds only what is waiting: what plays now is not in it. [picks] are the ids you put in with
 * Play next or "after your picks" since the current item started. They sit together at the front, so
 * "after your picks" goes after them, and several adds keep the order you added them in.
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

    /** The current item changed: what you add next with "after your picks" goes right after it again. */
    fun newCurrent(): QueueOrder = if (picks.isEmpty()) this else copy(picks = emptySet())

    /** [id] taken out of the queue. */
    fun without(id: String): QueueOrder = if (id !in ids) this else QueueOrder(ids - id, picks - id)
}
