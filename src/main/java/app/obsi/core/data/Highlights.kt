package app.obsi.core.data

import java.util.UUID

/** The words one highlight covers on the page, its colour index, and how it is drawn (see [Highlight.style]). */
data class HighlightRun(
    val id: String,
    val words: IntRange,
    val color: Int,
    val style: Int = 0,
    /** The pictures it goes around, as their links. They are marked in its colour too. */
    val pictures: List<String> = emptyList(),
    /** Only a picture: the words are not marked. See [Highlight.picture]. */
    val pictureOnly: Boolean = false,
)

/** All the add, recolour and erase rules for highlights, kept apart from the screen so they are easy to test. */
object Highlights {
    private const val EPS = 0.05

    /**
     * The words just before and just after a highlight in [doc], about [chars] each way, cut at a
     * sentence or a paragraph so they read well. Null when the highlight is not found in the text.
     */
    fun around(doc: TranscriptDoc, h: Highlight, chars: Int = 350): Pair<String, String>? {
        val r = charRange(doc, h) ?: return null
        return aroundText(doc.text, r.first, r.last + 1, chars)
    }

    /** Where [h] is in [doc]'s text, by its words, or by its text when the words are not known. Null when not found. */
    fun charRange(doc: TranscriptDoc, h: Highlight): IntRange? {
        val text = doc.text
        var s = -1; var e = -1
        if (h.w0 >= 0 && h.w1 < doc.words.size && h.w0 <= h.w1) { s = doc.words[h.w0].charStart; e = doc.words[h.w1].charEnd }
        if (s < 0 && h.text.isNotBlank()) {
            val probe = h.text.trim().replace(Regex("\\s+"), " ").take(60)
            val at = text.replace('\n', ' ').indexOf(probe)
            if (at >= 0) { s = at; e = (at + h.text.trim().length).coerceAtMost(text.length) }
        }
        return if (s < 0 || e <= s) null else s until e
    }

    /** Chinese and Japanese full stops, question and exclamation marks. They need no space after them. */
    const val WIDE_SENTENCE_ENDS = "。！？｡"

    /**
     * True when a sentence ends at [i] in [text]: a line break, . ? ! with a space after it ("e.g., " is not an
     * end), or a Chinese or Japanese 。 ！ ？, which never has a space after it.
     */
    fun endsSentence(text: CharSequence, i: Int): Boolean {
        val c = text[i]
        return c == '\n' || c in WIDE_SENTENCE_ENDS || (c in ".?!" && (i + 1 >= text.length || text[i + 1].isWhitespace()))
    }

    /** True when a word whose text is [w] ends a sentence: . ? ! or 。 ！ ？, perhaps with a closing quote or bracket after it. */
    fun wordEndsSentence(w: CharSequence): Boolean {
        val t = w.trimEnd().trimEnd('"', '\'', ')', ']', '”', '’', '」', '』', '）')
        val c = t.lastOrNull() ?: return false
        return c == '.' || c == '?' || c == '!' || c in WIDE_SENTENCE_ENDS
    }

    /**
     * The sentence around character [at] in [text], looking at most [reach] letters each way. It ends with its
     * own full stop (. ? ! or 。！？), so a word you keep is remembered in its place.
     */
    fun sentenceAround(text: CharSequence, at: Int, reach: Int = 300): String {
        if (at !in 0..text.length) return ""
        var a = at
        while (a > 0 && at - a < reach && !endsSentence(text, a - 1)) a--
        var b = at
        while (b < text.length && b - at < reach && !endsSentence(text, b)) b++
        return text.subSequence(a, (b + 1).coerceAtMost(text.length)).toString().trim()
    }

    /**
     * [start] to [end] grown to the whole sentence (or sentences) they are in, as a start and an end. Never
     * crosses a line break. Leading spaces are left out; the end takes in the full stop.
     */
    fun sentenceRange(text: CharSequence, start: Int, end: Int): Pair<Int, Int> {
        val a0 = minOf(start, end).coerceIn(0, text.length)
        var s = a0
        while (s > 0 && !endsSentence(text, s - 1)) s--
        while (s < a0 && text[s].isWhitespace()) s++
        var e = maxOf(start, end, s).coerceIn(0, text.length)
        // Picked words that already end on a full stop keep that end.
        if (e > a0 && endsSentence(text, e - 1)) return s to e
        while (e < text.length) {
            if (text[e] == '\n') break
            val stop = endsSentence(text, e)
            e++
            if (stop) break
        }
        return s to e
    }

