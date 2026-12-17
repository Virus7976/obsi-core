package app.obsi.core

import app.obsi.core.data.ArticleDoc
import app.obsi.core.doc.PdfHtml
import app.obsi.core.doc.PdfWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfHtmlTest {
    private fun page(n: Int, body: List<String>) = listOf("Field Notes") + body + listOf("Page $n of 4")

    private val pages = listOf(
        page(1, listOf("The first page starts here and it runs on", "to a second line of the same sentence.")),
        page(2, listOf("so the second page goes on mid-sentence and ends.")),
        page(3, listOf("A new part starts on page three.")),
        page(4, listOf("The last page says goodbye.")),
    )

    @Test fun cleanLeavesOutWhatEveryPageRepeats() {
        val html = PdfHtml.build(pages, emptyList(), clean = true) { "" }
        assertFalse(html, html.contains("Field Notes"))
        assertFalse(html, html.contains("of 4"))
        assertFalse(html, html.contains("<h6>"))
        // A page that goes on with a small letter carries on the paragraph from the page before.
        assertTrue(html, html.contains("same sentence. so the second page"))
    }

    @Test fun withoutCleanEachPageHasItsHeading() {
        val html = PdfHtml.build(pages, emptyList(), clean = false) { "" }
        assertTrue(html, html.contains("<h6>Page 3</h6>"))
        assertTrue(html, html.contains("Field Notes"))
    }

    /** ObsiRead keeps a PDF's text built clean, under its title and byline; every word is found on its page. */
    @Test fun cleanTextWordsAreFoundOnThePages() {
        val built = ArticleDoc.build(PdfHtml.build(pages, emptyList(), clean = true) { "" }, "A long title that is not on the pages at all, more than twelve words long", "PDF · 4 pages")
        val d = built.doc
        val words = d.words.map { d.text.substring(it.charStart, it.charEnd) }
        val map = PdfWords.match(words, pages.map { it.joinToString("\n") })
        val found = words.indices.count { map.spot(it) != null }
        assertEquals(words.size, found)
        assertEquals(2, map.pageOf(words.indexOf("three.")))
    }
}
