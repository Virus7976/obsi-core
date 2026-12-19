package app.obsi.core.time

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/** Dates as "YYYY-MM-DD" strings and times as minutes after midnight. Pure, no clock reads. (time.ts) */
object TimeDates {
    const val DAY = 1440

    private fun pad(n: Int, w: Int = 2) = n.toString().padStart(w, '0')

    /** "2026-12-19" for a date. */
    fun ymd(d: LocalDate): String = "${pad(d.year, 4)}-${pad(d.monthValue)}-${pad(d.dayOfMonth)}"
    fun ymd(d: LocalDateTime): String = ymd(d.toLocalDate())

    private val YMD = Regex("""^(\d{4})-(\d{2})-(\d{2})$""")

    /** The date for "2026-12-19", or null when the text is not a real date. */
    fun parseYmd(s: String): LocalDate? {
        val m = YMD.find(s.jsTrim()) ?: return null
        return runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()) }.getOrNull()
    }

    fun isYmd(s: String): Boolean = parseYmd(s) != null

    /** The date n days after (or before) date. */
    fun addDays(date: String, n: Int): String {
        val d = parseYmd(date) ?: return date
        return ymd(d.plusDays(n.toLong()))
    }

    /** Whole days from a to b (b - a). */
    fun daysBetween(a: String, b: String): Int {
        val x = parseYmd(a) ?: return 0
        val y = parseYmd(b) ?: return 0
        return ChronoUnit.DAYS.between(x, y).toInt()
    }

    /** Every date from a to b, both included. Empty when b is before a. */
    fun dateRange(a: String, b: String): List<String> {
        val n = daysBetween(a, b)
        return (0..n).map { addDays(a, it) }.takeIf { n >= 0 } ?: emptyList()
    }

    /** The first day of the week holding date (weeks start on weekStart: 0 Sunday, 1 Monday). */
    fun weekStartOf(date: String, weekStart: Int = 1): String {
        val d = parseYmd(date) ?: return date
        val jsDay = d.dayOfWeek.value % 7 // Sunday 0 … Saturday 6, like Date.getDay
        val back = (jsDay - weekStart + 7) % 7
        return addDays(date, -back)
    }

    fun monthStartOf(date: String): String = date.take(8) + "01"

    fun monthEndOf(date: String): String {
        val d = parseYmd(monthStartOf(date)) ?: return date
        return ymd(d.plusMonths(1).minusDays(1))
    }

    /** Minutes after midnight. */
    fun minuteOf(d: LocalDateTime): Int = d.hour * 60 + d.minute

    /** "07:05" for 425. Values past a day wrap (1500 → "01:00"). */
    fun hhmm(min: Int): String {
        val m = ((min % DAY) + DAY) % DAY
        return "${pad(m / 60)}:${pad(m % 60)}"
    }

    private val HHMM = Regex("""^(\d{1,2}):(\d{2})$""")

    /** 425 for "07:05" or "7:05". Null when not a time. */
    fun parseHhmm(s: String): Int? {
        val m = HHMM.find(s.jsTrim()) ?: return null
        val h = m.groupValues[1].toInt()
        val mi = m.groupValues[2].toInt()
        if (h > 23 || mi > 59) return null
        return h * 60 + mi
    }

    /** "2h 10m", "45m", "0m". */
    fun duration(min: Int): String {
        val m = maxOf(0, min)
        val h = m / 60
        val r = m % 60
        if (h == 0) return "${r}m"
        return if (r == 0) "${h}h" else "${h}h ${r}m"
    }

    /** "1:12:05" for a running timer, from milliseconds. */
    fun clock(ms: Long): String {
        val s = maxOf(0L, ms / 1000)
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return if (h > 0) "$h:${pad(m.toInt())}:${pad(r.toInt())}" else "$m:${pad(r.toInt())}"
    }

    /** JavaScript's Math.round: halves go up. */
    fun jsRound(x: Double): Long = Math.floor(x + 0.5).toLong()

    /** Rounds minutes to the nearest step (1, 5 or 15). */
    fun roundTo(min: Int, step: Int): Int {
        if (step <= 1) return min
        return (jsRound(min.toDouble() / step) * step).toInt()
    }
}
