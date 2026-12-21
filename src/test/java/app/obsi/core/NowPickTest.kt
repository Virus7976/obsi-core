package app.obsi.core

import app.obsi.core.widget.AppNow
import app.obsi.core.widget.ContinuePick
import app.obsi.core.widget.ContinueRow
import app.obsi.core.widget.ContinueText
import app.obsi.core.widget.NowArtSize
import app.obsi.core.widget.NowHostRule
import app.obsi.core.widget.NowPick
import app.obsi.core.widget.NowPlaying
import app.obsi.core.widget.NowText
import app.obsi.core.widget.WidgetItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared Now playing and Continue widgets: which app hosts them, which state wins, and the words. */
class NowPickTest {
    private val now = 1_000_000_000L

    private fun live(app: ObsiApp, at: Long, playing: Boolean = false, sentAt: Long = now) =
        AppNow(app, AppNow.Kind.Live, title = app.title + " item", playing = playing, at = at, sentAt = sentAt)

    private fun last(app: ObsiApp, at: Long) = AppNow(app, AppNow.Kind.Last, title = app.title + " last", at = at, sentAt = now)

    // ---------------------------------------------------------------- which state wins

    @Test fun nothingAnywhereShowsNothing() {
        assertNull(NowPick.pick(emptyList(), now))
    }

    @Test fun playingBeatsANewerPausedOne() {
        val playing = live(ObsiApp.Read, at = now - 60_000, playing = true)
        val paused = live(ObsiApp.Tube, at = now - 1_000)
        assertEquals(ObsiApp.Read, NowPick.pick(listOf(paused, playing), now)!!.app)
    }

    @Test fun twoPlayingTheNewestWins() {
        val a = live(ObsiApp.Tube, at = now - 5_000, playing = true)
        val b = live(ObsiApp.Learn, at = now - 1_000, playing = true)
        assertEquals(ObsiApp.Learn, NowPick.pick(listOf(a, b), now)!!.app)
    }

    @Test fun nothingPlayingTheNewestWinsPausedOrLast() {
        val paused = live(ObsiApp.Tube, at = now - 10_000)
        val lastOne = last(ObsiApp.Read, at = now - 2_000)
        assertEquals(ObsiApp.Read, NowPick.pick(listOf(paused, lastOne), now)!!.app)
        assertEquals(ObsiApp.Tube, NowPick.pick(listOf(paused, last(ObsiApp.Read, at = now - 20_000)), now)!!.app)
    }

    @Test fun aTieGoesToTheFirstAppInOrder() {
        val a = last(ObsiApp.Learn, at = 5)
        val b = last(ObsiApp.Tube, at = 5)
        assertEquals(ObsiApp.Tube, NowPick.pick(listOf(a, b), now)!!.app)
    }

    @Test fun aPlayingOneGoneSilentCountsAsPaused() {
        val stale = live(ObsiApp.Tube, at = now - 1_000, playing = true, sentAt = now - NowPick.STALE_MS - 1)
        val paused = live(ObsiApp.Read, at = now - 500)
        assertFalse(NowPick.playingNow(stale, now))
        assertEquals(ObsiApp.Read, NowPick.pick(listOf(stale, paused), now)!!.app)
        assertFalse(NowPick.shown(stale, now).playing)
        val fresh = stale.copy(sentAt = now - 1_000)
        assertTrue(NowPick.shown(fresh, now).playing)
    }

    @Test fun theTimeMovesOnOnlyWhilePlaying() {
        val a = AppNow(ObsiApp.Tube, AppNow.Kind.Live, playing = true, positionSec = 10.0, durationSec = 60.0, clockAt = 1_000)
        assertEquals(15.0, NowPick.positionAt(a, 6_000), 0.001)
        assertEquals(60.0, NowPick.positionAt(a, 600_000), 0.001)
        assertEquals(10.0, NowPick.positionAt(a.copy(playing = false), 6_000), 0.001)
        // Read before the phone restarted: no clock, so it stays put.
        assertEquals(10.0, NowPick.positionAt(a.copy(clockAt = 0), 6_000), 0.001)
    }

