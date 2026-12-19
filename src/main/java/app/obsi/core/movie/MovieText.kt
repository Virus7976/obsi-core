package app.obsi.core.movie

import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import app.obsi.core.ai.HighlightContext
import app.obsi.core.obsidian.NoteKit
import kotlinx.serialization.Serializable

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
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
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
 * What the app last wrote into a movie's note, kept on the phone, so the next write can tell your edits in
 * Obsidian from its own: a part you changed is kept, a part only the app wrote is brought up to date.
 */
@Serializable
data class MovieNoteWritten(
    /** The review as last written. Null when none was. */
    val review: String? = null,
    /** Each quote's block id (hl-…) and what was written for it. */
    val quotes: Map<String, MovieNoteWritten.Part> = emptyMap(),
) {
    @Serializable
    data class Part(
        /** The note and tags the app wrote under the quote. */
        val middle: String = "",
        /** The whole block as written. Empty when it held words of yours: then it is never removed on its own. */
        val block: String = "",
        /** The block as the app alone would write it, so a block you deleted in Obsidian stays out until the app changes it. */
        val app: String = "",
    )
}

/**
 * The movie's note in the vault: one note per movie, its quotes in movie order, in the shape every Obsi app
 * writes and Clips reads: `> ==🟡words==`, `> [1:23:45](link)`, your note and #tags, then `^hl-id`.
 *
 * The note is merged, never written over: the app's properties are replaced, each quote is found by its
 * ^hl- id (or, in notes from before ids, by its words) and only the app's parts of it change. Your own
 * paragraphs, your Review and anything else you wrote stay where they are.
 */
object MovieNote {
    fun fileName(m: Movie, pattern: String = ""): String {
        val raw = if (pattern.isBlank()) m.label else pattern
            .replace("{title}", m.title).replace("{year}", if (m.year > 0) m.year.toString() else "")
            .replace("{season}", m.season.takeIf { it > 0 }?.toString().orEmpty()).replace("{episode}", m.episode.takeIf { it > 0 }?.toString().orEmpty())
            .replace("{episode_title}", m.episodeName)
            .replace("()", "").replace(Regex("""\s+"""), " ")
        return safeName(raw).ifBlank { safeName(m.label).ifBlank { "Movie" } }
    }

    private val reserved = Regex("""(?i)^(con|prn|aux|nul|com[0-9]|lpt[0-9])(\..*)?$""")

    /**
     * A file name every phone, Obsidian and a [[link]] can hold: no \ / : * ? " < > | # ^ [ ] or control
     * characters, at most [maxBytes] bytes of UTF-8 (cut between characters, never inside one), and never a
     * name Windows keeps for itself. Can switch to a shared core helper (NoteName.safe) once there is one.
     */
    internal fun safeName(raw: String, maxBytes: Int = 200): String {
        val out = StringBuilder()
        var bytes = 0
        var i = 0
        while (i < raw.length) {
            val c = raw.codePointAt(i)
            i += Character.charCount(c)
            if (c < 0x20 || c in 0x7f..0x9f || (c < 0x80 && "\\/:*?\"<>|#^[]".indexOf(c.toChar()) >= 0)) continue
            val n = when { c < 0x80 -> 1; c < 0x800 -> 2; c < 0x10000 -> 3; else -> 4 }
            if (bytes + n > maxBytes) break
            bytes += n
            out.appendCodePoint(c)
        }
        val name = out.toString().trim().trimEnd('.', ' ').trim()
        return if (reserved.matches(name)) "_$name" else name
    }

    /** The link that opens this movie in ObsiTube at [sec]. The one place that builds it. */
    private fun movieLink(id: String, sec: Double): String =
        "obsitube://movie/" + java.net.URLEncoder.encode(id, "UTF-8").replace("+", "%20") + (if (sec >= 0) "?t=" + sec.toLong() else "")

    // ---------- one quote ----------

    /** A quote's id in the note, the same one the other Obsi apps use. */
    fun blockId(h: Highlight): String = HighlightContext.blockId(h)

    /** The quote's words, marked, with its colour first. A quote with no colour is still marked, so Clips keeps it. */
    private fun styled(h: Highlight): String {
        val text = h.text.replace(Regex("""\s+"""), " ").trim().replace("==", "=")
        return "==" + HighlightColors.getOrNull(h.color)?.emoji.orEmpty() + text + "=="
    }

