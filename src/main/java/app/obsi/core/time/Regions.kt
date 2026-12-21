package app.obsi.core.time

/**
 * Our fenced regions inside a note. Each device owns one region and only ever changes lines inside it:
 *
 *   %% hours desk %%
 *   - 19:30 – 20:15 **Projects/Hours** ★4 Wrote the storage part ^t8a1c4
 *   %% /hours desk %%
 *
 * In a month or year file the region holds day headings ("## 2026-12-19") with the entries under them.
 * With "list entries" off the region is one Obsidian comment, so it does not show when reading:
 *
 *   %% hours desk
 *   - …
 *   /hours desk %%
 *
 * Everything outside the regions (and the front matter keys we own) is never touched. (doc.ts)
 */
data class Region(
    val device: String,
    /** Line of the opening marker. */
    val open: Int,
    /** Line of the closing marker, or -1 when it is missing (the region then runs to [end]). */
    var close: Int,
    /** Last line inside the region (close - 1, or the computed end when unclosed). */
    var end: Int,
    val hidden: Boolean,
)

data class BadLine(val device: String, val line: Int, val text: String)

data class Parsed(val regions: List<Region>, val entries: List<Entry>, val bad: List<BadLine>)

/** Where our regions go. */
data class Place(
    /** "Time": the heading our regions go under in a daily note. Empty for month and year files. */
    val heading: String,
    /** Day headings inside the region (month and year files). */
    val dayHeadings: Boolean,
    /** Region is one hidden comment. */
    val hidden: Boolean,
)

object TimeDoc {
    private val OPEN = Regex("""^$WS*%%$WS*hours$WS+([\w-]+)$WS*(%%)?$WS*$""")
    private val CLOSE = Regex("""^$WS*(%%)?$WS*/hours$WS+([\w-]+)$WS*(%%)?$WS*$""")
    private val HEADING = Regex("""^(#{1,6})$WS+(.*?)$WS*#*$WS*$""")
    private val DAY_HEADING = Regex("""^#{1,6}$WS+(\d{4}-\d{2}-\d{2})$WS*$""")
    private val FENCE = Regex("""^$WS*(```+|~~~+)""")
    private val HOURS_FENCE = Regex("""^$WS*(```+|~~~+)$WS*hours\b""")
    private val NOT_WORD = Regex("""[^\w-]+""")
    private val EDGE_DASH = Regex("^-+|-+$")

    /** A region's opening or closing marker line. */
    fun isRegionMarker(t: String): Boolean = OPEN.containsMatchIn(t) || CLOSE.containsMatchIn(t)

    /** A day heading as month and year files have them: "## 2026-12-19". */
    fun isDayHeading(t: String): Boolean = DAY_HEADING.containsMatchIn(t)

    /** Device names are a word: letters, digits, "_" and "-". */
    fun cleanDevice(name: String): String =
        name.jsTrim().lowercase().replace(NOT_WORD, "-").replace(EDGE_DASH, "").ifEmpty { "desk" }

    fun openMarker(device: String, hidden: Boolean) = if (hidden) "%% hours $device" else "%% hours $device %%"
    fun closeMarker(device: String, hidden: Boolean) = if (hidden) "/hours $device %%" else "%% /hours $device %%"

    /** Which lines are inside a code fence (or the front matter) and so never markers or headings. */
    private fun codeMask(l: Lines): BooleanArray {
        val mask = BooleanArray(l.length)
        val fm = TimeFrontmatter.fmRange(l)
        if (fm != null) for (i in fm[0]..fm[1]) mask[i] = true
        var fence = ""
        for (i in (if (fm != null) fm[1] + 1 else 0) until l.length) {
            val m = FENCE.find(l[i])
            if (fence.isNotEmpty()) {
                mask[i] = true
                if (m != null && m.groupValues[1][0] == fence[0] && m.groupValues[1].length >= fence.length && l[i].jsTrim() == m.groupValues[1]) fence = ""
            } else if (m != null) {
                fence = m.groupValues[1]
                mask[i] = true
            }
        }
        return mask
    }

    fun findRegions(l: Lines): List<Region> {
        val mask = codeMask(l)
        val out = ArrayList<Region>()
        var cur: Region? = null
        fun finish(endLine: Int) {
            val c = cur ?: return
            c.end = endLine
            out += c
            cur = null
        }
        for (i in 0 until l.length) {
            if (mask[i]) continue
            val t = l[i]
            val o = OPEN.find(t)
            if (o != null) {
                finish(i - 1)
                cur = Region(o.groupValues[1].lowercase(), i, -1, i, o.groups[2] == null)
                continue
            }
            val c = CLOSE.find(t)
            if (c != null && cur != null && c.groupValues[2].lowercase() == cur!!.device) {
                cur!!.close = i
                finish(i - 1)
                continue
            }
            // An unclosed region stops at a heading that is not a day heading.
            if (cur != null && HEADING.containsMatchIn(t) && !DAY_HEADING.containsMatchIn(t)) finish(i - 1)
        }
        if (cur != null) finish(l.length - 1)
        // An unclosed region also stops before trailing blank lines.
        for (r in out) if (r.close < 0) while (r.end > r.open && l[r.end].jsTrim() == "") r.end--
        return out
    }

