package app.obsi.core.time

import java.time.LocalDate

/** One milestone under an aim, a Tasks checkbox. [text] has its ✅/❌ date taken out. */
data class AimStep(val text: String, val done: Boolean)

/**
 * The top of the pyramid: what the paths under it are for ("Get into engineering", by September).
 * [by] is kept as written; [byDate] reads it as a date.
 */
data class Aim(
    val name: String,
    val by: String = "",
    val paths: List<String> = emptyList(),
    /** A link to the user's own note ("[[Engineering]]"), as written. */
    val note: String = "",
    /** Who this makes you ("Someone who finishes what they start"). */
    val becoming: String = "",
    val steps: List<AimStep> = emptyList(),
    /** Other "Key: value" lines under the aim, kept as written. */
    val extra: List<String> = emptyList(),
) {
    val byDate: LocalDate? get() = TimeDates.parseYmd(by.jsTrim())
}

/**
 * Aims in the shared settings note, after the daily tasks:
 *
 *   ## Aims
 *
 *   ### Get into engineering
 *   By: 2027-09-01
 *   Paths: School/Math, School/Physics
 *   Note: [[Engineering]]
 *   Becoming: Someone who finishes what they start
 *   Steps:
 *   - [x] Finish Math 30-1 ✅ 2026-11-02
 *   - [ ] Apply to the U of A 📅 2027-02-01
 *
 * The section ends at the first line that is not blank, an `###` aim name, a `Key: value` line or a checkbox, so
 * the day templates, the path table or the user's own text after it is never taken in. Each aim is rewritten only
 * when it changed, and then only its own lines; a step that reads the same keeps its exact line.
 */
object Aims {
    const val HEADING = "## Aims"
    private val SECTION = Regex("""^##[ \t]+aims[ \t]*$""", RegexOption.IGNORE_CASE)
    private val NAME = Regex("""^###[ \t]+(.+?)[ \t]*$""")
    private val KEYLINE = Regex("""^([A-Za-z][A-Za-z ]{0,30}?)[ \t]*:(?:[ \t]+(.*))?$""")
    private val LIST_SPLIT = Regex("""[ \t]*[,;][ \t]*""")

    fun key(name: String): String = name.replace(TaskText.SPACES, " ").jsTrim().lowercase()

    private fun ours(t: String): Boolean {
        val s = t.jsTrim()
        return s.isEmpty() || NAME.matches(s) || KEYLINE.matches(s) || TaskText.LINE.matches(t)
    }

    /** The section's lines [heading, last], or null when the note has none. */
    fun region(l: Lines): IntArray? {
        val h = (0 until l.length).firstOrNull { SECTION.matches(l[it].jsTrim()) } ?: return null
        var last = h
        var i = h + 1
        while (i < l.length && ours(l[i])) {
            if (l[i].isNotBlank()) last = i
            i++
        }
        return intArrayOf(h, last)
    }

    /** A step line as a step, or null. */
    fun parseStep(line: String): AimStep? {
        val m = TaskText.LINE.matchEntire(line) ?: return null
        val text = TaskText.STATE.replace(m.groupValues[4], "").replace(TaskText.SPACES, " ").jsTrim()
        if (text.isEmpty()) return null
        return AimStep(text, TaskBlock.stateOf(line) == TaskState.Done)
    }

    /** The aims in lines [from, to]; each starts at its `###` line. */
    private fun parseRange(l: Lines, from: Int, to: Int): List<Aim> {
        val out = ArrayList<Aim>()
        var cur: Aim? = null
        fun flush() {
            val a = cur ?: return
            if (a.name.isNotEmpty() && out.none { key(it.name) == key(a.name) }) out += a
        }
        for (i in from..to) {
            val raw = l[i]
            val t = raw.jsTrim()
            if (t.isEmpty()) continue
            val n = NAME.matchEntire(t)
            if (n != null) {
                flush()
                cur = Aim(n.groupValues[1].replace(TaskText.SPACES, " ").jsTrim())
                continue
            }
            val a = cur ?: continue
            val step = if (TaskText.LINE.matches(raw)) parseStep(raw) else null
            if (step != null) {
                cur = a.copy(steps = a.steps + step)
                continue
            }
            if (TaskText.LINE.matches(raw)) continue
            val k = KEYLINE.matchEntire(t) ?: continue
            val v = k.groups[2]?.value?.jsTrim().orEmpty()
            cur = when (k.groupValues[1].jsTrim().lowercase()) {
                "by" -> a.copy(by = v)
                "paths", "path" -> a.copy(paths = v.split(LIST_SPLIT).map { TimePaths.cleanPath(it) }.filter { it.isNotEmpty() })
                "note" -> a.copy(note = v)
                "becoming" -> a.copy(becoming = v)
                "steps" -> a
                else -> a.copy(extra = a.extra + t)
            }
        }
        flush()
        return out
    }

