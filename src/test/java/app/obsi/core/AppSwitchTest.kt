package app.obsi.core

import app.obsi.core.link.AppLive
import app.obsi.core.link.AppSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Moving between the Obsi apps from the bottom bar: which apps show, where a swipe goes, and the live lines. */
class AppSwitchTest {
    private val tube = ObsiApp.Tube
    private val read = ObsiApp.Read
    private val learn = ObsiApp.Learn
    private val three = setOf(tube, read, learn)

    // ---- which apps show

    @Test fun onlyInstalledAppsShowAndNeverThisOne() {
        assertEquals(listOf(learn), AppSwitch.shown(read, setOf(read, learn)))
        assertEquals(listOf(read, learn), AppSwitch.shown(tube, three))
        assertFalse(tube in AppSwitch.shown(tube, three))
    }

    @Test fun orderIsStableWhateverOrderTheyWereFoundIn() {
        val a = AppSwitch.shown(read, linkedSetOf(learn, tube, read))
        val b = AppSwitch.shown(read, linkedSetOf(tube, read, learn))
        assertEquals(listOf(tube, learn), a)
        assertEquals(a, b)
    }

    @Test fun retiredAppsNeverShowEvenWhenStillOnThePhone() {
        assertEquals(listOf(learn), AppSwitch.shown(read, setOf(read, learn, ObsiApp.Bible)))
        assertFalse(ObsiApp.Bible in AppSwitch.ring(read, setOf(read, learn, ObsiApp.Bible)))
    }

    // ---- alone, nothing changes

    @Test fun aloneThereIsNoSwitcherAndNoSwipe() {
        assertFalse(AppSwitch.enabled(tube, setOf(tube)))
        assertFalse(AppSwitch.enabled(tube, emptySet()))
        assertTrue(AppSwitch.shown(tube, setOf(tube)).isEmpty())
        assertNull(AppSwitch.step(tube, setOf(tube), 1))
        assertNull(AppSwitch.step(tube, setOf(tube), -1))
        // A retired app on the phone does not count as company.
        assertFalse(AppSwitch.enabled(tube, setOf(tube, ObsiApp.Bible)))
    }

    @Test fun oneOtherAppTurnsItOn() {
        assertTrue(AppSwitch.enabled(learn, setOf(learn, read)))
    }

    // ---- next and previous

    @Test fun nextAndPreviousWrapRound() {
        // Order: Tube, Read, Learn.
        assertEquals(read, AppSwitch.step(tube, three, 1))
        assertEquals(learn, AppSwitch.step(read, three, 1))
        assertEquals(tube, AppSwitch.step(learn, three, 1))
        assertEquals(learn, AppSwitch.step(tube, three, -1))
        assertEquals(tube, AppSwitch.step(read, three, -1))
        assertEquals(read, AppSwitch.step(learn, three, -1))
    }

    @Test fun withTwoAppsBothWaysGoToTheOther() {
        val two = setOf(tube, learn)
        assertEquals(learn, AppSwitch.step(tube, two, 1))
        assertEquals(learn, AppSwitch.step(tube, two, -1))
        assertEquals(tube, AppSwitch.step(learn, two, 1))
    }

    @Test fun missingAppsAreSkipped() {
        // Read is not on the phone: Tube's next is Learn.
        assertEquals(learn, AppSwitch.step(tube, setOf(tube, learn), 1))
    }

    @Test fun thisAppCountsEvenWhenNotInTheInstalledSet() {
        assertEquals(learn, AppSwitch.step(read, setOf(learn), 1))
        assertEquals(listOf(read, learn), AppSwitch.ring(read, setOf(learn)))
    }

    @Test fun noDirectionGoesNowhere() {
        assertNull(AppSwitch.step(tube, three, 0))
    }

    @Test fun aBigStepCountsAsOne() {
        assertEquals(read, AppSwitch.step(tube, three, 5))
        assertEquals(learn, AppSwitch.step(tube, three, -9))
    }

