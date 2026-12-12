package app.obsi.core

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.Highlight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightContextTest {
    private val item = HighlightContext.Item("b1", "The Picture of Dorian Gray", "Oscar Wilde", "book", emptyList())

    @Test fun theAskHasTheStoryTheTextBeforeAndThePassage() {
        val a = HighlightContext.ask(item, "Dorian meets Lord Henry.", "Lord Henry laughed.", "  They must interest you. ", "")
        assertTrue(a.startsWith("Title: The Picture of Dorian Gray\nBy: Oscar Wilde"))
        assertTrue(a.contains("The story so far:\nDorian meets Lord Henry."))
        assertTrue(a.contains("The text just before the passage:\nLord Henry laughed."))
        assertTrue(a.endsWith("The passage:\n\"They must interest you.\""))
        // No summary at the start of a book, and a note is passed on.
        val b = HighlightContext.ask(item, "", "", "x", "my note")
        assertFalse(b.contains("story so far"))
        assertTrue(b.contains("(The passage is at the start.)"))
        assertTrue(b.endsWith("The reader's own note on it: my note"))
    }

    @Test fun onlyTheEndOfAVeryLongTextIsSent() {
        val before = "a".repeat(HighlightContext.PART * 3) + "END"
        val a = HighlightContext.ask(item, "", before, "x", "")
        assertTrue(a.contains("END"))
        assertTrue(a.length < HighlightContext.PART * 2 + 500)
    }

    @Test fun theSystemNeverGivesAwayWhatComesNext() {
        assertTrue(HighlightContext.contextSystem("book", true).contains("Never say what happens after the passage"))
        assertTrue(HighlightContext.contextSystem("video", false).contains("1 or 2 sentences"))
        assertTrue(HighlightContext.contextSystem("video", true).contains("a video"))
    }

    @Test fun repliesAreTidyAndGoIntoTheNoteAsACallout() {
        assertEquals("Lord Henry is teasing Dorian.", HighlightContext.tidy("Context: \"Lord Henry is\n\nteasing Dorian.\""))
        assertEquals("> [!info] Context\n> One. Two.", HighlightContext.markdown("One.\nTwo."))
        assertEquals("", HighlightContext.markdown("  "))
    }

    @Test fun aHighlightKeepsItsContext() {
        assertEquals("", Highlight("h", 0.0, 1.0, "t").about)
        assertEquals("ctx", Highlight("h", 0.0, 1.0, "t", about = "ctx").about)
    }

    @Test fun anOldNoteGetsTheContextUnderItsQuoteOnce() {
        val body = "# Book\n\n> ==🟡They must interest you, Dorian.== [Chapter 2 ↗]()\nMy own note.\n\n> Another quote [↗]()\n"
        val (out, n) = HighlightContext.mergeInto(body, listOf("They must interest you, Dorian." to "Lord Henry teases Dorian.", "Not in the note" to "x", "Another quote" to ""))
        assertEquals(1, n)
        assertEquals("# Book\n\n> ==🟡They must interest you, Dorian.== [Chapter 2 ↗]()\n\n> [!info] Context\n> Lord Henry teases Dorian.\n\nMy own note.\n\n> Another quote [↗]()\n", out)
        // Again: nothing more is added.
        val (again, m) = HighlightContext.mergeInto(out, listOf("They must interest you, Dorian." to "Lord Henry teases Dorian."))
        assertEquals(0, m)
        assertEquals(out, again)
    }

    @Test fun theNoteSettingPicksTheLook() {
        assertEquals("**Context:** A b.", HighlightContext.markdown("A b.", "text"))
        assertEquals("", HighlightContext.markdown("A b.", "off"))
        val body = "> Quote one [↗]()\n"
        assertEquals(body to 0, HighlightContext.mergeInto(body, listOf("Quote one" to "Why."), "off"))
        assertEquals("> Quote one [↗]()\n\n**Context:** Why.\n", HighlightContext.mergeInto(body, listOf("Quote one" to "Why."), "text").first)
    }
}
