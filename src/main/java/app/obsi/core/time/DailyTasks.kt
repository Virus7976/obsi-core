package app.obsi.core.time

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * How often a daily task comes due, in the words of the Obsidian Tasks plugin's `🔁` field. Only the subset a
 * daily list needs is read: `every day`, `every N days`, `every weekday`, `every week on Monday, Wednesday`.
 * Anything else is kept as written ([Other]) and is never due, so a rule we cannot read never nags.
 */
sealed class Repeat {
    /** Every [n] days counted from the task's start date (`➕`); n = 1 is every day. */
    data class Days(val n: Int) : Repeat()

    /** On these weekdays. Monday to Friday reads and writes as "every weekday". */
    data class Weekdays(val days: Set<DayOfWeek>) : Repeat()

    /** A rule we cannot read, kept as written. Never due. */
    data class Other(val raw: String) : Repeat()

    /** The rule as the Tasks plugin writes it. */
    val text: String
        get() = when (this) {
            is Days -> if (n <= 1) "every day" else "every $n days"
            is Weekdays -> if (days == WEEKDAYS) "every weekday" else "every week on " + days.sorted().joinToString(", ") { DailyTasks.dayName(it) }
            is Other -> raw
        }

    companion object {
        val EVERY_DAY = Days(1)
        val WEEKDAYS: Set<DayOfWeek> = setOf(DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY, DayOfWeek.FRIDAY)
    }
}

/**
 * The bottom of the pyramid: a small thing to get done on the days it is due (make bed, 20 minutes of reading).
 * Done or not done; it never writes time. With [minutes] it ticks itself once that much time is tracked on [path].
 */
data class DailyTask(
    val name: String,
    /** Optional path it belongs to ("School/Math"), "" for none. */
    val path: String = "",
    val repeat: Repeat = Repeat.EVERY_DAY,
    /** `⏱ 20m`: ticks itself after this many minutes tracked on [path] that day; 0 = tick by hand only. */
    val minutes: Int = 0,
    /** `⏸`: kept but never due. */
    val paused: Boolean = false,
    /** `(was Old name)`: earlier names, so instances in older notes still count. */
    val was: List<String> = emptyList(),
    /** `➕ YYYY-MM-DD`: not due before it; the day "every N days" counts from. */
    val start: LocalDate? = null,
    /** Tasks fields we do not use (`📅 …`, `⏫`, `[priority:: high]`, `^id`), kept as written, in order. */
    val extra: List<String> = emptyList(),
)

/**
 * Field patterns shared by the daily task definitions, the daily note block and aim steps. The Tasks plugin's emoji
 * signifiers and Dataview `[key:: value]` / `(key:: value)` fields, read anywhere in a line.
 */
internal object TaskText {
    private const val SIG = "📅|⏳|🛫|➕|✅|❌|🏁|🆔|⛔|🔺|⏫|🔼|🔽|⏬|⏱|⏸|🔁"

    /** A Tasks list item: 1 prefix up to "[", 2 the box character, 3 "]" and the spaces after it, 4 the rest. */
    val LINE = Regex("""^([ \t>]*(?:[-*+]|\d+[.)])[ \t]+\[)([^\]])(\][ \t]+)(.*)$""")
    val BULLET = Regex("""^([ \t]*[-*+][ \t]+)(.*)$""")
    val BOX = Regex("""^\[[^\]]\][ \t]+""")

