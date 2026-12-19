package app.obsi.core

import app.obsi.core.data.AppSettings
import app.obsi.core.data.Highlight
import app.obsi.core.movie.Movie
import app.obsi.core.movie.MovieNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Movie notes are made and merged by the same code as every other Obsi note (NoteKit, NoteMerge), and come out in
 * the shape Clips reads.
 */
class MovieNoteMergeTest {
    private val a = Highlight("a1", 80.0, 84.0, "You either die a hero, or you live long enough to see yourself become the villain.", color = 0)
    private val b = Highlight("b2", 1200.0, 1205.0, "The night is darkest just before the dawn.", note = "Hope", color = 2, tags = listOf("hope"))
    private val c = Highlight("c3", 3000.0, 3004.0, "Why so serious, my friend?", color = 1)
    private fun movie(vararg q: Highlight, review: String = "") =
        Movie(id = "tdk", title = "The Dark Knight", year = 2008, startedAt = 0L, review = review, quotes = q.toList())

    private val s = AppSettings()
    private fun fresh(m: Movie) = MovieNote.markdown(m, "2026-12-18")
    /** The merge as the app runs it: the note built the shared way, then merged into [existing]. */
    private fun merge(existing: String, m: Movie, today: String = "2026-12-18", lastReview: String = "") =
        MovieNote.merge(existing, m, s, MovieNote.build(m, s, "2026-12-18", today), lastReview)

    /** A note as versions before 2.9x wrote it: "> 🟡 words", "> — 1:20", the note and tags as their own paragraphs. */
    private val oldNote = """---
type: obsitube-movie
title: "The Dark Knight"
year: 2008
quotes: 2
updated: 2026-12-01
tags:
  - movie
  - batman
mood: dark
---

## Review

Loved it. My own words.

> 🟡 You either die a hero,
> or you live long enough to see yourself become the villain.
> — 1:20

> 🟢 The night is darkest just before the dawn.
> — 20:00

Hope

#hope

A paragraph I wrote myself in Obsidian.
"""

    private fun count(s: String, part: String) = s.split(part).size - 1

    @Test fun aFilmNoteHasTheSharedShape() {
        val m = Movie(
            id = "tdk", title = "The Dark Knight", year = 2008, startedAt = 0L, tmdbId = 155, playerName = "Web Video Caster",
            subs = "OpenSubtitles · TDK", rating = 4.5, liked = true, review = "Rain.", quotes = listOf(b, a),
        )
        val want = """---
type: "obsitube-movie"
title: "The Dark Knight"
year: 2008
tmdb_id: 155
watched: 2026-12-18
rating: 4.5
liked: true
where: "Web Video Caster"
subtitles: "OpenSubtitles · TDK"
quotes: 2
tags:
  - "movie"
obsi_id: "obsitube:movie:tdk"
app: "ObsiTube"
highlights: 2
updated: 2026-12-19
---

## Review

Rain.

> ==🟡You either die a hero, or you live long enough to see yourself become the villain.==
> [1:20](obsitube://movie/tdk?t=80)

^hl-a1

> ==🟢The night is darkest just before the dawn.==
> [20:00](obsitube://movie/tdk?t=1200)

Hope #hope

^hl-b2
"""
        assertEquals(want, MovieNote.markdown(m, "2026-12-18", "2026-12-19"))
        // Each quote is exactly the block every Obsi app writes for a highlight.
        val video = app.obsi.core.obsidian.NoteKit.entry(b, m.quotes, s.copy(highlightFormat = "> {text}\n> [{time}]({link})"), "20:00", "obsitube://movie/tdk?t=1200")
        assertTrue(want.contains(video))
    }

