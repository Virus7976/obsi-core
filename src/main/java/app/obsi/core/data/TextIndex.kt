package app.obsi.core.data

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The words of every transcript and every file you opened, so search finds a phrase inside them.
 * A file's text is kept when it is first shown (or when you ask to make a course's files searchable).
 * Transcripts are read from the library. All of it is read once, then kept in memory. Shared by every Obsi app.
 */
class TextIndex(
    private val dir: File,
    private val transcript: (String) -> TranscriptData?,
    /** When a transcript was last written, so a new one is read again. */
    private val stamp: (String) -> Long = { 0L },
    /** Plain text of an item that has no kept file, such as a saved article. */
    private val text: (String) -> String? = { null },
) {
    /** One item's text, with where each piece starts: a second for a transcript, a word for a file. */
    class Text(val body: String, val starts: IntArray, val places: DoubleArray) {
        /** [body] with its accents taken off, letter for letter, so "cafe" finds "café". Same length as [body]. */
        val folded: String by lazy { fold(body) }
    }

    class Found(val id: String, val snippet: String, val at: Double, val matchStart: Int, val matchLen: Int)

    private val cache = ConcurrentHashMap<String, Text>()
    private val stamps = ConcurrentHashMap<String, Long>()
    @Volatile private var loadedFor: Set<String> = emptySet()

    private fun file(id: String) = File(dir.also { it.mkdirs() }, "$id.txt")

    fun has(id: String) = file(id).exists()

    /** Keeps a file's text. [words] is the text as the reader numbers it, one entry per word. */
    fun putFile(id: String, words: List<String>) {
        file(id).writeText(words.joinToString(" "))
        cache.remove(id)
    }

    /** Forget an item, after its transcript changed. */
    fun drop(id: String) = cache.remove(id)

    /** One lock per item, so two searches at once read a big book once, not twice. */
    private val locks = ConcurrentHashMap<String, Any>()

    private fun load(id: String, isFile: Boolean): Text? = synchronized(locks.getOrPut(id) { Any() }) { loadNow(id, isFile) }

    private fun loadNow(id: String, isFile: Boolean): Text? {
        val st = if (isFile) file(id).takeIf { it.exists() }?.lastModified() ?: stamp(id) else stamp(id)
        if (stamps[id] != st) { cache.remove(id); stamps[id] = st }
        cache[id]?.let { return it }
        val t = if (isFile) {
            val body = file(id).takeIf { it.exists() }?.readText()
                ?: text(id)?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            // A word's number is how many spaces come before it.
            val starts = ArrayList<Int>(); val places = ArrayList<Double>()
            var w = 0
            starts += 0; places += 0.0
            body.forEachIndexed { i, c -> if (c == ' ') { w++; if (w % 20 == 0) { starts += i + 1; places += w.toDouble() } } }
            Text(body, starts.toIntArray(), places.toDoubleArray())
        } else {
            val cues = transcript(id)?.cues?.takeIf { it.isNotEmpty() } ?: return null
            val sb = StringBuilder(); val starts = IntArray(cues.size); val places = DoubleArray(cues.size)
            cues.forEachIndexed { i, c -> starts[i] = sb.length; places[i] = c.start; sb.append(c.text.trim()).append(' ') }
            Text(sb.toString(), starts, places)
        }
        cache[id] = t
        return t
    }

    /**
     * Finds [query] (all its words, next to each other) in the given items. Each item gives at most
     * [perItem] places. Case and accents do not matter.
     */
    /** One thing to look in: its id, and true when it is a file or page (places are words), not a transcript. */
    class Item(val id: String, val isFile: Boolean)

    /**
     * Reads the text of [items] now, so the first search does not wait for it. Call it when search opens,
     * off the main thread. [alive] false stops it.
     */
    fun warm(items: List<Item>, alive: () -> Boolean = { true }) {
        for (v in items) { if (!alive()) return; runCatching { load(v.id, v.isFile) } }
    }

    /**
     * [alive] is asked before each item: false stops the search, so letters typed after it do not wait for
     * a search no one wants any more.
     */
    fun search(query: String, items: List<Item>, perItem: Int = 3, limit: Int = 60, alive: () -> Boolean = { true }): List<Found> {
        val q = query.trim().replace(Regex("\\s+"), " ")
        if (q.length < 3) return emptyList()
        val fq = fold(q)
        val out = ArrayList<Found>()
        for (v in items) {
            if (!alive()) return out
            val t = load(v.id, v.isFile) ?: continue
            var from = 0
            var n = 0
            while (n < perItem) {
                val i = find(t.folded, fq, from)
                if (i < 0) break
                // The place: the last start at or before the match.
                var k = java.util.Arrays.binarySearch(t.starts, i)
                if (k < 0) k = -k - 2
                // A file's place is its word: the spaces before the match. A transcript's is its line's time.
                val at = if (v.isFile) wordAt(t, k, i) else t.places.getOrElse(k.coerceAtLeast(0)) { 0.0 }
                val a = (i - 50).coerceAtLeast(0).let { s -> t.body.lastIndexOf(' ', s).let { if (it < 0 || i - it > 70) s else it + 1 } }
                val b = (i + q.length + 70).coerceAtMost(t.body.length)
                val snippet = (if (a > 0) "…" else "") + t.body.substring(a, b).trim() + (if (b < t.body.length) "…" else "")
                out += Found(v.id, snippet, at, i - a + (if (a > 0) 1 else 0), q.length)
                from = i + q.length
                n++
                if (out.size >= limit) return out
            }
        }
        return out
    }

    /**
     * Where [q] is in [body] from [from], case not counted; -1 when it is not. The same as indexOf with
     * ignoreCase, but that one compares at every letter of a whole book. This jumps to each place the first
     * letter is (small or capital), which the phone finds fast, and compares only there.
     */
    internal fun find(body: String, q: String, from: Int): Int {
        if (q.isEmpty()) return from.coerceAtMost(body.length)
        val lo = q[0].lowercaseChar()
        val up = q[0].uppercaseChar()
        var a = body.indexOf(lo, from)
        var b = if (up == lo) -1 else body.indexOf(up, from)
        while (a >= 0 || b >= 0) {
            val at = if (b < 0 || (a in 0 until b)) a else b
            if (body.regionMatches(at, q, 0, q.length, ignoreCase = true)) return at
            if (at == a) a = body.indexOf(lo, at + 1) else b = body.indexOf(up, at + 1)
        }
        return -1
    }

    /** The number of the word at [i]: the count kept at the start before it, and the spaces from there. */
    private fun wordAt(t: Text, k: Int, i: Int): Double {
        val at = k.coerceIn(0, t.starts.size - 1)
        var w = t.places[at]
        for (j in t.starts[at] until i) if (t.body[j] == ' ') w++
        return w
    }

    companion object {
        /**
         * Takes accents off, one letter for one letter, so places in the folded text are places in the
         * original: "Café" becomes "Cafe". Letters with no plain form stay as they are.
         */
        fun fold(s: String): String {
            if (s.all { it.code < 0x80 }) return s
            val out = CharArray(s.length)
            for (i in s.indices) {
                val c = s[i]
                out[i] = if (c.code < 0xC0) c else {
                    val d = java.text.Normalizer.normalize(c.toString(), java.text.Normalizer.Form.NFD)
                    if (d.isNotEmpty() && d[0].isLetter() && d[0].code < 0x250) d[0] else c
                }
            }
            return String(out)
        }
    }
}
