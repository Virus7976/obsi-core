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
    class Chapter(val title: String, val html: String)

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
            val spine = Regex("<(?:\\w+:)?itemref\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(opf)
                .mapNotNull { attr(it.value, "idref")?.let { id -> items[id] } }.toList()
                .ifEmpty { items.values.filter { it.type.contains("html") }.sortedBy { it.href } }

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

            val chapters = spine.mapNotNull { item ->
                val src = text(item.href) ?: return@mapNotNull null
                val body = chapterBody(src, item.href, ::picture)
                if (strip(body).isBlank() && !body.contains("<img", true)) return@mapNotNull null
                val name = titles[item.href].orEmpty()
                Chapter(name, withHeading(body, name))
            }
            if (chapters.isEmpty()) return@use null
            Book(title.ifBlank { file.nameWithoutExtension }, author, language, series, seriesIndex, cover, chapters)
        }
    }.getOrNull()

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

    internal fun chapterBody(src: String, path: String, picture: (String) -> File?): String {
        val dir = path.substringBeforeLast('/', "")
        var body = src.substringAfter("<body", src).substringAfter('>').substringBefore("</body>")
        body = dropBlocks.replace(body, "")
        // A picture drawn in SVG (common for covers) becomes a plain picture.
        body = Regex("(?is)<svg\\b.*?</svg>").replace(body) { m ->
            val href = Regex("(?:xlink:)?href\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(m.value)?.groupValues?.get(1)
            if (href == null) "" else "<img src=\"$href\">"
        }
        // Pictures point at the copies, or go when there is nowhere to put them.
        body = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE).replace(body) { m ->
            val src0 = attr(m.value, "src") ?: return@replace ""
            if (src0.startsWith("data:") || src0.startsWith("http")) return@replace ""
            val f = picture(join(dir, decode(src0.substringBefore('#')))) ?: return@replace ""
            val alt = attr(m.value, "alt")?.let { " alt=\"" + it.replace("\"", "&quot;") + "\"" }.orEmpty()
            "<img src=\"" + f.toURI().toString().replaceFirst("file:/", "file:///").replace("file:////", "file:///") + "\"$alt>"
        }
        // Links inside the book have nowhere to go in one long page, so they become plain text.
        body = Regex("(?is)<a\\b([^>]*)>(.*?)</a>").replace(body) { m ->
            val href = attr("<a " + m.groupValues[1] + ">", "href").orEmpty()
            if (href.startsWith("http://") || href.startsWith("https://")) m.value else m.groupValues[2]
        }
        return body.trim()
    }

    /** Puts the chapter's name on top as a heading, unless it already starts with one. */
    internal fun withHeading(body: String, name: String): String {
        if (name.isBlank()) return body
        val firstHeading = Regex("<h[1-3]\\b", RegexOption.IGNORE_CASE).find(body)?.range?.first ?: -1
        // A heading near the top (before much text) is the chapter's own title.
        if (firstHeading >= 0 && strip(body.substring(0, firstHeading)).length < 200) return body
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
