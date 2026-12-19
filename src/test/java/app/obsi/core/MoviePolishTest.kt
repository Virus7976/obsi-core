package app.obsi.core

import app.obsi.core.data.Cue
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieLineUp
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.MovieStats
import app.obsi.core.movie.Movies
import app.obsi.core.movie.ReelSettingsNote
import app.obsi.core.movie.Tmdb
import app.obsi.core.movie.Trailer
import app.obsi.core.movie.Viewing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoviePolishTest {
    @Test fun aTrailerIdComesOutOfEveryKindOfLink() {
        assertEquals("dQw4w9WgXcQ", Trailer.id("dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", Trailer.id("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=3"))
        assertEquals("dQw4w9WgXcQ", Trailer.id("https://youtu.be/dQw4w9WgXcQ"))
        assertEquals("dQw4w9WgXcQ", Trailer.id("https://www.youtube.com/embed/dQw4w9WgXcQ?autoplay=1"))
        assertNull(Trailer.id(""))
        assertNull(Trailer.id("https://vimeo.com/12345"))
    }

    @Test fun detailsBringTheCastWithPhotosAndTheOfficialTrailer() {
        val json = """{"id":603,"title":"The Matrix","release_date":"1999-03-31","imdb_id":"tt0133093",
            "credits":{"cast":[{"name":"Keanu Reeves","character":"Neo","profile_path":"/k.jpg"},{"name":"Carrie-Anne Moss","character":"Trinity"}]},
            "videos":{"results":[
                {"site":"YouTube","type":"Teaser","key":"aaaaaaaaaaa","official":true},
                {"site":"Vimeo","type":"Trailer","key":"bbbbbbbbbbb","official":true},
                {"site":"YouTube","type":"Trailer","key":"ccccccccccc","official":false},
                {"site":"YouTube","type":"Trailer","key":"vKQi3bBA1y8","official":true}]}}"""
        val f = Tmdb.parseDetails(json)!!
        assertEquals(listOf("Keanu Reeves", "Carrie-Anne Moss"), f.cast.map { it.name })
        assertEquals("/k.jpg", f.cast[0].photo)
        assertEquals("", f.cast[1].photo)
        assertEquals("vKQi3bBA1y8", f.trailer)
        assertFalse(f.tv)
    }

    @Test fun aListFromATvPathIsSeries() {
        val l = Tmdb.parse("""{"results":[{"id":1,"name":"Monk","first_air_date":"2002-07-12"}]}""")
        assertTrue(l.single().tv)
        val films = Tmdb.parse("""{"results":[{"id":2,"title":"Alien","release_date":"1979-05-25"}]}""")
        assertFalse(films.single().tv)
    }

    @Test fun theNextEpisodeCrossesIntoTheNextSeason() {
        val counts = mapOf(1 to 6, 2 to 10)
        assertEquals(1 to 4, MovieStats.nextEpisode(1, 3, counts))
        assertEquals(2 to 1, MovieStats.nextEpisode(1, 6, counts))
        assertNull(MovieStats.nextEpisode(2, 10, counts))
    }

    @Test fun episodeLabelsInEveryCommonShapeAreRead() {
        assertEquals(2 to 5, MovieStats.parseEpisode("S02E05"))
        assertEquals(3 to 4, MovieStats.parseEpisode("Monk S3 E4"))
        assertEquals(1 to 12, MovieStats.parseEpisode("1x12 Pilot"))
        assertNull(MovieStats.parseEpisode("Season finale"))
    }

    @Test fun statsCountFilmsHoursAndMonthsForOneYear() {
        val a = item("a", "Alien", runtime = 117, rating = 4.0, liked = true, viewings = listOf(Viewing("2026-03-02"), Viewing("2026-11-20", rewatch = true)))
        val b = item("b", "Heat", runtime = 170, rating = 5.0, viewings = listOf(Viewing("2026-11-01")))
        val old = item("c", "Jaws", runtime = 124, viewings = listOf(Viewing("2025-06-01")))
        val show = item("d", "Monk", isTv = true, viewings = listOf(Viewing("2026-11-02")))
        val s = MovieStats.of(listOf(a, b, old, show), 2026)
        assertEquals(2, s.films)
        assertEquals(3, s.viewings)
        assertEquals(117 * 2 + 170, s.minutes)
        assertEquals(4.5, s.average, 0.001)
        assertEquals(1, s.loved)
        assertEquals(1, s.months[2]); assertEquals(2, s.months[10])
        assertEquals(listOf("Alien" to 2), s.rewatched)
        assertEquals(listOf(2026, 2025), MovieStats.years(listOf(a, b, old, show)))
        assertEquals("Alien", MovieStats.diary(listOf(a, b, old)).first().item.title)
        assertEquals("6 h 44 min", MovieStats.hours(404))
        assertEquals("45 min", MovieStats.hours(45))
    }

    @Test fun seeingALineMovesTheClockOnATvAndTheWordsOnAPhone() {
        val tv = Movie(id = "t", title = "Alien", startedAt = 0, mode = Movies.CLOCK, clockBase = 100.0, clockSince = 0, clockKnown = true)
        val moved = MovieLineUp.seen(tv, cueStart = 500.0, nowSec = 100.0)
        assertEquals(500.0 + MovieLineUp.REACTION, MovieClock.now(moved, 0), 0.001)
        assertEquals(0.0, moved.shiftSec, 0.001)

        val phone = Movie(id = "p", title = "Alien", startedAt = 0, mode = Movies.PHONE)
        val shifted = MovieLineUp.seen(phone, cueStart = 500.0, nowSec = 520.0)
        assertEquals(19.0, shifted.shiftSec, 0.001)
        assertEquals(17.0, MovieLineUp.nudge(shifted, -2.0).shiftSec, 0.001)
    }

    @Test fun findingALineMatchesAllTheWordsAndPutsWholePhrasesFirst() {
        val cues = listOf(
            Cue(1.0, 2.0, "Get away from her, you <i>bitch</i>!"),
            Cue(5.0, 2.0, "In space no one can hear you scream."),
            Cue(9.0, 2.0, "You scream, I hear nothing."),
        )
        assertEquals(listOf(1, 2), MovieLineUp.find(cues, "hear scream"))
        assertEquals(listOf(1), MovieLineUp.find(cues, "can hear you"))
        assertEquals(listOf(0), MovieLineUp.find(cues, "BITCH"))
        assertTrue(MovieLineUp.find(cues, "x").isEmpty())
    }

    @Test fun aNoteNameFollowsThePatternAndDropsWhatIsMissing() {
        val film = Movie(id = "a", title = "The Fall Guy", year = 2024, startedAt = 0)
        assertEquals("The Fall Guy (2024)", MovieNote.fileName(film))
        assertEquals("2024 - The Fall Guy", MovieNote.fileName(film, "{year} - {title}"))
        val noYear = film.copy(year = 0)
        assertEquals("The Fall Guy", MovieNote.fileName(noYear, "{title} ({year})"))
        val ep = Movie(id = "b", title = "Monk", startedAt = 0, show = true, season = 3, episode = 4, episodeName = "Mr. Monk: Cabin")
        assertEquals("Monk S3E4 Mr. Monk Cabin", MovieNote.fileName(ep, "{title} S{season}E{episode} {episode_title}"))
    }

    @Test fun unlikingWritesLikedFalseSoReelTakesItOff() {
        val m = Movie(id = "a", title = "Alien", year = 1979, startedAt = 0, tmdbId = 348, unliked = true)
        assertTrue(MovieNote.markdown(m, "2026-12-18").contains("liked: false\n"))
        assertFalse(MovieNote.markdown(m.copy(unliked = false), "2026-12-18").contains("liked:"))
    }

    @Test fun theReelSettingsNoteHoldsOnlyTheAskedFolders() {
        val n = ReelSettingsNote.markdown("Film notes/", null, "Movies/_posters", "2026-12-18T10:00:00")
        assertTrue(n.startsWith("---\ntype: obsitube-settings\n"))
        assertTrue(n.contains("filmFolder: \"Film notes\"\n"))
        assertFalse(n.contains("seriesFolder"))
        assertTrue(n.contains("posterFolder: \"Movies/_posters\"\n"))
        assertTrue(n.contains("updated: 2026-12-18T10:00:00\n"))
    }

    private fun item(
        key: String, title: String, isTv: Boolean = false, runtime: Int = 0, rating: Double = 0.0, liked: Boolean = false,
        viewings: List<Viewing> = emptyList(),
    ): MovieShelf.Item {
        val film = app.obsi.core.movie.FilmInfo(tmdbId = key.hashCode(), title = title, runtime = runtime, genres = listOf("Drama"))
        return MovieShelf.Item(
            key = key, title = title, year = 0, poster = "", isTv = isTv, status = "watched", rating = rating, liked = liked,
            last = viewings.firstOrNull()?.date.orEmpty(), watchCount = viewings.size, quotes = 0, reel = null,
            movies = emptyList(), found = film, viewings = viewings,
        )
    }
}
