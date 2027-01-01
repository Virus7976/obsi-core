package app.obsi.core.source

import app.obsi.core.data.Cue

/**
 * Lines up a passage of a clip with the captions of a longer video, to tell whether the clip was cut from it and
 * where. Pure Kotlin on word lists, no network and no phone, so it is tested on the computer.
 *
 * Two steps, the way long-read aligners work:
 * 1. Seed: every run of [SHINGLE] words of the passage is looked up in the video's words. Each hit votes for an
 *    offset (video word number minus passage word number). The offset with the most votes is roughly where it is.
 * 2. Refine: Smith-Waterman on words around that place, with near words counted as the same (auto captions on
 *    both sides hear "living" and "live", "gonna" and "gunna"). The aligned words give the exact place.
 *
 * Confidence is the share of the passage's words that lined up. Auto captions of the very same audio disagree on
 * 5 to 15 percent of words, so a real match is rarely 1.0; [CONFIRMED] and [LIKELY] allow for that.
 */
object SourceAlign {
    /** This share of the words lined up, and at least [CONFIRMED_WORDS] of them: the clip is from this video. */
    const val CONFIRMED = 0.75
    const val CONFIRMED_WORDS = 12
    /** This share, and at least [LIKELY_WORDS] words: most likely from it, shown as a close match. Under it, rejected. */
    const val LIKELY = 0.55
    const val LIKELY_WORDS = 8
    /** Words in a seed run. Short passages fall back to [SHINGLE_SHORT]. */
    const val SHINGLE = 5
    const val SHINGLE_SHORT = 3
    /** A seed run found more often than this in the video is filler ("you know what i mean") and gets no vote. */
    const val COMMON_RUN = 12
    /** Smith-Waterman scores. */
    const val SCORE_MATCH = 2
    const val SCORE_MISMATCH = -1
    const val SCORE_GAP = -1
    /** The longest passage aligned at once, in words. Longer ones are told by their first words. */
    const val MAX_PASSAGE = 400
    /** Words of the video either side of the seed that the refine step looks at. */
    const val PAD_WORDS = 60
    /** Words taken per step when a found source is followed forward or back through the clip. */
    const val STEP_WORDS = 40

    /** One spoken word and the second it starts. */
    data class Word(val w: String, val t: Double)

    /**
     * Where a passage lines up in a video: passage words [pFrom]..[pTo] and video words [cFrom]..[cTo] (inclusive),
     * [matched] words the same, and [confidence] = matched / passage words.
     */
    data class Hit(val pFrom: Int, val pTo: Int, val cFrom: Int, val cTo: Int, val matched: Int, val confidence: Double)

    private val tags = Regex("""\[[^\]]*]|\([^)]*\)|[♪♫]|>>""")
    private val numbers = mapOf(
        "zero" to "0", "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5", "six" to "6", "seven" to "7",
        "eight" to "8", "nine" to "9", "ten" to "10", "eleven" to "11", "twelve" to "12", "thirteen" to "13", "fourteen" to "14",
        "fifteen" to "15", "sixteen" to "16", "seventeen" to "17", "eighteen" to "18", "nineteen" to "19", "twenty" to "20",
        "thirty" to "30", "forty" to "40", "fifty" to "50", "sixty" to "60", "seventy" to "70", "eighty" to "80", "ninety" to "90",
        "hundred" to "100", "thousand" to "1000", "million" to "1000000",
    )

    /** A word as it is compared: lower case, no punctuation, number words as digits. */
    fun normWord(w: String): String = numbers[w] ?: w

    /** The words of one piece of text, compared form. Caption tags like [Music] and (laughs) say nothing and go. */
    fun tokens(text: String): List<String> = SourceRules.tokens(text.replace(tags, " ")).map(::normWord)

    /**
     * The spoken words of [cues] with the second each starts. Auto captions carry each word's own time; hand-made
     * ones do not, and then the words are spread over the cue by their length.
     */
    fun words(cues: List<Cue>): List<Word> {
        val out = ArrayList<Word>()
        for (c in cues) {
            val raw = c.text.replace(tags, " ").split(Regex("""\s+""")).filter { it.isNotBlank() }
            val offs = c.offs?.takeIf { it.size == raw.size }
            val total = raw.sumOf { it.length }.coerceAtLeast(1)
            var before = 0
            raw.forEachIndexed { i, r ->
                val t = c.start + (offs?.get(i) ?: (c.dur * before / total))
                before += r.length
                // One raw word can be two compared words ("rock'n'roll" stays one, "9/11" becomes two).
                for (w in SourceRules.tokens(r)) out += Word(normWord(w), t)
            }
        }
        return out
    }

    /** The words that start in [from]..[to] seconds, as word numbers in [ws]. */
    fun range(ws: List<Word>, from: Double, to: Double): IntRange {
        val a = ws.indexOfFirst { it.t >= from - 1e-6 }
        if (a < 0) return IntRange.EMPTY
        val b = ws.indexOfLast { it.t <= to + 1e-6 }
        return if (b < a) IntRange.EMPTY else a..b
    }

    /** What a hit means: [ClipOrigin.CONFIRMED], [ClipOrigin.LIKELY] or [ClipOrigin.NONE]. */
    fun status(h: Hit?): String = when {
        h == null -> app.obsi.core.data.ClipOrigin.NONE
        h.confidence >= CONFIRMED && h.matched >= CONFIRMED_WORDS -> app.obsi.core.data.ClipOrigin.CONFIRMED
        h.confidence >= LIKELY && h.matched >= LIKELY_WORDS -> app.obsi.core.data.ClipOrigin.LIKELY
        else -> app.obsi.core.data.ClipOrigin.NONE
    }

