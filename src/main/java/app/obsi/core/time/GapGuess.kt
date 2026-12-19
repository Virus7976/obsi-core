package app.obsi.core.time

import app.obsi.core.time.TimeDates.DAY

/** A best guess for an untracked stretch: the path, and how many past days agree. */
data class Guess(val path: String, val votes: Int)

/**
 * The plain guess for a gap, with no AI: the path you usually have at that time on that weekday. Past days
 * vote with the path that covered the middle of the gap; the same weekday counts double. A guess needs two
 * votes, so one odd day never becomes a suggestion.
 */
object GapGuess {
    fun guess(date: String, gap: Gap, past: List<Day>, minVotes: Int = 2): Guess? {
        val mid = (gap.start + gap.end) / 2
        val weekday = TimeDates.parseYmd(date)?.dayOfWeek ?: return null
        val votes = LinkedHashMap<String, Pair<String, Int>>()
        for (d in past) {
            if (d.date >= date) continue
            val same = TimeDates.parseYmd(d.date)?.dayOfWeek == weekday
            val hit = covering(d, mid) ?: continue
            val k = TimePaths.keyOf(hit)
            val (name, n) = votes[k] ?: (hit to 0)
            votes[k] = name to n + if (same) 2 else 1
        }
        val best = votes.values.maxByOrNull { it.second } ?: return null
        return if (best.second >= minVotes) Guess(best.first, best.second) else null
    }

    /** The path that covered minute [mid] on a day (its own entries, then one spilling in from the night before). */
    fun covering(d: Day, mid: Int): String? {
        d.entries.lastOrNull { it.start <= mid && it.until > mid }?.let { return it.shown }
        return d.spill.lastOrNull { it.until - TimeDates.daysBetween(it.date, d.date) * DAY > mid }?.shown
    }
}
