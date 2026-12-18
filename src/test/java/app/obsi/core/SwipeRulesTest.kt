package app.obsi.core

import app.obsi.core.ui.SwipeRules
import org.junit.Assert.assertEquals
import org.junit.Test

class SwipeRulesTest {
    @Test fun onlyDistanceCountsNeverSpeed() {
        val line = 350f
        assertEquals(0, SwipeRules.side(20f, line))   // a tap that slid a little
        assertEquals(0, SwipeRules.side(349f, line))
        assertEquals(1, SwipeRules.side(350f, line))
        assertEquals(1, SwipeRules.side(1000f, line)) // a long pull is still the same one action
        assertEquals(-1, SwipeRules.side(-400f, line))
        assertEquals(0, SwipeRules.side(-100f, line))
    }

    @Test fun theRowSlowsPastTheLine() {
        assertEquals(100f, SwipeRules.resist(100f, 350f), 0.01f)
        assertEquals(400f, SwipeRules.resist(500f, 350f), 0.01f)
        assertEquals(-400f, SwipeRules.resist(-500f, 350f), 0.01f)
    }
}
