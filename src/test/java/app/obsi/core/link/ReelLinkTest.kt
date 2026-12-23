package app.obsi.core.link

import org.junit.Assert.assertEquals
import org.junit.Test

class ReelLinkTest {
    @Test fun everythingKnownIsSent() {
        assertEquals(
            "obsidian://reel?vault=My%20Vault&tmdb=603&type=movie&imdb=tt0133093&title=The%20Matrix&year=1999&tab=quotes",
            ReelLink.build("My Vault", 603, false, "tt0133093", "The Matrix", 1999, ReelLink.TAB_QUOTES),
        )
    }

    @Test fun aSeriesSaysTv() {
        assertEquals("obsidian://reel?tmdb=1399&type=tv", ReelLink.build(tmdbId = 1399, tv = true))
    }

    @Test fun spacesAreNeverPlus() {
        assertEquals("A%20%26%20B%2BC%C3%A9", ReelLink.encode("A & B+Cé"))
    }

    @Test fun badPartsAreLeftOut() {
        assertEquals("obsidian://reel?title=Up", ReelLink.build(imdbId = "nope", title = "Up", year = 0))
        assertEquals("obsidian://reel", ReelLink.build())
    }
}