    @Test fun anEpisodeNoteIsItsOwnKind() {
        val m = Movie(id = "e1", title = "Monk", startedAt = 0L, tmdbId = 1695, show = true, season = 3, episode = 4, episodeName = "Mr. Monk Gets Cabin Fever")
        val t = fresh(m)
        assertTrue(t.contains("type: \"obsitube-episode\"\n"))
        assertTrue(t.contains("obsi_id: \"obsitube:movie:e1\"\n"))
        assertTrue(t.contains("tags:\n  - \"series\"\n"))
    }

    @Test fun theContextGoesInItsCalloutAfterYourNote() {
        val withContext = b.copy(headline = "Harvey's hope", about = "Harvey Dent says it at dinner with Bruce and Rachel.")
        val t = fresh(movie(a, withContext))
        assertTrue(t.contains(
            "> [20:00](obsitube://movie/tdk?t=1200)\n\nHope #hope\n\n> [!context] Harvey's hope\n> Harvey Dent says it at dinner with Bruce and Rachel.\n\n^hl-b2\n"
        ))
        // Clips reads your note, not the context, as the note.
        val clip = clips(t).single { it.where == "20:00" }
        assertEquals("Hope", clip.note)
        assertEquals(listOf("hope"), clip.tags)

        // Context made later lands in the quote's block, once, and your own paragraph stays.
        val mine = fresh(movie(a, b)).replace("Hope #hope", "Hope #hope\n\nMy own line.")
        val merged = merge(mine, movie(a, withContext)).text
        assertEquals(1, count(merged, "[!context]"))
        assertEquals(1, count(merged, "The night is darkest"))
        assertTrue(merged.contains("Hope #hope\n\nMy own line.\n\n> [!context] Harvey's hope"))
    }

    @Test fun anOldNoteConvertsOnceWithNoDuplicatesAndKeepsYourText() {
        val m = movie(a, b, review = "Loved it. My own words.")
        val r = merge(oldNote, m, today = "2026-12-19")
        val t = r.text
        assertTrue(r.changed)
        assertEquals(1, count(t, "You either die a hero"))
        assertEquals(1, count(t, "The night is darkest"))
        assertEquals(1, count(t, "\nHope"))
        assertTrue(t.contains("> ==🟡You either die a hero, or you live long enough to see yourself become the villain.==\n> [1:20](obsitube://movie/tdk?t=80)\n\n^hl-a1"))
        assertTrue(t.contains("> ==🟢The night is darkest just before the dawn.==\n> [20:00](obsitube://movie/tdk?t=1200)\n\nHope #hope\n\n^hl-b2\n"))
        assertFalse(t.contains("> — "))
        // Your own words, your Review, your property and your tag stay. Your paragraph stands after the quote's block.
        assertTrue(t.contains("^hl-b2\n\nA paragraph I wrote myself in Obsidian.\n"))
        assertTrue(t.contains("## Review\n\nLoved it. My own words."))
        assertTrue(t.contains("\nmood: dark\n"))
        assertTrue(t.contains("  - batman\n"))
        // It gets what every Obsi note has.
        assertTrue(t.contains("\nobsi_id: \"obsitube:movie:tdk\"\n"))
        assertTrue(t.contains("\napp: \"ObsiTube\"\n"))
        assertTrue(t.contains("\nhighlights: 2\n"))
        assertTrue(t.contains("\nupdated: 2026-12-19\n"))
        assertEquals(1, count(t, "\n---\n"))
        // A second write changes nothing.
        val again = merge(t, m, today = "2026-12-19", lastReview = m.review)
        assertFalse(again.changed)
        assertEquals(t, again.text)
        // The converted quotes read as Obsi quotes (the text before your closing paragraph, which Clips would add to the last note).
        assertClipsRead(t.substringBefore("A paragraph I wrote"), mapOf("hl-a1" to Triple("1:20", "", emptyList()), "hl-b2" to Triple("20:00", "Hope", listOf("hope"))))
    }

