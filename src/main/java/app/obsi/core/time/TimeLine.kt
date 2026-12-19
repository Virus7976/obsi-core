package app.obsi.core.time

import app.obsi.core.time.TimeDates.DAY

/**
 * One entry, as read from a line. [device], [date] and [line] are set when it was read from a note
 * (doc.ts DocEntry); a bare line leaves them empty.
 */
data class Entry(
    /** Block id without the "^". */
    val id: String,
    /** Minutes after midnight of the day it started. */
    val start: Int,
    /** Minutes after the same midnight (over 1440 when it ended on a later day), or null while running. */
    val end: Int?,
    val path: String,
    /** 1 to 5, or null when not rated. Bad/OK/Good are 1/3/5. */
    val rating: Int?,
    /** Free markdown: #tags, [[links]]. One line. */
    val note: String,
    /** False when the line had no block id; one is added the next time the line is written. */
    val hasId: Boolean = true,
    val device: String = "",
    val date: String = "",
    /** Line index in the note, or -1. */
    val line: Int = -1,
)

/**
 * One entry line. The grammar is shared with the Hours plugin; change both or neither. (line.ts)
 *
 *   - <HH:mm> – [<HH:mm>[+N]] **<path>** [★<1-5>] [<note>] ^<id>
 *
 * - An open end ("14:10 – **Phone** ^t7k2m9") is a running entry.
 * - "+1" means the end is on the next day ("+2" two days on). An end before the start with no "+" is read
 *   as the next day too, since that is what a person typing it means.
 * - The id is a block id: "t" and 6 base-36 characters when we make it. Any block id is read.
 * - Reading is forgiving (hyphen or em dash, 7:05 for 07:05, "*" or "+" bullets, indent, no id).
 *   Writing is always the one exact form above.
 */
object TimeLine {
    private val LINE = Regex(
        """^$WS*[-*+]$WS+(\d{1,2}:\d{2})$WS*[–—-]$WS*(?:(\d{1,2}:\d{2})(?:$WS*\+(\d{1,2}))?$WS+)?\*\*([^*]+?)\*\*(?:$WS+★$WS?([1-5])(?=$WS|$))?(.*?)$""",
    )
    private val ID_AT_END = Regex("""$WS\^([A-Za-z0-9-]+)$WS*$|^\^([A-Za-z0-9-]+)$WS*$""")
    private val LOOKS = Regex("""^$WS*[-*+]$WS+\d{1,2}:\d{2}$WS*[–—-]""")
    private val BREAKS = Regex("""$WS*[\r\n]+$WS*""")
    private val FAKE_ID = Regex("""$WS\^[A-Za-z0-9-]+$WS*$""")

    /** True for a line that looks like it was meant as an entry (a bullet with a time first). */
    fun looksLikeEntry(line: String): Boolean = LOOKS.containsMatchIn(line)

    /** Reads one line. Null when it is not an entry. */
    fun parseLine(line: String): Entry? {
        val m = LINE.find(line.removeSuffix("\r")) ?: return null
        val g = m.groups
        val start = TimeDates.parseHhmm(g[1]!!.value) ?: return null
        var end: Int? = null
        if (g[2] != null) {
            val e = TimeDates.parseHhmm(g[2]!!.value) ?: return null
            val plus = g[3]?.value?.toInt() ?: 0
            var x = e + plus * DAY
            if (g[3] == null && x < start) x += DAY
            end = x
        }
        val path = TimePaths.cleanPath(g[4]!!.value)
        if (path.isEmpty()) return null
        var rest = g[6]?.value.orEmpty()
        var id = ""
        val idm = ID_AT_END.find(rest)
        if (idm != null) {
            id = idm.groups[1]?.value ?: idm.groups[2]!!.value
            rest = rest.substring(0, idm.range.first)
        }
        return Entry(id, start, end, path, g[5]?.value?.toInt(), rest.jsTrim(), id != "")
    }

    /** The one exact form of a line. */
    fun formatLine(e: Entry): String {
        val sb = StringBuilder("- ").append(TimeDates.hhmm(e.start)).append(" – ")
        if (e.end != null) {
            val days = Math.floorDiv(e.end, DAY)
            sb.append(TimeDates.hhmm(e.end)).append(if (days > 0) "+$days" else "").append(" ")
        }
        sb.append("**").append(TimePaths.cleanPath(e.path)).append("**")
        if (e.rating != null) sb.append(" ★").append(e.rating.coerceIn(1, 5))
        val note = cleanNote(e.note)
        if (note.isNotEmpty()) sb.append(" ").append(note)
        sb.append(" ^").append(e.id)
        return sb.toString()
    }

    /** A note fit for one line: no line breaks, and no trailing "^id" that would be read as ours. */
    fun cleanNote(note: String): String = note.replace(BREAKS, " ").replace(FAKE_ID, "").jsTrim()

    /** Minutes an entry lasted; a running one counts up to now (minutes after its start day's midnight). */
    fun minutes(e: Entry, nowMin: Int? = null): Int {
        val end = e.end ?: nowMin ?: e.start
        return maxOf(0, end - e.start)
    }

    private const val B36 = "0123456789abcdefghijklmnopqrstuvwxyz"

    /** "t" + 6 base-36 characters. */
    fun newId(rand: () -> Double = { Math.random() }): String {
        val sb = StringBuilder("t")
        repeat(6) { sb.append(B36[(Math.floor(rand() * 36).toInt()) % 36]) }
        return sb.toString()
    }

    /** A stable id for a line written by hand with none: from its start and path (FNV-1a, as the plugin). */
    fun derivedId(start: Int, path: String): String {
        var h = 2166136261L
        val s = "$start|${path.lowercase()}"
        for (ch in s) {
            h = h xor ch.code.toLong()
            h = (h * 16777619L) and 0xFFFFFFFFL
        }
        return "t" + (h % 2176782336L).toString(36).padStart(6, '0').takeLast(6)
    }
}
