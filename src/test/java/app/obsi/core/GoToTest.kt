package app.obsi.core

import app.obsi.core.ui.goToFraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GoToTest {
    private val pageOf: (Int) -> Float = { p -> (p - 1) / 99f }

    @Test fun aPercentGoesThere() {
        assertEquals(0.45f, goToFraction("45%", 100, pageOf)!!, 0.0001f)
        assertEquals(1f, goToFraction("250%", 100, pageOf)!!, 0.0001f)
    }

    @Test fun aPlainNumberIsAPageWhenThereArePages() {
        assertEquals(pageOf(51), goToFraction("51", 100, pageOf)!!, 0.0001f)
        assertEquals(1f, goToFraction("900", 100, pageOf)!!, 0.0001f)
        assertEquals(0f, goToFraction("0", 100, pageOf)!!, 0.0001f)
    }

    @Test fun withoutPagesANumberIsAPercent() {
        assertEquals(0.3f, goToFraction("30", 0, pageOf)!!, 0.0001f)
    }

    @Test fun nothingOrNonsenseGoesNowhere() {
        assertNull(goToFraction("", 100, pageOf))
        assertNull(goToFraction("%", 100, pageOf))
        assertNull(goToFraction("1.2.3", 100, pageOf))
    }
}