    // ---- the swipe

    private val line = 150f

    @Test fun aShortDragDoesNothing() {
        assertEquals(0, AppSwitch.swipe(-149f, 0f, line))
        assertEquals(0, AppSwitch.swipe(149f, 0f, line))
    }

    @Test fun pastTheLineLeftIsNextRightIsBack() {
        assertEquals(1, AppSwitch.swipe(-150f, 0f, line))
        assertEquals(-1, AppSwitch.swipe(150f, 0f, line))
        assertEquals(1, AppSwitch.swipe(-400f, 20f, line))
    }

    @Test fun rightToLeftTurnsTheOtherWay() {
        assertEquals(-1, AppSwitch.swipe(-200f, 0f, line, rtl = true))
        assertEquals(1, AppSwitch.swipe(200f, 0f, line, rtl = true))
    }

    @Test fun aSlantedDragIsNotASwipe() {
        // Twice as far across as down is the least that counts.
        assertEquals(0, AppSwitch.swipe(-200f, 100f, line))
        assertEquals(0, AppSwitch.swipe(-200f, -150f, line))
        assertEquals(1, AppSwitch.swipe(-201f, 100f, line))
    }

    @Test fun noLineMeansNoSwipe() {
        assertEquals(0, AppSwitch.swipe(-500f, 0f, 0f))
    }

    @Test fun theBarTakesOverOnlyPastSlopAndSideways() {
        val slop = 18f
        assertFalse(AppSwitch.takesOver(10f, 0f, slop))
        assertTrue(AppSwitch.takesOver(19f, 0f, slop))
        assertTrue(AppSwitch.takesOver(-19f, 2f, slop))
        // Mostly up: a tab tap that wobbled, or a scroll: left alone.
        assertFalse(AppSwitch.takesOver(19f, 30f, slop))
        assertFalse(AppSwitch.takesOver(0f, 40f, slop))
    }

    @Test fun theBarFollowsAQuarterAndStops() {
        assertEquals(10f, AppSwitch.nudge(40f, 60f), 0.001f)
        assertEquals(-60f, AppSwitch.nudge(-1000f, 60f), 0.001f)
        assertEquals(0f, AppSwitch.nudge(0f, 60f), 0.001f)
    }

    // ---- live lines

    @Test fun playingLine() {
        assertEquals("Playing: Deep Work", AppSwitch.playingText("Deep Work", playing = true, loaded = true))
        assertEquals("Paused: Deep Work", AppSwitch.playingText(" Deep Work ", playing = false, loaded = true))
        assertNull(AppSwitch.playingText("Deep Work", playing = false, loaded = false))
        assertNull(AppSwitch.playingText("Deep Work", playing = false, loaded = true, ended = true))
        assertNull(AppSwitch.playingText("  ", playing = true, loaded = true))
    }

    @Test fun listeningLine() {
        assertEquals("Listening: An article", AppSwitch.listeningText("An article", playing = true, active = true))
        assertEquals("Paused: An article", AppSwitch.listeningText("An article", playing = false, active = true))
        assertNull(AppSwitch.listeningText("An article", playing = true, active = false))
        assertNull(AppSwitch.listeningText("An article", playing = false, active = true, ended = true))
    }

    @Test fun reviewLine() {
        assertEquals("1 to review", AppSwitch.reviewText(1))
        assertEquals("3 to review", AppSwitch.reviewText(3))
        assertNull(AppSwitch.reviewText(0))
        assertNull(AppSwitch.reviewText(-2))
    }

    @Test fun trackingLine() {
        val start = 1_000_000L
        assertEquals("Tracking: School/Math · 25 min", AppSwitch.trackingText("School/Math", start, start + 25 * 60_000L + 59_000L))
        assertEquals("Tracking: Work · 1 h 5 min", AppSwitch.trackingText("Work", start, start + 65 * 60_000L))
        assertEquals("Tracking: Work · 0 min", AppSwitch.trackingText("Work", start, start - 5_000L))
        assertNull(AppSwitch.trackingText(" ", start, start))
    }

