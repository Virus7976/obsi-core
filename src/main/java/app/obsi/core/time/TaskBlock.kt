package app.obsi.core.time

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * How the vault writes tasks, from the Tasks plugin's settings (`.obsidian/plugins/obsidian-tasks-plugin/data.json`,
 * which the app reads itself). [dataview]: dates as `[completion:: 2026-12-31]` instead of `✅ 2026-12-31`.
 * [globalFilter]: only lines holding it are tasks (often "#task"); our lines carry it at the front.
 */
data class TaskFormat(val dataview: Boolean = false, val globalFilter: String = "") {
    companion object {
        val EMOJI = TaskFormat()

        /** From the Tasks plugin's data.json text; the emoji format with no filter when it is missing or unreadable. */
        fun fromTasksPlugin(json: String?): TaskFormat {
            if (json.isNullOrBlank()) return EMOJI
            val o = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull() ?: return EMOJI
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            return TaskFormat(dataview = s("taskFormat").equals("dataview", ignoreCase = true), globalFilter = s("globalFilter").jsTrim())
        }
    }
}

enum class TaskState { Open, Done, Skipped }

enum class TaskOp { Tick, Untick, Skip }

/** A daily task's state in a note: where its line is, and the date on its ✅ or ❌ when it has one. */
data class TaskMark(val name: String, val state: TaskState, val date: LocalDate?, val line: Int, val inBlock: Boolean)

/**
 * A day's daily tasks in its daily note, between markers, as Tasks plugin lines:
 *
 *   %% obsi-tasks %%
 *   - [x] Make bed ⏳ 2026-12-31 ✅ 2026-12-31
 *   - [ ] Read **School/English** ⏳ 2026-12-31
 *   - [-] Gym ⏳ 2026-12-31 ❌ 2026-12-31
 *   %% /obsi-tasks %%
 *
 * No `🔁` on them, so ticking one in Obsidian never makes the Tasks plugin add a next copy. A tick, untick or skip
 * changes one line only: the box, and a ✅ or ❌ date put before a trailing `^blockid`; every other field the user
 * typed (📅, ⏫, #tags, [field:: value]) stays. A matching task line the user wrote elsewhere in the note is ticked
 * where it is instead. Plain `[x]` with no date and Dataview `[completion:: …]` read as done.
 *
 * The block is written only when the note is being written anyway or on the first tick ([needsWrite]): never a
 * new note just to list tasks. Missed tasks never carry over to the next day.
 */
object TaskBlock {
    const val OPEN = "%% obsi-tasks %%"
    const val CLOSE = "%% /obsi-tasks %%"
    private val OPEN_RE = Regex("""^[ \t]*%%[ \t]*obsi-tasks[ \t]*%%[ \t]*$""")
    private val CLOSE_RE = Regex("""^[ \t]*%%[ \t]*/obsi-tasks[ \t]*%%[ \t]*$""")
    private val PLAN_CLOSE = Regex("""^[ \t]*%%[ \t]*/hours-plan[ \t]*%%[ \t]*$""")
    private val TASK_HEADING = Regex("""^#{1,6}[ \t]+(tasks|daily tasks|today's tasks)[ \t]*$""", RegexOption.IGNORE_CASE)

    /**
     * True when tasks should be written into the day's note now: the note is being written anyway (time, plan,
     * review), or the user just ticked, skipped or unticked one. Never create a note only to list tasks.
     */
    fun needsWrite(writingNoteAnyway: Boolean, userChangedATask: Boolean): Boolean = writingNoteAnyway || userChangedATask

    /** The marker lines [open, close], or null when the note has no complete block. */
    fun region(l: Lines): IntArray? {
        val code = TaskText.codeMask(l)
        for (i in 0 until l.length) {
            if (code[i] || !OPEN_RE.matches(l[i])) continue
            for (j in i + 1 until l.length) if (!code[j] && CLOSE_RE.matches(l[j])) return intArrayOf(i, j)
            return null
        }
        return null
    }

    // ------------------------------------------------------------ One line

    private fun boxState(c: Char): TaskState = when (c) {
        'x', 'X' -> TaskState.Done
        '-' -> TaskState.Skipped
        else -> TaskState.Open
    }

    /** The state of a task line, or null when the line is not a task. */
    fun stateOf(line: String): TaskState? = TaskText.LINE.matchEntire(line)?.let { m ->
        val s = boxState(m.groupValues[2][0])
        // A [completion:: date] on an open box still reads as done (Dataview's own way of marking it).
        if (s == TaskState.Open && TaskText.DONE_DATE.containsMatchIn(m.groupValues[4])) TaskState.Done else s
    }

    /** The date on a line's ✅/[completion::] (done) or ❌/[cancelled::] (skipped). */
    fun dateOf(line: String, state: TaskState): LocalDate? = when (state) {
        TaskState.Done -> TaskText.dateIn(TaskText.DONE_DATE, line)
        TaskState.Skipped -> TaskText.dateIn(TaskText.SKIP_DATE, line)
        TaskState.Open -> null
    }

