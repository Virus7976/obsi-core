package app.obsi.core.phone

import java.time.Instant
import java.time.ZoneId

/**
 * What you are likeliest to want now, with no AI: counts from your own past uses, by the time of day and the
 * weekday. ObsiTime ranks its paths with it; the reading apps rank Continue (the book you read in the morning,
 * the course you study at night) and find the hour you usually review.
 *
 * Each past use votes for its key. A vote counts more when the use was near this time of day, more again on the
 * same weekday, more when it came straight after what you just did ([Use.follows]), and fades with age.
 */
object TimeOfDayRank {
    /** Minutes in a day. */
    const val DAY = 24 * 60
    /** Within an hour of now (either way, across midnight too). */
    private const val NEAR = 60
    /** Within two hours: a weaker vote. */
    private const val CLOSE = 120

    /**
     * One past use, as seen from now: [ageDays] days ago (0 = today), started at [minute] of its day, on the same
     * weekday as now or not, and whether it came straight after the thing just done.
     */
    data class Use<K>(val key: K, val ageDays: Int, val minute: Int, val sameWeekday: Boolean, val follows: Boolean = false)

    /** Minutes between two times of day, the short way round the clock. */
    fun clockDistance(a: Int, b: Int): Int {
        val d = Math.floorMod(a - b, DAY)
        return minOf(d, DAY - d)
    }

    /** One use's vote. Pure, so the weights can be tested on their own. */
    fun vote(useMinute: Int, minute: Int, sameWeekday: Boolean, ageDays: Int, follows: Boolean): Double {
        val dist = clockDistance(useMinute, minute)
        var w = 1.0
        if (dist <= NEAR) w += 4.0 else if (dist <= CLOSE) w += 1.5
        if (sameWeekday) w += if (dist <= CLOSE) 3.0 else 0.5
        if (follows) w += 4.0
        // A week old counts about half; a month old about a sixth. Habits change, so recent days lead.
        val fade = 1.0 / (1.0 + ageDays.coerceAtLeast(0) / 7.0)
        return w * fade
    }

    /**
     * The keys ranked for [minute] of today, best first, at most [limit]. Uses in the future (negative age, or
     * later today) are left out, and so is [exclude]. Ties go to the key used last; then to the first one seen.
     */
    fun <K> rank(uses: List<Use<K>>, minute: Int, limit: Int = 4, exclude: Set<K> = emptySet()): List<K> {
        class Score(val key: K, var w: Double, var last: Long)
        val score = LinkedHashMap<K, Score>()
        for (u in uses) {
            if (u.ageDays < 0 || (u.ageDays == 0 && u.minute >= minute)) continue
            if (u.key in exclude) continue
            val s = score.getOrPut(u.key) { Score(u.key, 0.0, Long.MIN_VALUE) }
            s.w += vote(u.minute, minute, u.sameWeekday, u.ageDays, u.follows)
            val at = -u.ageDays.toLong() * DAY + u.minute
            if (at > s.last) s.last = at
        }
        return score.values.sortedWith(compareByDescending<Score> { it.w }.thenByDescending { it.last }).take(limit).map { it.key }
    }

    /** A use at [atMs] seen from [nowMs], in [zone]. */
    fun <K> useAt(key: K, atMs: Long, nowMs: Long, zone: ZoneId = ZoneId.systemDefault()): Use<K> {
        val at = Instant.ofEpochMilli(atMs).atZone(zone)
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val age = (now.toLocalDate().toEpochDay() - at.toLocalDate().toEpochDay()).toInt()
        return Use(key, age, at.hour * 60 + at.minute, at.dayOfWeek == now.dayOfWeek)
    }

    /** [rank] for uses kept as (key, when in ms), at [nowMs]. */
    fun <K> rankAt(uses: List<Pair<K, Long>>, nowMs: Long, limit: Int = 4, exclude: Set<K> = emptySet(), zone: ZoneId = ZoneId.systemDefault()): List<K> {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        return rank(uses.map { useAt(it.first, it.second, nowMs, zone) }, now.hour * 60 + now.minute, limit, exclude)
    }

    /**
     * The time of day [key] is usually used, as a minute of the day rounded to the hour, or null with fewer than
     * [atLeast] uses. Each hour gets the faded votes of the uses within an hour of it; the best hour wins.
     */
    fun <K> usualMinute(uses: List<Pair<K, Long>>, key: K, nowMs: Long, atLeast: Int = 3, zone: ZoneId = ZoneId.systemDefault()): Int? {
        val mine = uses.filter { it.first == key }.map { useAt(it.first, it.second, nowMs, zone) }.filter { it.ageDays >= 0 }
        if (mine.size < atLeast) return null
        var best = -1
        var bestW = 0.0
        for (h in 0 until 24) {
            val m = h * 60
            val w = mine.sumOf { u -> if (clockDistance(u.minute, m) <= NEAR) 1.0 / (1.0 + u.ageDays / 7.0) else 0.0 }
            if (w > bestW) { bestW = w; best = m }
        }
        return best.takeIf { it >= 0 }
    }

    /** True when [minute] is within [window] minutes of [usual], either way round the clock. */
    fun near(minute: Int, usual: Int, window: Int = NEAR): Boolean = clockDistance(minute, usual) <= window
}
