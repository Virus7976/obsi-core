package app.obsi.core.search

import java.text.Normalizer

/*
 * Word matching, the same as the Clips plugin (src/text.ts), so a search finds the same highlights in the apps
 * as in Obsidian: the exact piece wins, then the start of a word, then a small typo, then the letters in order.
 */
object Words {
    /** Lowercase words only: no marks, accents or punctuation. */
    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD).replace(Regex("[\\u0300-\\u036f]"), "").lowercase()
            .replace(Regex("[’‘`]"), "'").replace("'", "").replace(Regex("[^a-z0-9]+"), " ").trim()

    /** A short stable id for a text: two FNV-1a hashes in base 36, as Clips makes them. */
    fun hashId(text: String): String {
        var a = 0x811c9dc5.toInt()
        var b = 0x01000193 xor text.length
        for (ch in text) {
            val c = ch.code
            a = (a xor c) * 0x01000193
            b = (b xor c) * 0x5bd1e995
            b = b xor (b ushr 15)
        }
        return a.toUInt().toString(36).padStart(7, '0') + b.toUInt().toString(36).padStart(7, '0')
    }

    /** Edit distance, giving up once it is over max. */
    fun editDistance(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            var best = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                if (cur[j] < best) best = cur[j]
            }
            if (best > max) return max + 1
            prev = cur
        }
        return prev[b.length]
    }

    /** A matched piece of text: start and end. */
    data class Match(val score: Int, val ranges: List<IntRange>)

    private val wordRe = Regex("[a-z0-9']+")
    private fun boundary(c: Char) = !(c in 'a'..'z' || c in '0'..'9')

    /** How well one query word matches a lowercase text. Null when it does not match. */
    fun matchWord(word: String, lower: String): Match? {
        val at = lower.indexOf(word)
        if (at >= 0) {
            var start = at
            var s = at
            while (s >= 0) {
                if (s == 0 || boundary(lower[s - 1])) { start = s; break }
                s = lower.indexOf(word, s + 1)
            }
            val wordStart = start == 0 || boundary(lower[start - 1])
            return Match(if (wordStart) 12 else 8, listOf(start until start + word.length))
        }
        // A small typo, only in longer words: in short words it matches too much ("rest" would find "best").
        if (word.length >= 5) {
            val max = if (word.length >= 8) 2 else 1
            for (m in wordRe.findAll(lower)) {
                val w = m.value
                val piece = if (w.length > word.length) w.substring(0, word.length) else w
                if (editDistance(word, piece, max) <= max) return Match(5, listOf(m.range.first until m.range.first + piece.length))
            }
        }
        // Letters in order inside one word, starting with its first letter: "tmrw" finds "tomorrow".
        if (word.length >= 4) {
            for (m in wordRe.findAll(lower)) {
                val w = m.value
                if (w[0] != word[0] || w.length < word.length || w.length > word.length * 3) continue
                val ranges = ArrayList<IntRange>()
                var from = 0
                var ok = true
                for (ch in word) {
                    val i = w.indexOf(ch, from)
                    if (i < 0) { ok = false; break }
                    val p = m.range.first + i
                    if (ranges.isNotEmpty() && ranges.last().last + 1 == p) ranges[ranges.size - 1] = ranges.last().first..p
                    else ranges.add(p..p)
                    from = i + 1
                }
                if (ok) return Match(2, ranges)
            }
        }
        return null
    }

    /** Every query word must match. The total score and the matched ranges, or null. */
    fun fuzzyMatch(query: String, text: String): Match? {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return Match(0, emptyList())
        val lower = text.lowercase()
        var score = 0
        val ranges = ArrayList<IntRange>()
        for (w in words) {
            val m = matchWord(w, lower) ?: return null
            score += m.score
            ranges += m.ranges
        }
        ranges.sortBy { it.first }
        val merged = ArrayList<IntRange>()
        for (r in ranges) {
            val last = merged.lastOrNull()
            if (last != null && r.first <= last.last + 1) merged[merged.size - 1] = last.first..maxOf(last.last, r.last)
            else merged.add(r)
        }
        return Match(score, merged)
    }

    /** Cuts text to about n letters at a word end, with an ellipsis. */
    fun clip(text: String, n: Int): String {
        if (text.length <= n) return text
        val cut = text.substring(0, n)
        val sp = cut.lastIndexOf(' ')
        return (if (sp > n * 0.6) cut.substring(0, sp) else cut).replace(Regex("[\\s,.;:]+$"), "") + "…"
    }

    /** Where the first of these words (or a longer form) is in the text, or -1. A word matches on its stem. */
    fun firstWordAt(text: String, words: List<String>): Int {
        val low = text.lowercase()
        var at = -1
        for (w in words) {
            val word = w.lowercase().trim()
            if (word.length < 3) continue
            val stem = if (word.length > 5) word.substring(0, word.length - 2) else word
            val m = Regex("\\b" + Regex.escape(stem)).find(low)
            if (m != null && (at < 0 || m.range.first < at)) at = m.range.first
        }
        return at
    }

    /** Like [clip], but a long text with one of [words] only further in shows the piece around that word. */
    fun clipAround(text: String, n: Int, words: List<String>): String {
        if (text.length <= n || words.isEmpty()) return clip(text, n)
        val at = firstWordAt(text, words)
        if (at < 0 || at + 12 <= n) return clip(text, n)
        var from = maxOf(0, at - n / 3)
        val sp = text.indexOf(' ', from)
        if (from > 0 && sp > 0 && sp < at) from = sp + 1
        return "…" + clip(text.substring(from), n)
    }
}