    @Test fun anOldNoteWhoseNoteYouChangedKeepsYourParagraph() {
        val m = movie(a, b.copy(note = "Hope, says Harvey."))
        val t = merge(oldNote, m).text
        assertEquals(1, count(t, "The night is darkest"))
        // The app's note is in the block; the paragraph the old version wrote stays as yours, never lost.
        assertTrue(t.contains("Hope, says Harvey. #hope"))
        assertTrue(t.contains("\nHope\n"))
    }

    @Test fun theNoteReadsWithClipsRules() {
        val m = movie(a, b, c.copy(color = -1, tags = listOf("joker")), Highlight("d4", -1.0, -1.0, "Typed by hand, no time known.", color = 4))
        val t = fresh(m)
        assertClipsRead(t, mapOf(
            "hl-a1" to Triple("1:20", "", emptyList()),
            "hl-b2" to Triple("20:00", "Hope", listOf("hope")),
            "hl-c3" to Triple("50:00", "", listOf("joker")),
        ), extra = 1)
        val d = clips(t).single { it.format == "obsiread" }
        assertEquals("obsitube://movie/tdk", d.link)
        assertEquals("Typed by hand, no time known.", d.text)
        // Each quote's block ends with its own id line.
        for (id in listOf("hl-a1", "hl-b2", "hl-c3", "hl-d4")) assertEquals(1, count(t, "\n^$id\n"))
    }

    @Test fun aNewQuoteGoesInMovieOrder() {
        val t = merge(fresh(movie(a, c)), movie(a, b, c)).text
        assertTrue(t.indexOf("You either die") < t.indexOf("The night is darkest"))
        assertTrue(t.indexOf("The night is darkest") < t.indexOf("Why so serious"))
        assertEquals(1, count(t, "^hl-b2"))
        assertTrue(t.contains("\nquotes: 3\n"))
        assertTrue(t.contains("\nhighlights: 3\n"))
    }

    @Test fun aQuoteEditedInTheAppIsUpdatedInPlace() {
        val first = fresh(movie(a, b, c))
        // You add a line of your own under the quote in Obsidian…
        val mine = first.replace("Hope #hope", "Hope #hope\n\nThis is the line Harvey says.")
        // …and change the quote's colour and tags in the app.
        val edited = b.copy(color = 3, tags = listOf("hope", "harvey"))
        val t = merge(mine, movie(a, edited, c)).text
        assertTrue(t.contains("> ==🔵The night is darkest just before the dawn.==\n> [20:00](obsitube://movie/tdk?t=1200)\n\nHope #hope #harvey\n\nThis is the line Harvey says.\n\n^hl-b2"))
        assertEquals(1, count(t, "The night is darkest"))
        assertTrue(t.indexOf("You either die") < t.indexOf("The night is darkest") && t.indexOf("The night is darkest") < t.indexOf("Why so serious"))
    }

    @Test fun aQuoteDeletedInTheAppGoesOnlyWhenYouNeverTouchedIt() {
        val first = fresh(movie(a, b, c))
        val gone = merge(first, movie(a, b)).text
        assertFalse(gone.contains("Why so serious"))
        assertFalse(gone.contains("^hl-c3"))
        assertFalse(gone.contains("\n\n\n"))

        val touched = first.replace("Why so serious, my friend?==\n> [50:00](obsitube://movie/tdk?t=3000)",
            "Why so serious, my friend?==\n> [50:00](obsitube://movie/tdk?t=3000)\n\nThe Joker, of course.")
        val kept = merge(touched, movie(a, b)).text
        assertTrue(kept.contains("Why so serious"))
        assertTrue(kept.contains("The Joker, of course."))
    }

    @Test fun reviewYouEditedIsKeptAndTheAppsChangeLandsWhenYouDidNot() {
        val first = fresh(movie(a, review = "Good."))
        val app = merge(first, movie(a, review = "Great, on a second look."), lastReview = "Good.").text
        assertTrue(app.contains("## Review\n\nGreat, on a second look.\n"))
        assertEquals(1, count(app, "## Review"))
        val mine = app.replace("Great, on a second look.", "Great. Heath Ledger!")
        val t = merge(mine, movie(a, review = "Great, on a second look."), lastReview = "Great, on a second look.").text
        assertTrue(t.contains("## Review\n\nGreat. Heath Ledger!\n"))
    }

