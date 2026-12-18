package app.obsi.core

import app.obsi.core.data.AppSettings
import app.obsi.core.data.Highlight
import app.obsi.core.data.VocabWord
import app.obsi.core.obsidian.BuiltNote
import app.obsi.core.obsidian.NoteMerge
import app.obsi.core.obsidian.NoteShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A note edited again and again ends up once in the Obsidian note, not once per edit. */
class NoteMergeBlockTest {
    private class Item(val highlights: List<Highlight>)

    private object Shape : NoteShape<Item> {
        override fun itemId(item: Item) = "x"
        override fun highlightsOf(item: Item) = item.highlights
        override fun entry(item: Item, h: Highlight, settings: AppSettings) =
            if (h.text.isBlank()) "- " + h.note.replace("\n", "\n  ") else "> ==" + h.text + "=="
        override fun wordsOf(item: Item) = emptyList<VocabWord>()
    }

    private val settings = AppSettings(contextInNote = "off")
    private val note = BuiltNote("V", "", "n", "", emptyList(), "", "")
    private fun merge(text: String, vararg hs: Highlight) = NoteMerge.merge(text, note, Item(hs.toList()), settings, Shape)

    @Test fun aNoteEditedTwiceIsWrittenOnce() {
        val start = "Mine.\n\n> ==the quote==\n"
        val first = merge(start, Highlight("h1", 1.0, 2.0, "the quote", note = "I think"))
        assertTrue(first.text.contains("- I think ^h-h1"))
        assertEquals(1, first.notes)
        assertEquals(0, first.newHighlights)

        val second = merge(first.text, Highlight("h1", 1.0, 2.0, "the quote", note = "I think this is wrong"))
        assertTrue(second.changed)
        assertTrue(second.text.contains("- I think this is wrong ^h-h1"))
        assertFalse(second.text.contains("- I think ^h-h1"))
        assertEquals(1, Regex("\\^h-h1").findAll(second.text).count())
        assertTrue(second.text.startsWith("Mine.\n\n> ==the quote=="))

        assertFalse(merge(second.text, Highlight("h1", 1.0, 2.0, "the quote", note = "I think this is wrong")).changed)
    }

    @Test fun aNoteOfManyLinesIsReplacedWhole() {
        val start = "> ==q==\n\n- one\n  two ^h-a\n\n- my own list item\n"
        val m = merge(start, Highlight("a", 1.0, 2.0, "q", note = "three"))
        assertEquals("> ==q==\n\n- three ^h-a\n\n- my own list item\n", m.text)
    }

    @Test fun aMarkerOnItsOwnLineTakesTheQuoteAboveIt() {
        val body = "a\n\n> ==x==\n> more\n\n^h-k\n\nb"
        val r = NoteMerge.blockRange(body, "^h-k")!!
        assertEquals("> ==x==\n> more\n\n^h-k", body.substring(r.first, r.last + 1))
        assertEquals(null, NoteMerge.blockRange(body, "^h-kk"))
    }
}
