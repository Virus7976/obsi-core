package app.obsi.core.data

import java.io.File
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Reads an EPUB book: its name, author, cover, and its chapters in reading order, as plain HTML that
 * any Obsi reader can show. Chapters get a heading from the book's own table of contents, so the
 * reader's Contents list works. Pictures are copied out of the book into a folder.
 *
 * Only plain XML reading is used (no Android classes), so it runs in unit tests too.
 */
object Epub {
    /** One chapter. [spine] is its place in the book's reading order, counting from 0 (other apps name places by it). */
    class Chapter(val title: String, val html: String, val spine: Int = -1)

    class Book(
        val title: String,
        val author: String,
        val language: String,
        /** The series, like "The Expanse", and the book's number in it (0 when not known). */
        val series: String,
        val seriesIndex: Double,
        /** The cover picture, copied out of the book. Null when the book has none, or no folder was given. */
        val cover: File?,
        val chapters: List<Chapter>,
    ) {
        /** The whole book as one HTML page, chapter after chapter. */
        val html: String get() = chapters.joinToString("\n") { it.html }
    }

    private class Item(val id: String, val href: String, val type: String, val props: String)

    /**
     * Reads [file]. Pictures go into [pictures] (made when needed); without it they are left out.
     * Returns null when the file is not an EPUB or has no text.
     */
    fun read(file: File, pictures: File? = null): Book? = runCatching {
        ZipFile(file).use { zip ->
            fun text(path: String): String? = zip.getEntry(path)?.let { e -> zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) } }
            val container = text("META-INF/container.xml")
            val opfPath = container?.let { attr(Regex("<(?:\\w+:)?rootfile\\b[^>]*>").find(it)?.value, "full-path") }
                ?: zip.entries().asSequence().map { it.name }.firstOrNull { it.endsWith(".opf", true) }
                ?: return@use null
            val opf = text(opfPath) ?: return@use null
            val base = opfPath.substringBeforeLast('/', "")

            val title = meta(opf, "title")
            val author = Regex("<dc:creator\\b[^>]*>([\\s\\S]*?)</dc:creator>", RegexOption.IGNORE_CASE).findAll(opf)
                .map { clean(it.groupValues[1]) }.filter { it.isNotBlank() }.distinct().take(3).joinToString(", ")
            val language = meta(opf, "language")
            val (series, seriesIndex) = series(opf)

            val items = Regex("<(?:\\w+:)?item\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).mapNotNull { m ->
                val id = attr(m.value, "id") ?: return@mapNotNull null
                val href = attr(m.value, "href") ?: return@mapNotNull null
                Item(id, join(base, decode(href)), attr(m.value, "media-type").orEmpty(), attr(m.value, "properties").orEmpty())
            }.associateBy { it.id }

