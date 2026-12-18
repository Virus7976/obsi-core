package app.obsi.core.doc

import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.Parser
import java.io.File
import java.util.Base64
import java.util.zip.ZipFile

/**
 * A FictionBook (.fb2, or .fb2.zip) as a book: its title, authors, series and cover from its
 * description, and its sections as chapters with headings, so the reader's Contents works. Pictures
 * kept inside the file are copied into a folder. Plain JVM code, so it runs in unit tests too.
 */
object Fb2 {
    /**
     * Reads [file]. Pictures go into [pictures]; without it they are left out. Null when the file is
     * not a FictionBook or has no text.
     */
    fun read(file: File, pictures: File?): DocBook? = runCatching {
        val bytes = if (isZip(file)) unzipFirst(file) else file.readBytes()
        bytes?.let { parse(it, pictures, file.name.substringBefore('.')) }
    }.getOrNull()

    private fun isZip(f: File) = f.inputStream().use { val h = ByteArray(2); it.read(h) == 2 && h[0] == 'P'.code.toByte() && h[1] == 'K'.code.toByte() }

    private fun unzipFirst(f: File): ByteArray? = ZipFile(f).use { z ->
        z.entries().asSequence().firstOrNull { !it.isDirectory && it.name.endsWith(".fb2", true) }?.let { e -> z.getInputStream(e).use { it.readBytes() } }
    }

    /** The book from the bytes of an .fb2 file. */
    fun parse(bytes: ByteArray, pictures: File?, fallbackTitle: String = "A book"): DocBook? {
        val doc = Jsoup.parse(TextBytes.xml(bytes), "", Parser.xmlParser())
        val root = doc.children().firstOrNull { local(it) == "fictionbook" } ?: return null
        val info = root.child("description")?.child("title-info")

        // Pictures by their id, written out only when the text uses them.
        val binaries = root.children().filter { local(it) == "binary" }.associateBy { it.attr("id") }
        val written = HashMap<String, File?>()
        fun picture(href: String): File? {
            val id = href.removePrefix("#")
            return written.getOrPut(id) {
                val dir = pictures ?: return@getOrPut null
                val b = binaries[id] ?: return@getOrPut null
                val data = runCatching { Base64.getMimeDecoder().decode(b.text().trim()) }.getOrNull() ?: return@getOrPut null
                val ext = when (b.attr("content-type").lowercase()) { "image/png" -> "png"; "image/gif" -> "gif"; "image/webp" -> "webp"; else -> "jpg" }
                dir.mkdirs()
                File(dir, "fb2-" + Cbz.hash(id) + "." + ext).also { if (it.length() == 0L) it.writeBytes(data) }
            }
        }

        val out = StringBuilder()
        for (body in root.children().filter { local(it) == "body" }) {
            val notes = body.attr("name").isNotBlank()
            if (notes) out.append("<h2>").append(esc(body.child("title")?.let { plain(it) }?.ifBlank { null } ?: "Notes")).append("</h2>\n")
            for (kid in body.children()) {
                when (local(kid)) {
                    // The book's own title page title: the reader shows the title already.
                    "title" -> if (!notes) {}
                    "section" -> section(kid, if (notes) 3 else 2, out, ::picture)
                    else -> block(kid, out, ::picture)
                }
            }
        }
        val html = out.toString()
        if (html.replace(Regex("<[^>]+>"), "").isBlank() && !html.contains("<img")) return null

        val authors = info?.children()?.filter { local(it) == "author" }.orEmpty().map { a ->
            listOf("first-name", "middle-name", "last-name").mapNotNull { a.child(it)?.text()?.trim()?.ifBlank { null } }.joinToString(" ")
                .ifBlank { a.child("nickname")?.text()?.trim().orEmpty() }
        }.filter { it.isNotBlank() }.distinct().take(3)
        val seq = info?.children()?.firstOrNull { local(it) == "sequence" }
        val coverHref = info?.child("coverpage")?.children()?.firstOrNull { local(it) == "image" }?.let { href(it) }
        return DocBook(
            title = info?.child("book-title")?.text()?.trim().orEmpty().ifBlank { fallbackTitle },
            author = authors.joinToString(", "),
            language = info?.child("lang")?.text()?.trim().orEmpty(),
            series = seq?.attr("name")?.trim().orEmpty(),
            seriesIndex = seq?.attr("number")?.trim()?.toDoubleOrNull() ?: 0.0,
            cover = coverHref?.let { picture(it) },
            html = html,
            description = info?.child("annotation")?.let { plain(it) }.orEmpty(),
        )
    }

