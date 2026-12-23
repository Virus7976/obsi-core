package app.obsi.core

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightLink
import app.obsi.core.movie.QuoteContext
import app.obsi.core.ui.Md
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieQuoteContextTest {
    private fun h(id: String, text: String, start: Double = 10.0, end: Double = start, note: String = "", tags: List<String> = emptyList(), about: String = "", headline: String = "", links: List<HighlightLink> = emptyList()) =
        Highlight(id = id, startSec = start, endSec = end, text = text, note = note, tags = tags, about = about, headline = headline, links = links)

    // ---------- the note shape on screen ----------

    @Test fun blockIdsLeaveTheScreenText() {
        assertEquals("> [!context] Context\n> Words.", QuoteContext.clean("> [!context] Context\n> Words.\n\n^hl-a1"))
        assertEquals("**Context:** Words.", QuoteContext.clean("**Context:** Words. ^hl-a1"))
        // A wiki link to a block is kept: the markdown view shows its words.
        assertEquals("**Linked:** [[#^hl-b2|Youth]]: why", QuoteContext.clean("**Linked:** [[#^hl-b2|Youth]]: why"))
    }

    @Test fun theBodyIsNoteThenTagsThenContext() {
        val a = h("A1", "I'll be back.", note = "He means it.", tags = listOf("threat", " #promise"), about = "The Terminator leaves the station.", headline = "A promise")
        val body = QuoteContext.body(a, listOf(a))
        assertEquals("He means it.\n\n#threat #promise\n\n> [!context] A promise\n> The Terminator leaves the station.", body)
    }

    @Test fun theBodyRendersAsANoteWithACallout() {
        val a = h("A1", "Here's looking at you, kid.", note = "Said twice.", about = "Rick says goodbye.\n- He lets her go\n- He keeps his pride", headline = "Goodbye")
        val blocks = Md.parse(QuoteContext.body(a, listOf(a)))
        assertEquals(Md.Para("Said twice."), blocks[0])
        val c = blocks.last() as Md.Callout
        assertEquals("context", c.kind)
        assertEquals("Goodbye", c.title)
        assertTrue(c.body.contains("Rick says goodbye."))
        // The points become a list inside the callout.
        val inner = Md.parse(c.body)
        assertTrue(inner.any { it is Md.Bullets && it.items.size == 2 })
    }

    @Test fun noContextNoNoteIsEmpty() {
        assertEquals("", QuoteContext.body(h("A1", "Words"), emptyList()))
    }

    @Test fun shareTextCarriesQuoteFilmAndContext() {
        val a = h("A1", "Words here", about = "Why.", headline = "Head")
        val s = QuoteContext.shareText(a, "Casablanca (1942) · 1:02:03", listOf(a))
        assertTrue(s.startsWith("\u201CWords here\u201D\nCasablanca (1942) · 1:02:03\n\n> [!context] Head"))
    }

    @Test fun tagsAreWrittenOnceEach() {
        assertEquals("#a #b-c", QuoteContext.tagLine(listOf("a", "#a", "b c", " ")))
    }

    // ---------- the scene around a quote ----------

    private val cues = listOf(
        Cue(0.0, 2.0, "One."), Cue(3.0, 2.0, "Two."), Cue(6.0, 2.0, "Three."), Cue(9.0, 2.0, "Four."),
        Cue(12.0, 2.0, "Five."), Cue(15.0, 2.0, "Six."), Cue(18.0, 2.0, "Seven."), Cue(21.0, 2.0, "Eight."),
    )

    @Test fun aOneLineQuoteSitsInItsScene() {
        val s = QuoteContext.scene(cues, h("q", "Four.", start = 9.0, end = 11.0), before = 2, after = 2)
        assertEquals(listOf("Two.", "Three.", "Four.", "Five.", "Six."), s.map { it.text })
        assertEquals(listOf("Four."), s.filter { it.inQuote }.map { it.text })
    }

    @Test fun aTwoLineQuoteMarksBothLines() {
        val s = QuoteContext.scene(cues, h("q", "Four. Five.", start = 9.0, end = 14.0), before = 1, after = 1)
        assertEquals(listOf("Three.", "Four.", "Five.", "Six."), s.map { it.text })
        assertEquals(listOf("Four.", "Five."), s.filter { it.inQuote }.map { it.text })
    }

    @Test fun theSceneFollowsTheLineUpShift() {
        // The words were moved 2 s later: movie time 11 is cue "Four." (9 + 2).
        val s = QuoteContext.scene(cues, h("q", "Four.", start = 11.0, end = 13.0), shiftSec = 2.0, before = 0, after = 0)
        assertEquals(listOf("Four."), s.map { it.text })
        assertEquals(11.0, s.first().atSec, 0.001)
    }

    @Test fun theEdgesOfTheFilmAreKept() {
        val s = QuoteContext.scene(cues, h("q", "One.", start = 0.0, end = 2.0), before = 3, after = 1)
        assertEquals(listOf("One.", "Two."), s.map { it.text })
    }

    @Test fun aQuoteWithNoTimeHasNoScene() {
        assertTrue(QuoteContext.scene(cues, h("q", "Typed", start = -1.0)).isEmpty())
        assertTrue(QuoteContext.scene(emptyList(), h("q", "Four.", start = 9.0, end = 11.0)).isEmpty())
    }

    @Test fun aMomentFindsTheLineSaidThen() {
        // A moment at 10.5 s (no words): the line said then is "Four." (it began 1.5 s before the tap).
        val s = QuoteContext.scene(cues, h("m", "", start = 10.5, end = 10.5), before = 0, after = 0)
        assertEquals(listOf("Four."), s.map { it.text })
    }

    // ---------- stage and words ----------

    @Test fun workingWinsEvenWithoutAi() {
        assertEquals(QuoteContext.Stage.WORKING, QuoteContext.stage(false, HighlightContext.Status.Working, false))
        assertEquals(QuoteContext.Stage.OFF, QuoteContext.stage(false, HighlightContext.Status.Missing, false))
    }

    @Test fun aFailureShowsUntilItWorks() {
        assertEquals(QuoteContext.Stage.FAILED, QuoteContext.stage(true, HighlightContext.Status.Missing, true))
        assertEquals(QuoteContext.Stage.MADE, QuoteContext.stage(true, HighlightContext.Status.Made, true))
        assertEquals(QuoteContext.Stage.CHANGED, QuoteContext.stage(true, HighlightContext.Status.Changed, false))
        assertEquals(QuoteContext.Stage.NONE, QuoteContext.stage(true, null, false))
    }

    @Test fun nothingToTapWhileWorkingOrWithoutAi() {
        assertNull(QuoteContext.action(QuoteContext.Stage.WORKING))
        assertNull(QuoteContext.action(QuoteContext.Stage.OFF))
        assertEquals("Make context", QuoteContext.action(QuoteContext.Stage.NONE))
        assertEquals("Try context again", QuoteContext.action(QuoteContext.Stage.FAILED))
    }

    @Test fun theLineCountsOnlyQuotesWithWords() {
        val qs = listOf(h("a", "x", about = "y"), h("b", "z"), h("m", ""))
        assertEquals(1 to 2, QuoteContext.counts(qs))
        assertEquals("Context on 1 of 2", QuoteContext.line(QuoteContext.Stage.MADE, qs))
        assertEquals("", QuoteContext.line(QuoteContext.Stage.NONE, listOf(h("b", "z"))))
        assertEquals("Making context", QuoteContext.line(QuoteContext.Stage.WORKING, qs))
    }

    @Test fun neighboursGoInFilmOrderAndTimelessLast() {
        val qs = listOf(h("c", "c", start = 30.0), h("x", "x", start = -1.0), h("a", "a", start = 10.0), h("b", "b", start = 20.0))
        assertEquals(null to "b", QuoteContext.neighbours(qs, "a"))
        assertEquals("a" to "c", QuoteContext.neighbours(qs, "b"))
        assertEquals("c" to null, QuoteContext.neighbours(qs, "x"))
        assertEquals(null to null, QuoteContext.neighbours(qs, "nope"))
        assertFalse(QuoteContext.neighbours(qs, "c").second == "a")
    }

    // ---------- finding a quote ----------

    @Test fun everyWordMustBeSomewhere() {
        val a = h("a", "I'll be back.", note = "A promise", tags = listOf("threat"))
        assertTrue(QuoteContext.match("be back", a, "The Terminator") != null)
        assertTrue(QuoteContext.match("back terminator", a, "The Terminator") != null)
        assertNull(QuoteContext.match("back casablanca", a, "The Terminator"))
        assertEquals(0.0, QuoteContext.match("  ", a, "x")!!, 0.0)
    }

    @Test fun theQuoteItselfRanksAboveItsFilmAndContext() {
        val inQuote = h("q", "The kid is all right.")
        val inFilm = h("f", "Something else.")
        val inContext = h("c", "Other words.", about = "About the kid.")
        val found = QuoteContext.search("kid", listOf("The Kid" to inFilm, "Film" to inContext, "Film" to inQuote), { it.first }, { it.second })
        assertEquals(listOf("q", "c", "f"), found.map { it.second.id })
    }

    @Test fun tagsAndCurlyApostrophesMatch() {
        val a = h("a", "I\u2019ll be back.", tags = listOf("threat"))
        assertTrue(QuoteContext.match("i'll", a, "") != null)
        assertTrue(QuoteContext.match("#threat", a, "") != null)
    }

    @Test fun anEmptySearchKeepsTheOrder() {
        val items = listOf(1, 2, 3)
        assertEquals(items, QuoteContext.search("", items, { "" }, { h("x", "y") }))
    }

    // ---------- a quote caught mid-sentence ----------

    @Test fun aTapOnTheNextLineTakesItIn() {
        val q = h("q", "Four.", start = 9.0, end = 11.0)
        val scene = QuoteContext.scene(cues, q, before = 1, after = 1)
        val k = scene.indexOfFirst { it.text == "Five." }
        assertEquals("Add to the quote", QuoteContext.reshapeLabel(scene, k))
        val longer = QuoteContext.reshape(scene, q, k)!!
        assertEquals("Four. Five.", longer.text)
        assertEquals(9.0, longer.startSec, 0.001)
        assertEquals(14.0, longer.endSec, 0.001)
        assertEquals("q", longer.id)
    }

    @Test fun aTapOnAnEndLineLetsItGo() {
        val q = h("q", "Four. Five.", start = 9.0, end = 14.0)
        val scene = QuoteContext.scene(cues, q, before = 1, after = 1)
        val k = scene.indexOfFirst { it.text == "Four." }
        assertEquals("Take out of the quote", QuoteContext.reshapeLabel(scene, k))
        val shorter = QuoteContext.reshape(scene, q, k)!!
        assertEquals("Five.", shorter.text)
        assertEquals(12.0, shorter.startSec, 0.001)
    }

    @Test fun theOnlyLineStays() {
        val q = h("q", "Four.", start = 9.0, end = 11.0)
        val scene = QuoteContext.scene(cues, q, before = 1, after = 1)
        val k = scene.indexOfFirst { it.inQuote }
        assertNull(QuoteContext.reshapeLabel(scene, k))
        assertNull(QuoteContext.reshape(scene, q, k))
    }

    @Test fun yourOwnWordsAreNeverReplaced() {
        val q = h("q", "Four, more or less.", start = 9.0, end = 11.0)
        val scene = QuoteContext.scene(cues, q, before = 1, after = 1)
        assertNull(QuoteContext.reshape(scene, q, scene.indexOfFirst { it.text == "Five." }))
    }

    @Test fun aQuoteEndingAtItsLastLinesStartKeepsThatLine() {
        // Saved when the last line's length was not known: the end is that line's start.
        val q = h("q", "Four. Five.", start = 9.0, end = 12.0)
        val s = QuoteContext.scene(cues, q, before = 0, after = 0)
        assertEquals(listOf("Four.", "Five."), s.filter { it.inQuote }.map { it.text })
    }
}
