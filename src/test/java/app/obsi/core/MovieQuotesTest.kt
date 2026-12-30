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
import app.obsi.core.movie.Tmdb
import app.obsi.core.movie.Wyzie
import app.obsi.core.movie.movieTime
import app.obsi.core.movie.parseMovieTime
import app.obsi.core.movie.MovieShelf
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
        // The properties every Obsi note has, written the shared way (NoteKit), the movie's first.
        assertTrue(md.startsWith("---\ntype: \"obsitube-movie\"\ntitle: \"The Dark Knight\"\nyear: 2008\nwatched: 2026-12-18\nwhere: \"Web Video Caster\"\n"))
        assertTrue(md.contains("\nobsi_id: \"obsitube:movie:m\"\napp: \"ObsiTube\"\nhighlights: 2\n"))
        // In movie order, in the Obsi highlight shape: marked words with the colour first, the time as a link, the id last.
        val first = md.indexOf("> ==🟡You either die a hero, or you live long enough")
        val second = md.indexOf("> ==🟢The night is darkest")
        assertTrue(first in 1 until second)
        assertTrue(md.contains("> [1:20](obsitube://movie/m?t=80)\n\n^hl-a\n"))
        assertTrue(md.contains("> [20:00](obsitube://movie/m?t=1200)\n\nHope\n\n^hl-b"))
    }

    @Test fun quoteWithNoTimeGoesLastWithNoTime() {
        val m = movie().copy(quotes = listOf(
            Highlight("x", -1.0, -1.0, "Typed by hand", color = 0),
            Highlight("y", 30.0, 31.0, "Timed line", color = 0),
        ))
        val md = MovieNote.markdown(m, "2026-12-18")
        assertTrue(md.indexOf("Timed line") < md.indexOf("Typed by hand"))
        assertTrue(md.contains("> [0:30](obsitube://movie/m?t=30)\n"))
        // No time: the link opens the movie, after the words, as ObsiRead writes it.
        assertTrue(md.contains("> ==🟡Typed by hand== [↗](obsitube://movie/m)\n"))
        assertTrue(!md.contains("[0:00]"))
        assertTrue(!md.contains("-0:"))
    }

    @Test fun fileNameDropsCharactersObsidianRejects() {
        assertEquals("Mission Impossible Fallout", MovieNote.fileName(movie().copy(title = "Mission: Impossible / Fallout")))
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

    @Test fun aWebsiteNameIsNotAMovie() {
        // Web Video Caster showed this on a real phone.
        assertTrue(MovieTitle.isSite("Flixer - Watch Movies & TV Sho flixer.gd", "Web Video Caster"))
        assertTrue(MovieTitle.isSite("Web Video Caster", "Web Video Caster"))
        assertTrue(MovieTitle.isSite("", "VLC"))
        assertTrue(MovieTitle.isSite("https://example.com/watch?v=1"))
        assertEquals(false, MovieTitle.isSite("Ex Machina (2014)", "Web Video Caster"))
        assertEquals(false, MovieTitle.isSite("Mr. Smith Goes to Washington", "VLC"))
        assertEquals(false, MovieTitle.isSite("The.Dark.Knight.2008.1080p.BluRay.x264.mkv", "VLC"))
        assertEquals("Web Video Caster", MovieTitle.name("flixer.gd", "Web Video Caster"))
        assertEquals("Ex Machina", MovieTitle.name("Ex Machina", "Web Video Caster"))
    }

    @Test fun tmdbAnswerGivesFilmsAndTheSureOne() {
        val json = """{"page":1,"results":[{"id":264660,"title":"Ex Machina","original_title":"Ex Machina","release_date":"2015-01-21"},
            {"id":1,"title":"Ex Machina 2","release_date":""},{"title":"no id"}],"total_results":3}"""
        val l = Tmdb.parse(json)
        assertEquals(2, l.size)
        assertEquals(Tmdb.Film(264660, "Ex Machina", 2015, "Ex Machina"), l[0])
        assertEquals(0, l[1].year)
        assertEquals(264660, Tmdb.sure(l, "ex machina", 0)?.id)
        assertEquals(264660, Tmdb.sure(l, "Ex Machina", 2015)?.id)
        // A different year, or only part of the name, is not sure.
        assertNull(Tmdb.sure(l, "Ex Machina", 1999))
        assertNull(Tmdb.sure(l, "Machina", 0))
        assertTrue(Tmdb.parse("not json").isEmpty())
    }

    @Test fun wyzieAnswerGivesSrtFiles() {
        val one = """{"id":"1","url":"https://sub.wyzie.io/c/a/id/1?format=srt","format":"srt","language":"en","release":"The.Martian.2015.1080p","downloadCount":48213}"""
        val vtt = """{"id":"2","url":"https://sub.wyzie.io/c/a/id/2","format":"ass","language":"en","release":"x"}"""
        val l = Wyzie.parse("[$one,$vtt]")
        assertEquals(1, l.size)
        assertEquals("The.Martian.2015.1080p", l[0].release)
        assertEquals(48213, l[0].downloads)
        // One object alone, not in a list, still counts.
        assertEquals(1, Wyzie.parse(one).size)
        assertTrue(Wyzie.parse("""{"code":404,"message":"No subtitles found"}""").isEmpty())
    }

    @Test fun zippedSubtitlesAreOpened() {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("readme.txt")); z.write("hi".toByteArray()); z.closeEntry()
            z.putNextEntry(java.util.zip.ZipEntry("Movie.srt")); z.write("1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray()); z.closeEntry()
        }
        assertEquals("1\n00:00:01,000 --> 00:00:02,000\nHello\n", String(Wyzie.unzip(out.toByteArray())!!))
        assertNull(Wyzie.unzip("1\n00:00:01,000".toByteArray()))
    }

    @Test fun noteCarriesTheTmdbNumber() {
        val m = Movie(id = "m", title = "Ex Machina", year = 2015, startedAt = 0L, tmdbId = 264660)
        val md = MovieNote.markdown(m, "2026-12-18")
        assertTrue(md.contains("\ntmdb_id: 264660\n"))
        assertTrue(!MovieNote.markdown(m.copy(tmdbId = 0), "2026-12-18").contains("tmdb_id"))
    }

    @Test fun reelKeyIsReadOnlyWhenPlain() {
        assertEquals("abc123", app.obsi.core.movie.ReelLink.keyIn("""{"keyMode":"plain","keysPlain":{"tmdb":" abc123 "}}"""))
        assertEquals("", app.obsi.core.movie.ReelLink.keyIn("""{"keyMode":"encrypted","keysPlain":null,"keyBlob":{"x":1}}"""))
        assertEquals("", app.obsi.core.movie.ReelLink.keyIn("not json"))
    }

    @Test fun tmdbDetailsGiveTheFilmAndItsUsRating() {
        val json = """{"id":78,"title":"Blade Runner","release_date":"1982-06-25","runtime":117,"overview":"A cop hunts replicants.",
            "poster_path":"/p.jpg","imdb_id":"tt0083658","genres":[{"id":878,"name":"Science Fiction"},{"id":18,"name":"Drama"}],
            "release_dates":{"results":[{"iso_3166_1":"GB","release_dates":[{"certification":"15"}]},
                                        {"iso_3166_1":"US","release_dates":[{"certification":""},{"certification":"R"}]}]}}"""
        val f = app.obsi.core.movie.Tmdb.parseDetails(json)!!
        assertEquals(78, f.tmdbId); assertEquals("tt0083658", f.imdbId); assertEquals(1982, f.year)
        assertEquals(117, f.runtime); assertEquals("R", f.cert); assertEquals(listOf("Science Fiction", "Drama"), f.genres)
        assertEquals("https://image.tmdb.org/t/p/w342/p.jpg", app.obsi.core.movie.Tmdb.poster(f.poster))
        assertNull(app.obsi.core.movie.Tmdb.parseDetails("{}"))
    }

    @Test fun imdbGuideIsReadFromItsAnswer() {
        val json = """{"data":{"title":{"parentsGuide":{"categories":[
            {"category":{"id":"NUDITY","text":"Sex & Nudity"},"severity":{"text":"Mild"},
             "guideItems":{"edges":[{"node":{"text":{"plainText":"A kiss."}}}]}},
            {"category":{"id":"VIOLENCE","text":"Violence & Gore"},"severity":{"text":"severe"},
             "guideItems":{"edges":[{"node":{"text":{"plainText":"A man is shot."}}},{"node":{"text":{"plainText":"Blood."}}}]}},
            {"category":{"id":"PROFANITY","text":"Profanity"},"severity":null,"guideItems":{"edges":[]}}]}}}}"""
        val g = app.obsi.core.movie.ParentsGuide.parse(json)
        assertEquals(listOf("Sex & Nudity", "Violence & Gore"), g.map { it.title })
        assertEquals("Severe", g[1].level); assertEquals(3, g[1].rank); assertEquals(2, g[1].notes.size)
        assertEquals("Violence", g[1].short); assertEquals("Sex", g[0].short)
        val page = """<html><script id="__NEXT_DATA__" type="application/json">$json</script></html>"""
        assertEquals(2, app.obsi.core.movie.ParentsGuide.fromPage(page).size)
        assertTrue(app.obsi.core.movie.ParentsGuide.parse("nope").isEmpty())
    }

    @Test fun noteCarriesTheFilmFacts() {
        val f = app.obsi.core.movie.FilmInfo(tmdbId = 78, imdbId = "tt0083658", cert = "R", runtime = 117)
        val md = MovieNote.markdown(Movie(id = "m", title = "Blade Runner", year = 1982, startedAt = 0L, tmdbId = 78, film = f), "2026-12-18")
        assertTrue(md.contains("\nimdb_id: \"tt0083658\"\n")); assertTrue(md.contains("\nrated: \"R\"\n")); assertTrue(md.contains("\nruntime: 117\n"))
    }

    @Test fun noteCarriesYourVerdictForReel() {
        val m = Movie(id = "m", title = "Blade Runner", startedAt = 0L, rating = 4.5, liked = true, review = "Rain and neon.",
            quotes = listOf(app.obsi.core.data.Highlight(id = "h", startSec = 6002.0, endSec = 6004.0, text = "Wake up. Time to die.", color = 0, createdAt = 0L)))
        val md = MovieNote.markdown(m, "2026-12-18")
        assertTrue(md.contains("\nrating: 4.5\n")); assertTrue(md.contains("\nliked: true\n"))
        assertTrue(md.indexOf("## Review\n\nRain and neon.") in 0 until md.indexOf("Wake up. Time to die."))
        assertTrue(MovieNote.markdown(m.copy(rating = 4.0), "2026-12-18").contains("\nrating: 4\n"))
        assertTrue(!MovieNote.markdown(m.copy(rating = 0.0, liked = false, review = ""), "2026-12-18").contains("rating:"))
    }

    private val reelNote = """tmdb_id: 530915
type: film
title: "1917"
year: 2019
director:
  - "[[Movies/People/Sam Mendes|Sam Mendes]]"
runtime: 119
genres:
  - War
  - Drama
overview: At the height of the First World War, two soldiers must cross enemy territory.
certification: R
imdb_id: tt8579674
poster: Movies/_posters/530915.jpg
status: watched
watched:
  - date: 2026-08-21
    rewatch: false
    rating: 4
rating: 4
last_watched_date: 2026-08-21
watch_count: 1
"""

    @Test fun reelNoteIsReadFromItsFrontmatter() {
        val t = app.obsi.core.movie.ReelLibrary.parse("Movies/1917 (2019).md", 5L, reelNote, mapOf("Movies/_posters/530915.jpg" to "content://p"))!!
        assertEquals(530915, t.tmdbId); assertEquals("1917", t.title); assertEquals(2019, t.year); assertEquals(4.0, t.rating, 0.0)
        assertEquals(listOf("War", "Drama"), t.genres); assertEquals(listOf("Sam Mendes"), t.director); assertEquals("R", t.cert)
        assertEquals("content://p", t.poster); assertEquals("2026-08-21", t.lastWatched); assertEquals(1, t.watchCount); assertEquals(119, t.runtime)
        assertNull(app.obsi.core.movie.ReelLibrary.parse("x.md", 0L, "title: Not a film\n"))
    }

    @Test fun shelfJoinsReelAndThisApp() {
        val reel = app.obsi.core.movie.ReelLibrary.parse("Movies/1917 (2019).md", 5L, reelNote)!!
        val wish = reel.copy(path = "Movies/Dune.md", tmdbId = 438631, title = "Dune", year = 2021, status = "watchlist", rating = 0.0, lastWatched = "", watchCount = 0)
        val dec = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse("2026-12-18")!!.time
        val here = Movie(id = "a", title = "1917", year = 2019, startedAt = dec, endedAt = dec + 1, tmdbId = 530915, rating = 5.0)
        val dune = Movie(id = "b", title = "Dune", year = 2021, startedAt = dec, endedAt = dec + 1, tmdbId = 438631, rating = 3.5)
        val only = Movie(id = "c", title = "Heat", year = 1995, startedAt = dec, endedAt = dec + 1,
            quotes = listOf(app.obsi.core.data.Highlight("h", 1.0, 2.0, "Don't let yourself get attached.")))
        val shelf = MovieShelf.build(listOf(reel, wish), listOf(here, dune, only))
        assertEquals(3, shelf.size)
        val w = shelf.first { it.title == "1917" }
        assertEquals(5.0, w.rating, 0.0); assertEquals(2, w.watchCount); assertEquals("2026-12-18", w.last)
        val d = shelf.first { it.title == "Dune" }
        assertEquals("watched", d.status); assertTrue(d.on(MovieShelf.Tab.WATCHED)); assertTrue(!d.on(MovieShelf.Tab.WATCHLIST))
        val h = shelf.first { it.title == "Heat" }
        assertTrue(h.on(MovieShelf.Tab.QUOTES)); assertEquals(1, h.quotes)
        val sorted = MovieShelf.sort(shelf + MovieShelf.build(listOf(wish.copy(path = "Movies/Old.md", tmdbId = 1, title = "Old", status = "watched", lastWatched = "2020-01-01")), emptyList()))
        assertEquals("Old", sorted.last().title)
    }

    @Test fun frontmatterReadsListsAndQuotes() {
        val fm = app.obsi.core.movie.Frontmatter.read("a: \"x \\\"y\\\"\"\nb: [one, 'two']\nc:\n  - 1\n  - date: 2\nd: plain\n")
        assertEquals("x \"y\"", fm.str("a")); assertEquals(listOf("one", "two"), fm.list("b")); assertEquals(listOf("1"), fm.list("c")); assertEquals("plain", fm.str("d"))
    }

    @Test fun watchlistChangesShowAtOnceAndGoToReel() {
        val reel = app.obsi.core.movie.ReelLibrary.parse("Movies/1917 (2019).md", 5L, reelNote)!!
        val wish = reel.copy(path = "Movies/Dune.md", tmdbId = 438631, title = "Dune", status = "watchlist", rating = 0.0, lastWatched = "", watchCount = 0)
        val want = app.obsi.core.movie.Want(603, "The Matrix", 1999, "/m.jpg")
        val shelf = MovieShelf.build(listOf(reel, wish), emptyList(), listOf(want), dropped = listOf(438631))
        assertTrue(shelf.first { it.tmdbId == 603 }.on(MovieShelf.Tab.WATCHLIST))
        assertTrue(!shelf.first { it.tmdbId == 438631 }.on(MovieShelf.Tab.WATCHLIST))
        assertTrue(!shelf.first { it.tmdbId == 438631 }.on(MovieShelf.Tab.WATCHED))
        val md = app.obsi.core.movie.WatchlistNote.markdown(listOf(want), listOf(438631), "2026-12-18")
        assertTrue(md.contains("\ntype: obsitube-watchlist\n")); assertTrue(md.contains("\nwant: [603]\n")); assertTrue(md.contains("\ndropped: [438631]\n"))
        assertEquals(603, MovieShelf.found(app.obsi.core.movie.FilmInfo(tmdbId = 603, title = "The Matrix")).tmdbId)
    }

    @Test fun reelHistorySeasonsAndDetailsAreRead() {
        val yaml = """
tmdb_id: 438631
type: film
title: Dune
year: 2021
cast:
  - "[[Movies/People/Timothée Chalamet|Timothée Chalamet]]"
characters: [Paul Atreides]
providers: [Max]
imdb_rating: 8.0
rotten_tomatoes: 83%
watched:
  - date: 2024-03-11
    rating: 4.5
    rewatch: false
  - {date: 2025-01-02, rating: 5, rewatch: true}
""".trimStart()
        val t = app.obsi.core.movie.ReelLibrary.parse("Movies/Dune (2021).md", 1L, yaml)!!
        assertEquals(listOf("2024-03-11", "2025-01-02"), t.viewings.map { it.date })
        assertEquals(4.5, t.viewings[0].rating, 0.0); assertTrue(t.viewings[1].rewatch)
        assertEquals(listOf("Timothée Chalamet"), t.cast); assertEquals(listOf("Paul Atreides"), t.characters)
        assertEquals(8.0, t.imdbRating, 0.0); assertEquals(83, t.tomatoes); assertEquals(listOf("Max"), t.providers)
        val tv = app.obsi.core.movie.ReelLibrary.parse("Series/BB.md", 1L, "tmdb_id: 1396\ntype: tv\ntitle: BB\nseasons:\n  - n: 1\n    watched: \"1-5,7\"\n    total: 7\n    rating: 4.5\n  - {n: 2, watched: \"\", total: 13}\n")!!
        assertEquals(2, tv.seasons.size); assertEquals(6, tv.seasons[0].seen); assertEquals(7, tv.seasons[0].total); assertEquals(0, tv.seasons[1].seen)
    }

    @Test fun reelReviewsAreReadFromHeadings() {
        val note = "---\ntitle: Dune\n---\n\n## Notes\n\nmine\n\n## 11 Mar 2024 · ★★★★½\nThe desert holds up.\n\n## 2 Jan 2025 Â· ★★★★★\nBetter again.\n"
        val r = app.obsi.core.movie.ReelLibrary.reviews(note)
        assertEquals(listOf("2025-01-02", "2024-03-11"), r.map { it.date })
        assertEquals(5.0, r[0].rating, 0.0); assertEquals(4.5, r[1].rating, 0.0); assertEquals("The desert holds up.", r[1].text)
    }

    @Test fun shelfSortsEachWayWithMissingLast() {
        val base = app.obsi.core.movie.ReelLibrary.parse("Movies/1917 (2019).md", 5L, reelNote)!!
        val a = base.copy(path = "a", tmdbId = 1, title = "The Alpha", rating = 3.0, year = 2001)
        val b = base.copy(path = "b", tmdbId = 2, title = "Beta", rating = 0.0, year = 1999)
        val c = base.copy(path = "c", tmdbId = 3, title = "Gamma", rating = 5.0, year = 0)
        val shelf = MovieShelf.build(listOf(a, b, c), emptyList())
        assertEquals(listOf("Gamma", "The Alpha", "Beta"), MovieShelf.sort(shelf, MovieShelf.Sort.RATING, true).map { it.title })
        assertEquals(listOf("The Alpha", "Gamma", "Beta"), MovieShelf.sort(shelf, MovieShelf.Sort.RATING, false).map { it.title })
        assertEquals(listOf("The Alpha", "Beta", "Gamma"), MovieShelf.sort(shelf, MovieShelf.Sort.TITLE, false).map { it.title })
        assertEquals(listOf("Beta", "The Alpha", "Gamma"), MovieShelf.sort(shelf, MovieShelf.Sort.YEAR, false).map { it.title })
        // By IMDb rating: highest first, a film with no rating last.
        val imdb = mapOf("Beta" to 8.1, "Gamma" to 6.4)
        assertEquals(listOf("Beta", "Gamma", "The Alpha"), MovieShelf.sort(shelf, MovieShelf.Sort.IMDB, true) { imdb[it.title] ?: 0.0 }.map { it.title })
    }

    @Test fun aRatingMadeHereShowsOnReelsViewing() {
        val reel = app.obsi.core.movie.ReelLibrary.parse("Movies/1917 (2019).md", 5L, reelNote)!!
            .copy(viewings = listOf(app.obsi.core.movie.Viewing("2026-08-21", 3.0)))
        val aug = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse("2026-08-21")!!.time + 43_200_000L
        val here = Movie(id = "v", title = "1917", year = 2019, startedAt = aug, endedAt = aug + 1, tmdbId = 530915, rating = 4.5)
        val item = MovieShelf.build(listOf(reel), listOf(here)).single()
        assertEquals(1, item.viewings.size); assertEquals(4.5, item.viewings[0].rating, 0.0); assertEquals(1, item.watchCount)
    }
}
