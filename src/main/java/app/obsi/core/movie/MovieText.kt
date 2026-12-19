package app.obsi.core.movie

import app.obsi.core.data.Cue
import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors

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

/** The movie's note in the vault: one note per movie, its quotes in movie order. */
object MovieNote {
    fun fileName(m: Movie, pattern: String = ""): String {
        val raw = if (pattern.isBlank()) m.label else pattern
            .replace("{title}", m.title).replace("{year}", if (m.year > 0) m.year.toString() else "")
            .replace("{season}", m.season.takeIf { it > 0 }?.toString().orEmpty()).replace("{episode}", m.episode.takeIf { it > 0 }?.toString().orEmpty())
            .replace("{episode_title}", m.episodeName)
            .replace("()", "").replace(Regex("""\s+"""), " ")
        return raw.replace(Regex("""[\\/:*?"<>|#^\[\]]"""), "").trim().ifBlank { m.label.ifBlank { "Movie" } }
    }

    fun markdown(m: Movie, watched: String, today: String = watched): String = buildString {
        fun q(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        append("---\n")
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
        append("---\n\n")
        if (m.review.isNotBlank()) append("## Review\n\n").append(m.review.trim()).append("\n\n")
        for (h in m.quotes.sortedBy { quoteOrder(it.startSec) }) {
            val dot = HighlightColors.getOrNull(h.color)?.emoji.orEmpty()
            val lines = h.text.trim().lines().filter { it.isNotBlank() }
            lines.forEachIndexed { i, line -> append("> ").append(if (i == 0 && dot.isNotEmpty()) "$dot " else "").append(line.trim()).append('\n') }
            if (h.startSec >= 0) append("> — ").append(movieTime(h.startSec)).append('\n')
            if (h.note.isNotBlank()) append('\n').append(h.note.trim()).append('\n')
            if (h.tags.isNotEmpty()) append('\n').append(h.tags.joinToString(" ") { "#$it" }).append('\n')
            append('\n')
        }
    }.trimEnd() + "\n"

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