    /** Reads every region. [date] is the day of a daily note; in month and year files day headings set it. */
    fun parseDoc(text: String, date: String = ""): Parsed = parseDoc(Lines(text), date)

    fun parseDoc(l: Lines, date: String = ""): Parsed {
        val regions = findRegions(l)
        val entries = ArrayList<Entry>()
        val bad = ArrayList<BadLine>()
        for (r in regions) {
            var day = date
            for (i in r.open + 1..r.end) {
                val t = l[i]
                if (t.jsTrim().isEmpty()) continue
                val dh = DAY_HEADING.find(t)
                if (dh != null) {
                    if (TimeDates.isYmd(dh.groupValues[1])) day = dh.groupValues[1]
                    continue
                }
                val e = TimeLine.parseLine(t)
                if (e != null && day.isNotEmpty()) {
                    val id = e.id.ifEmpty { TimeLine.derivedId(e.start, e.path) }
                    entries += e.copy(id = id, device = r.device, date = day, line = i)
                } else bad += BadLine(r.device, i, t)
            }
        }
        return Parsed(regions, entries, bad)
    }

    // ---------------------------------------------------------------- Writing

    private fun headingIndex(l: Lines, name: String, mask: BooleanArray): IntArray? {
        val want = name.jsTrim().lowercase()
        for (i in 0 until l.length) {
            if (mask[i]) continue
            val m = HEADING.find(l[i])
            if (m != null && m.groupValues[2].jsTrim().lowercase() == want) return intArrayOf(i, m.groupValues[1].length)
        }
        return null
    }

    private fun sectionEnd(l: Lines, at: Int, level: Int, mask: BooleanArray): Int {
        for (i in at + 1 until l.length) {
            if (mask[i]) continue
            val m = HEADING.find(l[i])
            if (m != null && m.groupValues[1].length <= level && !DAY_HEADING.containsMatchIn(l[i])) return i
        }
        return l.length
    }

    private fun lastLine(r: Region) = if (r.close >= 0) r.close else r.end

    /** Makes sure our region exists and has the right marker form. Returns it. */
    fun ensureRegion(l: Lines, device: String, place: Place): Region {
        val r = findRegions(l).firstOrNull { it.device == device }
        if (r != null) {
            val o = openMarker(device, place.hidden)
            val c = closeMarker(device, place.hidden)
            if (l[r.open] != o) l[r.open] = o
            if (r.close < 0) l.insert(closeAt(l, r), c)
            else if (l[r.close] != c) l[r.close] = c
            return findRegions(l).first { it.device == device }
        }
        val block = listOf(openMarker(device, place.hidden), closeMarker(device, place.hidden))
        val mask = codeMask(l)
        val others = findRegions(l)
        var at = -1
        if (place.heading.isNotEmpty()) {
            val h = headingIndex(l, place.heading, mask)
            if (h != null) {
                val end = sectionEnd(l, h[0], h[1], mask)
                val inSection = others.filter { it.open > h[0] && it.open < end }
                if (inSection.isNotEmpty()) at = inSection.maxOf { lastLine(it) } + 1
                else {
                    at = h[0] + 1
                    // After an empty ```hours``` block (and anything else fenced) right under the heading.
                    while (at < end && l[at].jsTrim() == "") at++
                    if (at < end && HOURS_FENCE.containsMatchIn(l[at])) {
                        while (at < end && mask[at]) at++
                    } else at = h[0] + 1
                }
            }
        }
        if (at < 0 && others.isNotEmpty()) at = others.maxOf { lastLine(it) } + 1
        if (at < 0) {
            // No heading and no region: add the heading (daily notes) after the last text, before any blank lines
            // the note ends with, so those stay as they were.
            var n = l.length
            while (n > 0 && l[n - 1].jsTrim() == "") n--
            val add = ArrayList<String>()
            if (n > 0) add += ""
            if (place.heading.isNotEmpty()) add += "# ${place.heading.jsTrim()}"
            l.insert(n, add + block)
            return findRegions(l).first { it.device == device }
        }
        val add = ArrayList(block)
        // A blank line between regions, so git sees an unchanged line between two devices' edits.
        if (at > 0 && l[at - 1].jsTrim() != "" && others.any { it.close == at - 1 || it.end == at - 1 }) add.add(0, "")
        if (at < l.length && l[at].jsTrim() != "") add += ""
        l.insert(at, add)
        return findRegions(l).first { it.device == device }
    }