    @Test fun aReviewWrittenLaterGoesOnTopAndOneYouTookOutStaysOut() {
        val t = merge(fresh(movie(a)), movie(a, review = "Rain and neon.")).text
        assertTrue(t.indexOf("## Review\n\nRain and neon.\n") in 0 until t.indexOf("You either die"))
        val without = t.replace("## Review\n\nRain and neon.\n\n", "")
        val again = merge(without, movie(a, review = "Rain and neon."), lastReview = "Rain and neon.")
        assertFalse(again.text.contains("## Review"))
    }

    @Test fun aWatchTakenBackLeavesTheNote() {
        val m = movie(a).copy(rating = 4.0)
        val first = fresh(m)
        assertTrue(first.contains("\nwatched: 2026-12-18\n") && first.contains("\nrating: 4\n"))
        // Your own property stays; the movie's own ones it no longer has go, so Reel takes the watch out of its history.
        val mine = first.replace("\nquotes: 1\n", "\nquotes: 1\nmood: dark\n")
        val t = merge(mine, m.copy(counted = false, rating = 0.0)).text
        assertFalse(t.contains("watched:"))
        assertFalse(t.contains("rating:"))
        assertTrue(t.contains("\nmood: dark\n"))
    }

    @Test fun aChangedRatingReplacesTheOldOne() {
        val t = merge(fresh(movie(a).copy(rating = 3.0)), movie(a).copy(rating = 4.5)).text
        assertTrue(t.contains("\nrating: 4.5\n"))
        assertEquals(1, count(t, "rating:"))
    }

    @Test fun aNoteMergedWithNothingNewIsLeftAlone() {
        val m = movie(a, b, review = "Good.")
        val t = fresh(m)
        val r = merge(t, m, lastReview = "Good.")
        assertFalse(r.changed)
        assertEquals(t, r.text)
    }

    @Test fun lineEndingsAreKept() {
        val crlf = oldNote.replace("\n", "\r\n")
        val t = merge(crlf, movie(a, b, review = "Loved it. My own words.")).text
        assertFalse(t.replace("\r\n", "").contains("\n"))
        assertEquals(1, count(t, "\r\n---\r\n"))
    }

    @Test fun aQuoteWithNoColourIsStillMarked() {
        val t = fresh(movie(a.copy(color = -1)))
        assertTrue(t.contains("> ==You either die a hero"))
        assertClipsRead(t, mapOf("hl-a1" to Triple("1:20", "", emptyList())))
    }

    // ---------- one note per film ----------

    private val days = mapOf(1L to "2026-12-01", 2L to "2026-12-18")
    private val w1 = Movie(id = "w1", title = "The Dark Knight", year = 2008, tmdbId = 155, startedAt = 1L, quotes = listOf(a))
    // A rewatch weeks later, before its TMDB number was found. It saved the same first line again, with a note, and a new one.
    private val w2 = Movie(id = "w2", title = "The Dark Knight", year = 2008, startedAt = 2L,
        quotes = listOf(a.copy(id = "a9", startSec = 81.5, note = "Second look"), c))

    /** The film's note as the app writes it from [watches], merged into [existing] when there is one. */
    private fun filmNote(watches: List<Movie>, existing: String? = null): String {
        val film = MovieNote.combine(watches)
        val note = MovieNote.build(film, s, days.getValue(film.startedAt), "2026-12-19", watches = MovieNote.watchDays(watches) { days.getValue(it) })
        return if (existing == null) note.markdown else MovieNote.merge(existing, film, s, note, "").text
    }

