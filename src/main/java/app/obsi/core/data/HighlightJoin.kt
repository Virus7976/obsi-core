package app.obsi.core.data

/**
 * Two highlights that belong together: they touch, or only a sentence or less sits between them in the same
 * paragraph, with the same colour and look. The reader offers to join them into one, with Undo.
 */
object HighlightJoin {
    /** More words than this between two highlights and they are not neighbours. */
    const val MAX_GAP = 40

    /**
     * The highlight next to [made] that it could join, the closer one first (the one before wins a tie). Null when
     * there is none. [ends] says whether word i ends a sentence; [para] gives word i's paragraph.
     */
    fun neighbour(all: List<Highlight>, made: Highlight, ends: (Int) -> Boolean, para: (Int) -> Int): Highlight? {
        if (!joinable(made)) return null
        var best: Highlight? = null
        var bestGap = Int.MAX_VALUE
        for (h in all) {
            if (h.id == made.id || !joinable(h) || h.color != made.color || h.style != made.style) continue
            val (a, b) = if (h.w1 < made.w0) h to made else if (made.w1 < h.w0) made to h else continue
            val gap = b.w0 - a.w1 - 1
            if (gap > MAX_GAP) continue
            if (para(a.w1) != para(b.w0)) continue
            // The words between hold at most one whole sentence: one full stop among them, and the last of them
            // may end it. A highlight that stops mid-sentence counts the rest of that sentence as the gap.
            val stops = (a.w1 + 1 until b.w0).count { ends(it) }
            if (stops > 1) continue
            if (gap < bestGap || (gap == bestGap && h.w1 < made.w0)) { best = h; bestGap = gap }
        }
        return best
    }

    private fun joinable(h: Highlight) = !h.picture && h.w0 >= 0 && h.w1 >= h.w0

    /**
     * [a] and [b] as one highlight, in place of both, keeping the earlier one's id, colour, look and date. Notes
     * are put one under the other, tags and pictures are kept from both. [text] gives the words from i to j.
     * The list is returned as it was when either one is missing.
     */
    fun join(all: List<Highlight>, words: List<Word>, text: (Int, Int) -> String, aId: String, bId: String): List<Highlight> {
        val x = all.firstOrNull { it.id == aId } ?: return all
        val y = all.firstOrNull { it.id == bId } ?: return all
        if (words.isEmpty() || !joinable(x) || !joinable(y)) return all
        val (first, second) = if (x.w0 <= y.w0) x to y else y to x
        val lo = minOf(first.w0, second.w0).coerceIn(words.indices)
        val hi = maxOf(first.w1, second.w1).coerceIn(words.indices)
        val moved = Highlights.resize(listOf(first), words, text, first.id, lo, hi).first()
        val note = listOf(first.note.trim(), second.note.trim()).filter { it.isNotEmpty() }.distinct().joinToString("\n\n")
        val one = moved.copy(
            note = note,
            tags = (first.tags + second.tags).distinctBy { it.lowercase() },
            pictures = (first.pictures + second.pictures).distinct(),
            createdAt = listOf(first.createdAt, second.createdAt).filter { it > 0 }.minOrNull() ?: 0L,
            // What AI wrote about one half does not fit the whole.
            about = "", headline = "", links = emptyList(), colourIdea = -1,
        )
        return all.filterNot { it.id == second.id }.map { if (it.id == first.id) one else it }
    }
}
