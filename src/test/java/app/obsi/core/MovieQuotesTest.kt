package app.obsi.core

import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.Transcripts
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieClock
import app.obsi.core.movie.MovieNote
import app.obsi.core.movie.MovieTitle
import app.obsi.core.movie.Movies
import app.obsi.core.movie.OpenSubtitles
import app.obsi.core.movie.QuoteFinder
import app.obsi.core.movie.movieTime
import app.obsi.core.movie.parseMovieTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieQuotesTest {
    @Test fun titlesFromFileNames() {
        assertEquals("The Dark Knight" to 2008, MovieTitle.clean("The.Dark.Knight.2008.1080p.BluRay.x264-GROUP.mkv"))
        assertEquals("2001 A Space Odyssey" to 1968, MovieTitle.clean("2001.A.Space.Odyssey.1968.REMASTERED.2160p.mkv"))
        assertEquals("Inception" to 2010, MovieTitle.clean("Inception (2010) [1080p] [YTS.MX]"))
        assertEquals("Heat" to 0, MovieTitle.clean("Heat 1080p WEBRip"))
        assertEquals("Good Will Hunting" to 0, MovieTitle.clean("Good Will Hunting"))
        assertEquals("Up" to 2009, MovieTitle.clean("Up_2009_720p.mp4"))
    }

    @Test fun times() {
        assertEquals("1:12:40", movieTime(4360.4))
        assertEquals("4:05", movieTime(245.0))
        assertEquals(4360.0, parseMovieTime("1:12:40")!!, 0.0)
        assertEquals(760.0, parseMovieTime("12:40")!!, 0.0)
        assertEquals(40.0, parseMovieTime("40")!!, 0.0)
        assertNull(parseMovieTime("1:x"))
        assertNull(parseMovieTime(""))
    }

    private fun movie() = Movie(id = "m", title = "Heat", startedAt = 0L)

    @Test fun clockRunsPausesAndSets() {
        var m = movie().copy(clockBase = 100.0, clockSince = 1_000L, clockKnown = true)
        assertEquals(110.0, MovieClock.now(m, 11_000L), 0.001)
        m = MovieClock.pause(m, 11_000L)
        assertEquals(110.0, MovieClock.now(m, 99_000L), 0.001)
        m = MovieClock.resume(m, 99_000L)
        assertEquals(115.0, MovieClock.now(m, 104_000L), 0.001)
        m = MovieClock.set(m, 3600.0, 104_000L)
        assertEquals(3601.0, MovieClock.now(m, 105_000L), 0.001)
    }

    private val srt = """
1
00:01:00,000 --> 00:01:03,000
Why do we fall, Bruce?

2
00:01:04,000 --> 00:01:07,000
So we can learn to pick ourselves up.

3
00:01:20,000 --> 00:01:23,000
You either die a hero,

4
00:01:23,500 --> 00:01:26,000
or you live long enough to see yourself become the villain.

5
00:20:00,000 --> 00:20:03,000
The night is darkest just before the dawn.

6
00:20:05,000 --> 00:20:08,000
And I promise you, the dawn is coming.
""".trimIndent()

    private val cues: List<Cue> by lazy { Transcripts.parseSubtitles(srt).cues }

    @Test fun heardWordsFindTheirLine() {
        // Room sound turned into words is rough: missing words, one wrong.
        val at = QuoteFinder.place("we can learn to pick ourselves up uh you either die a hero or you live long enough to see yourself become the villain", cues)
        assertNotNull(at)
        assertEquals(86.0, at!!, 0.5)
        val dawn = QuoteFinder.place("the night is darkest just before the dawn and i promise you the dawn is common", cues, shiftSec = 2.0)
        assertEquals(1210.0, dawn!!, 0.5)
    }

    @Test fun unrelatedWordsFindNothing() {
        assertNull(QuoteFinder.place("pass the salt please, the soup is cold tonight", cues))
        assertNull(QuoteFinder.place("hero", cues))
        assertNull(QuoteFinder.place("anything at all", emptyList()))
    }

    @Test fun cardShowsTheLinesBeforeTheMark() {
        val lines = QuoteFinder.around(cues, 86.0)
        assertEquals(listOf("Why do we fall, Bruce?", "So we can learn to pick ourselves up.", "You either die a hero,", "or you live long enough to see yourself become the villain."), lines.map { it.second })
        // With the subtitles 2 s late, the times move with them.
        assertEquals(62.0, QuoteFinder.around(cues, 86.0, 2.0).first().first, 0.001)
        // A mark in a gap still shows the lines just before it...
        assertTrue(QuoteFinder.around(cues, 200.0).isNotEmpty())
        // ...but not lines minutes away: the clock is off, so Find words is the way.
        assertTrue(QuoteFinder.around(cues, 900.0).isEmpty())
    }

    @Test fun wordsYouRememberFindTheLine() {
        fun first(q: String) = QuoteFinder.search(q, cues).firstOrNull()?.let { cues[it].text }
        assertEquals("You either die a hero,", first("die a hero"))
        // Words over two lines still find the first of them.
        assertEquals("You either die a hero,", first("hero live long"))
        assertEquals("The night is darkest just before the dawn.", first("darkest before dawn"))
        // A word still being typed: "villa" finds "villain".
        assertEquals("or you live long enough to see yourself become the villain.", first("become the villa"))
        assertTrue(QuoteFinder.search("pickles and jam", cues).isEmpty())
        assertTrue(QuoteFinder.search("", cues).isEmpty())
        // Only common words: still searched, so "you either" works.
        assertEquals("You either die a hero,", first("you either"))
    }

    @Test fun cardShowsMoreWhenAsked() {
        val near = QuoteFinder.around(cues, 1210.0)
        assertTrue(near.any { it.second == "The night is darkest just before the dawn." })
        val earlier = QuoteFinder.around(cues, 86.0, more = 30.0 to 0.0)
        assertTrue(earlier.size >= QuoteFinder.around(cues, 86.0).size)
        val later = QuoteFinder.around(cues, 1201.0, more = 0.0 to 30.0)
        assertTrue(later.any { it.second.startsWith("And I promise you") })
    }

    @Test fun quoteJoinsPickedLines() {
        val lines = QuoteFinder.around(cues, 86.0)
        val q = MovieNote.quote(lines, 2, 3, color = 1, nowMs = 5L)
        assertEquals("You either die a hero, or you live long enough to see yourself become the villain.", q.text)
        assertEquals(80.0, q.startSec, 0.001)
        assertEquals(1, q.color)
    }

    @Test fun noteHasOneQuoteBlockEach() {
        val m = movie().copy(
            title = "The Dark Knight", year = 2008, playerName = "Web Video Caster", subs = "OpenSubtitles · TDK",
            quotes = listOf(
                Highlight("b", 1200.0, 1205.0, "The night is darkest just before the dawn.", note = "Hope", color = 2),
                Highlight("a", 80.0, 84.0, "You either die a hero,\nor you live long enough to see yourself become the villain.", color = 0),
            ),
        )
        val md = MovieNote.markdown(m, "2026-12-18")
        assertEquals("The Dark Knight (2008)", MovieNote.fileName(m))
        assertTrue(md.startsWith("---\ntype: obsitube-movie\ntitle: \"The Dark Knight\"\nyear: 2008\nwatched: 2026-12-18\nwhere: \"Web Video Caster\"\n"))
        // In movie order, with the colour first and the time under each quote.
        val first = md.indexOf("> 🟡 You either die a hero,\n> or you live long enough")
        val second = md.indexOf("> 🟢 The night is darkest")
        assertTrue(first in 1 until second)
        assertTrue(md.contains("> — 1:20\n"))
        assertTrue(md.contains("> — 20:00\n\nHope\n"))
    }

    @Test fun quoteWithNoTimeGoesLastWithNoTime() {
        val m = movie().copy(quotes = listOf(
            Highlight("x", -1.0, -1.0, "Typed by hand", color = 0),
            Highlight("y", 30.0, 31.0, "Timed line", color = 0),
        ))
        val md = MovieNote.markdown(m, "2026-12-18")
        assertTrue(md.indexOf("Timed line") < md.indexOf("Typed by hand"))
        assertTrue(md.contains("> — 0:30\n"))
        assertTrue(!md.contains("> — 0:00"))
        assertTrue(!md.contains("-0:"))
    }

    @Test fun fileNameDropsCharactersObsidianRejects() {
        assertEquals("Mission Impossible  Fallout", MovieNote.fileName(movie().copy(title = "Mission: Impossible / Fallout")))
    }

    @Test fun openSubtitlesSearchAndLink() {
        val json = """{"total_count":1,"data":[{"id":"1","type":"subtitle","attributes":{"language":"en","download_count":120345,
            "release":"The.Dark.Knight.2008.1080p.BluRay","files":[{"file_id":4321,"file_name":"tdk.srt"}],
            "feature_details":{"title":"The Dark Knight","movie_name":"2008 - The Dark Knight","year":2008}}},
            {"id":"2","attributes":{"files":[]}}]}"""
        val hits = OpenSubtitles.parseSearch(json)
        assertEquals(1, hits.size)
        assertEquals(4321L, hits[0].fileId)
        assertEquals(2008, hits[0].year)
        assertEquals(120345, hits[0].downloads)
        assertEquals("https://dl.example/x.srt", OpenSubtitles.parseLink("""{"link":"https://dl.example/x.srt","remaining":4}"""))
        assertNull(OpenSubtitles.parseLink("""{"message":"quota"}"""))
        assertTrue(OpenSubtitles.parseSearch("not json").isEmpty())
    }

    @Test fun subtitleBytesInEitherEncoding() {
        assertEquals("Café", OpenSubtitles.text(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Café".toByteArray()))
        assertEquals("Café", OpenSubtitles.text("Café".toByteArray(charset("windows-1252"))))
    }

    @Test fun moviesFileReadsOld() {
        val text = """{"movies":[{"id":"x","title":"Heat","startedAt":5,"marks":[{"id":"k","at":9}]}]}"""
        val f = Movies.json.decodeFromString(app.obsi.core.movie.MovieFile.serializer(), text)
        assertEquals("Heat", f.movies.single().title)
        assertEquals(-1.0, f.movies.single().marks.single().posSec, 0.0)
        assertTrue(f.settings.suggest)
    }

    @Test fun lineJustHeardIsTheOneSaid() {
        val c = listOf(Cue(10.0, 3.0, "First line."), Cue(14.0, 2.0, "Second line."), Cue(40.0, 2.0, "Far later."))
        assertEquals(0, QuoteFinder.lineAt(c, 11.5))
        // Tapped just after the next line began: you meant the one before.
        assertEquals(0, QuoteFinder.lineAt(c, 14.5))
        assertEquals(1, QuoteFinder.lineAt(c, 15.5))
        // A few seconds of quiet after a line still means that line.
        assertEquals(1, QuoteFinder.lineAt(c, 20.0))
        // Long quiet: nothing was just said.
        assertEquals(null, QuoteFinder.lineAt(c, 30.0))
        assertEquals(null, QuoteFinder.lineAt(c, 5.0))
        // The line-up moves every line.
        assertEquals(0, QuoteFinder.lineAt(c, 21.5, shiftSec = 10.0))
        assertEquals("Second line.", QuoteFinder.lineText(c, 1))
    }
}
