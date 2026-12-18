package app.obsi.core.widget

import app.obsi.core.data.CardImages
import app.obsi.core.data.Cloze
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import app.obsi.core.data.ReviewQueue
import app.obsi.core.data.VocabReview
import app.obsi.core.data.VocabWord

/**
 * The Review widget's rules, with no Android in them so they can be tested: which card shows, what its
 * front and answer say, and the short lines around it. The schedule rules are Review's own ([ReviewQueue]).
 */
object ReviewPick {
    /** A highlight or a quote you added. */
    const val HIGHLIGHT = 0
    /** A saved word: the front is the word, the answer its meaning. */
    const val WORD = 1
    /** A card you wrote: a front and a back. */
    const val OWN = 2

    /** One card the widget can show. [wordKey] is set for saved words, cards and quotes, which keep their schedule on the word. */
    data class Card(
        val id: String, val kind: Int, val text: String, val note: String, val source: String,
        val madeAt: Long, val context: String = "", val wordKey: String? = null,
    )

    /** What today's Review has: the card to show, how many are left, and when the next one comes when none are. */
    data class Pick(val card: Card?, val total: Int, val dueIds: Set<String>, val nextAt: Long?)

    /** One card's two sides. [gap] is the hidden word in [front], when there is one. */
    data class Face(val ask: String, val front: String, val gap: Cloze.Gap?, val answer: String, val detail: String, val source: String)

    fun of(h: WidgetCard) = Card(h.id, HIGHLIGHT, h.text, h.note, h.source, h.madeAt)

    /** A saved word, card or quote, as Review shows it ([app.obsi.core.ui.ReviewEntry.of]). */
    fun of(w: VocabWord) = Card(
        VocabReview.id(w),
        when (w.kind) { "" -> WORD; "card" -> OWN; else -> HIGHLIGHT },
        w.word, w.meaning, listOf(w.source, w.app).filter { it.isNotBlank() }.distinct().joinToString(" · "),
        w.addedAt, w.context, w.key,
    )

    /** The card to show now, like Review: learning first, then due, then new, within the daily limits. */
    fun pick(cards: List<Card>, schedule: Map<String, ReviewCard>, now: Long, newPerDay: Int, maxPerDay: Int): Pick {
        val p = ReviewQueue.build(cards.map { ReviewQueue.Item(it.id, it.madeAt, it) }, schedule, now, newPerDay, maxPerDay)
        val ids = (p.learning + p.due + p.new).map { it.id }.toSet()
        val next = p.next()?.first?.value
        return Pick(next, p.total, ids, if (next == null) nextAt(cards, schedule, now, p.learningLater) else null)
    }

    /**
     * When a card is next ready, or null when none will be (nothing picked). A card held back by the daily
     * limits, or skipped until tomorrow, comes tomorrow.
     */
    fun nextAt(cards: List<Card>, schedule: Map<String, ReviewCard>, now: Long, learningLater: Long? = null): Long? {
        val tomorrow = ReviewCards.nextDayStart(now)
        var best = learningLater
        for (c in cards) {
            val s = schedule[c.id] ?: continue
            if (!s.chosen || s.dropped) continue
            val at = when {
                s.buriedUntil > now -> s.buriedUntil
                s.kind == ReviewCard.NEW -> tomorrow
                s.due > now -> s.due
                else -> tomorrow
            }
            best = minOf(best ?: Long.MAX_VALUE, at)
        }
        return best
    }

    /** The two sides of [c]. [gap] is the word to hide, from [Cloze.turn], when recall is on. */
    fun face(c: Card, gap: Cloze.Gap?): Face = when (c.kind) {
        WORD -> Face("What does it mean?", c.text, null, c.note.ifBlank { "No meaning saved yet." }, c.context, c.source)
        OWN -> Face("", CardImages.text(c.text), null, CardImages.text(c.note), c.context, c.source)
        else -> {
            val quote = c.text.ifBlank { c.note }
            val g = gap?.takeIf { c.text.isNotBlank() && it.start >= 0 && it.end <= quote.length && it.start < it.end }
            Face(
                if (g != null) "Which word is missing?" else "",
                quote, g, "",
                if (c.text.isNotBlank()) c.note else "",
                c.source,
            )
        }
    }

    /**
     * The front as the widget shows it: the text, cut near the gap when it is long so the gap is in view,
     * and where the gap is in what is shown. Before the answer the gap is a blank line; after, the word.
     */
    fun shown(f: Face, revealed: Boolean, max: Int = 240): Pair<String, IntRange?> {
        val space = Regex("""\s+""")
        var text: String
        var gap = f.gap
        if (gap == null) text = f.front.trim().replace(space, " ")
        else {
            // Each part is squeezed on its own, so the gap still points at the hidden word.
            val pre = f.front.substring(0, gap.start).trimStart().replace(space, " ")
            val word = f.front.substring(gap.start, gap.end)
            text = pre + word + f.front.substring(gap.end).trimEnd().replace(space, " ")
            gap = Cloze.Gap(pre.length, pre.length + word.length)
        }
        if (gap != null && text.length > max && gap.end > max - 40) {
            var start = (gap.start - max / 2).coerceAtLeast(0)
            val cut = text.indexOf(' ', start)
            if (start > 0 && cut in start until gap.start) start = cut + 1
            if (start > 0) {
                text = "…" + text.substring(start)
                gap = Cloze.Gap(gap.start - start + 1, gap.end - start + 1)
            }
        }
        if (gap == null) return text to null
        if (revealed) return text to (gap.start until gap.end)
        val blank = "_".repeat((gap.end - gap.start).coerceIn(4, 10))
        return (text.substring(0, gap.start) + blank + text.substring(gap.end)) to (gap.start until gap.start + blank.length)
    }

    /** The header: how many cards Review has today. */
    fun count(n: Int): String = when {
        n <= 0 -> "Review"
        n == 1 -> "1 to review"
        else -> "$n to review"
    }

    /** When the next card comes, for the "All done for today" side. Null when there is none. */
    fun next(at: Long?, now: Long): String? {
        if (at == null) return null
        val ms = (at - now).coerceAtLeast(0L)
        val tomorrow = ReviewCards.nextDayStart(now)
        return when {
            ms < 60 * ReviewCards.MINUTE -> "Next card in ${(ms / ReviewCards.MINUTE).coerceAtLeast(1)} min"
            at < tomorrow -> "Next card in ${Math.round(ms / (60.0 * ReviewCards.MINUTE))} h"
            at < tomorrow + ReviewCards.DAY -> "Next card tomorrow"
            else -> "Next card in ${(ReviewCards.dayStart(at) - ReviewCards.dayStart(now) + ReviewCards.DAY / 2) / ReviewCards.DAY} days"
        }
    }
}
