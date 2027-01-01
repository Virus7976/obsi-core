package app.obsi.core.time.notify

import app.obsi.core.time.DayEntry
import app.obsi.core.time.TimeDates
import app.obsi.core.time.TimePaths
import app.obsi.core.time.TimeSettings
import app.obsi.core.time.TimeShared

/**
 * The taps on ObsiTime's notifications, widgets, tile and shortcuts, with no Android in them, so the routing
 * can be tested. Every surface sends one of these actions with string extras; [route] turns them into an [Act].
 */
object TimeActions {
    const val START = "app.obsitime.action.START"
    const val STOP = "app.obsitime.action.STOP"
    /** Start [EXTRA_PATH], or stop when that path is what runs (the 1×1 widget). */
    const val TOGGLE = "app.obsitime.action.TOGGLE"
    const val RATE = "app.obsitime.action.RATE"
    /** A typed note (RemoteInput) for an entry; the running one when no entry is named. */
    const val NOTE = "app.obsitime.action.NOTE"
    /** A path typed into Switch (RemoteInput), where the picker cannot open (a watch). */
    const val SWITCH_TYPED = "app.obsitime.action.SWITCH_TYPED"
    const val DAY_OFF = "app.obsitime.action.DAY_OFF"
    const val DISMISSED = "app.obsitime.action.DISMISSED"
    const val ALARM_NUDGE = "app.obsitime.alarm.NUDGE"
    const val ALARM_EVENING = "app.obsitime.alarm.EVENING"
    const val ALARM_MIDNIGHT = "app.obsitime.alarm.MIDNIGHT"
    /** The widget's Bad · OK · Good row has had its 2 minutes. */
    const val ALARM_WIDGET = "app.obsitime.alarm.WIDGET"

    const val EXTRA_PATH = "path"
    const val EXTRA_DATE = "date"
    const val EXTRA_ID = "id"
    const val EXTRA_RATING = "rating"
    const val EXTRA_AGO = "ago"
    /** The RemoteInput key for typed text (a note, or a path on Switch). */
    const val KEY_TEXT = "text"
    /** Where the tap came from, so a widget tap does not also open anything. */
    const val EXTRA_FROM = "from"

    /** Bad, OK and Good as written ratings (★1, ★3, ★5), the same as the plugin's faces. */
    const val BAD = 1
    const val OK = 3
    const val GOOD = 5

    /** What a tap asks for. */
    sealed class Act {
        data class Start(val path: String, val minutesAgo: Int = 0) : Act()
        object Stop : Act()
        data class Toggle(val path: String) : Act()
        data class Rate(val date: String, val id: String, val rating: Int) : Act()
        /** [date] and [id] empty = the running entry. */
        data class Note(val date: String, val id: String, val text: String) : Act()
        object DayOff : Act()
        object Dismissed : Act()
        object Nudge : Act()
        object Evening : Act()
        object Midnight : Act()
        object WidgetTimeout : Act()
    }

    /** The act for an intent's action and extras, or null when something it needs is missing. */
    fun route(action: String?, extras: Map<String, String?>, typed: String? = null): Act? {
        fun s(k: String) = extras[k]?.trim().orEmpty()
        return when (action) {
            START -> TimePaths.cleanPath(s(EXTRA_PATH)).takeIf { it.isNotEmpty() }?.let { Act.Start(it, s(EXTRA_AGO).toIntOrNull()?.coerceIn(0, 24 * 60) ?: 0) }
            SWITCH_TYPED -> TimePaths.cleanPath(typed.orEmpty()).takeIf { it.isNotEmpty() }?.let { Act.Start(it) }
            STOP -> Act.Stop
            TOGGLE -> TimePaths.cleanPath(s(EXTRA_PATH)).takeIf { it.isNotEmpty() }?.let { Act.Toggle(it) }
            RATE -> {
                val r = s(EXTRA_RATING).toIntOrNull()?.takeIf { it in 1..5 } ?: return null
                if (s(EXTRA_ID).isEmpty() || !TimeDates.isYmd(s(EXTRA_DATE))) null else Act.Rate(s(EXTRA_DATE), s(EXTRA_ID), r)
            }
            NOTE -> typed?.trim()?.takeIf { it.isNotEmpty() }?.let { Act.Note(s(EXTRA_DATE), s(EXTRA_ID), it) }
            DAY_OFF -> Act.DayOff
            DISMISSED -> Act.Dismissed
            ALARM_NUDGE -> Act.Nudge
            ALARM_EVENING -> Act.Evening
            ALARM_MIDNIGHT -> Act.Midnight
            ALARM_WIDGET -> Act.WidgetTimeout
            else -> null
        }
    }

