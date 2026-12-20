package app.obsi.core.quick

/**
 * Where a quick note goes in a daily note, with no Android in it so it can be tested.
 *
 * A quick note is one list line, `- 14:05 the idea`, added at the end of a heading's section ("## Notes" by
 * default), or at the end of the note. A missing heading is added at the end of the note. Nothing else in the
 * note changes: the new lines are put in between the old ones, and they take the note's own line endings.
 */
object QuickNoteText {
    /** The heading quick notes go under when none is set. */
    const val DEFAULT_HEADING = "Notes"

    private val HEADING = Regex("""^(#{1,6})[ \t]+(.*?)(?:[ \t]+#+)?[ \t]*$""")
    private val FENCE = Regex("""^[ \t]{0,3}(```|~~~)""")

    /** "14:05" for a time of day. */
    fun hhmm(hour: Int, minute: Int): String = "%02d:%02d".format(hour, minute)

    /**
     * The lines a note adds: `- 14:05 text` ([time] null: `- text`). A note of several lines keeps them, the
     * later ones indented under the first, so it stays one list item. Blank lines in it are left out. Empty
     * when [text] has no words.
     */
    fun line(text: String, time: String?): String {
        val parts = text.replace("\r\n", "\n").replace('\r', '\n').split('\n').map { it.trimEnd() }.filter { it.isNotBlank() }
        if (parts.isEmpty()) return ""
        val first = parts[0].trimStart()
        val head = if (time.isNullOrBlank()) "- $first" else "- $time $first"
        return (listOf(head) + parts.drop(1).map { "  " + it.trimStart() }).joinToString("\n")
    }

    /** The heading's name and level from what was typed in Settings: "Notes", "## Notes" or "### Ideas". */
    fun headingOf(setting: String): Pair<String, Int> {
        val t = setting.trim()
        val hashes = t.takeWhile { it == '#' }.length
        val name = t.drop(hashes).trim()
        return name to (if (hashes in 1..6) hashes else 2)
    }

    /**
     * [note] with [line] added: at the end of the section under [heading] (any level, any case), after its last
     * line that has words; or, with [heading] blank, at the end of the note. A heading that is not there is
     * added at the end, with a blank line above it. Headings inside the front matter or a code block do not
     * count. The note's line endings are kept, and the new lines use them too.
     */
    fun add(note: String, line: String, heading: String): String {
        if (line.isBlank()) return note
        val eol = if (note.contains("\r\n")) "\r\n" else "\n"
        val newLines = line.replace("\r\n", "\n").split('\n')
        val (name, level) = headingOf(heading)
        if (note.isEmpty()) {
            val body = newLines.joinToString(eol) + eol
            return if (name.isEmpty()) body else "#".repeat(level) + " " + name + eol + body
        }
        // Each piece keeps its own "\r" (for a CRLF note), so joining with "\n" gives back the same bytes.
        val lines = note.split('\n').toMutableList()
        val text = lines.map { it.removeSuffix("\r") }
        val add = newLines.map { if (eol == "\r\n") "$it\r" else it }

        if (name.isNotEmpty()) {
            val at = findHeading(text, name)
            if (at != null) {
                val (start, lvl) = at
                var end = text.size
                var fenced = false
                for (i in start + 1 until text.size) {
                    if (FENCE.containsMatchIn(text[i])) { fenced = !fenced; continue }
                    if (fenced) continue
                    val m = HEADING.find(text[i]) ?: continue
                    if (m.groupValues[1].length <= lvl) { end = i; break }
                }
                var last = start
                for (i in start + 1 until end) if (text[i].isNotBlank()) last = i
                lines.addAll(last + 1, add)
                // The last line of a note with no newline at the end: it gets one, and so does the new last line.
                if (last == text.size - 1) {
                    if (eol == "\r\n") lines[last] = lines[last] + "\r"
                    return lines.joinToString("\n") + "\n"
                }
                return lines.joinToString("\n")
            }
        }

        // At the end of the note, under a new heading when one was asked for.
        val endsNl = note.endsWith("\n")
        val out = StringBuilder(note)
        if (!endsNl) out.append(eol)
        if (name.isNotEmpty()) {
            // A blank line above the new heading, unless the note already ends with one. (A note that ends
            // with a newline splits into a last empty piece, so the line before it is the real last line.)
            val lastLine = if (endsNl) text[text.size - 2] else text.last()
            if (lastLine.isNotBlank()) out.append(eol)
            out.append("#".repeat(level)).append(' ').append(name).append(eol)
        }
        out.append(newLines.joinToString(eol)).append(eol)
        return out.toString()
    }

    /** The line index and level of the first heading named [name], outside front matter and code blocks. */
    private fun findHeading(text: List<String>, name: String): Pair<Int, Int>? {
        var i = 0
        if (text.isNotEmpty() && text[0].removePrefix("\uFEFF").trim() == "---") {
            val close = (1 until text.size).firstOrNull { text[it].trim() == "---" || text[it].trim() == "..." }
            if (close != null) i = close + 1
        }
        var fenced = false
        while (i < text.size) {
            val t = text[i]
            if (FENCE.containsMatchIn(t)) fenced = !fenced
            else if (!fenced) {
                val m = HEADING.find(t)
                if (m != null && m.groupValues[2].trim().equals(name, ignoreCase = true)) return i to m.groupValues[1].length
            }
            i++
        }
        return null
    }
}
