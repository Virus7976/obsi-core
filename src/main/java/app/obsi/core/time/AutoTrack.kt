package app.obsi.core.time

import app.obsi.core.ObsiApp

/**
 * Auto track: exact rules, written by you, that start or tag ObsiTime's timer from what you watch, read or hear
 * in the other Obsi apps. No AI and no guessing: a rule matches only on the words you wrote.
 *
 * The rules are a second table in the shared settings note `Obsi/ObsiTime/ObsiTime.md`, under `## Auto track`:
 *
 * ```
 * | When | Track as | Tags | On |
 * | ---- | -------- | ---- | -- |
 * | ObsiTube channel: Kurzgesagt | Learning/Science | educational | yes |
 * | ObsiRead site: wikipedia.org |  | wikipedia | yes |
 * ```
 *
 * No Android here: the rules, the matching and every decision are unit tested.
 */

/** One thing an Obsi app shows you now (or just stopped showing). Sent to ObsiTime on play, pause and a new item. */
data class Seen(
    val app: ObsiApp,
    val kind: Kind,
    /** The item's id in [app]: a video id, a lesson id, an article or book id. */
    val id: String,
    val title: String,
    /** The channel, course, author or site name. */
    val source: String,
    /** The page's host without "www.", for articles. "" when there is none. */
    val domain: String = "",
    /** The book's name, for a book or a passage in one. "" when it is not a book. */
    val book: String = "",
    /** The item's own tags in the app. */
    val tags: List<String> = emptyList(),
    /** True while it plays or you read it; false when it paused, ended or you left it. */
    val active: Boolean,
    /** When this was seen, in ms since 1970. */
    val at: Long,
) {
    enum class Kind { Video, Lesson, Article, Book, Listen }

    /**
     * True when [other] is the same thing seen: same app, kind and id. The kind counts, so reading an article
     * and hearing it read aloud are two things, each with its own play and pause.
     */
    fun same(other: Seen) = same(other.app, other.kind, other.id)

    fun same(app: ObsiApp, kind: Kind, id: String) = this.app == app && this.kind == kind && this.id == id
}

/** One Auto track rule: one row of the table. */
data class TrackRule(
    /** Its place in the table, from 0. A later row wins a tie. */
    val row: Int,
    /** Only this app's items, or any app's when null. */
    val app: ObsiApp?,
    /** Every one of these must match. */
    val match: Map<Field, String>,
    /** The path to track, or "" for a rule that only adds tags. */
    val path: String,
    val tags: List<String>,
    val on: Boolean = true,
) {
    /** What a rule can ask about. [label] is how the When column writes it. */
    enum class Field(val label: String, val score: Int) {
        Channel("channel", 30),
        Course("course", 30),
        Author("author", 30),
        Site("site", 30),
        Book("book", 60),
        TitleHas("title has", 40),
        Item("item", 100),
        Kind("kind", 10),
    }

    /** "ObsiTube title has: lecture; channel: MIT OpenCourseWare". */
    val whenText: String get() = AutoTrackText.whenText(app, match)
}

/** What Auto track keeps about an entry it started itself. */
data class AutoRun(
    /** The ObsiTime entry it started. Another entry running means you took over by hand. */
    val entryId: String,
    /** The rule (its [TrackRule.row]) that started or last kept it. */
    val ruleRow: Int,
    /** The item it follows (app, kind and id): when that item stops, the entry stops after the grace time. */
    val app: ObsiApp,
    val kind: Seen.Kind,
    val itemId: String,
    /** When the item stopped, while the grace time runs. Null while it plays. */
    val pausedAt: Long? = null,
)

/** What runs in ObsiTime now, as Auto track needs it. */
data class AutoRunning(val path: String, val entryId: String)