    fun parse(text: String): List<Aim> = parse(Lines(text))

    fun parse(l: Lines): List<Aim> {
        val r = region(l) ?: return emptyList()
        if (r[1] <= r[0]) return emptyList()
        return parseRange(l, r[0] + 1, r[1])
    }

    /** An aim's lines; [old] are its lines as they were, so steps that read the same keep their exact line. */
    fun aimLines(a: Aim, old: List<String> = emptyList()): List<String> {
        val out = arrayListOf("### ${a.name.replace(TaskText.SPACES, " ").jsTrim()}")
        if (a.by.isNotBlank()) out += "By: ${a.by.jsTrim()}"
        if (a.paths.isNotEmpty()) out += "Paths: " + a.paths.joinToString(", ")
        if (a.note.isNotBlank()) out += "Note: ${a.note.jsTrim()}"
        if (a.becoming.isNotBlank()) out += "Becoming: ${a.becoming.jsTrim()}"
        out += a.extra
        if (a.steps.isNotEmpty()) {
            out += "Steps:"
            val oldSteps = old.filter { parseStep(it) != null }.toMutableList()
            for (s in a.steps) {
                val keep = oldSteps.firstOrNull { parseStep(it) == s }
                if (keep != null) {
                    oldSteps.remove(keep)
                    out += keep
                } else out += "- [${if (s.done) "x" else " "}] ${s.text}"
            }
        }
        return out
    }

    /** The lines of the aim called [name]: [its ### line, its last line], or null. */
    private fun aimRange(l: Lines, r: IntArray, name: String): IntArray? {
        val k = key(name)
        var i = r[0] + 1
        while (i <= r[1]) {
            val n = NAME.matchEntire(l[i].jsTrim())
            if (n != null && key(n.groupValues[1]) == k) {
                var last = i
                var j = i + 1
                while (j <= r[1] && NAME.matchEntire(l[j].jsTrim()) == null) {
                    if (l[j].isNotBlank()) last = j
                    j++
                }
                return intArrayOf(i, last)
            }
            i++
        }
        return null
    }

    /**
     * Sets one aim: the aim called [oldName] has its lines replaced (left alone when it already reads as [aim]),
     * else the aim is added at the end of the section, after a blank line. The section is added when missing.
     */
    fun setAim(text: String, aim: Aim, oldName: String = aim.name): String {
        val l = Lines(text)
        var r = region(l)
        if (r == null) {
            var n = l.length
            while (n > 0 && l[n - 1].isBlank()) n--
            val add = ArrayList<String>()
            if (n > 0) add += ""
            add += HEADING
            l.insert(n, add)
            r = region(l)!!
        }
        val at = aimRange(l, r, oldName) ?: if (key(oldName) != key(aim.name)) aimRange(l, r, aim.name) else null
        if (at != null) {
            if (parseRange(l, at[0], at[1]).firstOrNull() == aim) return text
            val old = (at[0]..at[1]).map { l[it] }
            l.remove(at[0], at[1] - at[0] + 1)
            l.insert(at[0], aimLines(aim, old))
        } else {
            l.insert(r[1] + 1, listOf("") + aimLines(aim))
        }
        return l.toString()
    }

    /** Takes an aim and its lines out (and the blank line before it). The same text when there is none. */
    fun removeAim(text: String, name: String): String {
        val l = Lines(text)
        val r = region(l) ?: return text
        val at = aimRange(l, r, name) ?: return text
        var from = at[0]
        if (from - 1 > r[0] && l[from - 1].isBlank()) from--
        l.remove(from, at[1] - from + 1)
        return l.toString()
    }

    /** Ticks, unticks or skips step [index] (0-based) of the aim called [name]: one line, as in the daily note. */
    fun editStep(text: String, name: String, index: Int, op: TaskOp, date: LocalDate, fmt: TaskFormat = TaskFormat.EMOJI): String {
        val l = Lines(text)
        val r = region(l) ?: return text
        val at = aimRange(l, r, name) ?: return text
        var n = 0
        for (i in at[0] + 1..at[1]) {
            if (parseStep(l[i]) == null) continue
            if (n == index) {
                val next = TaskBlock.editLine(l[i], op, date, fmt)
                if (next == l[i]) return text
                l[i] = next
                return l.toString()
            }
            n++
        }
        return text
    }

    /** "Step 7 of 23": the first step not done, 1-based, with the count. Null when there are no steps or all are done. */
    fun nextStep(a: Aim): Triple<Int, Int, AimStep>? {
        val i = a.steps.indexOfFirst { !it.done }
        return if (i < 0) null else Triple(i + 1, a.steps.size, a.steps[i])
    }

    /** The aim a path sits under: the first aim listing it or one of its parents. */
    fun aimOf(aims: List<Aim>, path: String): Aim? =
        aims.firstOrNull { a -> a.paths.any { TimePaths.isUnder(path, it) } }
}
