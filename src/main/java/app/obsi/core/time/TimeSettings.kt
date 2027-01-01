package app.obsi.core.time

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

enum class StorageMode(val id: String) {
    DailyNote("daily-note"), Month("month"), Year("year");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id }
    }
}

/**
 * The settings both devices agree on, from the front matter of `Obsi/ObsiTime/ObsiTime.md`. (shared.ts)
 */
data class TimeSettings(
    val storage: StorageMode = StorageMode.DailyNote,
    /** Folder of month and year files. */
    val folder: String = "Obsi/ObsiTime",
    val monthName: String = "YYYY-MM",
    val yearName: String = "YYYY",
    /** Daily note overrides; empty = read from Obsidian's daily notes or Periodic Notes. */
    val dailyFolder: String = "",
    val dailyFormat: String = "",
    val dailyTemplate: String = "",
    val dailyHeading: String = "Time",
    val createDaily: Boolean = true,
    val totals: Boolean = true,
    val totalsWriter: String = "phone",
    val keyPrefix: String = "time-",
    val keyDepth: Int = 1,
    val keys: List<KeyName> = KeyName.entries.toList(),
    val rounding: Int = 1,
    val listEntries: Boolean = true,
    /** "faces" | "stars" | "off". */
    val rating: String = "faces",
    /** "every-stop" | "over-<n>-min" | "end-of-day" | "never". */
    val ask: String = "over-10-min",
    val mode: String = "every-minute",
    val awake: String = "06:30-22:30",
    /** Days off as written: single dates ("2026-12-25") and ranges ("2027-01-02..2027-01-09", both ends in). */
    val daysOff: List<String> = emptyList(),
    val devices: Map<String, String> = emptyMap(),
    /** `week-start`: mon | sun | sat. Where weeks begin in totals and reviews. */
    val weekStart: DayOfWeek = DayOfWeek.MONDAY,
    /**
     * `day-starts`: "HH:MM" at which a new day begins, "00:00" by default. A night owl sets "04:00", so 01:30
     * still counts as the day before. Only grouping and "today" shift: entries stay filed under their calendar
     * date in the notes, so a note never moves when this changes.
     */
    val dayStarts: String = "00:00",
    /** `awake-mon` … `awake-sun`: "HH:MM-HH:MM" for one weekday, over [awake]. May run past midnight. */
    val awakeDays: Map<DayOfWeek, String> = emptyMap(),
    /** `min-entry`: 1 | 2 | 5. Entries shorter than this many minutes are not kept. */
    val minEntry: Int = 1,
    /** `rounding-scope`: totals | review | export | all. Where [rounding] applies. */
    val roundingScope: String = "totals",
    /** `break-after`: off | 60 | 90 | 120. Minutes of tracking with no gap before a break reminder; 0 = off. */
    val breakAfter: Int = 0,
    /**
     * `ask-details`: off | stop | evening. When to ask for an entry's note and tags: never, right when it stops,
     * or in the evening review. A path with "Ask" in the path table is asked at stop whatever this says.
     */
    val askDetails: String = "evening",
    /**
     * `learn-from`: "YYYY-MM-DD", blank = all history ("Fresh start"). Usual times, suggestions and learned
     * setup ignore days before it. The time log itself is never touched.
     */
    val learnFrom: LocalDate? = null,
    /** `declined-offers`: ids of learned-setup offers declined on any device, so no device shows them again. */
    val declinedOffers: List<String> = emptyList(),
    /**
     * `offer-shown`: "YYYY-MM-DD" of the last day a learned-setup offer was shown on any device, blank = never. ObsiTime
     * and Hours both read it, so the two show at most one offer a day between them.
     */
    val offerShown: LocalDate? = null,
) {
    /** True when no learned offer has been shown on [today] yet (on any device). */
    fun mayOffer(today: LocalDate): Boolean = offerShown != today

    /** For a "YYYY-MM-DD" date; an unreadable date may always offer. */
    fun mayOffer(today: String): Boolean = TimeDates.parseYmd(today)?.let { mayOffer(it) } ?: true

    /** These settings with [date] as the day an offer was shown. Save with setShared(l, "offerShown", s). */
    fun withOfferShown(date: LocalDate?): TimeSettings = copy(offerShown = date)

    /** True when learning may use [date]: no `learn-from`, or [date] on or after it. */
    fun learnsFrom(date: LocalDate): Boolean = learnFrom == null || !date.isBefore(learnFrom)

    /** For a "YYYY-MM-DD" date; an unreadable date is learned from only when there is no `learn-from`. */
    fun learnsFrom(date: String): Boolean = TimeDates.parseYmd(date)?.let { learnsFrom(it) } ?: (learnFrom == null)

    /** True when the offer [id] was declined on some device. Ids compare cleaned (see TimeShared.offerId). */
    fun hasDeclined(id: String): Boolean = TimeShared.offerId(id).let { k -> k.isNotEmpty() && declinedOffers.any { TimeShared.offerId(it) == k } }

    /** [dayStarts] as minutes after midnight (240 for "04:00"); 0 when unreadable. */
    val dayStartMinute: Int get() = TimeDates.parseHhmm(dayStarts) ?: 0

    /**
     * The day a moment belongs to, with [dayStarts]: at "04:00", 2027-03-14 01:30 belongs to 2027-03-13.
     * Wall-clock based, so a DST change never moves the boundary. For grouping and "today" only; the entry itself
     * stays under its calendar date in the notes.
     */
    fun logicalDate(t: LocalDateTime): LocalDate = t.minusMinutes(dayStartMinute.toLong()).toLocalDate()

    fun logicalDate(t: Instant, zone: ZoneId): LocalDate = logicalDate(LocalDateTime.ofInstant(t, zone))

    /** The awake hours text for [date]: its weekday's `awake-xxx` when set, else [awake]. */
    fun awakeOn(date: LocalDate): String = awakeDays[date.dayOfWeek] ?: awake

    /**
     * The awake hours for [date] as minutes (start, end). End below start means it runs past midnight into the
     * next day. A bad value means all day (0, 1440).
     */
    fun awakeRange(date: LocalDate): Pair<Int, Int> = TimeShared.awakeMinutes(awakeOn(date))

    /**
     * True when [t] is inside the awake hours. Minutes after midnight that a wrapped range of the day before
     * reaches (Friday "08:00-01:00" at Saturday 00:30) count as awake, whatever Saturday's own hours are.
     * With no weekday overrides this is the old single-range rule.
     */
    fun isAwake(t: LocalDateTime): Boolean {
        val m = t.hour * 60 + t.minute
        val (a, b) = awakeRange(t.toLocalDate())
        val today = if (a <= b) m in a until b else m >= a
        val (pa, pb) = awakeRange(t.toLocalDate().minusDays(1))
        return today || (pa > pb && m < pb)
    }

    /** [isAwake] for a "YYYY-MM-DD" date and a minute of that day; an unreadable date uses [awake] alone. */
    fun isAwakeAt(date: String, minute: Int): Boolean {
        val d = TimeDates.parseYmd(date) ?: return TimeShared.awakeMinutes(awake).let { (a, b) -> if (a <= b) minute in a until b else minute >= a || minute < b }
        return isAwake(d.atStartOfDay().plusMinutes(minute.toLong()))
    }

    /** Minutes before a break reminder, or null when `break-after` is off. */
    fun breakAfterMinutes(): Int? = breakAfter.takeIf { it > 0 }

    /** True when [rounding] applies in [place] ("totals", "review" or "export"). */
    fun roundsIn(place: String): Boolean = roundingScope == "all" || roundingScope == place

    /** Every day off, ranges expanded. Unreadable entries are skipped. */
    fun daysOffDates(): Set<LocalDate> = TimeShared.expandDaysOff(daysOff)

    fun isDayOff(date: LocalDate): Boolean = daysOff.any { TimeShared.dayOffSpan(it)?.let { (a, b) -> !date.isBefore(a) && !date.isAfter(b) } == true }

    /** For a "YYYY-MM-DD" date; also true for an entry written exactly as [date], even an odd one. */
    fun isDayOff(date: String): Boolean = date in daysOff || (TimeDates.parseYmd(date)?.let { isDayOff(it) } == true)
}