    val DV = Regex("""[ \t]*([\[(])[ \t]*(\w[\w -]*?)[ \t]*::[ \t]*([^\])]*?)[ \t]*[\])]""")
    val REPEAT = Regex("""[ \t]*🔁\uFE0F?[ \t]*((?:(?!$SIG|\*\*|\([ \t]*was[ \t]|\[[^\]]*::|\([^)]*::|[ \t]#|[ \t]+\^[A-Za-z0-9-]+[ \t]*$).)*)""", RegexOption.IGNORE_CASE)
    val PATH = Regex("""[ \t]*\*\*([^*]+?)\*\*""")
    val WAS = Regex("""[ \t]*\([ \t]*was[ \t]+([^)]*?)[ \t]*\)""", RegexOption.IGNORE_CASE)
    val MINUTES = Regex("""[ \t]*⏱\uFE0F?[ \t]*(?:(\d+)[ \t]*h(?:ours?|rs?)?(?!\w))?[ \t]*(?:(\d+)[ \t]*(?:(?:m|mins?|minutes?)(?!\w))?)?""")
    val PAUSED = Regex("""[ \t]*⏸\uFE0F?""")
    val START = Regex("""[ \t]*➕\uFE0F?[ \t]*(\d{4}-\d{2}-\d{2})""")
    val DATE_FIELD = Regex("""[ \t]*(?:📅|⏳|🛫|➕|✅|❌)\uFE0F?[ \t]*\d{4}-\d{2}-\d{2}""")
    val OTHER_FIELD = Regex("""[ \t]*(?:(?:🔺|⏫|🔼|🔽|⏬)\uFE0F?|🆔\uFE0F?[ \t]*[\w-]+|⛔\uFE0F?[ \t]*[\w-]+(?:[ \t]*,[ \t]*[\w-]+)*|🏁\uFE0F?[ \t]*\w+)""")
    val BLOCK_ID = Regex("""[ \t]+\^[A-Za-z0-9-]+[ \t]*$""")
    val TAG = Regex("""(^|[ \t])#[^\s#]+""")
    val SPACES = Regex("""\s+""")

    /** A done or skipped date in either format: `✅ d`, `❌ d`, `[completion:: d]`, `[cancelled:: d]`. */
    val STATE = Regex("""[ \t]*(?:(?:✅|❌)\uFE0F?[ \t]*\d{4}-\d{2}-\d{2}|[\[(][ \t]*(?:completion|cancelled)[ \t]*::[^\])]*[\])])""", RegexOption.IGNORE_CASE)
    val DONE_DATE = Regex("""(?:✅\uFE0F?[ \t]*|[\[(][ \t]*completion[ \t]*::[ \t]*)(\d{4}-\d{2}-\d{2})""", RegexOption.IGNORE_CASE)
    val SKIP_DATE = Regex("""(?:❌\uFE0F?[ \t]*|[\[(][ \t]*cancelled[ \t]*::[ \t]*)(\d{4}-\d{2}-\d{2})""", RegexOption.IGNORE_CASE)

    /** A name compared without case, tags or extra spaces. */
    fun key(s: String): String = s.replace(TAG, " ").replace(SPACES, " ").jsTrim().lowercase()

    /** The Tasks global filter as a whole word ("#task" does not match "#tasks"). */
    fun filterRegex(filter: String): Regex? =
        filter.jsTrim().takeIf { it.isNotEmpty() }?.let { Regex("""(^|[ \t])""" + Regex.escape(it) + """(?=[ \t]|$)""") }

    /**
     * A task line's description with every field taken out (dates, priority, recurrence, Dataview fields,
     * `**Path**`, `^id`, the global filter), as a [key]. What a line is matched to a daily task by.
     */
    fun bareKey(desc: String, filter: String = ""): String {
        var s = desc
        filterRegex(filter)?.let { s = s.replace(it, " ") }
        for (r in listOf(DV, REPEAT, DATE_FIELD, OTHER_FIELD, MINUTES, PAUSED, PATH, BLOCK_ID)) s = r.replace(s, " ")
        return key(s)
    }

    /** A date in a field, or null. */
    fun dateIn(r: Regex, s: String): LocalDate? = r.find(s)?.groupValues?.get(1)?.let { TimeDates.parseYmd(it) }

    /** Code fence lines and the lines inside them. */
    fun codeMask(l: Lines): BooleanArray {
        val out = BooleanArray(l.length)
        var fence: String? = null
        for (i in 0 until l.length) {
            val t = l[i].jsTrim()
            if (fence == null) {
                if (t.startsWith("```") || t.startsWith("~~~")) { fence = t.take(3); out[i] = true }
            } else {
                out[i] = true
                if (t.startsWith(fence)) fence = null
            }
        }
        return out
    }
}

/**
 * Daily task definitions, kept in the shared settings note (Obsi/ObsiTime/ObsiTime.md) so ObsiTime and Hours read
 * the same list. One plain bullet per task, in the Obsidian Tasks plugin's own words so the line reads naturally in
 * Obsidian:
 *
 *   ## Daily tasks
 *   - Make bed
 *   - Read **School/English** 🔁 every weekday ⏱ 20m
 *   - Gym 🔁 every week on Monday, Wednesday, Friday
 *   - Water plants 🔁 every 3 days ➕ 2026-12-01
 *   - Journal ⏸ (was Diary)
 *
 * No checkbox, so the Tasks plugin does not list the definitions as tasks. Dataview fields work too:
 * `[repeat:: every weekday]`, `[path:: School]`, `[created:: 2026-12-01]`. No rule means every day.
 *
 * The section ends at the first line that is not a bullet or blank, so a table, a heading or the user's own text
 * after it is never taken in or rewritten. Lines are edited one at a time; an unchanged task keeps its exact line.
 */