    private fun section(s: Element, depth: Int, out: StringBuilder, picture: (String) -> File?) {
        val h = "h" + depth.coerceAtMost(6)
        for (kid in s.children()) {
            when (local(kid)) {
                "title" -> {
                    val t = kid.children().filter { local(it) == "p" }.joinToString(" ") { inline(it, picture) }.ifBlank { inline(kid, picture) }
                    if (t.isNotBlank()) out.append("<$h>").append(t).append("</$h>\n")
                }
                "section" -> section(kid, depth + 1, out, picture)
                else -> block(kid, out, picture)
            }
        }
    }

    private fun block(e: Element, out: StringBuilder, picture: (String) -> File?) {
        when (local(e)) {
            "p" -> out.append("<p>").append(inline(e, picture)).append("</p>\n")
            "subtitle" -> out.append("<p><b>").append(inline(e, picture)).append("</b></p>\n")
            "empty-line" -> out.append("<p></p>\n")
            "image" -> href(e)?.let { picture(it) }?.let { out.append("<p><img src=\"").append(Cbz.uri(it)).append("\"").append(alt(e)).append("></p>\n") }
            "epigraph", "cite", "annotation" -> {
                out.append("<blockquote>")
                e.children().forEach { block(it, out, picture) }
                out.append("</blockquote>\n")
            }
            "text-author" -> out.append("<p><i>").append(inline(e, picture)).append("</i></p>\n")
            "poem" -> {
                out.append("<blockquote>")
                for (k in e.children()) when (local(k)) {
                    "title" -> out.append("<p><b>").append(plain(k).let(::esc)).append("</b></p>")
                    "stanza" -> out.append("<p data-tight=\"1\">").append(k.children().filter { local(it) == "v" }.joinToString("<br>") { inline(it, picture) }).append("</p>")
                    else -> block(k, out, picture)
                }
                out.append("</blockquote>\n")
            }
            "table" -> {
                out.append("<table>")
                for (tr in e.children().filter { local(it) == "tr" }) {
                    out.append("<tr>")
                    for (c in tr.children()) { val tag = if (local(c) == "th") "th" else "td"; out.append("<$tag>").append(inline(c, picture)).append("</$tag>") }
                    out.append("</tr>")
                }
                out.append("</table>\n")
            }
            "section" -> section(e, 3, out, picture)
            "title" -> out.append("<h3>").append(esc(plain(e))).append("</h3>\n")
            else -> if (e.text().isNotBlank()) out.append("<p>").append(inline(e, picture)).append("</p>\n")
        }
    }

    private fun inline(e: Element, picture: (String) -> File?): String {
        val sb = StringBuilder()
        fun walk(n: Node) {
            when (n) {
                is TextNode -> sb.append(esc(n.text()))
                is Element -> {
                    val tag = when (local(n)) {
                        "emphasis" -> "em"; "strong" -> "b"; "strikethrough" -> "s"; "sub" -> "sub"; "sup" -> "sup"; "code" -> "code"
                        else -> null
                    }
                    when {
                        local(n) == "image" -> href(n)?.let { picture(it) }?.let { sb.append("<img src=\"").append(Cbz.uri(it)).append("\"").append(alt(n)).append(">") }
                        // A note mark, like [1]: small and raised, as in the printed book.
                        local(n) == "a" && n.attr("type") == "note" -> { sb.append("<sup>"); n.childNodes().forEach { walk(it) }; sb.append("</sup>") }
                        tag != null -> { sb.append("<$tag>"); n.childNodes().forEach { walk(it) }; sb.append("</$tag>") }
                        else -> n.childNodes().forEach { walk(it) }
                    }
                }
            }
        }
        e.childNodes().forEach { walk(it) }
        return sb.toString().trim()
    }

    private fun plain(e: Element) = e.text().replace(Regex("\\s+"), " ").trim()

    private fun href(e: Element): String? = e.attributes().firstOrNull { it.key.endsWith("href", true) }?.value?.takeIf { it.isNotBlank() }

    private fun alt(e: Element): String = e.attr("alt").takeIf { it.isNotBlank() }?.let { " alt=\"" + esc(it) + "\"" }.orEmpty()

    /** A tag's name without its namespace, in small letters. */
    private fun local(e: Element) = e.tagName().substringAfter(':').lowercase()

    private fun Element.child(name: String): Element? = children().firstOrNull { local(it) == name }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
