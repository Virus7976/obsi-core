package app.obsi.core.obsidian

import app.obsi.core.ai.HighlightContext
import app.obsi.core.data.AppSettings
import app.obsi.core.data.Highlight
import app.obsi.core.data.Highlights
import app.obsi.core.data.ObsidianText
import app.obsi.core.data.VocabWord

/**
 * What the shared note code needs to know about one kind of item: a video, a lesson, a file, an article
 * or a book. Each app's NoteBuilder is one.
 */
interface NoteShape<T> {
    fun itemId(item: T): String
    fun highlightsOf(item: T): List<Highlight>
    /** One highlight as the app writes it in the note. */
    fun entry(item: T, h: Highlight, settings: AppSettings): String
    /** The words saved from this item. */
    fun wordsOf(item: T): List<VocabWord>
    /**
     * The first line of [h]'s entry as it was written before chapters were named on it, or null when this
     * app names no chapters. A note with that exact line gets the chapter put in.
     */
    fun entryWithoutChapter(item: T, h: Highlight, settings: AppSettings): String? = null
    /**
     * True when [h] goes into the note even with no words and no note yet: a movie's moment marked by time
     * alone, written as its time link with room for your note. Other apps write a wordless note only once it
     * has words.
     */
    fun writesBare(item: T, h: Highlight): Boolean = false
}

/**
 * Updates a note that already exists, the careful way. Nothing the user wrote is changed or removed:
 * missing properties are added, new tags are added to the tag list.
 *
 * Every highlight in the note is one block that ends with its id (`^hl-…`, see [NoteKit.entry]). A highlight
 * you edit in the app (its words, note, tags, colour or context) is rewritten in that block, in place. Your
 * own paragraphs in it stay. A new highlight goes in by its time, before the first one that comes after it.
 * A highlight deleted in the app is taken out of the note, or struck through when you wrote in its block.
 *
 * Notes written before ids get them on the first save, and only where the quote is found for sure (the same
 * words on a line). A quote that is there but cannot be told apart for sure is left as it is and never added
 * again, so an old note is never doubled or damaged.
 */
object NoteMerge {
    /**
     * [addedHighlights] counts every change to the body. Of those, [notes] are notes written or rewritten
     * after the quote was saved, and [fixes] are other changes to what was there (context, tags, colour, words,
     * deleted highlights).
     */
    data class Merged(val text: String, val addedHighlights: Int, val addedProps: Int, val notes: Int = 0, val fixes: Int = 0) {
        val changed: Boolean get() = addedHighlights > 0 || addedProps > 0
        /** New highlights and saved words, without notes, chapters and context. */
        val newHighlights: Int get() = (addedHighlights - notes - fixes).coerceAtLeast(0)
    }

    /** The block id older versions gave a note written after its quote ("- [2:05](…) note ^h-id"). */
    fun blockId(id: String): String = "^h-" + id.replace(Regex("[^A-Za-z0-9-]"), "-")

    /** [entry] with [marker] at its end, where Obsidian reads it: on the last line, or on its own line after a quote. */
    internal fun withBlock(entry: String, marker: String): String {
        val body = entry.trimEnd()
        val last = body.substringAfterLast('\n').trimStart()
        return if (last.startsWith(">") || last.startsWith("|") || last.startsWith("```")) "$body\n\n$marker" else "$body $marker"
    }

    /**
     * Where the block that ends with [marker] is in [body], or null. The block is the entry the app wrote:
     * the list item or paragraph the marker ends, or, for a marker on its own line, the block above it too.
     */
    internal fun blockRange(body: String, marker: String): IntRange? {
        val lines = body.split("\n")
        val at = lines.indexOfFirst { endsWithId(it, marker) }
        if (at < 0) return null
        var from = at
        if (lines[at].trim() == marker) {
            // On its own line: the block above it, past one blank line.
            if (from > 0 && lines[from - 1].isBlank()) from--
            while (from > 0 && lines[from - 1].isNotBlank()) from--
        } else {
            // A list item starts at its dash; anything else at the start of its paragraph.
            while (from > 0 && lines[from - 1].isNotBlank() && !lines[from].trimStart().startsWith("- ")) from--
        }
        val start = lines.take(from).sumOf { it.length + 1 }
        val end = lines.take(at + 1).sumOf { it.length + 1 } - 1
        return start until end
    }