    @Test fun fromThePlayer() {
        val loaded = NowPlaying(title = "Talk", source = "Someone", playing = true, loaded = true, positionSec = 3.0, durationSec = 9.0, id = "v1")
        val a = NowPick.fromPlayer(ObsiApp.Tube, loaded, sentence = false, canHighlight = true, liveAt = 7, nowMs = now, clock = 42)!!
        assertEquals(AppNow.Kind.Live, a.kind)
        assertEquals("v1", a.id)
        assertEquals(7L, a.at)
        assertEquals(now, a.sentAt)
        assertEquals(42L, a.clockAt)
        val resumable = NowPlaying(title = "Old", resumable = true, positionSec = 190.0, id = "d2")
        val b = NowPick.fromPlayer(ObsiApp.Read, resumable, sentence = true, canHighlight = false, liveAt = 3, nowMs = now, clock = 0)!!
        assertEquals(AppNow.Kind.Last, b.kind)
        assertFalse(b.playing)
        assertNull(NowPick.fromPlayer(ObsiApp.Learn, NowPlaying(), false, false, 0, now, 0))
    }

    @Test fun theChangeKeyLeavesThePlaceOut() {
        val n = NowPlaying(title = "Talk", playing = true, loaded = true, positionSec = 3.0)
        assertEquals(NowPick.changeKey(n), NowPick.changeKey(n.copy(positionSec = 99.0)))
        assertTrue(NowPick.changeKey(n) != NowPick.changeKey(n.copy(playing = false)))
        assertNull(NowPick.changeKey(NowPlaying(resumable = true, title = "Old")))
    }

    // ---------------------------------------------------------------- which app hosts the widget

    @Test fun aPlacedWidgetIsNeverTurnedOff() {
        assertTrue(NowHostRule.keep(ObsiApp.Learn, selfOn = true, selfPlaced = 1, othersOn = listOf(ObsiApp.Tube), laterPlaced = null))
    }

