package app.obsi.core.time

/**
 * Front matter edited by line, never re-serialised. Only the lines of the keys we set change; every other
 * key, empty value, comment and the order stay byte for byte. (frontmatter.ts)
 *
 * A value reads as a String, a List<String> or a Map<String, String>.
 */
object TimeFrontmatter {
    /** [open, close] line indexes of the "---" fences, or null when the note has none. */
    fun fmRange(l: Lines): IntArray? {
        if (l.length == 0 || l[0].removePrefix("\uFEFF").jsTrimEnd() != "---") return null
        for (i in 1 until l.length) {
            val t = l[i].jsTrimEnd()
            if (t == "---" || t == "...") return intArrayOf(0, i)
        }
        return null
    }

    private val KEY = Regex("""^([^$WSC#'"\-?:][^:]*?|"[^"]*"|'[^']*')$WS*:(?=$WS|$)(.*)$""")
    private val QUOTED_KEY = Regex("""^(["'])(.*)\1$""")
    private fun unquoteKey(k: String) = QUOTED_KEY.find(k)?.groupValues?.get(2) ?: k

    private val INDENTED = Regex("""^$WS+[^$WSC]""")
    private val DASH = Regex("""^-($WS|$)""")
    private val INDENTED_OR_DASH = Regex("""^$WS+[^$WSC]|^-($WS|$)""")

    /** The line where key starts and how many lines its value takes (with an indented or "- " block). */
    private fun find(l: Lines, range: IntArray, key: String): IntArray? {
        for (i in range[0] + 1 until range[1]) {
            val m = KEY.find(l[i]) ?: continue
            if (unquoteKey(m.groupValues[1].jsTrim()) != key) continue
            var n = 1
            while (i + n < range[1]) {
                val nx = l[i + n]
                if (INDENTED.containsMatchIn(nx) || DASH.containsMatchIn(nx) ||
                    (nx.jsTrim() == "" && i + n + 1 < range[1] && INDENTED_OR_DASH.containsMatchIn(l[i + n + 1]))
                ) n++ else break
            }
            return intArrayOf(i, n)
        }
        return null
    }

    /** Splits "value  # comment" (a # after a space, outside quotes). */
    fun splitComment(v: String): Pair<String, String> {
        var q = ' '
        for (i in v.indices) {
            val c = v[i]
            if (q != ' ') {
                if (c == q) q = ' '
            } else if (c == '"' || c == '\'') q = c
            else if (c == '#' && (i == 0 || isJsSpace(v[i - 1]))) return v.substring(0, i).jsTrimEnd() to v.substring(i)
        }
        return v to ""
    }

    private fun isJsSpace(c: Char) = c.isWhitespace() || c == '\ufeff' || c == '\u00a0'

    private fun unquote(s: String): String {
        val t = s.jsTrim()
        if (t.length >= 2 && t[0] == '"' && t[t.length - 1] == '"') return t.substring(1, t.length - 1).replace("\\\"", "\"").replace("\\\\", "\\")
        if (t.length >= 2 && t[0] == '\'' && t[t.length - 1] == '\'') return t.substring(1, t.length - 1).replace("''", "'")
        return t
    }

    private fun splitFlow(s: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var q = ' '
        for (c in s) {
            if (q != ' ') {
                cur.append(c)
                if (c == q) q = ' '
            } else if (c == '"' || c == '\'') {
                q = c
                cur.append(c)
            } else if (c == ',') {
                out += cur.toString()
                cur.setLength(0)
            } else cur.append(c)
        }
        if (cur.toString().jsTrim().isNotEmpty()) out += cur.toString()
        return out.map { it.jsTrim() }.filter { it.isNotEmpty() }
    }

    private val BLOCK_ITEM = Regex("""^$WS*-$WS?(.*)$""")
    private val BLOCK_PAIR = Regex("""^$WS+([^:]+):$WS*(.*)$""")

    /** Reads a value: a scalar, a [flow, list], a { flow: map } or a block list. */
    fun parseValue(first: String, block: List<String> = emptyList()): Any {
        val v = splitComment(first).first.jsTrim()
        if (v.startsWith("[") && v.endsWith("]")) return splitFlow(v.substring(1, v.length - 1)).map(::unquote)
        if (v.startsWith("{") && v.endsWith("}")) {
            val o = LinkedHashMap<String, String>()
            for (p in splitFlow(v.substring(1, v.length - 1))) {
                val i = p.indexOf(':')
                if (i > 0) o[unquote(p.substring(0, i))] = unquote(p.substring(i + 1))
            }
            return o
        }
        if (v == "" && block.isNotEmpty()) {
            val items = block.map { BLOCK_ITEM.find(splitComment(it).first) }
            if (items.all { it != null }) return items.map { unquote(it!!.groupValues[1]) }
            val o = LinkedHashMap<String, String>()
            for (b in block) {
                val m = BLOCK_PAIR.find(splitComment(b).first)
                if (m != null) o[unquote(m.groupValues[1])] = unquote(m.groupValues[2])
            }
            return o
        }
        return unquote(v)
    }