/**
 * The shared settings file: the settings (front matter) and the path tree (a table). Both the phone and the
 * desktop edit it, by line: a key or a row at a time, on a fresh read, so two devices rarely touch the same line.
 */
object TimeShared {
    const val SHARED_PATH = "Obsi/ObsiTime/ObsiTime.md"

    val DEFAULT = TimeSettings()

    /** Field name → front matter key, in the order a new file lists them. */
    val KEY_OF = linkedMapOf(
        "storage" to "storage",
        "folder" to "folder",
        "monthName" to "month-name",
        "yearName" to "year-name",
        "dailyFolder" to "daily-folder",
        "dailyFormat" to "daily-format",
        "dailyTemplate" to "daily-template",
        "dailyHeading" to "daily-heading",
        "createDaily" to "create-daily",
        "totals" to "totals",
        "totalsWriter" to "totals-writer",
        "keyPrefix" to "key-prefix",
        "keyDepth" to "key-depth",
        "keys" to "keys",
        "rounding" to "rounding",
        "roundingScope" to "rounding-scope",
        "minEntry" to "min-entry",
        "listEntries" to "list-entries",
        "rating" to "rating",
        "ask" to "ask",
        "askDetails" to "ask-details",
        "mode" to "mode",
        "awake" to "awake",
        "learnFrom" to "learn-from",
        "declinedOffers" to "declined-offers",
        "offerShown" to "offer-shown",
        "weekStart" to "week-start",
        "dayStarts" to "day-starts",
        "breakAfter" to "break-after",
        "daysOff" to "days-off",
        "devices" to "devices",
    )

