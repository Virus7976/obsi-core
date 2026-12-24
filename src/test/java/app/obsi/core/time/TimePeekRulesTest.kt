package app.obsi.core.time

import app.obsi.core.time.TimePeekRules.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimePeekRulesTest {
    private val start = 1_000_000L
    private val school = TimeNow("School", "", start)
    private val math = TimeNow("School/Math", "", start + 60_000L)
    private val min = 60_000L

    private fun why(now: TimeNow?, seen: String?, lastMs: Long, nowMs: Long, on: Boolean = true, busy: Boolean = false, offer: String? = null, offered: String? = null) =
        TimePeekRules.why(on, now, seen, lastMs, nowMs, busy, offer, offered)

    @Test fun peeksWhenAScreenOpensWithATimerRunning() {
        assertEquals(Why.Open, why(school, null, 0L, start + 5 * min))
    }

    @Test fun nothingRunningOnOpenSaysNothing() {
        assertNull(why(null, null, 0L, start))
    }

    @Test fun startSwitchAndStopEachPeek() {
        assertEquals(Why.Change, why(school, "", 0L, start))
        assertEquals(Why.Change, why(math, TimePeekRules.key(school), start, start + 2 * min))
        assertEquals(Why.Stopped, why(null, TimePeekRules.key(math), start, start + 3 * min))
    }

    @Test fun peeksAgainOnlyAfterFifteenMinutes() {
        val seen = TimePeekRules.key(school)
        val last = start + 5 * min
        assertNull(why(school, seen, last, last + 14 * min))
        assertEquals(Why.Again, why(school, seen, last, last + 15 * min))
    }

    @Test fun offIsSilent() {
        assertNull(why(school, null, 0L, start, on = false))
        assertNull(why(null, TimePeekRules.key(school), start, start, on = false))
    }

    @Test fun busyHoldsThePeekUntilItEnds() {
        val seen = TimePeekRules.key(school)
        assertNull(why(math, seen, start, start + min, busy = true))
        // Once the menu or the player's controls close, the switch still shows.
        assertEquals(Why.Change, why(math, seen, start, start + 2 * min, busy = false))
    }

    @Test fun aSuggestionIsOfferedOncePerSuggestion() {
        assertEquals(Why.Offer, why(null, "", 0L, start, offer = "Watching/Veritasium"))
        assertNull(why(null, "", start, start + min, offer = "Watching/Veritasium", offered = "Watching/Veritasium"))
        assertEquals(Why.Offer, why(null, "", start, start + min, offer = "Watching/Kurzgesagt", offered = "Watching/Veritasium"))
        // Something running beats an offer.
        assertNull(why(school, TimePeekRules.key(school), start, start + min, offer = "Watching/Veritasium"))
    }

    @Test fun waitsUntilTheNextQuarterHour() {
        assertEquals(15 * min, TimePeekRules.waitMs(school, start, start))
        assertEquals(5 * min, TimePeekRules.waitMs(school, start, start + 10 * min))
        assertEquals(1_000L, TimePeekRules.waitMs(school, start, start + 20 * min))
    }

    @Test fun shortTimes() {
        assertEquals("0m", TimePeekRules.shortText(-3))
        assertEquals("19m", TimePeekRules.shortText(19))
        assertEquals("1h", TimePeekRules.shortText(60))
        assertEquals("1h 5m", TimePeekRules.shortText(65))
    }

    @Test fun pillWords() {
        assertEquals("Math · 19m", TimePeekRules.text(Why.Open, math, null, null, math.startMs + 19 * min))
        assertEquals("Stopped · Math", TimePeekRules.text(Why.Stopped, null, math, null, 0L))
        assertEquals("Track Veritasium?", TimePeekRules.text(Why.Offer, null, null, "Watching/Veritasium", 0L))
    }

    @Test fun thePillStaysInWhenItWouldSqueezeTheTitle() {
        // A folded player bar: 175dp for the title, a 134dp pill would leave it 41dp ("Sq…").
        assertEquals(true, TimePeekRules.tight(175f, 134f, 128f))
        // The open bar: room for both.
        assertEquals(false, TimePeekRules.tight(299f, 134f, 128f))
        // Room not known: the pill comes out as before.
        assertEquals(false, TimePeekRules.tight(Float.NaN, 134f, 128f))
    }
}
