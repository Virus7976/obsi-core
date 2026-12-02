package app.obsi.core

import app.obsi.core.data.VocabWord
import app.obsi.core.obsidian.VocabNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabNoteTest {
    private val a = VocabWord("serendipity", context = "It was pure   serendipity.", sourceId = "x", meaning = "luck in finding things", addedAt = 1)
    private val b = VocabWord("laconic", sourceId = "x", addedAt = 2, status = "mastered")
    private val other = VocabWord("moot", sourceId = "y", addedAt = 3)
    private val gone = VocabWord("old", sourceId = "x", addedAt = 0, gone = true)

    @Test fun onlyThisSourceAndNotRemoved() {
        assertEquals(listOf("serendipity", "laconic"), VocabNote.from(listOf(b, other, gone, a), "x").map { it.word })
        assertTrue(VocabNote.from(listOf(a), "").isEmpty())
    }

    @Test fun section() {
        assertEquals(
            "## Vocabulary\n\n- **serendipity**: luck in finding things\n  > It was pure serendipity.\n- **laconic** #known",
            VocabNote.section(listOf(a, b)),
        )
        assertEquals("", VocabNote.section(emptyList()))
    }

    @Test fun mergeAddsNewPartAtEnd() {
        val (text, n) = VocabNote.mergeInto("Intro\n\n> quote\n", listOf(a))
        assertEquals(1, n)
        assertTrue(text.startsWith("Intro\n\n> quote\n\n## Vocabulary\n\n- **serendipity**"))
    }

    @Test fun mergeAddsInsideExistingPartAndNeverTwice() {
        val body = "Top\n\n## Vocabulary\n\n- **serendipity**: luck\n\n## Later\n\nmore\n"
        val (text, n) = VocabNote.mergeInto(body, listOf(a, b))
        assertEquals(1, n)
        assertEquals("Top\n\n## Vocabulary\n\n- **serendipity**: luck\n- **laconic** #known\n\n## Later\n\nmore\n", text)
        assertEquals(0, VocabNote.mergeInto(text, listOf(a, b)).second)
    }
}
