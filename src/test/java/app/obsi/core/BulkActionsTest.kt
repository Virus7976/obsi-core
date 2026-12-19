package app.obsi.core

import app.obsi.core.lock.PrivateMark
import app.obsi.core.lock.PrivateRules
import app.obsi.core.ui.BulkActions
import app.obsi.core.ui.BulkRules
import app.obsi.core.ui.BulkSlot
import app.obsi.core.ui.BulkWords
import app.obsi.core.ui.QueueWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The many-picked bar: what it offers, where each action goes, and what its notice says. */
class BulkActionsTest {
    private val noop: () -> Unit = {}

    // ---- where each action goes

    @Test fun atMostThreeIconsOnTopAndOnlyDoneQueueMove() {
        val (top, menu) = BulkRules.layout(BulkSlot.entries)
        assertEquals(listOf(BulkSlot.DONE, BulkSlot.QUEUE, BulkSlot.MOVE), top)
        assertTrue(top.size <= BulkRules.MAX_TOP)
        // Everything else is in ⋮, in the single menu's order, with Remove last.
        assertEquals(BulkSlot.entries - top.toSet(), menu)
        assertEquals(BulkSlot.REMOVE, menu.last())
    }

    @Test fun anythingElseNeverGoesOnTopEvenWhenTheTopIsEmpty() {
        val (top, menu) = BulkRules.layout(listOf(BulkSlot.PRIVATE, BulkSlot.PIN, BulkSlot.REMOVE))
        assertTrue(top.isEmpty())
        assertEquals(listOf(BulkSlot.PIN, BulkSlot.PRIVATE, BulkSlot.REMOVE), menu)
    }

    @Test fun aMissingTopActionLeavesItsPlaceEmpty() {
        val (top, _) = BulkRules.layout(listOf(BulkSlot.MOVE, BulkSlot.DONE, BulkSlot.EXPORT))
        assertEquals(listOf(BulkSlot.DONE, BulkSlot.MOVE), top)
    }

    @Test fun onlyTheActionsAnAppFillsAreOffered() {
        val b = BulkActions(done = noop, makePrivate = noop, selectAll = noop)
        assertEquals(setOf(BulkSlot.DONE, BulkSlot.PRIVATE, BulkSlot.SELECT_ALL), b.slots())
        // Queue needs Add to queue; Play next alone is not a Queue icon.
        assertFalse(BulkSlot.QUEUE in BulkActions(playNext = noop).slots())
    }

    @Test fun theBarListsTopIconsFirstThenTheMenu() {
        val b = BulkActions(remove = noop, makePrivate = noop, move = noop, done = noop, addToQueue = noop, playNext = noop, pin = noop)
        val list = b.toSelectActions()
        assertEquals(listOf("Mark as done", QueueWords.add, "Move to a folder"), list.filter { it.main }.map { it.label })
        assertEquals(listOf("Pin to the top", "Make private", "Remove"), list.filter { !it.main }.map { it.label })
        // The Queue icon unrolls Play next and Add to queue.
        assertNotNull(list.first { it.label == QueueWords.add }.playNext)
    }

    @Test fun aPickBarKeepsItsOwnQueueButCountsIt() {
        val (top, more) = BulkActions(done = noop, move = noop, tag = noop).forPickBar()
        assertEquals(listOf("Mark as done", "Move to a folder"), top.map { it.label })
        assertEquals(listOf("Add a tag"), more.map { it.label })
        assertNull(top.firstOrNull { it.label == QueueWords.add })
    }

    // ---- what is worth offering for what is picked

    @Test fun pinAndUnpinShowOnlyWhenSomeoneNeedsThem() {
        val pinned = mapOf("a" to true, "b" to false)
        assertTrue(BulkRules.offerOn(pinned.keys) { pinned.getValue(it) })
        assertTrue(BulkRules.offerOff(pinned.keys) { pinned.getValue(it) })
        val allPinned = listOf("a")
        assertFalse(BulkRules.offerOn(allPinned) { true })
        assertFalse(BulkRules.offerOff(listOf("b")) { false })
    }

    @Test fun undoPutsBackOnlyWhatChanged() {
        val private = setOf("a", "c")
        assertEquals(listOf("b", "d"), BulkRules.changing(listOf("a", "b", "c", "d"), wantOn = true) { it in private })
        assertEquals(listOf("a", "c"), BulkRules.changing(listOf("a", "b", "c", "d"), wantOn = false) { it in private })
    }

    @Test fun playNextKeepsThePickedOrder() {
        assertEquals(listOf("c", "a", "b"), BulkRules.inPickedOrder(listOf("c", "a", "c", "b")))
    }

    // ---- the notice

    @Test fun oneItemReadsLikeTheSingleMenuAndManyGiveTheCount() {
        assertEquals("Made private", BulkWords.madePrivate(1))
        assertEquals("10 made private", BulkWords.madePrivate(10))
        assertEquals("3 tagged #work", BulkWords.tagged(3, "work"))
        assertEquals("Category set to Learning", BulkWords.category(1, "Learning"))
        assertEquals("4 with no category", BulkWords.category(4, ""))
        assertEquals("2 not private any more", BulkWords.madeNotPrivate(2))
    }

    // ---- many made private at once

    @Test fun manyMarksAreSetInOneGo() {
        val start = listOf(PrivateMark("article", "a", on = true, at = 5))
        val after = PrivateRules.setMany(start, "article", listOf("a", "b", "b", "c"), on = true, now = 10)
        assertEquals(setOf("article:a", "article:b", "article:c"), PrivateRules.hiddenKeys(after))
        // "a" was private already: it is not changed.
        assertEquals(5L, after.first { it.id == "a" }.at)
        val back = PrivateRules.setMany(after, "article", listOf("b", "c"), on = false, now = 11)
        assertEquals(setOf("article:a"), PrivateRules.hiddenKeys(back))
    }
}