    /**
     * Weekday → its own awake key (`awake-mon` … `awake-sun`). Optional: a new file leaves them out, and an
     * empty one is removed rather than written blank. Set them through setShared(l, "awakeDays", s).
     */
    val AWAKE_KEY_OF: Map<DayOfWeek, String> = linkedMapOf(
        DayOfWeek.MONDAY to "awake-mon",
        DayOfWeek.TUESDAY to "awake-tue",
        DayOfWeek.WEDNESDAY to "awake-wed",
        DayOfWeek.THURSDAY to "awake-thu",
        DayOfWeek.FRIDAY to "awake-fri",
        DayOfWeek.SATURDAY to "awake-sat",
        DayOfWeek.SUNDAY to "awake-sun",
    )

    /** `week-start` values. */
    val WEEK_START_OF: Map<String, DayOfWeek> = linkedMapOf("mon" to DayOfWeek.MONDAY, "sun" to DayOfWeek.SUNDAY, "sat" to DayOfWeek.SATURDAY)

    private fun str(v: Any?, d: String) = v as? String ?: d
    private val TRUE = Regex("^(true|yes|on)$", RegexOption.IGNORE_CASE)
    private val FALSE = Regex("^(false|no|off)$", RegexOption.IGNORE_CASE)
    private fun bool(v: Any?, d: Boolean) = if (v is String) (if (TRUE.matches(v)) true else if (FALSE.matches(v)) false else d) else d
    private fun num(v: Any?, d: Int, ok: (Double) -> Boolean): Int {
        val n = (v as? String)?.jsTrim()?.let { if (it.isEmpty()) 0.0 else it.toDoubleOrNull() } ?: return d
        return if (n.isFinite() && ok(n)) n.toInt() else d
    }
    @Suppress("UNCHECKED_CAST")
    private fun list(v: Any?, d: List<String>): List<String> = when {
        v is List<*> -> v as List<String>
        v is String && v.jsTrim().isNotEmpty() -> v.split(",").map { it.jsTrim() }.filter { it.isNotEmpty() }
        else -> d
    }
    private fun pick(v: Any?, choices: List<String>, d: String) = if (v is String && v in choices) v else d

    private val ASK = Regex("^(every-stop|end-of-day|never|over-\\d+-min)$")
    private val HHMM = Regex("^([01]?\\d|2[0-3]):[0-5]\\d$")
    private val AWAKE = Regex("""^$WS*(\d{1,2}):(\d{2})$WS*-$WS*(\d{1,2}):(\d{2})$WS*$""")
    private val BREAK_OFF = Regex("^(off|false|no|0)?$", RegexOption.IGNORE_CASE)

