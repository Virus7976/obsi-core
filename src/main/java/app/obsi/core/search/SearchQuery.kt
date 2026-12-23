package app.obsi.core.search

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/**
 * One filter typed into a search box: `by:huberman`, `-is:done`, `tag:"deep work"`, `>20m`.
 * [range] is where it sits in the typed text, so the box can colour it.
 */
data class SearchFilter(val key: String, val value: String, val not: Boolean, val range: IntRange)

/**
 * A search with its hidden filters taken out. Every Obsi search box reads the same filters, so they work the
 * same everywhere. Nothing shows them until you type a colon (see [SearchHints]); a filter that does not make
 * sense in an app is simply not offered there.
 *
 *  - `by:name`        channel, author or site. Several words: `by:"jordan peterson"`, or skipped letters `by:jbp`.
 *  - `tag:name`       a tag or category. `#name` keeps working too, as the boxes always did.
 *  - `is:done`        also `is:new` (never opened), `is:started`, `is:unread` (not done), `is:pinned`.
 *  - `has:highlights` also `has:notes`, `has:tags`.
 *  - `before:2024-03` `after:7d`  a date (year, month, day), a word (today, yesterday, week, month, year)
 *                     or a time back (`3d`, `2w`, `6mo`, `1y`). Both count from the start of that day.
 *  - `>20m` `<1h30m`  length. A bare number is minutes. `>=` and `<=` work too.
 *  - `in:highlights`  only one kind of result.
 *  - `-word`          leaves out what has the word. `-is:done`, `-tag:x`, `-by:x` turn any filter round.
 *
 * Only known keys are filters: "Ratio: 3:2" and "10:30" stay plain words.
 */