    /** The quote and its time line. A quote with no known time has its link after the words, as ObsiRead's do. */
    private fun head(m: Movie, h: Highlight): String {
        val link = movieLink(m.id, h.startSec)
        val base = if (h.startSec >= 0) "> ${styled(h)}\n> [${movieTime(h.startSec)}]($link)" else "> ${styled(h)} [↗]($link)"
        // With no note the tags go on the time line, as in the other apps.
        return if (h.note.isBlank()) base + NoteKit.tagText(h) else base
    }

    /** Your note from the app and its tags, under the quote. Empty when there is no note. */
    private fun middle(h: Highlight): String = if (h.note.isBlank()) "" else h.note.trim() + NoteKit.tagText(h)

    /** The context, when there is one; it ends with the id. Otherwise the id alone. */
    private fun tail(h: Highlight, all: List<Highlight>, style: String): String =
        HighlightContext.markdown(h, all, style).ifEmpty { "^" + blockId(h) }

    private fun block(m: Movie, h: Highlight, style: String, mid: String = middle(h)): String =
        listOf(head(m, h), mid, tail(h, m.quotes, style)).filter { it.isNotBlank() }.joinToString("\n\n")

    // ---------- the whole note ----------

    private fun properties(m: Movie, watched: String, today: String): String = buildString {
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        // An episode is its own kind of note, so Reel never logs a series as a film.
        append(if (m.show) "type: obsitube-episode\n" else "type: obsitube-movie\n")
        append("title: ").append(q(m.title)).append('\n')
        if (m.show) {
            if (m.season > 0) append("season: ").append(m.season).append('\n')
            if (m.episode > 0) append("episode: ").append(m.episode).append('\n')
            if (m.episodeName.isNotBlank()) append("episode_title: ").append(q(m.episodeName)).append('\n')
        }
        if (m.year > 0) append("year: ").append(m.year).append('\n')
        // The movie's TMDB number: Reel and other trackers find this note by it.
        if (m.tmdbId > 0) append(if (m.show) "tmdb_tv_id: " else "tmdb_id: ").append(m.tmdbId).append('\n')
        // Reel finds the film by this when there is no TMDB number.
        (m.film?.imdbId?.ifBlank { null } ?: m.imdbId).takeIf { it.isNotBlank() }?.let { append("imdb_id: ").append(it).append('\n') }
        m.film?.let { f ->
            if (f.cert.isNotBlank()) append("rated: ").append(q(f.cert)).append('\n')
            if (f.runtime > 0) append("runtime: ").append(f.runtime).append('\n')
        }
        // Only a real viewing gives Reel a day to log. A few minutes in is no watch, and never a rewatch.
        if (m.counted) append("watched: ").append(watched).append('\n')
        if (m.rating > 0) append("rating: ").append(if (m.rating % 1.0 == 0.0) m.rating.toInt().toString() else m.rating.toString()).append('\n')
        if (m.liked) append("liked: true\n") else if (m.unliked) append("liked: false\n")
        if (m.playerName.isNotBlank()) append("where: ").append(q(m.playerName)).append('\n')
        if (m.subs.isNotBlank()) append("subtitles: ").append(q(m.subs)).append('\n')
        append("quotes: ").append(m.quotes.size).append('\n')
        append("updated: ").append(today).append('\n')
        append(if (m.show) "tags:\n  - series\n" else "tags:\n  - movie\n")
    }

    /** The note as the app writes it new. [contextStyle] is how a quote's context is written (Settings: box, text or off). */
    fun markdown(m: Movie, watched: String, today: String = watched, contextStyle: String = "box"): String = buildString {
        append("---\n").append(properties(m, watched, today)).append("---\n\n")
        if (m.review.isNotBlank()) append("## Review\n\n").append(m.review.trim()).append("\n\n")
        for (h in m.quotes.sortedBy { quoteOrder(it.startSec) }) append(block(m, h, contextStyle)).append("\n\n")
    }.trimEnd() + "\n"

    /** A merged note, and what to remember about it for the next write. */
    class Merged(val text: String, val written: MovieNoteWritten)

