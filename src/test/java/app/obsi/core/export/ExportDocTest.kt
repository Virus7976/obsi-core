package app.obsi.core.export

import app.obsi.core.data.Epub
import app.obsi.core.data.Highlight
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class ExportDocTest {
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0, 0, 0)

    private fun doc() = ExportDoc(
        title = "Dune: notes",
        author = "Frank Herbert",
        url = "https://example.com/dune (1)",
        site = "Example",
        kind = "article",
        app = "ObsiRead",
        blocks = listOf(
            ExportDoc.Block.Heading("Part one", 2),
            ExportDoc.Block.Para("Fear is the mind-killer. Fear is the little death."),
            ExportDoc.Block.Quote("I must not fear."),
            ExportDoc.Block.Bullet("first"),
            ExportDoc.Block.Bullet("second"),
            ExportDoc.Block.Heading("Part two", 2),
            ExportDoc.Block.Para("# not a heading <b>bold</b> *star* [link]"),
            ExportDoc.Block.Image("https://example.com/a.png", "A picture", "The caption", ExportDoc.Picture(png, "image/png")),
            ExportDoc.Block.Code("val x = 1"),
            ExportDoc.Block.Rule,
        ),
        highlights = listOf(
            ExportDoc.Mark("fear is the   MIND-killer", color = 2, note = "Say it \"twice\"", place = "p. 12", id = "h1", tags = listOf("dune", "two words")),
            ExportDoc.Mark("Not in the body", color = 3, at = 724.0, id = "h 2!"),
        ),
        tags = listOf("#books", "sci fi", "1999"),
        link = "obsiread://open?id=abc",
        timeLink = { "obsitube://watch?v=x&t=${it.toInt()}" },
    ).markBody()

    @Test fun markBodyFindsHighlightsInParagraphs() {
        val p = doc().blocks[1] as ExportDoc.Block.Para
        assertEquals(1, p.spans.size)
        assertEquals("Fear is the mind-killer", p.text.substring(p.spans[0].start, p.spans[0].end))
        assertEquals(2, p.spans[0].color)
    }

    @Test fun markdownIsObsidianReady() {
        val md = doc().markdown()
        assertTrue(md.startsWith("---\ntitle: \"Dune: notes\"\nauthor: \"Frank Herbert\"\nsource: \"https://example.com/dune (1)\"\n"))
        assertTrue("type: \"article\"" in md)
        assertTrue("obsi: \"obsiread://open?id=abc\"" in md)
        assertTrue("tags:\n  - books\n  - sci-fi\n---" in md)
        assertFalse("a tag of digits only is not a tag", "  - 1999" in md)
        assertTrue("# Dune: notes\n" in md)
        assertTrue("[Source](https://example.com/dune%20%281%29)" in md)
        assertTrue("==Fear is the mind-killer==. Fear is the little death." in md)
        assertTrue("> I must not fear." in md)
        assertTrue("- first\n- second\n" in md)
        assertTrue("\\# not a heading \\<b>bold\\</b> \\*star\\* \\[link\\]" in md)
        assertTrue("![A picture](https://example.com/a.png)\n*The caption*" in md)
        assertTrue("## Highlights" in md)
        assertTrue("> [!quote] 🟢 p. 12\n> ==fear is the   MIND-killer==\n>\n> Say it \"twice\"\n>\n> #dune #two-words\n\n^hl-h1\n" in md)
        // A time links to the place in the video.
        assertTrue("> [!quote] 🔵 [12:04](obsitube://watch?v=x&t=724)" in md)
        assertTrue("^hl-h-2" in md)
        assertFalse("callouts are never folded", "]-" in md)
    }

    @Test fun htmlIsSelfContainedAndPrintReady() {
        val html = doc().html()
        assertTrue(html.startsWith("<!DOCTYPE html>"))
        assertTrue("<title>Dune: notes</title>" in html)
        assertTrue("data:image/png;base64," in html)
        assertFalse("no web picture left", "src=\"https://example.com/a.png\"" in html)
        assertTrue("<mark style=\"--c:#5BD98C\" title=\"Say it &quot;twice&quot;\">Fear is the mind-killer</mark>" in html)
        assertTrue("&lt;b&gt;bold&lt;/b&gt;" in html)
        assertTrue("<ul>\n<li>first</li>\n<li>second</li>\n</ul>" in html)
        assertTrue("@media print" in html)
        assertTrue("prefers-color-scheme: dark" in html)
        assertTrue("<a href=\"obsitube://watch?v=x&amp;t=724\">12:04</a>" in html)
        assertTrue("Saved from ObsiRead" in html)
        assertFalse("<script" in html)
        val dark = doc().html(ExportDoc.Theme.Dark)
        assertFalse("prefers-color-scheme" in dark)
    }

    @Test fun plainTextReadsCleanly() {
        val t = doc().text()
        assertTrue(t.startsWith("Dune: notes\n===========\nFrank Herbert · Example\nhttps://example.com/dune (1)\n\n"))
        assertTrue("Part one\n--------\n" in t)
        assertTrue("    I must not fear." in t)
        assertTrue("• first\n• second" in t)
        assertTrue("“Not in the body”\n    Blue · 12:04" in t)
        assertFalse("no Markdown marks in plain text", "==Fear" in t || "[!quote]" in t)
    }

    @Test fun highlightsOnlyHasNoBody() {
        val md = doc().onlyHighlights().markdown()
        assertFalse("Part one" in md)
        assertTrue("## Highlights" in md)
        assertTrue(doc().withoutHighlights().highlights.isEmpty())
    }

    @Test fun markFromCoreHighlight() {
        val h = Highlight("x1", 61.0, 64.0, "words", note = "n", color = 4, tags = listOf("t"), createdAt = 5)
        val timed = ExportDoc.Mark.of(h, timed = true)
        assertEquals(61.0, timed.at!!, 0.0)
        assertEquals("x1", timed.id)
        assertEquals(null, ExportDoc.Mark.of(h, place = "p. 3").at)
    }

    @Test fun blocksFromHtml() {
        val html = """<html><body><nav>menu</nav><article>
            <h1>Title</h1><p>One <a href="/x">link</a> here.<br>Next line</p>
            <figure><img src="/img/a.jpg" alt="Alt"><figcaption>Cap</figcaption></figure>
            <blockquote><p>Quoted</p></blockquote>
            <ol start="3"><li>three</li><li>four</li></ol>
            <pre>  code
  more</pre><hr><div>Loose text<p>inner</p></div>
            <script>bad()</script></article></body></html>"""
        val b = ExportDoc.blocksFromHtml(html, "https://site.org/page")
        assertEquals(ExportDoc.Block.Heading("Title", 1), b[0])
        assertEquals(ExportDoc.Block.Para("One link here.\nNext line"), b[1])
        val img = b[2] as ExportDoc.Block.Image
        assertEquals("https://site.org/img/a.jpg", img.src)
        assertEquals("Cap", img.caption)
        assertEquals(ExportDoc.Block.Quote("Quoted"), b[3])
        assertEquals(ExportDoc.Block.Bullet("three", 3), b[4])
        assertEquals(ExportDoc.Block.Bullet("four", 4), b[5])
        assertEquals(ExportDoc.Block.Code("  code\n  more"), b[6])
        assertEquals(ExportDoc.Block.Rule, b[7])
        assertEquals(ExportDoc.Block.Para("Loose text"), b[8])
        assertEquals(ExportDoc.Block.Para("inner"), b[9])
        assertFalse(b.any { it is ExportDoc.Block.Para && ("menu" in it.text || "bad" in it.text) })
    }

    @Test fun timedParagraphsGroupBySentence() {
        val lines = (0 until 20).map { i -> Captions.Line(i * 5.0, i * 5.0 + 5, if (i % 4 == 3) "end of thought $i." else "words $i") }
        val ps = ExportDoc.timedParagraphs(lines, every = 30.0)
        assertTrue(ps.size in 2..5)
        assertEquals(0.0, ps[0].at!!, 0.0)
        assertTrue(ps[0].text.endsWith("."))
        assertEquals(lines.joinToString(" ") { it.text }, ps.joinToString(" ") { it.text })
    }

    @Test fun withPicturesFillsBytes() = runBlocking {
        val d = ExportDoc("t", blocks = listOf(ExportDoc.Block.Image("https://x/a.png"), ExportDoc.Block.Image("https://x/missing.png")))
        val filled = d.withPictures { src -> if ("missing" in src) null else ExportDoc.Picture(png, "image/png") }
        assertNotNull((filled.blocks[0] as ExportDoc.Block.Image).picture)
        assertEquals(null, (filled.blocks[1] as ExportDoc.Block.Image).picture)
    }

    @Test fun epubOpensInTheReader() {
        val d = doc().copy(cover = ExportDoc.Picture(png, "image/png"))
        val bytes = ByteArrayOutputStream().also { ExportEpub.write(d, it) }.toByteArray()
        val f = File.createTempFile("export", ".epub")
        try {
            f.writeBytes(bytes)
            ZipFile(f).use { z ->
                val first = z.entries().nextElement()
                assertEquals("mimetype", first.name)
                assertEquals(ZipEntry.STORED, first.method)
                assertEquals("application/epub+zip", z.getInputStream(first).readBytes().toString(Charsets.US_ASCII))
                assertNotNull(z.getEntry("OEBPS/nav.xhtml"))
                assertNotNull(z.getEntry("OEBPS/toc.ncx"))
                assertNotNull(z.getEntry("OEBPS/images/cover.png"))
                assertNotNull(z.getEntry("OEBPS/images/p1.png"))
                val opf = z.getInputStream(z.getEntry("OEBPS/content.opf")).readBytes().toString(Charsets.UTF_8)
                assertTrue("properties=\"cover-image\"" in opf)
                assertTrue("dcterms:modified" in opf)
                // Two "Part" headings: two chapters, plus the title page and the highlights.
                assertNotNull(z.getEntry("OEBPS/c2.xhtml"))
                assertNotNull(z.getEntry("OEBPS/highlights.xhtml"))
                // Every page is well-formed XML.
                val parser = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder()
                z.entries().toList().filter { it.name.endsWith(".xhtml") || it.name.endsWith(".opf") || it.name.endsWith(".ncx") }.forEach { e ->
                    z.getInputStream(e).use { parser.parse(it) }
                }
            }
            val book = Epub.read(f)
            assertNotNull("the core EPUB reader opens it", book)
            assertEquals("Dune: notes", book!!.title)
            assertEquals("Frank Herbert", book.author)
            assertTrue(book.chapters.any { "Fear is the" in it.html })
            assertTrue(book.chapters.any { "Not in the body" in it.html })
        } finally {
            f.delete()
        }
    }
}
