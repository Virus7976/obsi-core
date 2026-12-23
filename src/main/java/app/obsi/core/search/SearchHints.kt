package app.obsi.core.search

/** A filter a search box offers: its key, a short plain name, and what it can be. */
data class HintKey(
    val key: String,
    /** What it filters by, in this app: "Channel", "Author or site". */
    val label: String,
    /** What the key can be, best first. For `by:` the app's channels or authors; for `is:` its states. */
    val values: List<String> = emptyList(),
)

/** One hint: what the chip says, and the whole search after a tap on it. */
data class SearchHint(val label: String, val query: String, val detail: String = "")

/**
 * The quiet row of filter hints under a search box. It only has something to say once you type a colon (or
 * `>`/`<` for a length): before that, filters stay out of the way.
 *
 *  - `:` alone, or a key not finished (`b:`): the keys this box knows, with what each does.
 *  - `by:` `by:hub`: the values that fit, best first.
 *  - `>` `<`: a few common lengths.
 */
object SearchHints {
    const val MAX = 10

    /** The keys most boxes offer, with [labels] for the app's own names ("Channel"). */
    fun standard(
        byLabel: String,
        byValues: List<String>,
        tags: List<String>,
        isValues: List<String> = listOf(SearchQuery.NEW, SearchQuery.STARTED, SearchQuery.DONE, SearchQuery.UNREAD, SearchQuery.PINNED),
        hasValues: List<String> = listOf(SearchQuery.HIGHLIGHTS, SearchQuery.NOTES, SearchQuery.TAGS),
        inValues: List<String> = emptyList(),
        dates: Boolean = true,
        length: Boolean = true,
    ): List<HintKey> = buildList {
        if (byValues.isNotEmpty()) add(HintKey(SearchQuery.BY, byLabel, byValues))
        add(HintKey(SearchQuery.TAG, "Tag", tags))
        if (isValues.isNotEmpty()) add(HintKey(SearchQuery.IS, "State", isValues))
        if (hasValues.isNotEmpty()) add(HintKey(SearchQuery.HAS, "Has", hasValues))
        if (inValues.isNotEmpty()) add(HintKey(SearchQuery.IN, "Only", inValues))
        if (dates) {
            val dateValues = listOf("today", "yesterday", "7d", "30d", "week", "month", "year", "lastyear")
            add(HintKey(SearchQuery.AFTER, "Added after", dateValues))
            add(HintKey(SearchQuery.BEFORE, "Added before", dateValues))
        }
        if (length) add(HintKey(SearchQuery.LEN, "Length", listOf(">10m", ">20m", ">1h", "<5m", "<20m")))
    }

    /** [values] most used first, each once (case ignored), blanks out. For `by:` and `tag:` hints. */
    fun byCount(values: Iterable<String>, max: Int = 200): List<String> {
        val count = LinkedHashMap<String, Int>()
        val shown = HashMap<String, String>()
        for (v in values) {
            val t = v.trim().removePrefix("#")
            if (t.isEmpty()) continue
            val k = t.lowercase()
            count[k] = (count[k] ?: 0) + 1
            shown.putIfAbsent(k, t)
        }
        return count.entries.sortedByDescending { it.value }.take(max).map { shown.getValue(it.key) }
    }

    /** What a date value means, for the hint's small print. */
    fun dateWords(v: String): String = when (v) {
        "today" -> "Today"
        "yesterday" -> "Yesterday"
        "week" -> "This week"
        "month" -> "This month"
        "year" -> "This year"
        "lastyear" -> "Last year"
        "lastmonth" -> "Last month"
        "lastweek" -> "Last week"
        else -> Regex("^(\\d+)(d|w|mo|y)$").matchEntire(v)?.let { m ->
            val n = m.groupValues[1].toInt()
            val unit = when (m.groupValues[2]) { "d" -> "day"; "w" -> "week"; "mo" -> "month"; else -> "year" }
            "$n $unit${if (n == 1) "" else "s"} ago"
        } ?: ""
    }

    /** What a length value means: ">20m" is "Over 20 min". */
    fun lengthWords(v: String): String {
        val (op, sec) = SearchQuery.lengthOf(v) ?: return ""
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val span = when {
            h > 0 && m > 0 -> "$h h $m min"
            h > 0 -> "$h h"
            else -> "${maxOf(m, 1)} min"
        }
        return (if (op.startsWith(">")) "Over " else "Under ") + span
    }

    /** The hints for [query] as typed, with the cursor at its end. Empty when there is nothing to say. */
    fun hints(query: String, keys: List<HintKey>): List<SearchHint> {
        if (keys.isEmpty() || query.isEmpty() || query.last().isWhitespace()) return emptyList()
        val tokens = SearchQuery.tokens(query)
        val (last, range) = tokens.lastOrNull() ?: return emptyList()
        val head = query.substring(0, range.first)
        val not = last.length > 1 && last[0] == '-'
        val body = if (not) last.substring(1) else last
        val minus = if (not) "-" else ""
        val lenKey = keys.firstOrNull { it.key == SearchQuery.LEN }

        // A length: > or < starts it.
        if (lenKey != null && (body.startsWith(">") || body.startsWith("<"))) {
            val typed = body.lowercase()
            return lenKey.values.filter { it.startsWith(typed) && it != typed }
                .take(MAX).map { SearchHint(it, head + minus + it + " ", lengthWords(it)) }
        }
        val colon = body.indexOf(':')
        if (colon < 0) return emptyList()
        val keyTyped = body.substring(0, colon).lowercase()
        val valueTyped = body.substring(colon + 1).removePrefix("\"")
        val named = keys.filter { it.key != SearchQuery.LEN }
        val key = named.firstOrNull { it.key == keyTyped }
        if (key == null) {
            // ":" alone, or a key that is not one yet: offer the keys that start that way.
            val fits = named.filter { keyTyped.isEmpty() || it.key.startsWith(keyTyped) }
            val keyHints = fits.map { SearchHint(it.key + ":", head + minus + it.key + ":", it.label) }
            val lenHint = if (keyTyped.isEmpty() && lenKey != null) listOf(SearchHint(">20m", head + ">20m ", lenKey.label)) else emptyList()
            return (keyHints + lenHint).take(MAX)
        }
        return values(key, valueTyped).take(MAX).map { v ->
            val shown = if (v.any { it.isWhitespace() }) "\"$v\"" else v
            val detail = when (key.key) {
                SearchQuery.AFTER, SearchQuery.BEFORE -> dateWords(v)
                else -> ""
            }
            SearchHint(v, head + minus + key.key + ":" + shown + " ", detail)
        }
    }

    /** [key]'s values that fit [typed], best first: start of a word, then skipped letters or initials. */
    private fun values(key: HintKey, typed: String): List<String> {
        val all = key.values.distinctBy { it.lowercase() }
        if (typed.isBlank()) return all
        val word = Words.queryWords(typed).joinToString("")
        if (word.isEmpty()) return all
        return all.mapNotNull { v ->
            if (Words.fold(v).text.replace(" ", "") == word) return@mapNotNull null // already typed in full
            val f = Words.fuzzyName(v, word) ?: return@mapNotNull null
            v to f.score
        }.sortedByDescending { it.second }.map { it.first }
    }
}
