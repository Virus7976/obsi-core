package app.obsi.core.data

/**
 * What to study now, the way Anki picks it. Three piles, with Anki's colours:
 * new (blue), learning (red), and due (green). New cards and reviews each have a daily limit,
 * so a big backlog comes in a little each day instead of all at once.
 */
object ReviewQueue {
    /** One highlight that can be reviewed. [id] is its card id; [createdAt] is when it was made. */
    data class Item<T>(val id: String, val createdAt: Long, val value: T, val external: Boolean = false)

    data class Piles<T>(val new: List<Item<T>>, val learning: List<Item<T>>, val due: List<Item<T>>, val learningLater: Long?) {
        /** The next card to show and which pile it is from, or null when nothing is ready now. */
        fun next(): Pair<Item<T>, Int>? = learning.firstOrNull()?.let { it to LEARN }
            ?: due.firstOrNull()?.let { it to DUE }
            ?: new.firstOrNull()?.let { it to NEW }
        val total: Int get() = new.size + learning.size + due.size
    }

    const val NEW = 0
    const val LEARN = 1
    const val DUE = 2

    /** Anki shows a learning card up to 20 minutes early when nothing else is left. */
    const val LEARN_AHEAD = 20 * ReviewCards.MINUTE

    /**
     * Sorts [items] into the three piles for [now]. Only highlights you picked to memorize come up.
     * [newPerDay] and [reviewsPerDay] are Anki's daily limits; [extraNew] adds more new ones for today.
     * Cards from another app ([Item.external]) are always due: that app keeps their schedule.
     */
    fun <T> build(
        items: List<Item<T>>, cards: Map<String, ReviewCard>, now: Long,
        newPerDay: Int, reviewsPerDay: Int, extraNew: Int = 0,
    ): Piles<T> {
        val today = ReviewCards.dayStart(now)
        val newDone = cards.values.count { it.firstAt >= today }
        // A review answered Again today is relearning now, and still counts against the limit.
        val reviewsDone = cards.values.count { (it.kind == ReviewCard.REVIEW || it.kind == ReviewCard.RELEARNING) && it.lastAt >= today && it.firstAt in 1 until today }
        val news = ArrayList<Item<T>>()
        val learning = ArrayList<Pair<Long, Item<T>>>()
        val due = ArrayList<Pair<Long, Item<T>>>()
        var later: Long? = null
        for (it in items) {
            if (it.external) { due += 0L to it; continue }
            val c = cards[it.id] ?: continue
            if (!c.chosen || c.dropped) continue
            if (c.buriedUntil > now) continue
            when (c.kind) {
                ReviewCard.NEW -> news += it
                ReviewCard.LEARNING, ReviewCard.RELEARNING ->
                    if (c.due <= now) learning += c.due to it else later = minOf(later ?: Long.MAX_VALUE, c.due)
                else -> if (c.due <= now) due += c.due to it
            }
        }
        val dueLeft = (reviewsPerDay.takeIf { it > 0 } ?: Int.MAX_VALUE) - reviewsDone
        val newLeft = (if (newPerDay > 0) newPerDay - newDone else Int.MAX_VALUE) + extraNew
        var piles = Piles(
            new = news.sortedBy { it.createdAt }.take(newLeft.coerceAtLeast(0)),
            learning = learning.sortedBy { it.first }.map { it.second },
            due = due.sortedBy { it.first }.map { it.second }.take(dueLeft.coerceAtLeast(0)),
            learningLater = later,
        )
        // Nothing else to do: a learning card due soon shows early, as in Anki.
        if (piles.total == 0 && later != null && later - now <= LEARN_AHEAD) {
            // Skipped until tomorrow, dropped or not picked: not even early.
            fun waiting(c: ReviewCard?) = c != null && c.chosen && !c.dropped && c.buriedUntil <= now &&
                (c.kind == ReviewCard.LEARNING || c.kind == ReviewCard.RELEARNING)
            val soon = items.filter { i -> !i.external && cards[i.id].let { waiting(it) && it!!.due <= now + LEARN_AHEAD } }
                .sortedBy { cards[it.id]!!.due }
            piles = piles.copy(learning = soon, learningLater = items.mapNotNull { i -> cards[i.id]?.takeIf { waiting(it) && it.due > now + LEARN_AHEAD }?.due }.minOrNull())
        }
        return piles
    }
}
