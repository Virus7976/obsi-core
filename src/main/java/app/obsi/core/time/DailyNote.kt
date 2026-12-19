package app.obsi.core.time

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.LocalDate

data class DailyConfig(
    val folder: String,
    val format: String,
    /** Template note path, with or without ".md"; "" for none. */
    val template: String,
    /** Where the settings came from, for the settings page: "periodic-notes", "daily-notes" or "default". */
    val source: String,
)

data class DailyFiles(
    /** .obsidian/daily-notes.json */
    val dailyNotes: String?,
    /** .obsidian/plugins/periodic-notes/data.json */
    val periodicNotes: String?,
    /** .obsidian/community-plugins.json (to know whether Periodic Notes is on) */
    val communityPlugins: String?,
)

data class TemplateOptions(
    val date: String,
    /** The new note's name (no folder, no ".md"). */
    val title: String,
    /** Current time "HH:mm" for {{time}}. */
    val time: String,
    /** Core Templates' date and time formats. */
    val dateFormat: String = "",
    val timeFormat: String = "",
)

/**
 * Finds daily notes the way Obsidian does: Periodic Notes when it is on and has daily notes on, else the
 * core Daily notes settings, else the defaults. The shared settings can override each part.
 * Also fills a template for a new daily note, as core Templates does; Templater code is left as it is
 * for Templater to run. (daily.ts)
 */
object DailyNote {
    const val DAILY_NOTES_JSON = ".obsidian/daily-notes.json"
    const val PERIODIC_NOTES_JSON = ".obsidian/plugins/periodic-notes/data.json"
    const val COMMUNITY_PLUGINS_JSON = ".obsidian/community-plugins.json"

    private val json = Json { isLenient = false }

    private fun safeJson(text: String?): JsonObject? {
        if (text.isNullOrEmpty()) return null
        return runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
    }

