package app.obsi.core.export

import app.obsi.core.data.Highlight
import app.obsi.core.data.HighlightColors
import app.obsi.core.data.Line
import app.obsi.core.data.TranscriptTurns
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One neutral document that every Obsi app can fill (an article, a book, a transcript, course notes) and that
 * writes itself out in every format: [markdown] (Obsidian-ready), [html] (one self-contained page), [text], EPUB
 * ([ExportEpub]) and PDF ([ExportPdf], Android only). Everything here but PDF is pure Kotlin and tested on the
 * computer.
 *
 * ```
 * val doc = ExportDoc(
 *     title = item.title, author = item.author, url = item.url, kind = "article", app = "ObsiRead",
 *     blocks = ExportDoc.blocksFromHtml(item.html, item.url),
 *     highlights = item.highlights.map { ExportDoc.Mark.of(it, place = "p. ${page(it)}") },
 *     tags = item.tags, link = Links.readLink(item.id),
 * ).markBody()
 * val md = doc.markdown()
 * ```
 *
 * @property title the name of the thing. Never blank in the files: "Untitled" stands in.
 * @property author who wrote or made it; empty when not known.
 * @property url where it came from on the web; empty for a file of your own.
 * @property site the site's name ("The Atlantic", "YouTube"); empty when not known.
 * @property date when it was published, in milliseconds; 0 when not known.
 * @property kind what it is, one word: "article", "book", "video", "lesson", "transcript". Goes into frontmatter.
 * @property app the app that made the file ("ObsiTube"). Goes into frontmatter and the HTML footer.
 * @property cover a cover or thumbnail picture; null for none.
 * @property blocks the body, in order. Empty for a "highlights only" file.
 * @property highlights the highlights, in reading order. They get their own section at the end.
 * @property tags tags without the `#`.
 * @property link a link that opens the thing in its Obsi app (`obsitube://watch?v=...`); empty for none.
 * @property language the text's language as a BCP 47 code, for EPUB and HTML.
 * @property summary one short paragraph under the title; empty for none.
 * @property properties more frontmatter lines for Markdown, in order (key to value). Keys are used as given.
 * @property timeLink makes the link for a time in seconds, so `12:04` in a transcript or a highlight opens the
 *   video there. Null: times show as plain text.
 * @property openAt makes the app's own link to a place in the item: a second in a video or lesson, the word number
 *   in an article or book. A deep analysis links each point it found to where it is said with it. Null: none.
 */
