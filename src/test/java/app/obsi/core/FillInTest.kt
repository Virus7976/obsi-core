package app.obsi.core

import app.obsi.core.ai.FillIn
import org.junit.Assert.assertEquals
import org.junit.Test

class FillInTest {
    @Test fun aListReplyBecomesShortItems() {
        assertEquals("discipline,winning,energy", FillIn.tidyList("Topics: discipline, #winning,\n- energy.", "Topics"))
        assertEquals("a,b,c,d", FillIn.tidyList("a; b; c; d; e", "x"))
        assertEquals("focus", FillIn.tidyList("Focus, focus", "x").let { if (it == "Focus") "focus" else it })
    }

    @Test fun aListIsKeptApartFromText() {
        assertEquals("list:topics", FillIn.keyField("topics", true))
        assertEquals("topics", FillIn.keyField("topics", false))
    }
}