    private fun s(v: JsonElement?): String = (v as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    private fun isTrue(v: JsonElement?): Boolean = (v as? JsonPrimitive)?.let { !it.isString && it.content == "true" } == true

    /** Reads the daily note settings from the config files' text. */
    fun dailyConfig(files: DailyFiles, folder: String = "", format: String = "", template: String = ""): DailyConfig {
        var base = DailyConfig("", "YYYY-MM-DD", "", "default")
        val on: List<String> = runCatching {
            val p = if (files.communityPlugins.isNullOrEmpty()) JsonArray(emptyList()) else json.parseToJsonElement(files.communityPlugins)
            (p as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { x -> x.isString }?.content }.orEmpty()
        }.getOrDefault(emptyList())
        val pn = if ("periodic-notes" in on) safeJson(files.periodicNotes) else null
        val dn = safeJson(files.dailyNotes)
        var fromPn: DailyConfig? = null
        if (pn != null) {
            // Periodic Notes 0.x: { daily: { enabled, folder, format, template } }
            val d = pn["daily"] as? JsonObject
            if (d != null && isTrue(d["enabled"])) fromPn = DailyConfig(s(d["folder"]), s(d["format"]), s(d["template"]), "periodic-notes")
            // Periodic Notes 1.x: { calendarSets: [{ id, day: { enabled, folder, format, templatePath } }], activeCalendarSet }
            val sets = (pn["calendarSets"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            if (fromPn == null && sets.isNotEmpty()) {
                val active = sets.firstOrNull { it["id"] == pn["activeCalendarSet"] && pn["activeCalendarSet"] != null } ?: sets[0]
                val day = active["day"] as? JsonObject
                if (day != null && isTrue(day["enabled"])) fromPn = DailyConfig(s(day["folder"]), s(day["format"]), s(day["templatePath"]), "periodic-notes")
            }
        }
        if (fromPn != null) base = fromPn
        else if (dn != null) base = DailyConfig(s(dn["folder"]), s(dn["format"]), s(dn["template"]), "daily-notes")
        return DailyConfig(
            folder = TimeShared.cleanFolder(folder.ifEmpty { base.folder }),
            format = format.ifEmpty { base.format }.ifEmpty { "YYYY-MM-DD" }.jsTrim(),
            template = template.ifEmpty { base.template }.jsTrim(),
            source = base.source,
        )
    }

    /** The note path for a date: "Daily/2026-12-19.md". */
    fun dailyPath(date: String, c: DailyConfig, f: DateFormatter): String {
        val name = f.format(date, c.format)
        return (if (c.folder.isNotEmpty()) c.folder + "/" else "") + name + ".md"
    }

    /** The date a note path stands for under this config, or null. */
    fun dateOfDaily(path: String, c: DailyConfig, f: DateFormatter): String? {
        if (!path.endsWith(".md")) return null
        val pre = if (c.folder.isNotEmpty()) c.folder + "/" else ""
        if (pre.isNotEmpty() && !path.startsWith(pre)) return null
        return f.parse(path.substring(pre.length, path.length - 3), c.format)
    }

    fun templatePath(c: DailyConfig): String {
        if (c.template.isEmpty()) return ""
        return if (c.template.endsWith(".md")) c.template else c.template + ".md"
    }

    private val TEMPLATER = Regex("""(<%[\s\S]*?%>)""")
    private val TOKEN = Regex("""\{\{$WS*(\w+)$WS*(?:([+-])$WS*(\d+)$WS*([dwmyDWMY]))?$WS*(?::([^\}]*))?\}\}""", RegexOption.IGNORE_CASE)

    /**
     * Fills a template the way core Daily notes and Templates do: {{title}}, {{date}}, {{time}},
     * {{date:FORMAT}}, {{time:FORMAT}}, {{yesterday}}, {{tomorrow}} and offsets like {{date+1d:FORMAT}}.
     * Templater code (<% … %>) is left untouched.
     */
    fun fillTemplate(tpl: String, o: TemplateOptions, f: DateFormatter): String {
        val df = o.dateFormat.ifEmpty { "YYYY-MM-DD" }
        val tf = o.timeFormat.ifEmpty { "HH:mm" }
        val out = StringBuilder()
        var last = 0
        // Leave Templater blocks alone.
        for (m in TEMPLATER.findAll(tpl)) {
            out.append(fillPart(tpl.substring(last, m.range.first), o, f, df, tf))
            out.append(m.value)
            last = m.range.last + 1
        }
        out.append(fillPart(tpl.substring(last), o, f, df, tf))
        return out.toString()
    }

    private fun fillPart(part: String, o: TemplateOptions, f: DateFormatter, df: String, tf: String): String =
        TOKEN.replace(part) { m ->
            val name = m.groupValues[1]
            val sign = m.groups[2]?.value
            val n = m.groups[3]?.value
            val unit = m.groups[4]?.value
            val fmt = m.groups[5]?.value
            val key = name.lowercase()
            var date = o.date
            if (sign != null && n != null && unit != null) {
                val k = (if (sign == "-") -1 else 1) * n.toInt()
                date = when (unit.lowercase()) {
                    "d" -> TimeDates.addDays(date, k)
                    "w" -> TimeDates.addDays(date, 7 * k)
                    "m" -> addMonths(date, k)
                    else -> addMonths(date, 12 * k)
                }
            }
            val ff = fmt?.jsTrim().orEmpty()
            when (key) {
                "title" -> o.title
                "date" -> f.format(date, ff.ifEmpty { df })
                "yesterday" -> f.format(TimeDates.addDays(o.date, -1), ff.ifEmpty { df })
                "tomorrow" -> f.format(TimeDates.addDays(o.date, 1), ff.ifEmpty { df })
                "time" -> if (ff.isNotEmpty()) timeFormat(o.time, ff) else timeFormat(o.time, tf)
                else -> m.value
            }
        }

    private fun addMonths(date: String, n: Int): String {
        val d = TimeDates.parseYmd(date) ?: return date
        val first = LocalDate.of(d.year, d.monthValue, 1).plusMonths(n.toLong())
        return TimeDates.ymd(first.withDayOfMonth(minOf(d.dayOfMonth, first.lengthOfMonth())))
    }

    private val TIME_TOKENS = Regex("HH|H|hh|h|mm|m|A|a")

    /** "14:05" in HH, H, hh, h, mm, A, a. */
    private fun timeFormat(hm: String, fmt: String): String {
        val parts = hm.split(":")
        val h = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val m = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val h12 = if (h % 12 == 0) 12 else h % 12
        return TIME_TOKENS.replace(fmt) { t ->
            when (t.value) {
                "HH" -> h.toString().padStart(2, '0')
                "H" -> h.toString()
                "hh" -> h12.toString().padStart(2, '0')
                "h" -> h12.toString()
                "mm" -> m.toString().padStart(2, '0')
                "m" -> m.toString()
                "A" -> if (h < 12) "AM" else "PM"
                else -> if (h < 12) "am" else "pm"
            }
        }
    }

    /** True when a template has Templater code. */
    fun hasTemplater(tpl: String): Boolean = Regex("""<%[\s\S]*?%>""").containsMatchIn(tpl)
}