    @Test fun noOtherHostThisOneHosts() {
        assertTrue(NowHostRule.keep(ObsiApp.Learn, selfOn = false, selfPlaced = 0, othersOn = emptyList(), laterPlaced = null))
        assertTrue(NowHostRule.keep(ObsiApp.Read, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Read), laterPlaced = null))
    }

    @Test fun anEarlierHostWins() {
        assertFalse(NowHostRule.keep(ObsiApp.Read, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Tube), laterPlaced = null))
        assertFalse(NowHostRule.keep(ObsiApp.Learn, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Read, ObsiApp.Tube), laterPlaced = null))
    }

    @Test fun aLaterHostStaysWhenThisOneIsOff() {
        // ObsiTube installed after ObsiRead was listed: ObsiRead stays the one.
        assertFalse(NowHostRule.keep(ObsiApp.Tube, selfOn = false, selfPlaced = 0, othersOn = listOf(ObsiApp.Read), laterPlaced = 0))
        assertFalse(NowHostRule.needsLaterPlaced(ObsiApp.Tube, selfOn = false, selfPlaced = 0, othersOn = listOf(ObsiApp.Read)))
    }

    @Test fun twoOnTheEarlierKeepsItUnlessTheLaterHasOnePlaced() {
        assertTrue(NowHostRule.needsLaterPlaced(ObsiApp.Tube, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Read)))
        assertTrue(NowHostRule.keep(ObsiApp.Tube, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Read), laterPlaced = 0))
        assertFalse(NowHostRule.keep(ObsiApp.Tube, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Read), laterPlaced = 2))
        // An older app that cannot say: nothing disappears.
        assertTrue(NowHostRule.keep(ObsiApp.Tube, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Read), laterPlaced = null))
        assertFalse(NowHostRule.needsLaterPlaced(ObsiApp.Read, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Tube)))
    }

    @Test fun itSettlesOnOneHost() {
        // Every app came up with its widget on (an update) and nothing placed: run each app's rule in turn.
        val on = mutableSetOf(ObsiApp.Tube, ObsiApp.Read, ObsiApp.Learn)
        repeat(2) {
            for (me in NowPick.ORDER) {
                val others = on - me
                val later = if (NowHostRule.needsLaterPlaced(me, me in on, 0, others)) 0 else null
                if (NowHostRule.keep(me, me in on, 0, others, later)) on += me else on -= me
            }
        }
        assertEquals(setOf(ObsiApp.Tube), on)
    }

    @Test fun appsThatPlayNothingNeverHost() {
        assertFalse(NowHostRule.keep(ObsiApp.Time, selfOn = true, selfPlaced = 0, othersOn = listOf(ObsiApp.Read), laterPlaced = null))
        assertFalse(NowPick.ORDER.contains(ObsiApp.Time))
    }

    // ---------------------------------------------------------------- the words

    @Test fun nothingYetOpensTheApp() {
        assertEquals("Nothing played yet", NowText.title(null))
        assertEquals("Tap to open", NowText.source(null))
        assertEquals("", NowText.startTime(null, 0.0))
        assertEquals("", NowText.endTime(null))
        assertEquals(-1, NowText.progress(null, 0.0))
        assertNull(NowText.clockFormat(null))
        assertEquals("Open", NowText.playLabel(null))
    }

    @Test fun theSourceSaysWhichApp() {
        val a = AppNow(ObsiApp.Read, AppNow.Kind.Live, title = " ", source = "The Atlantic")
        assertEquals("Untitled", NowText.title(a))
        assertEquals("ObsiRead · The Atlantic", NowText.source(a))
        assertEquals("ObsiTube", NowText.source(a.copy(app = ObsiApp.Tube, source = "")))
        assertEquals("Loading…", NowText.source(a.copy(loading = true)))
        assertEquals("Could not play", NowText.source(a.copy(error = "Could not play", loading = true)))
    }

    @Test fun theTimeTicksWhilePlayingAndIsTextOtherwise() {
        val a = AppNow(ObsiApp.Tube, AppNow.Kind.Live, playing = true, positionSec = 190.0, durationSec = 2520.0)
        // The clock gives the time alone; the length is its own text on the other side of the bar.
        assertEquals("%s", NowText.clockFormat(a))
        assertEquals("%s", NowText.clockFormat(a.copy(durationSec = 0.0)))
        assertNull(NowText.clockFormat(a.copy(playing = false)))
        assertNull(NowText.clockFormat(a.copy(loading = true)))
        assertNull(NowText.clockFormat(a.copy(error = "Could not play")))
        val paused = a.copy(playing = false)
        assertEquals("03:10", NowText.startTime(paused, 190.0))
        assertEquals("42:00", NowText.startTime(paused, 9_000.0))
        assertEquals("00:00", NowText.startTime(paused, -3.0))
        assertEquals("42:00", NowText.endTime(paused))
        assertEquals("", NowText.endTime(paused.copy(durationSec = 0.0)))
        assertEquals("03:10", NowText.startTime(paused.copy(durationSec = 0.0), 190.0))
        assertEquals("", NowText.startTime(paused.copy(durationSec = 0.0), 0.5))
        assertEquals("", NowText.startTime(paused.copy(loading = true), 190.0))
        assertEquals(75, NowText.progress(a, 189.0))
    }

    @Test fun theTimeLooksLikeTheTickingClock() {
        // Android's ticking clock writes "03:10" under an hour, so the time not ticking does too.
        assertEquals("00:00", NowText.clock(0.0))
        assertEquals("00:42", NowText.clock(42.9))
        assertEquals("03:09", NowText.clock(189.0))
        assertEquals("12:05", NowText.clock(725.0))
        assertEquals("1:02:09", NowText.clock(3729.0))
        assertEquals("00:00", NowText.clock(Double.NaN))
    }

    @Test fun thePlayButtonsWord() {
        val a = AppNow(ObsiApp.Tube, AppNow.Kind.Live, playing = true)
        assertEquals("Pause", NowText.playLabel(a))
        assertEquals("Play", NowText.playLabel(a.copy(playing = false)))
        assertEquals("Loading…", NowText.playLabel(a.copy(loading = true)))
        assertEquals("Play", NowText.playLabel(a.copy(kind = AppNow.Kind.Last, playing = false)))
        assertEquals("Loading…", NowText.playLabel(a.copy(kind = AppNow.Kind.Last, playing = false, loading = true)))
        assertEquals("Open", NowText.playLabel(null))
    }

    @Test fun theCoverLetter() {
        val a = AppNow(ObsiApp.Read, AppNow.Kind.Live, title = "  \u201Cthe quiet\u201D")
        assertEquals("T", NowText.artLetter(a))
        assertEquals("4", NowText.artLetter(a.copy(title = "42 ways")))
        // No title: the app's own letter, not the O every Obsi app starts with.
        assertEquals("R", NowText.artLetter(a.copy(title = "")))
        assertEquals("T", NowText.artLetter(a.copy(app = ObsiApp.Tube, title = "")))
        assertEquals("L", NowText.artLetter(a.copy(app = ObsiApp.Learn, title = "…")))
        assertEquals("\u266A", NowText.artLetter(null))
    }

    @Test fun theLastOneSaysWhereYouStopped() {
        val a = AppNow(ObsiApp.Learn, AppNow.Kind.Last, title = "Lesson 3", positionSec = 190.0)
        assertEquals("Stopped at 3:10", NowText.startTime(a, 190.0))
        assertEquals("", NowText.endTime(a))
        assertEquals("", NowText.startTime(a.copy(positionSec = 0.0), 0.0))
        assertEquals(-1, NowText.progress(a, 190.0))
        // Its length known: the bar shows where you stopped, with the time and the length either side.
        val known = a.copy(durationSec = 380.0)
        assertEquals(500, NowText.progress(known, 190.0))
        assertEquals("03:10", NowText.startTime(known, 190.0))
        assertEquals("06:20", NowText.endTime(known))
        assertNull(NowText.clockFormat(a))
    }

    @Test fun layoutBySizeBeforeAndroid12() {
        assertEquals(3, NowText.size(0, 0))
        assertEquals(3, NowText.size(300, 180))
        assertEquals(3, NowText.size(300, NowText.TALL_HEIGHT_DP))
        assertEquals(1, NowText.size(300, 80))
        // A short 4x2 widget (about 110dp tall) gets the card without the time row.
        assertEquals(2, NowText.size(300, 110))
        assertEquals(2, NowText.size(300, NowText.TALL_HEIGHT_DP - 1))
        assertEquals(0, NowText.size(150, 80))
        assertEquals(0, NowText.size(150, 200))
    }

    // ---------------------------------------------------------------- the cover

    @Test fun theCoverIsTheMiddleSquareAndSmall() {
        // A 16:9 thumbnail: its middle square.
        assertEquals(listOf(70, 0, 180), NowArtSize.square(320, 180).toList())
        assertEquals(listOf(0, 50, 200), NowArtSize.square(200, 300).toList())
        assertEquals(listOf(0, 0, 0), NowArtSize.square(0, 0).toList())
        assertEquals(160, NowArtSize.side(320, 180))
        assertEquals(90, NowArtSize.side(90, 400))
        assertEquals(0, NowArtSize.side(0, 300))
        // 12dp corners on a 56dp cover, at any size.
        assertEquals(12f, NowArtSize.radius(56), 0.001f)
        assertEquals(160f * 12f / 56f, NowArtSize.radius(160), 0.001f)
        // Far under what one call between apps may carry (about 1 MB), even as raw pixels.
        assertTrue(NowArtSize.MAX_PX * NowArtSize.MAX_PX * 4 < 500_000)
    }

    @Test fun youtubeCoversHaveNoBlackBars() {
        assertEquals("https://i.ytimg.com/vi/abc/mqdefault.jpg", NowArtSize.address("https://i.ytimg.com/vi/abc/hqdefault.jpg"))
        assertEquals("https://i.ytimg.com/vi/abc/mqdefault.jpg", NowArtSize.address("https://i.ytimg.com/vi/abc/maxresdefault.jpg"))
        assertEquals("https://example.com/hqdefault.jpg", NowArtSize.address("https://example.com/hqdefault.jpg"))
        assertEquals("file:///data/cover.png", NowArtSize.address("file:///data/cover.png"))
    }

    @Test fun onlyLoadableCoverAddresses() {
        assertTrue(NowArtSize.usable("https://image.tmdb.org/t/p/w185/a.jpg"))
        assertTrue(NowArtSize.usable("file:///data/user/0/app/cache/listen-art/cover.png"))
        assertTrue(NowArtSize.usable("content://media/1"))
        assertFalse(NowArtSize.usable("hub:course/1"))
        assertFalse(NowArtSize.usable(""))
        assertFalse(NowArtSize.usable(null))
    }

    // ---------------------------------------------------------------- Continue

    private fun item(id: String, at: Long, sub: String = "") = WidgetItem(id, "Title $id", null, sub, at)

    @Test fun continueMergesEveryAppNewestFirst() {
        val rows = ContinuePick.merge(
            mapOf(
                ObsiApp.Tube to listOf(item("v1", 30), item("v2", 10)),
                ObsiApp.Read to listOf(item("a1", 40)),
                ObsiApp.Learn to listOf(item("l1", 20)),
            ),
            3,
        )
        assertEquals(listOf("a1", "v1", "l1"), rows.map { it.item.id })
        assertEquals(listOf(ObsiApp.Read, ObsiApp.Tube, ObsiApp.Learn), rows.map { it.app })
    }

    @Test fun continueWithNoTimesKeepsEachAppsOrderThenAppOrder() {
        val rows = ContinuePick.merge(
            mapOf(
                ObsiApp.Learn to listOf(item("l1", 0), item("l2", 0)),
                ObsiApp.Tube to listOf(item("v1", 0)),
            ),
            5,
        )
        assertEquals(listOf("v1", "l1", "l2"), rows.map { it.item.id })
    }

    @Test fun continueShowsAnItemOnceAndAtMostN() {
        val rows = ContinuePick.merge(mapOf(ObsiApp.Read to listOf(item("a", 5), item("a", 4), item("b", 3))), 1)
        assertEquals(1, rows.size)
        assertEquals(listOf("a", "b"), ContinuePick.merge(mapOf(ObsiApp.Read to listOf(item("a", 5), item("a", 4), item("b", 3))), 3).map { it.item.id })
        // The same id in two apps is two things.
        assertEquals(2, ContinuePick.merge(mapOf(ObsiApp.Read to listOf(item("x", 1)), ObsiApp.Tube to listOf(item("x", 1))), 3).size)
        assertTrue(ContinuePick.merge(emptyMap(), 3).isEmpty())
    }

    @Test fun continueLineNamesTheApp() {
        assertEquals("ObsiRead · 40% · 12 min left", ContinuePick.line(ContinueRow(ObsiApp.Read, item("a", 1, "40% · 12 min left"))))
        assertEquals("ObsiLearn", ContinuePick.line(ContinueRow(ObsiApp.Learn, item("l", 1))))
    }

    @Test fun continueRowsCarryWhenTheyWereLastOpened() {
        assertEquals(77L, ContinueText.timed("v", "T", 10.0, 100.0, lastAt = 77).at)
        assertEquals(88L, ContinueText.read("a", "T", 10, 100, "Book", 88).at)
        assertEquals(0L, ContinueText.timed("v", "T", 10.0, 100.0).at)
    }

    @Test fun continueRowsFitTheHeight() {
        assertEquals(2, ContinueText.rows(0))
        assertEquals(1, ContinueText.rows(100))
        assertEquals(2, ContinueText.rows(140))
        assertEquals(3, ContinueText.rows(200))
        assertEquals(3, ContinueText.rows(500))
    }
}
