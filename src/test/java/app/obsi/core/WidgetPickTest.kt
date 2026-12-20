package app.obsi.core

import app.obsi.core.widget.NowPlaying
import app.obsi.core.widget.PlayerWidgetText
import app.obsi.core.widget.WidgetPick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetPickTest {
    @Test fun noMovieMeansTheVideoPlayer() {
        assertFalse(WidgetPick.movieFirst(movieOn = false, moviePlaying = false, videoPlaying = false, videoLoaded = false))
    }

    @Test fun aPlayingMovieBeatsAnOldVideo() {
        // The bug: the widget kept "Stopped at 56:30" of a video while a movie played.
        assertTrue(WidgetPick.movieFirst(movieOn = true, moviePlaying = true, videoPlaying = false, videoLoaded = false))
        assertTrue(WidgetPick.movieFirst(movieOn = true, moviePlaying = true, videoPlaying = false, videoLoaded = true))
    }

    @Test fun aPausedMovieStaysUnlessAVideoIsLoaded() {
        assertTrue(WidgetPick.movieFirst(movieOn = true, moviePlaying = false, videoPlaying = false, videoLoaded = false))
        assertFalse(WidgetPick.movieFirst(movieOn = true, moviePlaying = false, videoPlaying = false, videoLoaded = true))
    }

    @Test fun aVideoPlayingOnThePhoneWins() {
        assertFalse(WidgetPick.movieFirst(movieOn = true, moviePlaying = true, videoPlaying = true, videoLoaded = true))
        assertFalse(WidgetPick.movieFirst(movieOn = true, moviePlaying = false, videoPlaying = true, videoLoaded = true))
    }

    @Test fun theMovieSaysWhereItPlays() {
        assertEquals("Movie · Web Video Caster", WidgetPick.movieSource(" Web Video Caster ", "phone"))
        assertEquals("Movie · listening", WidgetPick.movieSource("", "listen"))
        assertEquals("Movie · on the clock", WidgetPick.movieSource("", "clock"))
        assertEquals("Movie", WidgetPick.movieSource("", "phone"))
    }

    @Test fun aJumpBackStopsAtTheStart() {
        assertEquals(0.0, WidgetPick.jump(4.0, -10.0), 0.0)
        assertEquals(70.0, WidgetPick.jump(60.0, 10.0), 0.0)
    }

    @Test fun aMovieShowsItsTimeLikeAVideo() {
        val n = NowPlaying(title = "2001: A Space Odyssey (1968)", source = "Movie · Web Video Caster", playing = true, loaded = true,
            positionSec = 3930.0, durationSec = 8340.0, canSkip = false)
        assertEquals("1:05:30 / 2:19:00", PlayerWidgetText.timeLine(n))
        assertEquals("Pause", PlayerWidgetText.playLabel(n))
        assertFalse(n.empty)
    }
}