            val spineTag = Regex("<(?:\\w+:)?spine\\b[^>]*>", RegexOption.IGNORE_CASE).find(opf)?.value
            val spineRefs = Regex("<(?:\\w+:)?itemref\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf)
                .map { attr(it.value, "idref")?.let { id -> items[id] } }.toList()
            val spine = spineRefs.withIndex().mapNotNull { (i, it) -> it?.let { i to it } }
                .ifEmpty { items.values.filter { it.type.contains("html") }.sortedBy { it.href }.mapIndexed { i, it -> i to it } }

            // The table of contents: the EPUB 3 nav page, or the older toc.ncx.
            val titles = LinkedHashMap<String, String>()
            items.values.firstOrNull { "nav" in it.props.split(' ') }?.let { nav -> text(nav.href)?.let { navTitles(it, nav.href, titles) } }
            if (titles.isEmpty()) {
                val ncx = attr(spineTag, "toc")?.let { items[it] } ?: items.values.firstOrNull { it.type == "application/x-dtbncx+xml" }
                ncx?.let { n -> text(n.href)?.let { ncxTitles(it, n.href, titles) } }
            }

            // Pictures are copied out once, named by where they are in the book.
            val copied = HashMap<String, File?>()
            fun picture(path: String): File? = copied.getOrPut(path) {
                val dir = pictures ?: return@getOrPut null
                val entry = zip.getEntry(path) ?: return@getOrPut null
                dir.mkdirs()
                val ext = path.substringAfterLast('.', "img").lowercase().take(5)
                val out = File(dir, "epub-" + hash(path) + "." + ext)
                if (out.length() == 0L) zip.getInputStream(entry).use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                out
            }

            val cover = (items.values.firstOrNull { "cover-image" in it.props.split(' ') }
                ?: Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).map { it.value }
                    .firstOrNull { attr(it, "name") == "cover" }?.let { attr(it, "content") }?.let { items[it] }
                ?: items.values.firstOrNull { it.type.startsWith("image/") && "cover" in it.id.lowercase() + it.href.lowercase() })
                ?.takeIf { it.type.startsWith("image/") || it.href.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg", "png", "gif", "webp") }
                ?.let { picture(it.href) }

            // Each chapter's style sheets, read and parsed once for the book.
            val sheets = HashMap<String, BookCss>()
            fun cssFor(src: String, path: String): BookCss {
                val head = src.substringBefore("<body")
                val dir = path.substringBeforeLast('/', "")
                val hrefs = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(head).map { it.value }
                    .filter { attr(it, "rel").orEmpty().contains("stylesheet", true) }
                    .mapNotNull { attr(it, "href") }.map { join(dir, decode(it.substringBefore('#'))) }.toList()
                val own = Regex("(?is)<style\\b[^>]*>(.*?)</style>").findAll(head).joinToString("\n") { it.groupValues[1] }
                val key = hrefs.joinToString("|") + "|" + own.hashCode()
                return sheets.getOrPut(key) { BookCss.parse(hrefs.joinToString("\n") { text(it).orEmpty() } + "\n" + own) }
            }

            val chapters = spine.mapNotNull { (index, item) ->
                val src = text(item.href) ?: return@mapNotNull null
                val body = chapterBody(src, item.href, ::picture, cssFor(src, item.href))
                if (strip(body).isBlank() && !body.contains("<img", true)) return@mapNotNull null
                val name = titles[item.href].orEmpty()
                Chapter(name, withHeading(body, name), index)
            }
            if (chapters.isEmpty()) return@use null
            Book(title.ifBlank { file.nameWithoutExtension }, author, language, series, seriesIndex, cover, chapters)
        }
    }.getOrNull()

    /** What a book says about itself: for a page where you can change it. Blank when the book does not say. */
    class Details(
        val title: String,
        val author: String,
        val language: String,
        val series: String,
        val seriesIndex: Double,
        val publisher: String,
        /** The date as the book gives it, like "1949-06-08" or "1949". */
        val published: String,
        val description: String,
        val subjects: List<String>,
        val isbn: String,
        /** The book's own id, often a "urn:uuid:" one. */
        val identifier: String,
    )

    /** Reads only the book's details, not its text, so it is fast. Null when the file is not an EPUB. */
    fun details(file: File): Details? = runCatching {
        ZipFile(file).use { zip ->
            fun text(path: String): String? = zip.getEntry(path)?.let { e -> zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) } }
            val container = text("META-INF/container.xml")
            val opfPath = container?.let { attr(Regex("<(?:\\w+:)?rootfile\\b[^>]*>").find(it)?.value, "full-path") }
                ?: zip.entries().asSequence().map { it.name }.firstOrNull { it.endsWith(".opf", true) }
                ?: return@use null
            val opf = text(opfPath) ?: return@use null
            val all = { name: String ->
                Regex("<dc:$name\\b[^>]*>([\\s\\S]*?)</dc:$name>", RegexOption.IGNORE_CASE).findAll(opf)
                    .map { it.value to clean(it.groupValues[1]) }.filter { it.second.isNotBlank() }.toList()
            }
            val ids = all("identifier")
            val mainId = attr(Regex("<(?:\\w+:)?package\\b[^>]*>", RegexOption.IGNORE_CASE).find(opf)?.value, "unique-identifier")
            val identifier = ids.firstOrNull { mainId != null && attr(Regex("<dc:identifier\\b[^>]*>", RegexOption.IGNORE_CASE).find(it.first)?.value, "id") == mainId }?.second
                ?: ids.firstOrNull()?.second.orEmpty()
            // An ISBN is marked as one, or is 10 or 13 digits.
            val isbn = ids.firstNotNullOfOrNull { (tag, v) ->
                val digits = v.removePrefix("urn:isbn:").removePrefix("isbn:").filter { it.isDigit() || it == 'X' || it == 'x' }
                digits.takeIf { (tag.contains("isbn", true) || v.startsWith("urn:isbn", true) || v.startsWith("isbn", true) || v.all { c -> c.isDigit() || c == '-' }) && (digits.length == 10 || digits.length == 13) }
            }.orEmpty()
            val (series, seriesIndex) = series(opf)
            Details(
                title = meta(opf, "title").ifBlank { file.nameWithoutExtension },
                author = all("creator").map { it.second }.distinct().take(3).joinToString(", "),
                language = meta(opf, "language"),
                series = series,
                seriesIndex = seriesIndex,
                publisher = meta(opf, "publisher"),
                published = meta(opf, "date").take(10),
                description = meta(opf, "description"),
                subjects = all("subject").map { it.second }.distinct(),
                isbn = isbn,
                identifier = identifier,
            )
        }
    }.getOrNull()

    // ---------- a place named by another app ----------

    /**
     * Finds a place given as an EPUB CFI, like "epubcfi(/6/14!/4/2/10/1:233)". Other readers (Readest,
     * Apple Books and more) save your place this way.
     *
     * @return the chapter's place in the reading order (see [Chapter.spine]) and how far into that
     * chapter's text the place is, from 0 to 1. Null when the CFI or the book cannot be read.
     */
    fun cfiPlace(file: File, cfi: String): Pair<Int, Double>? = runCatching {
        val inner = cfi.trim().removePrefix("epubcfi(").removeSuffix(")")
        // A range "parent,start,end" starts at parent + start.
        val parts = inner.split(',')
        val path = if (parts.size >= 2) parts[0] + parts[1] else parts[0]
        val spinePart = path.substringBefore('!')
        val inPart = path.substringAfter('!', "")
        val spineStep = cfiSteps(spinePart).lastOrNull()?.first ?: return@runCatching null
        if (spineStep < 2 || spineStep % 2 != 0) return@runCatching null
        val spine = spineStep / 2 - 1
        ZipFile(file).use { zip ->
            fun text(path: String): String? = zip.getEntry(path)?.let { e -> zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) } }
            val container = text("META-INF/container.xml")
            val opfPath = container?.let { attr(Regex("<(?:\\w+:)?rootfile\\b[^>]*>").find(it)?.value, "full-path") }
                ?: zip.entries().asSequence().map { it.name }.firstOrNull { it.endsWith(".opf", true) }
                ?: return@use null
            val opf = text(opfPath) ?: return@use null
            val base = opfPath.substringBeforeLast('/', "")
            val hrefs = Regex("<(?:\\w+:)?item\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).mapNotNull { m ->
                val id = attr(m.value, "id") ?: return@mapNotNull null
                val href = attr(m.value, "href") ?: return@mapNotNull null
                id to join(base, decode(href))
            }.toMap()
            val ref = Regex("<(?:\\w+:)?itemref\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).elementAtOrNull(spine)?.value ?: return@use null
            val src = attr(ref, "idref")?.let { hrefs[it] }?.let { text(it) } ?: return@use null
            spine to (cfiFraction(src, inPart) ?: 0.0)
        }
    }.getOrNull()

    /** How far into a chapter's text the in-chapter part of a CFI (after the "!") is, from 0 to 1. */
    internal fun cfiFraction(xhtml: String, inPart: String): Double? {
        val doc = org.jsoup.Jsoup.parse(xhtml, "", org.jsoup.parser.Parser.xmlParser())
        val root = doc.children().firstOrNull() ?: return null
        val body = root.children().firstOrNull { it.tagName().substringAfter(':').equals("body", true) } ?: root
        val total = textLength(body)
        if (total == 0) return 0.0
        fun before(target: org.jsoup.nodes.Node): Int {
            // Only the text in the body counts; anything before the body is at 0.
            var n = 0
            var inBody = false
            org.jsoup.select.NodeTraversor.filter(object : org.jsoup.select.NodeFilter {
                override fun head(node: org.jsoup.nodes.Node, depth: Int): org.jsoup.select.NodeFilter.FilterResult {
                    if (node === target) return org.jsoup.select.NodeFilter.FilterResult.STOP
                    if (node === body) inBody = true
                    if (inBody && node is org.jsoup.nodes.TextNode) n += node.wholeText.length
                    return org.jsoup.select.NodeFilter.FilterResult.CONTINUE
                }
                override fun tail(node: org.jsoup.nodes.Node, depth: Int): org.jsoup.select.NodeFilter.FilterResult {
                    if (node === body) inBody = false
                    return org.jsoup.select.NodeFilter.FilterResult.CONTINUE
                }
            }, root)
            return n.coerceAtMost(total)
        }
        val steps = cfiSteps(inPart)
        var cur: org.jsoup.nodes.Element = root
        var chars = 0
        for ((i, s) in steps.withIndex()) {
            val (n, offset) = s
            val kids = cur.children()
            if (n % 2 == 0) {
                val e = kids.getOrNull(n / 2 - 1) ?: break
                cur = e
                chars = if (body === e || body.parents().contains(e)) 0 else before(e)
                if (i == steps.lastIndex && offset != null) chars += offset
            } else {
                // An odd step is the text between two elements: after element (n-1)/2.
                val prev = kids.getOrNull((n - 1) / 2 - 1)
                val start = when {
                    prev != null && (prev === body || body.parents().contains(prev)) -> 0
                    prev != null -> before(prev) + prev.wholeText().length
                    cur === body || body.parents().contains(cur) -> 0
                    else -> before(cur)
                }
                chars = start + (offset ?: 0)
                break
            }
        }
        return (chars.toDouble() / total).coerceIn(0.0, 1.0)
    }

    private fun textLength(e: org.jsoup.nodes.Element): Int = e.wholeText().length

    /** The steps of a CFI path, like "/4/2[id]/1:12": each number, and the character offset on the last one. */
    internal fun cfiSteps(path: String): List<Pair<Int, Int?>> =
        Regex("/(\\d+)(?:\\[[^\\]]*\\])?(?::(\\d+))?").findAll(path).map { it.groupValues[1].toInt() to it.groupValues[2].toIntOrNull() }.toList()

    // ---------- table of contents ----------

    private fun navTitles(src: String, path: String, into: MutableMap<String, String>) {
        // Only the toc nav: a book can also have landmarks and page lists.
        val toc = Regex("<nav\\b[^>]*toc[^>]*>([\\s\\S]*?)</nav>", RegexOption.IGNORE_CASE).find(src)?.groupValues?.get(1) ?: src
        val dir = path.substringBeforeLast('/', "")
        Regex("<a\\b([^>]*)>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE).findAll(toc).forEach { m ->
            val href = attr("<a " + m.groupValues[1] + ">", "href") ?: return@forEach
            val name = clean(strip(m.groupValues[2]))
            val target = join(dir, decode(href.substringBefore('#')))
            if (name.isNotBlank() && href.isNotBlank() && target !in into) into[target] = name
        }
    }

    private fun ncxTitles(src: String, path: String, into: MutableMap<String, String>) {
        val dir = path.substringBeforeLast('/', "")
        Regex("<navPoint\\b[\\s\\S]*?<text>([\\s\\S]*?)</text>[\\s\\S]*?<content\\b([^>]*)>", RegexOption.IGNORE_CASE).findAll(src).forEach { m ->
            val href = attr("<content " + m.groupValues[2] + ">", "src") ?: return@forEach
            val name = clean(strip(m.groupValues[1]))
            val target = join(dir, decode(href.substringBefore('#')))
            if (name.isNotBlank() && target !in into) into[target] = name
        }
    }

    // ---------- one chapter ----------

    private val dropBlocks = Regex("(?is)<(script|style|head|svg:title|title)\\b.*?</\\1>")

    /** How a link to a place inside the book starts. The rest is the file, then # and the id. */
    const val LINK = "obsi-book:"

    /** Tags that never have an end tag. Any other tag written as `<tag/>` must be closed by hand. */
    private val voidTags = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")

    internal fun chapterBody(src: String, path: String, picture: (String) -> File?, css: BookCss = BookCss.NONE): String {
        val dir = path.substringBeforeLast('/', "")
        var body = src.substringAfter("<body", src).substringAfter('>').substringBefore("</body>")
        body = dropBlocks.replace(body, "")
        // A picture drawn in SVG (common for covers) becomes a plain picture.
        body = Regex("(?is)<svg\\b.*?</svg>").replace(body) { m ->
            val href = Regex("(?:xlink:)?href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(m.value)?.groupValues?.get(1)
            if (href == null) "" else "<img src=\"$href\">"
        }
        // Chapters are XHTML, where `<header/>` or `<a id="x"/>` is a whole empty tag. Read as HTML (as
        // they are here), it opens a tag that never closes, and the rest of the chapter falls inside it.
        body = Regex("<([a-zA-Z][a-zA-Z0-9:-]*)(\\s[^<>]*?)?\\s*/>").replace(body) { m ->
            val tag = m.groupValues[1]
            if (tag.lowercase() in voidTags) m.value else "<$tag${m.groupValues[2]}></$tag>"
        }
        body = withLooks(body, css)
        // Pictures point at the copies, or go when there is nowhere to put them.
        body = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE).replace(body) { m ->
            val src0 = attr(m.value, "src") ?: return@replace ""
            if (src0.startsWith("data:") || src0.startsWith("http")) return@replace ""
            val f = picture(join(dir, decode(src0.substringBefore('#')))) ?: return@replace ""
            val alt = attr(m.value, "alt")?.let { " alt=\"" + it.replace("\"", "&quot;") + "\"" }.orEmpty()
            "<img src=\"" + f.toURI().toString().replaceFirst("file:/", "file:///").replace("file:////", "file:///") + "\"$alt>"
        }
        // Links inside the book go to a place in the one long page. Every id is named with its file, since
        // two chapters can use the same id, and the chapter's start gets its file's name.
        fun q(s: String) = esc(s).replace("\"", "&quot;")
        body = Regex("(?is)<a\\b([^>]*)>(.*?)</a>").replace(body) { m ->
            val tag = "<a " + m.groupValues[1] + ">"
            val href = attr(tag, "href").orEmpty().trim()
            val text = m.groupValues[2]
            val id = attr(tag, "id")?.let { " id=\"" + q(it) + "\"" }.orEmpty()
            val kind = attr(tag, "epub:type")?.let { " epub:type=\"" + q(it) + "\"" }.orEmpty()
            when {
                href.startsWith("http://") || href.startsWith("https://") -> m.value
                href.isEmpty() || ':' in href.substringBefore('#') -> if (id.isEmpty()) text else "<span$id>$text</span>"
                else -> {
                    val file = href.substringBefore('#')
                    val frag = href.substringAfter('#', "")
                    val target = if (file.isEmpty()) path else join(dir, decode(file))
                    val to = if (frag.isEmpty()) target else "$target#${decode(frag)}"
                    "<a href=\"" + q(LINK + to) + "\"" + id + kind + ">" + text + "</a>"
                }
            }
        }
        body = Regex("""(<[a-zA-Z][^<>]*?\sid\s*=\s*)(["'])([^"'<>]*)\2""").replace(body) { m ->
            m.groupValues[1] + "\"" + q(path + "#" + m.groupValues[3]) + "\""
        }
        return "<span id=\"" + q(path) + "\"></span>" + body.trim()
    }

    /**
     * Puts the looks the book gives in its CSS into tags the reader knows: a class that raises text
     * becomes <sup>, an italic one <em>, a bold one <b>, a big one <big>, and a hidden one is removed.
     */
    internal fun withLooks(body: String, css: BookCss): String {
        if (css.isEmpty && !body.contains("style=", true)) return body
        val root = org.jsoup.Jsoup.parseBodyFragment(body).also { it.outputSettings().prettyPrint(false) }.body()
        val todo = ArrayList<Pair<org.jsoup.nodes.Element, BookCss.Look>>()
        root.filter(object : org.jsoup.select.NodeFilter {
            override fun head(node: org.jsoup.nodes.Node, depth: Int): org.jsoup.select.NodeFilter.FilterResult {
                val e = node as? org.jsoup.nodes.Element ?: return org.jsoup.select.NodeFilter.FilterResult.CONTINUE
                if (e === root) return org.jsoup.select.NodeFilter.FilterResult.CONTINUE
                val look = css.lookOf(e)
                if (look.hidden) return org.jsoup.select.NodeFilter.FilterResult.REMOVE
                if (!look.isEmpty) todo += e to look
                return org.jsoup.select.NodeFilter.FilterResult.CONTINUE
            }
            override fun tail(node: org.jsoup.nodes.Node, depth: Int) = org.jsoup.select.NodeFilter.FilterResult.CONTINUE
        })
        if (todo.isEmpty()) return body
        fun wrapKids(e: org.jsoup.nodes.Element, tag: String) {
            val w = org.jsoup.nodes.Element(tag)
            e.childNodes().toList().forEach { w.appendChild(it) }
            e.appendChild(w)
        }
        for ((e, look) in todo) {
            val tag = e.tagName().lowercase()
            val heading = tag.length == 2 && tag[0] == 'h' && tag[1] in '1'..'6'
            val inlineTag = tag in setOf("span", "a", "small", "em", "i", "b", "strong", "font", "cite", "abbr", "q")
            val short = e.text().trim().length <= 12
            if (look.raise != null && inlineTag && short) wrapKids(e, if (look.raise == "super") "sup" else "sub")
            if (look.big && inlineTag && short && !heading) wrapKids(e, "big")
            if (look.italic == true && tag != "em" && tag != "i" && !heading) wrapKids(e, "em")
            if (look.bold == true && tag != "b" && tag != "strong" && !heading) wrapKids(e, "b")
            // Poem lines: no gap between them, and an indent if the book gives one.
            if (tag == "p" || tag == "div") {
                if (look.tight == true) e.attr("data-tight", "1")
                val ind = look.indent ?: 0.0
                if (ind >= 0.8) e.attr("data-indent", (if (ind < 2.2) 1 else if (ind < 4.0) 2 else 3).toString())
            }
        }
        return root.html()
    }

    /** Puts the chapter's name on top as a heading, unless it already starts with one. */
    internal fun withHeading(body: String, name: String): String {
        if (name.isBlank()) return body
        val firstHeading = Regex("<h[1-3]\\b", RegexOption.IGNORE_CASE).find(body)?.range?.first ?: -1
        // A heading near the top (before much text) is the chapter's own title.
        if (firstHeading >= 0 && strip(body.substring(0, firstHeading)).length < 200) return body
        // A heading further down with the same name: the chapter has its own title, after a short note.
        val same = Regex("(?is)<h[1-3]\\b[^>]*>(.*?)</h[1-3]>").findAll(body).take(3).any { clean(strip(it.groupValues[1])).equals(name.trim(), true) }
        if (same) return body
        // A plain paragraph that only says the chapter's name is replaced by the heading.
        val firstPara = Regex("(?is)<p\\b[^>]*>(.*?)</p>").find(body)
        val trimmed = if (firstPara != null && clean(strip(firstPara.groupValues[1])).equals(name, true) && strip(body.substring(0, firstPara.range.first)).isBlank())
            body.removeRange(firstPara.range) else body
        return "<h2>" + esc(name) + "</h2>\n" + trimmed
    }

    /** The series: Calibre's meta tags, or EPUB 3's belongs-to-collection. */
    internal fun series(opf: String): Pair<String, Double> {
        val metas = Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf).map { it.value }.toList()
        val calibre = metas.firstOrNull { attr(it, "name") == "calibre:series" }?.let { attr(it, "content") }
        if (!calibre.isNullOrBlank()) {
            val n = metas.firstOrNull { attr(it, "name") == "calibre:series_index" }?.let { attr(it, "content") }?.toDoubleOrNull() ?: 0.0
            return calibre.trim() to n
        }
        val m = Regex("<meta\\b([^>]*)property=[\"']belongs-to-collection[\"']([^>]*)>([\\s\\S]*?)</meta>", RegexOption.IGNORE_CASE).find(opf)
            ?: return "" to 0.0
        val id = attr("<m " + m.groupValues[1] + m.groupValues[2] + ">", "id")
        val n = id?.let { i ->
            Regex("<meta\\b[^>]*refines=[\"']#" + Regex.escape(i) + "[\"'][^>]*property=[\"']group-position[\"'][^>]*>([^<]*)</meta>", RegexOption.IGNORE_CASE)
                .find(opf)?.groupValues?.get(1)?.trim()?.toDoubleOrNull()
        } ?: 0.0
        return clean(m.groupValues[3]) to n
    }

    // ---------- small helpers ----------

    private fun meta(opf: String, name: String): String =
        Regex("<dc:$name\\b[^>]*>([\\s\\S]*?)</dc:$name>", RegexOption.IGNORE_CASE).find(opf)?.groupValues?.get(1)?.let { clean(it) }.orEmpty()

    internal fun attr(tag: String?, name: String): String? {
        if (tag == null) return null
        val m = Regex("(?:^|[\\s<])$name\\s*=\\s*(\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE).find(tag) ?: return null
        return unescape(m.groupValues[2].ifEmpty { m.groupValues[3] })
    }

    /** A path inside the book, from a folder and a path relative to it. "../" steps up. */
    internal fun join(dir: String, rel: String): String {
        if (rel.startsWith("/")) return rel.trimStart('/')
        val parts = ArrayList<String>()
        (if (dir.isEmpty()) rel else "$dir/$rel").split('/').forEach { p ->
            when (p) { "", "." -> {}; ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex); else -> parts += p }
        }
        return parts.joinToString("/")
    }

    private fun decode(s: String) = runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun strip(html: String) = html.replace(Regex("<[^>]+>"), " ")

    private fun clean(s: String) = unescape(strip(s)).replace(Regex("\\s+"), " ").trim()

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&nbsp;", " ")
        .replace(Regex("&#(\\d+);")) { it.groupValues[1].toIntOrNull()?.let { c -> String(Character.toChars(c)) } ?: it.value }
        .replace(Regex("&#x([0-9a-fA-F]+);")) { it.groupValues[1].toIntOrNull(16)?.let { c -> String(Character.toChars(c)) } ?: it.value }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).take(6).joinToString("") { "%02x".format(it) }
}
