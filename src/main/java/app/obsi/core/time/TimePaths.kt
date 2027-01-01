package app.obsi.core.time

import java.text.Normalizer

/**
 * Paths: "School/Math/Homework". One concept, like a nested tag. Segments split by "/", any depth; the tree
 * is the set of paths used plus the rows of the shared settings file. Paths compare without case. (paths.ts)
 */
object TimePaths {
    private val BAD = Regex("""[*\r\n^\[\]|]""")
    private val SPACES = Regex("$WS+")

    /** Tidies a typed path: trims each segment, drops empty ones and characters that would break a line. */
    fun cleanPath(p: String): String = p.replace(BAD, "")
        .split("/")
        .map { it.replace(SPACES, " ").jsTrim() }
        .filter { it.isNotEmpty() }
        .joinToString("/")

    fun keyOf(p: String): String = cleanPath(p).lowercase()

    fun segments(p: String): List<String> = cleanPath(p).split("/").filter { it.isNotEmpty() }

    /** "School/Math/Homework" → ["School", "School/Math", "School/Math/Homework"]. */
    fun ancestors(p: String): List<String> {
        val s = segments(p)
        return s.indices.map { s.subList(0, it + 1).joinToString("/") }
    }

    /** The path cut to depth levels ("School/Math/Homework", 1 → "School"). */
    fun atDepth(p: String, depth: Int): String = segments(p).take(maxOf(1, depth)).joinToString("/")

    fun parentOf(p: String): String = segments(p).dropLast(1).joinToString("/")

    fun leafOf(p: String): String = segments(p).lastOrNull().orEmpty()

    /** True when p is q or under q. */
    fun isUnder(p: String, q: String): Boolean {
        val a = keyOf(p)
        val b = keyOf(q)
        return a == b || a.startsWith("$b/")
    }

    /**
     * True when time on [entryPath] fills a plan block on [blockPath]: the same path, a path under it, or a path
     * whose row (or a parent's row) lists the block in "Counts for". A listed path X covers block B when B is X
     * or under X: "Cleaning" counting for "Daily tasks" fills a "Daily tasks/Morning" block too. [rows] is keyed
     * by [keyOf] of each row's path, like [TimeShared.readRows] turned into a map.
     */
    fun fillsBlock(entryPath: String, blockPath: String, rows: Map<String, PathRow>): Boolean {
        if (keyOf(blockPath).isEmpty() || keyOf(entryPath).isEmpty()) return false
        if (isUnder(entryPath, blockPath)) return true
        return ancestors(entryPath).any { a -> rows[keyOf(a)]?.countsFor?.any { x -> keyOf(x).isNotEmpty() && isUnder(blockPath, x) } == true }
    }

    private val MARKS = Regex("[\\u0300-\\u036f]")
    private val NOT_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val EDGE_DASH = Regex("^-+|-+$")

    /** A frontmatter key part: "School/Math" → "school-math", "Body Care" → "body-care". */
    fun slug(p: String): String = segments(p)
        .map { s -> Normalizer.normalize(s.lowercase(), Normalizer.Form.NFKD).replace(MARKS, "").replace(NOT_WORD, "-").replace(EDGE_DASH, "") }
        .filter { it.isNotEmpty() }
        .joinToString("-")

    // ------------------------------------------------------------ Colour

    private val HEX = Regex("^#?([0-9a-f]{6}|[0-9a-f]{3})$", RegexOption.IGNORE_CASE)

    fun normColour(c: String): String {
        val m = HEX.find(c.jsTrim()) ?: return ""
        var h = m.groupValues[1].lowercase()
        if (h.length == 3) h = h.map { "$it$it" }.joinToString("")
        return "#$h"
    }

    /** Mixes a colour toward white by t (0..1). */
    fun lighten(hex: String, t: Double): String {
        val c = normColour(hex)
        if (c.isEmpty()) return ""
        val n = c.substring(1).toInt(16)
        val ch = listOf((n shr 16) and 255, (n shr 8) and 255, n and 255).map { v -> TimeDates.jsRound(v + (255 - v) * t).toInt() }
        return "#" + ch.joinToString("") { it.toString(16).padStart(2, '0') }
    }

    /**
     * The colour of a path: its own, else the nearest ancestor's made lighter by 18% per level down.
     * "" when nothing up the tree has one (the view then uses the theme's accent).
     */
    fun colourOf(p: String, rows: Map<String, PathRow>): String {
        val anc = ancestors(p)
        for (i in anc.indices.reversed()) {
            val c = normColour(rows[anc[i].lowercase()]?.colour.orEmpty())
            if (c.isNotEmpty()) return if (i == anc.size - 1) c else lighten(c, minOf(0.6, 0.18 * (anc.size - 1 - i)))
        }
        return ""
    }