class SearchQuery private constructor(
    /** What was typed. */
    val raw: String,
    /** The words left for matching, filters taken out. */
    val text: String,
    val filters: List<SearchFilter>,
    /** Words typed with a minus in front, folded: leave out what has them. */
    val notWords: List<String>,
    private val now: Long,
    private val zone: ZoneId,
) {
    /** A filter with something in it. A key with no value yet (`by:` while typing) narrows nothing. */
    val active: List<SearchFilter> get() = filters.filter { it.value.isNotEmpty() }

    val hasFilters: Boolean get() = active.isNotEmpty() || notWords.isNotEmpty()

    /** Nothing to search for and nothing to narrow by. */
    val isEmpty: Boolean get() = text.isBlank() && !hasFilters

    fun values(key: String): List<String> = active.filter { it.key == key && !it.not }.map { it.value }
    fun notValues(key: String): List<String> = active.filter { it.key == key && it.not }.map { it.value }
    fun has(key: String): Boolean = active.any { it.key == key }

    /** True when every `by:` value is one of [names] and no `-by:` value is. Blank names are skipped. */
    fun byOk(vararg names: String): Boolean {
        val pos = values(BY)
        val neg = notValues(BY)
        if (pos.isEmpty() && neg.isEmpty()) return true
        val real = names.filter { it.isNotBlank() }
        return pos.all { p -> real.any { nameMatches(it, p) } } && neg.none { p -> real.any { nameMatches(it, p) } }
    }

    /** True when every `tag:` value is one of [tags] (a word of it, from its start) and no `-tag:` value is. */
    fun tagsOk(tags: Collection<String>): Boolean {
        val pos = values(TAG)
        val neg = notValues(TAG)
        if (pos.isEmpty() && neg.isEmpty()) return true
        val folded = tags.filter { it.isNotBlank() }.map { Words.fold(it.removePrefix("#")) }
        fun hit(v: String): Boolean {
            val words = Words.queryWords(v.removePrefix("#"))
            return words.isNotEmpty() && folded.any { f -> words.all { f.startsWord(it) } }
        }
        return pos.all(::hit) && neg.none(::hit)
    }

    /**
     * `is:` filters against what an item is. [flags] maps the names this app knows ([DONE], [NEW], [STARTED],
     * [PINNED], [UNREAD], or its own) to true or false. A name the app does not know fails, so a typo shows
     * nothing instead of everything: the hint row only offers the known ones.
     */
    fun isOk(flags: Map<String, Boolean>): Boolean = flagsOk(IS, flags)

    /** `has:` filters, the same way as [isOk], with [HIGHLIGHTS], [NOTES], [TAGS] or the app's own names. */
    fun hasOk(flags: Map<String, Boolean>): Boolean = flagsOk(HAS, flags)

    private fun flagsOk(key: String, flags: Map<String, Boolean>): Boolean {
        for (f in active) {
            if (f.key != key) continue
            val name = canonical(key, f.value)
            val v = flags[name] ?: return false
            if (v == f.not) return false
        }
        return true
    }

    /** `before:` and `after:` against a time in ms. A missing time (0) fails when there is a date filter. */
    fun timeOk(ms: Long): Boolean {
        val after = active.filter { it.key == AFTER }
        val before = active.filter { it.key == BEFORE }
        if (after.isEmpty() && before.isEmpty()) return true
        if (ms <= 0) return false
        for (f in after) {
            val at = dateStart(f.value) ?: continue
            if ((ms >= at) == f.not) return false
        }
        for (f in before) {
            val at = dateStart(f.value) ?: continue
            if ((ms < at) == f.not) return false
        }
        return true
    }

    /** True when the date filters can all be read. A wrong date ("after:soon") is ignored by [timeOk]; the box can say so. */
    val badDates: List<SearchFilter> get() = active.filter { (it.key == AFTER || it.key == BEFORE) && dateStart(it.value) == null }

    /** `>20m` and the like against a length in seconds. An unknown length (0 or less) fails when there is one. */
    fun lengthOk(sec: Int): Boolean {
        val lens = active.filter { it.key == LEN }
        if (lens.isEmpty()) return true
        if (sec <= 0) return false
        for (f in lens) {
            val (op, limit) = lengthOf(f.value) ?: continue
            val ok = when (op) { ">" -> sec > limit; ">=" -> sec >= limit; "<" -> sec < limit; else -> sec <= limit }
            if (ok == f.not) return false
        }
        return true
    }

    /** `in:` against a kind of result, by its plain name ("highlights", "videos"). No `in:` lets every kind in. */
    fun inOk(vararg names: String): Boolean {
        val pos = values(IN).map { canonical(IN, it) }
        val neg = notValues(IN).map { canonical(IN, it) }
        val mine = names.map { canonical(IN, it) }
        return (pos.isEmpty() || pos.any { it in mine }) && neg.none { it in mine }
    }

    /** True when none of the `-word` words is in any of [fields] (folded, as a word or the start of one). */
    fun notWordsOk(vararg fields: String): Boolean {
        if (notWords.isEmpty()) return true
        val folded = fields.filter { it.isNotBlank() }.map { Words.fold(it) }
        return notWords.none { w -> folded.any { it.startsWord(w) } }
    }

    /**
     * Every filter at once for one saved item, the way the Obsi libraries keep them: who made it, its tags, done
     * or [opened] (started), pinned, with highlights or notes, when it was added ([time], ms), how long it is
     * ([lengthSec]) and the [words] a `-word` must not be in (its title, author and tags).
     */
    fun keeps(
        by: List<String>,
        tags: List<String>,
        done: Boolean,
        opened: Boolean,
        pinned: Boolean,
        highlights: Boolean,
        notes: Boolean,
        time: Long,
        lengthSec: Int,
        words: List<String>,
    ): Boolean {
        if (!hasFilters) return true
        return byOk(*by.toTypedArray()) && tagsOk(tags) &&
            isOk(mapOf(DONE to done, NEW to (!done && !opened), STARTED to (!done && opened), UNREAD to !done, PINNED to pinned)) &&
            hasOk(mapOf(HIGHLIGHTS to highlights, NOTES to notes, TAGS to tags.any { it.isNotBlank() })) &&
            timeOk(time) && lengthOk(lengthSec) && notWordsOk(*words.toTypedArray())
    }

    /** True when the only filters are `in:` ones (and `-word`s): lists with no states, like playlists, still show. */
    val onlyKinds: Boolean get() = active.all { it.key == IN }

    /** When `before:`/`after:` [value] starts, in ms, or null when it cannot be read. */
    fun dateStart(value: String): Long? = parseDate(value, now, zone)?.atStartOfDay(zone)?.toInstant()?.toEpochMilli()

    /** The typed text with one filter taken out, tidy: for an x on a filter, or Undo. */
    fun without(f: SearchFilter): String = (raw.substring(0, f.range.first) + raw.substring(f.range.last + 1)).replace(Regex("\\s{2,}"), " ").trim()

    override fun toString(): String = "SearchQuery(text=$text, filters=$filters, not=$notWords)"

    companion object {
        const val BY = "by"
        const val TAG = "tag"
        const val IS = "is"
        const val HAS = "has"
        const val BEFORE = "before"
        const val AFTER = "after"
        const val IN = "in"
        /** A length filter, typed as `>20m`. */
        const val LEN = "len"

        const val DONE = "done"
        const val NEW = "new"
        const val STARTED = "started"
        const val UNREAD = "unread"
        const val PINNED = "pinned"
        const val HIGHLIGHTS = "highlights"
        const val NOTES = "notes"
        const val TAGS = "tags"

        /** The keys a box reads unless it says otherwise. */
        val ALL_KEYS = setOf(BY, TAG, IS, HAS, BEFORE, AFTER, IN, LEN)

        /** Other words people type for the same thing. */
        private val SYNONYMS = mapOf(
            IS to mapOf(
                "watched" to DONE, "read" to DONE, "finished" to DONE, "complete" to DONE, "completed" to DONE,
                "unwatched" to UNREAD, "todo" to UNREAD, "notdone" to UNREAD, "open" to UNREAD,
                "unopened" to NEW, "fresh" to NEW,
                "inprogress" to STARTED, "reading" to STARTED, "watching" to STARTED, "partway" to STARTED,
                "pin" to PINNED, "starred" to PINNED, "star" to PINNED,
            ),
            HAS to mapOf(
                "highlight" to HIGHLIGHTS, "hl" to HIGHLIGHTS, "marks" to HIGHLIGHTS, "mark" to HIGHLIGHTS, "clips" to HIGHLIGHTS, "clip" to HIGHLIGHTS,
                "note" to NOTES, "tag" to TAGS,
            ),
            IN to mapOf(
                "highlight" to HIGHLIGHTS, "hl" to HIGHLIGHTS, "video" to "videos", "article" to "articles", "playlist" to "playlists",
                "channel" to "channels", "course" to "courses", "file" to "files", "transcript" to "text", "transcripts" to "text",
                "lesson" to "lessons", "book" to "books", "folder" to "folders", "podcast" to "podcasts", "note" to "notes",
            ),
        )

        /** [value] of [key] as the name the apps use: "watched" is [DONE], "hl" is [HIGHLIGHTS]. */
        fun canonical(key: String, value: String): String {
            val v = Words.fold(value).text.replace(" ", "")
            return SYNONYMS[key]?.get(v) ?: v
        }

        private val lenRe = Regex("^(>=|<=|>|<)((?:\\d+h)?(?:\\d+m(?:in)?)?(?:\\d+s)?|\\d+(?::\\d{1,2}){0,2})$", RegexOption.IGNORE_CASE)

        /** The longest length a filter takes: 10,000 hours. Anything longer is not a length someone means. */
        const val MAX_LENGTH_SEC = 10_000L * 3600

        /** `>20m` read as (">", 1200). Null when it is not a length, or is absurdly long (more than [MAX_LENGTH_SEC]). */
        fun lengthOf(token: String): Pair<String, Int>? {
            val m = lenRe.matchEntire(token.trim()) ?: return null
            val op = m.groupValues[1]
            val body = m.groupValues[2].lowercase()
            if (body.isEmpty()) return null
            // Long all the way, each step checked, so a huge number can neither crash nor wrap round.
            fun part(digits: String): Long? = if (digits.length > 12) null else digits.toLongOrNull()?.takeIf { it <= MAX_LENGTH_SEC }
            val sec: Long = when {
                body.contains(':') -> {
                    var acc = 0L
                    for (p in body.split(':')) { acc = acc * 60 + (part(p) ?: return null); if (acc > MAX_LENGTH_SEC) return null }
                    if (body.count { it == ':' } == 1) acc * 60 else acc // 1:30 is an hour and a half; 1:30:00 the same
                }
                body.all { it.isDigit() } -> (part(body) ?: return null) * 60
                else -> {
                    var total = 0L
                    for (p in Regex("(\\d+)(h|min|m|s)").findAll(body)) {
                        val n = part(p.groupValues[1]) ?: return null
                        total += when (p.groupValues[2]) { "h" -> n * 3600; "s" -> n; else -> n * 60 }
                        if (total > MAX_LENGTH_SEC) return null
                    }
                    total
                }
            }
            return if (sec in 1..MAX_LENGTH_SEC) op to sec.toInt() else null
        }

        /** A date as typed, or null. */
        fun parseDate(value: String, now: Long, zone: ZoneId): LocalDate? {
            val v = value.trim().lowercase()
            if (v.isEmpty()) return null
            val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            when (v) {
                "today", "now" -> return today
                "yesterday" -> return today.minusDays(1)
                "week", "thisweek" -> return today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                "month", "thismonth" -> return today.withDayOfMonth(1)
                "year", "thisyear" -> return today.withDayOfYear(1)
                "lastweek" -> return today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1)
                "lastmonth" -> return today.withDayOfMonth(1).minusMonths(1)
                "lastyear" -> return today.withDayOfYear(1).minusYears(1)
            }
            Regex("^(\\d+)(d|w|mo|m|y)$").matchEntire(v)?.let { m ->
                val n = m.groupValues[1].toLongOrNull() ?: return null
                if (n > 100_000) return null
                return when (m.groupValues[2]) {
                    "d" -> today.minusDays(n)
                    "w" -> today.minusWeeks(n)
                    "y" -> today.minusYears(n)
                    else -> today.minusMonths(n)
                }
            }
            val parts = v.split('-', '/', '.').filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.size > 3 || parts.any { p -> p.any { !it.isDigit() } }) return null
            val y = parts[0].toIntOrNull() ?: return null
            if (parts[0].length != 4) return null
            val mo = parts.getOrNull(1)?.toIntOrNull() ?: 1
            val d = parts.getOrNull(2)?.toIntOrNull() ?: 1
            return runCatching { LocalDate.of(y, mo, d) }.getOrNull()
        }

        private fun nameMatches(name: String, value: String): Boolean {
            val words = Words.queryWords(value)
            if (words.isEmpty()) return true
            val f = Words.fold(name)
            if (words.all { f.startsWord(it) }) return true
            // Skipped letters and initials ("jbp" for Jordan B Peterson) for one short word.
            return Words.fuzzyName(name, words.joinToString("")) != null && (words.size == 1)
        }

        /**
         * Reads [raw]. [keys] are the filters this box knows; anything else stays a plain word.
         * [now] and [zone] are only for dates, and are here so a test can fix them.
         */
        fun parse(
            raw: String,
            keys: Set<String> = ALL_KEYS,
            now: Long = System.currentTimeMillis(),
            zone: ZoneId = ZoneId.systemDefault(),
        ): SearchQuery {
            val filters = ArrayList<SearchFilter>()
            val notWords = ArrayList<String>()
            val left = StringBuilder()
            for ((token, range) in tokens(raw)) {
                val not = token.length > 1 && token[0] == '-'
                val body = if (not) token.substring(1) else token
                val colon = body.indexOf(':')
                if (colon > 0) {
                    val key = body.substring(0, colon).lowercase()
                    if (key in keys && key != LEN) {
                        filters += SearchFilter(key, unquote(body.substring(colon + 1)), not, range)
                        continue
                    }
                }
                if (LEN in keys && (body.startsWith(">") || body.startsWith("<")) && lengthOf(body) != null) {
                    filters += SearchFilter(LEN, body, not, range)
                    continue
                }
                if (not) {
                    val w = Words.queryWords(body)
                    if (w.isNotEmpty()) { notWords += w; continue }
                }
                if (left.isNotEmpty()) left.append(' ')
                left.append(token)
            }
            return SearchQuery(raw, left.toString(), filters, notWords, now, zone)
        }

        /** The words of [raw] with where each is. A quoted part (`by:"two words"`) is one word. */
        fun tokens(raw: String): List<Pair<String, IntRange>> {
            val out = ArrayList<Pair<String, IntRange>>()
            var i = 0
            while (i < raw.length) {
                while (i < raw.length && raw[i].isWhitespace()) i++
                if (i >= raw.length) break
                val start = i
                var quoted = false
                while (i < raw.length && (quoted || !raw[i].isWhitespace())) {
                    if (raw[i] == '"') quoted = !quoted
                    i++
                }
                out += raw.substring(start, i) to (start until i)
            }
            return out
        }

        private fun unquote(v: String): String = v.trim().removePrefix("\"").removeSuffix("\"").trim()
    }
}

/** Small nudges every Obsi search adds to a word match, so equal matches come out in a useful order. */
object SearchRank {
    private const val DAY = 86_400_000.0

    /**
     * Up to [points] for something touched lately: full today, half after about two weeks, near nothing after a
     * few months. A tiebreak, never strong enough to lift a weak match over a strong one.
     */
    fun recency(ms: Long, now: Long = System.currentTimeMillis(), points: Double = 12.0): Double {
        if (ms <= 0) return 0.0
        val days = ((now - ms) / DAY).coerceAtLeast(0.0)
        return points / (1.0 + days / 14.0)
    }
}
