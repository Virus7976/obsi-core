package app.obsi.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackStepsTest {
    @Test fun previousEarlyGoesBackLateRestarts() {
        assertEquals(TrackSteps.Back.PREVIOUS, TrackSteps.back(0.0, hasPrevious = true))
        assertEquals(TrackSteps.Back.PREVIOUS, TrackSteps.back(2.9, hasPrevious = true))
        // Exactly 3 seconds still goes back, like Media3's maxSeekToPreviousPosition.
        assertEquals(TrackSteps.Back.PREVIOUS, TrackSteps.back(3.0, hasPrevious = true))
        assertEquals(TrackSteps.Back.RESTART, TrackSteps.back(3.1, hasPrevious = true))
        assertEquals(TrackSteps.Back.RESTART, TrackSteps.back(600.0, hasPrevious = true))
    }

    @Test fun previousWithNothingBeforeAlwaysRestarts() {
        assertEquals(TrackSteps.Back.RESTART, TrackSteps.back(0.0, hasPrevious = false))
        assertEquals(TrackSteps.Back.RESTART, TrackSteps.back(120.0, hasPrevious = false))
    }

    @Test fun cardShowsTrackButtonsOnlyForASongInAQueueWithSomewhereToGo() {
        assertTrue(TrackSteps.cardButtons(queue = true, previous = true, next = false, song = true))
        assertTrue(TrackSteps.cardButtons(queue = true, previous = false, next = true, song = true))
        // A talk keeps the 10 second skips.
        assertFalse(TrackSteps.cardButtons(queue = true, previous = true, next = true, song = false))
        // Nothing before or after: the skips are more use.
        assertFalse(TrackSteps.cardButtons(queue = true, previous = false, next = false, song = true))
        // An app with no queue.
        assertFalse(TrackSteps.cardButtons(queue = false, previous = true, next = true, song = true))
    }

    @Test fun historyIsNewestFirstAndSkipsRepeats() {
        val h = StepHistory<String>(max = 50) { it }
        assertNull(h.peek())
        h.push("a"); h.push("b"); h.push("b"); h.push("c")
        assertEquals(3, h.size)
        assertEquals("c", h.pop())
        assertEquals("b", h.pop())
        assertEquals("a", h.peek())
        h.clear()
        assertNull(h.pop())
    }

    @Test fun historyDropsTheOldestPastItsLimit() {
        val h = StepHistory<Int>(max = 3) { it.toString() }
        (1..5).forEach { h.push(it) }
        assertEquals(3, h.size)
        assertEquals(5, h.pop())
        assertEquals(4, h.pop())
        assertEquals(3, h.pop())
        assertNull(h.pop())
    }

    @Test fun notHeldGoesOnAtOnce() {
        val g = AdvanceGate()
        assertTrue(g.ended(held = false))
        assertFalse(g.isWaiting)
        assertFalse(g.release(stillEnded = true))
    }

    @Test fun heldWaitsThenGoesOnWhenLetGo() {
        val g = AdvanceGate()
        assertFalse(g.ended(held = true))
        assertTrue(g.isWaiting)
        assertTrue(g.release(stillEnded = true))
        // Only once.
        assertFalse(g.release(stillEnded = true))
    }

    @Test fun heldThenPlayedAgainDoesNotJumpAhead() {
        val g = AdvanceGate()
        g.ended(held = true)
        // You pressed play or seeked back while the text was picked: it is no longer at its end.
        assertFalse(g.release(stillEnded = false))
        assertFalse(g.isWaiting)
    }

    @Test fun somethingElseStartingClearsTheWait() {
        val g = AdvanceGate()
        g.ended(held = true)
        g.reset()
        assertFalse(g.release(stillEnded = true))
    }

    @Test fun readingHoldCountsEveryPage() {
        val a = Any()
        val b = Any()
        ReadingHold.set(a, true)
        ReadingHold.set(b, true)
        assertTrue(ReadingHold.held.value)
        ReadingHold.set(a, false)
        // The other page still has text picked.
        assertTrue(ReadingHold.held.value)
        ReadingHold.set(b, false)
        assertFalse(ReadingHold.held.value)
        // Letting go twice is harmless.
        ReadingHold.set(b, false)
        assertFalse(ReadingHold.held.value)
    }
}