    /** [around] for plain text: what comes before [start] and after [end]. */
    fun aroundText(text: String, start: Int, end: Int, chars: Int = 350): Pair<String, String> {
        fun endsAt(i: Int) = endsSentence(text, i)
        // Before: back [chars], then forward to the start of a sentence.
        var b = (start - chars).coerceAtLeast(0)
        if (b > 0) {
            val cut = (b until start).firstOrNull { endsAt(it) }
            if (cut != null) b = cut + 1
        }
        // After: forward [chars], then back to the end of a sentence.
        var a = (end + chars).coerceAtMost(text.length)
        if (a < text.length) {
            val cut = (a - 1 downTo end).firstOrNull { endsAt(it) }
            if (cut != null) a = cut + 1
        }
        fun tidy(s: String) = s.replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{3,}"), "\n\n").trim()
        return tidy(text.substring(b, start)) to tidy(text.substring(end, a))
    }

    /** Earlier first. At the same start the longer one comes first, so one inside another is later and wins. */
    private val order = compareBy<Highlight>({ it.startSec }, { -it.endSec })

    private fun covers(h: Highlight, i: Int, w: Word) =
        if (h.w0 >= 0) i in h.w0..h.w1 else w.start >= h.startSec - EPS && w.start < h.endSec - EPS

    /** For every word, the colour index of the highlight on it, or -1. Where highlights sit inside each other, the inner one wins. */
    fun colorByWord(words: List<Word>, highlights: List<Highlight>): IntArray {
        val out = IntArray(words.size) { -1 }
        for (h in highlights.sortedByDescending { it.endSec - it.startSec }) {
            if (h.picture) continue
            if (h.w0 >= 0) {
                for (i in h.w0..minOf(h.w1, words.lastIndex)) out[i] = h.color
            } else {
                for (i in words.indices) if (covers(h, i, words[i])) out[i] = h.color
            }
        }
        return out
    }

    /** The words of each highlight that has a note, with its colour. */
    fun notedRuns(words: List<Word>, highlights: List<Highlight>): List<Pair<IntRange, Int>> =
        highlights.filter { it.note.isNotBlank() && !it.picture }.mapNotNull { h ->
            val run = if (h.w0 >= 0) h.w0..minOf(h.w1, words.lastIndex) else wordsOf(h, words)
            run?.let { it to h.color }
        }

    /**
     * A highlight's pictures as Markdown, one under the other. Empty when it has none. [alt] is the words
     * written with each picture, like "Still from TMDB, not the exact frame"; none by default.
     */
    fun picturesMarkdown(pictures: List<String>, alt: String = ""): String {
        val a = alt.replace("[", "(").replace("]", ")")
        return pictures.joinToString("\n") { "![$a](" + it.replace(" ", "%20") + ")" }
    }

    /** Each highlight's words and colour, longest first, so one inside another is drawn on top of it. */
    fun runs(words: List<Word>, highlights: List<Highlight>): List<HighlightRun> =
        highlights.mapNotNull { h ->
            val r = if (h.w0 >= 0) h.w0..minOf(h.w1, words.lastIndex) else wordsOf(h, words)
            r?.takeIf { !it.isEmpty() }?.let { HighlightRun(h.id, it, h.color, h.style, h.pictures, h.picture) }
        }.sortedByDescending { it.words.last - it.words.first }

    /** The highlight to open when word [i] is tapped: the shortest one on it, so one inside another can be reached. */
    fun at(highlights: List<Highlight>, i: Int): Highlight? =
        highlights.filter { it.w0 >= 0 && !it.picture && i in it.w0..it.w1 }.minByOrNull { it.w1 - it.w0 }

    /** The highlight of the picture [url] alone, or null when it has none. */
    fun ofPicture(highlights: List<Highlight>, url: String): Highlight? = highlights.firstOrNull { it.picture && url in it.pictures }

