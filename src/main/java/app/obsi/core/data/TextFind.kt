package app.obsi.core.data

/** Find in a page: every place [query] is in a text, case ignored. Plain code, so a test can check a whole book. */
object TextFind {
    /** The most matches kept. */
    const val LIMIT = 500

    /**
     * Where [query] (trimmed, 2 letters or more) is in [text], case ignored, up to [limit] matches. Looks letter
     * by letter with no copy of the text, so it is quick even for a whole Bible. Still: call it off the screen's
     * thread for a big book.
     */
    fun all(text: CharSequence, query: String, limit: Int = LIMIT): List<IntRange> {
        val q = query.trim()
        val m = q.length
        if (m < 2) return emptyList()
        val lo = CharArray(m) { Character.toLowerCase(q[it]) }
        val up = CharArray(m) { Character.toUpperCase(q[it]) }
        val out = ArrayList<IntRange>()
        val last = text.length - m
        var i = 0
        while (i <= last && out.size < limit) {
            var k = 0
            while (k < m) {
                val c = text[i + k]
                if (c != lo[k] && c != up[k] && Character.toLowerCase(c) != lo[k]) break
                k++
            }
            if (k == m) { out += i until i + m; i += m } else i++
        }
        return out
    }
}
