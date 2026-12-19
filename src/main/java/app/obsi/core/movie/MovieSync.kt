package app.obsi.core.movie

import app.obsi.core.data.Cue
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Keeping the words in time with the movie by themselves.
 *
 * A player on this phone tells its own place, so the words follow it exactly, pauses and jumps too. A
 * movie on a TV is synced by listening for a few seconds: the words heard are found in the subtitles and
 * the subtitles move to match, then the microphone goes off. Tapping a line you just heard does the same
 * by hand. Two syncs far apart also catch subtitles made for another frame rate (23.976 against 25), which
 * otherwise drift further off as the film goes on.
 *
 * Kept apart from the phone so every rule here can be tested.
 */
object MovieSync {
    const val HEARD = "heard"
    const val TAP = "tap"
    const val TIME = "time"

    /** Seconds the phone listens for one sync. */
    const val CLIP_SEC = 12
    /** About how long after a line starts you tap it, having just heard it. */
    const val REACTION = 1.0
    /** One step of Words come too early / too late. */
    const val STEP = 0.5
    /** Two syncs at least this far apart, in subtitle seconds, can tell how fast the subtitles run. */
    const val RATE_SPAN = 8 * 60.0
    /** The first search for heard words: this many seconds either side of where the movie should be. */
    const val NEAR = 5 * 60.0
    /** A sync that moves the words less than this leaves them where they are. */
    const val KEEP = 0.15
    /** One step of the speech picture, in seconds. */
    const val FRAME = 0.1

    /** Frame-rate mix-ups: subtitles made for 23.976, 24 or 25 frames a second, played at another. */
    val RATES = doubleArrayOf(1.0, 25 / 23.976, 23.976 / 25, 25.0 / 24, 24.0 / 25)

    /**
     * True while Mark quote needs the microphone's last 30 seconds: listening with no subtitles, or before
     * the first sync. Once synced, a listening movie marks by its clock, and the microphone stays off.
     */
    fun usesEars(m: Movie): Boolean = m.mode == Movies.LISTEN && (m.subs.isBlank() || !m.clockKnown)

    // ---------- finding heard words in the subtitles ----------

    /** Lines [first]..[last] hold the words heard. [sure]: clearly them, not a guess. */
    data class Hit(val first: Int, val last: Int, val score: Double, val sure: Boolean)

    private val common = setOf(
        "the", "a", "an", "and", "or", "but", "to", "of", "in", "on", "at", "is", "it", "i", "you", "he", "she", "we", "they",
        "me", "my", "your", "be", "was", "are", "that", "this", "for", "with", "not", "no", "yes", "so", "do", "what", "oh",
        "just", "all", "him", "her", "his", "them", "uh", "um", "yeah", "okay", "ok", "hey", "well",
    )

    fun words(s: String): List<String> = s.lowercase().replace('\u2019', '\'').replace(Regex("<[^>]+>"), " ")
        .replace(Regex("""[^\p{L}\p{N}' ]+"""), " ").split(' ').map { it.trim('\'') }.filter { it.isNotEmpty() }

    /** The same word, allowing one letter wrong in a longer word: what a phone hears in a noisy room. */
    internal fun same(a: String, b: String): Boolean {
        if (a == b) return true
        if (a.length < 4 || b.length < 4 || abs(a.length - b.length) > 1) return false
        if (a.length == b.length) {
            var diff = 0
            for (i in a.indices) if (a[i] != b[i] && ++diff > 1) return false
            return true
        }
        val (s, l) = if (a.length < b.length) a to b else b to a
        var i = 0; var j = 0; var skipped = false
        while (i < s.length && j < l.length) {
            if (s[i] == l[j]) { i++; j++ } else { if (skipped) return false; skipped = true; j++ }
        }
        return true
    }

