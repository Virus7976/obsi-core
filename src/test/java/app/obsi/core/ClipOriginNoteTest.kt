package app.obsi.core

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ClipOrigin
import app.obsi.core.data.Highlight
import app.obsi.core.data.QuoteSource
import app.obsi.core.data.VocabWord
import app.obsi.core.obsidian.BuiltNote
import app.obsi.core.obsidian.NoteKit
import app.obsi.core.obsidian.NoteMerge
import app.obsi.core.obsidian.NoteShape
import app.obsi.core.source.SourceNotes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A highlight from a compilation links to the full video it was cut from, in its note and in the source's own note. */
class ClipOriginNoteTest {
    private val origin = ClipOrigin("ORIGIN00001", 3734.0, 0.92, ClipOrigin.CONFIRMED, "Full interview", "Pod", "COMP0000001", "Best of")
    private val fullLine = "[Full interview, 1:02:14](https://youtu.be/ORIGIN00001?t=3734) · *Pod*"
    private val viaLine = "[Best of, 0:01](https://youtu.be/COMP0000001?t=1)"
    private fun h(o: ClipOrigin? = origin, note: String = "") = Highlight("h1", 1.0, 2.0, "the quote", note = note, origin = o)

    @Test fun theOriginLines() {
        assertEquals(fullLine, SourceNotes.fullVideo(h()))
        assertEquals(viaLine, SourceNotes.via(h()))
        assertEquals("$fullLine (close match)", SourceNotes.fullVideo(h(origin.copy(status = ClipOrigin.LIKELY))))
        // Brackets in a title would break the link: they become round ones.
        assertEquals("[Tate (LIVE), 1:02:14](https://youtu.be/ORIGIN00001?t=3734)", SourceNotes.fullVideo(h(origin.copy(title = "Tate [LIVE]", channel = ""))))
        assertEquals("", SourceNotes.fullVideo(h(null)))
        assertEquals("", SourceNotes.via(h(origin.copy(viaId = ""))))
    }

    @Test fun inTheHighlightsContext() {
        assertEquals("> [!context] Source\n> - Source: $fullLine\n> - Via: $viaLine\n\n^hl-h1", HighlightContext.markdown(h(), emptyList(), "box"))
        assertEquals("**Context:** Source: $fullLine · Via: $viaLine ^hl-h1", HighlightContext.markdown(h(), emptyList(), "off"))
        assertTrue(HighlightContext.markdown(h(), emptyList(), "off").startsWith(HighlightContext.SOURCE_LINE))
        // No origin: exactly as before.
        assertEquals("", HighlightContext.markdown(h(null), emptyList(), "box"))
        // With context written, the origin goes under it, before the links.
        val withAbout = h().copy(about = "He talks about training.")
        val box = HighlightContext.markdown(withAbout, emptyList(), "box")
        assertTrue(box, box.contains("> He talks about training.\n>\n> - Source: $fullLine\n> - Via: $viaLine\n\n^hl-h1"))
        val text = HighlightContext.markdown(withAbout, emptyList(), "text")
        assertTrue(text, text.startsWith("**Context:** He talks about training. Source: $fullLine · Via: $viaLine ^hl-h1"))
    }

    @Test fun aQuoteSourceAndAFullVideoTogether() {
        val both = h().copy(source = QuoteSource("Andrew Tate", "person", 90, "wikiquote"))
        val md = HighlightContext.markdown(both, emptyList(), "box")
        assertTrue(md, md.startsWith("> [!context] Source\n> [[Obsi/Sources/Andrew Tate|Andrew Tate]]"))
        assertTrue(md, md.contains("\n> - Full video: $fullLine\n> - Via: $viaLine\n\n^hl-h1"))
    }

    private class Item(val highlights: List<Highlight>)

    private object Shape : NoteShape<Item> {
        override fun itemId(item: Item) = "x"
        override fun highlightsOf(item: Item) = item.highlights
        override fun entry(item: Item, h: Highlight, settings: AppSettings) = NoteKit.entry(h, item.highlights, settings, "0:01", "app://x")
        override fun wordsOf(item: Item) = emptyList<VocabWord>()
    }

    private val note = BuiltNote("V", "", "n", "", emptyList(), "", "")
    private fun merge(style: String, text: String, vararg hs: Highlight) =
        NoteMerge.merge(text, note, Item(hs.toList()), AppSettings(contextInNote = style, highlightSyntax = "obsidian", highlightFormat = "> {text}"), Shape)

    @Test fun theNoteGetsTheOriginOnceAndKeepsYourNote() {
        for (style in listOf("box", "off")) {
            val start = "Mine.\n\n> ==🟡the quote==\n\nI think\n\n^hl-h1\n"
            // Found later: the note is rewritten once, with the full video under the quote and your note.
            val close = merge(style, start, h(origin.copy(status = ClipOrigin.LIKELY), note = "I think"))
            assertTrue(close.text, close.text.contains("$fullLine (close match)"))
            assertTrue(close.text, close.text.contains("I think"))
            assertEquals(close.text, 1, Regex("""\^hl-h1""").findAll(close.text).count())
            assertTrue(close.text, close.text.indexOf("I think") < close.text.indexOf("Full interview"))
            // Then found sure: the same lines change in place, never a second copy.
            val sure = merge(style, close.text, h(note = "I think"))
            assertFalse(sure.text, sure.text.contains("close match"))
            assertEquals(sure.text, 1, Regex("""Full interview""").findAll(sure.text).count())
            assertEquals(sure.text, 1, Regex("""\^hl-h1""").findAll(sure.text).count())
            assertTrue(sure.text.startsWith("Mine.\n\n> ==🟡the quote==\n\nI think\n\n"))
            // Nothing new: nothing written.
            assertFalse(merge(style, sure.text, h(note = "I think")).changed)
        }
    }

    @Test fun theFullVideosOwnNoteListsClipsFromEveryCompilation() {
        assertNull(SourceNotes.originSource(h(origin.copy(status = ClipOrigin.LIKELY))))
        assertNull(SourceNotes.originSource(h(origin.copy(title = ""))))
        val src = SourceNotes.originSource(h())!!
        assertEquals("Full interview", src.name)
        val e1 = SourceNotes.Entry(SourceNotes.marker(h()), "the quote", "Obsi/ObsiTube/Best of.md", "hl-h1", "Best of")
        val first = SourceNotes.add(null, src, e1)!!
        assertTrue(first, first.contains("type: obsi-source"))
        assertTrue(first, first.contains("- \u201Cthe quote\u201D · [[Obsi/ObsiTube/Best of#^hl-h1|Best of]] · [▶ 1:02:14](https://www.youtube.com/watch?v=ORIGIN00001&t=3734s)"))
        // A clip of the same full video in another compilation lands in the same note.
        val other = Highlight("h2", 5.0, 6.0, "other words", origin = origin.copy(t = 100.0, viaId = "COMP0000002", viaTitle = "Tate mix"))
        val e2 = SourceNotes.Entry(SourceNotes.marker(other), "other words", "Obsi/ObsiTube/Tate mix.md", "hl-h2", "Tate mix")
        val second = SourceNotes.add(first, SourceNotes.originSource(other)!!, e2)!!
        assertTrue(second, second.contains("[[Obsi/ObsiTube/Tate mix#^hl-h2|Tate mix]]"))
        assertTrue(second, second.contains("[[Obsi/ObsiTube/Best of#^hl-h1|Best of]]"))
        assertEquals(SourceNotes.fileName(src.name), SourceNotes.fileName(SourceNotes.originSource(other)!!.name))
    }
}
