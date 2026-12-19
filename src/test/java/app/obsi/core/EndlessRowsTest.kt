package app.obsi.core

import app.obsi.core.movie.CastMember
import app.obsi.core.movie.ImdbLists
import app.obsi.core.movie.ImdbRatings
import app.obsi.core.movie.MoreLike
import app.obsi.core.movie.MovieDiscover
import app.obsi.core.movie.Tmdb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rows that scroll sideways for ever (Discover and More like this), and ratings asked for a page at a time. */
class EndlessRowsTest {
    private fun film(id: Int, poster: String = "/p$id.jpg") = Tmdb.Film(id, "Film $id", 2000, poster = poster)
    private fun src(id: String, path: String, params: Map<String, String> = emptyMap()) = MovieDiscover.Source(id, "Title", path, params)

    // ---- A source that ends hands over to the next ----

    @Test fun aRowThatRunsOutMovesOnToTheNextSource() {
        val a = src("a", "movie/1/recommendations")
        val b = src("b", "movie/1/similar")
        var r = MovieDiscover.Row(a, next = 1, chain = listOf(b))
        r = MovieDiscover.step(r, listOf(film(1), film(2)), last = false, cursor = "")
        assertEquals("a", r.current.id)
        assertEquals(2, r.next)
        r = MovieDiscover.step(r, listOf(film(3)), last = true, cursor = "")
        // The first source said it has no more: the row goes on with the second, from its first page.
        assertEquals("b", r.current.id)
        assertEquals(1, r.next)
        assertFalse(r.done)
        assertEquals(listOf(1, 2, 3), r.films.map { it.id })
        // The row keeps its title and its place in the feed.
        assertEquals("a", r.id)
        r = MovieDiscover.step(r, listOf(film(4)), last = true, cursor = "")
        assertTrue(r.done)  // only when every source is spent
        assertEquals(4, r.films.size)
    }

    @Test fun threeEmptyPagesAlsoMoveTheRowOn() {
        val b = src("b", "discover/movie")
        var r = MovieDiscover.Row(src("a", "trending/movie/week"), next = 1, chain = listOf(b))
        repeat(2) { r = MovieDiscover.step(r, emptyList(), last = false, cursor = "") }
        assertEquals("a", r.current.id)
        r = MovieDiscover.step(r, emptyList(), last = false, cursor = "")
        assertEquals("b", r.current.id)
        assertEquals(0, r.misses)
    }

    @Test fun everyRowHasSomewhereToGo() {
        val rows = MovieDiscover.plan(emptyList()) + (0 until 20).map { MovieDiscover.tail(it, thisYear = 2026) } +
            MovieDiscover.imdbPlan(emptyList(), thisYear = 2026) + (0 until 20).map { MovieDiscover.imdbTail(it, thisYear = 2026) }
        for (s in rows) assertTrue("${s.id} has no continuation", MovieDiscover.continuation(s).isNotEmpty())
    }

    @Test fun aGenreByDecadeDropsTheDecadeThenTheBar() {
        val s = src("genre-35-1990", "discover/movie", mapOf("with_genres" to "35", "primary_release_date.gte" to "1990-01-01", "primary_release_date.lte" to "1999-12-31"))
        val c = MovieDiscover.continuation(s)
        assertEquals("35", c[0].params["with_genres"])
        assertFalse(c[0].params.keys.any { it.startsWith("primary_release_date") })
        assertEquals("35", c[1].params["with_genres"])
        assertEquals("30", c[1].params["vote_count.gte"])
        // It ends in a broad list that goes on for hundreds of pages.
        assertEquals("discover/movie", c.last().path)
        assertEquals(c.size, c.map { it.id }.toSet().size)
    }

    @Test fun becauseYouLikedGoesToSimilarThenItsGenres() {
        val s = MovieDiscover.Source("rec-603", "Because you liked The Matrix", "movie/603/recommendations", genreHint = "28,878")
        val c = MovieDiscover.continuation(s)
        assertEquals("movie/603/similar", c[0].path)
        assertEquals("28|878", c[1].params["with_genres"])
    }

    @Test fun imdbRowsContinueOnImdb() {
        val s = MovieDiscover.Source("igenre-Comedy-1990", "Comedy from the 90s", "",
            imdb = ImdbLists.Query(genre = "Comedy", from = "1990-01-01", to = "1999-12-31", minVotes = 5_000))
        val c = MovieDiscover.continuation(s)
        assertTrue(c.all { it.imdb != null })
        assertEquals("Comedy", c[0].imdb!!.genre)
        assertEquals("", c[0].imdb!!.from)
    }

    // ---- De-dup ----