    private fun breakAfterOf(v: Any?): Int {
        val t = (v as? String)?.jsTrim() ?: return 0
        if (BREAK_OFF.matches(t)) return 0
        return num(t, 0) { it == 60.0 || it == 90.0 || it == 120.0 }
    }

    private fun awakeDaysOf(f: Map<String, Any>): Map<DayOfWeek, String> {
        val out = LinkedHashMap<DayOfWeek, String>()
        for ((day, key) in AWAKE_KEY_OF) {
            val v = (f[key] as? String)?.jsTrim() ?: continue
            if (AWAKE.matches(v)) out[day] = v
        }
        return out
    }

    /** Reads the settings; anything missing or wrong falls back to its default. */
    @Suppress("UNCHECKED_CAST")
    fun readShared(text: String): TimeSettings {
        val f = TimeFrontmatter.read(text)
        val d = DEFAULT
        val keys = list(f["keys"], d.keys.map { it.id }).mapNotNull { KeyName.of(it) }
        val ask = str(f["ask"], d.ask)
        return TimeSettings(
            storage = StorageMode.of(pick(f["storage"], listOf("daily-note", "month", "year"), d.storage.id)) ?: d.storage,
            folder = cleanFolder(str(f["folder"], d.folder)).ifEmpty { d.folder },
            monthName = str(f["month-name"], d.monthName).ifEmpty { d.monthName },
            yearName = str(f["year-name"], d.yearName).ifEmpty { d.yearName },
            dailyFolder = cleanFolder(str(f["daily-folder"], "")),
            dailyFormat = str(f["daily-format"], ""),
            dailyTemplate = str(f["daily-template"], ""),
            dailyHeading = str(f["daily-heading"], d.dailyHeading).jsTrim().ifEmpty { d.dailyHeading },
            createDaily = bool(f["create-daily"], d.createDaily),
            totals = bool(f["totals"], d.totals),
            totalsWriter = str(f["totals-writer"], d.totalsWriter).jsTrim().lowercase().ifEmpty { d.totalsWriter },
            keyPrefix = str(f["key-prefix"], d.keyPrefix),
            keyDepth = num(f["key-depth"], d.keyDepth) { it == Math.floor(it) && it >= 1 && it <= 6 },
            keys = if (f["keys"] == null) d.keys else keys,
            rounding = num(f["rounding"], d.rounding) { it == 1.0 || it == 5.0 || it == 15.0 },
            listEntries = bool(f["list-entries"], d.listEntries),
            rating = pick(f["rating"], listOf("faces", "stars", "off"), d.rating),
            ask = if (ASK.matches(ask)) ask else d.ask,
            mode = pick(f["mode"], listOf("every-minute", "normal"), "every-minute"),
            awake = str(f["awake"], d.awake),
            daysOff = list(f["days-off"], emptyList()),
            devices = (f["devices"] as? Map<String, String>)?.let { LinkedHashMap(it) } ?: emptyMap(),
            weekStart = (f["week-start"] as? String)?.let { WEEK_START_OF[it.jsTrim().lowercase()] } ?: d.weekStart,
            dayStarts = str(f["day-starts"], "").jsTrim().takeIf { HHMM.matches(it) } ?: d.dayStarts,
            awakeDays = awakeDaysOf(f),
            minEntry = num(f["min-entry"], d.minEntry) { it == 1.0 || it == 2.0 || it == 5.0 },
            roundingScope = pick(f["rounding-scope"], listOf("totals", "review", "export", "all"), d.roundingScope),
            breakAfter = breakAfterOf(f["break-after"]),
            askDetails = pick(f["ask-details"], listOf("off", "stop", "evening"), d.askDetails),
            learnFrom = (f["learn-from"] as? String)?.let { TimeDates.parseYmd(it) },
            declinedOffers = list(f["declined-offers"], emptyList()),
            offerShown = (f["offer-shown"] as? String)?.let { TimeDates.parseYmd(it) },
        )
    }

    fun cleanFolder(p: String): String =
        p.replace('\\', '/').split("/").map { it.jsTrim() }.filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/")

