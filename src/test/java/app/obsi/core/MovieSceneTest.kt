package app.obsi.core

import app.obsi.core.data.AppSettings
import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.Movies
import app.obsi.core.movie.Scenes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Save scene: where the picture comes from, its size and crop, its name, and how it goes into the quotes and the note. */
class MovieSceneTest {
    private val S = Scenes.Source.FRAME
    private val SCREEN = Scenes.Source.SCREEN

    @Test fun sourcesBestFirst() {
        assertEquals(listOf(S, SCREEN), Scenes.plan(hasUri = true, onThisPhone = true))
        // Cast, but the player gives the movie's link: the exact frame from it.
        assertEquals(listOf(S), Scenes.plan(hasUri = true, onThisPhone = false))
        // On this phone, no link: the screen grab.
        assertEquals(listOf(SCREEN), Scenes.plan(hasUri = false, onThisPhone = true))
        // Cast to a TV with no link: no real frame, so no Save scene at all (never a stand-in picture).
        assertEquals(emptyList<Scenes.Source>(), Scenes.plan(hasUri = false, onThisPhone = false))
        assertTrue(Scenes.onThisPhone(Movies.PHONE, remote = false))
        assertFalse("a cast is not on this phone's screen", Scenes.onThisPhone(Movies.PHONE, remote = true))
        assertFalse("a TV heard by the mic", Scenes.onThisPhone(Movies.LISTEN, remote = false))
        assertFalse(Scenes.onThisPhone(Movies.CLOCK, remote = false))
    }

    @Test fun theMoviesLinkNotItsArt() {
        assertEquals("https://cdn.example.com/movie.mp4", Scenes.pickUri(listOf(
            "android.media.metadata.ART_URI" to "https://cdn.example.com/poster.jpg",
            "android.media.metadata.TITLE" to "Heat",
            "android.media.metadata.MEDIA_URI" to "https://cdn.example.com/movie.mp4",
        )))
        // A picture by its ending, even under a plain name.
        assertNull(Scenes.pickUri(listOf("android.media.metadata.MEDIA_URI" to "https://x/y/cover.webp?w=300")))
        // HLS and DASH cannot be read frame by frame.
        assertNull(Scenes.pickUri(listOf("url" to "https://x/master.m3u8?token=1", "src" to "https://x/a.mpd")))
        assertEquals("content://media/external/video/12", Scenes.pickUri(listOf("description.mediaUri" to " content://media/external/video/12 ")))
        assertEquals("file:///sdcard/Movies/heat.mkv", Scenes.pickUri(listOf("android.media.metadata.MEDIA_ID" to "file:///sdcard/Movies/heat.mkv")))
        // Ids and words are not links.
        assertNull(Scenes.pickUri(listOf("android.media.metadata.MEDIA_ID" to "12345", "title" to "http in the name")))
        assertNull(Scenes.pickUri(listOf("android.media.metadata.DISPLAY_ICON_URI" to "https://x/icon")))
    }

    @Test fun sizeFitsTheLongestSide() {
        assertEquals(1280 to 720, Scenes.fit(1920, 1080))
        assertEquals(1280 to 536, Scenes.fit(3840, 1608))
        assertEquals(576 to 1280, Scenes.fit(1080, 2400))
        // Never made bigger.
        assertEquals(800 to 450, Scenes.fit(800, 450))
        assertEquals(1 to 1, Scenes.fit(0, 10))
        // Quality goes down first, then the size; never past 1280, never above quality 75; no PNG anywhere.
        assertEquals(Scenes.Step(1280, 75), Scenes.steps.first())
        assertTrue(Scenes.steps.all { it.edge <= 1280 && it.quality <= 75 })
        assertTrue(Scenes.steps.zipWithNext().all { (a, b) -> b.edge < a.edge || (b.edge == a.edge && b.quality < a.quality) })
        assertEquals(200_000, Scenes.TARGET_BYTES)
    }

    private fun rows(h: Int, dark: (Int) -> Boolean) = BooleanArray(h) { dark(it) }

    @Test fun cropTakesOffLetterboxAndBars() {
        // Landscape, a 2.39 film on a 20:9 screen: black bars left and right, and top and bottom.
        val w = 2400; val h = 1080
        val r = Scenes.cropRect(w, h, rows(h) { it < 40 || it >= 1040 }, rows(w) { it < 100 || it >= 2300 }, 80, 60, portrait = false)
        assertArrayEquals(intArrayOf(100, 40, 2300, 1040), r)
        // Upright: the status and buttons bars go, then the letterbox around the small video.
        val pw = 1080; val ph = 2400
        val p = Scenes.cropRect(pw, ph, rows(ph) { it in 80 until 900 || it in 1500 until 2340 }, rows(pw) { false }, 80, 60, portrait = true)
        assertArrayEquals(intArrayOf(0, 900, 1080, 1500), p)
    }