    /** A toggle: stop when [path] (or a path under it) is what runs, else start it. */
    fun resolveToggle(path: String, running: String?): Act =
        if (running != null && TimePaths.isUnder(running, path)) Act.Stop else Act.Start(path)

    // ------------------------------------------------------------ When to ask, nudge and check

    /** Whether to ask "How was it?" after an entry of [minutes] ended, by the "when to ask" setting. */
    fun askAfterStop(minutes: Int, s: TimeSettings): Boolean {
        if (s.rating == "off") return false
        val after = TimeShared.askAfter(s.ask)
        return after != Int.MAX_VALUE && minutes >= after
    }

    /** The nudge steps: 20, 40 and 80 minutes after the last entry ended. Then quiet. */
    val NUDGE_STEPS = listOf(20, 40, 80)

    /** Minutes after the stop when nudge [step] (0, 1, 2) is due, or null after the last one. */
    fun nudgeAt(step: Int): Int? = NUDGE_STEPS.getOrNull(step)

    /** "06:30-22:30" as minutes of the day. A bad value means all day. */
    fun awake(s: String): Pair<Int, Int> {
        val p = s.split("-").map { it.trim() }
        val a = p.getOrNull(0)?.let { TimeDates.parseHhmm(it) }
        val b = p.getOrNull(1)?.let { TimeDates.parseHhmm(it) }
        return if (a == null || b == null) 0 to TimeDates.DAY else a to b
    }

    /** True when [minute] is inside the awake hours (which may run past midnight, like 08:00-01:00). */
    fun isAwake(minute: Int, s: String): Boolean {
        val (a, b) = awake(s)
        return if (a <= b) minute in a until b else minute >= a || minute < b
    }

    /** Why a nudge must not go out, or null when it may. Each reason is from the design (§5.2, §13). */
    fun nudgeBlock(
        s: TimeSettings,
        today: String,
        minute: Int,
        somethingRuns: Boolean,
        doNotDisturb: Boolean,
        step: Int,
        nudgesOn: Boolean,
    ): String? = when {
        !nudgesOn -> "off"
        s.mode != "every-minute" -> "normal mode"
        s.isDayOff(today) -> "day off"
        !s.isAwakeAt(today, minute) -> "asleep"
        doNotDisturb -> "do not disturb"
        somethingRuns -> "tracking"
        step >= NUDGE_STEPS.size -> "enough"
        else -> null
    }

    /** True when the evening check should go out: on, not a day off, and more than 15 min untracked. */
    fun eveningDue(s: TimeSettings, today: String, untracked: Int, on: Boolean): Boolean =
        on && !s.isDayOff(today) && untracked > 15

    /** The two likeliest paths for the nudge's buttons: recents in order, never the same path twice. */
    fun nudgePaths(recents: List<String>): List<String> = recents.distinctBy { TimePaths.keyOf(it) }.take(2)

    /** The short text for the Android 16 status chip: the last level when it fits in 7 characters, else none. */
    fun chipText(path: String): String? = TimePaths.leafOf(path).takeIf { it.isNotEmpty() && it.length <= 7 }

