package app.obsi.core.time

/**
 * "Off the clock": time that fills the day but never counts in totals, goals or reviews (sleep, a nap). It still
 * shows on the time log and still covers the day: no gap, no "nothing tracked" reminder while it runs.
 *
 * Where it is kept: the "Off the clock" column of the path table in `Obsi/ObsiTime/ObsiTime.md` ([PathRow.offClock]).
 * A cell says `yes` (off the clock) or `no` (counts); an empty cell follows the parent path, and a path named Sleep
 * or Nap (at any level) is off the clock until it is switched. One entry is off the clock with `#off` in its note.
 *
 * The same rules as ObsiTime's own OffClock (which this replaces), so both give the same numbers. No Android in it.
 */
object TimeOffClock {
    /** The column's name as written in a new column. */
    const val COLUMN = "Off the clock"

    /** The tag that takes one entry off the clock. */
    const val TAG = "off"

    /** Path names that are off the clock until switched. */
    private val DEFAULT_OFF = setOf("sleep", "nap")

    private val YES = Regex("^(yes|true|on|x|off|✓)$", RegexOption.IGNORE_CASE)
    private val NO = Regex("^(no|false|counts|count)$", RegexOption.IGNORE_CASE)

    /** A cell's value: true = off the clock, false = counts, null = empty or unreadable (follows the parent). */
    fun cell(v: String): Boolean? {
        val t = v.jsTrim()
        return when {
            YES.matches(t) -> true
            NO.matches(t) -> false
            else -> null
        }
    }

    /** What a cell says for a value. */
    fun cellText(off: Boolean?): String = when (off) { true -> "yes"; false -> "no"; null -> "" }

    /** A tag as the background tagger reads it: `#` after a space or at the start, then letters, digits, `_`, `/`, `-`. */
    private val TAG_RE = Regex("""(^|\s)#([\p{L}\p{N}_/-]+)""")

    /** True when [note] holds `#off` (any case). */
    fun hasTag(note: String): Boolean = TAG_RE.findAll(note).any { it.groupValues[2].equals(TAG, ignoreCase = true) }

    /** The paths switched by hand, by [TimePaths.keyOf]: true = off the clock, false = counts. */
    data class Clock(val set: Map<String, Boolean> = emptyMap()) {
        /** True when time on [path] is off the clock: its own switch, else the nearest parent's, else Sleep or Nap. */
        fun isOff(path: String): Boolean {
            var p = TimePaths.cleanPath(path)
            while (p.isNotEmpty()) {
                set[TimePaths.keyOf(p)]?.let { return it }
                if (TimePaths.leafOf(p).lowercase() in DEFAULT_OFF) return true
                p = TimePaths.parentOf(p)
            }
            return false
        }

        /** True when [path] has a switch of its own (not one it follows). */
        fun isSet(path: String): Boolean = TimePaths.keyOf(path) in set

        /** One entry: its (resolved) path, or `#off` in its note. */
        fun isOff(e: DayEntry): Boolean = isOff(e.shown) || hasTag(e.note)

        /** An entry by its (resolved) path and note. */
        fun isOff(path: String, note: String): Boolean = isOff(path) || hasTag(note)

        /** True when [path] counts (it is not off the clock). */
        fun counts(path: String): Boolean = !isOff(path)

        /**
         * What to write for [path] to make it [off]: null (empty cell) when that is what it would be anyway from its
         * parent or the Sleep and Nap default, so the table only holds real choices.
         */
        fun switchFor(path: String, off: Boolean): Boolean? {
            val without = Clock(set - TimePaths.keyOf(path))
            return if (without.isOff(path) == off) null else off
        }
    }

    /** The switches in the path table's rows (first row per path wins, as [TimeShared.readRows] gives them). */
    fun clockOf(rows: List<PathRow>): Clock {
        val out = LinkedHashMap<String, Boolean>()
        for (r in rows) {
            val v = r.offClock ?: continue
            val k = TimePaths.keyOf(r.path)
            if (k.isNotEmpty() && k !in out) out[k] = v
        }
        return Clock(out)
    }

    /** The switches in a settings file's text. A missing column or file means none (Sleep and Nap still default). */
    fun read(text: String?): Clock = if (text.isNullOrEmpty()) Clock() else runCatching { clockOf(TimeShared.readRows(text)) }.getOrDefault(Clock())

    /**
     * Sets [path]'s switch in the settings file, by line: true = off the clock, false = counts, null = follow the
     * parent (or the Sleep and Nap default). Adds the row and the column when missing; every other cell stays.
     */
    fun write(l: Lines, path: String, off: Boolean?) {
        val clean = TimePaths.cleanPath(path)
        if (clean.isEmpty()) return
        val row = TimeShared.readRows(l).firstOrNull { TimePaths.keyOf(it.path) == TimePaths.keyOf(clean) }
        if (row == null) {
            if (off == null) return
            TimeShared.setRow(l, PathRow.empty(clean).copy(offClock = off))
            return
        }
        if (row.offClock == off) return
        TimeShared.setRow(l, row.copy(offClock = off))
    }

    // ------------------------------------------------------------ Counting

    /**
     * The day as it counts: off-the-clock entries stay in [Day.entries] and its gaps and untracked minutes stay as
     * they were (the time is covered), but they leave the total, the good and rated minutes and the rating. In
     * [Day.rolled] an off entry counts only toward paths that are off the clock themselves (so a goal on Sleep still
     * sees its minutes; Life above Life/Sleep does not). Worked out from the entries every time, so it is safe to run
     * on a day that was counted already.
     */
    fun count(day: Day, clock: Clock): Day {
        // Nothing off and nothing taken out before: the day as it was built.
        if (day.entries.none { clock.isOff(it) } && day.total == day.entries.sumOf { it.min }) return day
        val rolled = LinkedHashMap<String, Int>()
        val names = LinkedHashMap<String, String>()
        var total = 0
        var good = 0
        var rated = 0
        var sum = 0.0
        for (e in day.entries) {
            val off = clock.isOff(e)
            if (!off) {
                total += e.min
                e.rating?.let { r ->
                    rated += e.min
                    sum += r.toDouble() * e.min
                    if (r >= 4) good += e.min
                }
            }
            for (p in TimePaths.ancestors(e.shown)) {
                val k = p.lowercase()
                if (k !in names) names[k] = p
                if (off && !clock.isOff(p)) continue
                rolled[k] = (rolled[k] ?: 0) + e.min
            }
        }
        return day.copy(
            total = total, good = good, rated = rated,
            rating = if (rated > 0) Math.round(sum / rated * 10) / 10.0 else null,
            rolled = rolled, names = names,
        )
    }

    fun countAll(days: List<Day>, clock: Clock): List<Day> = days.map { count(it, clock) }

    /** The entries that count (for sums made from entries rather than from [Day.rolled]). */
    fun counted(entries: List<DayEntry>, clock: Clock): List<DayEntry> = entries.filterNot { clock.isOff(it) }

    /** Rolled-up minutes without the paths that are off the clock: for lists of where time went. */
    fun countedRolled(rolled: Map<String, Int>, names: Map<String, String> = emptyMap(), clock: Clock): Map<String, Int> =
        rolled.filterKeys { k -> clock.counts(names[k] ?: k) }
}
