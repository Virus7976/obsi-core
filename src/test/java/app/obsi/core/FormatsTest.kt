package app.obsi.core

import app.obsi.core.doc.Cbz
import app.obsi.core.doc.Fb2
import app.obsi.core.doc.FileKind
import app.obsi.core.doc.Mhtml
import app.obsi.core.doc.TextBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FormatsTest {
    private fun file(bytes: ByteArray, suffix: String = ".bin"): File = Files.createTempFile("f", suffix).toFile().apply { writeBytes(bytes) }

    private fun zip(files: Map<String, Any>, suffix: String = ".zip"): File {
        val f = Files.createTempFile("z", suffix).toFile()
        ZipOutputStream(f.outputStream()).use { z ->
            files.forEach { (name, body) ->
                z.putNextEntry(ZipEntry(name))
                z.write(if (body is ByteArray) body else body.toString().toByteArray())
                z.closeEntry()
            }
        }
        return f
    }

    private fun dir() = Files.createTempDirectory("pics").toFile()

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)

    // ---------- sniffing ----------

    @Test fun sniffsByContent() {
        assertEquals("pdf", FileKind.sniff(file("%PDF-1.7\n%âãÏÓ\n1 0 obj".toByteArray(Charsets.ISO_8859_1))))
        assertEquals("rtf", FileKind.sniff(file("{\\rtf1\\ansi Hello}".toByteArray())))
        assertEquals("png", FileKind.sniff(file(png)))
        assertEquals("fb2", FileKind.sniff(file("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\">".toByteArray())))
        assertEquals("mhtml", FileKind.sniff(file("From: <Saved by Blink>\r\nSubject: x\r\nMIME-Version: 1.0\r\nContent-Type: multipart/related;\r\n\ttype=\"text/html\";\r\n\tboundary=\"b\"\r\n\r\n".toByteArray())))
        assertEquals("html", FileKind.sniff(file("<!DOCTYPE html><html><body>Hi</body></html>".toByteArray())))
        val mobi = ByteArray(100).also { "BOOKMOBI".toByteArray().copyInto(it, 60) }
        assertEquals("mobi", FileKind.sniff(file(mobi)))
        // Plain text says nothing about itself.
        assertNull(FileKind.sniff(file("# A note\n\nSome *Markdown* here.".toByteArray())))
    }

    @Test fun sniffsWhatAZipHolds() {
        assertEquals("epub", FileKind.sniff(zip(linkedMapOf("mimetype" to "application/epub+zip", "META-INF/container.xml" to "<container/>"))))
        assertEquals("docx", FileKind.sniff(zip(linkedMapOf("[Content_Types].xml" to "x", "word/document.xml" to "<w:document/>"))))
        assertEquals("odt", FileKind.sniff(zip(linkedMapOf("mimetype" to "application/vnd.oasis.opendocument.text", "content.xml" to "x"))))
        assertEquals("cbz", FileKind.sniff(zip(linkedMapOf("001.jpg" to png, "002.jpg" to png, "ComicInfo.xml" to "<ComicInfo/>"))))
        assertEquals("fb2", FileKind.sniff(zip(linkedMapOf("book.fb2" to "<FictionBook/>"))))
        assertEquals("zip", FileKind.sniff(zip(linkedMapOf("a.epub" to "x", "b.pdf" to "y"))))
    }

    @Test fun decidesBetweenNameMimeAndContent() {
        // A PDF named as text, or with no name, is a PDF.
        assertEquals("pdf", FileKind.decide("txt", null, "pdf"))
        assertEquals("pdf", FileKind.decide("", "pdf", "pdf"))
        // A plain zip keeps the name it was given: a .cbz or an .epub without its mimetype entry.
        assertEquals("cbz", FileKind.decide("cbz", null, "zip"))
        // Text says nothing: the name wins, then what the app said.
        assertEquals("markdown", FileKind.decide("markdown", "txt", null))
        assertEquals("md", FileKind.decide("", "md", null))
        assertEquals("htm", FileKind.decide("htm", null, "html"))
        assertEquals("pdf", FileKind.fromMime("application/pdf; charset=binary"))
        assertEquals("epub", FileKind.fromMime("application/epub+zip"))
        assertNull(FileKind.fromMime("application/octet-stream"))
    }

    @Test fun refusesKindleBooksPlainly() {
        val why = FileKind.refusal("azw3")!!
        assertTrue(why.contains("Convert it to EPUB, for example with Calibre."))
        assertNotNull(FileKind.refusal("MOBI"))
        assertNotNull(FileKind.refusal("cbr"))
        assertNull(FileKind.refusal("epub"))
    }

    // ---------- text encodings ----------

    @Test fun decodesTextInItsOwnEncoding() {
        assertEquals("café", TextBytes.decode("café".toByteArray(Charsets.UTF_8)))
        // Windows-1252: é is one byte, and curly quotes are 0x93/0x94.
        assertEquals("café “x”", TextBytes.decode(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte(), 0x20, 0x93.toByte(), 0x78, 0x94.toByte())))
        assertEquals("héllo", TextBytes.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "héllo".toByteArray(Charsets.UTF_16LE)))
        assertEquals("plain text here", TextBytes.decode("plain text here".toByteArray(Charsets.UTF_16LE)))
        assertEquals("abc", TextBytes.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "abc".toByteArray()))
    }

    @Test fun xmlNamesItsEncoding() {
        val src = "<?xml version=\"1.0\" encoding=\"windows-1251\"?><p>Привет</p>"
        assertEquals(src, TextBytes.xml(src.toByteArray(charset("windows-1251"))))
    }

    // ---------- FictionBook ----------

    private val fb2 = """<?xml version="1.0" encoding="windows-1251"?>
<FictionBook xmlns="http://www.gribuser.ru/xml/fictionbook/2.0" xmlns:l="http://www.w3.org/1999/xlink">
 <description><title-info>
  <author><first-name>Лев</first-name><last-name>Толстой</last-name></author>
  <book-title>Война и мир</book-title><lang>ru</lang>
  <sequence name="Epics" number="2"/>
  <coverpage><image l:href="#cover.png"/></coverpage>
 </title-info></description>
 <body>
  <title><p>Война и мир</p></title>
  <section><title><p>Часть 1</p></title>
   <epigraph><p>Words before.</p><text-author>Someone</text-author></epigraph>
   <p>Он <emphasis>сказал</emphasis> &amp; ушёл.<a l:href="#n1" type="note">1</a></p>
   <image l:href="#cover.png"/>
   <section><title><p>Глава 1</p></title><p>Inner text.</p>
    <poem><stanza><v>Line one</v><v>Line two</v></stanza></poem></section>
  </section>
 </body>
 <body name="notes"><section id="n1"><title><p>1</p></title><p>A note.</p></section></body>
 <binary id="cover.png" content-type="image/png">${Base64.getEncoder().encodeToString(png)}</binary>
</FictionBook>"""

    @Test fun readsFictionBook() {
        val pics = dir()
        val b = Fb2.read(file(fb2.toByteArray(charset("windows-1251")), ".fb2"), pics)!!
        assertEquals("Война и мир", b.title)
        assertEquals("Лев Толстой", b.author)
        assertEquals("ru", b.language)
        assertEquals("Epics", b.series)
        assertEquals(2.0, b.seriesIndex, 0.0)
        assertNotNull(b.cover)
        assertTrue(b.cover!!.readBytes().contentEquals(png))
        assertTrue(b.html, b.html.contains("<h2>Часть 1</h2>"))
        assertTrue(b.html, b.html.contains("<h3>Глава 1</h3>"))
        assertTrue(b.html, b.html.contains("Он <em>сказал</em> &amp; ушёл.<sup>1</sup>"))
        assertTrue(b.html, b.html.contains("<blockquote><p>Words before.</p>"))
        assertTrue(b.html, b.html.contains("Line one<br>Line two"))
        assertTrue(b.html, b.html.contains("<h2>Notes</h2>"))
        assertTrue(b.html, b.html.contains("<img src=\"file:///"))
        // The body's own title is the book's name, shown already: not repeated as text.
        assertFalse(b.html.contains("<p>Война и мир</p>"))
    }

    @Test fun readsZippedFictionBook() {
        val b = Fb2.read(zip(linkedMapOf("book.fb2" to fb2.replace("windows-1251", "utf-8")), ".fb2.zip"), null)!!
        assertEquals("Война и мир", b.title)
        // No folder for pictures: they are left out.
        assertNull(b.cover)
        assertFalse(b.html.contains("<img"))
    }

    @Test fun notAFictionBookIsNull() {
        assertNull(Fb2.read(file("<html><body>hi</body></html>".toByteArray()), null))
    }

    // ---------- MHTML ----------

    @Test fun readsChromeSavedPage() {
        val pic = Base64.getMimeEncoder().encodeToString(png)
        val src = "From: <Saved by Blink>\r\n" +
            "Snapshot-Content-Location: https://example.com/a\r\n" +
            "Subject: A page\r\n" +
            "MIME-Version: 1.0\r\n" +
            "Content-Type: multipart/related;\r\n\ttype=\"text/html\";\r\n\tboundary=\"----MultipartBoundary--abc----\"\r\n\r\n\r\n" +
            "------MultipartBoundary--abc----\r\n" +
            "Content-Type: text/html\r\nContent-ID: <frame-1@mhtml.blink>\r\nContent-Transfer-Encoding: quoted-printable\r\nContent-Location: https://example.com/a\r\n\r\n" +
            "<html><head><meta charset=3D\"utf-8\"></head><body><p>Caf=C3=A9 is a very long line that goes on =\r\nand on.</p><img src=3D\"https://example.com/p.png\"></body></html>\r\n" +
            "------MultipartBoundary--abc----\r\n" +
            "Content-Type: image/png\r\nContent-Transfer-Encoding: base64\r\nContent-Location: https://example.com/p.png\r\n\r\n" +
            pic + "\r\n" +
            "------MultipartBoundary--abc------\r\n"
        val pics = dir()
        val html = Mhtml.html(src.toByteArray(Charsets.ISO_8859_1), pics)!!
        assertTrue(html, html.contains("<p>Café is a very long line that goes on and on.</p>"))
        assertFalse(html, html.contains("https://example.com/p.png"))
        assertTrue(html, html.contains("src=\"file:///"))
        assertEquals(1, pics.listFiles()!!.size)
    }

    @Test fun quotedPrintableSoftBreaks() {
        assertEquals("a=b c", String(Mhtml.quotedPrintable("a=3Db =\r\nc".toByteArray())))
    }

    // ---------- comics ----------

    @Test fun comicPagesInNameOrder() {
        assertEquals(listOf("p1.jpg", "p2.jpg", "p10.jpg"), Cbz.pages(listOf("p10.jpg", "p2.jpg", "p1.jpg", "ComicInfo.xml", "__MACOSX/._p1.jpg")))
        val pics = dir()
        val b = Cbz.read(zip(linkedMapOf(
            "Issue/page10.png" to png, "Issue/page2.png" to png, "Issue/page1.png" to png,
            "ComicInfo.xml" to "<ComicInfo><Title>The Ride</Title><Series>Wheels</Series><Number>3</Number><Writer>Ann &amp; Bo</Writer></ComicInfo>",
        ), ".cbz"), pics, "fallback")!!
        assertEquals("The Ride", b.title)
        assertEquals("Wheels", b.series)
        assertEquals(3.0, b.seriesIndex, 0.0)
        assertEquals("Ann & Bo", b.author)
        assertEquals(3, Regex("<img").findAll(b.html).count())
        assertTrue(b.cover!!.name.startsWith("cbz-0001-"))
        // Pages one, two, ten: the copies are named in that order.
        val names = Regex("cbz-(\\d+)-").findAll(b.html).map { it.groupValues[1] }.toList()
        assertEquals(listOf("0001", "0002", "0003"), names)
    }
}
