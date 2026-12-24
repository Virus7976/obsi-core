package app.obsi.core.time

/** A git conflict in a note: its first and last marker line. [ours]: every line in it is ours, so it may be merged. */
data class Zone(val from: Int, val to: Int, val ours: Boolean)

/** A note with its git conflicts of ours merged: how many entries they held (each once), and where they were. */
data class Resolved(val text: String, val entries: Int, val zones: List<IntRange>)

/**
 * What this device knew of a file before git merged into it, each as [TimeConflict.timeLines]:
 *   [base]: the entry lines when this device last took in a change from the other side (a pull), so the last
 *           lines both devices are known to have had. git's merge base, as near as an app can know it.
 *   [mine]: the entry lines as this device last saw or wrote them, just before the merge.
 *
 * Why base and not mine: git's union merge keeps BOTH sides of any hunk both devices touched, so an entry one
 * side changed and the other left alone, next to a line the other side changed, ends up twice. The copy that
 * equals the base is the one nobody changed: it is stale, whichever side it came from. mine alone cannot tell
 * that (our copy is in mine whether we changed it or not).
 *
 *   base  - 09:00 – 10:00 **A** ^ta          (both had this)
 *   desk  - 09:00 – 09:40 **A** ^ta          (end shortened there)
 *   phone - 09:00 – 10:00 **A** ^ta  + a new line after it
 *   union - 09:00 – 09:40 ^ta, 09:00 – 10:00 ^ta, the new line
 *   kept  - 09:00 – 09:40 ^ta: the 10:00 copy is the base line. (The fuller rule kept 10:00: the edit undone.)
 *
 * The same goes for a start moved earlier, a tag or rating taken off, a path changed: the copy equal to the
 * base goes. Both copies changed (neither is the base): the fuller line, as before. No base known: fuller.
 *
 * A delete: base has L, this device deleted it (L not in mine), the other side changed a line next to it, so
 * the union put L back, unchanged. L is in base, not in mine, and in the merge as it was: it goes again. Had
 * the other side changed L itself, the changed L is not in base and stays (a change beats a delete). Known
 * gap: when the OTHER device deleted L and this one merges, nothing here can tell (L is in base and in mine);
 * that device puts it right when it merges next, by the same rule. (Before in conflict.ts.)
 */
data class Before(val base: String, val mine: String)

/**
 * Git conflicts inside our own lines. When two devices change the same note and git (Obsidian Git on the
 * desktop, GitSync on the phone) cannot merge them, it leaves markers in the file:
 *
 *   <<<<<<< HEAD
 *   - 15:48 – 16:13 **school** ★1 ^thitait
 *   =======
 *   - 15:48 – 16:11 **school** ★1 ^thitait
 *   - 16:12 – 16:13 **Friends** ^tdapqiq
 *   >>>>>>> origin/main
 *
 * A conflict whose every line is ours (entries, day headings, region markers, blank lines) is merged here with
 * no question: every entry from every side is kept, once. For an entry on both sides that differs, the line
 * that changed wins (see [settle] and [Before]); the fuller line only when that cannot be told. A conflict with any other text in it is the person's to settle and is never
 * touched. Repeated bad merges leave nested and unclosed markers; those are read as one conflict from the
 * first marker to the last. (conflict.ts)
 */
object TimeConflict {
    private val MARK = Regex("""^(<{7}|\|{7}|={7}|>{7})(?:$WS.*)?$""")
    private val QUICK = Regex("""^(<{7}|\|{7}|>{7})""", RegexOption.MULTILINE)
    private val EMPTY_BULLET = Regex("""^$WS*[-*+]$WS*$""")
    private val HASHES = Regex("""^#+$WS+""")
    private val BLOCK_ID = Regex("""\^([A-Za-z0-9-]+)[ \t]*$""", RegexOption.MULTILINE)
    /** An entry line ("- 09:00 – 10:00 **School** ^tabc"), as conflict.ts tests it. */
    private val TIME_LINE = Regex("""^$WS*[-*+]$WS+\d{1,2}:\d{2}$WS*[\u2013\u2014-]""")
    private val NEWLINE = Regex("""\r?\n""")

