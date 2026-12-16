package app.obsi.core

import app.obsi.core.data.Highlights
import app.obsi.core.data.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureHighlightTest {
    // "aa bb cc dd": word i starts at char 3 * i.
    private val words = (0 until 4).map { Word(it.toDouble(), it * 3, it * 3 + 2) }
    private val text = { a: Int, b: Int -> (a..b).joinToString(" ") { "w$it" } }
    private val pic = "file:///pics/a%20b.png"

    @Test fun aPictureAloneIsItsOwnHighlight() {
        val got = Highlights.addPicture(emptyList(), words, pic, after = 2, color = 3)
        val h = got.single()
        assertTrue(h.picture)
        assertEquals(listOf(pic), h.pictures)
        assertEquals(2, h.w0)
        assertEquals(2, h.w1)
        assertEquals(Highlights.PICTURE_TEXT, h.text)
        assertEquals(3, h.color)
        assertEquals(h, Highlights.ofPicture(got, pic))
    }

    @Test fun theSamePictureIsNotHighlightedTwice() {
        val once = Highlights.addPicture(emptyList(), words, pic, 2, 0)
        assertEquals(once, Highlights.addPicture(once, words, pic, 2, 1))
    }

    @Test fun itMarksNoWordsAndATapOnTheWordDoesNotOpenIt() {
        val got = Highlights.addPicture(emptyList(), words, pic, 2, 0)
        assertTrue(Highlights.colorByWord(words, got).all { it == -1 })
        assertNull(Highlights.at(got, 2))
        val run = Highlights.runs(words, got).single()
        assertTrue(run.pictureOnly)
        assertEquals(listOf(pic), run.pictures)
    }

    @Test fun erasingTheWordKeepsIt() {
        val got = Highlights.addPicture(emptyList(), words, pic, 2, 0)
        assertEquals(got, Highlights.erase(got, words, text, 0, 3))
    }

    @Test fun theWordCanStillBeHighlighted() {
        val got = Highlights.addPicture(emptyList(), words, pic, 2, 0)
        val more = Highlights.apply(got, words, text, 2, 2, 4)
        assertEquals(2, more.size)
        assertEquals(4, more.single { !it.picture }.color)
    }
}
