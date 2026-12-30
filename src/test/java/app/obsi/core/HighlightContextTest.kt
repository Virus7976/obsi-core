package app.obsi.core

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightContextTest {
    private fun h(id: String, text: String, about: String = "", links: List<HighlightLink> = emptyList(), note: String = "") =
        Highlight(id, 0.0, 0.0, text, note = note, about = about, links = links)

    private val item = HighlightContext.Item("b1", "Dorian Gray", "Oscar Wilde", "book", emptyList())

    @Test fun aLinkToAHighlightNotInTheListIsDropped() {
        val reply = """{"highlights":[{"h":"H1","context":"Context: Lord Henry speaks.","links":[{"to":"H2","why":"Both on youth."},{"to":"H9","why":"Made up."},{"to":"H1","why":"Itself."},{"to":"H2","why":""}],"tags":["#Youth","beauty and art"]}]}"""
        val got = HighlightContext.parse(reply, mapOf("H1" to "a", "H2" to "b"))
        val a = got.getValue("a")
        assertEquals("Lord Henry speaks.", a.about)
        assertEquals(listOf(HighlightLink("b", "Both on youth.")), a.links)
        assertEquals(listOf("youth", "beauty-and-art"), a.tags)
    }

    @Test fun brokenJsonGivesNothing() {
        assertTrue(HighlightContext.parse("Sorry, I can't.", mapOf("H1" to "a")).isEmpty())
        assertTrue(HighlightContext.parse("""{"highlights":[{"h":"H7","context":"x"}]}""", mapOf("H1" to "a")).isEmpty())
    }

    @Test fun aLinkGoesBothWaysAtMostThree() {
        val made = mapOf(
            "a" to HighlightContext.Made("A", listOf(HighlightLink("b", "why ab")), emptyList()),
            "b" to HighlightContext.Made("B", emptyList(), emptyList()),
        )
        val out = HighlightContext.symmetric(made)
        assertEquals(listOf(HighlightLink("a", "why ab")), out.getValue("b").links)
        assertEquals(listOf(HighlightLink("b", "why ab")), out.getValue("a").links)
    }

    @Test fun itRunsOnlyWhenYouAreDone() {
        val now = 100L * 86_400_000L
        val hs = listOf(h("a", "q"))
        assertFalse(HighlightContext.due(HighlightContext.Item("x", "T", "", "book", hs), now))
        assertTrue(HighlightContext.due(HighlightContext.Item("x", "T", "", "book", hs, done = true), now, made = false))
        // Finished, but you read it a minute ago: the last highlights may still come.
        assertFalse(HighlightContext.due(HighlightContext.Item("x", "T", "", "book", hs, done = true, opened = now - 60_000L), now, made = false))
        assertTrue(HighlightContext.due(HighlightContext.Item("x", "T", "", "book", hs, done = true, opened = now - 2 * 3_600_000L), now, made = false))
        // Finished and it has context: reading it again waits 14 days, like any book.
        assertFalse(HighlightContext.due(HighlightContext.Item("x", "T", "", "book", hs, done = true, opened = now - 2 * 86_400_000L), now, made = true))
        assertTrue(HighlightContext.due(HighlightContext.Item("x", "T", "", "book", hs, done = true, opened = now - 15 * 86_400_000L), now, made = true))
        assertTrue(HighlightContext.due(HighlightContext.Item("x", "T", "", "book", hs, opened = now - 15 * 86_400_000L), now))
        assertFalse(HighlightContext.due(HighlightContext.Item("x", "T", "", "book", hs, opened = now - 3 * 86_400_000L), now))
    }

    @Test fun aNewNoteMakesTheWebOutOfDate() {
        val a = HighlightContext.Item("x", "T", "", "book", listOf(h("a", "q")))
        val b = HighlightContext.Item("x", "T", "", "book", listOf(h("a", "q", note = "my thought")))
        assertTrue(HighlightContext.sig(a) != HighlightContext.sig(b))
        // Context and links do not count: only what you made.
        val c = HighlightContext.Item("x", "T", "", "book", listOf(h("a", "q", about = "AI words")))
        assertEquals(HighlightContext.sig(a), HighlightContext.sig(c))
    }

    @Test fun theAskHasTheWholeShortTextAndEveryHighlight() {
        val hs = listOf(h("a", "They must interest you, Dorian.", note = "manipulation"), h("b", "Youth is the one thing worth having."))
        val label = mapOf("a" to "H1", "b" to "H2")
        val list = HighlightContext.listing(hs, label, 1000, listOf(100, 500))
        val ask = HighlightContext.webAsk(item, "THE WHOLE TEXT", "", list, listOf("H1", "H2"), emptyList(), listOf("power"))
        assertTrue(ask.contains("The whole text:\nTHE WHOLE TEXT"))
        assertTrue(ask.contains("H1 (near the start): \"They must interest you, Dorian.\"\n   Reader's note: manipulation"))
        assertTrue(ask.contains("H2 (about 50% in)"))
        assertTrue(ask.contains("The reader's tags: power"))
        assertTrue(ask.endsWith("Write the title, context, points, links and tags for: H1, H2"))
        assertTrue(HighlightContext.webSystem("book").contains("If you are not sure, do not link"))
        // No fixed template to fill: no point is a must, and nothing is guessed.
        val film = HighlightContext.webSystem("film", lore = true)
        assertTrue(film.contains("Never guess"))
        assertTrue(film.contains("An empty list is right"))
        assertTrue(film.contains("cast list"))
        assertTrue(!film.contains("3 to 5 short bullet"))
        // A talk is about the point being made, not a scene.
        assertTrue(HighlightContext.webSystem("video").contains("the point being made"))
    }

    @Test fun theNoteGetsContextLinksAndBlockIds() {
        val a = h("A1", "They must interest you, Dorian.", about = "Lord Henry teases Dorian.", links = listOf(HighlightLink("B2", "Both show his pull.")))
        val b = h("B2", "Youth is the one thing worth having.", about = "Lord Henry's creed.", links = listOf(HighlightLink("A1", "Both show his pull.")))
        val all = listOf(a, b)
        assertEquals(
            "> [!context] Context\n> Lord Henry teases Dorian.\n>\n> **Linked:** [[#^hl-b2|Youth is the one thing worth…]]: Both show his pull.\n\n^hl-a1",
            HighlightContext.markdown(a, all, "box"),
        )
        assertEquals(
            "**Context:** Lord Henry teases Dorian. ^hl-a1\n\n**Linked:** [[#^hl-b2|Youth is the one thing worth…]]: Both show his pull.",
            HighlightContext.markdown(a, all, "text"),
        )
        assertEquals("", HighlightContext.markdown(a, all, "off"))
    }

    @Test fun anOldContextUnderTheQuoteMovesAfterTheNote() {
        val body = "# Book\n\n> ==🟡They must interest you, Dorian.== [↗]()\n\n> [!info] Context\n> Old words from the first version.\n\nMy own note.\n"
        val a = h("A1", "They must interest you, Dorian.", about = "New words.")
        val (out, n) = HighlightContext.mergeInto(body, "b1", listOf(a), "box")
        assertEquals(1, n)
        assertEquals("# Book\n\n> ==🟡They must interest you, Dorian.== [↗]()\n\nMy own note.\n\n> [!context] Context\n> New words.\n\n^hl-a1\n", out)
        val (again, m) = HighlightContext.mergeInto(out, "b1", listOf(a), "box")
        assertEquals(0, m)
        assertEquals(out, again)
    }

    @Test fun aQuoteWithNoContextYetGetsIt() {
        val body = "> Quote one [↗]()\n"
        val (out, n) = HighlightContext.mergeInto(body, "b1", listOf(h("q1", "Quote one", about = "Why.")), "text")
        assertEquals(1, n)
        assertEquals("> Quote one [↗]()\n\n**Context:** Why. ^hl-q1\n", out)
        assertEquals(body to 0, HighlightContext.mergeInto(body, "b1", listOf(h("q1", "Quote one", about = "Why.")), "off"))
    }

    @Test fun eachQuoteKeepsItsNoteAndTagsAndGetsItsOwnContext() {
        val body = "> ==One.== [↗]()\n\n**Context:** Old one. ^hl-a\n\nNote one. #idea\n\n> ==Two.== [↗]()\n\nNote two.\n\n## Vocabulary\n- word\n"
        val a = h("a", "One.", about = "New one.")
        val b = h("b", "Two.", about = "New two.")
        val (out, n) = HighlightContext.mergeInto(body, "x", listOf(a, b), "text")
        assertEquals(2, n)
        assertEquals(
            "> ==One.== [↗]()\n\nNote one. #idea\n\n**Context:** New one. ^hl-a\n\n> ==Two.== [↗]()\n\nNote two.\n\n**Context:** New two. ^hl-b\n\n## Vocabulary\n- word\n",
            out,
        )
        // From a line to a box: the line goes, the box comes, nothing doubled.
        val (boxed, _) = HighlightContext.mergeInto(out, "x", listOf(a, b), "box")
        assertFalse(boxed.contains("**Context:**"))
        assertEquals(2, Regex("""\[!context]""").findAll(boxed).count())
        assertEquals(boxed, HighlightContext.mergeInto(boxed, "x", listOf(a, b), "box").first)
    }

    @Test fun tidyTakesOffLabelsAndQuotes() {
        assertEquals("He is in the studio.", HighlightContext.tidy("Context: \"He is in the studio.\""))
        assertEquals("A then B.", HighlightContext.tidy("## How these fit together\nA\nthen B."))
    }

    @Test fun labelsAreTakenOut() {
        assertEquals("Henry talks to Dorian here. It matters.", HighlightContext.unlabel("Henry talks to Dorian here (H1). It matters."))
        assertEquals("It echoes another highlight.", HighlightContext.unlabel("It echoes H12."))
        assertEquals("Both. Same idea.", HighlightContext.unlabel("Both (H2, H3). Same idea."))
        assertEquals("H2O is water.", HighlightContext.unlabel("H2O is water."))
    }

    @Test fun aHeadlineIsReadAndHeadsTheContextBox() {
        val reply = """{"highlights":[{"h":"H1","title":"  \"Winston breaks up with Julia.\" ","context":"Winston ends it with Julia in the shop."}]}"""
        val got = HighlightContext.parse(reply, mapOf("H1" to "a"))
        assertEquals("Winston breaks up with Julia", got.getValue("a").headline)
        val x = h("a", "q", about = "Winston ends it.").copy(headline = "Winston breaks up with Julia")
        assertTrue(HighlightContext.markdown(x, listOf(x)).startsWith("> [!context] Winston breaks up with Julia\n> Winston ends it."))
        assertTrue(HighlightContext.markdown(x, listOf(x), "text").startsWith("**Context:** **Winston breaks up with Julia.** Winston ends it."))
        // No headline: the box keeps its old title.
        assertTrue(HighlightContext.markdown(h("a", "q", about = "Y."), emptyList()).startsWith("> [!context] Context\n"))
        // A headline survives the merge as the context it replaces.
        val headed = HighlightContext.markdown(x, listOf(x))
        assertEquals(10, HighlightContext.headline("one two three four five six seven eight nine ten eleven twelve").split(' ').size)
        assertTrue(headed.contains("^hl-"))
    }
}
