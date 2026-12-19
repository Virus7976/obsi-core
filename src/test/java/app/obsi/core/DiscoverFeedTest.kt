package app.obsi.core

import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.ImdbRatings
import app.obsi.core.movie.MovieDiscover
import app.obsi.core.movie.MovieShelf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverFeedTest {
    private fun item(id: Int, title: String, rating: Double = 0.0, genres: List<String> = emptyList(), tv: Boolean = false, last: String = "2026-01-01") =
        MovieShelf.Item(
            key = "k$id", title = title, year = 2000, poster = "", isTv = tv, status = "watched", rating = rating, liked = false,
            last = last, watchCount = 1, quotes = 0, reel = null, movies = emptyList(),
            found = FilmInfo(tmdbId = id, title = title, genres = genres, tv = tv),
        )

    @Test fun anEmptyShelfStillHasAFeed() {
        val plan = MovieDiscover.plan(emptyList())
        assertTrue(plan.size >= 7)
        assertEquals("trending", plan.first().id)
    }

    @Test fun personalRowsComeFirstAndMixWithBroadOnes() {
        val shelf = listOf(item(1, "Heat", 4.5, listOf("Crime")), item(2, "Alien", 5.0, listOf("Horror", "Science Fiction")))
        val ids = MovieDiscover.plan(shelf).map { it.id }
        assertTrue(ids.indexOf("rec-1") < 3 && ids.indexOf("rec-2") < 3)
        assertEquals("trending", ids[2])
        assertEquals(ids.size, ids.toSet().size)  // no row twice
    }

    @Test fun genresAreWeightedByYourRatings() {
        val shelf = listOf(
            item(1, "A", 5.0, listOf("Horror")), item(2, "B", 4.0, listOf("Horror")),
            item(3, "C", 1.0, listOf("Comedy")), item(4, "D", 0.0, listOf("Drama")),
        )
        val g = MovieDiscover.tasteGenres(shelf).map { it.first }
        assertEquals("Horror", g.first())
        assertTrue("Comedy" !in g)   // rated low: not a taste
        assertTrue("Drama" in g)     // only watched: counts a little
    }

    @Test fun theTailNeverEndsAndNeverRepeatsAnId() {
        val ids = (0 until 400).map { MovieDiscover.tail(it, thisYear = 2026).id }
        assertEquals(ids.size, ids.toSet().size)
        assertEquals("year-2025", ids[0])
        assertTrue(ids.last().startsWith("more-"))
    }

    @Test fun imdbQueryAsksForEveryIdUnderItsOwnName() {
        val q = ImdbRatings.query(listOf("tt0133093", "tt1979320"))
        assertTrue(q.contains("t0:title(id:\"tt0133093\")"))
        assertTrue(q.contains("t1:title(id:\"tt1979320\")"))
    }

    @Test fun imdbAnswerIsRead() {
        val json = """{"data":{"t0":{"id":"tt0133093","ratingsSummary":{"aggregateRating":8.7,"voteCount":2301042}},
            "t1":{"id":"tt9","ratingsSummary":{"aggregateRating":null,"voteCount":0}},"t2":null}}"""
        val r = ImdbRatings.parse(json, now = 5L)
        assertEquals(1, r.size)
        assertEquals("8.7", r["tt0133093"]!!.text)
        assertEquals("2.3M", r["tt0133093"]!!.votesText)
        assertEquals("571K", ImdbRatings.Rating(8.1, 571873).votesText)
        assertEquals("3M", ImdbRatings.Rating(8.1, 3_000_000).votesText)
    }
}
