package app.obsi.core

import app.obsi.core.movie.GuideTopic
import app.obsi.core.movie.MovieFilter
import app.obsi.core.movie.MovieFilter.Facts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieFilterTest {
    private val film = Facts(
        genres = listOf("Drama", "War"), year = 2019, imdb = 8.2, mine = 4.5, runtime = 119, cert = "R",
        providers = listOf("Netflix"), status = "watched", lists = listOf("Best"), liked = true,
        guide = listOf(GuideTopic("Sex & Nudity", "None"), GuideTopic("Violence & Gore", "Severe"), GuideTopic("Profanity", "Moderate")),
    )

    @Test fun anEmptyFilterKeepsEverything() {
        assertTrue(MovieFilter().keeps(film))
        assertTrue(MovieFilter().keeps(Facts()))
        assertEquals(0, MovieFilter().count)
    }

    @Test fun eachFilterHidesAKnownFactOutsideIt() {
        assertFalse(MovieFilter(genres = setOf("Comedy")).keeps(film))
        assertTrue(MovieFilter(genres = setOf("war")).keeps(film))
        assertFalse(MovieFilter(yearFrom = 2020).keeps(film))
        assertFalse(MovieFilter(yearTo = 2009).keeps(film))
        assertFalse(MovieFilter(imdbMin = 8.5).keeps(film))
        assertFalse(MovieFilter(myMin = 5.0).keeps(film))
        assertFalse(MovieFilter(maxRuntime = 90).keeps(film))
        assertFalse(MovieFilter(certs = setOf("PG", "PG-13")).keeps(film))
        assertFalse(MovieFilter(providers = setOf("Hulu")).keeps(film))
        assertFalse(MovieFilter(statuses = setOf("watchlist")).keeps(film))
        assertFalse(MovieFilter(lists = setOf("Later")).keeps(film))
        assertFalse(MovieFilter(likedOnly = true).keeps(film.copy(liked = false)))
    }

    @Test fun anUnknownFactNeverHidesAFilm() {
        val bare = Facts(year = 0)
        assertTrue(MovieFilter(genres = setOf("Comedy"), yearFrom = 2020, imdbMin = 9.0, maxRuntime = 60, certs = setOf("G")).keeps(bare))
        // A rating you never gave is not a low one, but a "your rating" filter wants films you rated.
        assertFalse(MovieFilter(myMin = 3.0).keeps(bare))
    }

    @Test fun theParentsGuideHidesStrongerTopicsAndKeepsUnreadOnesUnlessAsked() {
        assertFalse(MovieFilter(guideMax = mapOf("Violence" to 2)).keeps(film))
        assertTrue(MovieFilter(guideMax = mapOf("Sex" to 0, "Language" to 2)).keeps(film))
        assertFalse(MovieFilter(guideMax = mapOf("Language" to 1)).keeps(film))
        // Not read yet: kept, unless only films with a guide are wanted.
        assertTrue(MovieFilter(guideMax = mapOf("Sex" to 0)).keeps(film.copy(guide = null)))
        assertFalse(MovieFilter(guideMax = mapOf("Sex" to 0), guideKnownOnly = true).keeps(film.copy(guide = null)))
        // A topic the guide does not rate: kept, unless only checked films are wanted.
        assertTrue(MovieFilter(guideMax = mapOf("Drugs" to 0)).keeps(film))
        assertFalse(MovieFilter(guideMax = mapOf("Drugs" to 0), guideKnownOnly = true).keeps(film))
        assertEquals(3, MovieFilter(guideMax = mapOf("Sex" to 0, "Drugs" to 1), guideKnownOnly = true).count)
    }

    @Test fun theGuideGoesIntoANoteAndBackTheSame() {
        val lines = app.obsi.core.movie.ParentsGuide.frontmatter(film.guide!! + GuideTopic("Alcohol, Drugs & Smoking", ""))
        assertEquals(listOf("Sex: None", "Violence: Severe", "Language: Moderate"), lines)
        val back = app.obsi.core.movie.ParentsGuide.fromFrontmatter(lines)
        assertFalse(MovieFilter(guideMax = mapOf("Violence" to 2)).keeps(Facts(guide = back)))
        assertTrue(MovieFilter(guideMax = mapOf("Sex" to 0)).keeps(Facts(guide = back)))
    }
}
