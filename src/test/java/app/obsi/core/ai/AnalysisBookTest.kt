package app.obsi.core.ai

import app.obsi.core.export.ExportDoc
import app.obsi.core.export.ExportEpub
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** An analysis as a book for ObsiRead Books: chapters in the note's order, links back, one identifier per item. */
class AnalysisBookTest {
    private fun video(openAt: Boolean = true) = ExportDoc(
        "Cash and the crash", author = "Jack Neel", site = "YouTube", url = "https://youtu.be/v1", kind = "video", app = "ObsiTube",
        blocks = listOf(ExportDoc.Block.Para("Hi.", at = 0.0)),
        timeLink = { t -> "https://youtu.be/v1?t=${t.toLong()}" },
        openAt = if (openAt) { t -> "obsitube://watch?v=v1&t=${t.toLong()}" } else null,
    )

    private val ps = listOf(Analysis.Point("a", at = 60.0, id = "p1"), Analysis.Point("b", at = 120.0, id = "p2"))

    private fun talk() = Analysis.Result(
        summary = "A talk about cash.", shape = "talk", points = ps,
        sponsors = listOf(Analysis.Sponsor("Chime", 851.0)),
        topics = listOf(
            Analysis.Topic("The crash", "Coming in 2027.", listOf(Analysis.Said("Around May.", listOf("p1", "p2"), lead = "Timing")),
                listOf(Analysis.Example("1931 was the worst year", "goat years hit money", listOf("p2")))),
            Analysis.Topic("Digital dollar", "Cash goes.", listOf(Analysis.Said("33 days.", listOf("p2")))),
        ),
        claims = listOf(Analysis.Claim("A crash is coming", "His numbers", "weak", refs = listOf("p1"))),
        numbers = listOf(Analysis.Figure("40%", "The fall", 120.0)),
        entities = listOf(Analysis.Entity("Mark Cuban", "person", "Investor", quotes = listOf(Analysis.Quote("x", at = 60.0)))),
        questions = listOf("Is 2027 a goat year?"),
    )

    @Test fun aTalkHasTheNotesOrderOneChapterPerTopic() {
        val b = AnalysisBook.from(video(), talk(), "tube:v1")
        assertEquals(
            listOf("Summary", "1. The crash", "2. Digital dollar", "Claims and support", "Numbers and dates", "People, works and organisations named", "Questions worth checking"),
            b.chapters.map { it.title },
        )
        val crash = b.chapters[1].bits
        assertEquals("Coming in 2027.", crash.first().text)
        assertEquals("Timing. Around May.", crash[1].text)
        assertEquals(listOf("1:00", "2:00"), crash[1].links.map { it.label })
        assertTrue(crash.any { it.kind == "h" && it.text == "Examples" })
        assertEquals("1931 was the worst year: used to show goat years hit money.", crash.last().text)
        // Sponsors are listed once in the summary, with their time.
        assertEquals("obsitube://watch?v=v1&t=851", b.chapters[0].bits.last().links.single().url)
    }

    @Test fun eachShapeKeepsItsSectionsAndLeavesEmptyOnesOut() {
        val r = Analysis.Result(
            summary = "Bread.", shape = "recipe", points = ps,
            topics = listOf(Analysis.Topic("Knead", "Ten minutes.", listOf(Analysis.Said("Knead 10 minutes.", listOf("p1"))))),
            extras = listOf(Analysis.Extra("Ingredients", listOf(Analysis.Said("500 g flour.", listOf("p1"), lead = "Flour")))),
            claims = listOf(Analysis.Claim("Best bread ever")),
            definitions = listOf(Analysis.Definition("Proof", "Let it rise")),
        )
        val b = AnalysisBook.from(video(), r, "tube:v1")
        // A recipe has no claims table and no Tips here; nothing empty is kept.
        assertEquals(listOf("Summary", "Ingredients", "1. Knead", "Definitions"), b.chapters.map { it.title })
        assertTrue(b.chapters.all { it.bits.isNotEmpty() })
        val lesson = Analysis.Result(shape = "lecture", points = ps, topics = listOf(Analysis.Topic("Voltage", points = listOf(Analysis.Said("Push.", listOf("p1"))))),
            definitions = listOf(Analysis.Definition("Volt", "A unit")), questions = listOf("What is a volt?"))
        assertEquals(listOf("1. Voltage", "Key terms", "Check yourself"), AnalysisBook.from(video(), lesson, "learn:l1").chapters.map { it.title })
    }

