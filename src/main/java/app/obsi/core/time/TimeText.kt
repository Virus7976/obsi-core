package app.obsi.core.time

/**
 * The time format shared with the Hours Obsidian plugin (the .ts files in src/core). Every file in this package is a
 * line-for-line port of the plugin's code, with the same tests, so the phone and the desktop read and write
 * the same bytes. Change both or neither.
 */

/** Whitespace as JavaScript's `\s` sees it (Unicode spaces too), for use inside a regex character class. */
internal const val WSC = """\s\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff"""

/** One whitespace character, as JavaScript's `\s`. */
internal const val WS = "[$WSC]"

/**
 * A note as lines, each with its own line ending, so a file is written back byte for byte except the lines
 * we change. New lines get the note's usual ending (CRLF when most lines have it).
 */
class Lines(text: String) {
    val lines = ArrayList<String>()
    /** ends[i] follows lines[i]: "\n", "\r\n", or "" for a last line with no break. */
    val ends = ArrayList<String>()
    val eol: String

    init {
        var last = 0
        var crlf = 0
        var lf = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\n') {
                val cr = i > last && text[i - 1] == '\r'
                lines += text.substring(last, if (cr) i - 1 else i)
                ends += if (cr) "\r\n" else "\n"
                if (cr) crlf++ else lf++
                last = i + 1
            }
            i++
        }
        if (last < text.length) {
            lines += text.substring(last)
            ends += ""
        }
        eol = if (crlf > lf) "\r\n" else "\n"
    }

    val length: Int get() = lines.size

    operator fun get(i: Int): String = lines[i]
    operator fun set(i: Int, v: String) { lines[i] = v }

    /** Puts new lines in at index i. */
    fun insert(i: Int, vararg add: String) = insert(i, add.toList())

    fun insert(i: Int, add: List<String>) {
        if (add.isEmpty()) return
        val newEnds = MutableList(add.size) { eol }
        // After a last line with no break: it gets one, and the new last line keeps "no break".
        if (i == lines.size && i > 0 && ends[i - 1] == "") {
            ends[i - 1] = eol
            newEnds[newEnds.size - 1] = ""
        }
        lines.addAll(i, add)
        ends.addAll(i, newEnds)
    }

    fun remove(i: Int, count: Int = 1) {
        if (count <= 0) return
        val toEnd = i + count >= lines.size
        val finalEnd = ends[ends.size - 1]
        val n = minOf(count, lines.size - i)
        repeat(n) { lines.removeAt(i); ends.removeAt(i) }
        if (toEnd && lines.isNotEmpty() && finalEnd == "") ends[lines.size - 1] = ""
    }

    override fun toString(): String {
        val sb = StringBuilder()
        for (i in lines.indices) sb.append(lines[i]).append(ends[i])
        return sb.toString()
    }
}

/** JavaScript's String.trim: Unicode whitespace and line ends at both ends. */
internal fun String.jsTrim(): String = trim { it.isWhitespace() || it == '\ufeff' }
internal fun String.jsTrimEnd(): String = trimEnd { it.isWhitespace() || it == '\ufeff' }

private val CLOSED = Regex("""(^|[^\\])\|$""")

/**
 * A table line ready for one more cell: trailing spaces off and ending in its closing "|". Only the closing pipe's
 * outside is trimmed, so an empty last cell keeps its usual "|  |" (cutting "  |" as well left "| |").
 */
internal fun openEnd(line: String): String {
    val t = line.jsTrimEnd()
    return if (CLOSED.containsMatchIn(t)) t else "$t |"
}
