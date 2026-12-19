package app.obsi.core.time

import app.obsi.core.time.TimeDates.DAY

/** A moment: a date and minutes after its midnight. */
data class Now(val date: String, val minute: Int)

/** An entry with its end worked out. */
data class DayEntry(
    val entry: Entry,
    /** The path after old names are resolved. */
    val shown: String,
    /** The end used for counting: its own, the next start, or now. */
    val until: Int,
    /** No end of its own and nothing started after it. */
    val running: Boolean,
    /** Minutes, until - start. */
    val min: Int,
) {
    val id get() = entry.id
    val start get() = entry.start
    val end get() = entry.end
    val path get() = entry.path
    val rating get() = entry.rating
    val note get() = entry.note
    val device get() = entry.device
    val date get() = entry.date
}

data class Gap(val start: Int, val end: Int)

data class Day(
    val date: String,
    val entries: List<DayEntry>,
    val total: Int,
    /** Minutes rated Good (4 or 5). */
    val good: Int,
    /** Rated minutes. */
    val rated: Int,
    /** Average rating weighted by minutes, or null when nothing is rated. */
    val rating: Double?,
    val untracked: Int,
    val gaps: List<Gap>,
    /** Minutes per path key, rolled up: "school" holds School + School/Math + …. */
    val rolled: Map<String, Int>,
    /** Display name per path key. */
    val names: Map<String, String>,
    /** Lines in our regions that could not be read. */
    val bad: Int,
    /** Entries from earlier days that run into this one (a night's sleep). */
    val spill: List<DayEntry>,
)

data class BuildInput(
    /** Entries of the days asked for and, when known, the day before (for spill-over) and the day after (to close open entries). */
    val entries: List<Entry>,
    val aliases: Aliases = Aliases(),
    val now: Now? = null,
    val bad: Map<String, Int> = emptyMap(),
)

data class RatingSum(var sum: Double, var min: Int)

data class Summed(
    val total: Int, val good: Int, val rated: Int, val rating: Double?, val untracked: Int,
    val rolled: Map<String, Int>, val names: Map<String, String>, val ratings: Map<String, RatingSum>,
)

enum class KeyName(val id: String) {
    Total("total"), Untracked("untracked"), Good("good"), Rating("rating"), Paths("paths");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

data class KeyOptions(val prefix: String, val keys: List<KeyName>, val depth: Int, val rounding: Int)

/**
 * Builds days from entries of every device. Pure: the same entries and the same "now" give the same day on
 * the phone and the desktop. (day.ts)
 *
 * - An entry belongs to the day it started; its minutes all count there, even past midnight.
 * - An open entry ends at the next start from any device; the newest open entry is running until now.
 * - Gaps are the untracked minutes between the day's first tracked minute and its last (or now, today),
 *   counting time covered by an entry from the day before.
 */
object DayBuild {
    private fun abs(base: String, date: String, min: Int) = TimeDates.daysBetween(base, date) * DAY + min

    private fun round1(x: Double) = TimeDates.jsRound(x * 10) / 10.0

    /** Works out the end of every entry. Returns them sorted by start. */
    fun resolveEnds(input: BuildInput): List<DayEntry> {
        val base = input.entries.fold(input.now?.date ?: "9999-12-31") { m, e -> if (e.date < m) e.date else m }
        val al = input.aliases
        val list = input.entries.map { it to abs(base, it.date, it.start) }
            .sortedWith(compareBy<Pair<Entry, Int>> { it.second }.thenBy { if (it.first.end == null) 1 else 0 })
        val nowAbs = input.now?.let { abs(base, it.date, it.minute) }
        return list.mapIndexed { i, (e, a) ->
            var running = false
            val until: Int
            if (e.end != null) until = e.end
            else {
                val next = list.subList(i + 1, list.size).firstOrNull { it.second > a }
                if (next != null) until = next.second - a + e.start
                else {
                    running = true
                    until = if (nowAbs != null && nowAbs >= a) nowAbs - a + e.start else e.start
                }
            }
            DayEntry(e, al.resolve(e.path), until, running, maxOf(0, until - e.start))
        }
    }

    /** Builds each date in [dates] from the resolved entries. */
    fun buildDays(dates: List<String>, input: BuildInput): List<Day> {
        val all = resolveEnds(input)
        return dates.map { buildOne(it, all, input) }
    }