    /**
     * The subtitle lines that hold [heard], about [CLIP_SEC] seconds of what the phone heard. Looks within
     * [NEAR] of [nearSec] (subtitle time) first, then the whole film when that is not clear. Null when the
     * words are not clearly anywhere: then nothing moves.
     */
    fun bestLines(heard: String, cues: List<Cue>, nearSec: Double? = null): Hit? {
        val h = words(heard)
        if (h.size < 3 || cues.isEmpty()) return null
        val key = h.filter { it !in common && it.length > 1 }.distinct()
        val pairs = h.zipWithNext { a, b -> "$a $b" }.toSet()
        val possible = (key.size + 2.0 * pairs.size).coerceAtMost(40.0)
        val cueWords = cues.map { words(it.text) }
        val span = CLIP_SEC + 3.0

        fun search(from: Int, to: Int): Hit? {
            val runs = ArrayList<Hit>()
            for (i in from..to) {
                val seen = HashSet<String>(); val seenPairs = HashSet<String>()
                var first = -1; var last = -1
                var j = i
                while (j < cues.size && cues[j].start <= cues[i].start + span) {
                    var hit = false
                    for (x in cueWords[j]) {
                        val k = key.firstOrNull { it !in seen && same(it, x) }
                        if (k != null) { seen += k; hit = true }
                    }
                    for (p in cueWords[j].zipWithNext { a, b -> "$a $b" }) if (p in pairs && seenPairs.add(p)) hit = true
                    if (hit) { if (first < 0) first = j; last = j }
                    j++
                }
                // A run is counted from its first line with a hit; the same run from an earlier start adds nothing.
                if (first != i) continue
                runs += Hit(first, last, seen.size + 2.0 * seenPairs.size, false)
            }
            // The same words found over fewer seconds win: a word heard once may also sit in the line before.
            val best = runs.maxWithOrNull(compareBy<Hit> { it.score }.thenBy { cues[it.first].start - cues[it.last].start }) ?: return null
            // Somewhere else in the film that fits nearly as well: a common phrase, not proof.
            val rival = runs.filter { abs(cues[it.first].start - cues[best.first].start) > span }.maxOfOrNull { it.score } ?: 0.0
            val sure = best.score >= 4 && best.score >= 0.3 * possible && rival <= best.score * 0.75
            return best.copy(sure = sure)
        }

        if (nearSec != null) {
            val from = cues.indexOfFirst { it.start >= nearSec - NEAR }.takeIf { it >= 0 }
            val to = cues.indexOfLast { it.start <= nearSec + NEAR }
            if (from != null && to >= from) search(from, to)?.takeIf { it.sure }?.let { return it }
        }
        return search(0, cues.lastIndex)?.takeIf { it.sure }
    }

    // ---------- when the heard lines were said ----------

    /**
     * One flag per [FRAME] of [pcm] (16-bit mono at [rate]): true where someone seems to speak. The low hum of
     * music and explosions is taken out first. All false when the sound is flat, with no clear speech in it.
     */
    fun speechFrames(pcm: ShortArray, rate: Int): BooleanArray {
        val n = (rate * FRAME).toInt().coerceAtLeast(1)
        val frames = pcm.size / n
        if (frames < 5) return BooleanArray(frames)
        val rms = DoubleArray(frames)
        var prev = 0.0
        for (f in 0 until frames) {
            var s = 0.0
            for (i in f * n until (f + 1) * n) {
                val x = pcm[i].toDouble()
                val y = x - 0.95 * prev
                prev = x
                s += y * y
            }
            rms[f] = sqrt(s / n)
        }
        val sorted = rms.sorted()
        val floor = sorted[frames / 5]
        val peak = sorted[frames * 9 / 10]
        if (peak < 150 || peak < floor * 1.6) return BooleanArray(frames)
        val thr = floor + 0.35 * (peak - floor)
        val raw = BooleanArray(frames) { rms[it] > thr }
        // A short dip between two words is still speech.
        return BooleanArray(frames) { raw[it] || (it in 1 until frames - 1 && raw[it - 1] && raw[it + 1]) }
    }

