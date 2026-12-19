package app.obsi.core

import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.MusicCues
import app.obsi.core.data.TranscriptDoc
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.LiveFollow
import app.obsi.core.movie.LiveWords
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.ReelTitle
import app.obsi.core.movie.Viewing
import app.obsi.core.movie.ViewingEdit
import app.obsi.core.movie.WatchRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieLiveTest {
    // ---------- song lyrics in subtitles ----------

    @Test fun aSpokenLineAndASongInOneCueComeApart() {
        val p = MusicCues.pieces("'Cause that's the job. ♪ I was made for lovin' you, baby ♪")
        assertEquals(listOf(MusicCues.Piece("'Cause that's the job.", false), MusicCues.Piece("I was made for lovin' you, baby", true)), p)
    }

    @Test fun songMarksOnOneSideOnly() {
        assertEquals(listOf(MusicCues.Piece("I was made for lovin' you", true)), MusicCues.pieces("♪ I was made for lovin' you"))
        assertEquals(listOf(MusicCues.Piece("you were made for lovin' me", true)), MusicCues.pieces("you were made for lovin' me ♪"))
        assertEquals(listOf(MusicCues.Piece("Hey.", false), MusicCues.Piece("la la", true)), MusicCues.pieces("Hey. ♪ la la"))
    }

    @Test fun hashLyricsDashesAndBareNotes() {
        assertEquals(listOf(MusicCues.Piece("Born to be wild", true)), MusicCues.pieces("# Born to be wild #"))
        assertEquals(listOf(MusicCues.Piece("Run!", false), MusicCues.Piece("Na na na", true)), MusicCues.pieces("- Run!\n- ♪ Na na na ♪"))
        assertTrue(MusicCues.pieces("♪♪").isEmpty())
        assertEquals(listOf(MusicCues.Piece("#1 fan", false)), MusicCues.pieces("#1 fan"))
    }

    @Test fun splitKeepsTimeInOrderAndInsideTheCue() {
        val cue = Cue(10.0, 4.0, "That's the job. ♪ I was made for lovin' you ♪")
        val out = MusicCues.split(listOf(Cue(5.0, 2.0, "Hi."), cue))
        assertEquals(3, out.size)
        assertEquals(Cue(5.0, 2.0, "Hi."), out[0].cue); assertFalse(out[0].music)
        assertFalse(out[1].music); assertTrue(out[2].music)
        assertEquals(10.0, out[1].cue.start, 1e-9)
        assertTrue(out[2].cue.start > 10.0 && out[2].cue.start < 14.0)
        assertEquals(14.0, out[2].cue.start + out[2].cue.dur, 1e-6)
    }

    @Test fun songsGetTheirOwnParagraphOneLinePerCue() {
        val cues = listOf(
            Cue(1.0, 2.0, "'Cause that's the job."),
            Cue(3.0, 2.0, "♪ I was made for lovin' you, baby ♪"),
            Cue(5.0, 2.0, "♪ You were made for lovin' me ♪"),
            Cue(7.0, 2.0, "They're the unknown stunt performers."),
        )
        val d = TranscriptDoc.build(cues, emptyList(), 1, false, musicApart = true)
        assertEquals(3, d.paras.size)
        val texts = d.paras.map { d.text.substring(it.charStart, it.charEnd) }
        assertEquals("'Cause that's the job.", texts[0])
        assertEquals(TranscriptDoc.NOTE + "  I was made for lovin' you, baby\nYou were made for lovin' me", texts[1])
        assertEquals("They're the unknown stunt performers.", texts[2])
        assertEquals(1, d.music.size)
        assertEquals(d.paras[1].charStart until d.paras[1].charEnd, d.music[0])
        // Words keep their times: the song starts when its cue does.
        assertEquals(3.0, d.words[d.paras[1].firstWord].start, 1e-9)
        assertEquals("I was made for lovin' you, baby", d.plainText(d.paras[1].firstWord, d.paras[1].firstWord + 6))
    }

    @Test fun videosAreBuiltAsBefore() {
        val cues = listOf(Cue(1.0, 2.0, "Hello there."), Cue(3.0, 2.0, "♪ la la ♪"))
        val d = TranscriptDoc.build(cues, emptyList(), 1, false)
        assertEquals(1, d.paras.size)
        assertTrue(d.music.isEmpty())
        assertEquals("Hello there. ♪ la la ♪", d.text)
    }

    // ---------- following the movie ----------

    @Test fun backToNowShowsOnlyWhenTheLineIsOutOfSight() {
        assertTrue(LiveFollow.offerBackToNow(away = true, hasNow = true, nowInSight = false, busy = false))
        assertFalse(LiveFollow.offerBackToNow(away = false, hasNow = true, nowInSight = false, busy = false))
        assertFalse(LiveFollow.offerBackToNow(away = true, hasNow = true, nowInSight = true, busy = false))
        assertFalse(LiveFollow.offerBackToNow(away = true, hasNow = false, nowInSight = false, busy = false))
        assertFalse(LiveFollow.offerBackToNow(away = true, hasNow = true, nowInSight = false, busy = true))
    }

    @Test fun followingComesBackOnlyWhenLeftAloneNearNow() {
        val settled = LiveFollow.SETTLE_MS
        assertTrue(LiveFollow.resumes(away = true, nowComfortable = true, sinceTouchMs = settled, busy = false))
        assertFalse(LiveFollow.resumes(away = true, nowComfortable = true, sinceTouchMs = settled - 1, busy = false))
        assertFalse(LiveFollow.resumes(away = true, nowComfortable = false, sinceTouchMs = settled * 10, busy = false))
        assertFalse(LiveFollow.resumes(away = true, nowComfortable = true, sinceTouchMs = settled * 10, busy = true))
        assertFalse(LiveFollow.resumes(away = false, nowComfortable = true, sinceTouchMs = settled * 10, busy = false))
    }

    @Test fun whatStopsFollowing() {
        assertEquals(LiveWords.Problem.NO_ACCESS, LiveWords.problem(phone = true, access = false, playerKnown = true, playerAlive = false, clockKnown = false))
        assertEquals(LiveWords.Problem.PLAYER_GONE, LiveWords.problem(phone = true, access = true, playerKnown = true, playerAlive = false, clockKnown = true))
        assertEquals(LiveWords.Problem.NOT_LINED_UP, LiveWords.problem(phone = false, access = false, playerKnown = false, playerAlive = false, clockKnown = false))
        assertEquals(LiveWords.Problem.NONE, LiveWords.problem(phone = true, access = true, playerKnown = false, playerAlive = false, clockKnown = true))
        assertEquals(LiveWords.Problem.NONE, LiveWords.problem(phone = false, access = false, playerKnown = false, playerAlive = false, clockKnown = true))
    }

    @Test fun aTappedWordFindsItsLineAndQuote() {
        val cues = listOf(Cue(10.0, 2.0, "One."), Cue(20.0, 2.0, "Two."), Cue(30.0, 2.0, "Three."))
        assertEquals(1, LiveWords.cueAt(cues, 25.0, shiftSec = 3.0))
        assertEquals(0, LiveWords.cueAt(cues, 22.0, shiftSec = 3.0))
        assertNull(LiveWords.cueAt(cues, 5.0, shiftSec = 0.0))
        val wide = Highlight("w", 20.0, 40.0, "Two. Three.")
        val tight = Highlight("t", 30.0, 32.0, "Three.")
        assertEquals("t", LiveWords.quoteAt(listOf(wide, tight), 30.5)?.id)
        assertEquals("w", LiveWords.quoteAt(listOf(wide, tight), 21.0)?.id)
        assertNull(LiveWords.quoteAt(listOf(wide, tight), 45.0))
    }

    @Test fun thePreviewShowsTheLinesAroundNow() {
        val cues = listOf(Cue(10.0, 2.0, "One."), Cue(20.0, 2.0, "♪ Two ♪"), Cue(30.0, 2.0, "Three."))
        val l = LiveWords.around(cues, 21.0, 0.0)
        assertEquals(listOf("One.", "Two", "Three."), l.map { it.text })
        assertEquals(listOf(false, true, false), l.map { it.now })
        assertEquals(listOf(false, true, false), l.map { it.sung })
        assertTrue(LiveWords.around(cues, -1.0, 0.0).isEmpty())
        assertEquals("I was made", LiveWords.cleanLine("- ♪ I was made ♪"))
    }

    // ---------- when a movie counts as watched ----------

    @Test fun fiveMinutesOfAFilmIsNotAWatch() {
        assertFalse(WatchRule.finished(playedSec = 5 * 60.0, reachedSec = 5 * 60.0, runtimeMin = 127, episode = false))
        assertTrue(WatchRule.finished(playedSec = 0.8 * 127 * 60, reachedSec = 0.0, runtimeMin = 127, episode = false))
        // Picked up where you left off, and watched to the credits.
        assertTrue(WatchRule.finished(playedSec = 40 * 60.0, reachedSec = 120 * 60.0, runtimeMin = 127, episode = false))
        // Skipped to the end: not a watch.
        assertFalse(WatchRule.finished(playedSec = 5 * 60.0, reachedSec = 125 * 60.0, runtimeMin = 127, episode = false))
        // No runtime known.
        assertFalse(WatchRule.finished(playedSec = 30 * 60.0, reachedSec = 0.0, runtimeMin = 0, episode = false))
        assertTrue(WatchRule.finished(playedSec = 20 * 60.0, reachedSec = 0.0, runtimeMin = 0, episode = true))
    }

    @Test fun pausedTimeIsNotPlayTime() {
        var m = Movie(id = "m", title = "Heat", startedAt = 0, clockBase = 0.0, clockSince = 1_000L, clockKnown = true, counted = false)
        m = MovieClock.pause(m, 301_000L)              // played 5 minutes
        m = MovieClock.resume(m, 3_901_000L)           // an hour paused
        m = MovieClock.pause(m, 3_961_000L)            // one more minute
        assertEquals(360_000L, m.playedMs)
        assertEquals(360.0, m.reachedSec, 0.001)
        val film = m.copy(film = FilmInfo(tmdbId = 1, title = "Heat", runtime = 170))
        assertFalse(WatchRule.finished(film, 3_961_000L))
        assertEquals("6 min of 2 h 50 min", WatchRule.progress(film))
    }

    @Test fun aPartWatchIsNeverAViewingOrARewatch() {
        val reel = ReelTitle(
            path = "Movies/Heat.md", tmdbId = 949, title = "Heat", year = 1995, status = "watched", lastWatched = "2026-12-06", watchCount = 1,
            viewings = listOf(Viewing("2026-12-06", 5.0)),
        )
        val dec19 = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse("2026-12-19")!!.time + 43_200_000L
        val partial = Movie(id = "p", title = "Heat", year = 1995, startedAt = dec19, endedAt = dec19 + 300_000L, tmdbId = 949, counted = false, playedMs = 300_000L,
            quotes = listOf(Highlight("q", 60.0, 62.0, "A line.")))
        val item = MovieShelf.build(listOf(reel), listOf(partial)).single()
        assertEquals(listOf("2026-12-06"), item.viewings.map { it.date })
        assertEquals("p", item.partial?.id)
        assertEquals("2026-12-06", item.last)
        assertEquals(1, item.quotes)
        // Still on: not a viewing either, even with quotes.
        val on = partial.copy(endedAt = 0L)
        assertEquals(1, MovieShelf.build(listOf(reel), listOf(on)).single().viewings.size)
        // Its note gives Reel no day to log.
        assertFalse(MovieNote.markdown(partial, "2026-12-19").contains("watched:"))
        assertTrue(MovieNote.markdown(partial.copy(counted = true), "2026-12-19").contains("watched: 2026-12-19"))
    }

    @Test fun historyEditsMoveAndRemoveViewingsInPlace() {
        val list = listOf(Viewing("2026-12-19", 0.0, rewatch = true), Viewing("2026-12-06", 5.0, rewatch = true), Viewing("2026-09-05", 4.0))
        val fk = MovieShelf.filmKey(949, "Heat", 1995, false)
        val edits = mapOf(
            MovieShelf.editKey(fk, "2026-12-19") to ViewingEdit("2026-12-19", removed = true),
            MovieShelf.editKey(fk, "2026-12-06") to ViewingEdit("2026-12-07", rewatch = false),
        )
        val out = MovieShelf.edited(list, fk, edits)
        assertEquals(listOf("2026-12-07", "2026-09-05"), out.map { it.date })
        assertFalse(out[0].rewatch); assertEquals(5.0, out[0].rating, 0.0)
        // Another film's edits leave this one alone.
        assertEquals(list, MovieShelf.edited(list, MovieShelf.filmKey(1, "Other", 2000, false), edits))
        // A day moved onto one made here shows once, with the stars made here.
        val moved = MovieShelf.edited(listOf(Viewing("2026-12-07", 4.0), Viewing("2026-12-06", 5.0)), fk, edits)
        assertEquals(listOf(Viewing("2026-12-07", 4.0)), moved)
    }
}
