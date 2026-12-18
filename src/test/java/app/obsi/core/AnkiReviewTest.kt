package app.obsi.core

import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import app.obsi.core.data.ReviewCards.Companion.AGAIN
import app.obsi.core.data.ReviewCards.Companion.GOOD
import app.obsi.core.data.ReviewQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnkiReviewTest {
    private val day = ReviewCards.DAY
    private val min = ReviewCards.MINUTE
    // Noon on some day, so the 4 am day start is clear of it.
    private val noon = ReviewCards.dayStart(1_800_000_000_000L) + 8 * 60 * min

    @Test fun newCardGoesThroughLearningSteps() {
        var c = ReviewCards.answer(null, "h", GOOD, noon)
        assertEquals(ReviewCard.LEARNING, c.state); assertEquals(10 * min, c.due - noon)
        c = ReviewCards.answer(c, "h", GOOD, c.due)
        assertEquals(ReviewCard.REVIEW, c.state); assertTrue(c.due - c.lastAt >= day)
    }

    @Test fun againOnNewIsOneMinute() {
        val c = ReviewCards.answer(null, "h", AGAIN, noon)
        assertEquals(min, c.due - noon); assertEquals(ReviewCard.LEARNING, c.state)
    }

    @Test fun failingAReviewCardRelearnsAndShrinks() {
        var c = ReviewCards.answer(null, "h", GOOD, noon)
        c = ReviewCards.answer(c, "h", GOOD, c.due)
        c = ReviewCards.answer(c, "h", GOOD, c.due)
        val before = c.stability
        val failed = ReviewCards.answer(c, "h", AGAIN, c.due)
        assertEquals(ReviewCard.RELEARNING, failed.state)
        assertEquals(1, failed.lapses)
        assertEquals(10 * min, failed.due - c.due)
        assertTrue(failed.stability < before)
        val back = ReviewCards.answer(failed, "h", GOOD, failed.due)
        assertEquals(ReviewCard.REVIEW, back.state)
        assertTrue(back.due - failed.due >= day)
    }

    @Test fun oldKeptCardIsAReviewCard() {
        val old = ReviewCard("h", due = noon, step = 3)
        assertEquals(ReviewCard.REVIEW, old.kind)
        assertEquals(ReviewCard.RELEARNING, ReviewCards.answer(old, "h", AGAIN, noon).state)
    }

    @Test fun labelsLikeAnki() {
        assertEquals("<1m", ReviewCards.waitLabel(min))
        assertEquals("<10m", ReviewCards.waitLabel(10 * min))
        assertEquals("18d", ReviewCards.waitLabel(18 * day))
        assertEquals("1.5mo", ReviewCards.waitLabel(45 * day))
        assertEquals("2.3y", ReviewCards.waitLabel((2.3 * 365 * day).toLong()))
    }

    private fun items(n: Int) = (0 until n).map { ReviewQueue.Item("h$it", noon - 2 * day + it, it) }
    /** Every one of the first [n] picked to memorize, not studied yet. */
    private fun picked(n: Int) = (0 until n).associate { "h$it" to ReviewCard("h$it", chosen = true) }

    @Test fun newCardsHaveADailyLimit() {
        val p = ReviewQueue.build(items(738), picked(738), noon, newPerDay = 20, reviewsPerDay = 200)
        assertEquals(20, p.new.size)
        assertEquals(0, p.due.size)
    }

    @Test fun newCardsStudiedTodayCountAgainstTheLimit() {
        val studied = (0 until 15).associate { "h$it" to ReviewCards.answer(ReviewCard("h$it", chosen = true), "h$it", GOOD, noon - min).let { c -> c.copy(due = noon + day) } }
        val p = ReviewQueue.build(items(738), picked(738) + studied, noon, newPerDay = 20, reviewsPerDay = 200)
        assertEquals(5, p.new.size)
    }

    @Test fun learningComesFirstThenDueThenNew() {
        val cards = mapOf(
            "h0" to ReviewCard("h0", due = noon - 1, state = ReviewCard.LEARNING, firstAt = noon - min, chosen = true),
            "h1" to ReviewCard("h1", due = noon - day, step = 2, stability = 3.0, state = ReviewCard.REVIEW, firstAt = 1, lastAt = noon - 4 * day, chosen = true),
            "h2" to ReviewCard("h2", chosen = true),
        )
        val p = ReviewQueue.build(items(3), cards, noon, 20, 200)
        assertEquals("h0", p.next()!!.first.id); assertEquals(ReviewQueue.LEARN, p.next()!!.second)
        assertEquals(listOf("h1"), p.due.map { it.id })
        assertEquals(listOf("h2"), p.new.map { it.id })
    }

    @Test fun buriedAndDroppedStayAway() {
        val cards = mapOf("h0" to ReviewCard("h0", buriedUntil = noon + day, chosen = true), "h1" to ReviewCard("h1", dropped = true, chosen = true), "h2" to ReviewCard("h2", chosen = true))
        assertEquals(listOf("h2"), ReviewQueue.build(items(3), cards, noon, 20, 200).new.map { it.id })
    }

    @Test fun learningShowsEarlyWhenNothingElseIsLeft() {
        val cards = mapOf("h0" to ReviewCard("h0", due = noon + 5 * min, state = ReviewCard.LEARNING, firstAt = noon, chosen = true))
        val p = ReviewQueue.build(items(1), cards, noon, 20, 200)
        assertEquals(listOf("h0"), p.learning.map { it.id })
    }

    @Test fun onlyPickedHighlightsComeUp() {
        val cards = mapOf("h1" to ReviewCard("h1", chosen = true), "h2" to ReviewCard("h2", due = noon - day, step = 3, firstAt = 1))
        assertEquals(listOf("h1"), ReviewQueue.build(items(3), cards, noon, 20, 200).let { it.new + it.due }.map { it.id })
    }

    @Test fun aPickedHighlightIsReadyAtOnce() {
        val fresh = listOf(ReviewQueue.Item("x", noon - min, 0))
        assertEquals(1, ReviewQueue.build(fresh, mapOf("x" to ReviewCard("x", chosen = true)), noon, 20, 200).new.size)
    }

    @Test fun aSkippedLearningCardDoesNotShowEarly() {
        val cards = mapOf("h0" to ReviewCard("h0", due = noon + 5 * min, state = ReviewCard.LEARNING, firstAt = noon, chosen = true, buriedUntil = noon + day))
        val p = ReviewQueue.build(items(1), cards, noon, 20, 200)
        assertEquals(0, p.total)
    }

    @Test fun aReviewFailedTodayCountsAgainstTheLimit() {
        val failed = ReviewCard("h0", due = noon + 10 * min, state = ReviewCard.RELEARNING, firstAt = 1, lastAt = noon - min, chosen = true)
        val due = ReviewCard("h1", due = noon - day, state = ReviewCard.REVIEW, stability = 3.0, firstAt = 1, lastAt = noon - 4 * day, chosen = true)
        val p = ReviewQueue.build(items(2), mapOf("h0" to failed, "h1" to due), noon, 20, reviewsPerDay = 1)
        assertEquals(0, p.due.size)
    }

    @Test fun oneCountForEveryPlace() {
        val made = (0 until 3).map { "h$it" to noon - day }
        val cards = picked(2)
        // Two picked highlights and one card from another app.
        assertEquals(3, app.obsi.core.ReviewCount.count(made, cards, others = 1, now = noon, newPerDay = 20, maxPerDay = 200))
        // The other app's cards count as reviews, inside the daily limit.
        assertEquals(2, app.obsi.core.ReviewCount.count(made, cards, others = 5, now = noon, newPerDay = 20, maxPerDay = 0).let { it - 5 })
    }

    @Test fun summaryForStats() {
        val cards = listOf(
            ReviewCard("a", chosen = true),
            ReviewCard("b", chosen = true, state = ReviewCard.REVIEW, due = noon + 2 * day, lastAt = noon - min, stability = 30.0, firstAt = 1),
            ReviewCard("c", chosen = true, dropped = true, lastAt = noon - 2 * day),
        )
        assertEquals(app.obsi.core.ReviewCount.Summary(2, 1, 1, 1), app.obsi.core.ReviewCount.summary(cards, noon))
    }
}
