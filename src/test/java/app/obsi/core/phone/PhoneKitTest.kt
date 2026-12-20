package app.obsi.core.phone

import app.obsi.core.notify.NoticeKit
import app.obsi.core.notify.NoticeRules
import app.obsi.core.notify.ShareText
import app.obsi.core.time.NextPaths
import app.obsi.core.widget.AppShortcuts
import app.obsi.core.widget.ShortcutText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

/** The shared phone kit: time-of-day ranking, the use log, shortcut trust, button and title rules. No Android. */
class PhoneKitTest {
    private val utc = ZoneOffset.UTC
    private fun ms(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0) = LocalDateTime.of(y, mo, d, h, mi).toInstant(utc).toEpochMilli()

    // ---------- TimeOfDayRank ----------

    @Test fun clockDistanceGoesTheShortWayRound() {
        assertEquals(0, TimeOfDayRank.clockDistance(600, 600))
        assertEquals(30, TimeOfDayRank.clockDistance(23 * 60 + 45, 15))
        assertEquals(720, TimeOfDayRank.clockDistance(0, 720))
    }

    @Test fun nextPathsKeepsTheSameWeights() {
        for (follows in listOf(false, true)) for (same in listOf(false, true)) for (age in listOf(0, 3, 30)) {
            assertEquals(TimeOfDayRank.vote(540, 600, same, age, follows), NextPaths.vote(540, 600, same, age, follows), 1e-9)
        }
        assertEquals(TimeOfDayRank.clockDistance(10, 1430), NextPaths.clockDistance(10, 1430))
    }

    @Test fun nearInTimeBeatsMoreOftenAtOtherHours() {
        val uses = listOf(
            TimeOfDayRank.Use("book", 1, 8 * 60, false),
            TimeOfDayRank.Use("book", 2, 8 * 60 + 10, false),
            TimeOfDayRank.Use("course", 1, 21 * 60, false),
            TimeOfDayRank.Use("course", 2, 21 * 60, false),
            TimeOfDayRank.Use("course", 3, 21 * 60, false),
        )
        assertEquals("book", TimeOfDayRank.rank(uses, 8 * 60 + 20).first())
        assertEquals("course", TimeOfDayRank.rank(uses, 21 * 60 + 5).first())
    }

    @Test fun futureUsesAndExcludedKeysNeverCount() {
        val uses = listOf(
            TimeOfDayRank.Use("later", 0, 900, false),
            TimeOfDayRank.Use("tomorrow", -1, 500, false),
            TimeOfDayRank.Use("gone", 1, 500, false),
            TimeOfDayRank.Use("kept", 1, 100, false),
        )
        assertEquals(listOf("kept"), TimeOfDayRank.rank(uses, 600, exclude = setOf("gone")))
    }

    @Test fun tiesGoToTheOneUsedLast() {
        // Both half an hour from noon, a day ago: the same weight, and b came later in the day.
        val uses = listOf(TimeOfDayRank.Use("a", 1, 690, false), TimeOfDayRank.Use("b", 1, 750, false))
        assertEquals(listOf("b", "a"), TimeOfDayRank.rank(uses, 720))
        // The very same use twice: the first seen stays first.
        val same = listOf(TimeOfDayRank.Use("x", 1, 600, false), TimeOfDayRank.Use("y", 1, 600, false))
        assertEquals(listOf("x", "y"), TimeOfDayRank.rank(same, 720))
    }

    @Test fun rankAtReadsWallTime() {
        val now = ms(2026, 12, 19, 8, 30)
        val uses = listOf("item:a" to ms(2026, 12, 18, 8, 0), "item:b" to ms(2026, 12, 18, 20, 0), "item:b" to ms(2026, 12, 17, 20, 0))
        assertEquals("item:a", TimeOfDayRank.rankAt(uses, now, zone = utc).first())
        assertEquals("item:b", TimeOfDayRank.rankAt(uses, ms(2026, 12, 19, 20, 30), zone = utc).first())
    }

    @Test fun usualMinuteNeedsAFewUses() {
        val now = ms(2026, 12, 19, 12)
        val two = listOf("review" to ms(2026, 12, 18, 7, 10), "review" to ms(2026, 12, 17, 7, 5))
        assertNull(TimeOfDayRank.usualMinute(two, "review", now, zone = utc))
        val three = two + ("review" to ms(2026, 12, 16, 7, 20)) + ("other" to ms(2026, 12, 16, 22))
        assertEquals(7 * 60, TimeOfDayRank.usualMinute(three, "review", now, zone = utc))
        assertTrue(TimeOfDayRank.near(7 * 60 + 50, 7 * 60))
        assertFalse(TimeOfDayRank.near(9 * 60, 7 * 60))
        assertTrue(TimeOfDayRank.near(15, 23 * 60 + 30))
    }

    // ---------- the use log ----------

    @Test fun oneSittingIsOneUse() {
        val a = ShortcutRank.add(emptyList(), "item:x", 1_000L)
        assertSame(a, ShortcutRank.add(a, "item:x", 1_000L + ShortcutRank.SITTING_MS - 1))
        assertEquals(2, ShortcutRank.add(a, "item:x", 1_000L + ShortcutRank.SITTING_MS).size)
        assertEquals(2, ShortcutRank.add(a, "item:y", 2_000L).size)
    }

    @Test fun theLogKeepsTheNewest() {
        var all = emptyList<Pair<String, Long>>()
        for (i in 0 until ShortcutRank.KEEP + 20) all = ShortcutRank.add(all, "k$i", i.toLong())
        assertEquals(ShortcutRank.KEEP, all.size)
        assertEquals("k${ShortcutRank.KEEP + 19}", all.last().first)
    }

