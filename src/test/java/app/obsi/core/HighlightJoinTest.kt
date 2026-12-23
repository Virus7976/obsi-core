package app.obsi.core

import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightJoin
import app.obsi.core.data.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightJoinTest {
    // 60 words; word i is "wI", and the words in [stops] end a sentence.
    private val words = (0 until 60).map { Word(it.toDouble(), it * 4, it * 4 + 3) }
    private val text = { a: Int, b: Int -> (a..b).joinToString(" ") { "w$it" } }
    private fun h(id: String, w0: Int, w1: Int, color: Int = 0, note: String = "", tags: List<String> = emptyList(), at: Long = 10L) =
        Highlight(id, w0.toDouble(), w1 + 1.0, text(w0, w1), note = note, color = color, w0 = w0, w1 = w1, createdAt = at, tags = tags)
    private fun ends(vararg stops: Int): (Int) -> Boolean = { it in stops }
    private val onePara: (Int) -> Int = { 0 }

    @Test fun touchingHighlightsOfOneColourAreNeighbours() {
        val a = h("a", 2, 5)
        val b = h("b", 6, 9)
        assertEquals(a, HighlightJoin.neighbour(listOf(a, b), b, ends(), onePara))
    }

    @Test fun oneSentenceBetweenIsStillNeighbours() {
        // a ends a sentence at 5; the words 6..12 are one more sentence; b starts at 13.
        val a = h("a", 2, 5)
        val b = h("b", 13, 15)
        assertEquals(a, HighlightJoin.neighbour(listOf(a, b), b, ends(5, 12), onePara))
    }

    @Test fun twoSentencesBetweenAreNot() {
        val a = h("a", 2, 5)
        val b = h("b", 13, 15)
        assertNull(HighlightJoin.neighbour(listOf(a, b), b, ends(5, 8, 12), onePara))
    }

    @Test fun anotherColourAnotherParagraphOrFarAwayIsNot() {
        val made = h("m", 20, 22)
        assertNull(HighlightJoin.neighbour(listOf(h("x", 15, 19, color = 1), made), made, ends(), onePara))
        assertNull(HighlightJoin.neighbour(listOf(h("x", 15, 19), made), made, ends()) { if (it < 20) 0 else 1 })
        val far = h("m", 59, 59)
        assertNull(HighlightJoin.neighbour(listOf(h("x", 0, 2), far), far, ends(), onePara))
    }

    @Test fun theCloserOneWins() {
        val before = h("b", 0, 3)
        val after = h("a", 11, 12)
        val made = h("m", 8, 10)
        assertEquals(after, HighlightJoin.neighbour(listOf(before, made, after), made, ends(), onePara))
    }

    @Test fun joinKeepsTheFirstAndBothNotesAndTags() {
        val a = h("a", 2, 5, note = "first", tags = listOf("Idea"), at = 30L)
        val b = h("b", 7, 9, note = "second", tags = listOf("idea", "x"), at = 20L)
        val other = h("o", 40, 41)
        val got = HighlightJoin.join(listOf(a, b, other), words, text, "b", "a")
        assertEquals(2, got.size)
        val one = got.first { it.id == "a" }
        assertEquals(2, one.w0)
        assertEquals(9, one.w1)
        assertEquals(text(2, 9), one.text)
        assertEquals("first\n\nsecond", one.note)
        assertEquals(listOf("Idea", "x"), one.tags)
        assertEquals(20L, one.createdAt)
        assertTrue(got.any { it.id == "o" })
    }

    @Test fun joinWithAMissingOneChangesNothing() {
        val a = h("a", 2, 5)
        val all = listOf(a)
        assertEquals(all, HighlightJoin.join(all, words, text, "a", "gone"))
    }
}