    private val OVER = Regex("^over-(\\d+)-min$")

    /** "06:30-22:30" as minutes (start, end); end below start runs past midnight. A bad value means all day. */
    fun awakeMinutes(s: String): Pair<Int, Int> {
        val p = s.split("-").map { it.jsTrim() }
        val a = p.getOrNull(0)?.let { TimeDates.parseHhmm(it) }
        val b = p.getOrNull(1)?.let { TimeDates.parseHhmm(it) }
        return if (a == null || b == null) 0 to TimeDates.DAY else a to b
    }

    // ---------------------------------------------------------------- Declined offers

    private val OFFER_BAD = Regex("""[$WSC,\[\]\{\}#"']+""")

    /**
     * An offer id as stored in `declined-offers`: lower case, spaces and list characters turned into "-", so it
     * fits a YAML flow list. "Off the clock:Body/Sleep" → "off-the-clock:body/sleep".
     */
    fun offerId(id: String): String = id.jsTrim().lowercase().replace(OFFER_BAD, "-").trim('-')

    /** The list with [id] declined (added once, cleaned). Other entries stay as written, in order. */
    fun declineOffer(entries: List<String>, id: String): List<String> {
        val k = offerId(id)
        if (k.isEmpty() || entries.any { offerId(it) == k }) return entries
        return entries + k
    }

    /** The list without [id], so the offer may come again. */
    fun undeclineOffer(entries: List<String>, id: String): List<String> {
        val k = offerId(id)
        return entries.filter { offerId(it) != k }
    }

    // ---------------------------------------------------------------- Days off

    private const val RANGE = ".."

    /**
     * The first and last day of a `days-off` entry: "2026-12-25" is that one day, "2027-01-02..2027-01-09" is
     * every day from the first to the last, both in. Null for an unreadable entry or one that ends before it starts.
     */
    fun dayOffSpan(entry: String): Pair<LocalDate, LocalDate>? {
        val t = entry.jsTrim()
        val i = t.indexOf(RANGE)
        if (i < 0) return TimeDates.parseYmd(t)?.let { it to it }
        val a = TimeDates.parseYmd(t.substring(0, i)) ?: return null
        val b = TimeDates.parseYmd(t.substring(i + RANGE.length)) ?: return null
        return if (b.isBefore(a)) null else a to b
    }

    /** Every day off in the entries, ranges expanded. */
    fun expandDaysOff(entries: List<String>): Set<LocalDate> {
        val out = LinkedHashSet<LocalDate>()
        for (e in entries) {
            val (a, b) = dayOffSpan(e) ?: continue
            var d = a
            while (!d.isAfter(b)) {
                out += d
                d = d.plusDays(1)
            }
        }
        return out
    }

    private fun spanText(a: LocalDate, b: LocalDate) = if (a == b) TimeDates.ymd(a) else TimeDates.ymd(a) + RANGE + TimeDates.ymd(b)

    /**
     * The entries with [date] made a day off or a work day. Turning on adds the date (once). Turning off removes
     * a single date, or splits a range around it ("2027-01-02..2027-01-09" without the 5th is
     * "2027-01-02..2027-01-04" and "2027-01-06..2027-01-09"). Other entries stay as written, in their order;
     * new single dates go last, sorted with the other plain dates when the list was sorted.
     */
    fun setDayOff(entries: List<String>, date: String, off: Boolean): List<String> {
        val day = TimeDates.parseYmd(date)
        if (off) {
            if (entries.any { it.jsTrim() == date } || (day != null && expandDaysOff(entries).contains(day))) return entries
            val out = entries + date
            return if (entries == entries.sorted()) out.sorted() else out
        }
        val out = ArrayList<String>()
        for (e in entries) {
            if (e.jsTrim() == date) continue
            val span = dayOffSpan(e)
            if (day == null || span == null || day.isBefore(span.first) || day.isAfter(span.second)) {
                out += e
                continue
            }
            if (span.first.isBefore(day)) out += spanText(span.first, day.minusDays(1))
            if (day.isBefore(span.second)) out += spanText(day.plusDays(1), span.second)
        }
        return out
    }

