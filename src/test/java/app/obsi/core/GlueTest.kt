package app.obsi.core

import app.obsi.core.data.Highlights
import app.obsi.core.data.NoteName
import app.obsi.core.data.NoteRef
import app.obsi.core.data.VaultIndex
import app.obsi.core.link.Links
import app.obsi.core.link.Sources
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.ReelLibrary
import app.obsi.core.movie.movieTime
import app.obsi.core.obsidian.AutoSave
import app.obsi.core.obsidian.Template
import app.obsi.core.player.SeenCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** The small joins between parts: sentence ends, plain digits, one file-name rule, the lock screen not counting as open. */
class GlueTest {
    // ---- sentence ends, for Look up and growing a pick to its sentence

    @Test fun theSentenceAroundAWordStopsAtJapaneseFullStops() {
        val t = "最初の文です。二番目の文です。三番目の文です。"
        assertEquals("二番目の文です。", Highlights.sentenceAround(t, t.indexOf("番")))
        assertEquals("最初の文です。", Highlights.sentenceAround(t, 0))
    }

    @Test fun theSentenceAroundAWordIgnoresDotsInsideWords() {
        val t = "It costs 3.5 dollars here. Next one."
        // "3.5" has no space after the dot, so it is not an end; "here." is.
        assertEquals("It costs 3.5 dollars here.", Highlights.sentenceAround(t, t.indexOf("dollars")))
        assertEquals("Next one.", Highlights.sentenceAround(t, t.indexOf("Next")))
        assertEquals("", Highlights.sentenceAround(t, -1))
    }

    @Test fun growingAPickTakesInTheWholeSentence() {
        val t = "First one. Second one here. Third."
        val a = t.indexOf("one here")
        val (s, e) = Highlights.sentenceRange(t, a, a + 3)
        assertEquals("Second one here.", t.substring(s, e))
    }

    @Test fun growingAPickStopsAtAWideFullStopAndALineBreak() {
        val t = "今日は晴れ。明日は雨。\nNew line"
        val a = t.indexOf("明")
        val (s, e) = Highlights.sentenceRange(t, a, a + 1)
        assertEquals("明日は雨。", t.substring(s, e))
        val b = t.indexOf("line")
        val (s2, e2) = Highlights.sentenceRange(t, b, b + 2)
        assertEquals("New line", t.substring(s2, e2))
    }

    @Test fun aPickThatEndsOnAFullStopIsNotGrownIntoTheNextSentence() {
        val t = "Hi there. Next one."
        val (s, e) = Highlights.sentenceRange(t, t.indexOf("there"), t.indexOf(".") + 1)
        assertEquals("Hi there.", t.substring(s, e))
    }

    // ---- plain digits in note text, whatever the phone's language

    private fun inEveryScript(block: () -> Unit) {
        val before = Locale.getDefault()
        try {
            for (tag in listOf("ar", "ar-EG", "fa", "bn", "hi-IN", "th-TH-u-nu-thai")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                block()
            }
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun templateDatesUsePlainDigits() = inEveryScript {
        assertEquals("2026-03-07 09:05:04", Template.formatDate("2026-03-07T09:05:04Z", "YYYY-MM-DD HH:mm:ss"))
        assertEquals("26 03 07 09", Template.formatDate("2026-03-07T21:05:04Z", "YY MM DD hh"))
    }

    @Test fun timesInLinksAndMovieNotesUsePlainDigits() = inEveryScript {
        assertEquals("1:05", Sources.time(65.0))
        assertEquals("1:01:01", Sources.time(3661.0))
        assertEquals("4:05", movieTime(245.0))
        assertEquals("1:12:40", movieTime(4360.0))
    }

    @Test fun reelReviewDatesUsePlainDigits() = inEveryScript {
        val r = ReelLibrary.reviews("# Heat\n\n## 3 Mar 2024 · ★★★★\nGreat.\n")
        assertEquals("2024-03-03", r.single().date)
    }

    // ---- one file-name rule for every note

    @Test fun movieNotesUseTheSharedSafeName() {
        for (title in listOf("Face/Off", "Heat #^[Why]|", "Mission: Impossible / Fallout", "CON", "東京物語")) {
            val m = Movie(id = "m", title = title, startedAt = 0)
            assertEquals(NoteName.safe(title), MovieNote.fileName(m, "{title}"))
        }
        assertEquals("Movie", MovieNote.fileName(Movie(id = "m", title = "#^[]", startedAt = 0), "{title}"))
    }

    @Test fun movieQuoteLinksAreTheSharedLink() {
        val m = Movie(id = "a b", title = "Heat", startedAt = 0, quotes = listOf(app.obsi.core.data.Highlight("q1", 75.0, 76.0, "Words")))
        val md = MovieNote.markdown(m, "2026-12-19")
        assertTrue(md, md.contains(Links.movieLink("a b", 75.0)))
    }

    // ---- finding an item's note by its obsi_id first

    @Test fun theObsiIdWinsOverAStaleSavedPath() {
        // Brand.app is ObsiRead in core's own tests.
        val stale = NoteRef("Obsi/ObsiRead/Old name.md", "u0", 5L)
        val moved = NoteRef("Obsi/ObsiRead/New name.md", "u1", 1L, props = mapOf("obsi_id" to listOf("obsiread:abc")))
        val index = VaultIndex("v", notes = listOf(stale, moved))
        assertEquals(moved, AutoSave.findInIndex(index, "Obsi/ObsiRead/Old name", "", "abc"))
        // No id in any note: the saved path still finds it.
        val plain = VaultIndex("v", notes = listOf(stale))
        assertEquals(stale, AutoSave.findInIndex(plain, "Obsi/ObsiRead/Old name", "", "abc"))
    }

    @Test fun anOlderBareObsiIdIsStillFound() {
        val old = NoteRef("Obsi/ObsiRead/Old.md", "u1", 1L, props = mapOf("obsi_id" to listOf("abc")))
        assertEquals(old, AutoSave.findInIndex(VaultIndex("v", notes = listOf(old)), "", "", "abc"))
    }

    // ---- the lock screen is not the app on show

    @Test fun theLockScreenAloneDoesNotCountAsSeen() {
        val c = SeenCount()
        assertFalse(c.started(counts = false))
        assertTrue(c.started(counts = true))
        assertTrue(c.stopped(counts = false))
        assertFalse(c.stopped(counts = true))
        // A stop with nothing open never goes below none.
        assertFalse(c.stopped(counts = true))
        assertTrue(c.started(counts = true))
    }
}
