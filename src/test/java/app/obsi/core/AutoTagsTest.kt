package app.obsi.core

import app.obsi.core.ai.AutoTags
import app.obsi.core.ai.AutoTags.Item
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoTagsTest {
    private val items = listOf(
        Item("old", "Stoicism and habits", emptyList(), added = 100),
        Item("tagged", "Already done", listOf("ethics"), added = 300),
        Item("secret", "My diary", emptyList(), added = 400, private = true),
        Item("waiting", "A link with no internet", emptyList(), added = 500, waiting = true),
        Item("blank", "  ", emptyList(), added = 600),
        Item("new", "Abortion and rights", emptyList(), added = 700),
        Item("unknown", "Saved long ago", emptyList(), added = 0),
    )

    @Test fun backlogIsUntaggedNotPrivateNotTriedNewestFirst() {
        val ids = AutoTags.backlog(items, tried = emptySet()).map { it.id }
        assertEquals(listOf("new", "old", "unknown"), ids)
    }

    @Test fun privateIsNeverAsked() {
        assertFalse(AutoTags.backlog(items, emptySet()).any { it.private })
        assertFalse(AutoTags.fresh(items, since = 1, asked = emptySet()).any { it.private })
        assertFalse(AutoTags.untagged(items).any { it.id == "secret" })
        assertFalse(AutoTags.askable(Item("p", "Title", emptyList(), private = true)))
    }

    @Test fun anItemWithTagsIsNeverTouched() {
        assertFalse(AutoTags.untagged(items).any { it.tags.isNotEmpty() })
        assertFalse(AutoTags.askable(Item("t", "Title", listOf("x"))))
    }

    @Test fun triedOnesAreNotAskedAgain() {
        val ids = AutoTags.backlog(items, tried = setOf("new", "old")).map { it.id }
        assertEquals(listOf("unknown"), ids)
        // Settings' "Tag untagged items now" counts them all again.
        assertEquals(setOf("old", "new", "unknown"), AutoTags.untagged(items).map { it.id }.toSet())
    }

    @Test fun withAutoOffOnlyItemsSavedSinceAreAsked() {
        assertEquals(listOf("new"), AutoTags.fresh(items, since = 650, asked = emptySet()).map { it.id })
        assertTrue("asked once", AutoTags.fresh(items, since = 650, asked = setOf("new")).isEmpty())
        // An unknown save time counts as before; no start time yet means nothing is new.
        assertFalse(AutoTags.fresh(items, since = 50, asked = emptySet()).any { it.id == "unknown" })
        assertTrue(AutoTags.fresh(items, since = 0, asked = emptySet()).isEmpty())
    }

    @Test fun dailyCapHoldsOnlyTheBackground() {
        assertTrue(AutoTags.underCap(0, byYou = false))
        assertTrue(AutoTags.underCap(AutoTags.PER_DAY - 1, byYou = false))
        assertFalse(AutoTags.underCap(AutoTags.PER_DAY, byYou = false))
        assertTrue("asked by you", AutoTags.underCap(AutoTags.PER_DAY * 5, byYou = true))
        assertEquals(AutoTags.day(0), AutoTags.day(86_399_999))
        assertEquals(AutoTags.day(0) + 1, AutoTags.day(86_400_000))
    }

    @Test fun paceIsGentle() {
        assertTrue("at most 6 a minute", AutoTags.GAP_MS >= 10_000)
        assertTrue(AutoTags.MAX_FAILS >= 1)
    }

    @Test fun progressShowsOnlyForARealBackfill() {
        assertFalse(AutoTags.Progress(0, 1).worthShowing)
        assertFalse(AutoTags.Progress(1, 2).worthShowing)
        assertTrue(AutoTags.Progress(0, 52).worthShowing)
        assertEquals("Tagging your articles: 12 of 52", AutoTags.progressLine(AutoTags.Progress(12, 52), "articles"))
    }

    @Test fun resultLines() {
        assertEquals("Tagged 12 articles.", AutoTags.resultLine(12, "articles", ""))
        assertEquals("Tagged 1 article.", AutoTags.resultLine(1, "articles", ""))
        assertEquals("No new tags fitted.", AutoTags.resultLine(0, "videos", ""))
        assertEquals(
            "Tagged 3 lessons. Stopped: No internet. The rest are tried next time you open the app.",
            AutoTags.resultLine(3, "lessons", "No internet."),
        )
        assertTrue(AutoTags.resultLine(0, "videos", "Key used up.").startsWith("Stopped: Key used up."))
    }
}
