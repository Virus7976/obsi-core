package app.obsi.core

import app.obsi.core.data.Epub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubTest {
    private fun epub(files: Map<String, Any>): File {
        val f = Files.createTempFile("book", ".epub").toFile()
        ZipOutputStream(f.outputStream()).use { z ->
            files.forEach { (name, body) ->
                z.putNextEntry(ZipEntry(name))
                z.write(if (body is ByteArray) body else body.toString().toByteArray())
                z.closeEntry()
            }
        }
        return f
    }

    private val container = """<?xml version="1.0"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>
        <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""

    private fun page(body: String) = """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>x</title><style>p{}</style></head><body>$body</body></html>"""

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)

    private fun book() = epub(linkedMapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to container,
        "OEBPS/content.opf" to """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0">
            <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>The Long Walk &amp; Back</dc:title>
            <dc:creator id="a">Ann Writer</dc:creator><dc:language>en</dc:language></metadata>
            <manifest>
              <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
              <item id="cov" href="Images/cover.png" media-type="image/png" properties="cover-image"/>
              <item id="pic" href="Images/map%20one.png" media-type="image/png"/>
              <item id="z" href="Text/z-first.xhtml" media-type="application/xhtml+xml"/>
              <item id="a" href="Text/a-second.xhtml" media-type="application/xhtml+xml"/>
              <item id="blank" href="Text/blank.xhtml" media-type="application/xhtml+xml"/>
            </manifest>
            <spine><itemref idref="z"/><itemref idref="blank"/><itemref idref="a"/></spine></package>""",
        "OEBPS/nav.xhtml" to page("""<nav epub:type="toc"><ol><li><a href="Text/z-first.xhtml">Chapter One</a></li>
            <li><a href="Text/a-second.xhtml#start">Chapter Two</a></li></ol></nav><nav epub:type="landmarks"><a href="Text/blank.xhtml">Cover</a></nav>"""),
        "OEBPS/Text/z-first.xhtml" to page("""<p class="t">Chapter One</p><p>It was a long walk. See <a href="a-second.xhtml">next</a> or <a href="https://example.com">the web</a>.</p>
            <img src="../Images/map%20one.png" alt="A map"/><script>bad()</script>"""),
        "OEBPS/Text/a-second.xhtml" to page("""<h1>Two: Back</h1><p>And then back again.</p>"""),
        "OEBPS/Text/blank.xhtml" to page("""<div> </div>"""),
        "OEBPS/Images/cover.png" to png,
        "OEBPS/Images/map one.png" to png,
    ))

    @Test fun readsNameAuthorAndOrder() {
        val pics = Files.createTempDirectory("pics").toFile()
        val b = Epub.read(book(), pics)!!
        assertEquals("The Long Walk & Back", b.title)
        assertEquals("Ann Writer", b.author)
        assertEquals("en", b.language)
        // Spine order, not file-name order; the empty page is left out.
        assertEquals(listOf("Chapter One", "Chapter Two"), b.chapters.map { it.title })
        assertNotNull(b.cover)
        assertTrue(b.cover!!.exists())
    }

    @Test fun chapterHtmlIsClean() {
        val pics = Files.createTempDirectory("pics").toFile()
        val b = Epub.read(book(), pics)!!
        val one = b.chapters[0].html
        // The plain paragraph with the chapter's name became the heading, once.
        assertTrue(one.startsWith("<h2>Chapter One</h2>"))
        assertEquals(1, Regex("Chapter One").findAll(one).count())
        assertFalse(one.contains("bad()"))
        // A link inside the book goes to its chapter; a web link stays.
        assertTrue(one, one.contains("href=\"obsi-book:OEBPS/Text/a-second.xhtml\""))
        assertTrue(one.contains("https://example.com"))
        // The picture points at its copy on the phone.
        val src = Regex("<img src=\"([^\"]+)\"").find(one)!!.groupValues[1]
        assertTrue(src, src.startsWith("file:///"))
        assertTrue(one.contains("alt=\"A map\""))
        // A chapter with its own heading keeps it, with no second one.
        val two = b.chapters[1].html
        assertTrue(two, two.startsWith("<span id=\"OEBPS/Text/a-second.xhtml\"></span><h1>Two: Back</h1>"))
        assertFalse(two.contains("<h2>"))
    }

    @Test fun linksInsideTheBookJump() {
        val b = Epub.read(book(), null)!!
        val built = app.obsi.core.data.ArticleDoc.build(b.html)
        val link = built.styles.first { it.kind == "link" && it.href.startsWith(Epub.LINK) }
        val w = built.anchorWord(link.href.removePrefix(Epub.LINK))
        assertTrue(w > 0)
        // The word it goes to is the start of the second chapter.
        val d = built.doc
        assertEquals("Two:", d.text.substring(d.words[w].charStart, d.words[w].charEnd))
    }

    @Test fun footnoteTitlesAreNotHeadings() {
        val html = """<h1>Genesis</h1><h2>Chapter 1</h2><p>In the beginning.</p>
            <section epub:type="footnotes"><h2>Footnotes</h2><h3>Footnote from Genesis 1:1 ( Back )</h3><p>A note.</p></section>
            <h4>Footnote from Genesis 1:2 <a href="#x">Back</a></h4><p>Another.</p><h2>Chapter 2</h2><p>More.</p>"""
        val built = app.obsi.core.data.ArticleDoc.build(html)
        val heads = built.styles.filter { it.kind == "heading" }.map { built.doc.text.substring(it.range.first, it.range.last + 1).trim() }
        assertEquals(listOf("Genesis", "Chapter 1", "Chapter 2"), heads)
        // The note text is still there to read.
        assertTrue(built.doc.text.contains("Footnote from Genesis 1:1"))
    }

    @Test fun withoutAFolderPicturesGo() {
        val b = Epub.read(book(), null)!!
        assertNull(b.cover)
        assertFalse(b.html.contains("<img"))
    }

    @Test fun olderTocNcx() {
        val f = epub(linkedMapOf(
            "META-INF/container.xml" to container,
            "OEBPS/content.opf" to """<package><metadata><dc:title>Old</dc:title></metadata><manifest>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
                <item id="c1" href="c1.html" media-type="application/xhtml+xml"/></manifest><spine toc="ncx"><itemref idref="c1"/></spine></package>""",
            "OEBPS/toc.ncx" to """<ncx><navMap><navPoint id="p1"><navLabel><text>The Start</text></navLabel><content src="c1.html#x"/></navPoint></navMap></ncx>""",
            "OEBPS/c1.html" to page("<p>Hello there, reader.</p>"),
        ))
        val b = Epub.read(f)!!
        assertEquals("The Start", b.chapters.single().title)
        assertTrue(b.html.startsWith("<h2>The Start</h2>"))
    }

    @Test fun cfiPlaces() {
        val f = book()
        val b = Epub.read(f)!!
        // The blank page is left out, but each chapter keeps its place in the reading order.
        assertEquals(listOf(0, 2), b.chapters.map { it.spine })
        // Text is "Two: Back" (9) then "And then back again." (20): 29 letters.
        val start = Epub.cfiPlace(f, "epubcfi(/6/6!/4/2/1:3)")!!
        assertEquals(2, start.first)
        assertEquals(3.0 / 29, start.second, 0.001)
        val inPara = Epub.cfiPlace(f, "epubcfi(/6/6[a]!/4[body]/4/1:4)")!!
        assertEquals(13.0 / 29, inPara.second, 0.001)
        // A range starts at its parent plus its start.
        val range = Epub.cfiPlace(f, "epubcfi(/6/6!/4/4,/1:4,/1:9)")!!
        assertEquals(13.0 / 29, range.second, 0.001)
        // A whole element: the text before it.
        assertEquals(9.0 / 29, Epub.cfiPlace(f, "epubcfi(/6/6!/4/4)")!!.second, 0.001)
        assertEquals(0, Epub.cfiPlace(f, "epubcfi(/6/2!/4/2)")!!.first)
        assertNull(Epub.cfiPlace(f, "not a place"))
    }

    @Test fun notABook() {
        val f = Files.createTempFile("x", ".epub").toFile().apply { writeText("not a zip") }
        assertNull(Epub.read(f))
    }

    @Test fun seriesFromCalibreAndEpub3() {
        assertEquals("Dune" to 2.0, Epub.series("""<meta name="calibre:series" content="Dune"/><meta name="calibre:series_index" content="2"/>"""))
        assertEquals("The Expanse" to 3.0, Epub.series("""<meta property="belongs-to-collection" id="c1">The Expanse</meta>
            <meta refines="#c1" property="collection-type">series</meta><meta refines="#c1" property="group-position">3</meta>"""))
        assertEquals("" to 0.0, Epub.series("<meta name=\"cover\" content=\"x\"/>"))
    }

    @Test fun paths() {
        assertEquals("OEBPS/Images/a.png", Epub.join("OEBPS/Text", "../Images/a.png"))
        assertEquals("a.png", Epub.join("", "./a.png"))
    }
}
