package app.obsi.core.time

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.IsoFields

/**
 * Moment-style date formats ("YYYY-MM-DD", "YYYY/MM/dddd, MMMM Do", "[Week] ww") without moment, so they
 * match what Obsidian's daily notes write. (dateFormat.ts, the plugin's fallback and test reference)
 */
interface DateFormatter {
    /** The text for a date ("YYYY-MM-DD" in) in a moment format. */
    fun format(date: String, fmt: String): String
    /** The date ("YYYY-MM-DD") a text stands for in a format, or null. Strict: the whole text must match. */
    fun parse(text: String, fmt: String): String?
}

object PlainFormatter : DateFormatter {
    private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    private val DAYS = listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
    private fun pad(n: Int, w: Int = 2) = n.toString().padStart(w, '0')

    private val TOKENS = listOf("YYYY", "GGGG", "gggg", "MMMM", "MMM", "dddd", "DDDD", "ddd", "DDD", "YY", "MM", "Do", "DD", "dd", "WW", "ww", "HH", "mm", "M", "D", "d", "Q", "W", "w", "H", "m", "E", "e", "A", "a")

    private sealed class Part {
        data class Lit(val lit: String) : Part()
        data class Tok(val tok: String) : Part()
    }

    private fun tokenize(fmt: String): List<Part> {
        val out = ArrayList<Part>()
        var i = 0
        val lit = StringBuilder()
        fun flush() {
            if (lit.isNotEmpty()) out += Part.Lit(lit.toString())
            lit.setLength(0)
        }
        while (i < fmt.length) {
            if (fmt[i] == '[') {
                val j = fmt.indexOf(']', i)
                if (j > i) {
                    lit.append(fmt, i + 1, j)
                    i = j + 1
                    continue
                }
            }
            val t = TOKENS.firstOrNull { fmt.startsWith(it, i) }
            if (t != null) {
                flush()
                out += Part.Tok(t)
                i += t.length
            } else {
                lit.append(fmt[i])
                i++
            }
        }
        flush()
        return out
    }

    private fun ordinal(n: Int): String {
        val s = n % 100
        if (s in 11..13) return "${n}th"
        return n.toString() + (listOf("th", "st", "nd", "rd").getOrNull(n % 10) ?: "th")
    }

    private fun jsDay(d: LocalDate) = d.dayOfWeek.value % 7

