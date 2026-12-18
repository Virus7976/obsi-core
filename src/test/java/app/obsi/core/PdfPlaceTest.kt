package app.obsi.core

import app.obsi.core.doc.PdfWords
import app.obsi.core.ui.sharpLevel
import app.obsi.core.ui.sharpWidth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Going between a word in the text and a page, and how sharp zoomed pages are drawn. */
class PdfPlaceTest {
    private val pages = listOf("one two three", "four five", "", "six seven")
    private val words = listOf("one", "two", "three", "four", "five", "six", "seven")

    @Test fun firstWordOnAPage() {
        val map = PdfWords.match(words, pages)
        assertEquals(0, map.firstWordOn(0))
        assertEquals(3, map.firstWordOn(1))
        // An empty page goes on to the next page with words.
        assertEquals(5, map.firstWordOn(2))
        assertEquals(5, map.firstWordOn(3))
        assertNull(map.firstWordOn(4))
    }

    @Test fun pageAndWordAgree() {
        val map = PdfWords.match(words, pages)
        for (p in listOf(0, 1, 3)) assertEquals(p, map.pageOf(map.firstWordOn(p)!!))
    }

    @Test fun byShareGoesBothWays() {
        assertEquals(0, PdfWords.wordByShare(0, 1000, 10))
        assertEquals(500, PdfWords.wordByShare(5, 1000, 10))
        assertEquals(5, PdfWords.pageByShare(PdfWords.wordByShare(5, 1000, 10), 1000, 10))
        assertEquals(0, PdfWords.wordByShare(3, 0, 10))
        assertEquals(999, PdfWords.wordByShare(20, 1000, 10))
    }

    @Test fun zoomDrawsSharperButNotTooBig() {
        assertEquals(1, sharpLevel(1f))
        assertEquals(1, sharpLevel(1.5f))
        assertEquals(2, sharpLevel(2f))
        assertEquals(3, sharpLevel(4f))
        assertEquals(2160, sharpWidth(1080, 2))
        assertEquals(2400, sharpWidth(1080, 3))
    }
}