    @Test fun cropKeepsADarkSky() {
        // Only the top is dark (a night sky): not a letterbox, so nothing is cut.
        val w = 1920; val h = 1080
        assertArrayEquals(intArrayOf(0, 0, w, h), Scenes.cropRect(w, h, rows(h) { it < 300 }, rows(w) { false }, 0, 0, portrait = false))
    }

    @Test fun allBlackIsNoScene() {
        // A protected player grabs as black.
        assertNull(Scenes.cropRect(1920, 1080, rows(1080) { true }, rows(1920) { true }, 0, 0, portrait = false))
        assertNull(Scenes.cropRect(10, 10, BooleanArray(3), BooleanArray(10), 0, 0, portrait = false))
    }

    @Test fun fileNames() {
        assertEquals("heat-1995-1-23-45.webp", Scenes.fileName("Heat", 1995, 5025.0))
        assertEquals("amelie-2001-4-05.webp", Scenes.fileName("Amélie", 2001, 245.0))
        assertEquals("the-dark-knight.webp", Scenes.fileName("The Dark Knight: ", 0, -1.0))
        assertEquals("movie-12-00.webp", Scenes.fileName("千と千尋", 0, 720.0))
        val taken = setOf("a.webp", "a-2.webp")
        assertEquals("a-3.webp", Scenes.freeName("a.webp") { it in taken })
        assertEquals("b.webp", Scenes.freeName("b.webp") { it in taken })
    }

    private val path = "Obsi/ObsiTube/Movies/Attachments/heat-1995-1-23-45.webp"
    private val line = Scenes.Line("You see me doing thrill-seeker liquor store holdups?", 5020.0, 5024.0)

    @Test fun sceneWithTheLineSaid() {
        val a = Scenes.attach(emptyList(), line, 5025.0, path, 2, 1L, "n1")
        val q = a.quotes.single()
        assertEquals(line.text, q.text)
        assertEquals(5020.0, q.startSec, 0.0)
        assertEquals(listOf(path), q.pictures)
        assertFalse(q.picture)
        assertNull(a.before)
        assertTrue(Scenes.undo(a.quotes, a).isEmpty())
    }

    @Test fun sceneOnALineSavedBefore() {
        val old = Highlight("q1", 5020.0, 5024.0, line.text, note = "mine")
        val a = Scenes.attach(listOf(old), line, 5025.0, path, 0, 1L, "n1")
        assertEquals(1, a.quotes.size)
        assertEquals(listOf(path), a.quotes[0].pictures)
        assertEquals("mine", a.quotes[0].note)
        // Undo puts the quote back as it was, it does not take it away.
        assertEquals(listOf(old), Scenes.undo(a.quotes, a))
        // Quote and scene: the quote was made by the same tap, so undo takes it out whole.
        val b = Scenes.attach(listOf(old), line, 5025.0, path, 0, 1L, "n1", made = setOf("q1"))
        assertTrue(Scenes.undo(b.quotes, b).isEmpty())
    }

    @Test fun quietSceneIsAPictureAlone() {
        val a = Scenes.attach(emptyList(), null, 61.5, path, 0, 1L, "n1")
        val q = a.quotes.single()
        assertTrue(q.picture)
        assertEquals(Highlights.PICTURE_TEXT, q.text)
        assertEquals(61.5, q.startSec, 0.0)
        assertTrue(Scenes.removePicture(a.quotes, "n1", path).isEmpty())
        // A quote keeps its words when its picture is removed.
        val withLine = Scenes.attach(emptyList(), line, 5025.0, path, 0, 1L, "n2")
        assertEquals(emptyList<String>(), Scenes.removePicture(withLine.quotes, "n2", path).single().pictures)
        assertEquals(listOf(withLine.quotes[0] to path), Scenes.of(withLine.quotes))
    }

    private val s = AppSettings()
    private fun movie(vararg q: Highlight) = Movie(id = "heat", title = "Heat", year = 1995, startedAt = 0L, quotes = q.toList())

