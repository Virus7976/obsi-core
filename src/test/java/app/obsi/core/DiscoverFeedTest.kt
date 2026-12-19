package app.obsi.core

import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.ImdbLists
import app.obsi.core.movie.ImdbRatings
import app.obsi.core.movie.OpenCatalog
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

    @Test fun withNoKeyTheFeedComesFromImdbAndStillNeverEnds() {
        val plan = MovieDiscover.imdbPlan(listOf(item(1, "Heat", 4.5, listOf("Science Fiction"))), thisYear = 2026)
        assertTrue(plan.all { it.imdb != null })
        assertTrue(plan.any { it.imdb!!.genre == "Sci-Fi" })
        val rows = (0 until 600).map { MovieDiscover.imdbTail(it, 2026) }
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
        assertTrue(rows.any { it.id.startsWith("iy-tv-") })
        // Only titles people know: every row asks for votes, and no year before 1950.
        assertTrue(rows.all { it.imdb!!.minVotes > 0 })
        assertTrue(rows.none { it.title == "Best of 1949" || it.title == "Series from 1989" })
    }

    @Test fun imdbSearchIsAskedForWithItsFilters() {
        val g = ImdbLists.graphql(ImdbLists.Query(genre = "Horror", minRating = 7.0, minVotes = 20000, sort = "USER_RATING"), cursor = "abc")
        assertTrue(g.contains("allGenreIds:[\"Horror\"]"))
        assertTrue(g.contains("aggregateRatingRange:{min:7.0}"))
        assertTrue(g.contains("ratingsCountRange:{min:20000}"))
        assertTrue(g.contains("after:\"abc\""))
        assertTrue(g.contains("sortBy:USER_RATING,sortOrder:DESC"))
        assertTrue(ImdbLists.graphql(ImdbLists.Query(like = "tt1")).contains("moreLikeThisTitles"))
    }

    @Test fun imdbListAnswerIsRead() {
        val json = """{"data":{"advancedTitleSearch":{"pageInfo":{"endCursor":"next1","hasNextPage":true},"edges":[
            {"node":{"title":{"id":"tt1","titleText":{"text":"Clayface"},"titleType":{"id":"movie"},"releaseYear":{"year":2026},
             "primaryImage":{"url":"https://m.media-amazon.com/images/M/abc._V1_.jpg"},"ratingsSummary":{"aggregateRating":7.3,"voteCount":900}}}},
            {"node":{"title":{"id":"tt2","titleText":{"text":"A Game"},"titleType":{"id":"videoGame"}}}}]}}}"""
        val (page, ratings) = ImdbLists.parse(json)
        assertEquals("next1", page.next)
        assertEquals(1, page.films.size)
        val f = page.films[0]
        assertEquals(0, f.id); assertEquals("tt1", f.imdb); assertEquals(2026, f.year)
        assertEquals("https://m.media-amazon.com/images/M/abc._V1_QL75_UX300_.jpg", f.poster)
        assertEquals("m" + "tt1", MovieDiscover.keyOf(f))
        assertEquals(7.3, ratings["tt1"]!!.score, 0.001)
    }

    @Test fun aFilmIsFoundByNameOnlyWhenItReallyMatches() {
        val found = listOf(
            OpenCatalog.Title("tt9", "The Fall Guy", 1981, tv = true, poster = "", stars = ""),
            OpenCatalog.Title("tt1684562", "The Fall Guy", 2024, tv = false, poster = "", stars = ""),
        )
        assertEquals("tt1684562", ImdbRatings.pick(found, "The Fall Guy", 2024, tv = false))
        assertEquals("tt9", ImdbRatings.pick(found, "the fall guy", 0, tv = true))
        assertEquals("", ImdbRatings.pick(found, "Fall Guys", 2024, tv = false))
    }

    @Test fun imdbDetailsParse() {
        val json = """{"data":{"title":{"id":"tt1","titleText":{"text":"Zoo"},"titleType":{"id":"movie"},"releaseYear":{"year":2025},
            "primaryImage":{"url":"https://x/a._V1_.jpg"},"runtime":{"seconds":6480},"plot":{"plotText":{"plainText":"A case."}},
            "genres":{"genres":[{"text":"Comedy"}]},"certificate":{"rating":"PG"},"ratingsSummary":{"aggregateRating":7.3,"voteCount":162000},
            "directors":{"edges":[{"node":{"name":{"nameText":{"text":"Jared Bush"}}}}]},
            "cast":{"edges":[{"node":{"name":{"nameText":{"text":"Ginnifer Goodwin"},"primaryImage":{"url":"https://x/b._V1_.jpg"}},"characters":[{"name":"Judy"}]}}]}}}}"""
        val f = app.obsi.core.movie.ImdbLists.parseDetails(json)!!
        assertEquals("tt1", f.imdbId); assertEquals(108, f.runtime); assertEquals("PG", f.cert)
        assertEquals(listOf("Jared Bush"), f.directors); assertEquals("Judy", f.cast.first().character)
        assertEquals(listOf("Comedy"), f.genres); assertEquals(false, f.tv)
    }
}
