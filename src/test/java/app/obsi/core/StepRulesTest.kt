package app.obsi.core

import app.obsi.core.ui.StepRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StepRulesTest {
    @Test fun leftIsNextRightIsBackLikeAPage() {
        assertEquals(1, StepRules.way(-5f, rtl = false))
        assertEquals(-1, StepRules.way(5f, rtl = false))
        assertEquals(0, StepRules.way(0f, rtl = false))
        // Right to left mirrors it.
        assertEquals(1, StepRules.way(5f, rtl = true))
        assertEquals(-1, StepRules.way(-5f, rtl = true))
    }

    @Test fun onlyDistanceCountsForAStep() {
        val line = 40f
        assertEquals(0, StepRules.step(-39f, line))
        assertEquals(1, StepRules.step(-40f, line))
        assertEquals(1, StepRules.step(-400f, line))
        assertEquals(-1, StepRules.step(40f, line))
        assertEquals(0, StepRules.step(10f, line))
        assertEquals(1, StepRules.step(40f, line, rtl = true))
        assertEquals(0, StepRules.step(100f, 0f))
    }

    @Test fun theControlLeansLessPastTheLineAndNeverFar() {
        val line = 40f
        assertEquals(10f, StepRules.lean(20f, line), 0.01f)
        assertEquals(-20f, StepRules.lean(-40f, line), 0.01f)
        assertEquals(20f + 60f * 0.12f, StepRules.lean(100f, line), 0.01f)
        assertEquals(line, StepRules.lean(10_000f, line), 0.01f)
        assertEquals(0f, StepRules.lean(30f, 0f), 0.0f)
    }

    @Test fun aFarListJumpsBeforeItGlides() {
        assertNull(StepRules.glideJump(0))
        assertNull(StepRules.glideJump(StepRules.GLIDE_ROWS))
        assertEquals(StepRules.GLIDE_ROWS, StepRules.glideJump(StepRules.GLIDE_ROWS + 1))
        assertEquals(StepRules.GLIDE_ROWS, StepRules.glideJump(500))
    }
}
