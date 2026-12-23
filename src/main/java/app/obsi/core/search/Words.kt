package app.obsi.core.search

import java.text.Normalizer

/*
 * Word matching, the same as the Clips plugin (src/text.ts), so a search finds the same highlights in the apps
 * as in Obsidian: the exact piece wins, then the start of a word, then a small typo, then the letters in order.
 */
object Words {
    /**
     * Lowercase words only: no marks, accents or punctuation, as Clips' normalize (0.16.0 and later). Letters of
     * every script count. Chinese and Japanese have no spaces, so each of their characters is a word.
     */
    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD).replace(Regex("\\p{M}+"), "").lowercase(java.util.Locale.ROOT)
            .replace(Regex("[’‘`']"), "").replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .let { spaceHanKana(it) }.replace(Regex("\\s+"), " ").trim()

    /** A space on each side of every Chinese or Japanese character. Done by hand: Android's regex has no script names. */
    private fun spaceHanKana(s: String): String {
        if (s.none { it.code >= 0x3000 }) return s
        val sb = StringBuilder(s.length * 2)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val n = Character.charCount(cp)
            val script = Character.UnicodeScript.of(cp)
            if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA || script == Character.UnicodeScript.KATAKANA) {
                sb.append(' ').append(s, i, i + n).append(' ')
            } else sb.append(s, i, i + n)
            i += n
        }
        return sb.toString()
    }

    /** The key Clips used before 0.16.0 (Latin letters only), kept so the same text gets the same old key. */
    fun legacyNormalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD).replace(Regex("[\\u0300-\\u036f]"), "").lowercase()
            .replace(Regex("[’‘`]"), "'").replace("'", "").replace(Regex("[^a-z0-9]+"), " ").trim()

    /**
     * [text] made easy to search, with where each of its letters came from: lowercase, accents off ("Café" is
     * "cafe"), apostrophes out ("don’t" is "dont"), and every mark that is not a letter or a number a space.
     * [Folded.from] maps a letter of [Folded.text] back to its place in [text], so a match can be shown there.
     */
    class Folded(val text: String, val from: IntArray, val original: String) {
        /** [r], a range in [text], as the range of [original] it came from. */
        fun back(r: IntRange): IntRange {
            val a = from[r.first]
            var b = from[r.last]
            // A letter with an accent, or one from outside the first plane, is more than one char in the original.
            while (b + 1 < original.length && (Character.isLowSurrogate(original[b + 1]) || isMark(original[b + 1].code))) b++
            return a..b
        }

        /** True when [word] (folded, see [queryWords]) is anywhere in the text. Several words may be given, with one space between. */
        fun has(word: String): Boolean = word.isNotEmpty() && (text.contains(word) || (word.indexOf(' ') >= 0 && squeezed.contains(word)))

        /** The text with one space where it had several ("a,  b" folds to "a   b"), so a phrase is found across marks. */
        private val squeezed: String by lazy { text.replace(Regex(" {2,}"), " ") }

        /** How many times [word] is in the text. */
        fun count(word: String): Int {
            if (word.isEmpty()) return 0
            var n = 0
            var i = text.indexOf(word)
            while (i >= 0) { n++; i = text.indexOf(word, i + word.length) }
            return n
        }

        /** Where [word] is in the text, folded, at the start of a word when it is there, else the first place. -1 when not. */
        fun at(word: String): Int {
            if (word.isEmpty()) return -1
            val first = text.indexOf(word)
            var i = first
            while (i >= 0) {
                if (i == 0 || text[i - 1] == ' ') return i
                i = text.indexOf(word, i + 1)
            }
            return first
        }

        /** True when [word] starts a word somewhere in the text. */
        fun startsWord(word: String): Boolean = at(word).let { it >= 0 && (it == 0 || text[it - 1] == ' ') }

        /** Where [word] is in [original] (see [at]), or null. */
        fun find(word: String): IntRange? = at(word).takeIf { it >= 0 }?.let { back(it until it + word.length) }
    }

    private fun isMark(cp: Int): Boolean {
        val t = Character.getType(cp)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt() || t == Character.ENCLOSING_MARK.toInt()
    }

    /** True when [word] (folded, see [queryWords]) is in [text], folded. */
    fun has(text: String, word: String): Boolean = word.isNotEmpty() && text.isNotEmpty() && fold(text).has(word)

    /**
     * [Omni.fuzzy] for a name (a title, a channel), that also finds it without accents or apostrophes: "cafe"
     * finds "Café", "dont" finds "Don't". The better of the plain and the folded match; [Omni.Fuzzy.at] is in [text].
     */
    fun fuzzyName(text: String, word: String): app.obsi.core.data.Omni.Fuzzy? {
        if (word.isEmpty()) return app.obsi.core.data.Omni.Fuzzy(0.0, emptyList())
        val plain = app.obsi.core.data.Omni.fuzzy(text, word)
        val f = fold(text)
        val m = if (f.text == text.lowercase()) null
        else app.obsi.core.data.Omni.fuzzy(f.text, word)?.let { m -> app.obsi.core.data.Omni.Fuzzy(m.score, m.at.map { f.from[it] }.distinct()) }
        var best = if (m != null && (plain == null || m.score > plain.score)) m else plain
        // Initials: "jbp" is Jordan B Peterson, "hl" is Huberman Lab. Beats letters found here and there.
        initials(f, word.lowercase())?.let { i -> if (best == null || i.score > best.score) best = i }
        if (best != null) return best
        // A small slip in a longer word: "petersen" still finds "Peterson". Scored under any real match.
        return typo(f, word.lowercase())
    }

    /** [word] as the first letters of words in a row in [f]: "jbp" in "Jordan B. Peterson". */
    internal fun initials(f: Folded, word: String): app.obsi.core.data.Omni.Fuzzy? {
        if (word.length < 2 || word.length > 8 || word.any { !it.isLetterOrDigit() }) return null
        val t = f.text
        val starts = ArrayList<Int>()
        for (i in t.indices) if (t[i] != ' ' && (i == 0 || t[i - 1] == ' ')) starts += i
        if (starts.size < word.length) return null
        for (s in 0..starts.size - word.length) {
            var ok = true
            for (k in word.indices) if (t[starts[s + k]] != word[k]) { ok = false; break }
            if (ok) {
                val at = (0 until word.length).map { f.from[starts[s + it]] }
                // As strong as the same letters typed in a row, a little more for starting at the first word.
                return app.obsi.core.data.Omni.Fuzzy(110.0 + word.length * 12 + (if (s == 0) 30 else 0), at)
            }
        }
        return null
    }

    private fun typo(f: Folded, word: String): app.obsi.core.data.Omni.Fuzzy? {
        if (word.length < 5) return null
        val m = matchWord(word, f.text) ?: return null
        if (m.score != 5) return null // only the typo branch: the others were already tried by Omni.fuzzy
        val r = m.ranges.first()
        return app.obsi.core.data.Omni.Fuzzy(40.0 + word.length * 2, (r.first..r.last).map { f.from[it] }.distinct())
    }

    private fun dropped(c: Char) = c == '\'' || c == '’' || c == '‘' || c == '`'

    /** See [Folded]. Plain ASCII text takes the quick way, with no change in length. */
    fun fold(text: String): Folded {
        val sb = StringBuilder(text.length)
        var map = IntArray(text.length + 8)
        fun put(c: Char, at: Int) {
            if (sb.length >= map.size) map = map.copyOf(map.size * 2)
            map[sb.length] = at
            sb.append(if (Character.isLetterOrDigit(c)) c else ' ')
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.code < 0x80) {
                if (c != '\'' && c != '`') put(if (c in 'A'..'Z') c + 32 else c, i)
                i++
                continue
            }
            val cp = text.codePointAt(i)
            val n = Character.charCount(cp)
            if (!dropped(c)) {
                val unit = String(Character.toChars(cp))
                if (!isMark(cp)) {
                    val plain = Normalizer.normalize(unit, Normalizer.Form.NFKD)
                    for (ch in plain.lowercase(java.util.Locale.ROOT)) {
                        if (isMark(ch.code) || dropped(ch)) continue
                        put(ch, i)
                    }
                }
            }
            i += n
        }
        return Folded(sb.toString(), map.copyOf(sb.length), text)
    }

    /** The words of a search, folded as [fold] does, so "Don’t café" looks for "dont" and "cafe". */
    fun queryWords(query: String): List<String> = fold(query).text.split(' ').filter { it.isNotEmpty() }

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

    private val wordRe = Regex("[\\p{L}\\p{N}']+")
    private fun boundary(c: Char) = !(c in 'a'..'z' || c in '0'..'9' || (c.code >= 0x80 && Character.isLetterOrDigit(c)))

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

    /**
     * Every query word must match. The total score and the matched ranges (in [text]), or null. Both sides are
     * folded first (see [fold]): "dont" finds "don’t", "cafe" finds "Café", "rock and roll" finds "rock-and-roll".
     */
    fun fuzzyMatch(query: String, text: String): Match? {
        val words = queryWords(query)
        if (words.isEmpty()) return Match(0, emptyList())
        val folded = fold(text)
        val lower = folded.text
        var score = 0
        val ranges = ArrayList<IntRange>()
        for (w in words) {
            val m = matchWord(w, lower) ?: return null
            score += m.score
            for (r in m.ranges) ranges += folded.back(r)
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