    /**
     * The entry lines of a note, each trimmed, one per line, in file order. What a note's entries looked like at
     * one moment, small enough to keep per file (see [Before]). The same as timeLines in conflict.ts.
     */
    fun timeLines(text: String): String =
        text.split(NEWLINE).filter { TIME_LINE.containsMatchIn(it) }.joinToString("\n") { it.jsTrim() }

    private fun lineSet(t: String): Set<String> = if (t.isEmpty()) emptySet() else t.split('\n').toHashSet()

    /** Entry lines that are in base, not in mine, and in the text: deleted here, put back by a union merge. */
    private fun staleLines(text: String, before: Before?): Set<String> {
        if (before == null || before.base == before.mine) return emptySet()
        val base = lineSet(before.base)
        val mine = lineSet(before.mine)
        return timeLines(text).split('\n').filterTo(HashSet<String>()) { it.isNotEmpty() && it in base && it !in mine }
    }

    /** True for a git conflict marker line: "<<<<<<< HEAD", "|||||||", "=======", ">>>>>>> origin/main". */
    fun isConflictMarker(t: String): Boolean = MARK.matches(t)

    /**
     * True when the text may hold a git conflict (a cheap test before the full read): conflict markers, or one
     * entry id twice, which is what git's union merge leaves (see [GIT_ATTRIBUTES]).
     */
    fun mayHaveConflict(text: String, before: Before? = null): Boolean =
        QUICK.containsMatchIn(text) || mayHaveTwins(text) || staleLines(text, before).isNotEmpty()

    /** True when some block id ("^th5fmwb") is on two lines. */
    fun mayHaveTwins(text: String): Boolean {
        val seen = HashSet<String>()
        for (m in BLOCK_ID.findAll(text)) if (!seen.add(m.groupValues[1])) return true
        return false
    }

    /**
     * The .gitattributes ObsiTime and Hours put in their folder. When the phone and the computer change the same
     * time file before they sync, git keeps the lines of both sides instead of stopping with a merge question;
     * the apps then keep each entry once (the changed line, see [settle]). Only the time files, anchored to the
     * folder: Waiting, the imports ("Imported from X.md"; "?" stands for the spaces, which a pattern cannot
     * hold), and the month and year files under their default names (YYYY-MM, YYYY). Any other note in the
     * folder, at any depth, and the settings file keep git's usual merge. Byte for byte GIT_ATTRIBUTES in
     * conflict.ts.
     */
    const val GIT_ATTRIBUTES =
        "# Made by ObsiTime and Hours. When two devices change the same time file before they sync,\n" +
            "# git keeps the lines of both, and the apps keep each entry once. So git never stops to ask.\n" +
            "# Only the time files: other notes here merge as usual.\n" +
            "/Waiting.md merge=union\n" +
            "/Imported?from?*.md merge=union\n" +
            "/[0-9][0-9][0-9][0-9]-[0-9][0-9].md merge=union\n" +
            "/[0-9][0-9][0-9][0-9].md merge=union\n"

    /** What older versions wrote: "*.md" took in every note under the folder. Replaced only when unchanged. */
    const val OLD_GIT_ATTRIBUTES =
        "# Made by ObsiTime and Hours. When two devices change the same time file before they sync,\n" +
            "# git keeps the lines of both, and the apps keep each entry once. So git never stops to ask.\n" +
            "*.md merge=union\n" +
            "ObsiTime.md !merge\n"

    /**
     * The .gitattributes to write over [had], or null to leave it: the old generated text, unchanged by the
     * person (line endings aside), becomes the new one in the same line endings. Anything else is theirs.
     */
    fun attributesUpdate(had: String): String? {
        if (had.replace("\r\n", "\n") != OLD_GIT_ATTRIBUTES) return null
        return if (had.contains("\r\n")) GIT_ATTRIBUTES.replace("\n", "\r\n") else GIT_ATTRIBUTES
    }

    /** "Merged a sync conflict in 2026-12-21: 2 entries kept from both sides." For a quiet note to the person. */
    fun mergedText(path: String, entries: Int): String {
        val name = path.substringAfterLast('/').removeSuffix(".md")
        return if (entries <= 0) "Merged a sync conflict in $name."
        else "Merged a sync conflict in $name: ${if (entries == 1) "1 entry" else "$entries entries"} kept from both sides."
    }