    /** The most voted offset (video word − passage word), or null when no seed run of the passage is in the video. */
    internal fun seed(p: List<String>, c: List<String>): Int? {
        if (p.isEmpty() || c.isEmpty()) return null
        for (k in listOf(SHINGLE, SHINGLE_SHORT)) {
            if (p.size < k || c.size < k) continue
            val index = HashMap<String, MutableList<Int>>()
            for (j in 0..c.size - k) index.getOrPut(c.subList(j, j + k).joinToString(" ")) { ArrayList(2) }.add(j)
            val votes = HashMap<Int, Int>()
            for (i in 0..p.size - k) {
                val at = index[p.subList(i, i + k).joinToString(" ")] ?: continue
                if (at.size > COMMON_RUN) continue
                for (j in at) votes.merge(j - i, 1, Int::plus)
            }
            if (votes.isEmpty()) continue
            // Neighbouring offsets count together: a dropped or added word moves the diagonal by one.
            val best = votes.keys.maxWithOrNull(compareBy<Int> { d -> (-3..3).sumOf { votes[d + it] ?: 0 } }.thenBy { -it }) ?: continue
            return best
        }
        return null
    }

    /** Smith-Waterman of passage [p] against video words [c] in [lo] until [hi]. Null when nothing lines up. */
    internal fun refine(p0: List<String>, c: List<String>, lo: Int, hi: Int): Hit? {
        val p = if (p0.size > MAX_PASSAGE) p0.subList(0, MAX_PASSAGE) else p0
        val a = lo.coerceIn(0, c.size)
        val b = hi.coerceIn(a, c.size)
        val n = p.size
        val m = b - a
        if (n == 0 || m == 0) return null
        // Directions for the way back: 0 start, 1 diagonal, 2 up (skip a passage word), 3 left (skip a video word).
        val dir = ByteArray((n + 1) * (m + 1))
        var prev = IntArray(m + 1)
        var cur = IntArray(m + 1)
        var best = 0
        var bi = 0
        var bj = 0
        for (i in 1..n) {
            cur[0] = 0
            val pw = p[i - 1]
            for (j in 1..m) {
                val same = SourceRules.near(pw, c[a + j - 1])
                val diag = prev[j - 1] + if (same) SCORE_MATCH else SCORE_MISMATCH
                val up = prev[j] + SCORE_GAP
                val left = cur[j - 1] + SCORE_GAP
                var v = 0
                var d: Byte = 0
                if (diag > v) { v = diag; d = 1 }
                if (up > v) { v = up; d = 2 }
                if (left > v) { v = left; d = 3 }
                cur[j] = v
                dir[i * (m + 1) + j] = d
                if (v > best) { best = v; bi = i; bj = j }
            }
            val t = prev; prev = cur; cur = t
        }
        if (best <= 0) return null
        var i = bi
        var j = bj
        var matched = 0
        var firstI = bi
        var firstJ = bj
        while (i > 0 && j > 0) {
            when (dir[i * (m + 1) + j].toInt()) {
                1 -> {
                    if (SourceRules.near(p[i - 1], c[a + j - 1])) { matched++; firstI = i; firstJ = j }
                    i--; j--
                }
                2 -> i--
                3 -> j--
                else -> break
            }
        }
        if (matched == 0) return null
        return Hit(firstI - 1, bi - 1, a + firstJ - 1, a + bj - 1, matched, matched.toDouble() / n)
    }

    /** Where passage [p] lines up in video words [c], anywhere in the video. Null when it does not. */
    fun align(p: List<String>, c: List<String>): Hit? {
        val d = seed(p, c) ?: return null
        val n = minOf(p.size, MAX_PASSAGE)
        return refine(p, c, d - PAD_WORDS, d + n + PAD_WORDS)
    }

    /** Where passage [p] lines up in video words [c] near word [around] only: no seed, for following a source. */
    fun alignNear(p: List<String>, c: List<String>, around: Int): Hit? {
        val n = minOf(p.size, MAX_PASSAGE)
        return refine(p, c, around - PAD_WORDS / 2, around + n + PAD_WORDS / 2)
    }

    /**
     * Follows a found source forward through the clip: clip words after [pEnd] keep lining up with video words
     * after [cEnd], [STEP_WORDS] at a time, until they stop (the clip moved on to another source). Gives the last
     * clip word and video word that still line up.
     */
    fun extend(clip: List<String>, video: List<String>, pEnd: Int, cEnd: Int): Pair<Int, Int> {
        var p = pEnd
        var c = cEnd
        while (p + 1 < clip.size && c + 1 < video.size) {
            val step = clip.subList(p + 1, minOf(clip.size, p + 1 + STEP_WORDS))
            val h = alignNear(step, video, c + 1) ?: break
            val span = h.pTo - h.pFrom + 1
            // The step lines up from its first words, right after where the last one ended, with most words the same.
            if (h.pFrom > 4 || h.cFrom > c + 1 + 8 || h.cFrom < c - 2) break
            if (h.matched < minOf(LIKELY_WORDS, (step.size + 1) / 2) || h.matched.toDouble() / span < LIKELY) break
            p += h.pTo + 1
            c = h.cTo
            // It stopped lining up inside this step: the clip moved on to another source there.
            if (h.pTo < step.size - 1 - 4) break
        }
        return p to c
    }

    /** [extend] backwards: the first clip word and video word before [pStart] and [cStart] that still line up. */
    fun extendBack(clip: List<String>, video: List<String>, pStart: Int, cStart: Int): Pair<Int, Int> {
        val (p, c) = extend(clip.asReversed(), video.asReversed(), clip.size - 1 - pStart, video.size - 1 - cStart)
        return (clip.size - 1 - p) to (video.size - 1 - c)
    }
}