    /**
     * Which device writes the day's totals (shared.ts totalsWriterOf): the named writer once it has been seen in
     * `devices`, else the first seen device by name, else "" (no device seen yet: whoever runs writes). So a desktop
     * with no phone gets totals with no setup, and there is still only one writer.
     */
    fun totalsWriterOf(s: TimeSettings): String {
        val named = TimeDoc.cleanDevice(s.totalsWriter)
        val seen = s.devices.keys.map { TimeDoc.cleanDevice(it) }.sorted()
        return if (named in seen) named else seen.firstOrNull() ?: ""
    }

    /** Minutes from "over-10-min" (0 = every stop, MAX_VALUE = never ask at stop). */
    fun askAfter(ask: String): Int {
        if (ask == "every-stop") return 0
        OVER.find(ask)?.let { return it.groupValues[1].toInt() }
        return Int.MAX_VALUE
    }

    /** A setting's value in the form [TimeFrontmatter.yamlText] writes. */
    fun valueOf(s: TimeSettings, field: String): Any = when (field) {
        "storage" -> s.storage.id
        "folder" -> s.folder
        "monthName" -> s.monthName
        "yearName" -> s.yearName
        "dailyFolder" -> s.dailyFolder
        "dailyFormat" -> s.dailyFormat
        "dailyTemplate" -> s.dailyTemplate
        "dailyHeading" -> s.dailyHeading
        "createDaily" -> s.createDaily
        "totals" -> s.totals
        "totalsWriter" -> s.totalsWriter
        "keyPrefix" -> s.keyPrefix
        "keyDepth" -> s.keyDepth
        "keys" -> s.keys.map { it.id }
        "rounding" -> s.rounding
        "listEntries" -> s.listEntries
        "rating" -> s.rating
        "ask" -> s.ask
        "mode" -> s.mode
        "awake" -> s.awake
        "daysOff" -> s.daysOff
        "devices" -> s.devices
        "weekStart" -> WEEK_START_OF.entries.firstOrNull { it.value == s.weekStart }?.key ?: "mon"
        "dayStarts" -> s.dayStarts
        "minEntry" -> s.minEntry
        "roundingScope" -> s.roundingScope
        "breakAfter" -> if (s.breakAfter > 0) s.breakAfter else "off"
        "askDetails" -> s.askDetails
        "learnFrom" -> s.learnFrom?.let { TimeDates.ymd(it) } ?: ""
        "declinedOffers" -> s.declinedOffers
        "offerShown" -> s.offerShown?.let { TimeDates.ymd(it) } ?: ""
        else -> throw IllegalArgumentException("No setting $field")
    }

    /**
     * Sets one setting by line, from a whole settings value. Returns true when the text changed. "awakeDays" sets
     * each `awake-xxx` key whose hours changed and removes the ones that now have none; a weekday that reads the
     * same as before is left alone, so an unreadable value the user typed stays until they set that day.
     */
    fun setShared(l: Lines, field: String, s: TimeSettings): Boolean {
        if (field == "awakeDays") {
            val now = awakeDaysOf(TimeFrontmatter.read(l))
            var changed = false
            for ((day, key) in AWAKE_KEY_OF) {
                val v = s.awakeDays[day]?.jsTrim().orEmpty()
                if (v == now[day].orEmpty()) continue
                changed = (if (v.isEmpty()) TimeFrontmatter.removeKey(l, key) else TimeFrontmatter.setKey(l, key, TimeFrontmatter.yamlText(v))) || changed
            }
            return changed
        }
        return TimeFrontmatter.setKey(l, KEY_OF[field] ?: throw IllegalArgumentException("No setting $field"), TimeFrontmatter.yamlText(valueOf(s, field)))
    }

    /** A new settings file with every setting written out, so people can see and change them. */
    fun newSharedFile(s: TimeSettings = DEFAULT): String {
        val lines = arrayListOf("---")
        for ((field, key) in KEY_OF) lines += "$key: ${TimeFrontmatter.yamlText(valueOf(s, field))}"
        lines += listOf("tags: [hours-settings]", "---", "| " + TABLE_HEAD.joinToString(" | ") + " |", "| ---- | ------ | ---- | -------- | --------- |", "")
        return lines.joinToString("\n")
    }

