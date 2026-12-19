package app.obsi.core

import app.obsi.core.speech.ListenFollow
import app.obsi.core.speech.PlaceGate
import app.obsi.core.speech.WordTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Read aloud does no work nobody sees: the word is followed only when watched, and the place is told rarely. */
class ListenPowerTest {
    @Test fun wordIsFollowedOnlyWhenPlayingWatchedAndScreenOn() {
        assertTrue(ListenFollow.shouldTick(playing = true, watchers = 1, screenOn = true))
        assertTrue(ListenFollow.shouldTick(playing = true, watchers = 3, screenOn = true))
        assertFalse(ListenFollow.shouldTick(playing = true, watchers = 0, screenOn = true))
        assertFalse(ListenFollow.shouldTick(playing = true, watchers = 1, screenOn = false))
        assertFalse(ListenFollow.shouldTick(playing = false, watchers = 1, screenOn = true))
        assertFalse(ListenFollow.shouldTick(playing = false, watchers = 0, screenOn = false))
    }

    private val ws = listOf(WordTime(0.0, 0, 3), WordTime(0.4, 4, 8), WordTime(1.0, 9, 12))

    @Test fun nextCheckWaitsForTheNextWord() {
        // At 0.1 s the next word starts at 0.4 s: about 300 ms, plus a few so it is surely there.
        assertEquals(305L, ListenFollow.nextCheckMs(ws, 0.1, 1f))
        // Twice as fast: half the wait.
        assertEquals(155L, ListenFollow.nextCheckMs(ws, 0.1, 2f))
    }

    @Test fun nextCheckStaysInBounds() {
        // Far away: never more than MAX_MS, so a seek or a speed change is seen soon.
        assertEquals(ListenFollow.MAX_MS, ListenFollow.nextCheckMs(ws, 0.4, 0.5f))
        // Just before the next word: never a busy loop.
        assertEquals(ListenFollow.MIN_MS, ListenFollow.nextCheckMs(ws, 0.399, 1f))
        // After the last word: the slow check until the next sentence.
        assertEquals(ListenFollow.MAX_MS, ListenFollow.nextCheckMs(ws, 2.0, 1f))
        // Times not known yet: the short fixed beat.
        assertEquals(ListenFollow.POLL_MS, ListenFollow.nextCheckMs(null, 0.0, 1f))
        assertEquals(ListenFollow.POLL_MS, ListenFollow.nextCheckMs(emptyList(), 0.0, 1f))
    }

    @Test fun networkLockOnlyForStreamedVoices() {
        assertTrue(ListenFollow.streams(online = true, saved = false))
        assertFalse(ListenFollow.streams(online = true, saved = true))
        assertFalse(ListenFollow.streams(online = false, saved = false))
        assertFalse(ListenFollow.streams(online = false, saved = true))
    }

    private class Clock(var now: Long = 1_000_000L) : () -> Long { override fun invoke() = now }

    @Test fun firstPlaceIsToldAtOnce() {
        val g = PlaceGate(clock = Clock())
        g.moved("a", 10)
        assertEquals("a" to 10, g.onLine())
        // Nothing new: nothing to tell.
        assertNull(g.onLine())
        assertNull(g.flush())
    }

    @Test fun placeIsToldAtMostEachThirtySeconds() {
        val c = Clock()
        val g = PlaceGate(clock = c)
        g.moved("a", 10); assertEquals("a" to 10, g.onLine())
        c.now += 5_000; g.moved("a", 20); assertNull(g.onLine())
        c.now += 10_000; g.moved("a", 30); assertNull(g.onLine())
        c.now += 14_999; assertNull(g.onLine())
        // 30 s after the last: the latest paragraph, not the ones passed on the way.
        c.now += 1; assertEquals("a" to 30, g.onLine())
    }

    @Test fun placeIsOnlyToldAtANewParagraph() {
        val c = Clock()
        val g = PlaceGate(clock = c)
        g.moved("a", 10); g.onLine()
        // Many sentences later, still the same paragraph: nothing to tell.
        c.now += 120_000
        assertNull(g.onLine())
        assertNull(g.flush())
    }

    @Test fun pauseAndStopTellThePlaceAtOnce() {
        val c = Clock()
        val g = PlaceGate(clock = c)
        g.moved("a", 10); g.onLine()
        c.now += 2_000; g.moved("a", 20)
        assertNull(g.onLine())
        assertEquals("a" to 20, g.flush())
        // Told once only.
        assertNull(g.flush())
        assertNull(g.onLine())
    }

    @Test fun samePlaceIsNeverToldTwice() {
        val c = Clock()
        val g = PlaceGate(clock = c)
        g.moved("a", 10); g.onLine()
        c.now += 60_000
        // A seek back into the paragraph already told.
        g.moved("a", 10)
        assertNull(g.onLine())
        assertNull(g.flush())
    }

    @Test fun anotherDocumentIsANewPlace() {
        val c = Clock()
        val g = PlaceGate(clock = c)
        g.moved("a", 10); g.onLine()
        c.now += 1_000; g.moved("b", 10)
        assertNull(g.onLine())
        assertEquals("b" to 10, g.flush())
    }
}
