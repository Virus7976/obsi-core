package app.obsi.core

import app.obsi.core.widget.NowPlaying
import app.obsi.core.widget.PlayerWidgetText
import app.obsi.core.widget.WidgetStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerWidgetTextTest {
    @Test fun timeReadsLikeAPlayer() {
        assertEquals("0:00", PlayerWidgetText.time(0.0))
        assertEquals("0:42", PlayerWidgetText.time(42.9))
        assertEquals("12:05", PlayerWidgetText.time(725.0))
        assertEquals("1:02:09", PlayerWidgetText.time(3729.0))
        assertEquals("0:00", PlayerWidgetText.time(-5.0))
        assertEquals("0:00", PlayerWidgetText.time(Double.NaN))
    }

    @Test fun nothingPlayedYetAsksToPick() {
        val n = NowPlaying()
        assertTrue(n.empty)
        assertEquals("Nothing played yet", PlayerWidgetText.title(n))
        assertEquals(PlayerWidgetText.PICK, PlayerWidgetText.source(n))
        assertEquals("", PlayerWidgetText.timeLine(n))
        assertEquals(0, PlayerWidgetText.progress(n))
    }

    @Test fun theLastOneShowsWhereYouStopped() {
        val n = NowPlaying(title = "Talk", source = "Someone", resumable = true, positionSec = 190.0)
        assertFalse(n.empty)
        assertEquals("Talk", PlayerWidgetText.title(n))
        assertEquals("Someone", PlayerWidgetText.source(n))
        assertEquals("Stopped at 3:10", PlayerWidgetText.timeLine(n))
        assertEquals("Play", PlayerWidgetText.playLabel(n))
        assertEquals("", PlayerWidgetText.timeLine(n.copy(positionSec = 0.0)))
    }

    @Test fun playingShowsTimeProgressAndPause() {
        val n = NowPlaying(title = "Talk", source = "Someone", playing = true, loaded = true, positionSec = 190.0, durationSec = 2520.0)
        assertEquals("3:10 / 42:00", PlayerWidgetText.timeLine(n))
        assertEquals(75, PlayerWidgetText.progress(n))
        assertEquals("Pause", PlayerWidgetText.playLabel(n))
        // Past the end (a stale duration) never shows more than the whole.
        assertEquals("42:00 / 42:00", PlayerWidgetText.timeLine(n.copy(positionSec = 3000.0)))
        assertEquals(1000, PlayerWidgetText.progress(n.copy(positionSec = 3000.0)))
        // No length known yet: just the time.
        assertEquals("3:10", PlayerWidgetText.timeLine(n.copy(durationSec = 0.0)))
    }

    @Test fun loadingAndErrorsTakeTheSourceLine() {
        val n = NowPlaying(title = "Talk", source = "Someone", loaded = true)
        assertEquals("Loading…", PlayerWidgetText.source(n.copy(loading = true)))
        assertEquals("Could not play", PlayerWidgetText.source(n.copy(error = "Could not play", loading = true)))
        assertEquals("Untitled", PlayerWidgetText.title(n.copy(title = "  ")))
    }

    @Test fun stepsSayWhatTheyDo() {
        assertEquals("Back 10 seconds", PlayerWidgetText.backLabel(WidgetStep.TEN_SECONDS))
        assertEquals("Forward 10 seconds", PlayerWidgetText.forwardLabel(WidgetStep.TEN_SECONDS))
        assertEquals("Back a sentence", PlayerWidgetText.backLabel(WidgetStep.SENTENCE))
        assertEquals("Next sentence", PlayerWidgetText.forwardLabel(WidgetStep.SENTENCE))
    }

    @Test fun smallLayoutBelowFourByTwo() {
        assertTrue(PlayerWidgetText.small(110, 40))
        assertTrue(PlayerWidgetText.small(300, 60))
        assertFalse(PlayerWidgetText.small(250, 110))
        // Android did not say the size: the full layout.
        assertFalse(PlayerWidgetText.small(0, 0))
    }
}