/** What ObsiTime should do about one [Seen]. */
sealed class AutoDecision {
    /** Nothing runs: start [path] with [tags]. Auto track then follows [follow]. */
    data class Start(val path: String, val tags: List<String>, val follow: AutoFollow) : AutoDecision()
    /**
     * Add [tags] (maybe none) to the running entry. When [follow] is set, Auto track follows that item from now
     * on (the entry is its own). When [hint] is set, the running entry was started by hand and the rule asks for
     * another path: say so quietly ("Auto track would track this as …"), never switch.
     */
    data class AddTags(val tags: List<String>, val follow: AutoFollow? = null, val hint: String? = null) : AutoDecision()
    /** End the entry Auto track started and start [path] with [tags]. Auto track then follows [follow]. */
    data class Switch(val path: String, val tags: List<String>, val follow: AutoFollow) : AutoDecision()
    /** The followed item stopped at [pausedAt]: keep running, and stop at [pausedAt] if nothing comes back by [atMs]. */
    data class Grace(val atMs: Long, val pausedAt: Long) : AutoDecision()
    /** It came back before the grace time ran out: forget the stop. Add [tags]; follow [follow] when set. */
    data class CancelGrace(val tags: List<String> = emptyList(), val follow: AutoFollow? = null) : AutoDecision()
    /** The grace time ran out: end the entry at [pausedAt], when the item stopped (not now). */
    data class StopAt(val pausedAt: Long) : AutoDecision()
    /** A hand-started entry and a rule with only another path to offer: say so quietly. */
    data class Hint(val path: String) : AutoDecision()
    object Nothing : AutoDecision() { override fun toString() = "Nothing" }
}

/** The item and rule Auto track follows after a decision. */
data class AutoFollow(val ruleRow: Int, val app: ObsiApp, val kind: Seen.Kind, val itemId: String)

object AutoTrack {
    /** How long a stopped item keeps its entry running, by default, in minutes. */
    const val GRACE_MIN = 5

    private val SPACES = Regex("$WS+")

    private fun norm(s: String) = s.jsTrim().replace(SPACES, " ").lowercase()

    /** "https://www.en.Wikipedia.org/wiki/x" → "en.wikipedia.org". */
    fun hostOf(s: String): String {
        var h = s.jsTrim().lowercase()
        h = h.substringAfter("://")
        h = h.substringBefore('/').substringBefore('?').substringBefore('#')
        h = h.substringAfterLast('@').substringBefore(':')
        h = h.trimEnd('.')
        return h.removePrefix("www.")
    }

    private fun bookOf(s: Seen) = s.book.ifBlank { if (s.kind == Seen.Kind.Book) s.title else "" }

    /** True when this one condition holds for [s]. */
    fun fieldMatches(field: TrackRule.Field, value: String, s: Seen): Boolean {
        val v = norm(value)
        if (v.isEmpty()) return false
        return when (field) {
            TrackRule.Field.Channel, TrackRule.Field.Course, TrackRule.Field.Author -> norm(s.source) == v
            TrackRule.Field.Site -> {
                val want = hostOf(value)
                val host = hostOf(s.domain)
                want.isNotEmpty() && host.isNotEmpty() && (host == want || host.endsWith(".$want"))
            }
            TrackRule.Field.Book -> norm(bookOf(s)) == v
            TrackRule.Field.TitleHas -> {
                val t = norm(s.title)
                v.split(' ').filter { it.isNotEmpty() }.all { t.contains(it) }
            }
            TrackRule.Field.Item -> s.id.jsTrim() == value.jsTrim()
            TrackRule.Field.Kind -> v == s.kind.name.lowercase() || v == s.kind.name.lowercase() + "s"
        }
    }

    /** How specific [r] is: the sum of its conditions, the app counting 10. */
    fun score(r: TrackRule): Int = (if (r.app != null) 10 else 0) + r.match.keys.sumOf { it.score }

    /** True when every condition of [r] holds for [s]. A rule with no condition at all matches nothing. */
    fun matches(r: TrackRule, s: Seen): Boolean {
        if (!r.on) return false
        if (r.app == null && r.match.isEmpty()) return false
        if (r.app != null && r.app != s.app) return false
        return r.match.all { (f, v) -> fieldMatches(f, v, s) }
    }

    /** The rule for [s]: the most specific one that matches; on a tie, the later row. Null when none does. */
    fun match(rules: List<TrackRule>, s: Seen): TrackRule? =
        rules.filter { matches(it, s) }.maxWithOrNull(compareBy<TrackRule>({ score(it) }, { it.row }))

    /** The other items playing or read now that match a rule with a path, best first. For [decide]'s fallback. */
    fun activeMatches(rules: List<TrackRule>, active: Collection<Seen>, except: Seen? = null): List<Pair<Seen, TrackRule>> =
        active.asSequence()
            .filter { it.active && (except == null || !it.same(except)) }
            .mapNotNull { s -> match(rules, s)?.takeIf { it.path.isNotEmpty() }?.let { s to it } }
            .sortedWith(compareByDescending<Pair<Seen, TrackRule>> { score(it.second) }.thenByDescending { it.second.row }.thenByDescending { it.first.at })
            .toList()