    @Test fun aFilmShowsOnceAndNeverOneOfYoursOrOneTurnedDown() {
        val seen = HashSet<String>()
        val first = MovieDiscover.freshOf(listOf(film(1), film(2), film(3), film(4, poster = "")), have = setOf("m2"), hidden = setOf("m3"), seen = seen)
        assertEquals(listOf(1), first.map { it.id })  // 2 is yours, 3 turned down, 4 has no poster
        // The next page repeats film 1: it is not shown again.
        val second = MovieDiscover.freshOf(listOf(film(1), film(5), film(5)), have = emptySet(), hidden = emptySet(), seen = seen)
        assertEquals(listOf(5), second.map { it.id })
    }

    // ---- More like this ----

    @Test fun moreLikeThisWidensFromSimilarToPeopleToGenres() {
        val seed = MoreLike.Seed(
            key = "k", tmdbId = 1684562, genres = listOf("Action", "Comedy"), year = 2024,
            directors = listOf(CastMember("David Leitch", "Director", tmdbId = 40684)),
            cast = listOf(CastMember("Ryan Gosling", tmdbId = 30614), CastMember("Emily Blunt", tmdbId = 5081), CastMember("Nobody")),
        )
        val s = MoreLike.sources(seed, hasKey = true)
        assertEquals("movie/1684562/recommendations", s[0].path)
        assertEquals("movie/1684562/similar", s[1].path)
        assertEquals("40684", s[2].params["with_crew"])
        assertEquals("30614|5081", s[3].params["with_cast"])
        assertEquals("28,35", s[4].params["with_genres"])
        assertEquals("2020-01-01", s[4].params["primary_release_date.gte"])
        assertEquals("28", s[5].params["with_genres"])
        assertEquals("popularity.desc", s.last().params["sort_by"])
    }

    @Test fun moreLikeThisWithoutAKeyUsesImdb() {
        val seed = MoreLike.Seed(
            key = "k", imdbId = "tt1684562", genres = listOf("Action"), year = 2024,
            directors = listOf(CastMember("David Leitch", imdbId = "nm0500610")), cast = listOf(CastMember("Ryan Gosling", imdbId = "nm0331516")),
        )
        val s = MoreLike.sources(seed, hasKey = false)
        assertTrue(s.all { it.imdb != null })
        assertEquals("tt1684562", s[0].imdb!!.like)
        assertEquals(listOf("nm0500610"), s[1].imdb!!.names)
        assertEquals(listOf("nm0331516"), s[2].imdb!!.names)
        assertTrue(ImdbLists.graphql(s[1].imdb!!).contains("creditedNameConstraint:{anyNameIds:[\"nm0500610\"]}"))
    }

    // ---- Ratings come with the page, in one batch ----

    @Test fun aPageOfFilmsIsRatedInOneBatch() {
        val page = (1..20).map { ImdbRatings.Ask(imdbId = "tt%07d".format(it)) }
        val asked = HashSet<String>()
        val b = ImdbRatings.plan(page, ids = emptyMap(), ratings = emptyMap(), now = 0L, hasKey = true, asked = asked)
        assertEquals(20, b.imdb.size)
        // One IMDb request for the whole page, every film under its own name: never one request per card.
        val chunks = b.imdb.chunked(25)
        assertEquals(1, chunks.size)
        val q = ImdbRatings.query(chunks.single())
        assertEquals(20, Regex("""t\d+:title\(id:""").findAll(q).count())
        // The same page again (a card scrolled back into view) asks for nothing.
        assertTrue(ImdbRatings.plan(page, emptyMap(), emptyMap(), 0L, true, asked).isEmpty)
    }

    @Test fun aRatingFromThisWeekIsShownAsItIs() {
        val now = 10L * 24 * 3600_000L
        val ratings = mapOf("tt0000001" to ImdbRatings.Rating(7.0, 10, at = now - 3600_000L), "tt0000002" to ImdbRatings.Rating(6.0, 10, at = 0L))
        val b = ImdbRatings.plan(listOf(ImdbRatings.Ask("tt0000001"), ImdbRatings.Ask("tt0000002")), emptyMap(), ratings, now, true, HashSet())
        assertEquals(listOf("tt0000002"), b.imdb)  // only the week-old one is refreshed
    }

    @Test fun tmdbFilmsLearnTheirImdbIdFirstAndNoKeyFindsThemByName() {
        val page = listOf(Tmdb.Film(603, "The Matrix", 1999), Tmdb.Film(604, "The Matrix Reloaded", 2003))
        val withKey = ImdbRatings.plan(page.map(ImdbRatings.Ask::of), mapOf("m604" to "tt0234215"), emptyMap(), 0L, true, HashSet())
        assertEquals(setOf("m603"), withKey.tmdb.keys)
        assertEquals(listOf("tt0234215"), withKey.imdb)
        val noKey = ImdbRatings.plan(page.map(ImdbRatings.Ask::of), emptyMap(), emptyMap(), 0L, false, HashSet())
        assertEquals(2, noKey.titles.size)
        assertTrue(noKey.tmdb.isEmpty())
    }
}
