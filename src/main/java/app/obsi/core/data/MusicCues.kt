package app.obsi.core.data

/**
 * Song lyrics in subtitles. Films mark sung words with ♪ (or # in some files), often in the same cue as a
 * spoken line: "That's the job. ♪ I was made for lovin' you ♪". These split each cue into its spoken and
 * sung pieces, so the page can set the song apart and never glue it into a sentence.
 */
object MusicCues {
    private const val NOTES = "♪♫♬♩"

    /** A cue, or a piece of one, and whether it is sung. Its text has no note marks left. */
    data class Sung(val cue: Cue, val music: Boolean)

    /** A piece of one cue's text, and whether it is sung. */
    data class Piece(val text: String, val music: Boolean)

    fun isNote(c: Char) = NOTES.indexOf(c) >= 0

    fun hasNote(s: String) = s.any(::isNote)

    /** A whole line written as "# words #" or "# words": the other way files mark a song. */
    private fun hashLyric(line: String) = line.length > 2 && line.startsWith('#') && (line.endsWith('#') || line[1] == ' ')

    /** The spoken and sung pieces of [text], in order. Pieces with no letter or digit (a lone dash, notes only) are left out. */
    fun pieces(text: String): List<Piece> {
        val out = ArrayList<Piece>()
        fun add(t: String, music: Boolean) {
            // A leading dash marks a new speaker, not words.
            val clean = t.replace(Regex("\\s+"), " ").trim().removePrefix("-").trim()
            if (clean.none { it.isLetterOrDigit() }) return
            val last = out.lastOrNull()
            if (last != null && last.music == music) out[out.lastIndex] = Piece(last.text + " " + clean, music) else out += Piece(clean, music)
        }
        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (hashLyric(line)) { add(line.trim('#', ' '), true); continue }
            if (!hasNote(line)) { add(line, false); continue }
            val parts = ArrayList<String>()
            val cur = StringBuilder()
            for (c in line) if (isNote(c)) { parts += cur.toString(); cur.setLength(0) } else cur.append(c)
            parts += cur.toString()
            val notes = parts.size - 1
            val opens = isNote(line.first())
            val closes = isNote(line.last())
            parts.forEachIndexed { i, p ->
                val music = when {
                    // Pairs: what sits between a note and the next one is sung.
                    notes % 2 == 0 -> i % 2 == 1
                    // "lovin' you, baby ♪": the end of a song begun in the cue before.
                    closes && !opens -> i % 2 == 0
                    // "♪ I was made": sung from the note on.
                    else -> i % 2 == 1
                }
                add(p, music)
            }
        }
        return out
    }

    /**
     * Every cue split into its spoken and sung pieces. A piece keeps its share of the cue's time, by its
     * length, so each word still starts about when it is said. Cues with no note marks come back as they were.
     */
    fun split(cues: List<Cue>): List<Sung> {
        val out = ArrayList<Sung>(cues.size)
        for (c in cues) {
            if (!hasNote(c.text) && !c.text.trimStart().startsWith('#')) { out += Sung(c, false); continue }
            val ps = pieces(c.text)
            if (ps.isEmpty()) continue
            // Words with their own times cannot be split apart safely: keep the cue whole.
            if (c.offs != null) {
                if (ps.all { it.music }) out += Sung(c.copy(text = ps.joinToString(" ") { it.text }, offs = null), true)
                else out += Sung(c, false)
                continue
            }
            if (ps.size == 1) { out += Sung(c.copy(text = ps[0].text), ps[0].music); continue }
            val total = ps.sumOf { it.text.length + 1 }.toDouble()
            var cum = 0
            for (p in ps) {
                val share = (p.text.length + 1) / total
                out += Sung(Cue(c.start + c.dur * (cum / total), c.dur * share, p.text), p.music)
                cum += p.text.length + 1
            }
        }
        return out
    }
}