    /**
     * Where the missing end marker of an unclosed region goes: right after its last line that is ours (an entry,
     * a broken entry, a day heading), before the first line of the person's own text. So text typed under a
     * region whose end marker was deleted is never pulled into it.
     */
    private fun closeAt(l: Lines, r: Region): Int {
        var last = r.open
        for (i in r.open + 1..r.end) {
            val t = l[i]
            if (t.jsTrim().isEmpty()) continue
            if (TimeLine.parseLine(t) != null || TimeLine.looksLikeEntry(t) || DAY_HEADING.containsMatchIn(t)) last = i else break
        }
        return last + 1
    }

    /** Where an entry starting at [start] goes among the lines of one day inside a region. */
    private fun slot(l: Lines, from: Int, to: Int, start: Int): Int {
        var at = from
        for (i in from..to) {
            val e = TimeLine.parseLine(l[i])
            if (e != null && e.start <= start) at = i + 1
            else if (e == null && l[i].jsTrim().isNotEmpty() && TimeLine.looksLikeEntry(l[i])) at = i + 1
        }
        return at
    }

    /**
     * Writes an entry into a device's region: replaces the line with the same id anywhere in that region, or
     * adds it in start-time order (under its day heading in month and year files).
     */
    fun putEntry(l: Lines, device: String, date: String, e: Entry, place: Place) {
        val r = ensureRegion(l, device, place)
        val line = TimeLine.formatLine(e)
        val p = parseDoc(l, if (place.dayHeadings) "" else date)
        val old = p.entries.firstOrNull { it.device == device && it.id == e.id && (!place.dayHeadings || it.date == date) }
        if (old != null) {
            l[old.line] = line
            return
        }
        if (!place.dayHeadings) {
            l.insert(slot(l, r.open + 1, r.end, e.start), line)
            return
        }
        // Month and year files: find or add the day heading, in date order.
        val days = ArrayList<Pair<String, Int>>()
        for (i in r.open + 1..r.end) {
            val m = DAY_HEADING.find(l[i])
            if (m != null) days += m.groupValues[1] to i
        }
        val k = days.indexOfFirst { it.first == date }
        if (k < 0) {
            val after = days.firstOrNull { it.first > date }
            l.insert(after?.second ?: (r.end + 1), "## $date", line)
            return
        }
        val to = if (k + 1 < days.size) days[k + 1].second - 1 else r.end
        l.insert(slot(l, days[k].second + 1, to, e.start), line)
    }

    /**
     * Removes the entry with this id from any region (or only [device]'s). Drops a day heading left empty.
     * [date]: in a file with day headings, only the entry under that day (ids made from start and path repeat
     * on other days).
     */
    fun removeEntry(l: Lines, id: String, device: String? = null, date: String? = null): Boolean {
        val p = parseDoc(l, "x")
        val e = p.entries.firstOrNull { it.id == id && (device == null || it.device == device) && (date == null || it.date == date) } ?: return false
        l.remove(e.line)
        // A day heading with nothing under it now.
        val h = e.line - 1
        if (h >= 0 && DAY_HEADING.containsMatchIn(l[h])) {
            val nx = l.lines.getOrNull(h + 1)
            if (nx == null || DAY_HEADING.containsMatchIn(nx) || CLOSE.containsMatchIn(nx) || OPEN.containsMatchIn(nx)) l.remove(h)
        }
        return true
    }

    /**
     * Changes one entry's line wherever it is (any region). For edits the person makes on purpose. With day
     * headings, only the entry under [date]: the same id may be on another day.
     */
    fun replaceEntry(l: Lines, e: Entry, dayHeadings: Boolean, date: String): Boolean {
        val p = parseDoc(l, if (dayHeadings) "" else date)
        val old = p.entries.firstOrNull { it.id == e.id && it.device == e.device && (!dayHeadings || it.date == date) } ?: return false
        l[old.line] = TimeLine.formatLine(e)
        return true
    }

    /** Removes a device's whole region (used after moving entries elsewhere). */
    fun removeRegion(l: Lines, device: String): Boolean {
        val r = findRegions(l).firstOrNull { it.device == device } ?: return false
        val last = lastLine(r)
        var count = last - r.open + 1
        // Take one blank line after it too, so no gap is left behind.
        if (r.open > 0 && l[r.open - 1].jsTrim() == "" && (last + 1 >= l.length || l[last + 1].jsTrim() == "")) {
            l.remove(r.open - 1, count + 1)
            return true
        }
        // Text right above it: keep the blank below, so the next heading stays apart from that text.
        if (r.open == 0 && last + 1 < l.length && l[last + 1].jsTrim() == "") count++
        l.remove(r.open, count)
        return true
    }
}
