package app.obsi.core

import app.obsi.core.data.Epub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** EPUBs as they come from the wild: odd zip names, old encodings, DRM, covers without marks. */
class EpubRobustTest {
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

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3)
    private fun dir() = Files.createTempDirectory("pics").toFile()

    private fun container(path: String = "OEBPS/content.opf") = """<?xml version="1.0"?><container><rootfiles><rootfile full-path="$path"/></rootfiles></container>"""

    private fun page(body: String, enc: String = "utf-8") = """<?xml version="1.0" encoding="$enc"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>x</title></head><body>$body</body></html>"""

    private fun opf(manifest: String, spine: String, meta: String = "", guide: String = "") = """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="2.0">
        <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>T</dc:title><dc:creator>A B</dc:creator>$meta</metadata>
        <manifest>$manifest</manifest><spine toc="ncx">$spine</spine>$guide</package>"""

    @Test fun backslashesAndCaseInZipNames() {
        val f = epub(linkedMapOf(
            "META-INF\\container.xml" to container(),
            "OEBPS\\content.opf" to opf(
                """<item id="c1" href="Text/Ch1.xhtml" media-type="application/xhtml+xml"/><item id="p" href="images/Pic.PNG" media-type="image/png"/>""",
                """<itemref idref="c1"/>""",
            ),
            "OEBPS\\text\\ch1.xhtml" to page("""<p>Hello there.</p><img src="../images/Pic.PNG"/>"""),
            "OEBPS\\Images\\pic.png" to png,
        ))
        val b = Epub.read(f, dir())
        assertNotNull(b)
        assertTrue(b!!.html, b.html.contains("Hello there."))
        assertTrue(b.html, b.html.contains("<img src=\"file:///"))
    }

    @Test fun oldEncodingIsHonoured() {
        val f = epub(linkedMapOf(
            "META-INF/container.xml" to container(),
            "OEBPS/content.opf" to opf("""<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>""", """<itemref idref="c1"/>"""),
            "OEBPS/c1.xhtml" to page("<p>Café “quoted”</p>", "windows-1252").toByteArray(charset("windows-1252")),
        ))
        assertTrue(Epub.read(f)!!.html.contains("Café “quoted”"))
    }

    @Test fun cdataTitlesAndSeveralChaptersInOneFile() {
        val f = epub(linkedMapOf(
            "META-INF/container.xml" to container(),
            "OEBPS/content.opf" to opf(
                """<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/><item id="c1" href="all.xhtml" media-type="application/xhtml+xml"/>""",
                """<itemref idref="c1"/>""",
            ),
            "OEBPS/toc.ncx" to """<ncx><navMap>
                <navPoint id="a"><navLabel><text><![CDATA[Chapter One]]></text></navLabel><content src="all.xhtml"/></navPoint>
                <navPoint id="b"><navLabel><text>Chapter Two</text></navLabel><content src="all.xhtml#two"/></navPoint>
                <navPoint id="c"><navLabel><text>Chapter Three</text></navLabel><content src="all.xhtml#three"/></navPoint>
                </navMap></ncx>""",
            "OEBPS/all.xhtml" to page("""<p>First part. ${"Long enough to be more than a title line. ".repeat(8)}</p><p class="c" id="two">Second part starts.</p><h2 id="three">Chapter Three</h2><p>Third.</p>"""),
        ))
        val b = Epub.read(f)!!
        assertEquals("Chapter One", b.chapters[0].title)
        val html = b.html
        assertTrue(html, html.contains("<h2>Chapter One</h2>"))
        // The second chapter starts mid-file with a plain paragraph: it gets its heading there.
        assertTrue(html, Regex("<h2>Chapter Two</h2>\\s*<p class=\"c\" id=").containsMatchIn(html))
        // The third has its own heading already: not added twice.
        assertEquals(1, Regex("Chapter Three").findAll(html).count())
    }

    @Test fun landmarksDoNotNameChapters() {
        val f = epub(linkedMapOf(
            "META-INF/container.xml" to container(),
            "OEBPS/content.opf" to opf(
                """<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>""",
                """<itemref idref="c1"/>""",
            ).replace("version=\"2.0\"", "version=\"3.0\""),
            "OEBPS/nav.xhtml" to page("""<nav epub:type="landmarks"><ol><li><a href="c1.xhtml">Begin Reading</a></li></ol></nav>
                <nav epub:type="toc" id="toc"><ol><li><a href="c1.xhtml">The Real Name</a></li></ol></nav>"""),
            "OEBPS/c1.xhtml" to page("<p>Text.</p>"),
        ))
        assertEquals("The Real Name", Epub.read(f)!!.chapters[0].title)
    }

    @Test fun coverFromTheCoverPageAndInlinePictures() {
        val data = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png)
        val f = epub(linkedMapOf(
            "META-INF/container.xml" to container(),
            "OEBPS/content.opf" to opf(
                """<item id="cov" href="cover.xhtml" media-type="application/xhtml+xml"/><item id="img" href="i/front.jpg" media-type="image/jpeg"/><item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>""",
                """<itemref idref="cov"/><itemref idref="c1"/>""",
                meta = """<meta name="cover" content="cov"/>""",
            ),
            "OEBPS/cover.xhtml" to page("""<div><img src="i/front.jpg" alt="cover"/></div>"""),
            "OEBPS/i/front.jpg" to png,
            "OEBPS/c1.xhtml" to page("""<p>An ornament: <img src="$data"/></p>"""),
        ))
        val pics = dir()
        val b = Epub.read(f, pics)!!
        assertNotNull(b.cover)
        assertTrue(b.cover!!.readBytes().contentEquals(png))
        // The picture written into the page is saved, not dropped.
        assertTrue(b.html, b.html.contains("epub-data-"))
        assertNotNull(Epub.cover(f, dir()))
    }

    @Test fun drmIsSeenFontObfuscationIsNot() {
        fun book(algo: String) = epub(linkedMapOf(
            "META-INF/container.xml" to container(),
            "META-INF/encryption.xml" to """<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container" xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
                <enc:EncryptedData><enc:EncryptionMethod Algorithm="$algo"/><enc:CipherData><enc:CipherReference URI="OEBPS/c1.xhtml"/></enc:CipherData></enc:EncryptedData></encryption>""",
            "OEBPS/content.opf" to opf("""<item id="c1" href="c1.xhtml" media-type="application/xhtml+xml"/>""", """<itemref idref="c1"/>"""),
            "OEBPS/c1.xhtml" to page("<p>x</p>"),
        ))
        assertTrue(Epub.locked(book("http://www.w3.org/2001/04/xmlenc#aes128-cbc")))
        assertFalse(Epub.locked(book("http://www.idpf.org/2008/embedding")))
    }
}
