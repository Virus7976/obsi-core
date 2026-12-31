package app.obsi.core.movie

import app.obsi.core.ObsiApp
import app.obsi.core.data.AppSettings
import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.NoteName
import app.obsi.core.data.TemplateProperty
import app.obsi.core.data.VocabWord
import app.obsi.core.ai.HighlightContext
import app.obsi.core.link.Links
import app.obsi.core.obsidian.BuiltNote
import app.obsi.core.obsidian.BuiltProperty
import app.obsi.core.obsidian.NoteKit
import app.obsi.core.obsidian.NoteMerge
import app.obsi.core.obsidian.NoteShape
import app.obsi.core.obsidian.Template

/** A movie name as a player shows it, made plain: "The.Dark.Knight.2008.1080p.BluRay.x264.mkv" is "The Dark Knight", 2008. */
object MovieTitle {
    private val ext = Regex("""\.(mkv|mp4|m4v|avi|mov|wmv|webm|ts|m2ts|mpg|mpeg|flv|3gp)$""", RegexOption.IGNORE_CASE)
    private val year = Regex("""(?<![0-9])(19[2-9][0-9]|20[0-4][0-9])(?![0-9])""")
    private val junk = setOf(
        "2160p", "1080p", "1080i", "720p", "480p", "4k", "uhd", "hdr", "hdr10", "dv", "bluray", "blu", "ray", "brrip", "bdrip",
        "webrip", "web", "dl", "webdl", "hdrip", "dvdrip", "dvdscr", "hdtv", "hdcam", "cam", "x264", "x265", "h264", "h265",
        "hevc", "avc", "aac", "ac3", "dts", "ddp", "dd5", "atmos", "remux", "proper", "repack", "yts", "yify", "rarbg",
        "10bit", "8bit", "imax", "amzn", "nf", "dsnp", "hmax", "multi", "subs", "esub", "dual", "audio",
    )

    private fun isJunk(w: String): Boolean {
        val l = w.lowercase()
        return l in junk || l.substringBefore('-') in junk || l.startsWith("x26") || l.startsWith("h26") || Regex("""\d{3,4}[pi]""").matches(l)
    }

    private val domain = Regex("""\b[a-z0-9-]+\.(com|net|org|to|gd|tv|io|cc|me|co|ru|xyz|sx|lol|site|online|live|app|ws|pw|se|is|nu|cx|vip|top|pro|stream|watch|movie|movies|film)\b""", RegexOption.IGNORE_CASE)
    private val siteWords = Regex("""\b(watch (free )?(movies|films|online)|free movies|movies (&|and) tv|tv sho(ws?)?|full movie online|stream(ing)? (free|online))\b""", RegexOption.IGNORE_CASE)

    /** True when what a player shows is a website or the app, not a movie's name. Web players often show the site's title. */
    fun isSite(title: String, appName: String = ""): Boolean {
        val t = title.trim()
        if (t.isBlank() || t.equals(appName.trim(), true)) return true
        return domain.containsMatchIn(t) || siteWords.containsMatchIn(t) || t.startsWith("http", true)
    }

    /** The name to start with: the title, or the app's name when the title is a website. */
    fun name(title: String, appName: String): String = if (isSite(title, appName)) appName.ifBlank { "Movie" } else title

