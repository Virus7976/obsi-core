package app.obsi.core

import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.Movies
import app.obsi.core.movie.Tmdb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieSeriesTest {
    @Test fun aMixedSearchKeepsMoviesAndShowsAndDropsPeople() {
        val json = """{"results":[
            {"media_type":"tv","id":1,"name":"Corner Gas","first_air_date":"2004-01-22","poster_path":"/cg.jpg"},
            {"media_type":"person","id":2,"name":"Brent Butt"},
            {"media_type":"movie","id":3,"title":"Corner Gas: The Movie","release_date":"2014-12-04"}]}"""
        val l = Tmdb.parse(json)
        assertEquals(listOf(1, 3), l.map { it.id })
        assertTrue(l[0].tv); assertEquals("Corner Gas", l[0].title); assertEquals(2004, l[0].year)
        assertFalse(l[1].tv)
    }

    @Test fun seasonsPutSpecialsLastAndSkipEmptyOnes() {
        val json = """{"seasons":[{"season_number":0,"name":"Specials","episode_count":3},{"season_number":1,"name":"Season 1","episode_count":13},{"season_number":2,"name":"Season 2","episode_count":0}]}"""
        assertEquals(listOf(1, 0), Tmdb.parseSeasons(json).map { it.n })
        val eps = Tmdb.parseEpisodes("""{"episodes":[{"episode_number":2,"name":"Ruby Reborn"},{"episode_number":1,"name":"Tax Man"}]}""")
        assertEquals(listOf("Tax Man", "Ruby Reborn"), eps.map { it.name })
    }

    @Test fun anEpisodeNoteIsNotAFilmNoteSoReelLeavesIt() {
        val m = Movie(id = "a", title = "Monk", startedAt = 0, tmdbId = 1695, show = true, season = 3, episode = 4, episodeName = "Mr. Monk Gets Cabin Fever")
        val note = MovieNote.markdown(m, "2026-12-18")
        assertTrue(note.contains("type: \"obsitube-episode\"\n"))
        assertTrue(note.contains("tmdb_tv_id: 1695\n"))
        assertFalse(note.contains("tmdb_id:"))
        assertTrue(note.contains("season: 3\n") && note.contains("episode: 4\n"))
        assertEquals("Monk · S3 E4", m.label)
    }

    @Test fun aPlayerWithNoPlaceOnlyPausesAndStartsTheClock() {
        val running = Movie(id = "a", title = "X", startedAt = 0, mode = Movies.CLOCK, clockBase = 100.0, clockSince = 1_000L, clockKnown = true)
        val paused = MovieClock.follow(running, givesPlace = false, playing = false, posSec = 0.0, nowMs = 11_000L)
        assertEquals(0L, paused.clockSince)
        assertEquals(110.0, paused.clockBase, 0.01)
        val again = MovieClock.follow(paused, givesPlace = false, playing = true, posSec = 0.0, nowMs = 50_000L)
        assertEquals(110.0, MovieClock.now(again, 50_000L), 0.01)
        val placed = MovieClock.follow(again, givesPlace = true, playing = true, posSec = 600.0, nowMs = 60_000L)
        assertEquals(600.0, MovieClock.now(placed, 60_000L), 0.01)
    }

    @Test fun anEpisodeNeverJoinsAFilmWithTheSameNumber() {
        val film = Movie(id = "f", title = "Heat", startedAt = 1, endedAt = 2, tmdbId = 949)
        val ep = Movie(id = "e", title = "Some Show", startedAt = 3, endedAt = 4, tmdbId = 949, show = true, season = 1, episode = 1)
        val shelf = MovieShelf.build(emptyList(), listOf(film, ep))
        assertEquals(2, shelf.size)
        assertEquals(setOf(false, true), shelf.map { it.isTv }.toSet())
    }
}
