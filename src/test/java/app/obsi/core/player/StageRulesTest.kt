package app.obsi.core.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StageRulesTest {
    private val room = 2000f
    private val width = 1080f
    private val least = 300f

    @Test fun wideVideoGetsItsOwnShape() {
        val h = StageRules.heights(room, width, 16f / 9f, least)
        assertEquals(607.5f, h[StageRules.NATURAL], 0.5f)
        assertEquals(room, h[StageRules.VIDEO_ONLY], 0f)
        // Small is smaller than natural, never below the least.
        assertTrue(h[StageRules.SMALL] < h[StageRules.NATURAL])
        assertTrue(h[StageRules.SMALL] >= least)
    }

    @Test fun tallVideoLeavesRoomToRead() {
        val h = StageRules.heights(room, width, 9f / 16f, least)
        assertEquals(room * 0.62f, h[StageRules.NATURAL], 0.5f)
        assertEquals(room * 0.3f, h[StageRules.SMALL], 0.5f)
    }

    @Test fun unknownShapeIsWide() {
        val a = StageRules.heights(room, width, 0f, least)
        val b = StageRules.heights(room, width, 16f / 9f, least)
        assertEquals(b[StageRules.NATURAL], a[StageRules.NATURAL], 0.01f)
        val c = StageRules.heights(room, width, Float.NaN, least)
        assertEquals(b[StageRules.NATURAL], c[StageRules.NATURAL], 0.01f)
    }

    @Test fun letGoSlowlyGoesToTheNearest() {
        val h = floatArrayOf(400f, 600f, 2000f)
        assertEquals(StageRules.SMALL, StageRules.settle(450f, 0f, h, 1000f))
        assertEquals(StageRules.NATURAL, StageRules.settle(900f, 0f, h, 1000f))
        assertEquals(StageRules.VIDEO_ONLY, StageRules.settle(1500f, 0f, h, 1000f))
    }

    @Test fun aFlickGoesOnToTheNextSnapThatWay() {
        val h = floatArrayOf(400f, 600f, 2000f)
        // Down (a bigger video) from natural goes to video only, even when let go near natural.
        assertEquals(StageRules.VIDEO_ONLY, StageRules.settle(620f, 3000f, h, 1000f))
        // Up from video only goes to natural, not past it.
        assertEquals(StageRules.NATURAL, StageRules.settle(1900f, -3000f, h, 1000f))
        // Past the ends it stays at the end.
        assertEquals(StageRules.SMALL, StageRules.settle(380f, -3000f, h, 1000f))
        assertEquals(StageRules.VIDEO_ONLY, StageRules.settle(2000f, 3000f, h, 1000f))
    }

    @Test fun aTieGoesToTheSmallerVideo() {
        val h = floatArrayOf(500f, 500f, 2000f)
        assertEquals(StageRules.SMALL, StageRules.nearest(500f, h))
    }

    @Test fun panelIsAThirdWithinLimits() {
        assertEquals(800f, StageRules.panelWidth(2400f, 700f), 0.01f)
        assertEquals(700f, StageRules.panelWidth(1800f, 700f), 0.01f)
        assertEquals(500f, StageRules.panelWidth(1000f, 700f), 0.01f)
    }

    @Test fun panelFollowsTheFingerAndStaysWhenPastHalf() {
        // Left opens.
        assertEquals(0.5f, StageRules.panelShare(0f, -400f, 800f), 0.001f)
        assertEquals(1f, StageRules.panelShare(0.9f, -400f, 800f), 0.001f)
        assertEquals(0f, StageRules.panelShare(0.2f, 400f, 800f), 0.001f)
        assertTrue(StageRules.panelStays(0.6f, 0f, 1000f))
        assertFalse(StageRules.panelStays(0.4f, 0f, 1000f))
        // A flick wins over where it is.
        assertTrue(StageRules.panelStays(0.2f, -2000f, 1000f))
        assertFalse(StageRules.panelStays(0.9f, 2000f, 1000f))
    }

    @Test fun backStepsOutOneLevel() {
        val s = VideoStage()
        s.enter()
        s.landscape = true
        s.setPanel(true)
        assertTrue(s.textBeside)
        assertTrue(s.back())
        assertFalse(s.panelOpen)
        assertTrue(s.full)
        assertTrue(s.back())
        assertFalse(s.full)
        assertFalse(s.back())
    }

    @Test fun videoOnlyRemembersTheSplitForLater() {
        val s = VideoStage()
        s.enter()
        s.snapTo(StageRules.SMALL)
        s.videoOnly()
        assertFalse(s.textBelow)
        s.showText()
        assertEquals(StageRules.SMALL, s.snap)
        assertTrue(s.textBelow)
    }
}
