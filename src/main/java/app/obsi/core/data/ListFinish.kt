package app.obsi.core.data

/**
 * What a finished list offers in one row at its foot, once every item in it is done: the next list with something
 * left in it (one you started first), or, when nothing else is waiting, putting this one away. A playlist, a folder
 * or a course alike. No Android in it, so it is tested.
 */
object ListFinish {
    /** The folder finished lists are put away in. */
    const val ARCHIVE = "Archive"

    /** One list as the offer needs it: its id, its name and its items in order. */
    class Part(val id: String, val title: String, val items: List<String>)

    sealed interface Offer {
        /** Open [id] next: [left] of its items are not done yet. */
        data class Next(val id: String, val title: String, val left: Int) : Offer

        /** No other list has anything left: put this one away. */
        data object Archive : Offer
    }

    /** True when [items] has something in it and every one of them is done. */
    fun finished(items: List<String>, done: (String) -> Boolean): Boolean = items.isNotEmpty() && items.all(done)

    /**
     * The offer for [currentId] among [lists], or null while it still has something left (or is not there).
     * The next list is looked for after it, going round to the start: one you started and did not finish
     * comes first, then any with something left. With none, [Offer.Archive] when [canArchive].
     */
    fun offer(lists: List<Part>, currentId: String, done: (String) -> Boolean, canArchive: Boolean = true): Offer? {
        val at = lists.indexOfFirst { it.id == currentId }
        if (at < 0 || !finished(lists[at].items, done)) return null
        val round = lists.drop(at + 1) + lists.take(at)
        val open = round.filter { it.id != currentId }.map { it to it.items.count { i -> !done(i) } }.filter { it.second > 0 }
        val pick = open.firstOrNull { (p, left) -> left < p.items.size } ?: open.firstOrNull()
        if (pick != null) return Offer.Next(pick.first.id, pick.first.title, pick.second)
        return if (canArchive) Offer.Archive else null
    }

    /** The row's words: what a tap does. [archive] names putting it away ("Archive this list", "Hide this course"). */
    fun label(o: Offer, archive: String = "Archive this list"): String = when (o) {
        is Offer.Next -> "Next: " + o.title.trim().ifBlank { "Untitled" }
        Offer.Archive -> archive
    }

    /** The row's second line: "All 12 done", and how much the next one has left. */
    fun detail(o: Offer, total: Int): String {
        val all = if (total == 1) "Done" else "All $total done"
        return when (o) {
            is Offer.Next -> "$all · ${o.left} left in the next"
            Offer.Archive -> "$all · nothing else is waiting"
        }
    }
}
