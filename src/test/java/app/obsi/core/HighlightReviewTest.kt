package app.obsi.core

import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightReview
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import app.obsi.core.data.ReviewSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Review every app uses: only highlights you picked to memorize come up, with the schedule and the daily limits. */
class HighlightReviewTest {
    /** A video, article or lesson, as any app keeps it. */
    private data class Item(val id: String, val highlights: List<Highlight>, val addedAt: Long = 0L)

    private val source = ReviewSource<Item>({ it.highlights }, { it.addedAt })
    private val day = ReviewCards.DAY
    private val start = 30 * day

    private fun today(items: List<Item>, cards: Map<String, ReviewCard>, now: Long) =
        HighlightReview.today(items, source, cards, newPerDay = 20, maxPerDay = 200, now = now)

    private fun count(items: List<Item>, cards: Map<String, ReviewCard>, now: Long) =
        HighlightReview.todayCount(items, source, emptyList(), cards, newPerDay = 20, maxPerDay = 200, now = now)

    // ObsiLearn used to count every highlight as due a day after it was made, so its badge said "3 due"
    // and then Review was empty. Now a highlight is due only once you pick it.
    @Test fun aHighlightIsDueOnlyOncePicked() {
        val v = Item("lesson", listOf(Highlight("a", 1.0, 2.0, "text", createdAt = 1_000L), Highlight("b", 3.0, 4.0, "more", createdAt = 1_000L)))
        assertTrue(today(listOf(v), emptyMap(), start + 100 * day).isEmpty())
        assertEquals(0, count(listOf(v), emptyMap(), start + 100 * day))
        val picked = mapOf("b" to ReviewCard("b", chosen = true))
        assertEquals(listOf("b"), today(listOf(v), picked, start).map { it.highlight.id })
        assertEquals(1, count(listOf(v), picked, start))
    }

    @Test fun aDroppedHighlightNeverComesBack() {
        val v = Item("v", listOf(Highlight("n1", 1.0, 2.0, "text")))
        val cards = mapOf("n1" to ReviewCard("n1", 0L, 0, dropped = true, chosen = true))
        assertTrue(today(listOf(v), cards, start + 10 * day).isEmpty())
    }

    @Test fun aKeptHighlightWaitsForItsNextDate() {
        val v = Item("v", listOf(Highlight("n1", 1.0, 2.0, "text")))
        val cards = mapOf("n1" to ReviewCard("n1", due = start + 5 * day, step = 1, state = ReviewCard.REVIEW, chosen = true))
        assertTrue(today(listOf(v), cards, start + 4 * day).isEmpty())
        assertEquals(1, today(listOf(v), cards, start + 5 * day).size)
    }

    @Test fun aMarkWithNoWordsOrNoteIsNotReviewed() {
        val v = Item("v", listOf(Highlight("m", 1.0, 1.0, "", "")))
        assertTrue(HighlightReview.all(listOf(v), source).isEmpty())
        assertTrue(today(listOf(v), mapOf("m" to ReviewCard("m", chosen = true)), start).isEmpty())
    }

    @Test fun theLongestWaitingComesFirst() {
        val a = Item("a", listOf(Highlight("old", 1.0, 2.0, "old text")))
        val b = Item("b", listOf(Highlight("new", 1.0, 2.0, "new text")))
        val cards = mapOf(
            "old" to ReviewCard("old", due = start - 3 * day, step = 1, state = ReviewCard.REVIEW, chosen = true),
            "new" to ReviewCard("new", due = start - day, step = 1, state = ReviewCard.REVIEW, chosen = true),
        )
        assertEquals(listOf("old", "new"), today(listOf(b, a), cards, start).map { it.highlight.id })
    }

    @Test fun aHighlightIsNeverOlderThanItsItem() {
        val v = Item("v", listOf(Highlight("h", 1.0, 2.0, "text", createdAt = 0L)), addedAt = 5 * day)
        assertEquals(5 * day, HighlightReview.all(listOf(v), source).single().madeAt)
    }
}
