package app.obsi.core.time

import app.obsi.core.phone.TimeOfDayRank
import java.time.DayOfWeek

/**
 * The paths you are likeliest to start next, with no AI: counts from your own past days, by the hour and the
 * weekday. Used for the nudge's two buttons, the paths offered after a stop, the launcher shortcuts and the
 * widget order, so every surface offers the same few paths at the same moment.
 *
 * Each past entry votes for its path. A vote counts more when the entry started near this time of day, more
 * again on the same weekday, more when it came straight after [after] (what you just stopped), and fades with
 * age. Archived paths, and [exclude] (what runs or just ended), never show.
 */
object NextPaths {
    /** "Straight after": a start within this many minutes of the end of an [after] entry. */
    private const val FOLLOWS = 30

    /** Minutes between two times of day, the short way round the clock. The math lives in [TimeOfDayRank]. */
    fun clockDistance(a: Int, b: Int): Int = TimeOfDayRank.clockDistance(a, b)

    /** One entry's vote. Pure, so the weights can be tested on their own. The same weights as [TimeOfDayRank.vote]. */
    fun vote(entryStart: Int, minute: Int, sameWeekday: Boolean, ageDays: Int, follows: Boolean): Double =
        TimeOfDayRank.vote(entryStart, minute, sameWeekday, ageDays, follows)

    /**
     * The ranked paths for [date] at [minute]. [days] are past days (and today so far); entries on or after
     * now are ignored. Ties go to the path used last.
     */
    fun rank(
        days: List<Day>,
        date: String,
        minute: Int,
        rows: Map<String, PathRow> = emptyMap(),
        limit: Int = 4,
        exclude: Collection<String> = emptyList(),
        after: String? = null,
    ): List<String> {
        val weekday: DayOfWeek? = TimeDates.parseYmd(date)?.dayOfWeek
        val skip = exclude.map { TimePaths.keyOf(it) }.toSet()
        val afterKey = after?.let { TimePaths.keyOf(it) }?.takeIf { it.isNotEmpty() }
        // The path as first written, for each key: what the ranked keys are shown as.
        val shown = HashMap<String, String>()
        val uses = ArrayList<TimeOfDayRank.Use<String>>()
        for (d in days) {
            val age = TimeDates.daysBetween(d.date, date)
            if (age < 0) continue
            val same = weekday != null && TimeDates.parseYmd(d.date)?.dayOfWeek == weekday
            val sorted = d.entries.sortedBy { it.start }
            for ((i, e) in sorted.withIndex()) {
                if (age == 0 && e.start >= minute) continue
                val k = TimePaths.keyOf(e.shown)
                if (k.isEmpty() || k in skip || rows[k]?.archived == true) continue
                val prev = sorted.getOrNull(i - 1)
                val follows = afterKey != null && prev != null && TimePaths.keyOf(prev.shown) == afterKey && e.start - prev.until in 0..FOLLOWS
                shown.getOrPut(k) { e.shown }
                uses += TimeOfDayRank.Use(k, age, e.start, same, follows)
            }
        }
        return TimeOfDayRank.rank(uses, minute, limit).map { shown[it] ?: it }
    }
}
