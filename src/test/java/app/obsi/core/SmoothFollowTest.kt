package app.obsi.core

import app.obsi.core.ui.SmoothFollow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SmoothFollowTest {
    @Test fun theLineSitsAThirdOfTheWayDown() {
        // A line at 1000 px on a 900 px page: scrolled so it is 297 px from the top.
        assertEquals(703, SmoothFollow.target(1000, 900, 5000))
    }

    @Test fun theTargetStaysInsideThePage() {
        // Near the start there is nothing above to scroll to.
        assertEquals(0, SmoothFollow.target(100, 900, 5000))
        // Near the end it stops at the bottom of the page.
        assertEquals(4000, SmoothFollow.target(9000, 900, 4000))
        // A page shorter than the view does not scroll at all.
        assertEquals(0, SmoothFollow.target(500, 900, -50))
    }

    @Test fun onlyAFarPlaceIsAJump() {
        assertFalse(SmoothFollow.far(1000, 1060, 900))
        assertFalse(SmoothFollow.far(1000, 2700, 900))
        assertTrue(SmoothFollow.far(1000, 2900, 900))
        assertTrue(SmoothFollow.far(5000, 100, 900))
        // Not laid out yet: never a jump.
        assertFalse(SmoothFollow.far(0, 10_000, 0))
    }

    @Test fun fromRestItGlidesThereWithoutOvershooting() {
        var m = SmoothFollow.Motion(0.0)
        var last = 0.0
        repeat(120) {
            m = SmoothFollow.step(m, 60.0, 1.0 / 60)
            assertTrue("moves on, never back", m.pos >= last - 1e-9)
            assertTrue("never past the line", m.pos <= 60.0 + 1e-9)
            last = m.pos
        }
        assertTrue(SmoothFollow.settled(m, 60.0))
    }

    @Test fun aLineMovesInAboutASecond() {
        var m = SmoothFollow.Motion(0.0)
        repeat(30) { m = SmoothFollow.step(m, 60.0, 1.0 / 60) }
        // Half a second in, most of the way there but still easing.
        assertTrue(m.pos > 35 && m.pos < 60)
        repeat(42) { m = SmoothFollow.step(m, 60.0, 1.0 / 60) }
        assertTrue("within a pixel after 1.2 s", abs(m.pos - 60.0) < 1.0)
    }

    @Test fun aNewLineBendsTheMotionInsteadOfRestarting() {
        var m = SmoothFollow.Motion(0.0)
        repeat(15) { m = SmoothFollow.step(m, 60.0, 1.0 / 60) }
        val before = m
        // The next line comes while it still moves: the speed carries on, there is no jump or stop.
        val after = SmoothFollow.step(before, 120.0, 1.0 / 60)
        assertTrue(after.vel > 0 && after.vel >= before.vel * 0.9)
        assertTrue(abs(after.pos - (before.pos + before.vel / 60)) < 2.0)
    }

    @Test fun theSameAtAnyFrameRate() {
        var a = SmoothFollow.Motion(0.0)
        var b = SmoothFollow.Motion(0.0)
        repeat(60) { a = SmoothFollow.step(a, 200.0, 1.0 / 60) }
        repeat(120) { b = SmoothFollow.step(b, 200.0, 1.0 / 120) }
        assertEquals(a.pos, b.pos, 1e-6)
        assertEquals(a.vel, b.vel, 1e-6)
    }

    @Test fun aLongFrameNeverRacesPast() {
        val m = SmoothFollow.step(SmoothFollow.Motion(0.0), 300.0, 5.0)
        assertTrue(m.pos in 0.0..300.0)
        // No time, no move.
        val still = SmoothFollow.Motion(10.0, 5.0)
        assertEquals(still, SmoothFollow.step(still, 300.0, 0.0))
    }
}