    /**
     * Where the subtitles were when the clip began, in subtitle seconds: the place where lines [hit] line up
     * best with the speech heard. Only places that keep those lines inside the clip are tried. With no clear
     * speech, the lines are put in the middle of the clip.
     */
    fun clipStart(speech: BooleanArray, cues: List<Cue>, hit: Hit): Double {
        val clip = speech.size * FRAME
        val a = cues[hit.first].start
        val b = cues[hit.last].let { it.start + it.dur }
        val middle = (a + b) / 2 - clip / 2
        val spoken = speech.count { it }
        if (spoken < 3 || spoken > speech.size - 3) return middle
        var lo = b - clip - 1.0
        var hi = a + 1.0
        if (lo > hi) { lo = middle - 2.0; hi = middle + 2.0 }
        val near = cues.indices.filter { cues[it].start + cues[it].dur >= lo && cues[it].start <= hi + clip }
        val tries = ArrayList<Pair<Double, Int>>()
        var d = lo
        while (d <= hi + 1e-9) {
            var agree = 0
            for (f in speech.indices) {
                val t = d + (f + 0.5) * FRAME
                val said = near.any { cues[it].start <= t && t < cues[it].start + cues[it].dur }
                if (said == speech[f]) agree++
            }
            tries += d to agree
            d += 0.05
        }
        val top = tries.maxOf { it.second }
        val typical = tries.map { it.second }.sorted()[tries.size / 2]
        // A flat picture (everything fits about as well): no better than the middle.
        if (top - typical < 3) return middle
        val best = tries.filter { it.second == top }.map { it.first }
        return best.average()
    }

    /**
     * Where the subtitles were when the clip began, from heard pieces that come with their own times
     * (seconds into the clip): each piece is matched to the line it starts in, and the middle answer wins.
     * Null when no piece can be placed.
     */
    fun clipStartTimed(pieces: List<Pair<Double, String>>, cues: List<Cue>, hit: Hit): Double? {
        val from = (hit.first - 1).coerceAtLeast(0)
        val to = (hit.last + 1).coerceAtMost(cues.lastIndex)
        val guesses = pieces.filter { it.first >= 0 }.mapNotNull { (at, text) ->
            val head = words(text).take(4)
            if (head.size < 2) return@mapNotNull null
            val k = (from..to).maxByOrNull { i -> val w = words(cues[i].text); head.count { h -> w.any { same(h, it) } } } ?: return@mapNotNull null
            val got = words(cues[k].text).let { w -> head.count { h -> w.any { same(h, it) } } }
            if (got < 2) null else cues[k].start - at
        }.sorted()
        return guesses.getOrNull(guesses.size / 2)
    }

    // ---------- moving the words ----------

    /** The frame-rate mix-up that [fit] is, measured over [span] subtitle seconds; null when it is none of them. */
    fun snapRate(fit: Double, span: Double): Double? {
        val tol = maxOf(0.0015, 1.5 / span)
        val best = RATES.minByOrNull { abs(it - fit) } ?: return null
        return best.takeIf { abs(it - fit) <= tol }
    }

    /**
     * [m] after learning that subtitle time [sub] (as in the file, before [Movie.subRate]) was being said at
     * [atMs]. A TV clock not set yet goes to that line. Otherwise the words move: by an offset, and by a
     * speed as well once two syncs far apart show the subtitles run at another frame rate.
     */
    fun apply(m: Movie, sub: Double, atMs: Long, how: String, nowMs: Long): Movie {
        val rate = m.subRate.takeIf { it > 0 } ?: 1.0
        if (m.mode != Movies.PHONE && !m.clockKnown) {
            val said = sub * rate + m.shiftSec
            val set = MovieClock.set(m, said + (nowMs - atMs) / 1000.0, nowMs)
            return set.copy(syncHow = how, syncedAt = nowMs, syncSub = sub, syncMovie = said, syncShift = m.shiftSec)
        }
        val movie = MovieClock.at(m, atMs)
        var r = rate
        var aSub = m.syncSub
        var aMovie = m.syncMovie
        if (aSub < 0) { aSub = sub; aMovie = movie }
        else if (abs(sub - aSub) >= RATE_SPAN) {
            val snap = snapRate((movie - aMovie) / (sub - aSub), abs(sub - aSub))
            // Not a frame-rate mix-up: the movie jumped (a skip on the TV). Start over from here.
            if (snap != null) r = snap else { aSub = sub; aMovie = movie }
        } else if (abs((movie - sub * r) - (aMovie - aSub * r)) > 30) { aSub = sub; aMovie = movie }
        // A change too small to see keeps the words as they are: moving them lays the whole page out again.
        val shift = (movie - sub * r).let { if (r == rate && abs(it - m.shiftSec) < KEEP) m.shiftSec else round2(it) }
        return m.copy(subRate = r, shiftSec = shift, syncHow = how, syncedAt = nowMs, syncSub = aSub, syncMovie = aMovie, syncShift = shift)
    }

