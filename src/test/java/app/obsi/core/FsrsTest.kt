package app.obsi.core

import app.obsi.core.data.Fsrs
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import app.obsi.core.data.ReviewCards.Companion.GOOD
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FSRS-6 as in Anki (py-fsrs defaults). */
class FsrsTest {
    private val day = ReviewCards.DAY

    @Test fun retrievabilityIsNinetyAtStability() {
        assertEquals(0.9, Fsrs.retrievability(10.0, 10.0), 0.0001)
    }

    @Test fun intervalIsStabilityAtNinetyPercent() {
        assertEquals(10L, Fsrs.interval(10.0))
        assertEquals(2L, Fsrs.interval(Fsrs.first(GOOD).first))
    }

    @Test fun firstMemoryUsesDefaults() {
        assertEquals(2.3065, Fsrs.first(3).first, 1e-9)
        assertEquals(0.212, Fsrs.first(1).first, 1e-9)
        assertEquals((6.4133 - Math.exp(0.8334 * 2) + 1), Fsrs.first(3).second, 1e-9)
    }

    @Test fun waitsGrowEachGoodReview() {
        var now = 0L
        var c: ReviewCard? = null
        // Through the learning steps first.
        c = ReviewCards.answer(c, "h", GOOD, now); now = c.due
        c = ReviewCards.answer(c, "h", GOOD, now); now = c.due
        val waits = ArrayList<Long>()
        repeat(5) { c = ReviewCards.answer(c, "h", GOOD, now); waits += (c!!.due - now) / day; now = c!!.due }
        for (i in 1 until waits.size) assertTrue("waits $waits", waits[i] > waits[i - 1])
    }

    @Test fun lateReviewGrowsMore() {
        val onTime = Fsrs.recall(10.0, 5.0, Fsrs.retrievability(10.0, 10.0), 3)
        val late = Fsrs.recall(10.0, 5.0, Fsrs.retrievability(30.0, 10.0), 3)
        assertTrue(late > onTime)
    }

    @Test fun forgettingNeverGrowsStability() {
        for (s in listOf(0.5, 3.0, 20.0, 200.0)) assertTrue(Fsrs.forget(s, 5.0, 0.8) <= s)
    }

    @Test fun difficultyGoesUpOnAgainDownOnGood() {
        assertTrue(Fsrs.nextDifficulty(5.0, 1) > 5.0)
        assertTrue(Fsrs.nextDifficulty(5.0, 3) <= 5.0)
    }

    @Test fun fuzzStaysNear() {
        assertEquals(2L, Fsrs.fuzz(2L, 0.99))
        for (r in listOf(0.0, 0.5, 0.999)) { val f = Fsrs.fuzz(30L, r); assertTrue("$f", f in 27L..33L) }
    }

    @Test fun oldKeptCardContinues() {
        val old = ReviewCard("h", due = 10 * day, step = 3)
        val n = ReviewCards.next(old, "h", 10 * day)
        assertTrue((n.due - 10 * day) / day > 7)
        assertEquals(4, n.step)
    }
}