    @Test fun aRewatchWritesIntoTheFirstNote() {
        assertEquals(1, MovieNote.films(listOf(w2, w1)).size)
        assertEquals(listOf("w1", "w2"), MovieNote.watchesOf(listOf(w2, w1), "w2").map { it.id })
        val first = filmNote(listOf(w1))
        val t = filmNote(listOf(w1, w2), first)
        // The same note, named by the first watch.
        assertEquals(1, count(t, "obsi_id:"))
        assertTrue(t.contains("\nobsi_id: \"obsitube:movie:w1\"\n"))
        assertTrue(t.contains("\ntmdb_id: 155\n"))
        // The rewatch's note finds the first watch's note, and an older note of the film with no obsi_id.
        val film = MovieNote.combine(listOf(w1, w2))
        assertTrue(MovieNote.owns(first, film, listOf("w1", "w2")))
        assertTrue(MovieNote.owns(oldNote, film, listOf("w1", "w2")))
        assertFalse(MovieNote.owns(first.replace("movie:w1", "movie:zz"), film, listOf("w1", "w2")))
        assertFalse(MovieNote.owns(oldNote.replace("The Dark Knight", "Heat"), film, listOf("w1", "w2")))
    }

    @Test fun quotesFromTwoWatchesMergeAndTheSameLineIsOneBlock() {
        val t = filmNote(listOf(w1, w2), filmNote(listOf(w1)))
        assertEquals(1, count(t, "You either die a hero"))
        assertFalse(t.contains("hl-a9"))
        // The first watch's block keeps its id and gets the note the rewatch added.
        assertTrue(t.contains("> [1:20](obsitube://movie/w1?t=80)\n\nSecond look\n\n^hl-a1\n"))
        assertTrue(t.indexOf("You either die") < t.indexOf("Why so serious"))
        assertTrue(t.contains("\nquotes: 2\n"))
        assertEquals(2, MovieNote.quotesOf(listOf(w1, w2)).size)
    }

    @Test fun reelSeesEveryWatchDay() {
        // Reel logs the day in `watched` (one day, as it reads it), remembering each one it logged: the first
        // watch's day first, the rewatch's day after it. `watches` lists them all.
        val first = filmNote(listOf(w1))
        assertTrue(first.contains("\nwatched: 2026-12-01\n"))
        val t = filmNote(listOf(w1, w2), first)
        assertTrue(t.contains("\nwatched: 2026-12-18\n"))
        assertEquals(1, count(t, "watched:"))
        assertTrue(t.contains("watches:\n  - \"2026-12-01\"\n  - \"2026-12-18\"\n"))
        assertEquals(1, count(t, "watches:"))
        // A rewatch that did not count (a few minutes in) logs no new day.
        val peek = filmNote(listOf(w1, w2.copy(counted = false)), first)
        assertTrue(peek.contains("\nwatched: 2026-12-01\n"))
        assertFalse(peek.contains("2026-12-18"))
    }

    @Test fun otherEpisodesAndFilmsAreOtherNotes() {
        val ep = Movie(id = "e1", title = "Monk", startedAt = 1L, tmdbId = 1695, show = true, season = 3, episode = 4)
        assertFalse(MovieNote.sameFilm(ep, ep.copy(id = "e2", episode = 5)))
        assertTrue(MovieNote.sameFilm(ep, ep.copy(id = "e3", startedAt = 2L)))
        assertFalse(MovieNote.sameFilm(w1, w1.copy(id = "x", tmdbId = 268)))
        assertFalse(MovieNote.sameFilm(w2, w2.copy(id = "y", year = 1989)))
        assertEquals(3, MovieNote.films(listOf(w1, w2, ep, ep.copy(id = "e2", episode = 5))).size)
    }