    @Test fun noteBlockHasPictureTimeLineAndId() {
        val q = Scenes.attach(emptyList(), line, 5025.0, path, 0, 1L, "abc").quotes.single()
        val e = MovieNote.entry(movie(q), q, s)
        val parts = e.split("\n\n")
        // The quote with its time link back into the movie, then the picture, then the id.
        assertTrue(parts[0], parts[0].contains("thrill-seeker liquor store holdups"))
        assertTrue(parts[0], parts[0].contains("obsitube://movie/heat?t=5020"))
        assertEquals("![]($path)", parts[1])
        assertTrue(parts.last(), parts.last().startsWith("^hl-"))
    }

    @Test fun mergingAgainChangesNothing() {
        val quiet = "Obsi/ObsiTube/Movies/Attachments/heat-1995-1-01.webp"
        val alone = Scenes.attach(emptyList(), null, 61.0, quiet, 0, 1L, "p1").quotes.single()
        val withLine = Scenes.attach(emptyList(), line, 5025.0, path, 0, 1L, "q2").quotes.single()
        val m = movie(alone, withLine)
        val note = MovieNote.build(m, s, "2026-12-19")
        val merged = MovieNote.merge(note.markdown, m, s, note, "")
        assertEquals(note.markdown, merged.text)
        assertEquals(1, merged.text.split(quiet).size - 1)
        assertEquals(1, merged.text.split(path).size - 1)
        // A note you edited under the scene stays when the app writes again.
        val edited = note.markdown.replace("![]($path)", "![]($path)\n\nThe bank.")
        assertTrue(edited.contains("The bank."))
        val again = MovieNote.merge(edited, m, s, note, "")
        assertTrue(again.text, again.text.contains("The bank."))
        assertEquals(1, again.text.split(path).size - 1)
        assertEquals(1, again.text.split(quiet).size - 1)
    }

    // ---------- Just this moment ----------

    @Test fun momentIsTimeAloneAndTwoTapsMakeOne() {
        val (q1, id) = MovieNote.addMoment(emptyList(), 5025.4, 3, 1L, "m1")
        val h = q1.single()
        assertEquals("m1", id)
        assertEquals("", h.text)
        assertEquals(5025.4, h.startSec, 0.0)
        assertTrue(MovieNote.isMoment(h))
        // A second tap within a second keeps the first.
        val (q2, id2) = MovieNote.addMoment(q1, 5025.9, 3, 2L, "m2")
        assertEquals(q1, q2)
        assertEquals("m1", id2)
        // Even while a line is being said: a quote of that line does not stop it.
        val withLine = listOf(Highlight("q", 5024.0, 5027.0, "Words said now"))
        assertEquals(2, MovieNote.addMoment(withLine, 5025.0, 0, 1L, "m3").first.size)
        assertFalse(MovieNote.isMoment(withLine[0]))
        assertFalse(MovieNote.isMoment(Scenes.attach(emptyList(), null, 3.0, path, 0, 1L, "p").quotes.single()))
    }

    @Test fun momentInTheNoteIsItsTimeLinkThenYourNote() {
        val h = MovieNote.addMoment(emptyList(), 5025.0, 0, 1L, "m1").first.single()
        val bare = MovieNote.entry(movie(h), h, s)
        assertTrue(bare, bare.startsWith("- [1:23:45](obsitube://movie/heat?t=5025)"))
        assertTrue(bare, bare.trimEnd().endsWith("^hl-m1"))
        val noted = h.copy(note = "The look before the shot")
        val e = MovieNote.entry(movie(noted), noted, s)
        assertTrue(e, e.startsWith("- [1:23:45](obsitube://movie/heat?t=5025) The look before the shot"))
    }

    @Test fun momentGoesIntoAnExistingNoteBeforeItHasANote() {
        val q = Highlight("q1", 100.0, 103.0, "First line of the film.")
        val before = MovieNote.build(movie(q), s, "2026-12-19").markdown
        val h = MovieNote.addMoment(listOf(q), 5025.0, 0, 1L, "m1").first
        val m = movie(*h.toTypedArray())
        val merged = MovieNote.merge(before, m, s, MovieNote.build(m, s, "2026-12-19"), "").text
        assertEquals(1, merged.split("[1:23:45](obsitube://movie/heat?t=5025)").size - 1)
        // Written again: still once. Then your note goes onto the same line.
        assertEquals(merged, MovieNote.merge(merged, m, s, MovieNote.build(m, s, "2026-12-19"), "").text)
        val noted = movie(h[0], h[1].copy(note = "Why"))
        val withNote = MovieNote.merge(merged, noted, s, MovieNote.build(noted, s, "2026-12-19"), "").text
        assertTrue(withNote, withNote.contains("[1:23:45](obsitube://movie/heat?t=5025) Why"))
        assertEquals(1, withNote.split("^hl-m1").size - 1)
    }
}