    private fun freshRecord(m: Movie, style: String) = MovieNoteWritten(
        review = m.review.trim().ifBlank { null },
        quotes = m.quotes.associate { h -> norm(block(m, h, style)).let { b -> blockId(h) to MovieNoteWritten.Part(middle(h), b, b) } },
    )

    /**
     * [existing] (the note as it is in the vault, or null) brought up to date with [m]. [last] is what the app
     * wrote the time before, when known. Nothing of yours is lost: a quote block you changed keeps your words,
     * a quote deleted in the app leaves the note only when you never touched its block.
     */
    fun merge(existing: String?, m: Movie, watched: String, today: String = watched, last: MovieNoteWritten? = null, contextStyle: String = "box"): Merged {
        val fresh = markdown(m, watched, today, contextStyle)
        if (existing.isNullOrBlank()) return Merged(fresh, freshRecord(m, contextStyle))
        val crlf = existing.contains("\r\n")
        val lines = existing.replace("\r\n", "\n").split("\n")
        val (oldProps, bodyAt) = splitProps(lines)
        val props = mergeProps(oldProps, properties(m, watched, today).trimEnd('\n').split("\n"))

        val quotes = m.quotes.sortedBy { quoteOrder(it.startSec) }
        val keys = quotes.map { key(it.text) }.toSet()
        val pieces = parseBody(lines.subList(bodyAt, lines.size), keys)

        // Each quote block to its quote: by id first, then by its words (notes from before ids, or an id you removed).
        val byId = quotes.associateBy { blockId(it) }
        val match = HashMap<Piece, Highlight>()
        val used = HashSet<String>()
        for (p in pieces) if (p.kind == QUOTE && p.id.isNotEmpty()) byId[p.id]?.takeIf { it.id !in used }?.let { match[p] = it; used += it.id }
        for (p in pieces) if (p.kind == QUOTE && p !in match && p.id !in byId) {
            quotes.firstOrNull { it.id !in used && key(it.text) == p.key }?.let { match[p] = it; used += it.id }
        }

        val parts = HashMap<String, MovieNoteWritten.Part>()
        val out = ArrayList<Out>()
        var reviewDone = false
        val freshReview = m.review.trim()
        for (p in pieces) when (p.kind) {
            REVIEW -> {
                val body = p.lines.drop(1).joinToString("\n")
                val merged = mergePart(body, last?.review ?: "", freshReview)
                reviewDone = true
                if (merged.isBlank() && norm(body).isNotEmpty()) continue
                out += Out(if (merged.isBlank()) p.lines else listOf(p.lines[0], "") + merged.split("\n"), block = true)
            }
            QUOTE -> {
                val q = match[p]
                if (q == null) {
                    // Deleted in the app: it goes only when the block is exactly as the app wrote it.
                    val was = last?.quotes?.get(p.id)
                    if (p.id.isNotEmpty() && was != null && was.block.isNotEmpty() && norm(p.lines.joinToString("\n")) == was.block) continue
                    out += Out(p.lines, block = true)
                    continue
                }
                val id = blockId(q)
                val freshMid = middle(q)
                val was = last?.quotes?.get(id)
                val (mid, mine) = if (was != null) mergePart(p.middle, was.middle, freshMid) to emptyList() else firstMiddle(p.middle, q, freshMid)
                val text = block(m, q, contextStyle, mid)
                val own = norm(block(m, q, contextStyle))
                parts[id] = MovieNoteWritten.Part(freshMid, if (norm(mid) == norm(freshMid)) norm(text) else "", own)
                out += Out(text.split("\n"), block = true, order = quoteOrder(q.startSec))
                // Your own paragraphs from under an old quote: after its block, as your text.
                if (mine.isNotEmpty()) out += Out(mine.joinToString("\n\n").split("\n"))
            }
            else -> out += Out(p.lines)
        }

        // The review, when the note has none: unless you took it out and the app's review has not changed since.
        if (!reviewDone && freshReview.isNotEmpty() && norm(last?.review ?: "") != norm(freshReview)) {
            out.add(0, Out(listOf("## Review", "") + freshReview.split("\n"), block = true))
        }

        // Quotes new to the note go in movie order. One you deleted from the note stays out until the app changes it.
        for (q in quotes) {
            if (q.id in used) continue
            val id = blockId(q)
            val was = last?.quotes?.get(id)
            val text = block(m, q, contextStyle)
            if (was != null && was.app == norm(text)) { parts[id] = was; continue }
            parts[id] = MovieNoteWritten.Part(middle(q), norm(text), norm(text))
            val o = quoteOrder(q.startSec)
            val piece = Out(text.split("\n"), block = true, order = o)
            val before = out.indexOfFirst { it.order != null && it.order > o }
            if (before >= 0) { out.add(before, piece); continue }
            val after = out.indexOfLast { it.order != null }.takeIf { it >= 0 } ?: out.indexOfLast { it.block }
            if (after >= 0) out.add(after + 1, piece) else out += piece
        }

        val body = join(out)
        val text = "---\n" + props.joinToString("\n") + "\n---\n" + (if (body.isEmpty()) "" else "\n" + body + "\n")
        val written = MovieNoteWritten(review = freshReview.ifBlank { null }, quotes = parts)
        return Merged(if (crlf) text.replace("\n", "\r\n") else text, written)
    }