    private fun follow(r: TrackRule, s: Seen) = AutoFollow(r.row, s.app, s.kind, s.id)

    /**
     * What to do about [seen], matched to [rule] (from [match]; null when no rule matches it).
     *  - [running]: what ObsiTime runs now, or null.
     *  - [auto]: what Auto track keeps about the entry it started, or null. When the running entry is another one,
     *    you took over by hand, and it counts as started by hand.
     *  - [others]: the other active items that match a rule with a path ([activeMatches], without [seen]), so a
     *    stop falls back to one of them instead of the grace time.
     *
     * The rules: an entry you started by hand is never switched or stopped; Auto track only adds tags to it, and
     * hints at another path (not one on the same branch). An entry Auto track started follows its item: another
     * rule's path switches it, the same path or one under it only adds tags, and when the item stops it runs on
     * for [graceMin] minutes, then ends at the moment the item stopped.
     */
    fun decide(
        seen: Seen,
        rule: TrackRule?,
        running: AutoRunning?,
        auto: AutoRun?,
        others: List<Pair<Seen, TrackRule>>,
        nowMs: Long,
        graceMin: Int = GRACE_MIN,
    ): AutoDecision {
        val r = rule?.takeIf { it.on }
        // Nothing runs: only a rule with a path starts something.
        if (running == null) {
            if (!seen.active || r == null || r.path.isEmpty()) return AutoDecision.Nothing
            return AutoDecision.Start(r.path, r.tags, follow(r, seen))
        }
        val own = auto?.takeIf { it.entryId == running.entryId }
        // Started by hand (or taken over): tags only, and a hint for another path. A pause or stop does nothing.
        if (own == null) {
            if (!seen.active || r == null) return AutoDecision.Nothing
            // No hint when the two paths are on one branch: one is the other, or under it.
            val hint = r.path.takeIf { it.isNotEmpty() && !TimePaths.isUnder(it, running.path) && !TimePaths.isUnder(running.path, it) }
            return when {
                r.tags.isNotEmpty() -> AutoDecision.AddTags(r.tags, hint = hint)
                hint != null -> AutoDecision.Hint(hint)
                else -> AutoDecision.Nothing
            }
        }
        val sameItem = seen.same(own.app, own.kind, own.itemId)
        val waiting = own.pausedAt != null
        if (!seen.active) {
            if (!sameItem || waiting) return AutoDecision.Nothing
            return stopped(seen, running, others, nowMs, graceMin)
        }
        // Playing or read now.
        if (sameItem && (r == null || r.row == own.ruleRow)) return if (waiting) AutoDecision.CancelGrace() else AutoDecision.Nothing
        if (r == null) {
            // The same app and kind moved on to an item no rule knows: the followed item stopped.
            if (seen.app == own.app && seen.kind == own.kind && !waiting) return stopped(seen, running, others, nowMs, graceMin)
            return AutoDecision.Nothing
        }
        if (r.path.isEmpty()) {
            if (sameItem && waiting) return AutoDecision.CancelGrace(r.tags)
            return if (r.tags.isEmpty()) AutoDecision.Nothing else AutoDecision.AddTags(r.tags)
        }
        if (TimePaths.isUnder(r.path, running.path)) {
            return if (waiting) AutoDecision.CancelGrace(r.tags, follow(r, seen)) else AutoDecision.AddTags(r.tags, follow(r, seen))
        }
        return AutoDecision.Switch(r.path, r.tags, follow(r, seen))
    }

    /** The followed item stopped: another matching active item carries on, or the grace time starts. */
    private fun stopped(seen: Seen, running: AutoRunning, others: List<Pair<Seen, TrackRule>>, nowMs: Long, graceMin: Int): AutoDecision {
        val next = others.firstOrNull { (s, r) -> s.active && r.on && r.path.isNotEmpty() && !s.same(seen) }
        if (next != null) {
            val (s, r) = next
            return if (TimePaths.isUnder(r.path, running.path)) AutoDecision.AddTags(r.tags, follow(r, s))
            else AutoDecision.Switch(r.path, r.tags, follow(r, s))
        }
        val at = if (seen.at > 0) minOf(seen.at, nowMs) else nowMs
        return AutoDecision.Grace(at + graceMin.coerceAtLeast(0) * 60_000L, at)
    }