    /**
     * Highlights the picture [url] alone, in [color]. [after] is the first word after the picture, which
     * gives the highlight its place. The text is "Picture", so a list of highlights can name it.
     */
    fun addPicture(current: List<Highlight>, words: List<Word>, url: String, after: Int, color: Int): List<Highlight> {
        if (words.isEmpty() || ofPicture(current, url) != null) return current
        val w = after.coerceIn(words.indices)
        val h = make(words, { _, _ -> PICTURE_TEXT }, w, w, color, pictures = listOf(url)).copy(picture = true)
        return (current + h).sortedWith(order)
    }

    /** What a highlight of a picture alone says, in lists. */
    const val PICTURE_TEXT = "Picture"

    private fun wordsOf(h: Highlight, words: List<Word>): IntRange? {
        val idx = words.indices.filter { covers(h, it, words[it]) }
        return if (idx.isEmpty()) null else idx.first()..idx.last()
    }

    private fun make(words: List<Word>, text: (Int, Int) -> String, i0: Int, i1: Int, color: Int, note: String = "", style: Int = 0, pictures: List<String> = emptyList()) = Highlight(
        id = UUID.randomUUID().toString(),
        startSec = words[i0].start,
        endSec = words.getOrNull(i1 + 1)?.start ?: (words[i1].start + 1.0),
        text = text(i0, i1),
        note = note,
        color = color,
        style = style,
        w0 = i0,
        w1 = i1,
        createdAt = System.currentTimeMillis(),
        pictures = pictures,
    )

    /**
     * Highlight words i0..i1 in [color]. A highlight made inside or across another one is its own highlight,
     * and the other one is left as it was. The exact same words highlighted again only change colour.
     */
    fun apply(current: List<Highlight>, words: List<Word>, text: (Int, Int) -> String, i0: Int, i1: Int, color: Int, style: Int = 0, pictures: (Int, Int) -> List<String> = { _, _ -> emptyList() }): List<Highlight> {
        if (words.isEmpty()) return current
        val lo = minOf(i0, i1).coerceIn(words.indices)
        val hi = maxOf(i0, i1).coerceIn(words.indices)
        val same = current.firstOrNull { !it.picture && (if (it.w0 >= 0) it.w0..it.w1 else wordsOf(it, words)) == lo..hi }
        if (same != null) return current.map { if (it.id == same.id) it.copy(color = color, style = style) else it }
        return (current + make(words, text, lo, hi, color, style = style, pictures = pictures(lo, hi))).sortedWith(order)
    }

    /** Take highlights off words i0..i1. A highlight that is only partly erased is split into pieces. */
    fun erase(current: List<Highlight>, words: List<Word>, text: (Int, Int) -> String, i0: Int, i1: Int): List<Highlight> {
        if (words.isEmpty()) return current
        val out = ArrayList<Highlight>()
        for (h in current) {
            val r = wordsOf(h, words)
            // A picture's highlight goes only from the picture's own menu, not by erasing words.
            if (h.picture || r == null || r.last < i0 || r.first > i1) {
                out += h
                continue
            }
            var first = true
            fun piece(a: Int, b: Int) {
                if (b < a) return
                out += make(words, text, a, b, h.color, if (first) h.note else "", h.style)
                first = false
            }
            piece(r.first, minOf(r.last, i0 - 1))
            piece(maxOf(r.first, i1 + 1), r.last)
        }
        return out.sortedWith(order)
    }

    /** Move the ends of highlight [id] to words i0..i1. It keeps its id, colour, note and tags. Other highlights stay as they are. */
    fun resize(current: List<Highlight>, words: List<Word>, text: (Int, Int) -> String, id: String, i0: Int, i1: Int): List<Highlight> {
        val h = current.firstOrNull { it.id == id } ?: return current
        if (words.isEmpty()) return current
        val lo = minOf(i0, i1).coerceIn(words.indices)
        val hi = maxOf(i0, i1).coerceIn(words.indices)
        val moved = make(words, text, lo, hi, h.color, h.note).copy(id = h.id, createdAt = h.createdAt, tags = h.tags)
        return current.map { if (it.id == id) moved else it }.sortedWith(order)
    }