    /** A line a conflict of ours may hold besides its markers. */
    private fun understood(t: String): Boolean =
        t.jsTrim().isEmpty() || EMPTY_BULLET.matches(t) || TimeLine.parseLine(t) != null || TimeDoc.isDayHeading(t) || TimeDoc.isRegionMarker(t)

    /** No lines, with new lines ending as [eol]. */
    private fun empty(eol: String) = Lines(eol).also { it.lines.clear(); it.ends.clear() }

    private fun lastOf(r: Region) = if (r.close >= 0) r.close else r.end

    /**
     * The git conflicts in a note. One starts at "<<<<<<<" and ends at the ">>>>>>>" that closes it, counting
     * nested ones; one never closed runs to the last marker in the note. A lone "|||||||" or ">>>>>>>" is a
     * conflict of its own. A lone "=======" is not (it underlines a heading in markdown).
     */
    fun conflictZones(l: Lines): List<Zone> {
        val raw = ArrayList<IntArray>()
        var cur: IntArray? = null
        var depth = 0
        for (i in 0 until l.length) {
            val m = MARK.find(l[i]) ?: continue
            when (m.groupValues[1][0]) {
                '<' -> {
                    val c = cur ?: intArrayOf(i, i).also { cur = it }
                    c[1] = i
                    depth++
                }
                '>' -> {
                    val c = cur
                    if (c == null) {
                        raw += intArrayOf(i, i)
                        continue
                    }
                    c[1] = i
                    if (--depth <= 0) {
                        raw += c
                        cur = null
                        depth = 0
                    }
                }
                else -> {
                    val c = cur
                    if (c != null) c[1] = i else if (m.groupValues[1][0] == '|') raw += intArrayOf(i, i)
                }
            }
        }
        cur?.let { raw += it }
        if (raw.isEmpty()) return emptyList()
        val regions = TimeDoc.findRegions(l)
        return raw.map { (from, to) ->
            var all = true
            var touches = false
            for (i in from..to) {
                val t = l[i]
                if (MARK.matches(t)) continue
                if (!understood(t)) { all = false; break }
                if (t.jsTrim().isNotEmpty() && !EMPTY_BULLET.matches(t)) touches = true
            }
            // Only markers (and blank lines): ours when it sits inside one of our regions.
            if (all && !touches) touches = regions.any { it.open < from && to <= it.end }
            Zone(from, to, all && touches)
        }
    }

    /**
     * Of two lines for one entry, the fuller: one with an end over a running one; else the later end; else the
     * one with more of rating and note. The other's rating or note fills a gap in it, and its tags join it.
     */
    fun fuller(a: Entry, b: Entry): Entry {
        fun rank(e: Entry) = intArrayOf(if (e.end != null) 1 else 0, e.end ?: -1, (if (e.rating != null) 1 else 0) + (if (e.note.isNotEmpty()) 1 else 0))
        val ra = rank(a)
        val rb = rank(b)
        var win = a
        var lose = b
        for (k in ra.indices) if (ra[k] != rb[k]) {
            if (rb[k] > ra[k]) { win = b; lose = a }
            break
        }
        var note = win.note
        if (note.isEmpty()) note = lose.note else for (t in Tags.tagsOf(lose.note)) note = Tags.addTag(note, t)
        return win.copy(rating = win.rating ?: lose.rating, note = note)
    }

    /**
     * Of two lines for one entry, the one to keep. The copy that equals a line of [base] is the stale one (nobody
     * changed it since both devices had it), so the other wins whole: its shorter end, later start, missing tag
     * or rating stay as they are. When both or neither are in base, the fuller line (see [fuller], [Before]).
     */
    fun settle(a: Entry, b: Entry, rawA: String, rawB: String, base: Set<String>?): Entry {
        if (base != null) {
            val oa = rawA.jsTrim() in base
            val ob = rawB.jsTrim() in base
            if (oa != ob) return if (oa) b else a
        }
        return fuller(a, b)
    }

    /**
     * Merges the git conflicts of ours in a note. [date] is the day of a daily note, "" for a file with day
     * headings. [before]: what this device knew of the file before the merge, so the changed copy of an entry
     * wins and a delete stays a delete (see [Before]). Null when there is none to merge (conflicts with the
     * person's text in them stay as they are).
     */
    fun resolveConflicts(text: String, date: String, before: Before? = null): Resolved? {
        if (!mayHaveConflict(text, before)) return null
        val l = Lines(text)
        var ok = conflictZones(l).filter { it.ours }
        while (ok.isNotEmpty()) {
            val (failed, result) = tryPlan(l, ok, date, before)
            if (result != null) return result
            ok = ok.filter { it !in failed }
        }
        return resolveTwins(l, date, before)
    }

