package app.obsi.core.time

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
    val daysOff: List<String> = emptyList(),
    val devices: Map<String, String> = emptyMap(),
)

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
        "listEntries" to "list-entries",
        "rating" to "rating",
        "ask" to "ask",
        "mode" to "mode",
        "awake" to "awake",
        "daysOff" to "days-off",
        "devices" to "devices",
    )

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
        )
    }

    fun cleanFolder(p: String): String =
        p.replace('\\', '/').split("/").map { it.jsTrim() }.filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/")

    private val OVER = Regex("^over-(\\d+)-min$")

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
        else -> throw IllegalArgumentException("No setting $field")
    }

    /** Sets one setting by line, from a whole settings value. Returns true when the text changed. */
    fun setShared(l: Lines, field: String, s: TimeSettings): Boolean =
        TimeFrontmatter.setKey(l, KEY_OF[field] ?: throw IllegalArgumentException("No setting $field"), TimeFrontmatter.yamlText(valueOf(s, field)))

    /** A new settings file with every setting written out, so people can see and change them. */
    fun newSharedFile(s: TimeSettings = DEFAULT): String {
        val lines = arrayListOf("---")
        for ((field, key) in KEY_OF) lines += "$key: ${TimeFrontmatter.yamlText(valueOf(s, field))}"
        lines += listOf("tags: [hours-settings]", "---", "| " + TABLE_HEAD.joinToString(" | ") + " |", "| ---- | ------ | ---- | -------- | --------- |", "")
        return lines.joinToString("\n")
    }

    // ---------------------------------------------------------------- The path table

    private val TABLE_HEAD = listOf("Path", "Colour", "Goal", "Keywords", "Old names")
    private val COLS = mapOf("path" to "path", "colour" to "colour", "color" to "colour", "goal" to "goal", "keywords" to "keywords", "old names" to "aliases", "archived" to "archived")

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
                else -> r
            }
        }
        return if (r.path.isNotEmpty()) r else null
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
                else -> old.getOrElse(i) { "" }
            }
        }
        return "| " + out.joinToString(" | ") + " |"
    }

    private val ROW_END = Regex("""$WS*\|?$WS*$""")

    /**
     * Writes one row (matched by path, any case): replaces it or adds it at the end of the table. Adds the
     * table when there is none, and an "Archived" column only when a row is archived.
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
        if (row.archived && "archived" !in t.cols) {
            l[t.head] = l[t.head].replaceFirst(ROW_END, "") + " | Archived |"
            l[t.head + 1] = l[t.head + 1].replaceFirst(ROW_END, "") + " | -------- |"
            for (i in t.first..t.last) l[i] = l[i].replaceFirst(ROW_END, "") + " |  |"
            t = findTable(l)!!
        }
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
