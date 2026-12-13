package app.obsi.core

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.Highlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColourFixTest {
    private val h = Highlight(id = "a", startSec = 0.0, endSec = 0.0, text = "However, this fails when wet.", color = 0)
    private fun made(c: Int) = HighlightContext.Made("about", emptyList(), emptyList(), "head", c)

    @Test fun colourWordsBecomeIndexes() {
        assertEquals(1, HighlightContext.colourOf("Red"))
        assertEquals(1, HighlightContext.colourOf("peril"))
        assertEquals(4, HighlightContext.colourOf("purple (Path)"))
        assertEquals(-1, HighlightContext.colourOf("none"))
        assertEquals(-1, HighlightContext.colourOf(""))
    }

    @Test fun suggestKeepsTheColourAndSavesTheIdea() {
        val r = HighlightContext.apply(h, made(1), "suggest")
        assertEquals(0, r.color); assertEquals(1, r.colourIdea); assertEquals(-1, r.colourWas); assertEquals("about", r.about)
    }

    @Test fun fixChangesTheColourAndKeepsTheOldForUndo() {
        val r = HighlightContext.apply(h, made(1), "fix")
        assertEquals(1, r.color); assertEquals(0, r.colourWas); assertEquals(-1, r.colourIdea)
    }

    @Test fun offOrSameColourChangesNothing() {
        assertEquals(0, HighlightContext.apply(h, made(1), "off").color)
        assertEquals(-1, HighlightContext.apply(h, made(1), "off").colourIdea)
        assertEquals(-1, HighlightContext.apply(h, made(0), "suggest").colourIdea)
        assertEquals(-1, HighlightContext.apply(h, made(-1), "fix").colourWas)
    }

    @Test fun theAiAnswerCarriesTheColour() {
        val m = HighlightContext.parse("""{"highlights":[{"h":"H1","title":"T","context":"It says this fails.","links":[],"tags":[],"colour":"Red"}]}""", mapOf("H1" to "a"))
        assertEquals(1, m.getValue("a").colour)
        assertTrue(HighlightContext.webSystem("book", true).contains("\"colour\""))
        assertTrue(!HighlightContext.webSystem("book", false).contains("\"colour\""))
    }
}