    /**
     * One entry on two lines in a device's region, with no markers: git's union merge kept both sides. Or a line
     * deleted here that the union put back (see [Before]). Each such region is read as a conflict of its own and
     * merged the same way. [Resolved.entries] counts the twins and the lines taken out again.
     */
    private fun resolveTwins(l: Lines, date: String, before: Before?): Resolved? {
        val text = l.toString()
        val stale = staleLines(text, before)
        if (!mayHaveTwins(text) && stale.isEmpty()) return null
        val p = TimeDoc.parseDoc(l, date)
        val count = HashMap<String, Int>()
        val devices = LinkedHashSet<String>()
        var gone = 0
        for (e in p.entries) {
            count.merge("${e.device}|${e.date}|${e.id}", 1, Int::plus)
            if (l[e.line].jsTrim() in stale) { devices += e.device; gone++ }
        }
        val twins = count.filterValues { it > 1 }.keys
        if (twins.isEmpty() && gone == 0) return null
        for (k in twins) devices += k.substringBefore('|')
        val zones = p.regions.filter { it.device in devices }.map { Zone(it.open, lastOf(it), true) }
        val (_, result) = tryPlan(l, zones, date, before)
        return result?.copy(entries = twins.size + gone)
    }

    private class Kept(val e: Entry, val raw: String, val n: Int)