    // ---------- merging, piece by piece ----------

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

    /**
     * The words under a quote the first time this note is merged, with nothing remembered: the app's note
     * and tags go under the quote, and every paragraph that is not one of them is yours. Yours come back
     * second, to stand after the quote's block, so Clips never reads them as the quote's note.
     */
    private fun firstMiddle(note: String, h: Highlight, fresh: String): Pair<String, List<String>> {
        val n = norm(note)
        if (n.isEmpty() || n == norm(fresh)) return norm(fresh) to emptyList()
        val appParas = (h.note.trim().split(Regex("""\n\s*\n""")) + fresh.split(Regex("""\n\s*\n"""))).map(::norm).filter { it.isNotEmpty() }.toSet()
        val tags = h.tags.map { it.lowercase() }.toSet()
        fun onlyAppTags(p: String): Boolean {
            val words = p.split(Regex("""\s+""")).filter { it.isNotEmpty() }
            return words.isNotEmpty() && words.all { it.startsWith("#") && it.drop(1).lowercase() in tags }
        }
        val mine = n.split(Regex("""\n\s*\n""")).map(::norm).filter { it.isNotEmpty() && it !in appParas && !onlyAppTags(it) }
        return norm(fresh) to mine
    }

    private val appKeys = setOf(
        "type", "title", "season", "episode", "episode_title", "year", "tmdb_id", "tmdb_tv_id", "imdb_id", "rated", "runtime",
        "watched", "rating", "liked", "where", "subtitles", "quotes", "updated", "tags",
    )
    private val keyLine = Regex("""^([^\s:#\-"'][^:]*?):(?:\s|$)""")

    private class Prop(val key: String?, val lines: MutableList<String>)

    /** The properties' lines and where the body starts. Null properties when the note has none. */
    private fun splitProps(lines: List<String>): Pair<List<String>?, Int> {
        if (lines.firstOrNull()?.trim() != "---") return null to 0
        val end = (1 until lines.size).firstOrNull { lines[it].trim() == "---" } ?: return null to 0
        return lines.subList(1, end) to end + 1
    }

    private fun props(lines: List<String>): List<Prop> {
        val out = ArrayList<Prop>()
        for (l in lines) {
            val k = keyLine.find(l)?.groupValues?.get(1)?.trim()
            if (k != null) out += Prop(k, mutableListOf(l))
            else if (out.isNotEmpty() && (l.startsWith(" ") || l.startsWith("\t") || l.startsWith("-") || l.isBlank())) out.last().lines += l
            else out += Prop(null, mutableListOf(l))
        }
        return out
    }

    private fun tagValues(p: Prop): List<String> {
        val first = p.lines[0].substringAfter(':').trim()
        val inline = when {
            first.startsWith("[") -> first.trim('[', ']').split(',')
            first.isNotEmpty() -> first.split(',')
            else -> emptyList()
        }
        val items = p.lines.drop(1).map { it.trim() }.filter { it.startsWith("-") }.map { it.removePrefix("-") }
        return (inline + items).map { it.trim().trim('"', '\'').removePrefix("#") }.filter { it.isNotBlank() }
    }