    /** The name key a task line matches daily tasks by, or null when it is not a task line. */
    fun keyOf(line: String, fmt: TaskFormat = TaskFormat.EMOJI): String? =
        TaskText.LINE.matchEntire(line)?.let { TaskText.bareKey(it.groupValues[4], fmt.globalFilter) }

    private fun stateToken(op: TaskOp, date: LocalDate, fmt: TaskFormat): String? {
        val d = TimeDates.ymd(date)
        return when (op) {
            TaskOp.Tick -> if (fmt.dataview) "[completion:: $d]" else "✅ $d"
            TaskOp.Skip -> if (fmt.dataview) "[cancelled:: $d]" else "❌ $d"
            TaskOp.Untick -> null
        }
    }

    /** [desc] with [token] added at the end, before a trailing `^blockid` and trailing spaces. */
    private fun addToken(desc: String, token: String): String {
        val trail = desc.takeLastWhile { it == ' ' || it == '\t' }
        val core = desc.substring(0, desc.length - trail.length)
        val b = Regex("""[ \t]+\^[A-Za-z0-9-]+$""").find(core)
        return if (b != null) core.substring(0, b.range.first) + " " + token + b.value + trail
        else "$core $token$trail"
    }

    /**
     * One task line ticked, unticked or skipped: the box and the ✅/❌ date only (or their Dataview fields). A line
     * already in that state comes back unchanged, so its own date stays. A line that is not a task is unchanged.
     */
    fun editLine(line: String, op: TaskOp, date: LocalDate, fmt: TaskFormat = TaskFormat.EMOJI): String {
        val m = TaskText.LINE.matchEntire(line) ?: return line
        val now = stateOf(line)
        val desc = m.groupValues[4]
        when (op) {
            TaskOp.Tick -> if (now == TaskState.Done) return line
            TaskOp.Skip -> if (now == TaskState.Skipped) return line
            TaskOp.Untick -> if (now == TaskState.Open && !TaskText.STATE.containsMatchIn(desc)) return line
        }
        var d = TaskText.STATE.replace(desc, "")
        stateToken(op, date, fmt)?.let { d = addToken(d, it) }
        val box = when (op) {
            TaskOp.Tick -> 'x'
            TaskOp.Skip -> '-'
            TaskOp.Untick -> ' '
        }
        return m.groupValues[1] + box + m.groupValues[3] + d
    }

    /** A new line for [task] on [date] in [state]. */
    fun formatLine(task: DailyTask, state: TaskState, date: LocalDate, fmt: TaskFormat = TaskFormat.EMOJI): String {
        val d = TimeDates.ymd(date)
        val sb = StringBuilder("- [ ] ")
        val f = fmt.globalFilter.jsTrim()
        if (f.isNotEmpty() && TaskText.filterRegex(f)?.containsMatchIn(task.name) != true) sb.append(f).append(' ')
        sb.append(task.name.replace(TaskText.SPACES, " ").jsTrim())
        if (task.path.isNotEmpty()) sb.append(" **").append(TimePaths.cleanPath(task.path)).append("**")
        sb.append(if (fmt.dataview) " [scheduled:: $d]" else " ⏳ $d")
        val line = sb.toString()
        return when (state) {
            TaskState.Open -> line
            TaskState.Done -> editLine(line, TaskOp.Tick, date, fmt)
            TaskState.Skipped -> editLine(line, TaskOp.Skip, date, fmt)
        }
    }

    // ------------------------------------------------------------ The note

    private class Hit(val line: Int, val inBlock: Boolean, val task: DailyTask)

    /**
     * Every task line in the note matched to a daily task (by name or a `was` name). Lines in the block always
     * count; a line elsewhere counts only when it holds the global filter (when there is one), as in the Tasks
     * plugin. Code blocks are skipped.
     */
    private fun hits(l: Lines, tasks: List<DailyTask>, fmt: TaskFormat): List<Hit> {
        val byKey = HashMap<String, DailyTask>()
        for (t in tasks) byKey.putIfAbsent(DailyTasks.key(t.name), t)
        for (t in tasks) for (w in t.was) byKey.putIfAbsent(DailyTasks.key(w), t)
        val r = region(l)
        val code = TaskText.codeMask(l)
        val filter = TaskText.filterRegex(fmt.globalFilter)
        val out = ArrayList<Hit>()
        for (i in 0 until l.length) {
            if (code[i]) continue
            val m = TaskText.LINE.matchEntire(l[i]) ?: continue
            val inBlock = r != null && i > r[0] && i < r[1]
            if (!inBlock && filter != null && !filter.containsMatchIn(m.groupValues[4])) continue
            val t = byKey[TaskText.bareKey(m.groupValues[4], fmt.globalFilter)] ?: continue
            out += Hit(i, inBlock, t)
        }
        return out
    }

    private fun rank(s: TaskState) = when (s) {
        TaskState.Done -> 2
        TaskState.Skipped -> 1
        TaskState.Open -> 0
    }