    private fun tryPlan(l: Lines, zones: List<Zone>, date: String, before: Before?): Pair<Set<Zone>, Resolved?> {
        // The note without the markers of these conflicts: every side's lines one after another.
        val zoneOf = IntArray(l.length) { -1 }
        zones.forEachIndexed { k, z -> for (i in z.from..z.to) zoneOf[i] = k }
        val s = empty(l.eol)
        val origin = ArrayList<Int>()
        for (i in 0 until l.length) {
            if (zoneOf[i] >= 0 && MARK.matches(l[i])) continue
            s.lines += l[i]
            s.ends += l.ends[i]
            origin += i
        }
        if (s.length > 0 && l.ends[l.length - 1] == "") s.ends[s.length - 1] = ""
        val p = TimeDoc.parseDoc(s, date)
        // A line's day as its own side has it: the day heading above it in its side, else the one above the
        // conflict. (The sides one after another would put a line under the other side's heading.)
        fun sideDay(at: Int): String? {
            var i = at
            while (--i >= 0) {
                val t = l[i]
                if (zoneOf[i] >= 0 && MARK.matches(t)) i = zones[zoneOf[i]].from
                else if (TimeDoc.isDayHeading(t)) return t.replace(HASHES, "").jsTrim()
                else if (TimeDoc.isRegionMarker(t)) return null
            }
            return null
        }
        val byLine = HashMap<Int, Entry>()
        val entries = p.entries.map { e -> if (zoneOf[origin[e.line]] >= 0) e.copy(date = sideDay(origin[e.line]) ?: e.date) else e }
        for (e in entries) byLine[e.line] = e
        fun regionOf(j: Int) = p.regions.firstOrNull { it.open <= j && j <= lastOf(it) }

        val failed = LinkedHashSet<Zone>()
        val devices = LinkedHashSet<String>()
        val zoneDevices = zones.map { LinkedHashSet<String>() }
        val zoneKeys = HashSet<String>()
        zones.forEachIndexed { k, z ->
            // The zone's lines in the stripped note: a..b (b < a when only markers were in it).
            var a = origin.indexOfFirst { it >= z.from }
            if (a < 0) a = s.length
            var b = a - 1
            while (b + 1 < s.length && origin[b + 1] <= z.to) b++
            for (r in p.regions) if (r.open <= maxOf(b, a - 1) && lastOf(r) >= a) zoneDevices[k] += r.device
            for (j in a..b) {
                val t = s[j]
                if (t.jsTrim().isEmpty() || EMPTY_BULLET.matches(t)) continue
                if (regionOf(j) == null) failed += z
                if (TimeLine.parseLine(t) != null) {
                    val e = byLine[j]
                    // Not read as an entry (outside a region), or a day heading that puts it on another day.
                    if (e == null || (date.isNotEmpty() && e.date != date)) failed += z
                    else zoneKeys += "${e.device}|${e.date}|${e.id}"
                }
            }
            if (zoneDevices[k].isEmpty()) failed += z
        }
        zones.forEachIndexed { k, z -> if (z !in failed) devices += zoneDevices[k] }
        // A region with a line we cannot read is rebuilt by no one: the person's line would move.
        zones.forEachIndexed { k, z -> for (d in zoneDevices[k]) if (p.bad.any { it.device == d }) failed += z }
        if (failed.isNotEmpty()) return failed to null

        // Each device's entries, every side, once: the changed copy (see [settle]). A line deleted here that the
        // merge put back, unchanged and alone, goes again (see [Before]).
        val base = before?.let { lineSet(it.base) }
        val stale = staleLines(s.toString(), before)
        val winners = HashMap<String, List<Entry>>()
        for (d in devices) {
            val keyed = LinkedHashMap<String, Kept>()
            for (e in entries) {
                if (e.device != d) continue
                val key = "${e.date}|${e.id}"
                val raw = s[e.line].jsTrim()
                val had = keyed[key]
                keyed[key] = if (had == null) Kept(e, raw, 1) else {
                    val w = settle(had.e, e, had.raw, raw, base)
                    Kept(w, if (w === had.e) had.raw else if (w === e) raw else "", had.n + 1)
                }
            }
            winners[d] = keyed.values.filter { !(it.n == 1 && it.raw in stale) }.map { it.e }
                .sortedWith(compareBy<Entry> { it.date }.thenBy { it.start })
        }

        // Each of those regions emptied (the first kept, any others gone), and the conflicts' blank lines too.
        val drop = BooleanArray(s.length)
        val closeAfter = HashMap<Int, String>()
        val hidden = HashMap<String, Boolean>()
        for (d in devices) {
            p.regions.filter { it.device == d }.sortedBy { it.open }.forEachIndexed { i, r ->
                for (j in r.open..lastOf(r)) drop[j] = true
                if (i == 0) {
                    drop[r.open] = false
                    closeAfter[r.open] = TimeDoc.closeMarker(d, r.hidden)
                    hidden[d] = r.hidden
                }
            }
        }
        for (j in 0 until s.length) if (zoneOf[origin[j]] >= 0 && regionOf(j) == null) drop[j] = true
        val out = empty(l.eol)
        for (j in 0 until s.length) {
            if (drop[j]) continue
            out.lines += s[j]
            out.ends += s.ends[j].ifEmpty { l.eol }
            closeAfter[j]?.let {
                out.lines += it
                out.ends += l.eol
            }
        }
        if (out.length > 0 && l.ends[l.length - 1] == "") out.ends[out.length - 1] = ""
        for (d in devices) for (e in winners[d]!!) TimeDoc.putEntry(out, d, e.date, e, Place("", date.isEmpty(), hidden[d]!!))
        return emptySet<Zone>() to Resolved(out.toString(), zoneKeys.size, zones.map { it.from..it.to })
    }

    /** The #tags of a note, read and added as the plugin's tags.ts does (only what merging needs). */
    private object Tags {
        private const val SET = """\p{L}\p{N}\p{M}_\-/\x{1F000}-\x{1FAFF}\x{2600}-\x{27BF}"""
        private val TAG = Regex("""(^|$WS)#((?:[$SET]|\x{200D}|\x{FE0F})+)""")
        private val DIGITS = Regex("""^[\d/]+$""")
        private val SPACES = Regex("""[ \t]{2,}""")

        private fun isTag(t: String) = t.isNotEmpty() && !DIGITS.matches(t)
        private fun tidy(s: String) = s.replace(SPACES, " ").jsTrim()

        fun tagsOf(note: String): List<String> {
            val out = ArrayList<String>()
            val seen = HashSet<String>()
            for (m in TAG.findAll(note)) {
                val t = m.groupValues[2].trimEnd('/')
                if (!isTag(t) || !seen.add(t.lowercase())) continue
                out += t
            }
            return out
        }

        fun addTag(note: String, tag: String): String =
            if (tagsOf(note).any { it.equals(tag, ignoreCase = true) }) tidy(note) else tidy("$note #$tag")
    }
}
