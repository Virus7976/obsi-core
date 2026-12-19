package app.obsi.core.data

import app.obsi.core.*
import app.obsi.core.data.*
import app.obsi.core.obsidian.*
import app.obsi.core.ui.*
import app.obsi.core.update.*
import app.obsi.core.link.*
import app.obsi.core.share.*

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode


/**
 * Builds the reader's page from the article HTML. The page is one piece of text, like the
 * transcript in ObsiRead, so a highlight can start and end anywhere. Each word gets a number,
 * and that number is what a highlight and the reading place are saved by. (The word's "start"
 * is that number too, so code made for times works without change.)
 */
object ArticleDoc {
    class Built(
        val doc: TranscriptDoc,
        val styles: List<Styled>,
        val images: List<Pair<Int, String>>,
        /** Places a link inside the page can go to: an element's id, and where it starts in the text. */
        val anchors: Map<String, Int> = emptyMap(),
    ) {
        /** The first word at or after where [id] starts, or -1. */
        fun anchorWord(id: String): Int {
            val at = anchors[id] ?: return -1
            val w = doc.words.indexOfFirst { it.charEnd > at }
            return w
        }
    }

    /** The last few pages built, so opening an article again, or listening to it, skips the build. */
    private val recent = object : LinkedHashMap<String, Built>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Built>?) = size > 4
    }

    /**
     * Where big pages are kept once built, so a book opens without building it again: a whole Bible took
     * 20 seconds to build each time it was opened. Null keeps them in memory only. The app sets it.
     */
    @Volatile var diskCache: java.io.File? = null

    /** Change this when [build] gives a different result, so kept pages are built again. */
    private const val BUILD_VER = 2

    /** Pages smaller than this build fast enough, and are not kept on disk. */
    private const val KEEP_OVER = 200_000

    /**
     * True for a page whose words must stay as older versions cut them: Chinese, Japanese and Thai text was one
     * "word" per run of letters between spaces, so a whole sentence was one word. Highlights and the reading place
     * are saved by word number, so a page that already has them keeps the old cut. Pages with no such text are the
     * same either way. Every page keeps the old cut until the app calls [keepOldCut], which knows the pages that
     * had highlights before; from then on every other page gets real words.
     */
    @Volatile var keepWholeRuns: (id: String) -> Boolean = { true }

    /**
     * Sets [keepWholeRuns] from a list written down once. Call it when the library has loaded, with every page
     * that has highlights or a reading place: the first call after this version writes those ids into [file];
     * every later call only reads the list back. So pages from before keep their words, and pages added after
     * (or opened for the first time) get real words, even once they have highlights of their own.
     */
    fun keepOldCut(file: java.io.File, ids: () -> Collection<String>) {
        val old: Set<String> = runCatching {
            if (file.exists()) file.readLines().filter { it.isNotBlank() }.toSet()
            else ids().toSet().also { set ->
                file.parentFile?.mkdirs()
                val tmp = java.io.File(file.path + ".tmp")
                tmp.writeText(set.joinToString("\n"))
                if (!tmp.renameTo(file)) tmp.delete()
            }
        }.getOrDefault(emptySet())
        keepWholeRuns = { it in old }
    }

    /** The key a page built with real Chinese, Japanese or Thai words is kept under. */
    private const val SPLIT_TAG = "|cjk2"

    /** Whether a built page has text that the two cuts make different, worked out once per page: a Bible is 4 million letters. */
    private val splitKnown = java.util.Collections.synchronizedMap(java.util.WeakHashMap<Built, Boolean>())

    private fun hasSplit(b: Built): Boolean = splitKnown.getOrPut(b) { hasSplitText(b.doc.text) }

    private fun remembered(key: String): Built? = synchronized(recent) { recent[key] }

    private fun keep(key: String, built: Built) { synchronized(recent) { recent[key] = built } }

    private fun readKept(key: String, ok: (Built) -> Boolean = { true }): Built? {
        val f = diskCache?.let { java.io.File(it, BuiltFile.name(key)) }?.takeIf { it.exists() } ?: return null
        val b = BuiltFile.read(f)?.takeIf(ok) ?: return null
        f.setLastModified(System.currentTimeMillis())
        keep(key, b)
        return b
    }

    private fun writeKept(key: String, built: Built) {
        val f = diskCache?.let { java.io.File(it, BuiltFile.name(key)) } ?: return
        // Written on another thread, so the first open is not slower.
        Thread { BuiltFile.write(f, built) }.apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /**
     * One page out of the caches, or built. A page with no Chinese, Japanese or Thai text is the same in both
     * cuts, so it stays under its old [base] key and a big book kept before this version is not built again.
     */
    private fun fromCaches(id: String, base: String, keepOnDisk: (String) -> Boolean, html: () -> String?, title: String, byline: String, lead: String): Built? {
        val whole = keepWholeRuns(id)
        if (whole) {
            remembered(base)?.let { if (!hasSplit(it)) return it }
            remembered("$base|whole")?.let { return it }
        } else {
            remembered(base + SPLIT_TAG)?.let { return it }
            remembered(base)?.let { if (!hasSplit(it)) return it }
        }
        if (whole) {
            readKept("$base|whole")?.let { return it }
            // Kept before this version: built the old way, which is what this page needs.
            readKept(base)?.let { return it }
        } else {
            readKept(base + SPLIT_TAG)?.let { return it }
            // Kept before this version. Fine unless it holds text that is now cut into real words.
            readKept(base) { !hasSplit(it) }?.let { return it }
        }
        val h = html() ?: return null
        val built = build(h, title, byline, lead, splitRuns = !whole)
        val split = hasSplit(built)
        val key = when {
            !split -> base
            whole -> "$base|whole"
            else -> base + SPLIT_TAG
        }
        keep(key, built)
        if (keepOnDisk(h)) writeKept(key, built)
        return built
    }

    /** [build], kept for the last few pages, and big ones on disk. [id] names the article; a changed page is built again. */
    fun cached(id: String, html: String, title: String = "", byline: String = "", lead: String = ""): Built {
        val key = "$id|${html.length}|${html.hashCode()}|$title|$byline|$lead|$BUILD_VER"
        return fromCaches(id, key, { html.length > KEEP_OVER }, { html }, title, byline, lead)!!
    }

    /**
     * Like [cached], but a page kept on disk is found by [stamp] (which changes when the page does, like
     * its file's size and time), so the HTML is only read when the page has to be built. Reading a whole
     * Bible's HTML only to check it took seconds. Null when there is no HTML.
     */
    fun cached(id: String, stamp: String?, title: String, byline: String, lead: String, html: () -> String?): Built? {
        if (stamp == null) return html()?.let { cached(id, it, title, byline, lead) }
        val key = "$id|stamp:$stamp|$title|$byline|$lead|$BUILD_VER"
        return fromCaches(id, key, { it.length > KEEP_OVER }, html, title, byline, lead)
    }

    /**
     * The pictures between a highlight's first word [w0] and last word [w1], in page order. [chars] is the
     * selection it was made from: a selection that runs over a picture into the next line keeps the picture.
     */
    fun picturesIn(built: Built, w0: Int, w1: Int, chars: IntRange = IntRange.EMPTY): List<String> {
        val words = built.doc.words
        if (w0 < 0 || w1 < w0 || w1 > words.lastIndex) return emptyList()
        val from = if (chars.isEmpty()) words[w0].charStart else minOf(words[w0].charStart, chars.first)
        val to = if (chars.isEmpty()) words[w1].charEnd else maxOf(words[w1].charEnd, chars.last)
        return built.images.filter { it.first in from..to }.map { it.second }
    }

    /** Stands in for a picture in the text. The reader draws the picture there. */
    const val IMAGE_CHAR = Styled.IMAGE_CHAR

    /**
     * [title] and [byline] go at the top of the page. They are not words, so a highlight never starts in
     * them. [lead] is the main picture, shown above the title when the article does not open with it.
     * [splitRuns] cuts Chinese, Japanese and Thai text into real words (see [keepWholeRuns] for why it is off
     * unless asked: word numbers are what highlights are saved by).
     */
    fun build(html: String, title: String = "", byline: String = "", lead: String = "", splitRuns: Boolean = false): Built {
        val root = Jsoup.parseBodyFragment(html).body()
        val sb = StringBuilder()
        val words = ArrayList<Word>()
        val paras = ArrayList<Para>()
        val headings = ArrayList<IntRange>()
        val styles = ArrayList<Styled>()
        val images = ArrayList<Pair<Int, String>>()
        val skip = ArrayList<IntRange>()
        val anchors = HashMap<String, Int>()

        var paraStart = -1
        var paraFirst = -1
        // Where a raised or big number ended: "16For" is the number 16 and the word "For".
        var wordBreak = -1
        // Where the last poem line ended, so the next one goes right under it.
        var tightEnd = -1

        fun endBlock() {
            if (paraStart >= 0) {
                if (words.size > paraFirst) paras += Para(paraStart, sb.length, paraFirst.toDouble(), paraFirst, words.lastIndex)
                sb.append("\n\n")
            }
            paraStart = -1
            paraFirst = -1
        }

        fun startBlock() {
            if (paraStart < 0) {
                paraStart = sb.length
                paraFirst = words.size
            }
        }

        fun mark(e: Element) {
            val id = e.id()
            if (id.isNotEmpty()) anchors.putIfAbsent(id, sb.length)
        }

        fun addText(raw: String) {
            if (raw.isEmpty()) return
            startBlock()
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c.isWhitespace()) {
                    if (sb.isNotEmpty() && sb.last() != ' ' && sb.last() != '\n' && sb.length > paraStart) sb.append(' ')
                    i++
                    continue
                }
                var j = i
                while (j < raw.length && !raw[j].isWhitespace()) j++
                val c0 = sb.length
                // Chinese, Japanese and Thai put no spaces between words: such a run is cut into its real words.
                val cuts = if (splitRuns) splitWords(raw, i, j) else null
                // A word right after a link or bold part with no space is the same word on the page.
                // Not in Chinese, Japanese or Thai, where two runs side by side are two words.
                val glued = c0 > paraStart && c0 != wordBreak && sb.last() != ' ' && sb.last() != '\n' && words.isNotEmpty() && words.last().charEnd == c0 &&
                    !(cuts != null && isSplitChar(sb.last()))
                sb.append(raw, i, j)
                if (cuts == null) {
                    if (glued) {
                        val w = words.removeAt(words.lastIndex)
                        words += w.copy(charEnd = sb.length)
                    } else {
                        words += Word(words.size.toDouble(), c0, sb.length)
                    }
                } else {
                    for ((k, end) in cuts.withIndex()) {
                        val from = if (k == 0) c0 else c0 + (cuts[k - 1] - i)
                        val to = c0 + (end - i)
                        if (k == 0 && glued) {
                            val w = words.removeAt(words.lastIndex)
                            words += w.copy(charEnd = to)
                        } else {
                            words += Word(words.size.toDouble(), from, to)
                        }
                    }
                }
                i = j
            }
        }

        fun inline(n: Node) {
            when (n) {
                is TextNode -> addText(n.wholeText)
                is Element -> {
                    mark(n)
                    val tag = n.tagName()
                    if (tag == "br") { if (paraStart >= 0) sb.append('\n'); return }
                    if (tag == "img") return
                    val s0 = sb.length
                    n.childNodes().forEach { inline(it) }
                    val e = sb.length
                    if (e > s0) when (tag) {
                        // A link in a heading (often back to the contents) reads as part of the heading, not as a link.
                        "a" -> if (n.parents().none { it.tagName().length == 2 && it.tagName()[0] == 'h' && it.tagName()[1] in '1'..'6' })
                            n.attr("href").takeIf { it.isNotBlank() }?.let { styles += Styled(s0 until e, "link", it) }
                        "em", "i" -> styles += Styled(s0 until e, "em")
                        "strong", "b" -> styles += Styled(s0 until e, "strong")
                        "code" -> styles += Styled(s0 until e, "code")
                        "sub" -> styles += Styled(s0 until e, "sub")
                        "big" -> { styles += Styled(s0 until e, "big"); wordBreak = e }
                        "sup" -> {
                            wordBreak = e
                            styles += Styled(s0 until e, "sup")
                            // Only a mark that links to its note, or sits in brackets: "m<sup>2</sup>" stays.
                            val mark = sb.substring(s0, e).trim()
                            if (footnote.matches(mark) && (n.selectFirst("a") != null || n.parent()?.tagName() == "a" || mark.startsWith("["))) skip += s0 until e
                        }
                    }
                }
            }
        }

        fun image(src: String) {
            endBlock()
            images += sb.length to src
            sb.append(IMAGE_CHAR)
            sb.append("\n\n")
        }

        fun block(el: Element, depth: Int = 0, inQuote: Boolean = false) {
            for (n in el.childNodes()) {
                if (n is TextNode) {
                    if (n.isBlank) continue
                    inline(n)
                    continue
                }
                if (n !is Element) continue
                mark(n)
                when (val tag = n.tagName()) {
                    "h1", "h2", "h3", "h4", "h5", "h6" -> {
                        endBlock()
                        // A note's title ("Footnote from Genesis 1:6, Back") is text, not a part of the book.
                        if (isNote(n)) {
                            startBlock()
                            n.childNodes().forEach { inline(it) }
                            endBlock()
                            continue
                        }
                        val s0 = sb.length
                        n.childNodes().forEach { inline(it) }
                        if (sb.length > s0) {
                            headings += s0 until sb.length
                            styles += Styled(s0 until sb.length, "heading", level = tag[1] - '0')
                        }
                        endBlock()
                    }
                    "p" -> {
                        endBlock()
                        val tight = n.hasAttr("data-tight")
                        // One line of a poem after another: a line break, not a new paragraph's gap.
                        if (tight && tightEnd == sb.length && sb.endsWith("\n\n")) sb.setLength(sb.length - 1)
                        val s0 = sb.length
                        n.childNodes().forEach { if (it is Element && it.tagName() == "img") Unit else inline(it) }
                        if (inQuote && sb.length > s0) styles += Styled(s0 until sb.length, "quote")
                        n.attr("data-indent").toIntOrNull()?.let { if (sb.length > s0) styles += Styled(s0 until sb.length, "indent", level = it) }
                        endBlock()
                        if (tight) tightEnd = sb.length
                        n.select("img").forEach { image(it.attr("src")) }
                    }
                    "ul", "ol" -> {
                        endBlock()
                        var k = 1
                        for (li in n.children().filter { it.tagName() == "li" }) {
                            endBlock()
                            val mark = if (tag == "ol") "${k++}. " else "•  "
                            startBlock()
                            val m0 = sb.length
                            sb.append("    ".repeat(depth)).append(mark)
                            styles += Styled(m0 until sb.length, "bullet")
                            // A list item may hold a list of its own.
                            for (c in li.childNodes()) {
                                if (c is Element && (c.tagName() == "ul" || c.tagName() == "ol")) { endBlock(); block(Element("div").appendChild(c.clone()), depth + 1) }
                                else if (c is Element && c.tagName() == "p") inline(c)
                                else inline(c)
                            }
                            endBlock()
                        }
                    }
                    "blockquote" -> {
                        endBlock()
                        val s0 = sb.length
                        val before = styles.size
                        block(n, depth, inQuote = true)
                        endBlock()
                        // Paragraphs inside already have their quote line: one more over all of them drew two lines.
                        val marked = (before until styles.size).any { styles[it].kind == "quote" }
                        if (!marked && sb.length > s0) styles += Styled(s0 until (sb.length - 2).coerceAtLeast(s0 + 1), "quote")
                    }
                    "pre" -> {
                        endBlock()
                        startBlock()
                        val s0 = sb.length
                        // Code keeps its lines. Its words are still words, so it can be highlighted.
                        n.wholeText().trimEnd().lines().forEachIndexed { i, line ->
                            if (i > 0) sb.append('\n')
                            addText(line.replace("\t", "    "))
                        }
                        if (sb.length > s0) styles += Styled(s0 until sb.length, "pre")
                        endBlock()
                    }
                    "comment" -> {
                        val depth = n.attr("depth").toIntOrNull() ?: 0
                        endBlock()
                        val c0 = sb.length
                        n.selectFirst("cmeta")?.let { m ->
                            startBlock()
                            val m0 = sb.length
                            m.childNodes().forEach { inline(it) }
                            if (sb.length > m0) {
                                styles += Styled(m0 until sb.length, "cmeta")
                                // Each name in its own colour: who wrote it, and who it answers.
                                val hues = listOf(n.attr("hue"), n.attr("phue")).map { it.toIntOrNull() ?: 0 }
                                val metaText = sb.substring(m0)
                                var from = 0
                                m.select("b").forEachIndexed { i, b ->
                                    val name = b.text()
                                    val at = if (name.isEmpty()) -1 else metaText.indexOf(name, from)
                                    if (at >= 0) {
                                        styles += Styled(m0 + at until m0 + at + name.length, "cauthor", level = hues.getOrElse(i) { 0 })
                                        from = at + name.length
                                    }
                                }
                            }
                            endBlock()
                            // The comment sits right under its author line: one line break, not a paragraph gap.
                            if (sb.endsWith("\n\n")) sb.setLength(sb.length - 1)
                        }
                        n.selectFirst("cbody")?.let { block(it, depth) }
                        endBlock()
                        if (sb.length - 2 > c0) {
                            styles += Styled(c0 until sb.length - 2, "thread", level = depth)
                            // A new top comment starts a new conversation: a line above it sets it apart.
                            if (depth == 0 && n.previousElementSibling()?.tagName() == "comment") styles += Styled(c0 until c0 + 1, "threadtop")
                        }
                    }
                    "img" -> image(n.attr("src"))
                    "figure" -> {
                        n.select("img").forEach { image(it.attr("src")) }
                        n.selectFirst("figcaption")?.let { cap ->
                            endBlock()
                            val s0 = sb.length
                            cap.childNodes().forEach { inline(it) }
                            if (sb.length > s0) styles += Styled(s0 until sb.length, "caption")
                            endBlock()
                        }
                    }
                    "hr" -> { endBlock(); sb.append("· · ·\n\n"); styles += Styled((sb.length - 7) until (sb.length - 2), "rule") }
                    "table" -> {
                        endBlock()
                        // Each row is one line of text, its cells split by "  |  ", so search, Listen and
                        // highlights still read the words. A "tablerow" mark lets the page draw them as a grid.
                        val rows = n.select("tr").map { tr -> tr to tr.children().filter { it.tagName() == "td" || it.tagName() == "th" } }.filter { it.second.isNotEmpty() }
                        rows.forEachIndexed { r, (_, cells) ->
                            startBlock()
                            val r0 = sb.length
                            cells.forEachIndexed { i, c ->
                                if (i > 0) { val d0 = sb.length; sb.append("  |  "); styles += Styled(d0 until sb.length, "bullet") }
                                // An empty cell still needs a place in the row.
                                val c0 = sb.length
                                inline(c)
                                if (sb.length == c0) { startBlock(); sb.append(' ') }
                            }
                            val head = cells.all { it.tagName() == "th" }
                            val flags = (if (head) 1 else 0) or (if (r == 0) 2 else 0) or (if (r == rows.lastIndex) 4 else 0)
                            if (sb.length > r0) styles += Styled(r0 until sb.length, "tablerow", level = flags)
                            endBlock()
                            // Rows touch: one line break between them, not a blank line.
                            if (r < rows.lastIndex && sb.endsWith("\n\n")) sb.setLength(sb.length - 1)
                        }
                    }
                    "a", "em", "i", "strong", "b", "code", "span", "sup", "sub", "br", "big", "small" -> inline(n)
                    else -> {
                        // div, section, article and the like: walk inside.
                        val hasBlocks = n.children().any { it.tagName() in blockTags }
                        if (hasBlocks) block(n, depth, inQuote)
                        else {
                            endBlock()
                            val s0 = sb.length
                            n.childNodes().forEach { inline(it) }
                            if (inQuote && sb.length > s0) styles += Styled(s0 until sb.length, "quote")
                            endBlock()
                        }
                    }
                }
            }
        }

        val firstImage = root.selectFirst("img")?.attr("src")
        val opensWithImage = firstImage != null && root.text().isNotEmpty() &&
            root.html().indexOf("<img") < root.html().indexOf(root.text().take(20).ifEmpty { "\u0000" }).let { if (it < 0) Int.MAX_VALUE else it }
        // The main picture is shown only where the article itself has it. Nothing is added, like the Web Clipper.
        if (title.isNotBlank()) {
            val t0 = sb.length
            sb.append(title.trim())
            styles += Styled(t0 until sb.length, "title")
            sb.append('\n')
            if (byline.isNotBlank()) {
                val b0 = sb.length
                sb.append(byline.trim())
                styles += Styled(b0 until sb.length, "byline")
                sb.append('\n')
            }
            sb.append('\n')
        }
        block(root)
        endBlock()
        // Drop the blank lines at the end, but keep every range inside the text.
        var end = sb.length
        while (end > 0 && sb[end - 1] == '\n') end--
        val text = sb.substring(0, end)
        fun fit(r: IntRange) = r.first..minOf(r.last, text.length - 1)
        val doc = TranscriptDoc(
            text = text,
            words = words,
            paras = paras.map { if (it.charEnd > text.length) it.copy(charEnd = text.length) else it },
            headings = headings.map(::fit).filter { !it.isEmpty() },
            stamps = emptyList(),
            skip = skip.map(::fit).filter { !it.isEmpty() },
        )
        return Built(doc, styles.map { it.copy(range = fit(it.range)) }.filter { !it.range.isEmpty() }, images.filter { it.first < text.length }, anchors)
    }

    private val noteKind = Regex("""(foot|end|rear)notes?|doc-(foot|end)notes?|\bnotes?\b""", RegexOption.IGNORE_CASE)
    private val notesTitle = Regex("""(foot|end)?notes""", RegexOption.IGNORE_CASE)
    private val backEnd = Regex("""\(\s*back\s*\)$""", RegexOption.IGNORE_CASE)
    private val backWord = Regex("""[(\[]?\s*(back|return|go back|↩|↑|⤴)\s*[)\]]?""", RegexOption.IGNORE_CASE)

    /**
     * True for a heading that belongs to a footnote, not to the book: it sits in a part an EPUB marks as notes,
     * or it holds a "Back" link to where the note was called. A Bible can have thousands, and each one filled
     * Contents.
     */
    /** Letters of the scripts that write words with no spaces between them: Chinese, Japanese, Thai, Lao, Khmer, Burmese. */
    internal fun isSplitChar(c: Char): Boolean {
        if (c.code < 0x0E00) return false
        return when (Character.UnicodeScript.of(c.code)) {
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
            Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER,
            Character.UnicodeScript.MYANMAR -> true
            else -> false
        }
    }

    /** True when [text] has any letter that [build] cuts into real words. */
    internal fun hasSplitText(text: CharSequence): Boolean {
        for (k in text.indices) if (text[k].code >= 0x0E00 && isSplitChar(text[k])) return true
        return false
    }

    /**
     * Where the words of [raw] from [i] to [j] (a run with no spaces) end, as offsets into [raw]; the last is [j].
     * Null when the run has no Chinese, Japanese or Thai letter, so every other run stays one word as before.
     * Marks like 。 or 」 join the word before them, as "end." does in English; a mark at the start joins the
     * word after it.
     */
    internal fun splitWords(raw: String, i: Int, j: Int): List<Int>? {
        var any = false
        for (k in i until j) if (isSplitChar(raw[k])) { any = true; break }
        if (!any) return null
        val it = java.text.BreakIterator.getWordInstance(java.util.Locale.ROOT)
        it.setText(raw.substring(i, j))
        val ends = ArrayList<Int>()
        var start = 0
        var end = it.next()
        // A start of marks only (an opening quote) waits for the word after it.
        var pending = false
        while (end != java.text.BreakIterator.DONE) {
            var letter = false
            for (k in start until end) if (Character.isLetterOrDigit(raw[i + k])) { letter = true; break }
            when {
                letter -> { ends += i + end; pending = false }
                ends.isEmpty() -> pending = true
                else -> ends[ends.lastIndex] = i + end
            }
            start = end
            end = it.next()
        }
        if (ends.isEmpty()) return listOf(j)
        ends[ends.lastIndex] = j
        return ends
    }

    internal fun isNote(h: Element): Boolean {
        var e: Element? = h
        while (e != null) {
            if (e.tagName() == "aside") return true
            val kind = e.attr("epub:type") + " " + e.attr("role")
            if (kind.isNotBlank() && noteKind.containsMatchIn(kind)) return true
            e = e.parent()
        }
        val said = h.text().trim()
        if (notesTitle.matches(said) || backEnd.containsMatchIn(said)) return true
        return h.select("a").any { backWord.matches(it.text().trim()) }
    }

    /** A footnote mark: "20", "[3]", "[a]", "[note 1]", "343379380" (marks run together), "*". */
    private val footnote = Regex("""\[?(?:\d{1,12}|[a-z]|note \d{1,3}|[*†‡])\]?(?:,?\s?\[?\d{1,4}\]?)*""", RegexOption.IGNORE_CASE)

    private val blockTags = setOf("p", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "blockquote", "pre", "figure", "img", "table", "hr", "div", "section", "article", "comment", "cbody")
}