    /**
     * Where a pull handle puts a highlight's words [r] when the finger is at character [off].
     * The start handle takes the word under the finger, or the next one after a gap. The end handle takes
     * the last word that starts before the finger. Neither can pass the other end, so one word always stays.
     */
    fun pull(words: List<Word>, r: IntRange, start: Boolean, off: Int): IntRange {
        if (words.isEmpty()) return r
        // The first word that ends after [off], like TranscriptDoc.wordAtChar.
        var lo = 0
        var hi = words.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (words[mid].charEnd > off) hi = mid else lo = mid + 1
        }
        return if (start) {
            minOf(lo, words.lastIndex).coerceAtMost(r.last)..r.last
        } else {
            val w = if (lo < words.size && words[lo].charStart < off) lo else lo - 1
            r.first..w.coerceAtLeast(r.first)
        }
    }

    /** Does any highlight touch words i0..i1? Decides whether a drag paints or erases. */
    fun touches(current: List<Highlight>, words: List<Word>, i0: Int, i1: Int): Boolean =
        colorByWord(words, current).let { c -> (i0..i1).any { c.getOrElse(it) { -1 } >= 0 } }

    /**
     * The page's words changed (a file shown cleaner, a page read again): each highlight whose words no longer
     * match is moved to where its own text is now, the nearest place to where it was. One that cannot be found
     * stays as it is. Null when nothing moved, so nothing needs saving.
     */
    fun reanchor(current: List<Highlight>, wordTexts: List<String>): List<Highlight>? {
        if (current.none { it.w0 >= 0 }) return null
        val toks = ArrayList<String>()
        val owner = ArrayList<Int>()
        wordTexts.forEachIndexed { i, w -> tokens(w).forEach { toks += it; owner += i } }
        var moved = false
        val out = current.map { h ->
            if (h.w0 < 0) return@map h
            val want = tokens(h.text)
            if (want.isEmpty()) return@map h
            val here = if (h.w1 in h.w0 until wordTexts.size) (h.w0..h.w1).flatMap { tokens(wordTexts[it]) } else null
            if (here == want) return@map h
            var best = -1
            var bestGap = Int.MAX_VALUE
            for (s in 0..toks.size - want.size) {
                if (toks[s] != want[0]) continue
                if ((1 until want.size).all { toks[s + it] == want[it] }) {
                    val gap = kotlin.math.abs(owner[s] - h.w0)
                    if (gap < bestGap) { best = s; bestGap = gap }
                }
            }
            if (best < 0) return@map h
            moved = true
            h.copy(w0 = owner[best], w1 = owner[best + want.size - 1])
        }
        return if (moved) out else null
    }

    /**
     * Finds text in a page's words. [find] gives the words a piece of text covers, at the place nearest to
     * word [near]. When the whole text is not there word for word (another app may have dropped a footnote
     * number or split a word), its first and last few words are found instead. Null when it is not there.
     */
    class Finder(wordTexts: List<String>) {
        private val toks = ArrayList<String>()
        private val owner = ArrayList<Int>()

        init {
            wordTexts.forEachIndexed { i, w -> tokens(w).forEach { toks += it; owner += i } }
        }

        fun find(text: String, near: Int): IntRange? {
            val want = tokens(text)
            if (want.isEmpty() || toks.isEmpty()) return null
            nearest(want, near)?.let { s -> return owner[s]..owner[s + want.size - 1] }
            if (want.size < 6) return null
            val head = want.take(4)
            val tail = want.takeLast(4)
            val s = nearest(head, near) ?: return null
            // The end is the first match of the last words after the start, no further than twice the length.
            val limit = minOf(toks.size - tail.size, s + want.size * 2)
            val e = (s + head.size..limit).firstOrNull { at -> tail.indices.all { toks[at + it] == tail[it] } } ?: return null
            return owner[s]..owner[e + tail.size - 1]
        }

        private fun nearest(want: List<String>, near: Int): Int? {
            var best = -1
            var bestGap = Int.MAX_VALUE
            for (s in 0..toks.size - want.size) {
                if (toks[s] != want[0]) continue
                if ((1 until want.size).all { toks[s + it] == want[it] }) {
                    val gap = kotlin.math.abs(owner[s] - near)
                    if (gap < bestGap) { best = s; bestGap = gap }
                }
            }
            return best.takeIf { it >= 0 }
        }
    }

    private val notWord = Regex("[^\\p{L}\\p{N}]+")
    private fun tokens(s: String) = s.lowercase().split(notWord).filter { it.isNotEmpty() }
}
