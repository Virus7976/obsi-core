package app.obsi.core

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.AppSettings
import app.obsi.core.data.ClipTemplate
import app.obsi.core.data.Highlight
import app.obsi.core.data.NoteRef
import app.obsi.core.data.TemplateProperty
import app.obsi.core.data.VaultIndex
import app.obsi.core.data.VocabWord
import app.obsi.core.obsidian.BuiltNote
import app.obsi.core.obsidian.BuiltProperty
import app.obsi.core.obsidian.NoteKit
import app.obsi.core.obsidian.NoteMerge
import app.obsi.core.obsidian.NoteShape
import app.obsi.core.obsidian.ObsiBase
import app.obsi.core.share.SharedHighlight
import app.obsi.core.share.SharedSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every highlight is one block in the note that ends with its id: edits land in place, deletes take it out,
 * new ones go in by time, and notes from before ids upgrade without a single copy or lost word.
 */
class NoteBlocksTest {
    private class Item(val highlights: List<Highlight>)

    private class Shape(val s: AppSettings) : NoteShape<Item> {
        override fun itemId(item: Item) = "v1"
        override fun highlightsOf(item: Item) = item.highlights
        override fun entry(item: Item, h: Highlight, settings: AppSettings) =
            NoteKit.entry(h, item.highlights, settings, "0:" + h.startSec.toInt().toString().padStart(2, '0'), "https://y/" + h.startSec.toInt())
        override fun wordsOf(item: Item) = emptyList<VocabWord>()
    }

    private val s = AppSettings(contextInNote = "off", highlightFormat = "> {text}\n> [{time}]({link})")
    private val boxed = s.copy(contextInNote = "box")
    private val note = BuiltNote("V", "", "n", "", emptyList(), "", "")
    private fun merge(text: String, vararg hs: Highlight, settings: AppSettings = s) =
        NoteMerge.merge(text, note, Item(hs.toList()), settings, Shape(settings))
    private fun count(hay: String, needle: String) = Regex(Regex.escape(needle)).findAll(hay).count()

    private val a1 = Highlight("a1", 1.0, 2.0, "the quote", note = "I think", tags = listOf("idea"))
    private val b2 = Highlight("b2", 5.0, 6.0, "second", color = 2)

    /** A note the version before ids wrote: no ^hl- anywhere, your own paragraph between the quotes. */
    private val legacy = "# Video\n\n> ==🟡the quote==\n> [0:01](https://y/1)\n\nI think #idea\n\nMy own thought.\n\n> ==🟢second==\n> [0:05](https://y/5)\n"
    private val upgraded = "# Video\n\n> ==🟡the quote==\n> [0:01](https://y/1)\n\nI think #idea\n\n^hl-a1\n\nMy own thought.\n\n> ==🟢second==\n> [0:05](https://y/5)\n\n^hl-b2\n"

    // ---------- the entry ----------

    @Test fun everyEntryEndsWithItsId() {
        assertEquals("> ==🟡the quote==\n> [0:01](https://y/1)\n\nI think #idea\n\n^hl-a1", Shape(s).entry(Item(listOf(a1)), a1, s))
        assertEquals("> ==🟢second==\n> [0:05](https://y/5)\n\n^hl-b2", Shape(s).entry(Item(listOf(b2)), b2, s))
        val n = Highlight("n1", 7.0, 7.0, "", note = "just\nme", tags = listOf("my tag"))
        assertEquals("- [0:07](https://y/7) just me #my-tag ^hl-n1", Shape(s).entry(Item(listOf(n)), n, s))
    }

    @Test fun tagsWithNoNoteStayOffThePictureLine() {
        val h = Highlight("p1", 1.0, 2.0, "words", tags = listOf("t"), pictures = listOf("file:///a.png"))
        assertEquals("> ==🟡words==\n> [0:01](https://y/1) #t\n\n![](file:///a.png)\n\n^hl-p1", Shape(s).entry(Item(listOf(h)), h, s))
    }

