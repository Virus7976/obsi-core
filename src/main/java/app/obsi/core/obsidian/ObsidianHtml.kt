package app.obsi.core.obsidian

/**
 * An Obsidian note as simple HTML for a reader: the way Obsidian shows it, not the raw text.
 * The properties block at the top is left out. Pictures put in with ![[name]] come from [picture]. Links show
 * their words, tables and callouts are drawn, and a Mermaid flowchart shows as its steps with arrows.
 */
object ObsidianHtml {
    private val images = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "svg", "avif", "heic")

    /** The file names a note puts in with ![[...]], like "heart.png". Only pictures. */
    fun embeds(src: String): List<String> = Regex("!\\[\\[([^\\]|#]+)(?:[#|][^\\]]*)?]]").findAll(src)
        .map { it.groupValues[1].trim() }
        .filter { it.substringAfterLast('.', "").lowercase() in images }
        .distinct().toList()

    /** The Excalidraw drawings a note puts in with ![[...]], like "Plan.excalidraw" or "Plan.excalidraw.md". */
    fun drawings(src: String): List<String> = Regex("!\\[\\[([^\\]|#]+)(?:[#|][^\\]]*)?]]").findAll(src)
        .map { it.groupValues[1].trim() }
        .filter { isDrawing(it) }
        .distinct().toList()

    fun isDrawing(name: String): Boolean = name.lowercase().let { it.endsWith(".excalidraw") || it.endsWith(".excalidraw.md") }

    fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Takes the properties block off the top, when there is one. */
    fun body(src: String): String {
        val text = src.replace("\r\n", "\n").removePrefix("\uFEFF")
        if (!text.startsWith("---\n")) return text
        val end = Regex("\n(---|\\.\\.\\.)[ \\t]*(\n|$)").find(text, 4) ?: return text
        return text.substring(end.range.last + 1)
    }

    /**
     * The note as HTML. [picture] gives the address of a picture the note puts in, by its name, or null when it is
     * not found: then its name shows instead.
     */
    fun render(src: String, picture: (String) -> String? = { null }): String {
        val lines = body(src).replace(Regex("%%[\\s\\S]*?%%"), "").split("\n")
        val out = StringBuilder()
        var i = 0
        fun inline(s: String) = inlineHtml(s, picture)
        while (i < lines.size) {
            val raw = lines[i]
            val line = raw.trimEnd()
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("```") || trimmed.startsWith("~~~") -> {
                    val fence = trimmed.take(3)
                    val lang = trimmed.drop(3).trim().lowercase()
                    val code = ArrayList<String>()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith(fence)) { code += lines[i]; i++ }
                    i++
                    if (lang == "mermaid") out.append(mermaid(code) ?: "<pre>" + esc(code.joinToString("\n")) + "</pre>")
                    else out.append("<pre>").append(esc(code.joinToString("\n"))).append("</pre>")
                    continue
                }
                trimmed.startsWith("$$") -> {
                    // Maths: shown as it is written.
                    val math = ArrayList<String>()
                    val first = trimmed.removePrefix("$$")
                    if (first.trimEnd().endsWith("$$") && first.length > 2) { out.append("<pre>").append(esc(first.removeSuffix("$$"))).append("</pre>"); i++; continue }
                    if (first.isNotBlank()) math += first
                    i++
                    while (i < lines.size && !lines[i].trim().startsWith("$$")) { math += lines[i]; i++ }
                    i++
                    out.append("<pre>").append(esc(math.joinToString("\n"))).append("</pre>")
                    continue
                }
                line.isBlank() -> { i++; continue }
                Regex("^\\s{0,3}([-*_])(\\s*\\1){2,}\\s*$").matches(line) -> { out.append("<hr>"); i++; continue }
                Regex("^#{1,6}\\s").containsMatchIn(trimmed) -> {
                    val n = trimmed.takeWhile { it == '#' }.length
                    out.append("<h$n>").append(inline(trimmed.drop(n).trim().trimEnd('#').trim())).append("</h$n>")
                    i++; continue
                }
                trimmed.startsWith("|") -> {
                    val rows = ArrayList<String>()
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) { rows += lines[i].trim(); i++ }
                    out.append(table(rows, ::inline))
                    continue
                }
                trimmed.startsWith(">") -> {
                    val inner = ArrayList<String>()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                        inner += lines[i].trimStart().removePrefix(">").removePrefix(" ")
                        i++
                    }
                    out.append("<blockquote>")
                    val head = Regex("^\\[!([^\\]]+)][+-]?\\s*(.*)$").find(inner.firstOrNull()?.trim().orEmpty())
                    if (head != null) {
                        val title = head.groupValues[2].ifBlank { head.groupValues[1].replaceFirstChar { it.uppercase() } }
                        // The title on the first line of the box, so a reader shows one box, not two.
                        val rest = render(inner.drop(1).joinToString("\n"), picture)
                        val t = "<b>" + inline(title) + "</b>"
                        out.append(if (rest.startsWith("<p>")) "<p>$t<br>" + rest.removePrefix("<p>") else "<p>$t</p>$rest")
                    } else out.append(render(inner.joinToString("\n"), picture))
                    out.append("</blockquote>")
                    continue
                }
                listItem.containsMatchIn(line) -> {
                    i = list(lines, i, out, ::inline)
                    continue
                }
                else -> {
                    // A paragraph: lines that follow each other, each on its own line, as Obsidian shows them.
                    val para = ArrayList<String>()
                    while (i < lines.size) {
                        val l = lines[i].trimEnd()
                        val t = l.trimStart()
                        if (l.isBlank() || t.startsWith("#") && Regex("^#{1,6}\\s").containsMatchIn(t) || t.startsWith(">") || t.startsWith("|") ||
                            t.startsWith("```") || t.startsWith("~~~") || t.startsWith("$$") || listItem.containsMatchIn(l)
                        ) break
                        para += t
                        i++
                    }
                    if (para.isEmpty()) { i++; continue }
                    // A line that is only a picture stands on its own.
                    out.append("<p>").append(para.joinToString("<br>") { inline(it) }).append("</p>")
                }
            }
        }
        return out.toString()
    }

    private val listItem = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")

    /** A list and the lists inside it. Returns the line after it. */
    private fun list(lines: List<String>, start: Int, out: StringBuilder, inline: (String) -> String): Int {
        data class Item(val depth: Int, val ordered: Boolean, val text: String)
        val items = ArrayList<Item>()
        var i = start
        while (i < lines.size) {
            val m = listItem.find(lines[i].trimEnd())
            if (m == null) {
                // A line under an item that is not a new item belongs to it.
                val t = lines[i].trim()
                if (t.isNotEmpty() && items.isNotEmpty() && (lines[i].startsWith(" ") || lines[i].startsWith("\t"))) {
                    val last = items.removeAt(items.lastIndex)
                    items += last.copy(text = last.text + "<br>" + inline(t))
                    i++; continue
                }
                break
            }
            val indent = m.groupValues[1].replace("\t", "    ").length
            var text = m.groupValues[3]
            // Tasks: [ ] and [x].
            text = text.replace(Regex("^\\[ ]\\s*"), "☐ ").replace(Regex("^\\[[xX]]\\s*"), "☑ ")
            items += Item(indent / 2, m.groupValues[2].first().isDigit(), inline(text))
            i++
        }
        // Depths as steps: 0, 1, 2…
        val levels = items.map { it.depth }.distinct().sorted()
        // A list inside a list goes inside its item, where readers look for it. Each item stays open until the next.
        val stack = ArrayList<Boolean>() // ordered or not, for each open list
        fun close() = out.append(if (stack.removeAt(stack.lastIndex)) "</ol>" else "</ul>")
        for (it in items) {
            val d = levels.indexOf(it.depth)
            if (stack.size >= d + 1) {
                out.append("</li>")
                while (stack.size > d + 1) { close(); out.append("</li>") }
            }
            while (stack.size < d + 1) { stack += it.ordered; out.append(if (it.ordered) "<ol>" else "<ul>") }
            out.append("<li>").append(it.text)
        }
        if (stack.isNotEmpty()) out.append("</li>")
        while (stack.isNotEmpty()) { close(); if (stack.isNotEmpty()) out.append("</li>") }
        return i
    }

    private fun cells(row: String): List<String> {
        val t = row.trim().removePrefix("|").removeSuffix("|")
        // A | inside [[link|name]] or after \ is not a new cell.
        val out = ArrayList<String>(); val cur = StringBuilder(); var depth = 0; var k = 0
        while (k < t.length) {
            val c = t[k]
            when {
                c == '\\' && k + 1 < t.length && t[k + 1] == '|' -> { cur.append('|'); k++ }
                c == '[' && t.startsWith("[[", k) -> { depth++; cur.append("[["); k++ }
                c == ']' && t.startsWith("]]", k) && depth > 0 -> { depth--; cur.append("]]"); k++ }
                c == '|' && depth == 0 -> { out += cur.toString().trim(); cur.clear() }
                else -> cur.append(c)
            }
            k++
        }
        out += cur.toString().trim()
        return out
    }

    private fun table(rows: List<String>, inline: (String) -> String): String {
        val split = rows.map { cells(it) }
        val isRule = { r: List<String> -> r.isNotEmpty() && r.all { Regex("^:?-{1,}:?$").matches(it) } }
        val sb = StringBuilder("<table>")
        val header = split.size > 1 && isRule(split[1])
        split.forEachIndexed { n, r ->
            if (isRule(r)) return@forEachIndexed
            val tag = if (header && n == 0) "th" else "td"
            sb.append("<tr>")
            r.forEach { c -> sb.append("<$tag>").append(inline(c)).append("</$tag>") }
            sb.append("</tr>")
        }
        return sb.append("</table>").toString()
    }

    /** A Mermaid flowchart as its steps: "A → B → C" when it is one line of steps, else one arrow a line. */
    fun mermaid(code: List<String>): String? {
        val text = code.joinToString("\n")
        if (!Regex("^\\s*(flowchart|graph)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return null
        val names = LinkedHashMap<String, String>()
        val node = Regex("([A-Za-z0-9_]+)\\s*(\\(\\(([^)]*)\\)\\)|\\(\\[([^\\]]*)]\\)|\\[\\[([^\\]]*)]]|\\[([^\\]]*)]|\\(([^)]*)\\)|\\{([^\\}]*)\\}|>([^\\]]*)\\])?") // every } escaped: Android's regex rejects a bare one
        fun label(m: MatchResult): String {
            val id = m.groupValues[1]
            val l = (3..9).map { m.groupValues[it] }.firstOrNull { it.isNotEmpty() }
            if (l != null) names[id] = l.replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), " ").replace("\"", "").trim()
            return id
        }
        val edges = ArrayList<Pair<String, String>>()
        // Labelled arrows first, so "-->|yes|" is one arrow and not an arrow and a step.
        val arrow = Regex("\\s*(-->\\|[^|]*\\||--[^->|]+-->|-\\.->|==>|-->|---)\\s*")
        for (raw in code.drop(1)) {
            val l = raw.trim().removeSuffix(";")
            if (l.isEmpty() || l.startsWith("%%") || l.startsWith("classDef") || l.startsWith("class ") || l.startsWith("style") || l.startsWith("subgraph") || l == "end") continue
            val parts = l.split(arrow)
            val ids = parts.mapNotNull { p -> node.find(p.trim())?.let { label(it) } }
            for (k in 0 until ids.size - 1) edges += ids[k] to ids[k + 1]
        }
        if (edges.isEmpty()) return null
        fun name(id: String) = esc(names[id] ?: id)
        // One line of steps, each after the one before.
        val chain = ArrayList<String>()
        if (edges.zipWithNext().all { (a, b) -> a.second == b.first }) {
            chain += edges.first().first
            edges.forEach { chain += it.second }
            return "<p><b>" + chain.joinToString(" → ") { name(it) } + "</b></p>"
        }
        return "<ul>" + edges.joinToString("") { (a, b) -> "<li>${name(a)} → ${name(b)}</li>" } + "</ul>"
    }

    /** Bold, italic, marks, code, links and pictures in one line. */
    fun inlineHtml(s: String, picture: (String) -> String?): String {
        // Code, pictures and links are set aside first, so nothing inside them is read as marks.
        val kept = ArrayList<String>()
        fun keep(html: String): String { kept += html; return "\u0000${kept.size - 1}\u0000" }
        var t = Regex("`([^`]+)`").replace(s) { keep("<code>" + esc(it.groupValues[1]) + "</code>") }
        t = Regex("!\\[\\[([^\\]|#]+)(?:#[^\\]|]*)?(?:\\|([^\\]]*))?]]").replace(t) { m ->
            val name = m.groupValues[1].trim()
            val ext = name.substringAfterLast('.', "").lowercase()
            val drawing = isDrawing(name)
            val url = if (ext in images || drawing) picture(name.substringAfterLast('/')) else null
            val alt = if (drawing) name.substringAfterLast('/').removeSuffix(".md").removeSuffix(".excalidraw") else name.substringBeforeLast('.')
            if (url != null) keep("<img alt=\"${esc(alt)}\" src=\"${esc(url)}\">")
            else keep("<i>" + esc(if (drawing) alt else if (ext in images) name else m.groupValues[2].takeIf { it.isNotBlank() && it.toIntOrNull() == null } ?: name.substringAfterLast('/').removeSuffix(".md")) + "</i>")
        }
        t = Regex("!\\[([^\\]]*)]\\(([^)\\s]+)[^)]*\\)").replace(t) { m ->
            val src = m.groupValues[2]
            val alt = m.groupValues[1].substringBefore('|')
            val url = if (src.startsWith("http")) src else picture(runCatching { java.net.URLDecoder.decode(src.substringAfterLast('/'), "UTF-8") }.getOrDefault(src))
            keep(if (url != null) "<img alt=\"${esc(alt)}\" src=\"${esc(url)}\">" else "<i>" + esc(alt.ifBlank { src }) + "</i>")
        }
        t = Regex("\\[\\[([^\\]|]+)(?:\\|([^\\]]*))?]]").replace(t) { m -> keep(esc(m.groupValues[2].ifBlank { m.groupValues[1].substringAfterLast('/').substringBefore('#').removeSuffix(".md") })) }
        t = Regex("\\[([^\\]]+)]\\(([^)\\s]+)[^)]*\\)").replace(t) { m -> keep("<a href=\"${esc(m.groupValues[2])}\">${esc(m.groupValues[1])}</a>") }
        t = esc(t)
        t = Regex("\\*\\*(.+?)\\*\\*").replace(t, "<b>$1</b>")
        t = Regex("(?<![\\w])__(.+?)__(?![\\w])").replace(t, "<b>$1</b>")
        t = Regex("(?<![*\\w])\\*(?![\\s*])(.+?)(?<!\\s)\\*(?![*\\w])").replace(t, "<i>$1</i>")
        t = Regex("(?<![\\w])_(?![\\s_])(.+?)(?<!\\s)_(?![\\w])").replace(t, "<i>$1</i>")
        t = Regex("==(.+?)==").replace(t, "<b>$1</b>")
        t = Regex("~~(.+?)~~").replace(t, "<s>$1</s>")
        t = Regex("\u0000(\\d+)\u0000").replace(t) { kept[it.groupValues[1].toInt()] }
        return t
    }
}
