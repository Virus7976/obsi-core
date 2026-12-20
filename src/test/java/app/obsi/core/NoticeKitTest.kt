package app.obsi.core

import app.obsi.core.notify.NoticeIds
import app.obsi.core.notify.NoticeRules
import app.obsi.core.widget.AppShortcuts
import app.obsi.core.widget.ShortcutText
import app.obsi.core.widget.WidgetColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The notification kit, the app icon's menu and the widget colours: the parts with no Android in them. */
class NoticeKitTest {
    // ---------- progress words ----------

    @Test fun countReadsLikeASentence() {
        assertEquals("3 of 10", NoticeRules.count(3, 10))
        assertEquals("0 of 10", NoticeRules.count(-2, 10))
        assertEquals("10 of 10", NoticeRules.count(14, 10))
        assertEquals("", NoticeRules.count(3, 0))
    }

    @Test fun chipIsAShortPercent() {
        assertEquals("0%", NoticeRules.chip(0, 40))
        assertEquals("42%", NoticeRules.chip(42, 100))
        assertEquals("100%", NoticeRules.chip(50, 40))
        assertEquals("", NoticeRules.chip(5, 0))
        // Big totals (kilobytes of a download) do not overflow.
        assertEquals("50%", NoticeRules.chip(1_000_000_000, 2_000_000_000))
        assertTrue(NoticeRules.chip(99, 100).length <= NoticeRules.CHIP_MAX)
    }

    // ---------- how often progress posts ----------

    @Test fun theFirstAndLastPostAlwaysGoThrough() {
        assertTrue(NoticeRules.shouldPost(5, 10, nowMs = 1000, lastMs = null))
        assertTrue(NoticeRules.shouldPost(10, 10, nowMs = 1000, lastMs = 999))
        assertTrue(NoticeRules.shouldPost(0, 10, nowMs = 1000, lastMs = 999))
        // A bar that only moves (no total) is not held back.
        assertTrue(NoticeRules.shouldPost(0, 0, nowMs = 1000, lastMs = 999))
    }

    @Test fun progressInTheMiddleWaitsItsTurn() {
        assertFalse(NoticeRules.shouldPost(5, 10, nowMs = 1000, lastMs = 900))
        assertTrue(NoticeRules.shouldPost(5, 10, nowMs = 1000, lastMs = 1000 - NoticeRules.MIN_GAP_MS))
    }

    // ---------- Live Updates ----------

    @Test fun liveUpdatesOnlyOnAndroid16ForOngoingWorkYouWaitOn() {
        assertTrue(NoticeRules.promotable(36, ongoing = true, title = "Downloading", wanted = true))
        assertFalse(NoticeRules.promotable(35, ongoing = true, title = "Downloading", wanted = true))
        assertFalse(NoticeRules.promotable(36, ongoing = false, title = "Done", wanted = true))
        assertFalse(NoticeRules.promotable(36, ongoing = true, title = " ", wanted = true))
        assertFalse(NoticeRules.promotable(36, ongoing = true, title = "Linking", wanted = false))
    }

    @Test fun liveUpdateKeysAreAndroidsOwn() {
        // Notification.EXTRA_REQUEST_PROMOTED_ONGOING and EXTRA_SHORT_CRITICAL_TEXT in Android 16.
        assertEquals("android.requestPromotedOngoing", NoticeRules.EXTRA_PROMOTE)
        assertEquals("android.shortCriticalText", NoticeRules.EXTRA_CHIP)
    }

    // ---------- taps and slots ----------

    @Test fun eachItemHasItsOwnStableRequestCode() {
        val a = NoticeRules.requestCode(NoticeRules.CODE_ITEM, "video-a@")
        assertEquals(a, NoticeRules.requestCode(NoticeRules.CODE_ITEM, "video-a@"))
        assertNotEquals(a, NoticeRules.requestCode(NoticeRules.CODE_ITEM, "video-b@"))
        // Inside its own block, so an item tap never takes a link tap's extras.
        assertTrue(a in NoticeRules.CODE_ITEM until NoticeRules.CODE_LINK)
        val l = NoticeRules.requestCode(NoticeRules.CODE_LINK, "obsiread://open?id=1")
        assertTrue(l in NoticeRules.CODE_LINK until NoticeRules.CODE_LINK + 0x10000)
        assertTrue(NoticeRules.CODE_APP < NoticeRules.CODE_ITEM)
    }

    @Test fun noTwoNotificationsShareASlot() {
        val ids = listOf(
            NoticeIds.WORK, NoticeIds.REVIEW, NoticeIds.LEARN_WORK, NoticeIds.SAVE_ASK,
            NoticeIds.AUDIO_SAVE, NoticeIds.MOVIE, NoticeIds.MOVIE_ASK, NoticeIds.MOVIE_RATE,
            NoticeIds.DONE, NoticeIds.MARKED, NoticeIds.SYNC,
        )
        assertEquals(ids.size, ids.toSet().size)
        // The review nudge left the movie notification's slot.
        assertNotEquals(NoticeIds.MOVIE, NoticeIds.REVIEW)
        // ObsiTime has 7500 to 7599 to itself.
        assertTrue(ids.none { it in 7500..7599 })
    }

