package app.obsi.core

import app.obsi.core.data.ListFinish
import app.obsi.core.data.Playlist
import app.obsi.core.data.PlaylistTree
import app.obsi.core.data.Usual
import app.obsi.core.widget.ShortcutText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinishAndPickTest {
    private val done = setOf("a1", "a2", "b1", "c1", "c2")
    private val lists = listOf(
        ListFinish.Part("a", "Alpha", listOf("a1", "a2")),
        ListFinish.Part("b", "Bravo", listOf("b3", "b4")),
        ListFinish.Part("c", "Charlie", listOf("c1", "c2", "c3")),
    )

    @Test fun aListWithSomethingLeftOffersNothing() {
        assertNull(ListFinish.offer(lists, "b", { it in done }))
        assertNull(ListFinish.offer(lists, "nope", { it in done }))
        assertTrue(!ListFinish.finished(emptyList()) { true })
    }

    @Test fun aStartedListComesBeforeAnUntouchedOne() {
        // Bravo is next in order but untouched; Charlie is started, so it is offered.
        assertEquals(ListFinish.Offer.Next("c", "Charlie", 1), ListFinish.offer(lists, "a", { it in done }))
    }

    @Test fun theNextGoesRoundToTheStart() {
        val two = listOf(ListFinish.Part("x", "X", listOf("1")), ListFinish.Part("y", "Y", listOf("2")))
        assertEquals(ListFinish.Offer.Next("x", "X", 1), ListFinish.offer(two, "y", { it == "2" }))
    }

    @Test fun withNothingElseWaitingItOffersToPutItAway() {
        val all = { _: String -> true }
        assertEquals(ListFinish.Offer.Archive, ListFinish.offer(lists, "a", all))
        assertNull(ListFinish.offer(lists, "a", all, canArchive = false))
        assertEquals("Archive this list", ListFinish.label(ListFinish.Offer.Archive))
        assertEquals("Hide this course", ListFinish.label(ListFinish.Offer.Archive, "Hide this course"))
        assertEquals("Next: Charlie", ListFinish.label(ListFinish.Offer.Next("c", "Charlie", 1)))
        assertEquals("All 3 done · 2 left in the next", ListFinish.detail(ListFinish.Offer.Next("c", "Charlie", 2), 3))
    }

    @Test fun archiveMakesTheFolderOnceAndMovesTheList() {
        val start = listOf(Playlist("p1", "One"), Playlist("p2", "Two"))
        val once = PlaylistTree.archive(start, "p1", "f1")
        assertEquals("f1", once.first { it.id == "p1" }.parent)
        assertEquals(ListFinish.ARCHIVE, PlaylistTree.archivedIn(once, "p1")?.title)
        val twice = PlaylistTree.archive(once, "p2", "f2")
        assertEquals(1, twice.count { it.folder })
        assertEquals("f1", twice.first { it.id == "p2" }.parent)
        // A folder is never put away, and a missing list changes nothing.
        assertEquals(twice, PlaylistTree.archive(twice, "f1", "f3"))
        assertEquals(start, PlaylistTree.archive(start, "zz", "f9"))
        assertNull(PlaylistTree.archivedIn(start, "p1"))
    }

    @Test fun theOnlyChoiceIsTheGuess() {
        assertEquals("solo", Usual.pick(null, emptyMap(), listOf("solo")))
        assertNull(Usual.pick(null, emptyMap(), listOf("a", "b")))
        assertEquals("b", Usual.pick("gone", mapOf("b" to 2, "a" to 1), listOf("a", "b")))
        assertEquals("a", Usual.pick("a", mapOf("b" to 9), listOf("a", "b")))
        assertNull(Usual.pick("a", emptyMap(), emptyList()))
    }

    @Test fun continueSaysWhatATapDoes() {
        assertEquals("Read Deep Work", ShortcutText.continueLong(" Deep  Work ", "Read"))
        assertEquals("Watch", ShortcutText.continueLong("  ", "Watch"))
        val long = ShortcutText.continueLong("Attention and the art of deep focused work", "Continue")
        assertEquals(ShortcutText.LONG_MAX, long.length)
        assertTrue(long.startsWith("Continue Attention"))
        assertEquals("Deep Work", ShortcutText.continueLong("Deep Work"))
    }
}