    /** At the grace time's end: stop the entry at the moment its item stopped, if it is still Auto track's and still waiting. */
    fun graceOver(auto: AutoRun?, running: AutoRunning?, nowMs: Long, graceMin: Int = GRACE_MIN): AutoDecision {
        if (auto == null) return AutoDecision.Nothing
        val paused = auto.pausedAt ?: return AutoDecision.Nothing
        if (running == null || running.entryId != auto.entryId) return AutoDecision.Nothing
        if (nowMs < paused + graceMin.coerceAtLeast(0) * 60_000L) return AutoDecision.Nothing
        return AutoDecision.StopAt(paused)
    }
}

/**
 * The Auto track table in the shared settings note, read and written by line like the path table
 * ([TimeShared.setRow]): a row at a time, on a fresh read, so the phone and the desktop rarely touch the same line.
 */
object AutoTrackText {
    const val HEADING = "## Auto track"
    private val HEAD = listOf("When", "Track as", "Tags", "On")
    private const val RULE_LINE = "| ---- | -------- | ---- | -- |"
    private val COLS = mapOf("when" to "when", "track as" to "path", "tags" to "tags", "on" to "on")

    private val ROW_START = Regex("""^$WS*\|""")
    private val RULE = Regex("""^$WS*\|?$WS*:?-{2,}""")
    private val HEADING_LINE = Regex("""^$WS*#{1,6}$WS+auto track$WS*#*$WS*$""", RegexOption.IGNORE_CASE)
    private val OFF = Regex("^(no|false|off|n|x|✗)$", RegexOption.IGNORE_CASE)
    private val TAG_SPLIT = Regex("[$WSC,]+")
    private val SPACES = Regex("$WS+")

    private class Table(val head: Int, val cols: List<String?>, val first: Int, val last: Int)

    /** The first table whose header has a "When" column. The path table never has one, so they never mix. */
    private fun findTable(l: Lines): Table? {
        for (i in 0 until l.length - 1) {
            if (!ROW_START.containsMatchIn(l[i])) continue
            val head = TimeShared.cells(l[i]).map { COLS[it.lowercase()] }
            if ("when" !in head || "path" !in head || !RULE.containsMatchIn(l[i + 1])) continue
            var last = i + 1
            while (last + 1 < l.length && ROW_START.containsMatchIn(l[last + 1])) last++
            return Table(i, head, i + 2, last)
        }
        return null
    }

    /** "#Bible, faith" → [Bible, faith]. */
    fun tagsOf(s: String): List<String> =
        s.split(TAG_SPLIT).map { it.jsTrim().trimStart('#') }.filter { it.isNotEmpty() }.distinct()

    /** "ObsiTube title has: lecture; channel: MIT" → (Tube, {TitleHas: lecture, Channel: MIT}). Null when it does not read. */
    fun parseWhen(text: String): Pair<ObsiApp?, Map<TrackRule.Field, String>>? {
        var rest = text.jsTrim()
        var app: ObsiApp? = null
        for (a in ObsiApp.entries) {
            if (rest.equals(a.title, ignoreCase = true) || rest.startsWith(a.title + " ", ignoreCase = true)) {
                app = a
                rest = rest.substring(a.title.length).jsTrim()
                break
            }
        }
        val match = LinkedHashMap<TrackRule.Field, String>()
        for (part in rest.split(';')) {
            val p = part.jsTrim()
            if (p.isEmpty()) continue
            val colon = p.indexOf(':')
            if (colon <= 0) return null
            val key = p.substring(0, colon).jsTrim().replace(SPACES, " ").lowercase()
            val value = p.substring(colon + 1).jsTrim()
            val field = TrackRule.Field.entries.firstOrNull { it.label == key }
                ?: if (key == "title") TrackRule.Field.TitleHas else null
            if (field == null || value.isEmpty()) return null
            match[field] = value
        }
        if (app == null && match.isEmpty()) return null
        return app to match
    }