    @Test fun linksOpenTheAppThereOrTheWebPageOrTheReader() {
        val inApp = AnalysisBook.from(video(), talk(), "tube:v1").chapters[1].bits[1].links.first().url
        assertEquals("obsitube://watch?v=v1&t=60", inApp)
        val web = AnalysisBook.from(video(openAt = false), talk(), "tube:v1").chapters[1].bits[1].links.first().url
        assertEquals("https://youtu.be/v1?t=60", web)
        // A book: the reader at that word, labelled by how far in; a place with no link is quoted to find it by.
        val book = ExportDoc("Engines", kind = "book", app = "ObsiRead", blocks = listOf(ExportDoc.Block.Para(List(100) { "word" }.joinToString(" "))),
            openAt = { w -> "obsiread://open?id=b1&w=${w.toLong()}" })
        val r = Analysis.Result(shape = "how-to",
            points = listOf(Analysis.Point("Cut.", w = 40, pos = 200, id = "p1"), Analysis.Point("Oil.", anchor = "the loom weaves", id = "p2")),
            topics = listOf(Analysis.Topic("Gears", points = listOf(Analysis.Said("Cut the gears first.", listOf("p1")), Analysis.Said("Oil them.", listOf("p2"))))))
        val bits = AnalysisBook.from(book, r, "read:b1").chapters.single().bits
        assertEquals(AnalysisBook.Link("40%", "obsiread://open?id=b1&w=40"), bits[0].links.single())
        assertEquals("Oil them. \u201cthe loom weaves\u201d", bits[1].text)
        assertTrue(bits[1].links.isEmpty())
    }

    @Test fun theSameItemAlwaysGetsTheSameBookIdentifier() {
        assertEquals(AnalysisBook.identifier("tube:v1"), AnalysisBook.identifier("tube:v1"))
        assertNotEquals(AnalysisBook.identifier("tube:v1"), AnalysisBook.identifier("tube:v2"))
        // Two analyses of one item (a new summary, a new title) are one book to a reader.
        val one = opf(AnalysisBook.from(video(), talk(), "tube:v1"))
        val two = opf(AnalysisBook.from(video().copy(title = "Renamed"), talk().copy(summary = "Other."), "tube:v1"))
        val id = "<dc:identifier id=\"uid\">${AnalysisBook.identifier("tube:v1")}</dc:identifier>"
        assertTrue(one, one.contains(id))
        assertTrue(two.contains(id))
        assertTrue(one.contains("<meta name=\"obsi:analysis\" content=\"tube:v1\"/>"))
        assertTrue(one.contains("<dc:title>Cash and the crash (analysis)</dc:title>"))
        // A plain export keeps its old identifier.
        assertFalse(opfOf(video()).contains("obsi:analysis"))
    }

    @Test fun theEpubKeepsTheLinksAndReadsBackItsItem() {
        val b = AnalysisBook.from(video(), talk(), "tube:v1")
        val out = ByteArrayOutputStream()
        AnalysisBook.write(b, out)
        val chapter = entries(out.toByteArray()).filterKeys { it.startsWith("OEBPS/c") }.values.joinToString("\n")
        assertTrue(chapter, chapter.contains("Timing. Around May. <a class=\"t\" href=\"obsitube://watch?v=v1&amp;t=60\">1:00</a>"))
        val f = File.createTempFile("analysis", ".epub")
        try {
            f.writeBytes(out.toByteArray())
            assertEquals("tube:v1", AnalysisBook.keyIn(f))
            val plain = ByteArrayOutputStream().also { ExportEpub.write(video(), it) }
            f.writeBytes(plain.toByteArray())
            assertNull(AnalysisBook.keyIn(f))
        } finally { f.delete() }
    }

    @Test fun thePlanKeepsTheBook() {
        val plan = AnalysisPlan.build(AnalysisPlan.Input(video(), talk(), Analysis.Mode.Deep, "m", 0L, "Obsi/ObsiTube", itemKey = "tube:v1"))
        assertEquals("tube:v1", plan.book.itemKey)
        assertEquals("Summary", plan.book.chapters.first().title)
        assertTrue(AnalysisBook.Book().isEmpty)
    }

    private fun opf(b: AnalysisBook.Book): String = entries(ByteArrayOutputStream().also { AnalysisBook.write(b, it) }.toByteArray()).getValue("OEBPS/content.opf")
    private fun opfOf(d: ExportDoc): String = entries(ByteArrayOutputStream().also { ExportEpub.write(d, it) }.toByteArray()).getValue("OEBPS/content.opf")

    private fun entries(bytes: ByteArray): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        ZipInputStream(bytes.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                out[e.name] = z.readBytes().toString(Charsets.UTF_8)
            }
        }
        return out
    }
}