    fun clean(raw: String): Pair<String, Int> {
        var s = raw.trim().replace(ext, "")
        // Brackets hold release details, like [YTS] or (1080p), except a year on its own.
        s = s.replace(Regex("""[\[(]((19|20)\d\d)[\])]"""), " $1 ")
        s = s.replace(Regex("""\[[^\]]*\]|\([^)]*\)|\{[^\}]*\}"""), " ")
        s = s.replace(Regex("""[._]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        val words = s.split(' ').filter { it.isNotBlank() }
        // The year is the last one, so "2001 A Space Odyssey 1968" keeps 2001 in the name.
        val yi = words.indices.lastOrNull { i -> i > 0 && year.matches(words[i]) }
        var y = 0
        val name = if (yi != null) { y = words[yi].toInt(); words.take(yi) } else words
        val kept = name.takeWhile { !isJunk(it) }
        val title = kept.joinToString(" ").trim().trimEnd('-', ' ').ifBlank { s }
        return title to y
    }
}

/** Times as the screen shows them: 1:12:40, or 4:05 under an hour. */
fun movieTime(sec: Double): String {
    val t = sec.coerceAtLeast(0.0).toLong()
    val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(java.util.Locale.ROOT, h, m, s) else "%d:%02d".format(java.util.Locale.ROOT, m, s)
}

/** Reads 1:12:40, 12:40 or 40 as seconds. Null when it is not a time. */
fun parseMovieTime(text: String): Double? {
    val parts = text.trim().split(':')
    if (parts.isEmpty() || parts.size > 3 || parts.any { it.isBlank() || it.toIntOrNull() == null }) return null
    return parts.fold(0.0) { acc, p -> acc * 60 + p.toInt() }
}

/** The movie clock: where the movie is now, from where it was when the clock last started or stopped. */
object MovieClock {
    fun now(m: Movie, nowMs: Long = System.currentTimeMillis()): Double =
        if (m.clockSince > 0) m.clockBase + (nowMs - m.clockSince) / 1000.0 else m.clockBase

    /** The clock's time at [atMs]. Right only when the clock ran without a stop since then, as a listening clock does. */
    fun at(m: Movie, atMs: Long): Double = if (m.clockSince > 0) m.clockBase + (atMs - m.clockSince) / 1000.0 else m.clockBase

    /**
     * [m] with the play time since the clock last started added to [Movie.playedMs], and its furthest place
     * noted. Called at every stop and restart of the clock, so only time it really ran counts.
     */
    fun bank(m: Movie, nowMs: Long = System.currentTimeMillis()): Movie {
        if (m.clockSince <= 0) return m.copy(reachedSec = maxOf(m.reachedSec, if (m.clockKnown) m.clockBase else 0.0))
        val ran = (nowMs - m.clockSince).coerceIn(0L, 12 * 3600_000L)
        return m.copy(playedMs = m.playedMs + ran, reachedSec = maxOf(m.reachedSec, if (m.clockKnown) now(m, nowMs) else 0.0))
    }

    fun set(m: Movie, sec: Double, nowMs: Long = System.currentTimeMillis()): Movie =
        bank(m, nowMs).copy(clockBase = sec.coerceAtLeast(0.0), clockSince = if (m.clockSince > 0) nowMs else 0L, clockKnown = true)

    /** [m] after its player changed: a player with a place sets the clock; one without only pauses and starts it. */
    fun follow(m: Movie, givesPlace: Boolean, playing: Boolean, posSec: Double, nowMs: Long = System.currentTimeMillis()): Movie = when {
        givesPlace -> bank(m, nowMs).copy(clockBase = posSec, clockSince = if (playing) nowMs else 0L, clockKnown = true)
        playing && m.clockSince == 0L -> resume(m, nowMs)
        !playing && m.clockSince > 0L -> pause(m, nowMs)
        else -> m
    }

    fun pause(m: Movie, nowMs: Long = System.currentTimeMillis()): Movie =
        if (m.clockSince == 0L) m else bank(m, nowMs).copy(clockBase = now(m, nowMs), clockSince = 0L)

    fun resume(m: Movie, nowMs: Long = System.currentTimeMillis()): Movie =
        if (m.clockSince > 0) m else m.copy(clockSince = nowMs)

    val Movie.running: Boolean get() = clockSince > 0
}

/**
 * When a movie followed here counts as watched. A few minutes in is not a viewing, and never a rewatch:
 * it counts once most of it played, or you reached the end and saw a good part of it.
 */
object WatchRule {
    /** Played this share of the runtime: watched. */
    const val MOST = 0.8
    /** Reached the last minutes (the credits)… */
    const val END_MIN = 10
    /** …and played at least this share of it on the way. */
    const val SOME = 0.25
    /** With no runtime known: this many minutes of a film, or of an episode, count. */
    const val FILM_MIN = 70
    const val EPISODE_MIN = 18

    fun finished(playedSec: Double, reachedSec: Double, runtimeMin: Int, episode: Boolean): Boolean {
        if (runtimeMin <= 0) return playedSec >= (if (episode) EPISODE_MIN else FILM_MIN) * 60.0
        val run = runtimeMin * 60.0
        if (playedSec >= run * MOST) return true
        return reachedSec >= run - END_MIN * 60.0 && playedSec >= run * SOME
    }

    /** [m] counts as watched now, by how long it played and how far it got. */
    fun finished(m: Movie, nowMs: Long = System.currentTimeMillis()): Boolean {
        val b = MovieClock.bank(m, nowMs)
        return finished(b.playedMs / 1000.0, b.reachedSec, m.film?.runtime ?: 0, m.show)
    }

    /** "5 min of 2 h 7 min", or "5 min" when the runtime is not known. */
    fun progress(m: Movie): String {
        fun span(min: Int) = if (min >= 60) "${min / 60} h" + (if (min % 60 > 0) " ${min % 60} min" else "") else "$min min"
        val played = (m.playedMs / 60_000L).toInt()
        val run = m.film?.runtime ?: 0
        return if (run > 0) "${span(played)} of ${span(run)}" else span(played)
    }
}

/** Finding a mark's words in the subtitles. */
object QuoteFinder {
    /** Seconds before and after a mark that its card shows. */
    const val BEFORE = 25.0
    const val AFTER = 5.0
    /** A line further than this before a mark is not shown for it. */
    const val FAR = 180.0

    private fun norm(s: String) = s.lowercase().replace('’', '\'').replace(Regex("""[^\p{L}\p{N}' ]+"""), " ")
        .split(' ').map { it.trim('\'') }.filter { it.isNotEmpty() }

    private val common = setOf(
        "the", "a", "an", "and", "or", "but", "to", "of", "in", "on", "at", "is", "it", "i", "you", "he", "she", "we", "they",
        "me", "my", "your", "be", "was", "are", "that", "this", "for", "with", "not", "no", "yes", "so", "do", "what", "oh",
        "just", "all", "him", "her", "his", "them", "uh", "um", "yeah", "okay", "ok",
    )

    /**
     * The movie time the heard words end at, by the subtitles, or null when they are not clearly there.
     * [heard] is what the phone heard in the 30 seconds before the tap, so the place is the end of the
     * last subtitle line those words match: that is about when you tapped. Times include [shiftSec].
     */
    fun place(heard: String, cues: List<Cue>, shiftSec: Double = 0.0): Double? {
        val h = norm(heard)
        if (h.size < 3 || cues.isEmpty()) return null
        val words = h.filter { it !in common && it.length > 1 }.toSet()
        val pairs = h.zipWithNext { a, b -> "$a $b" }.toSet()
        val cueWords = cues.map { norm(it.text) }
        var best = 0.0; var bestEnd = -1.0
        for (i in cues.indices) {
            val from = cues[i].start
            var seen = HashSet<String>(); var seenPairs = HashSet<String>(); var lastHit = -1
            var j = i
            while (j < cues.size && cues[j].start <= from + 32) {
                val w = cueWords[j]
                var hit = false
                for (x in w) if (x in words && seen.add(x)) hit = true
                for (p in w.zipWithNext { a, b -> "$a $b" }) if (p in pairs && seenPairs.add(p)) hit = true
                if (hit) lastHit = j
                j++
            }
            val score = seen.size + 2.0 * seenPairs.size
            if (score > best && lastHit >= 0) { best = score; bestEnd = cues[lastHit].start + cues[lastHit].dur }
        }
        // Enough to be sure: a few real words, or a few word pairs, and a fair part of what was heard.
        val enough = best >= 6 && best >= 0.35 * (words.size + 2.0 * pairs.size).coerceAtMost(40.0)
        return if (enough) bestEnd + shiftSec else null
    }

    /**
     * The subtitle lines that hold [query]'s words, best first, as indexes into [cues]. A line counts
     * the words of the line after it too, so a quote split over two lines is still found.
     */
    fun search(query: String, cues: List<Cue>, limit: Int = 6): List<Int> {
        val q = norm(query)
        if (q.isEmpty() || cues.isEmpty()) return emptyList()
        val rare = q.filter { it !in common }.toSet()
        val words = rare.ifEmpty { q.toSet() }
        val pairs = q.zipWithNext { a, b -> "$a $b" }.toSet()
        val cueWords = cues.map { norm(it.text) }
        val scored = ArrayList<Pair<Int, Double>>()
        for (i in cues.indices) {
            val w = if (i + 1 < cues.size) cueWords[i] + cueWords[i + 1] else cueWords[i]
            val own = cueWords[i].toSet()
            val hitWords = words.count { it in w }
            if (hitWords == 0 || words.none { it in own }) continue
            val hitPairs = w.zipWithNext { a, b -> "$a $b" }.toSet().count { it in pairs }
            // A word that is only the start of a longer one still helps a little: "villai" finds "villain".
            val partial = if (q.last().length >= 3 && w.any { it.startsWith(q.last()) && it != q.last() }) 0.5 else 0.0
            scored += i to (hitWords + 2.0 * hitPairs + partial)
        }
        val best = scored.maxOfOrNull { it.second } ?: return emptyList()
        // Lines far behind the best one only add noise.
        return scored.filter { it.second >= best * 0.5 }.sortedWith(compareByDescending<Pair<Int, Double>> { it.second }.thenBy { it.first })
            .take(limit).map { it.first }
    }

    /**
     * The subtitle lines a mark's card shows, as (movie time, text). At least a few lines before the mark.
     * [more] widens the window: seconds added before and after.
     */
    fun around(cues: List<Cue>, posSec: Double, shiftSec: Double = 0.0, more: Pair<Double, Double> = 0.0 to 0.0): List<Pair<Double, String>> {
        val shifted = cues.map { (it.start + shiftSec) to it }
        val inside = shifted.indices.filter { i ->
            val (s, c) = shifted[i]
            s + c.dur >= posSec - BEFORE - more.first && s <= posSec + AFTER + more.second
        }
        // With no line in the window, the lines just before it; but not ones minutes away, which would mislead.
        val first = inside.firstOrNull() ?: shifted.indexOfLast { it.first <= posSec }
            .takeIf { it >= 0 && posSec - (shifted[it].first + shifted[it].second.dur) <= FAR } ?: return emptyList()
        val last = inside.lastOrNull() ?: first
        val from = if (last - first < 3) (last - 3).coerceAtLeast(0) else first
        return (from..last).map { shifted[it].first to shifted[it].second.text.replace('\n', ' ').trim() }
    }

    /**
     * The line you most likely just heard at [posSec], as an index into [cues]; null when nothing was said just now.
     * People tap a moment after a line, so a line that began under [LATE] seconds ago gives way to the one before it.
     */
    fun lineAt(cues: List<Cue>, posSec: Double, shiftSec: Double = 0.0): Int? {
        if (posSec < 0) return null
        val i = cues.indexOfLast { it.start + shiftSec <= posSec }
        if (i < 0) return null
        fun end(k: Int) = cues[k].start + shiftSec + cues[k].dur
        if (posSec - (cues[i].start + shiftSec) < LATE && i > 0 && posSec - end(i - 1) <= GAP) return i - 1
        return i.takeIf { posSec - end(it) <= GAP }
    }

    /** The text of line [i], on one line. */
    fun lineText(cues: List<Cue>, i: Int): String = cues[i].text.replace('\n', ' ').replace(Regex("""\s+"""), " ").removePrefix("-").trim()

    const val LATE = 1.2
    const val GAP = 5.0
}

/**
 * The movie's note in the vault, made the way every Obsi note is made. One note per movie:
 * - its properties go through [NoteKit] like a video's, with the obsi_id, type, app, highlights and updated every
 *   Obsi note carries, your always-on tags and properties, and the ones Reel reads (tmdb_id, watched, rating…);
 * - each quote is a highlight as [NoteKit.entry] writes it: `> ==🟡words==`, `> [1:23:45](obsitube://movie/…)`,
 *   your note and #tags, the AI context in its `[!context]` callout, then `^hl-id`;
 * - it is merged into the note in the vault by [NoteMerge], the code every Obsi note is merged with: quotes found
 *   by their id and brought up to date in place, your own paragraphs kept, new quotes put in by their time.
 *
 * Only three things are a movie's own, done before the shared merge (see [merge]): notes in the shape of older
 * versions get their quotes in the shared shape, the movie's own properties it no longer has are taken out (a watch
 * you take back leaves Reel's history), and the Review follows the app's review unless you changed it in Obsidian.
 */
object MovieNote {
    fun fileName(m: Movie, pattern: String = ""): String {
        val raw = if (pattern.isBlank()) m.label else pattern
            .replace("{title}", m.title).replace("{year}", if (m.year > 0) m.year.toString() else "")
            .replace("{season}", m.season.takeIf { it > 0 }?.toString().orEmpty()).replace("{episode}", m.episode.takeIf { it > 0 }?.toString().orEmpty())
            .replace("{episode_title}", m.episodeName)
            .replace("()", "").replace(Regex("""\s+"""), " ")
        // The same safe name every Obsi app gives its notes.
        return NoteName.safe(raw).ifBlank { NoteName.safe(m.label).ifBlank { "Movie" } }
    }

    /** What an item id starts with when it is a movie, in the shared note code and in AI context. */
    const val PREFIX = "movie:"

    /** The movie's item id: "movie:<id>". Its note's obsi_id is "obsitube:movie:<id>". */
    fun itemId(m: Movie): String = PREFIX + m.id

    fun itemId(movieId: String): String = PREFIX + movieId

    /** True when [itemId] is a movie's. */
    fun isMovie(itemId: String): Boolean = itemId.startsWith(PREFIX)

    /** The movie's own id from its item id. */
    fun movieId(itemId: String): String = itemId.removePrefix(PREFIX)

    /** A quote's id in the note, the same one the other Obsi apps use. */
    fun blockId(h: Highlight): String = HighlightContext.blockId(h)

    /** The note's type: a film, or an episode, so Reel never logs a series as a film. */
    fun type(m: Movie): String = if (m.show) "obsitube-episode" else "obsitube-movie"

    // ---------- one note per film ----------

    private fun titleKey(t: String) = t.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
    private fun imdbOf(m: Movie) = (m.film?.imdbId?.ifBlank { null } ?: m.imdbId).trim().lowercase()

    /**
     * True when [a] and [b] are watches of the same film (the same episode, for a series): the same TMDB number, else
     * the same IMDb id, else the same title and year. Every watch of a film writes into one note.
     */
    fun sameFilm(a: Movie, b: Movie): Boolean {
        if (a.id == b.id) return true
        if (a.show != b.show) return false
        if (a.show && (a.season != b.season || a.episode != b.episode)) return false
        if (a.tmdbId > 0 && b.tmdbId > 0) return a.tmdbId == b.tmdbId
        val ai = imdbOf(a); val bi = imdbOf(b)
        if (ai.isNotEmpty() && bi.isNotEmpty()) return ai == bi
        return titleKey(a.title).isNotEmpty() && titleKey(a.title) == titleKey(b.title) && (a.year == 0 || b.year == 0 || a.year == b.year)
    }

    /** [movies] as films: each one's watches, oldest first. The first watch names the film's note (its obsi_id). */
    fun films(movies: List<Movie>): List<List<Movie>> {
        val out = ArrayList<MutableList<Movie>>()
        for (m in movies.sortedBy { it.startedAt }) {
            val film = out.firstOrNull { f -> f.any { sameFilm(it, m) } }
            if (film != null) film += m else out += mutableListOf(m)
        }
        return out
    }

    /** The watches of the film [movieId] is a watch of, oldest first. Empty when there is no such movie. */
    fun watchesOf(movies: List<Movie>, movieId: String): List<Movie> = films(movies).firstOrNull { f -> f.any { it.id == movieId } }.orEmpty()

    /** The same line saved in two watches: the same words at about the same movie time. */
    private fun sameLine(a: Highlight, b: Highlight): Boolean =
        key(a.text) == key(b.text) && (if (a.startSec < 0 || b.startSec < 0) a.startSec < 0 && b.startSec < 0 else kotlin.math.abs(a.startSec - b.startSec) <= 3.0)

    /**
     * The quotes of every watch, in movie order, the same line once. The first watch's quote keeps its id (so its block
     * in the note stays put); a note, tags or context only a later copy has are added to it.
     */
    fun quotesOf(watches: List<Movie>): List<Highlight> {
        val out = ArrayList<Highlight>()
        for (h in watches.sortedBy { it.startedAt }.flatMap { it.quotes }) {
            val i = out.indexOfFirst { sameLine(it, h) }
            if (i < 0) { out += h; continue }
            val k = out[i]
            out[i] = k.copy(
                note = k.note.ifBlank { h.note },
                tags = (k.tags + h.tags).distinct(),
                about = k.about.ifBlank { h.about },
                headline = if (k.about.isBlank()) h.headline else k.headline,
                links = k.links.ifEmpty { h.links },
            )
        }
        return out.sortedBy { quoteOrder(it.startSec) }
    }

    /**
     * The film as its one note shows it: named by its first watch (id), with the latest real viewing's facts
     * (watched day, stars, where), the latest Liked or un-Liked, the latest review, and the quotes of every watch.
     */
    fun combine(watches: List<Movie>): Movie {
        val w = watches.sortedBy { it.startedAt }
        val first = w.first()
        val base = w.lastOrNull { it.counted } ?: w.last()
        val verdict = w.lastOrNull { it.liked || it.unliked }
        return base.copy(
            id = first.id,
            year = base.year.takeIf { it > 0 } ?: w.firstNotNullOfOrNull { it.year.takeIf { y -> y > 0 } } ?: 0,
            tmdbId = base.tmdbId.takeIf { it > 0 } ?: w.firstNotNullOfOrNull { it.tmdbId.takeIf { n -> n > 0 } } ?: 0,
            imdbId = base.imdbId.ifBlank { w.firstOrNull { it.imdbId.isNotBlank() }?.imdbId.orEmpty() },
            film = base.film ?: w.lastOrNull { it.film != null }?.film,
            counted = w.any { it.counted },
            liked = verdict?.liked ?: false,
            unliked = verdict?.unliked ?: false,
            review = base.review.ifBlank { w.lastOrNull { it.review.isNotBlank() }?.review.orEmpty() },
            quotes = quotesOf(w),
            notePath = first.notePath.ifBlank { w.firstOrNull { it.notePath.isNotBlank() }?.notePath.orEmpty() },
            noteVault = first.noteVault.ifBlank { w.firstOrNull { it.noteVault.isNotBlank() }?.noteVault.orEmpty() },
            clippedAt = w.maxOf { it.clippedAt },
            noteReview = w.maxByOrNull { it.clippedAt }?.noteReview.orEmpty(),
        )
    }

    /**
     * True when [text], a note in the vault, is the movie note of [film] although it may not name it by obsi_id: a
     * note an older version wrote for the same film (same TMDB number, IMDb id, or title and year). A note naming
     * another item's obsi_id is not. [ids]: the ids of the film's watches.
     */
    fun owns(text: String, film: Movie, ids: Collection<String>): Boolean {
        val v = NoteMerge.readValues(text)
        if (v["type"].orEmpty().trim() != type(film)) return false
        val oid = v["obsi_id"].orEmpty().trim()
        if (oid.isNotEmpty() && ids.none { oid == NoteKit.obsiId(itemId(it), ObsiApp.Tube) }) return false
        if (film.show && ((v["season"]?.trim()?.toIntOrNull() ?: 0) != film.season || (v["episode"]?.trim()?.toIntOrNull() ?: 0) != film.episode)) return false
        val tmdb = v[if (film.show) "tmdb_tv_id" else "tmdb_id"]?.trim()?.toIntOrNull() ?: 0
        if (tmdb > 0 && film.tmdbId > 0) return tmdb == film.tmdbId
        val imdb = v["imdb_id"].orEmpty().trim().lowercase()
        if (imdb.isNotEmpty() && imdbOf(film).isNotEmpty()) return imdb == imdbOf(film)
        val year = v["year"]?.trim()?.toIntOrNull() ?: 0
        return titleKey(v["title"].orEmpty()).isNotEmpty() && titleKey(v["title"].orEmpty()) == titleKey(film.title) && (year == 0 || film.year == 0 || year == film.year)
    }

    /** The days of the film's real viewings, oldest first, as [day] writes a day. */
    fun watchDays(watches: List<Movie>, day: (Long) -> String): List<String> =
        watches.filter { it.counted }.sortedBy { it.startedAt }.map { day(it.startedAt) }.distinct()

    // ---------- one quote ----------

    /**
     * The layout a quote is written in: the app's highlight layout (Settings › Obsidian) when it has a time,
     * else the timed one a fresh install has. A quote with no known time has its link after the words, as ObsiRead's do.
     */
    private fun layout(s: AppSettings, timed: Boolean): String =
        if (!timed) NoteKit.defaultLayout(false)
        else s.highlightFormat.takeIf { NoteKit.layoutProblem(it, timed = true) == null } ?: NoteKit.defaultLayout(true)

    /** One quote as it goes into the note: a highlight, written by [NoteKit.entry] like every other. */
    fun entry(m: Movie, h: Highlight, s: AppSettings): String {
        val timed = h.startSec >= 0
        return NoteKit.entry(
            h, m.quotes, s.copy(highlightFormat = layout(s, timed)),
            place = if (timed) movieTime(h.startSec) else "",
            link = Links.movieLink(m.id, h.startSec),
            timedNote = timed,
        )
    }

    /** A movie in the shared note code. */
    object Shape : NoteShape<Movie> {
        override fun itemId(item: Movie) = MovieNote.itemId(item)
        override fun highlightsOf(item: Movie) = item.quotes
        override fun entry(item: Movie, h: Highlight, settings: AppSettings) = MovieNote.entry(item, h, settings)
        override fun wordsOf(item: Movie): List<VocabWord> = emptyList()
        // A moment marked by time alone is in the note from the start: its time link, then your note when you write one.
        override fun writesBare(item: Movie, h: Highlight) = isMoment(h)
    }

    /** A moment marked by time alone ("Just this moment"): no words, no picture, a place in the movie. */
    fun isMoment(h: Highlight): Boolean = h.text.isBlank() && !h.picture && h.startSec >= 0

    /**
     * [quotes] with a moment at [posSec] marked by time alone, and its id. One already within a second of it is
     * kept instead, so two taps make one. In the note it is its time link ("1:23:45"), with your note after it.
     */
    fun addMoment(quotes: List<Highlight>, posSec: Double, color: Int, now: Long, newId: String): Pair<List<Highlight>, String> {
        quotes.firstOrNull { isMoment(it) && kotlin.math.abs(it.startSec - posSec) < 1.0 }?.let { return quotes to it.id }
        val at = posSec.coerceAtLeast(0.0)
        return (quotes + Highlight(id = newId, startSec = at, endSec = at, text = "", color = color, createdAt = now)) to newId
    }

    // ---------- the whole note ----------

    private const val OWN = "movie:"

    /**
     * The properties only a movie has, that Reel and other trackers read. The app's values win in the note, and one
     * the movie no longer has is taken out of it (a rating taken off, a watch taken back).
     */
    internal val OWN_KEYS = listOf(
        "season", "episode", "episode_title", "year", "tmdb_id", "tmdb_tv_id", "imdb_id", "rated", "runtime", "genres", "parents_guide",
        "watched", "watches", "rating", "liked", "where", "subtitles", "quotes",
    )

    private fun own(name: String, value: String, type: String) = TemplateProperty(OWN + name, name, value, type)

    /** The movie's properties, in the order they are written; the ones every Obsi note has come after them. */
    internal fun properties(m: Movie, watched: String, watches: List<String> = emptyList()): List<TemplateProperty> = buildList {
        add(TemplateProperty(NoteKit.OBSI_TYPE, "type", type(m), "text"))
        add(own("title", m.title, "text"))
        if (m.show) {
            if (m.season > 0) add(own("season", m.season.toString(), "number"))
            if (m.episode > 0) add(own("episode", m.episode.toString(), "number"))
            if (m.episodeName.isNotBlank()) add(own("episode_title", m.episodeName, "text"))
        }
        if (m.year > 0) add(own("year", m.year.toString(), "number"))
        // The movie's TMDB number: Reel and other trackers find this note by it.
        if (m.tmdbId > 0) add(own(if (m.show) "tmdb_tv_id" else "tmdb_id", m.tmdbId.toString(), "number"))
        // Reel finds the film by this when there is no TMDB number.
        (m.film?.imdbId?.ifBlank { null } ?: m.imdbId).takeIf { it.isNotBlank() }?.let { add(own("imdb_id", it, "text")) }
        m.film?.let { f ->
            if (f.cert.isNotBlank()) add(own("rated", f.cert, "text"))
            if (f.runtime > 0) add(own("runtime", f.runtime.toString(), "number"))
            if (f.genres.isNotEmpty()) add(own("genres", f.genres.joinToString(","), "multitext"))
            // IMDb's parents guide, one line per topic ("Violence: Severe"): Reel filters on it, and so can Bases.
            ParentsGuide.frontmatter(f.guide).takeIf { it.isNotEmpty() }?.let { add(own("parents_guide", it.joinToString(","), "multitext")) }
        }
        // Only a real viewing gives Reel a day to log. A few minutes in is no watch, and never a rewatch.
        if (m.counted) add(own("watched", watched, "date"))
        // Every day you watched it, oldest first: a rewatch writes into the same note, and `watched` is the latest.
        if (m.counted && watches.isNotEmpty()) add(own("watches", watches.joinToString(","), "multitext"))
        if (m.rating > 0) add(own("rating", if (m.rating % 1.0 == 0.0) m.rating.toInt().toString() else m.rating.toString(), "number"))
        if (m.liked) add(own("liked", "true", "checkbox")) else if (m.unliked) add(own("liked", "false", "checkbox"))
        if (m.playerName.isNotBlank()) add(own("where", m.playerName, "text"))
        if (m.subs.isNotBlank()) add(own("subtitles", m.subs, "text"))
        add(own("quotes", m.quotes.size.toString(), "number"))
        add(own("tags", if (m.show) "series" else "movie", "multitext"))
    }

    const val REVIEW = "## Review"

    /** The note's text under its properties: the Review, the AI overview, then the quotes in movie order. */
    fun body(m: Movie, s: AppSettings): String {
        val marks = m.quotes.sortedBy { quoteOrder(it.startSec) }.joinToString("\n\n") { entry(m, it, s) }
        val overview = HighlightContext.overviewMarkdown(itemId(m), m.quotes, s.contextInNote).takeIf { it.isNotBlank() && marks.isNotBlank() }
        val review = m.review.trim().takeIf { it.isNotEmpty() }?.let { "$REVIEW\n\n$it" }
        val all = listOfNotNull(review, overview, marks.ifBlank { null }).joinToString("\n\n")
        return if (all.isEmpty()) "" else all + "\n"
    }

    /**
     * The movie's note as every Obsi note is built: properties (the movie's, your always-on ones, then obsi_id,
     * type, app, highlights and updated) and [body]. [watched] is the day it was watched, [today] the day now.
     */
    fun build(
        m: Movie, s: AppSettings, watched: String, today: String = watched, folder: String = "", name: String = fileName(m), vault: String = s.vault,
        watches: List<String> = emptyList(),
    ): BuiltNote {
        val vars = mapOf("title" to m.title, "date" to today, "obsiId" to itemId(m), "obsiType" to type(m), "highlightCount" to m.quotes.size.toString())
        val props = NoteKit.withObsi(NoteKit.withAutos(properties(m, watched, watches), s.autoTags, s.autoProps), vars, itemId(m), ObsiApp.Tube).map { p ->
            // An always-on property may hold {{date}} or {{title}}; the movie's own values are plain.
            val rendered = if (p.id.startsWith(OWN) || p.id.startsWith("obsi:")) p.value else Template.render(p.value, vars)
            val raw = if (p.name.equals("tags", ignoreCase = true)) NoteKit.splitList(rendered).map(NoteKit::tagSlug).filter { it.isNotEmpty() }.distinct().joinToString(",") else rendered
            BuiltProperty(p, p.type.ifBlank { s.propertyTypes[p.name] ?: NoteKit.inferType(raw) }, raw)
        }
        val content = body(m, s)
        val md = "---\n" + props.joinToString("") { NoteKit.yaml(it) } + "---\n\n" + content
        return BuiltNote(vault, folder, name, "create", props, content, md)
    }

    /** The note as the app writes it new. */
    fun markdown(m: Movie, watched: String, today: String = watched, settings: AppSettings = AppSettings()): String =
        build(m, settings, watched, today).markdown

    /**
     * [existing] (the note as it is in the vault) brought up to date with [note] (from [build]). The shared merge
     * does the work; before it, the three things only a movie note has (see the top of [MovieNote]).
     * [lastReview] is the review the app last wrote into the note. Nothing of yours is lost.
     */
    fun merge(existing: String, m: Movie, s: AppSettings, note: BuiltNote, lastReview: String): NoteMerge.Merged {
        val crlf = existing.contains("\r\n")
        val plain = existing.replace("\r\n", "\n")
        val pre = review(dropGone(migrate(plain, m, s), note), lastReview, m.review)
        // The movie's own properties are the app's: a changed rating or watch day replaces the one in the note.
        val replace = note.properties.map { it.property.id }.filter { it.startsWith(OWN) && it != OWN + "tags" }.toSet() + NoteKit.OBSI_TYPE
        val merged = NoteMerge.merge(pre, note, m, s, Shape, replace)
        val out = when {
            merged.changed -> merged
            pre != plain -> NoteMerge.Merged(pre, merged.addedHighlights, merged.addedProps + 1)
            else -> return NoteMerge.Merged(existing, 0, 0)
        }
        return if (crlf) out.copy(text = out.text.replace("\r\n", "\n").replace("\n", "\r\n")) else out
    }

    // ---------- what only a movie note has ----------

    /** Lines with no trailing spaces, no blank lines at either end, \n between them. */
    private fun norm(s: String): String = s.replace("\r\n", "\n").split("\n").joinToString("\n") { it.trimEnd() }.trim()

    /**
     * One part both sides can change. Unchanged since the app wrote it: the app's new version. Changed by you
     * and not by the app: yours. Both: the app's words swapped in where yours still hold its old ones, else yours.
     */
    internal fun mergePart(note: String, last: String, fresh: String): String {
        val n = norm(note); val l = norm(last); val f = norm(fresh)
        return when {
            n == l -> f
            f == l -> n
            l.isNotEmpty() && n.contains(l) -> norm(n.replaceFirst(l, f)).replace(Regex("\n{3,}"), "\n\n")
            n.isEmpty() -> f
            else -> n
        }
    }

    private val keyLine = Regex("""^([^\s:#\-"'][^:]*?):(?:\s|$)""")
    private val heading = Regex("""^#{1,6}\s""")

    /** Where the body starts: the line after the properties' closing ---, or 0 with none. */
    private fun bodyAt(lines: List<String>): Int {
        if (lines.firstOrNull()?.trim() != "---") return 0
        val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" } ?: return 0
        return end + 1
    }

    /**
     * The movie's own properties the note has and [note] has not, taken out. Yours stay. The list of watch days is
     * taken out too when it is not the app's list now, so the shared merge writes it again whole (it only adds to lists).
     */
    internal fun dropGone(text: String, note: BuiltNote): String {
        val lines = text.split("\n")
        val start = bodyAt(lines)
        if (start == 0) return text
        val have = note.properties.filter { it.value.isNotBlank() }.map { it.property.name.lowercase() }.toSet()
        val days = Regex("""\d{4}-\d{2}-\d{2}""")
        val freshDays = note.properties.firstOrNull { it.property.name == "watches" }?.value?.let { v -> days.findAll(v).map { it.value }.toList() }.orEmpty()
        val oldDays = run {
            val at = (1 until start - 1).firstOrNull { keyLine.find(lines[it])?.groupValues?.get(1)?.trim()?.lowercase() == "watches" } ?: return@run null
            var e = at + 1
            while (e < start - 1 && (lines[e].startsWith(" ") || lines[e].startsWith("\t") || lines[e].trimStart().startsWith("-"))) e++
            days.findAll(lines.subList(at, e).joinToString("\n")).map { it.value }.toList()
        }
        val gone = OWN_KEYS.filter { it !in have }.toSet() + (if (oldDays != null && oldDays != freshDays) setOf("watches") else emptySet())
        val out = ArrayList<String>(lines.size)
        var skipping = false
        for ((i, l) in lines.withIndex()) {
            if (i in 1 until start - 1) {
                val key = keyLine.find(l)?.groupValues?.get(1)?.trim()?.lowercase()
                skipping = if (key != null) key in gone else skipping && (l.startsWith(" ") || l.startsWith("\t") || l.trimStart().startsWith("-"))
                if (skipping) continue
            }
            out += l
        }
        return if (out.size == lines.size) text else out.joinToString("\n")
    }

    /**
     * The Review brought up to date: the app's review where the note still has the one it wrote last, yours where
     * you changed it. A Review you took out stays out until the app's review changes.
     */
    internal fun review(text: String, last: String, fresh: String): String {
        val lines = text.split("\n").toMutableList()
        val start = bodyAt(lines)
        var fence = false
        var at = -1
        for (i in start until lines.size) {
            val t = lines[i].trimStart()
            if (t.startsWith("```") || t.startsWith("~~~")) fence = !fence
            if (!fence && lines[i].trim().equals(REVIEW, ignoreCase = true)) { at = i; break }
        }
        if (at < 0) {
            val f = norm(fresh)
            if (f.isEmpty() || f == norm(last)) return text
            // Under the properties, before everything else.
            var b = start
            while (b < lines.size && lines[b].isBlank()) b++
            val add = listOf(REVIEW, "") + f.split("\n") + (if (b < lines.size) listOf("") else emptyList())
            val head = lines.subList(0, start).toList() + (if (start > 0) listOf("") else emptyList())
            return (head + add + lines.subList(b, lines.size)).joinToString("\n")
        }
        // The Review runs to the next heading or quote.
        var j = at + 1
        while (j < lines.size && !heading.containsMatchIn(lines[j]) && !lines[j].startsWith(">")) j++
        while (j > at + 1 && lines[j - 1].isBlank()) j--
        val body = lines.subList(at + 1, j).joinToString("\n")
        val merged = mergePart(body, last, fresh)
        if (merged == norm(body)) return text
        if (merged.isEmpty()) {
            // Only the app's words were in it, and the app has none now: the heading goes too.
            var e = j
            while (e < lines.size && lines[e].isBlank()) e++
            for (k in e - 1 downTo at) lines.removeAt(k)
            return lines.joinToString("\n")
        }
        for (k in j - 1 downTo at + 1) lines.removeAt(k)
        lines.addAll(at + 1, listOf("") + merged.split("\n"))
        return lines.joinToString("\n")
    }

    private val emoji = Regex("(🟡|🔴|🟢|🔵|🟣|🟠|🟤|⚫|⚪|⭐)\uFE0F?")
    private val oldTime = Regex("""^>\s?—\s*\d{1,2}:\d{2}(?::\d{2})?\s*$""")
    private val oldDot = Regex("^(🟡|🔴|🟢|🔵|🟣|🟠|🟤|⚫|⚪|⭐)\uFE0F?\\s")

    /** A quote's words made comparable: no marks, colours, case or spacing. */
    private fun key(text: String): String =
        text.replace("==", "").replace(emoji, "").lowercase().replace(Regex("""\s+"""), " ").trim()

    /** True when [p] is only #tags, each one of [h]'s: the tags line older versions put under a quote. */
    private fun onlyTags(p: String, h: Highlight): Boolean {
        val tags = h.tags.map { NoteKit.tagSlug(it).lowercase() }.toSet() + h.tags.map { it.trim().lowercase() }
        val words = p.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        return words.isNotEmpty() && words.all { it.startsWith("#") && it.drop(1).lowercase() in tags }
    }

    /**
     * A note written by versions before quotes had ids (`> 🟡 words`, `> — 1:23:45`, the note and the #tags each
     * a paragraph under it) with each quote the app still has put in the shared shape, in place. The note and the
     * tags under it go into the quote's block when they are the app's; anything else under it stays, as yours.
     * A note in today's shape is given back as it is.
     */
    internal fun migrate(text: String, m: Movie, s: AppSettings): String {
        if (m.quotes.isEmpty()) return text
        val lines = text.split("\n").toMutableList()
        val used = HashSet<String>()
        var changed = false
        var fence = false
        var i = bodyAt(lines)
        fun unquote(l: String) = l.replaceFirst(Regex("""^>\s?"""), "")
        while (i < lines.size) {
            val l = lines[i]
            if (l.trimStart().startsWith("```") || l.trimStart().startsWith("~~~")) fence = !fence
            if (fence || !l.startsWith(">") || unquote(l).startsWith("[!")) { i++; continue }
            var h = i
            while (h < lines.size && lines[h].startsWith(">")) h++
            val head = lines.subList(i, h).toList()
            val timeAt = head.indexOfLast { oldTime.matches(it.trim()) }
            val first = unquote(head[0]).trimStart()
            if (first.startsWith("==") || (timeAt < 0 && !oldDot.containsMatchIn(first))) { i = h; continue }
            val words = key(head.filterIndexed { k, _ -> k != timeAt }.joinToString(" ") { unquote(it) })
            val q = m.quotes.firstOrNull { it.id !in used && key(it.text) == words }
            if (q == null) { i = h; continue }
            used += q.id
            // The next paragraph after line [after], when one blank line is between them and it is not a quote or heading.
            fun next(after: Int): IntRange? {
                if (after + 2 > lines.lastIndex || lines[after + 1].isNotBlank()) return null
                val p = lines[after + 2]
                if (p.isBlank() || p.startsWith(">") || heading.containsMatchIn(p)) return null
                var e = after + 2
                while (e + 1 < lines.size && lines[e + 1].isNotBlank()) e++
                return (after + 2)..e
            }
            var end = h - 1
            val note = norm(q.note)
            next(end)?.let { r -> if (note.isNotEmpty() && norm(lines.slice(r).joinToString("\n")) == note) end = r.last }
            next(end)?.let { r -> if (onlyTags(lines.slice(r).joinToString(" "), q)) end = r.last }
            val block = entry(m, q, s).split("\n")
            for (k in end downTo i) lines.removeAt(k)
            lines.addAll(i, block)
            i += block.size
            changed = true
        }
        return if (changed) lines.joinToString("\n") else text
    }

    /** A quote made from subtitle lines [from]..[to] of a mark's card. */
    fun quote(lines: List<Pair<Double, String>>, from: Int, to: Int, color: Int, nowMs: Long = System.currentTimeMillis()): Highlight {
        val pick = lines.subList(from, to + 1)
        val text = pick.joinToString(" ") { it.second.removePrefix("-").trim() }.replace(Regex("""\s+"""), " ").trim()
        return Highlight(id = Movies.newId(), startSec = pick.first().first, endSec = pick.last().first, text = text, color = color, createdAt = nowMs)
    }
}

/** Quotes in movie order; a quote with no known time (below 0) goes last. */
fun quoteOrder(sec: Double): Double = if (sec < 0) Double.MAX_VALUE else sec

/** The watchlist changes made here, as a note Reel reads: films to add, and films to take off. */
object WatchlistNote {
    const val NAME = "Watchlist.md"

    fun markdown(wants: List<Want>, dropped: List<Int>, today: String): String = buildString {
        append("---\n")
        append("type: obsitube-watchlist\n")
        append("want: [").append(wants.joinToString(", ") { it.tmdbId.toString() }).append("]\n")
        append("dropped: [").append(dropped.joinToString(", ")).append("]\n")
        append("updated: ").append(today).append('\n')
        append("tags:\n  - movie\n")
        append("---\n\n")
        if (wants.isEmpty() && dropped.isEmpty()) append("Nothing waiting. Reel has every change.\n")
        else {
            if (wants.isNotEmpty()) append("Added on the phone, for Reel to add:\n\n")
            wants.forEach { w -> append("- ").append(w.title).append(if (w.year > 0) " (${w.year})" else "").append('\n') }
            if (dropped.isNotEmpty()) append("\nTaken off the watchlist on the phone: ").append(dropped.size).append('\n')
        }
    }
}

/** Folder changes for Reel, asked from the phone. Reel applies them when it opens. */
object ReelSettingsNote {
    const val NAME = "Reel settings.md"

    fun markdown(films: String?, series: String?, posters: String?, stamp: String): String = buildString {
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        append("---\n")
        append("type: obsitube-settings\n")
        films?.let { append("filmFolder: ").append(q(it.trim().trim('/'))).append('\n') }
        series?.let { append("seriesFolder: ").append(q(it.trim().trim('/'))).append('\n') }
        posters?.let { append("posterFolder: ").append(q(it.trim().trim('/'))).append('\n') }
        append("updated: ").append(stamp).append('\n')
        append("---\n\n")
        append("ObsiTube asks Reel to use these folders. Reel changes them when it opens. You can delete this note.\n")
    }
}

/** Lining the words up with the movie, by a line you see on screen now or by a nudge. */
object MovieLineUp {
    /** About how long it takes to see a line and tap it. */
    const val REACTION = 1.0

    /**
     * The line at [cueStart] (subtitle time) is on screen now, at movie time [nowSec]. A clock you can move
     * goes to that line; another app's player cannot be moved, so the words move instead.
     */
    fun seen(m: Movie, cueStart: Double, nowSec: Double): Movie =
        if (m.mode == Movies.PHONE) m.copy(shiftSec = round(nowSec - REACTION - cueStart))
        else MovieClock.set(m, cueStart + m.shiftSec + REACTION)

    /** Words come [by] seconds later (plus) or earlier (minus). */
    fun nudge(m: Movie, by: Double): Movie = m.copy(shiftSec = round(m.shiftSec + by))

    /** The lines with [query] in them, best first, at most [max]. Each is its index in [cues]. */
    fun find(cues: List<app.obsi.core.data.Cue>, query: String, max: Int = 40): List<Int> {
        val q = norm(query)
        if (q.length < 2) return emptyList()
        val words = q.split(' ').filter { it.isNotBlank() }
        return cues.indices.asSequence()
            .map { it to norm(cues[it].text) }
            .filter { (_, t) -> words.all { w -> t.contains(w) } }
            .sortedBy { (_, t) -> if (t.contains(q)) 0 else 1 }
            .map { it.first }.take(max).toList()
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("<[^>]+>"), " ").replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()
    private fun round(v: Double) = Math.round(v * 10) / 10.0
}
