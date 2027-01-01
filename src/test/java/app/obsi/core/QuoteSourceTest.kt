package app.obsi.core

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.AppSettings
import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.QuoteSource
import app.obsi.core.obsidian.NoteKit
import app.obsi.core.source.SourceNotes
import app.obsi.core.source.SourceRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Find the source": reading Wikiquote, finding a quote in captions, and writing the web of notes. */
class QuoteSourceTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("quote-source/$name")!!.readText()

    // ---------- Wikiquote ----------

    @Test fun aSimpsonsLineIsTheShow() {
        val hits = SourceRules.parseSearch(res("search-simpsons.json"))
        assertEquals(listOf("The Simpsons/Season 11"), hits.map { it.title })
        val cats = SourceRules.parseCategories(res("categories.json"))
        assertEquals("show", SourceRules.kindOf("The Simpsons/Season 11", cats.getValue("The Simpsons/Season 11")))
        assertEquals("The Simpsons", SourceRules.nameOf("The Simpsons/Season 11"))
        assertEquals("https://en.wikiquote.org/wiki/The_Simpsons/Season_11", SourceRules.pageUrl("The Simpsons/Season 11"))
    }

    @Test fun pagesAreToldApart() {
        val cats = SourceRules.parseCategories(res("categories.json"))
        assertEquals("person", SourceRules.kindOf("Steve Jobs", cats.getValue("Steve Jobs")))
        assertEquals("film", SourceRules.kindOf("Fight Club (film)", cats.getValue("Fight Club (film)")))
        assertEquals("theme", SourceRules.kindOf("Intuition", cats.getValue("Intuition")))
        assertEquals("theme", SourceRules.kindOf("February 24", cats.getValue("February 24")))
        assertEquals("theme", SourceRules.kindOf("Life", cats.getValue("Life")))
        assertEquals("Fight Club", SourceRules.nameOf("Fight Club (film)"))
    }

    /** Topic pages ("Intuition", "Life") come first in Wikiquote's search; the person's own page wins. */
    @Test fun thePersonsOwnPageBeatsATopicPage() {
        val hits = SourceRules.parseSearch(res("search-jobs.json"))
        assertEquals("Intuition", hits.first().title)
        val order = SourceRules.order(hits, SourceRules.parseCategories(res("categories.json")), hint = null, rejected = emptySet())
        assertEquals("Steve Jobs", order.first().title)
        assertEquals("person", order.first().kind)
    }

    @Test fun notRightIsNeverPickedAgain() {
        val hits = SourceRules.parseSearch(res("search-jobs.json"))
        val order = SourceRules.order(hits, SourceRules.parseCategories(res("categories.json")), hint = null, rejected = setOf("steve jobs"))
        assertTrue(order.none { it.title == "Steve Jobs" })
    }

    @Test fun aTopicPageNamesWhoSaidIt() {
        val text = SourceRules.parseWikitext(res("wikitext-theme.json"))!!
        val quote = "Your time is limited, so don’t waste it living someone else’s life."
        val line = SourceRules.lineOf(text, quote)
        assertTrue(line >= 0)
        assertEquals("Steve Jobs", SourceRules.creditUnder(text, line))
        val other = SourceRules.lineOf(text, "Being in a multicultural environment in childhood is going to give you intuition")
        assertEquals("Carlos Ghosn", SourceRules.creditUnder(text, other))
        assertEquals(-1, SourceRules.lineOf(text, "Nothing like this is on the page at all, not one bit"))
    }

    @Test fun quotesAboutAPersonAreNotTheirs() {
        val page = "'''Steve Jobs''' was a man.\n\n== Quotes ==\n* '''Stay hungry, stay foolish, and never settle for less.'''\n\n== Misattributed ==\n* Be the change you wish to see in the world.\n\n== Quotes about Jobs ==\n* He was the greatest designer of his whole generation.\n"
        val own = SourceRules.lineOf(page, "stay hungry stay foolish and never settle for less")
        assertFalse(SourceRules.notTheirs(SourceRules.sectionOf(page, own)))
        val about = SourceRules.lineOf(page, "He was the greatest designer of his whole generation")
        assertTrue(SourceRules.notTheirs(SourceRules.sectionOf(page, about)))
        val wrong = SourceRules.lineOf(page, "Be the change you wish to see in the world")
        assertTrue(SourceRules.notTheirs(SourceRules.sectionOf(page, wrong)))
    }

    @Test fun aGuessFromAiIsOnlyEverMaybe() {
        val s = SourceRules.parseAi("""{"source":"The Simpsons","kind":"show","sure":95}""")!!
        assertEquals("The Simpsons", s.name)
        assertEquals("show", s.kind)
        assertFalse(s.certain)
        assertNull(SourceRules.parseAi("""{"source":"unknown","sure":90}"""))
        assertNull(SourceRules.parseAi("no json"))
    }

    // ---------- captions ----------

    private val cues = listOf(
        Cue(10.0, 3.0, "[Music]"),
        Cue(13.0, 3.0, "so I said to myself"),
        Cue(16.5, 2.5, "YOUR TIME IS LIMITED, SO DON'T"),
        Cue(19.0, 3.0, "waste it living someone"),
        Cue(22.0, 3.0, "else's life! Don't be trapped"),
        Cue(25.0, 3.0, "by dogma."),
    )

    @Test fun aQuoteSplitOverCaptionLinesIsFound() {
        assertEquals(16.5, SourceRules.inCaptions("Your time is limited, so don't waste it living someone else's life.", cues)!!, 0.01)
    }

    @Test fun smallChangesStillMatch() {
        // Curly quotes, no punctuation, one word changed, one word dropped.
        assertEquals(16.5, SourceRules.inCaptions("your time is limited so don’t waste it live someone’s else life", cues)!!, 0.01)
        assertNotNull(SourceRules.inCaptions("Your time is limited so don't waste it living someone else's life", cues))
    }

    @Test fun otherWordsDoNotMatch() {
        assertNull(SourceRules.inCaptions("Stay hungry, stay foolish, and never settle for less than that.", cues))
        assertNull(SourceRules.inCaptions("too short", cues))
    }

    // ---------- what is looked at ----------

    @Test fun mixesAreSeen() {
        assertTrue(SourceRules.looksMixed("Best Motivational Speech Compilation 2024", "Some Channel"))
        assertTrue(SourceRules.looksMixed("WAKE UP | 1 Hour", "Daily Motivation"))
        assertTrue(SourceRules.looksMixed("Monday morning", "Clips", "0:00 Les Brown - Your dream\n3:12 Eric Thomas - Pain\n6:40 Steve Jobs - Death"))
        assertFalse(SourceRules.looksMixed("Steve Jobs' 2005 Stanford Commencement Address", "Stanford"))
        assertFalse(SourceRules.looksMixed("How to cook rice", "Cooking With Ann"))
    }

    @Test fun aQuoteSetOutAsAQuoteIsSeen() {
        assertTrue(SourceRules.looksQuoted("\u201CStupid sexy Flanders!\u201D"))
        assertTrue(SourceRules.looksQuoted("Stay hungry, stay foolish. — Steve Jobs"))
        assertTrue(SourceRules.looksQuoted("Stay hungry, stay foolish.", note = "Steve Jobs said this"))
        assertFalse(SourceRules.looksQuoted("The cell is the basic unit of life."))
        assertEquals("Steve Jobs", SourceRules.attribution("Stay hungry, stay foolish. — Steve Jobs, Stanford 2005"))
        assertEquals("Stay hungry, stay foolish.", SourceRules.quoteOf("\u201CStay hungry, stay foolish.\u201D — Steve Jobs"))
        assertEquals("Marcus Aurelius", SourceRules.attribution("You have power over your mind.", "quote from Marcus Aurelius"))
        // A dash inside a sentence is not a name.
        assertNull(SourceRules.attribution("Don't be trapped by dogma — which is living with the results"))
    }

    // ---------- the highlight's note ----------

    private val simpsons = QuoteSource("The Simpsons", "show", 92, "wikiquote", "abcdefghijk", 83.0, "Homer", "https://en.wikiquote.org/wiki/The_Simpsons/Season_11")
    private fun h(text: String, note: String = "", about: String = "", source: QuoteSource? = simpsons) =
        Highlight("H1", 0.0, 1.0, text, note = note, tags = listOf("funny"), about = about, source = source)

    @Test fun theSourceGoesAfterTheNoteAndTags() {
        SourceNotes.vault = ""
        val s = AppSettings(highlightFormat = "> {text} [↗]({link})")
        val x = h("Stupid sexy Flanders!", note = "My note.")
        assertEquals(
            "> ==\uD83D\uDFE1Stupid sexy Flanders!== [↗](app://x)\n\nMy note. #funny\n\n" +
                "> [!context] Source\n> [[Obsi/Sources/The Simpsons|The Simpsons]] · [▶ 1:23](https://www.youtube.com/watch?v=abcdefghijk&t=83s) · [Reel](obsidian://reel?title=The%20Simpsons&tab=quotes)\n\n^hl-h1",
            NoteKit.entry(x, listOf(x), s, "1:00", "app://x"),
        )
        // Line style, and context off: a context line, so Clips does not take it for your note.
        assertEquals(
            "**Context:** Source: [[Obsi/Sources/The Simpsons|The Simpsons]] · [▶ 1:23](https://www.youtube.com/watch?v=abcdefghijk&t=83s) · [Reel](obsidian://reel?title=The%20Simpsons&tab=quotes) ^hl-h1",
            HighlightContext.markdown(x, listOf(x), "off"),
        )
        // With context, the source is inside it.
        val c = h("Stupid sexy Flanders!", about = "Homer skis.")
        assertTrue(HighlightContext.markdown(c, listOf(c), "box").contains("> Homer skis.\n>\n> Source: [[Obsi/Sources/The Simpsons|The Simpsons]]"))
        // A guess is never written.
        val maybe = h("Stupid sexy Flanders!", source = simpsons.copy(sure = 55))
        assertEquals("", HighlightContext.markdown(maybe, listOf(maybe), "box"))
    }

    @Test fun anExistingNoteGetsTheSourceOnce() {
        val body = "> ==\uD83D\uDFE1Stupid sexy Flanders!== [↗](app://x)\n\nMy note. #funny\n"
        val x = h("Stupid sexy Flanders!", note = "My note.")
        for (style in listOf("box", "text", "off")) {
            val (out, n) = HighlightContext.mergeInto(body, "v1", listOf(x), style)
            assertEquals(style, 1, n)
            assertTrue(style, out.indexOf("My note. #funny") < out.indexOf("[[Obsi/Sources/The Simpsons|The Simpsons]]"))
            assertEquals(style, 1, Regex("Obsi/Sources/The Simpsons").findAll(out).count())
            assertEquals(style, out to 0, HighlightContext.mergeInto(out, "v1", listOf(x), style))
            // Not right: the line goes again.
            val (gone, _) = HighlightContext.mergeInto(out, "v1", listOf(x.copy(source = null)), style)
            assertFalse(style, gone.contains("Obsi/Sources"))
        }
    }

    @Test fun contextOffLeavesOldContextAlone() {
        val body = "> Quote one here [↗]()\n\n> [!context] Old\n> Old words.\n\n^hl-h1\n"
        val x = h("Quote one here")
        val (out, _) = HighlightContext.mergeInto(body, "v1", listOf(x), "off")
        assertTrue(out.contains("> Old words."))
        assertTrue(out.contains("**Context:** Source: [[Obsi/Sources/The Simpsons|The Simpsons]]"))
        // One block id only.
        assertEquals(1, Regex("""\^hl-h1""").findAll(out).count())
    }

    // ---------- the source note ----------

    private val entry = SourceNotes.Entry("q-h1", "Stupid sexy Flanders!", "", "hl-h1", "Best Homer moments")

    @Test fun aSourceNoteGetsEachQuoteOnce() {
        SourceNotes.vault = ""
        val first = SourceNotes.add(null, simpsons, entry)!!
        assertTrue(first.startsWith("---\ntype: obsi-source\nkind: show\n"))
        assertTrue(first.contains("wikiquote: \"https://en.wikiquote.org/wiki/The_Simpsons/Season_11\""))
        assertTrue(first.contains("links:\n  - \"https://www.youtube.com/watch?v=abcdefghijk\""))
        assertTrue(first.contains("## Quotes\n\n- \u201CStupid sexy Flanders!\u201D · Best Homer moments · [▶ 1:23]"))
        assertEquals(1, Regex("""\^q-h1""").findAll(first).count())
        assertNull(SourceNotes.add(first, simpsons, entry))
        // Saved to the vault later: the line gets its link to the highlight, once.
        val linked = SourceNotes.add(first, simpsons, entry.copy(notePath = "Obsi/ObsiTube/Best Homer moments.md"))!!
        assertTrue(linked.contains("[[Obsi/ObsiTube/Best Homer moments#^hl-h1|Best Homer moments]]"))
        assertEquals(1, Regex("""\^q-h1""").findAll(linked).count())
    }

    @Test fun whatYouWroteInASourceNoteStays() {
        val mine = "---\ntype: obsi-source\nlinks:\n  - \"https://example.com\"\n---\n\nMy thoughts on the show.\n\n## Quotes\n\n- \u201COld one\u201D · X ^q-old\n\nMore of my words.\n"
        val out = SourceNotes.add(mine, simpsons, entry)!!
        assertTrue(out.contains("My thoughts on the show."))
        assertTrue(out.contains("More of my words."))
        assertTrue(out.contains("  - \"https://example.com\"\n  - \"https://www.youtube.com/watch?v=abcdefghijk\""))
        // After the last quote line, before your words.
        assertTrue(out.indexOf("^q-old") < out.indexOf("^q-h1") && out.indexOf("^q-h1") < out.indexOf("More of my words."))
        // A line you changed is never taken out; the app's own line is.
        val changed = out.replace("Best Homer moments · [▶", "Best Homer moments (great) · [▶")
        assertNull(SourceNotes.drop(changed, simpsons, entry))
        val dropped = SourceNotes.drop(out, simpsons, entry)!!
        assertFalse(dropped.contains("^q-h1"))
        assertTrue(dropped.contains("My thoughts on the show."))
    }

    @Test fun namesAreSafeFileNames() {
        assertEquals("ACDC Live", SourceNotes.fileName("AC/DC: Live"))
        assertEquals("What is love", SourceNotes.fileName("What is love?"))
        assertEquals("[[Obsi/Sources/Tom Jerry|Tom / Jerry]]", SourceNotes.noteLink(QuoteSource("Tom | Jerry")))
    }

    @Test fun titleFillerIsNeverASourceName() {
        assertFalse(app.obsi.core.source.SourceRules.realName("En Vivo"))
        assertFalse(app.obsi.core.source.SourceRules.realName("Official Video"))
        assertFalse(app.obsi.core.source.SourceRules.realName("(Lyrics)"))
        assertTrue(app.obsi.core.source.SourceRules.realName("The Simpsons"))
        assertTrue(app.obsi.core.source.SourceRules.realName("Luis Fonsi"))
    }

    @Test fun anotherUploadOfTheSameSongIsNotASource() {
        assertTrue(app.obsi.core.source.SourceRules.sameWork("Luis Fonsi - Despacito (En Vivo)", "Luis Fonsi - Despacito ft. Daddy Yankee"))
        assertFalse(app.obsi.core.source.SourceRules.sameWork("Rocky Balboa - Speech to his son", "Rocky Balboa - Final round"))
    }
}