    private fun endsWithId(line: String, marker: String): Boolean {
        val t = line.trimEnd()
        return t.endsWith(marker) && (t.length == marker.length || t[t.length - marker.length - 1].isWhitespace())
    }

    private fun norm(s: String) = s.lowercase()
        .replace(Regex("<[^>]+>"), " ")
        .replace("==", " ")
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

    private fun blockRegex(key: String) = Regex("(?m)^" + Regex.escape(key) + "[ \\t]*:[^\\n]*(?:\\n[ \\t]+-[^\\n]*)*")

    /**
     * A YAML value as plain text: "double quoted" with its escapes read (\" \\ \n \t \uXXXX), 'single quoted'
     * with '' read as one ', anything else as it is.
     */
    fun yamlValue(raw: String): String {
        val v = raw.trim()
        if (v.length >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            val s = v.substring(1, v.length - 1)
            val out = StringBuilder()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c != '\\' || i + 1 >= s.length) { out.append(c); i++; continue }
                when (val n = s[i + 1]) {
                    'n' -> out.append('\n')
                    't' -> out.append('\t')
                    'r' -> out.append('\r')
                    '0' -> out.append('\u0000')
                    '"', '\\', '/', ' ' -> out.append(n)
                    'u' -> {
                        val hex = s.substring(i + 2, minOf(i + 6, s.length))
                        val code = if (hex.length == 4) hex.toIntOrNull(16) else null
                        if (code != null) { out.append(code.toChar()); i += 4 } else out.append("\\u")
                    }
                    else -> out.append('\\').append(n)
                }
                i += 2
            }
            return out.toString()
        }
        if (v.length >= 2 && v.startsWith("'") && v.endsWith("'")) return v.substring(1, v.length - 1).replace("''", "'")
        return v
    }

    private fun existingItems(block: String): List<String> {
        val first = block.lines().first().substringAfter(':').trim()
        val inline = if (first.isNotEmpty()) first.removePrefix("[").removeSuffix("]").split(',') else emptyList()
        val listed = block.lines().drop(1).map { it.trim().removePrefix("-").trim() }
        return (inline + listed).map { yamlValue(it.trim()) }.filter { it.isNotEmpty() }
    }

    /** The frontmatter as plain text values, by lower-case property name. A list is joined with commas. */
    fun readValues(text: String): Map<String, String> {
        val fm = ObsidianText.splitFrontmatter(text.replace("\r\n", "\n")).first
        val out = LinkedHashMap<String, String>()
        var key: String? = null
        val items = ArrayList<String>()
        fun flush() {
            val k = key ?: return
            if (items.isNotEmpty()) out[k] = items.joinToString(",")
            items.clear()
        }
        val head = Regex("^([^\\s#-][^:]*?)\\s*:\\s*(.*)$")
        for (line in fm.lines()) {
            val m = head.find(line)
            if (m != null) {
                flush()
                key = yamlValue(m.groupValues[1]).lowercase()
                val inline = m.groupValues[2].trim()
                if (inline.isNotEmpty()) {
                    out[key] = if (inline.startsWith("[") && !inline.startsWith("[[")) inline.removePrefix("[").removeSuffix("]").split(',').joinToString(",") { yamlValue(it) }
                    else yamlValue(inline)
                    key = null
                }
            } else if (key != null && line.trim().startsWith("-")) {
                items += yamlValue(line.trim().removePrefix("-"))
            }
        }
        flush()
        return out
    }

    // ---------- blocks ----------

    /** A line that ends with a highlight's id: the id without its ^. */
    private val idAtEnd = Regex("""(?:^|\s)\^(hl-[a-z0-9]+)\s*$""")
    /** A line where a new part of the note starts: a heading, a rule or a code fence. */
    private val partStart = Regex("""^(#{1,6}\s|---\s*$|\s*```)""")
    private val pictureLine = Regex("""^(>\s*)?(!\[[^\]]*\]\([^)]*\)|!\[\[[^\]]*\]\])\s*$""")
    private val trailingTags = Regex("""(\s+#[\p{L}\p{N}_/-]+)+\s*$""")
    private val trailingLinks = Regex("""(\s*\[[^\]]*\]\([^)]*\))+\s*$""")

    private fun squash(s: String) = s.lowercase().replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

    /**
     * The quote's words on one line of a note, squashed, with what the app puts around them taken off:
     * the > or list dash, the == marks and colour, the place link and tags after them.
     */
    internal fun quoteWords(line: String): String {
        var t = line.trim().replace(Regex("""^(>\s*)+"""), "").replace(Regex("""^[-*+]\s+"""), "")
        t = t.replace(trailingTags, "").replace(trailingLinks, "").trim()
        if (t.startsWith("==")) Regex("""^==(.+?)==""").find(t)?.let { t = it.groupValues[1] }
        return squash(t)
    }

    /** True when [line] is a quote of exactly [text] the way the app writes one, in any layout or colour. */
    internal fun isQuoteOf(line: String, text: String): Boolean {
        val want = squash(text)
        return want.isNotEmpty() && quoteWords(line) == want
    }

    /** A context part: the callout, its line style, or its links. */
    private fun isContext(first: String): Boolean {
        val t = first.trim()
        return HighlightContext.isContextStart(t) || t.startsWith("**Context:**") || t.startsWith("**Linked:**")
    }

    /** A first line that only the app writes to start a quote: a > quote (not a callout of its own), ==words==, a list item with a link, a picture. */
    private fun looksLikeHead(first: String): Boolean {
        val t = first.trimStart()
        return (t.startsWith(">") && !isContext(t) && !t.startsWith("> [!abstract]")) ||
            t.startsWith("==") || t.startsWith("![") || (Regex("""^[-*+]\s""").containsMatchIn(t) && t.contains("]("))
    }

    private fun isBoundary(l: String): Boolean =
        idAtEnd.containsMatchIn(l) || Regex("""(?:^|\s)\^h-[A-Za-z0-9-]+\s*$""").containsMatchIn(l) ||
            l.trimStart().startsWith("**Linked:**") || partStart.containsMatchIn(l)

    private enum class Kind { PICTURE, CONTEXT, ID, OTHER }

    private class Para(val from: Int, val lines: List<String>) {
        val to: Int get() = from + lines.size - 1
        val text: String get() = lines.joinToString("\n")
    }

    private fun kindOf(p: Para): Kind {
        val first = p.lines.first().trim()
        return when {
            p.lines.all { pictureLine.matches(it.trim()) } -> Kind.PICTURE
            isContext(first) -> Kind.CONTEXT
            p.lines.size == 1 && Regex("""^\^h(l)?-[A-Za-z0-9-]+$""").matches(first) -> Kind.ID
            else -> Kind.OTHER
        }
    }

    /** The paragraphs of lines [from]..[to]: runs of lines with no blank line between. */
    private fun parasOf(lines: List<String>, from: Int = 0, to: Int = lines.lastIndex): List<Para> {
        val out = ArrayList<Para>()
        var i = from
        while (i <= to) {
            if (lines[i].isBlank()) { i++; continue }
            var j = i
            while (j + 1 <= to && lines[j + 1].isNotBlank()) j++
            out += Para(i, lines.subList(i, j + 1).toList())
            i = j + 1
        }
        return out
    }

    /**
     * Where each highlight id is in [lines], in the places the app writes one: on its own line, at the end of
     * a context line, or at the end of a note's list item. An id put somewhere else (by hand or by another
     * plugin) is not the app's, so it never decides what is rewritten or taken out.
     */
    private fun idLines(lines: List<String>): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        lines.forEachIndexed { i, l ->
            val m = idAtEnd.find(l) ?: return@forEachIndexed
            val t = l.trim()
            val own = t == "^" + m.groupValues[1] || t.startsWith("**Context:**") || Regex("""^[-*+]\s""").containsMatchIn(t)
            if (own) out.putIfAbsent(m.groupValues[1], i)
        }
        return out
    }

    /**
     * The block whose id is on line [e]: from its quote to its id (and the "Linked" line after it, in line
     * style). [isHead] tells the quote when its words are known. Null when no quote is found above the id:
     * then the block is left alone.
     */
    private fun blockAt(lines: List<String>, e: Int, isHead: (Para) -> Boolean = { false }): IntRange? {
        val idLine = lines[e].trimStart()
        // A note with no words is one list item that ends with its id.
        if (Regex("""^[-*+]\s""").containsMatchIn(idLine)) return e..e
        var end = e
        var k = e + 1
        while (k < lines.size && lines[k].isBlank()) k++
        if (k < lines.size && lines[k].trimStart().startsWith("**Linked:**")) {
            end = k
            while (end + 1 < lines.size && lines[end + 1].isNotBlank()) end++
        }
        var b = e - 1
        while (b >= 0 && !isBoundary(lines[b])) b--
        val region = parasOf(lines, b + 1, e)
        // The quote nearest above the id: its words when they are known, else the nearest line only the app starts a quote with.
        val head = region.lastOrNull { kindOf(it) == Kind.OTHER && isHead(it) }
            ?: region.lastOrNull { kindOf(it) == Kind.OTHER && looksLikeHead(it.lines.first()) }
            ?: return null
        return head.from..end
    }

    /** A block cut into its parts: the quote, the pictures, everything else that is not context, and the context with the id. */
    private class Parts(val head: List<String>, val pictures: List<Para>, val others: List<Para>, val tail: List<Para>)

    private fun partsOf(lines: List<String>): Parts {
        val ps = parasOf(lines)
        if (ps.isEmpty()) return Parts(emptyList(), emptyList(), emptyList(), emptyList())
        val rest = ps.drop(1)
        return Parts(
            ps.first().lines,
            rest.filter { kindOf(it) == Kind.PICTURE },
            rest.filter { kindOf(it) == Kind.OTHER },
            rest.filter { kindOf(it) == Kind.CONTEXT || kindOf(it) == Kind.ID },
        )
    }

    private fun wordsOf(s: String) = norm(s.replace(trailingTags, "")).split(' ').filter { it.isNotEmpty() }

    /** Two notes that are one note edited: at least half their words in the same order. */
    internal fun similar(a: String, b: String): Boolean {
        val x = wordsOf(a)
        val y = wordsOf(b)
        if (x.isEmpty() || y.isEmpty()) return false
        val dp = Array(x.size + 1) { IntArray(y.size + 1) }
        for (i in 1..x.size) for (j in 1..y.size)
            dp[i][j] = if (x[i - 1] == y[j - 1]) dp[i - 1][j - 1] + 1 else maxOf(dp[i - 1][j], dp[i][j - 1])
        return 2.0 * dp[x.size][y.size] / (x.size + y.size) >= 0.5
    }

    /**
     * The block [old] brought up to date with the app's [fresh] entry: the quote, pictures and context are the
     * app's; your note under the quote follows the app's note when it is the same note edited; any paragraph
     * of your own stays where it is. With context off, context written before stays.
     */
    private fun rebuild(old: List<String>, fresh: String, contextOff: Boolean): String {
        val freshLines = fresh.split("\n")
        val single = { l: List<String> -> l.size == 1 && Regex("""^[-*+]\s""").containsMatchIn(l[0].trimStart()) }
        if (single(old) || single(freshLines)) return fresh
        val o = partsOf(old)
        val f = partsOf(freshLines)
        val e = o.others.map { it.text }
        val k = f.others.size
        val mine: List<String> = when {
            k == 0 -> e
            else -> {
                val freshNote = f.others.joinToString("\n\n") { it.text }
                val had = e.take(k).joinToString("\n\n")
                when {
                    had == freshNote -> e
                    e.size >= k && (wordsOf(had) == wordsOf(freshNote) || similar(had, freshNote)) -> f.others.map { it.text } + e.drop(k)
                    // Not the same note: yours stays, the app's goes above it.
                    else -> f.others.map { it.text } + e
                }
            }
        }
        val tail = ArrayList<String>()
        val freshTail = f.tail.map { it.text }
        if (contextOff) {
            // Context made before stays; only the app's source line is the app's.
            val src = HighlightContext.SOURCE_LINE
            tail += o.tail.filter { kindOf(it) == Kind.CONTEXT && !it.lines.first().startsWith(src) }.map { it.text }
            tail += freshTail.filter { it.startsWith(src) }
            val id = freshTail.flatMap { it.split("\n") }.firstNotNullOfOrNull { idAtEnd.find(it)?.groupValues?.get(1) }
            if (id != null && tail.none { t -> t.split("\n").any { l -> idAtEnd.find(l)?.groupValues?.get(1) == id } }) tail += "^$id"
        } else tail += freshTail
        return (listOf(f.head.joinToString("\n")) + f.pictures.map { it.text } + mine + tail).joinToString("\n\n")
    }

    /** Takes out lines [range] and the blank line left over. */
    private fun cut(lines: MutableList<String>, range: IntRange) {
        for (i in range.last downTo range.first) lines.removeAt(i)
        var i = range.first
        while (i < lines.size && lines[i].isBlank() && (i == 0 || lines[i - 1].isBlank())) lines.removeAt(i)
        if (i == lines.size) while (lines.size > 1 && lines.last().isBlank() && lines[lines.size - 2].isBlank()) lines.removeAt(lines.lastIndex)
    }

    private fun swap(lines: MutableList<String>, range: IntRange, with: String) {
        for (i in range.last downTo range.first) lines.removeAt(i)
        lines.addAll(range.first, with.split("\n"))
    }

    /** [replace] lists property ids whose new value should replace the one already in the note. */
    fun <T> merge(existing: String, note: BuiltNote, item: T, settings: AppSettings, shape: NoteShape<T>, replace: Set<String> = emptySet()): Merged {
        // A note with Windows line ends is read with plain ones and written back with its own.
        val crlf = existing.contains("\r\n")
        val (fm0, body0) = ObsidianText.splitFrontmatter(if (crlf) existing.replace("\r\n", "\n") else existing)
        var fm = fm0
        var addedProps = 0
        val later = setOf(NoteKit.OBSI_COUNT, NoteKit.OBSI_UPDATED)

        fun setProp(p: BuiltProperty, always: Boolean): Boolean {
            val value = p.value.trim()
            if (value.isEmpty()) return false
            val block = blockRegex(p.property.name).find(fm)
            if (block == null) {
                fm = fm.trimEnd('\n') + (if (fm.isBlank()) "" else "\n") + NoteKit.yaml(p).trimEnd('\n')
                return true
            }
            if (!always) return false
            val cur = readValues("---\n" + block.value + "\n---\n")[p.property.name.lowercase()].orEmpty()
            if (cur.trim() == value) return false
            fm = fm.replaceRange(block.range, NoteKit.yaml(p).trimEnd('\n'))
            return true
        }

        for (p in note.properties) {
            if (p.property.id in later) continue
            val value = p.value.trim()
            if (value.isEmpty()) continue
            val key = p.property.name
            val block = blockRegex(key).find(fm)
            if (block == null) {
                if (setProp(p, false)) addedProps++
            } else if (p.type == "multitext") {
                val have = existingItems(block.value)
                val fresh = NoteKit.splitList(value).filter { n -> have.none { it.equals(n.trim('"'), true) } }
                if (fresh.isNotEmpty()) {
                    val merged = (have + fresh).joinToString(",")
                    val rebuilt = NoteKit.yaml(p.copy(value = merged)).trimEnd('\n')
                    fm = fm.replaceRange(block.range, rebuilt)
                    addedProps++
                }
            } else if (p.property.id in replace) {
                // A box you filled in on the sheet. If you changed what the note had, the note changes too.
                if (setProp(p, true)) addedProps++
            }
        }

        val highlights = shape.highlightsOf(item)
        val contextOff = settings.contextInNote == "off"
        val lines = body0.split("\n").toMutableList()
        var notesChanged = 0
        var fixes = 0
        val fresh = HashMap<String, String>()
        fun entryOf(h: Highlight) = fresh.getOrPut(h.id) { shape.entry(item, h, settings) }
        val byBlock = highlights.associateBy { HighlightContext.blockId(it) }
        fun isHeadOf(h: Highlight): (Para) -> Boolean = { p ->
            if (h.picture && h.pictures.isNotEmpty()) p.text.contains(Highlights.picturesMarkdown(h.pictures).lineSequence().first())
            else h.text.isNotBlank() && p.lines.any { isQuoteOf(it, h.text) }
        }

        // 1. Highlights that have their block: brought up to date in place. Last first, so the lines above do not move.
        val ids = idLines(lines)
        val known = ids.filterKeys { it in byBlock }.entries.sortedByDescending { it.value }
        val located = HashSet<String>()
        for ((bid, e) in known) {
            val h = byBlock.getValue(bid)
            val range = blockAt(lines, e, isHeadOf(h)) ?: continue
            located += h.id
            val old = lines.subList(range.first, range.last + 1).toList()
            val want = rebuild(old, entryOf(h), contextOff)
            if (old.joinToString("\n") != want) {
                val o = partsOf(old).others.map { it.text }
                val n = partsOf(want.split("\n")).others.map { it.text }
                if (o != n) notesChanged++ else fixes++
                swap(lines, range, want)
            }
        }

        // 2. Highlights deleted in the app: their block goes, or is struck through when you wrote in it.
        //    Only when the item still has highlights, so an item that lost its data never empties its note.
        if (highlights.isNotEmpty()) {
            val gone = idLines(lines).filterKeys { it !in byBlock }.entries.sortedByDescending { it.value }
            for ((_, e) in gone) {
                val range = blockAt(lines, e) ?: continue
                val old = lines.subList(range.first, range.last + 1).toList()
                if (old.size == 1) { cut(lines, range); fixes++; continue }
                if (partsOf(old).others.isEmpty()) { cut(lines, range); fixes++; continue }
                val first = old.first()
                if (first.contains("(removed in app)")) continue
                val lead = Regex("""^(\s*(>\s*)*([-*+]\s+)?)""").find(first)!!.value
                lines[range.first] = lead + "~~" + first.substring(lead.length).trim() + "~~ (removed in app)"
                fixes++
            }
        }

        // 3. Highlights from before ids: found by the same words on a line, then given their block and id.
        val blocks = ArrayList<IntRange>()
        fun refreshBlocks() {
            blocks.clear()
            for ((bid, e) in idLines(lines)) blockAt(lines, e, byBlock[bid]?.let { isHeadOf(it) } ?: { _: Para -> false })?.let { blocks += it }
        }
        refreshBlocks()
        val present0 = HashSet<String>()
        val vocabLine = { lines.indexOfFirst { it.trim() == VocabNote.HEADING }.let { if (it < 0) Int.MAX_VALUE else it } }
        fun free(p: Para) = p.from < vocabLine() && blocks.none { p.from in it || p.to in it }
        // A highlight whose id is in the note but whose block could not be read is left alone, never written twice.
        val idsNow = idLines(lines).keys
        val unknown = highlights.filter { it.id !in located }.filter { h ->
            (HighlightContext.blockId(h) !in idsNow).also { ok -> if (!ok) present0 += h.id }
        }
        val present = HashSet<String>(present0)
        // Longest first, so a short quote never takes the place of a longer one that holds it.
        for (h in unknown.sortedByDescending { it.text.length }) {
            val ps = parasOf(lines).filter { free(it) && kindOf(it) != Kind.CONTEXT }
            val noteOnly = h.text.isBlank() && !(h.picture && h.pictures.isNotEmpty())
            val hit: Para? = if (noteOnly) {
                val want = squash(NoteKit.noteText(h.note).replace(Regex("\\s*\\n\\s*"), " "))
                ps.firstOrNull { p ->
                    p.lines.size == 1 && Regex("""^[-*+]\s""").containsMatchIn(p.lines[0].trimStart()) && want.isNotEmpty() &&
                        squash(p.lines[0].trim().replace(Regex("""^[-*+]\s+"""), "").replace(Regex("""^\[[^\]]*\]\([^)]*\)\s*"""), "").replace(trailingTags, "")) == want
                }
            } else {
                // Never more lines than the app's quote has: a line you added to it is yours, so that quote is left alone.
                val headLines = entryOf(h).split("\n").indexOfFirst { it.isBlank() }.let { if (it < 0) Int.MAX_VALUE else it }
                ps.firstOrNull { p -> isHeadOf(h)(p) && (looksLikeHead(p.lines.first()) || trailingLinks.containsMatchIn(p.lines.last())) }
                    ?.takeIf { it.lines.size <= headLines }
            }
            if (hit != null) {
                // The quote, its pictures, and your note under it when it is the app's note.
                var end = hit.to
                if (!noteOnly) {
                    val after = parasOf(lines, hit.to + 1, minOf(lines.lastIndex, vocabLine() - 1))
                    var i = 0
                    while (i < after.size && kindOf(after[i]) == Kind.PICTURE && after[i].from == end + 2) { end = after[i].to; i++ }
                    val p1 = after.getOrNull(i)
                    if (p1 != null && p1.from == end + 2 && kindOf(p1) == Kind.OTHER && free(p1) && !looksLikeHead(p1.lines.first()) && h.note.isNotBlank()) {
                        val n = NoteKit.noteText(h.note)
                        if (wordsOf(p1.text) == wordsOf(n) || similar(p1.text, n)) end = p1.to
                    }
                }
                val old = lines.subList(hit.from, end + 1).joinToString("\n")
                val want = entryOf(h)
                if (old != want) {
                    swap(lines, hit.from..end, want)
                    if (!noteOnly && h.note.isNotBlank() && !norm(old).contains(norm(h.note))) notesChanged++ else fixes++
                }
                located += h.id
                refreshBlocks()
                continue
            }
            // There, but not for sure (an older shape, or words changed since): left alone, never added twice.
            val key = if (h.picture && h.pictures.isNotEmpty()) norm(Highlights.picturesMarkdown(h.pictures)) else norm(h.text.ifBlank { h.note })
            val shaped = { p: Para -> if (noteOnly) Regex("""^[-*+]\s""").containsMatchIn(p.lines.first().trimStart()) else looksLikeHead(p.lines.first()) }
            if (key.isNotEmpty() && ps.any { p -> shaped(p) && norm(p.text).contains(key) }) present += h.id
        }

        // An older note written after its quote ("- … ^h-id") is in the quote's block now, so it goes.
        for (h in highlights) {
            if (h.id !in located || h.text.isBlank() || h.note.isBlank()) continue
            val at = lines.indexOfFirst { endsWithId(it, blockId(h.id)) }
            if (at >= 0 && Regex("""^[-*+]\s""").containsMatchIn(lines[at].trimStart())) { cut(lines, at..at); fixes++ }
        }

        // 4. New highlights, in time order: before the first block that comes later, else after the last one.
        val toAdd = highlights.filter { it.id !in located && it.id !in present && (keyOf(it).isNotEmpty() || shape.writesBare(item, it)) }.sortedBy { it.startSec }
        val appended = ArrayList<String>()
        for (h in toAdd) {
            val after = highlights.filter { it.id in located && it.startSec > h.startSec }.sortedBy { it.startSec }
            val at = idLines(lines).let { ids2 ->
                after.firstNotNullOfOrNull { l -> ids2[HighlightContext.blockId(l)]?.let { e -> blockAt(lines, e, isHeadOf(l))?.first } }
            }
            if (at == null) { appended += entryOf(h); continue }
            val block = entryOf(h).split("\n") + ""
            val pre = if (at > 0 && lines[at - 1].isNotBlank()) listOf("") else emptyList()
            lines.addAll(at, pre + block)
            located += h.id
        }
        var bodyCh = lines.joinToString("\n")
        if (appended.isNotEmpty()) {
            // New highlights go before the Vocabulary part, so they stay with the other highlights.
            val vocabAt = VocabNote.headingAt(bodyCh)
            bodyCh = if (vocabAt < 0) bodyCh.trimEnd() + "\n\n" + appended.joinToString("\n\n") + "\n"
            else bodyCh.substring(0, vocabAt).trimEnd() + "\n\n" + appended.joinToString("\n\n") + "\n\n" + bodyCh.substring(vocabAt)
        }

        // The "How these fit together" at the top of the highlights.
        val firstBlock = bodyCh.split("\n").let { ls ->
            idLines(ls).entries.filter { it.key in byBlock }.mapNotNull { (bid, e) -> blockAt(ls, e, isHeadOf(byBlock.getValue(bid)))?.first }.minOrNull() ?: -1
        }
        val (withOverview, overview) = HighlightContext.mergeOverview(bodyCh, shape.itemId(item), highlights, settings.contextInNote, firstBlock)
        bodyCh = withOverview
        // Words saved from this item that the note does not have yet.
        val (newBody, addedWords) = VocabNote.mergeInto(bodyCh, shape.wordsOf(item))

        val bodyChanged = newBody != body0
        // How many highlights, and the day it last changed: only written with a real change.
        for (p in note.properties.filter { it.property.id in later }) {
            if (p.property.id == NoteKit.OBSI_UPDATED && !bodyChanged && addedProps == 0 && blockRegex(p.property.name).find(fm) != null) continue
            if (setProp(p, true)) addedProps++
        }
        if (addedProps == 0 && !bodyChanged) return Merged(existing, 0, 0)

        val text = buildString {
            if (fm.isNotBlank()) append("---\n").append(fm.trimEnd('\n')).append("\n---\n\n")
            append(newBody)
        }
        val added = toAdd.size + addedWords + notesChanged + fixes + overview
        return Merged(if (crlf) text.replace("\n", "\r\n") else text, added, addedProps, notes = notesChanged, fixes = fixes + overview)
    }

    /** What finds a highlight in a note: its words, its note, or, for a picture alone, the picture. */
    private fun keyOf(h: Highlight): String =
        if (h.picture && h.pictures.isNotEmpty()) norm(Highlights.picturesMarkdown(h.pictures)) else norm(h.text.ifBlank { h.note })
}