object DailyTasks {
    const val HEADING = "## Daily tasks"
    private val SECTION = Regex("""^##[ \t]+daily tasks[ \t]*$""", RegexOption.IGNORE_CASE)
    private val EVERY_N = Regex("""^every (\d+) days?$""")
    private val WEEK_ON = Regex("""^every (?:1 )?weeks? on (.+)$""")
    private val DAY_SPLIT = Regex("""[\s,;/]+|\band\b""")
    private val DAY_NAMES = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    private val ANCHOR: LocalDate = LocalDate.of(1970, 1, 1)
    private val TRUE = Regex("^(true|yes|on|x)$", RegexOption.IGNORE_CASE)

    fun dayName(d: DayOfWeek): String = DAY_NAMES[d.value - 1].replaceFirstChar { it.uppercase() }

    /** A day word ("Mon", "tues", "Thursday", any case) or null. Two letters at least. */
    fun parseDay(w: String): DayOfWeek? {
        val k = w.jsTrim().lowercase()
        if (k.length < 2) return null
        val i = DAY_NAMES.indexOfFirst { it.startsWith(k) }
        return if (i >= 0 && DAY_NAMES.count { it.startsWith(k) } == 1) DayOfWeek.of(i + 1) else null
    }

    /** A Tasks recurrence rule (case and spaces ignored; "when done" read as a fixed rule). */
    fun parseRepeat(raw: String): Repeat {
        val t = raw.replace(TaskText.SPACES, " ").jsTrim().lowercase().removeSuffix(" when done").jsTrim()
        if (t.isEmpty() || t == "every day" || t == "daily") return Repeat.EVERY_DAY
        if (t == "every weekday") return Repeat.Weekdays(Repeat.WEEKDAYS)
        EVERY_N.matchEntire(t)?.let { m -> m.groupValues[1].toIntOrNull()?.takeIf { it >= 1 }?.let { return Repeat.Days(it) } }
        WEEK_ON.matchEntire(t)?.let { m ->
            val words = m.groupValues[1].split(DAY_SPLIT).filter { it.isNotBlank() }
            val days = words.map { parseDay(it) }
            if (days.isNotEmpty() && days.all { it != null }) return Repeat.Weekdays(days.filterNotNull().toSortedSet())
        }
        return Repeat.Other(raw.replace(TaskText.SPACES, " ").jsTrim())
    }

    /** A task name compared without case, tags or extra spaces. */
    fun key(name: String): String = TaskText.key(name)

    // ------------------------------------------------------------ One line

    private fun takeAll(s: String, r: Regex, each: (MatchResult) -> Unit): String {
        r.findAll(s).forEach(each)
        return r.replace(s, " ")
    }

