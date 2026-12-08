package app.obsi.core

import app.obsi.core.ai.ColourCoach
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ColourCoachTest {
    @Test fun theColourIsOnTheFirstLine() {
        val a = ColourCoach.parse("Red\nThe word \"however\" marks a limit. Ask: what should I be careful about?")!!
        assertEquals(1, a.colour)
        assertEquals("The word \"however\" marks a limit.", a.why)
    }

    @Test fun aJobWordOrBoldWorksToo() {
        assertEquals(2, ColourCoach.parse("**Proof**\nIt is a study with numbers.")!!.colour)
        assertEquals(5, ColourCoach.parse("Orange: you may want to test this. Note: do naps count?")!!.colour)
        assertEquals("you may want to test this. Note: do naps count?", ColourCoach.parse("Orange: you may want to test this. Note: do naps count?")!!.why)
    }

    @Test fun noneMeansLeaveItBlank() {
        assertEquals(-1, ColourCoach.parse("None\nThis is a filler sentence.")!!.colour)
    }

    @Test fun aReplyWithNoColourOrNoReasonIsNoAnswer() {
        assertNull(ColourCoach.parse("I think this is about sleep."))
        assertNull(ColourCoach.parse("Blue"))
        assertNull(ColourCoach.parse(""))
    }

    @Test fun theInputIsCutShort() {
        val s = ColourCoach.input("x".repeat(5000), "y".repeat(5000))
        assert(s.length < 1600) { s.length }
    }
}