    @Test fun fileNamesAreSafeEverywhere() {
        val long = "東京物語".repeat(40)
        val n = MovieNote.fileName(movie().copy(title = long), "{title}")
        assertTrue(n.toByteArray(Charsets.UTF_8).size <= 200)
        assertEquals(66, n.length)
        assertEquals("Heat Why", MovieNote.fileName(movie().copy(title = "Heat #^[Why]|"), "{title}"))
        assertEquals("CON_", MovieNote.fileName(movie().copy(title = "CON"), "{title}"))
        // An emoji is never cut in half.
        val e = MovieNote.fileName(movie().copy(title = "a" + "😀".repeat(80)), "{title}")
        assertTrue(e.toByteArray(Charsets.UTF_8).size <= 200)
        assertTrue(Character.isLowSurrogate(e.last()))
    }

    // ---------- Clips' reader, the parts that read an Obsi quote (obsi-clips/src/parse.ts) ----------

    private val TIME_LINE = Regex("""^\[(\d{1,2}:\d{2}(?::\d{2})?)\]\(([^)\s]+)\)((?:\s+#[\p{L}\p{N}_/-]+)*)\s*$""")
    private val ARROW_LINK = Regex("""\s*\[(?:([^\]\n]*?)\s+)?↗\]\(([^)\s]*)\)""")
    private val BLOCK_ID = Regex("""\s\^([A-Za-z0-9-]+)\s*$""")
    private val OWN_ID = Regex("""^\^([A-Za-z0-9-]+)\s*$""")
    private val TRAILING_TAGS = Regex("""((?:\s+#[\p{L}\p{N}_/-]+)+)\s*$""")
    private val CONTEXT_CALLOUT = Regex("""^>\s?\[!(?:context|info\]\s*Context)\b""", RegexOption.IGNORE_CASE)
    private val CONTEXT_LINE = Regex("""^\s*(?:\*\*(?:Context|Linked):\*\*|\^hl-[a-z0-9]+\s*$)""", RegexOption.IGNORE_CASE)

    private data class Clip(val text: String, val where: String, val link: String, val note: String, val tags: List<String>, val blockId: String, val format: String)

    private fun takeTags(s: String): Pair<String, List<String>> {
        val m = TRAILING_TAGS.find(s) ?: return s to emptyList()
        return s.substring(0, m.range.first) to m.groupValues[1].trim().split(Regex("""\s+""")).map { it.drop(1) }.filter { !it.all(Char::isDigit) }
    }

    private fun takeBlockId(s: String): Pair<String, String> {
        val m = BLOCK_ID.find(s) ?: return s to ""
        return s.substring(0, m.range.first) to m.groupValues[1]
    }

    private fun contextAt(lines: List<String>, at: Int): Int? {
        var j = at
        while (j < lines.size && lines[j].isBlank()) j++
        if (j >= lines.size) return null
        var got = 0; var end = j - 1
        if (CONTEXT_CALLOUT.containsMatchIn(lines[j])) { while (j < lines.size && lines[j].startsWith(">")) { got++; j++ }; end = j - 1 }
        while (true) {
            var k = end + 1
            while (k < lines.size && lines[k].isBlank()) k++
            if (k < lines.size && CONTEXT_LINE.containsMatchIn(lines[k])) { got++; end = k } else break
        }
        return if (got > 0) end else null
    }

