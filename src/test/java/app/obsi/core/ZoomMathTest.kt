package app.obsi.core

import app.obsi.core.ui.ZoomMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoomMathTest {
    @Test fun aWidePictureFitsTheWidth() {
        assertEquals(1000f to 500f, ZoomMath.fit(200f, 100f, 1000f, 2000f))
        assertEquals(500f to 1000f, ZoomMath.fit(100f, 200f, 1000f, 1000f))
    }

    @Test fun itCannotMovePastItsEdges() {
        assertEquals(0f, ZoomMath.reach(1000f, 1f, 1000f), 0.001f)
        assertEquals(500f, ZoomMath.reach(1000f, 2f, 1000f), 0.001f)
    }

    @Test fun thePointUnderTheFingersStays() {
        // Zoom 2x about a point 100 px right of the middle, from no move: it moves 100 px left.
        assertEquals(-100f, ZoomMath.zoomAbout(0f, 100f, 2f), 0.001f)
        assertEquals(0f, ZoomMath.zoomAbout(0f, 0f, 3f), 0.001f)
    }

    @Test fun aLongDragOrAFlingCloses() {
        assertTrue(ZoomMath.dismisses(300f, 0f, 200f))
        assertTrue(ZoomMath.dismisses(-300f, 0f, 200f))
        assertTrue(ZoomMath.dismisses(80f, 2000f, 200f))
        assertFalse(ZoomMath.dismisses(80f, 0f, 200f))
        // A fling the other way from the drag does not close it.
        assertFalse(ZoomMath.dismisses(80f, -2000f, 200f))
    }
}
