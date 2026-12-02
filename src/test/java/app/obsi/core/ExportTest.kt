package app.obsi.core

import app.obsi.core.data.Export
import app.obsi.core.data.Highlight
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportTest {
    private val h1 = Highlight("a", 1.0, 2.0, "Fear is the mind-killer", note = "say it \"twice\"", color = 2, tags = listOf("dune"))
    private val h2 = Highlight("b", 5.0, 6.0, "Line one\nline two <b>")
    private val src = Export.Source("Dune", "Frank Herbert", "https://x.y/dune", listOf(h1, h2), place = { "p${it.startSec.toInt()}" })
    private val empty = Export.Source("Nothing", highlights = emptyList())

    @Test fun markdownQuotesEachLine() {
        val md = Export.highlights(listOf(src, empty), Export.Format.Markdown, "My highlights")
        assertTrue(md.startsWith("# My highlights\n"))
        assertTrue("## Dune" in md)
        assertTrue("> Line one\n> line two <b>" in md)
        assertTrue("*Green · p1 · #dune" in md)
        assertFalse("Nothing" in md)
    }

    @Test fun csvQuotesAndDoublesQuotes() {
        val csv = Export.highlights(listOf(src), Export.Format.Csv)
        val lines = csv.removePrefix("﻿").split("\r\n").filter { it.isNotEmpty() }
        // A header and two rows. The second text has a line break, kept inside its quotes.
        assertEquals(3, lines.size)
        assertTrue(lines[0].startsWith("\"Source\",\"Author\""))
        assertTrue("\"say it \"\"twice\"\"\"" in csv)
    }

    @Test fun jsonReadsBack() {
        val arr = Json.parseToJsonElement(Export.highlights(listOf(src), Export.Format.Json)).jsonArray
        val hs = arr[0].jsonObject["highlights"]!!.jsonArray
        assertEquals(2, hs.size)
        assertEquals("Green", hs[0].jsonObject["color"]!!.jsonPrimitive.content)
        assertEquals("p5", hs[1].jsonObject["place"]!!.jsonPrimitive.content)
    }

    @Test fun htmlEscapes() {
        val html = Export.highlights(listOf(src), Export.Format.Html)
        assertTrue("line two &lt;b&gt;" in html)
        assertFalse("<b>" in html.substringAfter("<body>"))
    }

    @Test fun tableAndOpml() {
        val rows = listOf(Export.Row("A [b]", "Me", "https://a", done = true), Export.Row("C", progress = 40))
        val md = Export.table(rows, Export.Format.Markdown)
        assertTrue("- [x] [A [b)](https://a)" in md)
        assertTrue("- [ ] C · 40%" in md)
        val opml = Export.opml(listOf("Tom & Jerry" to "https://t/feed?a=1&b=2"))
        assertTrue("text=\"Tom &amp; Jerry\"" in opml)
        assertTrue("xmlUrl=\"https://t/feed?a=1&amp;b=2\"" in opml)
    }

    @Test fun fileNamesAreSafe() {
        assertEquals("Work Research.md", Export.fileName("Work/Research", Export.Format.Markdown))
        assertEquals("export.csv", Export.fileName("  ", Export.Format.Csv))
    }

    @Test fun leftOutFieldsAreLeftOut() {
        val f = Export.All - setOf(Export.Field.Note, Export.Field.Colour, Export.Field.Title, Export.Field.Author)
        val md = Export.highlights(listOf(src), Export.Format.Markdown, "My highlights", f)
        assertFalse("# My highlights" in md)
        assertFalse("twice" in md)
        assertFalse("Green" in md)
        assertFalse("Frank Herbert" in md)
        assertTrue("> Fear is the mind-killer" in md)
        val csv = Export.highlights(listOf(src), Export.Format.Csv, fields = f)
        assertFalse("\"Note\"" in csv)
        assertFalse("\"Author\"" in csv)
        val blocks = Export.highlightBlocks(listOf(src), "T", f)
        assertFalse(blocks.any { it is Export.Block.Title || it is Export.Block.Note })
        val rows = Export.table(listOf(Export.Row("A", "Me", "https://a", tags = listOf("x"))), Export.Format.Csv, fields = setOf(Export.Field.Tags))
        assertTrue(rows.contains("\"Title\",\"Tags\""))
    }

    @Test fun groupsShowOnlyForTheirFormats() {
        val top = Export.HighlightGroups.first { Export.Field.Title in it.fields }
        assertFalse(Export.Format.Csv in top.formats!!)
        assertTrue(Export.HighlightGroups.first { Export.Field.PageNumbers in it.fields }.formats == setOf(Export.Format.Pdf))
    }

    @Test fun eachHighlightCanSayItsPage() {
        val paged = Export.Source(src.title, src.author, src.url, src.highlights, page = { 42 })
        assertTrue("p. 42" in Export.highlights(listOf(paged), Export.Format.Markdown))
        assertTrue("\"Page\"" in Export.highlights(listOf(paged), Export.Format.Csv))
        assertTrue("\"page\":42" in Export.highlights(listOf(paged), Export.Format.Json))
        assertTrue(Export.highlightBlocks(listOf(paged)).any { it is Export.Block.Meta && "p. 42" in it.text })
        assertFalse("p. 42" in Export.highlights(listOf(paged), Export.Format.Markdown, fields = Export.All - Export.Field.Page))
        // No pages (a video): nothing is written.
        assertFalse("p. " in Export.highlights(listOf(src), Export.Format.Markdown))
    }
}
