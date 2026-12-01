package app.obsi.core

import app.obsi.core.data.Fsrs
import app.obsi.core.data.ReviewCard
import app.obsi.core.data.ReviewCards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FsrsTest {
    private val day = ReviewCards.DAY

    @Test fun waitsGrowEachKeep() {
        var now = 0L
        var c: ReviewCard? = null
        val waits = ArrayList<Long>()
        repeat(5) {
            c = ReviewCards.next(c, "h", now)
            waits += (c!!.due - now) / day
            now = c!!.due
        }
        assertEquals(4L, waits[0])
        for (i in 1 until waits.size) assertTrue("waits $waits", waits[i] > waits[i - 1] * 2)
    }

    @Test fun lateReviewGrowsMore() {
        val c = ReviewCards.next(null, "h", 0L)
        val onTime = ReviewCards.next(c, "h", c.due)
        val late = ReviewCards.next(c, "h", c.due + 20 * day)
        assertTrue(late.stability > onTime.stability)
    }

    @Test fun oldLadderCardContinues() {
        val old = ReviewCard("h", due = 10 * day, step = 3)
        val n = ReviewCards.next(old, "h", 10 * day)
        assertTrue((n.due - 10 * day) / day > 7)
        assertEquals(4, n.step)
    }

    @Test fun retrievabilityIsNinetyAtStability() {
        assertEquals(0.9, Fsrs.retrievability(10.0, 10.0), 0.001)
    }
}
