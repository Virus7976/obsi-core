package app.obsi.core

import app.obsi.core.data.Playlist
import app.obsi.core.lock.LockMath
import app.obsi.core.lock.LockSetup
import app.obsi.core.lock.PrivateMark
import app.obsi.core.lock.PrivateRules
import app.obsi.core.data.storeJson
import app.obsi.core.movie.FilmInfo
import app.obsi.core.movie.MovieShelf
import app.obsi.core.movie.Tmdb
import app.obsi.core.ui.PrivateMovies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateLockTest {
    // Fewer rounds than the app uses, so the tests stay quick. The rounds are stored with each hash.
    private val rounds = 2_000

    // ---------- the hash ----------

    @Test fun rightPinMatches() {
        val salt = LockMath.newSalt()
        val hash = LockMath.hash("4821", salt, rounds)
        assertTrue(LockMath.matches("4821", salt, rounds, hash))
    }

    @Test fun wrongPinDoesNotMatch() {
        val salt = LockMath.newSalt()
        val hash = LockMath.hash("4821", salt, rounds)
        assertFalse(LockMath.matches("4822", salt, rounds, hash))
        assertFalse(LockMath.matches("", salt, rounds, hash))
        assertFalse(LockMath.matches("48210", salt, rounds, hash))
    }

    @Test fun sameSecretWithTwoSaltsGivesTwoHashes() {
        val a = LockMath.hash("correct horse", LockMath.newSalt(), rounds)
        val b = LockMath.hash("correct horse", LockMath.newSalt(), rounds)
        assertNotEquals(a, b)
    }

    @Test fun hashIsNeverThePlainSecret() {
        val salt = LockMath.newSalt()
        val hash = LockMath.hash("123456", salt, rounds)
        assertFalse(hash.contains("123456"))
    }

    @Test fun roundsAreStoredAndUsed() {
        val salt = LockMath.newSalt()
        val hash = LockMath.hash("word", salt, rounds)
        // The same secret checked with other rounds does not match: the stored rounds must be used.
        assertFalse(LockMath.matches("word", salt, rounds + 1, hash))
    }

    @Test fun emptyStoredHashNeverMatches() {
        assertFalse(LockMath.matches("1234", LockMath.newSalt(), rounds, ""))
        assertFalse(LockMath.matches("1234", "", rounds, "abc"))
    }

    @Test fun setupFileHoldsNoSecretAndSurvivesABackupScrub() {
        val salt = LockMath.newSalt()
        val s = LockSetup(kind = LockSetup.PIN, salt = salt, hash = LockMath.hash("9137", salt, rounds), rounds = rounds, digits = 4)
        val json = storeJson.encodeToString(LockSetup.serializer(), s)
        assertFalse(json.contains("9137"))
        // A backup blanks fields named like keys and passwords. The lock's fields must come through whole.
        val back = storeJson.decodeFromString(LockSetup.serializer(), AutoBackup.scrub(json))
        assertEquals(s, back)
        assertTrue(LockMath.matches("9137", back.salt, back.rounds, back.hash))
    }

    @Test fun pinRules() {
        assertTrue(LockMath.validPin("1234"))
        assertTrue(LockMath.validPin("12345678"))
        assertFalse(LockMath.validPin("123"))
        assertFalse(LockMath.validPin("123456789"))
        assertFalse(LockMath.validPin("12a4"))
        assertTrue(LockMath.validPassword("abcd"))
        assertFalse(LockMath.validPassword("abc"))
        assertFalse(LockMath.validPassword("    "))
    }

    // ---------- waiting after wrong tries ----------

    @Test fun firstFiveWrongTriesCostNothing() {
        for (n in 0 until LockMath.FREE_TRIES) assertEquals(0L, LockMath.waitAfter(n))
    }

    @Test fun waitStartsAt30SecondsAndDoubles() {
        assertEquals(30_000L, LockMath.waitAfter(5))
        assertEquals(60_000L, LockMath.waitAfter(6))
        assertEquals(120_000L, LockMath.waitAfter(7))
    }

    @Test fun waitStopsAtThirtyMinutes() {
        assertEquals(LockMath.MAX_WAIT_MS, LockMath.waitAfter(30))
        assertEquals(LockMath.MAX_WAIT_MS, LockMath.waitAfter(10_000))
        var last = 0L
        for (n in 0..40) { val w = LockMath.waitAfter(n); assertTrue(w >= last); last = w }
    }

    @Test fun waitLeftCountsDownAndNeverGoesNegative() {
        assertEquals(10_000L, LockMath.waitLeft(until = 20_000, now = 10_000))
        assertEquals(0L, LockMath.waitLeft(until = 5_000, now = 10_000))
    }

    @Test fun clockMovedBackDoesNotLockForDays() {
        // A wait saved, then the phone's clock set back a day: the wait left is cut to the longest wait.
        val left = LockMath.waitLeft(until = 1_000_000_000L, now = 1_000_000_000L - 24L * 60 * 60 * 1000)
        assertEquals(LockMath.MAX_WAIT_MS, left)
    }

    @Test fun waitText() {
        assertEquals("30 seconds", LockMath.waitText(30_000))
        assertEquals("1 second", LockMath.waitText(400))
        assertEquals("2 minutes", LockMath.waitText(120_000))
        assertEquals("1 minute", LockMath.waitText(60_000))
    }

    // ---------- what is shown ----------

    private data class Item(val id: String)

    @Test fun privateItemsLeaveTheList() {
        val list = listOf(Item("a"), Item("b"), Item("c"))
        val hidden = setOf("video:b")
        assertEquals(listOf(Item("a"), Item("c")), PrivateRules.shown(list, hidden, "video") { it.id })
    }

    @Test fun markOfAnotherKindHidesNothing() {
        val list = listOf(Item("a"), Item("b"))
        // A playlist with the same id as a video must not hide the video.
        val out = PrivateRules.shown(list, setOf("playlist:a"), "video") { it.id }
        assertSame(list, out)
    }

    @Test fun nothingPrivateKeepsTheSameList() {
        val list = listOf(Item("a"))
        assertSame(list, PrivateRules.shown(list, emptySet(), "video") { it.id })
    }

    @Test fun idsWithColonsWork() {
        val url = "https://www.youtube.com/@someone"
        val list = listOf(Item(url), Item("other"))
        val hidden = PrivateRules.hiddenKeys(listOf(PrivateMark("channel", url, on = true, at = 1)))
        assertEquals(listOf(Item("other")), PrivateRules.shown(list, hidden, "channel") { it.id })
        assertEquals(setOf(url), PrivateRules.ids(hidden, "channel"))
    }

    @Test fun makeNotPrivateKeepsADatedMark() {
        var marks = PrivateRules.set(emptyList(), "video", "a", true, now = 100)
        assertEquals(setOf("video:a"), PrivateRules.hiddenKeys(marks))
        marks = PrivateRules.set(marks, "video", "a", false, now = 200)
        assertTrue(PrivateRules.hiddenKeys(marks).isEmpty())
        // The mark stays, off and newer, so sync carries the change instead of an old copy coming back.
        assertEquals(1, marks.size)
        assertFalse(marks[0].on)
        assertEquals(200L, marks[0].at)
    }

    @Test fun turningOffAMarkThatNeverExistedAddsNothing() {
        assertTrue(PrivateRules.set(emptyList(), "video", "a", false, now = 100).isEmpty())
    }

    @Test fun changeIsAlwaysNewerEvenWithAClockBehind() {
        val marks = PrivateRules.set(emptyList(), "video", "a", true, now = 500)
        val off = PrivateRules.set(marks, "video", "a", false, now = 100)
        assertTrue(off[0].at > 500)
    }

    @Test fun syncJoinTakesTheNewestAndAgreesBothWays() {
        val on = PrivateMark("video", "a", on = true, at = 100)
        val off = PrivateMark("video", "a", on = false, at = 200)
        assertEquals(off, PrivateRules.join(on, off))
        assertEquals(off, PrivateRules.join(off, on))
        // The same time on two phones: private wins, on both.
        val tieOff = off.copy(at = 100)
        assertEquals(on, PrivateRules.join(on, tieOff))
        assertEquals(on, PrivateRules.join(tieOff, on))
    }

    @Test fun privateFolderHidesWhatIsInside() {
        val all = listOf(
            Playlist("f1", "Folder", folder = true),
            Playlist("p1", "Inside", parent = "f1"),
            Playlist("f2", "Inner folder", folder = true, parent = "f1"),
            Playlist("p2", "Deep", parent = "f2"),
            Playlist("p3", "Top"),
        )
        val shown = PrivateRules.playlists(all, setOf("playlist:f1"))
        assertEquals(listOf("p3"), shown.map { it.id })
    }

    @Test fun privatePlaylistLeavesItsFolderAlone() {
        val all = listOf(Playlist("f1", "Folder", folder = true), Playlist("p1", "Inside", parent = "f1"), Playlist("p2", "Other", parent = "f1"))
        assertEquals(listOf("f1", "p2"), PrivateRules.playlists(all, setOf("playlist:p1")).map { it.id })
    }

    @Test fun noPrivatePlaylistsKeepsTheSameList() {
        val all = listOf(Playlist("p1", "One"))
        assertSame(all, PrivateRules.playlists(all, setOf("video:p1")))
    }

    // ---------- films ----------

    @Test fun aFilmHasOneIdWhereverItShows() {
        // The same film from Discover (a TMDB film) and as a shelf item: one id, so making it private hides both.
        val found = MovieShelf.found(FilmInfo(tmdbId = 603, title = "The Matrix", year = 1999))
        assertEquals("m603", PrivateMovies.idOf(found))
        assertEquals("m603", PrivateMovies.idOf(Tmdb.Film(603, "The Matrix", 1999)))
        // A series with the same number is another thing.
        assertEquals("t603", PrivateMovies.idOf(Tmdb.Film(603, "Some show", 2001, tv = true)))
    }

    @Test fun privateFilmLeavesDiscoverAndShelf() {
        val hidden = setOf("movie:m603")
        val films = listOf(Tmdb.Film(603, "The Matrix", 1999), Tmdb.Film(604, "Reloaded", 2003), Tmdb.Film(603, "Show", 2001, tv = true))
        assertEquals(listOf(604, 603), PrivateMovies.shownFilms(films, hidden).map { it.id })
        val shelf = listOf(MovieShelf.found(FilmInfo(tmdbId = 603)), MovieShelf.found(FilmInfo(tmdbId = 1)))
        assertEquals(listOf(1), PrivateMovies.shown(shelf, hidden).map { it.tmdbId })
    }
}