    /**
     * The Live Update chip's short text. Android shows that text in place of the time, so while a chronometer
     * runs ([timing]) there is none and the chip ticks by itself; otherwise [chipText].
     */
    fun liveChip(path: String, timing: Boolean): String? = if (timing) null else chipText(path)

    /**
     * The running card's text: the entry's note (its #tags included) when it has one, so what you wrote is in
     * view; else "Since 14:10 · Today 3h 20m tracked". [clock] writes a minute of the day as the phone shows
     * times (see [clockFor]); 24-hour by default.
     */
    fun runningText(run: DayEntry, todayTotal: Int, clock: (Int) -> String = TimeDates::hhmm): String =
        run.note.trim().replace(Regex("""\s+"""), " ").ifEmpty { runningLine(run, todayTotal, clock) }

    /**
     * A path on a notification button: the whole path when it is short ("School/Math"), else the last level,
     * else the last level cut. Buttons hold about 14 characters before the phone cuts them.
     */
    fun buttonLabel(path: String, max: Int = 14): String {
        val p = TimePaths.cleanPath(path)
        if (p.length <= max) return p
        val leaf = TimePaths.leafOf(p).ifEmpty { p }
        return if (leaf.length <= max) leaf else leaf.take(max - 1).trimEnd() + "…"
    }

    /** "Start Math": the label of a next-path button after a stop. */
    fun startLabel(path: String): String = "Start " + buttonLabel(path, 12)

    /**
     * The paths to offer after [ended] stopped: the ranked next paths without the one that ended, at most [n].
     */
    fun nextAfter(ranked: List<String>, ended: String?, n: Int = 2): List<String> {
        val skip = ended?.let { TimePaths.keyOf(it) }
        return ranked.filter { TimePaths.keyOf(it) != skip }.distinctBy { TimePaths.keyOf(it) }.take(n)
    }

    /** "Since 14:10 · Today 3h 20m tracked" ("Since 2:10 PM" on a 12-hour phone, with [clock] from [clockFor]). */
    fun runningLine(run: DayEntry, todayTotal: Int, clock: (Int) -> String = TimeDates::hhmm): String {
        val since = "Since ${clock(run.start)}"
        return if (todayTotal > 0) "$since · Today ${TimeDates.duration(todayTotal)} tracked" else since
    }

    /**
     * A minute of the day as the phone shows times: "14:10" in 24-hour style, "2:10 PM" in 12-hour style. Values
     * past a day wrap. For what the user sees on a notice; notes always stay 24-hour.
     */
    fun clockText(minute: Int, h24: Boolean): String {
        if (h24) return TimeDates.hhmm(minute)
        val m = ((minute % TimeDates.DAY) + TimeDates.DAY) % TimeDates.DAY
        val h = m / 60
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "$h12:${(m % 60).toString().padStart(2, '0')} ${if (h < 12) "AM" else "PM"}"
    }

    /** The formatter for [clockText] in one style. */
    fun clockFor(h24: Boolean): (Int) -> String = { clockText(it, h24) }

    /** The formatter for the phone's own 12/24-hour setting. */
    fun phoneClock(context: android.content.Context): (Int) -> String = clockFor(android.text.format.DateFormat.is24HourFormat(context))

    /** "School/Math/Homework · 58 min". */
    fun reflectTitle(path: String, minutes: Int): String = "$path · ${TimeDates.duration(minutes)}"

    /** "Saved ★5 · Say what you did?" */
    fun savedTitle(rating: Int): String = when {
        rating <= 2 -> "Bad"
        rating == 3 -> "OK"
        else -> "Good"
    } + " · Add a note?"

    /** A notification id per entry, so a reflection replaces only its own card. Never the running id. */
    fun idFor(date: String, entry: String): Int {
        val v = (("$date|$entry").hashCode() and 0x3fffffff) or 0x1000
        // 0x7100–0x71ff are the running, nudge and evening cards.
        return if (v in 0x7100..0x71ff) v + 0x100 else v
    }
}