    /** One definition line ("- Read **School** 🔁 every weekday"), or null when it is not a bullet or has no name. */
    fun parseLine(line: String): DailyTask? {
        val b = TaskText.BULLET.matchEntire(line) ?: return null
        var s = b.groupValues[2].replaceFirst(TaskText.BOX, "")
        var path = ""
        var rule: String? = null
        var minutes = 0
        var paused = false
        var start: LocalDate? = null
        val was = ArrayList<String>()
        val extra = ArrayList<String>()
        s = takeAll(s, TaskText.WAS) { m -> m.groupValues[1].jsTrim().takeIf { it.isNotEmpty() }?.let { was += it } }
        s = takeAll(s, TaskText.DV) { m ->
            val v = m.groupValues[3].jsTrim()
            when (m.groupValues[2].jsTrim().lowercase()) {
                "repeat", "recurrence" -> { rule = v }
                "path" -> { path = TimePaths.cleanPath(v) }
                "created", "start" -> { start = TimeDates.parseYmd(v) ?: start }
                "paused" -> { paused = paused || TRUE.matches(v) }
                else -> { extra += m.value.jsTrim() }
            }
            Unit
        }
        s = takeAll(s, TaskText.REPEAT) { m -> rule = m.groupValues[1].jsTrim() }
        s = takeAll(s, TaskText.PATH) { m -> if (path.isEmpty()) path = TimePaths.cleanPath(m.groupValues[1]) }
        s = takeAll(s, TaskText.MINUTES) { m ->
            val h = m.groups[1]?.value?.toIntOrNull() ?: 0
            val mm = m.groups[2]?.value?.toIntOrNull() ?: 0
            if (h * 60 + mm > 0) minutes = h * 60 + mm
        }
        s = takeAll(s, TaskText.PAUSED) { paused = true }
        s = takeAll(s, TaskText.START) { m -> start = TimeDates.parseYmd(m.groupValues[1]) ?: start }
        s = takeAll(s, TaskText.DATE_FIELD) { m -> extra += m.value.jsTrim() }
        s = takeAll(s, TaskText.OTHER_FIELD) { m -> extra += m.value.jsTrim() }
        s = takeAll(s, TaskText.BLOCK_ID) { m -> extra += m.value.jsTrim() }
        val name = s.replace(TaskText.SPACES, " ").jsTrim()
        if (name.isEmpty()) return null
        return DailyTask(name, path, rule?.let { parseRepeat(it) } ?: Repeat.EVERY_DAY, minutes, paused, was, start, extra)
    }

    /** "20m", "1h", "1h 30m". */
    fun formatMinutes(m: Int): String = when {
        m % 60 == 0 -> "${m / 60}h"
        m > 60 -> "${m / 60}h ${m % 60}m"
        else -> "${m}m"
    }

    /** A task's line, without the "- " in front. Every day is written with no rule, like a plain bullet. */
    fun formatBody(t: DailyTask): String {
        val sb = StringBuilder(t.name.replace(TaskText.SPACES, " ").jsTrim())
        if (t.path.isNotEmpty()) sb.append(" **").append(TimePaths.cleanPath(t.path)).append("**")
        if (t.repeat != Repeat.EVERY_DAY) sb.append(" 🔁 ").append(t.repeat.text)
        t.start?.let { sb.append(" ➕ ").append(TimeDates.ymd(it)) }
        if (t.minutes > 0) sb.append(" ⏱ ").append(formatMinutes(t.minutes))
        if (t.paused) sb.append(" ⏸")
        for (w in t.was) sb.append(" (was ").append(w).append(")")
        for (e in t.extra) sb.append(" ").append(e)
        return sb.toString()
    }

    fun formatLine(t: DailyTask): String = "- " + formatBody(t)

    // ------------------------------------------------------------ Due

    /**
     * True when [task] is due on [date]. [date] is the day as the user sees it: with a `day-starts` setting, pass the
     * logical date (TimeSettings.logicalDate), never a wall-clock date. Paused tasks, days off and days before the
     * task's start are never due; missed days never carry over.
     */
    fun isDue(task: DailyTask, date: LocalDate, isDayOff: (LocalDate) -> Boolean = { false }): Boolean {
        if (task.paused || isDayOff(date)) return false
        val s = task.start
        if (s != null && date.isBefore(s)) return false
        return when (val r = task.repeat) {
            is Repeat.Days -> r.n <= 1 || Math.floorMod(ChronoUnit.DAYS.between(s ?: ANCHOR, date), r.n.toLong()) == 0L
            is Repeat.Weekdays -> date.dayOfWeek in r.days
            is Repeat.Other -> false
        }
    }

    /**
     * [isDue] with the settings' days off. Reads single dates in `days-off`; once TimeSettings.isDayOff (ranges)
     * is on main, pass `settings::isDayOff` to the other overload instead.
     */
    fun isDue(task: DailyTask, date: LocalDate, settings: TimeSettings): Boolean =
        isDue(task, date) { d -> TimeDates.ymd(d) in settings.daysOff.map { it.jsTrim() } }

    /** The tasks due on [date], in list order. */
    fun dueOn(tasks: List<DailyTask>, date: LocalDate, isDayOff: (LocalDate) -> Boolean = { false }): List<DailyTask> =
        tasks.filter { isDue(it, date, isDayOff) }

    /** The task called [name] now or before (its `was` names). */
    fun find(tasks: List<DailyTask>, name: String): DailyTask? {
        val k = key(name)
        if (k.isEmpty()) return null
        return tasks.firstOrNull { key(it.name) == k } ?: tasks.firstOrNull { t -> t.was.any { key(it) == k } }
    }

