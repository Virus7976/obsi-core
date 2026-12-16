package app.obsi.core

import app.obsi.core.data.ArticleDoc
import app.obsi.core.data.BookCss
import app.obsi.core.data.Epub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BookCssTest {
    private val css = BookCss.parse(
        """
        /* a comment */
        span.verse-num, .vn { vertical-align: super; font-size: .7em }
        .chapter-num { font-size: 2.4em; font-weight: bold; float: left }
        .ital { font-style: italic }
        .hide { display: none !important }
        @media (max-width: 300px) { .ital { font-style: normal } }
        p .deep { font-weight: bold }
        """.trimIndent()
    )

    private fun page(body: String) = ArticleDoc.build(Epub.withLooks(body, css), "T")

    @Test fun aClassThatRaisesTextIsRaised() {
        val b = page("<p><span class=\"verse-num\">16</span>For God so loved</p>")
        val sup = b.styles.single { it.kind == "sup" }
        assertEquals("16", b.doc.text.substring(sup.range.first, sup.range.last + 1))
    }

    @Test fun italicBigAndHiddenComeThrough() {
        val b = page("<p><span class=\"chapter-num\">3</span><span class=\"ital\">See</span> what love <span class=\"hide\">secret</span>the Father</p>")
        assertTrue(b.styles.any { it.kind == "big" })
        assertTrue(b.styles.any { it.kind == "em" })
        assertFalse(b.doc.text.contains("secret"))
    }

    @Test fun inlineStyleCounts() {
        val b = page("<p>x<span style=\"vertical-align: sub\">2</span>O and <span style=\"font-weight:700\">bold</span></p>")
        assertTrue(b.styles.any { it.kind == "sub" })
        assertTrue(b.styles.any { it.kind == "strong" })
    }

    @Test fun rulesItCannotBeSureOfAreLeftOut() {
        // "@media" and "p .deep" are not used.
        val b = page("<p><span class=\"ital\">a</span> <span class=\"deep\">b</span></p>")
        assertTrue(b.styles.any { it.kind == "em" })
        assertFalse(b.styles.any { it.kind == "strong" })
    }

    @Test fun anEmptyXhtmlTagDoesNotSwallowTheChapter() {
        val src = "<html><body><header/><section><h2>Book III</h2><p>There is another motive.</p><a id=\"x\"/><p>Second.</p></section></body></html>"
        val body = Epub.chapterBody(src, "OEBPS/c.xhtml", { null })
        val b = ArticleDoc.build(body, "T")
        assertTrue(b.styles.any { it.kind == "heading" && b.doc.text.substring(it.range.first, it.range.last + 1).contains("Book III") })
        assertTrue(b.doc.text.contains("Second."))
    }
}

class BookCssPoemTest {
    private val css = BookCss.parse(".q1{margin:0 0 0 1.5em}.q2{margin:0 0 0 3em}.p{margin:0;text-indent:1.2em}")

    @Test fun poemLinesSitUnderEachOther() {
        val body = "<p class=\"p\">Prose one.</p><p class=\"p\">Prose two.</p><p class=\"q1\">Glory to God,</p><p class=\"q2\">and on earth peace.</p><p class=\"p\">After.</p>"
        val b = ArticleDoc.build(Epub.withLooks(body, css), "T")
        val t = b.doc.text
        assertTrue(t, t.contains("Glory to God,\nand on earth peace."))
        assertTrue(t, t.contains("Prose one.\n\nProse two."))
        assertTrue(t, t.contains("peace.\n\nAfter."))
        assertEquals(listOf(1, 2), b.styles.filter { it.kind == "indent" }.map { it.level })
    }
}