    @Test fun linesKeepOneOfEachKindAndAtMostTwo() {
        val lines = listOf(
            AppLive(AppLive.Kind.Playing, "Playing: A"),
            AppLive(AppLive.Kind.Playing, "Playing: B"),
            AppLive(AppLive.Kind.Review, ""),
            AppLive(AppLive.Kind.Review, "3 to review"),
            AppLive(AppLive.Kind.Tracking, "Tracking: X · 1 min"),
        )
        assertEquals(listOf("Playing: A", "3 to review"), AppSwitch.tidy(lines).map { it.text })
    }

    // ---- where a live line goes

    @Test fun aNoteLinkOpensOnlyInItsOwnApp() {
        val watch = "obsitube://watch?v=abc123&t=90"
        assertEquals(AppSwitch.LinkKind.Note, AppSwitch.linkKind(watch, tube))
        // ObsiRead cannot be sent an ObsiTube link: it just opens the app.
        assertEquals(AppSwitch.LinkKind.App, AppSwitch.linkKind(watch, read))
        assertEquals(AppSwitch.LinkKind.Note, AppSwitch.linkKind("obsiread://open?id=x1", read))
        assertEquals(AppSwitch.LinkKind.Note, AppSwitch.linkKind("obsilearn://open?id=l1&t=3", learn))
    }

    @Test fun otherLinkKinds() {
        assertEquals(AppSwitch.LinkKind.App, AppSwitch.linkKind("", tube))
        assertEquals(AppSwitch.LinkKind.Review, AppSwitch.linkKind(AppSwitch.REVIEW, tube))
        assertEquals(AppSwitch.LinkKind.Intent, AppSwitch.linkKind("intent:#Intent;component=app.marginalia/.MainActivity;end", tube))
        assertEquals(AppSwitch.LinkKind.App, AppSwitch.linkKind("https://example.com", tube))
        assertEquals(AppSwitch.LinkKind.App, AppSwitch.linkKind("obsitube://nothing", tube))
    }

    // ---- which side the next app comes in from

    @Test fun nextComesFromTheRightAndBackFromTheLeft() {
        assertTrue(AppSwitch.fromRight(1, rtl = false))
        assertFalse(AppSwitch.fromRight(-1, rtl = false))
        // Right-to-left layouts turn the other way.
        assertFalse(AppSwitch.fromRight(1, rtl = true))
        assertTrue(AppSwitch.fromRight(-1, rtl = true))
    }

    @Test fun aFingerMovingLeftRevealsFromTheRightEdge() {
        val dir = AppSwitch.swipe(-200f, 0f, 100f)
        assertEquals(listOf(800, 0, 200, 2000), AppSwitch.revealFrom(1000, 2000, dir, rtl = false)!!.toList())
        val back = AppSwitch.swipe(200f, 0f, 100f)
        assertEquals(listOf(0, 0, 200, 2000), AppSwitch.revealFrom(1000, 2000, back, rtl = false)!!.toList())
        // RTL: the finger moving right is next, and it still comes in from the side the finger left.
        val rtlNext = AppSwitch.swipe(200f, 0f, 100f, rtl = true)
        assertEquals(listOf(0, 0, 200, 2000), AppSwitch.revealFrom(1000, 2000, rtlNext, rtl = true)!!.toList())
    }

    @Test fun noRevealWithoutDirectionOrSize() {
        assertNull(AppSwitch.revealFrom(1000, 2000, 0, rtl = false))
        assertNull(AppSwitch.revealFrom(0, 2000, 1, rtl = false))
        assertEquals(1, AppSwitch.revealFrom(3, 10, 1, rtl = false)!![2])
    }
}