    /** [task] renamed, with its old name kept in `was` so older notes still count. */
    fun rename(task: DailyTask, newName: String): DailyTask {
        val n = newName.replace(TaskText.SPACES, " ").jsTrim()
        if (key(n) == key(task.name)) return task.copy(name = n)
        val was = (task.was + task.name).filter { key(it) != key(n) }.distinctBy { key(it) }
        return task.copy(name = n, was = was)
    }

    // ------------------------------------------------------------ The section

    /** The section's lines [heading, last task line], or null when the note has none. */
    fun region(l: Lines): IntArray? {
        val h = (0 until l.length).firstOrNull { SECTION.matches(l[it].jsTrim()) } ?: return null
        var last = h
        var i = h + 1
        while (i < l.length) {
            val t = l[i]
            if (t.isBlank()) { i++; continue }
            if (!TaskText.BULLET.matches(t)) break
            last = i
            i++
        }
        return intArrayOf(h, last)
    }

    /** The tasks in a settings note, in order; a second task with the same name is ignored. */
    fun parse(text: String): List<DailyTask> = parse(Lines(text))

    fun parse(l: Lines): List<DailyTask> {
        val r = region(l) ?: return emptyList()
        val out = ArrayList<DailyTask>()
        val seen = HashSet<String>()
        for (i in r[0] + 1..r[1]) {
            val t = parseLine(l[i]) ?: continue
            if (seen.add(key(t.name))) out += t
        }
        return out
    }

    private fun lineOf(l: Lines, r: IntArray, name: String): Int {
        val k = key(name)
        for (i in r[0] + 1..r[1]) if (parseLine(l[i])?.let { key(it.name) } == k) return i
        return -1
    }

    /** The same line with a new body, keeping its indent and bullet. */
    private fun rewrite(line: String, t: DailyTask): String {
        val prefix = TaskText.BULLET.matchEntire(line)?.groupValues?.get(1) ?: "- "
        return prefix + formatBody(t)
    }

    /** Adds the section at the end of the note, after a blank line. Returns its heading line. */
    private fun addSection(l: Lines): Int {
        var n = l.length
        while (n > 0 && l[n - 1].isBlank()) n--
        val add = ArrayList<String>()
        if (n > 0) add += ""
        add += HEADING
        l.insert(n, add)
        return n + add.size - 1
    }

    /**
     * Sets one task by line: the line of the task named [oldName] is rewritten (kept as is when it already reads
     * as [task]), else the task is added after the last one. The section is added at the end when missing.
     */
    fun setTask(text: String, task: DailyTask, oldName: String = task.name): String {
        val l = Lines(text)
        var r = region(l)
        if (r == null) {
            addSection(l)
            r = region(l)!!
        }
        var i = lineOf(l, r, oldName)
        if (i < 0 && key(oldName) != key(task.name)) i = lineOf(l, r, task.name)
        if (i >= 0) {
            if (parseLine(l[i]) == task) return text
            l[i] = rewrite(l[i], task)
        } else l.insert(r[1] + 1, formatLine(task))
        return l.toString()
    }

    /** Takes a task's line out. The same text when there is no such task. */
    fun removeTask(text: String, name: String): String {
        val l = Lines(text)
        val r = region(l) ?: return text
        val i = lineOf(l, r, name)
        if (i < 0) return text
        l.remove(i)
        return l.toString()
    }

    /**
     * The whole list set to [tasks], in that order (for a reorder). Tasks that read the same keep their exact line;
     * the heading stays where it is. The same text when nothing changed.
     */
    fun write(text: String, tasks: List<DailyTask>): String {
        val want = tasks.distinctBy { key(it.name) }
        val l = Lines(text)
        if (parse(l) == want) return text
        var r = region(l)
        if (r == null) {
            if (want.isEmpty()) return text
            addSection(l)
            r = region(l)!!
        }
        val old = (r[0] + 1..r[1]).map { l[it] }.filter { parseLine(it) != null }
        val body = want.map { t -> old.firstOrNull { parseLine(it) == t } ?: formatLine(t) }
        if (r[1] > r[0]) l.remove(r[0] + 1, r[1] - r[0])
        l.insert(r[0] + 1, body)
        return l.toString()
    }
}