    /** The When column for [app] and [match], in the order the fields are listed. */
    fun whenText(app: ObsiApp?, match: Map<TrackRule.Field, String>): String {
        val parts = TrackRule.Field.entries.mapNotNull { f -> match[f]?.let { "${f.label}: ${it.jsTrim()}" } }.joinToString("; ")
        return listOfNotNull(app?.title, parts.ifEmpty { null }).joinToString(" ")
    }

    private fun ruleOf(line: String, cols: List<String?>, row: Int): TrackRule? {
        val c = TimeShared.cells(line)
        var whenCell = ""
        var path = ""
        var tags = emptyList<String>()
        var on = true
        cols.forEachIndexed { i, k ->
            val v = c.getOrElse(i) { "" }.jsTrim()
            when (k) {
                "when" -> whenCell = v
                "path" -> path = TimePaths.cleanPath(v)
                "tags" -> tags = tagsOf(v)
                "on" -> on = !OFF.matches(v)
            }
        }
        val (app, match) = parseWhen(whenCell) ?: return null
        if (path.isEmpty() && tags.isEmpty()) return null
        return TrackRule(row, app, match, path, tags, on)
    }

    fun readRules(text: String): List<TrackRule> = readRules(Lines(text))

    /** Every rule that reads, in table order. A row that does not read is skipped (and kept in the note). */
    fun readRules(l: Lines): List<TrackRule> {
        val t = findTable(l) ?: return emptyList()
        val out = ArrayList<TrackRule>()
        for (i in t.first..t.last) {
            ruleOf(l[i], t.cols, i - t.first)?.let { out += it }
        }
        return out
    }

    private fun esc(s: String) = s.replace("|", "\\|")

    private fun rowText(r: TrackRule, cols: List<String?>, old: List<String>): String {
        val out = cols.mapIndexed { i, k ->
            when (k) {
                "when" -> esc(r.whenText)
                "path" -> esc(TimePaths.cleanPath(r.path))
                "tags" -> esc(r.tags.joinToString(" "))
                "on" -> if (r.on) "yes" else "no"
                else -> old.getOrElse(i) { "" }
            }
        }
        return "| " + out.joinToString(" | ") + " |"
    }

    /** Two rules with the same app and conditions are the same rule. */
    fun keyOf(app: ObsiApp?, match: Map<TrackRule.Field, String>): String =
        (app?.name ?: "*") + "\u001f" + TrackRule.Field.entries.mapNotNull { f -> match[f]?.let { f.name + "=" + it.jsTrim().lowercase() } }.joinToString("\u001f")

    private fun keyOf(r: TrackRule) = keyOf(r.app, r.match)

    /** Adds the heading and an empty table at the end of the note. */
    private fun addTable(l: Lines): Table {
        var n = l.length
        while (n > 0 && l[n - 1].jsTrim() == "") n--
        val add = ArrayList<String>()
        // Under its own heading, unless the note has one already with nothing but blank lines after it.
        if (n == 0 || !HEADING_LINE.matches(l[n - 1])) {
            if (n > 0) add += ""
            add += HEADING
        }
        add += ""
        add += "| " + HEAD.joinToString(" | ") + " |"
        add += RULE_LINE
        l.insert(n, add)
        return findTable(l)!!
    }

    /**
     * Writes [rule]: replaces the row of [replacing] (by its When; [rule] itself when null), or adds it at the end
     * of the table. Adds the heading and table when there are none.
     */
    fun setRule(l: Lines, rule: TrackRule, replacing: TrackRule? = null) {
        val t = findTable(l) ?: addTable(l)
        val key = keyOf(replacing ?: rule)
        for (i in t.first..t.last) {
            val r = ruleOf(l[i], t.cols, i - t.first) ?: continue
            if (keyOf(r) == key) {
                val next = rowText(rule, t.cols, TimeShared.cells(l[i]))
                if (next != l[i]) l[i] = next
                return
            }
        }
        l.insert(t.last + 1, rowText(rule, t.cols, emptyList()))
    }

    /** Removes [rule]'s row (found by its When). */
    fun removeRule(l: Lines, rule: TrackRule): Boolean {
        val t = findTable(l) ?: return false
        val key = keyOf(rule)
        for (i in t.first..t.last) {
            val r = ruleOf(l[i], t.cols, i - t.first) ?: continue
            if (keyOf(r) == key) {
                l.remove(i)
                return true
            }
        }
        return false
    }
}