    // ---------------------------------------------------------------- The path table

    private val TABLE_HEAD = listOf("Path", "Colour", "Goal", "Keywords", "Old names")
    private val COLS = mapOf("path" to "path", "colour" to "colour", "color" to "colour", "goal" to "goal", "keywords" to "keywords", "old names" to "aliases", "archived" to "archived", "alongside" to "alongside", "rate" to "rate", "ask" to "ask", "counts for" to "countsFor",
        "off the clock" to "offClock", "off-the-clock" to "offClock", "off clock" to "offClock", "off-clock" to "offClock", "offclock" to "offClock")

    /** A table row's cells, trimmed, with "\\|" read as "|". Auto track's table reads its rows with it too. */
    internal fun cells(line: String): List<String> {
        var t = line.jsTrim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|") && !t.endsWith("\\|")) t = t.substring(0, t.length - 1)
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        while (i < t.length) {
            if (t[i] == '\\' && i + 1 < t.length && t[i + 1] == '|') {
                cur.append('|')
                i++
            } else if (t[i] == '|') {
                out += cur.toString().jsTrim()
                cur.setLength(0)
            } else cur.append(t[i])
            i++
        }
        out += cur.toString().jsTrim()
        return out
    }

    private class Table(val head: Int, val cols: List<String?>, val first: Int, val last: Int)

    private val ROW_START = Regex("""^$WS*\|""")
    private val RULE = Regex("""^$WS*\|?$WS*:?-{2,}""")

    private fun findTable(l: Lines): Table? {
        for (i in 0 until l.length - 1) {
            if (!ROW_START.containsMatchIn(l[i])) continue
            val head = cells(l[i]).map { COLS[it.lowercase()] }
            if ("path" !in head || !RULE.containsMatchIn(l[i + 1])) continue
            var last = i + 1
            while (last + 1 < l.length && ROW_START.containsMatchIn(l[last + 1])) last++
            return Table(i, head, i + 2, last)
        }
        return null
    }

    private val KEYWORD_SPLIT = Regex("[$WSC,]+")
    private val ALIAS_SPLIT = Regex("$WS*[,;]$WS*")
    private val ARCHIVED = Regex("^(yes|true|x|archived|✓)$", RegexOption.IGNORE_CASE)

    private fun rowOf(line: String, cols: List<String?>): PathRow? {
        val c = cells(line)
        var r = PathRow("")
        cols.forEachIndexed { i, k ->
            val v = c.getOrElse(i) { "" }.jsTrim()
            r = when (k) {
                "path" -> r.copy(path = TimePaths.cleanPath(v))
                "colour" -> r.copy(colour = TimePaths.normColour(v))
                "goal" -> r.copy(goal = v)
                "keywords" -> r.copy(keywords = v.split(KEYWORD_SPLIT).filter { it.isNotEmpty() })
                "aliases" -> r.copy(aliases = v.split(ALIAS_SPLIT).map { TimePaths.cleanPath(it) }.filter { it.isNotEmpty() })
                "archived" -> r.copy(archived = ARCHIVED.matches(v))
                "alongside" -> r.copy(alongside = ARCHIVED.matches(v))
                "rate" -> r.copy(rate = rateOf(v))
                "ask" -> r.copy(ask = ARCHIVED.matches(v))
                "countsFor" -> r.copy(countsFor = v.split(ALIAS_SPLIT).map { TimePaths.cleanPath(it) }.filter { it.isNotEmpty() })
                "offClock" -> r.copy(offClock = TimeOffClock.cell(v))
                else -> r
            }
        }
        return if (r.path.isNotEmpty()) r else null
    }

    /** A "Rate" cell: a number of zero or more ("25", "12.5", "12,5", "$25"); anything else is no rate. */
    internal fun rateOf(v: String): Double? {
        val n = v.jsTrim().removePrefix("$").replace(',', '.').jsTrim().toDoubleOrNull() ?: return null
        return if (n.isFinite() && n >= 0) n else null
    }

    internal fun rateText(r: Double?): String = when {
        r == null -> ""
        r == Math.floor(r) -> r.toLong().toString()
        else -> r.toString()
    }

