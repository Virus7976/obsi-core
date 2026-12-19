package app.obsi.core

import app.obsi.core.movie.CastMember
import app.obsi.core.movie.Credit
import app.obsi.core.movie.ImdbLists
import app.obsi.core.movie.People
import app.obsi.core.movie.PersonRef
import app.obsi.core.movie.Tmdb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The person page's data: IMDb and TMDB answers, the filmography, and the ids cast now carry. */
class PersonPageTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("people/$name")!!.readText()

    // ---- IMDb (fixture cut down from a real answer for nm0331516) ----

    @Test fun imdbPersonIsRead() {
        val (p, ratings) = People.parseImdb(res("imdb-name.json"), now = 5L)!!
        assertEquals("Ryan Gosling", p.name)
        assertEquals("nm0331516", p.imdbId)
        assertEquals("1980-11-12", p.born)
        assertEquals("", p.died)
        assertEquals("London, Ontario, Canada", p.birthplace)
        assertTrue(p.bio.startsWith("Ryan Thomas Gosling"))
        assertTrue(p.photo.endsWith("._V1_QL75_UX300_.jpg"))
        assertEquals(listOf("Blue Valentine", "La La Land", "Drive"), p.knownFor.map { it.title })
        assertEquals("Sebastian", p.knownFor[1].role)
        assertEquals(5L, p.at)
        // The short is left out; the series and the film he directed stay.
        val titles = p.credits.map { it.title }
        assertFalse("The Chase for Carrera" in titles)
        assertTrue("Drunk History" in titles && "Lost River" in titles)
        val lost = p.credits.first { it.title == "Lost River" }
        assertTrue(lost.directed)
        assertEquals("Director", lost.role)
        assertEquals("Johnny Blaze / Ghost Rider", p.credits.first { it.title == "Ghost Rider" }.role)
        assertTrue(p.credits.first { it.title == "Young Hercules" }.tv)
        // Ratings come with the answer, so the rows show them at once; no rating means none.
        assertEquals(6.8, ratings["tt1684562"]!!.score, 0.001)
        assertEquals(8.0, ratings["tt3783958"]!!.score, 0.001)
        assertNull(ratings["tt43711959"])
    }

    @Test fun imdbQueryAsksForTheNameAndItsCredits() {
        val q = People.imdbQuery("nm0331516")
        assertTrue(q.startsWith("{name(id:\"nm0331516\")"))
        assertTrue(q.contains("knownFor(first:12)"))
        assertTrue(q.contains("credits(first:250,filter:{categories:[\"actor\",\"actress\",\"director\"]})"))
    }

    @Test fun badImdbAnswerIsNull() {
        assertNull(People.parseImdb("{\"data\":{\"name\":null}}"))
        assertNull(People.parseImdb("not json"))
    }

    @Test fun imdbSearchPicksThePersonWithThatName() {
        val json = """{"d":[{"id":"/best-of/","l":"Best Of"},{"id":"tt28769448","l":"Ryan Gosling: I'm Just Ken"},
            {"id":"nm9999999","l":"Ryan Goslings"},{"id":"nm0331516","l":"Ryan Gosling","s":"Actor, Blue Valentine (2010)"}]}"""
        assertEquals("nm0331516", People.parseImdbSuggest(json, "ryan gosling"))
        assertEquals("nm9999999", People.parseImdbSuggest(json, "Someone Else"))
        assertEquals("", People.parseImdbSuggest("""{"d":[{"id":"tt1","l":"A film"}]}""", "x"))
    }

    // ---- TMDB (fixture in TMDB's documented shape for person/{id}?append_to_response=combined_credits,external_ids) ----

    @Test fun tmdbPersonIsRead() {
        val p = People.parseTmdb(res("tmdb-person.json"), now = 9L)!!
        assertEquals("Ryan Gosling", p.name)
        assertEquals(30614, p.tmdbId)
        assertEquals("nm0331516", p.imdbId)
        assertEquals("/lyUyVARQKhGxaxy0FbPJCQRpiaW.jpg", p.photo)
        assertEquals("1980-11-12", p.born)
        assertEquals("London, Ontario, Canada", p.birthplace)
        // A talk show as himself is not a role; writing and producing are not shown.
        assertFalse(p.credits.any { it.title.contains("Tonight Show") })
        assertEquals(1, p.credits.count { it.directed })
        assertEquals("Lost River", p.credits.first { it.directed }.title)
        // Known for: the best known first, films with a year only.
        assertEquals("La La Land", p.knownFor.first().title)
        assertFalse(p.knownFor.any { it.year == 0 })
    }

    @Test fun tmdbSearchPicksTheSameName() {
        val json = """{"results":[{"id":1,"name":"Ryan Goslin"},{"id":30614,"name":"Ryan Gosling"}]}"""
        assertEquals(30614, People.parseTmdbSearch(json, "Ryan Gosling"))
        assertEquals(1, People.parseTmdbSearch(json, "Nobody"))
        assertEquals(0, People.parseTmdbSearch("""{"results":[]}""", "Nobody"))
    }

    // ---- The filmography ----

    @Test fun filmographyIsFilmsThenSeriesThenDirectedNewestFirst() {
        val p = People.parseTmdb(res("tmdb-person.json"))!!
        val g = People.filmography(p.credits)
        assertEquals(listOf("Films", "Series", "Directed"), g.map { it.title })
        val films = g[0].credits
        assertEquals(listOf("The Fall Guy", "La La Land", "Drive", "Untitled Gosling Project"), films.map { it.title })
        // Listed twice with two roles: shown once, with both.
        assertEquals("Driver / Driver (voice)", films.first { it.title == "Drive" }.role)
        assertEquals(listOf("Young Hercules"), g[1].credits.map { it.title })
        assertEquals(listOf("Lost River"), g[2].credits.map { it.title })
    }

    @Test fun aDirectorOnlyHasFilmsAndSeriesNotDirected() {
        val g = People.filmography(listOf(
            Credit("Old", 1990, "Director", tmdbId = 1, directed = true),
            Credit("New", 2020, "Director", tmdbId = 2, directed = true),
            Credit("Show", 2010, "Creator", tmdbId = 3, tv = true, directed = true),
        ))
        assertEquals(listOf("Films", "Series"), g.map { it.title })
        assertEquals(listOf("New", "Old"), g[0].credits.map { it.title })
    }

    @Test fun sameYearPutsTheBetterKnownFirst() {
        val g = People.filmography(listOf(Credit("Small", 2001, tmdbId = 1, votes = 10), Credit("Big", 2001, tmdbId = 2, votes = 900)))
        assertEquals(listOf("Big", "Small"), g.single().credits.map { it.title })
    }

    @Test fun yearsLine() {
        val p = People.parseTmdb(res("tmdb-person.json"))!!
        assertEquals("Born 1980", People.years(p))
        assertEquals("1940–2020", People.years(p.copy(born = "1940-01-02", died = "2020-03-04")))
        assertEquals("", People.years(p.copy(born = "", died = "")))
    }

    // ---- Ids on the cast and directors, so a tap opens the right person ----

    @Test fun tmdbCastAndDirectorsCarryIds() {
        val o = app.obsi.core.movie.Movies.json.parseToJsonElement(
            """{"credits":{"cast":[{"id":30614,"name":"Ryan Gosling","character":"Colt Seavers","profile_path":"/a.jpg"}],
               "crew":[{"id":40684,"name":"David Leitch","job":"Director"},{"id":5,"name":"Someone","job":"Producer"}]}}""",
        ) as kotlinx.serialization.json.JsonObject
        val cast = Tmdb.parseCast(o)
        assertEquals(30614, cast.single().tmdbId)
        assertEquals(PersonRef("Ryan Gosling", 30614), cast.single().person)
        val d = Tmdb.parseDirectors(o)
        assertEquals(listOf("David Leitch"), d.map { it.name })
        assertEquals(40684, d.single().tmdbId)
    }

    @Test fun imdbCastAndDirectorsCarryIds() {
        val json = """{"data":{"title":{"id":"tt1684562","titleText":{"text":"The Fall Guy"},"titleType":{"id":"movie"},
            "directors":{"edges":[{"node":{"name":{"id":"nm0500610","nameText":{"text":"David Leitch"}}}}]},
            "cast":{"edges":[{"node":{"name":{"id":"nm0331516","nameText":{"text":"Ryan Gosling"},"primaryImage":{"url":"https://x/a._V1_.jpg"}},"characters":[{"name":"Colt Seavers"}]}}]}}}}"""
        val f = ImdbLists.parseDetails(json)!!
        assertEquals("nm0331516", f.cast.single().imdbId)
        assertEquals("Colt Seavers", f.cast.single().character)
        assertEquals(listOf("David Leitch"), f.directors)
        assertEquals("nm0500610", f.directorPeople.single().imdbId)
    }

    @Test fun personRefKeys() {
        assertEquals("p30614", PersonRef("Ryan Gosling", 30614, "nm0331516").key)
        assertEquals("nm0331516", PersonRef("Ryan Gosling", 0, "nm0331516").key)
        assertEquals("n:ryan gosling", PersonRef("Ryan  Gosling!").key)
        // Old cast saved before ids came along still reads, with no ids.
        val old = app.obsi.core.movie.Movies.json.decodeFromString(CastMember.serializer(), """{"name":"A","character":"B","photo":""}""")
        assertEquals(0, old.tmdbId)
        assertEquals("", old.imdbId)
    }
}