    @Test fun tagsAreSlugs() {
        assertEquals("my-tag", NoteKit.tagSlug("my tag"))
        assertEquals("Big-Idea", NoteKit.tagSlug("#Big Idea!"))
        assertEquals("a/b", NoteKit.tagSlug("a//b"))
        assertEquals("", NoteKit.tagSlug("  # "))
        assertEquals(" #x #y", NoteKit.tagText(Highlight("t", 0.0, 1.0, "w", tags = listOf("x", "#x", "y", " "))))
    }

    @Test fun aNoteNeverTurnsIntoAHeadingOrAQuote() {
        assertEquals("\\# Heading\n\\> quote\nplain #tag\n\\---\n\\^hl-zz", NoteKit.noteText("# Heading\n> quote\nplain #tag\n---\n^hl-zz"))
    }

    // ---------- old notes ----------

    @Test fun anOldNoteWithoutIdsUpgradesWithNoCopies() {
        val m = merge(legacy, a1, b2)
        assertEquals(upgraded, m.text)
        assertEquals(0, m.newHighlights)
        assertEquals(1, count(m.text, "the quote"))
        assertEquals(1, count(m.text, "I think"))
        assertEquals(1, count(m.text, "My own thought."))
        // And then it stays as it is.
        assertFalse(merge(m.text, a1, b2).changed)
    }

    @Test fun anOldQuoteWithNoColourOrTimeIsUpgradedNotDoubled() {
        // The exact note from the ObsiTube VaultTest: a quote line with no colour and no time line, at the end of the file.
        val old = "---\ntitle: \"Eugenics debate\"\ntags:\n  - history\n---\n\nMy own words.\n\n> ==genetics and poverty==\n"
        val a = Highlight("a", 3.0, 4.0, "genetics and poverty")
        val b = Highlight("b", 9.0, 10.0, "a brand new thought", color = 2)
        val m = merge(old, a, b)
        assertTrue(m.text.contains("My own words."))
        assertEquals(1, m.newHighlights)
        assertEquals(1, count(m.text, "genetics and poverty"))
        assertTrue(m.text, m.text.contains("> ==🟡genetics and poverty==\n> [0:03](https://y/3)\n\n^hl-a\n\n> ==🟢a brand new thought==\n> [0:09](https://y/9)\n\n^hl-b\n"))
        assertTrue(m.text.startsWith("---\ntitle: \"Eugenics debate\"\ntags:\n  - history\n---\n\n"))
        assertFalse(merge(m.text, a, b).changed)
    }

    @Test fun anOldQuoteYouCannotTellApartIsLeftAloneAndNeverAdded() {
        // The app's words are shorter now: the longer quote holds them, so it is not added again.
        val old = "> ==🟡the quote, longer than now==\n> [0:01](https://y/1)\n"
        val m = merge(old, a1.copy(note = "", tags = emptyList()))
        assertFalse(m.changed)
        assertEquals(old, m.text)
    }

    @Test fun anOldNoteOfYoursUnderTheQuoteStays() {
        val old = "> ==🟡the quote==\n> [0:01](https://y/1)\n\nMy own words here.\n"
        val m = merge(old, a1.copy(note = "Totally different", tags = emptyList()))
        assertEquals("> ==🟡the quote==\n> [0:01](https://y/1)\n\nTotally different\n\n^hl-a1\n\nMy own words here.\n", m.text)
    }

    @Test fun anOlderLaterNoteFoldsIntoItsQuote() {
        val old = "> ==🟡the quote==\n> [0:01](https://y/1)\n\n- [0:01](https://y/1) I think ^h-a1\n"
        val m = merge(old, a1.copy(tags = emptyList()))
        assertEquals("> ==🟡the quote==\n> [0:01](https://y/1)\n\nI think\n\n^hl-a1\n", m.text)
    }