    /**
     * Each listed task's state in the note, keyed by [DailyTasks.key] of its current name. Done wins over skipped,
     * skipped over open, when a task has more than one line. Tasks with no line are left out (not done).
     */
    fun read(text: String, tasks: List<DailyTask>, fmt: TaskFormat = TaskFormat.EMOJI): Map<String, TaskMark> {
        val l = Lines(text)
        val out = LinkedHashMap<String, TaskMark>()
        for (h in hits(l, tasks, fmt)) {
            val s = stateOf(l[h.line]) ?: continue
            val k = DailyTasks.key(h.task.name)
            val mark = TaskMark(h.task.name, s, dateOf(l[h.line], s), h.line, h.inBlock)
            val had = out[k]
            if (had == null || rank(s) > rank(had.state) || (rank(s) == rank(had.state) && h.inBlock && !had.inBlock)) out[k] = mark
        }
        return out
    }

    /** Where a new block goes: after the plan, else under a Tasks heading, else at the end (after front matter). */
    private fun insertBlock(l: Lines, body: List<String>) {
        val block = listOf(OPEN) + body + CLOSE
        val code = TaskText.codeMask(l)
        val plan = (0 until l.length).firstOrNull { !code[it] && PLAN_CLOSE.matches(l[it]) }
        if (plan != null) {
            l.insert(plan + 1, block)
            return
        }
        val h = (0 until l.length).firstOrNull { !code[it] && TASK_HEADING.matches(l[it].jsTrim()) }
        if (h != null) {
            l.insert(h + 1, block)
            return
        }
        val fm = TimeFrontmatter.fmRange(l)
        var at = l.length
        while (at > 0 && l[at - 1].isBlank()) at--
        if (fm != null && at <= fm[1] + 1) {
            l.insert(fm[1] + 1, block)
            return
        }
        l.insert(at, if (at > 0) listOf("") + block else block)
    }

    /**
     * The note with a line for every task in [due] that has none yet (open, in the block; the block is added when
     * missing). Lines already there are never changed or removed. The same text when nothing is missing. Call it
     * only when [needsWrite] says so.
     */
    fun ensure(text: String, due: List<DailyTask>, date: LocalDate, fmt: TaskFormat = TaskFormat.EMOJI): String {
        if (due.isEmpty()) return text
        val l = Lines(text)
        val have = hits(l, due, fmt).map { DailyTasks.key(it.task.name) }.toSet()
        val missing = due.distinctBy { DailyTasks.key(it.name) }.filter { DailyTasks.key(it.name) !in have }
        if (missing.isEmpty()) return text
        val lines = missing.map { formatLine(it, TaskState.Open, date, fmt) }
        val r = region(l)
        if (r != null) l.insert(r[1], lines) else insertBlock(l, lines)
        return l.toString()
    }

    /**
     * Ticks, unticks or skips [task] in the day's note: its block line, else a matching line the user wrote
     * elsewhere (box and date only), else a new block line. On the first tick the block is made with the rest of
     * [due] as open lines. Untick with no line changes nothing.
     */
    fun apply(text: String, task: DailyTask, op: TaskOp, date: LocalDate, fmt: TaskFormat = TaskFormat.EMOJI, due: List<DailyTask> = listOf(task)): String {
        val l = Lines(text)
        val mine = hits(l, listOf(task), fmt)
        val hit = mine.firstOrNull { it.inBlock } ?: mine.firstOrNull()
        if (hit != null) {
            val next = editLine(l[hit.line], op, date, fmt)
            if (next == l[hit.line]) return text
            l[hit.line] = next
            return l.toString()
        }
        if (op == TaskOp.Untick) return text
        val state = if (op == TaskOp.Tick) TaskState.Done else TaskState.Skipped
        val r = region(l)
        if (r != null) {
            l.insert(r[1], formatLine(task, state, date, fmt))
            return l.toString()
        }
        val tk = DailyTasks.key(task.name)
        val others = hits(l, due, fmt).map { DailyTasks.key(it.task.name) }.toSet()
        val list = (if (due.any { DailyTasks.key(it.name) == tk }) due else due + task).distinctBy { DailyTasks.key(it.name) }
        val body = list.mapNotNull { t ->
            val k = DailyTasks.key(t.name)
            when {
                k == tk -> formatLine(task, state, date, fmt)
                k in others -> null
                else -> formatLine(t, TaskState.Open, date, fmt)
            }
        }
        insertBlock(l, body)
        return l.toString()
    }

    /** A line as the guard compares it: the box blank and the ✅/❌ dates gone. */
    private fun normalized(line: String): String {
        val m = TaskText.LINE.matchEntire(line) ?: return line
        return m.groupValues[1] + " " + m.groupValues[3] + TaskText.STATE.replace(m.groupValues[4], "").jsTrimEnd()
    }

    /**
     * True when [next] changes nothing but task lines: the obsi-tasks block (added, or its lines), and elsewhere only
     * a task line's box and its done or skipped date. The check before every task write.
     */
    fun onlyTaskLinesChanged(old: String, next: String): Boolean {
        fun strip(t: String): List<String> {
            val l = Lines(t)
            val r = region(l)
            return l.lines.filterIndexed { i, _ -> r == null || i < r[0] || i > r[1] }
                .filter { it.isNotBlank() }
                .map { normalized(it) }
        }
        return strip(old) == strip(next)
    }
}
