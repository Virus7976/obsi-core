package app.obsi.core

import app.obsi.core.data.ArticleDoc
import app.obsi.core.data.BuiltFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class BuiltFileTest {
    @Test fun aSavedPageReadsBackTheSame() {
        val html = "<h1 id=\"top\">One</h1><p>Some <em>text</em> with a <a href=\"https://x.org\">link</a>.</p><p>More <sup>2</sup>words.</p>"
        val b = ArticleDoc.build(html, "Title", "By me")
        val f = File.createTempFile("page", ".page")
        BuiltFile.write(f, b)
        val r = BuiltFile.read(f)!!
        assertEquals(b.doc.text, r.doc.text)
        assertEquals(b.doc.words, r.doc.words)
        assertEquals(b.doc.paras, r.doc.paras)
        assertEquals(b.doc.headings, r.doc.headings)
        assertEquals(b.styles, r.styles)
        assertEquals(b.images, r.images)
        assertEquals(b.anchors, r.anchors)
        f.delete()
    }

    @Test fun aBrokenFileIsIgnored() {
        val f = File.createTempFile("page", ".page")
        f.writeBytes(byteArrayOf(1, 2, 3))
        assertNull(BuiltFile.read(f))
        f.delete()
    }
}