    @Test fun anOldNoteWithNoWordsGetsItsId() {
        val n = Highlight("n1", 7.0, 7.0, "", note = "just me")
        val m = merge("Mine.\n\n- [0:07](https://y/7) just me\n", n)
        assertEquals("Mine.\n\n- [0:07](https://y/7) just me ^hl-n1\n", m.text)
        val edited = merge(m.text, n.copy(note = "just me, again"))
        assertEquals("Mine.\n\n- [0:07](https://y/7) just me, again ^hl-n1\n", edited.text)
    }

    // ---------- edits in place ----------

    @Test fun aNoteTagsAndColourChangeInPlace() {
        val m = merge(upgraded, a1.copy(note = "I think this is wrong", tags = listOf("idea", "later"), color = 1), b2)
        assertEquals(
            "# Video\n\n> ==🔴the quote==\n> [0:01](https://y/1)\n\nI think this is wrong #idea #later\n\n^hl-a1\n\nMy own thought.\n\n> ==🟢second==\n> [0:05](https://y/5)\n\n^hl-b2\n",
            m.text,
        )
        assertEquals(1, m.notes)
        assertEquals(0, m.newHighlights)
        // A shorter note is written too: the note follows the app.
        val shorter = merge(m.text, a1.copy(note = "I think", tags = listOf("idea")), b2)
        assertEquals(upgraded, shorter.text)
    }

    @Test fun aWiderQuoteReplacesTheOldOne() {
        val m = merge(upgraded, a1.copy(text = "the quote and more", endSec = 3.0), b2)
        assertTrue(m.text.contains("> ==🟡the quote and more==\n> [0:01](https://y/1)\n\nI think #idea\n\n^hl-a1"))
        assertEquals(1, count(m.text, "the quote"))
        assertEquals(0, m.newHighlights)
    }

    @Test fun yourParagraphInsideTheBlockStays() {
        val withMine = upgraded.replace("I think #idea\n\n^hl-a1", "I think #idea\n\nInside mine.\n\n^hl-a1")
        val m = merge(withMine, a1.copy(note = "I think so"), b2)
        assertTrue(m.text, m.text.contains("I think so #idea\n\nInside mine.\n\n^hl-a1"))
        assertTrue(m.text.contains("My own thought."))
    }

    // ---------- deletes ----------

    @Test fun aDeletedHighlightGoesOrIsMarked() {
        // No note of yours in it: the block goes.
        val gone = merge(upgraded, a1)
        assertEquals("# Video\n\n> ==🟡the quote==\n> [0:01](https://y/1)\n\nI think #idea\n\n^hl-a1\n\nMy own thought.\n", gone.text)
        // Words under it: struck through, nothing lost, and only once.
        val marked = merge(upgraded, b2)
        assertTrue(marked.text, marked.text.contains("> ~~==🟡the quote==~~ (removed in app)\n> [0:01](https://y/1)\n\nI think #idea\n\n^hl-a1"))
        assertFalse(merge(marked.text, b2).changed)
        // An item with no highlights left never empties its note.
        assertFalse(merge(upgraded).changed)
    }

    // ---------- new highlights ----------

    @Test fun aNewHighlightGoesInByTime() {
        val c3 = Highlight("c3", 3.0, 4.0, "middle words")
        val m = merge(upgraded, a1, b2, c3)
        assertEquals(
            "# Video\n\n> ==🟡the quote==\n> [0:01](https://y/1)\n\nI think #idea\n\n^hl-a1\n\nMy own thought.\n\n" +
                "> ==🟡middle words==\n> [0:03](https://y/3)\n\n^hl-c3\n\n> ==🟢second==\n> [0:05](https://y/5)\n\n^hl-b2\n",
            m.text,
        )
        assertEquals(1, m.newHighlights)
        val d9 = Highlight("d9", 9.0, 10.0, "last words")
        assertTrue(merge(m.text, a1, b2, c3, d9).text.endsWith("^hl-b2\n\n> ==🟡last words==\n> [0:09](https://y/9)\n\n^hl-d9\n"))
    }

