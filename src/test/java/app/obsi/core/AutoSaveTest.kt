package app.obsi.core

import app.obsi.core.data.AppSettings
import app.obsi.core.data.ClipTemplate
import app.obsi.core.data.Highlight
import app.obsi.core.data.TemplateProperty
import app.obsi.core.data.VocabWord
import app.obsi.core.obsidian.AutoSave
import app.obsi.core.obsidian.NoteKit
import app.obsi.core.obsidian.NoteMerge
import app.obsi.core.obsidian.NoteShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared note code: the save guard, one highlight's entry and the careful merge. */
class AutoSaveTest {
    private val a = listOf(Highlight("a", 1.0, 2.0, "one"))
    private val b = a + Highlight("b", 3.0, 4.0, "two")

    @Test fun aSaveThatFailedRunsAgain() {
        val g = AutoSave.Guard()
        assertTrue(g.begin("x", a))
        assertFalse(g.end("x", a, ok = false))
        assertTrue(g.begin("x", a))
        g.end("x", a, ok = true)
        assertFalse(g.begin("x", a))
    }

    @Test fun onlyOneSaveOfAnItemAtATime() {
        val g = AutoSave.Guard()
        assertTrue(g.begin("x", a))
        assertFalse(g.begin("x", a))
        // New highlights while it runs wait for it, then run.
        assertFalse(g.begin("x", b))
        assertTrue(g.end("x", a, ok = true))
        assertTrue(g.begin("x", b))
        assertFalse(g.end("x", b, ok = true))
        // Another item is not held up.
        assertTrue(g.begin("y", a))
    }

    @Test fun workedTellsSkipsAndFailures() {
        assertTrue(AutoSave.worked(null))
        assertTrue(AutoSave.worked("Saved x to Obsidian."))
        assertFalse(AutoSave.worked("Auto-save failed. Phone full."))
        assertFalse(AutoSave.worked("Auto-save skipped: could not read your vault."))
    }

    private data class Item(val id: String, val highlights: List<Highlight>)
    private val s = AppSettings(highlightFormat = "> {text} [↗]({link})")

    private val shape = object : NoteShape<Item> {
        override fun itemId(item: Item) = item.id
        override fun highlightsOf(item: Item) = item.highlights
        override fun entry(item: Item, h: Highlight, settings: AppSettings) = NoteKit.entry(h, item.highlights, settings, "40% in", "app://x", chapter = "Ch 1")
        override fun entryWithoutChapter(item: Item, h: Highlight, settings: AppSettings) = NoteKit.entry(h, item.highlights, settings, "40% in", "app://x")
        override fun wordsOf(item: Item) = listOf(VocabWord("word", sourceId = item.id, addedAt = 1L))
    }

    @Test fun anEntryNamesItsChapterAndKeepsNotesAndTags() {
        val h = Highlight("h", 1.0, 2.0, "some\nwords", note = "mine", color = 2, tags = listOf("t"))
        assertEquals("> ==\uD83D\uDFE2some words== [Ch 1 ↗](app://x)\n\nmine #t\n\n^hl-h", NoteKit.entry(h, listOf(h), s, "40% in", "app://x", chapter = "Ch 1"))
        val n = Highlight("n", 1.0, 1.0, "", note = "just\nme")
        assertEquals("- [40% in](app://x) just me ^hl-n", NoteKit.entry(n, listOf(n), s, "40% in", "app://x"))
        assertEquals("- just me ^hl-n", NoteKit.entry(n, listOf(n), s, "40% in", "app://x", timedNote = false))
    }

    @Test fun aPictureAloneIsAddedOnce() {
        val pic = Highlight("p", 5.0, 5.0, "Picture", pictures = listOf("file:///a.png"), picture = true, note = "my note")
        val item = Item("i1", listOf(pic))
        val note = NoteKit.build(ClipTemplate(id = "t", name = "T", properties = listOf(TemplateProperty("p1", "title", "x", "text"))), mapOf(), s, "i1")
        val m = NoteMerge.merge("---\ntitle: x\n---\n\nmine\n", note, item, s, shape)
        assertTrue(m.text, m.text.contains("> ![](file:///a.png) [Ch 1 ↗](app://x)\n\nmy note"))
        assertTrue(m.text.contains("**word**"))
        assertFalse(m.text, NoteMerge.merge(m.text, note, item, s, shape).changed)
    }

    @Test fun anOldQuoteGetsItsChapterOnce() {
        val h = Highlight("h", 1.0, 2.0, "some words")
        val item = Item("i2", listOf(h))
        val note = NoteKit.build(ClipTemplate(id = "t", name = "T", properties = emptyList()), mapOf(), s, "i2")
        // Written before chapters and before ids: the quote line alone.
        val old = "mine\n\n> ==\uD83D\uDFE1some words== [↗](app://x)\n\n## Vocabulary\n\n- **word**\n"
        val m = NoteMerge.merge(old, note, item, s, shape)
        assertEquals("mine\n\n> ==\uD83D\uDFE1some words== [Ch 1 ↗](app://x)\n\n^hl-h\n\n## Vocabulary\n\n- **word**\n", app.obsi.core.data.ObsidianText.splitFrontmatter(m.text).second)
        assertEquals(1, m.addedHighlights)
        assertFalse(NoteMerge.merge(m.text, note, item, s, shape).changed)
    }
}
