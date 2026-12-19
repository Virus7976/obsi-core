package app.obsi.core

import app.obsi.core.data.QueueAt
import app.obsi.core.data.QueueOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueOrderTest {
    private val start = QueueOrder(listOf("a", "b", "c"))

    @Test fun playNextGoesFirstAndKeepsTheOrderGiven() {
        assertEquals(listOf("x", "y", "a", "b", "c"), start.put(listOf("x", "y"), QueueAt.NEXT).ids)
        // a second Play next goes in front of the first: it is the one that plays next now
        val twice = start.put(listOf("x"), QueueAt.NEXT).put(listOf("y"), QueueAt.NEXT)
        assertEquals(listOf("y", "x", "a", "b", "c"), twice.ids)
    }

    @Test fun addToEndGoesLast() {
        assertEquals(listOf("a", "b", "c", "x", "y"), start.put(listOf("x", "y"), QueueAt.END).ids)
        assertEquals(listOf("x"), QueueOrder().put(listOf("x"), QueueAt.END).ids)
    }

    @Test fun afterPicksKeepsTheOrderOverSeveralAdds() {
        // nothing picked yet: right after what plays now
        val one = start.put(listOf("x"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("x", "a", "b", "c"), one.ids)
        val two = one.put(listOf("y"), QueueAt.AFTER_PICKS)
        val three = two.put(listOf("z", "w"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("x", "y", "z", "w", "a", "b", "c"), three.ids)
    }

    @Test fun afterPicksGoesAfterPlayNext() {
        val q = start.put(listOf("x"), QueueAt.NEXT).put(listOf("y"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("x", "y", "a", "b", "c"), q.ids)
        // Play next still jumps the whole run, and the run grows behind it
        val more = q.put(listOf("p"), QueueAt.NEXT).put(listOf("z"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("p", "x", "y", "z", "a", "b", "c"), more.ids)
    }

    @Test fun addingWhatIsQueuedMovesItInsteadOfDuplicating() {
        assertEquals(listOf("c", "a", "b"), start.put(listOf("c"), QueueAt.NEXT).ids)
        assertEquals(listOf("b", "c", "a"), start.put(listOf("a"), QueueAt.END).ids)
        assertEquals(listOf("c", "a", "b"), start.put(listOf("c"), QueueAt.AFTER_PICKS).ids)
        // the same id twice in one add counts once
        assertEquals(listOf("x", "a", "b", "c"), start.put(listOf("x", "x"), QueueAt.NEXT).ids)
        val q = start.put(listOf("b", "x"), QueueAt.NEXT)
        assertEquals(listOf("b", "x", "a", "c"), q.ids)
        assertEquals(q.ids.distinct(), q.ids)
    }

    @Test fun aNewCurrentItemResetsTheAfterPicksPoint() {
        val picked = start.put(listOf("x"), QueueAt.NEXT).put(listOf("y"), QueueAt.AFTER_PICKS)
        assertEquals(setOf("x", "y"), picked.picks)
        // x starts playing: it leaves the queue, and the next pick goes right after it, before y
        val playing = picked.without("x").newCurrent()
        assertTrue(playing.picks.isEmpty())
        assertEquals(listOf("z", "y", "a", "b", "c"), playing.put(listOf("z"), QueueAt.AFTER_PICKS).ids)
    }

    @Test fun movingAPickToTheEndTakesItOutOfTheRun() {
        val picked = start.put(listOf("x"), QueueAt.NEXT)
        val moved = picked.put(listOf("x"), QueueAt.END)
        assertEquals(listOf("a", "b", "c", "x"), moved.ids)
        assertTrue(moved.picks.isEmpty())
        assertEquals(listOf("y", "a", "b", "c", "x"), moved.put(listOf("y"), QueueAt.AFTER_PICKS).ids)
    }

    @Test fun removingAPickKeepsTheRestOfTheRun() {
        val picked = start.put(listOf("x", "y"), QueueAt.AFTER_PICKS).without("x")
        assertEquals(setOf("y"), picked.picks)
        assertEquals(listOf("y", "z", "a", "b", "c"), picked.put(listOf("z"), QueueAt.AFTER_PICKS).ids)
    }

    // Play next in the apps is AFTER_PICKS: Spotify's order, not "the newest pick jumps the rest".
    @Test fun playNextPicksPlayInTheOrderPicked() {
        val q = start.put(listOf("x"), QueueAt.AFTER_PICKS).put(listOf("y"), QueueAt.AFTER_PICKS).put(listOf("z"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("x", "y", "z", "a", "b", "c"), q.ids)
        // Add to queue in between does not join the run: it goes to the end, and the next Play next still follows z
        val mixed = q.put(listOf("e"), QueueAt.END).put(listOf("w"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("x", "y", "z", "w", "a", "b", "c", "e"), mixed.ids)
    }

    @Test fun playNextOnSomethingQueuedMovesItUpOnce() {
        // c waits at the end; Play next brings it to the front, and it shows once
        val q = start.put(listOf("c"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("c", "a", "b"), q.ids)
        assertEquals(setOf("c"), q.picks)
        // a second Play next goes after c, not in front of it
        assertEquals(listOf("c", "b", "a"), q.put(listOf("b"), QueueAt.AFTER_PICKS).ids)
    }

    @Test fun playNextOnAnEmptyQueue() {
        val q = QueueOrder().put(listOf("x"), QueueAt.AFTER_PICKS).put(listOf("y"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("x", "y"), q.ids)
        assertEquals(listOf("x", "y", "e"), q.put(listOf("e"), QueueAt.END).ids)
    }

    @Test fun severalPickedTogetherKeepTheirOrderAndLaterPicksFollow() {
        val q = start.put(listOf("x", "y"), QueueAt.AFTER_PICKS).put(listOf("z"), QueueAt.AFTER_PICKS)
        assertEquals(listOf("x", "y", "z", "a", "b", "c"), q.ids)
    }
}
