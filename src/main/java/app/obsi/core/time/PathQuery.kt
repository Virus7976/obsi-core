package app.obsi.core.time

/** What was typed in the picker: the words, and "-15" for "started 15 minutes ago". */
data class Query(val text: String, val minutesAgo: Int)

/** One row of the picker. [isNew] rows start a path that does not exist yet. */
data class PickRow(val path: String, val isNew: Boolean, val recent: Boolean)

/**
 * The picker's rules, with no Android in them (design §3.3): one search box, recents first when it is
 * empty, fuzzy per segment ("sch/ma"), keywords and old names too, and a "Start …" row that makes a new path.
 */
object PathQuery {
    private val AGO = Regex("""(?:^|\s)-(\d{1,3})(?:\s*m(?:in)?)?(?=\s|$)""")

    /** "school -15" or "-15 school": the words and 15. A bare "-15" is 15 minutes ago with no words. */
    fun parse(q: String): Query {
        val m = AGO.find(q) ?: return Query(q.trim(), 0)
        val n = m.groupValues[1].toInt().coerceIn(0, 24 * 60)
        val text = (q.substring(0, m.range.first) + " " + q.substring(m.range.last + 1)).trim().replace(Regex("""\s+"""), " ")
        return Query(text, n)
    }

    /**
     * The rows for a query. Empty: [recents], then every other known path in tree order. Typed: the matches,
     * best first (a recent path wins a tie), then "Start <path>" when no path has exactly that name.
     */
    fun rows(query: String, known: List<String>, recents: List<String>, rows: Map<String, PathRow>, max: Int = 40): List<PickRow> {
        val q = parse(query).text
        val recentKeys = recents.map { TimePaths.keyOf(it) }
        if (q.isEmpty()) {
            val rest = known.filter { TimePaths.keyOf(it) !in recentKeys }.sortedBy { it.lowercase() }
            return (recents.map { PickRow(it, false, true) } + rest.map { PickRow(it, false, false) }).take(max)
        }
        val all = (recents + known).distinctBy { TimePaths.keyOf(it) }
        val scored = all.mapNotNull { p ->
            val row = rows[TimePaths.keyOf(p)]
            val extra = row?.let { it.keywords + it.aliases }.orEmpty()
            val s = TimePaths.matchPath(q, p, extra)
            if (s <= 0) null else Triple(p, s + if (TimePaths.keyOf(p) in recentKeys) 0.5 else 0.0, TimePaths.keyOf(p) in recentKeys)
        }.sortedWith(compareByDescending<Triple<String, Double, Boolean>> { it.second }.thenBy { it.first.lowercase() })
        val out = scored.take(max).map { PickRow(it.first, false, it.third) }.toMutableList()
        val made = createFor(q, known)
        if (made.isNotEmpty() && all.none { TimePaths.keyOf(it) == TimePaths.keyOf(made) }) out += PickRow(made, true, false)
        return out
    }

    /**
     * The path a typed query would make: each level but the last becomes the known level it starts ("sch/ma/quiz"
     * → School/Math/Quiz when School/Math exists); a level that matches nothing is kept as typed.
     */
    fun createFor(query: String, known: List<String>): String {
        val parts = query.split("/").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) return ""
        val tree = known.flatMap { TimePaths.ancestors(it) }.distinctBy { TimePaths.keyOf(it) }
        var parent = ""
        val out = ArrayList<String>()
        parts.forEachIndexed { i, part ->
            val last = i == parts.size - 1
            val depth = out.size + 1
            val kids = tree.filter { TimePaths.segments(it).size == depth && (parent.isEmpty() || TimePaths.isUnder(it, parent)) }
            val exact = kids.firstOrNull { TimePaths.leafOf(it).equals(part, ignoreCase = true) }
            val prefix = kids.filter { TimePaths.leafOf(it).lowercase().startsWith(part.lowercase()) }
            val pick = exact ?: if (!last && prefix.size == 1) prefix[0] else null
            val seg = pick?.let { TimePaths.leafOf(it) } ?: part
            out += seg
            parent = out.joinToString("/")
        }
        return TimePaths.cleanPath(out.joinToString("/"))
    }
}
