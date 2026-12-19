package app.obsi.core

import app.obsi.core.data.Cue
import app.obsi.core.movie.MediaNow
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieMarker
import app.obsi.core.movie.MovieSync
import app.obsi.core.movie.Movies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieSyncTest {
    private val lines = listOf(
        "Where were you last night?",
        "I was at the harbour, fixing the boat.",
        "Don't lie to me, Thomas.",
        "The lighthouse keeper saw you leave at midnight.",
        "Fine. I went to see my brother.",
        "Your brother has been dead for eleven years.",
        "Then who answered the door?",
        "We need to call the police right now.",
        "Nobody calls anyone until the storm passes.",
        "Get the lantern and follow me.",
    )

    /** The lines above, one every 4 seconds from [from], each 2.5 seconds long, then filler to fill out a film. */
    private fun film(from: Double = 600.0): List<Cue> {
        val filler = (0 until 200).map { Cue(it * 3.0, 2.0, "Filler line number $it about nothing much") }
        val ours = lines.mapIndexed { i, t -> Cue(from + i * 4.0, 2.5, t) }
        val after = (0 until 200).map { Cue(from + 60 + it * 3.0, 2.0, "Later words $it go here") }
        return (filler + ours + after).sortedBy { it.start }
    }

    private fun indexOfLine(cues: List<Cue>, text: String) = cues.indexOfFirst { it.text == text }

    // ---------- finding what was heard ----------

    @Test fun noisyHeardWordsFindTheirLines() {
        val cues = film()
        // A phone in a room: words run together, one is misheard ("harbor", "lighthouse keepers"), others are dropped.
        val heard = "was at the harbor fixing the boat don't lie to me thomas the lighthouse keepers saw you leave at midnight"
        val hit = MovieSync.bestLines(heard, cues, nearSec = 640.0)
        assertNotNull(hit)
        assertEquals(indexOfLine(cues, "I was at the harbour, fixing the boat."), hit!!.first)
        assertEquals(indexOfLine(cues, "The lighthouse keeper saw you leave at midnight."), hit.last)
        assertTrue(hit.sure)
    }

    @Test fun farFromWhereTheMovieShouldBeTheWholeFilmIsSearched() {
        val cues = film()
        val hit = MovieSync.bestLines("your brother has been dead for eleven years then who answered the door", cues, nearSec = 4000.0)
        assertNotNull(hit)
        assertEquals(indexOfLine(cues, "Your brother has been dead for eleven years."), hit!!.first)
    }

    @Test fun wordsThatAreNotInTheFilmMoveNothing() {
        assertNull(MovieSync.bestLines("the quarterly revenue forecast looks strong this spring", film(), nearSec = 600.0))
        assertNull(MovieSync.bestLines("uh yeah", film()))
    }

    @Test fun oneLetterWrongStillMatchesButShortWordsMustBeExact() {
        assertTrue(MovieSync.same("harbor", "harbour"))
        assertTrue(MovieSync.same("keepers", "keeper"))
        assertTrue(MovieSync.same("lantern", "lanturn"))
        assertFalse(MovieSync.same("cat", "cut"))
        assertFalse(MovieSync.same("police", "palace"))
    }

    // ---------- when the heard lines were said ----------

    @Test fun theSpeechPictureLinesTheHeardLinesUpToATenthOfASecond() {
        val cues = film()
        val hit = MovieSync.Hit(indexOfLine(cues, lines[1]), indexOfLine(cues, lines[3]), 10.0, true)
        // The clip began at subtitle time 603.4: speech exactly where the subtitle lines are.
        val begin = 603.4
        val frames = (MovieSync.CLIP_SEC / MovieSync.FRAME).toInt()
        val speech = BooleanArray(frames) { f ->
            val t = begin + (f + 0.5) * MovieSync.FRAME
            cues.any { t >= it.start && t < it.start + it.dur }
        }
        assertEquals(begin, MovieSync.clipStart(speech, cues, hit), 0.1)
    }

    @Test fun noClearSpeechPutsTheLinesInTheMiddleOfTheClip() {
        val cues = film()
        val hit = MovieSync.Hit(indexOfLine(cues, lines[1]), indexOfLine(cues, lines[2]), 8.0, true)
        val flat = BooleanArray((MovieSync.CLIP_SEC / MovieSync.FRAME).toInt())
        val a = cues[hit.first].start
        val b = cues[hit.last].start + cues[hit.last].dur
        assertEquals((a + b) / 2 - MovieSync.CLIP_SEC / 2.0, MovieSync.clipStart(flat, cues, hit), 0.001)
    }

    @Test fun piecesWithTheirOwnTimesGiveTheMiddleGuess() {
        val cues = film()
        val hit = MovieSync.Hit(indexOfLine(cues, lines[1]), indexOfLine(cues, lines[3]), 10.0, true)
        // Lines start at 604, 608, 612. Heard 0.6 s, 4.6 s and 8.6 s into the clip: the clip began at 603.4.
        val pieces = listOf(0.6 to "I was at the harbour fixing", 4.6 to "Don't lie to me Thomas", 8.6 to "The lighthouse keeper saw you")
        assertEquals(603.4, MovieSync.clipStartTimed(pieces, cues, hit)!!, 0.001)
        assertNull(MovieSync.clipStartTimed(listOf(-1.0 to "I was at the harbour"), cues, hit))
    }

    @Test fun speechStandsOutOfQuietAndHum() {
        val rate = 16_000
        val pcm = ShortArray(rate * 4)
        // A low hum all along, and a loud voice-like tone from 1.0 to 2.0 seconds.
        for (i in pcm.indices) {
            val t = i.toDouble() / rate
            val hum = 300 * Math.sin(2 * Math.PI * 50 * t)
            val voice = if (t in 1.0..2.0) 6000 * Math.sin(2 * Math.PI * 700 * t) else 0.0
            pcm[i] = (hum + voice).toInt().toShort()
        }
        val f = MovieSync.speechFrames(pcm, rate)
        assertEquals(40, f.size)
        assertFalse(f[5])
        assertTrue(f[15])
        assertFalse(f[30])
        assertTrue(MovieSync.speechFrames(ShortArray(rate * 2), rate).none { it })
    }

    // ---------- moving the words ----------

    /** A phone movie whose clock reads [sec] seconds at wall time 1,000,000 + sec * 1000. */
    private fun phone() = Movie(id = "p", title = "Tide", startedAt = 0, mode = Movies.PHONE, clockBase = 0.0, clockSince = 1_000_000L, clockKnown = true)
    private fun at(movieSec: Double) = 1_000_000L + Math.round(movieSec * 1000)

    @Test fun oneSyncSetsTheOffsetTwoFarApartFindTheFrameRate() {
        // Subtitles made for 23.976 frames a second, the film plays at 25: movie = sub * 25/23.976 + 3.
        val r = 25 / 23.976
        fun movie(sub: Double) = sub * r + 3.0
        var m = MovieSync.apply(phone(), 100.0, at(movie(100.0)), MovieSync.HEARD, at(movie(100.0)))
        assertEquals(1.0, m.subRate, 1e-9)
        assertEquals(movie(100.0) - 100.0, m.shiftSec, 0.01)
        assertEquals(100.0, m.syncSub, 1e-9)

        m = MovieSync.apply(m, 1000.0, at(movie(1000.0)), MovieSync.HEARD, at(movie(1000.0)))
        assertEquals(r, m.subRate, 1e-9)
        assertEquals(3.0, m.shiftSec, 0.02)
        // Lines far later now land right too.
        assertEquals(movie(5000.0), 5000.0 * m.subRate + m.shiftSec, 0.05)
    }

    @Test fun twoSyncsCloseTogetherOnlyMoveTheOffset() {
        var m = MovieSync.apply(phone(), 100.0, at(105.0), MovieSync.HEARD, at(105.0))
        m = MovieSync.apply(m, 200.0, at(306.0), MovieSync.HEARD, at(306.0))
        assertEquals(1.0, m.subRate, 1e-9)
        assertEquals(106.0, m.shiftSec, 0.01)
    }

    @Test fun aJumpIsNotAFrameRateAndStartsOverFromThere() {
        var m = MovieSync.apply(phone(), 100.0, at(105.0), MovieSync.HEARD, at(105.0))
        // Ten minutes on in the subtitles, but the movie is 200 seconds further: someone skipped.
        m = MovieSync.apply(m, 700.0, at(905.0), MovieSync.HEARD, at(905.0))
        assertEquals(1.0, m.subRate, 1e-9)
        assertEquals(205.0, m.shiftSec, 0.01)
        assertEquals(700.0, m.syncSub, 1e-9)
    }

    @Test fun aTinyChangeLeavesTheWordsWhereTheyAre() {
        var m = MovieSync.apply(phone(), 100.0, at(105.0), MovieSync.HEARD, at(105.0))
        m = MovieSync.apply(m, 150.0, at(155.08), MovieSync.HEARD, at(156.0))
        assertEquals(5.0, m.shiftSec, 1e-9)
        assertEquals(at(156.0), m.syncedAt)
    }

    @Test fun aListeningClockNotSetYetGoesToTheLineHeard() {
        val tv = Movie(id = "t", title = "Tide", startedAt = 0, mode = Movies.LISTEN, clockBase = 0.0, clockSince = 1_000L, clockKnown = false, subs = "x")
        // Subtitle 1200 was said at wall 61,000; it is now 64,000.
        val m = MovieSync.apply(tv, 1200.0, 61_000L, MovieSync.HEARD, 64_000L)
        assertTrue(m.clockKnown)
        assertEquals(1203.0, MovieClock.now(m, 64_000L), 0.001)
        assertEquals(0.0, m.shiftSec, 1e-9)
        assertFalse(MovieSync.usesEars(m))
        assertTrue(MovieSync.usesEars(tv))
    }

    @Test fun tappingTheLineYouJustHeardMakesItNow() {
        // A TV clock at 600 s, running since wall 0. At wall 10 s you tap the line that starts at 700 s.
        val tv = Movie(id = "t", title = "Tide", startedAt = 0, mode = Movies.CLOCK, clockBase = 600.0, clockSince = 1L, clockKnown = true)
        val m = MovieSync.tapped(tv, 700.0, 10_001L)
        // It began a moment before the tap: at movie time 609.
        assertEquals(609.0 - 700.0, m.shiftSec, 0.01)
        assertEquals(MovieSync.TAP, m.syncHow)
        // The clock itself is not moved: the words are.
        assertEquals(610.0, MovieClock.now(m, 10_001L), 0.01)

        // Subtitles running at another speed: the tapped line as shown is turned back into file time.
        val fast = phone().copy(subRate = 25 / 23.976)
        val f = MovieSync.tapped(fast, 1042.71, at(1001.0))
        assertEquals(1000.0, (1042.71 + f.shiftSec), 0.01)
    }

    @Test fun nudgesSayWhichWayInPlainWords() {
        var m = MovieSync.apply(phone(), 100.0, at(105.0), MovieSync.HEARD, at(105.0))
        assertEquals("", MovieSync.movedWords(m))
        m = MovieSync.nudge(m, MovieSync.STEP)
        m = MovieSync.nudge(m, MovieSync.STEP)
        m = MovieSync.nudge(m, MovieSync.STEP)
        assertEquals("Words moved 1.5 s later", MovieSync.movedWords(m))
        assertEquals(105.0 + 1.5, m.syncMovie, 1e-9)
        m = MovieSync.nudge(m, -2.0)
        assertEquals("Words moved 0.5 s earlier", MovieSync.movedWords(m))
        val never = Movie(id = "n", title = "Tide", startedAt = 0, shiftSec = 2.0)
        assertEquals("Words moved 2 s later", MovieSync.movedWords(never))
    }

    @Test fun theSyncLineSaysWhereTheWordsComeFrom() {
        val p = phone().copy(playerName = "Netflix")
        assertEquals("In sync with Netflix", MovieSync.status(p, playerPlace = true, nowMs = 0))
        assertEquals("Not synced. Tap a line you just heard.", MovieSync.status(p, playerPlace = false, nowMs = 0))
        val heard = Movie(id = "t", title = "Tide", startedAt = 0, mode = Movies.LISTEN, syncHow = MovieSync.HEARD, syncedAt = 1_000L)
        assertEquals("Synced by listening 2 min ago", MovieSync.status(heard, false, 1_000L + 2 * 60_000L + 5_000L))
        assertEquals("Synced by listening just now", MovieSync.status(heard, false, 20_000L))
        assertEquals("Synced by a tap 1 h ago", MovieSync.status(heard.copy(syncHow = MovieSync.TAP), false, 1_000L + 61 * 60_000L))
    }

    @Test fun checksSpreadOutOnceSyncHolds() {
        assertEquals(3 * 60_000L, MovieSync.nextCheckMs(1, 0))
        assertEquals(8 * 60_000L, MovieSync.nextCheckMs(2, 0))
        assertEquals(15 * 60_000L, MovieSync.nextCheckMs(5, 0))
        assertEquals(60_000L, MovieSync.nextCheckMs(0, 1))
        assertEquals(5 * 60_000L, MovieSync.nextCheckMs(0, 4))
    }

    @Test fun onlyRealFrameRateMixUpsAreTaken() {
        assertEquals(25 / 23.976, MovieSync.snapRate(1.0425, 900.0)!!, 1e-9)
        assertEquals(23.976 / 25, MovieSync.snapRate(0.9592, 900.0)!!, 1e-9)
        assertEquals(1.0, MovieSync.snapRate(1.0008, 900.0)!!, 1e-9)
        assertNull(MovieSync.snapRate(1.2, 900.0))
    }

    // ---------- a player on this phone ----------

    @Test fun aPlayingSessionMovesOnFromItsLastPlaceAtItsSpeed() {
        assertEquals(65.0, MediaNow.placeAt(60_000L, 10_000L, 1f, true, 15_000L), 1e-9)
        assertEquals(70.0, MediaNow.placeAt(60_000L, 10_000L, 2f, true, 15_000L), 1e-9)
        // Paused: where it said, however long ago.
        assertEquals(60.0, MediaNow.placeAt(60_000L, 10_000L, 1f, false, 99_000L), 1e-9)
        // No time told, or a speed of 0 while playing: no guessing beyond what it said or a normal pace.
        assertEquals(60.0, MediaNow.placeAt(60_000L, 0L, 1f, true, 99_000L), 1e-9)
        assertEquals(61.0, MediaNow.placeAt(60_000L, 10_000L, 0f, true, 11_000L), 1e-9)
    }

    @Test fun theNotificationWakesOnlyWhenALineStartsOrEnds() {
        val cues = listOf(Cue(10.0, 2.0, "One"), Cue(20.0, 3.0, "Two"), Cue(40.0, 2.0, "Three"))
        // Before anything: the first line's start.
        assertEquals(10.0, MovieMarker.nextChange(cues, 0.0, 0.0), 1e-9)
        // Inside line one (10-12): the end of the late window at 11.2.
        assertEquals(0.7, MovieMarker.nextChange(cues, 10.5, 0.0), 1e-9)
        // In the gap after line two (ends 23): its +1 s at 24, then the 5 s gap end at 28.
        assertEquals(0.5, MovieMarker.nextChange(cues, 23.5, 0.0), 1e-9)
        assertEquals(3.5, MovieMarker.nextChange(cues, 24.5, 0.0), 1e-9)
        // A long silence waits for the next line, but never more than 30 s.
        assertEquals(10.0, MovieMarker.nextChange(cues, 30.0, 0.0), 1e-9)
        assertEquals(30.0, MovieMarker.nextChange(cues, 100.0, 0.0), 1e-9)
        // The words moved 5 s later move every change with them.
        assertEquals(15.0, MovieMarker.nextChange(cues, 0.0, 5.0), 1e-9)
    }
}