    /** parseClips for blockquotes, as Clips runs it today. */
    private fun clips(body: String): List<Clip> {
        val lines = body.split(Regex("\r?\n"))
        val out = ArrayList<Clip>()
        var i = 0
        if (lines[0].trim() == "---") { i = 1; while (i < lines.size && lines[i].trim() != "---") i++; i++ }
        while (i < lines.size) {
            if (!lines[i].startsWith(">")) { i++; continue }
            val block = ArrayList<String>()
            while (i < lines.size && lines[i].startsWith(">")) { block += lines[i].replaceFirst(Regex("""^>\s?"""), ""); i++ }
            var format = "quote"; var where = ""; var link = ""; var blockId = ""
            val kept = ArrayList<String>(); val tags = ArrayList<String>()
            if (block.first().trim().startsWith("[!")) continue
            for (raw in block) {
                val (rest, id) = takeBlockId(raw)
                if (id.isNotEmpty()) blockId = id
                val ts = TIME_LINE.find(rest.trim())
                if (ts != null) { where = ts.groupValues[1]; link = ts.groupValues[2]; format = "obsi"; tags += takeTags(ts.groupValues[3]).second; continue }
                kept += rest
            }
            var text = kept.joinToString("\n")
            if (format == "quote" && !Regex("==|🟡|🔴|🟢|🔵|🟣|🟠").containsMatchIn(text) && !ARROW_LINK.containsMatchIn(text) && blockId.isEmpty()) continue
            ARROW_LINK.find(text)?.let { link = it.groupValues[2]; format = "obsiread"; text = text.replace(ARROW_LINK, "") }
            val tb = takeBlockId(text); text = tb.first; if (tb.second.isNotEmpty()) blockId = tb.second
            val tt = takeTags(text); text = tt.first; tags += tt.second
            var note = ""
            if (format == "obsi" || format == "obsiread") {
                contextAt(lines, i)?.let { i = it + 1 }
                var j = i
                while (j < lines.size && lines[j].isBlank()) j++
                val para = ArrayList<String>()
                var k = j
                if (j > i && j - i <= 2) {
                    while (k < lines.size) {
                        val l = lines[k]
                        if (Regex("""^(>|#{1,6}\s|- \[\d|---\s*$|\s*```)""").containsMatchIn(l)) break
                        if (CONTEXT_LINE.containsMatchIn(l)) { val c = contextAt(lines, k); if (c != null) { k = c + 1; continue } }
                        if (l.isBlank()) {
                            var n = k
                            while (n < lines.size && lines[n].isBlank()) n++
                            if (n >= lines.size || Regex("""^(>|#{1,6}\s|- \[\d)""").containsMatchIn(lines[n])) break
                        }
                        para += l; k++
                    }
                }
                if (para.isNotEmpty()) {
                    val (joined, nid) = takeBlockId(para.joinToString("\n").trim())
                    if (blockId.isEmpty()) blockId = nid
                    val nt = takeTags(joined)
                    note = nt.first.trim(); tags += nt.second
                    i = k
                }
                contextAt(lines, i)?.let { i = it + 1 }
            }
            if (blockId.isEmpty() && i < lines.size) {
                val at = if (OWN_ID.matches(lines[i])) i else if (lines[i].isBlank() && OWN_ID.matches(lines.getOrElse(i + 1) { "" })) i + 1 else -1
                if (at >= 0) { blockId = OWN_ID.find(lines[at])!!.groupValues[1]; i = at + 1 }
            }
            val clean = text.replace("==", "").replace(Regex("(🟡|🔴|🟢|🔵|🟣|🟠)"), "").replace(Regex("""\s+"""), " ").trim()
            out += Clip(clean, where, link, note, tags.distinct(), blockId, format)
        }
        return out
    }

    /**
     * Every quote is read as an Obsi quote with its time, a link back into ObsiTube, its note and tags.
     * [want]: block id → (time, note, tags).
     */
    private fun assertClipsRead(md: String, want: Map<String, Triple<String, String, List<String>>>, extra: Int = 0) {
        val got = clips(md)
        assertEquals(want.size + extra, got.size)
        for ((id, w) in want) {
            val c = got.firstOrNull { it.where == w.first } ?: error("no clip at ${w.first} in\n$md")
            assertEquals("obsi", c.format)
            assertTrue(c.link.startsWith("obsitube://movie/"))
            assertEquals(w.second, c.note)
            assertEquals(w.third, c.tags)
            assertFalse(c.text.contains("1:20") || c.text.contains("—") || c.text.contains("^hl") || c.note.contains("^hl"))
            // Clips reads an id on a line of its own only after its fix (audit #21); before it, none. Never a wrong one.
            assertTrue(c.blockId.isEmpty() || c.blockId == id)
        }
    }
}