    @Test fun wordsElsewhereInTheNoteDoNotHideANewHighlight() {
        val old = "[0:12](https://y/12) the quote\n\nMy own note mentions the quote too.\n\n- **quote**: a word\n"
        val m = merge(old, a1)
        assertEquals(1, m.newHighlights)
        assertTrue(m.text.startsWith("[0:12](https://y/12) the quote\n\nMy own note mentions the quote too."))
        assertTrue(m.text.contains("> ==🟡the quote==\n> [0:01](https://y/1)\n\nI think #idea\n\n^hl-a1"))
    }

    @Test fun aShortHighlightInsideALongerOneKeepsBothContexts() {
        val long = Highlight("L1", 1.0, 4.0, "this is the quote here", about = "Long context.")
        val short = Highlight("S1", 2.0, 3.0, "the quote", about = "Short context.")
        val start = Shape(boxed).entry(Item(listOf(long)), long, boxed) + "\n"
        val m = merge(start, long, short, settings = boxed)
        assertTrue(m.text.startsWith(start.trimEnd()))
        assertEquals(1, count(m.text, "Long context."))
        assertEquals(1, count(m.text, "Short context."))
        assertEquals(1, count(m.text, "^hl-l1"))
        assertEquals(1, count(m.text, "^hl-s1"))
        assertFalse(merge(m.text, long, short, settings = boxed).changed)
        // The context code never gives the long quote the short one's context.
        val body = "> ==🟡this is the quote here== [↗]()\n"
        assertEquals(body to 0, HighlightContext.mergeInto(body, "v1", listOf(short), "box"))
    }

    @Test fun contextOffKeepsContextMadeBefore() {
        val old = "> ==🟡the quote==\n> [0:01](https://y/1)\n\n> [!context] Old\n> Old words.\n\n^hl-a1\n"
        val m = merge(old, a1.copy(note = "", tags = emptyList()))
        assertFalse(m.text, m.changed)
    }

    // ---------- line ends, YAML, properties ----------

    @Test fun windowsLineEndsStayWindowsLineEnds() {
        val m = merge(legacy.replace("\n", "\r\n"), a1, b2)
        assertEquals(upgraded.replace("\n", "\r\n"), m.text)
        val same = merge(m.text, a1, b2)
        assertFalse(same.changed)
        assertEquals(m.text, same.text)
    }

    @Test fun yamlEscapesAreRead() {
        val v = NoteMerge.readValues("---\ntitle: \"He said \\\"hi\\\" \\u00e9 \\\\ ok\"\nother: 'it''s'\n---\n")
        assertEquals("He said \"hi\" é \\ ok", v["title"])
        assertEquals("it's", v["other"])
        val p = BuiltProperty(TemplateProperty("p1", "title"), "text", "He said \"hi\"")
        val note2 = note.copy(properties = listOf(p))
        val existing = "---\n" + NoteKit.yaml(p) + "---\n\nbody\n"
        assertFalse(NoteMerge.merge(existing, note2, Item(emptyList()), s, Shape(s), replace = setOf("p1")).changed)
    }

    @Test fun everyNoteGetsItsObsiPropertiesOnce() {
        fun built(date: String, n: Int) = NoteKit.build(ClipTemplate(id = "t", name = "T", properties = emptyList()), mapOf("date" to date, "highlightCount" to n.toString()), s, "i9")
        val first = built("2026-12-19", 1)
        val names = first.properties.map { it.property.name }
        assertTrue(names.containsAll(listOf("obsi_id", "type", "app", "highlights", "updated")))
        val m = NoteMerge.merge("> ==🟡the quote==\n> [0:01](https://y/1)\n", first, Item(listOf(a1.copy(note = "", tags = emptyList()))), s, Shape(s))
        val v = NoteMerge.readValues(m.text)
        assertEquals(NoteKit.obsiId("i9"), v["obsi_id"])
        assertEquals("1", v["highlights"])
        assertEquals("2026-12-19", v["updated"])
        // Nothing new: the day is not written again.
        assertFalse(NoteMerge.merge(m.text, built("2026-12-20", 1), Item(listOf(a1.copy(note = "", tags = emptyList()))), s, Shape(s)).changed)
        // A new highlight: count and day both move.
        val more = NoteMerge.merge(m.text, built("2026-12-20", 2), Item(listOf(a1.copy(note = "", tags = emptyList()), b2)), s, Shape(s))
        val v2 = NoteMerge.readValues(more.text)
        assertEquals("2", v2["highlights"])
        assertEquals("2026-12-20", v2["updated"])
        assertEquals(1, count(more.text, "obsi_id:"))
    }