    @Test fun badKeysAreNotWritten() {
        assertTrue(ShortcutRank.add(emptyList(), "a\tb", 1).isEmpty())
        assertTrue(ShortcutRank.add(emptyList(), " ", 1).isEmpty())
    }

    @Test fun theLogReadsBackWhatItWrote() {
        val all = listOf("item:a b" to 5L, "review" to 9L)
        assertEquals(all, ShortcutRank.decode(ShortcutRank.encode(all)))
        assertEquals(listOf("ok" to 1L), ShortcutRank.decode("broken\nok\t1\nno\tnumber"))
    }

    @Test fun continueOrderPutsTheHourFirstAndAddsNothing() {
        val now = ms(2026, 12, 19, 8, 15)
        val uses = listOf(ShortcutRank.item("book") to ms(2026, 12, 18, 8, 0), ShortcutRank.item("article") to ms(2026, 12, 18, 21, 0), ShortcutRank.item("old") to ms(2026, 12, 1, 8, 0))
        // The app lists the article first (opened last), but the book is the morning read.
        assertEquals(listOf("book", "article", "new"), ShortcutRank.order(listOf("article", "book", "new"), uses, now, utc))
        assertEquals(listOf("a"), ShortcutRank.order(listOf("a"), uses, now, utc))
        assertEquals(listOf("x", "y"), ShortcutRank.order(listOf("x", "y"), emptyList(), now, utc))
    }

    // ---------- trust ----------

    @Test fun onlyThisPhonesTokenMatches() {
        assertTrue(ShortcutTrust.matches("abc", "abc"))
        assertFalse(ShortcutTrust.matches("abd", "abc"))
        assertFalse(ShortcutTrust.matches("", ""))
        assertFalse(ShortcutTrust.matches(null, "abc"))
        assertTrue(ShortcutTrust.allowed(ours = true, othersAllowed = false))
        assertFalse(ShortcutTrust.allowed(ours = false, othersAllowed = false))
        assertTrue(ShortcutTrust.allowed(ours = false, othersAllowed = true))
    }

    // ---------- buttons, titles, shares ----------

    @Test fun neverMoreThanThreeButtons() {
        assertEquals(2, NoticeRules.fit(1, 2))
        assertEquals(2, NoticeRules.fit(1, 5))
        assertEquals(0, NoticeRules.fit(3, 2))
        assertEquals(0, NoticeRules.fit(4, 2))
        assertEquals(1, NoticeRules.fit(0, 1))
        assertEquals(3, NoticeRules.fit(0, 9))
        assertEquals(3, NoticeKit.MAX_BUTTONS)
    }

    @Test fun privateItemsAreNeverNamed() {
        assertEquals("Lesson done", NoticeRules.itemTitle("Secret lesson", private = true, fallback = "Lesson done"))
        assertEquals("Lesson done", NoticeRules.itemTitle("   ", private = false, fallback = "Lesson done"))
        assertEquals("Deep Work", NoticeRules.itemTitle("  Deep \n Work ", private = false, fallback = "x"))
        val long = NoticeRules.itemTitle("a".repeat(100), false, "x", max = 20)
        assertEquals(20, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test fun buttonLabelsFit() {
        assertEquals("Next lesson", NoticeRules.buttonLabel("Next lesson"))
        assertEquals(14, NoticeRules.buttonLabel("Play the next one in the queue").length)
    }

    @Test fun aShareKeepsItsParagraphs() {
        assertEquals("https://a.b/c", ShareText.of(null, "  https://a.b/c "))
        assertEquals("Title\nhttps://a.b", ShareText.of("Title", "https://a.b"))
        assertEquals("Title https://a.b", ShareText.of("Title", "Title https://a.b"))
        assertEquals("one\n\ntwo", ShareText.of(null, "one\r\n\r\n\r\n\r\ntwo"))
        assertEquals("", ShareText.of(" ", null))
        assertEquals(ShareText.MAX, ShareText.of(null, "x".repeat(5000)).length)
    }

    // ---------- the app icon's Review ----------

    @Test fun reviewWaitsInWords() {
        assertEquals(ShortcutText.REVIEW_LONG, ShortcutText.reviewLong(0))
        assertEquals("1 card waiting", ShortcutText.reviewLong(1))
        assertEquals("12 cards waiting", ShortcutText.reviewLong(12))
        assertTrue(ShortcutText.reviewLong(999).length <= ShortcutText.LONG_MAX)
    }

    @Test fun reviewGoesFirstOnlyAtItsHourWithCards() {
        assertTrue(ShortcutText.reviewFirst(5, 7 * 60 + 30, 7 * 60))
        assertFalse(ShortcutText.reviewFirst(0, 7 * 60 + 30, 7 * 60))
        assertFalse(ShortcutText.reviewFirst(5, 12 * 60, 7 * 60))
        assertFalse(ShortcutText.reviewFirst(5, 7 * 60, null))
        val first = listOf(AppShortcuts.CONTINUE, AppShortcuts.ADD, AppShortcuts.REVIEW, AppShortcuts.SEARCH).sortedBy { ShortcutText.rank(it, reviewFirst = true) }
        assertEquals(listOf(AppShortcuts.REVIEW, AppShortcuts.CONTINUE, AppShortcuts.ADD, AppShortcuts.SEARCH), first)
    }
}
