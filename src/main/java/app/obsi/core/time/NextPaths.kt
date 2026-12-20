package app.obsi.core.time

import app.obsi.core.time.TimeDates.DAY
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
    /** Within an hour of now (either way, across midnight too). */
    private const val NEAR = 60
    /** Within two hours: a weaker vote. */
    private const val CLOSE = 120
    /** "Straight after": a start within this many minutes of the end of an [after] entry. */
    private const val FOLLOWS = 30

    /** Minutes between two times of day, the short way round the clock. */
    fun clockDistance(a: Int, b: Int): Int {
        val d = Math.floorMod(a - b, DAY)
        return minOf(d, DAY - d)
    }

    /** One entry's vote. Pure, so the weights can be tested on their own. */
    fun vote(entryStart: Int, minute: Int, sameWeekday: Boolean, ageDays: Int, follows: Boolean): Double {
        val dist = clockDistance(entryStart, minute)
        var w = 1.0
        if (dist <= NEAR) w += 4.0 else if (dist <= CLOSE) w += 1.5
        if (sameWeekday) w += if (dist <= CLOSE) 3.0 else 0.5
        if (follows) w += 4.0
        // A week old counts about half; a month old about a sixth. Habits change, so recent days lead.
        val fade = 1.0 / (1.0 + ageDays.coerceAtLeast(0) / 7.0)
        return w * fade
    }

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
        class Score(val path: String, var w: Double, var last: Long)
        val score = LinkedHashMap<String, Score>()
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
                val s = score.getOrPut(k) { Score(e.shown, 0.0, Long.MIN_VALUE) }
                s.w += vote(e.start, minute, same, age, follows)
                val at = -age.toLong() * DAY + e.start
                if (at > s.last) s.last = at
            }
        }
        return score.values.sortedWith(compareByDescending<Score> { it.w }.thenByDescending { it.last }).take(limit).map { it.path }
    }
}