    /** ISO week number and ISO week year. */
    private fun isoWeek(d: LocalDate): Pair<Int, Int> = d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) to d.get(IsoFields.WEEK_BASED_YEAR)

    /** Locale week (moment's "en" locale: weeks start Sunday, the week with Jan 1 is week 1). */
    private fun localeWeek(d: LocalDate): Pair<Int, Int> {
        val sat = d.plusDays((6 - jsDay(d)).toLong())
        val y = sat.year
        val jan1 = LocalDate.of(y, 1, 1)
        val firstSun = jan1.minusDays(jsDay(jan1).toLong())
        val sun = d.minusDays(jsDay(d).toLong())
        return (ChronoUnit.DAYS.between(firstSun, sun) / 7).toInt() + 1 to y
    }

    private fun fmtToken(t: String, d: LocalDate): String = when (t) {
        "YYYY" -> d.year.toString()
        "YY" -> pad(d.year % 100)
        "GGGG" -> isoWeek(d).second.toString()
        "gggg" -> localeWeek(d).second.toString()
        "Q" -> ((d.monthValue - 1) / 3 + 1).toString()
        "MMMM" -> MONTHS[d.monthValue - 1]
        "MMM" -> MONTHS[d.monthValue - 1].take(3)
        "MM" -> pad(d.monthValue)
        "M" -> d.monthValue.toString()
        "DDDD" -> pad(d.dayOfYear, 3)
        "DDD" -> d.dayOfYear.toString()
        "DD" -> pad(d.dayOfMonth)
        "Do" -> ordinal(d.dayOfMonth)
        "D" -> d.dayOfMonth.toString()
        "dddd" -> DAYS[jsDay(d)]
        "ddd" -> DAYS[jsDay(d)].take(3)
        "dd" -> DAYS[jsDay(d)].take(2)
        "d", "e" -> jsDay(d).toString()
        "E" -> (if (d.dayOfWeek == DayOfWeek.SUNDAY) 7 else jsDay(d)).toString()
        "WW" -> pad(isoWeek(d).first)
        "W" -> isoWeek(d).first.toString()
        "ww" -> pad(localeWeek(d).first)
        "w" -> localeWeek(d).first.toString()
        "HH" -> "00"
        "H", "m" -> "0"
        "mm" -> "00"
        "A" -> "AM"
        "a" -> "am"
        else -> t
    }

    private fun esc(s: String) = Regex.escape(s)

    override fun format(date: String, fmt: String): String {
        val d = TimeDates.parseYmd(date) ?: return date
        return tokenize(fmt).joinToString("") { p -> if (p is Part.Lit) p.lit else fmtToken((p as Part.Tok).tok, d) }
    }

    override fun parse(text: String, fmt: String): String? {
        val parts = tokenize(fmt)
        val groups = ArrayList<String>()
        val re = StringBuilder("^")
        for (p in parts) {
            if (p is Part.Lit) {
                if (p.lit.isNotEmpty()) re.append(esc(p.lit))
                continue
            }
            val tok = (p as Part.Tok).tok
            groups += tok
            re.append(
                when (tok) {
                    "YYYY", "GGGG", "gggg" -> "(\\d{4})"
                    "MMMM" -> "(" + MONTHS.joinToString("|") + ")"
                    "MMM" -> "(" + MONTHS.joinToString("|") { it.take(3) } + ")"
                    "dddd" -> "(" + DAYS.joinToString("|") + ")"
                    "ddd" -> "(" + DAYS.joinToString("|") { it.take(3) } + ")"
                    "dd" -> "(" + DAYS.joinToString("|") { it.take(2) } + ")"
                    "Do" -> "(\\d{1,2})(?:st|nd|rd|th)"
                    "DDDD" -> "(\\d{3})"
                    "A" -> "(AM|PM)"
                    "a" -> "(am|pm)"
                    "YY", "MM", "DD", "WW", "ww", "HH", "mm" -> "(\\d{2})"
                    else -> "(\\d{1,3})"
                },
            )
        }
        val m = Regex("$re$", RegexOption.IGNORE_CASE).find(text) ?: return null
        var y: Int? = null
        var mo: Int? = null
        var day: Int? = null
        var doy: Int? = null
        groups.forEachIndexed { i, t ->
            val v = m.groupValues[i + 1]
            when (t) {
                "YYYY" -> y = v.toInt()
                "YY" -> y = 2000 + v.toInt()
                "MM", "M" -> mo = v.toInt() - 1
                "MMMM" -> mo = MONTHS.indexOfFirst { it.lowercase() == v.lowercase() }
                "MMM" -> mo = MONTHS.indexOfFirst { it.take(3).lowercase() == v.lowercase() }
                "DD", "D", "Do" -> day = v.toInt()
                "DDDD", "DDD" -> doy = v.toInt()
            }
        }
        val yy = y ?: return null
        val out: LocalDate = when {
            mo != null && day != null -> {
                // A day or month out of range is no date (2026-02-30), as the plugin's check does.
                if (mo!! !in 0..11 || day!! < 1) return null
                val first = LocalDate.of(yy, mo!! + 1, 1)
                if (day!! > first.lengthOfMonth()) return null
                first.withDayOfMonth(day!!)
            }
            doy != null -> runCatching { LocalDate.of(yy, 1, 1).plusDays((doy!! - 1).toLong()) }.getOrNull() ?: return null
            else -> return null
        }
        val s = TimeDates.ymd(out)
        // The text must say the same date back (a wrong weekday name means no match).
        return if (format(s, fmt).lowercase() == text.lowercase()) s else null
    }
}
