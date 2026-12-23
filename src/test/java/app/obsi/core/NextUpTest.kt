package app.obsi.core

import app.obsi.core.player.NextUp
import app.obsi.core.player.PlayerRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextUpTest {
    @Test fun secondsLeftCountsRealTimeAtTheSpeed() {
        assertEquals(10, NextUp.secondsLeft(590.0, 600.0, 1f))
        // At 2x, 10 seconds of lesson go by in 5.
        assertEquals(5, NextUp.secondsLeft(590.0, 600.0, 2f))
        // A part of a second still counts as one, so the card never reads "in 0" while it plays.
        assertEquals(1, NextUp.secondsLeft(599.6, 600.0, 1f))
        assertEquals(0, NextUp.secondsLeft(600.0, 600.0, 1f))
    }

    @Test fun unknownLengthGivesNothing() {
        assertNull(NextUp.secondsLeft(10.0, 0.0, 1f))
        assertNull(NextUp.secondsLeft(-1.0, 100.0, 1f))
    }

    @Test fun showsOnlyInTheLastSecondsWhilePlaying() {
        assertTrue(NextUp.showing(true, 5, 600.0))
        assertTrue(NextUp.showing(true, 1, 600.0))
        assertFalse(NextUp.showing(true, 6, 600.0))
        assertFalse(NextUp.showing(true, 0, 600.0))
        assertFalse("paused", NextUp.showing(false, 3, 600.0))
        assertFalse("unknown", NextUp.showing(true, null, 600.0))
        // A clip under 20 seconds would count down the whole time.
        assertFalse(NextUp.showing(true, 3, 12.0))
    }

    @Test fun wordsAndStoppedState() {
        assertEquals("Next lesson in 4", NextUp.countWords("lesson", 4))
        assertEquals("Next episode in 1", NextUp.countWords("episode", 0))
        assertTrue(NextUp.stopped(PlayerRules.SLEEP_AT_END.toLong()))
        assertFalse(NextUp.stopped(0L))
        assertFalse("a timer in minutes is not the end of this one", NextUp.stopped(System.currentTimeMillis() + 60_000))
    }
}