    @Test fun doneNoticesLeaveBeforeTheReviewNudgeDoes() {
        assertTrue(NoticeRules.DONE_TIMEOUT_MS in 1 until NoticeRules.REVIEW_TIMEOUT_MS)
        assertTrue(NoticeRules.REVIEW_TIMEOUT_MS < 24 * 60 * 60_000L)
    }

    @Test fun reviewNudgeCountsCards() {
        assertEquals("1 card to review", ReviewText.title(1))
        assertEquals("3 cards to review", ReviewText.title(3))
    }

    // ---------- the app icon's menu ----------

    @Test fun continueShowsTheTitleCutToFit() {
        assertEquals("Deep Work", ShortcutText.continueLong("  Deep   Work "))
        assertEquals(ShortcutText.CONTINUE, ShortcutText.continueLong("   "))
        val long = ShortcutText.continueLong("Attention and the art of deep focused work")
        assertEquals(ShortcutText.LONG_MAX, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test fun menuOrderIsContinueAddReviewSearchLookUp() {
        val order = listOf(AppShortcuts.LOOKUP, AppShortcuts.SEARCH, AppShortcuts.CONTINUE, AppShortcuts.REVIEW, AppShortcuts.ADD)
            .sortedBy { ShortcutText.rank(it) }
        assertEquals(listOf(AppShortcuts.CONTINUE, AppShortcuts.ADD, AppShortcuts.REVIEW, AppShortcuts.SEARCH, AppShortcuts.LOOKUP), order)
    }

    @Test fun menuLabelsAreShort() {
        for (l in listOf(ShortcutText.CONTINUE, ShortcutText.ADD, ShortcutText.REVIEW, ShortcutText.SEARCH, ShortcutText.LOOKUP)) assertTrue(l, l.length <= 15)
        for (l in listOf(ShortcutText.ADD_LONG, ShortcutText.REVIEW_LONG, ShortcutText.SEARCH_LONG)) assertTrue(l, l.length <= ShortcutText.LONG_MAX)
    }

    // ---------- widget colours ----------

    @Test fun mixGoesFromOneColourToTheOther() {
        val black = 0xFF000000.toInt()
        val white = 0xFFFFFFFF.toInt()
        assertEquals(black, WidgetColors.mix(black, white, 0f))
        assertEquals(white, WidgetColors.mix(black, white, 1f))
        assertEquals(0xFF808080.toInt(), WidgetColors.mix(black, white, 0.5f))
        // Out of range is held to the ends, and the result is always opaque.
        assertEquals(white, WidgetColors.mix(black, white, 3f))
        assertEquals(0xFF, WidgetColors.mix(0x00000000, 0x00FFFFFF, 0.5f) ushr 24)
    }

    @Test fun widgetColoursComeFromTheTheme() {
        val bg = 0xFF1B1A1F.toInt()
        val text = 0xFFE4E1EC.toInt()
        val accent = 0xFFA88BFA.toInt()
        val c = WidgetColors.of(bg, text, accent, dark = true)
        assertEquals(bg, c.surface)
        assertEquals(text, c.text)
        assertEquals(accent, c.accent)
        // Muted text sits between the text and the card; the pill is a soft accent on the card.
        assertTrue(WidgetColors.luminance(c.muted) < WidgetColors.luminance(text))
        assertTrue(WidgetColors.luminance(c.muted) > WidgetColors.luminance(bg))
        assertTrue(WidgetColors.luminance(c.pill) > WidgetColors.luminance(bg))
        assertTrue(WidgetColors.luminance(c.pill) < WidgetColors.luminance(accent))
    }

    @Test fun textOnTheAccentStaysReadable() {
        // A light accent (lime, lemon) gets dark text; a deep one gets white.
        assertEquals(0xFF1A1512.toInt(), WidgetColors.of(0xFF000000.toInt(), -1, 0xFFFFD84D.toInt(), true).onAccent)
        assertEquals(0xFFFFFFFF.toInt(), WidgetColors.of(-1, 0xFF000000.toInt(), 0xFF7F5AF0.toInt(), false).onAccent)
    }

    @Test fun seeThroughThemeColoursComeOutSolid() {
        val c = WidgetColors.of(0x001B1A1F, 0x00E4E1EC, 0x00A88BFA, dark = true)
        for (v in listOf(c.surface, c.text, c.accent, c.muted, c.pill, c.rule)) assertEquals(0xFF, v ushr 24)
    }
}
