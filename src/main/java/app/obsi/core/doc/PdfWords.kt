package app.obsi.core.doc

/**
 * Where each word of a PDF's text view is on its page. The text view and the pages show the same
 * words, so a highlight made on a page is saved by the same word numbers as one made in the text, and
 * shows in both.
 *
 * The text view is not the page text as it is: it may have "Page 2" headings or leave out a running head,
 * and a word broken with a hyphen at a line end is joined. So the words are matched in order, a few words
 * of slack at a time.
 */
class PdfWords(private val spots: Array<Spot?>) {
    /** A word's place on its page: the page, and its first and last-plus-one letter in the page's text. */
    data class Spot(val page: Int, val start: Int, val end: Int)

    val size: Int get() = spots.size
    fun spot(word: Int): Spot? = spots.getOrNull(word)

    /** The words whose letters are in [start, end) on [page]. Null when none are. */
    fun words(page: Int, start: Int, end: Int): IntRange? {
        var lo = -1; var hi = -1
        for (i in spots.indices) {
            val s = spots[i] ?: continue
            if (s.page != page || s.end <= start || s.start >= end) continue
            if (lo < 0) lo = i
            hi = i
        }
        return if (lo < 0) null else lo..hi
    }

    /** The letters on [page] that words [w0]..[w1] cover, first to last. Null when none of them is on it. */
    fun letters(page: Int, w0: Int, w1: Int): IntRange? {
        var a = Int.MAX_VALUE; var b = -1
        for (i in w0.coerceAtLeast(0)..w1.coerceAtMost(spots.lastIndex)) {
            val s = spots[i] ?: continue
            if (s.page != page) continue
            if (s.start < a) a = s.start
            if (s.end > b) b = s.end
        }
        return if (b < 0) null else a until b
    }

    /**
     * The page a word is on, for a link or a search hit that opens the pages. A word not found on any page
     * takes the page of the nearest word before it, else after it. Null when no word was found at all.
     */
    fun pageOf(word: Int): Int? {
        if (spots.isEmpty()) return null
        val w = word.coerceIn(0, spots.lastIndex)
        for (i in w downTo 0) spots[i]?.let { return it.page }
        for (i in w + 1..spots.lastIndex) spots[i]?.let { return it.page }
        return null
    }

    /**
     * The first word on [page], or on the next page that has words, for going from the pages to the text.
     * Null when no word is on that page or after it.
     */
    fun firstWordOn(page: Int): Int? {
        var best = -1
        var bestPage = Int.MAX_VALUE
        for (i in spots.indices) {
            val s = spots[i] ?: continue
            if (s.page == page) return i
            if (s.page > page && s.page < bestPage) { bestPage = s.page; best = i }
        }
        return best.takeIf { it >= 0 }
    }

    /** The pages that words [w0]..[w1] are on. */
    fun pages(w0: Int, w1: Int): Set<Int> =
        (w0.coerceAtLeast(0)..w1.coerceAtMost(spots.lastIndex)).mapNotNull { spots[it]?.page }.toSet()

    companion object {
        private val token = Regex("""\S+""")
        fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

        /** The page for a word when where the words are is not known: by how far in it is. */
        fun pageByShare(word: Int, words: Int, pages: Int): Int =
            if (words <= 0 || pages <= 0) 0 else (word.toLong() * pages / words).toInt().coerceIn(0, pages - 1)

        /** The first word of [page] when where the words are is not known: by how far in the page is. */
        fun wordByShare(page: Int, words: Int, pages: Int): Int =
            if (words <= 0 || pages <= 0) 0 else (page.toLong() * words / pages).toInt().coerceIn(0, words - 1)

        /** [words] are the text view's words, in order; [pages] each page's text, as the PDF gives it. */
        fun match(words: List<String>, pages: List<String>): PdfWords {
            val want = words.map(::norm)
            val spots = arrayOfNulls<Spot>(want.size)
            var next = 0
            pages.forEachIndexed { p, text ->
                val toks = token.findAll(text).toList()
                var k = 0
                while (k < toks.size) {
                    val t = toks[k]
                    val n = norm(t.value)
                    if (n.isEmpty()) { k++; continue }
                    val joined = toks.getOrNull(k + 1)?.takeIf { t.value.endsWith('-') }?.let { n + norm(it.value) }
                    var hit = -1
                    var span = 1
                    val stop = minOf(next + 12, want.size)
                    // A word further on is taken only when the word after it matches too, so a page number
                    // or a running head ("Page 3") does not jump ahead to the same word later in the text.
                    fun sure(j: Int, after: Int): Boolean {
                        if (j == next) return true
                        val then = toks.getOrNull(after)?.let { norm(it.value) } ?: return true
                        return want.getOrNull(j + 1)?.let { it == then || then.isEmpty() } ?: true
                    }
                    for (j in next until stop) {
                        if (want[j] == n && sure(j, k + 1)) { hit = j; break }
                        if (joined != null && want[j] == joined && sure(j, k + 2)) { hit = j; span = 2; break }
                    }
                    if (hit >= 0) {
                        spots[hit] = Spot(p, t.range.first, toks[k + span - 1].range.last + 1)
                        next = hit + 1
                    }
                    k += span
                }
            }
            return PdfWords(spots)
        }
    }
}