    fun readRows(text: String): List<PathRow> = readRows(Lines(text))

    fun readRows(l: Lines): List<PathRow> {
        val t = findTable(l) ?: return emptyList()
        val out = ArrayList<PathRow>()
        val seen = HashSet<String>()
        for (i in t.first..t.last) {
            val r = rowOf(l[i], t.cols) ?: continue
            if (seen.add(TimePaths.keyOf(r.path))) out += r
        }
        return out
    }

    private fun esc(s: String) = s.replace("|", "\\|")

    private fun rowText(r: PathRow, cols: List<String?>, old: List<String>): String {
        val out = cols.mapIndexed { i, k ->
            when (k) {
                "path" -> esc(r.path)
                "colour" -> r.colour
                "goal" -> esc(r.goal)
                "keywords" -> esc(r.keywords.joinToString(" "))
                "aliases" -> esc(r.aliases.joinToString(", "))
                "archived" -> if (r.archived) "yes" else ""
                "alongside" -> if (r.alongside) "yes" else ""
                "rate" -> rateText(r.rate)
                "ask" -> if (r.ask) "yes" else ""
                "countsFor" -> esc(r.countsFor.joinToString(", "))
                "offClock" -> TimeOffClock.cellText(r.offClock)
                else -> old.getOrElse(i) { "" }
            }
        }
        return "| " + out.joinToString(" | ") + " |"
    }

    private val ROW_END = Regex("""$WS*\|?$WS*$""")

    /** Adds a column at the end of the table: its head, its rule and an empty cell on every row. */
    private fun addColumn(l: Lines, t: Table, name: String): Table {
        l[t.head] = l[t.head].replaceFirst(ROW_END, "") + " | $name |"
        l[t.head + 1] = l[t.head + 1].replaceFirst(ROW_END, "") + " | " + "-".repeat(maxOf(3, name.length)) + " |"
        for (i in t.first..t.last) l[i] = l[i].replaceFirst(ROW_END, "") + " |  |"
        return findTable(l)!!
    }

    /**
     * Writes one row (matched by path, any case): replaces it or adds it at the end of the table. Adds the
     * table when there is none, and an "Archived", "Alongside", "Rate", "Ask", "Counts for" or "Off the clock" column only
     * when a row needs it.
     */
    fun setRow(l: Lines, row: PathRow) {
        var t = findTable(l)
        if (t == null) {
            var n = l.length
            while (n > 0 && l[n - 1].jsTrim() == "") n--
            val add = ArrayList<String>()
            if (n > 0 && l[n - 1] != "---") add += ""
            add += "| " + TABLE_HEAD.joinToString(" | ") + " |"
            add += "| ---- | ------ | ---- | -------- | --------- |"
            l.insert(n, add)
            t = findTable(l)!!
        }
        if (row.archived && "archived" !in t.cols) t = addColumn(l, t, "Archived")
        if (row.alongside && "alongside" !in t.cols) t = addColumn(l, t, "Alongside")
        if (row.rate != null && "rate" !in t.cols) t = addColumn(l, t, "Rate")
        if (row.ask && "ask" !in t.cols) t = addColumn(l, t, "Ask")
        if (row.countsFor.isNotEmpty() && "countsFor" !in t.cols) t = addColumn(l, t, "Counts for")
        if (row.offClock != null && "offClock" !in t.cols) t = addColumn(l, t, TimeOffClock.COLUMN)
        for (i in t.first..t.last) {
            val r = rowOf(l[i], t.cols)
            if (r != null && TimePaths.keyOf(r.path) == TimePaths.keyOf(row.path)) {
                val next = rowText(row, t.cols, cells(l[i]))
                if (next != l[i]) l[i] = next
                return
            }
        }
        l.insert(t.last + 1, rowText(row, t.cols, emptyList()))
    }

    /** Removes a row by path. */
    fun removeRow(l: Lines, path: String): Boolean {
        val t = findTable(l) ?: return false
        for (i in t.first..t.last) {
            val r = rowOf(l[i], t.cols)
            if (r != null && TimePaths.keyOf(r.path) == TimePaths.keyOf(path)) {
                l.remove(i)
                return true
            }
        }
        return false
    }
}