    /** The app's properties replaced where they are, yours kept, the tags joined. */
    private fun mergeProps(old: List<String>?, fresh: List<String>): List<String> {
        if (old == null) return fresh
        val f = props(fresh).filter { it.key != null }.associateBy { it.key!!.lowercase() }
        val out = ArrayList<String>()
        val done = HashSet<String>()
        var at = -1
        for (p in props(old)) {
            val k = p.key?.lowercase()
            if (k == null || k !in appKeys) { out += p.lines; continue }
            if (!done.add(k)) continue
            val np = f[k]
            if (k == "tags") {
                val have = tagValues(p)
                val all = (have + (np?.let(::tagValues) ?: emptyList())).distinctBy { it.lowercase() }
                out += if (all.size == have.size) p.lines else listOf(p.key!! + ":") + all.map { "  - $it" }
            } else if (np != null) out += np.lines
            at = out.size
        }
        val missing = f.filterKeys { it !in done }.values.flatMap { it.lines }
        out.addAll(if (at < 0) 0 else at, missing)
        return out
    }

    private const val TEXT = 0
    private const val REVIEW = 1
    private const val QUOTE = 2

    /** A run of the note's lines: your text, the Review, or one quote block (with its id, words and the part under it). */
    private class Piece(val kind: Int, val lines: List<String>, val id: String = "", val key: String = "", val middle: String = "")

    private class Out(val lines: List<String>, val block: Boolean = false, val order: Double? = null)

    private val emoji = Regex("(🟡|🔴|🟢|🔵|🟣|🟠|🟤|⚫|⚪|⭐)\uFE0F?")
    private val oldTime = Regex("""^>\s?—\s*\d{1,2}:\d{2}(?::\d{2})?\s*$""")
    private val newTime = Regex("""^\[\d{1,2}:\d{2}(?::\d{2})?\]\([^)\s]*\)((?:\s+#[\p{L}\p{N}_/-]+)*)\s*$""")
    private val arrow = Regex("""\s*\[(?:[^\]\n]*?\s+)?↗\]\([^)\s]*\)""")
    private val contextStart = Regex("""^>\s?\[!(?:context|info\]\s*Context)\b""", RegexOption.IGNORE_CASE)
    private val ownId = Regex("""^\^(hl-[a-z0-9]+)\s*$""")
    private val endId = Regex("""\s\^(hl-[a-z0-9]+)\s*$""")
    private val heading = Regex("""^#{1,6}\s""")

    /** A quote's words made comparable: no marks, colours, links, case or spacing. */
    private fun key(text: String): String =
        text.replace("==", "").replace(emoji, "").lowercase().replace(Regex("""\s+"""), " ").trim()

    private fun idIn(line: String): String? = ownId.find(line.trim())?.groupValues?.get(1) ?: endId.find(line)?.groupValues?.get(1)

    /** The words of a quote block's first lines, without the time line, as [key] makes them. */
    private fun headKey(head: List<String>): String {
        val kept = head.filterNot { oldTime.matches(it.trim()) }.map { it.replaceFirst(Regex("""^>\s?"""), "") }
            .map { endId.replace(it, "") }.filterNot { newTime.matches(it.trim()) }
        val joined = kept.joinToString(" ")
        val marked = Regex("==(.+?)==").find(joined)?.groupValues?.get(1)
        return key(marked ?: arrow.replace(joined, ""))
    }

