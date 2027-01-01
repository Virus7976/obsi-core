package app.obsi.core.time

import java.time.LocalDate

/**
 * Funnel counts: a path that counts steps in order, from the path table's "Counts" column:
 *
 *   | Path              | Colour | Goal | Counts                                  |
 *   | Business/Outreach |        |      | Dials › Pitches › Conversations › Booked |
 *
 * Steps split on "›" (or "»", "→", ">", commas). Each step's daily number sits in the daily note's front matter as
 * the path's count key plus the step, in the count goal's style: `outreach-dials: 42`, `outreach-booked: 1`.
 * Not the "Counts for" column (plan blocks a path fills): only a header that is exactly "Counts" is read.
 */
object Funnel {
    private val STEP_SPLIT = Regex("""[ \t]*(?:›|»|→|>|,)[ \t]*""")
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val EDGE_DASH = Regex("""^-+|-+$""")
    private val ROW_START = Regex("""^$WS*\|""")
    private val RULE = Regex("""^$WS*\|?$WS*:?-{2,}""")
    private val ROW_END = Regex("""$WS*\|?$WS*$""")

    fun splitSteps(cell: String): List<String> =
        cell.split(STEP_SPLIT).map { it.replace(TaskText.SPACES, " ").jsTrim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

    fun formatSteps(steps: List<String>): String = steps.joinToString(" › ")

    private fun slugPart(s: String, empty: String) = s.lowercase().replace(NOT_WORD, "-").replace(EDGE_DASH, "").ifEmpty { empty }

    /** The count key of a path, as the count goal writes it: its last segment ("Business/Outreach" → "outreach"). */
    fun countKey(path: String): String = slugPart(TimePaths.cleanPath(path).split("/").last(), "count")

    /** The front matter key of one step: "Business/Outreach", "Dials" → "outreach-dials". */
    fun stepKey(path: String, step: String): String = countKey(path) + "-" + slugPart(step, "step")

    // ------------------------------------------------------------ The column

    private class Table(val head: Int, val path: Int, val counts: Int, val first: Int, val last: Int)

    /** The first table with a Path column, as TimeShared reads it. */
    private fun table(l: Lines): Table? {
        for (i in 0 until l.length - 1) {
            if (!ROW_START.containsMatchIn(l[i])) continue
            val head = TimeShared.cells(l[i]).map { it.lowercase() }
            val p = head.indexOf("path")
            if (p < 0 || !RULE.containsMatchIn(l[i + 1])) continue
            var last = i + 1
            while (last + 1 < l.length && ROW_START.containsMatchIn(l[last + 1])) last++
            return Table(i, p, head.indexOf("counts"), i + 2, last)
        }
        return null
    }

    /** Every path's steps, keyed by [TimePaths.keyOf]. Paths with no steps are left out. */
    fun readSteps(settingsText: String): Map<String, List<String>> {
        val l = Lines(settingsText)
        val t = table(l) ?: return emptyMap()
        if (t.counts < 0) return emptyMap()
        val out = LinkedHashMap<String, List<String>>()
        for (i in t.first..t.last) {
            val c = TimeShared.cells(l[i])
            val p = TimePaths.cleanPath(c.getOrElse(t.path) { "" })
            val s = splitSteps(c.getOrElse(t.counts) { "" })
            if (p.isNotEmpty() && s.isNotEmpty()) out.putIfAbsent(TimePaths.keyOf(p), s)
        }
        return out
    }

    /**
     * Sets a path's steps in its row, adding the "Counts" column when the table has none. The row must exist
     * (TimeShared.setRow adds it); false when there is no table or no such row, or nothing changed.
     */
    fun setSteps(l: Lines, path: String, steps: List<String>): Boolean {
        var t = table(l) ?: return false
        val row = (t.first..t.last).firstOrNull { TimePaths.keyOf(TimeShared.cells(l[it]).getOrElse(t.path) { "" }) == TimePaths.keyOf(path) } ?: return false
        val value = formatSteps(steps)
        if (t.counts < 0) {
            if (steps.isEmpty()) return false
            l[t.head] = l[t.head].replaceFirst(ROW_END, "") + " | Counts |"
            l[t.head + 1] = l[t.head + 1].replaceFirst(ROW_END, "") + " | ------ |"
            for (i in t.first..t.last) l[i] = l[i].replaceFirst(ROW_END, "") + " |  |"
            t = table(l)!!
        }
        val cells = TimeShared.cells(l[row]).toMutableList()
        while (cells.size <= t.counts) cells += ""
        if (cells[t.counts] == value) return false
        cells[t.counts] = value
        l[row] = "| " + cells.joinToString(" | ") { it.replace("|", "\\|") } + " |"
        return true
    }

    // ------------------------------------------------------------ The numbers

    private fun number(v: Any?): Int = ((v as? String)?.jsTrim()?.toDoubleOrNull() ?: 0.0).let { if (it.isFinite() && it > 0) it.toInt() else 0 }

    /** The day's number per step, in step order, from a daily note's text (0 when missing). */
    fun values(noteText: String, path: String, steps: List<String>): List<Int> {
        val f = TimeFrontmatter.read(noteText)
        return steps.map { number(f[stepKey(path, it)]) }
    }

    /** The note with one step's number set (a key at 0 or below is taken out). The same text when unchanged. */
    fun setValue(noteText: String, path: String, step: String, n: Int): String {
        val l = Lines(noteText)
        val k = stepKey(path, step)
        val changed = if (n <= 0) TimeFrontmatter.removeKey(l, k) else TimeFrontmatter.setKey(l, k, n.toString())
        return if (changed) l.toString() else noteText
    }

    /** +[delta] on one step (the running notice's "+1"). */
    fun add(noteText: String, path: String, step: String, delta: Int = 1): String =
        setValue(noteText, path, step, number(TimeFrontmatter.read(noteText)[stepKey(path, step)]) + delta)

    /** Each step's total over [from]..[to] (both in). [note] gives a day's note text, null when there is none. */
    fun totals(from: LocalDate, to: LocalDate, path: String, steps: List<String>, note: (LocalDate) -> String?): List<Int> {
        val sum = IntArray(steps.size)
        var d = from
        while (!d.isAfter(to)) {
            note(d)?.let { t -> values(t, path, steps).forEachIndexed { i, v -> sum[i] += v } }
            d = d.plusDays(1)
        }
        return sum.toList()
    }

    /** Step to step conversion: totals[i + 1] / totals[i], null where the step before is 0. One shorter than [totals]. */
    fun conversions(totals: List<Int>): List<Double?> =
        (1 until totals.size).map { i -> if (totals[i - 1] <= 0) null else totals[i].toDouble() / totals[i - 1] }

    /** "42 › 9 › 3 › 1". */
    fun formatValues(values: List<Int>): String = values.joinToString(" › ")
}

/** The worst, average and best day over a window: "Floor 3 · average 5 · best 8". */
data class DaySpread(val floor: Int, val average: Double, val best: Int, val days: Int)

object DaySpreads {
    /**
     * Floor, average and best over the [days] days ending on [end] (both in), for a path's daily minutes or a count.
     * [value] gives a day's number, null when nothing was kept; with [missingAsZero] such a day counts as 0, else it
     * is left out. Days [skip] says (days off, days before learn-from) are left out. Null when no day counts.
     */
    fun of(
        end: LocalDate,
        days: Int = 28,
        missingAsZero: Boolean = true,
        skip: (LocalDate) -> Boolean = { false },
        value: (LocalDate) -> Int?,
    ): DaySpread? {
        val vals = ArrayList<Int>()
        for (i in days - 1 downTo 0) {
            val d = end.minusDays(i.toLong())
            if (skip(d)) continue
            val v = value(d) ?: if (missingAsZero) 0 else null
            if (v != null) vals += v
        }
        if (vals.isEmpty()) return null
        return DaySpread(vals.min(), vals.sum().toDouble() / vals.size, vals.max(), vals.size)
    }
}