    @Test fun aTemplatesOwnTypeIsKept() {
        val props = NoteKit.withObsi(listOf(TemplateProperty("x", "type", "mine")), mapOf("obsiType" to "obsiread-book"), "id1", ObsiApp.Read)
        assertEquals("mine", props.first { it.name == "type" }.value)
        assertEquals("obsiread:id1", props.first { it.name == "obsi_id" }.value)
        assertEquals("ObsiRead", props.first { it.name == "app" }.value)
        assertEquals("obsitube-video", NoteKit.withObsi(emptyList(), emptyMap(), "v", ObsiApp.Tube).first { it.name == "type" }.value)
        assertEquals("obsilearn-lesson", NoteKit.withObsi(emptyList(), emptyMap(), "v", ObsiApp.Learn).first { it.name == "type" }.value)
    }

    @Test fun aNoteIsFoundByItsIdAfterAMove() {
        val idx = VaultIndex(
            "v",
            notes = listOf(
                NoteRef("Obsi/ObsiTube/Old name.md", "u1", 1L, props = mapOf("obsi_id" to listOf("obsitube:x"))),
                NoteRef("Elsewhere/New name.md", "u2", 5L, props = mapOf("obsi_id" to listOf("\"obsitube:x\""))),
                NoteRef("Other.md", "u3", 9L, props = mapOf("obsi_id" to listOf("obsitube:y"))),
            ),
        )
        assertEquals("Elsewhere/New name.md", idx.noteForId("obsitube:x")?.path)
        assertNull(idx.noteForId("obsitube:z"))
        assertNull(idx.noteForId(""))
    }

    @Test fun theLayoutCheckWantsWordsPlaceAndLink() {
        assertNull(NoteKit.layoutProblem(NoteKit.defaultLayout(true), timed = true))
        assertNull(NoteKit.layoutProblem(NoteKit.defaultLayout(false), timed = false))
        val p = NoteKit.layoutProblem("> {text}", timed = true)
        assertNotNull(p)
        assertTrue(p!!.contains("{time}") && p.contains("{link}"))
        assertNotNull(NoteKit.layoutProblem("[{time}]({link})", timed = false))
    }

    @Test fun theBaseFileIsBasesYaml() {
        assertTrue(ObsiBase.text.startsWith("filters:\n"))
        assertTrue(ObsiBase.text.contains("file.hasProperty(\"obsi_id\")"))
        assertTrue(ObsiBase.text.contains("groupBy:\n      property: note.type"))
        assertFalse(ObsiBase.text.contains("\t"))
    }

    // ---------- search ----------

    private fun hl(text: String, title: String = "Talk", tags: List<String> = emptyList()) =
        SharedHighlight(ObsiApp.Read, "i", title, text, "", 0L, "0", "40% in", 0L, tags)

    @Test fun searchFoldsAccentsAndCaseAndMatchesWordStarts() {
        val all = listOf(hl("Café au lait"), hl("The Art of War"), hl("A good start"), hl("Plain", title = "Dune"), hl("Tagged", tags = listOf("my tag")))
        assertEquals(listOf("Café au lait"), SharedSearch.highlights("CAFE", all).map { it.snippet })
        assertEquals(listOf("The Art of War"), SharedSearch.highlights("art", all).map { it.snippet })
        assertEquals(listOf("Plain"), SharedSearch.highlights("dune", all).map { it.snippet })
        assertEquals(listOf("Tagged"), SharedSearch.highlights("#my-tag", all).map { it.snippet })
        assertTrue(SharedSearch.highlights("#my", all).isEmpty())
        assertEquals("cafe", SharedSearch.fold("Café"))
    }
}