    private fun parseBody(lines: List<String>, keys: Set<String>): List<Piece> {
        val out = ArrayList<Piece>()
        val text = ArrayList<String>()
        fun flush() { if (text.isNotEmpty()) { out += Piece(TEXT, text.toList()); text.clear() } }
        var review = false
        var fence = false
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            if (l.trimStart().startsWith("```") || l.trimStart().startsWith("~~~")) fence = !fence
            if (fence || l.trimStart().startsWith("```") || l.trimStart().startsWith("~~~")) { text += l; i++; continue }
            if (!review && l.trim().equals("## Review", ignoreCase = true)) {
                review = true
                var j = i + 1
                while (j < lines.size && !heading.containsMatchIn(lines[j]) && !lines[j].startsWith(">")) j++
                while (j > i + 1 && lines[j - 1].isBlank()) j--
                flush(); out += Piece(REVIEW, lines.subList(i, j).toList()); i = j; continue
            }
            if (l.startsWith(">") && !l.replaceFirst(Regex("""^>\s?"""), "").startsWith("[!")) {
                var h = i
                while (h < lines.size && lines[h].startsWith(">")) h++
                val head = lines.subList(i, h)
                val hk = headKey(head)
                val first = head[0].replaceFirst(Regex("""^>\s?"""), "").trimStart()
                var id = head.firstNotNullOfOrNull { idIn(it) }.orEmpty()
                val ours = first.startsWith("==") || head.any { oldTime.matches(it.trim()) } || id.isNotEmpty() || hk in keys
                if (!ours) { text += head; i = h; continue }
                // The block runs to its ^hl- id; one with no id, to the next quote or heading.
                var end = h - 1
                var middleEnd = h
                // An id at the end of a line of words (not a line of its own): those words are kept.
                var idOnWords = false
                if (id.isEmpty()) {
                    var k = h
                    var term = -1
                    var inContext = false
                    var firstContext = -1
                    while (k < lines.size) {
                        val x = lines[k]
                        if (heading.containsMatchIn(x)) break
                        if (x.startsWith(">")) {
                            if (contextStart.containsMatchIn(x)) { inContext = true; if (firstContext < 0) firstContext = k }
                            else if (!inContext) break
                            k++; continue
                        }
                        inContext = false
                        if (x.trimStart().startsWith("**Context:**") && firstContext < 0) firstContext = k
                        val got = idIn(x)
                        if (got != null) {
                            term = k; id = got
                            if (firstContext < 0) { if (ownId.matches(x.trim())) firstContext = k else idOnWords = true }
                            break
                        }
                        k++
                    }
                    if (term >= 0) {
                        end = term
                        // A text-style context's "**Linked:**" line comes after its id.
                        var n = end + 1
                        while (true) {
                            var b = n
                            while (b < lines.size && lines[b].isBlank()) b++
                            if (b < lines.size && lines[b].trimStart().startsWith("**Linked:**")) { end = b; n = b + 1 } else break
                        }
                        middleEnd = if (firstContext >= 0) firstContext else term + 1
                    } else {
                        // No id: the paragraphs under the quote, up to the next quote, heading or the end.
                        var e = h
                        while (e < lines.size && !lines[e].startsWith(">") && !heading.containsMatchIn(lines[e])) e++
                        while (e > h && lines[e - 1].isBlank()) e--
                        end = e - 1
                        middleEnd = e
                    }
                }
                val midLines = if (middleEnd > h) lines.subList(h, middleEnd).toMutableList() else mutableListOf()
                if (idOnWords && midLines.isNotEmpty()) midLines[midLines.size - 1] = endId.replace(midLines.last(), "")
                val mid = midLines.joinToString("\n")
                flush()
                out += Piece(QUOTE, lines.subList(i, end + 1).toList(), id, hk, norm(mid))
                i = end + 1
                continue
            }
            text += l
            i++
        }
        flush()
        return out
    }

    /** The pieces back into lines: one blank line around each block, never two in a row outside code. */
    private fun join(out: List<Out>): String {
        val lines = ArrayList<String>()
        var blankNext = false
        for (o in out) {
            if (o.block) {
                if (lines.isNotEmpty() && lines.last().isNotBlank()) lines += ""
                lines += o.lines
                blankNext = true
            } else {
                if (blankNext && o.lines.firstOrNull()?.isNotBlank() == true) lines += ""
                lines += o.lines
                blankNext = false
            }
        }
        val tidy = ArrayList<String>()
        var fence = false
        for (l in lines) {
            if (l.trimStart().startsWith("```") || l.trimStart().startsWith("~~~")) fence = !fence
            if (!fence && l.isBlank() && (tidy.isEmpty() || tidy.last().isBlank())) continue
            tidy += (if (!fence && l.isBlank()) "" else l)
        }
        while (tidy.isNotEmpty() && tidy.last().isBlank()) tidy.removeAt(tidy.size - 1)
        return tidy.joinToString("\n")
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
