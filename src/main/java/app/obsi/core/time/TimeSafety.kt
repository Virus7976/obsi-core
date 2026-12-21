package app.obsi.core.time

import java.io.IOException

/**
 * A write that would have changed the person's own text, so it was not made. The file is as it was; the
 * caller keeps what it meant to write somewhere of its own (the Waiting file, the phone) or says so.
 */
class UnsafeWriteException(message: String) : IOException(message)

/** The file kept changing while we tried to write it (Obsidian or sync saving it at that moment). Nothing was written. */
class ChangedWhileWritingException(path: String) : IOException("$path changed while saving. Nothing was written; try again.")

/**
 * The last check before any write to a note: ObsiTime may add, change and remove only its own lines. Those are
 * the lines of its regions that it can read (markers, entry lines, day headings) and front matter keys holding a
 * plain number (or nothing), which is what totals look like. Everything else in the old text (the person's
 * writing, other plugins' blocks, keys with words or lists, lines in a region it cannot read) must still be in
 * the new text, in the same order. Blank lines may come and go (a region brings one with it). A git conflict
 * made only of such lines is ours too, its markers included.
 */
object TimeSafety {
    private val NUMBER_OR_EMPTY = Regex("""^-?\d+(\.\d+)?$|^$""")
    private val KEY_LINE = Regex("""^([A-Za-z0-9_][\w\-.]*)$WS*:(.*)$""")
    private val DAY_HEADING = Regex("""^#{1,6}$WS+\d{4}-\d{2}-\d{2}$WS*$""")

    /**
     * True when [new] keeps every line of [old] that is not ObsiTime's. [ownKey] narrows which front matter keys
     * count as ours (by default any key with a number); a key that is not ours is kept even when it holds one.
     */
    fun keepsTheirText(old: String, new: String, ownKey: (String) -> Boolean = { true }): Boolean {
        if (old == new) return true
        val theirs = theirLines(Lines(old), ownKey)
        if (theirs.isEmpty()) return true
        // A byte order mark may move to a new first line (front matter added above): compare without it.
        val next = Lines(new).lines.mapIndexed { i, t -> if (i == 0) t.removePrefix("\uFEFF") else t }
        var j = 0
        for (t in theirs) {
            while (j < next.size && next[j] != t) j++
            if (j == next.size) return false
            j++
        }
        return true
    }

    /** The lines of a note that are not ObsiTime's, in order. Blank lines are left out. */
    fun theirLines(l: Lines, ownKey: (String) -> Boolean = { true }): List<String> {
        val ours = BooleanArray(l.length)
        val fm = TimeFrontmatter.fmRange(l)
        if (fm != null) for (i in fm[0] + 1 until fm[1]) {
            val m = KEY_LINE.find(l[i]) ?: continue
            // Only a one-line key: a key with a block under it (a list, a map) is the person's.
            val nx = l.lines.getOrNull(i + 1)
            val block = nx != null && i + 1 < fm[1] && (nx.startsWith(" ") || nx.startsWith("\t") || nx.startsWith("-"))
            val value = TimeFrontmatter.splitComment(m.groupValues[2]).first.jsTrim()
            if (!block && NUMBER_OR_EMPTY.matches(value) && ownKey(m.groupValues[1])) ours[i] = true
        }
        for (r in TimeDoc.findRegions(l)) {
            ours[r.open] = true
            if (r.close >= 0) ours[r.close] = true
            for (i in r.open + 1..r.end) {
                val t = l[i]
                if (TimeLine.parseLine(t) != null || DAY_HEADING.matches(t)) ours[i] = true
            }
        }
        // A git conflict made only of our lines (TimeConflict), markers and all: merging it takes those away.
        for (z in TimeConflict.conflictZones(l)) if (z.ours) for (i in z.from..z.to) ours[i] = true
        val out = ArrayList<String>()
        for (i in 0 until l.length) if (!ours[i] && l[i].jsTrim().isNotEmpty()) out += if (i == 0) l[i].removePrefix("\uFEFF") else l[i]
        return out
    }

    /**
     * True when [bytes] read as UTF-8 and written back give the same bytes. A note saved in another encoding
     * (or with broken bytes) would come back changed in places we never meant to touch, so it is never written.
     */
    fun roundTrips(bytes: ByteArray): Boolean = String(bytes, Charsets.UTF_8).toByteArray(Charsets.UTF_8).contentEquals(bytes)
}
