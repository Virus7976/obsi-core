package app.obsi.core

import app.obsi.core.movie.OpenCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCatalogTest {
    @Test fun searchKeepsMoviesAndShowsAndDropsPeopleGamesAndShorts() {
        val json = """{"d":[
            {"i":{"height":1500,"imageUrl":"https://m.media-amazon.com/images/M/MV5BcornerGas@._V1_.jpg","width":1000},"id":"tt0397138","l":"Corner Gas","q":"TV series","qid":"tvSeries","rank":4012,"s":"Brent Butt, Gabrielle Miller","y":2004,"yr":"2004-2009"},
            {"i":{"height":800,"imageUrl":"https://m.media-amazon.com/images/M/MV5Bbrent.jpg","width":600},"id":"nm0125318","l":"Brent Butt","s":"Actor, Corner Gas (2004-2009)"},
            {"id":"tt3510452","l":"Corner Gas: The Movie","q":"feature","qid":"movie","s":"Brent Butt, Fred Ewanuick","y":2014},
            {"i":{"imageUrl":"https://m.media-amazon.com/images/M/MV5Bgame@._V1_.jpg"},"id":"tt9999991","l":"Corner Gas: The Game","q":"video game","qid":"videoGame","y":2020},
            {"id":"tt9999992","l":"Corner Gas Short","q":"short","qid":"short","y":2010},
            {"i":{"imageUrl":"https://example.com/odd/poster.webp"},"id":"tt8888888","l":"Corner Gas Animated","qid":"tvMiniSeries","y":2018},
            {"id":"tt7777777","l":"","qid":"movie","y":2001}
        ],"q":"corner gas","v":1}"""
        val l = OpenCatalog.parseSearch(json)
        assertEquals(listOf("tt0397138", "tt3510452", "tt8888888"), l.map { it.imdbId })

        val show = l[0]
        assertTrue(show.tv)
        assertEquals("Corner Gas", show.title)
        assertEquals(2004, show.year)
        assertEquals("Brent Butt, Gabrielle Miller", show.stars)
        assertEquals("https://m.media-amazon.com/images/M/MV5BcornerGas@._V1_QL75_UX300_.jpg", show.poster)

        val movie = l[1]
        assertFalse(movie.tv)
        assertEquals(2014, movie.year)
        assertEquals("", movie.poster)

        // A mini-series counts as a show, and a poster from elsewhere is kept as it is.
        assertTrue(l[2].tv)
        assertEquals("https://example.com/odd/poster.webp", l[2].poster)
    }

    @Test fun aPosterWithNoSizePartGetsOne() {
        val json = """{"d":[{"i":{"imageUrl":"https://m.media-amazon.com/images/M/MV5Bmonk.jpg"},"id":"tt0312172","l":"Monk","qid":"tvSeries","y":2002}]}"""
        assertEquals("https://m.media-amazon.com/images/M/MV5Bmonk._V1_QL75_UX300_.jpg", OpenCatalog.parseSearch(json).single().poster)
    }

    @Test fun badSearchAnswersGiveNothing() {
        assertTrue(OpenCatalog.parseSearch("").isEmpty())
        assertTrue(OpenCatalog.parseSearch("not json").isEmpty())
        assertTrue(OpenCatalog.parseSearch("""{"v":1}""").isEmpty())
    }

    @Test fun aShowHasPlainTextAndTheAverageRuntime() {
        val json = """{"id":1505,"url":"https://www.tvmaze.com/shows/1505/monk","name":"Monk","type":"Scripted","language":"English",
            "genres":["Comedy","Crime","Mystery"],"status":"Ended","runtime":null,"averageRuntime":44,"premiered":"2002-07-12",
            "externals":{"tvrage":3540,"thetvdb":76683,"imdb":"tt0312172"},
            "image":{"medium":"https://static.tvmaze.com/uploads/images/medium_portrait/1/2.jpg","original":"https://static.tvmaze.com/uploads/images/original_untouched/1/2.jpg"},
            "summary":"<p><b>Monk</b>, a detective with OCD &amp; many fears, solves crimes.</p><p>He works with his nurse.</p>"}"""
        val s = OpenCatalog.parseShow(json)!!
        assertEquals(1505, s.tvmazeId)
        assertEquals("tt0312172", s.imdbId)
        assertEquals("Monk", s.name)
        assertEquals(2002, s.year)
        assertEquals(44, s.runtime)
        assertEquals(listOf("Comedy", "Crime", "Mystery"), s.genres)
        assertEquals("https://static.tvmaze.com/uploads/images/medium_portrait/1/2.jpg", s.poster)
        assertEquals("Monk, a detective with OCD & many fears, solves crimes. He works with his nurse.", s.summary)
    }

    @Test fun aShowWithNoPictureOrSummaryStillParses() {
        val json = """{"id":42,"name":"Corner Gas","genres":[],"runtime":30,"averageRuntime":null,"premiered":null,"image":null,"summary":null,"externals":{"imdb":null}}"""
        val s = OpenCatalog.parseShow(json)!!
        assertEquals("", s.poster)
        assertEquals("", s.summary)
        assertEquals("", s.imdbId)
        assertEquals(0, s.year)
        assertEquals(30, s.runtime)
    }

    @Test fun aShowWithNoNumberIsNotAShow() {
        assertNull(OpenCatalog.parseShow("""{"name":"Monk"}"""))
        assertNull(OpenCatalog.parseShow("""[]"""))
        assertNull(OpenCatalog.parseShow("oops"))
    }

    @Test fun episodesComeInOrderAndOnesWithNoNumberAreLeftOut() {
        val json = """[
            {"id":3,"name":"Mr. Monk Gets Cabin Fever","season":3,"number":4,"type":"regular","airdate":"2004-07-09","runtime":44},
            {"id":1,"name":"Mr. Monk and the Candidate","season":1,"number":1,"type":"regular","airdate":"2002-07-12","runtime":null},
            {"id":9,"name":"Mr. Monk's Christmas Special","season":3,"number":null,"type":"significant_special","airdate":"2004-12-17","runtime":44},
            {"id":2,"name":"Mr. Monk Goes to the Carnival","season":1,"number":2,"type":"regular","airdate":"2002-07-19","runtime":44},
            {"id":4,"name":"Mr. Monk Takes Manhattan","season":3,"number":1,"airdate":"2004-06-18","runtime":44}
        ]"""
        val eps = OpenCatalog.parseEpisodes(json)
        assertEquals(listOf(1 to 1, 1 to 2, 3 to 1, 3 to 4), eps.map { it.season to it.number })
        assertEquals("Mr. Monk and the Candidate", eps[0].name)
        assertEquals(0, eps[0].runtime)
        assertEquals("2004-07-09", eps[3].airdate)
        assertEquals(44, eps[3].runtime)
    }

    @Test fun badEpisodeAnswersGiveNothing() {
        assertTrue(OpenCatalog.parseEpisodes("").isEmpty())
        assertTrue(OpenCatalog.parseEpisodes("""{"episodes":[]}""").isEmpty())
    }
}