    /** You tapped the line starting at [shownStart] (as shown, speed included) because you just heard it. */
    fun tapped(m: Movie, shownStart: Double, nowMs: Long): Movie =
        apply(m, shownStart / (m.subRate.takeIf { it > 0 } ?: 1.0), nowMs - (REACTION * 1000).roundToLong(), TAP, nowMs)

    /** The words come [by] seconds later (plus) or earlier (minus). The first sync moves with them, so a later one still fits. */
    fun nudge(m: Movie, by: Double): Movie =
        m.copy(shiftSec = round2(m.shiftSec + by), syncMovie = if (m.syncSub >= 0) m.syncMovie + by else m.syncMovie)

    /** You set the TV clock by hand: what earlier syncs measured no longer fits it. */
    fun timeSet(m: Movie, nowMs: Long): Movie = m.copy(syncHow = TIME, syncedAt = nowMs, syncSub = -1.0, syncShift = m.shiftSec)

    /** New subtitles: nothing measured on the old ones carries over. */
    fun fresh(m: Movie): Movie = m.copy(subRate = 1.0, syncHow = "", syncedAt = 0L, syncSub = -1.0, syncShift = 0.0)

    // ---------- saying it ----------

    /** How far the words were moved by hand since the last sync, in plain words; "" when not at all. */
    fun movedWords(m: Movie): String {
        val v = m.shiftSec - (if (m.syncedAt > 0) m.syncShift else 0.0)
        if (abs(v) < 0.05) return ""
        val s = fmt(abs(v))
        return if (v > 0) "Words moved $s s later" else "Words moved $s s earlier"
    }

    /** "just now", "1 min ago", "25 min ago", "2 h ago". */
    fun ago(ms: Long): String {
        val min = ms / 60_000L
        return when {
            min < 1 -> "just now"
            min < 60 -> "$min min ago"
            else -> "${min / 60} h ago"
        }
    }

    /**
     * The one line on the live words page that says whether the words are in time. [playerPlace]: the
     * movie plays in an app on this phone that tells its place.
     */
    fun status(m: Movie, playerPlace: Boolean, nowMs: Long): String = when {
        m.mode == Movies.PHONE && playerPlace && m.clockKnown -> "In sync with ${m.playerName.ifBlank { "the player" }}"
        m.syncedAt > 0 && m.syncHow == HEARD -> "Synced by listening ${ago(nowMs - m.syncedAt)}"
        m.syncedAt > 0 && m.syncHow == TAP -> "Synced by a tap ${ago(nowMs - m.syncedAt)}"
        m.syncedAt > 0 && m.syncHow == TIME -> "Time set by hand ${ago(nowMs - m.syncedAt)}"
        else -> "Not synced. Tap a line you just heard."
    }

    /** When the next check by listening is due, after [good] syncs in a row worked or [failed] in a row did not. */
    fun nextCheckMs(good: Int, failed: Int): Long = when {
        failed in 1..2 -> 60_000L
        failed > 2 -> 5 * 60_000L
        good <= 1 -> 3 * 60_000L
        good == 2 -> 8 * 60_000L
        else -> 15 * 60_000L
    }

    private fun round2(v: Double) = Math.round(v * 100) / 100.0
    private fun fmt(v: Double): String = if (abs(v - Math.round(v)) < 0.05) Math.round(v).toString() else String.format(java.util.Locale.US, "%.1f", v)
}