    /** Every top-level key and its value. Keys with odd syntax are skipped, never guessed. */
    fun read(text: String): Map<String, Any> = read(Lines(text))

    fun read(l: Lines): Map<String, Any> {
        val r = fmRange(l)
        val out = LinkedHashMap<String, Any>()
        if (r == null) return out
        var i = r[0] + 1
        while (i < r[1]) {
            val m = KEY.find(l[i])
            if (m != null) {
                val key = unquoteKey(m.groupValues[1].jsTrim())
                val f = find(l, r, key)
                if (f != null && f[0] == i) {
                    out[key] = parseValue(m.groupValues[2], l.lines.subList(i + 1, i + f[1]).toList())
                    i += f[1] - 1
                }
            }
            i++
        }
        return out
    }

    fun getKey(text: String, key: String): Any? = read(text)[key]

    private val PLAIN = Regex("""^[^$WSC\-?:,\[\]\{\}#&*!|>'"%@`][^#]*$""")
    private val RESERVED = Regex("""^(true|false|yes|no|on|off|null|~|-?\d+(\.\d+)?)$""", RegexOption.IGNORE_CASE)
    private val TRAILING_SPACE = Regex("$WS$")
    private val FLOW_CHARS = Regex("""[,\[\]\{\}]""")

    /** A value as YAML text. Numbers stay numbers; strings are quoted only when they must be. */
    fun yamlText(v: Any): String = when (v) {
        is Int -> v.toString()
        is Long -> v.toString()
        is Double -> if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else (TimeDates.jsRound(v * 10) / 10.0).let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() }
        is Boolean -> if (v) "true" else "false"
        is List<*> -> "[" + v.joinToString(", ") { yamlText(it!!) } + "]"
        is Map<*, *> -> "{ " + v.entries.joinToString(", ") { "${yamlText(it.key!!)}: ${yamlText(it.value!!)}" } + " }"
        else -> {
            val s = v.toString()
            if (s == "") "\"\""
            else {
                val needs = !PLAIN.containsMatchIn(s) || s.contains(": ") || TRAILING_SPACE.containsMatchIn(s) || FLOW_CHARS.containsMatchIn(s) || s.endsWith(":") || RESERVED.containsMatchIn(s)
                if (needs) "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" else s
            }
        }
    }

    private val PLAIN_KEY = Regex("""^[\w\-.]+$""")

    /**
     * Sets key to an already-written YAML value. Changes only that key's lines; keeps a comment after a plain
     * value. Adds the key at the end of the front matter, and the front matter itself when there is none.
     * Returns true when the text changed.
     */
    fun setKey(l: Lines, key: String, valueText: String): Boolean {
        val k = if (PLAIN_KEY.matches(key)) key else yamlText(key)
        val r = fmRange(l)
        if (r == null) {
            // A byte order mark stays the first thing in the file, before the new front matter.
            val bom = l.length > 0 && l[0].startsWith("\uFEFF")
            if (bom) l[0] = l[0].substring(1)
            l.insert(0, (if (bom) "\uFEFF" else "") + "---", "$k: $valueText", "---")
            return true
        }
        val f = find(l, r, key)
        if (f == null) {
            l.insert(r[1], "$k: $valueText")
            return true
        }
        val (i, n) = f[0] to f[1]
        val m = KEY.find(l[i])!!
        val comment = if (n == 1) splitComment(m.groupValues[2]).second else ""
        val keyText = l[i].substring(0, l[i].indexOf(':'))
        val next = "$keyText: $valueText" + (if (comment.isNotEmpty()) " $comment" else "")
        if (n == 1 && l[i] == next) return false
        l[i] = next
        if (n > 1) l.remove(i + 1, n - 1)
        return true
    }

    /** Removes a key and its block. True when it was there. */
    fun removeKey(l: Lines, key: String): Boolean {
        val r = fmRange(l) ?: return false
        val f = find(l, r, key) ?: return false
        l.remove(f[0], f[1])
        return true
    }

    /** The top-level keys, in order. */
    fun keysOf(l: Lines): List<String> {
        val r = fmRange(l) ?: return emptyList()
        val out = ArrayList<String>()
        for (i in r[0] + 1 until r[1]) {
            val m = KEY.find(l[i])
            if (m != null) out += unquoteKey(m.groupValues[1].jsTrim())
        }
        return out
    }
}