class ExportDoc(
    val title: String,
    val author: String = "",
    val url: String = "",
    val site: String = "",
    val date: Long = 0L,
    val kind: String = "",
    val app: String = "",
    val cover: Picture? = null,
    val blocks: List<Block> = emptyList(),
    val highlights: List<Mark> = emptyList(),
    val tags: List<String> = emptyList(),
    val link: String = "",
    val language: String = "en",
    val summary: String = "",
    val properties: Map<String, String> = emptyMap(),
    val timeLink: ((Double) -> String)? = null,
    val openAt: ((Double) -> String)? = null,
) {
    /** A picture held in memory: its bytes and type (`image/jpeg`). */
    class Picture(val bytes: ByteArray, val mime: String) {
        /** The picture as a `data:` link, for a self-contained HTML page. */
        fun dataUri(): String = "data:$mime;base64," + Base64.getEncoder().encodeToString(bytes)
        /** The file ending for this picture ("jpg", "png"). */
        val ext: String get() = ExportNames.ext(mime).ifEmpty { "jpg" }
    }

    /** A highlighted stretch of a [Block.Para]: characters [start] (included) to [end] (left out), in colour [color]. */
    data class Span(val start: Int, val end: Int, val color: Int = 0, val note: String = "")

    /** One piece of the body. */
    sealed class Block {
        /** A heading. [level] 1 to 6; 1 is the size of a chapter title. */
        data class Heading(val text: String, val level: Int = 2) : Block()
        /**
         * A paragraph. [spans] are highlights inside it. [at] is its time in seconds, for a transcript. [who] is who
         * starts speaking here, in a transcript with speaker changes: a name, or "Speaker 2" when [named] is false.
         * The Markdown and HTML show it in bold only when [named]; AI reads it as "[Gary]" or "[Speaker 2]".
         */
        data class Para(val text: String, val spans: List<Span> = emptyList(), val at: Double? = null, val who: String? = null, val named: Boolean = false) : Block()
        /** Words quoted from someone else. */
        data class Quote(val text: String) : Block()
        /**
         * One line of a list. [number] is its place in a numbered list, null for a bulleted one. [links] (label to
         * address) follow the words, like the times a point is said at; only the e-book shows them as links.
         */
        data class Bullet(val text: String, val number: Int? = null, val links: List<Pair<String, String>> = emptyList()) : Block()
        /** A picture: [src] is its web address (or a name), [picture] its bytes once fetched ([withPictures]). */
        class Image(val src: String, val alt: String = "", val caption: String = "", val picture: Picture? = null) : Block()
        /** Text kept exactly as it is, in a fixed-width font. */
        data class Code(val text: String) : Block()
        /** A line across the page, between parts. */
        object Rule : Block()
    }

    /**
     * One highlight. [color] is an index into [HighlightColors]. [place] says where it is for people ("p. 12",
     * "Chapter 3"); [at] is its time in seconds in a video or lesson (shown as `12:04`, linked with
     * [ExportDoc.timeLink]). [id] becomes the Obsidian block id. [link] opens it in its app.
     */
    data class Mark(
        val text: String,
        val color: Int = 0,
        val note: String = "",
        val place: String = "",
        val at: Double? = null,
        val id: String = "",
        val tags: List<String> = emptyList(),
        val made: Long = 0L,
        val link: String = "",
    ) {
        companion object {
            /**
             * A [Mark] from a core [Highlight]. [timed] true (ObsiTube, ObsiLearn) puts its start time in [at];
             * articles and books pass [place] instead.
             */
            fun of(h: Highlight, place: String = "", timed: Boolean = false, link: String = ""): Mark = Mark(
                text = h.text, color = h.color, note = h.note, place = place,
                at = if (timed) h.startSec else null, id = h.id, tags = h.tags, made = h.createdAt, link = link,
            )
        }
    }

    /** The same document with other parts. Pass only what changes. */
    fun copy(
        title: String = this.title, blocks: List<Block> = this.blocks, highlights: List<Mark> = this.highlights,
        cover: Picture? = this.cover, summary: String = this.summary, tags: List<String> = this.tags,
    ) = ExportDoc(title, author, url, site, date, kind, app, cover, blocks, highlights, tags, link, language, summary, properties, timeLink, openAt)

    /** Only the highlights, no body: "Highlights only". */
    fun onlyHighlights(): ExportDoc = copy(blocks = emptyList())

    /** The body without the highlights section. */
    fun withoutHighlights(): ExportDoc = copy(highlights = emptyList())

    /** True when there is nothing to write: no body, no highlights and no summary. */
    val isEmpty: Boolean get() = blocks.isEmpty() && highlights.isEmpty() && summary.isBlank()

    /** The title to show: "Untitled" when blank. */
    val shownTitle: String get() = title.trim().ifEmpty { "Untitled" }

    /**
     * Marks each highlight inside the body: where a paragraph holds a highlight's words (spaces and case do not
     * matter), that stretch gets a [Span] in its colour. A highlight whose words are not found in one paragraph
     * stays only in the highlights section. Spans already there are kept.
     */
    fun markBody(): ExportDoc {
        if (highlights.isEmpty() || blocks.isEmpty()) return this
        val out = blocks.map { b ->
            if (b !is Block.Para) return@map b
            val added = highlights.mapNotNull { m -> find(b.text, m.text)?.let { r -> Span(r.first, r.last + 1, m.color, m.note) } }
            if (added.isEmpty()) b else b.copy(spans = (b.spans + added).sortedBy { it.start })
        }
        return copy(blocks = out)
    }

    /** Fills in each picture's bytes with [load] (by its src); pictures it cannot load keep their link. */
    suspend fun withPictures(load: suspend (String) -> Picture?): ExportDoc {
        var n = 0
        val out = blocks.map { b ->
            if (b is Block.Image && b.picture == null && b.src.isNotBlank() && n < MAX_PICTURES) {
                n++
                val p = runCatching { load(b.src) }.getOrNull()
                if (p != null) Block.Image(b.src, b.alt, b.caption, p) else b
            } else b
        }
        return copy(blocks = out)
    }

    // ------------------------------------------------------------------ Markdown

    /**
     * Markdown for Obsidian: YAML frontmatter (title, author, source, published, exported, type, app, obsi link,
     * tags), the body with `==highlights==` in place and `[12:04](link)` times, then a Highlights section with one
     * `[!quote]` callout per highlight (colour, time or place), the note under the words, and a `^block-id` so other
     * notes can link straight to it. Callouts are never folded.
     */
    fun markdown(): String = buildString {
        append("---\n")
        yaml("title", shownTitle)
        if (author.isNotBlank()) yaml("author", author)
        if (url.isNotBlank()) yaml("source", url)
        if (site.isNotBlank()) yaml("site", site)
        if (date > 0) yaml("published", day(date))
        yaml("exported", day(System.currentTimeMillis()))
        if (kind.isNotBlank()) yaml("type", kind)
        if (app.isNotBlank()) yaml("app", app)
        if (link.isNotBlank()) yaml("obsi", link)
        if (highlights.isNotEmpty()) append("highlights: ").append(highlights.size).append('\n')
        properties.forEach { (k, v) -> if (k.isNotBlank()) yaml(k.trim(), v) }
        val tagList = cleanTags(tags)
        if (tagList.isNotEmpty()) { append("tags:\n"); tagList.forEach { append("  - ").append(it).append('\n') } }
        append("---\n\n")
        append("# ").append(mdInline(shownTitle)).append("\n\n")
        val by = listOf(author, site, if (date > 0) day(date) else "").filter { it.isNotBlank() }
        if (by.isNotEmpty() || url.isNotBlank()) {
            append('*').append(by.joinToString(" · ") { mdInline(it) })
            if (url.isNotBlank()) append(if (by.isEmpty()) "" else " · ").append("[Source](").append(mdUrl(url)).append(")")
            append("*\n\n")
        }
        if (summary.isNotBlank()) append("> [!abstract] Summary\n").append(quoteLines(mdInline(summary))).append("\n\n")
        blocks.forEach { b ->
            when (b) {
                is Block.Heading -> append("#".repeat(b.level.coerceIn(1, 6).coerceAtLeast(2))).append(' ').append(mdInline(b.text)).append("\n\n")
                is Block.Para -> {
                    b.at?.let { t -> append(timeMd(t)).append(' ') }
                    if (b.who != null && b.named) append("**").append(mdInline(b.who)).append(":** ")
                    append(mdSpans(b.text, b.spans)).append("\n\n")
                }
                is Block.Quote -> append(quoteLines(mdInline(b.text))).append("\n\n")
                is Block.Bullet -> append(if (b.number != null) "${b.number}. " else "- ").append(mdInline(b.text)).append('\n')
                is Block.Image -> append("![").append(mdInline(b.alt.ifBlank { b.caption })).append("](").append(mdUrl(b.src)).append(")\n")
                    .append(if (b.caption.isNotBlank()) "*${mdInline(b.caption)}*\n\n" else "\n")
                is Block.Code -> append("```\n").append(b.text.replace("```", "``\u200B`")).append("\n```\n\n")
                Block.Rule -> append("---\n\n")
            }
        }
        if (highlights.isNotEmpty()) {
            if (blocks.isNotEmpty()) append("\n")
            append("## Highlights\n\n")
            highlights.forEach { m ->
                val head = listOfNotNull(
                    HighlightColors.getOrNull(m.color)?.emoji,
                    m.at?.let { timeMd(it, m.link) } ?: m.place.takeIf { it.isNotBlank() }?.let { p -> if (m.link.isNotBlank()) "[${mdInline(p)}](${mdUrl(m.link)})" else mdInline(p) },
                ).joinToString(" ")
                append("> [!quote]").append(if (head.isNotBlank()) " $head" else "").append('\n')
                append(quoteLines("==" + mdInline(m.text).replace("\n", "==\n==") + "==")).append('\n')
                if (m.note.isNotBlank()) append(">\n").append(quoteLines(mdInline(m.note))).append('\n')
                val t = cleanTags(m.tags)
                if (t.isNotEmpty()) append(">\n> ").append(t.joinToString(" ") { "#$it" }).append('\n')
                blockId(m.id)?.let { append("\n^").append(it).append('\n') }
                append('\n')
            }
        }
    }.trimEnd() + "\n"

    private fun StringBuilder.yaml(key: String, value: String) {
        append(key).append(": ").append(yamlString(value)).append('\n')
    }

    private fun timeMd(t: Double, link: String = ""): String {
        val c = ExportNames.clock(t)
        val href = link.ifBlank { timeLink?.invoke(t).orEmpty() }
        return if (href.isNotBlank()) "[$c](${mdUrl(href)})" else "**$c**"
    }

    private fun mdSpans(text: String, spans: List<Span>): String {
        val clean = fitSpans(text, spans)
        if (clean.isEmpty()) return mdInline(text)
        val sb = StringBuilder()
        var at = 0
        clean.forEach { s ->
            sb.append(mdInline(text.substring(at, s.start)))
            // Each line of a highlight gets its own marks: == does not run across a line break.
            sb.append(text.substring(s.start, s.end).split('\n').joinToString("\n") { line -> if (line.isBlank()) line else "==${mdInline(line.trim())}==" })
            at = s.end
        }
        sb.append(mdInline(text.substring(at)))
        return sb.toString()
    }

    // ------------------------------------------------------------------ HTML

    /** How the HTML page picks its colours. */
    enum class Theme { Auto, Light, Dark }

    /**
     * One self-contained HTML page: pictures put inside it (call [withPictures] first to fetch web pictures),
     * styles inside it, light or dark by the phone's setting ([Theme.Auto]), and print-ready (white paper, no dark,
     * links show their address, quotes never split across pages). Highlights show in their colour in the body and
     * again in a Highlights section with their notes.
     */
    fun html(theme: Theme = Theme.Auto): String = buildString {
        append("<!DOCTYPE html>\n<html lang=\"").append(attr(language)).append("\">\n<head>\n<meta charset=\"utf-8\">\n")
        append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n")
        append("<title>").append(esc(shownTitle)).append("</title>\n")
        if (author.isNotBlank()) append("<meta name=\"author\" content=\"").append(attr(author)).append("\">\n")
        append("<style>\n").append(css(theme)).append("</style>\n</head>\n<body>\n<article>\n<header>\n")
        cover?.let { append("<img class=\"cover\" alt=\"\" src=\"").append(it.dataUri()).append("\">\n") }
        append("<h1>").append(esc(shownTitle)).append("</h1>\n")
        val by = listOf(author, site, if (date > 0) day(date) else "").filter { it.isNotBlank() }
        if (by.isNotEmpty() || url.isNotBlank()) {
            append("<p class=\"by\">").append(by.joinToString(" · ") { esc(it) })
            if (url.isNotBlank()) append(if (by.isEmpty()) "" else " · ").append("<a href=\"").append(attr(url)).append("\">Source</a>")
            append("</p>\n")
        }
        if (summary.isNotBlank()) append("<p class=\"summary\">").append(escBr(summary)).append("</p>\n")
        append("</header>\n")
        var list: String? = null
        fun closeList() { list?.let { append("</").append(it).append(">\n") }; list = null }
        blocks.forEach { b ->
            if (b !is Block.Bullet) closeList()
            when (b) {
                is Block.Heading -> { val l = b.level.coerceIn(2, 6); append("<h$l>").append(esc(b.text)).append("</h$l>\n") }
                is Block.Para -> {
                    append("<p>")
                    b.at?.let { t -> timeHtml(t) }
                    if (b.who != null && b.named) append("<b>").append(esc(b.who)).append(":</b> ")
                    append(htmlSpans(b.text, b.spans)).append("</p>\n")
                }
                is Block.Quote -> append("<blockquote><p>").append(escBr(b.text)).append("</p></blockquote>\n")
                is Block.Bullet -> {
                    val want = if (b.number != null) "ol" else "ul"
                    if (list != want) { closeList(); append("<").append(want).append(">\n"); list = want }
                    append("<li>").append(escBr(b.text)).append("</li>\n")
                }
                is Block.Image -> {
                    val src = b.picture?.dataUri() ?: b.src
                    append("<figure><img alt=\"").append(attr(b.alt)).append("\" src=\"").append(attr(src)).append("\">")
                    if (b.caption.isNotBlank()) append("<figcaption>").append(esc(b.caption)).append("</figcaption>")
                    append("</figure>\n")
                }
                is Block.Code -> append("<pre><code>").append(esc(b.text)).append("</code></pre>\n")
                Block.Rule -> append("<hr>\n")
            }
        }
        closeList()
        if (highlights.isNotEmpty()) {
            append("<section class=\"highlights\">\n<h2>Highlights</h2>\n")
            highlights.forEach { m ->
                append("<blockquote class=\"hl\" style=\"--c:").append(hex(m.color)).append("\"")
                blockId(m.id)?.let { append(" id=\"").append(it).append("\"") }
                append("><p>").append(escBr(m.text)).append("</p>")
                if (m.note.isNotBlank()) append("<p class=\"note\">").append(escBr(m.note)).append("</p>")
                val foot = buildList {
                    HighlightColors.getOrNull(m.color)?.name?.let { add(esc(it)) }
                    m.at?.let { t ->
                        val href = m.link.ifBlank { timeLink?.invoke(t).orEmpty() }
                        add(if (href.isNotBlank()) "<a href=\"${attr(href)}\">${ExportNames.clock(t)}</a>" else ExportNames.clock(t))
                    }
                    if (m.at == null && m.place.isNotBlank()) add(if (m.link.isNotBlank()) "<a href=\"${attr(m.link)}\">${esc(m.place)}</a>" else esc(m.place))
                    cleanTags(m.tags).takeIf { it.isNotEmpty() }?.let { t -> add(t.joinToString(" ") { "#" + esc(it) }) }
                }
                if (foot.isNotEmpty()) append("<footer>").append(foot.joinToString(" · ")).append("</footer>")
                append("</blockquote>\n")
            }
            append("</section>\n")
        }
        val tagList = cleanTags(tags)
        append("<footer class=\"end\">")
        if (tagList.isNotEmpty()) append(tagList.joinToString(" ") { "#" + esc(it) }).append("<br>")
        append(if (app.isNotBlank()) "Saved from ${esc(app)}" else "Saved from Obsi")
        append(" on ").append(day(System.currentTimeMillis()))
        if (link.isNotBlank()) append(" · <a href=\"").append(attr(link)).append("\">Open in the app</a>")
        append("</footer>\n</article>\n</body>\n</html>\n")
    }

    private fun StringBuilder.timeHtml(t: Double) {
        val href = timeLink?.invoke(t).orEmpty()
        val c = ExportNames.clock(t)
        if (href.isNotBlank()) append("<a class=\"t\" href=\"").append(attr(href)).append("\">").append(c).append("</a> ")
        else append("<span class=\"t\">").append(c).append("</span> ")
    }

    private fun htmlSpans(text: String, spans: List<Span>): String {
        val clean = fitSpans(text, spans)
        if (clean.isEmpty()) return escBr(text)
        val sb = StringBuilder()
        var at = 0
        clean.forEach { s ->
            sb.append(escBr(text.substring(at, s.start)))
            sb.append("<mark style=\"--c:").append(hex(s.color)).append("\"")
            if (s.note.isNotBlank()) sb.append(" title=\"").append(attr(s.note)).append("\"")
            sb.append(">").append(escBr(text.substring(s.start, s.end))).append("</mark>")
            at = s.end
        }
        sb.append(escBr(text.substring(at)))
        return sb.toString()
    }

    // ------------------------------------------------------------------ Plain text

    /**
     * Plain words any app opens: the title underlined, who and where it is from, the body (quotes indented,
     * lists with bullets, times as `[12:04]`), then the highlights with their notes.
     */
    fun text(): String = buildString {
        append(shownTitle).append('\n').append("=".repeat(shownTitle.length.coerceIn(3, 60))).append("\n")
        val by = listOf(author, site, if (date > 0) day(date) else "").filter { it.isNotBlank() }
        if (by.isNotEmpty()) append(by.joinToString(" · ")).append('\n')
        if (url.isNotBlank()) append(url).append('\n')
        append('\n')
        if (summary.isNotBlank()) append(summary.trim()).append("\n\n")
        blocks.forEach { b ->
            when (b) {
                is Block.Heading -> append(b.text.trim()).append('\n').append("-".repeat(b.text.trim().length.coerceIn(3, 60))).append("\n\n")
                is Block.Para -> {
                    b.at?.let { append('[').append(ExportNames.clock(it)).append("] ") }
                    if (b.who != null && b.named) append(b.who).append(": ")
                    append(b.text.trim()).append("\n\n")
                }
                is Block.Quote -> append(b.text.trim().lines().joinToString("\n") { "    $it" }).append("\n\n")
                is Block.Bullet -> append(if (b.number != null) "${b.number}. " else "• ").append(b.text.trim()).append('\n')
                is Block.Image -> if (b.caption.isNotBlank() || b.alt.isNotBlank()) append("[Picture: ").append(b.caption.ifBlank { b.alt }).append("]\n\n")
                is Block.Code -> append(b.text.lines().joinToString("\n") { "    $it" }).append("\n\n")
                Block.Rule -> append("* * *\n\n")
            }
        }
        if (highlights.isNotEmpty()) {
            if (blocks.isNotEmpty()) append("\nHighlights\n----------\n\n")
            highlights.forEach { m ->
                append('“').append(m.text.trim()).append("”\n")
                if (m.note.isNotBlank()) append("    ").append(m.note.trim().replace("\n", "\n    ")).append('\n')
                val foot = listOfNotNull(
                    HighlightColors.getOrNull(m.color)?.name,
                    m.at?.let { ExportNames.clock(it) } ?: m.place.takeIf { it.isNotBlank() },
                    cleanTags(m.tags).takeIf { it.isNotEmpty() }?.joinToString(" ") { "#$it" },
                )
                if (foot.isNotEmpty()) append("    ").append(foot.joinToString(" · ")).append('\n')
                append('\n')
            }
        }
    }.trimEnd() + "\n"

    companion object {
        /** At most this many pictures are fetched by [withPictures]; the rest keep their link. */
        const val MAX_PICTURES = 300

        /**
         * The body of a web page or a saved article as [Block]s: headings, paragraphs, quotes, lists, pictures with
         * captions, code and lines. Scripts, menus, forms and buttons are left out. Picture links are made absolute
         * with [baseUrl]. Links inside text keep only their words.
         */
        fun blocksFromHtml(html: String, baseUrl: String = ""): List<Block> {
            val doc = org.jsoup.Jsoup.parse(html, baseUrl)
            doc.select("script, style, noscript, template, iframe, form, button, input, select, nav, svg").remove()
            val root = doc.selectFirst("article") ?: doc.body() ?: return emptyList()
            val out = ArrayList<Block>()
            walk(root, out)
            return out
        }

        private val blockTags = setOf(
            "p", "h1", "h2", "h3", "h4", "h5", "h6", "blockquote", "ul", "ol", "li", "pre", "img", "figure", "hr",
            "table", "div", "section", "article", "main", "header", "footer", "aside", "dl", "picture",
        )

        private fun walk(el: org.jsoup.nodes.Element, out: MutableList<Block>) {
            val loose = StringBuilder()
            fun flush() {
                val t = squash(loose.toString())
                if (t.isNotEmpty()) out += Block.Para(t)
                loose.setLength(0)
            }
            for (node in el.childNodes()) {
                if (node is org.jsoup.nodes.TextNode) { loose.append(node.text()); continue }
                val c = node as? org.jsoup.nodes.Element ?: continue
                val tag = c.normalName()
                if (tag !in blockTags) {
                    // An inline part holding a picture (a link round an image) is a picture, not words.
                    val img = c.selectFirst("img")
                    if (img != null && inline(c).isBlank()) { flush(); image(img, "")?.let { out += it } }
                    else if (tag == "br") loose.append('\n') else loose.append(inline(c))
                    continue
                }
                flush()
                when (tag) {
                    "h1", "h2", "h3", "h4", "h5", "h6" -> squash(inline(c)).takeIf { it.isNotEmpty() }?.let { out += Block.Heading(it, tag[1] - '0') }
                    "p" -> {
                        val t = squash(inline(c))
                        if (t.isNotEmpty()) out += Block.Para(t)
                        else c.selectFirst("img")?.let { image(it, "")?.let { b -> out += b } }
                    }
                    "blockquote" -> {
                        val inner = ArrayList<Block>()
                        walk(c, inner)
                        val t = inner.joinToString("\n\n") { b -> when (b) { is Block.Para -> b.text; is Block.Quote -> b.text; is Block.Bullet -> b.text; is Block.Heading -> b.text; else -> "" } }.trim()
                        if (t.isNotEmpty()) out += Block.Quote(t)
                    }
                    "ul", "ol" -> {
                        var n = c.attr("start").toIntOrNull() ?: 1
                        c.children().filter { it.normalName() == "li" }.forEach { li ->
                            val t = squash(inline(li))
                            if (t.isNotEmpty()) out += Block.Bullet(t, if (tag == "ol") n++ else null)
                        }
                    }
                    "li" -> squash(inline(c)).takeIf { it.isNotEmpty() }?.let { out += Block.Bullet(it) }
                    "pre" -> c.wholeText().trimEnd().takeIf { it.isNotBlank() }?.let { out += Block.Code(it.trimStart('\n')) }
                    "img" -> image(c, "")?.let { out += it }
                    "picture" -> c.selectFirst("img")?.let { image(it, "")?.let { b -> out += b } }
                    "figure" -> {
                        val cap = squash(c.selectFirst("figcaption")?.let { inline(it) }.orEmpty())
                        val imgs = c.select("img")
                        if (imgs.isEmpty()) { c.select("figcaption").remove(); walk(c, out) }
                        else imgs.forEachIndexed { i, img -> image(img, if (i == imgs.lastIndex) cap else "")?.let { out += it } }
                    }
                    "hr" -> out += Block.Rule
                    "table" -> c.select("tr").forEach { tr ->
                        val cells = tr.children().filter { it.normalName() == "td" || it.normalName() == "th" }.map { squash(inline(it)) }.filter { it.isNotEmpty() }
                        if (cells.isNotEmpty()) out += Block.Para(cells.joinToString(" · "))
                    }
                    "dl" -> c.children().forEach { d ->
                        val t = squash(inline(d))
                        if (t.isNotEmpty()) out += if (d.normalName() == "dt") Block.Heading(t, 4) else Block.Para(t)
                    }
                    else -> walk(c, out)
                }
            }
            flush()
        }

        private fun image(img: org.jsoup.nodes.Element, caption: String): Block.Image? {
            val src = img.absUrl("src").ifBlank { img.attr("src") }.ifBlank { img.absUrl("data-src").ifBlank { img.attr("data-src") } }
            if (src.isBlank() || src.startsWith("data:image/gif")) return null
            return Block.Image(src, img.attr("alt").trim(), caption)
        }

        /** The words of an element, with `<br>` as a line break. */
        private fun inline(el: org.jsoup.nodes.Element): String {
            val sb = StringBuilder()
            for (n in el.childNodes()) when (n) {
                is org.jsoup.nodes.TextNode -> sb.append(n.text())
                is org.jsoup.nodes.Element -> if (n.normalName() == "br") sb.append('\n') else {
                    val inner = inline(n)
                    // Block parts inside a list item or quote start on their own line.
                    if (n.normalName() in setOf("p", "div", "li") && sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
                    sb.append(inner)
                }
            }
            return sb.toString()
        }

        /** Spaces tidied inside each line, blank lines dropped. */
        private fun squash(s: String) = s.replace('\u00A0', ' ').lines()
            .map { it.replace(Regex("[ \\t]+"), " ").trim() }.filter { it.isNotEmpty() }.joinToString("\n")

        /**
         * Timed lines (a transcript) as paragraphs of about [every] seconds each: a paragraph ends at the first line
         * that closes a sentence after [every] seconds, or at twice [every] whatever comes. Each keeps its start
         * time, so the Markdown and HTML show a `12:04` that opens the video there.
         *
         * With [speakers], each change of voice (">>", a dialogue dash, "JOHN:") starts a new paragraph that says
         * who speaks ([Block.Para.who]), named from [names] (see [TranscriptTurns]). Lines with no turn marks come
         * out as before.
         */
        fun timedParagraphs(lines: List<Captions.Line>, every: Double = 30.0, names: Map<String, String> = emptyMap(), speakers: Boolean = true): List<Block.Para> =
            timedPieces(voicePieces(lines.map { Line(it.start, it.end, it.text) }, names, speakers), every)

        /**
         * [lines] as [TranscriptTurns.Piece]s: cut at each change of voice when [speakers] is on and there are turn
         * marks, else one piece per line with nobody named. Sorted by time.
         */
        fun voicePieces(lines: List<Line>, names: Map<String, String> = emptyMap(), speakers: Boolean = true): List<TranscriptTurns.Piece> {
            val sorted = lines.sortedBy { it.start }.map { it.copy(text = it.text.replace('\n', ' ')) }
            val pieces = if (speakers) TranscriptTurns.pieces(sorted, names) else emptyList()
            return if (pieces.any { it.turn }) pieces else sorted.map { TranscriptTurns.Piece(it.start, it.end, it.text, null, false) }
        }

        /** [pieces] as paragraphs of about [every] seconds; a new voice always starts a new one (see [timedParagraphs]). */
        fun timedPieces(pieces: List<TranscriptTurns.Piece>, every: Double = 30.0): List<Block.Para> {
            val out = ArrayList<Block.Para>()
            var start = -1.0
            var who: TranscriptTurns.Who? = null
            val sb = StringBuilder()
            fun flush() {
                val t = sb.toString().replace(Regex("\\s+"), " ").trim()
                if (t.isNotEmpty()) out += Block.Para(t, at = start.coerceAtLeast(0.0), who = who?.label, named = who?.name != null)
                sb.setLength(0); start = -1.0; who = null
            }
            for (p in pieces) {
                val words = p.text.replace('\n', ' ').trim()
                if (words.isEmpty()) continue
                if (p.turn) flush()
                if (start < 0) { start = p.start; if (p.turn) who = p.who }
                if (sb.isNotEmpty()) sb.append(' ')
                sb.append(words)
                val long = p.end - start
                val ends = words.lastOrNull()?.let { it in ".!?…\"”" } == true
                if ((long >= every && ends) || long >= every * 2) flush()
            }
            flush()
            return out
        }

        // ---- shared bits, internal so the EPUB and PDF writers use the same ones ----

        internal fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        internal fun attr(s: String) = esc(s).replace("\"", "&quot;")
        internal fun escBr(s: String) = esc(s.trim()).replace("\n", "<br>")

        /** The colour of highlight colour [index] as `#RRGGBB`. Yellow when the index is unknown. */
        internal fun hex(index: Int): String = "#%06X".format(((HighlightColors.getOrNull(index)?.ui ?: 0xFFF2C14E) and 0xFFFFFF))

        /** The colour as 0xAARRGGBB. */
        internal fun argb(index: Int): Long = HighlightColors.getOrNull(index)?.ui ?: 0xFFF2C14E

        /** `2026-12-23`, in the phone's own time zone. */
        internal fun day(ms: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getDefault() }.format(Date(ms))

        /** Spans kept inside the text, in order, none overlapping another (the earlier one wins). */
        internal fun fitSpans(text: String, spans: List<Span>): List<Span> {
            val out = ArrayList<Span>()
            var end = 0
            spans.sortedBy { it.start }.forEach { s ->
                val a = s.start.coerceIn(0, text.length).coerceAtLeast(end)
                val b = s.end.coerceIn(0, text.length)
                if (b > a) { out += s.copy(start = a, end = b); end = b }
            }
            return out
        }

        /** Where [needle] sits in [hay], ignoring case and runs of spaces. Null when not there. */
        internal fun find(hay: String, needle: String): IntRange? {
            val words = needle.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) return null
            val pattern = words.joinToString("\\s+") { Regex.escape(it) }
            return Regex(pattern, RegexOption.IGNORE_CASE).find(hay)?.range
        }

        /** Tags as Obsidian takes them: no `#`, spaces as dashes, only letters, digits, `-`, `_` and `/`; no repeats. */
        internal fun cleanTags(tags: List<String>): List<String> = tags.asSequence()
            .map { it.trim().trimStart('#').replace(Regex("\\s+"), "-").replace(Regex("[^\\p{L}\\p{N}_/-]"), "") }
            .filter { it.isNotEmpty() && !it.all(Char::isDigit) }
            .distinct().toList()

        /** A block id Obsidian takes: letters, digits and dashes only. Null when nothing is left. */
        internal fun blockId(id: String): String? =
            id.replace(Regex("[^A-Za-z0-9-]+"), "-").trim('-').take(60).takeIf { it.isNotEmpty() }?.let { "hl-$it" }

        /** A YAML value, always quoted, so `:` `#` and leading marks never break the frontmatter. */
        internal fun yamlString(v: String): String =
            "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", "").trim() + "\""

        /** Each line of [s] as a quote line, blank lines kept inside the quote. */
        internal fun quoteLines(s: String) = s.trim().lines().joinToString("\n") { if (it.isBlank()) ">" else "> $it" }

        /**
         * Words safe in Markdown: marks that would start formatting are escaped (`*`, `` ` ``, `[`, `]`, `<`, `==`),
         * and a line that would start a heading, quote or list is escaped at its start.
         */
        internal fun mdInline(s: String): String = s.lines().joinToString("\n") { line ->
            val e = line.replace("\\", "\\\\").replace("*", "\\*").replace("`", "\\`").replace("[", "\\[").replace("]", "\\]")
                .replace("<", "\\<").replace("==", "=\\=")
            when {
                e.startsWith("#") || e.startsWith(">") || e.startsWith("- ") || e.startsWith("+ ") -> "\\$e"
                Regex("^\\d+\\. ").containsMatchIn(e) -> e.replaceFirst(".", "\\.")
                else -> e
            }
        }

        /** A link target safe inside `( )`: spaces and brackets escaped. */
        internal fun mdUrl(u: String) = u.trim().replace(" ", "%20").replace("(", "%28").replace(")", "%29")

        /** The page's styles: reading width, serif text, colours by [theme], and the print rules. */
        internal fun css(theme: Theme): String {
            val light = ":root{--bg:#FBFAF7;--fg:#1D1B19;--dim:#6B6660;--line:#E4E0D8;--card:#FFFFFF;--a:#6A4FD8}"
            val dark = "--bg:#141316;--fg:#ECE8E1;--dim:#A39E96;--line:#33302C;--card:#1E1C20;--a:#B9A6FF"
            val colours = when (theme) {
                Theme.Light -> light
                Theme.Dark -> ":root{$dark}"
                Theme.Auto -> "$light\n@media (prefers-color-scheme: dark){:root{$dark}}"
            }
            return """$colours
*{box-sizing:border-box}
html{-webkit-text-size-adjust:100%}
body{margin:0;background:var(--bg);color:var(--fg);font:19px/1.65 Charter,"Iowan Old Style",Georgia,Cambria,serif}
article{max-width:40rem;margin:0 auto;padding:2.5rem 1.25rem 4rem}
h1,h2,h3,h4,h5,h6{font-family:system-ui,-apple-system,"Segoe UI",Roboto,sans-serif;line-height:1.25;margin:2em 0 .5em}
h1{font-size:2rem;margin-top:.4em}
h2{font-size:1.4rem}h3{font-size:1.2rem}h4,h5,h6{font-size:1rem}
p{margin:0 0 1em}
a{color:var(--a)}
.by{color:var(--dim);font:15px/1.5 system-ui,sans-serif;margin-top:-.2em}
.summary{font-size:1.05em;color:var(--dim);border-left:3px solid var(--line);padding-left:1em}
img{max-width:100%;height:auto;border-radius:8px}
img.cover{display:block;max-height:22rem;margin:0 auto 1.5rem;box-shadow:0 6px 24px rgba(0,0,0,.18)}
figure{margin:1.5em 0;text-align:center}
figcaption{color:var(--dim);font:14px/1.4 system-ui,sans-serif;margin-top:.5em}
blockquote{margin:1.2em 0;padding:.1em 0 .1em 1.1em;border-left:3px solid var(--line);color:var(--fg)}
pre{background:var(--card);border:1px solid var(--line);border-radius:8px;padding:.9em 1em;overflow-x:auto;font:14px/1.5 ui-monospace,Menlo,Consolas,monospace;white-space:pre-wrap}
hr{border:0;border-top:1px solid var(--line);margin:2.5em auto;width:40%}
ul,ol{padding-left:1.4em;margin:0 0 1em}
mark{background:color-mix(in srgb,var(--c,#F2C14E) 42%,transparent);color:inherit;border-radius:3px;padding:0 .1em}
.t{font:600 13px/1 system-ui,sans-serif;color:var(--dim);text-decoration:none;margin-right:.35em;font-variant-numeric:tabular-nums}
.highlights{margin-top:3em;border-top:1px solid var(--line);padding-top:.5em}
blockquote.hl{border-left:4px solid var(--c,#F2C14E);background:var(--card);border-radius:0 10px 10px 0;padding:.8em 1em;break-inside:avoid}
blockquote.hl p{margin:0}
blockquote.hl .note{margin-top:.6em;font-style:italic;color:var(--dim)}
blockquote.hl footer{margin-top:.6em;font:13px/1.4 system-ui,sans-serif;color:var(--dim)}
footer.end{margin-top:3em;color:var(--dim);font:13px/1.5 system-ui,sans-serif;text-align:center}
@media print{
:root{--bg:#fff;--fg:#000;--dim:#555;--line:#ccc;--card:#fff;--a:#000}
body{font-size:11.5pt}
article{max-width:none;padding:0}
a[href^="http"]:after{content:" (" attr(href) ")";font-size:.8em;color:#555;word-break:break-all}
h1,h2,h3{break-after:avoid}
figure,blockquote,pre,img{break-inside:avoid}
img.cover{box-shadow:none}
}
"""
        }
    }
}