    private fun buildOne(date: String, all: List<DayEntry>, input: BuildInput): Day {
        val entries = all.filter { it.date == date }
        val rolled = LinkedHashMap<String, Int>()
        val names = LinkedHashMap<String, String>()
        var total = 0
        var good = 0
        var rated = 0
        var ratingSum = 0.0
        for (e in entries) {
            total += e.min
            val r = e.rating
            if (r != null) {
                rated += e.min
                ratingSum += r.toDouble() * e.min
                if (r >= 4) good += e.min
            }
            for (p in TimePaths.ancestors(e.shown)) {
                val k = p.lowercase()
                rolled[k] = (rolled[k] ?: 0) + e.min
                if (k !in names) names[k] = p
            }
        }
        // Covered stretches of this day, including spill-over from earlier days.
        val segs = ArrayList<Gap>()
        for (e in all) {
            val off = TimeDates.daysBetween(e.date, date) * DAY
            val s = maxOf(0, e.start - off)
            val t = minOf(DAY, e.until - off)
            if (t > s || (t == s && e.date == date)) segs += Gap(s, maxOf(s, t))
        }
        segs.sortBy { it.start }
        val gaps = ArrayList<Gap>()
        var untracked = 0
        if (segs.isNotEmpty()) {
            var cur = segs[0].end
            for (s in segs.drop(1)) {
                if (s.start > cur) {
                    gaps += Gap(cur, s.start)
                    untracked += s.start - cur
                }
                cur = maxOf(cur, s.end)
            }
            // Today: the time since the last entry ended is a gap too, while nothing runs.
            val now = input.now
            if (now != null && now.date == date && now.minute > cur) {
                gaps += Gap(cur, now.minute)
                untracked += now.minute - cur
            }
        }
        return Day(
            date, entries, total, good, rated,
            if (rated > 0) round1(ratingSum / rated) else null,
            untracked, gaps, rolled, names,
            input.bad[date] ?: 0,
            all.filter { it.date < date && it.until - TimeDates.daysBetween(it.date, date) * DAY > 0 },
        )
    }

    /** Sums days into one set of rolled-up totals. */
    fun sumDays(days: List<Day>): Summed {
        val rolled = LinkedHashMap<String, Int>()
        val names = LinkedHashMap<String, String>()
        val ratings = LinkedHashMap<String, RatingSum>()
        var total = 0
        var good = 0
        var rated = 0
        var sum = 0.0
        var untracked = 0
        for (d in days) {
            total += d.total
            good += d.good
            untracked += d.untracked
            for ((k, v) in d.rolled) rolled[k] = (rolled[k] ?: 0) + v
            for ((k, v) in d.names) if (k !in names) names[k] = v
            for (e in d.entries) {
                val r = e.rating ?: continue
                rated += e.min
                sum += r.toDouble() * e.min
                for (p in TimePaths.ancestors(e.shown)) {
                    val k = p.lowercase()
                    val x = ratings.getOrPut(k) { RatingSum(0.0, 0) }
                    x.sum += r.toDouble() * e.min
                    x.min += e.min
                }
            }
        }
        return Summed(total, good, rated, if (rated > 0) round1(sum / rated) else null, untracked, rolled, names, ratings)
    }

    // ---------------------------------------------------------------- Front matter values

    val FIXED_KEYS = listOf("total", "untracked", "good", "rating", "summary")

    /** The key for a path ("time-school-math"); a path whose name is a fixed key gets "-path" added. */
    fun pathKey(path: String, prefix: String): String {
        val s = TimePaths.slug(path)
        return prefix + if (s in FIXED_KEYS) "$s-path" else s
    }

    /** Front matter values for a day: key → number (Int or Double), or null for a key that should be removed. */
    fun keyValues(day: Day, o: KeyOptions): LinkedHashMap<String, Number?> {
        val out = LinkedHashMap<String, Number?>()
        fun r(n: Int) = TimeDates.roundTo(n, o.rounding)
        if (KeyName.Total in o.keys) out[o.prefix + "total"] = r(day.total)
        if (KeyName.Untracked in o.keys) out[o.prefix + "untracked"] = r(day.untracked)
        if (KeyName.Good in o.keys) out[o.prefix + "good"] = r(day.good)
        if (KeyName.Rating in o.keys) out[o.prefix + "rating"] = day.rating
        if (KeyName.Paths in o.keys) {
            for ((k, v) in day.rolled) {
                val name = day.names[k] ?: k
                if (name.split("/").size > o.depth) continue
                val key = pathKey(TimePaths.atDepth(name, o.depth), o.prefix)
                if (v > 0) out[key] = r(v)
            }
        }
        return out
    }

    /** Path keys we may remove from a note: ones for paths we know of that now have no minutes. */
    fun staleKeys(present: List<String>, fresh: Map<String, Number?>, known: List<String>, o: KeyOptions): List<String> {
        val ours = HashSet<String>()
        for (p in known) for (a in TimePaths.ancestors(p)) ours += pathKey(a, o.prefix)
        return present.filter { it in ours && it !in fresh }
    }
}