    // ------------------------------------------------------------ Matching (the picker)

    private val WORD_SPLIT = Regex("[${WSC}_-]+")
    private val QUERY_SPLIT = Regex("[$WSC/]+")

    /** How well a query word matches one segment: 0 none, higher is better. */
    private fun wordScore(q: String, seg: String): Int {
        val s = seg.lowercase()
        if (q.isEmpty()) return 1
        if (s == q) return 10
        if (s.startsWith(q)) return 8
        // The start of a word inside the segment ("work" in "Home Work").
        if (s.split(WORD_SPLIT).any { it.startsWith(q) }) return 6
        if (s.contains(q)) return 4
        var i = 0
        for (ch in s) if (i < q.length && ch == q[i]) i++
        return if (i == q.length) 2 else 0
    }

    /**
     * Fuzzy match per segment. "sch/ma" and "math hw" both find School/Math/Homework: each query word must
     * match a segment, in order, one segment per word. Extra words match keywords and old names too.
     * Returns a score (0 = no match); more exact and shallower wins.
     */
    fun matchPath(query: String, path: String, extra: List<String> = emptyList()): Double {
        val words = query.lowercase().split(QUERY_SPLIT).filter { it.isNotEmpty() }
        if (words.isEmpty()) return 1.0
        val segs = segments(path)
        var best = 0.0
        fun walk(wi: Int, si: Int, acc: Double) {
            if (wi == words.size) {
                best = maxOf(best, acc - (segs.size - si) * 0.5)
                return
            }
            for (j in si until segs.size) {
                val sc = wordScore(words[wi], segs[j])
                if (sc > 0) walk(wi + 1, j + 1, acc + sc - (j - si) * 0.25)
            }
        }
        walk(0, 0, 0.0)
        if (best > 0) return best
        val ex = extra.map { it.lowercase() }
        if (ex.isNotEmpty() && words.all { w -> ex.any { e -> wordScore(w, e) >= 4 } }) return 3.0
        return 0.0
    }
}

data class PathRow(
    val path: String,
    val colour: String = "",
    val goal: String = "",
    val keywords: List<String> = emptyList(),
    /** Old names that now count as this path. */
    val aliases: List<String> = emptyList(),
    val archived: Boolean = false,
    /** "Alongside" column: may run at the same time as another entry without counting as an overlap. */
    val alongside: Boolean = false,
    /** "Rate" column: money per hour, or null for none. */
    val rate: Double? = null,
    /** "Ask" column: always ask for this path's note and tags when it stops, whatever `ask-details` says. */
    val ask: Boolean = false,
    /** "Counts for" column: plan blocks this path also fills ("Cleaning" → "Daily tasks"). Its children too. */
    val countsFor: List<String> = emptyList(),
    /**
     * "Off the clock" column: true = off the clock (`yes`), false = counts (`no`), null = an empty cell, which
     * follows the parent path, and Sleep or Nap default to off. See [TimeOffClock].
     */
    val offClock: Boolean? = null,
) {
    companion object {
        fun empty(path: String) = PathRow(TimePaths.cleanPath(path))
    }
}

/** Resolves old names to new ones. A rename of a parent carries its children ("Old/Sub" → "New/Sub"). */
class Aliases(rows: List<PathRow> = emptyList()) {
    private val map = HashMap<String, String>()

    init {
        for (r in rows) for (a in r.aliases) if (TimePaths.cleanPath(a).isNotEmpty()) map[TimePaths.keyOf(a)] = TimePaths.cleanPath(r.path)
    }

    fun resolve(p: String): String {
        var cur = TimePaths.cleanPath(p)
        // A chain (a → b, b → c) resolves fully; a loop stops after a few steps.
        repeat(8) {
            val s = TimePaths.segments(cur)
            var hit = ""
            for (i in s.size downTo 1) {
                val to = map[s.subList(0, i).joinToString("/").lowercase()]
                if (to != null) {
                    hit = (listOf(to) + s.subList(i, s.size)).joinToString("/")
                    break
                }
            }
            if (hit.isEmpty() || TimePaths.keyOf(hit) == TimePaths.keyOf(cur)) return cur
            cur = hit
        }
        return cur
    }
}
